package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.ContextRule
import com.example.phone.InstinctContextScheduler
import com.example.phone.InstinctExecutionJournal
import com.example.phone.RuleOrigin
import com.example.phone.UserReminders
import com.example.ui.components.SettingsDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ajustes → Recordatorios: the person's «recordame … cuando …», never Instinct's rules. */
@Composable
internal fun UserRemindersSettingsSection() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var revision by remember { mutableIntStateOf(0) }
  var rows by remember { mutableStateOf<List<Pair<ContextRule, String>>?>(null) }
  var feedback by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(revision) {
    rows = withContext(Dispatchers.IO) {
      runCatching {
        val now = InstinctExecutionJournal.clock()
        UserReminders.rules(context).map { it to UserReminders.state(context, it, now) }
      }.getOrDefault(emptyList())
    }
  }
  fun change(rule: ContextRule, enabled: Boolean?) {
    scope.launch {
      feedback = withContext(Dispatchers.IO) {
        InstinctContextScheduler.change(context, rule.id, enabled, RuleOrigin.USER).detail
      }
      revision++
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("user_reminders")) {
    SettingsDescription("Se crean desde el panel: «recordame sacar la ropa cuando desbloquee el teléfono». " +
      "Funcionan aunque ${com.example.phone.AgentIdentity.current} esté apagado y no se le cuentan a ${com.example.phone.AgentIdentity.current}.")
    val list = rows
    when {
      list == null -> SettingsDescription("Cargando…")
      list.isEmpty() -> SettingsDescription("No hay recordatorios guardados.")
      else -> list.forEach { (rule, state) ->
        Text(UserReminders.title(rule), style = MaterialTheme.typography.bodyLarge)
        SettingsDescription(state)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          val live = !rule.completed && rule.expiresAt > InstinctExecutionJournal.clock()
          if (live) TextButton(onClick = { change(rule, !rule.enabled) }) { Text(if (rule.enabled) "Pausar" else "Reanudar") }
          TextButton(onClick = { change(rule, null) }) { Text("Eliminar") }
        }
      }
    }
    feedback?.let { SettingsDescription(it) }
  }
}
