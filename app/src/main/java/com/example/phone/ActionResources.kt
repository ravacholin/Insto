package com.example.phone

/** Process admission for commands that can affect the same Android state. A reservation can live through readback. */
object ActionResources {
  private val lock = Any()
  private val owners = mutableMapOf<String, Reservation>()

  class Reservation internal constructor(internal val command: PhoneCommand, private val keys: Set<String>) : AutoCloseable {
    private var started = false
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
        keys.forEach { owners.remove(it) }
      }
    }
  }

  internal fun acquire(command: PhoneCommand): Reservation? = synchronized(lock) {
    val keys = resources(command)
    if (keys.any(owners::containsKey)) return@synchronized null
    Reservation(command, keys).also { reservation -> keys.forEach { owners[it] = reservation } }
  }

  internal fun busy() = PhoneActionResult("Ese ajuste tiene otra acción en curso. Esperá a que termine.", outcome = PhoneActionOutcome.REJECTED)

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
