package com.example.phone

import android.content.Context
import com.example.speech.VocabularyHints
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reconocimiento musical avanzado (1.57.0), Ajustes › Spotify: [recovery] la recuperación progresiva cuando la
 * búsqueda habitual no convence (catálogo, variantes, unas pocas búsquedas más), [rehear] la segunda escucha del audio
 * original con un prompt musical, y [learning] aprender de las elecciones y correcciones. Todo activado por defecto;
 * apagar uno deja el comportamiento de 1.56.0 en esa parte.
 */
internal data class MusicRecognitionSettings(
  val recovery: Boolean = true,
  val rehear: Boolean = true,
  val learning: Boolean = true,
) {
  companion object {
    val DEFAULT = MusicRecognitionSettings()
    private const val PREFS = "spotify"

    fun read(context: Context): MusicRecognitionSettings = runCatching {
      val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      MusicRecognitionSettings(p.getBoolean("music_recovery", true), p.getBoolean("music_rehear", true), p.getBoolean("music_learning", true))
    }.getOrDefault(DEFAULT)

    fun write(context: Context, settings: MusicRecognitionSettings) {
      context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("music_recovery", settings.recovery).putBoolean("music_rehear", settings.rehear)
        .putBoolean("music_learning", settings.learning).apply()
    }
  }
}

/**
 * El presupuesto de una recuperación (1.57.0), uno solo para todas sus etapas: a lo sumo [MAX_SEARCHES] búsquedas más
 * en Spotify, una segunda escucha y [MILLIS] en total. Ninguna etapa reintenta por su cuenta.
 */
internal class MusicRecoveryBudget(private val clock: () -> Long, private val millis: Long = MILLIS) {
  private val start = clock()
  var searches = 0
    private set
  var rehears = 0
    private set

  fun remaining(): Long = (millis - (clock() - start)).coerceAtLeast(0)
  fun elapsed(): Long = clock() - start
  fun canSearch(): Boolean = searches < MAX_SEARCHES && remaining() > MIN_STEP_MILLIS
  fun canRehear(): Boolean = rehears == 0 && remaining() > REHEAR_MIN_MILLIS
  fun searched() { searches++ }
  fun reheard() { rehears++ }

  companion object {
    const val MAX_SEARCHES = 3
    const val MILLIS = 9_000L
    const val MIN_STEP_MILLIS = 500L
    /** Una segunda escucha necesita al menos esto para valer la pena (Groq tarda ~0,5–2 s en audios cortos). */
    const val REHEAR_MIN_MILLIS = 2_500L
    /** Lo más que se espera a la segunda escucha. */
    const val REHEAR_MILLIS = 6_000L
  }
}

/**
 * Unas pocas formas de escribir lo oído para buscar otra vez (1.57.0): las palabras juntas («portis jed» →
 * «portisjed»), la «c» dura y lo que un hispanohablante escribe de un nombre en inglés («jed» → «head», «de» → «the»).
 * Solo sirven para traer resultados: cada resultado se sigue juzgando contra lo oído de verdad.
 */
internal object MusicVariants {
  const val MAX = 2

  fun of(heard: String): List<String> {
    val folded = MusicPhonetics.fold(heard)
    val words = folded.split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val english = words.mapIndexed { i, w ->
      when {
        i == 0 && words.size > 1 && w in setOf("de", "di", "da") -> "the"
        w == "jed" -> "head"
        w.endsWith("jed") && w.length > 4 -> w.dropLast(3) + "head"
        else -> w
      }
    }.let { list ->
      // «portis head» → «portishead»: el sufijo inglés va pegado a la palabra de antes.
      val out = mutableListOf<String>()
      for (w in list) if (w == "head" && out.isNotEmpty()) out[out.size - 1] = out.last() + w else out += w
      out.joinToString(" ")
    }
    val joined = words.takeIf { it.size in 2..3 && it.all { w -> w.length <= 6 } }?.joinToString("")
    val hardC = folded.replace(Regex("c(?![h])"), "k").takeIf { it != folded }
    return listOfNotNull(english, joined, hardC).filter { it != folded && it.isNotBlank() }.distinct().take(MAX)
  }
}

/**
 * El prompt de la segunda escucha (1.57.0): corto, solo con nombres reales que podrían ser lo pedido (los resultados
 * más parecidos, el catálogo y los alias confirmados), nunca lo mal oído, y dentro de [MAX_TOKENS] estimados. No
 * reemplaza al prompt general: solo se manda en esta segunda transcripción.
 */
internal object MusicRehearPrompt {
  const val MAX_NAMES = 8
  const val MAX_TOKENS = 110
  private const val INTRO = "Pedido de música en Spotify. Nombres posibles: "

