package com.example.phone

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.67.0: the agent (the Dot) is reached through Slack's Web API with a user token (`xoxp-`). This file holds the pure
 * text rules ([SlackText]), the errors as the person reads them ([SlackErrors]) and the HTTP client ([SlackApi]).
 * Nothing here logs: never the token, the text of a message nor the bytes of a file. See docs/DOT-SLACK.md.
 */
object SlackText {
  /** Slack's limit is 4000 characters per message; a little margin for the escaped entities. */
  const val MAX_CHARS = 3_900

  /** Slack's control characters, in this order: `&` first so an escaped entity is never escaped twice. */
  fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

  fun unescape(text: String): String = text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

  private val labeledLink = Regex("<([^<>|\\s]+)\\|([^<>]*)>")
  private val bareLink = Regex("<([^<>|\\s]+)>")
  private val fence = Regex("^`{3,}[A-Za-z0-9_-]*$")

  /**
   * A message of the agent as Insto reads it, before [InstinctProposalProtocol.orders]: lines that only open or close
   * a code fence go, backticks that wrap a whole line go, `<url|texto>` becomes «texto» and `<url>` the url; last,
   * the entities are undone. Nothing else changes: an order is read exactly as written.
   */
  fun plain(text: String): String = text.lineSequence().mapNotNull { raw ->
    val line = raw.trim()
    if (fence.matches(line)) return@mapNotNull null
    var clean = line.removePrefix("```").removeSuffix("```")
    if (clean.length >= 2 && clean.startsWith("`") && clean.endsWith("`")) clean = clean.substring(1, clean.length - 1)
    clean = labeledLink.replace(clean) { it.groupValues[2] }
    clean = bareLink.replace(clean) { it.groupValues[1] }
    unescape(clean)
  }.joinToString("\n")

  /** The orders of a Slack message, with the same protocol as always. */
  fun orders(text: String): List<String> = InstinctProposalProtocol.orders(plain(text))

  /**
   * [text] in parts of at most [max] characters, cut between lines; a single longer line is cut where it must. The
   * parts keep their order and, joined with a line break, give back the text.
   */
  fun chunks(text: String, max: Int = MAX_CHARS): List<String> {
    require(max > 0)
    if (text.length <= max) return listOf(text)
    val parts = ArrayList<String>()
    val current = StringBuilder()
    fun flush() { if (current.isNotEmpty()) { parts += current.toString(); current.setLength(0) } }
    for (line in text.split("\n")) {
      var rest = line
      while (rest.length > max) {
        flush()
        parts += rest.substring(0, max)
        rest = rest.substring(max)
      }
      val extra = if (current.isEmpty()) rest.length else rest.length + 1
      if (current.length + extra > max) flush()
      if (current.isNotEmpty()) current.append('\n')
      current.append(rest)
    }
    flush()
    return parts
  }

  /** Slack's `ts` («1712345678.000200») in milliseconds; null when it is not one. */
  fun millis(ts: String?): Long? {
    val value = ts?.trim()?.takeIf { it.matches(Regex("\\d{1,12}(\\.\\d{1,6})?")) } ?: return null
    val seconds = value.substringBefore('.').toLong()
    val micros = value.substringAfter('.', "0").padEnd(6, '0').take(6).toLong()
    return seconds * 1000 + micros / 1000
  }

  /** Orders two `ts` by their seconds and microseconds; an invalid one sorts first. */
  fun compareTs(a: String, b: String): Int {
    fun key(ts: String): Pair<Long, Long> {
      if (millis(ts) == null) return -1L to -1L
      return ts.substringBefore('.').toLong() to ts.substringAfter('.', "0").padEnd(6, '0').take(6).toLong()
    }
    val x = key(a); val y = key(b)
    return compareValuesBy(x, y, { it.first }, { it.second })
  }

  /** Milliseconds as a Slack `ts` bound, for `oldest` and `ts_from`. */
  fun ts(millis: Long): String = "%d.%06d".format(java.util.Locale.ROOT, millis / 1000, (millis % 1000) * 1000)
}

