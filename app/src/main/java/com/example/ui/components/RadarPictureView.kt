package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.phone.nowcast.RadarAsk
import com.example.phone.nowcast.RadarPicture
import com.example.phone.nowcast.RainNowcastScheduler
import com.example.runCatchingCancellable
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * The radar around the place of an answer (1.120.0), read after the card is on screen: until then, and when there is nothing to say, it
 * takes no room. It changes by itself when a newer image arrives (1.124.0), and one that is too old by then is taken away.
 */
@Composable
internal fun RadarPictureCard(ask: RadarAsk, modifier: Modifier = Modifier, compact: Boolean = false) {
  val context = LocalContext.current.applicationContext
  val ink = MaterialTheme.colorScheme.onSurface
  val shown by produceState<Pair<RadarPicture.Look, ImageBitmap?>?>(null, ask, ink) {
    runCatchingCancellable {
      // The same image a minute later is not drawn again.
      var drawn: Pair<ByteArray, ImageBitmap>? = null
      RainNowcastScheduler.pictures(context, ask.point).map { look -> look?.let { it to (it as? RadarPicture.Look.Seen)?.picture?.let { seen ->
        (drawn?.takeIf { last -> last.first === seen.tones } ?: (seen.tones to image(seen, ink)).also { one -> drawn = one }).second } } }
        .flowOn(Dispatchers.Default).collect { value = it }
    }.onFailure { value = null }
  }
  shown?.let { (look, image) -> RadarPictureView(look, image, modifier, compact) }
}

private const val SCALE = 4

/** Off the main thread. */
internal fun image(picture: RadarPicture, ink: Color): ImageBitmap = (picture.side * SCALE).let { wide ->
  Bitmap.createBitmap(picture.pixels(ink.toArgb(), SCALE), wide, wide, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** [compact] (the pill, 1.123.1): a smaller map with its words beside it, where the width allows both. */
@Composable
internal fun RadarPictureView(look: RadarPicture.Look, image: ImageBitmap?, modifier: Modifier = Modifier, compact: Boolean = false) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  if (look is RadarPicture.Look.Nothing) return Text(look.why, modifier.testTag("rain_radar_none"), style = type.bodySmall, color = colors.onSurfaceVariant)
  val picture = (look as RadarPicture.Look.Seen).picture
  val zone = ZoneId.systemDefault()
  val measurer = rememberTextMeasurer()
  val label = type.labelSmall.copy(color = colors.onSurface, background = colors.surface.copy(alpha = 0.72f))
  val map: @Composable (Modifier) -> Unit = { size ->
    Canvas(size.aspectRatio(1f)) {
      if (image != null) drawImage(image, dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()), filterQuality = FilterQuality.Low)
      marks(picture, colors.onSurface, colors.surface, measurer, label)
    }
  }
  val words: @Composable () -> Unit = {
    Text(picture.caption(zone), style = type.bodySmall, color = colors.onSurface)
    picture.legend()?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant) }
  }
  BoxWithConstraints(modifier.fillMaxWidth().testTag("rain_radar").clearAndSetSemantics { contentDescription = picture.spoken(zone) }) {
    if (compact && maxWidth >= BESIDE) Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
      map(Modifier.width(COMPACT_MAP))
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { words() }
    } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      map(Modifier.widthIn(max = 260.dp).fillMaxWidth())
      words()
    }
  }
}

private val COMPACT_MAP = 176.dp
/** Narrower than this the words would have no room beside the map. */
private val BESIDE = 296.dp

/** The frame, the rings with their distance, the north, the place and, when it is known, where the rain goes and comes from. */
private fun DrawScope.marks(picture: RadarPicture, ink: Color, ground: Color, measurer: TextMeasurer, label: TextStyle) {
  val line = 1.dp.toPx()
  val perKm = (size.width / (picture.side * picture.kmPerPixel)).toFloat()
  val pad = 4.dp.toPx()
  drawRect(ink, style = Stroke(line), alpha = 0.25f)
  for (km in RadarPicture.RINGS_KM) {
    drawCircle(ink, km * perKm, style = Stroke(line), alpha = 0.45f)
    val text = measurer.measure("$km km", label)
    drawText(text, topLeft = Offset(center.x - text.size.width / 2, center.y + km * perKm - text.size.height / 2))
  }
  val north = measurer.measure("N", label)
  drawText(north, topLeft = Offset(center.x - north.size.width / 2, pad))
  picture.heading?.let { (x, y) ->
    val way = Offset(x, y)
    if (picture.arriving == true) {
      // From the edge, or nearly: where it would come from, not when.
      val from = center - way * (size.width * 0.46f)
      for ((color, width) in listOf(ground to 4.dp.toPx(), ink to 2.dp.toPx()))
        drawLine(color, from, center - way * 10.dp.toPx(), width, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 6.dp.toPx())))
    }
    // In a corner: it is about all the rain, not about one.
    val middle = Offset(size.width - 22.dp.toPx(), 22.dp.toPx())
    drawCircle(ground, 17.dp.toPx(), middle, alpha = 0.8f)
    val tip = middle + way * 11.dp.toPx()
    val side = Offset(-way.y, way.x)
    drawLine(ink, middle - way * 11.dp.toPx(), tip, 2.dp.toPx(), StrokeCap.Round)
    for (turn in listOf(1f, -1f)) drawLine(ink, tip, tip - way * 6.dp.toPx() + side * (turn * 5.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
  }
  drawCircle(ground, 6.dp.toPx())
  drawCircle(ink, 6.dp.toPx(), style = Stroke(1.5f.dp.toPx()))
  drawCircle(ink, 2.5f.dp.toPx())
}
