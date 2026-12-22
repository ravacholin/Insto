package com.example.phone

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Calendar


class PhoneActionExecutor(
  private val context: Context,
  private val nowHourMinute: () -> Pair<Int, Int> = { Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) } },
  private val dateNow: () -> Calendar = { Calendar.getInstance() },
  /** The media app of the brief operational context, to choose among several sessions instead of asking. */
  private val preferredMediaPackage: () -> String? = { null },
) {
  /**
   * [temporaryEdit]: a voice correction of the active temporary mode (1.38.1). The mode is changed in place on that
   * lease, never ended nor started again. [timerEdit]: a voice correction of an Insto timer (1.54.0); the previous
   * timer is replaced by the corrected one.
   */
  fun execute(command: PhoneCommand, confirmed: Boolean = false, executionId: String? = null, foreground: Boolean = false, healthSession: Long? = null, reservation: ActionResources.Reservation? = null, canLaunch: () -> Boolean = { true },
    temporaryEdit: TemporaryModeEdit? = null, timerEdit: TimerEdit? = null): PhoneActionResult {
    val admitted = reservation ?: ActionResources.acquire(command) ?: return ActionResources.busy()
    try {
      if (!admitted.start(command) || !canLaunch()) return ActionResources.busy()
      return executeAdmitted(command, confirmed, executionId, foreground, healthSession, canLaunch, temporaryEdit, timerEdit)
    } finally {
      if (reservation == null) admitted.close()
    }
  }

  private fun executeAdmitted(command: PhoneCommand, confirmed: Boolean, executionId: String?, foreground: Boolean,
    healthSession: Long?, canLaunch: () -> Boolean, temporaryEdit: TemporaryModeEdit?, timerEdit: TimerEdit?): PhoneActionResult {
    val started = android.os.SystemClock.elapsedRealtime()
    val result = executeAction(command, confirmed, executionId, foreground, canLaunch, temporaryEdit, timerEdit, healthSession)
    CapabilityHealthRuntime.current()?.let { health ->
      health.commandResult(command, result, android.os.SystemClock.elapsedRealtime() - started,
        healthSession?.let(health::localRef) ?: executionId?.let { sha256("instinct:$it").take(20) })
    }
    return result
  }

  private fun executeAction(command: PhoneCommand, confirmed: Boolean, executionId: String?, foreground: Boolean,
    canLaunch: () -> Boolean, temporaryEdit: TemporaryModeEdit? = null, timerEdit: TimerEdit? = null,
    healthSession: Long? = null): PhoneActionResult {
    // 1.20.0: only what needs a screen waits for the phone to be unlocked; settings and reads run locked.
    if (!LockScreenPolicy.runsLocked(command) && context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true)
      return PhoneActionResult(LOCKED, outcome = PhoneActionOutcome.REJECTED, healthCode = HealthCode.UNLOCK.name)
    return try {
      PhoneCommandCodec.decode(PhoneCommandCodec.encode(command))
      if(command is PhoneCommand.CalendarEvent && command.beginMillis<=System.currentTimeMillis()) return PhoneActionResult("La fecha del evento ya pasó. No preparé un evento con otra fecha.",outcome=PhoneActionOutcome.REJECTED)
      when (command) {
        is PhoneCommand.Platform -> if (command.action == PlatformAction.INSTINCT_CAPABILITY)
          InstinctDeviceCapabilities.execute(context, command, executionId, foreground, canLaunch)
        else PlatformActionExecutor(context).execute(command, confirmed, canLaunch, healthSession)
        // 1.50.0: any media order makes a playback request still being checked stale: it no longer acts.
        is PhoneCommand.Media -> {
          if (command.usesSpotifyPlayer())
            MediaPlaybackCoordinator.android(context, canLaunch).spotify(command)
          else {
            if (command.operation != MediaOp.STATUS) MediaPlaybackGate.supersede("orden ${command.operation.name.lowercase()}")
            MediaControllerAdapter(context).execute(command, if (command.packageName == null) preferredMediaPackage() else null)
          }
        }
        is PhoneCommand.TemporaryMode -> if (temporaryEdit != null)
          TemporaryModeManager(context).edit(temporaryEdit.leaseId, temporaryEdit.previous, command, confirmed)
          else TemporaryModeManager(context).execute(command, confirmed)
        PhoneCommand.EndMode -> TemporaryModeManager(context).end(force = true)
        is PhoneCommand.Scene -> SceneRunner(context).run(command, confirmed, fromInstinct = executionId != null)
        // «¿Cuánto tardo…?» answers on its own card from the panel ([RouteQuery]); here it opens the route in Maps.
        is PhoneCommand.Route -> EverydayActionExecutor(context).execute(PhoneCommand.Navigate(command.destination, command.mode ?: TravelMode.DRIVING))
        // «Avisale a X que llego» (1.46.0) is drafted on its card in the panel and sent only by its «Enviar».
        is PhoneCommand.Arrival -> PhoneActionResult("Revisá el mensaje de llegada en el panel antes de enviarlo.",
          outcome = PhoneActionOutcome.REJECTED)
        is PhoneCommand.Navigate, is PhoneCommand.MapSearch, is PhoneCommand.SavePlace,
        is PhoneCommand.Dial, is PhoneCommand.CalendarEvent, is PhoneCommand.Camera,
        is PhoneCommand.YouTubeSearch, is PhoneCommand.SpotifySearch, is PhoneCommand.MusicSearch -> EverydayActionExecutor(context).execute(command, canLaunch)
        // 1.51.0: timers and the stopwatch are Insto's own; only alarms still go to the Reloj.
        is PhoneCommand.Timer -> if (timerEdit != null)
          com.example.clock.LocalClockController.replaceTimer(context, timerEdit.timerId, command.seconds, command.label)
          else com.example.clock.LocalClockController.startTimer(context, command.seconds, command.label)
        is PhoneCommand.TimerControl -> com.example.clock.LocalClockController.control(context, command)
        is PhoneCommand.ClockList -> if (!command.alarms) com.example.clock.LocalClockController.list(context) else {
          val intent = checkNotNull(clockIntent(command))
          if (intent.resolveActivity(context.packageManager) == null) PhoneActionResult("No hay una aplicación Reloj compatible instalada.", outcome = PhoneActionOutcome.REJECTED)
          else { launch(intent); PhoneActionResult("Abriendo el Reloj.", outcome = PhoneActionOutcome.HANDOFF) }
        }
        is PhoneCommand.Alarm -> {
          if (command is PhoneCommand.Alarm && command.date != null) {
            val current = dateNow()
            val next = (current.clone() as Calendar).apply {
              set(Calendar.HOUR_OF_DAY,command.hour);set(Calendar.MINUTE,command.minute)
              set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)
              if(timeInMillis<=current.timeInMillis) add(Calendar.DAY_OF_MONTH,1)
            }
            val nextDate = "%04d-%02d-%02d".format(java.util.Locale.ROOT,next.get(Calendar.YEAR),next.get(Calendar.MONTH)+1,next.get(Calendar.DAY_OF_MONTH))
            if(nextDate != command.date || command.days.isNotEmpty()) return PhoneActionResult(
              "El Reloj permite preparar la próxima ocurrencia de esa hora, pero no puedo asegurar la fecha ${command.date}. No creé la alarma. Podés completarla en Reloj.",outcome=PhoneActionOutcome.REJECTED)
          }
          if (command is PhoneCommand.Alarm && command.date == null && command.days.isEmpty() && !confirmed) {
            val (hour, minute) = nowHourMinute()
            if (command.hour * 60 + command.minute <= hour * 60 + minute) {
              return PhoneActionResult("Esa hora ya pasó hoy. ¿La preparo para la próxima ocurrencia, mañana?", confirmation = command, outcome = PhoneActionOutcome.NEEDS_INPUT)
            }
          }
          val intent = checkNotNull(clockIntent(command))
          if (intent.resolveActivity(context.packageManager) == null) PhoneActionResult("No hay una aplicación Reloj compatible instalada.", outcome = PhoneActionOutcome.REJECTED)
          else { launch(intent); PhoneActionResult("Solicitud enviada al Reloj. Revisá allí la alarma.", outcome = PhoneActionOutcome.HANDOFF) }
        }
        is PhoneCommand.Stopwatch -> com.example.clock.LocalClockController.stopwatch(context, command.operation, confirmed)
        is PhoneCommand.OpenApp -> openApp(command)
        is PhoneCommand.Volume -> {
          val audio = context.getSystemService(AudioManager::class.java)
          if (audio.isVolumeFixed) PhoneActionResult("Este dispositivo no permite cambiar el volumen.", outcome = PhoneActionOutcome.REJECTED)
          else {
            if (command.operation == VolumeOp.SET) {
              audio.setStreamVolume(AudioManager.STREAM_MUSIC, (audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * command.percent.coerceIn(0,100) / 100), 0)
            } else if (command.points > 0) {
              val level = ActionOutcomeRules.relativeVolumeIndex(audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), command.points, command.operation == VolumeOp.UP)
              audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
            } else audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (command.operation == VolumeOp.UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
            PhoneActionResult("Volumen multimedia ajustado.")
          }
        }
        is PhoneCommand.Torch -> torch(command.enabled)
        is PhoneCommand.Settings -> {
          val action = when (command.kind) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "internet", "conectividad" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            else -> Settings.ACTION_SETTINGS
          }
          launch(Intent(action))
          PhoneActionResult("Abrí los ajustes para que completes el cambio.", outcome = PhoneActionOutcome.HANDOFF)
        }
      }
    } catch (_: SecurityException) { PhoneActionResult("Android no permitió esa acción. Revisá los permisos o abrí los ajustes.", outcome = PhoneActionOutcome.REJECTED) }
      catch (_: Exception) { PhoneActionResult("No se pudo completar el pedido en este teléfono. Podés volver a intentarlo.", outcome = PhoneActionOutcome.REJECTED) }
  }

  internal fun torch(enabled: Boolean): PhoneActionResult {
    if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return PhoneActionResult("Permití el acceso a la cámara para usar la linterna.", needsCamera = true, outcome = PhoneActionOutcome.NEEDS_INPUT)
    val manager = context.getSystemService(CameraManager::class.java)
    val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    return if (id == null) PhoneActionResult("Este teléfono no tiene una linterna disponible.", outcome = PhoneActionOutcome.REJECTED)
    else { manager.setTorchMode(id, enabled); PhoneActionResult(if (enabled) "Linterna encendida." else "Linterna apagada.") }
  }

  internal fun matchingApps(name: String): List<AppOption> {
    val apps = launcherApps(context)
    val normalized = PhoneCommandParser.normalize(name)
    val exact = apps.filter { PhoneCommandParser.normalize(it.label) == normalized || it.packageName == name }
    return exact.ifEmpty { apps.filter { PhoneCommandParser.normalize(it.label).contains(normalized) } }
  }

  private fun openApp(command: PhoneCommand.OpenApp): PhoneActionResult {
    val name = command.name
    val matches = if (command.packageName == null) matchingApps(name)
      else matchingApps(command.packageName).filter { it.packageName == command.packageName }
    if (matches.isEmpty()) return PhoneActionResult("No encontré una aplicación llamada $name.", outcome = PhoneActionOutcome.REJECTED)
    if (matches.size > 1) return PhoneActionResult("Encontré varias aplicaciones. Elegí una.", appOptions = matches.take(20), outcome = PhoneActionOutcome.NEEDS_INPUT)
    val target = matches.single()
    val intent = context.packageManager.getLaunchIntentForPackage(target.packageName) ?: return PhoneActionResult("Esa aplicación no se puede abrir.", outcome = PhoneActionOutcome.REJECTED)
    // Modo banco automático: a banking app of the list opens only once Insto's accessibility is really off.
    com.example.banking.BankingModeAndroid.launchAfterPause(context, target.packageName) { launch(intent) }
    return PhoneActionResult("Abriendo ${target.label}.", outcome = PhoneActionOutcome.HANDOFF, launchedAppPackage = target.packageName)
  }

  private fun launch(intent: Intent) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

  companion object {
    const val LOCKED = "Desbloqueá el teléfono para ejecutar este pedido."
    fun clockIntent(command: PhoneCommand): Intent? = when (command) {
      is PhoneCommand.Alarm -> Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, command.hour).putExtra(AlarmClock.EXTRA_MINUTES, command.minute)
        .putExtra(AlarmClock.EXTRA_MESSAGE, command.label).putExtra(AlarmClock.EXTRA_SKIP_UI, true).apply {
          if (command.days.isNotEmpty()) putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(command.days))
        }
      // 1.51.0: timers are Insto's own; only the alarms are the Reloj's.
      is PhoneCommand.ClockList -> if (command.alarms) Intent(AlarmClock.ACTION_SHOW_ALARMS) else null
      else -> null
    }
  }
}

/** Whether an installed app is called exactly [name]. Reads every label: off the main thread. */
internal fun installedAppNamed(context: Context, name: String): Boolean {
  val wanted = PhoneCommandParser.normalize(name)
  return runCatching { launcherApps(context) }.getOrDefault(emptyList()).any { PhoneCommandParser.normalize(it.label) == wanted }
}

/**
 * The launchable apps, from the process's one [AppCatalog]. A worker thread reads them if needed. The main thread never
 * waits for a change noticed a moment ago: whoever runs there awaits the catalog first ([AppCatalog.await]).
 */
internal fun launcherApps(context: Context): List<AppOption> {
  val catalog = AppCatalog.of(context)
  catalog.ready()?.let { return it }
  return catalog.latest()?.takeIf { WorkerThreadAwait.onMainThread() } ?: catalog.load()
}

/** Whether running [command] looks an app up by its label or package. */
internal fun PhoneCommand.namesAnApp(): Boolean = this is PhoneCommand.OpenApp
