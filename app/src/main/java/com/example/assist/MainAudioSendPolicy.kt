package com.example.assist

/**
 * Whether the main screen's recording is sent with an automatic Send touch. It needs the connected Accessibility
 * service and a recording WhatsApp's preview can verify (`instinct_*.m4a`); the dispatch then names the recipient, so
 * the guard checks the chat and the file exactly as for the floating panel. Otherwise the share only opens, unarmed,
 * and the user taps Send: that manual fallback is never lost.
 */
object MainAudioSendPolicy {
  fun autoSend(accessibilityEnabled: Boolean, accessibilityConnected: Boolean, fileName: String): Boolean =
    accessibilityEnabled && accessibilityConnected && AutoSendGuard.isOwnedAudioFileName(fileName)
}
