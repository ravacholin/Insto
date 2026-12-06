package com.example.speech

import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Leer respuestas en voz alta» (1.39.0): when to read, what may be read and how it sounds. JVM only. */
class AnswerSpeechTest {
  private fun ctx(headphones: Boolean = false, locked: Boolean = false, quiet: Boolean = false, microphone: Boolean = false,
    alarm: Boolean = false) = SpeechContext(headphones, locked, quiet, microphone, alarm)

  @Test fun `the default reads only with headphones or locked`() {
    val mode = AnswerSpeechMode.PRIVATE
    assertFalse(AnswerSpeechPolicy.shouldSpeak(mode, ctx()))
    assertTrue(AnswerSpeechPolicy.shouldSpeak(mode, ctx(headphones = true)))
    assertTrue(AnswerSpeechPolicy.shouldSpeak(mode, ctx(locked = true)))
    assertEquals(AnswerSpeechMode.PRIVATE, AnswerSpeechMode.of(null))
    assertEquals(AnswerSpeechMode.PRIVATE, AnswerSpeechMode.of("raro"))
  }

  @Test fun `never, the microphone and a ringing alarm always win`() {
    assertFalse(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.NEVER, ctx(headphones = true)))
    assertFalse(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.ALWAYS, ctx(microphone = true)))
    assertFalse(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.ALWAYS, ctx(alarm = true, headphones = true)))
    assertTrue(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.ALWAYS, ctx()))
  }

  @Test fun `silent or do not disturb speaks only into headphones`() {
    assertFalse(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.ALWAYS, ctx(quiet = true)))
    assertFalse(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.PRIVATE, ctx(quiet = true, locked = true)))
    assertTrue(AnswerSpeechPolicy.shouldSpeak(AnswerSpeechMode.ALWAYS, ctx(quiet = true, headphones = true)))
  }

  @Test fun `hours are said in words`() {
    assertEquals("las siete y media", AnswerSpeechText.hour(7, 30))
    assertEquals("la una y cuarto", AnswerSpeechText.hour(13, 15))
    assertEquals("las ocho menos cuarto", AnswerSpeechText.hour(7, 45))
    assertEquals("las doce", AnswerSpeechText.hour(0, 0))
    assertEquals("las nueve y cuarenta y dos", AnswerSpeechText.hour(21, 42))
    assertNull(AnswerSpeechText.hour(25, 0))
    assertEquals("Reunión a las siete y media.", AnswerSpeechText.forEar("Reunión a las 7:30."))
  }

  @Test fun `no symbols nor emojis, units in words, three sentences`() {
    assertEquals("Alarma las siete, No molestar 1 h", AnswerSpeechText.forEar("Alarma 7:00 ✓ · No molestar 1 h ✓"))
    assertEquals("Máxima 28 grados, lluvia 10 a 40 por ciento.", AnswerSpeechText.forEar("Máxima 28 °C, lluvia 10–40 %."))
    assertEquals("Uno. Dos. Tres.", AnswerSpeechText.forEar("Uno. Dos. Tres. Cuatro. Cinco."))
    assertEquals("Uno. Dos. Tres. Cuatro. Cinco.", AnswerSpeechText.forEar("Uno. Dos. Tres. Cuatro. Cinco.", AnswerKind.BRIEFING))
  }

  @Test fun `messages, notifications, files and Instinct are never read`() {
    listOf(PlatformAction.MESSAGE_SEND, PlatformAction.TEXT_SHARE, PlatformAction.NOTIFICATION_LIST, PlatformAction.FILE_OPEN,
      PlatformAction.INSTINCT_CAPABILITY).forEach { assertFalse(it.name, AnswerSpeechContent.speakable(PhoneCommand.Platform(it))) }
    assertTrue(AnswerSpeechContent.speakable(PhoneCommand.Platform(PlatformAction.BATTERY)))
    assertTrue(AnswerSpeechContent.speakable(PhoneCommand.Alarm(7, 0)))
    assertNull(AnswerSpeechContent.pick("Clima", "Hoy 20 grados.", false, null, shared = true))
    assertNull(AnswerSpeechContent.pick(AnswerSpeechContent.HEALTH_LABEL, "Todo bien.", false, null, shared = false))
    assertEquals("Hoy 20 grados." to AnswerKind.SHORT, AnswerSpeechContent.pick("Clima", "Hoy 20 grados.", false, "x", shared = false))
    assertEquals("Hecho" to AnswerKind.SHORT, AnswerSpeechContent.pick(null, null, false, "Hecho", shared = false))
  }
}
