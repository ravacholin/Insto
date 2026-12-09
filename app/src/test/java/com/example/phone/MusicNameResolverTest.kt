package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nombres de música oídos (1.54.0): clave fonética, similitud, cortes « de », umbrales, alias y resolución. Puro. */
class MusicNameResolverTest {
  private fun artist(name: String, weight: Double = 0.0) =
    MusicCatalogEntry(name, name.lowercase().filter(Char::isLetter), "spotify:artist:${name.lowercase().filter(Char::isLetter)}",
      MusicCatalogEntry.Kind.ARTIST, weight)

  private fun candidate(title: String, score: Double, exact: Boolean = false, artist: String? = null) =
    MusicCandidate(SpotifyLink("spotify:track:${title.filter(Char::isLetter)}", title, artist), score, exact)

  @Test fun theKeySoundsLikeRioplatenseSpanish() {
    assertEquals("radioed", MusicPhonetics.key("Radiohead"))
    assertEquals(MusicPhonetics.key("Vicentico"), MusicPhonetics.key("Bicentico"))
    assertEquals(MusicPhonetics.key("Llorando"), MusicPhonetics.key("Yorando"))
    assertEquals(MusicPhonetics.key("Charly"), MusicPhonetics.key("Charlie"))
    assertEquals(MusicPhonetics.key("Queen"), MusicPhonetics.key("Kin"))
    assertEquals(MusicPhonetics.key("Zeta"), MusicPhonetics.key("seta"))
    assertEquals("ermetika", MusicPhonetics.key("Hermética"))
    assertEquals("gitara", MusicPhonetics.key("Guitarra"))
    assertEquals("jente", MusicPhonetics.key("gente"))
    assertEquals(MusicPhonetics.key("Coldplay"), MusicPhonetics.key("coldplei"))
    // El artículo inicial no cuenta, salvo que sea todo el nombre.
    assertEquals("redondos", MusicPhonetics.key("Los Redondos"))
    assertEquals("bitles", MusicPhonetics.key("The Beatles"))
    assertEquals("la", MusicPhonetics.key("La"))
    // La «h» inglesa suena como la jota: sin jota, «radio jed» y «Radiohead» son la misma clave.
    assertEquals(MusicPhonetics.key("Radiohead"), MusicPhonetics.loose(MusicPhonetics.key("radio jed").replace(" ", "")))
  }

  @Test fun theSimilarityCombinesJaroWinklerAndJaccard() {
    assertEquals(1.0, MusicSimilarity.jaroWinkler("martha", "martha"), 1e-9)
    assertEquals(0.961, MusicSimilarity.jaroWinkler("martha", "marhta"), 0.001)
    assertEquals(0.0, MusicSimilarity.jaroWinkler("", "abc"), 1e-9)
    assertEquals(1.0, MusicSimilarity.jaccard(listOf("radio", "jed"), listOf("radioed")), 1e-9)
    assertEquals(1.0 / 3, MusicSimilarity.jaccard(listOf("charli", "put"), listOf("charli", "garsia")), 1e-9)
    assertTrue(MusicSimilarity.score("radio jed", "Radiohead") >= MusicThresholds.SILENT)
    assertTrue(MusicSimilarity.score("charli garsia", "Charly García") >= MusicThresholds.SILENT)
    assertTrue(MusicSimilarity.score("los bitels", "The Beatles") >= MusicThresholds.SILENT)
    // Otro nombre que empieza igual, o una palabra corta parecida, no se corrige en silencio.
    assertTrue(MusicSimilarity.score("Charlie Puth", "Charly García") < MusicThresholds.DOUBT)
    assertTrue(MusicSimilarity.score("Creep", "Cream") < MusicThresholds.DOUBT)
    assertTrue(MusicSimilarity.score("Sumo", "Humo") < MusicThresholds.SILENT)
    assertTrue(MusicSimilarity.exact("Andrés Calamaro", "andres calamaro"))
    assertTrue(!MusicSimilarity.exact("Sumo", "Humo"))
  }

