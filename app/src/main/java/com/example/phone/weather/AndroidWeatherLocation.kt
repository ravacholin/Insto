package com.example.phone.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

internal class AndroidWeatherLocation(private val context: Context) {
  private val manager get() = context.getSystemService(LocationManager::class.java)

  fun permitted() = granted(Manifest.permission.ACCESS_COARSE_LOCATION) || precise()

  private fun precise() = granted(Manifest.permission.ACCESS_FINE_LOCATION)

  private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  @SuppressLint("MissingPermission")
  fun last(): WeatherFix? {
    if (!permitted()) return null
    return manager?.takeIf(LocationManagerCompat::isLocationEnabled)?.let { locations ->
      locations.allProviders.mapNotNull { provider ->
        runCatching { locations.getLastKnownLocation(provider) }.getOrNull()
      }.maxByOrNull { it.elapsedRealtimeNanos }?.fix()
    }
  }

  @SuppressLint("MissingPermission")
  suspend fun current(): WeatherFix? {
    if (!permitted()) return null
    val locations = manager?.takeIf(LocationManagerCompat::isLocationEnabled) ?: return null
    val providers = listOf("fused", LocationManager.NETWORK_PROVIDER) +
      listOf(LocationManager.GPS_PROVIDER).filter { precise() }
    val provider = providers.firstOrNull { it in locations.allProviders && locations.isProviderEnabled(it) } ?: return null
    return suspendCancellableCoroutine { continuation ->
      val signal = CancellationSignal()
      continuation.invokeOnCancellation { signal.cancel() }
      try {
        LocationManagerCompat.getCurrentLocation(locations, provider, signal, { it.run() }) {
          continuation.resume(it?.fix())
        }
      } catch (_: SecurityException) {
        continuation.resume(null)
      } catch (_: IllegalArgumentException) {
        continuation.resume(null)
      }
    }
  }

  private fun Location.fix(): WeatherFix {
    val age = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos).coerceAtLeast(0) / 1_000_000
    val measuredAt = System.currentTimeMillis() - age
    val timestamp = time.takeIf { abs(it - measuredAt) < 1_000L } ?: measuredAt
    return WeatherFix(WeatherPoint(latitude, longitude), timestamp, approximate = !precise())
  }
}
