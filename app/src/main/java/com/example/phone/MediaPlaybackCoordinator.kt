package com.example.phone

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import com.example.BackgroundScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What [MediaPlaybackCoordinator] needs from Android: the media sessions, the package manager and the activity
 * manager. Tests give it a double; [AndroidMediaPlaybackPort] is the real one.
 */
interface MediaPlaybackPort {
  /** The sessions now; [PlaybackReading.access] false without notification access. */
  fun read(): PlaybackReading
  fun installed(packageName: String): Boolean
  fun resolve(spec: NativeIntentSpec): IntentResolution
  /** False when Android refused it: no activity, or one Insto may not start. */
  fun startIntent(spec: NativeIntentSpec): Boolean
  /** `playFromSearch` on [packageName]'s session that declares it; false without one or when it throws. */
  fun playFromSearch(packageName: String, query: String, extras: Map<String, String>): Boolean
  /** The app's own search for [query] (its search page), never presented as playback. */
  fun openSearch(app: MediaApp, query: String): Boolean
  /** Android's change signals for [packageName]'s sessions (state, track, sessions coming and going); null: none. */
  fun watch(packageName: String?, onChange: () -> Unit): AutoCloseable?
  /** Monotonic milliseconds. */
  fun now(): Long
  /** One line of diagnosis, without user text. */
  fun log(line: String)
  /** Whether the person connected their Spotify account (Ajustes › Spotify). */
  fun linked(): Boolean = false
  /** Which Spotify item [command] names (Web API). Never throws, except to cancel the caller. */
  suspend fun lookup(command: PhoneCommand.MusicSearch): LinkLookup = LinkLookup.Unlinked
  /** Opens [uri] (`spotify:…`) in [packageName]; false when Android refused it. */
  fun openLink(uri: String, packageName: String): Boolean = false
}

/**
 * Playing what was asked (1.50.0). [start] reads the sessions, chooses the native mechanism ([MediaPlaybackPlanner]),
 * sends it once and returns at once: a handoff, never «done». [follow] is the check, run by the existing verifier off
 * the main thread ([AndroidActionOutcomeVerifier.settle] for the panel, workflows and chains; [AndroidActionOutcomeVerifier.verify]
 * for Instinct): it waits for the session's own signals, ends as soon as the playback is confirmed, tries at most one
 * other mechanism when the app reported no playback at all, and gives its verdict within [PLAYBACK_MILLIS]. A newer
 * media order ([MediaPlaybackGate]) stops it at once.
 */
