package com.example.assist

import com.example.whatsapp.PhoneNumberUtils

/** Fail closed when WhatsApp does not expose enough evidence for this exact dispatch. */
object AutoSendGuard {
  /** 1.113.0: the box holds only the beginning of the message: nothing is sent. */
  const val CUT = "WhatsApp no tomó el mensaje entero."

  /** Whether [shown] is only the beginning of [expected]. */
  fun cutText(expected: String, shown: String?): Boolean =
    !shown.isNullOrBlank() && shown.length < expected.length && expected.startsWith(shown.trimEnd())

  fun recipientMatches(
    phone: String,
    recipientHeaders: List<String>,
    expectedName: String? = null,
    openedConversation: Boolean = false,
  ): Boolean {
    val digits = PhoneNumberUtils.normalizeDigits(phone)
    if (digits.length !in 6..15) return false
    val name = expectedName?.let(::cleanHeader).orEmpty()
    return recipientHeaders.any { raw ->
      val header = cleanHeader(raw)
      val matchesPhone = header.any { it.isDigit() } &&
        header.all { it.isDigit() || it in "+- ()." } &&
        PhoneNumberUtils.normalizeDigits(header) == digits
      // A saved name is accepted only in the conversation opened for this dispatch.
      // The caller also checks the complete composer text before clicking Send.
      matchesPhone || (openedConversation && name.any { it.isLetter() } &&
        header.equals(name, ignoreCase = true))
    }
  }

  /** A share chooser can display another contact in a fresh window. Require the configured number for an image. */
  fun imageRecipientMatches(phone: String, headers: List<String>): Boolean =
    headers.isNotEmpty() && headers.all { recipientMatches(phone, listOf(it)) }

  fun launchMatches(request: Long, text: String?, fileName: String?, textLaunch: Long, shareLaunch: Long): Boolean =
    when {
      text != null -> textLaunch == request
      fileName != null -> shareLaunch == request
      else -> false
    }

  /** Some WhatsApp audio previews hide filenames. Trust only our current targeted share's new AudioPreview window. */
  fun ownedAudioPreviewMatches(request: Long, shareLaunch: Long, previewRequest: Long,
    expectedWindow: Int, actualWindow: Int, fileName: String?, composer: String?, caption: String?): Boolean =
    request == shareLaunch && request == previewRequest && expectedWindow >= 0 && expectedWindow == actualWindow &&
      isOwnedAudioFileName(fileName) && composer.isNullOrBlank() && caption == null

  /** The only audio names the preview checks accept: Insto's own recordings, `instinct_*.m4a`. */
  fun isOwnedAudioFileName(fileName: String?): Boolean =
    fileName != null && fileName.startsWith("instinct_") && fileName.endsWith(".m4a")

  /**
   * An automatic Send touch must name both the chat and what is sent: the recipient's number plus the exact text or
   * the shared file. Without them nothing could prove that the chat on screen is this dispatch's, so it is not armed.
   */
  fun canArmClickSend(recipientPhone: String?, expectedText: String?, expectedFileName: String?): Boolean =
    !recipientPhone.isNullOrBlank() && (expectedText != null || !expectedFileName.isNullOrBlank())

  fun freshShareWindowMatches(request: Long, shareLaunch: Long, launchStartedAt: Long, eventAt: Long,
    windowId: Int, prelaunchWindows: Set<Int>?): Boolean =
    request == shareLaunch && launchStartedAt >= 0 && eventAt >= launchStartedAt && windowId >= 0 &&
      prelaunchWindows != null && windowId !in prelaunchWindows

  fun freshAudioPreviewMatches(request: Long, shareLaunch: Long, launchStartedAt: Long, eventAt: Long,
    windowId: Int, prelaunchWindows: Set<Int>?, className: String?): Boolean =
    freshShareWindowMatches(request, shareLaunch, launchStartedAt, eventAt, windowId, prelaunchWindows) &&
      className?.endsWith(".AudioPreviewActivity") == true

  private fun cleanHeader(value: String): String = value
    .filterNot { it in '\u200e'..'\u200f' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
    .trim()

  fun payloadMatches(text: String?, audioFileName: String?, composerText: String?, attachmentLabels: List<String>): Boolean =
    when {
      audioFileName != null -> attachmentLabels.any { it == audioFileName } &&
        (if (text != null) composerText == text else composerText.isNullOrBlank())
      text != null -> composerText == text
      else -> false // Nothing expected means nothing can be verified: never approve.
    }
}
