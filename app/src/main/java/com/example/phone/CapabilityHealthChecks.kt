package com.example.phone

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.speech.SpeechRecognizer
import com.example.alarmvoice.AlarmVoiceModel
import com.example.alarmvoice.AlarmVoiceSettings
import com.example.audio.FloatingVoiceCapture
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Providers contribute bounded probes using their own contracts and adapters. */
internal fun interface CapabilityHealthContributor {
  fun checks(): List<HealthCheck>
}

internal class AndroidHealthChecks(private val app: Context) : CapabilityHealthContributor {
  override fun checks(): List<HealthCheck> = buildList {
    fun add(id: String, label: String, probe: () -> HealthObservation) {
      add(HealthCheck(id, label) { probe() })
    }
    fun readiness(id: String, capability: InstinctReadiness.Capability) {
      add(id, capability.label) {
        val granted = InstinctReadiness.granted(app, capability)
        if (capability == InstinctReadiness.Capability.BATTERY && !granted) status(HealthCode.LIMITED, authorized = false)
        else permission(granted)
      }
    }
    fun permission(id: String, label: String, vararg permissions: String) {
      add(id, label) { permission(permissions.all(::granted)) }
    }
    add("assistant.role", "Asistente predeterminado") {
      configured(com.example.assist.AssistantRoleHelper.isDefaultAssistant(app))
    }
    add("assistant.activation", "Botones y accesos de activación") { status(HealthCode.DECLARATION) }
    // 1.73.0: what the preferences cache is serving now (it reports its own failures and recoveries as they happen).
    add(com.example.data.AssistantPreferencesCache.HEALTH_ID, "Preferencias del asistente") {
      when (com.example.data.AssistantPreferencesCache.of(app).status.value) {
        com.example.data.AssistantPreferencesCache.Status.STORED -> status(HealthCode.VERIFIED)
        com.example.data.AssistantPreferencesCache.Status.LOADING -> status(HealthCode.UNKNOWN)
        com.example.data.AssistantPreferencesCache.Status.DEFAULTS,
        com.example.data.AssistantPreferencesCache.Status.UNAVAILABLE -> status(HealthCode.PREFERENCES_UNREADABLE)
      }
    }
    permission("microphone.permission", "Permiso de micrófono", Manifest.permission.RECORD_AUDIO)
    add("microphone", "Acceso efectivo al micrófono") {
      when {
        !granted(Manifest.permission.RECORD_AUDIO) -> permission(false)
        !app.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) -> status(HealthCode.UNSUPPORTED)
        else -> permission(true)
      }
    }
    add(HealthCheck("microphone.test", "Capturar señal del micrófono", effect = HealthEffect.TEMPORARY_STATE, verifies = "microphone") {
      if (!granted(Manifest.permission.RECORD_AUDIO)) permission(false)
      else {
        try {
          val input = FloatingVoiceCapture.openMicrophone()
          try {
            val samples = ShortArray(320)
            var signal = false
            repeat(30) {
              if (!signal) {
                val length = runInterruptible { input.read(samples, 0, samples.size) }
                signal = length > 0 && (0 until length).any { samples[it] != 0.toShort() }
              }
            }
            status(if (signal) HealthCode.VERIFIED else HealthCode.MICROPHONE, evidence = HealthEvidence.ACTIVE_TEST)
          } finally {
            try { input.stop() } finally { input.release() }
          }
        } catch (error: kotlinx.coroutines.CancellationException) {
          throw error
        } catch (_: Exception) {
          status(HealthCode.MICROPHONE, evidence = HealthEvidence.ACTIVE_TEST)
        }
      }
    })
    readiness("notifications.media", InstinctReadiness.Capability.NOTIFICATION_LISTENER)
    val listener = ComponentName(app, NotificationAccessService::class.java)
    fun listenerGranted() =
      app.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(listener) == true
    add(HealthCheck("notifications.listener", "Lectura de notificaciones", recovery = {
      check(listenerGranted())
      NotificationListenerService.requestRebind(listener)
      kotlinx.coroutines.withTimeoutOrNull(2_000L) {
        while (NotificationAccessService.connected == null) kotlinx.coroutines.delay(100)
      }
    }) {
      when {
        !listenerGranted() -> permission(false)
        NotificationAccessService.connected != null -> status(HealthCode.VERIFIED, authorized = true)
        else -> status(HealthCode.PROVIDER_DOWN, authorized = true)
      }
    })
    readiness("notifications.post", InstinctReadiness.Capability.NOTIFICATIONS)
    readiness("system.battery", InstinctReadiness.Capability.BATTERY)
    readiness("system.exact_alarms", InstinctReadiness.Capability.EXACT_ALARMS)
    readiness("system.accessibility", InstinctReadiness.Capability.ACCESSIBILITY)
    // Optional: without the permission (granted from a computer) the person turns accessibility back on by hand.
    add("system.banking_reactivation", "Reactivar la accesibilidad después del modo banco") {
      bankingReactivation(com.example.banking.BankingModeAndroid.canReactivate(app),
        com.example.banking.BankingModeAndroid.BankingAutoSettings(app).config().reactivate,
        com.example.banking.BankingModeAndroid.hasUsageAccess(app))
    }
    // 1.53.0: in InstinctReadiness since 1.20, but never checked here.
    readiness("system.dnd", InstinctReadiness.Capability.DND_ACCESS)
    readiness("camera.permission", InstinctReadiness.Capability.CAMERA)
    add("location", "Ubicación (lugares, clima y rutas)") {
      permission(granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    add("location.background", "Ubicación en segundo plano (llegar y salir)") {
      when {
        SavedPlacesRepository(app).aliases().isEmpty() -> optional(false)
        !PlaceTriggers.locationGranted(app) -> permission(false)
        !PlaceTriggers.backgroundGranted(app) -> status(HealthCode.LIMITED, authorized = false)
        else -> permission(true)
      }
    }
    add(HealthCheck("clock.insto", "Temporizadores y alarmas de Insto", recovery = {
      com.example.clock.LocalClockController.rearm(app)
    }) {
      when {
        !InstinctReadiness.granted(app, InstinctReadiness.Capability.EXACT_ALARMS) -> permission(false)
        !com.example.clock.LocalClockController.allArmed(app) -> status(HealthCode.JOB_MISSING, authorized = true)
        else -> permission(true)
      }
    })
    add("temporary_mode", "Modos temporales") { status(HealthCode.DECLARATION) }
    add("system.foreground", "Servicios en primer plano") { permission(granted(Manifest.permission.FOREGROUND_SERVICE)) }
    add("system.locked", "Ejecución con pantalla bloqueada") {
      status(if (app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true)
        HealthCode.LIMITED else HealthCode.PREFLIGHT)
    }
    add("notifications.fullscreen", "Notificaciones de pantalla completa") {
      permission(if (Build.VERSION.SDK_INT >= 34) app.getSystemService(NotificationManager::class.java)
        ?.canUseFullScreenIntent() == true else granted(Manifest.permission.USE_FULL_SCREEN_INTENT))
    }
    permission("contacts", "Lectura de contactos", Manifest.permission.READ_CONTACTS)
    permission("calendar.read", "Lectura de calendario", Manifest.permission.READ_CALENDAR)
    permission("calendar.write", "Escritura de calendario", Manifest.permission.WRITE_CALENDAR)
    add("open_app", "Apertura de aplicaciones") {
      val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      status(if (app.packageManager.queryIntentActivities(launcher, 0).isNotEmpty()) HealthCode.PREFLIGHT else HealthCode.LIMITED)
    }
    add(ShortcutResolver.CAPABILITY, "Accesos directos de Android") {
      when (AndroidShortcutEngine.of(app).state.value.access) {
        ShortcutAccess.GRANTED -> status(HealthCode.PREFLIGHT, authorized = true)
        ShortcutAccess.DENIED -> permission(false)
        ShortcutAccess.LOCKED -> status(HealthCode.UNLOCK)
        ShortcutAccess.ERROR -> status(HealthCode.SYSTEM)
        ShortcutAccess.CHECKING -> if (AndroidShortcutEngine.of(app).hasPermission()) permission(true) else permission(false)
      }
    }
    add("voice.recognizer", "Reconocimiento de Android") {
      status(if (SpeechRecognizer.isRecognitionAvailable(app)) HealthCode.PREFLIGHT else HealthCode.UNSUPPORTED)
    }
    add(LOCAL_TRANSCRIPTION, "Transcripción local de respaldo") { configured(modelInstalled()) }
    add("voice.tts", "Síntesis de voz") {
      val services = app.packageManager.queryIntentServices(Intent("android.intent.action.TTS_SERVICE"), 0)
      status(if (services.isEmpty()) HealthCode.UNSUPPORTED else HealthCode.PREFLIGHT)
    }
    add("voice.playback", "Reproducción de audio") {
      status(if (app.getSystemService(AudioManager::class.java) != null) HealthCode.PREFLIGHT else HealthCode.UNSUPPORTED)
    }
    val model = AlarmVoiceModel(app)
    // 1.53.0: «vosk.installed» read the same files; its stored evidence counts under this id.
    add("vosk.files", "Modelo de voz local (Vosk)") {
      status(if (model.hasRequiredFiles()) HealthCode.PREFLIGHT else HealthCode.MODEL_FILES)
    }
    add("vosk.load", "Carga de Vosk") {
      status(if (model.hasRequiredFiles()) HealthCode.PREFLIGHT else HealthCode.MODEL_FILES)
    }
    add(HealthCheck("vosk.test", "Probar carga de Vosk", timeoutMillis = 12_000L, effect = HealthEffect.RESOURCE, verifies = "vosk.load") {
      if (!model.hasRequiredFiles()) status(HealthCode.MODEL_FILES)
      else runInterruptible {
        // The shared instance: a test never loads a second copy beside the alarm's or the transcription's.
        status(com.example.speech.LocalSpeechModel.obtain(app)?.let { it.close(); HealthCode.VERIFIED } ?: HealthCode.MODEL_LOAD,
          evidence = HealthEvidence.ACTIVE_TEST)
      }
    })
    LocalIntentRegistry.default.definitions.filter { it.unavailable != null }.forEach {
      val id = it.id
      add(id, it.description) { status(HealthCode.UNSUPPORTED) }
    }
    val alarm = AlarmVoiceSettings(app)
    add("alarm.listening", "Escucha durante alarmas") {
      when {
        !alarm.isEnabled() -> optional(false)
        !granted(Manifest.permission.RECORD_AUDIO) -> permission(false)
        !model.hasRequiredFiles() -> status(HealthCode.MODEL_FILES)
        else -> configured(true)
      }
    }
    add("alarm.stop_voice", "Detener alarmas con la voz") {
      if (alarm.isEnabled()) status(HealthCode.DECLARATION, configured = true) else optional(false)
    }
  }

  private fun modelInstalled() = AlarmVoiceModel(app).hasRequiredFiles()

  companion object {
    /** Replaces «voice.vosk_diagnostics» (until 1.35): its stored evidence is read under this id. */
    const val LOCAL_TRANSCRIPTION = "voice.local_transcription"
  }

  private fun granted(name: String) = app.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
}

internal class AiHealthChecks(private val app: Context) : CapabilityHealthContributor {
  override fun checks() = listOf(
    HealthCheck("ai.gemini", "Gemini · interpretación") {
      val settings = GeminiSettings(app)
      if (settings.enabledFlag()) credentials(settings.keyStatus()) else optional(false)
    },
    HealthCheck("ai.groq", "Groq · historial combinado") { status(HealthCode.DECLARATION) },
    HealthCheck("ai.groq_verify", "Groq · verificación") { credentials(GroqKeyStore(app).read().status) },
    HealthCheck("ai.groq_extraction", "Groq · extracción") { credentials(GroqKeyStore(app).read().status) },
    HealthCheck("ai.transcription", "Transcripción remota") { credentials(GroqKeyStore(app).read().status) },
    // Gemini Transcribe 1, with the Gemini key: off (optional) while Gemini is switched off or has no key.
    HealthCheck(com.example.speech.TranscriptionHealth.GEMINI, "Transcripción · Gemini Transcribe 1") {
      val settings = GeminiSettings(app)
      if (settings.enabledFlag()) credentials(settings.keyStatus()) else optional(false)
    },
    // Gemini Transcribe Live 1 (the microphone in directo), with the same Gemini key: optional while it is off.
    HealthCheck(com.example.speech.TranscriptionHealth.GEMINI_LIVE, "Transcripción · Gemini Transcribe Live 1") {
      val settings = GeminiSettings(app)
      if (settings.enabledFlag()) credentials(settings.keyStatus()) else optional(false)
    },
    // The two above only read the key: these send a short sample phrase to the real model (docs/CENTRO-DE-SALUD.md).
    // A success here is what clears a failure seen while using the app; the key check never can.
    HealthCheck(com.example.speech.TranscriptionHealth.GEMINI_TEST, "Probar Gemini Transcribe 1",
      timeoutMillis = com.example.speech.TranscriptionHealthProbe.TIMEOUT_MILLIS, effect = HealthEffect.RESOURCE,
      verifies = com.example.speech.TranscriptionHealth.GEMINI) {
      geminiTest { key, samples ->
        val file = File.createTempFile("salud-transcripcion", ".m4a", app.cacheDir)
        try {
          runInterruptible(Dispatchers.IO) { com.example.audio.AacAudioWriter(file).use { it.write(samples) } }
          com.example.speech.TranscriptionHealthProbe.transcribe(
            com.example.speech.GeminiTranscriber({ key }, diagnostics = false), file)
        } finally { file.delete() }
      }
    },
    HealthCheck(com.example.speech.TranscriptionHealth.GEMINI_LIVE_TEST, "Probar Gemini Transcribe Live 1",
      timeoutMillis = com.example.speech.TranscriptionHealthProbe.TIMEOUT_MILLIS, effect = HealthEffect.RESOURCE,
      verifies = com.example.speech.TranscriptionHealth.GEMINI_LIVE) {
      geminiTest { key, samples ->
        com.example.speech.TranscriptionHealthProbe.live(samples) { scope ->
          com.example.speech.TranscriptionHealthProbe.liveSession(scope, { key })
        }
      }
    },
    HealthCheck("ai.llm", "Interpretación con IA") {
      val settings = GeminiSettings(app)
      if (settings.enabledFlag()) credentials(settings.keyStatus()) else optional(false)
    },
    HealthCheck("ai.breaker", "Circuito de Gemini") { status(HealthCode.DECLARATION) },
    HealthCheck("ai.fallback", "Fallback remoto") { credentials(GroqKeyStore(app).read().status) },
    HealthCheck("ai.learned_phrases", "Frases aprendidas") { optional(com.example.data.LearnedPhraseStore(app).healthEnabled()) },
    HealthCheck("ai.learned_patterns", "Patrones aprendidos") { optional(com.example.data.LearnedPhraseStore(app).healthEnabled()) },
    // 1.53.0: «Cómo llegar» (Google Routes) and Spotify keep their own keys; read locally, without a call.
    HealthCheck("routes.key", "Google Routes · cómo llegar") {
      when (GroqKeyStore(app, "routes").read().status) {
        StoredKey.Status.MISSING -> optional(false)
        StoredKey.Status.UNREADABLE -> status(HealthCode.CREDENTIAL_UNREADABLE, configured = false)
        StoredKey.Status.PRESENT -> status(if (app.internetValidated()) HealthCode.PREFLIGHT else HealthCode.OFFLINE, configured = true)
      }
    },
    // 1.107.0: «Lluvia inminente (prueba)». Since 1.118.0 a saved key is not enough: a recent answer and being able to notify.
    HealthCheck("rainbow.key", "Rainbow Weather · lluvia inminente") {
      val nowcast = com.example.phone.nowcast.RainNowcastScheduler.status(app)
      status(nowcast.code, configured = nowcast.code !in setOf(HealthCode.DISABLED, HealthCode.CREDENTIAL_UNREADABLE),
        authorized = if (nowcast.code == HealthCode.PERMISSION || nowcast.code == HealthCode.SYSTEM) false else null)
    },
    HealthCheck("spotify.account", "Cuenta de Spotify") {
      val account = SpotifyAccount(app)
      when {
        account.hasUnreadableGrant() -> status(HealthCode.CREDENTIAL_UNREADABLE, configured = false)
        !account.linked() -> optional(false)
        account.missingPlaybackScopes() -> status(HealthCode.SCOPES, configured = true)
        else -> status(HealthCode.PREFLIGHT, configured = true)
      }
    },
    // Fed by real use (SpotifyHealth): checking them never plays anything nor asks Spotify.
    HealthCheck("spotify.playback", "Reproducción en Spotify") {
      if (SpotifyAccount(app).linked()) status(HealthCode.DECLARATION) else optional(false)
    },
    HealthCheck("spotify.catalog", "Sincronización de tu música de Spotify") {
      if (SpotifyAccount(app).linked()) status(HealthCode.DECLARATION) else optional(false)
    },
    HealthCheck("ai.router", "Router local", ttlMillis = 60 * 60_000L) {
      val local = PhoneCommandParser().parse("poné el volumen al treinta")
      status(if (local == PhoneRoute.Local(PhoneCommand.Volume(VolumeOp.SET, 30))) HealthCode.VERIFIED
      else HealthCode.INTERPRETATION, evidence = HealthEvidence.ACTIVE_TEST)
    },
  )

