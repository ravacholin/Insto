package com.example.ui.screens

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.playHapticNow
import com.example.ui.theme.scrollFade
import com.example.ui.theme.scrolledUnderLine
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.example.ui.theme.IconButton
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.AssistantRoutingSettings
import com.example.phone.AssistantRouting
import com.example.speech.StoredKey
import com.example.ui.AccessibilitySetup
import com.example.ui.PingAssistUiState
import com.example.ui.components.SettingsCategory
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.components.SettingsTopBar
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keys of the rows that the home can open directly (readiness card, health badge, Instinct summary). */
internal object SettingsKeys {
  const val ASSISTANT = "assistant"
  const val ACCESSIBILITY = "accessibility"
  const val HEALTH = "health"
  const val PROPOSALS = "proposals"
}

private class SettingsEntry(
  val key: String,
  val title: String,
  val status: String?,
  /** Extra words the search matches, besides the title and the status. */
  val keywords: String,
  val content: @Composable ColumnScope.() -> Unit,
)

/** How long a row opened from a search result stays outlined. */
private const val HIGHLIGHT_MILLIS = 1_500L

private class SettingsGroup(val title: String, val entries: List<SettingsEntry>)

private fun normalized(text: String): String =
  Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

/** What the provider rows say without opening them; read off the main thread. */
private data class ProviderStatus(val groq: StoredKey.Status, val gemini: StoredKey.Status, val geminiEnabled: Boolean)