  @Test fun aDeOffersEveryTitleArtistCutLastFirstAndTheKnownArtistFirst() {
    assertEquals(listOf(
      MusicSplits.Cut("Muchacha ojos de papel", "Spinetta"),
      MusicSplits.Cut("Muchacha ojos", "papel de Spinetta"),
    ), MusicSplits.cuts("Muchacha ojos de papel de Spinetta"))
    assertEquals(listOf(MusicSplits.Cut("Canción", "Charly")), MusicSplits.cuts("Canción del Charly"))
    assertEquals(emptyList<MusicSplits.Cut>(), MusicSplits.cuts("de Spinetta"))
    assertEquals(emptyList<MusicSplits.Cut>(), MusicSplits.cuts("Billordo"))
    val many = "a de b de c de d de e"
    assertEquals(3, MusicSplits.prioritized(many, emptyList()).size)
    assertEquals(MusicSplits.Cut("a de b", "c de d de e"), MusicSplits.prioritized(many, listOf("c de d de e")).first())
    assertEquals(MusicSplits.Cut("Muchacha ojos de papel", "Spinetta"),
      MusicSplits.prioritized("Muchacha ojos de papel de Spinetta", listOf("Spinetta")).first())
  }

  @Test fun thresholdsReplaceDoubtOrKeep() {
    assertEquals(MusicThresholds.Verdict.REPLACE, MusicThresholds.verdict(0.90))
    assertEquals(MusicThresholds.Verdict.DOUBT, MusicThresholds.verdict(0.80))
    assertEquals(MusicThresholds.Verdict.DOUBT, MusicThresholds.verdict(0.75))
    assertEquals(MusicThresholds.Verdict.KEEP, MusicThresholds.verdict(0.74))

    val clear = MusicChoicePolicy.decide(listOf(candidate("Creep", 0.97), candidate("Creep Live", 0.80)))
    assertEquals("Creep", (clear as MusicChoicePolicy.Decision.Play).candidate.link.title)
    // Dos casi iguales, aunque las dos superen 0,90: «¿Cuál?».
    val close = MusicChoicePolicy.decide(listOf(candidate("Uno", 0.95, artist = "A"), candidate("Otro", 0.93, artist = "B")))
    assertEquals(2, (close as MusicChoicePolicy.Decision.Ask).options.size)
    // La mejor en duda: pregunta con hasta 3.
    val doubt = MusicChoicePolicy.decide(listOf(candidate("A", 0.85), candidate("B", 0.7), candidate("C", 0.65), candidate("D", 0.62)))
    assertEquals(listOf("A", "B", "C"), (doubt as MusicChoicePolicy.Decision.Ask).options.map { it.link.title })
    // Un único nombre exacto nunca es una duda. 1.57.0: una sola opción dudosa también se pregunta («¿Es esto?»).
    assertTrue(MusicChoicePolicy.decide(listOf(candidate("Exacto", 0.92, exact = true), candidate("Casi", 0.91))) is MusicChoicePolicy.Decision.Play)
    assertEquals(listOf("Sola"), (MusicChoicePolicy.decide(listOf(candidate("Sola", 0.8))) as MusicChoicePolicy.Decision.Ask).options.map { it.link.title })
    assertEquals(MusicChoicePolicy.Decision.Undecided, MusicChoicePolicy.decide(listOf(candidate("Lejos", 0.6))))
    assertEquals(MusicChoicePolicy.Decision.Undecided, MusicChoicePolicy.decide(emptyList()))
    // Versiones del mismo tema y artista son una sola opción.
    val versions = MusicChoicePolicy.decide(listOf(candidate("Creep", 0.95, artist = "Radiohead"),
      candidate("Creep - Remastered 2009", 0.94, artist = "Radiohead")))
    assertTrue(versions is MusicChoicePolicy.Decision.Play)
  }

