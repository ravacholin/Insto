package com.example.phone

/**
 * An answer with data for the floating panel (weather, agenda, health): what it shows first and big ([headline]),
 * what it shows as detail ([rows]) and where the data comes from ([source]). [spoken] is the full sentence, the same
 * text the panel had before: TalkBack reads it and the panel's status keeps it. Pure: nothing here touches Android.
 */
data class InfoAnswer(
  val kind: Kind,
  /** What was asked, short: «Temperatura», «Probabilidad de lluvia», «Tu agenda». */
  val label: String,
  /** The datum itself, big: «24,3 °C», «20–40 %». Null when there is no published number to show. */
  val headline: String? = null,
  /** One line under the headline: where or when it applies («en Buenos Aires», «esta tarde, de 12 a 18 h»). */
  val caption: String? = null,
  val rows: List<Row> = emptyList(),
  /** «SMN · medición de las 12:00»; null when it says nothing new. */
  val source: String? = null,
  val spoken: String,
) {
  enum class Kind { TEMPERATURE, RAIN, AGENDA, TEXT }

  /** A detail line: an optional [lead] (a name or an hour), the [text] and an optional [note] below it. */
  data class Row(val lead: String?, val text: String, val note: String? = null)

  companion object {
    /** Non-breaking space: «24,3 °C» and «40 %» never break apart. */
    const val NBSP = " "

    /** A plain answer, one row per line of [text], for answers without a number of their own. */
    fun text(label: String, text: String, source: String? = null): InfoAnswer = InfoAnswer(
      Kind.TEXT, label, rows = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { Row(null, it) },
      source = source, spoken = text,
    )

    fun celsius(value: String) = "$value${NBSP}°C"
    fun percent(value: Int) = "$value$NBSP%"
    fun percentRange(min: Int, max: Int) = if (min == max) percent(min) else "$min–$max$NBSP%"
  }
}
