package com.example.assist

import com.example.context.ScreenContextFlattener
import java.text.Normalizer
import java.util.Locale

/**
 * Insto mira, fase 4 («manos»): pure logic of the numbered marks. What can be acted on, in which order, with which
 * label and risk, and which windows and nodes Insto never touches. No Android types: tested with synthetic trees.
 *
 * Labels are what the target app shows on screen. They are kept in memory only and never logged: [Mark.toString]
 * leaves them out.
 */
enum class MarkType { TAP, TYPE, SCROLL, TOGGLE }

enum class Risk { LOW, MEDIUM, HIGH }

data class Mark(
  val n: Int,
  val type: MarkType,
  val label: String,
  val className: String?,
  val viewId: String?,
  val bounds: UiNode.Box,
  val risk: Risk,
  /** For [MarkType.TOGGLE]: the state when the marks were read. */
  val checked: Boolean = false,
) {
  override fun toString() = "Mark($n, $type, risk=$risk, labelChars=${label.length})"
}

object ScreenMarks {
  const val MAX_MARKS = 30
  /** A live node still is the confirmed mark when each edge moved at most this much. */
  const val BOUNDS_TOLERANCE_PX = 24
  private const val MIN_SIDE_PX = 8

  /** What a node offers, or null when Insto must not or cannot act on it. Password fields are never marked. */
  fun typeOf(node: UiNode): MarkType? = when {
    node.password -> null
    node.editable -> MarkType.TYPE
    node.checkable -> MarkType.TOGGLE
    node.clickable -> MarkType.TAP
    node.scrollable -> MarkType.SCROLL
    else -> null
  }

  /** The node's own label: its text (not a placeholder shown as text), else its description, else its hint. */
  fun ownLabel(node: UiNode): String? {
    val text = node.text?.trim()?.takeIf { it.isNotEmpty() && !node.showingHint }
    return clean(text ?: node.description ?: node.hint ?: node.text?.takeIf { node.showingHint })
  }

  /**
   * Numbered marks of one window, 1..N in the reading order of [ScreenContextFlattener], at most [MAX_MARKS].
   * Only visible, enabled nodes that are clickable, editable, scrollable or checkable; repeats (same type and bounds)
   * and containers that hold another tap, type or toggle target are dropped. A scrollable container is kept: it holds
   * its rows by nature. [obstructions] are Insto's own windows (the compact panel): a node under them is not marked,
   * since its badge could not be seen or touched. A node without its own label takes the first text inside it.
   */
  fun actionables(nodes: List<UiNode>, screen: UiNode.Box? = null, obstructions: List<UiNode.Box> = emptyList()): List<Mark> {
    val candidates = nodes.filter { node ->
      val type = typeOf(node) ?: return@filter false
      node.visible && node.enabled && node.bounds.width >= MIN_SIDE_PX && node.bounds.height >= MIN_SIDE_PX &&
        (screen == null || intersects(screen, node.bounds)) &&
        obstructions.none { it.containsPoint(node.bounds.centerX, node.bounds.centerY) } &&
        (type != MarkType.TYPE || !looksLikePassword(node))
    }
    val distinct = candidates.distinctBy { typeOf(it) to it.bounds }
    val pointLike = distinct.filter { typeOf(it) != MarkType.SCROLL }
    val kept = distinct.filter { node ->
      typeOf(node) == MarkType.SCROLL || pointLike.none { other -> other !== node && other.bounds != node.bounds && node.bounds.contains(other.bounds) }
    }
    val texts = nodes.filter { it.visible && typeOf(it) == null && ownLabel(it) != null }
    val ordered = ScreenContextFlattener.readingOrder(kept, { it.bounds.top }, { it.bounds.left }).take(MAX_MARKS)
    return ordered.mapIndexed { index, node ->
      val type = typeOf(node)!!
      val label = ownLabel(node) ?: ScreenContextFlattener.readingOrder(texts.filter { node.bounds.contains(it.bounds) },
        { it.bounds.top }, { it.bounds.left }).firstNotNullOfOrNull(::ownLabel) ?: ""
      Mark(index + 1, type, label, node.className, node.id, node.bounds, ScreenRisk.classify(label, node.id, type), node.checked)
    }
  }

