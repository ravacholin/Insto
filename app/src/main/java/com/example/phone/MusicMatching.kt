package com.example.phone

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Nombres de música oídos (1.54.0), la parte pura: una clave fonética para el castellano rioplatense, con algunas reglas
 * para el inglés pronunciado a la criolla, y una similitud que combina Jaro-Winkler sobre esa clave con Jaccard de
 * palabras. Nada acá toca Android, la red ni un modelo.
 *
 * La clave compara cómo suena, no cómo se escribe: «Radiohead» y «radio jed», «Charly» y «Charlie», «Vicentico» y
 * «Bicentico» quedan iguales o casi. Es simétrica: se aplica igual a lo oído y al nombre del catálogo.
 *
 * 1.57.0: además de esa clave, unas pocas lecturas alternativas y acotadas ([nameForms], [heardForms]): cómo diría un
 * hispanohablante el nombre escrito en inglés («Arcade Fire» → «arkeid fair»), en alemán o nórdico («Neubauten» →
 * «noibauten», «Björk» → «byork»), o deletreado si es una sigla («AC/DC» → «eisi disi»); y, del lado de lo oído, la «c»
 * leída como en inglés («bucet» → «buket») o un «de» inicial que era «the». Ninguna es una lista de equivalencias: son
 * reglas de pronunciación, y una forma alternativa siempre pesa un poco menos que la principal.
 */
internal object MusicPhonetics {
  private val marks = Regex("\\p{M}+")
  private val nonWord = Regex("[^a-z0-9]+")
  private val articles = setOf("el", "la", "los", "las", "the")

