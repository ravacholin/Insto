package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import com.example.ui.theme.CarbonDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.NowStrip
import com.example.ui.NowRuler
import com.example.ui.theme.Ash
import com.example.ui.theme.Paper
import com.example.ui.theme.Slate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.carbonPlate
import androidx.compose.ui.draw.clip
import com.example.ui.theme.RollingDigits
import com.example.ui.theme.TextButton
import com.example.ui.theme.rememberReducedMotion
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import androidx.core.net.toUri

/** What the strip's rows can do; the panel and the Inicio give their own. */
data class NowStripActions(
  val onToggle: () -> Unit = {},
  val onAct: (NowStrip.Item) -> Unit = {},
  val onDiscard: (NowStrip.Item) -> Unit = {},
  /** 1.87.0: «Mandar todos» the sends to the agent that wait. */
  val onSendAll: () -> Unit = {},
)

/**
 * La franja «Ahora» (1.44.0): one compact line («Ahora · Timer 4:12 · No molestar hasta 18:30 · 2 pendientes»); a touch
 * opens one row per thing with its one-touch action. The timer's seconds roll ([RollingDigits]); the clock ticks only
 * while a timer is shown, and only for the drawing: TalkBack hears one stable line without the seconds, and no node
 * comes or goes on a tick. Nothing: nothing drawn.
 */
@Composable
fun NowStripView(
  items: List<NowStrip.Item>,
  expanded: Boolean,
  actions: NowStripActions,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  flat: Boolean = false,
  /** 1.73.0: the sources that could not be read, said once under the rows; never drawn on its own. */
  notice: String? = null,
) {
  val clock = remember { mutableLongStateOf(System.currentTimeMillis()) }
  var now by clock
  val reduced = rememberReducedMotion()
  // 1.55.0: a timer's row stays for its flash at zero, then goes as before. Not with reduced motion.
  val linger = if (reduced) 0L else ROW_FLASH_MILLIS.toLong()
  val shown = NowStrip.live(items, now)
  val rows = NowStrip.rows(items, now, linger)
  val ticking = rows.any { it.kind == NowStrip.Kind.TIMER && it.paused == null || it.kind == NowStrip.Kind.STOPWATCH && it.since != null }
  LaunchedEffect(ticking, rows) {
    while (ticking) {
      now = System.currentTimeMillis()
      delay((NowStrip.nextTick(rows, now, linger) - now).coerceAtLeast(1L))
    }
    now = System.currentTimeMillis()
  }
  if (shown.isEmpty()) return
  val colors = MaterialTheme.colorScheme
  val segments = if (flat) emptyList() else NowStrip.segments(shown, now)
  // One stable sentence for TalkBack: the timer without its seconds, so a tick changes nothing it hears.
  val spokenLine = "Ahora: " + segments.joinToString(", ") { it.text }
  var discarding by remember { mutableStateOf<NowStrip.Item?>(null) }
  // «Regla del tiempo» (1.49.0): not in the car, not with reduced motion, and only with something drawable.
  val ruled = !reduced && NowRuler.horizon(shown, now) != null
  // A touch on the ruler: the row it points at flashes once (its id and a counter, so the same row can flash again).
  var flash by remember { mutableStateOf<Pair<String, Int>?>(null) }
  // 1.78.0 (Carbon Materials): a graphite plate instead of an outlined box; its line is the button that opens it.
  val plate = com.example.ui.theme.InstoCarbon.card
  Surface(
    shape = plate,
    color = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = colors.onSurface,
    modifier = modifier.fillMaxWidth()
      .then(if (flat) Modifier else Modifier.clip(plate).carbonPlate(plate, interactive = true))
      .testTag("now_strip"),
  ) {
    Column {
      if (!flat) Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = actions.onToggle)
          .heightIn(min = 48.dp).padding(horizontal = 12.dp)
          .clearAndSetSemantics {
            contentDescription = spokenLine
            stateDescription = if (expanded) "Abierta" else "Cerrada"
            role = Role.Button
            onClick(label = if (expanded) "Cerrar" else "Ver y actuar") { actions.onToggle(); true }
          }
          .testTag("now_strip_line"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text("Ahora", style = MaterialTheme.typography.labelLarge)
        segments.forEach { segment ->
          Text("·", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
          Text(segment.text, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          segment.countdownUntil?.let { until ->
            RollingDigits(NowStrip.remaining(until, now), MaterialTheme.typography.labelLarge, colors.onSurface)
          }
          segment.countupFrom?.let { since ->
            RollingDigits(com.example.clock.ClockSpeech.clock(now - since, up = true), MaterialTheme.typography.labelLarge, colors.onSurface)
          }
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
          Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = colors.onSurfaceVariant)
        }
      }
      if (ruled) NowRulerView(shown, Modifier.padding(horizontal = if (flat) 0.dp else 12.dp).padding(bottom = 8.dp)) { id ->
        if (!expanded) actions.onToggle()
        flash = id to ((flash?.second ?: 0) + 1)
      }
      AnimatedVisibility(
        expanded,
        enter = if (reduced) EnterTransition.None else
          expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized), expandFrom = Alignment.Top) +
            fadeIn(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)),
        exit = if (reduced) ExitTransition.None else
          shrinkVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit), shrinkTowards = Alignment.Top) +
            fadeOut(tween(InstoMotion.Short, easing = InstoMotion.Exit)),
      ) {
        Column(Modifier.padding(start = if (flat) 0.dp else 12.dp, end = 4.dp, bottom = 4.dp)) {
          rows.forEach { item ->
            androidx.compose.runtime.key(item.id) {
              NowRow(item, now, { clock.longValue }, enabled, actions.onAct, flash?.takeIf { it.first == item.id }?.second) { discarding = item }
            }
          }
          if (NowStrip.sendAll(shown)) TextButton(onClick = actions.onSendAll, enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("now_send_all")) { Text("Mandar todos") }
          notice?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
              modifier = Modifier.padding(vertical = 6.dp).testTag("now_strip_notice"))
          }
        }
      }
    }
  }
  discarding?.let { item ->
    CarbonDialog(
      onDismissRequest = { discarding = null },
      title = { Text("¿Descartar el pedido?") },
      text = { Text("${item.label} se borra y no se hace.") },
      dismissButton = { TextButton(onClick = { discarding = null }) { Text("Conservar") } },
      confirmButton = {
        TextButton(onClick = { discarding = null; actions.onDiscard(item) }, modifier = Modifier.testTag("now_discard_confirm")) {
          Text("Descartar", color = MaterialTheme.colorScheme.error)
        }
      },
    )
  }
}

