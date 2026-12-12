package com.example.phone

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import java.io.File
import java.util.UUID
import org.json.JSONObject

/** Every manager in a process shares the lock and startup observation. */
internal class TemporaryModeProcessState {
  val lock = Any()
  var checkedAtStartup = false
  var pendingObservationUntil = 0L
}

/** One lease at a time. Writes precede changes; expiry restores only an owned, unchanged value. */
class TemporaryModeManager internal constructor(private val context: Context, private val process: TemporaryModeProcessState) {
 constructor(context: Context) : this(context, sharedProcess)
 private val file=AtomicFile(File(context.noBackupFilesDir,"temporary-phone-mode.json"))
 private val audio=context.getSystemService(AudioManager::class.java)
 private val notifications=context.getSystemService(NotificationManager::class.java)
 private val alarms=context.getSystemService(AlarmManager::class.java)
 // 1.43.0: the expiry carries its planned time for «Puntualidad» (extras do not change which alarm it is).
 private fun pending(at:Long?=null,exact:Boolean=false)=PendingIntent.getBroadcast(context,42,Intent(context,TemporaryModeReceiver::class.java).setAction(EXPIRE).also { if(at!=null) Punctuality.tag(it,at,exact) },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
 fun read(): ModeLease? = synchronized(process.lock) {
  val text = try { file.openRead().bufferedReader().use { it.readText() } } catch (_: java.io.FileNotFoundException) {
   if (!file.baseFile.exists()) return@synchronized null
   throw java.io.IOException("No se pudo leer el modo temporal")
  }
  val o=JSONObject(text)
  ModeLease(o.getString("id"),ModeKind.valueOf(o.getString("kind")),o.getInt("original"),o.getInt("applied"),o.getLong("expiresAt"),o.getBoolean("owned"),o.optBoolean("exact",false),
   UntilCondition.read(o.optJSONObject("until")))
 }
 private fun write(lease:ModeLease?) {
  // 1.52.0: the ongoing notifications follow the mode (start, correction, end, expiry, boot).
  LiveUpdates.refresh(context)
  if(lease==null){file.delete();return}
  val o=JSONObject().put("id",lease.id).put("kind",lease.kind.name).put("original",lease.original).put("applied",lease.applied).put("expiresAt",lease.expiresAt).put("owned",lease.owned).put("exact",lease.exact).apply { lease.until?.let { put("until",it.json()) } }
  val stream=file.startWrite()
  try {stream.write(o.toString().toByteArray(Charsets.UTF_8));file.finishWrite(stream)}catch(t:Exception){file.failWrite(stream);throw t}
 }
 fun current(kind:ModeKind):Int=when(kind){ModeKind.MEDIA_VOLUME->audio.getStreamVolume(AudioManager.STREAM_MUSIC);ModeKind.SILENT->audio.ringerMode;ModeKind.DND->notifications.currentInterruptionFilter}
 private fun apply(kind:ModeKind,value:Int){when(kind){ModeKind.MEDIA_VOLUME->audio.setStreamVolume(AudioManager.STREAM_MUSIC,value,0);ModeKind.SILENT->audio.ringerMode=value;ModeKind.DND->notifications.setInterruptionFilter(value)}}
 private var observed=true
 fun execute(command:PhoneCommand.TemporaryMode,confirmed:Boolean):PhoneActionResult = synchronized(process.lock) {
  checkStart()
  val now = System.currentTimeMillis()
  // «Hasta que…» (1.48.0): the event is chosen (only one fits, or the panel asked with chips) and the condition checked
  // before anything changes; its cap is the end.
  val until = command.until?.let { asked ->
   when (val binding = UntilWatch.bind(context, asked, now)) {
    is UntilRules.Binding.Bound -> binding.until
    is UntilRules.Binding.Choose -> return PhoneActionResult(UntilText.SEVERAL, outcome = PhoneActionOutcome.REJECTED)
    is UntilRules.Binding.Rejected -> return PhoneActionResult(binding.message, outcome = PhoneActionOutcome.REJECTED)
   }
  }
  if (until != null) UntilWatch.startProblem(context, until, now)?.let { return PhoneActionResult(it, outcome = PhoneActionOutcome.REJECTED) }
  @Suppress("NAME_SHADOWING") val command = if (until != null) command.copy(until = until) else command
  val expiresAt = until?.let { UntilRules.capAt(it, now) } ?: command.deadlineMillis ?: (now + command.seconds.toLong() * 1000)
  if (expiresAt - now !in 1..86_400_000) return PhoneActionResult(
   "La hora de restauración ya pasó o queda fuera de las próximas 24 horas. Indicá otra hora.",
   outcome = PhoneActionOutcome.REJECTED
  )
  if(context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return PhoneActionResult("Permití las notificaciones para mostrar el modo temporal y su botón de restauración.",needsNotifications=true,outcome=PhoneActionOutcome.NEEDS_INPUT)
  if(!TemporaryModePolicy.admits(read())) return PhoneActionResult("Ya hay un modo temporal activo. Podés terminarlo y restaurar antes de iniciar otro.",outcome=PhoneActionOutcome.REJECTED)
  if(command.kind!=ModeKind.MEDIA_VOLUME && !notifications.isNotificationPolicyAccessGranted) return PhoneActionResult("Para silenciar llamadas/notificaciones o usar No molestar, habilitá el acceso correspondiente.",accessSettingsAction=Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,outcome=PhoneActionOutcome.REJECTED)
  if(command.kind==ModeKind.MEDIA_VOLUME && audio.isVolumeFixed) return PhoneActionResult("Este dispositivo tiene volumen fijo.",outcome=PhoneActionOutcome.REJECTED)
  val exact=alarms.canScheduleExactAlarms()
  if(!exact && !command.approximate) {
   val approximate = command.copy(approximate = true)
   return PhoneActionResult(
    "${PhoneCommandCodec.summary(approximate)}. Android puede demorar la restauración con el ahorro de batería. ¿Aceptás?",
    confirmation = approximate, outcome = PhoneActionOutcome.NEEDS_INPUT
   )
  }
  if(!confirmed) return PhoneActionResult("${PhoneCommandCodec.summary(command)}. Las alarmas y la conectividad no se modifican. ¿Confirmás?",confirmation=command,outcome=PhoneActionOutcome.NEEDS_INPUT)
  val applied=when(command.kind){ModeKind.MEDIA_VOLUME->audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)*command.percent/100;ModeKind.SILENT->AudioManager.RINGER_MODE_SILENT;ModeKind.DND->NotificationManager.INTERRUPTION_FILTER_PRIORITY}
  val lease=ModeLease(UUID.randomUUID().toString(),command.kind,current(command.kind),applied,expiresAt,true,exact && !command.approximate,until)
  write(lease)
  try {
   // Starting from a user action permits the visible foreground observer.
   val service=Intent(context,TemporaryModeService::class.java)
   // From the background Android 12+ may refuse a foreground service (1.20.0): the mode still applies and restores
   // by its alarm; only the visible «Terminar» and the watch for manual changes are missing until Insto opens.
   observed=runCatching {context.startForegroundService(service)}.isSuccess
   schedule(lease,exact && !command.approximate)
   until?.let { UntilWatch.started(context, it) }
   process.pendingObservationUntil = SystemClock.elapsedRealtime() + OutcomeSettling.PLATFORM_MILLIS
   apply(lease.kind,lease.applied)
   if (current(lease.kind) == lease.applied) process.pendingObservationUntil = 0L
  } catch(t:Exception) {
   process.pendingObservationUntil = 0L
   if(current(lease.kind)==lease.applied) runCatching {apply(lease.kind,lease.original)}
   write(null);alarms.cancel(pending());context.stopService(Intent(context,TemporaryModeService::class.java));throw t
  }
  if(until!=null) return PhoneActionResult(UntilText.card(label(command),until,expiresAt) +
   (if(observed) "" else " Android no permitió mostrar su aviso desde segundo plano; igual termina a su hora.") +
   " Podés decir: terminá el modo.", modeLease = lease)
  PhoneActionResult("Modo temporal aplicado. La restauración será ${if(command.approximate) "aproximada" else "programada"}." +
   (if(observed) "" else " Android no permitió mostrar su aviso desde segundo plano; igual se restaura a su hora.") +
   " Podés decir: terminá el modo y restaurá ahora.", modeLease = lease)
 }
 /**
  * A voice correction of the active mode (1.38.1), in place: the same lease gets its new end (and level, for media
  * volume), its alarm is rescheduled and its notice updated. Nothing is ended nor created, and before [confirmed] or
  * on any failure the mode stays exactly as it was. [leaseId] is the lease the corrected action created.
  */
 fun edit(leaseId:String?,previous:PhoneCommand.TemporaryMode,command:PhoneCommand.TemporaryMode,confirmed:Boolean):PhoneActionResult = synchronized(process.lock) {
  checkStart()
  val now=System.currentTimeMillis()
  val lease=read()
  val ready=when(val edit=TemporaryModePolicy.edit(lease,leaseId,previous,command,now,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))) {
   is TemporaryModePolicy.Edit.Rejected -> return PhoneActionResult(edit.message,outcome=PhoneActionOutcome.REJECTED)
   is TemporaryModePolicy.Edit.Ready -> edit.lease
  }
  val old=checkNotNull(lease)
  if(ready.applied!=old.applied && audio.isVolumeFixed) return PhoneActionResult("Este dispositivo tiene volumen fijo. No cambié nada.",outcome=PhoneActionOutcome.REJECTED)
  val exact=ready.exact && (alarms.canScheduleExactAlarms())
  val updated=ready.copy(exact=exact)
  val end=clock(updated.expiresAt)
  if(!confirmed) return PhoneActionResult("${ActionCorrectionParser.summary(previous,command)}. Termina a las $end" +
   (if(old.exact && !exact) "; Android puede demorar la restauración con el ahorro de batería" else "") + ". ¿Confirmás?",
   confirmation=command,outcome=PhoneActionOutcome.NEEDS_INPUT)
  write(updated)
  try {
   if(updated.applied!=old.applied) {
    process.pendingObservationUntil = SystemClock.elapsedRealtime() + OutcomeSettling.PLATFORM_MILLIS
    apply(updated.kind,updated.applied)
    if(current(updated.kind)==updated.applied) process.pendingObservationUntil = 0L
   }
   schedule(updated,exact)
  } catch(t:Exception) {
   // Back to the mode as it was: its value, its end and its alarm.
   process.pendingObservationUntil = 0L
   runCatching {write(old)}
   if(updated.applied!=old.applied) runCatching {apply(old.kind,old.applied)}
   runCatching {schedule(old,old.exact && (alarms.canScheduleExactAlarms()))}
   return PhoneActionResult("No pude cambiar el modo temporal. Sigue como estaba.",outcome=PhoneActionOutcome.REJECTED)
  }
  runCatching {refreshNotice(updated)}
  PhoneActionResult("Modo temporal cambiado. Termina a las $end.",modeLease=updated)
 }
 /** The visible notice, when it is on screen, shows the new end. */
 private fun refreshNotice(lease:ModeLease) {
  if(context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return
  if(notifications.activeNotifications.none { it.id==TemporaryModeService.NOTIFICATION_ID }) return
  notifications.notify(TemporaryModeService.NOTIFICATION_ID,TemporaryModeService.notification(context,lease))
 }
 private fun clock(at:Long)=java.text.SimpleDateFormat("H:mm",java.util.Locale.ROOT).format(java.util.Date(at))
 private fun schedule(lease:ModeLease,exact:Boolean){
  // «Hasta que…» (1.48.0): the alarm also wakes at the next moment worth reading (the event's end, a wifi departure).
  val at=lease.until?.let { UntilWatch.alarmAt(context,lease.expiresAt,it,System.currentTimeMillis()) } ?: lease.expiresAt
  if(exact)alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending(at,true)) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending(at,false))
 }
 private fun label(command:PhoneCommand.TemporaryMode)=when(command.kind){ModeKind.DND->"No molestar";ModeKind.SILENT->"Silencio";ModeKind.MEDIA_VOLUME->"Volumen al ${command.percent} %"}
 fun observeManualChange() = synchronized(process.lock) {
  val lease = read() ?: return@synchronized
  if (!lease.owned) return@synchronized
  if (current(lease.kind) == lease.applied) process.pendingObservationUntil = 0L
  else if (SystemClock.elapsedRealtime() >= process.pendingObservationUntil) write(lease.copy(owned = false))
 }
 internal fun undo(id: String): Boolean = synchronized(process.lock) {
  checkStart()
  val lease = read()?.takeIf { it.id == id } ?: return@synchronized false
  if (!TemporaryModePolicy.canRestore(lease, current(lease.kind))) return@synchronized false
  if (lease.until != null) UntilWatch.endedByHand()
  finish(lease, restore = true)
  true
 }
 fun end(force:Boolean=false):PhoneActionResult=synchronized(process.lock){
  checkStart()
  val lease=read()?:return@synchronized PhoneActionResult("No hay un modo temporal activo.")
  val restore=force || TemporaryModePolicy.canRestore(lease,current(lease.kind))
  if(lease.until!=null) UntilWatch.endedByHand()
  finish(lease, restore)
  PhoneActionResult(if(restore)"Modo terminado y estado anterior restaurado." else "Modo terminado. Conservé el cambio manual del teléfono.")
 }
 /**
  * The expiry of lease [id], decided and finished under one lock so the record says what really happened: restored
  * when the value was still the applied one, kept when it was changed by hand. Null when that lease is gone.
  */
 internal fun expire(id:String):TemporaryModePolicy.Expiry? = synchronized(process.lock) {
  checkStart()
  val lease=read()?.takeIf { it.id==id } ?: return@synchronized null
  val expiry=TemporaryModePolicy.atExpiry(lease,current(lease.kind))
  finish(lease,restore=expiry==TemporaryModePolicy.Expiry.RESTORE)
  expiry
 }
 private fun finish(lease: ModeLease, restore: Boolean) {
  process.pendingObservationUntil = 0L
  if (restore) apply(lease.kind, lease.original)
  write(null)
  if (lease.until != null) UntilWatch.refresh(context)
  alarms.cancel(pending())
  context.stopService(Intent(context, TemporaryModeService::class.java))
 }
 fun reconcile(boot:Boolean=false){synchronized(process.lock){
  checkStart()
  val lease=read()?:return
  // A reboot keeps ownership (1.38.1): before, it dropped it and the mode was never restored. A manual change is still
  // never overwritten, because expiry restores only a value equal to the applied one.
  if(boot) write(TemporaryModePolicy.afterRestart(lease))
  val now=System.currentTimeMillis()
  // «Hasta que…» (1.48.0): the condition or the cap, whichever comes first; without a condition, only the end.
  val ending=UntilWatch.ending(context,lease.until,lease.expiresAt,now)
  if(ending!=UntilRules.Ending.WAIT) {
   TemporaryModeRestorations.restore(context,this,lease)
   lease.until?.let { UntilWatch.ended(context,it,ending,now) }
  }
  else {
   val remaining=read()?:return
   schedule(remaining,remaining.exact && (alarms.canScheduleExactAlarms()))
  }
 }}
 fun loseOwnership(){synchronized(process.lock){checkStart();read()?.let {write(it.copy(owned=false))}}}
 /**
  * A new process (1.20.0): nobody watched for manual changes in the gap, but the value Insto applied is still there
  * if nobody touched it, and [TemporaryModePolicy.canRestore] checks exactly that at expiry. Ownership is kept; a
  * value that differs from the applied one when it expires is a manual change and is never overwritten.
  */
 fun markUnobserved(){synchronized(process.lock){checkStart()}}
 /**
  * 1.58.0: [markUnobserved] runs off the main thread at the process start, so whatever of the temporary mode comes
  * first in a new process (an expiry, a boot, a new mode) does that check first, once, under the same lock.
  */
 private fun checkStart() {
  if (process.checkedAtStartup) return
  observeManualChange()
  process.checkedAtStartup = true
 }

 companion object {
  private val sharedProcess = TemporaryModeProcessState()
  const val EXPIRE = "com.example.phone.EXPIRE_TEMPORARY_MODE"
 }
}
