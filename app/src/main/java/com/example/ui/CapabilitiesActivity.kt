package com.example.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.assist.AssistActivity
import com.example.phone.LocalCounters
import com.example.ui.UserCapabilityCatalog.Requirement
import com.example.ui.components.SettingsCategory
import com.example.ui.components.SettingsTopBar
import com.example.ui.components.TracedTextField
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.PingAssistTheme

/**
 * «Qué puede hacer Insto» (1.44.0): [UserCapabilityCatalog] as a screen, opened from the Inicio, from the panel and by
 * voice («¿qué podés hacer?»). Categories unfold like Ajustes; the search ignores accents and capitals. Touching an
 * example opens the panel with the phrase in its field, without running it. A capability whose requirement is missing
 * shows in grey with «Necesita: …» and the button that gives it (the same destinations as the Inicio and Ajustes).
 */
class CapabilitiesActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )
    if (savedInstanceState == null) LocalCounters.add(LocalCounters.Key.CATALOG_OPENED)
    val opened = intent.getStringExtra(EXTRA_CATEGORY)?.takeIf { UserCapabilityCatalog.category(it) != null }
    setContent {
      PingAssistTheme {
        var missing by remember { mutableStateOf(PhoneReadiness.missing(this)) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { missing = PhoneReadiness.missing(this@CapabilitiesActivity) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          missing = PhoneReadiness.missing(this)
          // Denied for good: Android's page for Insto, where it is given by hand.
          if (!granted && pendingPermission?.let { shouldShowRequestPermissionRationale(it) } == false) PhoneReadiness.appDetails(this)
          pendingPermission = null
        }
        CapabilitiesScreen(
          opened = opened,
          missing = missing,
          onBack = ::finish,
          onExample = { text -> tryExample(this, text); finish() },
          onFix = { requirement ->
            val asked = PhoneReadiness.permission(requirement)
            if (asked != null) { pendingPermission = asked; permission.launch(asked) }
            else PhoneReadiness.fixFor(requirement)?.let { PhoneReadiness.open(this, it) }
          },
        )
      }
    }
  }

  private var pendingPermission: String? = null

  companion object {
    const val EXTRA_CATEGORY = "com.example.ui.CATALOG_CATEGORY"

    fun intent(context: Context, category: String? = null): Intent = Intent(context, CapabilitiesActivity::class.java)
      .apply { category?.takeIf { it.isNotEmpty() }?.let { putExtra(EXTRA_CATEGORY, it) } }

    /** The panel, with [text] in its field: nothing runs until the person sends it. */
    fun tryExample(context: Context, text: String) {
      LocalCounters.add(LocalCounters.Key.CATALOG_EXAMPLE_TRIED)
      runCatching {
        context.startActivity(Intent(context, AssistActivity::class.java)
          .putExtra(AssistActivity.EXTRA_PREFILL_TEXT, text)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
      }
    }
  }
}

@Composable
internal fun CapabilitiesScreen(
  opened: String?,
  missing: Set<Requirement>,
  onBack: () -> Unit,
  onExample: (String) -> Unit,
  onFix: (Requirement) -> Unit,
) {
  Scaffold(
    modifier = Modifier.imePadding(),
    containerColor = MaterialTheme.colorScheme.background,
    topBar = { SettingsTopBar("Qué puede hacer Insto", onBack = onBack) },
  ) { padding ->
    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
      Column(
        Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        CapabilitiesCatalog(opened, missing, onExample, onFix)
      }
    }
  }
}

/**
 * The catalog itself (1.63.0): search and categories, with no screen around it, so Inicio's «Aprender» shows the same
 * one as «Qué puede hacer Insto».
 */
@Composable
internal fun CapabilitiesCatalog(
  opened: String?,
  missing: Set<Requirement>,
  onExample: (String) -> Unit,
  onFix: (Requirement) -> Unit,
) {
  var query by rememberSaveable { mutableStateOf("") }
  var expanded by rememberSaveable { mutableStateOf(opened) }
  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TracedTextField(value = query, onValueChange = { query = it }, maxLines = 1,
          placeholder = { Text("Buscar: alarma, lista, clima…") },
          modifier = Modifier.fillMaxWidth().testTag("catalog_search"))
        if (query.isBlank()) {
          UserCapabilityCatalog.categories.forEach { category ->
            SettingsCategory(
              title = category.title,
              expanded = expanded == category.key,
              onClick = { expanded = if (expanded == category.key) null else category.key },
              status = category.capabilities.joinToString(" · ") { it.title },
              modifier = Modifier.testTag("catalog_category_${category.key}"),
            ) {
              category.capabilities.forEach { CapabilityBlock(it, missing, onExample, onFix) }
            }
          }
        } else {
          val hits = UserCapabilityCatalog.search(query)
          if (hits.isEmpty()) Text("No encontré nada con «${query.trim()}». Probá con otra palabra.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          hits.forEach { hit ->
            Text(hit.category.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CapabilityBlock(hit.capability, missing, onExample, onFix)
          }
        }
  }
}

@Composable
private fun CapabilityBlock(
  capability: UserCapabilityCatalog.Capability,
  missing: Set<Requirement>,
  onExample: (String) -> Unit,
  onFix: (Requirement) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val needs = capability.requirement?.takeIf { it in missing }
  val tone = if (needs != null) colors.onSurfaceVariant.copy(alpha = 0.6f) else colors.onSurface
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(capability.title, style = MaterialTheme.typography.titleSmall, color = tone)
    val context = androidx.compose.ui.platform.LocalContext.current
    val personal = androidx.compose.runtime.remember(capability) {
      UserCapabilityCatalog.examples(capability,
        runCatching { com.example.phone.SceneStore(context).read().map { it.name } }.getOrDefault(emptyList()),
        runCatching { com.example.phone.SavedPlacesRepository(context).aliases() }.getOrDefault(emptyList()))
    }
    personal.forEach { example ->
      Text("«$example»", style = MaterialTheme.typography.bodyMedium,
        color = if (needs != null) tone else colors.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
          .clickable(role = Role.Button, onClickLabel = "Probar en el panel") { onExample(example) }
          .padding(vertical = 8.dp).testTag("catalog_example"))
    }
    if (needs != null) {
      Text("Necesita: ${needs.label}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
      PhoneReadiness.fixFor(needs)?.let { fix ->
        OutlinedButton(onClick = { onFix(needs) }, shape = MaterialTheme.shapes.small,
          modifier = Modifier.heightIn(min = 48.dp).testTag("catalog_fix")) { Text(PanelErrors.label(fix)) }
      }
    }
  }
}
