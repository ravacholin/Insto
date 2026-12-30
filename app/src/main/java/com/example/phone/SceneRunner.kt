package com.example.phone

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The scene that is on now (1.45.0): what the phone was like before it ([previous], the «foto»), what the scene set
 * ([applied]), how each step went and when it ends. Written before the first step touches anything, so a crash or a
 * reboot never loses the way back. Pure.
 */
data class SceneLease(
  val name: String,
  val startedAt: Long,
  /** Wall-clock end; 0 when the scene has no duration. */
  val endsAt: Long = 0,
  val previous: SceneState = SceneState(),
  val applied: SceneState = SceneState(),
  val steps: List<SceneStepResult> = emptyList(),
  /** «Hasta que…» (1.48.0): the condition that ends it; then [endsAt] is its cap. It goes with the lease. */
  val until: UntilCondition? = null,
  /** 1.98.0: what the step being done is about to set; empty between steps ([SceneLeases.settle]). */
  val trying: SceneState = SceneState(),
) {
  val failed: List<SceneStepResult> get() = steps.filter { !it.ok }

  /** With [result] in the place of its step's earlier one, and that step over. */
  internal fun with(result: SceneStepResult): SceneLease =
    copy(steps = (steps.filter { it.index != result.index } + result).sortedBy { it.index }, trying = SceneState())

  fun encode(): String = JSONObject().put("name", name).put("startedAt", startedAt).put("endsAt", endsAt)
    .put("previous", previous.json()).put("applied", applied.json())
    .put("steps", JSONArray().apply { steps.forEach { put(it.json()) } }).apply {
      until?.let { put("until", it.json()) }
      if (trying != SceneState()) put("trying", trying.json())
    }.toString()

  companion object {
    fun decode(text: String?): SceneLease? = runCatching {
      val o = JSONObject(text!!)
      SceneLease(o.getString("name"), o.getLong("startedAt"), o.optLong("endsAt"),
        SceneState.of(o.optJSONObject("previous")), SceneState.of(o.optJSONObject("applied")),
        o.optJSONArray("steps")?.let { a -> (0 until a.length()).mapNotNull { SceneStepResult.of(a.optJSONObject(it)) } }.orEmpty(),
        UntilCondition.read(o.optJSONObject("until")), SceneState.of(o.optJSONObject("trying")))
    }.getOrNull()
  }
}

/** The parts of the phone a scene changes and puts back. Null: not read, or not touched. */
data class SceneState(
  val interruptionFilter: Int? = null,
  val ringerMode: Int? = null,
  val brightness: Int? = null,
  val brightnessMode: Int? = null,
  /** The app that was playing (before), or the one the scene paused (applied). */
  val playing: String? = null,
) {
  /** This with what [other] says on top. */
  internal operator fun plus(other: SceneState) = SceneState(other.interruptionFilter ?: interruptionFilter, other.ringerMode ?: ringerMode,
    other.brightness ?: brightness, other.brightnessMode ?: brightnessMode, other.playing ?: playing)

  fun json(): JSONObject = JSONObject().apply {
    interruptionFilter?.let { put("filter", it) }
    ringerMode?.let { put("ringer", it) }
    brightness?.let { put("brightness", it) }
    brightnessMode?.let { put("brightnessMode", it) }
    playing?.let { put("playing", it) }
  }

  companion object {
    fun of(o: JSONObject?): SceneState = if (o == null) SceneState() else SceneState(
      o.optInt("filter", -1).takeIf { it >= 0 }, o.optInt("ringer", -1).takeIf { it >= 0 },
      o.optInt("brightness", -1).takeIf { it >= 0 }, o.optInt("brightnessMode", -1).takeIf { it >= 0 },
      o.optString("playing").takeIf { it.isNotBlank() })
  }
}

/**
 * How one step went: [error] is the message whose fix the card offers ([com.example.ui.PanelErrors]). [uncertain]
 * (1.98.0): a timer or a message that was started and whose end is not known; it is never done again in this scene.
 */
data class SceneStepResult(val index: Int, val label: String, val ok: Boolean, val error: String? = null, val uncertain: Boolean = false) {
  fun json(): JSONObject = JSONObject().put("index", index).put("label", label).put("ok", ok).apply {
    error?.let { put("error", it) }
    if (uncertain) put("uncertain", true)
  }