/** One error of the Web API (`ok:false`, an HTTP status or the network), as Insto acts on it. */
data class SlackError(
  val code: String,
  /** `missing_scope`: the scope the token lacks, as Slack names it. */
  val needed: String? = null,
  /** `429`: how long Slack asked to wait, in seconds. */
  val retryAfterSeconds: Long? = null,
  /** The request may have reached Slack: a timeout after sending, or a 5xx. Never repeated without checking. */
  val uncertain: Boolean = false,
) {
  /** Worth trying again later on its own; a token, scope or channel problem waits for the person. */
  val transient: Boolean get() = code in TRANSIENT || uncertain

  companion object {
    const val NETWORK = "sin_red"
    const val TIMEOUT = "timeout"
    const val SERVER = "servidor"
    const val RATE_LIMITED = "ratelimited"
    const val INVALID = "respuesta_invalida"
    const val NOT_CONFIGURED = "sin_configurar"
    /** The journal could not record an order read from Slack: nothing ran and the inbox reads it again. */
    const val JOURNAL = "diario_no_guardado"
    /** 1.70.0: a queued send whose workspace, conversation or agent is no longer the configured one. */
    const val DESTINATION_CHANGED = "destino_cambiado"
    /** 1.70.0: a doubtful send could not be searched to the end: it is not sent again until it can. */
    const val SEARCH_INCOMPLETE = "busqueda_incompleta"
    /** 1.88.0: the file with a long comment could not be written on the phone; nothing was sent. */
    const val COMMENT_NOT_WRITTEN = "comentario_no_guardado"
    private val TRANSIENT = setOf(NETWORK, TIMEOUT, SERVER, RATE_LIMITED, INVALID, SEARCH_INCOMPLETE, COMMENT_NOT_WRITTEN, "internal_error", "fatal_error",
      "service_unavailable", "request_timeout")
  }
}

object SlackErrors {
  /** The error in Spanish, with what fixes it. Never the token nor any content. */
  fun describe(error: SlackError): String = when (error.code) {
    "invalid_auth", "not_authed" -> "Slack rechazó el token. Copiá de nuevo el User OAuth Token (empieza con xoxp-)."
    "token_revoked", "token_expired", "account_inactive" ->
      "El token de Slack ya no vale (se revocó o la app se desinstaló). Reinstalá la app de Insto en Slack y pegá el token nuevo."
    "missing_scope" -> "Al token le falta el permiso «${error.needed ?: "?"}». Agregalo en la app de Slack, reinstalala y pegá el token nuevo."
    "channel_not_found" -> "No se encontró el chat o el canal con el agente. Revisá «Dónde le escribe Insto» o tocá «Probar conexión»."
    "not_in_channel" -> "Tu usuario no está en ese chat o canal. Sumate al canal o tocá «Probar conexión» para abrir el mensaje directo otra vez."
    "user_not_found" -> "Slack no encontró a ese usuario. Elegí el agente de nuevo."
    "cannot_dm_bot" -> "Slack no deja abrir un mensaje directo con ese bot."
    SlackError.RATE_LIMITED -> "Slack pidió esperar" + (error.retryAfterSeconds?.let { " $it s" } ?: "") + " antes de volver a intentar."
    SlackError.NETWORK -> "Sin Internet: no se pudo llegar a Slack."
    SlackError.TIMEOUT -> "Slack no respondió a tiempo."
    SlackError.SERVER -> "Slack respondió con un error de servidor; se reintenta."
    SlackError.INVALID -> "Slack respondió algo que Insto no entiende."
    SlackError.NOT_CONFIGURED -> "Falta configurar Slack en Ajustes → Agente."
    SlackError.JOURNAL -> InstinctProposalIntake.JOURNAL_FAILED
    SlackError.SEARCH_INCOMPLETE -> "No se pudo comprobar en Slack si ya había llegado; no se manda de nuevo hasta saberlo."
    SlackError.DESTINATION_CHANGED -> "Cambió el agente, el espacio de trabajo o el canal desde que se guardó: no se manda a otro destino."
    SlackError.COMMENT_NOT_WRITTEN -> "No se pudo preparar el texto del envío en el teléfono; se reintenta."
    "msg_too_long" -> "El mensaje es demasiado largo para Slack."
    "file_upload_failed", "upload_failed" -> "No se pudo subir el archivo a Slack."
    else -> "Slack respondió «${error.code}»."
  }
}

