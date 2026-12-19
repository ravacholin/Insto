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
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.example.ui.theme.carbonPlate
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
import androidx.compose.material3.Icon
import com.example.ui.theme.IconButton
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import com.example.ui.components.CarbonTextField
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

/** Keys of the rows that the home can open directly (readiness card, health badge, agent summary). */
internal object SettingsKeys {
  const val ASSISTANT = "assistant"
  const val ACCESSIBILITY = "accessibility"
  const val BANKING = "banking"
  const val HEALTH = "health"
  const val PROPOSALS = "proposals"
  /** WhatsApp y puesta a punto (1.63.0): the contact, the orb and what is still to turn on, from the old home. */
  const val WHATSAPP = "whatsapp"
  /** Slack y tu Dot (1.67.0): the token, the Dot, the test message and the move. */
  const val AGENT = "agent"
}

private class SettingsEntry(
  val key: String,
  val title: String,
  val status: String?,
  val content: @Composable ColumnScope.() -> Unit,
) {
  /** 1.53.0: the words the search matches come from [com.example.ui.SettingsIndex] only (one source, two uses). */
  val keywords: String get() = com.example.ui.SettingsIndex.section(key)?.keywords.orEmpty()
}

/** How long a row opened from a search result stays outlined. */
private const val HIGHLIGHT_MILLIS = 1_500L

