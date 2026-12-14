package com.example.ui

import android.content.Context
import android.content.Intent
import com.example.data.LearnedPhraseStore
import com.example.data.PhraseRewriteStore
import com.example.data.PhraseRewrites
import com.example.data.RoutingLearningCoordinator
import com.example.phone.ActionTrace
import com.example.phone.InterpretedRequest
import com.example.phone.LearningTarget
import com.example.phone.MissedRequestStore
import com.example.phone.MissedRequests
import com.example.phone.PanelHistory
import com.example.phone.RoutedRequests
import com.example.speech.GroqSettingsActivity

/**
 * Where the learning editor and «Corregir interpretación» meet Android (1.85.0, docs/APRENDIZAJE.md): the coordinator
 * over the app's stores, the latest interpreted request read from the phone's own records, and the one intent that
 * opens the editor. Nothing here interprets, runs or sends.
 */
internal object RoutingLearningAccess {
  fun coordinator(context: Context, phrases: LearnedPhraseStore = LearnedPhraseStore(context)): RoutingLearningCoordinator {
    val app = context.applicationContext
    val rewrites = PhraseRewriteStore(app)
    return RoutingLearningCoordinator(
      phrases,
      com.example.data.AssistantRoutingSettings(app).destinationPreferences,
      resolvePending = { canonical -> MissedRequestStore.of(app).update { MissedRequests.remove(it, canonical) } },
      rewrites = object : RoutingLearningCoordinator.Rewrites {
        override fun read(): List<PhraseRewrites.Rule> = rewrites.read()
        override fun remove(from: String): Boolean = rewrites.remove(from)
      },
      agent = { com.example.phone.AgentIdentity.name(app) },
    )
  }

  /**
   * The latest request Insto interpreted, within [InterpretedRequest.WINDOW_MILLIS]: the last one routed outside the
   * phone ([RoutedRequests]) or the last phone action with the words that asked for it ([PanelHistory], [ActionTrace]).
   * Call off the main thread.
   */
  fun latest(context: Context, now: Long = System.currentTimeMillis()): InterpretedRequest? {
    val routed = runCatching { RoutedRequests.of(context).latest() }.getOrNull()
      ?.takeIf { it.destination != null }
      ?.let { InterpretedRequest(it.original ?: it.shown, LearningTarget.of(it.destination), null, it.createdAt) }
    val local = runCatching { PanelHistory.recent(context, 1).firstOrNull() }.getOrNull()?.let { entry ->
      ActionTrace.read(context, entry.id)?.heard?.let { InterpretedRequest(it, LearningTarget.INSTO, entry.summary, entry.at) }
    }
    return InterpretedRequest.latest(routed, local, now)
  }

  /**
   * The learning editor for [request] in IA › Frases aprendidas. [review]: opened from «Corregir interpretación», so a
   * cancel keeps the case in «Aprendizaje» (when that list is on and the text may be kept).
   */
  fun intent(context: Context, text: String, interpretation: String?, target: LearningTarget?, review: Boolean): Intent =
    Intent(context, GroqSettingsActivity::class.java)
      .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.SECTION_PHRASES)
      .putExtra(GroqSettingsActivity.EXTRA_TEACH, text)
      .putExtra(GroqSettingsActivity.EXTRA_TEACH_CANONICAL, MissedRequests.canonical(text))
      .putExtra(GroqSettingsActivity.EXTRA_TEACH_INTERPRETATION, interpretation)
      .putExtra(GroqSettingsActivity.EXTRA_TEACH_TARGET, target?.name)
      .putExtra(GroqSettingsActivity.EXTRA_TEACH_REVIEW, review)

  fun intent(context: Context, request: InterpretedRequest, agent: String): Intent =
    intent(context, request.text, request.interpretation(agent), request.target, review = true)

  /** «Corregir interpretación» was cancelled: the case stays for later, under «Aprendizaje»'s own filters. */
  fun keepForReview(context: Context, text: String, interpretation: String?, target: LearningTarget?) {
    val ending = if (target == LearningTarget.INSTO) MissedRequests.Ending.WRONG_ACTION else MissedRequests.Ending.MISROUTED
    runCatching {
      MissedRequestStore.of(context).update { state ->
        MissedRequests.record(state, text, ending, null, System.currentTimeMillis(), interpretation = interpretation, target = target)
      }
    }
  }
}
