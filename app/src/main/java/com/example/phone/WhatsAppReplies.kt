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
    // Off: what was kept goes at once. On (1.80.0): rebuilt from the notifications still shown, if the listener runs.
    if (!enabled) { WhatsAppReplyStore.shared.clear(); WhatsAppReplyBindings.shared.clear() }
    else NotificationAccessService.connected?.reconcileWhatsApp()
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
 * group summary, and the reply action. 1.80.0: also the Android profile ([profile]), the notification's own key
 * ([notificationKey]) and when Android posted it ([postedAt]), so a rebuilt store does not renew its age and a late
 * removal never drops a newer notification of the same conversation.
 */
data class ReplyNotification(
  val packageName: String,
  /** The conversation (the notification's shortcut or key): one entry per conversation and profile. */
  val conversation: String,
  val title: String?,
  val group: Boolean,
  val summary: Boolean,
  val reply: ReplyHandle?,
  val profile: Int = 0,
  val notificationKey: String = conversation,
  val postedAt: Long? = null,
)

/**
 * The conversations that can be answered right now, in memory only: never written, logged, nor sent to a model or to
 * the agent. At most [MAX_ENTRIES]; each one ends [TTL_MILLIS] after its notification was posted, when the notification
 * is removed, or when the setting is turned off. Matching a request to a title is local ([find]).
 *
 * 1.80.0: an entry is keyed by its [ReplyRecipient] (package, profile, conversation), never by its title. The store can
 * be rebuilt from the notifications still shown ([reconcile]) when the listener connects or the setting is turned on;
 * a disconnection empties it, because removals can no longer be seen.
 */
