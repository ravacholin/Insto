package com.example.lab

import com.example.phone.CommandDraft
import com.example.phone.CompoundRequestParser
import com.example.phone.DraftPlan
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * The versioned corpus of `assets/lab/interpretation-corpus.json` (docs/LAB.md): each phrase with the results that are
 * right for it, said at a fixed moment. The JVM tests replay it with scripted answers; the Laboratorio, with the real
 * models and only when the person asks for it. Pure: nothing here runs an order.
 */
internal object LabCorpus {
  const val ASSET = "lab/interpretation-corpus.json"

  enum class Kind { ACT, ASK, REJECT, EXTERNAL }
  data class Expected(val kind: Kind, val commands: List<PhoneCommand> = emptyList())
  /** [turns]: one phrase, or the answers to [draft]. [expected]: any of them is right. */
  data class Case(val id: String, val turns: List<String>, val draft: List<JSONObject>, val expected: List<Expected>, val now: Long, val zone: String) {
    val clock: () -> Calendar = { Calendar.getInstance(TimeZone.getTimeZone(zone)).apply { timeInMillis = now } }
  }

  fun decode(text: String): List<Case> {
    val root = JSONObject(text)
    require(root.getInt("version") == 1)
    return root.getJSONArray("cases").objects().map { o ->
      Case(o.getString("id"), o.optJSONArray("turns")?.let { t -> List(t.length(), t::getString) } ?: listOf(o.getString("text")),
        o.optJSONArray("draft")?.objects().orEmpty(), o.getJSONArray("expect").objects().map { e ->
          Expected(Kind.valueOf(e.getString("result").uppercase(java.util.Locale.ROOT)), e.optJSONArray("commands")?.objects().orEmpty().map(PhoneCommandCodec::decode))
        }, o.getLong("now"), o.getString("zone"))
    }
  }

  private fun JSONArray.objects() = List(length(), ::getJSONObject)

  data class Run(val case: Case, val right: Boolean, val technical: Boolean, val millis: Long, val got: LabOutcome)

  suspend fun run(case: Case, providers: LabSimulator.Providers): Run {
    val simulator = LabSimulator(providers, case.clock)
    var draft = case.draft.takeIf { it.isNotEmpty() }?.let { steps -> DraftPlan(steps.mapIndexed { i, step -> CommandDraft("s${i + 1}", step) }) }
    var got = LabOutcome(LabDecision.REJECTED)
    var millis = 0L
    for (turn in case.turns) {
      // An answer is read on the phone first, as the panel does ([DraftPlan.reply]).
      val reply = draft?.reply(turn, case.clock())
      if (reply != null) {
        got = LabSimulator.outcomeOf(reply, case.clock())
        draft = (reply as? InterpretationResult.Incomplete)?.draft ?: draft
        continue
      }
      val simulation = simulator.simulate(turn, draft)
      got = simulation.outcome
      millis += simulation.latencyMillis
      draft = simulation.draft ?: draft
    }
    return Run(case, case.expected.any { matches(it, got) }, got.decision == LabDecision.FAILURE, millis, got)
  }

  fun matches(expected: Expected, got: LabOutcome): Boolean = kindOf(got) == expected.kind &&
    (expected.kind != Kind.ACT || expected.commands.map(::key) == got.commands.map(::key))

  private fun kindOf(outcome: LabOutcome): Kind? = when (outcome.decision) {
    LabDecision.LOCAL, LabDecision.CONFIRMATION, LabDecision.QUERY -> Kind.ACT
    LabDecision.CLARIFICATION -> Kind.ASK
    LabDecision.REJECTED -> Kind.REJECT
    LabDecision.CHATGPT, LabDecision.INSTINCT, LabDecision.DESTINATION -> Kind.EXTERNAL
    LabDecision.FAILURE -> null
  }

  /** The command by value: a text is the same with other capitals, accents or a leading connector («que llego tarde»). */
  private fun key(command: PhoneCommand): String = key(PhoneCommandCodec.encode(command))
  private val lead = Regex("^(?:(?:que|de|del|para|el|la|los|las|un|una) )+")
  private fun key(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().filterNot { name -> value.opt(name).let { it == null || it == JSONObject.NULL || it == "" || it is JSONArray && it.length() == 0 } }
      .joinToString(",", "{", "}") { "$it:${key(value.opt(it))}" }
    is JSONArray -> List(value.length()) { key(value.opt(it)) }.joinToString(",", "[", "]")
    is String -> if (value.startsWith("{")) runCatching { key(JSONObject(value)) }.getOrDefault(value)
      else CompoundRequestParser.fold(value).trim().trimEnd('.').replace(lead, "")
    else -> value.toString()
  }

  /** What one path did with the whole corpus. Times only of the phrases a model answered or tried to. */
  data class Report(val label: String, val runs: List<Run>) {
    val right get() = runs.count { it.right }
    val technical get() = runs.count { it.technical }
    val wrong get() = runs.filter { !it.right && !it.technical }
    fun percentile(p: Int): Long? = runs.map { it.millis }.sorted().takeIf { it.isNotEmpty() }?.let { it[((it.size - 1) * p + 99) / 100] }
    fun summary(): String = "$label: $right de ${runs.size} bien · ${wrong.size} mal · $technical con falla técnica · p50 ${percentile(50)} ms · p95 ${percentile(95)} ms"
  }

  /** How many phrases of [cases] would ask a model by this path: found by replaying them with [probe], which calls nobody. */
  suspend fun needingModel(cases: List<Case>, probe: (() -> Unit) -> LabSimulator.Providers): Int = cases.count { case ->
    var asked = false
    run(case, probe { asked = true })
    asked
  }

  /** Providers that only say they were asked. */
  fun probe(modelFirst: Boolean, asked: () -> Unit): LabSimulator.Providers {
    fun refuse(): Nothing { asked(); throw com.example.phone.DecisionException("sin llamar", com.example.phone.GeminiFailureKind.INVALID_REQUEST) }
    return LabSimulator.Providers("estimación, sin IA", online = true, com.example.phone.DecisionClassifier { refuse() },
      com.example.phone.StructuredCommandExtractor { refuse() }, readers = if (!modelFirst) emptyList() else listOf(object : com.example.phone.RequestReader {
        override fun ready() = true
        override suspend fun attempts(request: com.example.phone.InterpretationRequest) =
          listOf(com.example.phone.ReadAttempt(com.example.ai.AiProvider.GEMINI, "ninguno") { refuse() })
      }))
  }
}
