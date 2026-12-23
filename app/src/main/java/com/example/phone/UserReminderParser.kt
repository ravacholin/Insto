package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * «Recordame sacar la ropa cuando desbloquee el teléfono» (1.38.0): reminders the person dictates in the panel that
 * fire on a state of the phone, with the engine of Instinct's context rules ([ContextRuleSpec]). The pure part: local,
 * deterministic, no model. What has a time is read elsewhere: «recordame mañana a las 9 de la mañana…» by
 * [TimeReminderParser] (1.94.0) and «recordame en 20 minutos…», a timer, by [TimedNoticeParser].
 */
internal sealed interface UserReminderRequest {
  /** A reminder to confirm before saving. */
  data class Create(val draft: UserReminderDraft) : UserReminderRequest
  /** It is a reminder, but the condition is not one Insto understands: ask, with examples. Never sent to a model. */
  data class Unclear(val message: String) : UserReminderRequest
  /** «No me recuerdes…» (nothing to save, [RejectionReason.PROHIBITED]) or a reminder whose text is a hypothesis. */
  data class Refused(val message: String, val reason: RejectionReason) : UserReminderRequest
  /** «¿Qué recordatorios tengo?» */
  data object List : UserReminderRequest
  /** «Borrá el recordatorio de la ropa»: [query] is matched against the reminders' text. */
  data class Delete(val query: String) : UserReminderRequest
}

/** A reminder before it is saved: its text, up to three conditions, once or every time, and how many days it lasts. */
internal data class UserReminderDraft(
  override val text: String,
  internal val conditions: List<ContextCondition>,
  val repeat: Boolean,
  val days: Int,
  /** How Insto will know each place (1.39.0): «wifi de casa», «ubicación del trabajo»; shown in the confirmation. */
  val placeSources: Map<Int, String> = emptyMap(),
) : ReminderDraft {
  /** The rule's line, in the same grammar as Instinct's: «cuando <condiciones> por N días: avisarme <texto>». */
  internal fun spec(): ContextRuleSpec? =
    ContextRuleSpec.parse("cuando ${conditions.joinToString(" y ", transform = UserReminderParser::phrase)} por $days días: " +
      "${InstinctNotice.PHRASE} $text", allowPlace = true)

  /** «Te aviso "sacar la ropa" la próxima vez que desbloquees el teléfono. Vence el sáb 12/12.» */
  override fun confirmation(now: Long, zone: TimeZone): String =
    "Te aviso «$text» ${if (repeat) "cada vez que" else "la próxima vez que"} ${UserReminderParser.describe(conditions)}" +
      (placeSources.takeIf { it.isNotEmpty() }?.values?.joinToString(", ", prefix = " (", postfix = ")") ?: "") + ". " +
      "Vence el ${UserReminderParser.day(now + days * 86_400_000L, zone)}."
}

internal object UserReminderParser {
  const val DEFAULT_DAYS = 7
  const val MAX_TEXT = 120

  const val UNCLEAR = "No entendí cuándo avisarte. Probá con «cuando desbloquee el teléfono», «cuando llegue a casa», «cuando me ponga los auriculares», " +
    "«cuando enchufe el cargador», «cuando me conecte al wifi», «cuando la batería baje del 20» o «cuando termine la reunión»."
  const val NO_TEXT = "¿Qué querés que te recuerde? Por ejemplo: «recordame sacar la ropa cuando desbloquee el teléfono»."
  const val NOT_WANTED = "Listo, no guardo ningún recordatorio."
  const val HYPOTHETICAL = "El recordatorio parece una cita o una hipótesis. No guardé nada; decime qué querés que te recuerde."

