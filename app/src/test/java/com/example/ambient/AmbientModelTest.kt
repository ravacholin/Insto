package com.example.ambient

import com.example.phone.HabitSuggestions
import com.example.phone.MediaApp
import com.example.phone.MediaOp
import com.example.phone.ModeKind
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PanelHistoryPolicy
import com.example.phone.PhoneCommand
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Insto Ambient (1.47.0): learning, decay, negative evidence, the feedback loop and the rules. JVM only, fixed clock. */
class AmbientModelTest {
  private val zone = TimeZone.getTimeZone("UTC")
  /** December 2026: the 7th is a Monday. */
  private fun at(day: Int, hour: Int, minute: Int = 0) =
    Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, day, hour, minute) }.timeInMillis
  private fun now(at: Long, vararg tags: Tag) = Circumstances(at, zone, tags.toSet())
  private val spotify = "cmd:spotify"

  private fun learn(days: List<Int>, hour: Int, tags: Set<Tag>, key: String = spotify,
    origin: AmbientModel.Origin = AmbientModel.Origin.SPONTANEOUS, start: AmbientModel.State = AmbientModel.State()) =
    days.fold(start) { s, d -> AmbientModel.observe(s, key, at(d, hour), tags, origin) }

  @Test fun `two days with the same headphones qualify, the clock alone needs three`() {
    val withHeadphones = learn(listOf(2, 3), 8, setOf(Tag.HEADPHONES))
    val score = AmbientModel.score(withHeadphones, spotify, now(at(7, 8, 10), Tag.HEADPHONES))
    assertNotNull(score)
    assertEquals(setOf(Tag.HEADPHONES), score!!.tags)
    assertTrue(score.reason, score.reason.contains("con auriculares"))
    // Without headphones now, two days are not enough.
    assertNull(AmbientModel.score(withHeadphones, spotify, now(at(7, 8, 10))))
    val clockOnly = learn(listOf(2, 3), 8, emptySet())
    assertNull(AmbientModel.score(clockOnly, spotify, now(at(7, 8, 10))))
    assertNotNull(AmbientModel.score(learn(listOf(1, 2, 3), 8, emptySet()), spotify, now(at(7, 8, 10))))
  }

  @Test fun `another hour or the weekend weigh less`() {
    val state = learn(listOf(1, 2, 3, 4), 8, emptySet())
    assertNull(AmbientModel.score(state, spotify, now(at(7, 12))))
    // Sunday the 6th: weekday evidence weighs 0.15.
    assertNull(AmbientModel.score(state, spotify, now(at(6, 8))))
  }

  @Test fun `old evidence fades so a changed routine is forgotten`() {
    val old = learn(listOf(1, 2, 3, 4), 8, emptySet())
    // Two months later, nothing of it qualifies.
    val later = Calendar.getInstance(zone).apply { timeInMillis = at(7, 8); add(Calendar.DAY_OF_MONTH, 56) }.timeInMillis
    assertNull(AmbientModel.score(old, spotify, now(later)))
  }

  @Test fun `actions run from a suggestion are never evidence`() {
    val suggested = learn(listOf(1, 2, 3, 4), 8, emptySet(), origin = AmbientModel.Origin.SUGGESTED)
    assertNull(AmbientModel.score(suggested, spotify, now(at(7, 8))))
    // Acceptances alone do not qualify either.
    val accepted = (1..4).fold(AmbientModel.State()) { s, d -> AmbientModel.accept(s, spotify, at(d, 8)) }
    assertNull(AmbientModel.score(accepted, spotify, now(at(7, 8))))
  }

  @Test fun `recurrent dismissals hide it, a snooze hides it for hours`() {
    val state = learn(listOf(1, 2, 3, 4), 8, emptySet())
    assertNotNull(AmbientModel.score(state, spotify, now(at(7, 8))))
    val snoozed = AmbientModel.dismiss(state, spotify, at(7, 7, 50))
    assertTrue(AmbientModel.suppressed(snoozed, spotify, at(7, 8)))
    assertFalse(AmbientModel.suppressed(snoozed, spotify, at(8, 8)))
    val dismissed = listOf(4, 5, 6).fold(state) { s, d -> AmbientModel.dismiss(s, spotify, at(d, 8), snooze = false) }
    assertTrue(AmbientModel.suppressed(dismissed, spotify, at(7, 8)))
    assertNull(AmbientModel.score(dismissed, spotify, now(at(7, 8))))
  }

  @Test fun `ignored suggestions lower the relevance`() {
    val state = learn(listOf(1, 2, 3, 4), 8, emptySet())
    val before = AmbientModel.score(state, spotify, now(at(7, 8)))!!.relevance
    val ignored = AmbientModel.ignore(state, listOf(spotify), at(7, 7))
    assertTrue(AmbientModel.score(ignored, spotify, now(at(7, 8)))!!.relevance < before)
  }

  @Test fun `storage is bounded and survives a round trip, a damaged file starts over`() {
    var state = AmbientModel.State()
    repeat(AmbientModel.MAX_KEYS + 20) { i -> state = AmbientModel.observe(state, "timer:$i", at(1, 8) + i, setOf(Tag.HOME), AmbientModel.Origin.SPONTANEOUS) }
    assertEquals(AmbientModel.MAX_KEYS, state.size)
    repeat(AmbientModel.MAX_OBSERVATIONS + 10) { i -> state = AmbientModel.observe(state, "timer:1", at(2, 8) + i, emptySet(), AmbientModel.Origin.SPONTANEOUS) }
    assertTrue(state.keys["timer:1"]!!.observations.size <= AmbientModel.MAX_OBSERVATIONS)
    val decoded = AmbientModel.decode(AmbientModel.encode(state))
    assertEquals(state, decoded)
    assertEquals(AmbientModel.State(), AmbientModel.decode("{nope"))
    // Free text is never a key.
    assertEquals(state, AmbientModel.observe(state, "Llamar a Ana", at(3, 8), emptySet(), AmbientModel.Origin.SPONTANEOUS))
    assertFalse(AmbientModel.encode(state).contains("Ana"))
  }

  @Test fun `events are read by kind only`() {
    assertEquals(Tag.CLASS, AmbientRules.eventTag("Clase de español B1"))
    assertEquals(Tag.MEETING, AmbientRules.eventTag("Reunión con dirección"))
    assertEquals(Tag.EVENT, AmbientRules.eventTag("Cumpleaños"))
  }

  // ------------------------------------------------------------------ with HabitSuggestions

  private var n = 0
  private fun entry(command: PhoneCommand, at: Long) =
    PanelHistory.Entry("e${n++}", command, PanelHistoryPolicy.name(command), at, OutcomeVerdict.VERIFIED)
  private fun habitsNow(at: Long, tags: Set<Tag> = emptySet(), state: AmbientModel.State = AmbientModel.State(),
    event: HabitSuggestions.Event? = null, lastMedia: Boolean = false, quiet: Boolean = true, modes: Set<ModeKind> = emptySet()) =
    HabitSuggestions.Now(at, zone, null, modes, event, emptySet(), emptySet(), Circumstances(at, zone, tags), state, lastMedia, quiet)

  @Test fun `a class soon suggests silence, a meeting no molestar, without history`() {
    val clase = HabitSuggestions.suggest(emptyList(), habitsNow(at(7, 9, 40), event = HabitSuggestions.Event("Clase B1", at(7, 10), at(7, 12))))
    assertEquals(listOf("event.silent"), clase.map { it.key })
    assertEquals("Silenciar hasta las 12:00", clase.single().label)
    val meeting = HabitSuggestions.suggest(emptyList(), habitsNow(at(7, 9, 40), event = HabitSuggestions.Event("Reunión", at(7, 10), at(7, 11))))
    assertEquals(listOf("event.dnd"), meeting.map { it.key })
    // Without the policy access, neither.
    assertTrue(HabitSuggestions.suggest(emptyList(), habitsNow(at(7, 9, 40), quiet = false,
      event = HabitSuggestions.Event("Reunión", at(7, 10), at(7, 11)))).isEmpty())
  }

  @Test fun `headphones suggest the app used with them, else resuming, never while music plays`() {
    val open = PhoneCommand.OpenApp("Spotify", MediaApp.SPOTIFY.packageName)
    val key = HabitSuggestions.key(open)
    val entries = listOf(2, 3).map { entry(open, at(it, 8)) }
    val learned = learn(listOf(2, 3), 8, setOf(Tag.HEADPHONES), key = key)
    val chips = HabitSuggestions.suggest(entries, habitsNow(at(7, 8, 5), setOf(Tag.HEADPHONES), learned, lastMedia = true))
    // One media chip: the learned app, not «Seguir escuchando» as well.
    assertEquals(listOf(key), chips.map { it.key })
    assertTrue(chips.single().reason!!.contains("auriculares"))
    val cold = HabitSuggestions.suggest(emptyList(), habitsNow(at(7, 8, 5), setOf(Tag.HEADPHONES), lastMedia = true))
    assertEquals(PhoneCommand.Media(MediaOp.RESUME_LAST), cold.single().command)
    assertTrue(HabitSuggestions.suggest(emptyList(), habitsNow(at(7, 8, 5), setOf(Tag.HEADPHONES, Tag.MEDIA), lastMedia = true)).isEmpty())
  }

  @Test fun `the journal no longer counts actions run from their suggestion`() {
    val timer = PhoneCommand.Timer(600)
    val key = HabitSuggestions.key(timer)
    val days = listOf(1, 2, 3, 4)
    val entries = days.map { entry(timer, at(it, 7, 1)) }
    assertEquals(listOf(key), HabitSuggestions.suggest(entries, habitsNow(at(7, 7, 10))).map { it.key })
    val accepted = days.fold(AmbientModel.State()) { s, d -> AmbientModel.accept(s, key, at(d, 7)) }
    assertTrue(HabitSuggestions.suggest(entries, habitsNow(at(7, 7, 10), state = accepted)).isEmpty())
  }

  @Test fun `at most three, no family twice, and a tap is checked again`() {
    val event = HabitSuggestions.Event("Reunión", at(7, 7, 50), at(7, 9))
    val entries = listOf(PhoneCommand.TemporaryMode(ModeKind.SILENT, 3600), PhoneCommand.Timer(600), PhoneCommand.Torch(true),
      PhoneCommand.Timer(300)).flatMap { c -> listOf(1, 2, 3, 4).map { entry(c, at(it, 7, 20)) } }
    val chips = HabitSuggestions.suggest(entries, habitsNow(at(7, 7, 30), event = event))
    assertEquals(3, chips.size)
    assertEquals("event.dnd", chips.first().key)
    assertFalse(chips.any { it.key.startsWith("mode:silent") })
    val dnd = chips.first()
    assertTrue(HabitSuggestions.stillValid(dnd, habitsNow(at(7, 7, 35))))
    assertFalse(HabitSuggestions.stillValid(dnd, habitsNow(at(7, 7, 35), modes = setOf(ModeKind.DND))))
    // After the event ended, its deadline passed.
    assertFalse(HabitSuggestions.stillValid(dnd, habitsNow(at(7, 9, 5))))
  }

  @Test fun `a snoozed rule chip stays hidden`() {
    val snoozed = AmbientModel.dismiss(AmbientModel.State(), "event.dnd", at(7, 9, 30))
    assertTrue(HabitSuggestions.suggest(emptyList(), habitsNow(at(7, 9, 40), state = snoozed,
      event = HabitSuggestions.Event("Reunión", at(7, 10), at(7, 11)))).isEmpty())
  }

  @Test fun `the health center shows aggregate effectiveness only`() {
    val day = com.example.phone.LocalCounterDays.Day("2026-12-07", mapOf(com.example.phone.LocalCounters.Key.HABIT_SHOWN to 10L,
      com.example.phone.LocalCounters.Key.AMBIENT_ACCEPTED to 3L, com.example.phone.LocalCounters.Key.AMBIENT_SNOOZED to 1L,
      com.example.phone.LocalCounters.Key.AMBIENT_BLOCKED to 1L, com.example.phone.LocalCounters.Key.CONTEXT_AI to 1L,
      com.example.phone.LocalCounters.Key.CONTEXT_AI_REUSED to 1L))
    assertEquals(listOf("Sugerencias: 30 % aceptadas, 20 % descartadas", "Lecturas con IA reutilizadas: 50 %"),
      com.example.phone.LocalCounterDays.effectiveness(day))
  }
}
