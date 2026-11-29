package com.example.assist

/**
 * The explicit grammar of «manos», without any model: «tocá el 3», «apretá Aceptar», «escribí "hola" en el 2»,
 * «bajá», «volvé», «tildá el 4», «el 3», «mostrame qué puedo tocar», «hacé que …», «pará».
 *
 * The text to write comes only from the person's words: between quotes, or what follows «escribí», or one explicit
 * screen entity («escribí ese número»). Nothing here acts; [ScreenVerb] is only what was asked.
 */
sealed interface ScreenVerb {
  /** A mark named by its number or by its label. */
  sealed interface Ref {
    data class Number(val n: Int) : Ref
    data class Label(val text: String) : Ref {
      override fun toString() = "Label(chars=${text.length})"
    }
  }

  enum class Direction { DOWN, UP }

  /** What «escribí ese …» refers to among the entities read from the screen. */
  enum class Entity { PHONE, MAIL, URL, DATE, ALIAS, CBU }

  data object Show : ScreenVerb
  data class Pick(val n: Int) : ScreenVerb
  data class Tap(val ref: Ref) : ScreenVerb
  data class Type(val text: String?, val entity: Entity?, val ref: Ref?) : ScreenVerb {
    override fun toString() = "Type(chars=${text?.length ?: 0}, entity=$entity, ref=$ref)"
  }
  data class Scroll(val direction: Direction, val ref: Ref?) : ScreenVerb
  data object Back : ScreenVerb
  data class Toggle(val on: Boolean, val ref: Ref) : ScreenVerb
  data class Do(val goal: String) : ScreenVerb {
    override fun toString() = "Do(chars=${goal.length})"
  }
  data object Confirm : ScreenVerb
  data object Cancel : ScreenVerb
  data object Stop : ScreenVerb

  /** Verbs that only make sense while marks are shown or a step waits: bare «bajá», «volvé», «sí», «el 3», «pará». */
  val needsSession: Boolean get() = this is Pick || this is Confirm || this is Cancel || this is Stop ||
    this is Back || (this is Scroll && ref == null) || (this is Type && ref == null && entity == null)
}

object ScreenVerbs {
  const val MAX_TEXT = 500

  private val numberWords = listOf("cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "diez",
    "once", "doce", "trece", "catorce", "quince", "dieciseis", "diecisiete", "dieciocho", "diecinueve", "veinte",
    "veintiuno", "veintidos", "veintitres", "veinticuatro", "veinticinco", "veintiseis", "veintisiete", "veintiocho",
    "veintinueve", "treinta")

  private val show = Regex("^(?:mostrame|mostra|decime|marcame|numerame)? ?(?:que|lo que|donde) (?:puedo|podes|se puede) (?:tocar|apretar|hacer)$|" +
    "^(?:senala|senalame|senalalo|senalar|numera|numeralos|marca los botones|mostrame los botones)$")
  private val tap = Regex("^(?:toca|toque|tocame|apreta|apretame|presiona|pulsa|hace (?:clic|click) en|clic en|click en) (?:en )?(.+)$")
  private val toggle = Regex("^(destilda|tilda|destildame|tildame) (.+)$")
  private val scroll = Regex("^(baja|bajate|subi|subite|scrollea|desplazate|desplaza|anda) ?(?:para |hacia )?(abajo|arriba)?(?: un poco| mas| un poco mas)?(?: en (.+))?$")
  private val back = Regex("^(?:volve|volve atras|volver|atras|anda para atras|anda atras|volve para atras)$")
  private val pick = Regex("^(?:el|la)? ?(?:numero |opcion )?([a-z0-9]+)$")
  private val stop = Regex("^(?:para|parar|pare|basta|frena|frenar|detenete|deteneme|stop|listo ya|ya esta)$")
  private val confirm = Regex("^(?:si|dale|confirmo|confirmar|confirma|hacelo|ok|okay|de una|si hacelo|si dale)$")
  private val cancel = Regex("^(?:no|cancela|cancelar|no lo hagas|mejor no)$")
  private val doThat = Regex("^hace que (.+)$", RegexOption.IGNORE_CASE)
  private val typeHead = Regex("^\\s*escrib(?:[ií]|ir)\\s+(.+)$", RegexOption.IGNORE_CASE)
  private val quoted = Regex("[\"“”«»'‘’]([^\"“”«»]+)[\"“”«»'‘’]")
  private val inNumber = Regex("^(.*?)\\s+en\\s+(?:el|la)\\s+(?:n[uú]mero\\s+)?(\\d{1,2}|[a-zA-Z]+)\\s*[.!]?$", RegexOption.IGNORE_CASE)
  private val inField = Regex("^(.*?)\\s+en\\s+(?:el|la)\\s+((?:campo|casilla|cuadro|recuadro|buscador|barra)\\b.*)$", RegexOption.IGNORE_CASE)
  private val entity = Regex("^(?:ese|esa|el|la)\\s+(n[uú]mero|tel[eé]fono|mail|correo|e-?mail|link|enlace|url|direcci[oó]n web|fecha|alias|cbu|cvu)\\s*[.!]?$", RegexOption.IGNORE_CASE)

