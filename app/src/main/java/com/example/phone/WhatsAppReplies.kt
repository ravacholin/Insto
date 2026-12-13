package com.example.phone

import android.content.Context
import java.io.File

/**
 * «Responder WhatsApp desde Insto» (1.79.0), off by default. With it off, [NotificationAccessService] reads nothing of
 * WhatsApp, as before. On, it keeps in memory only, for WhatsApp's own packages, which conversations can be answered
 * from their notification ([WhatsAppReplyStore]). The setting is a flag file read once and then cached, so a posted
 * notification never waits for the disk.
 */
object WhatsAppReplySettings {
  private const val FILE = "whatsapp-reply-enabled"
  @Volatile private var cached: Boolean? = null

  fun isEnabled(context: Context): Boolean = cached ?: read(context).also { cached = it }

  /** In memory only: true once [isEnabled] read it on. Never touches the disk (the panel's main thread reads this). */
  val enabledNow: Boolean get() = cached == true

  fun setEnabled(context: Context, enabled: Boolean) {
    DurableFiles.writeSetting(file(context), if (enabled) "true" else null)
    cached = enabled
    // Off: what was kept goes at once.
    if (!enabled) WhatsAppReplyStore.shared.clear()
  }

  private fun read(context: Context): Boolean = DurableFiles.readSetting(file(context), false, DurableFiles::flag)
  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

  /** Tests only. */
  internal fun set(value: Boolean?) { cached = value }
}

/** Sends one answer through a notification's reply action. True when Android accepted the intent. */
fun interface ReplyHandle {
  fun send(text: String): Boolean
}

/**
 * What [WhatsAppReplyStore] takes from a posted notification, and nothing else. The messages' text is never part of it:
 * only the conversation's title (to match the person said), whether it is a group, whether the notification is a
 * group summary, and the reply action.
 */
data class ReplyNotification(
  val packageName: String,
  /** The conversation (the notification's shortcut or key): one entry per conversation. */
  val conversation: String,
  val title: String?,
  val group: Boolean,
  val summary: Boolean,
  val reply: ReplyHandle?,
)

/**
 * The conversations that can be answered right now, in memory only: never written, logged, nor sent to a model or to
 * the agent. At most [MAX_ENTRIES]; each one ends [TTL_MILLIS] after its notification, when the notification is
 * removed, or when the setting is turned off. Matching a request to a title is local ([find]).
 */
class WhatsAppReplyStore(
  private val clock: () -> Long = System::currentTimeMillis,
  private val ttlMillis: Long = TTL_MILLIS,
  private val max: Int = MAX_ENTRIES,
) {
  data class Entry(val conversation: String, val title: String, val group: Boolean, val reply: ReplyHandle, val at: Long)

  private val entries = LinkedHashMap<String, Entry>()

  /**
   * A posted notification. [enabled]: the setting; off, nothing is kept. Only WhatsApp, never a group summary, and only
   * a notification with a reply action and a title. Returns whether it was kept.
   */
  @Synchronized fun capture(notification: ReplyNotification, enabled: Boolean): Boolean {
    if (!enabled || notification.packageName !in PACKAGES || notification.summary) return false
    val reply = notification.reply ?: return false
    val title = notification.title?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE) ?: return false
    prune()
    entries.remove(notification.conversation)
    entries[notification.conversation] = Entry(notification.conversation, title, notification.group, reply, clock())
    while (entries.size > max) entries.remove(entries.keys.first())
    return true
  }

  @Synchronized fun removed(conversation: String) { entries.remove(conversation) }

  @Synchronized fun clear() = entries.clear()

  @Synchronized fun size(): Int { prune(); return entries.size }

  /** Every title kept now, newest last (tests and the health check; never sent anywhere). */
  @Synchronized internal fun titles(): List<String> { prune(); return entries.values.map { it.title } }

  /**
   * The conversation of [said] (the name as the person said it) or of one of [names] (the contact it stands for: a
   * nickname's contact, a remembered choice). A group only when [said] is its exact title. Null when none or more than
   * one conversation fit: the usual WhatsApp send decides then.
   */
  @Synchronized fun find(said: String, names: List<String> = emptyList()): Entry? {
    prune()
    val spoken = key(said)
    if (spoken.isEmpty()) return null
    val wanted = (listOf(spoken) + names.map(::key)).filter { it.isNotEmpty() }.distinct()
    val exact = entries.values.filter { entry ->
      val title = key(entry.title)
      if (entry.group) title == spoken else title in wanted
    }
    if (exact.isNotEmpty()) return exact.singleOrNull()
    // «Juan» for «Juan Pérez»: the first name, only when a single person's conversation fits.
    val partial = entries.values.filter { entry ->
      !entry.group && wanted.any { name -> ' ' !in name && key(entry.title).split(' ').firstOrNull() == name }
    }
    return partial.singleOrNull()
  }

  private fun prune() {
    val now = clock()
    entries.values.removeAll { now - it.at >= ttlMillis || now < it.at }
  }

  private fun key(text: String) = ContactMemory.keyOf(text)

  companion object {
    const val MAX_ENTRIES = 20
    const val TTL_MILLIS = 6 * 60 * 60 * 1000L
    private const val MAX_TITLE = 80
    val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    /** The one store of the process: gone with it. */
    val shared = WhatsAppReplyStore()
  }
}

