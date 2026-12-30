package com.example.phone

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * The person's reminders at a time (1.94.0), the Android part of [TimeReminderBook]: one alarm for the next one, exact
 * when Android allows it, and the notice they share with the reminders by state ([UserReminders.post]). Everything
 * happens on the phone. The agent sees only how many there are ([UserReminders.count]).
 */
internal object TimeReminders {
  const val ACTION_TICK = "com.example.phone.TIME_REMINDER_TICK"
  const val ACTION_DONE = "com.example.phone.TIME_REMINDER_DONE"
  const val ACTION_SNOOZE = "com.example.phone.TIME_REMINDER_SNOOZE"
  const val NOT_DELETED = "No se pudo eliminar el recordatorio. Probá de nuevo."
  private const val NOT_SAVED = "No se pudo guardar el recordatorio."
  private const val EXTRA_ID = "reminder"
  private const val EXTRA_DUE = "due"
  private const val NOTIFICATION = 87_001
  /** From here on the notice says the hour it was for. */
  private const val LATE_MILLIS = 5 * 60_000L

  /** The real time; tests replace it. */
  internal var clock: () -> Long = System::currentTimeMillis

  /** 1.98.0: what Android's backup kept comes back first; throws when it could not. */
  private fun book(app: Context): TimeReminderBook { com.example.backup.AndroidCopies.ready(app); return rawBook(app) }

  /** For the restoration itself ([com.example.backup.AndroidCopies]). */
  internal fun rawBook(app: Context) = TimeReminderBook(File(app.noBackupFilesDir, TimeReminderBook.FILE), Notices(app),
    { at -> arm(app, at) }, clock, ZoneId::systemDefault, { com.example.backup.AndroidCopies.changed(app) }, { EventReminderCalendar.locate(app, it) })

  /** Those still to be told, the next one first. Empty when they cannot be read. */
  fun all(context: Context): List<TimeReminder> = runCatching { book(context.applicationContext).all() }
    .onFailure(::storage).getOrDefault(emptyList()).sortedBy { it.instant(ZoneId.systemDefault()) }

  /** «Sacar la basura · mañana, mié 23/12, a las 20:00». */
  fun title(reminder: TimeReminder, now: Long = clock()): String {
    val zone = TimeZone.getDefault()
    val local = reminder.local(zone.toZoneId())
    val time = "a las " + ClockTime.Exact(local.hour, local.minute).canonical()
    if (reminder.monthDay != null || reminder.times.isNotEmpty())
      return "${reminder.text.replaceFirstChar(Char::titlecase)} · ${TimeReminderText.rule(reminder.days, reminder.monthDay, reminder.hours)}"
    return "${reminder.text} · " + if (reminder.repeats) "${TimeReminderText.repetition(reminder.days)} $time"
      else "${TimeReminderText.day(local.toLocalDate(), now, zone)} $time" + reminder.event?.let { " (${EventReminders.describe(it)})" }.orEmpty()
  }

  /** 1.114.0: «Próximo aviso: hoy a las 16:00», for those whose rule does not say it. */
  fun next(reminder: TimeReminder, now: Long = clock()): String? = if (reminder.monthDay == null && reminder.times.isEmpty()) null
    else "Próximo aviso: ${TimeReminderText.moment(reminder.date, reminder.time, now, TimeZone.getDefault())}."

  /** What keeps every reminder from being shown, and how to fix it. */
  fun blocker(app: Context): String? {
    if (!UserReminders.canNotify(app)) return UserReminders.NO_NOTIFICATIONS
    val channel = app.getSystemService(NotificationManager::class.java)?.getNotificationChannel(UserReminders.CHANNEL)
    return if (channel?.importance == NotificationManager.IMPORTANCE_NONE) "Las notificaciones «Insto · recordatorios» están apagadas. " +
      "Activalas en Ajustes de Android → Apps → Insto → Notificaciones." else null
  }

  /** Without exact alarms it still works, late. */
  fun warning(app: Context): String? =
    if (app.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true) null
    else "Puede llegar con demora: falta el permiso de alarmas exactas. Activalo en Ajustes de Android → Apps → Insto → Alarmas y recordatorios."

  fun problem(app: Context): String? = blocker(app) ?: warning(app)

  /** Saves [draft] once the person confirmed it. Null when saved; else why not. */
  fun save(context: Context, draft: TimeReminderDraft): String? =
    save(context, draft.reminders { UUID.randomUUID().toString() })

  /** 1.106.0: one that hangs from an event of the calendar. */
  fun save(context: Context, draft: EventReminderDraft): String? =
    save(context, listOf(draft.reminder(UUID.randomUUID().toString(), ZoneId.systemDefault())))

  /** All of [reminders] or none. */
  private fun save(context: Context, reminders: List<TimeReminder>): String? {
    val app = context.applicationContext
    blocker(app)?.let { return it }
    if (reminders.any { !it.repeats && it.instant(ZoneId.systemDefault()) <= clock() }) return "Esa hora ya pasó. No guardé el recordatorio."
    val saved = runCatching { book(app).add(reminders) }.onFailure(::storage).getOrElse { return NOT_SAVED }
    if (!saved) return "$NOT_SAVED El máximo es ${TimeReminderBook.MAX} recordatorios con hora."
    counted(app)
    // The event may have moved while the person looked at the card.
    if (reminders.any { it.event != null }) refreshSoon(app)
    return null
  }

