package com.example.phone

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpotifyWebApiTest {
  private val client = "123456789012345678901234567890ab"
  private val refresh = "sample-refresh-secret"
  private val token = "sample-access-secret"
  private val item = "spotify:track:realtrack"
  private val scope = SpotifyPkce.SCOPES
  private val wanted = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY, MusicKind.TRACK)

  private inner class Harness(
    var granted: String = scope,
    private val override: ((Request) -> Response?)? = null,
  ) {
    var grant: SpotifyGrant? = SpotifyGrant(client, refresh, SpotifyGrant.scopes(granted))
    val attempts = mutableListOf<JSONObject>()
    val requests = mutableListOf<Request>()
    @Volatile var device = """{"devices":[{"id":"speaker-A","is_active":true,"is_restricted":false,"type":"Smartphone"}]}"""
    var currentTrack = item
    var playing = true
    var playingBefore = false
    var contextUri: String? = null
    @Volatile var now = 0L
    @Volatile var written = false
    @Volatile var onRequest: () -> Unit = {}
    val api = SpotifyWebApi(Interceptor { chain ->
      val request = chain.request()
      synchronized(requests) { requests += request }
      onRequest()
      override?.invoke(request) ?: when (request.url.encodedPath) {
        "/api/token" -> {
          val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
          assertTrue(form.contains("client_id=$client"))
          assertTrue(form.contains("refresh_token=${grant?.refresh}"))
          tokenResponse(request, token, granted)
        }
        "/v1/search" -> {
          assertEquals("Bearer $token", request.header("Authorization"))
          assertNull(request.url.queryParameter("market"))
          assertTrue(request.url.queryParameter("limit")!!.toInt() <= 10)
          reply(request, 200, """{"tracks":{"items":[{"uri":"$item","name":"Billordo"}]}}""")
        }
        "/v1/me/player/devices" -> reply(request, 200, device)
        "/v1/me/player/play", "/v1/me/player/pause" -> { written = true; reply(request, 204) }
        "/v1/me/player" -> reply(request, 200, JSONObject().put("is_playing", if (!written) playingBefore else playing)
          .put("device", JSONObject().put("id", "speaker-A"))
          .put("item", JSONObject().put("uri", currentTrack))
          .put("context", contextUri?.let { JSONObject().put("uri", it) }).toString())
        else -> error("Unexpected request path")
      }
    })
    val tokens = SpotifyTokens({ grant to (grant != null) }, { grant = it }, { now }, api)
    // 1.56.0: waits run on this clock, never really sleeping.
    val service = SpotifyService(api, tokens, clock = { now }, sleep = { now += it; kotlinx.coroutines.yield() }) { attempts += it.json() }

    fun paths() = requests.map { "${it.method} ${it.url.encodedPath}" }
    /** Without the Spotify Connect look-up that runs beside the music resolution. */
    fun calls() = paths().filterNot { it == "GET /v1/me/player/devices" }
    fun failure() = attempts.last().getJSONObject("failure")
    fun putBody() = Buffer().also { requests.single { it.method == "PUT" }.body!!.writeTo(it) }.readUtf8()
  }

  private fun reply(request: Request, code: Int, json: String = "", vararg headers: Pair<String, String>): Response =
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
      .body(json.toResponseBody()).apply { headers.forEach { (key, value) -> header(key, value) } }.build()

  private fun tokenResponse(request: Request, access: String, scopes: String, newRefresh: String? = null): Response =
    reply(request, 200, JSONObject().put("access_token", access).put("token_type", "Bearer").put("scope", scopes)
      .put("expires_in", 3_600).put("refresh_token", newRefresh).toString())

  @Test fun authenticatedCatalog403KeepsSpotifyEvidenceAndIsNeverRetried() = runBlocking {
    val h = Harness { request ->
      if (request.url.encodedPath != "/v1/search") null else reply(request, 403,
        """{"error":{"status":403,"message":"Forbidden","reason":"UNKNOWN"}}""",
        "Spotify-Request-Id" to "6ad9575c-a75a-41d2-aa42-31e7f5a08000")
    }
    val result = h.service.execute(wanted)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail.contains("HTTP 403"))
    assertEquals(listOf("POST /api/token", "GET /v1/search"), h.calls())
    assertTrue(h.requests.none { it.method == "PUT" })
    val failure = h.failure()
    assertEquals("DENIED", failure.getString("category"))
    assertEquals("Forbidden", failure.getString("message"))
    assertEquals("UNKNOWN", failure.getString("reason"))
    assertEquals("/v1/search", failure.getString("endpoint"))
    assertEquals(403, failure.getInt("http"))
    assertEquals("6ad9575c-a75a-41d2-aa42-31e7f5a08000", failure.getString("request_id"))
    assertTrue(h.attempts.last().getJSONObject("stage_ms").has("CATALOG"))
  }

  @Test fun rejectsCredentialAndPersonalDataInProviderText() = runBlocking {
    val h = Harness { request ->
      if (request.url.encodedPath != "/v1/search") null else reply(request, 403,
        """{"error":{"message":"Bearer $token $refresh contact@spotify.example","reason":"$refresh"}}""",
        "Spotify-Request-Id" to token)
    }
    val observed = h.service.execute(wanted)
    val export = h.attempts.single().toString() + observed.detail
    for (sensitive in listOf(token, refresh, client, "contact@spotify.example", "Billordo", "Authorization"))
      assertFalse(export.contains(sensitive))
    assertFalse(h.failure().has("message"))
    assertFalse(h.failure().has("reason"))
    assertFalse(h.failure().has("request_id"))
  }

  @Test fun tokenRejectedDuringSearchIsRenewedOnceAndRotationIsSaved() = runBlocking {
    var refreshes = 0
    var catalog = 0
    val h = Harness { request ->
      when (request.url.encodedPath) {
        "/api/token" -> {
          refreshes++
          tokenResponse(request, if (refreshes == 1) "stale" else token, scope, if (refreshes == 2) "rotated" else null)
        }
        "/v1/search" -> {
          catalog++
          if (catalog == 1) {
            assertEquals("Bearer stale", request.header("Authorization"))
            reply(request, 401, """{"error":{"message":"The access token expired"}}""")
          } else null
        }
        else -> null
      }
    }
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(wanted).verdict)
    assertEquals(2, refreshes)
    assertEquals("rotated", h.grant?.refresh)
  }

  @Test fun revokedGrantIsDistinguishedFromAForbiddenCatalogCall() = runBlocking {
    val h = Harness { request -> reply(request, 400, """{"error":"invalid_grant","error_description":"Refresh token revoked"}""") }
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, h.service.execute(wanted).verdict)
    assertEquals("EXPIRED", h.failure().getString("category"))
    assertEquals("invalid_grant", h.failure().getString("reason"))
    assertEquals(listOf("POST /api/token"), h.paths())
    assertEquals(refresh, h.grant?.refresh)
  }

  @Test fun validOldAuthorizationCanSearchButCannotControlPlayback() = runBlocking {
    val h = Harness(granted = SpotifyPkce.PLAYLISTS)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, h.service.execute(wanted).verdict)
    assertEquals("SCOPES", h.failure().getString("category"))
    // 1.56.0: the permissions are checked before searching, asking «¿Cuál?» or opening Spotify.
    assertEquals(listOf("POST /api/token"), h.paths())
    val check = h.service.diagnose(configured = true, stored = true)
    assertTrue(check.renewed && check.catalog)
    assertEquals(false, check.readPlayback)
    assertEquals(false, check.modifyPlayback)
    assertEquals("Conexión degradada", check.state)
    assertTrue(h.requests.none { it.method == "PUT" })
  }

  @Test fun aSlowSearchStillPlays() = runBlocking {
    val h = Harness { request ->
      if (request.url.encodedPath == "/v1/search") Thread.sleep(3_650)
      null
    }
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(wanted).verdict)
    assertTrue(h.attempts.single().getJSONObject("stage_ms").getLong("CATALOG") >= 3_500)
  }

  @Test fun rateLimitHonorsRetryAfterAcrossOperationsWithoutRetrying() = runBlocking {
    val h = Harness { request ->
      if (request.url.encodedPath == "/v1/search")
        reply(request, 429, """{"error":{"message":"Rate limit exceeded"}}""", "Retry-After" to "1200")
      else null
    }
    h.service.execute(wanted)
    val retryAt = h.failure().getLong("retry_after_until")
    assertTrue(retryAt > System.currentTimeMillis() + 1_198_000)
    h.service.execute(wanted)
    assertEquals(retryAt, h.failure().getLong("retry_after_until"))
    assertEquals(listOf("POST /api/token", "GET /v1/search"), h.calls())
  }

  @Test fun networkFailureHasStageAndNoProviderPayload() = runBlocking {
    val h = Harness { request ->
      if (request.url.encodedPath == "/v1/search") throw java.net.UnknownHostException("private upstream")
      null
    }
    h.service.execute(wanted)
    assertEquals("NETWORK", h.failure().getString("category"))
    assertEquals("CATALOG", h.failure().getString("stage"))
    assertFalse(h.attempts.toString().contains("private upstream"))
  }

  @Test fun invalidJsonAndEmptySearchHaveDifferentOutcomes() = runBlocking {
    val invalid = Harness { req ->
      if (req.url.encodedPath == "/v1/search") reply(req, 200, "<html>") else null
    }
    invalid.service.execute(wanted)
    assertEquals("RESPONSE", invalid.failure().getString("category"))
    val empty = Harness { req ->
      if (req.url.encodedPath == "/v1/search") reply(req, 200, """{"tracks":{"items":[]}}""") else null
    }
    empty.service.execute(wanted)
    assertEquals("NOT_FOUND", empty.failure().getString("category"))
    assertTrue(empty.requests.none { it.method == "PUT" })
  }

  @Test fun trackPlaybackIsVerifiedOnTheDeviceWithTheRequestedUri() = runBlocking {
    val h = Harness()
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(wanted).verdict)
    // The device look-up runs beside the search (1.56.0): one listing, whichever answers first.
    assertEquals(listOf("POST /api/token", "GET /v1/me/player/devices", "GET /v1/search").sorted(), h.paths().take(3).sorted())
    assertEquals(listOf("GET /v1/me/player", "PUT /v1/me/player/play", "GET /v1/me/player"), h.paths().drop(3))
    assertEquals(item, JSONObject(h.putBody()).getJSONArray("uris").getString(0))
    assertEquals("confirmed", h.attempts.last().getString("verification"))
  }

  @Test fun activeRemoteDeviceIsUsedWithoutTransferringToTheInactivePhone() = runBlocking {
    val h = Harness()
    h.device = """{"devices":[{"id":"phone-B","is_active":false,"is_restricted":false,"type":"Smartphone"},
      {"id":"speaker-A","is_active":true,"is_restricted":false,"type":"Speaker"}]}"""
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(wanted).verdict)
    val write = h.requests.single { it.method == "PUT" }
    assertNull(write.url.queryParameter("device_id"))
    assertEquals("/v1/me/player/play", write.url.encodedPath)
    assertFalse(h.attempts.toString().contains("speaker-A"))
  }

  @Test fun playTargetsTheOnlyAvailableInactiveDeviceWithoutLaunchingSpotify() = runBlocking {
    val h = Harness()
    h.device = h.device.replace("\"is_active\":true", "\"is_active\":false")
    var launched = false
    val result = h.service.execute(wanted) { launched = true; true }
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertFalse(launched)
    assertEquals("speaker-A", h.requests.single { it.method == "PUT" }.url.queryParameter("device_id"))
  }

  @Test fun coldStartWaitsForConnectAndContinuesWithTheOriginalTrack() = runBlocking {
    val h = Harness()
    val available = h.device.replace("\"is_active\":true", "\"is_active\":false")
    h.device = """{"devices":[]}"""
    var launches = 0
    var appearAt = Long.MAX_VALUE
    h.onRequest = { if (h.now >= appearAt) h.device = available }
    val result = h.service.execute(wanted) {
      launches++
      appearAt = h.now + 500
      true
    }
    assertEquals(1, launches)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertTrue(h.paths().count { it == "GET /v1/me/player/devices" } > 2)
    assertEquals("speaker-A", h.requests.single { it.method == "PUT" }.url.queryParameter("device_id"))
    assertEquals(item, JSONObject(h.putBody()).getJSONArray("uris").getString(0))
    assertEquals("device_available", h.attempts.last().getString("player_launch"))
  }

  @Test fun aDefinitivelyRejectedStaleDeviceCanRecoverOnceThroughTheLauncher() = runBlocking {
    var writes = 0
    val h = Harness { request ->
      if (request.url.encodedPath == "/v1/me/player/play" && ++writes == 1)
        reply(request, 404, """{"error":{"message":"Player command failed: No active device found","reason":"NO_ACTIVE_DEVICE"}}""")
      else null
    }
    val available = h.device
    h.device = available.replace("\"is_active\":true", "\"is_active\":false")
    var launches = 0
    val result = h.service.execute(wanted) {
      launches++
      h.device = available
      true
    }
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, launches)
    assertEquals(2, writes)
    val playRequests = h.requests.filter { it.method == "PUT" }
    assertEquals("speaker-A", playRequests[0].url.queryParameter("device_id"))
    assertNull(playRequests[1].url.queryParameter("device_id"))
  }

  @Test fun cancellationDuringColdStartCannotSendALatePlayRequest() = runBlocking {
    val h = Harness()
    h.device = """{"devices":[]}"""
    val launched = CompletableDeferred<Unit>()
    val job = launch { h.service.execute(wanted) { launched.complete(Unit); true } }
    launched.await()
    job.cancelAndJoin()
    assertTrue(h.requests.none { it.method == "PUT" })
    assertEquals("cancelled", h.attempts.last().getString("result"))
  }

  @Test fun anActiveDeviceThatAppearsBeforeTheWriteTakesPriority() = runBlocking {
    var probes = 0
    val h = Harness { request ->
      if (request.url.encodedPath != "/v1/me/player/devices") null else {
        probes++
        reply(request, 200, """{"devices":[{"id":"speaker-A","is_active":${probes > 1},"is_restricted":false}]}""")
      }
    }
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(wanted).verdict)
    assertNull(h.requests.single { it.method == "PUT" }.url.queryParameter("device_id"))
  }

  @Test fun pauseAndOnDemandDiagnosticsDoNotStartAnInactiveDevice() = runBlocking {
    val h = Harness()
    h.device = h.device.replace("\"is_active\":true", "\"is_active\":false")
    val pause = PhoneCommand.Media(MediaOp.PAUSE, MediaApp.SPOTIFY.packageName)
    val result = h.service.execute(pause) { error("Pause must not open Spotify") }
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertEquals(SpotifyDeviceStatus.READY, h.service.diagnose(true, true).device)
    assertTrue(h.requests.none { it.method == "PUT" })
  }

  @Test fun missingOrRestrictedDevicesCannotReceiveAWrite() = runBlocking {
    val none = Harness()
    none.device = """{"devices":[]}"""
    none.service.execute(wanted)
    assertEquals("NO_DEVICE", none.failure().getString("category"))
    assertEquals(SpotifyDeviceStatus.NONE, none.service.diagnose(true, true).device)
    val restricted = Harness()
    restricted.device = restricted.device.replace("\"is_restricted\":false", "\"is_restricted\":true")
    restricted.service.execute(wanted)
    assertEquals("RESTRICTED", restricted.failure().getString("category"))
    assertTrue((none.requests + restricted.requests).none { it.method == "PUT" })
  }

  @Test fun acceptedRequestWithDifferentContentIsUnconfirmed() = runBlocking {
    val h = Harness()
    h.currentTrack = "spotify:track:unrelated"
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, h.service.execute(wanted).verdict)
    assertEquals("accepted", h.attempts.last().getString("result"))
    assertEquals("unconfirmed", h.attempts.last().getString("verification"))
    assertEquals(1, h.requests.count { it.method == "PUT" })
  }

  @Test fun pauseAndResumeAreReadBackThroughThePlayer() = runBlocking {
    val h = Harness()
    h.playingBefore = true
    h.playing = false
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(PhoneCommand.Media(MediaOp.PAUSE, MediaApp.SPOTIFY.packageName)).verdict)
    assertEquals(listOf("PUT /v1/me/player/pause"), h.paths().filter { it.startsWith("PUT") })
    h.requests.clear()
    h.written = false
    h.playingBefore = false
    h.playing = true
    assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(PhoneCommand.Media(MediaOp.PLAY, MediaApp.SPOTIFY.packageName)).verdict)
    assertEquals(listOf("PUT /v1/me/player/play"), h.paths().filter { it.startsWith("PUT") })
  }

  @Test fun connectionTestChecksTheApiAndDeviceWithoutStartingPlayback() = runBlocking {
    val h = Harness()
    val check = h.service.diagnose(true, true)
    assertEquals("API operativa", check.state)
    assertTrue(check.renewed && check.catalog && check.readPlayback == true && check.modifyPlayback == true)
    assertEquals(SpotifyDeviceStatus.AVAILABLE, check.device)
    assertTrue(h.requests.none { it.method == "PUT" })
    assertEquals("not_attempted", h.attempts.single().getString("verification"))
  }

  @Test fun legacyGrantRoundTripsWithItsOwnClientAndScopes() {
    val legacy = SpotifyGrant.decode(refresh, client)!!
    assertEquals(client, legacy.client)
    assertEquals(setOf(SpotifyPkce.PLAYLISTS), legacy.scopes)
    val upgraded = SpotifyGrant.decode(legacy.encode(), "00000000000000000000000000000000")!!
    assertEquals(client, upgraded.client)
    assertEquals(refresh, upgraded.refresh)
    assertEquals(legacy.scopes, upgraded.scopes)
    assertFalse(upgraded.toString().contains(refresh))
  }
  @Test fun persistsAndExportsTheLastErrorAcrossStoreInstancesAndSuccessfulAttempts() {
    val dir = kotlin.io.path.createTempDirectory("spotify-diagnostics-test").toFile()
    try {
      val file = java.io.File(dir, "health.json")
      val original = SpotifyDiagnostics(file)
      val error = SpotifyAttempt("play").apply {
        result = "failed"
        failure = SpotifyErrorResponse.read(SpotifyStage.CATALOG, "/v1/search", ProviderHttp.BoundedResponse(
          403, emptyMap(), """{"error":{"message":"Forbidden","reason":"$refresh"}}""".toByteArray()), null)
      }
      original.record(error)
      repeat(15) { original.record(SpotifyAttempt("play").apply { result = "confirmed" }) }
      val reopened = SpotifyDiagnostics(file)
      val last = reopened.lastError()!!
      assertEquals(403, last.getJSONObject("failure").getInt("http"))
      assertEquals("Forbidden", last.getJSONObject("failure").getString("message"))
      val report = JSONObject(HealthSnapshot().sanitizedReport(0L, emptySet(), spotify = reopened.report()))
        .getJSONObject("spotify")
      assertEquals(12, report.getJSONArray("recent_attempts").length())
      assertEquals("/v1/search", report.getJSONObject("last_error").getJSONObject("failure").getString("endpoint"))
      assertFalse(report.toString().contains(refresh))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun aConfirmedExistingPlaybackIsLeftAlone() = runBlocking {
    val h = Harness()
    h.playingBefore = true
    val result = h.service.execute(wanted)
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(ExecutionAttribution.ALREADY, result.attribution)
    assertTrue(h.requests.none { it.method == "PUT" })
  }

  @Test fun artistAlbumAndPlaylistUseContextUrisAndRequireTheSameContextOnReadback() = runBlocking {
    for (kind in listOf(MusicKind.ARTIST, MusicKind.ALBUM, MusicKind.PLAYLIST)) {
      val type = kind.name.lowercase()
      val context = "spotify:$type:item1"
      val h = Harness(granted = "${SpotifyPkce.READ_PLAYBACK} ${SpotifyPkce.MODIFY_PLAYBACK}") { request ->
        if (request.url.encodedPath != "/v1/search") null else reply(request, 200,
          """{"${type}s":{"items":[{"id":"item1","name":"Billordo","uri":"$context"}]}}""")
      }
      h.contextUri = context
      assertEquals(OutcomeVerdict.VERIFIED, h.service.execute(wanted.copy(kind = kind)).verdict)
      assertEquals(context, JSONObject(h.putBody()).getString("context_uri"))
    }
  }

  @Test fun replacingTheGrantInvalidatesTheOldSessionAndCachedAccessToken() = runBlocking {
    var stored = SpotifyGrant(client, refresh, SpotifyGrant.scopes(scope))
    val differentClient = "abcdef0123456789abcdef0123456789"
    val api = SpotifyWebApi(Interceptor { chain ->
      val request = chain.request()
      val form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
      assertTrue(form.contains("client_id=${stored.client}"))
      assertTrue(form.contains("refresh_token=${stored.refresh}"))
      tokenResponse(request, if (stored.client == client) "old" else "new", scope)
    })
    val store = SpotifyTokens({ stored to true }, { stored = it }, { 0L }, api)
    val oldAttempt = SpotifyAttempt("play")
    val oldSession = store.session(oldAttempt)
    assertEquals("old", store.token(oldSession, oldAttempt).value)
    store.replace { stored = SpotifyGrant(differentClient, "new-refresh", SpotifyGrant.scopes(scope)) }
    assertTrue(runCatching { store.token(oldSession, oldAttempt) }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    val newAttempt = SpotifyAttempt("play")
    assertEquals("new", store.token(store.session(newAttempt), newAttempt).value)
  }

}
