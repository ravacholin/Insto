package com.example.phone

import java.util.Locale

/**
 * Spotify Playback Reliability (1.56.0), the pure part: which Spotify Connect device a request may use, how long and
 * how often Insto waits for Spotify to announce one after opening it, the stages a request goes through and the few
 * things kept in process memory (the content of a failed request for «Reintentar», a hint of this phone's device).
 * [SpotifyService] runs the requests; [SpotifyPlayerHost] is what it needs from Android.
 */

/** What happened when Insto asked Android to open Spotify. Only [STARTED] lets the request wait for a player. */
internal enum class SpotifyLaunch(val code: String) {
  STARTED("started"),
  /** No launcher was given (tests, on-demand checks): nothing can be opened. */
  UNAVAILABLE("unavailable"),
  /** The request stopped being current (panel closed, another request) before Spotify was opened. */
  CANCELLED("cancelled"),
  /** Insto is not in the foreground: Android blocks starting another app's activity from the background. */
  BACKGROUND("background"),
  LOCKED("locked"),
  NOT_INSTALLED("not_installed"),
  /** `startActivity` threw: Android refused it. */
  REFUSED("refused");

  /** The failure a request reports when it needed Spotify open and could not open it. */
  val problem: SpotifyProblem get() = when (this) {
    STARTED, UNAVAILABLE -> SpotifyProblem.NO_DEVICE
    LOCKED -> SpotifyProblem.LOCKED
    NOT_INSTALLED -> SpotifyProblem.NOT_INSTALLED
    CANCELLED, BACKGROUND, REFUSED -> SpotifyProblem.LAUNCH_BLOCKED
  }
}

/** The intermediate states worth showing on the card while a request runs. One line each, never a verdict. */
internal enum class SpotifyProgress(val text: String) {
  SEARCHING("Buscando en Spotify…"),
  PREPARING("Preparando el reproductor…"),
  WAITING("Esperando que Spotify esté disponible…"),
  RECOVERING("Recuperando la reproducción…"),
  PLAYING("Reproduciendo…"),
}

/**
 * What [SpotifyService] needs from Android. Everything has a harmless default: without a host nothing is opened, no
 * local evidence is known and waits are plain pauses.
 */
internal interface SpotifyPlayerHost {
  /** Opens Spotify, only if Android allows it from here. Returning [SpotifyLaunch.STARTED] is not «Spotify is ready». */
  suspend fun launch(): SpotifyLaunch = SpotifyLaunch.UNAVAILABLE

  /** Names this phone may carry in Spotify Connect (model, device name), compared folded. Never exported. */
  fun localNames(): Set<String> = emptySet()

  /** Whether Spotify has a media session on this phone now (its process runs); null when it cannot be read. */
  fun localSession(): Boolean? = null

  /** Android's signal that Spotify's local session changed, to end a wait early; null: plain pauses. */
  fun watch(onChange: () -> Unit): AutoCloseable? = null

  fun progress(step: SpotifyProgress) {}

  companion object {
    val NONE = object : SpotifyPlayerHost {}

    /** The old contract (a launcher that returns whether Android accepted it), kept for callers and tests. */
    fun of(launchPlayer: suspend () -> Boolean) = object : SpotifyPlayerHost {
      override suspend fun launch() = if (launchPlayer()) SpotifyLaunch.STARTED else SpotifyLaunch.UNAVAILABLE
    }
  }
}

/**
 * The ten stages of a request, in order. The attempt keeps the last one reached and, when it fails, the one it failed
 * in: «Spotify opened and never announced a player» and «Spotify refused the order» are different diagnoses.
 */
internal enum class SpotifyPhase(val label: String) {
  INTERPRETED("orden interpretada"), CONTENT("contenido identificado"), PREPARING("preparación del reproductor"),
  LAUNCH_REQUESTED("apertura de Spotify solicitada"), DEVICE_AVAILABLE("dispositivo disponible"),
  SENT("orden enviada"), ACCEPTED("orden aceptada"), STARTED("reproducción iniciada"),
  CONFIRMED("contenido confirmado"), RESULT("resultado final");

  companion object {
    fun of(name: String?) = entries.firstOrNull { it.name == name }
  }
}

