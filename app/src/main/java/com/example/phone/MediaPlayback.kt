package com.example.phone

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/**
 * Playing what was asked (1.50.0), the pure part. Handing an order to Spotify is not playing it: the app may open on
 * the results and stay paused. Here: the public extras of the order, what the media sessions report, which native
 * mechanism to use, whether what plays is what was asked and, when the first mechanism did nothing, the one other
 * mechanism worth trying. Nothing here touches Android; [MediaPlaybackCoordinator] does, through a port.
 */

/** `PlaybackState` and its actions, copied as numbers so this stays pure. */
object PlaybackStates {
  const val NONE = 0
  const val STOPPED = 1
  const val PAUSED = 2
  const val PLAYING = 3
  const val BUFFERING = 6
  const val ERROR = 7
  const val CONNECTING = 8
  const val SKIPPING_TO_PREVIOUS = 9
  const val SKIPPING_TO_NEXT = 10
  const val SKIPPING_TO_QUEUE_ITEM = 11
  /** `PlaybackState.ACTION_PLAY_FROM_SEARCH`. */
  const val ACTION_PLAY_FROM_SEARCH = 1L shl 11

  /** Normal transitions before sound: loading, connecting, changing track. */
  fun starting(state: Int?): Boolean = state in setOf(BUFFERING, CONNECTING, SKIPPING_TO_PREVIOUS, SKIPPING_TO_NEXT, SKIPPING_TO_QUEUE_ITEM)
}

/**
 * The public contract of `MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH` (and of `playFromSearch`'s extras): the
 * focus says what is searched, `query` always carries the whole text (the documented fallback for apps that read only
 * it) and the field the focus names goes in its own extra. Nothing else is sent: no private scheme, no invented key.
 */
object MediaPlaybackExtras {
  const val QUERY = "query" // SearchManager.QUERY
  const val FOCUS = "android.intent.extra.focus" // MediaStore.EXTRA_MEDIA_FOCUS
  const val ARTIST = "android.intent.extra.artist" // MediaStore.EXTRA_MEDIA_ARTIST
  const val ALBUM = "android.intent.extra.album" // MediaStore.EXTRA_MEDIA_ALBUM
  const val TITLE = "android.intent.extra.title" // MediaStore.EXTRA_MEDIA_TITLE
  /** MediaStore.EXTRA_MEDIA_PLAYLIST: deprecated with Android's own playlists (API 31), still the documented key. */
  const val PLAYLIST = "android.intent.extra.playlist"

  /** Unstructured search: the focus «any» with a non-empty query. */
  const val FOCUS_ANY = "vnd.android.cursor.item/*"
  const val FOCUS_ARTIST = "vnd.android.cursor.item/artist" // Audio.Artists.ENTRY_CONTENT_TYPE
  const val FOCUS_ALBUM = "vnd.android.cursor.item/album" // Audio.Albums.ENTRY_CONTENT_TYPE
  const val FOCUS_TRACK = "vnd.android.cursor.item/audio" // Audio.Media.ENTRY_CONTENT_TYPE
  const val FOCUS_PLAYLIST = "vnd.android.cursor.item/playlist" // Audio.Playlists.ENTRY_CONTENT_TYPE

  fun of(command: PhoneCommand.MusicSearch): Map<String, String> {
    val focus = when (command.kind) {
      MusicKind.AUTO -> FOCUS_ANY
      MusicKind.ARTIST -> FOCUS_ARTIST
      MusicKind.TRACK -> FOCUS_TRACK
      MusicKind.ALBUM -> FOCUS_ALBUM
      MusicKind.PLAYLIST -> FOCUS_PLAYLIST
    }
    return buildMap {
      put(QUERY, command.query)
      put(FOCUS, focus)
      if (command.kind != MusicKind.AUTO) {
        command.artist?.let { put(ARTIST, it) }
        command.title?.let { put(TITLE, it) }
        command.album?.let { put(ALBUM, it) }
        if (command.kind == MusicKind.PLAYLIST) put(PLAYLIST, command.query)
      }
    }
  }
}

