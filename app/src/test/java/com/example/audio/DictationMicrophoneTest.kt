package com.example.audio

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.113.0: one microphone for the whole dictation, and every numbered frame in one phrase only, in order. */
class DictationMicrophoneTest {
  private val dir: File = Files.createTempDirectory("insto-dictation").toFile()
  private val open = AtomicInteger()
  private val mostOpen = AtomicInteger()
  private val openings = AtomicInteger()
  private val released = AtomicInteger()
  private val focus: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())
  private val taps: MutableList<Tap> = Collections.synchronizedList(mutableListOf())
  private var beforeClose: () -> Unit = {}
  private var writes: () -> Unit = {}

  @After fun cleanUp() { dir.deleteRecursively() }

  private class Tap : PcmTap {
    val frames: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    @Volatile var ended: Boolean? = null
    override fun onFrame(frame: ShortArray) { frames += frame[1].toInt() }
    override fun onEnd(complete: Boolean) { ended = complete }
  }

  /** Frame i is speech when [script] says so; after the script it waits like a live microphone. */
  private inner class Input(private val script: List<Boolean>, private val silencedAt: Int = Int.MAX_VALUE) : CaptureInput {
    private val stopped = CountDownLatch(1)
    val consumed = CountDownLatch(1)
    @Volatile var index = 0
    init { openings.incrementAndGet(); mostOpen.accumulateAndGet(open.incrementAndGet(), ::maxOf) }
    override val silenced get() = index > silencedAt
    override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
      if (index == script.size) { consumed.countDown(); stopped.await(); return -3 }
      buffer[offset] = if (script[index]) 1 else 0
      buffer[offset + 1] = index.toShort()
      index++
      return size
    }
    override fun stop() = stopped.countDown()
    override fun release() { open.decrementAndGet(); released.incrementAndGet() }
  }

  private fun microphone(maxFrames: Int = 15_000, input: () -> Input) = DictationMicrophone(
    directory = { dir }, openInput = input,
    newDetector = { object : SpeechDetector {
      override fun isSpeech(frame: ShortArray) = frame[0] == 1.toShort()
      override fun close() = Unit
    } },
    newWriter = { file -> object : FrameWriter {
      private val out = DataOutputStream(FileOutputStream(file))
      override fun write(frame: ShortArray) { writes(); out.writeShort(frame[1].toInt()) }
      override fun close() { beforeClose(); out.close() }
    } },
    audioFocus = { focus += it }, maxFrames = maxFrames)

  private fun DictationMicrophone.begin() = assertTrue(start(60_000) { Tap().also { taps += it } }.isSuccess)
  private fun CapturedPhrase.frames(): List<Int>? = finish()?.let { file ->
    DataInputStream(file.inputStream()).use { data -> List((file.length() / 2).toInt()) { data.readShort().toInt() } }
  }
  private fun run(vararg parts: Pair<Boolean, Int>) = parts.flatMap { (speech, count) -> List(count) { speech } }
  private fun CountDownLatch.reached() = assertTrue(await(10, TimeUnit.SECONDS))
  private fun until(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000
    while (!condition()) { check(System.nanoTime() < deadline) { "too long" }; Thread.sleep(1) }
  }

  private fun record(script: List<Boolean>, maxFrames: Int = 15_000): List<List<Int>> {
    val input = Input(script)
    val microphone = microphone(maxFrames) { input }
    microphone.begin()
    input.consumed.reached()
    val phrases = generateSequence(microphone::poll).toList() + microphone.stop()
    val frames = phrases.mapNotNull { it.frames() }
    assertNull(microphone.error)
    until { released.get() == 1 && focus.size == 2 }
    assertEquals(1, openings.get())
    assertEquals(listOf(true, false), focus)
    assertEquals(frames, taps.map { it.frames.toList() }.filter { it.isNotEmpty() })
    assertTrue(taps.filter { it.frames.isNotEmpty() }.all { it.ended == true })
    return frames
  }

  @Test fun everyFrameAcrossThePausesIsInOnePhraseAndInOrder() {
    // Each voice comes back right after the pause that closed the phrase: the frames that used to be missed.
    val pause = false to 60
    val script = run(false to 20, true to 80, pause, true to 60, pause, true to 100, pause, true to 30)
    val phrases = record(script)
    assertEquals(4, phrases.size)
    assertEquals(script.indices.toList(), phrases.flatten())
  }

  @Test fun aLongSilenceBelongsToNoPhraseAndNothingIsRepeated() {
    val script = run(true to 50, false to 4_000, true to 50)
    val phrases = record(script)
    assertEquals(2, phrases.size)
    assertEquals((0 until 50 + 55).toList(), phrases[0])
    val from = 4_050 - FloatingVoiceCapture.PREROLL_FRAMES
    assertEquals((from until script.size).toList(), phrases[1])
  }

  @Test fun aPhraseWithoutPausesIsCutAndTheDictationGoesOn() {
    val script = run(true to 1_050, false to 30, true to 3)
    val phrases = record(script, maxFrames = 250)
    assertEquals(listOf(250, 250, 250, 250, 83), phrases.map { it.size })
    assertEquals(script.indices.toList(), phrases.flatten())
  }

  @Test fun aSlowEncoderDoesNotHoldTheReading() {
    val gate = CountDownLatch(1)
    beforeClose = { gate.await() }
    val input = Input(run(true to 50, false to 60, true to 50, false to 60, true to 20))
    val microphone = microphone { input }
    microphone.begin()
    // Read whole while the first file is still being closed.
    input.consumed.reached()
    gate.countDown()
    assertEquals(input.index, (generateSequence(microphone::poll).toList() + microphone.stop()).sumOf { it.frames()!!.size })
  }

  @Test fun aSilencedMicrophoneEndsKeepingWhatWasSaid() {
    val input = Input(run(true to 200), silencedAt = 100)
    val microphone = microphone { input }
    microphone.begin()
    until { microphone.error != null }
    assertEquals(1, released.get())
    assertEquals((0 until 109).toList(), microphone.poll()!!.frames())
    assertTrue(microphone.stop().all { it.finish() == null })
    assertEquals(listOf(true, false), focus)
  }

  @Test fun anotherDictationWaitsForTheDeviceAndCancellingErasesTheFiles() {
    val first = Input(run(true to 50, false to 60, true to 20))
    var next: () -> Input = { first }
    val microphone = microphone { next() }
    microphone.begin()
    first.consumed.reached()
    var second: Input? = null
    next = { Input(run(true to 20)).also { second = it } }
    microphone.begin()
    until { second != null }
    second!!.consumed.reached()
    microphone.cancel()
    until { released.get() == 2 && dir.listFiles()!!.isEmpty() }
    assertEquals(1, mostOpen.get())
    assertEquals(listOf(true, false, true, false), focus)
    assertNull(microphone.poll())
    assertFalse(microphone.hearing)
  }

  @Test fun stoppingWhileTheDeviceOpensReleasesIt() {
    val opening = CountDownLatch(1); val gate = CountDownLatch(1)
    val microphone = microphone { opening.countDown(); gate.await(); Input(run(true to 50)) }
    microphone.begin()
    opening.reached()
    val left = microphone.stop()
    gate.countDown()
    until { released.get() == 1 && focus.size == 2 }
    assertTrue(left.all { it.finish() == null })
    assertEquals(0, open.get())
  }

  @Test fun aDeviceThatDoesNotOpenSaysSo() {
    val microphone = microphone { throw IOException("busy") }
    microphone.begin()
    until { microphone.error != null }
    assertEquals(PhraseCapture.UNAVAILABLE, microphone.error)
    assertFalse(microphone.opened)
  }

  @Test fun aFullDiskEndsTheDictationAndTheVoiceIsNotForgotten() {
    writes = { throw IOException("ENOSPC") }
    beforeClose = { throw IOException("ENOSPC") }
    val microphone = microphone { Input(run(true to 50, false to 60)) }
    microphone.begin()
    val phrases = mutableListOf<CapturedPhrase>()
    until { microphone.poll()?.let { phrases += it }; phrases.isNotEmpty() }
    assertNull(phrases.single().finish())
    assertTrue(phrases.single().spoken)
    // Live still got it whole.
    assertNotNull(taps.first().frames.takeIf { it.isNotEmpty() })
  }
}
