package com.example.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.session.SessionScopeManager

/**
 * Daily background worker for IceTrack Cloud Sync.
 *
 * Strict safety guarantees:
 * - Only runs when the active authenticated session matches `target_uid` (never opens DBs for
 *   signed-out or switched accounts).
 * - Immediately cancels itself if the owner paused Cloud Sync or disabled daily auto-sync.
 * - Double-checks [SyncNetworkConstraintChecker] at execution time in addition to WorkManager
 *   OS constraints.
 */
class CloudSyncWorker(
  appContext: Context,
  workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

  override suspend fun doWork(): Result {
    val targetUid = inputData.getString(DailyCloudSyncScheduler.KEY_TARGET_UID)
      ?.takeIf { it.isNotBlank() }
      ?: return Result.success()

    val session = SessionScopeManager.getInstance(applicationContext).currentActiveSessionOrNull()
      ?: return Result.success()

    if (session.uid != targetUid || session.mutationGate.isFrozen() || session.reconciliationRequired) {
      return Result.success()
    }

    val meta = runCatching {
      session.syncDatabase.syncStateDao().getWorkspaceMetaSync(targetUid)
    }.getOrNull() ?: return Result.success()

    if (!meta.isLiveSyncActivatedFor(targetUid) || !meta.autoSyncDailyEnabled) {
      DailyCloudSyncScheduler.cancelDailySync(applicationContext, targetUid)
      return Result.success()
    }

    val networkPref = meta.resolvedNetworkPreference()
    val networkChecker = SyncNetworkConstraintChecker(applicationContext)
    if (!networkChecker.isNetworkAllowed(networkPref)) {
      return Result.retry()
    }

    val syncResult = session.cloudSyncRepo.syncNow(forceRetryFailed = true)
    return syncResult.fold(
      onSuccess = { Result.success() },
      onFailure = { error ->
        when {
          error is CloudSyncPausedException && error.reason == SyncBlockReason.NETWORK_CONSTRAINED ->
            Result.retry()
          error is CloudSyncPausedException ->
            Result.success()
          runAttemptCount < 3 ->
            Result.retry()
          else ->
            Result.failure()
        }
      }
    )
  }
}
