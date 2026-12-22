package com.example.assist

import android.content.Context
import android.os.Build

/**
 * The last [MAX] ChatGPT attempts ([ChatGptTrace]), as text the person can read and share from Ajustes → Agente y
 * ChatGPT → Envío en ChatGPT («Compartir diagnóstico»): the last attempt in full and one line per earlier attempt. A
 * rotating history, never sent anywhere by Insto, without the query, the conversation, images or personal data: only a
 * random technical id, outcomes, times per stage, the send method, what was observed after it, versions and the
 * screen's structure. An attempt's later update (the passive check after the send) replaces its own entry.
 */
internal class ChatGptTraceStore(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  @Synchronized fun save(trace: ChatGptTrace, now: Long = System.currentTimeMillis()) {
    val chatGpt = chatGptVersion()
    val id = trace.id.ifEmpty { java.util.UUID.randomUUID().toString().take(8) }
    put(Entry(id, now, format(trace, chatGpt), line(trace, chatGpt)))
  }

  /** ChatGPT opened without Insto's accessibility service connected: nothing could be written or sent. */
  @Synchronized fun serviceOff(image: Boolean, autoSend: Boolean) {
    val report = buildString {
      appendLine("Insto · último intento de envío en ChatGPT")
      appendLine(OUTCOME + SERVICE_OFF)
      appendLine("Tipo: ${if (image) "captura con consulta" else "consulta de texto"} · envío automático: " +
        if (autoSend) "sí" else "no")
      append("ChatGPT ${chatGptVersion()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
        "${Build.MANUFACTURER} ${Build.MODEL}")
    }
    put(Entry(java.util.UUID.randomUUID().toString().take(8), System.currentTimeMillis(), report,
      "$SERVICE_OFF · ChatGPT ${chatGptVersion()} · Android ${Build.VERSION.RELEASE}"))
  }

  /**
   * What «Compartir diagnóstico» shares: the last attempt's report and the history of the earlier ones, or, before any,
   * the state that explains why there is none (the service, ChatGPT's version, the phone).
   */
  fun report(serviceConnected: Boolean): String {
    val entries = entries()
    if (entries.isEmpty()) return buildString {
      appendLine("Insto · envío en ChatGPT")
      appendLine(OUTCOME + "todavía no hay intentos registrados")
      appendLine("Accesibilidad de Insto ahora: ${state(serviceConnected)}")
      append("ChatGPT ${chatGptVersion()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
        "${Build.MANUFACTURER} ${Build.MODEL}")
    }
    return history(entries, "Accesibilidad de Insto ahora: ${state(serviceConnected)}")
  }

  private fun state(connected: Boolean) = if (connected) "conectada" else "desconectada"

  /** The last attempt's report, or null when there was none. */
  fun read(): String? = entries().lastOrNull()?.report

  /** The last attempt's outcome, for the settings row. */
  fun outcome(): String? = read()?.lineSequence()?.firstOrNull { it.startsWith(OUTCOME) }?.removePrefix(OUTCOME)

  internal fun entries(): List<Entry> = decode(prefs.getString(KEY_HISTORY, null)) +
    // Before 1.85: one report, no history. Kept as the oldest entry until the history rotates it out.
    listOfNotNull(prefs.getString(KEY_LAST, null)?.takeIf { prefs.getString(KEY_HISTORY, null) == null }
      ?.let { Entry("anterior", prefs.getLong(KEY_AT, 0L), it, it.lineSequence().firstOrNull { l -> l.startsWith(OUTCOME) }
        ?.removePrefix(OUTCOME) ?: "") })

  private fun put(entry: Entry) {
    val next = rotate(entries(), entry)
    prefs.edit().putString(KEY_HISTORY, encode(next)).remove(KEY_LAST).remove(KEY_AT).apply()
  }

  private fun chatGptVersion(): String = runCatching {
    val info = app.packageManager.getPackageInfo(ChatGptComposer.PACKAGE, 0)
    "${info.versionName} (${info.longVersionCode})"
  }.getOrDefault("no instalado")

  /** One attempt: its random id, when it was saved, the full report and the one-line summary. No query text. */
  internal data class Entry(val id: String, val at: Long, val report: String, val line: String)

  companion object {
    private const val PREFS = "chatgpt_trace"
    private const val KEY_LAST = "last"
    private const val KEY_AT = "at"
    private const val KEY_HISTORY = "history"
    private const val OUTCOME = "Resultado: "
    private const val SERVICE_OFF = "la Accesibilidad de Insto no estaba conectada al abrir ChatGPT"
    /** Attempts kept: the oldest goes when a new one comes. */
    const val MAX = 30

    /** [entries] with [entry] last: an update of the same id replaces it in place of adding one. */
    internal fun rotate(entries: List<Entry>, entry: Entry): List<Entry> =
      (entries.filter { it.id != entry.id } + entry).takeLast(MAX)

    /** The last entry in full, then one line per earlier entry, newest first. */
    internal fun history(entries: List<Entry>, now: String? = null): String = buildString {
      val last = entries.last()
      appendLine(last.report)
      now?.let { appendLine(it) }
      appendLine("Intento ${last.id} · ${stamp(last.at)}")
      val earlier = entries.dropLast(1).asReversed()
      if (earlier.isNotEmpty()) {
        appendLine()
        appendLine("Intentos anteriores (${earlier.size} de los últimos $MAX, sin textos):")
        earlier.forEach { appendLine("${it.id} · ${stamp(it.at)} · ${it.line}") }
      }
    }.trimEnd()

    private fun stamp(at: Long): String =
      java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(at))

    internal fun encode(entries: List<Entry>): String = org.json.JSONArray().apply {
      entries.forEach { put(org.json.JSONObject().put("id", it.id).put("at", it.at).put("report", it.report).put("line", it.line)) }
    }.toString()

    internal fun decode(raw: String?): List<Entry> = runCatching {
      val array = org.json.JSONArray(raw ?: return emptyList())
      (0 until array.length()).map { array.getJSONObject(it) }
        .map { Entry(it.getString("id"), it.optLong("at"), it.getString("report"), it.optString("line")) }
    }.getOrDefault(emptyList())

    /** One line for the history: outcome, what was seen after it, method and times. No text. */
    fun line(trace: ChatGptTrace, chatGpt: String, android: String = Build.VERSION.RELEASE ?: ""): String =
      listOfNotNull(outcome(trace), "fin ${trace.endMs} ms", trace.clickMs?.let { "clic ${it} ms" },
        "ChatGPT $chatGpt", "Android $android").joinToString(" · ")

    private fun outcome(trace: ChatGptTrace): String =
      label(trace.event) + (trace.observation?.let { " · " + observation(it) } ?: "")

    fun observation(observation: ChatGptHandoffDriver.Observation): String = when (observation) {
      ChatGptHandoffDriver.Observation.IN_CONVERSATION -> "consulta vista en la conversación"
      ChatGptHandoffDriver.Observation.BOX_EMPTIED -> "caja vacía, sin ver la consulta en la conversación"
      ChatGptHandoffDriver.Observation.STILL_IN_BOX -> "la consulta siguió en la caja"
      ChatGptHandoffDriver.Observation.NOT_VISIBLE -> "ChatGPT dejó la pantalla antes de verificar"
      ChatGptHandoffDriver.Observation.INTERRUPTED -> "verificación cortada por otro pedido"
    }

    fun format(trace: ChatGptTrace, chatGpt: String, device: String = "${Build.MANUFACTURER} ${Build.MODEL}",
      android: String = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"): String = buildString {
      fun ms(value: Long?) = value?.let { "$it ms" } ?: "—"
      appendLine("Insto · último intento de envío en ChatGPT")
      appendLine(OUTCOME + outcome(trace))
      appendLine("Tipo: ${if (trace.image) "captura con consulta" else "consulta de texto"} · envío automático: " +
        if (trace.autoSend) "sí" else "no")
      appendLine("ChatGPT $chatGpt · Android $android · $device")
      appendLine("Desde la apertura: ventana de ChatGPT ${ms(trace.windowMs)} · caja ${ms(trace.composerMs)} · " +
        "consulta en la caja ${ms(trace.matchedMs)} · fin ${ms(trace.endMs)}")
      appendLine("Etapas desde la apertura: Enviar habilitado ${ms(trace.sendFoundMs)} · clic ${ms(trace.clickMs)}" +
        (trace.clickAccepted?.let { if (it) " (aceptado)" else " (rechazado)" } ?: "") +
        " · toque alternativo ${ms(trace.gestureMs)}" +
        (trace.gestureCompleted?.let { if (it) " (completado ${ms(trace.gestureDoneMs)})" else " (cancelado por Android)" } ?: "") +
        " · verificación ${ms(trace.observedMs)}")
      appendLine("Método: " + when {
        trace.gestureMs != null -> "toque alternativo en el botón Enviar"
        trace.clickMs != null -> "clic de accesibilidad en Enviar"
        else -> "ninguno"
      } + " · después: " + (trace.observation?.let(::observation) ?: "sin verificar"))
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
      ChatGptHandoffDriver.Event.CLICKED -> "clic de accesibilidad en Enviar aceptado"
      ChatGptHandoffDriver.Event.GESTURE -> "toque alternativo en Enviar despachado"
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
