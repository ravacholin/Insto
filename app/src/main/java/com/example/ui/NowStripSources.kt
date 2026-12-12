package com.example.ui

import android.content.Context
import com.example.phone.ContextSignal
import com.example.phone.DayBriefing
import com.example.phone.InstinctContextScheduler
import com.example.phone.PendingRequestStore
import com.example.phone.PlaceRules
import com.example.phone.RuleOrigin
import com.example.phone.TemporaryModeManager
import com.example.phone.UserReminderParser
import com.example.phone.UserReminders

/**
 * The Android side of [NowStrip] (1.44.0): reads, off the main thread and without the network, what Insto left running.
 * Each source on its own: one that fails leaves only its part out. Read when the panel or the Inicio opens and when a
 * source changes; never polled. 1.73.0: [reading] also says which sources failed ([NowStrip.Reading]); nothing that
 * could not be read is returned as «nothing», and a condition whose check failed is never shown as watched.
 */
internal object NowStripSources {
  /** Only what could be read; for callers that only need the things (the notifications keep [reading]). */
  fun read(context: Context, now: Long = System.currentTimeMillis()): List<NowStrip.Item> = reading(context, now).items

  fun reading(context: Context, now: Long = System.currentTimeMillis()): NowStrip.Reading {
    val app = context.applicationContext
    val failed = mutableSetOf<NowStrip.Source>()
    fun <T> source(source: NowStrip.Source, read: () -> T): T? =
      runCatching(read).onFailure { failed += source }.getOrNull()

    val modeLease = source(NowStrip.Source.MODES) { TemporaryModeManager(app).read() }
    val mode = modeLease?.let { it.kind to it.expiresAt }
    // 1.51.0: Insto's own timers and stopwatch, read from their store. 1.73.0: one source; without the clock's
    // instant neither can be drawn, so both are unknown (never «none running»).
    val clock = source(NowStrip.Source.CLOCK) {
      val clockNow = com.example.clock.LocalClockController.now(app)
      val timers = DayBriefing.timers(com.example.clock.LocalClockController.timers(app), clockNow)
      val stopwatch = com.example.clock.LocalClockController.stopwatch(app)
        .takeIf { !it.idle }?.let { NowStrip.stopwatch(it.running, it.elapsed(clockNow), now) }
      timers to stopwatch
    }
    val running = DayBriefing.running(clock?.first.orEmpty(), mode, now)
    val pending = source(NowStrip.Source.PENDING) { PendingRequestStore.of(app).list() }.orEmpty()
    val reminders = source(NowStrip.Source.REMINDERS) {
      UserReminders.rules(app).filter { it.enabled && !it.completed && it.expiresAt > now }.map { rule ->
        NowStrip.Reminder(rule.id, UserReminderParser.text(rule), rule.expiresAt,
          place = rule.spec.conditions.any { it.signal == ContextSignal.PLACE || PlaceRules.place(it) != null })
      }
    }.orEmpty()
    // 1.45.0: the scene that is on, with its end (or open-ended).
    val scene = source(NowStrip.Source.SCENES) { com.example.phone.SceneRunner(app).active() }?.let { lease ->
      val until = if (lease.endsAt > 0) lease.endsAt else NowStrip.OPEN_ENDED
      NowStrip.Item("scene:${lease.startedAt}", NowStrip.Kind.SCENE, com.example.phone.SceneText.title(lease.name), until, detail = lease.name)
        .let { item -> lease.until?.let { condition(app, item, it, now) } ?: item }
    }
    // 1.48.0: a mode that ends «hasta que…» says its condition, or that it can no longer watch it.
    // 1.67.0: what the agent has not received yet.
    val outbox = source(NowStrip.Source.OUTBOX) {
      val agent = com.example.phone.AgentIdentity.name(app)
      com.example.phone.DotOutbox.pending(app).filter { it.kind.request }.map { item ->
        NowStrip.Item("outbox:${item.id}", NowStrip.Kind.OUTBOX,
          (item.text?.takeIf { it.isNotBlank() }?.let { "«${it.take(60)}»" } ?: item.fileName ?: "Archivo") + " → $agent",
          item.createdAt + com.example.phone.DotOutbox.REQUEST_TTL, detail = item.id, link = com.example.phone.DotSlackLinks.of(item))
      }
    }.orEmpty()
    val items = (NowStrip.build(running, pending, reminders, now) + outbox.filter { it.until > now }).map { item ->
      val until = modeLease?.until
      if (item.kind == NowStrip.Kind.MODE && until != null) condition(app, item, until, now) else item
    }
    val extra = listOfNotNull(scene?.takeIf { it.until > now }, clock?.second)
    return NowStrip.Reading((items + extra).sortedWith(compareBy<NowStrip.Item>({ it.until }, { it.kind.ordinal })), failed)
  }

  /**
   * «Hasta que…»: watched, not watched («No puedo ver cuándo llegás…»), or, 1.73.0, unknown when the check itself
   * failed: then it says so («No pude comprobar…») instead of assuming it is watched.
   */
  private fun condition(app: Context, item: NowStrip.Item, until: com.example.phone.UntilCondition, now: Long): NowStrip.Item {
    val watched = runCatching { com.example.phone.UntilWatch.watchable(app, until, now) }.getOrNull()
    return item.copy(condition = com.example.phone.UntilText.condition(until), blind = when (watched) {
      true -> null
      false -> com.example.phone.UntilText.blind(until, item.until)
      null -> com.example.phone.UntilText.unchecked(until, item.until)
    })
  }

  /**
   * 1.60.6: only Insto's timers (running or paused, not ringing) and the stopwatch (unless in zero), as the strip shows
   * them: what the clock sheet ([com.example.clock.ClockSheetActivity]) lists. Timers first, by their end.
   */
  fun clocks(context: Context, now: Long = System.currentTimeMillis()): List<NowStrip.Item> {
    val app = context.applicationContext
    val clockNow = com.example.clock.LocalClockController.now(app)
    val timers = NowStrip.build(DayBriefing.timers(com.example.clock.LocalClockController.timers(app), clockNow), emptyList(), emptyList(), now)
    val stopwatch = com.example.clock.LocalClockController.stopwatch(app)
      .takeIf { !it.idle }?.let { NowStrip.stopwatch(it.running, it.elapsed(clockNow), now) }
    return timers.filter { it.kind == NowStrip.Kind.TIMER } + listOfNotNull(stopwatch)
  }

  /** 1.55.0: one Insto timer as the strip shows it (running or paused); null when it is gone or ringing. */
  fun timer(context: Context, id: String, now: Long = System.currentTimeMillis()): NowStrip.Item? = runCatching {
    val app = context.applicationContext
    val clockNow = com.example.clock.LocalClockController.now(app)
    val running = DayBriefing.timers(com.example.clock.LocalClockController.timers(app).filter { it.id == id }, clockNow)
    NowStrip.build(running, emptyList(), emptyList(), now).firstOrNull { it.kind == NowStrip.Kind.TIMER }
  }.getOrNull()

  /** «Pausar» a reminder from the strip: the same change as Ajustes → Recordatorios. */
  fun pauseReminder(context: Context, id: String): String =
    runCatching { InstinctContextScheduler.change(context.applicationContext, id, false, RuleOrigin.USER).detail }
      .getOrDefault("No pude pausar el recordatorio.")
}
