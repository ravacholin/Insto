package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.speech.DictationController
import com.example.ui.CarbonActivity
import com.example.ui.components.CarbonGlyph
import com.example.ui.components.CarbonTextField
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.carbonPlate
import com.example.ui.theme.carbonRule
import com.example.ui.theme.carbonWell
import com.example.ui.theme.rememberCalmMotion
import com.example.ui.theme.rememberReducedMotion

/** What the finished dictation's card is doing: showing the text, editing it, or asking «IA» what to do. */
internal enum class DictationMode { SHOW, EDIT, ASK }

/**
 * Carbon Dictation (1.82.0): the composition the transcriber takes, read from the controller's real state and the
 * card's own mode; nothing here is a state of the dictation. Pure, so it is tested without Compose.
 * - [CAPTURE]: listening, writing phrases or finishing: the text is a recording, cut into a well (sunken), the
 *   voice's trace over it; the composer's kinetic circle ends it.
 * - [REVIEW]: the finished text on the plate itself, editorial, with its destinations and tools.
 * - [EDIT] and [ASK]: the person changes the text, or tells «IA» what to do with it.
 * - [WORKING]: «IA» is rewriting it: the text steps back and a line runs over it.
 * - [FAULT]: nothing usable came out (an error with no text): the reason, and closing.
 */
internal enum class DictationSurface {
  CAPTURE, REVIEW, EDIT, ASK, WORKING, FAULT;

  /** The text sits in a well (a recording still being made) rather than on the plate. */
  val sunken: Boolean get() = this == CAPTURE || this == EDIT

  companion object {
    fun of(state: DictationController.State, mode: DictationMode): DictationSurface {
      val done = state.phase == DictationController.Phase.DONE
      return when {
        state.rewriting -> WORKING
        !done && state.phase != DictationController.Phase.OFF -> CAPTURE
        state.text.isBlank() && (state.error != null || state.failed > 0) -> FAULT
        done && mode == DictationMode.EDIT -> EDIT
        done && mode == DictationMode.ASK -> ASK
        else -> REVIEW
      }
    }
  }
}

/** Carbon Dictation's small readings (1.82.0): pure, for the instrument's head. */
internal object DictationReadout {
  /** Words in the consolidated text (what would be copied or sent); the provisional rest does not count. */
  fun words(text: String): Int = text.trim().split(Regex("\\s+")).count { it.any(Char::isLetterOrDigit) }
}

