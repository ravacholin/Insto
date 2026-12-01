package com.example.ui

import android.app.Application
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PanelHistoryPolicy
import com.example.phone.PhoneCommand
import com.example.phone.ResultCardText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The panel's compact list of recent actions and quick actions, as shown. Null in the panel's state while closed. */
data class RecentActions(val quick: List<Quick>, val entries: List<Item>, val message: String? = null) {
  data class Quick(val name: String)
  data class Item(
    val id: String,
    val title: String,
    /** «14:05», or «28/11 14:05» on another day. */
    val time: String,
    /** What was observed: «Hecho», «Se lo pasé a la app», «No se pudo», «No pude confirmarlo». */
    val result: String,
    val failed: Boolean,
    val canPin: Boolean,
    /** Its date already passed: it cannot be repeated as it was. */
    val stale: Boolean,
  )
}

internal object RecentActionsText {
  fun time(at: Long, now: Long): String {
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
    val pattern = if (day.format(Date(at)) == day.format(Date(now))) "HH:mm" else "dd/MM HH:mm"
    return SimpleDateFormat(pattern, Locale.ROOT).format(Date(at))
  }

  fun today(now: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(now))
}

/**
 * Loads and changes the history and the quick actions off the main thread ([PanelHistory]); running one is the view
 * model's ([MainViewModel.repeatRecentAction], [MainViewModel.runQuickAction]), through the usual local execution.
 */
internal class RecentActionsController(
  private val app: Application,
  private val scope: CoroutineScope,
  private val io: CoroutineDispatcher,
  private val show: (RecentActions?) -> Unit,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  fun open(message: String? = null) {
    scope.launch { show(withContext(io) { load() }.copy(message = message)) }
  }

  fun close() = show(null)

  private fun load(): RecentActions {
    val now = clock()
    val today = RecentActionsText.today(now)
    val quick = PanelHistory.quickActions(app).map { RecentActions.Quick(it.name) }
    val pinned = PanelHistory.quickActions(app).mapNotNull { it.commands.singleOrNull() }.toSet()
    val entries = PanelHistory.recent(app).map { entry ->
      RecentActions.Item(entry.id, entry.summary, RecentActionsText.time(entry.at, now), ResultCardText.title(entry.verdict),
        failed = entry.verdict == OutcomeVerdict.NOT_ACHIEVED,
        canPin = PanelHistoryPolicy.pinnable(entry.command) && entry.command !in pinned,
        stale = PanelHistoryPolicy.replay(entry.command, now, today) is PanelHistoryPolicy.Replay.Stale)
    }
    return RecentActions(quick, entries)
  }

  /** The command of history entry [id], read again from the journal: never rebuilt from the text shown. */
  suspend fun command(id: String): PhoneCommand? = withContext(io) { PanelHistory.entry(app, id)?.command }

  /** The quick action [name]: its commands as stored in the routines. */
  suspend fun quick(name: String): List<PhoneCommand>? =
    withContext(io) { PanelHistory.quickActions(app).firstOrNull { it.name == name }?.commands }

  fun pin(id: String) = scope.launch {
    val message = withContext(io) {
      val command = PanelHistory.entry(app, id)?.command ?: return@withContext "Esa acción ya no está en el historial."
      when (val pin = PanelHistory.pin(app, command)) {
        is PanelHistory.Pin.Pinned -> "Fijada como «${pin.name}»."
        is PanelHistory.Pin.Refused -> pin.reason
      }
    }
    open(message)
  }

  fun unpin(name: String) = scope.launch {
    val removed = withContext(io) { PanelHistory.unpin(app, name) }
    open(if (removed) "Acceso rápido quitado." else "No se pudo quitar el acceso rápido.")
  }

  fun clear() = scope.launch {
    val cleared = withContext(io) { PanelHistory.clear(app) }
    open(if (cleared) "Historial borrado. Los accesos rápidos siguen." else "No se pudo borrar el historial.")
  }
}
