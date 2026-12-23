package com.example.phone

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import java.util.Calendar

/** Adapts Android state to the scheduler and journal. No periodic work or network connection. */
internal object InstinctContextScheduler {
  const val ACTION_TICK = "com.example.phone.ACTION_INSTINCT_CONTEXT_TICK"
  const val FINGERPRINT = "insto-local-context"
  const val ONLY_SIGNED = "Enviá las órdenes de reglas por el buzón firmado."
  private const val DAY = 24 * 60 * 60_000L
  private val lock = Any()

  fun rules(app: Context): List<ContextRule> =
    runCatching { InstinctExecutions.existingJournal(app)?.contextRules().orEmpty() }.getOrDefault(emptyList())

  /** The person's live reminders, for the places they wait for; null when they could not be read (1.95.0). */
  fun liveReminders(app: Context): List<ContextRule>? = runCatching {
    val now = InstinctExecutionJournal.clock()
    InstinctExecutions.existingJournal(app)?.contextRules().orEmpty()
      .filter { it.origin == RuleOrigin.USER && it.enabled && !it.completed && now < it.expiresAt }
  }.getOrNull()

  /** Only the rules of [origin]: what Instinct sees and changes, or the person's reminders. */
  fun rules(app: Context, origin: RuleOrigin): List<ContextRule> = rules(app).filter { it.origin == origin }

  /**
   * Saves a rule. [origin] [RuleOrigin.USER] (1.38.0): a reminder from the panel; its only action is «avisarme» and it
   * fires once when [once]. [matched]: the conditions' state now, so a reminder fires on the next change
   * («cuando enchufe el cargador» while charging waits for the next time).
   */
  fun create(app: Context, spec: ContextRuleSpec, expiresAt: Long? = null, enabled: Boolean = true,
    origin: RuleOrigin = RuleOrigin.INSTINCT, once: Boolean = false, matched: Boolean = false): String? {
    if (origin == RuleOrigin.USER && InstinctNotice.text(spec.action) == null) return ContextRuleSpec.INVALID
    if (enabled) blocker(app, spec, origin)?.let { return it }
    if (origin == RuleOrigin.USER && runCatching { com.example.backup.AndroidCopies.ready(app) }.isFailure)
      return "No se pudo guardar el recordatorio. Probá de nuevo."
    val now = InstinctExecutionJournal.clock()
    val rule = ContextRule(spec, expiresAt ?: now + spec.days * DAY, enabled = enabled, origin = origin, once = once, matched = matched)
    if (rule.expiresAt <= now) return "La regla ya venció."
    if (rule.expiresAt - now > ContextRuleSpec.MAX_DAYS * DAY) return "La regla excede el plazo máximo de 30 días."
    if (!runCatching { InstinctExecutions.journal(app).saveContextRule(rule) }.getOrDefault(false))
      return if (origin == RuleOrigin.USER) "No se pudo guardar el recordatorio. El máximo es ${RuleOrigin.MAX_USER_RULES} recordatorios vigentes."
        else "No se pudo guardar la regla. El máximo es ${ContextRuleSpec.MAX_RULES} reglas vigentes."
    if (origin == RuleOrigin.USER) { UserReminders.noteActive(true); userChanged(app) }
    signal(app)
    return null
  }

  /** The person's reminders changed: the agent's count and the copy Android's backup takes (1.98.0). */
  private fun userChanged(app: Context) {
    runCatching { InstinctCatalogPublisher.changed(app) }
    com.example.backup.AndroidCopies.changed(app)
  }

