package com.example.phone.nowcast

import com.example.phone.HealthCode
import com.example.phone.Punctuality
import com.example.speech.StoredKey
import java.time.Instant
import java.time.ZoneId

/**
 * How «Lluvia inminente» is doing (1.118.0), from what is already saved: Ajustes and the Centro de salud read the same
 * words. It asks nothing, and says neither a key nor a place: only which radar is in use.
 */
internal data class NowcastStatus(val code: HealthCode, val headline: String, val lines: List<Pair<Line, String>>, val problems: List<Problem>) {
  enum class Line(val label: String) {
    RAINBOW("Rainbow"), TRIED("Rainbow, último intento"), FAILED("Rainbow, último fallo"), SHARE("Rainbow, respuestas"), ANSWERED("Rainbow, última respuesta"), NEXT("Rainbow, próxima consulta"), ERROR("Rainbow, último error"),
    RADAR("Radar"), RADAR_TRIED("Radar, último intento"), RADAR_FAILED("Radar, último fallo"), RADAR_SHARE("Radar, respuestas"), RADAR_ANSWERED("Radar, última respuesta"), RADAR_NEXT("Radar, próxima consulta"), DOWNLOADS("Descargas del radar"),
    PUBLISHED("Radar, última imagen publicada"), TAKEN("Radar, última descarga"), LAG("Radar, demora en publicar"), AVAILABLE("Radar, disponibilidad"),
    FAULTS("Radar, fallas de hoy"), SKIPS("Radar, descargas omitidas hoy"),
    UNDELIVERED("Avisos sin entregar"), MANUAL("Última consulta a mano"), MODE("Ritmo"), DELAY("Demora desde la hora prevista"), TIMES("Disparo, espera y trabajo"), RUNS("Ejecuciones"),
    PLACE("Ubicación"), NOTICES("Notificaciones"), STOP("Aviso de que está por parar"), USAGE("Consultas"), DATA("Datos de Rainbow"), SHADOW("Reglas en sombra")
  }

  /** What the person can fix, each with its button (`HealthFixes.nowcast`). */
  enum class Problem(val text: String) {
    NO_KEY("Sin una clave de Rainbow Weather, solo queda el radar."),
    KEY("Rainbow no tiene una clave que funcione."),
    PERMISSION("Falta el permiso de notificaciones: los avisos no se ven."),
    APP("Las notificaciones de Insto están apagadas en Android."),
    CHANNEL("La categoría «${RainNoticeChannel.NAME}» está bloqueada en Android."),
    STOP_CHANNEL("La categoría «${RainStopChannel.NAME}» está bloqueada en Android: «Avisar cuando esté por parar» no se muestra."),
    LOCATION("Falta el permiso de ubicación: consulta por tu localidad habitual."),
    LOCATION_ALWAYS("La ubicación no está permitida todo el tiempo: con Insto cerrado consulta por tu localidad habitual."),
    EXACT_ALARMS("Sin alarmas exactas, Android puede demorar las consultas."),
  }

  fun line(line: Line): String? = lines.firstOrNull { it.first == line }?.second

  /** All it is made of. [location] and [always]: the two permissions of the position. */
  data class Input(val key: StoredKey.Status, val on: Boolean, val state: NowcastState, val hours: NowcastHours, val gate: NoticeGate,
    val location: Boolean = true, val always: Boolean = true, val exact: Boolean = true, val online: Boolean = true,
    val recording: NowcastRecording = NowcastRecording(), val now: Long, val zone: ZoneId,
    /** «Avisar también solo con el radar». */
    val radarAlerts: Boolean = false, val undelivered: Map<NowcastLog.Delivery, Int> = emptyMap(),
    /** «Avisar cuando esté por parar», and whether Android would show it. */
    val stopAlerts: Boolean = false, val stopGate: NoticeGate = NoticeGate.OPEN,
    /** What was measured of the last seven days (1.125.0). */
    val runs: List<NowcastRun> = emptyList())

