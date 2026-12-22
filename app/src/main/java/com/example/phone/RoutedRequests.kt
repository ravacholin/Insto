package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** ChatGPT records the Android handoff. The agent's delivery and response come from [DotRequestTracker]. */
enum class RouteState(val label: String) {
  ASKING("Pendiente de elección"),
  HANDED_OFF("Derivada"),
  QUEUED("En cola"),
  DELIVERED("Entregado"),
  ANSWERED("Respuesta detectada"),
  UNCERTAIN("Entrega incierta"),
  FAILED("No se entregó"),
  CANCELLED("Cancelado");

  /**
   * Whether it may already be at its destination: moving it elsewhere is a second delivery the person confirms, never a
   * silent resend. [HANDED_OFF] counts because Insto has already handed off the query.
   */
  val mayHaveArrived: Boolean get() = this in setOf(HANDED_OFF, QUEUED, DELIVERED, ANSWERED, UNCERTAIN)

  /**
   * Whether evidence about the same attempt may move this state to [next] (1.85.0). Not a ladder: ChatGPT and the agent
   * take different paths. What is confirmed never goes back to a guess ([DELIVERED] only to [ANSWERED]); an
   * [UNCERTAIN] delivery may be resolved by later evidence; [ANSWERED] and [CANCELLED] end the attempt. A new attempt
   * ([RoutedRequests.reattempt]) is not a transition: it starts over.
   */
  fun canMoveTo(next: RouteState): Boolean = next == this || next in when (this) {
    ASKING -> setOf(QUEUED, HANDED_OFF, DELIVERED, UNCERTAIN, FAILED, CANCELLED)
    // The panel's wait for the agent: queued, then Slack's answer; a definite refusal sends the card back.
    QUEUED -> setOf(HANDED_OFF, DELIVERED, ANSWERED, UNCERTAIN, FAILED, ASKING)
    UNCERTAIN -> setOf(DELIVERED, ANSWERED)
    DELIVERED -> setOf(ANSWERED)
    FAILED -> setOf(ASKING, CANCELLED)
    HANDED_OFF, ANSWERED, CANCELLED -> emptySet()
  }

  internal fun appliesTo(destination: Destination?): Boolean = when (this) {
    HANDED_OFF -> destination == Destination.CHATGPT
    DELIVERED, ANSWERED, UNCERTAIN -> destination != Destination.CHATGPT
    else -> true
  }
}

/** A routed request and its attempt (1.85.0): what each delivery report names, so it moves only its own attempt. */
data class RouteRef(val id: String, val attempt: Int = 0)

/**
 * One request routed outside the phone (1.85.0: the request and its preview apart).
 *
 * - [preview]: what the activity and the panel show, at most [RoutedRequests.MAX_TEXT] characters; [truncated] says it
 *   is only the start. Never resent as if it were the request.
 * - [original]: the person's whole request, kept on the phone only (no backup, never logged nor sent to a provider by
 *   this record) for «repetí el último pedido», a correction of the destination or a continuation, and only for
 *   [RoutedRequests.ORIGINAL_MILLIS]; null once gone (or when it was longer than [RoutedRequests.MAX_ORIGINAL]). Then a
 *   resend asks the person to write it again: [complete] is false.
 * - [sharedContext]: the request came with a shared text that went with it; that text is never kept here, so a resend
 *   carries the request alone and says so.
 * - [attempt]: which delivery attempt the state belongs to; a report about an older attempt is ignored.
 *
 * [why] is the short explanation of the destination, never a model's text. [parentId]: a continuation or an edit of
 * that request. [failure]: what went wrong, or why it ended (a cancelled card says how).
 */
