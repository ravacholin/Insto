package com.example.ui

import android.content.Context
import androidx.core.content.edit
import com.example.speech.DictationController

/**
 * The last destination of a finished dictation (1.79.0), so its chip goes first next time. Only the destination's
 * name is kept; never the text nor a contact.
 */
internal class DictationDestinationMemory(context: Context) : DictationController.DestinationMemory {
  private val prefs = context.applicationContext.getSharedPreferences("dictation-destination", Context.MODE_PRIVATE)

  override fun read(): DictationController.Destination? = prefs.getString(KEY, null)
    ?.let { name -> DictationController.Destination.entries.firstOrNull { it.name == name } }

  override fun write(destination: DictationController.Destination) {
    prefs.edit { putString(KEY, destination.name) }
  }

  private companion object { const val KEY = "last" }
}
