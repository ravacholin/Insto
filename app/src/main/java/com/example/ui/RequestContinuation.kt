package com.example.ui

import com.example.phone.AppShortcut
import com.example.phone.ConversationResult
import com.example.phone.ConversationSession
import com.example.phone.DraftPlan
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.RouteParser
import com.example.phone.ShortcutResolver
import com.example.phone.VolumeOp
import java.util.Calendar

/** Owns the draft and clarification carried between turns of the same panel request. */
internal class RequestContinuation(
  private val parser: PhoneCommandParser,
  private val hybrid: HybridPhoneRouter,
  private val shortcuts: () -> List<AppShortcut>,
  private val now: () -> Calendar = Calendar::getInstance,
  /** Whether a model can read what an answer leaves open. */
  private val remote: () -> Boolean = hybrid::isEnabled,
) {
  var draft: DraftPlan? = null
  var clarification: String? = null
  var request: Pair<String, Calendar>? = null
  private val conversation = ConversationSession(now)

  sealed interface Reply {
    data class Retain(val message: String) : Reply
    data class Interpret(val result: InterpretationResult) : Reply
    data class Resolve(val route: PhoneRoute) : Reply
    data class Plan(val commands: List<PhoneCommand>) : Reply
    data class Prompt(val message: String) : Reply
    data class Model(val text: String, val local: PhoneRoute, val draft: DraftPlan?) : Reply
  }

  fun clear() {
    draft = null
    clarification = null
    request = null
    conversation.clear()
  }

  fun seedCalendar(text: String) {
    conversation.accept(text)
    clarification = "intent:calendar"
    request = text to now()
  }

  fun clarify(result: InterpretationResult.Clarification, text: String) {
    clarification = result.context
    val source = result.source ?: text
    if (request == null) request = source to now()
    conversation.accept(source)
  }

  fun seedPlan(commands: List<PhoneCommand>) {
    if (draft == null && commands.size > 1) draft = runCatching { DraftPlan.fromCommands(commands) }.getOrNull()
  }

  fun plan(result: InterpretationResult.Plan) {
    clarification = null
    conversation.clear()
    draft = result.draft ?: runCatching { DraftPlan.fromCommands(result.commands) }.getOrNull()
  }

  fun incomplete(result: InterpretationResult.Incomplete) {
    draft = result.draft
    conversation.clear()
    clarification = null
  }

  fun rectificationContext(confirmation: PhoneCommand?, workflow: List<PhoneCommand>): List<PhoneCommand> =
    listOfNotNull(confirmation) + workflow +
      draft?.steps.orEmpty().mapNotNull { runCatching { it.complete(now()) }.getOrNull() } +
      listOfNotNull(PhoneCommand.Volume(VolumeOp.SET).takeIf { clarification == "volume" })

  fun editsDraft(candidate: RequestRoutingCoordinator.Candidate): Boolean =
    candidate.search == null && draft != null && !candidate.turn.asksAnew() &&
      (candidate.local !is PhoneRoute.Local || candidate.turn.isCorrection())

  fun replyToDraft(text: String): Reply {
    val current = checkNotNull(draft)
    val result = try {
      current.reply(text, now())
    } catch (_: Exception) {
      return Reply.Retain("Ese dato no es válido. Conservé el pedido; corregilo antes de confirmar.")
    }
    if (result is InterpretationResult.Incomplete && result.draft.selectedStepId != null && remote()) {
      draft = result.draft
      return Reply.Model(text, PhoneRoute.Instinct, result.draft)
    }
    if (result != null) return Reply.Interpret(result)
    return if (remote()) Reply.Model(text, PhoneRoute.Instinct, current) else Reply.Retain(current.prompt())
  }

  fun reply(candidate: RequestRoutingCoordinator.Candidate): Reply? {
    val context = clarification ?: return null
    val text = candidate.turn.text
    if (context.startsWith(ShortcutResolver.CONTEXT)) {
      ShortcutResolver.reply(context, text, shortcuts())?.let { return Reply.Resolve(it) }
      if (!candidate.fresh) {
        if (context != ShortcutResolver.CONTEXT)
          return Reply.Retain("Indicá el número o el nombre de una de las opciones, o decí cancelar.")
        val retry = "ejecutá el acceso directo $text"
        return Reply.Model(retry, parser.parse(retry), null)
      }
    }
    if (!candidate.fresh && RouteParser.isClarification(context)) {
      val route = parser.parseReply(context, text)
      if (route != PhoneRoute.Instinct) return Reply.Resolve(route)
    }
    if (candidate.fresh && !(context == "intent:calendar" && candidate.turn.isCorrection())) return null
    if (context.startsWith("intent:") && context != "intent:calendar")
      return hybrid.reply(context, text, request)?.let { Reply.Resolve(it) }
    return when (val result = conversation.accept(text, allowSemantic = remote())) {
      is ConversationResult.Plan -> Reply.Plan(result.commands)
      is ConversationResult.Prompt -> Reply.Prompt(result.message)
      is ConversationResult.Semantic -> {
        draft = result.draft
        Reply.Model(text, PhoneRoute.Instinct, result.draft)
      }
      ConversationResult.Pass -> null
    }
  }
}