  /** Una referencia: el nombre canónico y cuánto pesa (similitud con lo oído, confirmación, peso personal). */
  data class Reference(val name: String, val similarity: Double, val confirmed: Boolean = false, val personal: Double = 0.0) {
    val priority: Double get() = similarity + (if (confirmed) 0.1 else 0.0) + 0.05 * personal
  }

  /**
   * The names of a prompt made by [build], for a recognizer that takes a vocabulary list instead of a text prompt
   * (Gemini Transcribe 1's `custom_vocabulary`). Empty for any other text.
   */
  fun names(prompt: String): List<String> {
    if (!prompt.startsWith(INTRO)) return emptyList()
    return prompt.removePrefix(INTRO).removeSuffix(".").split(", ").map { it.trim() }.filter { it.isNotEmpty() }
  }

  fun build(references: List<Reference>): String? {
    val names = references.filter { it.name.isNotBlank() }
      .sortedByDescending { it.priority }
      .distinctBy { MusicPhonetics.fold(it.name) }
      .take(MAX_NAMES)
    val out = StringBuilder(INTRO)
    var added = 0
    for (r in names) {
      val term = r.name.replace(Regex("[\\p{Cc}\\p{Cf}\\s]+"), " ").trim().take(60)
      if (term.isEmpty()) continue
      val next = out.toString() + (if (added == 0) "" else ", ") + term
      if (VocabularyHints.estimateTokens("$next.") > MAX_TOKENS) break
      if (added > 0) out.append(", ")
      out.append(term)
      added++
    }
    return if (added == 0) null else "$out."
  }
}

/** Lo que dio una segunda escucha: el texto, el modelo usado y cuánto tardó; o por qué no hubo ([failure]). */
internal data class MusicRehearing(val text: String?, val model: String?, val millis: Long, val failure: String? = null)

/**
 * La segunda escucha propiamente dicha: transcribe [file] con [prompt]. La pone Android (Groq, con el modelo y el
 * idioma de la persona y el circuito de Groq); en las pruebas, un doble.
 */
internal fun interface MusicRehearer {
  suspend fun rehear(file: File, prompt: String): MusicRehearing
}

/**
 * El audio original de un pedido de música hablado, prestado a la resolución (1.57.0). El panel lo ofrece cuando
 * admite un pedido de música por voz ([offer]); [SpotifyService] lo pide una sola vez, para ese mismo pedido
 * ([rehear]). Es una copia (un enlace duro cuando se puede) en la caché privada de la app que vive a lo sumo
 * [TTL_MILLIS], se borra al usarse, al empezar otra sesión de voz ([revoke]) o al vencer; nunca se reutiliza para otro
 * pedido ni otra sesión. Un pedido escrito no ofrece audio: entonces no hay segunda escucha.
 */
internal object MusicAudio {
  const val TTL_MILLIS = 90_000L

  private class Lease(val session: Long, val command: PhoneCommand.MusicSearch, val file: File, val at: Long, val rehearer: MusicRehearer)

  private var lease: Lease? = null
  @Volatile internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

  /**
   * Presta [source] para [command] de la sesión [session], copiándolo a [dir] con [link] (un enlace duro en Android;
   * si no se puede, una copia). Reemplaza y borra cualquier préstamo anterior.
   */
  fun offer(session: Long, command: PhoneCommand.MusicSearch, source: File?, dir: File, rehearer: MusicRehearer,
    link: (File, File) -> Boolean = { _, _ -> false }) {
    revoke()
    if (source == null || !source.isFile || source.length() == 0L) return
    val copy = runCatching {
      dir.mkdirs()
      dir.listFiles()?.forEach { it.delete() }
      val target = File(dir, "music-$session.m4a")
      if (!runCatching { link(source, target) }.getOrDefault(false)) source.copyTo(target, overwrite = true)
      target
    }.getOrNull() ?: return
    synchronized(this) { lease = Lease(session, command, copy, clock(), rehearer) }
  }

  /** Termina cualquier préstamo y borra su copia: otra sesión de voz, el panel que se cierra. */
  fun revoke() {
    val old = synchronized(this) { lease.also { lease = null } }
    old?.file?.delete()
  }

  /** El pedido [command] terminó de resolverse: su audio, si quedó sin usar, ya no sirve. */
  fun release(command: PhoneCommand.MusicSearch) {
    val old = synchronized(this) { lease?.takeIf { it.command == command }?.also { lease = null } }
    old?.file?.delete()
  }

  /** Hay audio prestado para [command] (sin consumirlo). */
  fun available(command: PhoneCommand.MusicSearch): Boolean = synchronized(this) {
    lease?.takeIf { it.command == command && clock() - it.at <= TTL_MILLIS && it.file.isFile } != null
  }

