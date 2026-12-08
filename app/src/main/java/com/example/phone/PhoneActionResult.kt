package com.example.phone

enum class PhoneActionOutcome { COMPLETED, HANDOFF, NEEDS_INPUT, REJECTED, UNCERTAIN }
data class AppOption(val label: String, val packageName: String)
data class PhoneActionResult(
  val message: String,
  val confirmation: PhoneCommand? = null,
  val appOptions: List<AppOption> = emptyList(),
  val needsCamera: Boolean = false,
  val needsContacts: Boolean = false,
  val needsNotifications: Boolean = false,
  val accessSettingsAction: String? = null,
  val contactOptions: List<ContactOption> = emptyList(),
  /** The command a chosen contact completes, when it differs from the one executed (a split WhatsApp request). */
  val pendingCommand: PhoneCommand? = null,
  /**
   * A remembered contact was used for this name (1.40.0): the confirmation offers «Otro [rechoose]», which shows the
   * agenda's options again. Null when the contact came from the agenda or from a nickname.
   */
  val rechoose: String? = null,
  val outcome: PhoneActionOutcome = PhoneActionOutcome.COMPLETED,
  val launchedAppPackage: String? = null,
  /**
   * The action may already have had its effect although [outcome] reports a failure: an automation that touched
   * controls and could not verify the result. The user sees the failure; the execution record treats it as uncertain.
   */
  val effectUnverified: Boolean = false,
  val verifiedLocally: Boolean = false,
  val executionData: String? = null,
  internal val healthCode: String? = null,
  val modeLease: ModeLease? = null,
  /** 1.54.0: the Insto timer this action started, so a voice correction («no, de 15») replaces that one. */
  val timerId: String? = null,
  /** 1.54.0: a timer correction whose previous timer no longer existed: only the new one started. */
  val previousTimerGone: Boolean = false,
) {
  val retainRequest: Boolean get() = outcome == PhoneActionOutcome.NEEDS_INPUT || outcome == PhoneActionOutcome.REJECTED || outcome == PhoneActionOutcome.UNCERTAIN || needsCamera || needsContacts || needsNotifications || contactOptions.isNotEmpty()
}
