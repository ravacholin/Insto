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
    val config = DotSlackConfig(ready.teamId, ready.myUserId, person.id, person.botId ?: bot.botId, dm,
      person.name.ifBlank { bot.name }, now)
    return try {
      DotSlackSettings(app).saveConfig(config, now)
      InstinctCatalogPublisher.changed(app)
      null
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      Probe.Failed("No se pudo guardar la configuración; no cambió nada.")
    }
  }

  /** «Mandar un mensaje de prueba»: ok only when Slack answered ok:true. Null when it went out. */
  fun testMessage(context: Context): String? {
    val app = context.applicationContext
    val settings = DotSlackSettings(app)
    val config = settings.config() ?: return "Tocá «Probar conexión» y elegí tu Dot primero."
    val now = System.currentTimeMillis()
    return when (val r = api(app).post(config.dmChannelId, TEST_MESSAGE, UUID.randomUUID().toString())) {
      is SlackApi.Result.Ok -> { settings.updateStatus { it.copy(sendAt = now, sendError = null) }; DotSlackInbox.afterSend(app); null }
      is SlackApi.Result.Err -> {
        settings.updateStatus { it.copy(sendAt = now, sendError = r.error.code) }
        SlackErrors.describe(r.error)
      }
    }
  }
}