  /**
   * The mark among [fresh] (read again at execution time) that still is [confirmed]: same type, view id, class and
   * label (a field's label is its own text, which typing changes, so fields skip it) and bounds within
   * [BOUNDS_TOLERANCE_PX]. Null when none or more than one match: «La pantalla cambió».
   */
  fun resolve(confirmed: Mark, fresh: List<Mark>): Mark? = fresh.filter { same(confirmed, it) }.singleOrNull()

  fun same(a: Mark, b: Mark): Boolean =
    a.type == b.type && a.viewId == b.viewId && a.className == b.className &&
      (a.type == MarkType.TYPE || ScreenLabels.normalize(a.label) == ScreenLabels.normalize(b.label)) &&
      close(a.bounds, b.bounds)

  fun close(a: UiNode.Box, b: UiNode.Box, tolerance: Int = BOUNDS_TOLERANCE_PX): Boolean =
    kotlin.math.abs(a.left - b.left) <= tolerance && kotlin.math.abs(a.top - b.top) <= tolerance &&
      kotlin.math.abs(a.right - b.right) <= tolerance && kotlin.math.abs(a.bottom - b.bottom) <= tolerance

  /**
   * A cheap fingerprint of what is visible, to tell whether an action changed the screen. Labels are hashed in memory
   * and never leave this function's caller.
   */
  fun signature(nodes: List<UiNode>): Int =
    nodes.filter { it.visible }.map { Triple(it.text, it.checked, it.bounds) }.hashCode()

  fun intersects(a: UiNode.Box, b: UiNode.Box) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

  /** A field whose id or hint says it is a password, even when the app did not set the password flag. */
  private fun looksLikePassword(node: UiNode): Boolean {
    val words = ScreenLabels.normalize(listOfNotNull(node.id?.substringAfter(":id/"), node.hint, node.description).joinToString(" ")
      .replace('_', ' '))
    return Regex("\\b(?:password|passwd|contrasena|clave|pin|passcode)\\b").containsMatchIn(words)
  }

  private fun clean(value: String?): String? =
    value?.replace(Regex("\\s+"), " ")?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
}

/** Matching what the person said against the labels on screen. Accent- and case-insensitive. */
object ScreenLabels {
  private val stopwords = setOf("el", "la", "los", "las", "de", "del", "en", "un", "una", "al", "boton", "campo", "opcion",
    "casilla", "cuadro", "recuadro", "que", "dice", "se", "llama", "icono", "link", "enlace")

  sealed interface Resolution {
    data class One(val mark: Mark) : Resolution
    data class Many(val marks: List<Mark>) : Resolution
    data object None : Resolution
  }

  fun normalize(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
      .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

  /**
   * The marks whose label is [query]. Exact matches win; without any, every meaningful word of the query must share
   * a stem (four letters, the whole shorter word, or three letters of two long words) with a word of the label: «campo de búsqueda» finds «Buscar».
   * [types] restricts the candidates (only fields for «escribí … en …»).
   */
  fun resolve(query: String, marks: List<Mark>, types: Set<MarkType> = MarkType.entries.toSet()): Resolution {
    val pool = marks.filter { it.type in types && it.label.isNotBlank() }
    val wanted = normalize(query)
    if (wanted.isEmpty()) return Resolution.None
    val exact = pool.filter { normalize(it.label) == wanted }
    val found = exact.ifEmpty {
      val words = wanted.split(' ').filter { it !in stopwords }.ifEmpty { wanted.split(' ') }
      pool.filter { mark ->
        val labelWords = normalize(mark.label).split(' ')
        words.all { word -> labelWords.any { stem(word, it) } }
      }
    }
    return when (found.size) {
      0 -> Resolution.None
      1 -> Resolution.One(found.single())
      else -> Resolution.Many(found)
    }
  }

  private fun stem(a: String, b: String): Boolean {
    if (a == b) return true
    val shared = a.commonPrefixWith(b).length
    // «búsqueda» and «buscar» share only «bus»: two long words may share three letters.
    return shared >= 4 || (shared == minOf(a.length, b.length) && shared >= 3) || (shared >= 3 && minOf(a.length, b.length) >= 6)
  }
}

/** High risk: the step always needs an explicit confirmation, also in «Seguir sin preguntar», and ends a plan. */
object ScreenRisk {
  private val highWords = setOf(
    "enviar", "envia", "envialo", "enviarlo", "envio", "send", "reenviar",
    "pagar", "paga", "pago", "pay", "payment", "abonar",
    "transferir", "transferi", "transferencia", "transfer",
    "comprar", "compra", "compralo", "buy", "purchase", "checkout", "suscribirme", "suscribirse", "subscribe", "contratar",
    "confirmar", "confirma", "confirmo", "confirm",
    "eliminar", "elimina", "delete", "remove", "quitar", "borrar", "borra", "vaciar", "descartar", "discard",
    "aceptar", "acepto", "accept", "agree",
    "permitir", "permiti", "allow", "autorizar", "autorizo",
    "instalar", "instala", "install", "desinstalar", "uninstall", "actualizar",
    "publicar", "publica", "publish", "post", "compartir", "share",
    "logout", "signout", "restablecer", "reset", "formatear", "desvincular", "donar", "firmar",
  )
  private val highPhrases = listOf("cerrar sesion", "log out", "sign out", "salir de la cuenta", "eliminar cuenta")

