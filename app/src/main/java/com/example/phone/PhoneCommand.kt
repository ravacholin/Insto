package com.example.phone

enum class StopwatchOp { START, PAUSE, RESUME, RESET, STATUS }
/** 1.51.0: what can be done to a timer Insto owns; [PhoneCommand.TimerControl]. */
enum class TimerOp { PAUSE, RESUME, ADD, CANCEL, STATUS }
enum class TravelMode { DRIVING, WALKING, BICYCLING, TRANSIT }
/**
 * 1.45.0: [SEEK_FORWARD] and [SEEK_BACK] move the playing track by [PhoneCommand.Media.seconds]; [RESUME_LAST] plays
 * the last known session even when it is paused, or opens the last music app used.
 */
enum class MediaOp { PLAY, PAUSE, STOP, NEXT, PREVIOUS, STATUS, SEEK_FORWARD, SEEK_BACK, RESUME_LAST }
enum class MediaApp(val label: String, val packageName: String) {
  SPOTIFY("Spotify", "com.spotify.music"),
  YOUTUBE("YouTube", "com.google.android.youtube"),
}
/** What a playback request names, as far as the words make it reliable; [AUTO] when they do not. */
enum class MusicKind { AUTO, ARTIST, TRACK, ALBUM, PLAYLIST }
enum class ModeKind { MEDIA_VOLUME, SILENT, DND }
enum class VolumeOp { UP, DOWN, SET }
enum class PlatformAction {
  CALL_DIRECT, MESSAGE_SEND,
  CAPTURE_PHOTO, CAPTURE_VIDEO, CAPTURE_AUDIO,
  FILE_OPEN, FILE_SEARCH, FILE_SHARE, FILE_RENAME, FILE_COPY, FILE_MOVE, FILE_DELETE,
  CALENDAR_QUERY, CALENDAR_UPDATE, CALENDAR_DELETE, ROUTINE_RUN, ROUTINE_LIST, ROUTINE_IMPORT,
  ALARM_DISMISS, ALARM_SNOOZE, TIMER_DISMISS, CALENDAR_AGENDA, DIALER_OPEN,
  CONTACT_SEARCH, CONTACT_PHONES, APP_SETTINGS, TEXT_SHARE,
  FILES_BROWSE, RECORDER_OPEN, BATTERY, BRIGHTNESS, ACCESSIBILITY_SETTINGS, DISPLAY_SETTINGS,
  SILENT_ON, SILENT_OFF, VIBRATE_ON, DND_ON, DND_OFF, NOTIFICATION_LIST, NOTIFICATION_OPEN, NOTIFICATION_DISMISS,
  /** Read-only SMN queries, answered asynchronously by the floating assistant; never by PhoneActionExecutor. */
  WEATHER_TEMPERATURE, WEATHER_RAIN, WEATHER_FORECAST, WEATHER_LOCATION,
  EXECUTE_APP_SHORTCUT, INSTINCT_CAPABILITY, CAPABILITY_HEALTH,
  /**
   * 1.79.0: «respondele a X»: [PhoneCommand.Platform.argument] is X as said, [PhoneCommand.Platform.content] the answer.
   * Through X's live WhatsApp notification when «Responder WhatsApp desde Insto» is on, else [MESSAGE_SEND].
   */
  MESSAGE_REPLY,
}
sealed interface PhoneCommand {
  data class Platform(val action: PlatformAction, val argument: String? = null, val percent: Int? = null, val content: String? = null) : PhoneCommand
  data class Media(val operation: MediaOp, val packageName: String? = null, val seconds: Int = 0) : PhoneCommand
  /**
   * A named scene of Ajustes → Escenas (1.45.0), by its name as the person said it: started for [seconds] (0: until it
   * is ended) or, with [end], ended and its snapshot restored.
   */
  data class Scene(val name: String, val seconds: Int = 0, val end: Boolean = false,
    /** «Modo clase hasta que termine la clase» (1.48.0): ends on a condition, with a cap ([UntilRules]). */
    val until: UntilCondition? = null) : PhoneCommand
  /**
   * «¿Cuánto tardo a X?» (1.45.0): time and distance to [destination] by [mode] (null: the default of Ajustes). A
   * choice among several matches carries [rememberAs], the words that asked, so the choice is remembered.
   */
  data class Route(val destination: String, val mode: TravelMode? = null, val rememberAs: String? = null) : PhoneCommand
  /**
   * «Avisale a Laura que llego» (1.46.0): a WhatsApp draft to [contact] with the time to [destination] (null: the last one
   * used with the contact, then their address, then chips) by [mode] (null: the default of Ajustes › Cómo llegar). Never
   * sent without a tap on its card. The rest is filled by the card, in memory only (never stored): the chosen [number]
   * and [shown] name, the agenda's [contactId], [choose] to offer the destinations again, [withoutTime] for «Mandar sin
   * hora», [rememberContact] (the words that asked, when the person chose among several contacts), the edited [message]
   * that «Enviar» sends and [then], the steps of a chain that run once it is sent.
   */
  data class Arrival(
    val contact: String,
    val destination: String? = null,
    val mode: TravelMode? = null,
    val number: String? = null,
    val shown: String? = null,
    val contactId: Long? = null,
    val choose: Boolean = false,
    val withoutTime: Boolean = false,
    val rememberContact: String? = null,
    val message: String? = null,
    val then: List<PhoneCommand> = emptyList(),
  ) : PhoneCommand
  /**
   * [until] (1.48.0): «no molestar hasta que llegue a casa». It ends on that condition or at its cap ([UntilRules]),
   * whichever comes first; [seconds] then is the cap of a place or the headphones and [deadlineMillis] the cap of an event.
   */
  data class TemporaryMode(val kind: ModeKind, val seconds: Int, val percent: Int = 0, val approximate: Boolean = false, val deadlineMillis: Long? = null,
    val until: UntilCondition? = null) : PhoneCommand
  data object EndMode : PhoneCommand
  data class Navigate(val destination: String, val mode: TravelMode = TravelMode.DRIVING) : PhoneCommand
  data class MapSearch(val query: String) : PhoneCommand
  data class SavePlace(val alias: String, val address: String) : PhoneCommand
  data class Dial(val target: String) : PhoneCommand
  /** [days]: the days of the week it repeats on (1 is Sunday, Monday first), from [beginMillis] on; empty for a single event.
   * [allDay] (1.114.0): whole days, whose millis are the calendar's UTC midnights and are only read through [AllDay]. */
  data class CalendarEvent(val title: String, val beginMillis: Long, val endMillis: Long, val description: String? = null,
    val days: List<Int> = emptyList(), val allDay: Boolean = false) : PhoneCommand
  data class Camera(val video: Boolean = false) : PhoneCommand
  data class YouTubeSearch(val query: String) : PhoneCommand
  data class SpotifySearch(val query: String) : PhoneCommand
  /**
   * A request to play something (not to search it). [kind] is set only when the words said it reliably («el álbum X»,
   * «mi playlist X», «escuchar a X»); otherwise [MusicKind.AUTO]. [artist], [title] and [album] are the person's own
   * words, split only where the request marked the boundary; [query] always carries the whole text to look for. Old
   * stored commands (query and app only) read as AUTO.
   */
  data class MusicSearch(
    val query: String,
    val app: MediaApp? = null,
    val kind: MusicKind = MusicKind.AUTO,
    val artist: String? = null,
    val title: String? = null,
    val album: String? = null,
  ) : PhoneCommand
  data class Timer(val seconds: Int, val label: String = "") : PhoneCommand
  data class Alarm(val hour: Int, val minute: Int, val days: List<Int> = emptyList(), val label: String = "", val date: String? = null) : PhoneCommand
  data class ClockList(val alarms: Boolean) : PhoneCommand
  data class Stopwatch(val operation: StopwatchOp) : PhoneCommand
  /**
   * 1.51.0: an operation on Insto's own timers. [label] names one («el de la pasta»), [id] picks it exactly (the strip's
   * «Cancelar»); with neither, the only one or the ringing one. [seconds] is what [TimerOp.ADD] adds.
   */
  data class TimerControl(val operation: TimerOp, val label: String = "", val seconds: Int = 0, val id: String = "") : PhoneCommand
  data class OpenApp(val name: String, internal val packageName: String? = null) : PhoneCommand
  /** [points] (1.90.0): «subí el volumen 10», ten points of a hundred from the current level; 0 is Android's one step. */
  data class Volume(val operation: VolumeOp, val percent: Int = 0, val points: Int = 0) : PhoneCommand
  data class Torch(val enabled: Boolean) : PhoneCommand
  data class Settings(val kind: String) : PhoneCommand
  /** An order about the notes and lists ([StoreCommands]); alone it runs on the panel's own card. */
  data class Notes(val command: NotesCommand) : PhoneCommand
  /** An order about the reminders ([StoreCommands]); alone it waits for «Guardar» on the panel's own card. */
  data class Reminder(val order: ReminderOrder) : PhoneCommand
}
sealed interface PhoneRoute {
  data class Local(val command: PhoneCommand) : PhoneRoute
  data class Clarify(val prompt: String, val context: String) : PhoneRoute
  data class Unsupported(
    val message: String,
    val recoverable: Boolean = false,
    val reason: RejectionReason = RejectionReason.UNAVAILABLE,
  ) : PhoneRoute
  data object Instinct : PhoneRoute
  data object Cancel : PhoneRoute
}
