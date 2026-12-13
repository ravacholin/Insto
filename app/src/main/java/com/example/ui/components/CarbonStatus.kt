package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.CarbonActivity
import com.example.ui.theme.InstoCarbon

/**
 * Carbon's status line (1.81.0): the [activity]'s glyph ([CarbonGlyph]), the state in mono capitals ([label], Signal
 * for an error) and, after it, a [time] or a measure in the datum face. One reading of a real state per line, the
 * same everywhere a state is shown (a followed request, a health check, a card). TalkBack hears «[label], [time]»
 * once; the glyph and the capitals are decoration.
 */
@Composable
fun CarbonStatus(
  activity: CarbonActivity,
  label: String,
  modifier: Modifier = Modifier,
  time: String? = null,
  glyph: Dp = 14.dp,
) {
  val ink = if (activity == CarbonActivity.ERROR) InstoCarbon.Content.signal else InstoCarbon.Content.secondary
  Row(
    modifier.semantics(mergeDescendants = true) {}.clearAndSetSemantics {
      contentDescription = listOfNotNull(label, time).joinToString(", ")
    },
    horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // The glyph's room is kept when there is nothing to draw, so lines with and without one align.
    Box(Modifier.size(glyph), contentAlignment = Alignment.Center) {
      CarbonGlyph(activity, size = glyph, color = ink)
    }
    Text(label.uppercase(), style = InstoCarbon.kicker(), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f, fill = false))
    time?.let { Text(it, style = InstoCarbon.datum(), color = InstoCarbon.Content.tertiary, maxLines = 1) }
  }
}

/**
 * Carbon's empty state (1.81.0): no illustration and no box, a short editorial line and, under it, what to do, in the
 * page's own negative space. [action] is optional and tertiary.
 */
@Composable
fun CarbonEmptyState(title: String, modifier: Modifier = Modifier, body: String? = null, action: (@Composable () -> Unit)? = null) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.xs)) {
    Text(title, style = InstoCarbon.editorial(18f), color = InstoCarbon.Content.secondary)
    body?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = InstoCarbon.Content.tertiary) }
    action?.invoke()
  }
}
