package com.example.clock

import com.example.phone.LiveUpdatePlan
import com.example.ui.NowStrip
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 1.60.6, la hoja del reloj: what [ClockSheetActivity] shows when the person touches the ongoing notification of a timer
 * or of the stopwatch. Pure: from the item touched and what runs now, which one is in focus, the others, and a short
 * notice when the one touched is no longer there.
 */
object ClockSheet {
  /** The scheme of the notification's content intent; the item goes in its data, so two timers never share one. */
  const val SCHEME = "insto-clock-sheet"

  const val GONE_TIMER = "Ese temporizador ya terminó"
  const val GONE_STOPWATCH = "El cronómetro ya está en cero"

  /** What the sheet is on: the strip's [kind], its [id] (`timer:<id>`, `stopwatch`) and its [detail] (the timer's id). */
  data class Target(val kind: NowStrip.Kind, val id: String, val detail: String?)

  /** Only a timer's and the stopwatch's notifications open the sheet; scenes and modes open what they opened. */
  fun opens(kind: NowStrip.Kind): Boolean = kind == NowStrip.Kind.TIMER || kind == NowStrip.Kind.STOPWATCH

  fun target(item: NowStrip.Item) = Target(item.kind, item.id, item.detail)

  /** The data's scheme-specific part, «TIMER/timer:…»: one per item. */
  fun part(item: NowStrip.Item): String = "${item.kind.name}/${item.id}"

  /** One request code per item, besides the data. */
  fun requestCode(item: NowStrip.Item): Int = part(item).hashCode()

  /** The focus's controls: the notification's own actions, the same [LiveUpdatePlan.Action] and the same path. */
  fun actions(item: NowStrip.Item): List<LiveUpdatePlan.Action> {
    val toggle = if (item.paused != null) LiveUpdatePlan.Action.RESUME else LiveUpdatePlan.Action.PAUSE
    return when (item.kind) {
      NowStrip.Kind.TIMER -> listOf(toggle, LiveUpdatePlan.Action.ADD_MINUTE, LiveUpdatePlan.Action.CANCEL)
      NowStrip.Kind.STOPWATCH -> listOf(toggle, LiveUpdatePlan.Action.RESET)
      else -> emptyList()
    }
  }

  /** The line under the focus's time, stable between ticks: «Pausado», «Termina a las 18:40», «En marcha». */
  fun state(item: NowStrip.Item, zone: TimeZone = TimeZone.getDefault()): String = when {
    item.paused != null -> "Pausado"
    item.kind == NowStrip.Kind.TIMER -> Calendar.getInstance(zone).apply { timeInMillis = item.until }
      .let { "Termina a las %d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
    else -> "En marcha"
  }

  sealed interface Next {
    /** [focus] large, with its controls; [others] in compact rows; [notice] when the one touched went. */
    data class Show(val focus: NowStrip.Item, val others: List<NowStrip.Item>, val notice: String? = null) : Next
    /** The timer in focus rings: the ringing screen takes over and the sheet closes. */
    data object Ring : Next
    /** The timer in focus reached zero and its alarm has not arrived yet: the sheet stays as it is. */
    data object Wait : Next
    /** Nothing runs any more: [notice] for a moment (null: at once), then the sheet closes. */
    data class Close(val notice: String?) : Next
  }

  /**
   * [clocks]: the timers and the stopwatch as [com.example.ui.NowStripSources.clocks] reads them. [ringing]: the ids of
   * the timers that ring; [stored]: the ids of every timer in the store (running past its end included). [own]: the
   * one in focus went by the sheet's own «Cancelar» or «Poner en cero», so no notice.
   */
  fun next(clocks: List<NowStrip.Item>, target: Target, ringing: Set<String>, stored: Set<String>, own: Boolean = false): Next {
    val shown = clocks.filter { opens(it.kind) }
    shown.firstOrNull { it.id == target.id }?.let { focus -> return Next.Show(focus, shown - focus) }
    if (target.kind == NowStrip.Kind.TIMER && target.detail != null) {
      if (target.detail in ringing) return Next.Ring
      if (target.detail in stored) return Next.Wait
    }
    val notice = if (own) null else if (target.kind == NowStrip.Kind.STOPWATCH) GONE_STOPWATCH else GONE_TIMER
    val first = shown.firstOrNull() ?: return Next.Close(notice)
    return Next.Show(first, shown - first, notice)
  }
}
