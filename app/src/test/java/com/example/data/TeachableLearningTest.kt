package com.example.data

import com.example.data.RoutingLearningCoordinator.Draft
import com.example.data.RoutingLearningCoordinator.Outcome
import com.example.phone.DecisionClassifier
import com.example.phone.DestinationPreferences
import com.example.phone.GeminiCoordinator
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.LearnedCorrection
import com.example.phone.LearningTarget
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneCommandParser
import com.example.phone.StructuredCommandExtractor
import com.example.phone.TeachableActions
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The catalogue's actions through learning (docs/APRENDIZAJE.md): taught, found again after a restart, exported and
 * imported, edited and deleted, saved as corrections of what went to ChatGPT or the agent, and applied without any
 * provider. Nothing here can execute an action: the store and the coordinator only save.
 */
class TeachableLearningTest {
  private val dataStore = PhraseTestDataStore()
  private val store = LearnedPhraseStore(dataStore, { true })
  private val mute = (TeachableActions.action("omniremote_mute")!!
    .build(mapOf("device" to "omniremote:7", "muted" to "true")) as TeachableActions.Built.Ok).command
  private val spotify = (TeachableActions.action("omniremote_media")!!
    .build(mapOf("device" to "omniremote:3", "operation" to "pause", "player" to "spotify_web")) as TeachableActions.Built.Ok).command

  private fun key(text: String) = LearnedPhraseStore.key(InterpretationRequest(text))!!

  @Before fun reset() { LocalCounters.drain() }
  @After fun clear() { LocalCounters.drain() }

  @Test fun everyCatalogueActionCanBeTaughtFoundAndRecoveredAfterARestart() = runTest {
    val taught = TeachableActions.actions.mapIndexed { index, action ->
      val phrase = key("atajo ${action.id.replace('_', ' ')}")
      assertTrue(action.id, store.teach(phrase, action.example.let { (action.build(it) as TeachableActions.Built.Ok).command }))
      phrase to (action.build(action.example) as TeachableActions.Built.Ok).command
    }
    // A new store over the same data: what survives closing the app.
    val restarted = LearnedPhraseStore(dataStore, { true })
    for ((phrase, command) in taught) assertEquals(phrase, command, restarted.lookup(InterpretationRequest(phrase), prune = false))
  }

  @Test fun anOmniremoteActionKeepsItsDeviceIdThroughExportAndImport() = runTest {
    assertTrue(store.teach(key("silenciá la tele"), mute))
    assertTrue(store.teach(key("pausá la compu"), spotify))
    val exported = store.export()
    assertTrue(exported, exported.contains("omniremote:7"))
    val other = LearnedPhraseStore(PhraseTestDataStore(), { false })
    assertEquals(2, other.import(exported))
    assertEquals(mute, other.lookup(InterpretationRequest("Silenciá la tele"), prune = false))
    assertEquals("omniremote:3", TeachableActions.deviceOf(other.entry(key("pausá la compu"))!!.command))
  }

  @Test fun phrasesSavedBeforeTheCatalogueStillLoad() = runTest {
    val old = JSONObject().put("format", "insto-learned-phrases").put("version", 1).put("phrases", org.json.JSONArray()
      .put(JSONObject().put("phrase", key("modo clase")).put("command", PhoneCommandCodec.encode(PhoneCommand.Scene("clase")))
        .put("date", 1L).put("uses", 3).put("source", "manual"))
      .put(JSONObject().put("phrase", key("chau timer")).put("command",
        PhoneCommandCodec.encode(PhoneCommand.Platform(com.example.phone.PlatformAction.TIMER_DISMISS)))
        .put("date", 1L).put("uses", 0).put("source", "manual"))).toString()
    assertEquals(2, store.import(old))
    assertEquals(PhoneCommand.Scene("clase"), store.lookup(InterpretationRequest("modo clase"), prune = false))
    assertNotNull(store.lookup(InterpretationRequest("chau timer"), prune = false))
  }

  @Test fun editingReplacesTheParametersAndDeletingForgets() = runTest {
    val phrase = key("silenciá la tele")
    store.teach(phrase, mute)
    val unmute = (TeachableActions.action("omniremote_mute")!!.build(mapOf("device" to "omniremote:9", "muted" to "false"))
      as TeachableActions.Built.Ok).command
    // The picker opens on the saved values: editing starts from what was saved, not a guess.
    assertEquals(mapOf("device" to "omniremote:7", "muted" to "true"), TeachableActions.match(mute)!!.second)
    assertTrue(store.teach(phrase, unmute, replacing = phrase))
    assertEquals(unmute, store.lookup(InterpretationRequest("Silenciá la tele"), prune = false))
    assertEquals(1, store.entries().size)
    store.delete(phrase)
    assertNull(store.lookup(InterpretationRequest("Silenciá la tele"), prune = false))
  }

  @Test fun aSavedPhraseIsNeverGeneralizedToOtherDevicesOrValues() = runTest {
    val phrase = key("silenciá la tele")
    store.teach(phrase, mute)
    assertEquals(false, store.canGeneralize(store.entry(phrase)!!))
    assertNull(store.lookup(InterpretationRequest("Silenciá la compu"), prune = false))
  }

  @Test fun aRequestThatWentToChatGptOrTheAgentIsCorrectedToAnOmniremoteActionAndRunsWithoutAI() = runTest {
    val destinations = DestinationPreferences(object : DestinationPreferences.Storage {
      var value: String? = null
      override fun read() = value
      override fun write(value: String) { this.value = value }
    })
    val learning = RoutingLearningCoordinator(store, destinations, resolvePending = {}, clock = { 1_000L }, agent = { "Dot" })
    val text = "Callá la tele del living"
    for (wrong in listOf(LearningTarget.CHATGPT, LearningTarget.DOT)) {
      assertTrue(learning.save(Draft(text, wrong)) is Outcome.Saved)
      assertTrue(learning.save(Draft(text, LearningTarget.INSTO, mute)) is Outcome.Saved)
      val correction = RoutingLearningCoordinator.correctionFor(InterpretationRequest(text), store, destinations)
      assertEquals(LearnedCorrection.Internal(mute), correction)
    }
    assertNull(destinations.correction(text))
    // The rule shows the device's action, not a raw capability id.
    val rule = learning.rules().single()
    assertEquals(mute, rule.command)

    var providerCalls = 0
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { providerCalls++; error("no AI") }),
      StructuredCommandExtractor { providerCalls++; error("no AI") }, online = { true },
      lookupCorrection = { RoutingLearningCoordinator.correctionFor(it, store, destinations) })
    val result = coordinator.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
    assertEquals(InterpretationResult.Direct(mute, learned = true), result)
    assertEquals(0, providerCalls)
  }

  @Test fun aTaughtOmniremotePhraseIsReachableOfflineAndAppliedWithoutAI() = runTest {
    val text = "Pausá la compu"
    assertEquals(key(text), (PhraseTeaching.checkPhrase(text, spotify) as PhraseTeaching.Phrase.Valid).key)
    store.teach(key(text), spotify)
    var providerCalls = 0
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { providerCalls++; error("no AI") }),
      StructuredCommandExtractor { providerCalls++; error("no AI") }, online = { true },
      lookupLearnedPhrase = { store.lookup(it) })
    assertEquals(InterpretationResult.Direct(spotify, learned = true),
      coordinator.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text)))
    assertEquals(0, providerCalls)
  }
}