/** A category of Ajustes (1.77.0): its [key], its name, one line of what is inside and its sections. */
private class SettingsGroup(val key: String, val title: String, val summary: String, val entries: List<SettingsEntry>)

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
  onToggleNightWindow: (Boolean) -> Unit,
  onSetDefaultAssistantClick: () -> Unit,
  onClearLogs: () -> Unit,
  healthIssues: Int,
  /** The row «WhatsApp y puesta a punto» (1.63.0); null leaves it out. */
  whatsapp: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val context = LocalContext.current
  val prefs = uiState.preferences
  val system = uiState.systemState

  var confirmClearLogs by rememberSaveable { mutableStateOf(false) }
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  // 1.79.0: off by default; read off the main thread.
  var whatsappReply by remember { mutableStateOf(com.example.phone.WhatsAppReplySettings.enabledNow) }
  LaunchedEffect(Unit) {
    whatsappReply = withContext(Dispatchers.IO) { com.example.phone.WhatsAppReplySettings.isEnabled(context) }
  }
  // «?clima»: opened by voice with a search typed (1.40.0); otherwise the row to open.
  // 1.53.0: the Centro de salud is its own screen; «health» (the badge of Inicio, a fix, the voice) opens it at once.
  var healthOpen by rememberSaveable { mutableStateOf(initialEntry == SettingsKeys.HEALTH) }
  var expanded by rememberSaveable { mutableStateOf(initialEntry?.takeUnless { it.startsWith("?") || it == SettingsKeys.HEALTH }) }
  var query by rememberSaveable { mutableStateOf(initialEntry?.takeIf { it.startsWith("?") }?.drop(1).orEmpty()) }
  // The row a search result opened: scrolled into view and outlined for a moment (1.40.0).
  var highlighted by remember { mutableStateOf(initialEntry?.takeUnless { it.startsWith("?") || it.isEmpty() || it == SettingsKeys.HEALTH }) }
  var highlightedSetting by remember { mutableStateOf<String?>(null) }
  val reducedMotion = com.example.ui.theme.rememberReducedMotion()
  val rowPositions = remember { mutableMapOf<String, Int>() }
  // Only a tap unfolds a section with animation (1.40.1); the search and a voice request open it at once.
  var animateRows by remember { mutableStateOf(false) }
  // The tapped header stays where it was on screen while the section above folds: its distance from the top of the
  // viewport is kept by scrolling by what it moved, for as long as the fold lasts.
  var anchor by remember { mutableStateOf<Pair<String, Int>?>(null) }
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
  val agent = remember(expanded, providerRevision) { com.example.phone.AgentIdentity.name(context) }
  val agentStatus = remember(expanded, providerRevision) { dotSlackStatus(context) }
  val migrated = remember(expanded, providerRevision) { com.example.phone.DotMigration.done(context) }
  val inicioLayoutRevision by com.example.ui.InicioLayoutStore.updates.collectAsStateWithLifecycle()
  val inicioLayoutSummary = remember(expanded, providerRevision, inicioLayoutRevision) {
    com.example.ui.InicioLayout.summary(com.example.ui.InicioLayoutStore(context).read())
  }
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

  // 1.77.0: seven categories, each a page of its own, instead of one list of thirty rows. What is needed to start
  // first, then the voice, the agent, what Insto knows about you, what runs by itself, the outside services and,
  // last, maintenance. Inside each one, the most used first.
  val groups = listOf(
    SettingsGroup("start", "Puesta en marcha", "Asistente, accesibilidad, panel, apariencia y captura", listOfNotNull(
      SettingsEntry(SettingsKeys.ASSISTANT, "Asistente predeterminado",
        if (system.isDefaultAssistant) "Asistente: Insto activo" else "Asistente: sin elegir") {
        SettingsDescription(
          if (system.isDefaultAssistant) "Insto está activo como asistente de Android."
          else "Elegí Insto en Android para abrir el panel flotante y hablar o escribir.",
          modifier = Modifier.testTag("floating_assistant_hint"),
        )
        OutlinedButton(onClick = onSetDefaultAssistantClick, modifier = Modifier.testTag("set_default_assistant_button")) {
          Text(if (system.isDefaultAssistant) "Cambiar asistente" else "Elegir asistente")
        }
      },
      whatsapp?.let { content ->
        SettingsEntry(SettingsKeys.WHATSAPP, "WhatsApp y puesta a punto",
          if (migrated) "Destino: $agent por Slack" else prefs.pinnedContact?.displayName?.let { "Contacto: $it" } ?: "Sin contacto elegido", content)
      },
      SettingsEntry("whatsapp_reply", "Responder WhatsApp desde Insto",
        if (whatsappReply) "Respuesta directa: activa" else "Respuesta directa: desactivada") {
        SettingsSwitch("Responder WhatsApp desde Insto", whatsappReply, { enabled ->
          whatsappReply = enabled
          scope.launch(Dispatchers.IO) { com.example.phone.WhatsAppReplySettings.setEnabled(context, enabled) }
        }, "«Respondele a Juan que sí»: si hay una notificación de WhatsApp de esa persona, la respuesta sale desde ahí, " +
          "sin abrir WhatsApp; si no, se manda por WhatsApp como siempre. Siempre te pide confirmación.")
        SettingsDescription("Privacidad: solo para WhatsApp, Insto guarda en memoria el nombre de la conversación y su botón " +
          "de responder, como mucho 20 y por 6 horas. Nunca lee ni guarda el texto de los mensajes, y nada de esto va a " +
          "una IA ni al Dot. Necesita el acceso a notificaciones. Los grupos solo se responden si decís su nombre exacto.")
      },
      SettingsEntry(SettingsKeys.ACCESSIBILITY, "Accesibilidad",
        when {
          system.isAutoSendEnabled && system.needsAccessibilityReactivation -> "Accesibilidad: reactivala para capturar la pantalla"
          system.isAutoSendEnabled -> "Accesibilidad: activa"
          else -> "Accesibilidad: inactiva"
        }) {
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
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        AutoSendDiagnostics(prefs.preferredFlavor)
      },
      SettingsEntry(SettingsKeys.BANKING, "Modo banco",
        if (remember { com.example.banking.BankingModeAndroid.BankingAutoSettings(context).config().enabled }) "Automático con apps bancarias"
        else "Solo manual: 2 minutos") {
        BankingModeSettingsSection()
      },
      SettingsEntry("panel", "Panel",
        if (prefs.confirmHold) "Mantener para confirmar: activo" else "Mantener para confirmar: desactivado") {
        PanelSettingsSection(prefs)
      },
      // 1.78.0, Carbon Interaction: the motion profile.
      SettingsEntry("appearance", "Apariencia", "Movimiento: ${com.example.ui.theme.rememberMotionProfile().title}") {
        AppearanceSettingsSection()
      },
      SettingsEntry("screen", screenTitle, screenStatus) {
        ScreenshotSettingsSection()
      },
      SettingsEntry("inicio", "Inicio y Mi día", inicioLayoutSummary) {
        InicioLayoutSettingsSection()
      },
      // 1.52.0; 1.60.0: notificaciones en curso comunes (docs/NOTIFICACIONES-EN-CURSO.md).
      SettingsEntry("statusbar", "Notificaciones en curso", if (liveUpdatesOn) "Temporizadores, cronómetro y escenas con fin" else "Apagado") {
        StatusBarSettingsSection()
      },
    )),
    SettingsGroup("voice", "Voz e IA", "Reconocimiento, respuestas, frases y sonido", listOf(
      SettingsEntry("providers", "Reconocimiento e interpretación",
        providers?.let {
          "Groq: ${keyLabel(it.groq)} · Gemini: " +
            if (it.gemini == StoredKey.Status.PRESENT) (if (it.geminiEnabled) "activo" else "desactivado") else keyLabel(it.gemini)
        } ?: "Groq y Gemini") {
        SettingsDescription("Configurá Groq para transcribir audio y Gemini para interpretar pedidos.")
        OutlinedButton(onClick = onOpenProviderSettings) { Text("Abrir ajustes de voz e IA") }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        CustomVocabularySection()
      },
      // Modelos de IA (docs/MODELOS-IA.md): profile, models per function and their diagnostics; never in the pill.
      SettingsEntry("ai_models", "Modelos de IA", "Perfil: ${prefs.aiModels.profile.label}") {
        AiModelCenterSection(prefs)
      },
      SettingsEntry("answers", "Respuestas y sugerencias",
        "Voz: ${prefs.answerSpeech.label.lowercase()} · Sugerencias: " + if (prefs.habitSuggestions) "activas" else "desactivadas") {
        AnswerHabitSettingsSection(prefs)
      },
      SettingsEntry("phrases", "Frases aprendidas",
        learned?.let { if (!it.enabled) "Desactivadas" else "${it.entries.size} frases" } ?: "…") {
        SettingsDescription("Atajos con tus palabras: elegí qué hace Insto cuando decís una frase. Podés agregarlas, editarlas y borrarlas.")
        OutlinedButton(onClick = onOpenLearnedPhrases) { Text("Editar frases") }
      },
      SettingsEntry("feedback", "Sonido y vibración",
        if (prefs.eyesFreeAudioCues) "Avisos sonoros: activos" else "Avisos sonoros: desactivados") {
        SettingsSwitch("Avisos al grabar y enviar", prefs.eyesFreeAudioCues, onToggleEyesFreeCues,
          "Reproduce señales distintas al empezar a grabar, al enviar y si ocurre un error.")
        OutlinedButton(onClick = onTestAudioCue, modifier = Modifier.testTag("test_audio_cue_button")) {
          Text("Probar aviso de grabación")
        }
      },
      SettingsEntry("night", "Horario nocturno",
        if (prefs.contextRule.nightWindowEnabled) "Voz de 21:00 a 07:00: activa" else "Voz de noche: desactivada") {
        SettingsSwitch("Modo de voz nocturno", prefs.contextRule.nightWindowEnabled, onToggleNightWindow,
          "Da prioridad a la grabación de voz de 21:00 a 07:00.")
      },
      SettingsEntry("alarmvoice", "Alarmas y temporizadores por voz",
        if (alarmVoiceEnabled) "Callar o posponer con la voz: activo" else "Callar o posponer con la voz: desactivado") {
        AlarmVoiceSettingsSection()
      },
    )),
    SettingsGroup("agent", "Agente", "Slack, $agent, envío directo y propuestas", listOf(
      SettingsEntry(SettingsKeys.AGENT, "Slack y tu Dot", agentStatus) {
        DotSlackSettingsSection(onChanged = { providerRevision++ })
      },
      SettingsEntry("routing", "Enrutamiento automático", "ChatGPT, $agent y destinos aprendidos") {
        DestinationRoutingSettingsSection(agent)
      },
      SettingsEntry("direct_instinct", "Envío directo a $agent", "Palabras de activación") {
        RoutingAliasesSection(weather = false)
      },
      SettingsEntry(SettingsKeys.PROPOSALS, "Propuestas de $agent",
        if (proposalsEnabled) "Órdenes de $agent: activadas" else "Órdenes de $agent: desactivadas") {
        InstinctProposalSettingsSection(prefs.pinnedContact, prefs.preferredFlavor)
      },
    )),
    SettingsGroup("personal", "Personal", "Contactos, lugares, notas y recordatorios", listOf(
      SettingsEntry("contacts", "Contactos", "Apodos y contactos elegidos") {
        ContactMemorySettingsSection()
      },
      SettingsEntry("places", "Lugares", "Casa y trabajo, con su wifi") {
        PlacesSettingsSection()
      },
      SettingsEntry("notes", "Notas y listas", "Listas con casillas y notas sueltas") {
        NotesSettingsSection()
      },
      SettingsEntry("reminders", "Recordatorios", "Avisos cuando pasa algo en el teléfono") {
        UserRemindersSettingsSection()
      },
    )),
    SettingsGroup("automation", "Automatización", "Escenas, rutinas, sugerencias y atajos", listOf(
      SettingsEntry("scenes", "Escenas", "Modo clase, modo rodaje: varios ajustes con una frase") {
        ScenesSettingsSection()
      },
      SettingsEntry("routines", "Rutinas", "Las que guardaste diciendo «guardá eso como…»") {
        RoutinesSettingsSection()
      },
      SettingsEntry("proactive", "Sugerencias proactivas", "Escenas sugeridas, aviso de lluvia y feriados, solo con notificaciones") {
        ProactiveSettingsSection()
      },
      SettingsEntry("shortcuts", "Accesos directos", "Atajos de apps de Android") {
        AppShortcutSettings()
      },
    )),
    SettingsGroup("services", "Servicios", "Clima, rutas, música, la casa y el auto", listOf(
      SettingsEntry("weather", "SMN y clima", "Localidad habitual y alias de consultas del clima") {
        WeatherHomeSection()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SettingsGroupHeader("Alias")
        RoutingAliasesSection(weather = true)
      },
      SettingsEntry("routes", "Cómo llegar", "Cuánto tardás y «llevame», con Google Routes") {
        RouteSettingsSection()
      },
      SettingsEntry("spotify", "Spotify", "Cuenta, reproducción y diagnóstico") {
        SpotifySettingsSection()
      },
      SettingsEntry("omniremote", "Omniremote", "Control de dispositivos de la casa") {
        OmniremoteSettingsSection()
      },
      // 1.73.0: the driving mode (car mode or Bluetooth, with its contact) is gone; only the return to navigation stays.
      SettingsEntry("driving", "Volver a la navegación",
        if (prefs.boomerangReturnEnabled) "Volver a Maps o Waze: activo" else "Volver a Maps o Waze: desactivado") {
        SettingsSwitch("Volver a Maps o Waze", prefs.boomerangReturnEnabled, onToggleBoomerangReturn,
          "Vuelve a la navegación después de enviar una nota de voz. Requiere el servicio de Accesibilidad.")
      },
    )),
    SettingsGroup("maintenance", "Mantenimiento", "Centro de salud, copia de seguridad y registros", buildList {
      add(SettingsEntry(SettingsKeys.HEALTH, "Centro de salud",
        if (healthIssues > 0) "$healthIssues ${if (healthIssues == 1) "cosa" else "cosas"} para revisar" else "Todo en orden") {
        SettingsDescription("Comprueba permisos, servicios y proveedores, y arregla lo que puede.")
        OutlinedButton(onClick = { healthOpen = true }) { Text("Abrir Centro de salud") }
      })
      add(SettingsEntry("backup", "Copia de seguridad y restauración", "Exportar o importar la configuración") {
        BackupRestoreSettings(onImported = onConfigurationImported)
      })
      if (prefs.recentLogs.isNotEmpty()) add(SettingsEntry("activity", "Actividad reciente",
        "${prefs.recentLogs.size} registros") {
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
  fun groupOf(key: String?): String? = key?.let { k -> groups.firstOrNull { g -> g.entries.any { it.key == k } }?.key }

  // 1.77.0: the page on screen: null is the index (the categories and the search), otherwise a category's key. A
  // section opened from outside (Inicio, the voice, a fix) opens its category with it unfolded.
  var page by rememberSaveable { mutableStateOf(groupOf(expanded)) }
  val toggle: (String, ScrollState) -> Unit = toggle@{ key, scroll ->
    if (key == SettingsKeys.HEALTH) {
      healthOpen = true
      return@toggle
    }
    animateRows = true
    anchor = rowPositions[key]?.let { key to it - scroll.value }
    expanded = if (expanded == key) null else key
  }
  val openGroup: (String) -> Unit = { key ->
    animateRows = false
    // A category opens folded, unless the section open is one of its own.
    if (groupOf(expanded) != key) expanded = null
    page = key
  }
  val backToIndex: () -> Unit = {
    animateRows = false
    page = null
  }

  // Back to Inicio with the predictive gesture (1.42.0): Ajustes follows the finger to the right (up to a fifth of the
  // width, like its own transition) and shrinks to 0.96. Cancelled, it settles back; confirmed, the usual transition
  // (home_settings) takes over from where the finger left it: the offset added here returns to 0 on the same clock and
  // curve as that slide, so the screen keeps moving right without a jump. A dialog on top handles back first.
  // 1.77.0: from a category, the same gesture goes back to the index instead.
  val backShift = remember { androidx.compose.animation.core.Animatable(0f) }
  val backScale = remember { androidx.compose.animation.core.Animatable(0f) }
  val backScope = androidx.compose.runtime.rememberCoroutineScope()
  val backView = androidx.compose.ui.platform.LocalView.current
  androidx.activity.compose.PredictiveBackHandler(enabled = !healthOpen) { events ->
    var armed = false
    try {
      events.collect { event ->
        if (reducedMotion) return@collect
        val p = com.example.ui.screens.PanelMotion.easeBack(event.progress)
        backShift.snapTo(p)
        backScale.snapTo(p)
        com.example.ui.AssistPhases.backThreshold(armed, event.progress)?.let {
          armed = it == com.example.ui.PhaseHaptic.THRESHOLD_ON
          backView.playHapticNow(it)
        }
      }
      val settle = androidx.compose.animation.core.tween<Float>(com.example.ui.theme.InstoMotion.Medium,
        easing = com.example.ui.theme.InstoMotion.Exit)
      if (backShift.value > 0f) backScope.launch {
        if (page != null) launch { backScale.animateTo(0f, settle) }
        backShift.animateTo(0f, settle)
      }
      if (page != null) backToIndex() else onBack()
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

  // 1.53.0: a section whose feature has a notice in the Centro de salud says so on its row.
  val attention = rememberHealthAttention()
  val needle = normalized(query.trim())
  val hits = remember(needle) { com.example.ui.SettingsIndex.search(query) }
  val visibleGroups = if (needle.isEmpty()) groups else groups.mapNotNull { group ->
    val matches = group.entries.filter { entry ->
      normalized("${group.title} ${entry.title} ${entry.status.orEmpty()} ${entry.keywords}").contains(needle)
    }
    if (matches.isEmpty()) null else SettingsGroup(group.key, group.title, group.summary, matches)
  }
  // A search with a single match opens it.
  val onlyMatch = visibleGroups.flatMap { it.entries }.singleOrNull()?.key?.takeIf { needle.isNotEmpty() }

  if (healthOpen) {
    HealthCenterScreen(onBack = { healthOpen = false }, onOpenSection = { key ->
      healthOpen = false
      animateRows = false
      expanded = key
      highlighted = key
      groupOf(key)?.let { page = it }
    })
    return
  }

  /** One section's card: unfolds in place, keeps its header still while the one above folds, outlined when found. */
  @Composable
  fun EntryCard(entry: SettingsEntry, scroll: ScrollState) {
    val outline = if (highlighted == entry.key) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent
    val color = if (reducedMotion) outline
      else androidx.compose.animation.animateColorAsState(outline, label = "settings_highlight").value
    SettingsCategory(
      entry.title,
      expanded == entry.key || onlyMatch == entry.key,
      { toggle(entry.key, scroll) },
      animate = animateRows && needle.isEmpty(),
      status = when {
        highlighted == entry.key && highlightedSetting != null -> "Buscaste: $highlightedSetting"
        entry.key in attention -> "Requiere atención · ${entry.status.orEmpty()}".removeSuffix(" · ")
        else -> entry.status
      },
      modifier = Modifier.testTag("settings_row_${entry.key}")
        .onGloballyPositioned {
          val y = it.positionInParent().y.toInt()
          rowPositions[entry.key] = y
          anchor?.takeIf { (key, _) -> key == entry.key }?.let { (_, onScreen) ->
            val drift = (y - scroll.value - onScreen).toFloat()
            if (drift != 0f) scroll.dispatchRawDelta(drift)
          }
        }
        .border(2.dp, color, com.example.ui.components.SettingsCardShape),
      content = entry.content,
    )
  }

  /** A page: its own bar (the title shows once the big one has scrolled away) over its own scrolling column. */
  @Composable
  fun Page(title: String, scroll: ScrollState, onPageBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val titleShown = remember { androidx.compose.runtime.derivedStateOf { scroll.value > 96 } }
    Column(Modifier.fillMaxSize()) {
      SettingsTopBar(if (titleShown.value) title else "", onBack = onPageBack)
      // 1.42.0: the 1 dp line under the header shows only once the list has gone under it, and the list's edges fade
      // while there is more above or below.
      Box(Modifier.fillMaxSize().scrolledUnderLine(scroll, MaterialTheme.colorScheme.outlineVariant),
        contentAlignment = Alignment.TopCenter) {
        Column(
          Modifier.widthIn(max = 620.dp).fillMaxWidth().navigationBarsPadding()
            .scrollFade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          content = content,
        )
      }
    }
  }

  val indexScroll = rememberScrollState()
  val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
  Box(Modifier.fillMaxSize().graphicsLayer {
    translationX = backShift.value * size.width / 5f
    val scale = 1f - 0.04f * backScale.value
    scaleX = scale
    scaleY = scale
  }) {
    androidx.compose.animation.AnimatedContent(
      targetState = page,
      transitionSpec = {
        // Forward, the category comes in from the right by a fifth and the index steps back; back, the reverse. The
        // page that leaves goes first, as the pill's content leaves before its slab. Reduced motion: at once.
        val m = com.example.ui.theme.InstoMotion
        val forward = targetState != null
        if (reducedMotion) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
        else (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(PillMotion.OPEN,
            easing = m.Emphasized)) { w -> if (forward) w / 5 else -w / 10 } +
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(m.Medium, delayMillis = m.Stagger,
              easing = m.Emphasized))) togetherWith
          (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(m.Short,
            easing = m.Exit)) { w -> if (forward) -w / 10 else w / 5 } +
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(m.Short, easing = m.Exit)))
      },
      label = "settings_page",
    ) { shown ->
      val group = shown?.let { key -> groups.firstOrNull { it.key == key } }
      if (group == null) {
        Page("Ajustes", indexScroll, onBack) {
          SettingsPageHeader("Insto", "Ajustes", null)
          com.example.ui.components.TracedTextField(
            value = query, onValueChange = { query = it; animateRows = false },
            modifier = Modifier.fillMaxWidth().testTag("settings_search"),
            placeholder = { Text("Buscar en Ajustes") },
            trailingIcon = if (query.isNotEmpty()) ({
              IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, contentDescription = "Borrar búsqueda") }
            }) else ({ Icon(Icons.Filled.Search, contentDescription = null, tint = com.example.ui.theme.Ash) }),
            maxLines = 1,
            shape = com.example.ui.theme.InstoCarbon.field,
            container = com.example.ui.theme.InstoCarbon.well,
            restOutline = androidx.compose.ui.graphics.Color.Transparent,
            trace = com.example.ui.theme.Slate,
            sunken = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
              imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focusManager.clearFocus() }),
          )
          if (needle.isEmpty()) {
            groups.forEachIndexed { index, g ->
              val needsLook = g.entries.any { it.key in attention } || (g.key == "maintenance" && healthIssues > 0)
              SettingsGroupCard(index + 1, g.title, g.summary, needsLook,
                onClick = { openGroup(g.key) }, modifier = Modifier.testTag("settings_group_${g.key}"))
            }
          } else {
            if (hits.isNotEmpty()) {
              SettingsGroupHeader("Resultados")
              hits.forEach { hit ->
                TextButton(onClick = {
                  query = ""
                  animateRows = false
                  if (hit.section.key == SettingsKeys.HEALTH) healthOpen = true
                  else {
                    expanded = hit.section.key
                    highlightedSetting = hit.setting?.title
                    highlighted = hit.section.key
                    groupOf(hit.section.key)?.let { page = it }
                  }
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
            visibleGroups.forEach { g ->
              SettingsGroupHeader(g.title)
              g.entries.forEach { entry -> EntryCard(entry, indexScroll) }
            }
          }
        }
      } else {
        val scroll = rememberScrollState()
        LaunchedEffect(highlighted) {
          val key = highlighted ?: return@LaunchedEffect
          if (group.entries.none { it.key == key }) return@LaunchedEffect
          kotlinx.coroutines.delay(50)
          rowPositions[key]?.let { y -> if (reducedMotion) scroll.scrollTo(y) else scroll.animateScrollTo(y) }
          kotlinx.coroutines.delay(HIGHLIGHT_MILLIS)
          highlighted = null
          highlightedSetting = null
        }
        Page(group.title, scroll, backToIndex) {
          SettingsPageHeader("Ajustes · ${"%02d".format(groups.indexOf(group) + 1)}", group.title, group.summary)
          group.entries.forEach { entry -> EntryCard(entry, scroll) }
        }
      }
    }
  }

  if (confirmClearLogs) {
    CarbonDialog(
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

/**
 * The top of a page (1.77.0, Insto Carbon): a mono [kicker] in capitals over the [title] in the pill's editorial cut,
 * and the [summary] in Fog. The title is the page's heading for TalkBack; the kicker is decoration.
 */
@Composable
private fun SettingsPageHeader(kicker: String, title: String, summary: String?) {
  Column(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(kicker.uppercase(), style = com.example.ui.theme.InstoCarbon.kicker(), color = com.example.ui.theme.Ash,
      modifier = Modifier.clearAndSetSemantics {})
    Text(title, style = com.example.ui.theme.InstoCarbon.editorial(), color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.semantics { heading() })
    summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = com.example.ui.theme.Fog) }
  }
}

/**
 * A category on Ajustes' index (1.77.0): a graphite plate with its number in mono, its name in the editorial cut and
 * what is inside in one or two lines; «Revisar» in the kicker when one of its sections has a notice. 88 dp at least.
 */
@Composable
private fun SettingsGroupCard(
  number: Int,
  title: String,
  summary: String,
  attention: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val shape = com.example.ui.theme.InstoCarbon.card
  Row(
    modifier.fillMaxWidth().clip(shape).carbonPlate(shape, interactive = true)
      .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) { if (attention) stateDescription = "Requiere atención" }
      .heightIn(min = 88.dp).padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("%02d".format(number), style = com.example.ui.theme.InstoCarbon.kicker(), color = com.example.ui.theme.Ash,
          modifier = Modifier.clearAndSetSemantics {})
        if (attention) {
          Box(Modifier.padding(start = 10.dp).size(6.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(com.example.ui.theme.Paper))
          Text("REVISAR", style = com.example.ui.theme.InstoCarbon.kicker(), color = com.example.ui.theme.Paper,
            modifier = Modifier.padding(start = 6.dp).clearAndSetSemantics {})
        }
      }
      Text(title, style = com.example.ui.theme.InstoCarbon.editorial(22f), color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
      Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = com.example.ui.theme.Ash)
  }
}

/**
 * Apariencia (1.78.0): the three motion profiles in Carbon's segmented selector, what the chosen one does, and, when
 * Android's animations are off, that Insto stays still whatever is chosen here.
 */
@Composable
private fun AppearanceSettingsSection() {
  val context = LocalContext.current
  val profile = com.example.ui.theme.rememberMotionProfile()
  val androidStill = com.example.ui.theme.rememberReducedMotion()
  SettingsDescription("La misma estética con más o menos movimiento. Se aplica a toda la app y al panel.")
  com.example.ui.components.CarbonSegmented(
    options = com.example.ui.theme.MotionProfile.entries,
    selected = profile,
    onSelect = { com.example.ui.theme.MotionProfiles.set(context, it) },
    label = { it.title.removePrefix("Carbon ") },
    tag = { "appearance_motion_${it.key}" },
  )
  Text(profile.title, style = MaterialTheme.typography.titleSmall)
  SettingsDescription(profile.summary)
  if (androidStill) SettingsDescription("Android tiene las animaciones desactivadas: Insto no se mueve, sea cual sea el perfil.")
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
    "Escribí una palabra o frase por línea. Si aparece en un pedido, se le envía al agente el texto desgrabado. Dejá el campo vacío para desactivar el envío directo."
  })
  fields.forEachIndexed { index, (_, label) ->
    CarbonTextField(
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
