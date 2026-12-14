package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The lifecycle of a request that left for ChatGPT or the agent, only from evidence (docs/ENRUTAMIENTO-SEMANTICO.md,
 * «Actividad y continuidad»). Not every state applies to every destination:
 *
 * - ChatGPT: [ASKING] → [OPENED] (the app opened with the query, nothing verified) → [PREPARED] (the query is in the box,
 *   the person sends it) or [SENT] (Send tapped and verified) or [UNCERTAIN] (tapped, not verified; never tapped again).
 * - The agent: [ASKING] → [QUEUED] → [DELIVERED] (Slack accepted it) → [ANSWERED] (the agent wrote in its thread; not
 *   «done»). The agent's states are read from [DotRequestTracker] by [RoutedRequest.dotRequestId]: never copied here.
 *
 * «Opened» is never «sent», «sent» is never «answered», «delivered» is never «completed».
 */
enum class RouteState(val label: String) {
  ASKING("Pendiente de elección"),
  OPENED("ChatGPT abierto"),
  PREPARED("Preparado, sin enviar"),
  QUEUED("En cola"),
  SENT("Enviado"),
  DELIVERED("Entregado"),
  ANSWERED("Respuesta detectada"),
  UNCERTAIN("Entrega incierta"),
  FAILED("No se entregó"),
  CANCELLED("Cancelado");

  /**
   * Whether it may already be at its destination: moving it elsewhere is a second delivery the person confirms, never a
   * silent resend. [OPENED] counts: the accessibility handoff may still send it.
   */
  val mayHaveArrived: Boolean get() = this in setOf(OPENED, QUEUED, SENT, DELIVERED, ANSWERED, UNCERTAIN)
}

/**
 * One request routed outside the phone. [text] is the person's own request, kept on the phone only (no backup, never
 * logged nor sent to a provider by this record) for «repetí el último pedido» and the activity list; it goes with the
 * record's retention. [why] is the short explanation of the destination («Lo pediste vos», «Gemini Decisions: una
 * consulta»), never a model's text. [parentId]: a continuation of that request.
 */
