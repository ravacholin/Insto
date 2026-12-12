package com.example.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.ActionResultCard
import com.example.phone.OutcomeVerdict
import com.example.phone.ResultCardText
import com.example.phone.ResultUndoPolicy
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.carbonPlate
import com.example.ui.theme.cascadeIn
import com.example.ui.theme.rememberCascade
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * The one result card for every action of the panel, always the same height: the verdict's title, one line of what
 * happened, the reason when it failed, a main button and, only when it can, «Deshacer» for about six seconds. A thin
 * line under «Deshacer» shrinks with the time left (drawn, never recomposed; absent with reduced motion). Signal red
 * only for a failure; a success flashes its outline in Paper once. TalkBack hears the title, the line and the reason once; the buttons are read on their own.
 */
/**
 * 1.74.0, Insto Carbon: inside the pill the result and answer cards drop their container and border and keep their
 * type: the verdict, the datum and the line carry the hierarchy. Inicio provides nothing and keeps its cards.
 */
val LocalBareCards = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
fun ResultCard(
  card: ActionResultCard,
  primaryLabel: String,
  onPrimary: () -> Unit,
  onUndo: () -> Unit,
  modifier: Modifier = Modifier,
  onAction: (com.example.phone.InfoAction) -> Unit = {},
  /** 1.45.0: the one-touch fix of a step that failed ([ActionResultCard.fixError]). */
  onFix: (com.example.ui.PanelFix) -> Unit = {},
) {
  val colors = MaterialTheme.colorScheme
  // 1.45.0: the live media card follows the session while it is on screen; a scene's card counts down.
  val context = androidx.compose.ui.platform.LocalContext.current
  var live by remember(card.id, card.media) { mutableStateOf(card.media) }
  val watched = card.media?.packageName
  if (watched != null) androidx.compose.runtime.DisposableEffect(card.id, watched) {
    val watch = com.example.phone.MediaNow.watch(context, watched) { snapshot -> live = snapshot ?: live?.copy(playing = false) }
    onDispose { runCatching { watch?.close() } }
  }
  var wallNow by remember(card.id) { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(card.id, card.endsAt) {
    if (card.endsAt == null) return@LaunchedEffect
    while (true) { wallNow = System.currentTimeMillis(); delay(15_000) }
  }
  val countdown = card.endsAt?.let { com.example.phone.SceneText.remaining(it, wallNow) }
  // 1.55.0: a timer's card reads its timer once, off the main thread, and then counts by itself: its time rolls, its
  // thread shortens (read while drawing) and its last ten seconds turn Paper, like the strip's row. A change made from
  // the panel brings a new card.
  var timer by remember(card.id) { mutableStateOf<com.example.ui.NowStrip.Item?>(null) }
  LaunchedEffect(card.id, card.timerId) {
    val id = card.timerId ?: return@LaunchedEffect
    timer = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.ui.NowStripSources.timer(context, id) }
  }
  val timerClock = remember(card.id) { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
  val shownTimer = timer?.takeIf { card.media == null }
  val timerTicking = shownTimer != null && shownTimer.paused == null
  LaunchedEffect(card.id, timerTicking) {
    while (timerTicking) {
      timerClock.longValue = System.currentTimeMillis()
      delay(1_000L - timerClock.longValue % 1_000L)
    }
  }
  val fix = card.fixError?.let(com.example.ui.PanelErrors::fixFor)
  val media = live
  val failed = card.verdict == OutcomeVerdict.NOT_ACHIEVED
  val spotifyFailure = com.example.phone.SpotifyProblem.of(card.fixError) != null
  val reduced = rememberReducedMotion()
  var undoOpen by remember(card) { mutableStateOf(ResultUndoPolicy.open(card, SystemClock.elapsedRealtime())) }
  val left = remember(card) { Animatable(1f) }
  LaunchedEffect(card) {
    val until = card.undoUntil ?: return@LaunchedEffect
    val remaining = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    if (!reduced) left.animateTo(0f, tween(remaining.toInt(), easing = LinearEasing)) else delay(remaining)
    undoOpen = false
  }
  // Success flash (1.40.1): the outline starts in Paper and settles back to its color, once per card. Keyed by id, so
  // neither a recomposition nor a return from «Comprobando…» to the same card plays it again. Read while drawing: no
  // frame recomposes the card. None with reduced motion. No extra haptic: the DONE phase already has its own.
  val flash = remember(card.id) { Animatable(0f) }
  var flashed by remember(card.id) { mutableStateOf(false) }
  val succeeded = card.verdict == OutcomeVerdict.VERIFIED && !card.verifying
  LaunchedEffect(card.id, succeeded) {
    // Back to «Comprobando…» halfway through: the outline returns to its color at once, and the flash is spent.
    if (!succeeded || reduced) { flash.snapTo(0f); return@LaunchedEffect }
    if (flashed) return@LaunchedEffect
    flashed = true
    flash.snapTo(1f)
    flash.animateTo(0f, tween(FLASH_MILLIS, easing = InstoMotion.Emphasized))
  }
  // «La frase se convierte en la acción» (1.49.0): the words of the phrase this card shares fly to its title and line,
  // once per card id (neither «Comprobando…» → «Hecho», a recomposition nor a rotation flies them again). Not for a
  // failure, an undo or the media card, and never with reduced motion. The card only says where its texts are.
  val flight = com.example.ui.components.LocalWordFlight.current
  if (flight != null) {
    androidx.compose.runtime.DisposableEffect(flight, card.id) { onDispose { flight.forget(card.id) } }
    var flown by androidx.compose.runtime.saveable.rememberSaveable("flight:${card.id}") { mutableStateOf(false) }
    LaunchedEffect(card.id) {
      if (flown || reduced || failed || card.isUndo || card.media != null) return@LaunchedEffect
      flown = true
      flight.fly(card.id, card.title, card.line)
    }
  }
  val titleText = flight?.card(card.id, line = false)
  val lineText = flight?.card(card.id, line = true)
  // 1.78.0 (Carbon Materials): outside the pill, an informational plate with the card corners; only a failure keeps an
  // outline, in Signal, and a success flashes one in Paper over the plate's edge.
  val shape = com.example.ui.theme.InstoCarbon.card
  val bare = LocalBareCards.current
  Surface(
    shape = shape,
    color = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = colors.onSurface,
    border = if (bare || !failed) null else BorderStroke(1.dp, colors.error),
    modifier = modifier.fillMaxWidth()
      .then(if (bare) Modifier else Modifier.carbonPlate(shape))
      .then(if (spotifyFailure) Modifier.heightIn(min = CARD_HEIGHT) else Modifier.height(CARD_HEIGHT)).testTag("overlay_result").drawWithContent {
      drawContent()
      val alpha = flash.value
      // Bare (the pill): no outline to flash; the microphone flashes instead.
      if (alpha <= 0f || bare) return@drawWithContent
      // Over the 1 dp border, inset like it, so outline → Paper is a plain blend of the same line.
      val stroke = 1.dp.toPx()
      val outline = shape.createOutline(Size(size.width - stroke, size.height - stroke), layoutDirection, this)
      translate(stroke / 2, stroke / 2) { drawOutline(outline, colors.onSurface.copy(alpha = alpha), style = Stroke(stroke)) }
    },
  ) {
    // The verdict, then the buttons, one after the other (1.42.0); once per card: neither «Comprobando…» → «Hecho» nor
    // a recomposition plays it again.
    val cascade = rememberCascade("result:${card.id}")
    Column(Modifier.timerThread(shownTimer) { timerClock.longValue }.padding(horizontal = if (bare) 0.dp else 12.dp, vertical = 10.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.cascadeIn(cascade, 0).fillMaxWidth().clearAndSetSemantics {
          liveRegion = LiveRegionMode.Polite
          contentDescription = listOfNotNull(media?.let(::mediaTitle) ?: card.title, media?.line ?: card.line,
            card.reason ?: card.note ?: countdown).joinToString(". ")
        }) {
        // 1.78.0, Carbon Alive: «Comprobando…» is a dashed ring that turns, not the phone's working rail; handed over
        // or unconfirmed is an open ring (neither check nor cross); confirmed the check; failed the cross.
        CarbonGlyph(com.example.ui.CarbonActivity.ofResult(card.verdict, card.verifying))
        Column(Modifier.weight(1f)) {
          // «Comprobando…» is discreet: the secondary color until Android reports the new state.
          Text(media?.let(::mediaTitle) ?: card.title, style = MaterialTheme.typography.titleSmall,
            color = if (failed) colors.error else if (card.verifying) colors.onSurfaceVariant else colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            onTextLayout = { titleText?.layout = it }, modifier = Modifier.flightTarget(flight, card.id, titleText, line = false))
          Text(media?.line ?: card.line, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            onTextLayout = { lineText?.layout = it }, modifier = Modifier.flightTarget(flight, card.id, lineText, line = true))
          // The reason's slot is always there, empty or not: the card never changes height.
          Text((card.reason ?: card.note ?: countdown).orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            maxLines = if (spotifyFailure) 5 else 1, overflow = TextOverflow.Ellipsis)
        }
        // Outside the row's one sentence for TalkBack, which already says what the card says: decorative, like the strip.
        shownTimer?.let { item ->
          TimerDigits(item, timerClock.longValue, MaterialTheme.typography.titleSmall, colors.onSurfaceVariant)
        }
      }
      if (spotifyFailure) Spacer(Modifier.height(6.dp)) else Spacer(Modifier.weight(1f))
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.cascadeIn(cascade, 1)) {
        OutlinedButton(onClick = onPrimary, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 40.dp)
          .testTag("overlay_result_primary")) { Text(primaryLabel) }
        // 1.45.0: the media card's three buttons, on the session that played; they follow its state.
        if (media != null) {
          val controls = listOf(
            Triple(com.example.phone.MediaOp.PREVIOUS, androidx.compose.material.icons.Icons.Filled.SkipPrevious, "Anterior"),
            if (media.playing) Triple(com.example.phone.MediaOp.PAUSE, androidx.compose.material.icons.Icons.Filled.Pause, "Pausa")
            else Triple(com.example.phone.MediaOp.PLAY, androidx.compose.material.icons.Icons.Filled.PlayArrow, "Seguir"),
            Triple(com.example.phone.MediaOp.NEXT, androidx.compose.material.icons.Icons.Filled.SkipNext, "Siguiente"),
          )
          controls.forEach { (op, icon, label) ->
            com.example.ui.theme.IconButton(onClick = {
              if (com.example.phone.MediaNow.control(context, media.packageName, op) && op != com.example.phone.MediaOp.NEXT &&
                op != com.example.phone.MediaOp.PREVIOUS) live = media.copy(playing = op == com.example.phone.MediaOp.PLAY)
            }, enabled = when (op) {
              com.example.phone.MediaOp.PREVIOUS -> media.canPrevious
              com.example.phone.MediaOp.NEXT -> media.canNext
              else -> true
            }, modifier = Modifier.testTag("overlay_result_media")) {
              androidx.compose.material3.Icon(icon, contentDescription = label)
            }
          }
        }
        // A step that failed for lack of a permission (a scene's): its fix, one touch.
        if (fix != null && !(undoOpen && !card.isUndo && media != null)) {
          TextButton(onClick = { onFix(fix) }, modifier = Modifier.testTag("overlay_result_fix")) {
            Text(com.example.ui.PanelErrors.label(fix), maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        // No disabled «Deshacer»: when it cannot be undone, there is no button at all.
        // Follow-ups on the device just used (Omniremote): never together with «Deshacer», at most two.
        if (!spotifyFailure && !(undoOpen && !card.isUndo) && media == null && fix == null) card.actions.take(2).forEach { action ->
          TextButton(onClick = { onAction(action) }, modifier = Modifier.testTag("overlay_result_action")) {
            Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        if (undoOpen && !card.isUndo) Box {
          TextButton(onClick = { undoOpen = false; onUndo() }, modifier = Modifier.testTag("overlay_result_undo")) {
            Text(ResultCardText.UNDO)
          }
          if (!reduced) Box(Modifier.align(Alignment.BottomCenter).width(56.dp).height(2.dp).drawBehind {
            drawRect(colors.onSurface, size = Size(size.width * left.value, size.height))
          })
        }
      }
      if (spotifyFailure) card.actions.take(2).forEach { action ->
        TextButton(onClick = { onAction(action) }, modifier = Modifier.testTag("overlay_result_action")) { Text(action.label) }
      }
    }
  }
}

/**
 * A text of the card a word flies to (1.49.0): it says where it is and, while the word is on its way, hides the range
 * it lands on, which appears at once when the word arrives. Read while drawing.
 */
private fun Modifier.flightTarget(flight: WordFlight?, cardId: Long, placed: WordFlight.Placed?, line: Boolean): Modifier =
  if (flight == null || placed == null) this else this.onGloballyPositioned { placed.coords = it }.drawWithContent {
    val hidden = flight.hidden(cardId, line)
    val layout = placed.layout
    if (hidden.isEmpty() || layout == null) drawContent()
    else clipPath(WordFlight.paths(layout, hidden), ClipOp.Difference) { this@drawWithContent.drawContent() }
  }

private val CARD_HEIGHT = 148.dp
private const val FLASH_MILLIS = 600

/** «Spotify · Sonando». */
private fun mediaTitle(media: com.example.phone.MediaSnapshot): String = media.app + " · " + if (media.playing) "Sonando" else "En pausa"