/** The timings. All measured on a monotonic clock, HTTP latency included. */
internal object SpotifyTiming {
  /**
   * After the content is known: device, start-up, write, one recovery and the check, all inside this. A request never
   * adds each stage's maximum: each wait takes what is left.
   */
  const val PLAYBACK_MILLIS = 30_000L
  /** From the moment Android accepted opening Spotify until a player is announced: a cold start on a slow network. */
  const val STARTUP_MILLIS = 15_000L
  /** Kept free at the end of a start-up wait for the write and its check. */
  const val RESERVE_MILLIS = 4_000L
  /** A recovery is only tried when, beyond [RESERVE_MILLIS], at least this much is left to wait for the player. */
  const val MIN_RECOVERY_MILLIS = 3_000L
  /** A recovery after a refused write waits at most this long for the player to come back. */
  const val RECOVERY_MILLIS = 8_000L
  /** A device id already listed before the launch is trusted only after this long (or once Spotify's session exists). */
  const val SETTLE_MILLIS = 1_500L
  /** A device listing read while the content was being resolved is reused while it is this fresh. */
  const val PROBE_FRESH_MILLIS = 2_500L
  /** The check after an accepted write: Spotify accepts before it plays, longer after a cold start. */
  const val VERIFY_WARM_MILLIS = 4_000L
  const val VERIFY_COLD_MILLIS = 8_000L
  /** After this long without a player, the card says Insto is waiting for Spotify. */
  const val WAITING_NOTICE_MILLIS = 1_200L

  private val startup = longArrayOf(250, 400, 600, 900, 1_200, 1_500)
  private val verify = longArrayOf(0, 300, 500, 800, 1_000, 1_200, 1_500)

  /** The pause before the [index]-th look for a player: short at first, then every 1.5 s. Never a busy loop. */
  fun startupPause(index: Int): Long = startup[index.coerceIn(0, startup.lastIndex)]

  /** The pause before the [index]-th read of the player after the write. */
  fun verifyPause(index: Int): Long = verify[index.coerceIn(0, verify.lastIndex)]
}

/** A deadline on the service's monotonic clock. */
internal class SpotifyBudget(private val clock: () -> Long, millis: Long) {
  val deadline = clock() + millis
  fun remaining(): Long = deadline - clock()
}

/**
 * Which Spotify Connect device a request may use. An active device is the user's choice and is kept (even a remote
 * one); without one, only a device that is, with some evidence, this phone receives the order; anything else (a
 * computer, a TV, a speaker, another phone, several devices) is never chosen silently: Insto opens Spotify on this
 * phone instead, or reports it.
 */
internal object SpotifyTargets {
  sealed interface Choice {
    data class Use(val device: SpotifyDevice) : Choice
    data class Restricted(val device: SpotifyDevice) : Choice
    /** Several devices could be the one: whichever Insto chose could be wrong. */
    data object Ambiguous : Choice
    /** Nothing usable now; [play] requests open Spotify on this phone. [others]: controllable devices not chosen. */
    data class Launch(val others: Int) : Choice
  }

  /** What is known about whether a device is this phone. */
  enum class Evidence { LOCAL, FOREIGN, UNKNOWN }

  fun canControl(device: SpotifyDevice) = !device.restricted && device.id.isNotBlank()

  /** A device type that may be this phone. Old responses without a type keep the old behavior. */
  fun phoneLike(device: SpotifyDevice) = device.type.isBlank() || device.type.equals("Smartphone", ignoreCase = true)

  fun fold(name: String) = name.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

  /**
   * LOCAL: the hint of an earlier success here, or this phone's own name. FOREIGN: not a phone, or a phone whose name is
   * not one of this phone's (when they are known). UNKNOWN: a phone nothing more is known about.
   */
  fun evidence(device: SpotifyDevice, names: Set<String>, hint: String?): Evidence = when {
    !phoneLike(device) -> Evidence.FOREIGN
    device.id == hint -> Evidence.LOCAL
    device.name.isNotBlank() && names.isNotEmpty() -> if (fold(device.name) in names) Evidence.LOCAL else Evidence.FOREIGN
    else -> Evidence.UNKNOWN
  }

