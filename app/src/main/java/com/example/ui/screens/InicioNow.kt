package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.carbonWell
import com.example.ui.NowStrip
import com.example.ui.components.TimerDigits
import com.example.ui.theme.Steel
import com.example.ui.theme.TextButton
import kotlinx.coroutines.delay
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/**
 * AHORA as an instrument panel (1.66.0, Insto Main only): one instrument per thing running, in the order
 * [NowStrip.build] gives (what ends first). A timer or the stopwatch shows its digits big in mono and, a timer, a
 * linear progress of what is left; a temporary mode or a scene, until when and how much is left; a reminder, its text.
 * Each has its direct control on the right (the same [onAct] as the strip: cancel, pause, end now) and touching the
 * rest opens it ([onOpen]: the clock sheet, the reminders).
 *
 * Per-second work stays inside each running instrument ([rememberSecondClock]): the section, HOY and the list never
 * recompose with the seconds; the progress line reads the clock only while drawing.
 */
@Composable
internal fun InicioNowPanel(
  items: List<NowStrip.Item>,
  enabled: Boolean,
  onAct: (NowStrip.Item) -> Unit,
  onOpen: (NowStrip.Item) -> Unit,
  modifier: Modifier = Modifier,
) {
  // 1.82.0 (Carbon Main): each instrument is a readout sunk into the page (Carbon's well), a step apart.
  Column(modifier.fillMaxWidth().testTag("inicio_now_panel"),
    verticalArrangement = Arrangement.spacedBy(InicioSpacing.compact)) {
    items.forEach { item ->
      key(item.id) { Instrument(item, enabled, onAct, onOpen) }
    }
  }
}

