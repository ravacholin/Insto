package com.example.assist

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The automatic send inside ChatGPT, deterministic: a fake ChatGPT screen and a virtual clock. No Android, no
 * Robolectric. What it guards: the send happens by itself and once, the fallback tap only after an explicit click
 * failure, events never starve the look, and nothing ever acts for another request or over someone else's draft.
 */
class ChatGptHandoffDriverTest {
  private val query = "¿Cuál es la diferencia entre RAG y fine-tuning?"

  /** Virtual time: tasks run in order when their time comes. Counts what is scheduled at once. */
  private class Clock : HandoffScheduler {
    var time = 0L
    val tasks = mutableListOf<Pair<Long, Runnable>>()
    var maxScheduled = 0
    override fun now() = time
    override fun post(delayMs: Long, task: Runnable) {
      tasks += (time + delayMs) to task
      maxScheduled = maxOf(maxScheduled, tasks.size)
    }
    override fun cancel(task: Runnable) { tasks.removeAll { it.second === task } }
    fun advance(ms: Long, each: (() -> Unit)? = null, step: Long = 10L) {
      val end = time + ms
      while (time < end) {
        time = minOf(end, time + step)
        each?.invoke()
        runDue()
      }
    }
    fun runDue() {
      while (true) {
        val due = tasks.filter { it.first <= time }.minByOrNull { it.first } ?: return
        tasks.remove(due)
        due.second.run()
      }
    }
  }

  /**
   * ChatGPT as the accessibility service would see it. [box] is the composer's text (null: empty), [visible] whether
   * ChatGPT is the focused window. A click or a tap that works sends: the box empties and the message appears.
   */
  private inner class Screen : ChatGptScreen {
    var visible = true
    var composer = true
    var box: String? = null
    var sendEnabled = true
    var image = false
    var history = 0
    var clickWorks = true
    var tapWorks = true
    var writeWorks = true
    /** A write that Android accepts but ChatGPT never shows. */
    var writeShows = true
    var clickEmptiesBox = false
    /** A click Android accepts but ChatGPT ignores: accepted is not sent. */
    var clickSends = true
    /** Send without a label (found by its place), and where it is. */
    var unlabelledSend = false
    var sendBounds = UiNode.Box(920, 1960, 1040, 2040)
    val writes = mutableListOf<String>()
    var clicks = 0
    val taps = mutableListOf<UiNode.Box>()
    var lastLimit = 0
    var tapDone: ((Boolean) -> Unit)? = null


    private fun nodes(): List<UiNode> = buildList {
      add(UiNode(bounds = UiNode.Box(0, 0, 1080, 2400)))
      repeat(history) { add(UiNode(text = query, bounds = UiNode.Box(100, 300 + it * 200, 1000, 450 + it * 200))) }
      add(UiNode(bounds = UiNode.Box(0, 1750, 1080, 2100)))
      if (image) add(UiNode(description = "Imagen", bounds = UiNode.Box(40, 1770, 200, 1930)))
      if (composer) {
        add(UiNode(className = "android.widget.EditText", text = box, editable = true, clickable = true,
          bounds = UiNode.Box(40, 1950, 900, 2050)))
        add(UiNode(className = "android.widget.Button", description = if (unlabelledSend) null else "Send prompt",
          clickable = true, enabled = sendEnabled, bounds = sendBounds))
      }
    }

    private fun send() {
      box = null
      image = false
      history++
    }

    override val lastMiss: String? get() = if (visible) null else "app com.android.launcher3 foco activa capa 1"

    override fun open(textLimit: Int): ChatGptScreen.Window? {
      lastLimit = textLimit
      if (!visible) return null
      val snapshot = nodes()
      return object : ChatGptScreen.Window {
        override val nodes = snapshot
        override fun setText(index: Int, text: String): Boolean {
          writes += text
          if (!writeWorks) return false
          if (writeShows) box = text
          return true
        }
        override fun click(index: Int): Boolean {
          clicks++
          if (clickWorks) { if (clickSends) send() } else if (clickEmptiesBox) send()
          return clickWorks
        }
        override fun close() {}
        override val stats = "nodos ${snapshot.size}, profundidad 3"
      }
    }

    override fun tap(box: UiNode.Box, done: (Boolean) -> Unit): Boolean {
      taps += box
      tapDone = done
      if (tapWorks) send()
      return tapWorks
    }
  }

