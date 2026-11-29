package com.example.context

import android.content.Context

/**
 * «Mirar la pantalla al abrir Insto» (on by default) and «Apps que Insto no mira» (empty by default). Only these
 * choices are stored; what was on screen never is.
 */
class ScreenContextSettings(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

  fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)
  fun setEnabled(value: Boolean) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

  fun excludedPackages(): Set<String> = prefs.getStringSet(KEY_EXCLUDED, emptySet()).orEmpty().toSet()
  fun setExcludedPackages(packages: Set<String>) {
    prefs.edit().putStringSet(KEY_EXCLUDED, packages.map(String::trim).filter(String::isNotEmpty).toSet()).apply()
  }

  companion object {
    const val FILE = "screen_context"
    private const val KEY_ENABLED = "look_on_open"
    private const val KEY_EXCLUDED = "excluded_packages"
  }
}
