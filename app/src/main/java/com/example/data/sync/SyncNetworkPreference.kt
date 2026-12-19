package com.example.data.sync

/**
 * Owner-selectable network constraint for Cloud Sync operations (both manual Sync Now and
 * scheduled daily WorkManager background synchronization).
 */
enum class SyncNetworkPreference(val displayLabel: String) {
  WIFI_ONLY("Wi-Fi only (unmetered)"),
  ANY_NETWORK("Wi-Fi or mobile data");

  companion object {
    fun fromStorageValue(raw: String?): SyncNetworkPreference =
      entries.firstOrNull { it.name == raw } ?: WIFI_ONLY
  }
}
