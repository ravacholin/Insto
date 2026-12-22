package com.example.phone

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Test

/** JobScheduler's ids are unique per app: a repeated one makes two jobs replace and cancel each other. */
class JobIdsTest {
  private val ids = JobIds::class.java.declaredFields
    .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
    .associate { it.isAccessible = true; it.name to it.getInt(null) }

  @Test fun `every job has its own id`() {
    assertEquals(emptyMap<Int, List<String>>(), ids.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 })
  }

  @Test fun `the heartbeat and the doorbell keep the ids an installed version already has pending`() {
    assertEquals(7_316, ids["STATE_HEARTBEAT"])
    assertEquals(7_318, ids["DOORBELL_RING"])
  }
}
