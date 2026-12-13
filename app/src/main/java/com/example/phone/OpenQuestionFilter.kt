package com.example.phone

/**
 * Open questions that need no classifier: general knowledge for Instinct («¿Cuál es la capital de Uruguay?»,
 * «¿Por qué el cielo es azul?»). Recognized locally they skip the Decisions request; everything else still goes
 * through it. Deliberately narrow, because a question can have an answer on the phone («¿qué tengo mañana?»,
 * «¿cuánta batería queda?», «¿qué temperatura hace?»):
 *
 * - a written question mark, so a subjunctive order («Que el brillo quede al 40») never qualifies;
 * - it starts with qué, cómo, quién, cuál, por qué or para qué; never cuándo, dónde or cuánto, which usually ask
 *   for the calendar, a place or a level;
 * - no word of the phone's domain and no first person («mi», «tengo»), which point at the phone's own data.
 *
 * The caller applies it only where the coordinator would already defer to Instinct: a single new turn, no draft,
 * no external reference, nothing the local parser recognized, no joined actions.
 */
object OpenQuestionFilter {
  private val head = Regex("^(?:que|como|quien(?:es)?|cual(?:es)?|por que|para que)\\b")
  internal val phoneDomain = Regex(
    "\\b(?:bateri|carga|alarm|despert|temporiz|timer|cronometr|calendari|agenda|event|reunion|turno|cita|recorda|" +
      "aviso|avisa|volumen|sonido|suena|sonando|silencio|vibra|linterna|luz|luces|wifi|wi fi|bluetooth|datos|internet|red|" +
      "conexion|notificacion|mensaje|whatsapp|chat|llam|contacto|telefono|celular|numero|archivo|carpeta|document|" +
      "foto|video|camara|grab|music|cancion|tema|disco|album|spotify|youtube|reproduc|play|clima|tiempo|temperatura|" +
      "calor|frio|llov|lluvi|pronostico|grados|termica|hora|dia|fecha|hoy|manana|ayer|semana|mes|ano|tarde|noche|modo|" +
      "rutina|acceso|atajo|app|aplicacion|pantalla|brillo|mapa|ruta|lleg|direccion|camino|casa|trabajo|lugar|cerca|" +
      "ajuste|configur|permiso|espacio|memoria|almacenamiento|captur|instinct|insto|frase|ordenes|orden|pendiente|" +
      "mi|mis|me|tengo|tenemos|mio|mia|nos|nuestr|aca|aqui|esto|esta|este|eso)",
  )

  fun matches(text: String): Boolean {
    if ('?' !in text) return false
    val normalized = PhoneCommandParser.normalize(text)
    if (normalized.split(' ').count { it.isNotBlank() } < 3) return false
    return head.containsMatchIn(normalized) && !phoneDomain.containsMatchIn(normalized)
  }
}