  /** Minúsculas, sin tildes ni signos; «&» es «y». Las palabras quedan separadas por un espacio. */
  fun fold(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(marks, "").replace("ø", "o").replace("æ", "ae").replace("ß", "ss")
    .replace("&", " y ").replace(nonWord, " ").trim()

  /** Las claves de cada palabra, sin el artículo inicial cuando hay algo después («Los Redondos» → «redondos»). */
  fun tokens(text: String): List<String> = tokensWith(text, ::word)

  private fun tokensWith(text: String, rule: (String) -> String): List<String> {
    val words = fold(text).split(' ').filter { it.isNotEmpty() }
    val body = if (words.size > 1 && words.first() in articles) words.drop(1) else words
    return body.map(rule).filter { it.isNotEmpty() }
  }

  /** La clave fonética de [text], palabra por palabra, separada por espacios. */
  fun key(text: String): String = tokens(text).joinToString(" ")

  /**
   * La clave sin «j»: la «h» inglesa suena como la jota rioplatense («jed» por «head»), y en la clave la «h» es muda.
   * Quitar la jota de los dos lados las vuelve comparables sin romper la regla de la «h» muda.
   */
  fun loose(key: String): String = key.replace("j", "")

  /** Una palabra ya plegada ([fold]), sin espacios. */
  fun word(folded: String): String {
    var w = folded
    // Inglés a la criolla, antes que las reglas del castellano.
    w = w.replace(Regex("ead$"), "ed")
    w = w.replace("th", "t").replace("ph", "f").replace("ck", "k").replace("sh", "ch")
    w = w.replace("ee", "i").replace("ea", "i").replace("oo", "u").replace("w", "u")
    w = w.replace(Regex("(?<=[^aeiou])(?:y|ie|ey)$"), "i").replace(Regex("ay$"), "ei")
    // Castellano rioplatense.
    w = w.replace("ch", "\u0001")
    w = w.replace(Regex("gu(?=[ei])"), "\u0002").replace(Regex("g(?=[ei])"), "j").replace("\u0002", "g")
    w = w.replace(Regex("qu(?=[ei])"), "k").replace("q", "k")
    w = w.replace(Regex("c(?=[ei])"), "s").replace("c", "k").replace("z", "s")
    w = w.replace("ll", "y").replace("v", "b").replace("h", "")
    w = w.replace("\u0001", "ch")
    // Letra doble → simple.
    val out = StringBuilder(w.length)
    for (c in w) if (out.isEmpty() || out.last() != c) out.append(c)
    return out.toString()
  }

  /**
   * Un nombre escrito en inglés dicho por un hispanohablante: la «e» final muda alarga la vocal anterior («fire» →
   * «fair», «arcade» → «arkeid», «massive» → «masib»), «ai/ay» suena «ei» («nails» → «neils»), la «g» suave y la «j»
   * suenan como la «y» rioplatense («prodigy» → «prodiyi»), «ou» es «au». «sh» queda «s»: separa nombres pegados donde
   * la «s» y la «h» son de palabras distintas («Portis-head»).
   */
  fun englishWord(folded: String): String {
    // La «c» dura se marca antes de mover vocales: «arcade» es «arkeid», no «arseid».
    var w = folded.replace(Regex("c(?![eiyh])"), "k")
    w = w.replace(Regex("(?<=[^aeiou])y$"), "i")
    w = w.replace(Regex("i([^aeiou])e$"), "ai$1").replace(Regex("a([^aeiou])e$"), "ei$1")
      .replace(Regex("o([^aeiou])e$"), "ou$1").replace(Regex("u([^aeiou])e$"), "iu$1")
    if (w.length > 3) w = w.replace(Regex("(?<=[^aeiou])e$"), "")
    w = w.replace(Regex("a[iy]"), "ei").replace("ou", "au")
    w = w.replace("dg", "y").replace(Regex("g(?=[eiy])"), "y").replace(Regex("^j"), "y")
    w = w.replace("sh", "s")
    return word(w)
  }

  /** Alemán y nórdico: «eu/äu» es «oi», «sch» es «sh», «tz» es «s», «w» es «v» y la «j» tras consonante es «y». */
  fun foreignWord(folded: String): String {
    var w = folded
    w = w.replace("eu", "oi").replace("sch", "sh").replace("tz", "s").replace("w", "v")
    w = w.replace(Regex("(?<=[^aeiou])j"), "y").replace(Regex("^j(?=[aeiou])"), "y")
    return word(w)
  }

  private val englishLetters = mapOf('a' to "ei", 'b' to "bi", 'c' to "si", 'd' to "di", 'e' to "i", 'f' to "ef",
    'g' to "yi", 'h' to "eich", 'i' to "ai", 'j' to "yei", 'k' to "kei", 'l' to "el", 'm' to "em", 'n' to "en",
    'o' to "ou", 'p' to "pi", 'q' to "kiu", 'r' to "ar", 's' to "es", 't' to "ti", 'u' to "iu", 'v' to "bi",
    'w' to "dabliu", 'x' to "ex", 'y' to "uai", 'z' to "si")
  private val spanishLetters = mapOf('a' to "a", 'b' to "be", 'c' to "se", 'd' to "de", 'e' to "e", 'f' to "efe",
    'g' to "je", 'h' to "ache", 'i' to "i", 'j' to "jota", 'k' to "ka", 'l' to "ele", 'm' to "eme", 'n' to "ene",
    'o' to "o", 'p' to "pe", 'q' to "ku", 'r' to "erre", 's' to "ese", 't' to "te", 'u' to "u", 'v' to "be",
    'w' to "doble be", 'x' to "ekis", 'y' to "ye", 'z' to "seta")
  private val acronymSegments = Regex("[/.]")

  /**
   * Las palabras de [raw] que son siglas: «AC/DC», «R.E.M.», «INXS» (todas mayúsculas, de 2 a 5 letras). Null si
   * ninguna lo es: entonces no hay forma deletreada.
   */
  private fun spelled(raw: String, letters: Map<Char, String>): List<String>? {
    var any = false
    val out = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { token ->
      val segments = token.trim('.', ',', '!', '?').split(acronymSegments).filter { it.isNotEmpty() }
      val letterCount = segments.sumOf { it.length }
      val acronym = segments.isNotEmpty() && segments.all { s -> s.all { it in 'A'..'Z' } } && letterCount in 2..5 &&
        (segments.size > 1 || letterCount <= 4)
      if (!acronym) tokensWith(token, ::word)
      else {
        any = true
        segments.map { s -> word(s.lowercase(Locale.ROOT).map { letters.getValue(it) }.joinToString("").replace(" ", "")) }
      }
    }
    return out.takeIf { any }
  }

  /** Una forma de un nombre: sus palabras ya en clave; [primary] es la lectura castellana de siempre. */
  data class Form(val tokens: List<String>, val primary: Boolean)

  private const val CACHE = 2_048
  private val nameCache = object : LinkedHashMap<String, List<Form>>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Form>>?) = size > CACHE
  }

  /**
   * Las lecturas de un nombre escrito (del catálogo o de Spotify): la castellana, la inglesa, la alemana o nórdica y,
   * si tiene siglas, deletreadas en inglés y en castellano. Sin repetidas; en memoria, nunca en disco.
   */
  fun nameForms(name: String): List<Form> = synchronized(nameCache) { nameCache[name] } ?: run {
    val primary = tokens(name)
    val forms = listOfNotNull(
      Form(primary, true),
      Form(tokensWith(name, ::englishWord), false),
      Form(tokensWith(name, ::foreignWord), false),
      // «Billordo» dicho o escrito con una sola «l» («Bilordo»): la «ll» de un nombre inventado no siempre es «y».
      if ("ll" in fold(name)) Form(tokensWith(name) { word(it.replace("ll", "l")) }, false) else null,
      spelled(name, englishLetters)?.let { Form(it, false) },
      spelled(name, spanishLetters)?.let { Form(it, false) },
    ).filter { it.tokens.isNotEmpty() }.distinctBy { it.tokens }
    synchronized(nameCache) { nameCache[name] = forms }
    forms
  }

  private val leadingDe = setOf("de", "di", "da")

  /**
   * Las lecturas de lo oído (una transcripción en castellano): la de siempre, la «c» dura del inglés («bucet» →
   * «buket») y, si empieza con «de» o «di» seguido de algo, sin él («de pródiyi» por «The Prodigy»).
   */
  fun heardForms(heard: String): List<Form> {
    val primary = tokens(heard)
    val words = fold(heard).split(' ').filter { it.isNotEmpty() }
    val hardC = if (words.any { Regex("c(?!h)").containsMatchIn(it) })
      Form(words.map { word(it.replace(Regex("c(?!h)"), "k")) }.filter(String::isNotEmpty), false) else null
    val withoutDe = if (words.size > 1 && words.first() in leadingDe) Form(words.drop(1).map(::word), false) else null
    return listOfNotNull(Form(primary, true), hardC, withoutDe).filter { it.tokens.isNotEmpty() }.distinctBy { it.tokens }
  }
}

