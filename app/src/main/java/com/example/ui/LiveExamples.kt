package com.example.ui

import com.example.phone.NotesLists
import com.example.phone.PhoneCommandParser
import com.example.ui.UserCapabilityCatalog.Requirement

/**
 * Ejemplos con tus datos (1.44.0): up to [MAX] example phrases for the panel's chips, built from what Insto already
 * has on this phone instead of fixed phrases. Pure: the panel reads the sources ([Sources]) off the main thread.
 *
 * - First what fits the moment (music playing, headphones, an alarm tomorrow, the night, a timer running).
 * - Then the person's own data: a nickname or a contact they chose, a list, a saved place, the weather's locality and
 *   learned phrases. Never a contact name that is not a nickname or a choice the person saved.
 * - Shuffled the same way all day ([Sources.day]), so they do not jump at every opening, and different another day.
 * - Without what is already in the chips ([build]'s exclude: habits, learned phrases) nor what needs a missing
 *   requirement ([Sources.missing]). Without personal data, a short generic set.
 *
 * Touching one only fills the field, as before: nothing is ever sent by itself.
 */
object LiveExamples {
  const val MAX = 6

  data class Sources(
    /** Nicknames and remembered choices, as the person wrote them («mamá», «el contador»). */
    val nicknames: List<String> = emptyList(),
    /** List names as [NotesLists] keeps them («súper», «ferretería»). */
    val lists: List<String> = emptyList(),
    /** Saved places («casa», «trabajo»). */
    val places: List<String> = emptyList(),
    val weatherLocality: String? = null,
    val learned: List<String> = emptyList(),
    val musicPlaying: Boolean = false,
    val headphones: Boolean = false,
    val alarmTomorrow: Boolean = false,
    /** 0..23, local. */
    val hour: Int = 12,
    val timerRunning: Boolean = false,
    val missing: Set<Requirement> = emptySet(),
    /** «2026-12-07»: the day's shuffle. */
    val day: String = "",
    /** 1.45.0: the person's scenes, as named («clase»). */
    val scenes: List<String> = emptyList(),
    /** 1.45.0: the last music app Insto saw, when nothing plays now («Spotify»). */
    val lastMusicApp: String? = null,
  )

  private data class Example(val text: String, val needs: Requirement? = null)

  val fallback: List<String> = listOf(
    "Poné un timer de diez minutos",
    "¿Llueve mañana?",
    "Anotá pan en la lista del súper",
    "Prendé la linterna",
    "¿Qué tengo mañana?",
  )

  private val fallbackNeeds = mapOf("¿Llueve mañana?" to Requirement.NETWORK, "¿Qué tengo mañana?" to Requirement.CALENDAR)

  fun build(sources: Sources, exclude: Collection<String> = emptyList(), max: Int = MAX): List<String> {
    val taken = exclude.map(::key).toMutableSet()
    val result = ArrayList<String>()
    fun offer(example: Example) {
      if (result.size >= max || example.needs != null && example.needs in sources.missing) return
      if (taken.add(key(example.text))) result += example.text
    }
    moment(sources).forEach(::offer)
    val personal = personal(sources)
    shuffled(personal, sources.day).forEach(::offer)
    if (personal.isEmpty()) fallback.forEach { offer(Example(it, fallbackNeeds[it])) }
    return result
  }

  private fun moment(s: Sources): List<Example> = buildList {
    if (s.musicPlaying) {
      add(Example("Pausá la música", Requirement.NOTIFICATION_ACCESS))
      add(Example("Siguiente canción", Requirement.NOTIFICATION_ACCESS))
    }
    if (!s.musicPlaying && s.lastMusicApp != null) add(Example("Poné lo que estaba escuchando"))
    if (s.timerRunning) add(Example("¿Cuánto le falta al timer?"))
    if (s.headphones) add(Example("Leeme ${NotesLists.phrase(s.lists.firstOrNull() ?: NotesLists.DEFAULT_NAME)}"))
    if (s.alarmTomorrow) add(Example("¿A qué hora me despierto?"))
    if (s.hour >= 21 || s.hour < 4) add(Example("Poné una alarma a las 7 de la mañana"))
  }

  private fun personal(s: Sources): List<Example> = buildList {
    s.nicknames.take(2).forEach { add(Example("Llamá a ${it.trim()}", Requirement.CONTACTS)) }
    s.lists.take(2).forEachIndexed { i, name ->
      val phrase = NotesLists.phrase(name)
      add(Example(if (i == 0) "¿Qué hay en $phrase?" else "Anotá pan en $phrase"))
    }
    s.places.take(2).forEach { place ->
      add(Example("Llevame ${towards(place)}"))
      if (place in setOf("casa", "trabajo")) add(Example("Recordame regar las plantas cuando llegue ${towards(place)}", Requirement.LOCATION))
      add(Example("¿Cuánto tardo ${towards(place)}?", Requirement.LOCATION))
    }
    s.scenes.take(2).forEachIndexed { i, name ->
      val title = com.example.phone.SceneText.title(name)
      add(Example(if (i == 0) title else "$title por una hora"))
    }
    if (!s.weatherLocality.isNullOrBlank()) add(Example("¿Llueve mañana?", Requirement.NETWORK))
    s.learned.take(4).forEach { add(Example(it)) }
  }

  /** «a casa», «al trabajo». */
  private fun towards(place: String) = if (place == "trabajo") "al trabajo" else "a $place"

  /** The same order all day; another day, another order. */
  private fun shuffled(examples: List<Example>, day: String): List<Example> =
    examples.shuffled(java.util.Random(day.hashCode().toLong()))

  private fun key(text: String) = PhoneCommandParser.normalize(text)
}
