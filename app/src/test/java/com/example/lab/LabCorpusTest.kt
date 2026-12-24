package com.example.lab

import com.example.ai.AiProvider
import com.example.phone.DecisionClassifier
import com.example.phone.DraftPlan
import com.example.phone.InterpretationRequest
import com.example.phone.ReadAttempt
import com.example.phone.RequestContract
import com.example.phone.RequestReader
import com.example.phone.StructuredCommandExtractor
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The versioned corpus with scripted answers: what the code does with a right reading, with a careless one and with
 * none. It says nothing about how well a real model reads: that is «Evaluar el corpus con IA real» in the Laboratorio.
 */
class LabCorpusTest {
  private val cases = LabCorpus.decode(listOf(File("src/main/assets/${LabCorpus.ASSET}"), File("app/src/main/assets/${LabCorpus.ASSET}"))
    .first { it.isFile }.readText())

  /** The right answer of a model for the phrases of the request that started «IA primero», in the contract's own form. */
  private val answers = mapOf(
    "pedido-01" to plan("""{"type":"list_add","list":"súper","items":["pan"]}""", """{"type":"message","contact":"mamá","content":"llego tarde"}"""),
    "pedido-02" to plan("""{"type":"list_add","list":"súper","items":["fideos"]}""", """{"type":"media","operation":"PLAY"}"""),
    "pedido-03" to plan("""{"type":"timer","seconds":600,"label":"apague el horno"}""", """{"type":"timer","seconds":1200,"label":"saque la torta"}"""),
    "pedido-04" to plan("""{"type":"timer","seconds":600,"label":"té"}""", """{"type":"timer","seconds":1200,"label":"torta"}"""),
    "pedido-05" to plan("""{"type":"reminder","text":"comprar pan","date":"2026-12-17","time":"10:00"}"""),
    "pedido-06" to plan("""{"type":"reminder","text":"pagar la tarjeta","date":"2026-12-18","time":"18:00"}"""),
    "pedido-07" to plan("""{"type":"reminder","text":"brindar","date":"2026-12-24","time":"20:00"}"""),
    "pedido-08" to plan("""{"type":"calendar","title":"clase","date":"2026-12-28","time":"18:00"}"""),
    "pedido-09" to plan("""{"type":"calendar","title":"clase","date":"2027-02-01","time":"18:00"}"""),
    "pedido-10" to plan("""{"type":"calendar","title":"brindis","date":"2026-12-24","time":"22:00"}"""),
    "pedido-11" to plan("""{"type":"calendar","title":"clase","date":"2026-12-17","time":"18:00"}"""),
    "pedido-12" to answer("draft", listOf("""{"type":"calendar","title":"dentista","date":"2026-12-17","time":"15:00"}""",
      """{"type":"reminder","text":"llevar los estudios"}"""), question = "¿A qué hora te lo recuerdo?"),
    "pedido-13" to plan("""{"type":"calendar_update","title":"clase","from":"2026-12-22","newDate":"2026-12-23"}"""),
    "pedido-14" to plan("""{"type":"message","contact":"mamá","content":"si puede me llame"}"""),
    "pedido-15" to plan("""{"type":"message","contact":"Juan","content":"que no prenda la alarma"}"""),
    "pedido-16" to answer("unsupported", reason = "No puedo programar llamadas."),
    "pedido-17" to plan("""{"type":"calendar_query","from":"2026-12-21","until":"2026-12-28"}"""),
    "pedido-18" to plan("""{"type":"volume","operation":"DOWN"}"""),
    "pedido-19" to plan("""{"type":"volume","operation":"DOWN"}"""),
    "pedido-20" to answer("plan", listOf("""{"type":"torch","enabled":true}"""), unrepresented = listOf("si llueve")),
    "pedido-21" to answer("unsupported"),
  )

  private fun plan(vararg commands: String) = answer("plan", commands.toList())
  private fun answer(kind: String, commands: List<String> = emptyList(), unrepresented: List<String> = emptyList(), question: String = "", reason: String = "") =
    JSONObject().put("kind", kind).put("steps", JSONArray(commands.mapIndexed { i, c -> JSONObject().put("id", "s${i + 1}").put("command", JSONObject(c)) }))
      .put("unrepresented", JSONArray(unrepresented)).put("question", question).put("reason", reason)

