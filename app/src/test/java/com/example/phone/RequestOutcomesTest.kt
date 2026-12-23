package com.example.phone

import com.example.phone.RequestOutcomeTracker.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Bien al primer intento»: what each request ends as, and that its words never reach the metric. */
class RequestOutcomesTest {
  private var now = 0L
  private var ids = 0
  private val kept = LinkedHashMap<String, RequestSample>()
  private val failed = mutableListOf<Pair<String, MissedRequests.Ending>>()
  private val tracker = RequestOutcomeTracker({ now }, { kept[it.id] = it }, { text, ending -> failed += text to ending }, { "r${++ids}" })

  private fun ask(text: String, solver: RequestSolver = RequestSolver.PHONE, vararg stages: Stage) {
    tracker.begin(text, wall = now)
    tracker.solvedBy(solver)
    stages.forEach { now += 500; tracker.settle(it) }
  }
  private fun outcomes() = kept.values.map { it.outcome }

  @Test fun eachEndingIsItsOwnOutcome() {
    ask("prendé la linterna", stages = arrayOf(Stage.DONE))
    now += RequestOutcomeTracker.AMEND_MILLIS * 2
    ask("poné algo raro", stages = arrayOf(Stage.REJECTED))
    ask("qué hora es en Tokio", stages = arrayOf(Stage.TECHNICAL))
    ask("llamá a Juan", stages = arrayOf(Stage.CHOICE))
    tracker.settle(Stage.DONE)
    ask("hacé lo del destino", stages = arrayOf(Stage.QUESTION, Stage.DONE))
    ask("mandale un mensaje a Ana", stages = arrayOf(Stage.CONFIRM))
    assertEquals(listOf(RequestOutcome.FIRST_TRY, RequestOutcome.REJECTED, RequestOutcome.TECHNICAL, RequestOutcome.MISSING_DATA,
      RequestOutcome.CLARIFIED, RequestOutcome.DISCARDED), outcomes())
  }

  @Test fun aConfirmedProposalIsAFirstTryAndADiscardedOneIsNot() {
    ask("agendá dentista el jueves", stages = arrayOf(Stage.CONFIRM))
    now += 30_000
    tracker.answered(true)
    tracker.settle(Stage.DONE)
    assertEquals(RequestOutcome.FIRST_TRY, kept.values.single().outcome)
    // The person's own time deciding is not Insto's.
    assertEquals(500L, kept.values.single().millis)
    ask("poné una alarma mañana", stages = arrayOf(Stage.CONFIRM))
    tracker.answered(false)
    tracker.settle(Stage.DONE)
    assertEquals(RequestOutcome.DISCARDED, kept.values.last().outcome)
  }

  @Test fun aCorrectionOrAnUndoChangesTheLastRequestForTwoMinutes() {
    ask("poné una alarma a las 8", stages = arrayOf(Stage.DONE))
    tracker.begin("no, a las 9", now)
    tracker.corrected()
    tracker.settle(Stage.DONE)
    assertEquals(listOf(RequestOutcome.CORRECTED), outcomes())
    assertEquals(listOf("poné una alarma a las 8" to MissedRequests.Ending.WRONG_ACTION), failed)
    ask("prendé la linterna", stages = arrayOf(Stage.DONE))
    now += RequestOutcomeTracker.AMEND_MILLIS + 1
    tracker.corrected()
    assertEquals(RequestOutcome.FIRST_TRY, kept.values.last().outcome)
  }

  @Test fun onlyTheSameRequestInOtherWordsIsARephrase() {
    assertTrue(RequestOutcomeTracker.rephrases("poné música", "poné música de Queen"))
    assertFalse(RequestOutcomeTracker.rephrases("agregá pan a la lista", "agregá leche a la lista"))
    assertFalse(RequestOutcomeTracker.rephrases("subí el volumen", "subí el volumen"))
    ask("poné música", stages = arrayOf(Stage.DONE))
    ask("poné música de Queen", stages = arrayOf(Stage.DONE))
    assertEquals(listOf(RequestOutcome.REPHRASED, RequestOutcome.FIRST_TRY), outcomes())
  }

  @Test fun aCancelledRequestIsNotCounted() {
    tracker.begin("poné música", now)
    tracker.cancelled()
    tracker.settle(Stage.DONE)
    assertTrue(kept.isEmpty())
  }

  @Test fun theCentroDeSaludShowsAPercentageOnlyFromTwentyRequests() {
    fun sample(i: Int, outcome: RequestOutcome, solver: RequestSolver) = RequestSample("s$i", 0, outcome, solver, 100L * (i + 1))
    val few = (0 until 19).map { sample(it, RequestOutcome.FIRST_TRY, RequestSolver.PHONE) }
    assertNull(RequestOutcomes.summary(few).percent)
    assertEquals("Bien al primer intento: 19 de 19 pedidos (7 días)", RequestOutcomes.lines(few).first())
    val many = few + sample(19, RequestOutcome.REJECTED, RequestSolver.MODEL) + sample(20, RequestOutcome.TECHNICAL, RequestSolver.MODEL)
    val lines = RequestOutcomes.lines(many)
    assertEquals("Bien al primer intento: 95 % (20 pedidos, 7 días)", lines.first())
    assertEquals("Teléfono: 19 de 19 · p50 1,0 s", lines[1])
    assertEquals("Modelo: 0 de 1 · p50 2,0 s", lines[2])
    assertTrue(lines.last(), lines.last() == "Aparte: falla técnica 1")
  }

  @Test fun samplesExpireAreAmendedAndNeverCarryWords() {
    val day = 24 * 60 * 60_000L
    var samples = RequestOutcomes.put(emptyList(), RequestSample("a", 0, RequestOutcome.FIRST_TRY, RequestSolver.PHONE, 10), 0)
    samples = RequestOutcomes.put(samples, RequestSample("a", 0, RequestOutcome.CORRECTED, RequestSolver.PHONE, 10), 0)
    assertEquals(listOf(RequestOutcome.CORRECTED), samples.map { it.outcome })
    assertEquals(samples, RequestOutcomes.decode(RequestOutcomes.encode(samples)))
    assertTrue(RequestOutcomes.recent(samples, 8 * day).isEmpty())
    ask("mensaje secreto para Ana", stages = arrayOf(Stage.DONE))
    assertFalse(RequestOutcomes.encode(kept.values.toList()).contains("secreto"))
  }
}
