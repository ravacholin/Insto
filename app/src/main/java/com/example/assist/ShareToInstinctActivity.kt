package com.example.assist

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.core.content.IntentSanitizer
import androidx.lifecycle.lifecycleScope
import com.example.phone.AgentDelivery
import com.example.phone.AgentTransport
import com.example.ui.AttachmentFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Enviar al agente (Insto)» in Android's share sheet (1.67.0: through the Slack outbox, no longer WhatsApp). Text goes
 * as a message; a file is copied while the share's permission lasts and uploaded with the text as its comment.
 */
class ShareToInstinctActivity : ComponentActivity() {
  private var handedOff = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (intent.action != Intent.ACTION_SEND || intent.type == null || savedInstanceState?.getBoolean(HANDED_OFF) == true) {
      finish()
      return
    }
    handedOff = true
    lifecycleScope.launch {
      val message = try {
        forwardShare()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        "No se pudo abrir el contenido compartido."
      }
      Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
      finish()
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean(HANDED_OFF, handedOff)
  }

  private suspend fun forwardShare(): String {
    val transport = AgentTransport.current
    if (!transport.configured(this)) return AgentDelivery.NOT_CONFIGURED
    // 1.58.0: only what a share carries survives; a URI of Insto's own (or not content://) is never forwarded.
    val shared = sanitized(intent)
    val clipItem = shared.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val text = (shared.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: clipItem?.text)?.toString().orEmpty()
    // Text shares may attach a thumbnail in ClipData for the Android Sharesheet preview.
    val stream = IntentCompat.getParcelableExtra(shared, Intent.EXTRA_STREAM, Uri::class.java)
      ?: clipItem?.uri?.takeUnless { text.isNotBlank() && shared.type?.startsWith("text/") == true }
    // A stream the sanitizer dropped (Insto's own, or not content://) is refused as before, never sent as text alone.
    if (stream == null && carriesStream(intent)) return NO_PERMISSION
    if (stream == null) {
      if (text.isBlank()) return "No hay nada para enviar."
      return transport.send(applicationContext, text).message()
    }
    val readable = allowed(stream) && checkUriPermission(stream, Process.myPid(), Process.myUid(),
      Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
    if (!readable) return NO_PERMISSION
    val mimeType = contentResolver.getType(stream) ?: shared.type ?: "application/octet-stream"
    val name = displayName(stream) ?: "archivo-compartido"
    val local = withContext(Dispatchers.IO) { runCatching { AttachmentFiles.copy(applicationContext, stream, name) }.getOrNull() }
      ?: return "No se pudo leer el archivo compartido."
    return try {
      transport.sendFile(applicationContext, local, name, mimeType, text.takeIf { it.isNotBlank() }).message()
    } finally {
      local.delete()
    }
  }

  /** The shared file's own name, when its provider says it; never logged. */
  private fun displayName(uri: Uri): String? = runCatching {
    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() }?.take(120) else null
    }
  }.getOrNull()

  private val ownAuthorities: List<String> by lazy {
    runCatching {
      packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()))
        .providers.orEmpty().flatMap { it.authority.orEmpty().split(';') }
    }.getOrDefault(emptyList())
  }

  private fun allowed(uri: Uri): Boolean = ShareUriPolicy.allowed(uri.scheme, uri.authority, packageName, ownAuthorities)

  /** A copy with only the action, type, text, clip and allowed stream of a share: nothing else reaches the agent. */
  private fun sanitized(incoming: Intent): Intent = IntentSanitizer.Builder()
    .allowAction(Intent.ACTION_SEND)
    .allowType { true }
    .allowAnyComponent()
    .allowExtra(Intent.EXTRA_TEXT, CharSequence::class.java)
    .allowExtraStream(::allowed)
    // A single item, as before: its URI is checked below only when it is the file to send (not a text's preview).
    .allowClipData { clip -> clip.itemCount == 1 }
    .build()
    .sanitizeByFiltering(incoming)

  /** Whether the share, as it came, carried a file: the same reading as before the sanitizer. */
  private fun carriesStream(incoming: Intent): Boolean {
    val clipItem = incoming.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val text = (incoming.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: clipItem?.text)?.toString().orEmpty()
    val extra = runCatching { IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java) }.getOrNull()
    return extra != null || clipItem?.uri != null && !(text.isNotBlank() && incoming.type?.startsWith("text/") == true)
  }

  private companion object {
    const val HANDED_OFF = "handed_off"
    const val NO_PERMISSION = "La app de origen no dio permiso para compartir el archivo."
  }
}
