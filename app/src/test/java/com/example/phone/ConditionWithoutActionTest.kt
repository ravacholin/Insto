package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A «cuando» or «si» only blocks a request when there is a phone action it could delay. */
class ConditionWithoutActionTest {
  @Test fun aConditionWordWithoutAPhoneActionIsNotBlocking() {
    for (text in listOf(
      "Consultar cuándo es mi próximo turno médico en Luis Pasteur.",
      "consultá cuando vence la tarjeta",
      "averiguá cuándo juega Boca",
      "fijate si hay turnos libres la semana que viene",
    )) assertNull(text, RequestSafetyPolicy.refusal(text))
  }

  @Test fun aConditionOnAPhoneActionStillBlocks() {
    for (text in listOf(
      "prendé la linterna cuando llegue",
      "Prendé la linterna si empieza a llover",
      "si llueve prendé la luz",
      "si llueve, apagá el wifi",
      "abrí Spotify hasta que llegue a casa",
    )) assertEquals(text, RejectionReason.BLOCKING_CONDITION, RequestSafetyPolicy.refusal(text)?.reason)
  }
}
