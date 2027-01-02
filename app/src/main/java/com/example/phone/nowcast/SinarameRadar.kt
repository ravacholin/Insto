package com.example.phone.nowcast

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.phone.DurableFiles
import com.example.phone.ProviderHttp
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.io.InterruptedIOException
import java.util.EnumMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import org.json.JSONObject

enum class RadarError(val text: String) {
  /** Up to 1.123.0, also what now is [TIMEOUT]. */
  NETWORK("No hubo conexión con el sitio del radar."),
  TIMEOUT("El sitio del radar tardó demasiado en responder."),
  SERVER("El sitio del radar tuvo un error."),
  UNREADABLE("El radar envió una imagen que no se pudo leer."),
}

/** Why the radar says nothing. Only for the settings: for the rules they are all the same. [UNPUBLISHED] (1.124.0): the site answered, and the recent images are not there. [CUT] (1.126.0): the run ran out of time, and the site has nothing to do with it. */
enum class RadarGap { OUT_OF_REACH, LEARNING, OLD, UNPUBLISHED, NO_PREVIOUS, NO_MOTION, HIDDEN, FAILED, CUT }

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
  /** It was hardly asked on purpose: from 1.119.0 to 1.123.0, at the calm pace on a metered connection. Only old recordings say so. */
  val sparse: Boolean = false,
  /** Only for the shadow (1.121.0): nothing that warns, trusts, paces or shows looks at it. */
  val neighbors: Neighbors? = null,
  /** The HTTP status behind [error], when the site gave one. */
  val code: Int? = null,
  /** What was behind [error] (1.125.0), only to be told. */
  val fault: NowcastFault? = null,
  /** Until when the way of the rain could be seen (1.126.0). 0: it did not say, as up to 1.125.0. Use [validUntil]. */
  val until: Long = 0L,
) {
  /** Until when what it says holds: after that it knows nothing, which is not that it will be dry. Never beyond [RadarReading.horizon]. */
  val validUntil: Long get() = RadarReading.horizon(at, frameAt).let { if (until > 0) minOf(until, it) else it }
  /** It sees no rain for [moment], and it can see that far. */
  fun dryAt(moment: Long): Boolean = view == View.DRY && moment <= validUntil

  /** [error] with its status: «El sitio del radar tuvo un error (503).». */
  val problem: String? get() = error?.let { if (code == null) it.text else "${it.text.removeSuffix(".")} ($code)." }

  enum class View { ARRIVAL, DRY, NONE }

  /** What the same images say when the square around the place is widened, because fixed echoes hide too much of it. */
  data class Neighbors(val view: View, val startAt: Long = 0L, val quality: RadarQuality = RadarQuality.NONE, val known: Int = 0, val until: Long = 0L) {
    fun json(): JSONObject = JSONObject().put("view", view.name).put("start", startAt).put("quality", quality.name).put("known", known).put("until", until)

    companion object {
      fun of(o: JSONObject) = Neighbors(View.entries.firstOrNull { it.name == o.optString("view") } ?: View.NONE, o.optLong("start"),
        RadarQuality.entries.firstOrNull { it.name == o.optString("quality") } ?: RadarQuality.NONE, o.optInt("known"), o.optLong("until"))
    }
  }

  /** As if [neighbors] were what it said, when there is such a reading; as it is when there is not. */
  fun widened(): RadarNote = neighbors?.let { copy(view = it.view, startAt = it.startAt, quality = it.quality, known = it.known, until = it.until, neighbors = null) } ?: this

  /**
   * Whether it could be read, for the count of each source; null when it had nothing to answer: out of reach, still
   * learning, without time to ask, or [sparse], when it is not asked on purpose.
   */
  fun available(): Boolean? = when {
    radar == null || gap == RadarGap.LEARNING || gap == RadarGap.CUT || sparse && gap == RadarGap.OLD -> null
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
    .put("neighbors", neighbors?.json()).put("code", code).put("fault", fault?.json()).put("until", until)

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
      o.optJSONObject("neighbors")?.let(Neighbors::of), if (o.has("code")) o.getInt("code") else null,
      o.optJSONObject("fault")?.let(NowcastFault::of), o.optLong("until"))
  }
}

