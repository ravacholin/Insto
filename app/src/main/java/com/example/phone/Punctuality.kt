package com.example.phone

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Puntualidad (1.43.0): how late each scheduled firing arrived — the person's reminders, Instinct's scheduled orders,
 * the plans' ticks and the end of a temporary mode. Only the delay and whether the alarm was exact: never what fired.
 * The last [MAX_SAMPLES] per kind.
 */
object Punctuality {
  enum class Kind(val label: String) {
    REMINDER("Recordatorios"), INSTINCT_ORDER("Órdenes programadas"), PLAN_TICK("Planes"), TEMPORARY_MODE("Fin del modo temporal"),
    /** 1.48.0: from the condition of «hasta que…» (the event's end, the place, the headphones) to the end of the mode. */
    UNTIL_CONDITION("Fin por condición («hasta que…»)"),
  }

  data class Sample(val delayMillis: Long, val exact: Boolean)
  data class Stats(val count: Int, val p50: Long, val p95: Long, val max: Long)

  /** What Android says about Insto in the background. Null: unknown on this version. */
  data class Restrictions(
    val backgroundRestricted: Boolean? = null,
    val standbyBucket: Int? = null,
    val ignoringBatteryOptimizations: Boolean? = null,
    val canScheduleExactAlarms: Boolean? = null,
  )

  enum class Action(val label: String) { BATTERY("Ajustes de batería"), EXACT_ALARMS("Permitir alarmas exactas") }
  data class Verdict(val late: Boolean, val text: String, val action: Action?)

  const val FILE = "punctuality.json"
  const val MAX_SAMPLES = 50
  const val EXACT_LIMIT_MILLIS = 2 * 60_000L
  const val INEXACT_LIMIT_MILLIS = 15 * 60_000L
  /** UsageStatsManager.STANDBY_BUCKET_RARE: from here on Android defers alarms and jobs by hours. */
  private const val BUCKET_RARE = 40

  const val EXTRA_PLANNED = "com.example.punctuality.PLANNED"
  const val EXTRA_EXACT = "com.example.punctuality.EXACT"

  fun record(samples: Map<Kind, List<Sample>>, kind: Kind, sample: Sample): Map<Kind, List<Sample>> =
    samples + (kind to ((samples[kind] ?: emptyList()) + sample.copy(delayMillis = sample.delayMillis.coerceAtLeast(0))).takeLast(MAX_SAMPLES))

  /** Nearest-rank percentiles of [delays]; null when there is none. */
  fun stats(delays: List<Long>): Stats? {
    if (delays.isEmpty()) return null
    val sorted = delays.sorted()
    fun rank(p: Int) = sorted[((sorted.size * p + 99) / 100 - 1).coerceIn(0, sorted.lastIndex)]
    return Stats(sorted.size, rank(50), rank(95), sorted.last())
  }

  /** True when exact firings have a p95 over 2 minutes or inexact ones over 15. */
  fun late(samples: List<Sample>): Boolean {
    val exact = stats(samples.filter { it.exact }.map { it.delayMillis })
    val inexact = stats(samples.filterNot { it.exact }.map { it.delayMillis })
    return (exact?.p95 ?: 0) > EXACT_LIMIT_MILLIS || (inexact?.p95 ?: 0) > INEXACT_LIMIT_MILLIS
  }

  /** The Centro de salud's sentence and the one fix that fits. */
  fun verdict(samples: Map<Kind, List<Sample>>, restrictions: Restrictions): Verdict {
    val all = samples.values.flatten()
    val overall = stats(all.map { it.delayMillis }) ?: return Verdict(false, "Todavía no hay disparos medidos.", null)
    val lateKinds = samples.filterValues { late(it) }.keys
    if (lateKinds.isEmpty()) return Verdict(false, "Tus recordatorios llegan a tiempo (p95: ${duration(overall.p95)})", null)
    val worst = lateKinds.mapNotNull { k -> stats(samples.getValue(k).map { it.delayMillis }) }.maxOf { it.p95 }
    val (cause, action) = when {
      restrictions.backgroundRestricted == true -> " Android restringe a Insto en segundo plano." to Action.BATTERY
      restrictions.canScheduleExactAlarms == false -> " Falta el permiso de alarmas exactas." to Action.EXACT_ALARMS
      (restrictions.standbyBucket ?: 0) >= BUCKET_RARE || restrictions.ignoringBatteryOptimizations == false ->
        " Android tiene a Insto en ahorro de batería." to Action.BATTERY
      else -> "" to null
    }
    return Verdict(true, "Llegan tarde: p95 de ${duration(worst)}.$cause", action)
  }

