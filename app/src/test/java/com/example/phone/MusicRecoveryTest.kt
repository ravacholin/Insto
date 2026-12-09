package com.example.phone

import com.example.speech.VocabularyHints
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * La recuperación progresiva y la segunda escucha (1.57.0), sin red ni Android: las variantes de lo oído, el prompt
 * musical, el presupuesto, el préstamo del audio (una sola vez, por pedido, con vencimiento) y cómo se juzga una
 * segunda hipótesis.
 */
class MusicRecoveryTest {
  private lateinit var dir: File
  private var now = 0L
  private val radio = PhoneCommand.MusicSearch("radio jed", MediaApp.SPOTIFY, MusicKind.ARTIST, artist = "radio jed")

  @Before fun setUp() {
    dir = Files.createTempDirectory("music-rehear").toFile()
    now = 0L
    MusicAudio.clock = { now }
  }

  @After fun tearDown() {
    MusicAudio.revoke()
    MusicAudio.clock = { System.nanoTime() / 1_000_000 }
    dir.deleteRecursively()
  }

  private fun audio(): File = File(dir, "source.m4a").apply { writeBytes(ByteArray(64) { 1 }) }
  private fun lent() = File(dir, "lent").listFiles().orEmpty().toList()

  @Test fun variantsAreFewAndOnlyWaysOfWritingWhatWasHeard() {
    assertTrue(MusicVariants.of("radio jed").contains("radiohead"))
    assertTrue(MusicVariants.of("portis jed").contains("portishead"))
    assertTrue(MusicVariants.of("de prodiyi").any { it.startsWith("the ") })
    assertTrue(MusicVariants.of("arket faiar").size <= MusicVariants.MAX)
    assertEquals(emptyList<String>(), MusicVariants.of(""))
    // Nada que sea lo mismo que lo oído.
    assertFalse(MusicVariants.of("soda stereo").contains("soda stereo"))
  }

  @Test fun theRehearPromptHasOnlyRealNamesInPriorityAndFitsItsBudget() {
    val prompt = MusicRehearPrompt.build(listOf(
      MusicRehearPrompt.Reference("Radiohead", 0.82),
      MusicRehearPrompt.Reference("Radio Futura", 0.70),
      MusicRehearPrompt.Reference("Rodrigo", 0.40, confirmed = true),
    ))!!
    assertTrue(prompt.startsWith("Pedido de música en Spotify."))
    assertTrue(prompt.indexOf("Radiohead") < prompt.indexOf("Radio Futura"))
    val many = MusicRehearPrompt.build((1..40).map { MusicRehearPrompt.Reference("Nombre de banda bastante largo número $it", 0.8) })!!
    assertTrue(VocabularyHints.estimateTokens(many) <= MusicRehearPrompt.MAX_TOKENS)
    assertTrue(many.split(", ").size <= MusicRehearPrompt.MAX_NAMES)
    assertNull(MusicRehearPrompt.build(emptyList()))
    // Sin caracteres de control ni saltos de línea en el prompt.
    assertFalse(MusicRehearPrompt.build(listOf(MusicRehearPrompt.Reference("Björk\n​", 0.9)))!!.contains('\n'))
  }

  @Test fun theBudgetIsOneForTheWholeRecovery() {
    var clock = 0L
    val budget = MusicRecoveryBudget({ clock })
    repeat(MusicRecoveryBudget.MAX_SEARCHES) { assertTrue(budget.canSearch()); budget.searched() }
    assertFalse(budget.canSearch())
    assertTrue(budget.canRehear())
    budget.reheard()
    assertFalse("una sola segunda escucha", budget.canRehear())
    val late = MusicRecoveryBudget({ clock })
    clock += MusicRecoveryBudget.MILLIS - MusicRecoveryBudget.REHEAR_MIN_MILLIS + 1
    assertFalse("sin tiempo para escuchar otra vez", late.canRehear())
    clock += MusicRecoveryBudget.REHEAR_MIN_MILLIS
    assertFalse(late.canSearch())
    assertEquals(0, late.remaining())
  }

  @Test fun theAudioIsHeardOnceForItsOwnRequestAndThenDeleted() = runBlocking {
    var calls = 0
    MusicAudio.offer(1, radio, audio(), File(dir, "lent"), { file, prompt ->
      calls++
      assertTrue(file.isFile)
      assertTrue(prompt.contains("Radiohead"))
      MusicRehearing("poné radiohead", "whisper-large-v3-turbo", 10)
    })
    assertTrue(MusicAudio.available(radio))
    assertNull("otro pedido no usa este audio", MusicAudio.rehear(radio.copy(query = "otra cosa"), "Radiohead", 1_000))
    assertEquals("poné radiohead", MusicAudio.rehear(radio, "Radiohead", 1_000)?.text)
    assertNull("una sola vez", MusicAudio.rehear(radio, "Radiohead", 1_000))
    assertEquals(1, calls)
    assertTrue("la copia se borra al usarse", lent().isEmpty())
  }

