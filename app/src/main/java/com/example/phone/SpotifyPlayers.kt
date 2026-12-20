package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Spotify Connect for one request: which player plays it (the active one, this phone's, or Spotify opened here and
 * waited for within the request's budget), the one write, a recovery when Spotify refused it for want of a player, and
 * the check that the asked content plays on that device. Moved out of [SpotifyService], which keeps the order of the
 * steps and the attempt's record; nothing here searches music ([SpotifyMusicResolver]).
 */
internal class SpotifyPlayers(
  private val api: SpotifyWebApi,
  /** Monotonic milliseconds: every wait and budget of a request is measured on it. */
  private val clock: () -> Long,
  private val sleep: suspend (Long) -> Unit,
) {
  private companion object {
    /** However often Android signals, Spotify Connect is read at most this often. */
    const val MIN_POLL_MILLIS = 400L
  }

  class Listing(val devices: List<SpotifyDevice>, val at: Long)

  /**
   * Spotify Connect's devices, read while the music is resolved: a plain read with no visible effect, on its own
   * attempt (the request's fields are not shared between the two). Null when it failed: the device step reads again.
   */
  suspend fun probeDevices(active: SpotifyAuthorized): Listing? {
    val probe = SpotifyAttempt("probe")
    val start = clock()
    return try {
      val fork = active.fork(probe)
      Listing(probe.measure(SpotifyStage.DEVICES) { devices(fork, SpotifyStage.DEVICES) }, clock())
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    } finally {
      active.attempt.absorbProbe(probe, clock() - start)
    }
  }

  suspend fun player(active: SpotifyAuthorized, stage: SpotifyStage): JSONObject? =
    active.request { api.get(active.attempt, stage, it.value, "v1/me/player") }

  /**
   * The check after the write: reads the player at growing intervals until it plays what was asked on the device it
   * was sent to, or the window ends (longer after a cold start, never past the request's budget but always one read).
   * Accepted-but-not-playing yet is loading, not a failure; another device playing it is noted, not confirmed.
   */
  suspend fun verify(active: SpotifyAuthorized, run: SpotifyRun, device: SpotifyDevice, item: SpotifyLink?, play: Boolean,
    budget: SpotifyBudget, cold: Boolean): Boolean {
    val attempt = active.attempt
    return attempt.measure(SpotifyStage.VERIFY) {
      val window = if (cold) SpotifyTiming.VERIFY_COLD_MILLIS else SpotifyTiming.VERIFY_WARM_MILLIS
      val until = minOf(clock() + window, maxOf(budget.deadline, clock() + SpotifyTiming.SETTLE_MILLIS))
      val signals = Channel<Unit>(Channel.CONFLATED)
      val handle = if (play) runCatching { run.host.watch { signals.trySend(Unit) } }.getOrNull() else null
      var confirmed = false
      try {
        var index = 0
        while (true) {
          pause(minOf(SpotifyTiming.verifyPause(index++), (until - clock()).coerceAtLeast(0)), signals.takeIf { handle != null })
          val state = try {
            player(active, SpotifyStage.VERIFY)
          } catch (e: SpotifyApiException) {
            // A read that failed is not a rejection: keep reading within the window. A rate limit or a revoked
            // authorization ends it.
            if (e.failure.problem in setOf(SpotifyProblem.RATE, SpotifyProblem.EXPIRED, SpotifyProblem.DENIED)) throw e
            null
          }
          val seen = state?.optJSONObject("device")?.optString("id")
          if (seen == device.id && state?.optBoolean("is_playing") == play) attempt.reach(SpotifyPhase.STARTED)
          if (spotifyPlaybackMatches(state, device, item, play)) {
            attempt.reach(SpotifyPhase.CONFIRMED)
            attempt.confirmedMs = run.since()
            confirmed = true
            break
          }
          if (seen != null && seen != device.id && spotifyPlaybackMatches(state, SpotifyDevice(seen, true, false), item, play))
            attempt.deviceChanged = true
          if (clock() >= until) break
        }
      } finally {
        runCatching { handle?.close() }
        signals.close()
      }
      confirmed
    }
  }

  /** Waits [millis], or until Android signals a change in Spotify's session (then at least [MIN_POLL_MILLIS]). */
  private suspend fun pause(millis: Long, signals: Channel<Unit>?) {
    if (millis <= 0) return
    if (signals == null) {
      sleep(millis)
      return
    }
    val start = clock()
    withTimeoutOrNull(millis) { signals.receive() }
    val waited = clock() - start
    if (waited < minOf(millis, MIN_POLL_MILLIS)) sleep(minOf(millis, MIN_POLL_MILLIS) - waited)
  }

  fun requireScopes(token: SpotifyAccess) {
    if (SpotifyPkce.MODIFY_PLAYBACK !in token.scopes || SpotifyPkce.READ_PLAYBACK !in token.scopes)
      spotifyFail(SpotifyProblem.SCOPES, SpotifyStage.AUTH)
  }

  /**
   * The player for this request, before anything is opened: the active device (the user's choice, even a remote one),
   * else the device that is this phone ([SpotifyTargets.choose]). Without one, Spotify is opened here and waited for.
   */
  suspend fun findDevice(active: SpotifyAuthorized, run: SpotifyRun, probe: Listing?, budget: SpotifyBudget): SpotifyDevice {
    val attempt = active.attempt
    val first = probe?.takeIf { clock() - it.at <= SpotifyTiming.PROBE_FRESH_MILLIS }?.devices
      ?: attempt.measure(SpotifyStage.DEVICES) { devices(active, SpotifyStage.DEVICES) }
    return when (val choice = SpotifyTargets.choose(first, run.play, run::evidence)) {
      is SpotifyTargets.Choice.Use -> choice.device.also { attempt.startup = if (it.active) "warm" else "inactive" }
      is SpotifyTargets.Choice.Restricted -> spotifyFail(SpotifyProblem.RESTRICTED, SpotifyStage.DEVICES, attempt)
      SpotifyTargets.Choice.Ambiguous -> spotifyFail(SpotifyProblem.AMBIGUOUS_DEVICE, SpotifyStage.DEVICES, attempt)
      is SpotifyTargets.Choice.Launch -> {
        if (!run.play) unavailable(first, SpotifyStage.DEVICES, attempt)
        attempt.startup = "cold"
        startPlayer(active, run, first, budget)
      }
    }
  }

  /**
   * Opens Spotify (once per request) and waits for its player; [before] is what Spotify Connect listed before. Android
   * accepting the launch only starts the wait: a player counts once Spotify Connect announces it.
   */
  private suspend fun startPlayer(active: SpotifyAuthorized, run: SpotifyRun, before: List<SpotifyDevice>, budget: SpotifyBudget,
    trusted: Set<String> = emptySet()): SpotifyDevice {
    val attempt = active.attempt
    return attempt.measure(SpotifyStage.START_DEVICE) {
      currentCoroutineContext().ensureActive()
      run.progress(SpotifyProgress.PREPARING)
      val outcome = try {
        run.host.launch()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        SpotifyLaunch.REFUSED
      }
      attempt.launch = outcome.code
      attempt.launchMs = run.since()
      if (outcome != SpotifyLaunch.STARTED) {
        attempt.playerLaunch = "unavailable"
        val others = before.filter(SpotifyTargets::canControl).distinctBy(SpotifyDevice::id)
        spotifyFail(when {
          others.size > 1 || before.count(SpotifyDevice::active) > 1 -> SpotifyProblem.AMBIGUOUS_DEVICE
          others.size == 1 && !SpotifyTargets.phoneLike(others.single()) -> SpotifyProblem.OTHER_DEVICE
          else -> outcome.problem
        }, SpotifyStage.START_DEVICE, attempt)
      }
      run.launchedAt = clock()
      attempt.playerLaunch = "requested"
      attempt.reach(SpotifyPhase.LAUNCH_REQUESTED)
      val limit = minOf(SpotifyTiming.STARTUP_MILLIS, budget.remaining() - SpotifyTiming.RESERVE_MILLIS)
      waitForPlayer(active, run, before, trusted, limit, recovering = false)
    }
  }

  /**
   * After a write refused for want of a player: Spotify is opened if this request has not opened it yet (an old
   * registration of the phone, the app not running); otherwise its player is waited for again. The device it failed
   * on counts as known: it is used again only after [SpotifyTiming.SETTLE_MILLIS].
   */
  suspend fun recoverPlayer(active: SpotifyAuthorized, run: SpotifyRun, failed: SpotifyDevice, budget: SpotifyBudget): SpotifyDevice {
    val attempt = active.attempt
    val current = attempt.measure(SpotifyStage.DEVICES) { devices(active, SpotifyStage.DEVICES) }
    if (run.launchedAt == null) return startPlayer(active, run, current + failed, budget, trusted = setOf(failed.id))
    return attempt.measure(SpotifyStage.START_DEVICE) {
      val limit = minOf(SpotifyTiming.RECOVERY_MILLIS, budget.remaining() - SpotifyTiming.RESERVE_MILLIS)
      waitForPlayer(active, run, current + failed, setOf(failed.id), limit, recovering = true)
    }
  }

  /**
   * Looks for this phone's player with growing pauses ([SpotifyTiming.startupPause]), earlier when Android reports a
   * change in Spotify's session, until [limitMillis] on the service's clock (HTTP time included). Never takes over a
   * device that became active elsewhere meanwhile ([SpotifyTargets.afterLaunch]).
   */
  private suspend fun waitForPlayer(active: SpotifyAuthorized, run: SpotifyRun, known: List<SpotifyDevice>, trusted: Set<String>,
    limitMillis: Long, recovering: Boolean): SpotifyDevice {
    val attempt = active.attempt
    val knownIds = known.map(SpotifyDevice::id).toSet()
    val from = clock()
    val deadline = from + limitMillis.coerceAtLeast(0)
    val signals = Channel<Unit>(Channel.CONFLATED)
    val handle = runCatching { run.host.watch { signals.trySend(Unit) } }.getOrNull()
    var latest = known
    var ambiguous = false
    try {
      var index = 0
      while (clock() < deadline) {
        pause(minOf(SpotifyTiming.startupPause(index++), deadline - clock()), signals.takeIf { handle != null })
        if (!recovering && clock() - from >= SpotifyTiming.WAITING_NOTICE_MILLIS) run.progress(SpotifyProgress.WAITING)
        latest = try {
          devices(active, SpotifyStage.START_DEVICE)
        } catch (e: SpotifyApiException) {
          // A read that failed while Spotify starts is not the end: the next look decides, within the same limit.
          if (e.failure.problem !in setOf(SpotifyProblem.TIMEOUT, SpotifyProblem.NETWORK, SpotifyProblem.SERVER)) throw e
          attempt.recovered("devices_${e.failure.problem.name.lowercase()}")
          continue
        } finally {
          attempt.devicePolls++
        }
        val settled = clock() - from >= SpotifyTiming.SETTLE_MILLIS
        val choice = SpotifyTargets.afterLaunch(latest, knownIds, trusted, settled, run::evidence)
        ambiguous = choice == SpotifyTargets.Choice.Ambiguous
        when (choice) {
          is SpotifyTargets.Choice.Use -> {
            if (choice.device.id !in knownIds) run.appeared = choice.device.id
            attempt.deviceMs = clock() - (run.launchedAt ?: from)
            attempt.playerLaunch = "device_available"
            attempt.reach(SpotifyPhase.DEVICE_AVAILABLE)
            return choice.device
          }
          is SpotifyTargets.Choice.Restricted -> spotifyFail(SpotifyProblem.RESTRICTED, SpotifyStage.START_DEVICE, attempt)
          else -> Unit
        }
      }
    } finally {
      runCatching { handle?.close() }
      signals.close()
    }
    attempt.playerLaunch = "no_device"
    spotifyFail(if (ambiguous) SpotifyProblem.AMBIGUOUS_DEVICE else SpotifyProblem.NO_DEVICE, SpotifyStage.START_DEVICE, attempt)
  }

  /**
   * The one write. An idle device chosen before is checked again first (an active device that appeared meanwhile takes
   * priority); one just announced by Spotify Connect ([fresh]) is not read twice.
   */
  suspend fun sendPlayback(
    active: SpotifyAuthorized, chosen: SpotifyDevice, item: SpotifyLink?, play: Boolean, fresh: Boolean,
  ): SpotifyDevice = active.attempt.measure(SpotifyStage.PLAY) {
    val attempt = active.attempt
    val target = if (chosen.active || fresh) chosen else {
      val current = devices(active, SpotifyStage.PLAY)
      val actives = current.filter(SpotifyDevice::active)
      val next = when {
        actives.size > 1 -> unavailable(current, SpotifyStage.PLAY, attempt)
        actives.size == 1 -> actives.single()
        // The device left Spotify Connect before the write: nothing was sent ([execute] may recover).
        else -> current.firstOrNull { it.id == chosen.id } ?: spotifyFail(SpotifyProblem.NO_DEVICE, SpotifyStage.PLAY, attempt)
      }
      if (next.id != chosen.id) attempt.deviceChanged = true
      next
    }
    if (!SpotifyTargets.canControl(target)) spotifyFail(SpotifyProblem.RESTRICTED, SpotifyStage.PLAY, attempt)
    active.request {
      requireScopes(it)
      attempt.writes++
      attempt.reach(SpotifyPhase.SENT)
      api.playback(attempt, it.value, item, play, target.id.takeUnless { target.active })
    }
    target
  }

  fun canControl(device: SpotifyDevice) = SpotifyTargets.canControl(device)

  /** For the on-demand check only: the device a request would use without opening anything. */
  fun selectDevice(devices: List<SpotifyDevice>, play: Boolean): SpotifyDevice? {
    val active = devices.filter(SpotifyDevice::active)
    if (active.isNotEmpty()) return active.singleOrNull()
    return if (play) devices.filter(::canControl).distinctBy(SpotifyDevice::id).singleOrNull() else null
  }

  private fun unavailable(devices: List<SpotifyDevice>, stage: SpotifyStage, attempt: SpotifyAttempt): Nothing {
    val problem = if (devices.count(SpotifyDevice::active) > 1 || devices.count(::canControl) > 1)
      SpotifyProblem.AMBIGUOUS_DEVICE else SpotifyProblem.NO_DEVICE
    spotifyFail(problem, stage, attempt)
  }

  suspend fun devices(active: SpotifyAuthorized, stage: SpotifyStage): List<SpotifyDevice> = active.request { token ->
    val found = api.get(active.attempt, stage, token.value, "v1/me/player/devices")?.getJSONArray("devices")
      ?: spotifyFail(SpotifyProblem.RESPONSE, stage, active.attempt)
    (0 until found.length()).map { SpotifyDevice.read(found.getJSONObject(it)) }
  }

}
