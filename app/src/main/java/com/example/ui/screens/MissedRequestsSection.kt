package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
 * Frases aprendidas → «Lo que no entendí»: the option (off by default) and, when on, the requests Insto could not
 * resolve, by day, to teach them as phrases or ignore them. Everything stays on the phone.
 */
@Composable
internal fun MissedRequestsSection(onTeach: (MissedRequests.Entry) -> Unit, onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember(context) { MissedRequestStore.of(context) }
  val state by store.updates.collectAsStateWithLifecycle()
  var confirmClear by remember { mutableStateOf(false) }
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

  SettingsSection("Lo que no entendí") {
    val current = state
    SettingsSwitch(
      "Guardar lo que no entendí",
      checked = current?.enabled == true,
      enabled = current != null,
      description = "Guarda en este teléfono, durante ${MissedRequests.RETENTION_DAYS} días, el texto de los pedidos que " +
        "Insto no pudo resolver, para que los enseñes como frases. No se envía a ningún lado ni a Instinct. " +
        "No guarda textos compartidos, mensajes dictados, citas, negaciones ni condiciones. Al apagarlo se borra todo.",
      onCheckedChange = { value -> change { MissedRequests.enable(it, value) } },
    )
    if (current == null || !current.enabled) return@SettingsSection
    val entries = current.entries
    if (entries.isEmpty()) {
      SettingsDescription("No hay pedidos para revisar.")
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
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onTeach(entry) }) { Text("Enseñar") }
            TextButton(onClick = {
              change("No se va a guardar más «${entry.text}».") { MissedRequests.ignore(it, entry.canonical) }
            }) { Text("Ignorar") }
          }
        }
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = {
        val json = MissedRequests.export(current)
        val send = Intent(Intent.ACTION_SEND).setType("application/json")
          .putExtra(Intent.EXTRA_SUBJECT, "insto-no-entendidos.json").putExtra(Intent.EXTRA_TEXT, json)
        runCatching { context.startActivity(Intent.createChooser(send, "Exportar lo que no entendí").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
          .onFailure { onMessage("No hay ninguna app para compartir el archivo.") }
      }) { Text("Exportar") }
      TextButton(onClick = { confirmClear = true }) { Text("Borrar todo", color = MaterialTheme.colorScheme.error) }
    }
  }

  if (confirmClear) AlertDialog(
    onDismissRequest = { confirmClear = false },
    title = { Text("¿Borrar todo lo que no entendí?") },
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
