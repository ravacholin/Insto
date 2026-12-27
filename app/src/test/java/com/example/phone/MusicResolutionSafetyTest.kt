package com.example.phone

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * La resolución musical de 1.57.0 contra una Web API simulada: qué suena, qué se pregunta y qué no suena nunca
 * (una pregunta sin respuesta, un parecido bajo, algo rechazado, un título exacto con otro artista); la recuperación
 * con su presupuesto y la segunda escucha (distinta, peor, sin audio); el camino habitual sin búsquedas de más; y el
 * refresco del catálogo con fuentes que fallan.
 */
class MusicResolutionSafetyTest {
  private val client = "123456789012345678901234567890ab"

  @Before @After fun reset() {
    SpotifyRetryMemory.clear()
    SpotifyDeviceHint.clear()
    MusicLearning.clear()
  }

  /** Una Web API con un reproductor activo y respuestas de búsqueda por consulta. */
  private inner class Api {
    var now = 0L
    val requests = mutableListOf<Request>()
    var playing: String? = null
    /** Respuesta por «tipo|consulta»; lo que no está responde vacío. */
    val search = mutableMapOf<String, String>()
    /** Respuesta por ruta del catálogo personal (me/...); un número es un código HTTP y una función la da por pedido. */
    val library = mutableMapOf<String, Any>()

    fun searches() = requests.filter { it.url.encodedPath == "/v1/search" }
    fun writes() = requests.filter { it.method == "PUT" }

    val web = SpotifyWebApi(Interceptor { chain ->
      val request = chain.request()
      now += 50
      synchronized(requests) { requests += request }
      val path = request.url.encodedPath
      when {
        path == "/api/token" -> reply(request, 200, JSONObject().put("access_token", "a").put("token_type", "Bearer")
          .put("scope", SpotifyPkce.SCOPES).put("expires_in", 3_600).toString())
        path == "/v1/search" -> {
          val key = request.url.queryParameter("type") + "|" + request.url.queryParameter("q")
          reply(request, 200, search[key] ?: """{"artists":{"items":[]},"tracks":{"items":[]},"albums":{"items":[]},"playlists":{"items":[]}}""")
        }
        path == "/v1/me/player/devices" -> reply(request, 200, """{"devices":[{"id":"phone","is_active":true,"is_restricted":false,"type":"Smartphone","name":"Teléfono"}]}""")
        path == "/v1/me/player/play" -> {
          val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
          val json = JSONObject(body.ifBlank { "{}" })
          playing = json.optJSONArray("uris")?.getString(0) ?: json.optString("context_uri")
          reply(request, 204)
        }
        path == "/v1/me/player" -> reply(request, 200, JSONObject().put("is_playing", playing != null)
          .put("device", JSONObject().put("id", "phone")).put("item", JSONObject().put("uri", playing))
          .put("context", JSONObject().put("uri", playing)).toString())
        path.startsWith("/v1/me/") -> when (val answer = library[path.removePrefix("/v1/")].let { a ->
          @Suppress("UNCHECKED_CAST") (a as? (okhttp3.HttpUrl) -> Any)?.invoke(request.url) ?: a }) {
          is Int -> reply(request, answer, if (answer == 429) "" else """{"error":{"status":$answer,"message":"no"}}""",
            *(if (answer == 429) arrayOf("Retry-After" to "30") else emptyArray()))
          is String -> reply(request, 200, answer)
          else -> reply(request, 200, """{"items":[],"artists":{"items":[]}}""")
        }
        else -> reply(request, 404, "{}")
      }
    })
  }

  private fun reply(request: Request, code: Int, json: String = "", vararg headers: Pair<String, String>): Response =
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
      .body(json.toResponseBody()).apply { headers.forEach { (k, v) -> header(k, v) } }.build()

