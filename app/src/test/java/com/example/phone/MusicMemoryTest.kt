package com.example.phone

import com.example.speech.VocabularyHints
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * La memoria musical de 1.57.0, en JVM: el catálogo con los cuatro tipos (migración, límites por tipo, deduplicación,
 * fuentes que fallan, archivos dañados), los alias con estado (confirmado, inferido, rechazado) y los nombres que van
 * al prompt de Whisper.
 */
class MusicMemoryTest {
  private lateinit var dir: File

  @Before fun setUp() { dir = Files.createTempDirectory("music-memory").toFile() }
  @After fun tearDown() { dir.deleteRecursively() }

  private fun track(id: String, name: String, artistId: String, artist: String, album: String? = null) =
    JSONObject("""{"id":"$id","uri":"spotify:track:$id","name":"$name","artists":[{"id":"$artistId","name":"$artist"}]""" +
      (album?.let { ""","album":{"name":"$it"}""" } ?: "") + "}")

  private fun items(vararg o: JSONObject) = JSONObject().put("items", org.json.JSONArray(o.toList()))

  // ——— Catálogo ———

  @Test fun theOldFormatIsReadWithoutLosingAnything() {
    val v1 = """{"refreshed_at":5,"tried_at":6,"entries":[
      {"name":"Billordo","id":"a1","uri":"spotify:artist:a1","kind":"ARTIST","weight":1.0},
      {"name":"Para correr","id":"p1","uri":"spotify:playlist:p1","kind":"PLAYLIST","weight":0.5},
      {"name":"roto","kind":"NADA"}]}"""
    val catalog = MusicCatalog.parse(v1)
    assertEquals(2, catalog.entries.size)
    assertEquals(listOf("Billordo"), catalog.artists.map { it.name })
    assertEquals(5, catalog.refreshedAt)
    // Y vuelve a leerse igual en el formato nuevo.
    val again = MusicCatalog.parse(catalog.json().toString())
    assertEquals(catalog, again)
    assertEquals(MusicCatalog.VERSION, catalog.json().getInt("version"))
  }

  @Test fun everySourceAndTypeIsKeptWithItsProvenance() {
    val built = MusicCatalogBuilder()
      .topArtists(items(JSONObject("""{"id":"a1","name":"Radiohead","uri":"spotify:artist:a1"}""")), 3.0)
      .topTracks(items(track("t1", "Creep", "a1", "Radiohead", "Pablo Honey")), 2.0)
      .followed(JSONObject().put("artists", items(JSONObject("""{"id":"a2","name":"Björk"}"""))))
      .recent(items(JSONObject().put("track", track("t1", "Creep", "a1", "Radiohead")).put("played_at", "2026-12-01T10:00:00.000Z")))
      .savedTracks(items(JSONObject().put("track", track("t2", "Hyperballad", "a2", "Björk"))))
      .savedAlbums(items(JSONObject().put("album", JSONObject("""{"id":"al1","uri":"spotify:album:al1","name":"Homogenic","artists":[{"id":"a2","name":"Björk"}]}"""))))
      .playlists(items(JSONObject("""{"id":"p1","uri":"spotify:playlist:p1","name":"Para correr"}""")))
      .build(10)
    assertEquals(mapOf(MusicCatalogEntry.Kind.ARTIST to 2, MusicCatalogEntry.Kind.PLAYLIST to 1,
      MusicCatalogEntry.Kind.TRACK to 2, MusicCatalogEntry.Kind.ALBUM to 1), built.counts())
    val creep = built.tracks.single { it.uri == "spotify:track:t1" }
    assertEquals(listOf("Radiohead"), creep.artists)
    assertEquals("Pablo Honey", creep.album)
    assertEquals(setOf(MusicCatalogEntry.Source.TOP, MusicCatalogEntry.Source.RECENT), creep.sources)
    assertEquals(1, creep.plays)
    assertTrue(creep.lastAt > 0)
    assertEquals(listOf("Björk"), built.albums.single().artists)
    // Un pedido sin tipo puede ser un artista o un tema; nunca una playlist.
    assertEquals(4, built.answering(MusicKind.AUTO).size)
  }

  @Test fun theSameUriIsOneEntryButAnArtistAndATrackWithTheSameNameAreTwo() {
    val built = MusicCatalogBuilder()
      .topArtists(items(JSONObject("""{"id":"x","name":"Muse","uri":"spotify:artist:x"}""")), 1.0)
      .topTracks(items(track("x", "Muse", "y", "Otro"), track("x", "Muse", "y", "Otro")), 1.0)
      .build(1)
    assertEquals(1, built.tracks.size)
    assertEquals(1, built.artists.count { it.name == "Muse" })
  }

