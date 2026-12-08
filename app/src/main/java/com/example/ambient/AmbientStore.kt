package com.example.ambient

import android.content.Context
import com.example.BackgroundScope
import com.example.phone.DurableFiles
import com.example.phone.HabitSuggestions
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.launch

/**
 * Where Ambient's learning lives (1.47.0): [AmbientModel.State] in `noBackupFilesDir` ([STATE_FILE], keys, times and
 * tags only; never in a backup or a log), read once per process and written atomically. Every entry point is safe to
 * call from any thread and never throws; the work happens in [BackgroundScope].
 *
 * Its switch is «Sugerencias según tus hábitos»: off, nothing is learned or shown ([setEnabled] mirrors it here, so the
 * journal's hook needs no DataStore read). «Reiniciar aprendizaje» ([reset]) deletes the file; «No sugerir esto»
 * stays, as the person chose it.
 */
object AmbientStore {
  const val STATE_FILE = "ambient-state.json"
  private const val PREFS = "ambient"
  /** Ignored suggestions are flushed with the next write, or after this long. */
  private const val FLUSH_MILLIS = 10 * 60_000L

  private val lock = Any()
  @Volatile private var cached: AmbientModel.State? = null
  private var dirtySince = 0L
  /** Suggestions accepted lately (key → when), to tell the action they start apart from a habit. */
  private val accepted = ConcurrentHashMap<String, Long>()
  /** The executions already learned, so a later check of the same one does not count twice. */
  private val seen = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 64
  }
  private var lastShown: Set<String> = emptySet()
  private val usedSinceShown = HashSet<String>()

  /** Changes with «Reiniciar aprendizaje», so the panel's cache does not outlive it. */
  @Volatile var generation = 0
    private set

  /** Tests use their own clock. */
  internal var clock: () -> Long = System::currentTimeMillis

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, STATE_FILE)
  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun enabled(context: Context): Boolean = runCatching { prefs(context).getBoolean("enabled", true) }.getOrDefault(false)

  /** Mirrors «Sugerencias según tus hábitos»; off also forgets what is pending in memory. */
  fun setEnabled(context: Context, on: Boolean) {
    runCatching {
      if (prefs(context).getBoolean("enabled", true) != on) prefs(context).edit().putBoolean("enabled", on).apply()
    }
    if (!on) synchronized(lock) { accepted.clear(); lastShown = emptySet(); usedSinceShown.clear() }
  }

  fun state(context: Context): AmbientModel.State = synchronized(lock) {
    cached ?: runCatching {
      AmbientModel.prune(DurableFiles.readOrSetAside(file(context), AmbientModel.State(), AmbientModel::decode), clock())
    }.getOrDefault(AmbientModel.State()).also { cached = it }
  }

  /** How many actions it knows, for Ajustes. */
  fun learnedCount(context: Context): Int = runCatching { state(context).keys.count { it.value.observations.isNotEmpty() } }.getOrDefault(0)

  private fun update(context: Context, flush: Boolean = true, change: (AmbientModel.State) -> AmbientModel.State) {
    runCatching {
      synchronized(lock) {
        val next = change(state(context))
        cached = next
        val now = clock()
        if (flush || dirtySince != 0L && now - dirtySince >= FLUSH_MILLIS) {
          DurableFiles.writeAtomically(file(context), AmbientModel.encode(next))
          dirtySince = 0L
        } else if (dirtySince == 0L) dirtySince = now
      }
    }
  }

  /** «Reiniciar aprendizaje»: everything learned and its feedback, gone. */
  fun reset(context: Context) = runCatching {
    synchronized(lock) {
      cached = AmbientModel.State()
      generation++
      dirtySince = 0L
      accepted.clear(); seen.clear(); lastShown = emptySet(); usedSinceShown.clear()
      DurableFiles.delete(file(context))
    }
    LocalCounters.add(LocalCounters.Key.AMBIENT_RESET)
  }.isSuccess

  /**
   * A panel action ended ([com.example.phone.PanelHistory.record]). Only what the suggestions can offer is learned,
   * and only when it finished; within [AmbientModel.SUGGESTED_WINDOW_MILLIS] of accepting its suggestion it is that
   * suggestion's ([AmbientModel.Origin.SUGGESTED]), never evidence of a habit.
   */
  fun recorded(context: Context, executionId: String, command: PhoneCommand, at: Long, finished: Boolean) {
    if (!finished || !runCatching { HabitSuggestions.eligible(command) }.getOrDefault(false)) return
    val app = context.applicationContext
    if (!enabled(app)) return
    synchronized(lock) { if (seen.put(executionId, true) != null) return }
    BackgroundScope.scope.launch {
      runCatching {
        val key = HabitSuggestions.key(command)
        if (fromContext[key]?.let { at - it in 0..AmbientModel.SUGGESTED_WINDOW_MILLIS } == true) return@runCatching
        val origin = accepted[key]?.takeIf { at - it in 0..AmbientModel.SUGGESTED_WINDOW_MILLIS }
          ?.let { AmbientModel.Origin.SUGGESTED } ?: AmbientModel.Origin.SPONTANEOUS
        val circumstances = AmbientSignals.full(app, at)
        update(app) { AmbientModel.observe(it, key, at, circumstances.tags, origin) }
        LocalCounters.add(if (origin == AmbientModel.Origin.SPONTANEOUS) LocalCounters.Key.AMBIENT_LEARNED
          else LocalCounters.Key.AMBIENT_FROM_SUGGESTION)
      }
    }
  }

  /** Proposals from Insto Context (key → when): what the person showed is not a habit, nothing of it is learned. */
  private val fromContext = ConcurrentHashMap<String, Long>()

  /** Context proposed [command]: its execution in the next minutes is not learned. */
  fun fromContext(command: PhoneCommand) {
    runCatching { fromContext[HabitSuggestions.key(command)] = clock() }
  }

  /** A chip was used. */
  fun accept(context: Context, key: String) {
    val now = clock()
    accepted[key] = now
    synchronized(lock) { usedSinceShown += key }
    update(context) { AmbientModel.accept(it, key, now) }
  }

  /** «Ahora no» or «No sugerir esto»: negative evidence; [snooze] hides it for the next hours. */
  fun dismiss(context: Context, key: String, snooze: Boolean) {
    val now = clock()
    synchronized(lock) { usedSinceShown += key }
    update(context) { AmbientModel.dismiss(it, key, now, snooze) }
  }

  /**
   * The panel shows [keys]: what the previous panel showed and was left alone counts, weakly, against it. Kept in
   * memory and written with the next write (or after [FLUSH_MILLIS]): opening the panel does not write each time.
   */
  fun shown(context: Context, keys: Collection<String>) {
    val ignored = synchronized(lock) {
      val left = lastShown - usedSinceShown
      lastShown = keys.toSet(); usedSinceShown.clear()
      left
    }
    if (ignored.isNotEmpty()) update(context, flush = false) { AmbientModel.ignore(it, ignored, clock()) }
  }

  /** Tests start clean. */
  internal fun forgetForTest() = synchronized(lock) {
    cached = null; dirtySince = 0L; accepted.clear(); seen.clear(); lastShown = emptySet(); usedSinceShown.clear()
  }
}
