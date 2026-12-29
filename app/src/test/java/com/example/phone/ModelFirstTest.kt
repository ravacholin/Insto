package com.example.phone

import com.example.ai.AiProvider
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «IA primero» without network: who is asked, how many times, and what the code lets through of what they answer. */
class ModelFirstTest {
  /** Wednesday 16 December 2026, 10:00 in Buenos Aires. */
  private fun now(): Calendar = Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply { clear(); set(2026, 11, 16, 10, 0) }

  private class Reader(val provider: AiProvider, val models: Int = 1, val answer: suspend (RequestContract.Input) -> ModelReading) : RequestReader {
    var calls = 0
    override fun ready() = true
    override suspend fun attempts(request: InterpretationRequest) = List(models) { ReadAttempt(provider, "m$it") { input -> calls++; answer(input) } }
  }

  private fun answer(vararg commands: String, kind: String = "plan", unrepresented: List<String> = emptyList(), question: String = ""): suspend (RequestContract.Input) -> ModelReading = {
    RequestContract.parse(JSONObject().put("kind", kind).put("unrepresented", JSONArray(unrepresented)).put("question", question)
      .put("steps", JSONArray(commands.mapIndexed { i, c -> JSONObject().put("id", "s${i + 1}").put("command", JSONObject(c)) })))
  }
  private fun failing(kind: GeminiFailureKind): suspend (RequestContract.Input) -> ModelReading = { throw DecisionException("falla", kind) }

  private var fellBack = 0
  private fun coordinator(vararg readers: Reader, online: Boolean = true, chosen: Boolean = true) = GeminiCoordinator(
    HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions no es un paso previo") }), StructuredCommandExtractor { error("extractor clásico") },
    online = { online }, readers = readers.toList(), modelFirst = { chosen }, onFellBack = { fellBack++ })

  private fun GeminiCoordinator.read(text: String, draft: DraftPlan? = null) = runBlocking {
    interpret(InterpretationRequest(text, draft, now = now()), if (draft == null) PhoneCommandParser(::now).parse(text) else PhoneRoute.Instinct)
  }
  private fun read(text: String, vararg commands: String, unrepresented: List<String> = emptyList()) =
    coordinator(Reader(AiProvider.GEMINI, answer = answer(*commands, unrepresented = unrepresented))).read(text)

  @Test fun anOrderReadWholeRunsWithoutAskingAndAnIncompleteOneReachesTheModelWithItsHint() {
    var seen: JSONObject? = null
    val reader = Reader(AiProvider.GEMINI) { input -> seen = JSONObject(input.json())
      answer("""{"type":"timer","seconds":600,"label":"té"}""", """{"type":"timer","seconds":1200,"label":"torta"}""")(input) }
    assertTrue(coordinator(reader).read("prendé la linterna") is InterpretationResult.Direct)
    assertEquals(0, reader.calls)
    val text = "Poné un temporizador de 10 minutos para el té y otro de 20 para la torta"
    val plan = coordinator(reader).read(text) as InterpretationResult.Plan
    assertEquals(listOf(600, 1200), plan.commands.map { (it as PhoneCommand.Timer).seconds })
    assertEquals(1, reader.calls)
    assertEquals(text, seen!!.getString("turn"))
    assertTrue(seen!!.has("localReading"))
  }

