package com.example.phone

import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * The operations Insto starts ahead of time to answer sooner, which can end thrown away after spending a call. Each
 * has its own thresholds of «used»: below [offBelow] it is reduced, from [onAbove] it comes back (hysteresis).
 */
enum class SpeculativeOp(
  val id: String,
  val label: String,
  val offBelow: Double,
  val onAbove: Double,
  /**
   * Whether the policy may reduce it. Only operations whose reduction changes WHEN something is done and never WHAT
   * Insto recognizes: without them the same transcription or extraction runs when it is needed, with the same result.
   */
  val adaptive: Boolean = true,
) {
  /** Groq transcribes a copy during a pause; used when the recording ends at that same pause. */
  EARLY_TRANSCRIPTION("early_transcription", "Transcripción anticipada en pausas", 0.25, 0.40),
  /**
   * Gemini interprets while the Instinct choice is on screen; used only when the person takes the phone action it
   * found (found and offered but not chosen is not «used»). Measured, never reduced: it is not a speculation but the
   * interpretation itself, and skipping it would make the same sentence a phone action one time and only «send to
   * Instinct» another. A performance policy never changes what Insto recognizes.
   */
  EARLY_INTERPRETATION("early_interpretation", "Interpretación mientras se ofrece el agente", 0.05, 0.12, adaptive = false),
  /** Gemini's extraction alongside Groq's confirmation; used when Groq confirms. */
  PARALLEL_EXTRACTION("parallel_extraction", "Extracción junto con la verificación de Groq", 0.40, 0.55),
  /** The fallback provider's extraction alongside Decisions; used when the fallback is needed. */
  FALLBACK_EXTRACTION("fallback_extraction", "Extracción anticipada del respaldo", 0.15, 0.30);

  companion object { fun of(id: String): SpeculativeOp? = entries.firstOrNull { it.id == id } }
}

/** One speculative operation, once it ended. Durations in milliseconds; counts only, never content. */
data class SpeculationSample(
  /**
   * Its result was what the request used: awaited by the request, or (an early interpretation) the phone action it
   * found was chosen. A result only shown and then left is not used ([offered]).
   */
  val used: Boolean,
  /** An external call was started (a request to Groq or Gemini): it may have used quota even if cancelled. */
  val call: Boolean,
  val cancelled: Cancel = Cancel.NONE,
  /** How long the request still waited for it once it was needed. */
  val waitedMillis: Long = 0,
  /** How much of the wait it removed: the part that ran before the request needed it. */
  val savedMillis: Long = 0,
  val error: Boolean = false,
  val quota: Boolean = false,
  val at: Long = 0,
  /** It found something to offer (a phone action next to the Instinct buttons), whether or not it was chosen. */
  val offered: Boolean = false,
) {
  enum class Cancel { NONE, BEFORE_CALL, AFTER_CALL }
}

/** One operation's evidence and current decision. */
data class SpeculationState(
  /** Speculating as today. True until there is evidence enough to reduce it. */
  val active: Boolean = true,
  val samples: List<SpeculationSample> = emptyList(),
  /** Samples since [active] last changed: a decision is not reversed before [SpeculationPolicy.DWELL] of them. */
  val sinceChange: Int = 0,
  /** Chances to speculate seen while reduced: one of each [SpeculationPolicy.PROBE_EVERY] still runs, to measure. */
  val opportunities: Long = 0,
  val lastQuotaAt: Long? = null,
)

/**
 * Whether to speculate, decided locally from evidence (no AI). Rolling window of the last [WINDOW] samples; nothing
 * changes before [MIN_SAMPLES]. An operation is reduced when little of it is used and it saves little time, or at
 * once after [QUOTA_LIMIT] quota refusals; while reduced, one chance in [PROBE_EVERY] still runs (none during
 * [QUOTA_PAUSE_MILLIS] after a quota refusal), so it comes back when the use rate reaches its upper threshold. It is
 * kept whenever the expected time it saves per request is at least [KEEP_SAVED_MILLIS]: a few calls are not worth a
 * slower panel. Pure.
 */
object SpeculationPolicy {
  const val WINDOW = 30
  const val MIN_SAMPLES = 12
  const val DWELL = 6
  const val PROBE_EVERY = 5
  const val QUOTA_LIMIT = 2
  const val QUOTA_PAUSE_MILLIS = 30 * 60_000L
  const val KEEP_SAVED_MILLIS = 150L

  /** One chance to speculate: whether to take it, and the state after counting it. */
  fun allow(state: SpeculationState, now: Long): Pair<Boolean, SpeculationState> {
    if (state.active) return true to state
    val chance = state.copy(opportunities = state.opportunities + 1)
    val pausedByQuota = state.lastQuotaAt?.let { now - it < QUOTA_PAUSE_MILLIS } == true
    return (!pausedByQuota && chance.opportunities % PROBE_EVERY == 0L) to chance
  }

