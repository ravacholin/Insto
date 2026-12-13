package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.80.0: a direct WhatsApp reply goes to the conversation its confirmation showed, or nowhere. Pure JVM: the store,
 * the bindings and the execution with deterministic doubles of the reply action and the clock.
 */
class WhatsAppReplyIdentityTest {
  private var now = 10_000_000L
  private val store = WhatsAppReplyStore({ now })
  private val bindings = WhatsAppReplyBindings({ now })
  private val sent = mutableListOf<Pair<String, String>>()
  private fun handle(tag: String) = ReplyHandle { text -> sent += tag to text; true }

  private fun posted(title: String?, conversation: String = "c-$title", group: Boolean = false, summary: Boolean = false,
    packageName: String = "com.whatsapp", reply: ReplyHandle? = handle(conversation), profile: Int = 0,
    key: String = "k-$packageName-$profile-$conversation", postedAt: Long? = null) =
    ReplyNotification(packageName, conversation, title, group, summary, reply, profile, key, postedAt)

  private val juan = PhoneCommand.Platform(PlatformAction.MESSAGE_REPLY, "Juan", content = "Sí, llego a las 8")

  /** Prepare in [session] as [PlatformActionExecutor] does: match once, bind the confirmation to what was shown. */
  private fun prepare(command: PhoneCommand.Platform = juan, session: Long? = 1L): PhoneActionResult? =
    WhatsAppReplyExecution.prepare(command, store.find(command.argument!!)) { bindings.bind(command, it, session) }

  private fun confirm(command: PhoneCommand.Platform = juan, session: Long? = 1L): PhoneActionResult =
    WhatsAppReplyExecution.confirm(command, bindings.consume(command, session), store::current)

  @Test fun theConfirmedConversationIsTheOneThatReceivesTheReply() {
    store.capture(posted("Juan"), enabled = true)
    assertTrue(prepare()!!.message.startsWith("Respuesta directa a Juan:"))
    assertEquals(PhoneActionOutcome.HANDOFF, confirm().outcome)
    assertEquals(listOf("c-Juan" to "Sí, llego a las 8"), sent)
  }

  @Test fun aConversationThatChangedBetweenPreparationAndConfirmationIsNotSent() {
    store.capture(posted("Juan", conversation = "chat-1"), enabled = true)
    prepare()
    // The same key now shows another chat's title: it is not provably the confirmed one.
    store.capture(posted("Juan Gómez", conversation = "chat-1"), enabled = true)
    val result = confirm()
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(result.message.contains("cambió"))
    assertTrue(sent.isEmpty())
  }

  @Test fun aConversationReplacedByAnotherOfTheSameNameIsNeverChosenAgain() {
    store.capture(posted("Juan", conversation = "chat-1"), enabled = true)
    prepare()
    store.removed("com.whatsapp", 0, "chat-1", "k-com.whatsapp-0-chat-1")
    store.capture(posted("Juan", conversation = "chat-2"), enabled = true)
    val result = confirm()
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue("no fallback to the other Juan", sent.isEmpty())
    assertEquals(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Juan", content = "Sí, llego a las 8"),
      (WhatsAppReplyExecution.recovery(juan, result) as InfoAction.Run).command)
  }

  @Test fun aVanishedNotificationIsCertainlyNotSent() {
    store.capture(posted("Juan"), enabled = true)
    prepare()
    store.removed("com.whatsapp", 0, "c-Juan", "k-com.whatsapp-0-c-Juan")
    val result = confirm()
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(result.message.contains("ya no está"))
    assertTrue(sent.isEmpty())
  }

  @Test fun aRefreshedNotificationOfTheSameConversationRenewsItsReplyAction() {
    store.capture(posted("Juan", reply = handle("old")), enabled = true)
    prepare()
    now += 1_000
    store.capture(posted("Juan", reply = handle("new"), key = "k-refreshed"), enabled = true)
    assertEquals(PhoneActionOutcome.HANDOFF, confirm().outcome)
    assertEquals(listOf("new" to "Sí, llego a las 8"), sent)
  }