  fun classify(label: String, viewId: String?, type: MarkType): Risk {
    val id = viewId?.substringAfter(":id/")?.replace(Regex("([a-z])([A-Z])"), "$1 $2")?.replace('_', ' ').orEmpty()
    val text = ScreenLabels.normalize("$label $id")
    val words = text.split(' ').toSet()
    if (words.any { it in highWords } || highPhrases.any { " $it " in " $text " }) return Risk.HIGH
    return if (type == MarkType.TYPE) Risk.MEDIUM else Risk.LOW
  }
}

/**
 * Where Insto never acts, whatever the person asks. Checked when the marks are read and again right before acting.
 * The package names were checked against Android's own: the permission controller is
 * `com.google.android.permissioncontroller` on Google builds (Android 10+) and `com.android.permissioncontroller` on
 * AOSP; the package installer `com.google.android.packageinstaller` / `com.android.packageinstaller` (the latter also
 * held permissions up to Android 9); Google Play's purchase sheet is drawn by the Play Store, `com.android.vending`.
 * Any package whose name contains «permissioncontroller» or «packageinstaller» (OEM variants) is refused too.
 */
object ScreenForbidden {
  val SYSTEM_PACKAGES = setOf(
    "com.android.permissioncontroller", "com.google.android.permissioncontroller",
    "com.android.packageinstaller", "com.google.android.packageinstaller",
    // Settings holds Security and Accessibility on AOSP, Pixel and Samsung alike: refused whole.
    "com.android.settings",
    "com.google.android.marvin.talkback", "com.samsung.accessibility", "com.samsung.android.accessibility.talkback",
    "com.android.vending",
    "com.android.systemui",
  )
  private val fragments = listOf("permissioncontroller", "packageinstaller")

  enum class Reason { NO_WINDOW, OWN_APP, EXCLUDED_APP, SYSTEM_APP, LOCKED, SECURE_WINDOW, SECURE_UNKNOWN, PASSWORD, DISABLED }

  fun systemPackage(packageName: String): Boolean =
    packageName in SYSTEM_PACKAGES || fragments.any { it in packageName.lowercase(Locale.ROOT) }

  /**
   * Null when Insto may act in this window. [secure]: whether the capture reported a protected window (FLAG_SECURE);
   * null when it could not be checked, which also refuses: Insto acts only where it could verify.
   */
  fun window(packageName: String?, ownPackage: String, excluded: Set<String>, locked: Boolean, secure: Boolean?): Reason? = when {
    packageName.isNullOrBlank() -> Reason.NO_WINDOW
    packageName == ownPackage -> Reason.OWN_APP
    locked -> Reason.LOCKED
    systemPackage(packageName) -> Reason.SYSTEM_APP
    packageName in excluded -> Reason.EXCLUDED_APP
    secure == null -> Reason.SECURE_UNKNOWN
    secure -> Reason.SECURE_WINDOW
    else -> null
  }

  /** A node Insto must not act on even if it was marked: a password field. */
  fun node(node: UiNode): Reason? = if (node.password) Reason.PASSWORD else null
}
