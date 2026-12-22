package com.example.assist

import org.junit.Assert.assertEquals
import org.junit.Test

/** Rest and wide events of the accessibility service, without Android. */
class AccessibilityEventScopeTest {
  private val asked = mutableListOf<Boolean>()
  private var accepts: (Boolean) -> Boolean = { true }
  private var whatsApp = false
  private var chatGpt = false
  private val scope = AccessibilityEventScope({ wide -> asked += wide; accepts(wide) }, { whatsApp || chatGpt })

  @Test fun restsArmsAndRestsAgain() {
    scope.connected()
    whatsApp = true; scope.sync(); scope.sync()
    whatsApp = false; scope.sync(); scope.sync()
    assertEquals(listOf(false, true, false), asked)
  }

  @Test fun theEndOfOneSendDoesNotNarrowTheOther() {
    scope.connected()
    whatsApp = true; scope.sync()
    chatGpt = true; scope.sync()
    whatsApp = false; scope.sync()
    assertEquals(listOf(false, true), asked)
    chatGpt = false; scope.sync()
    assertEquals(listOf(false, true, false), asked)
  }

  @Test fun aReconnectionWithSomethingArmedAsksForTheWideSet() {
    scope.connected()
    whatsApp = true
    scope.connected()
    assertEquals(listOf(false, true), asked)
  }

  @Test fun aRefusedRestStaysWide() {
    accepts = { it }
    scope.connected()
    whatsApp = true; scope.sync()
    whatsApp = false; scope.sync()
    assertEquals(listOf(false, true), asked)
  }

  @Test fun aRefusedWideningIsAskedAgainAndNeverNarrowed() {
    scope.connected()
    accepts = { false }
    whatsApp = true; scope.sync()
    accepts = { true }
    scope.sync()
    whatsApp = false; scope.sync()
    assertEquals(listOf(false, true, true), asked)
  }
}