/** One media session as Android reports it: the app, the playback state, its actions and the track. */
data class SessionView(
  val packageName: String,
  val state: Int?,
  val actions: Long = 0L,
  val title: String? = null,
  val artist: String? = null,
  val album: String? = null,
) {
  val playing: Boolean get() = state == PlaybackStates.PLAYING
  val starting: Boolean get() = PlaybackStates.starting(state)
  val canPlayFromSearch: Boolean get() = actions and PlaybackStates.ACTION_PLAY_FROM_SEARCH != 0L
  val described: Boolean get() = !title.isNullOrBlank() || !artist.isNullOrBlank()
  /** The track, compared folded; empty when the session says nothing about it. */
  val track: String get() = if (!described) "" else PlaybackMatcher.fold("${title.orEmpty()}|${artist.orEmpty()}")
}

/** What the media sessions say now. [access] false: without notification access nothing can be read. */
data class PlaybackReading(val access: Boolean, val sessions: List<SessionView> = emptyList()) {
  fun of(packageName: String?): List<SessionView> = if (packageName == null) sessions else sessions.filter { it.packageName == packageName }

  /** The session that tells most about [packageName]: playing, then starting, then any. */
  fun best(packageName: String?): SessionView? = of(packageName).let { list ->
    list.firstOrNull { it.playing } ?: list.firstOrNull { it.starting } ?: list.firstOrNull()
  }

  companion object {
    val NO_ACCESS = PlaybackReading(access = false)
  }
}

/** Whether a session's track is what was asked. */
object PlaybackMatcher {
  enum class Match { MATCH, PARTIAL, NONE, UNKNOWN }

  private val marks = Regex("\\p{M}+")
  private val separators = Regex("[^\\p{L}\\p{N}]+")
  private val stopwords = setOf("de", "del", "la", "el", "los", "las", "lo", "y", "e", "a", "en", "un", "una", "the", "and", "of",
    "feat", "ft", "con", "por", "para", "remastered", "remaster", "version", "live")

