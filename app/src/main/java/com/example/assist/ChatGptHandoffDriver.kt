package com.example.assist

import com.example.phone.LocalCounters

/**
 * Finishes a ChatGPT handoff ([ChatGptHandoff]) from Insto's accessibility service: once ChatGPT's composer is on
 * screen it writes the query if ChatGPT ignored EXTRA_TEXT, and with the automatic send on it sends it, so the person
 * never has to touch Send (docs/ENRUTAMIENTO-SEMANTICO.md «Envío automático en ChatGPT»).
 *
 * Send, in order: the button's own ACTION_CLICK; only when Android answers that click with an explicit failure, a new
 * look that still shows the query in the box and the same Send, and one tap at that button's current center. Never a
 * fixed coordinate, never a tap after an accepted click, never a tap once the query left the box.
 *
 * Once per handoff: the handoff is claimed ([ChatGptHandoff.end]) before the click, so no later look, event or callback
 * can act again, and an older attempt can never touch a newer request. Waiting is one scheduled look at a time, polled
 * at a short interval, brought forward (never pushed back) by ChatGPT's events, and bounded by the handoff's monotonic
 * deadline: a stream of events cannot starve it.
 *
 * Fail towards the person: whatever cannot be verified (another draft in the box, no Send, ChatGPT gone, the deadline)
 * ends the attempt quietly with the query left in ChatGPT to send by hand. Nothing of the screen or the query is
 * logged; [report] gets only what happened ([Event]).
 */