/**
 * Carbon Dictation (1.82.0): the transcriber as a writing instrument. In Insto Main (1.86.0: only there; the pill's
 * pencil opens it, [com.example.ui.DictationHandoff]) what has been transcribed so far while the person speaks, and once the composer's circle (or the pencil) ends it the whole text,
 * selectable, with «Editar», «IA», «Deshacer» after either, and where it goes.
 *
 * One column whose parts change by [DictationSurface]: a head (Carbon Alive's mark, what it is, the real state in mono
 * and the word count), the voice's trace while listening, the text (protagonist: in a well while it is captured, on
 * the plate once it is read), and only the controls the moment needs. It takes the page above the composer and the
 * text has all of it. Editing or asking «IA» ([onWriting]), the composer steps aside so the keyboard leaves the field
 * and the head's actions in sight.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DictationCard(
  state: DictationController.State,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  onEdit: (String) -> Unit = {},
  onRewrite: (String) -> Unit = {},
  onUndo: () -> Unit = {},
  /** 1.79.0: where the finished text goes ([DictationController.Destination]). */
  onDestination: (DictationController.Destination) -> Unit = {},
  /** 1.86.0: the person is writing in the card (editing the text or an «IA» instruction), or stopped. */
  onWriting: (Boolean) -> Unit = {},
  /** 1.113.0: the phrases without text, transcribed again from their kept recordings. */
  onRetry: () -> Unit = {},
) {
  val done = state.phase == DictationController.Phase.DONE
  var mode by rememberSaveable { mutableStateOf(DictationMode.SHOW) }
  var draft by rememberSaveable { mutableStateOf("") }
  var instruction by rememberSaveable { mutableStateOf("") }
  var asked by rememberSaveable { mutableStateOf(false) }
  // A new dictation, or one closed, starts showing its text again.
  LaunchedEffect(done) { if (!done) mode = DictationMode.SHOW }
  // So does another one opened over it (1.113.0).
  var shownId by rememberSaveable { mutableStateOf(state.id) }
  LaunchedEffect(state.id) { if (state.id != shownId) { shownId = state.id; mode = DictationMode.SHOW; instruction = ""; asked = false } }
  // «IA» answered: the new text is shown; a failure keeps the question open with its reason.
  LaunchedEffect(state.rewriting) {
    if (state.rewriting || !asked) return@LaunchedEffect
    asked = false
    if (state.rewriteError == null) { mode = DictationMode.SHOW; instruction = "" }
  }
  val surface = DictationSurface.of(state, mode)
  val writing = surface == DictationSurface.EDIT || surface == DictationSurface.ASK
  val writingNow by androidx.compose.runtime.rememberUpdatedState(onWriting)
  LaunchedEffect(writing) { writingNow(writing) }
  androidx.compose.runtime.DisposableEffect(Unit) { onDispose { writingNow(false) } }
  val reduced = rememberReducedMotion()
  // One scroll for the text in every mode but editing: changing mode keeps the reading position.
  val scroll = rememberScrollState()
  // The newest words stay in sight while the text grows.
  LaunchedEffect(state.text, state.interim) {
    if (!done) { if (reduced) scroll.scrollTo(scroll.maxValue) else scroll.animateScrollTo(scroll.maxValue) }
  }
  val canApply = !state.rewriting && instruction.isNotBlank() && state.text.isNotBlank()
  val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
  val apply: () -> Unit = {
    if (canApply) { keyboard?.hide(); asked = true; onRewrite(instruction) }
  }
  val activity = CarbonActivity.ofDictation(state)
  // 1.110.0: back leaves editing or «IA» for the text; from the text it is the screen's, which leaves the dictation.
  androidx.activity.compose.BackHandler(enabled = done && mode != DictationMode.SHOW) { mode = DictationMode.SHOW }
  Column(
    // Insto Main's page (1.86.0: the only one; the pill opens it): a graphite plate on the matte page (a placa's
    // corners), so its wells read as cut into it.
    modifier.fillMaxWidth()
      .carbonPlate(InstoCarbon.card).padding(horizontal = InstoCarbon.Space.l, vertical = InstoCarbon.Space.m)
      .testTag("overlay_dictation_card"),
    verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.m),
  ) {
    DictationHead(state, activity, count = surface != DictationSurface.EDIT && surface != DictationSurface.ASK) {
      // Editing or asking «IA», the card's actions stay up here, always in sight: the panel may cut what is below.
      // 1.117.0: the capture's own pair, the way out and the circle that finishes.
      if (surface == DictationSurface.EDIT) {
        HeadPair(
          cancel = stringResource(R.string.dictation_edit_cancel), cancelTag = "overlay_dictation_edit_cancel",
          accept = stringResource(R.string.dictation_edit_save), acceptTag = "overlay_dictation_edit_save",
          reduced = reduced, onCancel = { mode = DictationMode.SHOW }, onAccept = { onEdit(draft); mode = DictationMode.SHOW })
      }
      if (done && mode == DictationMode.ASK) {
        HeadPair(
          cancel = stringResource(R.string.dictation_edit_cancel), cancelTag = "overlay_dictation_ai_cancel",
          accept = stringResource(R.string.dictation_ai_apply), acceptTag = "overlay_dictation_ai_apply",
          reduced = reduced, onCancel = { mode = DictationMode.SHOW }, onAccept = apply,
          canCancel = !state.rewriting, canAccept = canApply)
      }
    }
    // The voice's trace: what the microphone hears right now, only while it listens (never a decoration).
    AnimatedVisibility(state.phase == DictationController.Phase.LISTENING,
      enter = if (reduced) EnterTransition.None else expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized),
        expandFrom = Alignment.Top) + fadeIn(tween(InstoMotion.Medium)),
      exit = if (reduced) ExitTransition.None else shrinkVertically(tween(InstoMotion.Medium, easing = InstoMotion.Exit),
        shrinkTowards = Alignment.Top) + fadeOut(tween(InstoMotion.Short))) {
      DictationTrace(listening = state.hearing, reduced = reduced)
    }
    val textModifier = Modifier.weight(1f, fill = surface != DictationSurface.ASK)
    if (surface == DictationSurface.EDIT) {
      CarbonTextField(draft, { draft = it },
        textStyle = readingStyle(capture = false),
        modifier = textModifier.fillMaxWidth()
          .heightIn(min = 120.dp)
          .testTag("overlay_dictation_edit_field"))
    } else DictationText(state, surface, scroll, reduced, textModifier)
    DictationNotes(state, onRetry.takeIf { mode == DictationMode.SHOW })
    if (surface == DictationSurface.ASK) {
      Column(verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s)) {
        Text(stringResource(R.string.dictation_ai_question).uppercase(), style = InstoCarbon.kicker(),
          color = InstoCarbon.Content.tertiary, modifier = Modifier.semantics { heading() })
        CarbonTextField(instruction, { instruction = it },
          enabled = !state.rewriting,
          placeholder = { Text(stringResource(R.string.dictation_ai_hint)) },
          // Enter applies it: an instruction needs no new lines.
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
          keyboardActions = KeyboardActions(onSend = { apply() }),
          maxLines = 4,
          modifier = Modifier.fillMaxWidth().testTag("overlay_dictation_ai_field"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s),
          verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s)) {
          listOf(
            R.string.dictation_ai_suggestion_fillers to SUGGESTION_FILLERS,
            R.string.dictation_ai_suggestion_formal to SUGGESTION_FORMAL,
            R.string.dictation_ai_suggestion_punctuation to SUGGESTION_PUNCTUATION,
          ).forEach { (label, prompt) ->
            CarbonCapsule {
              CapsuleAction(stringResource(label), onClick = { instruction = prompt }, enabled = !state.rewriting)
            }
          }
        }
      }
    }
    if (state.rewriting) {
      Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("overlay_dictation_ai_working")) {
        CarbonGlyph(CarbonActivity.INTERPRETING, size = 14.dp)
        Spacer(Modifier.width(InstoCarbon.Space.s))
        Text(stringResource(R.string.dictation_ai_working), style = InstoCarbon.datum(), color = InstoCarbon.Content.secondary)
      }
    }
    state.rewriteError?.let {
      DictationFault(it, Modifier.testTag("overlay_dictation_ai_error"))
    }
    // Where the text goes: never while it is edited or «IA» works on it; the last one used leads.
    if (mode == DictationMode.SHOW && state.choosable) DictationDestinations(state, reduced, onDestination)
    DictationFooter(state, mode, reduced, onClose, onUndo,
      onEdit = { draft = state.text; mode = DictationMode.EDIT },
      onAsk = { mode = DictationMode.ASK })
  }
}

