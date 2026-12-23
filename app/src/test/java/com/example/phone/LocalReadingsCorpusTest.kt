package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.97.0: the seven local misreadings that gave a wrong result, with the clock fixed at Tuesday 22/12/2026 19:00 in
 * Buenos Aires, and next to each one what must NOT change. Every phrase is compared with its whole result, as the
 * stored command says it, so a datum lost on the way fails here.
 */
class LocalReadingsCorpusTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private fun now(): Calendar = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 22, 19, 0) }

  private fun moment(millis: Long) = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
    .apply { timeZone = zone }.format(java.util.Date(millis))

  /** The whole result in one line. */
  private fun read(text: String): String = when (val route = PhoneCommandParser(::now).parse(text)) {
    is PhoneRoute.Local -> {
      val guard = SemanticCommandGuard.check(text, listOf(route.command), now())
      (if (guard == SemanticCommandGuard.Verdict.Accepted) "" else "GUARD $guard ") + shown(route.command)
    }
    is PhoneRoute.Clarify -> "ask"
    is PhoneRoute.Unsupported -> "no"
    else -> "other"
  }

  private fun shown(command: PhoneCommand): String {
    val json = PhoneCommandCodec.encode(command)
    return when (command) {
      is PhoneCommand.CalendarEvent -> "event «${command.title}» ${moment(command.beginMillis)} ${(command.endMillis - command.beginMillis) / 60000}" +
        (json.optJSONArray("days")?.let { " days $it" } ?: "")
      is PhoneCommand.MusicSearch -> "music «${command.query}»" + (command.app?.let { " ${it.name}" } ?: "")
      is PhoneCommand.Volume -> "volume ${command.operation}"
      is PhoneCommand.Media -> "media ${command.operation}"
      is PhoneCommand.Platform -> command.action.name + " «${command.argument}» " + (command.content?.let { org.json.JSONObject(it) }
        ?.let { o -> o.keys().asSequence().filter { it != "version" }.sorted().joinToString(" ") { "$it=${o.get(it)}" } } ?: "")
      else -> json.toString()
    }.trim()
  }

  private fun corpus(vararg cases: Pair<String, String>) =
    assertEquals(cases.joinToString("\n") { "${it.first} → ${it.second}" }, cases.joinToString("\n") { "${it.first} → ${read(it.first)}" })

  @Test fun `1 events that repeat`() = corpus(
    "agendá clase todos los martes a las 18:00" to "event «clase» 2026-12-29 18:00 60 days [3]",
    "agendá clase todos los martes a las 18" to "event «clase» 2026-12-29 18:00 60 days [3]",
    "agendá clase los martes a las 18" to "event «clase» 2026-12-29 18:00 60 days [3]",
    "agendá clase cada martes a las 18" to "event «clase» 2026-12-29 18:00 60 days [3]",
    // Today is Tuesday and 20:00 is still to come.
    "agendá clase los martes a las 20" to "event «clase» 2026-12-22 20:00 60 days [3]",
    "agendá clase los lunes y miércoles a las 18" to "event «clase» 2026-12-23 18:00 60 days [2,4]",
    "agendá clase lunes, miércoles y viernes a las 18" to "event «clase» 2026-12-23 18:00 60 days [2,4,6]",
    "agendá clase todos los días a las 18" to "event «clase» 2026-12-23 18:00 60 days [2,3,4,5,6,7,1]",
    "agendá clase de lunes a viernes a las 18" to "event «clase» 2026-12-23 18:00 60 days [2,3,4,5,6]",
    "agendá todos los martes a las 18 clase con Juan" to "event «clase con Juan» 2026-12-29 18:00 60 days [3]",
    "agendá clase los martes de 18 a 20 en Expanish" to "event «clase en Expanish» 2026-12-29 18:00 120 days [3]",
    "agendá clase los martes a las 18 durante dos horas" to "event «clase» 2026-12-29 18:00 120 days [3]",
    "agendá reunión de los lunes a las 18" to "event «reunión» 2026-12-28 18:00 60 days [2]",
    "agendá clase los martes a las 18 con descripción llevar los papeles hasta marzo" to "event «clase» 2026-12-29 18:00 60 days [3]",
    "agendá clase los martes a las 6" to "ask",
    "agendá clase los martes" to "ask",
  )

  @Test fun `1 a repetition Insto cannot keep prepares nothing`() = corpus(
    "agendá clase todos los martes a las 18 hasta marzo" to "no",
    "agendá clase los martes hasta marzo a las 18" to "no",
    "agendá clase cada dos semanas a las 18" to "no",
    "agendá clase el martes a las 18 cada dos semanas" to "no",
    "agendá reunión todos los meses a las 18" to "no",
    "agendá reunión mañana a las 18 todos los meses" to "no",
    "agendá reunión el primer lunes de cada mes a las 18" to "no",
    "agendá clase martes por medio a las 18" to "no",
    "agendá clase cada otro martes a las 18" to "no",
    "agendá clase los martes a las 18 por tres meses" to "no",
    "agendá cumpleaños de Ana todos los años el 5 de enero a las 18" to "no",
    "agendá reunión mañana a las 17 todos los lunes" to "no",
    "agendá clase los martes 5/1 a las 18" to "no",
    // What repeats is no event: it never becomes one.
    "programá apagar el wifi todos los días a las 23" to "no",
    "agregá pan todos los martes a las 18" to "other",
    "agendá clase todos los días menos los domingos a las 18" to "no",
  )

  @Test fun `1 one date stays one event`() = corpus(
    "agendá clase el martes a las 18" to "event «clase» 2026-12-29 18:00 60",
    "agendá clase mañana a las 18" to "event «clase» 2026-12-23 18:00 60",
    "agendá \"todos los martes\" mañana a las 18" to "event «todos los martes» 2026-12-23 18:00 60",
    "agendá clase de los martes el 5/1 a las 18" to "event «clase de los martes» 2027-01-05 18:00 60",
    "agendá reunión de los lunes mañana a las 18" to "event «reunión de los lunes» 2026-12-23 18:00 60",
  )

  @Test fun `2 the whole date leaves the title`() = corpus(
    "agendá reunión este viernes a las 15" to "event «reunión» 2026-12-25 15:00 60",
    "agendá examen el martes 29 de diciembre a las 15" to "event «examen» 2026-12-29 15:00 60",
    "agendá examen el martes 29/12 a las 15" to "event «examen» 2026-12-29 15:00 60",
    "agendá reunión este viernes a las 15 en Expanish" to "event «reunión en Expanish» 2026-12-25 15:00 60",
    "agendá reunión este viernes a las 15 con Juan" to "event «reunión con Juan» 2026-12-25 15:00 60",
    "agendá examen el martes 29 de diciembre a las 15 en Expanish" to "event «examen en Expanish» 2026-12-29 15:00 60",
    "agendá examen el martes 29 de diciembre a las 15 con Juan" to "event «examen con Juan» 2026-12-29 15:00 60",
    "agendá examen el lunes 29 de diciembre a las 15" to "ask",
    "agendá clase el lunes y martes a las 15" to "ask",
    // Unchanged.
    "agendá reunión el viernes a las 15" to "event «reunión» 2026-12-25 15:00 60",
    "agendá examen el 29 de diciembre a las 15" to "event «examen» 2026-12-29 15:00 60",
    "agendá reunión el próximo viernes a las 15" to "event «reunión» 2026-12-25 15:00 60",
    "agendá reunión el viernes que viene a las 15" to "event «reunión» 2026-12-25 15:00 60",
  )

  @Test fun `3 the event to cancel or move`() = corpus(
    "cancelá la clase de Juliana" to "CALENDAR_DELETE «clase de juliana»",
    "cancelá el evento dentista" to "CALENDAR_DELETE «dentista»",
    "cancelá la reunión de las 10" to "CALENDAR_DELETE «reunion» at=10:00 orAt=22:00",
    "cancelá la reunión de las 15" to "CALENDAR_DELETE «reunion» at=15:00",
    "cancelá la reunión de las 10 de la mañana" to "CALENDAR_DELETE «reunion» at=10:00",
    "cancelá la reunión de las 10 del viernes" to "CALENDAR_DELETE «reunion» at=10:00 from=2026-12-25 orAt=22:00",
    "mové la reunión de las 15 a las 16" to "CALENDAR_UPDATE «reunion» at=15:00 newTime=16:00",
    "mové la reunión de las 10 a las 16" to "CALENDAR_UPDATE «reunion» at=10:00 newTime=16:00 orAt=22:00",
    "mové la clase de Juliana a las 16" to "CALENDAR_UPDATE «clase de juliana» newTime=16:00",
    "¿cuándo es mi próxima clase de Juliana?" to "CALENDAR_QUERY «clase de Juliana» next=true",
    // Unchanged.
    "mové la reunión de las 15 a las 4" to "ask",
    "cancelá la reunión del viernes a las 10" to "ask",
    "cancelá la reunión del viernes" to "CALENDAR_DELETE «reunion» from=2026-12-25",
    "cancelá todas las clases" to "no",
    "cancelá la reunión del lunes 29 de diciembre" to "no",
    "¿qué tengo el lunes 29 de diciembre?" to "no",
  )

  @Test fun `5 music nobody asked for`() = corpus(
    "poné la música más bajo" to "volume DOWN",
    "poné la música más baja" to "volume DOWN",
    "poné la música bajito" to "volume DOWN",
    "poné la música más fuerte" to "volume UP",
    "poné la música más alta" to "volume UP",
    "poné la música otra vez" to "media PLAY",
    "poné música de nuevo" to "media PLAY",
    "poné la música en aleatorio" to "no",
    "poné música en 10 minutos" to "no",
    "poné música a las 8 de la noche" to "no",
    // Unchanged.
    "poné música para dormir" to "music «para dormir»",
    "poné música más tranquila" to "music «más tranquila»",
    "poné música \"más fuerte\"" to "music «más fuerte»",
    "poné música «Otra vez»" to "music «Otra vez»",
    "poné música más fuerte en Spotify" to "music «más fuerte» SPOTIFY",
    "poné música de Fito Páez" to "music «Fito Páez»",
  )

  private fun reminder(text: String): String = when (val request = UserReminderParser.parse(text)) {
    null -> "none"
    is UserReminderRequest.Create -> "«${request.draft.text}» ${UserReminderParser.describe(request.draft.conditions)}" + if (request.draft.repeat) " siempre" else ""
    is UserReminderRequest.Unclear -> if (request.message == UserReminderParser.UNCLEAR) "examples" else request.message
    else -> request.toString()
  }

  private fun reminders(vararg cases: Pair<String, String>) =
    assertEquals(cases.joinToString("\n") { "${it.first} → ${it.second}" }, cases.joinToString("\n") { "${it.first} → ${reminder(it.first)}" })

  @Test fun `4 a reminder says its condition first`() = reminders(
    "recordame cuando llegue a casa regar las plantas" to "«regar las plantas» llegues a casa",
    "recordame, cuando llegue a casa, llamar a Juan" to "«llamar a Juan» llegues a casa",
    "recordame cuando desbloquee el teléfono sacar la ropa" to "«sacar la ropa» desbloquees el teléfono",
    "recordame que cuando llegue a casa riegue las plantas" to "«riegue las plantas» llegues a casa",
    "recordame al llegar a casa regar las plantas" to "«regar las plantas» llegues a casa",
    "recordame al salir del trabajo comprar pan" to "«comprar pan» salgas del trabajo",
    "recordame cada vez que salga de casa llevar las llaves" to "«llevar las llaves» salgas de casa siempre",
    "recordame cuando llegue a casa y me conecte al wifi bajar las fotos" to "«bajar las fotos» llegues a casa y te conectes al wifi",
    "avisame cuando llegue a casa que riegue las plantas" to "«riegue las plantas» llegues a casa",
    // An unknown condition gets the examples, never another place's reminder.
    "recordame cuando llegue a casa mamá" to "examples",
    "recordame cuando llegue Juan sacar la torta" to "examples",
    "recordame cuando llegue a casa de Juan darle el libro" to "examples",
    "recordame cuando llueva entrar la ropa" to "examples",
    // Unchanged.
    "recordame regar las plantas cuando llegue a casa" to "«regar las plantas» llegues a casa",
    "cuando llegue a casa recordame regar las plantas" to "«regar las plantas» llegues a casa",
    "avisame cuando la batería baje del 20" to "«La batería bajó del 20 %» la batería baje del 20 %",
    "avisame cuando salga una versión nueva" to "examples",
    "recordame al mediodía comer" to "none",
    "apagá el wifi cuando llegue a casa" to "none",
  )

  @Test fun `4 an order that waits for a condition is still refused`() {
    val refusal = RequestSafetyPolicy.refusal("apagá el wifi cuando llegue a casa")
    assertEquals(RejectionReason.BLOCKING_CONDITION, refusal?.reason)
  }

  private fun note(text: String): String = when (val command = NotesCommandParser.parse(text)) {
    is NotesCommand.Add -> "add ${command.list?.let(NotesLists::displayOf) ?: "-"} ${command.items}"
    is NotesCommand.AddNote -> "note «${command.text}»"
    else -> command.toString()
  }

  private fun notes(vararg cases: Pair<String, String>) =
    assertEquals(cases.joinToString("\n") { "${it.first} → ${it.second}" }, cases.joinToString("\n") { "${it.first} → ${note(it.first)}" })

  @Test fun `6 the list may be named first`() = notes(
    "anotá en la lista del súper tomate" to "add súper [tomate]",
    "anotá en mi lista de compras pan y leche" to "add súper [pan, leche]",
    "anotá en la lista de la ferretería tornillos largos" to "add ferreteria [tornillos largos]",
    "anotá en la lista de regalos: libro para Ana" to "add regalos [libro para Ana]",
    // Unchanged.
    "anotá tomate en la lista del súper" to "add súper [tomate]",
    "anotá pan" to "add - [pan]",
    "anotá llamar al contador" to "note «llamar al contador»",
    "Anotá idea: el tipo vuelve y pone la radio" to "note «idea: el tipo vuelve y pone la radio»",
  )

  // ---- Point 1: what reads or copies an event keeps its repetition ----------------------------------------

  private val weekly = (PhoneCommandParser(::now).parse("agendá clase todos los martes a las 18") as PhoneRoute.Local).command as PhoneCommand.CalendarEvent

  @Test fun `1 the preview and the calendar say the repetition`() {
    val previous = TimeZone.getDefault()
    TimeZone.setDefault(zone)
    try {
      assertEquals("Calendario: clase · los martes a las 18:00 · empieza el mar 29/12 · 60 min", PhoneCommandCodec.summary(weekly))
      assertEquals("clase · los martes a las 18:00", CompoundChainPolicy.label(weekly))
    } finally { TimeZone.setDefault(previous) }
    fun rule(event: PhoneCommand.CalendarEvent) = NativeIntentSpec.forCommand(event)!!.stringExtras["rrule"]
    assertEquals("FREQ=WEEKLY;BYDAY=TU", rule(weekly))
    assertEquals("FREQ=WEEKLY;BYDAY=MO,WE,SU", rule(weekly.copy(days = listOf(1, 4, 2))))
    assertEquals(null, rule(weekly.copy(days = emptyList())))
  }

  @Test fun `1 what is stored keeps it and what was stored before is still read`() {
    assertEquals(weekly, PhoneCommandCodec.decode(PhoneCommandCodec.encode(weekly)))
    val old = org.json.JSONObject("""{"type":"calendar","title":"clase","beginMillis":1000,"endMillis":2000}""")
    val single = PhoneCommand.CalendarEvent("clase", 1000, 2000)
    assertEquals(single, PhoneCommandCodec.decode(old))
    assertEquals(old.keys().asSequence().toSet(), PhoneCommandCodec.encode(single).keys().asSequence().toSet())
    assertTrue(runCatching { PhoneCommandCodec.decode(PhoneCommandCodec.encode(weekly).put("days", org.json.JSONArray(listOf(8)))) }.isFailure)
  }

  @Test fun `1 the guard refuses an event that lost gained or changed it`() {
    fun ok(text: String, command: PhoneCommand) = SemanticCommandGuard.check(text, listOf(command), now()) == SemanticCommandGuard.Verdict.Accepted
    val said = "agendá clase todos los martes a las 18"
    assertTrue(ok(said, weekly))
    assertFalse(ok(said, weekly.copy(days = emptyList())))
    assertFalse(ok(said, weekly.copy(days = listOf(3, 5))))
    assertFalse(ok("agendá clase el martes a las 18", weekly))
    assertFalse(ok("agendá clase el martes a las 18 cada dos semanas", weekly.copy(days = emptyList())))
  }

  @Test fun `1 editing correcting and repeating keep it`() {
    val fields = CommandEditor.fields(weekly, zone).associate { it.key to it.value }
    assertEquals(weekly, (CommandEditor.apply(weekly, fields, zone) as CommandEditor.Edit.Ok).command)
    assertTrue(CommandEditor.apply(weekly, fields + ("date" to "2026-12-30"), zone) is CommandEditor.Edit.Invalid)
    val later = (CommandEditor.apply(weekly, fields + ("date" to "2027-01-05"), zone) as CommandEditor.Edit.Ok).command as PhoneCommand.CalendarEvent
    assertEquals("2027-01-05 18:00" to listOf(3), moment(later.beginMillis) to later.days)

    val correction = ActionCorrectionParser(::now)
    val hour = correction.parse("no, a las 19", weekly, 0, zone)!!.command as PhoneCommand.CalendarEvent
    assertEquals("2026-12-29 19:00" to listOf(3), moment(hour.beginMillis) to hour.days)
    val days = correction.parse("no, los jueves", weekly, 0, zone)!!.command as PhoneCommand.CalendarEvent
    assertEquals("2026-12-24 18:00" to listOf(5), moment(days.beginMillis) to days.days)
    assertEquals(null, correction.parse("no, el viernes", weekly, 0, zone))

    val past = weekly.copy(beginMillis = weekly.beginMillis - 28 * 86_400_000L, endMillis = weekly.endMillis - 28 * 86_400_000L)
    assertEquals(weekly, (PanelHistoryPolicy.replay(past, now().timeInMillis, zone) as PanelHistoryPolicy.Replay.Review).command)
    assertTrue(PanelHistoryPolicy.replay(past.copy(days = emptyList()), now().timeInMillis, zone) is PanelHistoryPolicy.Replay.Stale)
  }

  @Test fun `1 a draft keeps it`() {
    val draft = DraftPlan.fromCommands(listOf(weekly), now()).steps.single()
    assertEquals(weekly, draft.complete(now()))
    val asked = CommandDraft("s1", org.json.JSONObject("""{"type":"calendar","title":"clase","days":[3,5]}"""))
    assertEquals(setOf("time"), asked.missing())
  }

  // ---- The conversation: what the panel shows, in one or several turns --------------------------------------

  private fun talk(vararg said: String): String {
    val session = ConversationSession(::now)
    return when (val last = said.map { session.accept(it) }.last()) {
      is ConversationResult.Plan -> last.commands.joinToString(" + ") { shown(it) }
      is ConversationResult.Prompt -> "ask"
      is ConversationResult.Semantic -> "model"
      else -> "pass"
    }
  }

  private fun talks(vararg cases: Pair<List<String>, String>) =
    assertEquals(cases.joinToString("\n") { "${it.first} → ${it.second}" }, cases.joinToString("\n") { "${it.first} → ${talk(*it.first.toTypedArray())}" })

  @Test fun `1 and 2 said in several turns`() = talks(
    listOf("agendá clase todos los martes a las 18") to "event «clase» 2026-12-29 18:00 60 days [3]",
    listOf("agendá clase lunes, miércoles y viernes a las 18") to "event «clase» 2026-12-23 18:00 60 days [2,4,6]",
    listOf("agendá clase todos los martes a las 18", "mejor a las 19") to "event «clase» 2026-12-29 19:00 60 days [3]",
    listOf("agendá clase de lunes a viernes a las 18", "mejor a las 20") to "event «clase» 2026-12-22 20:00 60 days [2,3,4,5,6]",
    listOf("agendá clase los martes", "a las 18") to "event «clase» 2026-12-29 18:00 60 days [3]",
    listOf("agendá clase los martes a las 6", "de la tarde") to "event «clase» 2026-12-29 18:00 60 days [3]",
    listOf("agendá clase todos los martes a las 18", "mejor los jueves") to "event «clase» 2026-12-24 18:00 60 days [5]",
    // A single date never takes the repetition away in silence.
    listOf("agendá clase todos los martes a las 18", "mejor el viernes") to "ask",
    listOf("agendá clase todos los martes a las 18 hasta marzo") to "ask",
    listOf("agendá clase cada dos semanas a las 18") to "ask",
    listOf("agendá reunión todos los meses") to "ask",
    listOf("agendá reunión mañana a las 17 todos los lunes") to "ask",
    listOf("programá apagar el wifi todos los días a las 23") to "pass",
    listOf("agendá clase de los martes el 5/1 a las 18") to "event «clase de los martes» 2027-01-05 18:00 60",
    listOf("agendá reunión de los lunes a las 18") to "event «reunión» 2026-12-28 18:00 60 days [2]",
    listOf("agendá reunión este viernes a las 15 con Juan") to "event «reunión con Juan» 2026-12-25 15:00 60",
    listOf("agendá examen el martes 29 de diciembre", "a las 15") to "event «examen» 2026-12-29 15:00 60",
    listOf("agendá examen el lunes 29 de diciembre a las 15") to "ask",
  )

  @Test fun `2 a weekday that is not that date is asked`() {
    val route = PhoneCommandParser(::now).parse("agendá examen el lunes 29 de diciembre a las 15") as PhoneRoute.Clarify
    assertEquals("El 29/12/2026 es martes, no lunes. ¿Qué día es?", route.prompt)
  }

  @Test fun `3 every significant word in any order`() {
    fun found(asked: String, title: String) = CalendarTitles.matches(title, asked)
    assertTrue(found("clase de juliana", "Clase con Juliana"))
    assertTrue(found("clase de juliana", "Juliana: clase de español"))
    assertTrue(found("reunión", "Reunión de equipo"))
    assertFalse("every word is needed", found("clase de juliana", "Clase con Pedro"))
    assertFalse("whole words", found("ana", "Clase con Juliana"))
    assertFalse("only joining words", found("de la", "Cumpleaños de la abuela Ana con el tío".replace("de la", "de su")))
    assertTrue(CalendarTitles.literal("Clase de Juliana", "clase de juliana"))
    assertFalse(CalendarTitles.literal("Clase con Juliana", "clase de juliana"))
  }

  // ---- Point 6: a note and a reminder in one request ----------------------------------------------------------

  private fun both(text: String): String = when (val request = NoteWithReminder.parse(text, ::now)) {
    null -> "none"
    is NoteWithReminder.Unclear -> "unclear"
    is NoteWithReminder.WithTimer -> "${request.note} + timer ${request.timer.seconds} «${request.timer.label}»"
    is NoteWithReminder.Both -> (request.note as? NotesCommand.Add)?.items.toString() + " + " + when (val draft = request.reminder) {
      is TimeReminderDraft -> "«${draft.text}» ${draft.date} ${draft.time.canonical()}"
      is UserReminderDraft -> "«${draft.text}» ${UserReminderParser.describe(draft.conditions)}"
      else -> draft.toString()
    }
  }

  @Test fun `6 a note and its reminder`() {
    val cases = listOf(
      "Anotá pan y recordame mañana a las 9 de la mañana comprarlo" to "[pan] + «comprarlo» 2026-12-23 09:00",
      "anotá pan y leche y recordame cuando llegue a casa guardarlos" to "[pan, leche] + «guardarlos» llegues a casa",
      "anotá pan, recordame mañana a las 18 comprarlo" to "[pan] + «comprarlo» 2026-12-23 18:00",
      "anotá pan y recordame mañana a las 9 comprarlo" to "unclear",
      "anotá pan y recordame cuando llueva comprarlo" to "unclear",
      "anotá pan y recordame" to "unclear",
      "Anotá idea: el tipo vuelve y pone la radio" to "none",
      "Anotá idea: comprar pan y recordame mañana a las 9 de la mañana" to "none",
      "anotá \"pan y recordame mañana\"" to "none",
      "anotá pan y leche" to "none",
    )
    assertEquals(cases.joinToString("\n") { "${it.first} → ${it.second}" }, cases.joinToString("\n") { "${it.first} → ${both(it.first)}" })
  }

  // ---- Point 7: «X es Y» ------------------------------------------------------------------------------------------

  @Test fun `7 a remark is a nickname only with a contact's name`() {
    for (text in listOf("la reunión es larga", "el examen es difícil", "mi clase es a las 10", "la Colo es Carolina")) {
      val order = ContactMemory.parseNickname(text)
      assertTrue(text, order == null || order.statement)
    }
    // Family words and «guardá…» are orders, as before.
    for (text in listOf("mamá es María López", "guardá a la Colo como Carolina")) assertEquals(text, false, ContactMemory.parseNickname(text)?.statement)
    assertTrue(ContactMemory.names("carolina", "Carolina Gómez"))
    assertTrue(ContactMemory.names("María López", "Lopez, Maria"))
    assertFalse(ContactMemory.names("larga", "Juan Largacha"))
    assertFalse(ContactMemory.names("difícil", "Ana"))
  }
}
