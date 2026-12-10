package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.phone.DayBriefing
import com.example.phone.InfoAnswer
import com.example.ui.AssistPhase
import com.example.ui.NowStrip
import com.example.ui.components.AnswerCard
import com.example.ui.theme.PingAssistTheme
import java.time.LocalDate
import java.time.ZoneId

/*
 * Insto Main 1.66.0: representative states of its own pieces, debug-only (ui-tooling is a debug dependency). Nothing
 * here reads Android data or the view model: fixed samples.
 */

private val zone: ZoneId = ZoneId.of("America/Argentina/Buenos_Aires")
private val today: LocalDate = LocalDate.of(2026, 12, 10)
private val noon = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

private fun at(hour: Int, minute: Int = 0) = today.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

private val sources = DayBriefing.Sources(
  agenda = DayBriefing.Agenda.Events(listOf(
    DayBriefing.Event(1, "Clase B1.2 · Subjuntivo", at(11), at(13)),
    DayBriefing.Event(2, "Reunión de coordinación", at(15), at(16)),
    DayBriefing.Event(3, "Turno médico", at(18, 30), at(19)),
    DayBriefing.Event(4, "Cena con Sofi", at(21), at(23)),
  )),
  nextAlarm = at(23, 30),
)

private val running = listOf(
  NowStrip.Item("timer:1", NowStrip.Kind.TIMER, "Pasta", noon + 4 * 60_000L, totalMs = 9 * 60_000L),
  NowStrip.stopwatch(running = true, elapsed = 12 * 60_000L + 3_000L, now = noon),
  NowStrip.Item("mode:1", NowStrip.Kind.MODE, "No molestar", at(13, 30)),
  NowStrip.Item("reminder:1", NowStrip.Kind.PLACE_REMINDER, "Comprar yerba al llegar a casa", at(23)),
)

@Composable
private fun Frame(content: @Composable () -> Unit) = PingAssistTheme {
  Column(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
}

@Preview(name = "HOY · lo próximo", widthDp = 400, heightDp = 360)
@Composable
private fun AgendaPreview() = Frame {
  Text(InicioText.dayKicker(today), style = MaterialTheme.typography.labelMedium, color = InicioInk.secondary)
  Text("10", style = inicioDayNumberStyle(inicioDayNumberSize(400, 1f)), color = InicioInk.primary)
  AgendaRows(InicioAgenda.build(sources, today, zone, noon), InicioAgenda.hidden(sources, today, zone, noon)) {}
}

@Preview(name = "HOY · pantalla estrecha", widthDp = 320, heightDp = 360)
@Composable
private fun NarrowPreview() = Frame {
  Text("10", style = inicioDayNumberStyle(inicioDayNumberSize(320, 1f)), color = InicioInk.primary)
  AgendaRows(InicioAgenda.build(sources, today, zone, noon, 2), 2) {}
}

@Preview(name = "HOY · texto al 200 %", widthDp = 360, heightDp = 420, fontScale = 2f)
@Composable
private fun LargeTextPreview() = Frame {
  Text("10", style = inicioDayNumberStyle(inicioDayNumberSize(360, 2f)), color = InicioInk.primary)
  AgendaRows(InicioAgenda.build(sources, today, zone, noon, 2), 0) {}
}

@Preview(name = "AHORA · actividades simultáneas", widthDp = 400, heightDp = 520)
@Composable
private fun NowPreview() = Frame {
  InicioNowPanel(running, enabled = true, onAct = {}, onOpen = {})
}

@Preview(name = "Navegación inferior", widthDp = 400, heightDp = 100)
@Composable
private fun NavPreview() = Frame {
  InicioBottomNav(InicioTab.entries.map { it.label }, selected = 1, position = { 1f }, tag = { "tab$it" },
    onSelect = {}, badges = { if (it == 0) 2 else 0 })
}

@Preview(name = "Navegación inferior · estrecha", widthDp = 320, heightDp = 90)
@Composable
private fun NavNarrowPreview() = Frame {
  InicioBottomNav(InicioTab.entries.map { it.label }, selected = 0, position = { 0f }, tag = { "tab$it" },
    onSelect = {}, badges = { 0 }, compact = true)
}

@Preview(name = "Compositor · estados", widthDp = 400, heightDp = 420)
@Composable
private fun ComposerPreview() = Frame {
  ComposerState.entries.forEach { state ->
    InicioComposerLine(state, level = { 0.6f }, reduced = false)
  }
}

@Preview(name = "Compositor · teclado abierto (escribiendo)", widthDp = 400, heightDp = 80)
@Composable
private fun ComposerTypingPreview() = Frame {
  InicioComposerLine(ComposerState.of(null, typed = true, focused = true), level = { 0f }, reduced = false)
}

@Preview(name = "Compositor · movimiento reducido", widthDp = 400, heightDp = 80)
@Composable
private fun ComposerReducedPreview() = Frame {
  InicioComposerLine(ComposerState.of(AssistPhase.LISTENING, typed = false, focused = false), level = { 0.7f }, reduced = true)
}

@Preview(name = "Compositor · error", widthDp = 400, heightDp = 80)
@Composable
private fun ComposerErrorPreview() = Frame {
  InicioComposerLine(ComposerState.of(AssistPhase.ERROR, typed = false, focused = false), level = { 0f }, reduced = false)
}

@Preview(name = "Consulta · respuesta extensa", widthDp = 400, heightDp = 720)
@Composable
private fun LongAnswerPreview() = Frame {
  AnswerCard(InfoAnswer.text("Tu agenda", (1..14).joinToString("\n") { "Línea $it de una respuesta extensa que ocupa la superficie." }),
    onClose = {})
}