  private val clock = Clock()
  private val screen = Screen()
  private val events = mutableListOf<ChatGptHandoffDriver.Event>()
  private val latencies = mutableListOf<Long?>()
  private val traces = mutableListOf<ChatGptTrace>()
  private val observations = mutableListOf<ChatGptHandoffDriver.Observation>()
  /** As [ChatGptTraceStore] keeps them: an attempt's later update replaces its own entry. */
  private val driver = ChatGptHandoffDriver(screen, clock, { event, latency -> events += event; latencies += latency },
    { trace -> traces.removeAll { it.id == trace.id }; traces += trace }, { observations += it })

  @Before fun clean() { ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) } }
  @After fun reset() { ChatGptHandoff.pending?.let { ChatGptHandoff.end(it.id) } }

  private fun arm(text: String = query, autoSend: Boolean = true, image: Boolean = false): ChatGptHandoff.Pending =
    ChatGptHandoff.arm(text, autoSend, clock.now(), requiresImage = image).also { driver.start(it.id) }

  /** The attempt is over; only the passive check after a send may still look, and it ends by itself. */
  private fun assertOver() {
    assertNull(ChatGptHandoff.pending)
    assertFalse(driver.active)
    if (driver.verifyingNow) clock.advance(ChatGptHandoffDriver.VERIFY_MS + 100)
    assertFalse(driver.verifyingNow)
    assertTrue("nothing stays scheduled", clock.tasks.isEmpty())
  }

  @Test fun `warm open with EXTRA_TEXT sends at the first look, with no artificial wait`() {
    screen.box = query
    arm()
    clock.runDue()
    assertEquals(1, screen.clicks)
    assertTrue(screen.writes.isEmpty())
    assertEquals(listOf(ChatGptHandoffDriver.Event.CLICKED), events)
    assertEquals(0L, latencies.single())
    assertOver()
  }

  @Test fun `cold open tolerates ChatGPT starting and sends once it shows the query`() {
    screen.visible = false
    arm()
    clock.advance(2_500)
    assertEquals(0, screen.clicks)
    // Starting: the window is there, the composer not yet.
    screen.visible = true
    screen.composer = false
    clock.advance(1_000)
    assertEquals(0, screen.clicks)
    screen.composer = true
    screen.box = query
    clock.advance(ChatGptHandoffDriver.POLL_MS)
    assertEquals(1, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.CLICKED), events)
    assertOver()
  }

  @Test fun `an empty composer gets the query once, verified, and then Send`() {
    arm()
    clock.advance(ChatGptHandoffDriver.SETTLE_MS - 100)
    assertTrue("waits for EXTRA_TEXT first", screen.writes.isEmpty())
    clock.advance(1_000)
    assertEquals(listOf(query), screen.writes)
    assertEquals(1, screen.clicks)
    assertOver()
  }

  @Test fun `a late EXTRA_TEXT is never written a second time`() {
    arm()
    clock.advance(300)
    screen.box = query
    clock.advance(1_000)
    assertTrue(screen.writes.isEmpty())
    assertEquals(1, screen.clicks)
  }

  @Test fun `a draft of the person's is never overwritten nor sent`() {
    screen.box = "Un borrador mío"
    arm()
    clock.advance(10_000)
    assertTrue(screen.writes.isEmpty())
    assertEquals(0, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.OTHER_TEXT), events)
    assertEquals("Un borrador mío", screen.box)
    assertOver()
  }

  @Test fun `a draft replaced by the shared query in time is still sent`() {
    screen.box = "Borrador restaurado"
    arm()
    clock.advance(500)
    screen.box = query
    clock.advance(200)
    assertEquals(1, screen.clicks)
    assertTrue(screen.writes.isEmpty())
  }

  @Test fun `a Send disabled for a moment is waited for, then clicked once`() {
    screen.box = query
    screen.sendEnabled = false
    arm()
    clock.advance(3_000)
    assertEquals(0, screen.clicks)
    screen.sendEnabled = true
    clock.advance(200)
    assertEquals(1, screen.clicks)
    assertOver()
  }

  @Test fun `an explicit click failure falls back to one tap at the button's current bounds`() {
    screen.box = query
    screen.clickWorks = false
    arm()
    clock.runDue()
    assertEquals(1, screen.clicks)
    assertEquals(listOf(screen.sendBounds), screen.taps)
    assertEquals(listOf(ChatGptHandoffDriver.Event.GESTURE), events)
    assertOver()
    // The tap's late result changes nothing, even a cancellation: no second try.
    screen.tapDone?.invoke(false)
    clock.advance(5_000)
    assertEquals(1, screen.taps.size)
    assertEquals(1, screen.clicks)
    assertEquals(ChatGptHandoffDriver.Event.GESTURE_CANCELLED, events.last())
  }

  @Test fun `no tap when the query already left the box despite the click's answer`() {
    screen.box = query
    screen.clickWorks = false
    screen.clickEmptiesBox = true
    arm()
    clock.runDue()
    assertTrue(screen.taps.isEmpty())
    assertEquals(listOf(ChatGptHandoffDriver.Event.ALREADY_SENT), events)
    assertOver()
  }

  @Test fun `an accepted click is never followed by a tap`() {
    screen.box = query
    arm()
    clock.runDue()
    assertTrue(screen.taps.isEmpty())
  }

  @Test fun `a refused tap ends the attempt with the query left for the person`() {
    screen.box = query
    screen.clickWorks = false
    screen.tapWorks = false
    arm()
    clock.advance(5_000)
    assertEquals(1, screen.clicks)
    assertEquals(1, screen.taps.size)
    assertEquals(listOf(ChatGptHandoffDriver.Event.CLICK_FAILED), events)
    assertEquals(query, screen.box)
    assertOver()
  }

  @Test fun `a continuous burst of events cannot starve the send, and one look is scheduled at a time`() {
    screen.visible = false
    arm()
    var sentAt = -1L
    clock.advance(4_000, each = {
      if (clock.time == 600L) { screen.visible = true; screen.box = query }
      driver.kick()
      if (sentAt < 0 && screen.clicks > 0) sentAt = clock.time
    })
    assertEquals(1, screen.clicks)
    assertTrue("sent at $sentAt", sentAt in 600L..(600L + ChatGptHandoffDriver.POLL_STARTING_MS))
    assertEquals(1, clock.maxScheduled)
    assertOver()
  }

  @Test fun `an event brings the next look forward`() {
    screen.visible = false
    arm()
    clock.runDue()
    screen.visible = true
    screen.box = query
    driver.kick()
    clock.advance(ChatGptHandoffDriver.EVENT_MS)
    assertEquals(1, screen.clicks)
  }

  @Test fun `with the automatic send off the query is left ready and Send is never touched`() {
    arm(autoSend = false)
    clock.advance(5_000)
    assertEquals(listOf(query), screen.writes)
    assertEquals(0, screen.clicks)
    assertTrue(screen.taps.isEmpty())
    assertEquals(listOf(ChatGptHandoffDriver.Event.PREPARED), events)
    assertOver()
  }

  @Test fun `a screenshot waits until the image is in the composer`() {
    screen.box = query
    arm(image = true)
    clock.advance(4_000)
    assertEquals(0, screen.clicks)
    screen.image = true
    screen.sendEnabled = false
    clock.advance(1_000)
    assertEquals(0, screen.clicks)
    screen.sendEnabled = true
    clock.advance(100)
    assertEquals(1, screen.clicks)
    assertOver()
  }

  @Test fun `a screenshot whose image never arrives is left for the person at the deadline`() {
    screen.box = query
    arm(image = true)
    clock.advance(ChatGptHandoff.IMAGE_WINDOW_MS + 500)
    assertEquals(0, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.NO_SEND), events)
    assertOver()
  }

  @Test fun `a query longer than 512 characters is read and sent whole`() {
    val long = buildString { repeat(30) { append("Paso $it: `val x = mapOf(\"ñ\" to 'ü')` — «comillas» 🚀\n") } }
    assertTrue(long.length > 1_000)
    arm(text = long)
    clock.advance(2_000)
    assertEquals(listOf(long), screen.writes)
    assertTrue(screen.lastLimit >= long.length)
    assertEquals(1, screen.clicks)
  }

  @Test fun `an identical question in the history is not taken for the new one`() {
    screen.history = 1
    arm()
    clock.advance(2_000)
    assertEquals(listOf(query), screen.writes)
    assertEquals(1, screen.clicks)
  }

  @Test fun `a query that went out by itself is never written again`() {
    arm()
    clock.advance(200)
    // ChatGPT sent the shared text before Insto wrote anything: a new copy, the box empty.
    screen.history = 1
    clock.advance(3_000)
    assertTrue(screen.writes.isEmpty())
    assertEquals(0, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.ALREADY_SENT), events)
    assertOver()
  }

  @Test fun `a query seen in the box and then gone is not written again`() {
    screen.box = query
    screen.sendEnabled = false
    arm()
    clock.advance(300)
    screen.box = null
    clock.advance(3_000)
    assertTrue(screen.writes.isEmpty())
    assertEquals(0, screen.clicks)
    assertOver()
  }

  @Test fun `an explicit write failure is retried once, then left`() {
    screen.writeWorks = false
    arm()
    clock.advance(5_000)
    assertEquals(ChatGptHandoffDriver.MAX_WRITES, screen.writes.size)
    assertEquals(0, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.WRITE_FAILED), events)
    assertOver()
  }

  @Test fun `a write that fails once and works the second time is sent`() {
    var first = true
    screen.writeWorks = false
    arm()
    clock.advance(5_000, each = {
      if (screen.writes.size == 1 && first) { first = false; screen.writeWorks = true }
    })
    assertEquals(2, screen.writes.size)
    assertEquals(1, screen.clicks)
  }

  @Test fun `a write that never shows is not repeated past its bound`() {
    screen.writeShows = false
    arm()
    clock.advance(10_000)
    assertEquals(ChatGptHandoffDriver.MAX_WRITES, screen.writes.size)
    assertEquals(0, screen.clicks)
    assertOver()
  }

  @Test fun `an older attempt never clicks for a newer request`() {
    val first = arm(text = "primera")
    screen.box = "segunda"
    // A new request armed before the first attempt looked; its own start comes later.
    val second = ChatGptHandoff.arm("segunda", autoSend = true, now = clock.now(), requiresImage = false)
    clock.runDue()
    assertEquals(0, screen.clicks)
    assertFalse(driver.active)
    assertEquals(second, ChatGptHandoff.pending)
    driver.start(second.id)
    clock.runDue()
    assertEquals(1, screen.clicks)
    assertFalse(ChatGptHandoff.end(first.id))
  }

  @Test fun `a new request replaces the attempt in progress`() {
    screen.visible = false
    arm(text = "primera")
    clock.advance(500)
    arm(text = "segunda")
    assertEquals(1, clock.tasks.size)
    screen.visible = true
    screen.box = "segunda"
    clock.advance(500)
    assertEquals(1, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.CLICKED), events)
  }

  @Test fun `the person's own touch gives them control, Insto's own write does not`() {
    screen.sendEnabled = false
    arm()
    clock.advance(ChatGptHandoffDriver.SETTLE_MS + 100)
    assertEquals(1, screen.writes.size)
    // The click event right after Insto's write is its own.
    driver.tookOver()
    assertTrue(driver.active)
    clock.advance(ChatGptHandoffDriver.OWN_ACTION_MS + 100)
    driver.tookOver()
    assertFalse(driver.active)
    screen.sendEnabled = true
    clock.advance(5_000)
    assertEquals(0, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.TAKEN_OVER), events)
    assertOver()
  }

  @Test fun `leaving ChatGPT after it showed the composer gives the person control`() {
    screen.sendEnabled = false
    screen.box = query
    arm()
    clock.advance(300)
    screen.visible = false
    clock.advance(ChatGptHandoffDriver.LEFT_MS + 300)
    screen.visible = true
    screen.sendEnabled = true
    clock.advance(1_000)
    assertEquals(0, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.TAKEN_OVER), events)
  }

  @Test fun `the deadline ends a wait that never finds the composer`() {
    screen.composer = false
    arm()
    clock.advance(ChatGptHandoff.WINDOW_MS + 500)
    assertEquals(listOf(ChatGptHandoffDriver.Event.NO_COMPOSER), events)
    assertOver()
  }

  @Test fun `stopping the service drops the scheduled look and the handoff`() {
    screen.visible = false
    arm()
    clock.advance(300)
    driver.stop()
    assertOver()
    screen.visible = true
    screen.box = query
    driver.kick()
    clock.advance(2_000)
    assertEquals(0, screen.clicks)
  }

  @Test fun `after the send, more events and looks never send again`() {
    screen.box = query
    arm()
    clock.runDue()
    screen.box = query
    repeat(20) { driver.kick(); driver.tookOver() }
    clock.advance(5_000)
    assertEquals(1, screen.clicks)
    assertEquals(listOf(ChatGptHandoffDriver.Event.CLICKED), events)
  }

  @Test fun `a lost handoff (closed pill, finished elsewhere) stops the attempt at its next look`() {
    screen.visible = false
    val pending = arm()
    clock.advance(300)
    ChatGptHandoff.end(pending.id)
    screen.visible = true
    screen.box = query
    clock.advance(1_000)
    assertEquals(0, screen.clicks)
    assertFalse(driver.active)
  }

  @Test fun `a Send found only by its place is clicked once two looks agree`() {
    screen.box = query
    screen.unlabelledSend = true
    screen.sendBounds = UiNode.Box(920, 1960, 1000, 2040)
    arm()
    clock.runDue()
    assertEquals("not at the first look", 0, screen.clicks)
    clock.advance(ChatGptHandoffDriver.POLL_FAST_MS)
    assertEquals(1, screen.clicks)
    assertTrue(traces.single().sendByPosition)
    assertOver()
  }

  @Test fun `a Send found by its place that moves between looks is not clicked yet`() {
    screen.box = query
    screen.unlabelledSend = true
    screen.sendBounds = UiNode.Box(920, 1960, 1000, 2040)
    arm()
    clock.runDue()
    screen.sendBounds = UiNode.Box(930, 1960, 1010, 2040)
    clock.advance(ChatGptHandoffDriver.POLL_FAST_MS)
    assertEquals(0, screen.clicks)
    clock.advance(ChatGptHandoffDriver.POLL_FAST_MS)
    assertEquals(1, screen.clicks)
  }

  @Test fun `every attempt leaves one trace with times and structure, without the query`() {
    screen.visible = false
    arm()
    clock.advance(400)
    screen.visible = true
    screen.box = query
    clock.advance(400)
    val trace = traces.single()
    assertEquals(ChatGptHandoffDriver.Event.CLICKED, trace.event)
    assertTrue(trace.windowMs!! in 400L..600L)
    assertEquals(trace.windowMs, trace.matchedMs)
    assertFalse(trace.sendByPosition)
    val text = ChatGptTraceStore.format(trace, "1.2026.350", device = "motorola edge", android = "16 (API 36)")
    assertFalse(text, text.contains(query))
    assertTrue(text, text.contains("Resultado: clic de accesibilidad en Enviar aceptado"))
    assertTrue(text, text.contains("← Enviar"))
    assertTrue(text, text.contains("Lectura de la ventana de ChatGPT: nodos"))
  }

  @Test fun `a failed attempt says why in its trace`() {
    screen.box = query
    screen.sendEnabled = false
    arm()
    clock.advance(ChatGptHandoff.WINDOW_MS + 500)
    assertEquals(ChatGptHandoffDriver.Event.NO_SEND, traces.single().event)
    assertTrue(ChatGptTraceStore.format(traces.single(), "x", "y", "z").contains("no se encontró el botón Enviar habilitado"))
  }

  @Test fun `a trace of a window never found says which windows Android listed`() {
    screen.visible = false
    arm()
    clock.advance(ChatGptHandoff.WINDOW_MS + 500)
    val trace = traces.single()
    assertEquals(ChatGptHandoffDriver.Event.NO_WINDOW, trace.event)
    assertEquals(0, trace.looksWithWindow)
    assertTrue(trace.looksWithout > 10)
    val text = ChatGptTraceStore.format(trace, "x", "y", "z")
    assertTrue(text, text.contains("Última mirada sin ChatGPT, ventanas: app com.android.launcher3"))
    assertTrue(text, text.contains("(ChatGPT no estuvo en primer plano)"))
  }

  @Test fun `an accepted click is confirmed only when the query shows in the conversation`() {
    screen.box = query
    arm()
    clock.runDue()
    assertNull("not yet looked", traces.single().observation)
    clock.advance(ChatGptHandoffDriver.VERIFY_POLL_MS)
    assertEquals(listOf(ChatGptHandoffDriver.Observation.IN_CONVERSATION), observations)
    val trace = traces.single()
    assertEquals(ChatGptHandoffDriver.Observation.IN_CONVERSATION, trace.observation)
    assertEquals(true, trace.clickAccepted)
    assertTrue(trace.sendFoundMs != null && trace.clickMs != null && trace.observedMs!! >= trace.clickMs!!)
    assertTrue(trace.id.isNotEmpty())
    assertOver()
  }

  @Test fun `an accepted click that ChatGPT ignores is never sent again, only reported`() {
    screen.box = query
    screen.clickSends = false
    arm()
    clock.runDue()
    repeat(10) { driver.kick() }
    clock.advance(ChatGptHandoffDriver.VERIFY_MS + 1_000)
    assertEquals(1, screen.clicks)
    assertTrue(screen.taps.isEmpty())
    assertEquals(0, screen.writes.size)
    assertEquals(listOf(ChatGptHandoffDriver.Event.CLICKED), events)
    assertEquals(listOf(ChatGptHandoffDriver.Observation.STILL_IN_BOX), observations)
    val text = ChatGptTraceStore.format(traces.single(), "x", "y", "z")
    assertTrue(text, text.contains("la consulta siguió en la caja"))
    assertFalse(text, text.contains(query))
    assertOver()
  }

  @Test fun `leaving ChatGPT right after the click leaves the send unverified, not failed`() {
    screen.box = query
    screen.clickSends = false
    arm()
    clock.runDue()
    screen.visible = false
    clock.advance(ChatGptHandoffDriver.VERIFY_MS + 500)
    assertEquals(listOf(ChatGptHandoffDriver.Observation.NOT_VISIBLE), observations)
    assertEquals(1, screen.clicks)
    assertOver()
  }

  @Test fun `a new request cuts the check short and is sent on its own`() {
    screen.box = query
    screen.clickSends = false
    arm()
    clock.runDue()
    screen.box = "segunda"
    arm(text = "segunda")
    assertEquals(listOf(ChatGptHandoffDriver.Observation.INTERRUPTED), observations)
    clock.runDue()
    assertEquals(2, screen.clicks)
    assertEquals(2, traces.size)
  }

  @Test fun `the tap's late answer is added to the same trace`() {
    screen.box = query
    screen.clickWorks = false
    arm()
    clock.runDue()
    clock.advance(100)
    screen.tapDone?.invoke(true)
    val trace = traces.single()
    assertEquals(ChatGptHandoffDriver.Event.GESTURE, trace.event)
    assertEquals(false, trace.clickAccepted)
    assertEquals(true, trace.gestureCompleted)
    assertTrue(trace.gestureMs != null && trace.gestureDoneMs!! >= trace.gestureMs!!)
    assertEquals(1, screen.taps.size)
    assertOver()
  }

  @Test fun `the history keeps the last thirty attempts, one entry per attempt, without texts`() {
    var entries = emptyList<ChatGptTraceStore.Entry>()
    repeat(ChatGptTraceStore.MAX + 5) {
      entries = ChatGptTraceStore.rotate(entries, ChatGptTraceStore.Entry("id$it", it * 1_000L, "informe $it", "línea $it"))
    }
    assertEquals(ChatGptTraceStore.MAX, entries.size)
    assertEquals("id5", entries.first().id)
    entries = ChatGptTraceStore.rotate(entries, ChatGptTraceStore.Entry("id34", 99_000L, "actualizado", "línea nueva"))
    assertEquals(ChatGptTraceStore.MAX, entries.size)
    assertEquals("actualizado", entries.last().report)
    assertEquals(entries, ChatGptTraceStore.decode(ChatGptTraceStore.encode(entries)))
    val shared = ChatGptTraceStore.history(entries)
    assertTrue(shared, shared.startsWith("actualizado"))
    assertTrue(shared, shared.contains("Intentos anteriores (29 de los últimos 30"))
    screen.box = query
    arm()
    clock.runDue()
    clock.advance(ChatGptHandoffDriver.VERIFY_MS)
    val line = ChatGptTraceStore.line(traces.single(), "1.2026.350", "16")
    assertFalse(line, line.contains(query))
    assertTrue(line, line.contains("consulta vista en la conversación"))
  }
}
