package com.example.ui.screens

import com.example.ui.components.CarbonTextField
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phone.MissedRequestStore
import com.example.phone.MissedRequests
import com.example.ui.RecentActionsText
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSection
import com.example.ui.components.SettingsSwitch
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Frases aprendidas → «Aprendizaje» (until 1.84.0 «Lo que no entendí»): the option (off by default) and, when on, the
 * requests to teach, by day: not understood, discarded proposals, and (1.85.0, docs/APRENDIZAJE.md) requests that went
 * to the wrong destination or ran the wrong action. Each shows what Insto did, where it went, why it is here, how many
 * times and when, with «Enseñar» (the learning editor) and «Ignorar». Everything stays on the phone.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun MissedRequestsSection(
  onTeach: (MissedRequests.Entry) -> Unit,
  onMessage: (String) -> Unit,
  /** 1.65.0: what an empty list shows; Inicio passes its own typographic empty state. */
  empty: (@Composable () -> Unit)? = null,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember(context) { MissedRequestStore.of(context) }
  val state by store.updates.collectAsStateWithLifecycle()
  var confirmClear by remember { mutableStateOf(false) }
  // 1.54.0: «Era…» en un pedido de música: el nombre que se oyó y el que era, como alias de Spotify.
  var naming by remember { mutableStateOf<String?>(null) }
  var named by remember { mutableStateOf("") }
  // «Reemplazar»: the request becomes a text the person writes, taken as is the next time.
  var rewriting by remember { mutableStateOf<RewriteEditor?>(null) }
  LaunchedEffect(store) {
    // Opening the list marks what is there as seen: the home indicator counts only what comes later.
    withContext(Dispatchers.IO) {
      runCatching { store.update { it.copy(seenAt = maxOf(it.seenAt, it.entries.maxOfOrNull(MissedRequests.Entry::at) ?: 0)) } }
    }
  }
  fun change(message: String? = null, transform: (MissedRequests.State) -> MissedRequests.State) {
    scope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { store.update(change = transform) }.isSuccess }
      if (!ok) onMessage("No pude guardar el cambio.") else message?.let(onMessage)
    }
  }

  SettingsSection("Aprendizaje") {
    val current = state
    SettingsSwitch(
      "Guardar pedidos para enseñar",
      checked = current?.enabled == true,
      enabled = current != null,
      description = "Guarda en este teléfono, durante ${MissedRequests.RETENTION_DAYS} días, el texto de los pedidos que " +
        "Insto no pudo resolver o que corregiste (destino o acción equivocados), para que le enseñes qué hacer. No se envía a ningún lado ni a ${com.example.phone.AgentIdentity.current}. " +
        "No guarda textos compartidos, mensajes dictados, citas, condiciones ni pedidos que solo prohíben algo. Al apagarlo se borra todo.",
      onCheckedChange = { value -> change { MissedRequests.enable(it, value) } },
    )
    if (current == null || !current.enabled) return@SettingsSection
    val entries = current.entries
    if (entries.isEmpty()) {
      if (empty != null) empty() else SettingsDescription("No hay pedidos para revisar.")
      return@SettingsSection
    }
    val now = System.currentTimeMillis()
    val zone = TimeZone.getDefault()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("missed_requests")) {
      entries.groupBy { RecentActionsText.day(it.at, now, zone) }.forEach { (day, items) ->
        Text(day, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        items.forEach { entry ->
          HorizontalDivider()
          Text("«${entry.text}»", style = MaterialTheme.typography.bodyLarge)
          val detail = buildList {
            add(RecentActionsText.clock(entry.at, zone))
            add(MissedRequests.label(entry))
            if (entry.count > 1) add("${entry.count} veces")
            entry.proposal?.let { add("propuesta descartada: $it") }
          }
          SettingsDescription(detail.joinToString(" · "))
          // 1.85.0: what Insto did and where it went, when it did something.
          // The interpretation already says where it went («Se mandó a ChatGPT», «Insto: Linterna encendida»).
          entry.interpretation?.let { interpretation -> SettingsDescription("Lo entendió como: $interpretation") }
          if (!entry.semantic) SettingsDescription("No es un error de interpretación: Insto lo entendió, pero no estaba disponible.")
          androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onTeach(entry) }) { Text("Enseñar") }
            TextButton(onClick = { rewriting = RewriteEditor(from = entry.text, missed = entry.canonical) },
              modifier = Modifier.testTag("missed_rewrite")) { Text("Reemplazar") }
            val heard = remember(entry.text) { com.example.phone.MusicLearning.heardIn(entry.text) }
            if (heard != null) TextButton(onClick = { naming = heard; named = "" }) { Text("Era…") }
            TextButton(onClick = {
              change("No se va a guardar más «${entry.text}».") { MissedRequests.ignore(it, entry.canonical) }
            }) { Text("Ignorar") }
            // 1.59.0 Insto Lab: the request as a reproducible case (Centro de salud › Laboratorio).
            TextButton(onClick = {
              scope.launch {
                val saved = withContext(Dispatchers.IO) {
                  runCatching {
                    val lab = com.example.lab.LabStore.of(context)
                    lab.save(com.example.lab.LabCapture.fromMissed(entry, com.example.lab.LabStore.version(),
                      System.currentTimeMillis(), com.example.lab.LabStore.newId()))
                  }.getOrDefault(false)
                }
                onMessage(if (saved) "Guardado como caso de prueba en el Laboratorio." else "No pude guardar el caso.")
              }
            }) { Text("Caso") }
          }
        }
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = {
        val json = com.example.lab.LabCapture.export(current.entries, com.example.lab.LabStore.version())
        val send = Intent(Intent.ACTION_SEND).setType("application/json")
          .putExtra(Intent.EXTRA_SUBJECT, "insto-no-entendidos.json").putExtra(Intent.EXTRA_TEXT, json)
        runCatching { context.startActivity(Intent.createChooser(send, "Exportar Aprendizaje").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
          .onFailure { onMessage("No hay ninguna app para compartir el archivo.") }
      }) { Text("Exportar") }
      TextButton(onClick = { confirmClear = true }) { Text("Borrar todo", color = MaterialTheme.colorScheme.error) }
    }
  }

  naming?.let { heard ->
    CarbonDialog(
      onDismissRequest = { naming = null },
      title = { Text("¿Qué nombre era «$heard»?") },
      text = {
        CarbonTextField(named, { named = it.take(120) }, singleLine = true,
          label = { Text("Artista, tema, álbum o playlist") }, modifier = Modifier.testTag("missed_music_name"))
      },
      confirmButton = {
        TextButton(onClick = {
          val canonical = named.trim()
          naming = null
          scope.launch {
            val saved = withContext(Dispatchers.IO) {
              runCatching {
                com.example.phone.MusicAliasStore(context).learn(
                  com.example.phone.MusicAlias(heard, canonical, at = System.currentTimeMillis()))
              }.isSuccess
            }
            onMessage(if (saved) "La próxima vez, «$heard» es «$canonical»." else "No pude guardar el nombre.")
          }
        }, enabled = named.isNotBlank()) { Text("Guardar") }
      },
      dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancelar") } },
    )
  }

  rewriting?.let { editor -> PhraseRewriteDialog(editor, onDismiss = { rewriting = null }, onMessage = onMessage) }

  if (confirmClear) CarbonDialog(
    onDismissRequest = { confirmClear = false },
    title = { Text("¿Borrar los pedidos de Aprendizaje?") },
    text = { Text("Se borran los pedidos guardados. La opción sigue encendida.") },
    confirmButton = {
      TextButton(onClick = {
        confirmClear = false
        change("Borré los pedidos guardados.") { it.copy(entries = emptyList()) }
      }) { Text("Borrar todo", color = MaterialTheme.colorScheme.error) }
    },
    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } },
  )
}

