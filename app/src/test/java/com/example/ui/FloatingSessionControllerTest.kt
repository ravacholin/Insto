package com.example.ui

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.session.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class FloatingSessionControllerTest {
  @get:Rule val directory = TemporaryFolder()

  @Test fun aPauseDeadlineReleasesThePanelAndDiscardsAudioFinalizedAfterANewCapture() = runTest {
    val audio = RecordedAudio(directory.newFile("late.m4a"), "audio/mp4")
    lateinit var finish: Runnable
    val codec = object : CoroutineDispatcher() {
      override fun dispatch(context: CoroutineContext, block: Runnable) { finish = block }
    }
    val capture = object : FloatingAudioCapture {
      override val snapshot = FloatingVoiceCapture.Snapshot()
      override fun start() = Result.success(Unit)
      override fun finish() = audio
      override fun cancel() = Unit
    }
    val session = FloatingSessionController(capture, codec)
    val results = mutableListOf<RecordedAudio?>()
    session.finishForPause(this) { results += it }
    runCurrent()
    advanceTimeBy(5_000)
    runCurrent()
    assertEquals(listOf<RecordedAudio?>(null), results)
    assertEquals(SessionState.IDLE, session.lifecycle.state)

    val next = session.lifecycle.begin(SessionState.CAPTURING)
    finish.run()
    runCurrent()
    assertFalse(audio.file.exists())
    assertNull(session.pendingAudio)
    assertEquals(listOf<RecordedAudio?>(null), results)
    assertTrue(session.lifecycle.isCurrent(next))
    assertEquals(SessionState.CAPTURING, session.lifecycle.state)
  }
}