  @Test fun tracksNeverPushArtistsOut() {
    val builder = MusicCatalogBuilder()
    builder.topArtists(items(*(1..300).map { JSONObject("""{"id":"a$it","name":"Artista $it"}""") }.toTypedArray()), 1.0)
    builder.topTracks(items(*(1..400).map { track("t$it", "Tema $it", "z$it", "Z $it") }.toTypedArray()), 9.0)
    val built = builder.build(1)
    assertEquals(MusicCatalogBuilder.LIMITS[MusicCatalogEntry.Kind.ARTIST], built.artists.size)
    assertEquals(MusicCatalogBuilder.LIMITS[MusicCatalogEntry.Kind.TRACK], built.tracks.size)
    assertTrue(built.entries.size <= MusicCatalogBuilder.MAX_ENTRIES)
  }

  @Test fun aFailedSourceKeepsWhatItHadAndWhatWasConfirmedAlwaysStays() {
    val previous = MusicCatalogBuilder()
      .savedAlbums(items(JSONObject().put("album", JSONObject("""{"id":"al1","uri":"spotify:album:al1","name":"Homogenic"}"""))))
      .topArtists(items(JSONObject("""{"id":"a1","name":"Viejo"}""")), 1.0)
      .build(1)
      .confirm(SpotifyLink("spotify:track:c1", "Confirmado", "Alguien"), 2)
    val fresh = MusicCatalogBuilder()
      .topArtists(items(JSONObject("""{"id":"a2","name":"Nuevo"}""")), 1.0)
      .carry(previous, setOf(MusicCatalogEntry.Source.SAVED_ALBUMS))
      .build(3)
    assertEquals(setOf("Homogenic", "Nuevo", "Confirmado"), fresh.entries.map { it.name }.toSet())
    assertFalse("lo de una fuente que sí respondió se reemplaza", fresh.entries.any { it.name == "Viejo" })
  }

  @Test fun beforeVersion3SavedAlbumsAndTracksSharedTheirSourceAndAreToldApartWhenRead() {
    val v2 = """{"version":2,"refreshed_at":5,"entries":[
      {"name":"Homogenic","id":"al1","uri":"spotify:album:al1","kind":"ALBUM","weight":1.0,"sources":["SAVED"]},
      {"name":"Hyperballad","id":"t2","uri":"spotify:track:t2","kind":"TRACK","weight":1.0,"sources":["SAVED"]}]}"""
    val catalog = MusicCatalog.parse(v2)
    assertEquals(setOf(MusicCatalogEntry.Source.SAVED_ALBUMS), catalog.albums.single().sources)
    assertEquals(setOf(MusicCatalogEntry.Source.SAVED), catalog.tracks.single().sources)
    assertEquals(catalog, MusicCatalog.parse(catalog.json().toString()))
  }

  @Test fun aConfirmedRequestEntersTheCatalogOnceAndIsReinforced() {
    val link = SpotifyLink("spotify:artist:bo", "Francisco Bochatón")
    val once = MusicCatalog.EMPTY.confirm(link, 1)
    val twice = once.confirm(link, 2)
    assertEquals(1, twice.artists.size)
    assertEquals(2, twice.artists.single().plays)
    assertEquals(MusicCatalog.EMPTY, MusicCatalog.EMPTY.confirm(SpotifyLink("https://x", "x"), 1))
  }

  @Test fun aDamagedCatalogFileFallsBackAndTheNextWriteRecovers() {
    val file = File(dir, MusicCatalogStore.FILE)
    val store = MusicCatalogStore(file)
    store.write(MusicCatalog.EMPTY.confirm(SpotifyLink("spotify:artist:a", "Uno"), 1))
    file.writeText("{roto")
    val read = store.read()
    assertTrue("nunca lanza", read.entries.size <= 1)
    store.confirm(SpotifyLink("spotify:artist:b", "Dos"), 2)
    assertTrue(store.read().artists.any { it.name == "Dos" })
  }

  // ——— Alias ———

  private val radioheadArtist = MusicAlias("radio jed", "Radiohead", "spotify:artist:rh", null, 1)
  private val radioheadTrack = MusicAlias("radio jed", "Radio Head", "spotify:track:rt", "Otro", 2)

  @Test fun anAliasOfOneKindNeverAnswersAnother() {
    val list = MusicAliases.put(emptyList(), radioheadTrack)
    assertNull("un alias de tema nunca cambia un artista", MusicAliases.find(list, "radio jed", MusicKind.ARTIST))
    assertNotNull(MusicAliases.find(list, "radio jed", MusicKind.TRACK))
    val both = MusicAliases.put(list, radioheadArtist)
    assertEquals(2, both.size)
    assertEquals("spotify:artist:rh", MusicAliases.find(both, "radio jed", MusicKind.ARTIST)?.uri)
    assertEquals("spotify:track:rt", MusicAliases.find(both, "radio jed", MusicKind.TRACK)?.uri)
  }

