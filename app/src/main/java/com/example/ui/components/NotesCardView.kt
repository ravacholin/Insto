package com.example.ui.components

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.NoteItem
import com.example.phone.NotesLists
import com.example.phone.ResultCardText
import com.example.ui.NotesCard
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
  var undoOpen by remember(card) { mutableStateOf(card.undoUntil?.let { SystemClock.elapsedRealtime() < it } == true) }
  LaunchedEffect(card) {
    val until = card.undoUntil ?: return@LaunchedEffect
    delay((until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    undoOpen = false
  }
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = colors.surface,
    contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outline),
    modifier = modifier.fillMaxWidth().testTag("overlay_notes"),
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
      Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        card.items.forEach { item ->
          val checked = item.checkedAt != null
          if (card.listKey == null) {
            Text(item.text, style = type.bodyLarge, modifier = Modifier.padding(vertical = 4.dp))
          } else Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
              .toggleable(checked, role = Role.Checkbox) { onToggle(item) }
              .testTag("overlay_notes_item"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Checkbox(checked = checked, onCheckedChange = null)
            Text(item.text, style = type.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
              color = if (checked) colors.onSurfaceVariant else colors.onSurface,
              textDecoration = if (checked) TextDecoration.LineThrough else null)
          }
        }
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