  /** Lo que la resolución pide fuera de lo puro, anotado. */
  private open inner class Memory(
    var catalog: MusicCatalog = MusicCatalog.EMPTY,
    var aliases: List<MusicAlias> = emptyList(),
    var answer: (List<MusicCandidate>) -> Int? = { null },
    var settings: MusicRecognitionSettings = MusicRecognitionSettings.DEFAULT,
    var heard: String? = null,
  ) : SpotifyMusicMemory {
    val asked = mutableListOf<List<MusicCandidate>>()
    val learned = mutableListOf<MusicAlias>()
    val inferred = mutableListOf<MusicAlias>()
    val confirmed = mutableListOf<SpotifyLink>()
    val traces = mutableListOf<JSONObject>()
    var rehears = 0
    val prompts = mutableListOf<String>()
    override fun catalog() = catalog
    override fun aliases() = aliases
    override fun learn(alias: MusicAlias) { learned += alias }
    override fun infer(alias: MusicAlias) { inferred += alias }
    override fun confirmed(link: SpotifyLink) { confirmed += link }
    override fun settings() = settings
    override fun trace(trace: MusicTrace) { traces += trace.json() }
    override suspend fun choose(options: List<MusicCandidate>): Int? { asked += options; return answer(options) }
    override suspend fun rehear(command: PhoneCommand.MusicSearch, prompt: String, timeoutMillis: Long): MusicRehearing? {
      val text = heard ?: return null
      rehears++
      prompts += prompt
      return MusicRehearing(text, "whisper-large-v3-turbo", 400)
    }
  }

  private inner class Run(val api: Api = Api(), val memory: Memory = Memory()) {
    var grant: SpotifyGrant? = SpotifyGrant(client, "refresh", SpotifyGrant.scopes(SpotifyPkce.SCOPES))
    val tokens = SpotifyTokens({ grant to (grant != null) }, { grant = it }, { api.now }, api.web)
    val service = SpotifyService(api.web, tokens, memory, clock = { api.now }, sleep = { api.now += it; yield() }) {}
    suspend fun play(command: PhoneCommand.MusicSearch) = service.execute(command, SpotifyPlayerHost.NONE)
  }

  private fun artists(vararg names: Pair<String, String>) =
    """{"artists":{"items":[${names.joinToString(",") { (id, name) -> """{"id":"$id","name":"$name","uri":"spotify:artist:$id"}""" }}]},"tracks":{"items":[]}}"""

  private fun tracks(vararg t: Triple<String, String, String>) =
    """{"tracks":{"items":[${t.joinToString(",") { (id, name, artist) ->
      """{"uri":"spotify:track:$id","name":"$name","artists":[{"id":"x$artist","name":"$artist"}]}""" }}]}}"""

  private fun artist(name: String) = PhoneCommand.MusicSearch(name, MediaApp.SPOTIFY, MusicKind.ARTIST, artist = name)

  // ——— Lo que suena y lo que no ———

