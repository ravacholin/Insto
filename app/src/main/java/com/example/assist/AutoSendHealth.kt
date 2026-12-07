package com.example.assist

/**
 * What the panel says about automatic WhatsApp sending. It describes evidence, never a guarantee: an enabled service
 * only means Insto may try. «Ready» needs a confirmed send with the WhatsApp version installed now.
 */
object AutoSendHealth {
  enum class State(val title: String) {
    READY("Auto-envío listo"),
    /**
     * 1.43.0: WhatsApp was updated after a confirmed send and this version has none yet. Not an error: «por
     * verificar». Sending works as when [READY].
     */
    UNVERIFIED_VERSION("Auto-envío por verificar"),
    NEEDS_REVIEW("Auto-envío: necesita revisión"),
    DISABLED("Accesibilidad desactivada");

    /** Insto may send automatically without asking for a review first. */
    val usable: Boolean get() = this == READY || this == UNVERIFIED_VERSION
  }

  /** [lastUncertain]: the last touch may have sent; the manual path only opens the chat to check, never resends. */
  data class Status(val state: State, val reason: String, val lastUncertain: Boolean = false)

  /** The installed WhatsApp flavor that sending would use, or null when none is installed. */
  data class Installed(val flavor: AutoSendMetrics.Flavor, val versionCode: Long, val versionName: String?)

  /** A failed attempt stops being shown after this long: later sends may have worked by hand or automatically. */
  const val FAILURE_RELEVANCE_MILLIS = 30 * 60_000L

  /**
   * An enabled, connected service with WhatsApp installed is ready: Insto does not ask for a «confirmed» send
   * before trusting it. Only a recent attempt that really failed asks for review. After a WhatsApp update that follows
   * a confirmed send, the new version is «por verificar» ([State.UNVERIFIED_VERSION]) until a send with it is
   * confirmed; a look at its chat screen that does not find the selectors asks for review (1.43.0).
   */
  fun evaluate(
    enabled: Boolean,
    connected: Boolean,
    installed: Installed?,
    metrics: AutoSendMetrics.Snapshot,
    now: Long = System.currentTimeMillis(),
  ): Status {
    if (!enabled) return Status(State.DISABLED, "Activá Accesibilidad de Insto para enviar sin tocar.")
    if (!connected) return Status(State.NEEDS_REVIEW,
      "Android indica que Accesibilidad está habilitada, pero el servicio no está conectado. Desactivalo y activalo una vez.")
    if (installed == null) return Status(State.NEEDS_REVIEW, "No encuentro WhatsApp instalado.")
    val version = installed.versionName?.let { " $it" }.orEmpty()
    val last = metrics.lastAttempt?.takeIf { it.flavor == installed.flavor }
    if (last != null && last.outcome != AutoSendMetrics.Outcome.CONFIRMED && now - last.at < FAILURE_RELEVANCE_MILLIS)
      return Status(State.NEEDS_REVIEW,
        "El último envío automático no se pudo confirmar (${last.outcome.label}). Revisá el chat; podés enviar a mano.",
        lastUncertain = last.outcome == AutoSendMetrics.Outcome.UNCERTAIN)
    val confirmed = metrics.lastConfirmed[installed.flavor]
    if (confirmed == installed.versionCode) return Status(State.READY, "Último envío confirmado con ${installed.flavor.label}$version.")
    // Never a confirmed send: as before, an enabled, connected service is ready.
    if (confirmed == null) return Status(State.READY, "Accesibilidad activa con ${installed.flavor.label}$version.")
    val check = metrics.selectorChecks[installed.flavor]?.takeIf { it.versionCode == installed.versionCode }
    val shown = installed.versionName ?: installed.versionCode.toString()
    return when (check?.found) {
      false -> Status(State.NEEDS_REVIEW, "WhatsApp cambió su pantalla: puede que el envío automático no funcione.")
      true -> Status(State.UNVERIFIED_VERSION, "Selectores verificados con WhatsApp $shown. Falta confirmar un envío con esta versión.")
      null -> Status(State.UNVERIFIED_VERSION, "WhatsApp se actualizó (versión $shown). Falta confirmar un envío con esta versión.")
    }
  }
}
