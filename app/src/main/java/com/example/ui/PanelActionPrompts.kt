package com.example.ui

import com.example.phone.AppOption
import com.example.phone.ContactOption
import com.example.phone.PhoneCommand
import com.example.phone.PhoneNumbers
import com.example.phone.PlatformAction
import kotlin.reflect.KProperty
import kotlinx.coroutines.flow.MutableStateFlow

/** Binds each app, contact or permission continuation to the generation that requested it. */
internal class PanelActionPrompts(
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val run: (PhoneCommand) -> Unit,
  private val calendar: (Boolean) -> Unit,
  private val weather: () -> Unit,
  private val contactChosen: (ContactOption, PhoneCommand?) -> Boolean,
) {
  private val floatingGeneration get() = session.generation
  var cameraCommand: PhoneCommand? by PendingCommand()
  var contactsCommand: PhoneCommand? by PendingCommand()
  var notificationsCommand: PhoneCommand? by PendingCommand()
  private val appChoice = PendingCommand()
  private val contactChoice = PendingCommand()
  var appChoiceCommand: PhoneCommand? by appChoice
  var contactChoiceCommand: PhoneCommand? by contactChoice

  fun carryChoices(previous: Long) {
    appChoice.carry(previous)
    contactChoice.carry(previous)
  }

  fun clear() {
    cameraCommand = null
    contactsCommand = null
    notificationsCommand = null
    appChoiceCommand = null
    contactChoiceCommand = null
  }


  fun showResult(result: com.example.phone.PhoneActionResult, inWorkflow: Boolean, card: com.example.phone.ActionResultCard?,
    hold: Boolean) {
    val state = floatingState.value
    val mode = if (result.retainRequest && session.pendingAudio != null) FloatingMode.AUDIO_READY
      else if (result.retainRequest && state.text.isNotBlank()) FloatingMode.TYPING else FloatingMode.IDLE
    val rejected = result.outcome == com.example.phone.PhoneActionOutcome.REJECTED
    val finished = result.outcome == com.example.phone.PhoneActionOutcome.COMPLETED || result.outcome == com.example.phone.PhoneActionOutcome.HANDOFF
    val spotify = com.example.phone.PlaybackDispatch.of(result.executionData)?.mechanism == com.example.phone.PlaybackMechanism.SPOTIFY_API
    floatingState.value = state.copy(mode = mode, text = if (result.retainRequest) state.text else "",
      error = result.message.takeIf { rejected }, status = result.message.takeUnless { rejected },
      needsWhatsAppAccessibility = false, needsConfirmation = result.confirmation != null, confirmHold = hold,
      accessSettingsAction = result.accessSettingsAction, appOptions = result.appOptions, needsCamera = result.needsCamera,
      needsGroqKey = false, needsContacts = result.needsContacts, needsNotifications = result.needsNotifications,
      contactOptions = result.contactOptions, phoneActionCompletion = result.message.takeIf { !inWorkflow && finished && !spotify },
      resultCard = card)
  }

  private inner class PendingCommand {
    private var binding: Pair<Long, PhoneCommand>? = null
    fun carry(previous: Long) {
      binding = binding?.takeIf { it.first == previous }?.let { floatingGeneration to it.second }
    }

    operator fun getValue(owner: PanelActionPrompts, property: KProperty<*>): PhoneCommand? =
      binding?.takeIf { it.first == floatingGeneration }?.second

    operator fun setValue(owner: PanelActionPrompts, property: KProperty<*>, command: PhoneCommand?) {
      binding = command?.let { floatingGeneration to it }
    }
  }

  fun chooseFloatingApp(option: AppOption) {
    if (option !in floatingState.value.appOptions || floatingState.value.mode == FloatingMode.SENDING) return
    val pending = appChoiceCommand ?: return
    floatingState.value = floatingState.value.copy(appOptions = emptyList())
    val media = pending as? PhoneCommand.Media
    val settings = (pending as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.APP_SETTINGS }
    appChoiceCommand = null
    run(media?.copy(packageName = option.packageName) ?: settings?.copy(argument=option.packageName) ?: PhoneCommand.OpenApp(option.packageName))
  }

  private val surfacePermissions = SurfacePermissionRequests()

  internal fun claimMicrophonePermission(owner: String): String? =
    surfacePermissions.claim(SurfacePermission.MICROPHONE, owner, floatingGeneration)

  internal fun consumeMicrophonePermission(owner: String, token: String): Boolean =
    surfacePermissions.consume(SurfacePermission.MICROPHONE, owner, token, floatingGeneration)

  internal fun claimSurfacePermission(kind: SurfacePermission, owner: String): String? =
    if (kind.pending(floatingState.value)) surfacePermissions.claim(kind, owner, floatingGeneration) else null

  internal fun completeSurfacePermission(kind: SurfacePermission, owner: String, token: String, granted: Boolean) {
    if (surfacePermissions.consume(kind, owner, token, floatingGeneration) && kind.pending(floatingState.value)) {
      resolveSurfacePermission(kind, granted)
    }
  }

  internal fun abandonSurfacePermissions(owner: String) {
    surfacePermissions.abandon(owner, floatingGeneration).forEach {
      if (it.pending(floatingState.value)) resolveSurfacePermission(it, false)
    }
  }

  internal fun surfaceDialogOpen(): Boolean = surfacePermissions.hasPrompt(floatingGeneration) ||
    floatingState.value.unlockRequest != null

  private fun resolveSurfacePermission(kind: SurfacePermission, granted: Boolean) {
    when (kind) {
      SurfacePermission.MICROPHONE -> Unit
      SurfacePermission.CAMERA -> onFloatingCameraPermission(granted)
      SurfacePermission.NOTIFICATIONS -> onFloatingNotificationsPermission(granted)
      SurfacePermission.CONTACTS -> onFloatingContactsPermission(granted)
      SurfacePermission.CALENDAR -> calendar(granted)
      SurfacePermission.WEATHER -> weather()
    }
  }

  fun onFloatingCameraPermission(granted: Boolean) {
    val command = cameraCommand ?: return
    cameraCommand = null
    floatingState.value = floatingState.value.copy(needsCamera = false)
    if (granted) run(command)
    else floatingState.value = floatingState.value.copy(error = "No se habilitó la cámara. El pedido se conserva; la linterna no se cambió.", status = null)
  }

  fun onFloatingNotificationsPermission(granted: Boolean) {
    val command=notificationsCommand?:return
    notificationsCommand=null
    floatingState.value=floatingState.value.copy(needsNotifications=false)
    if(granted)run(command)
    else floatingState.value=floatingState.value.copy(error="Sin notificaciones no se aplicó el modo temporal. Podés habilitarlas en Ajustes y reintentar.")
  }

  fun onFloatingContactsPermission(granted: Boolean) {
    val command = contactsCommand ?: return
    contactsCommand = null
    floatingState.value = floatingState.value.copy(needsContacts = false)
    if (granted) run(command)
    else floatingState.value = floatingState.value.copy(error = "No se habilitaron los contactos. El pedido se conserva; podés indicar el número.", status = null)
  }

  fun chooseFloatingContact(option: ContactOption) {
    if (option !in floatingState.value.contactOptions || floatingState.value.mode == FloatingMode.SENDING) return
    floatingState.value = floatingState.value.copy(contactOptions = emptyList())
    val pending = contactChoiceCommand
    contactChoiceCommand = null
    if (contactChosen(option, pending) || pending == null) return
    val number = PhoneNumbers.canonical(option.number) ?: return
    // The chosen number replaces the name; a WhatsApp message still goes through its confirmation.
    run(if (pending is PhoneCommand.Platform && pending.action == PlatformAction.MESSAGE_SEND)
      pending.copy(argument = number) else PhoneCommand.Dial(option.number))
  }

}
