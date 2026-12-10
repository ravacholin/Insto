package com.example.ui.screens

import com.example.phone.ExecutionTransport
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Inicio's own short texts (1.64.0): pure, so they are tested on the JVM. */
internal object InicioText {
  private val spanish: Locale = Locale.forLanguageTag("es-AR")

  /** A section's count: «3» shown after its label in mono, «3 pendientes» for TalkBack. */
  data class Count(val shown: String, val spoken: String)

  /** Null when there is nothing to count (0) or the number is not known yet. */
  fun count(value: Int?, suffix: String? = null, spoken: (Int) -> String = ::pending): Count? =
    value?.takeIf { it > 0 }?.let { Count(listOfNotNull(it.toString(), suffix).joinToString(" "), spoken(it)) }

  fun pending(value: Int): String = if (value == 1) "1 pendiente" else "$value pendientes"

  /** «PARA DECIDIR · 3». */
  fun label(text: String, count: Count?): String = if (count == null) text else "$text · ${count.shown}"

  /** «Para decidir, 3 pendientes», as TalkBack reads the label. */
  fun spokenLabel(text: String, count: Count?): String {
    val title = text.lowercase(spanish).replaceFirstChar { it.titlecase(spanish) }
    return if (count == null) title else "$title, ${count.spoken}"
  }

  private fun weekday(date: LocalDate): String =
    date.dayOfWeek.getDisplayName(TextStyle.FULL, spanish).replaceFirstChar { it.titlecase(spanish) }

  /** «Jueves 10». */
  fun dayTitle(date: LocalDate): String = "${weekday(date)} ${date.dayOfMonth}"

  /** «Jue 10»: the first three letters, without the abbreviation's dot some locales add. */
  fun dayShort(date: LocalDate): String = "${weekday(date).take(3)} ${date.dayOfMonth}"

  /** «18:05». */
  fun clock(at: Long, zone: ZoneId): String {
    val time = Instant.ofEpochMilli(at).atZone(zone)
    return String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)
  }

  fun clockDescription(clock: String): String = "Insto, son las $clock"

  /** «24,3 °C» → «24°», «−0,4 °C» → «0°», «-2,6 °C» → «−3°». Null when the text has no number. */
  fun temperature(headline: String?): String? {
    val match = Regex("([-−]?)\\s*(\\d+(?:[.,]\\d+)?)").find(headline ?: return null) ?: return null
    val magnitude = BigDecimal(match.groupValues[2].replace(',', '.')).setScale(0, RoundingMode.HALF_UP)
    val negative = match.groupValues[1].isNotEmpty() && magnitude.signum() != 0
    return (if (negative) "−" else "") + magnitude.toPlainString() + "°"
  }

  /** «24°» → «24 grados», for TalkBack. */
  fun spokenTemperature(shown: String): String =
    "Temperatura actual, " + shown.removeSuffix("°").replace('−', '-').let { if (it == "1") "1 grado" else "$it grados" }

  /** The line that stays under the tabs once HOY scrolls away: «Jue 10 · 28° · 2 en curso». */
  fun compactLine(date: LocalDate, temperature: String?, running: Int): String =
    listOfNotNull(dayShort(date), temperature, running.takeIf { it > 0 }?.let { "$it en curso" }).joinToString(" · ")

  /**
   * When something happened, as Inicio says it: «recién», «hace 4 min», «hoy 9:15», «ayer 18:30», «lun 18:30», and
   * «10/12» after a week. A time in the future (a clock that moved back) reads «recién».
   */
  fun relative(at: Long, now: Long, zone: ZoneId): String {
    val minutes = (now - at) / 60_000L
    if (minutes < 1) return "recién"
    if (minutes < 60) return "hace $minutes min"
    val then = Instant.ofEpochMilli(at).atZone(zone)
    val days = ChronoUnit.DAYS.between(then.toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    val time = String.format(Locale.ROOT, "%02d:%02d", then.hour, then.minute)
    return when {
      days <= 0L -> "hoy $time"
      days == 1L -> "ayer $time"
      days < 7L -> "${weekday(then.toLocalDate()).take(3).lowercase(spanish)} $time"
      else -> String.format(Locale.ROOT, "%02d/%02d", then.dayOfMonth, then.monthValue)
    }
  }

  /** The transport of an order, short and in capitals for the mono line: «TIMBRE», «BUZÓN», «WA». */
  fun transport(transport: ExecutionTransport): String = when (transport) {
    ExecutionTransport.PUSH -> "TIMBRE"
    ExecutionTransport.PUSH_REFERENCE -> "TIMBRE·REF"
    ExecutionTransport.POLL -> "BUZÓN"
    ExecutionTransport.WHATSAPP -> "WA"
    ExecutionTransport.SCHEDULE -> "PROG"
    ExecutionTransport.TRIGGER -> "DISP"
    ExecutionTransport.RECURRENCE -> "REC"
    ExecutionTransport.DECISION -> "DEC"
    ExecutionTransport.CONTEXT -> "LOCAL"
    ExecutionTransport.RESTORE -> "REST"
    ExecutionTransport.LEGACY -> "1.19"
    ExecutionTransport.PLAN -> "PLAN"
    ExecutionTransport.UNDO -> "DESH"
    ExecutionTransport.PANEL -> "PANEL"
  }

  /** Instinct's state in one line: «timbre activo · órdenes activadas · última hace 4 min». */
  fun instinctStatus(doorbell: Boolean, doorbellError: Boolean, orders: Boolean, lastAt: Long?, now: Long, zone: ZoneId): String =
    listOfNotNull(
      when {
        doorbellError -> "timbre con error"
        doorbell -> "timbre activo"
        else -> "timbre inactivo"
      },
      if (orders) "órdenes activadas" else "órdenes desactivadas",
      lastAt?.let { "última " + relative(it, now, zone) },
    ).joinToString(" · ")

  fun questionsWaiting(value: Int): String = if (value == 1) "1 pregunta esperando" else "$value preguntas esperando"
}
