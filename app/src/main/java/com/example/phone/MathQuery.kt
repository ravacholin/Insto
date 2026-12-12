package com.example.phone

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.Normalizer
import java.util.Locale

/**
 * «¿Cuánto es 25 por 4?», «calculá 120 dividido 7», «raíz cuadrada de 144», «el 15 % de 2300», «2^10», «(3+4)*2».
 * Pure and on the phone: no model, no network. [parse] answers only when the whole request is a calculation (an
 * optional lead-in such as «cuánto es» or «calculá», numbers in digits or in words, and at least one operation), so
 * an order that only contains numbers («poné un timer de 5 minutos», «subí el volumen al 50 %») never matches.
 *
 * Numbers follow the Argentine convention: «3,5» is a decimal and «1.500» is fifteen hundred. «A + B %» works as a
 * calculator does (A plus B percent of A).
 */
object MathQuery {
  sealed interface Result {
    /** [expression] as the panel shows it («25 × 4») and [value] formatted («100»). */
    data class Value(val expression: String, val value: String) : Result {
      /** For the ear: «25 por 4 es 100». */
      val spoken: String get() = "${words(expression)} es ${words(value)}"
    }
    /** A calculation that has no result: division by zero, the root of a negative number, a number too large. */
    data class Undefined(val expression: String, val reason: String) : Result
  }

  fun parse(text: String): Result? {
    val tokens = tokenize(text) ?: return null
    if (tokens.none { it is Tok.Op || it is Tok.Fn || it == Tok.Percent }) return null
    val parser = Parser(tokens)
    val node = runCatching { parser.expression() }.getOrNull() ?: return null
    if (!parser.done) return null
    // A number alone («menos cinco») is not a calculation.
    if (node is Lit || node is Neg && node.inner is Lit) return null
    val shown = try { node.show(top = true) } catch (undefined: Undefined) { return Result.Undefined(text.trim(), undefined.reason) }
    return try {
      Result.Value(shown, format(node.eval()))
    } catch (undefined: Undefined) {
      Result.Undefined(shown, undefined.reason)
    }
  }

  /** The symbols the panel shows, said in words. */
  internal fun words(text: String): String = text
    .replace("×", " por ").replace("÷", " dividido ").replace("−", " menos ").replace("+", " más ")
    .replace("^", " elevado a ").replace("√", " raíz de ").replace("∛", " raíz cúbica de ").replace("%", " por ciento ")
    .replace("(", "").replace(")", "").replace(Regex("\\s+"), " ").trim()

  // ----- Tokens -----

  private sealed interface Tok {
    data class Num(val value: Double) : Tok
    data class Op(val symbol: Char) : Tok
    data class Fn(val name: String) : Tok
    data object Percent : Tok
    data object Of : Tok
    data object Open : Tok
    data object Close : Tok
  }

  private val leadIns = listOf(
    "decime cuanto es", "decime cuanto da", "decime cuanto son", "me decis cuanto es", "sabes cuanto es",
    "cuanto es", "cuanto da", "cuanto son", "cuanto seria", "cuanto serian", "cuanto hace", "cuanto dan",
    "calculame", "calcula", "calcular", "calculo", "resolveme", "resolve", "resolver", "hace la cuenta", "la cuenta",
    "que es", "y",
  )

  /** Multi-word operators first: the longest phrase wins. */
  private val phrases: List<Pair<List<String>, List<Tok>>> = listOf(
    "multiplicado por" to listOf(Tok.Op('*')),
    "dividido por" to listOf(Tok.Op('/')),
    "dividido entre" to listOf(Tok.Op('/')),
    "elevado a la" to listOf(Tok.Op('^')),
    "elevado al" to listOf(Tok.Op('^')),
    "elevado a" to listOf(Tok.Op('^')),
    "a la" to listOf(Tok.Op('^')),
    "al cuadrado" to listOf(Tok.Op('^'), Tok.Num(2.0)),
    "al cubo" to listOf(Tok.Op('^'), Tok.Num(3.0)),
    "raiz cuadrada de" to listOf(Tok.Fn("sqrt")),
    "raiz cuadrada" to listOf(Tok.Fn("sqrt")),
    "raiz cubica de" to listOf(Tok.Fn("cbrt")),
    "raiz cubica" to listOf(Tok.Fn("cbrt")),
    "raiz de" to listOf(Tok.Fn("sqrt")),
    "raiz" to listOf(Tok.Fn("sqrt")),
    "por ciento de" to listOf(Tok.Percent, Tok.Of),
    "por ciento" to listOf(Tok.Percent),
    "porciento de" to listOf(Tok.Percent, Tok.Of),
    "porciento" to listOf(Tok.Percent),
    "mas" to listOf(Tok.Op('+')),
    "menos" to listOf(Tok.Op('-')),
    "por" to listOf(Tok.Op('*')),
    "veces" to listOf(Tok.Op('*')),
    "x" to listOf(Tok.Op('*')),
    "dividido" to listOf(Tok.Op('/')),
    "entre" to listOf(Tok.Op('/')),
    "sobre" to listOf(Tok.Op('/')),
  ).map { (phrase, toks) -> phrase.split(' ') to toks }.sortedByDescending { it.first.size }

