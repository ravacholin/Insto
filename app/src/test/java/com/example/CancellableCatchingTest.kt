package com.example

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CancellableCatchingTest {
  @Test fun `un valor y una falla se devuelven como siempre`() = runTest {
    assertEquals(3, runCatchingCancellable { 3 }.getOrNull())
    assertTrue(runCatchingCancellable { throw IOException() }.exceptionOrNull() is IOException)
  }

  @Test fun `cancelar no sigue con lo que viene despues`() = runTest {
    var went = false
    val job = async { runCatchingCancellable { awaitCancellation() }; went = true }
    runCurrent()
    job.cancel()
    runCurrent()
    assertTrue(job.isCancelled)
    assertFalse(went)
  }

  @Test fun `un plazo propio vencido es una falla recuperable`() = runTest {
    val result = runCatchingCancellable { withTimeout(100) { awaitCancellation() } }
    assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
  }

  @Test fun `el plazo de quien llama corta, no se vuelve falla`() = runTest {
    var went = false
    assertNull(withTimeoutOrNull(100) { runCatchingCancellable { awaitCancellation() }; went = true })
    assertFalse(went)
  }

  @Test fun `una cancelacion lanzada a mano tambien se relanza`() = runTest {
    val thrown = try { runCatchingCancellable { throw CancellationException("x") }; null } catch (e: CancellationException) { e }
    assertEquals("x", thrown?.message)
  }
}
