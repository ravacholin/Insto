package com.example.phone

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * The launchable apps and their labels, read once for the whole process and shared by whoever names an app: the
 * interpretation, the executor, the learned phrases, the vocabulary and the pickers. Reading every label is slow, so it
 * never happens on the main thread: whoever runs there suspends in [await].
 *
 * Installing, updating, removing or disabling an app, or changing the language, makes the list stale ([invalidate]).
 * A reading that was under way at that moment is not kept as current: it is read again.
 */
internal class AppCatalog(private val read: () -> List<AppOption>) {
  private class Reading(val generation: Int, val apps: List<AppOption>)

  private val generation = AtomicInteger()
  @Volatile private var last: Reading? = null
  // Not the caller's scope: one waiter that gives up does not cancel the reading the others wait for.
  private val scope = CoroutineScope(SupervisorJob())

  /** The current list, or null when it has to be read (again). */
  fun ready(): List<AppOption>? = last?.takeIf { it.generation == generation.get() }?.apps

  /** The latest list read, even if something changed since. */
  fun latest(): List<AppOption>? = last?.apps

  fun invalidate() { generation.incrementAndGet() }

  /** The list, read on this worker thread if needed; whoever arrives meanwhile gets the same reading. */
  fun load(): List<AppOption> = ready() ?: synchronized(this) {
    repeat(MAX_READINGS) {
      ready()?.let { return it }
      val began = generation.get()
      last = Reading(began, read())
    }
    // It kept changing while it was read: the latest reading serves this caller, and the next one reads again.
    checkNotNull(last).apps
  }

  /** The list, without ever blocking the caller's thread. */
  suspend fun await(io: CoroutineDispatcher = Dispatchers.IO): List<AppOption> =
    ready() ?: scope.async(io) { load() }.await()

  companion object {
    private const val MAX_READINGS = 3
    private var owner: Context? = null
    private var instance: AppCatalog? = null

    /** The process's catalog. */
    @Synchronized fun of(context: Context): AppCatalog {
      val app = context.applicationContext ?: context
      instance?.takeIf { owner === app }?.let { return it }
      return AppCatalog { queryLauncherApps(app) }.also {
        watch(app, it)
        owner = app
        instance = it
      }
    }

    private fun watch(app: Context, catalog: AppCatalog) {
      val packages = IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_REPLACED)
        // Also what disables or enables an app, or one of its launcher icons.
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addDataScheme("package")
      }
      app.registerReceiver(object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = catalog.invalidate()
      }, packages, Context.RECEIVER_NOT_EXPORTED)
      app.registerComponentCallbacks(object : ComponentCallbacks {
        private var locales = app.resources.configuration.locales
        override fun onConfigurationChanged(newConfig: Configuration) {
          if (newConfig.locales == locales) return
          locales = newConfig.locales
          catalog.invalidate()
        }
        @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
      })
    }

    private fun queryLauncherApps(context: Context): List<AppOption> {
      val packageManager = context.packageManager
      val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      return packageManager.queryIntentActivities(query, 0).map {
        AppOption(it.loadLabel(packageManager).toString(), it.activityInfo.packageName)
      }.distinctBy { it.packageName }
    }
  }
}
