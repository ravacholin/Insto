package com.example.phone

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.67.0: the pure parts of the move to Slack. JVM only, no Android, no network. */
class DotSlackTest {
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", "B0DOT", "D0DM", "Dot", 0L)
  private val now = 1_800_000_000_000L
  private fun ts(millis: Long) = SlackText.ts(millis)
  private fun msg(at: Long, text: String, user: String? = "U0DOT", bot: String? = null, subtype: String? = null, edited: Boolean = false) =
    SlackMessage(ts(at), user, bot, subtype, text, edited)

  // SlackText

  @Test fun `escape and unescape are inverse, with the ampersand first`() {
    assertEquals("a &amp; &lt;b&gt; c", SlackText.escape("a & <b> c"))
    assertEquals("&amp;lt;", SlackText.escape("&lt;"))
    for (text in listOf("a & <b> c", "&lt;", "&amp;", "<<>>&&", "sin nada")) assertEquals(text, SlackText.unescape(SlackText.escape(text)))
  }

  @Test fun `orders are read through fences, backticks, links and entities`() {
    val message = "Va esto:\n```\n#insto poner el volumen al 30 por ciento\n```\n`#insto prender la linterna`\n" +
      "#insto abrir <https://example.com/a|example.com>\n#insto avisarme a &amp; b &lt;ya&gt;"
    assertEquals(listOf("poner el volumen al 30 por ciento", "prender la linterna", "abrir example.com"), SlackText.orders(message))
    assertEquals(listOf("avisarme a & b <ya>"), SlackText.orders("```text\n#insto avisarme a &amp; b &lt;ya&gt;\n```"))
    assertEquals(listOf("abrir https://example.com"), SlackText.orders("#insto abrir <https://example.com>"))
    assertTrue("an #insto inside a sentence is text", SlackText.orders("te mando #insto poner algo").isEmpty())
  }

  @Test fun `long texts are cut between lines in parts of at most 3900`() {
    assertEquals(listOf("corto"), SlackText.chunks("corto"))
    val lines = List(300) { "línea número $it con algo de texto" }
    val text = lines.joinToString("\n")
    val parts = SlackText.chunks(text)
    assertTrue(parts.size > 1)
    assertTrue(parts.all { it.length <= SlackText.MAX_CHARS })
    assertEquals(text, parts.joinToString("\n"))
    val huge = "x".repeat(9_000)
    val cut = SlackText.chunks(huge)
    assertEquals(listOf(3_900, 3_900, 1_200), cut.map { it.length })
    assertEquals(huge, cut.joinToString(""))
  }

  @Test fun `ts round trips and orders`() {
    assertEquals(now, SlackText.millis(ts(now)))
    assertNull(SlackText.millis("no"))
    assertTrue(SlackText.compareTs("1712345678.000200", "1712345678.000100") > 0)
    assertTrue(SlackText.compareTs("1712345677.999999", "1712345678.000000") < 0)
  }

  // DotInboxFilter

