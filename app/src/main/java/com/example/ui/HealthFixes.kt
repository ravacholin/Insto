package com.example.ui

import com.example.phone.HealthCode
import com.example.phone.HealthState
import com.example.phone.nowcast.NowcastStatus

/**
 * Centro de salud (1.53.0): the one button that fixes a notice. Pure, so a JVM test checks every destination. It
 * replaces «Ajustes», which opened Insto's page in Android for almost everything: No molestar now opens its own
 * access, the flashlight asks for the camera, the timers open the exact alarms, a Gemini key opens Gemini.
 */
internal sealed interface HealthFix {
  val label: String

  /** Runtime permissions, asked in place with Android's dialog. */
  data class Permissions(val permissions: List<String>, val name: String) : HealthFix {
    override val label get() = "Permitir $name"
  }

  /** A screen of Android or of Insto that already has a [PanelFix] (and its label). */
  data class Panel(val fix: PanelFix) : HealthFix {
    override val label get() = PanelErrors.label(fix)
  }

  /** A screen of Android for the check [target] ([com.example.phone.healthSettings]). */
  data class Android(val target: String, override val label: String = "Abrir ajustes de Android") : HealthFix

  /** A section of Insto's Ajustes ([SettingsIndex] key). */
  data class Section(val key: String, override val label: String) : HealthFix

  /** The check's registered safe repair. */
  data object Repair : HealthFix {
    override val label get() = "Reparar"
  }
}

internal object HealthFixes {
  const val NETWORK = "network"

  private const val MIC = "android.permission.RECORD_AUDIO"
  private const val READ_CALENDAR = "android.permission.READ_CALENDAR"
  private const val WRITE_CALENDAR = "android.permission.WRITE_CALENDAR"
  private const val FINE = "android.permission.ACCESS_FINE_LOCATION"
  private const val COARSE = "android.permission.ACCESS_COARSE_LOCATION"
  private const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

  private val dnd = setOf("system.dnd", "silent_on", "silent_off", "dnd_on", "dnd_off")
  private val exactAlarms = setOf("system.exact_alarms", "insto_timer", "insto_alarm", "clock.insto")
  private val accessibility = setOf("system.accessibility", "whatsapp.autosend", "screen.capture")
  private val gemini = setOf("ai.gemini", "ai.llm", "ai.breaker", com.example.speech.TranscriptionHealth.GEMINI,
    com.example.speech.TranscriptionHealth.GEMINI_LIVE, com.example.speech.TranscriptionHealth.GEMINI_TEST,
    com.example.speech.TranscriptionHealth.GEMINI_LIVE_TEST)
  private val credentials = setOf(HealthCode.CREDENTIAL_MISSING, HealthCode.CREDENTIAL_UNREADABLE,
    HealthCode.CREDENTIAL_REJECTED, HealthCode.QUOTA, HealthCode.MODEL, HealthCode.SCOPES)

  /** The section of Ajustes where the feature behind [id] is turned on or configured; null when there is none. */
  fun section(id: String): String? = when {
    id == "ai.learned_phrases" || id == "ai.learned_patterns" -> "phrases"
    id.startsWith("ai.") || id == "voice.local_transcription" -> "providers"
    id.startsWith("agent.") -> "agent"
    id.startsWith("instinct.") -> "proposals"
    id.startsWith("omniremote") -> "omniremote"
    id.startsWith("alarm.") || id.startsWith("vosk.") -> "alarmvoice"
    id == "screen.capture" -> "screen"
    id == "whatsapp.autosend" || id == "system.accessibility" -> "accessibility"
    id == "system.banking_reactivation" -> "banking"
    id == "whatsapp.reply" -> "whatsapp_reply"
    id == "assistant.role" -> "assistant"
    id == "routes.key" -> "routes"
    id == "rainbow.key" -> "proactive"
    id.startsWith("spotify.") || id == "spotify" -> "spotify"
    id == "location.background" -> "places"
    id == com.example.phone.ShortcutResolver.CAPABILITY -> "shortcuts"
    else -> null
  }

  /**
   * The fix for [id] when its check says [code]; [repairable] when the check registers a safe repair, [sdk] the
   * phone's Android version. Null: there is nothing to do but «Comprobar» again (or wait, or unlock).
   */
  fun fixFor(id: String, code: HealthCode, repairable: Boolean = false, sdk: Int = 36): HealthFix? {
    val state = code.state
    if (state == HealthState.OFF) return section(id)?.let { HealthFix.Section(it, "Activar en Ajustes") }
    if (!state.isProblem && state != HealthState.LIMITED) return null
    if (code.transient && repairable) return HealthFix.Repair
    return when (code) {
      HealthCode.UNLOCK, HealthCode.CONSENT, HealthCode.UNSUPPORTED, HealthCode.STALE_CONNECTION -> null
      HealthCode.OFFLINE, HealthCode.NETWORK, HealthCode.DNS, HealthCode.CONNECT ->
        HealthFix.Android(NETWORK, "Abrir ajustes de red")
      HealthCode.PERMISSION, HealthCode.LIMITED, HealthCode.SYSTEM -> permission(id, code, sdk)
      in credentials -> credential(id)
      else -> section(id)?.let { HealthFix.Section(it, "Abrir en Ajustes") }
    }
  }

