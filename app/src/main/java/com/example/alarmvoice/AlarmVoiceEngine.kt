package com.example.alarmvoice

import android.content.Context
import com.example.speech.LocalSpeechModel
import com.example.speech.SharedModel
import org.json.JSONObject
import org.vosk.Model

/**
 * The alarm's view of the shared Vosk model ([LocalSpeechModel]): preloaded when an alarm is detected, so the screen
 * does not wait for it twice, and released when listening ends. The model itself is closed only when nothing else
 * (the transcription fallback, the Centro de salud) is using it. Everything runs on the phone.
 */
object AlarmVoiceEngine {
  fun preload(context: Context) = LocalSpeechModel.preload(context)

  /** One use of the model, loading it here if needed; null when it is not installed or cannot be read. Blocking. */
  fun obtain(context: Context): SharedModel<Model>.Lease? = LocalSpeechModel.obtain(context)

  /** The alarm no longer needs the preloaded model. */
  fun release() = LocalSpeechModel.unpin()

  /** Words and confidences of a Vosk final result (with setWords(true)); falls back to its «text». */
  fun words(json: String?): List<Pair<String, Double?>> = runCatching {
    val obj = JSONObject(json ?: return emptyList())
    val result = obj.optJSONArray("result")
    if (result != null && result.length() > 0) List(result.length()) { i ->
      val w = result.getJSONObject(i)
      w.optString("word") to (if (w.has("conf")) w.optDouble("conf") else null)
    } else obj.optString("text").split(' ').filter { it.isNotBlank() }.map { it to null }
  }.getOrDefault(emptyList())

  fun partial(json: String?): String? = runCatching { JSONObject(json ?: return null).optString("partial") }.getOrNull()
}
