package com.example.phone

/** Levels and amounts said without a number, shared by the volume and the brightness. Reads normalized text. */
internal object SpokenLevel {
  /** «Subí el volumen un poco», «un toque»: one step, never a level. */
  val aLittle = Regex("un (?:poco|poquito|toque|toquecito|cachito)(?: mas)?")

  /** «Al máximo», «al mínimo», «a la mitad». */
  fun of(text: String): Int? = when (text.trim()) {
    "maximo", "todo", "full" -> 100
    "minimo" -> 0
    "la mitad", "mitad" -> 50
    else -> null
  }
}