  fun fold(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")

  fun tokens(text: String?): Set<String> = text?.let { fold(it).split(separators).filter { t -> t.isNotBlank() && t !in stopwords }.toSet() }.orEmpty()

  /**
   * MATCH: what plays carries the words that were asked (all of them for a short request, three quarters for a long
   * one) in its title, artist or album. An artist asked by name is looked for in the whole track too: the session
   * reports the song, and an artist's name in it is enough. NONE: none of them. UNKNOWN: the session says nothing.
   */
  fun match(command: PhoneCommand.MusicSearch, view: SessionView): Match {
    if (!view.described) return Match.UNKNOWN
    val wanted = tokens(if (command.kind == MusicKind.ARTIST) command.artist ?: command.query else command.query)
    if (wanted.isEmpty()) return Match.UNKNOWN
    val observed = tokens(view.title) + tokens(view.artist) + tokens(view.album)
    val hits = wanted.count { it in observed }
    return when {
      hits == wanted.size || wanted.size > 3 && hits * 4 >= wanted.size * 3 -> Match.MATCH
      hits == 0 -> Match.NONE
      else -> Match.PARTIAL
    }
  }
}

/** The native mechanisms, by how they reach the app. */
enum class PlaybackMechanism(val code: String) {
  /** It already played what was asked: nothing was sent. */
  ALREADY("ya_sonaba"),
  /** `MediaController.TransportControls.playFromSearch` on the app's own session: no screen opens. */
  SESSION("sesion"),
  /** `MEDIA_PLAY_FROM_SEARCH` to the app: it opens and should play. */
  INTENT("intent"),
  /** No mechanism can start playback: the app's search was opened, never presented as playback. */
  SEARCH("busqueda"),
  /**
   * 1.50.1: Spotify with the person's account. The Web API says which item was asked and its own link is opened
   * (`spotify:track:…`), which Spotify plays; the lookup runs after the answer, in the background ([PlaybackLinks]).
   */
  LINK("enlace"),
  NONE("ninguno"),
}

/** Why a playback request could not be fulfilled, for the diagnosis: each one a different cause. */
enum class PlaybackFailure(val code: String) {
  NOT_INSTALLED("no_instalada"),
  INTENT_UNRESOLVED("intent_sin_resolver"),
  NO_ACCESS("sin_acceso"),
  NO_SESSION("sin_sesion"),
  UNSUPPORTED("no_admitida"),
  NOT_STARTED("no_inicio"),
  WRONG_CONTENT("contenido_distinto"),
  UNVERIFIABLE("no_verificable"),
  CANCELLED("cancelada"),
  DISPATCH("despacho_fallido"),
  LINK_NOT_FOUND("sin_resultado"),
  LINK_ACCOUNT("cuenta"),
  LINK_FAILED("consulta_fallida"),
}

/** How the intent resolves: to the app asked, to a chooser (several apps, none asked) or nowhere. */
sealed interface IntentResolution {
  data class App(val packageName: String) : IntentResolution
  data object Chooser : IntentResolution
  data object None : IntentResolution
}

sealed interface PlaybackPlan {
  data class Already(val session: SessionView) : PlaybackPlan
  data class Session(val session: SessionView) : PlaybackPlan
  data object Intent : PlaybackPlan
  /** Spotify with the account connected: its own link, found through the Web API. */
  data object Link : PlaybackPlan
  /** No playback mechanism: the app's search instead, with the reason. */
  data class Search(val reason: PlaybackFailure) : PlaybackPlan
  data class Refuse(val reason: PlaybackFailure) : PlaybackPlan
}

object MediaPlaybackPlanner {
  /**
   * The first mechanism, from the state before. The app's own session when it declares `playFromSearch`: it is the
   * most direct way and leaves the screen as it is; the intent otherwise, which also starts a closed app. What already
   * plays and matches is never sent again (a track is not restarted). [installed] null: no app was named.
   */
  fun choose(command: PhoneCommand.MusicSearch, reading: PlaybackReading, installed: Boolean?, intent: IntentResolution,
    linked: Boolean = false): PlaybackPlan {
    if (installed == false) return PlaybackPlan.Refuse(PlaybackFailure.NOT_INSTALLED)
    val target = command.app?.packageName ?: (intent as? IntentResolution.App)?.packageName
    val own = if (target == null) emptyList() else reading.of(target)
    own.firstOrNull { it.playing && PlaybackMatcher.match(command, it) == PlaybackMatcher.Match.MATCH }?.let { return PlaybackPlan.Already(it) }
    // Spotify takes neither `playFromSearch` nor the intent from Insto (it only shows its search): its link, when it can.
    if (linked && target == MediaApp.SPOTIFY.packageName) return PlaybackPlan.Link
    (own.firstOrNull { it.canPlayFromSearch && it.playing } ?: own.firstOrNull { it.canPlayFromSearch })?.let { return PlaybackPlan.Session(it) }
    if (intent != IntentResolution.None) return PlaybackPlan.Intent
    if (command.app == null) return PlaybackPlan.Refuse(PlaybackFailure.INTENT_UNRESOLVED)
    return PlaybackPlan.Search(if (own.isNotEmpty()) PlaybackFailure.UNSUPPORTED else PlaybackFailure.INTENT_UNRESOLVED)
  }
}

/**
 * What was sent, kept in the result's `executionData` (`"playback"`): the follow-up and the verdict read it, and it is
 * the diagnosis of the request. No title or query is kept in it: only codes, states and a folded track key.
 */
data class PlaybackDispatch(
  val id: Long,
  val target: String?,
  val mechanism: PlaybackMechanism,
  val access: Boolean,
  val intent: String,
  val installed: Boolean?,
  val baselineState: Int?,
  val baselineTrack: String,
  val sessions: Int,
  val fromSearch: Boolean,
  val at: Long,
  val searchOpened: Boolean = false,
) {
  /** Whether there is anything to wait for: a mechanism sent that a session may confirm. */
  val awaits: Boolean get() = mechanism == PlaybackMechanism.SESSION || mechanism == PlaybackMechanism.INTENT ||
    mechanism == PlaybackMechanism.LINK

  fun json(): JSONObject = JSONObject().put("id", id).put("target", target ?: JSONObject.NULL).put("mechanism", mechanism.code)
    .put("access", access).put("intent", intent).put("installed", installed ?: JSONObject.NULL)
    .put("baselineState", baselineState ?: JSONObject.NULL).put("baselineTrack", baselineTrack).put("sessions", sessions)
    .put("fromSearch", fromSearch).put("at", at).put("searchOpened", searchOpened)

  /** The `executionData` of the result: the app touched (as [MediaNow.data]) and this dispatch. */
  fun data(): String = JSONObject().apply { target?.let { put("media", it) } }.put("playback", json()).toString()

  companion object {
    fun of(executionData: String?): PlaybackDispatch? = executionData?.let {
      runCatching {
        val o = JSONObject(it).getJSONObject("playback")
        PlaybackDispatch(o.getLong("id"), o.optString("target").takeUnless { o.isNull("target") || it.isBlank() },
          PlaybackMechanism.entries.first { m -> m.code == o.getString("mechanism") }, o.getBoolean("access"), o.getString("intent"),
          if (o.isNull("installed")) null else o.getBoolean("installed"),
          if (o.isNull("baselineState")) null else o.getInt("baselineState"), o.getString("baselineTrack"), o.getInt("sessions"),
          o.getBoolean("fromSearch"), o.getLong("at"), o.optBoolean("searchOpened"))
      }.getOrNull()
    }
  }
}

/** The one other mechanism a request may try when the first did nothing. */
enum class PlaybackRecovery { SESSION, INTENT }

object PlaybackRecoveryPolicy {
  /** How long the first mechanism has, after it was sent, before another is tried. */
  const val GRACE_MILLIS = 2_500L
  /** And after the app's session appeared (a cold start): the app may still be about to play by itself. */
  const val SESSION_GRACE_MILLIS = 1_500L

