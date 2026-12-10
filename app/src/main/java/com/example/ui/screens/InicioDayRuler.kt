package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.example.phone.DayBriefing
import com.example.phone.weather.OpenMeteoHour
import com.example.ui.NowStrip
import com.example.ui.theme.Bone
import com.example.ui.theme.Fog
import com.example.ui.theme.bayer4
import java.time.LocalDate
import java.time.ZoneId

/** The rule's whole height (1.65.0): never more than 40 dp, labels included. */
private val RULE_HEIGHT = 40.dp
/** Where the rule's base line runs, from the top. */
private val RULE_BASE = 20.dp
/** The rain's height under the rule. */
private val RAIN_HEIGHT = 16.dp

/**
 * HOY's 24-hour rule (1.65.0): a 1 dp base line in Steel with a short tick each hour and a taller one every 6, labelled
 * «00 06 12 18» in labelSmall mono and Ash; «ahora» a vertical line in Paper; today's events as 3 dp segments in Fog;
 * the next alarm (when it rings today) and the running timers as notches. Everything comes from what HOY and AHORA
 * already have ([DayBriefing.Sources], [NowStrip.Item]); it changes with Inicio's minute clock, never each second.
 * Without the calendar permission only «ahora» and the rest are drawn. TalkBack: one node with a summary.
 */
@Composable
internal fun DayRule(
  date: LocalDate, clock: State<Long>, sources: DayBriefing.Sources?, running: List<NowStrip.Item>,
  modifier: Modifier = Modifier,
  /** 1.66.0: a touch on the rule, as a fraction of its width and the tolerance of 24 dp in the same unit. */
  onPoint: ((x: Float, tolerance: Float) -> Unit)? = null,
) {
  val zone = ZoneId.systemDefault()
  val now = clock.value
  val events = (sources?.agenda as? DayBriefing.Agenda.Events)?.events
  val alarm = sources?.nextAlarm
  val timers = remember(running) {
    running.filter { it.kind == NowStrip.Kind.TIMER && it.paused == null && it.until != NowStrip.OPEN_ENDED }.map { it.until }
  }
  val ruler = remember(date, zone, now, events, alarm, timers) {
    InicioDayScale.build(date, zone, now, events.orEmpty(), alarm, timers)
  }
  val summary = remember(date, zone, now, events, alarm, timers) {
    InicioDayScale.summary(date, zone, now, events, alarm, timers)
  }
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val base = MaterialTheme.typography.labelSmall
  // The labels may grow with the text size up to 13 dp, so the rule never passes its 40 dp; TalkBack has the summary.
  val style = remember(base, density) {
    with(density) {
      val size = minOf(base.fontSize.toPx(), 13.dp.toPx())
      base.copy(color = InicioInk.meta, fontSize = size.toSp(), lineHeight = (size * 1.2f).toSp())
    }
  }
  val labels = remember(style, measurer, ruler.ticks) {
    ruler.ticks.mapNotNull { tick -> tick.label?.let { tick.x to measurer.measure(it, style, maxLines = 1) } }
  }
  val point = androidx.compose.runtime.rememberUpdatedState(onPoint)
  Canvas(modifier.fillMaxWidth().height(RULE_HEIGHT).testTag("inicio_day_rule")
    .then(if (onPoint == null) Modifier else Modifier.pointerInput(Unit) {
      detectTapGestures { tap ->
        if (size.width > 0) point.value?.invoke(tap.x / size.width, 24.dp.toPx() / size.width)
      }
    })
    .clearAndSetSemantics {
      contentDescription = summary
      if (onPoint != null) onClick(label = "Abrir el calendario") { point.value?.invoke(-1f, 0f); true }
    }) {
    val y = RULE_BASE.toPx()
    val line = 1.dp.toPx()
    val w = size.width
    ruler.ticks.forEach { tick ->
      val tall = (if (tick.major) 7.dp else 3.dp).toPx()
      drawRect(InicioInk.rule, Offset((tick.x * w).coerceAtMost(w - line), y - tall), Size(line, tall))
    }
    drawRect(InicioInk.rule, Offset(0f, y), Size(w, line))
    ruler.events.forEach { span ->
      val start = span.start * w
      val end = maxOf(span.end * w, start + 2.dp.toPx())
      drawRect(Fog, Offset(start, y - line), Size(end - start, 3.dp.toPx()))
    }
    ruler.timers.forEach { x -> drawRect(Fog, Offset((x * w).coerceAtMost(w - line), 10.dp.toPx()), Size(line, y - 10.dp.toPx())) }
    ruler.alarm?.let { x ->
      val width = 1.5.dp.toPx()
      drawRect(Bone, Offset((x * w).coerceAtMost(w - width), 6.dp.toPx()), Size(width, y - 6.dp.toPx()))
    }
    drawRect(InicioInk.primary, Offset((ruler.now * w).coerceAtMost(w - line), 2.dp.toPx()), Size(line, 24.dp.toPx()))
    labels.forEach { (x, layout) ->
      val left = (x * w).coerceAtMost(w - layout.size.width)
      drawText(layout, topLeft = Offset(left, y + 5.dp.toPx()))
    }
  }
}

/**
 * Today's rain hour by hour (1.65.0), under the rule and on its hours: a bar per hour as tall as its probability (or
 * its millimetres), filled with the same ordered dither as [com.example.ui.theme.dither], in Fog over Ink. Only when
 * some hour of today is rainy; otherwise nothing, not even its place. TalkBack: «Lluvia probable entre las 15 y las 18».
 */
@Composable
internal fun DayRain(date: LocalDate, hours: List<OpenMeteoHour>, modifier: Modifier = Modifier) {
  val zone = ZoneId.systemDefault()
  val bars = remember(hours, date, zone) { InicioDayScale.rain(hours, date, zone) }
  if (bars.isEmpty()) return
  val summary = remember(hours, date, zone) { InicioDayScale.rainSummary(hours, date, zone).orEmpty() }
  Spacer(modifier.fillMaxWidth().height(RAIN_HEIGHT).testTag("inicio_day_rain")
    .clearAndSetSemantics { contentDescription = summary }
    .drawWithCache {
      val cell = 1.dp.toPx().coerceAtLeast(1f)
      val gap = 1.dp.toPx()
      val path = Path()
      bars.forEach { bar ->
        val left = bar.start * size.width + gap / 2f
        val right = bar.end * size.width - gap / 2f
        val top = size.height * (1f - bar.height)
        var row = 0
        var y = size.height - cell
        while (y >= top - 0.5f) {
          var column = 0
          var x = left
          while (x < right) {
            if (bayer4(column, row) < DENSITY) path.addRect(Rect(x, y, minOf(x + cell, right), y + cell))
            x += cell
            column++
          }
          y -= cell
          row++
        }
      }
      onDrawBehind { drawPath(path, Fog) }
    })
}

/** How much of a rain bar is inked: half, a checker-like grain that still reads as a solid at arm's length. */
private const val DENSITY = 0.5f