/**
 * The instrument's head: Carbon Alive's mark for what the dictation really does (the pencil at rest), what it is in
 * mono capitals, the state as a datum (a polite live region), the word count on the right and, editing or asking,
 * the actions ([actions]).
 */
@Composable
private fun DictationHead(
  state: DictationController.State, activity: CarbonActivity,
  /** Editing or asking, the head holds the actions and the count steps aside, so the state still reads whole. */
  count: Boolean,
  actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
  val title = state.replyTo?.let { stringResource(R.string.dictation_reply_title, it) } ?: stringResource(R.string.dictation_title)
  val words = DictationReadout.words(state.text)
  Column(Modifier.fillMaxWidth().carbonRule().padding(bottom = InstoCarbon.Space.s)) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        if (activity == CarbonActivity.AVAILABLE) Icon(Icons.Filled.Edit, null, tint = InstoCarbon.Content.secondary,
          modifier = Modifier.size(16.dp))
        else CarbonGlyph(activity, size = 16.dp)
      }
      Spacer(Modifier.width(InstoCarbon.Space.m))
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title.uppercase(), style = InstoCarbon.kicker(), color = InstoCarbon.Content.tertiary, maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.semantics { heading(); contentDescription = title }.testTag("overlay_dictation_title"))
        Text(
          // 1.80.0: the real state; a change of engine that works out shows no error.
          stringResource(when {
            state.recovering > 0 -> R.string.dictation_recovering
            state.phase == DictationController.Phase.LISTENING && state.switched && state.pending > 0 -> R.string.dictation_switching
            state.phase == DictationController.Phase.LISTENING && state.engine == DictationController.Engine.LIVE ->
              if (state.hearing) R.string.dictation_live_hearing else R.string.dictation_live
            state.phase == DictationController.Phase.LISTENING ->
              if (state.hearing) R.string.dictation_hearing else R.string.dictation_listening
            state.phase == DictationController.Phase.FINISHING -> R.string.dictation_finishing
            state.incomplete -> R.string.dictation_incomplete
            else -> R.string.dictation_done
          }),
          style = InstoCarbon.datum(),
          color = if (state.incomplete && state.phase == DictationController.Phase.DONE) InstoCarbon.Content.primary
            else InstoCarbon.Content.secondary,
          maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("overlay_dictation_status"),
        )
      }
      // The count of what would be copied or sent, in mono; TalkBack hears it as words.
      if (count && words > 0) {
        val spoken = pluralStringResource(R.plurals.dictation_words, words, words)
        Text(InstoCarbonDigits.words(words), style = InstoCarbon.datum(), color = InstoCarbon.Content.tertiary,
          maxLines = 1, modifier = Modifier.padding(start = InstoCarbon.Space.s)
            .semantics { contentDescription = spoken }.testTag("overlay_dictation_words"))
      }
      actions()
    }
  }
}

