package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.68.0: matching the Dot's answers to my requests, and what is kept. JVM only. */
class DotConversationTest {
  private val t0 = 1_800_000_000_000L
  private fun ts(millis: Long) = SlackText.ts(millis)

  /** A request of mine at [at], already confirmed by Slack with its own `ts`. */
  private fun requested(chats: List<DotChat>, id: String, at: Long, chatId: String? = null): List<DotChat> =
    DotConversation.confirmed(DotConversation.request(chats, id, "pedido $id", at, session = 7, chatId = chatId), id, ts(at)).first

  private fun dot(at: Long, thread: Long? = null, text: String = "respuesta", edited: Boolean = false, deleted: Boolean = false) =
    DotIncoming(ts(at), thread?.let(::ts), text, at, edited = edited, deleted = deleted)

  private fun apply(chats: List<DotChat>, message: DotIncoming, mine: List<String> = emptyList()) =
    DotConversation.apply(message, chats, mine).first

  @Test fun `an answer in the thread of a request goes to that request`() {
    var chats = requested(emptyList(), "a", t0)
    chats = requested(chats, "b", t0 + 1_000)
    chats = apply(chats, dot(t0 + 5_000, thread = t0))
    assertEquals(listOf("respuesta"), chats.first { it.id == "a" }.dotLines.map { it.text })
    assertTrue(chats.first { it.id == "b" }.dotLines.isEmpty())
    assertTrue(chats.first { it.id == "a" }.dotLines.single().inThread)
  }

  @Test fun `an answer outside the thread goes to my last request before it`() {
    var chats = requested(emptyList(), "a", t0)
    chats = requested(chats, "b", t0 + 1_000)
    chats = apply(chats, dot(t0 + 5_000))
    assertTrue(chats.first { it.id == "a" }.dotLines.isEmpty())
    assertEquals(1, chats.first { it.id == "b" }.dotLines.size)
    assertFalse(chats.first { it.id == "b" }.dotLines.single().inThread)
  }

  @Test fun `another message of mine in between makes the answer loose`() {
    val chats = requested(emptyList(), "a", t0)
    val after = apply(chats, dot(t0 + 5_000), mine = listOf(ts(t0 + 2_000)))
    assertTrue(after.first { it.id == "a" }.dotLines.isEmpty())
    val loose = after.single { it.loose }
    assertEquals(ts(t0 + 5_000), loose.dotLines.single().ts)
    assertEquals(DotConversation.Target.Loose, DotConversation.assign(dot(t0 + 5_000), chats, listOf(ts(t0 + 2_000))))
  }

  @Test fun `a request older than 30 minutes takes no answer outside its thread`() {
    val chats = requested(emptyList(), "a", t0)
    assertEquals(DotConversation.Target.Loose, DotConversation.assign(dot(t0 + 30 * 60_000L), chats, emptyList()))
    assertEquals(DotConversation.Target.Chat("a"), DotConversation.assign(dot(t0 + 30 * 60_000L - 1), chats, emptyList()))
    // In its thread, the age does not matter.
    assertEquals(DotConversation.Target.Chat("a"), DotConversation.assign(dot(t0 + 2 * 60 * 60_000L, thread = t0), chats, emptyList()))
  }

  @Test fun `a message before any request, or in a thread that is not one, is loose`() {
    val chats = requested(emptyList(), "a", t0)
    assertEquals(DotConversation.Target.Loose, DotConversation.assign(dot(t0 - 1_000), chats, emptyList()))
    assertEquals(DotConversation.Target.Loose, DotConversation.assign(dot(t0 + 1_000, thread = t0 - 50_000), chats, emptyList()))
  }

  @Test fun `several answers add up in ts order`() {
    var chats = requested(emptyList(), "a", t0)
    chats = apply(chats, dot(t0 + 9_000, thread = t0, text = "segunda"))
    chats = apply(chats, dot(t0 + 4_000, thread = t0, text = "primera"))
    assertEquals(listOf("pedido a", "primera", "segunda"), chats.single().lines.map { it.text })
  }

  @Test fun `an edit replaces the text and a deletion takes it out`() {
    var chats = requested(emptyList(), "a", t0)
    chats = apply(chats, dot(t0 + 4_000, thread = t0, text = "hola"))
    val (same, unchanged) = DotConversation.apply(dot(t0 + 4_000, thread = t0, text = "hola"), chats, emptyList())
    assertFalse("the same read again changes nothing", unchanged)
    assertEquals(chats, same)
    chats = apply(chats, dot(t0 + 4_000, thread = t0, text = "hola, corregido", edited = true))
    val line = chats.single().dotLines.single()
    assertEquals("hola, corregido", line.text)
    assertTrue(line.edited)
    chats = apply(chats, dot(t0 + 4_000, thread = t0, deleted = true))
    assertTrue(chats.single().dotLines.isEmpty())
    // A loose message that is deleted leaves no empty conversation behind.
    val loose = apply(emptyList(), dot(t0))
    assertTrue(apply(loose, dot(t0, deleted = true)).isEmpty())
  }

