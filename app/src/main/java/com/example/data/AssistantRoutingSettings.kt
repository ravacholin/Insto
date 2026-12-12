package com.example.data

import android.content.Context
import com.example.phone.AssistantRouting

internal class AssistantRoutingSettings(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("assistant_routing", Context.MODE_PRIVATE)

  private fun read(key: String): String =
    prefs.getString(key, null) ?: if (key == AssistantRouting.INSTINCT) AssistantRouting.DEFAULT_INSTINCT else ""

  fun read(keys: List<String>): List<String> = keys.map(::read)

  fun write(values: List<Pair<String, String>>) {
    val editor = prefs.edit()
    values.forEach { (key, value) -> editor.putString(key, value) }
    editor.apply()
  }

  fun goesToInstinct(text: String) = AssistantRouting.goesToInstinct(text, read(AssistantRouting.INSTINCT))

  fun constrainedAgentRequest(text: String) = AssistantRouting.constrainedAgentRequest(text, read(AssistantRouting.INSTINCT))

  fun weather(text: String) = AssistantRouting.weather(text) { read(it.name) }
}
