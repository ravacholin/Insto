package com.example.phone

/**
 * What this process knows of the proximity alerts Android keeps for Insto (1.95.0). They outlive the process, so after
 * a restart each one is unknown, not absent: one that nobody needs is removed then too, once. Pure.
 */
internal class PlaceAlerts {
  private enum class State { ON, OFF }
  private val states = HashMap<Place, State>()

  @Synchronized fun added(place: Place) { states[place] = State.ON }
  @Synchronized fun removed(place: Place) { states[place] = State.OFF }
  /** Its way of being known changed: whatever Android holds must be looked at again. */
  @Synchronized fun forget(place: Place) { states.remove(place) }

  @Synchronized fun needsAdding(place: Place): Boolean = states[place] != State.ON

  /**
   * Whether to remove [place]'s alert, which no known reader wants. [complete]: every reader (reminders, scenes,
   * «hasta que») could be read; without that, nothing is removed.
   */
  @Synchronized fun needsRemoving(place: Place, complete: Boolean): Boolean = complete && states[place] != State.OFF

  @Synchronized fun isOn(place: Place): Boolean = states[place] == State.ON

  companion object {
    /** The places somebody waits for; false when a reader (null) could not be read. */
    fun wanted(vararg readers: Set<Place>?): Pair<Set<Place>, Boolean> =
      readers.filterNotNull().flatten().toSet() to readers.none { it == null }
  }
}
