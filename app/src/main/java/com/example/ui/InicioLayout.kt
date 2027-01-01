package com.example.ui

import android.content.Context
import com.example.phone.DayBriefing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What Inicio shows (Ajustes › Inicio y Mi día): every tab but Hoy, the parts of Hoy's cover, the sections of each tab
 * and the parts of «Mi día» («¿cómo viene el día?» and «Tu día» on the cover) can be hidden one by one. Everything is
 * shown by default; only what the person hides is stored. Pure, so a JVM test checks it.
 */
object InicioLayout {
  enum class Group(val label: String) {
    TABS("Pestañas"),
    COVER("Portada de Hoy"),
    HOY("Secciones de Hoy"),
    ROUTINES("Pestaña Rutinas"),
    AGENT("Pestaña del agente"),
    LEARN("Pestaña Aprender"),
  }

  /**
   * One thing Inicio can hide. [types] are the row types ([com.example.ui.screens.InicioRows]) it hides; a part of the
   * cover or a tab has none.
   */
  enum class Part(val key: String, val label: String, val group: Group, val types: Set<String> = emptySet()) {
    TAB_NOTES("tab_notes", "Notas", Group.TABS),
    TAB_ROUTINES("tab_routines", "Rutinas", Group.TABS),
    TAB_AGENT("tab_agent", "Agente", Group.TABS),
    TAB_LEARN("tab_learn", "Aprender", Group.TABS),

    COVER_WEATHER("cover_weather", "Temperatura, lugar y rango", Group.COVER),
    COVER_HEADLINE("cover_headline", "Titular del día", Group.COVER),
    COVER_RULE("cover_rule", "Línea del día", Group.COVER),
    COVER_RAIN("cover_rain", "Lluvia hora por hora", Group.COVER),
    COVER_NEXT("cover_next", "Lo próximo: eventos y alarma", Group.COVER),
    COVER_FORECAST("cover_forecast", "Pronóstico de mañana y feriado", Group.COVER),
    COMPACT_DAY("compact_day", "Línea fija del día al bajar", Group.COVER),

    NOW("now", "Ahora", Group.HOY, setOf("now")),
    DECISIONS("decisions", "Para decidir", Group.HOY, setOf("decisions_header", "decide", "decide_undo")),
    FOLLOW_UP("follow_up", "Seguimos con lo anterior", Group.HOY, setOf("follow_up")),
    LAST_ANSWER("last_answer", "Última respuesta", Group.HOY, setOf("last_answer")),
    QUICK("quick", "Accesos rápidos", Group.HOY, setOf("inicio_quick")),
    LOG("log", "Bitácora", Group.HOY, setOf("log_header", "log", "log-action", "log_footer")),

    ROUTINE_LIST("routine_list", "Rutinas guardadas", Group.ROUTINES, setOf("routine")),
    SCENES("scenes", "Escenas", Group.ROUTINES, setOf("scenes_header", "scene")),

    QUESTIONS("questions", "Preguntas", Group.AGENT, setOf("questions_header", "questions_link")),
    ORDERS("orders", "Últimas órdenes", Group.AGENT, setOf("instinct_orders", "instinct_orders_empty", "order")),

    STARTERS("starters", "Para empezar", Group.LEARN, setOf("starters_header", "starter_routines", "starter_scenes")),
    MISSED("missed", "Aprendizaje", Group.LEARN, setOf("missed_header", "missed_requests")),
    EXAMPLES("examples", "Probá con tus datos", Group.LEARN, setOf("examples_header", "example")),
    CAPABILITIES("capabilities", "¿Qué podés hacer?", Group.LEARN, setOf("capabilities_header", "capabilities")),
  }

  /** The parts of «Mi día», in the order the card says them. */
  val briefingLabels: Map<DayBriefing.Part, String> = linkedMapOf(
    DayBriefing.Part.WEATHER to "Clima",
    DayBriefing.Part.WEATHER_NOTES to "Alertas, lluvia y ráfagas",
    DayBriefing.Part.AGENDA to "Agenda",
    DayBriefing.Part.ALARM to "Alarma",
    DayBriefing.Part.RUNNING to "En curso: temporizadores y modos",
    DayBriefing.Part.REMINDERS to "Recordatorios",
    DayBriefing.Part.TOMORROW to "Lo primero de mañana (de noche)",
  )

  data class Settings(
    val hidden: Set<Part> = emptySet(),
    val briefingHidden: Set<DayBriefing.Part> = emptySet(),
  ) {
    fun shows(part: Part): Boolean = part !in hidden
    fun showsBriefing(part: DayBriefing.Part): Boolean = part !in briefingHidden

    /** The row types no tab draws. */
    val hiddenTypes: Set<String> get() = hidden.flatMapTo(HashSet()) { it.types }

    /** The parts «Mi día» says. */
    val briefing: Set<DayBriefing.Part> get() = DayBriefing.Part.entries.toSet() - briefingHidden
  }

  fun encode(parts: Collection<Part>): String = parts.sortedBy { it.ordinal }.joinToString(",") { it.key }

  /** Unknown keys (from a newer version) are ignored. */
  fun decode(text: String?): Set<Part> {
    val keys = text.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    return Part.entries.filterTo(LinkedHashSet()) { it.key in keys }
  }

  fun encodeBriefing(parts: Collection<DayBriefing.Part>): String =
    parts.sortedBy { it.ordinal }.joinToString(",") { it.name.lowercase() }

  fun decodeBriefing(text: String?): Set<DayBriefing.Part> {
    val keys = text.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    return DayBriefing.Part.entries.filterTo(LinkedHashSet()) { it.name.lowercase() in keys }
  }

  fun summary(settings: Settings): String {
    val hidden = settings.hidden.size + settings.briefingHidden.size
    return when (hidden) {
      0 -> "Se muestra todo"
      1 -> "1 elemento oculto"
      else -> "$hidden elementos ocultos"
    }
  }
}

/** Where [InicioLayout.Settings] is kept: one small SharedPreferences, read in memory after the first time. */
class InicioLayoutStore(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("inicio_layout", Context.MODE_PRIVATE)

  fun read(): InicioLayout.Settings = InicioLayout.Settings(
    InicioLayout.decode(prefs.getString(KEY_HIDDEN, null)),
    InicioLayout.decodeBriefing(prefs.getString(KEY_BRIEFING, null)),
  )

  fun setShown(part: InicioLayout.Part, shown: Boolean) {
    val hidden = read().hidden.let { if (shown) it - part else it + part }
    prefs.edit().putString(KEY_HIDDEN, InicioLayout.encode(hidden)).apply()
    changed()
  }

  fun setBriefingShown(part: DayBriefing.Part, shown: Boolean) {
    val hidden = read().briefingHidden.let { if (shown) it - part else it + part }
    prefs.edit().putString(KEY_BRIEFING, InicioLayout.encodeBriefing(hidden)).apply()
    changed()
  }

  /** Shows everything again. */
  fun reset() {
    prefs.edit().remove(KEY_HIDDEN).remove(KEY_BRIEFING).apply()
    changed()
  }

  companion object {
    private const val KEY_HIDDEN = "hidden"
    private const val KEY_BRIEFING = "briefing_hidden"
    private val revision = MutableStateFlow(0L)

    /** Changes when a switch moves, so an Inicio already open redraws at once. */
    val updates: StateFlow<Long> = revision.asStateFlow()

    /** The switches were written from outside: a restored copy. */
    fun restored() = changed()

    private fun changed() = revision.update { it + 1 }
  }
}
