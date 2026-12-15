package com.example.data.sync

import com.example.data.local.IceTrackDatabase
import com.example.service.EncryptedSafetyBackupService
import com.example.service.VerifiedEncryptedBackupResult

data class RecoveryPreviewSummary(
  val ownerUid: String,
  val generatedAtEpochMs: Long,
  val localRecordTotal: Int,
  val cloudRecordTotal: Int,
  val matchedRecords: Int,
  val toUploadFromLocal: Int,
  val toPullFromCloud: Int,
  val collidingIdsToRemapSafely: Int,
  val conflictsRequiringOwnerDecision: Int,
  val backupSha256Prefix: String,
  val summaryLines: List<String>
)

data class PreFlightReadinessReport(
  val ownerUid: String,
  val verifiedEncryptedBackupReady: Boolean,
  val backupSha256: String?,
  val backupVerifiedAtMs: Long?,
  val nonDestructiveComparisonReady: Boolean,
  val comparisonSummaryJson: String?,
  val recoveryPreviewReady: Boolean,
  val ownerApprovalRecorded: Boolean,
  val ownerApprovedAtMs: Long?,
  val allPreFlightChecksPassed: Boolean,
  val productionPauseStillActive: Boolean,
  val remainingBlockers: List<String>
) {
  /**
   * Activation is ONLY permitted when BOTH:
   * 1. All 4 mandatory pre-flight checks have passed, AND
   * 2. The owner has separately authorized lifting [CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED].
   */
  val canActivateLiveCloudSync: Boolean
    get() = allPreFlightChecksPassed && !productionPauseStillActive
}

/**
 * Enforces the mandatory 4-step Pre-Activation Safety Gate prior to enabling live Cloud Sync:
 *  1. Verified AES-256-GCM encrypted safety backup (round-trip decrypted + SHA-256 + ownerUid checked).
 *  2. Non-destructive local vs cloud comparison report (zero writes to Room or Firestore).
 *  3. Recovery preview summarizing what will upload, pull, remap, or require conflict review.
 *  4. Explicit owner approval timestamp persisted per-UID in `sync_workspace_meta`.
 *
 * Keeps [CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED] strictly respected at all times.
 */
