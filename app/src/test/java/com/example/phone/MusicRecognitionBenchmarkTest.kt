package com.example.phone

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Banco sintético de reconocimiento musical (1.57.0): los casos de `music-recognition-cases.json` (lo que Whisper
 * transcribió contra resultados plausibles de Spotify) con el motor de 1.56.0 copiado acá ([Legacy]) y con el actual.
 * Mide aciertos al primer intento, reproducciones equivocadas, preguntas y «no encontrado». Es texto: no dice nada de
 * cómo suena una grabación real (eso es `scripts/voice/compare-whisper.py --music`). Deja el informe en
 * `app/build/reports/music-benchmark.json`.
 */
class MusicRecognitionBenchmarkTest {
  private data class Case(val id: String, val heard: String, val artist: String?, val kind: MusicKind, val expected: String?,
    val results: List<String>, val catalog: List<String>, val acceptAsk: Boolean, val tags: List<String>)

  private enum class Outcome { CORRECT, ASK_OK, WRONG, ASK_BAD, NONE_OK, MISSED }

  private fun cases(): List<Case> {
    val text = checkNotNull(javaClass.classLoader?.getResource("music-recognition-cases.json")) { "corpus" }.readText()
    val rows = JSONObject(text).getJSONArray("cases")
    fun JSONArray?.strings() = if (this == null) emptyList() else (0 until length()).map(::getString)
    return (0 until rows.length()).map { i ->
      val o = rows.getJSONObject(i)
      Case(o.getString("id"), o.getString("heard"), o.optString("artist").takeIf { it.isNotBlank() },
        MusicKind.valueOf(o.getString("kind")), o.optString("expected").takeIf { !o.isNull("expected") && it.isNotBlank() },
        o.getJSONArray("results").strings(), o.optJSONArray("catalog").strings(), o.optBoolean("acceptAsk"), o.optJSONArray("tags").strings())
    }
  }

  private fun link(result: String, kind: MusicKind, index: Int, origin: String = "r"): Pair<SpotifyLink, List<String>> {
    val parts = result.split('|')
    val type = when {
      parts.size > 1 && kind == MusicKind.ALBUM -> "album"
      parts.size > 1 -> "track"
      kind == MusicKind.PLAYLIST -> "playlist"
      else -> "artist"
    }
    return SpotifyLink("spotify:$type:$origin$index${parts[0].filter(Char::isLetterOrDigit)}", parts[0], parts.getOrNull(1)) to
      listOfNotNull(parts.getOrNull(1))
  }

  private fun label(link: SpotifyLink) = listOfNotNull(link.title, link.artist).joinToString("|")

  /** El motor de hoy: la búsqueda puntuada y, si no convence, el catálogo personal como recuperación local. */
  private fun current(c: Case, withCatalog: Boolean): MusicChoicePolicy.Decision {
    fun score(result: String, index: Int, origin: MusicOrigin, personal: Double): MusicCandidate {
      val (l, artists) = link(result, c.kind, index, origin.name)
      return when {
        artists.isEmpty() -> MusicScoring.named(c.heard, l, personal, origin = origin)
        c.kind == MusicKind.AUTO -> MusicScoring.loose(c.heard, l, artists, personal, origin = origin)
        else -> MusicScoring.titled(c.heard, c.artist, l, artists, personal, origin = origin)
      }
    }
    val searched = c.results.mapIndexed { i, r -> score(r, i, MusicOrigin.SEARCH, 0.0) }
    if (!withCatalog) return MusicChoicePolicy.decide(searched)
    // El catálogo es local (no cuesta red): sus opciones parecidas entran siempre junto a las de la búsqueda.
    val local = c.catalog.mapIndexed { i, r -> score(r, i, MusicOrigin.CATALOG, 1.0) }.filter { it.similarity >= MusicThresholds.DOUBT }
    return MusicChoicePolicy.decide(searched + local)
  }

