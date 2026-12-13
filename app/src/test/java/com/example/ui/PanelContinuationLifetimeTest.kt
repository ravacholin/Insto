package com.example.ui

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.phone.AppOption
import com.example.phone.PhoneCommand
import com.example.session.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PanelContinuationLifetimeTest {
  private val capture = object : FloatingAudioCapture {
    override val snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish() = null
    override fun cancel() = Unit
  }

  @Test fun stalePermissionDoesNotConsumeOrRunTheNextCommand() = runTest {
    val generation = FloatingSessionController(capture, StandardTestDispatcher(testScheduler))
    val state = MutableStateFlow(FloatingAssistantState(needsCamera = true))
    val ran = mutableListOf<PhoneCommand>()
    val prompts = PanelActionPrompts(generation, state, { ran += it }, {}, {}, { _, _ -> false })
    prompts.cameraCommand = PhoneCommand.Torch(false)
    val old = requireNotNull(prompts.claimSurfacePermission(SurfacePermission.CAMERA, "pill"))
    generation.lifecycle.cancel()
    prompts.cameraCommand = PhoneCommand.Torch(true)

    prompts.completeSurfacePermission(SurfacePermission.CAMERA, "pill", old, true)
    assertTrue(ran.isEmpty())
    val token = requireNotNull(prompts.claimSurfacePermission(SurfacePermission.CAMERA, "inicio"))
    prompts.completeSurfacePermission(SurfacePermission.CAMERA, "inicio", token, true)
    prompts.completeSurfacePermission(SurfacePermission.CAMERA, "inicio", token, true)
    assertEquals(listOf(PhoneCommand.Torch(true)), ran)
  }

  @Test fun onlyAnExplicitContinuationCanCarryAnAppChoiceAcrossGenerations() = runTest {
    val session = FloatingSessionController(capture, StandardTestDispatcher(testScheduler))
    val option = AppOption("Mapas", "example.maps")
    val state = MutableStateFlow(FloatingAssistantState(appOptions = listOf(option)))
    val ran = mutableListOf<PhoneCommand>()
    val prompts = PanelActionPrompts(session, state, { ran += it }, {}, {}, { _, _ -> false })
    val original = session.generation
    prompts.appChoiceCommand = PhoneCommand.OpenApp("Mapas")
    session.lifecycle.begin(SessionState.CAPTURING)
    prompts.chooseFloatingApp(option)
    assertTrue(ran.isEmpty())
    prompts.carryChoices(original)
    prompts.chooseFloatingApp(option)
    assertEquals(listOf(PhoneCommand.OpenApp("example.maps")), ran)
    assertNull(prompts.appChoiceCommand)
  }

  @Test fun aLateHistoryValidationNeverConfirmsAnotherRequest() = runTest {
    val session = FloatingSessionController(capture, StandardTestDispatcher(testScheduler))
    val state = MutableStateFlow(FloatingAssistantState())
    val confirmations = PanelConfirmations(this, session, state)
    val gate = CompletableDeferred<Boolean>()
    val applied = mutableListOf<Boolean>()
    confirmations.source = session.generation to { gate.await() }

    confirmations.begin(SessionState.AWAITING_CONFIRMATION)
    confirmations.verify(true, { applied += it }, { error("Unexpected rejection") })
    runCurrent()
    session.lifecycle.cancel()
    confirmations.clear()
    gate.complete(true)
    runCurrent()
    assertTrue(applied.isEmpty())

    confirmations.source = session.generation to { true }
    confirmations.verify(true, { applied += it }, { error("Unexpected rejection") })
    runCurrent()
    assertEquals(listOf(true), applied)
  }

  @Test fun aHistoryReviewCannotAcceptAnUnrelatedGeneration() = runTest {
    val session = FloatingSessionController(capture, StandardTestDispatcher(testScheduler))
    val state = MutableStateFlow(FloatingAssistantState())
    val confirmations = PanelConfirmations(this, session, state)
    confirmations.review(PhoneCommand.Torch(true))
    session.lifecycle.begin(SessionState.AWAITING_CONFIRMATION)
    var rejected = 0
    confirmations.verify(true, { error("Stale history review accepted") }) { rejected++ }
    assertEquals(1, rejected)
  }
}
