package com.example.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import com.example.phone.AndroidContactMemoryAccess
import com.example.phone.ContactMemory
import com.example.phone.ContactOption
import com.example.phone.ContactResolution
import com.example.phone.ContactSelection
import com.example.phone.PhoneCommand
import com.example.phone.PhoneNumbers
import com.example.phone.PlatformAction
import com.example.phone.findPhoneContacts
import com.example.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Contactos con apodo y memoria de la elección on the panel (1.40.0), kept out of [MainViewModel]: «guardá a Juan
 * Pérez como el contador» / «mamá es María López» (with a choice when the agenda has several), the memory of the
 * contact chosen among several for a name, and «Otro Juan». The executors use the memory ([AndroidContactMemoryAccess]);
 * every call and every message keeps its usual confirmation.
 */
internal class ContactMemoryPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val session: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val rerun: (PhoneCommand) -> Unit,
  private val dropConfirmation: () -> Unit,
) {


  private val memory by lazy { AndroidContactMemoryAccess(app) }
  /** A nickname waiting for the person to choose among the agenda's options. */
  private var pendingNickname: String? = null
  /** The order «Otro Juan» runs again, without the remembered choice. */
  private var rechooseCommand: PhoneCommand? = null

  /** A nickname order; false when [text] is not one, and the request goes on. */
  suspend fun handle(text: String): Boolean {
    val order = ContactMemory.parseNickname(text) ?: return false
    if (order.statement) return statement(order)
    if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, needsContacts = true, error = null, text = "", transcript = null,
        status = "Permití el acceso a tus contactos para guardar el apodo.")
      session.lifecycle.transition(session.generation, SessionState.AWAITING_CLARIFICATION)
      return true
    }
    val generation = session.generation
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, status = "Buscando a ${order.contact}…", error = null)
    scope.launch {
      val (candidates, truncated) = withContext(Dispatchers.IO) { runCatching { app.findPhoneContacts(order.contact) }.getOrNull() }
        ?: (emptyList<ContactOption>() to false)
      if (generation != session.generation) return@launch
      offer(order, candidates, truncated)
    }
    return true
  }

  /**
   * «La Colo es Carolina», «la reunión es larga» (1.97.0): a nickname only when a contact has that name. Otherwise, or
   * without the contacts' permission, which is never asked for this, the request goes on as any other.
   */
  private suspend fun statement(order: ContactMemory.Nickname): Boolean {
    if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false
    val generation = session.generation
    val (found, truncated) = withContext(Dispatchers.IO) { runCatching { app.findPhoneContacts(order.contact) }.getOrNull() } ?: return false
    // A request that is no longer the current one has nothing more to do.
    if (generation != session.generation) return true
    val named = found.filter { ContactMemory.names(order.contact, it.name) && PhoneNumbers.canonical(it.number) != null }
    if (named.isEmpty()) return false
    offer(order, named, truncated)
    return true
  }

  private fun offer(order: ContactMemory.Nickname, candidates: List<ContactOption>, truncated: Boolean) {
    when (val resolution = ContactSelection.resolve(order.contact, candidates, truncated)) {
      is ContactResolution.Number -> save(order.nickname, candidates.first { PhoneNumbers.canonical(it.number) == resolution.value })
      is ContactResolution.Choose -> {
        pendingNickname = order.nickname
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null,
          status = "¿A cuál de tus contactos guardo como «${order.nickname}»?", contactOptions = resolution.options)
        session.lifecycle.transition(session.generation, SessionState.AWAITING_CLARIFICATION)
      }
      ContactResolution.Refine, ContactResolution.Missing -> {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null, text = "", transcript = null,
          error = "No encontré a «${order.contact}» en tus contactos. No guardé ningún apodo.")
        session.lifecycle.transition(session.generation, SessionState.FAILED)
      }
    }
  }

  private fun save(nickname: String, option: ContactOption) {
    val generation = session.generation
    scope.launch {
      val entry = withContext(Dispatchers.IO) { runCatching { memory.saveNickname(nickname, option) }.getOrNull() }
      if (generation != session.generation) return@launch
      if (entry == null) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, status = null, error = "No pude guardar el apodo. Volvé a intentarlo.")
        session.lifecycle.transition(session.generation, SessionState.FAILED)
        return@launch
      }
      floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE, text = "", transcript = null, error = null, contactOptions = emptyList(),
        status = "Listo: «${entry.label}» es ${ContactMemory.shown(entry, whatsapp = false)}.")
      session.lifecycle.transition(session.generation, SessionState.COMPLETED)
    }
  }

  /** A contact was chosen: for a pending nickname it saves it (true); otherwise the choice is remembered for [pending]. */
  fun chosen(option: ContactOption, pending: PhoneCommand?): Boolean {
    pendingNickname?.let { nickname ->
      pendingNickname = null
      floatingState.value = floatingState.value.copy(contactOptions = emptyList())
      save(nickname, option)
      return true
    }
    val query = when {
      pending is PhoneCommand.Dial -> pending.target
      pending is PhoneCommand.Platform && pending.action == PlatformAction.MESSAGE_SEND -> pending.argument
      else -> null
    }?.takeIf { PhoneNumbers.canonical(it) == null } ?: return false
    scope.launch(Dispatchers.IO) { runCatching { memory.rememberChoice(query, option) } }
    return false
  }

  /** A result used a remembered choice: keep what «Otro …» runs again. */
  fun offered(name: String?, command: PhoneCommand?) {
    rechooseCommand = command.takeIf { name != null }
    floatingState.value = floatingState.value.copy(contactRechoose = name?.let { "Otro ${it.replaceFirstChar(Char::uppercase)}" })
  }

  /** «Otro Juan»: the confirmation goes and the agenda's options show again; the next choice replaces the memory. */
  fun rechoose(): Boolean {
    val command = rechooseCommand ?: return false
    val name = when (command) {
      is PhoneCommand.Dial -> command.target
      is PhoneCommand.Platform -> command.argument
      else -> null
    } ?: return false
    rechooseCommand = null
    AndroidContactMemoryAccess.skipNext = ContactMemory.keyOf(name)
    dropConfirmation()
    floatingState.value = floatingState.value.copy(contactRechoose = null)
    rerun(command)
    return true
  }

  fun forget() { pendingNickname = null; rechooseCommand = null }
}