/** Similitud entre lo oído y un nombre, de 0 a 1 (sin bonus de peso ni de popularidad). */
internal object MusicSimilarity {
  /** Jaro-Winkler clásico: prefijo común de hasta 4 letras, factor 0,1. */
  fun jaroWinkler(a: String, b: String): Double {
    if (a == b) return if (a.isEmpty()) 0.0 else 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val window = max(0, max(a.length, b.length) / 2 - 1)
    val aMatched = BooleanArray(a.length)
    val bMatched = BooleanArray(b.length)
    var matches = 0
    for (i in a.indices) {
      val from = max(0, i - window)
      val to = min(b.length - 1, i + window)
      for (j in from..to) {
        if (bMatched[j] || a[i] != b[j]) continue
        aMatched[i] = true; bMatched[j] = true; matches++
        break
      }
    }
    if (matches == 0) return 0.0
    var transpositions = 0
    var k = 0
    for (i in a.indices) {
      if (!aMatched[i]) continue
      while (!bMatched[k]) k++
      if (a[i] != b[k]) transpositions++
      k++
    }
    val m = matches.toDouble()
    val jaro = (m / a.length + m / b.length + (m - transpositions / 2.0) / m) / 3.0
    var prefix = 0
    while (prefix < min(4, min(a.length, b.length)) && a[prefix] == b[prefix]) prefix++
    return jaro + prefix * 0.1 * (1 - jaro)
  }