  companion object {
    fun of(o: JSONObject?): SceneStepResult? = o?.let {
      runCatching { SceneStepResult(it.getInt("index"), it.getString("label"), it.getBoolean("ok"), it.optString("error").takeIf(String::isNotBlank),
        it.optBoolean("uncertain")) }.getOrNull()
    }
  }
}

/**
 * The lease a scene starts with (1.48.0), pure. Another scene that was on is replaced whole (the rule since 1.45.0): its
 * photo goes back first and its condition goes with it. The same scene again only retries what failed: it keeps its end
 * and condition, unless the new request says a duration (then no condition) or a condition of its own.
 */
object SceneLeases {
  fun next(current: SceneLease?, name: String, now: Long, seconds: Int, until: UntilCondition?, photo: () -> SceneState): SceneLease {
    val again = current != null && SceneParser.key(current.name) == SceneParser.key(name)
    val endsAt = when {
      until != null -> UntilRules.capAt(until, now)
      seconds > 0 -> now + seconds * 1000L
      again -> current!!.endsAt
      else -> 0L
    }
    val condition = when {
      until != null -> until
      again && seconds == 0 -> current!!.until
      else -> null
    }
    return if (again) current!!.copy(endsAt = endsAt, until = condition) else SceneLease(name, now, endsAt, photo(), until = condition)
  }

  /**
   * The steps to run now (1.95.0): all of a new scene; of the same one again, those that failed or that a dead process
   * never got to. A step already done never runs twice; nor does a timer or a message that may have been done (1.98.0).
   */
  fun pending(lease: SceneLease, steps: Int): Set<Int> =
    (0 until steps).toSet() - lease.steps.filter { it.ok || it.uncertain }.map { it.index }.toSet()

  /**
   * After a process that died in the middle of a step (1.98.0): what [now] shows that step did set becomes [SceneLease.applied];
   * the rest never happened, or the person changed it since, and is dropped.
   */
  fun settle(lease: SceneLease, now: SceneState): SceneLease {
    val trying = lease.trying
    if (trying == SceneState()) return lease
    var done = lease.applied
    if (trying.interruptionFilter != null && now.interruptionFilter == trying.interruptionFilter) done = done.copy(interruptionFilter = trying.interruptionFilter)
    if (trying.ringerMode != null && now.ringerMode == trying.ringerMode) done = done.copy(ringerMode = trying.ringerMode)
    if (trying.playing != null) done = done.copy(playing = trying.playing)
    if (trying.brightness != null && now.brightnessMode == trying.brightnessMode) {
      if (now.brightness == trying.brightness) done = done.copy(brightness = trying.brightness, brightnessMode = trying.brightnessMode)
      // The mode is set first: it died between the two.
      else if (done.brightness == null && now.brightness == lease.previous.brightness) done = done.copy(brightnessMode = trying.brightnessMode)
    }
    return lease.copy(applied = done, trying = SceneState())
  }
}

/** What the restore puts back: only what still is what the scene set (a manual change in between is kept). Pure. */
object SceneRestore {
  fun back(previous: Int?, applied: Int?, current: Int?): Int? =
    if (previous != null && applied != null && current == applied && previous != applied) previous else null

  /**
   * The brightness to put back (1.98.0: here, with the same rule): only when its value and its mode are still the ones the
   * scene set. Null when nothing goes back; a null part stays as it is.
   */
  fun brightness(previous: SceneState, applied: SceneState, current: SceneState): SceneState? {
    if (applied.brightnessMode != null && current.brightnessMode != null && current.brightnessMode != applied.brightnessMode) return null
    // Only the mode was set: the value must still be the one from before.
    if (applied.brightness == null && applied.brightnessMode == null || current.brightness != (applied.brightness ?: previous.brightness)) return null
    return SceneState(brightness = back(previous.brightness, applied.brightness, current.brightness),
      brightnessMode = back(previous.brightnessMode, applied.brightnessMode, current.brightnessMode)).takeIf { it != SceneState() }
  }

  /**
   * Whether the music the scene paused plays again (1.95.0): only when the person ends the scene or taps «Deshacer»
   * ([byPerson]), never because its time or its condition ended it.
   */
  fun resumesMusic(previous: String?, paused: String?, byPerson: Boolean): Boolean =
    byPerson && paused != null && paused == previous

