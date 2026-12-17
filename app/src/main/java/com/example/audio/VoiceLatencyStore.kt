package com.example.audio

import android.content.Context
import android.util.AtomicFile
import com.example.phone.InterpretationStage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** The stages the Centro de salud shows. [TOTAL] goes from the end of speech to the result. */
enum class VoiceLatencyStage(val key: String, val label: String) {
  TOTAL("total", "De punta a punta"),
  OPEN("open", "Apertura del asistente"),
  /** 1.63.0: from Inicio's creation to its first frame (icon or «Ampliar»). */
  HOME_OPEN("home_open", "Apertura de Inicio"),
  MIC_READY("mic_ready", "Micrófono disponible"),
  INTERPRETATION("interpretation", "Interpretación"),
  DISPATCH("dispatch", "Despacho"),
  VERIFY("verify", "Verificación"),
  EXTERNAL_CALLS("external_calls", "Llamadas externas"),
  TRANSCRIPTION("transcription", "Transcripción"),
  LOCAL("local", "Parser local"),
  DECISIONS("decisions", "Decisions"),
  /** Groq's confirmation of a Decisions choice; before it was counted inside «Parser local». */
  AI_VERIFICATION("ai_verification", "Verificación (Groq)"),
  EXTRACTION("extraction", "Extracción"),
  FALLBACK("fallback", "Respaldo (Groq)"),
  /** Transcription by the local recognizer (Vosk) when Groq failed or was skipped; not the interpretation fallback. */
  LOCAL_TRANSCRIPTION("local_transcription", "Transcripción local"),
  /** The failed Groq attempt before a local transcription. */
  REMOTE_ATTEMPT("remote_attempt", "Intento fallido de Groq"),
  MODEL_LOAD("model_load", "Carga del modelo local"),
  /** «¿Cuánto tardo a X?» (1.45.0): from the question to the travel time on the card (location, geocoder, Routes API). */
  ROUTE("route", "Cómo llegar"),
  /** «Avisale a X que llego» (1.46.0): from the request to the draft on its card (location, Routes API). */
  ARRIVAL("arrival", "Avisar llegada"),
  /** Gemini Transcribe Live 1: from the microphone opening to the session ready (`setupComplete`). */
  LIVE_CONNECT("live_connect", "Live · conexión"),
  /** Gemini Transcribe Live 1: from the first audio sent to the first text on screen. */
  LIVE_FIRST_PARTIAL("live_first_partial", "Live · primer texto parcial"),
  /** Gemini Transcribe Live 1: from the end of speech to the final transcription. */
  LIVE_FINAL("live_final", "Live · fin del habla a texto definitivo"),
  /** «Transcripción» by the engine that wrote the text, to compare them (Live, Gemini Transcribe 1, Groq). */
  TRANSCRIPTION_LIVE("transcription_live", "Transcripción · Gemini Live"),
  TRANSCRIPTION_GEMINI("transcription_gemini", "Transcripción · Gemini Transcribe 1"),
  TRANSCRIPTION_GROQ("transcription_groq", "Transcripción · Groq");

  companion object {
    /** The per-engine transcription stage of [source]; null for the phone (it has its own stage). */
    fun transcriptionOf(source: com.example.speech.TranscriptionSource?): VoiceLatencyStage? = when (source) {
      com.example.speech.TranscriptionSource.GEMINI_LIVE -> TRANSCRIPTION_LIVE
      com.example.speech.TranscriptionSource.GEMINI -> TRANSCRIPTION_GEMINI
      com.example.speech.TranscriptionSource.GROQ -> TRANSCRIPTION_GROQ
      com.example.speech.TranscriptionSource.LOCAL, null -> null
    }

    fun of(stage: InterpretationStage): VoiceLatencyStage = when (stage) {
      InterpretationStage.LOCAL -> LOCAL
      InterpretationStage.DECISIONS -> DECISIONS
      InterpretationStage.VERIFICATION -> AI_VERIFICATION
      InterpretationStage.EXTRACTION -> EXTRACTION
      InterpretationStage.FALLBACK -> FALLBACK
    }
  }
}

/**
 * Daily voice latency: per day and stage, the durations of the last [MAX_SAMPLES] requests, from which p50 and p95
 * are computed. Durations only: no audio, transcripts or providers' answers. Pure, so it is tested without Android.
 */