class MediaPlaybackCoordinator(private val port: MediaPlaybackPort, private val scope: CoroutineScope = BackgroundScope.scope) {
  fun start(command: PhoneCommand.MusicSearch): PhoneActionResult {
    val trace = PlaybackTrace(port::now)
    val spec = NativeIntentSpec.forCommand(command)
      ?: return PhoneActionResult("No pude preparar ese pedido de música.", outcome = PhoneActionOutcome.REJECTED)
    trace.stage("pedido", "${command.kind.name.lowercase()}/${command.app?.name?.lowercase() ?: "sin_app"}")
    val reading = runCatching { port.read() }.getOrDefault(PlaybackReading.NO_ACCESS)
    val installed = command.app?.let { app -> runCatching { port.installed(app.packageName) }.getOrDefault(true) }
    val intent = runCatching { port.resolve(spec) }.getOrDefault(IntentResolution.None)
    val target = command.app?.packageName ?: (intent as? IntentResolution.App)?.packageName
    val own = reading.of(target)
    trace.stage("estado", "acceso:${reading.access} sesiones:${own.size}/${reading.sessions.size} " +
      "desde_busqueda:${own.any { it.canPlayFromSearch }} estado:${reading.best(target)?.state ?: "-"}")
    trace.stage("resolucion", "${code(intent)} instalada:${installed ?: "-"}")
    val linked = target == MediaApp.SPOTIFY.packageName && installed != false && runCatching { port.linked() }.getOrDefault(false)
    trace.stage("cuenta", if (target == MediaApp.SPOTIFY.packageName) linked else "-")
    val plan = MediaPlaybackPlanner.choose(command, reading, installed, intent, linked)
    val id = MediaPlaybackGate.begin()
    val baseline = reading.best(target)
    fun dispatch(mechanism: PlaybackMechanism, searchOpened: Boolean = false) = PlaybackDispatch(id, target, mechanism, reading.access,
      code(intent), installed, baseline?.state, baseline?.track.orEmpty(), own.size, own.any { it.canPlayFromSearch }, port.now(), searchOpened)
    val app = PlaybackVerification.appName(command, dispatch(PlaybackMechanism.NONE))
    val what = MusicRequestText.what(command)
    val extras = MediaPlaybackExtras.of(command)

    fun sent(mechanism: PlaybackMechanism): PhoneActionResult {
      trace.stage("mecanismo", mechanism.code)
      // Spotify without the account only shows its search: said now, not only after the check.
      val unlinked = if (target == MediaApp.SPOTIFY.packageName && mechanism != PlaybackMechanism.LINK)
        " Spotify solo va a mostrar la búsqueda: para que reproduzca, conectá tu cuenta en Ajustes › Spotify." else ""
      return PhoneActionResult("Le pedí a $app que reproduzca $what.$unlinked", outcome = PhoneActionOutcome.HANDOFF,
        launchedAppPackage = target.takeIf { mechanism == PlaybackMechanism.INTENT || mechanism == PlaybackMechanism.LINK },
        executionData = dispatch(mechanism).data())
    }
    fun search(reason: PlaybackFailure): PhoneActionResult {
      val chosen = command.app ?: return refuse(reason, app, trace)
      val opened = runCatching { port.openSearch(chosen, command.query) }.getOrDefault(false)
      trace.stage("busqueda", "${reason.code} abierta:$opened")
      val unsupported = "$app no admite esta orden de reproducción directa."
      // Never a playback: the search is offered, the request failed.
      return PhoneActionResult(if (opened) "$unsupported Te abrí la búsqueda de ${command.query}." else unsupported,
        outcome = PhoneActionOutcome.REJECTED, launchedAppPackage = chosen.packageName.takeIf { opened },
        executionData = dispatch(PlaybackMechanism.SEARCH, opened).data())
    }
    fun viaIntent(): PhoneActionResult? = if (intent != IntentResolution.None && runCatching { port.startIntent(spec) }.getOrDefault(false))
      sent(PlaybackMechanism.INTENT) else null
    fun viaSession(): PhoneActionResult? = if (target != null && own.any { it.canPlayFromSearch } &&
      runCatching { port.playFromSearch(target, command.query, extras) }.getOrDefault(false)) sent(PlaybackMechanism.SESSION) else null

    /**
     * The lookup needs the network, and this runs on the caller's thread (often the main one): it goes on in [scope]
     * and opens the link only if no newer media order arrived meanwhile. Anything but a link opened ends in the intent,
     * which at least shows Spotify's search; [follow] reads which one it was.
     */
    fun viaLink(): PhoneActionResult {
      val step = PlaybackLinks.open(id)
      val app = target!!
      scope.launch {
        val lookup = try {
          withTimeoutOrNull(LOOKUP_MILLIS) { port.lookup(command) } ?: LinkLookup.Failed("tiempo")
        } catch (e: CancellationException) {
          step.complete(LinkStep.Cancelled)
          throw e
        } catch (_: Exception) {
          LinkLookup.Failed("respuesta")
        }
        val ended = when {
          !MediaPlaybackGate.current(id) -> LinkStep.Cancelled
          lookup is LinkLookup.Found && runCatching { port.openLink(lookup.link.uri, app) }.getOrDefault(false) -> LinkStep.Opened(lookup.link)
          else -> LinkStep.Fallback(lookup, MediaPlaybackGate.current(id) && runCatching { port.startIntent(spec) }.getOrDefault(false))
        }
        step.complete(ended)
        port.log("playback#$id enlace: ${linkCode(lookup)} -> " + when (ended) {
          is LinkStep.Opened -> "abierto"
          is LinkStep.Fallback -> "busqueda:${ended.searchShown}"
          LinkStep.Cancelled -> "cancelado"
        })
      }
      return sent(PlaybackMechanism.LINK)
    }

    val result = when (plan) {
      is PlaybackPlan.Already -> {
        trace.stage("mecanismo", PlaybackMechanism.ALREADY.code)
        val now = "«${plan.session.title ?: what}»" + plan.session.artist?.let { " de $it" }.orEmpty()
        PhoneActionResult("Ya está sonando $now en $app.", verifiedLocally = true, executionData = dispatch(PlaybackMechanism.ALREADY).data())
      }
      is PlaybackPlan.Session -> viaSession() ?: viaIntent() ?: search(PlaybackFailure.DISPATCH)
      PlaybackPlan.Intent -> viaIntent() ?: viaSession() ?: search(PlaybackFailure.DISPATCH)
      PlaybackPlan.Link -> viaLink()
      is PlaybackPlan.Search -> search(plan.reason)
      is PlaybackPlan.Refuse -> refuse(plan.reason, app, trace)
    }
    port.log("playback#$id envío: ${trace.line()} -> ${result.outcome.name.lowercase()}")
    return result
  }

