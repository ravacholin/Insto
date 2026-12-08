package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.SpotifyAccount
import com.example.phone.SpotifyConnectionCheck
import com.example.phone.SpotifyDeviceStatus
import com.example.phone.SpotifyDiagnostics
import com.example.phone.SpotifyLogin
import com.example.phone.SpotifyPkce
import com.example.phone.SpotifyProblem
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SpotifySettingsStatus(
  val clientId: String?,
  val linked: Boolean,
  val missingScopes: Boolean,
  val expired: Boolean,
  val confirmed: Boolean,
  val lastError: JSONObject?,
)

@Composable
internal fun SpotifySettingsSection() {
  val context = LocalContext.current.applicationContext
  val account = remember(context) { SpotifyAccount(context) }
  val diagnostics = remember(context) { SpotifyDiagnostics(context) }
  val scope = rememberCoroutineScope()
  val login by SpotifyLogin.state.collectAsState()
  val revision by SpotifyDiagnostics.changes.collectAsState()
  var status by remember { mutableStateOf<SpotifySettingsStatus?>(null) }
  var clientId by remember { mutableStateOf("") }
  var checking by remember { mutableStateOf(false) }
  var check by remember { mutableStateOf<SpotifyConnectionCheck?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(login, revision) {
    status = withContext(Dispatchers.IO) {
      SpotifySettingsStatus(account.clientId(), account.linked(), account.missingPlaybackScopes(),
        account.hasUnreadableGrant() || diagnostics.currentAuthorizationExpired(), diagnostics.latestPlaybackConfirmed(),
        diagnostics.lastError())
    }
    if (clientId.isEmpty()) clientId = status?.clientId.orEmpty()
  }
  val linked = status?.linked
  SettingsDescription("Insto usa el dispositivo activo de Spotify Connect. Si hace falta, abre Spotify para preparar " +
    "la reproducción. Podés elegir otro dispositivo desde Spotify. El control por Web API requiere Premium.")
  SettingsGroupHeader("Conectar cuenta")
  SettingsDescription("En developer.spotify.com/dashboard, abrí o creá tu app de Spotify con Web API y registrá " +
    "${SpotifyPkce.REDIRECT} como Redirect URI. Copiá el Client ID acá.")
  OutlinedTextField(clientId, { clientId = it.trim().take(64) }, Modifier.fillMaxWidth().testTag("spotify_client_id"),
    singleLine = true, label = { Text("Client ID") })
  val expired = check?.let { it.error?.problem == SpotifyProblem.EXPIRED } ?: (status?.expired == true)
  val needsScopes = status?.missingScopes == true || check?.error?.problem == SpotifyProblem.SCOPES
  val waiting = login == SpotifyLogin.State.Waiting
  val authorizationLabel = when {
    linked == true && clientId != status?.clientId -> "Autorizar otro Client ID"
    expired -> "Reconectar"
    linked != true -> "Conectar"
    needsScopes -> "Autorizar reproducción"
    else -> null
  }
  if (linked == true && needsScopes)
    SettingsDescription("La autorización anterior permite leer playlists. Para reproducir, Insto necesita permiso " +
      "para controlar el reproductor y consultar el dispositivo y lo que está sonando. Podés autorizar esos permisos en Spotify.")
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    if (authorizationLabel != null) OutlinedButton(onClick = {
      val id = clientId
      check = null
      scope.launch { message = withContext(Dispatchers.IO) { SpotifyLogin.start(context, id) } }
    }, enabled = SpotifyPkce.validClientId(clientId) && !waiting && !checking && linked != null) { Text(authorizationLabel) }
    if (waiting) TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { SpotifyLogin.cancel() } } }) { Text("Cancelar") }
    else if (linked == true) TextButton(onClick = {
      scope.launch {
        val removed = withContext(Dispatchers.IO) { runCatching { SpotifyLogin.disconnect(context) }.isSuccess }
        if (removed) {
          check = null
          message = "Cuenta desconectada."
        } else message = "No se pudo quitar la autorización guardada."
      }
    }, enabled = !checking) { Text("Desconectar") }
  }
  when (val state = login) {
    SpotifyLogin.State.Waiting -> SettingsDescription("Esperando la autorización en Spotify…")
    is SpotifyLogin.State.Failed -> SettingsDescription(state.message)
    else -> Unit
  }
  message?.let { SettingsDescription(it) }

  SettingsGroupHeader("Estado de la conexión")
  val confirmed = status?.confirmed == true
  Text(when {
    checking -> "Comprobando…"
    check?.state == "API operativa" && confirmed && check?.device == SpotifyDeviceStatus.AVAILABLE ->
      "Reproducción operativa en el último pedido comprobado"
    check != null -> check!!.state
    expired -> "Autorización vencida"
    linked == true && login == SpotifyLogin.State.Linked -> "Autenticado · API sin probar"
    linked == true -> "Autorización guardada"
    else -> "Sin configurar"
  })
  OutlinedButton(onClick = {
    checking = true
    scope.launch {
      try {
        message = null
        check = withContext(Dispatchers.IO) { account.diagnose() }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        message = "No pude completar la prueba de conexión."
      } finally {
        checking = false
      }
    }
  }, enabled = !checking && !waiting) { Text("Probar conexión") }
  check?.let { result ->
    fun state(value: Boolean?) = when (value) { true -> "sí"; false -> "no"; null -> "sin comprobar" }
    SettingsDescription(
      "Client ID guardado: ${state(result.configured)}\n" +
      "Autorización almacenada: ${state(result.stored)}\n" +
      "Renovación del token: ${if (result.renewed) "correcta" else "sin confirmar"}\n" +
      "Acceso efectivo a la API: ${if (result.api) "confirmado" else "sin confirmar"}\n" +
      "Búsqueda de catálogo: ${if (result.catalog) "correcta" else "sin confirmar"}\n" +
      "Permiso de lectura del reproductor: ${state(result.readPlayback)}\n" +
      "Permiso de control del reproductor: ${state(result.modifyPlayback)}\n" +
      "Dispositivo: ${result.device?.label ?: "sin comprobar"}")
    listOfNotNull(result.catalogError, result.error).distinct().forEach { SettingsDescription(it.description()) }
    if (result.catalog && !confirmed)
      SettingsDescription("Probá un pedido de reproducción para confirmar que Spotify lo ejecuta.")
  }
  SettingsGroupHeader("Último error")
  val error = status?.lastError
  if (error == null) SettingsDescription("Sin errores registrados.")
  else {
    val failure = error.optJSONObject("failure")
    val problem = SpotifyProblem.entries.firstOrNull { it.name == failure?.optString("category") }
    val summary = listOfNotNull(problem?.label, failure?.optString("endpoint")?.takeIf(String::isNotBlank),
      failure?.optInt("http")?.takeIf { it > 0 }?.let { "HTTP $it" },
      failure?.optString("message")?.takeIf(String::isNotBlank),
      failure?.optString("reason")?.takeIf(String::isNotBlank))
    val at = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(error.optLong("at")))
    SettingsDescription((listOf(at) + summary).joinToString(" · "))
    TextButton(onClick = {
      context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("Diagnóstico de Spotify", error.toString(2)))
    }) { Text("Copiar diagnóstico") }
  }
}
