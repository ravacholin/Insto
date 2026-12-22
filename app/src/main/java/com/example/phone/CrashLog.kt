package com.example.phone

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Caja negra (1.43.0): Insto's unexpected exits — crashes, ANRs and Android's kills — in `noBackupFilesDir`. Each entry
 * keeps the kind, the time, where Insto was and a short extract of the trace: exception classes and Insto's own frames
 * (`com.example`), never an exception's message, a request's text or audio. At most [MAX_ENTRIES].
 */
object CrashLog {
  enum class Kind(val label: String) {
    CRASH("error"), CRASH_NATIVE("error nativo"), ANR("ANR"), LOW_MEMORY("falta de memoria"),
    EXCESSIVE_RESOURCE_USAGE("uso excesivo de recursos"), INITIALIZATION_FAILURE("falla al iniciar"),
    OTHER("cierre forzado"),
  }

  data class Entry(val at: Long, val kind: Kind, val place: String, val trace: String, val fromHandler: Boolean = false,
    /** 1.87.0: the build that closed ([AppVersion.line]); null in older records and when Android did not keep it. */
    val version: String? = null,
    /** 1.88.0: what Android recorded of the exit ([ApplicationExitInfo]); null in older records and from the handler alone. */
    val reason: Int? = null, val status: Int? = null, val importance: Int? = null,
    /** Android's own words for the exit, only when they pass [systemText]. */
    val description: String? = null) {
    /** What closed it, for the person: Android's reason when [Kind.OTHER] would hide it. */
    val label: String get() = if (kind == Kind.OTHER && reason != null) reasonLabel(reason) else kind.label
  }
  data class State(val lastExit: Long = 0, val entries: List<Entry> = emptyList())

  const val FILE = "crash-log.json"
  const val MAX_ENTRIES = 20
  const val MAX_TRACE = 4 * 1024
  const val WEEK_MILLIS = 7 * 24 * 60 * 60_000L
  private const val HANDLER_MATCH_MILLIS = 15_000L
  private const val FRAMES = "com.example"

  // ApplicationExitInfo's reasons, as constants: the pure part is tested on the JVM and runs on Android 7 too.
  private const val REASON_EXIT_SELF = 1
  private const val REASON_SIGNALED = 2
  private const val REASON_LOW_MEMORY = 3
  private const val REASON_CRASH = 4
  private const val REASON_CRASH_NATIVE = 5
  private const val REASON_ANR = 6
  private const val REASON_INITIALIZATION_FAILURE = 7
  private const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
  private const val REASON_USER_REQUESTED = 10
  private const val REASON_USER_STOPPED = 11
  private const val REASON_PACKAGE_UPDATED = 16

  /** The kind of an exit [reason]; null for the exits the person or Insto itself caused, and for updates. */
  fun classify(reason: Int): Kind? = when (reason) {
    REASON_USER_REQUESTED, REASON_USER_STOPPED, REASON_EXIT_SELF, REASON_PACKAGE_UPDATED -> null
    REASON_CRASH -> Kind.CRASH
    REASON_CRASH_NATIVE -> Kind.CRASH_NATIVE
    REASON_ANR -> Kind.ANR
    REASON_LOW_MEMORY -> Kind.LOW_MEMORY
    REASON_EXCESSIVE_RESOURCE_USAGE -> Kind.EXCESSIVE_RESOURCE_USAGE
    REASON_INITIALIZATION_FAILURE -> Kind.INITIALIZATION_FAILURE
    REASON_SIGNALED -> Kind.OTHER
    else -> Kind.OTHER
  }

