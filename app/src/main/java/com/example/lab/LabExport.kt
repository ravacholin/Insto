package com.example.lab

import com.example.phone.PhoneCommandCodec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Insto Lab's export (docs/LAB.md, «Formato»): a JSON array in the shape of `gemini-es-corpus.json` — `group`, `text`,
 * `expected` (commands through [PhoneCommandCodec]) — plus an optional `lab` object with the rest: what was observed,
 * the simulated clock, the scripted provider answers and the version. `app/src/test/resources/lab-cases.json` reads it
 * as it is: adding a case is pasting an entry. Pure; anonymizing is optional and happens before the preview.
 */
object LabExport {
  /** The version of the `lab` object; a reader ignores an entry of a newer one instead of misreading it. */
  const val VERSION = 1

  /** The corpus' groups: a decision maps to the group `GeminiCorpusTest` already understands. */
  fun group(decision: LabDecision): String = when (decision) {
    LabDecision.LOCAL, LabDecision.CONFIRMATION, LabDecision.QUERY -> "local"
    LabDecision.INSTINCT, LabDecision.CHATGPT, LabDecision.DESTINATION -> "query"
    LabDecision.REJECTED, LabDecision.CLARIFICATION, LabDecision.FAILURE -> "negative"
  }

  fun entry(case: LabCase, anonymize: Boolean): JSONObject? {
    val text = case.replayText ?: return null
    val names = if (anonymize) Anonymizer.collect(case) else Anonymizer.Names()
    fun clean(s: String) = if (anonymize) Anonymizer.text(s, names) else s
    fun commands(outcome: LabOutcome) = JSONArray(outcome.commands.map {
      PhoneCommandCodec.encode(it).let { o -> if (anonymize) Anonymizer.json(o, names) as JSONObject else o }
    })
    val decision = case.expected?.decision ?: case.observed?.decision ?: LabDecision.REJECTED
    return JSONObject().apply {
      put("group", group(decision))
      put("text", clean(text))
      case.expected?.let { put("expected", commands(it)) }
      put("lab", JSONObject().apply {
        put("version", VERSION)
        put("id", case.id)
        put("insto", case.version)
        put("kind", case.kind.name)
        put("origin", case.origin.name)
        case.expected?.let { put("decision", it.decision.name) }
        case.observed?.let { put("observed", JSONObject().put("decision", it.decision.name).put("commands", commands(it))) }
        case.observedResult?.let { put("observedResult", clean(it)) }
        if (case.text != null && case.correctedText != null && case.text != case.correctedText) put("heard", clean(case.text))
        put("now", case.simulatedNow ?: LabSimulator.DEFAULT_NOW)
        case.script?.let { script ->
          put("providers", LabCodec.script(script).apply {
            optJSONArray("extraction")?.let { a -> put("extraction", if (anonymize) Anonymizer.json(a, names) else a) }
          })
        }
        if (case.reasons.isNotEmpty()) put("reasons", JSONArray(case.reasons.map(::clean)))
        put("status", case.status.name)
        case.runs.lastOrNull()?.let { put("lastRun", JSONObject().put("insto", it.version).put("matched", it.matched ?: JSONObject.NULL)) }
      })
    }
  }

  fun export(cases: List<LabCase>, anonymize: Boolean): String =
    JSONArray(cases.mapNotNull { entry(it, anonymize) }).toString(2)

  /** An imported entry, or why it was skipped. Damaged or newer entries never stop the others. */
  sealed interface Imported {
    data class Case(val case: LabCase) : Imported
    data class Skipped(val index: Int, val reason: String) : Imported
  }

