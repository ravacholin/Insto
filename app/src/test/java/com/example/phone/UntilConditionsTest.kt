package com.example.phone

import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Hasta que…» (1.48.0): the grammar, the cap, «lo que llegue primero», the partial restore and crossing leases. */
class UntilConditionsTest {
  private val parser = PhoneCommandParser()
  private val now = 1_765_000_000_000L
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")

  @After fun reset() { SceneParser.entries = emptyList() }

  private fun local(text: String) = (parser.parse(text) as? PhoneRoute.Local)?.command

  @Test fun `the exact form with a known condition is read`() {
    val home = local("No molestar hasta que llegue a casa") as PhoneCommand.TemporaryMode
    assertEquals(ModeKind.DND, home.kind)
    assertEquals(UntilCondition(UntilKind.ARRIVE, "casa"), home.until)
    assertEquals(UntilRules.CAP_SECONDS, home.seconds)
    assertNull(home.deadlineMillis)
    val work = local("Silenciá el teléfono hasta que salga del trabajo") as PhoneCommand.TemporaryMode
    assertEquals(UntilCondition(UntilKind.LEAVE, "trabajo"), work.until)
    assertEquals(UntilCondition(UntilKind.EVENT_END), (local("no molestar hasta que termine la clase") as PhoneCommand.TemporaryMode).until)
    assertEquals(UntilCondition(UntilKind.HEADPHONES_OFF),
      (local("no molestar hasta que me saque los auriculares") as PhoneCommand.TemporaryMode).until)
  }

  @Test fun `a scene with a condition, by its name only`() {
    SceneParser.entries = listOf(SceneParser.Entry("clase", setOf("clase")), SceneParser.Entry("rodaje", setOf("rodaje")))
    assertEquals(PhoneCommand.Scene("clase", until = UntilCondition(UntilKind.HEADPHONES_OFF)),
      local("modo clase hasta que me saque los auriculares"))
    assertEquals(PhoneCommand.Scene("rodaje", until = UntilCondition(UntilKind.ARRIVE, "casa")), local("modo rodaje hasta que llegue a casa"))
  }

  @Test fun `any other condition is refused with examples, and nothing new is opened`() {
    val rain = parser.parse("no molestar hasta que llueva")
    assertTrue(rain is PhoneRoute.Unsupported)
    assertTrue((rain as PhoneRoute.Unsupported).message.contains("Por ejemplo"))
    assertTrue(parser.parse("no molestar hasta que me llame Juan") is PhoneRoute.Unsupported)
    assertTrue(parser.parse("no molestar hasta que termine de llover") is PhoneRoute.Unsupported)
    // Not a mode on the left: today's path, where «hasta que» stays refused.
    assertNotNull(RequestSafetyPolicy.refusal("abrí Spotify hasta que llegue a casa"))
    assertNotNull(RequestSafetyPolicy.refusal("prendé la linterna hasta que termine la clase"))
    assertFalse(local("abrí Spotify hasta que llegue a casa").let { it is PhoneCommand.TemporaryMode || it is PhoneCommand.Scene })
    // The exact form is the only one let through.
    assertNull(RequestSafetyPolicy.refusal("no molestar hasta que llegue a casa"))
  }

  @Test fun `negations and hypotheses still go through RequestSafetyPolicy`() {
    assertNotNull(RequestSafetyPolicy.refusal("no pongas no molestar hasta que llegue a casa"))
    assertNotNull(RequestSafetyPolicy.refusal("suponete que pongo no molestar hasta que llegue a casa"))
    assertNotNull(RequestSafetyPolicy.refusal("si llueve, no molestar hasta que llegue a casa"))
  }

  @Test fun `the semantic guard does not ask for a duration that was never said`() {
    val command = local("no molestar hasta que llegue a casa")!!
    assertEquals(SemanticCommandGuard.Verdict.Accepted,
      SemanticCommandGuard.check("no molestar hasta que llegue a casa", listOf(command), java.util.Calendar.getInstance(), grounded = true))
  }