  private val REASONS = mapOf(
    0 to ("UNKNOWN" to "motivo desconocido"), REASON_EXIT_SELF to ("EXIT_SELF" to "salida propia"),
    REASON_SIGNALED to ("SIGNALED" to "señal del sistema"), REASON_LOW_MEMORY to ("LOW_MEMORY" to "falta de memoria"),
    REASON_CRASH to ("CRASH" to "error"), REASON_CRASH_NATIVE to ("CRASH_NATIVE" to "error nativo"), REASON_ANR to ("ANR" to "ANR"),
    REASON_INITIALIZATION_FAILURE to ("INITIALIZATION_FAILURE" to "falla al iniciar"),
    8 to ("PERMISSION_CHANGE" to "cambio de permisos"),
    REASON_EXCESSIVE_RESOURCE_USAGE to ("EXCESSIVE_RESOURCE_USAGE" to "uso excesivo de recursos"),
    REASON_USER_REQUESTED to ("USER_REQUESTED" to "pedido por la persona"), REASON_USER_STOPPED to ("USER_STOPPED" to "usuario detenido"),
    12 to ("DEPENDENCY_DIED" to "cierre de otra app que usaba"), 13 to ("OTHER" to "decisión del sistema"),
    14 to ("FREEZER" to "app congelada"), 15 to ("PACKAGE_STATE_CHANGE" to "cambio en la instalación"),
    REASON_PACKAGE_UPDATED to ("PACKAGE_UPDATED" to "actualización"))

  /** A reason a newer Android adds keeps its number. */
  fun reasonLabel(reason: Int): String = REASONS[reason]?.second ?: "motivo $reason"
  fun reasonName(reason: Int): String = REASONS[reason]?.first ?: "REASON_$reason"

  /** Android's importance levels, as constants for the same reason as the exit's. */
  private const val IMPORTANCE_FOREGROUND = 100
  private const val IMPORTANCE_FOREGROUND_SERVICE = 125

  const val MAX_DESCRIPTION = 120
  private val plainWords = Regex("""^[A-Za-z0-9 .,:;#_()/$-]+$""")

  /**
   * The exit's description, cut, only when it is Android's own text: a crash or an ANR may quote the app's (its trace is
   * kept without messages), and anything with quotes, an intent, an address or letters Android does not use is dropped.
   */
  fun systemText(reason: Int, description: String?): String? {
    if (reason == REASON_CRASH || reason == REASON_CRASH_NATIVE || reason == REASON_ANR || reason == REASON_EXIT_SELF) return null
    val text = description?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return text.takeIf { plainWords.matches(it) && "://" !in it }?.take(MAX_DESCRIPTION)
  }

  /** «motivo 13 OTHER · estado 0 · importancia 400 · too many cached»; null for a record without them. */
  fun detail(entry: Entry): String? = listOfNotNull(entry.reason?.let { "motivo $it ${reasonName(it)}" }, entry.status?.let { "estado $it" },
    entry.importance?.let { "importancia $it" }, entry.description).takeIf { it.isNotEmpty() }?.joinToString(" · ")

  /** How many frames of each exception are kept whatever their package ([extract]). */
  const val TOP_FRAMES = 12
  // A Java frame: «at pkg.Class.method(File.kt:12)», «at a.b.c(SourceFile:3)», «at x.y(Native Method)». Nothing else.
  private val frame = Regex("""^at [\w$.<>/-]+\([\w$. -]*(?::\d+)?\)$""")
  private val exceptionLine = Regex("""^(Caused by: )?([a-zA-Z_$][\w$]*\.)+[\w$]*(Exception|Error|Throwable)\b.*""")

  /**
   * The trace reduced to exception classes (their messages cut: they may carry what the person said) and frames, at
   * most [MAX_TRACE] bytes. Insto's own frames are always kept; besides them, the first [TOP_FRAMES] frames of each
   * exception whatever their package (1.43.1): a release build renames Insto's classes (R8), so its frames do not say
   * `com.example`, and a crash inside Compose or Android had no frame left at all. A frame is only a class, a method
   * and a line, retraced with the release's `mapping.txt`; never text.
   */
  fun extract(trace: String): String {
    val out = StringBuilder()
    var frames = 0
    for (raw in trace.lineSequence()) {
      val line = raw.trim()
      val kept = when {
        exceptionLine.matches(line) -> {
          frames = 0
          val caused = line.startsWith("Caused by: ")
          (if (caused) "Caused by: " else "") + line.removePrefix("Caused by: ").substringBefore(':').substringBefore(' ')
        }
        line.startsWith("at $FRAMES.") || (line.contains(" $FRAMES.") && line.contains("(")) -> line.substringBefore(" + ").take(240)
        frame.matches(line) && frames < TOP_FRAMES -> { frames++; line.take(240) }
        else -> null
      } ?: continue
      if (out.length + kept.length + 1 > MAX_TRACE) break
      out.append(kept).append('\n')
    }
    return out.toString().trimEnd()
  }