  /**
   * A transcription test with the Gemini key and the bundled sample: off while Gemini is off, the key's problem
   * without it, else [test]'s code as the evidence of an active test.
   */
  private suspend fun geminiTest(test: suspend (key: String, samples: ShortArray) -> HealthCode): HealthObservation {
    val settings = GeminiSettings(app)
    if (!settings.enabledFlag()) return optional(false)
    val key = settings.readKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return when (settings.keyStatus()) {
      StoredKey.Status.MISSING -> status(HealthCode.CREDENTIAL_MISSING, configured = false)
      else -> status(HealthCode.CREDENTIAL_UNREADABLE, configured = false)
    }
    val samples = runInterruptible(Dispatchers.IO) {
      app.assets.open(com.example.speech.TranscriptionHealthProbe.SAMPLE_ASSET).use { it.readBytes() }
    }.let(com.example.speech.TranscriptionHealthProbe::samples)
    val code = test(key, samples)
    return status(code, configured = true, evidence = HealthEvidence.ACTIVE_TEST)
  }

  private fun credentials(key: StoredKey.Status) = when (key) {
    StoredKey.Status.MISSING -> status(HealthCode.CREDENTIAL_MISSING, configured = false)
    StoredKey.Status.UNREADABLE -> status(HealthCode.CREDENTIAL_UNREADABLE, configured = false)
    StoredKey.Status.PRESENT -> status(if (app.internetValidated()) HealthCode.PREFLIGHT else HealthCode.OFFLINE, configured = true)
  }
}

/**
 * WhatsApp is how Insto sends messages and voice notes to people. Since 1.67.0 the agent is on Slack ([AgentHealthChecks]):
 * the pinned contact is no longer a check. Since 1.75.0 the screen capture goes to the ChatGPT app, which must be
 * installed and take an image share (Slack is not involved). These probes only
 * read local state. A real send is still the only evidence that WhatsApp accepted it.
 */
internal class WhatsAppHealthChecks(private val app: Context) : CapabilityHealthContributor {
  private suspend fun preferences() = com.example.data.AssistantPreferencesCache.of(app).awaitCurrent()

