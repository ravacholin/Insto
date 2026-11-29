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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Owns the one retained frame. A close during JPEG encoding lets that read finish before recycling it. */
internal class PendingScreenshot(val invocationId: String, private val image: Bitmap, val capturedAt: Long) {
  @Volatile var writing = false
    private set
  private var closed = false

  fun writeJpeg(context: Context): File? {
    synchronized(this) {
      if (closed || writing) return null
      writing = true
    }
    try {
      val directory = ScreenshotFiles.directory(context)
      if (!directory.isDirectory && !directory.mkdirs()) return null
      val file = File.createTempFile("captura-", ".jpg", directory)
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

/** Private FileProvider staging for WhatsApp. All filesystem work runs off the main thread. */
internal object ScreenshotFiles {
  private const val SHARE_TTL_MS = 180_000L
  private val handler = Handler(Looper.getMainLooper())
  private val io = CoroutineScope(Dispatchers.IO)

  fun directory(context: Context) = File(context.cacheDir, "instinct_screenshots")

  fun uri(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

  /** The same cleanup is triggered by confirmed auto-send or by the expiry for a manual/uncertain share. */
  fun cleanup(context: Context, file: File, uri: Uri): () -> Unit {
    val done = AtomicBoolean()
    val expire = Runnable {
      if (done.compareAndSet(false, true)) io.launch {
        runCatching { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        file.delete()
      }
    }
    handler.postDelayed(expire, (file.lastModified() + SHARE_TTL_MS - System.currentTimeMillis()).coerceIn(0L, SHARE_TTL_MS))
    return { handler.removeCallbacks(expire); expire.run() }
  }

  fun cleanOnStart(context: Context) {
    io.launch {
      ScreenshotSettings(context).migrate()
      android.util.AtomicFile(File(context.noBackupFilesDir, "screen-actions-metrics.json")).delete()
      directory(context).listFiles()?.forEach { file ->
        if (file.isFile) runCatching { cleanup(context, file, uri(context, file)) }
      }
    }
  }
}
