package com.example.clock

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.phone.LiveUpdateActions
import com.example.phone.LiveUpdatePlan
import com.example.phone.LiveUpdates
import com.example.phone.PhoneActionOutcome
import com.example.phone.SwallowedFailures
import com.example.ui.AssistPhases
import com.example.ui.NowStrip
import com.example.ui.NowStripSources
import com.example.ui.PhaseHaptic
import com.example.ui.components.TimerDigits
import com.example.ui.components.timerThread
import com.example.ui.playHapticNow
import com.example.ui.screens.PanelMotion
import com.example.ui.theme.Ash
import com.example.ui.theme.Button
import com.example.ui.theme.Ink
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.Paper
import com.example.ui.theme.PingAssistTheme
import com.example.ui.theme.TextButton
import com.example.ui.theme.isReducedMotion
import com.example.ui.theme.rememberReducedMotion
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 1.60.6, la hoja del reloj: a touch on the ongoing notification of a timer or of the stopwatch opens this translucent
 * sheet over the app the person was in, on what they touched ([ClockSheet]), with the notification's own controls
 * ([LiveUpdateActions]); the other timers and the stopwatch, if they run, in compact rows under it. Back (predictive),
 * a swipe down or a touch on the veil closes it, and the person is back where they were: its own task, out of the
 * recents, removed on close. Never over the lock screen: Android asks to unlock first, as with any notification.
 *
 * It follows the clock's store as it changes from anywhere (voice, the notification, the alarm) and the ringing
 * service's [TimerRingingService.CHANGED]; never polled. When the timer in focus rings, it closes and the ringing
 * screen takes over.
 */
