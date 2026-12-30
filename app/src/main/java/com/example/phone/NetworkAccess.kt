package com.example.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** What Android knows of the default network. [UNVALIDATED]: it offers Internet, but its check has not passed (yet). */
enum class NetworkAccess {
  NONE, UNVALIDATED, VALIDATED;

  companion object {
    fun of(internet: Boolean, validated: Boolean): NetworkAccess = when {
      validated -> VALIDATED
      internet -> UNVALIDATED
      else -> NONE
    }
  }
}

internal fun Context.networkAccess(): NetworkAccess {
  val manager = getSystemService(ConnectivityManager::class.java) ?: return NetworkAccess.NONE
  val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return NetworkAccess.NONE
  return NetworkAccess.of(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
    network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
}
