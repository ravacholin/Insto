package com.example.ui.screens

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.ui.theme.HorizontalDivider
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.ProactiveScheduler
import com.example.phone.ProactiveSettings
import com.example.phone.RainAlertRules
import com.example.phone.RainSettings
import com.example.phone.SceneStore
import com.example.ui.PanelErrors
import com.example.ui.PanelFix
import com.example.ui.PhoneReadiness
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.FilterChip
import com.example.ui.theme.OutlinedButton
import java.util.Calendar

/**
 * Ajustes › Sugerencias proactivas (1.46.0): two switches, off by default. Turning one on asks, one tap at a time, only
 * for the permissions still missing (the fixes of 1.44.0, [PhoneReadiness]). Neither runs anything by itself: they
 * only notify, with Insto's own notifications.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProactiveSettingsSection() {
  val context = LocalContext.current.applicationContext
  val settings = remember { ProactiveSettings(context) }
  var scenesOn by remember { mutableStateOf(settings.scenesOn()) }
  var rainOn by remember { mutableStateOf(settings.rainOn()) }
  var rain by remember { mutableStateOf(settings.rain()) }
  var holidaysOn by remember { mutableStateOf(settings.holidaysOn()) }
  var holidayMinute by remember { mutableIntStateOf(settings.holidayMinute()) }
  var workdayOn by remember { mutableStateOf(settings.workdayAlarmOn()) }
  var revision by remember { mutableIntStateOf(0) }
  // A permission asked in place: when it comes back, the next one missing is asked, until none is left.
  var asking by remember { mutableStateOf<List<PanelFix>>(emptyList()) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    revision++
    asking = asking.drop(1).filter { !PhoneReadiness.met(context, it) }
  }
  fun ask(fix: PanelFix) {
    if (fix is PanelFix.Permission) permission.launch(fix.permission) else PhoneReadiness.open(context, fix)
  }
  fun start(fixes: List<PanelFix>) {
    asking = fixes.filter { it is PanelFix.Permission }
    asking.firstOrNull()?.let(::ask)
  }
  // The next permission of the queue, once the previous one answered.
  androidx.compose.runtime.LaunchedEffect(revision) { if (revision > 0) asking.firstOrNull()?.let(::ask) }
  fun changed() = ProactiveScheduler.signal(context)

  SettingsDescription("Insto te propone o te avisa con una notificación; nunca hace nada solo, ni manda WhatsApp, ni " +
    "escribe en la bitácora o en ${com.example.phone.AgentIdentity.current}.")
  SettingsSwitch("Sugerir escenas", scenesOn, { on ->
    scenesOn = on
    settings.setScenes(on)
    changed()
    if (on) start(missing(context, scenes = true))
  }, "Al llegar a casa o al trabajo, o cuando empieza un evento tuyo; se configura en cada escena (Ajustes › Escenas).")
  if (scenesOn) {
    val configured = remember(revision) { runCatching { SceneStore(context).read().count { !it.suggest.isEmpty } }.getOrDefault(0) }
    if (configured == 0) SettingsDescription("Ninguna escena tiene «Sugerirla cuando…» todavía.")
    SettingsDescription("Hasta 3 sugerencias por día, nunca entre las 23:00 y las 7:00.")
    Fixes(remember(revision) { missing(context, scenes = true) }, ::ask)
  }
  HorizontalDivider()
  SettingsSwitch("Aviso de lluvia", rainOn, { on ->
    rainOn = on
    settings.setRain(on)
    changed()
    if (on) start(missing(context, scenes = false))
  }, "«Llevá paraguas» a la mañana, si llueve mientras estás afuera. Usa la localidad del pronóstico (Ajustes › SMN y clima).")
  if (rainOn) {
    Fixes(remember(revision) { missing(context, scenes = false) }, ::ask)
    fun save(next: RainSettings) { rain = next; settings.saveRain(next); changed() }
    SettingsGroupHeader("Hora del aviso")
    ClockField(rain.alertMinute, "Hora (por ejemplo, 7:30)", "proactive_rain_time") { save(rain.copy(alertMinute = it)) }
    SettingsGroupHeader("Días")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      DAYS.forEach { (day, label) ->
        FilterChip(selected = day in rain.days, label = { Text(label) }, onClick = {
          val days = if (day in rain.days) rain.days - day else rain.days + day
          if (days.isNotEmpty()) save(rain.copy(days = days))
        })
      }
    }
    SettingsGroupHeader("Afuera")
    SettingsDescription("La franja en que estás fuera de casa: cuenta la lluvia de esas horas.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      ClockField(rain.outFrom, "Desde", "proactive_rain_from", Modifier.weight(1f)) { save(rain.copy(outFrom = it)) }
      ClockField(rain.outUntil, "Hasta", "proactive_rain_until", Modifier.weight(1f)) { save(rain.copy(outUntil = it)) }
    }
    if (rain.outUntil <= rain.outFrom) SettingsDescription("«Hasta» tiene que ser después de «Desde».")
    SettingsGroupHeader("Probabilidad mínima")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      RainSettings.THRESHOLDS.forEach { value ->
        FilterChip(selected = rain.threshold == value, onClick = { save(rain.copy(threshold = value)) }, label = { Text("$value %") })
      }
    }
    SettingsDescription("Un aviso por día como mucho. Si el teléfono estaba apagado a esa hora, avisa al prenderse solo " +
      "si todavía no empezó la franja «afuera».")
  }
  HorizontalDivider()
  // 1.107.0: a trial of its own, apart from the morning notice above.
  RainNowcastSettingsSection()
  HorizontalDivider()
  // 1.58.0: the evening before a holiday with an alarm set; on by default.
  SettingsSwitch("Feriados", holidaysOn, { on ->
    holidaysOn = on
    settings.setHolidays(on)
    changed()
    if (on) start(missing(context, scenes = false))
  }, "La noche anterior a un feriado o día no laborable, si tenés una alarma para ese día: «Mañana es feriado y tenés una " +
    "alarma a las 7:00». Nunca cambia la alarma. Lista de ArgentinaDatos, actualizada una vez por semana.")
  // 1.61.0: the reverse, the evening before a working day without an alarm; off by default, at the same time.
  SettingsSwitch("Día laborable sin alarma", workdayOn, { on ->
    workdayOn = on
    settings.setWorkdayAlarm(on)
    changed()
    if (on) start(missing(context, scenes = false))
  }, "La noche anterior a un día laborable (de lunes a viernes, sin feriado ni día no laborable), si no tenés ninguna " +
    "alarma para ese día: «Mañana es día laborable y no tenés ninguna alarma puesta». Nunca pone la alarma.")
  if (holidaysOn || workdayOn) {
    Fixes(remember(revision) { missing(context, scenes = false) }, ::ask)
    SettingsGroupHeader("Hora del aviso de feriados")
    ClockField(holidayMinute, "Hora (por ejemplo, 21:00)", "proactive_holiday_time") {
      holidayMinute = it
      settings.setHolidayMinute(it)
      changed()
    }
    SettingsDescription("Un aviso por día como mucho. Vale también para el aviso de día laborable sin alarma.")
  }
}

/** The fixes still missing, each a one-tap button with the panel's own labels. */
@Composable
internal fun Fixes(fixes: List<PanelFix>, onFix: (PanelFix) -> Unit) {
  if (fixes.isEmpty()) return
  SettingsDescription("Falta un permiso para avisarte.")
  fixes.forEach { fix -> OutlinedButton(onClick = { onFix(fix) }) { Text(PanelErrors.label(fix)) } }
}

