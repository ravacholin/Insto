package com.example.assist

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.context.ScreenContext
import com.example.context.ScreenContextBridge
import com.example.context.ScreenContextFlattener
import com.example.context.ScreenContextSettings
import com.example.context.ScreenImage
import com.example.context.ScreenImageMath
import com.example.context.ScreenImageMode
import com.example.context.ScreenImagePolicy
import com.example.context.ScreenNode
import com.example.context.ScreenWindow
import com.example.context.ScreenZone
import java.io.ByteArrayOutputStream

/** The tree of the app that was on screen, already reduced to [ScreenNode]s. Never logged. */
internal class ScreenTree(
  val packageName: String,
  val windows: List<ScreenWindow>,
  val webUri: String?,
  val source: ScreenContext.Source,
) {
  override fun toString() = "ScreenTree(package=$packageName, source=$source, windows=${windows.size})"
}

/** A capture already reduced and compressed, with the size it had before reduction. Memory only. */
internal class ReducedCapture(val jpeg: ByteArray, val width: Int, val height: Int, val captureWidth: Int, val captureHeight: Int) {
  override fun toString() = "ReducedCapture(${width}x$height of ${captureWidth}x$captureHeight, bytes=${jpeg.size})"
}

/** Bitmap work for the capture. Every function runs on a background thread; none keeps a Bitmap. */
internal object ScreenBitmaps {
  /**
   * A reduced JPEG copy of [source]. [source] is not recycled here: its owner does it right after. A hardware bitmap
   * (the accessibility capture) is copied to software first, since it cannot be scaled directly.
   */
  fun reduce(source: Bitmap): ReducedCapture? {
    if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
    val software = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.HARDWARE)
      source.copy(Bitmap.Config.ARGB_8888, false) ?: return null else source
    try {
      val (width, height) = ScreenImageMath.reduced(software.width, software.height)
      val scaled = if (width == software.width && height == software.height) software
        else Bitmap.createScaledBitmap(software, width, height, true)
      try {
        val jpeg = compress(scaled) ?: return null
        return ReducedCapture(jpeg, width, height, source.width, source.height)
      } finally {
        if (scaled !== software) scaled.recycle()
      }
    } finally {
      if (software !== source) software.recycle()
    }
  }

  /** JPEG at [ScreenImageMath.QUALITY], once more at the fallback quality if it is too large; null if still too large. */
  fun compress(bitmap: Bitmap): ByteArray? {
    for (quality in intArrayOf(ScreenImageMath.QUALITY, ScreenImageMath.QUALITY_FALLBACK)) {
      val out = ByteArrayOutputStream()
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
      if (out.size() <= ScreenImageMath.MAX_JPEG_BYTES) return out.toByteArray()
    }
    return null
  }

  /** [image] cropped to [zone] (image pixels, already normalized), as a new image without screen alignment. */
  fun crop(image: ScreenImage, zone: ScreenZone): ScreenImage? {
    val decoded = BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size) ?: return null
    try {
      val rect = Rect(zone.left.coerceIn(0, decoded.width), zone.top.coerceIn(0, decoded.height),
        zone.right.coerceIn(0, decoded.width), zone.bottom.coerceIn(0, decoded.height))
      if (rect.width() <= 0 || rect.height() <= 0) return null
      val cropped = Bitmap.createBitmap(decoded, rect.left, rect.top, rect.width(), rect.height())
      try {
        val jpeg = compress(cropped) ?: return null
        return ScreenImage(jpeg, cropped.width, cropped.height, scale = null)
      } finally {
        if (cropped !== decoded) cropped.recycle()
      }
    } finally {
      decoded.recycle()
    }
  }

  /**
   * «Mandar a Instinct» (fase 5): [image] again at one reduction step (longer side and JPEG quality), in memory.
   * Null when it cannot be decoded or encoded. Background thread only.
   */
  fun encode(image: ScreenImage, maxSide: Int, quality: Int): ByteArray? {
    val decoded = BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size) ?: return null
    try {
      val (width, height) = ScreenImageMath.reduced(decoded.width, decoded.height, maxSide)
      val scaled = if (width == decoded.width && height == decoded.height) decoded
        else Bitmap.createScaledBitmap(decoded, width, height, true)
      try {
        val out = ByteArrayOutputStream()
        return if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
      } finally {
        if (scaled !== decoded) scaled.recycle()
      }
    } finally {
      decoded.recycle()
    }
  }

  /** A small copy for the panel's thumbnail. */
  fun thumbnail(image: ScreenImage, maxSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
  }

  /** Real size of the default display: system bars and cutouts included, the origin of absolute bounds. */
  fun displaySize(context: Context): Pair<Int, Int>? = runCatching {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
    val point = Point()
    @Suppress("DEPRECATION") display.getRealSize(point)
    point.x to point.y
  }.getOrNull()?.takeIf { it.first > 0 && it.second > 0 }
}

