package com.example.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.phone.PendingRequestStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2026-12 audit: a caller reads only the sources it uses; a source left unread is neither a row nor a failure. */
@RunWith(RobolectricTestRunner::class)
class NowStripSourcesScopeTest {
  private val context: Context get() = ApplicationProvider.getApplicationContext()

  @Test fun theNotificationsReadOnlyWhatTheyCanShowAndNothingElseCountsAsFailed() {
    requireNotNull(PendingRequestStore.of(context).add(null, null, "llamar al plomero", "sin conexión"))

    val full = NowStripSources.reading(context)
    assertTrue(full.items.any { it.kind == NowStrip.Kind.PENDING })

    val running = NowStripSources.reading(context, sources = NowStripSources.RUNNING, slackTracking = false)
    assertTrue(running.items.none { NowStrip.Source.of(it.kind) !in NowStripSources.RUNNING })
    assertTrue(running.failed.all { it in NowStripSources.RUNNING })
    assertEquals(full.items.filter { NowStrip.Source.of(it.kind) in NowStripSources.RUNNING }, running.items)
  }
}