  /** «No molestar ✓ · Brillo ✗». */
  fun line(steps: List<SceneStepResult>): String =
    steps.joinToString(" · ") { "${it.label} ${if (it.ok) "✓" else "✗"}" }.ifBlank { "Sin pasos" }

  /** The result's `executionData`: the scene, its end and the first failure, for the card. */
  fun data(lease: SceneLease): String = JSONObject().put("scene", lease.name).put("endsAt", lease.endsAt)
    .apply { lease.failed.firstOrNull { it.error != null }?.let { put("fix", it.error) } }.toString()

  fun endsAt(data: String?): Long? = data?.let { runCatching { JSONObject(it).takeIf { o -> o.has("scene") }?.optLong("endsAt") }.getOrNull() }
  fun fix(data: String?): String? = data?.let { runCatching { JSONObject(it).optString("fix").takeIf(String::isNotBlank) }.getOrNull() }
}

/**
 * Applies a scene on the phone and puts it back (1.45.0; each step and its record in [SceneSteps], 1.98.0). Before the first step it takes the «foto» (Do not disturb,
 * ringer, brightness, what plays) and writes it ([SceneLease]); then every step runs on its own, so one refused by
 * Android (No molestar without its access, the brightness without «Modificar ajustes») does not stop the rest and the
 * card says which one and how to fix it. Calling the same scene again applies only what failed (the fix, then the
 * request again). «Terminá modo X», «Deshacer» and the end of its time put back what the scene changed and is still
 * as the scene left it; the music it paused plays again only when the person ends it (1.95.0).
 * The end is an alarm that survives a reboot ([SceneReceiver]).
 */
class SceneRunner(context: Context) {
  private val app = context.applicationContext
  private val file = AtomicFile(File(app.noBackupFilesDir, "scene-active.json"))
  private val phone = AndroidScenePhone(app)

  fun active(): SceneLease? = runCatching { readStrict() }.getOrNull()

  /** The scene that is on; null when none is. Throws when there is one but it cannot be read. */
  internal fun readStrict(): SceneLease? = synchronized(LOCK) {
    val text = try { file.readFully().toString(Charsets.UTF_8) } catch (_: java.io.FileNotFoundException) { return@synchronized null }
    checkNotNull(SceneLease.decode(text)) { "No se pudo leer la escena activa" }
  }

  private fun write(lease: SceneLease?) {
    // 1.52.0: the ongoing notification follows the scene (start, end, expiry); it reads after the lock, collapsed.
    LiveUpdates.refresh(app)
    if (lease == null) { file.delete(); return }
    val out = file.startWrite()
    try {
      out.write(lease.encode().toByteArray(Charsets.UTF_8))
      file.finishWrite(out)
    } catch (e: Exception) {
      file.failWrite(out)
      throw e
    }
  }

  /**
   * «Modo clase (por dos horas)». [confirmed]: the person accepted its WhatsApp and Instinct steps (or Instinct's
   * autonomy did); [fromInstinct]: an order of Instinct, which never sends a message on its own.
   */
  fun run(command: PhoneCommand.Scene, confirmed: Boolean, fromInstinct: Boolean = false): PhoneActionResult {
    // An order of Instinct ends the scene too, but the music only comes back when the person ends it (1.95.0).
    if (command.end) return end(command.name, byPerson = !fromInstinct)
    // Another scene in the place of the one that was on is not its end, unless it could not be applied.
    return start(command, confirmed, fromInstinct).also { over() }
  }

