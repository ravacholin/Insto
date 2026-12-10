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
 * sent anywhere and nothing new is asked to any AI.
 */
object ActionTrace {
  const val LIMIT = 300
  private const val FILE = "action-trace.json"
  /** A hint older than this belongs to another request. */
  private const val HINT_MILLIS = 60_000L

  enum class Resolver(val key: String, val label: String) {
    PHONE("phone", "En el teléfono, sin IA"),
    AI("ai", "Con IA (Gemini o Groq)"),
    REPEAT("repeat", "Repetida desde la bitácora o un acceso rápido");

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } }
  }

  data class Trace(val heard: String?, val resolver: Resolver?)

  private data class Hint(val trace: Trace, val at: Long)

  private val lock = Any()
  @Volatile private var hint: Hint? = null
  private var cache: LinkedHashMap<String, Trace>? = null

  /** The request about to run: the next history row is stamped with it. */
  fun hint(heard: String?, resolver: Resolver, now: Long = System.currentTimeMillis()) {
    hint = Hint(Trace(heard?.trim()?.take(200)?.let { PhoneCommandParser.normalize(it) }?.ifBlank { null }, resolver), now)
  }

  /** The hint for a history row just issued; kept for the steps of the same chain while it is fresh. */
  internal fun claim(now: Long = System.currentTimeMillis()): Trace? = hint?.takeIf { now - it.at <= HINT_MILLIS }?.trace

  /** Called with the row's id when the history writes it; blocking (the history's own thread). */
  fun stamp(context: Context, id: String, trace: Trace?) {
    if (trace == null) return
    runCatching {
      synchronized(lock) {
        val map = load(context)
        map[id] = trace
        while (map.size > LIMIT) map.remove(map.keys.first())
        write(context, map)
      }
    }
  }

  /** Blocking: off the main thread. */
  fun read(context: Context, id: String): Trace? = runCatching { synchronized(lock) { load(context)[id] } }.getOrNull()

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

  private fun load(context: Context): LinkedHashMap<String, Trace> {
    cache?.let { return it }
    val map = LinkedHashMap<String, Trace>()
    runCatching {
      val f = file(context)
      if (f.exists()) {
        val array = JSONArray(f.readText())
        for (i in 0 until array.length()) {
          val o = array.getJSONObject(i)
          map[o.getString("id")] = Trace(o.optString("heard").ifBlank { null }, Resolver.of(o.optString("by")))
        }
      }
    }
    cache = map
    return map
  }

  private fun write(context: Context, map: Map<String, Trace>) {
    val array = JSONArray()
    map.forEach { (id, t) ->
      array.put(JSONObject().put("id", id).apply {
        t.heard?.let { put("heard", it) }
        t.resolver?.let { put("by", it.key) }
      })
    }
    val target = file(context)
    val tmp = File(target.parentFile, "$FILE.tmp")
    tmp.writeText(array.toString())
    if (!tmp.renameTo(target)) { target.writeText(array.toString()); tmp.delete() }
  }

  /** Tests. */
  internal fun reset() { synchronized(lock) { cache = null }; hint = null }
}
