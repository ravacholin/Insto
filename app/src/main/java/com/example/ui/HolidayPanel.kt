package com.example.ui

import android.app.Application
import com.example.phone.HolidayAnswers
import com.example.phone.HolidayQuestion
import com.example.phone.HolidayStore
import com.example.phone.Holidays
import com.example.runCatchingCancellable
import com.example.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «¿Cuándo es el próximo feriado?» on the panel (1.58.0): the cached list ([HolidayStore]), refreshed first when it is
 * due within [HolidayStore.QUESTION_BUDGET_MILLIS]; one card, read aloud like any info card. No AI.
 */
internal class HolidayPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val generation: () -> Long,
  private val state: () -> FloatingAssistantState,
  private val show: (FloatingAssistantState) -> Unit,
  private val transition: (SessionState) -> Unit,
) {
  fun answer(question: HolidayQuestion) {
    val request = generation()
    show(state().copy(mode = FloatingMode.SENDING, status = "Buscando feriados…", error = null))
    scope.launch {
      val today = HolidayStore.today()
      val snapshot = withContext(Dispatchers.IO) {
        runCatchingCancellable { HolidayStore.fresh(app, HolidayStore.QUESTION_BUDGET_MILLIS) }.getOrNull()
      }
      if (generation() != request) return@launch
      val incomplete = snapshot?.incomplete(today.year) ?: true
      val source = Holidays.SOURCE + if (incomplete) " · puede estar incompleto" else ""
      val card = HolidayAnswers.answer(question, snapshot?.list.orEmpty(), today, incomplete, source)
      transition(SessionState.COMPLETED)
      show(state().copy(mode = FloatingMode.IDLE, text = "", transcript = null, status = card.spoken, answer = card, error = null))
    }
  }
}
