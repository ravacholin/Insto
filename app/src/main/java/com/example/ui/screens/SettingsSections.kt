package com.example.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.data.AssistantPreferences
import com.example.data.AssistantRoutingSettings
import com.example.data.FloatingPillMode
import com.example.data.PingActionLog
import com.example.phone.AgentIdentity
import com.example.phone.AssistantRouting
import com.example.speech.GroqSettingsActivity
import com.example.speech.StoredKey
import com.example.ui.AccessibilitySetup
import com.example.ui.PingAssistUiState
import com.example.ui.SettingsIndex
import com.example.ui.components.CarbonTextField
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Keys of the rows that the home can open directly (readiness card, health badge, agent summary). */
internal object SettingsKeys {
  const val ASSISTANT = "assistant"
  const val ACCESSIBILITY = "accessibility"
  const val BANKING = "banking"
  const val HEALTH = "health"
  const val PROPOSALS = "proposals"
  /** Puesta a punto (1.63.0): what is still to turn on, the orb and, until the move, the WhatsApp contact. */
  const val WHATSAPP = "whatsapp"
  /** Slack y tu Dot (1.67.0): the token, the Dot, the test message and the move. */
  const val AGENT = "agent"
}

/**
 * What a section of [SettingsIndex] shows: one line of [status], readable without opening it, and its [content]. Its
 * place, its name and its keywords are the index's; [title] is only for a name with the agent's in it.
 */
internal class SettingsEntry(
  val key: String,
  val status: String?,
  val title: String = checkNotNull(SettingsIndex.section(key)) { key }.title,
  val content: @Composable ColumnScope.() -> Unit,
)

/** The state the rows show that is not in the assistant's preferences. One read of small files: off the main thread. */
internal data class SettingsStatus(
  val agent: String,
  val agentStatus: String,
  val migrated: Boolean,
  val groqKey: StoredKey.Status,
  val geminiKey: StoredKey.Status,
  val geminiEnabled: Boolean,
  val proposals: Boolean,
  val autoRouting: Boolean,
  val chatGptText: Boolean,
  val chatGptScreenshots: Boolean,
  val inicio: String,
  val liveUpdates: Boolean,
  val alarmVoice: Boolean,
  val screenshots: Boolean,
  val bankingAuto: Boolean,
  val whatsappReply: Boolean,
  val context: Boolean,
) {
  companion object {
    fun read(context: Context): SettingsStatus {
      val gemini = com.example.phone.GeminiSettings(context)
      val chatGpt = com.example.assist.ChatGptSettings(context)
      return SettingsStatus(
        agent = AgentIdentity.name(context),
        agentStatus = dotSlackStatus(context),
        migrated = com.example.phone.DotMigration.done(context),
        groqKey = com.example.speech.GroqKeyStore(context).read().status,
        geminiKey = gemini.keyStatus(),
        geminiEnabled = gemini.isEnabled(),
        proposals = com.example.phone.InstinctProposalSettings(context).isEnabled(),
        autoRouting = AssistantRoutingSettings(context).autoRouting(),
        chatGptText = chatGpt.autoSendText(),
        chatGptScreenshots = chatGpt.autoSendScreenshots(),
        inicio = com.example.ui.InicioLayout.summary(com.example.ui.InicioLayoutStore(context).read()),
        liveUpdates = com.example.phone.LiveUpdateSettings(context).read().enabled,
        alarmVoice = com.example.alarmvoice.AlarmVoiceSettings(context).isEnabled(),
        screenshots = com.example.assist.ScreenshotSettings(context).enabled(),
        bankingAuto = com.example.banking.BankingModeAndroid.BankingAutoSettings(context).config().enabled,
        whatsappReply = com.example.phone.WhatsAppReplySettings.isEnabled(context),
        context = com.example.context.ContextSettings(context).enabled(),
      )
    }
  }
}

private fun onOff(on: Boolean) = if (on) "Activado" else "Desactivado"

private fun keyLabel(status: StoredKey.Status) = when (status) {
  StoredKey.Status.PRESENT -> "con clave"
  StoredKey.Status.UNREADABLE -> "clave ilegible"
  else -> "sin clave"
}