/** «142 PAL.»: the count in the head, short enough to sit beside the state at any width. */
private object InstoCarbonDigits {
  fun words(count: Int): String = if (count == 1) "1 PAL." else "$count PAL."
}

/**
 * The voice's trace while the dictation listens: the panel's own wave ([com.example.ui.components.VoiceWave]) on the
 * live microphone level ([LocalFloatingLevel]), the recent past running right to left in Paper; when nothing is heard,
 * in Ash. Reduced motion: still bars on the current level. Decorative for TalkBack (the head says the state).
 */
@Composable
private fun DictationTrace(listening: Boolean, reduced: Boolean) {
  val level = LocalFloatingLevel.current
  val clock = com.example.ui.components.rememberVoiceWaveClock(capturing = true, reduced = reduced) { level?.value ?: 0f }
  val ink by animateFloatAsState(if (listening) 1f else 0f, tween(InstoMotion.Medium), label = "dictation_trace_ink")
  com.example.ui.components.VoiceWave(clock, { level?.value ?: 0f },
    androidx.compose.ui.graphics.lerp(InstoCarbon.Content.tertiary, InstoCarbon.Content.primary, ink),
    Modifier.fillMaxWidth().height(40.dp).testTag("overlay_dictation_trace"))
}

/** The reading type: larger while captured (the words arrive and are read at a glance), editorial once finished. */
@Composable
private fun readingStyle(capture: Boolean): TextStyle {
  val size = if (capture) 22f else 19f
  return MaterialTheme.typography.bodyLarge.copy(fontSize = size.sp, lineHeight = (size * 1.5f).sp,
    fontWeight = if (capture) FontWeight.Medium else FontWeight.Normal, letterSpacing = (-size * 0.01f).sp)
}

/**
 * The text, protagonist. Captured: in a well, the consolidated words in Paper and what Live still hears after them in
 * Ash italics, with the writing head (a 2 dp bar) at the end of what has arrived. Read: on the plate, editorial. While
 * «IA» works: dimmed, and a stretch of light runs along its upper edge (still with calm motion). The well comes and goes
 * with a crossfade, so the text does not move when the dictation ends. One scroll for every mode.
 */