  fun blocker(app: Context, spec: ContextRuleSpec, origin: RuleOrigin = RuleOrigin.INSTINCT): String? {
    if (origin == RuleOrigin.USER) return UserReminders.blocker(app, spec)
    val policy = InstinctAutonomySettings(app).policy()
    val notice = InstinctNotice.text(spec.action)
    if (notice != null) {
      if (!InstinctNotice.valid(notice)) return ContextRuleSpec.INVALID
      if (policy.level(InstinctCategory.AVISOS) == InstinctAutonomy.NUNCA) return InstinctAutonomyPolicy.REFUSED
    } else {
      val command = InstinctProposalValidator.backgroundAction(spec.action, PhoneCommandParser(), Calendar.getInstance())
        ?: return ContextRuleSpec.INVALID
      if (InstinctProposalCenter.refusedByPolicy(app, command)) return InstinctAutonomyPolicy.REFUSED
    }
    return null
  }

  data class Change(val ok: Boolean, val detail: String)

  /** Instinct's orders change only Instinct's rules; the panel and Settings pass [RuleOrigin.USER] for reminders. */
  fun change(app: Context, id: String, enabled: Boolean?, origin: RuleOrigin = RuleOrigin.INSTINCT): Change {
    val user = origin == RuleOrigin.USER
    if (enabled == true) {
      val spec = rules(app, origin).singleOrNull { it.shortId == id || it.id == id }?.spec
        ?: return Change(false, if (user) "No hay ningún recordatorio con id $id." else "No hay ninguna regla con id $id.")
      blocker(app, spec, origin)?.let { return Change(false, it) }
    }
    val changed = runCatching { InstinctExecutions.existingJournal(app)?.changeContextRule(id, enabled, origin) == true }.getOrDefault(false)
    if (!changed) return Change(false, if (user) "No se pudo cambiar el recordatorio. Revisá que no haya vencido."
      else "No se pudo cambiar la regla $id. Revisá su id y su vencimiento.")
    if (!user) {
      if (enabled != true) InstinctProposalCenter.removeCancelledContextNotifications(app)
      InstinctLog.recoverQuestionReplies(app)
    } else userChanged(app)
    signal(app)
    if (user) return Change(true, when (enabled) { true -> "Recordatorio reanudado."; false -> "Recordatorio en pausa."; null -> "Recordatorio eliminado." })
    return Change(true, "Regla $id ${when (enabled) { true -> "activada"; false -> "desactivada"; null -> "eliminada" }}.")
  }

  fun status(app: Context, rule: ContextRule, now: Long = InstinctExecutionJournal.clock()): String {
    if (rule.origin == RuleOrigin.USER) return UserReminders.state(app, rule, now)
    val status = when {
      now >= rule.expiresAt -> "vencida"
      !rule.enabled -> "desactivada"
      !InstinctProposalSettings(app).isEnabled() -> "en pausa (Recibir órdenes está apagado)"
      else -> blocker(app, rule.spec) ?: rule.status
    }
    return "${rule.shortId} · $status · ${rule.spec.line}"
  }

  /** For Instinct: its own rules only. The person's reminders appear as a count ([UserReminders.count]). */
  fun describe(app: Context, shortId: String? = null): String {
    val rules = rules(app, RuleOrigin.INSTINCT)
    if (shortId == null) return rules.joinToString(" | ") { rule ->
      val state = when {
        InstinctExecutionJournal.clock() >= rule.expiresAt -> "vencida"
        !rule.enabled -> "desactivada"
        else -> "activa"
      }
      "${rule.shortId} $state"
    }.ifEmpty { "No hay reglas contextuales." } + UserReminders.count(app).let { if (it == 0) "" else " | " + InstinctProposalCenter.USER_REMINDERS.format(it) }
    val rule = rules.singleOrNull { it.shortId == shortId } ?: return "No hay ninguna regla con id $shortId."
    val latest = runCatching { InstinctExecutions.journal(app).byOccurrence(rule.id).lastOrNull() }.getOrNull()
    val cap = if (NotificationAccessService.connected == null) " · falta Insto · notificaciones para los eventos en vivo" else ""
    val calendar = if (rule.spec.conditions.any { it.signal == ContextSignal.CALENDAR } &&
      app.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED)
      " · falta permiso para leer el calendario" else ""
    return status(app, rule) + cap + calendar + " · vence ${InstinctLogEvents.iso(rule.expiresAt)}" +
      (latest?.let { " · ejecución ${it.shortId}: ${it.state.code}, ${it.reason ?: it.result.orEmpty()}" } ?: "")
  }