  @Test fun `only the agent's ids, never a name, reach the orders`() {
    val cursor = ts(now - 60_000)
    val order = "#insto prender la linterna"
    assertEquals(DotInboxFilter.Decision.Accept(listOf("prender la linterna")), DotInboxFilter.decide(msg(now, order), config, cursor, now))
    assertEquals(DotInboxFilter.Decision.Accept(listOf("prender la linterna")),
      DotInboxFilter.decide(msg(now, order, user = null, bot = "B0DOT", subtype = "bot_message"), config, cursor, now))
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.MINE), DotInboxFilter.decide(msg(now, order, user = "U0ME"), config, cursor, now))
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.AUTHOR), DotInboxFilter.decide(msg(now, order, user = "U0OTRO"), config, cursor, now))
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.AUTHOR),
      DotInboxFilter.decide(msg(now, order, user = null, bot = "B0OTRO", subtype = "bot_message"), config, cursor, now))
  }

  @Test fun `subtypes, edits, age, cursor and duplicates are dropped`() {
    val cursor = ts(now - 60_000)
    val order = "#insto prender la linterna"
    fun drop(why: DotInboxFilter.Skip) = DotInboxFilter.Decision.Drop(why)
    assertEquals(drop(DotInboxFilter.Skip.SUBTYPE), DotInboxFilter.decide(msg(now, order, subtype = "channel_join"), config, cursor, now))
    assertEquals(drop(DotInboxFilter.Skip.EDITED), DotInboxFilter.decide(msg(now, order, subtype = "message_changed"), config, cursor, now))
    assertEquals(drop(DotInboxFilter.Skip.EDITED), DotInboxFilter.decide(msg(now, order, edited = true), config, cursor, now))
    assertEquals(drop(DotInboxFilter.Skip.SEEN), DotInboxFilter.decide(msg(now - 120_000, order), config, cursor, now))
    assertEquals(drop(DotInboxFilter.Skip.SEEN), DotInboxFilter.decide(msg(now - 60_000, order), config, cursor, now))
    val old = now - InstinctMailboxSignature.MAX_AGE_MILLIS - 1_000
    assertEquals(drop(DotInboxFilter.Skip.EXPIRED), DotInboxFilter.decide(msg(old, order), config, null, now))
    assertEquals(drop(DotInboxFilter.Skip.DUPLICATE), DotInboxFilter.decide(msg(now, order), config, cursor, now, setOf(ts(now))))
    assertEquals(drop(DotInboxFilter.Skip.NO_ORDER), DotInboxFilter.decide(msg(now, "hola, ¿cómo va?"), config, cursor, now))
  }

  @Test fun `the cursor only moves forward`() {
    val cursor = ts(now)
    assertEquals(cursor, DotInboxFilter.advance(cursor, emptyList()))
    assertEquals(ts(now + 5), DotInboxFilter.advance(cursor, listOf(ts(now + 2), ts(now + 5), ts(now - 9))))
    assertEquals(cursor, DotInboxFilter.advance(cursor, listOf(ts(now - 9))))
    assertNull(DotInboxFilter.advance(null, emptyList()))
  }

  // DotOutboxPolicy

  private fun item(text: String = "hola", sent: Int = 0, uncertain: Boolean = false) =
    DotOutboxItem("id-1", DotOutboxItem.Kind.REQUEST, text, createdAt = now, sentParts = sent, uncertain = uncertain)

  @Test fun `a doubtful part found in Slack counts as sent and is never sent again`() {
    val doubtful = item(uncertain = true)
    val page = listOf(SlackMessage("1.1", "U0ME", null, null, "otra", instoId = "otro"),
      SlackMessage("1.2", "U0ME", null, null, "hola", instoId = "id-1"))
    val found = DotOutboxPolicy.findPart(doubtful, page)
    assertEquals("1.2", found?.ts)
    val after = DotOutboxPolicy.afterCheck(doubtful, found != null, found?.ts)
    assertEquals(DotOutboxItem.State.SENT, after.state)
    assertEquals(1, after.sentParts)
    assertEquals("1.2", after.ts)
    assertFalse(after.uncertain)
  }

  @Test fun `a doubtful part not found is sent again, from the same part`() {
    val doubtful = item(text = "x".repeat(5_000), sent = 1, uncertain = true)
    assertNull(DotOutboxPolicy.findPart(doubtful, listOf(SlackMessage("1.1", "U0ME", null, null, "x", instoId = "id-1"))))
    assertEquals("id-1:1", doubtful.partId(1))
    val after = DotOutboxPolicy.afterCheck(doubtful, false, null)
    assertEquals(DotOutboxItem.State.PENDING, after.state)
    assertEquals(1, after.sentParts)
    assertFalse(after.uncertain)
  }

  @Test fun `a long request queued before 1_76_0 takes its parts in order, escaped`() {
    val long = item(text = List(400) { "renglón $it & más" }.joinToString("\n")).copy(chunked = true)
    val parts = DotOutboxPolicy.parts(long)
    assertTrue(parts > 1)
    var current = long
    repeat(parts) { current = DotOutboxPolicy.partSent(current, "180000000$it.000100") }
    assertEquals(DotOutboxItem.State.SENT, current.state)
    assertEquals("1800000000.000100", current.ts)
    // 1.76.0: the same text queued now is one message.
    assertEquals(1, DotOutboxPolicy.parts(long.copy(chunked = false)))
  }

  @Test fun `429 waits what Slack asked, other errors back off, and requests expire in two hours`() {
    val limited = DotOutboxPolicy.failed(item(), SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = 42), now)
    assertEquals(now + 42_000, limited.nextAt)
    assertEquals(1, limited.attempts)
    assertEquals(DotOutboxPolicy.BASE_BACKOFF, DotOutboxPolicy.backoff(1))
    assertEquals(DotOutboxPolicy.MAX_BACKOFF, DotOutboxPolicy.backoff(30))
    assertTrue(DotOutboxPolicy.failed(item(), SlackError(SlackError.NETWORK, uncertain = true), now).uncertain)
    assertEquals(2 * 60 * 60_000L, DotOutbox.REQUEST_TTL)
    assertFalse(DotOutboxPolicy.expired(item(), now + 31 * 60_000L))
    assertFalse(DotOutboxPolicy.expired(item(), now + DotOutbox.REQUEST_TTL - 1))
    assertTrue(DotOutboxPolicy.expired(item(), now + DotOutbox.REQUEST_TTL))
    val ack = item().copy(kind = DotOutboxItem.Kind.ACK)
    assertFalse(DotOutboxPolicy.expired(ack, now + DotOutbox.REQUEST_TTL))
    assertTrue(DotOutboxPolicy.expired(ack, now + DotOutbox.REPLY_TTL))
  }

  @Test fun `an outbox item round trips through its JSON`() {
    val full = DotOutboxItem("id-2", DotOutboxItem.Kind.FILE, "comentario", "/x/a.m4a", "a.m4a", "audio/mp4", "1.5", now, 2,
      DotOutboxItem.State.PENDING, now + 5, true, 0, "ratelimited", null, "abc")
    assertEquals(full, DotOutboxItem.from(full.json()))
    assertTrue(full.uploadName.startsWith("insto-id-2-"))
  }

  // Legacy names

  @Test fun `stored WhatsApp names are read as Slack`() {
    assertEquals(InstinctAckChannel.SLACK, InstinctAckChannel.parse("WHATSAPP"))
    assertEquals(InstinctAckChannel.SLACK, InstinctAckChannel.parse("SLACK"))
    assertEquals(InstinctAckChannel.BITACORA, InstinctAckChannel.parse("BITACORA"))
    assertNull(InstinctAckChannel.parse("FAX"))
    assertEquals(InstinctMailboxAccept.SLACK_Y_BUZON, InstinctMailboxAccept.parse("WHATSAPP_Y_BUZON"))
    assertEquals(InstinctMailboxAccept.SOLO_BUZON, InstinctMailboxAccept.parse("SOLO_BUZON"))
    assertNull(InstinctMailboxAccept.parse("OTRO"))
    assertEquals(ProposalSource.WHATSAPP, ProposalSource.of("WHATSAPP"))
    assertEquals(ProposalSource.SLACK, ProposalSource.of("desconocido"))
  }

  @Test fun `Slack orders are unsigned and capped like WhatsApp's were`() {
    assertEquals(AutonomyDecision.Confirm(InstinctSourceCap.REASON),
      InstinctSourceCap.apply(AutonomyDecision.Run, ProposalSource.SLACK, InstinctAutonomy.CONFIRMAR))
    assertEquals(AutonomyDecision.Run, InstinctSourceCap.apply(AutonomyDecision.Run, ProposalSource.SLACK, InstinctAutonomy.SOLO))
    assertEquals(AutonomyDecision.Run, InstinctSourceCap.apply(AutonomyDecision.Run, ProposalSource.BUZON, InstinctAutonomy.CONFIRMAR))
    assertTrue(InstinctSourceCap.REASON.contains("Slack"))
  }

  // DotMigration

  @Test fun `resign touches only the old fingerprint and is idempotent`() {
    val items = listOf("old" to 1, "otro" to 2, "old" to 3)
    val once = DotMigration.resign(items, "old", "new", { it.first }) { item, fp -> fp to item.second }
    assertEquals(listOf("new" to 1, "otro" to 2, "new" to 3), once)
    assertEquals(once, DotMigration.resign(once, "old", "new", { it.first }) { item, fp -> fp to item.second })
    assertEquals(items, DotMigration.resign(items, "", "new", { it.first }) { item, fp -> fp to item.second })
  }

  @Test fun `the schedule is re-signed in one write and other fingerprints stay`() {
    val file = Files.createTempDirectory("insto-dot").resolve("instinct-scheduled.json").toFile()
    val store = InstinctScheduleStore(file) { now }
    fun order(id: String, fp: String) = ScheduledOrder(id, "en 1 hora: prender la linterna", "prender la linterna", now + 3_600_000, fp,
      null, "en 1 hora", now)
    listOf(order("a", "old"), order("b", "otro"), order("c", "old")).forEach { store.add(it) }
    assertEquals(2, store.resign("old", "new"))
    assertEquals(mapOf("a" to "new", "b" to "otro", "c" to "new"), store.read().associate { it.id to it.fingerprint })
    assertEquals("running it again changes nothing", 0, store.resign("old", "new"))
    assertEquals(mapOf("a" to "new", "b" to "otro", "c" to "new"), InstinctScheduleStore(file) { now }.read().associate { it.id to it.fingerprint })
  }

  @Test fun `pending proposals follow the move and others do not`() {
    val book = ProposalBook({ 0L })
    val mine = book.offer("prender la linterna", PhoneCommand.Torch(true), "old")!!
    val other = book.offer("apagar la linterna", PhoneCommand.Torch(false), "otro")!!
    assertEquals(1, book.resign("old", "new"))
    assertEquals(ProposalBook.Claim.Granted(mine.copy(fingerprint = "new")), book.claim(mine.id, "new"))
    assertEquals(ProposalBook.Claim.Granted(other), book.claim(other.id, "otro"))
    assertEquals(0, book.resign("old", "new"))
  }

  @Test fun `the new fingerprint is the Dot's workspace and user, never the old contact`() {
    val fp = DotMigration.slackFingerprint("Dot", config)
    assertEquals(ProposalBook.fingerprint("Dot", "T0TEAM/U0DOT", "slack"), fp)
    assertFalse(fp == DotMigration.slackFingerprint("Dot", config.copy(dotUserId = "U0OTRO")))
  }

  // 1.67.1: «Canal de Slack»

  private val inChannel = config.copy(agentChannelId = "C0INSTO", agentChannelName = "insto")

  @Test fun `a config saved before 1_67_1, without agent_channel_id, still reads and uses the DM`() {
    val old = org.json.JSONObject(config.json().toString()).apply { remove("agent_channel_id") }
    assertFalse(old.has("agent_channel_id"))
    val read = DotSlackConfig.from(old)!!
    assertEquals(config, read)
    assertNull(read.agentChannelId)
    assertEquals("D0DM", read.channelId)
    assertFalse(read.usesChannel)
  }

  @Test fun `a config with agent_channel_id round trips and uses the channel`() {
    assertEquals(inChannel, DotSlackConfig.from(inChannel.json()))
    assertEquals("C0INSTO", inChannel.channelId)
    assertTrue(inChannel.usesChannel)
    assertEquals("D0DM", inChannel.dmChannelId)
    val broken = inChannel.json().put("agent_channel_id", "no es un id")
    assertEquals("an unreadable channel falls back to the DM", "D0DM", DotSlackConfig.from(broken)!!.channelId)
  }

  @Test fun `the channel id comes from the id or from a link copied from Slack`() {
    assertEquals("C0123ABCD", DotSlackChannel.parse("C0123ABCD"))
    assertEquals("C0123ABCD", DotSlackChannel.parse("  c0123abcd "))
    assertEquals("G0OLDPRIV", DotSlackChannel.parse("G0OLDPRIV"))
    assertEquals("C0123ABCD", DotSlackChannel.parse("https://miespacio.slack.com/archives/C0123ABCD"))
    assertEquals("C0123ABCD", DotSlackChannel.parse("https://miespacio.slack.com/archives/C0123ABCD/p1712345678000200"))
    assertEquals("C0123ABCD", DotSlackChannel.parse("https://app.slack.com/client/T0TEAM/C0123ABCD"))
    assertEquals("C0123ABCD", DotSlackChannel.parse("https://app.slack.com/client/T0TEAM/C0123ABCD?x=1"))
    assertNull("a DM is not a channel", DotSlackChannel.parse("D0DM12345"))
    assertNull(DotSlackChannel.parse("https://miespacio.slack.com/archives/D0DM12345"))
    assertNull(DotSlackChannel.parse("#insto"))
    assertNull(DotSlackChannel.parse(""))
  }

  @Test fun `Slack's refusals of the channel are explained`() {
    val unseen = "Insto no ve ese canal: ¿lo creaste con esta cuenta y estás adentro?"
    assertEquals(unseen, DotSlackChannel.problem(SlackError("channel_not_found")))
    assertEquals(unseen, DotSlackChannel.problem(SlackError("not_in_channel")))
    assertTrue(DotSlackChannel.problem(SlackError("missing_scope")).contains("groups:history"))
    assertTrue(DotSlackChannel.dotRequest("insto").contains("en el canal #insto de Slack, aunque lo publique la app Insto"))
    assertEquals(DotSlackChannel.dotRequest("#insto"), DotSlackChannel.dotRequest(null))
  }

  @Test fun `the cursor starts over when the conversation changes, not only the DM`() {
    assertTrue("first time", DotSlackSettings.restartsCursor(null, config))
    assertFalse("same DM", DotSlackSettings.restartsCursor(config, config.copy(dotName = "Otro nombre")))
    assertTrue("another DM", DotSlackSettings.restartsCursor(config, config.copy(dmChannelId = "D0OTRO")))
    assertTrue("DM to channel", DotSlackSettings.restartsCursor(config, inChannel))
    assertTrue("channel to another", DotSlackSettings.restartsCursor(inChannel, inChannel.copy(agentChannelId = "C0OTRO")))
    assertTrue("channel back to the DM", DotSlackSettings.restartsCursor(inChannel, config))
    assertFalse("a new DM under the same channel", DotSlackSettings.restartsCursor(inChannel, inChannel.copy(dmChannelId = "D0OTRO")))
  }

  @Test fun `with a channel the acknowledgements go to the log`() {
    for (stored in InstinctAckChannel.entries) {
      assertEquals(stored, InstinctAckChannel.effective(stored, agentChannel = false))
      assertEquals(InstinctAckChannel.BITACORA, InstinctAckChannel.effective(stored, agentChannel = true))
    }
    assertFalse(InstinctAckChannel.effective(InstinctAckChannel.AMBOS, true).usesChat)
    assertTrue(InstinctAckChannel.effective(InstinctAckChannel.AMBOS, true).usesLog)
  }

  @Test fun `answers to questions go to their thread only in the channel Insto uses`() {
    val id = "slack:c0insto:1712345678.000200"
    assertEquals(SlackThread("C0INSTO", "1712345678.000200"), DotQuestionReply.target(id, inChannel))
    assertNull("DM mode: the log only, as in 1.67.0", DotQuestionReply.target("slack:d0dm:1712345678.000200", config))
    assertNull("from another conversation", DotQuestionReply.target("slack:c0otro:1712345678.000200", inChannel))
    assertNull("from the mailbox", DotQuestionReply.target("2b5c0a1e-uuid", inChannel))
    assertNull(DotQuestionReply.target(id, null))
    assertEquals("#insto-respuesta ¿Prendo la luz? → Sí", DotQuestionReply.text("¿Prendo la luz?", "Sí"))
  }

  @Test fun `Insto's own messages in the channel are neither orders nor answers`() {
    val cursor = ts(now - 60_000)
    val order = "#insto prender la linterna"
    // chat.postMessage with the person's token: the person as user, Insto's app as bot.
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.MINE),
      DotInboxFilter.decide(msg(now, order, user = "U0ME", bot = "B0INSTO"), inChannel, cursor, now))
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.MINE),
      DotInboxFilter.decide(msg(now, order, user = "U0ME", bot = "B0INSTO", subtype = "bot_message"), inChannel, cursor, now))
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.AUTHOR),
      DotInboxFilter.decide(msg(now, order, user = null, bot = "B0INSTO", subtype = "bot_message"), inChannel, cursor, now))
    assertEquals(DotInboxFilter.Decision.Drop(DotInboxFilter.Skip.AUTHOR),
      DotInboxFilter.decide(msg(now, order, user = "U0OTRAPERSONA"), inChannel, cursor, now))
    assertEquals(DotInboxFilter.Decision.Accept(listOf("prender la linterna")),
      DotInboxFilter.decide(msg(now, order), inChannel, cursor, now))
  }

  @Test fun `Abrir el chat opens the channel when there is one`() {
    assertEquals(listOf("slack://channel?team=T0TEAM&id=D0DM", "https://app.slack.com/client/T0TEAM/D0DM"),
      SlackAgentTransport.chatUris(config))
    assertEquals(listOf("slack://channel?team=T0TEAM&id=C0INSTO", "https://app.slack.com/client/T0TEAM/C0INSTO"),
      SlackAgentTransport.chatUris(inChannel))
  }

  // 1.67.2: a refused channel says why, also after leaving Ajustes

  @Test fun `a refused channel is explained, with the scope Slack named`() {
    assertTrue(DotSlackChannel.problem(SlackError("missing_scope", needed = "groups:history")).contains("groups:history"))
    assertTrue(DotSlackChannel.problem(SlackError("missing_scope", needed = "channels:history")).contains("channels:history"))
    assertTrue(DotSlackChannel.problem(SlackError("missing_scope")).contains("User Token Scopes"))
    assertTrue(DotSlackChannel.problem(SlackError(DotSlackChannel.BAD_INPUT)).contains("/archives/C"))
    assertTrue(DotSlackChannel.problem(SlackError(DotSlackChannel.NOT_SAVED)).contains("no pudo guardarlo"))
  }

  @Test fun `the last channel failure survives in the status JSON, and an old status still reads`() {
    val failed = DotSlackStatus(sendAt = 5, channelAt = now, channelError = "missing_scope", channelNeeded = "groups:history")
    assertEquals(failed, DotSlackStatus.from(failed.json()))
    val old = org.json.JSONObject().put("auth_at", 1L).put("send_at", 2L)
    assertEquals(DotSlackStatus(authAt = 1, sendAt = 2), DotSlackStatus.from(old))
    assertNull(DotSlackStatus.from(old).channelError)
  }
}
