package com.example.phone

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spotify Playback Reliability (1.56.0): one order plays, whether Spotify is open, idle, closed or still starting.
 * A simulated Spotify Connect on a virtual clock (every request costs [Connect.latency] of it, nothing really sleeps):
 * devices that appear 2, 8 or 12 s after Spotify is opened, a player that refuses the first write, writes that time out,
 * 401, 403, 429 and 5xx answers. It proves Insto's logic; how a real phone behaves is checked by hand (docs/SPOTIFY.md).
 */
class SpotifyPlaybackReliabilityTest {
  private val client = "123456789012345678901234567890ab"
  private val track = "spotify:track:billordo1"
  private val wanted = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY, MusicKind.TRACK)

  @Before fun reset() {
    SpotifyRetryMemory.clear()
    SpotifyDeviceHint.clear()
  }

  @After fun clean() {
    SpotifyRetryMemory.clear()
    SpotifyDeviceHint.clear()
  }

  private data class Dev(val id: String, val active: Boolean = false, val type: String = "Smartphone",
    val restricted: Boolean = false, val name: String = "")

  /** Spotify Connect and the Web API, simulated. */
  private inner class Connect {
    @Volatile var now = 0L
    var latency = 60L
    val requests = mutableListOf<Pair<Long, Request>>()
    private val timeline = sortedMapOf<Long, MutableList<Connect.() -> Unit>>()
    @Volatile var devices: List<Dev> = listOf(Dev("phone", active = true))
    /** What the player reports: null answers 204 (nothing active). */
    @Volatile var playerDevice: String? = "phone"
    @Volatile var playing = false
    @Volatile var playingUri: String? = "spotify:track:other"
    @Volatile var contextUri: String? = null
    /** How long the player takes to sound after an accepted write. */
    var soundsAfter = 0L
    /** Answers for the next writes, in order; null: accept. */
    val writeAnswers = ArrayDeque<(Request) -> Response?>()
    var searchAnswer: ((Request) -> Response?)? = null
    var tokenExchanges = 0
    var devicesAnswer: ((Request) -> Response?)? = null

    fun at(time: Long, change: Connect.() -> Unit) = synchronized(timeline) { timeline.getOrPut(time) { mutableListOf() } += change }

    fun advance(millis: Long) {
      val target = synchronized(this) { now + millis }
      while (true) {
        val next = synchronized(timeline) {
          timeline.keys.firstOrNull()?.takeIf { it <= target }?.let { key -> key to timeline.remove(key)!! }
        } ?: break
        synchronized(this) { now = maxOf(now, next.first) }
        next.second.forEach { it() }
      }
      synchronized(this) { now = maxOf(now, target) }
    }

    fun writes() = synchronized(requests) { requests.map { it.second }.filter { it.method == "PUT" } }
    fun reads(path: String) = synchronized(requests) { requests.count { it.second.method == "GET" && it.second.url.encodedPath == path } }
    fun searches() = reads("/v1/search")

    private fun deviceJson() = JSONObject().put("devices", JSONArray(devices.map {
      JSONObject().put("id", it.id).put("is_active", it.active).put("is_restricted", it.restricted).put("type", it.type)
        .put("name", it.name)
    })).toString()

    private fun accept(request: Request): Response {
      val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
      val target = request.url.queryParameter("device_id") ?: devices.firstOrNull { it.active }?.id
      if (request.url.encodedPath.endsWith("/pause")) {
        playing = false
        return reply(request, 204)
      }
      devices = devices.map { it.copy(active = it.id == target) }
      playerDevice = target
      if (body.isNotBlank()) {
        val json = JSONObject(body)
        playingUri = json.optJSONArray("uris")?.getString(0) ?: "spotify:track:first-of-context"
        contextUri = json.optString("context_uri").takeIf(String::isNotBlank)
      }
      playing = false
      if (soundsAfter <= 0) playing = true else at(now + soundsAfter) { playing = true }
      return reply(request, 204)
    }

    val api = SpotifyWebApi(Interceptor { chain ->
      val request = chain.request()
      advance(latency)
      synchronized(requests) { requests += now to request }
      when (request.url.encodedPath) {
        "/api/token" -> {
          tokenExchanges++
          reply(request, 200, JSONObject().put("access_token", "access").put("token_type", "Bearer")
            .put("scope", SpotifyPkce.SCOPES).put("expires_in", 3_600).toString())
        }
        "/v1/search" -> searchAnswer?.invoke(request) ?: reply(request, 200, """{"tracks":{"items":[{"uri":"$track","name":"Billordo"}]}}""")
        "/v1/me/player/devices" -> devicesAnswer?.invoke(request) ?: reply(request, 200, deviceJson())
        "/v1/me/player/play", "/v1/me/player/pause" -> (writeAnswers.removeFirstOrNull()?.invoke(request)) ?: accept(request)
        "/v1/me/player" -> if (playerDevice == null) reply(request, 204) else reply(request, 200, JSONObject()
          .put("is_playing", playing).put("device", JSONObject().put("id", playerDevice))
          .put("item", JSONObject().put("uri", playingUri))
          .put("context", contextUri?.let { JSONObject().put("uri", it) }).toString())
        // The personal catalog (refreshed in the background): empty pages.
        else -> reply(request, 200, """{"items":[],"artists":{"items":[]}}""")
      }
    })
  }

  /** Android's side: whether Spotify opens and what Connect does once it does. */
  private open inner class Host(private val connect: Connect, var outcome: SpotifyLaunch = SpotifyLaunch.STARTED,
    var onLaunch: Connect.() -> Unit = {}, var names: Set<String> = emptySet()) : SpotifyPlayerHost {
    var launches = 0
    val steps = mutableListOf<SpotifyProgress>()
    var openWatches = 0
    override suspend fun launch(): SpotifyLaunch {
      launches++
      if (outcome == SpotifyLaunch.STARTED) connect.onLaunch()
      return outcome
    }
    override fun localNames() = names
    override fun progress(step: SpotifyProgress) { steps += step }
  }

  private inner class Run(val connect: Connect = Connect(), memory: SpotifyMusicMemory = SpotifyMusicMemory.NONE) {
    val attempts = mutableListOf<JSONObject>()
    var grant: SpotifyGrant? = SpotifyGrant(client, "refresh", SpotifyGrant.scopes(SpotifyPkce.SCOPES))
    val tokens = SpotifyTokens({ grant to (grant != null) }, { grant = it }, { connect.now }, connect.api)
    val service = SpotifyService(connect.api, tokens, memory, clock = { connect.now },
      sleep = { connect.advance(it); yield() }) { synchronized(attempts) { attempts += it.json() } }
    val last get() = synchronized(attempts) { attempts.last() }

    suspend fun play(host: SpotifyPlayerHost = Host(connect), command: PhoneCommand = wanted): Observation {
      val started = connect.now
      return service.execute(command, host).also { elapsed = connect.now - started }
    }
    var elapsed = 0L
  }

  private fun reply(request: Request, code: Int, json: String = "", vararg headers: Pair<String, String>): Response =
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
      .body(json.toResponseBody()).apply { headers.forEach { (key, value) -> header(key, value) } }.build()

  private fun noDevice(request: Request) = reply(request, 404,
    """{"error":{"status":404,"message":"Player command failed: No active device found","reason":"NO_ACTIVE_DEVICE"}}""")

  private fun Connect.closed() {
    devices = emptyList()
    playerDevice = null
  }

  /** Spotify registers this phone [after] ms after it is opened. */
  private fun Connect.appearsAfter(after: Long, id: String = "phone"): Connect.() -> Unit = {
    at(now + after) { devices = devices + Dev(id) }
  }

  private fun JSONObject.recoveries(): List<String> = optJSONArray("recoveries")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

  // 1. Spotify open and playing something else: the active player takes the order at once, no launch, no device_id.
  @Test fun openAndPlayingSwitchesOnTheActivePlayerWithoutOpeningAnything() = runBlocking {
    val r = Run()
    r.connect.playing = true
    val host = Host(r.connect)
    val result = r.play(host)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(0, host.launches)
    assertNull(r.connect.writes().single().url.queryParameter("device_id"))
    assertEquals("warm", r.last.getString("startup"))
    assertEquals("RESULT", r.last.getString("phase"))
    // Warm start: token, (search ∥ devices), player, write, one read. No extra waiting.
    assertEquals(6, r.connect.requests.size)
    assertTrue(r.elapsed < 1_000)
  }

  // 2. Open but paused.
  @Test fun openButPausedPlaysOnTheSamePlayer() = runBlocking {
    val r = Run()
    val result = r.play()
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, r.connect.writes().size)
    assertEquals(track, r.connect.playingUri)
  }

  // 3 and 5. Closed, nothing registered: Spotify is opened once and the original track plays when the phone appears.
  @Test fun closedSpotifyIsOpenedAndPlaysWhenThePlayerAppearsAfterTwoSeconds() = runBlocking {
    val r = Run()
    r.connect.closed()
    val host = Host(r.connect, onLaunch = r.connect.appearsAfter(2_000))
    val result = r.play(host)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, host.launches)
    val write = r.connect.writes().single()
    assertEquals("phone", write.url.queryParameter("device_id"))
    assertEquals(track, JSONObject(Buffer().also { write.body!!.writeTo(it) }.readUtf8()).getJSONArray("uris").getString(0))
    assertEquals("cold", r.last.getString("startup"))
    assertTrue(r.last.getLong("device_ms") in 2_000..3_000)
    // Progressive pauses: a handful of looks in two seconds, never a busy loop.
    assertTrue(r.last.getInt("device_polls") in 3..7)
    assertTrue(SpotifyProgress.PREPARING in host.steps && SpotifyProgress.WAITING in host.steps)
    assertEquals(1, r.connect.searches())
  }

  // 6 and 7. A slow cold start: 8 s and 12 s are still one order (the old fixed 9 s wait gave up on both).
  @Test fun aPlayerThatAppearsAfterEightOrTwelveSecondsStillPlays() = runBlocking {
    for (after in listOf(8_000L, 12_000L)) {
      val r = Run()
      r.connect.closed()
      val result = r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(after)))
      assertEquals("after $after", OutcomeVerdict.VERIFIED, result.verdict)
      assertEquals(1, r.connect.writes().size)
      assertTrue(r.last.getLong("device_ms") in after..after + 1_700)
      // Polls grow to 1.5 s: about one look per second and a half once Spotify takes long.
      assertTrue(r.last.getInt("device_polls") <= 6 + (after / 1_500).toInt())
    }
  }

  // 8 and 39. Never appears: it ends inside the budget, says where it stopped, and writes nothing.
  @Test fun aPlayerThatNeverAppearsEndsWithinTheBudgetWithoutWriting() = runBlocking {
    val r = Run()
    r.connect.closed()
    val result = r.play(Host(r.connect))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail.startsWith(SpotifyProblem.NO_DEVICE.label))
    assertTrue(r.connect.writes().isEmpty())
    assertTrue(r.elapsed in SpotifyTiming.STARTUP_MILLIS..SpotifyTiming.STARTUP_MILLIS + 2_500)
    assertEquals("LAUNCH_REQUESTED", r.last.getString("failed_phase"))
    assertEquals("no_device", r.last.getString("player_launch"))
    assertTrue(r.last.getInt("device_polls") <= 16)
  }

  // 39. Slow network: each request takes 1.5 s; the start-up wait shrinks so the write and its check still fit.
  @Test fun everyWaitTakesWhatIsLeftOfOneBudget() = runBlocking {
    val r = Run()
    r.connect.closed()
    r.connect.latency = 1_500
    val result = r.play(Host(r.connect))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    // From the content on: never past the playback budget plus one request in flight.
    val resolved = r.last.getLong("resolved_ms")
    assertTrue(r.elapsed - resolved <= SpotifyTiming.PLAYBACK_MILLIS)
    assertTrue(r.elapsed <= SpotifyTiming.STARTUP_MILLIS + 4 * 1_500 + 1_500)
  }

  // 4. A listed idle phone is started by id without opening Spotify.
  @Test fun anIdlePhoneIsStartedByIdWithoutOpeningSpotify() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("phone"))
    r.connect.playerDevice = null
    val host = Host(r.connect)
    assertEquals(OutcomeVerdict.VERIFIED, r.play(host).verdict)
    assertEquals(0, host.launches)
    assertEquals("phone", r.connect.writes().single().url.queryParameter("device_id"))
    assertEquals("inactive", r.last.getString("startup"))
  }

  // 9. The idle device chosen disappears before the write: nothing was sent, Spotify is opened and it plays once.
  @Test fun aDeviceThatDisappearsBeforeTheWriteIsRecoveredWithoutAWrite() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("phone"))
    r.connect.playerDevice = null
    var reads = 0
    r.connect.devicesAnswer = { request ->
      // The look beside the search sees it; the check right before the write does not.
      if (++reads == 2) { r.connect.devices = emptyList(); null } else null
    }
    val host = Host(r.connect, onLaunch = r.connect.appearsAfter(1_000, id = "phone-2"))
    val result = r.play(host)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, host.launches)
    assertEquals(1, r.connect.writes().size)
    assertEquals("phone-2", r.connect.writes().single().url.queryParameter("device_id"))
    assertEquals(listOf("device_gone"), r.last.recoveries())
  }

  // 10 and 11. Spotify opened, the player appears and refuses the first write (404): the same track is sent once more.
  @Test fun a404RightAfterOpeningSpotifyIsRecoveredWithoutRepeatingTheOrder() = runBlocking {
    val r = Run()
    r.connect.closed()
    r.connect.writeAnswers += ::noDevice
    val host = Host(r.connect, onLaunch = r.connect.appearsAfter(1_000))
    val result = r.play(host)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, host.launches)
    val writes = r.connect.writes()
    assertEquals(2, writes.size)
    for (write in writes) assertEquals(track, JSONObject(Buffer().also { write.body!!.writeTo(it) }.readUtf8()).getJSONArray("uris").getString(0))
    assertEquals(1, r.connect.searches())
    assertEquals(listOf("player_404"), r.last.recoveries())
    assertTrue(SpotifyProgress.RECOVERING in host.steps)
    // The same device is trusted again only after it had time to settle.
    val (first, second) = synchronized(r.connect.requests) { r.connect.requests.filter { it.second.method == "PUT" }.map { it.first } }
    assertTrue(second - first >= SpotifyTiming.SETTLE_MILLIS)
  }

  // 11 bis. An old registration of the phone (listed, idle) refuses the write: Spotify is opened and it plays.
  @Test fun aStaleIdlePhoneIsRecoveredThroughTheLauncher() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("phone"))
    r.connect.playerDevice = null
    r.connect.writeAnswers += ::noDevice
    val host = Host(r.connect)
    assertEquals(OutcomeVerdict.VERIFIED, r.play(host).verdict)
    assertEquals(1, host.launches)
    assertEquals(2, r.connect.writes().size)
  }

  // 12. A 404 that persists: exactly one more write, a finite wait, and the failure says so.
  @Test fun aPersistent404EndsAfterOneRecovery() = runBlocking {
    val r = Run()
    r.connect.closed()
    repeat(5) { r.connect.writeAnswers += ::noDevice }
    val result = r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(500)))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertEquals(2, r.connect.writes().size)
    assertEquals("NO_DEVICE", r.last.getJSONObject("failure").getString("category"))
    assertTrue(r.elapsed < SpotifyTiming.PLAYBACK_MILLIS + 2_000)
  }

  // 13. Accepted, sounds 3 s later (warm) or 6 s later (cold): confirmed without a second write.
  @Test fun anAcceptedWriteThatSoundsLateIsConfirmed() = runBlocking {
    val warm = Run()
    warm.connect.soundsAfter = 3_000
    assertEquals(OutcomeVerdict.VERIFIED, warm.play().verdict)
    assertEquals(1, warm.connect.writes().size)
    assertTrue(warm.last.getLong("confirmed_ms") - warm.last.getLong("accepted_ms") >= 2_900)
    val cold = Run()
    cold.connect.closed()
    cold.connect.soundsAfter = 6_000
    assertEquals(OutcomeVerdict.VERIFIED, cold.play(Host(cold.connect, onLaunch = cold.connect.appearsAfter(1_000))).verdict)
    assertEquals(1, cold.connect.writes().size)
  }

  // 14. The write times out but Spotify took it: the player is read, never written again.
  @Test fun aWriteThatTimesOutAndPlaysIsConfirmedWithoutResending() = runBlocking {
    val r = Run()
    r.connect.writeAnswers += { request ->
      r.connect.playingUri = track
      r.connect.playing = true
      throw java.net.SocketTimeoutException("timeout")
    }
    val result = r.play()
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, r.connect.writes().size)
    assertEquals(listOf("uncertain_write_confirmed"), r.last.recoveries())
  }

  // 15 and 19. Timed out or 5xx with nothing observable: unconfirmed, never resent, no «Reintentar» memory.
  @Test fun anUncertainWriteWithoutPlaybackIsReportedAndNeverResent() = runBlocking {
    for (answer in listOf<(Request) -> Response?>({ throw java.net.SocketTimeoutException("timeout") },
      { reply(it, 502, """{"error":{"status":502,"message":"Bad gateway"}}""") })) {
      val r = Run()
      r.connect.writeAnswers += answer
      val result = r.play()
      assertEquals(OutcomeVerdict.NOT_OBSERVABLE, result.verdict)
      assertTrue(result.detail.startsWith(SpotifyProblem.UNKNOWN_WRITE.label))
      assertEquals(1, r.connect.writes().size)
      assertEquals("possibly_sent", r.last.getString("result"))
      assertNull(SpotifyRetryMemory.take(wanted))
    }
  }

  // 16. 401 on the write: one renewal, the same write once more (a 401 is a refusal, nothing played).
  @Test fun a401OnTheWriteRenewsOnceAndPlays() = runBlocking {
    val r = Run()
    r.connect.writeAnswers += { reply(it, 401, """{"error":{"status":401,"message":"The access token expired"}}""") }
    assertEquals(OutcomeVerdict.VERIFIED, r.play().verdict)
    assertEquals(2, r.connect.tokenExchanges)
    assertEquals(2, r.connect.writes().size)
  }

  // 17. 403: classified, reported, never retried.
  @Test fun a403OnTheWriteIsReportedWithoutRetrying() = runBlocking {
    val r = Run()
    repeat(3) { r.connect.writeAnswers += { reply(it, 403, """{"error":{"status":403,"message":"Player command failed: Premium required","reason":"PREMIUM_REQUIRED"}}""") } }
    val result = r.play()
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertEquals("PREMIUM", r.last.getJSONObject("failure").getString("category"))
    assertEquals(1, r.connect.writes().size)
    assertEquals("SENT", r.last.getString("failed_phase"))
  }

  // 18. 429 while looking for the player after a launch: Retry-After is kept and nothing else is asked.
  @Test fun a429WhileWaitingStopsAndKeepsTheCooldown() = runBlocking {
    val r = Run()
    r.connect.closed()
    var looks = 0
    r.connect.devicesAnswer = { if (++looks >= 3) reply(it, 429, "", "Retry-After" to "30") else null }
    val result = r.play(Host(r.connect))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertEquals("RATE", r.last.getJSONObject("failure").getString("category"))
    assertEquals(3, looks)
    assertTrue(r.connect.writes().isEmpty())
  }

  // A transient error while looking for the player is not the end of the wait.
  @Test fun aTransientReadErrorWhileWaitingIsRetriedWithinTheBudget() = runBlocking {
    val r = Run()
    r.connect.closed()
    var looks = 0
    r.connect.devicesAnswer = { if (++looks == 3) reply(it, 503, "") else null }
    assertEquals(OutcomeVerdict.VERIFIED, r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(3_000))).verdict)
    assertEquals(listOf("devices_server"), r.last.recoveries())
  }

  // 20. A new media order while Spotify starts: the wait stops, no write is ever sent.
  @Test fun cancellingDuringTheStartUpSendsNothing() = runBlocking {
    val r = Run()
    r.connect.closed()
    val launched = CompletableDeferred<Unit>()
    val host = object : Host(r.connect) {
      override suspend fun launch(): SpotifyLaunch { launched.complete(Unit); return SpotifyLaunch.STARTED }
    }
    val job = launch { r.play(host) }
    launched.await()
    job.cancelAndJoin()
    r.connect.advance(30_000)
    assertTrue(r.connect.writes().isEmpty())
    assertEquals("cancelled", r.last.getString("result"))
    assertEquals("LAUNCH_REQUESTED", r.last.getString("failed_phase"))
  }

  // 21. A new media order during the recovery: one write only, never the late second one.
  @Test fun cancellingDuringTheRecoverySendsNoSecondWrite() = runBlocking {
    val r = Run()
    r.connect.closed()
    val refused = CompletableDeferred<Unit>()
    r.connect.writeAnswers += { refused.complete(Unit); noDevice(it) }
    val job = launch { r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(500))) }
    refused.await()
    job.cancelAndJoin()
    r.connect.advance(30_000)
    assertEquals(1, r.connect.writes().size)
    assertEquals("cancelled", r.last.getString("result"))
  }

  // 23. Something else starts playing while Insto recovers: it is not interrupted.
  @Test fun aManualChangeDuringTheRecoveryIsNeverInterrupted() = runBlocking {
    val r = Run()
    r.connect.closed()
    r.connect.writeAnswers += { request ->
      // The user picks something by hand in Spotify while Insto waits for its player again.
      r.connect.at(r.connect.now + 300) {
        playerDevice = "phone"; playing = true; playingUri = "spotify:track:chosen-by-hand"
        devices = devices.map { it.copy(active = true) }
      }
      noDevice(request)
    }
    val result = r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(500)))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail.startsWith(SpotifyProblem.SUPERSEDED.label))
    assertEquals(1, r.connect.writes().size)
    assertEquals("spotify:track:chosen-by-hand", r.connect.playingUri)
  }

  // 24. A computer and a phone, none active: the phone is started by id; the computer is never used.
  @Test fun severalIdleDevicesNeverPickTheComputer() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("laptop", type = "Computer"), Dev("phone"))
    r.connect.playerDevice = null
    val host = Host(r.connect)
    assertEquals(OutcomeVerdict.VERIFIED, r.play(host).verdict)
    assertEquals(0, host.launches)
    assertEquals("phone", r.connect.writes().single().url.queryParameter("device_id"))
    // Two phones and no evidence: Spotify is opened here and the one this phone announces is used.
    // Another phone (its Connect name is not this phone's), a laptop and a tablet: Spotify is opened here, and even
    // after a long start the other phone is never taken.
    val two = Run()
    two.connect.devices = listOf(Dev("other-phone", name = "Pixel de Ana"), Dev("laptop", type = "Computer"),
      Dev("tablet", type = "Tablet"))
    two.connect.playerDevice = null
    val opened = Host(two.connect, onLaunch = two.connect.appearsAfter(4_000, id = "this-phone"), names = setOf("moto g max"))
    assertEquals(OutcomeVerdict.VERIFIED, two.play(opened).verdict)
    assertEquals(1, opened.launches)
    assertEquals("this-phone", two.connect.writes().single().url.queryParameter("device_id"))
  }

  // 24 bis. This phone's Connect name is evidence: among several idle devices it is used without opening anything.
  @Test fun thePhonesOwnNameSelectsItAmongSeveralDevices() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("a", name = "Pixel de Ana"), Dev("b", name = "moto g max"), Dev("pc", type = "Computer"))
    r.connect.playerDevice = null
    val host = Host(r.connect, names = setOf("moto g max"))
    assertEquals(OutcomeVerdict.VERIFIED, r.play(host).verdict)
    assertEquals(0, host.launches)
    assertEquals("b", r.connect.writes().single().url.queryParameter("device_id"))
  }

  // The device that appeared after Insto opened Spotify and then played is a hint for the next request.
  @Test fun aConfirmedColdStartLeavesAHintForTheNextRequest() = runBlocking {
    val r = Run()
    r.connect.closed()
    r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(800, id = "mine")))
    assertEquals("mine", SpotifyDeviceHint.get())
    val next = Run()
    next.connect.devices = listOf(Dev("other-phone"), Dev("mine"))
    next.connect.playerDevice = null
    val host = Host(next.connect)
    assertEquals(OutcomeVerdict.VERIFIED, next.play(host).verdict)
    assertEquals(0, host.launches)
    assertEquals("mine", next.connect.writes().single().url.queryParameter("device_id"))
  }

  // 25. An active device elsewhere is the user's choice: it plays there, the phone is not opened.
  @Test fun anActiveRemoteDeviceKeepsTheMusic() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("phone"), Dev("speaker", active = true, type = "Speaker"))
    r.connect.playerDevice = "speaker"
    val host = Host(r.connect)
    assertEquals(OutcomeVerdict.VERIFIED, r.play(host).verdict)
    assertEquals(0, host.launches)
    assertNull(r.connect.writes().single().url.queryParameter("device_id"))
  }

  // 25 bis. Only a computer, idle, and Android refuses to open Spotify: nothing is sent to the computer.
  @Test fun anIdleComputerIsNeverPickedSilently() = runBlocking {
    val r = Run()
    r.connect.devices = listOf(Dev("pc", type = "Computer"))
    r.connect.playerDevice = null
    val result = r.play(Host(r.connect, outcome = SpotifyLaunch.BACKGROUND))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail.startsWith(SpotifyProblem.OTHER_DEVICE.label))
    assertTrue(r.connect.writes().isEmpty())
    // With Spotify opened on the phone, the phone plays.
    val opened = Run()
    opened.connect.devices = listOf(Dev("pc", type = "Computer"))
    opened.connect.playerDevice = null
    assertEquals(OutcomeVerdict.VERIFIED, opened.play(Host(opened.connect, onLaunch = opened.connect.appearsAfter(1_000))).verdict)
    assertEquals("phone", opened.connect.writes().single().url.queryParameter("device_id"))
  }

  // 26. A restricted player that appears after the launch is not written to.
  @Test fun aRestrictedPlayerIsNeverWrittenTo() = runBlocking {
    val r = Run()
    r.connect.closed()
    val result = r.play(Host(r.connect, onLaunch = { at(now + 1_000) { devices = listOf(Dev("phone", restricted = true)) } }))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail.startsWith(SpotifyProblem.RESTRICTED.label))
    assertTrue(r.connect.writes().isEmpty())
  }

  // 27, 29 and 30. Not installed, locked, Android refuses: each says what to do; none writes; retry kept when it helps.
  @Test fun eachLaunchRefusalHasItsOwnReason() = runBlocking {
    for ((outcome, problem) in listOf(SpotifyLaunch.NOT_INSTALLED to SpotifyProblem.NOT_INSTALLED,
      SpotifyLaunch.LOCKED to SpotifyProblem.LOCKED, SpotifyLaunch.BACKGROUND to SpotifyProblem.LAUNCH_BLOCKED,
      SpotifyLaunch.REFUSED to SpotifyProblem.LAUNCH_BLOCKED, SpotifyLaunch.CANCELLED to SpotifyProblem.LAUNCH_BLOCKED)) {
      SpotifyRetryMemory.clear()
      val r = Run()
      r.connect.closed()
      val result = r.play(Host(r.connect, outcome = outcome))
      assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
      assertTrue("$outcome", result.detail.startsWith(problem.label))
      assertEquals(outcome.code, r.last.getString("launch"))
      assertEquals("PREPARING", r.last.getString("failed_phase"))
      assertTrue(r.connect.writes().isEmpty())
      assertEquals(problem.canRetry, SpotifyRetryMemory.take(wanted) != null)
    }
  }

  // «Reintentar» after a failure plays exactly the content resolved before: no search, no «¿Cuál?».
  @Test fun retryPlaysTheSameContentWithoutSearchingAgain() = runBlocking {
    var asked = 0
    val memory = object : SpotifyMusicMemory {
      override suspend fun choose(options: List<MusicCandidate>): Int? { asked++; return 0 }
    }
    val r = Run(memory = memory)
    r.connect.closed()
    r.play(Host(r.connect, outcome = SpotifyLaunch.BACKGROUND))
    assertEquals(1, r.connect.searches())
    r.connect.searchAnswer = { error("A retry must not search again") }
    val result = r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(1_000)))
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, r.connect.searches())
    assertEquals(track, r.connect.playingUri)
    assertEquals(0, asked)
  }

  // 28. Not connected: nothing is asked of Spotify or Android.
  @Test fun withoutAnAccountNothingIsAskedOrOpened() = runBlocking {
    val r = Run()
    r.grant = null
    val host = Host(r.connect)
    val result = r.play(host)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail.startsWith(SpotifyProblem.UNLINKED.label))
    assertTrue(r.connect.requests.isEmpty())
    assertEquals(0, host.launches)
  }

  // 31. Without notification access (no local signal) the Web API alone plays and confirms; with it, waits end earlier
  // and every listener is closed.
  @Test fun localSignalsAreOptionalAndAlwaysReleased() = runBlocking {
    val r = Run()
    r.connect.closed()
    var open = 0
    var opened = 0
    val host = object : Host(r.connect, onLaunch = r.connect.appearsAfter(1_000)) {
      override fun watch(onChange: () -> Unit): AutoCloseable { open++; opened++; return AutoCloseable { open-- } }
    }
    assertEquals(OutcomeVerdict.VERIFIED, r.play(host).verdict)
    assertTrue(opened >= 1)
    assertEquals(0, open)
  }

  // 32. «¿Cuál?» is on the panel: Spotify is not opened while the user chooses; the device look is a plain read.
  @Test fun spotifyIsNotOpenedWhileTheUserChooses() = runBlocking {
    val choosing = CompletableDeferred<Unit>()
    val answer = CompletableDeferred<Int?>()
    val memory = object : SpotifyMusicMemory {
      override suspend fun choose(options: List<MusicCandidate>): Int? { choosing.complete(Unit); return answer.await() }
    }
    val r = Run(memory = memory)
    r.connect.closed()
    r.connect.searchAnswer = { reply(it, 200, """{"tracks":{"items":[
      {"uri":"spotify:track:a","name":"Bilordo","artists":[{"id":"uno","name":"Uno"}]},
      {"uri":"spotify:track:b","name":"Bilordo","artists":[{"id":"dos","name":"Dos"}]}]}}""") }
    val host = Host(r.connect, onLaunch = r.connect.appearsAfter(500))
    val request = async { r.play(host, PhoneCommand.MusicSearch("Bilordo", MediaApp.SPOTIFY, MusicKind.TRACK)) }
    withTimeoutOrFail { choosing.await() }
    assertEquals(0, host.launches)
    answer.complete(1)
    val result = request.await()
    assertEquals(1, host.launches)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
  }

  private suspend fun withTimeoutOrFail(block: suspend () -> Unit) {
    val done = kotlinx.coroutines.withTimeoutOrNull(5_000) { block() }
    if (done == null) throw AssertionError("The choice was never asked")
  }

  // 33. Cancelled while the music is resolved: the device look is cancelled with it, nothing opened or written.
  @Test fun cancellingDuringTheResolutionLeavesNothingBehind() = runBlocking {
    val choosing = CompletableDeferred<Unit>()
    val memory = object : SpotifyMusicMemory {
      override suspend fun choose(options: List<MusicCandidate>): Int? { choosing.complete(Unit); kotlinx.coroutines.awaitCancellation() }
    }
    val r = Run(memory = memory)
    r.connect.searchAnswer = { reply(it, 200, """{"tracks":{"items":[
      {"uri":"spotify:track:a","name":"Bilordo","artists":[{"id":"uno","name":"Uno"}]},
      {"uri":"spotify:track:b","name":"Bilordo","artists":[{"id":"dos","name":"Dos"}]}]}}""") }
    val host = Host(r.connect)
    val job = launch { r.play(host, PhoneCommand.MusicSearch("Bilordo", MediaApp.SPOTIFY, MusicKind.TRACK)) }
    withTimeoutOrFail { choosing.await() }
    job.cancelAndJoin()
    assertTrue(job.isCancelled)
    assertEquals(0, host.launches)
    assertTrue(r.connect.writes().isEmpty())
    assertEquals("cancelled", r.last.getString("result"))
    assertEquals("INTERPRETED", r.last.getString("failed_phase"))
  }

  // 34. Artist, album and playlist after a cold start: the context URI goes in the one write.
  @Test fun contextsPlayAfterAColdStartToo() = runBlocking {
    for (kind in listOf(MusicKind.ARTIST, MusicKind.ALBUM, MusicKind.PLAYLIST)) {
      val type = kind.name.lowercase()
      val uri = "spotify:$type:billordo"
      val r = Run()
      r.connect.closed()
      r.connect.searchAnswer = { reply(it, 200, """{"${type}s":{"items":[{"id":"billordo","name":"Billordo","uri":"$uri"}]}}""") }
      val result = r.play(Host(r.connect, onLaunch = r.connect.appearsAfter(1_500)), wanted.copy(kind = kind))
      assertEquals("$kind", OutcomeVerdict.VERIFIED, result.verdict)
      assertEquals(uri, JSONObject(Buffer().also { r.connect.writes().single().body!!.writeTo(it) }.readUtf8()).getString("context_uri"))
    }
  }

  // 35. Already playing what was asked: nothing is restarted.
  @Test fun whatAlreadyPlaysIsNotRestarted() = runBlocking {
    val r = Run()
    r.connect.playing = true
    r.connect.playingUri = track
    val result = r.play()
    assertEquals(ExecutionAttribution.ALREADY, result.attribution)
    assertTrue(r.connect.writes().isEmpty())
  }

  // 36. A catalog refresh at the same time: one token renewal serves both.
  @Test fun aConcurrentCatalogRefreshSharesOneRenewal() = runBlocking {
    val r = Run()
    r.connect.searchAnswer = null
    val refresh = async { runCatching { r.service.refreshCatalog(0) } }
    val result = r.play()
    refresh.await()
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, r.connect.tokenExchanges)
  }

  // 38. Pause and resume keep their behavior: a pause never opens Spotify; a resume on an active player is one write.
  @Test fun pauseAndResumeDoNotChange() = runBlocking {
    val r = Run()
    r.connect.playing = true
    val pause = r.play(Host(r.connect), PhoneCommand.Media(MediaOp.PAUSE, MediaApp.SPOTIFY.packageName))
    assertEquals(OutcomeVerdict.VERIFIED, pause.verdict)
    val resume = r.play(Host(r.connect), PhoneCommand.Media(MediaOp.PLAY, MediaApp.SPOTIFY.packageName))
    assertEquals(OutcomeVerdict.VERIFIED, resume.verdict)
    assertEquals(listOf("/v1/me/player/pause", "/v1/me/player/play"), r.connect.writes().map { it.url.encodedPath })
    val closed = Run()
    closed.connect.closed()
    val host = Host(closed.connect)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, closed.play(host, PhoneCommand.Media(MediaOp.PAUSE, MediaApp.SPOTIFY.packageName)).verdict)
    assertEquals(0, host.launches)
  }

  // Exported diagnosis: stages and timings, never ids, names or what was asked.
  @Test fun theDiagnosisNamesStagesButNoIdentifiers() = runBlocking {
    val r = Run()
    r.connect.closed()
    r.connect.writeAnswers += ::noDevice
    r.play(Host(r.connect, onLaunch = { at(now + 900) { devices = listOf(Dev("secret-device-id", name = "Teléfono de Pablo")) } },
      names = setOf("teléfono de pablo")))
    val text = r.attempts.toString()
    for (private in listOf("secret-device-id", "Pablo", "Billordo", "access", "refresh")) assertFalse(private, text.contains(private))
    for (field in listOf("startup", "phase", "launch_ms", "device_ms", "device_polls", "accepted_ms", "confirmed_ms", "recoveries"))
      assertTrue(field, r.last.has(field))
  }
}
