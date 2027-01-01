package com.example.phone.nowcast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.HourlyRain.Intensity

/**
 * How a rain goes from its start to its end (1.118.0), in at most [MAX] stretches of the same kind. A stretch without data
 * is [Kind.UNKNOWN]: it is neither dry nor zero, and it is drawn apart from a pause.
 */
data class RainPhase(val kind: Kind, val minutes: Int) {
  enum class Kind(val text: String) { UNKNOWN("sin datos"), PAUSE("pausa"), LIGHT("débil"), MODERATE("moderada"), HEAVY("fuerte") }

  companion object {
    const val MAX = 6
    /** A shorter stretch is joined to the longer one beside it. */
    const val LEAST = 3

    private fun kind(slot: NowcastSlot?) = when {
      slot?.rate == null -> Kind.UNKNOWN
      !NowcastRules.wet(slot) -> Kind.PAUSE
      else -> when (NowcastRules.level(slot.rate)) { Intensity.LIGHT -> Kind.LIGHT; Intensity.MODERATE -> Kind.MODERATE; Intensity.HEAVY -> Kind.HEAVY }
    }

    /** The minutes of one rain, one by one. */
    internal fun of(minutes: List<NowcastSlot?>): List<RainPhase> {
      val phases = ArrayList<RainPhase>()
      fun add(phase: RainPhase) {
        val last = phases.lastOrNull()
        if (last?.kind == phase.kind) phases[phases.size - 1] = last.copy(minutes = last.minutes + phase.minutes) else phases += phase
      }
      minutes.forEach { add(RainPhase(kind(it), 1)) }
      while (phases.size > 1) {
        val least = phases.indices.minBy { phases[it].minutes }
        if (phases[least].minutes >= LEAST && phases.size <= MAX) break
        val beside = listOf(least - 1, least + 1).filter { it in phases.indices }.maxBy { phases[it].minutes }
        val (short, long) = phases[least] to phases[beside]
        // What is not known never becomes a pause, however short it is.
        val kind = if (long.kind == Kind.PAUSE && short.kind == Kind.UNKNOWN) Kind.UNKNOWN else long.kind
        val joined = RainPhase(kind, short.minutes + long.minutes)
        val rest = phases.toList()
        phases.clear()
        rest.forEachIndexed { i, phase -> if (i == minOf(least, beside)) add(joined) else if (i != maxOf(least, beside)) add(phase) }
      }
      return phases
    }

    /** «30 min moderada, 10 min sin datos y 20 min fuerte»: what the strip says to whoever does not see it. */
    fun spoken(phases: List<RainPhase>): String {
      val parts = phases.map { "${it.minutes} min ${it.kind.text}" }
      return if (parts.size < 2) parts.joinToString() else parts.dropLast(1).joinToString(", ") + " y " + parts.last()
    }
  }
}

/** The strip of a rain, with what is written at its ends. */
data class RainStrip(val phases: List<RainPhase>, val from: String, val until: String) {
  val spoken: String get() = "Desde $from hasta $until: ${RainPhase.spoken(phases)}."

  /** A bar of the strip, in fractions of its width and height, from its left and its foot. [outline]: only its edge, for what is not known. */
  data class Bar(val left: Float, val right: Float, val height: Float, val alpha: Float, val outline: Boolean = false)
  fun bars(): List<Bar> {
    val whole = phases.sumOf { it.minutes }.coerceAtLeast(1).toFloat()
    var at = 0
    return phases.map { phase ->
      val left = at / whole
      at += phase.minutes
      when (phase.kind) {
        RainPhase.Kind.UNKNOWN -> Bar(left, at / whole, 0.6f, 0.7f, outline = true)
        RainPhase.Kind.PAUSE -> Bar(left, at / whole, 0.1f, 0.4f)
        RainPhase.Kind.LIGHT -> Bar(left, at / whole, 0.35f, 0.55f)
        RainPhase.Kind.MODERATE -> Bar(left, at / whole, 0.65f, 0.75f)
        RainPhase.Kind.HEAVY -> Bar(left, at / whole, 1f, 1f)
      }
    }
  }

  /** The strip in white, for the notification, whose layout gives it the ink of the phone's light or dark mode. */
  fun bitmap(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { image ->
    val canvas = Canvas(image)
    val gap = height * GAP
    for (bar in bars()) {
      val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        alpha = (bar.alpha * 255).toInt()
        if (bar.outline) { style = Paint.Style.STROKE; strokeWidth = gap; pathEffect = android.graphics.DashPathEffect(floatArrayOf(gap * 2, gap * 1.5f), 0f) }
      }
      val edge = if (bar.outline) gap / 2 else 0f
      val left = bar.left * width + edge
      val right = maxOf(bar.right * width - gap - edge, left + 1f)
      canvas.drawRoundRect(RectF(left, height * (1 - bar.height) + edge, right, height - edge), gap, gap, paint)
    }
  }

  companion object {
    /** Between two bars, and the round of their corners, in heights of the strip. */
    const val GAP = 0.1f
  }
}