  /** Before anything is opened. */
  fun choose(devices: List<SpotifyDevice>, play: Boolean, evidence: (SpotifyDevice) -> Evidence): Choice {
    val active = devices.filter(SpotifyDevice::active)
    if (active.size > 1) return Choice.Ambiguous
    active.singleOrNull()?.let { return if (canControl(it)) Choice.Use(it) else Choice.Restricted(it) }
    val candidates = devices.filter(::canControl).distinctBy(SpotifyDevice::id)
    if (!play) return Choice.Launch(candidates.size)
    val locals = candidates.filter { evidence(it) == Evidence.LOCAL }
    if (locals.size == 1) return Choice.Use(locals.single())
    // One phone nothing contradicts: as before 1.56.0, it is started by id. A computer, a TV or another phone is not.
    val unknown = candidates.filter { evidence(it) == Evidence.UNKNOWN }
    if (locals.isEmpty() && unknown.size == 1) return Choice.Use(unknown.single())
    return Choice.Launch(candidates.size)
  }

  /**
   * While waiting after Insto opened Spotify: this phone's player. A device that was not listed before ([known])
   * appeared because of the launch; a listed one counts only with this phone's evidence, or, if it is the device the
   * request just used ([trusted]), once it is active again or [settled]. A device that became active elsewhere is never
   * taken over. Null: keep waiting.
   */
  fun afterLaunch(devices: List<SpotifyDevice>, known: Set<String>, trusted: Set<String>, settled: Boolean,
    evidence: (SpotifyDevice) -> Evidence): Choice? {
    val ours = devices.filter {
      val seen = evidence(it)
      seen != Evidence.FOREIGN && (it.id !in known || seen == Evidence.LOCAL || it.id in trusted && (it.active || settled))
    }.distinctBy(SpotifyDevice::id)
    if (ours.isEmpty()) return null
    val pick = ours.singleOrNull()
      ?: ours.filter(SpotifyDevice::active).singleOrNull()
      ?: ours.filter { evidence(it) == Evidence.LOCAL }.singleOrNull()
      ?: ours.filter { it.id !in known }.singleOrNull()
      ?: return Choice.Ambiguous
    return if (canControl(pick)) Choice.Use(pick) else Choice.Restricted(pick)
  }
}

/**
 * The content of a request that was resolved and then could not be played (no player yet, Android refused to open
 * Spotify, a network error): «Reintentar», or the same phrase again within [TTL_MILLIS], plays exactly that content
 * without searching or asking again. Consumed once; process memory only; dropped by «No era esto».
 */
internal object SpotifyRetryMemory {
  const val TTL_MILLIS = 3 * 60_000L

  private data class Kept(val key: String, val link: SpotifyLink, val at: Long)
  @Volatile private var kept: Kept? = null

  fun key(music: PhoneCommand.MusicSearch) = "${music.kind.name}|${MusicAliases.keyOf(MusicNameResolver.heardName(music))}"

  fun remember(music: PhoneCommand.MusicSearch, link: SpotifyLink, now: Long = System.nanoTime() / 1_000_000) {
    kept = Kept(key(music), link, now)
  }

  @Synchronized fun take(music: PhoneCommand.MusicSearch, now: Long = System.nanoTime() / 1_000_000): SpotifyLink? {
    val k = kept ?: return null
    if (now - k.at > TTL_MILLIS || now < k.at) { kept = null; return null }
    if (k.key != key(music)) return null
    kept = null
    return k.link
  }

  fun clear() { kept = null }
}

/**
 * The Spotify Connect id of this phone's player, learnt only from strong evidence (a device that appeared right after
 * Insto opened Spotify, and then played what was asked). A hint for a few hours, never the truth: Spotify may change
 * the id, and a hint never makes Insto pick a device that is not phone-like. Process memory only.
 */
internal object SpotifyDeviceHint {
  const val TTL_MILLIS = 6 * 60 * 60_000L

  private data class Hint(val id: String, val at: Long)
  @Volatile private var hint: Hint? = null

  fun get(now: Long = System.nanoTime() / 1_000_000): String? = hint?.takeIf { now - it.at in 0..TTL_MILLIS }?.id

  fun learn(id: String, now: Long = System.nanoTime() / 1_000_000) { if (id.isNotBlank()) hint = Hint(id, now) }

  fun clear() { hint = null }
}