@Composable
private fun DictationText(
  state: DictationController.State, surface: DictationSurface, scroll: androidx.compose.foundation.ScrollState,
  reduced: Boolean, modifier: Modifier,
) {
  val done = state.phase == DictationController.Phase.DONE
  val capture = surface == DictationSurface.CAPTURE
  val well by animateFloatAsState(if (surface.sunken) 1f else 0f, if (reduced) tween(0) else
    tween(InstoMotion.Long, easing = InstoMotion.Emphasized), label = "dictation_well")
  val dim by animateFloatAsState(if (surface == DictationSurface.WORKING) 0.45f else 1f, if (reduced) tween(0) else
    tween(InstoMotion.Medium), label = "dictation_dim")
  val calm = rememberCalmMotion()
  val sweep = if (surface == DictationSurface.WORKING && !calm) rememberInfiniteTransition(label = "dictation_ai")
    .animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing), RepeatMode.Restart), label = "dictation_ai_t")
    else null
  val empty = state.text.isBlank() && (done || state.interim.isBlank())
  // 1.80.0: what Live still hears follows the consolidated text, lighter and in italics; it is never copied nor sent.
  val shown = if (empty) AnnotatedString(stringResource(if (done) R.string.dictation_empty_done else R.string.dictation_empty_listening))
  else buildAnnotatedString {
    append(state.text)
    if (!done && state.interim.isNotBlank()) {
      if (state.text.isNotBlank()) append(' ')
      pushStyle(SpanStyle(color = InstoCarbon.Content.tertiary, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Normal))
      append(state.interim)
      pop()
    }
  }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val head = InstoCarbon.Content.primary
  Box(modifier.fillMaxWidth()) {
    // The well, faded rather than swapped: the text inside never moves.
    Box(Modifier.matchParentSize().graphicsLayer { alpha = well }.carbonWell(InstoCarbon.field))
    SelectionContainer {
      Text(
        shown,
        style = readingStyle(capture),
        color = if (empty) InstoCarbon.Content.tertiary else InstoCarbon.Content.primary,
        onTextLayout = { layout = it },
        modifier = Modifier.fillMaxWidth()
          .verticalScroll(scroll)
          // The same inset in and out of the well: the words never move when the dictation ends.
          .padding(horizontal = InstoCarbon.Space.l, vertical = InstoCarbon.Space.m)
          .graphicsLayer { alpha = dim }
          .drawWithContent {
            drawContent()
            // The writing head: where the next words will land, only while capturing something.
            val result = layout
            if (capture && !empty && result != null) {
              val box = result.getCursorRect(result.layoutInput.text.length)
              drawRect(head, Offset(box.left + 2.dp.toPx(), box.top + box.height * 0.12f),
                Size(2.dp.toPx(), box.height * 0.76f))
            }
          }
          .testTag("overlay_dictation_text"),
      )
    }
    sweep?.let { t ->
      Box(Modifier.matchParentSize().clearAndSetSemantics {}.drawBehind {
        val span = size.width * 0.3f
        val x = -span + (size.width + span) * t.value
        drawLine(Brush.horizontalGradient(0f to Color.Transparent, 1f to InstoCarbon.Content.primary.copy(alpha = 0.7f),
          startX = x, endX = x + span), Offset(x.coerceAtLeast(0f), 0.5f), Offset((x + span).coerceAtMost(size.width), 0.5f),
          strokeWidth = 1.5.dp.toPx())
      })
    }
  }
}

