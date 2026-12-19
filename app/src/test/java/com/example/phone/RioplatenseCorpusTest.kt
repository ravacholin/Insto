package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Everyday Buenos Aires phrasing, transcription slips, corrections, questions, conditions, negations and compound
 * requests (2026-12 consolidation). Deterministic: the local grammar plus a coordinator whose Decisions answers
 * «unsupported» and counts its calls, so each case shows whether the phone read it alone, asked the interpreter, or
 * refused it before any provider. No phrase is refused for how it is said: a reading the grammar cannot make goes to
 * the interpreter.
 */
class RioplatenseCorpusTest {
  private val parser = PhoneCommandParser()

  private class Run(val result: InterpretationResult, val calls: Int)

  private suspend fun run(text: String): Run {
    var calls = 0
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      calls++; SemanticDecision("unsupported", .99, .99, .99, .99, 0.0)
    }), StructuredCommandExtractor { emptyList() })
    return Run(coordinator.interpret(InterpretationRequest(text), parser.parse(text)), calls)
  }

  /** Read on the phone, without a provider: interjections, clitics and slips that keep the meaning. */
  @Test fun everydayPhrasingRunsOnThePhone() = runTest {
    val cases = listOf(
      "Prendeme la linterna porfa" to PhoneCommand.Torch(true),
      "Bajale el volumen" to PhoneCommand.Volume(VolumeOp.DOWN),
      "Ponele un timer de cinco minutos" to PhoneCommand.Timer(300),
      "Poneme un temporizador de diez minutos" to PhoneCommand.Timer(600),
      "Che, apagá la linterna" to PhoneCommand.Torch(false),
      "Bueno, prendé la linterna" to PhoneCommand.Torch(true),
      "Prendé la linterna dale" to PhoneCommand.Torch(true),
      "poné un timer de diez minutos, gracias" to PhoneCommand.Timer(600),
      "subí el volumen al máximo" to PhoneCommand.Volume(VolumeOp.SET, 100),
      "bajá el volumen al mínimo" to PhoneCommand.Volume(VolumeOp.SET, 0),
      "poné el volumen a la mitad" to PhoneCommand.Volume(VolumeOp.SET, 50),
      // Transcription without accents or with digits.
      "prende la linterna" to PhoneCommand.Torch(true),
      "pone un timer de 5 minutos" to PhoneCommand.Timer(300),
      "baja el volumen" to PhoneCommand.Volume(VolumeOp.DOWN),
      "apaga la linterna" to PhoneCommand.Torch(false),
      "dale play" to PhoneCommand.Media(MediaOp.PLAY),
    )
    for ((text, expected) in cases) {
      val run = run(text)
      assertEquals(text, InterpretationResult.Direct(expected), run.result)
      assertEquals(text, 0, run.calls)
    }
  }

  /**
   * A correction in the middle of the request is never run on the phone: the first clause is what the person took
   * back. Before 2026-12 «un timer de cinco, no, de diez» asked for a duration that was said, «apagá la linterna, digo,
   * prendela» was refused without asking anyone, and «prendé la linterna, no, apagala» could turn the torch on.
   */
  @Test fun aCorrectionGoesToTheInterpreterAndNothingRunsFirst() = runTest {
    for (text in listOf("poné un timer de cinco, no, de diez minutos", "apagá la linterna, digo, prendela",
        "bajá el volumen, perdón, subilo", "poné una alarma a las siete, no, a las ocho de la mañana",
        "llevame a Retiro, no, a Palermo", "prendé la linterna, no, apagala")) {
      assertEquals(text, PhoneRoute.Instinct, parser.parse(text))
      assertEquals(text, listOf(text), ConversationSession.splitSteps(text))
      val run = run(text)
      assertTrue("$text -> ${run.result}", run.result !is InterpretationResult.Direct && run.result !is InterpretationResult.Plan)
      assertEquals(text, 1, run.calls)
    }
  }

  /** A lone interjection is a reply, never an action; the grammar's own readings stay as they were. */
  @Test fun aLoneInterjectionIsNotAnAction() = runTest {
    for (text in listOf("dale", "che", "bueno")) assertTrue(text, parser.parse(text) !is PhoneRoute.Local)
  }

  /** Negations and prohibitions stop on the phone; nothing is asked or run. */
  @Test fun negationsAreHonouredWithoutAProvider() = runTest {
    for (text in listOf("no apagues la linterna", "no me pongas ninguna alarma", "ni se te ocurra bajar el volumen",
        "che no prendas la linterna")) {
      val run = run(text)
      assertEquals(text, RejectionReason.PROHIBITED, (run.result as InterpretationResult.Rejected).reason)
      assertEquals(text, 0, run.calls)
    }
  }

  /** A phone action under a condition is held, not run now; no provider is asked. */
  @Test fun aConditionalPhoneActionIsHeld() = runTest {
    for (text in listOf("si llego tarde prendé la linterna", "cuando llegue a casa prendé la linterna")) {
      val run = run(text)
      assertTrue("$text -> ${run.result}", run.result is InterpretationResult.Rejected)
      assertEquals(text, 0, run.calls)
    }
  }

  /** Compound requests become one plan with every step, in order. */
  @Test fun compoundRequestsKeepEveryStep() = runTest {
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Torch(true), PhoneCommand.Volume(VolumeOp.DOWN))),
      run("prendé la linterna y bajá el volumen").result)
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Timer(300), PhoneCommand.Torch(false))),
      run("poné un timer de cinco minutos y después apagá la linterna").result)
  }

  /** Questions and agent tasks are never phone actions; the unequivocal ones are recognised locally. */
  @Test fun questionsAndTasksAreNotPhoneActions() = runTest {
    assertEquals(InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.LOCAL_RULE),
      run("explicame la diferencia entre ser y estar").result)
    for (text in listOf("¿cuánto es quince por tres?", "¿qué hora es en Tokio?", "revisame los mails y avisame si hay algo urgente",
        "buscame vuelos baratos a Mendoza", "Che, ¿qué es la fotosíntesis?")) {
      assertTrue(text, parser.parse(text) !is PhoneRoute.Local)
      assertTrue(text, run(text).result !is InterpretationResult.Direct)
    }
  }
}
