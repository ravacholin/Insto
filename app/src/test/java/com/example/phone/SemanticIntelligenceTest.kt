package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Etapa 2 (docs/INTERPRETACION-HIBRIDA.md): entidades, reconsideración semántica y contexto operativo. */
class SemanticIntelligenceTest {
  @Before fun setUp() = ReconciliationLog.clear()
  @After fun tearDown() = ReconciliationLog.clear()

  private val apps = listOf(
    SemanticEntityResolver.Candidate("com.whatsapp", "WhatsApp"),
    SemanticEntityResolver.Candidate("com.whatsapp.w4b", "WhatsApp Business"),
    SemanticEntityResolver.Candidate("com.spotify.music", "Spotify"),
    SemanticEntityResolver.Candidate("com.google.android.youtube", "YouTube"),
    SemanticEntityResolver.Candidate("com.mercadopago.wallet", "Mercado Pago", aliases = listOf("la billetera")),
  )

  /** A Decisions answer to a set: [chosen] with probability [p], the rest spread, and one yes/no for every other key. */
  private fun answer(set: DecisionQuestionSet, chosen: String, p: Double = .98, yes: Double = .99): DecisionAnswers {
    val choiceKey = set.questions.entries.first { it.value is DecisionQuestionSet.Question.Choice }
    val criteria = (choiceKey.value as DecisionQuestionSet.Question.Choice).criteria.keys
    val rest = (1 - p) / (criteria.size - 1)
    return DecisionAnswers(set.id, set.version, mapOf(choiceKey.key to (linkedMapOf(chosen to p) + criteria.filter { it != chosen }.associateWith { rest })),
      set.questions.filterValues { it is DecisionQuestionSet.Question.YesNo }.keys.associateWith { yes })
  }

  @Test fun unaCoincidenciaExactaOUnAliasConfirmadoNoConsultaANadie() = runTest {
    for ((query, id) in listOf("spotify" to "com.spotify.music", "la billetera" to "com.mercadopago.wallet")) {
      val result = SemanticEntityResolver.resolve(SemanticEntityResolver.Kind.APP, query, apps, .95, { _, _ -> error("No model") })
      assertEquals(SemanticEntityResolver.Resolution.Selected(apps.first { it.id == id }, 1.0, semantic = false), result)
    }
  }

  @Test fun losNombresAproximadosLleganALaListaCorta() {
    assertEquals("com.whatsapp", SemanticEntityResolver.shortlist("guasap", apps).first().id)
    assertEquals("com.google.android.youtube", SemanticEntityResolver.shortlist("you tub", apps).first().id)
    assertTrue(SemanticEntityResolver.shortlist("calculadora científica", apps).isEmpty())
  }

  @Test fun decisionsSoloEligeEntreOpcionesNumeradasYNuncaVeLosIdentificadores() = runTest {
    var input = ""
    var sent: DecisionQuestionSet? = null
    val result = SemanticEntityResolver.resolve(SemanticEntityResolver.Kind.APP, "guasap", apps, .95, { set, text ->
      sent = set; input = text; answer(set, "opcion_1")
    })
    assertEquals("com.whatsapp", (result as SemanticEntityResolver.Resolution.Selected).candidate.id)
    assertTrue(result.semantic)
    val body = sent!!.request(input).toString()
    apps.forEach { assertTrue(it.id !in body) }
    assertEquals(SemanticEntityResolver.VERSION, sent!!.version)
    // A forged identifier is not one of the criteria: the strict contract rejects the whole answer.
    val forged = org.json.JSONObject().put("answers", org.json.JSONObject()
      .put("action", org.json.JSONObject().put("type", "choice").put("choice", "com.whatsapp").put("confidence", .99)
        .put("probabilities", org.json.JSONObject().put("com.whatsapp", .99).put("ninguno", .01)))
      .put("unconditional", org.json.JSONObject().put("type", "noul").put("noul", .99).put("confidence", .99)))
    assertTrue(runCatching { sent!!.parse(forged) }.isFailure)
  }

