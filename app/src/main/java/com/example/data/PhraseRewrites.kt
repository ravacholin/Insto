package com.example.data

import android.content.Context
import com.example.phone.PhoneCommandParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Replacements taught from «Lo que no entendí» (or added by hand): when the person says [Rule.from], Insto takes it as
 * if they had said [Rule.to], word for word, and routes that text as any other request. Nothing is looked up when
 * teaching: [Rule.to] is the person's own text, checked only when it is used, by the same path as any request. The whole
 * phrase only (accents, capitals and punctuation aside); one step, never a chain. Pure, so a JVM test checks it.
 */
object PhraseRewrites {
  const val MAX_RULES = 200
  const val MAX_LENGTH = 300

  data class Rule(val from: String, val to: String, val at: Long = 0) {
    val key: String get() = keyOf(from)
  }

  sealed interface Check {
    /** [replaces] is true when a rule for the same phrase already exists: its text is replaced. */
    data class Valid(val rule: Rule, val replaces: Boolean) : Check
    data class Invalid(val message: String) : Check
  }

  fun keyOf(text: String): String = PhoneCommandParser.normalize(text)

  /** What [text] becomes, or null when no rule is for it. */
  fun rewrite(rules: List<Rule>, text: String): String? {
    val key = keyOf(text)
    if (key.isEmpty()) return null
    return rules.firstOrNull { it.key == key }?.to
  }

  /** [editing] is the phrase of the rule being edited, which may keep its text. */
  fun check(from: String, to: String, rules: List<Rule>, editing: String? = null, now: Long = 0): Check {
    val said = from.trim()
    val meant = to.trim()
    if (said.isEmpty()) return Check.Invalid("Escribí lo que decís.")
    if (meant.isEmpty()) return Check.Invalid("Escribí por qué texto se reemplaza.")
    if (said.length > MAX_LENGTH || meant.length > MAX_LENGTH) return Check.Invalid("El texto es demasiado largo.")
    val key = keyOf(said)
    val target = keyOf(meant)
    if (key.isEmpty() || target.isEmpty()) return Check.Invalid("Escribí palabras, no solo signos.")
    if (key == target) return Check.Invalid("El reemplazo es igual a lo que decís.")
    if (key in PhraseTeaching.controls)
      return Check.Invalid("«$said» es una orden de control de Insto (sí, no, cancelar…). Elegí otra frase.")
    val editingKey = editing?.let(::keyOf)
    val others = rules.filter { it.key != editingKey }
    // One step only: a replacement never leads to another one.
    if (others.any { it.key == target }) return Check.Invalid("«$meant» ya se reemplaza por otro texto. Escribí el pedido final.")
    if (others.any { keyOf(it.to) == key }) return Check.Invalid("«$said» es el reemplazo de otra frase. Elegí otra.")
    val replaces = others.any { it.key == key }
    if (!replaces && others.size >= MAX_RULES) return Check.Invalid("Ya hay $MAX_RULES reemplazos. Borrá alguno antes.")
    return Check.Valid(Rule(said, meant, now), replaces)
  }

  /** [rule] first; any rule for the same phrase, and the one being edited, go. */
  fun put(rules: List<Rule>, rule: Rule, editing: String? = null): List<Rule> {
    val gone = setOfNotNull(rule.key, editing?.let(::keyOf))
    return (listOf(rule) + rules.filter { it.key !in gone }).take(MAX_RULES)
  }

  fun remove(rules: List<Rule>, from: String): List<Rule> = keyOf(from).let { key -> rules.filter { it.key != key } }

  fun encode(rules: List<Rule>): String = JSONObject().put("version", 1).put("rules", JSONArray(rules.map {
    JSONObject().put("from", it.from).put("to", it.to).put("at", it.at)
  })).toString()

  /** A damaged or unknown text reads as no rules; a rule without words is dropped. */
  fun decode(text: String?): List<Rule> = runCatching {
    val array = JSONObject(text ?: return emptyList()).optJSONArray("rules") ?: return emptyList()
    (0 until array.length()).mapNotNull { index ->
      val item = array.optJSONObject(index) ?: return@mapNotNull null
      val from = item.optString("from").trim()
      val to = item.optString("to").trim()
      Rule(from, to, item.optLong("at")).takeIf { keyOf(from).isNotEmpty() && keyOf(to).isNotEmpty() }
    }.distinctBy { it.key }.take(MAX_RULES)
  }.getOrDefault(emptyList())
}

/** Where [PhraseRewrites] are kept: one small SharedPreferences, read in memory after the first time. */
class PhraseRewriteStore(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("phrase_rewrites", Context.MODE_PRIVATE)

  fun read(): List<PhraseRewrites.Rule> = PhraseRewrites.decode(prefs.getString(KEY, null))

  /** What [text] becomes, or null. */
  fun rewrite(text: String): String? = PhraseRewrites.rewrite(read(), text)

  fun save(rule: PhraseRewrites.Rule, editing: String? = null): Boolean = write(PhraseRewrites.put(read(), rule, editing))

  fun remove(from: String): Boolean = write(PhraseRewrites.remove(read(), from))

  /** Every rule at once, already checked: a restored copy (1.95.0). */
  fun replaceAll(rules: List<PhraseRewrites.Rule>): Boolean = write(rules)

  private fun write(rules: List<PhraseRewrites.Rule>): Boolean =
    prefs.edit().putString(KEY, PhraseRewrites.encode(rules)).commit().also { if (it) revision.value = revision.value + 1 }

  companion object {
    private const val KEY = "rules"
    private val revision = MutableStateFlow(0L)

    /** Changes when a rule is saved or deleted. */
    val updates: StateFlow<Long> = revision.asStateFlow()
  }
}
