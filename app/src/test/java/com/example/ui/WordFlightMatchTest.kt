package com.example.ui

import com.example.ui.WordFlightMatch.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordFlightMatchTest {
  private fun flown(transcript: String, title: String, line: String) =
    WordFlightMatch.pairs(transcript, title, line).map { p ->
      transcript.substring(p.sourceStart, p.sourceEnd) to
        (if (p.target == Target.TITLE) title else line).substring(p.targetStart, p.targetEnd)
    }

  @Test fun aSpokenDurationLandsOnTheWrittenOne() {
    assertEquals(listOf("diez minutos" to "10 min"), flown("poné un timer de diez minutos", "Listo", "Suena en 10 min"))
    assertEquals(listOf("hora y media" to "1 h 30 min"), flown("timer de hora y media", "Listo", "Suena en 1 h 30 min"))
    assertEquals(listOf("media hora" to "30 min"), flown("avisame en media hora", "Listo", "En 30 min"))
  }

  @Test fun namesAndAppsMatchWithoutAccentsOrCase() {
    assertEquals(listOf("Juli" to "Juli"), flown("mandale a Juli que llego tarde", "Mensaje a Juli", "Enviado"))
    assertEquals(listOf("Spotify" to "Spotify"), flown("poné Spotify", "Abrí Spotify", "Listo"))
    assertEquals(listOf("Martín" to "martin"), flown("llamá a Martín", "Llamando", "a martin"))
  }

  @Test fun aSpokenHourLandsOnTheClock() {
    assertEquals(listOf("siete y media" to "7:30"), flown("despertame a las siete y media", "Alarma", "Mañana 7:30"))
    assertEquals(listOf("siete y media" to "19:30"), flown("a las siete y media", "Alarma", "19:30"))
    assertEquals(listOf("ocho menos cuarto" to "7:45"), flown("a las ocho menos cuarto", "Alarma", "7:45"))
  }

  @Test fun fillerAndShortWordsNeverFly() {
    assertTrue(flown("che poné eso por favor", "Poné eso", "por favor").isEmpty())
    assertTrue(flown("ok", "ok", "ok").isEmpty())
  }

  @Test fun atMostThreeAndEachOnce() {
    val pairs = flown("Juli Ana Pedro Luis Juli", "Juli Ana Pedro Luis", "")
    assertEquals(listOf("Juli" to "Juli", "Ana" to "Ana", "Pedro" to "Pedro"), pairs)
    // The title comes before the line.
    val first = WordFlightMatch.pairs("Juli", "Juli", "Juli").single()
    assertEquals(Target.TITLE, first.target)
  }

  @Test fun nothingInCommonNothingFlies() {
    assertTrue(flown("prendé la linterna", "Hecho", "Listo").isEmpty())
    assertTrue(flown("", "Hecho", "Listo").isEmpty())
  }
}
