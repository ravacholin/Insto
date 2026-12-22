package com.example.assist

/**
 * How many events the accessibility service receives. At rest, only window changes (the foreground app, full screen,
 * Modo banco); while an automatic WhatsApp send or a ChatGPT handoff is armed ([busy]), also the changes and touches
 * inside the windows. The service declares the wide set (res/xml/accessibility_service_config.xml): whatever Android
 * refuses, it stays wide, because sending well matters more than receiving less.
 *
 * The mode always follows what is armed now, never who asks: the end of one send cannot narrow the next one.
 */
internal class AccessibilityEventScope(
  /** Asks Android for the wide (true) or the resting (false) set; false when it refused. */
  private val apply: (wide: Boolean) -> Boolean,
  private val busy: () -> Boolean,
) {
  /** What Android has now; null until something was applied to this connection. */
  private var wide: Boolean? = null
  /** Android refused a change on this connection: from then on only the wide set is asked for. */
  private var refused = false

  /** A new connection starts with what the service declares, whatever the previous one had. */
  @Synchronized fun connected() {
    wide = null
    refused = false
    sync()
  }

  @Synchronized fun sync() {
    val wanted = refused || busy()
    if (wanted == wide) return
    if (runCatching { apply(wanted) }.getOrDefault(false)) { wide = wanted; return }
    refused = true
    if (!wanted && runCatching { apply(true) }.getOrDefault(false)) wide = true
  }
}

/** Tells the connected service that a send or a handoff was armed or ended ([AutoSendCoordinator], [ChatGptHandoff]). */
internal object AutomationArmed {
  @Volatile var listener: () -> Unit = {}
  fun changed() = listener()
}