  @Test fun theUsualPathIsUnchangedOneSearchNoRecoveryNoSecondHearing() = runBlocking {
    val r = Run()
    r.memory.heard = "no debería usarse"
    r.api.search["artist|Billordo"] = artists("b" to "Billordo")
    val result = r.play(artist("Billordo"))
    assertEquals(result.detail + " " + r.api.requests.map { it.method + " " + it.url }, OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals(1, r.api.searches().size)
    assertEquals(0, r.memory.rehears)
    assertTrue(r.memory.asked.isEmpty())
    assertFalse(r.memory.traces.single().getBoolean("recovery"))
  }

  @Test fun anUnansweredQuestionNeverPlaysTheFirstOption() = runBlocking {
    val r = Run()
    r.api.search["track|Bilordo"] = tracks(Triple("a", "Bilordo", "Uno"), Triple("b", "Bilordo", "Dos"))
    val result = r.play(PhoneCommand.MusicSearch("Bilordo", MediaApp.SPOTIFY, MusicKind.TRACK))
    assertEquals(1, r.memory.asked.size)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(result.detail, result.detail.startsWith(SpotifyProblem.UNCHOSEN.label))
    assertTrue(r.api.writes().isEmpty())
    assertEquals("duda sin respuesta", r.memory.traces.single().getString("decision"))
  }

  @Test fun aChoiceIsPlayedAndLearnedAsAConfirmedAlias() = runBlocking {
    val r = Run()
    r.memory.answer = { 1 }
    r.api.search["track|Bilordo"] = tracks(Triple("a", "Bilordo", "Uno"), Triple("b", "Bilordo", "Dos"))
    assertEquals(OutcomeVerdict.VERIFIED, r.play(PhoneCommand.MusicSearch("Bilordo", MediaApp.SPOTIFY, MusicKind.TRACK)).verdict)
    val played = r.api.playing
    assertTrue(played == "spotify:track:a" || played == "spotify:track:b")
    // Lo elegido con el mismo nombre no es un alias nuevo (no corrige nada); sí entra al catálogo personal.
    assertEquals(listOf(played), r.memory.confirmed.map { it.uri })
  }

  @Test fun aLowSimilarityResultNeverPlays() = runBlocking {
    val r = Run(memory = Memory(settings = MusicRecognitionSettings(recovery = false, rehear = false, learning = true)))
    r.api.search["artist|Sumo"] = artists("h" to "Humo del Paraná Profundo")
    val result = r.play(artist("Sumo"))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(r.api.writes().isEmpty())
  }

  @Test fun theRightTitleByTheWrongArtistIsAskedNeverPlayed() = runBlocking {
    val r = Run(memory = Memory(settings = MusicRecognitionSettings(recovery = false, rehear = false, learning = true)))
    r.api.search["track|track:Creep artist:Radiohead"] = tracks(Triple("tlc", "Creep", "TLC"))
    r.api.search["track|Creep Radiohead"] = tracks(Triple("tlc", "Creep", "TLC"))
    val result = r.play(PhoneCommand.MusicSearch("Creep Radiohead", MediaApp.SPOTIFY, MusicKind.TRACK, artist = "Radiohead", title = "Creep"))
    assertTrue(r.api.writes().isEmpty())
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
  }

  @Test fun personalHistoryNeverReplacesAnExactlyDifferentArtist() = runBlocking {
    // La persona escucha mucho a Billordo, pero pidió «Bilardo» y existe.
    val catalog = MusicCatalog(listOf(MusicCatalogEntry("Billordo", "b", "spotify:artist:b", MusicCatalogEntry.Kind.ARTIST, 1.0)))
    val r = Run(memory = Memory(catalog = catalog))
    r.api.search["artist|Bilardo"] = artists("bi" to "Bilardo")
    r.play(artist("Bilardo"))
    assertEquals("spotify:artist:bi", r.api.playing)
  }

  @Test fun aRejectedEntityNeverComesBackThroughAnAliasOrTheCatalog() = runBlocking {
    val aliases = listOf(MusicAlias("radio jed", "Radiohead", "spotify:artist:rh", null, 1),
      MusicAlias("radio jed", "Radiohead", "spotify:artist:rh", null, 2, status = MusicAlias.Status.REJECTED, confirmations = 0, rejections = 1))
      .let { MusicAliases.reject(MusicAliases.put(emptyList(), it[0]), "radio jed", "spotify:artist:rh", "Radiohead", null, 3) }
    val catalog = MusicCatalog(listOf(MusicCatalogEntry("Radiohead", "rh", "spotify:artist:rh", MusicCatalogEntry.Kind.ARTIST, 1.0)))
    val r = Run(memory = Memory(catalog, aliases, settings = MusicRecognitionSettings(recovery = false, rehear = false, learning = true)))
    r.api.search["artist|radio jed"] = artists("rh" to "Radiohead")
    r.play(artist("radio jed"))
    assertFalse(r.api.playing == "spotify:artist:rh")
    assertTrue(r.memory.asked.none { options -> options.any { it.link.uri == "spotify:artist:rh" } })
  }

  @Test fun noEraEstoWithTheSameNameAsksForTheOthersAndNeverPlaysSilently() = runBlocking {
    val r = Run()
    MusicLearning.played("Bilordo", "spotify:artist:mal")
    MusicLearning.reject("Bilordo")
    r.api.search["artist|Bilordo"] = artists("mal" to "Bilordo", "bien" to "Billordo")
    val result = r.play(artist("Bilordo"))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(r.memory.asked.single().none { it.link.uri == "spotify:artist:mal" })
    assertTrue(r.api.writes().isEmpty())
  }

  // ——— Recuperación y segunda escucha ———

  @Test fun theSecondHearingResolvesWhatTheFirstMissed() = runBlocking {
    val r = Run()
    r.memory.heard = "poné Radiohead en Spotify"
    r.api.search["artist|radio jed"] = artists("rf" to "Radio Futura")
    r.api.search["artist|Radiohead"] = artists("rh" to "Radiohead")
    val result = r.play(artist("radio jed"))
    assertEquals(1, r.memory.rehears)
    assertTrue(r.memory.prompts.single().startsWith("Pedido de música en Spotify."))
    assertFalse("nunca lo mal oído como referencia", r.memory.prompts.single().contains("radio jed"))
    assertEquals(OutcomeVerdict.VERIFIED, result.verdict)
    assertEquals("spotify:artist:rh", r.api.playing)
    val trace = r.memory.traces.single()
    assertEquals("distinta", trace.getString("rehear"))
    assertEquals("whisper-large-v3-turbo", trace.getString("rehear_model"))
    assertTrue(trace.getInt("extra_searches") in 1..MusicRecoveryBudget.MAX_SEARCHES)
    // Resuelto sin preguntar: solo una inferencia, nunca un alias confirmado.
    assertTrue(r.memory.learned.isEmpty())
    assertEquals("Radiohead", r.memory.inferred.single().canonical)
  }

  @Test fun aWorseOrMissingSecondHearingKeepsTheFirstResult() = runBlocking {
    for (heard in listOf("poné una alarma", null)) {
      val r = Run()
      r.memory.heard = heard
      r.api.search["track|Bilordo"] = tracks(Triple("a", "Bilordo", "Uno"), Triple("b", "Bilordo", "Dos"))
      r.memory.answer = { 0 }
      assertEquals(OutcomeVerdict.VERIFIED, r.play(PhoneCommand.MusicSearch("Bilordo", MediaApp.SPOTIFY, MusicKind.TRACK)).verdict)
      assertEquals(1, r.memory.asked.size)
      assertTrue(r.memory.traces.single().getString("rehear") in setOf("sin audio", "igual", "vacía"))
    }
  }

  @Test fun recoveryNeverExceedsItsSearchBudget() = runBlocking {
    val r = Run()
    r.memory.heard = "poné portis jed jed jed"
    val result = r.play(PhoneCommand.MusicSearch("portis jed nada", MediaApp.SPOTIFY, MusicKind.AUTO))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, result.verdict)
    assertTrue(r.api.searches().size <= 1 + MusicRecoveryBudget.MAX_SEARCHES)
    assertTrue(r.memory.rehears <= 1)
    assertTrue(r.api.writes().isEmpty())
  }

