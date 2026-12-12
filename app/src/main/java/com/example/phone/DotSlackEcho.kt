package com.example.phone

import java.security.SecureRandom
import org.json.JSONObject

/**
 * The end-to-end check of the agent (1.76.0). «Mandar un mensaje de prueba» only proved that Slack took the message;
 * this proves the whole loop: Insto publishes a random code ([DotEchoProbe.code]) and the Dot has to answer it in the
 * thread of that message, which Insto reads back through the inbox. Four layers are told apart:
 *
 * - authentication (`auth.test`: [DotSlackStatus.authError]),
 * - publishing ([DotSlackStatus.sendError]),
 * - the Dot ([DotEchoResult]: verified, unverified or a confirmed failure),
 * - the way back (the inbox's reads, [DotSlackStatus.inboxError]).
 *
 * A probe is only sent when the person asks for it: never periodically, so it never spends the Dot's events. Only the
 * date, the outcome and the latency are kept: never the text of either message.
 */
data class DotEchoProbe(
  val code: String,
  val kind: Kind,
  val channel: String,
  /** The `ts` of the message the Dot must answer in the thread of. */
  val threadTs: String,
  val sentAt: Long,
  val expiresAt: Long = sentAt + DotEcho.WINDOW_MILLIS,
) {
  /** [TEXT]: the code is in the message. [FILE]: the code is only inside an attached file, so an answer proves the Dot read it. */
  enum class Kind { TEXT, FILE }

  fun json(): JSONObject = JSONObject().put("code", code).put("kind", kind.name).put("channel", channel).put("thread_ts", threadTs)
    .put("sent_at", sentAt).put("expires_at", expiresAt)

  companion object {
    fun from(o: JSONObject?): DotEchoProbe? {
      o ?: return null
      val code = o.optString("code").takeIf(DotEcho::validCode) ?: return null
      val kind = Kind.entries.firstOrNull { it.name == o.optString("kind") } ?: return null
      val thread = o.optString("thread_ts").takeIf { SlackText.millis(it) != null } ?: return null
      val channel = o.optString("channel").takeIf { it.isNotEmpty() } ?: return null
      return DotEchoProbe(code, kind, channel, thread, o.optLong("sent_at"), o.optLong("expires_at"))
    }
  }
}

/** The last outcome of a probe: when, what and how long the Dot took. [reason] is Insto's own words, never content. */
data class DotEchoResult(val at: Long, val outcome: Outcome, val kind: DotEchoProbe.Kind, val latencyMillis: Long? = null,
  val reason: String? = null) {
  enum class Outcome {
    /** The Dot answered the code in the right thread, in time. */
    VERIFIED,
    /** The thread was read after the deadline and the code was not there. */
    FAILED,
    /** Insto could not tell: the thread could not be read, or the conversation changed. */
    UNVERIFIED,
  }

  fun json(): JSONObject = JSONObject().put("at", at).put("outcome", outcome.name).put("kind", kind.name)
    .put("latency", latencyMillis ?: -1L).put("reason", reason ?: "")

  companion object {
    fun from(o: JSONObject?): DotEchoResult? {
      o ?: return null
      val outcome = Outcome.entries.firstOrNull { it.name == o.optString("outcome") } ?: return null
      val kind = DotEchoProbe.Kind.entries.firstOrNull { it.name == o.optString("kind") } ?: DotEchoProbe.Kind.TEXT
      return DotEchoResult(o.optLong("at"), outcome, kind, o.optLong("latency", -1L).takeIf { it >= 0 },
        o.optString("reason").takeIf { it.isNotEmpty() })
    }
  }
}

/** The pure rules of the probe: the code, the texts and whether a message read answers it. */
object DotEcho {
  /** How long the Dot has to answer. A reply whose own `ts` is later does not count, even if it is read in time. */
  const val WINDOW_MILLIS = 10 * 60_000L
  /** An expired probe whose thread could not be read for this long is given up as unverified. */
  const val GIVE_UP_MILLIS = 24 * 60 * 60_000L
  private val CODE = Regex("^eco-[0-9a-f]{8}$")

  fun validCode(code: String?): Boolean = code != null && CODE.matches(code)

  fun newCode(random: SecureRandom = SecureRandom()): String =
    "eco-" + ByteArray(4).also(random::nextBytes).joinToString("") { "%02x".format(it) }

