package com.example.ui

import android.app.Application
import com.example.phone.PhoneCommand
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import com.example.phone.RequestSafetyPolicy
import com.example.speech.DictationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Presents the local destinations of a dictation and binds a message confirmation to that text. */
internal class PanelDictationDelivery(
  private val app: Application,
  private val viewModelScope: CoroutineScope,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val dictationController: DictationController,
  private val parseLocal: (String) -> PhoneRoute,
  private val saveNote: (String) -> Unit,
  private val sendToAgent: suspend (String) -> Boolean,
  private val gate: () -> OutboundGate,
  private val runPhoneCommand: (PhoneCommand) -> Unit,
  /** Inicio's orb is recording a voice note (2026-12 audit): the microphone has one owner at a time. */
  private val homeRecording: () -> Boolean = { false },
) {
  private val sessions get() = session.lifecycle
  private val floatingGeneration get() = session.generation

  enum class Reply { PASS, HANDLED, RECORDING }

  init {
    viewModelScope.launch(Dispatchers.IO) { runCatching { com.example.phone.WhatsAppReplySettings.isEnabled(app) } }
  }

  fun toggle(discardCapture: () -> Unit, stopSpeaking: () -> Unit): Boolean {
    when (dictationController.state.value.phase) {
      DictationController.Phase.LISTENING -> { dictationController.stop(); return true }
      DictationController.Phase.FINISHING -> return true
      else -> Unit
    }
    val now = floatingState.value
    if (now.mode == FloatingMode.SENDING || now.attachment != null || homeRecording()) return false
    if (now.mode == FloatingMode.LISTENING || now.mode == FloatingMode.RECORDING) discardCapture()
    stopSpeaking()
    return dictationController.start()
  }

  /** 1.86.0: the pill's pencil → Insto Main's transcriber; the one order waiting for Main ([DictationHandoff]). */
  val handoff = DictationHandoff()

  /**
   * Insto Main resumed with an order from the pill: consumed once. [DictationHandoff.Step.START] starts here, with the
   * same [toggle] as Main's own pencil; [DictationHandoff.Step.ASK_PERMISSION] is the surface's, once.
   */
  fun consumeHandoff(microphoneAllowed: Boolean, discardCapture: () -> Unit, stopSpeaking: () -> Unit): DictationHandoff.Step? {
    val step = handoff.consume(dictationController.state.value.phase, microphoneAllowed) ?: return null
    if (step == DictationHandoff.Step.START && !toggle(discardCapture, stopSpeaking)) blocked()
    return step
  }

  /** The microphone's answer after [DictationHandoff.Step.ASK_PERMISSION] (or Main's own pencil without it). */
  fun afterPermission(granted: Boolean, discardCapture: () -> Unit, stopSpeaking: () -> Unit) {
    if (DictationHandoff.startAfterPermission(granted, dictationController.state.value.phase)) {
      if (!toggle(discardCapture, stopSpeaking)) blocked()
    } else if (!granted) {
      floatingState.value = floatingState.value.copy(status = null, error = NO_MICROPHONE)
    }
  }

  /**
   * The pill could not open Insto Main (it failed, or the unlock was cancelled): nothing waits, and a dictation the
   * pill was handing over stops listening: never a microphone open where nothing shows it. Its text stays for Main.
   */
  fun handoffFailed() {
    handoff.drop()
    val listening = dictationController.active
    if (listening) dictationController.stop()
    floatingState.value = floatingState.value.copy(status = null,
      error = if (listening) HANDOFF_FAILED_KEPT else HANDOFF_FAILED)
  }

  /** A start that could not happen: the controller says why (the microphone), or something else holds the panel. */
  private fun blocked() {
    if (dictationController.state.value.error != null) return
    floatingState.value = floatingState.value.copy(status = null, error = DICTATION_BLOCKED)
  }

  fun choose(destination: DictationController.Destination) {
    dictationController.choose(destination)?.let { deliverDictation(it) }
  }

  /** «Mandar a…» waiting for a name: the dictation chosen for it ([choose]). */
  private var dictationRecipient: DictationController.Delivery? = null
  /** The dictation a WhatsApp send or reply came from: confirmed only while the card still shows that same text. */
  private var dictationDelivery: DictationController.Delivery? = null

  private fun deliverDictation(delivery: DictationController.Delivery, name: String? = null) {
    if ((delivery.destination == DictationController.Destination.SEND || delivery.destination == DictationController.Destination.REPLY) &&
      tooLong(delivery.text)) return
    when (delivery.destination) {
      DictationController.Destination.COPY -> {
        app.getSystemService(android.content.ClipboardManager::class.java)
          ?.setPrimaryClip(android.content.ClipData.newPlainText(app.getString(com.example.R.string.dictation_title), delivery.text))
        android.widget.Toast.makeText(app, com.example.R.string.dictation_copied, android.widget.Toast.LENGTH_SHORT).show()
      }
      DictationController.Destination.NOTE -> saveNote(delivery.text)
      DictationController.Destination.AGENT -> viewModelScope.launch {
        // Like an explicit request to the agent: the same transport and outbox. Its answers stay in Slack.
        val locked = gate().held(com.example.phone.Destination.DOT) {
          // Edited while the phone was locked: what was chosen is no longer what the card shows.
          if (dictationController.isCurrent(delivery)) deliverToAgent(delivery)
          else floatingState.value = floatingState.value.copy(status = null, error = DICTATION_CHANGED)
        }
        if (!locked) deliverToAgent(delivery)
      }
      DictationController.Destination.SEND -> if (name == null) {
        dictationRecipient = delivery
        sessions.transition(floatingGeneration, com.example.session.SessionState.AWAITING_CLARIFICATION)
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, error = null,
          status = "¿A quién se lo mando? Decí o escribí el nombre.")
      } else {
        val recipient = com.example.phone.ExtendedLocalIntents.whatsappRecipient(name)
        if (recipient == null) {
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null,
            error = "Decime solo el nombre o el número de a quién se lo mando. No se envió nada.")
          return
        }
        runDictationCommand(delivery, PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, recipient, content = delivery.text))
      }
      DictationController.Destination.REPLY -> {
        val command = replyCommand(delivery.replyTo ?: return, delivery.text) ?: return
        runDictationCommand(delivery, command)
      }
    }
  }

  private suspend fun deliverToAgent(delivery: DictationController.Delivery) {
    val generation = floatingGeneration
    com.example.phone.ActionRepeatMemory.markOther()
    if (sendToAgent(delivery.text)) sessions.transition(generation, com.example.session.SessionState.COMPLETED)
  }

  private fun runDictationCommand(delivery: DictationController.Delivery, command: PhoneCommand.Platform) {
    dictationDelivery = delivery
    runPhoneCommand(command)
  }

  fun rejectsConfirmation(accept: Boolean, command: PhoneCommand?): Boolean {
    val delivery = dictationDelivery ?: return false
    val pending = command as? PhoneCommand.Platform
    if (pending == null || pending.content != delivery.text || !accept) {
      dictationDelivery = null
      return false
    }
    if (dictationController.isCurrent(delivery)) return false
    dictationDelivery = null
    floatingState.value = floatingState.value.copy(needsConfirmation = false, confirmHold = false, mode = FloatingMode.IDLE,
      status = null, error = DICTATION_CHANGED)
    sessions.transition(floatingGeneration, com.example.session.SessionState.CANCELLED)
    return true
  }

  fun clear() {
    dictationRecipient = null
    dictationDelivery = null
  }

  /** Over WhatsApp's limit: said before anything is asked or prepared. The text stays where it was. */
  private fun tooLong(text: String): Boolean {
    if (text.length <= com.example.phone.PhoneCommandCodec.MAX_MESSAGE_CHARS) return false
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null, error = MESSAGE_TOO_LONG)
    return true
  }

  private fun replyCommand(contact: String, body: String): PhoneCommand.Platform? {
    if (tooLong(body.trim())) return null
    val command = PhoneCommand.Platform(PlatformAction.MESSAGE_REPLY, contact.trim(), content = body.trim())
    return runCatching { com.example.phone.PhoneCommandCodec.decode(com.example.phone.PhoneCommandCodec.encode(command)) as PhoneCommand.Platform }
      .getOrElse {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null,
          error = "No entendí a quién responderle. Decí el nombre, por ejemplo «respondele a Juan que sí».")
        null
      }
  }

  /**
   * A turn about the finished dictation (1.79.0), on the phone only: the name «Mandar a…» asked for, or «mandáselo a
   * X», «guardalo como nota», «mandáselo al Dot». False when the turn is unrelated.
   */
  fun handle(text: String, normalized: String): Boolean {
    dictationRecipient?.let { delivery ->
      dictationRecipient = null
      if (com.example.phone.ReplyLexicon.classify(normalized) == com.example.phone.ReplyLexicon.Reply.NO) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = "No mandé el dictado.", error = null)
        return true
      }
      if (text.isBlank() || text.length > 60 || RequestSafetyPolicy.refusal(text) != null) return false
      if (!dictationController.isCurrent(delivery)) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null, error = DICTATION_CHANGED)
        return true
      }
      deliverDictation(delivery, text.trim().trimEnd('.', '!'))
      return true
    }
    val state = dictationController.state.value
    if (!state.choosable) return false
    val agent = com.example.phone.AgentIdentity.current.takeIf { it != com.example.phone.AgentIdentity.LEGACY }
    val order = com.example.speech.DictationVoice.parse(text, agent, replying = state.replyTo != null) ?: return false
    val destination = when (order) {
      is com.example.speech.DictationVoice.Order.Send -> DictationController.Destination.SEND
      com.example.speech.DictationVoice.Order.Note -> DictationController.Destination.NOTE
      com.example.speech.DictationVoice.Order.Agent -> DictationController.Destination.AGENT
      com.example.speech.DictationVoice.Order.Reply -> DictationController.Destination.REPLY
    }
    val delivery = dictationController.choose(destination) ?: return false
    deliverDictation(delivery, (order as? com.example.speech.DictationVoice.Order.Send)?.name)
    return true
  }

  /**
   * «Respondele a X (que …)» (1.79.0), only with «Responder WhatsApp desde Insto» on. With a text, the reply goes to
   * its confirmation; without one, the panel dictates it («Respuesta a X»).
   */
  fun reply(text: String): Reply {
    val request = com.example.phone.WhatsAppReplyParser.route(text, com.example.phone.WhatsAppReplySettings.enabledNow) ?: return Reply.PASS
    // «Decile a mamá que estoy llegando a casa» stays «Avisar cuándo llegás».
    if ((parseLocal(text) as? PhoneRoute.Local)?.command is PhoneCommand.Arrival) return Reply.PASS
    val body = request.body
    if (body != null) {
      replyCommand(request.contact, body)?.let { runPhoneCommand(it) }
      return Reply.HANDLED
    }
    if (!dictationController.start(replyTo = request.contact)) {
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null,
        error = dictationController.state.value.error ?: "No pude abrir el micrófono para la respuesta.")
      return Reply.HANDLED
    }
    val asking = "Dictá la respuesta a ${request.contact}. Tocá el botón redondo para terminar."
    floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", error = null, status = asking)
    viewModelScope.launch {
      // The microphone opens off the main thread: if it could not, nothing is left asking for the answer.
      val next = dictationController.state.first { it.phase != DictationController.Phase.LISTENING }
      if (next.phase == DictationController.Phase.OFF && next.error != null && floatingState.value.status == asking)
        floatingState.value = floatingState.value.copy(status = null, error = next.error)
    }
    return Reply.RECORDING
  }

  internal companion object {
    /**
     * Inicio's orb may open the microphone (2026-12 audit): not while a dictation listens or finishes, nor while the
     * panel listens or records. Before, nothing checked, and two captures could hold the microphone at once.
     */
    fun homeMayRecord(dictationActive: Boolean, mode: FloatingMode): Boolean =
      !dictationActive && mode != FloatingMode.LISTENING && mode != FloatingMode.RECORDING

    /**
     * The other direction (2026-12 consolidation): the panel may open the microphone only while neither a dictation
     * nor Inicio's orb holds it. Before, a panel opened over a voice note in progress recorded next to it, and Android
     * silenced one of the two without telling either.
     */
    fun panelMayListen(dictationActive: Boolean, homeRecording: Boolean): Boolean = !dictationActive && !homeRecording
    const val MICROPHONE_BUSY = "El micrófono ya está en uso en Insto. Terminá eso y volvé a grabar."
    const val DICTATION_CHANGED = "El dictado cambió desde que elegiste el destino. Elegilo de nuevo; no se envió nada."
    const val MESSAGE_TOO_LONG = "Es demasiado largo para WhatsApp: entran hasta 20.000 caracteres. No se envió nada. " +
      "Usá «Copiar», mandáselo al Dot o, si lo acortás, guardalo como «Nota»."
    const val NO_MICROPHONE = "Sin permiso del micrófono no puedo desgrabar. Permitilo y tocá el lápiz de nuevo."
    const val DICTATION_BLOCKED = "Terminá o cancelá lo que está en curso y tocá el lápiz para desgrabar."
    const val HANDOFF_FAILED = "No pude abrir el desgrabador de Insto. No se grabó nada."
    const val HANDOFF_FAILED_KEPT = "No pude abrir el desgrabador de Insto. Dejé de escuchar; el texto queda para cuando abras Insto."
  }
}