  /**
   * «en el panel», «en la accesibilidad», «con Insto abierto» (its screen), «con un servicio activo» or «en segundo
   * plano», from the frames and Android's [importance].
   */
  fun place(trace: String, importance: Int?): String = when {
    listOf("assist.AssistActivity", "ui.MainViewModel", "ui.screens.AssistOverlay", "ui.FloatingSession").any { "$FRAMES.$it" in trace } -> "en el panel"
    "$FRAMES.assist.PingAutoSendAccessibilityService" in trace -> "en la accesibilidad"
    "$FRAMES.alarmvoice." in trace -> "en «Callar alarma con la voz»"
    importance == null -> "sin datos de pantalla"
    importance <= IMPORTANCE_FOREGROUND -> "con Insto abierto"
    importance <= IMPORTANCE_FOREGROUND_SERVICE -> "con un servicio activo"
    else -> "en segundo plano"
  }

  /** Adds an exit unless the uncaught handler already wrote the same crash; keeps the newest [MAX_ENTRIES]. */
  fun merge(state: State, entry: Entry): State {
    val twin = state.entries.firstOrNull { it.fromHandler && entry.kind == Kind.CRASH && it.kind == Kind.CRASH &&
      kotlin.math.abs(it.at - entry.at) <= HANDLER_MATCH_MILLIS }
    val entries = if (twin != null) state.entries.map { if (it === twin) it.copy(fromHandler = false, version = it.version ?: entry.version,
        reason = entry.reason, status = entry.status, importance = it.importance ?: entry.importance, description = entry.description) else it }
      else (state.entries + entry).sortedBy { it.at }.takeLast(MAX_ENTRIES)
    return state.copy(entries = entries)
  }

  /**
   * «Sin cierres inesperados en 7 días», «Se cerró 2 veces (ANR en el panel, 14:02)» or, with several kinds, «Se cerró
   * 3 veces: 2 por error, 1 por ANR (último: ANR en el panel, 14:02)».
   */
  fun summary(state: State, now: Long, time: (Long) -> String): String {
    val week = state.entries.filter { now - it.at in 0 until WEEK_MILLIS }
    val last = week.maxByOrNull { it.at } ?: return "Sin cierres inesperados en 7 días"
    val times = if (week.size == 1) "1 vez" else "${week.size} veces"
    val kinds = week.groupingBy { it.label }.eachCount().entries.sortedByDescending { it.value }
    val latest = "${last.label} ${last.place}, ${time(last.at)}"
    return if (kinds.size == 1) "Se cerró $times ($latest)"
      else "Se cerró $times: " + kinds.joinToString(", ") { "${it.value} por ${it.key}" } + " (último: $latest)"
  }

  /** Plain text for an issue: the version, Android and each entry with its extract. */
  fun report(state: State, header: String, time: (Long) -> String): String = buildString {
    append(header)
    if (state.entries.isEmpty()) append("\n\nSin cierres registrados.")
    state.entries.sortedByDescending { it.at }.forEach { e ->
      append("\n\n").append(time(e.at)).append(" · ").append(e.kind.name).append(" · ").append(e.place)
      e.version?.let { append(" · ").append(it) }
      detail(e)?.let { append('\n').append(it) }
      if (e.trace.isNotBlank()) append('\n').append(e.trace)
    }
  }

  fun encode(state: State): String = JSONObject().put("lastExit", state.lastExit).put("entries", JSONArray(state.entries.map {
    JSONObject().put("at", it.at).put("kind", it.kind.name).put("place", it.place).put("trace", it.trace).put("handler", it.fromHandler)
      .apply { it.version?.let { v -> put("version", v) } }
      .apply { it.reason?.let { v -> put("reason", v).put("reason_name", reasonName(v)) } }
      .apply { it.status?.let { v -> put("status", v) }; it.importance?.let { v -> put("importance", v) } }
      .apply { it.description?.let { v -> put("description", v) } }
  })).toString()

