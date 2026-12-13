package com.example.phone

import com.example.phone.AiOutcomeTracker.Event
import com.example.phone.ShadowComparison.Verdict
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules on trial: closed families, their negative twins, and the comparison with the model. */
class LocalRulesTest {
  private fun now() = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
    clear()
    set(2026, Calendar.DECEMBER, 6, 12, 0)
  }

  private fun propose(text: String) = LocalRules.propose(InterpretationRequest(text, now = now()))

  /** Every family covers voseo, tuteo, infinitive, «¿podés…?», «quiero que…» and the rioplatense fillers. */
  private val families = mapOf(
    "stopwatch.keep_counting" to listOf("Seguí contando el tiempo", "Sigue contando el tiempo", "Seguir contando el tiempo",
      "¿Podés seguir contando el tiempo?", "Quiero que sigas contando el tiempo", "Che, continuá contando el tiempo porfa",
      "Continuar con el conteo del tiempo"),
    "stopwatch.stop_counting" to listOf("Dejá de contar el tiempo", "Deja de contar el tiempo", "Pará de contar el tiempo",
      "¿Podés dejar de contar el tiempo?", "Quiero que dejes de contar el tiempo transcurrido", "Dale, pará de contar el tiempo"),
    "media.pause_what_plays" to listOf("Pará lo que estoy escuchando", "Pausá lo que está sonando", "Pausar lo que suena",
      "Detené lo que estoy escuchando", "¿Podés frenar lo que está sonando?", "Quiero que pauses lo que estoy escuchando",
      "Che, pará lo que suena ahora por favor"),
    "camera.prepare_photo" to listOf("Prepará una foto con la cámara", "Quiero preparar una foto con la cámara",
      "Prepara la cámara para sacar una foto", "¿Podés preparar la cámara para una foto?", "Preparame una foto con la cámara"),
  )

  /** Negation, condition, question, hypothesis and the same verb with a foreign object: never a proposal. */
  val twins = listOf(
    "No sigas contando el tiempo", "Seguí contando el tiempo si no llegué", "Seguí contando el tiempo cuando termine",
    "¿Cómo sigo contando el tiempo?", "Si pudieras, seguirías contando el tiempo", "Seguí contando el cuento",
    "Seguí contando", "Seguí contando el tiempo y poné música",
    "No dejes de contar el tiempo", "Dejá de contar el tiempo cuando suene", "¿Cómo dejo de contar el tiempo?",
    "Dejá de contar ovejas", "Dejá el tiempo",
    "No pares lo que estoy escuchando", "Pará lo que estoy escuchando cuando termine la canción",
    "¿Por qué se para lo que estoy escuchando?", "Si fuera de noche, pararía lo que estoy escuchando",
    "Pará lo que estoy haciendo", "Pará la mano", "Pará lo que estoy escuchando en Spotify",
    "No prepares una foto con la cámara", "Prepará una foto con la cámara si hay luz", "¿Cómo preparo una foto con la cámara?",
    "Suponete que preparo una foto con la cámara", "Prepará algo de comer", "Prepará una foto", "Prepará el marcador para Ana",
    "Escribí «pará lo que estoy escuchando»", "Buscá cómo pausar lo que estoy escuchando",
  )

  @Test fun `every form of a family proposes its rule and command`() {
    val failures = families.flatMap { (id, texts) ->
      texts.mapNotNull { text ->
        val proposal = propose(text)
        if (proposal?.rule?.id == id && proposal.command == LocalRules.byId(id)?.command) null else "$text → ${proposal?.rule?.id}"
      }
    }
    assertTrue(failures.joinToString("\n"), failures.isEmpty())
  }

  @Test fun `negative twins never propose anything`() {
    val failures = twins.filter { propose(it) != null }
    assertTrue(failures.joinToString("\n"), failures.isEmpty())
  }

  @Test fun `every rule of this change enters on trial`() {
    assertTrue(LocalRules.registry.all { it.state == LocalRules.State.SHADOW })
    assertEquals(LocalRules.registry.size, LocalRules.registry.map { it.id }.distinct().size)
    assertTrue(families.keys == LocalRules.registry.map { it.id }.toSet())
    assertNull("a SHADOW rule never resolves", LocalRules.active(InterpretationRequest("Seguí contando el tiempo", now = now())))
  }

  @Test fun `a form in two families with different actions is not deterministic`() {
    val clash = LocalRules.registry + LocalRules.Rule("x.clash", LocalRules.State.SHADOW, setOf("segui"),
      setOf("contando el tiempo"), PhoneCommand.Stopwatch(StopwatchOp.START))
    assertNull(LocalRules.propose(InterpretationRequest("Seguí contando el tiempo", now = now()), clash))
  }

  @Test fun `no rule overlaps a request the local grammar already resolves`() {
    val parser = PhoneCommandParser(::now)
    val overlaps = families.values.flatten().filter { parser.parse(it) is PhoneRoute.Local }
    assertTrue(overlaps.joinToString("\n"), overlaps.isEmpty())
  }

  @Test fun `comparison normalizes app spellings, packages and labels`() {
    assertTrue(ShadowComparison.same(PhoneCommand.OpenApp("Spotify"), PhoneCommand.OpenApp("spotify", "com.spotify.music")))
    assertTrue(ShadowComparison.same(PhoneCommand.Media(MediaOp.PAUSE), PhoneCommand.Media(MediaOp.PAUSE, "com.spotify.music")))
    assertTrue(ShadowComparison.same(PhoneCommand.Volume(VolumeOp.SET, 30), PhoneCommand.Volume(VolumeOp.SET, 30)))
    assertTrue(!ShadowComparison.same(PhoneCommand.Volume(VolumeOp.SET, 30), PhoneCommand.Volume(VolumeOp.SET, 31)))
    assertTrue(!ShadowComparison.same(PhoneCommand.Stopwatch(StopwatchOp.PAUSE), PhoneCommand.Stopwatch(StopwatchOp.RESUME)))
  }

  @Test fun `what the model ended up doing decides the verdict`() {
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    assertNull(ShadowComparison.interpretation(pause, InterpretationResult.Direct(pause)))
    assertNull(ShadowComparison.interpretation(pause, InterpretationResult.Plan(listOf(pause))))
    assertEquals(Verdict.DIFFER, ShadowComparison.interpretation(pause, InterpretationResult.Direct(PhoneCommand.Media(MediaOp.STOP))))
    assertEquals(Verdict.DIFFER, ShadowComparison.interpretation(pause, InterpretationResult.Clarification("¿Qué?", "action")))
    assertEquals(Verdict.DIFFER, ShadowComparison.interpretation(pause, InterpretationResult.External()))
    assertEquals(Verdict.DIFFER, ShadowComparison.interpretation(pause, InterpretationResult.Rejected("no")))
    assertEquals(Verdict.NO_VERDICT, ShadowComparison.interpretation(pause,
      InterpretationResult.Failure(GeminiFailureKind.NETWORK, "sin red")))
  }

  private val ok = PhoneActionResult("ok", outcome = PhoneActionOutcome.COMPLETED)
  private fun request(text: String) = InterpretationRequest(text, now = now())

  @Test fun `the tracker matches when the model's same command runs well`() {
    val tracker = AiOutcomeTracker()
    val text = "Pará lo que estoy escuchando"
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    assertTrue(tracker.interpreted(request(text), InterpretationResult.Plan(listOf(pause)), AiStage.EXTRACTION, 1_500, propose(text)).isEmpty())
    val events = tracker.executed(PhoneCommand.Media(MediaOp.PAUSE, "com.spotify.music"), ok)
    assertTrue(events.contains(Event.Shadow("media.pause_what_plays", Verdict.MATCH, text, MissedRequests.Origin())))
    assertTrue(events.any { it is Event.Resolved && it.stage == AiStage.EXTRACTION && it.latencyMillis == 1_500L })
    assertTrue("judged once", tracker.executed(pause, ok).isEmpty())
  }

  @Test fun `the tracker records a difference at once and nothing ran locally`() {
    val tracker = AiOutcomeTracker()
    val text = "Seguí contando el tiempo"
    val events = tracker.interpreted(request(text), InterpretationResult.Direct(PhoneCommand.Stopwatch(StopwatchOp.START)),
      AiStage.DECISIONS, 800, propose(text))
    assertEquals(listOf(Event.Shadow("stopwatch.keep_counting", Verdict.DIFFER, text, MissedRequests.Origin())), events)
  }

  @Test fun `a cancellation, a failure or a confirmation still pending have no verdict yet`() {
    val text = "Dejá de contar el tiempo"
    val stop = PhoneCommand.Stopwatch(StopwatchOp.PAUSE)
    val tracker = AiOutcomeTracker()
    tracker.interpreted(request(text), InterpretationResult.Direct(stop), AiStage.DECISIONS, 800, propose(text))
    assertTrue(tracker.executed(stop, PhoneActionResult("¿Seguro?", confirmation = stop)).isEmpty())
    assertEquals(listOf(Event.Shadow("stopwatch.stop_counting", Verdict.NO_VERDICT, text, MissedRequests.Origin())), tracker.abandon())
    tracker.interpreted(request(text), InterpretationResult.Direct(stop), AiStage.DECISIONS, 800, propose(text))
    assertEquals(listOf(Event.Shadow("stopwatch.stop_counting", Verdict.NO_VERDICT, text, MissedRequests.Origin())),
      tracker.executed(stop, PhoneActionResult("no", outcome = PhoneActionOutcome.REJECTED)))
  }

  @Test fun `local and learned results are not the model's and teach nothing`() {
    val tracker = AiOutcomeTracker()
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    val text = "Pará lo que estoy escuchando"
    assertTrue(tracker.interpreted(request(text), InterpretationResult.Direct(pause), null, 3, propose(text)).isEmpty())
    assertTrue(tracker.executed(pause, ok).isEmpty())
    assertTrue(tracker.interpreted(request(text), InterpretationResult.Direct(pause, learned = true), AiStage.DECISIONS, 3, propose(text)).isEmpty())
    assertTrue(tracker.executed(pause, ok).isEmpty())
  }

  @Test fun `proposing is cheap`() {
    val texts = families.values.flatten() + twins
    repeat(20) { texts.forEach(::propose) }
    val nanos = buildList { repeat(30) { for (t in texts) { val s = System.nanoTime(); propose(t); add(System.nanoTime() - s) } } }.sorted()
    val p95 = nanos[(nanos.size * 95) / 100]
    println("LOCAL_RULES_PROPOSE p95_ns=$p95")
    assertTrue("p95 $p95 ns", p95 < 5_000_000)
  }
}
