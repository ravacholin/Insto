package com.example.backup

import android.content.Context
import com.example.audio.VoiceCaptureAudioFocus
import com.example.phone.DotTracking
import com.example.phone.TravelMode
import com.example.ui.theme.MotionProfile

/** Several preferences files as one, by «file/key». [changed]: after writing. */
internal class AndroidPreferenceFiles(private val context: Context, private val changed: () -> Unit) : PreferencesAccess {
  private fun file(name: String) = AndroidPreferencesAccess(context, name)
  override fun read(key: String): Any? = file(key.substringBefore('/')).read(key.substringAfter('/'))
  override fun write(values: Map<String, Any?>) {
    try {
      values.entries.groupBy({ it.key.substringBefore('/') }, { it.key.substringAfter('/') to it.value })
        .forEach { (name, own) -> file(name).write(own.toMap()) }
    } finally { changed() }
  }
}

/**
 * 1.122.0: the settings that until then only Android's own copy carried: the movement, what Inicio and «Mi día» show, the
 * ongoing notifications, the pause of the audio, Insto Context, the way to travel, the music recognition and when a
 * delayed request to the agent is told. Never what was learned or chosen along the way, nor the Spotify account.
 */
class GeneralSection(access: PreferencesAccess) : PreferencesSection(BackupCategory.GENERAL, access, FIELDS, "Inicio, apariencia y otros") {
  internal companion object {
    private fun word(key: String, valid: (String) -> Boolean) = Field(key) { value -> (value as? String)?.takeIf(valid) }
    /** The names of what is hidden; those this version does not know are ignored when read. */
    private val names = Regex("[a-z_,]{0,1000}")

    val FIELDS = listOf(
      word("insto_appearance/motion_profile") { key -> MotionProfile.entries.any { it.key == key } },
      word("inicio_layout/hidden", names::matches), word("inicio_layout/briefing_hidden", names::matches),
      flag("live_updates/enabled"), flag("live_updates/stopwatch"),
      flag("${VoiceCaptureAudioFocus.PREFS}/${VoiceCaptureAudioFocus.KEY_PAUSE_AUDIO}"),
      flag("context/enabled"), flag("context/ai"), flag("context/remember"),
      word("routes/mode") { name -> TravelMode.entries.any { it.name == name } },
      flag("spotify/music_recovery"), flag("spotify/music_rehear"), flag("spotify/music_learning"),
      number("dot-tracking/delay_minutes") { it in DotTracking.DELAY_CHOICES },
    )
  }
}
