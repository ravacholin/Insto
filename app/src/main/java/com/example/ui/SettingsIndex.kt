package com.example.ui

import com.example.phone.PhoneCommand
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import java.text.Normalizer
import java.util.Locale

/**
 * The search index of Ajustes (1.40.0), declared in one place: every section of [screens.AssistantSettingsScreen] and
 * the settings inside it, each with its title and the words it is also found by. Pure, so a JVM test checks that every
 * section of the screen has an entry. The search ignores accents and capitals and matches parts of words.
 */
object SettingsIndex {
  data class Section(val key: String, val title: String, val group: String, val keywords: String = "")

  data class Setting(val section: String, val title: String, val keywords: String = "")

  data class Hit(val section: Section, val setting: Setting?)

  val sections: List<Section> = listOf(
    Section("whatsapp", "WhatsApp y puesta a punto", "Puesta en marcha", "whatsapp contacto fijado orbe audio grabar mantener permisos microfono todo listo puesta a punto"),
    Section("whatsapp_reply", "Responder WhatsApp desde Insto", "Puesta en marcha", "responder contestar respuesta directa whatsapp notificacion respondele contestale decile privacidad"),
    Section("assistant", "Asistente predeterminado", "Puesta en marcha", "asistente predeterminado boton inicio mantener apretado rol android gesto digital panel flotante"),
    Section("panel", "Panel", "Puesta en marcha", "panel confirmar mantener apretado llamadas mensajes borrados"),
    Section("appearance", "Apariencia", "Puesta en marcha", "apariencia movimiento animaciones perfil carbon pure fluid kinetic vibracion tactil reducir movimiento"),
    Section("screen", "Captura de pantalla", "Puesta en marcha", "captura pantalla screenshot leer pantalla imagen apps excluidas"),
    Section("accessibility", "Accesibilidad", "Puesta en marcha", "accesibilidad reloj alarma servicio permisos envio automatico whatsapp cronometro"),
    Section("banking", "Modo banco", "Puesta en marcha", "modo banco bancario mercado pago dinero pagos apps bancarias accesibilidad acceso de uso automatico"),
    Section("inicio", "Inicio y Mi día", "Puesta en marcha", "inicio hoy portada pestanas secciones mostrar ocultar esconder mi dia tu dia resumen del dia como viene el dia bitacora ahora para decidir accesos rapidos"),
    Section("statusbar", "Notificaciones en curso", "Puesta en marcha", "notificacion notificaciones en curso temporizador cronometro escena"),
    Section("providers", "Reconocimiento e interpretación", "Voz e IA", "groq gemini clave api transcripcion proveedores ia vocabulario palabras propias"),
    Section("ai_models", "Modelos de IA", "Voz e IA", "modelos ia perfil automatico rapido solo local personalizado respaldo razonamiento latencia diagnostico gemini groq whisper decisions"),
    Section("weather", "SMN y clima", "Servicios", "clima tiempo temperatura sensacion termica lluvia pronostico localidad smn alias habitual ubicacion modo viaje"),
    Section("phrases", "Frases aprendidas", "Voz e IA", "atajos palabras ensenar frases aprendidas"),
    Section("answers", "Respuestas y sugerencias", "Voz e IA", "leer voz alta respuestas auriculares habitos sugerencias seguir escuchando pausar audio musica"),
    Section("places", "Lugares", "Personal", "casa trabajo wifi ubicacion llegar salir lugares"),
    Section("scenes", "Escenas", "Automatización", "escenas modo clase rodaje no molestar brillo timbre pasos terminar"),
    Section("routines", "Rutinas", "Automatización", "rutinas guardar eso como modo cine pasos renombrar borrar"),
    Section("routes", "Cómo llegar", "Servicios", "cuanto tardo llevame ruta maps google routes clave auto colectivo caminando bici"),
    Section("spotify", "Spotify", "Servicios", "spotify musica reproducir cuenta conectar client id"),
    Section("proactive", "Sugerencias proactivas", "Automatización", "proactivas sugerir aviso paraguas notificaciones umbral sugerencias escenas lluvia notificacion feriados feriado"),
    Section("reminders", "Recordatorios", "Personal", "recordame avisame cuando desbloquee auriculares cargador wifi bateria"),
    Section("notes", "Notas y listas", "Personal", "notas listas super compras anotar tachar"),
    Section("contacts", "Contactos", "Personal", "contactos apodos mama papa elegido recordar contacto"),
    Section("shortcuts", "Accesos directos", "Automatización", "apps atajos shortcuts accesos directos"),
    Section("alarmvoice", "Alarmas y temporizadores por voz", "Voz e IA", "alarma callar voz posponer despertador reloj temporizador temporizadores sonar escuchar detener"),
    Section("routing", "Enrutamiento automático", "Agente", "enrutamiento destino chatgpt dot agente consulta tarea automatico preferencias aprendidas delegar"),
    Section("direct_instinct", "Envío directo al agente", "Agente", "fidelo audio texto palabras clave instinct dot slack agente envio directo"),
    Section("agent", "Slack y tu Dot", "Agente", "slack dot agente token xoxp mensaje directo dm mudar mudanza instinct conexion prueba"),
    Section("proposals", "Propuestas del agente", "Agente", "propuestas instinct dot slack sugerencias acciones ordenes insto autonomia bitacora respuestas"),
    Section("omniremote", "Omniremote", "Servicios", "control remoto tv dispositivos omniremote casa"),
    Section("driving", "Volver a la navegación", "Servicios", "auto manejar conduccion conducir maps waze navegacion"),
    Section("night", "Horario nocturno", "Voz e IA", "noche nocturno dormir silencio horario horarios"),
    Section("feedback", "Sonido y vibración", "Voz e IA", "sonido vibracion tonos avisos sonoros manos libres senales"),
    Section("health", "Centro de salud", "Mantenimiento", "arreglar reparar permisos avisos salud diagnostico contadores reglas en prueba activar problemas recuperacion"),
    Section("backup", "Copia de seguridad y restauración", "Mantenimiento", "copia seguridad respaldo exportar importar restaurar backup"),
    Section("activity", "Actividad reciente", "Mantenimiento", "actividad historial registros registro envios"),
  )

