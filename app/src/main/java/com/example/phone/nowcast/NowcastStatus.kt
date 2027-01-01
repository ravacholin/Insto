package com.example.phone.nowcast

import com.example.phone.HealthCode
import com.example.speech.StoredKey
import java.time.Instant
import java.time.ZoneId

/**
 * How «Lluvia inminente» is doing (1.118.0), from what is already saved: Ajustes and the Centro de salud read the same
 * words. It asks nothing, and says neither a key nor a place: only which radar is in use.
 */
internal data class NowcastStatus(val code: HealthCode, val headline: String, val lines: List<Pair<Line, String>>, val problems: List<Problem>) {
  enum class Line(val label: String) {
    ANSWERED("Última consulta con respuesta"), NEXT("Próxima consulta"), MODE("Ritmo"), DELAY("Demora de Android"), RUNS("Ejecuciones"),
    PLACE("Ubicación"), RAINBOW("Rainbow"), RADAR("Radar"), DOWNLOADS("Descargas del radar"), NOTICES("Notificaciones"), USAGE("Consultas"), DATA("Datos de Rainbow"), ERROR("Último error"), SHADOW("Reglas en sombra")
  }

  /** What the person can fix, each with its button (`HealthFixes.nowcast`). */
  enum class Problem(val text: String) {
    KEY("Rainbow no tiene una clave que funcione."),
    PERMISSION("Falta el permiso de notificaciones: los avisos no se ven."),
    APP("Las notificaciones de Insto están apagadas en Android."),
    CHANNEL("La categoría «${RainNoticeChannel.NAME}» está bloqueada en Android."),
    LOCATION("Falta el permiso de ubicación: consulta por tu localidad habitual."),
    LOCATION_ALWAYS("La ubicación no está permitida todo el tiempo: con Insto cerrado consulta por tu localidad habitual."),
    EXACT_ALARMS("Sin alarmas exactas, Android puede demorar las consultas."),
  }

  fun line(line: Line): String? = lines.firstOrNull { it.first == line }?.second

  /** All it is made of. [location] and [always]: the two permissions of the position. */
  data class Input(val key: StoredKey.Status, val on: Boolean, val state: NowcastState, val hours: NowcastHours, val gate: NoticeGate,
    val location: Boolean = true, val always: Boolean = true, val exact: Boolean = true, val online: Boolean = true,
    val recording: NowcastRecording = NowcastRecording(), val now: Long, val zone: ZoneId)

