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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The panel's compact list of recent actions and quick actions, as shown. Null in the panel's state while closed. */
data class RecentActions(
  val quick: List<Quick>,
  val entries: List<Item>,
  val message: String? = null,
  /**
   * Why nothing can run now (a request in progress, a draft, a confirmation), or null when a tap runs. Set by the view
   * model from the same rule its execution checks ([MainViewModel.structuredBlock]); never decided by the screen.
   */
  val blocked: String? = null,
) {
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
  /**
   * Each opening of the history is one generation; closing starts another. A load, a pin or a deletion that ends
   * after its generation changed is dropped: a late result never reopens a closed history nor replaces a newer one.
   */
  private var generation = 0L
  private var open = false
  private var loading: Job? = null
  /** The last list shown, so a message or a refresh keeps it while the next load runs. */
  private var shown: RecentActions? = null

  /** The open history's generation, or null while closed: a tap carries it across its suspensions. */
  fun token(): Long? = generation.takeIf { open }

  /** Whether [token] is still the history on screen (nothing closed or reopened it meanwhile). */
  fun isCurrent(token: Long): Boolean = open && token == generation

  fun open(message: String? = null) {
    if (!open) { open = true; generation++ }
    reload(message)
  }

  /** A short message on the open history, without reloading it; nothing when it is closed. */
  fun note(message: String) {
    if (!open) return
    shown?.let { publish(it.copy(message = message)) } ?: reload(message)
  }

  fun close() {
    loading?.cancel()
    loading = null
    open = false
    generation++
    shown = null
    show(null)
  }

  /** Loads again for the open history; the previous load, if any, is cancelled and its result ignored. */
  private fun reload(message: String? = null) {
    val token = generation
    loading?.cancel()
    loading = scope.launch {
      val loaded = withContext(io) { load() }
      if (isCurrent(token)) publish(loaded.copy(message = message))
    }
  }

  private fun publish(recent: RecentActions) {
    shown = recent
    show(recent)
  }

  private fun load(): RecentActions {
    val now = clock()
    val routines = PanelHistory.quickActions(app)
    val quick = routines.map { RecentActions.Quick(it.name) }
    val pinned = routines.mapNotNull { it.commands.singleOrNull() }.toSet()
    val entries = PanelHistory.recent(app).map { entry ->
      RecentActions.Item(entry.id, entry.summary, RecentActionsText.time(entry.at, now), ResultCardText.title(entry.verdict),
        failed = entry.verdict == OutcomeVerdict.NOT_ACHIEVED,
        canPin = PanelHistoryPolicy.pinnable(entry.command) && entry.command !in pinned,
        stale = PanelHistoryPolicy.stale(entry.command, now))
    }
    return RecentActions(quick, entries)
  }

  /** The command of history entry [id], read again from the journal: never rebuilt from the text shown. */
  suspend fun command(id: String): PhoneCommand? = withContext(io) { PanelHistory.entry(app, id)?.command }

  /** The quick action [name]: its commands as stored in the routines. */
  suspend fun quick(name: String): List<PhoneCommand>? =
    withContext(io) { PanelHistory.quickActions(app).firstOrNull { it.name == name }?.commands }

  /**
   * A change to the history or the quick actions: written off the main thread, then the open history is reloaded
   * with [done]'s message, only if it is still the same opening. Closed meanwhile, the change is kept and nothing
   * is shown.
   */
  private fun change(done: suspend () -> String) {
    val token = token() ?: return
    scope.launch {
      val message = done()
      if (isCurrent(token)) reload(message)
    }
  }

  fun pin(id: String) = change {
    withContext(io) {
      val command = PanelHistory.entry(app, id)?.command ?: return@withContext "Esa acción ya no está en el historial."
      when (val pin = PanelHistory.pin(app, command)) {
        is PanelHistory.Pin.Pinned -> "Fijada como «${pin.name}»."
        is PanelHistory.Pin.Refused -> pin.reason
      }
    }
  }

  fun unpin(name: String) = change {
    if (withContext(io) { PanelHistory.unpin(app, name) }) "Acceso rápido quitado." else "No se pudo quitar el acceso rápido."
  }

  fun clear() = change {
    if (withContext(io) { PanelHistory.clear(app) }) "Historial borrado. Los accesos rápidos siguen." else "No se pudo borrar el historial."
  }
}
