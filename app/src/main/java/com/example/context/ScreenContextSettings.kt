package com.example.context

import android.content.Context

/**
 * «Mirar la pantalla al abrir Insto» (on by default), «Apps que Insto no mira» (empty by default) and, since the
 * second phase, the consent to send the screen text to Groq, «Preguntar antes de enviar la pantalla» (off) and
 * «Leer respuestas en voz alta» (on, only for spoken requests). Only these choices are stored; what was on screen,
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

  /** Whether a request about the screen must show the consent dialog before going to Groq. */
  fun needsConsentDialog(): Boolean = !groqConsent() || askBeforeSending()

  companion object {
    const val FILE = "screen_context"
    private const val KEY_GROQ_CONSENT = "groq_consent"
    private const val KEY_ASK_BEFORE = "ask_before_sending"
    private const val KEY_READ_ALOUD = "read_answers_aloud"
    private const val KEY_ENABLED = "look_on_open"
    private const val KEY_EXCLUDED = "excluded_packages"
  }
}
