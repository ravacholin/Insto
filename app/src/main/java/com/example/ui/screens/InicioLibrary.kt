package com.example.ui.screens

import android.content.Context
import com.example.phone.ConfiguredRoutineStore
import com.example.phone.InstinctCatalogPublisher
import com.example.phone.PanelHistory
import com.example.phone.PhoneCommandParser
import com.example.phone.RoutineOrigin
import com.example.phone.SceneDefinition
import com.example.phone.SceneStore

/** Returns an inverse for the single routine just changed. Both writes operate on the live snapshot. */
internal fun changeInicioRoutine(context: Context, id: String, name: String?): (() -> Boolean)? {
  val store = PanelHistory.routines(context)
  val inverse: () -> Boolean = synchronized(ConfiguredRoutineStore.LOCK) {
    val snapshot = store.readState()
    val routine = snapshot.routines.firstOrNull { it.id == id && it.origin == RoutineOrigin.USER_DEMONSTRATED } ?: return null
    fun nameTaken(state: ConfiguredRoutineStore.Snapshot, candidate: String) =
      state.routines.any { it.id != id && PhoneCommandParser.normalize(it.name) == PhoneCommandParser.normalize(candidate) }
    if (name != null && (name == routine.name || nameTaken(snapshot, name))) return null
    val changed = snapshot.routines.mapNotNull { if (it.id == id) name?.let { newName -> it.copy(name = newName) } else it }
    store.replace(snapshot.copy(routines = changed))
    val restore = restore@{
      synchronized(ConfiguredRoutineStore.LOCK) {
        val current = store.readState()
        if (nameTaken(current, routine.name)) return@restore false
        val currentRoutine = current.routines.firstOrNull { it.id == id }
        val next = if (name == null) {
          if (currentRoutine != null || current.routines.size >= 50) return@restore false
          current.copy(routines = current.routines + routine,
            quick = current.quick + snapshot.quick.filter { it.routineId == id })
        } else {
          if (currentRoutine?.name != name) return@restore false
          current.copy(routines = current.routines.map { if (it.id == id) it.copy(name = routine.name) else it })
        }
        store.replace(next)
      }
      runCatching { InstinctCatalogPublisher.changed(context) }
      true
    }
    restore
  }
  runCatching { InstinctCatalogPublisher.changed(context) }
  return inverse
}

internal fun changeInicioScene(context: Context, id: String, name: String?): (() -> Boolean)? {
  val store = SceneStore(context)
  lateinit var original: SceneDefinition
  if (!store.edit(id) {
      original = it
      name?.let { newName -> it.copy(name = newName) }
    }) return null
  return if (name == null) ({ store.restoreDeleted(original) })
    else ({
      var restored = false
      store.edit(id) {
        if (it.name != name) it else it.copy(name = original.name).also { restored = true }
      } && restored
    })
}