class WhatsAppReplyStore(
  private val clock: () -> Long = System::currentTimeMillis,
  private val ttlMillis: Long = TTL_MILLIS,
  private val max: Int = MAX_ENTRIES,
) {
  data class Entry(val recipient: ReplyRecipient, val notificationKey: String, val reply: ReplyHandle, val at: Long) {
    val conversation: String get() = recipient.conversation
    val title: String get() = recipient.title
    val group: Boolean get() = recipient.group
  }

  /** What a confirmed reply finds of the conversation it was bound to ([current]). */
  sealed interface Lookup {
    data class Live(val entry: Entry) : Lookup
    /** No notification of that conversation is kept now (removed, expired, or the listener disconnected). */
    data object Gone : Lookup
    /** The same key now shows another title or kind: it is not provably the conversation that was confirmed. */
    data object Changed : Lookup
  }

  /** For the health check: never a title, only counts and times. */
  data class Status(val connected: Boolean, val conversations: Int, val lastReconciledAt: Long?, val synced: Boolean)

  private val entries = LinkedHashMap<String, Entry>()
  private var connected = false
  private var synced = false
  private var lastReconciledAt: Long? = null

  /**
   * A posted notification. [enabled]: the setting; off, nothing is kept. Only WhatsApp, never a group summary, and only
   * a notification with a reply action and a title. A notification of a kept conversation that lost its reply action
   * drops it; one older than what is kept for that conversation changes nothing. Returns whether it was kept.
   */
  @Synchronized fun capture(notification: ReplyNotification, enabled: Boolean): Boolean {
    if (!enabled || notification.packageName !in PACKAGES || notification.summary) return false
    prune()
    val key = ReplyRecipient.key(notification.packageName, notification.profile, notification.conversation)
    val existing = entries[key]
    val now = clock()
    // The time Android posted it, never later than now: a rebuilt store does not make an old notification young.
    val at = notification.postedAt?.takeIf { it in 1..now } ?: now
    if (existing != null && existing.notificationKey != notification.notificationKey && existing.at > at) return false
    val reply = notification.reply
    val title = notification.title?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE)
    if (reply == null || title == null) {
      // The same notification without its reply action: that conversation can no longer be answered from it.
      if (existing != null && existing.notificationKey == notification.notificationKey) entries.remove(key)
      return false
    }
    entries.remove(key)
    entries[key] = Entry(ReplyRecipient(notification.packageName, notification.profile, notification.conversation,
      notification.group, title), notification.notificationKey, reply, at)
    while (entries.size > max) entries.remove(entries.keys.first())
    return true
  }

  /**
   * A removed notification: its conversation goes only when what is kept came from that same notification, so a late
   * removal of an older one never drops a newer reference of the conversation.
   */
  @Synchronized fun removed(packageName: String, profile: Int, conversation: String, notificationKey: String) {
    val key = ReplyRecipient.key(packageName, profile, conversation)
    if (entries[key]?.notificationKey == notificationKey) entries.remove(key)
  }

  /** Tests and callers without a notification key: drops the conversation of the main profile. */
  @Synchronized fun removed(conversation: String) {
    entries.keys.filter { entries[it]?.conversation == conversation && entries[it]?.recipient?.profile == 0 }.forEach(entries::remove)
  }

  /**
   * Rebuilds the store from [active], the notifications Android still shows (1.80.0): what is no longer among them
   * goes, and each one is captured with the time it was posted, oldest first. Off ([enabled] false), everything goes.
   * Returns how many conversations are kept.
   */
  @Synchronized fun reconcile(active: List<ReplyNotification>, enabled: Boolean): Int {
    if (!enabled) { clear(); return 0 }
    connected = true
    val shown = active.filter { it.packageName in PACKAGES && !it.summary }
    val keys = shown.map { it.notificationKey }.toSet()
    entries.values.removeAll { it.notificationKey !in keys }
    shown.sortedBy { it.postedAt ?: 0L }.forEach { capture(it, enabled = true) }
    synced = true
    lastReconciledAt = clock()
    prune()
    return entries.size
  }

  /** The listener is connected again; [reconcile] follows. */
  @Synchronized fun connected() { connected = true }

  /** The listener stopped: removals are no longer seen, so nothing kept can be trusted. */
  @Synchronized fun disconnected() {
    entries.clear()
    connected = false
    synced = false
  }

  @Synchronized fun clear() {
    entries.clear()
    synced = false
    lastReconciledAt = null
  }

  /** True when the store was never rebuilt since the listener connected or the setting was turned on. */
  @Synchronized fun needsReconcile(): Boolean = !synced

  @Synchronized fun size(): Int { prune(); return entries.size }

  @Synchronized fun status(): Status { prune(); return Status(connected, entries.size, lastReconciledAt, synced) }

  /** Every title kept now, newest last (tests only; never sent anywhere). */
  @Synchronized internal fun titles(): List<String> { prune(); return entries.values.map { it.title } }

  /**
   * The conversation a confirmation was bound to, by its identity only: never by a title or a new match. A refreshed
   * notification of the same conversation (same package, profile, key, kind and title) is the same conversation and
   * brings its newer reply action.
   */
  @Synchronized fun current(recipient: ReplyRecipient): Lookup {
    prune()
    val entry = entries[recipient.key] ?: return Lookup.Gone
    return if (entry.recipient.sameIdentity(recipient)) Lookup.Live(entry) else Lookup.Changed
  }

  /**
   * The conversation of [said] (the name as the person said it) or of one of [names] (the contact it stands for: a
   * nickname's contact, a remembered choice). A group only when [said] is its exact title. Null when none or more than
   * one conversation fit (two chats with the same name, in WhatsApp and WhatsApp Business, in two profiles, or a group
   * and a person): the usual WhatsApp send decides then.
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
    const val BUSINESS = "com.whatsapp.w4b"
    val PACKAGES = setOf("com.whatsapp", BUSINESS)

    /** The one store of the process: gone with it. */
    val shared = WhatsAppReplyStore()
  }
}

/**
 * «Respondele a Juan que sí, que llego a las 8», «contestale a mamá», «decile a Juan que llego tarde». Pure: who and,
 * when said, what. Only read with «Responder WhatsApp desde Insto» on; off, these phrases stay today's WhatsApp send.
 *
 * 1.80.0: the order is told apart from the answer. Question marks may stand in the answer («respondele a Juan que ¿a qué
 * hora llegás?») and are kept as said; in the order itself («¿le respondo a Juan?», «¿respondele a Juan?») they still
 * make it a question, not a request. The answer is never read as another order for Insto.
 */
object WhatsAppReplyParser {
  data class Request(val contact: String, val body: String?)

  private val pattern = Regex("^(?:(?:che|bueno|y) )*(?:respondele|respondeles|contestale|contestales|decile|deciles)" +
    " (?:a |al )?(.+?)(?: que (.+))?$")
  private val questionMarks = charArrayOf('?', '¿')

  /** The request, only with «Responder WhatsApp desde Insto» on ([enabled]); off, null: today's path reads it. */
  fun route(text: String, enabled: Boolean): Request? = if (enabled) parse(text) else null