class CloudSyncActivationPreFlight(
  private val syncDb: IceTrackSyncDatabase,
  private val syncPolicy: CloudSyncSafetyPolicy = CloudSyncSafetyGate
) {

  suspend fun createAndRecordVerifiedBackup(
    localDb: IceTrackDatabase,
    uid: String,
    passphrase: String
  ): Result<VerifiedEncryptedBackupResult> {
    val result = EncryptedSafetyBackupService.createAndVerifyEncryptedBackup(
      db = localDb,
      ownerUid = uid,
      passphrase = passphrase
    )
    if (result.isSuccess) {
      val verified = result.getOrThrow()
      val dao = syncDb.syncStateDao()
      val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
      dao.upsertWorkspaceMeta(
        prev.copy(
          preFlightBackupSha256 = verified.envelopeSha256,
          preFlightBackupVerifiedAtMs = verified.createdAtEpochMs
        )
      )
    }
    return result
  }

  suspend fun runAndRecordComparison(
    syncRepository: CloudSyncRepository,
    uid: String
  ): Result<SyncComparisonReport> {
    val comparisonResult = syncRepository.runNonDestructiveComparison(uid)
    if (comparisonResult.isSuccess) {
      val report = comparisonResult.getOrThrow()
      val dao = syncDb.syncStateDao()
      val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
      dao.upsertWorkspaceMeta(
        prev.copy(
          preFlightComparisonSummaryJson = report.toSummaryJson()
        )
      )
    }
    return comparisonResult
  }

  fun buildRecoveryPreview(
    uid: String,
    backup: VerifiedEncryptedBackupResult,
    comparison: SyncComparisonReport
  ): RecoveryPreviewSummary {
    val lines = buildList {
      add("Verified encrypted backup SHA-256: ${backup.envelopeSha256.take(16)}… (Schema V${backup.schemaVersion})")
      add("Local records: ${comparison.totalLocalRecords} | Cloud records: ${comparison.totalCloudRecords}")
      add("Already matched: ${comparison.matchedRecords}")
      add("Local-only records to upload safely: ${comparison.localOnlyRecords}")
      add("Cloud-only records to pull safely: ${comparison.cloudOnlyRecords}")
      if (comparison.potentialIdCollisions > 0) {
        add("Multi-device ID collisions to remap without overwrite: ${comparison.potentialIdCollisions}")
      }
      if (comparison.potentialConflicts > 0) {
        add("Diverged records held for explicit owner review: ${comparison.potentialConflicts}")
      } else {
        add("Zero silent overwrites: no unresolved conflicts detected.")
      }
    }
    return RecoveryPreviewSummary(
      ownerUid = uid,
      generatedAtEpochMs = System.currentTimeMillis(),
      localRecordTotal = comparison.totalLocalRecords,
      cloudRecordTotal = comparison.totalCloudRecords,
      matchedRecords = comparison.matchedRecords,
      toUploadFromLocal = comparison.localOnlyRecords,
      toPullFromCloud = comparison.cloudOnlyRecords,
      collidingIdsToRemapSafely = comparison.potentialIdCollisions,
      conflictsRequiringOwnerDecision = comparison.potentialConflicts,
      backupSha256Prefix = backup.envelopeSha256.take(16),
      summaryLines = lines
    )
  }

  /**
   * Records explicit owner approval ONLY after both verified encrypted backup and non-destructive
   * local/cloud comparison have already been completed and persisted for this UID.
   */
  suspend fun recordOwnerApproval(
    uid: String,
    ownerExplicitlyConfirmed: Boolean,
    nowMs: Long = System.currentTimeMillis()
  ): Result<PreFlightReadinessReport> {
    if (!ownerExplicitlyConfirmed) {
      return Result.failure(IllegalArgumentException("Explicit owner confirmation is required."))
    }
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid)
      ?: return Result.failure(IllegalStateException("Complete encrypted backup and local/cloud comparison first."))

    if (prev.preFlightBackupSha256.isNullOrBlank() || prev.preFlightBackupVerifiedAtMs == null) {
      return Result.failure(IllegalStateException("Cannot record approval before a verified encrypted safety backup exists."))
    }
    if (prev.preFlightComparisonSummaryJson.isNullOrBlank()) {
      return Result.failure(IllegalStateException("Cannot record approval before local vs cloud comparison completes."))
    }

    dao.upsertWorkspaceMeta(prev.copy(ownerActivationApprovedAtMs = nowMs))
    return Result.success(evaluateReadiness(uid))
  }

  suspend fun revokeOwnerApproval(uid: String) {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid) ?: return
    dao.upsertWorkspaceMeta(prev.copy(ownerActivationApprovedAtMs = null))
  }

  suspend fun evaluateReadiness(uid: String): PreFlightReadinessReport {
    val meta = syncDb.syncStateDao().getWorkspaceMetaSync(uid)
    val backupOk = !meta?.preFlightBackupSha256.isNullOrBlank() && (meta?.preFlightBackupVerifiedAtMs ?: 0L) > 0L
    val comparisonOk = !meta?.preFlightComparisonSummaryJson.isNullOrBlank()
    val previewOk = backupOk && comparisonOk
    val approvalOk = (meta?.ownerActivationApprovedAtMs ?: 0L) > 0L && previewOk
    val pauseActive = syncPolicy.isPhase1SyncPaused

    val blockers = buildList {
      if (!backupOk) add("Verified AES-256-GCM encrypted safety backup required.")
      if (!comparisonOk) add("Non-destructive local vs cloud comparison required.")
      if (!previewOk) add("Recovery preview unavailable until backup and comparison complete.")
      if (!approvalOk) add("Explicit owner activation approval required.")
      if (pauseActive) add("CloudSyncSafetyGate remains paused pending separate owner authorization to deploy & activate.")
    }

    return PreFlightReadinessReport(
      ownerUid = uid,
      verifiedEncryptedBackupReady = backupOk,
      backupSha256 = meta?.preFlightBackupSha256,
      backupVerifiedAtMs = meta?.preFlightBackupVerifiedAtMs,
      nonDestructiveComparisonReady = comparisonOk,
      comparisonSummaryJson = meta?.preFlightComparisonSummaryJson,
      recoveryPreviewReady = previewOk,
      ownerApprovalRecorded = approvalOk,
      ownerApprovedAtMs = meta?.ownerActivationApprovedAtMs,
      allPreFlightChecksPassed = backupOk && comparisonOk && previewOk && approvalOk,
      productionPauseStillActive = pauseActive,
      remainingBlockers = blockers
    )
  }
}