  fun decode(text: String): State {
    val o = JSONObject(text)
    val a = o.optJSONArray("entries") ?: JSONArray()
    return State(o.optLong("lastExit"), (0 until a.length()).mapNotNull { i ->
      runCatching {
        val e = a.getJSONObject(i)
        fun number(key: String) = if (e.has(key)) e.optInt(key) else null
        Entry(e.getLong("at"), Kind.valueOf(e.getString("kind")), e.optString("place"), e.optString("trace").take(MAX_TRACE),
          e.optBoolean("handler"), e.optString("version").takeIf { it.isNotEmpty() },
          number("reason"), number("status"), number("importance"), e.optString("description").takeIf { it.isNotEmpty() }?.take(MAX_DESCRIPTION))
      }.getOrNull()
    }.takeLast(MAX_ENTRIES))
  }

  // Android.

  private val lock = Any()
  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

  fun read(context: Context): State = synchronized(lock) { DurableFiles.readOrSetAside(file(context), State()) { decode(it) } }

  private fun update(context: Context, change: (State) -> State) = synchronized(lock) {
    val f = file(context)
    DurableFiles.writeAtomically(f, encode(change(DurableFiles.readOrSetAside(f, State()) { decode(it) })))
  }

  /**
   * At start, off the main thread: the exits Android recorded since the last one read (Android 11+). The first run
   * after installing this version only notes where to start, so old exits are not shown as new.
   */
  fun collect(context: Context) {
    val app = context.applicationContext
    val manager = app.getSystemService(ActivityManager::class.java) ?: return
    val exits = runCatching { manager.getHistoricalProcessExitReasons(app.packageName, 0, 10) }.getOrNull() ?: return
    update(app) { state ->
      val first = !file(app).exists() && state.lastExit == 0L
      val fresh = exits.filter { it.timestamp > state.lastExit }.sortedBy { it.timestamp }
      var next = state.copy(lastExit = maxOf(state.lastExit, exits.maxOfOrNull { it.timestamp } ?: 0L))
      if (!first) for (exit in fresh) {
        val kind = classify(exit.reason) ?: continue
        val trace = if (kind == Kind.ANR || kind == Kind.CRASH || kind == Kind.CRASH_NATIVE) traceOf(exit) else ""
        next = merge(next, Entry(exit.timestamp, kind, place(trace, exit.importance), trace, version = versionOf(exit), reason = exit.reason,
          status = exit.status, importance = exit.importance, description = systemText(exit.reason, exit.description)))
      }
      next
    }
  }

  /**
   * 1.87.0: leaves this process's build with Android, which returns it with its exit: after an update, an exit of the
   * version before is not attributed to this one.
   */
  fun noteVersion(context: Context) {
    context.getSystemService(ActivityManager::class.java)?.setProcessStateSummary(AppVersion.line.toByteArray().take(128).toByteArray())
  }

  private fun versionOf(exit: ApplicationExitInfo): String? =
    exit.processStateSummary?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }

  private fun traceOf(exit: ApplicationExitInfo): String = runCatching {
    exit.traceInputStream?.use { stream ->
      // Enough of the dump to find the main thread and Insto's frames, without reading megabytes.
      val bytes = ByteArray(256 * 1024)
      var total = 0
      while (total < bytes.size) { val n = stream.read(bytes, total, bytes.size - total); if (n <= 0) break; total += n }
      extract(String(bytes, 0, total, Charsets.UTF_8))
    }.orEmpty()
  }.getOrDefault("")

  /**
   * Notes an uncaught exception, synchronously and minimally (its classes and first frames, [extract]), then hands it to
   * the handler that was there before. The crash is never swallowed.
   */
  fun installHandler(context: Context) {
    val app = context.applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    if (previous is CrashHandler) return
    Thread.setDefaultUncaughtExceptionHandler(CrashHandler(app, previous))
  }

  private class CrashHandler(private val app: Context, private val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
      try {
        val trace = extract(error.stackTraceToString().lineSequence().take(400).joinToString("\n")).lines().take(60).joinToString("\n")
        val importance = runCatching {
          ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance
        }.getOrNull()?.takeIf { it > 0 }
        update(app) { merge(it, Entry(System.currentTimeMillis(), Kind.CRASH, place(trace, importance), trace, fromHandler = true,
          version = AppVersion.line, importance = importance)) }
      } catch (_: Throwable) {
        // Recording must never stand between the crash and Android.
      } finally {
        if (previous != null) previous.uncaughtException(thread, error)
        else { android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10) }
      }
    }
  }

  /** Header of «Copiar informe». */
  fun header(): String =
    "Insto ${AppVersion.line} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · ${AppVersion.processors}"
}
