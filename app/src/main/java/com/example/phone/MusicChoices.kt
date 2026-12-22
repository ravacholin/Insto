package com.example.phone

import android.content.Context
import com.example.BackgroundScope
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * «¿Cuál?» (1.54.0): cuando la mejor opción de Spotify es una duda, el pedido espera a que la persona toque una de 1 a
 * 3 opciones en el panel ([pending]). Desde 1.57.0, sin respuesta en [WAIT_MILLIS], con «Ninguna» o con una pregunta
 * nueva que la reemplaza, no suena nada: nunca se reproduce la primera opción por descarte. En memoria: una sola
 * pregunta a la vez.
 */
internal object MusicChoices {
  const val WAIT_MILLIS = 12_000L

  data class Option(val title: String, val artist: String?)
  data class Pending(val id: Long, val options: List<Option>)

  private val state = MutableStateFlow<Pending?>(null)
  val pending: StateFlow<Pending?> = state
  private var answer: CompletableDeferred<Int?>? = null
  private var next = 0L

  /** El índice tocado, o null si pasó [waitMillis] sin respuesta. */
  suspend fun ask(options: List<Option>, waitMillis: Long = WAIT_MILLIS): Int? {
    val deferred = CompletableDeferred<Int?>()
    val id = synchronized(this) {
      answer?.complete(null)
      answer = deferred
      (++next).also { state.value = Pending(it, options) }
    }
    try {
      return withTimeoutOrNull(waitMillis) { deferred.await() }?.takeIf { it in options.indices }
    } finally {
      synchronized(this) {
        if (state.value?.id == id) state.value = null
        if (answer === deferred) answer = null
      }
    }
  }

  fun choose(id: Long, index: Int) = synchronized(this) {
    if (state.value?.id == id) answer?.complete(index)
  }

  /** «Ninguna»: la persona descartó las opciones; no suena nada. */
  fun dismiss(id: Long) = synchronized(this) {
    if (state.value?.id == id) answer?.complete(null)
  }
}

/**
 * Una corrección que todavía no tiene destino (1.54.0): la persona corrigió por voz la última acción de música o tocó
 * la frase oída para reescribirla. Lo que se había oído queda acá unos minutos; cuando el pedido corregido encuentra
 * qué reproducir, se guarda como alias. En memoria, nunca en disco.
 */
internal object MusicLearning {
  const val TTL_MILLIS = 3 * 60_000L

  /** [rejected]: la uri que sonó y no era («No era esto»), "" si no se sabe; null si la corrección no fue un rechazo. */
  private data class Expect(val heard: String, val at: Long, val rejected: String? = null)
  @Volatile private var expect: Expect? = null

  fun expect(heard: String, now: Long = System.nanoTime() / 1_000_000) {
    if (heard.isNotBlank()) expect = Expect(heard.trim(), now)
  }

  fun clear() { expect = null }

  private data class Played(val key: String, val link: SpotifyLink)
  @Volatile private var lastPlayed: Played? = null

  /** Lo último que sonó por nombre, para «No era esto» ([reject]). */
  fun played(heard: String, link: SpotifyLink) { lastPlayed = Played(MusicAliases.keyOf(heard), link) }
  fun played(heard: String, uri: String) = played(heard, SpotifyLink(uri, null))

  /**
   * «No era esto» en la tarjeta de Spotify: lo que sonó para [heard] no era. El nombre vuelve al campo; si se manda
   * otro, se aprende como alias ([take]); si se manda el mismo, se ofrecen las otras opciones ([rejected]). Devuelve lo
   * que había sonado (si se sabe), para guardarlo como candidato rechazado (1.57.0).
   */
  fun reject(heard: String, now: Long = System.nanoTime() / 1_000_000): SpotifyLink? {
    val played = lastPlayed?.takeIf { it.key == MusicAliases.keyOf(heard) }
    expect = Expect(heard.trim(), now, played?.link?.uri ?: "")
    return played?.link
  }

  /** La uri rechazada si [current] es el mismo nombre de un «No era esto» vigente (se consume); si no, null. */
  @Synchronized fun rejected(current: String, now: Long = System.nanoTime() / 1_000_000): String? {
    val e = expect ?: return null
    if (e.rejected == null || now - e.at > TTL_MILLIS || MusicAliases.keyOf(e.heard) != MusicAliases.keyOf(current)) return null
    expect = null
    return e.rejected
  }

  /** Lo oído antes de la corrección, una sola vez y si no venció; null si no hay o es lo mismo que [current]. */
  @Synchronized fun take(current: String, now: Long = System.nanoTime() / 1_000_000): String? {
    val e = expect ?: return null
    expect = null
    if (now - e.at > TTL_MILLIS || MusicAliases.keyOf(e.heard) == MusicAliases.keyOf(current)) return null
    return e.heard
  }

  /** Lo que se oyó como nombre en una frase de pedido de música («poné radio jed en Spotify» → «radio jed»). */
  fun heardIn(phrase: String): String? {
    val route = runCatching { PhoneCommandParser().parse(phrase) }.getOrNull() as? PhoneRoute.Local ?: return null
    val music = route.command as? PhoneCommand.MusicSearch ?: return null
    return MusicNameResolver.heardName(music)
  }
}