  /** «2 a la quinta»: the ordinal after a power is its exponent. */
  private val ordinals = mapOf("segunda" to 2, "tercera" to 3, "cuarta" to 4, "quinta" to 5, "sexta" to 6,
    "septima" to 7, "octava" to 8, "novena" to 9, "decima" to 10)

  private fun normalize(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
      .replace('×', '*').replace('·', '*').replace('÷', '/').replace('−', '-').replace('–', '-')
      .replace("**", "^").replace("√", " raiz ").replace("∛", " raiz cubica ")
      .replace(Regex("[¿?¡!=:;\"«»]"), " ")
      .replace(Regex("\\s+"), " ").trim().trimEnd('.')

  private fun tokenize(text: String): List<Tok>? {
    var s = normalize(text)
    var changed = true
    while (changed) {
      changed = false
      for (lead in leadIns) if (s == lead || s.startsWith("$lead ")) { s = s.removePrefix(lead).trim(); changed = true }
    }
    if (s.isEmpty()) return null
    // Symbols and digits apart from words: «25x4», «15%», «(3+4)*2».
    val spaced = s.replace(Regex("(\\d)([a-z])"), "$1 $2").replace(Regex("([a-z])(\\d)"), "$1 $2")
      .replace(Regex("([+*/^%()-])"), " $1 ").replace(Regex("\\s+"), " ").trim()
    val words = spaced.split(' ').filter { it.isNotEmpty() }
    val out = mutableListOf<Tok>()
    var i = 0
    while (i < words.size) {
      val w = words[i]
      when (w) {
        "+" -> { out += Tok.Op('+'); i++; continue }
        "-" -> { out += Tok.Op('-'); i++; continue }
        "*" -> { out += Tok.Op('*'); i++; continue }
        "/" -> { out += Tok.Op('/'); i++; continue }
        "^" -> { out += Tok.Op('^'); i++; continue }
        "%" -> {
          out += Tok.Percent; i++
          if (words.getOrNull(i) == "de") { out += Tok.Of; i++ }
          continue
        }
        "(" -> { out += Tok.Open; i++; continue }
        ")" -> { out += Tok.Close; i++; continue }
        "el", "la", "los", "las" -> { i++; continue }
      }
      digits(w)?.let { out += Tok.Num(it); i++; continue }
      // An ordinal exponent right after a power.
      if (out.lastOrNull() == Tok.Op('^')) ordinals[w]?.let { out += Tok.Num(it.toDouble()); i++; continue }
      val phrase = phrases.firstOrNull { (p, _) -> p.size <= words.size - i && p.indices.all { words[i + it] == p[it] } }
      if (phrase != null) {
        // «a la» is a power only between two operands.
        if (phrase.first == listOf("a", "la") && out.lastOrNull() !is Tok.Num && out.lastOrNull() != Tok.Close) return null
        out += phrase.second; i += phrase.first.size; continue
      }
      val (value, used) = NumberWords.read(words, i) ?: return null
      out += Tok.Num(value); i += used
    }
    return out.takeIf { it.isNotEmpty() }
  }

  /** «1.500» fifteen hundred, «3,5» three and a half, «2.5» (no group of three after the dot) two and a half. */
  private fun digits(word: String): Double? {
    if (!word.first().isDigit() && !(word.first() in ".," && word.length > 1 && word[1].isDigit())) return null
    if (!Regex("[0-9.,]+").matches(word)) return null
    val plain = when {
      Regex("\\d{1,3}(\\.\\d{3})+(,\\d+)?").matches(word) -> word.replace(".", "").replace(',', '.')
      word.count { it == ',' } == 1 && '.' !in word -> word.replace(',', '.')
      word.count { it == '.' } <= 1 && ',' !in word -> word
      Regex("\\d{1,3}(,\\d{3})+(\\.\\d+)?").matches(word) -> word.replace(",", "")
      else -> return null
    }
    return plain.toDoubleOrNull()
  }

  // ----- Parsing -----

  private class Undefined(val reason: String) : Exception(reason)

  private sealed interface Node {
    fun eval(): Double
    fun show(top: Boolean = false): String
  }
  private data class Lit(val value: Double) : Node {
    override fun eval() = value
    override fun show(top: Boolean) = format(value)
  }
  private data class Neg(val inner: Node) : Node {
    override fun eval() = -inner.eval()
    override fun show(top: Boolean) = "−" + inner.show()
  }
  private data class Pct(val inner: Node) : Node {
    override fun eval() = inner.eval() / 100.0
    override fun show(top: Boolean) = inner.show() + " %"
  }
  private data class PctOf(val pct: Node, val of: Node) : Node {
    override fun eval() = pct.eval() * of.eval() / 100.0
    override fun show(top: Boolean) = "${pct.show()} % de ${of.show()}"
  }
  private data class Func(val name: String, val arg: Node) : Node {
    override fun eval(): Double {
      val v = arg.eval()
      return when (name) {
        "sqrt" -> if (v < 0) throw Undefined("No hay raíz cuadrada real de un número negativo.") else Math.sqrt(v)
        else -> Math.cbrt(v)
      }
    }
    override fun show(top: Boolean) = (if (name == "sqrt") "√" else "∛") + arg.show()
  }
  private data class Bin(val op: Char, val left: Node, val right: Node) : Node {
    override fun eval(): Double {
      val a = left.eval()
      // «200 + 10 %» like a calculator: 10 % of 200 is added.
      if ((op == '+' || op == '-') && right is Pct) {
        val p = a * right.inner.eval() / 100.0
        return if (op == '+') a + p else a - p
      }
      val b = right.eval()
      return when (op) {
        '+' -> a + b
        '-' -> a - b
        '*' -> a * b
        '/' -> if (b == 0.0) throw Undefined("No se puede dividir por cero.") else a / b
        else -> {
          val r = Math.pow(a, b)
          if (r.isNaN()) throw Undefined("Esa potencia no tiene un resultado real.") else r
        }
      }
    }
    override fun show(top: Boolean): String {
      val symbol = when (op) { '+' -> "+"; '-' -> "−"; '*' -> "×"; '/' -> "÷"; else -> "^" }
      val text = if (op == '^') "${left.show()}^${right.show()}" else "${left.show()} $symbol ${right.show()}"
      return if (top) text else "($text)"
    }
  }

  private class Parser(private val tokens: List<Tok>) {
    private var at = 0
    val done get() = at == tokens.size
    private fun peek() = tokens.getOrNull(at)
    private fun next() = tokens[at++]

    fun expression(): Node {
      var left = term()
      while (true) {
        val op = (peek() as? Tok.Op)?.symbol?.takeIf { it == '+' || it == '-' } ?: return left
        next()
        left = Bin(op, left, term())
      }
    }

    private fun term(): Node {
      var left = power()
      while (true) {
        val op = (peek() as? Tok.Op)?.symbol?.takeIf { it == '*' || it == '/' } ?: return left
        next()
        left = Bin(op, left, power())
      }
    }

    private fun power(): Node {
      val base = unary()
      if (peek() == Tok.Op('^')) { next(); return Bin('^', base, power()) }
      return base
    }

    private fun unary(): Node = when (peek()) {
      Tok.Op('-') -> { next(); Neg(unary()) }
      Tok.Op('+') -> { next(); unary() }
      else -> postfix(primary())
    }

    private fun postfix(node: Node): Node {
      if (peek() != Tok.Percent) return node
      next()
      if (peek() == Tok.Of) { next(); return PctOf(node, unary()) }
      return Pct(node)
    }

    private fun primary(): Node = when (val t = next()) {
      is Tok.Num -> Lit(t.value)
      is Tok.Fn -> Func(t.name, unary())
      Tok.Open -> expression().also { check(next() == Tok.Close) }
      else -> error("unexpected $t")
    }
  }

  // ----- Output -----

  /** «1.234,5», «0,333333333», «−8»; very large or very small numbers in scientific notation. */
  internal fun format(value: Double): String {
    if (value.isNaN() || value.isInfinite()) throw Undefined("El resultado es demasiado grande.")
    if (value == 0.0) return "0"
    val abs = Math.abs(value)
    val sign = if (value < 0) "−" else ""
    if (abs >= 1e15 || abs < 1e-9) {
      val text = String.format(Locale.ROOT, "%.6e", abs)
      val (mantissa, exponent) = text.split('e')
      val m = mantissa.trimEnd('0').trimEnd('.').replace('.', ',')
      return "$sign$m × 10^${exponent.toInt()}"
    }
    val rounded = BigDecimal(abs).round(MathContext(12, RoundingMode.HALF_EVEN)).setScale(9, RoundingMode.HALF_EVEN)
      .stripTrailingZeros()
    val plain = rounded.toPlainString()
    val whole = plain.substringBefore('.')
    val fraction = plain.substringAfter('.', "")
    val grouped = whole.reversed().chunked(3).joinToString(".").reversed()
    return sign + grouped + (if (fraction.isEmpty()) "" else ",$fraction")
  }

  /** Spanish number words, from «cero» to the millions: «doscientos treinta y cuatro», «tres coma cinco». */
  internal object NumberWords {
    private val units = mapOf(
      "cero" to 0, "un" to 1, "uno" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4, "cinco" to 5,
      "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9, "diez" to 10, "once" to 11, "doce" to 12,
      "trece" to 13, "catorce" to 14, "quince" to 15, "dieciseis" to 16, "diecisiete" to 17, "dieciocho" to 18,
      "diecinueve" to 19, "veinte" to 20, "veintiuno" to 21, "veintiun" to 21, "veintiuna" to 21, "veintidos" to 22,
      "veintitres" to 23, "veinticuatro" to 24, "veinticinco" to 25, "veintiseis" to 26, "veintisiete" to 27,
      "veintiocho" to 28, "veintinueve" to 29,
    )
    private val tens = mapOf("treinta" to 30, "cuarenta" to 40, "cincuenta" to 50, "sesenta" to 60,
      "setenta" to 70, "ochenta" to 80, "noventa" to 90)
    private val hundreds = mapOf("cien" to 100, "ciento" to 100, "doscientos" to 200, "doscientas" to 200,
      "trescientos" to 300, "trescientas" to 300, "cuatrocientos" to 400, "cuatrocientas" to 400,
      "quinientos" to 500, "quinientas" to 500, "seiscientos" to 600, "seiscientas" to 600, "setecientos" to 700,
      "setecientas" to 700, "ochocientos" to 800, "ochocientas" to 800, "novecientos" to 900, "novecientas" to 900)

    /** The number that starts at [from] and how many words it took, or null when no number starts there. */
    fun read(words: List<String>, from: Int): Pair<Double, Int>? {
      val (whole, used) = integer(words, from) ?: return null
      var i = from + used
      if (words.getOrNull(i) == "coma") {
        // «tres coma cinco», «uno coma veinticinco»: the decimals are read as written.
        val decimals = words.getOrNull(i + 1)?.let { w -> w.toLongOrNull()?.toString() ?: integer(words, i + 1)?.takeIf { it.second == 1 }?.first?.toString() }
        if (decimals != null) return "$whole.$decimals".toDouble() to (i + 2 - from)
      }
      return whole.toDouble() to (i - from)
    }

    private fun integer(words: List<String>, from: Int): Pair<Long, Int>? {
      var total = 0L
      var group = 0L
      var i = from
      var any = false
      while (i < words.size) {
        val w = words[i]
        when {
          w in hundreds -> { group += hundreds.getValue(w); any = true; i++ }
          w in tens -> {
            group += tens.getValue(w); any = true; i++
            if (words.getOrNull(i) == "y" && words.getOrNull(i + 1)?.let { units[it] in 1..9 } == true) {
              group += units.getValue(words[i + 1]); i += 2
            }
          }
          w in units -> { group += units.getValue(w); any = true; i++ }
          w == "mil" -> { total += (if (group == 0L) 1 else group) * 1_000; group = 0; any = true; i++ }
          w == "millon" || w == "millones" -> {
            val g = total + group
            total = (if (g == 0L) 1 else g) * 1_000_000; group = 0; any = true; i++
          }
          else -> break
        }
      }
      return if (any) (total + group) to (i - from) else null
    }
  }
}
