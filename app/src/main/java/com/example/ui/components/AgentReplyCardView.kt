package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.phone.DotRich
import com.example.phone.DotRichText
import com.example.phone.ResultCardText
import com.example.ui.AgentReplyCard
import com.example.ui.AgentReplyFile
import com.example.ui.theme.TextButton

/** What the agent's card can do; every action goes to the same [com.example.ui.MainViewModel]. */
data class AgentReplyActions(
  val onClose: () -> Unit = {},
  /** «Ver todo»: the whole conversation in Inicio. */
  val onSeeAll: (String) -> Unit = {},
  val onNewTopic: () -> Unit = {},
  /** «Abrir en Slack» of a message ([AgentReplyFile.ts]) in its thread. */
  val onOpenInSlack: (String, String?) -> Unit = { _, _ -> },
  /** «<nombre> respondió». */
  val onChip: () -> Unit = {},
)

/**
 * 1.68.0: the Dot's answer on the panel, built like [AnswerCard]: the agent's name in small capitals, the answer at
 * reading size (bold, italics, strike, code, lists and links, which open in the browser), «Adjunto: <nombre>» rows with
 * «Abrir en Slack», and at the foot «Ver todo» (when the card holds about 12 lines and there is more), «Nuevo tema» and
 * «Cerrar». While it waits: «Esperando a <nombre>…» in a quiet line, no spinner. Locked without permission to show the
 * agent's content: «<nombre> respondió» only.
 */
@Composable
fun AgentReplyCardView(card: AgentReplyCard, actions: AgentReplyActions, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = colors.surface,
    contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outline),
    modifier = modifier.fillMaxWidth().testTag("overlay_agent_reply"),
  ) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(card.name.uppercase(), style = type.labelMedium, color = colors.onSurfaceVariant)
      val rich = card.rich
      if (card.phase != AgentReplyCard.Phase.ANSWERED || card.hidden || (rich == null && card.files.isEmpty())) {
        // The waiting line: quiet, announced once; the waiting dots of the panel's own status.
        Text(card.line.ifBlank { "${card.name} respondió." }, style = type.bodyLarge,
          color = if (card.phase == AgentReplyCard.Phase.WAITING) colors.onSurfaceVariant else colors.onSurface,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("overlay_agent_line"))
      } else {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
          // About one character per 8.5 dp of width at reading size: the cut is made between words, never inside one.
          val perLine = with(LocalDensity.current) { (maxWidth.value / 8.5f).toInt().coerceIn(16, 80) }
          val (shown, all) = if (rich != null) DotRichText.clip(rich, maxLines = 12, perLine = perLine) else null to true
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            shown?.let {
              DotRichView(it, Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = rich?.plain().orEmpty()
              })
            }
            card.files.forEach { file -> AttachmentRow(file, actions) }
            if (!all) TextButton(onClick = { actions.onSeeAll(card.chatId) }, modifier = Modifier.heightIn(min = 40.dp)
              .testTag("overlay_agent_see_all")) { Text("Ver todo") }
          }
        }
      }
      HorizontalDivider(color = colors.outlineVariant)
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()) {
        if (card.phase == AgentReplyCard.Phase.ANSWERED) {
          TextButton(onClick = actions.onNewTopic, modifier = Modifier.heightIn(min = 40.dp).testTag("overlay_agent_new_topic")
            .semantics { contentDescription = if (card.newTopic) "Nuevo tema, activado" else "Nuevo tema" }) {
            Text(if (card.newTopic) "Nuevo tema ✓" else "Nuevo tema")
          }
        }
        if (card.phase != AgentReplyCard.Phase.WAITING) {
          TextButton(onClick = { actions.onSeeAll(card.chatId) }, modifier = Modifier.heightIn(min = 40.dp)) { Text("En Inicio") }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        TextButton(onClick = actions.onClose, modifier = Modifier.heightIn(min = 40.dp).testTag("overlay_agent_close")) {
          Text(ResultCardText.CLOSE)
        }
      }
    }
  }
}

/** «Adjunto: <nombre>» and «Abrir en Slack». Files are never downloaded. */
@Composable
internal fun AttachmentRow(file: AgentReplyFile, actions: AgentReplyActions) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth()) {
    Text("Adjunto: ${file.name}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    TextButton(onClick = { actions.onOpenInSlack(file.ts, file.threadTs) }, modifier = Modifier.heightIn(min = 40.dp)) {
      Text("Abrir en Slack")
    }
  }
}

/** The blocks of [rich]: paragraphs and list items with their spans, code in a monospaced block, «También» quiet. */
@Composable
fun DotRichView(rich: DotRich, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    rich.blocks.forEach { block ->
      when (block) {
        is DotRich.Block.Text -> if (block.spans.isEmpty() && block.marker == null) {
          androidx.compose.foundation.layout.Spacer(Modifier.heightIn(min = 4.dp))
        } else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          block.marker?.let { Text(it, style = type.bodyLarge, color = colors.onSurfaceVariant) }
          Text(annotated(block.spans, colors.onSurface), style = type.bodyLarge)
        }
        is DotRich.Block.Code -> Surface(color = colors.surfaceVariant, shape = MaterialTheme.shapes.small,
          modifier = Modifier.fillMaxWidth()) {
          Text(block.text, style = type.bodyMedium.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.padding(8.dp))
        }
        is DotRich.Block.Also -> Text(DotRichText.ALSO + block.text, style = type.labelMedium, color = colors.onSurfaceVariant)
      }
    }
  }
}

/** The spans of a line; links open in the browser (Compose's [LinkAnnotation.Url]). */
private fun annotated(spans: List<DotRich.Span>, ink: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
  for (span in spans) {
    val style = SpanStyle(
      fontWeight = if (span.bold) FontWeight.Bold else null,
      fontStyle = if (span.italic) FontStyle.Italic else null,
      textDecoration = when {
        span.strike -> TextDecoration.LineThrough
        span.url != null -> TextDecoration.Underline
        else -> null
      },
      fontFamily = if (span.code) FontFamily.Monospace else null,
      color = ink,
    )
    val url = span.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("mailto:") }
    if (url != null) withLink(LinkAnnotation.Url(url, TextLinkStyles(style))) { append(span.text) }
    else withStyle(style) { append(span.text) }
  }
}

/** The chip «<nombre> respondió»: an answer that came while the person was doing something else. */
@Composable
fun AgentReplyChipView(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
  Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface,
    modifier = modifier.heightIn(min = 40.dp).clickable(role = Role.Button, onClickLabel = "Ver la respuesta", onClick = onClick)
      .padding(vertical = 10.dp).testTag("overlay_agent_chip"))
}
