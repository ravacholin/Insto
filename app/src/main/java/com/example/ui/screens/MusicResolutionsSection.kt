package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.SpotifyDiagnostics
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Centro de salud → «Nombres de música» (1.53.0): los últimos pedidos a Spotify, qué oyó Insto, qué corrigió, con qué
 * puntuación y qué eligió. Solo en este teléfono; no va en el informe exportado.
 */
@Composable
internal fun MusicResolutionsSection() {
  val context = LocalContext.current.applicationContext
  val revision by SpotifyDiagnostics.changes.collectAsState()
  var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
  var open by remember { mutableStateOf(false) }
  LaunchedEffect(revision) {
    rows = withContext(Dispatchers.IO) { runCatching { SpotifyDiagnostics(context).musicResolutions() }.getOrDefault(emptyList()) }
  }
  if (rows.isEmpty()) return
  Column(Modifier.fillMaxWidth().testTag("health_music"), verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Text("Nombres de música", style = MaterialTheme.typography.titleSmall)
    val corrected = rows.count { (it.optJSONArray("corrections")?.length() ?: 0) > 0 || it.optString("decision") == "elegido" }
    Text("Últimos ${rows.size} pedidos a Spotify · $corrected con corrección o elección")
    TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar detalle" else "Ver detalle") }
    if (open) rows.forEach { row -> Text(line(row), style = MaterialTheme.typography.bodySmall) }
  }
}

private fun line(row: JSONObject): String {
  val at = java.text.SimpleDateFormat("d/M H:mm", java.util.Locale.ROOT).format(java.util.Date(row.optLong("at")))
  val corrections = row.optJSONArray("corrections")
  val fixed = (0 until (corrections?.length() ?: 0)).mapNotNull { corrections?.optJSONObject(it) }.joinToString("; ") {
    "«${it.optString("heard")}» → «${it.optString("chosen")}» (${score(it.opt("score"))}, ${it.optString("source")})"
  }
  return listOfNotNull(
    at,
    "oyó ${row.optString("heard")}",
    fixed.takeIf { it.isNotEmpty() }?.let { "corrigió $it" },
    row.optString("decision"),
    row.opt("score")?.takeIf { it != JSONObject.NULL }?.let { "puntuación ${score(it)}" },
    row.optString("chosen").takeIf { it.isNotBlank() && !row.isNull("chosen") }?.let { "eligió $it" },
  ).joinToString(" · ")
}

private fun score(value: Any?): String = (value as? Number)?.let { "%.2f".format(java.util.Locale.forLanguageTag("es-AR"), it.toDouble()) } ?: "—"
