package com.example

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.assist.AssistActivity
import com.example.assist.AutoSendCoordinator
import com.example.assist.ShareToInstinctActivity
import com.example.testsupport.RecordingAgentTransport
import com.example.testsupport.resetMainForTest
import com.example.testsupport.setMainForTest
import com.example.ui.MainViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InstinctEntryPointsTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()
  private val scheduler = TestCoroutineScheduler()
  private val dispatcher = StandardTestDispatcher(scheduler)
  private val transport = RecordingAgentTransport().apply { canOpenChat = true }
  private var restoreTransport: () -> Unit = {}

  @Before fun setUp() {
    AutoSendCoordinator.disarm()
    setMainForTest(dispatcher)
    restoreTransport = transport.install()
  }

  @After fun tearDown() {
    resetMainForTest()
    restoreTransport()
    AutoSendCoordinator.disarm()
  }

  @Test fun blankFloatingIconOpensTheAgentChatWithoutSending() {
    val vm = MainViewModel(app, audioDispatcher = dispatcher)
    try {
      var opened = 0
      vm.openFloatingInstinct { opened++ }
      assertEquals(1, opened)
      assertEquals(listOf<String?>(null), transport.preparedChats)
      assertEquals(0, transport.requests)
      assertNoLocalLaunch()
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun floatingIconSendsTheLiteralDraftEvenWhenItLooksLikeAPhoneCommand() {
    val vm = MainViewModel(app, audioDispatcher = dispatcher)
    val text = "Abrí Spotify, por favor 🎵"
    try {
      var sent = 0
      vm.updateFloatingText(text)
      vm.openFloatingInstinct { sent++ }
      scheduler.runCurrent()
      assertEquals(1, sent)
      assertEquals(listOf(text), transport.texts)
      assertEquals(1, transport.requests)
      assertTrue(transport.preparedChats.isEmpty())
      assertNoLocalLaunch()
    } finally { vm.dismissFloatingAssistant() }
  }

  @Test fun androidSharesResolveToTheAgentAndSupportedContentAlsoOffersUnderstanding() {
    val direct = ShareToInstinctActivity::class.java.name
    val understand = "${AssistActivity::class.java.packageName}.UnderstandShareAlias"
    for (mimeType in listOf("text/plain", "image/jpeg", "application/pdf")) {
      val share = Intent(Intent.ACTION_SEND).setType(mimeType).setPackage(app.packageName)
      val targets = app.packageManager.queryIntentActivities(share, PackageManager.MATCH_DEFAULT_ONLY)
      val expected = if (mimeType == "application/pdf") setOf(direct) else setOf(direct, understand)
      assertEquals(mimeType, expected, targets.map { it.activityInfo.name }.toSet())
      assertEquals(app.getString(R.string.share_to_agent_label),
        targets.single { it.activityInfo.name == direct }.loadLabel(app.packageManager).toString())
      targets.find { it.activityInfo.name == understand }?.let {
        assertEquals(AssistActivity::class.java.name, it.activityInfo.targetActivity)
        assertEquals(app.getString(R.string.understand_share_label), it.loadLabel(app.packageManager).toString())
      }
    }
  }

  @Test fun sharedLinkIsDeliveredOnceAsTextWithoutItsPreviewThumbnail() {
    val link = "https://example.com/nota?lang=es&ref=Insto"
    val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link).apply {
      clipData = ClipData.newRawUri("Link preview", Uri.parse("content://example/thumbnail.jpg"))
    }
    val controller = Robolectric.buildActivity(ShareToInstinctActivity::class.java, share).setup()
    try {
      scheduler.runCurrent()
      assertTrue(controller.get().isFinishing)
      assertEquals(listOf(link), transport.texts)
      assertEquals(1, transport.requests)
      assertTrue(transport.preparedChats.isEmpty())
      assertNull(shadowOf(controller.get()).nextStartedActivity)
      assertNoLocalLaunch()
    } finally { controller.pause().stop().destroy() }
  }

  private fun assertNoLocalLaunch() {
    assertNull(shadowOf(app).nextStartedActivity)
    assertFalse(AutoSendCoordinator.isArmedFor("com.whatsapp"))
  }
}