  /**
   * At most once, and only while the app reports no playback at all: whatever plays or loads is never interrupted, even
   * if it started late or is not what was asked. After the intent (a cold start), the session that appeared, when it
   * declares `playFromSearch`; after the session's order, the intent, when it resolves. Null: nothing to try (yet).
   */
  fun next(dispatch: PlaybackDispatch, reading: PlaybackReading?, elapsed: Long, sinceSession: Long?, recovered: Boolean,
    intentResolves: Boolean): PlaybackRecovery? {
    if (recovered || reading == null || !reading.access || elapsed < GRACE_MILLIS) return null
    val own = reading.of(dispatch.target)
    if (dispatch.target == null || own.any { it.playing || it.starting || it.state == PlaybackStates.ERROR }) return null
    return when (dispatch.mechanism) {
      PlaybackMechanism.INTENT -> if (own.any { it.canPlayFromSearch } && (sinceSession ?: 0L) >= SESSION_GRACE_MILLIS)
        PlaybackRecovery.SESSION else null
      PlaybackMechanism.SESSION -> if (intentResolves) PlaybackRecovery.INTENT else null
      else -> null
    }
  }
}

/** The verdict of a playback request, in the verifier's own terms ([Observation]); no second system of outcomes. */
object PlaybackVerification {
  /**
   * VERIFIED: the app plays and what plays is what was asked. INDETERMINATE: it plays (or loads) but what plays cannot
   * be confirmed. NOT_OBSERVABLE: sent, but nothing can be read (no access, no session). NOT_ACHIEVED: it did not start,
   * reported an error, or kept playing something else. Spotify «playing» alone is never a success.
   */
  fun judge(command: PhoneCommand.MusicSearch, dispatch: PlaybackDispatch, after: PlaybackReading?): Observation =
    evaluate(command, dispatch, after).observation

  /** The verdict and, when it did not play, the cause, for the diagnosis. */
  data class Judged(val observation: Observation, val failure: PlaybackFailure?)

