package com.example.context

import android.content.Context

/**
 * «Mirar la pantalla al abrir Insto» (on by default), «Apps que Insto no mira» (empty by default) and, since the
 * second phase, the consent to send the screen text to Groq, «Preguntar antes de enviar la pantalla» (off) and
 * «Leer respuestas en voz alta» (on, only for spoken requests) and, since the third phase, the separate consent for
 * images and «Mandar imagen» (when needed) and, since the fifth phase, «Mandar a Instinct sin vista previa» (off)
 * and «Avisarle a Instinct por WhatsApp que dejé una pantalla» (on). Only these choices are stored; what was on screen,
 * the requests and the answers never are.
 */
class ScreenContextSettings(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

  fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)
  fun setEnabled(value: Boolean) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

  fun excludedPackages(): Set<String> = prefs.getStringSet(KEY_EXCLUDED, emptySet()).orEmpty().toSet()
  fun setExcludedPackages(packages: Set<String>) {
    prefs.edit().putStringSet(KEY_EXCLUDED, packages.map(String::trim).filter(String::isNotEmpty).toSet()).apply()
  }

  /** The person accepted, once, that the screen text goes to Groq to answer. Revocable in Insto mira. */
  fun groqConsent(): Boolean = prefs.getBoolean(KEY_GROQ_CONSENT, false)
  fun setGroqConsent(value: Boolean) { prefs.edit().putBoolean(KEY_GROQ_CONSENT, value).apply() }

  /** Ask every time before the screen text leaves the phone, even after consenting. */
  fun askBeforeSending(): Boolean = prefs.getBoolean(KEY_ASK_BEFORE, false)
  fun setAskBeforeSending(value: Boolean) { prefs.edit().putBoolean(KEY_ASK_BEFORE, value).apply() }

  /** Read the answer aloud when the request was spoken. */
  fun readAloud(): Boolean = prefs.getBoolean(KEY_READ_ALOUD, true)
  fun setReadAloud(value: Boolean) { prefs.edit().putBoolean(KEY_READ_ALOUD, value).apply() }

  /**
   * The person accepted, once, that an image of the screen (everything visible) goes to Gemini to answer. Separate
   * from [groqConsent]: the image carries more than the text. Revocable in Insto mira.
   */
  fun imageConsent(): Boolean = prefs.getBoolean(KEY_IMAGE_CONSENT, false)
  fun setImageConsent(value: Boolean) { prefs.edit().putBoolean(KEY_IMAGE_CONSENT, value).apply() }

  /** «Mandar imagen: nunca / cuando haga falta / siempre». With «nunca» Insto does not even take the capture. */
  fun imageMode(): ScreenImageMode =
    prefs.getString(KEY_IMAGE_MODE, null)?.let { stored -> ScreenImageMode.entries.firstOrNull { it.name == stored } }
      ?: ScreenImageMode.WHEN_NEEDED
  fun setImageMode(value: ScreenImageMode) { prefs.edit().putString(KEY_IMAGE_MODE, value.name).apply() }

  /**
   * «Permitir que Insto toque y escriba en otras apps» (fase 4): OFF by default and per phone (never restored from a
   * backup). [handsExplained]: the explanation dialog was shown and accepted once.
   */
  fun handsEnabled(): Boolean = prefs.getBoolean(KEY_HANDS, false)
  fun setHandsEnabled(value: Boolean) { prefs.edit().putBoolean(KEY_HANDS, value).apply() }
  fun handsExplained(): Boolean = prefs.getBoolean(KEY_HANDS_EXPLAINED, false)
  fun setHandsExplained(value: Boolean) { prefs.edit().putBoolean(KEY_HANDS_EXPLAINED, value).apply() }

  /** «Confirmar cada paso» (default) or «Seguir sin preguntar los pasos de bajo riesgo». */
  fun handsMode(): HandsMode =
    prefs.getString(KEY_HANDS_MODE, null)?.let { stored -> HandsMode.entries.firstOrNull { it.name == stored } } ?: HandsMode.CONFIRM_EACH
  fun setHandsMode(value: HandsMode) { prefs.edit().putString(KEY_HANDS_MODE, value.name).apply() }

  /**
   * «Mandar a Instinct sin vista previa» (fase 5): OFF by default, so the exact text, the thumbnail and «Incluir
   * imagen» are shown before anything goes to the log.
   */
  fun forwardSkipPreview(): Boolean = prefs.getBoolean(KEY_FORWARD_SKIP_PREVIEW, false)
  fun setForwardSkipPreview(value: Boolean) { prefs.edit().putBoolean(KEY_FORWARD_SKIP_PREVIEW, value).apply() }

  /**
   * «Avisarle a Instinct por WhatsApp que dejé una pantalla» (fase 5): ON by default. A short fixed message with the
   * id and the request, never the screen. Off when Instinct reads the sheet on its own.
   */
  fun forwardWake(): Boolean = prefs.getBoolean(KEY_FORWARD_WAKE, true)
  fun setForwardWake(value: Boolean) { prefs.edit().putBoolean(KEY_FORWARD_WAKE, value).apply() }

  /** Whether a request that sends the image must show the image consent dialog first. */
  fun needsImageConsentDialog(): Boolean = !imageConsent() || askBeforeSending()

  /** Whether a request about the screen must show the consent dialog before going to Groq. */
  fun needsConsentDialog(): Boolean = !groqConsent() || askBeforeSending()

  companion object {
    const val FILE = "screen_context"
    private const val KEY_GROQ_CONSENT = "groq_consent"
    private const val KEY_ASK_BEFORE = "ask_before_sending"
    private const val KEY_READ_ALOUD = "read_answers_aloud"
    private const val KEY_ENABLED = "look_on_open"
    private const val KEY_EXCLUDED = "excluded_packages"
    private const val KEY_IMAGE_CONSENT = "image_consent"
    private const val KEY_IMAGE_MODE = "image_mode"
    private const val KEY_HANDS = "hands_enabled"
    private const val KEY_HANDS_EXPLAINED = "hands_explained"
    private const val KEY_HANDS_MODE = "hands_mode"
    private const val KEY_FORWARD_SKIP_PREVIEW = "forward_skip_preview"
    private const val KEY_FORWARD_WAKE = "forward_wake"
  }
}

/** How «manos» confirms: every step, or only steps that are not low risk (at most six in a row). */
enum class HandsMode { CONFIRM_EACH, CONTINUE_LOW_RISK }