  /** An evaluation is waiting on the worker: further plain signals join it, since it reads the state when it runs. */
  private val evaluationQueued = java.util.concurrent.atomic.AtomicBoolean(false)

  fun signal(context: Context, unlock: Boolean = false) {
    val app = context.applicationContext
    // 1.48.0: a mode or a scene that ends «hasta que…» hears the same signals, whatever the rules and reminders.
    UntilWatch.signal(app)
    // 1.38.0: the person's reminders work with «Recibir órdenes» off; [evaluate] skips Instinct's rules then.
    if (!InstinctProposalSettings(app).isEnabled() && !UserReminders.mayBeActive(app)) return
    if (InstinctExecutions.existingJournal(app) == null) return
    // Battery, network and audio signals come in bursts; an unlock is a pulse of its own and is never merged.
    if (!unlock && !evaluationQueued.compareAndSet(false, true)) return
    InstinctStatePublisher.background(Runnable {
      if (!unlock) evaluationQueued.set(false)
      runCatching { evaluate(app, unlock) }
    })
  }

  fun stop(app: Context) {
    synchronized(lock) {
      arm(app, null)
      runCatching { InstinctExecutions.existingJournal(app)?.pauseContextRules() }
    }
    runCatching { InstinctLog.recoverQuestionReplies(app) }
    // The person's reminders go on: their next moment is armed again.
    signal(app)
  }

  fun evaluate(app: Context, unlock: Boolean = false) {
    val due = synchronized(lock) {
      val instinct = InstinctProposalSettings(app).isEnabled()
      val journal = InstinctExecutions.existingJournal(app) ?: return
      val now = InstinctExecutionJournal.clock()
      fun live(rule: ContextRule) = rule.enabled && !rule.completed && now < rule.expiresAt && (instinct || rule.origin == RuleOrigin.USER)
      val active = journal.contextRules().filter(::live)
      UserReminders.noteActive(active.any { it.origin == RuleOrigin.USER })
      // Proximity alerts only while a place reminder is live (1.39.0).
      runCatching { PlaceTriggers.sync(app, active.filter { it.origin == RuleOrigin.USER }) }
      if (active.isEmpty()) { arm(app, null); return }
      val signals = active.flatMap { it.spec.conditions }.mapTo(HashSet()) { it.signal }
      val calendar = if (ContextSignal.CALENDAR in signals) runCatching {
        InstinctCalendarReader(app).instances(now, active.maxOf { it.expiresAt })
      }.getOrNull() else null
      val events = calendar?.filterNot { it.allDay }
      val snapshot = snapshot(app, now, signals, events, unlock)
      val due = journal.evaluateContextRules(snapshot, now, instinct, person = UserReminders.canNotify(app))
      if (due.isNotEmpty()) com.example.backup.AndroidCopies.changed(app)
      val remaining = journal.contextRules().filter(::live)
      val clocks = remaining.flatMap { it.spec.conditions }.mapNotNull { it.hours }.distinct()
        .flatMap { listOf(ContextRuleSpec.nextTime(now, it.start), ContextRuleSpec.nextTime(now, it.end)) }
      val boundaries = events.orEmpty().flatMap { listOf(it.begin, it.end) }
      // A wifi lost less than 3 minutes ago: read again at the end of the margin to see the departure.
      val place = if (ContextSignal.PLACE in signals) runCatching { PlaceTriggers.nextCheck(app, now) }.getOrNull() else null
      val next = (remaining.map { it.expiresAt } + remaining.mapNotNull { it.candidateAt?.plus(ContextRuleSpec.DEBOUNCE) } +
        clocks + boundaries + listOfNotNull(place)).filter { it > now }.minOrNull()
      runCatching { arm(app, next) }
      due
    }
    if (due.isNotEmpty()) InstinctExecutionRecoveryManager.later(app)
    due.forEach { row -> runCatching { InstinctProposalCenter.dispatchContext(app, row) } }
  }

