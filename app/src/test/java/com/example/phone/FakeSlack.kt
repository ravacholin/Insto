package com.example.phone

import java.io.File

/**
 * An in-memory Slack for the inbox's and the outbox's JVM tests (1.70.0): one conversation and its threads, with
 * Slack's pagination (history newest first, replies oldest first, both with `oldest`/`latest` exclusive), a page
 * size, scripted errors and a log of every request. No network, no Android.
 */
internal class FakeSlack(var pageSize: Int = 100) : SlackPort {
  val channel = ArrayList<SlackMessage>()
  val threads = HashMap<String, ArrayList<SlackMessage>>()
  val files = ArrayList<SlackApi.FileRef>()
  val calls = ArrayList<String>()
  /** Errors to return, in order, for the next calls of a method («history», «replies», «post», «files»…). */
  val errors = HashMap<String, ArrayDeque<SlackError>>()
  /** Runs after a post reached the conversation and before its answer: throwing simulates a dead process. */
  var afterPost: (() -> Unit)? = null
  /** When true, `history` and `replies` say «has more» on every page that is not the last (as with the 15 cap). */
  var restricted = false
  private var nextTs = 1_800_000_000L

  fun ts(seconds: Long) = "$seconds.000100"
  fun newTs(): String = ts(++nextTs)

  fun say(text: String, user: String = "U0DOT", at: String = newTs(), thread: String? = null, instoId: String? = null): SlackMessage {
    val message = SlackMessage(at, user, null, null, text, threadTs = thread, instoId = instoId)
    if (thread == null) channel += message
    else {
      threads.getOrPut(thread) { ArrayList() } += message
      val index = channel.indexOfFirst { it.ts == thread }
      if (index >= 0) channel[index] = channel[index].copy(latestReply = at, replyCount = threads[thread]!!.size)
    }
    return message
  }

  private fun error(method: String): SlackError? = errors[method]?.removeFirstOrNull()

  private fun after(ts: String, bound: String?) = bound == null || SlackText.compareTs(ts, bound) > 0
  private fun before(ts: String, bound: String?) = bound == null || SlackText.compareTs(ts, bound) < 0

  private fun page(all: List<SlackMessage>, cursor: String?): SlackApi.Page {
    val start = cursor?.toInt() ?: 0
    val slice = all.drop(start).take(pageSize)
    val more = start + slice.size < all.size
    return SlackApi.Page(slice, more, if (more) (start + slice.size).toString() else null)
  }

  override fun history(channel: String, oldest: String?, limit: Int, allMetadata: Boolean, cursor: String?, latest: String?): SlackApi.Result<SlackApi.Page> {
    calls += "history"
    error("history")?.let { return SlackApi.Result.Err(it) }
    val all = this.channel.filter { after(it.ts, oldest) && before(it.ts, latest) }
      .map { if (allMetadata) it else it.copy(instoId = null) }
      .sortedWith { a, b -> SlackText.compareTs(b.ts, a.ts) }
    return SlackApi.Result.Ok(page(all, cursor))
  }

  override fun replies(channel: String, threadTs: String, oldest: String?, cursor: String?): SlackApi.Result<SlackApi.Page> {
    calls += "replies:$threadTs"
    error("replies")?.let { return SlackApi.Result.Err(it) }
    val parent = this.channel.filter { it.ts == threadTs }
    val all = (parent + threads[threadTs].orEmpty()).filter { after(it.ts, oldest) }.sortedWith { a, b -> SlackText.compareTs(a.ts, b.ts) }
    return SlackApi.Result.Ok(page(all, cursor))
  }

  override fun post(channel: String, text: String, id: String, threadTs: String?): SlackApi.Result<String> {
    calls += "post:$channel"
    error("post")?.let { return SlackApi.Result.Err(it) }
    val message = say(text, user = "U0ME", thread = threadTs, instoId = id)
    afterPost?.invoke()
    return SlackApi.Result.Ok(message.ts)
  }

  override fun uploadUrl(name: String, length: Long): SlackApi.Result<SlackApi.Upload> {
    calls += "uploadUrl"
    error("uploadUrl")?.let { return SlackApi.Result.Err(it) }
    return SlackApi.Result.Ok(SlackApi.Upload("https://upload.invalid/$name", "F$name"))
  }

  /** What was uploaded, by its name in Slack (1.88.0). */
  val bodies = HashMap<String, String>()
  /** Runs while the bytes of a file go up: blocking there holds an upload in flight (1.88.0). */
  var duringUpload: (() -> Unit)? = null

  override fun uploadBytes(url: String, file: File, mimeType: String): SlackError? {
    calls += "uploadBytes"
    bodies[url.substringAfterLast('/')] = file.readText()
    duringUpload?.invoke()
    return error("uploadBytes")
  }

  /** Uploaded files' names with their comment, in order (1.76.0). */
  val comments = ArrayList<Pair<String, String?>>()
  /** When false, Slack has not shared the file yet when it answers: no ts (1.76.0). */
  var shareTs = true

  override fun completeUpload(files: List<SlackApi.FileRef>, channel: String, comment: String?, threadTs: String?): SlackApi.Result<String?> {
    calls += "completeUpload:$channel"
    error("completeUpload")?.let { return SlackApi.Result.Err(it) }
    this.files += files.map { SlackApi.FileRef(it.id, it.id.removePrefix("F")) }
    comments += files.first().id.removePrefix("F") to comment
    val ts = newTs()
    afterPost?.invoke()
    return SlackApi.Result.Ok(ts.takeIf { shareTs })
  }

  override fun files(channel: String, user: String?, fromMillis: Long, page: Int): SlackApi.Result<SlackApi.FilePage> {
    calls += "files"
    error("files")?.let { return SlackApi.Result.Err(it) }
    val slice = files.drop((page - 1) * pageSize).take(pageSize)
    return SlackApi.Result.Ok(SlackApi.FilePage(slice, page * pageSize < files.size))
  }

  fun count(prefix: String) = calls.count { it.startsWith(prefix) }
}
