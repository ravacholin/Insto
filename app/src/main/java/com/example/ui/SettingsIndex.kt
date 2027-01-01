package com.example.ui

import com.example.phone.PhoneCommand
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import java.text.Normalizer
import java.util.Locale

/**
 * The map of Ajustes, declared in one place: its categories, the sections of each one and the settings inside them, with
 * their titles, their order and the words each is also found by. [screens.AssistantSettingsScreen] draws what is here
 * and only adds each section's state and content; the search and the voice read the same list. Pure, so a JVM test
 * checks that the screen has a content for every section and nothing else. The search ignores accents and capitals and
 * matches parts of words.
 */
object SettingsIndex {
  /** A category: a page of Ajustes, with one line of what is inside. */
  data class Group(val key: String, val title: String, val summary: String)

  data class Section(val key: String, val title: String, val group: Group, val keywords: String = "")

  data class Setting(val section: String, val title: String, val keywords: String = "")

  data class Hit(val section: Section, val setting: Setting?)

  private val start = Group("start", "Asistente y panel", "Puesta a punto, permisos, cómo se abre y modo banco")
  private val look = Group("look", "Inicio y apariencia", "Qué muestra Inicio, movimiento y notificaciones en curso")
  private val voice = Group("voice", "Voz e IA", "Reconocimiento, modelos, respuestas, sonido y frases")
  private val agent = Group("agent", "Agente y ChatGPT", "Slack, a dónde va cada pedido, propuestas y capturas")
  private val personal = Group("personal", "Personal", "Contactos, lugares, notas, recordatorios y lo que compartís")
  private val automation = Group("automation", "Automatización", "Escenas, rutinas, avisos y atajos")
  private val services = Group("services", "Servicios", "Clima, rutas, Spotify, Omniremote y WhatsApp")
  private val maintenance = Group("maintenance", "Mantenimiento", "Centro de salud, copia de seguridad y registros")

  /** The categories, in the order of the index: what is needed to start first, maintenance last. */
  val groups: List<Group> = listOf(start, look, voice, agent, personal, automation, services, maintenance)

  /** The sections, each category's in the order of its page: the most used first. The keys never change: links use them. */
  val sections: List<Section> = listOf(
    Section("whatsapp", "Puesta a punto", start, "whatsapp contacto fijado orbe audio grabar mantener permisos microfono todo listo puesta en marcha"),
    Section("assistant", "Asistente predeterminado", start, "asistente predeterminado boton inicio mantener apretado rol android gesto digital panel flotante"),
    Section("accessibility", "Accesibilidad", start, "accesibilidad reloj alarma servicio permisos envio automatico whatsapp cronometro"),
    Section("panel", "Panel y formas de abrirlo", start, "panel confirmar mantener apretado llamadas mensajes borrados boton flotante burbuja tecla volumen teclado"),
    Section("banking", "Modo banco", start, "modo banco bancario mercado pago dinero pagos apps bancarias accesibilidad acceso de uso automatico reactivar permiso adb"),

    Section("inicio", "Inicio y Mi día", look, "inicio hoy portada pestanas secciones mostrar ocultar esconder mi dia tu dia resumen del dia como viene el dia bitacora ahora para decidir accesos rapidos"),
    Section("appearance", "Apariencia", look, "apariencia movimiento animaciones perfil carbon pure fluid kinetic vibracion tactil reducir movimiento"),
    Section("statusbar", "Notificaciones en curso", look, "notificacion notificaciones en curso temporizador cronometro escena"),

    Section("providers", "Reconocimiento e interpretación", voice, "groq gemini clave api transcripcion proveedores ia vocabulario palabras propias diccionario"),
    Section("ai_models", "Modelos de IA", voice, "modelos ia perfil automatico rapido solo local personalizado respaldo razonamiento latencia diagnostico gemini groq whisper decisions"),
    Section("answers", "Respuestas en voz alta", voice, "leer voz alta respuestas auriculares seguir escuchando pausar audio musica"),
    Section("feedback", "Sonido y vibración", voice, "sonido vibracion tonos avisos sonoros manos libres senales"),
    Section("phrases", "Frases aprendidas", voice, "atajos palabras ensenar frases aprendidas"),
    Section("alarmvoice", "Alarmas y temporizadores por voz", voice, "alarma callar voz posponer despertador reloj temporizador temporizadores sonar escuchar detener"),

    Section("agent", "Slack y tu Dot", agent, "slack dot agente token xoxp mensaje directo dm mudar mudanza instinct conexion prueba"),
    Section("routing", "Enrutamiento automático", agent, "enrutamiento destino chatgpt dot agente consulta tarea automatico preferencias aprendidas delegar envio directo palabras clave fidelo laboratorio"),
    Section("proposals", "Propuestas del agente", agent, "propuestas instinct dot slack sugerencias acciones ordenes insto autonomia bitacora respuestas"),
    Section("chatgpt", "Envío en ChatGPT", agent, "chatgpt enviar envio automatico solo consultas capturas diagnostico intento"),
    Section("screen", "Captura de pantalla", agent, "captura pantalla screenshot leer pantalla imagen apps excluidas"),

    Section("contacts", "Contactos", personal, "contactos apodos mama papa elegido recordar contacto"),
    Section("places", "Lugares", personal, "casa trabajo wifi ubicacion llegar salir lugares"),
    Section("notes", "Notas y listas", personal, "notas listas super compras anotar tachar"),
    Section("reminders", "Recordatorios", personal, "recordame avisame cuando desbloquee auriculares cargador wifi bateria"),
    Section("context", "Insto Context", personal, "context compartir compartis entender leer imagen memoria direcciones eventos enlaces"),

    Section("scenes", "Escenas", automation, "escenas modo clase rodaje no molestar brillo timbre pasos terminar"),
    Section("routines", "Rutinas", automation, "rutinas guardar eso como modo cine pasos renombrar borrar"),
    Section("proactive", "Sugerencias proactivas", automation, "proactivas sugerir aviso paraguas notificaciones umbral sugerencias escenas lluvia inminente notificacion feriados feriado"),
    Section("habits", "Atajos según tus hábitos", automation, "habitos sugerencias ambient aprendizaje aprender atajos silenciadas"),
    Section("shortcuts", "Accesos directos", automation, "apps atajos shortcuts accesos directos"),

    Section("weather", "SMN y clima", services, "clima tiempo temperatura sensacion termica lluvia pronostico localidad smn alias habitual ubicacion modo viaje"),
    Section("routes", "Cómo llegar", services, "cuanto tardo llevame ruta maps google routes clave auto colectivo caminando bici"),
    Section("spotify", "Spotify", services, "spotify musica reproducir cuenta conectar client id"),
    Section("omniremote", "Omniremote", services, "control remoto tv dispositivos omniremote casa"),
    Section("whatsapp_reply", "Responder WhatsApp desde Insto", services, "responder contestar respuesta directa whatsapp notificacion respondele contestale decile privacidad"),

    Section("health", "Centro de salud", maintenance, "arreglar reparar permisos avisos salud diagnostico contadores problemas recuperacion"),
    Section("backup", "Copia de seguridad y restauración", maintenance, "copia seguridad respaldo exportar importar restaurar backup"),
    Section("activity", "Actividad reciente", maintenance, "actividad historial registros registro envios"),
  )

