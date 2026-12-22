package com.example.phone

import com.example.BuildConfig

/** 1.87.0: which build this is, the same everywhere it is shown: «1.87.0 (117) · 3adc6810». Debug builds say «debug». */
object AppVersion {
  val line: String = format(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.COMMIT)

  /** The processors this Android runs, the preferred one first («arm64-v8a, armeabi-v7a»): which libraries it needs. */
  val processors: String get() = android.os.Build.SUPPORTED_ABIS.joinToString()

  fun format(name: String, code: Int, commit: String): String = "$name ($code) · $commit"
}