  @Test fun `a saved routine joins a chain by its name`() {
    RoutineVoice.names = mapOf(RoutineDemonstration.key("modo cine") to "modo cine")
    try {
      val chain = kotlinx.coroutines.runBlocking {
        CompoundRequestParser.parse("modo cine y pausá la música", java.util.Calendar.getInstance()) { parser.parse(it) to false }
      }
      assertEquals(listOf(PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, "modo cine"), PhoneCommand.Media(MediaOp.PAUSE)), chain?.commands)
    } finally { RoutineVoice.names = emptyMap() }
  }

  @Test fun `Instinct cannot start a mode that ends on a condition`() {
    val check = InstinctProposalValidator.check("no molestar hasta que llegue a casa", parser)
    assertTrue(check is ProposalCheck.Invalid)
  }

  @Test fun `the cap is four hours, or the event's end plus fifteen minutes`() {
    assertEquals(now + 4 * 3_600_000L, UntilRules.capAt(UntilCondition(UntilKind.ARRIVE, "casa"), now))
    assertEquals(now + 4 * 3_600_000L, UntilRules.capAt(UntilCondition(UntilKind.HEADPHONES_OFF), now))
    val end = now + 50 * 60_000L
    assertEquals(end + 15 * 60_000L, UntilRules.capAt(UntilCondition(UntilKind.EVENT_END, event = "1", eventEnd = end), now))
  }

  @Test fun `whichever comes first ends it`() {
    val cap = now + 1000
    assertEquals(UntilRules.Ending.WAIT, UntilRules.decide(cap, now, met = false))
    assertEquals(UntilRules.Ending.WAIT, UntilRules.decide(cap, now, met = null))
    assertEquals(UntilRules.Ending.CONDITION, UntilRules.decide(cap, now, met = true))
    assertEquals(UntilRules.Ending.CAP, UntilRules.decide(cap, cap, met = false))
    // Unreadable condition (permission revoked, place deleted): only the cap.
    assertEquals(UntilRules.Ending.CAP, UntilRules.decide(cap, cap + 5, met = null))
    // Seen late: it counts as the condition only when it happened before the cap.
    assertEquals(UntilRules.Ending.CONDITION, UntilRules.decide(cap, cap + 5, met = true, conditionAt = cap - 10))
    assertEquals(UntilRules.Ending.CAP, UntilRules.decide(cap, cap + 5, met = true, conditionAt = cap + 1))
  }

  @Test fun `the condition reads the same state the reminders read`() {
    val home = UntilCondition(UntilKind.ARRIVE, "casa")
    assertEquals(true, UntilRules.met(home, now, null, mapOf(Place.HOME.code to true), null))
    assertEquals(false, UntilRules.met(home, now, null, mapOf(Place.HOME.code to false), null))
    assertNull(UntilRules.met(home, now, null, emptyMap(), null))
    val leave = UntilCondition(UntilKind.LEAVE, "trabajo")
    assertEquals(true, UntilRules.met(leave, now, null, mapOf(Place.WORK.code to false), null))
    val off = UntilCondition(UntilKind.HEADPHONES_OFF)
    assertEquals(true, UntilRules.met(off, now, null, null, headphones = false))
    assertEquals(false, UntilRules.met(off, now, null, null, headphones = true))
    val event = UntilCondition(UntilKind.EVENT_END, event = "1", eventEnd = now)
    assertEquals(true, UntilRules.met(event, now, eventEnd = now, null, null))
    assertNull(UntilRules.met(event, now, eventEnd = null, null, null))
  }

  @Test fun `already true at the start is refused`() {
    assertNotNull(UntilRules.startProblem(UntilCondition(UntilKind.ARRIVE, "casa"), present = true, headphones = null))
    assertNull(UntilRules.startProblem(UntilCondition(UntilKind.ARRIVE, "casa"), present = false, headphones = null))
    assertNotNull(UntilRules.startProblem(UntilCondition(UntilKind.LEAVE, "trabajo"), present = false, headphones = null))
    assertNotNull(UntilRules.startProblem(UntilCondition(UntilKind.HEADPHONES_OFF), present = null, headphones = false))
  }

  private fun row(key: String, begin: Long, end: Long, access: Int = SceneSuggestionRules.OWN_ACCESS_LEVEL, allDay: Boolean = false,
    declined: Boolean = false) = SceneSuggestionRules.CalendarRow(key, "Clase $key", begin, end, allDay, access, declined, canceled = false)

  @Test fun `the event is own, in progress or within ten minutes, with chips when two fit`() {
    val until = UntilCondition(UntilKind.EVENT_END)
    val inProgress = row("a", now - 600_000, now + 1_800_000)
    val soon = row("b", now + 9 * 60_000, now + 3_600_000)
    val later = row("c", now + 11 * 60_000, now + 3_600_000)
    val subscription = row("d", now - 60_000, now + 60_000, access = 200)
    val allDay = row("e", now - 60_000, now + 60_000, allDay = true)
    val declined = row("f", now - 60_000, now + 60_000, declined = true)
    assertEquals(UntilText.NO_EVENT, (UntilRules.bind(until, listOf(later, subscription, allDay, declined), now) as UntilRules.Binding.Rejected).message)
    val one = UntilRules.bind(until, listOf(inProgress, later), now) as UntilRules.Binding.Bound
    assertEquals(UntilCondition(UntilKind.EVENT_END, event = "a", eventEnd = inProgress.end), one.until)
    assertEquals(listOf("a", "b"), (UntilRules.bind(until, listOf(soon, inProgress), now) as UntilRules.Binding.Choose).rows.map { it.key })
    assertTrue(UntilRules.bind(until, null, now) is UntilRules.Binding.Rejected)
  }

  @Test fun `the next check is the earliest moment worth reading`() {
    val cap = now + 4 * 3_600_000L
    assertEquals(cap, UntilRules.nextCheck(cap, null, null, now))
    assertEquals(now + 60_000, UntilRules.nextCheck(cap, now + 60_000, null, now))
    assertEquals(now + 30_000, UntilRules.nextCheck(cap, now + 60_000, now + 30_000, now))
    assertEquals(cap, UntilRules.nextCheck(cap, now - 1, null, now))
  }

  @Test fun `only what is still as the mode left it goes back`() {
    // A temporary mode: an unchanged value is restored; a value changed by hand is kept.
    val lease = ModeLease("1", ModeKind.DND, original = 1, applied = 2, expiresAt = now + 1, owned = true,
      until = UntilCondition(UntilKind.ARRIVE, "casa"))
    assertEquals(TemporaryModePolicy.Expiry.RESTORE, TemporaryModePolicy.atExpiry(lease, current = 2))
    assertEquals(TemporaryModePolicy.Expiry.KEEP_MANUAL, TemporaryModePolicy.atExpiry(lease, current = 3))
    // A scene: per setting, only what still is what the scene set.
    assertEquals(1, SceneRestore.back(previous = 1, applied = 2, current = 2))
    assertNull(SceneRestore.back(previous = 1, applied = 2, current = 3))
  }

  @Test fun `crossing leases follow today's replacement and the condition goes with the old one`() {
    val home = UntilCondition(UntilKind.ARRIVE, "casa")
    val photo = { SceneState(interruptionFilter = 1) }
    val clase = SceneLeases.next(null, "clase", now, 0, home, photo)
    assertEquals(home, clase.until)
    assertEquals(now + UntilRules.CAP_MILLIS, clase.endsAt)
    // Another scene replaces it whole: new photo, no condition of the old one.
    val rodaje = SceneLeases.next(null, "rodaje", now + 1, 0, null, photo)
    assertNull(rodaje.until)
    assertEquals(0L, rodaje.endsAt)
    // The same scene again: retrying keeps its condition; a duration replaces it; a new condition too.
    assertEquals(home, SceneLeases.next(clase, "clase", now + 2, 0, null, photo).until)
    val timed = SceneLeases.next(clase, "clase", now + 2, 600, null, photo)
    assertNull(timed.until)
    assertEquals(now + 2 + 600_000, timed.endsAt)
    val off = UntilCondition(UntilKind.HEADPHONES_OFF)
    assertEquals(off, SceneLeases.next(clase, "clase", now + 2, 0, off, photo).until)
    // A temporary mode: another one is refused while one is on, so its condition stays with it.
    val mode = ModeLease("1", ModeKind.DND, 1, 2, now + 1, true, until = home)
    assertFalse(TemporaryModePolicy.admits(mode))
    assertTrue(TemporaryModePolicy.admits(null))
  }

  @Test fun `the condition travels in the command and the lease, strictly`() {
    val command = PhoneCommand.TemporaryMode(ModeKind.DND, UntilRules.CAP_SECONDS, until = UntilCondition(UntilKind.EVENT_END, event = "9", eventEnd = now))
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    val scene = PhoneCommand.Scene("clase", until = UntilCondition(UntilKind.LEAVE, "trabajo"))
    assertEquals(scene, PhoneCommandCodec.decode(PhoneCommandCodec.encode(scene)))
    assertTrue(runCatching { UntilCondition.of(org.json.JSONObject("""{"kind":"ARRIVE","place":"plaza"}""")) }.isFailure)
    assertNull(UntilCondition.read(org.json.JSONObject("""{"kind":"NOPE"}""")))
    val lease = SceneLease("clase", now, now + 10, until = scene.until)
    assertEquals(lease, SceneLease.decode(lease.encode()))
  }

  @Test fun `the card and the strip say the condition and the cap`() {
    val cap = now + UntilRules.CAP_MILLIS
    val home = UntilCondition(UntilKind.ARRIVE, "casa")
    val clock = UntilText.clock(cap, zone)
    assertEquals("No molestar hasta que llegues a casa (o 4 h como máximo, $clock).", UntilText.card("No molestar", home, cap, zone))
    assertEquals("No puedo ver cuándo llegás; termina $clock.", UntilText.blind(home, cap, zone))
  }
}