/** A message read from a conversation: only what the inbox decides with. [text] is never logged. */
data class SlackMessage(
  val ts: String,
  val user: String?,
  val botId: String?,
  val subtype: String?,
  val text: String,
  val edited: Boolean = false,
  val threadTs: String? = null,
  val latestReply: String? = null,
  val replyCount: Int = 0,
  /** `metadata.event_payload.id` when Insto sent it. */
  val instoId: String? = null,
) {
  companion object {
    fun from(o: JSONObject): SlackMessage? {
      val ts = o.optString("ts").takeIf { it.isNotEmpty() } ?: return null
      val payload = o.optJSONObject("metadata")?.takeIf { it.optString("event_type") == SlackApi.EVENT_TYPE }
        ?.optJSONObject("event_payload")
      return SlackMessage(ts, o.optString("user").takeIf { it.isNotEmpty() }, o.optString("bot_id").takeIf { it.isNotEmpty() },
        o.optString("subtype").takeIf { it.isNotEmpty() }, o.optString("text"), o.has("edited"),
        o.optString("thread_ts").takeIf { it.isNotEmpty() }, o.optString("latest_reply").takeIf { it.isNotEmpty() },
        o.optInt("reply_count"), payload?.optString("id")?.takeIf { it.isNotEmpty() })
    }
  }
}

/**
 * What the inbox and the outbox ask Slack (1.70.0): [SlackApi] is the real one; JVM tests give a fake, so the
 * pagination, the doubtful sends and the rate limits are tested without Android nor network.
 */
interface SlackPort {
  fun post(channel: String, text: String, id: String, threadTs: String? = null): SlackApi.Result<String>
  fun history(channel: String, oldest: String?, limit: Int = 100, allMetadata: Boolean = false, cursor: String? = null,
    latest: String? = null): SlackApi.Result<SlackApi.Page>
  fun replies(channel: String, threadTs: String, oldest: String?, cursor: String? = null): SlackApi.Result<SlackApi.Page>
  fun uploadUrl(name: String, length: Long): SlackApi.Result<SlackApi.Upload>
  fun uploadBytes(url: String, file: File, mimeType: String): SlackError?
  /** 1.76.0: the `ts` of the message that shares the file, when Slack already gives it (null otherwise). */
  /** 1.88.0: every file of [files] (its id and its title) in one message with [comment]. */
  fun completeUpload(files: List<SlackApi.FileRef>, channel: String, comment: String?, threadTs: String?): SlackApi.Result<String?>
  fun files(channel: String, user: String?, fromMillis: Long, page: Int = 1): SlackApi.Result<SlackApi.FilePage>
}

/**
 * Slack's Web API with one user token. Blocking: call it off the main thread. Every POST is sent at most once by
 * OkHttp (no connection retry): whether to try again is decided by the caller, after checking ([SlackError.uncertain]).
 */
