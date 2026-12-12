package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.HorizontalDivider
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.phone.Place
import com.example.phone.PlaceTriggers
import com.example.phone.SavedPlacesRepository
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import kotlinx.coroutines.launch

/**
 * Ajustes → Lugares (1.39.0): the addresses of «casa» and «trabajo» and, for the reminders «cuando llegue a casa…», the
 * wifi of each one. The wifi is the first choice; without it, the address and the location «todo el tiempo».
 */
@Composable
internal fun PlacesSettingsSection() {
  val context = LocalContext.current
  val places = remember { SavedPlacesRepository(context.applicationContext) }
  var revision by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) { revision++; onPauseOrDispose { } }
  var message by remember { mutableStateOf<String?>(null) }
  var pending by remember { mutableStateOf<Place?>(null) }
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  // Android can take a moment to give the wifi's name: read off the main thread.
  fun useWifi(place: Place) {
    message = "Leyendo el wifi…"
    scope.launch {
      message = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { PlaceTriggers.useCurrentWifi(context, place) ?: "Listo: uso el wifi ${place.from}." }
          .getOrDefault("No pude leer el wifi.")
      }
      revision++
    }
  }
  val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    val place = pending
    pending = null
    if (!granted) message = "Sin el permiso de ubicación Android no dice el nombre del wifi."
    else if (place != null) useWifi(place)
    revision++
  }
  SettingsDescription("Para «recordame … cuando llegue a casa». Con el wifi Insto sabe si llegaste o te fuiste " +
    "(te fuiste: más de 3 minutos sin ese wifi). Android pide el permiso de ubicación para leer el nombre del wifi; " +
    "Insto no guarda ni envía tu ubicación.")
  if (!PlaceTriggers.locationOn(context)) SettingsDescription("La ubicación del teléfono está apagada: sin ella no se ve el wifi.")
  // Read again after each change and on return from Android's settings.
  androidx.compose.runtime.key(revision) { Place.entries.forEach { place ->
    HorizontalDivider()
    SettingsGroupHeader(place.noun.replaceFirstChar { it.titlecase() })
    SettingsDescription(places.address(place.alias)?.let { "Dirección: $it" }
      ?: "Sin dirección. Decí «mi ${if (place == Place.HOME) "casa" else "trabajo"} es …» en el panel.")
    val wifi = PlaceTriggers.wifi(context, place)
    SettingsDescription(if (wifi != null) "Wifi: $wifi" else "Sin wifi: uso la dirección y la ubicación.")
    OutlinedButton(onClick = {
      if (PlaceTriggers.locationGranted(context)) useWifi(place)
      else { pending = place; location.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
    }) { Text("Usar el wifi ${place.from}") }
    if (wifi != null) TextButton(onClick = { PlaceTriggers.saveWifi(context, place, null); revision++ }) { Text("Dejar de usar el wifi") }
  } }
  HorizontalDivider()
  if (!PlaceTriggers.backgroundGranted(context)) {
    SettingsDescription("Sin wifi, Insto avisa al llegar o salir (radio de 150 m) con la ubicación «todo el tiempo». " +
      "Si no la permitís, usá el wifi.")
    OutlinedButton(onClick = {
      context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }) { Text("Permitir ubicación todo el tiempo") }
  }
  message?.let { SettingsDescription(it) }
}
