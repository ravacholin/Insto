package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.assist.ScreenBitmaps
import com.example.context.ScreenImage
import com.example.context.ScreenImageMath
import com.example.context.ScreenZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The capture decoded off the main thread, at most [maxSide] px on its longer side. Memory only. */
@Composable
private fun rememberScreenBitmap(image: ScreenImage, maxSide: Int): ImageBitmap? =
  produceState<ImageBitmap?>(null, image, maxSide) {
    value = withContext(Dispatchers.Default) { runCatching { ScreenBitmaps.thumbnail(image, maxSide) }.getOrNull() }
      ?.asImageBitmap()
  }.value

/** The miniature on the «Mirando» card. */
@Composable
internal fun ScreenThumbnail(image: ScreenImage, modifier: Modifier = Modifier) {
  val bitmap = rememberScreenBitmap(image, maxSide = 256)
  val ratio = image.width.toFloat() / image.height
  Box(modifier.size(width = (64 * ratio.coerceIn(0.4f, 2.5f)).dp, height = 64.dp).clip(RoundedCornerShape(6.dp))
    .background(MaterialTheme.colorScheme.surface)) {
    bitmap?.let {
      Image(it, contentDescription = stringResource(R.string.overlay_screen_image), contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize())
    }
  }
}

/**
 * «Marcar zona»: the whole capture, fitted to the width, over everything. Dragging draws one rectangle (not a lasso);
 * Confirmar hands it over in pixels of the capture, Cancelar leaves the screen as it was.
 */
@Composable
internal fun ScreenZoneSelector(image: ScreenImage, onConfirm: (ScreenZone) -> Unit, onCancel: () -> Unit) {
  val bitmap = rememberScreenBitmap(image, maxSide = ScreenImageMath.MAX_SIDE_PX)
  var shown by remember { mutableStateOf(Size.Zero) }
  var start by remember { mutableStateOf<Offset?>(null) }
  var end by remember { mutableStateOf<Offset?>(null) }
  val accent = MaterialTheme.colorScheme.primary
  Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(12.dp).testTag("screen_zone_selector"),
      verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(stringResource(R.string.zone_title), color = Color.White, style = MaterialTheme.typography.titleMedium)
      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.aspectRatio(image.width.toFloat() / image.height)
          .onSizeChanged { shown = Size(it.width.toFloat(), it.height.toFloat()) }
          .pointerInput(Unit) {
            detectDragGestures(
              onDragStart = { start = it; end = it },
              onDrag = { change, _ -> end = change.position },
            )
          }
          .testTag("screen_zone_canvas")) {
          bitmap?.let { Image(it, contentDescription = stringResource(R.string.overlay_screen_image), modifier = Modifier.fillMaxSize()) }
          Canvas(Modifier.fillMaxSize()) {
            val a = start ?: return@Canvas
            val b = end ?: return@Canvas
            val rect = Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
            drawRect(Color.Black.copy(alpha = 0.45f), size = Size(size.width, rect.top))
            drawRect(Color.Black.copy(alpha = 0.45f), topLeft = Offset(0f, rect.bottom), size = Size(size.width, size.height - rect.bottom))
            drawRect(Color.Black.copy(alpha = 0.45f), topLeft = Offset(0f, rect.top), size = Size(rect.left, rect.height))
            drawRect(Color.Black.copy(alpha = 0.45f), topLeft = Offset(rect.right, rect.top), size = Size(size.width - rect.right, rect.height))
            drawRect(accent, topLeft = rect.topLeft, size = rect.size, style = Stroke(width = 2.dp.toPx()))
          }
        }
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("screen_zone_cancel")) {
          Text(stringResource(R.string.overlay_cancel), color = Color.White)
        }
        Button(onClick = {
          val a = start; val b = end
          if (a != null && b != null && shown.width > 0f) {
            onConfirm(ScreenImageMath.fromShown(a.x, a.y, b.x, b.y, shown.width, image.width))
          } else onCancel()
        }, enabled = start != null && end != null, modifier = Modifier.testTag("screen_zone_confirm")) {
          Text(stringResource(R.string.zone_confirm))
        }
      }
    }
  }
}
