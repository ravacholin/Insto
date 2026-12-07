package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCommandParserTest {
  private val parser = PhoneCommandParser()
  private fun media(text: String) = (parser.parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Media

  @Test fun transportPhrases() {
    assertEquals(MediaOp.PAUSE, media("Pausá la música")?.operation)
    assertEquals(MediaOp.PAUSE, media("pará la música")?.operation)
    assertEquals(MediaOp.PLAY, media("Seguí")?.operation)
    assertEquals(MediaOp.PLAY, media("poné play")?.operation)
    assertEquals(MediaOp.NEXT, media("siguiente")?.operation)
    assertEquals(MediaOp.PREVIOUS, media("Anterior")?.operation)
    assertEquals(MediaOp.STATUS, media("¿Qué está sonando?")?.operation)
    assertEquals(MediaOp.RESUME_LAST, media("Poné lo que estaba escuchando")?.operation)
  }

  @Test fun seeksCarryTheirSeconds() {
    assertEquals(PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = 30), media("Adelantá 30 segundos"))
    assertEquals(PhoneCommand.Media(MediaOp.SEEK_BACK, seconds = 10), media("atrasá diez segundos"))
    assertEquals(PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = 90), media("adelantá un minuto y medio"))
    assertTrue(MediaCommandParser.parse("adelanta dos horas") is PhoneRoute.Unsupported)
  }

  @Test fun otherPhrasesAreLeftAlone() {
    assertNull(MediaCommandParser.parse("para la alarma"))
    assertNull(MediaCommandParser.parse("si llueve pausa la musica"))
    assertNull(MediaCommandParser.parse("siguiente reunion"))
  }

  @Test fun seekStaysInsideTheTrackAndUndoIsTheOpposite() {
    assertEquals(0L, MediaCommandParser.target(5_000, 200_000, MediaOp.SEEK_BACK, 10))
    assertEquals(199_000L, MediaCommandParser.target(195_000, 200_000, MediaOp.SEEK_FORWARD, 30))
    assertEquals(MediaOp.PLAY, MediaCommandParser.opposite(MediaOp.PAUSE))
    assertEquals(MediaOp.PAUSE, MediaCommandParser.opposite(MediaOp.RESUME_LAST))
    assertNull(MediaCommandParser.opposite(MediaOp.NEXT))
  }

  @Test fun codecKeepsTheNewOperations() {
    val command = PhoneCommand.Media(MediaOp.SEEK_BACK, seconds = 15)
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    val resume = PhoneCommand.Media(MediaOp.RESUME_LAST)
    assertEquals(resume, PhoneCommandCodec.decode(PhoneCommandCodec.encode(resume)))
  }
}
