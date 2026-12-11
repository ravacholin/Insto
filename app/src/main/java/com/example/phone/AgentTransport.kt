package com.example.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.BackgroundScope
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the panel says after handing something to the agent (1.67.0). «Enviado» only when Slack answered ok:true;
 * «En cola» while the outbox keeps trying; [Failed] keeps the request so nothing is lost.
 */
sealed interface AgentDelivery {
  val name: String

  data class Sent(override val name: String) : AgentDelivery
  data class Queued(override val name: String, val reason: String?) : AgentDelivery
  data class Failed(override val name: String, val reason: String) : AgentDelivery
  data class NotConfigured(override val name: String) : AgentDelivery

  /** The panel's line. Never the token nor what was sent. */
  fun message(): String = when (this) {
    is Sent -> "Enviado a $name."
    is Queued -> "En cola para $name: sale apenas Slack responda."
    is Failed -> "No se pudo mandar a $name: $reason Quedó en «Pedidos en espera» si no sale."
    is NotConfigured -> NOT_CONFIGURED
  }

  val ok: Boolean get() = this is Sent || this is Queued

  companion object {
    const val NOT_CONFIGURED = "Configurá tu Dot en Ajustes → Agente."
  }
}

/** 1.68.0: what [AgentTransport.sendRequest] returns: the panel's line and the outbox's id of the request. */
data class AgentRequest(val delivery: AgentDelivery, val outboxId: String?)

/** The one way out to the agent: text, files and «Abrir el chat». Every output point goes through it. */
interface AgentTransport {
  fun configured(context: Context): Boolean
  suspend fun send(context: Context, text: String): AgentDelivery
  suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?): AgentDelivery
  /**
   * 1.68.0: a request of text from an open panel, in [threadTs] when it answers the Dot there. Besides what [send]
   * says, the outbox's id of the request, so the panel can wait for the answer; null when nothing was kept.
   */
  suspend fun sendRequest(context: Context, text: String, threadTs: String? = null): AgentRequest = AgentRequest(send(context, text), null)

  /** Opens the conversation with the agent; [prepared] goes to the clipboard first. False when nothing could open. */
  fun openChat(context: Context, prepared: String? = null): Boolean

  companion object {
    /** Tests replace it. */
    @Volatile var current: AgentTransport = SlackAgentTransport
  }
}

/** The agent on Slack: the durable outbox ([DotOutbox]), one attempt the panel waits for, and the DM's deep link. */
object SlackAgentTransport : AgentTransport {
  /** How long the panel waits for the first attempt before saying «En cola». */
  const val WAIT_MILLIS = 8_000L

  override fun configured(context: Context): Boolean = DotSlackSettings(context).configured()

  override suspend fun send(context: Context, text: String): AgentDelivery =
    deliver(context) { DotOutbox.enqueue(it, DotOutboxItem.Kind.REQUEST, text) }

  override suspend fun sendRequest(context: Context, text: String, threadTs: String?): AgentRequest {
    val id = java.util.concurrent.atomic.AtomicReference<String?>(null)
    val delivery = deliver(context) { app -> DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, text, threadTs = threadTs)?.also { id.set(it.id) } }
    return AgentRequest(delivery, id.get().takeIf { delivery.ok })
  }

  override suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?): AgentDelivery =
    deliver(context) { DotOutbox.enqueue(it, DotOutboxItem.Kind.FILE, comment, source = file, fileName = name, mimeType = mimeType) }

  private suspend fun deliver(context: Context, enqueue: (Context) -> DotOutboxItem?): AgentDelivery {
    val app = context.applicationContext
    val name = AgentIdentity.name(app)
    if (!configured(app)) return AgentDelivery.NotConfigured(name)
    // Queued before any network: from here on, a dead process or a closed panel loses nothing.
    val waiting = java.util.concurrent.atomic.AtomicBoolean(true)
    val attempt = BackgroundScope.scope.async {
      val item = enqueue(app) ?: return@async null
      val result = DotOutbox.sendNow(app, item.id)
      // A definite refusal (a rejected token, a missing scope) while the panel still waits: the panel keeps the
      // request, so the queue drops it. Once the panel stopped waiting, the queue keeps it and, if it never goes out,
      // hands it to «Pedidos en espera».
      if (result is DotOutbox.Attempt.Failed && waiting.compareAndSet(true, false)) DotOutbox.cancel(app, item.id)
      else if (result !is DotOutbox.Attempt.Failed) DotSlackInbox.afterSend(app)
      result
    }
    var result: Any? = withTimeoutOrNull(WAIT_MILLIS) { attempt.await() ?: NOT_STORED }
    if (result == null && !waiting.compareAndSet(true, false)) result = attempt.await() ?: NOT_STORED
    return when (result) {
      null -> AgentDelivery.Queued(name, null)
      NOT_STORED -> AgentDelivery.Failed(name, "no se pudo guardar el envío en el teléfono.")
      is DotOutbox.Attempt.Sent -> AgentDelivery.Sent(name)
      is DotOutbox.Attempt.Failed -> AgentDelivery.Failed(name, SlackErrors.describe(result.error))
      is DotOutbox.Attempt.Queued -> AgentDelivery.Queued(name, result.error?.let(SlackErrors::describe))
      else -> AgentDelivery.Queued(name, null)
    }
  }

  private val NOT_STORED = Any()

  override fun openChat(context: Context, prepared: String?): Boolean {
    val config = DotSlackSettings(context).config() ?: return false
    if (!prepared.isNullOrBlank()) {
      context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("Mensaje para ${AgentIdentity.name(context)}", prepared))
    }
    for (uri in chatUris(config)) {
      val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      if (runCatching { context.startActivity(intent) }.isSuccess) return true
    }
    return false
  }

  /** The app's deep link first, the web client after. Pure. */
  fun chatUris(config: DotSlackConfig): List<String> = listOf(
    "slack://channel?team=${config.teamId}&id=${config.channelId}",
    "https://app.slack.com/client/${config.teamId}/${config.channelId}",
  )

  /** The notice after copying the prepared text. */
  fun copiedNotice(context: Context): String = "Texto copiado: pegalo en el chat con ${AgentIdentity.name(context)}."
}
