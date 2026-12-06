package com.example.ui

import android.app.Application
import android.app.KeyguardManager
import android.media.AudioManager
import android.os.PowerManager
import com.example.phone.FollowUp
import com.example.phone.FollowUpContext
import com.example.phone.FollowUpMode
import com.example.phone.FollowUpPolicy
import com.example.phone.FollowUpResolver
import com.example.phone.LocalCounters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * «Seguir escuchando después de responder» (1.40.0), kept out of [MainViewModel]: after an answer read aloud
 * ([afterSpoken]) or when the panel asks something ([observe]: a clarification, a draft missing a datum, the choice of
 * a contact) the microphone reopens by itself for [FollowUpPolicy.LISTEN_MILLIS] with the usual VAD; without a voice
 * it closes silently. [FollowUpPolicy] says when: never after a message, a call, Instinct, a shared text or an error,
 * nor while an alarm rings; at most three times in a row; a touch ([touched]) or closing the panel ([dismissed]) ends
 * it. It also keeps what the last answer was about for two minutes, in memory only ([remember], [resolve]).
 */
internal class FollowUpListening(
  private val app: Application,
  scope: CoroutineScope,
  state: StateFlow<FloatingAssistantState>,
  private val host: Host,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  interface Host {
    fun mode(): FollowUpMode
    /** Opens the microphone for a follow-up; false when it could not. */
    fun startListening(): Boolean
    /** Closes a follow-up capture that has not heard a voice yet. */
    fun stopListening()
    /** The panel is asking something the person answers by voice. */
    fun asking(): Boolean
    /** What came last was a message, a call, Instinct or a shared text. */
    fun excluded(): Boolean
    fun panelOpen(): Boolean
  }

  private var streak = 0
  /** The capture in progress was opened by this controller. */
  var listening = false
    private set
  private var context: FollowUpContext? = null
  private var lastMode = FloatingMode.IDLE
  private var lastState: FloatingAssistantState = state.value

  init {
    scope.launch { state.collect(::observe) }
  }

  /** AnswerSpeech finished reading an answer whole. */
  fun afterSpoken() = maybe(FollowUpPolicy.Trigger.SPOKEN_ANSWER)

  private fun observe(s: FloatingAssistantState) {
    val ended = lastMode != FloatingMode.IDLE && s.mode == FloatingMode.IDLE
    lastMode = s.mode
    lastState = s
    // A question of the panel shows when a request settles idle with a choice or a clarification pending.
    if (ended && !listening && s.error == null && host.asking()) maybe(FollowUpPolicy.Trigger.QUESTION)
  }

  private fun maybe(trigger: FollowUpPolicy.Trigger) {
    val s = lastState
    if (listening || s.mode != FloatingMode.IDLE) return
    val facts = FollowUpPolicy.Facts(headphones = headphones(), locked = locked(),
      alarm = com.example.alarmvoice.AlarmVoiceCoordinator.active != null, error = s.error != null,
      excluded = host.excluded() || s.sourceContext != null, streak = streak, panelOpen = host.panelOpen())
    if (!FollowUpPolicy.reopen(host.mode(), trigger, facts)) return
    listening = true
    streak++
    if (host.startListening()) LocalCounters.add(LocalCounters.Key.FOLLOW_UP_LISTENED) else listening = false
  }

  /** The person touched the screen: the follow-up capture closes and the streak starts over. */
  fun touched() {
    streak = 0
    if (listening) { listening = false; host.stopListening() }
  }

  /** The person opened the microphone themselves: a new streak. */
  fun manual() { streak = 0; listening = false }

  fun dismissed() { streak = 0; listening = false; context = null }

  /** The follow-up capture heard nothing and closed silently. */
  fun ended() { listening = false }

  /** The follow-up capture heard a voice: it is sent like any recording. */
  fun heard() {
    if (!listening) return
    listening = false
    LocalCounters.add(LocalCounters.Key.FOLLOW_UP_USED)
  }

  fun remember(next: FollowUpContext) { context = next }

  /** A short follow-up with a valid context, or null: the phrase then follows the usual path. */
  fun resolve(text: String): FollowUp? = FollowUpResolver.resolve(text, context, clock())

  private fun headphones(): Boolean = runCatching {
    app.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
      ?.any { com.example.phone.InstinctAudioDevices.headphones(it.type) } == true
  }.getOrDefault(false)

  private fun locked(): Boolean = runCatching {
    app.getSystemService(PowerManager::class.java)?.isInteractive == false ||
      app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
  }.getOrDefault(false)
}
