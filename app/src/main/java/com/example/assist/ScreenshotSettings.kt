package com.example.assist

import android.content.Context

internal class ScreenshotSettings(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

  fun enabled(): Boolean = prefs.getBoolean("capture_on_open",
    prefs.getBoolean("look_on_open", true) && prefs.getString("image_mode", null) != "NEVER")

  fun setEnabled(value: Boolean) {
    prefs.edit().putBoolean("capture_on_open", value).apply()
  }

  fun excludedPackages(): Set<String> = prefs.getStringSet("excluded_packages", emptySet()).orEmpty().toSet()

  fun setExcludedPackages(packages: Set<String>) {
    prefs.edit().putStringSet("excluded_packages", packages).apply()
  }

  fun migrate() {
    val legacy = prefs.all.keys - setOf("capture_on_open", "excluded_packages")
    if (legacy.isEmpty()) return
    val edit = prefs.edit().putBoolean("capture_on_open", enabled())
    legacy.forEach { edit.remove(it) }
    edit.apply()
  }

  companion object {
    // Keep device-local exclusions and a previous "never capture" decision on upgrade.
    const val FILE = "screen_context"
  }
}
