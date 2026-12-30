package com.example.phone

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.launch

/**
 * The person's reminders by state (1.38.0; those at a time are in [TimeReminders]), the Android part: what blocks one,
 * saving it, its state for Settings and the panel, and the notification when it fires («Hecho», «Recordarme en 10 min»). They live in the same table as
 * Instinct's context rules, marked [RuleOrigin.USER]; Instinct sees only how many there are, never their text, and
 * cannot change them. Nothing goes to the network, a model or Instinct's log.
 */
internal object UserReminders {
  const val CHANNEL = "user-reminders"
  const val ACTION_DONE = "com.example.phone.USER_REMINDER_DONE"
  const val ACTION_SNOOZE = "com.example.phone.USER_REMINDER_SNOOZE"
  const val EXTRA_TEXT = "text"
  const val EXTRA_NOTIFICATION = "notification"
  const val SNOOZE_MINUTES = 10
  const val NO_NOTIFICATIONS = "Insto no puede mostrar notificaciones. Activalas en Ajustes de Android → Apps → Insto → Notificaciones."
  private const val NOTIFICATION_BASE = 86_000

  /** Whether any reminder is live, as the last evaluation saw it; null until then (unknown: worth one evaluation). */
  @Volatile private var active: Boolean? = null

  fun noteActive(value: Boolean) { active = value }

  fun mayBeActive(@Suppress("UNUSED_PARAMETER") app: Context): Boolean = active != false

  /** A journal row that fired a reminder of the person. */
  fun owns(row: ExecutionRecord): Boolean =
    row.transport == ExecutionTransport.CONTEXT && row.occurrence?.startsWith(ContextRule.USER_PREFIX) == true

  fun rules(app: Context): List<ContextRule> = InstinctContextScheduler.rules(app.applicationContext, RuleOrigin.USER)

  /** How many reminders are live, for Instinct's catalog and state: a number, never their text. */
  fun count(app: Context, now: Long = InstinctExecutionJournal.clock()): Int =
    rules(app).count { !it.completed && it.expiresAt > now } + TimeReminders.all(app).size

