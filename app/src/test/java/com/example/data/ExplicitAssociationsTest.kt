package com.example.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.example.data.ExplicitAssociations.Form
import com.example.data.RoutingLearningCoordinator.Draft
import com.example.data.RoutingLearningCoordinator.Outcome
import com.example.data.RoutingLearningCoordinator.Preview
import com.example.phone.DecisionClassifier
import com.example.phone.DestinationPreferences
import com.example.phone.GeminiCoordinator
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.LearnedCorrection
import com.example.phone.LearningTarget
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.RejectionReason
import com.example.phone.StructuredCommandExtractor
import com.example.phone.TimerOp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * Exact associations (docs/APRENDIZAJE.md, «Asociaciones exactas»): the person decides what a phrase means. Any form of
 * words can be taught from every screen, with the same rule; it is saved, edited, replaced, exported, imported and
 * applied offline, before any other reading; and it never answers other words or drops a condition of a request it was
 * not taught for.
 */
class ExplicitAssociationsTest {
  private class MemoryDataStore : DataStore<Preferences> {
    override val data = MutableStateFlow<Preferences>(emptyPreferences())
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
      transform(data.value).also { data.value = it }
  }

  private class MemoryStorage : DestinationPreferences.Storage {
    var value: String? = null
    override fun read() = value
    override fun write(value: String) { this.value = value }
  }

  private val parser = PhoneCommandParser()
  private val dataStore = MemoryDataStore()
  private val phrases = LearnedPhraseStore(dataStore, { false })
  private val destinations = DestinationPreferences(MemoryStorage())
  private val learning = RoutingLearningCoordinator(phrases, destinations, clock = { 1_000L }, agent = { "Dot" })

  private val torch = PhoneCommand.Torch(true)
  private val timerStatus = PhoneCommand.TimerControl(TimerOp.STATUS)

  private val play = PhoneCommand.Media(com.example.phone.MediaOp.PLAY)
  private val pause = PhoneCommand.Media(com.example.phone.MediaOp.PAUSE)

  /** The examples of the request: each with an action the person could pick for it. */
  private val examples by lazy {
    val music = play
    listOf(
      "SMN" to timerStatus,
      "TV" to torch,
      "Luz" to torch,
      "¿Cuándo va a llover?" to timerStatus,
      "¿Cuándo termina el temporizador?" to timerStatus,
      "¿Cuándo juega Boca?" to timerStatus,
      "¿Me podés mostrar el clima?" to torch,
      "¿Y si escuchamos música?" to music,
      "Quiero escuchar música sin abrir YouTube" to music,
      "No quiero escuchar más música" to pause,
      "¿Qué pasa si llueve mañana?" to timerStatus,
    )
  }

  private fun offline(lookup: suspend (InterpretationRequest) -> LearnedCorrection?, calls: IntArray) = GeminiCoordinator(
    HybridPhoneRouter({ true }, DecisionClassifier { calls[0]++; error("sin red") }),
    StructuredCommandExtractor { calls[0]++; error("sin red") }, online = { false }, lookupCorrection = lookup)

  private suspend fun interpret(text: String, calls: IntArray = IntArray(1)) =
    offline({ RoutingLearningCoordinator.correctionFor(it, phrases, destinations) }, calls)
      .interpret(InterpretationRequest(text), parser.parse(text))

  @Test fun everyExampleIsAValidPhraseOnEveryScreen() = runTest {
    for ((text, command) in examples) {
      // «Frases aprendidas», the pill and Insto Main's voice teaching.
      val checked = PhraseTeaching.checkPhrase(text, command, parser = parser)
      assertTrue("$text: $checked", checked is PhraseTeaching.Phrase.Valid)
      // «Enseñar a Insto», «Corregir interpretación» and «Lo aprendido».
      val preview = learning.preview(Draft(text, LearningTarget.INSTO, command))
      assertTrue("$text: $preview", preview is Preview.Ready)
      // The same key on every screen, so a phrase valid in one is never refused by another.
      assertEquals(text, (checked as PhraseTeaching.Phrase.Valid).key, ExplicitAssociations.key(text))
    }
  }

