package com.example.speech

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import com.example.audio.VoiceCaptureAudioFocus
import android.media.AudioManager
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.HealthCode
import com.example.phone.HealthStage
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** «Leer respuestas en voz alta» (1.39.0), in Ajustes. Stored by name in the assistant's preferences. */
enum class AnswerSpeechMode(val label: String) {
  NEVER("Nunca"),
  /** The default: with headphones, or with the screen off or the lock screen showing. */
  PRIVATE("Con auriculares o bloqueado"),
  ALWAYS("Siempre");

  companion object {
    fun of(stored: String?): AnswerSpeechMode = entries.firstOrNull { it.name == stored } ?: PRIVATE
  }
}

/** What an answer is, for how long it may be read. */
enum class AnswerKind {
  /** A read-only query (weather, agenda, alarms, reminders, battery) or a short result line: about 3 sentences. */
  SHORT,
  /** «¿Cómo viene el día?»: it may be somewhat longer. */
  BRIEFING,
  /**
   * 1.68.0: an answer of the agent, already cut by [com.example.phone.DotRichText.speech] (3 sentences or about 350
   * characters, then «El resto está en pantalla»): that last sentence is not cut again.
   */
  AGENT,
}

/** The phone now, as far as reading aloud is concerned. */
data class SpeechContext(
  val headphones: Boolean,
  /** The screen is off or the lock screen is showing. */
  val locked: Boolean,
  /** The ringer is silent or vibrating, or Do not disturb is on. */
  val quiet: Boolean,
  /** The panel's microphone is listening or recording. */
  val microphone: Boolean,
  /** An alarm is ringing ([com.example.alarmvoice.AlarmVoiceCoordinator]). */
  val alarm: Boolean,
)

/** Whether to read an answer aloud (pure). */
object AnswerSpeechPolicy {
  fun shouldSpeak(mode: AnswerSpeechMode, context: SpeechContext): Boolean {
    if (mode == AnswerSpeechMode.NEVER || context.microphone || context.alarm) return false
    // Silent or Do not disturb: only into headphones, never out loud.
    if (context.quiet && !context.headphones) return false
    return when (mode) {
      AnswerSpeechMode.ALWAYS -> true
      AnswerSpeechMode.PRIVATE -> context.headphones || context.locked
      AnswerSpeechMode.NEVER -> false
    }
  }
}

/** Which panel answers may be read at all (pure). Never a message, a notification, a shared text nor Instinct. */
object AnswerSpeechContent {
  private val silent = setOf(PlatformAction.MESSAGE_SEND, PlatformAction.TEXT_SHARE, PlatformAction.CALL_DIRECT,
    PlatformAction.NOTIFICATION_LIST, PlatformAction.NOTIFICATION_OPEN, PlatformAction.NOTIFICATION_DISMISS,
    PlatformAction.FILE_OPEN, PlatformAction.FILE_SEARCH, PlatformAction.FILE_SHARE, PlatformAction.FILE_RENAME,
    PlatformAction.FILE_COPY, PlatformAction.FILE_MOVE, PlatformAction.FILE_DELETE, PlatformAction.CONTACT_SEARCH,
    PlatformAction.CONTACT_PHONES, PlatformAction.INSTINCT_CAPABILITY, PlatformAction.ROUTINE_RUN, PlatformAction.ROUTINE_IMPORT,
    PlatformAction.CAPABILITY_HEALTH, PlatformAction.EXECUTE_APP_SHORTCUT)

  /** A result card of [command] may be read: a short action result, never one that carries someone's words. */
  fun speakable(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Platform -> command.action !in silent
    is PhoneCommand.Dial, is PhoneCommand.SavePlace -> false
    else -> true
  }

  /**
   * What to read when the panel shows something new, or null. [answer]: an info card's label and spoken text (weather,
   * agenda, reminders, battery, the day's briefing); [card]: a final result card's words. Nothing over shared text.
   */
  fun pick(answerLabel: String?, answerSpoken: String?, briefing: Boolean, cardText: String?, shared: Boolean): Pair<String, AnswerKind>? {
    if (shared) return null
    if (answerSpoken != null && answerLabel != HEALTH_LABEL) return answerSpoken to (if (briefing) AnswerKind.BRIEFING else AnswerKind.SHORT)
    return cardText?.let { it to AnswerKind.SHORT }
  }

  /** The Centro de salud reads its own reply ([AnswerSpeech.diagnostic]). */
  const val HEALTH_LABEL = "Centro de salud"
}

/**
 * Text made for the ear (pure): hours as words («a las siete y media»), no symbols nor emojis, at most about three
 * sentences ([AnswerKind.SHORT]); a briefing may be longer.
 */
