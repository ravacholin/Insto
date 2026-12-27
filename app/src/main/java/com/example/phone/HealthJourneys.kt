package com.example.phone

/**
 * The way of the latest requests through Insto, in process memory: microphone, transcription, each reading, the
 * router's decision, the execution and its verification, under one opaque reference. It joins what the counters keep
 * apart, so five stages of one request are never read as five requests. No text, target or provider body.
 */
internal object HealthJourneys {
  const val MAX = 30
  private const val MAX_STEPS = 24

  data class Step(val at: Long, val id: String, val code: HealthCode, val millis: Long?, val stage: HealthStage?)

  private val requests = object : LinkedHashMap<String, MutableList<Step>>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableList<Step>>?) = size > MAX
  }

  @Synchronized fun add(ref: String, step: Step) {
    val steps = requests.getOrPut(ref) { mutableListOf() }
    if (steps.size < MAX_STEPS) steps += step
  }

  @Synchronized fun recent(): Map<String, List<Step>> = requests.mapValues { it.value.toList() }
  @Synchronized internal fun resetForTest() = requests.clear()
}