  private fun start(command: PhoneCommand.Scene, confirmed: Boolean, fromInstinct: Boolean): PhoneActionResult = synchronized(LOCK) {
    val scene = SceneStore(app).find(command.name)
      ?: return@synchronized PhoneActionResult("No tengo una escena llamada ${command.name}. Creala en Ajustes › Escenas.",
        outcome = PhoneActionOutcome.REJECTED)
    val title = SceneText.title(scene.name)
    if (scene.steps.isEmpty()) return@synchronized PhoneActionResult("$title no tiene pasos. Agregalos en Ajustes › Escenas.",
      outcome = PhoneActionOutcome.REJECTED)
    val gated = scene.steps.filter { it.gated }
    if (gated.isNotEmpty() && !confirmed && !fromInstinct) {
      return@synchronized PhoneActionResult("$title incluye ${gated.joinToString(" y ") { SceneText.step(it) }}. ¿Lo hago?",
        confirmation = command, outcome = PhoneActionOutcome.NEEDS_INPUT)
    }
    val now = System.currentTimeMillis()
    // «Hasta que…» (1.48.0): the event chosen and the condition checked before anything changes.
    val until = command.until?.let { asked ->
      when (val binding = UntilWatch.bind(app, asked, now)) {
        is UntilRules.Binding.Bound -> binding.until
        is UntilRules.Binding.Choose -> return@synchronized PhoneActionResult(UntilText.SEVERAL, outcome = PhoneActionOutcome.REJECTED)
        is UntilRules.Binding.Rejected -> return@synchronized PhoneActionResult(binding.message, outcome = PhoneActionOutcome.REJECTED)
      }
    }
    if (until != null) UntilWatch.startProblem(app, until, now)?.let {
      return@synchronized PhoneActionResult(it, outcome = PhoneActionOutcome.REJECTED)
    }
    val current = active()?.let { SceneLeases.settle(it, phone.current()) }
    val again = current != null && SceneParser.key(current.name) == SceneParser.key(scene.name)
    // Another scene was on: its photo goes back first, so the new one takes a clean photo.
    if (current != null && !again) {
      if (current.until != null) UntilWatch.endedByHand()
      restore(current, byPerson = false)
    }
    val base = SceneLeases.next(current?.takeIf { again }, scene.name, now, command.seconds, until, phone::current)
    // Write-ahead: the way back is on disk before anything changes.
    write(base)
    // 1.98.0: its end is watched from the start too, so a process that dies in a step does not leave it on for good.
    if (base.endsAt > 0) schedule(alarmAt(base, now)) else cancel()
    base.until?.let { UntilWatch.started(app, it) }
    val lease = SceneSteps(phone, ::write).run(base, scene.steps) { it.gated && (!confirmed || fromInstinct && it is SceneStep.WhatsApp) }
    write(lease)
    val ok = lease.steps.count { it.ok }
    val line = SceneRestore.line(lease.steps)
    // What a process that died had set still has to go back, and a step that may have been done must not be done again.
    if (ok == 0 && lease.applied == SceneState() && lease.steps.none { it.uncertain }) {
      write(null)
      cancel()
      if (lease.until != null) UntilWatch.refresh(app)
      return@synchronized PhoneActionResult("No pude aplicar $title: $line.", outcome = PhoneActionOutcome.REJECTED,
        executionData = SceneRestore.data(lease))
    }
    val halfway = lease.steps.filter { it.uncertain }.joinToString("") { ". ${it.label}: ${it.error}" }
    PhoneActionResult("$title: $line$halfway" + (lease.until?.let { " " + UntilText.card(title, it, lease.endsAt) } ?: ""),
      verifiedLocally = true, executionData = SceneRestore.data(lease))
  }

  /** When the scene's alarm wakes next: its end, or before it the next moment its condition is worth reading. */
  private fun alarmAt(lease: SceneLease, now: Long): Long = lease.until?.let { UntilWatch.alarmAt(app, lease.endsAt, it, now) } ?: lease.endsAt

  /** «Terminá modo clase», «Terminar», «Deshacer». [name] null: whatever scene is on. Its timers go on. */
  fun end(name: String?, byPerson: Boolean = true): PhoneActionResult = finish(name, byPerson).also { over() }

  private fun finish(name: String?, byPerson: Boolean): PhoneActionResult = synchronized(LOCK) {
    val lease = active()
    if (lease == null || (name != null && SceneParser.key(name) != SceneParser.key(lease.name)))
      return@synchronized PhoneActionResult("${name?.let(SceneText::title) ?: "Ninguna escena"} no está activo.",
        outcome = PhoneActionOutcome.REJECTED)
    if (lease.until != null) UntilWatch.endedByHand()
    val back = restore(lease, byPerson)
    // Ended by hand or undone (1.46.0): not suggested again for 3 hours.
    ProactiveScheduler.sceneEnded(app, lease.name)
    PhoneActionResult("Terminé ${SceneText.title(lease.name).replaceFirstChar { it.lowercase() }}" +
      (if (back.isEmpty()) "." else ": volvió ${back.joinToString(", ")}."), verifiedLocally = true)
  }

