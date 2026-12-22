package com.example.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.example.data.RoutingLearningCoordinator.Draft
import com.example.data.RoutingLearningCoordinator.Outcome
import com.example.data.RoutingLearningCoordinator.Preview
import com.example.data.RoutingLearningCoordinator.Scope
import com.example.phone.Destination
import com.example.phone.DestinationPreferences
import com.example.phone.InterpretationRequest
import com.example.phone.LearnedCorrection
import com.example.phone.LearningTarget
import com.example.phone.MissedRequests
import com.example.phone.PhoneCommand
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * Bidirectional learning (1.85.0, docs/APRENDIZAJE.md): every correction between Insto, ChatGPT and the agent, what
 * contradicts what, the all-or-nothing save over the two existing stores, revoking, persistence and what is refused.
 * Saving never runs or sends anything: the coordinator has no way to.
 */
class RoutingLearningCoordinatorTest {
  private class Memory : DestinationPreferences.Storage {
    var value: String? = null
    /** Writes that fail from now on (the next [failNext] writes). */
    var failNext = 0
    override fun read() = value
    override fun write(value: String) {
      if (failNext > 0) { failNext--; error("disk full") }
      this.value = value
    }
  }

  private class FailingDataStore : DataStore<Preferences> {
    override val data = MutableStateFlow<Preferences>(emptyPreferences())
    var failNext = 0
    /** Runs once, after the next write and before its caller knows. */
    var written: (() -> Unit)? = null
    // Like the real one, a cancelled coroutine neither writes nor gets the answer of a write.
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
      currentCoroutineContext().ensureActive()
      if (failNext > 0) { failNext--; error("disk full") }
      return transform(data.value).also {
        data.value = it
        written?.let { now -> written = null; now() }
        currentCoroutineContext().ensureActive()
      }
    }
  }

  private val torchOn = PhoneCommand.Torch(true)
  private val torchOff = PhoneCommand.Torch(false)
  private val storage = Memory()
  private val dataStore = FailingDataStore()
  private val phrases = LearnedPhraseStore(dataStore, { false })
  private val destinations = DestinationPreferences(storage)
  private val resolved = mutableListOf<String>()
  private val learning = RoutingLearningCoordinator(phrases, destinations, resolvePending = { resolved += it },
    clock = { 1_000L }, agent = { "Dot" })

  private suspend fun correction(text: String) =
    RoutingLearningCoordinator.correctionFor(InterpretationRequest(text), phrases, destinations)

  private suspend fun saved(draft: Draft): Outcome.Saved {
    val outcome = learning.save(draft)
    assertTrue(outcome.toString(), outcome is Outcome.Saved)
    return outcome as Outcome.Saved
  }

  @Test fun notUnderstoodBecomesAnInternalActionAndLeavesAprendizaje() = runTest {
    val outcome = saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn))
    assertEquals(LearnedCorrection.Internal(torchOn), correction("iluminá el pasillo"))
    assertTrue(outcome.message, outcome.message.contains("No se ejecutó ni se envió nada"))
    assertEquals(listOf(MissedRequests.canonical("Iluminá el pasillo")), resolved)
    assertTrue(phrases.entry("ilumina el pasillo")!!.correction)
  }

  @Test fun everyDirectionBetweenInstoChatGptAndTheAgent() = runTest {
    val text = "Ayudame con lo del viaje"
    // not understood → ChatGPT → agent → Insto → ChatGPT: always the last correction, never two at once.
    saved(Draft(text, LearningTarget.CHATGPT))
    assertEquals(LearnedCorrection.External(Destination.CHATGPT), correction(text))
    saved(Draft(text, LearningTarget.DOT))
    assertEquals(LearnedCorrection.External(Destination.DOT), correction(text))
    saved(Draft(text, LearningTarget.INSTO, torchOn))
    assertEquals(LearnedCorrection.Internal(torchOn), correction(text))
    assertNull("the destination it contradicted is gone", destinations.exact(text))
    val back = saved(Draft(text, LearningTarget.CHATGPT))
    assertEquals(LearnedCorrection.External(Destination.CHATGPT), correction(text))
    assertTrue("the phrase it contradicted is gone", phrases.entries().isEmpty())
    assertTrue(back.resolved > 0)
  }

  @Test fun oneActionReplacesAnother() = runTest {
    saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn))
    val preview = learning.preview(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOff))
    assertTrue(preview.toString(), preview is Preview.Ready && preview.replaces.isNotEmpty())
    saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOff))
    assertEquals(LearnedCorrection.Internal(torchOff), correction("Iluminá el pasillo"))
    assertEquals(1, phrases.entries().size)
  }

  @Test fun anyFormOfWordsCanBeAssociatedAndThePreviewSaysHowInstoReadsIt() = runTest {
    saved(Draft("¿Cuándo termina el temporizador?", LearningTarget.INSTO, PhoneCommand.TimerControl(com.example.phone.TimerOp.STATUS)))
    assertNotNull(correction("cuando termina el temporizador"))
    for (text in listOf("No prendas la linterna del pasillo", "Si llego tarde, prendé la linterna", "Suponete que prendo la linterna",
      "Prendé la linterna y poné música", "Preguntale a ChatGPT por el viaje", "Prendé la linterna", "SMN", "Hola")) {
      val preview = learning.preview(Draft(text, LearningTarget.INSTO, torchOn))
      assertTrue("$text: $preview", preview is Preview.Ready)
      saved(Draft(text, LearningTarget.INSTO, torchOn))
      assertEquals(text, LearnedCorrection.Internal(torchOn), correction(text))
    }
    val condition = learning.preview(Draft("Si llego tarde, prendé la linterna", LearningTarget.INSTO, torchOn)) as Preview.Ready
    assertTrue(condition.notes.toString(), condition.notes.any { it.contains("no espera ese momento ni comprueba la condición") })
    val steps = learning.preview(Draft("Prendé la linterna y poné música", LearningTarget.INSTO, torchOn)) as Preview.Ready
    assertTrue(steps.notes.toString(), steps.notes.any { it.contains("una asociación hace una sola acción") })
  }

  @Test fun whatIsNeverLearned() = runTest {
    val refused = listOf(
      Draft("Iluminá el pasillo", LearningTarget.INSTO, null),
      Draft("Llamá a Ana ahora", LearningTarget.INSTO, PhoneCommand.Dial("123")),
      Draft("cancelá", LearningTarget.CHATGPT),
      Draft("Eso era para ChatGPT", LearningTarget.CHATGPT),
      Draft("¿?", LearningTarget.CHATGPT),
    )
    for (draft in refused) assertTrue(draft.toString(), learning.save(draft) is Outcome.Failed)
    assertTrue(phrases.entries().isEmpty())
    assertTrue(destinations.entries().isEmpty())
    assertTrue("nothing leaves Aprendizaje", resolved.isEmpty())
  }

  @Test fun theRefusalNamesTheConcreteReasonNeverTheShapeOfTheWords() = runTest {
    val control = learning.preview(Draft("cancelá", LearningTarget.INSTO, torchOn)) as Preview.Invalid
    assertTrue(control.message, control.message.contains("confirmar, cancelar o seguir"))
    val action = learning.preview(Draft("Llamá a Ana ahora", LearningTarget.INSTO, PhoneCommand.Dial("123"))) as Preview.Invalid
    assertTrue(action.message, action.message.contains("llamadas"))
    for (message in listOf(control.message, action.message))
      assertFalse(message, message.contains("un solo paso") || message.contains("sin condiciones"))
  }

  @Test fun oneWordAndQuestionsAlsoGoToChatGptOrTheAgent() = runTest {
    saved(Draft("SMN", LearningTarget.CHATGPT))
    assertEquals(LearnedCorrection.External(Destination.CHATGPT), correction("smn"))
    saved(Draft("¿Cuándo juega Boca?", LearningTarget.DOT))
    assertEquals(LearnedCorrection.External(Destination.DOT), correction("Cuándo juega Boca"))
  }

  @Test fun aFailedWriteLeavesEverythingAsItWas() = runTest {
    saved(Draft("Ayudame con lo del viaje", LearningTarget.DOT))
    val before = storage.value
    // Insto: the phrase is saved, then removing the contradicting destination fails: the phrase goes back too.
    storage.failNext = 1
    val failed = learning.save(Draft("Ayudame con lo del viaje", LearningTarget.INSTO, torchOn))
    assertTrue(failed.toString(), failed is Outcome.Failed)
    assertTrue((failed as Outcome.Failed).message.contains("No cambió nada"))
    assertEquals(before, storage.value)
    assertTrue(phrases.entries().isEmpty())
    assertEquals(LearnedCorrection.External(Destination.DOT), correction("Ayudame con lo del viaje"))
    assertEquals("only the first save resolved its request", 1, resolved.size)
  }

  @Test fun aFailedPhraseWriteRestoresTheDestinations() = runTest {
    saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn))
    val before = storage.value
    // External: the destination is saved, then removing the contradicting phrase fails: the destination goes back.
    dataStore.failNext = 1
    val failed = learning.save(Draft("Iluminá el pasillo", LearningTarget.CHATGPT))
    assertTrue(failed.toString(), failed is Outcome.Failed)
    assertEquals(before ?: """{"entries":[],"corrections":{}}""", storage.value)
    assertTrue(destinations.entries().isEmpty())
    assertEquals(LearnedCorrection.Internal(torchOn), correction("Iluminá el pasillo"))
  }

  @Test fun aSaveCancelledHalfwayGoesBackToWhatItWas() = runTest {
    lateinit var job: Job
    job = launch(start = CoroutineStart.LAZY) { learning.save(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn)) }
    dataStore.written = { job.cancel() }
    job.start()
    job.join()
    assertTrue(job.isCancelled)
    // What was written, not the copy in memory, which a cancelled write never updates.
    val written = LearnedPhraseStore(object : DataStore<Preferences> by dataStore {}, { false }).entries()
    assertTrue(written.toString(), written.isEmpty())
    assertTrue(resolved.isEmpty())
  }

  @Test fun rulesAreListedEditedAndRevoked() = runTest {
    saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn))
    saved(Draft("Ayudame con lo del viaje", LearningTarget.CHATGPT))
    saved(Draft("Revisá los pendientes de Insto", LearningTarget.CHATGPT, scope = Scope.STRUCTURE))
    val rules = learning.rules()
    assertEquals(setOf(RoutingLearningCoordinator.Kind.INTERNAL, RoutingLearningCoordinator.Kind.EXTERNAL,
      RoutingLearningCoordinator.Kind.STRUCTURE), rules.map { it.kind }.toSet())
    assertTrue(rules.filter { it.kind != RoutingLearningCoordinator.Kind.STRUCTURE }.all { it.correction })
    for (rule in rules) assertTrue(rule.toString(), learning.revoke(rule))
    assertTrue(learning.rules().isEmpty())
    assertNull(correction("Iluminá el pasillo"))
    assertNull(correction("Ayudame con lo del viaje"))
  }

  @Test fun aStructureIsShownBeforeItIsSavedAndIsNeverACorrection() = runTest {
    val preview = learning.preview(Draft("Revisá los pendientes de Insto", LearningTarget.CHATGPT, scope = Scope.STRUCTURE))
    assertTrue(preview.toString(), preview is Preview.Ready && preview.structure != null)
    saved(Draft("Revisá los pendientes de Insto", LearningTarget.CHATGPT, scope = Scope.STRUCTURE))
    // A structure answers at the learned-pattern step (after the local reading), never as an exact correction.
    assertNull(correction("Revisá los pendientes de Insto"))
    assertEquals(Destination.CHATGPT, destinations.lookup("Revisá los pendientes de Gemini"))
    assertTrue(learning.preview(Draft("Ayudame", LearningTarget.CHATGPT, scope = Scope.STRUCTURE)) is Preview.Invalid)
  }

  @Test fun correctionsSurviveANewInstanceAndAmbiguousOnesAreIgnored() = runTest {
    saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn))
    val reopened = LearnedPhraseStore(dataStore, { false })
    assertEquals(LearnedCorrection.Internal(torchOn), RoutingLearningCoordinator.correctionFor(
      InterpretationRequest("Iluminá el pasillo"), reopened, DestinationPreferences(storage)))
    // Both at once (an old backup restored over a new correction): neither wins, normal routing decides.
    destinations.remember("Iluminá el pasillo", Destination.DOT, 1, correction = true)
    assertNull(correction("Iluminá el pasillo"))
  }

  @Test fun aCorrectionSurvivesTheExportAndOldExportsStillImport() = runTest {
    saved(Draft("Iluminá el pasillo", LearningTarget.INSTO, torchOn))
    val exported = phrases.export()
    val other = LearnedPhraseStore(FailingDataStore(), { false })
    assertEquals(1, other.import(exported))
    assertTrue(other.entries().single().correction)
    val old = exported.replace(Regex(""",\s*"correction"\s*:\s*true"""), "")
      .replace(Regex(""""correction"\s*:\s*true\s*,"""), "")
    assertFalse(old.contains("correction"))
    val legacy = LearnedPhraseStore(FailingDataStore(), { false })
    assertEquals(1, legacy.import(old))
    assertFalse(legacy.entries().single().correction)
  }
}