object VoiceLatencyDays {
  const val MAX_DAYS = 7
  const val MAX_SAMPLES = 200

  data class Day(val day: String, val samples: Map<VoiceLatencyStage, List<Long>>)
  data class Summary(val stage: VoiceLatencyStage, val count: Int, val p50: Long, val p95: Long)

  fun record(days: List<Day>, day: String, sample: Map<VoiceLatencyStage, Long>): List<Day> {
    if (sample.isEmpty()) return days
    val today = days.firstOrNull { it.day == day } ?: Day(day, emptyMap())
    val merged = VoiceLatencyStage.entries.mapNotNull { stage ->
      val previous = today.samples[stage].orEmpty()
      val added = sample[stage]?.coerceAtLeast(0)
      val values = if (added == null) previous else (previous + added).takeLast(MAX_SAMPLES)
      values.takeIf { it.isNotEmpty() }?.let { stage to it }
    }.toMap()
    return (days.filter { it.day != day } + Day(day, merged)).sortedByDescending { it.day }.take(MAX_DAYS)
  }

  /** Nearest-rank percentile of [values]; [fraction] between 0 and 1. */
  fun percentile(values: List<Long>, fraction: Double): Long {
    require(values.isNotEmpty())
    val sorted = values.sorted()
    val rank = kotlin.math.ceil(fraction * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
  }

  fun summary(day: Day): List<Summary> = VoiceLatencyStage.entries.mapNotNull { stage ->
    day.samples[stage]?.takeIf { it.isNotEmpty() }?.let { Summary(stage, it.size, percentile(it, 0.5), percentile(it, 0.95)) }
  }

  fun encode(days: List<Day>): String = JSONObject().put("days", JSONArray(days.map { day ->
    JSONObject().put("day", day.day).put("samples", JSONObject().apply {
      day.samples.forEach { (stage, values) -> put(stage.key, JSONArray(values)) }
    })
  })).toString()

  fun decode(text: String): List<Day> {
    val days = JSONObject(text).optJSONArray("days") ?: return emptyList()
    return (0 until days.length()).map { index ->
      val o = days.getJSONObject(index)
      val samples = o.optJSONObject("samples") ?: JSONObject()
      Day(o.getString("day"), VoiceLatencyStage.entries.mapNotNull { stage ->
        samples.optJSONArray(stage.key)?.let { values -> stage to (0 until values.length()).map(values::getLong) }
      }.toMap())
    }
  }
}

/**
 * [VoiceLatencyDays] in private storage excluded from backups, with atomic writes. Writes run on one background
 * thread and never throw; reading is a small file, for the Centro de salud.
 */
class VoiceLatencyStore(context: Context) {
  private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))

  fun read(): List<VoiceLatencyDays.Day> = synchronized(lock) {
    runCatching { VoiceLatencyDays.decode(file.readFully().toString(Charsets.UTF_8)) }.getOrDefault(emptyList())
  }

  private val pending = ArrayDeque<Pair<Map<VoiceLatencyStage, Long>, Long>>()

  fun record(sample: Map<VoiceLatencyStage, Long>, now: Long = System.currentTimeMillis()) {
    if (sample.isEmpty()) return
    synchronized(pending) {
      val needsWrite = pending.isEmpty()
      if (pending.size == 128) pending.removeFirst()
      pending.addLast(sample.toMap() to now)
      if (needsWrite) writer.schedule(::flush, 250, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
  }

  private fun flush() {
    val batch = synchronized(pending) { pending.toList().also { pending.clear() } }
    runCatching {
      synchronized(lock) {
        val updated = batch.fold(read()) { days, (sample, now) -> VoiceLatencyDays.record(days, dayOf(now), sample) }
        val stream = file.startWrite()
        try {
          stream.write(VoiceLatencyDays.encode(updated).toByteArray(Charsets.UTF_8))
          file.finishWrite(stream)
        } catch (error: Exception) {
          file.failWrite(stream)
          throw error
        }
      }
    }
  }

  companion object {
    const val FILE_NAME = "voice-latency.json"
    private val lock = Any()
    private val writer = Executors.newSingleThreadScheduledExecutor { Thread(it, "insto-voice-latency").apply { isDaemon = true } }

    fun dayOf(millis: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(millis))
  }
}
