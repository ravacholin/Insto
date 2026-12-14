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
  /** 1.44.0: a touch on the phrase heard puts it back in the field to correct it. */
  val onEditHeard: (String) -> Unit = {},
  /** «Recordar cómo se escribe» on a word of the phrase heard. */
  val onRememberWord: (String) -> Unit = {},
  /** La franja «Ahora». */
  val now: com.example.ui.components.NowStripActions = com.example.ui.components.NowStripActions(),
  /** The fix under an error ([PanelErrors]). */
  val onFix: (PanelFix) -> Unit = {},
  /** Whether a network error can wait in the queue («Mandarlo cuando haya conexión»). */
  val fixCanWait: () -> Boolean = { false },
  /** An error with a fix was shown (counted once). */
  val onFixShown: (String) -> Unit = {},
  /** 1.84.0: a long press on the destination tag: why it went there, its state and how to correct it. */
  val onExplainRoute: () -> Unit = {},
  /** 1.85.0: «Corregir interpretación» from the destination tag's menu: the learning editor with the latest request. */
  val onCorrectInterpretation: () -> Unit = {},
  /** 1.85.0: the quick destination selector of the composer (pill and Insto Main); null hides it. */
  val onChooseDestination: ((com.example.phone.ChosenDestination) -> Unit)? = null,
  /** «¿Qué podés hacer?»: the catalog. */
  val onOpenCatalog: () -> Unit = {},
  /** Insto Context (1.47.0): a chip of what Insto understood, and its long press (keep, discard, correct). */
  val onContextChip: (ContextChip) -> Unit = {},
  val onContextKeep: (ContextChip) -> Unit = {},
  val onContextDiscard: (ContextChip) -> Unit = {},
  val onContextCorrect: (ContextChip, String) -> Unit = { _, _ -> },
  /** «Guardá eso como…» (1.48.0): the card's name, a step's box, «Guardar» and «Cancelar». */
  val routine: com.example.ui.components.RoutineDraftActions = com.example.ui.components.RoutineDraftActions(),
)
