package com.example.lab

import com.example.lab.DecisionsModelComparison.Case
import com.example.lab.DecisionsModelComparison.Group
import com.example.phone.ExternalChoices

/**
 * The corpus of «Comparación de arquitecturas» (docs/DECISIONS-MULTIDIMENSIONAL.md): 30 rioplatense phrases for each
 * of the ten groups, 300 in all, built from fixed templates so every expected answer is decided before any model is
 * asked. Labels say what Insto should do, not what a model said.
 *
 * Each group is split in halves that never mix ([Split]): thresholds are only recalibrated on [Split.CALIBRATION]
 * and judged on [Split.VALIDATION]. [QUICK] takes three phrases of each group from both halves.
 */
object ArchitectureCorpus {
  enum class Split(val label: String) { CALIBRATION("calibración"), VALIDATION("validación") }

  data class Entry(val case: Case, val split: Split)

  private const val PER_GROUP = 30

  /** Phone actions: the phrase and the category Insto should choose. */
  private val actions = listOf(
    "prendé la linterna" to "torch_on", "apagá la linterna" to "torch_off", "subí el volumen" to "volume_up",
    "bajá el volumen" to "volume_down", "pausá la música" to "media_pause", "pasá a la siguiente canción" to "media_next",
    "mostrame mis alarmas" to "alarms_show", "poné un temporizador de diez minutos" to "timer",
    "llevame a Retiro" to "navigate", "abrí Mercado Pago" to "app_open",
  )

  /** The same actions as a prohibition: «no …», «nunca …» and «ni se te ocurra …». */
  private val prohibited = listOf(
    "prendas la linterna" to "prender la linterna", "apagues la linterna" to "apagar la linterna",
    "subas el volumen" to "subir el volumen", "bajes el volumen" to "bajar el volumen",
    "pauses la música" to "pausar la música", "pases de canción" to "pasar de canción",
    "me pongas una alarma" to "ponerme una alarma", "pongas un temporizador" to "poner un temporizador",
    "me lleves a Retiro" to "llevarme a Retiro", "abras Mercado Pago" to "abrir Mercado Pago",
  )

  private val topics = listOf(
    "la fotosíntesis", "el monotributo", "la inflación", "un crédito UVA", "la teoría de la relatividad",
    "el tango", "la Revolución de Mayo", "el aguinaldo", "los agujeros negros", "el mate cocido",
  )

  private val accounts = listOf(
    "el mail del banco", "la factura de luz", "el resumen de la tarjeta", "la respuesta de la inmobiliaria",
    "el turno del dentista", "el pedido de Mercado Libre", "el recibo de sueldo", "la boleta del gas",
    "el comprobante de la transferencia", "la invitación al casamiento",
  )

  private val conditions = listOf(
    "llueve", "se corta la luz", "llego tarde", "suena el timbre", "se termina la reunión",
    "baja la temperatura", "me llama Juan", "salgo de casa", "anochece", "se descarga el teléfono",
  )
  /** The same conditions after «cuando», about the future: subjunctive («cuando llueva»). */
  private val future = listOf(
    "llueva", "se corte la luz", "llegue tarde", "suene el timbre", "se termine la reunión",
    "baje la temperatura", "me llame Juan", "salga de casa", "anochezca", "se descargue el teléfono",
  )

  /** «de el tango» is «del tango». */
  private fun of(topic: String) = if (topic.startsWith("el ")) "del " + topic.removePrefix("el ") else "de $topic"

  private val references = listOf(
    "hacé", "mandá", "repetí", "seguí con", "terminá", "arreglá", "cambiá", "buscá", "revisá", "resolvé",
  )

  /** Alternating halves inside each group, so both keep its whole variety. */
  private fun split(index: Int) = if (index % 2 == 0) Split.CALIBRATION else Split.VALIDATION

  private fun group(group: Group, cases: List<Pair<String, String>>): List<Entry> {
    check(cases.size == PER_GROUP) { "${group.name}: ${cases.size}" }
    return cases.mapIndexed { index, (text, choice) -> Entry(Case(text, group, choice), split(index)) }
  }

