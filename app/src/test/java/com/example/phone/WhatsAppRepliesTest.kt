package com.example.phone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppRepliesTest {
  private var now = 1_000_000L
  private val store = WhatsAppReplyStore({ now })
  private val sent = mutableListOf<String>()
  private val handle = ReplyHandle { text -> sent += text; true }

  @After fun tearDown() { WhatsAppReplySettings.set(null) }

  /** The double of a posted notification: the store only ever sees these fields; there is no message text to give it. */
  private fun posted(title: String?, conversation: String = "c-$title", group: Boolean = false, summary: Boolean = false,
    packageName: String = "com.whatsapp", reply: ReplyHandle? = handle) =
    ReplyNotification(packageName, conversation, title, group, summary, reply)

  @Test fun theParserReadsWhoAndWhat() {
    assertEquals(WhatsAppReplyParser.Request("Juan", "Sí, que llego a las 8"), WhatsAppReplyParser.parse("Respondele a Juan que sí, que llego a las 8"))
    assertEquals(WhatsAppReplyParser.Request("Juan", "Sí"), WhatsAppReplyParser.parse("respondele a Juan que sí"))
    assertEquals(WhatsAppReplyParser.Request("mamá", null), WhatsAppReplyParser.parse("Contestale a mamá"))
    assertEquals(WhatsAppReplyParser.Request("Juan", "Llego tarde"), WhatsAppReplyParser.parse("decile a Juan que llego tarde"))
    assertNull(WhatsAppReplyParser.parse("¿le respondo a Juan?"))
    assertNull(WhatsAppReplyParser.parse("mandale un mensaje a Juan"))
  }

  @Test fun withTheSwitchOffDecileStaysTheUsualWhatsAppSend() {
    WhatsAppReplySettings.set(false)
    assertFalse(WhatsAppReplySettings.enabledNow)
    val text = "decile a Juan que llego tarde"
    assertNull("off, the reply parser does not read it", WhatsAppReplyParser.route(text, WhatsAppReplySettings.enabledNow))
    // Today's path: never a direct reply, whatever reads it next.
    val local = (PhoneCommandParser().parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
    assertTrue(local == null || local.action == PlatformAction.MESSAGE_SEND)
    WhatsAppReplySettings.set(true)
    assertEquals(WhatsAppReplyParser.Request("Juan", "Llego tarde"), WhatsAppReplyParser.route(text, WhatsAppReplySettings.enabledNow))
  }

  @Test fun withTheSwitchOffNothingIsKept() {
    assertFalse(store.capture(posted("Juan"), enabled = false))
    assertEquals(0, store.size())
  }

  @Test fun onlyTitlesOfWhatsAppConversationsWithAReplyActionAreKept() {
    assertTrue(store.capture(posted("Juan Pérez"), enabled = true))
    assertTrue(store.capture(posted("Ana", packageName = "com.whatsapp.w4b"), enabled = true))
    assertFalse("another app", store.capture(posted("Laura", packageName = "com.example.chat"), enabled = true))
    assertFalse("a group summary", store.capture(posted("3 mensajes", summary = true), enabled = true))
    assertFalse("no reply action", store.capture(posted("Pedro", reply = null), enabled = true))
    assertFalse("no title", store.capture(posted(null), enabled = true))
    assertEquals(listOf("Juan Pérez", "Ana"), store.titles())
    // The entry holds a title, a flag, a time and the reply action: no field for a message's text exists.
    assertEquals(setOf("recipient", "notificationKey", "reply", "at"),
      WhatsAppReplyStore.Entry::class.java.declaredFields.map { it.name }.filterNot { it.startsWith("$") }.toSet())
  }

  @Test fun entriesExpireAfterSixHoursAndAreAtMostTwenty() {
    store.capture(posted("Juan"), enabled = true)
    now += WhatsAppReplyStore.TTL_MILLIS - 1
    assertTrue(store.find("Juan") != null)
    now += 1
    assertNull(store.find("Juan"))
    for (i in 1..25) store.capture(posted("Persona $i"), enabled = true)
    assertEquals(WhatsAppReplyStore.MAX_ENTRIES, store.size())
    assertNull("the oldest went first", store.find("Persona 5"))
    assertTrue(store.find("Persona 25") != null)
    store.removed("c-Persona 25")
    assertNull(store.find("Persona 25"))
  }

  @Test fun groupsOnlyByTheirExactNameAndPeopleByNameNicknameOrFirstName() {
    store.capture(posted("Familia", group = true), enabled = true)
    store.capture(posted("Juan Pérez"), enabled = true)
    store.capture(posted("Mamá"), enabled = true)
    assertEquals("Familia", store.find("familia")?.title)
    assertNull("a group is never reached through a nickname", store.find("los míos", listOf("Familia")))
    assertEquals("Juan Pérez", store.find("Juan")?.title)
    assertEquals("Mamá", store.find("la vieja", listOf("Mamá"))?.title)
    store.capture(posted("Juan Gómez"), enabled = true)
    assertNull("two Juanes: the usual send chooses", store.find("Juan"))
  }

  @Test fun theDirectReplyIsUsedWithALiveNotificationAndWhatsAppOtherwise() {
    val command = PhoneCommand.Platform(PlatformAction.MESSAGE_REPLY, "Juan", content = "Sí, llego a las 8")
    assertNull("no notification: the usual send", WhatsAppReplyExecution.prepare(command, store.find("Juan")))
    assertEquals(PlatformAction.MESSAGE_SEND, WhatsAppReplyExecution.fallback(command).action)
    assertEquals("Sí, llego a las 8", WhatsAppReplyExecution.fallback(command).content)

    store.capture(posted("Juan"), enabled = true)
    val prepared = WhatsAppReplyExecution.prepare(command, store.find("Juan"))!!
    assertEquals(command, prepared.confirmation)
    assertTrue(prepared.message.startsWith(WhatsAppReplyExecution.DIRECT))
    val result = WhatsAppReplyExecution.send(command, store.find("Juan"))
    assertEquals(PhoneActionOutcome.HANDOFF, result.outcome)
    assertEquals(listOf("Sí, llego a las 8"), sent)
    assertTrue(ConfirmHoldPolicy.requiresHold(command))
  }

  @Test fun aFailedSendOrAVanishedNotificationIsUncertainAndNeverRetried() {
    val command = PhoneCommand.Platform(PlatformAction.MESSAGE_REPLY, "Juan", content = "Sí")
    var attempts = 0
    store.capture(posted("Juan", reply = ReplyHandle { attempts++; false }), enabled = true)
    val failed = WhatsAppReplyExecution.send(command, store.find("Juan"))
    assertEquals(PhoneActionOutcome.UNCERTAIN, failed.outcome)
    assertEquals(1, attempts)
    // 1.80.0: a vanished notification is certainly not sent, not uncertain.
    val gone = WhatsAppReplyExecution.send(command, null) { _, _ -> error("nothing to send through") }
    assertEquals(PhoneActionOutcome.REJECTED, gone.outcome)
    val recovery = WhatsAppReplyExecution.recovery(command, failed) as InfoAction.Run
    assertEquals("Mandar por WhatsApp", recovery.label)
    assertEquals(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Juan", content = "Sí"), recovery.command)
    assertNull(WhatsAppReplyExecution.recovery(command, failed.copy(outcome = PhoneActionOutcome.HANDOFF)))
    assertEquals("Mandar por WhatsApp", (WhatsAppReplyExecution.recovery(command, gone) as InfoAction.Run).label)
  }

  @Test fun theReplyCommandIsValidatedLikeAMessage() {
    val command = PhoneCommand.Platform(PlatformAction.MESSAGE_REPLY, "Juan", content = "Sí")
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    assertTrue(runCatching { PhoneCommandCodec.decode(PhoneCommandCodec.encode(command.copy(content = null))) }.isFailure)
  }
}
