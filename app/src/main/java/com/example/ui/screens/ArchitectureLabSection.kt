package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.lab.ArchitectureComparison
import com.example.lab.ArchitectureRunFile
import com.example.lab.LabRealProviders
import com.example.shadow.ShadowRecord
import com.example.shadow.ShadowReport
import com.example.shadow.ShadowSettings
import com.example.shadow.ShadowStore
import com.example.shadow.ShadowVerdict
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Comparación de arquitecturas» and «Modo sombra» of the routing Lab (docs/DECISIONS-MULTIDIMENSIONAL.md). Nothing is
 * sent before a dialog says what, to whom and how much; nothing here executes, delivers or teaches anything.
 */
@Composable
internal fun ArchitectureLabSection() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var includeD1 by remember { mutableStateOf(false) }
  var asking by remember { mutableStateOf<ArchitectureComparison.Kind?>(null) }
  var resumeAsked by remember { mutableStateOf(false) }
  var running by remember { mutableStateOf<Job?>(null) }
  var progress by remember { mutableStateOf<ArchitectureComparison.Progress?>(null) }
  var report by remember { mutableStateOf<String?>(null) }
  var notice by remember { mutableStateOf<String?>(null) }
  var waitingFor by remember { mutableStateOf<String?>(null) }
  var shadow by remember { mutableStateOf(ShadowSettings()) }
  var records by remember { mutableStateOf<List<ShadowRecord>>(emptyList()) }
  var askShadow by remember { mutableStateOf(false) }
  var askDelete by remember { mutableStateOf(false) }
  var includeText by remember { mutableStateOf(false) }
  val store = remember { ShadowStore.of(context) }
  // A comparison needs the network: with the screen off Android may cut it, so the screen stays on while it runs.
  val view = LocalView.current
  DisposableEffect(running) {
    view.keepScreenOn = running != null
    onDispose { view.keepScreenOn = false }
  }

  LaunchedEffect(Unit) {
    withContext(Dispatchers.IO) {
      progress = ArchitectureRunFile.read(context)
      shadow = store.settings()
      records = store.records()
    }
  }

  fun saveShadow(value: ShadowSettings) {
    shadow = value
    scope.launch(Dispatchers.IO) { com.example.shadow.ShadowDecisions.save(store, value) }
  }

  fun report(current: ArchitectureComparison.Progress) {
    val s = ShadowReport.summary(records)
    report = ArchitectureComparison.report(current, LabRealProviders::schemaOf, s.reviewedTotal, s.classicRight, s.multiRight)
  }

  fun run(start: ArchitectureComparison.Progress, includeDecision1: Boolean) {
    if (running != null) return
    notice = null
    running = scope.launch {
      try {
        val models = withContext(Dispatchers.Default) { LabRealProviders.architectureModels(context, includeDecision1) }
        val done = withContext(Dispatchers.IO) {
          ArchitectureComparison(models, waiting = { waitingFor = it }).run(start) { saved ->
            ArchitectureRunFile.write(context, saved)
            progress = saved
          }
        }
        report(done)
      } catch (cancelled: CancellationException) {
        notice = "Comparación cancelada. Podés reanudarla sin repetir lo ya respondido."
        throw cancelled
      } catch (paused: ArchitectureComparison.Paused) {
        notice = "Comparación en pausa. ${paused.reason}"
      } catch (error: Exception) {
        notice = "No se pudo comparar: ${error.message ?: error::class.simpleName}"
      } finally {
        running = null
        waitingFor = null
      }
    }
  }

  fun share(text: String, type: String, subject: String) = runCatching {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type)
      .putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, subject), "Compartir")
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }.onFailure { notice = "No hay una app para compartir el texto." }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SettingsGroupHeader("Comparación de arquitecturas")
    SettingsDescription("Compara Decisions clásica y multidimensional con frases de prueba de Insto, con resultados " +
      "esperados fijos. Solo clasifica: no ejecuta ni envía nada.")
    val available = LabRealProviders.available(context)
    SettingsSwitch("Incluir Decision 1", includeD1, { includeD1 = it }, "Suma una tercera variante: más pedidos.",
      enabled = running == null)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      ArchitectureComparison.Kind.entries.forEach { kind ->
        TextButton(onClick = { asking = kind }, enabled = available && running == null,
          modifier = Modifier.heightIn(min = 48.dp).testTag("architecture_${kind.id}")) {
          Text("${kind.label} (${kind.cases.size})")
        }
      }
    }
    progress?.let { current ->
      Text("${current.kind.label}: ${current.answers.size}/${current.total}", style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      waitingFor?.takeIf { running != null }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (running != null) TextButton(onClick = { running?.cancel() }) { Text("Cancelar") }
        else if (!current.done) TextButton(onClick = { resumeAsked = true }, enabled = available) { Text("Reanudar") }
        if (running == null && current.answers.isNotEmpty()) TextButton(onClick = { report(current) }) { Text("Ver informe") }
        if (running == null) TextButton(onClick = {
          progress = null; report = null
          scope.launch(Dispatchers.IO) { ArchitectureRunFile.delete(context) }
        }) { Text("Descartar") }
      }
    }
    report?.let { text ->
      Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        text.lines().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
      }
      TextButton(onClick = {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Comparación de arquitecturas", text))
        notice = "Informe copiado."
      }) { Text("Copiar informe") }
    }

    SettingsGroupHeader("Modo sombra")
    SettingsSwitch("Modo sombra de Decisions", shadow.enabled, { on ->
      if (on) askShadow = true else saveShadow(shadow.copy(enabled = false))
    }, if (shadow.enabled) "Compara una muestra de tus pedidos con la arquitectura multidimensional" +
      (shadow.endsAt?.let { " hasta el " + java.text.SimpleDateFormat("d/M HH:mm", java.util.Locale.ROOT).format(java.util.Date(it)) } ?: "") +
      ". No cambia lo que hace Insto." else "Apagado. No envía nada.", enabled = shadow.enabled || available)
    SettingsDescription("Muestra de pedidos")
    SettingsChoices(ShadowSettings.RATES, shadow.ratePercent, { saveShadow(shadow.copy(ratePercent = it)) }, { "$it %" })
    SettingsDescription("Máximo por día")
    SettingsChoices(ShadowSettings.DAILY_MAX, shadow.dailyMax, { saveShadow(shadow.copy(dailyMax = it)) }, { "$it" })
    SettingsDescription("Tokens por día")
    SettingsChoices(ShadowSettings.DAILY_TOKENS, shadow.dailyTokens, { saveShadow(shadow.copy(dailyTokens = it)) }, { "$it" })
    SettingsDescription("Duración (termina sola)")
    SettingsChoices(ShadowSettings.DAYS, shadow.days, { saveShadow(shadow.copy(days = it)) },
      { if (it == 1) "1 día" else "$it días" })
    SettingsSwitch("Guardar el texto de las diferencias", shadow.keepText, { saveShadow(shadow.copy(keepText = it)) },
      "Solo en este teléfono, para revisarlas. Apagado, se guardan las categorías y los números.")

    val discrepancies = records.filter { it.discrepancy }
    if (records.isNotEmpty()) {
      Text(ShadowReport.text(records, shadow).lines().take(6).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
      discrepancies.takeLast(20).reversed().forEach { record ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("${record.classic.choice} → ${record.multi?.choice}" + (record.text?.let { " · «$it»" } ?: ""),
            style = MaterialTheme.typography.bodyMedium)
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ShadowVerdict.entries.forEach { verdict ->
              TextButton(onClick = {
                scope.launch {
                  withContext(Dispatchers.IO) { store.review(record.id, if (record.verdict == verdict) null else verdict) }
                  records = withContext(Dispatchers.IO) { store.records() }
                }
              }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text((if (record.verdict == verdict) "✓ " else "") + verdict.label)
              }
            }
          }
        }
      }
      SettingsSwitch("Incluir textos al exportar", includeText, { includeText = it },
        "Apagado, el informe no lleva ningún pedido.")
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = {
          context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
            ClipData.newPlainText("Modo sombra", ShadowReport.text(records, shadow, includeText)))
          notice = "Informe copiado."
        }) { Text("Copiar") }
        TextButton(onClick = { share(ShadowReport.text(records, shadow, includeText), "text/plain", "Insto: modo sombra") }) { Text("Compartir") }
        TextButton(onClick = { share(ShadowReport.json(records, includeText), "application/json", "Insto: modo sombra (JSON)") }) { Text("JSON") }
        TextButton(onClick = { share(ShadowReport.csv(records, includeText), "text/csv", "Insto: modo sombra (CSV)") }) { Text("CSV") }
        TextButton(onClick = { askDelete = true }) { Text("Borrar") }
      }
    }
    notice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }
  }

  asking?.let { kind ->
    CarbonDialog(onDismissRequest = { asking = null },
      title = { Text("¿Comparar las arquitecturas?") },
      text = { Text(LabRealProviders.architectureDisclosure(kind, includeD1)) },
      confirmButton = { TextButton(onClick = {
        asking = null
        val models = LabRealProviders.architectures(includeD1).map { (m, a) -> LabRealProviders.variantName(m, a) }
        val start = ArchitectureComparison.Progress(kind, models)
        progress = start
        report = null
        run(start, includeD1)
      }) { Text("Autorizar y comparar") } },
      dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancelar") } })
  }

  if (resumeAsked) progress?.let { current ->
    val withD1 = current.models.size == LabRealProviders.ARCHITECTURES.size
    CarbonDialog(onDismissRequest = { resumeAsked = false },
      title = { Text("¿Reanudar la comparación?") },
      text = { Text(LabRealProviders.architectureDisclosure(current.kind, withD1, current.total - current.answers.size)) },
      confirmButton = { TextButton(onClick = { resumeAsked = false; run(current, withD1) }) { Text("Autorizar y reanudar") } },
      dismissButton = { TextButton(onClick = { resumeAsked = false }) { Text("Cancelar") } })
  }

  if (askShadow) CarbonDialog(onDismissRequest = { askShadow = false },
    title = { Text("¿Activar el modo sombra?") },
    text = { Text(shadowDisclosure(shadow)) },
    confirmButton = { TextButton(onClick = {
      askShadow = false
      saveShadow(shadow.started(System.currentTimeMillis()))
    }) { Text("Activar") } },
    dismissButton = { TextButton(onClick = { askShadow = false }) { Text("Cancelar") } })

  if (askDelete) CarbonDialog(onDismissRequest = { askDelete = false },
    title = { Text("¿Borrar los datos del modo sombra?") },
    text = { Text("Se borran todas las comparaciones, sus revisiones y el uso del día. Los ajustes quedan.") },
    confirmButton = { TextButton(onClick = {
      askDelete = false
      scope.launch {
        withContext(Dispatchers.IO) { com.example.shadow.ShadowDecisions.clear(store) }
        records = emptyList()
        notice = "Datos del modo sombra borrados."
      }
    }) { Text("Borrar") } },
    dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancelar") } })
}

/** What activating the shadow mode means, said before it is on. */
internal fun shadowDisclosure(s: ShadowSettings): String =
  "Después de que Insto resuelve un pedido, el ${s.ratePercent} % de los elegibles se vuelve a enviar a Gemini " +
    "Decisions con tu clave, con la arquitectura multidimensional, solo para comparar: como mucho ${s.dailyMax} " +
    "pedidos extra y ${s.dailyTokens} tokens por día, durante ${s.days} ${if (s.days == 1) "día" else "días"}; después " +
    "se apaga solo. Se envía el mismo texto que ya recibió Decisions. No se envían pedidos con datos sensibles (claves, " +
    "números, correos, mensajes, salud), ni sin conexión, ni con Solo local. Nunca demora ni cambia lo que hace Insto: " +
    "no ejecuta, no aprende ni toca los circuitos. Los resultados quedan solo en este teléfono. Para pararlo, apagá " +
    "este interruptor; «Borrar» elimina todo lo guardado."
