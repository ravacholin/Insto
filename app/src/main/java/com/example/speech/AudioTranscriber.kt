package com.example.speech

import java.io.File

fun interface AudioTranscriber {
  suspend fun transcribe(file: File): String
}
class TranscriptionException(message: String, val needsKey: Boolean = false) : Exception(message) {
  internal var healthCode: com.example.phone.HealthCode = com.example.phone.HealthCode.INTERPRETATION
    private set

  /**
   * The provider answered correctly but every segment looked like silence, noise or a repetition
   * ([TranscriptionConfidence]). Not a provider failure: the audio is kept and never sent on its own.
   */
  var doubtful: Boolean = false
    private set

  internal constructor(message: String, needsKey: Boolean, code: com.example.phone.HealthCode) : this(message, needsKey) {
    healthCode = code
  }

  internal companion object {
    const val DOUBTFUL_MESSAGE = "No te entendí bien. Probá de nuevo o descartá el audio."

    /** Health code VERIFIED: the transcription service worked; only the content was not trustworthy. */
    fun doubtful(): TranscriptionException =
      TranscriptionException(DOUBTFUL_MESSAGE, false, com.example.phone.HealthCode.VERIFIED).apply { doubtful = true }
  }
}
