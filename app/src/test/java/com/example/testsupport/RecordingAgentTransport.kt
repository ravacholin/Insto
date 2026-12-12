package com.example.testsupport

import android.content.Context
import com.example.phone.AgentDelivery
import com.example.phone.AgentTransport
import java.io.File

/**
 * The agent transport of a flow test: it records what reaches Dot instead of posting to Slack. Requests go by
 * [AgentTransport] since the share and WhatsApp hand-off was removed, so the flows assert on what is recorded here.
 * [install] swaps it in and returns the step that puts the previous transport back (call it in `@After`/`finally`).
 */
class RecordingAgentTransport : AgentTransport {
  class SentFile(val bytes: ByteArray, val name: String, val mimeType: String, val comment: String?) {
    val content: String get() = String(bytes)
  }

  val texts = mutableListOf<String>()
  val files = mutableListOf<SentFile>()
  val preparedChats = mutableListOf<String?>()
  val opened get() = preparedChats.size
  var canOpenChat = false
  /** Reasons Slack gives for the next deliveries, one per attempt: a refused attempt records nothing. */
  val refusals = ArrayDeque<String>()

  /** Every request that reached the agent, texts and files alike. */
  val requests: Int get() = texts.size + files.size

  override fun configured(context: Context) = true
  override suspend fun send(context: Context, text: String): AgentDelivery {
    refusals.removeFirstOrNull()?.let { return AgentDelivery.Failed("Dot", it) }
    texts += text; return AgentDelivery.Sent("Dot")
  }
  override suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?): AgentDelivery {
    // The file is read now: the caller may delete its copy as soon as the request is queued.
    refusals.removeFirstOrNull()?.let { return AgentDelivery.Failed("Dot", it) }
    files += SentFile(file.readBytes(), name, mimeType, comment); return AgentDelivery.Sent("Dot")
  }
  override fun openChat(context: Context, prepared: String?): Boolean {
    preparedChats += prepared
    return canOpenChat
  }

  fun install(): () -> Unit {
    val saved = AgentTransport.current
    AgentTransport.current = this
    return { AgentTransport.current = saved }
  }
}