  private fun credential(id: String): HealthFix? = when {
    id in gemini -> HealthFix.Panel(PanelFix.ProviderKey(PanelFix.Provider.GEMINI))
    id.startsWith("ai.") -> HealthFix.Panel(PanelFix.ProviderKey(PanelFix.Provider.GROQ))
    else -> section(id)?.let { HealthFix.Section(it, "Revisar en Ajustes") }
  }

  /** «Lluvia inminente» (1.118.0): one button for each thing that stops it. */
  fun nowcast(problem: NowcastStatus.Problem): HealthFix = when (problem) {
    NowcastStatus.Problem.NO_KEY -> HealthFix.Section("proactive", "Agregar la clave")
    NowcastStatus.Problem.KEY -> HealthFix.Section("proactive", "Revisar la clave")
    NowcastStatus.Problem.PERMISSION -> HealthFix.Permissions(listOf(POST_NOTIFICATIONS), "las notificaciones")
    NowcastStatus.Problem.APP -> HealthFix.Android("rainbow.app", "Activar notificaciones")
    NowcastStatus.Problem.CHANNEL -> HealthFix.Android("rainbow.channel", "Activar la categoría")
    NowcastStatus.Problem.STOP_CHANNEL -> HealthFix.Android("rainbow.stop_channel", "Activar la categoría")
    NowcastStatus.Problem.LOCATION -> HealthFix.Permissions(listOf(FINE, COARSE), "la ubicación")
    NowcastStatus.Problem.LOCATION_ALWAYS -> HealthFix.Panel(PanelFix.LocationAlways)
    NowcastStatus.Problem.EXACT_ALARMS -> HealthFix.Android("system.exact_alarms", "Permitir alarmas exactas")
  }

  private fun permission(id: String, code: HealthCode, sdk: Int): HealthFix? = when {
    id == "rainbow.key" -> when (code) {
      HealthCode.PERMISSION -> nowcast(NowcastStatus.Problem.PERMISSION)
      HealthCode.SYSTEM -> nowcast(NowcastStatus.Problem.CHANNEL)
      else -> HealthFix.Section("proactive", "Revisar en Ajustes")
    }
    id == "microphone" || id == "microphone.permission" || id == "microphone.test" || id == "alarm.listening" ->
      HealthFix.Permissions(listOf(MIC), "el micrófono")
    id == "contacts" -> HealthFix.Permissions(listOf(PanelErrors.CONTACTS), "los contactos")
    id == "calendar.read" || id == "calendar_query" -> HealthFix.Permissions(listOf(READ_CALENDAR), "el calendario")
    id.startsWith("calendar") -> HealthFix.Permissions(listOf(READ_CALENDAR, WRITE_CALENDAR), "el calendario")
    id == "camera.permission" || id == "torch" -> HealthFix.Permissions(listOf(PanelErrors.CAMERA), "la cámara")
    id == "location" -> HealthFix.Permissions(listOf(FINE, COARSE), "la ubicación")
    id == "location.background" ->
      if (code == HealthCode.PERMISSION) HealthFix.Permissions(listOf(FINE, COARSE), "la ubicación")
      else HealthFix.Panel(PanelFix.LocationAlways)
    id == "notifications.post" && sdk >= 33 -> HealthFix.Permissions(listOf(POST_NOTIFICATIONS), "las notificaciones")
    id in dnd -> HealthFix.Panel(PanelFix.DndAccess)
    id in exactAlarms -> HealthFix.Android("system.exact_alarms", "Permitir alarmas exactas")
    id in accessibility -> HealthFix.Panel(PanelFix.Accessibility)
    id == "notifications.listener" || id == "notifications.media" -> HealthFix.Android(id, "Activar acceso a notificaciones")
    id == "system.battery" -> HealthFix.Android(id, "Quitar la optimización de batería")
    id == "assistant.role" -> HealthFix.Android(id, "Elegir asistente")
    id == "notifications.fullscreen" -> HealthFix.Android(id, "Permitir pantalla completa")
    code == HealthCode.LIMITED -> section(id)?.let { HealthFix.Section(it, "Revisar en Ajustes") }
    else -> HealthFix.Android(id)
  }
}