internal class ChatGptHandoffDriver(
  private val screen: ChatGptScreen,
  private val scheduler: HandoffScheduler,
  private val report: (Event, latencyMs: Long?) -> Unit = ChatGptSendDiagnostics::record,
  /** Once per attempt, at its end: how it went and the screen's structure, never a text ([ChatGptTrace]). */
  private val trace: (ChatGptTrace) -> Unit = {},
) {
  /** What happened, for the local counters: never shown as a delivery state, never with content. */
  enum class Event {
    /** Sent with the button's own click. */
    CLICKED,
    /** The click was refused; sent with one tap at the button's current center. */
    GESTURE,
    /** The click was refused and the tap could not be made (Android refused it, or the screen no longer matched). */
    CLICK_FAILED,
    /** Android cancelled the alternative tap after dispatching it (reported late, changes nothing). */
    GESTURE_CANCELLED,
    /** The query left the box without Insto's click (ChatGPT sent the share itself, or the person did). */
    ALREADY_SENT,
    /** Automatic send off: the query was left in the box. */
    PREPARED,
    /** The box held another text: never overwritten, never sent. */
    OTHER_TEXT,
    /** Writing the query in the box failed twice. */
    WRITE_FAILED,
    /** The person touched ChatGPT or left it: theirs now. */
    TAKEN_OVER,
    /** The deadline came while ChatGPT was not on screen (or the screen was locked). */
    NO_WINDOW,
    /** The deadline came without a composer to work with. */
    NO_COMPOSER,
    /** The deadline came with the query in the box but no enabled Send (or the image not yet in the composer). */
    NO_SEND,
  }

  private inner class Attempt(val pending: ChatGptHandoff.Pending) : Runnable {
    var nextAt = Long.MAX_VALUE
    var running = false
    /** Copies of the query in the conversation at the first look: an identical older question is not a delivery. */
    var baseline: Int? = null
    /** When a composer was first seen, and last seen (null: not yet). Monotonic times. */
    var seenAt: Long? = null
    var lastSeenAt = 0L
    var emptySince: Long? = null
    var writes = 0
    var writtenAt = 0L
    var matchedAt: Long? = null
    var otherSince: Long? = null
    /** Events Insto's own write may cause are not the person's touch until then. */
    var ownActionUntil = 0L
    var waiting: Event = Event.NO_WINDOW
    /** A Send found only by its place must be in the same place in two looks in a row before it is clicked. */
    var positional: UiNode.Box? = null
    var windowAt: Long? = null
    /** The last look of ChatGPT's window, detached, for the trace at the end. */
    var lastNodes: List<UiNode> = emptyList()
    /** How many looks found ChatGPT's window, and why the last one that did not. */
    var looksWithWindow = 0
    var looksWithout = 0
    var lastMiss: String? = null
    var lastStats: String? = null

    override fun run() {
      if (attempt !== this) return
      nextAt = Long.MAX_VALUE
      if (ChatGptHandoff.pending?.id != pending.id) { clear(this); return }
      running = true
      val next = try { step(this) } finally { running = false }
      if (attempt !== this) return
      if (next == null) clear(this) else schedule(this, next)
    }
  }

  private var attempt: Attempt? = null

  /** Starts handoff [id] (the current one), replacing any earlier attempt: it can no longer act. */
  fun start(id: Long) {
    attempt?.let { scheduler.cancel(it) }
    attempt = null
    val pending = ChatGptHandoff.pending?.takeIf { it.id == id } ?: return
    val fresh = Attempt(pending)
    attempt = fresh
    // The first look right away: ChatGPT may already be on screen, and its conversation is the reference.
    schedule(fresh, 0L)
  }

  /** ChatGPT changed its window: look sooner than the next scheduled look, never later. */
  fun kick() {
    val current = attempt ?: return
    if (current.running) return
    val due = scheduler.now() + EVENT_MS
    if (current.nextAt <= due) return
    scheduler.cancel(current)
    schedule(current, EVENT_MS)
  }

  /** The person touched ChatGPT while Insto waited: it is theirs now. Insto's own write is not such a touch. */
  fun tookOver() {
    val current = attempt ?: return
    if (scheduler.now() < current.ownActionUntil) return
    end(current, Event.TAKEN_OVER)
  }

  /** The service is going away (or interrupted): nothing stays scheduled, and the handoff ends. */
  fun stop() {
    val current = attempt
    if (current != null) {
      scheduler.cancel(current)
      ChatGptHandoff.end(current.pending.id)
      attempt = null
    } else {
      ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) }
    }
  }

  /** Whether an attempt is in progress (tests). */
  internal val active: Boolean get() = attempt != null

  private fun schedule(current: Attempt, delayMs: Long) {
    current.nextAt = scheduler.now() + delayMs
    scheduler.post(delayMs, current)
  }

  private fun clear(current: Attempt) {
    scheduler.cancel(current)
    if (attempt === current) attempt = null
  }

  /** Ends the attempt without sending; counted only if this attempt still held the handoff. */
  private fun end(current: Attempt, event: Event) {
    clear(current)
    if (ChatGptHandoff.end(current.pending.id)) done(current, event, null)
  }

  private fun done(current: Attempt, event: Event, latency: Long?) {
    report(event, latency)
    val pending = current.pending
    fun since(at: Long?) = at?.let { it - pending.armedAt }
    runCatching {
      trace(ChatGptTrace(event, pending.requiresImage, pending.autoSend, since(current.windowAt), since(current.seenAt),
        since(current.matchedAt), scheduler.now() - pending.armedAt, current.writes, current.positional != null,
        ChatGptComposer.describe(current.lastNodes, pending.text), current.looksWithWindow, current.looksWithout,
        current.lastMiss, current.lastStats))
    }
  }

  /** One look. Returns the delay of the next one, or null when the attempt is over. */
  private fun step(current: Attempt): Long? {
    val pending = current.pending
    val now = scheduler.now()
    if (now >= pending.deadline) { end(current, current.waiting); return null }
    val window = screen.open(textLimit(pending)) ?: run {
      // ChatGPT was there and is gone: the person went elsewhere. While it starts, only the deadline ends the wait.
      current.looksWithout++
      screen.lastMiss?.let { current.lastMiss = it }
      if (current.seenAt != null && now - current.lastSeenAt >= LEFT_MS) { end(current, Event.TAKEN_OVER); return null }
      if (current.seenAt == null) current.waiting = Event.NO_WINDOW
      return POLL_STARTING_MS
    }
    if (current.windowAt == null) current.windowAt = now
    current.looksWithWindow++
    window.use {
      current.lastNodes = window.nodes
      current.lastStats = window.stats
      val inspection = ChatGptComposer.inspect(window.nodes, pending.text)
      val composer = inspection.composer ?: run {
        current.waiting = Event.NO_COMPOSER
        return POLL_MS
      }
      if (current.seenAt == null) current.seenAt = now
      current.lastSeenAt = now
      val baseline = current.baseline ?: inspection.copies.also { current.baseline = it }
      val newCopy = inspection.copies > baseline
      when (inspection.text) {
        ChatGptComposer.Text.OTHER -> {
          // A draft of the person's, or ChatGPT still replacing what it restored: a moment, then theirs.
          val since = current.otherSince ?: now.also { current.otherSince = it }
          if (now - since >= OTHER_GRACE_MS) { end(current, Event.OTHER_TEXT); return null }
          return POLL_MS
        }
        ChatGptComposer.Text.EMPTY -> {
          current.otherSince = null
          // Matched before and empty now, or a new copy in the conversation: it went out. Never written again.
          if (current.matchedAt != null || newCopy) { end(current, Event.ALREADY_SENT); return null }
          val emptySince = current.emptySince ?: now.also { current.emptySince = it }
          if (current.writes == 0) {
            // A moment for EXTRA_TEXT to land, so the query is never in the box twice.
            if (now - emptySince < SETTLE_MS) return POLL_FAST_MS
          } else if (now - current.writtenAt < WRITE_SETTLE_MS) {
            return POLL_FAST_MS
          } else if (current.writes >= MAX_WRITES) {
            end(current, Event.WRITE_FAILED); return null
          }
          current.writes++
          current.writtenAt = now
          current.ownActionUntil = now + OWN_ACTION_MS
          if (!window.setText(composer, pending.text)) {
            // An explicit refusal: one more try on the next look, which inspects the box again first.
            if (current.writes >= MAX_WRITES) { end(current, Event.WRITE_FAILED); return null }
            current.writtenAt = now - WRITE_SETTLE_MS
          }
          return POLL_FAST_MS
        }
        ChatGptComposer.Text.MATCHES -> {
          current.otherSince = null
          if (current.matchedAt == null) current.matchedAt = now
          if (!pending.autoSend) { end(current, Event.PREPARED); return null }
          val send = inspection.send
          if (send == null || !inspection.readyToSend(pending.requiresImage)) {
            current.waiting = Event.NO_SEND
            current.positional = null
            return POLL_FAST_MS
          }
          if (inspection.sendByPosition) {
            val place = window.nodes[send].bounds
            if (current.positional != place) { current.positional = place; return POLL_FAST_MS }
          } else {
            current.positional = null
          }
          send(current, window, send, baseline)
          return null
        }
      }
    }
  }

  /** The send, once: claimed first, then the click, then (only after an explicit refusal) the verified tap. */
  private fun send(current: Attempt, window: ChatGptScreen.Window, send: Int, baseline: Int) {
    val pending = current.pending
    clear(current)
    if (!ChatGptHandoff.end(pending.id)) return
    val latency = scheduler.now() - pending.armedAt
    if (window.click(send)) { done(current, Event.CLICKED, latency); return }
    val again = screen.open(textLimit(pending))
    if (again == null) { done(current, Event.CLICK_FAILED, null); return }
    again.use {
      current.lastNodes = again.nodes
      val inspection = ChatGptComposer.inspect(again.nodes, pending.text)
      // The query already left the box: the click did more than it said. No tap.
      if (inspection.composer != null && (inspection.text == ChatGptComposer.Text.EMPTY || inspection.copies > baseline)) {
        done(current, Event.ALREADY_SENT, latency); return
      }
      val button = inspection.send
      if (button == null || !inspection.readyToSend(pending.requiresImage)) { done(current, Event.CLICK_FAILED, null); return }
      val dispatched = screen.tap(again.nodes[button].bounds) { completed ->
        // Late: the attempt is over whatever this says; only counted.
        if (!completed) report(Event.GESTURE_CANCELLED, null)
      }
      done(current, if (dispatched) Event.GESTURE else Event.CLICK_FAILED, if (dispatched) latency else null)
    }
  }

  /** Conversation texts are compared whole only as far as the query needs; the box is always read whole. */
  private fun textLimit(pending: ChatGptHandoff.Pending): Int =
    maxOf(AccessibilityUiTree.TEXT_LIMIT, pending.text.length + TEXT_MARGIN)

  internal companion object {
    /** ChatGPT not on screen yet (starting): its window events bring the look forward anyway. */
    const val POLL_STARTING_MS = 200L
    const val POLL_MS = 150L
    /** The box is there and Insto waits for a short change (EXTRA_TEXT, its own write, Send enabling). */
    const val POLL_FAST_MS = 80L
    const val EVENT_MS = 40L
    /** How long an empty box waits for EXTRA_TEXT before Insto writes the query. */
    const val SETTLE_MS = 700L
    /** How long Insto's write has to show in the box before it counts as not taken. */
    const val WRITE_SETTLE_MS = 600L
    const val MAX_WRITES = 2
    const val OTHER_GRACE_MS = 1_500L
    const val LEFT_MS = 1_500L
    const val OWN_ACTION_MS = 400L
    const val TEXT_MARGIN = 16
  }
}