/**
 * «Respondele a Juan que sí, que llego a las 8», «contestale a mamá», «decile a Juan que llego tarde». Pure: who and,
 * when said, what. Only read with «Responder WhatsApp desde Insto» on; off, these phrases stay today's WhatsApp send.
 */
object WhatsAppReplyParser {
  data class Request(val contact: String, val body: String?)

  private val pattern = Regex("^(?:(?:che|bueno|y) )*(?:respondele|respondeles|contestale|contestales|decile|deciles)" +
    " (?:a |al )?(.+?)(?: que (.+))?$")

  /** The request, only with «Responder WhatsApp desde Insto» on ([enabled]); off, null: today's path reads it. */
  fun route(text: String, enabled: Boolean): Request? = if (enabled) parse(text) else null

  fun parse(text: String): Request? {
    if ('?' in text || '¿' in text) return null
    val folded = FoldedRequest.of(text.trim().trimEnd('.', '!'))
    val match = pattern.matchEntire(folded.text) ?: return null
    val nameRange = match.groups[1]?.range ?: return null
    val name = folded.capture(nameRange).trim().trim(',', ';', ':')
    // The answer itself is the person's text («que sí, si llego…»): only the order is checked.
    if (name.isEmpty() || name.split(' ').size > 4 || RequestSafetyPolicy.refusal("respondele a $name") != null) return null
    val body = match.groups[2]?.range?.let { folded.capture(it).trim() }?.takeIf { it.isNotEmpty() }
    return Request(name, body?.replaceFirstChar { it.uppercase() })
  }
}

/**
 * How a «respondele a X» runs (1.79.0), pure: with a live notification of X that can be answered, «Respuesta directa»
 * through it, without opening WhatsApp; otherwise today's WhatsApp send to X, with its contact choice. Always confirmed
 * first. A reply action that fails, or a notification gone between the confirmation and the send, leaves the result
 * uncertain: it is never retried on its own, and the card offers «Mandar por WhatsApp».
 */
object WhatsAppReplyExecution {
  const val DIRECT = "Respuesta directa"
  const val WHATSAPP = "WhatsApp"

  /** The usual send to the same person with the same text. */
  fun fallback(command: PhoneCommand.Platform): PhoneCommand.Platform = command.copy(action = PlatformAction.MESSAGE_SEND)

  /**
   * Before the confirmation: the direct reply's card, or null when the usual WhatsApp send goes instead. The card shows
   * the conversation's title so the person sees which chat it is; a confirmation is never recorded.
   */
  fun prepare(command: PhoneCommand.Platform, entry: WhatsAppReplyStore.Entry?): PhoneActionResult? {
    entry ?: return null
    return PhoneActionResult("$DIRECT a ${entry.title}:\n${command.content}", confirmation = command,
      outcome = PhoneActionOutcome.NEEDS_INPUT)
  }

  /** Confirmed: one attempt through [entry]'s reply action ([attempt]); never a second one. */
  fun send(command: PhoneCommand.Platform, entry: WhatsAppReplyStore.Entry?,
    attempt: (ReplyHandle, String) -> Boolean = { reply, text -> reply.send(text) }): PhoneActionResult {
    val text = command.content.orEmpty()
    if (entry == null) return uncertain("La notificación de ${command.argument} ya no estaba, así que no salió la respuesta " +
      "directa. Revisá el chat antes de mandarla por WhatsApp.")
    val sent = runCatching { attempt(entry.reply, text) }.getOrDefault(false)
    // The result is recorded in the history: it names the person as said, never the conversation's title.
    return if (sent) PhoneActionResult("$DIRECT entregada a WhatsApp para ${command.argument}. Revisá allí el resultado.",
      outcome = PhoneActionOutcome.HANDOFF)
    else uncertain("WhatsApp no aceptó la respuesta directa a ${command.argument}. Revisá el chat antes de mandarla de nuevo.")
  }

  private fun uncertain(message: String) = PhoneActionResult(message, outcome = PhoneActionOutcome.UNCERTAIN)

  /** «Mandar por WhatsApp» on an uncertain direct reply: the usual send, confirmed again. */
  fun recovery(command: PhoneCommand, result: PhoneActionResult): InfoAction? =
    (command as? PhoneCommand.Platform)?.takeIf {
      it.action == PlatformAction.MESSAGE_REPLY && result.outcome == PhoneActionOutcome.UNCERTAIN
    }?.let { InfoAction.Run("Mandar por WhatsApp", fallback(it)) }
}
