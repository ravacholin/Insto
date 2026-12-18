package com.example.assist

import android.content.Context
import android.os.Build

/**
 * The last ChatGPT attempt's [ChatGptTrace], as text the person can read and share from Ajustes → Agente →
 * Enrutamiento automático («Compartir diagnóstico»). One entry, overwritten by the next attempt, never sent anywhere by
 * Insto, without the query, the conversation or images: only outcomes, times, versions and the screen's structure.
 */
internal class ChatGptTraceStore(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun save(trace: ChatGptTrace) {
    prefs.edit().putString(KEY_LAST, format(trace, chatGptVersion())).putLong(KEY_AT, System.currentTimeMillis()).apply()
  }

  /** ChatGPT opened without Insto's accessibility service connected: nothing could be written or sent. */
  fun serviceOff(image: Boolean, autoSend: Boolean) {
    val report = buildString {
      appendLine("Insto · último intento de envío en ChatGPT")
      appendLine(OUTCOME + "la Accesibilidad de Insto no estaba conectada al abrir ChatGPT")
      appendLine("Tipo: ${if (image) "captura con consulta" else "consulta de texto"} · envío automático: " +
        if (autoSend) "sí" else "no")
      append("ChatGPT ${chatGptVersion()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
        "${Build.MANUFACTURER} ${Build.MODEL}")
    }
    prefs.edit().putString(KEY_LAST, report).putLong(KEY_AT, System.currentTimeMillis()).apply()
  }

  /**
   * What «Compartir diagnóstico» shares: the last attempt's report, or, before any, the state that explains why there
   * is none (the service, ChatGPT's version, the phone).
   */
  fun report(serviceConnected: Boolean): String = read()?.let { "$it\nAccesibilidad de Insto ahora: ${state(serviceConnected)}" }
    ?: buildString {
      appendLine("Insto · envío en ChatGPT")
      appendLine(OUTCOME + "todavía no hay intentos registrados")
      appendLine("Accesibilidad de Insto ahora: ${state(serviceConnected)}")
      append("ChatGPT ${chatGptVersion()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
        "${Build.MANUFACTURER} ${Build.MODEL}")
    }

  private fun state(connected: Boolean) = if (connected) "conectada" else "desconectada"

  /** The last attempt's report, or null when there was none. */
  fun read(): String? = prefs.getString(KEY_LAST, null)

  /** The last attempt's outcome, for the settings row. */
  fun outcome(): String? = read()?.lineSequence()?.firstOrNull { it.startsWith(OUTCOME) }?.removePrefix(OUTCOME)

  private fun chatGptVersion(): String = runCatching {
    val info = app.packageManager.getPackageInfo(ChatGptComposer.PACKAGE, 0)
    "${info.versionName} (${info.longVersionCode})"
  }.getOrDefault("no instalado")

  companion object {
    private const val PREFS = "chatgpt_trace"
    private const val KEY_LAST = "last"
    private const val KEY_AT = "at"
    private const val OUTCOME = "Resultado: "

    fun format(trace: ChatGptTrace, chatGpt: String, device: String = "${Build.MANUFACTURER} ${Build.MODEL}",
      android: String = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"): String = buildString {
      fun ms(value: Long?) = value?.let { "$it ms" } ?: "—"
      appendLine("Insto · último intento de envío en ChatGPT")
      appendLine(OUTCOME + label(trace.event))
      appendLine("Tipo: ${if (trace.image) "captura con consulta" else "consulta de texto"} · envío automático: " +
        if (trace.autoSend) "sí" else "no")
      appendLine("ChatGPT $chatGpt · Android $android · $device")
      appendLine("Desde la apertura: ventana de ChatGPT ${ms(trace.windowMs)} · caja ${ms(trace.composerMs)} · " +
        "consulta en la caja ${ms(trace.matchedMs)} · fin ${ms(trace.endMs)}")
      appendLine("Escrituras de Insto: ${trace.writes} · Enviar por posición: ${if (trace.sendByPosition) "sí" else "no"}")
      appendLine("Miradas con la ventana de ChatGPT: ${trace.looksWithWindow} · sin ella: ${trace.looksWithout}")
      trace.lastMiss?.let { appendLine("Última mirada sin ChatGPT, ventanas: $it") }
      trace.readStats?.let { appendLine("Lectura de la ventana de ChatGPT: $it") }
      appendLine("Pantalla (estructura, sin textos):")
      if (trace.screen.isEmpty()) appendLine(if (trace.looksWithWindow > 0) "(la ventana de ChatGPT no tenía campos ni botones)"
        else "(ChatGPT no estuvo en primer plano)")
      trace.screen.forEach { appendLine(it) }
    }.trimEnd()

    fun label(event: ChatGptHandoffDriver.Event): String = when (event) {
      ChatGptHandoffDriver.Event.CLICKED -> "enviada con el clic de accesibilidad"
      ChatGptHandoffDriver.Event.GESTURE -> "enviada con el toque alternativo"
      ChatGptHandoffDriver.Event.CLICK_FAILED -> "el clic en Enviar falló"
      ChatGptHandoffDriver.Event.GESTURE_CANCELLED -> "Android canceló el toque alternativo"
      ChatGptHandoffDriver.Event.ALREADY_SENT -> "la consulta salió sin el toque de Insto"
      ChatGptHandoffDriver.Event.PREPARED -> "lista sin enviar (envío automático apagado)"
      ChatGptHandoffDriver.Event.OTHER_TEXT -> "la caja tenía otro texto"
      ChatGptHandoffDriver.Event.WRITE_FAILED -> "no se pudo escribir la consulta"
      ChatGptHandoffDriver.Event.TAKEN_OVER -> "tocaste ChatGPT o saliste de ChatGPT"
      ChatGptHandoffDriver.Event.NO_WINDOW -> "ChatGPT no apareció en primer plano"
      ChatGptHandoffDriver.Event.NO_COMPOSER -> "no se encontró la caja de ChatGPT"
      ChatGptHandoffDriver.Event.NO_SEND -> "no se encontró el botón Enviar habilitado"
    }
  }
}