  companion object {
    /** An answer this old still shows that it works: three checks at the calm pace. */
    const val RECENT = 3 * NowcastRules.CALM

    fun of(input: Input): NowcastStatus = with(input) {
      val problems = if (!on) listOfNotNull(Problem.KEY.takeIf { key == StoredKey.Status.UNREADABLE || state.keyRejected && key == StoredKey.Status.PRESENT }) else listOfNotNull(
        Problem.KEY.takeIf { key != StoredKey.Status.PRESENT || state.keyRejected },
        when (gate) {
          NoticeGate.OPEN -> null
          NoticeGate.PERMISSION -> Problem.PERMISSION
          NoticeGate.APP -> Problem.APP
          NoticeGate.CHANNEL -> Problem.CHANNEL
        },
        if (!location) Problem.LOCATION else Problem.LOCATION_ALWAYS.takeIf { !always },
        Problem.EXACT_ALARMS.takeIf { !exact })
      val (code, headline) = judged()
      NowcastStatus(code, headline, if (on || key != StoredKey.Status.MISSING) lines() else emptyList(), problems)
    }

    private fun Input.judged(): Pair<HealthCode, String> = when {
      key == StoredKey.Status.MISSING -> HealthCode.DISABLED to "Sin clave de Rainbow."
      key == StoredKey.Status.UNREADABLE -> HealthCode.CREDENTIAL_UNREADABLE to "No se pudo leer la clave guardada."
      state.keyRejected -> HealthCode.CREDENTIAL_REJECTED to "Rainbow rechazó la clave."
      !on -> if (online) HealthCode.PREFLIGHT to "Aviso apagado. La clave se usa para «¿Cuándo llueve?»." else HealthCode.OFFLINE to "Aviso apagado y sin Internet."
      gate == NoticeGate.PERMISSION -> HealthCode.PERMISSION to "No se pueden mostrar los avisos: ${gate.problem}"
      gate != NoticeGate.OPEN -> HealthCode.SYSTEM to "No se pueden mostrar los avisos: ${gate.problem}"
      !hours.open(now, zone) -> HealthCode.PAUSED to "En pausa por horario."
      state.pausedUntil > now -> (if (state.pausedBy == NowcastError.CAP) HealthCode.LIMITED else HealthCode.RATE_LIMIT) to "En pausa por el límite de consultas."
      answered() -> HealthCode.VERIFIED to "Funciona: Rainbow respondió hace poco y los avisos se pueden mostrar."
      !online -> HealthCode.OFFLINE to "Sin Internet."
      state.error != null -> code(state.error) to "Sin una respuesta reciente. ${state.error.text}"
      else -> HealthCode.PREFLIGHT to "Todavía sin una respuesta reciente que lo confirme."
    }

    private fun Input.answered() = state.answeredAt > 0 && now - state.answeredAt in 0..RECENT

    private fun code(error: NowcastError) = when (error) {
      NowcastError.KEY -> HealthCode.CREDENTIAL_REJECTED
      NowcastError.QUOTA -> HealthCode.RATE_LIMIT
      NowcastError.NO_COVERAGE, NowcastError.CAP, NowcastError.NO_PLACE -> HealthCode.LIMITED
      NowcastError.NETWORK -> HealthCode.NETWORK
      NowcastError.SERVER -> HealthCode.PROVIDER_DOWN
      NowcastError.MALFORMED -> HealthCode.RESPONSE
      NowcastError.TIMEOUT -> HealthCode.TIMEOUT
    }

    private fun Input.lines(): List<Pair<Line, String>> {
      fun moment(at: Long) = NowcastText.moment(at, now, zone)
      val usage = state.usage.at(Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
      return listOfNotNull(
        Line.ANSWERED to if (state.answeredAt > 0) moment(state.answeredAt) else "todavía ninguna",
        if (!on) null else Line.NEXT to when {
          state.nextCheckAt <= 0 -> "sin programar"
          state.nextCheckAt < now -> "demorada: estaba prevista ${moment(state.nextCheckAt)}"
          else -> moment(state.nextCheckAt)
        },
        if (!on) null else Line.MODE to if (state.attentive) "atento, cada 10 minutos" else "tranquilo, cada 20 minutos",
        delay()?.let { Line.DELAY to it },
        runs()?.let { Line.RUNS to it },
        place()?.let { Line.PLACE to it },
        Line.RAINBOW to when {
          state.keyRejected -> "clave rechazada"
          state.pausedUntil > now -> "en pausa hasta ${NowcastText.moment(state.pausedUntil, now, zone, "")}"
          state.last?.let { state.uncoveredUntil(it.point, now) } != null -> "sin cobertura donde estás"
          answered() -> "responde"
          state.answeredAt > 0 -> "sin respuestas recientes"
          else -> "sin respuestas todavía"
        },
        if (!on) null else Line.RADAR to radar(),
        downloads()?.let { Line.DOWNLOADS to it },
        if (!on) null else Line.NOTICES to (gate.problem ?: "habilitadas, con la categoría «${RainNoticeChannel.NAME}»"),
        Line.USAGE to "hoy ${usage.dayCount} de ${NowcastRules.DAY_MAX}, este mes ${NowcastLog.grouped(usage.monthCount)} de ${NowcastLog.grouped(NowcastRules.MONTH_MAX)}" +
          if (usage.dated > 0) " · ${usage.repeated} de ${usage.dated} trajeron los mismos datos" else "",
        if (usage.compared == 0) null else Line.DATA to "en ${usage.compared} comparaciones del mes, ${usage.changed} ${if (usage.changed == 1) "cambió" else "cambiaron"} con el mismo identificador y " +
          "${usage.unchanged} ${if (usage.unchanged == 1) "siguió igual" else "siguieron iguales"} con otro",
        state.error?.let { Line.ERROR to "${moment(state.errorAt)}: ${it.text}" },
        if (!on) null else Line.SHADOW to NowcastLabText.shadow(recording))
    }

    /** From when the alarm was due to when it ran, in the last [NowcastRules.RUNS_MAX] runs. */
    private fun Input.delay(): String? {
      val late = state.runs.filter { it.plannedAt > 0 }.map { (it.startedAt - it.plannedAt).coerceAtLeast(0) / NowcastRules.MINUTE }
      if (late.isEmpty()) return null
      return "la última, ${minutes(late.last())}; la mayor de ${late.size}, ${minutes(late.max())}"
    }
    private fun minutes(minutes: Long) = if (minutes < 1) "menos de 1 min" else "$minutes min"

    private fun Input.runs(): String? {
      if (state.runs.isEmpty()) return null
      // One that began and has had its time is not running any more: the process died on the way.
      val cut = state.runs.count { it.endedAt == null && now - it.startedAt > RainNowcastReceiver.WORK_MILLIS }
      fun some(result: NowcastState.Run.Result, text: String) = state.runs.count { it.result == result }.takeIf { it > 0 }?.let { "$it $text" }
      return listOfNotNull("${state.runs.size} guardadas", some(NowcastState.Run.Result.ASKED, "con consulta"), some(NowcastState.Run.Result.RADAR, "solo con el radar"), some(NowcastState.Run.Result.ERROR, "con error"),
        some(NowcastState.Run.Result.TIMEOUT, "sin tiempo"), "$cut ${if (cut == 1) "interrumpida" else "interrumpidas"}").joinToString(" · ")
    }

    private fun Input.place(): String? = state.last?.let { last ->
      if (last.home == true) "tu localidad habitual"
      else "del teléfono, ${if (last.approximate) "aproximada" else "precisa"}, de hace ${minutes((now - last.positionedAt).coerceAtLeast(0) / NowcastRules.MINUTE)}"
    }

    /** What the radar's images took today and, when there were any, the day before. */
    private fun Input.downloads(): String? {
      val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
      fun day(date: java.time.LocalDate) = state.radarUse.firstOrNull { it.day == date.toString() }
        ?.let { "${it.frames} ${if (it.frames == 1) "cuadro" else "cuadros"}, ${size(it.bytes)}" }
      return listOfNotNull(day(today)?.let { "hoy $it" }, day(today.minusDays(1))?.let { "ayer $it" }).takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
    /** «850 kB», «3,2 MB». */
    private fun size(bytes: Long) = if (bytes < 1_000_000) "${(bytes + 500) / 1_000} kB" else ((bytes + 50_000) / 100_000).let { "${it / 10},${it % 10} MB" }

    private fun Input.radar(): String = NowcastText.radar(state.radar, now, zone).removeSuffix(".") +
      (state.radar?.takeIf { it.radar != null && it.frameAt > 0 }?.let { " · calidad ${it.quality.text}, de hace ${minutes((now - it.frameAt).coerceAtLeast(0) / NowcastRules.MINUTE)}" } ?: "")
  }
}