  /**
   * What stops a reminder from working, and how to fix it; null when nothing does. Notifications always; the
   * listener «Insto · notificaciones» for the states it hears (unlock, headphones, charging, network, battery,
   * calendar); exact alarms for a time; the calendar permission for a meeting.
   */
  fun blocker(app: Context, spec: ContextRuleSpec): String? {
    val notice = InstinctNotice.text(spec.action) ?: return ContextRuleSpec.INVALID
    if (!InstinctNotice.valid(notice)) return ContextRuleSpec.INVALID
    if (!canNotify(app)) return NO_NOTIFICATIONS
    if (spec.conditions.any { it.signal != ContextSignal.TIME } &&
      !NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName))
      return "Falta el acceso a notificaciones de Insto: con él se entera de que desbloqueaste, enchufaste o te conectaste. " +
        "Activalo en Ajustes de Android → Notificaciones → Acceso a notificaciones → Insto."
    if (spec.conditions.any { it.signal == ContextSignal.TIME } &&
      app.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() != true)
      return "Falta el permiso de alarmas exactas. Activalo en Ajustes de Android → Apps → Insto → Alarmas y recordatorios."
    if (!InstinctContextScheduler.hasPermissions(app, spec))
      return "Falta el permiso para leer el calendario. Concedelo en Ajustes de Android → Apps → Insto → Permisos → Calendario."
    spec.conditions.mapNotNull(PlaceRules::place).distinct().forEach { place -> PlaceTriggers.blocker(app, place)?.let { return it } }
    return null
  }

  internal fun canNotify(app: Context): Boolean {
    if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
      return false
    return app.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
  }

  /**
   * Saves [draft] once the person confirmed it. The conditions' state now is kept as already seen, so it fires on the
   * next change: «cuando enchufe el cargador» while it charges waits for the next time. Null when saved; else why not.
   */
  fun save(context: Context, draft: UserReminderDraft): String? {
    val app = context.applicationContext
    val spec = draft.spec() ?: return UserReminderParser.UNCLEAR
    return InstinctContextScheduler.create(app, spec, origin = RuleOrigin.USER, once = !draft.repeat, matched = matchedNow(app, spec))
  }

  private fun matchedNow(app: Context, spec: ContextRuleSpec): Boolean {
    val signals = spec.conditions.mapTo(HashSet()) { it.signal }
    // «Cuando esté en casa» (1.39.0) fires already if the person is there; «cuando llegue» waits for the next arrival.
    return spec.conditions.none { it.signal == ContextSignal.UNLOCK || PlaceRules.isPresence(it) } &&
      runCatching { spec.evaluate(InstinctContextScheduler.snapshotNow(app, signals)) == true }.getOrDefault(false)
  }

  /**
   * One that Android's backup brought to a new installation (1.98.0). It stays on although its permission is not granted
   * yet, which is so on every new phone: its state says what is missing, and it waits.
   */
  internal fun restored(app: Context, item: com.example.backup.UserReminderBackup): ContextRule? {
    val spec = ContextRuleSpec.parse(item.line, allowPlace = true) ?: return null
    return ContextRule(spec, item.expiresAt, enabled = item.enabled, origin = RuleOrigin.USER, once = item.once, matched = matchedNow(app, spec))
  }

  /** The draft with how each of its places will be known («wifi de casa»), for the confirmation (1.39.0). */
  fun withSources(app: Context, draft: UserReminderDraft): UserReminderDraft {
    val places = draft.conditions.mapNotNull(PlaceRules::place).distinct()
    if (places.isEmpty()) return draft
    return draft.copy(placeSources = places.associate { place ->
      place.code to PlaceRules.source(place, PlaceTriggers.source(app, place) == PlaceTriggers.WIFI && PlaceTriggers.wifi(app, place) != null)
    })
  }

  /** «esperando · vence sáb 12/12», «cumplido», «en pausa»… with what blocks it when something does. */
  fun state(app: Context, rule: ContextRule, now: Long = InstinctExecutionJournal.clock()): String = when {
    rule.completed -> "cumplido"
    now >= rule.expiresAt -> "vencido"
    !rule.enabled -> "en pausa · vence ${UserReminderParser.day(rule.expiresAt)}"
    else -> (blocker(app, rule.spec) ?: when (rule.status) {
      "esperando desbloqueo" -> "esperando que desbloquees"
      "condición sin datos o sin permiso" -> "sin datos del teléfono para la condición"
      "límite de disparos alcanzado" -> "esperando (demasiados avisos seguidos)"
      else -> "esperando"
    }) + " · vence ${UserReminderParser.day(rule.expiresAt)}"
  }

  /** «Sacar la ropa · la próxima vez que desbloquees el teléfono». */
  fun title(rule: ContextRule): String =
    "${UserReminderParser.text(rule)} · ${if (rule.once) "la próxima vez que" else "cada vez que"} ${UserReminderParser.describe(rule.spec.conditions)}"

  /** «¿Qué recordatorios tengo?»: the live ones, each on a line; first those at a time, the next one on top. */
  fun list(app: Context, now: Long = InstinctExecutionJournal.clock()): String {
    val live = rules(app).filter { !it.completed && it.expiresAt > now }
    val timed = TimeReminders.all(app)
    if (live.isEmpty() && timed.isEmpty()) return "No tenés recordatorios guardados. Probá con «recordame a las 8 de la noche sacar la basura» " +
      "o «recordame sacar la ropa cuando desbloquee el teléfono»."
    return (timed.map { "• ${TimeReminders.title(it)}" + TimeReminders.next(it)?.let { next -> ". $next" }.orEmpty() + (TimeReminders.problem(app)?.let { problem -> " ($problem)" } ?: "") } +
      live.map { "• ${title(it)} (${state(app, it, now)})" }).joinToString("\n")
  }

  /** «Borrá el recordatorio de la ropa»: one match is deleted; none or several are said, nothing deleted. */
  fun delete(app: Context, query: String): String {
    val now = InstinctExecutionJournal.clock()
    val found = UserReminderParser.matching(rules(app).filter { !it.completed && it.expiresAt > now }, query)
    val timed = UserReminderParser.matching(TimeReminders.all(app), query) { listOfNotNull(it.text, it.event?.title).joinToString(" ") }
    if (found.isEmpty() && timed.size == 1) return timed.single().let {
      if (TimeReminders.delete(app, it.id)) "Borré el recordatorio «${it.text}»." else TimeReminders.NOT_DELETED
    }
    return when (val total = found.size + timed.size) {
      0 -> "No encontré ningún recordatorio sobre «$query». Decí «¿qué recordatorios tengo?» para verlos."
      1 -> InstinctContextScheduler.change(app, found.single().id, null, RuleOrigin.USER).let {
        if (it.ok) "Borré el recordatorio «${UserReminderParser.text(found.single())}»." else it.detail
      }
      else -> "Hay $total recordatorios sobre «$query». Decí más palabras del texto o borralo en Ajustes → Recordatorios."
    }
  }

  /** A reminder fired: its notification, and its journal row ends. Never through Instinct or its log. */
  fun dispatch(context: Context, row: ExecutionRecord) {
    val app = context.applicationContext
    val journal = InstinctExecutions.journal(app)
    val rule = rules(app).firstOrNull { it.id == row.occurrence }
    if (rule == null || !journal.contextEnabled(row)) {
      InstinctExecutionRecoveryManager.settle(app, row, ExecutionState.CANCELLED, "recordatorio eliminado o vencido")
      return
    }
    if (!InstinctContextScheduler.hasPermissions(app, rule.spec) ||
      row.owner != InstinctExecutionJournal.owner && !InstinctContextScheduler.stillMatches(app, rule)) {
      InstinctExecutionRecoveryManager.settle(app, row, ExecutionState.CANCELLED, "las condiciones ya no se cumplen o falta un permiso")
      return
    }
    if (!InstinctExecutions.begin(app, row.executionId, null)) return
    val failure = show(app, UserReminderParser.text(rule))
    InstinctExecutions.move(app, row.executionId, if (failure == null) ExecutionState.VERIFIED else ExecutionState.FAILED,
      result = "recordatorio mostrado".takeIf { failure == null }, reason = failure)
  }

  internal fun channel(manager: NotificationManager) {
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL, "Insto · recordatorios", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "Los recordatorios que dictaste en el panel («recordame …»)."
      })
  }

  /** Shows [text] with «Hecho» and «Recordarme en 10 min»; the reason it was not shown otherwise. */
  fun show(app: Context, text: String): String? {
    val id = NOTIFICATION_BASE + (Math.floorMod(text.hashCode(), 1000))
    fun action(action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(app, id * 2 + code,
      Intent(app, UserReminderReceiver::class.java).setAction(action).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_NOTIFICATION, id),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return post(app, null, id, text, "Recordatorio", action(ACTION_DONE, 0), action(ACTION_SNOOZE, 1))
  }

  /** The one notification of every reminder. [tag] keeps apart those that share an [id]; [more] adds to it. */
  internal fun post(app: Context, tag: String?, id: Int, text: String, title: String, done: PendingIntent, snooze: PendingIntent,
    more: NotificationCompat.Builder.() -> Unit = {}): String? {
    if (!canNotify(app)) return "Insto no puede mostrar notificaciones."
    val manager = app.getSystemService(NotificationManager::class.java) ?: return "Insto no puede mostrar notificaciones."
    channel(manager)
    val notification = NotificationCompat.Builder(app, CHANNEL)
      .setSmallIcon(android.R.drawable.ic_popup_reminder)
      .setContentTitle(title)
      .setContentText(text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(text))
      .setCategory(NotificationCompat.CATEGORY_REMINDER)
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setAutoCancel(true)
      .addAction(0, "Hecho", done)
      .addAction(0, "Recordarme en $SNOOZE_MINUTES min", snooze)
      .apply(more)
      .build()
    return try { manager.notify(tag, id, notification); null } catch (_: SecurityException) { "Insto no puede mostrar notificaciones." }
  }

  /**
   * «Recordarme en 10 min»: a reminder of the person with one condition of time, from ten minutes from now, once.
   * Null when saved; else why not.
   */
  fun snooze(app: Context, text: String, now: Long = InstinctScheduler.wallClock()): String? {
    val start = Math.floorMod(InstinctAutonomySettings.minuteOfDay(now) + SNOOZE_MINUTES, 24 * 60)
    val condition = ContextCondition(ContextSignal.TIME, hours = QuietHours(start, (start + 30) % (24 * 60)))
    val draft = UserReminderDraft(text, listOf(condition), repeat = false, days = 1)
    return save(app, draft)
  }
}