  /** The alarm fired, the phone restarted or its clock changed: ends a scene whose time is over, or arms its end again. */
  fun reconcile(now: Long = System.currentTimeMillis()) {
    expire(now)
    over()
  }

  /**
   * 1.116.0: with no scene on, and the sound already back, the rain notice a scene silenced may be shown. In the
   * background and never with [LOCK] held: the rain's scheduler asks [active] with its own lock taken.
   */
  private fun over() {
    if (active() != null) return
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL, "scene.over") {
      runCatching { com.example.phone.nowcast.RainNowcastScheduler.sceneOver(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    }
  }

  private fun expire(now: Long) {
    synchronized(LOCK) {
      val lease = active() ?: return
      if (lease.endsAt <= 0) return
      // «Hasta que…» (1.48.0): its condition or its cap, whichever comes first; what is still as the scene left it goes back.
      when (val ending = UntilWatch.ending(app, lease.until, lease.endsAt, now)) {
        UntilRules.Ending.WAIT -> schedule(alarmAt(lease, now))
        else -> {
          restore(lease, byPerson = false)
          lease.until?.let { UntilWatch.ended(app, it, ending, now) }
        }
      }
    }
  }

  /** Puts back what the scene changed and is still as it left it; the lease and its alarm go. What came back, in words. */
  private fun restore(lease: SceneLease, byPerson: Boolean): List<String> {
    val back = SceneSteps(phone, ::write).restore(lease, byPerson)
    write(null)
    cancel()
    if (lease.until != null) UntilWatch.refresh(app)
    return back
  }

  private fun pending(): PendingIntent = PendingIntent.getBroadcast(app, 45, Intent(app, SceneReceiver::class.java).setAction(EXPIRE),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  private fun schedule(at: Long) {
    val alarms = app.getSystemService(AlarmManager::class.java) ?: return
    val exact = alarms.canScheduleExactAlarms()
    runCatching {
      if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending())
      else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending())
    }
  }

  private fun cancel() {
    runCatching { app.getSystemService(AlarmManager::class.java)?.cancel(pending()) }
  }

  companion object {
    private val LOCK = Any()
    const val EXPIRE = "com.example.phone.EXPIRE_SCENE"
    /** The texts the card's fix recognizes ([com.example.ui.PanelErrors]). */
    const val DND_ACCESS = "Habilitá el acceso a No molestar para aplicar este modo y reintentá."
    const val WRITE_SETTINGS = "Habilitá el acceso para modificar el brillo y reintentá el pedido."
  }
}

/** A scene's order for Instinct: signed and left in the mailbox, as Instinct's own orders arrive (1.45.0). */
internal object SceneInstinct {
  /** Null when it was left in the mailbox; otherwise why not. */
  fun send(context: Context, order: String): String? {
    val app = context.applicationContext
    // Never the network on the main thread: there it goes on its own and the step counts as sent.
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
      Thread { runCatching { send(app, order) } }.start()
      return null
    }
    val log = InstinctLogSettings(app)
    val url = log.url(); val token = log.token()
    val settings = InstinctMailboxSettings(app)
    val key = settings.key()
    if (url == null || token == null) return "Configurá la bitácora de ${AgentIdentity.current} para mandarle órdenes."
    if (key == null || settings.blocker() != null) return "Encendé el buzón de ${AgentIdentity.current} y guardá su clave."
    val id = java.util.UUID.randomUUID().toString()
    val at = InstinctLogEvents.iso(InstinctMailbox.clock())
    val lines = listOf(order.trim())
    val signed = MailboxOrder(id, at, lines, InstinctMailboxSignature.sign(key, InstinctMailboxSignature.canonical(id, at, lines)))
    val published = runCatching { InstinctLog.client().post(url, InstinctMailboxPoll.orderBody(token, signed)) }
      .getOrElse { InstinctLogClient.Raw.Failed(InstinctLogClient.Failure.NETWORK) }
    InstinctDoorbellScript.publishFailure(published)?.let { return "No pude dejar la orden en el buzón: $it." }
    runCatching { InstinctMailbox.poll(app, MailboxPollOrigin.PANEL) }
    return null
  }
}

/** The end of a scene's time, and the moments its alarm must be armed again: a boot, an update, a clock change. */
class SceneReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    Thread {
      try {
        runCatching { SceneRunner(context).reconcile() }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      } finally {
        pending.finish()
      }
    }.start()
  }
}