  val settings: List<Setting> = listOf(
    Setting("assistant", "Usar Insto como asistente", "predeterminado"),
    Setting("screen", "Leer la pantalla", "captura"),
    Setting("appearance", "Perfil de movimiento", "carbon pure fluid kinetic animaciones menos movimiento"),
    Setting("panel", "Mantener para confirmar llamadas, mensajes y borrados", "confirmacion apretar sostener seguridad"),
    Setting("accessibility", "Servicio de accesibilidad", "reloj alarma timer"),
    Setting("banking", "Activar automáticamente", "mercado pago app bancaria"),
    Setting("inicio", "Pestañas de Inicio", "notas rutinas aprender agente ocultar"),
    Setting("inicio", "Portada de Hoy", "temperatura titular lluvia lo proximo pronostico feriado"),
    Setting("inicio", "Secciones de Hoy", "ahora para decidir bitacora accesos rapidos ultima respuesta"),
    Setting("inicio", "Qué incluye Mi día", "mi dia resumen clima agenda alarma recordatorios en curso"),
    Setting("statusbar", "Mostrar notificaciones en curso", "notificacion en curso temporizador cronometro escena"),
    Setting("statusbar", "Cronómetro en las notificaciones", "cronometro olvidado notificacion en curso"),
    Setting("providers", "Clave de Groq", "transcripcion"),
    Setting("providers", "Clave de Gemini", "interpretacion"),
    Setting("providers", "Vocabulario propio", "palabras nombres como se escribe reconocimiento"),
    Setting("weather", "Localidad habitual", "ciudad ubicacion"),
    Setting("weather", "Alias del clima", "alias"),
    Setting("phrases", "Editar frases", "atajos"),
    Setting("answers", "Leer respuestas en voz alta", "voz auriculares"),
    Setting("answers", "Seguir escuchando después de responder", "conversacion seguimiento microfono ida y vuelta"),
    Setting("answers", "Pausar el audio mientras escucho", "musica spotify youtube video foco pausar audio microfono"),
    Setting("answers", "Sugerencias según tus hábitos", "habitos"),
    Setting("places", "Casa", "wifi"),
    Setting("places", "Trabajo", "wifi"),
    Setting("proactive", "Sugerir escenas", "llegar casa trabajo evento clase"),
    Setting("proactive", "Aviso de lluvia", "paraguas pronostico umbral afuera"),
    Setting("proactive", "Feriados", "feriado feriados no laborable puente alarma vispera argentinadatos"),
    Setting("proactive", "Día laborable sin alarma", "laborable habil alarma despertador olvide sin alarma manana trabajo"),
    Setting("proactive", "Hora del aviso de feriados", "feriado hora aviso noche 21"),
    Setting("reminders", "Recordatorios guardados", "avisos"),
    Setting("notes", "Listas", "super compras"),
    Setting("notes", "Notas sueltas", "anotar"),
    Setting("whatsapp_reply", "Responder WhatsApp desde Insto", "respondele contestale respuesta directa"),
    Setting("contacts", "Apodos", "mama papa contador"),
    Setting("contacts", "Contactos elegidos", "recordar eleccion"),
    Setting("shortcuts", "Atajos de apps", "shortcuts"),
    Setting("alarmvoice", "Callar alarma con la voz", "posponer"),
    Setting("alarmvoice", "Escuchar al sonar un temporizador", "detener temporizador voz"),
    Setting("routing", "Enrutamiento automático", "destino"),
    Setting("routing", "Consultas directas a ChatGPT", "chatgpt"),
    Setting("routing", "Tareas directas al agente", "dot delegar"),
    Setting("routing", "Destinos aprendidos", "preferencias"),
    Setting("direct_instinct", "Palabras de envío directo", "fidelo"),
    Setting("proposals", "Propuestas del agente", "sugerencias"),
    Setting("omniremote", "Dispositivos", "tv"),
    Setting("night", "Horario nocturno", "silencio"),
    Setting("feedback", "Sonidos de aviso", "tonos manos libres"),
    Setting("driving", "Volver a Maps o Waze después de enviar", "boomerang app anterior navegacion"),
    Setting("health", "Arreglar lo que se pueda", "reparar solucionar recuperar problemas avisos"),
    Setting("health", "Diagnóstico completo", "comprobar revisar todo"),
    Setting("health", "Desactivadas por vos", "apagadas funciones activar"),
    Setting("health", "Estabilidad", "cierres errores silenciosos copiar informe"),
    Setting("health", "Puntualidad", "demoras alarmas tarde bateria"),
    Setting("health", "Historial de incidentes", "fallas incidentes"),
    Setting("health", "Exportar informe", "json tecnico sanitizado"),
    Setting("health", "Reglas en prueba", "activar desactivar"),
    Setting("backup", "Exportar configuración", "respaldo"),
    Setting("backup", "Importar configuración", "restaurar"),
    Setting("activity", "Borrar historial", "registros"),
  )

