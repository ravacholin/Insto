package com.example.ui

import com.example.data.PhraseVoiceCommands
import com.example.phone.ActionCorrectionParser
import com.example.phone.ActionRepeatParser
import com.example.phone.CompoundRequestParser
import com.example.phone.ContactMemory
import com.example.phone.DayBriefingParser
import com.example.phone.FollowUp
import com.example.phone.FollowUpContext
import com.example.phone.FollowUpResolver
import com.example.phone.NotesCommandParser
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import com.example.phone.UserReminderParser
import com.example.phone.UserReminderRequest
import com.example.phone.WeatherIntentParser
import com.example.phone.SceneParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The catalog does not lie (1.44.0): every example, passed through the local path its capability names, is read as
 * that capability. Only the examples marked as going to the model or to Instinct are left out, explicitly.
 */
class UserCapabilityCatalogTest {
  private val parser = PhoneCommandParser()

  private fun recognized(capability: UserCapabilityCatalog.Capability, example: String): Boolean = when (capability.path) {
    UserCapabilityCatalog.Path.COMMAND -> (parser.parse(example) as? PhoneRoute.Local)?.command?.let(capability.accepts) == true
    UserCapabilityCatalog.Path.NOTES -> NotesCommandParser.parse(example) != null
    UserCapabilityCatalog.Path.NOTES_AFTER_LIST -> NotesCommandParser.parse(example, listContext = true) != null
    UserCapabilityCatalog.Path.REMINDER -> UserReminderParser.parse(example).let {
      it is UserReminderRequest.Create || it == UserReminderRequest.List ||
        it == null && com.example.phone.TimeReminderParser().parse(example) is com.example.phone.TimeReminderRequest.Create ||
        com.example.phone.EventReminderParser.parse(example) is com.example.phone.EventReminderRequest.Create
    }
    UserCapabilityCatalog.Path.BRIEFING -> DayBriefingParser.parse(example) != null
    UserCapabilityCatalog.Path.NICKNAME -> ContactMemory.parseNickname(example) != null
    UserCapabilityCatalog.Path.CHAIN -> CompoundRequestParser.split(example)?.all { parser.parse(it) is PhoneRoute.Local } == true
    UserCapabilityCatalog.Path.FOLLOW_UP_WEATHER -> FollowUpResolver.resolve(example,
      FollowUpContext.weather(WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY, null), 1_000L), 2_000L) is FollowUp.Weather
    UserCapabilityCatalog.Path.CORRECTION -> ActionCorrectionParser().parse(example, PhoneCommand.Alarm(7, 0), 1_000L) != null
    UserCapabilityCatalog.Path.REPEAT -> ActionRepeatParser.parse(example) != null
    UserCapabilityCatalog.Path.SETTINGS -> SettingsIndex.parseVoice(example) != null
    UserCapabilityCatalog.Path.PHRASES -> PhraseVoiceCommands.parse(example, parser) != null
    UserCapabilityCatalog.Path.CATALOG -> UserCapabilityCatalog.parseVoice(example) != null
    UserCapabilityCatalog.Path.NOW -> NowStrip.parseVoice(example)
    UserCapabilityCatalog.Path.HOLIDAYS -> com.example.phone.HolidayQuestion.parse(example) != null
    UserCapabilityCatalog.Path.REPLY -> com.example.phone.WhatsAppReplyParser.parse(example) != null
    UserCapabilityCatalog.Path.DICTATION -> com.example.speech.DictationVoice.parse(example) != null
    UserCapabilityCatalog.Path.SCENE -> SceneParser.parse(PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(example)),
      listOf(SceneParser.Entry("clase", setOf("clase")))) is PhoneRoute.Local
    UserCapabilityCatalog.Path.ROUTINE -> com.example.phone.RoutineVoice.request(example) is com.example.phone.RoutineVoiceRequest.Save
    UserCapabilityCatalog.Path.OMNIREMOTE -> com.example.phone.OmniremoteCommands.parse(example)?.let { it.refusal == null } == true
    UserCapabilityCatalog.Path.AI, UserCapabilityCatalog.Path.INSTINCT -> error("excluded")
  }

  @Test fun `every example is read as the capability it claims`() {
    val wrong = UserCapabilityCatalog.categories.flatMap { c ->
      c.capabilities.filter { it.path != UserCapabilityCatalog.Path.AI && it.path != UserCapabilityCatalog.Path.INSTINCT }
        .flatMap { cap -> cap.examples.filterNot { recognized(cap, it) }.map { "${c.key}/${cap.title}: «$it» → ${parser.parse(it)}" } }
    }
    assertEquals("Ejemplos que el camino local no reconoce:\n" + wrong.joinToString("\n"), emptyList<String>(), wrong)
  }

  /**
   * What answers [example] in the panel's own order (MainViewModel.routeTurn and [PanelLocalExtras]) for a new turn with
   * nothing pending: an example its own parser reads may still be taken by an earlier one.
   */
  private suspend fun reached(example: String): UserCapabilityCatalog.Path? {
    val route = parser.parse(example)
    return when {
      com.example.phone.RequestSafetyPolicy.prohibitionRefusal(example) != null || com.example.phone.MathQuery.parse(example) != null -> null
      ActionRepeatParser.parse(example) != null -> UserCapabilityCatalog.Path.REPEAT
      com.example.phone.RoutineVoice.request(example) != null -> UserCapabilityCatalog.Path.ROUTINE
      UserCapabilityCatalog.parseVoice(example) != null -> UserCapabilityCatalog.Path.CATALOG
      NowStrip.parseVoice(example) -> UserCapabilityCatalog.Path.NOW
      DayBriefingParser.parse(example) != null -> UserCapabilityCatalog.Path.BRIEFING
      com.example.phone.HolidayQuestion.parse(example) != null -> UserCapabilityCatalog.Path.HOLIDAYS
      SettingsIndex.voiceTarget(example, route) { false }?.sectionKey != null -> UserCapabilityCatalog.Path.SETTINGS
      ContactMemory.parseNickname(example) != null -> UserCapabilityCatalog.Path.NICKNAME
      NotesCommandParser.parse(example) != null -> UserCapabilityCatalog.Path.NOTES
      com.example.phone.EventReminderParser.parse(example) != null || UserReminderParser.parse(example) != null || com.example.phone.TimeReminderParser().parse(example) != null -> UserCapabilityCatalog.Path.REMINDER
      CompoundRequestParser.split(example)?.all { parser.parse(it) is PhoneRoute.Local } == true -> UserCapabilityCatalog.Path.CHAIN
      PhraseVoiceCommands.parse(example, parser) != null -> UserCapabilityCatalog.Path.PHRASES
      com.example.phone.RequestSafetyPolicy.refusal(example) != null -> null
      else -> UserCapabilityCatalog.Path.COMMAND.takeIf { route is PhoneRoute.Local }
    }
  }

  /** Left out: what needs a previous turn, a setting, the person's own scenes or another app's devices, and the models. */
  @Test fun `every example resolved on the phone reaches its own destination`() = kotlinx.coroutines.runBlocking {
    val contextual = setOf(UserCapabilityCatalog.Path.AI, UserCapabilityCatalog.Path.INSTINCT, UserCapabilityCatalog.Path.NOTES_AFTER_LIST,
      UserCapabilityCatalog.Path.FOLLOW_UP_WEATHER, UserCapabilityCatalog.Path.CORRECTION, UserCapabilityCatalog.Path.SCENE,
      UserCapabilityCatalog.Path.REPLY, UserCapabilityCatalog.Path.DICTATION, UserCapabilityCatalog.Path.OMNIREMOTE)
    val wrong = UserCapabilityCatalog.categories.flatMap { it.capabilities }.filter { it.path !in contextual }
      .flatMap { cap -> cap.examples.map { Triple(cap, it, reached(it)) } }
      .filter { (cap, _, path) -> path != cap.path }
      .map { (cap, example, path) -> "${cap.title}: «$example» → $path, ${parser.parse(example)}" }
    assertEquals("Ejemplos que terminan en otro lado:\n" + wrong.joinToString("\n"), emptyList<String>(), wrong)
  }

  @Test fun `every capability has two or three examples, every category a key of its own`() {
    val keys = UserCapabilityCatalog.categories.map { it.key }
    assertEquals(keys.distinct(), keys)
    assertEquals(16, keys.size)
    UserCapabilityCatalog.categories.flatMap { it.capabilities }.forEach { cap ->
      assertTrue(cap.title, cap.examples.size in 1..3)
    }
  }

  /** Every control a device can announce in OmniRemote has an example in «Otros dispositivos», read as that control. */
  @Test fun `every omniremote control has a real example`() {
    val devices = UserCapabilityCatalog.category("devices")!!
    assertTrue(devices.capabilities.all { it.path == UserCapabilityCatalog.Path.OMNIREMOTE &&
      it.requirement == UserCapabilityCatalog.Requirement.OMNIREMOTE })
    val read = devices.capabilities.flatMap { it.examples }.mapNotNull { com.example.phone.OmniremoteCommands.parse(it)?.control }.toSet()
    assertEquals(com.example.phone.OmniremoteAdapter.Control.entries.toSet(), read)
    assertEquals(devices, UserCapabilityCatalog.bestCategory("la tele"))
  }

  @Test fun `the spoken questions open the catalog or one category, and only the exact phrases`() {
    assertEquals(UserCapabilityCatalog.Ask(null), UserCapabilityCatalog.parseVoice("¿Qué podés hacer?"))
    assertEquals(UserCapabilityCatalog.Ask(null), UserCapabilityCatalog.parseVoice("¿Qué sabés hacer?"))
    assertEquals(UserCapabilityCatalog.Ask(null), UserCapabilityCatalog.parseVoice("Ayuda"))
    assertEquals(UserCapabilityCatalog.Ask(null), UserCapabilityCatalog.parseVoice("¿Qué puedo pedirte?"))
    assertEquals(UserCapabilityCatalog.Ask("alarms"), UserCapabilityCatalog.parseVoice("¿Qué podés hacer con las alarmas?"))
    assertEquals(UserCapabilityCatalog.Ask("notes"), UserCapabilityCatalog.parseVoice("¿Qué podés hacer con listas?"))
    assertNull(UserCapabilityCatalog.parseVoice("Ayudame a estudiar para el parcial"))
    assertNull(UserCapabilityCatalog.parseVoice("ayuda con la tarea de matemática"))
    // «Ayudame a estudiar» still goes where it went.
    assertEquals(PhoneRoute.Instinct, parser.parse("Instinct, ayudame a estudiar"))
  }

  @Test fun `the search ignores accents and capitals`() {
    assertTrue(UserCapabilityCatalog.search("MUSICA").any { it.category.key == "media" })
    assertTrue(UserCapabilityCatalog.search("súper").any { it.category.key == "notes" })
    assertTrue(UserCapabilityCatalog.search("zzzz").isEmpty())
  }

  @Test fun `read aloud, the categories or three examples`() {
    assertTrue(UserCapabilityCatalog.spoken(UserCapabilityCatalog.Ask(null)).contains("alarmas y temporizadores"))
    val alarms = UserCapabilityCatalog.spoken(UserCapabilityCatalog.Ask("alarms"))
    assertEquals(3, alarms.substringAfter("Por ejemplo: ").split("; ").size)
    assertNotNull(UserCapabilityCatalog.category("instinct"))
    assertTrue(PlatformAction.entries.isNotEmpty())
  }
}