  @Test fun theCatalogCorrectsSilentlyDoubtsOrLeavesTheNameAlone() {
    val catalog = MusicCatalog(listOf(artist("Radiohead", 1.0), artist("Humo"), artist("Sumo 41"), artist("Luis Alberto Spinetta"),
      MusicCatalogEntry("Domingo tranquilo", "p1", "spotify:playlist:p1", MusicCatalogEntry.Kind.PLAYLIST, 0.5)))
    val radio = MusicNameResolver.resolve(PhoneCommand.MusicSearch("radio jed", MediaApp.SPOTIFY), catalog, emptyList())
    assertEquals("Radiohead", radio.command.query)
    assertEquals(MusicCorrection.Source.CATALOG, radio.corrections.single().source)
    assertNull(radio.doubt)

    val track = MusicNameResolver.resolve(PhoneCommand.MusicSearch("Creep radio jed", null, MusicKind.TRACK,
      artist = "radio jed", title = "Creep"), catalog, emptyList())
    assertEquals(PhoneCommand.MusicSearch("Creep Radiohead", null, MusicKind.TRACK, artist = "Radiohead", title = "Creep"), track.command)

    // Entre 0,75 y 0,90: no se toca, se ofrece como duda.
    val spinetta = MusicNameResolver.resolve(PhoneCommand.MusicSearch("Espineta", null, MusicKind.ARTIST, artist = "Espineta"), catalog, emptyList())
    assertEquals("Espineta", spinetta.command.artist)
    assertEquals("Luis Alberto Spinetta", spinetta.doubt?.artist)
    assertTrue(spinetta.doubtScore in MusicThresholds.DOUBT..MusicThresholds.SILENT)
    // 1.57.0: un nombre corto que se parece a otro corto («Sumo», «Humo») ya no alcanza ni para la duda.
    val sumo = MusicNameResolver.resolve(PhoneCommand.MusicSearch("Sumo", null, MusicKind.ARTIST, artist = "Sumo"), catalog, emptyList())
    assertEquals("Sumo", sumo.command.artist)
    assertNull(sumo.doubt)

    // Lo que coincide exacto con el catálogo nunca se corrige.
    val exact = MusicNameResolver.resolve(PhoneCommand.MusicSearch("humo", null, MusicKind.ARTIST, artist = "humo"), catalog, emptyList())
    assertEquals("humo", exact.command.artist)
    assertTrue(exact.corrections.isEmpty() && exact.doubt == null)

    val playlist = MusicNameResolver.resolve(PhoneCommand.MusicSearch("domingo tranquillo", null, MusicKind.PLAYLIST), catalog, emptyList())
    assertEquals("Domingo tranquilo", playlist.command.query)
    // Lejos de todo: sin cambios.
    val far = PhoneCommand.MusicSearch("Muchacha ojos de papel")
    assertEquals(MusicResolution(far), MusicNameResolver.resolve(far, catalog, emptyList()))
  }

  @Test fun aliasesComeFirstAndPlayTheirUriDirectly() {
    val redondos = MusicAlias("los redondos", "Patricio Rey y sus Redonditos de Ricota", "spotify:artist:redondos")
    val aliases = MusicAliases.put(emptyList(), redondos)
    val catalog = MusicCatalog(listOf(artist("Los Piojos", 1.0)))

    val asArtist = MusicNameResolver.resolve(PhoneCommand.MusicSearch("Los Redondos", null, MusicKind.ARTIST, artist = "Los Redondos"), catalog, aliases)
    assertEquals(SpotifyLink("spotify:artist:redondos", "Patricio Rey y sus Redonditos de Ricota"), asArtist.direct)
    assertEquals("Patricio Rey y sus Redonditos de Ricota", asArtist.command.artist)
    assertEquals(MusicCorrection.Source.ALIAS, asArtist.corrections.single().source)

    // Un pedido sin tipo también lo toma; uno de tema solo cambia el nombre del artista.
    assertEquals("spotify:artist:redondos", MusicNameResolver.resolve(PhoneCommand.MusicSearch("los redondos"), catalog, aliases).direct?.uri)
    val song = MusicNameResolver.resolve(PhoneCommand.MusicSearch("Jijiji los redondos", null, MusicKind.TRACK,
      artist = "los redondos", title = "Jijiji"), catalog, aliases)
    assertNull(song.direct)
    assertEquals("Patricio Rey y sus Redonditos de Ricota", song.command.artist)

    // Un alias sin uri (enseñado desde «Lo que no entendí») cambia el nombre y se busca.
    val taught = MusicAliases.put(emptyList(), MusicAlias("el flaco", "Luis Alberto Spinetta"))
    val flaco = MusicNameResolver.resolve(PhoneCommand.MusicSearch("el flaco"), MusicCatalog.EMPTY, taught)
    assertNull(flaco.direct)
    assertEquals("Luis Alberto Spinetta", flaco.command.query)
  }