  fun normalized(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
      .replace(Regex("[^a-z0-9ñ ]"), " ").replace(Regex("\\s+"), " ").trim()

  fun section(key: String): Section? = sections.firstOrNull { it.key == key }

  private fun matches(haystack: String, words: List<String>): Boolean {
    val hay = normalized(haystack).split(' ')
    return words.all { w -> hay.any { it.contains(w) } }
  }

  /** Settings first (with their section), then sections, for [query]; every word must appear, in part. */
  fun search(query: String): List<Hit> {
    val words = normalized(query).split(' ').filter { it.length >= 2 }
    if (words.isEmpty()) return emptyList()
    val bySection = sections.associateBy { it.key }
    val inSettings = settings.filter { s ->
      val section = bySection[s.section] ?: return@filter false
      matches("${s.title} ${s.keywords} ${section.title}", words)
    }.map { Hit(bySection.getValue(it.section), it) }
    val inSections = sections.filter { matches("${it.title} ${it.keywords} ${it.group}", words) }.map { Hit(it, null) }
    return (inSettings + inSections).distinct().take(MAX_HITS)
  }

  const val MAX_HITS = 12

  // ---- «abrí los ajustes del clima», «ajustes de Instinct», «configurá los lugares» ----

  /** Where a spoken order opens Ajustes: a section ([sectionKey]) or a search with [query] typed. */
  data class Target(val sectionKey: String?, val query: String)

  private val open = Regex("^(?:abri|abrime|abrir|mostrame|mostra|anda a|ir a|llevame a)\\s+(?:los\\s+|la\\s+)?(?:ajustes|configuracion|opciones)(?:\\s+de\\s+insto)?(?:\\s+(?:de|del|de la|de los|de las|sobre)\\s+(.+))?$")
  private val bare = Regex("^(?:ajustes|configuracion)\\s+(?:de|del|de la|de los|de las)\\s+(.+)$")
  private val configure = Regex("^(?:configura|configurame|configurar)\\s+(?:el\\s+|la\\s+|los\\s+|las\\s+|mis\\s+|mi\\s+)?(.+)$")

  /**
   * The order in [text], or null. [androidSettings] says the phone's own parser already reads it («abrí los ajustes de
   * wifi» opens Android's settings): then it is left as it was.
   */
  fun parseVoice(text: String, androidSettings: Boolean = false): Target? {
    // What already opened Android's settings keeps doing it.
    if (androidSettings || text.any { it == '?' || it == '¿' }) return null
    val n = normalized(text).removePrefix("che ").removeSuffix(" por favor").trim()
    configure.matchEntire(n)?.let { c ->
      // «Configurá los lugares»: only a short subject that names a section; «configurá una alarma…» is not this.
      val subject = c.groupValues[1].trim()
      if (subject.any(Char::isDigit) || subject.split(' ').size > 3) return null
      return bestSection(subject)?.let { Target(it.key, subject) }
    }
    val m = open.matchEntire(n) ?: bare.matchEntire(n) ?: return null
    val subject = m.groupValues.getOrNull(1).orEmpty().trim()
    if (subject.isEmpty()) return if (!n.contains("insto")) null else Target(null, "")
    val hit = bestSection(subject)
    return Target(hit?.key, subject)
  }

  /**
   * Where [text] opens Insto's Ajustes given what the phone's parser read ([route]). «Abrí los ajustes del clima» also
   * reads as an app with that name, or as the settings of an app «clima»: a guess, not a setting Android has. It gives
   * way to a section of Insto only when the words clearly name it, are no setting of the system and [installed] finds
   * no app called like that. Any other reading of the parser, and any doubt, stays Android's.
   */
  suspend fun voiceTarget(text: String, route: PhoneRoute, installed: suspend (String) -> Boolean): Target? {
    val command = (route as? PhoneRoute.Local)?.command ?: return parseVoice(text)
    val app = when {
      command is PhoneCommand.OpenApp && command.packageName == null && settingsName.containsMatchIn(normalized(command.name)) -> command.name
      command is PhoneCommand.Platform && command.action == PlatformAction.APP_SETTINGS -> command.argument
      else -> null
    } ?: return null
    return parseVoice(text)?.takeIf { it.sectionKey != null && clearlyNames(it.query, it.sectionKey) && !installed(app) }
  }

  private val settingsName = Regex("^(?:los |la )?(?:ajustes|configuracion) del? ")

  /** Every word of [subject] is in the title of [section] or of one of its settings, and some is not Android's too. */
  private fun clearlyNames(subject: String, section: String): Boolean {
    val words = normalized(subject).split(' ').filter { it.length >= 3 && it !in stopWords }
    if (words.isEmpty() || words.all { it in systemWords }) return false
    val titles = listOfNotNull(section(section)?.title) + settings.filter { it.section == section }.map { it.title }
    return titles.any { title -> normalized(title).split(' ').let { own -> words.all { w -> own.any { it == w || it == w + "s" || w == it + "s" } } } }
  }

  /** What Android's own settings are about: Android keeps these words. */
  private val systemWords = setOf("wifi", "bluetooth", "internet", "red", "redes", "datos", "moviles", "conectividad", "conexion", "conexiones",
    "pantalla", "brillo", "bateria", "sonido", "sonidos", "volumen", "vibracion", "tono", "tonos", "notificacion", "notificaciones", "ubicacion",
    "accesibilidad", "seguridad", "privacidad", "permisos", "almacenamiento", "memoria", "fecha", "hora", "idioma", "idiomas", "teclado",
    "aplicacion", "aplicaciones", "app", "apps", "cuenta", "cuentas", "sistema", "telefono", "celular", "android", "nfc", "vpn", "modo", "avion",
    "fondo", "camara", "microfono", "desarrollador", "actualizacion", "actualizaciones")

  /** The section [subject] names: by title or keyword, the best single section. */
  fun bestSection(subject: String): Section? {
    val words = normalized(subject).split(' ').filter { it.length >= 3 && it !in stopWords }
    if (words.isEmpty()) return null
    val scored = sections.map { s ->
      val hay = normalized("${s.title} ${s.keywords}").split(' ')
      s to words.count { w -> hay.any { it.startsWith(w) || w.startsWith(it) && it.length >= 4 } }
    }.filter { it.second > 0 }
    val best = scored.maxOfOrNull { it.second } ?: return null
    val top = scored.filter { it.second == best }.map { it.first }
    top.singleOrNull()?.let { return it }
    // A tie («las escenas» is a keyword of two sections): the one whose own title names it, if only one does.
    return top.singleOrNull { s ->
      val title = normalized(s.title).split(' ')
      words.all { w -> title.any { it.startsWith(w) || w.startsWith(it) && it.length >= 4 } }
    }
  }

  private val stopWords = setOf("los", "las", "del", "con", "para", "mis", "que")
}
