package com.example.phone.nowcast

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.phone.DurableFiles
import com.example.phone.ProviderHttp
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import org.json.JSONObject

enum class RadarError(val text: String) {
  NETWORK("No hubo conexión con el radar o tardó demasiado."),
  SERVER("El sitio del radar tuvo un error."),
  UNREADABLE("El radar envió una imagen que no se pudo leer."),
}

/** Why the radar says nothing. Only for the settings: for the rules they are all the same. */
enum class RadarGap { OUT_OF_REACH, LEARNING, OLD, NO_PREVIOUS, NO_MOTION, HIDDEN, FAILED }

/**
 * What the radar said in a check. Never where the phone was. [view] NONE is «no data», never «no rain».
 * [frameAt]: the newest image read; [learned]: dry images behind the mask, up to [RadarClutter.NEEDED].
 */
data class RadarNote(
  val at: Long,
  /** Null when no radar reaches the place. */
  val radar: String?,
  val view: View = View.NONE,
  val startAt: Long = 0L,
  val frameAt: Long = 0L,
  val learned: Int = 0,
  val gap: RadarGap? = null,
  val error: RadarError? = null,
  val errorAt: Long = 0L,
  val quality: RadarQuality = RadarQuality.NONE,
  /** The part of the sky that matters it can see, in percent; null when nothing was read. */
  val known: Int? = null,
  /** Where its rain goes, in pixels per minute; null when it could not be measured or there is none. */
  val east: Double? = null,
  val south: Double? = null,
  /** It was hardly asked on purpose: at the calm pace on a metered connection (1.119.0). */
  val sparse: Boolean = false,
  /** Only for the shadow (1.121.0): nothing that warns, trusts, paces or shows looks at it. */
  val neighbors: Neighbors? = null,
) {
  enum class View { ARRIVAL, DRY, NONE }

  /** What the same images say when the square around the place is widened, because fixed echoes hide too much of it. */
  data class Neighbors(val view: View, val startAt: Long = 0L, val quality: RadarQuality = RadarQuality.NONE, val known: Int = 0) {
    fun json(): JSONObject = JSONObject().put("view", view.name).put("start", startAt).put("quality", quality.name).put("known", known)

    companion object {
      fun of(o: JSONObject) = Neighbors(View.entries.firstOrNull { it.name == o.optString("view") } ?: View.NONE, o.optLong("start"),
        RadarQuality.entries.firstOrNull { it.name == o.optString("quality") } ?: RadarQuality.NONE, o.optInt("known"))
    }
  }

  /** As if [neighbors] were what it said, when there is such a reading; as it is when there is not. */
  fun widened(): RadarNote = neighbors?.let { copy(view = it.view, startAt = it.startAt, quality = it.quality, known = it.known, neighbors = null) } ?: this

  /**
   * Whether it could be read, for the count of each source; null when it had nothing to answer: out of reach, still
   * learning, or [sparse], when it is not asked on purpose.
   */
  fun available(): Boolean? = when {
    radar == null || gap == RadarGap.LEARNING || sparse && gap == RadarGap.OLD -> null
    else -> view != View.NONE || gap == RadarGap.NO_MOTION || gap == RadarGap.HIDDEN
  }

  /** Good enough to weigh in something besides its own record: the one criterion for everything the radar decides but its own notice, which asks for a high one. */
  val trusted: Boolean get() = quality == RadarQuality.HIGH || quality == RadarQuality.MEDIUM

  /** For a record of the log; null without a radar. */
  fun said(): NowcastLog.RadarSaid? = radar?.let {
    NowcastLog.RadarSaid(it, view, startAt, if (frameAt > 0) ((at - frameAt) / MINUTE).toInt() else null, quality)
  }

  fun json(): JSONObject = JSONObject().put("at", at).put("radar", radar).put("view", view.name).put("start", startAt).put("frame", frameAt)
    .put("learned", learned).put("gap", gap?.name).put("error", error?.name).put("errorAt", errorAt)
    .put("quality", quality.name).put("known", known).put("east", east).put("south", south).put("sparse", sparse)
    .put("neighbors", neighbors?.json())

  companion object {
    fun of(o: JSONObject) = RadarNote(o.getLong("at"), if (o.has("radar")) o.getString("radar") else null,
      View.entries.firstOrNull { it.name == o.optString("view") } ?: View.NONE, o.optLong("start"), o.optLong("frame"), o.optInt("learned"),
      RadarGap.entries.firstOrNull { it.name == o.optString("gap") }, RadarError.entries.firstOrNull { it.name == o.optString("error") }, o.optLong("errorAt"),
      // Up to 1.117.0 it was not measured.
      RadarQuality.entries.firstOrNull { it.name == o.optString("quality") } ?: RadarQuality.NONE, if (o.has("known")) o.getInt("known") else null,
      if (o.has("east")) o.getDouble("east") else null, if (o.has("south")) o.getDouble("south") else null,
      // Up to 1.118.0 it did not say, and the calm pace hardly asked on any connection.
      o.optBoolean("sparse", o.optString("gap") == RadarGap.OLD.name),
      // Up to 1.120.0 there was no second reading.
      o.optJSONObject("neighbors")?.let(Neighbors::of))
  }
}