/**
 * How one attempt went, for the person's own diagnosis ([ChatGptTraceStore]): the outcome, the times from the launch
 * (ChatGPT's window, its composer, the query in the box, the end), the writes, whether Send was found by its place, and
 * [ChatGptComposer.describe]'s structure of the last look. Never the query, the conversation or an image.
 */
internal data class ChatGptTrace(
  val event: ChatGptHandoffDriver.Event,
  val image: Boolean,
  val autoSend: Boolean,
  val windowMs: Long?,
  val composerMs: Long?,
  val matchedMs: Long?,
  val endMs: Long,
  val writes: Int,
  val sendByPosition: Boolean,
  val screen: List<String>,
  val looksWithWindow: Int = 0,
  val looksWithout: Int = 0,
  /** [ChatGptScreen.lastMiss] of the last look without ChatGPT's window. */
  val lastMiss: String? = null,
  /** [ChatGptScreen.Window.stats] of the last look of ChatGPT's window. */
  val readStats: String? = null,
)

/** The driver's [ChatGptHandoffDriver.Event]s as local counters ([LocalCounters]): counts and a latency sum, no text. */
internal object ChatGptSendDiagnostics {
  fun record(event: ChatGptHandoffDriver.Event, latencyMs: Long?) {
    LocalCounters.add(key(event))
    if (latencyMs != null && latencyMs >= 0) LocalCounters.add(LocalCounters.Key.CHATGPT_SEND_LATENCY_MS, latencyMs)
  }

