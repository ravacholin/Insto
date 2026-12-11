package com.example.ui

/**
 * Errores con el arreglo a un toque (1.44.0). The panel keeps its error as text ([FloatingAssistantState.error], read
 * by its tests and by every controller as before); [PanelErrors.of] turns that text into a [PanelError] with the one
 * fix that applies, declared here for every known error. An error without a possible fix keeps `fix = null` and looks
 * as before. Pure, so a JVM test checks the whole mapping.
 */
data class PanelError(val text: String, val fix: PanelFix?)

/** What fixes an error, typed. The panel shows one button for it ([PanelErrors.label]). */
sealed interface PanelFix {
  /** A runtime permission ([permission] is Android's name), asked with the system's dialog. */
  data class Permission(val permission: String, val name: String) : PanelFix
  data object Accessibility : PanelFix
  data object NotificationAccess : PanelFix
  /** 1.45.0: «Acceso a No molestar» (scenes, silence). */
  data object DndAccess : PanelFix
  /** 1.45.0: «Modificar ajustes del sistema» (the brightness of a scene). */
  data object WriteSettings : PanelFix
  data class ProviderKey(val provider: Provider) : PanelFix
  data object LocationAlways : PanelFix
  /** Internet missing: «Reintentar», or «Mandarlo cuando haya conexión» when the request can wait (PendingRequests). */
  data object Network : PanelFix
  /** Something passing (a timeout, an interruption): the same request again. */
  data object Retry : PanelFix
  /** A section of Insto's Ajustes ([com.example.ui.screens.SettingsKeys] or a [SettingsIndex] key). */
  data class OpenSettings(val key: String, val label: String = "Abrir Ajustes") : PanelFix

  enum class Provider(val label: String) { GROQ("Groq"), GEMINI("Gemini") }
}

object PanelErrors {
  const val CALENDAR = "android.permission.READ_CALENDAR"
  const val CAMERA = "android.permission.CAMERA"
  const val CONTACTS = "android.permission.READ_CONTACTS"
  const val LOCATION = "android.permission.ACCESS_FINE_LOCATION"

  private val calendar = PanelFix.Permission(CALENDAR, "calendario")

  /**
   * Every known error of the panel (or its distinctive start) with its fix. The first entry whose text starts the
   * error, or is contained in it for reminders («… Falta el permiso …»), wins. Order matters only where texts overlap.
   */
  val known: List<Pair<String, PanelFix?>> = listOf(
    // Permissions.
    "No pude consultar el calendario. Revisá el permiso y volvé a intentarlo." to calendar,
    "Sin el permiso de lectura no pude consultar tu calendario." to calendar,
    "Falta el permiso para leer el calendario." to calendar,
    "No se habilitó la cámara." to PanelFix.Permission(CAMERA, "cámara"),
    "No se habilitaron los contactos." to PanelFix.Permission(CONTACTS, "contactos"),
    "Falta el permiso de ubicación para reconocer el wifi" to PanelFix.Permission(LOCATION, "ubicación"),
    "Falta el permiso de ubicación para calcular cuánto tardás." to PanelFix.Permission(LOCATION, "ubicación"),
    "Falta el permiso de ubicación para calcular cuándo llegás." to PanelFix.Permission(LOCATION, "ubicación"),
    "Para avisarte sin el wifi" to PanelFix.LocationAlways,
    // Services of Android.
    "Activá la Accesibilidad de Insto" to PanelFix.Accessibility,
    "Activá y conectá la Accesibilidad de Insto" to PanelFix.Accessibility,
    "Android indica que Accesibilidad está habilitada" to PanelFix.Accessibility,
    "Falta el acceso a notificaciones de Insto" to PanelFix.NotificationAccess,
    "Habilitá el acceso a notificaciones para controlar sesiones multimedia." to PanelFix.NotificationAccess,
    "Habilitá el acceso a No molestar" to PanelFix.DndAccess,
    "Habilitá el acceso para modificar el brillo" to PanelFix.WriteSettings,
    // Providers.
    "Configurá tu clave de Groq" to PanelFix.ProviderKey(PanelFix.Provider.GROQ),
    "Groq rechazó la clave." to PanelFix.ProviderKey(PanelFix.Provider.GROQ),
    "Gemini rechazó la clave." to PanelFix.ProviderKey(PanelFix.Provider.GEMINI),
    // Network.
    "Para eso hace falta Internet." to PanelFix.Network,
    "Sin conexión a Internet." to PanelFix.Network,
    "No se pudo transcribir. Revisá la conexión" to PanelFix.Network,
    // Passing failures: the same request again.
    "Groq tardó demasiado." to PanelFix.Retry,
    "Groq no está respondiendo." to PanelFix.Retry,
    "Groq no pudo interpretar el audio." to PanelFix.Retry,
    "La interpretación se interrumpió." to PanelFix.Retry,
    "Interpretación cancelada. El pedido se conserva." to PanelFix.Retry,
    "La acción quedó pendiente. Podés reintentar." to PanelFix.Retry,
    "No se pudo abrir ChatGPT. El pedido se conserva." to PanelFix.Retry,
    // Places of Insto's Ajustes.
    "Primero guardá la dirección" to PanelFix.OpenSettings("places"),
    "No pude abrir las frases aprendidas." to PanelFix.OpenSettings("phrases"),
    "No tengo una escena llamada" to PanelFix.OpenSettings("scenes"),
    "Configurá la clave de Google Routes" to PanelFix.OpenSettings("routes"),
    "conectá tu cuenta en Ajustes › Spotify" to PanelFix.OpenSettings("spotify"),
    "volvé a conectarla en Ajustes › Spotify" to PanelFix.OpenSettings("spotify"),
    // No fix possible: shown as before.
    "Desbloqueá el teléfono" to null,
    "Groq alcanzó su cuota" to null,
    "Instalá WhatsApp para enviar." to null,
    "Micrófono no disponible." to null,
    "Configurá el contacto de ${com.example.phone.AgentIdentity.current}" to null,
    "Terminá o cancelá el pedido" to null,
    "Elegí una de las opciones disponibles" to null,
    "No hay ninguna acción pendiente." to null,
  )

