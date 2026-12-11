package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import com.example.phone.CompoundChainPolicy
import com.example.phone.ConfiguredRoutine
import com.example.phone.InstinctCatalogPublisher
import com.example.phone.PanelHistory
import com.example.phone.PhoneCommandParser
import com.example.phone.RoutineDemonstration
import com.example.phone.SceneParser
import com.example.phone.SceneStore
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ajustes › Rutinas (1.48.0): the routines saved with «guardá eso como…». See their steps, rename them, take a step out,
 * delete them. Instinct runs one only if it is switched on in Ajustes › Propuestas de Instinct, with the other routines.
 */
@Composable
internal fun RoutinesSettingsSection() {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var revision by remember { mutableIntStateOf(0) }
  var routines by remember { mutableStateOf<List<ConfiguredRoutine>>(emptyList()) }
  var renaming by remember { mutableStateOf<String?>(null) }
  var name by remember { mutableStateOf("") }
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(revision) {
    routines = withContext(Dispatchers.IO) { RoutineDemonstration.demonstrated(PanelHistory.routines(context)) }
  }
  fun change(id: String, done: String, edit: (ConfiguredRoutine) -> ConfiguredRoutine?) {
    scope.launch {
      val ok = withContext(Dispatchers.IO) {
        RoutineDemonstration.update(PanelHistory.routines(context), id, edit).also { if (it) runCatching { InstinctCatalogPublisher.changed(context) } }
      }
      message = if (ok) done else "No se pudo guardar el cambio."
      revision++
    }
  }
  SettingsDescription("Hacé algunas cosas con Insto y después decí «guardá eso como modo cine»: te muestro los pasos para " +
    "confirmar. Después alcanza con decir «modo cine», también encadenado («modo cine y pausá la música»). " +
    "${com.example.phone.AgentIdentity.current} no puede ejecutarlas salvo que lo habilites en Propuestas de ${com.example.phone.AgentIdentity.current}.")
  if (routines.isEmpty()) SettingsDescription("Todavía no guardaste ninguna.")
  routines.forEach { routine ->
    HorizontalDivider()
    SettingsGroupHeader(routine.name)
    routine.commands.forEachIndexed { index, command ->
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${index + 1}. ${CompoundChainPolicy.label(command)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (routine.commands.size > 1) TextButton(onClick = {
          change(routine.id, "Quité el paso.") { it.copy(commands = it.commands.filterIndexed { i, _ -> i != index }) }
        }) { Text("Quitar") }
      }
    }
    if (renaming == routine.id) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(name, { name = it.take(RoutineDemonstration.MAX_NAME) }, Modifier.fillMaxWidth().testTag("routine_rename"),
          singleLine = true, label = { Text("Nombre nuevo") })
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          TextButton(onClick = {
            val wanted = RoutineDemonstration.clean(name)
            scope.launch {
              // The same rule as «guardá eso como…»: nothing that already means another action, a scene or another routine.
              val problem = withContext(Dispatchers.IO) {
                val scenes = runCatching { SceneStore(context).read() }.getOrDefault(emptyList()).flatMap { SceneParser.entry(it).keys }.toSet()
                val others = runCatching { PanelHistory.routines(context).read() }.getOrDefault(emptyList()).filter { it.id != routine.id }
                RoutineDemonstration.nameProblem(wanted, scenes, PhoneCommandParser()::parse, { false }, RoutineDemonstration.key(routine.name))
                  ?: "Ya tenés una rutina «$wanted». Elegí otro nombre.".takeIf {
                    others.any { PhoneCommandParser.normalize(it.name) == PhoneCommandParser.normalize(wanted) }
                  }
              }
              if (problem != null) { message = problem; return@launch }
              renaming = null
              change(routine.id, "Ahora se llama «$wanted».") { it.copy(name = wanted) }
            }
          }) { Text("Guardar nombre") }
          TextButton(onClick = { renaming = null }) { Text("Cancelar") }
        }
      }
    } else Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      TextButton(onClick = { renaming = routine.id; name = routine.name; message = null }) { Text("Renombrar") }
      TextButton(onClick = { change(routine.id, "Borré «${routine.name}».") { null } }, modifier = Modifier.testTag("routine_delete")) {
        Text("Borrar")
      }
    }
  }
  message?.let { SettingsDescription(it) }
}
