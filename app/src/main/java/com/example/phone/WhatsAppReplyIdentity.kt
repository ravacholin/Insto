package com.example.phone

import java.util.UUID

/**
 * Who a direct WhatsApp reply goes to (1.80.0), as Android identifies it, never by a visible name alone: the app
 * ([packageName]: WhatsApp or WhatsApp Business), the Android profile ([profile]), the conversation ([conversation]:
 * the notification's shortcut, which WhatsApp ties to one chat, or its key), whether it is a group, and the title the
 * confirmation showed. In memory only: never written, logged, exported, nor sent to a model or to the agent.
 *
 * The contact's local identity is not read from the notification: the shortcut already names one chat, and reading the
 * people of a conversation would widen what Insto takes from WhatsApp.
 */
data class ReplyRecipient(
  val packageName: String,
  val profile: Int,
  val conversation: String,
  val group: Boolean,
  val title: String,
) {
  val key: String get() = key(packageName, profile, conversation)
  val business: Boolean get() = packageName == WhatsAppReplyStore.BUSINESS

  /** Same chat and still shown as the confirmation showed it: same key, same kind (group or person) and same title. */
  fun sameIdentity(other: ReplyRecipient): Boolean =
    key == other.key && group == other.group && ContactMemory.keyOf(title) == ContactMemory.keyOf(other.title)

  /** What the confirmation shows: the title, and what tells two chats of the same name apart. */
  fun shown(): String = title + listOfNotNull("grupo".takeIf { group }, "WhatsApp Business".takeIf { business },
    "perfil de trabajo".takeIf { profile != 0 }).takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty()

  companion object {
    fun key(packageName: String, profile: Int, conversation: String) = "$packageName\u0000$profile\u0000$conversation"
  }
}

/**
 * The confirmations of direct replies still open (1.80.0), in memory only. Preparing one binds, under a new operation
 * id, the exact command (the person as said and the exact text), the conversation shown ([ReplyRecipient]) and the
 * session that showed it. Confirming consumes that binding once: an edited text, another session, an expired or
 * already used confirmation never reach a conversation. At most [MAX] open at a time; each one lasts [TTL_MILLIS].
 */
class WhatsAppReplyBindings(
  private val clock: () -> Long = System::currentTimeMillis,
  private val ttlMillis: Long = TTL_MILLIS,
) {
  data class Binding(val operation: String, val command: PhoneCommand.Platform, val recipient: ReplyRecipient,
    val session: Long?, val at: Long)

  enum class Reason(val detail: String) {
    MISSING("la confirmación ya no está vinculada a una conversación verificada"),
    USED("esa confirmación ya se usó"),
    EDITED("el mensaje cambió después de la confirmación"),
    EXPIRED("la confirmación venció"),
    OTHER_SESSION("la confirmación era de un pedido que ya terminó"),
  }

  sealed interface Check {
    data class Valid(val binding: Binding) : Check
    data class Invalid(val reason: Reason) : Check
  }

  private val open = LinkedHashMap<PhoneCommand.Platform, Binding>()
  private val used = LinkedHashMap<PhoneCommand.Platform, Long>()

  /** A new confirmation of [command] to [recipient]: it replaces any open one of the same person. */
  @Synchronized fun bind(command: PhoneCommand.Platform, recipient: ReplyRecipient, session: Long?): Binding {
    prune()
    open.keys.filter { it.argument == command.argument }.forEach(open::remove)
    used.remove(command)
    val binding = Binding(UUID.randomUUID().toString(), command, recipient, session, clock())
    open[command] = binding
    while (open.size > MAX) open.remove(open.keys.first())
    return binding
  }

  /** The confirmation of [command] in [session], once. */
  @Synchronized fun consume(command: PhoneCommand.Platform, session: Long?): Check {
    val now = clock()
    val binding = open[command]
    if (binding == null) {
      prune()
      if (command in used) return Check.Invalid(Reason.USED)
      val other = open.keys.firstOrNull { it.argument == command.argument && it.content != command.content }
      if (other != null) { open.remove(other); return Check.Invalid(Reason.EDITED) }
      return Check.Invalid(Reason.MISSING)
    }
    open.remove(command)
    used[command] = now
    while (used.size > MAX) used.remove(used.keys.first())
    if (now - binding.at >= ttlMillis || now < binding.at) return Check.Invalid(Reason.EXPIRED)
    if (binding.session != session) return Check.Invalid(Reason.OTHER_SESSION)
    return Check.Valid(binding)
  }

  /** The session ended: its open confirmations can no longer be used. */
  @Synchronized fun cancelSession(session: Long) { open.values.removeAll { it.session == session } }

  @Synchronized fun clear() { open.clear(); used.clear() }

  @Synchronized internal fun openCount(): Int = open.size

  private fun prune() {
    val now = clock()
    // An expired binding stays until it is consumed, so its confirmation reads «venció» and not «no vinculada».
    open.values.removeAll { now - it.at >= ttlMillis * 4 }
    used.values.removeAll { now - it >= ttlMillis }
  }

  companion object {
    const val TTL_MILLIS = 5 * 60_000L
    const val MAX = 8
    val shared = WhatsAppReplyBindings()
  }
}