  fun parse(text: String): Request? {
    val trimmed = text.trim()
    // A leading «¿» asks about the order itself.
    if (trimmed.startsWith('¿')) return null
    val folded = FoldedRequest.of(trimmed)
    val match = pattern.matchEntire(folded.text) ?: return null
    val nameRange = match.groups[1]?.range ?: return null
    val rawName = folded.capture(nameRange)
    // Only the answer may hold question marks: in the name or with no answer, the whole text is a question.
    if (rawName.any { it in questionMarks }) return null
    val name = rawName.trim().trim(',', ';', ':', '.', '!').trim()
    if (name.isEmpty() || name.split(' ').size > 4 || RequestSafetyPolicy.refusal("respondele a $name") != null) return null
    val body = match.groups[2]?.range?.let { folded.capture(it).trim() }?.takeIf { it.isNotEmpty() }
    // The answer is the person's text («que sí, ¿necesitás algo más?»): its punctuation stays as said.
    return Request(name, body?.let(::capitalized))
  }

  /** The first letter in capitals, past any opening sign («¿a qué hora…?» → «¿A qué hora…?»). */
  private fun capitalized(text: String): String {
    val first = text.indexOfFirst { it.isLetter() }
    return if (first < 0) text else text.substring(0, first) + text[first].uppercase() + text.substring(first + 1)
  }
}

/**
 * How a «respondele a X» runs (1.79.0), pure: with a live notification of X that can be answered, «Respuesta directa»
 * through it, without opening WhatsApp; otherwise today's WhatsApp send to X, with its contact choice. Always confirmed
 * first.
 *
 * 1.80.0: the confirmation is bound ([WhatsAppReplyBindings]) to the conversation it showed and to the exact text, in
 * the same session. Confirmed, that same conversation is looked up by its identity ([WhatsAppReplyStore.current]),
 * never chosen again by name. A conversation gone, changed or without its reply action, an edited text, an expired or
 * already used confirmation: nothing is sent ([PhoneActionOutcome.REJECTED]: certainly not started) and the card offers
 * «Mandar por WhatsApp», the usual send with its own confirmation. A reply action that fails leaves the result
 * uncertain ([PhoneActionOutcome.UNCERTAIN]): it is never retried on its own.
 */
object WhatsAppReplyExecution {
  const val DIRECT = "Respuesta directa"
  const val WHATSAPP = "WhatsApp"
  const val MAX_DIRECT_CHARS = 2000

  /** The usual send to the same person with the same text. */
  fun fallback(command: PhoneCommand.Platform): PhoneCommand.Platform = command.copy(action = PlatformAction.MESSAGE_SEND)

  /**
   * Before the confirmation: the direct reply's card, or null when the usual WhatsApp send goes instead. The card shows
   * the conversation's title, and whether it is a group or WhatsApp Business, so the person sees which chat it is.
   * [bind] ties the confirmation to that conversation and text ([WhatsAppReplyBindings.bind]).
   */
  fun prepare(command: PhoneCommand.Platform, entry: WhatsAppReplyStore.Entry?,
    bind: (ReplyRecipient) -> Unit = {}): PhoneActionResult? {
    entry ?: return null
    // A direct reply gives no way to check that the whole text got there; the usual send checks WhatsApp's box.
    if (command.content.orEmpty().length > MAX_DIRECT_CHARS) return null
    bind(entry.recipient)
    return PhoneActionResult("$DIRECT a ${entry.recipient.shown()}:\n${command.content}", confirmation = command,
      outcome = PhoneActionOutcome.NEEDS_INPUT)
  }

  /**
   * Confirmed: [check] is the binding of this confirmation ([WhatsAppReplyBindings.consume]) and [lookup] finds its
   * conversation now. One attempt through its reply action ([attempt]); never a second one, never another chat.
   */
  fun confirm(command: PhoneCommand.Platform, check: WhatsAppReplyBindings.Check,
    lookup: (ReplyRecipient) -> WhatsAppReplyStore.Lookup,
    attempt: (ReplyHandle, String) -> Boolean = { reply, text -> reply.send(text) }): PhoneActionResult {
    val binding = when (check) {
      is WhatsAppReplyBindings.Check.Valid -> check.binding
      is WhatsAppReplyBindings.Check.Invalid -> return notSent(command, check.reason.detail)
    }
    val entry = when (val found = lookup(binding.recipient)) {
      is WhatsAppReplyStore.Lookup.Live -> found.entry
      WhatsAppReplyStore.Lookup.Gone -> return notSent(command, "la notificación de esa conversación ya no está")
      WhatsAppReplyStore.Lookup.Changed -> return notSent(command, "esa conversación cambió desde la confirmación")
    }
    return send(command, entry, attempt)
  }

