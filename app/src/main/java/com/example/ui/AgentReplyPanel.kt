package com.example.ui

import android.app.Application
import android.app.KeyguardManager
import android.os.PowerManager
import com.example.phone.AgentIdentity
import com.example.phone.DotChat
import com.example.phone.DotLiveWait
import com.example.phone.DotReplies
import com.example.phone.DotRich
import com.example.phone.DotRichText
import com.example.phone.DotSlackInbox
import com.example.phone.InstinctAutonomySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 1.68.0: the Dot's answer on the panel's card, with the same components as the local answers. */
data class AgentReplyCard(
  val chatId: String,
  val name: String,
  val phase: Phase,
  /** The answers to my last request, in order; null while there are none (or with [hidden]). */
  val rich: DotRich? = null,
  val files: List<AgentReplyFile> = emptyList(),
  /** The phone is locked and the agent's content is not shown there: only «<nombre> respondió». */
  val hidden: Boolean = false,
  /** «Nuevo tema»: what comes next goes outside the thread. */
  val newTopic: Boolean = false,
  val rootTs: String? = null,
  /** The newest answer's `ts`, for «Abrir en Slack». */
  val lastTs: String? = null,
) {
  enum class Phase {
    /** «Esperando a <nombre>…». */
    WAITING,
    /** The answer, which grows if more messages come. */
    ANSWERED,
    /** «<nombre> todavía no contestó. Te queda en Inicio». */
    NOT_YET,
    /** Slack's restricted limit: no live wait, «Te aviso acá cuando conteste». */
    LATER,
  }

  /** The card's line when there is no answer to show. */
  val line: String get() = when (phase) {
    Phase.WAITING -> "Esperando a $name…"
    Phase.NOT_YET -> "$name todavía no contestó. Te queda en Inicio."
    Phase.LATER -> "Te aviso acá cuando conteste."
    Phase.ANSWERED -> if (hidden) "$name respondió." else ""
  }
}

/** «Adjunto: <nombre>» with «Abrir en Slack». */
data class AgentReplyFile(val name: String, val ts: String, val threadTs: String?)

/** «<nombre> respondió»: an answer that came while the person was doing something else; it opens the card. */
data class AgentReplyChip(val chatId: String, val label: String)

/**
 * 1.68.0: the Dot's answers on the panel and on Inicio's composer, kept out of [MainViewModel]. After a request of text
 * from the open panel ([opened]) the card says «Esperando a <nombre>…» and the chat is read live
 * ([DotLiveWait]: every 3 s, then 5 s, up to 75 s, stretched 20 s by each answer, 3 minutes at most) through the
 * inbox's own read ([DotSlackInbox.readLive]). Each answer grows the card and is read aloud as «Leer respuestas en
 * voz alta» says, queued after what is being read; then «Seguir escuchando» may reopen the microphone, and what the
 * person says or types under the card goes to the same thread ([threadTarget]). Closing the panel, starting another
 * request or locking the phone ends the live wait; the answer is collected later anyway ([DotReplies]).
 */
