package com.example.ui

import java.util.UUID

internal enum class SurfacePermission(val pending: (FloatingAssistantState) -> Boolean) {
  MICROPHONE({ false }),
  CAMERA(FloatingAssistantState::needsCamera),
  NOTIFICATIONS(FloatingAssistantState::needsNotifications),
  CONTACTS(FloatingAssistantState::needsContacts),
  CALENDAR(FloatingAssistantState::needsCalendarRead),
  WEATHER(FloatingAssistantState::needsWeatherLocation),
}

/** One activity result per permission prompt, including while its activity is recreated. Main thread only. */
internal class SurfacePermissionRequests(private val nextToken: () -> String = { UUID.randomUUID().toString() }) {
  private data class Request(val owner: String, val generation: Long, val token: String)
  private val requests = mutableMapOf<SurfacePermission, Request>()

  fun claim(permission: SurfacePermission, owner: String, generation: Long): String? {
    if (permission in requests) return null
    return nextToken().also { requests[permission] = Request(owner, generation, it) }
  }

  fun consume(permission: SurfacePermission, owner: String, token: String, generation: Long): Boolean {
    val request = requests[permission] ?: return false
    if (request.owner != owner || request.token != token) return false
    requests.remove(permission)
    return request.generation == generation
  }

  fun abandon(owner: String, generation: Long): List<SurfacePermission> {
    val abandoned = requests.filterValues { it.owner == owner }
    requests.keys.removeAll(abandoned.keys)
    return abandoned.filterValues { it.generation == generation }.keys.toList()
  }

  fun hasPrompt(generation: Long): Boolean = requests.values.any { it.generation == generation }
}
