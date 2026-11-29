package com.example.context

import com.example.phone.ProviderHttp
import com.example.phone.readBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor

/**
 * Answers a request about the screen with Groq chat completions, using the Groq key the person already saved for
 * transcription. One POST through [ProviderHttp]: no redirects, no automatic retry, a 64 KiB answer at most and a
 * whole-call deadline of [timeoutMillis]. Nothing of the screen, the request or the answer is logged; failures
 * carry only their [Failure.Kind].
 */
class ScreenAnswerClient(
  private val key: () -> String?,
  /** Test seam replacing the network; production uses the shared transport. */
  private val transport: Interceptor? = null,
  private val timeoutMillis: Long = TIMEOUT_MILLIS,
) {
  class Failure(val kind: Kind) : Exception(kind.name)

  enum class Kind { MISSING_KEY, AUTH, QUOTA, TIMEOUT, NETWORK, SERVER, INVALID }

  /**
   * The answer for [instruction] about [screen], with up to three previous [history] turns about it. Runs on
   * [Dispatchers.IO] (the key read and the deadline included); cancelling the caller cancels the call.
   */
  suspend fun answer(screen: ScreenContext, history: List<ScreenAnswerPrompt.Turn>, instruction: String): ScreenAnswerPrompt.Answer =
    withContext(Dispatchers.IO) {
      val token = key()?.trim()?.takeIf { it.isNotEmpty() } ?: throw Failure(Kind.MISSING_KEY)
      val body = ScreenAnswerPrompt.requestBody(screen, history, instruction).toByteArray(Charsets.UTF_8)
      val answer = try {
        withTimeoutOrNull(timeoutMillis) {
          ProviderHttp.post(URL, mapOf("Authorization" to "Bearer $token"), "application/json", body.size.toLong(),
            ProviderHttp.Limits.json(timeoutMillis), transport, write = { it.write(body) }) { code, input ->
            ProviderHttp.classifyStatus(code)?.let { throw Failure(kindOf(it)) }
            val bytes = input().use { it.readBounded(MAX_RESPONSE_BYTES) { ProviderHttp.ResponseTooLarge() } }
            ScreenAnswerPrompt.parse(bytes.toString(Charsets.UTF_8))
          }
        }
      } catch (error: Failure) {
        throw error
      } catch (error: CancellationException) {
        throw error
      } catch (error: ScreenAnswerPrompt.InvalidAnswer) {
        throw Failure(Kind.INVALID)
      } catch (error: Exception) {
        throw Failure(kindOf(ProviderHttp.classify(error)))
      }
      answer ?: throw Failure(Kind.TIMEOUT)
    }

  companion object {
    const val URL = "https://api.groq.com/openai/v1/chat/completions"
    const val TIMEOUT_MILLIS = 20_000L
    const val MAX_RESPONSE_BYTES = 64 * 1024

    internal fun kindOf(kind: ProviderHttp.FailureKind): Kind = when (kind) {
      ProviderHttp.FailureKind.AUTH -> Kind.AUTH
      ProviderHttp.FailureKind.QUOTA -> Kind.QUOTA
      ProviderHttp.FailureKind.TIMEOUT -> Kind.TIMEOUT
      ProviderHttp.FailureKind.NETWORK -> Kind.NETWORK
      ProviderHttp.FailureKind.SERVER, ProviderHttp.FailureKind.UNAVAILABLE -> Kind.SERVER
      else -> Kind.INVALID
    }
  }
}