  fun evaluate(command: PhoneCommand.MusicSearch, dispatch: PlaybackDispatch, after: PlaybackReading?): Judged {
    val app = appName(command, dispatch)
    val what = MusicRequestText.what(command)
    fun result(verdict: OutcomeVerdict, failure: PlaybackFailure?, detail: String, attribution: ExecutionAttribution? = null) =
      Judged(Observation(verdict, attribution, detail), failure)
    val unverifiable = "Envié la solicitud a $app, pero no pude verificar la reproducción."
    if (after == null || !after.access) return result(OutcomeVerdict.NOT_OBSERVABLE, PlaybackFailure.NO_ACCESS,
      "Envié la solicitud a $app, pero necesito acceso a las sesiones multimedia para verificar la reproducción.")
    val session = after.of(dispatch.target).firstOrNull { it.playing && PlaybackMatcher.match(command, it) == PlaybackMatcher.Match.MATCH }
      ?: after.best(dispatch.target)
      ?: return result(OutcomeVerdict.NOT_OBSERVABLE, PlaybackFailure.NO_SESSION, unverifiable)
    // No app named and nothing of it plays: which session would be its is unknown.
    if (dispatch.target == null && !session.playing && !session.starting)
      return result(OutcomeVerdict.NOT_OBSERVABLE, PlaybackFailure.NO_SESSION, unverifiable)
    val now = "«${session.title?.takeIf { it.isNotBlank() } ?: "sin título"}»" + session.artist?.takeIf { it.isNotBlank() }?.let { " de $it" }.orEmpty()
    return when {
      session.state == PlaybackStates.ERROR -> result(OutcomeVerdict.NOT_ACHIEVED, PlaybackFailure.NOT_STARTED, "$app informó un error y no reprodujo $what.")
      session.starting -> result(OutcomeVerdict.INDETERMINATE, PlaybackFailure.UNVERIFIABLE,
        "$app está cargando la reproducción; todavía no pude confirmar que sea $what.")
      !session.playing -> result(OutcomeVerdict.NOT_ACHIEVED, PlaybackFailure.NOT_STARTED, "$app no inició la reproducción.")
      else -> when (PlaybackMatcher.match(command, session)) {
        PlaybackMatcher.Match.MATCH -> result(OutcomeVerdict.VERIFIED, null, "Reproduciendo $now en ${appName(command, dispatch, session)}.",
          if (dispatch.baselineState == PlaybackStates.PLAYING && dispatch.baselineTrack == session.track) ExecutionAttribution.ALREADY
          else ExecutionAttribution.CAUSED)
        PlaybackMatcher.Match.UNKNOWN -> result(OutcomeVerdict.INDETERMINATE, PlaybackFailure.UNVERIFIABLE,
          "$app está reproduciendo, pero no informa qué suena: no pude confirmar que sea $what.")
        PlaybackMatcher.Match.PARTIAL -> result(OutcomeVerdict.INDETERMINATE, PlaybackFailure.UNVERIFIABLE,
          "$app está reproduciendo $now; no pude confirmar que sea $what.")
        PlaybackMatcher.Match.NONE -> when {
          // The same track as before: the order was not taken.
          dispatch.baselineState == PlaybackStates.PLAYING && dispatch.baselineTrack == session.track ->
            result(OutcomeVerdict.NOT_ACHIEVED, PlaybackFailure.WRONG_CONTENT, "$app siguió con $now; no cambió a $what.")
          // What was asked names something precise and none of it plays.
          command.kind in setOf(MusicKind.ARTIST, MusicKind.TRACK, MusicKind.ALBUM) ->
            result(OutcomeVerdict.NOT_ACHIEVED, PlaybackFailure.WRONG_CONTENT, "$app está reproduciendo otra cosa: $now.")
          // A genre, a mood or a playlist cannot be read in a track: playing, not confirmed.
          else -> result(OutcomeVerdict.INDETERMINATE, PlaybackFailure.UNVERIFIABLE, "$app está reproduciendo $now; no pude confirmar que sea $what.")
        }
      }
    }
  }

  fun appName(command: PhoneCommand.MusicSearch, dispatch: PlaybackDispatch? = null, session: SessionView? = null): String =
    command.app?.label ?: MediaApp.entries.firstOrNull { it.packageName == (session?.packageName ?: dispatch?.target) }?.label
      ?: "la app de música"

