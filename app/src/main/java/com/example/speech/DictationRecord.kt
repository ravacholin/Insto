package com.example.speech

import org.json.JSONArray
import org.json.JSONObject

/**
 * One dictation as it is kept on the phone (1.113.0): its text, its phrases in the order they were said and what is
 * still missing. Pure: [DictationController] applies the same changes to the one on screen and [DictationStore] to the
 * stored one, so a late transcription always completes its own dictation.
 */
data class DictationRecord(
  val id: String,
  val startedAt: Long,
  /** What the card shows: the phrases joined, or what the person (or «IA») made of them. */
  val text: String = "",
  val fragments: List<Fragment> = emptyList(),
  val replyTo: String? = null,
  val status: Status = Status.OPEN,
  /** The text before the last edit or «IA», for «Deshacer». */
  val previous: String? = null,
  /** A recovered dictation the person has not been told about yet. */
  val announce: Boolean = false,
) {
  enum class Status {
    /** Being dictated. */
    OPEN,
    DONE,
    /** The process or the screen ended while it was being dictated. */
    INTERRUPTED,
  }

  /** [WAITING]: its recording is kept and has no text yet. [LOST]: neither text nor recording. */
  enum class Phrase { WAITING, DONE, LOST }

  data class Fragment(val index: Int, val phrase: Phrase, val text: String = "")

  val joined: String get() = fragments.filter { it.phrase == Phrase.DONE && it.text.isNotEmpty() }.joinToString(" ") { it.text }
  val waiting: List<Int> get() = fragments.filter { it.phrase == Phrase.WAITING }.map { it.index }
  val lost: Int get() = fragments.count { it.phrase == Phrase.LOST }
  val incomplete: Boolean get() = fragments.any { it.phrase != Phrase.DONE }
  /** The person or «IA» changed the text: the phrases no longer have a place in it. */
  val reworked: Boolean get() = text != joined
  val empty: Boolean get() = text.isBlank() && previous.isNullOrBlank() && !incomplete

  /** A phrase was closed; its recording is what there is of it. */
  fun heard(index: Int): DictationRecord = with(Fragment(index, Phrase.WAITING))

  /**
   * The phrase's text, or nothing said in it ([text] empty). In its place, or at the end of a text already reworked
   * (and of the one «Deshacer» brings back, so undoing never loses it). A phrase resolved once does not change again.
   */
  fun resolved(index: Int, text: String): DictationRecord {
    if (fragments.any { it.index == index && it.phrase == Phrase.DONE }) return this
    val filled = with(Fragment(index, Phrase.DONE, text))
    return when {
      !reworked -> filled.copy(text = filled.joined, previous = previous?.appended(text))
      else -> filled.copy(text = this.text.appended(text), previous = previous?.appended(text))
    }
  }

  fun lost(index: Int): DictationRecord =
    if (fragments.any { it.index == index && it.phrase == Phrase.DONE }) this else with(Fragment(index, Phrase.LOST))

  fun edited(text: String): DictationRecord = if (text == this.text) this else copy(text = text, previous = this.text)
  fun undone(): DictationRecord = previous?.let { copy(text = it, previous = null) } ?: this

  private fun with(fragment: Fragment) =
    copy(fragments = (fragments.filterNot { it.index == fragment.index } + fragment).sortedBy { it.index })

  private fun String.appended(more: String) = when {
    more.isBlank() -> this
    isBlank() -> more
    else -> "$this\n\n$more"
  }

  fun encode(): JSONObject = JSONObject().put("id", id).put("startedAt", startedAt).put("text", text)
    .put("status", status.name).apply {
      replyTo?.let { put("replyTo", it) }
      previous?.let { put("previous", it) }
      if (announce) put("announce", true)
      put("fragments", JSONArray().also { list ->
        fragments.forEach { f ->
          list.put(JSONObject().put("index", f.index).put("phrase", f.phrase.name).apply { if (f.text.isNotEmpty()) put("text", f.text) })
        }
      })
    }

  companion object {
    fun decode(o: JSONObject): DictationRecord {
      val fragments = o.getJSONArray("fragments")
      return DictationRecord(
        id = o.getString("id").also { require(ID.matches(it)) },
        startedAt = o.getLong("startedAt"), text = o.getString("text"),
        fragments = (0 until fragments.length()).map { i ->
          fragments.getJSONObject(i).let { Fragment(it.getInt("index"), Phrase.valueOf(it.getString("phrase")), it.optString("text")) }
        },
        replyTo = if (o.has("replyTo")) o.getString("replyTo") else null,
        status = Status.valueOf(o.getString("status")),
        previous = if (o.has("previous")) o.getString("previous") else null,
        announce = o.optBoolean("announce"),
      )
    }

    /** The id names the recordings' files. */
    private val ID = Regex("[A-Za-z0-9]{1,64}")
    fun newId(): String = java.util.UUID.randomUUID().toString().replace("-", "")
  }
}