  /**
   * Reads an export (or the corpus itself) back into cases. An entry without `lab` is a plain corpus line: its group
   * gives the decision. [newId] and [now] stamp entries that carry none.
   */
  fun import(text: String, version: String, now: Long, newId: () -> String): List<Imported> {
    val array = runCatching { JSONArray(text) }.getOrElse { return listOf(Imported.Skipped(0, "no es una lista JSON")) }
    return (0 until array.length()).map { index ->
      runCatching {
        val o = array.getJSONObject(index)
        val lab = o.optJSONObject("lab")
        if (lab != null && lab.optInt("version", VERSION) > VERSION) return@runCatching Imported.Skipped(index, "versión más nueva del formato")
        val commands = o.optJSONArray("expected")?.let { a -> (0 until a.length()).map { PhoneCommandCodec.decode(a.getJSONObject(it)) } }
        val decision = lab?.optString("decision")?.takeIf { it.isNotBlank() }?.let(LabDecision::valueOf) ?: when (o.getString("group")) {
          "local", "paraphrase" -> LabDecision.LOCAL
          "query" -> LabDecision.INSTINCT
          "negative" -> LabDecision.REJECTED
          else -> return@runCatching Imported.Skipped(index, "grupo «${o.optString("group")}» sin decisión")
        }
        val expected = LabOutcome(decision, commands.orEmpty())
        Imported.Case(LabCase(
          id = lab?.optString("id")?.takeIf { it.isNotBlank() } ?: newId(),
          createdAt = now,
          version = lab?.optString("insto")?.takeIf { it.isNotBlank() } ?: version,
          kind = lab?.optString("kind")?.let { k -> LabKind.entries.firstOrNull { it.name == k } } ?: LabKind.PROTECT,
          origin = lab?.optString("origin")?.let { k -> LabOrigin.entries.firstOrNull { it.name == k } } ?: LabOrigin.TEXT,
          text = o.getString("text").take(LabCodec.MAX_TEXT),
          expected = expected,
          observed = lab?.optJSONObject("observed")?.let(LabCodec::outcome),
          observedResult = lab?.optString("observedResult")?.takeIf { it.isNotBlank() },
          simulatedNow = lab?.optLong("now", -1)?.takeIf { it >= 0 },
          script = lab?.optJSONObject("providers")?.let(LabCodec::script) ?: o.optString("choice").takeIf { it.isNotBlank() }
            ?.let { LabProviderScript(choice = it, extraction = commands) },
        ))
      }.getOrElse { Imported.Skipped(index, "entrada dañada: " + it.message.orEmpty().take(80)) }
    }
  }
}

/**
 * Optional anonymization before sharing: contacts, numbers and places become placeholders, in the commands and in the
 * text alike (the same name gets the same placeholder), so a case stays reproducible without the person's data.
 */
object Anonymizer {
  data class Names(val map: Map<String, String> = emptyMap())

  /** Fields of the codec that carry a contact, a number or a place. */
  private val contactKeys = setOf("contact", "recipient", "to", "target", "name_contact", "argument")
  private val placeKeys = setOf("destination", "address", "place", "location", "origin", "alias")
  /** A phone-like number (8 digits or more); a date («2026-11-18») or an hour never is. */
  private val digits = Regex("(?<![\\d-])\\+?\\d(?:[ -]?\\d){7,}(?![\\d-])")
  private val date = Regex("\\d{4}-\\d{2}-\\d{2}")

  fun collect(case: LabCase): Names {
    val found = LinkedHashMap<String, String>()
    fun visit(value: Any?, key: String?) {
      when (value) {
        is JSONObject -> value.keys().forEach { visit(value.opt(it), it) }
        is JSONArray -> (0 until value.length()).forEach { visit(value.opt(it), key) }
        is String -> if (value.isNotBlank() && !digits.matches(value) && value.length <= 60) when (key) {
          in contactKeys -> found.getOrPut(value) { "Contacto ${found.values.count { it.startsWith("Contacto") } + 1}" }
          in placeKeys -> found.getOrPut(value) { "Lugar ${found.values.count { it.startsWith("Lugar") } + 1}" }
        }
      }
    }
    (listOfNotNull(case.expected, case.observed).flatMap { it.commands } + case.script?.extraction.orEmpty())
      .forEach { runCatching { visit(PhoneCommandCodec.encode(it), null) } }
    return Names(found)
  }

  fun text(value: String, names: Names): String {
    var out = if (date.containsMatchIn(value)) value else digits.replace(value, "1100000000")
    names.map.entries.sortedByDescending { it.key.length }.forEach { (real, placeholder) ->
      out = out.replace(real, placeholder, ignoreCase = true)
    }
    return out
  }

  fun json(value: Any, names: Names): Any = when (value) {
    is JSONObject -> JSONObject().also { copy -> value.keys().forEach { k -> copy.put(k, json(value.get(k), names)) } }
    is JSONArray -> JSONArray().also { copy -> (0 until value.length()).forEach { copy.put(json(value.get(it), names)) } }
    is String -> text(value, names)
    else -> value
  }
}
