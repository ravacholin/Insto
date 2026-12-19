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
 *
 * An accepted click is not a sent query. After the send (or a query that left by itself) a passive check looks at
 * ChatGPT for up to [VERIFY_MS] ([Observation]): it only reads the screen, never writes, clicks or taps, so it can never
 * send a second time. What it sees goes only to the counters and the trace: the visible state stays «Derivada».
 */
internal class ChatGptHandoffDriver(
  private val screen: ChatGptScreen,
  private val scheduler: HandoffScheduler,
  private val report: (Event, latencyMs: Long?) -> Unit = ChatGptSendDiagnostics::record,
  /**
   * How it went and the screen's structure, never a text ([ChatGptTrace]). Called at the end of the attempt and again,
   * with the same [ChatGptTrace.id], when the passive check (or a late gesture result) adds what it saw.
   */
  private val trace: (ChatGptTrace) -> Unit = {},
  /** What the passive check saw after a send, for the local counters ([ChatGptSendDiagnostics.observed]). */
  private val observed: (Observation) -> Unit = ChatGptSendDiagnostics::observed,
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

  /** What the passive check after a send saw on ChatGPT's screen. Evidence for the diagnosis, never a delivery state. */
  enum class Observation {
    /** A new copy of the query appeared in the conversation: it went out. */
    IN_CONVERSATION,
    /** The box emptied, but no new copy of the query was seen in the conversation in time. */
    BOX_EMPTIED,
    /** The query was still in the box when the check ended. */
    STILL_IN_BOX,
    /** ChatGPT left the screen before anything could be seen. */
    NOT_VISIBLE,
    /** Another request or the service stopping cut the check short. */
    INTERRUPTED,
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
    /** Technical id of the attempt, random, for the history: never derived from the query. */
    val id: String = java.util.UUID.randomUUID().toString().take(8)
    /** Stages (monotonic times, null: not reached). */
    var sendFoundAt: Long? = null
    var clickAt: Long? = null
    var clickAccepted: Boolean? = null
    var gestureAt: Long? = null
    var gestureCompleted: Boolean? = null
    var gestureDoneAt: Long? = null
    var observation: Observation? = null
    var observedAt: Long? = null
    var event: Event? = null
    var endedAt: Long = 0L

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

  /**
   * The passive check after a send: reads ChatGPT's screen a few times, never acts on it. One at a time; a new
   * request or [stop] ends it ([Observation.INTERRUPTED]).
   */
  private inner class Verification(val of: Attempt, val baseline: Int) : Runnable {
    val until = scheduler.now() + VERIFY_MS
    var nextAt = Long.MAX_VALUE
    var sawBox = false
    var emptied = false
    var missingSince: Long? = null

    override fun run() {
      if (verifying !== this) return
      nextAt = Long.MAX_VALUE
      val now = scheduler.now()
      val found = look(now)
      when {
        found != null -> finishVerification(this, found)
        now >= until -> finishVerification(this, when {
          emptied -> Observation.BOX_EMPTIED
          sawBox -> Observation.STILL_IN_BOX
          else -> Observation.NOT_VISIBLE
        })
        else -> { nextAt = now + VERIFY_POLL_MS; scheduler.post(VERIFY_POLL_MS, this) }
      }
    }

    /** Only reads: no write, click or tap is reachable from here. */
    private fun look(now: Long): Observation? {
      val window = screen.open(textLimit(of.pending)) ?: run {
        val since = missingSince ?: now.also { missingSince = it }
        return if (!sawBox && !emptied && now - since >= LEFT_MS) Observation.NOT_VISIBLE else null
      }
      missingSince = null
      window.use {
        val inspection = ChatGptComposer.inspect(window.nodes, of.pending.text)
        if (inspection.copies > baseline) return Observation.IN_CONVERSATION
        when {
          inspection.composer == null || inspection.text == ChatGptComposer.Text.EMPTY -> emptied = true
          inspection.text == ChatGptComposer.Text.MATCHES -> sawBox = true
          else -> emptied = true
        }
      }
      return null
    }
  }

  private var verifying: Verification? = null

  /** Starts handoff [id] (the current one), replacing any earlier attempt: it can no longer act. */
  fun start(id: Long) {
    attempt?.let { scheduler.cancel(it) }
    attempt = null
    verifying?.let { finishVerification(it, Observation.INTERRUPTED) }
    val pending = ChatGptHandoff.pending?.takeIf { it.id == id } ?: return
    val fresh = Attempt(pending)
    attempt = fresh
    // The first look right away: ChatGPT may already be on screen, and its conversation is the reference.
    schedule(fresh, 0L)
  }

  /** ChatGPT changed its window: look sooner than the next scheduled look, never later. */
  fun kick() {
    verifying?.let { check ->
      val due = scheduler.now() + EVENT_MS
      if (check.nextAt > due) { scheduler.cancel(check); check.nextAt = due; scheduler.post(EVENT_MS, check) }
    }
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
    verifying?.let { finishVerification(it, Observation.INTERRUPTED) }
    val current = attempt
    if (current != null) {
      scheduler.cancel(current)
      ChatGptHandoff.end(current.pending.id)
      attempt = null
    } else {
      ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) }
    }
  }

  /** Whether an attempt is in progress (tests). The passive check after a send is not one: it can no longer act. */
  internal val active: Boolean get() = attempt != null

  /** Whether the passive check after a send is still looking (tests). */
  internal val verifyingNow: Boolean get() = verifying != null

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

  private fun done(current: Attempt, event: Event, latency: Long?, baseline: Int? = null) {
    report(event, latency)
    current.event = event
    current.endedAt = scheduler.now()
    emit(current)
    // Something may have gone out: look, only look, whether it shows in the conversation.
    if (event in MAY_HAVE_SENT) {
      val check = Verification(current, baseline ?: current.baseline ?: 0)
      verifying = check
      check.nextAt = scheduler.now() + VERIFY_POLL_MS
      scheduler.post(VERIFY_POLL_MS, check)
    }
  }

  private fun finishVerification(check: Verification, observation: Observation) {
    scheduler.cancel(check)
    if (verifying === check) verifying = null
    if (check.of.observation != null) return
    check.of.observation = observation
    check.of.observedAt = scheduler.now()
    runCatching { observed(observation) }
    emit(check.of)
  }

  private fun emit(current: Attempt) {
    val event = current.event ?: return
    val pending = current.pending
    fun since(at: Long?) = at?.let { it - pending.armedAt }
    runCatching {
      trace(ChatGptTrace(event, pending.requiresImage, pending.autoSend, since(current.windowAt), since(current.seenAt),
        since(current.matchedAt), current.endedAt - pending.armedAt, current.writes, current.positional != null,
        ChatGptComposer.describe(current.lastNodes, pending.text), current.looksWithWindow, current.looksWithout,
        current.lastMiss, current.lastStats, id = current.id, sendFoundMs = since(current.sendFoundAt),
        clickMs = since(current.clickAt), clickAccepted = current.clickAccepted, gestureMs = since(current.gestureAt),
        gestureCompleted = current.gestureCompleted, gestureDoneMs = since(current.gestureDoneAt),
        observation = current.observation, observedMs = since(current.observedAt)))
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
          if (current.sendFoundAt == null) current.sendFoundAt = now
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
    current.clickAt = scheduler.now()
    val accepted = window.click(send)
    current.clickAccepted = accepted
    if (accepted) { done(current, Event.CLICKED, latency, baseline); return }
    val again = screen.open(textLimit(pending))
    if (again == null) { done(current, Event.CLICK_FAILED, null, baseline); return }
    again.use {
      current.lastNodes = again.nodes
      val inspection = ChatGptComposer.inspect(again.nodes, pending.text)
      // The query already left the box: the click did more than it said. No tap.
      if (inspection.composer != null && (inspection.text == ChatGptComposer.Text.EMPTY || inspection.copies > baseline)) {
        done(current, Event.ALREADY_SENT, latency, baseline); return
      }
      val button = inspection.send
      if (button == null || !inspection.readyToSend(pending.requiresImage)) {
        done(current, Event.CLICK_FAILED, null, baseline); return
      }
      current.gestureAt = scheduler.now()
      val dispatched = screen.tap(again.nodes[button].bounds) { completed ->
        // Late: the attempt is over whatever this says; only counted and added to its trace.
        current.gestureCompleted = completed
        current.gestureDoneAt = scheduler.now()
        if (!completed) report(Event.GESTURE_CANCELLED, null)
        emit(current)
      }
      if (!dispatched) current.gestureAt = null
      done(current, if (dispatched) Event.GESTURE else Event.CLICK_FAILED, if (dispatched) latency else null, baseline)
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
    /** How long the passive check after a send looks for the query in the conversation, and how often. */
    const val VERIFY_MS = 4_000L
    const val VERIFY_POLL_MS = 250L
    /** Outcomes after which the query may have left: only these get the passive check. */
    val MAY_HAVE_SENT = setOf(Event.CLICKED, Event.GESTURE, Event.ALREADY_SENT, Event.CLICK_FAILED)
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
  /** Random technical id of the attempt (the same in its later updates); never derived from the query. */
  val id: String = "",
  /** Stages from the launch: Send found enabled, the click (and whether Android accepted it), the alternative tap. */
  val sendFoundMs: Long? = null,
  val clickMs: Long? = null,
  val clickAccepted: Boolean? = null,
  val gestureMs: Long? = null,
  /** Android's late answer to the tap: completed or cancelled (null: none yet). */
  val gestureCompleted: Boolean? = null,
  val gestureDoneMs: Long? = null,
  /** What the passive check after the send saw (null: not checked, or still looking). */
  val observation: ChatGptHandoffDriver.Observation? = null,
  val observedMs: Long? = null,
)

/** The driver's [ChatGptHandoffDriver.Event]s as local counters ([LocalCounters]): counts and a latency sum, no text. */
internal object ChatGptSendDiagnostics {
  fun record(event: ChatGptHandoffDriver.Event, latencyMs: Long?) {
    LocalCounters.add(key(event))
    if (latencyMs != null && latencyMs >= 0) LocalCounters.add(LocalCounters.Key.CHATGPT_SEND_LATENCY_MS, latencyMs)
  }

  /** What the passive check saw after a send: counts only. */
  fun observed(observation: ChatGptHandoffDriver.Observation) = LocalCounters.add(when (observation) {
    ChatGptHandoffDriver.Observation.IN_CONVERSATION -> LocalCounters.Key.CHATGPT_SEND_OBSERVED
    ChatGptHandoffDriver.Observation.BOX_EMPTIED -> LocalCounters.Key.CHATGPT_SEND_BOX_EMPTIED
    ChatGptHandoffDriver.Observation.STILL_IN_BOX -> LocalCounters.Key.CHATGPT_SEND_STILL_IN_BOX
    ChatGptHandoffDriver.Observation.NOT_VISIBLE, ChatGptHandoffDriver.Observation.INTERRUPTED ->
      LocalCounters.Key.CHATGPT_SEND_UNOBSERVED
  })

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
