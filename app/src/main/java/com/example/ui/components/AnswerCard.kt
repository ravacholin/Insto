package com.example.ui.components

import com.example.ui.theme.scrollFade
import com.example.ui.theme.cascadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import com.example.ui.theme.DropdownMenu
import com.example.ui.theme.DropdownMenuItem
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import com.example.ui.theme.carbonPlate
import com.example.ui.theme.carbonRule
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.InfoAction
import com.example.phone.InfoAnswer
import com.example.phone.ResultCardText

/**
 * An answer with data on the panel: what was asked in small capitals, the datum big (a temperature, a percentage),
 * where or when it applies, the detail rows and, at the foot, where it comes from. Without a number the rows carry
 * the answer at reading size. Long lists (the agenda) scroll inside the card. TalkBack hears the full sentence once.
 * A few actions on the data ([InfoAnswer.actions]) sit in one quiet row above the foot; an event row with its own
 * action opens that event when touched. Touching the datum itself runs [InfoAnswer.openAction] (the SMN app).
 * With [marksActions] (Inicio's «Tu día», the only part of the day that opens things) each row that opens something
 * carries a «↗»; TalkBack offers those rows' actions on the card in every case.
 */
@Composable
fun AnswerCard(
  answer: InfoAnswer, onClose: () -> Unit, modifier: Modifier = Modifier, onAction: (InfoAction) -> Unit = {},
  marksActions: Boolean = false,
) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  val openAction = answer.openAction
  // 1.74.0: bare in the pill ([LocalBareCards]): the type alone, no container.
  val bare = LocalBareCards.current
  // 1.78.0 (Carbon Materials): outside the pill the answer is an informational plate (no outline): the datum and its
  // rows carry the hierarchy, and the light along the top says it is laid on the page, not a button.
  val plate = com.example.ui.theme.InstoCarbon.card
  Surface(
    shape = plate,
    color = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = colors.onSurface,
    modifier = modifier.fillMaxWidth()
      .then(if (bare) Modifier else Modifier.clip(plate).carbonPlate(plate))
      .testTag("overlay_answer"),
  ) {
    Column(Modifier.padding(horizontal = if (bare) 0.dp else 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
          liveRegion = LiveRegionMode.Polite
          contentDescription = listOfNotNull(answer.spoken, answer.rainStrip?.spoken).joinToString(" ")
          // TalkBack hears the sentence once; the same node opens the app, as a touch on the datum does.
          openAction?.let { action -> onClick(label = action.label) { onAction(action); true } }
          // The rows' own actions, which the single sentence would otherwise hide from TalkBack.
          val rowActions = answer.rows.mapNotNull { row ->
            row.action?.let { action ->
              CustomAccessibilityAction("${action.label}: ${row.text}") { onAction(action); true }
            }
          }
          if (rowActions.isNotEmpty()) customActions = rowActions
        },
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().then(
            if (openAction == null) Modifier
            else Modifier.clickable(onClickLabel = openAction.label) { onAction(openAction) }.testTag("overlay_answer_open")
          ),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(answer.label.uppercase(), style = type.labelMedium, color = colors.onSurfaceVariant,
              modifier = Modifier.testTag("overlay_answer_label"))
            answer.headline?.let {
              // The datum's digits roll up from 0 the first time the card shows (1.41.0); the face stays Plus Jakarta
              // Sans with tabular figures. The sentence TalkBack hears is still [InfoAnswer.spoken], once.
              com.example.ui.theme.RollingDigits(it, style = type.displayMedium, color = colors.onSurface,
                monospace = false, rollIn = true, modifier = Modifier.testTag("overlay_answer_headline"))
            }
            answer.caption?.let {
              Text(it, style = type.titleMedium, color = colors.onSurface)
            }
          }
          answer.weatherCondition?.let {
            WeatherConditionIcon(it, ink = colors.onSurface, muted = colors.onSurfaceVariant, ground = colors.surface,
              night = answer.weatherAtNight, modifier = Modifier.padding(end = 12.dp))
          }
        }
        answer.rainStrip?.let { RainStripView(it, Modifier.padding(top = 8.dp)) }
        if (answer.rows.isNotEmpty()) {
          // 1.78.0: a hairline that fades at its ends instead of a full divider.
          if (answer.headline != null || answer.caption != null) Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .height(1.dp).carbonRule())
          val rowsScroll = rememberScrollState()
          val rowsCascade = com.example.ui.theme.rememberCascade("answer:${answer.label}:${answer.spoken}")
          Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            // The edges fade while there is more of the list above or below (1.42.0).
            // 1.123.1: in the pill the whole card scrolls, not a list inside it.
            modifier = if (bare) Modifier else Modifier.heightIn(max = 260.dp).scrollFade(rowsScroll).verticalScroll(rowsScroll),
          ) {
            // The rows come up one after another (1.42.0), once per answer; the big datum is the first step (0).
            answer.rows.forEachIndexed { index, row ->
              val action = row.action
              val reveal = Modifier.cascadeIn(rowsCascade, index + 1)
              if (action == null) Box(reveal) { AnswerRow(row) }
              else if (!marksActions) Column(reveal.fillMaxWidth().clickable(onClickLabel = action.label) { onAction(action) }
                .testTag("overlay_answer_row_action")) { AnswerRow(row) }
              else Row(reveal.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = action.label) { onAction(action) }
                .testTag("overlay_answer_row_action"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { AnswerRow(row) }
                Text("↗", style = type.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
              }
            }
          }
        }
      }
      answer.radar?.let { RadarPictureCard(it, compact = bare) }
      answer.weatherLocation?.let { location ->
        var expanded by remember(answer) { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
          location.station?.let { Text("Estación SMN · $it", style = type.bodySmall) }
          location.observationAge?.let { Text(it, style = type.bodySmall) }
          location.expires?.let { Text("Viaje vence el $it", style = type.bodySmall) }
          location.note?.let { Text(it, style = type.bodySmall, color = colors.onSurfaceVariant) }
          Box {
            Box(
              Modifier.heightIn(min = 48.dp).combinedClickable(
                role = Role.Button,
                onClickLabel = "Actualizar ubicación",
                onLongClickLabel = "Elegir modo de ubicación",
                onClick = { onAction(location.refresh) },
                onLongClick = { expanded = true },
              ).padding(horizontal = 8.dp),
              contentAlignment = Alignment.CenterStart,
            ) {
              Text("↻ Ubicación · ${location.mode}", color = colors.primary, style = type.labelLarge)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
              location.modes.forEach { action ->
                DropdownMenuItem(text = { Text(action.label) }, onClick = {
                  expanded = false
                  onAction(action)
                })
              }
            }
          }
        }
      }
      // An editable draft (1.46.0): what the field holds is what «Enviar» sends; nothing goes without that touch.
      answer.draftAction?.let { send ->
        var text by remember(answer) { mutableStateOf(answer.draft.orEmpty()) }
        com.example.ui.components.TracedTextField(value = text, onValueChange = { text = it.take(1000) }, maxLines = 4,
          label = { Text("Mensaje") }, modifier = Modifier.fillMaxWidth().testTag("overlay_answer_draft"))
        OutlinedButton(onClick = { onAction(send.copy(command = send.command.copy(message = text.trim()))) },
          enabled = text.isNotBlank(), shape = MaterialTheme.shapes.small,
          modifier = Modifier.heightIn(min = 40.dp).testTag("overlay_answer_send")) { Text(send.label) }
      }
      // Kept apart from the sentence TalkBack reads: each action is its own button.
      if (answer.actions.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().testTag("overlay_answer_actions")) {
        answer.actions.take(com.example.phone.InfoActions.MAX).forEach { action ->
          TextButton(onClick = { onAction(action) }, modifier = Modifier.heightIn(min = 40.dp)) {
            Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(answer.source.orEmpty(), style = type.labelSmall, color = colors.onSurfaceVariant,
          maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = onClose, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 40.dp)
          .testTag("overlay_answer_close")) { Text(ResultCardText.CLOSE) }
      }
    }
  }
}

