package com.example

import android.app.Application
import com.example.data.AssistantPreferencesCache
import com.example.phone.TemporaryModeManager
import kotlinx.coroutines.launch

open class InstoApplication:Application() {
 /** Loaded once per process and kept current; the main thread reads it without waiting for DataStore. */
 val preferencesCache: AssistantPreferencesCache by lazy { AssistantPreferencesCache.create(this) }

 /** Inicio (1.63.0): the assistant's one session, shared by the pill and Inicio ([com.example.ui.AssistantSession]). */
 val assistantSession: com.example.ui.AssistantSession by lazy { com.example.ui.AssistantSession(this) }

 /** Bounded background work of the process: see [BackgroundScope]. */
 val background: BackgroundScope get() = BackgroundScope

 override fun onCreate() {
  super.onCreate()
  // Caja negra (1.43.0): where the reliability records go, and the uncaught handler first (it only notes and hands
  // the crash on). The exits Android recorded are read off the main thread, without delaying the start.
  runCatching { com.example.phone.ReliabilityFiles.init(noBackupFilesDir) }
  runCatching { com.example.phone.CrashLog.installHandler(this) }
  BackgroundScope.scope.launch {
   runCatching { com.example.phone.CrashLog.noteVersion(this@InstoApplication) }
   // Not deferred: Android keeps only the last exits, and short processes (an alarm, a push) would push them out.
   runCatching { com.example.phone.CrashLog.collect(this@InstoApplication) }
   // Pedidos en espera (1.43.0): the network is watched again only while some wait.
   runCatching { com.example.phone.PendingRequestNotice.watch(this@InstoApplication) }
  }
  // Debug builds only: disk or network work on the main thread, and leaked streams, show up in logcat («StrictMode»).
  if (BuildConfig.DEBUG) {
   android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder()
    .detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build())
   android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.Builder()
    .detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog().build())
  }
  // 1.58.0: nothing below reads or writes the disk on the main thread, in any process (pushes, alarms and jobs start one
  // too). One background sequence keeps the order that matters: the Centro de salud and its counters first, the
  // temporary mode's check of the gap (its own lock makes anything of the mode that comes first do it first), and the
  // alarm volumes restored before the timers are armed again.
  BackgroundScope.scope.launch {
   val app = this@InstoApplication
   runCatching { com.example.phone.CapabilityHealthRuntime.start(app) }
   // Centro de salud: local counters (accessibility events, mailbox polls) reach disk once a minute.
   runCatching { com.example.phone.LocalCountersStore.start(app) }
   // A gap between processes may contain manual changes that no observer could see: a value that differs from the one
   // Insto applied is one, and is kept; an unchanged value is still Insto's to restore (1.20.0).
   runCatching { TemporaryModeManager(app).markUnobserved() }
   // «Callar alarma con la voz» (1.25.0): an alarm volume left lowered by a process that died is restored.
   runCatching { com.example.alarmvoice.AlarmVolumeDucker.restoreLeftover(app) }
   runCatching { com.example.clock.TimerAlarmVolume.restore(app) }
   // 1.54.0: a timer that rang when the process died, or whose alarm a force stop dropped, is armed (or rings) again
   // now, and not only at the next boot or update. Nothing runs when no timer runs or rings.
   runCatching { com.example.clock.LocalClockController.rearmOnStart(app) }
   // 1.98.0: a scene whose process died, maybe in the middle of a step, ends if its time is over or has its end armed again.
   runCatching { com.example.phone.SceneRunner(app).reconcile() }
    .onFailure { com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.PROGRAMACION, it) }
   // 1.98.0: what Android's backup brought to a new installation comes back before anything else writes, once; then the
   // copy it takes is brought up to date with what is here.
   runCatching { com.example.backup.AndroidCopies.start(app) }
  }
  // Opening the panel asks whether Gemini has a usable key and is on; both are computed here once, off the main
  // thread, so the panel does not decrypt the key with the Keystore on every opening.
  BackgroundScope.scope.launch { runCatching { com.example.phone.GeminiSettings(this@InstoApplication).warmCache() } }
  // Modelos de IA (docs/MODELOS-IA.md): the configuration is read now and kept current, so a change in Ajustes applies
  // to the next request in every part of the process, and «Solo local» holds from the first upload attempt.
  com.example.ai.AiModelCenter.loader = {
    com.example.data.AssistantPreferencesRepository(this@InstoApplication).getCurrentPreferences().aiModels
  }
  // Kept current by [preferencesCache] below: every value it reads publishes the configuration (2026-12: a second,
  // empty collector of the same store used to map every change twice).
  // 1.45.0: the scenes' names for the grammar and the default travel mode, read once off the main thread.
  BackgroundScope.scope.launch {
   runCatching { com.example.phone.SceneStore(this@InstoApplication).warm() }
   // 1.48.0: the routines saved with «guardá eso como…» answer by their name.
   runCatching { com.example.phone.RoutineVoice.publish(com.example.phone.PanelHistory.routines(this@InstoApplication).read()) }
   runCatching { com.example.phone.RouteSettings(this@InstoApplication).warm() }
  }
  // Sugerencias proactivas (1.46.0): its alarm armed again (its own worker); disarmed when both switches are off. Its
  // switches are preferences on disk: read off the main thread too (1.58.0).
  BackgroundScope.scope.launch { runCatching { com.example.phone.ProactiveScheduler.signal(this@InstoApplication) } }
  // 1.107.0: «Lluvia inminente (prueba)», its own alarm; arms or cancels it, asks nothing.
  BackgroundScope.scope.launch { runCatching { com.example.phone.nowcast.RainNowcastScheduler.rearm(this@InstoApplication, com.example.phone.nowcast.NowcastRun.Arm.START) } }
  // 1.94.0: the reminders at a time. A force stop drops their alarm: what is due is told and the next one armed now.
  com.example.phone.TimeReminders.refreshSoon(this)
  preferencesCache // Starts loading now, before any screen, tile or widget asks for it.
  // 1.67.0: a move to Slack cut by a dead process is undone first; then the agent's name, the outbox and one read of
  // the DM (opening Insto is one of the inbox's triggers).
  BackgroundScope.scope.launch {
   runCatching { com.example.phone.DotMigration.recover(this@InstoApplication) }
   runCatching { com.example.phone.AgentIdentity.refresh(this@InstoApplication) }
   runCatching { com.example.phone.DotOutbox.rearm(this@InstoApplication) }
   runCatching { com.example.phone.DotSlackInbox.readSoon(this@InstoApplication) }
  }
  // 1.73.0: housekeeping that nothing waits for goes a few seconds later, on one thread, after the first screen, the
  // alarms and the pending sends. A process that ends sooner does it at its next start.
  val app = this
  BackgroundScope.afterStartup(
   { com.example.assist.ScreenshotFiles.cleanOnStart(app) },
   // The first start after an update publishes the catalog if its hash changed (1.18.0); the job decides.
   { com.example.phone.InstinctCatalogPublisher.changed(app) },
   // 1.69.0: what 1.68.0's answers in Insto left on the phone goes, once and silently.
   { com.example.phone.DotRepliesLeftovers.clean(app) },
   // 1.91.0: the files of the experiments the interpretation layer no longer has, the same way.
   { com.example.phone.InterpretationLeftovers.clean(app.noBackupFilesDir) },
   // 1.115.0: the channel of «Lluvia inminente», with its own sound, in place of the old one.
   { com.example.phone.nowcast.RainNoticeChannel.migrate(app) },
  )
 }
 /**
  * Memory pressure: the shared Vosk model (~40 MB native) is closed if nothing is using it. A lease in use (a ringing
  * alarm, a transcription) keeps it; the next use loads it again. Hiding the UI alone does not count.
  */
 override fun onTrimMemory(level: Int) {
  super.onTrimMemory(level)
  if (level != TRIM_MEMORY_UI_HIDDEN) com.example.speech.LocalSpeechModel.trim()
 }
}
