package com.example.phone.nowcast

import com.example.phone.DurableFiles
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The files of what «Lluvia inminente» records (1.118.0), compressed, in `noBackupFilesDir`: the last hours and one file
 * per episode. They have no coordinates and never leave the phone. One thread at a time: its caller holds the lock.
 */
class NowcastRecorder(folder: File) {
  private val dir = File(folder, DIR)
  private val recent = File(dir, RECENT)
  private fun file(id: Long) = File(dir, "$id$EPISODE")

  /** What cannot be read is begun again: it is only a measurement. */
  fun recording(): NowcastRecording = if (!recent.isFile) NowcastRecording() else runCatching { NowcastRecording.decode(read(recent)) }.getOrElse { NowcastRecording() }

  fun episode(id: Long): NowcastEpisode? = file(id).takeIf { it.isFile }?.let { runCatching { NowcastEpisode.decode(read(it)) }.getOrNull() }
  fun ids(): List<Long> = dir.list().orEmpty().filter { it.endsWith(EPISODE) }.mapNotNull { it.removeSuffix(EPISODE).toLongOrNull() }.sorted()
  fun episodes(): List<NowcastEpisode> = ids().mapNotNull(::episode)
  /** How many of the files cannot be read (1.125.0). */
  fun damaged(): Int = ids().count { episode(it) == null } + if (recent.isFile && runCatching { NowcastRecording.decode(read(recent)) }.isFailure) 1 else 0
  fun bytes(): Long = dir.listFiles().orEmpty().sumOf { it.length() }

  /** Saves [recording] and the episode that ended, settles the ones nobody will say anything else about, and lets the oldest go. */
  fun save(recording: NowcastRecording, closed: NowcastEpisode?, now: Long): NowcastRecording {
    dir.mkdirs()
    if (closed != null) write(file(closed.id), closed.encode())
    fun NowcastRecording.settle(id: Long) = episode(id)?.let(::settled) ?: copy(unsettled = unsettled - id)
    var next = recording
    recording.unsettled.filter { now - it.value > NowcastRecording.SETTLED }.keys.forEach { next = next.settle(it) }
    val sizes = ids().associateWith { file(it).length() }
    for (id in NowcastRecording.excess(sizes, NowcastRecording.BYTES - RECENT_ROOM)) {
      if (id in next.unsettled) next = next.settle(id)
      file(id).delete()
    }
    write(recent, next.encode())
    return next
  }

  /** What the person said of the rain of [at], in the episode it belongs to: the one where its record was made, at [id]. */
  fun said(id: Long, at: Long, rained: Boolean) {
    val said = NowcastSaid(at, rained)
    fun List<NowcastSaid>.with() = filterNot { NowcastRecording.same(it.at, at) } + said
    val now = recording()
    now.open?.takeIf { id > it.since && id in it.from..it.until }?.let { return write(recent, now.copy(open = it.copy(said = it.said.with())).encode()) }
    val episode = now.unsettled.keys.sortedDescending().firstNotNullOfOrNull { episode(it)?.takeIf { kept -> kept.frames.isNotEmpty() && id > kept.since && id in kept.frames.first().at..kept.until } } ?: return
    write(file(episode.id), episode.copy(said = episode.said.with()).encode())
  }

  fun clear(): Boolean = !dir.exists() || dir.deleteRecursively()

  private fun read(file: File) = GZIPInputStream(file.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
  private fun write(file: File, text: String) = DurableFiles.commit(file, java.io.ByteArrayOutputStream().also { bytes -> GZIPOutputStream(bytes).use { it.write(text.toByteArray()) } }.toByteArray())

  companion object {
    const val DIR = "rain-recordings"
    private const val RECENT = "recent.json.gz"
    private const val EPISODE = ".episode.json.gz"
    /** What the last hours take, out of [NowcastRecording.BYTES]. */
    private const val RECENT_ROOM = 256 * 1024L
  }
}