/**
 * The buttons of a reminder's notification: «Hecho» closes it; «Recordarme en 10 min» saves a new one, once. 1.94.0: also
 * the alarm of the reminders at a time and what moves it (a boot, an update, the clock, the zone, the permission).
 */
class UserReminderReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext
    if (intent.action != UserReminders.ACTION_DONE && intent.action != UserReminders.ACTION_SNOOZE) {
      val pending = goAsync()
      com.example.BackgroundScope.scope.launch { try { TimeReminders.receive(app, intent) } finally { pending?.finish() } }
      return
    }
    val id = intent.getIntExtra(UserReminders.EXTRA_NOTIFICATION, 0)
    app.getSystemService(NotificationManager::class.java)?.cancel(id)
    if (intent.action != UserReminders.ACTION_SNOOZE) return
    val text = intent.getStringExtra(UserReminders.EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: return
    val pending = goAsync()
    InstinctStatePublisher.background(Runnable {
      try { runCatching { UserReminders.snooze(app, text) } } finally { pending.finish() }
    })
  }
}

/** The reminders for the backup: the journal's rules of [RuleOrigin.USER] and those at a time ([TimeReminders]). */
internal class AndroidUserReminderAccess(context: Context) : com.example.backup.UserReminderAccess {
  private val app = context.applicationContext