  /**
   * Jaccard de palabras, tolerante: dos palabras cuentan como la misma con Jaro-Winkler ≥ 0,9 sobre su clave; si las
   * palabras juntas suenan igual («radio jed» y «Radiohead»), es 1.
   */
  fun jaccard(a: List<String>, b: List<String>): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    if (MusicPhonetics.loose(a.joinToString("")) == MusicPhonetics.loose(b.joinToString(""))) return 1.0
    val left = a.distinct()
    val right = b.distinct().toMutableList()
    var matched = 0
    for (word in left) {
      val hit = right.indexOfFirst { jaroWinkler(MusicPhonetics.loose(word), MusicPhonetics.loose(it)) >= 0.9 }
      if (hit >= 0) { matched++; right.removeAt(hit) }
    }
    return matched.toDouble() / (left.size + b.distinct().size - matched)
  }

  private const val VOWELS = "aeiou"
  /** Pares de sonidos que una transcripción confunde a menudo: sonoras y sordas, líquidas, nasales, «y» y «j». */
  private val near = setOf("bp", "dt", "gk", "sz", "yj", "ly", "rl", "mn", "bf", "sk", "iy", "ui")
  private fun near(a: Char, b: Char) = "$a$b" in near || "$b$a" in near

  private fun substitution(a: Char, b: Char): Double = when {
    a == b -> 0.0
    a in VOWELS && b in VOWELS -> 0.5
    near(a, b) -> 0.35
    else -> 1.0
  }

  private fun gap(c: Char): Double = if (c in VOWELS) 0.5 else 1.0

  /**
   * Distancia de edición fonética ponderada (Damerau, con transposición), normalizada a una similitud de 0 a 1:
   * cambiar una vocal por otra, una sorda por su sonora o meter una vocal de más cuesta la mitad o menos que cambiar
   * una consonante por otra cualquiera. Así «sigar» y «sigur» o «arket» y «arkeid» quedan cerca, y «creep» y «cream»,
   * no tanto.
   */
  fun editSimilarity(a: String, b: String): Double {
    if (a == b) return if (a.isEmpty()) 0.0 else 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val d = Array(a.length + 1) { DoubleArray(b.length + 1) }
    for (i in 1..a.length) d[i][0] = d[i - 1][0] + gap(a[i - 1])
    for (j in 1..b.length) d[0][j] = d[0][j - 1] + gap(b[j - 1])
    for (i in 1..a.length) for (j in 1..b.length) {
      var best = minOf(d[i - 1][j] + gap(a[i - 1]), d[i][j - 1] + gap(b[j - 1]), d[i - 1][j - 1] + substitution(a[i - 1], b[j - 1]))
      if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) best = minOf(best, d[i - 2][j - 2] + 0.6)
      d[i][j] = best
    }
    return (1 - d[a.length][b.length] / max(a.length, b.length)).coerceIn(0.0, 1.0)
  }

  /** Similitud de dos formas ya en clave: 0,8 × (mitad Jaro-Winkler, mitad edición ponderada) + 0,2 × Jaccard. */
  private fun forms(a: List<String>, b: List<String>): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val ja = a.joinToString("")
    val jb = b.joinToString("")
    val la = MusicPhonetics.loose(ja)
    val lb = MusicPhonetics.loose(jb)
    val jw = max(jaroWinkler(ja, jb), 0.98 * jaroWinkler(la, lb))
    val ed = max(editSimilarity(ja, jb), 0.98 * editSimilarity(la, lb))
    val combined = 0.8 * (0.5 * jw + 0.5 * ed) + 0.2 * jaccard(a, b)
    // Jaro-Winkler es generoso con nombres cortos («sumo» y «Humo»): ahí una letra distinta pesa más.
    return when {
      ja == jb -> combined
      minOf(ja.length, jb.length) <= 3 -> combined * 0.75
      minOf(ja.length, jb.length) <= SHORT -> combined * 0.85
      else -> combined
    }
  }

  private const val SHORT = 4
  /** Una lectura alternativa (inglesa, deletreada…) nunca vale tanto como la castellana. */
  const val ALTERNATE = 0.98
  /** Lo oído es solo el apellido de un nombre más largo («Bochatón»): parecido, nunca seguro ([MusicThresholds.SILENT]). */
  const val PARTIAL = 0.86

  /**
   * La similitud fonética: la mejor entre las lecturas de lo oído y las del nombre ([MusicPhonetics.heardForms],
   * [MusicPhonetics.nameForms]), las alternativas por [ALTERNATE]. Si lo oído suena igual que las últimas palabras de un
   * nombre más largo (el apellido), a lo sumo [PARTIAL]: una duda, que se pregunta.
   */
  fun score(heard: String, name: String): Double {
    val left = MusicPhonetics.heardForms(heard)
    val right = MusicPhonetics.nameForms(name)
    var best = 0.0
    for (h in left) for (n in right) {
      val factor = if (h.primary && n.primary) 1.0 else ALTERNATE
      best = max(best, forms(h.tokens, n.tokens) * factor)
      if (n.tokens.size > h.tokens.size && h.tokens.isNotEmpty()) {
        val tail = n.tokens.takeLast(h.tokens.size)
        if (tail.joinToString("").length >= 5 && forms(h.tokens, tail) >= MusicThresholds.SILENT) best = max(best, PARTIAL)
      }
    }
    // Un nombre corto que solo coincide por cómo suena, escrito distinto («Creep» y «Crip», «Kin» y «Queen»): una duda.
    if (best >= MusicThresholds.SILENT && !exact(heard, name) &&
      minOf(left.first().tokens.joinToString("").length, right.first().tokens.joinToString("").length) <= SHORT_KEY)
      best = SHORT_CAP
    return best
  }

  /** Hasta este largo de clave, un nombre escrito distinto nunca es seguro ([SHORT_CAP]). */
  const val SHORT_KEY = 5
  const val SHORT_CAP = MusicThresholds.SILENT - 0.02

  /** La similitud de la escritura sola (sin fonética): Jaro-Winkler de lo plegado, sin espacios. Para el diagnóstico. */
  fun textual(heard: String, name: String): Double =
    jaroWinkler(MusicPhonetics.fold(heard).replace(" ", ""), MusicPhonetics.fold(name).replace(" ", ""))

  /** Igual sin pliegue de tildes y mayúsculas: lo que ya coincide exacto nunca se corrige. */
  fun exact(a: String?, b: String?): Boolean =
    a != null && b != null && MusicPhonetics.fold(a).isNotEmpty() && MusicPhonetics.fold(a) == MusicPhonetics.fold(b)
}