/**
 * The public viewer of SINARAME, Argentina's radar network, as a second source of the trial (docs/WEATHER-SMN.md): one
 * bounded GET per image, six seconds in all, no redirects and no retries. The address names a radar and a time, never
 * the phone's place. It keeps, in [folder], a mask per radar and the images of the last hour; nothing stays in memory.
 */
class SinarameRadar(
  private val folder: File,
  /** Runs the block that writes, or returns false when the feature was turned off meanwhile. */
  private val save: (() -> Unit) -> Boolean = { it(); true },
  /** How many images arrived and their bytes. */
  private val downloaded: (Int, Long) -> Unit = { _, _ -> },
  private val decode: (ByteArray) -> IntArray? = ::pixels,
  private val transport: Interceptor? = null,
  /** On a metered connection the calm pace downloads one image every [RadarSlots.CALM_EVERY] (1.119.0). */
  private val metered: () -> Boolean = { false },
) {
  private class Fetched(val slot: Long, val bytes: ByteArray)
  private sealed interface Answer {
    class Frame(val bytes: ByteArray) : Answer
    /** 404: that image does not exist, yet or ever. */
    data object Missing : Answer
    class Failed(val error: RadarError) : Answer
  }

  /**
   * The nearest radar and, when it is still learning or has no images to use, the second one within reach (1.118.0): never
   * more than two, in the same six seconds, and never both in one answer.
   */
  suspend fun look(point: WeatherPoint, attentive: Boolean, now: Long): RadarNote {
    val sites = RadarSites.near(point)
    val sparse = !attentive && metered()
    val site = sites.firstOrNull() ?: return RadarNote(now, null, gap = RadarGap.OUT_OF_REACH)
    var first: RadarNote? = null
    return withTimeoutOrNull(TOTAL_MILLIS) {
      withContext(Dispatchers.Default) {
        coroutineScope {
          val spare = sites.getOrNull(1)
          // It is known beforehand that the first one will say nothing: both are asked at once.
          val second = spare?.takeIf { !clutter(site.id).learned }?.let { async { look(it, point, sparse, now) } }
          val note = look(site, point, sparse, now).also { first = it }
          // A radar that has learned and is hardly asked, on purpose, is not replaced by another.
          val useless = note.view == RadarNote.View.NONE && note.gap in USELESS && (!sparse || note.gap == RadarGap.LEARNING)
          val other = if (!useless) null else second?.await() ?: spare?.takeIf { second == null }?.let { look(it, point, sparse, now) }
          other?.takeIf { it.view != RadarNote.View.NONE } ?: note
        }
      }
    } ?: first ?: RadarNote(now, site.id, gap = RadarGap.FAILED, error = RadarError.NETWORK, errorAt = now)
  }

  private suspend fun look(site: RadarSite, point: WeatherPoint, sparse: Boolean, now: Long): RadarNote = coroutineScope {
    val clutter = clutter(site.id)
    val slots = RadarSlots.wanted(clutter.read, clutter.learned, sparse, now)
    var error: RadarError? = null
    val fetched = ArrayList<Fetched>()
    val missing = ArrayList<Long>()
    fun take(slot: Long, answer: Answer) = synchronized(fetched) {
      when (answer) {
        is Answer.Frame -> { fetched += Fetched(slot, answer.bytes); true }
        is Answer.Failed -> { error = answer.error; false }
        Answer.Missing -> { missing += slot; false }
      }
    }
    // What arrived in time is used even when another image did not.
    withTimeoutOrNull(DOWNLOAD_MILLIS) {
      val turns = Semaphore(if (clutter.learned) slots.size.coerceAtLeast(1) else LEARN_AT_ONCE)
      if (!sparse || !clutter.learned) slots.map { slot -> async { turns.withPermit { take(slot, fetch(site.id, slot)) } } }.awaitAll()
      else for (slot in slots) if (take(slot, fetch(site.id, slot))) break
      true
    } ?: synchronized(fetched) { error = RadarError.NETWORK }
    val arrived = synchronized(fetched) { fetched.sortedBy { it.slot } }
    val never = if (clutter.learned) emptyList() else synchronized(fetched) { missing.filter { now - it > RadarSlots.LATE } }
    if (arrived.isNotEmpty()) downloaded(arrived.size, arrived.sumOf { it.bytes.size.toLong() })

    val levels = RadarLevels()
    val good = ArrayList<Fetched>()
    for (frame in arrived) {
      ensureActive()
      val image = decode(frame.bytes)?.let(levels::read)
      if (image == null) error = RadarError.UNREADABLE
      val usable = image?.takeUnless(RadarReading::useless)
      clutter.note(frame.slot, usable)
      if (usable != null) good += frame
    }
    never.forEach { clutter.note(it, null) }
    val mask = clutter.mask()
    val bytes = if (arrived.isEmpty() && never.isEmpty()) null else clutter.encode()
    ensureActive()
    // One radar at a time: what is left half written by the other one looks like a file to delete.
    val kept = synchronized(saving) { save {
      good.filter { now - it.slot <= KEEP_FRAMES }.forEach { DurableFiles.commit(File(frames(), "${site.id}-${it.slot}.png"), it.bytes) }
      frames().listFiles().orEmpty().filter { file -> slot(file)?.let { now - it !in 0..KEEP_FRAMES } ?: true }.forEach { it.delete() }
      if (bytes != null) DurableFiles.commit(maskFile(site.id), bytes)
      maskFile(site.id).setLastModified(now)
      masks().listFiles().orEmpty().filter { it.name.endsWith(MASK) }.sortedByDescending { it.lastModified() }.drop(MAX_MASKS).forEach { it.delete() }
    } }
    val note = RadarNote(now, site.id, frameAt = clutter.lastFrameAt, learned = minOf(clutter.dry, RadarClutter.NEEDED), error = error,
      errorAt = if (error != null) now else 0L, sparse = sparse)
    if (!kept) return@coroutineScope note.copy(gap = RadarGap.FAILED)
    if (mask == null) return@coroutineScope note.copy(gap = RadarGap.LEARNING)
    val saved = frames().listFiles().orEmpty().filter { it.name.startsWith("${site.id}-") }.mapNotNull { file -> slot(file)?.let { it to file } }.toMap(HashMap())
    // Up to 1.120.0 an empty image was kept: the next one [pick] gives is used instead. The image is null when it cannot be read.
    fun image(pick: () -> Long?): Pair<Long, ByteArray?>? {
      while (true) {
        ensureActive()
        val slot = pick() ?: return null
        val read = decode(saved.getValue(slot).readBytes())?.let(levels::read)
        if (read == null || !RadarReading.useless(read)) return slot to read?.let { RadarReading.clean(it, mask) }
        saved -= slot
      }
    }
    val (latest, after) = image { saved.keys.maxOrNull()?.takeIf { now - it in 0..RadarReading.FRAME_AGE } } ?: return@coroutineScope note.copy(gap = RadarGap.OLD)
    val (earlier, before) = image { RadarReading.previous(saved.keys, latest) } ?: return@coroutineScope note.copy(gap = RadarGap.NO_PREVIOUS)
    if (after == null || before == null) return@coroutineScope note.copy(gap = RadarGap.FAILED)
    ensureActive()
    val seen = RadarReading.look(before, earlier, after, latest, site, point, now)
    val said = when (val outlook = seen.outlook) {
      is RadarOutlook.Arrival -> note.copy(view = RadarNote.View.ARRIVAL, startAt = outlook.startAt)
      RadarOutlook.Dry -> note.copy(view = RadarNote.View.DRY)
      RadarOutlook.Unknown -> note.copy(gap = if (seen.known < RadarReading.KNOWN_WINDOW) RadarGap.HIDDEN else RadarGap.NO_MOTION)
    }
    val inRow = generateSequence(latest) { it - RadarSlots.STEP }.takeWhile { it in saved }.count()
    fun quality(view: RadarNote.View, look: RadarReading.Look) = RadarQuality.of(view, now - latest, look.known, look.correlation, inRow)
    val neighbors = seen.neighbors?.let { wide ->
      val view = when (wide.outlook) { is RadarOutlook.Arrival -> RadarNote.View.ARRIVAL; RadarOutlook.Dry -> RadarNote.View.DRY; RadarOutlook.Unknown -> RadarNote.View.NONE }
      RadarNote.Neighbors(view, (wide.outlook as? RadarOutlook.Arrival)?.startAt ?: 0L, quality(view, wide), (wide.known * 100).toInt())
    }
    said.copy(frameAt = latest, east = seen.motion?.x, south = seen.motion?.y, known = (seen.known * 100).toInt(), quality = quality(said.view, seen), neighbors = neighbors)
  }

  /** The cores in the images already here, for the shadow: it downloads nothing. */
  suspend fun cells(radar: String, point: WeatherPoint, now: Long): RadarCells.Outlook = withContext(Dispatchers.Default) {
    val site = RadarSites.all.firstOrNull { it.id == radar } ?: return@withContext RadarCells.Outlook.Unknown
    val mask = clutter(radar).mask() ?: return@withContext RadarCells.Outlook.Unknown
    val saved = frames().listFiles().orEmpty().filter { it.name.startsWith("$radar-") }.mapNotNull { file -> slot(file)?.let { it to file } }
      .filter { now - it.first in 0..RadarReading.FRAME_AGE + 30 * MINUTE }.sortedBy { it.first }.takeLast(CELL_FRAMES)
    if (saved.isEmpty() || now - saved.last().first > RadarReading.FRAME_AGE) return@withContext RadarCells.Outlook.Unknown
    val levels = RadarLevels()
    val images = saved.map { (at, file) ->
      ensureActive()
      val read = decode(file.readBytes())?.let(levels::read)?.takeUnless(RadarReading::useless) ?: return@withContext RadarCells.Outlook.Unknown
      RadarCells.Frame(at, RadarReading.clean(read, mask))
    }
    ensureActive()
    RadarCells.look(images, site, point, now)
  }

  /**
   * The newest image already here around [point], for the card (1.120.0): it downloads nothing. The radar of [note] goes first;
   * of the others within reach, the nearest with something to show. While a radar learns, its image is not shown.
   */
  suspend fun picture(point: WeatherPoint, note: RadarNote?, now: Long): RadarPicture.Look = withContext(Dispatchers.Default) {
    val sites = RadarSites.near(point).sortedBy { it.id != note?.radar }
    if (sites.isEmpty()) return@withContext RadarPicture.Look.Nothing(RadarPicture.OUT_OF_REACH)
    val whys = sites.map { site ->
      ensureActive()
      val mask = clutter(site.id).mask() ?: return@map RadarPicture.learning(site.id)
      val (at, file) = File(folder, FRAMES_DIR).listFiles().orEmpty().filter { it.name.startsWith("${site.id}-") }.mapNotNull { file -> slot(file)?.let { it to file } }
        .filter { now - it.first in 0..RadarReading.FRAME_AGE }.maxByOrNull { it.first } ?: return@map RadarPicture.old(site.id)
      // A check may delete it meanwhile.
      val levels = runCatching { decode(file.readBytes()) }.getOrNull()?.let(RadarLevels()::read)?.takeUnless(RadarReading::useless) ?: return@map RadarPicture.FAILED
      ensureActive()
      return@withContext RadarPicture.Look.Seen(RadarPicture.of(site, point, at, RadarReading.clean(levels, mask), note, now))
    }
    RadarPicture.Look.Nothing(whys.first())
  }

  private suspend fun fetch(radar: String, slot: Long): Answer = try {
    val response = ProviderHttp.bounded("GET", RadarSlots.url(radar, slot), mapOf("Accept" to "image/png"), null, LIMITS, MAX_BYTES, transport,
      retainErrorStatus = true)
    when (response.code) {
      200 -> Answer.Frame(response.body)
      404 -> Answer.Missing
      else -> Answer.Failed(RadarError.SERVER)
    }
  } catch (error: CancellationException) {
    throw error
  } catch (_: ProviderHttp.ResponseTooLarge) {
    Answer.Failed(RadarError.UNREADABLE)
  } catch (_: Exception) {
    Answer.Failed(RadarError.NETWORK)
  }

  private val saving = Any()
  private fun masks() = File(folder, MASKS_DIR).apply { mkdirs() }
  private fun frames() = File(folder, FRAMES_DIR).apply { mkdirs() }
  private fun maskFile(radar: String) = File(masks(), radar + MASK)
  private fun slot(file: File): Long? = file.name.takeIf { it.endsWith(".png") }?.substringAfter('-')?.substringBefore('.')?.toLongOrNull()

  /** A missing or damaged mask is learned again. */
  private fun clutter(radar: String): RadarClutter {
    val file = maskFile(radar)
    if (!file.isFile) return RadarClutter()
    return runCatching { RadarClutter.decode(file.readBytes()) }.getOrElse { RadarClutter() }
  }

  companion object {
    const val NAME = "SINARAME"
    /** In `noBackupFilesDir`. */
    const val MASKS_DIR = "rain-radar-masks"
    const val FRAMES_DIR = "rain-radar-frames"
    const val MAX_BYTES = 128 * 1024
    const val MAX_MASKS = 3
    private const val CELL_FRAMES = 4
    private val USELESS = setOf(RadarGap.LEARNING, RadarGap.OLD, RadarGap.NO_PREVIOUS, RadarGap.FAILED)
    private const val MASK = ".mask"
    private const val TOTAL_MILLIS = 6_000L
    private const val DOWNLOAD_MILLIS = 4_500L
    /** While it learns there may be [RadarSlots.LEARN_MOST] images to ask for. */
    private const val LEARN_AT_ONCE = 4
    /** The newest one used is up to 35 minutes old, and its pair up to 30 more. */
    private const val KEEP_FRAMES = 70 * MINUTE
    private val LIMITS = ProviderHttp.Limits(connectMillis = 4_000, writeMillis = 4_000, readMillis = 4_500, callMillis = 4_500)

    /** Turned off: the images go, the masks stay. */
    fun forgetFrames(folder: File) { File(folder, FRAMES_DIR).deleteRecursively() }

    /** The ARGB of a PNG of the expected size, or null. */
    private fun pixels(png: ByteArray): IntArray? {
      val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(png, 0, png.size, size)
      if (size.outWidth != RadarSite.SIZE || size.outHeight != RadarSite.SIZE) return null
      val options = BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = Bitmap.Config.ARGB_8888 }
      val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size, options) ?: return null
      return IntArray(RadarSite.SIZE * RadarSite.SIZE).also { out ->
        bitmap.getPixels(out, 0, RadarSite.SIZE, 0, 0, RadarSite.SIZE, RadarSite.SIZE)
        bitmap.recycle()
      }
    }
  }
}