/**
 * Lo que una resolución dejó, para el Centro de salud: qué oyó, qué se corrigió, la puntuación y lo elegido. Desde
 * 1.57.0 también el tipo pedido, las opciones locales, la similitud fonética y la escrita de lo elegido, la diferencia
 * con la segunda opción, de dónde salió, si hubo recuperación (búsquedas de más, variantes), segunda escucha (modelo,
 * resultado) y el tiempo de cada etapa. Nada de audio ni de claves; lo oído queda en el teléfono (no sale en el informe).
 */
internal class MusicTrace(private val heard: String) {
  var corrections: List<MusicCorrection> = emptyList()
  var decision = "pendiente"
  var score: Double? = null
  var chosen: SpotifyLink? = null
  var kind: MusicKind? = null
  var local = 0
  var rejected = 0
  var textual: Double? = null
  var gap: Double? = null
  var origin: MusicOrigin? = null
  var alias = false
  /** La decisión de la búsqueda habitual, antes de cualquier recuperación. */
  var firstDecision: String? = null
  var recovery = false
  var extraSearches = 0
  var variants = 0
  /** La segunda escucha: «sin audio», «igual», «distinta», «sin nombre», «timeout», «error», «cuota»… */
  var rehear: String? = null
  var rehearModel: String? = null
  var reheard: String? = null
  val stages = linkedMapOf<String, Long>()
  /** Por qué terminó así: el motivo corto de reproducir, preguntar o no encontrar. */
  var reason: String? = null
  /** Lo oído antes, cuando este pedido corrige otro («No, mejor …», «No era esto» y otro nombre). */
  var correctedFrom: String? = null

  fun chose(candidate: MusicCandidate, ranked: List<MusicCandidate>) {
    chosen = candidate.link
    score = candidate.similarity
    textual = candidate.textual
    origin = candidate.origin
    gap = ranked.firstOrNull { it.link.uri != candidate.link.uri && it.key != candidate.key }?.let { candidate.similarity - it.similarity }
  }

  fun json(at: Long = System.currentTimeMillis()): JSONObject = JSONObject().put("at", at).put("heard", heard)
    .put("corrections", JSONArray(corrections.map {
      JSONObject().put("field", it.field.name.lowercase()).put("heard", it.heard).put("chosen", it.chosen)
        .put("score", round(it.score)).put("source", it.source.name.lowercase())
    }))
    .put("decision", decision).put("score", score?.let(::round))
    .put("chosen", chosen?.let { listOfNotNull(it.title, it.artist).joinToString(" · ") })
    .put("kind", kind?.name?.lowercase()).put("local", local).put("rejected", rejected)
    .put("textual", textual?.let(::round)).put("gap", gap?.let(::round)).put("origin", origin?.name?.lowercase())
    .put("alias", alias).put("first_decision", firstDecision).put("recovery", recovery)
    .put("extra_searches", extraSearches).put("variants", variants)
    .put("rehear", rehear).put("rehear_model", rehearModel).put("reheard", reheard)
    .put("stages_ms", JSONObject(stages as Map<*, *>)).put("reason", reason).put("corrected_from", correctedFrom)

  private fun round(value: Double) = Math.round(value * 1000) / 1000.0
}

/**
 * El refresco del catálogo musical personal: en segundo plano, como mucho una vez cada [INTERVAL_MILLIS], y después
 * de un fallo (429, red) no antes de [RETRY_MILLIS]. Nunca en el camino de un pedido: [request] vuelve enseguida.
 */
internal object MusicCatalogRefresh {
  const val INTERVAL_MILLIS = 24 * 3_600_000L
  const val RETRY_MILLIS = 3_600_000L
  /** 1.57.0: «Actualizar» en Ajustes no pide el catálogo más de una vez en este lapso. */
  const val MANUAL_MILLIS = 10 * 60_000L
  private val running = AtomicBoolean(false)
  val changes = MutableStateFlow(0L)

  fun due(catalog: MusicCatalog, now: Long): Boolean {
    // Un reloj que volvió atrás no deja el catálogo congelado.
    if (catalog.refreshedAt > now || catalog.triedAt > now) return true
    return (catalog.refreshedAt == 0L || now - catalog.refreshedAt >= INTERVAL_MILLIS) &&
      (catalog.triedAt == 0L || now - catalog.triedAt >= RETRY_MILLIS)
  }

  fun request(context: Context, force: Boolean = false) {
    if (!running.compareAndSet(false, true)) return
    val app = context.applicationContext
    BackgroundScope.scope.launch {
      try {
        val account = SpotifyAccount(app)
        if (!account.linked() || account.missingCatalogScopes()) return@launch
        val store = MusicCatalogStore(app)
        val now = System.currentTimeMillis()
        val previous = store.read()
        if (!force && !due(previous, now)) return@launch
        if (force && previous.triedAt in (now - MANUAL_MILLIS + 1)..now) return@launch
        store.tried(now)
        val fresh = account.refreshCatalog(now, previous) ?: return@launch
        store.write(fresh)
        changes.value++
      } catch (_: Exception) {
        // Best effort: el pedido de música sigue funcionando sin catálogo.
        // Cancelación: se traga a propósito, no queda nada por hacer después.
      } finally {
        running.set(false)
      }
    }
  }
}
