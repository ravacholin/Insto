package com.example.phone

/**
 * Control de medios (1.45.0), read on the phone and never by a model: «pausá la música», «pará la música» (stop), «seguí», «poné play»,
 * «siguiente», «anterior», «adelantá 30 segundos», «atrasá diez segundos», «¿qué está sonando?» and «poné lo que
 * estaba escuchando». Reads the canonical request ([PhoneCommandParser.canonicalRequest]: lowercase, no accents, the
 * verb folded). Whole phrases only: anything else returns null and goes on to the rest of the grammar.
 */
internal object MediaCommandParser {
  private const val WHAT = "(?:(?:la|el|esta|este) )?(?:musica|cancion|tema|reproduccion|audio|podcast|pista)"

  private val pause = Regex("^(?:pausa|frena|pausar)(?: $WHAT)?$")
  /** «Pará la música» is a stop, as in the catalog's media_stop; the session falls back to pause when it cannot stop. */
  private val stop = Regex("^(?:para|parar|detene|detener)(?: $WHAT)?$")
  private val play = Regex("^(?:segui|seguir|segui con (?:la musica|el tema|la cancion)|pone play|dale play|play|" +
    "reanuda|continua|continua con (?:la musica|el tema)|reanuda $WHAT|segui $WHAT)$")
  private val next = Regex("^(?:(?:pasa|pone|salta|anda)(?: (?:a la|al|a))? )?(?:siguiente|proxima|proximo)(?: (?:cancion|tema|pista))?$|" +
    "^(?:salta|saltea|pasa) $WHAT$")
  private val previous = Regex("^(?:(?:volve|pasa|pone|anda)(?: (?:a la|al|a))? )?anterior(?: (?:cancion|tema|pista))?$|" +
    "^(?:la |el )?(?:cancion|tema|pista) anterior$")
  private val forward = Regex("^(?:adelanta|adelantale|avanza|adelantar|avanzar)(?: $WHAT)? (${CommandDuration.PATTERN})$")
  private val back = Regex("^(?:atrasa|atrasale|retrocede|rebobina|volve|atrasar|retroceder)(?: $WHAT)?(?: para atras)? (${CommandDuration.PATTERN})$")
  private val status = Regex("^(?:que (?:esta sonando|suena|estoy escuchando|cancion (?:es esta|esta sonando|suena|es)|tema (?:es este|esta sonando|suena))|" +
    "quien canta(?: esto| esta cancion)?|que es esto que suena)$")
  /**
   * 1.50.0: «reanudá Spotify», «seguí con la música en YouTube»: the named app's session continues (PLAY on it), never
   * another app's and never a new title.
   */
  private val playApp = Regex("^(?:reanuda|segui|continua|retoma)(?: con)?(?: (?:la musica|la reproduccion|el tema|la cancion)(?: de| en)?)? (spotify|youtube)$")
  // «Seguí con lo que estaba escuchando» continues the current session (PLAY), so it is not a resume of the last app.
  private val resume = Regex("^(?:pone|volve a poner|retoma|pone de nuevo) lo que (?:estaba|estuve|estabamos) escuchando$")

  /** At most an hour each way; a seek of 0 is no seek. */
  const val MAX_SEEK_SECONDS = 3600

  fun parse(s: String): PhoneRoute? {
    fun media(op: MediaOp, seconds: Int = 0) = PhoneRoute.Local(PhoneCommand.Media(op, seconds = seconds))
    val text = s.trim()
    if (text.isEmpty()) return null
    if (resume.matches(text)) return media(MediaOp.RESUME_LAST)
    if (status.matches(text)) return media(MediaOp.STATUS)
    if (pause.matches(text)) return media(MediaOp.PAUSE)
    if (stop.matches(text)) return media(MediaOp.STOP)
    if (play.matches(text)) return media(MediaOp.PLAY)
    playApp.matchEntire(text)?.let { m ->
      val app = MediaApp.entries.first { it.label.equals(m.groupValues[1], ignoreCase = true) }
      return PhoneRoute.Local(PhoneCommand.Media(MediaOp.PLAY, app.packageName))
    }
    if (next.matches(text)) return media(MediaOp.NEXT)
    if (previous.matches(text)) return media(MediaOp.PREVIOUS)
    forward.matchEntire(text)?.let { return seek(MediaOp.SEEK_FORWARD, it.groupValues[1]) }
    back.matchEntire(text)?.let { return seek(MediaOp.SEEK_BACK, it.groupValues[1]) }
    return null
  }

  private fun seek(op: MediaOp, duration: String): PhoneRoute {
    val seconds = CommandDuration.seconds(duration)
      ?: return PhoneRoute.Clarify("¿Cuántos segundos? Por ejemplo, treinta segundos.", "media_seek")
    if (seconds !in 1..MAX_SEEK_SECONDS) return PhoneRoute.Unsupported("Indicá entre un segundo y una hora.")
    return PhoneRoute.Local(PhoneCommand.Media(op, seconds = seconds))
  }

  /** The position after a seek of [seconds] from [positionMillis], kept inside the track ([durationMillis] ≤ 0: unknown). */
  fun target(positionMillis: Long, durationMillis: Long, op: MediaOp, seconds: Int): Long {
    val delta = seconds * 1000L * if (op == MediaOp.SEEK_BACK) -1 else 1
    val moved = (positionMillis + delta).coerceAtLeast(0L)
    return if (durationMillis > 0) moved.coerceAtMost((durationMillis - 1000L).coerceAtLeast(0L)) else moved
  }

  /** The position now, from the last report: [position] at [updatedAt] (elapsed realtime) moving at [speed]. */
  fun position(position: Long, updatedAt: Long, speed: Float, playing: Boolean, now: Long): Long =
    if (!playing || updatedAt <= 0) position else position + ((now - updatedAt) * speed).toLong()

  /** What «Deshacer» does after a pause or a play: the opposite. Null for anything else. */
  fun opposite(op: MediaOp): MediaOp? = when (op) {
    MediaOp.PAUSE, MediaOp.STOP -> MediaOp.PLAY
    MediaOp.PLAY, MediaOp.RESUME_LAST -> MediaOp.PAUSE
    else -> null
  }

  /** The Android media key for the operations that work without notification access ([AudioManager] fallback). */
  fun keyCode(op: MediaOp): Int? = when (op) {
    MediaOp.PLAY, MediaOp.RESUME_LAST -> 126 // KEYCODE_MEDIA_PLAY
    MediaOp.PAUSE -> 127 // KEYCODE_MEDIA_PAUSE
    MediaOp.STOP -> 86 // KEYCODE_MEDIA_STOP
    MediaOp.NEXT -> 87 // KEYCODE_MEDIA_NEXT
    MediaOp.PREVIOUS -> 88 // KEYCODE_MEDIA_PREVIOUS
    else -> null
  }
}

/** What the live media card shows (1.45.0): the app, the track and what its buttons can do. */
data class MediaSnapshot(
  val packageName: String,
  val app: String,
  val title: String?,
  val artist: String?,
  val playing: Boolean,
  val canPrevious: Boolean = true,
  val canNext: Boolean = true,
) {
  /** «Título · Artista», or the app alone. */
  val line: String get() = listOfNotNull(title?.takeIf { it.isNotBlank() }, artist?.takeIf { it.isNotBlank() })
    .joinToString(" · ").ifBlank { app }
}
