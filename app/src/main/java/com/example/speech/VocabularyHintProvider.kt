package com.example.speech

import android.content.Context
import com.example.data.AssistantPreferences
import com.example.data.LearnedPhraseStore
import com.example.phone.ConfiguredRoutineStore
import com.example.phone.MusicCatalogRefresh
import com.example.phone.MusicCatalogStore
import com.example.phone.SavedPlacesRepository
import com.example.phone.launcherApps
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VocabularyHintProvider(
  private val context: Context,
  private val learnedPhrases: LearnedPhraseStore,
) {
  private var refreshJob: Job? = null
  private var lastOptions: Options? = null
  @Volatile private var cachedPrompt: String? = null
  /** Gemini Transcribe 1's `custom_vocabulary`, built from the same sources in the same pass. */
  @Volatile private var cachedTerms: List<String> = emptyList()
  /** Gemini Transcribe Live 1's `customVocabulary` (1.72.0): the same pass, its own order and size. */
  @Volatile private var cachedLiveTerms: List<String> = emptyList()

  private data class Options(val enabled: Boolean, val includeContacts: Boolean, val contacts: List<String>)

  fun cached(): String? = cachedPrompt

  /** The terms for Gemini Transcribe 1; empty while the vocabulary is off or not built yet. */
  fun cachedTerms(): List<String> = cachedTerms

  /** The terms for Gemini Transcribe Live 1; empty while the vocabulary is off or not built yet. */
  fun cachedLiveTerms(): List<String> = cachedLiveTerms

  /** Forces the next [refresh] to rebuild, after routines, places or phrases changed outside the preferences. */
  fun invalidate() {
    refreshJob?.cancel()
    lastOptions = null
    cachedPrompt = null
    cachedTerms = emptyList()
    cachedLiveTerms = emptyList()
  }

  // Called on the main thread. Only the completed snapshot is read by the upload worker.
  fun refresh(scope: CoroutineScope, prefs: AssistantPreferences) {
    val includeContacts = prefs.groqVocabularyEnabled && prefs.groqPinnedContactHintsEnabled
    val contacts = if (includeContacts) {
      // 1.67.0: after the move the agent's name is its Dot's (from memory, no disk on this thread), not the contact's.
      val agent = com.example.phone.AgentIdentity.current.takeIf { it != com.example.phone.AgentIdentity.LEGACY }
      listOfNotNull(agent ?: prefs.pinnedContact?.let { contact -> contact.displayName.takeUnless { it == contact.phoneNumber } },
        prefs.contextRule.drivingContact?.let { contact -> contact.displayName.takeUnless { it == contact.phoneNumber } })
    } else emptyList()
    val options = Options(prefs.groqVocabularyEnabled, includeContacts, contacts)
    if (options != lastOptions) {
      // Drop any snapshot made with a previous selection before rebuilding.
      cachedPrompt = null
      cachedTerms = emptyList()
      cachedLiveTerms = emptyList()
      refreshJob?.cancel()
      lastOptions = options
    } else if (refreshJob?.isActive == true) return
    if (!options.enabled) return

    refreshJob = scope.launch {
      val (prompt, terms, liveTerms) = withContext(Dispatchers.IO) {
        val routines = runCatching {
          ConfiguredRoutineStore(File(context.noBackupFilesDir, "configured-routines.json")).read().map { it.name }
        }.getOrDefault(emptyList())
        val places = runCatching { SavedPlacesRepository(context).aliases() }.getOrDefault(emptyList())
        val learned = learnedPhrases.uiSettings.first()
        val phrases = if (learned.enabled) {
          learned.entries.sortedByDescending { it.uses }.map { it.phrase }
        } else emptyList()
        val apps = runCatching { launcherApps(context).map { it.label }.sorted() }.getOrDefault(emptyList())
        val custom = runCatching { CustomVocabularyStore.of(context).load().promptTerms }.getOrDefault(emptyList())
        // 1.57.0: primero los nombres canónicos que la persona confirmó (nunca lo mal oído), después sus artistas más
        // escuchados; siempre dentro del mismo cupo musical, que no desplaza rutinas, contactos, apps ni lugares.
        val aliases = runCatching { com.example.phone.MusicAliasStore(context).read() }.getOrDefault(emptyList())
        val catalog = runCatching { MusicCatalogStore(context).read() }.getOrNull()
        val music = runCatching {
          VocabularyHints.musicTerms(com.example.phone.MusicAliases.canonicals(aliases, VocabularyHints.MUSIC_TERMS),
            catalog?.topArtists(VocabularyHints.MUSIC_TERMS).orEmpty())
        }.getOrDefault(emptyList())
        // Gemini Transcribe 1: the same catalog, without Whisper's 12 names and 180 characters.
        val geminiMusic = runCatching {
          VocabularyHints.geminiMusicTerms(com.example.phone.MusicAliases.canonicals(aliases, VocabularyHints.GEMINI_MUSIC_TERMS),
            catalog?.topArtists(VocabularyHints.GEMINI_MUSIC_TERMS).orEmpty())
        }.getOrDefault(emptyList())
        // El catálogo se refresca aparte, en segundo plano; este prompt usa lo que ya está guardado.
        MusicCatalogRefresh.request(context)
        Triple(VocabularyHints.build(routines, places, phrases, apps, options.contacts, options.includeContacts, custom = custom, music = music),
          VocabularyHints.geminiVocabulary(routines, places, phrases, apps, options.contacts, options.includeContacts,
            custom = custom, music = geminiMusic),
          VocabularyHints.liveVocabulary(routines, places, phrases, apps, options.contacts, options.includeContacts,
            custom = custom, music = geminiMusic))
      }
      cachedPrompt = prompt
      cachedTerms = terms
      cachedLiveTerms = liveTerms
    }
  }
}
