package com.example.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.AssistSurfaceHost
import com.example.ui.MainViewModel
import com.example.ui.theme.PingAssistTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h760dp")
class InicioNavigationTest {
  @get:Rule val compose = createComposeRule()

  @Test fun tabsRetainSelectionSemanticsAndKeepTheComposerReachableAtLargerText() {
    val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
    val destination = mutableStateOf<InicioTab?>(null)
    try {
      compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.3f)) {
          PingAssistTheme {
            InicioScreen(viewModel = vm,
              host = remember { AssistSurfaceHost({}, {}, {}, {}, {}, {}, {}) },
              ownerId = "test", hasMic = remember { mutableStateOf(true) }, autoSendEnabled = false,
              motion = remember { PanelMotion(expanded = 1f) }, simpleMode = false, canCollapse = false,
              onCollapse = {}, onOpenSettings = {}, resumed = 1, tabRequest = destination)
          }
        }
      }
      compose.runOnIdle { vm.openRecentActions() }
      compose.waitUntil(timeoutMillis = 5_000) { vm.floatingAssistant.value.recent != null }
      compose.onNodeWithTag("overlay_recent_close").assertDoesNotExist()
      compose.onNodeWithTag("inicio_tab_inicio").assertIsSelected().assertHeightIsAtLeast(48.dp)
        .assert(hasText("Hoy"))
      compose.onNodeWithTag("inicio_clock", useUnmergedTree = true).assertExists()
        .assert(hasContentDescription("Insto, son las ", substring = true))
      compose.onNodeWithTag("inicio_tab_notas").performClick()
      compose.onNodeWithTag("inicio_tab_notas").assertIsSelected().assertHeightIsAtLeast(48.dp)
      compose.onNodeWithTag("overlay_text_input").assertIsDisplayed()
      // 1.64.0: with nothing saved, Rutinas says so once; no «ESCENAS» heading and no how-to (that is in Aprender).
      compose.runOnIdle { destination.value = InicioTab.RUTINAS }
      compose.onNodeWithTag("inicio_tab_rutinas").assertIsSelected()
      compose.waitUntil(timeoutMillis = 5_000) {
        compose.onAllNodesWithText("Todavía no hay rutinas ni escenas.").fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithText("ESCENAS").assertDoesNotExist()
      compose.onNodeWithText("Hacé algunas cosas", substring = true).assertDoesNotExist()
      compose.runOnIdle { destination.value = InicioTab.APRENDER }
      compose.onNodeWithTag("inicio_tab_aprender").assertIsSelected()
      compose.onNodeWithTag("overlay_text_input").assertIsDisplayed()
    } finally {
      compose.runOnIdle { vm.dismissFloatingAssistant() }
    }
  }
}