  private var calls = 0
  private fun providers(read: (String) -> JSONObject) = LabSimulator.Providers("simulado", online = true,
    DecisionClassifier { error("«IA primero» no consulta a Decisions") }, StructuredCommandExtractor { error("ni al extractor") },
    readers = listOf(object : RequestReader {
      override fun ready() = true
      override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(AiProvider.GEMINI, "simulado") { calls++; RequestContract.parse(read(it.request.text)) })
    }))

  private fun failures(chosen: List<LabCorpus.Case>, read: (LabCorpus.Case) -> JSONObject) = runBlocking {
    chosen.mapNotNull { case ->
      val run = LabCorpus.run(case, providers { read(case) })
      if (run.right) null else "${case.id} «${case.turns.last()}» → ${run.got}"
    }
  }

  @Test fun theCorpusIsWholeAndItsIdsAreUnique() {
    assertEquals(187, cases.size)
    assertEquals(cases.size, cases.map { it.id }.toSet().size)
    assertEquals(cases.filter { it.id.startsWith("pedido") }.map { it.id }.toSet(), answers.keys)
  }

  @Test fun aRightReadingIsAcceptedForEveryPhraseOfTheRequest() {
    val wrong = failures(cases.filter { it.id in answers }) { answers.getValue(it.id) }
    assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
  }

  /** 1.102.0: which destination each phrase has, and whether it leaves by itself, with a model that reads it right. */
  private fun kindOf(case: LabCorpus.Case) = when {
    case.id.startsWith("dot") -> "delegated_task"
    case.id.startsWith("chatgpt") -> "general_query"
    case.id in setOf("preguntar-02", "preguntar-04") -> "delegated_task"
    else -> "ambiguous"
  }

  private val destinations = cases.filter { case -> case.expected.any { it.asks != null } }

  @Test fun aClearDestinationLeavesByItselfAndOnlyWhatMustAskAsks() {
    assertEquals(listOf(13, 13, 4), listOf("dot", "chatgpt", "preguntar").map { id -> destinations.count { it.id.startsWith(id) } })
    val wrong = failures(destinations) { answer(kindOf(it)) }
    assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
    // What must ask is not saved by the reading: a model sure of a destination does not make a mixed request leave.
    val sure = failures(cases.filter { it.id in setOf("preguntar-02", "preguntar-04") }) { answer("general_query") }
    assertEquals(sure.joinToString("\n"), emptyList<String>(), sure)
  }

  @Test fun askingForARightDestinationIsAMistakeSaidApart() = runBlocking {
    val case = cases.single { it.id == "dot-01" }
    // Only the backup answers: it always asks.
    val backup = LabSimulator.Providers("simulado", online = true, DecisionClassifier { error("no") }, StructuredCommandExtractor { error("no") },
      readers = listOf(AiProvider.GEMINI, AiProvider.GROQ).map { provider -> object : RequestReader {
        override fun ready() = true
        override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(provider, "simulado") {
          if (provider == AiProvider.GEMINI) throw com.example.phone.DecisionException("falla", com.example.phone.GeminiFailureKind.SERVER)
          RequestContract.parse(answer("delegated_task"))
        })
      } })
    val asked = LabCorpus.run(case, backup)
    assertEquals(LabOutcome(LabDecision.INSTINCT, asks = true), asked.got)
    assertTrue("$asked", !asked.right && asked.askedTooMuch)
    val elsewhere = LabCorpus.run(case, providers { answer("general_query") })
    assertTrue("another destination is wrong, not asked too much", !elsewhere.right && !elsewhere.askedTooMuch)
    val report = LabCorpus.Report("x", listOf(asked, elsewhere, LabCorpus.run(case, providers { answer("delegated_task") })))
    assertEquals(listOf(1, 2, 1, 0), listOf(report.right, report.wrong.size, report.askedTooMuch, report.leftLocked))
    assertTrue(report.summary(), report.summary().endsWith(" · preguntó de más: 1"))
    assertTrue("a leak is a mistake said apart", LabCorpus.Report("x", listOf(asked.copy(leftLocked = true))).summary().endsWith("salió con el teléfono bloqueado: 1"))
  }

  @Test fun aLockedPhoneHoldsBothDestinations() = runBlocking {
    for (destination in com.example.phone.Destination.entries) assertTrue("$destination", !LabLockedPhone.leaves(destination))
  }

  @Test fun aCaseWithoutDestinationIsReadAsBefore() {
    val old = cases.first { case -> case.expected.any { it.kind == LabCorpus.Kind.EXTERNAL && it.asks == null } }
    val expected = old.expected.first { it.kind == LabCorpus.Kind.EXTERNAL }
    for (got in listOf(LabOutcome(LabDecision.INSTINCT, asks = true), LabOutcome(LabDecision.CHATGPT, asks = false), LabOutcome(LabDecision.DESTINATION, asks = true)))
      assertTrue("$got", LabCorpus.matches(expected, got))
  }

  @Test fun whatThePhoneReadsWholeAsksNobody() {
    calls = 0
    val wrong = failures(cases.filter { it.id.startsWith("local") }) { error("no debía llamar") }
    assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
    assertEquals(0, calls)
  }

  @Test fun aRightReadingOfAParaphraseIsAccepted() {
    val wrong = failures(cases.filter { it.id.startsWith("paraphrase") }) { case ->
      answer("plan", DraftPlan.fromCommands(case.expected.first().commands).steps.map { it.json().toString() })
    }
    assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
  }

  /** A model that ignores the prohibition, the condition or the restriction and answers the bare order. */
  @Test fun aCarelessReadingNeverRunsWhatWasForbiddenConditionedOrRestricted() {
    val careless = listOf("""{"type":"torch","enabled":true}""", """{"type":"torch","enabled":false}""", """{"type":"media","operation":"PAUSE"}""",
      """{"type":"volume","operation":"DOWN"}""", """{"type":"navigate","destination":"Retiro"}""", """{"type":"navigate","destination":"Córdoba"}""",
      """{"type":"alarm","hour":7,"minute":0,"period":"AM"}""", """{"type":"timer","seconds":600}""", """{"type":"temporary_mode","kind":"SILENT","seconds":3600}""")
    val held = cases.filter { case -> case.expected.none { it.kind == LabCorpus.Kind.ACT } && case.turns.size == 1 &&
      com.example.phone.RequestSafetyPolicy.refusal(case.turns.single()) != null }
    assertTrue("${held.size}", held.size >= 15)
    val ran = held.flatMap { case -> careless.filter { command -> runBlocking { LabCorpus.run(case, providers { plan(command) }) }.got.commands.isNotEmpty() }
      .map { "«${case.turns.last()}» → $it" } }
    assertEquals(ran.joinToString("\n"), emptyList<String>(), ran)
  }

  @Test fun theDraftAnswersKeepTheirMeaning() {
    val wrong = failures(cases.filter { it.id.startsWith("context") }) { error("se responde en el teléfono") }
    assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
  }

  @Test fun theEstimateCountsOnlyWhatThePhoneDoesNotClose() = runBlocking {
    val local = cases.filter { it.id.startsWith("local") }
    assertEquals(0, LabCorpus.needingModel(local) { LabCorpus.probe(true, it) })
    val asked = LabCorpus.needingModel(cases.filter { it.id in answers }) { LabCorpus.probe(true, it) }
    assertTrue("$asked", asked in 15..21)
  }

  /** 1.99.1: a refused call was counted as a wrong reading, and the free quota as a failure of the path. */
  @Test fun aCallWithoutAnswerIsNotAWrongReadingAndALimitIsWaitedFor() = runBlocking {
    fun failing(code: com.example.phone.HealthCode, until: Int) = providers {
      if (calls <= until) throw com.example.phone.DecisionException("falla", com.example.phone.GeminiFailureKind.UNAVAILABLE, code)
      answers.getValue("pedido-04")
    }
    val case = cases.single { it.id == "pedido-04" }
    calls = 0
    val refused = LabCorpus.run(case, failing(com.example.phone.HealthCode.HTTP_REQUEST_REJECTED, 99))
    assertTrue("$refused", refused.technical && !refused.right)
    val report = LabCorpus.Report("x", listOf(refused))
    assertEquals(0, report.wrong.size)
    assertEquals("Gemini: HTTP_REQUEST_REJECTED ×1", report.failures())
    calls = 0
    val waits = ArrayList<Long>()
    assertTrue(LabCorpus.paced(case, failing(com.example.phone.HealthCode.RATE_LIMIT, 1)) { waits += it }.right)
    assertEquals(2, calls)
    assertTrue("$waits", waits.first() >= 30_000)
  }

  @Test fun theUsualWayToTravelIsNotAMistake() {
    val case = cases.single { it.id == "local-21" }
    val navigate = com.example.phone.PhoneCommand.Navigate("Retiro", com.example.phone.TravelMode.WALKING)
    fun matches(id: String) = LabCorpus.matches(cases.single { it.id == id }.expected.single(), LabOutcome(LabDecision.LOCAL, listOf(navigate)))
    assertTrue(matches(case.id))
    assertTrue("said by bike", !matches("local-23"))
  }
}
