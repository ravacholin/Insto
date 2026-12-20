package com.example.assist

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

/** Owns the one retained frame. A close during JPEG encoding lets that read finish before recycling it. */
internal class PendingScreenshot(val invocationId: String, private val image: Bitmap, val capturedAt: Long) {
  @Volatile var writing = false
    private set
  private var closed = false

  fun writeJpeg(context: Context, prefix: String = "captura-"): File? {
    synchronized(this) {
      if (closed || writing) return null
      writing = true
    }
    try {
      val directory = ScreenshotFiles.directory(context)
      if (!directory.isDirectory && !directory.mkdirs()) return null
      val file = File.createTempFile(prefix, ".jpg", directory)
      var written = false
      try {
        written = file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return file.takeIf { written }
      } finally {
        if (!written) file.delete()
      }
    } finally {
      synchronized(this) {
        if (closed) image.recycle()
        writing = false
      }
    }
  }

  @Synchronized fun close(): Boolean {
    if (!closed) {
      closed = true
      if (!writing) image.recycle()
    }
    return !writing
  }
}

/** Private FileProvider staging for a share (ChatGPT, 1.75.0). All filesystem work runs off the main thread. */
internal object ScreenshotFiles {
  private const val SHARE_TTL_MS = 180_000L
  /**
   * ChatGPT reads the image when its composer takes it, and again if the person sends it later by hand: its copy
   * lives longer, and nothing deletes it right after the launch. Still bounded, also across a restart of Insto.
   */
  const val CHATGPT_PREFIX = "captura-chatgpt-"
  const val CHATGPT_TTL_MS = 15 * 60_000L

  private fun ttl(file: File) = if (file.name.startsWith(CHATGPT_PREFIX)) CHATGPT_TTL_MS else SHARE_TTL_MS
  private val handler = Handler(Looper.getMainLooper())
  // The process's supervised background scope: a failure of one cleanup (or of the start's migration) never cancels
  // the scope and with it every later expiry, which would leave staged captures and ChatGPT's grants behind.
  private val io get() = com.example.BackgroundScope.scope

  fun directory(context: Context) = File(context.cacheDir, "instinct_screenshots")

  fun uri(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

  /** The same cleanup is triggered by a finished send or by the expiry; it also revokes ChatGPT's grant. */
  fun cleanup(context: Context, file: File, uri: Uri): () -> Unit {
    val ttlMs = ttl(file)
    val done = AtomicBoolean()
    val expire = Runnable {
      if (done.compareAndSet(false, true)) io.launch {
        runCatching { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        file.delete()
      }
    }
    handler.postDelayed(expire, (file.lastModified() + ttlMs - System.currentTimeMillis()).coerceIn(0L, ttlMs))
    return { handler.removeCallbacks(expire); expire.run() }
  }

  fun cleanOnStart(context: Context) {
    io.launch {
      runCatching { ScreenshotSettings(context).migrate() }
      android.util.AtomicFile(File(context.noBackupFilesDir, "screen-actions-metrics.json")).delete()
      directory(context).listFiles()?.forEach { file ->
        if (file.isFile) runCatching { cleanup(context, file, uri(context, file)) }
      }
    }
  }
}