  /** The service was not connected when ChatGPT opened: the query stays in ChatGPT for the person. */
  fun serviceOff() = LocalCounters.add(LocalCounters.Key.CHATGPT_ASSIST_SERVICE_OFF)

  private fun key(event: ChatGptHandoffDriver.Event): LocalCounters.Key = when (event) {
    ChatGptHandoffDriver.Event.CLICKED -> LocalCounters.Key.CHATGPT_SEND_CLICKED
    ChatGptHandoffDriver.Event.GESTURE -> LocalCounters.Key.CHATGPT_SEND_GESTURE
    ChatGptHandoffDriver.Event.CLICK_FAILED -> LocalCounters.Key.CHATGPT_SEND_CLICK_FAILED
    ChatGptHandoffDriver.Event.GESTURE_CANCELLED -> LocalCounters.Key.CHATGPT_SEND_GESTURE_CANCELLED
    ChatGptHandoffDriver.Event.ALREADY_SENT -> LocalCounters.Key.CHATGPT_ASSIST_ALREADY_SENT
    ChatGptHandoffDriver.Event.PREPARED -> LocalCounters.Key.CHATGPT_ASSIST_PREPARED
    ChatGptHandoffDriver.Event.OTHER_TEXT -> LocalCounters.Key.CHATGPT_ASSIST_OTHER_TEXT
    ChatGptHandoffDriver.Event.WRITE_FAILED -> LocalCounters.Key.CHATGPT_ASSIST_WRITE_FAILED
    ChatGptHandoffDriver.Event.TAKEN_OVER -> LocalCounters.Key.CHATGPT_ASSIST_TAKEN_OVER
    ChatGptHandoffDriver.Event.NO_WINDOW -> LocalCounters.Key.CHATGPT_ASSIST_NO_WINDOW
    ChatGptHandoffDriver.Event.NO_COMPOSER -> LocalCounters.Key.CHATGPT_ASSIST_NO_COMPOSER
    ChatGptHandoffDriver.Event.NO_SEND -> LocalCounters.Key.CHATGPT_ASSIST_NO_SEND
  }
}