object AnswerSpeechText {
  const val MAX_SENTENCES = 3
  const val MAX_BRIEFING_SENTENCES = 8
  private const val MAX_CHARS = 600

  private val clockTime = Regex("""(?i)\b(a\s+)?(?:(las?|desde las?|hasta las?)\s+)?(\d{1,2}):(\d{2})(?:\s*h(?:s)?\b)?""")
  private val celsius = Regex("""\s*°\s*C\b""")
  private val range = Regex("""(\d+)\s*[–-]\s*(\d+)""")
  private val percent = Regex("""\s*%""")
  private val symbols = Regex("""[✓✗•·|→←↑↓⚠️★☆]|[\x{1F000}-\x{1FAFF}]|[\x{2600}-\x{27BF}]""")
  private val spaces = Regex("""\s{2,}""")
  private val sentence = Regex("""(?<=[.!?])\s+""")

  fun forEar(text: String, kind: AnswerKind = AnswerKind.SHORT): String {
    var s = text.replace('\n', ' ')
    s = clockTime.replace(s) { m ->
      val a = m.groupValues[1].isNotEmpty()
      val lead = m.groupValues[2].lowercase(Locale.ROOT)
      val clock = hour(m.groupValues[3].toInt(), m.groupValues[4].toInt()) ?: return@replace m.value
      val prefix = when {
        lead.startsWith("desde") -> "desde "
        lead.startsWith("hasta") -> "hasta "
        else -> ""
      }
      (if (a) "a " else "") + prefix + clock
    }
    s = celsius.replace(s, " grados")
    s = range.replace(s) { "${it.groupValues[1]} a ${it.groupValues[2]}" }
    s = percent.replace(s, " por ciento")
    s = symbols.replace(s, ", ").replace(" ,", ",").replace(Regex(",(\\s*,)+"), ",")
    s = spaces.replace(s, " ").trim().trim(',').trim()
    val limit = when (kind) {
      AnswerKind.BRIEFING -> MAX_BRIEFING_SENTENCES
      AnswerKind.AGENT -> MAX_SENTENCES + 1
      AnswerKind.SHORT -> MAX_SENTENCES
    }
    val sentences = s.split(sentence).filter { it.isNotBlank() }
    return sentences.take(limit).joinToString(" ").take(if (kind == AnswerKind.BRIEFING) MAX_CHARS * 2 else MAX_CHARS).trim()
  }

  /** «las siete y media», «la una y cuarto», «las ocho menos cuarto», «las doce». Null for an impossible hour. */
  fun hour(hour: Int, minute: Int): String? {
    if (hour !in 0..23 || minute !in 0..59) return null
    if (minute == 45) return article((hour + 1) % 24) + " menos cuarto"
    val base = article(hour)
    return when (minute) {
      0 -> base
      15 -> "$base y cuarto"
      30 -> "$base y media"
      else -> "$base y ${number(minute)}"
    }
  }

  private fun article(hour: Int): String {
    val twelve = hour % 12
    return if (twelve == 1) "la una" else "las ${number(if (twelve == 0) 12 else twelve)}"
  }

  private val units = listOf("cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "diez", "once",
    "doce", "trece", "catorce", "quince", "dieciséis", "diecisiete", "dieciocho", "diecinueve", "veinte", "veintiuno",
    "veintidós", "veintitrés", "veinticuatro", "veinticinco", "veintiséis", "veintisiete", "veintiocho", "veintinueve")
  private val tens = mapOf(3 to "treinta", 4 to "cuarenta", 5 to "cincuenta")

  /** 0 to 59 in words. */
  fun number(n: Int): String = when {
    n < 30 -> units[n]
    n % 10 == 0 -> tens.getValue(n / 10)
    else -> "${tens.getValue(n / 10)} y ${units[n % 10]}"
  }
}

/**
 * Reads answers aloud (1.39.0; it was HealthSpeech, which spoke only in the Centro de salud). A local Spanish voice
 * when one is installed, otherwise the engine's default; transient audio focus that lets other audio duck; the
 * [TextToSpeech] is released as soon as it finishes. [stop] cuts it (a new recording, a new request, the panel closed
 * or the card touched). Nothing is sent anywhere: the engine speaks on the phone.
 */
