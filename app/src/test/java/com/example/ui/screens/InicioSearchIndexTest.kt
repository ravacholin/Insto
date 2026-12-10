package com.example.ui.screens

import com.example.ui.SettingsIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InicioSearchIndexTest {
  private val rows = listOf("Lista para vacaciones" to "list", "Vacaciones" to "note",
    "Comprar café colombiano" to "item", "Cronómetro de cocina" to "timer")

  @Test fun indexesOnceAndRanksExactAndPrefixMatchesFirst() {
    var normalizations = 0
    val index = InicioSearchIndex(rows) { normalizations++; SettingsIndex.normalized(it) }
    assertEquals(listOf("note", "list"), index.search("vacaciones", 8).map { it.second })
    assertEquals(listOf("note"), index.search("vaca", 1).map { it.second })
    assertEquals(rows.size, normalizations)
  }

  @Test fun matchesAccentsAndOneEditPerWordWithoutMatchingShortMistakes() {
    val index = InicioSearchIndex(rows, SettingsIndex::normalized)
    listOf("cfae colombiano", "comprr cafe", "caffe", "café").forEach { query ->
      assertEquals(query, listOf("item"), index.search(SettingsIndex.normalized(query), 8).map { it.second })
    }
    assertTrue(index.search("caaf", 8).isEmpty())
    assertTrue(index.search("", 8).isEmpty())
  }
}
