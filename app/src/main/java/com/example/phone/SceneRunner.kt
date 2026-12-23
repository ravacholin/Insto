package com.example.phone

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.PlaybackState
import android.provider.Settings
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
) {
  val failed: List<SceneStepResult> get() = steps.filter { !it.ok }

  fun encode(): String = JSONObject().put("name", name).put("startedAt", startedAt).put("endsAt", endsAt)
    .put("previous", previous.json()).put("applied", applied.json())
    .put("steps", JSONArray().apply { steps.forEach { put(it.json()) } }).apply { until?.let { put("until", it.json()) } }.toString()

  companion object {
    fun decode(text: String?): SceneLease? = runCatching {
      val o = JSONObject(text!!)
      SceneLease(o.getString("name"), o.getLong("startedAt"), o.optLong("endsAt"),
        SceneState.of(o.optJSONObject("previous")), SceneState.of(o.optJSONObject("applied")),
        o.optJSONArray("steps")?.let { a -> (0 until a.length()).mapNotNull { SceneStepResult.of(a.optJSONObject(it)) } }.orEmpty(),
        UntilCondition.read(o.optJSONObject("until")))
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

/** How one step went: [error] is the message whose fix the card offers ([com.example.ui.PanelErrors]). */
data class SceneStepResult(val index: Int, val label: String, val ok: Boolean, val error: String? = null) {
  fun json(): JSONObject = JSONObject().put("index", index).put("label", label).put("ok", ok).apply { error?.let { put("error", it) } }

  companion object {
    fun of(o: JSONObject?): SceneStepResult? = o?.let {
      runCatching { SceneStepResult(it.getInt("index"), it.getString("label"), it.getBoolean("ok"), it.optString("error").takeIf(String::isNotBlank)) }.getOrNull()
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
   * never got to. A step already done, a timer included, never runs twice.
   */
  fun pending(lease: SceneLease, steps: Int): Set<Int> = (0 until steps).toSet() - lease.steps.filter { it.ok }.map { it.index }.toSet()
}

/** What the restore puts back: only what still is what the scene set (a manual change in between is kept). Pure. */
object SceneRestore {
  fun back(previous: Int?, applied: Int?, current: Int?): Int? =
    if (previous != null && applied != null && current == applied && previous != applied) previous else null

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
 * Applies a scene on the phone and puts it back (1.45.0). Before the first step it takes the «foto» (Do not disturb,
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
  private val audio get() = app.getSystemService(AudioManager::class.java)
  private val notifications get() = app.getSystemService(NotificationManager::class.java)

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
  fun run(command: PhoneCommand.Scene, confirmed: Boolean, fromInstinct: Boolean = false): PhoneActionResult = synchronized(LOCK) {
    // An order of Instinct ends the scene too, but the music only comes back when the person ends it (1.95.0).
    if (command.end) return@synchronized end(command.name, byPerson = !fromInstinct)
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
    val current = active()
    val again = current != null && SceneParser.key(current.name) == SceneParser.key(scene.name)
    // Another scene was on: its photo goes back first, so the new one takes a clean photo.
    if (current != null && !again) {
      if (current.until != null) UntilWatch.endedByHand()
      restore(current, byPerson = false)
    }
    val base = SceneLeases.next(current?.takeIf { again }, scene.name, now, command.seconds, until, ::photo)
    // Write-ahead: the way back is on disk before anything changes.
    write(base)
    val pending = SceneLeases.pending(base, scene.steps.size)
    var applied = base.applied
    val results = base.steps.filter { it.index !in pending }.toMutableList()
    scene.steps.forEachIndexed { index, step ->
      if (index !in pending) return@forEachIndexed
      if (step.gated && (!confirmed || fromInstinct && step is SceneStep.WhatsApp)) {
        results += SceneStepResult(index, SceneText.step(step), false, "Ese paso pide tu confirmación.")
        return@forEachIndexed
      }
      val (result, state) = apply(index, step, applied)
      applied = state
      results += result
      // Noted at once: if the process dies in a later step, calling the scene again neither starts a second timer nor
      // sends the message twice.
      if ((step is SceneStep.Timer || step.gated) && result.ok) write(base.copy(applied = applied, steps = results.sortedBy { it.index }))
    }
    val lease = base.copy(applied = applied, steps = results.sortedBy { it.index })
    write(lease)
    if (lease.endsAt > 0) schedule(alarmAt(lease, now)) else cancel()
    lease.until?.let { UntilWatch.started(app, it) }
    val ok = lease.steps.count { it.ok }
    val line = SceneRestore.line(lease.steps)
    if (ok == 0) {
      write(null)
      cancel()
      return@synchronized PhoneActionResult("No pude aplicar $title: $line.", outcome = PhoneActionOutcome.REJECTED,
        executionData = SceneRestore.data(lease))
    }
    PhoneActionResult("$title: $line" + (lease.until?.let { " " + UntilText.card(title, it, lease.endsAt) } ?: ""),
      verifiedLocally = true, executionData = SceneRestore.data(lease))
  }

  /** When the scene's alarm wakes next: its end, or before it the next moment its condition is worth reading. */
  private fun alarmAt(lease: SceneLease, now: Long): Long = lease.until?.let { UntilWatch.alarmAt(app, lease.endsAt, it, now) } ?: lease.endsAt

  /** «Terminá modo clase», «Terminar», «Deshacer». [name] null: whatever scene is on. Its timers go on. */
  fun end(name: String?, byPerson: Boolean = true): PhoneActionResult = synchronized(LOCK) {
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

  private fun photo(): SceneState {
    val resolver = app.contentResolver
    val playing = MediaNow.sessions(app)?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }?.packageName
    return SceneState(
      runCatching { notifications.currentInterruptionFilter }.getOrNull(),
      runCatching { audio.ringerMode }.getOrNull(),
      runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull(),
      runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrNull(),
      playing)
  }

  private fun apply(index: Int, step: SceneStep, applied: SceneState): Pair<SceneStepResult, SceneState> {
    val label = SceneText.step(step)
    fun ok(state: SceneState = applied) = SceneStepResult(index, label, true) to state
    fun failed(error: String) = SceneStepResult(index, label, false, error) to applied
    return try {
      when (step) {
        is SceneStep.Dnd -> {
          if (!notifications.isNotificationPolicyAccessGranted) return failed(DND_ACCESS)
          val filter = if (!step.on) NotificationManager.INTERRUPTION_FILTER_ALL
            else if (step.exceptions) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_NONE
          notifications.setInterruptionFilter(filter)
          ok(applied.copy(interruptionFilter = filter))
        }
        is SceneStep.Ringer -> {
          val mode = when (step.mode) {
            RingerChoice.SILENT -> AudioManager.RINGER_MODE_SILENT
            RingerChoice.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
            RingerChoice.NORMAL -> AudioManager.RINGER_MODE_NORMAL
          }
          if (mode == AudioManager.RINGER_MODE_SILENT && !notifications.isNotificationPolicyAccessGranted) return failed(DND_ACCESS)
          audio.ringerMode = mode
          ok(applied.copy(ringerMode = mode))
        }
        is SceneStep.Brightness -> {
          if (!Settings.System.canWrite(app)) return failed(WRITE_SETTINGS)
          val value = BrightnessCurve.setting(step.percent, perceptual = true)
          val resolver = app.contentResolver
          Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
          Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
          ok(applied.copy(brightness = value, brightnessMode = Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL))
        }
        SceneStep.PauseMedia -> {
          val sessions = MediaNow.sessions(app)
          val playing = sessions?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
          when {
            playing != null -> { playing.transportControls.pause(); ok(applied.copy(playing = playing.packageName)) }
            sessions != null -> ok() // Nothing was playing: nothing to pause.
            else -> {
              val result = MediaControllerAdapter(app).execute(PhoneCommand.Media(MediaOp.PAUSE))
              if (result.outcome == PhoneActionOutcome.REJECTED) failed(result.message) else ok()
            }
          }
        }
        is SceneStep.Timer -> {
          // 1.95.0: Insto's own timer, with its name; ending the scene leaves it running.
          val result = com.example.clock.LocalClockController.startTimer(app, step.seconds, step.label)
          if (result.outcome == PhoneActionOutcome.REJECTED) failed(result.message) else ok()
        }
        is SceneStep.OpenApp -> {
          val launch = app.packageManager.getLaunchIntentForPackage(step.packageName)
            ?: return failed("${step.label} ya no está instalada.")
          com.example.banking.BankingModeAndroid.launchAfterPause(app, step.packageName) {
            app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
          }
          ok()
        }
        is SceneStep.WhatsApp -> {
          val result = PlatformActionExecutor(app).execute(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND,
            argument = step.number, content = step.text), confirmed = true)
          if (result.outcome == PhoneActionOutcome.REJECTED || result.outcome == PhoneActionOutcome.NEEDS_INPUT) failed(result.message) else ok()
        }
        is SceneStep.Instinct -> {
          val error = SceneInstinct.send(app, step.order)
          if (error != null) failed(error) else ok()
        }
      }
    } catch (_: SecurityException) {
      failed(if (step is SceneStep.Brightness) WRITE_SETTINGS else DND_ACCESS)
    } catch (_: Exception) {
      failed("Android no permitió ese paso.")
    }
  }

  /** Puts back what the scene changed and is still as it left it; the lease and its alarm go. What came back, in words. */
  private fun restore(lease: SceneLease, byPerson: Boolean): List<String> {
    val back = ArrayList<String>()
    val before = lease.previous
    val set = lease.applied
    runCatching {
      SceneRestore.back(before.interruptionFilter, set.interruptionFilter, notifications.currentInterruptionFilter)?.let {
        if (notifications.isNotificationPolicyAccessGranted) { notifications.setInterruptionFilter(it); back += "No molestar" }
      }
    }
    runCatching {
      SceneRestore.back(before.ringerMode, set.ringerMode, audio.ringerMode)?.let { audio.ringerMode = it; back += "el timbre" }
    }
    runCatching {
      val resolver = app.contentResolver
      if (Settings.System.canWrite(app)) {
        val now = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
        val previous = before.brightness
        if (previous != null && set.brightness != null && now == set.brightness) {
          Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, previous)
          before.brightnessMode?.let { Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, it) }
          back += "el brillo"
        }
      }
    }
    runCatching {
      val paused = set.playing
      if (SceneRestore.resumesMusic(before.playing, paused, byPerson)) {
        val session = MediaNow.sessions(app)?.firstOrNull { it.packageName == paused }
        if (session != null && session.playbackState?.state != PlaybackState.STATE_PLAYING) {
          session.transportControls.play(); back += "la música"
        }
      }
    }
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