  private fun refuse(reason: PlaybackFailure, app: String, trace: PlaybackTrace): PhoneActionResult {
    trace.stage("rechazo", reason.code)
    return PhoneActionResult(when (reason) {
      PlaybackFailure.NOT_INSTALLED -> "La app $app no está instalada en este teléfono."
      else -> "No hay una aplicación de música que acepte pedidos de reproducción."
    }, outcome = PhoneActionOutcome.REJECTED)
  }

  /**
   * The check of a request [start] sent: suspends until what plays is confirmed, or [budgetMillis] after it was sent.
   * Waits on Android's signals (polls only when it cannot listen); cancelling the caller stops listening at once.
   */
  suspend fun follow(command: PhoneCommand.MusicSearch, result: PhoneActionResult, budgetMillis: Long = PLAYBACK_MILLIS): Observation {
    val dispatch = PlaybackDispatch.of(result.executionData)
      ?: return ActionOutcomeRules.judge(command, null, null, result)
    val trace = PlaybackTrace(port::now)
    fun read() = runCatching { port.read() }.getOrNull()
    var link: SpotifyLink? = null
    if (dispatch.mechanism == PlaybackMechanism.LINK) {
      val step = PlaybackLinks.of(dispatch.id)?.let { pending ->
        withTimeoutOrNull((dispatch.at + budgetMillis - port.now()).coerceAtLeast(1L)) { pending.await() }
      }
      trace.stage("enlace", when (step) {
        is LinkStep.Opened -> "abierto"
        is LinkStep.Fallback -> linkCode(step.lookup)
        LinkStep.Cancelled -> "cancelado"
        null -> "sin_respuesta"
      })
      when (step) {
        LinkStep.Cancelled -> return cancelled(command, dispatch, trace)
        is LinkStep.Fallback -> return finish(dispatch, PlaybackVerification.linkFallback(command, step), trace)
        null -> return finish(dispatch, PlaybackVerification.Judged(Observation(OutcomeVerdict.NOT_OBSERVABLE,
          detail = "Le pedí a Spotify que reproduzca ${MusicRequestText.what(command)}, pero no supe si encontró qué abrir."),
          PlaybackFailure.UNVERIFIABLE), trace)
        is LinkStep.Opened -> link = step.link
      }
    }
    // What plays should be what was opened: the track found, when it was one.
    val asked = link?.asCommand(command) ?: command
    if (!dispatch.awaits || !dispatch.access) {
      if (!dispatch.awaits) return ActionOutcomeRules.judge(command, null, null, result)
      val unread = link?.let { found ->
        PlaybackVerification.Judged(Observation(OutcomeVerdict.NOT_OBSERVABLE, detail = "Abrí ${opened(command, found)} en Spotify; " +
          "para confirmar que suena necesito el acceso a notificaciones de «Insto · control multimedia»."), PlaybackFailure.NO_ACCESS)
      }
      return finish(dispatch, unread ?: hint(dispatch, PlaybackVerification.evaluate(command, dispatch, read())), trace)
    }
    val signals = Channel<Unit>(Channel.CONFLATED)
    val handle = runCatching { port.watch(dispatch.target) { signals.trySend(Unit) } }.getOrNull()
    val gate = MediaPlaybackGate.listen { signals.trySend(Unit) }
    trace.stage("observacion", if (handle != null) "callbacks" else "lectura_periodica")
    var recovered = false
    var sessionSince: Long? = null
    var lastState: Int? = dispatch.baselineState
    try {
      while (true) {
        if (!MediaPlaybackGate.current(dispatch.id)) return cancelled(command, dispatch, trace)
        val now = port.now()
        val reading = read()
        val own = reading?.of(dispatch.target).orEmpty()
        if (sessionSince == null && own.isNotEmpty()) {
          sessionSince = now
          trace.stage("sesion", "aparecio desde_busqueda:${own.any { it.canPlayFromSearch }}")
        }
        val state = reading?.best(dispatch.target)?.state
        if (state != lastState) { trace.stage("estado", state ?: "-"); lastState = state }
        val judged = PlaybackVerification.evaluate(asked, dispatch, reading)
        if (judged.observation.verdict == OutcomeVerdict.VERIFIED) return finish(dispatch, judged, trace)
        val elapsed = now - dispatch.at
        if (elapsed >= budgetMillis) break
        PlaybackRecoveryPolicy.next(dispatch, reading, elapsed, sessionSince?.let { now - it }, recovered, dispatch.intent != "none")?.let { recovery ->
          recovered = true
          if (!MediaPlaybackGate.current(dispatch.id)) return cancelled(command, dispatch, trace)
          val done = runCatching {
            when (recovery) {
              PlaybackRecovery.SESSION -> port.playFromSearch(dispatch.target!!, command.query, MediaPlaybackExtras.of(command))
              PlaybackRecovery.INTENT -> NativeIntentSpec.forCommand(command)?.let(port::startIntent) == true
            }
          }.getOrDefault(false)
          trace.stage("recuperacion", "${recovery.name.lowercase()} enviada:$done motivo:sin_reproduccion")
          continue
        }
        val due = listOfNotNull(dispatch.at + budgetMillis,
          if (recovered) null else maxOf(dispatch.at + PlaybackRecoveryPolicy.GRACE_MILLIS,
            (sessionSince ?: Long.MAX_VALUE / 2) + PlaybackRecoveryPolicy.SESSION_GRACE_MILLIS)).min()
        val wait = (due - now).coerceAtLeast(1L).let { if (handle == null) minOf(it, OutcomeSettling.POLL_MILLIS) else it }
        withTimeoutOrNull(wait) { signals.receive() }
      }
      if (!MediaPlaybackGate.current(dispatch.id)) return cancelled(command, dispatch, trace)
      var judged = PlaybackVerification.evaluate(asked, dispatch, read())
      // Sent through the session only, nothing opened on screen and nothing played: the app's search, once.
      val uiShown = dispatch.mechanism == PlaybackMechanism.INTENT || dispatch.mechanism == PlaybackMechanism.LINK ||
        recovered && dispatch.mechanism == PlaybackMechanism.SESSION
      val app = command.app
      if (judged.failure == PlaybackFailure.NOT_STARTED && !uiShown && app != null && MediaPlaybackGate.current(dispatch.id)) {
        val opened = runCatching { port.openSearch(app, command.query) }.getOrDefault(false)
        trace.stage("busqueda", "abierta:$opened")
        if (opened) judged = judged.copy(observation = judged.observation.copy(
          detail = "${judged.observation.detail.trimEnd('.')}. Te abrí la búsqueda de ${command.query} en ${app.label}."))
      }
      return finish(dispatch, hint(dispatch, judged), trace)
    } finally {
      runCatching { handle?.close() }
      gate.close()
      signals.close()
    }
  }

