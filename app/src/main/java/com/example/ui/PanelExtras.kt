package com.example.ui

import com.example.phone.NoteItem

/**
 * «¿La próxima vez lo hago sin IA?» (1.40.0): offered on the result card [cardId] of a request the model resolved.
 * [phrase] is what the person said, kept only in memory until the chip is touched or the card goes.
 */
data class LearnOffer(val cardId: Long, val phrase: String)

/** The panel's callbacks added in 1.40.0, in one place so the screen's signature stays short. */
data class PanelExtrasCallbacks(
  val onNotesToggle: (NotesCard, NoteItem) -> Unit = { _, _ -> },
  val onNotesShare: (NotesCard) -> Unit = {},
  val onNotesUndo: (NotesCard) -> Unit = {},
  /** «¿La próxima vez lo hago sin IA?»: save the phrase. */
  val onLearn: () -> Unit = {},
  /** A long press on that chip: «No preguntar por esto». */
  val onLearnNever: () -> Unit = {},
  /** «Otro Juan»: forget the remembered choice and choose again. */
  val onRechooseContact: () -> Unit = {},
  /** A touch on the follow-up listening's line: the microphone closes. */
  val onStopFollowUp: () -> Unit = {},
)