@Composable
private fun AnswerRow(row: InfoAnswer.Row) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  val lead = row.lead
  if (lead == null) {
    Text(row.text, style = type.bodyLarge, color = colors.onSurface)
    return
  }
  if (row.note == null) {
    if (stacksValueBelow(row.text)) {
      // A long value («Parcialmente nublado con llovizna en la hora») goes under its name, at full width: side by
      // side it squeezed the name into one letter per line.
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(lead, style = type.bodyLarge, color = colors.onSurfaceVariant)
        Text(row.text, style = type.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
      }
      return
    }
    // A name and its value on one line: «Sensación térmica    26,1 °C». Both share the width, so neither can push
    // the other down to a sliver.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(lead, style = type.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
      Text(row.text, style = type.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
        textAlign = TextAlign.End, modifier = Modifier.weight(1f, fill = false))
    }
    return
  }
  // An event: the hour above, the title big, the calendar below.
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(lead, style = type.labelMedium, color = colors.primary)
    Text(row.text, style = type.titleMedium, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(row.note, style = type.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** A value longer than a short datum («24,2 °C», «no se calcula», «sin dato del SMN») goes under its name. */
internal fun stacksValueBelow(value: String): Boolean = value.length > STACK_VALUE_AFTER

private const val STACK_VALUE_AFTER = 16