/** Los umbrales de 1.54.0: reemplazar en silencio, dudar (preguntar «¿Cuál?») o no tocar. */
internal object MusicThresholds {
  const val SILENT = 0.90
  const val DOUBT = 0.75
  /** Las dos primeras opciones a menos de esto son una duda aunque la primera supere [SILENT]. */
  const val CLOSE = 0.05
  /**
   * 1.57.0: si la mejor no es el nombre exacto, la segunda tiene que quedar más lejos: una vocal cambiada basta para
   * confundir dos nombres reales («Espineta»: «Espinete» o «Luis Alberto Spinetta»).
   */
  const val FUZZY_GAP = 0.10

  enum class Verdict { REPLACE, DOUBT, KEEP }

  fun verdict(score: Double): Verdict = when {
    score >= SILENT -> Verdict.REPLACE
    score >= DOUBT -> Verdict.DOUBT
    else -> Verdict.KEEP
  }
}

/**
 * Los cortes título | artista de un pedido sin tipo con « de » («Muchacha ojos de papel de Spinetta»): uno por cada
 * « de » o « del », del último al primero (los artistas suelen ser cortos). Nunca un lado vacío.
 */
internal object MusicSplits {
  private val boundary = Regex("\\s+(?:de|del)\\s+", RegexOption.IGNORE_CASE)

