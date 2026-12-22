package com.example.phone

import java.io.File

/**
 * One attempt of an outbox item, pure apart from [SlackPort] and [Store] (1.70.0): JVM tests drive it with a fake
 * Slack and an in-memory store, including a process that dies between the request and its answer.
 *
 * - The item is sent to the conversation it was queued for ([DotOutboxPolicy.destination]) or not at all.
 * - Before each request it is marked doubtful ([DotOutboxPolicy.sending]) and saved: if the process dies before
 *   Slack answers, the next attempt searches Slack first and never posts the same part twice.
 * - A search that could not read everything ([DotOutboxSearch]) is not «not found»: the item waits and is searched
 *   again, rather than risk a duplicate.
 */
object DotOutboxSender {
  /** The outbox's file, or a map in tests: applies [change] to the item [id] and returns it as saved (null: gone). */
  fun interface Store { fun update(id: String, change: (DotOutboxItem) -> DotOutboxItem): DotOutboxItem? }

  /** [status] hears each request's outcome: null for ok, the error otherwise. */
  fun attempt(slack: SlackPort, config: DotSlackConfig?, store: Store, start: DotOutboxItem, clock: () -> Long,
    status: (SlackError?) -> Unit = {}): DotOutboxItem {
    config ?: return store.update(start.id) { DotOutboxPolicy.failed(it, SlackError(SlackError.NOT_CONFIGURED), clock()) } ?: start
    val channel = DotOutboxPolicy.destination(start, config)
      ?: return store.update(start.id) { it.copy(error = SlackError.DESTINATION_CHANGED) } ?: start
    var item = start
    while (item.state == DotOutboxItem.State.PENDING) {
      if (item.uncertain) {
        // Before anything is sent again: was it already?
        val found = DotOutboxSearch.find(slack, channel, config.myUserId, item)
          ?: return store.update(item.id) { DotOutboxPolicy.failed(it, SlackError(SlackError.SEARCH_INCOMPLETE), clock()) } ?: item
        item = store.update(item.id) { DotOutboxPolicy.afterCheck(it, found.first, found.second) } ?: return item
        continue
      }
      // Written before the request: a failure to save it means nothing is sent.
      item = store.update(item.id) { if (it.state == DotOutboxItem.State.PENDING) DotOutboxPolicy.sending(it) else it } ?: return item
      if (item.state != DotOutboxItem.State.PENDING) return item
      val result = if (item.file != null) upload(slack, channel, item) else postPart(slack, channel, item)
      item = when (result) {
        is DotOutboxPolicy.Result.Sent -> store.update(item.id) { DotOutboxPolicy.partSent(it, result.ts) }
        is DotOutboxPolicy.Result.Failed -> store.update(item.id) { DotOutboxPolicy.sendFailed(it, result.error, clock()) }
      } ?: return item
      status((result as? DotOutboxPolicy.Result.Failed)?.error)
      if (result is DotOutboxPolicy.Result.Failed) return item
    }
    return item
  }

  private fun postPart(slack: SlackPort, channel: String, item: DotOutboxItem): DotOutboxPolicy.Result {
    // 1.76.0: one message per send (DotOutboxUnit); only items queued before it go on in parts.
    val parts = DotOutboxPolicy.messages(item)
    val part = parts.getOrNull(item.sentParts) ?: return DotOutboxPolicy.Result.Sent(item.ts.orEmpty())
    return when (val sent = slack.post(channel, part, item.partId(item.sentParts), item.threadTs)) {
      is SlackApi.Result.Ok -> DotOutboxPolicy.Result.Sent(sent.value)
      is SlackApi.Result.Err -> DotOutboxPolicy.Result.Failed(sent.error)
    }
  }

