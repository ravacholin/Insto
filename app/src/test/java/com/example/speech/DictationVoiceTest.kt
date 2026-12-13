package com.example.speech

import com.example.speech.DictationVoice.Order
import org.junit.Assert.assertEquals
import org.junit.Test

class DictationVoiceTest {
  @Test fun destinationsAreReadLocally() {
    assertEquals(Order.Send("Juan"), DictationVoice.parse("Mandáselo a Juan"))
    assertEquals(Order.Send("mamá"), DictationVoice.parse("mandáselo a mamá."))
    assertEquals(Order.Send("Ana María"), DictationVoice.parse("Che, pasáselo a Ana María"))
    assertEquals(Order.Note, DictationVoice.parse("Guardalo como nota"))
    assertEquals(Order.Note, DictationVoice.parse("guardalo en notas"))
    assertEquals(Order.Agent, DictationVoice.parse("Mandáselo al Dot"))
    assertEquals(Order.Agent, DictationVoice.parse("mandáselo a Lola", agentName = "Lola"))
  }

  @Test fun aBareSendIsTheReplyOnlyForAReplyDictation() {
    assertEquals(Order.Reply, DictationVoice.parse("mandalo", replying = true))
    assertEquals(Order.Reply, DictationVoice.parse("Respondele", replying = true))
    assertEquals(null, DictationVoice.parse("mandalo"))
  }

  @Test fun anythingElseFollowsTheUsualCircuit() {
    for (text in listOf("poné una alarma a las 7", "¿se lo mando a Juan?", "mandale un mensaje a Juan que llego tarde",
      "guardá pan en la lista", "mandáselo a")) assertEquals(text, null, DictationVoice.parse(text))
  }
}
