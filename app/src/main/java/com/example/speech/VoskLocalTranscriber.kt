package com.example.speech

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import com.example.alarmvoice.AlarmVoiceModel
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

/**
 * The single Vosk model of the process (the files are [AlarmVoiceModel]'s one installation): the alarm, the
 * transcription fallback and the Centro de salud all go through here, never through `Model(...)` directly.
 */
object LocalSpeechModel {
  /** A transcription keeps the model this long after it ends, for a command right after. In process only. */
  const val LINGER_MILLIS = 30_000L

  private val closer = Executors.newSingleThreadScheduledExecutor { Thread(it, "insto-vosk-release").apply { isDaemon = true } }
  private val shared = SharedModel<Model>(
    closer = { it.close() },
    clock = SystemClock::elapsedRealtime,
    schedule = { delay, action -> closer.schedule(action, delay, TimeUnit.MILLISECONDS) },
  )

  private fun loader(context: Context): (() -> Model?)? {
    val files = AlarmVoiceModel(context)
    if (!files.hasRequiredFiles()) return null
    val path = files.directory.absolutePath
    return { LibVosk.setLogLevel(LogLevel.WARNINGS); Model(path) }
  }

  /** Loads in the background and keeps the model until [unpin] (an alarm is ringing). */
  fun preload(context: Context) {
    val load = loader(context) ?: return
    shared.preload(load) { task -> thread(name = "insto-vosk-load", isDaemon = true) { task() } }
  }

  /** One use of the model; null when it is not installed or cannot be loaded. Blocking: call off the main thread. */
  fun obtain(context: Context): SharedModel<Model>.Lease? = loader(context)?.let(shared::acquire)

  fun unpin() = shared.unpin()

  fun trim() = shared.trim()

  val lastLoadMillis: Long? get() = shared.lastLoadMillis
}

/**
 * [LocalTranscriber] with Vosk: decodes the panel's AAC recording to 16 kHz PCM (MediaExtractor/MediaCodec) and
 * runs one open-vocabulary pass, without any grammar. Codec, recognizer, extractor and the model's lease are
 * released on every path, cancellation included.
 */
class VoskLocalTranscriber(context: Context, private val limits: PcmLimits = PcmLimits()) : LocalTranscriber {
  private val app = context.applicationContext

  override fun isReady(): Boolean = AlarmVoiceModel(app).hasRequiredFiles()