  @Test fun anInferenceIsOnlyAHintAndNeverConfirmsItself() {
    var list = MusicAliases.infer(emptyList(), radioheadArtist)
    list = MusicAliases.infer(list, radioheadArtist.copy(at = 5))
    assertEquals(MusicAlias.Status.INFERRED, list.single().status)
    assertNull("una inferencia no se usa como atajo", MusicAliases.find(list, "radio jed", MusicKind.ARTIST))
    assertTrue(MusicAliases.canonicals(list, 10).isEmpty())
    // Lo que la persona confirma después sí vale; y una inferencia nunca pisa un confirmado.
    list = MusicAliases.put(list, radioheadArtist)
    assertEquals(MusicAlias.Status.CONFIRMED, list.single().status)
    assertEquals(list, MusicAliases.infer(list, radioheadArtist.copy(canonical = "Radio Futura", uri = "spotify:artist:rf")))
  }

  @Test fun aRejectionMarksOnlyThatEntity() {
    var list = MusicAliases.put(MusicAliases.put(emptyList(), radioheadTrack), radioheadArtist)
    list = MusicAliases.reject(list, "radio jed", "spotify:artist:rh", "Radiohead", null, 9)
    assertEquals(MusicAlias.Status.REJECTED, list.single { it.uri == "spotify:artist:rh" }.status)
    assertEquals("el alias del tema sigue", "spotify:track:rt", MusicAliases.find(list, "radio jed", MusicKind.TRACK)?.uri)
    assertNull(MusicAliases.find(list, "radio jed", MusicKind.ARTIST))
    assertEquals(setOf("spotify:artist:rh"), MusicAliases.rejectedUris(list, "Radio jed"))
    // Un rechazo sin alias previo queda anotado igual.
    val fresh = MusicAliases.reject(emptyList(), "sumo", "spotify:artist:humo", "Humo", null, 1)
    assertEquals(setOf("spotify:artist:humo"), MusicAliases.rejectedUris(fresh, "sumo"))
    // Confirmarlo otra vez después de rechazarlo lo vuelve a habilitar, con su historia.
    val again = MusicAliases.put(list, radioheadArtist)
    assertEquals("spotify:artist:rh", MusicAliases.find(again, "radio jed", MusicKind.ARTIST)?.uri)
    assertTrue(again.single { it.uri == "spotify:artist:rh" }.rejections >= 1)
  }

  @Test fun aliasesMigrateFromTheOldFormatAsConfirmed() {
    val v1 = """{"aliases":[{"heard":"bilordo","canonical":"Billordo","uri":"spotify:artist:b","artist":null,"at":3}]}"""
    val list = MusicAliases.parse(v1)
    assertEquals(MusicAlias.Status.CONFIRMED, list.single().status)
    assertEquals(MusicKind.ARTIST, list.single().entityKind)
    assertEquals(list, MusicAliases.parse(MusicAliases.json(list)))
  }

  @Test fun theAliasStoreSurvivesADamagedFileAndCountsChanges() {
    val file = File(dir, MusicAliasStore.FILE)
    val store = MusicAliasStore(file)
    val before = MusicAliasStore.changes.value
    store.learn(radioheadArtist)
    assertEquals(before + 1, MusicAliasStore.changes.value)
    file.writeText("no es json")
    store.read()
    store.learn(radioheadTrack)
    assertTrue(store.read().any { it.uri == "spotify:track:rt" })
    store.removeOne(store.read().first().identity)
  }

  // ——— Prompt de Whisper ———

  @Test fun confirmedCanonicalNamesGoFirstNeverWhatWasMisheard() {
    val list = MusicAliases.put(emptyList(), radioheadArtist)
    val canonicals = MusicAliases.canonicals(MusicAliases.infer(list, MusicAlias("bilordo", "Billordo", "spotify:artist:b")), 12)
    assertEquals(listOf("Radiohead"), canonicals)
    val terms = VocabularyHints.musicTerms(canonicals, listOf("Björk", "radiohead", "Soda Stereo"))
    assertEquals(listOf("Radiohead", "Björk", "Soda Stereo"), terms)
    assertFalse(terms.contains("radio jed"))
    val many = VocabularyHints.musicTerms(emptyList(), (1..40).map { "Una banda con nombre largo $it" })
    assertTrue(many.size <= VocabularyHints.MUSIC_TERMS)
    assertTrue(many.sumOf { it.length + 2 } <= VocabularyHints.MUSIC_CHARS)
  }

  @Test fun musicNeverPushesRoutinesOrPlacesOutOfTheGeneralPrompt() {
    val music = VocabularyHints.musicTerms(emptyList(), (1..40).map { "Banda muy larga número $it" })
    val prompt = VocabularyHints.build(routines = listOf("Rutina de mañana"), places = listOf("Oficina de Palermo"), music = music)!!
    assertTrue(prompt.contains("Rutina de mañana"))
    assertTrue(prompt.contains("Oficina de Palermo"))
  }
}