  private const val VERB = "(?:recordame|recorda(?:melo)?|acordame|avisame)"
  private const val WHEN = "(cuando|cada vez que|la proxima vez que)"
  private val textFirst = Regex("^(?:por favor )?$VERB,? (?:que |de |lo de )?(.+?),? $WHEN (.+)$")
  private val conditionFirst = Regex("^$WHEN (.+?),? (?:(?:vos |por favor )?$VERB),? (?:que |de |lo de )?(.+)$")
  /** 1.97.0: «recordame cuando llegue a casa regar las plantas»; where the condition ends is found by [split]. */
  private val conditionThenText = Regex("^(?:por favor )?($VERB),? (?:que )?(cuando|cada vez que|la proxima vez que|al(?= [a-z]+(?:ar|er|ir)(?:me)?(?: |$))) (.+)$")
  private val conditionOnly = Regex("^(?:por favor )?avisame,? $WHEN (.+)$")
  // «No me recuerdes…» asks for no reminder. «¿No me avisás…?» is a polite request: not here.
  private val notWanted = Regex("^no (?:me )?(?:recuerdes|avises|recordes)\\b")
  private val list = Regex("^(?:que|cuales) (?:son )?(?:los |mis )?recordatorios (?:tengo|hay|tenes)$|^(?:mostrame|decime|lista|ver|leeme) (?:mis |los )?recordatorios$|^mis recordatorios$")
  private val delete = Regex("^(?:borra|borrame|elimina|eliminame|quita|cancela|saca)(?: el)? recordatorio (?:de |del |de la |que dice |sobre |para )?(.+)$")
  private val duration = Regex("\\s+(?:durante|por) (?:(?:los )?(?:proximos )?([a-z0-9]+) dias|una semana|un mes)$")
  private val clockShaped = Regex("^sean las (.+)$")

  fun parse(text: String): UserReminderRequest? {
    val folded = FoldedRequest.of(text)
    val normalized = PhoneCommandParser.normalize(text)
    if (list.matches(normalized)) return UserReminderRequest.List
    delete.matchEntire(normalized)?.let { return UserReminderRequest.Delete(it.groupValues[1].trim()) }
    if (notWanted.containsMatchIn(normalized)) return UserReminderRequest.Refused(NOT_WANTED, RejectionReason.PROHIBITED)
    // Clock punctuation kept («las 9:30»), the rest of the punctuation as written (to capture the text as said).
    val source = folded.text.trimEnd('.', '!', ' ')
    val front = conditionThenText.matchEntire(source)
    val split = front?.let { split(folded, it) }
    // «Recordame cuando…» is always a reminder: an unknown condition gets the examples, never another reading.
    if (front != null && split == null && !front.groupValues[1].startsWith("avisame") && textFirst.matchEntire(source)?.let { m ->
        m.groupValues[1] != "que" && knows(m.groupValues[3]) } != true) return UserReminderRequest.Unclear(UNCLEAR)
    val (whenWord, conditionText, reminder) = split ?: textFirst.matchEntire(source)?.let { m ->
      Triple(m.groupValues[2], m.groupValues[3], folded.capture(m.groups[1]!!.range))
    } ?: conditionFirst.matchEntire(source)?.let { m ->
      Triple(m.groupValues[1], m.groupValues[2], folded.capture(m.groups[3]!!.range))
    } ?: conditionOnly.matchEntire(source)?.let { m -> Triple(m.groupValues[1], m.groupValues[2], null) }
      ?: return null
    // A hypothesis or a quote is refused as always; a negation in the text («que no me olvide la llave») is its text.
    if (RequestSafetyPolicy.refusal(reminder.orEmpty())?.reason == RejectionReason.UNSAFE_OR_HYPOTHETICAL)
      return UserReminderRequest.Refused(HYPOTHETICAL, RejectionReason.UNSAFE_OR_HYPOTHETICAL)
    var expression = PhoneCommandParser.normalizeForClock(conditionText).trimEnd('.')
    var days = DEFAULT_DAYS
    duration.find(expression)?.let { match ->
      days = when {
        match.value.endsWith("una semana") -> 7
        match.value.endsWith("un mes") -> ContextRuleSpec.MAX_DAYS
        else -> PhoneCommandParser.number(match.groupValues[1]) ?: return UserReminderRequest.Unclear(UNCLEAR)
      }
      if (days !in 1..ContextRuleSpec.MAX_DAYS) return UserReminderRequest.Unclear("Un recordatorio dura como máximo ${ContextRuleSpec.MAX_DAYS} días.")
      expression = expression.substring(0, match.range.first).trim()
    }
    val conditions = expression.split(" y ").takeIf { it.size in 1..3 }?.map { condition(it.trim()) ?: return UserReminderRequest.Unclear(UNCLEAR) }
      ?: return UserReminderRequest.Unclear(UNCLEAR)
    if (conditions.distinctBy { it.signal }.size != conditions.size) return UserReminderRequest.Unclear(UNCLEAR)
    val body = (reminder?.let(::clean) ?: notice(conditions)).take(MAX_TEXT)
    if (body.isBlank()) return UserReminderRequest.Unclear(NO_TEXT)
    val draft = UserReminderDraft(body, conditions, repeat = whenWord == "cada vez que", days = days)
    if (draft.spec() == null) return UserReminderRequest.Unclear(NO_TEXT)
    return UserReminderRequest.Create(draft)
  }

