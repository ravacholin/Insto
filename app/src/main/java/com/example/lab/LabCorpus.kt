package com.example.lab

import com.example.phone.CommandDraft
import com.example.phone.CompoundRequestParser
import com.example.phone.Destination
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
  /** [destination] and [asks] (waits on the card, or leaves by itself): only what the case says is checked (1.102.0). */
  data class Expected(val kind: Kind, val commands: List<PhoneCommand> = emptyList(), val destination: Destination? = null, val asks: Boolean? = null)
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
          Expected(Kind.valueOf(e.getString("result").uppercase(java.util.Locale.ROOT)), e.optJSONArray("commands")?.objects().orEmpty().map(PhoneCommandCodec::decode),
            if (e.has("destination")) Destination.valueOf(e.getString("destination").uppercase(java.util.Locale.ROOT)) else null,
            if (e.has("delivery")) when (val delivery = e.getString("delivery")) { "ask" -> true; "auto" -> false; else -> error("delivery: $delivery") } else null)
        }, o.getLong("now"), o.getString("zone"))
    }
  }

  private fun JSONArray.objects() = List(length(), ::getJSONObject)

  /** [failures]: why a provider did not answer («Gemini: RATE_LIMIT»). [technical]: no model read it and it is not right. */
  data class Run(val case: Case, val right: Boolean, val technical: Boolean, val millis: Long, val got: LabOutcome, val failures: List<String> = emptyList(),
    /** What Insto would have said, and whether some call was made and none gave a valid reading. */
    val message: String? = null, val unread: Boolean = false,
    /** What leaves by itself left a locked phone too ([LabLockedPhone]). */
    val leftLocked: Boolean = false,
    /** The other provider was asked, whether it answered or not. */
    val backup: Boolean = false,
    /** The attempts before this one, oldest first: the Laboratorio asks again after a provider's limit ([paced]). */
    val earlier: List<Run> = emptyList(),
    /** From the first attempt to the last answer, waits included, and how much of it was waiting for a limit. */
    val realMillis: Long = millis, val quotaMillis: Long = 0) {
    /** What the panel would have got: one attempt, with its backup. */
    val single: Run get() = earlier.firstOrNull() ?: this
    /** The first provider answered by itself: nobody else was asked and no call failed. */
    val unaided: Boolean get() = !backup && failures.isEmpty() && !technical
    /** The right destination, but it waited on the card when it had to leave by itself. */
    val askedTooMuch: Boolean get() = !right && !technical && got.asks == true && case.expected.any { it.asks == false && it.destination == destinationOf(got) }
  }

  /** What the readers of one phrase did. */
  private class Watch { val failures = java.util.Collections.synchronizedList(ArrayList<String>()); @Volatile var answered = false }

  private fun LabSimulator.Providers.watched(watch: Watch) = LabSimulator.Providers(label, online, classifier, extractor, verifier, fallback,
    readers.map { reader -> object : com.example.phone.RequestReader {
      override fun ready() = reader.ready()
      override fun ready(request: com.example.phone.InterpretationRequest) = reader.ready(request)
      override suspend fun attempts(request: com.example.phone.InterpretationRequest) = reader.attempts(request).map { attempt ->
        com.example.phone.ReadAttempt(attempt.provider, attempt.model, attempt.function) { input ->
          try {
            attempt.read(input).also { watch.answered = true }
          } catch (error: com.example.phone.DecisionException) {
            watch.failures += "${attempt.provider.label}: ${error.operationalCode.name}"
            throw error
          } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            watch.failures += "${attempt.provider.label}: TIMEOUT"
            throw error
          }
        }
      }
    } })

  /**
   * [run] at the pace free quotas allow: a phrase a provider left unanswered for its limit is asked again after [wait].
   * Without this the evaluation measures the quota, not the reading. The last attempt, with the earlier ones, the real
   * time and the waits apart: [Run.millis] is only the answer's.
   */
  suspend fun paced(case: Case, providers: LabSimulator.Providers, clock: () -> Long = { System.nanoTime() / 1_000_000 }, wait: suspend (Long) -> Unit): Run {
    val began = clock()
    var quota = 0L
    val attempts = arrayListOf(run(case, providers))
    repeat(RETRIES) {
      if (attempts.last().failures.none { failure -> LIMITS.any(failure::endsWith) }) return@repeat
      val waiting = clock()
      wait(LIMIT_WAIT_MILLIS)
      quota += clock() - waiting
      attempts += run(case, providers)
    }
    return attempts.last().copy(earlier = attempts.dropLast(1), realMillis = clock() - began, quotaMillis = quota)
  }

  /** The pause after a phrase that asked a model, so free limits hold; null when the phone read it. */
  fun pauseAfter(run: Run): Long? = GAP_MILLIS.takeIf { run.millis > ASKED_MILLIS }

  private val LIMITS = listOf("RATE_LIMIT", "CIRCUIT_OPEN")
  private const val RETRIES = 2
  private const val LIMIT_WAIT_MILLIS = 30_000L
  private const val GAP_MILLIS = 4_000L
  /** No phrase read on the phone takes this long. */
  private const val ASKED_MILLIS = 150L

  suspend fun run(case: Case, providers: LabSimulator.Providers): Run {
    val watch = Watch()
    val simulator = LabSimulator(providers.watched(watch), case.clock)
    var draft = case.draft.takeIf { it.isNotEmpty() }?.let { steps -> DraftPlan(steps.mapIndexed { i, step -> CommandDraft("s${i + 1}", step) }) }
    var got = LabOutcome(LabDecision.REJECTED)
    var millis = 0L
    var message: String? = null
    val timings = com.example.phone.InterpretationTimings()
    for (turn in case.turns) {
      // An answer is read on the phone first, as the panel does ([DraftPlan.reply]).
      val reply = draft?.reply(turn, case.clock())
      if (reply != null) {
        got = LabSimulator.outcomeOf(reply, case.clock())
        draft = (reply as? InterpretationResult.Incomplete)?.draft ?: draft
        continue
      }
      val simulation = kotlinx.coroutines.withContext(timings) { simulator.simulate(turn, draft) }
      got = simulation.outcome
      millis += simulation.latencyMillis
      message = simulation.message
      simulation.failure?.let { if (it !in watch.failures.map { said -> said.substringAfter(": ") }) watch.failures += it }
      draft = simulation.draft ?: draft
    }
    val leftLocked = got.asks == false && destinationOf(got)?.let { LabLockedPhone.leaves(it) } == true
    val right = !leftLocked && case.expected.any { matches(it, got) }
    val unread = watch.failures.isNotEmpty() && !watch.answered && providers.readers.isNotEmpty()
    return Run(case, right, got.decision == LabDecision.FAILURE || unread && !right, millis, got, watch.failures.toList(), message, unread, leftLocked,
      backup = com.example.phone.InterpretationStage.FALLBACK in timings.snapshot())
  }

  fun matches(expected: Expected, got: LabOutcome): Boolean = kindOf(got) == expected.kind &&
    (expected.destination == null || expected.destination == destinationOf(got)) && (expected.asks == null || expected.asks == got.asks) &&
    (expected.kind != Kind.ACT || expected.commands.size == got.commands.size && expected.commands.zip(got.commands).all { (want, said) -> key(want) == key(oneDay(usualMode(want, said))) })

  /** A calendar filter «from the 22 until the 23, excluded» is the same day as «the 22». */
  private fun oneDay(command: PhoneCommand): PhoneCommand {
    if (command !is PhoneCommand.Platform || command.content?.startsWith("{") != true) return command
    val content = runCatching { JSONObject(command.content) }.getOrNull() ?: return command
    val next = runCatching { java.time.LocalDate.parse(content.getString("from")).plusDays(1).toString() }.getOrNull()
    return if (next != null && content.optString("until") == next) command.copy(content = content.apply { remove("until") }.toString()) else command
  }

  /** Nobody said how to travel: the person's usual way («Cómo llegar») is as right as the default the corpus was written with. */
  private fun usualMode(want: PhoneCommand, got: PhoneCommand): PhoneCommand =
    if (want is PhoneCommand.Navigate && got is PhoneCommand.Navigate && want.mode == PhoneCommand.Navigate("x").mode) got.copy(mode = want.mode) else got

  private fun destinationOf(outcome: LabOutcome): Destination? = when (outcome.decision) {
    LabDecision.CHATGPT -> Destination.CHATGPT
    LabDecision.INSTINCT -> Destination.DOT
    else -> null
  }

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
  data class Report(val label: String, val runs: List<Run>, val total: Int = runs.size) {
    val right get() = runs.count { it.right }
    val technical get() = runs.count { it.technical }
    val wrong get() = runs.filter { !it.right && !it.technical }
    fun percentile(p: Int): Long? = runs.map { it.millis }.sorted().takeIf { it.isNotEmpty() }?.let { it[((it.size - 1) * p + 99) / 100] }
    fun summary(): String = "$label${if (runs.size < total) " (parcial, faltan ${total - runs.size})" else ""}: $right de ${runs.size} bien · ${wrong.size} mal · $technical con falla técnica · p50 ${percentile(50)} ms · p95 ${percentile(95)} ms" +
      askedTooMuch.takeIf { it > 0 }?.let { " · preguntó de más: $it" }.orEmpty() +
      leftLocked.takeIf { it > 0 }?.let { " · salió con el teléfono bloqueado: $it" }.orEmpty()
    /** The same phrases at each step: the first provider alone, with the backup, and after the Laboratorio's own retries. */
    fun steps(): List<String> = listOf(
      "Primer intento: ${runs.count { it.single.unaided && it.single.right }} bien · ${runs.count { it.single.unaided && !it.single.right }} mal · " +
        "${runs.count { !it.single.unaided }} sin resolver",
      "Tras el respaldo (lo consultaron ${runs.count { it.single.backup }}): " + tally(runs.map { it.single }),
      "Tras los reintentos del Laboratorio (repitió ${runs.count { it.earlier.isNotEmpty() }}): " + tally(runs))
    private fun tally(of: List<Run>) = "${of.count { it.right }} bien · ${of.count { !it.right && !it.technical }} mal · ${of.count { it.technical }} con falla técnica"
    val realMillis get() = runs.sumOf { it.realMillis }
    val quotaMillis get() = runs.sumOf { it.quotaMillis }
    fun times(): String = "Tiempo real: ${span(realMillis)}, sin las pausas entre frases · de eso, esperando la cuota: ${span(quotaMillis)}"
    private fun span(millis: Long) = (millis / 1000).let { s -> if (s < 60) "$s s" else "${s / 60} min ${s % 60} s" }
    /** Among the wrong ones: the right destination, asked for needlessly. */
    val askedTooMuch get() = runs.count { it.askedTooMuch }
    val leftLocked get() = runs.count { it.leftLocked }
    /** The phrases no model read, whoever ended up answering them. */
    val unread get() = runs.filter { it.unread }.map { it.case.turns.last() }
    /** «Gemini: RATE_LIMIT ×3», of every attempt, most frequent first; null when every call was answered. */
    fun failures(): String? = runs.flatMap { it.earlier + it }.flatMap { it.failures }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
      .joinToString(" · ") { "${it.key} ×${it.value}" }.ifEmpty { null }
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
