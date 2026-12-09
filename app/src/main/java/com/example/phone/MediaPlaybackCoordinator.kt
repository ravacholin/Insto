package com.example.phone

import android.app.ActivityManager
import android.app.KeyguardManager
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
  /** 1.56.0: [progress] gets the card's intermediate states (searching, preparing, waiting for Spotify, recovering). */
  suspend fun spotify(command: PhoneCommand, progress: (String) -> Unit = {}): Observation =
    Observation(OutcomeVerdict.NOT_ACHIEVED, detail = SpotifyProblem.UNLINKED.label)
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
    val id = MediaPlaybackGate.begin()
    if (command.app == MediaApp.SPOTIFY) return spotify(command, id)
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
    if (target == MediaApp.SPOTIFY.packageName) return spotify(command, id)
    val plan = MediaPlaybackPlanner.choose(command, reading, installed, intent)
    val baseline = reading.best(target)
    fun dispatch(mechanism: PlaybackMechanism, searchOpened: Boolean = false) = PlaybackDispatch(id, target, mechanism, reading.access,
      code(intent), installed, baseline?.state, baseline?.track.orEmpty(), own.size, own.any { it.canPlayFromSearch }, port.now(), searchOpened)
    val app = PlaybackVerification.appName(command, dispatch(PlaybackMechanism.NONE))
    val what = MusicRequestText.what(command)
    val extras = MediaPlaybackExtras.of(command)

    fun sent(mechanism: PlaybackMechanism): PhoneActionResult {
      trace.stage("mecanismo", mechanism.code)
      return PhoneActionResult("Le pedí a $app que reproduzca $what.", outcome = PhoneActionOutcome.HANDOFF,
        launchedAppPackage = target.takeIf { mechanism == PlaybackMechanism.INTENT },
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

    val result = when (plan) {
      is PlaybackPlan.Already -> {
        trace.stage("mecanismo", PlaybackMechanism.ALREADY.code)
        val now = "«${plan.session.title ?: what}»" + plan.session.artist?.let { " de $it" }.orEmpty()
        PhoneActionResult("Ya está sonando $now en $app.", verifiedLocally = true, executionData = dispatch(PlaybackMechanism.ALREADY).data())
      }
      is PlaybackPlan.Session -> viaSession() ?: viaIntent() ?: search(PlaybackFailure.DISPATCH)
      PlaybackPlan.Intent -> viaIntent() ?: viaSession() ?: search(PlaybackFailure.DISPATCH)
      is PlaybackPlan.Search -> search(plan.reason)
      is PlaybackPlan.Refuse -> refuse(plan.reason, app, trace)
    }
    port.log("playback#$id envío: ${trace.line()} -> ${result.outcome.name.lowercase()}")
    return result
  }

  internal fun spotify(command: PhoneCommand, id: Long = MediaPlaybackGate.begin()): PhoneActionResult {
    val dispatch = PlaybackDispatch(id, MediaApp.SPOTIFY.packageName, PlaybackMechanism.SPOTIFY_API, false,
      "none", null, null, "", 0, false, port.now())
    val pending = SpotifyPlaybackResults.open(id)
    val job = scope.launch(start = CoroutineStart.LAZY) {
      if (!MediaPlaybackGate.current(id)) return@launch
      val result = try {
        port.spotify(command) { step -> if (MediaPlaybackGate.current(id)) SpotifyPlaybackResults.progress(id, step) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        Observation(OutcomeVerdict.NOT_ACHIEVED, detail = SpotifyProblem.RESPONSE.label)
      }
      if (MediaPlaybackGate.current(id)) pending.complete(result)
    }
    val handle = MediaPlaybackGate.listen { if (!MediaPlaybackGate.current(id)) job.cancel() }
    job.invokeOnCompletion {
      handle.close()
      pending.complete(null)
    }
    if (MediaPlaybackGate.current(id)) job.start() else job.cancel()
    return PhoneActionResult("Consultando a Spotify…", outcome = PhoneActionOutcome.HANDOFF, executionData = dispatch.data())
  }

  internal suspend fun followSpotify(result: PhoneActionResult): Observation {
    val dispatch = checkNotNull(PlaybackDispatch.of(result.executionData))
    val observed = SpotifyPlaybackResults.of(dispatch.id)?.await()
    if (observed != null && MediaPlaybackGate.current(dispatch.id)) return observed
    return Observation(OutcomeVerdict.INDETERMINATE,
      detail = "El pedido a Spotify se interrumpió. Si ya había sido enviado, Spotify puede haberlo recibido.")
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
    if (dispatch.mechanism == PlaybackMechanism.SPOTIFY_API) return followSpotify(result)
    if (!dispatch.awaits) return ActionOutcomeRules.judge(command, null, null, result)
    if (!dispatch.access) return finish(dispatch, PlaybackVerification.evaluate(command, dispatch, read()), trace)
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
        val judged = PlaybackVerification.evaluate(command, dispatch, reading)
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
      var judged = PlaybackVerification.evaluate(command, dispatch, read())
      // Sent through the session only, nothing opened on screen and nothing played: the app's search, once.
      val uiShown = dispatch.mechanism == PlaybackMechanism.INTENT ||
        recovered && dispatch.mechanism == PlaybackMechanism.SESSION
      val app = command.app
      if (judged.failure == PlaybackFailure.NOT_STARTED && !uiShown && app != null && MediaPlaybackGate.current(dispatch.id)) {
        val opened = runCatching { port.openSearch(app, command.query) }.getOrDefault(false)
        trace.stage("busqueda", "abierta:$opened")
        if (opened) judged = judged.copy(observation = judged.observation.copy(
          detail = "${judged.observation.detail.trimEnd('.')}. Te abrí la búsqueda de ${command.query} en ${app.label}."))
      }
      return finish(dispatch, judged, trace)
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

    fun android(context: Context, canLaunch: () -> Boolean = { true }) =
      MediaPlaybackCoordinator(AndroidMediaPlaybackPort(context.applicationContext, canLaunch))
  }
}

/** The real [MediaPlaybackPort]: media sessions (with notification access), the package manager and the activities. */
internal class AndroidMediaPlaybackPort(private val context: Context, private val canLaunch: () -> Boolean = { true }) : MediaPlaybackPort {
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

  override suspend fun spotify(command: PhoneCommand, progress: (String) -> Unit): Observation =
    SpotifyAccount(context).execute(command, AndroidSpotifyHost(context, canLaunch, progress))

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

/**
 * What the Spotify request needs from Android (1.56.0). Opening Spotify follows Android's rules for starting another
 * app's screen: only while Insto is the app on screen (its panel), with the phone unlocked and the request still
 * current; each refusal has its own reason, so the result says what to do. No accessibility, no service, no overlay
 * trick. Android accepting the launch is never taken as «Spotify is ready».
 */
internal class AndroidSpotifyHost(
  private val context: Context,
  private val canLaunch: () -> Boolean,
  private val onProgress: (String) -> Unit,
) : SpotifyPlayerHost {
  override suspend fun launch(): SpotifyLaunch = withContext(Dispatchers.Main.immediate) {
    val launcher = context.packageManager.getLaunchIntentForPackage(MediaApp.SPOTIFY.packageName)
      ?: return@withContext SpotifyLaunch.NOT_INSTALLED
    if (!canLaunch()) return@withContext SpotifyLaunch.CANCELLED
    if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return@withContext SpotifyLaunch.LOCKED
    val process = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(process)
    if (process.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return@withContext SpotifyLaunch.BACKGROUND
    try {
      context.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      SpotifyLaunch.STARTED
    } catch (_: ActivityNotFoundException) {
      SpotifyLaunch.NOT_INSTALLED
    } catch (_: SecurityException) {
      SpotifyLaunch.REFUSED
    } catch (_: RuntimeException) {
      SpotifyLaunch.REFUSED
    }
  }

  /** The names Spotify usually gives this phone in Spotify Connect: the user's device name and the model. */
  override fun localNames(): Set<String> = setOfNotNull(
    runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull(),
    android.os.Build.MODEL,
  ).filter { it.isNotBlank() }.toSet()

  /** Spotify's local session callbacks (with notification access); null without them: the wait uses plain pauses. */
  override fun watch(onChange: () -> Unit): AutoCloseable? =
    AndroidActionOutcomeVerifier(context).watchMedia(MediaApp.SPOTIFY.packageName, onChange)

  override fun progress(step: SpotifyProgress) = onProgress(step.text)
}
