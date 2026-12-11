package com.example.assist

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.R

object ShortcutHelper {

  private const val SHORTCUT_OPEN_CHAT = "shortcut_open_whatsapp_chat"
  private const val SHORTCUT_RECORD_VOICE = "shortcut_record_whatsapp_voice"

  /** 1.67.0: the shortcuts open and record for the agent ([name], its visible name); null removes them. */
  fun syncShortcuts(context: Context, name: String?) {
    if (name == null) {
      ShortcutManagerCompat.removeDynamicShortcuts(
        context,
        listOf(SHORTCUT_OPEN_CHAT, SHORTCUT_RECORD_VOICE),
      )
      return
    }

    val openChatIntent =
      Intent(context, AssistActivity::class.java).apply {
        action = AssistActivity.ACTION_OPEN_CHAT
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      }

    val recordVoiceIntent =
      Intent(context, TileTrampolineActivity::class.java).apply {
        action = AssistActivity.ACTION_RECORD_AUDIO
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      }

    val openShortcut =
      ShortcutInfoCompat.Builder(context, SHORTCUT_OPEN_CHAT)
        .setShortLabel("Chat $name".take(18))
        .setLongLabel("Abrir el chat con $name")
        .setIcon(IconCompat.createWithResource(context, R.drawable.ic_chat_bubble))
        .setIntent(openChatIntent)
        .build()

    val voiceShortcut =
      ShortcutInfoCompat.Builder(context, SHORTCUT_RECORD_VOICE)
        .setShortLabel("Audio $name".take(18))
        .setLongLabel("Grabar y enviar un audio a $name")
        .setIcon(IconCompat.createWithResource(context, R.drawable.ic_mic_pulse))
        .setIntent(recordVoiceIntent)
        .build()

    ShortcutManagerCompat.setDynamicShortcuts(context, listOf(openShortcut, voiceShortcut))
  }
}