class ClockSheetActivity : ComponentActivity() {
  private val target = mutableStateOf<ClockSheet.Target?>(null)
  private val shown = mutableStateOf<ClockSheet.Next.Show?>(null)
  private val notice = mutableStateOf<String?>(null)
  private val motion = PanelMotion()
  /** The id that the sheet's own «Cancelar» or «Poner en cero» is taking away: its absence needs no notice. */
  private var leaving: String? = null
  private var reads = 0
  private var last = Snapshot(emptyList(), emptySet(), emptySet())
  private val prefs by lazy { getSharedPreferences(LocalClockStore.FILE, Context.MODE_PRIVATE) }
  // Kept in a field: SharedPreferences holds its listeners weakly.
  private val storeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
  private val ringChanged = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = refresh()
  }

  private data class Snapshot(val clocks: List<NowStrip.Item>, val ringing: Set<String>, val stored: Set<String>)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )
    target.value = target(intent)
    setContent {
      PingAssistTheme {
        val view = LocalView.current
        val scope = rememberCoroutineScope()
        PredictiveBackHandler(enabled = !motion.closing) { events ->
          val reduced = isReducedMotion(this@ClockSheetActivity)
          var armed = false
          try {
            events.collect { event ->
              if (reduced) return@collect
              motion.back.snapTo(PanelMotion.easeBack(event.progress))
              AssistPhases.backThreshold(armed, event.progress)?.let {
                armed = it == PhaseHaptic.THRESHOLD_ON
                view.playHapticNow(it)
              }
            }
            close()
          } catch (cancelled: CancellationException) {
            scope.launch { motion.back.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized)) }
            throw cancelled
          }
        }
        LaunchedEffect(motion.closing) {
          if (!motion.closing) return@LaunchedEffect
          if (!isReducedMotion(this@ClockSheetActivity)) motion.exit.animateTo(1f, tween(InstoMotion.Medium, easing = InstoMotion.Exit))
          finishAndRemoveTask()
        }
        ClockSheetScreen(
          shown = shown.value,
          notice = notice.value,
          motion = motion,
          onAct = { item, action -> act(item, action) },
          onFocus = { item -> focus(item) },
          onDismiss = ::close,
        )
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    // Another notification touched while the sheet is open: the focus moves to it, the sheet stays.
    target(intent)?.let { target.value = it }
    leaving = null
    notice.value = null
    window.decorView.removeCallbacks(closeLater)
    // A close under way stops (its LaunchedEffect is cancelled) and the sheet comes back.
    if (motion.closing) {
      motion.closing = false
      lifecycleScope.launch { motion.exit.snapTo(0f) }
    }
    refresh()
  }

  override fun onStart() {
    super.onStart()
    prefs.registerOnSharedPreferenceChangeListener(storeChanged)
    ContextCompat.registerReceiver(this, ringChanged, IntentFilter(TimerRingingService.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    refresh()
  }

  override fun onStop() {
    prefs.unregisterOnSharedPreferenceChangeListener(storeChanged)
    runCatching { unregisterReceiver(ringChanged) }
    super.onStop()
  }

  private val closeLater = Runnable { close() }

  private fun close() {
    if (!motion.closing) motion.closing = true
  }

  /** Reads the clocks off the main thread; only the latest read is applied. */
  private fun refresh() {
    val read = ++reads
    val app = applicationContext
    thread(name = "insto-hoja-reloj") {
      val snapshot = runCatching {
        val stored = LocalClockController.timers(app)
        Snapshot(NowStripSources.clocks(app), stored.filter { it.state == LocalTimerState.RINGING }.map { it.id }.toSet(),
          stored.map { it.id }.toSet())
      }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull() ?: return@thread
      runOnUiThread { if (read == reads && !isDestroyed) { last = snapshot; apply() } }
    }
  }

  private fun apply() {
    val on = target.value ?: return close()
    when (val next = ClockSheet.next(last.clocks, on, last.ringing, last.stored, own = leaving == on.id)) {
      is ClockSheet.Next.Show -> {
        shown.value = next
        target.value = ClockSheet.target(next.focus)
        next.notice?.let { notice.value = it }
      }
      ClockSheet.Next.Ring -> close()
      ClockSheet.Next.Wait -> Unit
      is ClockSheet.Next.Close -> if (next.notice == null) close() else {
        notice.value = next.notice
        window.decorView.postDelayed(closeLater, NOTICE_BEFORE_CLOSE_MS)
      }
    }
  }

  private fun focus(item: NowStrip.Item) {
    target.value = ClockSheet.target(item)
    leaving = null
    notice.value = null
    apply()
  }

  /** The notification's button, the same function ([LiveUpdateActions.act]); then the notification follows. */
  private fun act(item: NowStrip.Item, action: LiveUpdatePlan.Action) {
    val view = window.decorView
    view.playHapticNow(PhaseHaptic.TICK)
    if (action == LiveUpdatePlan.Action.CANCEL || action == LiveUpdatePlan.Action.RESET) leaving = item.id
    val app = applicationContext
    thread(name = "insto-hoja-reloj-accion") {
      val result = runCatching { LiveUpdateActions.act(app, item.kind, action, item.detail.orEmpty()) }
        .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()
      LiveUpdates.publishNow(app)
      runOnUiThread {
        if (result == null || result.outcome == PhoneActionOutcome.REJECTED) view.playHapticNow(PhaseHaptic.LONG)
        refresh()
      }
    }
  }

  companion object {
    private const val EXTRA_KIND = "kind"
    private const val EXTRA_ID = "id"
    private const val EXTRA_DETAIL = "detail"
    /** How long «Ese temporizador ya terminó» stays when nothing else runs. */
    private const val NOTICE_BEFORE_CLOSE_MS = 1_400L

    /**
     * The content intent of [item]'s ongoing notification: immutable, with the item in its data and its own request
     * code, so two timers never share one.
     */
    fun intent(context: Context, item: NowStrip.Item): PendingIntent =
      PendingIntent.getActivity(context, ClockSheet.requestCode(item), Intent(context, ClockSheetActivity::class.java)
        .setData(Uri.fromParts(ClockSheet.SCHEME, ClockSheet.part(item), null))
        .putExtra(EXTRA_KIND, item.kind.name).putExtra(EXTRA_ID, item.id).putExtra(EXTRA_DETAIL, item.detail)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun target(intent: Intent?): ClockSheet.Target? {
      val kind = intent?.getStringExtra(EXTRA_KIND)?.let { runCatching { NowStrip.Kind.valueOf(it) }.getOrNull() } ?: return null
      val id = intent.getStringExtra(EXTRA_ID)?.takeIf { it.isNotBlank() } ?: return null
      return ClockSheet.Target(kind, id, intent.getStringExtra(EXTRA_DETAIL))
    }
  }
}

/** How dark the veil gets: the panel's (AssistOverlayScreen). */
private const val VEIL_ALPHA = 0.45f
/** A swipe down past this, or this fast, closes the sheet. */
private const val DISMISS_DRAG_DP = 96f
private const val DISMISS_VELOCITY_DP = 1_000f

/**
 * The sheet, anchored at the bottom over its own veil, as the panel draws it: it rises on the house curve, previews
 * back as the panel does, follows a finger down. The focus: what it is (small, Ash), its time large and rolling
 * ([TimerDigits], paused breathing) with the thread of what is left under it ([timerThread]), its state, and its
 * controls. The others: one compact row each; a touch brings it to the focus.
 */
@Composable
private fun ClockSheetScreen(
  shown: ClockSheet.Next.Show?,
  notice: String?,
  motion: PanelMotion,
  onAct: (NowStrip.Item, LiveUpdatePlan.Action) -> Unit,
  onFocus: (NowStrip.Item) -> Unit,
  onDismiss: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val reduced = rememberReducedMotion()
  val screen = LocalDensity.current
  val scope = rememberCoroutineScope()
  val entrance = remember { Animatable(if (reduced) 1f else 0f) }
  LaunchedEffect(Unit) { entrance.animateTo(1f, tween(InstoMotion.Long, easing = InstoMotion.Emphasized)) }
  val drag = remember { Animatable(0f) }
  val dismissPx = with(screen) { DISMISS_DRAG_DP.dp.toPx() }
  // 1.78.0: pushed up, the sheet resists (a quarter of the finger, 12 dp at most); pulled down past the line that closes
  // it, a touch says so, and another if it is brought back over it: letting go closes it only on the far side.
  val upLimit = with(screen) { 12.dp.toPx() }
  val dragState = rememberDraggableState { delta ->
    scope.launch { drag.snapTo(PanelMotion.sheetDrag(drag.value, delta, upLimit)) }
  }
  val view = androidx.compose.ui.platform.LocalView.current
  val beyond by remember { androidx.compose.runtime.derivedStateOf { drag.value > dismissPx } }
  var dragging by remember { mutableStateOf(false) }
  LaunchedEffect(beyond) {
    if (dragging) view.playHapticNow(if (beyond) com.example.ui.PhaseHaptic.THRESHOLD_ON else com.example.ui.PhaseHaptic.THRESHOLD_OFF)
  }
  val rise = with(screen) { 40.dp.toPx() }

  val items = shown?.let { listOf(it.focus) + it.others }.orEmpty()
  val clock = remember { mutableLongStateOf(System.currentTimeMillis()) }
  var now by clock
  val ticking = items.any { it.paused == null }
  LaunchedEffect(ticking, items) {
    while (ticking) {
      now = System.currentTimeMillis()
      delay((NowStrip.nextTick(items, now, 0L) - now).coerceAtLeast(1L))
    }
    now = System.currentTimeMillis()
  }

  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
    Box(Modifier.matchParentSize()
      .drawBehind {
        val leaving = (1f - motion.back.value) * (1f - motion.exit.value) * (1f - (drag.value / (dismissPx * 3f)).coerceIn(0f, 1f))
        drawRect(Ink, alpha = VEIL_ALPHA * leaving * entrance.value)
      }
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
      .testTag("clock_sheet_veil"))
    Surface(
      modifier = Modifier.navigationBarsPadding().padding(12.dp).widthIn(max = 560.dp).fillMaxWidth()
        .graphicsLayer {
          val p = entrance.value
          val back = motion.back.value
          val exit = motion.exit.value
          alpha = (p * 1.6f).coerceAtMost(1f) * (1f - exit)
          translationY = (1f - p) * rise + drag.value +
            (back * PanelMotion.BACK_DROP_DP + exit * PanelMotion.EXIT_DROP_DP) * density
          val scale = (0.97f + 0.03f * p) * (1f - (1f - PanelMotion.BACK_SCALE) * back) *
            (1f - (1f - PanelMotion.EXIT_SCALE) * exit)
          scaleX = scale
          scaleY = scale
          transformOrigin = TransformOrigin(0.5f, 1f)
        }
        .draggable(dragState, Orientation.Vertical, onDragStarted = {
          dragging = true
          view.playHapticNow(com.example.ui.PhaseHaptic.DRAG)
        }, onDragStopped = { velocity ->
          dragging = false
          if (drag.value > dismissPx || velocity > DISMISS_VELOCITY_DP * screen.density) onDismiss()
          else if (reduced) drag.snapTo(0f)
          else drag.animateTo(0f, InstoMotion.settle(stiffness = 900f), initialVelocity = velocity)
        })
        .testTag("clock_sheet"),
      shape = MaterialTheme.shapes.extraLarge,
      color = colors.surface,
      contentColor = colors.onSurface,
      border = BorderStroke(1.dp, colors.outline),
      tonalElevation = 0.dp,
      shadowElevation = 0.dp,
      onClick = {},
    ) {
      Column(Modifier.animateContentSize(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)).padding(16.dp)) {
        if (notice != null) {
          Text(notice, style = MaterialTheme.typography.bodySmall, color = Ash,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("clock_sheet_notice"))
          if (shown != null) Spacer(Modifier.height(12.dp))
        }
        if (shown != null) {
          Focus(shown.focus, now, { clock.longValue }, onAct)
          if (shown.others.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = colors.outlineVariant)
            Spacer(Modifier.height(4.dp))
            shown.others.forEach { item ->
              androidx.compose.runtime.key(item.id) { OtherRow(item, now, { clock.longValue }) { onFocus(item) } }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Focus(item: NowStrip.Item, now: Long, clock: () -> Long, onAct: (NowStrip.Item, LiveUpdatePlan.Action) -> Unit) {
  val state = ClockSheet.state(item)
  Column(Modifier.fillMaxWidth().testTag("clock_sheet_focus")) {
    Text(item.label, style = MaterialTheme.typography.titleSmall, color = Ash, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(8.dp))
    // One stable sentence for TalkBack, never the seconds; the thread of what is left at the bottom of the block.
    Box(Modifier.fillMaxWidth().timerThread(item, clock).padding(bottom = 12.dp)
      .clearAndSetSemantics { contentDescription = "${item.label}. $state" }) {
      TimerDigits(item, now, MaterialTheme.typography.displayLarge, Paper)
    }
    Spacer(Modifier.height(8.dp))
    Text(state, style = MaterialTheme.typography.bodyMedium, color = Ash)
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      ClockSheet.actions(item).forEachIndexed { index, action ->
        val modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("clock_sheet_${action.name.lowercase()}")
        val label = @Composable { Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        when {
          index == 0 -> Button(onClick = { onAct(item, action) }, modifier = modifier, content = { label() })
          action == LiveUpdatePlan.Action.CANCEL || action == LiveUpdatePlan.Action.RESET ->
            TextButton(onClick = { onAct(item, action) }, modifier = modifier, content = { label() })
          else -> OutlinedButton(onClick = { onAct(item, action) }, modifier = modifier, content = { label() })
        }
      }
    }
  }
}

@Composable
private fun OtherRow(item: NowStrip.Item, now: Long, clock: () -> Long, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
    .timerThread(item, clock).padding(horizontal = 4.dp)
    .clearAndSetSemantics {
      contentDescription = "${item.label}. ${ClockSheet.state(item)}"
      role = Role.Button
      onClick(label = "Ver") { onClick(); true }
    }
    .testTag("clock_sheet_other"), verticalAlignment = Alignment.CenterVertically) {
    Text(item.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f))
    TimerDigits(item, now, MaterialTheme.typography.bodyMedium, colors.onSurfaceVariant, Modifier.padding(start = 8.dp))
  }
}
