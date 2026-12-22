package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.runCatchingCancellable
import com.example.ui.theme.FilterChip
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.LocalCountersStore
import com.example.phone.PhoneCommandParser
import com.example.phone.weather.DeviceWeatherQueries
import com.example.phone.weather.WeatherLocationMode
import com.example.phone.weather.WeatherSourceLog
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «SMN y clima» → «Localidad habitual»: the place used in Habitual (and by Instinct's weather conditions), resolved
 * with the same logic as the voice order, and the location mode. Changing them never makes a weather query.
 */
@Composable
internal fun WeatherHomeSection() {
  val context = LocalContext.current
  val weather = remember(context) { DeviceWeatherQueries.of(context) }
  val scope = rememberCoroutineScope()
  var home by remember { mutableStateOf<String?>(null) }
  var mode by remember { mutableStateOf<WeatherLocationMode?>(null) }
  var draft by rememberSaveable { mutableStateOf("") }
  var message by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }
  suspend fun reload() {
    val (current, label) = withContext(Dispatchers.IO) { weather.settings() }
    mode = current
    home = label
  }
  LaunchedEffect(Unit) { reload() }
  fun save(name: String) {
    busy = true
    scope.launch {
      val resolved = runCatchingCancellable { weather.saveHome(name) }.getOrNull()
      message = resolved?.let { "Localidad habitual: $it." } ?: "No encontré esa localidad del SMN"
      if (resolved != null) draft = ""
      reload()
      busy = false
    }
  }

  SettingsGroupHeader("Localidad habitual")
  SettingsDescription("En modo Habitual Insto consulta el clima de esta localidad, sin leer la ubicación del teléfono. " +
    "Las condiciones del clima de ${com.example.phone.AgentIdentity.current} también la usan.")
  Text("Actual: ${home ?: "…"}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("weather_home"))
  CarbonTextField(
    value = draft,
    onValueChange = { draft = it.take(100) },
    label = { Text("Localidad («Córdoba, Córdoba»)") },
    singleLine = true,
    modifier = Modifier.fillMaxWidth().testTag("weather_home_field"),
  )
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    // The voice order's place form: lower case, no accents, the comma kept between locality and province.
    val name = draft.split(',').joinToString(", ") { PhoneCommandParser.normalize(it) }.trim(' ', ',')
    OutlinedButton(enabled = !busy && name.isNotBlank(), onClick = { save(name) }) { Text("Guardar") }
    TextButton(enabled = !busy, onClick = { save(DeviceWeatherQueries.INITIAL_HOME) }) { Text("Volver a Capital Federal") }
  }
  message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("weather_home_result")) }

  SettingsGroupHeader("Modo")
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    WeatherLocationMode.entries.forEach { option ->
      FilterChip(
        selected = mode == option,
        enabled = !busy,
        onClick = {
          scope.launch {
            weather.setMode(option)
            reload()
          }
        },
        label = { Text(option.label) },
      )
    }
  }
  SettingsDescription(when (mode) {
    WeatherLocationMode.ADAPTIVE -> "Adaptativo usa una posición reciente del teléfono. Sin permiso de ubicación, usa la localidad habitual."
    WeatherLocationMode.TRAVEL -> "Viaje conserva la estación mientras te movés menos de 15 km. Sigue activo hasta que lo desactives."
    else -> "Habitual usa la localidad guardada."
  })
}

/** Centro de salud: which source answered the weather queries. From what the queries recorded; no network. */
@Composable
internal fun WeatherSourcesSection() {
  val context = LocalContext.current
  var open by remember { mutableStateOf(false) }
  var lines by remember { mutableStateOf<List<String>?>(null) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar fuentes del clima" else "Fuentes del clima") }
  if (!open) return
  LaunchedEffect(Unit) {
    lines = withContext(Dispatchers.IO) {
      val last = WeatherSourceLog.last(context)
      val totals = WeatherSourceLog.totals(LocalCountersStore(context).read())
      listOfNotNull(last?.let { "Estado: ${WeatherSourceLog.status(it).label}" },
        last?.let { "Última consulta (${formatHealthTime(it.atMillis)}): ${WeatherSourceLog.describe(it)}" }
        ?: "Todavía no hubo consultas del clima.") +
        totals.filterValues { it > 0 }.map { (source, count) -> "${source.label}: $count" }
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text("Respuestas por fuente en los últimos días. «Falla previa» es el error de la fuente preferida antes de usar otra.",
      style = MaterialTheme.typography.bodySmall)
    lines?.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
  }
}
