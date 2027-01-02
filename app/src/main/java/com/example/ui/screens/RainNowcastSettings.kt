package com.example.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.nowcast.NoticeGate
import com.example.phone.nowcast.NowcastExample
import com.example.phone.nowcast.NowcastHours
import com.example.phone.nowcast.NowcastLabText
import com.example.phone.nowcast.NowcastLog
import com.example.phone.nowcast.NowcastRecording
import com.example.phone.nowcast.NowcastRule
import com.example.phone.nowcast.NowcastState
import com.example.phone.nowcast.NowcastStatus
import com.example.phone.nowcast.NowcastText
import com.example.phone.nowcast.RainNowcastScheduler
import com.example.phone.nowcast.RainNowcastSettings
import com.example.phone.nowcast.RainStopRecord
import com.example.runCatchingCancellable
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import com.example.ui.PanelErrors
import com.example.ui.PanelFix
import com.example.ui.PhoneReadiness
import com.example.ui.components.CarbonTextField
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the section shows, read from disk at once. */
private data class NowcastView(val key: StoredKey.Status, val on: Boolean, val state: NowcastState, val log: NowcastLog, val now: Long,
  val recording: NowcastRecording, val status: NowcastStatus, val stopBlocked: Boolean)

/**
 * Ajustes › Sugerencias proactivas › Lluvia inminente (1.107.0): a trial, off by default. Since 1.126.0 it can be
 * on without a key of Rainbow, with the radar alone. Turning it on asks, one tap at a time, only for the permissions still missing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RainNowcastSettingsSection() {
  val context = LocalContext.current.applicationContext
  val settings = remember { RainNowcastSettings(context) }
  val scope = rememberCoroutineScope()
  var view by remember { mutableStateOf<NowcastView?>(null) }
  var hours by remember { mutableStateOf(settings.hours()) }
  var quiet by remember { mutableStateOf(settings.quietInScene()) }
  var radarConfirms by remember { mutableStateOf(settings.radarConfirms()) }
  var radarAlerts by remember { mutableStateOf(settings.radarAlerts()) }
  var stopAlerts by remember { mutableStateOf(settings.stopAlerts()) }
  var key by remember { mutableStateOf("") }
  var message by remember { mutableStateOf<String?>(null) }
  var logMessage by remember { mutableStateOf<String?>(null) }
  var other by remember { mutableIntStateOf(0) }
  var showing by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
  var exampleMessage by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }
  var revision by remember { mutableIntStateOf(0) }
  var asking by remember { mutableStateOf<List<PanelFix>>(emptyList()) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    asking = asking.drop(1)
    revision++
    // A notice that was blocked may go out now.
    scope.launch(Dispatchers.IO) { runCatching { RainNowcastScheduler.rearm(context) } }
  }
  fun ask(fix: PanelFix) {
    if (fix is PanelFix.Permission) permission.launch(fix.permission) else PhoneReadiness.open(context, fix)
  }
  fun missing() = listOf(PanelFix.Permission(Manifest.permission.POST_NOTIFICATIONS, "notificaciones"),
    PanelFix.Permission(PanelErrors.LOCATION, "ubicación"), PanelFix.LocationAlways).filter { !PhoneReadiness.met(context, it) }
  LaunchedEffect(revision) { if (revision > 0) asking.firstOrNull()?.let(::ask) }

  suspend fun load() {
    view = withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      NowcastView(settings.keyStatus(), settings.on(), RainNowcastScheduler.state(context), RainNowcastScheduler.log(context).expired(now), now,
        runCatching { RainNowcastScheduler.recording(context) }.getOrDefault(NowcastRecording()), RainNowcastScheduler.status(context, now),
        RainNowcastScheduler.gate(context, RainNowcastScheduler.STOP_CHANNEL) == NoticeGate.CHANNEL)
    }
  }
  // Also on the way back from Android's settings, where the channel may have been allowed: a blocked notice may go out now.
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    scope.launch {
      withContext(Dispatchers.IO) { runCatchingCancellable { RainNowcastScheduler.rearm(context) } }
      load()
    }
  }
  /** Runs [work] off the main thread and shows what it left. Null when it failed. */
  fun <T> run(show: (T?) -> Unit = {}, work: suspend () -> T) {
    if (busy) return
    busy = true
    scope.launch {
      try {
        show(withContext(Dispatchers.IO) { runCatchingCancellable { work() }.getOrNull() })
        load()
      } finally { busy = false }
    }
  }

  val shown = view
  val hasKey = shown?.key == StoredKey.Status.PRESENT
  SettingsSwitch("Lluvia inminente (prueba)", shown?.on == true, { on ->
    run(show = { done: Boolean? ->
      if (done == true && on) {
        asking = missing().filterIsInstance<PanelFix.Permission>()
        asking.firstOrNull()?.let(::ask)
      }
    }) { RainNowcastScheduler.setOn(context, on) }
  }, "Un aviso unos 15 minutos antes de que empiece a llover donde está el teléfono, otro si se larga fuerte mientras llueve, y un registro de cuántas veces acierta. " +
    "Pronóstico de Rainbow Weather (rainbow.ai): para consultarlo se le envían las coordenadas del teléfono, redondeadas a unos " +
    "100 metros, o las de tu localidad habitual si no hay ubicación. Lo compara con el radar argentino más cercano, al que no se le envía la ubicación.")

  SettingsGroupHeader("Clave de Rainbow Weather")
  SettingsDescription(when (shown?.key) {
    StoredKey.Status.PRESENT -> "Guardada, cifrada en el teléfono. Mientras esté, «¿Cuándo llueve?» y «¿Cuándo para?» también consultan a Rainbow, " +
      "aunque el aviso esté apagado: le envían las coordenadas del lugar, redondeadas a unos 100 metros."
    StoredKey.Status.UNREADABLE -> GroqKeyStore.UNREADABLE_MESSAGE
    StoredKey.Status.MISSING -> "Sin clave. Lluvia inminente funciona igual, solo con el radar: registra y responde preguntas, pero no avisa, salvo que enciendas «Avisar también solo con el radar»."
    null -> "…"
  })
  CarbonTextField(key, { key = it.trim().take(200) }, Modifier.fillMaxWidth().testTag("rainbow_key"), singleLine = true,
    label = { Text("Pegá la clave") })
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = {
      val value = key
      run(show = { done: Unit? -> message = if (done != null) "Clave guardada." else "No se pudo guardar."; if (done != null) key = "" }) {
        RainNowcastScheduler.saveKey(context, value)
      }
    }, enabled = key.length >= 16 && !busy) { Text("Guardar") }
    if (hasKey) OutlinedButton(onClick = {
      message = "Consultando…"
      run(show = { answer: String? -> message = answer ?: "No se pudo probar." }) { RainNowcastScheduler.probe(context) }
    }, enabled = !busy) { Text("Probar") }
    if (shown != null && shown.key != StoredKey.Status.MISSING) TextButton(onClick = {
      run(show = { done: Unit? -> message = if (done != null) "Clave borrada." else "No se pudo borrar." }) { RainNowcastScheduler.clearKey(context) }
    }) { Text("Borrar") }
  }
  message?.let { SettingsDescription(it) }
  if (shown == null) return
  val zone = ZoneId.systemDefault()
  if (hasKey || shown.on) {
    SettingsDescription(shown.status.headline)
    val lines = listOf(NowcastStatus.Line.ANSWERED, NowcastStatus.Line.NEXT, NowcastStatus.Line.ERROR)
    SettingsDescription(shown.status.lines.filter { it.first in lines }.joinToString("\n") { (line, text) -> "${line.label}: $text" })
  }

  if (shown.on) {
    Fixes(remember(revision, shown) { missing() }, ::ask)
    // Not through [run]: it lasts a while, and the rest of the page keeps working.
    fun show(example: suspend () -> String?) {
      showing?.cancel()
      exampleMessage = null
      showing = scope.launch {
        exampleMessage = withContext(Dispatchers.IO) { runCatchingCancellable { example() }.getOrElse { NowcastText.EXAMPLE_FAILED } }
      }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { show { RainNowcastScheduler.exampleLife(context) } }) { Text("Ver ejemplo") }
      TextButton(onClick = {
        val others = NowcastExample.OTHERS
        val next = others[other++ % others.size]
        show { RainNowcastScheduler.example(context, next) }
      }) { Text("Ver otro aviso") }
    }
    SettingsDescription("«Ver ejemplo» muestra una lluvia entera en medio minuto: el aviso, llueve, afloja y ya no llueve. " +
      "«Ver otro aviso» pasa por los demás: por parar, solo con el radar, se larga fuerte…")
    exampleMessage?.let { SettingsDescription(it) }
    SettingsGroupHeader("Horario")
    fun save(next: NowcastHours) { hours = next; scope.launch(Dispatchers.IO) { RainNowcastScheduler.setHours(context, next) } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      ClockField(hours.from, "Desde", "nowcast_from", Modifier.weight(1f)) { save(hours.copy(from = it)) }
      ClockField(hours.until, "Hasta", "nowcast_until", Modifier.weight(1f)) { save(hours.copy(until = it)) }
    }
    SettingsDescription("Fuera de este horario no avisa ni consulta por su cuenta. Lo que preguntes busca datos nuevos a cualquier hora, también del radar. " +
      "Con la misma hora en los dos, consulta todo el día.")
    SettingsSwitch("No avisar durante una escena", quiet, { on -> quiet = on; settings.setQuietInScene(on) },
      "La lluvia fuerte se avisa igual; si la escena activa No molestar, sin sonido. Los demás avisos esperan: si la escena termina antes de que llueva, " +
        "se muestran en ese momento. La predicción se registra igual y después se pregunta si llovió.")
    SettingsSwitch("Avisar cuando esté por parar", stopAlerts, { on ->
      stopAlerts = on
      scope.launch(Dispatchers.IO) { runCatching { RainNowcastScheduler.setStopAlerts(context, on) } }
    }, "Una vez por lluvia, con el sonido común del teléfono, si termina en 20 minutos o menos y después queda media hora seca o más, según Rainbow. " +
      "Durante una escena no sale, y después tampoco.")
    if (stopAlerts && shown.stopBlocked) SettingsDescription("En los ajustes de Android está bloqueada la categoría «${RainNowcastScheduler.STOP_CHANNEL_NAME}»: este aviso no se muestra.")

    SettingsGroupHeader("Radar")
    shown.status.line(NowcastStatus.Line.RADAR)?.let { SettingsDescription(it) }
    SettingsSwitch("Usar el radar para confirmar", radarConfirms, { on -> radarConfirms = on; settings.setRadarConfirms(on) },
      "Una lluvia débil se avisa enseguida, sin esperar la segunda consulta, si el radar también la prevé. Apagado, el radar solo registra. " +
        "Que el radar no vea lluvia nunca frena un aviso.")
    SettingsSwitch("Avisar también solo con el radar (experimental)", radarAlerts, { on -> radarAlerts = on; settings.setRadarAlerts(on) },
      "Avisa «según el radar» cuando solo un radar de calidad alta ve llegar lluvia, aunque Rainbow no la vea o no responda. " +
        NowcastLabText.radarAlone(shown.recording.versus[NowcastRule.RADAR]))
    SettingsDescription("Radar: SINARAME")
  }

  if (shown.on || shown.log.records.isNotEmpty()) {
    SettingsGroupHeader("Aciertos")
    SettingsDescription("Resultado según vos:")
    shown.log.sources().forEach { SettingsDescription(it) }
    shown.log.automatic()?.let { SettingsDescription(it) }
    SettingsDescription(shown.log.omissions())
    shown.log.causes()?.let { SettingsDescription(it) }
    SettingsDescription(shown.log.rest(shown.state.usage.at(LocalDate.now(zone)).monthCount))
    listOfNotNull(shown.log.byConfidence(), shown.log.byConfidence(NowcastLog.Judge.AUTO), shown.log.lead(), shown.log.timing(), shown.log.retractedSummary(), shown.log.heavierSummary(), RainStopRecord.summary(shown.log.stops), shown.log.noticeSummary(), shown.log.availability(LocalDate.now(zone)), shown.log.homeSummary(), shown.log.earlier())
      .forEach { SettingsDescription(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (shown.on) OutlinedButton(onClick = {
        run(show = { answer: String? -> logMessage = answer ?: "No se pudo anotar." }) { RainNowcastScheduler.omission(context) }
      }, enabled = !busy) { Text("Está lloviendo y no me avisó") }
      if (shown.log.records.isNotEmpty()) TextButton(onClick = {
        run(show = { done: Unit? -> logMessage = if (done != null) "Registro borrado." else "No se pudo borrar." }) { RainNowcastScheduler.clearLog(context) }
      }) { Text("Borrar el registro") }
    }
    logMessage?.let { SettingsDescription(it) }
  }
}
