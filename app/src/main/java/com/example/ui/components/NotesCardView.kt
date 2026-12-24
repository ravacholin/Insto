package com.example.ui.components

import androidx.compose.ui.draw.clip
import com.example.ui.theme.carbonPlate
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import com.example.ui.theme.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.NoteItem
import com.example.phone.NotesLists
import com.example.phone.ResultCardText
import com.example.ui.NotesCard
import com.example.ui.PhaseHaptic
import com.example.ui.theme.cascadeIn
import com.example.ui.theme.rememberCascade
import com.example.ui.playHapticNow
import kotlinx.coroutines.delay

/**
 * A list or the notes on the panel (1.40.0): the list's name in small capitals, one row per item with its box (a touch
 * crosses it out or brings it back; crossed-out items stay a day in grey), «Compartir» for a list with items and,
 * for about six seconds after a change, «Deshacer». Long lists scroll inside the card. TalkBack hears the sentence once.
 */
@Composable
fun NotesCardView(
  card: NotesCard,
  onToggle: (NoteItem) -> Unit,
  onShare: () -> Unit,
  onUndo: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  val view = LocalView.current
  // Items the person tapped whose strike has not started yet: only those get a touch (not an undo, not a voice change).
  val tapped = remember { mutableSetOf<Long>() }
  var undoOpen by remember(card) { mutableStateOf(card.undoUntil?.let { SystemClock.elapsedRealtime() < it } == true) }
  LaunchedEffect(card) {
    val until = card.undoUntil ?: return@LaunchedEffect
    delay((until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    undoOpen = false
  }
  Surface(
    shape = com.example.ui.theme.InstoCarbon.choice,
    color = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = colors.onSurface,
    border = null,
    modifier = modifier.fillMaxWidth().clip(com.example.ui.theme.InstoCarbon.choice).carbonPlate(com.example.ui.theme.InstoCarbon.choice).testTag("overlay_notes"),
  ) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(
        (if (card.listKey == null) "Notas" else NotesLists.phrase(card.title).removePrefix("la ")).uppercase(),
        style = type.labelMedium, color = colors.onSurfaceVariant,
        modifier = Modifier.clearAndSetSemantics { liveRegion = LiveRegionMode.Polite; contentDescription = card.spoken },
      )
      if (card.items.isEmpty()) {
        Text(if (card.listKey == null) "No tenés notas." else "La lista está vacía.", style = type.bodyMedium,
          color = colors.onSurfaceVariant)
      }
      // The items come up one after another (1.42.0), once per list: a toggle, an undo or an item added later shows still.
      val cascade = rememberCascade("notes:${card.listKey ?: "-"}")
      // 1.101.0: up to a thousand loose notes; only those in view are drawn.
      if (card.listKey == null) LazyColumn(Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(card.items) { index, item ->
          Text(item.text, style = type.bodyLarge, modifier = Modifier.cascadeIn(cascade, index + 1).padding(vertical = 4.dp))
        }
      } else Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        card.items.forEachIndexed { index, item -> key(item.id) {
          val checked = item.checkedAt != null
          val reveal = Modifier.cascadeIn(cascade, index + 1)
          Row(
            reveal.fillMaxWidth().heightIn(min = 44.dp)
              .toggleable(checked, role = Role.Checkbox) { tapped += item.id; onToggle(item) }
              .testTag("overlay_notes_item"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Checkbox(checked = checked, onCheckedChange = null)
            // The strike is drawn (1.42.0); a touch goes with it only when this item was tapped, as it starts.
            StrikeText(item.text, struck = checked, style = type.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
              color = colors.onSurface, struckColor = colors.onSurfaceVariant,
              onStrikeStart = { crossing ->
                if (tapped.remove(item.id)) view.playHapticNow(if (crossing) PhaseHaptic.TOGGLE_ON else PhaseHaptic.TOGGLE_OFF)
              })
          }
        } }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 40.dp)) { Text(ResultCardText.CLOSE) }
        if (card.listKey != null && card.items.any { it.checkedAt == null })
          TextButton(onClick = onShare, modifier = Modifier.heightIn(min = 40.dp).testTag("overlay_notes_share")) { Text("Compartir") }
        if (undoOpen) TextButton(onClick = { undoOpen = false; onUndo() }, modifier = Modifier.testTag("overlay_notes_undo")) {
          Text(ResultCardText.UNDO)
        }
      }
    }
  }
}