  @Test fun noAudioOrAnExpiredOrRevokedOneIsNeverHeard() = runBlocking {
    val rehearer = MusicRehearer { _, _ -> error("no debería escuchar") }
    // Un pedido escrito: nada prestado.
    assertNull(MusicAudio.rehear(radio, "x", 1_000))
    // Sin archivo o vacío: nada.
    MusicAudio.offer(1, radio, File(dir, "missing.m4a"), File(dir, "lent"), rehearer)
    assertFalse(MusicAudio.available(radio))
    // Vencido.
    MusicAudio.offer(1, radio, audio(), File(dir, "lent"), rehearer)
    now += MusicAudio.TTL_MILLIS + 1
    assertFalse(MusicAudio.available(radio))
    assertNull(MusicAudio.rehear(radio, "x", 1_000))
    assertTrue(lent().isEmpty())
    // Otra sesión de voz lo retira.
    MusicAudio.offer(2, radio, audio(), File(dir, "lent"), rehearer)
    MusicAudio.revoke()
    assertNull(MusicAudio.rehear(radio, "x", 1_000))
    assertTrue(lent().isEmpty())
    // Un pedido nuevo reemplaza al anterior y borra su copia.
    MusicAudio.offer(3, radio, audio(), File(dir, "lent"), rehearer)
    val other = radio.copy(query = "soda", artist = "soda")
    MusicAudio.offer(4, other, audio(), File(dir, "lent"), rehearer)
    assertFalse(MusicAudio.available(radio))
    assertEquals(1, lent().size)
    MusicAudio.release(other)
    assertTrue(lent().isEmpty())
  }

  @Test fun aSlowFailingOrCancelledSecondHearingEndsCleanly() = runBlocking {
    MusicAudio.offer(1, radio, audio(), File(dir, "lent"), { _, _ -> awaitCancellation() })
    assertEquals("timeout", MusicAudio.rehear(radio, "x", 50)?.failure)
    assertTrue(lent().isEmpty())

    MusicAudio.offer(1, radio, audio(), File(dir, "lent"), { _, _ -> error("HTTP 500") })
    assertEquals("error", MusicAudio.rehear(radio, "x", 1_000)?.failure)
    assertTrue(lent().isEmpty())

    val started = CompletableDeferred<Unit>()
    MusicAudio.offer(1, radio, audio(), File(dir, "lent"), { _, _ -> started.complete(Unit); awaitCancellation() })
    val job = async { MusicAudio.rehear(radio, "x", 10_000) }
    started.await()
    job.cancelAndJoin()
    assertTrue(job.isCancelled)
    assertTrue("la cancelación también borra la copia", lent().isEmpty())
    assertNull(MusicAudio.rehear(radio, "x", 1_000))
  }

  @Test fun theSecondHearingKeepsTheRequestAndTakesOnlyTheName() {
    val second = MusicSecondHearing.command(radio, "poné Radiohead en Spotify")
    assertNotNull(second)
    assertEquals(MusicKind.ARTIST, second!!.kind)
    assertEquals("Radiohead", MusicNameResolver.heardName(second))
    assertNull("lo mismo que la primera", MusicSecondHearing.command(radio, "poné radio jed en Spotify"))
    assertNull("no es un pedido de música", MusicSecondHearing.command(radio, "poné una alarma a las 7"))
    assertNull(MusicSecondHearing.command(radio, null))
  }

  @Test fun aSecondHearingOnlySupportsWhatTheFirstAlreadyResembled() {
    val radiohead = MusicScoring.named("radio jed", SpotifyLink("spotify:artist:rh", "Radiohead"))
    val second = MusicSecondHearing.command(radio, "poné Radiohead")
    val judged = MusicJudge.supported(radio, second, radiohead)
    assertTrue(judged.similarity >= radiohead.similarity)
    assertTrue(judged.origin == MusicOrigin.REHEARD || judged.similarity == radiohead.similarity)
    // Un nombre del prompt que la primera escucha no respalda no gana solo por repetirse.
    val unrelated = MusicScoring.named("radio jed", SpotifyLink("spotify:artist:x", "Metallica"))
    val echo = MusicSecondHearing.command(radio, "poné Metallica")
    val lifted = MusicJudge.supported(radio, echo, unrelated)
    assertTrue(lifted.similarity <= unrelated.similarity + MusicJudge.SECOND_SUPPORT + 1e-9)
    assertTrue(lifted.similarity < MusicThresholds.SILENT)
    assertFalse(lifted.exact)
    // Una segunda escucha peor no baja lo que ya había.
    val worse = MusicSecondHearing.command(radio, "poné radio jet set")
    assertEquals(radiohead.similarity, MusicJudge.supported(radio, worse, radiohead).similarity, 1e-9)
  }
}