  fun record(op: SpeculativeOp, state: SpeculationState, sample: SpeculationSample): SpeculationState {
    val samples = (state.samples + sample).takeLast(WINDOW)
    val next = state.copy(samples = samples, sinceChange = state.sinceChange + 1,
      lastQuotaAt = if (sample.quota) sample.at else state.lastQuotaAt)
    val active = decide(op, next, sample.at)
    return if (active == next.active) next else next.copy(active = active, sinceChange = 0)
  }

  /** The decision for [state] at [now], with the hysteresis of [SpeculativeOp.offBelow] / [SpeculativeOp.onAbove]. */
  fun decide(op: SpeculativeOp, state: SpeculationState, now: Long): Boolean {
    if (!op.adaptive) return true
    val quotas = state.samples.count { it.quota }
    val recentQuota = state.lastQuotaAt?.let { now - it < QUOTA_PAUSE_MILLIS } == true
    if (state.active && quotas >= QUOTA_LIMIT && recentQuota) return false
    if (state.samples.size < MIN_SAMPLES || state.sinceChange < DWELL) return state.active
    val rate = useRate(state)
    return if (state.active) !(rate < op.offBelow && expectedSavedMillis(state) < KEEP_SAVED_MILLIS)
      else rate >= op.onAbove && !recentQuota
  }

  fun useRate(state: SpeculationState): Double =
    if (state.samples.isEmpty()) 0.0 else state.samples.count { it.used }.toDouble() / state.samples.size

  /** Use rate times the median time saved when used: what one more speculation is expected to save. */
  fun expectedSavedMillis(state: SpeculationState): Long {
    val saved = state.samples.filter { it.used }.map { it.savedMillis }.sorted()
    if (saved.isEmpty()) return 0
    return (useRate(state) * saved[saved.size / 2]).toLong()
  }

  /** The Centro de salud's line for one operation: what it does now and on which evidence. */
  data class Summary(
    val started: Int, val used: Int, val discarded: Int, val calls: Int, val cancelledBeforeCall: Int,
    val cancelledAfterCall: Int, val errors: Int, val quota: Int, val medianWaitMillis: Long?, val medianSavedMillis: Long?,
    /** Found something and offered it; [used] of them were chosen. */
    val offered: Int = 0,
    /** Ended without being used, not cancelled and without an error: thrown away (Groq did not confirm, an offer left). */
    val unused: Int = 0,
  )

  fun summary(state: SpeculationState): Summary {
    val s = state.samples
    fun median(values: List<Long>) = values.sorted().takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
    return Summary(s.size, s.count { it.used }, s.count { it.cancelled != SpeculationSample.Cancel.NONE }, s.count { it.call },
      s.count { it.cancelled == SpeculationSample.Cancel.BEFORE_CALL }, s.count { it.cancelled == SpeculationSample.Cancel.AFTER_CALL },
      s.count { it.error }, s.count { it.quota }, median(s.filter { it.used }.map { it.waitedMillis }),
      median(s.filter { it.used }.map { it.savedMillis }), s.count { it.offered },
      s.count { !it.used && !it.error && it.cancelled == SpeculationSample.Cancel.NONE })
  }

  fun describe(op: SpeculativeOp, state: SpeculationState): String {
    val sum = summary(state)
    val mode = when {
      !op.adaptive -> "siempre activa (solo se mide: reducirla cambiaría lo que Insto reconoce)"
      state.active && sum.started < MIN_SAMPLES -> "activa (sin evidencia suficiente todavía)"
      state.active -> "activa"
      else -> "reducida: se prueba 1 de cada $PROBE_EVERY"
    }
    val evidence = if (sum.started == 0) "sin datos" else buildString {
      append("${sum.used} de ${sum.started} aprovechadas")
      if (sum.offered > 0) append(" (${sum.offered} ofrecidas)")
      if (sum.unused > 0) append(" · ${sum.unused} sin usar")
      append(" · ${sum.calls} llamadas")
      if (sum.cancelledBeforeCall + sum.cancelledAfterCall > 0)
        append(" · canceladas ${sum.cancelledBeforeCall} antes y ${sum.cancelledAfterCall} después de llamar")
      sum.medianSavedMillis?.let { append(" · ahorro mediano $it ms") }
      sum.medianWaitMillis?.let { append(" · espera mediana $it ms") }
      if (sum.errors > 0) append(" · ${sum.errors} errores")
      if (sum.quota > 0) append(" · ${sum.quota} por cuota")
    }
    return "${op.label}: $mode. $evidence."
  }