  @Test fun withRecoveryOffThereAreNoExtraCalls() = runBlocking {
    val r = Run(memory = Memory(settings = MusicRecognitionSettings(recovery = false, rehear = true, learning = true), heard = "poné Radiohead"))
    r.api.search["artist|radio jed"] = artists("rf" to "Radio Futura")
    r.play(artist("radio jed"))
    assertEquals(1, r.api.searches().size)
    assertEquals(0, r.memory.rehears)
  }

  @Test fun aUniqueExactEntryOfTheCatalogPlaysWithoutSearching() = runBlocking {
    val catalog = MusicCatalog(listOf(MusicCatalogEntry("Francisco Bochatón", "fb", "spotify:artist:fb", MusicCatalogEntry.Kind.ARTIST, 1.0)))
    val r = Run(memory = Memory(catalog))
    assertEquals(OutcomeVerdict.VERIFIED, r.play(artist("Francisco Bochatón")).verdict)
    assertEquals(0, r.api.searches().size)
    assertEquals("catálogo", r.memory.traces.single().getString("decision"))
  }

  // ——— El catálogo ———

  @Test fun eachCatalogSourceDegradesOnItsOwn() = runBlocking {
    val r = Run()
    r.api.library["me/top/artists"] = """{"items":[{"id":"a1","name":"Radiohead"}]}"""
    r.api.library["me/albums"] = 403
    r.api.library["me/tracks"] = 404
    val previous = MusicCatalogBuilder()
      .savedAlbums(JSONObject("""{"items":[{"album":{"id":"al","uri":"spotify:album:al","name":"Homogenic"}}]}""")).build(1)
    val fresh = r.service.refreshCatalog(10, previous)!!
    assertTrue(fresh.artists.any { it.name == "Radiohead" })
    assertTrue("lo de la fuente que falló se conserva", fresh.albums.any { it.name == "Homogenic" })
  }

  /** [total] álbumes guardados de a páginas, como los da Spotify; [page] puede contestar otra cosa por desplazamiento y tamaño. */
  private fun Run.albums(total: Int, page: (offset: Int, limit: Int) -> Any? = { _, _ -> null }) {
    api.library["me/albums"] = { url: okhttp3.HttpUrl ->
      val offset = url.queryParameter("offset")!!.toInt()
      val limit = url.queryParameter("limit")!!.toInt()
      page(offset, limit) ?: JSONObject().put("next", if (offset + limit < total) "más" else JSONObject.NULL)
        .put("items", org.json.JSONArray((offset until minOf(offset + limit, total)).map { i ->
          JSONObject("""{"album":{"id":"al$i","uri":"spotify:album:al$i","name":"Álbum $i","artists":[{"id":"a1","name":"Björk"}]}}""") })).toString()
    }
  }
  private fun Run.pages() = api.requests.filter { it.url.encodedPath == "/v1/me/albums" }
    .map { it.url.queryParameter("offset")!!.toInt() to it.url.queryParameter("limit")!!.toInt() }
  private val huge get() = """{"items":[],"relleno":"${"x".repeat(1_000_000)}"}"""