  /** «20 s», «4 min», «1 h 5 min». */
  fun duration(millis: Long): String {
    val seconds = millis / 1000
    return when {
      seconds < 60 -> "$seconds s"
      seconds < 3600 -> "${(seconds + 30) / 60} min"
      else -> "${seconds / 3600} h" + ((seconds % 3600) / 60).let { if (it > 0) " $it min" else "" }
    }
  }

  fun encode(samples: Map<Kind, List<Sample>>): String = JSONObject().apply {
    samples.forEach { (kind, list) ->
      put(kind.name, JSONArray(list.map { JSONArray().put(it.delayMillis).put(if (it.exact) 1 else 0) }))
    }
  }.toString()

  fun decode(text: String): Map<Kind, List<Sample>> {
    val o = JSONObject(text)
    return Kind.entries.mapNotNull { kind ->
      val a = o.optJSONArray(kind.name) ?: return@mapNotNull null
      kind to (0 until a.length()).map { i -> a.getJSONArray(i).let { Sample(it.getLong(0), it.getInt(1) == 1) } }.takeLast(MAX_SAMPLES)
    }.toMap()
  }

  // Android.

  /** Marks [intent] with when it should fire and whether the alarm is exact, before it becomes a PendingIntent. */
  fun tag(intent: Intent, plannedAt: Long, exact: Boolean): Intent = intent.putExtra(EXTRA_PLANNED, plannedAt).putExtra(EXTRA_EXACT, exact)

  /** Records the delay of a firing tagged with [tag]; an untagged intent (boot, clock change) records nothing. */
  fun observe(context: Context, intent: Intent?, kind: Kind, now: Long = System.currentTimeMillis()) {
    val planned = intent?.getLongExtra(EXTRA_PLANNED, 0L)?.takeIf { it > 0 } ?: return
    record(context, kind, Sample(now - planned, intent.getBooleanExtra(EXTRA_EXACT, false)))
  }

  private val lock = Any()
  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

  fun record(context: Context, kind: Kind, sample: Sample) {
    runCatching {
      synchronized(lock) {
        val f = file(context)
        DurableFiles.writeAtomically(f, encode(record(DurableFiles.readOrSetAside(f, emptyMap()) { decode(it) }, kind, sample)))
      }
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  fun read(context: Context): Map<Kind, List<Sample>> = synchronized(lock) { DurableFiles.readOrSetAside(file(context), emptyMap()) { decode(it) } }

  fun restrictions(context: Context): Restrictions {
    val app = context.applicationContext
    return Restrictions(
      backgroundRestricted = if (Build.VERSION.SDK_INT >= 28) runCatching { app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted }.getOrNull() else null,
      standbyBucket = if (Build.VERSION.SDK_INT >= 28) runCatching { app.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket }.getOrNull() else null,
      ignoringBatteryOptimizations = runCatching { app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) }.getOrNull(),
      canScheduleExactAlarms = if (Build.VERSION.SDK_INT >= 31) runCatching { app.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() }.getOrNull() else null,
    )
  }

  /** The page for [action]: Insto's own battery page, or its exact-alarm permission. Only from a tap. */
  fun settingsIntent(context: Context, action: Action): Intent {
    val pkg = Uri.fromParts("package", context.packageName, null)
    val intent = when (action) {
      Action.EXACT_ALARMS -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg) else null
      Action.BATTERY -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
    } ?: Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
    return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
}
