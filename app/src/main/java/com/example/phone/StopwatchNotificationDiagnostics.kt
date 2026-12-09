package com.example.phone

import com.example.ui.NowStrip
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 1.60.4: evidence, on the phone, of what happens to the stopwatch's notification (ID 53). Pure: the records, their
 * Spanish text and the variants of «Probar variantes». [StopwatchNotificationProbe] records and reads Android.
 * See docs/NOTIFICACIONES-EN-CURSO.md, «Diagnóstico del cronómetro».
 */
object StopwatchNotificationDiagnostics {
  /** How long after a publication of the 53 Android's active notifications are read. */
  const val CHECK_AFTER_MS = 2_500L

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

  /** What Android had [CHECK_AFTER_MS] after the publication at [publishedAt]. [found]: the 53, if active. */
  data class Check(
    val at: Long,
    val publishedAt: Long,
    val found: Found?,
    val activeIds: List<Int>,
    val channelImportance: Int?,
    val appEnabled: Boolean?,
  ) {
    val active: Boolean get() = found != null
  }

  data class Found(val flags: Int, val category: String?, val channel: String?, val group: String?)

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

  fun checkLine(check: Check, zone: TimeZone = TimeZone.getDefault()): String {
    val seconds = "%.1f".format(Locale.ROOT, (check.at - check.publishedAt) / 1000.0).replace('.', ',')
    val head = "A los $seconds s de la publicación de las ${clock(check.publishedAt, zone)}"
    val others = if (check.activeIds.isEmpty()) "ninguna" else check.activeIds.sorted().joinToString(", ")
    val context = buildList {
      add("activas de Insto: $others")
      check.channelImportance?.let { add("importancia de la categoría: $it") }
      if (check.appEnabled == false) add("notificaciones de la app desactivadas")
    }.joinToString("; ")
    val found = check.found
    return if (found == null) "$head: la 53 NO está activa ($context)."
    else "$head: la 53 está activa (flags ${flags(found.flags)}; categoría ${found.category ?: "ninguna"}; " +
      "canal ${found.channel ?: "ninguno"}; grupo ${found.group ?: "ninguno"}; $context)."
  }

  /** Flags as «0x62 (ONGOING_EVENT, NO_CLEAR, ONLY_ALERT_ONCE)», with the names Android uses. */
  fun flags(value: Int): String {
    val names = FLAG_NAMES.filter { (bit, _) -> value and bit != 0 }.map { it.second }
    return "0x%x".format(Locale.ROOT, value) + if (names.isEmpty()) "" else " (${names.joinToString(", ")})"
  }

  private val FLAG_NAMES = listOf(
    0x1 to "SHOW_LIGHTS", 0x2 to "ONGOING_EVENT", 0x4 to "INSISTENT", 0x8 to "ONLY_ALERT_ONCE", 0x10 to "AUTO_CANCEL",
    0x20 to "NO_CLEAR", 0x40 to "FOREGROUND_SERVICE", 0x80 to "HIGH_PRIORITY", 0x100 to "LOCAL_ONLY",
    0x200 to "GROUP_SUMMARY", 0x400 to "AUTOGROUP_SUMMARY", 0x800 to "CAN_COLORIZE", 0x1000 to "BUBBLE",
    0x2000 to "NO_DISMISS", 0x4000 to "FSI_REQUESTED_BUT_DENIED", 0x8000 to "USER_INITIATED_JOB",
    0x10000 to "LIFETIME_EXTENDED_BY_DIRECT_REPLY", 0x40000 to "PROMOTED_ONGOING", 0x20000 to "SILENT",
  )

  /** The Centro de salud's row «Notificación del cronómetro»: the last publication, its result and the check. */
  fun healthLines(lastPublished: Pass?, lastPass: Pass?, lastCheck: Check?, zone: TimeZone = TimeZone.getDefault()): List<String> {
    if (lastPublished == null && lastPass == null) return listOf("Todavía no se publicó ni se canceló la notificación del cronómetro.")
    return buildList {
      lastPublished?.let { add("Última publicación: " + passLine(it, zone)) } ?: add("Todavía no se publicó.")
      lastPass?.takeIf { it != lastPublished }?.let { add("Última pasada: " + passLine(it, zone)) }
      lastCheck?.takeIf { lastPublished != null && it.publishedAt == lastPublished.at }?.let { add(checkLine(it, zone)) }
        ?: lastPublished?.takeIf { it.posted }?.let { add("Sin lectura de las notificaciones activas para esa publicación.") }
    }
  }

  /** Said with «Cronómetro en marcha» when Android does not have the 53 a few seconds later; null when it does. */
  fun notActiveReply(check: Check?): String? {
    if (check == null || check.active) return null
    return "Ojo: Android no tiene su notificación activa a los ${CHECK_AFTER_MS / 1000},${CHECK_AFTER_MS % 1000 / 100} s " +
      "de publicarla. Está registrado en el Centro de salud, «Notificación del cronómetro»; ahí «Probar variantes» ayuda a ver por qué."
  }

  /** Said when notify() itself failed for the 53 in the pass after the start. */
  fun failedReply(pass: Pass?): String? = pass?.takeIf { it.failed }?.let { "No pude publicar su notificación (${it.notify})." }

  // «Probar variantes»: the stopwatch's notification, changing one difference with the timer's at a time.