  override suspend fun transcribe(file: File): LocalTranscription {
    if (!isReady()) throw LocalTranscriptionException.notInstalled()
    val extractor = MediaExtractor()
    try {
      runCatching { extractor.setDataSource(file.absolutePath) }.onFailure { throw unsupported() }
      val track = (0 until extractor.trackCount).firstOrNull { index ->
        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
      } ?: throw unsupported()
      extractor.selectTrack(track)
      val format = extractor.getTrackFormat(track)
      if (format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) != 1 ||
        format.getInteger(MediaFormat.KEY_SAMPLE_RATE) != PcmLimits.SAMPLE_RATE) throw unsupported()
      val durationMillis = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else null
      if (durationMillis != null && durationMillis > limits.maxAudioMillis) throw LocalTranscriptionException.tooLong(limits.maxAudioMillis / 1000)
      coroutineContext.ensureActive()
      val lease = runInterruptible { LocalSpeechModel.obtain(app) }
        ?: throw LocalTranscriptionException(LocalTranscriptionException.Kind.MODEL_LOAD,
          "No se pudo cargar el reconocimiento local. El audio se conserva.")
      try {
        val recognizer = Recognizer(lease.model, PcmLimits.SAMPLE_RATE.toFloat()).apply { setWords(true) }
        try {
          val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
          try {
            codec.configure(format, null, null, 0)
            codec.start()
            val results = decodePcm(codec, extractor, recognizer, limits, durationMillis)
            val words = results.flatMap(::words)
            val text = words.joinToString(" ") { it.first }.trim()
            if (text.isEmpty()) throw LocalTranscriptionException.noSpeech()
            return LocalTranscription(text, WordConfidence.of(words.map { it.second }), lease.loadMillis)
          } finally {
            runCatching { codec.stop() }
            codec.release()
          }
        } finally {
          recognizer.close()
        }
      } finally {
        lease.close(LocalSpeechModel.LINGER_MILLIS)
      }
    } finally {
      extractor.release()
    }
  }

  private fun unsupported() = LocalTranscriptionException(LocalTranscriptionException.Kind.UNSUPPORTED_AUDIO,
    "El reconocimiento local no pudo leer el audio. Se conserva para reintentar.")

  /** Words of a Vosk result with `setWords(true)`, with their confidence; «[unk]» is dropped. */
  private fun words(json: String): List<Pair<String, Double?>> = runCatching {
    val result = JSONObject(json)
    val array = result.optJSONArray("result")
    if (array != null && array.length() > 0) (0 until array.length()).map { index ->
      val word = array.getJSONObject(index)
      word.optString("word") to (if (word.has("conf")) word.optDouble("conf") else null)
    } else result.optString("text").split(' ').filter(String::isNotBlank).map { it to null }
  }.getOrDefault(emptyList()).filter { it.first.isNotBlank() && it.first != "[unk]" }

  /**
   * Feeds the decoded PCM to [recognizer] until the end of the stream. Throws when the decoding outlives its deadline,
   * the PCM exceeds the audio limit (the recording declared no duration) or the decoder changes to another format:
   * never an empty result in silence.
   */
  private suspend fun decodePcm(
    codec: MediaCodec, extractor: MediaExtractor, recognizer: Recognizer, limits: PcmLimits, durationMillis: Long?,
  ): List<String> {
    val deadline = SystemClock.elapsedRealtime() + limits.decodeDeadlineMillis(durationMillis)
    val info = MediaCodec.BufferInfo()
    val results = mutableListOf<String>()
    var inputEnded = false
    var totalBytes = 0
    while (SystemClock.elapsedRealtime() < deadline) {
      coroutineContext.ensureActive()
      if (!inputEnded) {
        val index = codec.dequeueInputBuffer(5_000)
        if (index >= 0) {
          val length = extractor.readSampleData(checkNotNull(codec.getInputBuffer(index)), 0)
          if (length < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputEnded = true
          } else {
            codec.queueInputBuffer(index, 0, length, extractor.sampleTime, 0)
            extractor.advance()
          }
        }
      }
      val index = codec.dequeueOutputBuffer(info, 5_000)
      if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        val output = codec.outputFormat
        if (output.getInteger(MediaFormat.KEY_CHANNEL_COUNT) != 1 || output.getInteger(MediaFormat.KEY_SAMPLE_RATE) != PcmLimits.SAMPLE_RATE ||
          output.containsKey(MediaFormat.KEY_PCM_ENCODING) && output.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT)
          throw unsupported()
      }
      if (index < 0) continue
      try {
        totalBytes += info.size
        if (totalBytes > limits.maxPcmBytes) throw LocalTranscriptionException.tooLong(limits.maxAudioMillis / 1000)
        if (info.size > 0) {
          val buffer = checkNotNull(codec.getOutputBuffer(index))
          buffer.position(info.offset)
          buffer.limit(info.offset + info.size)
          val pcm = ByteArray(info.size).also { buffer.get(it) }
          if (recognizer.acceptWaveForm(pcm, pcm.size)) results += recognizer.result
        }
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return results + recognizer.finalResult
      } finally {
        codec.releaseOutputBuffer(index, false)
      }
    }
    throw LocalTranscriptionException(LocalTranscriptionException.Kind.TIMEOUT,
      "El reconocimiento local tardó demasiado. El audio se conserva para reintentar.")
  }
}