  fun encode(states: Map<SpeculativeOp, SpeculationState>): String = JSONObject().apply {
    put("version", 1)
    states.forEach { (op, state) ->
      put(op.id, JSONObject().put("active", state.active).put("sinceChange", state.sinceChange)
        .put("opportunities", state.opportunities).apply { state.lastQuotaAt?.let { put("lastQuotaAt", it) } }
        .put("samples", JSONArray(state.samples.map { s ->
          JSONObject().put("u", s.used).put("c", s.call).put("x", s.cancelled.name).put("w", s.waitedMillis)
            .put("s", s.savedMillis).put("e", s.error).put("q", s.quota).put("t", s.at).put("o", s.offered)
        })))
    }
  }.toString()

  /** Anything unreadable starts over as today's behaviour: never a reason to stop speculating. */
  fun decode(text: String): Map<SpeculativeOp, SpeculationState> = decodeOrNull(text) ?: emptyMap()

  /** The evidence in [text], or null when it is not a readable file of this policy (damaged, cut, another format). */
  fun decodeOrNull(text: String): Map<SpeculativeOp, SpeculationState>? = runCatching {
    val root = JSONObject(text)
    SpeculativeOp.entries.mapNotNull { op ->
      val o = root.optJSONObject(op.id) ?: return@mapNotNull null
      val array = o.optJSONArray("samples") ?: JSONArray()
      val samples = (0 until array.length()).map { i ->
        val s = array.getJSONObject(i)
        SpeculationSample(s.getBoolean("u"), s.getBoolean("c"), SpeculationSample.Cancel.valueOf(s.getString("x")),
          s.getLong("w"), s.getLong("s"), s.getBoolean("e"), s.getBoolean("q"), s.getLong("t"), s.optBoolean("o", false))
      }.takeLast(WINDOW)
      op to SpeculationState(o.getBoolean("active"), samples, o.getInt("sinceChange"), o.getLong("opportunities"),
        if (o.has("lastQuotaAt")) o.getLong("lastQuotaAt") else null)
    }.toMap()
  }.getOrNull()
}

/** Where a speculative operation asks whether to run and reports how it ended. */
interface SpeculationGate {
  fun allow(op: SpeculativeOp): Boolean
  fun report(op: SpeculativeOp, sample: SpeculationSample)

  /** Today's behaviour, measuring nothing: the default where no policy is wired (and in tests). */
  object Always : SpeculationGate {
    override fun allow(op: SpeculativeOp) = true
    override fun report(op: SpeculativeOp, sample: SpeculationSample) = Unit
  }
}

/**
 * One speculative operation from start to end, reported exactly once (the first report wins; later ones are
 * ignored). [call] marks the moment the external request starts (cancelling before it costs nothing; after it, the
 * provider may have counted it). [needed] marks when the request wanted the result, so [used] can tell the time saved
 * from the time still waited. [offered] marks a result shown to the person: if it is then left, [unused] counts it as
 * offered and not chosen, never as used. Times are monotonic.
 */
class SpeculationTrack(
  private val op: SpeculativeOp,
  private val gate: SpeculationGate,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
  private val wall: () -> Long = System::currentTimeMillis,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
  companion object Key : kotlin.coroutines.CoroutineContext.Key<SpeculationTrack>

  /** The operation's id, for the request's call ledger ([com.example.ai.AiRequestCalls]). */
  val opId: String get() = op.id

  private val startedAt = clock()
  @Volatile private var callAt: Long? = null
  @Volatile private var finishedAt: Long? = null
  @Volatile private var neededAt: Long? = null
  @Volatile private var shown = false
  private val reported = AtomicBoolean(false)

  /** Whether a terminal result was reported already. */
  val ended: Boolean get() = reported.get()

  fun call() { if (callAt == null) callAt = clock() }
  fun finished() { if (finishedAt == null) finishedAt = clock() }
  fun needed() { if (neededAt == null) neededAt = clock() }
  fun offered() { shown = true }

  fun used() {
    val now = clock()
    val need = neededAt ?: (finishedAt ?: now)
    val done = finishedAt ?: now
    report(SpeculationSample(used = true, call = callAt != null, waitedMillis = (done - need).coerceAtLeast(0),
      savedMillis = (minOf(need, done) - startedAt).coerceAtLeast(0), offered = shown))
  }

  /** Ended without its result being used (Groq did not confirm, Gemini found nothing, an offer was left). */
  fun unused() = report(SpeculationSample(used = false, call = callAt != null, offered = shown))

  /** Cancelled: before or after its external call started. */
  fun discarded() = report(SpeculationSample(used = false, call = callAt != null, offered = shown,
    cancelled = if (callAt != null) SpeculationSample.Cancel.AFTER_CALL else SpeculationSample.Cancel.BEFORE_CALL))

  fun failed(quota: Boolean) = report(SpeculationSample(used = false, call = callAt != null, error = true, quota = quota))

  private fun report(sample: SpeculationSample) {
    if (reported.compareAndSet(false, true)) runCatching { gate.report(op, sample.copy(at = wall())) }
  }
}