  /**
   * La segunda escucha de [command], una sola vez: el préstamo se consume al empezar (aunque falle) y la copia se borra
   * al terminar. Null si no hay audio de este pedido (escrito, vencido, de otra sesión o ya usado).
   */
  suspend fun rehear(command: PhoneCommand.MusicSearch, prompt: String, timeoutMillis: Long): MusicRehearing? {
    val taken = synchronized(this) {
      lease?.takeIf { it.command == command }?.also { lease = null }
    } ?: return null
    try {
      if (clock() - taken.at > TTL_MILLIS || !taken.file.isFile) return null
      return withTimeoutOrNull(timeoutMillis) { taken.rehearer.rehear(taken.file, prompt) }
        ?: MusicRehearing(null, null, timeoutMillis, "timeout")
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return MusicRehearing(null, null, 0, "error")
    } finally {
      taken.file.delete()
    }
  }
}

/**
 * Cómo se juzga una opción de la recuperación (1.57.0): siempre contra lo oído en el pedido ([against]), nunca contra
 * la variante con la que se buscó; y la segunda escucha suma ([supported]) solo hasta [SECOND_SUPPORT] por encima de lo
 * que la primera ya respaldaba, para que un nombre del prompt que Whisper repitió sin haberlo oído no gane solo.
 */
internal object MusicJudge {
  const val SECOND_SUPPORT = 0.3

  fun against(command: PhoneCommand.MusicSearch, c: MusicCandidate, origin: MusicOrigin = c.origin): MusicCandidate {
    val heard = MusicNameResolver.heardName(command)
    val artists = listOfNotNull(c.link.artist?.takeIf { it.isNotBlank() })
    return when {
      c.link.uri.startsWith("spotify:artist:") || c.link.uri.startsWith("spotify:playlist:") ->
        MusicScoring.named(heard, c.link, c.personal, c.popularity, origin)
      command.kind == MusicKind.AUTO -> MusicScoring.loose(heard, c.link, artists, c.personal, c.popularity, origin)
      else -> MusicScoring.titled(heard, command.artist?.takeIf { command.kind == MusicKind.TRACK || command.kind == MusicKind.ALBUM },
        c.link, artists, c.personal, c.popularity, origin)
    }
  }

  /**
   * [c] juzgada con lo oído la primera vez ([first]) y, si hubo, la segunda ([second]): la similitud es la mejor de las
   * dos, pero la segunda no puede pasar de la primera más [SECOND_SUPPORT]. Un nombre exacto solo en la segunda
   * escucha cuenta como exacto si la primera ya se le parecía un poco (≥ 0,6).
   */
  fun supported(first: PhoneCommand.MusicSearch, second: PhoneCommand.MusicSearch?, c: MusicCandidate): MusicCandidate {
    val one = against(first, c)
    if (second == null) return one
    val two = against(second, c)
    val lifted = minOf(two.similarity, one.similarity + SECOND_SUPPORT)
    if (lifted <= one.similarity) return one
    val exact = one.exact || (two.exact && one.similarity >= 0.6)
    return MusicScoring.candidate(c.link, lifted, maxOf(one.textual, two.textual), exact, c.personal, c.popularity, MusicOrigin.REHEARD)
  }
}

/**
 * La segunda hipótesis (1.57.0): de lo que Whisper oyó la segunda vez se toma solo el nombre (y el artista, si el
 * pedido lo tenía); el tipo de pedido, la app y la acción quedan los de la primera. Null si no se entiende como un
 * pedido de música o si dice lo mismo que la primera.
 */
internal object MusicSecondHearing {
  fun command(first: PhoneCommand.MusicSearch, text: String?): PhoneCommand.MusicSearch? {
    if (text.isNullOrBlank()) return null
    val parsed = (runCatching { PhoneCommandParser().parse(text) }.getOrNull() as? PhoneRoute.Local)?.command as? PhoneCommand.MusicSearch
      ?: return null
    val name = MusicNameResolver.heardName(parsed).takeIf { it.isNotBlank() } ?: return null
    var second = MusicNameResolver.withName(first, name)
    val artist = parsed.artist?.takeIf { it.isNotBlank() }
    if (artist != null && first.artist != null && (first.kind == MusicKind.TRACK || first.kind == MusicKind.ALBUM))
      second = MusicNameResolver.withArtist(second, artist)
    return second.takeIf { it != first && MusicPhonetics.fold(MusicNameResolver.heardName(it) + " " + it.artist.orEmpty()) !=
      MusicPhonetics.fold(MusicNameResolver.heardName(first) + " " + first.artist.orEmpty()) }
  }
}
