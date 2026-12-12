package com.example.context

import com.example.data.AssistantActivationMode
import com.example.data.AssistantPreferences
import java.util.Calendar

/**
 * How Insto starts listening right now. Sends always go to the agent, on Slack (1.67.0). 1.73.0: the driving mode
 * (car mode or Bluetooth audio, with its WhatsApp contact) is gone; only the independent night window remains.
 */
data class EffectiveContextRoute(
  val activationMode: AssistantActivationMode,
  val activeContextLabel: String?,
)

object ContextRoutingEngine {

  /** Pure: reads only [prefs] and the hour (no AudioManager, no UiModeManager). */
  fun resolveRoute(
    prefs: AssistantPreferences,
    hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
  ): EffectiveContextRoute {
    val rule = prefs.contextRule
    if (rule.nightWindowEnabled && isWithinHourWindow(hourOfDay, rule.nightStartHour, rule.nightEndHour)) {
      return EffectiveContextRoute(
        activationMode = AssistantActivationMode.INSTANT_RECORD_AUDIO,
        activeContextLabel = "Night Window · Voice",
      )
    }
    return EffectiveContextRoute(activationMode = prefs.activationMode, activeContextLabel = null)
  }

  fun isWithinHourWindow(hour: Int, startHour: Int, endHour: Int): Boolean {
    return if (startHour <= endHour) {
      hour in startHour until endHour
    } else {
      hour >= startHour || hour < endHour
    }
  }
}