/** The content of every section of [SettingsIndex], by key; [state] is null until it has been read. */
@Composable
internal fun settingsEntries(
  uiState: PingAssistUiState,
  state: SettingsStatus?,
  /** Learned phrases saved, null if not read yet; -1 with the feature off. */
  learnedPhrases: Int?,
  healthIssues: Int,
  onChanged: () -> Unit,
  onOpenHealth: () -> Unit,
  onConfigurationImported: () -> Unit,
  onToggleEyesFreeCues: (Boolean) -> Unit,
  onTestAudioCue: () -> Unit,
  onSetDefaultAssistantClick: () -> Unit,
  onClearLogs: () -> Unit,
  setup: @Composable ColumnScope.() -> Unit,
): Map<String, SettingsEntry> {
  val context = LocalContext.current
  val prefs = uiState.preferences
  val system = uiState.systemState
  val agent = state?.agent ?: AgentIdentity.current
  val motion = com.example.ui.theme.rememberMotionProfile().title
  fun openVoice(section: String) = context.startActivity(Intent(context, GroqSettingsActivity::class.java)
    .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, section).putExtra(GroqSettingsActivity.EXTRA_STAY, true))

  return listOf(
    // Asistente y panel
    SettingsEntry(SettingsKeys.WHATSAPP, state?.let {
      if (it.migrated) "Destino: $agent por Slack" else prefs.pinnedContact?.displayName?.let { name -> "Contacto: $name" } ?: "Sin contacto elegido"
    }, content = setup),
    SettingsEntry(SettingsKeys.ASSISTANT, if (system.isDefaultAssistant) "Insto está elegido" else "Sin elegir") {
      SettingsDescription(
        if (system.isDefaultAssistant) "Insto está activo como asistente de Android."
        else "Elegí Insto en Android para abrir el panel flotante y hablar o escribir.",
        modifier = Modifier.testTag("floating_assistant_hint"),
      )
      OutlinedButton(onClick = onSetDefaultAssistantClick, modifier = Modifier.testTag("set_default_assistant_button")) {
        Text(if (system.isDefaultAssistant) "Cambiar asistente" else "Elegir asistente")
      }
    },
    SettingsEntry(SettingsKeys.ACCESSIBILITY, when {
      system.isAutoSendEnabled && system.needsAccessibilityReactivation -> "Reactivala para capturar la pantalla"
      system.isAutoSendEnabled -> "Activada"
      else -> "Desactivada"
    }) {
      AccessibilitySettingsSection(prefs, system.isAutoSendEnabled, system.needsAccessibilityReactivation)
    },
    SettingsEntry("panel", if (prefs.floatingPillMode == FloatingPillMode.OFF) "Botón flotante: desactivado"
      else "Botón flotante: ${prefs.floatingPillMode.label.lowercase()}") {
      PanelSettingsSection(prefs, accessibilityOn = system.isAutoSendEnabled)
    },
    SettingsEntry(SettingsKeys.BANKING, state?.let {
      if (it.bankingAuto) "Automático con apps bancarias" else "Solo manual: 2 minutos"
    }) { BankingModeSettingsSection() },

    // Inicio y apariencia
    SettingsEntry("inicio", state?.inicio) { InicioLayoutSettingsSection() },
    SettingsEntry("appearance", "Movimiento: $motion") { AppearanceSettingsSection() },
    // 1.52.0; 1.60.0: notificaciones en curso comunes (docs/NOTIFICACIONES-EN-CURSO.md).
    SettingsEntry("statusbar", state?.let {
      if (it.liveUpdates) "Temporizadores, cronómetro y escenas con fin" else "Desactivadas"
    }) { StatusBarSettingsSection() },

    // Voz e IA
    SettingsEntry("providers", state?.let {
      "Groq: ${keyLabel(it.groqKey)} · Gemini: " +
        if (it.geminiKey == StoredKey.Status.PRESENT) (if (it.geminiEnabled) "activo" else "desactivado") else keyLabel(it.geminiKey)
    }) {
      SettingsGroupHeader("Transcripción")
      SettingsDescription("Convierte tu voz en texto: la clave de Groq, el motor, el idioma y el respaldo sin Internet.")
      OutlinedButton(onClick = { openVoice(GroqSettingsActivity.PROVIDER_GROQ) }) { Text("Configurar transcripción") }
      SettingsGroupHeader("Interpretación")
      SettingsDescription("Gemini ayuda a entender los pedidos que los comandos del teléfono no reconocen.")
      OutlinedButton(onClick = { openVoice(GroqSettingsActivity.PROVIDER_GEMINI) }) { Text("Configurar Gemini") }
      CustomVocabularySection()
    },
    // docs/MODELOS-IA.md: profile, models per function and their diagnostics; never in the pill.
    SettingsEntry("ai_models", "Perfil: ${prefs.aiModels.profile.label}") { AiModelCenterSection(prefs) },
    SettingsEntry("answers", prefs.answerSpeech.label) { AnswerSettingsSection(prefs) },
    SettingsEntry("feedback", if (prefs.eyesFreeAudioCues) "Avisos sonoros: activados" else "Avisos sonoros: desactivados") {
      SettingsSwitch("Avisos al grabar y enviar", prefs.eyesFreeAudioCues, onToggleEyesFreeCues,
        "Reproduce señales distintas al empezar a grabar, al enviar y si ocurre un error.")
      OutlinedButton(onClick = onTestAudioCue, modifier = Modifier.testTag("test_audio_cue_button")) {
        Text("Probar aviso de grabación")
      }
    },
    SettingsEntry("phrases", learnedPhrases?.let {
      when (it) { -1 -> "Desactivadas"; 0 -> "Ninguna guardada"; 1 -> "1 frase"; else -> "$it frases" }
    }) {
      SettingsDescription("Atajos con tus palabras: elegí qué hace Insto cuando decís una frase. Podés agregarlas, editarlas y borrarlas.")
      OutlinedButton(onClick = { openVoice(GroqSettingsActivity.SECTION_PHRASES) }) { Text("Editar frases") }
    },
    SettingsEntry("alarmvoice", state?.let { "Callar o posponer con la voz: ${if (it.alarmVoice) "activado" else "desactivado"}" }) {
      AlarmVoiceSettingsSection()
    },

    // Agente y ChatGPT
    SettingsEntry(SettingsKeys.AGENT, state?.agentStatus) { DotSlackSettingsSection(onChanged = onChanged) },
    SettingsEntry("routing", state?.let { if (it.autoRouting) "Decide entre ChatGPT y $agent" else "Siempre te pregunta" }) {
      DestinationRoutingSettingsSection(agent)
    },
    SettingsEntry(SettingsKeys.PROPOSALS, state?.let { "Órdenes de $agent: ${if (it.proposals) "activadas" else "desactivadas"}" },
      title = "Propuestas de $agent") {
      InstinctProposalSettingsSection(prefs.pinnedContact, prefs.preferredFlavor)
    },
    SettingsEntry("chatgpt", state?.let {
      when {
        it.chatGptText && it.chatGptScreenshots -> "Automático: consultas y capturas"
        it.chatGptText -> "Automático: consultas"
        it.chatGptScreenshots -> "Automático: capturas"
        else -> "Las deja listas para que las envíes vos"
      }
    }) { ChatGptSettingsSection() },
    SettingsEntry("screen", state?.let {
      stringResource(if (it.screenshots) R.string.settings_screen_on else R.string.settings_screen_off)
    }) { ScreenshotSettingsSection() },

    // Personal
    SettingsEntry("contacts", "Apodos y contactos elegidos") { ContactMemorySettingsSection() },
    SettingsEntry("places", "Casa y trabajo, con su wifi") { PlacesSettingsSection() },
    SettingsEntry("notes", "Listas con casillas y notas sueltas") { NotesSettingsSection() },
    SettingsEntry("reminders", "Avisos a una hora o cuando pasa algo en el teléfono") { UserRemindersSettingsSection() },
    SettingsEntry("context", state?.let { "Entender lo que compartís: ${if (it.context) "activado" else "desactivado"}" }) {
      ContextSettingsSection()
    },

    // Automatización
    SettingsEntry("scenes", "Varios ajustes con una frase") { ScenesSettingsSection() },
    SettingsEntry("routines", "Las que guardaste diciendo «guardá eso como…»") { RoutinesSettingsSection() },
    SettingsEntry("proactive", "Escenas, lluvia y feriados, por notificación") { ProactiveSettingsSection() },
    SettingsEntry("habits", onOff(prefs.habitSuggestions)) { HabitSettingsSection(prefs) },
    SettingsEntry("shortcuts", "Atajos de apps de Android") { AppShortcutSettings() },

    // Servicios
    SettingsEntry("weather", "Localidad habitual y alias de consultas") {
      WeatherHomeSection()
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      SettingsGroupHeader("Alias")
      RoutingAliasesSection(weather = true)
    },
    SettingsEntry("routes", "Cuánto tardás y «llevame», con Google Routes") { RouteSettingsSection() },
    SettingsEntry("spotify", "Cuenta, reproducción y diagnóstico") { SpotifySettingsSection() },
    SettingsEntry("omniremote", "Control de dispositivos de la casa") { OmniremoteSettingsSection() },
    SettingsEntry("whatsapp_reply", state?.let { "Respuesta directa: ${if (it.whatsappReply) "activada" else "desactivada"}" }) {
      WhatsAppReplySettingsSection()
    },

    // Mantenimiento
    SettingsEntry(SettingsKeys.HEALTH,
      if (healthIssues > 0) "$healthIssues ${if (healthIssues == 1) "cosa" else "cosas"} para revisar" else "Sin problemas activos") {
      SettingsDescription("Comprueba permisos, servicios y proveedores, y arregla lo que puede.")
      OutlinedButton(onClick = onOpenHealth) { Text("Abrir Centro de salud") }
    },
    SettingsEntry("backup", "Exportar o importar la configuración") { BackupRestoreSettings(onImported = onConfigurationImported) },
    SettingsEntry("activity", when (val count = prefs.recentLogs.size) {
      0 -> "Sin registros"; 1 -> "1 registro"; else -> "$count registros"
    }) { ActivityLogSection(prefs.recentLogs, onClearLogs) },
  ).associateBy { it.key }
}

