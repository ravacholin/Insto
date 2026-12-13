package com.example.speech

/**
 * Times and counts of the last dictations (1.80.0), in memory only and without any text: for the Centro de salud's
 * «Métricas y registros», split by engine so Live and the chain of recordings can be compared on the same phone. Nothing
 * here claims an improvement: it shows what was measured, with how many dictations.
 */
class DictationMetrics(private val keep: Int = KEEP) {
  /** One dictation while it runs; [copyEnded] closes it. Main thread only, like the controller that fills it. */
  data class Session(
    val engine: DictationController.Engine,
    val startedAt: Long,
    var firstPartialAt: Long? = null,
    val consolidations: MutableList<Long> = mutableListOf(),
    var switches: Int = 0,
    var recovered: Int = 0,
    var lost: Int = 0,
    val endedAt: Long? = null,
    val finishMillis: Long? = null,
    val reconnects: Int = 0,
  ) {
    fun copyEnded(at: Long, finish: Long?, reconnects: Int) =
      copy(consolidations = consolidations.toMutableList(), endedAt = at, finishMillis = finish, reconnects = reconnects)

    val firstPartialMillis: Long? get() = firstPartialAt?.let { it - startedAt }
    val durationMillis: Long? get() = endedAt?.let { it - startedAt }
  }

  data class Summary(
    val engine: DictationController.Engine,
    val sessions: Int,
    val firstPartialP50: Long?,
    val consolidationP50: Long?,
    val consolidationP90: Long?,
    val finishP50: Long?,
    val finishP90: Long?,
    val durationP50: Long?,
    val reconnects: Int,
    val switches: Int,
    val recovered: Int,
    val lost: Int,
  )

  private val sessions = ArrayDeque<Session>()

  @Synchronized fun record(session: Session) {
    sessions.addLast(session)
    while (sessions.size > keep) sessions.removeFirst()
  }

  @Synchronized fun summaries(): List<Summary> = DictationController.Engine.entries.mapNotNull { engine ->
    val of = sessions.filter { it.engine == engine }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val consolidations = of.flatMap { it.consolidations }
    val finishes = of.mapNotNull { it.finishMillis }
    Summary(engine, of.size, percentile(of.mapNotNull { it.firstPartialMillis }, 50),
      percentile(consolidations, 50), percentile(consolidations, 90), percentile(finishes, 50), percentile(finishes, 90),
      percentile(of.mapNotNull { it.durationMillis }, 50), of.sumOf { it.reconnects }, of.sumOf { it.switches },
      of.sumOf { it.recovered }, of.sumOf { it.lost })
  }

  /** One line per engine for the Centro de salud; empty before any dictation. */
  fun lines(): List<String> = summaries().map { s ->
    fun ms(value: Long?) = value?.let { "$it ms" } ?: "sin datos"
    val name = if (s.engine == DictationController.Engine.LIVE) "Dictado en vivo" else "Dictado por fragmentos"
    buildString {
      append("$name: ${s.sessions} ").append(if (s.sessions == 1) "dictado" else "dictados")
      if (s.engine == DictationController.Engine.LIVE) append(" · primer texto p50 ${ms(s.firstPartialP50)}")
      append(" · consolidación p50 ${ms(s.consolidationP50)}, p90 ${ms(s.consolidationP90)}")
      append(" · finalización p50 ${ms(s.finishP50)}, p90 ${ms(s.finishP90)}")
      append(" · duración p50 ${ms(s.durationP50)}")
      if (s.engine == DictationController.Engine.LIVE) append(" · reconexiones ${s.reconnects} · cambios de motor ${s.switches}")
      append(" · fragmentos recuperados ${s.recovered}, perdidos ${s.lost}")
    }
  }

  @Synchronized internal fun clear() = sessions.clear()

  companion object {
    const val KEEP = 30
    val shared = DictationMetrics()

    /** Nearest-rank percentile; null without values. */
    fun percentile(values: List<Long>, p: Int): Long? {
      if (values.isEmpty()) return null
      val sorted = values.sorted()
      val rank = Math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
      return sorted[rank - 1]
    }
  }
}
