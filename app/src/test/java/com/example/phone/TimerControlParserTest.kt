package com.example.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.51.0: requests about Insto's own timers, through the whole parser. */
class TimerControlParserTest {
  private val parser = PhoneCommandParser()
  private fun local(text: String) = (parser.parse(text) as PhoneRoute.Local).command
  private fun control(op: TimerOp, label: String = "", seconds: Int = 0) = PhoneCommand.TimerControl(op, label, seconds)

  @Test fun `pause, resume, cancel and status, with or without a name`() {
    assertEquals(control(TimerOp.PAUSE), local("pausá el timer"))
    assertEquals(control(TimerOp.PAUSE, "la pasta"), local("Pausá el temporizador de la pasta"))
    assertEquals(control(TimerOp.RESUME), local("reanudá el temporizador"))
    assertEquals(control(TimerOp.RESUME, "los huevos"), local("seguí con el timer de los huevos"))
    assertEquals(control(TimerOp.CANCEL), local("cancelá el timer"))
    assertEquals(control(TimerOp.CANCEL), local("pará el temporizador"))
    assertEquals(control(TimerOp.CANCEL), local("cancelar la cuenta atrás"))
    assertEquals(control(TimerOp.CANCEL, "10 minutos"), local("cancelá el timer de diez minutos"))
    assertEquals(control(TimerOp.STATUS), local("¿cuánto le falta al timer?"))
    assertEquals(control(TimerOp.STATUS, "la pasta"), local("¿Cuánto le falta a la pasta?"))
    assertEquals(control(TimerOp.STATUS), local("cuánto le queda"))
  }

  @Test fun `adding time to a timer`() {
    assertEquals(control(TimerOp.ADD, seconds = 120), local("sumale dos minutos"))
    assertEquals(control(TimerOp.ADD, seconds = 300), local("agregale 5 minutos más al timer"))
    assertEquals(control(TimerOp.ADD, "la pasta", 60), local("sumale un minuto al temporizador de la pasta"))
    assertEquals(control(TimerOp.ADD, seconds = 30), local("agregale al timer medio minuto"))
    assertEquals(PhoneRoute.Clarify("¿Cuánto tiempo le sumo? Por ejemplo, sumale dos minutos al timer.", "timer_add"),
      parser.parse("cambiá el timer"))
    assertEquals(PhoneRoute.Local(control(TimerOp.ADD, seconds = 180)), parser.parseReply("timer_add", "tres minutos"))
  }

  @Test fun `asking about the stopwatch does not start it`() {
    for (text in listOf("¿cuánto lleva el cronómetro?", "¿cuánto va el cronómetro?", "¿cuánto marca el cronómetro?", "¿cómo va el cronómetro?",
      "ver el cronómetro", "ver cronómetro", "mostrame el cronómetro", "mostrá el cronómetro", "decime cuánto lleva el cronómetro", "¿en cuánto está el cronómetro?"))
      assertEquals(text, PhoneCommand.Stopwatch(StopwatchOp.STATUS), local(text))
    for (text in listOf("cronómetro", "poné el cronómetro", "abrí el cronómetro", "iniciá el cronómetro", "arrancá el cronómetro"))
      assertEquals(text, PhoneCommand.Stopwatch(StopwatchOp.START), local(text))
    // A model that reads a query as an order to start it is not believed.
    assertTrue(SemanticCommandGuard.check("mostrame el cronómetro", listOf(PhoneCommand.Stopwatch(StopwatchOp.START)),
      java.util.Calendar.getInstance()) is SemanticCommandGuard.Verdict.Rejected)
    assertEquals(PhoneRoute.Local(PhoneCommand.Stopwatch(StopwatchOp.STATUS)), LocalIntentRegistry.default.resolve("stopwatch_show", "mostrar el cronómetro"))
  }

  @Test fun `creating a timer and other requests stay as they were`() {
    assertEquals(PhoneCommand.Timer(600, "la pasta"), local("poné un timer de diez minutos para la pasta"))
    assertTrue(local("pausá la música") is PhoneCommand.Media)
    // A condition is not a timer's name.
    assertNotEquals(PhoneRoute.Local(control(TimerOp.PAUSE, "cuando llegue")), parser.parse("pausá el timer cuando llegue"))
    assertTrue(parser.parse("no pauses el timer") !is PhoneRoute.Local)
  }

  @Test fun `the catalog resolves each operation to its intent`() {
    val registry = LocalIntentRegistry.default
    assertEquals(PhoneRoute.Local(control(TimerOp.PAUSE, "la pasta")), registry.resolve("timer_pause", "pausá el timer de la pasta"))
    assertEquals(PhoneRoute.Local(control(TimerOp.ADD, seconds = 120)), registry.resolve("timer_update", "sumale dos minutos al timer"))
    assertEquals(PhoneRoute.Local(control(TimerOp.CANCEL)), registry.resolve("timer_dismiss", "cancelá el timer"))
    assertEquals(PhoneRoute.Local(control(TimerOp.STATUS)), registry.resolve("timer_status", "cuánto le falta al temporizador"))
  }

  @Test fun `timer controls survive the codec and reject nonsense`() {
    for (command in listOf(control(TimerOp.ADD, "pasta", 60), control(TimerOp.CANCEL), PhoneCommand.TimerControl(TimerOp.CANCEL, id = "x-1")))
      assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    for (input in listOf("""{"type":"timer_control","operation":"ADD"}""", """{"type":"timer_control","operation":"PAUSE","seconds":5}""",
      """{"type":"timer_control","operation":"EXPLODE"}""", """{"type":"timer_control","operation":"CANCEL","url":"x"}"""))
      assertThrows(IllegalArgumentException::class.java) { PhoneCommandCodec.decode(JSONObject(input)) }
  }
}