  @Test fun everyExampleIsSavedPersistedAndAppliedOfflineBeforeAnyOtherReading() = runTest {
    for ((text, command) in examples) {
      assertTrue(text, learning.save(Draft(text, LearningTarget.INSTO, command)) is Outcome.Saved)
    }
    val reopened = LearnedPhraseStore(dataStore, { false })
    val calls = IntArray(1)
    for ((text, command) in examples) {
      assertEquals(text, command, reopened.lookupCorrection(InterpretationRequest(text)))
      // Spoken without the punctuation it was written with, it is the same phrase.
      assertEquals(text, command, reopened.lookupCorrection(InterpretationRequest(PhoneCommandParser.normalize(text))))
      assertEquals(text, InterpretationResult.Direct(command, learned = true), interpret(text, calls))
    }
    assertEquals("no model is consulted", 0, calls[0])
  }

  @Test fun theSameRuleHoldsForPhrasesSavedFromTheListOrByVoice() = runTest {
    for ((text, command) in examples) {
      val key = (PhraseTeaching.checkPhrase(text, command, parser = parser) as PhraseTeaching.Phrase.Valid).key
      assertTrue(text, phrases.teach(key, command, display = text))
    }
    val calls = IntArray(1)
    for ((text, command) in examples)
      assertEquals(text, InterpretationResult.Direct(command, learned = true), interpret(text, calls))
    assertEquals(0, calls[0])
  }

  @Test fun anAssociationIsEditedAndReplacedAfterShowingTheNewAction() = runTest {
    assertTrue(learning.save(Draft("SMN", LearningTarget.INSTO, timerStatus)) is Outcome.Saved)
    val preview = learning.preview(Draft("SMN", LearningTarget.INSTO, torch)) as Preview.Ready
    assertTrue(preview.rule, preview.rule.contains("Linterna") || preview.rule.contains("linterna"))
    assertTrue(preview.replaces.toString(), preview.replaces.isNotEmpty())
    assertTrue(learning.save(Draft("SMN", LearningTarget.INSTO, torch)) is Outcome.Saved)
    assertEquals(torch, phrases.lookupCorrection(InterpretationRequest("smn")))
    // Edited from «Frases aprendidas»: new words, the old ones go.
    assertTrue(phrases.teach("servicio meteorologico", timerStatus, replacing = "smn", display = "Servicio meteorológico"))
    assertNull(phrases.lookupCorrection(InterpretationRequest("SMN")))
    assertEquals(timerStatus, phrases.lookupCorrection(InterpretationRequest("Servicio meteorológico")))
    assertEquals(1, phrases.entries().size)
  }

  @Test fun associationsAreExportedAndImported() = runTest {
    for ((text, command) in examples) learning.save(Draft(text, LearningTarget.INSTO, command))
    val file = phrases.export()
    val other = LearnedPhraseStore(MemoryDataStore(), { false })
    assertEquals(examples.size, other.import(file))
    for ((text, command) in examples) assertEquals(text, command, other.lookupCorrection(InterpretationRequest(text)))
    // A configuration backup carries them too.
    val restored = LearnedPhraseStore(MemoryDataStore(), { false })
    restored.replaceBackupData(phrases.backupData())
    for ((text, command) in examples) assertEquals(text, command, restored.lookupCorrection(InterpretationRequest(text)))
  }

