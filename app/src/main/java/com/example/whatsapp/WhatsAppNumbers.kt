package com.example.whatsapp

/**
 * The international number WhatsApp needs for a contact chosen from the address book (1.38.1). A number saved in
 * national form («011 15 4123-4567», «11 4123-4567») otherwise reached WhatsApp as `01115…`, which does not exist.
 *
 * Pure: the Android parts (the contact's `NORMALIZED_NUMBER`, the SIM/network country, `formatNumberToE164`) come in as
 * values. Calls do not use this: the local number dials as saved.
 */
object WhatsAppNumbers {
  private val e164 = Regex("^\\+[1-9][0-9]{6,14}$")

  /**
   * `+<digits>` for [raw], or null when it cannot be told safely (the caller then keeps the number as saved and the
   * confirmation shows it). [normalized]: Android's E.164 for the contact, when it has one. [region]: ISO country of
   * the SIM or network (or the locale). [formatE164]: Android's own formatter, the last resort.
   *
   * Argentina: WhatsApp needs `+54 9` for mobiles. The 9 is added only when the number says it is a mobile (the local
   * «15» after the area code, or a 9 already there); a number that could be a landline keeps its form. Numbers of any
   * other country stay as they come.
   */
  fun international(raw: String, normalized: String?, region: String?, formatE164: (String, String) -> String? = { _, _ -> null }): String? {
    val argentina = argentina(raw, region)
    if (argentina is Argentina.Mobile) return argentina.number
    normalized?.trim()?.takeIf { e164.matches(it) }?.let { android ->
      // Android's E.164 of an Argentine number without the 9 is kept unless the saved form proves a mobile (above).
      return android
    }
    if (argentina is Argentina.Number) return argentina.number
    val clean = raw.trim()
    if (clean.startsWith("+") || clean.startsWith("00")) return null // International but malformed: as saved.
    val country = region?.uppercase()?.takeIf { it.length == 2 } ?: return null
    return runCatching { formatE164(clean, country) }.getOrNull()?.takeIf { e164.matches(it) }
  }

  private sealed interface Argentina {
    data class Mobile(val number: String) : Argentina
    data class Number(val number: String) : Argentina
    data object Unknown : Argentina
  }

  private fun argentina(raw: String, region: String?): Argentina {
    val clean = raw.trim()
    if (!Regex("[+0-9\\s().-]+").matches(clean)) return Argentina.Unknown
    val digits = clean.filter(Char::isDigit)
    val international = when {
      clean.startsWith("+") -> digits
      clean.startsWith("00") -> digits.drop(2)
      else -> null
    }
    if (international != null) {
      if (!international.startsWith("54")) {
        // Another country: as it comes.
        return if (international.length in 7..15 && international[0] != '0') Argentina.Number("+$international") else Argentina.Unknown
      }
      val rest = international.drop(2)
      if (rest.length == 11 && rest.startsWith("9") && area(rest.drop(1)) != null) return Argentina.Mobile("+54$rest")
      return national(rest.removePrefix("0"))
    }
    if (region?.uppercase() != "AR") return Argentina.Unknown
    return national(digits.removePrefix("0"))
  }

  /** A national number without the trunk 0: «11 15 4123 4567» (mobile) or «11 4123 4567» (could be a landline). */
  private fun national(number: String): Argentina = when (number.length) {
    12 -> {
      // Area code (2 to 4 digits) + 15 + subscriber: the area and subscriber together are always 10 digits.
      val mobiles = (2..4).filter { size -> number.substring(size, size + 2) == "15" && validArea(number.take(size)) }
      if (mobiles.size == 1) {
        val size = mobiles.single()
        Argentina.Mobile("+549${number.take(size)}${number.drop(size + 2)}")
      } else Argentina.Unknown
    }
    10 -> if (area(number) != null) Argentina.Number("+54$number") else Argentina.Unknown
    else -> Argentina.Unknown
  }

  /** The 10-digit national number starts with a plausible area code (11, or 2xx/3xx…). */
  private fun area(number: String): String? =
    number.takeIf { it.length == 10 && (it.startsWith("11") || it[0] == '2' || it[0] == '3') }

  private fun validArea(area: String): Boolean = when (area.length) {
    2 -> area == "11"
    else -> area[0] == '2' || area[0] == '3'
  }
}
