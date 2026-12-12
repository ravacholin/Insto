package com.example.phone

import android.content.Context
import com.example.speech.GroqKeyStore
import javax.crypto.spec.SecretKeySpec

/** A configured DM with real local storage and a fake Slack endpoint. No jobs or network. */
internal fun withSlackOutbox(app: Context, block: (FakeSlack, DotSlackConfig, String) -> Unit) {
  val savedKeys = DotSlackSettings.keyStore
  val savedApi = DotOutbox.api
  val savedSchedule = DotOutbox.schedule
  val savedBlockedUntil = DotOutbox.blockedUntil
  val key = SecretKeySpec(ByteArray(16) { 7 }, "AES")
  val token = "xoxp-fixture-only-1234567"
  val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0TESTDM", "Dot", 0L)
  val slack = FakeSlack()
  DotSlackSettings.keyStore = { GroqKeyStore(it.noBackupFilesDir, "slack", secret = { key }) }
  DotOutbox.api = { slack }
  DotOutbox.schedule = { _, _ -> }
  DotOutbox.blockedUntil = 0L
  val settings = DotSlackSettings(app)
  try {
    check(settings.saveToken(token))
    settings.saveConfig(config)
    block(slack, config, token)
  } finally {
    try {
      settings.clear()
    } finally {
      DotSlackSettings.keyStore = savedKeys
      DotOutbox.api = savedApi
      DotOutbox.schedule = savedSchedule
      DotOutbox.blockedUntil = savedBlockedUntil
    }
  }
}
