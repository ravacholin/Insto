package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.speech.DictationController
import com.example.ui.theme.AssistChip
import com.example.ui.CarbonActivity
import com.example.ui.components.CarbonGlyph
import com.example.ui.theme.Button
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.carbonPlate

/** What the finished dictation's card is doing: showing the text, editing it, or asking «IA» what to do. */
private enum class DictationMode { SHOW, EDIT, ASK }

/**
 * Dictado on the panel (the pill and Insto Main): what has been transcribed so far while the person speaks, and once
 * the pencil is touched again the whole text, selectable, with «Editar» (the text in a field, to change it), «IA» (the
 * person says what to do with it and a model reworks it), «Deshacer» after either, and «Copiar».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DictationCard(
  state: DictationController.State,
  onFinish: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  onEdit: (String) -> Unit = {},
  onRewrite: (String) -> Unit = {},
  onUndo: () -> Unit = {},
  /** 1.79.0: where the finished text goes ([DictationController.Destination]). */
  onDestination: (DictationController.Destination) -> Unit = {},
) {
  val colors = MaterialTheme.colorScheme
  val done = state.phase == DictationController.Phase.DONE
  var mode by rememberSaveable { mutableStateOf(DictationMode.SHOW) }
  var draft by rememberSaveable { mutableStateOf("") }
  var instruction by rememberSaveable { mutableStateOf("") }
  var asked by rememberSaveable { mutableStateOf(false) }
  // A new dictation, or one closed, starts showing its text again.
  LaunchedEffect(done) { if (!done) mode = DictationMode.SHOW }
  // «IA» answered: the new text is shown; a failure keeps the question open with its reason.
  LaunchedEffect(state.rewriting) {
    if (state.rewriting || !asked) return@LaunchedEffect
    asked = false
    if (state.rewriteError == null) { mode = DictationMode.SHOW; instruction = "" }
  }
  val scroll = rememberScrollState()
  // The newest words stay in sight while the text grows.
  LaunchedEffect(state.text) { if (!done) scroll.animateScrollTo(scroll.maxValue) }
  val canApply = !state.rewriting && instruction.isNotBlank() && state.text.isNotBlank()
  val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
  val apply: () -> Unit = {
    if (canApply) { keyboard?.hide(); asked = true; onRewrite(instruction) }
  }
  Column(
    // 1.81.0: a plate nested in the slab (a choice's corners: 28 − 16) with Carbon's spacing.
    modifier.fillMaxWidth().carbonPlate(InstoCarbon.choice).padding(InstoCarbon.Space.l).testTag("overlay_dictation_card"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      // 1.81.0 (Carbon Alive): what the dictation is really doing (listening, writing phrases, «IA» working, partial);
      // at rest, the pencil. Nothing here draws a success: a dictation is not an action.
      val activity = CarbonActivity.ofDictation(state)
      if (activity == CarbonActivity.AVAILABLE) Icon(Icons.Filled.Edit, null, tint = colors.onSurfaceVariant,
        modifier = Modifier.size(16.dp))
      else CarbonGlyph(activity, size = 16.dp)
      Spacer(Modifier.size(8.dp))
      Text(state.replyTo?.let { stringResource(R.string.dictation_reply_title, it) } ?: stringResource(R.string.dictation_title),
        style = MaterialTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.testTag("overlay_dictation_title"))
      Spacer(Modifier.size(8.dp))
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
        style = InstoCarbon.datum(), color = colors.onSurfaceVariant, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.testTag("overlay_dictation_status"),
      )
      // Editing or asking «IA», the card's actions stay up here, always in sight: the panel may cut what is below.
      if (done && mode == DictationMode.EDIT) {
        TextButton(onClick = { mode = DictationMode.SHOW },
          modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_edit_cancel")) {
          Text(stringResource(R.string.dictation_edit_cancel), color = colors.onSurfaceVariant)
        }
        TextButton(onClick = { onEdit(draft); mode = DictationMode.SHOW },
          modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_edit_save")) {
          Text(stringResource(R.string.dictation_edit_save))
        }
      }
      if (done && mode == DictationMode.ASK) {
        TextButton(onClick = { mode = DictationMode.SHOW }, enabled = !state.rewriting,
          modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_ai_cancel")) {
          Text(stringResource(R.string.dictation_edit_cancel), color = colors.onSurfaceVariant)
        }
        TextButton(onClick = apply, enabled = canApply,
          modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_ai_apply")) {
          Text(stringResource(R.string.dictation_ai_apply))
        }
      }
    }
    if (mode == DictationMode.EDIT && done) {
      CarbonTextField(draft, { draft = it },
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 220.dp).testTag("overlay_dictation_edit_field"))
    } else SelectionContainer {
      // 1.80.0: what Live still hears follows the consolidated text, lighter and in italics; it is never copied nor sent.
      val shown = if (state.text.isBlank() && (done || state.interim.isBlank()))
        androidx.compose.ui.text.AnnotatedString(stringResource(if (done) R.string.dictation_empty_done else R.string.dictation_empty_listening))
      else androidx.compose.ui.text.buildAnnotatedString {
        append(state.text)
        if (!done && state.interim.isNotBlank()) {
          if (state.text.isNotBlank()) append(' ')
          pushStyle(androidx.compose.ui.text.SpanStyle(color = colors.onSurfaceVariant,
            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic))
          append(state.interim)
          pop()
        }
      }
      Text(
        shown,
        style = MaterialTheme.typography.bodyLarge,
        color = if (state.text.isBlank() && state.interim.isBlank()) colors.onSurfaceVariant else colors.onSurface,
        modifier = Modifier.fillMaxWidth().heightIn(max = if (mode == DictationMode.ASK && done) 96.dp else 260.dp)
          .verticalScroll(scroll).testTag("overlay_dictation_text"),
      )
    }
    if (state.pending > 0 && !done) {
      Text(pluralStringResource(R.plurals.dictation_pending, state.pending, state.pending),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (state.failed > 0) {
      Text(pluralStringResource(R.plurals.dictation_failed, state.failed, state.failed) +
        (state.error?.let { " $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = colors.error)
    } else state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
    if (mode == DictationMode.ASK && done) {
      Text(stringResource(R.string.dictation_ai_question), style = MaterialTheme.typography.labelLarge,
        color = colors.onSurface)
      CarbonTextField(instruction, { instruction = it },
        enabled = !state.rewriting,
        placeholder = { Text(stringResource(R.string.dictation_ai_hint)) },
        // Enter applies it: an instruction needs no new lines.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { apply() }),
        maxLines = 4,
        modifier = Modifier.fillMaxWidth().testTag("overlay_dictation_ai_field"))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
          R.string.dictation_ai_suggestion_fillers to SUGGESTION_FILLERS,
          R.string.dictation_ai_suggestion_formal to SUGGESTION_FORMAL,
          R.string.dictation_ai_suggestion_punctuation to SUGGESTION_PUNCTUATION,
        ).forEach { (label, prompt) ->
          AssistChip(onClick = { instruction = prompt }, enabled = !state.rewriting,
            label = { Text(stringResource(label)) })
        }
      }
    }
    if (state.rewriting) {
      Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("overlay_dictation_ai_working")) {
        CarbonGlyph(CarbonActivity.INTERPRETING, size = 16.dp)
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.dictation_ai_working), style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant)
      }
    }
    state.rewriteError?.let {
      Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error,
        modifier = Modifier.testTag("overlay_dictation_ai_error"))
    }
    // Where the text goes: never while it is edited or «IA» works on it; the last one used goes first.
    if (mode == DictationMode.SHOW && state.choosable) {
      FlowRow(Modifier.fillMaxWidth().testTag("overlay_dictation_destinations"),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.destinations.forEach { destination ->
          AssistChip(
            onClick = { onDestination(destination) },
            label = { Text(destinationLabel(destination, state.replyTo)) },
            modifier = Modifier.heightIn(min = 48.dp).testTag(destinationTag(destination)),
          )
        }
      }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
      when (state.phase) {
        DictationController.Phase.LISTENING -> {
          TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_discard")) {
            Text(stringResource(R.string.dictation_discard), color = colors.onSurfaceVariant)
          }
          // 1.81.0: the one action that leads while listening.
          Button(onClick = onFinish, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_finish")) {
            Text(stringResource(R.string.dictation_finish))
          }
        }
        DictationController.Phase.FINISHING -> Unit
        else -> when (mode) {
          DictationMode.EDIT, DictationMode.ASK -> Unit
          DictationMode.SHOW -> FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_close")) {
              Text(stringResource(R.string.dictation_close), color = colors.onSurfaceVariant)
            }
            if (state.previous != null) {
              TextButton(onClick = onUndo, enabled = state.editable,
                modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_undo")) {
                Icon(Icons.AutoMirrored.Filled.Undo, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.dictation_undo))
              }
            }
            TextButton(onClick = { draft = state.text; mode = DictationMode.EDIT }, enabled = state.editable,
              modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_edit")) {
              Icon(Icons.Filled.Edit, null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.size(8.dp))
              Text(stringResource(R.string.dictation_edit))
            }
            TextButton(onClick = { mode = DictationMode.ASK }, enabled = state.editable && state.text.isNotBlank(),
              modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_ai")) {
              Icon(Icons.Filled.AutoAwesome, null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.size(8.dp))
              Text(stringResource(R.string.dictation_ai))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun destinationLabel(destination: DictationController.Destination, replyTo: String?): String = when (destination) {
  DictationController.Destination.SEND -> stringResource(R.string.dictation_send)
  DictationController.Destination.NOTE -> stringResource(R.string.dictation_note)
  DictationController.Destination.AGENT -> stringResource(R.string.dictation_agent, com.example.phone.AgentIdentity.current
    .takeIf { it != com.example.phone.AgentIdentity.LEGACY } ?: "Dot")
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