  /** «Al llegar a casa» as «cuando llegue a casa»: only the verbs of the conditions Insto knows. */
  private val infinitives = mapOf("llegar" to "llegue", "volver" to "vuelva", "salir" to "salga", "desbloquear" to "desbloquee",
    "enchufar" to "enchufe", "desenchufar" to "desenchufe", "conectar" to "conecte", "desconectar" to "desconecte",
    "conectarme" to "me conecte", "desconectarme" to "me desconecte", "ponerme" to "me ponga", "sacarme" to "me saque",
    "terminar" to "termine", "empezar" to "empiece")
  /** After the condition, what still belongs to it («a casa de Juan», «a casa y…») or changes it, not what to do. */
  private val notAText = Regex("^(?:y|o|u|e|si|pero|sino|del?|con|en|por|durante|desde|hasta|antes|despues|a las?|hoy|manana|cuando|mientras|que)(?: |$)")
  private val lead = Regex("^,? ?(?:(?:que|de(?= [a-z]+(?:ar|er|ir)(?:me|te|se|nos)?(?:l[eoa]s?)?(?: |$))) )?")
  private val action = Regex("^[a-z]*(?:ar|er|ir)(?:me|te|se|nos)?(?:l[eoa]s?)?(?: |$)")

  private fun knows(expression: String): Boolean {
    val said = PhoneCommandParser.normalizeForClock(expression).trimEnd('.')
    val whole = duration.find(said)?.let { said.substring(0, it.range.first).trim() } ?: said
    return whole.split(" y ").let { parts -> parts.size in 1..3 && parts.all { condition(it.trim()) != null } }
  }

  /**
   * «Cuando <condición> <texto>»: the condition is the longest beginning Insto knows, whole, and the text is the rest as
   * it was said. Null when no known condition begins it, or when what follows is still about the condition.
   */
  private fun split(folded: FoldedRequest, match: MatchResult): Triple<String, String, String>? {
    val said = match.groupValues[3]
    val offset = match.groups[3]!!.range.first
    val ends = said.indices.filter { said[it] == ' ' || said[it] == ',' }.reversed()
    for (end in ends) {
      val begin = said.substring(0, end).trimEnd(' ', ',')
      val expression = if (match.groupValues[2] != "al") begin
        else (infinitives[begin.substringBefore(' ')] ?: return null) + begin.removePrefix(begin.substringBefore(' '))
      if (!knows(expression)) continue
      val connector = lead.find(said.substring(end))!!.value
      val from = end + connector.length
      val text = said.substring(from).trimStart(' ', ',')
      if (text.isEmpty() || notAText.containsMatchIn(text)) return null
      // «Avisame cuando llegue a casa Juan» is about Juan: there the text has to be marked.
      if (match.groupValues[1] == "avisame" && ',' !in connector && "que" !in connector && !action.containsMatchIn(text)) return null
      // «Cuando llegue a casa mamá» may be about her: one bare word is never taken for the text.
      if (connector.isBlank() && ' ' !in text && !action.containsMatchIn(text)) return null
      val start = offset + said.length - text.length
      return Triple(if (match.groupValues[2] == "al") "cuando" else match.groupValues[2], expression, folded.capture(start until offset + said.length))
    }
    return null
  }

  internal fun clean(text: String): String =
    InstinctAck.flat(text).replace('|', '/').trim().trim('"', '«', '»', '“', '”', ',', '.', ' ')

  private fun on(signal: ContextSignal, expected: Boolean = true) = ContextCondition(signal, expected)

