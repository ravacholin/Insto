package com.example.phone.nowcast

import kotlin.math.roundToInt

/** The words of Centro de salud › Laboratorio › Lluvia (1.118.0). */
object NowcastLabText {
  private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

  /** «Precisión: 7 de 9 avisos · cobertura: 7 de 12 lluvias · anticipación estimada: 14 min · 40 consultas». Amounts first; a percentage only from ten. */
  fun score(score: NowcastScore): String {
    fun share(part: Int, whole: Int, of: String) = "$part de $whole $of${if (whole >= NowcastLog.PERCENT_FROM) " (${(part * 100.0 / whole).roundToInt()} %)" else ""}"
    val known = score.hits + score.misses
    return listOfNotNull(
      if (known == 0) "Precisión: sin avisos con resultado" else "Precisión: ${share(score.hits, known, if (known == 1) "aviso" else "avisos")}",
      if (score.rains == 0) "cobertura: sin lluvias" else "cobertura: ${share(score.foretold, score.rains, if (score.rains == 1) "lluvia" else "lluvias")}",
      score.lead?.let { "anticipación estimada: $it min" },
      score.repeated.takeIf { it > 0 }?.let { count(it, "aviso de más por la misma lluvia", "avisos de más por la misma lluvia") }).joinToString(" · ") + "."
  }

  /** One line for each who tells how it turned out, and never added up (1.119.0). */
  fun tally(tally: NowcastTally): String {
    fun known(score: NowcastScore) = score.rains + score.hits + score.misses + score.repeated > 0
    val rest = tally[Evidence.NONE]
    return (listOf(Evidence.PERSON, Evidence.STATION, Evidence.RAINBOW).filter { known(tally[it]) }.map { "${it.text.replaceFirstChar(Char::uppercase)}. ${score(tally[it])}" } +
      listOfNotNull("${count(rest.unknown, "aviso", "avisos")} ${Evidence.NONE.text}".takeIf { rest.unknown > 0 }, rest.retracted.takeIf { it > 0 }?.let { count(it, "retirado", "retirados") },
        count(rest.checks, "consulta", "consultas")).joinToString(" · ", postfix = ".")).joinToString("\n")
  }

  /** How far the stations that said something were; null when none did. */
  fun stations(episodes: List<NowcastEpisode>): String? {
    val km = episodes.flatMap { episode -> episode.frames.mapNotNull { it.station?.km } }
    if (km.isEmpty()) return null
    val far = if (km.min() == km.max()) "${km.min()} km" else "entre ${km.min()} y ${km.max()} km"
    return "Las estaciones del SMN estaban a $far: dicen si llovió cerca en esa hora, no en qué minuto."
  }

  fun idle(episodes: List<NowcastEpisode>): String? = episodes.count { it.radarIdle }.takeIf { it > 0 }?.let {
    "${count(it, "episodio se grabó", "episodios se grabaron")} mientras el radar casi no consultaba: no ${if (it == 1) "cuenta" else "cuentan"} para " +
      NowcastRule.OF_RADAR.map { "«${it.text}»" }.let { "${it.dropLast(1).joinToString(", ")} ni ${it.last()}." } }

  /** What the file to share has, before it leaves the phone. */
  fun export(episodes: Int, checks: Int, runs: Int, bytes: Int): String =
    "Lleva: ${count(runs, "ejecución", "ejecuciones")} de los últimos 7 días, con sus tiempos, el resultado y el error de cada fuente, el tipo de red y cómo estaba el teléfono (reposo y batería); " +
      "${count(episodes, "episodio", "episodios")} con ${count(checks, "consulta", "consultas")}, lo que dijeron Rainbow, el radar, Open-Meteo, el SMN y la estación en cada una, " +
      "tus respuestas a «¿Llovió?», los avisos dados, lo que habría hecho cada regla y las versiones de Insto y de las reglas.\n\n" +
      "No lleva: claves, coordenadas, nombres de lugares ni fechas. Cada radar es una letra y los horarios son segundos desde el comienzo de cada episodio o hacia atrás desde ahora. " +
      "Sí dice a cuántos kilómetros te moviste dentro de un episodio, sin decir hacia dónde, y a cuántos estaba la estación.\n\n" +
      "Tamaño: ${((bytes + 512) / 1_024).coerceAtLeast(1)} KB. Así empieza:"

  fun verdict(verdict: NowcastProposal.Verdict): String = when (verdict) {
    is NowcastProposal.Verdict.Missing -> if (verdict.rains == 1) "Falta 1 lluvia confirmada por vos o por una estación para poder compararla."
      else "Faltan ${verdict.rains} lluvias confirmadas por vos o por una estación para poder compararla."
    NowcastProposal.Verdict.Reached -> "Alcanzó el criterio para proponerla. No cambia nada sola: lo decidís vos."
    NowcastProposal.Verdict.NotBetter -> "Con los casos medidos no mejora la regla actual."
    NowcastProposal.Verdict.Untimed -> "Mejora a la actual, pero todavía no hay bastantes lluvias confirmadas que hayan anunciado las dos para comparar cuál avisa antes."
  }

  fun stored(recorded: RainNowcastScheduler.Recorded): String {
    val episodes = recorded.episodes.size
    if (recorded.damaged > 0 && episodes == 0) return "No se ${if (recorded.damaged == 1) "pudo leer 1 archivo" else "pudieron leer ${recorded.damaged} archivos"} de lo grabado. El diagnóstico se puede exportar igual."
    if (episodes == 0 && recorded.recording.frames.isEmpty()) return "Todavía no hay nada grabado. Se graba solo mientras «Lluvia inminente» está encendida."
    val hours = recorded.recording.dryMillis / 3_600_000
    return "${count(episodes, "episodio guardado", "episodios guardados")} de ${NowcastRecording.EPISODES} · ${(recorded.bytes / 1024).coerceAtLeast(1)} KB · " +
      "${count(hours.toInt(), "hora vigilada", "horas vigiladas")} sin lluvia, aparte."
  }

  /** Beside the switch of the notices of the radar alone. */
  fun radarAlone(versus: NowcastRecording.Versus?): String = versus?.own?.takeIf { tally -> tally.by.values.any { it.rains > 0 || it.hits + it.misses > 0 } }
    ?.let { "Medido hasta ahora en sombra.\n${tally(it)}" } ?: "Sin medir todavía."

  /** What is running, for the Centro de salud. */
  fun shadow(recording: NowcastRecording): String = NowcastRule.SHADOW.joinToString(" · ") { rule ->
    val versus = recording.versus[rule]
    "${rule.text}: " + when (val verdict = NowcastProposal.of(versus)) {
      is NowcastProposal.Verdict.Missing -> if (verdict.rains == 1) "falta 1 lluvia" else "faltan ${verdict.rains} lluvias"
      NowcastProposal.Verdict.Reached -> "alcanzó el criterio"
      NowcastProposal.Verdict.NotBetter -> "no mejora la actual"
      NowcastProposal.Verdict.Untimed -> "falta comparar la anticipación"
    }
  }
}
