package com.example.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.phone.NotesBook
import com.example.phone.NotesCommand
import com.example.phone.NotesSpeech
import com.example.phone.NotesStore
import com.example.phone.PhoneCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.101.0: with the notes full, the panel never says it noted something, nor goes on with the reminder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotesPanelFullTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val state = MutableStateFlow(FloatingAssistantState(text = "lo que escribí"))
  private val ran = mutableListOf<PhoneCommand>()
  private val capture = object : FloatingAudioCapture {
    override val snapshot = FloatingVoiceCapture.Snapshot()
    override fun start() = Result.success(Unit)
    override fun finish(): RecordedAudio = error("Nothing is recorded")
    override fun cancel() = Unit
  }

  private fun panel(scope: CoroutineScope) = NotesPanel(app, scope, FloatingSessionController(capture, Dispatchers.IO), state, {},
    { ran += it }, { false }, { error("No part is read") }, {})

  @Test fun aFullBookIsToldAndNothingElseHappens() {
    val full = (1..NotesBook.MAX_NOTES).fold(NotesBook()) { book, i -> book.addNote("nota número $i", i.toLong()).book }
    NotesStore.of(app).replace(full)

    runBlocking { panel(this).saveNote("Un dictado largo") }
    assertEquals(NotesSpeech.NOTES_FULL, state.value.error)
    assertNull(state.value.notes)
    assertEquals(FloatingMode.IDLE, state.value.mode)
    assertEquals("lo que escribí", state.value.text)

    val note = NotesCommand.AddNote("viene el plomero")
    runBlocking { assertNull(panel(this).addQuietly(note)) }
    assertEquals("${NotesSpeech.NOTES_FULL} Tampoco guardé el recordatorio.", state.value.error)
    runBlocking { panel(this).addThenRun(note, PhoneCommand.Timer(600)) }
    assertTrue(ran.isEmpty())
    assertEquals(full, NotesStore.of(app).read())

    // With room, the note of a request with a reminder is saved and the request goes on.
    NotesStore.of(app).replace(NotesBook())
    runBlocking { panel(this).addThenRun(note, PhoneCommand.Timer(600)) }
    assertEquals(listOf<PhoneCommand>(PhoneCommand.Timer(600)), ran)
    assertEquals("viene el plomero", NotesStore.of(app).read().notes.single().text)
  }
}
