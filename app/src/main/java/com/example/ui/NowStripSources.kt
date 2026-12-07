package com.example.ui

import android.content.Context
import com.example.phone.ContextSignal
import com.example.phone.DayBriefing
import com.example.phone.InstinctContextScheduler
import com.example.phone.PanelHistory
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
    val mode = runCatching { TemporaryModeManager(app).read()?.let { it.kind to it.expiresAt } }.getOrNull()
    val entries = runCatching { PanelHistory.recent(app) }.getOrDefault(emptyList())
    val running = DayBriefing.running(entries, mode, now)
    val pending = runCatching { PendingRequestStore.of(app).list() }.getOrDefault(emptyList())
    val reminders = runCatching {
      UserReminders.rules(app).filter { it.enabled && !it.completed && it.expiresAt > now }.map { rule ->
        NowStrip.Reminder(rule.id, UserReminderParser.text(rule), rule.expiresAt,
          place = rule.spec.conditions.any { it.signal == ContextSignal.PLACE || PlaceRules.place(it) != null })
      }
    }.getOrDefault(emptyList())
    return NowStrip.build(running, pending, reminders, now)
  }

  /** «Pausar» a reminder from the strip: the same change as Ajustes → Recordatorios. */
  fun pauseReminder(context: Context, id: String): String =
    runCatching { InstinctContextScheduler.change(context.applicationContext, id, false, RuleOrigin.USER).detail }
      .getOrDefault("No pude pausar el recordatorio.")
}
