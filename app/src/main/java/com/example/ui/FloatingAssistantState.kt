package com.example.ui

import com.example.audio.VoiceLatency
import com.example.context.SharedTextContext
import com.example.phone.AppOption
import com.example.phone.ContactOption

enum class FloatingMode { IDLE, LISTENING, RECORDING, TYPING, SENDING, AUDIO_READY }

data class FloatingAttachment(val uri: android.net.Uri, val name: String, val mimeType: String)

/** The panel's row for requests kept without Internet ([com.example.phone.PendingRequestStore]); [id] is the oldest. */
data class PendingRequestRow(val id: String, val text: String)

data class FloatingAssistantState(
  val mode: FloatingMode = FloatingMode.IDLE,
  val text: String = "",
  val focusRequest: Long? = null,
  val sourceContext: SharedTextContext? = null,
  val voiceLatency: VoiceLatency? = null,
  val contactName: String = "${com.example.phone.AgentIdentity.current}",
  val attachment: FloatingAttachment? = null,
  val elapsedMs: Long = 0,
  val amplitude: Float = 0f,
  val error: String? = null,
  val status: String? = null,
  val transcript: String? = null,
  /**
   * Gemini Transcribe Live 1's text while the person speaks (final segments and the provisional rest). Display only:
   * never interpreted, sent or run; the single final transcription becomes [transcript].
   */
  val liveTranscript: com.example.speech.LivePartial? = null,
  val needsGroqKey: Boolean = false,
  val needsCamera: Boolean = false,
  val needsContacts: Boolean = false,
  val needsCalendarRead: Boolean = false,
  val needsWeatherLocation: Boolean = false,
  val needsNotifications: Boolean = false,
  val geminiConfigured: Boolean = false,
  val geminiEnabled: Boolean = false,
  val contactOptions: List<ContactOption> = emptyList(),
  val needsConfirmation: Boolean = false,
  /**
   * «Mantener para confirmar» (1.49.0): this confirmation is risky ([com.example.phone.ConfirmHoldPolicy]) and the
   * switch is on, so its button asks to hold. Set with [needsConfirmation] and cleared wherever it is.
   */
  val confirmHold: Boolean = false,
  val needsWhatsAppAccessibility: Boolean = false,
  val appOptions: List<AppOption> = emptyList(),
  val phoneActionCompletion: String? = null,
  val deciding: Boolean = false,
  val queryPreview: Boolean = false,
  /**
   * A voice request the phone did not take as one of its actions: its transcript, while the panel asks whether to
   * send that text to Instinct, send the original audio instead, or edit the text first. Null otherwise.
   */
  val instinctChoice: String? = null,
  /**
   * The [instinctChoice] was shown before Gemini answered and Gemini is still checking whether the request is a
   * phone action. The buttons work meanwhile; the card only says so in a discreet line.
   */
  val instinctChecking: Boolean = false,
  /**
   * Why the request was not taken as a phone action, when an interpretation said so (shown in grey under the
   * [instinctChoice], never as an error). Null when the choice came without a provider's answer.
   */
  val instinctReason: String? = null,
  /**
   * The [instinctChoice] was shown before Gemini answered: the card keeps a slot below its buttons for Gemini's
   * answer, so nothing moves while the person is choosing.
   */
  val instinctEarly: Boolean = false,
  /**
   * Gemini found a phone action for the [instinctChoice] after the card was shown: its summary, offered in the
   * reserved slot. It runs only if touched; the Instinct buttons stay where they were.
   */
  val instinctLocalAction: String? = null,
  /** The [instinctChoice] has the original audio: the panel offers to send it instead of the transcript. */
  val instinctHasAudio: Boolean = false,
  val workflowLines: List<String> = emptyList(),
  val workflowCanContinue: Boolean = false,
  val workflowCanRetry: Boolean = false,
  val workflowActive: Boolean = false,
  val accessSettingsAction: String? = null,
  /** Evidence about automatic WhatsApp sending, computed when the panel opens. Null without a contact. */
  val autoSendHealth: com.example.assist.AutoSendHealth.Status? = null,
  /** Instinct's proposals waiting until the request in progress ends; none is shown over a draft or a confirmation. */
  val proposalsWaiting: Int = 0,
  /** Pedidos en espera (1.43.0): «Tenés 1 pedido sin hacer de las 14:02», with «Hacer ahora» and «Descartar». */
  val pendingRequest: PendingRequestRow? = null,
  val screenshotAvailable: Boolean = false,
  val screenshotSelected: Boolean = false,
  /** A reminder by state waiting for «Guardar» (1.38.0): the confirmation buttons say «Guardar». */
  val reminderPreview: Boolean = false,
  /** That reminder cannot work yet (a permission is missing): only «Cancelar»; the reason is in [error]. */
  val reminderBlocked: Boolean = false,
  /** The panel's single result card for the last action (title by verdict, «Deshacer» while it can). */
  val resultCard: com.example.phone.ActionResultCard? = null,
  /**
   * An answer with data (weather, agenda, health) laid out for the panel. Shown only while [status] still is its
   * [com.example.phone.InfoAnswer.spoken]: any newer status hides it without clearing it everywhere.
   */
  val answer: com.example.phone.InfoAnswer? = null,
  /** The compact list of recent and quick actions, while it is open ([MainViewModel.openRecentActions]). */
  val recent: RecentActions? = null,
  /** «Sugerencias según tus hábitos» (1.39.0): up to 3 chips before the usual ones. */
  val habits: List<com.example.phone.HabitSuggestions.Suggestion> = emptyList(),
  /** «Lo de ayer» with several actions that fit: offered to tap, never chosen alone. */
  val repeatOptions: List<RepeatOption> = emptyList(),
  /**
   * «Desbloquear y seguir»: the attempt the panel asks the system to unlock for ([MainViewModel.claimUnlockRequest]),
   * while a request stopped only by the lock screen waits. Null otherwise.
   */
  val unlockRequest: Long? = null,
  /** Notas y listas (1.40.0): the list or the notes shown, while [status] still is its sentence. */
  val notes: NotesCard? = null,
  /** «Seguir escuchando después de responder» (1.40.0): the microphone reopened by itself for a follow-up. */
  val followUp: Boolean = false,
  /** «¿La próxima vez lo hago sin IA?» (1.40.0) on the result card it belongs to. */
  val learnOffer: LearnOffer? = null,
  /** «Otro Juan» (1.40.0): a remembered contact is being confirmed; the label of the chip to choose again. */
  val contactRechoose: String? = null,
  /** «Abrí los ajustes del clima» (1.40.0): the Ajustes target to open («key», or «?búsqueda»); the panel opens it once. */
  val openSettings: String? = null,
  /** «¿Qué podés hacer?» (1.44.0): the catalog to open («» all of it, or a category's key); the panel opens it once. */
  val openCatalog: String? = null,
  /** La franja «Ahora» (1.44.0): what Insto left running, read when the panel opens and after each change. */
  val now: List<NowStrip.Item> = emptyList(),
  /** Its rows are open (a touch on the line, or «¿qué tengo puesto?»). */
  val nowExpanded: Boolean = false,
  /** 1.73.0: the sources «Ahora» could not read in its last pass ([NowPanel.Status.notice]), or null. */
  val nowNotice: String? = null,
  /** Ejemplos con tus datos (1.44.0): the example chips, built from this phone's data ([LiveExamples]). */
  val examples: List<String> = emptyList(),
  /** Insto Context (1.47.0): what Insto understood from what was shown, as chips ([ContextPanel]). */
  val contextChips: List<ContextChip> = emptyList(),
  /** An image shared with «Entender con Insto» is on the panel (only in memory). */
  val contextImage: Boolean = false,
  val contextReading: Boolean = false,
  /** One discreet line: what Insto used, or why it could not read. */
  val contextNote: String? = null,
  /** «Guardá eso como…» (1.48.0): the routine to confirm, step by step ([RoutinePanel]). */
  val routineDraft: RoutineDraft? = null,
) {
  val canSelectScreenshot: Boolean
    get() = screenshotAvailable && mode != FloatingMode.SENDING && mode != FloatingMode.AUDIO_READY &&
      attachment == null && sourceContext == null && !contextImage && !needsConfirmation && !workflowActive &&
      appOptions.isEmpty() && contactOptions.isEmpty()
}

