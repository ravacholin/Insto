package com.example.speech

import com.example.phone.PhoneCommandParser

/**
 * What the person says about a finished dictation, with the panel open (1.79.0): «mandáselo a Juan», «guardalo como
 * nota», «mandáselo al Dot» and, for a dictation that answers someone, «mandalo» or «respondele». Local and
 * deterministic: no model reads it, and anything else is not a destination (null) and follows the usual circuit.
 */
object DictationVoice {
  sealed interface Order {
    /** WhatsApp to [name], as the person said it; the usual contact choice and confirmation follow. */
    data class Send(val name: String) : Order
    data object Note : Order
    data object Agent : Order
    /** The answer of a dictation started by «respondele a X». */
    data object Reply : Order
  }

  private val lead = Regex("^(?:(?:che|bueno|dale|si|y) )*")
  private val send = Regex("^(?:mandaselo|mandasela|mandalo|mandala|mandale esto|envia(?:selo|sela|lo|la)|" +
    "pasa(?:selo|sela|lo|la)|compartilo|compartila)(?: por whatsapp)? (?:a|al|para) (.+)$")
  private val note = Regex("^(?:guarda(?:lo|la)?|anota(?:lo|la)?|deja(?:lo|la)?)(?: (?:como|en|de))? (?:una |las |mis )?notas?$")
  private val reply = Regex("^(?:manda(?:selo|sela|lo|la)?|envia(?:selo|sela|lo|la)?|responde(?:le)?|contesta(?:le)?|" +
    "respondele eso|contestale eso)$")
  private val agentNames = setOf("dot", "el dot", "mi dot")
  private val notAName = setOf("mi", "el", "la", "los", "las", "un", "una", "que")

  /**
   * [agentName]: the agent's visible name (Ajustes → Agente), also read as the agent. [replying]: the dictation answers
   * someone, so a bare «mandalo» sends it there.
   */
  fun parse(text: String, agentName: String? = null, replying: Boolean = false): Order? {
    if ('?' in text || '¿' in text) return null
    val normalized = PhoneCommandParser.normalize(text).replace(lead, "").trim()
    if (normalized.isEmpty() || normalized.length > 60) return null
    if (note.matches(normalized)) return Order.Note
    if (replying && reply.matches(normalized)) return Order.Reply
    val target = send.matchEntire(normalized)?.groupValues?.get(1)?.trim() ?: return null
    val agent = agentName?.let(PhoneCommandParser::normalize)?.takeIf { it.isNotBlank() }
    if (target in agentNames || agent != null && (target == agent || target == "el $agent")) return Order.Agent
    val words = target.split(' ')
    if (words.size > 4 || words.first() in notAName && words.size == 1) return null
    return Order.Send(original(text, words.size) ?: target)
  }

  /** The last [count] words of [text] as written (capitals and accents), without punctuation. */
  private fun original(text: String, count: Int): String? {
    val words = text.trim().trimEnd('.', '!', ',', ';').split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.size < count) return null
    return words.takeLast(count).joinToString(" ") { it.trim(',', '.', '!', '¡', ';', ':') }.takeIf { it.isNotBlank() }
  }
}
