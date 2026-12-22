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
  /**
   * Deliberate roots: they stand for a whole family («bateri»: batería, baterías; «notificacion»: notificaciones;
   * «despert»: despertador, despertame).
   */
  private const val ROOTS = "bateri|carga|alarm|despert|temporiz|cronometr|calendari|agenda|event|reunion|recorda|anot|" +
    "aviso|avisa|volumen|sonido|silencio|vibra|linterna|whatsapp|chat|bluetooth|conexion|notificacion|mensaje|llam|contacto|" +
    "telefono|celular|archivo|carpeta|document|video|fotograf|camara|grab|music|cancion|spotify|youtube|reproduc|temperatura|" +
    "llov|lluvi|pronostico|termica|semana|rutina|acceso|atajo|aplicacion|pantalla|brillo|lleg|direccion|ajuste|configur|" +
    "permiso|almacenamiento|captur|instinct|nuestr"
  /**
   * Whole words with their plurals (1.90.0). Without an end, «me» was found in «mejor», «mes» in «mesa» and «app» in
   * «Apple», and the question was classified by the model for no reason.
   */
  private const val WORDS = "timers?|turnos?|citas?|suenan?|sonando|luz|luces|wifi|wi fi|datos|internet|red|redes|numeros?|" +
    "fotos?|temas?|discos?|album|albumes|play|playlists?|clima|tiempos?|calor|frio|frios|grados?|horas?|horarios?|minutos?|" +
    "dias?|fechas?|hoy|mananas?|ayer|anoche|mes|meses|anos?|tardes?|noches?|modos?|apps?|mapas?|rutas?|caminos?|casas?|" +
    "trabajos?|lugar|lugares|cerca|cercan[oa]s?|espacios?|memorias?|insto|frases?|orden|ordenes|pendientes?|mis?|me|tengo|" +
    "tenemos|mi[oa]s?|nos|nosotros|aca|aqui|est[aeo]|est[ao]s|estan|esos?"
  internal val phoneDomain = Regex("\\b(?:(?:$ROOTS)|(?:$WORDS)\\b)")

  fun matches(text: String): Boolean {
    if ('?' !in text) return false
    val normalized = PhoneCommandParser.normalize(text)
    if (normalized.split(' ').count { it.isNotBlank() } < 3) return false
    return head.containsMatchIn(normalized) && !phoneDomain.containsMatchIn(normalized)
  }
}
