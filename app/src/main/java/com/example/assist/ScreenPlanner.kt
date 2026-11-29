package com.example.assist

import com.example.context.ScreenAnswerPrompt
import com.example.phone.ProviderHttp
import com.example.phone.readBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor

/**
 * «Hacé que…»: asks the vision model for ONE next step over the marks on screen. The same provider and transport as
 * the images of the third phase (Gemini generateContent, [ScreenAnswerPrompt.VISION_MODEL], the saved Gemini key):
 * Groq has no stable vision model. No redirects, no retry, 64 KiB answer at most, a whole-call deadline. The JSON and
 * the base64 are built on [Dispatchers.IO]. Nothing of the goal, the labels, the image or the answer is logged.
 *
 * The answer is never trusted: [ScreenPlan.parseResponse] validates it against the closed schema and the marks.
 */
class ScreenPlanner(
  private val key: () -> String?,
  private val transport: Interceptor? = null,
  private val timeoutMillis: Long = 20_000L,
  private val base64: (ByteArray) -> String = { java.util.Base64.getEncoder().encodeToString(it) },
) {
  class Failure(val kind: Kind) : Exception(kind.name)
  enum class Kind { MISSING_KEY, AUTH, QUOTA, TIMEOUT, NETWORK, SERVER }

  suspend fun next(goal: String, marks: List<Mark>, history: List<ScreenPlan.Done>, appLabel: String, jpeg: ByteArray?): ScreenPlan.Parsed =
    withContext(Dispatchers.IO) {
      val token = key()?.trim()?.takeIf { it.isNotEmpty() } ?: throw Failure(Kind.MISSING_KEY)
      val body = ScreenPlan.requestBody(goal, marks, history, appLabel, jpeg?.let(base64)).toByteArray(Charsets.UTF_8)
      val result = try {
        withTimeoutOrNull(timeoutMillis) {
          ProviderHttp.post(ScreenAnswerPrompt.visionUrl(), mapOf("x-goog-api-key" to token), "application/json", body.size.toLong(),
            ProviderHttp.Limits.json(timeoutMillis), transport, write = { it.write(body) }) { code, input ->
            ProviderHttp.classifyStatus(code)?.let { throw Failure(kindOf(it)) }
            val bytes = input().use { it.readBounded(64 * 1024) { ProviderHttp.ResponseTooLarge() } }
            ScreenPlan.parseResponse(bytes.toString(Charsets.UTF_8), marks)
          }
        }
      } catch (error: Failure) {
        throw error
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        val kind = ProviderHttp.classify(error)
        if (kind == ProviderHttp.FailureKind.INVALID_RESPONSE || kind == ProviderHttp.FailureKind.TOO_LARGE) return@withContext ScreenPlan.Parsed.Invalid("respuesta")
        throw Failure(kindOf(kind))
      }
      result ?: throw Failure(Kind.TIMEOUT)
    }

  private fun kindOf(kind: ProviderHttp.FailureKind): Kind = when (kind) {
    ProviderHttp.FailureKind.AUTH -> Kind.AUTH
    ProviderHttp.FailureKind.QUOTA -> Kind.QUOTA
    ProviderHttp.FailureKind.TIMEOUT -> Kind.TIMEOUT
    ProviderHttp.FailureKind.NETWORK -> Kind.NETWORK
    else -> Kind.SERVER
  }
}