  @Test fun `a complete read without an answer means it was deleted`() {
    var chats = requested(emptyList(), "a", t0)
    chats = apply(chats, dot(t0 + 4_000, thread = t0, text = "en hilo"))
    chats = apply(chats, dot(t0 + 6_000, text = "afuera"))
    val chat = chats.single()
    val threadRead = DotConversation.reconcile(chat, emptySet(), ts(t0), inThread = true)
    assertEquals(listOf("afuera"), threadRead.dotLines.map { it.text })
    val historyRead = DotConversation.reconcile(chat, setOf(ts(t0 + 6_000)), ts(t0), inThread = false)
    assertEquals(chat, historyRead)
  }

  @Test fun `a follow-up goes in the same conversation and the thread stays`() {
    var chats = requested(emptyList(), "a", t0)
    chats = apply(chats, dot(t0 + 4_000, thread = t0))
    chats = requested(chats, "b", t0 + 10_000, chatId = "a")
    val chat = chats.single()
    assertEquals(ts(t0), chat.rootTs)
    assertTrue(chat.waiting)
    assertEquals(listOf(true, false), chat.requests.map { it.root })
    // An answer in the thread after the follow-up goes to the same conversation.
    chats = apply(chats, dot(t0 + 12_000, thread = t0, text = "otra"))
    assertFalse(chats.single().waiting)
  }

  @Test fun `the history is read back to the oldest request still answerable outside its thread`() {
    var chats = requested(emptyList(), "a", t0)
    chats = requested(chats, "b", t0 + 60_000)
    assertEquals(ts(t0), DotConversation.oldestOutsideThread(chats, t0 + 120_000))
    assertEquals(ts(t0 + 60_000), DotConversation.oldestOutsideThread(chats, t0 + 30 * 60_000L + 1))
    assertNull(DotConversation.oldestOutsideThread(chats, t0 + 2 * 60 * 60_000L))
  }

  @Test fun `20 conversations or 7 days, whichever ends first, and they round trip`() {
    var chats = emptyList<DotChat>()
    repeat(25) { chats = requested(chats, "c$it", t0 + it * 1_000L) }
    val kept = DotConversation.retain(chats, t0 + 30_000)
    assertEquals(20, kept.size)
    assertEquals("c24", kept.first().id)
    assertTrue(DotConversation.retain(chats, t0 + 24_000 + DotReplyTimings.KEEP_MILLIS).isEmpty())
    assertEquals(kept, DotChat.list(DotChat.json(kept)))
  }

  @Test fun `the live wait reads every 3 s, then every 5 s, stretches with each answer and stops at 3 minutes`() {
    assertEquals(3_000L, DotLiveWait.next(t0, 0, t0))
    assertEquals(3_000L, DotLiveWait.next(t0, 0, t0 + 19_999))
    assertEquals(5_000L, DotLiveWait.next(t0, 0, t0 + 20_000))
    assertEquals(2_000L, DotLiveWait.next(t0, 0, t0 + 73_000))
    assertNull(DotLiveWait.next(t0, 0, t0 + 75_000))
    assertEquals(t0 + 95_000, DotLiveWait.deadline(t0, 1))
    assertEquals(5_000L, DotLiveWait.next(t0, 1, t0 + 80_000))
    assertEquals(t0 + DotReplyTimings.MAX_WAIT_MILLIS, DotLiveWait.deadline(t0, 50))
    assertNull(DotLiveWait.next(t0, 50, t0 + DotReplyTimings.MAX_WAIT_MILLIS))
    assertTrue(DotLiveWait.available(restricted = false))
    assertFalse("one read a minute: no live wait", DotLiveWait.available(restricted = true))
  }

  @Test fun `the numbers keep the last 50 times and the share in the thread`() {
    var stats = DotReplyStats()
    assertNull(stats.percentile(50))
    for (s in 1L..60L) stats = stats.add(s, thread = s % 4L != 0L, at = s)
    assertEquals(50, stats.seconds.size)
    assertEquals(35L, stats.percentile(50))
    assertEquals(58L, stats.percentile(95))
    assertEquals(75, stats.threadPercent)
    assertEquals(stats, DotReplyStats.from(stats.json()))
    assertEquals("Respuestas de Dot: la última hace 12 min · p50 35 s · p95 58 s (de 50) · 75 % en el hilo · " +
      "espera en vivo disponible", stats.line("Dot", 60L + 12 * 60_000L, live = true))
    assertEquals("Respuestas de Dot: todavía ninguna · sin espera en vivo (Slack limita la lectura)",
      DotReplyStats().line("Dot", 0L, live = false))
  }
}
