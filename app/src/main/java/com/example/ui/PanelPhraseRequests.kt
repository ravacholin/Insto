package com.example.ui

import android.app.Application
import android.content.Intent
import com.example.data.LearnedPhraseStore
import com.example.data.PhraseTeaching
import com.example.data.PhraseVoiceCommand
import com.example.phone.PhoneCommandParser
import com.example.speech.GroqSettingsActivity
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

/** Local teaching and removal of spoken aliases, with the lifetime of the current panel request. */
internal class PanelPhraseRequests(
  private val app: Application,
  private val learned: LearnedPhraseStore,
  private val parser: PhoneCommandParser,
  private val session: FloatingSessionController,
  private val state: MutableStateFlow<FloatingAssistantState>,
  private val retain: (String) -> Unit,
) {
  suspend fun handle(order: PhraseVoiceCommand, handoff: () -> Unit) {
    if (order == PhraseVoiceCommand.Show) {
      open(handoff)
      return
    }
    val generation = session.generation
    val job = currentCoroutineContext()
    val isCurrent = { generation == session.generation && job.isActive }
    session.deciding = true
    state.value = state.value.copy(mode = FloatingMode.SENDING, deciding = true)
    try {
      val reply = when (order) {
        PhraseVoiceCommand.ForgetLast -> forget(isCurrent)
        is PhraseVoiceCommand.Teach -> teach(order, isCurrent)
        is PhraseVoiceCommand.CorrectLast -> correct(order, isCurrent)
        PhraseVoiceCommand.Show -> error("Opening the learned phrases does not edit them")
      }
      if (generation == session.generation && !session.paused) when (reply) {
        is Reply.Done -> {
          session.discardPending()
          state.value = state.value.copy(mode = FloatingMode.IDLE, text = "", status = reply.status, error = null)
        }
        is Reply.Retain -> retain(reply.message)
      }
    } catch (_: IOException) {
      if (generation == session.generation && !session.paused) retain(
        if (order == PhraseVoiceCommand.ForgetLast) "No pude borrar la frase. Volvé a intentarlo."
        else "No pude guardar la frase. Volvé a intentarlo.")
    } finally {
      if (generation == session.generation) {
        session.deciding = false
        state.value = state.value.copy(deciding = false)
      }
    }
  }

  private sealed interface Reply {
    data class Done(val status: String) : Reply
    data class Retain(val message: String) : Reply
  }

  private suspend fun forget(isCurrent: () -> Boolean): Reply =
    if (learned.forgetLast(isCurrent)) Reply.Done("Olvidé la última frase aprendida que usaste.")
    else Reply.Retain("Todavía no usaste ni aprendiste ninguna frase.")

  private suspend fun teach(order: PhraseVoiceCommand.Teach, isCurrent: () -> Boolean): Reply {
    val resolved = when (val target = PhraseTeaching.resolveTarget(order.target, parser)) {
      is PhraseTeaching.Target.Invalid -> return Reply.Retain(target.message)
      is PhraseTeaching.Target.Valid -> target
    }
    val settings = learned.uiSettings.first()
    val phrase = when (val checked = PhraseTeaching.checkPhrase(order.phrase, resolved.command,
      settings.entries.map { it.phrase }, parser = parser)) {
      is PhraseTeaching.Phrase.Invalid -> return Reply.Retain(checked.message)
      is PhraseTeaching.Phrase.Valid -> checked
    }
    if (!isCurrent() || !learned.teach(phrase.key, resolved.command, order.target, display = order.phrase))
      return Reply.Retain("No pude guardar la frase. Volvé a intentarlo.")
    val replaced = if (phrase.replaces) " Reemplacé la acción anterior." else ""
    val notes = phrase.notes.joinToString("") { " $it" }
    return Reply.Done("Aprendí «${order.phrase}»: ${resolved.summary}.$replaced$notes Si no es así, decí «olvidá esta frase»." +
      disabledHint(settings.enabled))
  }

  private suspend fun correct(order: PhraseVoiceCommand.CorrectLast, isCurrent: () -> Boolean): Reply {
    val resolved = when (val target = PhraseTeaching.resolveTarget(order.target, parser)) {
      is PhraseTeaching.Target.Invalid -> return Reply.Retain(target.message)
      is PhraseTeaching.Target.Valid -> target
    }
    val enabled = learned.uiSettings.first().enabled
    val phrase = learned.correctLast(resolved.command, order.target, isCurrent)
      ?: return Reply.Retain("Todavía no usaste ninguna frase aprendida para corregir.")
    return Reply.Done("Corregí «$phrase»: ahora ${resolved.summary}." + disabledHint(enabled))
  }

  private fun disabledHint(enabled: Boolean): String =
    if (enabled) "" else " Activá «Aprender y usar frases» en IA → Frases aprendidas para usarla."

  private fun open(handoff: () -> Unit) {
    val intent = Intent(app, GroqSettingsActivity::class.java)
      .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.SECTION_PHRASES)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      app.startActivity(intent)
    } catch (_: RuntimeException) {
      retain("No pude abrir las frases aprendidas. Están en IA → Frases aprendidas.")
      return
    }
    handoff()
  }
}
