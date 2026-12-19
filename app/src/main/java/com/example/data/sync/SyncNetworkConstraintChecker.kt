package com.example.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Runtime network validator enforcing [SyncNetworkPreference] before Cloud Sync runs.
 * Uses Android's [ConnectivityManager] and [NetworkCapabilities] (requires only normal
 * `ACCESS_NETWORK_STATE` permission).
 */
class SyncNetworkConstraintChecker(
  private val context: Context
) {
  fun isNetworkAllowed(preference: SyncNetworkPreference): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: return false
    val activeNetwork = cm.activeNetwork ?: return false
    val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
    if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
      return false
    }
    return when (preference) {
      SyncNetworkPreference.WIFI_ONLY ->
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
      SyncNetworkPreference.ANY_NETWORK -> true
    }
  }
}