  data class Cut(val title: String, val artist: String)

  fun cuts(query: String): List<Cut> = boundary.findAll(query).map { m ->
    Cut(query.substring(0, m.range.first).trim(), query.substring(m.range.last + 1).trim())
  }.filter { it.title.isNotEmpty() && it.artist.isNotEmpty() }.toList().reversed()

  /**
   * A lo sumo [limit] cortes: primero los que tienen como artista a alguien del catálogo personal (score ≥
   * [MusicThresholds.DOUBT]), después el resto, en el orden de [cuts].
   */
  fun prioritized(query: String, artists: List<String>, limit: Int = 3): List<Cut> {
    val all = cuts(query)
    fun known(cut: Cut) = artists.any { MusicSimilarity.score(cut.artist, it) >= MusicThresholds.DOUBT }
    return (all.filter(::known) + all.filterNot(::known)).take(limit)
  }
}

/** De dónde salió una opción: la búsqueda habitual, el catálogo personal, un alias o la recuperación (1.57.0). */
internal enum class MusicOrigin { SEARCH, CATALOG, ALIAS, RECOVERY, REHEARD }

/**
 * Un resultado de Spotify puntuado contra lo oído. [similarity] es cuánto se parece el nombre (fonética y escritura) y es
 * lo único que miran los umbrales; [score] ordena: la similitud más un desempate acotado por popularidad y peso personal
 * ([MusicChoicePolicy.TIE_BREAK]), que nunca hace sonar en silencio algo que apenas se parece a lo pedido. Desde 1.57.0
 * guarda por separado la similitud de la escritura ([textual]), el peso personal ([personal], 0..1) y la popularidad
 * ([popularity], 0..1; Spotify dejó de mandarla en febrero de 2026 y entonces es 0).
 */
internal data class MusicCandidate(
  val link: SpotifyLink,
  val score: Double,
  val exact: Boolean,
  val similarity: Double = score,
  val textual: Double = similarity,
  val personal: Double = 0.0,
  val popularity: Double = 0.0,
  val origin: MusicOrigin = MusicOrigin.SEARCH,
) {
  /**
   * Dos copias del mismo tema del mismo artista (una remasterización, la misma grabación en otro disco) son una sola
   * opción; una versión distinta («en vivo», «acústico», un remix) es otra opción ([MusicNames.version]).
   */
  val key: String get() = MusicPhonetics.key(MusicNames.base(link.title.orEmpty())) + "|" +
    MusicPhonetics.key(link.artist.orEmpty()) + "|" + MusicNames.version(link.title.orEmpty()) + "|" +
    link.uri.split(':').getOrNull(1).orEmpty()
}

internal object MusicNames {
  private val suffix = Regex("\\s+-\\s+(.*)$")
  private val bracket = Regex("\\s*[(\\[]([^)\\]]*)[)\\]]")
  /** Lo que no cambia la grabación: remasterizaciones, años, ediciones de lujo, la versión del disco o del single. */
  private val neutral = Regex("^(?:\\d{4}\\s*)?(?:remaster(?:ed|izado|izada)?|deluxe|bonus track|single version|album version|" +
    "radio edit|edit|mono|stereo|version original|original mix|\\d{4})(?:\\s*\\d{4})?(?:\\s*(?:version|edition|remaster))?$")

  /** El nombre sin « - Remastered 2011» ni lo que va entre paréntesis o corchetes. */
  fun base(name: String): String = name.replace(suffix, "").replace(bracket, "").trim().ifEmpty { name }

