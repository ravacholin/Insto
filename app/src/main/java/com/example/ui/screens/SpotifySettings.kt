package com.example.ui.screens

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
import android.content.Intent
import android.provider.Settings
import com.example.phone.InstinctReadiness
import com.example.phone.SpotifyAccount
import com.example.phone.SpotifyLogin
import com.example.phone.SpotifyPkce
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ajustes › Spotify (1.50.1): the person's own Spotify app, so that «reproducí Billordo en Spotify» plays. */
@Composable
internal fun SpotifySettingsSection() {
  val context = LocalContext.current.applicationContext
  val account = remember(context) { SpotifyAccount(context) }
  val scope = rememberCoroutineScope()
  val login by SpotifyLogin.state.collectAsState()
  var linked by remember { mutableStateOf<Boolean?>(null) }
  var clientId by remember { mutableStateOf("") }
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(login) {
    val (isLinked, saved) = withContext(Dispatchers.IO) { account.linked() to account.clientId() }
    linked = isLinked
    if (clientId.isEmpty()) clientId = saved.orEmpty()
  }
  SettingsDescription("Spotify no reproduce lo que le piden otras apps por nombre: solo abre su búsqueda. Con tu cuenta " +
    "conectada, Insto le pregunta a Spotify qué es lo que pediste («Billordo») y le abre ese tema, que Spotify sí reproduce. " +
    "La cuenta se usa solo para buscar y leer tus playlists; Insto no ve tu contraseña.")
  SettingsGroupHeader("Cómo conectarla (una sola vez)")
  SettingsDescription("1. Entrá a developer.spotify.com/dashboard con tu cuenta de Spotify (sirve «Continuar con Facebook») " +
    "y tocá «Create app».\n2. En «Redirect URIs» poné exactamente ${SpotifyPkce.REDIRECT} y marcá «Web API».\n" +
    "3. Copiá el «Client ID» de la app, pegalo acá y tocá «Conectar».\nSpotify exige que la cuenta dueña de esa app sea Premium.")
  OutlinedTextField(clientId, { clientId = it.trim().take(64) }, Modifier.fillMaxWidth().testTag("spotify_client_id"), singleLine = true,
    label = { Text("Client ID") })
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = {
      val id = clientId
      scope.launch { message = withContext(Dispatchers.IO) { SpotifyLogin.start(context, id) } }
    },
      enabled = SpotifyPkce.validClientId(clientId) && login != SpotifyLogin.State.Waiting) {
      Text(if (linked == true) "Volver a conectar" else "Conectar")
    }
    if (linked == true) TextButton(onClick = {
      scope.launch {
        withContext(Dispatchers.IO) { SpotifyLogin.disconnect(context) }
        linked = false
        message = "Cuenta desconectada."
      }
    }) { Text("Desconectar") }
  }
  SettingsDescription(when (val state = login) {
    SpotifyLogin.State.Waiting -> "Esperando que autorices a Insto en la página de Spotify…"
    is SpotifyLogin.State.Failed -> state.message
    else -> when (linked) { true -> "Cuenta conectada."; false -> "Sin conectar."; null -> "…" }
  })
  message?.let { SettingsDescription(it) }
  // Optional: without it Spotify still plays; Insto only cannot confirm it.
  SettingsGroupHeader("Confirmar que suena")
  val access = remember(login, linked) { InstinctReadiness.granted(context, InstinctReadiness.Capability.NOTIFICATION_LISTENER) }
  SettingsDescription(if (access) "Insto puede confirmar qué está sonando." else
    "Opcional: con el acceso a notificaciones de «Insto · control multimedia», Insto confirma que el tema está sonando.")
  if (!access) OutlinedButton(onClick = {
    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }) { Text("Activar acceso a notificaciones") }
}
