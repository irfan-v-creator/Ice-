package com.example.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.local.DatabaseIntegrityManager
import java.util.concurrent.TimeUnit

/**
 * Manages UID-scoped 24-hour periodic [CloudSyncWorker] scheduling via AndroidX [WorkManager].
 * Always respects the owner's [SyncNetworkPreference] (`UNMETERED` for Wi-Fi only vs `CONNECTED`
 * for any network) and is automatically cancelled on Cloud Sync pause or sign-out.
 */
object DailyCloudSyncScheduler {
  const val TAG_DAILY_CLOUD_SYNC = "icetrack_daily_cloud_sync"
  const val KEY_TARGET_UID = "target_uid"
  const val KEY_NETWORK_PREF = "network_preference"

  fun uniqueWorkName(uid: String): String =
    "icetrack_daily_sync_${DatabaseIntegrityManager.uidToSafeHash(uid)}"

  fun scheduleDailySync(
    context: Context,
    uid: String,
    networkPreference: SyncNetworkPreference
  ) {
    if (uid.isBlank()) return
    val constraints = Constraints.Builder()
      .setRequiredNetworkType(
        when (networkPreference) {
          SyncNetworkPreference.WIFI_ONLY -> NetworkType.UNMETERED
          SyncNetworkPreference.ANY_NETWORK -> NetworkType.CONNECTED
        }
      )
      .build()

    val request = PeriodicWorkRequestBuilder<CloudSyncWorker>(24L, TimeUnit.HOURS)
      .setConstraints(constraints)
      .addTag(TAG_DAILY_CLOUD_SYNC)
      .setInputData(
        workDataOf(
          KEY_TARGET_UID to uid,
          KEY_NETWORK_PREF to networkPreference.name
        )
      )
      .build()

    runCatching {
      WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
        uniqueWorkName(uid),
        ExistingPeriodicWorkPolicy.UPDATE,
        request
      )
    }
  }

  fun cancelDailySync(context: Context, uid: String) {
    if (uid.isBlank()) return
    runCatching {
      WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueWorkName(uid))
    }
  }

  fun cancelAllDailySyncs(context: Context) {
    runCatching {
      WorkManager.getInstance(context.applicationContext).cancelAllWorkByTag(TAG_DAILY_CLOUD_SYNC)
    }
  }
}
