package com.example.phone

/**
 * What a scene needs from the phone (1.98.0), so the tests can cut the process before and after each step.
 * [AndroidScenePhone] is the real one.
 */
internal interface ScenePhone {
  /** How the phone is now; null in what could not be read. */
  fun current(): SceneState
  /** Why Android would refuse [step]; null when it would not. Changes nothing. */
  fun problem(step: SceneStep): String?
  /** What [step] will leave in the parts of the phone a scene puts back; empty when it changes none. Changes nothing. */
  fun target(step: SceneStep): SceneState
  /** Does [step], whose [target] is already noted. Null when done; else why not. */
  fun perform(step: SceneStep, target: SceneState): String?

  // The way back: false when Android does not allow it now.
  fun setFilter(value: Int): Boolean
  fun setRinger(value: Int): Boolean
  /** Null: that part stays. */
  fun setBrightness(value: Int?, mode: Int?): Boolean
  fun play(app: String): Boolean
}

/**
 * Runs a scene's steps and puts them back, writing the lease around each one (1.98.0): before a change that is put back,
 * the value about to be set ([SceneLease.trying]); before a timer or a message, that it was started, so it is never done
 * twice; after every step, its result. Whatever the moment the process dies, the lease says what the scene may have
 * changed, and only what still has that value goes back ([SceneRestore]).
 */
internal class SceneSteps(private val phone: ScenePhone, private val save: (SceneLease) -> Unit) {
  fun run(base: SceneLease, steps: List<SceneStep>, refused: (SceneStep) -> Boolean): SceneLease {
    val pending = SceneLeases.pending(base, steps.size)
    var lease = base.copy(steps = base.steps.filter { it.index !in pending })
    steps.forEachIndexed { index, step ->
      if (index !in pending) return@forEachIndexed
      lease = if (refused(step)) lease.with(SceneStepResult(index, SceneText.step(step), false, "Ese paso pide tu confirmación."))
        else run(lease, index, step)
      // A record that could not be written keeps the one from before the step, which already says what it may have done.
      runCatching { save(lease) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    }
    return lease
  }

  private fun run(lease: SceneLease, index: Int, step: SceneStep): SceneLease {
    val label = SceneText.step(step)
    fun failed(error: String) = lease.with(SceneStepResult(index, label, false, error))
    return try {
      phone.problem(step)?.let { return failed(it) }
      val target = phone.target(step)
      val ahead = when {
        step is SceneStep.Timer || step.gated -> lease.with(SceneStepResult(index, label, false, INTERRUPTED, uncertain = true))
        target != SceneState() -> lease.copy(trying = target)
        else -> null
      }
      if (ahead != null && runCatching { save(ahead) }.isFailure) return failed(NOT_NOTED)
      phone.perform(step, target)?.let { return failed(it) }
      lease.copy(applied = lease.applied + target).with(SceneStepResult(index, label, true))
    } catch (_: SecurityException) {
      failed(if (step is SceneStep.Brightness) SceneRunner.WRITE_SETTINGS else SceneRunner.DND_ACCESS)
    } catch (_: Exception) {
      failed("Android no permitió ese paso.")
    }
  }

  /** Puts back what the scene changed and is still as it left it. What came back, in words. */
  fun restore(lease: SceneLease, byPerson: Boolean): List<String> {
    val back = ArrayList<String>()
    val before = lease.previous
    runCatching {
      val now = phone.current()
      SceneRestore.back(before.interruptionFilter, SceneLeases.settle(lease, now).applied.interruptionFilter, now.interruptionFilter)
        ?.let { if (phone.setFilter(it)) back += "No molestar" }
    }
    // Read again: No molestar changes what the ringer says.
    val now = runCatching { phone.current() }.getOrDefault(SceneState())
    val set = SceneLeases.settle(lease, now).applied
    runCatching { SceneRestore.back(before.ringerMode, set.ringerMode, now.ringerMode)?.let { if (phone.setRinger(it)) back += "el timbre" } }
    runCatching { SceneRestore.brightness(before, set, now)?.let { if (phone.setBrightness(it.brightness, it.brightnessMode)) back += "el brillo" } }
    // Something else plays now: the person chose it, and it goes on.
    if (now.playing == null) runCatching { if (SceneRestore.resumesMusic(before.playing, set.playing, byPerson) && phone.play(set.playing!!)) back += "la música" }
    return back
  }

  companion object {
    const val INTERRUPTED = "Insto se cerró en ese paso y no lo repite, por si ya estaba hecho. Fijate."
    const val NOT_NOTED = "No pude anotar cómo volver atrás, así que no hice ese paso."
  }
}
