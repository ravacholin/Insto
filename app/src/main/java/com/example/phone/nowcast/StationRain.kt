package com.example.phone.nowcast

import com.example.phone.PhoneCommandParser

/**
 * Whether it was raining at the hour of an SMN station's observation, or in the hour before it (1.112.0). [km]: how far the
 * station is, rounded; null up to 1.117.0. Several kilometres away it is a hint, not the truth of the place.
 */
data class StationRain(val at: Long, val wet: Boolean, val km: Int? = null) {
  companion object {
    /** Farther than this, a station says nothing of the rain here. */
    const val REACH_KM = 25.0

    /*
     * «{sky}» or «{sky} con {weather}», as published in `tiepre` (app/src/test/resources/smn/tiepre-20261120.zip). What is
     * not here says nothing: a storm of the hour before may have been dry, and precipitation in sight falls elsewhere.
     */
    private val SKIES = setOf("despejado", "algo nublado", "parcialmente nublado", "nublado", "cubierto")
    private val WET = setOf("lluvia", "lluvia en la hora anterior", "llovizna en la hora anterior")
    private val DRY = setOf("neblina", "bruma", "humo", "tormenta sin precipitacion")

    /** Null when the description is missing or is not one of those. */
    fun wet(description: String?): Boolean? {
      val parts = PhoneCommandParser.normalize(description ?: return null).split(" con ", limit = 2)
      if (parts[0] !in SKIES) return null
      return when (parts.getOrNull(1)) {
        null, in DRY -> false
        in WET -> true
        else -> null
      }
    }
  }
}