/** Phrases still on their way, and what could not be transcribed: data, in mono; a failure in Signal, with its text. */
@Composable
private fun DictationNotes(state: DictationController.State, onRetry: (() -> Unit)?) {
  val done = state.phase == DictationController.Phase.DONE
  if (state.pending > 0 && !done) {
    Text(pluralStringResource(R.plurals.dictation_pending, state.pending, state.pending),
      style = InstoCarbon.datum(), color = InstoCarbon.Content.secondary)
  }
  if (state.keptPrevious) Text(stringResource(R.string.dictation_kept_previous), style = InstoCarbon.datum(),
    color = InstoCarbon.Content.secondary, modifier = Modifier.testTag("overlay_dictation_kept_previous"))
  state.stopped?.let { why ->
    val reason = stringResource(when (why) {
      DictationController.Stop.AWAY -> R.string.dictation_stopped_away
      DictationController.Stop.CLOSED -> R.string.dictation_stopped_closed
    })
    val kept = if (done && !state.unsaved && (state.text.isNotBlank() || state.failed > 0)) " " + stringResource(R.string.dictation_kept) else ""
    Text(reason + kept, style = InstoCarbon.datum(), color = InstoCarbon.Content.secondary,
      modifier = Modifier.testTag("overlay_dictation_stopped"))
  }
  // 1.113.0: only on screen until it can be written: said by itself, whatever else happened.
  if (state.unsaved) DictationFault(DictationController.NOT_SAVED, Modifier.testTag("overlay_dictation_unsaved"))
  val error = state.error?.takeIf { !state.unsaved || it != DictationController.NOT_SAVED }
  if (state.failed > 0) {
    val missing = pluralStringResource(R.plurals.dictation_failed, state.failed, state.failed)
    val lost = if (state.lost > 0) pluralStringResource(R.plurals.dictation_lost, state.lost, state.lost) else null
    DictationFault(listOfNotNull(missing, error, lost).joinToString(" "))
  } else error?.let { DictationFault(it) }
  if (state.appended) Text(stringResource(R.string.dictation_appended), style = InstoCarbon.datum(),
    color = InstoCarbon.Content.secondary, modifier = Modifier.testTag("overlay_dictation_appended"))
  if (done && state.failed > state.lost && onRetry != null) {
    CarbonCapsule {
      CapsuleAction(stringResource(if (state.retrying) R.string.dictation_retrying else R.string.dictation_retry),
        onClick = onRetry, icon = Icons.Filled.Replay, enabled = state.retryable,
        modifier = Modifier.testTag("overlay_dictation_retry"))
    }
  }
}

/** An error, never told by colour alone: a 2 dp Signal bar beside the sentence, which says it. */
@Composable
private fun DictationFault(text: String, modifier: Modifier = Modifier) {
  val signal = InstoCarbon.Content.signal
  Text(text, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.primary,
    modifier = modifier.fillMaxWidth().drawBehind {
      drawRect(signal, size = Size(2.dp.toPx(), size.height))
    }.padding(start = InstoCarbon.Space.m))
}

/** The head's two circles while the person writes: leave it as it was, or take it. */
@Composable
private fun HeadPair(
  cancel: String, cancelTag: String, accept: String, acceptTag: String, reduced: Boolean,
  onCancel: () -> Unit, onAccept: () -> Unit, canCancel: Boolean = true, canAccept: Boolean = true,
) {
  Row(horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.m)) {
    CarbonSatellite(cancel, Icons.Filled.Close, onCancel, cancelTag, reduced, enabled = canCancel, diameter = 48.dp)
    CarbonSatellite(accept, Icons.Filled.Check, onAccept, acceptTag, reduced, enabled = canAccept, primary = true, diameter = 48.dp)
  }
}

/**
 * Where the finished text goes: the one used last (or the first) leads, in Paper; the others follow in graphite. Same
 * destinations, same order, same tags as before. 1.117.0: circles of the capture's family with their word under them,
 * evenly spread in one row, so on a small phone the text keeps its room.
 */
@Composable
private fun DictationDestinations(
  state: DictationController.State, reduced: Boolean, onDestination: (DictationController.Destination) -> Unit,
) {
  Row(Modifier.fillMaxWidth().testTag("overlay_dictation_destinations")) {
    state.destinations.forEachIndexed { index, destination ->
      val label = destinationLabel(destination, state.replyTo)
      CarbonSatelliteAction(
        label = label,
        // Under its circle, the agent and whoever is answered are just their names: the icon says the rest. A long name
        // with hyphens breaks after one, not in the middle of a word.
        caption = when (destination) {
          DictationController.Destination.AGENT -> agentName().replace("-", "-\u200B")
          DictationController.Destination.REPLY -> state.replyTo ?: label
          else -> label
        },
        icon = destinationIcon(destination), onClick = { onDestination(destination) },
        tag = destinationTag(destination), reducedMotion = reduced, primary = index == 0, modifier = Modifier.weight(1f))
    }
  }
}