  override fun checks(): List<HealthCheck> = listOf(
    HealthCheck("whatsapp.installed", "WhatsApp instalado") {
      configured(com.example.whatsapp.WhatsAppDispatcher.resolveTargetPackage(app, preferences().preferredFlavor) != null)
    },
    HealthCheck("whatsapp.autosend", "Envío automático por WhatsApp") {
      val health = com.example.assist.AutoSendHealthReader.read(app, preferences().preferredFlavor)
      when (health.state) {
        com.example.assist.AutoSendHealth.State.DISABLED -> permission(false)
        com.example.assist.AutoSendHealth.State.NEEDS_REVIEW -> status(HealthCode.LIMITED, authorized = true)
        com.example.assist.AutoSendHealth.State.READY, com.example.assist.AutoSendHealth.State.UNVERIFIED_VERSION -> permission(true)
      }
    },
    // 1.80.0: whether a direct reply can be offered now; counts only, never a conversation's title.
    HealthCheck("whatsapp.reply", "Responder WhatsApp desde Insto") {
      status(WhatsAppReplyHealth.code(WhatsAppReplySettings.isEnabled(app), WhatsAppReplyStore.shared.status()))
    },
    HealthCheck("screen.capture", "Captura de pantalla para ChatGPT") {
      val accessibility = com.example.assist.PingAutoSendAccessibilityService
      when {
        !com.example.assist.ScreenshotSettings(app).enabled() -> optional(false)
        !accessibility.isEnabled(app) -> permission(false)
        !accessibility.isConnected() -> status(HealthCode.PROVIDER_DOWN, authorized = true)
        accessibility.needsReactivationForImages() -> status(HealthCode.SYSTEM, authorized = false)
        !com.example.assist.ChatGptImageDispatcher.available(app) -> status(HealthCode.CONFIG, configured = false, authorized = true)
        else -> status(HealthCode.PREFLIGHT, configured = true, authorized = true)
      }
    },
  )
}

/**
 * The agent on Slack (1.67.0): the token, the DM (or, 1.67.1, the chosen channel), the last send, the inbox, the outbox and the move. Local state only;
 * the token is never read beyond whether it exists, and nothing is sent to check.
 */
internal class AgentHealthChecks(private val app: Context) : CapabilityHealthContributor {
  private fun slackCode(error: String?): HealthCode = when (error) {
    null -> HealthCode.VERIFIED
    "invalid_auth", "not_authed", "token_revoked", "token_expired", "account_inactive" -> HealthCode.CREDENTIAL_REJECTED
    "missing_scope" -> HealthCode.CONFIG
    SlackError.RATE_LIMITED -> HealthCode.RATE_LIMIT
    SlackError.NETWORK -> HealthCode.OFFLINE
    "channel_not_found", "not_in_channel", SlackError.NOT_CONFIGURED -> HealthCode.CONFIG
    else -> HealthCode.PROVIDER_DOWN
  }

