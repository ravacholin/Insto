package com.example

import android.content.Context
import com.example.phone.DotSlackInbox
import com.example.phone.DotSlackSettings
import com.example.phone.RemoteOperation
import com.example.phone.InstinctProposalProtocol
import com.example.phone.SlackThread
import java.util.concurrent.atomic.AtomicLong

/**
 * Flow tests' way in since 1.67.0: one message of the agent in its Slack DM, already accepted by [DotSlackInbox]'s
 * filter, into the journal and the same validation as a real read. No network.
 */
internal object SlackFlow {
  const val DM = "D0TESTDM"
  private val next = AtomicLong(1_800_000_000L)

  fun post(context: Context, text: String, thread: String? = null, ts: String = "${next.incrementAndGet()}.000100"): String {
    DotSlackInbox.admit(context.applicationContext, SlackThread(DM, thread ?: ts), ts, InstinctProposalProtocol.orders(text),
      operation = RemoteOperation.idOf(text), malformed = RemoteOperation.malformed(text),
      identity = RemoteOperation.identity(DotSlackSettings(context).config()))
    return ts
  }
}