data class RoutedRequest(
  val id: String,
  val preview: String,
  val destination: Destination?,
  val basis: DestinationBasis,
  val createdAt: Long,
  val state: RouteState,
  val updatedAt: Long = createdAt,
  val why: String? = null,
  val dotRequestId: String? = null,
  val parentId: String? = null,
  val failure: String? = null,
  val original: String? = preview,
  val truncated: Boolean = false,
  val sharedContext: Boolean = false,
  val attempt: Int = 0,
) {
  /** Whether the whole request is still here, so it can be sent again exactly as it was. */
  val complete: Boolean get() = original != null

  /** The preview as shown: «…» when it is only the start, so it is never taken for the whole request. */
  val shown: String get() = if (truncated) preview.trimEnd() + "…" else preview

  val stateLabel: String get() =
    if (destination == Destination.CHATGPT && state == RouteState.FAILED) "Error" else state.label

  fun json(): JSONObject = JSONObject().put("id", id).put("text", preview).put("destination", destination?.name ?: JSONObject.NULL)
    .put("basis", basis.name).put("created_at", createdAt).put("state", state.name).put("updated_at", updatedAt)
    .put("why", why ?: JSONObject.NULL).put("dot_request_id", dotRequestId ?: JSONObject.NULL)
    .put("parent_id", parentId ?: JSONObject.NULL).put("failure", failure ?: JSONObject.NULL)
    .put("original", original ?: JSONObject.NULL).put("truncated", truncated).put("shared_context", sharedContext)
    .put("attempt", attempt)

  companion object {
    /**
     * A new record for [text], the whole request as it left (without any shared text). The preview is its start; the
     * original is kept whole, or not at all when it is longer than [RoutedRequests.MAX_ORIGINAL]: never cut.
     */
    fun of(id: String, text: String, destination: Destination?, basis: DestinationBasis, createdAt: Long, state: RouteState,
      why: String? = null, parentId: String? = null, sharedContext: Boolean = false): RoutedRequest {
      val preview = text.take(RoutedRequests.MAX_TEXT)
      return RoutedRequest(id, preview, destination, basis, createdAt, state, why = why, parentId = parentId,
        original = text.takeIf { it.length <= RoutedRequests.MAX_ORIGINAL }, truncated = preview.length < text.length,
        sharedContext = sharedContext)
    }

    fun from(o: JSONObject): RoutedRequest {
      fun s(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
      val preview = o.optString("text")
      // Before 1.85.0 the record kept only its first MAX_TEXT characters: shorter ones are the whole request.
      val legacy = !o.has("original")
      val original = if (legacy) preview.takeIf { it.length < RoutedRequests.MAX_TEXT } else s("original")
      val destination = s("destination")?.let(Destination::valueOf)
      val storedState = o.getString("state")
      val state = if (destination == Destination.CHATGPT &&
        storedState in setOf("OPENED", "PREPARED", "SENT", "UNCERTAIN")) RouteState.HANDED_OFF
        else RouteState.valueOf(storedState)
      return RoutedRequest(o.getString("id"), preview, destination,
        DestinationBasis.valueOf(o.getString("basis")), o.getLong("created_at"), state,
        o.optLong("updated_at", o.getLong("created_at")), s("why"), s("dot_request_id"), s("parent_id"),
        s("failure").takeUnless { state == RouteState.HANDED_OFF },
        original, if (legacy) original == null else o.optBoolean("truncated"), o.optBoolean("shared_context"),
        o.optInt("attempt"))
    }

    /** Why the destination is what it is, in the person's words. */
    fun why(basis: DestinationBasis, destination: Destination?, agent: String): String = when (basis) {
      DestinationBasis.EXPLICIT -> "Lo pediste vos."
      DestinationBasis.LEARNED -> "Por un destino que guardaste."
      DestinationBasis.LOCAL_RULE -> if (destination == Destination.DOT) "Es una tarea sobre tus cosas: la reconoció el teléfono."
        else "Es una consulta general: la reconoció el teléfono."
      DestinationBasis.DECISIONS -> if (destination == Destination.DOT) "Gemini Decisions lo clasificó como tarea para $agent."
        else "Gemini Decisions lo clasificó como consulta para ChatGPT."
      DestinationBasis.FALLBACK -> "Lo sugirió el intérprete de respaldo y lo confirmaste."
      DestinationBasis.NONE -> "Lo elegiste en la tarjeta."
    }
  }
}

/**
 * The routed requests (`routed-requests.json`, no backup): the brief context for continuations and corrections, and
 * Insto Main's «Actividad reciente». Not another queue: it never sends nor retries; the agent's delivery stays in
 * [DotOutbox] and its follow-up in [DotRequestTracker]. Pure over [Storage], so JVM tests use memory.
 *
 * Context is limited, temporary and revocable: only the latest request, for [CONTEXT_MILLIS], until a new request that
 * is not a follow-up ([endContext]) or «Borrar actividad» ([clear]). Nothing of it is ever added to a provider's input.
 *
 * Retention (1.85.0) applies on every read, not only on a write: an expired record is never listed, used as context,
 * repeated nor redirected, and it leaves the file at the first read that finds it. A record dated in the future (the
 * clock went back) is dropped too: its age cannot be known. Originals go sooner than their records ([ORIGINAL_MILLIS]).
 */
class RoutedRequests(private val storage: Storage, private val clock: () -> Long = System::currentTimeMillis) {
  interface Storage {
    fun read(): String?
    fun write(value: String)
    /** The read before a write: throws when the content exists but cannot be read (never «empty» then). */
    fun readForUpdate(): String? = read()
  }

  private data class State(val entries: List<RoutedRequest>, val contextEndedAt: Long)

  @Synchronized fun list(): List<RoutedRequest> = load().entries

  @Synchronized fun get(id: String): RoutedRequest? = load().entries.firstOrNull { it.id == id }

  /** Adds [entry] or replaces the one with its id. */
  @Synchronized fun record(entry: RoutedRequest) {
    if (!entry.state.appliesTo(entry.destination)) return
    change { entries -> entries.filterNot { it.id == entry.id } + entry }
  }

  /**
   * Moves [id] to [state] when [RouteState.canMoveTo] allows it: a late or out-of-order report never takes a confirmed
   * state back to an earlier guess. [attempt]: the attempt the report belongs to; null for the current one. Returns
   * whether it moved (an unknown id, an older attempt or a refused transition change nothing).
   */
  @Synchronized fun update(id: String, state: RouteState, failure: String? = null, dotRequestId: String? = null,
    attempt: Int? = null): Boolean {
    var moved = false
    change { entries ->
      entries.map { entry ->
        // A retry card can be dismissed without replacing the concrete error from the previous launch.
        val keepsLaunchError = entry.destination == Destination.CHATGPT && entry.state == RouteState.FAILED &&
          (state == RouteState.ASKING || state == RouteState.CANCELLED)
        if (entry.id != id || attempt != null && attempt != entry.attempt || !state.appliesTo(entry.destination) ||
          !entry.state.canMoveTo(state) || keepsLaunchError) entry
        else {
          moved = true
          entry.copy(state = state, updatedAt = clock(),
            failure = failure ?: entry.failure.takeIf { state == RouteState.FAILED || state == RouteState.CANCELLED },
            dotRequestId = dotRequestId ?: entry.dotRequestId)
        }
      }
    }
    return moved
  }

  /**
   * The person chose again for a request that did not leave (the card after a failure, or its first choice): a new
   * attempt, with its destination and why. Reports of the previous attempt no longer apply. Returns the new attempt, or
   * null when the request may already be at a destination (that is a second delivery, recorded as a new request).
   */
  @Synchronized fun reattempt(id: String, destination: Destination, basis: DestinationBasis, why: String,
    state: RouteState = RouteState.QUEUED): Int? {
    val entry = load().entries.firstOrNull { it.id == id } ?: return null
    if (!state.appliesTo(destination) || entry.state !in setOf(RouteState.ASKING, RouteState.FAILED)) return null
    val next = entry.attempt + 1
    record(entry.copy(destination = destination, basis = basis, why = why, state = state, updatedAt = clock(),
      failure = null, dotRequestId = null, attempt = next))
    return next
  }

  /** The latest request a follow-up may refer to: recent enough and not ended by a newer, independent request. */
  @Synchronized fun context(): RoutedRequest? {
    val state = load()
    val now = clock()
    return state.entries.maxByOrNull { it.createdAt }
      ?.takeIf { now - it.createdAt in 0 until CONTEXT_MILLIS && it.createdAt > state.contextEndedAt && it.state != RouteState.CANCELLED }
  }

  /** The latest request at all (for «mostrame el último pedido», «por qué lo mandaste ahí»). */
  @Synchronized fun latest(): RoutedRequest? = load().entries.maxByOrNull { it.createdAt }

  /** A new, independent request, made at [at]: the previous one is no longer «lo anterior». */
  @Synchronized fun endContext(at: Long = clock()) {
    val state = load()
    if (state.entries.none { it.createdAt > state.contextEndedAt }) return
    save(state.copy(contextEndedAt = at))
  }

  @Synchronized fun clear() = save(State(emptyList(), clock()))

  /**
   * Read, change and write. When the record cannot be read (2026-12 audit), nothing is written: before, an empty read
   * was saved back with only the change, erasing the activity. The change is lost instead, and noted for the Centro de
   * salud.
   */
  private fun change(block: (List<RoutedRequest>) -> List<RoutedRequest>) {
    val state = try { load(forUpdate = true) } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      return
    }
    save(state.copy(entries = retained(block(state.entries), clock())))
  }

  /** Retention, the clock and the count, the same on reads and writes. */
  private fun retained(entries: List<RoutedRequest>, now: Long): List<RoutedRequest> = entries
    .filter { now - it.createdAt < RETENTION_MILLIS && it.createdAt <= now + CLOCK_SKEW_MILLIS }
    .map { if (it.original != null && now - it.createdAt >= ORIGINAL_MILLIS) it.copy(original = null) else it }
    .sortedBy { it.createdAt }.takeLast(MAX_ENTRIES)

  /** Reads the record with retention applied; what expired is written away right then, not at the next change. */
  private fun load(forUpdate: Boolean = false): State {
    val raw = if (forUpdate) storage.readForUpdate() ?: return State(emptyList(), 0)
      else runCatching { storage.read() }.getOrNull() ?: return State(emptyList(), 0)
    // Damage in what was read starts over, as always (the file storage already set it aside and tried «.anterior»);
    // only a read that failed ([Storage.readForUpdate] threw) keeps a change from being written.
    val (parsed, migrated) = runCatching { decode(raw) }.getOrElse { return State(emptyList(), 0) }
    val kept = retained(parsed.entries, clock())
    val state = parsed.copy(entries = kept)
    if (migrated || kept != parsed.entries.sortedBy { it.createdAt }) runCatching { save(state) }
    return state
  }

  private fun decode(raw: String): Pair<State, Boolean> {
    val json = JSONObject(raw)
    val array = json.optJSONArray("entries") ?: JSONArray()
    var migrated = false
    val entries = (0 until array.length()).mapNotNull { index ->
      runCatching {
        val stored = array.getJSONObject(index)
        RoutedRequest.from(stored).also { if (it.state.name != stored.optString("state")) migrated = true }
      }.getOrNull()
    }
    return State(entries, json.optLong("context_ended_at")) to migrated
  }

  private fun save(state: State) = storage.write(JSONObject()
    .put("entries", JSONArray(state.entries.map { it.json() })).put("context_ended_at", state.contextEndedAt).toString())

  companion object {
    /** How long «decile también…», «¿ya respondió?» and «eso era para…» refer to the latest request. */
    const val CONTEXT_MILLIS = 10 * 60_000L
    /** The activity keeps three days, then the record and its text go. */
    const val RETENTION_MILLIS = 3 * 24 * 60 * 60_000L
    /**
     * How long the whole request stays (1.85.0): enough for a repetition or a correction the same day; after that only
     * the preview remains, and a resend asks to write it again.
     */
    const val ORIGINAL_MILLIS = 24 * 60 * 60_000L
    /** A record dated more than this ahead of the clock is from a clock that went back: dropped. */
    const val CLOCK_SKEW_MILLIS = 10 * 60_000L
    const val MAX_ENTRIES = 40
    /** The preview of a request in the activity; the original is apart ([RoutedRequest.original]). */
    const val MAX_TEXT = 500
    /** The longest original kept (like a dictation's limit); a longer request keeps only its preview, never a cut. */
    const val MAX_ORIGINAL = 20_000
    private const val FILE = "routed-requests.json"

    @Volatile private var shared: RoutedRequests? = null

    @Volatile private var sharedFile: File? = null

    /**
     * One instance per process and directory: the panel, the accessibility handoff and Insto Main read the same
     * record. Bound to the context's own directory, so a test's new data directory never gets an older one's record.
     */
    fun of(context: Context): RoutedRequests {
      val file = File(context.applicationContext.noBackupFilesDir, FILE)
      shared?.takeIf { sharedFile == file }?.let { return it }
      return synchronized(this) {
        shared?.takeIf { sharedFile == file } ?: RoutedRequests(fileStorage(file)).also { shared = it; sharedFile = file }
      }
    }

    fun fileStorage(file: File): Storage = object : Storage {
      // 2026-12: the content is checked as JSON, so damage is set aside and «.anterior» recovered (before, any text
      // passed and a damaged record read as empty, to be overwritten by the next change).
      override fun read(): String? = synchronized(DurableFiles.lockFor(file)) {
        DurableFiles.readOrSetAside<String?>(file, null) { JSONObject(it); it }
      }
      override fun readForUpdate(): String? = synchronized(DurableFiles.lockFor(file)) {
        DurableFiles.readForUpdate<String?>(file, null) { JSONObject(it); it }
      }
      override fun write(value: String) = synchronized(DurableFiles.lockFor(file)) { DurableFiles.writeAtomically(file, value) }
    }
  }
}

