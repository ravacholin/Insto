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

  /** «01», «12»: a section's number in its tab (1.65.0). */
  fun sectionNumber(number: Int): String = String.format(Locale.ROOT, "%02d", number)

  /** «02 — PARA DECIDIR · 3» (1.65.0): what a numbered label shows; TalkBack keeps [spokenLabel], without the number. */
  fun numberedLabel(number: Int, text: String, count: Count?): String = "${sectionNumber(number)} — ${label(text, count)}"

  /**
   * The numbers of a tab's sections (1.65.0): [starts] says, row by row, which rows open a section; each of those gets
   * the next number from 1, the rest null. Only what is shown counts, so without AHORA «Para decidir» is 01.
   */
  fun sectionNumbers(starts: List<Boolean>): List<Int?> {
    var next = 0
    return starts.map { if (it) ++next else null }
  }

  /** «Para decidir, 3 pendientes», as TalkBack reads the label. */
  fun spokenLabel(text: String, count: Count?): String {
    val title = text.lowercase(spanish).replaceFirstChar { it.titlecase(spanish) }
    return if (count == null) title else "$title, ${count.spoken}"
  }

  private fun weekday(date: LocalDate): String =
    date.dayOfWeek.getDisplayName(TextStyle.FULL, spanish).replaceFirstChar { it.titlecase(spanish) }

  /** «Jueves 10». */
  fun dayTitle(date: LocalDate): String = "${weekday(date)} ${date.dayOfMonth}"

  private fun month(date: LocalDate): String = date.month.getDisplayName(TextStyle.FULL, spanish)

  /** HOY's kicker (1.65.0): «JUEVES · DICIEMBRE». */
  fun dayKicker(date: LocalDate): String =
    "${weekday(date).uppercase(spanish)} · ${month(date).uppercase(spanish)}"

  /** HOY's date as one heading for TalkBack (1.65.0): «Jueves 10 de diciembre». */
  fun spokenDate(date: LocalDate): String = "${dayTitle(date)} de ${month(date)}"

  /**
   * A time in the hanging column (1.65.0): as it is when it fits [width] characters («18:05», «recién»), else broken at
   * its first space into two lines («ayer» / «18:05», «hace» / «12 min»), so the column never widens.
   */
  fun hangingLines(time: String, width: Int = HANGING_WIDTH): List<String> {
    val space = time.indexOf(' ')
    if (time.length <= width || space <= 0) return listOf(time)
    return listOf(time.substring(0, space), time.substring(space + 1))
  }

  /** How many mono characters the hanging time column holds ([rememberHoursWidth] measures them). */
  const val HANGING_WIDTH = 6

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

  /** 1.82.0 (Carbon Main): the masthead's date beside the clock, in mono capitals: «DOM 13 DIC». */
  fun mastheadDate(date: LocalDate): String =
    "${weekday(date).take(3)} ${date.dayOfMonth} ${month(date).take(3)}".uppercase(spanish)

  /**
   * 1.82.0: the masthead's context under its date, from what the page already counts: «2 EN CURSO · 1 POR DECIDIR»;
   * «SIN PENDIENTES» when nothing runs and nothing waits. The same words, in lower case, for TalkBack.
   */
  fun mastheadContext(running: Int, deciding: Int): String =
    listOfNotNull(running.takeIf { it > 0 }?.let { "$it en curso" }, deciding.takeIf { it > 0 }?.let { "$it por decidir" })
      .joinToString(" · ").ifEmpty { "sin pendientes" }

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

  /** The transport of an order, short and in capitals for the mono line: «TIMBRE», «BUZÓN», «SLACK» (and «WA» for old WhatsApp rows). */
  fun transport(transport: ExecutionTransport): String = when (transport) {
    ExecutionTransport.PUSH -> "TIMBRE"
    ExecutionTransport.PUSH_REFERENCE -> "TIMBRE·REF"
    ExecutionTransport.POLL -> "BUZÓN"
    ExecutionTransport.WHATSAPP -> "WA"
    ExecutionTransport.SLACK -> "SLACK"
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

  /**
   * A log row's state as Inicio shows it, in mono (1.65.0): «OK», «ENVIADO» (after a drawn ↗, which JetBrains Mono does
   * not have), «FALLÓ», «SIN VERIFICAR». TalkBack keeps the status' own words.
   */
  fun statusMark(status: com.example.ui.RecentActions.Status): String = when (status) {
    com.example.ui.RecentActions.Status.DONE -> "OK"
    com.example.ui.RecentActions.Status.HANDED_OFF -> "ENVIADO"
    com.example.ui.RecentActions.Status.FAILED -> "FALLÓ"
    com.example.ui.RecentActions.Status.UNKNOWN -> "SIN VERIFICAR"
    com.example.ui.RecentActions.Status.RUNNING -> "EN CURSO"
  }

  /** 1.66.0: the Bitácora's own marks; the hand-off keeps its drawn arrow (null here). */
  fun statusGlyph(status: com.example.ui.RecentActions.Status): String? = when (status) {
    com.example.ui.RecentActions.Status.DONE -> "✓"
    com.example.ui.RecentActions.Status.HANDED_OFF -> null
    com.example.ui.RecentActions.Status.FAILED -> "✕"
    com.example.ui.RecentActions.Status.UNKNOWN -> "◌"
    com.example.ui.RecentActions.Status.RUNNING -> "…"
  }

  /**
   * 1.67.0: the Bitácora's second line, where the action went: «Música», «Reloj», «Calendario». Null for what has no
   * clear place ([com.example.ui.ActionIcon.OTHER]).
   */
  fun logSource(icon: com.example.ui.ActionIcon): String? = when (icon) {
    com.example.ui.ActionIcon.TIMER, com.example.ui.ActionIcon.ALARM -> "Reloj"
    com.example.ui.ActionIcon.VOLUME -> "Volumen"
    com.example.ui.ActionIcon.BRIGHTNESS -> "Pantalla"
    com.example.ui.ActionIcon.TORCH -> "Linterna"
    com.example.ui.ActionIcon.MEDIA -> "Música"
    com.example.ui.ActionIcon.MODE -> "Modos"
    com.example.ui.ActionIcon.EVENT, com.example.ui.ActionIcon.CALENDAR -> "Calendario"
    com.example.ui.ActionIcon.WEATHER -> "Clima"
    com.example.ui.ActionIcon.APP -> "Apps"
    com.example.ui.ActionIcon.MAP -> "Mapas"
    com.example.ui.ActionIcon.REMOTE -> "Control remoto"
    com.example.ui.ActionIcon.ROUTINE -> "Rutina"
    com.example.ui.ActionIcon.OTHER -> null
  }

  /** A log row for TalkBack, in reading order (1.65.0): «Linterna encendida, 18:05, Hecho, 3 veces». */
  fun logRow(title: String, time: String, status: String, count: Int = 1, stale: Boolean = false, pinned: Boolean = false): String =
    listOfNotNull(title, time, status, count.takeIf { it > 1 }?.let { "$it veces" },
      "su fecha ya pasó".takeIf { stale }, "fijada".takeIf { pinned }).joinToString(", ")

  /** «+ 3 ejecuciones» / «− ocultar» (1.65.0), the mono toggle under a repeated row. */
  fun runsToggle(count: Int, expanded: Boolean): String = if (expanded) "− ocultar" else "+ $count ejecuciones"

  fun questionsWaiting(value: Int): String = if (value == 1) "1 pregunta esperando" else "$value preguntas esperando"

  /** 1.66.0: «1 ACCIÓN», «3 ACCIONES», under a routine or scene in the library. */
  fun actions(count: Int): String = if (count == 1) "1 ACCIÓN" else "$count ACCIONES"

  /**
   * 1.66.0: the library's columns: 3 from 600 dp, 2 on a phone, 1 on a narrow screen (under 340 dp) or with text over
   * 130 %, so the names keep room to be read.
   */
  fun libraryColumns(widthDp: Int, fontScale: Float): Int = when {
    widthDp < 340 || fontScale > 1.3f -> 1
    widthDp >= 600 -> 3
    else -> 2
  }
}