  /** The message with the code (TEXT) or the parent of the thread where the file goes (FILE). No «#insto» line. */
  fun message(probe: DotEchoProbe): String = when (probe.kind) {
    DotEchoProbe.Kind.TEXT -> "Prueba de Insto ${probe.code}: respondé en este hilo solo con el código ${probe.code}."
    DotEchoProbe.Kind.FILE -> "Prueba de adjunto de Insto: en este hilo va un archivo de texto. Abrilo y respondé en este hilo " +
      "solo con el código que dice adentro."
  }

  /** The content of the file of a FILE probe: the code is only here. */
  fun fileContent(probe: DotEchoProbe): String = "Código de prueba de Insto: ${probe.code}\n"

  fun fileName(probe: DotEchoProbe): String = "insto-prueba-${probe.code.removePrefix("eco-")}.txt"

  /**
   * Whether [message], read from [thread] of [channel], answers [probe]: written by the Dot (its user or bot id, never a
   * name), in the probe's channel and thread, unedited, containing the code, with a `ts` inside the window.
   */
  fun answers(probe: DotEchoProbe, message: SlackMessage, thread: String?, channel: String, config: DotSlackConfig): Boolean {
    if (channel != probe.channel || thread != probe.threadTs || message.ts == probe.threadTs) return false
    if (!DotInboxFilter.fromDot(message, config)) return false
    if (message.edited || (message.subtype != null && message.subtype != "bot_message")) return false
    val at = SlackText.millis(message.ts) ?: return false
    if (at < probe.sentAt - 60_000L || at > probe.expiresAt) return false
    return Regex("(?<![0-9a-z-])${Regex.escape(probe.code)}(?![0-9a-z])").containsMatchIn(SlackText.plain(message.text).lowercase())
  }

  /**
   * After a read: the result, or null while the probe still waits. [read] are the messages the read returned with their
   * thread; [threadsRead] the threads it actually read (a thread read successfully after the deadline without the code
   * is a confirmed failure; an unread one is not).
   */
  fun settle(probe: DotEchoProbe, read: List<Pair<SlackMessage, String?>>, threadsRead: Collection<String>, channel: String,
    config: DotSlackConfig, now: Long): DotEchoResult? {
    if (channel != probe.channel || config.channelId != probe.channel)
      return DotEchoResult(now, DotEchoResult.Outcome.UNVERIFIED, probe.kind, reason = "Cambió la conversación antes de la respuesta.")
    read.firstOrNull { (message, thread) -> answers(probe, message, thread, channel, config) }?.let { (message, _) ->
      val latency = ((SlackText.millis(message.ts) ?: now) - probe.sentAt).coerceAtLeast(0)
      return DotEchoResult(now, DotEchoResult.Outcome.VERIFIED, probe.kind, latency)
    }
    if (now <= probe.expiresAt) return null
    if (probe.threadTs in threadsRead)
      return DotEchoResult(now, DotEchoResult.Outcome.FAILED, probe.kind, reason = "No respondió el código en ${WINDOW_MILLIS / 60_000} minutos.")
    if (now - probe.expiresAt > GIVE_UP_MILLIS)
      return DotEchoResult(now, DotEchoResult.Outcome.UNVERIFIED, probe.kind, reason = "No se pudo leer el hilo de la prueba.")
    return null
  }

  /** «Verificado hace 3 min: respondió en 14 s», «Sin verificar», «Falló hace 1 h: …». Pure; [ago] formats a past instant. */
  fun line(name: String, pending: DotEchoProbe?, result: DotEchoResult?, now: Long, ago: (Long) -> String): String = when {
    pending != null && now <= pending.expiresAt -> "$name: esperando la respuesta a la prueba (hasta ${(pending.expiresAt - now + 59_999) / 60_000} min)."
    pending != null -> "$name: la prueba venció; falta leer el hilo para saber si respondió."
    result == null -> "$name: sin verificar. Tocá «Verificar a $name» para probar la ida y la vuelta."
    result.outcome == DotEchoResult.Outcome.VERIFIED -> "$name: verificado ${ago(result.at)}" +
      (result.latencyMillis?.let { ", respondió en ${seconds(it)}" } ?: "") + (if (result.kind == DotEchoProbe.Kind.FILE) " (leyó el adjunto)." else ".")
    result.outcome == DotEchoResult.Outcome.FAILED -> "$name: falló ${ago(result.at)}. ${result.reason.orEmpty()}".trim()
    else -> "$name: sin verificar (${ago(result.at)}). ${result.reason.orEmpty()}".trim()
  }

  private fun seconds(millis: Long): String = (millis / 1000).let { if (it < 120) "$it s" else "${it / 60} min" }
}