  /**
   * [difference]: the number of the difference with the timer's notification (0: none; the controls). [twice]: posted
   * twice, 150 ms apart, as the stopwatch was until 1.60.0. [afterOther]: right after another test notification, in
   * the same pass.
   */
  enum class Variant(val label: String, val difference: Int, val twice: Boolean = false, val afterOther: Boolean = false) {
    BASE("Igual que la del cronómetro (otro ID, publicada dos veces seguidas)", 0, twice = true),
    ONCE("1 · publicada una sola vez", 1),
    TIMEOUT("2 · con setTimeoutAfter", 2, twice = true),
    COUNTDOWN("3 · cuenta hacia abajo (setWhen en el futuro)", 3, twice = true),
    PROGRESS("4 · con la barra de Android 16 (ProgressStyle)", 4, twice = true),
    ACTIONS("5 · con 3 acciones", 5, twice = true),
    AFTER_OTHER("5 · publicada justo después de otra en la misma pasada", 5, twice = true, afterOther = true),
    TIMER("Control: la de un temporizador, como la 52", 0),
  }

  /** First test ID; each variant adds its ordinal, and the «other» of [Variant.AFTER_OTHER] goes after them. */
  const val TEST_ID = 9_530
  fun testId(variant: Variant) = TEST_ID + variant.ordinal
  val OTHER_ID = TEST_ID + Variant.values().size
  val TEST_IDS: List<Int> get() = Variant.values().map(::testId) + OTHER_ID

  /** How long the test notification «lasts» where a variant needs an end or a total. */
  const val TEST_SPAN_MS = 10 * 60_000L

  /** The stopwatch's plan with [variant]'s one difference; [base] is the plan of a running stopwatch. */
  fun apply(variant: Variant, base: LiveUpdatePlan.Shown, now: Long): LiveUpdatePlan.Shown = when (variant) {
    Variant.BASE, Variant.ONCE, Variant.AFTER_OTHER -> base
    Variant.TIMEOUT -> base.copy(timeoutAt = now + TEST_SPAN_MS)
    Variant.COUNTDOWN -> base.copy(countupFrom = null, countdownTo = now + TEST_SPAN_MS)
    Variant.PROGRESS -> base.copy(progress = LiveUpdatePlan.Progress(TEST_SPAN_MS, 60_000L))
    Variant.ACTIONS -> base.copy(actions = listOf(LiveUpdatePlan.Action.PAUSE, LiveUpdatePlan.Action.ADD_MINUTE, LiveUpdatePlan.Action.CANCEL))
    Variant.TIMER -> timerPlan(now)
  }

  /** A running stopwatch of one minute, as [LiveUpdatePlan.plan] makes it. */
  fun stopwatchPlan(now: Long): LiveUpdatePlan.Shown =
    checkNotNull(LiveUpdatePlan.plan(listOf(NowStrip.stopwatch(running = true, elapsed = 60_000L, now = now)), now, LiveUpdatePlan.Settings()))

  /** A running ten-minute timer, one minute in, as [LiveUpdatePlan.plan] makes it. */
  fun timerPlan(now: Long): LiveUpdatePlan.Shown = checkNotNull(LiveUpdatePlan.plan(
    listOf(NowStrip.Item("prueba", NowStrip.Kind.TIMER, "Prueba", now + TEST_SPAN_MS - 60_000L, totalMs = TEST_SPAN_MS)),
    now, LiveUpdatePlan.Settings()))

  /** One variant's outcome. [skipped]: why it did not run (the bar before Android 16). */
  data class Outcome(val variant: Variant, val active: Boolean, val notify: String = OK, val skipped: String? = null)

  fun outcomeLine(outcome: Outcome): String {
    val result = when {
      outcome.skipped != null -> "no aplica (${outcome.skipped})"
      outcome.notify != OK -> "notify() falló: ${outcome.notify}"
      outcome.active -> "activa"
      else -> "NO activa"
    }
    return "${outcome.variant.label}: $result"
  }

  /** What the run shows, in one line. */
  fun conclusion(outcomes: List<Outcome>): String {
    val ran = outcomes.filter { it.skipped == null }
    val base = ran.firstOrNull { it.variant == Variant.BASE }
    val timer = ran.firstOrNull { it.variant == Variant.TIMER }
    val changes = ran.filter { it.variant.difference > 0 }
    return when {
      ran.isEmpty() -> "No se pudo probar ninguna variante."
      ran.none { it.active } -> "Android no dejó activa ninguna, ni la del temporizador: el problema no está en la forma de la notificación del cronómetro."
      base != null && base.active ->
        "La copia del cronómetro con otro ID quedó activa: Android acepta esa notificación; lo que falla es la 53 o su publicación real (ver «Última publicación»)."
      timer != null && timer.active && changes.any { it.active } ->
        "Sin cambios no queda activa; sí con: ${changes.filter { it.active }.joinToString(" · ") { it.variant.label }}."
      timer != null && timer.active -> "La del temporizador queda activa y ningún cambio por separado salva la del cronómetro: puede hacer falta más de uno."
      else -> "Resultado mixto: ${ran.filter { it.active }.joinToString(" · ") { it.variant.label }} quedaron activas."
    }
  }

  fun clock(at: Long, zone: TimeZone = TimeZone.getDefault()): String = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE), it.get(Calendar.SECOND)) }
}
