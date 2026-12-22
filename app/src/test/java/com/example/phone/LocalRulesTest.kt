package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The local rules: closed families that resolve on the phone, their negative twins, and what the AI resolved. */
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

  @Test fun `every rule has its family and its own id`() {
    assertEquals(4, LocalRules.registry.size)
    assertEquals(families.keys, LocalRules.registry.map { it.id }.toSet())
  }

  /** Any provider call is a failure: with Gemini off, on or offline, the four rules answer on the phone. */
  private fun coordinator(enabled: Boolean, online: Boolean = true) = GeminiCoordinator(
    HybridPhoneRouter({ enabled }, DecisionClassifier { error("No provider for a local rule") }),
    StructuredCommandExtractor { error("No extraction for a local rule") }, online = { online })

  @Test fun `the four rules always resolve on the phone, with or without a provider`() = runBlocking {
    val parser = PhoneCommandParser(::now)
    for (c in listOf(coordinator(true), coordinator(false), coordinator(true, online = false)))
      for ((id, texts) in families) for (text in texts)
        assertEquals(text, InterpretationResult.Direct(checkNotNull(LocalRules.byId(id)).command), c.interpret(request(text), parser.parse(text)))
  }

  @Test fun `a negation, a condition or extra text runs nothing on the phone`() = runBlocking {
    val parser = PhoneCommandParser(::now)
    val texts = listOf(
      "No sigas contando el tiempo", "No dejes de contar el tiempo", "No pares lo que estoy escuchando", "No prepares una foto con la cámara",
      "Seguí contando el tiempo si no llegué", "Dejá de contar el tiempo cuando suene", "Pará lo que estoy escuchando si entra una llamada",
      "Prepará una foto con la cámara cuando haya luz",
      "Seguí contando el tiempo del horno", "Dejá de contar el tiempo de Ana", "Pará lo que estoy escuchando en Spotify",
      "Prepará una foto con la cámara del auto")
    val ran = texts.map { it to coordinator(false).interpret(request(it), parser.parse(it)) }
      .filter { (_, result) -> result is InterpretationResult.Direct || result is InterpretationResult.Plan }
    assertTrue(ran.joinToString("\n"), ran.isEmpty())
  }

  @Test fun `a form in two families with different actions is not deterministic`() {
    val clash = LocalRules.registry + LocalRules.Rule("x.clash", setOf("segui"),
      setOf("contando el tiempo"), PhoneCommand.Stopwatch(StopwatchOp.START))
    assertNull(LocalRules.propose(InterpretationRequest("Seguí contando el tiempo", now = now()), clash))
  }

  @Test fun `no rule overlaps a request the local grammar already resolves`() {
    val parser = PhoneCommandParser(::now)
    val overlaps = families.values.flatten().filter { parser.parse(it) is PhoneRoute.Local }
    assertTrue(overlaps.joinToString("\n"), overlaps.isEmpty())
  }

  @Test fun `comparison normalizes app spellings, packages and labels`() {
    assertTrue(CommandEquality.same(PhoneCommand.OpenApp("Spotify"), PhoneCommand.OpenApp("spotify", "com.spotify.music")))
    assertTrue(CommandEquality.same(PhoneCommand.Media(MediaOp.PAUSE), PhoneCommand.Media(MediaOp.PAUSE, "com.spotify.music")))
    assertTrue(CommandEquality.same(PhoneCommand.Volume(VolumeOp.SET, 30), PhoneCommand.Volume(VolumeOp.SET, 30)))
    assertTrue(!CommandEquality.same(PhoneCommand.Volume(VolumeOp.SET, 30), PhoneCommand.Volume(VolumeOp.SET, 31)))
    assertTrue(!CommandEquality.same(PhoneCommand.Stopwatch(StopwatchOp.PAUSE), PhoneCommand.Stopwatch(StopwatchOp.RESUME)))
  }

  private val ok = PhoneActionResult("ok", outcome = PhoneActionOutcome.COMPLETED)
  private fun request(text: String) = InterpretationRequest(text, now = now())
  private val text = "Cortá la música que está puesta"
  private val pause = PhoneCommand.Media(MediaOp.PAUSE)

  @Test fun `the tracker keeps what the model resolved when the same command runs well, once`() {
    val tracker = AiOutcomeTracker()
    tracker.interpreted(request(text), InterpretationResult.Plan(listOf(pause)), AiStage.EXTRACTION, 1_500)
    val ran = PhoneCommand.Media(MediaOp.PAUSE, "com.spotify.music")
    assertEquals(AiOutcomeTracker.Resolved(text, ran, AiStage.EXTRACTION, 1_500, MissedRequests.Origin()), tracker.executed(ran, ok))
    assertNull("judged once", tracker.executed(pause, ok))
  }

  @Test fun `a pending confirmation waits, and a failure, another command or a cancellation keeps nothing`() {
    val tracker = AiOutcomeTracker()
    fun interpret() = tracker.interpreted(request(text), InterpretationResult.Direct(pause), AiStage.DECISIONS, 800)
    interpret()
    assertNull(tracker.executed(pause, PhoneActionResult("¿Seguro?", confirmation = pause)))
    assertEquals(pause, tracker.executed(pause, ok)?.command)
    interpret()
    assertNull(tracker.executed(pause, PhoneActionResult("no", outcome = PhoneActionOutcome.REJECTED)))
    interpret()
    assertNull(tracker.executed(PhoneCommand.Media(MediaOp.NEXT), ok))
    assertNull(tracker.executed(pause, ok))
    interpret()
    tracker.abandon()
    assertNull(tracker.executed(pause, ok))
  }

  @Test fun `local and learned results are not the model's and teach nothing`() {
    val tracker = AiOutcomeTracker()
    tracker.interpreted(request(text), InterpretationResult.Direct(pause), null, 3)
    assertNull(tracker.executed(pause, ok))
    tracker.interpreted(request(text), InterpretationResult.Direct(pause, learned = true), AiStage.DECISIONS, 3)
    assertNull(tracker.executed(pause, ok))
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