class AnswerSpeech(
  private val context: Context,
  private val scope: CoroutineScope,
  private val mode: () -> AnswerSpeechMode = { AnswerSpeechMode.PRIVATE },
  private val microphone: () -> Boolean = { false },
) {
  private var speaking: Job? = null

  /**
   * Reads [text] if the setting and the phone allow it ([AnswerSpeechPolicy]). Returns whether it started. Never the
   * content of a message, a notification, a shared text or what went to Instinct: the callers pass only answers.
   */
  fun answer(text: String, kind: AnswerKind = AnswerKind.SHORT, onDone: (() -> Unit)? = null): Boolean {
    if (text.isBlank() || !AnswerSpeechPolicy.shouldSpeak(mode(), read())) return false
    val spoken = AnswerSpeechText.forEar(text, kind)
    if (spoken.isBlank()) return false
    start(spoken, health = false, onDone)
    return true
  }

  /** The Centro de salud's diagnostic reply, read as before (its own «voice.tts» check), whatever the setting. */
  fun diagnostic(text: String) = start(text.take(350), health = true)

  fun stop() {
    speaking?.cancel()
    speaking = null
  }

  /** 1.68.0: something is being read now (the agent's answers queue behind it). */
  val busy: Boolean get() = speaking?.isActive == true

  private fun read(): SpeechContext {
    val audio = context.getSystemService(AudioManager::class.java)
    val headphones = runCatching {
      audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { com.example.phone.InstinctAudioDevices.headphones(it.type) } == true
    }.getOrDefault(false)
    val locked = runCatching {
      context.getSystemService(PowerManager::class.java)?.isInteractive == false ||
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }.getOrDefault(false)
    val quiet = runCatching {
      audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL || context.getSystemService(NotificationManager::class.java)
        ?.currentInterruptionFilter.let { it != null && it != NotificationManager.INTERRUPTION_FILTER_ALL }
    }.getOrDefault(true)
    return SpeechContext(headphones, locked, quiet, microphone(), com.example.alarmvoice.AlarmVoiceCoordinator.active != null)
  }

  /** [onDone]: the reading ended whole (not cut, not failed), on the main thread (1.40.0, the follow-up listening). */
  private fun start(speech: String, health: Boolean, onDone: (() -> Unit)? = null) {
    speaking?.cancel()
    speaking = scope.launch(Dispatchers.Main.immediate) {
      val initialized = Channel<Int>(1)
      val finished = Channel<Boolean>(1)
      val tts = TextToSpeech(context) { initialized.trySend(it) }
      val audio = context.getSystemService(AudioManager::class.java)
      val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
      val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).build()
      // 1.58.0: an answer to a capture keeps the capture's exclusive focus (other audio stays paused through the
      // follow-up listening) instead of asking for its own MAY_DUCK focus.
      val shared = !health && VoiceCaptureAudioFocus.extend(VoiceCaptureAudioFocus.Owner.ANSWER)
      var code = HealthCode.UNSUPPORTED
      var spoke = false
      try {
        val success = withTimeoutOrNull(12_000L + speech.length * 70L) {
          if (initialized.receive() != TextToSpeech.SUCCESS) return@withTimeoutOrNull false
          val local = tts.voices?.firstOrNull { it.locale.language == "es" && !it.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
          // The Centro de salud checks the local voice itself; an answer uses the default voice when there is none.
          if (local == null && health) return@withTimeoutOrNull false
          if (local != null && tts.setVoice(local) != TextToSpeech.SUCCESS && health) return@withTimeoutOrNull false
          if (local == null) tts.language = Locale.forLanguageTag("es-AR")
          tts.setAudioAttributes(attributes)
          val id = UUID.randomUUID().toString()
          tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) finished.trySend(true) }
            @Deprecated("Legacy TTS callback")
            override fun onError(utteranceId: String?) { if (utteranceId == id) finished.trySend(false) }
          })
          code = HealthCode.NO_RESULT
          if (!shared) audio?.requestAudioFocus(focus)
          if (tts.speak(speech, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) return@withTimeoutOrNull false
          spoke = true
          finished.receive()
        }
        if (health) CapabilityHealthRuntime.current()?.report("voice.tts",
          if (success == true) HealthCode.VERIFIED else if (success == null) HealthCode.TIMEOUT else code, stage = HealthStage.RESPONSE)
        else LocalCounters.add(if (spoke) LocalCounters.Key.ANSWERS_SPOKEN else LocalCounters.Key.VOICE_UNAVAILABLE)
        if (success == true && spoke && !health) onDone?.let { done -> scope.launch(Dispatchers.Main.immediate) { done() } }
      } finally {
        tts.stop()
        tts.shutdown()
        if (shared) VoiceCaptureAudioFocus.release(VoiceCaptureAudioFocus.Owner.ANSWER)
        else audio?.abandonAudioFocusRequest(focus)
        initialized.close()
        finished.close()
      }
    }
  }
}
