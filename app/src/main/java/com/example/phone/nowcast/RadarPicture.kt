package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.time.ZoneId
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Where the card of a rain shows the radar (1.120.0). Only the place: what is seen there is read apart, and never kept with the answer. */
data class RadarAsk(val point: WeatherPoint,
  /** When the question was made (1.124.0): «Actualizar» is another one, and the card looks for the radar again. */
  val askedAt: Long = 0L) {
  override fun toString() = "RadarAsk"
}

/**
 * A square of some [KM] km around a place, from one image already on the phone (1.120.0), without Android. [tones]: [side] ×
 * [side], the north up and the place in the middle; 0 is dry, up to [STRONGEST] the heavier the echo, and [HIDDEN] where the radar
 * cannot see: a fixed echo, or outside its image.
 */
class RadarPicture(val radar: String, val frameAt: Long, val now: Long, val side: Int, val kmPerPixel: Double, val tones: ByteArray, val note: RadarNote?) {
  /** Where the rain goes, to the right and down; null unless it was measured with this same image by a radar that can be trusted. */
  val heading: Pair<Float, Float>? = note?.takeIf { it.trusted }?.let { known ->
    val (east, south) = (known.east ?: return@let null) to (known.south ?: return@let null)
    hypot(east, south).takeIf { it >= STILL }?.let { (east / it).toFloat() to (south / it).toFloat() }
  }
  /** It sees rain coming to the place. Null: it cannot tell. */
  val arriving: Boolean? = note?.takeIf { it.trusted && it.view != RadarNote.View.NONE && (it.view == RadarNote.View.ARRIVAL || it.dryAt(now)) }?.let { it.view == RadarNote.View.ARRIVAL }
  /** The same image, looked at later; null once it is too old to be shown (1.124.0). */
  fun at(later: Long): RadarPicture? = if (later - frameAt !in 0..RadarReading.FRAME_AGE) null else RadarPicture(radar, frameAt, later, side, kmPerPixel, tones, note)
  val placeHidden: Boolean get() = tones[tones.size / 2] == HIDDEN
  val anyHidden: Boolean get() = tones.any { it == HIDDEN }

  /** «Radar de Ezeiza · imagen de las 14:20, hace 18 min · calidad media». */
  fun caption(zone: ZoneId): String = listOfNotNull("Radar de ${RadarSites.name(radar)}", "imagen ${taken(zone)}, hace ${age()} min",
    note?.quality?.takeIf { it != RadarQuality.NONE }?.let { "calidad ${it.text}" }).joinToString(" · ")
  /** What the drawing means, when there is something that cannot be seen. */
  fun legend(): String? = when {
    placeHidden -> "Rayado: ahí el radar no puede ver. Tu lugar está en esa zona."
    anyHidden -> "Rayado: ahí el radar no puede ver."
    else -> null
  }
  /** All of it, for TalkBack. */
  fun spoken(zone: ZoneId): String = listOfNotNull("Radar de ${RadarSites.name(radar)}, imagen ${taken(zone)}, hace ${age()} ${if (age() == 1) "minuto" else "minutos"}.",
    when (arriving) { true -> "Ve lluvia llegando."; false -> "No ve lluvia llegando hasta ${NowcastText.least(note!!.validUntil, zone)}."; null -> "No alcanza para decir si llega lluvia." },
    "Tu lugar está en una zona que el radar no puede ver.".takeIf { placeHidden }).joinToString(" ")
  private fun taken(zone: ZoneId) = NowcastText.moment(frameAt, now, zone, before = "de")
  private fun age() = ((now - frameAt) / MINUTE).toInt()

  /**
   * ARGB, [scale] times as large, with one [ink] over nothing: the stronger the echo, the more solid. What is hidden is
   * striped, which no echo is.
   */
  fun pixels(ink: Int, scale: Int): IntArray {
    val wide = side * scale
    val rgb = ink and 0xffffff
    return IntArray(wide * wide) { i ->
      val (x, y) = i % wide to i / wide
      val tone = tones[y / scale * side + x / scale]
      val alpha = if (tone == HIDDEN) (if ((x + y) % STRIPE < STRIPE_INK) STRIPE_ALPHA else 0) else ALPHAS[tone.toInt()]
      alpha shl 24 or rgb
    }
  }

  /** What there is to show: the picture, or one line with why there is none. */
  sealed interface Look {
    data class Seen(val picture: RadarPicture) : Look
    data class Nothing(val why: String) : Look
  }

  companion object {
    const val KM = 120.0
    val RINGS_KM = listOf(20, 40)
    const val HIDDEN: Byte = -1
    private val FROM_DBZ = intArrayOf(RadarReading.ECHO, 28, 40, 50)
    val STRONGEST = FROM_DBZ.size
    private val ALPHAS = intArrayOf(0, 0x2e, 0x66, 0xa8, 0xf2)
    private const val STRIPE = 12
    private const val STRIPE_INK = 2
    private const val STRIPE_ALPHA = 0x4d
    /** Pixels per minute, some 3 km/h: slower than this it goes nowhere. */
    private const val STILL = 0.05

    /** [clean]: see [RadarReading.clean]. [note] is only kept when it is about this same image. */
    fun of(site: RadarSite, point: WeatherPoint, frameAt: Long, clean: ByteArray, note: RadarNote?, now: Long): RadarPicture {
      val km = site.kmPerPixel(point.latitude)
      val half = (KM / 2 / km).roundToInt()
      val side = half * 2 + 1
      val (column, row) = site.pixel(point)
      val tones = ByteArray(side * side) { i ->
        val (x, y) = column - half + i % side to row - half + i / side
        val level = if (x !in 0 until RadarSite.SIZE || y !in 0 until RadarSite.SIZE) RadarLevels.UNKNOWN else clean[y * RadarSite.SIZE + x]
        if (level == RadarLevels.UNKNOWN) HIDDEN else FROM_DBZ.count { level >= it }.toByte()
      }
      return RadarPicture(site.id, frameAt, now, side, km, tones, note?.takeIf { it.radar == site.id && it.frameAt == frameAt })
    }

    const val OFF = "Sin imagen del radar: «Lluvia inminente» está apagada."
    const val OUT_OF_REACH = "Sin imagen del radar: ninguno llega hasta este lugar."
    const val FAILED = "Sin imagen del radar: no se pudo leer."
    const val SEARCHING = "Buscando una imagen reciente del radar…"
    /** Why there is no recent image (1.124.0), when the last look at that same radar, [note], knows it. */
    fun why(radar: String, note: RadarNote?, now: Long): String {
      val name = RadarSites.name(radar)
      val said = note?.takeIf { it.radar == radar && now - it.at in 0..NowcastRules.CALM } ?: return old(radar)
      return when {
        said.error != null -> "Sin imagen reciente del radar de $name. ${said.problem}"
        said.gap == RadarGap.UNPUBLISHED -> "El radar de $name no publicó ninguna imagen de los últimos ${RadarReading.FRAME_AGE / MINUTE} minutos."
        else -> old(radar)
      }
    }
    fun learning(radar: String) = "Sin imagen: el radar de ${RadarSites.name(radar)} todavía está aprendiendo qué ecos son edificios."
    fun old(radar: String) = "Sin una imagen del radar de ${RadarSites.name(radar)} de los últimos ${RadarReading.FRAME_AGE / MINUTE} minutos."
  }
}
