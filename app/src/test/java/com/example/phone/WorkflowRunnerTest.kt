package com.example.phone

import org.junit.Assert.*
import org.junit.Test

class WorkflowRunnerTest {
  @Test fun retryNeverRepeatsCompletedOrHandedOffTimer() {
    val runner = WorkflowRunner()
    runner.prepare(listOf(PhoneCommand.Volume(VolumeOp.DOWN), PhoneCommand.Timer(60), PhoneCommand.OpenApp("Spotify")))
    runner.confirm()
    assertTrue(runner.next() is PhoneCommand.Volume)
    runner.accept(PhoneActionResult("ok"))
    assertTrue(runner.next() is PhoneCommand.Timer)
    runner.accept(PhoneActionResult("entregado", outcome = PhoneActionOutcome.HANDOFF))
    assertNull(runner.next())
    runner.resumeHandoff()
    assertTrue(runner.next() is PhoneCommand.OpenApp)
    runner.accept(PhoneActionResult("no instalada", outcome = PhoneActionOutcome.REJECTED))
    runner.retry()
    assertTrue(runner.next() is PhoneCommand.OpenApp)
  }
  @Test fun permissionsDoNotAdvanceAndCancellationStopsAllFollowingSteps() {
    val r = WorkflowRunner()
    r.prepare(listOf(PhoneCommand.Torch(true), PhoneCommand.OpenApp("Maps"))); r.confirm()
    r.next(); r.accept(PhoneActionResult("permiso", needsCamera = true, outcome = PhoneActionOutcome.NEEDS_INPUT))
    assertEquals(0, r.snapshot!!.cursor)
    r.cancel()
    assertNull(r.next())
  }
  @Test fun interruptedDispatchCannotBeRetriedBlindly() {
    var saved: WorkflowSnapshot? = null
    val r = WorkflowRunner(save = { saved = it })
    r.prepare(listOf(PhoneCommand.Timer(60))); r.confirm(); r.next()
    val recovered = WorkflowRunner(saved)
    assertEquals(StepStatus.UNCERTAIN, recovered.snapshot!!.steps.single().status)
    recovered.retry()
    assertNull(recovered.next())
  }
  @Test fun aFailureWhoseEffectIsUnverifiedIsUncertainAndNeverRetried() {
    // 1.59.0 (Assurance, point 1): REJECTED + effectUnverified used to be FAILED, which «Reintentar» accepted.
    val r = WorkflowRunner()
    r.prepare(listOf(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola"), PhoneCommand.Torch(true))); r.confirm()
    r.next()
    r.accept(PhoneActionResult("No pude comprobar el envío.", outcome = PhoneActionOutcome.REJECTED, effectUnverified = true))
    assertEquals(StepStatus.UNCERTAIN, r.snapshot!!.steps.first().status)
    assertFalse(r.retry())
    assertNull(r.next())
    r.acknowledgeUncertain()
    assertTrue(r.next() is PhoneCommand.Torch)
  }
  @Test fun retryRespectsTheDispatchRecord() {
    val r = WorkflowRunner()
    r.prepare(listOf(PhoneCommand.Timer(60))); r.confirm(); r.next()
    r.accept(PhoneActionResult("falló", outcome = PhoneActionOutcome.REJECTED))
    assertFalse("the ledger says it may have happened", r.retry { false })
    assertNull(r.next())
    assertTrue(r.retry { true })
    assertTrue(r.next() is PhoneCommand.Timer)
  }
  /** 1.99.0: notes and reminders are steps too. Each is handed over once, also after the process dies with the plan saved. */
  @Test fun aListAndAReminderRunOnceAndSurviveTheProcess() {
    val list = PhoneCommand.Notes(NotesCommandParser.parse("Agregá pan a la lista del súper")!!)
    var saved: WorkflowSnapshot? = null
    val r = WorkflowRunner(save = { saved = it?.copy(steps = it.steps.map { step -> step.copy(command = PhoneCommandCodec.decode(PhoneCommandCodec.encode(step.command))!!) }) })
    r.prepare(listOf(list, PhoneCommand.Torch(true)))
    assertNull("nothing before «Confirmar»", r.next())
    r.confirm()
    assertEquals(list, r.next())
    assertNull("a second tap", r.next())
    r.accept(PhoneActionResult("ok"))
    val back = WorkflowRunner(saved)
    assertTrue(back.next() is PhoneCommand.Torch)
    assertNull(back.next())
  }
  @Test fun finishedPlanOnDiskIsNotRestored() {
    var saved: WorkflowSnapshot? = null
    val r = WorkflowRunner(save = { saved = it })
    r.prepare(listOf(PhoneCommand.Media(MediaOp.NEXT))); r.confirm(); r.next()
    r.accept(PhoneActionResult("ok", outcome = PhoneActionOutcome.COMPLETED))
    assertEquals(true, saved!!.finished)
    val recovered = WorkflowRunner(saved, save = { saved = it })
    assertNull(recovered.snapshot)
    assertNull(saved)
  }
  @Test fun uncertainResultCannotBeRetriedAsARejectedStep() {
    val r=WorkflowRunner();r.prepare(listOf(PhoneCommand.Media(MediaOp.NEXT)));r.confirm();r.next()
    r.accept(PhoneActionResult("sin confirmación",outcome=PhoneActionOutcome.UNCERTAIN))
    r.retry();assertNull(r.next())
    assertEquals(StepStatus.UNCERTAIN,r.snapshot!!.steps.single().status)
  }

  @Test fun failingProgressWritePreventsDispatch() {
    var failWrite=false
    val r=WorkflowRunner(save={if(failWrite)throw java.io.IOException("disk")})
    r.prepare(listOf(PhoneCommand.Timer(60)));r.confirm();failWrite=true
    assertThrows(java.io.IOException::class.java){r.next()}
    assertEquals(StepStatus.PENDING,r.snapshot!!.steps.single().status)
  }

  @Test fun anAlreadyAdmittedStepWritesOnlyWhenTheCommandChanges() {
    val saved = mutableListOf<WorkflowSnapshot?>()
    val runner = WorkflowRunner(save = { saved += it })
    val timer = PhoneCommand.Timer(60)
    runner.prepare(listOf(timer))
    runner.confirm()
    assertEquals(timer, runner.next())
    assertEquals(3, saved.size)
    runner.beginReplacement(timer)
    assertEquals(3, saved.size)
    val replacement = timer.copy(seconds = 90)
    runner.beginReplacement(replacement)
    assertEquals(4, saved.size)
    assertEquals(WorkflowStep(replacement, StepStatus.EXECUTING), saved.last()?.steps?.single())
  }

  @Test fun invalidatedPreviewCannotBeConfirmed() {
    val r=WorkflowRunner();r.prepare(listOf(PhoneCommand.Timer(60)))
    r.invalidatePreview();r.confirm()
    assertNull(r.next())
    assertNull(r.snapshot)
  }

}
