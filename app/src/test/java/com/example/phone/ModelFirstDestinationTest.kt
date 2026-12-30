package com.example.phone

import com.example.ai.AiProvider
import com.example.context.SharedTextContext
import com.example.ui.ExternalDelivery
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.102.0: with «IA primero», a clear destination leaves without a card, and only what must ask asks. No network. */
class ModelFirstDestinationTest {
  private fun now(): Calendar = Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply { clear(); set(2026, 11, 16, 10, 0) }

  private class Reader(val provider: AiProvider, val kind: String?) : RequestReader {
    override fun ready() = true
    override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(provider, "m") {
      kind?.let(ModelReading::External) ?: throw DecisionException("falla", GeminiFailureKind.SERVER)
    })
  }

  private fun coordinator(vararg readers: Reader) = GeminiCoordinator(
    HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions no es un paso previo") }), StructuredCommandExtractor { error("extractor clásico") },
    online = { true }, readers = readers.toList(), modelFirst = { true }, onFellBack = {})

  private fun read(text: String, kind: String, context: SharedTextContext? = null, draft: DraftPlan? = null, backup: Boolean = false): InterpretationResult {
    val readers = if (backup) arrayOf(Reader(AiProvider.GEMINI, null), Reader(AiProvider.GROQ, kind)) else arrayOf(Reader(AiProvider.GEMINI, kind))
    return runBlocking {
      coordinator(*readers).interpret(InterpretationRequest(text, draft, now = now(), sourceContext = context), PhoneCommandParser(::now).parse(text))
    }
  }
  private fun decision(result: InterpretationResult) = ExternalDelivery.decide(result as InterpretationResult.External,
    ExternalDelivery.Context({ true }, { true }, localTranscription = false, dictation = false))
  private val context = SharedTextContext("Texto compartido", SharedTextContext.Source.SHARED)

  private fun assertAsks(text: String, kind: String, reason: String? = null, context: SharedTextContext? = null, backup: Boolean = false) {
    val result = read(text, kind, context, backup = backup)
    assertTrue("$text: $result", result is InterpretationResult.External && result.needsConfirmation)
    assertEquals(text, ExternalDelivery.Decision.Ask(reason), decision(result))
  }

  @Test fun aClearTaskLeavesForTheDotUnasked() {
    for (text in listOf("Fijate si llegó algún mail de Expanish", "Buscá en mi Drive el contrato de coproducción", "Resumime los mensajes de hoy en Slack",
      "Averiguá cuánto sale inscribir una película en Berlinale", "Fijate qué festivales cierran inscripción en enero y pasame la lista")) {
      val result = read(text, ExternalChoices.DELEGATED_TASK)
      assertEquals(text, InterpretationResult.External(Destination.DOT, DeliveryMode.AUTO, DestinationBasis.DECISIONS), result)
      assertEquals(text, ExternalDelivery.Decision.Deliver(Destination.DOT), decision(result))
    }
  }

  @Test fun aClearQueryLeavesForChatGptUnaskedEvenWithoutAQuestion() {
    for (text in listOf("Dame cinco ejercicios de subjuntivo para nivel B2", "Traducí al inglés esta frase, me quedé sin aire", "Haceme un resumen de El Aleph",
      "A qué temperatura se cocina un huevo perfecto", "Quién dirigió Zama")) {
      val result = read(text, ExternalChoices.GENERAL_QUERY)
      assertEquals(text, InterpretationResult.External(Destination.CHATGPT, DeliveryMode.AUTO, DestinationBasis.DECISIONS), result)
    }
  }

  @Test fun theBackupsReadingAsksAndIsTheOnlyOneThatSaysSo() {
    val said = "Gemini tuvo un problema en su servidor. Lo sugirió el intérprete de respaldo; confirmá el destino."
    assertAsks("Averiguá cuánto sale inscribir una película en Berlinale", ExternalChoices.DELEGATED_TASK, said, backup = true)
    assertAsks("Quién dirigió Zama", ExternalChoices.GENERAL_QUERY, said, backup = true)
  }

  @Test fun sharedTextAsksWithoutBlamingTheBackup() {
    assertAsks("Averiguá quién lo escribió", ExternalChoices.DELEGATED_TASK, context = context)
    assertAsks("Haceme un resumen de esto", ExternalChoices.GENERAL_QUERY, context = context)
  }

  @Test fun aPhoneActionJoinedToATaskAsks() {
    assertAsks("Bajá el volumen y revisá mis correos", ExternalChoices.DELEGATED_TASK)
    // The other part says nothing the phone recognizes: the phone order is enough.
    assertAsks("Pausá la música y averiguá a qué hora abre el banco", ExternalChoices.DELEGATED_TASK)
  }

  @Test fun whatThisPhoneHoldsOfThePersonAsks() {
    assertAsks("Haceme un resumen de mis notificaciones", ExternalChoices.GENERAL_QUERY)
    assertAsks("Resumime mis mensajes sin leer", ExternalChoices.DELEGATED_TASK)
  }

  @Test fun anAmbiguousRequestHasNoDestinationAndADraftIsNeverLeft() {
    val doubtful = read("Lo del viernes", ExternalChoices.AMBIGUOUS) as InterpretationResult.External
    assertNull(doubtful.destination)
    assertEquals(ExternalDelivery.Decision.Ask(null), decision(doubtful))
    val draft = DraftPlan(listOf(CommandDraft("s1", org.json.JSONObject("""{"type":"timer","label":"Fideos"}"""))), revision = 1)
    for (kind in listOf(ExternalChoices.DELEGATED_TASK, ExternalChoices.GENERAL_QUERY))
      assertTrue(kind, read("Quién dirigió Zama", kind, draft = draft) is InterpretationResult.Rejected)
  }

  @Test fun aConditionalPhoneOrderIsStillRefusedAndAProhibitionNeverReachesTheModel() {
    assertEquals(RejectionReason.BLOCKING_CONDITION, (read("Si llueve, pausá la música", ExternalChoices.AMBIGUOUS) as InterpretationResult.Rejected).reason)
    assertTrue(read("No abras WhatsApp", ExternalChoices.DELEGATED_TASK) is InterpretationResult.Rejected)
  }
}