  private fun cancelled(command: PhoneCommand.MusicSearch, dispatch: PlaybackDispatch, trace: PlaybackTrace): Observation {
    trace.stage("cancelada", MediaPlaybackGate.lastReason?.replace(' ', '_') ?: "nueva_orden")
    port.log("playback#${dispatch.id} verificación: ${trace.line()} -> ${PlaybackFailure.CANCELLED.code}")
    return PlaybackVerification.cancelled(command, dispatch)
  }

  private fun finish(dispatch: PlaybackDispatch, judged: PlaybackVerification.Judged, trace: PlaybackTrace): Observation {
    trace.stage("veredicto", judged.observation.verdict.name.lowercase())
    port.log("playback#${dispatch.id} verificación: ${trace.line()} -> ${judged.failure?.code ?: "confirmada"}")
    return judged.observation
  }

  /** «Billordo» as it was found: «Tema» de Billordo, or the album or playlist. */
  private fun opened(command: PhoneCommand.MusicSearch, link: SpotifyLink): String = when {
    link.uri.startsWith("spotify:track:") && !link.title.isNullOrBlank() -> "«${link.title}»" + link.artist?.let { " de $it" }.orEmpty()
    else -> MusicRequestText.what(command)
  }

  /**
   * Spotify asked without the account, and it did not play: it does not take these orders from other apps (it only
   * shows its search), so the verdict says how to make it play.
   */
  private fun hint(dispatch: PlaybackDispatch, judged: PlaybackVerification.Judged): PlaybackVerification.Judged {
    if (dispatch.target != MediaApp.SPOTIFY.packageName || dispatch.mechanism == PlaybackMechanism.LINK ||
      judged.observation.verdict == OutcomeVerdict.VERIFIED) return judged
    return judged.copy(observation = judged.observation.copy(detail = "${judged.observation.detail.trimEnd('.')}. " +
      "Spotify no reproduce lo que le piden otras apps: para que lo haga, conectá tu cuenta en Ajustes › Spotify."))
  }

