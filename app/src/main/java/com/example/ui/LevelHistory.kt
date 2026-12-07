package com.example.ui

/**
 * The last [capacity] microphone levels, oldest first (1.42.0): the panel's voice wave draws them so the newest comes
 * in on the right and the oldest leaves on the left. A fixed ring, no allocation per sample; it starts full of
 * [floor], so the wave begins as a flat line of short bars, never empty.
 */
class LevelHistory(val capacity: Int = CAPACITY, private val floor: Float = 0f) {
  init { require(capacity > 0) }

  private val values = FloatArray(capacity) { floor }
  /** Where the next sample goes: also the oldest one. */
  private var next = 0

  fun push(level: Float) {
    values[next] = level
    next = (next + 1) % capacity
  }

  /** The level [index] samples after the oldest: 0 is the oldest, `capacity - 1` the newest. */
  operator fun get(index: Int): Float = values[(next + index) % capacity]

  /** Back to the start: every slot at the floor. */
  fun reset() {
    values.fill(floor)
    next = 0
  }

  fun toList(): List<Float> = List(capacity) { get(it) }

  companion object {
    const val CAPACITY = 48
    /** One new level every this many milliseconds. */
    const val SAMPLE_MILLIS = 45L
  }
}
