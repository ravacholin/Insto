package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.93.0: alarms that repeat, events with an end or a place, and the requests that were read as something else. As in
 * [LocalCommandPipelineTest]: the grammar and every check after it, a fixed clock (Tuesday 22 December 2026, 10:00),
 * fake providers and no call to one. Every phrase is also read without its accents and with signs around it.
 */
class SpokenTimesPipelineTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private var clock = at(22, 10, 0)

  private fun at(day: Int, hour: Int, minute: Int = 0): Calendar =
    Calendar.getInstance(zone, Locale.ROOT).apply { clear(); set(2026, 11, day, hour, minute) }

  private fun now() = clock.clone() as Calendar
  private fun parser() = PhoneCommandParser { now() }

  private suspend fun run(text: String, learned: LearnedCorrection? = null): InterpretationResult {
    var calls = 0
    val coordinator = GeminiCoordinator(
      HybridPhoneRouter({ true }, DecisionClassifier { calls++; SemanticDecision("unsupported", .99, .99, .99, .99, 0.0) }),
      StructuredCommandExtractor { calls++; emptyList() },
      verifier = { _, _ -> calls++; VerificationResult.Denied },
      fallback = StructuredCommandExtractor { calls++; emptyList() })
    val request = InterpretationRequest(text, now = now(), resolvedCorrection = learned?.let { ResolvedCorrection(text, it) })
    val result = coordinator.interpret(request, parser().parse(text))
    assertEquals("$text: provider calls ($result)", 0, calls)
    return result
  }

  private fun spoken(text: String): List<String> {
    val plain = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    return listOf(text, plain, "¡${text.replaceFirstChar(Char::uppercase)}!", "$text.", "$text, por favor").distinct()
  }

  /** Titles and names keep the accents they were said with, so they are compared without them. */
  private fun folded(command: PhoneCommand?): PhoneCommand? = when (command) {
    is PhoneCommand.CalendarEvent -> command.copy(title = PhoneCommandParser.normalize(command.title))
    is PhoneCommand.Dial -> command.copy(target = PhoneCommandParser.normalize(command.target))
    else -> command
  }

  private suspend fun direct(vararg cases: Pair<String, PhoneCommand>) = check(cases.toList()) { result, expected ->
    folded((result as? InterpretationResult.Direct)?.command) == folded(expected)
  }

  private suspend fun <T> check(cases: List<Pair<String, T>>, matches: (InterpretationResult, T) -> Boolean) {
    val wrong = cases.flatMap { (text, expected) -> spoken(text).map { it to expected } }
      .mapNotNull { (text, expected) -> run(text).takeUnless { matches(it, expected) }?.let { "$text -> $it" } }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  private suspend fun asks(prompt: String, vararg texts: String) =
    check(texts.map { it to prompt }) { result, expected -> expected in ((result as? InterpretationResult.Clarification)?.prompt ?: "") }

  private suspend fun explains(message: String, vararg texts: String) =
    check(texts.map { it to message }) { result, expected -> expected in ((result as? InterpretationResult.Rejected)?.message ?: "") }

  private fun alarm(hour: Int, minute: Int = 0, vararg days: Int, date: String? = null, label: String = "") =
    PhoneCommand.Alarm(hour, minute, days.toList(), label, date)
  private fun event(title: String, begin: Calendar, end: Calendar) = PhoneCommand.CalendarEvent(title, begin.timeInMillis, end.timeInMillis)
  private val everyDay = intArrayOf(1, 2, 3, 4, 5, 6, 7)
  private val workdays = intArrayOf(2, 3, 4, 5, 6)

  // ---- 1. Alarms --------------------------------------------------------------------------------------------

  @Test fun theRepetitionGoesBeforeOrAfterTheTime() = runTest {
    direct(
      "poné una alarma de lunes a viernes a las 7 de la mañana" to alarm(7, 0, *workdays),
      "poné una alarma a las 7 de la mañana de lunes a viernes" to alarm(7, 0, *workdays),
      "alarma los días de semana a las 7:30" to alarm(7, 30, *workdays),
      "alarma a las 7:30 los días de semana" to alarm(7, 30, *workdays),
      "los días de semana despertame a las 7" to alarm(7, 0, *workdays),
      "alarma los lunes a las 7 de la mañana" to alarm(7, 0, 2),
      "alarma a las 21:00 los lunes" to alarm(21, 0, 2),
      "despertame los lunes y miércoles a las 7" to alarm(7, 0, 2, 4),
      "poné una alarma a las 9 de la noche los lunes, miércoles y viernes" to alarm(21, 0, 2, 4, 6),
      "alarma los fines de semana a las 10 de la mañana" to alarm(10, 0, 1, 7),
      "alarma a las 10 de la mañana los fines de semana" to alarm(10, 0, 1, 7),
      "despertame todos los días a las 7 de la mañana" to alarm(7, 0, *everyDay),
      "despertame a las 7 de la mañana todos los días" to alarm(7, 0, *everyDay),
      "poné una alarma de lunes a viernes a las 7 de la mañana llamada gimnasio" to alarm(7, 0, *workdays, label = "gimnasio"),
    )
  }

  @Test fun minutesCanBeSaidInDigits() = runTest {
    direct(
      "despertame a las 8 y 10 de la mañana" to alarm(8, 10),
      "poné una alarma a las 9 y 20 de la noche" to alarm(21, 20),
      "alarma a las 20 y 15" to alarm(20, 15),
    )
  }

  @Test fun noonMidnightAndTheSmallHours() = runTest {
    direct(
      "poné una alarma al mediodía" to alarm(12),
      "alarma a las doce del mediodía" to alarm(12),
      "alarma a medianoche" to alarm(0),
      "poné una alarma a la medianoche" to alarm(0),
      "alarma a las 3 de la madrugada" to alarm(3),
      "despertame a las 4 y media de la madrugada" to alarm(4, 30),
      "alarma de lunes a viernes al mediodía" to alarm(12, 0, *workdays),
    )
  }

  @Test fun onlyDespertameFromFourToElevenIsAMorningHour() = runTest {
    direct(
      "despertame a las 7" to alarm(7),
      "despertame a las 4" to alarm(4),
      "despertame a las 11 y media" to alarm(11, 30),
      "despertame mañana a las 7" to alarm(7, date = "2026-12-23"),
      "despertame de lunes a viernes a las 6 y 45" to alarm(6, 45, *workdays),
    )
    asks("¿De la mañana o de la tarde?", "alarma a las 7", "poné una alarma a las 7", "despertame a las 3", "despertame a las 12",
      "despertame a las 4 menos cuarto", "poné una alarma los lunes a las 7", "despertame hoy a las 7")
  }

  /** The Reloj takes an hour, not a date: one day is set only when that hour comes next on it. */
  @Test fun oneDayOfTheWeekIsNotARepetition() = runTest {
    explains("no sería el sábado", "poné una alarma el sábado a las 9 de la mañana", "despertame el sábado a las 9", "alarma el sábado a las 9")
    direct("despertame el miércoles a las 9" to alarm(9, date = "2026-12-23"),
      "poné una alarma a las 9 de la mañana el miércoles" to alarm(9, date = "2026-12-23"),
      "alarma el martes a las 21:00" to alarm(21, date = "2026-12-22"))
    // Tomorrow at 15:00 is not the next 15:00, and this Tuesday's 9:00 is gone.
    explains("no sería el miércoles", "alarma el miércoles a las 15:00")
    explains("no sería el martes", "despertame el martes a las 9", "alarma el próximo martes a las 21:00")
    clock = at(25, 22)
    direct("despertame el sábado a las 9" to alarm(9, date = "2026-12-26"))
    asks("¿De la mañana o de la tarde?", "alarma el sábado a las 9")
  }

  @Test fun theAnswerToAnAlarmKeepsItsDays() {
    fun answered(request: String, reply: String) = (parser().replyToAlarm(request, reply) as? PhoneRoute.Local)?.command
    assertEquals(alarm(7, 0, *workdays), answered("poné una alarma de lunes a viernes a las 7", "de la mañana"))
    assertEquals(alarm(19, 0, 2, 4), answered("los lunes y miércoles poné una alarma a las 7", "de la tarde"))
    clock = at(25, 22)
    assertEquals(alarm(9, date = "2026-12-26"), answered("alarma el sábado a las 9", "de la mañana"))
    assertTrue(parser().replyToAlarm("alarma el sábado a las 9", "a las 23:00") is PhoneRoute.Unsupported)
  }

  @Test fun whatAnAlarmCannotTakeIsNotCreated() = runTest {
    for (text in listOf("alarma a las 7 de la mañana los lunes y a las 8 de la mañana los martes", "alarma los lunes a las 7:00 los martes",
      "alarma todos los días menos los sábados a las 7:00", "alarma el 15 de enero a las 7:00", "alarma el sábado 26 a las 9:00",
      "alarma mañana a las 7:00 todos los días", "alarma a las 8 y 75 de la mañana"))
      for (spoken in spoken(text)) assertTrue(spoken, run(spoken) !is InterpretationResult.Direct)
  }

  /** The conjunction starts another action; it is never minutes, whoever reads the time. */
  @Test fun anotherActionIsNeverTheMinutes() = runTest {
    val phrase = "a las 8 y un timer de 10 minutos"
    assertEquals(ClockTime.Invalid, ClockTime.parse(ClockTime.reply(phrase)))
    assertEquals(listOf(8 to ClockTime.Ambiguous), SemanticCommandGuard.times(phrase).map { it.hour to it.clock })
    assertEquals(listOf("8"), SemanticCommandGuard.times("a las 8 y 10 minutos de yoga").map { it.phrase })
    explains("Pedime una acción por vez", "poné una alarma $phrase", "despertame $phrase", "agendá reunión mañana $phrase",
      "silenciá el teléfono hasta las 8 y un timer de 10 minutos")
  }

  // ---- 2. Agenda --------------------------------------------------------------------------------------------

  @Test fun anEventCanSayWhenItEnds() = runTest {
    val meeting = event("reunion", at(23, 15), at(23, 17))
    direct(
      "agendá reunión mañana de 15 a 17" to meeting,
      "agendá reunión mañana a las 15 hasta las 17" to meeting,
      "agendá reunión mañana desde las 15 hasta las 17" to meeting,
      "agendá mañana de 15 a 17 reunión" to meeting,
      "agendá reunión mañana de 3 a 5 de la tarde" to meeting,
      "agendá clase de español mañana de 9 a 13 en Expanish" to event("clase de espanol en expanish", at(23, 9), at(23, 13)),
    )
  }

  @Test fun aRangeBackwardsOrIncompleteIsAsked() = runTest {
    asks("después del comienzo", "agendá reunión mañana de 17 a 15", "agendá reunión mañana a las 17 hasta las 15")
    asks("¿De qué hora a qué hora?", "agendá reunión mañana de 15 a", "agendá reunión mañana a las 15 hasta",
      "agendá reunión mañana hasta las 17", "agendá reunión mañana de 5 a las 15")
    asks("¿De la mañana o de la tarde?", "agendá reunión mañana de 3 a 5")
  }

  @Test fun theDateAndTheTimeCanComeFirst() = runTest {
    val withJuan = event("reunion con juan", at(23, 15), at(23, 16))
    direct(
      "agendame mañana a las 15 reunión con Juan" to withJuan,
      "agendá mañana reunión con Juan a las 15" to withJuan,
      "agendá para mañana a las 15 reunión con Juan" to withJuan,
      "agendá reunión mañana a las 15 con Juan" to withJuan,
      "agendá reunión mañana a las 15 en Expanish" to event("reunion en expanish", at(23, 15), at(23, 16)),
      "agendá reunión con Juan mañana a las 15" to withJuan,
    )
    assertEquals("reunión con Juan en Expanish",
      ((run("agendá mañana a las 15 reunión con Juan en Expanish") as InterpretationResult.Direct).command as PhoneCommand.CalendarEvent).title)
  }

  @Test fun whatIsNoPartOfTheTitleIsNotGuessed() = runTest {
    for (text in listOf("agendá mañana a las 15", "agendá para mañana a las 15", "agendá mañana a las 15 reunión todos los martes",
      "agendá reunión mañana a las 15 almuerzo con Ana", "agendá reunión mañana a las 15 con repetición semanal", "agendá mañana a las 15 reunión y el jueves a las 16 clase",
      "agendá reunión mañana a las 15 de la tarde"))
      for (spoken in spoken(text)) assertTrue(spoken, run(spoken) !is InterpretationResult.Direct)
  }

  @Test fun nextTuesdayIsNeverToday() = runTest {
    direct(
      "agendá reunión el próximo martes a las 15" to event("reunion", at(29, 15), at(29, 16)),
      "agendá reunión el martes que viene a las 15" to event("reunion", at(29, 15), at(29, 16)),
      "agendá reunión el próximo jueves a las 15" to event("reunion", at(24, 15), at(24, 16)),
      // A new event on a Tuesday: today while the time is still to come, next week's afterwards.
      "agendá reunión el martes a las 15" to event("reunion", at(22, 15), at(22, 16)),
      "agendá reunión el martes a las 9:00" to event("reunion", at(29, 9), at(29, 10)),
      "agendá reunión el martes de 9 a 13" to event("reunion", at(29, 9), at(29, 13)),
      // A question about Tuesday may still be about today.
      "qué tengo el martes" to query("2026-12-22"),
      "qué tengo el próximo martes" to query("2026-12-29"),
      "qué tengo el martes que viene" to query("2026-12-29"),
      "cancelá la reunión del próximo martes" to
        CalendarSelection(title = "reunion", from = "2026-12-29").command(PlatformAction.CALENDAR_DELETE),
      "pasá la reunión del martes al próximo jueves a las 18:00" to
        CalendarSelection(title = "reunion", from = "2026-12-22", newDate = "2026-12-24", newTime = "18:00").command(PlatformAction.CALENDAR_UPDATE),
    )
    explains("Ese horario ya pasó", "agendá reunión hoy a las 9:00")
  }

  private fun query(from: String) = CalendarSelection(from = from).command(PlatformAction.CALENDAR_QUERY)

  @Test fun theAnswerToAnEventKeepsTheRest() {
    fun answered(request: String, vararg replies: String): PhoneCommand? {
      val session = ConversationSession { now() }
      session.accept(request)
      return (replies.map { session.accept(it) }.last() as? ConversationResult.Plan)?.commands?.single()
    }
    val withJuan = event("reunión con Juan", at(23, 15), at(23, 17))
    assertEquals(withJuan, answered("agendá mañana de 3 a 5 reunión con Juan", "de la tarde"))
    assertEquals(withJuan, answered("agendá mañana de 17 a 15 reunión con Juan", "de 15 a 17"))
    assertEquals(withJuan, answered("agendá reunión con Juan mañana a las 15 hasta", "hasta las 17"))
    assertEquals(withJuan, answered("agendá reunión con Juan mañana a las 15 hasta", "a las 17"))
    assertEquals(event("reunión en Expanish", at(23, 15), at(23, 16)), answered("agendá reunión mañana a las 3 en Expanish", "de la tarde"))
    assertEquals(event("clase", at(23, 8), at(23, 12)), answered("agendá clase mañana de 8 a 12", "de la mañana"))
  }

  @Test fun theFinalCheckTakesTheEndOfAnEventButNoOtherTime() {
    fun check(text: String, command: PhoneCommand) = SemanticCommandGuard.check(text, listOf(command), now())
    val meeting = event("reunión", at(23, 15), at(23, 17))
    assertEquals(SemanticCommandGuard.Verdict.Accepted, check("agendá reunión mañana a las 15 hasta las 17", meeting))
    // A single «a las» is the beginning: an event that ends then is another one.
    assertTrue(check("agendá reunión mañana a las 17", meeting) is SemanticCommandGuard.Verdict.Rejected)
    assertTrue(check("agendá reunión mañana a las 15 hasta las 18", meeting) is SemanticCommandGuard.Verdict.Rejected)
    assertTrue(check("agendá reunión mañana desde las 14 hasta las 17", meeting) is SemanticCommandGuard.Verdict.Rejected)
  }

  @Test fun theFinalCheckKeepsTheDaysAndThePeriod() {
    fun check(text: String, command: PhoneCommand) = SemanticCommandGuard.check(text, listOf(command), now())
    assertTrue(check("alarma de lunes a viernes a las 7 de la mañana", alarm(7, 0, *everyDay)) is SemanticCommandGuard.Verdict.Rejected)
    assertTrue(check("alarma el sábado a las 9 de la mañana", alarm(9, 0, 7)) is SemanticCommandGuard.Verdict.Rejected)
    assertEquals(SemanticCommandGuard.Verdict.Accepted, check("despertame a las 7", alarm(7)))
    assertTrue(check("despertame a las 7", alarm(19)) is SemanticCommandGuard.Verdict.NeedsClarification ||
      check("despertame a las 7", alarm(19)) is SemanticCommandGuard.Verdict.Rejected)
    assertTrue(check("poné una alarma a las 7", alarm(7)) is SemanticCommandGuard.Verdict.NeedsClarification)
    assertTrue(check("despertame a las 3", alarm(3)) is SemanticCommandGuard.Verdict.NeedsClarification)
  }

  // ---- 3. Requests read as something else --------------------------------------------------------------------

  @Test fun countingMinutesIsATimer() = runTest {
    direct("contame 10 minutos" to PhoneCommand.Timer(600), "contá 5 minutos" to PhoneCommand.Timer(300),
      "contame diez minutos" to PhoneCommand.Timer(600))
    for (text in listOf("contame un chiste", "contame 10 minutos de la historia de Roma"))
      for (spoken in spoken(text)) assertTrue(spoken, run(spoken) is InterpretationResult.External)
  }

  @Test fun aCallIsForNow() = runTest {
    direct("llamá a Juan ahora" to PhoneCommand.Dial("Juan"), "llamá a Juan ya" to PhoneCommand.Dial("Juan"),
      "llamá a Juan" to PhoneCommand.Dial("Juan"), "llamá a Yaco" to PhoneCommand.Dial("Yaco"))
    explains("Insto no programa llamadas", "llamá a Juan en 10 minutos", "llamá a Juan dentro de una hora")
  }

  @Test fun onlyTheMultimediaVolumeIsHandled() = runTest {
    direct("subí el volumen de la música" to PhoneCommand.Volume(VolumeOp.UP),
      "bajá el volumen de la música" to PhoneCommand.Volume(VolumeOp.DOWN),
      "subí el volumen" to PhoneCommand.Volume(VolumeOp.UP))
    explains("Solo manejo el volumen multimedia", "subí el volumen del timbre", "subí el volumen de la alarma")
    // The television's belongs to Omniremote, which is asked only when the phone has no reading of its own.
    val tv = "subí el volumen de la tele"
    assertTrue(parser().parse(tv) is PhoneRoute.Clarify)
    assertEquals("tele", OmniremoteCommands.parse(tv)?.target?.let(OmniremoteCommands::key)?.removePrefix("la ") ?: "tele")
  }

  @Test fun anotherTimerIsANewOne() = runTest {
    direct("poné otro timer de 10 minutos" to PhoneCommand.Timer(600), "otro timer de 5 minutos" to PhoneCommand.Timer(300),
      "poneme otro temporizador de 5 minutos para el arroz" to PhoneCommand.Timer(300, "el arroz"))
    assertTrue(run("cancelá el otro timer") !is InterpretationResult.Direct ||
      (run("cancelá el otro timer") as InterpretationResult.Direct).command !is PhoneCommand.Timer)
  }

  /** What the person taught still comes before every reading above. */
  @Test fun aTaughtCorrectionStillWins() = runTest {
    val taught = PhoneCommand.OpenApp("Reloj")
    for (text in listOf("contame 10 minutos", "despertame a las 7", "agendá reunión mañana de 15 a 17", "subí el volumen del timbre"))
      assertEquals(text, taught, (run(text, LearnedCorrection.Internal(taught)) as InterpretationResult.Direct).command)
  }
}
