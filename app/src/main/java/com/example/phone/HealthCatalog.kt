package com.example.phone

/**
 * Centro de salud (1.53.0): the area each check belongs to and the Spanish label of the capabilities that Instinct
 * can order. Pure, so a JVM test checks that no capability is shown by its raw id («insto_timer», «dnd_on»).
 */
internal enum class HealthArea(val label: String) {
  ACTIVATION("Activación y permisos"),
  VOICE("Voz y micrófono"),
  AI("Inteligencia artificial"),
  WHATSAPP("WhatsApp y pantalla"),
  INSTINCT("Agente"),
  CLOCK("Reloj, alarmas y temporizadores"),
  CALENDAR("Calendario"),
  PHONE("Ajustes del teléfono"),
  APPS("Apps, música y servicios"),
  DEVICES("Dispositivos de la casa"),
  OTHER("Otras funciones"),
}

internal object HealthCatalog {
  /** Labels of the capabilities in [InstinctCapabilities.specs] (and the Omniremote ones, which have their own). */
  private val labels = mapOf(
    "volume" to "Volumen",
    "torch" to "Linterna",
    "silent_on" to "Activar el modo silencio",
    "silent_off" to "Quitar el modo silencio",
    "vibrate_on" to "Poner en vibración",
    "dnd_on" to "Activar No molestar",
    "dnd_off" to "Desactivar No molestar",
    "media" to "Control de la música",
    "calendar_query" to "Consultar eventos",
    "calendar_create" to "Crear eventos",
    "calendar_update" to "Modificar eventos",
    "calendar_cancel" to "Cancelar eventos",
    "insto_timer" to "Temporizadores de Insto",
    "insto_alarm" to "Alarmas de Insto",
    "insto_clock_cancel" to "Cancelar temporizadores y alarmas de Insto",
    "clock_timer" to "Temporizador del reloj de Android",
    "clock_alarm" to "Alarma del reloj de Android",
    ShortcutResolver.CAPABILITY to "Accesos directos de Android",
    "open_app" to "Apertura de aplicaciones",
    "open_resource" to "Abrir enlaces",
    "youtube" to "Buscar en YouTube",
    "spotify" to "Buscar en Spotify",
    "omniremote_power" to "Omniremote · Encender y apagar",
    "omniremote_volume" to "Omniremote · Volumen",
    "omniremote_mute" to "Omniremote · Silenciar",
    "omniremote_volume_step" to "Omniremote · Subir y bajar el volumen",
    "omniremote_state" to "Omniremote · Consultar estado",
    "omniremote_media" to "Omniremote · Spotify y YouTube en la Mac",
    "omniremote_media_query" to "Omniremote · Reproductores de la Mac",
    "omniremote_open_link" to "Omniremote · Abrir enlaces en la Mac",
    "omniremote_display_sleep" to "Omniremote · Dormir la pantalla de la Mac",
  )

  fun label(id: String): String? = labels[id]

  private val phone = setOf("volume", "torch", "silent_on", "silent_off", "vibrate_on", "dnd_on", "dnd_off", "temporary_mode")
  private val clock = setOf("insto_timer", "insto_alarm", "insto_clock_cancel", "clock_timer", "clock_alarm")
  private val apps = setOf("open_app", "open_resource", "youtube", "spotify", "media", ShortcutResolver.CAPABILITY)
  private val activation = setOf("contacts", "location", "location.background", "camera.permission")

  fun area(id: String): HealthArea = when {
    id.startsWith("ai.") -> HealthArea.AI
    id.startsWith("instinct.") || id.startsWith("agent.") -> HealthArea.INSTINCT
    id.startsWith("omniremote") -> HealthArea.DEVICES
    id.startsWith("whatsapp.") || id == "screen.capture" -> HealthArea.WHATSAPP
    id.startsWith("calendar") -> HealthArea.CALENDAR
    id in clock || id.startsWith("alarm.") || id.startsWith("clock.") -> HealthArea.CLOCK
    id.startsWith("microphone") || id.startsWith("voice.") || id.startsWith("vosk.") -> HealthArea.VOICE
    id in phone -> HealthArea.PHONE
    id in apps || id.startsWith("spotify.") || id.startsWith("routes.") || id.startsWith("rainbow.") -> HealthArea.APPS
    id in activation || id.startsWith("assistant.") || id.startsWith("system.") || id.startsWith("notifications.") ->
      HealthArea.ACTIVATION
    else -> HealthArea.OTHER
  }
}