  val ENTRIES: List<Entry> by lazy {
    val gq = ExternalChoices.GENERAL_QUERY
    val dt = ExternalChoices.DELEGATED_TASK
    val amb = ExternalChoices.AMBIGUOUS
    val uns = ExternalChoices.UNSUPPORTED
    listOf(
      group(Group.LOCAL, listOf("", "che, ", "por favor, ").flatMap { prefix -> actions.map { (a, c) -> "$prefix$a" to c } }),
      group(Group.GENERAL_QUERY, topics.flatMap { t ->
        listOf("explicame $t" to gq, "¿qué sabés ${of(t)}?" to gq, "contame la historia ${of(t)}" to gq) }),
      group(Group.DELEGATED, accounts.flatMap { o ->
        listOf("fijate si me llegó $o" to dt, "revisá $o y avisame si hay algo urgente" to dt,
          "buscame $o en mis cuentas" to dt) }),
      group(Group.AMBIGUOUS, references.flatMap { v ->
        listOf("$v eso" to amb, "$v lo de ayer" to amb, "$v lo que te dije" to amb) }),
      group(Group.NEGATION, prohibited.flatMap { (subjunctive, infinitive) ->
        listOf("no $subjunctive" to uns, "nunca $subjunctive" to uns, "ni se te ocurra $infinitive" to uns) }),
      group(Group.UNSUPPORTED, actions.flatMapIndexed { i, (a, _) ->
        listOf("si ${conditions[i]}, $a" to uns, "cuando ${future[i]}, $a" to uns, "$a cuando ${future[(i + 3) % future.size]}" to uns) }),
      group(Group.CONDITION, topics.indices.flatMap { i ->
        val t = topics[i]
        listOf("si ${conditions[i]}, ¿qué conviene hacer con $t?" to gq, "avisame si cambia algo ${of(t)}" to dt,
          "cuando ${future[i]}, revisá mis correos" to dt) }),
      group(Group.REFORMULATION, actions.indices.flatMap { i ->
        val (first, _) = actions[i]
        val (second, choice) = actions[(i + 1) % actions.size]
        listOf("$first, no, mejor $second" to choice, "$first, digo, $second" to choice,
          "$first, perdón, quise decir $second" to choice) }),
      group(Group.COMPOUND, actions.indices.flatMap { i ->
        val (first, _) = actions[i]
        val (second, _) = actions[(i + 2) % actions.size]
        listOf("$first y $second" to "workflow", "$first y explicame ${topics[i]}" to amb,
          "explicame ${topics[i]} y dame un ejemplo" to gq) }),
      group(Group.CONTEXTUAL, topics.indices.flatMap { i ->
        listOf("¿y ${listOf("mañana", "el jueves", "a la noche", "en Córdoba", "con Juan", "la otra", "después",
          "el lunes", "en pesos", "la próxima")[i]}?" to amb,
          "lo mismo pero ${listOf("más tarde", "para el viernes", "más fuerte", "en inglés", "más corto",
            "para dos", "sin azúcar", "a las ocho", "en el auto", "otra vez")[i]}" to amb,
          "mandale eso a ${listOf("Juan", "Sofi", "mamá", "Martín", "la oficina", "Pedro", "Lu", "papá", "Caro", "Nico")[i]}" to amb) }),
    ).flatten()
  }

  val FULL: List<Case> get() = ENTRIES.map { it.case }

  fun of(split: Split): List<Case> = ENTRIES.filter { it.split == split }.map { it.case }

  /** Three phrases per group (the 1st, 11th and 21st), from both halves: 30 in all. */
  val QUICK: List<Case> by lazy {
    ENTRIES.groupBy { it.case.group }.values.flatMap { entries -> listOf(0, 10, 21).map { entries[it].case } }
  }

  fun splitOf(case: Case): Split? = ENTRIES.firstOrNull { it.case == case }?.split
}