/**
 * Frases aprendidas → «Lo que resolvió la IA»: the option (off by default) and, when on, the requests that needed
 * Decisions, the extraction or Groq and ran well, to export them as corpus cases. Everything stays on the phone.
 */
@Composable
internal fun AiResolvedSection(onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember(context) { MissedRequestStore.of(context) }
  val state by store.updates.collectAsStateWithLifecycle()
  var confirmClear by remember { mutableStateOf(false) }
  LaunchedEffect(store) { withContext(Dispatchers.IO) { runCatching { store.read() } } }
  fun change(message: String? = null, transform: (MissedRequests.State) -> MissedRequests.State) {
    scope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { store.update(change = transform) }.isSuccess }
      if (!ok) onMessage("No pude guardar el cambio.") else message?.let(onMessage)
    }
  }

  SettingsSection("Lo que resolvió la IA") {
    val current = state
    SettingsSwitch(
      "Guardar lo que resolvió la IA",
      checked = current?.aiEnabled == true,
      enabled = current != null,
      description = "Guarda en este teléfono, durante ${MissedRequests.RETENTION_DAYS} días, los pedidos que necesitaron " +
        "Gemini o Groq y se ejecutaron bien: el texto, la acción, qué etapa lo resolvió y cuánto tardó. Sirve para " +
        "saber qué pedidos podría resolver el teléfono. No se envía a ningún lado. No guarda mensajes dictados, citas, " +
        "textos compartidos, llamadas, mensajes, archivos ni lo que fue a ${com.example.phone.AgentIdentity.current}. Al apagarlo se borra todo.",
      onCheckedChange = { value -> change { com.example.phone.AiResolved.enable(it, value) } },
    )
    if (current == null || !current.aiEnabled) return@SettingsSection
    val entries = current.aiEntries
    if (entries.isEmpty()) {
      SettingsDescription("Todavía no hay pedidos resueltos por la IA.")
      return@SettingsSection
    }
    val now = System.currentTimeMillis()
    val zone = TimeZone.getDefault()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("ai_resolved")) {
      entries.groupBy { RecentActionsText.day(it.at, now, zone) }.forEach { (day, items) ->
        Text(day, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        items.forEach { entry ->
          HorizontalDivider()
          Text("«${entry.text}»", style = MaterialTheme.typography.bodyLarge)
          val action = runCatching {
            com.example.phone.PhoneCommandCodec.summary(com.example.phone.PhoneCommandCodec.decode(org.json.JSONObject(entry.command)))
          }.getOrDefault("")
          val detail = buildList {
            add(RecentActionsText.clock(entry.at, zone))
            if (action.isNotEmpty()) add(action)
            add("${entry.stage.label}, ${entry.latencyMillis} ms")
            if (entry.count > 1) add("${entry.count} veces")
          }
          SettingsDescription(detail.joinToString(" · "))
          TextButton(onClick = { change { com.example.phone.AiResolved.remove(it, entry.canonical) } }) { Text("Quitar") }
        }
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = {
        val json = com.example.phone.AiResolved.export(current)
        val send = Intent(Intent.ACTION_SEND).setType("application/json")
          .putExtra(Intent.EXTRA_SUBJECT, "insto-resuelto-por-ia.json").putExtra(Intent.EXTRA_TEXT, json)
        runCatching { context.startActivity(Intent.createChooser(send, "Exportar lo que resolvió la IA").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
          .onFailure { onMessage("No hay ninguna app para compartir el archivo.") }
      }) { Text("Exportar") }
      TextButton(onClick = { confirmClear = true }) { Text("Borrar todo", color = MaterialTheme.colorScheme.error) }
    }
  }

  if (confirmClear) CarbonDialog(
    onDismissRequest = { confirmClear = false },
    title = { Text("¿Borrar lo que resolvió la IA?") },
    text = { Text("Se borran los pedidos guardados. La opción sigue encendida.") },
    confirmButton = {
      TextButton(onClick = {
        confirmClear = false
        change("Borré los pedidos guardados.") { it.copy(aiEntries = emptyList()) }
      }) { Text("Borrar todo", color = MaterialTheme.colorScheme.error) }
    },
    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } },
  )
}