  fun delete(context: Context, id: String): Boolean {
    val app = context.applicationContext
    return runCatching { book(app).remove(id) }.onFailure(::storage).getOrDefault(false).also { if (it) counted(app) }
  }

  /** From a backup. False when they do not fit; throws when they could not be written. */
  fun put(context: Context, items: List<TimeReminder>, replace: Boolean): Boolean {
    val app = context.applicationContext
    return book(app).put(items, replace).also { if (it) { counted(app); if (items.any { item -> item.event != null }) refreshSoon(app) } }
  }

  /** Tells what is due and arms the next one. Off the main thread. */
  fun refresh(context: Context) {
    val app = context.applicationContext
    val told = runCatching { book(app).refresh() }.onFailure(::storage).getOrDefault(0)
    if (told > 0) counted(app)
    runCatching { EventReminderCalendar.watch(app, all(app).any { it.event != null }) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  fun refreshSoon(context: Context) {
    val app = context.applicationContext
    com.example.BackgroundScope.scope.launch { refresh(app) }
  }

  /** [UserReminderReceiver]'s broadcasts about these reminders. Off the main thread. */
  fun receive(app: Context, intent: Intent) {
    val id = intent.getStringExtra(EXTRA_ID)
    val due = intent.getLongExtra(EXTRA_DUE, 0L)
    when (intent.action) {
      ACTION_DONE -> if (id != null) {
        cancel(app, id)
        runCatching { book(app).told(id, due) }.onFailure(::storage)
        // Another hour of the same one may have come meanwhile.
        refresh(app)
      }
      ACTION_SNOOZE -> {
        val text = intent.getStringExtra(UserReminders.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        // Saved first: if it cannot be, the notice stays.
        if (id != null && text != null) runCatching { book(app).snooze(id, text, due, UserReminders.SNOOZE_MINUTES) }
          .onFailure(::storage).onSuccess { cancel(app, id); counted(app); refresh(app) }
      }
      else -> {
        runCatching { Punctuality.observe(app, intent, Punctuality.Kind.REMINDER) }
        refresh(app)
      }
    }
  }

  private fun tag(id: String) = "time-reminder:$id"

  private fun cancel(app: Context, id: String) {
    app.getSystemService(NotificationManager::class.java)?.cancel(tag(id), NOTIFICATION)
  }

  private fun arm(app: Context, at: Long?) {
    val manager = app.getSystemService(AlarmManager::class.java) ?: return
    val intent = Intent(app, UserReminderReceiver::class.java).setAction(ACTION_TICK)
    if (at == null) {
      PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let(manager::cancel)
      return
    }
    fun pending(exact: Boolean) = PendingIntent.getBroadcast(app, 0, Punctuality.tag(intent, at, exact),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val exact = manager.canScheduleExactAlarms() &&
      runCatching { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(true)) }.isSuccess
    if (!exact) runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(false)) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  private class Notices(private val app: Context) : TimeReminderBook.Notices {
    override fun showing(reminder: TimeReminder, due: Long): Boolean = runCatching {
      app.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
        .any { it.tag == tag(reminder.id) && (reminder.event != null || it.notification.extras.getLong(EXTRA_DUE) == due) }
    }.getOrDefault(false)

    override fun show(reminder: TimeReminder, due: Long): Boolean = show(reminder, due, reminder.event?.let { EventReminders.describe(it).replaceFirstChar(Char::uppercase) })

    override fun showWithoutEvent(reminder: TimeReminder, due: Long): Boolean =
      show(reminder, due, "El evento «${reminder.event?.title}» ya no está en tu calendario. Te aviso a la hora que tenía.")

    private fun show(reminder: TimeReminder, due: Long, about: String?): Boolean {
      if (blocker(app) != null) return false
      fun action(action: String, slot: String) = PendingIntent.getBroadcast(app, 0,
        Intent(app, UserReminderReceiver::class.java).setAction(action).setData(Uri.fromParts("insto-reminder", "${reminder.id}/$due", slot))
          .putExtra(EXTRA_ID, reminder.id).putExtra(EXTRA_DUE, due).putExtra(UserReminders.EXTRA_TEXT, reminder.text),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      val now = clock()
      val title = if (now - due < LATE_MILLIS) "Recordatorio" else reminder.local(ZoneId.systemDefault()).let {
        "Era para ${TimeReminderText.day(it.toLocalDate(), now, TimeZone.getDefault())} a las ${ClockTime.Exact(it.hour, it.minute).canonical()}"
      }
      return UserReminders.post(app, tag(reminder.id), NOTIFICATION, listOfNotNull(reminder.text, about).joinToString("\n"), title, action(ACTION_DONE, "done"), action(ACTION_SNOOZE, "snooze")) {
        setWhen(due); setShowWhen(true)
        addExtras(android.os.Bundle().apply { putLong(EXTRA_DUE, due) })
        // Swiped away is seen, as «Hecho».
        setDeleteIntent(action(ACTION_DONE, "dismissed"))
      } == null
    }
  }

  /** The agent's catalog says how many reminders there are, never their text. */
  private fun counted(app: Context) { runCatching { InstinctCatalogPublisher.changed(app) } }

  private fun storage(error: Throwable) = SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
}
