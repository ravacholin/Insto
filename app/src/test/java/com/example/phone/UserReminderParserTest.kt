package com.example.phone

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Recordame … cuando …»: local, deterministic, and anything unclear is asked, never guessed. */
class UserReminderParserTest {
  private fun draft(text: String): UserReminderDraft {
    val result = UserReminderParser.parse(text)
    assertTrue("$text → $result", result is UserReminderRequest.Create)
    return (result as UserReminderRequest.Create).draft
  }

  @Test fun `the examples become reminders`() {
    draft("Recordame sacar la ropa cuando desbloquee el teléfono").let {
      assertEquals("sacar la ropa", it.text)
      assertEquals(listOf(ContextSignal.UNLOCK), it.conditions.map { c -> c.signal })
      assertFalse(it.repeat)
      assertEquals(UserReminderParser.DEFAULT_DAYS, it.days)
    }
    draft("avisame de llamar a Ana cuando me ponga los auriculares").let {
      assertEquals("llamar a Ana", it.text)
      assertEquals(ContextCondition(ContextSignal.HEADPHONES, true), it.conditions.single())
    }
    draft("recordame cerrar la ventana cuando enchufe el cargador").let { assertEquals(ContextSignal.CHARGING, it.conditions.single().signal) }
    draft("avisame cuando la batería baje del 20").let {
      assertEquals(ContextCondition(ContextSignal.BATTERY, true, 20), it.conditions.single())
      assertTrue("a text of its own", it.text.isNotBlank())
    }
    draft("recordame mandar el informe cuando termine la reunión").let {
      assertEquals(ContextCondition(ContextSignal.CALENDAR, false), it.conditions.single())
    }
  }

  @Test fun `the condition may come first`() {
    val inverse = draft("cuando me conecte al wifi recordame bajar las fotos")
    assertEquals("bajar las fotos", inverse.text)
    assertEquals(ContextCondition(ContextSignal.WIFI, true), inverse.conditions.single())
  }

  @Test fun `every time repeats, up to three conditions`() {
    assertTrue(draft("avisame cada vez que me saque los auriculares").repeat)
    val two = draft("recordame regar las plantas cuando desbloquee el teléfono y me conecte al wifi")
    assertEquals(listOf(ContextSignal.UNLOCK, ContextSignal.WIFI), two.conditions.map { it.signal })
    assertTrue(UserReminderParser.parse("recordame algo cuando desbloquee el teléfono y me conecte al wifi y enchufe el cargador " +
      "y me ponga los auriculares") is UserReminderRequest.Unclear)
  }

  @Test fun `how long it lasts`() {
    assertEquals(3, draft("recordame la ropa cuando desbloquee el teléfono durante 3 días").days)
    assertEquals(7, draft("recordame la ropa cuando desbloquee el teléfono por una semana").days)
    assertEquals(ContextRuleSpec.MAX_DAYS, draft("recordame la ropa cuando desbloquee el teléfono por un mes").days)
    assertTrue(UserReminderParser.parse("recordame la ropa cuando desbloquee el teléfono durante 90 días") is UserReminderRequest.Unclear)
    val spec = draft("recordame la ropa cuando desbloquee el teléfono durante 3 días").spec()!!
    assertEquals(3, spec.days)
  }

  @Test fun `unclear conditions are asked, never guessed`() {
    // 1.39.0: «cuando llegue a casa» is now a place reminder (PlaceRulesTest); a place Insto does not know stays unclear.
    assertTrue(UserReminderParser.parse("recordame la ropa cuando llegue a lo de mi abuela") is UserReminderRequest.Unclear)
    assertTrue(UserReminderParser.parse("avisame cuando sea el momento") is UserReminderRequest.Unclear)
  }

  @Test fun `negations and hypotheses are refused`() {
    assertTrue(UserReminderParser.parse("no me recuerdes la ropa cuando desbloquee el teléfono") is UserReminderRequest.Refused)
    assertTrue(UserReminderParser.parse("no me avises cuando me ponga los auriculares") is UserReminderRequest.Refused)
  }

  @Test fun `reminders at a time and other orders are not read here`() {
    assertNull(UserReminderParser.parse("recordame mañana a las 9 llamar a Ana"))
    assertNull(UserReminderParser.parse("recordame en 20 minutos sacar la pizza"))
    assertNull(UserReminderParser.parse("poné una alarma a las 7"))
  }

  @Test fun `listing and deleting`() {
    assertEquals(UserReminderRequest.List, UserReminderParser.parse("¿qué recordatorios tengo?"))
    assertEquals(UserReminderRequest.Delete("la ropa"), UserReminderParser.parse("borrá el recordatorio de la ropa"))
  }

  @Test fun `the confirmation says when it expires`() {
    val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
    val now = 1_796_475_600_000L // sáb 5/12/2026, 10:00 in Buenos Aires
    assertTrue(draft("recordame la ropa cuando desbloquee el teléfono").confirmation(now, zone).contains("12/12"))
  }

  @Test fun `a rule without origin is Instinct's`() {
    assertEquals(RuleOrigin.INSTINCT, RuleOrigin.of(null))
    assertEquals(RuleOrigin.INSTINCT, RuleOrigin.of("otra cosa"))
    assertEquals(RuleOrigin.USER, RuleOrigin.of("USER"))
  }

  @Test fun `the person's reminders have their own cap and ids`() {
    val spec = draft("recordame la ropa cuando desbloquee el teléfono").spec()!!
    val user = ContextRule(spec, Long.MAX_VALUE, origin = RuleOrigin.USER)
    val instinct = ContextRule(spec, Long.MAX_VALUE)
    assertNotEquals(user.id, instinct.id)
    assertTrue(user.id.startsWith(ContextRule.USER_PREFIX))

    val fullInstinct = List(ContextRuleSpec.MAX_RULES) { instinct.copy(spec = spec.copy(action = "avisarme i$it")) }
    assertTrue("Instinct's rules leave room for reminders", RuleOrigin.admits(fullInstinct, user))
    assertFalse(RuleOrigin.admits(fullInstinct, instinct.copy(spec = spec.copy(action = "avisarme otra"))))

    val fullUser = List(RuleOrigin.MAX_USER_RULES) { user.copy(spec = spec.copy(action = "avisarme u$it")) }
    assertFalse(RuleOrigin.admits(fullUser, user.copy(spec = spec.copy(action = "avisarme otra"))))
    assertTrue("reminders leave room for Instinct", RuleOrigin.admits(fullUser, instinct))
    val fulfilled = fullUser.mapIndexed { i, rule -> if (i == 0) rule.copy(completed = true) else rule }
    assertTrue("a fulfilled reminder frees its place", RuleOrigin.admits(fulfilled, user.copy(spec = spec.copy(action = "avisarme otra"))))
  }

  @Test fun `a reminder once is fulfilled after it fires`() {
    val spec = draft("recordame la ropa cuando desbloquee el teléfono").spec()!!
    val rule = ContextRule(spec, Long.MAX_VALUE, origin = RuleOrigin.USER, once = true)
    val fired = rule.evaluate(ContextSnapshot(unlock = true), 1_000, budget = true)
    assertTrue(fired.fire)
    assertTrue(fired.rule.completed)
    assertFalse("never again", fired.rule.evaluate(ContextSnapshot(unlock = true), 10_000_000, budget = true).fire)
    val every = ContextRule(spec, Long.MAX_VALUE, origin = RuleOrigin.USER).evaluate(ContextSnapshot(unlock = true), 1_000, budget = true)
    assertFalse(every.rule.completed)
  }
}
