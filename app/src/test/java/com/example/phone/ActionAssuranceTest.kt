package com.example.phone

import com.example.session.ActionExecutionLedger
import com.example.session.DispatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Insto Assurance (1.59.0): one criterion for every path, the policies per capability and the bounded recovery. */
class ActionAssuranceTest {
  private val torch = PhoneCommand.Torch(true)
  private val volume = PhoneCommand.Volume(VolumeOp.SET, 40)
  private val message = PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "llego tarde")
  private val unverified = PhoneActionResult("No pude comprobar el cambio.", outcome = PhoneActionOutcome.REJECTED, effectUnverified = true)
  private val rejected = PhoneActionResult("No hay linterna.", outcome = PhoneActionOutcome.REJECTED)

  @Test fun `a possibly applied effect is uncertain on every path`() {
    assertEquals(StepStatus.UNCERTAIN, ActionAssurance.stepStatus(unverified))
    assertEquals(StepStatus.FAILED, ActionAssurance.stepStatus(rejected))
    val judged = ActionOutcomeRules.judge(torch, null, null, unverified)
    assertEquals(OutcomeVerdict.INDETERMINATE, judged.verdict)
    assertEquals(CompoundChainPolicy.Mark.UNCERTAIN, ActionAssurance.chainMark(unverified, judged))
    // Even when a path collapsed the observation into a failure, the chain still shows «?».
    assertEquals(CompoundChainPolicy.Mark.UNCERTAIN,
      ActionAssurance.chainMark(unverified, Observation(OutcomeVerdict.NOT_ACHIEVED)))
    assertEquals(CompoundChainPolicy.Mark.FAILED, ActionAssurance.chainMark(rejected, ActionOutcomeRules.judge(torch, null, null, rejected)))
    assertEquals(AckKind.UNCERTAIN, InstinctAck.kindOf(unverified))
    assertEquals(AckKind.ERROR, InstinctAck.kindOf(rejected))
    assertEquals(DispatchState.DISPATCHED_UNCERTAIN, ActionAssurance.dispatch(unverified))
  }

  @Test fun `the card, the record and Instinct's acknowledgement agree`() {
    for (result in listOf(PhoneActionResult("ok"), rejected, unverified,
      PhoneActionResult("al Reloj", outcome = PhoneActionOutcome.HANDOFF),
      PhoneActionResult("sin confirmar", outcome = PhoneActionOutcome.UNCERTAIN))) {
      val observation = ActionOutcomeRules.judge(PhoneCommand.Alarm(7, 0), null, null, result)
      val ack = ActionOutcomeRules.ack("alarma", result, observation).kind
      val mark = ActionAssurance.chainMark(result, observation)
      val step = ActionAssurance.stepStatus(result)
      when (mark) {
        CompoundChainPolicy.Mark.UNCERTAIN -> { assertEquals(result.message, AckKind.UNCERTAIN, ack); assertEquals(StepStatus.UNCERTAIN, step) }
        CompoundChainPolicy.Mark.FAILED -> { assertEquals(AckKind.ERROR, ack); assertEquals(StepStatus.FAILED, step) }
        else -> assertEquals(AckKind.OK, ack)
      }
    }
  }

  @Test fun `a handoff is delegated, never confirmed`() {
    val handed = PhoneActionResult("Solicitud enviada al Reloj.", outcome = PhoneActionOutcome.HANDOFF)
    val observation = ActionOutcomeRules.judge(PhoneCommand.Alarm(7, 0), null, null, handed)
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, observation.verdict)
    assertEquals(CompoundChainPolicy.Mark.HANDED, ActionAssurance.chainMark(handed, observation))
    assertEquals(DispatchState.DISPATCHED_UNCERTAIN, ActionAssurance.dispatch(handed, observation))
    assertEquals(StepStatus.HANDED_OFF, ActionAssurance.stepStatus(handed))
  }

  @Test fun `a local action is confirmed only once observed`() {
    val done = PhoneActionResult("Linterna encendida.")
    assertEquals(DispatchState.CONFIRMED, ActionAssurance.dispatch(done, Observation(OutcomeVerdict.VERIFIED)))
    assertEquals(DispatchState.DISPATCHED_UNCERTAIN, ActionAssurance.dispatch(done, Observation(OutcomeVerdict.INDETERMINATE)))
    assertEquals(DispatchState.FAILED, ActionAssurance.dispatch(done, Observation(OutcomeVerdict.NOT_ACHIEVED)))
  }

  @Test fun `sensitive capabilities never retry on their own`() {
    val never = listOf(message, PhoneCommand.Dial("+5411"), PhoneCommand.Alarm(7, 0), PhoneCommand.Timer(600),
      PhoneCommand.CalendarEvent("Dentista", 1L, 2L), PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "Ana"),
      PhoneCommand.TimerControl(TimerOp.CANCEL, id = "t1"), PhoneCommand.Volume(VolumeOp.UP))
    never.forEach { assertEquals(it.toString(), OutcomeSettling.Retry.NEVER, OutcomeSettling.policy(it).retry) }
    listOf(torch, volume, PhoneCommand.Platform(PlatformAction.DND_ON), PhoneCommand.Platform(PlatformAction.SILENT_ON)).forEach {
      assertEquals(it.toString(), OutcomeSettling.Retry.AUTOMATIC_ONCE, OutcomeSettling.policy(it).retry)
    }
    assertFalse("an alarm is delegated to the clock", OutcomeSettling.policy(PhoneCommand.Alarm(7, 0)).observable)
    assertTrue(OutcomeSettling.policy(torch).observable)
    assertEquals(OutcomeSettling.TORCH_MILLIS, OutcomeSettling.policy(torch).settleMillis)
    assertTrue(OutcomeSettling.policy(message).needsUser)
  }

  private fun recovery(command: PhoneCommand, result: PhoneActionResult = PhoneActionResult("ok"),
    verdict: OutcomeVerdict = OutcomeVerdict.NOT_ACHIEVED, attempts: Int = 0, last: DispatchState? = null,
    current: Boolean = true, untouched: Boolean = true) =
    ActionAssurance.recovery(command, result, Observation(verdict), attempts, last, current, untouched)

  @Test fun `an idempotent action that did not take is retried once`() {
    assertEquals(ActionAssurance.Recovery.RetryOnce, recovery(volume))
    assertEquals(ActionAssurance.Recovery.RetryOnce, recovery(torch))
    assertTrue("once only", recovery(volume, attempts = 1) is ActionAssurance.Recovery.None)
    assertTrue("verified needs nothing", recovery(volume, verdict = OutcomeVerdict.VERIFIED) is ActionAssurance.Recovery.None)
    assertTrue("unconfirmed is no evidence that it did not happen",
      recovery(volume, verdict = OutcomeVerdict.INDETERMINATE) is ActionAssurance.Recovery.None)
  }

  @Test fun `a newer request or a manual change cancels the recovery`() {
    assertEquals("hubo un pedido nuevo", (recovery(volume, current = false) as ActionAssurance.Recovery.None).reason)
    assertEquals("el estado cambió por otro lado; no se pisa", (recovery(volume, untouched = false) as ActionAssurance.Recovery.None).reason)
  }

  @Test fun `an uncertain dispatch is never repeated`() {
    val uncertain = recovery(volume, last = DispatchState.DISPATCHED_UNCERTAIN) as ActionAssurance.Recovery.None
    assertEquals("puede haberse hecho; no se repite", uncertain.reason)
    val sent = recovery(message, result = unverified, verdict = OutcomeVerdict.INDETERMINATE) as ActionAssurance.Recovery.None
    assertTrue("a message that may have gone counts as a duplicate avoided", sent.avoidedDuplicate)
    assertFalse(sent.offer)
    // Prevention of duplicates for every sensitive kind, even when the reading says «not achieved».
    for (command in listOf(message, PhoneCommand.Alarm(7, 0), PhoneCommand.Timer(600), PhoneCommand.CalendarEvent("x", 1L, 2L)))
      assertTrue(command.toString(), recovery(command) !is ActionAssurance.Recovery.RetryOnce)
  }

  @Test fun `the ledger blocks a retry after an uncertain result`() {
    val ledger = ActionExecutionLedger()
    val ticket = ledger.open(1, message)
    ledger.complete(ticket, unverified)
    assertTrue(ledger.needsReconfirmation(message))
    val runner = WorkflowRunner()
    runner.prepare(listOf(message)); runner.confirm(); runner.next()
    runner.accept(PhoneActionResult("falló antes", outcome = PhoneActionOutcome.REJECTED))
    assertFalse(runner.retry { !ledger.needsReconfirmation(it) })
  }

  @Test fun `untouched compares only the field the command changes`() {
    assertTrue(ActionAssurance.untouched(volume, DeviceReading(volume = 3), DeviceReading(volume = 3, torch = true)))
    assertFalse(ActionAssurance.untouched(volume, DeviceReading(volume = 3), DeviceReading(volume = 5)))
    assertFalse("unknown is never untouched", ActionAssurance.untouched(volume, null, DeviceReading(volume = 3)))
    assertFalse(ActionAssurance.untouched(message, DeviceReading(), DeviceReading()))
    val dnd = PhoneCommand.Platform(PlatformAction.DND_ON)
    assertTrue(ActionAssurance.untouched(dnd, DeviceReading(interruptionFilter = 1), DeviceReading(interruptionFilter = 1)))
  }

  @Test fun `the cause is classified before any decision`() {
    assertEquals(ActionAssurance.Cause.PERMISSION, ActionAssurance.cause(
      PhoneActionResult("permiso", needsCamera = true, outcome = PhoneActionOutcome.NEEDS_INPUT), null))
    assertEquals(ActionAssurance.Cause.BUSY, ActionAssurance.cause(ActionResources.busy(), null))
    assertEquals(ActionAssurance.Cause.POSSIBLY_APPLIED, ActionAssurance.cause(unverified, null))
    assertEquals(ActionAssurance.Cause.DEFINITIVE, ActionAssurance.cause(rejected, null))
    assertEquals(ActionAssurance.Cause.NOT_OBSERVABLE, ActionAssurance.cause(
      PhoneActionResult("al Reloj", outcome = PhoneActionOutcome.HANDOFF), Observation(OutcomeVerdict.NOT_OBSERVABLE)))
  }

  @Test fun `the card says what an unconfirmed result means`() {
    val event = PhoneCommand.CalendarEvent("Dentista", 1L, 2L)
    assertEquals("No pude verificar si se creó el evento. Revisalo antes de volver a intentarlo.",
      ResultCardText.of(OutcomeVerdict.INDETERMINATE, event, "Evento pedido.", "").note)
    assertNull(ResultCardText.of(OutcomeVerdict.VERIFIED, event, "Evento creado.", "").note)
    assertEquals("Volumen multimedia al 40 %", ResultCardText.of(OutcomeVerdict.VERIFIED, volume, "Volumen multimedia ajustado.", "").line)
    assertNotNull(ResultCardText.of(OutcomeVerdict.NOT_OBSERVABLE, PhoneCommand.OpenApp("Maps"), "Abriendo Maps.", "").note)
  }

  @Test fun `an interrupted workflow step stays uncertain after a process death`() {
    var saved: WorkflowSnapshot? = null
    val r = WorkflowRunner(save = { saved = it })
    r.prepare(listOf(message, torch)); r.confirm(); r.next()
    val recovered = WorkflowRunner(saved)
    assertEquals(StepStatus.UNCERTAIN, recovered.snapshot!!.steps.first().status)
    assertFalse(recovered.retry())
    assertNull(recovered.next())
  }
}