  private fun upload(slack: SlackPort, channel: String, item: DotOutboxItem): DotOutboxPolicy.Result {
    val source = item.file?.let(::File)?.takeIf { it.isFile } ?: return DotOutboxPolicy.Result.Failed(SlackError("archivo_perdido"))
    val title = item.fileName ?: item.uploadName
    val main = when (val put = put(slack, item.uploadName, source, item.mimeType ?: "application/octet-stream")) {
      is SlackApi.Result.Ok -> SlackApi.FileRef(put.value, title)
      is SlackApi.Result.Err -> return DotOutboxPolicy.Result.Failed(put.error)
    }
    val text = item.text
    // 1.88.0: a comment past one message's limit was cut. Now it goes whole, as a second file of the same message: one
    // completion shares both, so the agent gets one request and finding the first file means the text arrived too.
    val completion = if (text != null && DotOutboxUnit.commentAsFile(text)) {
      val name = DotOutboxUnit.commentName(item)
      val body = DotOutboxUnit.commentFile(source)
      val put = try {
        body.writeText(text)
        put(slack, "insto-${item.id.take(8)}-$name", body, "text/plain")
      } catch (error: java.io.IOException) {
        SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
        SlackApi.Result.Err(SlackError(SlackError.COMMENT_NOT_WRITTEN))
      } finally { body.delete() }
      when (put) {
        is SlackApi.Result.Ok -> slack.completeUpload(listOf(main, SlackApi.FileRef(put.value, name)), channel,
          SlackText.escape(DotOutboxUnit.pairInstructions(name, title, text.length)), item.threadTs)
        is SlackApi.Result.Err -> return DotOutboxPolicy.Result.Failed(put.error)
      }
    } else slack.completeUpload(listOf(main), channel, text?.let(SlackText::escape), item.threadTs)
    return when (completion) {
      is SlackApi.Result.Ok -> DotOutboxPolicy.Result.Sent(completion.value.orEmpty())
      is SlackApi.Result.Err -> DotOutboxPolicy.Result.Failed(completion.error)
    }
  }

  /** The bytes of [file], still unseen: only the completion shows a file in the conversation. Gives Slack's file id. */
  private fun put(slack: SlackPort, name: String, file: File, mimeType: String): SlackApi.Result<String> {
    val target = when (val url = slack.uploadUrl(name, file.length())) {
      is SlackApi.Result.Ok -> url.value
      is SlackApi.Result.Err -> return url
    }
    return slack.uploadBytes(target.url, file, mimeType)?.let { SlackApi.Result.Err(it.copy(uncertain = false)) }
      ?: SlackApi.Result.Ok(target.fileId)
  }
}

/**
 * Whether a doubtful part is already in Slack (1.70.0). Every page is read up to [MAX_PAGES]; a search that stops
 * before the end without finding it answers null (unknown), never «not found».
 */
object DotOutboxSearch {
  const val MAX_PAGES = 5

  /** (found, its ts) or null when Slack could not be read to the end. */
  fun find(slack: SlackPort, channel: String, myUser: String?, item: DotOutboxItem): Pair<Boolean, String?>? {
    val from = (item.searchFrom ?: item.createdAt) - 60_000L
    if (item.file != null) {
      for (page in 1..MAX_PAGES) {
        val files = (slack.files(channel, myUser, from, page) as? SlackApi.Result.Ok)?.value ?: return null
        if (files.files.any { it.name == item.uploadName }) return true to null
        if (!files.more) return false to null
      }
      return null
    }
    var cursor: String? = null
    for (page in 1..MAX_PAGES) {
      val read = if (item.threadTs != null) slack.replies(channel, item.threadTs, SlackText.ts(from), cursor)
        else slack.history(channel, SlackText.ts(from), allMetadata = true, cursor = cursor)
      val value = (read as? SlackApi.Result.Ok)?.value ?: return null
      DotOutboxPolicy.findPart(item, value.messages)?.let { return true to it.ts }
      if (!value.hasMore || value.cursor == null) return false to null
      cursor = value.cursor
    }
    return null
  }
}
