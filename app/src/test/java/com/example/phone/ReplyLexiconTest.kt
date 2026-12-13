package com.example.phone

import com.example.phone.ReplyLexicon.Reply
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyLexiconTest {
  private fun read(text: String, extra: Set<String> = emptySet(), exclude: Set<String> = emptySet()) =
    ReplyLexicon.classify(PhoneCommandParser.normalize(text), extra, exclude)

  @Test fun everyYesAloneAndInShortCombinations() {
    val yes = listOf("sí", "dale", "ok", "okey", "confirmo", "confirmar", "acepto", "de una", "joya", "va", "listo",
      "perfecto", "mandalo", "mandala", "hacelo", "obvio", "claro", "por favor",
      "sí, dale", "dale sí", "sí, mandalo", "sí por favor", "bueno, sí", "che, dale", "dale, de una",
      "Sí, sí, dale", "Sí, dale, por favor", "Obvio, mandalo", "OK.", "¡Dale!")
    for (text in yes) assertEquals(text, Reply.YES, read(text))
  }

  @Test fun everyNoAloneAndFollowedOnlyByFiller() {
    val no = listOf("no", "cancelar", "cancela", "dejalo", "olvidalo", "nada", "mejor no", "no gracias",
      "no, dejalo", "No, gracias", "no, che", "no, por favor", "Bueno, no", "No, no", "No, olvidalo")
    for (text in no) assertEquals(text, Reply.NO, read(text))
  }

  @Test fun mixturesNewContentAndFillersAloneAreNeither() {
    val neither = listOf("sí, pero a las 9", "no, a las 9", "sí no", "dale, no", "no sí", "bueno", "che",
      "sí, mandale un mensaje a Juan", "no, mejor a las 8", "sí claro que sí obvio dale", "mandale a Juan",
      "nada de eso, poné una alarma", "", "2", "el segundo")
    for (text in neither) assertEquals(text, null, read(text))
  }

  @Test fun contextsAddOrTakeAwayWordsWithoutChangingTheRest() {
    assertEquals(Reply.YES, read("guardalo", extra = setOf("guardalo")))
    assertEquals(null, read("guardalo"))
    assertEquals(Reply.YES, read("sí, guardalo", extra = setOf("guardalo")))
    assertEquals(null, read("listo", exclude = setOf("listo")))
    assertEquals(Reply.YES, read("dale", exclude = setOf("listo")))
    assertEquals(true, ReplyLexicon.accepts("si dale"))
    assertEquals(false, ReplyLexicon.accepts("no dejalo"))
    assertEquals(null, ReplyLexicon.accepts("si pero manana"))
  }
}