  @Test fun namesakesBusinessGroupsAndProfilesNeverCollide() {
    store.capture(posted("Juan", conversation = "a"), enabled = true)
    store.capture(posted("Juan", conversation = "a", packageName = WhatsAppReplyStore.BUSINESS), enabled = true)
    assertEquals("WhatsApp and Business are two entries", 2, store.size())
    assertNull("two chats named Juan: the usual send decides", prepare())
    assertEquals(0, bindings.openCount())

    val business = WhatsAppReplyStore({ now })
    business.capture(posted("Juan", conversation = "a", packageName = WhatsAppReplyStore.BUSINESS), enabled = true)
    val shown = WhatsAppReplyExecution.prepare(juan, business.find("Juan"))!!
    assertTrue(shown.message.contains("Juan (WhatsApp Business)"))
    // Bound to Business: a personal WhatsApp chat with the same id and title is another conversation.
    val recipient = business.find("Juan")!!.recipient
    business.disconnected()
    business.capture(posted("Juan", conversation = "a"), enabled = true)
    assertEquals(WhatsAppReplyStore.Lookup.Gone, business.current(recipient))

    val profiles = WhatsAppReplyStore({ now })
    profiles.capture(posted("Ana", conversation = "s"), enabled = true)
    profiles.capture(posted("Ana", conversation = "s", profile = 10), enabled = true)
    assertEquals(2, profiles.size())
    assertNull(profiles.find("Ana"))

    val groups = WhatsAppReplyStore({ now })
    groups.capture(posted("Familia", conversation = "g", group = true), enabled = true)
    groups.capture(posted("Familia", conversation = "p"), enabled = true)
    assertNull("a group and a person of the same name", groups.find("Familia"))
  }

  @Test fun anExpiredConfirmationIsNotSent() {
    store.capture(posted("Juan"), enabled = true)
    prepare()
    now += WhatsAppReplyBindings.TTL_MILLIS
    val result = confirm()
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(result.message.contains("venció"))
    assertTrue(sent.isEmpty())
  }

  @Test fun aMessageEditedAfterThePreparationIsNotSent() {
    store.capture(posted("Juan"), enabled = true)
    prepare()
    val edited = juan.copy(content = "No, llego a las 9")
    val result = confirm(edited)
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(result.message.contains("cambió"))
    assertTrue("the original confirmation is gone too", confirm().outcome == PhoneActionOutcome.REJECTED)
    assertTrue(sent.isEmpty())
  }

  @Test fun aConfirmationOfAnotherOrCancelledSessionIsNotSent() {
    store.capture(posted("Juan"), enabled = true)
    prepare(session = 1L)
    assertEquals(PhoneActionOutcome.REJECTED, confirm(session = 2L).outcome)
    prepare(session = 3L)
    bindings.cancelSession(3L)
    assertEquals(PhoneActionOutcome.REJECTED, confirm(session = 3L).outcome)
    assertTrue(sent.isEmpty())
  }

  @Test fun anAccidentalRepetitionSendsOnce() {
    store.capture(posted("Juan"), enabled = true)
    prepare()
    assertEquals(PhoneActionOutcome.HANDOFF, confirm().outcome)
    val again = confirm()
    assertEquals(PhoneActionOutcome.REJECTED, again.outcome)
    assertTrue(again.message.contains("ya se usó"))
    assertEquals(1, sent.size)
  }

  @Test fun aConfirmationNeverPreparedInThisProcessIsNotSent() {
    store.capture(posted("Juan"), enabled = true)
    // A repeat from the history or a restarted process: no binding, so no match by name at the send.
    val result = confirm()
    assertEquals(PhoneActionOutcome.REJECTED, result.outcome)
    assertTrue(sent.isEmpty())
  }

  @Test fun aFailedReplyActionIsUncertainAndOfferedAgainWithANewConfirmation() {
    store.capture(posted("Juan", reply = ReplyHandle { false }), enabled = true)
    prepare()
    val result = confirm()
    assertEquals(PhoneActionOutcome.UNCERTAIN, result.outcome)
    val recovery = WhatsAppReplyExecution.recovery(juan, result) as InfoAction.Run
    assertEquals(PlatformAction.MESSAGE_SEND, (recovery.command as PhoneCommand.Platform).action)
  }

  @Test fun confirmationsTellChatsApart() {
    assertEquals("Familia (grupo)", ReplyRecipient("com.whatsapp", 0, "g", true, "Familia").shown())
    assertEquals("Ana (WhatsApp Business, perfil de trabajo)",
      ReplyRecipient(WhatsAppReplyStore.BUSINESS, 10, "a", false, "Ana").shown())
    assertEquals("Juan", ReplyRecipient("com.whatsapp", 0, "j", false, "Juan").shown())
  }
}
