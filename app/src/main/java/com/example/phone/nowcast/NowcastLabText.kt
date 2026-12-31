package com.example.phone.nowcast

import kotlin.math.roundToInt

/** The words of Centro de salud › Laboratorio › Lluvia (1.118.0). */
object NowcastLabText {
  private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

  /** «Precisión: 7 de 9 avisos · cobertura: 7 de 12 lluvias · anticipación: 14 min · 40 consultas». Amounts first; a percentage only from ten. */
  fun score(score: NowcastScore): String {
    fun share(part: Int, whole: Int, of: String) = "$part de $whole $of${if (whole >= NowcastLog.PERCENT_FROM) " (${(part * 100.0 / whole).roundToInt()} %)" else ""}"
    val known = score.hits + score.misses
    return listOfNotNull(
      if (known == 0) "Precisión: sin avisos con resultado" else "Precisión: ${share(score.hits, known, if (known == 1) "aviso" else "avisos")}",
      if (score.rains == 0) "cobertura: sin lluvias" else "cobertura: ${share(score.foretold, score.rains, if (score.rains == 1) "lluvia" else "lluvias")}",
      score.lead?.let { "anticipación: $it min" },
      score.retracted.takeIf { it > 0 }?.let { count(it, "retirado", "retirados") },
      count(score.checks, "consulta", "consultas")).joinToString(" · ") + "."
  }

  fun verdict(verdict: NowcastProposal.Verdict): String = when (verdict) {
    is NowcastProposal.Verdict.Missing -> if (verdict.rains == 1) "Falta 1 lluvia para poder compararla." else "Faltan ${verdict.rains} lluvias para poder compararla."
    NowcastProposal.Verdict.Reached -> "Alcanzó el criterio para proponerla. No cambia nada sola: lo decidís vos."
    NowcastProposal.Verdict.NotBetter -> "Con los casos medidos no mejora la regla actual."
  }

  fun stored(recorded: RainNowcastScheduler.Recorded): String {
    val episodes = recorded.episodes.size
    if (episodes == 0 && recorded.recording.frames.isEmpty()) return "Todavía no hay nada grabado. Se graba solo mientras «Lluvia inminente» está encendida."
    val hours = recorded.recording.dryMillis / 3_600_000
    return "${count(episodes, "episodio guardado", "episodios guardados")} de ${NowcastRecording.EPISODES} · ${(recorded.bytes / 1024).coerceAtLeast(1)} KB · " +
      "${count(hours.toInt(), "hora vigilada", "horas vigiladas")} sin lluvia, aparte."
  }

  /** Beside the switch of the notices of the radar alone. */
  fun radarAlone(versus: NowcastRecording.Versus?): String = versus?.own?.takeIf { it.rains > 0 || it.hits + it.misses > 0 }?.let { "Medido hasta ahora en sombra. ${score(it)}" }
    ?: "Sin medir todavía."

  /** What is running, for the Centro de salud. */
  fun shadow(recording: NowcastRecording): String = NowcastRule.SHADOW.joinToString(" · ") { rule ->
    val versus = recording.versus[rule]
    "${rule.text}: " + when (val verdict = NowcastProposal.of(versus)) {
      is NowcastProposal.Verdict.Missing -> if (verdict.rains == 1) "falta 1 lluvia" else "faltan ${verdict.rains} lluvias"
      NowcastProposal.Verdict.Reached -> "alcanzó el criterio"
      NowcastProposal.Verdict.NotBetter -> "no mejora la actual"
    }
  }
}