  private const val PHONE = "(?: (?:el|mi) (?:telefono|celular|cel))?"
  private const val HEADPHONES = "(?:(?:los|mis) )?(?:auriculares|auris|audifonos)"
  private val conditions: kotlin.collections.List<Pair<Regex, (MatchResult) -> ContextCondition?>> = listOf(
    Regex("^(?:desbloquee|desbloquees|desbloqueo|desbloquear|al desbloquear|agarre|use)$PHONE$") to { _ -> on(ContextSignal.UNLOCK) },
    Regex("^(?:me )?(?:ponga|conecte|enchufe) $HEADPHONES$") to { _ -> on(ContextSignal.HEADPHONES) },
    Regex("^(?:me )?(?:saque|desconecte|quite) $HEADPHONES$") to { _ -> on(ContextSignal.HEADPHONES, false) },
    Regex("^(?:(?:enchufe|conecte) (?:el )?(?:cargador|telefono|celular)|ponga a cargar$PHONE|ponga$PHONE a cargar|(?:este|empiece a) cargar(?:ando)?)$") to
      { _ -> on(ContextSignal.CHARGING) },
    Regex("^(?:desenchufe|desconecte|saque) (?:el )?(?:cargador|telefono|celular)(?: del cargador)?$") to { _ -> on(ContextSignal.CHARGING, false) },
    Regex("^(?:me conecte (?:al|a la|a una) (?:wifi|red wifi|red)|tenga wifi|vuelva el wifi)$") to { _ -> on(ContextSignal.WIFI) },
    Regex("^(?:me desconecte del wifi|(?:pierda|me quede sin) (?:el )?wifi|se corte el wifi)$") to { _ -> on(ContextSignal.WIFI, false) },
    Regex("^(?:tenga|vuelva|haya) (?:internet|conexion)$") to { _ -> on(ContextSignal.ONLINE) },
    Regex("^(?:me quede sin (?:internet|conexion)|(?:pierda|se corte) (?:la conexion|internet))$") to { _ -> on(ContextSignal.ONLINE, false) },
    Regex("^(?:la )?bateria (?:baje|este|quede|caiga) (?:de|del|por debajo del?|a menos del?|bajo el) ([a-z0-9]+)(?: ?%| por ciento)?$") to
      { m -> PhoneCommandParser.number(m.groupValues[1])?.takeIf { it in 1..100 }?.let { ContextCondition(ContextSignal.BATTERY, true, it) } },
    Regex("^(?:tenga|me quede con|quede con) menos del? ([a-z0-9]+)(?: ?%| por ciento)? de bateria$") to
      { m -> PhoneCommandParser.number(m.groupValues[1])?.takeIf { it in 1..100 }?.let { ContextCondition(ContextSignal.BATTERY, true, it) } },
    Regex("^(?:la )?bateria (?:suba|llegue|este) (?:de|del|al|por encima del?|a mas del?) ([a-z0-9]+)(?: ?%| por ciento)?$") to
      { m -> PhoneCommandParser.number(m.groupValues[1])?.takeIf { it in 1..100 }?.let { ContextCondition(ContextSignal.BATTERY, false, it - 1) } },
    Regex("^(?:termine|se termine|acabe|salga de) (?:la|el|mi) (?:reunion|evento|clase|turno|consulta)$") to { _ -> on(ContextSignal.CALENDAR, false) },
    Regex("^(?:empiece|arranque|este en) (?:la|el|una|un|mi) (?:reunion|evento|clase|turno|consulta)$") to { _ -> on(ContextSignal.CALENDAR) },
  )

  /** One condition, already normalized; null when Insto does not understand it. */
  internal fun condition(text: String): ContextCondition? {
    clockShaped.matchEntire(text)?.let { match ->
      val start = when (val time = ClockTime.parse(match.groupValues[1])) {
        is ClockTime.Exact -> time.hour * 60 + time.minute
        ClockTime.Ambiguous -> ClockTime.shown(match.groupValues[1])?.let { (hour, minute) -> hour * 60 + minute } ?: return null
        ClockTime.Invalid -> return null
      }
      if (start !in 0 until 24 * 60) return null
      return ContextCondition(ContextSignal.TIME, hours = QuietHours(start, (start + 30) % (24 * 60)))
    }
    for ((pattern, build) in conditions) pattern.matchEntire(text)?.let { return build(it) }
    return PlaceRules.spoken(text)
  }

  /** The condition in the rules' grammar ([ContextRuleSpec.parse] reads it back). */
  internal fun phrase(condition: ContextCondition): String = when (condition.signal) {
    ContextSignal.UNLOCK -> "al desbloquear"
    ContextSignal.HEADPHONES -> if (condition.expected) "auriculares conectados" else "sin auriculares"
    ContextSignal.CHARGING -> if (condition.expected) "cargando" else "no cargando"
    ContextSignal.WIFI -> if (condition.expected) "wifi conectado" else "sin wifi"
    ContextSignal.ONLINE -> if (condition.expected) "con internet" else "sin internet"
    ContextSignal.MEDIA -> if (condition.expected) "reproduciendo multimedia" else "sin reproducción multimedia"
    ContextSignal.CALENDAR -> if (condition.expected) "evento en curso" else "sin evento en curso"
    ContextSignal.BATTERY -> "batería ${if (condition.expected) "menor" else "mayor"} de ${condition.threshold} por ciento"
    ContextSignal.TIME -> condition.hours!!.let { "horario ${clock(it.start)} a ${clock(it.end)}" }
    ContextSignal.PLACE -> PlaceRules.phrase(condition)
  }