  @Test fun savedAlbumsAreReadByPagesUpToFiftyAndStopWhenThereAreNoMore() = runBlocking {
    val many = Run().apply { albums(120) }
    val fresh = many.service.refreshCatalog(10)!!
    assertEquals(listOf(0 to 20, 20 to 20, 40 to 10), many.pages())
    assertEquals(50, fresh.albums.size)
    // El tope por artista vale sobre el total: lo mismo que con los cincuenta en una sola respuesta.
    val whole = MusicCatalogBuilder().savedAlbums(JSONObject().put("items", org.json.JSONArray((0 until 50).map { i ->
      JSONObject("""{"album":{"id":"al$i","uri":"spotify:album:al$i","name":"Álbum $i","artists":[{"id":"a1","name":"Björk"}]}}""") }))).build(10)
    assertEquals(whole.artists.single().weight, fresh.artists.single().weight, 0.0001)
    val few = Run().apply { albums(25) }
    assertEquals(25, few.service.refreshCatalog(10)!!.albums.size)
    assertEquals(listOf(0 to 20, 20 to 20), few.pages())
  }

  @Test fun aPageOverTheLimitIsAskedAgainOnceWithHalfTheSize() = runBlocking {
    val r = Run().apply { albums(30) { _, limit -> huge.takeIf { limit > 10 } } }
    var failed: Set<MusicCatalogEntry.Source>? = null
    val fresh = r.service.refreshCatalog(10) { failed = it }!!
    assertEquals(listOf(0 to 20, 0 to 10, 10 to 10, 20 to 10), r.pages())
    assertEquals(30, fresh.albums.size)
    assertEquals(emptySet<MusicCatalogEntry.Source>(), failed)
    val stuck = Run().apply { albums(30) { _, _ -> huge } }
    stuck.service.refreshCatalog(10) { failed = it }
    assertEquals("Un solo reintento", listOf(0 to 20, 0 to 10), stuck.pages())
    assertEquals(setOf(MusicCatalogEntry.Source.SAVED_ALBUMS), failed)
  }

  @Test fun aFailedSecondPageUsesTheFirstAndKeepsTheRestFromBefore() = runBlocking {
    val r = Run().apply { albums(40) { offset, _ -> 500.takeIf { offset == 20 } } }
    val previous = MusicCatalogBuilder().savedAlbums(JSONObject(
      """{"items":[{"album":{"id":"viejo","uri":"spotify:album:viejo","name":"Homogenic"}}]}""")).build(1)
    var failed: Set<MusicCatalogEntry.Source>? = null
    val fresh = r.service.refreshCatalog(10, previous) { failed = it }!!
    assertEquals(setOf(MusicCatalogEntry.Source.SAVED_ALBUMS), failed)
    assertEquals(21, fresh.albums.size)
    assertTrue(fresh.albums.any { it.name == "Homogenic" })
  }

  @Test fun aTrackTakenOutOfFavouritesDisappearsEvenIfTheAlbumsFail() = runBlocking {
    val r = Run().apply { api.library["me/albums"] = 500 }
    val previous = MusicCatalogBuilder()
      .savedTracks(JSONObject("""{"items":[{"track":{"id":"t1","uri":"spotify:track:t1","name":"Hyperballad","artists":[]}}]}"""))
      .savedAlbums(JSONObject("""{"items":[{"album":{"id":"al","uri":"spotify:album:al","name":"Homogenic"}}]}""")).build(1)
    val fresh = r.service.refreshCatalog(10, previous)!!
    assertTrue(fresh.tracks.isEmpty())
    assertEquals(listOf("Homogenic"), fresh.albums.map { it.name })
  }

  @Test fun aRateLimitStopsTheRefreshAndKeepsWhatWasThere() = runBlocking {
    val r = Run()
    r.api.library["me/top/artists"] = 429
    val previous = MusicCatalog.EMPTY.confirm(SpotifyLink("spotify:artist:x", "Confirmado"), 1)
    val fresh = r.service.refreshCatalog(10, previous)
    assertNull("sin ninguna fuente, el catálogo anterior queda", fresh)
    val calls = r.api.requests.count { it.url.encodedPath.startsWith("/v1/me/") }
    assertEquals("el resto no se pide durante el enfriamiento", 1, calls)
  }

  @Test fun anExpiredAuthorizationStopsTheRefresh() = runBlocking {
    val r = Run()
    r.api.library["me/top/artists"] = 401
    val outcome = runCatching { r.service.refreshCatalog(10, MusicCatalog.EMPTY) }
    assertTrue(outcome.isFailure || outcome.getOrNull() == null)
  }
}
