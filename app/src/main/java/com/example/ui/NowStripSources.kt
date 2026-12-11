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
 * source changes; never polled.
 */
internal object NowStripSources {
  fun read(context: Context, now: Long = System.currentTimeMillis()): List<NowStrip.Item> {
    val app = context.applicationContext
    val modeLease = runCatching { TemporaryModeManager(app).read() }.getOrNull()
    val mode = modeLease?.let { it.kind to it.expiresAt }
    // 1.51.0: Insto's own timers and stopwatch, read from their store.
    val clockNow = runCatching { com.example.clock.LocalClockController.now(app) }.getOrNull()
    val timers = runCatching { DayBriefing.timers(com.example.clock.LocalClockController.timers(app), clockNow!!) }.getOrDefault(emptyList())
    val running = DayBriefing.running(timers, mode, now)
    val stopwatch = runCatching { com.example.clock.LocalClockController.stopwatch(app) }.getOrNull()
      ?.takeIf { !it.idle }?.let { NowStrip.stopwatch(it.running, it.elapsed(clockNow!!), now) }
    val pending = runCatching { PendingRequestStore.of(app).list() }.getOrDefault(emptyList())
    val reminders = runCatching {
      UserReminders.rules(app).filter { it.enabled && !it.completed && it.expiresAt > now }.map { rule ->
        NowStrip.Reminder(rule.id, UserReminderParser.text(rule), rule.expiresAt,
          place = rule.spec.conditions.any { it.signal == ContextSignal.PLACE || PlaceRules.place(it) != null })
      }
    }.getOrDefault(emptyList())
    // 1.45.0: the scene that is on, with its end (or open-ended).
    val scene = runCatching { com.example.phone.SceneRunner(app).active() }.getOrNull()?.let { lease ->
      val until = if (lease.endsAt > 0) lease.endsAt else NowStrip.OPEN_ENDED
      NowStrip.Item("scene:${lease.startedAt}", NowStrip.Kind.SCENE, com.example.phone.SceneText.title(lease.name), until, detail = lease.name)
        .let { item -> lease.until?.let { condition(app, item, it, now) } ?: item }
    }
    // 1.48.0: a mode that ends «hasta que…» says its condition, or that it can no longer watch it.
    // 1.67.0: what the agent has not received yet.
    val outbox = runCatching {
      val agent = com.example.phone.AgentIdentity.name(app)
      com.example.phone.DotOutbox.pending(app).filter { it.kind.request }.map { item ->
        NowStrip.Item("outbox:${item.id}", NowStrip.Kind.OUTBOX,
          (item.text?.takeIf { it.isNotBlank() }?.let { "«${it.take(60)}»" } ?: item.fileName ?: "Archivo") + " → $agent",
          item.createdAt + com.example.phone.DotOutbox.REQUEST_TTL, detail = item.id)
      }
    }.getOrDefault(emptyList())
    // 1.68.0: what the agent answered while Insto was not waiting, for two hours or until it is seen.
    val replies = runCatching {
      val agent = com.example.phone.AgentIdentity.name(app)
      com.example.phone.DotReplies.unseen(app, now).map { chat ->
        val at = chat.lastReplyAt ?: now
        NowStrip.Item("reply:${chat.id}", NowStrip.Kind.REPLY, if (chat.loose) "$agent te escribió" else "$agent respondió",
          at + com.example.phone.DotReplyTimings.NOW_STRIP_MILLIS, detail = chat.id, since = at)
      }
    }.getOrDefault(emptyList())
    val items = (NowStrip.build(running, pending, reminders, now) + outbox.filter { it.until > now } + replies.filter { it.until > now }).map { item ->
      val until = modeLease?.until
      if (item.kind == NowStrip.Kind.MODE && until != null) condition(app, item, until, now) else item
    }
    val extra = listOfNotNull(scene?.takeIf { it.until > now }, stopwatch)
    return (items + extra).sortedWith(compareBy<NowStrip.Item>({ it.until }, { it.kind.ordinal }))
  }

  private fun condition(app: Context, item: NowStrip.Item, until: com.example.phone.UntilCondition, now: Long): NowStrip.Item {
    val watched = runCatching { com.example.phone.UntilWatch.watchable(app, until, now) }.getOrDefault(true)
    return item.copy(condition = com.example.phone.UntilText.condition(until),
      blind = if (watched) null else com.example.phone.UntilText.blind(until, item.until))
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