  /**
   * La versión de un tema que cambia lo que suena («live», «acoustic», «remix»…), plegada; "" si es la grabación de
   * siempre (sin calificador, o uno neutro como «Remastered 2011»).
   */
  fun version(name: String): String {
    val qualifiers = (suffix.findAll(name).map { it.groupValues[1] } + bracket.findAll(name).map { it.groupValues[1] })
      .map(MusicPhonetics::fold).filter { it.isNotEmpty() && !neutral.matches(it) }.toList()
    return qualifiers.joinToString(" ")
  }

  /** La mejor similitud de [heard] con el nombre entero o con su base. */
  fun titleScore(heard: String, name: String): Double =
    max(MusicSimilarity.score(heard, name), MusicSimilarity.score(heard, base(name)))

  /**
   * [heard] nombra exactamente este tema: el nombre entero, o su base cuando el calificador no cambia la grabación.
   * «Creep» es exacto para «Creep - Remastered 2009» pero no para «Creep (Acoustic)».
   */
  fun exactTitle(heard: String, name: String): Boolean =
    MusicSimilarity.exact(name, heard) || (version(name).isEmpty() && MusicSimilarity.exact(base(name), heard))
}

/**
 * Qué hacer con los resultados puntuados (1.57.0): reproducir, preguntar «¿Cuál?» (con una sola opción, «¿Es esto?») o
 * no decidir (no se encontró nada que se parezca lo suficiente). Nunca reproduce algo que solo se parece en parte.
 */
internal object MusicChoicePolicy {
  /** Lo más que la popularidad y el peso personal pueden mover el orden: solo desempatan opciones casi iguales. */
  const val TIE_BREAK = 0.03

  sealed interface Decision {
    data class Play(val candidate: MusicCandidate) : Decision
    data class Ask(val options: List<MusicCandidate>) : Decision
    data object Undecided : Decision
  }

  /** El orden: primero los exactos, después la similitud con el desempate acotado; una opción por tema y versión. */
  fun rank(candidates: List<MusicCandidate>): List<MusicCandidate> =
    candidates.sortedWith(compareByDescending<MusicCandidate> { it.exact }.thenByDescending { it.score })
      .distinctBy { it.link.uri }.distinctBy { it.key }

  /**
   * Reproduce la mejor si su nombre se parece ≥ [MusicThresholds.SILENT] y la segunda no está a menos de
   * [MusicThresholds.FUZZY_GAP] de similitud ([MusicThresholds.CLOSE] si la mejor es exacta); un nombre exacto que es el único exacto también. Entre
   * [MusicThresholds.DOUBT] y [MusicThresholds.SILENT], o con dos casi iguales, pregunta con 1 a 3 opciones. Por debajo
   * de [MusicThresholds.DOUBT], no decide. Los umbrales miran [MusicCandidate.similarity], nunca la popularidad.
   */
  fun decide(candidates: List<MusicCandidate>): Decision {
    val ranked = rank(candidates)
    val best = ranked.firstOrNull() ?: return Decision.Undecided
    if (best.similarity < MusicThresholds.DOUBT) return Decision.Undecided
    val second = ranked.getOrNull(1)?.takeIf { it.similarity >= MusicThresholds.DOUBT }
    if (best.exact && second?.exact != true) return Decision.Play(best)
    val close = second != null && best.similarity - second.similarity <
      (if (best.exact) MusicThresholds.CLOSE else MusicThresholds.FUZZY_GAP)
    if (best.similarity >= MusicThresholds.SILENT && !close) return Decision.Play(best)
    return Decision.Ask(options(ranked).ifEmpty { listOf(best) })
  }

  /** Hasta 3 opciones para «¿Cuál?», de las que se parecen al menos un poco a lo pedido. */
  fun options(candidates: List<MusicCandidate>): List<MusicCandidate> =
    rank(candidates).filter { it.similarity >= MusicThresholds.DOUBT - 0.15 }.take(3)
}