  /** The lookup did not end in a link Spotify opened: what failed, and the search that was shown instead. */
  fun linkFallback(command: PhoneCommand.MusicSearch, step: LinkStep.Fallback): Judged {
    val what = MusicRequestText.what(command)
    val (failure, reason) = when (val lookup = step.lookup) {
      LinkLookup.NotFound -> PlaybackFailure.LINK_NOT_FOUND to "No encontré $what en Spotify."
      LinkLookup.Expired, LinkLookup.Unlinked -> PlaybackFailure.LINK_ACCOUNT to
        "La conexión con tu cuenta de Spotify venció o se quitó: volvé a conectarla en Ajustes › Spotify."
      is LinkLookup.Found -> PlaybackFailure.DISPATCH to "Encontré $what, pero Android no me dejó abrirlo en Spotify."
      is LinkLookup.Failed -> PlaybackFailure.LINK_FAILED to when (lookup.code) {
        "acceso_denegado" -> "Spotify rechazó la consulta: revisá que tu cuenta figure en «User Management» de tu app de Spotify y que la cuenta dueña sea Premium."
        "cuota" -> "Spotify limitó las consultas por un rato; probá en unos minutos."
        else -> "No pude consultar a Spotify (sin conexión o sin respuesta)."
      }
    }
    val shown = if (step.searchShown) " Te abrí la búsqueda de ${command.query}; desde ahí Spotify no reproduce solo." else ""
    return Judged(Observation(OutcomeVerdict.NOT_ACHIEVED, detail = reason + shown), failure)
  }

  /** A wait cut short by a newer media order: Insto stops; what was already handed to the app cannot be taken back. */
  fun cancelled(command: PhoneCommand.MusicSearch, dispatch: PlaybackDispatch): Observation = Observation(OutcomeVerdict.INDETERMINATE,
    detail = "Dejé de seguir el pedido a ${appName(command, dispatch)} porque llegó otra orden multimedia; lo ya enviado no se puede retirar.")
}

/**
 * The media order that counts (1.50.0). A playback request is followed for a few seconds after it is sent; a newer
 * media order (a pause, another title, a tap on the card) makes it stale at once: its follow-up stops, it never tries
 * another mechanism, never opens a search, never touches the session again. Process memory only.
 */
object MediaPlaybackGate {
  private val generation = AtomicLong()
  private val listeners = CopyOnWriteArraySet<() -> Unit>()
  @Volatile var lastReason: String? = null
    private set

  /** A new playback request: it is now the current one, and any earlier one is stale. */
  fun begin(): Long = generation.incrementAndGet().also { lastReason = null; signal() }

  fun current(id: Long): Boolean = generation.get() == id

  /** Any other media order. [reason] is kept for the diagnosis of the request it cut short. */
  fun supersede(reason: String) {
    generation.incrementAndGet()
    lastReason = reason
    signal()
  }

  /** Calls [onChange] whenever the current request changes, until the handle is closed. */
  fun listen(onChange: () -> Unit): AutoCloseable {
    listeners += onChange
    return AutoCloseable { listeners -= onChange }
  }

  private fun signal() = listeners.forEach { runCatching { it() } }
}

/**
 * The diagnosis of one request, stage by stage, with how long each took: what was understood, which mechanism, how the
 * intent resolved, what the sessions said, the recovery and the verdict. Codes and numbers only: no title, no query.
 */
class PlaybackTrace(private val clock: () -> Long) {
  private val started = clock()
  private var last = started
  private val stages = mutableListOf<String>()

  fun stage(name: String, value: Any?) {
    val now = clock()
    stages += "$name=$value(${now - last}ms)"
    last = now
  }

  fun line(): String = stages.joinToString(" ") + " total=${clock() - started}ms"
}

/** How a [PlaybackMechanism.LINK] request ended in the background. */
sealed interface LinkStep {
  data class Opened(val link: SpotifyLink) : LinkStep
  /** No link opened: the lookup's answer, and whether the intent showed Spotify's search instead. */
  data class Fallback(val lookup: LinkLookup, val searchShown: Boolean) : LinkStep
  /** A newer media order arrived first: nothing was opened. */
  data object Cancelled : LinkStep
}

/** The link lookups of this process, by dispatch id, for the follow-up to wait on. Only the last few are kept. */
object PlaybackLinks {
  private val pending = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<LinkStep>>()

  fun open(id: Long): kotlinx.coroutines.CompletableDeferred<LinkStep> = kotlinx.coroutines.CompletableDeferred<LinkStep>().also { step ->
    pending[id] = step
    pending.keys.filter { it < id - 8 }.forEach { pending.remove(it) }
  }

  fun of(id: Long): kotlinx.coroutines.CompletableDeferred<LinkStep>? = pending[id]
}
