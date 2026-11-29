package com.example.context

import com.example.phone.InstinctLogClient
import com.example.phone.InstinctLogConfig
import org.json.JSONObject

/**
 * Sends one [ScreenForwardDraft] to the log's Apps Script: action «pantalla», one attempt, 30 s for the whole exchange.
 * It reuses [InstinctLogClient]: the Apps Script 302 is followed with a GET only to Google's hosts over HTTPS, at most
 * two hops, and the token never reaches a log.
 *
 * No outbox: neither the text nor the image is ever written to the phone's disk. This class takes no Context, File
 * or preferences on purpose. A failure leaves the draft in the panel, in memory, to retry by hand with the same id.
 * Blocking: call it off the main thread.
 */
class ScreenForwarder(private val client: InstinctLogClient = InstinctLogClient(timeoutSeconds = TIMEOUT_SECONDS, reportTimeouts = true)) {
  enum class Failure { NOT_CONFIGURED, TOKEN, NETWORK, TOO_LARGE, TIMEOUT, LOGIN, INVALID }

  sealed interface Result {
    /** The script confirmed [id], new or repeated; [imageId] is the Drive file, or null without an image. */
    data class Sent(val id: String, val imageId: String?) : Result
    data class Failed(val failure: Failure) : Result
  }

  fun send(url: String?, token: String?, draft: ScreenForwardDraft, body: String): Result {
    if (url == null || token == null || !InstinctLogConfig.validUrl(url) || !InstinctLogConfig.validToken(token))
      return Result.Failed(Failure.NOT_CONFIGURED)
    if (body.length > ScreenForward.MAX_BODY_CHARS) return Result.Failed(Failure.TOO_LARGE)
    return when (val raw = client.post(url, body)) {
      is InstinctLogClient.Raw.Body -> parse(raw.text, draft.id)
      is InstinctLogClient.Raw.Failed -> Result.Failed(when (raw.failure) {
        InstinctLogClient.Failure.TOKEN -> Failure.TOKEN
        InstinctLogClient.Failure.NETWORK -> Failure.NETWORK
        InstinctLogClient.Failure.TIMEOUT -> Failure.TIMEOUT
        InstinctLogClient.Failure.NOT_CONFIGURED -> Failure.NOT_CONFIGURED
        InstinctLogClient.Failure.LOGIN -> Failure.LOGIN
        // 413 from Google's front end is a body that was too large.
        InstinctLogClient.Failure.HTTP -> if (raw.code == 413) Failure.TOO_LARGE else Failure.INVALID
        InstinctLogClient.Failure.INVALID -> Failure.INVALID
      })
    }
  }

  companion object {
    const val TIMEOUT_SECONDS = 30L

    /** {ok:true, id, imagen:"<id>"|null}; {ok:false, error:"token"|"grande"}; anything else is invalid. */
    fun parse(text: String?, id: String): Result {
      val o = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Result.Failed(Failure.INVALID)
      if (!o.optBoolean("ok", false)) return Result.Failed(when (o.optString("error")) {
        "token" -> Failure.TOKEN
        "grande" -> Failure.TOO_LARGE
        else -> Failure.INVALID
      })
      if (o.optString("id") != id) return Result.Failed(Failure.INVALID)
      val image = if (o.isNull("imagen")) null else o.optString("imagen").takeIf { it.isNotBlank() }
      return Result.Sent(id, image)
    }
  }
}
