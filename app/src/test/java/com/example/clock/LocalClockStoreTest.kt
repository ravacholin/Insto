package com.example.clock

import android.content.SharedPreferences
import com.example.phone.SwallowedFailures
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class LocalClockStoreTest {
  private val prefs = MemoryPreferences()
  private val now = ClockNow(elapsed = 10_000L, wall = 1_800_000_000_000L, boot = 4)

  @Before fun before() = SwallowedFailures.reset()
  @After fun after() = SwallowedFailures.reset()

  private fun timer(id: String) = LocalTimer(id, id, 60_000L, LocalTimerState.RUNNING, now.elapsed + 60_000L, now.wall + 60_000L, 60_000L, now.boot)
  private fun noted() = SwallowedFailures.rows().single { it.area == SwallowedFailures.Area.GUARDADO }.count

  @Test fun `a damaged timer leaves the healthy one, also after another is added`() {
    val damaged = LocalClockStore.json(timer("roto")).put("state", "¿?")
    prefs.values["timers"] = JSONArray().put(damaged).put(LocalClockStore.json(timer("pasta"))).toString()

    val read = LocalClockStore(prefs).timers()
    assertEquals(listOf(timer("pasta")), read)

    LocalClockStore(prefs).saveTimers((LocalTimers.start(read, "té", 60, "té", now) as LocalTimers.Change.Done).timers)
    assertEquals(listOf("pasta", "té"), LocalClockStore(prefs).timers().map { it.id })
    // The list itself was readable: nothing is set aside.
    assertNull(prefs.values[LocalClockStore.TIMERS_DAMAGED])
  }

  @Test fun `the discard is noted once, however many times the list is read`() {
    prefs.values["timers"] = JSONArray().put("nada").put(LocalClockStore.json(timer("pasta"))).toString()
    repeat(3) { LocalClockStore(prefs).timers() }
    assertEquals(1, noted())
  }

  @Test fun `a list that cannot be read is kept apart before it is replaced`() {
    prefs.values["timers"] = "[{\"id\":\"past"
    assertEquals(emptyList<LocalTimer>(), LocalClockStore(prefs).timers())
    LocalClockStore(prefs).saveTimers(listOf(timer("té")))
    LocalClockStore(prefs).saveTimers(listOf(timer("té"), timer("mate")))

    assertEquals("[{\"id\":\"past", prefs.values[LocalClockStore.TIMERS_DAMAGED])
    assertEquals(listOf("té", "mate"), LocalClockStore(prefs).timers().map { it.id })
    assertEquals(1, noted())
  }
}

/** Preferences in memory: only what the store uses. */
private class MemoryPreferences : SharedPreferences {
  val values = HashMap<String, Any?>()
  override fun getAll(): Map<String, *> = values
  override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
  override fun getStringSet(key: String, defValues: Set<String>?) = throw UnsupportedOperationException()
  override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue
  override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
  override fun getFloat(key: String, defValue: Float) = values[key] as Float? ?: defValue
  override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
  override fun contains(key: String) = key in values
  override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
  override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
  override fun edit() = object : SharedPreferences.Editor {
    private val changes = HashMap<String, Any?>()
    private fun put(key: String, value: Any?) = apply { changes[key] = value }
    override fun putString(key: String, value: String?) = put(key, value)
    override fun putStringSet(key: String, values: Set<String>?) = put(key, values)
    override fun putInt(key: String, value: Int) = put(key, value)
    override fun putLong(key: String, value: Long) = put(key, value)
    override fun putFloat(key: String, value: Float) = put(key, value)
    override fun putBoolean(key: String, value: Boolean) = put(key, value)
    override fun remove(key: String) = put(key, null)
    override fun clear() = apply { this@MemoryPreferences.values.clear() }
    override fun commit(): Boolean { changes.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }; return true }
    override fun apply() { commit() }
  }
}