/**
 * Turns a tree and an optional capture into what the panel receives. Off the main thread (the screen worker). Applies
 * the switch, the excluded apps and the image discard rules, and publishes to [ScreenContextBridge] only.
 */
internal object ScreenCaptureAssembler {
  fun capture(context: Context, tree: ScreenTree?, shot: ReducedCapture?, now: Long = SystemClock.elapsedRealtime()): ScreenContextBridge.Capture {
    val settings = ScreenContextSettings(context)
    if (!settings.enabled() || tree == null) return ScreenContextBridge.Capture.Skipped
    val excluded = settings.excludedPackages()
    val keepImage = shot != null && settings.imageMode() != ScreenImageMode.NEVER &&
      ScreenImagePolicy.discard(tree.packageName, context.packageName, excluded, tree.windows) == null
    val provisional = shot?.takeIf { keepImage }?.let { ScreenImage(it.jpeg, it.width, it.height, scale = null) }
    val label = runCatching {
      context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(tree.packageName, 0)).toString()
    }.getOrDefault(tree.packageName)
    val read = runCatching {
      ScreenContextFlattener.flatten(tree.windows, tree.packageName, label, tree.webUri, context.packageName, excluded, now,
        source = tree.source, image = provisional, allowEmpty = true)
    }.getOrNull() ?: return ScreenContextBridge.Capture.Skipped
    val image = if (provisional == null || shot == null) null else {
      val display = ScreenBitmaps.displaySize(context)
      val scale = display?.let {
        ScreenImageMath.alignment(shot.captureWidth, shot.captureHeight, it.first, it.second,
          ScreenContextFlattener.extent(read.lines), provisional.width)
      }
      ScreenImage(provisional.jpeg, provisional.width, provisional.height, scale)
    }
    return ScreenContextBridge.Capture.Read(read.copy(image = image))
  }
}

/**
 * Reads the window under the pill or the tile through Accessibility. Runs on the service's thread, as Android asks for
 * window content; it only reads, never acts. Recycles every node it opens (a no-op from Android 13).
 */
internal object AccessibilityScreenReader {
  fun read(windows: List<AccessibilityWindowInfo>?, activeRoot: AccessibilityNodeInfo?, ownPackage: String): ScreenTree? {
    val target = pick(windows, ownPackage)
    val root = target?.root ?: activeRoot?.takeIf { it.packageName?.toString() != ownPackage }
    if (root == null) {
      @Suppress("DEPRECATION") activeRoot?.let { runCatching { it.recycle() } }
      return null
    }
    try {
      val packageName = root.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
      if (packageName == ownPackage) return null
      var budget = ScreenContextFlattener.MAX_NODES
      val bounds = Rect()
      fun convert(node: AccessibilityNodeInfo, depth: Int): ScreenNode {
        budget--
        node.getBoundsInScreen(bounds)
        val left = bounds.left; val top = bounds.top; val width = bounds.width(); val height = bounds.height()
        val children = if (budget <= 0 || depth > 80) emptyList() else (0 until node.childCount).mapNotNull { index ->
          if (budget <= 0) return@mapNotNull null
          val child = runCatching { node.getChild(index) }.getOrNull() ?: return@mapNotNull null
          try { convert(child, depth + 1) } finally { @Suppress("DEPRECATION") runCatching { child.recycle() } }
        }
        return ScreenNode(
          text = node.text?.toString(),
          left = left, top = top, width = width, height = height,
          visible = node.isVisibleToUser,
          password = node.isPassword,
          children = children,
        )
      }
      val title = target?.title?.toString()
      return ScreenTree(packageName, listOf(ScreenWindow(title, convert(root, 0))), null, ScreenContext.Source.ACCESSIBILITY)
    } finally {
      @Suppress("DEPRECATION") runCatching { root.recycle() }
      if (activeRoot != null && activeRoot !== root) @Suppress("DEPRECATION") runCatching { activeRoot.recycle() }
    }
  }

  /** The focused (else topmost) application window that is not Insto's: Insto's own windows are never read. */
  private fun pick(windows: List<AccessibilityWindowInfo>?, ownPackage: String): AccessibilityWindowInfo? {
    val apps = windows.orEmpty().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.filter { window ->
      val root = window.root ?: return@filter false
      try { root.packageName?.toString() != ownPackage } finally { @Suppress("DEPRECATION") runCatching { root.recycle() } }
    }
    return apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.layer }
  }
}
