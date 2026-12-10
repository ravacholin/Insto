package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.example.phone.ConfiguredRoutineStore
import com.example.phone.NotesStore
import com.example.phone.PanelHistory
import com.example.phone.RoutineDemonstration
import com.example.phone.SceneStore
import com.example.ui.SettingsIndex
import com.example.ui.UserCapabilityCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

internal sealed interface SearchHit {
  data class Section(val tab: InicioTab, val key: String? = null) : SearchHit
  data class Setting(val key: String) : SearchHit
  data class Example(val text: String) : SearchHit
}

private data class SearchGroup(
  val index: InicioSearchIndex<SearchHit>? = null,
  val failed: Boolean = false,
)

@Composable
private fun <T> rememberSearchGroup(active: Boolean, updates: Flow<T>, load: (T) -> List<Pair<String, SearchHit>>): SearchGroup {
  var group by remember { mutableStateOf(SearchGroup()) }
  LaunchedEffect(active, updates) {
    if (!active) return@LaunchedEffect
    updates.collectLatest { revision ->
      val index = withContext(Dispatchers.IO) {
        runCatching { InicioSearchIndex(load(revision).distinct(), SettingsIndex::normalized) }
      }
      group = index.fold({ SearchGroup(it) }, { group.copy(failed = true) })
    }
  }
  return group
}

@Composable
internal fun GlobalSearchResults(query: String, active: Boolean, onOpen: (SearchHit) -> Unit) {
  val context = LocalContext.current.applicationContext
  val notes = rememberSearchGroup(active, NotesStore.updates) { updated ->
    val book = updated?.prune(System.currentTimeMillis()) ?: NotesStore.of(context).read()
    book.lists.flatMap { list ->
      listOf("Lista ${list.name}" to SearchHit.Section(InicioTab.NOTAS, noteListKey(list.key))) +
        list.items.map { it.text to SearchHit.Section(InicioTab.NOTAS, noteItemKey(list.key, it.id)) }
    } + book.notes.map { it.text to SearchHit.Section(InicioTab.NOTAS, noteKey(it.id)) }
  }
  val log = rememberSearchGroup(active, PanelHistory.updates) {
    PanelHistory.recent(context).map { it.summary to SearchHit.Section(InicioTab.INICIO, it.id) }
  }
  val libraryUpdates = remember { combine(ConfiguredRoutineStore.updates, SceneStore.updates) { _, _ -> Unit } }
  val library = rememberSearchGroup(active, libraryUpdates) {
    RoutineDemonstration.demonstratedStrict(PanelHistory.routines(context))
      .map { it.name to SearchHit.Section(InicioTab.RUTINAS, routineKey(it.id)) } +
      SceneStore(context).readStrict().map { it.name to SearchHit.Section(InicioTab.RUTINAS, sceneKey(it.id)) }
  }
  val local = listOf("Notas y listas" to notes, "Bitácora" to log, "Rutinas y escenas" to library)
  val loading = local.any { (_, group) -> group.index == null && !group.failed }
  val incomplete = local.any { (_, group) -> group.failed }
  var matches by remember(query, local) { mutableStateOf<List<Pair<String, List<Pair<String, SearchHit>>>>?>(null) }
  LaunchedEffect(query, local, active) {
    if (!active) return@LaunchedEffect
    matches = withContext(Dispatchers.Default) {
      val normalized = SettingsIndex.normalized(query)
      val groups = local.map { (title, group) -> title to group.index?.search(normalized, 8).orEmpty() }
      val capabilities = UserCapabilityCatalog.search(query).take(6).map { hit ->
        val example = hit.capability.examples.firstOrNull()
        listOfNotNull(hit.capability.title, example).joinToString(" · ") to
          (example?.let { SearchHit.Example(it) } ?: SearchHit.Section(InicioTab.APRENDER))
      }
      val settings = SettingsIndex.search(query).take(8).map { hit ->
        (hit.setting?.title?.let { "${hit.section.title} › $it" } ?: hit.section.title) to SearchHit.Setting(hit.section.key)
      }
      (groups + listOf("Capacidades" to capabilities, "Ajustes" to settings)).filter { it.second.isNotEmpty() }
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.compact), modifier = Modifier.testTag("inicio_search_results")) {
    val shown = matches
    shown.orEmpty().forEach { (title, hits) ->
      SectionLabel(title.uppercase())
      hits.forEach { (text, target) -> ResultLine(text) { onOpen(target) } }
    }
    if (incomplete) Text("Algunas secciones no están disponibles.", color = MaterialTheme.colorScheme.error)
    if (loading || shown == null) Text("Buscando…", color = MaterialTheme.colorScheme.onSurfaceVariant)
    else if (shown.isEmpty()) Text("No encontré nada con «${query.trim()}».", color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