  /** What each section has inside, by the title its control has on screen. */
  val settings: List<Setting> = listOf(
    Setting("assistant", "Elegir asistente", "predeterminado usar insto"),
    Setting("panel", "Botón flotante", "burbuja pill flotar pantalla completa"),
    Setting("panel", "Abrir con la tecla de volumen", "mantener subir bajar atajo"),
    Setting("panel", "Abrir teclado con el asistente", "escribir"),
    Setting("panel", "Mantener para confirmar llamadas, mensajes y borrados", "confirmacion apretar sostener seguridad"),
    Setting("accessibility", "Abrir Accesibilidad", "servicio reloj alarma timer"),
    Setting("banking", "Activar automáticamente", "mercado pago app bancaria"),
    Setting("banking", "Reactivar al salir del banco", "reactivacion automatica accesibilidad permiso computadora adb usb"),
    Setting("inicio", "Pestañas de Inicio", "notas rutinas aprender agente ocultar"),
    Setting("inicio", "Portada de Hoy", "temperatura titular lluvia lo proximo pronostico feriado"),
    Setting("inicio", "Secciones de Hoy", "ahora para decidir bitacora accesos rapidos ultima respuesta"),
    Setting("inicio", "Qué incluye Mi día", "mi dia resumen clima agenda alarma recordatorios en curso"),
    Setting("appearance", "Perfil de movimiento", "carbon pure fluid kinetic animaciones menos movimiento"),
    Setting("statusbar", "Mostrar notificaciones en curso", "notificacion en curso temporizador cronometro escena"),
    Setting("statusbar", "Cronómetro en las notificaciones", "cronometro olvidado notificacion en curso"),
    Setting("providers", "Clave de Groq", "transcripcion"),
    Setting("providers", "Clave de Gemini", "interpretacion"),
    Setting("providers", "Motor de transcripción", "whisper live local idioma"),
    Setting("providers", "Transcripción de respaldo", "local vosk sin internet modelo descargar"),
    Setting("providers", "Diccionario personal", "vocabulario propio palabras nombres como se escribe reconocimiento"),
    Setting("answers", "Leer respuestas en voz alta", "voz auriculares"),
    Setting("answers", "Seguir escuchando después de responder", "conversacion seguimiento microfono ida y vuelta"),
    Setting("answers", "Pausar el audio mientras escucho", "musica spotify youtube video foco pausar audio microfono"),
    Setting("feedback", "Avisos al grabar y enviar", "sonidos tonos manos libres"),
    Setting("phrases", "Editar frases", "atajos"),
    Setting("alarmvoice", "Callar alarma con la voz", "posponer"),
    Setting("alarmvoice", "Escuchar al sonar un temporizador", "detener temporizador voz"),
    Setting("routing", "Consultas directas a ChatGPT", "chatgpt"),
    Setting("routing", "Tareas directas al agente", "dot delegar"),
    Setting("routing", "Palabras de envío directo", "fidelo"),
    Setting("routing", "Destinos aprendidos", "preferencias"),
    Setting("chatgpt", "Enviar consultas en ChatGPT automáticamente", "enviar solo"),
    Setting("chatgpt", "Enviar capturas en ChatGPT automáticamente", "enviar solo imagen pantalla"),
    Setting("screen", "Capturar al abrir Insto", "leer la pantalla"),
    Setting("screen", "Apps excluidas de la captura", "privacidad"),
    Setting("contacts", "Apodos", "mama papa contador"),
    Setting("contacts", "Contactos elegidos", "recordar eleccion"),
    Setting("places", "Casa", "wifi"),
    Setting("places", "Trabajo", "wifi"),
    Setting("notes", "Listas", "super compras"),
    Setting("notes", "Notas sueltas", "anotar"),
    Setting("reminders", "Recordatorios guardados", "avisos"),
    Setting("context", "Entender lo que compartís", "compartir seleccionar texto imagen"),
    Setting("proactive", "Sugerir escenas", "llegar casa trabajo evento clase"),
    Setting("proactive", "Aviso de lluvia", "paraguas pronostico umbral afuera"),
    Setting("proactive", "Lluvia inminente (prueba)", "lluvia ya empieza a llover minutos rainbow clave aciertos llovio registro nowcast omisiones"),
    Setting("proactive", "Avisar cuando esté por parar", "lluvia inminente para parar termina seco escampa deja de llover nowcast"),
    Setting("proactive", "Clave de Rainbow Weather", "lluvia inminente rainbow api nowcast"),
    Setting("proactive", "Ver ejemplo", "lluvia inminente aviso notificacion prueba muestra sonido nowcast"),
    Setting("proactive", "No avisar durante una escena", "lluvia inminente silencio modo clase nowcast"),
    Setting("proactive", "Está lloviendo y no me avisó", "lluvia inminente omision aciertos registro nowcast"),
    Setting("proactive", "Avisar también solo con el radar (experimental)", "lluvia inminente radar sinarame nowcast"),
    Setting("proactive", "Usar el radar para confirmar", "lluvia inminente radar sinarame ezeiza mar del plata eco nowcast"),
    Setting("proactive", "Feriados", "feriado feriados no laborable puente alarma vispera argentinadatos"),
    Setting("proactive", "Día laborable sin alarma", "laborable habil alarma despertador olvide sin alarma manana trabajo"),
    Setting("proactive", "Hora del aviso de feriados", "feriado hora aviso noche 21"),
    Setting("habits", "Sugerencias según tus hábitos", "habitos"),
    Setting("shortcuts", "Atajos de apps", "shortcuts"),
    Setting("weather", "Localidad habitual", "ciudad ubicacion"),
    Setting("weather", "Alias del clima", "alias"),
    Setting("omniremote", "Dispositivos", "tv"),
    Setting("health", "Arreglar lo que se pueda", "reparar solucionar recuperar problemas avisos"),
    Setting("health", "Diagnóstico completo", "comprobar revisar todo"),
    Setting("health", "Desactivadas por vos", "apagadas funciones activar"),
    Setting("health", "Estabilidad", "cierres errores silenciosos copiar informe"),
    Setting("health", "Lluvia inminente", "rainbow radar estado consultas canal nowcast"),
    Setting("health", "Laboratorio", "corpus evaluar probar frase lluvia radar reglas exportar diagnostico"),
    Setting("health", "Puntualidad", "demoras alarmas tarde bateria"),
    Setting("health", "Historial de incidentes", "fallas incidentes"),
    Setting("health", "Exportar informe", "json tecnico sanitizado"),
    Setting("backup", "Exportar configuración", "respaldo claves rainbow google routes"),
    Setting("backup", "Importar configuración", "restaurar"),
    Setting("backup", "Incluir notas y recordatorios en la copia de Android", "google automatica espejo telefono nuevo"),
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

  /**
   * What [query] finds; every word must appear, in part. First the sections it names by their title, then the settings
   * that match on their own, then what matches only by a keyword of the section or by its category.
   */
  fun search(query: String): List<Hit> {
    val words = normalized(query).split(' ').filter { it.length >= 2 }
    if (words.isEmpty()) return emptyList()
    val bySection = sections.associateBy { it.key }
    val named = sections.filter { matches(it.title, words) }.map { Hit(it, null) }
    val own = settings.filter { matches("${it.title} ${it.keywords}", words) }.map { Hit(bySection.getValue(it.section), it) }
    val inside = settings.mapNotNull { s ->
      val section = bySection.getValue(s.section)
      Hit(section, s).takeIf { matches("${s.title} ${s.keywords} ${section.title}", words) }
    }
    val related = sections.filter { matches("${it.title} ${it.keywords} ${it.group.title}", words) }.map { Hit(it, null) }
    return (named + own + inside + related).distinct().take(MAX_HITS)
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