  fun parse(raw: String): ScreenVerb? {
    val original = raw.trim().trimEnd('.', '!', '?').trim()
    if (original.isEmpty()) return null
    typeHead.matchEntire(original)?.let { return type(it.groupValues[1].trim()) }
    doThat.matchEntire(ScreenLabels.normalize(original))?.let {
      val goal = Regex("^\\s*h[aá]c[eé]\\s+que\\s+", RegexOption.IGNORE_CASE).replace(original, "").trim()
      return ScreenVerb.Do(goal.ifEmpty { it.groupValues[1] }.take(MAX_TEXT))
    }
    val s = ScreenLabels.normalize(original)
    if (show.matches(s)) return ScreenVerb.Show
    if (stop.matches(s)) return ScreenVerb.Stop
    if (confirm.matches(s)) return ScreenVerb.Confirm
    if (cancel.matches(s)) return ScreenVerb.Cancel
    if (back.matches(s)) return ScreenVerb.Back
    tap.matchEntire(s)?.let { match -> return ref(match.groupValues[1])?.let { ScreenVerb.Tap(it) } }
    toggle.matchEntire(s)?.let { match ->
      return ref(match.groupValues[2])?.let { ScreenVerb.Toggle(!match.groupValues[1].startsWith("des"), it) }
    }
    scroll.matchEntire(s)?.let { match ->
      val verb = match.groupValues[1]
      val where = match.groupValues[2]
      val direction = when {
        where == "arriba" -> ScreenVerb.Direction.UP
        where == "abajo" -> ScreenVerb.Direction.DOWN
        verb.startsWith("subi") -> ScreenVerb.Direction.UP
        verb.startsWith("baja") -> ScreenVerb.Direction.DOWN
        else -> return null
      }
      val target = match.groupValues[3].takeIf { it.isNotBlank() }?.let { ref(it) ?: return null }
      return ScreenVerb.Scroll(direction, target)
    }
    pick.matchEntire(s)?.let { match -> number(match.groupValues[1])?.let { return ScreenVerb.Pick(it) } }
    return null
  }

  /** «el 3», «3», «la tres», «el número 12» → 3, 3, 3, 12; anything else is a label. */
  fun ref(text: String): ScreenVerb.Ref? {
    val s = ScreenLabels.normalize(text).removePrefix("en ")
    val bare = s.replace(Regex("^(?:el|la|los|las) "), "").replace(Regex("^(?:numero|opcion|boton) "), "").trim()
    if (bare.isEmpty()) return null
    number(bare)?.let { return ScreenVerb.Ref.Number(it) }
    return ScreenVerb.Ref.Label(bare)
  }

  fun number(word: String): Int? {
    val s = word.trim()
    s.toIntOrNull()?.let { return it.takeIf { n -> n in 1..ScreenMarks.MAX_MARKS } }
    if (s in setOf("un", "una")) return 1
    return numberWords.indexOf(s).takeIf { it >= 1 }
  }

  private fun type(rest: String): ScreenVerb? {
    var body = rest
    var text: String? = null
    quoted.find(body)?.let { found ->
      text = found.groupValues[1].trim()
      body = (body.substring(0, found.range.first) + " " + body.substring(found.range.last + 1)).trim()
    }
    var target: ScreenVerb.Ref? = null
    if (text != null) {
      // What is left after the quotes: «en el 2», «en el campo de búsqueda», «en Buscar».
      val where = body.replace(Regex("^en\\s+", RegexOption.IGNORE_CASE), "").trim()
      if (where.isNotEmpty()) target = fieldRef(where) ?: return null
    } else {
      val number = inNumber.matchEntire(body)?.takeIf { number(ScreenLabels.normalize(it.groupValues[2])) != null }
      val field = inField.matchEntire(body)
      when {
        number != null -> { body = number.groupValues[1].trim(); target = ScreenVerb.Ref.Number(number(ScreenLabels.normalize(number.groupValues[2]))!!) }
        field != null -> { body = field.groupValues[1].trim(); target = fieldRef(field.groupValues[2]) }
      }
      entity.matchEntire(body)?.let { return ScreenVerb.Type(null, entityOf(ScreenLabels.normalize(it.groupValues[1])), target) }
      text = body
    }
    val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.length > MAX_TEXT || value.any { it.isISOControl() }) return null
    return ScreenVerb.Type(value, null, target)
  }

  private fun fieldRef(where: String): ScreenVerb.Ref? {
    val s = ScreenLabels.normalize(where)
      .replace(Regex("^(?:el|la) "), "")
      .replace(Regex("^(?:campo|casilla|cuadro|recuadro|barra)(?: de(?: texto)?(?: de| del| para)?)? ?"), "")
      .trim()
    if (s.isEmpty()) return null
    number(s.removePrefix("numero ").trim())?.let { return ScreenVerb.Ref.Number(it) }
    return ScreenVerb.Ref.Label(s)
  }

  private fun entityOf(word: String): ScreenVerb.Entity = when {
    word.startsWith("numero") || word.startsWith("telefono") -> ScreenVerb.Entity.PHONE
    word.contains("mail") || word == "correo" -> ScreenVerb.Entity.MAIL
    word == "fecha" -> ScreenVerb.Entity.DATE
    word == "alias" -> ScreenVerb.Entity.ALIAS
    word == "cbu" || word == "cvu" -> ScreenVerb.Entity.CBU
    else -> ScreenVerb.Entity.URL
  }
}
