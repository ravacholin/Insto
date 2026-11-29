package com.example.assist

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executors

/**
 * The panel's only door to «manos»: every call is posted to the connected Accessibility service's thread and every
 * answer comes back on the main thread. Only the floating panel's controller uses it, at the person's request; Instinct,
 * the mailbox, push, routines and proposals never reach it (see InstinctCannotTouchScreenTest).
 */
internal object ScreenHands {
  enum class Availability { READY, NO_SERVICE, OLD_ANDROID, NEEDS_REACTIVATION }

  fun availability(): Availability = when {
    android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R -> Availability.OLD_ANDROID
    !PingAutoSendAccessibilityService.isConnected() -> Availability.NO_SERVICE
    PingAutoSendAccessibilityService.needsReactivationForImages() -> Availability.NEEDS_REACTIVATION
    else -> Availability.READY
  }

  private fun withActuator(missing: () -> Unit, block: (ScreenActuator) -> Unit) {
    if (!PingAutoSendAccessibilityService.onHands(block)) missing()
  }

  fun read(excluded: Set<String>, withImage: Boolean, done: (ScreenActuator.ReadResult) -> Unit) =
    withActuator({ done(ScreenActuator.ReadResult.Refused(ScreenForbidden.Reason.DISABLED)) }) { it.read(excluded, withImage, done) }

  fun showMarks(marks: List<Mark>, onTouch: (Int?) -> Unit) = withActuator({}) { it.showMarks(marks, onTouch) }

  fun highlight(marks: List<Mark>, all: List<Mark>, caption: String?, onTouch: (Int?) -> Unit) =
    withActuator({}) { it.highlight(marks, all, caption, onTouch) }

  fun clear() = withActuator({}) { it.clearOverlay() }

  fun perform(reading: ScreenActuator.Reading, mark: Mark?, action: ScreenActuator.Action, text: String?, excluded: Set<String>,
    allowGesture: Boolean, done: (ScreenActuator.Result) -> Unit) =
    withActuator({ done(ScreenActuator.Result(ScreenActionMetrics.Outcome.FAILED)) }) {
      it.perform(reading, mark, action, text, excluded, allowGesture, done)
    }
}

/** [ScreenActionMetrics] in private storage excluded from backups. Counters only; writes on one background thread. */
class ScreenActionMetricsStore(context: Context) {
  private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))

  fun read(): ScreenActionMetrics.Snapshot = synchronized(lock) {
    runCatching { ScreenActionMetrics.decode(file.readFully().toString(Charsets.UTF_8)) }.getOrDefault(ScreenActionMetrics.Snapshot())
  }

  fun record(kind: ScreenActionMetrics.Kind, outcome: ScreenActionMetrics.Outcome) {
    writer.execute {
      runCatching {
        synchronized(lock) {
          val updated = ScreenActionMetrics.record(read(), kind, outcome)
          val stream = file.startWrite()
          try {
            stream.write(ScreenActionMetrics.encode(updated).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
          } catch (error: Exception) {
            file.failWrite(stream)
            throw error
          }
        }
      }
    }
  }

  companion object {
    const val FILE_NAME = "screen-actions-metrics.json"
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "insto-hands-metrics").apply { isDaemon = true } }
  }
}
