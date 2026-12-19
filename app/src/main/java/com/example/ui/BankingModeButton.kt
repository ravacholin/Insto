package com.example.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.banking.BankingButton
import com.example.banking.BankingModeAndroid
import com.example.banking.BankingModeManager
import com.example.banking.BankingModeText
import com.example.ui.theme.IconButton
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.InstoGlyphs
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Modo bancario's money key, the same in the pill's header and in Insto Main's masthead: both draw
 * [BankingModeManager.state] of the one manager of the process and send their taps to it. The state is checked
 * against Android each time the screen resumes and whenever Android's list of enabled services changes, so the key
 * always says what the service really is. [quiet] is the ink of its neighbours; a pause turns it to Carbon's signal.
 */
@Composable
fun BankingModeButton(
  quiet: Color,
  testTag: String,
  modifier: Modifier = Modifier,
  manager: BankingModeManager = BankingModeAndroid.manager(LocalContext.current),
  openSettings: () -> Boolean = rememberOpenAccessibility(),
) {
  val context = LocalContext.current
  val snapshot by manager.state.collectAsStateWithLifecycle()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(manager, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { withContext(Dispatchers.IO) { manager.refresh() } }
  }
  DisposableEffect(manager) {
    val resolver = context.contentResolver
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        com.example.BackgroundScope.submit(com.example.WorkPriority.IMMEDIATE, "banking-mode-refresh") { manager.refresh() }
      }
    }
    runCatching {
      resolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
    }
    onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
  }
  val button = snapshot.button
  val target = when (button) {
    BankingButton.AVAILABLE -> quiet
    BankingButton.SERVICE_OFF, BankingButton.NOT_CONNECTED -> InstoCarbon.Content.disabled
    BankingButton.DEACTIVATING, BankingButton.PAUSED, BankingButton.EXPIRED, BankingButton.REACTIVATING,
    BankingButton.ERROR, BankingButton.AUTO, BankingButton.AUTO_ENDED -> InstoCarbon.Content.signal
  }
  val reduced = rememberReducedMotion()
  val tint by animateColorAsState(target, if (reduced) snap() else tween(InstoMotion.SHORT_MS, easing = InstoMotion.Emphasized),
    label = "banking_tint")
  IconButton(
    onClick = {
      val result = manager.tap()
      if (result.openSettings) openSettings()
      result.message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
    },
    enabled = button != BankingButton.DEACTIVATING,
    modifier = modifier.testTag(testTag),
  ) {
    // An automatic pause wears a dot in the glyph's corner: same key, same colour, told apart from the manual one.
    val auto = snapshot.record?.trigger == com.example.banking.BankingTrigger.AUTO
    androidx.compose.foundation.layout.Box {
      InstoGlyphs.Money(BankingModeText.description(button), tint = tint)
      if (auto) androidx.compose.foundation.Canvas(
        Modifier.align(androidx.compose.ui.Alignment.TopEnd).size(InstoGlyphs.Grid / 4)
          .testTag("${testTag}_auto"),
      ) { drawCircle(tint) }
    }
  }
}

/** Android's page for «Insto · accesibilidad», the one every screen uses ([AccessibilitySetup]). */
@Composable
private fun rememberOpenAccessibility(): () -> Boolean {
  val context = LocalContext.current
  return { AccessibilitySetup.open(context) }
}