class SlackApi(
  private val token: () -> String?,
  base: OkHttpClient = ProviderHttp.sharedBase(),
  private val apiBase: String = "https://slack.com/api/",
) : SlackPort {
  sealed interface Result<out T> {
    data class Ok<T>(val value: T) : Result<T>
    data class Err(val error: SlackError) : Result<Nothing>
  }

  data class Identity(val teamId: String, val userId: String)
  data class Person(val id: String, val name: String, val botId: String?)
  data class Page(val messages: List<SlackMessage>, val hasMore: Boolean, val cursor: String?)
  data class Upload(val url: String, val fileId: String)
  data class FileRef(val id: String, val name: String)
  /** One page of `files.list`; [more] when Slack says there are later pages. */
  data class FilePage(val files: List<FileRef>, val more: Boolean)

  private val http = base.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .connectTimeout(10, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
    .callTimeout(30, TimeUnit.SECONDS).build()
  private val uploadHttp = http.newBuilder().writeTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
    .callTimeout(90, TimeUnit.SECONDS).build()

  fun authTest(): Result<Identity> = call("auth.test", post = true) {
    Identity(it.getString("team_id"), it.getString("user_id"))
  }

  /** Bots of the workspace that are not deleted, without Slackbot: the agent is chosen among them. */
  fun bots(): Result<List<Person>> {
    val people = ArrayList<Person>()
    var cursor: String? = null
    repeat(MAX_PAGES) {
      val page = call("users.list", query = mapOf("limit" to "200", "cursor" to cursor)) { o ->
        val members = o.optJSONArray("members") ?: JSONArray()
        (0 until members.length()).map { members.getJSONObject(it) } to
          o.optJSONObject("response_metadata")?.optString("next_cursor")?.takeIf { it.isNotEmpty() }
      }
      when (page) {
        is Result.Err -> return page
        is Result.Ok -> {
          page.value.first.filter { it.optBoolean("is_bot") && !it.optBoolean("deleted") && it.optString("id") != "USLACKBOT" }
            .forEach { people += person(it) }
          cursor = page.value.second ?: return Result.Ok(people)
        }
      }
    }
    return Result.Ok(people)
  }

  fun userInfo(user: String): Result<Person> = call("users.info", query = mapOf("user" to user)) { person(it.getJSONObject("user")) }

  fun openDm(user: String): Result<String> = call("conversations.open", post = true, form = mapOf("users" to user)) {
    it.getJSONObject("channel").getString("id")
  }

  /** The channel's name (conversations.info, groups:read for a private one), without «#». */
  fun channelName(channel: String): Result<String> = call("conversations.info", query = mapOf("channel" to channel)) {
    it.getJSONObject("channel").optString("name")
  }

  /**
   * `chat.postMessage` of [text] (already escaped), without unfurls, with Insto's [id] in the metadata so a doubtful
   * send can be found later. Returns the message's `ts`.
   */
  override fun post(channel: String, text: String, id: String, threadTs: String?): Result<String> {
    val body = JSONObject().put("channel", channel).put("text", text).put("unfurl_links", false).put("unfurl_media", false)
      .put("metadata", JSONObject().put("event_type", EVENT_TYPE).put("event_payload", JSONObject().put("id", id)))
      .apply { threadTs?.let { put("thread_ts", it) } }
    return call("chat.postMessage", json = body) { it.getString("ts") }
  }

  /** Newest first. [latest], exclusive like [oldest], bounds a gap left by an earlier incomplete read. */
  override fun history(channel: String, oldest: String?, limit: Int, allMetadata: Boolean, cursor: String?, latest: String?): Result<Page> =
    call("conversations.history", query = mapOf("channel" to channel, "oldest" to oldest, "latest" to latest,
      "limit" to limit.toString(), "include_all_metadata" to "true".takeIf { allMetadata }, "cursor" to cursor,
      "inclusive" to "false"), parse = ::page)

  /** Oldest first (the parent, when it is newer than [oldest], comes too). */
  override fun replies(channel: String, threadTs: String, oldest: String?, cursor: String?): Result<Page> =
    call("conversations.replies", query = mapOf("channel" to channel, "ts" to threadTs, "oldest" to oldest, "limit" to "100",
      "inclusive" to "false", "include_all_metadata" to "true", "cursor" to cursor), parse = ::page)

  override fun uploadUrl(name: String, length: Long): Result<Upload> =
    call("files.getUploadURLExternal", post = true, form = mapOf("filename" to name, "length" to length.toString())) {
      Upload(it.getString("upload_url"), it.getString("file_id"))
    }

  /** The bytes of [file] to the URL Slack gave: the only request without the token. */
  override fun uploadBytes(url: String, file: File, mimeType: String): SlackError? {
    val request = Request.Builder().url(url).post(file.asRequestBody(mimeType.toMediaType())).build()
    return try {
      uploadHttp.newCall(request).execute().use { response ->
        if (response.isSuccessful) null else SlackError(if (response.code >= 500) SlackError.SERVER else "upload_failed")
      }
    } catch (error: IOException) { network(error, sent = false) }
  }

  override fun completeUpload(files: List<FileRef>, channel: String, comment: String?, threadTs: String?): Result<String?> {
    val body = JSONObject().put("files", JSONArray(files.map { JSONObject().put("id", it.id).put("title", it.name) }))
      .put("channel_id", channel).apply { comment?.let { put("initial_comment", it) }; threadTs?.let { put("thread_ts", it) } }
    return call("files.completeUploadExternal", json = body) { shareTs(it, channel) }
  }

  /** `files[0].shares.{public,private}[channel][0].ts`: Slack fills it in when the share is already done. */
  private fun shareTs(o: JSONObject, channel: String): String? {
    val shares = o.optJSONArray("files")?.optJSONObject(0)?.optJSONObject("shares") ?: return null
    return listOf("public", "private").firstNotNullOfOrNull { kind ->
      shares.optJSONObject(kind)?.optJSONArray(channel)?.optJSONObject(0)?.optString("ts")?.takeIf { SlackText.millis(it) != null }
    }
  }

  /** Files of [user] in [channel] since [fromMillis]: to find a doubtful upload by its unique name. */
  override fun files(channel: String, user: String?, fromMillis: Long, page: Int): Result<FilePage> =
    call("files.list", query = mapOf("channel" to channel, "user" to user, "ts_from" to (fromMillis / 1000).toString(), "count" to "100",
      "page" to page.toString())) { o ->
      val files = o.optJSONArray("files") ?: JSONArray()
      val paging = o.optJSONObject("paging")
      FilePage((0 until files.length()).map { files.getJSONObject(it) }.map { FileRef(it.optString("id"), it.optString("name")) },
        paging != null && paging.optInt("page", 1) < paging.optInt("pages", 1))
    }

  private fun person(o: JSONObject): Person {
    val profile = o.optJSONObject("profile")
    val name = listOf(profile?.optString("display_name"), profile?.optString("real_name"), o.optString("real_name"), o.optString("name"))
      .firstOrNull { !it.isNullOrBlank() }.orEmpty()
    return Person(o.getString("id"), name, profile?.optString("bot_id")?.takeIf { it.isNotEmpty() })
  }

  private fun page(o: JSONObject): Page {
    val messages = o.optJSONArray("messages") ?: JSONArray()
    val next = o.optJSONObject("response_metadata")?.optString("next_cursor")?.takeIf { it.isNotEmpty() }
    return Page((0 until messages.length()).mapNotNull { SlackMessage.from(messages.getJSONObject(it)) }, o.optBoolean("has_more"), next)
  }

  private fun <T> call(method: String, query: Map<String, String?> = emptyMap(), form: Map<String, String> = emptyMap(),
    json: JSONObject? = null, post: Boolean = json != null || form.isNotEmpty(), parse: (JSONObject) -> T): Result<T> {
    val secret = token()?.takeIf { it.isNotBlank() } ?: return Result.Err(SlackError(SlackError.NOT_CONFIGURED))
    val url = (apiBase + method).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v) } }.build()
    val body: RequestBody? = when {
      json != null -> json.toString().toRequestBody(JSON)
      post -> FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
      else -> null
    }
    val request = Request.Builder().url(url).header("Authorization", "Bearer $secret")
      .apply { if (body != null) post(body) else get() }.build()
    // A read is never uncertain: only a POST may have changed something.
    val writes = body != null
    return try {
      http.newCall(request).execute().use { response ->
        if (response.code == 429) {
          val wait = response.header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(1, 3_600) ?: 30
          return Result.Err(SlackError(SlackError.RATE_LIMITED, retryAfterSeconds = wait))
        }
        if (response.code >= 500) return Result.Err(SlackError(SlackError.SERVER, uncertain = writes))
        val text = response.body?.string()?.takeIf { it.length <= MAX_BODY } ?: return Result.Err(SlackError(SlackError.INVALID, uncertain = writes))
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return Result.Err(SlackError(SlackError.INVALID, uncertain = writes))
        if (!o.optBoolean("ok")) {
          val code = o.optString("error").ifEmpty { "error" }
          return Result.Err(SlackError(code, needed = o.optString("needed").takeIf { it.isNotEmpty() },
            uncertain = writes && code in UNCERTAIN_CODES))
        }
        runCatching { Result.Ok(parse(o)) }.getOrElse { Result.Err(SlackError(SlackError.INVALID, uncertain = writes)) }
      }
    } catch (error: IOException) {
      Result.Err(network(error, sent = writes))
    }
  }

  /** A failure to connect never reached Slack; a timeout or a cut after connecting may have, for a POST. */
  private fun network(error: IOException, sent: Boolean): SlackError = when (error) {
    is UnknownHostException, is ConnectException, is NoRouteToHostException, is SSLException -> SlackError(SlackError.NETWORK)
    is InterruptedIOException -> SlackError(SlackError.TIMEOUT, uncertain = sent)
    else -> SlackError(SlackError.NETWORK, uncertain = sent)
  }

  companion object {
    const val EVENT_TYPE = "insto_envio"
    private const val MAX_PAGES = 10
    private const val MAX_BODY = 4_000_000
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val UNCERTAIN_CODES = setOf("internal_error", "fatal_error", "service_unavailable", "request_timeout")
  }
}
