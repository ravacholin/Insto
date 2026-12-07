package com.example.ui.theme

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The house touch (1.42.0) replaces Material's ripple: in the theme and inside the panel's nested MaterialTheme. */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InstoTouchTest {
  @get:Rule val composeRule = createComposeRule()

  @Test fun themeProvidesInstoIndicationAndNoRipple() {
    var themed: Indication? = null
    var nested: Indication? = null
    var ripple: RippleConfiguration? = RippleConfiguration()
    composeRule.setContent {
      PingAssistTheme {
        themed = LocalIndication.current
        ripple = LocalRippleConfiguration.current
        MaterialTheme(typography = MaterialTheme.typography) { WithInstoTouch { nested = LocalIndication.current } }
      }
    }
    composeRule.runOnIdle {
      assertTrue(themed is InstoIndication)
      assertTrue(nested is InstoIndication)
      assertNull(ripple)
    }
  }
}