  private fun linkCode(lookup: LinkLookup): String = when (lookup) {
    is LinkLookup.Found -> "encontrado"
    LinkLookup.NotFound -> "sin_resultado"
    LinkLookup.Unlinked -> "sin_cuenta"
    LinkLookup.Expired -> "cuenta_vencida"
    is LinkLookup.Failed -> lookup.code
  }

  private fun code(intent: IntentResolution): String = when (intent) {
    is IntentResolution.App -> "app"
    IntentResolution.Chooser -> "selector"
    IntentResolution.None -> "none"
  }

  companion object {
    /**
     * The whole check, from the moment the order was sent: under 8 s. A closed app needs a few seconds to start and
     * publish its session; a longer wait would only delay a verdict nobody is waiting for any more.
     */
    const val PLAYBACK_MILLIS = 7_500L

    /** The Web API lookup (one or two searches): what remains of [PLAYBACK_MILLIS] is for Spotify to start. */
    const val LOOKUP_MILLIS = 3_500L

    fun android(context: Context) = MediaPlaybackCoordinator(AndroidMediaPlaybackPort(context.applicationContext))
  }
}

/** The real [MediaPlaybackPort]: media sessions (with notification access), the package manager and the activities. */
internal class AndroidMediaPlaybackPort(private val context: Context) : MediaPlaybackPort {
  override fun read(): PlaybackReading {
    val sessions = MediaNow.sessions(context) ?: return PlaybackReading.NO_ACCESS
    return PlaybackReading(true, sessions.filter { it.packageName != context.packageName }.map { controller ->
      val metadata = controller.metadata
      val state = controller.playbackState
      SessionView(controller.packageName, state?.state, state?.actions ?: 0L,
        metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
        metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
        metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM))
    })
  }

  /** Spotify and YouTube are declared in the manifest's `<queries>`: «not found» means not installed, not hidden. */
  @Suppress("DEPRECATION")
  override fun installed(packageName: String): Boolean =
    runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess

  override fun resolve(spec: NativeIntentSpec): IntentResolution {
    val component = intent(spec).resolveActivity(context.packageManager) ?: return IntentResolution.None
    // Several apps and none asked: Android's chooser resolves it, not an app.
    return if (spec.preferredPackage == null && component.packageName == "android") IntentResolution.Chooser
      else IntentResolution.App(component.packageName)
  }

  override fun startIntent(spec: NativeIntentSpec): Boolean = try {
    context.startActivity(intent(spec))
    true
  } catch (_: ActivityNotFoundException) {
    false
  } catch (_: SecurityException) {
    false
  }

  override fun playFromSearch(packageName: String, query: String, extras: Map<String, String>): Boolean = runCatching {
    val own = MediaNow.sessions(context)?.filter { it.packageName == packageName && (it.playbackState?.actions ?: 0L) and PlaybackStates.ACTION_PLAY_FROM_SEARCH != 0L }
    val session = own?.firstOrNull { it.playbackState?.state == PlaybackStates.PLAYING } ?: own?.firstOrNull() ?: return false
    session.transportControls.playFromSearch(query, Bundle().apply { extras.forEach { (key, value) -> putString(key, value) } })
    LastMediaStore.remember(context, session)
    true
  }.getOrDefault(false)

  override fun openSearch(app: MediaApp, query: String): Boolean {
    val search = when (app) {
      MediaApp.SPOTIFY -> PhoneCommand.SpotifySearch(query)
      MediaApp.YOUTUBE -> PhoneCommand.YouTubeSearch(query)
    }
    return runCatching { EverydayActionExecutor(context).execute(search).outcome == PhoneActionOutcome.HANDOFF }.getOrDefault(false)
  }

  override fun watch(packageName: String?, onChange: () -> Unit): AutoCloseable? =
    AndroidActionOutcomeVerifier(context).watchMedia(packageName, onChange)

  override fun now(): Long = SystemClock.elapsedRealtime()

  override fun linked(): Boolean = SpotifyAccount(context).linked()

  override suspend fun lookup(command: PhoneCommand.MusicSearch): LinkLookup = SpotifyAccount(context).lookup(command)

  override fun openLink(uri: String, packageName: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
  } catch (_: ActivityNotFoundException) {
    false
  } catch (_: SecurityException) {
    false
  }

  override fun log(line: String) {
    runCatching { android.util.Log.i("InstoPlayback", line) }
  }

  private fun intent(spec: NativeIntentSpec): Intent = Intent(spec.action).apply {
    if (spec.dataUri != null || spec.mimeType != null) setDataAndType(spec.dataUri?.let(Uri::parse), spec.mimeType)
    spec.stringExtras.forEach { (key, value) -> putExtra(key, value) }
    setPackage(spec.preferredPackage)
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
}