  /** El motor de 1.56.0, copiado: la similitud de entonces, la política de entonces y el «comportamiento anterior». */
  private object Legacy {
    fun score(heard: String, name: String): Double {
      val a = MusicPhonetics.tokens(heard)
      val b = MusicPhonetics.tokens(name)
      if (a.isEmpty() || b.isEmpty()) return 0.0
      val ja = a.joinToString("")
      val jb = b.joinToString("")
      val jw = maxOf(MusicSimilarity.jaroWinkler(ja, jb), 0.98 * MusicSimilarity.jaroWinkler(MusicPhonetics.loose(ja), MusicPhonetics.loose(jb)))
      val combined = 0.8 * jw + 0.2 * MusicSimilarity.jaccard(a, b)
      return if (ja != jb && minOf(ja.length, jb.length) <= 4) combined * 0.85 else combined
    }

    fun base(name: String) = name.replace(Regex("\\s+-\\s+.*$"), "").replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").trim().ifEmpty { name }
    fun title(heard: String, name: String) = maxOf(score(heard, name), score(heard, base(name)))

    data class Cand(val link: SpotifyLink, val score: Double, val exact: Boolean) {
      val key get() = MusicPhonetics.key(base(link.title.orEmpty())) + "|" + MusicPhonetics.key(link.artist.orEmpty())
    }

    fun decide(found: List<Cand>, fallback: SpotifyLink?): SpotifyLink? {
      val ranked = found.sortedByDescending { it.score }.distinctBy { it.key }
      val best = ranked.firstOrNull()
      if (best == null || best.score < 0.75) {
        val options = ranked.filter { it.score >= 0.6 }.take(3)
        return if (options.size >= 2) null else fallback
      }
      val second = ranked.getOrNull(1)?.takeIf { it.score >= 0.75 }
      if (best.exact && second?.exact != true) return best.link
      val close = second != null && best.score - second.score < 0.05
      if (best.score >= 0.9 && !close) return best.link
      return if (ranked.filter { it.score >= 0.6 }.take(3).size < 2) best.link else null
    }
  }

  /** null: preguntó (el motor viejo, con dos o más opciones) o no encontró nada. */
  private fun legacy(c: Case): Pair<SpotifyLink?, Boolean> {
    val links = c.results.mapIndexed { i, r -> link(r, c.kind, i) }
    fun exactTitle(name: String) = MusicSimilarity.exact(Legacy.base(name), c.heard) || MusicSimilarity.exact(name, c.heard)
    val cands = links.mapNotNull { (l, artists) ->
      val name = l.title.orEmpty()
      when {
        c.kind == MusicKind.ALBUM || c.kind == MusicKind.PLAYLIST -> null
        artists.isEmpty() -> Legacy.Cand(l, Legacy.score(c.heard, name), MusicSimilarity.exact(name, c.heard))
        c.artist != null -> {
          val byArtist = artists.maxOf { Legacy.score(c.artist, it) }.takeIf { it >= 0.8 } ?: return@mapNotNull null
          Legacy.Cand(l, 0.65 * Legacy.title(c.heard, name) + 0.35 * byArtist, exactTitle(name) && artists.any { MusicSimilarity.exact(it, c.artist) })
        }
        c.kind == MusicKind.AUTO -> Legacy.Cand(l, maxOf(Legacy.title(c.heard, name), Legacy.score(c.heard, Legacy.base(name) + " " + artists.first())),
          MusicSimilarity.exact(name, c.heard))
        else -> Legacy.Cand(l, Legacy.title(c.heard, name), exactTitle(name))
      }
    }
    val fallback = when (c.kind) {
      MusicKind.ARTIST -> null
      MusicKind.ALBUM -> links.firstOrNull { (_, artists) -> c.artist == null || artists.any { Legacy.score(c.artist, it) >= 0.8 } }?.first
      MusicKind.PLAYLIST -> links.firstOrNull { MusicSimilarity.exact(it.first.title, c.heard) }?.first
        ?: links.map { it.first to Legacy.score(c.heard, it.first.title.orEmpty()) }.filter { it.second >= 0.9 }.maxByOrNull { it.second }?.first
        ?: links.firstOrNull { PlaybackMatcher.fold(it.first.title.orEmpty()).contains(PlaybackMatcher.fold(c.heard)) }?.first
        ?: links.firstOrNull()?.first
      MusicKind.AUTO -> links.firstOrNull { (l, a) -> a.isEmpty() && MusicSimilarity.exact(l.title, c.heard) }?.first ?: links.firstOrNull { it.second.isNotEmpty() }?.first
      MusicKind.TRACK -> if (c.artist == null) links.firstOrNull()?.first else null
    }
    val asked = cands.sortedByDescending { it.score }.distinctBy { it.key }.let { r ->
      val best = r.firstOrNull()
      best != null && Legacy.decide(cands, fallback) == null && r.filter { it.score >= 0.6 }.size >= 2
    }
    return (if (c.kind == MusicKind.ALBUM || c.kind == MusicKind.PLAYLIST) fallback else Legacy.decide(cands, fallback)) to asked
  }

