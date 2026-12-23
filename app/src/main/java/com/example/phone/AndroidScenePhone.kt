package com.example.phone

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.PlaybackState
import android.provider.Settings

/** The phone a scene changes (1.98.0; before, inside [SceneRunner]). */
internal class AndroidScenePhone(private val app: Context) : ScenePhone {
  private val audio get() = app.getSystemService(AudioManager::class.java)
  private val notifications get() = app.getSystemService(NotificationManager::class.java)
  private val resolver get() = app.contentResolver

  private fun playing() = MediaNow.sessions(app)?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }

  override fun current() = SceneState(
    runCatching { notifications.currentInterruptionFilter }.getOrNull(),
    runCatching { audio.ringerMode }.getOrNull(),
    runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull(),
    runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrNull(),
    runCatching { playing()?.packageName }.getOrNull())

  override fun problem(step: SceneStep): String? = when (step) {
    is SceneStep.Dnd -> SceneRunner.DND_ACCESS.takeUnless { notifications.isNotificationPolicyAccessGranted }
    is SceneStep.Ringer -> SceneRunner.DND_ACCESS.takeIf { step.mode == RingerChoice.SILENT && !notifications.isNotificationPolicyAccessGranted }
    is SceneStep.Brightness -> SceneRunner.WRITE_SETTINGS.takeUnless { Settings.System.canWrite(app) }
    else -> null
  }

  override fun target(step: SceneStep): SceneState = when (step) {
    is SceneStep.Dnd -> SceneState(interruptionFilter = if (!step.on) NotificationManager.INTERRUPTION_FILTER_ALL
      else if (step.exceptions) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_NONE)
    is SceneStep.Ringer -> SceneState(ringerMode = when (step.mode) {
      RingerChoice.SILENT -> AudioManager.RINGER_MODE_SILENT
      RingerChoice.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
      RingerChoice.NORMAL -> AudioManager.RINGER_MODE_NORMAL
    })
    is SceneStep.Brightness -> SceneState(brightness = BrightnessCurve.setting(step.percent, perceptual = true),
      brightnessMode = Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
    SceneStep.PauseMedia -> SceneState(playing = playing()?.packageName)
    else -> SceneState()
  }

  override fun perform(step: SceneStep, target: SceneState): String? {
    fun error(result: PhoneActionResult, vararg refused: PhoneActionOutcome) = result.message.takeIf { result.outcome in refused }
    return when (step) {
      is SceneStep.Dnd -> { notifications.setInterruptionFilter(target.interruptionFilter!!); null }
      is SceneStep.Ringer -> { audio.ringerMode = target.ringerMode!!; null }
      is SceneStep.Brightness -> {
        val mode = runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrNull()
        setBrightness(null, target.brightnessMode)
        try { setBrightness(target.brightness, null) } catch (e: Exception) {
          // Half of it is not the step: the mode goes back before it is told as failed.
          runCatching { setBrightness(null, mode) }
          throw e
        }
        null
      }
      SceneStep.PauseMedia -> {
        val sessions = MediaNow.sessions(app)
        when {
          target.playing != null -> { sessions?.firstOrNull { it.packageName == target.playing }?.transportControls?.pause(); null }
          sessions != null -> null // Nothing was playing: nothing to pause.
          else -> error(MediaControllerAdapter(app).execute(PhoneCommand.Media(MediaOp.PAUSE)), PhoneActionOutcome.REJECTED)
        }
      }
      // 1.95.0: Insto's own timer, with its name; ending the scene leaves it running.
      is SceneStep.Timer -> error(com.example.clock.LocalClockController.startTimer(app, step.seconds, step.label), PhoneActionOutcome.REJECTED)
      is SceneStep.OpenApp -> {
        val launch = app.packageManager.getLaunchIntentForPackage(step.packageName) ?: return "${step.label} ya no está instalada."
        com.example.banking.BankingModeAndroid.launchAfterPause(app, step.packageName) {
          app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        null
      }
      is SceneStep.WhatsApp -> error(PlatformActionExecutor(app).execute(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND,
        argument = step.number, content = step.text), confirmed = true), PhoneActionOutcome.REJECTED, PhoneActionOutcome.NEEDS_INPUT)
      is SceneStep.Instinct -> SceneInstinct.send(app, step.order)
    }
  }

  override fun setFilter(value: Int): Boolean {
    if (!notifications.isNotificationPolicyAccessGranted) return false
    notifications.setInterruptionFilter(value)
    return true
  }

  override fun setRinger(value: Int): Boolean { audio.ringerMode = value; return true }

  override fun setBrightness(value: Int?, mode: Int?): Boolean {
    if (!Settings.System.canWrite(app)) return false
    value?.let { Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, it) }
    mode?.let { Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, it) }
    return true
  }

  override fun play(app: String): Boolean {
    val session = MediaNow.sessions(this.app)?.firstOrNull { it.packageName == app } ?: return false
    if (session.playbackState?.state == PlaybackState.STATE_PLAYING) return false
    session.transportControls.play()
    return true
  }
}
