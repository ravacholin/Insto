package com.example.phone

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The Instinct choice shown before Gemini answers: only WHEN things are shown changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class EarlyInstinctChoiceTest {
  @Before @After fun clearCounters() { LocalCounters.drain() }

  private fun counts() = LocalCounters.peek()

  @Test fun tocarAntesCancelaGeminiYEnvia() = runTest {
    val race = EarlyInstinctChoice(this)
    var cancelled = false
    val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
    race.start(1, {
      try { delay(5_000); InterpretationResult.Direct(PhoneCommand.Torch(true)) }
      catch (e: CancellationException) { cancelled = true; throw e }
    }, { true }, { delivered += it })
    runCurrent()
    assertTrue("The card says Gemini is still checking", race.checking)
    advanceTimeBy(1_000)
    assertTrue("The touch arrives while Gemini runs", race.chosen(sent = true))
    advanceUntilIdle()
    assertTrue(cancelled)
    assertFalse(race.checking)
    assertTrue("A cancelled interpretation never replaces what was sent", delivered.isEmpty())
    assertEquals(1L, counts()[LocalCounters.Key.EARLY_INSTINCT_SHOWN])
    assertEquals(1L, counts()[LocalCounters.Key.EARLY_INSTINCT_SENT])
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
  }

  @Test fun editarCancelaPeroNoCuentaComoEnviada() = runTest {
    val race = EarlyInstinctChoice(this)
    race.start(1, { awaitCancellation() }, { true }, { fail("Nothing to deliver") })
    runCurrent()
    assertTrue(race.chosen(sent = false))
    advanceUntilIdle()
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_SENT])
  }

  @Test fun geminiDevuelveQueryYNoCambiaNada() = runTest {
    for (result in listOf<InterpretationResult>(InterpretationResult.Query(),
      InterpretationResult.Clarification("¿A qué hora?", "alarm"),
      InterpretationResult.Rejected("No"), InterpretationResult.Failure(GeminiFailureKind.TIMEOUT, "Tardó"))) {
      val race = EarlyInstinctChoice(this)
      val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
      race.start(1, { delay(2_000); result }, { true }, { delivered += it })
      advanceUntilIdle()
      assertEquals(result.toString(), listOf(EarlyInstinctChoice.Outcome.Keep), delivered)
      assertFalse("The «checking» line goes away", race.checking)
      // The card was already answered: a touch afterwards is not a «sent before Gemini».
      assertFalse(race.chosen(sent = true))
    }
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_SENT])
  }

  @Test fun unaFallaInesperadaDejaLaTarjeta() = runTest {
    val race = EarlyInstinctChoice(this)
    val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
    race.start(1, { error("boom") }, { true }, { delivered += it })
    advanceUntilIdle()
    assertEquals(listOf(EarlyInstinctChoice.Outcome.Keep), delivered)
  }

  @Test fun geminiDevuelveDirectYSeOfreceSinEjecutar() = runTest {
    val race = EarlyInstinctChoice(this)
    val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
    val torch = PhoneCommand.Torch(true)
    race.start(1, { delay(2_000); InterpretationResult.Direct(torch) }, { true }, { delivered += it })
    advanceUntilIdle()
    // A Direct never reaches the caller as such: it becomes a plan, offered beside the buttons until it is touched.
    assertEquals(listOf(EarlyInstinctChoice.Outcome.Offer(InterpretationResult.Plan(listOf(torch)))), delivered)
    assertEquals(1L, counts()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
    val plan = InterpretationResult.Plan(listOf(PhoneCommand.Timer(600)), fallback = true)
    assertEquals(EarlyInstinctChoice.Outcome.Offer(plan), EarlyInstinctChoice.outcome(plan))
    assertNull("Not for another card", race.takeOffer(2))
    assertEquals(InterpretationResult.Plan(listOf(torch)), race.takeOffer(1))
    assertNull("Accepted once", race.takeOffer(1))
    assertFalse("No button counts after it", race.chosen(sent = true))
    assertEquals(1L, counts()[LocalCounters.Key.EARLY_INSTINCT_LOCAL_RUN])
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_SENT])
  }

  @Test fun unaInterpretacionInstantaneaSeEntregaUnaVezASuPropiaTarjeta() = runTest {
    // An immediate dispatcher runs the body inside start(): the operation is already set, so it is not lost.
    val race = EarlyInstinctChoice(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
    val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
    race.start(1, { InterpretationResult.Direct(PhoneCommand.Torch(true)) }, { true }, { delivered += it })
    assertEquals(1, delivered.size)
    assertFalse("Nothing left running", race.checking)
    assertTrue(race.takeOffer(1) != null)
    // A second instant card replaces the first: the first one's offer is gone.
    race.start(2, { InterpretationResult.Query() }, { true }, { delivered += it })
    assertEquals(EarlyInstinctChoice.Outcome.Keep, delivered.last())
    assertNull(race.takeOffer(2))
  }

  @Test fun unaRespuestaTardiaDespuesDeElegirNoSeAcepta() = runTest {
    val race = EarlyInstinctChoice(this)
    val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
    race.start(1, { delay(3_000); InterpretationResult.Direct(PhoneCommand.Torch(true)) }, { true }, { delivered += it })
    advanceTimeBy(2_999)
    // The touch and the answer land in the same instant: the touch, handled first on the main thread, wins.
    assertTrue(race.chosen(sent = true))
    advanceUntilIdle()
    assertTrue(delivered.isEmpty())
    assertNull(race.takeOffer(1))
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
  }

  @Test fun unaOfertaYaMostradaSeDescartaAlEnviarAInstinct() = runTest {
    val race = EarlyInstinctChoice(this)
    race.start(1, { delay(500); InterpretationResult.Direct(PhoneCommand.Torch(true)) }, { true }, {})
    advanceUntilIdle()
    assertFalse("Already answered", race.chosen(sent = true))
    assertNull("Instinct was chosen: the phone action can no longer run", race.takeOffer(1))
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_LOCAL_RUN])
  }

  @Test fun unaRespuestaDeOtraGeneracionSeIgnora() = runTest {
    var current = 1L
    val race = EarlyInstinctChoice(this)
    val delivered = mutableListOf<EarlyInstinctChoice.Outcome>()
    race.start(1, { delay(2_000); InterpretationResult.Direct(PhoneCommand.Torch(true)) }, { it == current }, { delivered += it })
    runCurrent()
    // A new request began (a new generation): the old interpretation answers late.
    current = 2L
    advanceUntilIdle()
    assertTrue(delivered.isEmpty())
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_REPLACED])
  }

  @Test fun unaTarjetaNuevaCancelaLaAnteriorYSuRespuestaTardia() = runTest {
    val race = EarlyInstinctChoice(this)
    val delivered = mutableListOf<Pair<Int, EarlyInstinctChoice.Outcome>>()
    var firstCancelled = false
    race.start(1, {
      try { delay(5_000); InterpretationResult.Direct(PhoneCommand.Torch(true)) }
      catch (e: CancellationException) { firstCancelled = true; throw e }
    }, { true }, { delivered += 1 to it })
    runCurrent()
    race.start(2, { delay(1_000); InterpretationResult.Query() }, { true }, { delivered += 2 to it })
    advanceUntilIdle()
    assertTrue(firstCancelled)
    assertEquals(listOf(2 to EarlyInstinctChoice.Outcome.Keep), delivered)
  }

  @Test fun cerrarElPanelCancela() = runTest {
    val race = EarlyInstinctChoice(this)
    var cancelled = false
    race.start(1, {
      try { awaitCancellation() } catch (e: CancellationException) { cancelled = true; throw e }
    }, { true }, { fail("Closed") })
    runCurrent()
    race.cancel()
    advanceUntilIdle()
    assertTrue(cancelled)
    assertNull(counts()[LocalCounters.Key.EARLY_INSTINCT_SENT])
    assertNull("Nothing to run after closing", race.takeOffer(1))
  }
}