@Composable
private fun NowRow(item: NowStrip.Item, now: Long, clock: () -> Long, enabled: Boolean, onAct: (NowStrip.Item) -> Unit,
  flashKey: Int?, onDiscard: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  // 1.49.0: pointed at from the ruler, the row's outline flashes once in Paper, like a result card's success.
  val flash = remember { androidx.compose.animation.core.Animatable(0f) }
  LaunchedEffect(flashKey) {
    if (flashKey == null) return@LaunchedEffect
    flash.snapTo(1f)
    flash.animateTo(0f, tween(ROW_FLASH_MILLIS, easing = InstoMotion.Emphasized))
  }
  // 1.55.0: a running timer that reaches zero flashes the same way, once, before its row goes.
  val ended = item.kind == NowStrip.Kind.TIMER && item.paused == null && item.until <= now
  LaunchedEffect(ended) {
    if (!ended) return@LaunchedEffect
    flash.snapTo(1f)
    flash.animateTo(0f, tween(ROW_FLASH_MILLIS, easing = InstoMotion.Emphasized))
  }
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).timerThread(item, clock).drawWithContent {
    drawContent()
    val alpha = flash.value
    if (alpha > 0f) drawRoundRect(colors.onSurface.copy(alpha = alpha), style = Stroke(1.dp.toPx()),
      cornerRadius = CornerRadius(2.dp.toPx()))
  }.testTag("now_row"), verticalAlignment = Alignment.CenterVertically) {
    // 1.78.0, Carbon Alive: a send still on its way to the agent, or a row kept from a reading that failed.
    com.example.ui.CarbonActivity.ofNow(item)?.let { CarbonGlyph(it, Modifier.padding(end = 8.dp), size = 14.dp) }
    Text(NowStrip.rowText(item, now), style = MaterialTheme.typography.bodyMedium, maxLines = 2,
      overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (item.kind == NowStrip.Kind.TIMER || item.kind == NowStrip.Kind.STOPWATCH) {
      TimerDigits(item, now, MaterialTheme.typography.bodyMedium, colors.onSurfaceVariant, Modifier.padding(horizontal = 8.dp))
    }
    TextButton(onClick = { onAct(item) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
      Text(when (item.kind) {
        NowStrip.Kind.TIMER -> "Cancelar"
        NowStrip.Kind.STOPWATCH -> if (item.since != null) "Pausar" else "Seguir"
        NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> "Terminar ahora"
        NowStrip.Kind.PENDING -> "Enviar ahora"
        NowStrip.Kind.OUTBOX -> "Reintentar"
        NowStrip.Kind.DOT_REQUEST -> "Actualizar"
        NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> "Pausar"
      })
    }
    // 1.76.0: the message itself in Slack, when part of it got there (a valid ts).
    item.link?.let { link ->
      val context = androidx.compose.ui.platform.LocalContext.current
      TextButton(onClick = {
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, link.toUri())
          .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
      }, modifier = Modifier.heightIn(min = 48.dp).testTag("now_open_slack")) { Text("Abrir en Slack") }
    }
    if (item.kind == NowStrip.Kind.PENDING || item.kind == NowStrip.Kind.OUTBOX) {
      TextButton(onClick = onDiscard, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Descartar") }
    }
    // 1.80.0: a followed request is only hidden here; nothing is sent nor cancelled.
    if (item.kind == NowStrip.Kind.DOT_REQUEST) {
      TextButton(onClick = onDiscard, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Ocultar") }
    }
  }
}

/** 1.55.0: up to this scale the ruler's notch moves every frame. */
private const val SMOOTH_HORIZON = 15 * 60_000L

/** The flash of a row pointed at from the ruler, as long as a result card's (1.49.0). */
private const val ROW_FLASH_MILLIS = 600

/**
 * «Regla del tiempo» (1.49.0): 28 dp under the line. A 1 dp base with a tick every 15 minutes (Slate) and every hour
 * (Ash, taller), «ahora» at the left and the hour every 1, 2 or 3 hours; over it what is running ([NowRuler]). 1.55.0:
 * a short timer zooms it to 5, 15 or 30 minutes, labeled in minutes from now. It redraws once a second (every frame on
 * a scale of 15 minutes or less, while visible) from its own clock, read only while drawing, so no row recomposes; a new scale comes in over
 * [InstoMotion.Medium]. A touch near a mark (24 dp) opens the strip and flashes that row. Decorative for TalkBack.
 */
@Composable
private fun NowRulerView(items: List<NowStrip.Item>, modifier: Modifier = Modifier, onPoint: (String) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val clock = remember { mutableLongStateOf(System.currentTimeMillis()) }
  // The scale shown, so a smaller one waits for its margin ([NowRuler.HYSTERESIS]).
  val shownScale = remember { longArrayOf(0L) }
  val target by remember(items) {
    androidx.compose.runtime.derivedStateOf {
      (NowRuler.horizon(items, clock.longValue, shownScale[0].takeIf { it > 0L }) ?: NowRuler.HOUR_HORIZON).also { shownScale[0] = it }
    }
  }
  // 1.55.0: on a scale of 15 minutes or less a second is a visible jump of the notch: it is redrawn every frame, only
  // while the screen is started. Otherwise, once a second. (The ruler is not drawn with reduced motion.)
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  val started by lifecycle.currentStateAsState()
  val smooth = target <= SMOOTH_HORIZON && started.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
  LaunchedEffect(smooth) {
    if (smooth) {
      val loop: suspend () -> Unit = {
        while (true) androidx.compose.runtime.withFrameMillis { clock.longValue = System.currentTimeMillis() }
      }
      val policy = coroutineContext[androidx.compose.ui.platform.InfiniteAnimationPolicy]
      if (policy != null) policy.onInfiniteOperation(loop) else loop()
    } else while (true) {
      clock.longValue = System.currentTimeMillis()
      delay(1_000L - clock.longValue % 1_000L)
    }
  }
  val horizon = androidx.compose.animation.core.animateFloatAsState(target.toFloat(),
    tween(InstoMotion.Medium, easing = InstoMotion.Emphasized), label = "now_ruler_scale")
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val label = MaterialTheme.typography.labelSmall.copy(color = Ash)
  val point by androidx.compose.runtime.rememberUpdatedState(onPoint)
  Canvas(modifier.fillMaxWidth().height(28.dp).clearAndSetSemantics {}.pointerInput(items) {
    detectTapGestures { tap ->
      val ruler = NowRuler.build(items, System.currentTimeMillis(), horizonMillis = horizon.value.toLong()) ?: return@detectTapGestures
      NowRuler.nearest(ruler, tap.x / size.width, 24.dp.toPx() / size.width)?.let { point(it.id) }
    }
  }) {
    val ruler = NowRuler.build(items, clock.longValue, horizonMillis = horizon.value.toLong()) ?: return@Canvas
    val base = 16.dp.toPx()
    val w = size.width
    drawRect(colors.outlineVariant, topLeft = Offset(0f, base), size = Size(w, 1.dp.toPx()))
    val now = measurer.measure("ahora", label)
    drawText(now, topLeft = Offset(0f, base + 2.dp.toPx()))
    val clear = now.size.width + 8.dp.toPx()
    ruler.ticks.forEach { tick ->
      val x = tick.x * w
      val tall = if (tick.hour) 6.dp.toPx() else 3.dp.toPx()
      drawRect(if (tick.hour) Ash else Slate, topLeft = Offset(x, base - tall), size = Size(1.dp.toPx(), tall))
      tick.label?.let { text ->
        val laid = measurer.measure(text, label)
        val left = (x - laid.size.width / 2f).coerceAtMost(w - laid.size.width)
        if (left > clear) drawText(laid, topLeft = Offset(left, base + 2.dp.toPx()))
      }
    }
    val line = 2.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
    ruler.marks.forEach { mark ->
      val end = mark.endX * w
      when (mark.kind) {
        NowRuler.Kind.TIMER -> {
          // A 12 dp notch with a 4 dp head: the cursor of a timer.
          drawRect(Paper, topLeft = Offset(end - 0.5.dp.toPx(), base - 12.dp.toPx()), size = Size(1.dp.toPx(), 12.dp.toPx()))
          drawRect(Paper, topLeft = Offset(end - 2.dp.toPx(), base - 16.dp.toPx()), size = Size(4.dp.toPx(), 4.dp.toPx()))
        }
        NowRuler.Kind.SPAN, NowRuler.Kind.OPEN -> {
          drawLine(Paper, Offset(0f, base), Offset(end, base), strokeWidth = line, pathEffect = if (mark.dashed) dash else null)
          if (mark.kind == NowRuler.Kind.SPAN && !mark.arrow) {
            drawRect(Paper, topLeft = Offset(end - 0.5.dp.toPx(), base - 6.dp.toPx()), size = Size(1.dp.toPx(), 6.dp.toPx()))
          }
        }
      }
      if (mark.arrow) {
        // Past the edge: a 4 dp arrowhead.
        val tip = w
        val a = 4.dp.toPx()
        drawPath(Path().apply { moveTo(tip, base); lineTo(tip - a, base - a); lineTo(tip - a, base + a); close() }, Paper)
      }
    }
  }
}