/**
 * The public viewer of SINARAME, Argentina's radar network, as a second source of the trial (docs/WEATHER-SMN.md): one
 * bounded GET per image, no redirects and at most [RETRIES] more when something passing went wrong. The address names a radar
 * and a time, never the phone's place. It keeps, in [folder], a mask per radar and the images of the last hour. Whoever asks for
 * the same radar at the same time waits for the first one and finds its images on disk (1.124.0).
 */
class SinarameRadar(
  private val folder: File,
  /** Runs the block that writes, or returns false when the feature was turned off meanwhile. */
  private val save: (() -> Unit) -> Boolean = { it(); true },
  /** What was asked and how it went, once per radar and look. */
  private val report: (RadarReport) -> Unit = {},
  private val decode: (ByteArray) -> IntArray? = ::pixels,
  private val transport: Interceptor? = null,
  /** How each radar has been publishing. */
  private val known: (radar: String) -> RadarHealth = ::RadarHealth,
  /** The day's mobile data is spent: with no rain near, it asks for less. */
  private val spent: () -> Boolean = { false },
  private val patience: Patience = Patience.ALARM,
) {
  /** [total]: for both radars; [download]: for the images of one; [call]: for each request; [spare]: what the first radar may take before the second is asked too. */
  class Patience(val total: Long, val download: Long, val call: Long, val spare: Long, val question: Boolean = false,
    /** It has less than what one request is usually waited for: what does not arrive was cut by Insto, not by the site (1.126.0). */
    val short: Boolean = false) {
    /** The same with [millis] at most in all (1.125.0), always with some left to read what was downloaded. Ask first whether it [fits]. */
    fun within(millis: Long): Patience = if (millis >= total) this else minOf(download, millis - (total - download)).coerceAtLeast(1).let { download ->
      Patience(millis, download, minOf(call, (download * 4 / 5).coerceAtLeast(1)), minOf(spare, download), question, short = download < call) }
    /** Whether [millis] leave something to download with, after what reading takes. */
    fun fits(millis: Long): Boolean = millis - (total - download) >= LEAST

    companion object {
      private const val LEAST = 800L
      /** Next to Rainbow, which has the same seven seconds. */
      val ALARM = Patience(7_000, 5_500, 3_500, 1_500)
      /** A question (1.124.0): its card is already on screen and is completed when this arrives. */
      val QUESTION = Patience(12_000, 10_000, 5_000, 2_000, question = true)
    }
  }
  private class Fetched(val slot: Long, val bytes: ByteArray, val publishedAt: Long?)
  private sealed interface Answer {
    class Frame(val bytes: ByteArray, val publishedAt: Long?) : Answer
    /** 404: that image does not exist, yet or ever. */
    data object Missing : Answer
    class Failed(val failure: RadarReport.Failure, val passing: Boolean) : Answer
    /** Insto left it: nobody failed. */
    data object Cut : Answer
  }

  /**
   * The nearest radar and, when it is still learning, has no images to use or is slow to answer, the second one within reach
   * (1.118.0): never more than two, and never both in one answer.
   */
  suspend fun look(point: WeatherPoint, attentive: Boolean, now: Long): RadarNote {
    val sites = RadarSites.near(point)
    val site = sites.firstOrNull() ?: return RadarNote(now, null, gap = RadarGap.OUT_OF_REACH)
    var first: RadarNote? = null
    return withTimeoutOrNull(patience.total) {
      withContext(Dispatchers.Default) {
        coroutineScope {
          val downloaded = CompletableDeferred<Unit>()
          val useless = CompletableDeferred<Unit>()
          val second = sites.getOrNull(1)?.let { spare -> async {
            // When it is known beforehand that the first one will say nothing, both are asked at once.
            if (clutter(site.id).learned && withTimeoutOrNull(patience.spare) { downloaded.await() } != null) useless.await()
            look(spare, point, attentive, now) {}
          } }
          val note = look(site, point, attentive, now) { downloaded.complete(Unit) }.also { first = it }
          if (note.view != RadarNote.View.NONE || note.gap !in USELESS) return@coroutineScope note.also { second?.cancel() }
          useless.complete(Unit)
          second?.await()?.takeIf { it.view != RadarNote.View.NONE } ?: note
        }
      }
    } ?: first ?: RadarNote(now, site.id, gap = RadarGap.CUT)
  }

  private suspend fun look(site: RadarSite, point: WeatherPoint, attentive: Boolean, now: Long, downloaded: () -> Unit): RadarNote =
    turns.getOrPut(key(site.id)) { Mutex() }.withLock { ask(site, point, attentive, now, downloaded) }

  /** The images to ask for now and how many of them wait until one arrives. */
  private fun plan(radar: String, clutter: RadarClutter, attentive: Boolean, now: Long, skipped: MutableMap<RadarSkip, Int>): Pair<List<Long>, List<Long>> {
    val health = known(radar)
    val wanted = RadarSlots.wanted(clutter.read, clutter.learned, now, health.lag)
    if (wanted.isEmpty()) { skipped[RadarSkip.FRESH] = 1; return wanted to wanted }
    if (health.quietUntil > now) { skipped[RadarSkip.SERVER] = wanted.size; return emptyList<Long>() to emptyList() }
    val slots = if (!patience.question) wanted else wanted.filter { slot -> missed[key(radar, slot)]?.let { now - it in 0..ABSENT } != true }
    if (slots.size < wanted.size) skipped[RadarSkip.JUST_ASKED] = wanted.size - slots.size
    val why = if (patience.question) null else if (health.out) RadarSkip.OUTAGE else RadarSkip.BUDGET.takeIf { !attentive && spent() }
    if (why == null || slots.size <= BRIEF) return slots to emptyList()
    return slots.take(BRIEF) to slots.drop(BRIEF).also { skipped[why] = it.size }
  }

  private suspend fun ask(site: RadarSite, point: WeatherPoint, attentive: Boolean, now: Long, downloaded: () -> Unit): RadarNote = coroutineScope {
    val clutter = clutter(site.id)
    val skipped = EnumMap<RadarSkip, Int>(RadarSkip::class.java)
    val (slots, rest) = plan(site.id, clutter, attentive, now, skipped)
    val fetched = ArrayList<Fetched>()
    val missing = ArrayList<Long>()
    val failed = ArrayList<RadarReport.Failure>()
    val retries = AtomicInteger()
    var cut = 0
    // Each image on its own: what arrived in time is used even when another one did not.
    suspend fun download(slots: List<Long>) {
      val waiting = slots.toMutableSet()
      // What a try of its own failed with, for the one that is left while it is tried again, and when each one left.
      val tried = ConcurrentHashMap<Long, RadarReport.Failure>()
      val leaving = ConcurrentHashMap<Long, Pair<Long, ProviderHttp.Exchange>>()
      val turns = Semaphore(if (clutter.learned) slots.size.coerceAtLeast(1) else LEARN_AT_ONCE)
      withTimeoutOrNull(patience.download) {
        slots.map { slot -> async {
          val answer = turns.withPermit { fetch(site.id, slot, if (clutter.learned) retries else null, { tried[slot] = it }) { leaving[slot] = System.nanoTime() to it } }
          synchronized(fetched) {
            waiting -= slot
            when (answer) {
              is Answer.Frame -> fetched += Fetched(slot, answer.bytes, answer.publishedAt)
              is Answer.Failed -> failed += answer.failure
              Answer.Missing -> missing += slot
              Answer.Cut -> cut++
            }
          }
        } }.awaitAll()
      }
      synchronized(fetched) { waiting.forEach { slot ->
        // The site had all the time one request is given: then it is the one that took too long.
        val slow = leaving[slot]?.takeIf { (since, _) -> !patience.short && (System.nanoTime() - since) / 1_000_000 >= patience.call }?.second
        (tried[slot] ?: slow?.let { RadarReport.Failure(RadarError.TIMEOUT, fault = NowcastFault.cut(it)) })?.let { failed += it } ?: cut++
      } }
    }
    download(slots)
    // It is publishing again: what had been left is asked for now.
    if (skipped.containsKey(RadarSkip.OUTAGE) && fetched.isNotEmpty()) { skipped.remove(RadarSkip.OUTAGE); download(rest) }
    downloaded()
    if (cut > 0) skipped[RadarSkip.NO_TIME] = cut
    missing.forEach { missed[key(site.id, it)] = now }
    missed.values.removeAll { now - it !in 0..ABSENT }
    val arrived = fetched.sortedBy { it.slot }
    val never = if (clutter.learned) emptyList() else missing.filter { now - it > RadarSlots.LATE }

    val levels = RadarLevels()
    val good = ArrayList<Fetched>()
    var unread = false
    for (frame in arrived) {
      ensureActive()
      val image = decode(frame.bytes)?.let(levels::read)
      if (image == null) unread = true
      val usable = image?.takeUnless(RadarReading::useless)
      clutter.note(frame.slot, usable)
      if (usable != null) good += frame
    }
    never.forEach { clutter.note(it, null) }
    val fine = good.map { it.slot }.toSet()
    report(RadarReport(site.id, now, arrived.map { RadarReport.Image(it.slot, it.bytes.size, it.publishedAt, it.slot in fine) }, missing.toList(), failed.toList(), retries.get(), skipped.toMap()))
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
    val clean = RadarNote(now, site.id, frameAt = clutter.lastFrameAt, learned = minOf(clutter.dry, RadarClutter.NEEDED))
    val note = (failed.lastOrNull() ?: if (unread) RadarReport.Failure(RadarError.UNREADABLE, fault = NowcastFault(NowcastCause.INVALID)) else null)?.let { clean.copy(error = it.error, errorAt = now, code = it.code, fault = it.fault) } ?: clean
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
    // None of the recent ones is there: one that came and was no use would be in what was read.
    val absent = (missing.isNotEmpty() || skipped.containsKey(RadarSkip.JUST_ASKED)) && clutter.read.none { now - it in 0..RadarReading.FRAME_AGE }
    val (latest, after) = image { saved.keys.maxOrNull()?.takeIf { now - it in 0..RadarReading.FRAME_AGE } }
      ?: return@coroutineScope note.copy(gap = if (failed.isNotEmpty()) RadarGap.OLD else if (cut > 0) RadarGap.CUT else if (absent) RadarGap.UNPUBLISHED else RadarGap.OLD)
    val (earlier, before) = image { RadarReading.previous(saved.keys, latest) } ?: return@coroutineScope note.copy(gap = RadarGap.NO_PREVIOUS)
    if (after == null || before == null) return@coroutineScope note.copy(gap = RadarGap.FAILED)
    ensureActive()
    val seen = RadarReading.look(before, earlier, after, latest, site, point, now)
    // There was enough to look: the image that failed is only for [report].
    val said = when (val outlook = seen.outlook) {
      is RadarOutlook.Arrival -> clean.copy(view = RadarNote.View.ARRIVAL, startAt = outlook.startAt)
      RadarOutlook.Dry -> clean.copy(view = RadarNote.View.DRY)
      RadarOutlook.Unknown -> clean.copy(gap = if (seen.known < RadarReading.KNOWN_WINDOW) RadarGap.HIDDEN else RadarGap.NO_MOTION)
    }
    val inRow = generateSequence(latest) { it - RadarSlots.STEP }.takeWhile { it in saved }.count()
    fun quality(view: RadarNote.View, look: RadarReading.Look) = RadarQuality.of(view, now - latest, look.known, look.correlation, inRow)
    val neighbors = seen.neighbors?.let { wide ->
      val view = when (wide.outlook) { is RadarOutlook.Arrival -> RadarNote.View.ARRIVAL; RadarOutlook.Dry -> RadarNote.View.DRY; RadarOutlook.Unknown -> RadarNote.View.NONE }
      RadarNote.Neighbors(view, (wide.outlook as? RadarOutlook.Arrival)?.startAt ?: 0L, quality(view, wide), (wide.known * 100).toInt(), wide.until)
    }
    said.copy(frameAt = latest, east = seen.motion?.x, south = seen.motion?.y, known = (seen.known * 100).toInt(), quality = quality(said.view, seen), neighbors = neighbors, until = seen.until)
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
        .filter { now - it.first in 0..RadarReading.FRAME_AGE }.maxByOrNull { it.first } ?: return@map RadarPicture.why(site.id, note, now)
      // A check may delete it meanwhile.
      val levels = runCatching { decode(file.readBytes()) }.getOrNull()?.let(RadarLevels()::read)?.takeUnless(RadarReading::useless) ?: return@map RadarPicture.FAILED
      ensureActive()
      return@withContext RadarPicture.Look.Seen(RadarPicture.of(site, point, at, RadarReading.clean(levels, mask), note, now))
    }
    RadarPicture.Look.Nothing(whys.first())
  }

  /** With one more try for what may be passing, while the look has any left ([RETRIES]); none while it learns, when there are many to ask for and no hurry. */
  private suspend fun fetch(radar: String, slot: Long, retries: AtomicInteger?, failing: (RadarReport.Failure) -> Unit, asking: (ProviderHttp.Exchange) -> Unit): Answer {
    val answer = fetch(radar, slot, ProviderHttp.Exchange().also(asking))
    if (answer !is Answer.Failed || !answer.passing || retries == null) return answer
    if (retries.incrementAndGet() > RETRIES) return answer.also { retries.decrementAndGet() }
    failing(answer.failure)
    delay(RETRY_MILLIS)
    return fetch(radar, slot, ProviderHttp.Exchange())
  }

  private suspend fun fetch(radar: String, slot: Long, exchange: ProviderHttp.Exchange): Answer = try {
    // Each limit inside the next one (1.126.0): a read that waits for nothing ends by itself, which is what makes OkHttp drop a dead connection.
    val limits = ProviderHttp.Limits.json(patience.call).let { it.copy(connectMillis = it.readMillis, writeMillis = it.readMillis, callMillis = patience.call) }
    val response = withContext(exchange) { ProviderHttp.bounded("GET", RadarSlots.url(radar, slot), mapOf("Accept" to "image/png"), null, limits, MAX_BYTES, transport, retainErrorStatus = true) }
    when (val code = response.code) {
      200 -> if (cut(response.body) || response.headers["content-type"].orEmpty().startsWith("text/")) Answer.Failed(RadarReport.Failure(RadarError.UNREADABLE, fault = NowcastFault(NowcastCause.INVALID)), passing = true)
        else Answer.Frame(response.body, published(response.headers["last-modified"]))
      404 -> Answer.Missing
      else -> ProviderHttp.retryAfterMillis(code, response.headers["retry-after"]).let { wait ->
        Answer.Failed(RadarReport.Failure(RadarError.SERVER, code, wait ?: DEFAULT_WAIT.takeIf { code == 429 }, NowcastFault(NowcastCause.HTTP, code)), passing = code >= 500 && wait == null) }
    }
  } catch (error: CancellationException) {
    throw error
  } catch (_: ProviderHttp.ResponseTooLarge) {
    Answer.Failed(RadarReport.Failure(RadarError.UNREADABLE, fault = NowcastFault(NowcastCause.INVALID)), passing = false)
  } catch (error: Exception) {
    if (patience.short && error is InterruptedIOException) Answer.Cut
    else Answer.Failed(RadarReport.Failure(if (error is InterruptedIOException) RadarError.TIMEOUT else RadarError.NETWORK, fault = NowcastFault.of(error, exchange)), passing = true)
  }

  private fun key(radar: String, slot: Long = 0L) = "${folder.path}|$radar|$slot"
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
    private val USELESS = setOf(RadarGap.LEARNING, RadarGap.OLD, RadarGap.UNPUBLISHED, RadarGap.NO_PREVIOUS, RadarGap.FAILED, RadarGap.CUT)
    private const val MASK = ".mask"
    /** In one look of one radar. */
    private const val RETRIES = 2
    private const val RETRY_MILLIS = 400L
    /** After a 429 that does not say how long to wait. */
    private const val DEFAULT_WAIT = 10 * MINUTE
    /** The images asked for when there is a reason to ask for less. */
    private const val BRIEF = 2
    /** A question does not ask again so soon for an image that was not there: they appear every ten minutes. */
    private const val ABSENT = 45_000L
    private val saving = Any()
    /** One look of each radar at a time in the whole process, whoever asks. */
    private val turns = ConcurrentHashMap<String, Mutex>()
    private val missed = ConcurrentHashMap<String, Long>()
    /** While it learns there may be [RadarSlots.LEARN_MOST] images to ask for. */
    private const val LEARN_AT_ONCE = 4
    /** The newest one used is up to 35 minutes old, and its pair up to 30 more. */
    private const val KEEP_FRAMES = 70 * MINUTE

    /** Turned off: the images go, the masks stay. */
    fun forgetFrames(folder: File) { File(folder, FRAMES_DIR).deleteRecursively() }

    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
    private val END = byteArrayOf(0x49, 0x45, 0x4e, 0x44)
    /** A PNG without its end: it arrived while it was being written. */
    private fun cut(body: ByteArray) = body.size >= 12 && PNG.indices.all { body[it] == PNG[it] } && !END.indices.all { body[body.size - 8 + it] == END[it] }

    /** «Sat, 02 Jan 2027 02:51:16 GMT». Null when it does not say or cannot be read. */
    internal fun published(text: String?): Long? = text?.let { runCatching { java.time.Instant.from(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.parse(it)).toEpochMilli() }.getOrNull() }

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