  fun hasPermissions(app: Context, spec: ContextRuleSpec): Boolean =
    spec.conditions.none { it.signal == ContextSignal.CALENDAR } ||
      app.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED

  /** The unlock pulse was durably admitted; recheck its state predicates against today's Android data. */
  fun stillMatches(app: Context, rule: ContextRule): Boolean {
    val now = InstinctExecutionJournal.clock()
    val signals = rule.spec.conditions.mapTo(HashSet()) { it.signal }
    val events = if (ContextSignal.CALENDAR in signals) runCatching {
      InstinctCalendarReader(app).instances(now)
    }.getOrNull()?.filterNot { it.allDay } else null
    return rule.spec.evaluate(snapshot(app, now, signals, events, unlock = true)) == true
  }

  /** The phone now, for [signals] only (a plan's «si …», 1.23.0). A signal without data or permission stays null. */
  internal fun snapshotNow(app: Context, signals: Set<ContextSignal>): ContextSnapshot {
    val now = InstinctExecutionJournal.clock()
    val events = if (ContextSignal.CALENDAR in signals && app.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) ==
      android.content.pm.PackageManager.PERMISSION_GRANTED) runCatching { InstinctCalendarReader(app).instances(now) }.getOrNull()
      ?.filterNot { it.allDay } else null
    return snapshot(app, now, signals, events, unlock = false)
  }

  private fun snapshot(app: Context, now: Long, signals: Set<ContextSignal>, events: List<CalendarInstance>?, unlock: Boolean): ContextSnapshot {
    val battery = if (ContextSignal.BATTERY in signals || ContextSignal.CHARGING in signals)
      runCatching { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() else null
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val network = if (ContextSignal.WIFI in signals || ContextSignal.ONLINE in signals) runCatching {
      val manager = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
      val active = manager.activeNetwork
      if (active == null) false to false else manager.getNetworkCapabilities(active)?.let {
        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) to it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
      }
    }.getOrNull() else null
    val audio = app.getSystemService(AudioManager::class.java)
    return ContextSnapshot(
      battery = if (level >= 0 && scale > 0) level * 100 / scale else null,
      charging = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it != 0 },
      wifi = network?.first, online = network?.second,
      media = if (ContextSignal.MEDIA in signals) runCatching { audio?.isMusicActive }.getOrNull() else null,
      calendar = events?.any { it.begin <= now && now < it.end },
      headphones = if (ContextSignal.HEADPHONES in signals) runCatching {
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { InstinctAudioDevices.headphones(it.type) }
      }.getOrNull() else null,
      minute = InstinctAutonomySettings.minuteOfDay(now), unlock = unlock,
      places = if (ContextSignal.PLACE in signals) runCatching { PlaceTriggers.presence(app, now) }.getOrNull() else null,
    )
  }

  private fun arm(app: Context, at: Long?) {
    val manager = app.getSystemService(AlarmManager::class.java) ?: return
    // 1.43.0: the tick carries when it should fire, for «Puntualidad».
    fun pending(exact: Boolean) = PendingIntent.getBroadcast(app, 0, Intent(app, InstinctScheduleReceiver::class.java).setAction(ACTION_TICK)
      .also { if (at != null) Punctuality.tag(it, at, exact) }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    if (at == null) { manager.cancel(pending(false)); return }
    if (manager.canScheduleExactAlarms()) {
      try { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(true)); return }
      catch (_: SecurityException) { /* Permission can change after the check. */ }
    }
    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(false))
  }
}