/**
 * A routed request as it stands now: the agent's states come from its follow-up ([DotRequestTracker], by
 * [RoutedRequest.dotRequestId]), and ChatGPT's comes from the Android handoff.
 */
object RouteActivity {
  data class Effective(val entry: RoutedRequest, val thread: String?, val tracked: DotTrackedRequest?)

  fun stateOf(dot: DotTrackState): RouteState = when (dot) {
    DotTrackState.QUEUED, DotTrackState.SENDING -> RouteState.QUEUED
    DotTrackState.DELIVERED, DotTrackState.AWAITING_REPLY -> RouteState.DELIVERED
    DotTrackState.REPLIED -> RouteState.ANSWERED
    DotTrackState.FAILED -> RouteState.FAILED
    DotTrackState.UNCERTAIN -> RouteState.UNCERTAIN
  }

  /** Pure: [tracked] is the agent's follow-up of [entry], when there is one. */
  fun effective(entry: RoutedRequest, tracked: DotTrackedRequest?, now: Long, reading: Boolean, inFlight: Boolean): Effective {
    if (tracked == null || entry.destination == Destination.CHATGPT || entry.state == RouteState.CANCELLED) return Effective(entry, null, null)
    val state = stateOf(DotTracking.state(tracked, now, inFlight, reading))
    val thread = tracked.thread.takeIf { tracked.outbox == DotOutboxItem.State.SENT }
    return Effective(entry.copy(state = state), thread, tracked)
  }

