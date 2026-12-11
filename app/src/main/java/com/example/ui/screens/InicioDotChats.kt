package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phone.AgentIdentity
import com.example.phone.AgentTransport
import com.example.phone.DotChat
import com.example.phone.DotLiveWait
import com.example.phone.DotReplies
import com.example.phone.DotRichText
import com.example.phone.DotSlackInbox
import com.example.ui.AgentReplyFile
import com.example.ui.components.AgentReplyActions
import com.example.ui.components.AttachmentRow
import com.example.ui.components.DotRichView
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1.68.0: the conversations with the Dot in Inicio's agent tab, the most recent first: my request (one line), the
 * answer (two lines) and the time; «Esperando…» while it waits; «<nombre> te escribió» for a loose message.
 */
internal object InicioDotChats {
  /** What a row says, pure: the request, the answer and whether it still waits. */
  data class Row(val request: String, val answer: String)

  fun row(chat: DotChat, name: String, names: (String) -> String?): Row {
    val answer = chat.dotLines.lastOrNull()?.let { line ->
      DotRichText.of(line.text, names)?.plain()?.replace("\n", " ") ?: line.files.firstOrNull()?.let { "Adjunto: $it" }
    }
    val request = if (chat.loose) "$name te escribió" else chat.requests.lastOrNull()?.text?.replace("\n", " ").orEmpty()
    return Row(request, if (chat.waiting) "Esperando…" else answer.orEmpty())
  }
}

@Composable
internal fun DotChatRow(chat: DotChat, clock: State<Long>, onOpen: () -> Unit) {
  val context = LocalContext.current.applicationContext
  val name = AgentIdentity.current
  val row = remember(chat, name) { InicioDotChats.row(chat, name, DotReplies.localNames(context)) }
  val time = InicioText.relative(chat.lastActivity, clock.value, ZoneId.systemDefault())
  InicioTimedRow(time, description = listOf(row.request, row.answer, time).joinToString(", "),
    modifier = Modifier.inicioHairline().clickable(role = Role.Button, onClickLabel = "Abrir la conversación", onClick = onOpen)
      .padding(vertical = InicioSpacing.row).testTag("inicio_dot_chat")) {
    Text(row.request, style = MaterialTheme.typography.bodyMedium, color = InicioInk.primary, maxLines = 1,
      overflow = TextOverflow.Ellipsis)
    if (row.answer.isNotBlank()) Text(row.answer, style = MaterialTheme.typography.bodyMedium,
      color = if (chat.waiting) InicioInk.meta else InicioInk.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}

/**
 * The whole conversation: my messages and the Dot's in order, with the same format as the card, «Abrir en Slack», and
 * the field to answer in its thread (with the same live wait as the panel while it is open).
 */
@Composable
internal fun DotChatSheet(chatId: String, onDismiss: () -> Unit) {
  val context = LocalContext.current.applicationContext
  val chats by DotReplies.chats.collectAsStateWithLifecycle()
  val chat = chats.firstOrNull { it.id == chatId }
  val scope = rememberCoroutineScope()
  var draft by remember { mutableStateOf("") }
  var notice by remember { mutableStateOf<String?>(null) }
  var waitStarted by remember { mutableStateOf<Long?>(null) }
  val name = AgentIdentity.current
  LaunchedEffect(chatId, chat?.lastReplyAt) {
    DotReplies.showing = chatId
    withContext(Dispatchers.IO) { DotReplies.seen(context, chatId) }
  }
  // The same live wait as the panel, while this conversation is open after an answer of mine.
  LaunchedEffect(waitStarted) {
    val started = waitStarted ?: return@LaunchedEffect
    if (!DotLiveWait.available(withContext(Dispatchers.IO) { DotSlackInbox.restricted(context) })) return@LaunchedEffect
    while (true) {
      val current = withContext(Dispatchers.IO) { DotReplies.chat(context, chatId) } ?: break
      val wait = DotLiveWait.next(started, current.lines.takeLastWhile { !it.mine }.size, System.currentTimeMillis()) ?: break
      delay(wait)
      withContext(Dispatchers.IO) { runCatching { DotSlackInbox.readLive(context, current.rootTs) } }
    }
  }
  val close = {
    if (DotReplies.showing == chatId) DotReplies.showing = null
    onDismiss()
  }
  Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
      Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
          Text(name.uppercase(), style = MaterialTheme.typography.labelMedium, color = InicioInk.meta, modifier = Modifier.weight(1f))
          TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("inicio_dot_chat_close")) { Text("Cerrar") }
        }
        val scroll = rememberScrollState()
        LaunchedEffect(chat?.lines?.size) { scroll.animateScrollTo(scroll.maxValue) }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          if (chat == null) InicioEmpty("Esta conversación ya no está guardada.")
          val names = remember(chat) { DotReplies.localNames(context) }
          val actions = AgentReplyActions(onOpenInSlack = { ts, thread ->
            com.example.BackgroundScope.executor.execute { DotReplies.openInSlack(context, ts, thread) }
          })
          chat?.lines?.forEach { line ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(if (line.mine) "VOS" else name.uppercase(), style = MaterialTheme.typography.labelSmall, color = InicioInk.meta)
              if (line.mine) Text(line.text, style = MaterialTheme.typography.bodyLarge, color = InicioInk.secondary)
              else {
                DotRichText.of(line.text, names)?.let { DotRichView(it) }
                line.files.forEach { AttachmentRow(AgentReplyFile(it, line.ts.orEmpty(), chat.rootTs.takeIf { line.inThread }), actions) }
                if (line.edited) Text("editado", style = MaterialTheme.typography.labelSmall, color = InicioInk.meta)
              }
            }
          }
          if (chat?.waiting == true) Text("Esperando…", style = MaterialTheme.typography.bodyMedium, color = InicioInk.meta)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.heightIn(min = 8.dp))
        val root = chat?.rootTs
        chat?.lines?.lastOrNull { it.ts != null }?.ts?.let { last ->
          TextButton(onClick = {
            com.example.BackgroundScope.executor.execute { DotReplies.openInSlack(context, last, root?.takeIf { it != last }) }
          }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Abrir en Slack") }
        }
        if (chat != null && root != null) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(draft, { draft = it; notice = null }, placeholder = { Text("Contestale a $name") },
              modifier = Modifier.weight(1f).testTag("inicio_dot_chat_field"))
            OutlinedButton(onClick = {
              val text = draft.trim()
              if (text.isEmpty()) return@OutlinedButton
              scope.launch {
                val request = AgentTransport.current.sendRequest(context, text, root)
                notice = request.delivery.message()
                if (request.delivery.ok) {
                  draft = ""
                  request.outboxId?.let { id ->
                    withContext(Dispatchers.IO) { DotReplies.request(context, id, text, 0, chatId) }
                    waitStarted = System.currentTimeMillis()
                  }
                }
              }
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("inicio_dot_chat_send")) { Text("Enviar") }
          }
        }
        notice?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = InicioInk.meta) }
      }
    }
  }
}
