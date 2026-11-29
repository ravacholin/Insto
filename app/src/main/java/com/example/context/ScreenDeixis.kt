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
    /** «Resumime esto», «traducilo», «qué dice»: answered in the panel from the screen text (Groq, fase 2). */
    data object Query : Intent
    /** «Mandale esto a Instinct», «preguntale a Instinct qué dice esto»: the old path, with its preview. */
    data object Forward : Intent
  }

  private const val NOUNS = "numero|telefono|celular|fecha|dia|evento|turno|link|enlace|pagina|url|web|sitio|direccion|" +
    "mail|correo|email|alias|cbu|cvu|texto|nota|mensaje|articulo|chat|pantalla|contacto|horario|reunion|cita|dato|datos|" +
    "foto|imagen|grafico|mapa|dibujo|captura"

  /** Pointing words that refer to the screen on their own. */
  private val standalone = Regex("\\b(?:esto|aca|aqui|en (?:la )?pantalla|lo que (?:dice|veo|estoy viendo|estoy leyendo|aparece|sale))\\b")
  /** «este/esta/ese/esa» point only before a noun or at the end («llamá a ese»), never «¿cómo está el clima?». */
  private val demonstrative = Regex("\\b(?:este|esta|ese|esa|estos|estas|esos|esas)\\b(?= (?:$NOUNS)\\b|\\s*$)")
  /** «Resumime», «traducilo», «qué dice», «de qué trata»: on their own or before a target, never «traducí hola». */
  private val queryVerbs = Regex("\\b(?:(?:resumi(?:me|lo|la)?|resumir|resume|traduci(?:me|lo|la)?|traducir|traduce)" +
    "(?=\\s*$| (?:al|a|en|esto|eso|todo|un poco|rapido|brevemente)\\b)|que dice(?=\\s*$| (?:aca|ahi|esto|eso|la pantalla|el texto)\\b)|" +
    "de que (?:se )?trata(?=\\s*$| (?:esto|eso)\\b)|" +
    // Visual requests (fase 3): «qué ves», «describí lo que hay», «describime esto».
    "que ves(?=\\s*$| (?:aca|ahi|en (?:la )?pantalla)\\b)|" +
    "(?:describi(?:me|lo|la)?|describir|describe)(?=\\s*$| (?:esto|eso|todo|lo que|la pantalla|la imagen|la foto)\\b))")
  private val call = Regex("\\b(?:llama(?:lo|la)?|llamar|llamame|marca(?:lo|la)?|marcar|disca(?:lo|la)?|discar)\\b")
  private val schedule = Regex("\\b(?:agenda(?:lo|la)?|agendar|agendame|anota(?:lo|la)? en (?:el |mi )?(?:calendario|agenda)|guarda(?:lo|la)? en (?:el |mi )?(?:calendario|agenda))\\b")
  private val open = Regex("\\b(?:abri(?:lo|la|me)?|abrir|entra a|anda a)\\b")
  private val copy = Regex("\\b(?:copia(?:lo|la|me)?|copiar)\\b")
  /** Only a request that names Instinct forwards the screen there. */
  private val instinct = Regex("\\binstinct\\b")
  /**
   * «Pasale la captura a Instinct», «mandale la pantalla a Instinct» (fase 5): a sending verb and the screen named as
   * a thing, without «esto». Only together with [instinct].
   */
  private val forwardRequest = Regex("\\b(?:manda|pasa|envia|reenvia|comparti|mostra)(?:le|selo|sela|les)?\\b.*\\b(?:la |esta |esa )?" +
    "(?:pantalla|captura|imagen|foto)\\b")
  /** Words that can only mean the screen, even without one: «resumime», «qué dice», «lo que dice la pantalla». */
  private val explicitScreen = Regex("\\b(?:en (?:la )?pantalla|lo que (?:dice|veo|estoy viendo|estoy leyendo|aparece|sale))\\b")
  /** «¿Y cuánto sale?», «¿quién lo firma?»: a short question that continues an answer about the same screen. */
  private val followUp = Regex("^(?:y|e|que|cuanto|cuanta|cuantos|cuantas|cuando|donde|quien|quienes|como|cual|cuales|" +
    "por que|para que|hay|tiene|dice|explica(?:me|lo)?|deci(?:me)?)\\b")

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
    if (screen == null) return null
    val folded = fold(text)
    if (instinct.containsMatchIn(folded) && forwardRequest.containsMatchIn(folded)) return Intent.Forward
    if (!refersToScreen(text)) return null
    return when {
      // Naming Instinct is explicit: the screen goes there as a quoted reference, after its preview.
      instinct.containsMatchIn(folded) -> Intent.Forward
      // An action verb wins: «llamá al número que dice acá» calls, it does not send the screen anywhere.
      call.containsMatchIn(folded) -> Intent.Call
      schedule.containsMatchIn(folded) -> Intent.Schedule
      copy.containsMatchIn(folded) -> Intent.Copy
      open.containsMatchIn(folded) -> Intent.Open
      else -> Intent.Query
    }
  }

  /**
   * True when the request can only be about the screen («resumime esto», «qué dice», «lo que aparece en pantalla»):
   * without a screen, Insto says it cannot see it instead of sending the words to Instinct. «Esto» alone is not
   * enough («recordame esto mañana»), and an action or a request that names Instinct keeps its own path.
   */
  fun needsScreen(text: String): Boolean {
    val folded = fold(text)
    if (instinct.containsMatchIn(folded) || call.containsMatchIn(folded) || schedule.containsMatchIn(folded) ||
      copy.containsMatchIn(folded) || open.containsMatchIn(folded)) return false
    return queryVerbs.containsMatchIn(folded) || explicitScreen.containsMatchIn(folded)
  }

  /** A follow-up question about the screen just answered («¿y cuánto sale?»). Callers check a local command first. */
  fun isFollowUp(text: String): Boolean {
    val folded = fold(text)
    if (folded.isEmpty() || folded.length > 200 || instinct.containsMatchIn(folded)) return false
    return followUp.containsMatchIn(folded) || text.trim().endsWith("?")
  }

  /** The entity kinds an action intent uses. */
  fun kinds(intent: Intent): Set<ScreenEntity.Kind> = when (intent) {
    Intent.Call -> setOf(ScreenEntity.Kind.PHONE)
    Intent.Schedule -> setOf(ScreenEntity.Kind.DATE)
    Intent.Open -> setOf(ScreenEntity.Kind.URL)
    Intent.Copy -> setOf(ScreenEntity.Kind.CBU, ScreenEntity.Kind.ALIAS, ScreenEntity.Kind.EMAIL)
    Intent.Query, Intent.Forward -> emptySet()
  }
}
