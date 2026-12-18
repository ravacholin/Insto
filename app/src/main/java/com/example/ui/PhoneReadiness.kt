package com.example.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.phone.internetValidated
import com.example.speech.GroqSettingsActivity
import com.example.ui.UserCapabilityCatalog.Requirement

/**
 * What this phone is missing for the catalog, the live examples and the error fixes (1.44.0). Reads permissions and
 * services only: no network call, nothing written. The destinations are the same the Inicio's ReadinessCard and Ajustes
 * use, so every «Activar» leads to one place.
 */
internal object PhoneReadiness {
  fun missing(context: Context): Set<Requirement> {
    val app = context.applicationContext
    return Requirement.entries.filterNot { met(app, it) }.toSet()
  }

  fun met(context: Context, requirement: Requirement): Boolean = runCatching {
    when (requirement) {
      Requirement.CALENDAR -> granted(context, Manifest.permission.READ_CALENDAR)
      Requirement.CONTACTS -> granted(context, Manifest.permission.READ_CONTACTS)
      Requirement.LOCATION -> granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
        granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)
      Requirement.ACCESSIBILITY -> com.example.assist.PingAutoSendAccessibilityService.isEnabled(context)
      Requirement.NOTIFICATION_ACCESS -> notificationAccess(context)
      Requirement.AI_KEY -> com.example.phone.GeminiSettings(context).hasUsableKey() ||
        com.example.speech.GroqKeyStore(context).readValue() != null
      Requirement.NETWORK -> context.internetValidated()
      Requirement.OMNIREMOTE -> installed(context, com.example.phone.OmniremoteBinding.PACKAGE)
    }
  }.getOrDefault(true)

  /** Whether [fix] is met now; false for the fixes that cannot be checked from here ([PanelFix.Retry]). */
  fun met(context: Context, fix: PanelFix): Boolean = runCatching {
    when (fix) {
      is PanelFix.Permission -> granted(context, fix.permission)
      PanelFix.Accessibility -> com.example.assist.PingAutoSendAccessibilityService.isEnabled(context)
      PanelFix.NotificationAccess -> notificationAccess(context)
      PanelFix.DndAccess -> context.getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted
      PanelFix.WriteSettings -> Settings.System.canWrite(context)
      is PanelFix.ProviderKey -> when (fix.provider) {
        PanelFix.Provider.GROQ -> com.example.speech.GroqKeyStore(context).readValue() != null
        PanelFix.Provider.GEMINI -> com.example.phone.GeminiSettings(context).hasUsableKey()
      }
      PanelFix.LocationAlways ->
        granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
      PanelFix.Network -> context.internetValidated()
      // Ajustes of Insto: coming back is the sign; the request itself says whether it is enough now.
      is PanelFix.OpenSettings -> true
      PanelFix.Retry -> true
    }
  }.getOrDefault(false)

  fun notificationAccess(context: Context) =
    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

  private fun installed(context: Context, packageName: String) = try {
    context.packageManager.getPackageInfo(packageName, 0).packageName == packageName
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

  /** The permission to ask in place for [requirement], or null when it is a screen of Android or of Insto. */
  fun permission(requirement: Requirement): String? = when (requirement) {
    Requirement.CALENDAR -> Manifest.permission.READ_CALENDAR
    Requirement.CONTACTS -> Manifest.permission.READ_CONTACTS
    Requirement.LOCATION -> Manifest.permission.ACCESS_FINE_LOCATION
    else -> null
  }

  /** The fix that meets [requirement]; null for the network (nothing to open). */
  fun fixFor(requirement: Requirement): PanelFix? = when (requirement) {
    Requirement.CALENDAR -> PanelFix.Permission(PanelErrors.CALENDAR, "calendario")
    Requirement.CONTACTS -> PanelFix.Permission(PanelErrors.CONTACTS, "contactos")
    Requirement.LOCATION -> PanelFix.Permission(PanelErrors.LOCATION, "ubicación")
    Requirement.ACCESSIBILITY -> PanelFix.Accessibility
    Requirement.NOTIFICATION_ACCESS -> PanelFix.NotificationAccess
    Requirement.AI_KEY -> PanelFix.ProviderKey(PanelFix.Provider.GROQ)
    Requirement.NETWORK, Requirement.OMNIREMOTE -> null
  }

  /**
   * Opens the screen that applies [fix] (never a permission: those are asked in place by the caller). False when
   * there is no screen for it.
   */
  fun open(context: Context, fix: PanelFix): Boolean = runCatching {
    when (fix) {
      PanelFix.Accessibility -> AccessibilitySetup.open(context)
      PanelFix.NotificationAccess -> context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
      PanelFix.DndAccess -> context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
      PanelFix.WriteSettings -> context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
        Uri.fromParts("package", context.packageName, null)))
      is PanelFix.ProviderKey -> context.startActivity(Intent(context, GroqSettingsActivity::class.java)
        .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, if (fix.provider == PanelFix.Provider.GEMINI)
          GroqSettingsActivity.PROVIDER_GEMINI else GroqSettingsActivity.PROVIDER_GROQ))
      PanelFix.LocationAlways, is PanelFix.Permission -> appDetails(context)
      is PanelFix.OpenSettings -> if (fix.key == "phrases") context.startActivity(Intent(context, GroqSettingsActivity::class.java)
          .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.SECTION_PHRASES))
        else context.startActivity(Intent(context, MainActivity::class.java)
          .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true).putExtra(MainActivity.EXTRA_SETTINGS_TARGET, fix.key)
          .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
      PanelFix.Network, PanelFix.Retry -> return false
    }
    true
  }.getOrDefault(false)

  /** Android's page for Insto, where a permission denied for good is given by hand. */
  fun appDetails(context: Context) {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
  }
}