  /** «desbloquees el teléfono y te conectes al wifi»: what the person said, for the confirmation and the list. */
  internal fun describe(conditions: kotlin.collections.List<ContextCondition>): String = conditions.joinToString(" y ") { c ->
    when (c.signal) {
      ContextSignal.UNLOCK -> "desbloquees el teléfono"
      ContextSignal.HEADPHONES -> if (c.expected) "te pongas los auriculares" else "te saques los auriculares"
      ContextSignal.CHARGING -> if (c.expected) "enchufes el cargador" else "desenchufes el cargador"
      ContextSignal.WIFI -> if (c.expected) "te conectes al wifi" else "te desconectes del wifi"
      ContextSignal.ONLINE -> if (c.expected) "tengas internet" else "te quedes sin internet"
      ContextSignal.MEDIA -> if (c.expected) "reproduzcas algo" else "dejes de reproducir"
      ContextSignal.CALENDAR -> if (c.expected) "empiece un evento del calendario" else "termine el evento del calendario en curso"
      ContextSignal.BATTERY -> if (c.expected) "la batería baje del ${c.threshold} %" else "la batería supere el ${c.threshold} %"
      ContextSignal.TIME -> "sean las ${clock(c.hours!!.start)}"
      ContextSignal.PLACE -> PlaceRules.describe(c)
    }
  }

  /** The text of «avisame cuando la batería baje del 20», which says no text of its own. */
  private fun notice(conditions: kotlin.collections.List<ContextCondition>): String = conditions.joinToString(" · ") { c ->
    when (c.signal) {
      ContextSignal.UNLOCK -> "Desbloqueaste el teléfono"
      ContextSignal.HEADPHONES -> if (c.expected) "Auriculares conectados" else "Auriculares desconectados"
      ContextSignal.CHARGING -> if (c.expected) "Cargador conectado" else "Cargador desconectado"
      ContextSignal.WIFI -> if (c.expected) "Wifi conectado" else "Wifi desconectado"
      ContextSignal.ONLINE -> if (c.expected) "Hay internet" else "Sin internet"
      ContextSignal.MEDIA -> if (c.expected) "Reproduciendo" else "Sin reproducción"
      ContextSignal.CALENDAR -> if (c.expected) "Empezó un evento" else "Terminó el evento en curso"
      ContextSignal.BATTERY -> if (c.expected) "La batería bajó del ${c.threshold} %" else "La batería superó el ${c.threshold} %"
      ContextSignal.TIME -> "Son las ${clock(c.hours!!.start)}"
      ContextSignal.PLACE -> PlaceRules.notice(c)
    }
  }

  /** The reminder's text, from its rule's «avisarme <texto>». */
  internal fun text(rule: ContextRule): String = InstinctNotice.text(rule.spec.action).orEmpty()

  /** «Borrá el recordatorio de la ropa»: the reminders whose text holds every word of [query] (articles aside). */
  internal fun matching(rules: kotlin.collections.List<ContextRule>, query: String): kotlin.collections.List<ContextRule> =
    matching(rules, query, ::text)

  /** The same reading for any kind of reminder: [textOf] says its text. */
  internal fun <T> matching(reminders: kotlin.collections.List<T>, query: String, textOf: (T) -> String): kotlin.collections.List<T> {
    val words = PhoneCommandParser.normalize(query).split(' ')
      .filter { it.length > 2 && it !in setOf("las", "los", "del", "que", "una", "uno") }
    if (words.isEmpty()) return emptyList()
    return reminders.filter { reminder ->
      val text = PhoneCommandParser.normalize(textOf(reminder)).split(' ').toSet()
      words.all { word -> text.any { it == word || it.startsWith(word) } }
    }
  }

  private fun clock(minute: Int) = "%02d:%02d".format(Locale.ROOT, minute / 60, minute % 60)

  private val weekdays = listOf("dom", "lun", "mar", "mié", "jue", "vie", "sáb")

  /** «sáb 12/12». */
  fun day(millis: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val day = Calendar.getInstance(zone).apply { timeInMillis = millis }
    return "${weekdays[day.get(Calendar.DAY_OF_WEEK) - 1]} ${day.get(Calendar.DAY_OF_MONTH)}/${day.get(Calendar.MONTH) + 1}"
  }
}
