package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import java.time.ZoneId

/**
 * What the radar adds to an answer at one moment (1.126.0), already in words: [text] for its row, the rain it sees coming ([arrival]) or until
 * when it sees none ([dryUntil]), both only from a radar that can be trusted. [endsAt]: from then on the answer must not say any of it.
 */
data class RainSight(val text: String, val arrival: Long?, val dryUntil: Long?, val endsAt: Long) {
  companion object {
    fun of(said: RadarNote?, now: Long, zone: ZoneId): RainSight? {
      val note = NowcastText.looked(said, now) ?: return null
      return RainSight(NowcastText.seen(note, now, zone)!!, note.startAt.takeIf { note.trusted && note.view == RadarNote.View.ARRIVAL && it > now },
        note.validUntil.takeIf { note.trusted && note.view == RadarNote.View.DRY },
        listOfNotNull(note.at + NowcastText.SEEN_AGE, (note.frameAt + RadarReading.FRAME_AGE).takeIf { note.frameAt > 0 },
          if (note.view == RadarNote.View.DRY) note.validUntil else maxOf(note.startAt, now + MINUTE)).min() + 1)
    }
  }
}

/** The same answer with the radar as it is at [at]: [minutes] are Rainbow's, the ones it already had, and null without them. */
class RainSighted(val at: Long, val minutes: RainOutlook.Minutes?, val sight: RainSight?)
