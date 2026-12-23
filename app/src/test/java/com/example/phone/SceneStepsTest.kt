package com.example.phone

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.98.0: a scene whose process dies before or after each kind of step, over a fake phone. JVM only. */
class SceneStepsTest {
  private class Killed : Error()
  private enum class Cut { BEFORE, HALFWAY, AFTER }

  /** The phone outlives the process; [saved] is the lease on disk, as text. */
  private class Phone : ScenePhone {
    var state = SceneState(interruptionFilter = 1, ringerMode = 2, brightness = 90, brightnessMode = 1, playing = "com.musica")
    var paused: String? = null
    val done = ArrayList<SceneStep>()
    var saved: String? = null
    var cut: Pair<SceneStep, Cut>? = null
    var refuses: SceneStep? = null

    override fun current() = state
    override fun problem(step: SceneStep): String? = null
    override fun target(step: SceneStep) = when (step) {
      is SceneStep.Dnd -> SceneState(interruptionFilter = 2)
      is SceneStep.Ringer -> SceneState(ringerMode = 1)
      is SceneStep.Brightness -> SceneState(brightness = step.percent, brightnessMode = 0)
      SceneStep.PauseMedia -> SceneState(playing = state.playing)
      else -> SceneState()
    }
    private fun dies(step: SceneStep, at: Cut) { if (cut == step to at) { cut = null; throw Killed() } }
    override fun perform(step: SceneStep, target: SceneState): String? {
      dies(step, Cut.BEFORE)
      if (step == refuses) return "no"
      if (step is SceneStep.Brightness) state = state.copy(brightnessMode = 0)
      dies(step, Cut.HALFWAY)
      if (step == SceneStep.PauseMedia) { paused = state.playing; state = state.copy(playing = null) } else state = state + target
      done += step
      dies(step, Cut.AFTER)
      return null
    }
    override fun setFilter(value: Int): Boolean { state = state.copy(interruptionFilter = value); return true }
    override fun setRinger(value: Int): Boolean { state = state.copy(ringerMode = value); return true }
    override fun setBrightness(value: Int?, mode: Int?): Boolean {
      state = state.copy(brightness = value ?: state.brightness, brightnessMode = mode ?: state.brightnessMode); return true
    }
    override fun play(app: String): Boolean { state = state.copy(playing = app); return true }
  }

  private val restorable = listOf(SceneStep.Dnd(true), SceneStep.Ringer(RingerChoice.VIBRATE), SceneStep.Brightness(20), SceneStep.PauseMedia)
  private val once = listOf(SceneStep.Timer(60), SceneStep.WhatsApp("Ana", "1", "voy"), SceneStep.Instinct("avisá"))
  private val all = restorable + once + SceneStep.OpenApp("Mapas", "com.mapas")

  private fun engine(phone: Phone) = SceneSteps(phone) { phone.saved = it.encode() }
  private fun lease(phone: Phone) = SceneLease.decode(phone.saved)!!

  /** «Modo clase»; again after a process that died, it goes on from what is on disk. */
  private fun call(phone: Phone, steps: List<SceneStep> = all): SceneLease {
    val base = phone.saved?.let { SceneLeases.settle(lease(phone), phone.current()) } ?: SceneLease("clase", 0, 0, phone.current())
    phone.saved = base.encode()
    return engine(phone).run(base, steps) { false }
  }

  private fun everyCut(steps: List<SceneStep>, check: (Phone, SceneStep, Cut) -> Unit) {
    for (step in steps) for (cut in Cut.entries) {
      val phone = Phone().apply { this.cut = step to cut }
      assertTrue(runCatching { call(phone) }.exceptionOrNull() is Killed)
      check(phone, step, cut)
    }
  }

  @Test fun `wherever the process dies, ending the scene leaves the phone as it was`() = everyCut(all) { phone, step, cut ->
    val before = Phone().state
    engine(phone).restore(lease(phone), byPerson = true)
    assertEquals("$step $cut", before, phone.state)
  }

  @Test fun `its time or its condition puts back the same, except the music`() = everyCut(all) { phone, step, cut ->
    val playing = phone.state.playing
    engine(phone).restore(lease(phone), byPerson = false)
    assertEquals("$step $cut", Phone().state.copy(playing = playing), phone.state)
  }

  @Test fun `what the person changed by hand in between is kept`() = everyCut(restorable) { phone, step, cut ->
    phone.state = SceneState(interruptionFilter = 3, ringerMode = 0, brightness = 55, brightnessMode = 0, playing = "com.otra")
    val byHand = phone.state
    engine(phone).restore(lease(phone), byPerson = true)
    assertEquals("$step $cut", byHand, phone.state)
  }

  @Test fun `calling it again finishes it, and it can still be undone`() = everyCut(restorable) { phone, step, cut ->
    val lease = call(phone)
    assertTrue("$step $cut", lease.steps.all { it.ok } && lease.steps.size == all.size)
    assertEquals(SceneState(), lease.trying)
    engine(phone).restore(lease(phone), byPerson = true)
    assertEquals("$step $cut", Phone().state, phone.state)
  }

  @Test fun `a timer or a message that may have been done is never done again, however many times it is called`() = everyCut(once) { phone, step, cut ->
    val sent = phone.done.count { it == step }
    val lease = call(phone); call(phone)
    assertEquals("$step $cut", sent, phone.done.count { it == step })
    val result = lease.steps.single { it.index == all.indexOf(step) }
    assertTrue(result.uncertain && !result.ok && result.error == SceneSteps.INTERRUPTED)
    assertTrue("the rest goes on", phone.done.containsAll(all - step))
  }

  @Test fun `each result is on disk before the next step`() {
    val phone = Phone().apply { cut = all.last() to Cut.BEFORE }
    runCatching { call(phone) }
    assertEquals(all.dropLast(1).map(SceneText::step), lease(phone).steps.filter { it.ok }.map { it.label })
  }

  @Test fun `a step that fails leaves no value to put back, and a message refused can be tried again`() {
    for (step in restorable) {
      val phone = Phone().apply { refuses = step }
      call(phone, listOf(step))
      assertEquals("$step", SceneState(), lease(phone).applied + lease(phone).trying)
      assertFalse(lease(phone).steps.single().ok)
    }
    val phone = Phone().apply { refuses = once[1] }
    call(phone, once)
    phone.refuses = null
    call(phone, once)
    assertEquals(once.toSet(), phone.done.toSet()); assertEquals(once.size, phone.done.size)
  }

  @Test fun `without its record a change is not made`() {
    val phone = Phone()
    val lease = SceneSteps(phone) { throw IOException("lleno") }.run(SceneLease("clase", 0, 0, phone.current()), restorable + once) { false }
    assertEquals(Phone().state, phone.state)
    assertTrue(phone.done.isEmpty() && lease.steps.all { it.error == SceneSteps.NOT_NOTED })
  }

  @Test fun `the brightness goes back only with the value and the mode the scene set`() {
    val before = SceneState(brightness = 90, brightnessMode = 1)
    val set = SceneState(brightness = 20, brightnessMode = 0)
    assertEquals(before, SceneRestore.brightness(before, set, set))
    assertEquals("moved by hand", null, SceneRestore.brightness(before, set, set.copy(brightness = 40)))
    assertEquals("automatic again by hand", null, SceneRestore.brightness(before, set, set.copy(brightnessMode = 1)))
  }
}
