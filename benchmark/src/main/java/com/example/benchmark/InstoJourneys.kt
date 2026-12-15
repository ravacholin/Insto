package com.example.benchmark

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope

/** The measured app and the two frequent entries of docs/RENDIMIENTO.md: Main from the launcher and the pill. */
internal object InstoJourneys {
  /**
   * The application id of :app's benchmark build: its own suffix, so it installs beside the owner's Insto (same id,
   * another signature) without replacing it.
   */
  const val TARGET = "com.aistudio.pingassist.qvrtkm.benchmark"

  /** Insto Main, as the launcher opens it. */
  fun MacrobenchmarkScope.openMain() {
    pressHome()
    startActivityAndWait()
  }

  /**
   * The pill, as the assistant gesture opens it: ASSIST reaches TileTrampolineActivity, which hands over to
   * AssistActivity (the same path as the side button or the gesture).
   */
  fun MacrobenchmarkScope.openPill() {
    pressHome()
    startActivityAndWait(Intent(Intent.ACTION_ASSIST).setPackage(TARGET).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }
}
