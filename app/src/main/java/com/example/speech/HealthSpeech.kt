package com.example.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.HealthCode
import com.example.phone.HealthStage
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Short diagnostic responses using a locally installed Spanish voice when available. */
internal class HealthSpeech(private val context: Context, private val scope: CoroutineScope) {
  private var speaking: Job? = null

  fun speak(message: String) {
    speaking?.cancel()
    speaking = scope.launch(Dispatchers.Main.immediate) {
      val initialized = Channel<Int>(1)
      val finished = Channel<Boolean>(1)
      val tts = TextToSpeech(context) { initialized.trySend(it) }
      var code = HealthCode.UNSUPPORTED
      try {
        val speech = message.take(350)
        val success = withTimeoutOrNull(12_000L + speech.length * 70L) {
          if (initialized.receive() != TextToSpeech.SUCCESS) return@withTimeoutOrNull false
          val voice = tts.voices?.firstOrNull { it.locale.language == "es" && !it.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features } ?: return@withTimeoutOrNull false
          if (tts.setVoice(voice) != TextToSpeech.SUCCESS) return@withTimeoutOrNull false
          val id = UUID.randomUUID().toString()
          tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) finished.trySend(true) }
            @Deprecated("Legacy TTS callback")
            override fun onError(utteranceId: String?) { if (utteranceId == id) finished.trySend(false) }
          })
          code = HealthCode.NO_RESULT
          if (tts.speak(speech, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS)
            return@withTimeoutOrNull false
          finished.receive()
        }
        val health = CapabilityHealthRuntime.current()
        health?.report("voice.tts", if (success == true) HealthCode.VERIFIED else if (success == null) HealthCode.TIMEOUT else code,
          stage = HealthStage.RESPONSE)
      } finally {
        tts.stop()
        tts.shutdown()
        initialized.close()
        finished.close()
      }
    }
  }
}