  @Test fun sinCertezaOSinCoincidenciaNoSeEligeNada() = runTest {
    val unsure = SemanticEntityResolver.resolve(SemanticEntityResolver.Kind.APP, "guasap", apps, .95, { set, _ -> answer(set, "opcion_1", p = .7) })
    assertTrue(unsure !is SemanticEntityResolver.Resolution.Selected)
    val none = SemanticEntityResolver.resolve(SemanticEntityResolver.Kind.APP, "guasap", apps, .95, { set, _ -> answer(set, SemanticEntityResolver.NONE) })
    assertTrue(none !is SemanticEntityResolver.Resolution.Selected)
    assertEquals(SemanticEntityResolver.Resolution.NoMatch,
      SemanticEntityResolver.resolve(SemanticEntityResolver.Kind.APP, "qqqqqq", apps, .95, { _, _ -> error("No model") }))
  }

  private fun router(classify: suspend (String) -> SemanticDecision, ask: suspend (DecisionQuestionSet, String) -> DecisionAnswers) =
    HybridPhoneRouter({ true }, object : DecisionClassifier {
      override suspend fun classify(text: String) = classify(text)
      override suspend fun ask(set: DecisionQuestionSet, input: String) = ask(set, input)
    })

  @Test fun unaAppConNombreAproximadoSeResuelveEntreLasInstaladasYSeConfirma() = runTest {
    val c = GeminiCoordinator(router({ error("No classification") }) { set, _ -> answer(set, "opcion_1") },
      StructuredCommandExtractor { error("No extraction") }, entityCandidates = { apps })
    val result = c.interpret(InterpretationRequest("abrí guasap"), PhoneRoute.Local(PhoneCommand.OpenApp("guasap")))
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.OpenApp("WhatsApp", "com.whatsapp"))), result)
  }

  @Test fun unaAppQueElTelefonoYaEncuentraNoConsultaNada() = runTest {
    val c = GeminiCoordinator(router({ error("No classification") }) { _, _ -> error("No model") },
      StructuredCommandExtractor { error("No extraction") }, entityCandidates = { apps })
    assertEquals(InterpretationResult.Direct(PhoneCommand.OpenApp("Spotify")),
      c.interpret(InterpretationRequest("abrí Spotify"), PhoneRoute.Local(PhoneCommand.OpenApp("Spotify"))))
    // Without a model answer the executor keeps its own flow (ask the person or say nothing matched).
    val failing = GeminiCoordinator(router({ error("No classification") }) { _, _ -> throw DecisionException("x", GeminiFailureKind.SERVER) },
      StructuredCommandExtractor { error("No extraction") }, entityCandidates = { apps })
    assertEquals(InterpretationResult.Direct(PhoneCommand.OpenApp("guasap")),
      failing.interpret(InterpretationRequest("abrí guasap"), PhoneRoute.Local(PhoneCommand.OpenApp("guasap"))))
  }

  /** One deadline for the whole request: what the reading spent is not given again to the entities. */
  @Test fun lasEntidadesCompartenElPlazoDelPedidoYSiSeAgotaQuedaLaLectura() = runTest {
    val opens = InterpretationRequest("abrí guasap")
    val local = PhoneRoute.Local(PhoneCommand.OpenApp("guasap"))
    fun coordinator(candidatesMillis: Long, asked: () -> Unit) = GeminiCoordinator(
      router({ error("No classification") }) { _, _ -> asked(); kotlinx.coroutines.awaitCancellation() },
      StructuredCommandExtractor { error("No extraction") },
      entityCandidates = { kotlinx.coroutines.delay(candidatesMillis); apps }, budgetClock = { testScheduler.currentTime })
    var asked = 0
    // The apps took 11 s: the model gets the second that is left, not a window of its own.
    assertEquals(InterpretationResult.Direct(PhoneCommand.OpenApp("guasap")), coordinator(11_000) { asked++ }.interpret(opens, local))
    assertEquals(12_000L, testScheduler.currentTime)
    assertEquals(1, asked)
    // Nothing useful left: no question is sent.
    assertEquals(InterpretationResult.Direct(PhoneCommand.OpenApp("guasap")), coordinator(11_800) { asked++ }.interpret(opens, local))
    assertTrue(testScheduler.currentTime <= 24_000L)
    assertEquals(1, asked)
  }

  private val doubtful = SemanticDecision("torch_on", .7, .7, .99, .99, runnerUp = .25, alternatives = mapOf("torch_off" to .25, "volume_up" to .03))

  @Test fun unaClasificacionDudosaSeReconsideraUnaSolaVezConOtraPregunta() = runTest {
    var asked = 0
    var input = ""
    val c = GeminiCoordinator(router({ doubtful }) { set, text ->
      asked++; input = text
      assertEquals("reconsider-1", set.version)
      assertEquals(setOf("torch_on", "torch_off", "volume_up", DecisionQuestionSets.NONE),
        (set.questions.getValue("intent") as DecisionQuestionSet.Question.Choice).criteria.keys)
      answer(set, "torch_on", p = .97)
    }, StructuredCommandExtractor { error("No extraction") })
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)), c.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct))
    assertEquals(1, asked)
    assertTrue("pedido" in input && "evidencia" in input)
  }

  @Test fun laReconsideracionNoRelajaNadaNiInsiste() = runTest {
    // Still unsure, a failure or «ninguna»: the first answer stands, exactly as before (rejected), and one call only.
    for (reply in listOf<suspend (DecisionQuestionSet) -> DecisionAnswers>({ answer(it, "torch_on", p = .7) },
      { throw DecisionException("x", GeminiFailureKind.SERVER) }, { answer(it, DecisionQuestionSets.NONE) },
      { answer(it, "torch_on", yes = .2) })) {
      var asked = 0
      val c = GeminiCoordinator(router({ doubtful }) { set, _ -> asked++; reply(set) }, StructuredCommandExtractor { error("No extraction") })
      assertTrue(c.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct) is InterpretationResult.Rejected)
      assertEquals(1, asked)
    }
    // A doubt about whether (no affirmative safety) is never reconsidered.
    var asked = 0
    val unsafe = GeminiCoordinator(router({ doubtful.copy(unconditional = .3, safetyConfidence = .7) }) { set, _ -> asked++; answer(set, "torch_on") },
      StructuredCommandExtractor { error("No extraction") })
    assertTrue(unsafe.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct) is InterpretationResult.Rejected)
    assertEquals(0, asked)
    // No budget, no reconsideration.
    val none = GeminiCoordinator(router({ doubtful }) { set, _ -> asked++; answer(set, "torch_on") },
      StructuredCommandExtractor { error("No extraction") }, recoveryLimit = { 0 })
    assertTrue(none.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct) is InterpretationResult.Rejected)
    assertEquals(0, asked)
  }

  @Test fun elContextoSoloSeCompartePorUnaReferenciaYVence() {
    var now = 0L
    val context = OperationalContext(clock = { now })
    context.record(PhoneCommand.Torch(true), PhoneActionResult("Linterna encendida."))
    assertNull(context.evidenceFor("poné una alarma a las siete"))
    val evidence = context.evidenceFor("apagala también")!!
    assertEquals("torch", evidence.getJSONArray("acciones_recientes").getJSONObject(0).getString("tipo"))
    assertTrue("Linterna" !in evidence.toString())
    now += OperationalContext.TTL_MILLIS
    assertNull(context.evidenceFor("apagala también"))
    context.record(PhoneCommand.Torch(true), PhoneActionResult("Linterna encendida."))
    context.clear()
    assertTrue(context.facts().isEmpty())
  }

  @Test fun unaFallaNoQuedaRegistradaComoHecho() {
    val context = OperationalContext(clock = { 0L })
    context.record(PhoneCommand.Torch(true), PhoneActionResult("No.", outcome = PhoneActionOutcome.REJECTED))
    assertTrue(context.facts().isEmpty())
  }
}
