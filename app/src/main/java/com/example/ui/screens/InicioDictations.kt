package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.RecentDictations
import com.example.ui.components.MenuOption
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.TextButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val whenDictated = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.forLanguageTag("es-AR"))

/**
 * «Últimos dictados» (1.113.0), the last section of Notas: only while there is some. Each line is when, the first words
 * and what is missing; touching it opens the dictation on its card. [active]: Notas is the tab on screen.
 */
@Composable
@NonRestartableComposable
internal fun DictationsSection(rows: InicioRows, dictations: RecentDictations, active: Boolean) {
  val listed by dictations.listed.collectAsStateWithLifecycle(emptyList())
  val undoable by dictations.undoable.collectAsStateWithLifecycle()
  val error by dictations.error.collectAsStateWithLifecycle()
  var options by remember { mutableStateOf<Pair<String, List<MenuOption>>?>(null) }
  var confirmAll by remember { mutableStateOf(false) }
  DisposableEffect(active) { onDispose { if (active) dictations.leave() } }
  options?.let { (title, list) -> InicioOptionsSheet(title, list) { options = null } }
  if (confirmAll) CarbonDialog(
    onDismissRequest = { confirmAll = false },
    title = { Text("¿Borrar todos los dictados?") },
    text = { Text("Se borran sus textos y los audios pendientes. No se puede deshacer.") },
    dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancelar") } },
    confirmButton = {
      TextButton(onClick = { confirmAll = false; dictations.deleteAll() }, modifier = Modifier.testTag("inicio_dictations_delete_all_confirm")) {
        Text("Borrar todos", color = MaterialTheme.colorScheme.error)
      }
    },
  )
  if (listed.isEmpty() && !undoable) return
  rows.section("dictations_header") { number ->
    Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.compact)) {
      SectionLabel("ÚLTIMOS DICTADOS", InicioText.count(listed.size) { if (it == 1) "1 guardado" else "$it guardados" }, number = number)
      error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
  }
  if (undoable) rows.row("dictations_undo") {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text("Borré el dictado.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
      TextButton(onClick = dictations::restore, modifier = Modifier.testTag("inicio_dictations_undo")) { Text("Deshacer") }
    }
  }
  listed.forEach { record ->
    rows.row("dictation:${record.id}", gap = false) {
      val words = RecentDictations.words(record)
      val date = remember(record.startedAt) {
        Instant.ofEpochMilli(record.startedAt).atZone(ZoneId.systemDefault()).format(whenDictated)
      }
      Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).inicioHairline().semantics {
        customActions = listOf(CustomAccessibilityAction("Borrar") { dictations.delete(record.id); true })
      }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).heightIn(min = 48.dp)
          .clickable(onClickLabel = "Abrir el dictado") { dictations.open(record.id) }
          .padding(vertical = InicioSpacing.compact).testTag("inicio_dictation"),
          verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(listOfNotNull(date, RecentDictations.mark(record)).joinToString(" · ").uppercase(),
            style = MaterialTheme.typography.labelMedium, color = InicioInk.meta)
          Text(words, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        NoteMore("Opciones del dictado del $date") {
          options = words.take(60) to listOf(
            MenuOption("Borrar", danger = true, tag = "inicio_dictation_delete") { dictations.delete(record.id) })
        }
      }
    }
  }
  if (listed.isNotEmpty()) rows.row("dictations_delete_all") {
    TextButton(onClick = { confirmAll = true }, modifier = Modifier.testTag("inicio_dictations_delete_all")) { Text("Borrar todos") }
  }
}

/** After the process died in the middle of a dictation: said once, on Hoy, with the way to open it. */
@Composable
@NonRestartableComposable
internal fun RecoveredDictationRow(rows: InicioRows, dictations: RecentDictations, active: Boolean) {
  val recovered by dictations.recovered.collectAsStateWithLifecycle()
  val record = recovered ?: return
  LaunchedEffect(record.id, active) { if (active) dictations.announced(record.id) }
  rows.row("dictation_recovered") {
    Column(Modifier.testTag("inicio_dictation_recovered")) {
      Text("Recuperé un dictado que quedó sin terminar: «${RecentDictations.words(record)}».",
        style = MaterialTheme.typography.bodyMedium)
      Row {
        TextButton(onClick = { dictations.open(record.id) }, modifier = Modifier.testTag("inicio_dictation_recovered_open")) { Text("Abrir") }
        TextButton(onClick = dictations::dismissNotice) { Text("Ahora no") }
      }
    }
  }
}
