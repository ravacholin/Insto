package com.example.ui

import android.content.Context
import com.example.assist.ChatGptTextDispatcher
import com.example.data.AssistantRoutingSettings
import com.example.data.LearnedPhraseStore
import com.example.data.RoutingLearningCoordinator
import com.example.lab.LabRealProviders
import com.example.lab.LabSimulator
import com.example.lab.RoutingLab
import com.example.phone.AgentIdentity
import com.example.phone.AgentTransport
import com.example.phone.GeminiSettings
import com.example.phone.SimulationReadings

/**
 * What the routing lab reads of the phone (1.85.0): the same lookups the panel's interpreter uses, only reading. The
 * learned phrase is looked up without pruning (an app that is no longer installed just does not match), the settings
 * and the destinations' availability are read, never changed. Built here so the lab package never names a store.
 */
internal object RoutingLabAccess {
  fun readings(context: Context): RoutingLab.Readings {
    val app = context.applicationContext
    val routing = AssistantRoutingSettings(app)
    val phrases = LearnedPhraseStore(app)
    val destinations = routing.destinationPreferences
    return RoutingLab.Readings(
      taught = SimulationReadings(
        phrase = { phrases.lookup(it, prune = false) },
        pattern = phrases::lookupPattern,
        destination = { request -> runCatching { destinations.lookup(request.text) }.getOrNull() },
        correction = { request -> RoutingLearningCoordinator.correctionFor(request, phrases, destinations) },
      ),
      allowsAuto = routing::allowsAuto,
      chatGptInstalled = { ChatGptTextDispatcher.available(app) },
      agentConfigured = { runCatching { AgentTransport.current.configured(app) }.getOrDefault(false) },
      decisionsEnabled = { runCatching { GeminiSettings(app).isEnabled() }.getOrDefault(false) },
      agent = AgentIdentity.current,
    )
  }

  /** The lab: local analysis, or full with the real providers once the person authorized them by name. */
  fun lab(context: Context, full: Boolean): RoutingLab =
    RoutingLab(if (full) LabRealProviders.build(context) else LabSimulator.Providers.OFFLINE, readings(context))
}
