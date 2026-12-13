package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.80.0: the store rebuilt from the notifications still shown, and kept right by posts and removals in any order. */
class WhatsAppReplyReconcileTest {
  private var now = 50_000_000L
  private val store = WhatsAppReplyStore({ now })
  private val handle = ReplyHandle { true }

  private fun shown(title: String?, conversation: String = "c-$title", key: String = "k-$conversation",
    postedAt: Long? = now, summary: Boolean = false, reply: ReplyHandle? = handle, packageName: String = "com.whatsapp") =
    ReplyNotification(packageName, conversation, title, false, summary, reply, 0, key, postedAt)

  @Test fun aRestartRebuildsTheConversationsStillShown() {
    assertTrue(store.needsReconcile())
    val kept = store.reconcile(listOf(shown("Juan"), shown("Ana"), shown("3 mensajes", summary = true),
      shown("Laura", packageName = "com.example.chat")), enabled = true)
    assertEquals(2, kept)
    assertFalse(store.needsReconcile())
    assertEquals("Juan", store.find("Juan")?.title)
    assertEquals(now, store.status().lastReconciledAt)
  }

  @Test fun aRebuildDoesNotRenewAnOldNotification() {
    val posted = now - WhatsAppReplyStore.TTL_MILLIS + 1_000
    store.reconcile(listOf(shown("Juan", postedAt = posted)), enabled = true)
    assertEquals(posted, store.find("Juan")?.at)
    now += 1_000
    assertNull("it ends six hours after it was posted, not after the rebuild", store.find("Juan"))
    store.reconcile(listOf(shown("Ana", postedAt = now - WhatsAppReplyStore.TTL_MILLIS)), enabled = true)
    assertEquals(0, store.size())
  }

  @Test fun whatIsNoLongerShownGoesOnTheNextRebuild() {
    store.capture(shown("Juan"), enabled = true)
    store.capture(shown("Ana"), enabled = true)
    store.reconcile(listOf(shown("Ana")), enabled = true)
    assertNull(store.find("Juan"))
    assertEquals("Ana", store.find("Ana")?.title)
  }

  @Test fun aLateRemovalOfAnOlderNotificationKeepsTheNewerOne() {
    store.capture(shown("Juan", key = "old", postedAt = now - 10), enabled = true)
    store.capture(shown("Juan", key = "new", postedAt = now), enabled = true)
    store.removed("com.whatsapp", 0, "c-Juan", "old")
    assertEquals("new", store.find("Juan")?.notificationKey)
    store.removed("com.whatsapp", 0, "c-Juan", "new")
    assertNull(store.find("Juan"))
  }

  @Test fun anOlderNotificationPostedLateDoesNotReplaceTheNewerOne() {
    store.capture(shown("Juan", key = "new", postedAt = now), enabled = true)
    assertFalse(store.capture(shown("Juan", key = "old", postedAt = now - 5_000), enabled = true))
    assertEquals("new", store.find("Juan")?.notificationKey)
  }

  @Test fun aConversationThatLosesItsReplyActionGoes() {
    store.capture(shown("Juan", key = "k"), enabled = true)
    assertFalse(store.capture(shown("Juan", key = "k", reply = null), enabled = true))
    assertNull(store.find("Juan"))
  }

  @Test fun aDisconnectionOrTheSwitchOffEmptiesTheStore() {
    store.reconcile(listOf(shown("Juan")), enabled = true)
    store.disconnected()
    assertEquals(0, store.size())
    assertTrue(store.needsReconcile())
    assertFalse(store.status().connected)
    store.connected()
    store.reconcile(listOf(shown("Juan")), enabled = true)
    assertEquals(1, store.size())
    store.reconcile(listOf(shown("Juan")), enabled = false)
    assertEquals(0, store.size())
  }

  @Test fun theHealthSummaryCountsWithoutNamingAnyChat() {
    assertEquals(WhatsAppReplyHealth.Reason.OFF, WhatsAppReplyHealth.unavailable(false, store.status()))
    assertEquals(WhatsAppReplyHealth.Reason.DISCONNECTED, WhatsAppReplyHealth.unavailable(true, store.status()))
    store.connected()
    assertEquals(WhatsAppReplyHealth.Reason.NOT_SYNCED, WhatsAppReplyHealth.unavailable(true, store.status()))
    store.reconcile(listOf(shown("Juan Pérez"), shown("Familia Gómez")), enabled = true)
    now += 3 * 60_000
    val summary = WhatsAppReplyHealth.summary(true, store.status(), now)
    assertEquals("Responder WhatsApp: servicio conectado · 2 conversaciones disponibles · última revisión hace 3 min · " +
      "respuesta directa disponible.", summary)
    assertFalse(summary.contains("Juan") || summary.contains("Familia"))
    assertEquals(HealthCode.VERIFIED, WhatsAppReplyHealth.code(true, store.status()))
  }

  @Test fun questionMarksBelongToTheAnswerAndAreKept() {
    assertEquals(WhatsAppReplyParser.Request("Juan", "¿A qué hora llegás?"),
      WhatsAppReplyParser.parse("Respondele a Juan que ¿a qué hora llegás?"))
    assertEquals(WhatsAppReplyParser.Request("mamá", "Sí, ¿necesitás algo más?"),
      WhatsAppReplyParser.parse("Contestale a mamá que sí, ¿necesitás algo más?"))
    assertEquals(WhatsAppReplyParser.Request("Pedro", "No sé. ¿Vos qué pensás?"),
      WhatsAppReplyParser.parse("Decile a Pedro que no sé. ¿Vos qué pensás?"))
    assertEquals(WhatsAppReplyParser.Request("Juan", "Abrí la puerta"),
      WhatsAppReplyParser.parse("decile a Juan que abrí la puerta"))
    assertNull("a question about the order", WhatsAppReplyParser.parse("¿le respondo a Juan?"))
    assertNull(WhatsAppReplyParser.parse("¿Respondele a Juan?"))
    assertNull(WhatsAppReplyParser.parse("respondele a Juan?"))
  }
}