  override fun checks(): List<HealthCheck> {
    val settings = DotSlackSettings(app)
    return listOf(
      HealthCheck("agent.slack.token", "Token de Slack") {
        if (!settings.hasToken()) status(HealthCode.CREDENTIAL_MISSING, configured = false)
        else settings.status().authError?.let { status(slackCode(it), configured = true) } ?: configured(true)
      },
      // 1.67.1: the conversation Insto uses, the DM or the chosen channel (same id, so the history stays comparable).
      HealthCheck("agent.slack.dm", if (settings.config()?.usesChannel == true) "Canal de Slack con ${AgentIdentity.current}"
        else "Chat directo con ${AgentIdentity.current}") { configured(settings.config() != null) },
      HealthCheck("agent.slack.send", "Envíos a Slack") {
        val status = settings.status()
        when {
          !settings.configured() -> configured(false)
          status.sendAt == 0L -> status(HealthCode.DECLARATION, configured = true)
          else -> status(slackCode(status.sendError), configured = true, evidence = HealthEvidence.TRANSPORT)
        }
      },
      HealthCheck("agent.slack.inbox", "Lectura de órdenes por Slack") {
        val status = settings.status()
        when {
          !InstinctProposalSettings(app).isEnabled() -> optional(false)
          DotSlackInbox.blocker(app) == InstinctProposalIntake.Diagnosis.ONLY_MAILBOX -> optional(false)
          DotSlackInbox.blocker(app) != null -> configured(false)
          status.inboxAt == 0L -> status(HealthCode.DECLARATION, configured = true)
          status.restricted && status.inboxError == null -> status(HealthCode.LIMITED, configured = true)
          else -> status(slackCode(status.inboxError), configured = true, evidence = HealthEvidence.TRANSPORT)
        }
      },
      // 1.76.0: the Dot itself, by the end-to-end probe ([DotEcho]); only what the person ran, never a periodic test.
      HealthCheck("agent.slack.echo", "Respuesta de ${AgentIdentity.current} (prueba de ida y vuelta)") {
        val status = settings.status()
        val result = status.echoResult
        when {
          !settings.configured() -> configured(false)
          status.echo != null || result == null -> status(HealthCode.DECLARATION, configured = true)
          result.outcome == DotEchoResult.Outcome.VERIFIED -> status(HealthCode.VERIFIED, configured = true, evidence = HealthEvidence.ACTIVE_TEST)
          result.outcome == DotEchoResult.Outcome.FAILED -> status(HealthCode.NO_RESULT, configured = true, evidence = HealthEvidence.ACTIVE_TEST)
          else -> status(HealthCode.UNKNOWN, configured = true)
        }
      },
      HealthCheck("agent.outbox", "Cola de envíos al agente", recovery = { DotOutbox.rearm(app) }) {
        val (waiting, oldest) = DotOutbox.diagnosis(app)
        when {
          waiting == 0 -> status(HealthCode.PREFLIGHT)
          oldest != null && System.currentTimeMillis() - oldest > 10 * 60_000L -> status(HealthCode.LIMITED)
          else -> status(HealthCode.PREFLIGHT)
        }
      },
      HealthCheck("agent.migration", "Mudanza a Slack") {
        when {
          DotMigration.done(app) -> status(HealthCode.VERIFIED, configured = true)
          settings.config() != null -> configured(false)
          else -> optional(false)
        }
      },
    )
  }
}

internal class InstinctHealthChecks(private val app: Context) : CapabilityHealthContributor {
  override fun checks(): List<HealthCheck> = buildList {
    // 1.53.0: with Instinct's orders or the mailbox turned off, its checks say so instead of «Configuración incompleta».
    fun mailbox(ready: () -> HealthObservation): HealthObservation = InstinctMailboxSettings(app).let {
      when {
        it.switchedOff() -> optional(false)
        it.blocker() != null -> configured(false)
        else -> ready()
      }
    }
    add(HealthCheck("instinct.channel", "Comunicación con ${AgentIdentity.current}") {
      optional(InstinctProposalSettings(app).isEnabled())
    })
    add(HealthCheck("instinct.mailbox", "Buzón firmado") { mailbox { configured(true) } })
    add(HealthCheck("instinct.signature", "Validación de firmas") { mailbox { status(HealthCode.PREFLIGHT) } })
    add(HealthCheck("instinct.poll", "Entrega por sondeo") {
      if (InstinctMailboxSettings(app).blocker() != null) mailbox { configured(false) }
      else if (InstinctMailbox.status(app)?.failure != null)
        status(instinctMailboxHealth(InstinctMailbox.status(app)?.failure), evidence = HealthEvidence.TRANSPORT)
      else configured(true)
    })
    add(HealthCheck("instinct.poll_job", "Programación de la sincronización", recovery = { InstinctMailbox.rearm(app) }) {
      when {
        InstinctMailboxSettings(app).blocker() != null -> mailbox { configured(false) }
        InstinctMailbox.scheduled(app) -> status(HealthCode.VERIFIED)
        else -> status(HealthCode.JOB_MISSING)
      }
    })
    add(HealthCheck("instinct.push", "Entrega por push") {
      optional(InstinctDoorbell.active(app))
    })
    add(HealthCheck("instinct.relay", "Relé de ${AgentIdentity.current}") {
      if (!InstinctDoorbell.active(app)) optional(false) else configured(InstinctDoorbell.settings(app).state().relayConfirmed)
    })
    add(HealthCheck("instinct.journal", "Diario de ejecución") {
      InstinctExecutions.journal(app).recent(1)
      status(HealthCode.VERIFIED, evidence = HealthEvidence.JOURNAL)
    })
    add(HealthCheck("instinct.publication", "Publicación de acuses de ${AgentIdentity.current}") { status(HealthCode.DECLARATION) })
    add(HealthCheck("instinct.execution", "Ejecución local de ${AgentIdentity.current}") { status(HealthCode.DECLARATION) })
    add(HealthCheck("instinct.plans", "Planes autónomos") {
      if (!InstinctProposalSettings(app).isEnabled()) optional(false)
      else {
        InstinctExecutions.existingJournal(app)?.plans(active = true, limit = 1)
        configured(true)
      }
    })
    add(HealthCheck("instinct.workflows", "Workflows") {
      WorkflowStore(app).read()
      status(HealthCode.PREFLIGHT)
    })
    add(HealthCheck("instinct.routines", "Rutinas programadas") {
      optional(InstinctRoutineGrants(app).access().enabledNames().isNotEmpty())
    })
    add(HealthCheck("instinct.catalog", "Publicación del catálogo", recovery = {
      val result = runInterruptible { InstinctCatalogPublisher.publish(app) }
      check(result is InstinctCatalogPublisher.Outcome.Published || result == InstinctCatalogPublisher.Outcome.Unchanged)
    }) {
      if (!InstinctProposalSettings(app).isEnabled()) optional(false)
      else if (!InstinctCatalogPublisher.active(app)) configured(false)
      else if (InstinctCatalogPublisher.last(app).failure != null) status(InstinctCatalogPublisher.last(app).code ?: HealthCode.PROVIDER_DOWN)
      else if (InstinctCatalogPublisher.last(app).at?.let { System.currentTimeMillis() - it in 0..900_000L } == true)
        status(HealthCode.VERIFIED, configured = true, evidence = HealthEvidence.TRANSPORT)
      else configured(true)
    })
    add(HealthCheck("instinct.sync", "Sincronización de ${AgentIdentity.current}") {
      status(if (InstinctDoorbell.settings(app).state().informPending || InstinctPushDispatcher.inbox(app).size() > 0)
        HealthCode.LIMITED else HealthCode.DECLARATION)
    })
    add(HealthCheck("instinct.pending", "Órdenes pendientes o bloqueadas") {
      val recent = InstinctExecutions.existingJournal(app)?.recent(24).orEmpty()
      status(if (recent.any { it.state == ExecutionState.WAITING || it.state == ExecutionState.UNCERTAIN })
        HealthCode.LIMITED else HealthCode.PREFLIGHT, evidence = HealthEvidence.JOURNAL)
    })
    InstinctCapabilities.specs.values.filter { it.adapter != InstinctCapabilities.Adapter.OMNIREMOTE &&
      it.id !in setOf("open_app", ShortcutResolver.CAPABILITY) }.forEach { spec ->
      add(HealthCheck(spec.id, HealthCatalog.label(spec.id) ?: spec.id) {
        when {
          spec.permissions.any { !InstinctDeviceCapabilities.granted(app, it) } -> permission(false)
          InstinctDeviceCapabilities.blockers(app, spec) != null -> status(HealthCode.LIMITED)
          !spec.runsLocked && app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true -> status(HealthCode.UNLOCK)
          else -> permission(true)
        }
      })
    }
  }
}

internal fun status(code: HealthCode, configured: Boolean? = null, authorized: Boolean? = null,
  evidence: HealthEvidence = HealthEvidence.PREFLIGHT) = HealthObservation(code, evidence, configured, authorized)

internal fun configured(value: Boolean) = status(if (value) HealthCode.PREFLIGHT else HealthCode.CONFIG, configured = value)
/** 1.53.0: an optional feature; off is the person's choice, not a fault. */
internal fun optional(value: Boolean) = status(if (value) HealthCode.PREFLIGHT else HealthCode.DISABLED, configured = value)
/**
 * Insto turning its own accessibility back on after Modo banco: an extra, so nothing missing here is a fault. Without
 * the usage access it still works, but only when the person taps.
 */
internal fun bankingReactivation(permission: Boolean, switch: Boolean, usageAccess: Boolean) = when {
  !permission || !switch -> optional(false)
  !usageAccess -> status(HealthCode.LIMITED, configured = true, authorized = false)
  else -> optional(true)
}
internal fun permission(value: Boolean) = status(if (value) HealthCode.PREFLIGHT else HealthCode.PERMISSION, authorized = value)

internal fun Context.internetValidated(): Boolean {
  val manager = getSystemService(ConnectivityManager::class.java) ?: return false
  return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
}

internal fun healthSettings(app: Context, id: String): Intent {
  val readiness = when (id) {
    "notifications.listener", "notifications.media" -> InstinctReadiness.Capability.NOTIFICATION_LISTENER
    "notifications.post" -> InstinctReadiness.Capability.NOTIFICATIONS
    "system.exact_alarms" -> InstinctReadiness.Capability.EXACT_ALARMS
    "system.accessibility", "whatsapp.autosend", "screen.capture" -> InstinctReadiness.Capability.ACCESSIBILITY
    "system.battery" -> InstinctReadiness.Capability.BATTERY
    "system.dnd" -> InstinctReadiness.Capability.DND_ACCESS
    else -> null
  }
  val pkg = Uri.fromParts("package", app.packageName, null)
  return readiness?.let { InstinctReadiness.settingsIntent(app, it) } ?: when {
    id == "assistant.role" -> Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    id == "rainbow.app" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
    id == "rainbow.channel" -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
      .putExtra(Settings.EXTRA_CHANNEL_ID, com.example.phone.nowcast.RainNoticeChannel.ID)
    id == "rainbow.stop_channel" -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
      .putExtra(Settings.EXTRA_CHANNEL_ID, com.example.phone.nowcast.RainStopChannel.ID)
    id == "network" -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
    id == "notifications.fullscreen" && Build.VERSION.SDK_INT >= 34 -> Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg)
    id.startsWith("ai.") -> Intent(app, com.example.speech.GroqSettingsActivity::class.java)
    else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
  }
}