@Composable
private fun AccessibilitySettingsSection(prefs: AssistantPreferences, enabled: Boolean, needsReactivation: Boolean) {
  val context = LocalContext.current
  SettingsDescription(
    if (enabled) "Está activada. La usan la tecla de volumen, el botón flotante, la captura de pantalla y el envío automático."
    else "Activá «Insto · accesibilidad» en Android para usar la tecla de volumen, el botón flotante, la captura de pantalla " +
      "y el envío automático.",
  )
  if (enabled && needsReactivation) {
    Text(stringResource(R.string.settings_accessibility_reactivate),
      style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("accessibility_reactivate_hint"))
    SettingsDescription(stringResource(R.string.settings_accessibility_reactivate_detail))
  }
  OutlinedButton(onClick = { AccessibilitySetup.open(context) }, modifier = Modifier.testTag("open_accessibility_settings")) {
    Text("Abrir Accesibilidad")
  }
  HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
  AutoSendDiagnostics(prefs.preferredFlavor)
}

/** 1.79.0: off by default. */
@Composable
private fun WhatsAppReplySettingsSection() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var enabled by remember { mutableStateOf(com.example.phone.WhatsAppReplySettings.enabledNow) }
  LaunchedEffect(Unit) {
    enabled = kotlinx.coroutines.withContext(Dispatchers.IO) { com.example.phone.WhatsAppReplySettings.isEnabled(context) }
  }
  SettingsSwitch("Responder WhatsApp desde Insto", enabled, { value ->
    enabled = value
    scope.launch(Dispatchers.IO) { com.example.phone.WhatsAppReplySettings.setEnabled(context, value) }
  }, "«Respondele a Juan que sí»: si hay una notificación de WhatsApp de esa persona, la respuesta sale desde ahí, " +
    "sin abrir WhatsApp; si no, se manda por WhatsApp como siempre. Siempre te pide confirmación.")
  SettingsDescription("Privacidad: solo para WhatsApp, Insto guarda en memoria el nombre de la conversación y su botón " +
    "de responder, como mucho 20 y por 6 horas. Nunca lee ni guarda el texto de los mensajes, y nada de esto va a " +
    "una IA ni al Dot. Necesita el acceso a notificaciones. Los grupos solo se responden si decís su nombre exacto.")
}

@Composable
private fun ActivityLogSection(logs: List<PingActionLog>, onClear: () -> Unit) {
  var confirm by rememberSaveable { mutableStateOf(false) }
  if (logs.isEmpty()) {
    SettingsDescription("Todavía no hay envíos registrados.")
    return
  }
  logs.take(5).forEach { log ->
    val time = remember(log.timestampMillis) { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(log.timestampMillis)) }
    Column {
      Text("${log.statusLabel} (${log.contactName})", style = MaterialTheme.typography.bodyMedium)
      SettingsDescription(time)
    }
  }
  TextButton(onClick = { confirm = true }) { Text("Borrar historial", color = MaterialTheme.colorScheme.error) }
  if (confirm) CarbonDialog(
    onDismissRequest = { confirm = false },
    title = { Text("¿Borrar la actividad reciente?") },
    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } },
    confirmButton = {
      TextButton(onClick = {
        confirm = false
        onClear()
      }) { Text("Borrar historial", color = MaterialTheme.colorScheme.error) }
    },
  )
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

/** The words of a request the person chose: the aliases of the weather, or what goes straight to the agent. */
@Composable
internal fun RoutingAliasesSection(weather: Boolean) {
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
