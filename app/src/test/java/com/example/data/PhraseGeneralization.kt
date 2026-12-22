package com.example.data

import kotlinx.coroutines.flow.first

/** Leaves [phrase] without its use with other values, as an imported or older entry may be: no production code turns it off alone. */
internal suspend fun LearnedPhraseStore.withoutOtherValues(phrase: String) {
  val entry = uiSettings.first().entries.single { it.phrase == phrase }
  import(LearnedPhraseStore.exportJson(listOf(entry.copy(generalize = false))))
}
