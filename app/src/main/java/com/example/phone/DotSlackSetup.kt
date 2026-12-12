package com.example.phone

import android.content.Context
import java.util.UUID

/**
 * Ajustes → Agente → Slack (1.67.0): «Probar conexión» and «Mandar un mensaje de prueba». Blocking (network): call
 * them off the main thread. Nothing here logs the token or any message text.
 */
object DotSlackSetup {
  const val TEST_MESSAGE = "Prueba de Insto: si me leés, respondé con una palabra"

  internal var api: (Context) -> SlackApi = { context -> SlackApi({ DotSlackSettings(context).token() }) }

  sealed interface Probe {
    /** auth.test answered: who the token is and which bots the workspace has. [current] is the Dot chosen before. */
    data class Ready(val teamId: String, val myUserId: String, val bots: List<SlackApi.Person>, val current: String?) : Probe
    data class Failed(val why: String) : Probe
  }

  /** Step 1: auth.test and the bots (users.list, not deleted, without Slackbot). */
  fun probe(context: Context): Probe {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    if (!settings.hasToken()) return Probe.Failed("Pegá primero el User OAuth Token (empieza con xoxp-).")
    val slack = api(app)
    val now = System.currentTimeMillis()
    val identity = when (val r = slack.authTest()) {
      is SlackApi.Result.Ok -> r.value
      is SlackApi.Result.Err -> return failedAuth(settings, r.error, now)
    }
    val bots = when (val r = slack.bots()) {
      is SlackApi.Result.Ok -> r.value
      is SlackApi.Result.Err -> return failedAuth(settings, r.error, now)
    }
    settings.updateStatus { it.copy(authAt = now, authError = null) }
    if (bots.isEmpty()) return Probe.Failed("No hay bots en este espacio de trabajo de Slack. Instalá tu Dot en Slack y probá de nuevo.")
    return Probe.Ready(identity.teamId, identity.userId, bots.sortedBy { it.name.lowercase() }, settings.config()?.dotUserId)
  }

  private fun failedAuth(settings: DotSlackSettings, error: SlackError, now: Long): Probe {
    val why = SlackErrors.describe(error)
    settings.updateStatus { it.copy(authAt = now, authError = error.code) }
    return Probe.Failed(why)
  }

  /**
   * Step 2: the chosen bot. users.info gives its name and bot id, conversations.open the DM; everything is saved
   * together ([DotSlackSettings.saveConfig]) or nothing is.
   */
  fun choose(context: Context, ready: Probe.Ready, bot: SlackApi.Person): Probe.Failed? {
    val app = context.applicationContext
    val slack = api(app)
    val person = when (val r = slack.userInfo(bot.id)) {
      is SlackApi.Result.Ok -> r.value
      is SlackApi.Result.Err -> return Probe.Failed(SlackErrors.describe(r.error))
    }
    val dm = when (val r = slack.openDm(bot.id)) {
      is SlackApi.Result.Ok -> r.value
      is SlackApi.Result.Err -> return Probe.Failed(SlackErrors.describe(r.error))
    }
    if (!dm.startsWith("D")) return Probe.Failed("Slack no abrió un mensaje directo con ese bot.")
    val now = System.currentTimeMillis()
    // The channel chosen in «Dónde le escribe Insto» stays while the workspace is the same (1.67.1).
    val before = DotSlackSettings(app).config()?.takeIf { it.teamId == ready.teamId }
    val config = DotSlackConfig(ready.teamId, ready.myUserId, person.id, person.botId ?: bot.botId, dm,
      person.name.ifBlank { bot.name }, now, before?.agentChannelId, before?.agentChannelName)
    return try {
      DotSlackSettings(app).saveConfig(config, now)
      InstinctCatalogPublisher.changed(app)
      null
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      Probe.Failed("No se pudo guardar la configuración; no cambió nada.")
    }
  }

