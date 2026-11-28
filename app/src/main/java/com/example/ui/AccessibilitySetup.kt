package com.example.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import com.example.assist.PingAutoSendAccessibilityService

/**
 * The one way Insto asks for its Accessibility service: home, Ajustes and the floating panel all call [open], so the
 * person always lands on the same page. Where Android supports it, the page scrolls to and highlights
 * «Insto · accesibilidad»; otherwise it is the plain Accessibility list.
 */
object AccessibilitySetup {
  private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
  private const val EXTRA_SHOW_FRAGMENT_ARGUMENTS = ":settings:show_fragment_args"

  fun intent(context: Context): Intent {
    val component = ComponentName(context, PingAutoSendAccessibilityService::class.java).flattenToString()
    return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      putExtra(EXTRA_FRAGMENT_ARG_KEY, component)
      putExtra(EXTRA_SHOW_FRAGMENT_ARGUMENTS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, component) })
    }
  }

  /** True when Android opened the page. */
  fun open(context: Context): Boolean = runCatching { context.startActivity(intent(context)); true }
    .recoverCatching {
      context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    }.getOrDefault(false)
}