internal class AgentReplyPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val host: Host,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  interface Host {
    var state: FloatingAssistantState
    fun panelOpen(): Boolean
    /** Reads an answer of the agent aloud ([com.example.speech.AnswerKind.AGENT]); false when not now. */
    fun speak(text: String, onDone: () -> Unit): Boolean
    fun speaking(): Boolean
    /** The reading ended whole: «Seguir escuchando» may reopen the microphone. */
    fun afterSpoken()
    /** The person is writing, speaking or deciding something else: a new answer becomes a chip, not the card. */
    fun busy(): Boolean
  }

  private var active: String? = null
  private var startedAt = 0L
  private var live: Job? = null
  private val queue = ArrayDeque<String>()
  private var reading = false

  init {
    scope.launch { DotReplies.arrivals.collect { onArrival(it) } }
  }

  /** The card shows an answer of the Dot (not only «Esperando…»). */
  fun answerShown(): Boolean = host.state.agentReply?.let { it.phase == AgentReplyCard.Phase.ANSWERED } == true

  /** The conversation a typed or spoken request answers in its thread: the card is there and «Nuevo tema» is off. */
  fun threadTarget(): String? = host.state.agentReply?.takeIf { !it.newTopic && it.rootTs != null }?.chatId

  /** The thread's `ts` of [chatId], for the outbox. */
  fun threadTs(chatId: String): String? = DotReplies.chat(app, chatId)?.rootTs

  /** A request of text left the open panel ([session]): its wait starts. With [chatId], it answers in that thread. */
  suspend fun opened(outboxId: String, text: String, session: Long, chatId: String?) {
    withContext(Dispatchers.IO) { DotReplies.request(app, outboxId, text, session, chatId) }
    val id = chatId ?: outboxId
    active = id
    DotReplies.showing = id
    startedAt = clock()
    queue.clear()
    host.state = host.state.copy(agentChip = null)
    val restricted = withContext(Dispatchers.IO) { runCatching { DotSlackInbox.restricted(app) }.getOrDefault(false) }
    if (!DotLiveWait.available(restricted)) {
      // One read a minute: no live wait. The answer goes to Inicio, as a late one.
      DotReplies.showing = null
      render(AgentReplyCard.Phase.LATER)
      return
    }
    render(AgentReplyCard.Phase.WAITING)
    startLive(id)
  }

  private fun startLive(id: String) {
    live?.cancel()
    live = scope.launch {
      while (isActive) {
        val chat = withContext(Dispatchers.IO) { DotReplies.chat(app, id) } ?: break
        val wait = DotLiveWait.next(startedAt, answers(chat).size, clock()) ?: break
        delay(wait)
        if (active != id || !host.panelOpen() || !screenOn()) return@launch
        val root = withContext(Dispatchers.IO) { DotReplies.chat(app, id)?.rootTs }
        withContext(Dispatchers.IO) { runCatching { DotSlackInbox.readLive(app, root) } }
      }
      if (active != id) return@launch
      val chat = withContext(Dispatchers.IO) { DotReplies.chat(app, id) }
      // Time is up. Without an answer it stays for Inicio; with one, the card keeps it.
      if (chat == null || answers(chat).isEmpty()) DotReplies.showing = null
      render(AgentReplyCard.Phase.NOT_YET)
    }
  }

  private fun onArrival(arrival: DotReplies.Arrival) {
    if (arrival.chatId != active || host.state.agentReply == null) return
    if (host.busy()) {
      host.state = host.state.copy(agentChip = AgentReplyChip(arrival.chatId, "${AgentIdentity.current} respondió"))
      return
    }
    render(null)
    if (!arrival.edited) enqueue(arrival)
    scope.launch(Dispatchers.IO) { DotReplies.seen(app, arrival.chatId) }
  }

  /** The chip «<nombre> respondió»: the card shows that conversation. */
  fun openChip() {
    val chip = host.state.agentChip ?: return
    active = chip.chatId
    DotReplies.showing = chip.chatId
    host.state = host.state.copy(agentChip = null)
    render(AgentReplyCard.Phase.NOT_YET)
    scope.launch(Dispatchers.IO) { DotReplies.seen(app, chip.chatId) }
  }

  /** «Nuevo tema»: the next request goes outside the thread. */
  fun toggleNewTopic() {
    val card = host.state.agentReply ?: return
    host.state = host.state.copy(agentReply = card.copy(newTopic = !card.newTopic))
  }

  /** The panel paused (closed for now, locked): the live wait ends; the card is rebuilt from what is kept on return. */
  fun paused() {
    live?.cancel()
    live = null
    if (DotReplies.showing == active) DotReplies.showing = null
    queue.clear()
  }

  /** Back to the panel: the card shows what came meanwhile. */
  fun resumed() {
    val id = active ?: return
    if (host.state.agentReply == null) return
    DotReplies.showing = id
    render(AgentReplyCard.Phase.NOT_YET)
  }

  /** Closed, or another request started: the wait and the card go. Answers are still collected for Inicio. */
  fun closed() {
    paused()
    active = null
    if (host.state.agentReply != null || host.state.agentChip != null) host.state = host.state.copy(agentReply = null, agentChip = null)
  }

  private data class Rendered(val chat: DotChat, val hidden: Boolean, val rich: DotRich?, val name: String)

  /** The answers to my last request in [chat]. */
  private fun answers(chat: DotChat) = chat.lines.takeLastWhile { !it.mine }

  /** The card from what is kept: the answers to my last request, or [fallback] while there are none. */
  private fun render(fallback: AgentReplyCard.Phase?) {
    val id = active ?: return
    scope.launch {
      val read = withContext(Dispatchers.IO) {
        val chat = DotReplies.chat(app, id) ?: return@withContext null
        val names = DotReplies.localNames(app)
        Rendered(chat, locked() && !InstinctAutonomySettings(app).showQuestionsOnLockScreen(),
          merge(answers(chat).mapNotNull { DotRichText.of(it.text, names) }), AgentIdentity.name(app))
      }
      if (active != id || read == null) return@launch
      val (chat, hidden, rich, name) = read
      val current = host.state.agentReply
      val lines = answers(chat)
      val phase = when {
        lines.isNotEmpty() -> AgentReplyCard.Phase.ANSWERED
        fallback != null -> fallback
        else -> current?.takeIf { it.chatId == id }?.phase ?: AgentReplyCard.Phase.WAITING
      }
      val files = lines.flatMap { line -> line.files.map { AgentReplyFile(it, line.ts.orEmpty(), chat.rootTs.takeIf { line.inThread }) } }
      host.state = host.state.copy(agentReply = AgentReplyCard(id, name, phase, rich.takeIf { !hidden }, if (hidden) emptyList() else files,
        hidden = hidden && lines.isNotEmpty(), newTopic = current?.takeIf { it.chatId == id }?.newTopic ?: false,
        rootTs = chat.rootTs, lastTs = lines.lastOrNull()?.ts))
    }
  }

  private fun enqueue(arrival: DotReplies.Arrival) {
    scope.launch {
      val text = withContext(Dispatchers.IO) {
        DotReplies.chat(app, arrival.chatId)?.dotLines?.firstOrNull { it.ts == arrival.ts }?.text
          ?.let { DotRichText.of(it, DotReplies.localNames(app)) }?.let(DotRichText::speech)
      } ?: return@launch
      queue.addLast(text)
      next()
    }
  }

  /** The next queued answer, once nothing is being read. */
  private fun next() {
    if (reading || host.speaking()) return
    val text = queue.removeFirstOrNull() ?: return
    reading = true
    val started = host.speak(text) {
      reading = false
      if (queue.isEmpty()) host.afterSpoken() else next()
    }
    if (!started) { reading = false; queue.clear() }
  }

  private fun screenOn(): Boolean = runCatching { app.getSystemService(PowerManager::class.java)?.isInteractive != false }.getOrDefault(true)

  private fun locked(): Boolean = runCatching {
    app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
  }.getOrDefault(false)

  companion object {
    /** Several messages of the Dot as one card: each with its «También» at its end, a blank line between them. */
    fun merge(parts: List<DotRich>): DotRich? {
      if (parts.isEmpty()) return null
      val blocks = ArrayList<DotRich.Block>()
      parts.forEachIndexed { i, part ->
        if (i > 0) blocks += DotRich.Block.Text(emptyList())
        blocks += part.blocks
      }
      return DotRich(blocks)
    }
  }
}