/**
 * The foot: while capturing, nothing (the composer's circle ends it and its «Cancelar» discards it, 1.110.0); once read, the
 * tools under a rule: closing is a circle on the left, and undo, edit and «IA» share a capsule on the right (1.117.0).
 * Editing or asking, the head has them.
 */
@Composable
private fun DictationFooter(
  state: DictationController.State, mode: DictationMode, reduced: Boolean, onClose: () -> Unit, onUndo: () -> Unit,
  onEdit: () -> Unit, onAsk: () -> Unit,
) {
  when (state.phase) {
    DictationController.Phase.LISTENING, DictationController.Phase.FINISHING -> Unit
    else -> if (mode == DictationMode.SHOW) Row(Modifier.fillMaxWidth().carbonRule(top = true)
      .padding(top = InstoCarbon.Space.m), verticalAlignment = Alignment.CenterVertically) {
      CarbonSatellite(stringResource(R.string.dictation_close), Icons.Filled.Close, onClose, "overlay_dictation_close", reduced,
        diameter = 48.dp)
      Spacer(Modifier.weight(1f))
      CarbonCapsule {
        if (state.previous != null) CapsuleAction(stringResource(R.string.dictation_undo), onUndo,
          Modifier.testTag("overlay_dictation_undo"), Icons.AutoMirrored.Filled.Undo, caption = false, enabled = state.editable)
        CapsuleAction(stringResource(R.string.dictation_edit), onEdit, Modifier.testTag("overlay_dictation_edit"),
          Icons.Filled.Edit, enabled = state.editable)
        CapsuleAction(stringResource(R.string.dictation_ai), onAsk, Modifier.testTag("overlay_dictation_ai"),
          Icons.Filled.AutoAwesome, enabled = state.editable && state.text.isNotBlank())
      }
    }
  }
}

private fun agentName(): String = com.example.phone.AgentIdentity.current
  .takeIf { it != com.example.phone.AgentIdentity.LEGACY } ?: "Dot"

private fun destinationIcon(destination: DictationController.Destination) = when (destination) {
  DictationController.Destination.SEND -> Icons.AutoMirrored.Filled.Send
  DictationController.Destination.NOTE -> Icons.Filled.Description
  DictationController.Destination.AGENT -> Icons.Filled.ChatBubble
  DictationController.Destination.COPY -> Icons.Filled.ContentCopy
  DictationController.Destination.REPLY -> Icons.AutoMirrored.Filled.Reply
}

@Composable
private fun destinationLabel(destination: DictationController.Destination, replyTo: String?): String = when (destination) {
  DictationController.Destination.SEND -> stringResource(R.string.dictation_send)
  DictationController.Destination.NOTE -> stringResource(R.string.dictation_note)
  DictationController.Destination.AGENT -> stringResource(R.string.dictation_agent, agentName())
  DictationController.Destination.COPY -> stringResource(R.string.dictation_copy)
  DictationController.Destination.REPLY -> stringResource(R.string.dictation_reply, replyTo.orEmpty())
}

private fun destinationTag(destination: DictationController.Destination) = when (destination) {
  DictationController.Destination.COPY -> "overlay_dictation_copy"
  else -> "overlay_dictation_to_${destination.name.lowercase()}"
}

/** What the suggestions write in the field: the person can still change it before «Aplicar». */
private const val SUGGESTION_FILLERS =
  "Sacale las muletillas y las marcas de oralidad (eh, este, o sea, bueno, repeticiones), sin cambiar el sentido."
private const val SUGGESTION_FORMAL = "Hacelo más formal, conservando el contenido."
private const val SUGGESTION_PUNCTUATION = "Corregí la puntuación, las mayúsculas y la ortografía, sin cambiar las palabras."
