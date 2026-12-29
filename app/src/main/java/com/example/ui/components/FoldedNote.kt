package com.example.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.TextButton

/** Lines a long note shows until it is opened (1.113.0). */
const val FOLDED_NOTE_LINES = 6

/** Whether [text] is long enough to be shown folded. */
fun foldsNote(text: String): Boolean = text.length > 400 || text.count { it == '\n' } >= FOLDED_NOTE_LINES

/** «Ver entera» or «Plegar» under a long note. */
@Composable
fun NoteFold(open: Boolean, onToggle: () -> Unit) {
  TextButton(onClick = onToggle, modifier = Modifier.heightIn(min = 48.dp).testTag("note_fold")) {
    Text(if (open) "Plegar" else "Ver entera")
  }
}

/** A loose note: whole when short; folded, with a way to see it whole, when long. */
@Composable
fun FoldedNote(text: String, style: TextStyle, modifier: Modifier = Modifier) {
  if (!foldsNote(text)) return Text(text, style = style, modifier = modifier)
  var open by rememberSaveable(text.length, text.take(40)) { mutableStateOf(false) }
  Column(modifier) {
    Text(text, style = style, maxLines = if (open) Int.MAX_VALUE else FOLDED_NOTE_LINES, overflow = TextOverflow.Ellipsis)
    NoteFold(open) { open = !open }
  }
}
