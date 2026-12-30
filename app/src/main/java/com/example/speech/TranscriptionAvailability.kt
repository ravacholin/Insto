package com.example.speech

import android.content.Context
import com.example.alarmvoice.AlarmVoiceModel
import com.example.phone.GeminiSettings
import com.example.phone.NetworkAccess
import com.example.phone.networkAccess

/**
 * What Ajustes → Transcripción shows about each recognizer right now: read locally, without calling any provider.
 * Never a key, an audio or a text: only whether each one is configured, whether its circuit skips it, and the network.
 */
internal data class TranscriptionAvailability(
  val online: Boolean,
  val geminiConfigured: Boolean,
  val geminiCircuitOpen: Boolean,
  val liveCircuitOpen: Boolean = false,
  val groqConfigured: Boolean,
  val groqCircuitOpen: Boolean,
  val localInstalled: Boolean,
) {
  fun describe(): String = listOf(
    "Conexión: " + if (online) "con Internet" else "sin Internet (se usa el reconocimiento local si está instalado)",
    "Gemini Transcribe Live 1: " + state(geminiConfigured, liveCircuitOpen || geminiCircuitOpen,
      "falta la clave de Gemini o Gemini está apagado"),
    "Gemini Transcribe 1: " + state(geminiConfigured, geminiCircuitOpen, "falta la clave de Gemini o Gemini está apagado"),
    "Groq Whisper: " + state(groqConfigured, groqCircuitOpen, "falta la clave de Groq"),
    "Local: " + if (localInstalled) "modelo instalado" else "modelo sin descargar",
  ).joinToString("\n")

  private fun state(configured: Boolean, open: Boolean, missing: String) = when {
    !configured -> missing
    open -> "en pausa por fallas recientes (se prueba de nuevo sola)"
    else -> "disponible"
  }

  companion object {
    fun read(context: Context) = TranscriptionAvailability(
      online = runCatching { context.networkAccess() != NetworkAccess.NONE }.getOrDefault(false),
      geminiConfigured = runCatching { GeminiSettings(context).isEnabled() }.getOrDefault(false),
      geminiCircuitOpen = TranscriptionCircuitBreaker.gemini.isOpen(),
      liveCircuitOpen = TranscriptionCircuitBreaker.geminiLive.isOpen(),
      groqConfigured = runCatching { GroqKeyStore(context).readValue() != null }.getOrDefault(false),
      groqCircuitOpen = TranscriptionCircuitBreaker.shared.isOpen(),
      localInstalled = runCatching { AlarmVoiceModel(context).hasRequiredFiles() }.getOrDefault(false),
    )

    fun describeChoice(provider: TranscriptionProvider): String = when (provider) {
      TranscriptionProvider.GEMINI_LIVE -> "Mientras hablás, el micrófono transcribe en directo con Gemini Transcribe " +
        "Live 1 y vas viendo el texto. Si Live no está disponible o falla, la misma grabación pasa a Gemini Transcribe " +
        "1, después a Groq y, sin Internet, al reconocimiento local. Los audios guardados, compartidos y los " +
        "reintentos usan Gemini Transcribe 1. En el nivel gratuito, Google puede usar el audio para mejorar sus productos."
      TranscriptionProvider.GEMINI -> "Usa tu clave de Gemini. Si Gemini falla, no tiene cuota o tarda demasiado, " +
        "sigue Groq con la misma grabación y, sin Internet, el reconocimiento local. En el nivel gratuito, Google " +
        "puede usar el audio para mejorar sus productos."
      TranscriptionProvider.GROQ -> "Lo que Insto usaba antes: Groq Whisper y, si falla, el reconocimiento local."
      TranscriptionProvider.LOCAL -> "Solo en el teléfono: el audio nunca sale de él. Necesita el modelo descargado " +
        "y entiende menos que los motores remotos."
    }
  }
}
