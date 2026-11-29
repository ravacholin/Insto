package com.example.assist

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36], application = Application::class)
class ScreenCaptureTest {
  @After fun clear() = ScreenCapture.clear()

  @Test fun onlyOneImageIsAcceptedBeforeOpening() {
    val first = image()
    val extra = image()
    val id = ScreenCapture.begin()
    assertTrue(ScreenCapture.complete(id, first))
    assertEquals(id, ScreenCapture.available.value)
    assertFalse(ScreenCapture.complete(id, extra))
    assertTrue(extra.isRecycled)
    assertFalse(first.isRecycled)
  }

  @Test fun aNewInvocationDiscardsTheOldImageAndLateCallbacks() {
    val first = image()
    val old = ScreenCapture.begin()
    ScreenCapture.complete(old, first)
    val current = ScreenCapture.begin()
    assertTrue(first.isRecycled)
    val late = image()
    assertFalse(ScreenCapture.complete(old, late))
    assertTrue(late.isRecycled)
    ScreenCapture.clear(old)
    assertTrue(ScreenCapture.complete(current, image()))
  }

  @Test fun timeoutOpensWithoutAnImageEvenIfTheCallbackArrivesBeforeTheNextMainLoopTurn() {
    val id = ScreenCapture.begin()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(351))
    val late = image()
    assertFalse(ScreenCapture.complete(id, late))
    assertTrue(late.isRecycled)
    assertNull(ScreenCapture.available.value)
  }

  @Test fun unusedCaptureExpiresAndRecyclesItsBitmap() {
    val bitmap = image()
    ScreenCapture.complete(ScreenCapture.begin(), bitmap)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2))
    assertNull(ScreenCapture.available.value)
    assertTrue(bitmap.isRecycled)
  }

  @Test fun disabledCaptureStillOpensTheRegularPanel() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    assertTrue(PingAutoSendAccessibilityService.launchPanel(app, Intent.ACTION_ASSIST, capture = false))
    val intent = shadowOf(app).nextStartedActivity
    assertEquals(AssistActivity::class.java.name, intent.component!!.className)
    assertEquals(Intent.ACTION_ASSIST, intent.action)
    assertNull(ScreenCapture.available.value)
  }

  @Test fun wholeDisplayPolicyRejectsAnExcludedAppAndVisibleSensitiveFields() {
    fun permits(vararg windows: AccessibilityWindowInfo) =
      ScreenCapture.permits(windows.toList(), "own.app", setOf("excluded.app"), transparentLauncher = false) { true }
    assertTrue(permits(window("normal.app")))
    assertFalse(permits(window("normal.app"), window("excluded.app")))
    assertFalse(permits(window("normal.app") {
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }))
    assertFalse(permits(window("normal.app") { isAccessibilityDataSensitive = true }))
    assertFalse(permits(window("own.app")))
  }

  @Test fun bubbleContentChangesDoNotInvalidateTheCapture() {
    val controller = Robolectric.buildService(PingAutoSendAccessibilityService::class.java).create()
    val service = controller.get()
    ReflectionHelpers.setField(service, "checkingScreenshot", "capture-in-progress")
    try {
      service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
        packageName = service.packageName
        contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
      })
      assertEquals(0L, ReflectionHelpers.getField<Long>(service, "captureWindowVersion"))
    } finally {
      controller.destroy()
    }
  }

  @Test fun externalContentAndWindowChangesStillInvalidateTheCapture() {
    val controller = Robolectric.buildService(PingAutoSendAccessibilityService::class.java).create()
    val service = controller.get()
    ReflectionHelpers.setField(service, "checkingScreenshot", "capture-in-progress")
    try {
      service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED).apply {
        packageName = "other.app"
      })
      assertEquals(1L, ReflectionHelpers.getField<Long>(service, "captureWindowVersion"))
      service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
      assertEquals(2L, ReflectionHelpers.getField<Long>(service, "captureWindowVersion"))
    } finally {
      controller.destroy()
    }
  }

  @Test fun preservesThePreviousNeverCaptureChoiceAndAppExclusions() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val prefs = app.getSharedPreferences(ScreenshotSettings.FILE, Application.MODE_PRIVATE)
    prefs.edit().putString("image_mode", "NEVER").putBoolean("hands_enabled", true)
      .putStringSet("excluded_packages", setOf("excluded.app")).commit()
    val settings = ScreenshotSettings(app)
    settings.migrate()
    assertFalse(settings.enabled())
    assertEquals(setOf("excluded.app"), settings.excludedPackages())
    assertEquals(setOf("capture_on_open", "excluded_packages"), prefs.all.keys)
  }

  @Suppress("DEPRECATION")
  private fun window(pkg: String, configure: AccessibilityNodeInfo.() -> Unit = {}): AccessibilityWindowInfo {
    val node = AccessibilityNodeInfo.obtain().apply {
      packageName = pkg
      isVisibleToUser = true
      configure()
    }
    return AccessibilityWindowInfo.obtain().also { window ->
      shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      shadowOf(window).setRoot(node)
    }
  }

  private fun image() = Bitmap.createBitmap(4, 6, Bitmap.Config.ARGB_8888)
}
