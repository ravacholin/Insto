package com.example.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhatsAppNumbersTest {
  private fun ar(raw: String, normalized: String? = null) = WhatsAppNumbers.international(raw, normalized, "AR")

  @Test fun `local mobile with 15 gets the country code and the 9`() {
    assertEquals("+5491141234567", ar("011 15 4123-4567"))
    assertEquals("+5491141234567", ar("11 15 4123 4567"))
    assertEquals("+5493516123456", ar("0351 15 612-3456"))
    // Android's E.164 without the 9 does not win over a saved «15».
    assertEquals("+5491141234567", ar("011 15 4123-4567", normalized = "+541141234567"))
  }

  @Test fun `number without 15 gets the country code and no invented 9`() {
    assertEquals("+541141234567", ar("11 4123-4567"))
    assertEquals("+541141234567", ar("011 4123-4567"))
  }

  @Test fun `international Argentine numbers keep their form`() {
    assertEquals("+541141234567", ar("+54 11 4123-4567"))
    assertEquals("+5491141234567", ar("+54 9 11 4123-4567"))
    assertEquals("+5491141234567", ar("0054 9 11 4123 4567"))
  }

  @Test fun `landline stays a landline`() {
    assertEquals("+542214234567", ar("0221 423-4567"))
    assertEquals("+542214234567", ar("(0221) 423 4567", normalized = "+542214234567"))
  }

  @Test fun `foreign numbers stay as they come`() {
    assertEquals("+447700900123", ar("+44 7700 900123"))
    assertEquals("+34612345678", ar("0034 612 345 678"))
    assertEquals("+14155550100", WhatsAppNumbers.international("+1 (415) 555-0100", null, "US"))
  }

  @Test fun `Android's own E164 is preferred when the saved form says nothing more`() {
    assertEquals("+16505550100", WhatsAppNumbers.international("650 555 0100", "+16505550100", "US"))
    assertEquals("+16505550100", WhatsAppNumbers.international("650 555 0100", null, "US") { n, c ->
      if (n == "650 555 0100" && c == "US") "+16505550100" else null
    })
  }

  @Test fun `what cannot be told safely is not invented`() {
    assertNull(ar("4123-4567")) // No area code.
    assertNull(ar("15 4123-4567")) // Mobile without area code.
    assertNull(WhatsAppNumbers.international("11 4123-4567", null, null))
    assertNull(ar("*611"))
  }
}
