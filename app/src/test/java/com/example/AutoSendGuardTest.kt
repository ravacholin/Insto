package com.example

import com.example.assist.AutoSendGuard
import org.junit.Assert.*
import org.junit.Test

class AutoSendGuardTest {
  @Test fun `caption cannot authorize a different attachment`() {
    assertFalse(AutoSendGuard.payloadMatches("hola", "new.pdf", "hola", listOf("old.pdf")))
    assertFalse(AutoSendGuard.payloadMatches("hola", "new.pdf", "otro", listOf("new.pdf")))
    assertTrue(AutoSendGuard.payloadMatches("hola", "new.pdf", "hola", listOf("new.pdf")))
  }

  @Test fun `duplicate display names never authorize sending`() {
    assertFalse(AutoSendGuard.recipientMatches("+447700900123", listOf("Instinct")))
    assertFalse(AutoSendGuard.recipientMatches("+447700900123", listOf("+447700900999")))
    assertTrue(AutoSendGuard.recipientMatches("+447700900123", listOf("+44 7700 900123")))
  }
  @Test fun `saved recipient name is accepted only in the conversation opened for this dispatch`() {
    val phone = "+447700900123"
    assertTrue(AutoSendGuard.recipientMatches(phone, listOf("Instinct"), "Instinct", true))
    assertFalse(AutoSendGuard.recipientMatches(phone, listOf("Another contact"), "Instinct", true))
    assertFalse(AutoSendGuard.recipientMatches(phone, listOf("Instinct"), "Instinct", false))
    assertFalse(AutoSendGuard.recipientMatches(phone, listOf("Instinct"), "", true))
    assertTrue(AutoSendGuard.recipientMatches(phone, listOf("\u200eInstinct\u200e"), "Instinct", true))
  }
  @Test fun `old composer draft is never mistaken for a new audio attachment`() {
    assertFalse(AutoSendGuard.payloadMatches(null, "instinct_new.wav", "old draft", listOf("old.wav")))
    assertFalse(AutoSendGuard.payloadMatches(null, "instinct_new.wav", "old draft", listOf("instinct_new.wav")))
    assertTrue(AutoSendGuard.payloadMatches(null, "instinct_new.wav", null, listOf("instinct_new.wav")))
  }
  @Test fun `saved recipient is trusted after this audio share launch only`() {
    assertTrue(AutoSendGuard.launchMatches(7, null, "voice.m4a", -1, 7))
    assertFalse(AutoSendGuard.launchMatches(8, null, "voice.m4a", -1, 7))
    assertFalse(AutoSendGuard.launchMatches(7, null, "voice.m4a", -1, -1))
    assertFalse(AutoSendGuard.launchMatches(7, "hola", null, -1, 7))
    assertTrue(AutoSendGuard.launchMatches(7, "hola", null, 7, -1))
  }
  @Test fun `fresh owned audio preview can send when WhatsApp hides the filename`() {
    assertTrue(AutoSendGuard.ownedAudioPreviewMatches(8, 8, 8, 42, 42, "instinct_123456789.m4a", null, null))
    assertFalse(AutoSendGuard.ownedAudioPreviewMatches(8, 7, 8, 42, 42, "instinct_123456789.m4a", null, null))
    assertFalse(AutoSendGuard.ownedAudioPreviewMatches(8, 8, 7, 42, 42, "instinct_123456789.m4a", null, null))
    assertFalse(AutoSendGuard.ownedAudioPreviewMatches(8, 8, 8, 41, 42, "instinct_123456789.m4a", null, null))
    assertFalse(AutoSendGuard.ownedAudioPreviewMatches(8, 8, 8, 42, 42, "report.pdf", null, null))
    assertFalse(AutoSendGuard.ownedAudioPreviewMatches(8, 8, 8, 42, 42, "instinct_123456789.m4a", "old draft", null))
    assertFalse(AutoSendGuard.ownedAudioPreviewMatches(8, 8, 8, 42, 42, "instinct_123456789.m4a", null, "caption"))
  }
  @Test fun `preview must belong to the prepared launch and not a preexisting window`() {
    assertTrue(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 301, 43, setOf(41, 42), "com.whatsapp.audiopicker.AudioPreviewActivity"))
    assertFalse(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 299, 43, setOf(41, 42), "com.whatsapp.audiopicker.AudioPreviewActivity"))
    // Preparation and window creation can happen within the same uptime millisecond.
    assertTrue(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 300, 43, setOf(41, 42), "com.whatsapp.audiopicker.AudioPreviewActivity"))
    assertFalse(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 301, 42, setOf(41, 42), "com.whatsapp.audiopicker.AudioPreviewActivity"))
    assertFalse(AutoSendGuard.freshAudioPreviewMatches(8, 7, 300, 301, 43, setOf(41, 42), "com.whatsapp.audiopicker.AudioPreviewActivity"))
    assertTrue(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 301, 43, emptySet(), "com.whatsapp.audiopicker.AudioPreviewActivity"))
    assertFalse(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 301, 43, null, "com.whatsapp.audiopicker.AudioPreviewActivity"))
    assertFalse(AutoSendGuard.freshAudioPreviewMatches(8, 8, 300, 301, 43, setOf(41, 42), "com.whatsapp.HomeActivity"))
  }
  @Test fun `Send is never armed without a recipient and an expected payload`() {
    // The old "legacy" arming: no chat and nothing to compare would have touched Send in any chat.
    assertFalse(AutoSendGuard.canArmClickSend(null, null, null))
    assertFalse(AutoSendGuard.canArmClickSend(null, null, "instinct_main_1.m4a"))
    assertFalse(AutoSendGuard.canArmClickSend(null, "hola", null))
    assertFalse(AutoSendGuard.canArmClickSend("", "hola", null))
    assertFalse(AutoSendGuard.canArmClickSend("+5491141234567", null, null))
    assertFalse(AutoSendGuard.canArmClickSend("+5491141234567", null, ""))
    assertTrue(AutoSendGuard.canArmClickSend("+5491141234567", "hola", null))
    assertTrue(AutoSendGuard.canArmClickSend("+5491141234567", null, "instinct_main_1.m4a"))
  }
  @Test fun `nothing expected never approves the payload`() {
    assertFalse(AutoSendGuard.payloadMatches(null, null, null, emptyList()))
    assertFalse(AutoSendGuard.payloadMatches(null, null, "any draft", listOf("any.m4a")))
  }
  @Test fun `main screen recordings are verifiable and the fallback is sent by hand`() {
    val main = com.example.audio.MainRecordingFiles.name("m4a", 1_700_000_000_000)
    assertTrue(AutoSendGuard.isOwnedAudioFileName(main))
    assertTrue(com.example.audio.MainRecordingFiles.isOwn(main))
    val amr = com.example.audio.MainRecordingFiles.name("3gp", 1_700_000_000_000)
    assertFalse(AutoSendGuard.isOwnedAudioFileName(amr))
    // The main recorder's 1 h sweep never takes the floating capture's recordings.
    assertFalse(com.example.audio.MainRecordingFiles.isOwn("instinct_8812734.m4a"))
    assertFalse(com.example.audio.MainRecordingFiles.isOwn("instinct_spec_12.m4a"))
    assertTrue(com.example.assist.MainAudioSendPolicy.autoSend(true, true, main))
    assertFalse(com.example.assist.MainAudioSendPolicy.autoSend(true, false, main))
    assertFalse(com.example.assist.MainAudioSendPolicy.autoSend(false, true, main))
    assertFalse(com.example.assist.MainAudioSendPolicy.autoSend(true, true, amr))
  }
  @Test fun `text must exactly match including unicode and newlines`() {
    val text = "Hola 😊\n& café"
    assertFalse(AutoSendGuard.payloadMatches(text, null, "previous message", emptyList()))
    assertTrue(AutoSendGuard.payloadMatches(text, null, text, emptyList()))
  }
  @Test fun imageSendRequiresTheConfiguredNumberAndRejectsCompetingRecipients() {
    val phone = "+447700900123"
    assertTrue(AutoSendGuard.imageRecipientMatches(phone, listOf("+44 7700 900123")))
    assertFalse(AutoSendGuard.imageRecipientMatches(phone, listOf("Instinct")))
    assertFalse(AutoSendGuard.imageRecipientMatches(phone, listOf(phone, "+447700900456")))
    assertFalse(AutoSendGuard.imageRecipientMatches(phone, emptyList()))
  }

}
