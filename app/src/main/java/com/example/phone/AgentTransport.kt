package com.example.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.BackgroundScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What the panel says after handing something to the agent (1.67.0). «Enviado» only when Slack answered ok:true;
 * «En cola» while the outbox keeps trying; [Failed] keeps the request so nothing is lost.
 */
sealed interface AgentDelivery {
  val name: String
  /** The outbox's id of the send ([DotRequestTracker] follows it by this id); outside equality. */
  val requestId: String? get() = null

  data class Sent(override val name: String) : AgentDelivery { override var requestId: String? = null }
  data class Queued(override val name: String, val reason: String?) : AgentDelivery { override var requestId: String? = null }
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

/**
 * Who learns the outbox id of a send as soon as it is stored (1.85.0), carried by the caller's coroutine context so no
 * transport changes its signature. [accepted] runs in the transport's background scope, right after the save: a panel
 * that closed or stopped waiting still links its routed request to the outbox, and nothing shared or mutable says
 * which send was «the last one». It must be quick and never throw (it is guarded anyway).
 */
class OutboxAcceptance(val accepted: (String) -> Unit) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<OutboxAcceptance>
}

/** The one way out to the agent: text, files and «Abrir el chat». Every output point goes through it. */
interface AgentTransport {
  fun configured(context: Context): Boolean
  suspend fun send(context: Context, text: String): AgentDelivery
  suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?): AgentDelivery
  /**
   * A follow-up in the thread of an earlier request ([threadTs], verified by Slack's answer to that request). Transports
   * without threads send it as a new message, which is still the same conversation with the agent.
   */
  suspend fun sendInThread(context: Context, text: String, threadTs: String): AgentDelivery = send(context, text)
  /** Opens the conversation with the agent; [prepared] goes to the clipboard first. False when nothing could open. */
  fun openChat(context: Context, prepared: String? = null): Boolean

  companion object {
    @Volatile private var replaced: AgentTransport? = null
    /**
     * Tests replace it. Read on use: [SlackAgentTransport] initializes this interface before it exists, so an initial
     * value here stayed null when that object was the first one used.
     */
    var current: AgentTransport
      get() = replaced ?: SlackAgentTransport
      set(value) { replaced = value }
  }
}

/** The agent on Slack: the durable outbox ([DotOutbox]), one attempt the panel waits for, and the DM's deep link. */
object SlackAgentTransport : AgentTransport {
  /** How long the panel waits for the first attempt before saying «En cola». */
  const val WAIT_MILLIS = 8_000L

  override fun configured(context: Context): Boolean = DotSlackSettings(context).configured()

  override suspend fun send(context: Context, text: String): AgentDelivery =
    deliver(context) { DotOutbox.enqueue(it, DotOutboxItem.Kind.REQUEST, text) }

  override suspend fun sendInThread(context: Context, text: String, threadTs: String): AgentDelivery =
    deliver(context) { DotOutbox.enqueue(it, DotOutboxItem.Kind.REQUEST, text, threadTs = threadTs) }

  override suspend fun sendFile(context: Context, file: File, name: String, mimeType: String, comment: String?): AgentDelivery =
    deliver(context) { DotOutbox.enqueue(it, DotOutboxItem.Kind.FILE, comment, source = file, fileName = name, mimeType = mimeType) }

  private suspend fun deliver(context: Context, enqueue: (Context) -> DotOutboxItem?): AgentDelivery {
    val app = context.applicationContext
    val name = AgentIdentity.name(app)
    if (!configured(app)) return AgentDelivery.NotConfigured(name)
    return AgentDeliveryRace.run(name, BackgroundScope.scope, WAIT_MILLIS, store = { enqueue(app)?.id },
      attempt = { DotOutbox.sendNow(app, it) }, drop = { DotOutbox.cancel(app, it) }, sent = { DotSlackInbox.afterSend(app) })
  }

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

/**
 * The panel's wait for a send (1.70.0, pure since 1.71.0): JVM tests drive it with virtual time. [store] saves the
 * send and gives its id once read back (null: nothing was kept); [attempt] is one try; [drop] takes a refused send out
 * of the queue; [sent] follows a send that is out or queued. Runs [store] and [attempt] in [scope], which outlives the
 * panel, so a closed panel or a dead wait loses nothing.
 *
 * - «En cola» or «Enviado» only after [store] answered: its save has no deadline (it is local).
 * - A definite refusal while the panel still waits: the panel keeps the request, so the queue drops it ([drop]).
 * - Once the panel stopped waiting (the [waitMillis] passed, or it was cancelled), a later refusal leaves the send in
 *   the queue: nobody else has it. A refusal that wins the race with the deadline is still reported as one.
 */
internal object AgentDeliveryRace {
  suspend fun run(name: String, scope: CoroutineScope, waitMillis: Long, store: suspend () -> String?,
    attempt: suspend (String) -> DotOutbox.Attempt,
    drop: (String) -> Unit, sent: () -> Unit): AgentDelivery {
    val acceptance = currentCoroutineContext()[OutboxAcceptance]
    val id = scope.async { store()?.also { id -> runCatching { acceptance?.accepted?.invoke(id) } } }.await()
      ?: return AgentDelivery.Failed(name, "no se pudo guardar el envío en el teléfono.")
    val waiting = java.util.concurrent.atomic.AtomicBoolean(true)
    val running = scope.async {
      val result = attempt(id)
      if (result is DotOutbox.Attempt.Failed && waiting.compareAndSet(true, false)) drop(id)
      else if (result !is DotOutbox.Attempt.Failed) sent()
      result
    }
    val result: DotOutbox.Attempt? = try {
      withTimeoutOrNull(waitMillis) { running.await() }
        ?: if (!waiting.compareAndSet(true, false)) running.await() else null
    } catch (cancelled: CancellationException) {
      waiting.set(false)
      throw cancelled
    }
    return when (result) {
      null -> AgentDelivery.Queued(name, null).also { it.requestId = id }
      is DotOutbox.Attempt.Sent -> AgentDelivery.Sent(name).also { it.requestId = id }
      is DotOutbox.Attempt.Failed -> AgentDelivery.Failed(name, SlackErrors.describe(result.error))
      is DotOutbox.Attempt.Queued -> AgentDelivery.Queued(name, result.error?.let(SlackErrors::describe)).also { it.requestId = id }
    }
  }
}