  /** One attempt through [entry]'s reply action. */
  fun send(command: PhoneCommand.Platform, entry: WhatsAppReplyStore.Entry?,
    attempt: (ReplyHandle, String) -> Boolean = { reply, text -> reply.send(text) }): PhoneActionResult {
    val text = command.content.orEmpty()
    if (entry == null) return notSent(command, "la notificación de esa conversación ya no está")
    val sent = runCatching { attempt(entry.reply, text) }.getOrDefault(false)
    // The result is recorded in the history: it names the person as said, never the conversation's title.
    return if (sent) PhoneActionResult("$DIRECT entregada a WhatsApp para ${command.argument}. Revisá allí el resultado.",
      outcome = PhoneActionOutcome.HANDOFF)
    else PhoneActionResult("WhatsApp no aceptó la respuesta directa a ${command.argument}. Puede que haya salido o no: " +
      "revisá el chat antes de mandarla de nuevo.", outcome = PhoneActionOutcome.UNCERTAIN)
  }

  /** Certainly not started: nothing went to WhatsApp and no other chat was chosen. */
  private fun notSent(command: PhoneCommand.Platform, reason: String) = PhoneActionResult(
    "No envié la respuesta a ${command.argument}: $reason. No se eligió otro chat. Podés mandarla por WhatsApp " +
      "con una nueva confirmación.", outcome = PhoneActionOutcome.REJECTED)

  /** «Mandar por WhatsApp» on a direct reply not sent or uncertain: the usual send, confirmed again. */
  fun recovery(command: PhoneCommand, result: PhoneActionResult): InfoAction? =
    (command as? PhoneCommand.Platform)?.takeIf {
      it.action == PlatformAction.MESSAGE_REPLY &&
        (result.outcome == PhoneActionOutcome.UNCERTAIN || result.outcome == PhoneActionOutcome.REJECTED)
    }?.let { InfoAction.Run("Mandar por WhatsApp", fallback(it)) }
}

/**
 * «Responder WhatsApp desde Insto» in the Centro de salud (1.80.0), pure: whether a direct reply can be offered now and,
 * when not, why. Only counts and times: never a conversation's title, neither on screen nor in the exported report.
 */
object WhatsAppReplyHealth {
  enum class Reason(val text: String) {
    OFF("la función está apagada"),
    DISCONNECTED("el acceso a notificaciones no está conectado"),
    NOT_SYNCED("todavía no se revisaron las notificaciones activas"),
    EMPTY("no hay conversaciones de WhatsApp con respuesta disponible"),
  }

  /** Null when a direct reply is available now. */
  fun unavailable(enabled: Boolean, status: WhatsAppReplyStore.Status): Reason? = when {
    !enabled -> Reason.OFF
    !status.connected -> Reason.DISCONNECTED
    !status.synced -> Reason.NOT_SYNCED
    status.conversations == 0 -> Reason.EMPTY
    else -> null
  }

  internal fun code(enabled: Boolean, status: WhatsAppReplyStore.Status): HealthCode = when (unavailable(enabled, status)) {
    Reason.OFF -> HealthCode.DISABLED
    Reason.DISCONNECTED -> HealthCode.PROVIDER_DOWN
    Reason.NOT_SYNCED, Reason.EMPTY -> HealthCode.PREFLIGHT
    null -> HealthCode.VERIFIED
  }

  fun summary(enabled: Boolean, status: WhatsAppReplyStore.Status, now: Long): String {
    if (!enabled) return "Responder WhatsApp: apagado."
    val parts = mutableListOf(if (status.connected) "servicio conectado" else "servicio desconectado",
      "${status.conversations} " + if (status.conversations == 1) "conversación disponible" else "conversaciones disponibles")
    parts += status.lastReconciledAt?.let { "última revisión hace ${((now - it).coerceAtLeast(0) / 60_000L)} min" }
      ?: "sin revisión de notificaciones activas"
    parts += unavailable(enabled, status)?.let { "respuesta directa no disponible: ${it.text}" } ?: "respuesta directa disponible"
    return "Responder WhatsApp: " + parts.joinToString(" · ") + "."
  }
}
