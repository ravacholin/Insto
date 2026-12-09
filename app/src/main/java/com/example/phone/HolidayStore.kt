package com.example.phone

import android.content.Context
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The holiday cache (1.58.0): this year's and next year's lists from ArgentinaDatos, each in its own file written
 * atomically ([DurableFiles.writeAtomically]), plus a small status file (last download, its year, last failure).
 * Downloaded at most once a week ([Holidays.needsRefresh]) and at once when the year changes, through the app's single
 * HTTP client ([ProviderHttp]). Without network the cache answers as it is and says it may be incomplete. Only the
 * year goes out in the request: nothing about the person.
 */
object HolidayStore {
  private const val STATUS_FILE = "holidays-status.json"
  private const val USER_AGENT = "Insto/1.58 (Android)"
  private const val CONNECT_MILLIS = 4_000
  private const val READ_MILLIS = 6_000
  private const val MAX_BYTES = 64_000
  /** What a question on the panel waits for a stale cache to refresh before answering with what is there. */
  const val QUESTION_BUDGET_MILLIS = 4_000L
  const val FAILURE_BACKOFF_MILLIS = 6 * 60 * 60_000L

  data class Status(val fetchedAt: Long = 0L, val fetchedYear: Int = 0, val failure: String? = null, val failedAt: Long = 0L)

  data class Snapshot(val list: List<Holidays.Holiday>, val years: Set<Int>, val status: Status) {
    /** The list of [year] was never downloaded, or the last download failed: the answer may be incomplete. */
    fun incomplete(year: Int): Boolean = year !in years || status.failure != null && status.failedAt >= status.fetchedAt
  }

  private val mutex = Mutex()
  private val lock = Any()

  private fun dir(context: Context) = context.applicationContext.noBackupFilesDir
  private fun yearFile(context: Context, year: Int) = File(dir(context), "holidays-$year.json")
  private fun statusFile(context: Context) = File(dir(context), STATUS_FILE)

  fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())

  /** What is on disk, this year and the next; never the network. */
  fun read(context: Context, year: Int = today().year): Snapshot = synchronized(lock) {
    val years = HashSet<Int>()
    val list = (year..year + 1).flatMap { y ->
      val file = yearFile(context, y)
      if (!file.isFile) emptyList()
      else runCatching { Holidays.parse(file.readText(), y) }.getOrNull()?.also { years += y }.orEmpty()
    }
    Snapshot(list, years, status(context))
  }

  fun status(context: Context): Status = runCatching {
    val o = JSONObject(statusFile(context).readText())
    Status(o.optLong("fetchedAt"), o.optInt("fetchedYear"), o.optString("failure").takeIf { it.isNotEmpty() }, o.optLong("failedAt"))
  }.getOrDefault(Status())

  private fun saveStatus(context: Context, status: Status) = runCatching {
    DurableFiles.writeAtomically(statusFile(context), JSONObject().put("fetchedAt", status.fetchedAt).put("fetchedYear", status.fetchedYear)
      .put("failure", status.failure ?: "").put("failedAt", status.failedAt).toString())
  }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }

  /** The cache, refreshed first when it is due, within [budgetMillis]; whatever happens, what is on disk. */
  suspend fun fresh(context: Context, budgetMillis: Long, now: Long = System.currentTimeMillis()): Snapshot {
    val year = today().year
    val status = status(context)
    if (Holidays.needsRefresh(status.fetchedAt, status.fetchedYear, now, year) || !yearFile(context, year).isFile) {
      withTimeoutOrNull(budgetMillis) { refresh(context, year, now) }
    }
    return read(context, year)
  }

  /** The proactive evaluation should download now: due, and not within [FAILURE_BACKOFF_MILLIS] of a failure. */
  fun dueInBackground(context: Context, now: Long): Boolean {
    val year = today().year
    val status = status(context)
    val due = Holidays.needsRefresh(status.fetchedAt, status.fetchedYear, now, year) || !yearFile(context, year).isFile
    return due && !(status.failure != null && now - status.failedAt in 0 until FAILURE_BACKOFF_MILLIS)
  }

  /** Downloads [year] (required) and the next one (published later in the year: its absence is not a failure). */
  suspend fun refresh(context: Context, year: Int = today().year, now: Long = System.currentTimeMillis()) = mutex.withLock {
    val current = status(context)
    if (!Holidays.needsRefresh(current.fetchedAt, current.fetchedYear, now, year) && yearFile(context, year).isFile) return@withLock
    val failure = download(context, year)
    if (failure != null) {
      saveStatus(context, current.copy(failure = failure, failedAt = now))
      return@withLock
    }
    download(context, year + 1)
    saveStatus(context, Status(now, year, null, 0L))
  }

  /** Null when saved; otherwise the reason, for the Centro de salud. A bad answer never replaces a good file. */
  private suspend fun download(context: Context, year: Int): String? {
    val response = try {
      ProviderHttp.get(Holidays.url(year), mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json"),
        CONNECT_MILLIS, READ_MILLIS, MAX_BYTES)
    } catch (error: IOException) {
      return when (ProviderHttp.classify(error)) {
        ProviderHttp.FailureKind.TIMEOUT -> "${Holidays.SOURCE} no respondió a tiempo"
        ProviderHttp.FailureKind.TOO_LARGE -> "respuesta demasiado grande"
        else -> "sin conexión"
      }
    }
    if (response.code !in 200..299) return "${Holidays.SOURCE} respondió ${response.code}"
    val text = response.body.toString(Charsets.UTF_8)
    val list = runCatching { Holidays.parse(text, year) }.getOrNull() ?: return "respuesta ilegible"
    if (list.isEmpty()) return "lista vacía"
    return runCatching { synchronized(lock) { DurableFiles.writeAtomically(yearFile(context, year), text) } }
      .exceptionOrNull()?.let { "no se pudo guardar" }
  }

  /** Centro de salud: last download, source and the last failure, if it came after. */
  fun healthLine(context: Context): String {
    val status = status(context)
    val format = java.text.SimpleDateFormat("d/M HH:mm", java.util.Locale("es", "AR"))
    val last = if (status.fetchedAt > 0) "actualizados el ${format.format(java.util.Date(status.fetchedAt))}" else "todavía sin descargar"
    val failure = status.failure?.takeIf { status.failedAt >= status.fetchedAt }
      ?.let { " · último fallo el ${format.format(java.util.Date(status.failedAt))}: $it" } ?: ""
    return "Feriados (${Holidays.SOURCE}): $last$failure."
  }
}
