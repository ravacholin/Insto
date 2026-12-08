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
 */
internal object MusicPhonetics {
  private val marks = Regex("\\p{M}+")
  private val nonWord = Regex("[^a-z0-9]+")
  private val articles = setOf("el", "la", "los", "las", "the")

  /** Minúsculas, sin tildes ni signos; «&» es «y». Las palabras quedan separadas por un espacio. */
  fun fold(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(marks, "").replace("&", " y ").replace(nonWord, " ").trim()

  /** Las claves de cada palabra, sin el artículo inicial cuando hay algo después («Los Redondos» → «redondos»). */
  fun tokens(text: String): List<String> {
    val words = fold(text).split(' ').filter { it.isNotEmpty() }
    val body = if (words.size > 1 && words.first() in articles) words.drop(1) else words
    return body.map(::word).filter { it.isNotEmpty() }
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

  /** 0,8 × Jaro-Winkler sobre la clave (la mejor entre la clave y la clave sin jota) + 0,2 × Jaccard de palabras. */
  fun score(heard: String, name: String): Double {
    val a = MusicPhonetics.tokens(heard)
    val b = MusicPhonetics.tokens(name)
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val ja = a.joinToString("")
    val jb = b.joinToString("")
    val jw = max(jaroWinkler(ja, jb), 0.98 * jaroWinkler(MusicPhonetics.loose(ja), MusicPhonetics.loose(jb)))
    val combined = 0.8 * jw + 0.2 * jaccard(a, b)
    // Jaro-Winkler es generoso con nombres cortos («sumo» y «Humo»): ahí una letra distinta pesa más.
    return if (ja != jb && minOf(ja.length, jb.length) <= SHORT) combined * 0.85 else combined
  }

  private const val SHORT = 4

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

/**
 * Un resultado de Spotify puntuado contra lo oído. [score] ordena (parecido + popularidad + peso en el catálogo);
 * [similarity] es solo cuánto se parece el nombre, y es lo que deciden los umbrales: la popularidad nunca hace sonar
 * en silencio algo que apenas se parece a lo pedido.
 */
internal data class MusicCandidate(val link: SpotifyLink, val score: Double, val exact: Boolean, val similarity: Double = score) {
  /** Dos versiones del mismo tema del mismo artista (remaster, en vivo) son una sola opción. */
  val key: String get() = MusicPhonetics.key(MusicNames.base(link.title.orEmpty())) + "|" + MusicPhonetics.key(link.artist.orEmpty())
}

internal object MusicNames {
  private val suffix = Regex("\\s+-\\s+.*$")
  private val bracket = Regex("\\s*[(\\[][^)\\]]*[)\\]]")

  /** El nombre sin « - Remastered 2011» ni lo que va entre paréntesis o corchetes. */
  fun base(name: String): String = name.replace(suffix, "").replace(bracket, "").trim().ifEmpty { name }

  /** La mejor similitud de [heard] con el nombre entero o con su base. */
  fun titleScore(heard: String, name: String): Double =
    max(MusicSimilarity.score(heard, name), MusicSimilarity.score(heard, base(name)))
}

/** Qué hacer con los resultados puntuados: reproducir, preguntar «¿Cuál?» o no decidir (comportamiento de antes). */
internal object MusicChoicePolicy {
  sealed interface Decision {
    data class Play(val candidate: MusicCandidate) : Decision
    data class Ask(val options: List<MusicCandidate>) : Decision
    data object Undecided : Decision
  }

  fun rank(candidates: List<MusicCandidate>): List<MusicCandidate> =
    candidates.sortedByDescending { it.score }.distinctBy { it.key }

  /**
   * Reproduce la mejor si su nombre se parece ≥ [MusicThresholds.SILENT] y la segunda no está a menos de
   * [MusicThresholds.CLOSE]; entre [MusicThresholds.DOUBT] y [MusicThresholds.SILENT], o con dos casi iguales, pregunta
   * con 2 o 3 opciones. Un nombre exacto que es el único exacto nunca es una duda. Con una sola opción, no hay nada que
   * elegir. Los umbrales miran [MusicCandidate.similarity], no la popularidad.
   */
  fun decide(candidates: List<MusicCandidate>): Decision {
    val ranked = rank(candidates)
    val best = ranked.firstOrNull() ?: return Decision.Undecided
    if (best.similarity < MusicThresholds.DOUBT) return Decision.Undecided
    val second = ranked.getOrNull(1)?.takeIf { it.similarity >= MusicThresholds.DOUBT }
    if (best.exact && second?.exact != true) return Decision.Play(best)
    val close = second != null && best.score - second.score < MusicThresholds.CLOSE
    if (best.similarity >= MusicThresholds.SILENT && !close) return Decision.Play(best)
    val options = options(ranked)
    return if (options.size < 2) Decision.Play(best) else Decision.Ask(options)
  }

  /** Hasta 3 opciones para «¿Cuál?», de las que se parecen al menos un poco a lo pedido. */
  fun options(candidates: List<MusicCandidate>): List<MusicCandidate> =
    rank(candidates).filter { it.similarity >= MusicThresholds.DOUBT - 0.15 }.take(3)
}