  /** The fix for [text], or null when it has none (or is not known). */
  fun fixFor(text: String): PanelFix? {
    com.example.phone.SpotifyProblem.of(text)?.let { problem ->
      return when (problem) {
        com.example.phone.SpotifyProblem.EXPIRED -> PanelFix.OpenSettings("spotify", "Reconectar")
        com.example.phone.SpotifyProblem.SCOPES -> PanelFix.OpenSettings("spotify", "Autorizar reproducción")
        com.example.phone.SpotifyProblem.NETWORK, com.example.phone.SpotifyProblem.TIMEOUT,
        com.example.phone.SpotifyProblem.SERVER, com.example.phone.SpotifyProblem.NOT_FOUND,
        com.example.phone.SpotifyProblem.UNCHOSEN -> null
        else -> PanelFix.OpenSettings("spotify", "Diagnóstico de Spotify")
      }
    }
    known.firstOrNull { (start, _) -> text.startsWith(start) }?.let { return it.second }
    // A reminder that cannot work yet: «Te aviso … Falta el permiso …» (ReminderPanel), the blocker after the summary.
    return known.firstOrNull { (start, fix) -> fix != null && start.length >= 20 && text.contains(start) }?.second
  }

  fun of(text: String): PanelError = PanelError(text, fixFor(text))

  /** The button's words. [canWait]: the request can stay in the queue until there is Internet. */
  fun label(fix: PanelFix, canWait: Boolean = false): String = when (fix) {
    is PanelFix.Permission -> "Dar permiso de ${fix.name}"
    PanelFix.Accessibility -> "Activar Accesibilidad"
    PanelFix.NotificationAccess -> "Activar acceso a notificaciones"
    PanelFix.DndAccess -> "Permitir No molestar"
    PanelFix.WriteSettings -> "Permitir cambiar el brillo"
    is PanelFix.ProviderKey -> "Configurar ${fix.provider.label}"
    PanelFix.LocationAlways -> "Permitir la ubicación todo el tiempo"
    PanelFix.Network -> if (canWait) "Mandarlo cuando haya conexión" else "Reintentar"
    PanelFix.Retry -> "Reintentar"
    is PanelFix.OpenSettings -> fix.label
  }

  /** Whether the fix takes the person to another screen of Android (or of Insto) and back. */
  fun leavesPanel(fix: PanelFix): Boolean = when (fix) {
    PanelFix.Accessibility, PanelFix.NotificationAccess, is PanelFix.ProviderKey, PanelFix.LocationAlways,
    is PanelFix.OpenSettings, PanelFix.DndAccess, PanelFix.WriteSettings -> true
    else -> false
  }
}

/**
 * «Seguir solo después del arreglo» (1.44.0): the request that failed waits, in memory, while the person applies the
 * fix, like «desbloquear y seguir» ([com.example.phone.UnlockThenResume], the same rules): one request ([generation]),
 * one fix, for [ttlMillis] at most. Only the text is kept, never the audio; resuming sends it through the usual path,
 * so whatever asked for a confirmation asks again. Another request, a closed panel or a late return: nothing resumes.
 * Pure, confined to the main thread like the view model that holds it.
 */
class FixThenResume(private val clock: () -> Long, val ttlMillis: Long = TTL_MILLIS) {
  data class Held(val fix: PanelFix, val text: String, val generation: Long, val at: Long, val error: String)

  var held: Held? = null
    private set

  fun hold(fix: PanelFix, text: String, generation: Long, error: String): Held? {
    if (text.isBlank()) { held = null; return null }
    return Held(fix, text, generation, clock(), error).also { held = it }
  }

  /**
   * The fix was met (or the person came back with it met): the request to resume, only for the same request and
   * within [ttlMillis]. Taken once.
   */
  fun take(generation: Long): Held? {
    val h = held ?: return null
    held = null
    return h.takeIf { it.generation == generation && clock() - it.at in 0..ttlMillis }
  }

  /** The fix was not met: what was held, so the error stays as it was. */
  fun cancel(): Held? = held.also { held = null }

  fun drop() { held = null }

  companion object {
    /** Long enough to find a switch in Android's settings and come back. */
    const val TTL_MILLIS = 5 * 60_000L
    const val RESUMING = "Listo, sigo con tu pedido"
  }
}
