package com.example.ui

/**
 * «Disolución en tramado» (1.49.0): when the result card leaves the status area with the panel still open (an undo
 * replaces it, a follow-up listens again, something else takes its place) it dissolves into a 1-bit ordered dither
 * instead of sliding away; the undo's card then builds itself up with the same dither, backwards, once the old one is
 * halfway. Never when the panel closes (that is the panel's own exit), never before Android 13 (no AGSL), never with
 * reduced motion: there, today's transition. Pure, for the tests.
 */
object StatusDissolve {
  /** The old card's dissolve, with [com.example.ui.theme.InstoMotion.Exit]. */
  const val OUT_MILLIS = 320
  /** The undo card's build-up, with [com.example.ui.theme.InstoMotion.Emphasized]. */
  const val IN_MILLIS = 280
  /** What comes in waits for the old card to be halfway gone. */
  const val IN_DELAY_MILLIS = OUT_MILLIS / 2
  /** Android 13: AGSL and runtime-shader render effects. */
  const val MIN_SDK = 33

  fun dissolvesOut(fromResult: Boolean, closing: Boolean, sdk: Int, reduced: Boolean): Boolean =
    fromResult && !closing && sdk >= MIN_SDK && !reduced

  fun assemblesIn(toUndo: Boolean, fromResult: Boolean, closing: Boolean, sdk: Int, reduced: Boolean): Boolean =
    toUndo && dissolvesOut(fromResult, closing, sdk, reduced)
}
