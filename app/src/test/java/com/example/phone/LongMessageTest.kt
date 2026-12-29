package com.example.phone

import com.example.assist.AccessibilityUiTree
import com.example.assist.AutoSendGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.113.0: long WhatsApp messages, whole or not at all. */
class LongMessageTest {
  private fun round(action: PlatformAction, chars: Int) =
    PhoneCommandCodec.decode(PhoneCommandCodec.encode(PhoneCommand.Platform(action, "Juan", content = "a".repeat(chars))))

  @Test fun onlyTheTextOfAMessageMayBeLong() {
    for (action in listOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY)) {
      assertEquals(2_001, (round(action, 2_001) as PhoneCommand.Platform).content!!.length)
      assertEquals(20_000, (round(action, 20_000) as PhoneCommand.Platform).content!!.length)
      assertTrue(runCatching { round(action, 20_001) }.isFailure)
    }
    assertTrue(runCatching {
      PhoneCommandCodec.decode(PhoneCommandCodec.encode(PhoneCommand.Platform(PlatformAction.TEXT_SHARE, content = "a".repeat(2_001))))
    }.isFailure)
  }

  @Test fun aLongReplyGoesThroughTheUsualSend() {
    val entry = WhatsAppReplyStore.Entry(ReplyRecipient("com.whatsapp", 0, "c", false, "Juan"), "k", ReplyHandle { true }, 1)
    fun reply(chars: Int) = PhoneCommand.Platform(PlatformAction.MESSAGE_REPLY, "Juan", content = "a".repeat(chars))
    assertNotNull(WhatsAppReplyExecution.prepare(reply(2_000), entry))
    var bound = false
    assertNull(WhatsAppReplyExecution.prepare(reply(2_001), entry) { bound = true })
    assertFalse(bound)
    assertEquals(PlatformAction.MESSAGE_SEND, WhatsAppReplyExecution.fallback(reply(2_001)).action)
  }

  @Test fun aCutMessageIsNoticedAndTheWholeOneIsCompared() {
    val text = "palabra ".repeat(1_000).trim()
    assertTrue(AutoSendGuard.cutText(text, text.take(4_096)))
    assertFalse(AutoSendGuard.cutText(text, text))
    assertFalse(AutoSendGuard.cutText(text, "Mensaje"))
    assertFalse(AutoSendGuard.cutText(text, ""))
    assertTrue(AccessibilityUiTree.limitFor(text) > text.length)
    assertEquals(AccessibilityUiTree.TEXT_LIMIT, AccessibilityUiTree.limitFor("hola"))
  }
}
