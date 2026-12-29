package com.example

import android.app.Application
import android.content.ClipData
import android.content.ComponentName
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
import com.example.ui.AssistantSession
import com.example.ui.DictationHandoff
import com.example.ui.MainViewModel
import com.example.ui.PillHandoffToken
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

  @Test fun thePanelIsReachedFromOtherAppsOnlyThroughItsTextAndShareAliases() {
    val panel = app.packageManager.getActivityInfo(ComponentName(app, AssistActivity::class.java), 0)
    assertFalse(panel.exported)
    val select = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(app.packageName)
    val target = app.packageManager.queryIntentActivities(select, PackageManager.MATCH_DEFAULT_ONLY).single()
    assertEquals(PROCESS_TEXT_ALIAS, target.activityInfo.name)
    assertTrue(target.activityInfo.exported)
    assertEquals(AssistActivity::class.java.name, target.activityInfo.targetActivity)
    assertEquals(app.getString(R.string.app_name), target.loadLabel(app.packageManager).toString())
  }

  @Test fun anInternalOrderThroughAnAliasOpensNothing() {
    for (order in internalOrders()) {
      val controller = Robolectric.buildActivity(AssistActivity::class.java, order.setClassName(app, PROCESS_TEXT_ALIAS)).create()
      try {
        assertTrue("$order", controller.get().isFinishing)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
        scheduler.runCurrent()
        assertEquals(0, transport.requests)
        assertTrue(transport.preparedChats.isEmpty())
        assertNoLocalLaunch()
      } finally { controller.destroy() }
    }
  }

  @Test fun anInternalOrderHiddenInASelectionLeavesOnlyTheText() {
    val selection = Intent(Intent.ACTION_PROCESS_TEXT).setClassName(app, PROCESS_TEXT_ALIAS).setType("text/plain")
      .putExtra(Intent.EXTRA_PROCESS_TEXT, "Un texto").withInternalExtras()
    val controller = Robolectric.buildActivity(AssistActivity::class.java, selection).create()
    val vm = AssistantSession.of(controller.get())!!.viewModel()
    try {
      assertFalse(controller.get().isFinishing)
      assertEquals("Un texto", vm.floatingAssistant.value.sourceContext?.text)
      assertEquals("", vm.floatingAssistant.value.text)
      assertInternalExtrasGone(controller.get().intent)
      // Later, to the panel already open: an order changes nothing, a selection replaces the text.
      for (order in internalOrders()) controller.newIntent(order.setClassName(app, PROCESS_TEXT_ALIAS))
      controller.newIntent(Intent(selection).putExtra(Intent.EXTRA_PROCESS_TEXT, "Otro texto"))
      scheduler.runCurrent()
      assertEquals("Otro texto", vm.floatingAssistant.value.sourceContext?.text)
      assertEquals("", vm.floatingAssistant.value.text)
      assertInternalExtrasGone(controller.get().intent)
      assertEquals(0, transport.requests)
      assertNull(shadowOf(controller.get()).nextStartedActivity)
    } finally { vm.dismissFloatingAssistant(); controller.destroy() }
  }

  @Test fun inicioTakesThePillsOrderOnlyWithItsToken() {
    fun fromPill(token: String?) = Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_FROM_PILL, true)
      .putExtra(MainActivity.EXTRA_DICTATION, DictationHandoff.Order.START.name).putExtra(MainActivity.EXTRA_HANDOFF_TOKEN, token)
    PillHandoffToken.drop()
    val controller = Robolectric.buildActivity(MainActivity::class.java, fromPill("inventado")).create()
    val vm = AssistantSession.of(controller.get())!!.viewModel()
    try {
      assertNull(vm.dictationHandoff.value)
      val token = PillHandoffToken.issue()
      controller.newIntent(fromPill(null))
      controller.newIntent(fromPill("inventado"))
      assertNull(vm.dictationHandoff.value)
      controller.newIntent(fromPill(token))
      assertEquals(DictationHandoff.Order.START, vm.dictationHandoff.value)
      vm.dictationHandoffFailed()
      // The same token never works twice.
      controller.newIntent(fromPill(token))
      assertNull(vm.dictationHandoff.value)
    } finally { vm.dismissFloatingAssistant(); controller.destroy() }
  }

  private fun internalOrders() = listOf(
    Intent(AssistActivity.ACTION_PROACTIVE_SCENE).putExtra(com.example.phone.ProactiveScheduler.EXTRA_SCENE, "noche"),
    Intent(AssistActivity.ACTION_PROACTIVE_FORECAST),
    Intent(AssistActivity.ACTION_NOWCAST_RAIN),
    Intent(AssistActivity.ACTION_OPEN_CHAT),
    Intent(com.example.phone.PendingRequestNotice.ACTION_RUN).putExtra(com.example.phone.PendingRequestNotice.EXTRA_ID, "x"),
    Intent().withInternalExtras(),
  )

  private fun Intent.withInternalExtras() = putExtra(AssistActivity.EXTRA_NOW_ACTION, "TIMER")
    .putExtra(AssistActivity.EXTRA_PREFILL_TEXT, "abrí Spotify").putExtra(AssistActivity.EXTRA_FROM_HOME, true)
    .putExtra(AssistActivity.EXTRA_RECENT_ACTIONS, true).putExtra(AssistActivity.EXTRA_SCREEN_INVOCATION, "x")

  private fun assertInternalExtrasGone(intent: Intent) = assertTrue("${intent.extras?.keySet()}",
    intent.extras?.keySet().orEmpty().all { it == Intent.EXTRA_PROCESS_TEXT })

  private fun assertNoLocalLaunch() {
    assertNull(shadowOf(app).nextStartedActivity)
    assertFalse(AutoSendCoordinator.isArmedFor("com.whatsapp"))
  }

  private companion object { const val PROCESS_TEXT_ALIAS = "com.example.assist.ProcessTextAlias" }
}
