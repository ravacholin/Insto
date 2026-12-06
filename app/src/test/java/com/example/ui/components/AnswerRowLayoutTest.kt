package com.example.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerRowLayoutTest {
  @Test fun shortValuesStayOnTheNameLine() {
    assertFalse(stacksValueBelow("24,2 °C"))
    assertFalse(stacksValueBelow("no se calcula"))
    assertFalse(stacksValueBelow("sin dato del SMN"))
  }

  @Test fun skyDescriptionGoesBelowItsName() {
    assertTrue(stacksValueBelow("Parcialmente nublado con llovizna en la hora"))
  }
}