@Composable
internal fun AssistantSettingsScreen(
  uiState: PingAssistUiState,
  initialEntry: String?,
  onBack: () -> Unit,
  onOpenProviderSettings: () -> Unit,
  onOpenLearnedPhrases: () -> Unit,
  onConfigurationImported: () -> Unit,
  onToggleEyesFreeCues: (Boolean) -> Unit,
  onTestAudioCue: () -> Unit,
  onToggleBoomerangReturn: (Boolean) -> Unit,
  onToggleCarBtAutoVoice: (Boolean) -> Unit,
  onToggleNightWindow: (Boolean) -> Unit,
  onEditDrivingContactClick: () -> Unit,
  onClearDrivingContact: () -> Unit,
  onSetDefaultAssistantClick: () -> Unit,
  onClearLogs: () -> Unit,
  healthIssues: Int,
) {
  val context = LocalContext.current
  val prefs = uiState.preferences
  val system = uiState.systemState

  // Back to Inicio with the predictive gesture (1.42.0): Ajustes follows the finger to the right (up to a fifth of the
  // width, like its own transition) and shrinks to 0.96. Cancelled, it settles back; confirmed, the usual transition
  // (home_settings) takes over from where the finger left it: the offset added here returns to 0 on the same clock and
  // curve as that slide, so the screen keeps moving right without a jump. A dialog on top handles back first.
  val backShift = remember { androidx.compose.animation.core.Animatable(0f) }
  val backScale = remember { androidx.compose.animation.core.Animatable(0f) }
  val backScope = androidx.compose.runtime.rememberCoroutineScope()
  val backView = androidx.compose.ui.platform.LocalView.current
  val reducedBack = com.example.ui.theme.rememberReducedMotion()
  androidx.activity.compose.PredictiveBackHandler { events ->
    var armed = false
    try {
      events.collect { event ->
        if (reducedBack) return@collect
        val p = com.example.ui.screens.PanelMotion.easeBack(event.progress)
        backShift.snapTo(p)
        backScale.snapTo(p)
        com.example.ui.AssistPhases.backThreshold(armed, event.progress)?.let {
          armed = it == com.example.ui.PhaseHaptic.THRESHOLD_ON
          backView.playHapticNow(it)
        }
      }
      if (backShift.value > 0f) backScope.launch {
        backShift.animateTo(0f, androidx.compose.animation.core.tween(com.example.ui.theme.InstoMotion.Medium,
          easing = com.example.ui.theme.InstoMotion.Exit))
      }
      onBack()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      backScope.launch {
        val settle = androidx.compose.animation.core.tween<Float>(com.example.ui.theme.InstoMotion.Short,
          easing = com.example.ui.theme.InstoMotion.Emphasized)
        launch { backShift.animateTo(0f, settle) }
        backScale.animateTo(0f, settle)
      }
      throw cancelled
    }
  }

  var confirmClearLogs by rememberSaveable { mutableStateOf(false) }
  // «?clima»: opened by voice with a search typed (1.40.0); otherwise the row to open.
  var expanded by rememberSaveable { mutableStateOf(initialEntry?.takeUnless { it.startsWith("?") }) }
  var query by rememberSaveable { mutableStateOf(initialEntry?.takeIf { it.startsWith("?") }?.drop(1).orEmpty()) }
  // The row a search result opened: scrolled into view and outlined for a moment (1.40.0).
  var highlighted by remember { mutableStateOf(initialEntry?.takeUnless { it.startsWith("?") || it.isEmpty() }) }
  var highlightedSetting by remember { mutableStateOf<String?>(null) }
  val reducedMotion = com.example.ui.theme.rememberReducedMotion()
  val scroll = rememberScrollState()
  val rowPositions = remember { mutableMapOf<String, Int>() }
  // Only a tap unfolds a section with animation (1.40.1); the search and a voice request open it at once.
  var animateRows by remember { mutableStateOf(false) }
  // The tapped header stays where it was on screen while the section above folds: its distance from the top of the
  // viewport is kept by scrolling by what it moved, for as long as the fold lasts.
  var anchor by remember { mutableStateOf<Pair<String, Int>?>(null) }
  val toggle: (String) -> Unit = { key ->
    animateRows = true
    anchor = rowPositions[key]?.let { key to it - scroll.value }
    expanded = if (expanded == key) null else key
  }
  LaunchedEffect(anchor) {
    if (anchor == null) return@LaunchedEffect
    kotlinx.coroutines.delay(com.example.ui.theme.InstoMotion.Long.toLong() + 100L)
    anchor = null
  }

  // Re-read when the screen comes back from the provider settings.
  var providerRevision by remember { mutableIntStateOf(0) }
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { providerRevision++ }
  var providers by remember { mutableStateOf<ProviderStatus?>(null) }
  LaunchedEffect(providerRevision) {
    providers = withContext(Dispatchers.IO) {
      runCatching {
        val gemini = com.example.phone.GeminiSettings(context)
        ProviderStatus(com.example.speech.GroqKeyStore(context).read().status, gemini.keyStatus(), gemini.isEnabled())
      }.getOrNull()
    }
  }
  val learned by remember { com.example.data.LearnedPhraseStore(context).uiSettings }.collectAsStateWithLifecycle(initialValue = null)
  val proposalsEnabled = remember(expanded, providerRevision) { com.example.phone.InstinctProposalSettings(context).isEnabled() }
  val liveUpdatesOn = remember(expanded, providerRevision) { com.example.phone.LiveUpdateSettings(context).read().enabled }
  val alarmVoiceEnabled = remember(expanded, providerRevision) { com.example.alarmvoice.AlarmVoiceSettings(context).isEnabled() }
  val screenshotsEnabled = remember(expanded, providerRevision) { com.example.assist.ScreenshotSettings(context).enabled() }
  val screenTitle = androidx.compose.ui.res.stringResource(com.example.R.string.settings_screen_title)
  val screenStatus = androidx.compose.ui.res.stringResource(
    if (screenshotsEnabled) com.example.R.string.settings_screen_on else com.example.R.string.settings_screen_off)

  fun keyLabel(status: StoredKey.Status?) = when (status) {
    StoredKey.Status.PRESENT -> "con clave"
    StoredKey.Status.UNREADABLE -> "clave ilegible"
    null -> "…"
    else -> "sin clave"
  }

  val groups = listOf(
    SettingsGroup("Activación", listOf(
      SettingsEntry(SettingsKeys.ASSISTANT, "Asistente predeterminado",
        if (system.isDefaultAssistant) "Asistente: Insto activo" else "Asistente: sin elegir",
        "android gesto asistente digital panel flotante") {
        SettingsDescription(
          if (system.isDefaultAssistant) "Insto está activo como asistente de Android."
          else "Elegí Insto en Android para abrir el panel flotante y hablar o escribir.",
          modifier = Modifier.testTag("floating_assistant_hint"),
        )
        OutlinedButton(onClick = onSetDefaultAssistantClick, modifier = Modifier.testTag("set_default_assistant_button")) {
          Text(if (system.isDefaultAssistant) "Cambiar asistente" else "Elegir asistente")
        }
      },
      SettingsEntry("panel", "Panel",
        if (prefs.confirmHold) "Mantener para confirmar: activo" else "Mantener para confirmar: desactivado",
        "panel confirmar mantener apretado llamadas mensajes borrados") {
        PanelSettingsSection(prefs)
      },
      SettingsEntry("screen", screenTitle, screenStatus,
        "pantalla captura imagen apps excluidas") {
        ScreenshotSettingsSection()
      },
      SettingsEntry(SettingsKeys.ACCESSIBILITY, "Accesibilidad",
        when {
          system.isAutoSendEnabled && system.needsAccessibilityReactivation -> "Accesibilidad: reactivala para capturar la pantalla"
          system.isAutoSendEnabled -> "Accesibilidad: activa"
          else -> "Accesibilidad: inactiva"
        },
        "servicio envío automático whatsapp cronómetro") {
        SettingsDescription(
          if (system.isAutoSendEnabled) "Activo. Controla los atajos de volumen, el botón flotante y el envío automático."
          else "Activá «Insto · accesibilidad» en Android para usar los atajos de volumen, el botón flotante y el envío automático.",
        )
        if (system.isAutoSendEnabled && system.needsAccessibilityReactivation) {
          Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_accessibility_reactivate),
            style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("accessibility_reactivate_hint"))
          SettingsDescription(androidx.compose.ui.res.stringResource(com.example.R.string.settings_accessibility_reactivate_detail))
        }
        OutlinedButton(onClick = { AccessibilitySetup.open(context) }, modifier = Modifier.testTag("open_accessibility_settings")) {
          Text("Abrir Accesibilidad")
        }
        HorizontalDivider()
        AutoSendDiagnostics(prefs.preferredFlavor)
      },
      // 1.52.0: Live Updates de Android 16 (docs/LIVE-UPDATES.md).
      SettingsEntry("statusbar", "En la barra de estado", if (liveUpdatesOn) "Temporizadores, cronómetro, modos y escenas con fin" else "Apagado", "barra de estado chip pantalla de bloqueo siempre encendida live updates temporizador cronómetro") {
        StatusBarSettingsSection()
      },
    )),
    SettingsGroup("Voz e IA", listOf(
      SettingsEntry("providers", "Reconocimiento e interpretación",
        providers?.let {
          "Groq: ${keyLabel(it.groq)} · Gemini: " +
            if (it.gemini == StoredKey.Status.PRESENT) (if (it.geminiEnabled) "activo" else "desactivado") else keyLabel(it.gemini)
        } ?: "Groq y Gemini",
        "groq gemini clave api transcripción proveedores vocabulario palabras propias") {
        SettingsDescription("Configurá Groq para transcribir audio y Gemini para interpretar pedidos.")
        OutlinedButton(onClick = onOpenProviderSettings) { Text("Abrir ajustes de voz e IA") }
        HorizontalDivider()
        CustomVocabularySection()
      },
      SettingsEntry("weather", "SMN y clima", "Localidad habitual y alias de consultas del clima",
        "temperatura sensación térmica lluvia pronóstico localidad habitual ubicación modo viaje") {
        WeatherHomeSection()
        HorizontalDivider()
        SettingsGroupHeader("Alias")
        RoutingAliasesSection(weather = true)
      },
      SettingsEntry("phrases", "Frases aprendidas",
        learned?.let { if (!it.enabled) "Desactivadas" else "${it.entries.size} frases" } ?: "…",
        "atajos palabras enseñar") {
        SettingsDescription("Atajos con tus palabras: elegí qué hace Insto cuando decís una frase. Podés agregarlas, editarlas y borrarlas.")
        OutlinedButton(onClick = onOpenLearnedPhrases) { Text("Editar frases") }
      },
      SettingsEntry("answers", "Respuestas y sugerencias",
        "Voz: ${prefs.answerSpeech.label.lowercase()} · Sugerencias: " + if (prefs.habitSuggestions) "activas" else "desactivadas",
        "leer voz alta respuestas auriculares hábitos sugerencias") {
        AnswerHabitSettingsSection(prefs)
      },
      SettingsEntry("places", "Lugares", "Casa y trabajo, con su wifi", "casa trabajo wifi ubicación llegar salir") {
        PlacesSettingsSection()
      },
      SettingsEntry("scenes", "Escenas", "Modo clase, modo rodaje: varios ajustes con una frase",
        "escenas modo clase rodaje no molestar brillo timbre pasos") {
        ScenesSettingsSection()
      },
      SettingsEntry("routines", "Rutinas", "Las que guardaste diciendo «guardá eso como…»",
        "rutinas guardar eso como modo cine pasos renombrar borrar") {
        RoutinesSettingsSection()
      },
      SettingsEntry("routes", "Cómo llegar", "Cuánto tardás y «llevame», con Google Routes",
        "cuanto tardo llevame ruta colectivo auto caminando bici maps google routes clave") {
        RouteSettingsSection()
      },
      SettingsEntry("spotify", "Spotify", "Cuenta, reproducción y diagnóstico",
        "spotify musica reproducir cuenta conectar client id") {
        SpotifySettingsSection()
      },
      SettingsEntry("proactive", "Sugerencias proactivas", "Escenas sugeridas y aviso de lluvia, solo con notificaciones",
        "sugerencias proactivas escenas sugerir aviso lluvia paraguas notificacion") {
        ProactiveSettingsSection()
      },
      SettingsEntry("reminders", "Recordatorios", "Avisos cuando pasa algo en el teléfono",
        "recordame avisame cuando desbloquee auriculares cargador wifi batería") {
        UserRemindersSettingsSection()
      },
      SettingsEntry("notes", "Notas y listas", "Listas con casillas y notas sueltas",
        "notas listas súper compras anotar tachar") {
        NotesSettingsSection()
      },
      SettingsEntry("contacts", "Contactos", "Apodos y contactos elegidos",
        "contactos apodos mamá papá elegido recordar") {
        ContactMemorySettingsSection()
      },
      SettingsEntry("shortcuts", "Accesos directos", "Atajos de apps de Android", "apps atajos shortcuts") {
        AppShortcutSettings()
      },
      SettingsEntry("alarmvoice", "Callar alarma con la voz",
        if (alarmVoiceEnabled) "Callar alarma: activo" else "Callar alarma: desactivado",
        "alarma despertador reloj voz") {
        AlarmVoiceSettingsSection()
      },
    )),
    SettingsGroup("Instinct", listOf(
      SettingsEntry("direct_instinct", "Envío directo a Instinct", "Palabras de activación", "fidelo audio texto palabras clave") {
        RoutingAliasesSection(weather = false)
      },
      SettingsEntry(SettingsKeys.PROPOSALS, "Propuestas de Instinct",
        if (proposalsEnabled) "Órdenes de Instinct: activadas" else "Órdenes de Instinct: desactivadas",
        "órdenes insto autonomía bitácora respuestas") {
        InstinctProposalSettingsSection(prefs.pinnedContact, prefs.preferredFlavor)
      },
      SettingsEntry("omniremote", "Omniremote", "Control de dispositivos de la casa", "control remoto tv dispositivos") {
        OmniremoteSettingsSection()
      },
    )),
    SettingsGroup("Conducción y sonido", listOf(
      SettingsEntry("driving", "Modo auto y Bluetooth",
        if (prefs.contextRule.switchToVoiceInCarOrBluetooth) "Voz en el auto: activa" else "Voz en el auto: desactivada",
        "conducir auto bluetooth maps waze contacto") {
        SettingsSwitch("Modo de voz en el auto o con Bluetooth", prefs.contextRule.switchToVoiceInCarOrBluetooth,
          onToggleCarBtAutoVoice, "Da prioridad a la grabación de voz cuando detecta el modo auto o audio Bluetooth.")
        HorizontalDivider()
        Text("Contacto al conducir", style = MaterialTheme.typography.titleMedium)
        SettingsDescription(prefs.contextRule.drivingContact?.displayName ?: "Se usa el contacto fijado.")
        OutlinedButton(onClick = onEditDrivingContactClick) {
          Text(if (prefs.contextRule.drivingContact == null) "Elegir contacto" else "Cambiar contacto")
        }
        if (prefs.contextRule.drivingContact != null) {
          TextButton(onClick = onClearDrivingContact) { Text("Usar contacto fijado") }
        }
        HorizontalDivider()
        SettingsSwitch("Volver a Maps o Waze", prefs.boomerangReturnEnabled, onToggleBoomerangReturn,
          "Vuelve a la navegación después de enviar una nota de voz. Requiere el servicio de Accesibilidad.")
      },
      SettingsEntry("night", "Horario nocturno",
        if (prefs.contextRule.nightWindowEnabled) "Voz de 21:00 a 07:00: activa" else "Voz de noche: desactivada",
        "noche horarios") {
        SettingsSwitch("Modo de voz nocturno", prefs.contextRule.nightWindowEnabled, onToggleNightWindow,
          "Da prioridad a la grabación de voz de 21:00 a 07:00.")
      },
      SettingsEntry("feedback", "Sonido y vibración",
        if (prefs.eyesFreeAudioCues) "Avisos sonoros: activos" else "Avisos sonoros: desactivados",
        "sonido vibración avisos señales") {
        SettingsSwitch("Avisos al grabar y enviar", prefs.eyesFreeAudioCues, onToggleEyesFreeCues,
          "Reproduce señales distintas al empezar a grabar, al enviar y si ocurre un error.")
        OutlinedButton(onClick = onTestAudioCue, modifier = Modifier.testTag("test_audio_cue_button")) {
          Text("Probar aviso de grabación")
        }
      },
    )),
    SettingsGroup("Mantenimiento", buildList {
      add(SettingsEntry(SettingsKeys.HEALTH, "Centro de salud",
        if (healthIssues > 0) "Salud: $healthIssues ${if (healthIssues == 1) "aviso" else "avisos"}" else "Salud: sin avisos",
        "diagnóstico problemas recuperación") {
        CapabilityHealthSettings()
      })
      add(SettingsEntry("backup", "Copia de seguridad y restauración", "Exportar o importar la configuración",
        "backup exportar importar restaurar") {
        BackupRestoreSettings(onImported = onConfigurationImported)
      })
      if (prefs.recentLogs.isNotEmpty()) add(SettingsEntry("activity", "Actividad reciente",
        "${prefs.recentLogs.size} registros", "historial registro envíos") {
        prefs.recentLogs.take(5).forEach { log ->
          val timeText = remember(log.timestampMillis) {
            SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(log.timestampMillis))
          }
          Column {
            Text("${log.statusLabel} (${log.contactName})", style = MaterialTheme.typography.bodyMedium)
            SettingsDescription(timeText)
          }
        }
        TextButton(onClick = { confirmClearLogs = true }) {
          Text("Borrar historial", color = MaterialTheme.colorScheme.error)
        }
      })
    }),
  )

  val needle = normalized(query.trim())
  val hits = remember(needle) { com.example.ui.SettingsIndex.search(query) }
  LaunchedEffect(highlighted) {
    val key = highlighted ?: return@LaunchedEffect
    kotlinx.coroutines.delay(50)
    rowPositions[key]?.let { y -> if (reducedMotion) scroll.scrollTo(y) else scroll.animateScrollTo(y) }
    kotlinx.coroutines.delay(HIGHLIGHT_MILLIS)
    highlighted = null
    highlightedSetting = null
  }
  val visibleGroups = if (needle.isEmpty()) groups else groups.mapNotNull { group ->
    val matches = group.entries.filter { entry ->
      normalized("${group.title} ${entry.title} ${entry.status.orEmpty()} ${entry.keywords}").contains(needle)
    }
    if (matches.isEmpty()) null else SettingsGroup(group.title, matches)
  }
  // A search with a single match opens it.
  val onlyMatch = visibleGroups.flatMap { it.entries }.singleOrNull()?.key?.takeIf { needle.isNotEmpty() }

  Column(Modifier.fillMaxSize().graphicsLayer {
    translationX = backShift.value * size.width / 5f
    val scale = 1f - 0.04f * backScale.value
    scaleX = scale
    scaleY = scale
  }) {
    SettingsTopBar("Ajustes", onBack = onBack)
    // 1.42.0: the 1 dp line under the header shows only once the list has gone under it, and the list's edges fade
    // while there is more above or below.
    Box(Modifier.fillMaxSize().scrolledUnderLine(scroll, MaterialTheme.colorScheme.outlineVariant),
      contentAlignment = Alignment.TopCenter) {
      Column(
        Modifier.widthIn(max = 620.dp).fillMaxWidth().navigationBarsPadding()
          .scrollFade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = query, onValueChange = { query = it; animateRows = false },
          modifier = Modifier.fillMaxWidth().testTag("settings_search"),
          placeholder = { Text("Buscar en Ajustes") },
          leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
          trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
              Icon(Icons.Filled.Clear, contentDescription = "Borrar búsqueda")
            }
          },
          singleLine = true,
          shape = MaterialTheme.shapes.medium,
        )
        if (hits.isNotEmpty()) {
          SettingsGroupHeader("Resultados")
          hits.forEach { hit ->
            TextButton(onClick = {
              query = ""
              animateRows = false
              expanded = hit.section.key
              highlightedSetting = hit.setting?.title
              highlighted = hit.section.key
            }, modifier = Modifier.fillMaxWidth().testTag("settings_hit_${hit.section.key}")) {
              Column(Modifier.fillMaxWidth()) {
                Text(hit.setting?.title ?: hit.section.title, style = MaterialTheme.typography.bodyLarge)
                SettingsDescription(if (hit.setting != null) hit.section.title else hit.section.group)
              }
            }
          }
        }
        if (visibleGroups.isEmpty() && hits.isEmpty()) {
          SettingsDescription("No hay ajustes que coincidan con «${query.trim()}».", Modifier.padding(8.dp))
        }
        visibleGroups.forEach { group ->
          SettingsGroupHeader(group.title)
          group.entries.forEach { entry ->
            val outline = if (highlighted == entry.key) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent
            val color = if (reducedMotion) outline
              else androidx.compose.animation.animateColorAsState(outline, label = "settings_highlight").value
            SettingsCategory(
              entry.title,
              expanded == entry.key || onlyMatch == entry.key,
              { toggle(entry.key) },
              animate = animateRows && needle.isEmpty(),
              status = if (highlighted == entry.key && highlightedSetting != null) "Buscaste: $highlightedSetting" else entry.status,
              modifier = Modifier.testTag("settings_row_${entry.key}")
                .onGloballyPositioned {
                  val y = it.positionInParent().y.toInt()
                  rowPositions[entry.key] = y
                  anchor?.takeIf { (key, _) -> key == entry.key }?.let { (_, onScreen) ->
                    val drift = (y - scroll.value - onScreen).toFloat()
                    if (drift != 0f) scroll.dispatchRawDelta(drift)
                  }
                }
                .border(2.dp, color, MaterialTheme.shapes.medium),
              content = entry.content,
            )
          }
        }
      }
    }
  }

  if (confirmClearLogs) {
    AlertDialog(
      onDismissRequest = { confirmClearLogs = false },
      title = { Text("¿Borrar la actividad reciente?") },
      dismissButton = { TextButton(onClick = { confirmClearLogs = false }) { Text("Cancelar") } },
      confirmButton = {
        TextButton(onClick = {
          confirmClearLogs = false
          onClearLogs()
        }) { Text("Borrar historial", color = MaterialTheme.colorScheme.error) }
      },
    )
  }
}