  @Test fun aliasesAreFoundByWhatWasHeardAndKeptTidy() {
    var list = MusicAliases.put(emptyList(), MusicAlias("radio jed", "Radiohead", "spotify:artist:r"))
    assertEquals("Radiohead", MusicAliases.find(list, "Radio Jed")?.canonical)
    assertEquals("Radiohead", MusicAliases.find(list, "radio jedd")?.canonical)
    assertNull(MusicAliases.find(list, "Radio Nacional"))
    // Uno que no corrige nada no se guarda; el mismo oído reemplaza al anterior.
    assertEquals(list, MusicAliases.put(list, MusicAlias("Radiohead", "radiohead")))
    list = MusicAliases.put(list, MusicAlias("Radio Jed", "Radiohead", "spotify:artist:otra"))
    assertEquals(listOf("spotify:artist:otra"), list.map { it.uri })
    assertEquals(list, MusicAliases.parse(MusicAliases.json(list)))
    assertTrue(MusicAliases.remove(list, "radio jed").isEmpty())
    val many = (1..MusicAliases.MAX + 5).fold(emptyList<MusicAlias>()) { acc, i -> MusicAliases.put(acc, MusicAlias("oido $i", "nombre $i")) }
    assertEquals(MusicAliases.MAX, many.size)
    assertEquals("oido ${MusicAliases.MAX + 5}", many.first().heard)
  }

  @Test fun aVoiceCorrectionNamesOtherMusic() {
    val parser = ActionCorrectionParser()
    val last = PhoneCommand.MusicSearch("radio jed", MediaApp.SPOTIFY)
    assertEquals(PhoneCommand.MusicSearch("Radiohead", MediaApp.SPOTIFY), parser.parse("No, mejor Radiohead", last)?.command)
    assertEquals(PhoneCommand.MusicSearch("Los Redondos", MediaApp.SPOTIFY), parser.parse("no, quise decir Los Redondos", last)?.command)
    val artist = PhoneCommand.MusicSearch("Sumo", null, MusicKind.ARTIST, artist = "Sumo")
    assertEquals("Humo", (parser.parse("no, mejor Humo", artist)?.command as PhoneCommand.MusicSearch).artist)
    // Sin la marca de corrección, otra orden, o el mismo nombre: no es una corrección.
    assertNull(parser.parse("Radiohead", last))
    assertNull(parser.parse("no, mejor poné Spinetta", last))
    assertNull(parser.parse("no, pará", last))
    assertNull(parser.parse("no, mejor a las 7", last))
    assertNull(parser.parse("no, mejor radio jed", last))
  }

