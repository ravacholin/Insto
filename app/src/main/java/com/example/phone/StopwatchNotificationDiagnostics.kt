package com.example.phone

import com.example.ui.NowStrip
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 1.60.4, made passive in 1.62.0: what the last passes of [LiveUpdatePublisher.publish] did with the stopwatch's
 * notification (ID 53): the plan and notify()'s outcome. Pure: the record and its Spanish text. [StopwatchNotificationLog]
 * keeps it. Nothing here waits, reads the active notifications or posts test copies.
 * See docs/NOTIFICACIONES-EN-CURSO.md, «Diagnóstico del cronómetro».
 */
object StopwatchNotificationDiagnostics {
  /** One [LiveUpdatePublisher.publish] pass, for the 53. [notify]: null when notify() was not called. */
  data class Pass(
    val at: Long,
    val thread: String,
    val plan: String,
    val notify: String?,
    val cancelled: Boolean,
  ) {
    val posted: Boolean get() = notify != null
    val failed: Boolean get() = notify != null && notify != OK
  }

  const val OK = "ok"

  /** notify()'s outcome: «ok» or the exception's class and message. */
  fun notifyResult(error: Throwable?): String =
    if (error == null) OK else "${error::class.java.simpleName}: ${error.message?.take(160) ?: "sin mensaje"}"

  /** Why the plan for the 53 is null, from what [LiveUpdatePublisher.publish] had; null when there is a plan. */
  fun whyNoPlan(status: LiveUpdatePlan.Status, settings: LiveUpdatePlan.Settings, stopwatch: List<NowStrip.Item>, now: Long): String? = when {
    !settings.enabled || status != LiveUpdatePlan.Status.OK -> status.text
    stopwatch.isEmpty() -> "no hay cronómetro en «Ahora»"
    !settings.stopwatch -> "el interruptor «Cronómetro en las notificaciones» está apagado"
    stopwatch.none { LiveUpdatePlan.eligible(it, now, settings) } -> "el cronómetro no está en marcha ni en pausa"
    else -> null
  }

  /** The plan in a few words: «En marcha · cuenta desde 14:02:10 · 1 acción · sin vencimiento». */
  fun describe(shown: LiveUpdatePlan.Shown, zone: TimeZone = TimeZone.getDefault()): String = listOfNotNull(
    shown.body ?: "sin texto",
    shown.countupFrom?.let { "cuenta desde ${clock(it, zone)}" },
    shown.countdownTo?.let { "cuenta hasta ${clock(it, zone)}" },
    "${shown.actions.size} ${if (shown.actions.size == 1) "acción" else "acciones"}",
    shown.timeoutAt?.let { "vence ${clock(it, zone)}" } ?: "sin vencimiento",
    shown.progress?.let { "con barra" },
  ).joinToString(" · ")

  fun passLine(pass: Pass, zone: TimeZone = TimeZone.getDefault()): String {
    val what = when {
      pass.notify == null && pass.cancelled -> "cancelada (sin plan: ${pass.plan})"
      pass.notify == null -> "sin publicar (${pass.plan})"
      pass.notify == OK -> "publicada, notify() ok (${pass.plan})"
      else -> "notify() falló: ${pass.notify} (${pass.plan})"
    }
    val alsoCancelled = if (pass.notify != null && pass.cancelled) "; la misma pasada la canceló" else ""
    return "${clock(pass.at, zone)} · hilo ${pass.thread} · $what$alsoCancelled"
  }

  /** The Centro de salud's row «Notificación del cronómetro»: the last publication and, if another, the last pass. */
  fun healthLines(lastPublished: Pass?, lastPass: Pass?, zone: TimeZone = TimeZone.getDefault()): List<String> {
    if (lastPublished == null && lastPass == null) return listOf("Todavía no se publicó ni se canceló la notificación del cronómetro.")
    return buildList {
      lastPublished?.let { add("Última publicación: " + passLine(it, zone)) } ?: add("Todavía no se publicó.")
      lastPass?.takeIf { it != lastPublished }?.let { add("Última pasada: " + passLine(it, zone)) }
    }
  }

  fun clock(at: Long, zone: TimeZone = TimeZone.getDefault()): String = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), it.get(Calendar.SECOND)) }
}
