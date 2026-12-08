package com.example.context

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * An image shared with «Entender con Insto» (1.47.0), already checked and reduced: a JPEG of at most [MAX_SIDE] px,
 * only in memory (no temporary file), gone with the panel's context. [digest] identifies it for the extraction cache.
 */
class SharedImage(val jpeg: ByteArray, val width: Int, val height: Int) {
  val digest: String by lazy { MessageDigest.getInstance("SHA-256").digest(jpeg).joinToString("") { "%02x".format(it) } }

  companion object {
    const val MAX_BYTES = 12L * 1024 * 1024
    const val MAX_SIDE = 1280
    const val MAX_PIXELS = 50_000_000L
    val types = setOf("image/jpeg", "image/png", "image/webp")
  }
}

/**
 * «Entender con Insto» in the share sheet (1.47.0), apart from «Insto», which still forwards to Instinct as before
 * ([com.example.assist.ShareToInstinctActivity]). Text goes the way of [SharedTextIntents]; an image is read here, with
 * every check before decoding: a `content:` URI the sender granted, a known image type, a size, sane dimensions.
 * Never a file path, a URL to fetch or another app's data.
 */
object SharedContentIntents {
  const val ALIAS = "com.example.assist.UnderstandShareAlias"

  sealed interface Read {
    data class Text(val context: SharedTextContext) : Read
    data class Image(val image: SharedImage) : Read
    data class Refused(val message: String) : Read
  }

  /** An image share to «Entender con Insto»; text shares and selections stay with [SharedTextIntents]. */
  fun isImage(intent: Intent): Boolean = intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true

  fun readImage(intent: Intent, resolver: ContentResolver): Read {
    val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
      ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
      ?: return Read.Refused("No llegó ninguna imagen. Compartila de nuevo.")
    return readImage(uri, intent.type, resolver)
  }

  fun readImage(uri: Uri, declared: String?, resolver: ContentResolver): Read = runCatching {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return Read.Refused("Solo puedo leer imágenes compartidas por otra app.")
    val type = runCatching { resolver.getType(uri) }.getOrNull() ?: declared
    if (type !in SharedImage.types) return Read.Refused("Ese formato no lo puedo leer. Compartí una imagen JPEG, PNG o WebP.")
    val size = runCatching {
      resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    }.getOrNull()
    if (size != null && size > SharedImage.MAX_BYTES) return Read.Refused("La imagen es demasiado grande (más de 12 MB).")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return Read.Refused(PERMISSION)
    val w = bounds.outWidth; val h = bounds.outHeight
    if (w <= 0 || h <= 0 || w.toLong() * h > SharedImage.MAX_PIXELS) return Read.Refused("No pude leer esa imagen. Probá con otra.")
    var sample = 1
    while (maxOf(w, h) / (sample * 2) >= SharedImage.MAX_SIDE) sample *= 2
    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
      ?: return Read.Refused("No pude leer esa imagen. Probá con otra.")
    val scale = minOf(1f, SharedImage.MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
    val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
      (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
    val image = SharedImage(out.toByteArray(), scaled.width, scaled.height)
    if (scaled !== bitmap) scaled.recycle()
    bitmap.recycle()
    Read.Image(image)
  }.getOrElse { error ->
    if (error is SecurityException) Read.Refused(PERMISSION) else Read.Refused("No pude leer esa imagen. Probá con otra.")
  }

  private const val PERMISSION = "La app de origen no dio permiso para leer la imagen."
}