  /** 1.106.0: the only missing datum is the half of the day; the whole round trip asks no model. */
  @Test fun theHalfOfTheDayIsAskedAndAnsweredOnThePhone() {
    val reader = Reader(AiProvider.GEMINI) { error("No hacía falta un modelo") }
    for ((text, reply, expected) in listOf(
      Triple("agendá clase con Juliana el martes a las 10", "de la mañana", "2026-12-22T10:00"),
      Triple("agendá clase con Juliana el martes a las 10", "de la tarde", "2026-12-22T22:00"),
      Triple("poné una alarma a las 7", "de la mañana", "07:00"), Triple("poné una alarma a las 7", "de la tarde", "19:00"))) {
      val asked = coordinator(reader).read(text)
      assertTrue("$text: $asked", asked is InterpretationResult.Clarification)
      assertTrue((asked as InterpretationResult.Clarification).prompt.startsWith("¿De la mañana o de la tarde?"))
      val hybrid = HybridPhoneRouter({ true }, DecisionClassifier { error("Sin IA") })
      val turns = com.example.ui.RequestContinuation(PhoneCommandParser(::now), hybrid, { emptyList() }, ::now)
      turns.clarify(asked, text)
      val turn = com.example.ui.RequestRoutingCoordinator.Turn(reply)
      val answered = turns.reply(com.example.ui.RequestRoutingCoordinator.Candidate(turn, PhoneRoute.Instinct, null, false))
      val command = when (answered) {
        is com.example.ui.RequestContinuation.Reply.Plan -> answered.commands.single()
        is com.example.ui.RequestContinuation.Reply.Resolve -> (answered.route as PhoneRoute.Local).command
        else -> error("$text: $answered")
      }
      fun stamp(pattern: String, at: Long) = java.text.SimpleDateFormat(pattern, java.util.Locale.ROOT).apply { timeZone = now().timeZone }.format(java.util.Date(at))
      assertEquals(text, expected, when (command) {
        is PhoneCommand.CalendarEvent -> { assertEquals("clase con Juliana", command.title); stamp("yyyy-MM-dd'T'HH:mm", command.beginMillis) }
        is PhoneCommand.Alarm -> listOfNotNull(command.date, "%02d:%02d".format(command.hour, command.minute)).joinToString("T")
        else -> error("$command")
      })
    }
    assertEquals(0, reader.calls)
  }

  @Test fun twoOrdersADoubtOrACorrectionStillReachTheModel() {
    for (text in listOf("agendá clase con Juliana el martes a las 10 y poné una alarma a las 9", "agendá clase el martes a las 10, no, mejor a las 11",
      "agendá clase el martes a las 10 si no llueve", "agendá el martes a las 10"))
      assertTrue(text, !PeriodQuestion.only(text, now()))
    assertTrue(PeriodQuestion.only("poné una alarma mañana a las 7", now()))
    fun asks(text: String) = (TimeReminderParser(::now).parse(text) as? TimeReminderRequest.Ask)?.let { PeriodQuestion.only(text, it.question) } == true
    for (text in listOf("recordame mañana comprar pan", "recordame mañana a las 9 comprar pan", "recordame el viernes llamar a Ana")) assertTrue(text, asks(text))
    for (text in listOf("recordame comprar pan", "recordame mañana comprar pan si no llueve", "recordame mañana comprar pan y poné música",
      "recordame mañana, no, mejor el viernes, comprar pan")) assertTrue(text, !asks(text))
  }

  @Test fun aNameThatJoinsTwoThingsIsNotReadWholeButACornerIs() {
    val add = NotesCommandParser.parse("Agregá fideos a la lista del súper y necesito luz")!!
    assertTrue("$add", !CompleteReading.notes(add))
    assertTrue(CompleteReading.notes(NotesCommandParser.parse("Agregá pan y leche a la lista del súper")!!))
    for ((text, whole) in listOf("poné un temporizador de 10 minutos para el té y necesito luz" to false, "llevame a Corrientes y Callao" to true, "poné música de Simon y Garfunkel" to true)) {
      val local = PhoneCommandParser(::now).parse(text) as PhoneRoute.Local
      assertEquals(text, whole, CompleteReading.of(text, local.command, now()))
    }
  }