  companion object {
    /** An answer this old still shows that it works: three checks at the calm pace. */
    const val RECENT = 3 * NowcastRules.CALM
    /** The notices that were not delivered are told for a day (1.119.0). */
    const val TOLD = 24 * 60 * NowcastRules.MINUTE

    fun of(input: Input): NowcastStatus = with(input) {
      val problems = if (!on) listOfNotNull(Problem.KEY.takeIf { key == StoredKey.Status.UNREADABLE || state.keyRejected && key == StoredKey.Status.PRESENT }) else listOfNotNull(
        if (key == StoredKey.Status.MISSING) Problem.NO_KEY else Problem.KEY.takeIf { key == StoredKey.Status.UNREADABLE || state.keyRejected },
        when (gate) {
          NoticeGate.OPEN -> null
          NoticeGate.PERMISSION -> Problem.PERMISSION
          NoticeGate.APP -> Problem.APP
          NoticeGate.CHANNEL -> Problem.CHANNEL
        },
        Problem.STOP_CHANNEL.takeIf { stopAlerts && stopGate == NoticeGate.CHANNEL },
        if (!location) Problem.LOCATION else Problem.LOCATION_ALWAYS.takeIf { !always },
        Problem.EXACT_ALARMS.takeIf { !exact })
      val (code, headline) = judged()
      NowcastStatus(code, headline, if (on || key != StoredKey.Status.MISSING) lines() else emptyList(), problems)
    }

    private fun Input.judged(): Pair<HealthCode, String> = when {
      key == StoredKey.Status.MISSING && !on -> HealthCode.DISABLED to "Apagado y sin clave de Rainbow."
      key == StoredKey.Status.MISSING -> keyless()
      key == StoredKey.Status.UNREADABLE -> HealthCode.CREDENTIAL_UNREADABLE to "No se pudo leer la clave guardada.${alone()}"
      state.keyRejected -> HealthCode.CREDENTIAL_REJECTED to "Rainbow rechazó la clave.${alone()}"
      !on -> if (online) HealthCode.PREFLIGHT to "Aviso apagado. La clave se usa para «¿Cuándo llueve?»." else HealthCode.OFFLINE to "Aviso apagado y sin Internet."
      gate == NoticeGate.PERMISSION -> HealthCode.PERMISSION to "No se pueden mostrar los avisos: ${gate.problem}"
      gate != NoticeGate.OPEN -> HealthCode.SYSTEM to "No se pueden mostrar los avisos: ${gate.problem}"
      !hours.open(now, zone) -> HealthCode.PAUSED to "En pausa por horario: lo que preguntes se consulta igual."
      state.pausedUntil > now -> (if (state.pausedBy == NowcastError.CAP) HealthCode.LIMITED else HealthCode.RATE_LIMIT) to "Rainbow está en pausa por el límite de consultas.${alone()}"
      answered() && expired() -> HealthCode.LIMITED to "Rainbow responde, pero con datos de hace más de 30 minutos: no sirven para avisar.${alone()}"
      answered() -> HealthCode.VERIFIED to "Funciona: Rainbow respondió hace poco y los avisos se pueden mostrar."
      !online -> HealthCode.OFFLINE to "Sin Internet."
      state.error != null -> code(state.error) to "Sin una respuesta reciente. ${state.error.text}${if (state.error == NowcastError.NO_PLACE) "" else alone()}"
      else -> HealthCode.PREFLIGHT to "Todavía sin una respuesta reciente que lo confirme."
    }

    /** On and without a key (1.126.0): the radar works alone, which is not being turned off. */
    private fun Input.keyless(): Pair<HealthCode, String> = when {
      radarAlerts && gate != NoticeGate.OPEN -> (if (gate == NoticeGate.PERMISSION) HealthCode.PERMISSION else HealthCode.SYSTEM) to "No se pueden mostrar los avisos: ${gate.problem}"
      !hours.open(now, zone) -> HealthCode.PAUSED to "En pausa por horario, y sin clave de Rainbow."
      !radarAnswered() && !online -> HealthCode.OFFLINE to "Sin Internet, y sin clave de Rainbow."
      else -> (if (radarAnswered()) HealthCode.LIMITED else HealthCode.PREFLIGHT) to "Sin clave de Rainbow: funciona solo con el radar. Registra y responde preguntas, " +
        (if (radarAlerts) "y avisa solo cuando la calidad del radar es alta." else "pero no avisa, salvo que enciendas «Avisar también solo con el radar».") +
        if (radarAnswered()) "" else " El radar todavía no respondió."
    }

    private fun Input.radarAnswered() = state.radarAnsweredAt > 0 && now - state.radarAnsweredAt in 0..RECENT
    /** With Rainbow down and the radar working, what is left (1.119.0). */
    private fun Input.alone() = when {
      !on || !radarAnswered() -> ""
      radarAlerts -> " El radar sí funciona, y avisa solo cuando su calidad es alta."
      else -> " El radar sí funciona, pero solo avisa si encendés «Avisar también solo con el radar»."
    }

    /** From what the monitoring itself asked: what the person asks by hand proves nothing of it (1.119.0). */
    private fun Input.answered() = state.answeredAt > 0 && now - state.answeredAt in 0..RECENT

    /** Its last answer came with data too old to look at (1.123.0). */
    private fun Input.expired() = state.consults.lastOrNull()?.why == NowcastRules.Why.STALE

    private fun code(error: NowcastError) = when (error) {
      NowcastError.KEY -> HealthCode.CREDENTIAL_REJECTED
      NowcastError.NO_KEY -> HealthCode.LIMITED
      NowcastError.QUOTA -> HealthCode.RATE_LIMIT
      NowcastError.NO_COVERAGE, NowcastError.CAP, NowcastError.NO_PLACE -> HealthCode.LIMITED
      NowcastError.NETWORK -> HealthCode.NETWORK
      NowcastError.SERVER -> HealthCode.PROVIDER_DOWN
      NowcastError.MALFORMED -> HealthCode.RESPONSE
      NowcastError.TIMEOUT, NowcastError.NO_TIME -> HealthCode.TIMEOUT
    }

    private fun Input.lines(): List<Pair<Line, String>> {
      fun moment(at: Long) = NowcastText.moment(at, now, zone)
      val usage = state.usage.at(Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
      fun next(at: Long) = when {
        at <= 0 -> "sin programar"
        at < now -> "demorada: estaba prevista ${moment(at)}"
        else -> moment(at)
      }
      return listOfNotNull(
        Line.RAINBOW to when {
          key == StoredKey.Status.MISSING -> "sin clave: no se consulta"
          state.keyRejected -> "clave rechazada"
          state.pausedUntil > now -> "en pausa hasta ${NowcastText.moment(state.pausedUntil, now, zone, "")}, por el ${if (state.pausedBy == NowcastError.CAP) "tope de Insto" else "cupo de tu clave"}"
          state.last?.let { state.uncoveredUntil(it.point, now) } != null -> "sin cobertura donde estás"
          answered() && expired() -> "responde" + (state.data?.let { ", pero con datos ${NowcastText.moment(it * 1_000, now, zone, "de")}" } ?: ", pero con datos viejos")
          answered() -> "responde"
          state.answeredAt > 0 -> "sin respuestas recientes"
          else -> "sin respuestas todavía"
        },
      ) + measured(NowcastRun.Kind.RAINBOW, Line.TRIED, Line.FAILED, Line.SHARE) + listOfNotNull(
        Line.ANSWERED to if (state.answeredAt > 0) moment(state.answeredAt) else "todavía ninguna",
        if (!on) null else Line.NEXT to if (key == StoredKey.Status.MISSING) "ninguna hasta que guardes una clave" else if (state.keyRejected) "ninguna hasta que cambies la clave" else next(maxOf(state.nextCheckAt, state.pausedUntil)),
        state.error?.let { Line.ERROR to "${moment(state.errorAt)}: ${it.text}" },
        if (!on) null else Line.RADAR to radar(),
      ) + (if (on) measured(NowcastRun.Kind.RADAR, Line.RADAR_TRIED, Line.RADAR_FAILED, Line.RADAR_SHARE) else emptyList()) + listOfNotNull(
        if (!on) null else Line.RADAR_ANSWERED to if (state.radarAnsweredAt > 0) moment(state.radarAnsweredAt) else "todavía ninguna",
        if (!on) null else Line.RADAR_NEXT to next(state.radarCheckAt),
        downloads()?.let { Line.DOWNLOADS to it },
      ) + (if (on) health() else emptyList()) + listOfNotNull(
        undelivered()?.let { Line.UNDELIVERED to it },
        manual()?.let { Line.MANUAL to it },
        if (!on) null else Line.MODE to if (state.attentive) "atento, cada 10 minutos" else "tranquilo, cada 20 minutos",
        delay()?.let { Line.DELAY to it },
        times()?.let { Line.TIMES to it },
        runs()?.let { Line.RUNS to it },
        place()?.let { Line.PLACE to it },
        if (!on) null else Line.NOTICES to (gate.problem ?: "habilitadas, con la categoría «${RainNoticeChannel.NAME}»"),
        if (!on) null else Line.STOP to when {
          !stopAlerts -> "apagado"
          stopGate != NoticeGate.OPEN -> "encendido, pero no se puede mostrar"
          else -> "encendido"
        },
        Line.USAGE to "hoy ${usage.dayCount} de ${NowcastRules.DAY_MAX}, este mes ${NowcastLog.grouped(usage.monthCount)} de ${NowcastLog.grouped(NowcastRules.MONTH_MAX)}" +
          if (usage.dated > 0) " · ${usage.repeated} de ${usage.dated} trajeron los mismos datos" else "",
        if (usage.compared == 0) null else Line.DATA to "en ${usage.compared} comparaciones del mes, ${usage.changed} ${if (usage.changed == 1) "cambió" else "cambiaron"} con el mismo identificador y " +
          "${usage.unchanged} ${if (usage.unchanged == 1) "siguió igual" else "siguieron iguales"} con otro",
        if (!on) null else Line.SHADOW to NowcastLabText.shadow(recording))
    }

    private fun Input.undelivered(): String? = undelivered.takeIf { it.isNotEmpty() }?.let { all ->
      "${all.values.sum()} en las últimas 24 horas: " + all.entries.sortedBy { it.key }.joinToString(", ") { (delivery, n) -> "$n " + when (delivery) {
        NowcastLog.Delivery.PENDING -> if (n == 1) "pendiente" else "pendientes"
        NowcastLog.Delivery.BLOCKED -> "con las notificaciones bloqueadas"
        NowcastLog.Delivery.FAILED -> "que Android no mostró"
        NowcastLog.Delivery.SILENCED -> if (n == 1) "silenciado por una escena" else "silenciados por una escena"
        NowcastLog.Delivery.ABANDONED -> if (n == 1) "descartado porque ya estabas en otro lugar" else "descartados porque ya estabas en otro lugar"
        NowcastLog.Delivery.POSTED, NowcastLog.Delivery.RETRACTED -> if (n == 1) "sin detalle" else "sin detalles"
      } } }

    /** How [kind] answers the monitoring (1.125.0): its last try, its last failure with the real cause, and how many answered, with good data or not. */
    private fun Input.measured(kind: NowcastRun.Kind, tried: Line, failed: Line, share: Line): List<Pair<Line, String>> {
      val health = NowcastMeasure.of(runs, kind, now) ?: return emptyList()
      fun moment(at: Long) = NowcastText.moment(at, now, zone)
      fun of(share: NowcastMeasure.Share) = "${share.answered} de ${share.asked}" + if (share.current < share.answered) " (${share.current} con datos vigentes)" else ""
      return listOfNotNull(
        tried to "${moment(health.attemptAt)}: " + when (health.attempt?.outcome) {
          NowcastRun.Outcome.CURRENT -> "respondió, con datos vigentes"
          NowcastRun.Outcome.OLD -> "respondió, sin datos vigentes"
          NowcastRun.Outcome.UNDATED -> "respondió, sin decir de cuándo son los datos"
          NowcastRun.Outcome.UNUSABLE -> "respondió, pero sin un pronóstico que se pueda usar"
          else -> "no respondió"
        } + (health.dataAt?.let { ". Último dato, de hace ${age(now - it)}" } ?: ""),
        if (health.failedAt == 0L) null else failed to "${moment(health.failedAt)}: ${health.failure?.text ?: "sin detalle"}" + if (health.inRow > 1) " · ${health.inRow} seguidos" else "",
        share to "24 h: ${of(health.day)} · 7 días: ${of(health.week)}")
    }

    /** Apart, and without hiding what fails in the monitoring. */
    private fun Input.manual(): String? {
      val last = NowcastMeasure.of(runs, NowcastRun.Kind.RAINBOW, now, monitor = false)
      val failed = last?.takeIf { it.failedAt > maxOf(state.manualAt, it.answeredAt) }
      if (state.manualAt <= 0 && failed == null) return null
      return if (failed != null) "${NowcastText.moment(failed.failedAt, now, zone)}: ${failed.failure?.text ?: "no respondió"}"
        else "${NowcastText.moment(state.manualAt, now, zone)}. No cuenta para saber si el monitoreo funciona"
    }

    /** What the alarm took to arrive, to begin and to work: each has another remedy. */
    private fun Input.times(): String? {
      val last = runs.lastOrNull { it.trigger == NowcastRun.Trigger.ALARM && it.firing != null && it.ended != null } ?: return null
      val times = NowcastMeasure.times(runs)
      fun some(firing: Long?, waited: Long?, worked: Long?) = listOf(firing, waited, worked).joinToString(" · ") { millis -> Punctuality.duration(millis ?: 0L) }
      return "la última, ${some(last.firing, last.waited, last.ended)}; las mayores en 7 días, ${some(times.firing?.max, times.waited?.max, times.worked?.max)}" +
        (times.rearmed?.max?.takeIf { it >= NowcastRules.MINUTE }?.let { ". Alarma vuelta a poner tarde: hasta ${Punctuality.duration(it)}" } ?: "")
    }

    /** From when the work was due to when it ran, in the last [NowcastRules.RUNS_MAX] runs. */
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
    /** How the radar in use has been publishing and answering (1.124.0). */
    private fun Input.health(): List<Pair<Line, String>> {
      val known = state.radars.firstOrNull { it.radar == state.radar?.radar } ?: state.radars.lastOrNull() ?: return emptyList()
      val today = known.on(Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
      fun some(n: Int, one: String, many: String) = if (n == 0) null else "$n ${if (n == 1) one else many}"
      return listOfNotNull(
        Line.PUBLISHED to if (known.publishedAt == 0L) "ninguna conocida" else "la ${NowcastText.moment(known.publishedAt, now, zone, "de")}, de hace ${age(now - known.publishedAt)}" +
          if (known.appearedAt > 0) "; apareció ${minutes((known.appearedAt - known.publishedAt).coerceAtLeast(0) / NowcastRules.MINUTE)} después" else "",
        Line.TAKEN to if (known.takenAt > 0) NowcastText.moment(known.takenAt, now, zone) else "todavía ninguna",
        known.usualLag?.let { Line.LAG to "${minutes(it / NowcastRules.MINUTE)} habitualmente" },
        known.availability()?.let { Line.AVAILABLE to "publicó el $it % de las imágenes que se esperaban en los últimos días" },
        Line.FAULTS to (listOfNotNull(some(today.late, "pedido de una imagen todavía no publicada", "pedidos de imágenes todavía no publicadas"), some(today.never, "imagen nunca publicada", "imágenes nunca publicadas"),
          some(today.offline, "sin conexión", "sin conexión"), some(today.timeouts, "sin respuesta a tiempo", "sin respuesta a tiempo")) +
          today.codes.map { (code, n) -> "$n con error ${if (code == 0) "del sitio" else "HTTP $code"}" } +
          listOfNotNull(some(today.invalid, "imagen vacía, dañada o ilegible", "imágenes vacías, dañadas o ilegibles"), some(today.retries, "reintento", "reintentos"))).joinToString(" · ").ifEmpty { "ninguna" },
        today.skipped.takeIf { it.isNotEmpty() }?.let { all -> Line.SKIPS to all.entries.sortedBy { it.key }.joinToString(" · ") { (why, n) -> "$n: ${why.text}" } })
    }
    private fun age(millis: Long) = (millis.coerceAtLeast(0) / NowcastRules.MINUTE).let { if (it < 120) minutes(it) else "${it / 60} h" }

    /** «850 kB», «3,2 MB». */
    private fun size(bytes: Long) = if (bytes < 1_000_000) "${(bytes + 500) / 1_000} kB" else ((bytes + 50_000) / 100_000).let { "${it / 10},${it % 10} MB" }

    private fun Input.radar(): String = NowcastText.radar(state.radar, now, zone).removeSuffix(".") +
      (if (state.radar?.gap == RadarGap.UNPUBLISHED) " · el radar no publicó imágenes recientes" else "") +
      (state.radar?.takeIf { it.radar != null && it.frameAt > 0 }?.let { " · calidad ${it.quality.text}, de hace ${minutes((now - it.frameAt).coerceAtLeast(0) / NowcastRules.MINUTE)}" } ?: "")
  }
}