/**
 * Cómo se puntúa una opción (1.57.0), igual para la búsqueda en Spotify, el catálogo personal y la recuperación: la
 * similitud del nombre decide; la popularidad y el peso personal solo desempatan ([MusicChoicePolicy.TIE_BREAK]).
 */
internal object MusicScoring {
  fun candidate(link: SpotifyLink, similarity: Double, textual: Double, exact: Boolean, personal: Double = 0.0,
    popularity: Double = 0.0, origin: MusicOrigin = MusicOrigin.SEARCH) = MusicCandidate(link,
    similarity + MusicChoicePolicy.TIE_BREAK * (2 * personal.coerceIn(0.0, 1.0) + popularity.coerceIn(0.0, 1.0)) / 3,
    exact, similarity, textual, personal, popularity, origin)

  /** Un nombre solo (artista, álbum o playlist sin artista pedido). */
  fun named(heard: String, link: SpotifyLink, personal: Double = 0.0, popularity: Double = 0.0,
    origin: MusicOrigin = MusicOrigin.SEARCH): MusicCandidate {
    val name = link.title.orEmpty()
    return candidate(link, MusicNames.titleScore(heard, name), MusicSimilarity.textual(heard, name),
      MusicNames.exactTitle(heard, name), personal, popularity, origin)
  }

  /**
   * Título y artista pedidos juntos: 0,65 × título + 0,35 × artista, pero solo si los dos se parecen ≥
   * [MusicThresholds.SILENT]; si no, a lo sumo la peor de las dos más 0,1 y siempre una duda. Un título exacto con un
   * artista que apenas se parece, o al revés, nunca suena en silencio.
   */
  fun pair(titleSimilarity: Double, artistSimilarity: Double): Double {
    val weighted = 0.65 * titleSimilarity + 0.35 * artistSimilarity
    return if (titleSimilarity >= MusicThresholds.SILENT && artistSimilarity >= MusicThresholds.SILENT) weighted
      else minOf(weighted, minOf(titleSimilarity, artistSimilarity) + 0.1, MusicThresholds.SILENT - 0.01)
  }

  /** La mejor similitud de [heard] con alguno de [artists]. */
  fun artistSimilarity(heard: String, artists: List<String>): Double = artists.maxOfOrNull { MusicSimilarity.score(heard, it) } ?: 0.0

  /** Un tema (o un álbum) con su artista; [artist] null: solo el título. */
  fun titled(title: String, artist: String?, link: SpotifyLink, artists: List<String>, personal: Double = 0.0,
    popularity: Double = 0.0, origin: MusicOrigin = MusicOrigin.SEARCH): MusicCandidate {
    val name = link.title.orEmpty()
    if (artist == null) return named(title, link, personal, popularity, origin)
    val t = MusicNames.titleScore(title, name)
    val a = artistSimilarity(artist, artists)
    val exact = MusicNames.exactTitle(title, name) && artists.any { MusicSimilarity.exact(it, artist) }
    return candidate(link, pair(t, a), MusicSimilarity.textual("$title $artist", "$name ${artists.firstOrNull().orEmpty()}"),
      exact, personal, popularity, origin)
  }

  /** Un pedido sin tipo que resultó ser un tema: el título solo, o título y artista dichos juntos. */
  fun loose(query: String, link: SpotifyLink, artists: List<String>, personal: Double = 0.0, popularity: Double = 0.0,
    origin: MusicOrigin = MusicOrigin.SEARCH): MusicCandidate {
    val name = link.title.orEmpty()
    val similarity = max(MusicNames.titleScore(query, name),
      MusicSimilarity.score(query, MusicNames.base(name) + " " + artists.firstOrNull().orEmpty()))
    return candidate(link, similarity, MusicSimilarity.textual(query, name), MusicNames.exactTitle(query, name),
      personal, popularity, origin)
  }
}
