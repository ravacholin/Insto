package com.example.phone

/**
 * 1.87.0: tells a change of the default network from the callbacks that are not one. The first network after
 * registering and the same one again (also after a gap without any) say nothing; another one calls [onChange] once.
 * Android calls a network callback from one thread at a time.
 */
internal class DefaultNetworkChange(private val onChange: () -> Unit) {
  private var last: Long? = null

  fun seen(id: Long) {
    val previous = last
    last = id
    if (previous != null && previous != id) onChange()
  }
}
