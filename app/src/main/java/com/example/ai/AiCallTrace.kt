package com.example.ai

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * What the AI clients actually sent during one traced operation (docs/MODELOS-IA.md, «Diagnóstico»): every HTTP request
 * with its model, its outcome, its latency and the tokens the provider reported. [com.example.phone.GeminiTransport]
 * records it, so it counts exactly the requests that left the phone; nothing records outside a trace and no trace is
 * ever persisted. The connection test, the Centro de salud, Modelos de IA, the Lab and the shadow evaluation read it the
 * same way ([AiProbe]), instead of each guessing from process-wide counters.
 *
 * Never holds a key, a request or a provider body: only model ids, counts and failure classes.
 */
class AiCallTrace : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<AiCallTrace> {
    suspend fun current(): AiCallTrace? = currentCoroutineContext()[Key]

    /** Runs [block] with a fresh trace and returns both: the trace is complete even when [block] throws. */
    suspend fun <T> traced(block: suspend () -> T): Pair<Result<T>, AiCallTrace> {
      val trace = AiCallTrace()
      val result = try {
        Result.success(withContext(trace) { block() })
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        Result.failure(error)
      }
      return result to trace
    }

    /**
     * The tokens a provider reported in [body], read only for a traced call: Decisions' `usage.total_input_tokens`
     * (its output is always 0), generateContent's `usageMetadata` and Groq's `usage`. Null when the body says none.
     */
    internal fun tokens(body: String): Tokens? = runCatching {
      val json = JSONObject(body)
      json.optJSONObject("usageMetadata")?.let { usage ->
        return@runCatching Tokens(usage.optInt("promptTokenCount"),
          usage.optInt("candidatesTokenCount") + usage.optInt("thoughtsTokenCount"))
      }
      val usage = json.optJSONObject("usage") ?: return@runCatching null
      when {
        usage.has("total_input_tokens") -> Tokens(usage.optInt("total_input_tokens"), usage.optInt("total_output_tokens"))
        usage.has("prompt_tokens") -> Tokens(usage.optInt("prompt_tokens"), usage.optInt("completion_tokens"))
        else -> null
      }
    }.getOrNull()
  }

  data class Tokens(val input: Int, val output: Int) {
    val total: Int get() = input + output
  }

  /** One HTTP request. [failure] null: the provider answered (whatever the answer then said). */
  data class Attempt(
    val provider: AiProvider,
    val model: String,
    val millis: Long,
    val failure: AiFailure? = null,
    val tokens: Tokens? = null,
  )

  private val attempts = CopyOnWriteArrayList<Attempt>()
  private val notes = CopyOnWriteArrayList<String>()

  internal fun record(attempt: Attempt) { attempts += attempt }

  /** A step a client skipped without a request (a model still recovering): why the next one was asked. */
  internal fun note(text: String) { notes += text }

  fun attempts(): List<Attempt> = attempts.toList()
  fun notes(): List<String> = notes.toList()

  /** HTTP requests that actually left the phone. */
  val httpCalls: Int get() = attempts.size

  /** The models asked, in order (a model asked twice appears twice). */
  val requested: List<String> get() = attempts.map { it.model }

  /** The last model whose request was answered. */
  val answered: Attempt? get() = attempts.lastOrNull { it.failure == null }

  /** Tokens of every answered request that reported them. */
  val tokens: Int get() = attempts.sumOf { it.tokens?.total ?: 0 }
}
