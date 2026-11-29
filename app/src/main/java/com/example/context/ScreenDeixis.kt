package com.example.context

import java.text.Normalizer
import java.util.Locale

/**
 * Gate for «lo que estoy mirando»: a request takes the screen only when there is one and the words point at it
 * («esto», «ese número», «acá», «lo que dice», «resumime», «traducí», «de qué trata»). «Poné un timer» never does.
 */
object ScreenDeixis {
  sealed interface Intent {
    /** «Llamá a ese». */
    data object Call : Intent
    /** «Agendá esa fecha». */
    data object Schedule : Intent
    /** «Abrí ese link». */
    data object Open : Intent
    /** «Copiá el alias». */
    data object Copy : Intent
    /** «Resumime esto», «traducilo», «qué dice»: the screen text goes out as a quoted reference. */
    data object Query : Intent
  }

  private const val NOUNS = "numero|telefono|celular|fecha|dia|evento|turno|link|enlace|pagina|url|web|sitio|direccion|" +
    "mail|correo|email|alias|cbu|cvu|texto|nota|mensaje|articulo|chat|pantalla|contacto|horario|reunion|cita|dato|datos"

  /** Pointing words that refer to the screen on their own. */
  private val standalone = Regex("\\b(?:esto|aca|aqui|en (?:la )?pantalla|lo que (?:dice|veo|estoy viendo|estoy leyendo|aparece|sale))\\b")
  /** «este/esta/ese/esa» point only before a noun or at the end («llamá a ese»), never «¿cómo está el clima?». */
  private val demonstrative = Regex("\\b(?:este|esta|ese|esa|estos|estas|esos|esas)\\b(?= (?:$NOUNS)\\b|\\s*$)")
  /** «Resumime», «traducilo», «qué dice», «de qué trata»: on their own or before a target, never «traducí hola». */
  private val queryVerbs = Regex("\\b(?:(?:resumi(?:me|lo|la)?|resumir|resume|traduci(?:me|lo|la)?|traducir|traduce)" +
    "(?=\\s*$| (?:al|a|en|esto|eso|todo|un poco|rapido|brevemente)\\b)|que dice(?=\\s*$| (?:aca|ahi|esto|eso|la pantalla|el texto)\\b)|" +
    "de que (?:se )?trata(?=\\s*$| (?:esto|eso)\\b))")
  private val call = Regex("\\b(?:llama(?:lo|la)?|llamar|llamame|marca(?:lo|la)?|marcar|disca(?:lo|la)?|discar)\\b")
  private val schedule = Regex("\\b(?:agenda(?:lo|la)?|agendar|agendame|anota(?:lo|la)? en (?:el |mi )?(?:calendario|agenda)|guarda(?:lo|la)? en (?:el |mi )?(?:calendario|agenda))\\b")
  private val open = Regex("\\b(?:abri(?:lo|la|me)?|abrir|entra a|anda a)\\b")
  private val copy = Regex("\\b(?:copia(?:lo|la|me)?|copiar)\\b")

  /** Lowercase without accents; «está» is kept apart from «esta» before folding, so a verb never points. */
  fun fold(text: String): String {
    val lower = text.lowercase(Locale.ROOT).replace(Regex("\\best[áa]\\b(?= (?:bien|mal|el|la|lloviendo|abierto|abierta|cerrado|cerrada|haciendo|por)\\b)"), "estar")
      .replace("está", "estar")
    return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
      .replace(Regex("[¿?¡!.,;:«»\"“”()]"), " ").replace(Regex("\\s+"), " ").trim()
  }

  /** True when the words refer to what is on screen. Pure; does not look at the screen itself. */
  fun refersToScreen(text: String): Boolean {
    val folded = fold(text)
    return standalone.containsMatchIn(folded) || demonstrative.containsMatchIn(folded) || queryVerbs.containsMatchIn(folded)
  }

  /** Null unless there is a screen and the request points at it. */
  fun resolve(text: String, screen: ScreenContext?): Intent? {
    if (screen == null || !refersToScreen(text)) return null
    val folded = fold(text)
    return when {
      // An action verb wins: «llamá al número que dice acá» calls, it does not send the screen anywhere.
      call.containsMatchIn(folded) -> Intent.Call
      schedule.containsMatchIn(folded) -> Intent.Schedule
      copy.containsMatchIn(folded) -> Intent.Copy
      open.containsMatchIn(folded) -> Intent.Open
      else -> Intent.Query
    }
  }

  /** The entity kinds an action intent uses. */
  fun kinds(intent: Intent): Set<ScreenEntity.Kind> = when (intent) {
    Intent.Call -> setOf(ScreenEntity.Kind.PHONE)
    Intent.Schedule -> setOf(ScreenEntity.Kind.DATE)
    Intent.Open -> setOf(ScreenEntity.Kind.URL)
    Intent.Copy -> setOf(ScreenEntity.Kind.CBU, ScreenEntity.Kind.ALIAS, ScreenEntity.Kind.EMAIL)
    Intent.Query -> emptySet()
  }
}
