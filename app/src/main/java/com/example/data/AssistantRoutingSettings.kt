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

  fun address(text: String) = AssistantRouting.address(text, read(AssistantRouting.INSTINCT))

  fun weather(text: String) = AssistantRouting.weather(text) { read(it.name) }

  // Semantic routing (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md). Off, every request that is not a phone action asks for
  // its destination; nothing is delivered unasked.
  fun autoRouting(): Boolean = prefs.getBoolean(KEY_AUTO_ROUTING, true)
  fun setAutoRouting(value: Boolean) = prefs.edit().putBoolean(KEY_AUTO_ROUTING, value).apply()
  /** Unequivocal queries open ChatGPT without a card. The send itself follows «Enviar en ChatGPT automáticamente». */
  fun autoChatGpt(): Boolean = prefs.getBoolean(KEY_AUTO_CHATGPT, true)
  fun setAutoChatGpt(value: Boolean) = prefs.edit().putBoolean(KEY_AUTO_CHATGPT, value).apply()
  /** Unequivocal tasks go to the agent by Slack without a card. */
  fun autoDot(): Boolean = prefs.getBoolean(KEY_AUTO_DOT, true)
  fun setAutoDot(value: Boolean) = prefs.edit().putBoolean(KEY_AUTO_DOT, value).apply()

  fun allowsAuto(destination: com.example.phone.Destination): Boolean = autoRouting() && when (destination) {
    com.example.phone.Destination.CHATGPT -> autoChatGpt()
    com.example.phone.Destination.DOT -> autoDot()
  }

  val destinationPreferences = com.example.phone.DestinationPreferences(object : com.example.phone.DestinationPreferences.Storage {
    override fun read(): String? = prefs.getString(KEY_DESTINATIONS, null)
    override fun write(value: String) { prefs.edit().putString(KEY_DESTINATIONS, value).apply() }
  })

  companion object {
    const val KEY_AUTO_ROUTING = "auto_routing"
    const val KEY_AUTO_CHATGPT = "auto_chatgpt"
    const val KEY_AUTO_DOT = "auto_dot"
    const val KEY_DESTINATIONS = "destination_preferences"
  }
}