  @Test fun formsAreToldApartButNeverRefused() {
    // Temporal questions: «cuándo» asks, it does not condition.
    for (text in listOf("¿Cuándo va a llover?", "¿Cuándo termina el temporizador?", "¿Cuándo juega Boca?", "Cuándo juega Boca",
      "¿Y si escuchamos música?", "¿Qué pasa si llueve mañana?", "¿Me podés mostrar el clima?"))
      assertEquals(text, Form.QUESTION, ExplicitAssociations.reading(text))
    // Real conditions: an order that depends on an event.
    for (text in listOf("Si llueve mañana, prendé la linterna", "Cuando termine el partido, apagá la música"))
      assertEquals(text, Form.CONDITION, ExplicitAssociations.reading(text))
    assertEquals(Form.PROHIBITION, ExplicitAssociations.reading("No abras WhatsApp"))
    assertEquals(Form.NEGATION, ExplicitAssociations.reading("No quiero escuchar más música"))
    for (text in listOf("SMN", "TV", "Luz", "Quiero escuchar música"))
      assertEquals(text, Form.ALIAS, ExplicitAssociations.reading(text))
    assertEquals(Form.STEPS, ExplicitAssociations.reading("Prendé la linterna y poné música"))
    for (text in listOf("Si llueve mañana, prendé la linterna", "No abras WhatsApp", "Prendé la linterna y poné música"))
      assertTrue(text, ExplicitAssociations.check(text, parser, "Dot") is ExplicitAssociations.Check.Usable)
  }

  @Test fun anAssociationNeverAnswersOtherWordsNorDropsAConditionItWasNotTaughtFor() = runTest {
    learning.save(Draft("¿Qué pasa si llueve mañana?", LearningTarget.INSTO, timerStatus))
    learning.save(Draft("¿Cuándo va a llover?", LearningTarget.INSTO, torch))
    learning.save(Draft("No quiero escuchar más música", LearningTarget.INSTO, pause))
    for (text in listOf("si llueve mañana", "va a llover", "quiero escuchar más música", "Si llueve mañana, prendé la linterna"))
      assertNull(text, phrases.lookupCorrection(InterpretationRequest(text)))
    // The condition of a request nobody taught still blocks it: nothing is run without it.
    val conditional = interpret("Si llueve mañana, prendé la linterna")
    assertTrue(conditional.toString(), conditional is InterpretationResult.Rejected &&
      conditional.reason == RejectionReason.BLOCKING_CONDITION)
    // An order that forbids is still a prohibition.
    val forbidden = interpret("No prendas la linterna")
    assertTrue(forbidden.toString(), forbidden is InterpretationResult.Rejected && forbidden.reason == RejectionReason.PROHIBITED)
  }

  @Test fun aConditionInTheTaughtWordsIsShownNotSilentlyDropped() = runTest {
    val preview = learning.preview(Draft("Si llueve mañana, prendé la linterna", LearningTarget.INSTO, torch)) as Preview.Ready
    assertTrue(preview.notes.toString(), preview.notes.any { it.contains("no espera ese momento ni comprueba la condición") })
    val excluded = learning.preview(Draft("Quiero escuchar música sin abrir YouTube", LearningTarget.INSTO, play))
      as Preview.Ready
    assertTrue(excluded.notes.toString(), excluded.notes.isNotEmpty())
  }

  @Test fun pendingConfirmationsAndSharedTextAreNeverAnsweredByAnAssociation() = runTest {
    learning.save(Draft("Luz", LearningTarget.INSTO, torch))
    val shared = InterpretationRequest("Luz", sourceContext = com.example.context.SharedTextContext("un texto",
      com.example.context.SharedTextContext.Source.SHARED))
    val coordinator = offline({ RoutingLearningCoordinator.correctionFor(it, phrases, destinations) }, IntArray(1))
    assertNull(coordinator.correctionFor(shared).correction)
    assertNotEquals(InterpretationResult.Direct(torch, learned = true), coordinator.interpret(shared, parser.parse("Luz")))
    // The words Insto uses to confirm or cancel what waits can never be taught.
    for (control in listOf("sí", "no", "dale", "cancelar", "confirmar"))
      assertTrue(control, ExplicitAssociations.check(control, parser, "Dot") is ExplicitAssociations.Check.Unusable)
  }

  @Test fun turningLearningOffStopsEveryAssociation() = runTest {
    learning.save(Draft("Luz", LearningTarget.INSTO, torch))
    phrases.setEnabled(false)
    assertNull(phrases.lookupCorrection(InterpretationRequest("Luz")))
  }
}