  /**
   * «Dónde le escribe Insto» → «Canal de Slack» (1.67.1): [input] is the channel's link or its id. Slack is asked for
   * one message of its history (`conversations.history`, limit 1): only a channel this token can read is saved. Null
   * when it was saved; otherwise why not, in Spanish.
   */
  fun useChannel(context: Context, input: String): String? {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    val now = System.currentTimeMillis()
    // Every failure is kept in the status (1.67.2): Ajustes shows it again after leaving the screen.
    fun refused(error: SlackError): String {
      settings.updateStatus { it.copy(channelAt = now, channelError = error.code, channelNeeded = error.needed) }
      return DotSlackChannel.problem(error)
    }
    settings.config() ?: return "Tocá «Probar conexión» y elegí tu Dot primero."
    val channel = DotSlackChannel.parse(input) ?: return refused(SlackError(DotSlackChannel.BAD_INPUT))
    val slack = api(app)
    when (val r = slack.history(channel, null, limit = 1)) {
      is SlackApi.Result.Ok -> Unit
      is SlackApi.Result.Err -> return refused(r.error)
    }
    val name = (slack.channelName(channel) as? SlackApi.Result.Ok)?.value?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() }
    try {
      settings.setAgentChannel(channel, name)
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      return refused(SlackError(DotSlackChannel.NOT_SAVED))
    }
    // Read back: «Listo» only when the channel is really what Insto uses now.
    if (settings.config()?.agentChannelId != channel) return refused(SlackError(DotSlackChannel.NOT_SAVED))
    settings.updateStatus { it.copy(channelAt = now, channelError = null, channelNeeded = null) }
    runCatching { InstinctCatalogPublisher.changed(app) }
    return null
  }

  /** «Dónde le escribe Insto» → «Chat directo», as in 1.67.0. */
  fun useDirectMessage(context: Context) {
    val app = context.applicationContext
    if (DotSlackSettings(app).setAgentChannel(null)) InstinctCatalogPublisher.changed(app)
  }

  /** «Mandar un mensaje de prueba» before 1.76.0: now the end-to-end probe with a text code ([verify]). */
  fun testMessage(context: Context): String? = verify(context, DotEchoProbe.Kind.TEXT)

  /**
   * «Verificar a <Dot>» (1.76.0, [DotEcho]): publishes a random code and remembers it; the Dot has to answer it in the
   * thread, and the inbox settles the probe when it reads that thread. With [DotEchoProbe.Kind.FILE] the code is only
   * inside an attached text file (in the thread of a short message), so an answer proves the Dot can read
   * attachments. Null when the probe went out; otherwise why not. Only on the person's tap: never periodically.
   */
  fun verify(context: Context, kind: DotEchoProbe.Kind): String? {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    val config = settings.config() ?: return "Tocá «Probar conexión» y elegí tu Dot primero."
    val now = System.currentTimeMillis()
    val slack = api(app)
    val code = DotEcho.newCode()
    val draft = DotEchoProbe(code, kind, config.channelId, SlackText.ts(now), now)
    val parent = when (val r = slack.post(config.channelId, SlackText.escape(DotEcho.message(draft)), UUID.randomUUID().toString())) {
      is SlackApi.Result.Ok -> r.value
      is SlackApi.Result.Err -> {
        settings.updateStatus { it.copy(sendAt = now, sendError = r.error.code) }
        return SlackErrors.describe(r.error)
      }
    }
    val probe = draft.copy(threadTs = parent)
    if (kind == DotEchoProbe.Kind.FILE) uploadProbe(app, slack, config.channelId, probe)?.let { error ->
      settings.updateStatus { it.copy(sendAt = now, sendError = error.code) }
      return "Se publicó el mensaje, pero no el archivo: " + SlackErrors.describe(error)
    }
    settings.rememberThread(parent, now)
    settings.updateStatus { it.copy(sendAt = now, sendError = null, echo = probe) }
    DotSlackInbox.afterSend(app)
    return null
  }

  /** The probe's text file, in the thread of [probe]'s message. The file is written to the cache and deleted after. */
  private fun uploadProbe(app: Context, slack: SlackPort, channel: String, probe: DotEchoProbe): SlackError? {
    val file = java.io.File(app.cacheDir, DotEcho.fileName(probe))
    return try {
      file.writeText(DotEcho.fileContent(probe))
      val target = when (val url = slack.uploadUrl(file.name, file.length())) {
        is SlackApi.Result.Ok -> url.value
        is SlackApi.Result.Err -> return url.error
      }
      slack.uploadBytes(target.url, file, "text/plain")?.let { return it }
      (slack.completeUpload(target.fileId, file.name, channel, null, probe.threadTs) as? SlackApi.Result.Err)?.error
    } catch (error: java.io.IOException) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      SlackError("archivo_perdido")
    } finally { file.delete() }
  }
}

/** «Canal de Slack» (1.67.1), pure: the id from what the person pasted, the errors and the text for the Dot. */
object DotSlackChannel {
  private val BARE = Regex("^[CG][A-Z0-9]{2,31}$")
  private val LINK = Regex("""/(?:archives|client/T[A-Z0-9]{2,31})/([CG][A-Z0-9]{2,31})(?:[/?#]|$)""")

  /**
   * The channel's id from its id (`C…`, or `G…` for an old private one) or from a link copied from Slack
   * (`https://…slack.com/archives/C…`, also with a message after it, or `https://app.slack.com/client/T…/C…`).
   * Null for anything else, a DM (`D…`) included.
   */
  fun parse(input: String): String? {
    val text = input.trim()
    if (BARE.matches(text.uppercase())) return text.uppercase()
    return LINK.find(text)?.groupValues?.get(1)
  }

  /** Not Slack's: what was pasted is neither a channel id nor a channel link. */
  const val BAD_INPUT = "canal_ilegible"
  /** Not Slack's: Slack accepted the channel but the phone could not keep it. */
  const val NOT_SAVED = "canal_no_guardado"

  /** Why the channel was not saved, with what fixes it. */
  fun problem(error: SlackError): String = when (error.code) {
    BAD_INPUT -> "Eso no es un canal: pegá el enlace del canal (termina en /archives/C…) o su ID (empieza con C)."
    NOT_SAVED -> "Slack aceptó el canal, pero el teléfono no pudo guardarlo. Probá de nuevo."
    "channel_not_found", "not_in_channel" -> "Insto no ve ese canal: ¿lo creaste con esta cuenta y estás adentro?"
    "missing_scope" -> "Falta el permiso ${error.needed ?: "groups:history"}: agregalo en la app de Slack (en User Token " +
      "Scopes, no en Bot Token Scopes), reinstalala y volvé a pegar el token."
    else -> SlackErrors.describe(error)
  }

  /**
   * «Copiar pedido para el Dot»: what to ask the Dot in ChatGPT so it treats Insto's messages as the person's. 1.76.0:
   * how to answer a probe ([DotEcho]), so the check never starts a task of its own.
   */
  fun dotRequest(name: String?): String {
    val channel = name?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() } ?: "insto"
    return "Cada vez que aparezca un mensaje nuevo en el canal #$channel de Slack, aunque lo publique la app Insto, " +
      "tratalo como un pedido mío y respondé en ese hilo. Si es una «Prueba de Insto» con un código eco-…, o una " +
      "«Prueba de adjunto de Insto» con un archivo en el hilo, respondé en ese hilo solo con el código (el del archivo, " +
      "si hay archivo), sin hacer nada más."
  }
}