  @Test fun theCatalogWeighsRankingAndFrequency() {
    val top = org.json.JSONObject("""{"items":[{"id":"a","name":"A","uri":"spotify:artist:a"},{"id":"b","name":"B","uri":"spotify:artist:b"}]}""")
    val followed = org.json.JSONObject("""{"artists":{"items":[{"id":"c","name":"C","uri":"spotify:artist:c"}]}}""")
    val playlists = org.json.JSONObject("""{"items":[{"id":"p","name":"Domingo","uri":"spotify:playlist:p"},null]}""")
    val catalog = MusicCatalogBuilder().topArtists(top, 3.0).followed(followed).playlists(playlists).build(42)
    assertEquals(listOf("A", "B", "C"), catalog.topArtists(12))
    assertEquals(1.0, catalog.artists.first().weight, 1e-9)
    assertEquals(listOf("Domingo"), catalog.playlists.map { it.name })
    assertEquals(42, catalog.refreshedAt)
    assertEquals(catalog, MusicCatalog.parse(catalog.json().toString()))
    assertTrue(MusicCatalogRefresh.due(MusicCatalog.EMPTY, 1_000))
    assertTrue(!MusicCatalogRefresh.due(catalog.copy(refreshedAt = 1_000, triedAt = 1_000), 1_000 + 3_600_000))
    assertTrue(MusicCatalogRefresh.due(catalog.copy(refreshedAt = 1_000, triedAt = 1_000), 1_000 + MusicCatalogRefresh.INTERVAL_MILLIS))
  }

  @Test fun popularityNeverMakesAWeakNamePlaySilently() {
    // La popularidad sube la puntuación, pero el nombre se parece poco: se pregunta, no se reproduce.
    val boosted = MusicCandidate(SpotifyLink("spotify:artist:a", "Parecido", null), 0.95, false, similarity = 0.80)
    val other = MusicCandidate(SpotifyLink("spotify:artist:b", "Otro", null), 0.70, false, similarity = 0.78)
    val decision = MusicChoicePolicy.decide(listOf(boosted, other))
    assertTrue(decision is MusicChoicePolicy.Decision.Ask)
    assertEquals(listOf("Parecido", "Otro"), (decision as MusicChoicePolicy.Decision.Ask).options.map { it.link.title })
    val far = MusicCandidate(SpotifyLink("spotify:artist:c", "Lejos", null), 0.99, false, similarity = 0.5)
    assertEquals(listOf("Parecido", "Otro"), MusicChoicePolicy.options(listOf(far, boosted, other)).map { it.link.title })
  }

  @Test fun noEraEstoRebuildsTheSameRequest() {
    val commands = listOf(
      PhoneCommand.MusicSearch("Radiohead", MediaApp.SPOTIFY, MusicKind.ARTIST, artist = "Radiohead"),
      PhoneCommand.MusicSearch("Muchacha ojos de papel Almendra", MediaApp.SPOTIFY, MusicKind.TRACK,
        artist = "Almendra", title = "Muchacha ojos de papel"),
      PhoneCommand.MusicSearch("Artaud", MediaApp.SPOTIFY, MusicKind.ALBUM, album = "Artaud"),
      PhoneCommand.MusicSearch("Domingo", MediaApp.SPOTIFY, MusicKind.PLAYLIST),
      PhoneCommand.MusicSearch("radio jed", MediaApp.SPOTIFY),
    )
    for (command in commands) {
      val phrase = MusicRequestText.phrase(command)
      assertEquals(phrase, MusicNameResolver.heardName(command), MusicLearning.heardIn(phrase))
    }
  }

  @Test fun theSameNameAfterNoEraEstoOffersTheOthers() {
    MusicLearning.clear()
    try {
      MusicLearning.played("radio jed", "spotify:artist:mal")
      MusicLearning.reject("Radio jed", now = 1_000)
      assertNull(MusicLearning.rejected("otra cosa", now = 2_000))
      assertEquals("spotify:artist:mal", MusicLearning.rejected("radio jed", now = 2_000))
      assertNull(MusicLearning.rejected("radio jed", now = 3_000))
      // Otro nombre después de «No era esto»: se aprende como alias del que se oyó.
      MusicLearning.reject("radio jed", now = 1_000)
      assertEquals("radio jed", MusicLearning.take("Radiohead", now = 2_000))
    } finally {
      MusicLearning.clear()
    }
  }
}
