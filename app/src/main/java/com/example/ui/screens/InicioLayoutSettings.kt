package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.InicioLayout
import com.example.ui.InicioLayoutStore
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.TextButton

/**
 * Ajustes › Inicio y Mi día: one switch per tab, part of the cover and section of Inicio, and per part of «Mi día».
 * A change shows at once in an Inicio already open ([InicioLayoutStore.updates]).
 */
@Composable
internal fun InicioLayoutSettingsSection() {
  val context = LocalContext.current
  val store = remember(context) { InicioLayoutStore(context) }
  val revision by InicioLayoutStore.updates.collectAsStateWithLifecycle()
  val current = remember(revision) { store.read() }
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("inicio_layout_settings")) {
    SettingsDescription("Elegí qué se muestra en Inicio y qué dice «Mi día». Hoy siempre está; lo demás se puede ocultar.")
    InicioLayout.Group.entries.forEach { group ->
      SettingsGroupHeader(group.label)
      InicioLayout.Part.entries.filter { it.group == group }.forEach { part ->
        val label = if (part == InicioLayout.Part.TAB_AGENT) com.example.phone.AgentIdentity.current else part.label
        SettingsSwitch(label, current.shows(part), { on -> store.setShown(part, on) })
      }
    }
    SettingsGroupHeader("Mi día")
    SettingsDescription("Lo que dice «¿cómo viene el día?» y la tarjeta «Tu día» de la portada.")
    InicioLayout.briefingLabels.forEach { (part, label) ->
      SettingsSwitch(label, current.showsBriefing(part), { on -> store.setBriefingShown(part, on) })
    }
    if (current.hidden.isNotEmpty() || current.briefingHidden.isNotEmpty()) {
      TextButton(onClick = { store.reset() }, modifier = Modifier.testTag("inicio_layout_reset")) { Text("Mostrar todo") }
    }
  }
}