@Composable
private fun RoutingAliasesSection(weather: Boolean) {
  val context = LocalContext.current
  val settings = remember(context) { AssistantRoutingSettings(context) }
  val fields = if (weather) AssistantRouting.WeatherQuery.entries.map { it.name to it.label }
    else listOf(AssistantRouting.INSTINCT to "Palabras o frases")
  var saved by remember { mutableStateOf(settings.read(fields.map { it.first })) }
  var draft by rememberSaveable { mutableStateOf(ArrayList(saved)) }
  val duplicate = weather && AssistantRouting.duplicateAliases(draft)

  SettingsDescription(if (weather) {
    "Escribí un alias por línea. Cada alias se usa como pedido completo, por voz o por escrito."
  } else {
    "Escribí una palabra o frase por línea. Si aparece en un pedido, se envía a Instinct el texto o el audio original. Dejá el campo vacío para desactivar el envío directo."
  })
  fields.forEachIndexed { index, (_, label) ->
    OutlinedTextField(
      value = draft[index],
      onValueChange = { value -> draft = ArrayList(draft).apply { set(index, value) } },
      label = { Text(label) },
      modifier = Modifier.fillMaxWidth(),
      minLines = 2,
    )
  }
  if (duplicate) SettingsDescription("Cada alias tiene que corresponder a una sola consulta.")
  OutlinedButton(
    enabled = draft != saved && !duplicate,
    onClick = {
      settings.write(fields.map { it.first }.zip(draft))
      saved = draft.toList()
    },
  ) { Text("Guardar") }
}
