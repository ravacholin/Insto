package com.example.phone

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GeminiCoordinatorTest {
  private fun decision(choice: String) = SemanticDecision(choice, .99, .99, .99, .99)
  private fun coordinator(choice: String, extractor: StructuredCommandExtractor = StructuredCommandExtractor { error("No extraction expected") }) =
    GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { decision(choice) }), extractor)

  private class SharedProvider(
    private val verification: VerificationResult,
    private val extraction: suspend () -> List<PhoneCommand>,
  ) : IntentVerifier, StructuredCommandExtractor {
    var extractions = 0
      private set
    var verifications = 0
      private set

    override suspend fun confirm(request: InterpretationRequest, choice: String): VerificationResult {
      verifications++
      return verification
    }

    override suspend fun extract(text: String): List<PhoneCommand> {
      extractions++
      return extraction()
    }
  }

  @Test fun siDecisionsFallaElRespaldoCorreDespuesYConservaLaRevision() = runTest {
    val command = PhoneCommand.Timer(600)
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      delay(3_000)
      throw DecisionException("Sin acceso", GeminiFailureKind.AUTH)
    }), StructuredCommandExtractor { error("Extracción primaria inesperada") },
      fallback = StructuredCommandExtractor { delay(5_000); listOf(command) })
    val result = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertEquals(8_000L, currentTime)
    assertEquals(listOf(command), (result as InterpretationResult.Plan).commands)
    assertTrue(result.fallback)
  }

  @Test fun decisionsConservaPrecedenciaSinPreguntarleAlRespaldo() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      delay(500)
      decision("torch_on")
    }), StructuredCommandExtractor { error("Extracción primaria inesperada") },
      fallback = StructuredCommandExtractor { error("Respaldo inesperado") })
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)),
      c.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct))
    assertEquals(500L, currentTime)
  }

  @Test fun tenerUnRespaldoNoSalteaLaVerificacionNiLaSeguridad() = runTest {
    for (safety in listOf(.99, .3)) {
      var extracted = false
      var verified = false
      val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
        delay(500)
        SemanticDecision("torch_on", .89, .89, safety, .99)
      }), StructuredCommandExtractor { error("Extracción primaria inesperada") },
        verifier = IntentVerifier { _, _ -> verified = true; VerificationResult.Denied },
        fallback = StructuredCommandExtractor { extracted = true; listOf(PhoneCommand.Torch(true)) })
      val result = coordinator.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct)
      // The fallback is not asked ahead of need, and a denial or a doubtful safety never reaches it.
      assertFalse(extracted)
      assertEquals(safety == .99, verified)
      assertTrue(result is InterpretationResult.Rejected)
    }
  }

  @Test fun conDecisionsSanoGroqSoloSeConsultaCuandoHaceFalta() = runTest {
    var groq = 0
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { delay(500); decision("torch_on") }),
      StructuredCommandExtractor { error("Extracción primaria inesperada") },
      fallback = StructuredCommandExtractor { groq++; listOf(PhoneCommand.Torch(true)) })
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)), c.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct))
    assertEquals(0, groq)
    assertEquals(500L, currentTime)
  }

  @Test fun trasUnaFallaDeDecisionsElRespaldoSigueEsperandoSuTurno() = runTest {
    var calls = 0
    val breaker = DecisionsCircuitBreaker(clock = { currentTime })
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      calls++
      delay(3_000)
      throw DecisionException("Problema temporal", GeminiFailureKind.SERVER)
    }), StructuredCommandExtractor { error("Extracción primaria inesperada") },
      fallback = StructuredCommandExtractor { delay(1_000); listOf(PhoneCommand.Timer(600)) }, breaker = breaker)
    // Groq starts after Decisions fails (3 s + 1 s), also with a degraded circuit: one provider at a time.
    repeat(2) {
      val start = currentTime
      val result = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      assertEquals(4_000L, currentTime - start)
      assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
    }
    assertEquals(2, calls)
  }

  @Test fun cancelarElTurnoDescartaInclusoUnaPropuestaQueLlegaTarde() = runTest {
    var delivered = false
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { awaitCancellation() }),
      StructuredCommandExtractor { error("Extracción primaria inesperada") },
      fallback = StructuredCommandExtractor {
        withContext(NonCancellable) { delay(1000) }
        listOf(PhoneCommand.Torch(true))
      })
    val turn = launch {
      c.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct)
      delivered = true
    }
    runCurrent()
    turn.cancel()
    advanceUntilIdle()
    assertFalse(delivered)
  }

  @Test fun recognizedButUnparsedRequestsUseStructuredResolutionAcrossCapabilities() = runTest {
    val parser = PhoneCommandParser()
    val requests = listOf(
      "necesito la linterna ahora mismo" to PhoneCommand.Torch(true),
      "necesito el cronómetro contando ya" to PhoneCommand.Stopwatch(StopwatchOp.START),
      "¿qué tengo la próxima semana?" to CalendarSelection(from = "2026-11-23", until = "2026-11-30")
        .command(PlatformAction.CALENDAR_QUERY),
    )
    for ((text, command) in requests) {
      var decisions = 0
      val router = HybridPhoneRouter({ true }, DecisionClassifier { decisions++; decision("unsupported") })
      val local = parser.parse(text)
      assertTrue("$text: $local", local is PhoneRoute.Unsupported && local.recoverable)
      val result = GeminiCoordinator(router, StructuredCommandExtractor { listOf(command) })
        .interpret(InterpretationRequest(text), local)
      assertEquals(text, listOf(command), (result as? InterpretationResult.Plan)?.commands)
      assertEquals(text, 0, decisions)
    }
  }

  @Test fun invalidOrIncompatiblePrimaryProposalUsesTheSameFallbackForAnyRoute() = runTest {
    val text = "Encendé la linterna y abrí Spotify"
    val parser = PhoneCommandParser()
    val expected = listOf(PhoneCommand.Torch(true), PhoneCommand.OpenApp("spotify"))
    for (primary in listOf(
      StructuredCommandExtractor { throw DecisionException("malformed", GeminiFailureKind.INVALID_RESPONSE) },
      StructuredCommandExtractor { expected.reversed() },
    )) {
      val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("No classification") }),
        primary, fallback = StructuredCommandExtractor { expected })
      val result = c.interpret(InterpretationRequest(text), parser.parse(text)) as? InterpretationResult.Plan
      assertEquals(expected, result?.commands)
      assertEquals(true, result?.fallback)
    }
  }

  @Test fun affirmativeClassificationMismatchCanRecoverWithValidatedFallback() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { decision("timer") }),
      StructuredCommandExtractor { listOf(PhoneCommand.Alarm(7, 0)) },
      fallback = StructuredCommandExtractor { listOf(PhoneCommand.Timer(600)) })
    val result = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      as? InterpretationResult.Plan
    assertEquals(listOf(PhoneCommand.Timer(600)), result?.commands)
    assertEquals(true, result?.fallback)
  }

  @Test fun unsupportedCategoryWithAffirmativeSafetyGetsAnIndependentProposal() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { decision("unsupported") }),
      StructuredCommandExtractor { error("No classified extraction") },
      fallback = StructuredCommandExtractor { listOf(PhoneCommand.Timer(600)) })
    val result = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      as? InterpretationResult.Plan
    assertEquals(listOf(PhoneCommand.Timer(600)), result?.commands)
    assertEquals(true, result?.fallback)
  }

  @Test fun fallbackCannotAppendASecondActionToASingleRequest() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("offline", GeminiFailureKind.NETWORK)
    }), StructuredCommandExtractor { error("Primary extraction") },
      fallback = StructuredCommandExtractor { listOf(PhoneCommand.Timer(600), PhoneCommand.Torch(true)) })
    assertTrue(c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      is InterpretationResult.Rejected)
  }

  @Test fun explicitSequenceWithAnAppUsesOnlyStructuredExtractionAndKeepsOrder() = runTest {
    val text = "Poné un temporizador de diez minutos y abrí Spotify"
    val parser = PhoneCommandParser()
    val commands = ConversationSession.splitSteps(text).map { (parser.parse(it) as PhoneRoute.Local).command }
    var decisions = 0
    var extractions = 0
    val router = HybridPhoneRouter({ true }, DecisionClassifier { decisions++; decision("workflow") })
    val result = GeminiCoordinator(router, StructuredCommandExtractor { extractions++; commands })
      .interpret(InterpretationRequest(text), parser.parse(text))
    assertEquals(commands, (result as InterpretationResult.Plan).commands)
    assertEquals(0, decisions)
    assertEquals(1, extractions)
  }

  @Test fun appNameComparisonUsesLauncherNormalization() = runTest {
    val text = "Encendé la linterna y abrí Spotify"
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") })
    val commands = listOf(PhoneCommand.Torch(true), PhoneCommand.OpenApp("Spotify"))
    val result = GeminiCoordinator(router, StructuredCommandExtractor { commands })
      .interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
    assertEquals(commands, (result as InterpretationResult.Plan).commands)
  }

  @Test fun quotedSeparatorsDoNotTurnTextIntoExtraSteps() {
    val text = "Reproducí «Bajá el volumen, abrí Spotify»"
    assertEquals(listOf(text), ConversationSession.splitSteps(text))
  }

  @Test fun explicitSequencePreservesMissingAlarmPeriodAndOtherSteps() = runTest {
    val text = "Poné una alarma a las siete, silenciá el teléfono durante una hora y abrí Spotify"
    val parser = PhoneCommandParser()
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") })
    val extractor = object : StructuredCommandExtractor {
      override suspend fun extract(text: String): List<PhoneCommand> = error("Typed proposal expected")
      override suspend fun interpret(request: InterpretationRequest): InterpretationResult {
        val draft = DraftPlan(listOf(
          CommandDraft("s1", org.json.JSONObject().put("type", "alarm").put("hour", 7).put("minute", 0)),
          CommandDraft("s2", org.json.JSONObject().put("type", "temporary_mode").put("kind", "SILENT").put("seconds", 3600)),
          CommandDraft("s3", org.json.JSONObject().put("type", "open_app").put("name", "spotify")),
        ))
        return InterpretationResult.Incomplete(draft)
      }
    }
    val result = GeminiCoordinator(router, extractor).interpret(InterpretationRequest(text), parser.parse(text))
    assertTrue(result is InterpretationResult.Incomplete)
    assertTrue((result as InterpretationResult.Incomplete).prompt.contains("mañana o de la tarde"))
    val repaired = result.draft.reply("de la mañana", java.util.Calendar.getInstance()) as InterpretationResult.Plan
    assertEquals(listOf(PhoneCommand.Alarm(7, 0), PhoneCommand.TemporaryMode(ModeKind.SILENT, 3600),
      PhoneCommand.OpenApp("spotify")), repaired.commands)
  }

  @Test fun incompleteExtractionCannotReplaceTheKnownAlarmHour() = runTest {
    val text = "Poné una alarma a las siete y abrí Spotify"
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") })
    val extractor = object : StructuredCommandExtractor {
      override suspend fun extract(text: String): List<PhoneCommand> = error("Typed proposal expected")
      override suspend fun interpret(request: InterpretationRequest): InterpretationResult {
        val wrongAlarm = CommandDraft("s1", org.json.JSONObject().put("type", "alarm").put("hour", 8).put("minute", 0))
        val app = CommandDraft("s2", org.json.JSONObject().put("type", "open_app").put("name", "Spotify"))
        return InterpretationResult.Incomplete(DraftPlan(listOf(wrongAlarm, app)))
      }
    }
    assertTrue(GeminiCoordinator(router, extractor).interpret(InterpretationRequest(text),
      PhoneCommandParser().parse(text)) is InterpretationResult.Rejected)
  }

  @Test fun explicitSequenceUsesGroqOnceOnlyAfterPrimaryFails() = runTest {
    val text = "Encendé la linterna y abrí Spotify"
    val parser = PhoneCommandParser()
    var fallbackCalls = 0
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") })
    val commands = listOf(PhoneCommand.Torch(true), PhoneCommand.OpenApp("spotify"))
    val coordinator = GeminiCoordinator(router,
      StructuredCommandExtractor { throw DecisionException("offline", GeminiFailureKind.UNAVAILABLE) },
      fallback = StructuredCommandExtractor { fallbackCalls++; commands })
    val result = coordinator.interpret(InterpretationRequest(text), parser.parse(text)) as InterpretationResult.Plan
    assertTrue(result.fallback)
    assertEquals(commands, result.commands)
    assertEquals(1, fallbackCalls)
  }

  @Test fun cancellingDirectExtractionDiscardsLateResults() = runTest {
    val text = "Encendé la linterna y abrí Spotify"
    val parser = PhoneCommandParser()
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") })
    val coordinator = GeminiCoordinator(router, StructuredCommandExtractor {
      withContext(NonCancellable) { delay(100); listOf(PhoneCommand.Torch(true), PhoneCommand.OpenApp("spotify")) }
    }, fallback = StructuredCommandExtractor { error("Cancelled request must not fall back") })
    var delivered = false
    val job = launch {
      coordinator.interpret(InterpretationRequest(text), parser.parse(text))
      delivered = true
    }
    runCurrent()
    job.cancelAndJoin()
    assertFalse(delivered)
  }

  @Test fun explicitSequenceRejectsTruncatedAndReorderedExtractions() = runTest {
    val text = "Poné un temporizador de diez minutos y abrí Spotify"
    val parser = PhoneCommandParser()
    val commands = ConversationSession.splitSteps(text).map { (parser.parse(it) as PhoneRoute.Local).command }
    for (proposal in listOf(commands.take(1), commands.reversed())) {
      val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") })
      val result = GeminiCoordinator(router, StructuredCommandExtractor { proposal })
        .interpret(InterpretationRequest(text), parser.parse(text))
      assertTrue(result is InterpretationResult.Rejected)
    }
  }

  @Test fun explicitClockDeadlineWorksLocallyAcrossMidnight() = runTest {
    val now = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
      clear()
      set(2026, java.util.Calendar.NOVEMBER, 18, 12, 0)
    }
    val text = "silenciar teléfono hasta las 11 am"
    val parser = PhoneCommandParser { now }
    assertTrue(parser.parse(text) is PhoneRoute.Local)
    val command = (parser.parse(text) as PhoneRoute.Local).command as PhoneCommand.TemporaryMode
    assertEquals(ModeKind.SILENT, command.kind)
    assertEquals(23 * 3600, command.seconds)
    assertEquals(now.timeInMillis + 23 * 3_600_000, command.deadlineMillis)
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    val delayed = (now.clone() as java.util.Calendar).apply { add(java.util.Calendar.MINUTE, 5) }
    assertEquals(command, DraftPlan.fromCommands(listOf(command), now).steps.single().complete(delayed))
    val dnd = parser.parse("poné no molestar hasta las 23:30") as PhoneRoute.Local
    assertEquals(PhoneCommand.TemporaryMode(ModeKind.DND, 41_400, deadlineMillis = now.timeInMillis + 41_400_000), dnd.command)
    assertTrue(parser.parse("silenciar teléfono hasta las 11") is PhoneRoute.Clarify)
    assertTrue(parser.parse("silenciar teléfono hasta hoy a las 11 am") is PhoneRoute.Unsupported)
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Gemini called") }),
      StructuredCommandExtractor { error("Gemini extraction") }, fallback = StructuredCommandExtractor { error("Groq called") })
    assertEquals(InterpretationResult.Direct(command),
      c.interpret(InterpretationRequest(text, now = now), parser.parse(text)))
  }

  @Test fun geminiExtractionFailureUsesGroqWithReview() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { decision("timer") }),
      StructuredCommandExtractor { throw DecisionException("offline", GeminiFailureKind.NETWORK) },
      fallback = StructuredCommandExtractor { listOf(PhoneCommand.Timer(600)) })
    val result = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertTrue(result is InterpretationResult.Plan)
    assertTrue((result as InterpretationResult.Plan).fallback)
    assertEquals(listOf(PhoneCommand.Timer(600)), result.commands)
  }

  @Test fun uncertainCategoryUsesGroqOnlyWithAffirmativeSafety() = runTest {
    var calls = 0
    val fallback = StructuredCommandExtractor { calls++; listOf(PhoneCommand.Timer(600)) }
    for (safety in listOf(.99, .20)) {
      val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
        SemanticDecision("timer", .70, .70, safety, .99)
      }), StructuredCommandExtractor { error("Gemini extraction") }, fallback = fallback)
      val result = c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      if (safety == .99) assertTrue((result as InterpretationResult.Plan).fallback)
      else assertTrue(result is InterpretationResult.Rejected)
    }
    assertEquals(1, calls)
  }

  @Test fun groqProposalCannotReplaceATimedActionWithAFixedAction() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("offline", GeminiFailureKind.NETWORK)
    }), StructuredCommandExtractor { error("Gemini extraction") },
      fallback = StructuredCommandExtractor { listOf(PhoneCommand.Platform(PlatformAction.SILENT_ON)) })
    val result = c.interpret(InterpretationRequest("dejá el teléfono enmudecido hasta las 11 am"), PhoneRoute.Instinct)
    assertTrue(result is InterpretationResult.Rejected)
  }

  @Test fun generalQueriesAndFixedActionsNeverExtract() = runTest {
    assertEquals(InterpretationResult.External(Destination.CHATGPT, DeliveryMode.AUTO, DestinationBasis.DECISIONS, .99, ExternalReason.CLASSIFIED),
      coordinator("general_query").interpret(InterpretationRequest("ayudame a estudiar"), PhoneRoute.Instinct))
    assertEquals(InterpretationResult.Direct(PhoneCommand.Volume(VolumeOp.DOWN)), coordinator("volume_down").interpret(InterpretationRequest("un poquito menos de sonido"), PhoneRoute.Instinct))
  }
  @Test fun explanatoryQueriesMayMentionConditionsWithoutBecomingCommands() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("general_query", .99, .99, .99, .99) })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { error("No extraction") })
    // An explicit explanation is unequivocal: a local rule, without asking Decisions.
    assertEquals(InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.LOCAL_RULE),
      c.interpret(InterpretationRequest("explicame qué pasa cuando uso wifi"), PhoneRoute.Instinct))
    // The former «Instinct …» address still names the agent explicitly, without asking Decisions.
    assertEquals(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.EXPLICIT),
      c.interpret(InterpretationRequest("Instinct contame si mañana llueve"), PhoneRoute.Instinct))
  }

  @Test fun onlyParameterActionsExtractAndRequirePreview() = runTest {
    val result = coordinator("timer", StructuredCommandExtractor { listOf(PhoneCommand.Timer(600)) })
      .interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
  }

  @Test fun disagreementBetweenClassificationAndExtractionRetainsAnAmbiguousPhoneRequest() = runTest {
    val result = coordinator("timer", StructuredCommandExtractor { listOf(PhoneCommand.Alarm(7, 0)) })
      .interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertTrue(result is InterpretationResult.Rejected)
  }

  @Test fun highConfidenceIgnoresBackupAndEvenAStrongQueryPredictionCannotSendAPhoneRequest() = runTest {
    val noGroq = StructuredCommandExtractor { error("Fallback called for healthy Decisions") }
    val noExtraction = StructuredCommandExtractor { error("No extraction expected") }
    val high = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      SemanticDecision("volume_down", .97, .97, .99, .99)
    }), noExtraction, fallback = noGroq)
    assertEquals(InterpretationResult.Direct(PhoneCommand.Volume(VolumeOp.DOWN)),
      high.interpret(InterpretationRequest("un poquito menos de sonido"), PhoneRoute.Instinct))
    val misclassified = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { decision("general_query") }),
      noExtraction, fallback = noGroq)
    assertTrue(misclassified.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      is InterpretationResult.Rejected)
  }

  @Test fun temporaryDecisionsFailuresUseIndependentFallbackOnce() = runTest {
    for (kind in listOf(GeminiFailureKind.UNAVAILABLE, GeminiFailureKind.QUOTA,
      GeminiFailureKind.SERVER, GeminiFailureKind.NETWORK, GeminiFailureKind.INVALID_RESPONSE,
      GeminiFailureKind.AUTH)) {
      var calls = 0
      val router = HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("error", kind) })
      val fallback = StructuredCommandExtractor { calls++; listOf(PhoneCommand.Timer(600)) }
      val result = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
        fallback = fallback).interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      assertTrue(result is InterpretationResult.Plan)
      assertEquals(1, calls)
    }
  }

  @Test fun timeoutOpensBreakerAndLocalRequestsStillBypassBothProviders() = runTest {
    var decisions = 0
    var fallbacks = 0
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      if (++decisions <= 2) awaitCancellation()
      decision("torch_on")
    })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
      fallback = StructuredCommandExtractor { fallbacks++; listOf(PhoneCommand.Torch(true)) },
      breaker = DecisionsCircuitBreaker(clock = { currentTime }))
    val request = InterpretationRequest("iluminá acá")
    repeat(3) { assertTrue(c.interpret(request, PhoneRoute.Instinct) is InterpretationResult.Plan) }
    assertEquals(2, decisions)
    assertEquals(3, fallbacks)
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)),
      c.interpret(InterpretationRequest("prendé la linterna"), PhoneRoute.Local(PhoneCommand.Torch(true))))
    advanceTimeBy(30_000)
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)), c.interpret(request, PhoneRoute.Instinct))
    assertEquals(3, decisions)
    assertEquals(3, fallbacks)
  }

  @Test fun lowConfidenceAndLocalRestrictionsCannotBeBypassed() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("torch_on", .93, .93, .99, .99) })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Must not extract") })
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)), c.interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct))
    for (text in listOf("no prendas la linterna", "prendé la linterna cuando llegue", "llevame a Retiro sin peajes")) {
      assertTrue(text, coordinator("torch_on").interpret(InterpretationRequest(text), PhoneRoute.Instinct) is InterpretationResult.Rejected)
    }
  }

  @Test fun nearbyGroqAgreementKeepsTargetAndRequiresReview() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      SemanticDecision("media_stop_spotify", .89, .89, .99, .99)
    })
    val verifier = IntentVerifier { request, choice ->
      assertEquals("cortá lo que está reproduciendo Spotify", request.text)
      assertEquals("media_stop_spotify", choice)
      VerificationResult.Confirmed
    }
    val result = GeminiCoordinator(router, StructuredCommandExtractor { error("No extraction") }, verifier)
      .interpret(InterpretationRequest("cortá lo que está reproduciendo Spotify"), PhoneRoute.Instinct)
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Media(MediaOp.STOP, MediaApp.SPOTIFY.packageName))), result)
  }

  @Test fun groqDisagreementOrTimeoutRetainsTheRequest() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      SemanticDecision("vibrate_on", .93, .93, .98, .98)
    })
    val request = InterpretationRequest("dejalo solo con vibraciones")
    val extractor = StructuredCommandExtractor { error("No extraction") }
    val denied = GeminiCoordinator(router, extractor, IntentVerifier { _, _ -> VerificationResult.Denied })
      .interpret(request, PhoneRoute.Instinct)
    assertTrue(denied is InterpretationResult.Rejected)
    val timeout = GeminiCoordinator(router, extractor, IntentVerifier { _, _ -> awaitCancellation() })
      .interpret(request, PhoneRoute.Instinct)
    assertEquals(GeminiFailureKind.TIMEOUT, (timeout as InterpretationResult.Failure).kind)
  }

  @Test fun aTechnicalVerifierFailureAllowsOnlyAValidatedFallbackPreview() = runTest {
    val request = InterpretationRequest("avisame en unos diez minutos")
    val failure = InterpretationResult.Failure(GeminiFailureKind.NETWORK, "sin red")
    for (seconds in listOf(600, 300)) {
      var calls = 0
      val coordinator = GeminiCoordinator(verifying("timer"), StructuredCommandExtractor {
          throw DecisionException("caído", GeminiFailureKind.SERVER)
        },
        IntentVerifier { _, _ -> VerificationResult.Failed(failure) },
        fallback = StructuredCommandExtractor { calls++; listOf(PhoneCommand.Timer(seconds)) })
      val result = coordinator.interpret(request, PhoneRoute.Instinct)
      if (seconds == 600) assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
      else assertTrue(result is InterpretationResult.Rejected)
      assertEquals(1, calls)
    }
  }

  @Test fun sharedGroqUsesOnlyOneOperationEvenWhenDecisionsIsSlow() = runTest {
    val request = InterpretationRequest("avisame en unos diez minutos")
    for (canClassify in listOf(true, false)) {
      val shared = SharedProvider(VerificationResult.Confirmed) {
        delay(1_000)
        listOf(PhoneCommand.Timer(600))
      }
      val router = HybridPhoneRouter({ true }, DecisionClassifier {
        if (!canClassify) {
          delay(2_000)
          throw DecisionException("sin red", GeminiFailureKind.NETWORK)
        }
        SemanticDecision("timer", .91, .91, .99, .99)
      })
      val began = currentTime
      val result = GeminiCoordinator(router, StructuredCommandExtractor { listOf(PhoneCommand.Timer(600)) },
        shared, shared).interpret(request, PhoneRoute.Instinct)
      assertTrue(result is InterpretationResult.Plan)
      assertEquals(if (canClassify) 0 else 1, shared.extractions)
      assertEquals(if (canClassify) 1 else 0, shared.verifications)
      if (!canClassify) assertEquals(3_000L, currentTime - began)
    }
  }

  @Test fun failedSharedVerificationUsesTheSamePrefetchedGeminiProposalAndKeepsReview() = runTest {
    val request = InterpretationRequest("avisame en unos diez minutos")
    for (kind in listOf(GeminiFailureKind.NETWORK, GeminiFailureKind.TIMEOUT, GeminiFailureKind.QUOTA, GeminiFailureKind.SERVER)) {
      for (seconds in listOf(600, 300)) {
        val groq = SharedProvider(VerificationResult.Failed(InterpretationResult.Failure(kind, "Groq no disponible"))) {
          error("Groq extraction must not run")
        }
        var geminiCalls = 0
        val coordinator = GeminiCoordinator(verifying("timer"), StructuredCommandExtractor {
          geminiCalls++
          listOf(PhoneCommand.Timer(seconds))
        }, groq, groq)
        val result = coordinator.interpret(request, PhoneRoute.Instinct)
        if (seconds == 600) assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
        else assertTrue(result is InterpretationResult.Rejected)
        assertEquals(1, geminiCalls)
        assertEquals(1, groq.verifications)
        assertEquals(0, groq.extractions)
      }
    }
  }

  @Test fun globalBudgetOwnsTheTimeoutWhenStagesStillHaveTime() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      delay(3_900)
      decision("timer")
    })
    val coordinator = GeminiCoordinator(router,
      StructuredCommandExtractor { delay(3_900); throw DecisionException("falló", GeminiFailureKind.SERVER) },
      // The budget on virtual time: the real clock would let a real millisecond end it at 11 999.
      fallback = StructuredCommandExtractor { awaitCancellation() }, budgetClock = { testScheduler.currentTime })
    val result = coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertEquals(12_000L, currentTime)
    assertEquals(HealthCode.BUDGET_EXHAUSTED, (result as InterpretationResult.Failure).healthCode())
  }

  @Test fun aBudgetAlmostSpentByDecisionsStartsNoFallback() = runTest {
    var fallbackCalls = 0
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      delay(3_900)
      throw DecisionException("falló", GeminiFailureKind.SERVER)
    })
    val coordinator = GeminiCoordinator(router, StructuredCommandExtractor { error("No primary extraction") },
      fallback = StructuredCommandExtractor { fallbackCalls++; listOf(PhoneCommand.Timer(600)) },
      budgetClock = { testScheduler.currentTime })
    val deadline = com.example.ai.AiDeadline(com.example.ai.AiBudgets.Kind.COMMAND, 4_200) { testScheduler.currentTime }
    val result = withContext(deadline) { coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct) }
    // 300 ms left: a call that cannot finish is not sent.
    assertEquals(0, fallbackCalls)
    assertEquals(HealthCode.BUDGET_EXHAUSTED, (result as InterpretationResult.Failure).healthCode())
    assertEquals(3_900L, currentTime)
  }

  @Test fun theFallbackGetsWhatIsLeftNotAWindowOfItsOwn() = runTest {
    var fallbackStarted = -1L
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      delay(3_000)
      throw DecisionException("falló", GeminiFailureKind.SERVER)
    })
    val coordinator = GeminiCoordinator(router, StructuredCommandExtractor { error("No primary extraction") },
      fallback = StructuredCommandExtractor { fallbackStarted = testScheduler.currentTime; awaitCancellation() },
      budgetClock = { testScheduler.currentTime })
    val deadline = com.example.ai.AiDeadline(com.example.ai.AiBudgets.Kind.COMMAND, 7_000) { testScheduler.currentTime }
    val result = withContext(deadline) { coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct) }
    assertEquals(3_000L, fallbackStarted)
    // The fallback's own 6 s would have ended at 9 s: it had the 4 s left of the request instead.
    assertEquals(7_000L, currentTime)
    assertEquals(GeminiFailureKind.TIMEOUT, (result as InterpretationResult.Failure).kind)
  }

  @Test fun aProviderTimeoutInsideDecisionsLeavesTimeForTheFallback() = runTest {
    var fallbackCalls = 0
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      withTimeout(1_000) { awaitCancellation() }
    })
    val coordinator = GeminiCoordinator(router, StructuredCommandExtractor { error("No primary extraction") },
      fallback = StructuredCommandExtractor {
        fallbackCalls++
        delay(2_000)
        listOf(PhoneCommand.Timer(600))
      })
    val result = coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
    assertEquals(1, fallbackCalls)
    assertEquals(3_000L, currentTime)
  }

  @Test fun a429InDecisionsHonorsTheRetryAfterWindow() {
    var now = 1_000L
    val breaker = DecisionsCircuitBreaker(clock = { now })
    breaker.complete(checkNotNull(breaker.acquire()), GeminiFailureKind.QUOTA, retryAfterMillis = 5_000L)
    now += 4_999L
    assertNull(breaker.acquire())
    now++
    assertTrue(checkNotNull(breaker.acquire()).probe)
    assertNull(breaker.acquire())
  }

  @Test fun sharedGroqRateLimitDoesNotCallExtractionOnTheSameModel() = runTest {
    val quota = InterpretationResult.Failure(GeminiFailureKind.QUOTA, "cuota agotada", HealthCode.QUOTA.name)
    val shared = SharedProvider(VerificationResult.Failed(quota)) { error("A shared quota must not trigger another call") }
    val coordinator = GeminiCoordinator(verifying("vibrate_on"), StructuredCommandExtractor { error("No extraction") },
      shared, shared)
    assertEquals(quota, coordinator.interpret(InterpretationRequest("dejalo solo con vibraciones"), PhoneRoute.Instinct))
    assertEquals(0, shared.extractions)
  }

  @Test fun groqIsSkippedForCertainDecisionsAndUncertainSafety() = runTest {
    val extractor = StructuredCommandExtractor { error("No extraction") }
    val verifier = IntentVerifier { _, _ -> error("Groq must be skipped") }
    val certain = HybridPhoneRouter({ true }, DecisionClassifier { decision("vibrate_on") })
    assertEquals(InterpretationResult.Direct(PhoneCommand.Platform(PlatformAction.VIBRATE_ON)),
      GeminiCoordinator(certain, extractor, verifier)
        .interpret(InterpretationRequest("dejalo solo con vibraciones"), PhoneRoute.Instinct))
    for (reading in listOf(
      SemanticDecision("vibrate_on", .849, .849, .99, .99),
      SemanticDecision("vibrate_on", .945, .945, .01, .99),
      SemanticDecision("workflow", .845, .845, .99, .99),
    )) {
      val router = HybridPhoneRouter({ true }, DecisionClassifier { reading })
      assertTrue(GeminiCoordinator(router, extractor, verifier)
        .interpret(InterpretationRequest("dejalo solo con vibraciones"), PhoneRoute.Instinct) is InterpretationResult.Rejected)
    }
  }

  /** With every provider down, a phone request is never handed to Instinct on a guess: it fails and says so. */
  @Test fun anOrderNoProviderCanValidateIsNotSentToInstinct() = runTest {
    val extractor = StructuredCommandExtractor { error("No extraction") }
    val uncertain = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("unsupported", .5, .5, .5, .5) })
    val failing = HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("offline", GeminiFailureKind.SERVER) })
    for (router in listOf(uncertain, failing)) {
      val c = GeminiCoordinator(router, extractor,
        fallback = StructuredCommandExtractor { throw DecisionException("offline", GeminiFailureKind.NETWORK) })
      for (text in listOf("avisame en unos diez minutos", "revisá Fidelo y después mandale un mensaje a Juan", "Che, bajá el volumen"))
        assertTrue(text, c.interpret(InterpretationRequest(text), PhoneRoute.Instinct) !is InterpretationResult.External)
    }
  }

  @Test fun workflowCanReviewSoundModeAndTargetedMediaTogether() = runTest {
    val commands = listOf(PhoneCommand.Platform(PlatformAction.VIBRATE_ON),
      PhoneCommand.Media(MediaOp.STOP, MediaApp.YOUTUBE.packageName))
    val result = coordinator("workflow", StructuredCommandExtractor { commands })
      .interpret(InterpretationRequest("activá vibración y detené YouTube"), PhoneRoute.Instinct)
    assertEquals(commands, (result as InterpretationResult.Plan).commands)
  }

  @Test fun extractionCannotExtendTheSharedDeadline() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { delay(3900); decision("timer") })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { delay(9000); listOf(PhoneCommand.Timer(1)) })
    val start = currentTime
    val result = c.interpret(InterpretationRequest("avisame más tarde"), PhoneRoute.Instinct)
    assertTrue(result is InterpretationResult.Failure)
    assertTrue(currentTime - start <= 12000)
  }

  @Test fun parentCancellationPropagatesWithoutFallback() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { awaitCancellation() })
    val job = async { GeminiCoordinator(router, StructuredCommandExtractor { error("No fallback") })
      .interpret(InterpretationRequest("iluminá acá"), PhoneRoute.Instinct) }
    runCurrent(); job.cancelAndJoin(); assertTrue(job.isCancelled)
  }
  @Test fun unavailableFallbackCannotReclassifyRecognizedPhoneRequestAsQuery() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("unavailable", GeminiFailureKind.UNAVAILABLE) })
    val extractor = object : StructuredCommandExtractor {
      override suspend fun extract(text: String): List<PhoneCommand> = error("Typed result expected")
      override suspend fun interpret(request: InterpretationRequest): InterpretationResult = InterpretationResult.External(com.example.phone.Destination.CHATGPT)
    }
    val result = GeminiCoordinator(router, StructuredCommandExtractor { throw DecisionException("offline") }, fallback = extractor).interpret(InterpretationRequest("necesito luz con la linterna"),
      PhoneRoute.Unsupported("Recognized phone request", recoverable = true))
    assertTrue(result is InterpretationResult.Rejected)
  }
  @Test fun bothProvidersOfflineRetainAndroidButAllowClearlyGeneralQuestions() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("offline", GeminiFailureKind.SERVER) })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
      fallback = StructuredCommandExtractor { throw DecisionException("offline", GeminiFailureKind.NETWORK) })
    val query = c.interpret(InterpretationRequest("¿Dónde se juega la final?"), PhoneRoute.Instinct) as InterpretationResult.External
    // A failure never delivers by itself: the person picks the destination.
    assertTrue(query.needsConfirmation)
    assertNull(query.destination)
    assertEquals(ExternalReason.TECHNICAL_FAILURE, query.reason)
    assertEquals(GeminiFailureKind.NETWORK, query.failure?.kind)
    assertTrue(c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct) is InterpretationResult.Failure)
    val parser = PhoneCommandParser()
    for (text in listOf("Abrí Spotify", "Encendé la linterna", "Silenciá el teléfono",
      "Poné un temporizador de diez minutos", "Bajá el volumen")) {
      val local = parser.parse(text) as PhoneRoute.Local
      assertEquals(text, InterpretationResult.Direct(local.command), c.interpret(InterpretationRequest(text), local))
    }
  }

  @Test fun fullyParsedWorkflowNeedsNoProvidersAndStillRequiresPreview() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Gemini called") })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
      fallback = StructuredCommandExtractor { error("Groq called") })
    val text = "prendé la linterna y bajá el volumen"
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Torch(true), PhoneCommand.Volume(VolumeOp.DOWN))),
      c.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text)))
  }

  @Test fun localWorkflowDoesNotTreatAnUnresolvedAppNameAsACompleteStep() = runTest {
    val c = GeminiCoordinator(
      HybridPhoneRouter({ true }, DecisionClassifier { error("Unexpected Decisions call") }),
      object : StructuredCommandExtractor {
        override suspend fun extract(text: String): List<PhoneCommand> = error("Typed proposal expected")
        override suspend fun interpret(request: InterpretationRequest): InterpretationResult = InterpretationResult.External(com.example.phone.Destination.CHATGPT)
      },
    )
    val text = "bajá el volumen y abrí AplicacionInexistente"
    assertTrue(c.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
      is InterpretationResult.Rejected)
  }

  @Test fun fallbackCannotOmitOrReorderRecognizedWorkflowSteps() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("offline", GeminiFailureKind.SERVER) })
    val text = "iluminá acá y bajá el volumen"
    val torch = PhoneCommand.Torch(true)
    val volume = PhoneCommand.Volume(VolumeOp.DOWN)
    for (commands in listOf(listOf(torch), listOf(volume, torch), listOf(torch, volume))) {
      val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
        fallback = StructuredCommandExtractor { commands })
      val result = c.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
      if (commands == listOf(torch, volume)) assertEquals(commands, (result as InterpretationResult.Plan).commands)
      else assertTrue(result is InterpretationResult.Rejected)
    }
  }

  @Test fun negativeQuotedOrConditionalTurnsNeverReachEitherProvider() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Gemini called") })
    val c = GeminiCoordinator(router, StructuredCommandExtractor { error("Gemini extraction") },
      fallback = StructuredCommandExtractor { error("Groq called") })
    for (text in listOf("«encendé la linterna»", "Dijo: abrí Spotify", "Imaginá que abro Spotify",
      "no prendas la linterna", "en caso de que llueva prendé la linterna")) {
      assertTrue(text, c.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text)) is InterpretationResult.Rejected)
    }
  }

  @Test fun fixedDecisionCannotDiscardDurationOrOtherSteps() = runTest {
    for (text in listOf("encendeme la linterna durante diez minutos", "iluminá acá y abrí Spotify")) {
      val result = coordinator("torch_on").interpret(InterpretationRequest(text), PhoneRoute.Instinct)
      assertTrue(text, result is InterpretationResult.Rejected)
    }
  }

  // Groq's confirmation and the extraction in parallel (VERIFY with a choice that needs extraction).
  private fun verifying(choice: String) = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision(choice, .89, .89, .99, .99) })

  @Test fun conGroqQueConfirmaElResultadoEsElMismoYLasLlamadasSeSolapan() = runTest {
    val text = "avisame en unos diez minutos"
    val extractor = StructuredCommandExtractor { delay(1_500); listOf(PhoneCommand.Timer(600)) }
    // The same extraction without a verification: what the sequential path used after Groq confirmed.
    val sequential = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { decision("timer") }), extractor)
      .interpret(InterpretationRequest(text), PhoneRoute.Instinct)
    assertTrue(sequential.toString(), sequential is InterpretationResult.Plan)
    val began = currentTime
    var verifyStarted = -1L
    var extractStarted = -1L
    val parallel = GeminiCoordinator(verifying("timer"),
      StructuredCommandExtractor { extractStarted = currentTime - began; extractor.extract(it) },
      IntentVerifier { _, choice -> assertEquals("timer", choice); verifyStarted = currentTime - began; delay(1_000); VerificationResult.Confirmed })
      .interpret(InterpretationRequest(text), PhoneRoute.Instinct)
    // DraftPlan compares by identity: the same commands, the same flags and the same draft steps.
    sequential as InterpretationResult.Plan; parallel as InterpretationResult.Plan
    assertEquals(sequential.commands, parallel.commands)
    assertEquals(sequential.fallback, parallel.fallback)
    assertEquals(sequential.draft?.steps?.map { it.json().toString() }, parallel.draft?.steps?.map { it.json().toString() })
    assertEquals("Both calls start together", 0L, verifyStarted)
    assertEquals(0L, extractStarted)
    assertEquals("1 s of Groq and 1,5 s of Gemini take 1,5 s, not 2,5 s", 1_500L, currentTime - began)
  }

  @Test fun anEarlyTimeoutDoesNotRepeatTheSameExtraction() = runTest {
    val request = InterpretationRequest("avisame en unos diez minutos")
    for (fails in listOf(true, false)) {
      var calls = 0
      val coordinator = GeminiCoordinator(verifying("timer"), StructuredCommandExtractor {
        calls++
        if (fails) throw DecisionException("plazo anticipado", GeminiFailureKind.TIMEOUT)
        listOf(PhoneCommand.Timer(600))
      }, IntentVerifier { _, _ -> delay(100); VerificationResult.Confirmed })
      val interpreted = coordinator.interpret(request, PhoneRoute.Instinct)
      if (fails) assertEquals(GeminiFailureKind.TIMEOUT, (interpreted as InterpretationResult.Failure).kind)
      else assertEquals(listOf(PhoneCommand.Timer(600)), (interpreted as InterpretationResult.Plan).commands)
      assertEquals(1, calls)
    }
  }

  @Test fun laExtraccionEnParaleloSoloCorreConSusTresCondiciones() = runTest {
    // Cuándo empieza la extracción respecto de una confirmación de Groq que tarda 1 s.
    suspend fun startOf(text: String, health: DecisionsCircuitBreaker, verifier: IntentVerifier?): Long? {
      val began = currentTime
      var started: Long? = null
      GeminiCoordinator(verifying("timer"), StructuredCommandExtractor { started = currentTime - began; listOf(PhoneCommand.Timer(600)) },
        verifier, extractionHealth = health).interpret(InterpretationRequest(text), PhoneRoute.Instinct)
      return started
    }
    val groq = IntentVerifier { _, _ -> delay(1_000); VerificationResult.Confirmed }
    fun healthy() = DecisionsCircuitBreaker(clock = { currentTime })
    assertEquals("junto con la verificación", 0L, startOf("avisame en unos diez minutos", healthy(), groq))
    assertNull("sin verificador no se extrae", startOf("avisame en unos diez minutos", healthy(), null))
    assertNull("parámetros leídos en el teléfono", startOf("Estoy cocinando. Poné un temporizador de 10 minutos", healthy(), groq))
    val failing = healthy().apply { repeat(3) { record(GeminiFailureKind.SERVER) } }
    assertTrue(failing.openRecently())
    assertEquals("extracción con fallas recientes: espera a Groq", 1_000L, startOf("avisame en unos diez minutos", failing, groq))
  }

  @Test fun modelQuotaIsSharedAcrossInstancesAndIsolatedByModelCredentialAndProvider() {
    var now = 1L
    val gates = GeminiTransport.ModelQuotas { now }
    val provider = GeminiTransport.Provider.GEMINI
    val affected = gates.circuit(provider, "one", "credential")
    affected.complete(checkNotNull(affected.acquire()), ProviderCircuit.Outcome.Open(100))
    assertNull(gates.circuit(provider, "one", "credential").acquire())
    assertTrue(gates.circuit(provider, "two", "credential").acquire() != null)
    assertTrue(gates.circuit(provider, "one", "another").acquire() != null)
    assertTrue(gates.circuit(GeminiTransport.Provider.GROQ, "one", "credential").acquire() != null)
    now += 100
    assertTrue(checkNotNull(affected.acquire()).probe)
    assertNull(affected.acquire())
  }

  @Test fun aLateCancelledProbeCannotCompleteANewerHalfOpenProbe() {
    var now = 0L
    val gate = ProviderCircuit(1, 10, clock = { now })
    gate.complete(checkNotNull(gate.acquire()), ProviderCircuit.Outcome.Open(10))
    now = 10
    val cancelled = checkNotNull(gate.acquire())
    gate.abandon(cancelled)
    val inFlight = checkNotNull(gate.acquire())
    assertTrue(inFlight.probe)
    assertTrue(!gate.complete(cancelled, ProviderCircuit.Outcome.Open(100)))
    assertNull(gate.acquire())
    gate.complete(inFlight, ProviderCircuit.Outcome.Success)
    assertTrue(checkNotNull(gate.acquire()).probe == false)
  }

  @Test fun conGroqQueRechazaElErrorEsElDeHoyYLaExtraccionNoSeUsa() = runTest {
    LocalCounters.drain()
    try {
      for (verifier in listOf(IntentVerifier { _, _ -> delay(1_000); VerificationResult.Denied })) {
        var extractionCancelled = false
        var extractionFinished = false
        val began = currentTime
        val result = GeminiCoordinator(verifying("timer"), StructuredCommandExtractor {
          try { delay(1_500); extractionFinished = true; listOf(PhoneCommand.Timer(600)) }
          catch (e: CancellationException) { extractionCancelled = true; throw e }
        }, verifier).interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
        assertTrue(result is InterpretationResult.Rejected ||
          result is InterpretationResult.Failure && result.kind == GeminiFailureKind.INVALID_RESPONSE)
        assertTrue(extractionCancelled)
        assertFalse(extractionFinished)
        assertEquals("Nothing waits for the discarded extraction", 1_000L, currentTime - began)
      }
      assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.EXTRACTION_DISCARDED_UNVERIFIED])
      // An extraction that already answered is discarded the same way: the request does not become a phone action.
      val ready = GeminiCoordinator(verifying("timer"), StructuredCommandExtractor { listOf(PhoneCommand.Timer(600)) },
        IntentVerifier { _, _ -> delay(1_000); VerificationResult.Denied }).interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
      assertTrue(ready is InterpretationResult.Rejected)
      assertEquals(2L, LocalCounters.peek()[LocalCounters.Key.EXTRACTION_DISCARDED_UNVERIFIED])
    } finally { LocalCounters.drain() }
  }

  @Test fun conCancelacionNingunaSigueViva() = runTest {
    var verifyCancelled = false
    var extractionCancelled = false
    val c = GeminiCoordinator(verifying("timer"), StructuredCommandExtractor {
      try { awaitCancellation() } catch (e: CancellationException) { extractionCancelled = true; throw e }
    }, IntentVerifier { _, _ ->
      try { awaitCancellation() } catch (e: CancellationException) { verifyCancelled = true; throw e }
    })
    val job = launch { c.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct) }
    advanceTimeBy(500); runCurrent()
    job.cancelAndJoin()
    assertTrue(verifyCancelled)
    assertTrue(extractionCancelled)
    assertTrue(job.isCancelled)
  }

  @Test fun lasEleccionesFijasNoLanzanExtraccion() = runTest {
    var extracted = false
    val result = GeminiCoordinator(verifying("vibrate_on"), StructuredCommandExtractor { extracted = true; emptyList() },
      IntentVerifier { _, _ -> delay(1_000); VerificationResult.Confirmed })
      .interpret(InterpretationRequest("dejalo solo con vibraciones"), PhoneRoute.Instinct)
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Platform(PlatformAction.VIBRATE_ON))), result)
    assertFalse(extracted)
  }

  // --- Decision 2 migration: the real client inside the coordinator, with a fake network. ---

  private fun decisionsReply(choice: String): String {
    val probabilities = org.json.JSONObject()
    GeminiDecisionsClient.choices.keys.forEach { probabilities.put(it, if (it == choice) 1.0 else 0.0) }
    return org.json.JSONObject().put("answers", org.json.JSONObject()
      .put("action", org.json.JSONObject().put("type", "choice").put("choice", choice).put("probabilities", probabilities).put("confidence", 1.0))
      .put("unconditional", org.json.JSONObject().put("type", "noul").put("noul", 1.0).put("confidence", 1.0))).toString()
  }
  private fun model(exchange: FakeHttp.Exchange) = org.json.JSONObject(exchange.bodyText()).getString("model")
  private val rejectDecision2 = """{"error":{"code":404,"message":"models/gemini-decision-2 is not found for API version v1beta.","status":"NOT_FOUND"}}"""

  @Test fun unaSolaClasificacionConRespaldoDeModeloEnviaAChatGptSinGroqNiExtraccion() = runBlocking {
    val http = FakeHttp { exchange ->
      if (model(exchange) == DecisionsModels.PRIMARY) FakeHttp.Reply(404, rejectDecision2)
      else FakeHttp.Reply(200, decisionsReply(ExternalChoices.GENERAL_QUERY))
    }
    var fallbackCalls = 0
    val client = GeminiDecisionsClient({ "key" }, http, { DecisionsModelMode.AUTO }, DecisionsModels.Availability { 0L })
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, client), StructuredCommandExtractor { error("No extraction expected") },
      fallback = StructuredCommandExtractor { fallbackCalls++; error("No Groq expected") })
    val result = coordinator.interpret(InterpretationRequest("ayudame a estudiar geografía"), PhoneRoute.Instinct)
    assertEquals(Destination.CHATGPT, (result as InterpretationResult.External).destination)
    // The deliberately automatic policy: a destination Decisions chose is delivered without another confirmation.
    assertEquals(DeliveryMode.AUTO, result.mode)
    assertEquals(DestinationBasis.DECISIONS, result.basis)
    assertEquals(listOf(DecisionsModels.PRIMARY, DecisionsModels.COMPATIBILITY), http.exchanges.map(::model))
    assertEquals(0, fallbackCalls)
  }

  @Test fun unaRespuestaValidaDeDecision2EsUnSoloPedidoYLasRutasLocalesNoConsultan() = runBlocking {
    val http = FakeHttp { FakeHttp.Reply(200, decisionsReply(ExternalChoices.DELEGATED_TASK)) }
    val client = GeminiDecisionsClient({ "key" }, http, { DecisionsModelMode.AUTO }, DecisionsModels.Availability { 0L })
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, client), StructuredCommandExtractor { error("No extraction expected") })
    val delegated = coordinator.interpret(InterpretationRequest("fijate si me contestaron el correo de la inmobiliaria"), PhoneRoute.Instinct)
    assertEquals(Destination.DOT, (delegated as InterpretationResult.External).destination)
    assertEquals(1, http.exchanges.size)
    // A command the phone already read never reaches Decisions.
    val local = coordinator.interpret(InterpretationRequest("prendé la linterna"), PhoneRoute.Local(PhoneCommand.Torch(true)))
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)), local)
    assertEquals(1, http.exchanges.size)
  }

  @Test fun elRespaldoDeModeloRespetaElPlazoDeDecisionsYLuegoUsaGroq() = runBlocking {
    // Decision 2 is rejected after 3.5 s; Decision 1 would need longer than the 4 s stage allows.
    val http = FakeHttp { exchange ->
      if (model(exchange) == DecisionsModels.PRIMARY) { Thread.sleep(3_500); FakeHttp.Reply(404, rejectDecision2) }
      else exchange.awaitCancel()
    }
    var groq = 0
    val client = GeminiDecisionsClient({ "key" }, http, { DecisionsModelMode.AUTO }, DecisionsModels.Availability { 0L })
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, client), StructuredCommandExtractor { error("No extraction expected") },
      fallback = StructuredCommandExtractor { groq++; listOf(PhoneCommand.Timer(600)) })
    val began = System.nanoTime()
    val result = coordinator.interpret(InterpretationRequest("avisame en unos diez minutos"), PhoneRoute.Instinct)
    val elapsed = (System.nanoTime() - began) / 1_000_000
    assertEquals(listOf(PhoneCommand.Timer(600)), (result as InterpretationResult.Plan).commands)
    assertEquals(1, groq)
    assertTrue("Decisions stage took $elapsed ms", elapsed < 5_000)
    assertTrue(http.exchanges.size <= 2)
    assertTrue(http.exchanges.drop(1).all { it.readMillis <= 500 && it.isCanceled })
  }
}