  override fun current(): List<com.example.backup.UserReminderBackup> = live(UserReminders.rules(app))

  override fun timed(): List<TimeReminder> = TimeReminders.all(app)

  override fun restoreTimed(items: List<TimeReminder>, replace: Boolean): List<String> {
    if (items.isEmpty() && !replace) return emptyList()
    if (!TimeReminders.put(app, items, replace)) return listOf("No entraron los recordatorios con hora del respaldo: el máximo es ${TimeReminderBook.MAX}.")
    return listOfNotNull(TimeReminders.blocker(app)?.takeIf { items.isNotEmpty() })
  }

  override fun restore(items: List<com.example.backup.UserReminderBackup>, replace: Boolean): List<String> {
    if (replace) UserReminders.rules(app).forEach { InstinctContextScheduler.change(app, it.id, null, RuleOrigin.USER) }
    val attention = ArrayList<String>()
    for (item in items) {
      val spec = ContextRuleSpec.parse(item.line, allowPlace = true) ?: continue
      val text = InstinctNotice.text(spec.action).orEmpty()
      val failure = InstinctContextScheduler.create(app, spec, item.expiresAt, item.enabled, RuleOrigin.USER, item.once) ?: continue
      // A permission this phone has not granted yet: kept paused, so it is not lost.
      val paused = item.enabled && InstinctContextScheduler.create(app, spec, item.expiresAt, false, RuleOrigin.USER, item.once) == null
      attention += if (paused) "El recordatorio «$text» quedó en pausa: $failure" else "No se restauró «$text»: $failure"
    }
    return attention
  }

  companion object {
    /** Those of [rules] neither fulfilled nor expired. */
    fun live(rules: List<ContextRule>): List<com.example.backup.UserReminderBackup> {
      val now = InstinctExecutionJournal.clock()
      return rules.filter { !it.completed && it.expiresAt > now }
        .map { com.example.backup.UserReminderBackup(it.spec.line, it.expiresAt, it.enabled, it.once) }
    }
  }
}
