package com.example.ui

import android.app.Application
import android.content.Context
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.phone.AgentDelivery
import com.example.phone.AgentIdentity
import com.example.phone.AgentTransport
import com.example.phone.Destination
import com.example.phone.DotOutboxItem
import com.example.phone.DotOutboxSender
import com.example.phone.DotSlackConfig
import com.example.phone.FakeSlack
import com.example.phone.UnlockThenResume
import com.example.session.SessionState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.102.0: on a locked phone nothing the panel sends leaves; unlocked, exactly that request does, once. JVM, virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutboundGateTest {
  @get:Rule val directory = TemporaryFolder()

  /** What reached the agent, in order. */
  private class Transport : AgentTransport {
    val sent = mutableListOf<String>()
    override fun configured(context: Context) = true
    override suspend fun send(context: Context, text: String) = AgentDelivery.Sent("Dot").also { sent += text }
    override suspend fun sendInThread(context: Context, text: String, threadTs: String) = AgentDelivery.Sent("Dot").also { sent += "$threadTs: $text" }
    override suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?) =
      AgentDelivery.Sent("Dot").also { sent += "archivo: ${file.readText()}" }
    override fun openChat(context: Context, prepared: String?) = true.also { sent += "chat: $prepared" }
  }

  private val transport = Transport()
  private lateinit var saved: AgentTransport
  @Before fun install() { saved = AgentTransport.current; AgentTransport.current = transport; AgentIdentity.set("Dot") }
  @After fun restore() { AgentTransport.current = saved; AgentIdentity.set(null) }

  private inner class Rig(private val test: TestScope) {
    var locked = true
    var kept = 0
    var finished = 0
    val state = MutableStateFlow(FloatingAssistantState())
    val session = FloatingSessionController(object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot()
      override fun start() = Result.success(Unit)
      override fun finish(): RecordedAudio = error("nothing records")
      override fun cancel() = Unit
    }, StandardTestDispatcher(test.testScheduler))
    val scope: CoroutineScope = test.backgroundScope
    val unlock = UnlockController(scope, { test.currentTime }, session, state)
    val gate = OutboundGate(scope, session, state, unlock, { locked }, { AgentIdentity.current }, { kept++ })
    val chat = InstinctChatPanel(application, scope, session, object : InstinctChatPanel.Host {
      override var state: FloatingAssistantState
        get() = this@Rig.state.value
        set(value) { this@Rig.state.value = value }
      override fun clearScreenshot() = Unit
      override fun finishDispatch(onDispatched: () -> Unit) { finished++ }
      override fun refreshNow() = Unit
    }, gate, notice = {})

    /** A request of the router, already resolved: what it sends is decided here and never again. */
    fun request(cancelled: (String) -> Unit = {}, destination: Destination = Destination.DOT, leave: suspend () -> Unit) {
      session.lifecycle.begin(SessionState.INTERPRETING)
      state.value = state.value.copy(mode = FloatingMode.SENDING)
      session.job = scope.launch { gate.send(destination, cancelled, leave) }
      test.runCurrent()
    }
    fun text(text: String) {
      state.value = state.value.copy(text = text)
      request { submit(InstinctChatPanel.Request.Text(text)) }
    }
    suspend fun submit(request: InstinctChatPanel.Request) { chat.submit(request, { true }, {}) { finished++ } }
    fun answer(unlocked: Boolean, operation: Long = state.value.unlockRequest!!) {
      assertTrue(unlock.claimUnlockRequest(operation))
      if (unlocked) locked = false
      unlock.onUnlockResult(operation, unlocked)
      test.runCurrent()
    }
  }

  @Test fun unlockedItLeavesAtOnce() = runTest {
    val rig = Rig(this).apply { locked = false }
    rig.text("revisá el contrato")
    assertEquals(listOf("revisá el contrato"), transport.sent)
    assertNull(rig.state.value.unlockRequest)
    assertEquals(0, rig.kept)
  }

  @Test fun lockedTheTextWaitsAndLeavesOnceUnlocked() = runTest {
    val rig = Rig(this)
    rig.text("revisá el contrato")
    assertEquals(emptyList<String>(), transport.sent)
    assertEquals("Desbloqueá el teléfono para mandárselo a Dot.", rig.state.value.status)
    assertEquals(FloatingMode.TYPING, rig.state.value.mode)
    val operation = rig.state.value.unlockRequest!!
    rig.answer(unlocked = true)
    assertEquals(listOf("revisá el contrato"), transport.sent)
    rig.unlock.onUnlockResult(operation, true)
    advanceTimeBy(UnlockThenResume.TTL_MILLIS * 2)
    assertEquals(1, transport.sent.size)
    assertEquals(1, rig.finished)
    assertNull(rig.state.value.error)
  }

  @Test fun aRecordingWaitsWithItsFileAndLeavesAsItWas() = runTest {
    val rig = Rig(this)
    val audio = RecordedAudio(directory.newFile("pedido.m4a").apply { writeText("voz") }, "audio/mp4")
    rig.session.pendingAudio = audio
    rig.request { rig.submit(InstinctChatPanel.Request.Audio(audio)) }
    assertEquals(emptyList<String>(), transport.sent)
    assertEquals(FloatingMode.AUDIO_READY, rig.state.value.mode)
    assertEquals("its turn does not delete the recording", 1, rig.kept)
    assertTrue(audio.file.exists())
    rig.answer(unlocked = true)
    assertEquals(listOf("archivo: voz"), transport.sent)
    assertNull(rig.session.pendingAudio)
  }

  @Test fun aFollowUpInAThreadWaitsWithItsThread() = runTest {
    val rig = Rig(this)
    rig.request { rig.chat.deliverInThread("revisá también las fechas", "17.5") }
    assertEquals(emptyList<String>(), transport.sent)
    rig.answer(unlocked = true)
    assertEquals(listOf("17.5: revisá también las fechas"), transport.sent)
  }

  @Test fun cancelledNothingLeavesAndTheTextStays() = runTest {
    val rig = Rig(this)
    var said: String? = null
    rig.state.value = rig.state.value.copy(text = "qué es RAG")
    rig.request({ said = it }, Destination.CHATGPT) { transport.sent += "ChatGPT" }
    rig.answer(unlocked = false)
    val message = "Desbloqueá el teléfono para mandárselo a ChatGPT."
    assertEquals(message, said)
    assertEquals(message, rig.state.value.error)
    assertEquals("qué es RAG", rig.state.value.text)
    assertNull(rig.state.value.unlockRequest)
    assertEquals(emptyList<String>(), transport.sent)
  }

  @Test fun lapsedNothingLeavesEvenIfThePhoneIsUnlockedLater() = runTest {
    val rig = Rig(this)
    val audio = RecordedAudio(directory.newFile("vence.m4a").apply { writeText("voz") }, "audio/mp4")
    rig.session.pendingAudio = audio
    rig.request { rig.submit(InstinctChatPanel.Request.Audio(audio)) }
    val operation = rig.state.value.unlockRequest!!
    advanceTimeBy(UnlockThenResume.TTL_MILLIS + 2)
    assertNull(rig.state.value.unlockRequest)
    assertEquals("Desbloqueá el teléfono para mandárselo a Dot.", rig.state.value.error)
    rig.locked = false
    rig.unlock.onUnlockResult(operation, true)
    runCurrent()
    assertEquals(emptyList<String>(), transport.sent)
    assertTrue(audio.file.exists() && rig.session.pendingAudio === audio)
  }

  @Test fun anotherRequestInTheMiddleReplacesTheOneThatWaited() = runTest {
    val rig = Rig(this)
    var said: String? = null
    rig.request({ said = it }) { transport.sent += "el primero" }
    val first = rig.state.value.unlockRequest!!
    // Without passing by the gate: the new request's generation is enough, and its own words stay on the panel.
    rig.session.lifecycle.begin(SessionState.CAPTURING)
    rig.state.value = rig.state.value.copy(text = "otra cosa", status = "Escuchando", error = null)
    advanceTimeBy(UnlockThenResume.TTL_MILLIS + 2)
    assertNull(said)
    assertEquals("Escuchando", rig.state.value.status)
    assertNull(rig.state.value.error)
    rig.text("el segundo")
    rig.unlock.onUnlockResult(first, true)
    runCurrent()
    assertEquals(emptyList<String>(), transport.sent)
    rig.answer(unlocked = true)
    assertEquals(listOf("el segundo"), transport.sent)
  }

  @Test fun aDoubleTapLeavesOnce() = runTest {
    val rig = Rig(this)
    rig.state.value = rig.state.value.copy(mode = FloatingMode.TYPING, text = "revisá el contrato")
    rig.chat.open {}
    val first = rig.state.value.unlockRequest!!
    rig.chat.open {}
    val second = rig.state.value.unlockRequest!!
    assertTrue(first != second)
    rig.locked = false
    rig.unlock.onUnlockResult(first, true)
    runCurrent()
    assertEquals(emptyList<String>(), transport.sent)
    rig.unlock.onUnlockResult(second, true)
    rig.unlock.onUnlockResult(second, true)
    runCurrent()
    assertEquals(listOf("revisá el contrato"), transport.sent)
    assertEquals(1, rig.finished)
  }

  @Test fun theAgentButtonsSendWhatWasOnScreenWhenTheyWereTapped() = runTest {
    val rig = Rig(this)
    rig.state.value = rig.state.value.copy(mode = FloatingMode.TYPING, text = "lo que toqué")
    rig.chat.open {}
    rig.state.value = rig.state.value.copy(text = "")
    rig.answer(unlocked = true)
    assertEquals(listOf("lo que toqué"), transport.sent)
    rig.locked = true
    rig.state.value = FloatingAssistantState()
    rig.chat.open {}
    rig.chat.openManually {}
    assertEquals("neither the chat nor the clipboard", 1, transport.sent.size)
    rig.answer(unlocked = true)
    assertEquals(listOf("lo que toqué", "chat: null"), transport.sent)
  }

  @Test fun theTextOfAnEarlierRequestIsNotShownUntilUnlocked() = runTest {
    val rig = Rig(this)
    var shown = 0
    assertTrue(rig.gate.heldPrivate { shown++ })
    assertEquals(OutboundGate.PRIVATE, rig.state.value.status)
    assertEquals(0, shown)
    rig.answer(unlocked = true)
    assertEquals(1, shown)
  }

  @Test fun theOutboxRetriesAnAcceptedSendWithThePhoneLocked() = runTest {
    val rig = Rig(this)
    rig.text("el que espera")
    val slack = FakeSlack()
    val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0DM", "Dot", 0L, agentChannelId = "C0CANAL")
    val accepted = DotOutboxItem("id-1", DotOutboxItem.Kind.REQUEST, "el aceptado", createdAt = 1L, teamId = "T0TEAM", channelId = "C0CANAL",
      agentId = "U0DOT", attempts = 1)
    var stored = accepted
    val store = object : DotOutboxSender.Store {
      override fun update(id: String, change: (DotOutboxItem) -> DotOutboxItem) = change(stored).also { stored = it }
    }
    assertEquals(DotOutboxItem.State.SENT, DotOutboxSender.attempt(slack, config, store, accepted, { 2L }).state)
    assertEquals(listOf("el aceptado"), slack.channel.map { it.text })
    assertEquals("the panel's own still waits", emptyList<String>(), transport.sent)
  }

  private companion object {
    /** The panel only passes it along to the fake transport: the framework's constructor is not available on the JVM. */
    val application: Application by lazy {
      val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
      val unsafe = field.get(null)
      unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Application::class.java) as Application
    }
  }
}
