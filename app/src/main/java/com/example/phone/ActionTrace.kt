package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * «¿Por qué?» in Inicio's Bitácora (1.63.0): the two facts the execution journal does not keep about a panel action,
 * written when it runs. What Insto understood (the phrase, normalized like the parser reads it) and whether the phone
 * resolved it on its own or an AI provider (Gemini, or Groq as its fallback) interpreted it. Everything else the
 * detail shows (the action, its parameters, the check and the failure) is already in the journal's row.
 *
 * Light: one small file, at most [LIMIT] rows, written off the main thread by the history's own write; nothing is
 * sent anywhere and nothing new is asked to any AI. 1.71.0: each row also keeps its request's id ([Request]), and
 * the request reaches the row explicitly through the history's ticket, never through a shared «last request».
 */
object ActionTrace {
  const val LIMIT = 300
  private const val FILE = "action-trace.json"

  enum class Resolver(val key: String, val label: String) {
    PHONE("phone", "En el teléfono, sin IA"),
    AI("ai", "Con IA (Gemini o Groq)"),
    REPEAT("repeat", "Repetida desde la bitácora o un acceso rápido");

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } }
  }

  /**
   * What the journal's row gets. [requestId] (1.71.0) is the request it came from: every execution of one request
   * (the steps of a chain, a recovery) carries the same one, and no execution carries another request's. Rows written
   * before 1.71.0 have none.
   */
  data class Trace(val heard: String?, val resolver: Resolver?, val requestId: String? = null)

  /**
   * One request of the panel (1.71.0), created when it starts ([request]) and handed explicitly to the history's
   * ticket ([PanelHistory.ticket]). Before, the request was a process-wide «hint» any ticket of the next minute
   * claimed: a ticket of another panel, of an old session or of a request that never set one got the wrong phrase.
   * [session] is the panel's generation: [forSession] gives the trace only to tickets of that same session.
   */
  data class Request(val id: String, val session: Long, val trace: Trace) {
    fun forSession(current: Long): Trace? = trace.takeIf { session == current }
    /** The same request, now resolved by [resolver] (an AI provider was asked): the id does not change. */
    fun resolvedBy(resolver: Resolver): Request = copy(trace = trace.copy(resolver = resolver))
  }

  /** A new request: its own id, the phrase normalized as the parser reads it, and who resolves it so far. Pure. */
  fun request(heard: String?, resolver: Resolver, session: Long, id: String = "req-" + java.util.UUID.randomUUID()): Request =
    Request(id, session, Trace(heard?.trim()?.take(200)?.let { PhoneCommandParser.normalize(it) }?.ifBlank { null }, resolver, id))

  private val lock = Any()
  private var cache: LinkedHashMap<String, Trace>? = null

  /** Called with the row's id (the execution) when the history writes it; blocking (the history's own thread). */
  fun stamp(context: Context, id: String, trace: Trace?) {
    if (trace == null) return
    runCatching {
      synchronized(lock) {
        val map = load(context)
        map.remove(id)
        map[id] = trace
        while (map.size > LIMIT) map.remove(map.keys.first())
        write(context, map)
      }
    }
  }

  /** Blocking: off the main thread. */
  fun read(context: Context, id: String): Trace? = runCatching { synchronized(lock) { load(context)[id] } }.getOrNull()

  /** The executions (history row ids) of request [requestId], oldest first. Blocking. */
  fun executions(context: Context, requestId: String): List<String> =
    runCatching { synchronized(lock) { load(context).filterValues { it.requestId == requestId }.keys.toList() } }.getOrDefault(emptyList())

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

  private fun load(context: Context): LinkedHashMap<String, Trace> {
    cache?.let { return it }
    val map = runCatching { file(context).takeIf { it.exists() }?.readText()?.let(::decode) }.getOrNull() ?: LinkedHashMap()
    cache = map
    return map
  }

  /** The file's rows; a row without `req` (before 1.71.0) still reads. Pure. */
  internal fun decode(text: String): LinkedHashMap<String, Trace> {
    val map = LinkedHashMap<String, Trace>()
    val array = JSONArray(text)
    for (i in 0 until array.length()) {
      val o = array.optJSONObject(i) ?: continue
      val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
      map[id] = Trace(o.optString("heard").ifBlank { null }, Resolver.of(o.optString("by")), o.optString("req").ifBlank { null })
    }
    return map
  }

  internal fun encode(map: Map<String, Trace>): String {
    val array = JSONArray()
    map.forEach { (id, t) ->
      array.put(JSONObject().put("id", id).apply {
        t.heard?.let { put("heard", it) }
        t.resolver?.let { put("by", it.key) }
        t.requestId?.let { put("req", it) }
      })
    }
    return array.toString()
  }

  private fun write(context: Context, map: Map<String, Trace>) = DurableFiles.writeAtomically(file(context), encode(map))

  /** Tests. */
  internal fun reset() { synchronized(lock) { cache = null } }
}
