package com.example.testsupport

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.phone.AppCatalog
import com.example.phone.RouteRecords
import com.example.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

private var main: TestDispatcher? = null

/** What Android tells Insto when an app is installed, removed or disabled; the shadows install without telling. */
fun appsChanged(context: Context) {
  AppCatalog.of(context).run { invalidate(); load() }
}

/** [Dispatchers.setMain] for tests that build a [MainViewModel]; pair it with [resetMainForTest]. */
@OptIn(ExperimentalCoroutinesApi::class)
fun setMainForTest(dispatcher: TestDispatcher) {
  main = dispatcher
  Dispatchers.setMain(dispatcher)
  // The record of routed requests keeps its own order on the test's clock, and the list of apps is already read.
  RouteRecords.useForTest(dispatcher)
  runCatching { appsChanged(ApplicationProvider.getApplicationContext()) }
}

/**
 * [Dispatchers.resetMain] without the race that failed CI at random: «Dispatchers.Main is used concurrently with
 * setting it». A [MainViewModel] runs work on Dispatchers.IO that resumes on Main; if one resumes while Main is being
 * swapped, kotlinx-coroutines-test throws. So first cancel every view model's coroutines and wait (bounded) until they
 * have finished, letting the test scheduler deliver their cancellations, and only then restore Main.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun resetMainForTest() {
  val models = synchronized(MainViewModel.live) { MainViewModel.live.toList().also { MainViewModel.live.clear() } }
  val jobs = models.map { it.viewModelScope.coroutineContext.job }
  models.forEach { it.viewModelScope.cancel() }
  val scheduler = main?.scheduler
  val deadline = System.nanoTime() + 5_000_000_000L
  while (jobs.any { !it.isCompleted } && System.nanoTime() < deadline) {
    // Cancellations of coroutines waiting on Main are delivered through the test scheduler; time does not advance.
    scheduler?.runCurrent()
    if (jobs.any { !it.isCompleted }) Thread.sleep(2)
  }
  main = null
  RouteRecords.useForTest(null)
  Dispatchers.resetMain()
}