/** One instrument: a hairline over it, its kind in mono, its reading and its control. */
@Composable
private fun Instrument(item: NowStrip.Item, enabled: Boolean, onAct: (NowStrip.Item) -> Unit, onOpen: (NowStrip.Item) -> Unit) {
  val type = MaterialTheme.typography
  val ticking = item.kind == NowStrip.Kind.TIMER && item.paused == null ||
    item.kind == NowStrip.Kind.STOPWATCH && item.since != null
  val clock = rememberSecondClock(ticking)
  val opens = InicioNow.opens(item.kind)
  Column(Modifier.fillMaxWidth().carbonWell(com.example.ui.theme.InstoCarbon.field)
    .padding(start = InicioSpacing.row + InicioSpacing.inline, end = InicioSpacing.inline, top = InicioSpacing.compact)
    .testTag("now_row")) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(
        Modifier.weight(1f).heightIn(min = 48.dp)
          .then(if (opens) Modifier.clickable(role = Role.Button, onClickLabel = InicioNow.openLabel(item.kind)) { onOpen(item) }
            else Modifier)
          .semantics(mergeDescendants = true) {}
          .testTag("inicio_now_open"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        // 1.78.0, Carbon Alive: the kicker carries the mark of a send still on its way, or of a stale reading.
        Row(verticalAlignment = Alignment.CenterVertically) {
          com.example.ui.CarbonActivity.ofNow(item)?.let {
            com.example.ui.components.CarbonGlyph(it, Modifier.padding(end = 6.dp), size = 12.dp, color = InicioInk.secondary)
          }
          Text(InicioNow.kicker(item), style = type.labelSmall, color = InicioInk.meta, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        }
        when (item.kind) {
          NowStrip.Kind.TIMER, NowStrip.Kind.STOPWATCH -> {
            // Stable for TalkBack: what it is and whether it is paused, never the seconds.
            InstrumentDigits(item, clock)
          }
          NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> {
            Text(InicioNow.reading(item, ZoneId.systemDefault()), style = type.headlineSmall, color = InicioInk.primary,
              maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
          else -> Text(NowStrip.rowText(item, System.currentTimeMillis()), style = type.titleMedium,
            color = InicioInk.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        InicioNow.detail(item, System.currentTimeMillis())?.let {
          Text(it, style = type.labelSmall, color = InicioInk.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
      }
      TextButton(onClick = { onAct(item) }, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag("inicio_now_act")) {
        Text(InicioNow.control(item))
      }
    }
    if (item.kind == NowStrip.Kind.TIMER && item.totalMs != null) ProgressLine(item, clock)
    else androidx.compose.foundation.layout.Spacer(Modifier.height(InicioSpacing.compact))
  }
}

/** The digits alone read the clock, so only they recompose on each second. */
@Composable
private fun InstrumentDigits(item: NowStrip.Item, clock: State<Long>) {
  TimerDigits(item, clock.value, InicioInstrumentDigits, InicioInk.primary,
    Modifier.clearAndSetSemantics { contentDescription = InicioNow.spoken(item) })
}

/** A timer's linear progress: 1 dp in Steel, what is left in 2 dp of onSurface over it. Read only while drawing. */
@Composable
private fun ProgressLine(item: NowStrip.Item, clock: State<Long>) {
  val ink = MaterialTheme.colorScheme.onSurface
  Canvas(Modifier.fillMaxWidth().height(10.dp).clearAndSetSemantics {}) {
    val y = size.height - 3.dp.toPx()
    drawRect(Steel, Offset(0f, y), Size(size.width, 1.dp.toPx()))
    val left = NowStrip.left(item, clock.value) ?: return@Canvas
    drawRect(ink, Offset(0f, y - 0.5.dp.toPx()), Size(size.width * left, 2.dp.toPx()))
  }
}

/** A clock that ticks on each second only while [ticking]; its readers are the instrument's digits and line. */
@Composable
internal fun rememberSecondClock(ticking: Boolean): State<Long> {
  val clock = remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(ticking) {
    clock.longValue = System.currentTimeMillis()
    while (ticking) {
      val now = System.currentTimeMillis()
      clock.longValue = now
      delay(1_000L - now % 1_000L)
    }
  }
  return clock
}

/** The words of AHORA's instruments: pure, so they are tested on the JVM. */
internal object InicioNow {
  fun opens(kind: NowStrip.Kind): Boolean = when (kind) {
    NowStrip.Kind.TIMER, NowStrip.Kind.STOPWATCH, NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> true
    else -> false
  }

  fun openLabel(kind: NowStrip.Kind): String = when (kind) {
    NowStrip.Kind.TIMER -> "Abrir el temporizador"
    NowStrip.Kind.STOPWATCH -> "Abrir el cronómetro"
    else -> "Ver recordatorios"
  }

  /** «TEMPORIZADOR · PASTA», «CRONÓMETRO · PAUSADO», «MODO», «RECORDATORIO · LUGAR». */
  fun kicker(item: NowStrip.Item): String = freshKicker(item) + if (item.stale) " · SIN ACTUALIZAR" else ""

  private fun freshKicker(item: NowStrip.Item): String {
    val upper = { text: String -> text.uppercase(Locale.forLanguageTag("es")) }
    return when (item.kind) {
      NowStrip.Kind.TIMER -> listOfNotNull("TEMPORIZADOR", item.label.takeIf { it.isNotBlank() && !it.equals("Timer", true) }
        ?.let(upper), "PAUSADO".takeIf { item.paused != null }).joinToString(" · ")
      NowStrip.Kind.STOPWATCH -> listOfNotNull("CRONÓMETRO", "PAUSADO".takeIf { item.paused != null }).joinToString(" · ")
      NowStrip.Kind.MODE -> "MODO · " + upper(item.label)
      NowStrip.Kind.SCENE -> "ESCENA · " + upper(item.label)
      NowStrip.Kind.PENDING -> "PENDIENTE"
      NowStrip.Kind.OUTBOX -> "EN COLA"
      NowStrip.Kind.DOT_REQUEST -> "PEDIDO · " + upper(com.example.phone.AgentIdentity.current)
      NowStrip.Kind.PLACE_REMINDER -> "RECORDATORIO · LUGAR"
      NowStrip.Kind.STATE_REMINDER -> "RECORDATORIO · ESTADO"
    }
  }

  /** A mode's or scene's reading: «hasta 18:30», «hasta que llegues a casa», «activa». */
  fun reading(item: NowStrip.Item, zone: ZoneId): String = when {
    item.condition != null -> "hasta que ${item.condition}"
    item.until == NowStrip.OPEN_ENDED -> "activa"
    else -> "hasta " + InicioText.clock(item.until, zone)
  }

  /** Under the reading: what is left of a mode («quedan 42 min»), or why its condition cannot be watched. */
  fun detail(item: NowStrip.Item, now: Long): String? = item.blind ?: when (item.kind) {
    NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> item.until.takeIf { it != NowStrip.OPEN_ENDED && it > now }?.let { until ->
      val minutes = ((until - now) + 59_999) / 60_000
      if (minutes < 60) "quedan $minutes min" else "quedan ${minutes / 60} h ${minutes % 60} min"
    }
    else -> null
  }

  fun control(item: NowStrip.Item): String = when (item.kind) {
    NowStrip.Kind.TIMER -> "Cancelar"
    NowStrip.Kind.STOPWATCH -> if (item.since != null) "Pausar" else "Seguir"
    NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> "Terminar"
    NowStrip.Kind.PENDING -> "Enviar ahora"
    NowStrip.Kind.OUTBOX -> "Reintentar"
    NowStrip.Kind.DOT_REQUEST -> "Actualizar"
    NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> "Pausar"
  }

  /** What TalkBack reads for a timer or the stopwatch: stable, no seconds. */
  fun spoken(item: NowStrip.Item): String = NowStrip.rowText(item, 0L, TimeZone.getDefault())
}