  @Test fun whatIsNotRepresentedStopsEverythingAndIsSaid() {
    val declared = read("Agregá fideos a la lista del súper y poné música tranquila", """{"type":"list_add","list":"súper","items":["fideos"]}""",
      unrepresented = listOf("poné música tranquila")) as InterpretationResult.Rejected
    assertEquals(RejectionReason.MIXED, declared.reason)
    assertTrue(declared.message, "fideos" in declared.message && "«poné música tranquila»" in declared.message && "No hice nada" in declared.message)
    // The model said nothing: the code finds the hour and the second order by itself.
    val hour = read("Llamá a mamá a las 8 de la noche", """{"type":"dial","target":"mamá"}""") as InterpretationResult.Rejected
    assertTrue(hour.message, "8" in hour.message)
    val order = read("Agregá fideos a la lista del súper y poné música", """{"type":"list_add","list":"súper","items":["fideos"]}""") as InterpretationResult.Rejected
    assertTrue(order.message, "música" in order.message)
  }

  @Test fun onlyOneReversibleActionOrAQueryRunsWithoutConfirming() {
    read("bajale un poco", """{"type":"volume","operation":"DOWN"}""").let { assertTrue("$it", it is InterpretationResult.Direct) }
    read("necesito luz acá", """{"type":"torch","enabled":true}""").let { assertTrue("$it", it is InterpretationResult.Direct) }
    read("fijate que no me falte café, sumalo al súper", """{"type":"list_add","list":"súper","items":["café"]}""").let { assertTrue("$it", it is InterpretationResult.Direct) }
    // Their own card asks with the exact data before anything is saved or sent.
    val reminder = read("no me dejes olvidar de comprar pan mañana a las 10 de la mañana",
      """{"type":"reminder","text":"comprar pan","date":"2026-12-17","time":"10:00"}""") as InterpretationResult.Direct
    assertEquals(ReminderOrder.At("comprar pan", "2026-12-17", 10, 0), (reminder.command as PhoneCommand.Reminder).order)
    read("tachá la leche que ya la compré", """{"type":"list_check","items":["leche"]}""").let { assertTrue("$it", it is InterpretationResult.Plan) }
    read("que suene algo a las 7:00 de la mañana", """{"type":"alarm","hour":7,"minute":0,"period":"24H"}""").let { assertTrue("$it", it is InterpretationResult.Plan) }
    read("comunicame con Ana", """{"type":"dial","target":"Ana"}""").let { assertTrue("$it", it is InterpretationResult.Plan) }
    read("quiero silencio total", """{"type":"platform","action":"DND_ON"}""").let { assertTrue("$it", it is InterpretationResult.Plan) }
    for (command in listOf(PhoneCommand.Dial("Ana"), PhoneCommand.Alarm(7, 0), PhoneCommand.TimerControl(TimerOp.CANCEL), PhoneCommand.Reminder(ReminderOrder.Delete("pan")),
      PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "1123456789"), PhoneCommand.Platform(PlatformAction.CALENDAR_DELETE, "clase"), PhoneCommand.Platform(PlatformAction.FILE_DELETE, "x"),
      PhoneCommand.Platform(PlatformAction.SILENT_ON))) assertTrue("$command", !ModelActionPolicy.direct(command))
  }

  @Test fun inventedDataNeverStands() {
    read("mandale a Juan que ya salí", """{"type":"message","contact":"Pedro","content":"ya salí"}""").let { assertTrue("$it", it is InterpretationResult.Rejected) }
    read("mandale a Juan que ya salí", """{"type":"message","contact":"Juan","content":"ya salí y llego en quince"}""").let { assertTrue("$it", it is InterpretationResult.Rejected) }
    // A length or an hour nobody said is asked, with what was said kept.
    val timer = read("controlame el tiempo de los fideos", """{"type":"timer","seconds":480,"label":"fideos"}""") as InterpretationResult.Incomplete
    assertEquals(setOf("seconds"), timer.draft.steps.single().missing())
    val hour = read("haceme acordar mañana de llamar al contador", """{"type":"reminder","text":"llamar al contador","date":"2026-12-17","time":"09:00"}""") as InterpretationResult.Incomplete
    assertEquals(setOf("time"), hour.draft.steps.single().missing())
    // «A las 9»: which one is asked, never chosen.
    val half = read("haceme acordar mañana a las 9 de llamar al contador", """{"type":"reminder","text":"llamar al contador","date":"2026-12-17","time":"09:00"}""") as InterpretationResult.Incomplete
    assertEquals(setOf("period"), half.draft.steps.single().missing())
  }

  @Test fun aDateMayBeWrittenAnotherWayButNotBeAnotherOne() {
    fun event(text: String, date: String) = read(text, """{"type":"calendar","title":"clase","date":"$date","time":"18:00"}""")
    for ((said, date) in listOf("el lunes 28" to "2026-12-28", "en dos semanas" to "2026-12-30", "en Nochebuena" to "2026-12-24", "el primero de febrero" to "2027-02-01"))
      event("agendá clase $said a las 18", date).let { assertTrue("$said $it", it is InterpretationResult.Direct) }
    for ((said, date) in listOf("el lunes 28" to "2026-12-29", "el 30 de febrero" to "2027-02-30", "en Nochebuena" to "2025-12-24"))
      event("agendá clase $said a las 18", date).let { assertTrue("$said $it", it is InterpretationResult.Rejected) }
    // «Esta noche a las 9» is 21:00 although nobody wrote it so.
    val tonight = read("haceme acordar esta noche a las 9 de sacar la basura", """{"type":"reminder","text":"sacar la basura","date":"2026-12-16","time":"21:00"}""")
    assertTrue("$tonight", tonight is InterpretationResult.Direct)
  }

  @Test fun anAppNobodyNamedIsTakenOutAndANamedOneStays() {
    fun media(text: String) = (read(text, """{"type":"media","operation":"PLAY","packageName":"${MediaApp.SPOTIFY.packageName}"}""",
      """{"type":"list_add","list":"súper","items":["fideos"]}""") as InterpretationResult.Plan).commands.first() as PhoneCommand.Media
    assertEquals(null, media("Poné música y agregá fideos a la lista del súper").packageName)
    assertEquals(MediaApp.SPOTIFY.packageName, media("Dale play a Spotify y agregá fideos a la lista del súper").packageName)
  }

  /** The model answered today, before the event's own day; the phone's own misreading is not passed on as a hint either. */
  @Test fun aMoveNeverGoesBeforeTheEventsOwnDay() {
    var hinted = true
    val reader = Reader(AiProvider.GEMINI) { input -> hinted = JSONObject(input.json()).has("localReading")
      answer("""{"type":"calendar_update","title":"clase","from":"2026-12-22","newDate":"2026-12-16"}""")(input) }
    val plan = coordinator(reader).read("Mové la clase del martes al miércoles") as InterpretationResult.Plan
    assertEquals("2026-12-23", JSONObject((plan.commands.single() as PhoneCommand.Platform).content!!).getString("newDate"))
    assertTrue(!hinted)
  }

  @Test fun aReminderDoesNotBorrowTheEventsHour() {
    val event = """{"type":"calendar","title":"dentista","date":"2026-12-17","time":"15:00"}"""
    fun reminder(time: String) = """{"type":"reminder","text":"llevar los estudios","date":"2026-12-17","time":"$time"}"""
    assertTrue(read("Agendá dentista el jueves a las 15 y recordame llevar los estudios", event, reminder("15:00")) is InterpretationResult.Incomplete)
    assertTrue(read("Agendá dentista el jueves a las 15 y recordame a las 14 llevar los estudios", event, reminder("14:00")) is InterpretationResult.Plan)
  }

  @Test fun aConditionTheModelDoubtsIsSaidAndNeverOfferedToOthers() {
    val doubtful = answer(kind = "ambiguous")
    assertTrue(coordinator(Reader(AiProvider.GEMINI, answer = doubtful)).read("si llueve pausá la música") is InterpretationResult.Rejected)
    assertTrue(coordinator(Reader(AiProvider.GEMINI, answer = doubtful)).read("lo de siempre, viste") is InterpretationResult.External)
  }

  @Test fun aSlowFirstProviderIsNotWaitedForWhenAnotherOneCanAnswer() = kotlinx.coroutines.test.runTest {
    val slow = Reader(AiProvider.GEMINI) { kotlinx.coroutines.awaitCancellation() }
    val groq = Reader(AiProvider.GROQ, answer = answer("""{"type":"torch","enabled":true}"""))
    val result = coordinator(slow, groq).interpret(InterpretationRequest("necesito luz acá", now = now()), PhoneRoute.Instinct)
    assertTrue("$result", result is InterpretationResult.Direct)
    assertTrue("${testScheduler.currentTime}", testScheduler.currentTime <= 4_000)
  }

  @Test fun prohibitionsEndOnThePhoneAndQuotedOrdersStayText() {
    val reader = Reader(AiProvider.GEMINI, answer = answer("""{"type":"torch","enabled":true}"""))
    assertTrue(coordinator(reader).read("no prendas la linterna") is InterpretationResult.Rejected)
    assertEquals(0, reader.calls)
    assertTrue(coordinator(reader).read("si llueve, prendé la linterna") is InterpretationResult.Rejected)
    val message = read("mandale a Juan que no prenda la alarma", """{"type":"message","contact":"Juan","content":"que no prenda la alarma"}""") as InterpretationResult.Direct
    assertEquals(PlatformAction.MESSAGE_SEND, (message.command as PhoneCommand.Platform).action)
  }

  @Test fun theOtherProviderAnswersOnlyAfterAFailureAndNeverAThirdTime() {
    val light = answer("""{"type":"torch","enabled":true}""")
    for (first in listOf(failing(GeminiFailureKind.TIMEOUT), { throw IllegalArgumentException("fuera del contrato") }, answer("""{"type":"torch","enabled":true}""", kind = "otro"))) {
      val gemini = Reader(AiProvider.GEMINI, models = 2, answer = first)
      val groq = Reader(AiProvider.GROQ, answer = light)
      assertTrue(coordinator(gemini, groq).read("necesito luz acá") is InterpretationResult.Direct)
      assertEquals(1 to 1, gemini.calls to groq.calls)
    }
    val gemini = Reader(AiProvider.GEMINI, models = 2, answer = failing(GeminiFailureKind.TIMEOUT))
    val groq = Reader(AiProvider.GROQ, models = 2, answer = failing(GeminiFailureKind.TIMEOUT))
    fellBack = 0
    assertTrue(coordinator(gemini, groq).read("necesito luz acá") is InterpretationResult.Failure)
    assertEquals(2, gemini.calls + groq.calls)
    assertEquals(1, fellBack)
    // A right answer the code refuses is not asked again to somebody else.
    val wrong = Reader(AiProvider.GEMINI, answer = answer("""{"type":"message","contact":"Pedro","content":"hola"}"""))
    val other = Reader(AiProvider.GROQ, answer = light)
    assertTrue(coordinator(wrong, other).read("mandale a Juan que hola") is InterpretationResult.Rejected)
    assertEquals(0, other.calls)
  }

  @Test fun withoutConnectionOrInClassicNobodyIsAskedByThisPathAndAPartIsSaid() {
    val reader = Reader(AiProvider.GEMINI, answer = answer("""{"type":"torch","enabled":true}"""))
    val offline = coordinator(reader, online = false)
    assertTrue(!offline.modelFirstNow())
    val partial = offline.read("Poné un temporizador de 10 minutos para el té y otro de 20 para la torta") as InterpretationResult.Plan
    assertTrue(partial.partial && partial.notice != null)
    assertTrue(offline.read("prendé la linterna") is InterpretationResult.Direct)
    val classic = coordinator(reader, chosen = false)
    assertTrue(!classic.modelFirstNow())
    assertTrue(classic.read("Poné un temporizador de 10 minutos para el té y otro de 20 para la torta") is InterpretationResult.Direct)
    assertEquals(0, reader.calls)
  }

  @Test fun aCancelledRequestDropsItsLateAnswer() = runBlocking {
    val asked = CompletableDeferred<Unit>()
    val late = CompletableDeferred<Unit>()
    val gemini = Reader(AiProvider.GEMINI) { input -> asked.complete(Unit); late.await(); answer("""{"type":"torch","enabled":true}""")(input) }
    val groq = Reader(AiProvider.GROQ, answer = answer("""{"type":"torch","enabled":true}"""))
    var result: InterpretationResult? = null
    val job = async { result = coordinator(gemini, groq).interpret(InterpretationRequest("necesito luz acá", now = now()), PhoneRoute.Instinct) }
    asked.await()
    job.cancelAndJoin()
    late.complete(Unit)
    yield()
    assertNull(result)
    assertEquals(0, groq.calls)
  }

  @Test fun aDraftKeepsItsDataAndIsAlwaysReviewed() {
    val draft = DraftPlan(listOf(CommandDraft("s1", JSONObject("""{"type":"reminder","text":"llamar al contador","date":"2026-12-17"}"""))))
    val whole = coordinator(Reader(AiProvider.GEMINI, answer = answer("""{"type":"reminder","text":"llamar al contador","date":"2026-12-17","time":"15:30"}""")))
      .read("tipo tres y media de la tarde", draft)
    assertTrue("$whole", whole is InterpretationResult.Plan)
  }

  @Test fun theContractHoldsEveryLocalTypeAndNothingPrivate() {
    val sent = JSONObject(RequestContract.Input(InterpretationRequest("abrí el banco", now = now()), PhoneRoute.Instinct).json())
    assertEquals(setOf("turn"), sent.keys().asSequence().toSet())
    val instructions = RequestContract.instructions(now())
    assertTrue("2026-12-16T10:00:00-03:00" in instructions && "miércoles" in instructions)
    assertEquals(emptyList<String>(), CapabilityCatalog.contractSpecs.keys.filter { "\n$it(" !in instructions })
  }

  /** 1.99.1: Gemini refused the contract's own schema (HTTP 400). What is sent now is the request it already accepts, less its schema. */
  @Test fun theCallCarriesOnlyWhatGeminiAlreadyAccepts() {
    val sent = StructuredCommandClient.contractRequest("{}", now(), "minimal")
    val classic = StructuredCommandClient.buildRequest("{}", now())
    fun names(o: JSONObject) = o.keys().asSequence().toSet()
    assertEquals(names(classic), names(sent))
    assertEquals(names(classic.getJSONObject("generationConfig")) - "responseJsonSchema", names(sent.getJSONObject("generationConfig")))
  }

  @Test fun emptyListsMayBeLeftOutButAPlanAlwaysSaysWhatItLeavesOut() {
    assertEquals(ModelReading.External("general_query"), RequestContract.parse(JSONObject("""{"kind":"general_query"}""")))
    assertEquals(ModelReading.Unavailable("No puedo."), RequestContract.parse(JSONObject("""{"kind":"unsupported","reason":"No puedo."}""")))
    assertTrue(runCatching { RequestContract.parse(JSONObject("""{"kind":"plan","steps":[{"id":"s1","command":{"type":"torch","enabled":true}}]}""")) }.isFailure)
    assertTrue(runCatching { RequestContract.parse(JSONObject("""{"kind":"plan"}""")) }.isFailure)
  }

  /** Well formed, but it drops the draft's step: the contract breaks after decoding, and that is a failure of the provider too. */
  @Test fun twoAnswersThatBreakTheDraftInARowOpenTheCircuitOfTheFirstProvider() {
    val draft = DraftPlan(listOf(CommandDraft("s1", JSONObject("""{"type":"reminder","text":"llamar al contador","date":"2026-12-17"}"""))))
    val gemini = Reader(AiProvider.GEMINI, answer = answer("""{"type":"torch","enabled":true}"""))
    val groq = Reader(AiProvider.GROQ, answer = answer("""{"type":"reminder","text":"llamar al contador","date":"2026-12-17","time":"15:30"}"""))
    val coordinator = coordinator(gemini, groq)
    val calls = List(3) {
      assertTrue(coordinator.read("tipo tres y media de la tarde", draft) is InterpretationResult.Plan)
      gemini.calls to groq.calls
    }
    assertEquals(listOf(1 to 1, 2 to 2, 2 to 3), calls)
  }

  @Test fun aSpentBudgetSaysNothingOfTheProviderButARealTimeoutDoes() {
    fun asked(error: () -> DecisionException): Int {
      val gemini = Reader(AiProvider.GEMINI) { throw error() }
      val coordinator = coordinator(gemini, Reader(AiProvider.GROQ, answer = answer("""{"type":"torch","enabled":true}""")))
      repeat(3) { coordinator.read("necesito luz acá") }
      return gemini.calls
    }
    assertEquals(3, asked { DecisionException("sin tiempo", GeminiFailureKind.TIMEOUT, HealthCode.BUDGET_EXHAUSTED) })
    assertEquals(2, asked { DecisionException("tardó", GeminiFailureKind.TIMEOUT) })
  }

  /** What the ledger says of one request read by the real Gemini client over a scripted network. */
  private fun ledger(text: String, draft: DraftPlan? = null, vararg commands: String): com.example.ai.AiRequestCalls.Call = runBlocking {
    com.example.ai.AiCallLedger.resetForTest()
    val reading = JSONObject().put("kind", "plan").put("unrepresented", JSONArray())
      .put("steps", JSONArray(commands.mapIndexed { i, c -> JSONObject().put("id", "s${i + 1}").put("command", JSONObject(c)) }))
    val http = FakeHttp { FakeHttp.Reply(200, JSONObject().put("candidates", JSONArray().put(JSONObject().put("finishReason", "STOP")
      .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", reading.toString())))))).toString()) }
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions") }), StructuredCommandExtractor { error("clásico") },
      readers = listOf(StructuredCommandClient({ "clave" }, http)), modelFirst = { true })
    com.example.ai.AiCallLedger.request {
      coordinator.interpret(InterpretationRequest(text, draft, now = now()), if (draft == null) PhoneCommandParser(::now).parse(text) else PhoneRoute.Instinct)
    }
    com.example.ai.AiCallLedger.recent().single().calls.single().also { com.example.ai.AiCallLedger.resetForTest() }
  }

  @Test fun aRequestOfSeveralStepsOrWithADraftIsCountedAsComplex() {
    val draft = DraftPlan(listOf(CommandDraft("s1", JSONObject("""{"type":"reminder","text":"llamar al contador","date":"2026-12-17"}"""))))
    val whole = """{"type":"reminder","text":"llamar al contador","date":"2026-12-17","time":"15:30"}"""
    assertEquals(com.example.ai.AiFunction.EXTRACTION, ledger("necesito luz acá", null, """{"type":"torch","enabled":true}""").function)
    assertEquals(com.example.ai.AiFunction.COMPLEX, ledger("necesito luz acá y después bajá un poco la música", null,
      """{"type":"torch","enabled":true}""", """{"type":"volume","operation":"DOWN"}""").function)
    assertEquals(com.example.ai.AiFunction.COMPLEX, ledger("tipo tres y media de la tarde", draft, whole).function)
  }

  @Test fun anAnswerThatBreaksTheContractIsDiscardedAndARefusedOneWasUsed() {
    val draft = DraftPlan(listOf(CommandDraft("s1", JSONObject("""{"type":"reminder","text":"llamar al contador","date":"2026-12-17"}"""))))
    val torch = """{"type":"torch","enabled":true}"""
    assertEquals(com.example.ai.AiRequestCalls.Outcome.DISCARDED, ledger("tipo tres y media de la tarde", draft, torch).outcome)
    assertEquals(com.example.ai.AiRequestCalls.Outcome.USED,
      ledger("mandale a Juan que hola", null, """{"type":"message","contact":"Pedro","content":"hola"}""").outcome)
  }
}
