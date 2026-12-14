package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.clock.LocalClockController
import com.example.data.LearnedPhraseStore
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.InterpretationRequest
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.TimerOp
import com.example.testsupport.localActionDecisions
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Reproducible benchmark of the pill's local path (stage 1 of the 2026-12 audit), printed as `PILL_BENCH` lines:
 *
 * - `apertura`: a new [MainViewModel] until the microphone records (what the pill does when it opens by voice).
 * - `interpretacion`: [PhoneCommandParser] on every text and turn of `gemini-es-corpus.json` (no network).
 * - `ejecucion`: Insto's own timer, started and cancelled through [LocalClockController] (persistence included).
 * - `correccion`: the exact-correction lookup each request makes (2026-12), over a file-backed DataStore with 40
 *   corrections; half the texts have one. Per lookup, as the panel calls it.
 *
 * The transcription is measured by [com.example.speech.LiveVoiceBenchmarkTest] (VAD traces and Live timings).
 * Same inputs and iterations every run; the counts are exact, the times are wall-clock on the JVM with Robolectric
 * (median and p90 after a warm-up): they compare two commits on the same machine, they are not phone latencies.
 * Nothing here asserts a time, so it never fails for a slow machine; it asserts that every iteration did its work.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PillPipelineBenchmarkTest {
  private val app get() = ApplicationProvider.getApplicationContext<Application>()

  private class Capture : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot()
    override fun start(): Result<Unit> {
      snapshot = FloatingVoiceCapture.Snapshot(VoiceSessionPolicy.State.RECORDING, 0)
      return Result.success(Unit)
    }
    override fun finish(): RecordedAudio? = null
    override fun cancel() { snapshot = FloatingVoiceCapture.Snapshot() }
  }

  private fun report(stage: String, nanos: List<Long>, extra: String = "") {
    val sorted = nanos.sorted()
    fun ms(index: Int) = "%.3f".format(java.util.Locale.ROOT, sorted[index] / 1e6)
    println("PILL_BENCH $stage n=${nanos.size} median_ms=${ms(sorted.size / 2)} p90_ms=${ms((sorted.size - 1) * 9 / 10)}" +
      if (extra.isEmpty()) "" else " $extra")
  }

  private inline fun measure(warmup: Int, runs: Int, block: () -> Unit): List<Long> {
    repeat(warmup) { block() }
    return List(runs) { val start = System.nanoTime(); block(); System.nanoTime() - start }
  }

  @Test fun apertura() = runTest(timeout = 120.seconds) {
    val dispatcher = StandardTestDispatcher(testScheduler)
    setMainForTest(dispatcher)
    try {
      var recorded = 0
      val times = measure(WARMUP, RUNS) {
        val vm = MainViewModel(app, Capture(), dispatcher, learnedPhrases = emptyLearnedPhrasesForTest(),
          hybridRouter = localActionDecisions())
        vm.startFloatingListening {}
        runCurrent()
        if (vm.floatingAssistant.value.mode == FloatingMode.RECORDING) recorded++
        vm.dismissFloatingAssistant()
        runCurrent()
      }
      assertEquals(WARMUP + RUNS, recorded)
      report("apertura", times)
    } finally { resetMainForTest() }
  }

  @Test fun interpretacion() {
    val corpus = JSONArray(requireNotNull(javaClass.getResourceAsStream("/gemini-es-corpus.json")).bufferedReader().use { it.readText() })
    val texts = (0 until corpus.length()).flatMap { index ->
      val item = corpus.getJSONObject(index)
      if (item.has("text")) listOf(item.getString("text"))
      else item.optJSONArray("turns")?.let { turns -> (0 until turns.length()).map { turns.getString(it) } }.orEmpty()
    }
    assertTrue(texts.size > 50)
    val parser = PhoneCommandParser()
    var local = 0
    val times = measure(WARMUP, RUNS) {
      local = texts.count { parser.parse(it) is PhoneRoute.Local }
    }
    assertTrue(local > 0)
    report("interpretacion", times, "textos=${texts.size} locales=$local por_texto_us=" +
      "%.1f".format(java.util.Locale.ROOT, times.sorted()[times.size / 2] / 1e3 / texts.size))
  }

  @Test fun ejecucion() {
    LocalClockController.control(app, PhoneCommand.TimerControl(TimerOp.CANCEL))
    var started = 0
    val times = measure(WARMUP, RUNS) {
      LocalClockController.startTimer(app, 300, "")
      if (LocalClockController.timers(app).size == 1) started++
      LocalClockController.control(app, PhoneCommand.TimerControl(TimerOp.CANCEL))
    }
    assertEquals(WARMUP + RUNS, started)
    assertTrue(LocalClockController.timers(app).isEmpty())
    report("ejecucion", times, "accion=temporizador_iniciar_y_cancelar")
  }

  @Test fun correccion() {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    val file = java.io.File(app.filesDir, "bench-${System.nanoTime()}.preferences_pb")
    val store = LearnedPhraseStore(androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(scope = scope) { file }, { false })
    try {
      val torch = PhoneCommand.Torch(true)
      kotlinx.coroutines.runBlocking {
        repeat(40) { i ->
          val display = "Necesito luz en la habitación número $i"
          assertTrue(store.teach(PhoneCommandParser.normalize(display), torch, display = display, correction = true))
        }
      }
      val texts = List(20) { "Necesito luz en la habitación número ${it * 2}" } + List(20) { "Necesito luz en el pasillo $it" }
      var found = 0
      val times = measure(WARMUP * texts.size, RUNS * texts.size) {
        val text = texts[found++ % texts.size]
        kotlinx.coroutines.runBlocking { store.lookupCorrection(InterpretationRequest(text)) }
      }
      val hits = kotlinx.coroutines.runBlocking { texts.count { store.lookupCorrection(InterpretationRequest(it)) != null } }
      assertEquals(20, hits)
      report("correccion", times, "correcciones=40 aciertos_por_pasada=$hits")
    } finally {
      scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
      file.delete()
    }
  }

  private companion object {
    const val WARMUP = 5
    const val RUNS = 30
  }
}
