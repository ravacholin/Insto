package com.example.phone

/** Process admission for commands that can affect the same Android state. A reservation can live through readback. */
object ActionResources {
  private val lock = Any()
  private val owners = mutableMapOf<String, Reservation>()

  class Reservation internal constructor(internal val command: PhoneCommand, private val keys: Set<String>) : AutoCloseable {
    private var started = false
    internal fun keysHeld(): Set<String> = keys
    private var closed = false

    internal fun start(command: PhoneCommand): Boolean = synchronized(lock) {
      if (closed || started || command != this.command) return@synchronized false
      started = true
      true
    }

    override fun close() {
      synchronized(lock) {
        if (closed) return
        closed = true
        // A reservation that yielded ([yieldsTo]) may close late: it never releases what another one holds now.
        keys.forEach { if (owners[it] === this) owners.remove(it) }
      }
    }

    /**
     * 1.50.0: a playback request already sent only waits to be checked; a newer media order takes its place instead of
     * being refused as busy («Reproducí Billordo» and then «Pausá Spotify»). Its follow-up stops ([MediaPlaybackGate]).
     */
    internal fun yieldsTo(next: PhoneCommand): Boolean = started &&
      (command is PhoneCommand.MusicSearch || command is PhoneCommand.Media && command.usesSpotifyPlayer()) &&
      (next is PhoneCommand.MusicSearch || next is PhoneCommand.Media && next.operation != MediaOp.STATUS)
  }

  internal fun acquire(command: PhoneCommand): Reservation? = synchronized(lock) {
    val keys = resources(command)
    val holders = keys.mapNotNull(owners::get).toSet()
    if (holders.any { !it.yieldsTo(command) }) return@synchronized null
    if (holders.isNotEmpty()) {
      MediaPlaybackGate.supersede("otra orden multimedia")
      holders.forEach { holder -> holder.keysHeld().forEach { if (owners[it] === holder) owners.remove(it) } }
    }
    Reservation(command, keys).also { reservation -> keys.forEach { owners[it] = reservation } }
  }

  /** Tests only: a reservation another test class left held (a failed run, a readback never closed) goes. */
  @androidx.annotation.VisibleForTesting internal fun forgetForTest() = synchronized(lock) { owners.clear() }

  internal const val BUSY_MESSAGE = "Ese ajuste tiene otra acción en curso. Esperá a que termine."
  internal fun busy() = PhoneActionResult(BUSY_MESSAGE, outcome = PhoneActionOutcome.REJECTED)

  private fun resources(command: PhoneCommand): Set<String> = when (command) {
    is PhoneCommand.Volume -> setOf("volume")
    is PhoneCommand.Torch -> setOf("torch")
    is PhoneCommand.TemporaryMode -> setOf("mode", if (command.kind == ModeKind.MEDIA_VOLUME) "volume" else "ringer")
    PhoneCommand.EndMode -> setOf("mode", "volume", "ringer")
    is PhoneCommand.Alarm, is PhoneCommand.Timer -> setOf("clock")
    is PhoneCommand.CalendarEvent -> setOf("calendar")
    is PhoneCommand.Stopwatch -> setOf("stopwatch")
    is PhoneCommand.Media -> if (command.operation == MediaOp.STATUS) emptySet() else setOf("media")
    is PhoneCommand.MusicSearch -> setOf("media")
    // 1.45.0: a scene touches all of these at once; its end too.
    is PhoneCommand.Scene -> setOf("scene", "ringer", "brightness", "media")
    is PhoneCommand.Platform -> when (command.action) {
      PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON,
      PlatformAction.DND_ON, PlatformAction.DND_OFF -> setOf("ringer")
      PlatformAction.ALARM_DISMISS, PlatformAction.ALARM_SNOOZE -> setOf("clock")
      PlatformAction.BRIGHTNESS -> setOf("brightness")
      PlatformAction.INSTINCT_CAPABILITY -> {
        val parsed = runCatching { InstinctCapabilities.platform(command) }.getOrNull()
        val id = parsed?.first?.id.orEmpty()
        when {
          id.startsWith("omniremote_") -> setOf("omniremote:" + parsed!!.second.optString("device"))
          id in setOf("calendar_create", "calendar_update", "calendar_delete") -> setOf("calendar")
          id in setOf("clock_alarm", "clock_timer", "insto_alarm", "insto_timer") -> setOf("clock")
          else -> emptySet()
        }
      }
      else -> emptySet()
    }
    else -> emptySet()
  }
}