/** «7:30» or «07:30»; any other text is kept on screen until it reads as a time. */
@Composable
internal fun ClockField(minute: Int, label: String, tag: String, modifier: Modifier = Modifier.fillMaxWidth(), onTime: (Int) -> Unit) {
  var text by remember(minute) { mutableStateOf(RainAlertRules.clock(minute)) }
  CarbonTextField(text, { value ->
    text = value.filter { it.isDigit() || it == ':' }.take(5)
    parseClock(text)?.let { if (it != minute) onTime(it) }
  }, modifier.testTag(tag), singleLine = true, label = { Text(label) },
    isError = parseClock(text) == null)
}

internal fun parseClock(text: String): Int? {
  val match = Regex("^(\\d{1,2}):(\\d{2})$").find(text.trim()) ?: return null
  val hour = match.groupValues[1].toInt()
  val minute = match.groupValues[2].toInt()
  return if (hour in 0..23 && minute in 0..59) hour * 60 + minute else null
}

/** Only what is missing: notifications always; for scenes, the calendar and the location their triggers use. */
private fun missing(context: Context, scenes: Boolean): List<PanelFix> {
  val fixes = ArrayList<PanelFix>()
  fixes += PanelFix.Permission(Manifest.permission.POST_NOTIFICATIONS, "notificaciones")
  if (scenes) {
    val defined = runCatching { SceneStore(context).read() }.getOrDefault(emptyList())
    if (defined.any { it.suggest.keywords.isNotEmpty() }) fixes += PanelFix.Permission(PanelErrors.CALENDAR, "calendario")
    if (defined.any { it.suggest.places.isNotEmpty() }) {
      fixes += PanelFix.Permission(PanelErrors.LOCATION, "ubicación")
      fixes += PanelFix.LocationAlways
    }
  }
  return fixes.filter { !PhoneReadiness.met(context, it) }
}

private val DAYS = listOf(Calendar.MONDAY to "L", Calendar.TUESDAY to "M", Calendar.WEDNESDAY to "X", Calendar.THURSDAY to "J",
  Calendar.FRIDAY to "V", Calendar.SATURDAY to "S", Calendar.SUNDAY to "D")