  /** «ChatGPT», the agent's name, or «Sin destino» while the card waits. */
  fun destinationLabel(destination: Destination?, agent: String): String = when (destination) {
    Destination.CHATGPT -> "ChatGPT"
    Destination.DOT -> agent
    null -> "Sin destino"
  }

  /** ChatGPT's activity shows the results of launching, with destination choices kept in the history. */
  fun showInRecent(entry: RoutedRequest): Boolean = entry.destination != Destination.CHATGPT ||
    entry.state == RouteState.HANDED_OFF || entry.state == RouteState.FAILED

  /** Detail lines for the recent activity row. */
  fun lines(effective: Effective): List<String> {
    val entry = effective.entry
    if (entry.destination == Destination.CHATGPT)
      return if (entry.state == RouteState.FAILED) listOfNotNull(entry.failure) else emptyList()
    return buildList {
      entry.why?.let(::add)
      if (entry.parentId != null) add("Sigue un pedido anterior.")
      when (entry.state) {
        RouteState.UNCERTAIN -> add("No se pudo comprobar si llegó. No se reintenta sola.")
        RouteState.ANSWERED -> add("Que haya respondido no quiere decir que la tarea esté terminada.")
        RouteState.FAILED -> add(entry.failure ?: "No se entregó.")
        RouteState.CANCELLED -> entry.failure?.let(::add)
        else -> {}
      }
      if (entry.truncated && !entry.complete) add("Solo queda el comienzo del pedido: para repetirlo hay que escribirlo de nuevo.")
    }
  }

  fun effective(context: Context, entry: RoutedRequest, now: Long = System.currentTimeMillis()): Effective {
    val id = entry.dotRequestId?.takeUnless { entry.destination == Destination.CHATGPT } ?: return Effective(entry, null, null)
    val tracked = DotRequestTracker.of(context).list().firstOrNull { it.id == id }
    return effective(entry, tracked, now, InstinctProposalSettings(context).isEnabled(), id in DotRequestTracker.inFlight)
  }
}
