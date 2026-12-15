package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.emptyLearnedPhrasesForTest
import com.example.phone.DecisionClassifier
import com.example.phone.HybridPhoneRouter
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Fase 3: the panel's local extras moved from [MainViewModel.routeTurn] to [com.example.ui.PanelLocalExtras]. Through
 * the ViewModel, a phrase of an extra is still answered on the phone, without asking the classifier.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelLocalExtrasFlowTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val transport = RecordingAgentTransport()
  private var restoreTransport: () -> Unit = {}

  @Before fun install() { restoreTransport = transport.install() }
  @After fun restore() { restoreTransport() }

  @Test fun theCatalogAndInstosSettingsAnswerOnThePhoneWithoutTheClassifier() = runTest {
    setMainForTest(StandardTestDispatcher(testScheduler))
    var classified = 0
    val vm = MainViewModel(app, learnedPhrases = emptyLearnedPhrasesForTest(),
      hybridRouter = HybridPhoneRouter({ true }, DecisionClassifier { classified++; awaitCancellation() }))
    try {
      vm.updateFloatingText("¿Qué podés hacer?"); vm.sendFloatingText { fail("A local answer is not sent") }; runCurrent()
      assertNotNull(vm.floatingAssistant.value.openCatalog)
      assertEquals(0, classified)

      vm.dismissFloatingAssistant(); runCurrent()
      vm.updateFloatingText("Configurá los lugares"); vm.sendFloatingText { fail("A local answer is not sent") }; runCurrent()
      assertNotNull(vm.floatingAssistant.value.openSettings)
      assertEquals(0, classified)
    } finally { vm.dismissFloatingAssistant(); resetMainForTest() }
  }
}