  private fun classify(c: Case, played: SpotifyLink?, asked: List<SpotifyLink>?): Outcome = when {
    played != null -> if (c.expected != null && label(played) == c.expected) Outcome.CORRECT else Outcome.WRONG
    asked != null -> when {
      c.expected == null -> Outcome.NONE_OK
      asked.any { label(it) == c.expected } -> Outcome.ASK_OK
      else -> Outcome.ASK_BAD
    }
    c.expected == null -> Outcome.NONE_OK
    else -> Outcome.MISSED
  }

  private fun outcome(c: Case, decision: MusicChoicePolicy.Decision): Outcome = when (decision) {
    is MusicChoicePolicy.Decision.Play -> classify(c, decision.candidate.link, null)
    is MusicChoicePolicy.Decision.Ask -> classify(c, null, decision.options.map { it.link })
    MusicChoicePolicy.Decision.Undecided -> classify(c, null, null)
  }

  @Test fun theCurrentEngineRecognizesMoreAndNeverPlaysTheWrongThing() {
    val all = cases()
    assertTrue("al menos 50 casos", all.size >= 50)
    val engines = linkedMapOf<String, (Case) -> Outcome>(
      "1.56.0" to { c ->
        val (played, asked) = legacy(c)
        classify(c, played, if (asked) c.results.map { link(it, c.kind, c.results.indexOf(it)).first } else null)
      },
      "fonetica" to { c -> outcome(c, current(c, withCatalog = false)) },
      "fonetica+catalogo" to { c -> outcome(c, current(c, withCatalog = true)) },
    )
    val report = JSONObject()
    val summary = linkedMapOf<String, Map<Outcome, Int>>()
    for ((name, engine) in engines) {
      val rows = all.map { it to engine(it) }
      val counts = Outcome.entries.associateWith { o -> rows.count { it.second == o } }
      summary[name] = counts
      report.put(name, JSONObject().put("counts", JSONObject(counts.mapKeys { it.key.name.lowercase() }))
        .put("first_attempt_accuracy", counts.getValue(Outcome.CORRECT).toDouble() / all.count { it.expected != null })
        .put("wrong_play_rate", counts.getValue(Outcome.WRONG).toDouble() / all.size)
        .put("ask_rate", (counts.getValue(Outcome.ASK_OK) + counts.getValue(Outcome.ASK_BAD) +
          rows.count { (c, o) -> o == Outcome.NONE_OK && c.expected == null }).toDouble() / all.size)
        .put("cases", JSONObject(rows.associate { (c, o) -> c.id to o.name.lowercase() })))
      println("$name: " + counts.entries.joinToString(", ") { "${it.key.name.lowercase()}=${it.value}" })
    }
    runCatching {
      File("build/reports").mkdirs()
      File("build/reports/music-benchmark.json").writeText(report.toString(2))
    }
    val now = summary.getValue("fonetica+catalogo")
    val before = summary.getValue("1.56.0")
    // Lo que no se negocia: nunca suena algo equivocado en silencio.
    assertEquals("reproducciones equivocadas: " + report.getJSONObject("fonetica+catalogo").getJSONObject("cases"),
      0, now.getValue(Outcome.WRONG))
    assertTrue("más aciertos que 1.56.0", now.getValue(Outcome.CORRECT) > before.getValue(Outcome.CORRECT))
    assertTrue("menos reproducciones equivocadas que 1.56.0", now.getValue(Outcome.WRONG) < before.getValue(Outcome.WRONG))
    assertTrue("pocas preguntas sin la opción correcta", now.getValue(Outcome.ASK_BAD) <= 2)
  }
}
