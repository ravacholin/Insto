package com.example

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * [runCatching] for a [block] that suspends. `runCatching` also catches the coroutine's own cancellation, and the
 * cancelled work goes on as if the operation had only failed; here a cancellation is thrown again.
 *
 * A `withTimeout` of the block's own that expired is a failure like any other: the coroutine that called it is still
 * active. The deadline of a caller cancels this coroutine, so it is thrown again like every other cancellation.
 */
internal suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
  Result.success(block())
} catch (error: Throwable) {
  if (error is CancellationException) {
    currentCoroutineContext().ensureActive()
    if (error !is TimeoutCancellationException) throw error
  }
  Result.failure(error)
}