data class RoutedRequest(
  val id: String,
  val text: String,
  val destination: Destination?,
  val basis: DestinationBasis,
  val createdAt: Long,
  val state: RouteState,
  val updatedAt: Long = createdAt,
  val why: String? = null,
  val dotRequestId: String? = null,
  val parentId: String? = null,
  val failure: String? = null,
) {
  fun json(): JSONObject = JSONObject().put("id", id).put("text", text).put("destination", destination?.name ?: JSONObject.NULL)
    .put("basis", basis.name).put("created_at", createdAt).put("state", state.name).put("updated_at", updatedAt)
    .put("why", why ?: JSONObject.NULL).put("dot_request_id", dotRequestId ?: JSONObject.NULL)
    .put("parent_id", parentId ?: JSONObject.NULL).put("failure", failure ?: JSONObject.NULL)

  companion object {
    fun from(o: JSONObject): RoutedRequest {
      fun s(key: String) = if (o.isNull(key)) null else o.optString(key).takeIf { it.isNotEmpty() }
      return RoutedRequest(o.getString("id"), o.optString("text"), s("destination")?.let(Destination::valueOf),
        DestinationBasis.valueOf(o.getString("basis")), o.getLong("created_at"), RouteState.valueOf(o.getString("state")),
        o.optLong("updated_at", o.getLong("created_at")), s("why"), s("dot_request_id"), s("parent_id"), s("failure"))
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
 */
class RoutedRequests(private val storage: Storage, private val clock: () -> Long = System::currentTimeMillis) {
  interface Storage {
    fun read(): String?
    fun write(value: String)
  }

  private data class State(val entries: List<RoutedRequest>, val contextEndedAt: Long)

  @Synchronized fun list(): List<RoutedRequest> = load().entries

  @Synchronized fun get(id: String): RoutedRequest? = load().entries.firstOrNull { it.id == id }

  /** Adds [entry] or replaces the one with its id. */
  @Synchronized fun record(entry: RoutedRequest) = change { entries -> entries.filterNot { it.id == entry.id } + entry }

  /** Moves [id] to [state]; a later state never goes back to an earlier guess (an answer stays an answer). */
  @Synchronized fun update(id: String, state: RouteState, failure: String? = null, dotRequestId: String? = null) = change { entries ->
    entries.map { entry ->
      if (entry.id != id || entry.state == RouteState.ANSWERED && state != RouteState.ANSWERED) entry
      else entry.copy(state = state, updatedAt = clock(), failure = failure ?: entry.failure.takeIf { state == RouteState.FAILED },
        dotRequestId = dotRequestId ?: entry.dotRequestId)
    }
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

  /** A new, independent request: the previous one is no longer «lo anterior». */
  @Synchronized fun endContext() {
    val state = load()
    if (state.entries.none { it.createdAt > state.contextEndedAt }) return
    save(state.copy(contextEndedAt = clock()))
  }

  @Synchronized fun clear() = save(State(emptyList(), clock()))

  private fun change(block: (List<RoutedRequest>) -> List<RoutedRequest>) {
    val state = load()
    val now = clock()
    val kept = block(state.entries).filter { now - it.createdAt < RETENTION_MILLIS }.sortedBy { it.createdAt }.takeLast(MAX_ENTRIES)
    save(state.copy(entries = kept))
  }

  private fun load(): State = runCatching {
    val json = JSONObject(storage.read() ?: return State(emptyList(), 0))
    val array = json.optJSONArray("entries") ?: JSONArray()
    State((0 until array.length()).mapNotNull { runCatching { RoutedRequest.from(array.getJSONObject(it)) }.getOrNull() },
      json.optLong("context_ended_at"))
  }.getOrDefault(State(emptyList(), 0))

  private fun save(state: State) = storage.write(JSONObject()
    .put("entries", JSONArray(state.entries.map { it.json() })).put("context_ended_at", state.contextEndedAt).toString())

  companion object {
    /** How long «decile también…», «¿ya respondió?» and «eso era para…» refer to the latest request. */
    const val CONTEXT_MILLIS = 10 * 60_000L
    /** The activity keeps three days, then the record and its text go. */
    const val RETENTION_MILLIS = 3 * 24 * 60 * 60_000L
    const val MAX_ENTRIES = 40
    /** The text kept for a request; longer texts are cut (the destination got the whole request). */
    const val MAX_TEXT = 500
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

    /** Tests replace the shared instance. */
    internal fun replaceShared(value: RoutedRequests?, file: File? = null) { shared = value; sharedFile = file }

    fun fileStorage(file: File): Storage = object : Storage {
      override fun read(): String? = synchronized(DurableFiles.lockFor(file)) {
        DurableFiles.readOrSetAside<String?>(file, null) { it }
      }
      override fun write(value: String) = synchronized(DurableFiles.lockFor(file)) { DurableFiles.writeAtomically(file, value) }
    }
  }
}

/**
 * A routed request as it stands now: the agent's states come from its follow-up ([DotRequestTracker], by
 * [RoutedRequest.dotRequestId]), never from a copy here; ChatGPT's from the handoff's report.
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
    if (tracked == null || entry.state == RouteState.CANCELLED) return Effective(entry, null, null)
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

  /**
   * The lines under a row of «Actividad reciente», pure: why it went there, what failed, and what a state does not
   * mean. Never the agent's answer (it opens in Slack) nor anything from ChatGPT (Insto does not read it).
   */
  fun lines(effective: Effective): List<String> {
    val entry = effective.entry
    return buildList {
      entry.why?.let(::add)
      if (entry.parentId != null) add("Sigue un pedido anterior.")
      when (entry.state) {
        RouteState.OPENED -> add("Se abrió ChatGPT con la consulta; no se verificó el envío.")
        RouteState.PREPARED -> add("La consulta quedó escrita en ChatGPT: falta enviarla.")
        RouteState.UNCERTAIN -> add("No se pudo comprobar si llegó. No se reintenta sola.")
        RouteState.ANSWERED -> add("Que haya respondido no quiere decir que la tarea esté terminada.")
        RouteState.FAILED -> add(entry.failure ?: "No se entregó.")
        else -> {}
      }
    }
  }

  fun effective(context: Context, entry: RoutedRequest, now: Long = System.currentTimeMillis()): Effective {
    val id = entry.dotRequestId ?: return Effective(entry, null, null)
    val tracked = DotRequestTracker.of(context).list().firstOrNull { it.id == id }
    return effective(entry, tracked, now, InstinctProposalSettings(context).isEnabled(), id in DotRequestTracker.inFlight)
  }
}