internal fun FloatingAssistantState.withoutVoiceCapture() = copy(
  elapsedMs = 0, amplitude = 0f, transcript = null, liveTranscript = null, followUp = false,
)

/** One action from the history offered for «lo de ayer»; [id] is its history row, read again when chosen. */
data class RepeatOption(val id: String, val label: String)


/** The draft and attachment can remain visible after either surface releases the request. */
internal fun FloatingAssistantState.afterClose(previousMode: FloatingMode): FloatingAssistantState {
  val interrupted = previousMode != FloatingMode.TYPING && previousMode != FloatingMode.IDLE
  return withoutVoiceCapture().copy(
    mode = if (text.isNotBlank() || attachment != null) FloatingMode.TYPING else FloatingMode.IDLE,
    status = status.takeUnless { interrupted }, error = error.takeUnless { interrupted },
    contextChips = emptyList(), contextImage = false, contextReading = false, contextNote = null,
    sourceContext = null, queryPreview = false, instinctChoice = null, instinctChecking = false,
    instinctEarly = false, instinctReason = null, instinctHasAudio = false, needsNotifications = false,
    workflowActive = false, workflowCanContinue = false, workflowCanRetry = false, deciding = false,
    needsConfirmation = false, confirmHold = false, needsCamera = false, appOptions = emptyList(),
    repeatOptions = emptyList(), needsContacts = false, needsCalendarRead = false, needsWeatherLocation = false,
    contactOptions = emptyList(), phoneActionCompletion = null, resultCard = null,
  )
}
