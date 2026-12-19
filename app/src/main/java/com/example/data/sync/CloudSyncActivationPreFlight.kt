package com.example.data.sync

import android.content.Context
import com.example.data.local.IceTrackDatabase
import com.example.service.EncryptedSafetyBackupService
import com.example.service.VerifiedEncryptedBackupResult
import com.example.session.SessionMutationGate
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
  val summaryLines: List<String>,
  val liveRulesStatus: LiveRulesCompatibilityStatus = LiveRulesCompatibilityStatus.V6_COMPATIBLE,
  val remoteWorkspaceSchemaVersion: Int? = null,
  val blockedV6Collections: List<String> = emptyList()
)

data class PreFlightReadinessReport(
  val ownerUid: String,
  val verifiedEncryptedBackupReady: Boolean,
  val backupSha256: String?,
  val backupVerifiedAtMs: Long?,
  val backupFilePath: String? = null,
  val nonDestructiveComparisonReady: Boolean,
  val comparisonSummaryJson: String?,
  val liveRulesCompatibilityStatus: LiveRulesCompatibilityStatus? = null,
  val recoveryPreviewReady: Boolean,
  val ownerApprovalRecorded: Boolean,
  val ownerApprovedAtMs: Long?,
  val allPreFlightChecksPassed: Boolean,
  val productionPauseStillActive: Boolean,
  val remainingBlockers: List<String>,
  val backupStale: Boolean = false,
  val comparisonStale: Boolean = false,
  val approvalInvalidatedReason: String? = null,
  val externalBackupExported: Boolean = false,
  val externalBackupExportedAtMs: Long? = null,
  val initialSyncCompleted: Boolean = false,
  val initialSyncAuthorizedAtMs: Long? = null
) {
  /**
   * True when all 4 pre-flight steps, SAF external encrypted backup export, and V6 live rules
   * checks pass freshly for the current local DB and cloud state (enabling the owner to tap
   * "Activate Live Cloud Sync").
   */
  val isReadyToActivateLiveSync: Boolean
    get() = allPreFlightChecksPassed &&
      externalBackupExported &&
      !backupStale &&
      !comparisonStale &&
      liveRulesCompatibilityStatus == LiveRulesCompatibilityStatus.V6_COMPATIBLE

  /**
   * Initial production activation is ONLY permitted when:
   * 1. All 4 mandatory pre-flight checks have passed AND are fresh for the current local DB & cloud state,
   * 2. A verified external encrypted backup copy has been exported & SHA-256 read-back verified,
   * 3. Live Firestore rules are explicitly verified V6_COMPATIBLE, AND
   * 4. The owner has explicitly lifted the pause for this UID (or policy override).
   */
  val canActivateLiveCloudSync: Boolean
    get() = isReadyToActivateLiveSync && !productionPauseStillActive
}

sealed interface OnboardingAuthorizationDecision {
  data object RoutineSyncAuthorized : OnboardingAuthorizationDecision
  data class InitialActivationAuthorized(val report: PreFlightReadinessReport) : OnboardingAuthorizationDecision
  data class Blocked(val reason: String, val blockers: List<String>) : OnboardingAuthorizationDecision
}

/**
 * Enforces the mandatory 4-step Pre-Activation Safety Gate prior to enabling live Cloud Sync:
 *  1. Verified AES-256-GCM encrypted safety backup (round-trip decrypted + SHA-256 + ownerUid +
 *     local DB revision bound).
 *  2. Non-destructive local vs cloud comparison report + live Firestore V6 rules compatibility probe
 *     (zero writes to Room or Firestore, bound to local DB revision & cloud state fingerprint).
 *  3. Recovery preview summarizing what will upload, pull, remap, or require conflict review.
 *  4. Explicit owner approval timestamp persisted per-UID in `sync_workspace_meta` and bound to
 *     `(ownerUid, localDbRevision, cloudStateFingerprint)` so any subsequent local or cloud mutation
 *     automatically invalidates stale approval.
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
    passphrase: String,
    appContext: Context? = null,
    mutationGate: SessionMutationGate? = null
  ): Result<VerifiedEncryptedBackupResult> = withContext(Dispatchers.IO) {
    val pairResult: Result<Pair<VerifiedEncryptedBackupResult, String>> = if (mutationGate != null) {
      mutationGate.withGuardedRead {
        val rev = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
        EncryptedSafetyBackupService.createAndVerifyEncryptedBackup(
          db = localDb,
          ownerUid = uid,
          passphrase = passphrase
        ).map { it to rev }
      }
    } else {
      val rev = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
      EncryptedSafetyBackupService.createAndVerifyEncryptedBackup(
        db = localDb,
        ownerUid = uid,
        passphrase = passphrase
      ).map { it to rev }
    }

    if (pairResult.isSuccess) {
      val (verified, localDbRevision) = pairResult.getOrThrow()
      val savedFilePath = appContext?.let { ctx ->
        writePrivateSafetyBackupFile(
          context = ctx,
          uid = uid,
          createdAtEpochMs = verified.createdAtEpochMs,
          encryptedEnvelopeJson = verified.encryptedEnvelopeJson
        )
      }
      val dao = syncDb.syncStateDao()
      val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
      val invalidateApproval = prev.ownerActivationApprovedAtMs != null &&
        !prev.preFlightApprovedLocalDbRevision.isNullOrBlank() &&
        prev.preFlightApprovedLocalDbRevision != localDbRevision
      dao.upsertWorkspaceMeta(
        prev.copy(
          preFlightBackupSha256 = verified.envelopeSha256,
          preFlightBackupVerifiedAtMs = verified.createdAtEpochMs,
          preFlightBackupFilePath = savedFilePath ?: prev.preFlightBackupFilePath,
          preFlightLocalDbRevision = localDbRevision,
          preFlightBackupExportedAtMs = null,
          ownerActivationApprovedAtMs = if (invalidateApproval) null else prev.ownerActivationApprovedAtMs,
          preFlightApprovedLocalDbRevision = if (invalidateApproval) null else prev.preFlightApprovedLocalDbRevision,
          preFlightApprovedCloudFingerprint = if (invalidateApproval) null else prev.preFlightApprovedCloudFingerprint
        )
      )
    }
    pairResult.map { it.first }
  }

  /**
   * Verifies that bytes read back from an external user-selected SAF destination represent the
   * exact untampered encrypted backup envelope for this owner UID whose canonical `envelopeSha256`
   * matches `preFlightBackupSha256`, before persisting `preFlightBackupExportedAtMs`.
   */
  suspend fun recordVerifiedExternalBackupExport(
    uid: String,
    exportedBytes: ByteArray,
    nowMs: Long = System.currentTimeMillis()
  ): Result<Long> = withContext(Dispatchers.IO) {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid)
      ?: return@withContext Result.failure(IllegalStateException("Create and verify an encrypted backup first."))
    val expectedSha = prev.preFlightBackupSha256
      ?: return@withContext Result.failure(IllegalStateException("No verified encrypted backup hash recorded."))

    val parsed = runCatching {
      com.example.service.StrictJson.parseObject(String(exportedBytes, Charsets.UTF_8))
    }.getOrElse {
      return@withContext Result.failure(
        IllegalStateException("Exported backup file is not valid JSON — file may be truncated or corrupted.")
      )
    }

    val app = parsed["app"] as? String
    val formatVersion = (parsed["formatVersion"] as? Number)?.toInt() ?: 0
    val ownerUid = parsed["ownerUid"] as? String
    val schemaVersion = (parsed["schemaVersion"] as? Number)?.toInt() ?: 0
    val createdAt = (parsed["createdAtEpochMs"] as? Number)?.toLong() ?: 0L
    val kdfIterations = (parsed["kdfIterations"] as? Number)?.toInt() ?: 0
    val saltB64 = parsed["saltBase64"] as? String
    val ivB64 = parsed["ivBase64"] as? String
    val cipherB64 = parsed["ciphertextBase64"] as? String
    val plaintextSha = parsed["plaintextSha256"] as? String
    val embeddedEnvelopeSha = parsed["envelopeSha256"] as? String

    if (app != "IceTrackEncryptedBackup" ||
      ownerUid != uid ||
      saltB64.isNullOrBlank() ||
      ivB64.isNullOrBlank() ||
      cipherB64.isNullOrBlank() ||
      plaintextSha.isNullOrBlank() ||
      embeddedEnvelopeSha.isNullOrBlank()
    ) {
      return@withContext Result.failure(
        IllegalStateException("Exported backup envelope metadata or owner UID mismatch.")
      )
    }

    val canonicalBody = "$formatVersion|$ownerUid|$schemaVersion|$createdAt|$kdfIterations|$saltB64|$ivB64|$cipherB64|$plaintextSha"
    val recomputedEnvelopeSha = com.example.domain.engine.CloudSyncConflictEngine.computeSha256(canonicalBody)
    if (!recomputedEnvelopeSha.equals(embeddedEnvelopeSha, ignoreCase = true) ||
      !recomputedEnvelopeSha.equals(expectedSha, ignoreCase = true)
    ) {
      return@withContext Result.failure(
        IllegalStateException("Exported backup SHA-256 mismatch — file may be truncated or tampered.")
      )
    }
    dao.upsertWorkspaceMeta(prev.copy(preFlightBackupExportedAtMs = nowMs))
    Result.success(nowMs)
  }

  private fun writePrivateSafetyBackupFile(
    context: Context,
    uid: String,
    createdAtEpochMs: Long,
    encryptedEnvelopeJson: String
  ): String? = runCatching {
    val uidHash = MessageDigest.getInstance("SHA-256")
      .digest(uid.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
      .take(16)
    val dir = File(File(context.filesDir, "safety_backups"), uidHash)
    if (!dir.exists()) dir.mkdirs()
    val targetFile = File(dir, "icetrack_safety_backup_${createdAtEpochMs}.enc.json")
    val tempFile = File(dir, "icetrack_safety_backup_${createdAtEpochMs}.enc.json.tmp")
    tempFile.writeText(encryptedEnvelopeJson, Charsets.UTF_8)
    if (!tempFile.renameTo(targetFile)) {
      targetFile.writeText(encryptedEnvelopeJson, Charsets.UTF_8)
      tempFile.delete()
    }
    targetFile.absolutePath
  }.getOrNull()

  suspend fun runAndRecordComparison(
    syncRepository: CloudSyncRepository,
    uid: String
  ): Result<SyncComparisonReport> {
    val localDbRevision = runCatching { syncRepository.computeCurrentLocalDbRevision() }.getOrNull()
    val comparisonResult = syncRepository.runNonDestructiveComparison(uid)
    if (comparisonResult.isSuccess) {
      val report = comparisonResult.getOrThrow()
      val dao = syncDb.syncStateDao()
      val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
      val approvalStaleDueToLocal = prev.ownerActivationApprovedAtMs != null &&
        !localDbRevision.isNullOrBlank() &&
        !prev.preFlightApprovedLocalDbRevision.isNullOrBlank() &&
        prev.preFlightApprovedLocalDbRevision != localDbRevision
      val approvalStaleDueToCloud = prev.ownerActivationApprovedAtMs != null &&
        report.cloudStateFingerprint.isNotBlank() &&
        !prev.preFlightApprovedCloudFingerprint.isNullOrBlank() &&
        prev.preFlightApprovedCloudFingerprint != report.cloudStateFingerprint
      val invalidateApproval = approvalStaleDueToLocal || approvalStaleDueToCloud
      dao.upsertWorkspaceMeta(
        prev.copy(
          preFlightComparisonSummaryJson = report.toSummaryJson(),
          preFlightLiveRulesStatus = report.liveRulesStatus.name,
          preFlightComparisonLocalDbRevision = localDbRevision ?: prev.preFlightComparisonLocalDbRevision,
          preFlightComparisonCloudFingerprint = report.cloudStateFingerprint.ifBlank { prev.preFlightComparisonCloudFingerprint },
          ownerActivationApprovedAtMs = if (invalidateApproval) null else prev.ownerActivationApprovedAtMs,
          preFlightApprovedLocalDbRevision = if (invalidateApproval) null else prev.preFlightApprovedLocalDbRevision,
          preFlightApprovedCloudFingerprint = if (invalidateApproval) null else prev.preFlightApprovedCloudFingerprint
        )
      )
    }
    return comparisonResult
  }

  fun buildRecoveryPreview(
    uid: String,
    backup: VerifiedEncryptedBackupResult,
    comparison: SyncComparisonReport
  ): RecoveryPreviewSummary = buildRecoveryPreview(
    uid = uid,
    backupSha256 = backup.envelopeSha256,
    schemaVersion = backup.schemaVersion,
    comparison = comparison
  )

  fun buildRecoveryPreview(
    uid: String,
    backupSha256: String,
    schemaVersion: Int = 6,
    comparison: SyncComparisonReport
  ): RecoveryPreviewSummary {
    val lines = buildList {
      add("Verified encrypted backup SHA-256: ${backupSha256.take(16)}… (Schema V$schemaVersion)")
      val schemaLabel = when {
        !comparison.remoteWorkspaceExists -> "Cloud workspace not initialized yet (clean first sync)"
        comparison.remoteWorkspaceSchemaVersion != null -> "Cloud workspace schema: V${comparison.remoteWorkspaceSchemaVersion}"
        else -> "Cloud workspace detected (legacy schema)"
      }
      add(schemaLabel)
      add("Live Firestore rules check: ${comparison.liveRulesStatus.displayLabel}")
      if (comparison.blockedV6Collections.isNotEmpty()) {
        add("Blocked V6 collections pending rules deployment: ${comparison.blockedV6Collections.joinToString(", ")}")
      }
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
      backupSha256Prefix = backupSha256.take(16),
      summaryLines = lines,
      liveRulesStatus = comparison.liveRulesStatus,
      remoteWorkspaceSchemaVersion = comparison.remoteWorkspaceSchemaVersion,
      blockedV6Collections = comparison.blockedV6Collections
    )
  }

  /**
   * Invalidates a persisted owner activation approval if the local Room DB revision or cloud state
   * fingerprint has changed since approval was recorded.
   *
   * @return `true` if a previously recorded approval was invalidated.
   */
  suspend fun invalidateStaleApprovalIfChanged(
    uid: String,
    currentLocalDbRevision: String,
    latestCloudFingerprint: String? = null
  ): Boolean {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid) ?: return false
    if (prev.ownerActivationApprovedAtMs == null) return false

    val localChanged = !prev.preFlightApprovedLocalDbRevision.isNullOrBlank() &&
      prev.preFlightApprovedLocalDbRevision != currentLocalDbRevision
    val cloudChanged = !latestCloudFingerprint.isNullOrBlank() &&
      !prev.preFlightApprovedCloudFingerprint.isNullOrBlank() &&
      prev.preFlightApprovedCloudFingerprint != latestCloudFingerprint

    if (localChanged || cloudChanged) {
      dao.upsertWorkspaceMeta(
        prev.copy(
          ownerActivationApprovedAtMs = null,
          preFlightApprovedLocalDbRevision = null,
          preFlightApprovedCloudFingerprint = null
        )
      )
      return true
    }
    return false
  }

  /**
   * Records explicit owner approval ONLY after both verified encrypted backup and non-destructive
   * local/cloud comparison have completed and match the current local DB revision & cloud state.
   */
  suspend fun recordOwnerApproval(
    uid: String,
    ownerExplicitlyConfirmed: Boolean,
    nowMs: Long = System.currentTimeMillis(),
    currentLocalDbRevision: String? = null,
    latestCloudFingerprint: String? = null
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
    if (!prev.preFlightLocalDbRevision.isNullOrBlank() &&
      !prev.preFlightComparisonLocalDbRevision.isNullOrBlank() &&
      prev.preFlightLocalDbRevision != prev.preFlightComparisonLocalDbRevision
    ) {
      return Result.failure(
        IllegalStateException("Local data changed between backup and comparison. Re-create backup and re-run comparison before confirming.")
      )
    }
    if (!currentLocalDbRevision.isNullOrBlank()) {
      if (!prev.preFlightLocalDbRevision.isNullOrBlank() && prev.preFlightLocalDbRevision != currentLocalDbRevision) {
        return Result.failure(
          IllegalStateException("Encrypted safety backup is stale because local business data changed. Re-create backup before confirming.")
        )
      }
      if (!prev.preFlightComparisonLocalDbRevision.isNullOrBlank() && prev.preFlightComparisonLocalDbRevision != currentLocalDbRevision) {
        return Result.failure(
          IllegalStateException("Local vs cloud comparison is stale because local business data changed. Re-run comparison before confirming.")
        )
      }
    }
    if (!latestCloudFingerprint.isNullOrBlank() &&
      !prev.preFlightComparisonCloudFingerprint.isNullOrBlank() &&
      prev.preFlightComparisonCloudFingerprint != latestCloudFingerprint
    ) {
      return Result.failure(
        IllegalStateException("Cloud workspace state changed since last comparison. Re-run comparison before confirming.")
      )
    }

    val boundLocalRev = currentLocalDbRevision
      ?: prev.preFlightLocalDbRevision
      ?: prev.preFlightComparisonLocalDbRevision
    val boundCloudFp = latestCloudFingerprint ?: prev.preFlightComparisonCloudFingerprint

    dao.upsertWorkspaceMeta(
      prev.copy(
        ownerActivationApprovedAtMs = nowMs,
        preFlightApprovedLocalDbRevision = boundLocalRev,
        preFlightApprovedCloudFingerprint = boundCloudFp
      )
    )
    return Result.success(
      evaluateReadiness(
        uid = uid,
        currentLocalDbRevision = currentLocalDbRevision,
        latestCloudFingerprint = latestCloudFingerprint
      )
    )
  }

  suspend fun revokeOwnerApproval(uid: String) {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid) ?: return
    dao.upsertWorkspaceMeta(
      prev.copy(
        ownerActivationApprovedAtMs = null,
        preFlightApprovedLocalDbRevision = null,
        preFlightApprovedCloudFingerprint = null
      )
    )
  }

  suspend fun evaluateReadiness(
    uid: String,
    currentLocalDbRevision: String? = null,
    latestCloudFingerprint: String? = null,
    uidLiveSyncActivated: Boolean = false
  ): PreFlightReadinessReport {
    val meta = syncDb.syncStateDao().getWorkspaceMetaSync(uid)
    val backupRecorded = !meta?.preFlightBackupSha256.isNullOrBlank() && (meta?.preFlightBackupVerifiedAtMs ?: 0L) > 0L
    val comparisonRecorded = !meta?.preFlightComparisonSummaryJson.isNullOrBlank()

    val backupStale = backupRecorded && (
      (!currentLocalDbRevision.isNullOrBlank() &&
        !meta?.preFlightLocalDbRevision.isNullOrBlank() &&
        meta?.preFlightLocalDbRevision != currentLocalDbRevision) ||
      (!meta?.preFlightLocalDbRevision.isNullOrBlank() &&
        !meta?.preFlightComparisonLocalDbRevision.isNullOrBlank() &&
        meta?.preFlightLocalDbRevision != meta?.preFlightComparisonLocalDbRevision)
    )

    val comparisonStale = comparisonRecorded && (
      (!currentLocalDbRevision.isNullOrBlank() &&
        !meta?.preFlightComparisonLocalDbRevision.isNullOrBlank() &&
        meta?.preFlightComparisonLocalDbRevision != currentLocalDbRevision) ||
      (!latestCloudFingerprint.isNullOrBlank() &&
        !meta?.preFlightComparisonCloudFingerprint.isNullOrBlank() &&
        meta?.preFlightComparisonCloudFingerprint != latestCloudFingerprint)
    )

    val approvalRecorded = (meta?.ownerActivationApprovedAtMs ?: 0L) > 0L
    val approvalLocalMismatch = approvalRecorded &&
      !currentLocalDbRevision.isNullOrBlank() &&
      !meta?.preFlightApprovedLocalDbRevision.isNullOrBlank() &&
      meta?.preFlightApprovedLocalDbRevision != currentLocalDbRevision
    val approvalCloudMismatch = approvalRecorded &&
      !latestCloudFingerprint.isNullOrBlank() &&
      !meta?.preFlightApprovedCloudFingerprint.isNullOrBlank() &&
      meta?.preFlightApprovedCloudFingerprint != latestCloudFingerprint

    val approvalInvalidatedReason = when {
      approvalLocalMismatch -> "Local business data changed after owner confirmation — re-verify backup, comparison, and confirmation."
      approvalCloudMismatch -> "Cloud workspace changed after owner confirmation — re-run comparison and re-confirm."
      approvalRecorded && (backupStale || comparisonStale) -> "Pre-flight backup or comparison became stale — re-verify before activating."
      else -> null
    }

    val backupOk = backupRecorded && !backupStale
    val comparisonOk = comparisonRecorded && !comparisonStale
    val previewOk = backupOk && comparisonOk
    val approvalOk = approvalRecorded && previewOk && approvalInvalidatedReason == null
    val effectiveUidActivated = uidLiveSyncActivated || (meta?.isLiveSyncActivatedFor(uid) == true)
    val pauseDecision = syncPolicy.checkSyncAllowedForUid(
      uid = uid,
      uidLiveSyncActivated = effectiveUidActivated
    )
    val pauseActive = pauseDecision is SyncGateDecision.Blocked && pauseDecision.reason == SyncBlockReason.PHASE1_PAUSED
    val liveRulesStatus = meta?.preFlightLiveRulesStatus?.let { raw ->
      runCatching { LiveRulesCompatibilityStatus.valueOf(raw) }.getOrNull()
    }
    val externalExportedAt = meta?.preFlightBackupExportedAtMs?.takeIf { it > 0L }
    val externalExportReady = externalExportedAt != null && !backupStale
    val initialSyncDone = (meta?.initialSyncAuthorizedAtMs ?: 0L) > 0L &&
      meta?.initialSyncAuthorizedUid == uid

    val blockers = buildList {
      if (!backupRecorded) {
        add("Verified AES-256-GCM encrypted safety backup required.")
      } else if (backupStale) {
        add("Encrypted safety backup is outdated after recent local edits — create a fresh verified backup.")
      }
      if (backupRecorded && !externalExportReady) {
        add("Verified external encrypted backup copy (SAF export + SHA-256 read-back check) required before initial live activation.")
      }
      if (!comparisonRecorded) {
        add("Non-destructive local vs cloud comparison required.")
      } else if (comparisonStale) {
        add("Local vs cloud comparison is outdated after recent changes — re-run read-only comparison.")
      }
      if (liveRulesStatus == LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED) {
        add("Live Firestore V6 security rules must be deployed (with separate owner authorization) before activating live sync.")
      } else if (liveRulesStatus == null || liveRulesStatus != LiveRulesCompatibilityStatus.V6_COMPATIBLE) {
        add("Live Firestore V6 rules compatibility has not been verified yet.")
      }
      if (!previewOk) add("Recovery preview unavailable until fresh backup and comparison complete.")
      if (approvalInvalidatedReason != null) {
        add(approvalInvalidatedReason)
      } else if (!approvalOk) {
        add("Explicit owner activation approval required.")
      }
      if (pauseActive) add("CloudSyncSafetyGate remains paused pending separate owner authorization to deploy & activate.")
    }

    return PreFlightReadinessReport(
      ownerUid = uid,
      verifiedEncryptedBackupReady = backupOk,
      backupSha256 = meta?.preFlightBackupSha256,
      backupVerifiedAtMs = meta?.preFlightBackupVerifiedAtMs,
      backupFilePath = meta?.preFlightBackupFilePath,
      nonDestructiveComparisonReady = comparisonOk,
      comparisonSummaryJson = meta?.preFlightComparisonSummaryJson,
      liveRulesCompatibilityStatus = liveRulesStatus,
      recoveryPreviewReady = previewOk,
      ownerApprovalRecorded = approvalOk,
      ownerApprovedAtMs = if (approvalOk) meta?.ownerActivationApprovedAtMs else null,
      allPreFlightChecksPassed = backupOk && comparisonOk && previewOk && approvalOk,
      productionPauseStillActive = pauseActive,
      remainingBlockers = blockers,
      backupStale = backupStale,
      comparisonStale = comparisonStale,
      approvalInvalidatedReason = approvalInvalidatedReason,
      externalBackupExported = externalExportReady,
      externalBackupExportedAtMs = if (externalExportReady) externalExportedAt else null,
      initialSyncCompleted = initialSyncDone,
      initialSyncAuthorizedAtMs = if (initialSyncDone) meta?.initialSyncAuthorizedAtMs else null
    )
  }

  /**
   * Authoritative runtime gate invoked by repository & transport entry points before any live sync
   * or cloud write. Cleanly separates one-time initial production onboarding (which strictly requires
   * verified external encrypted backup, V6 live rules compatibility, fresh comparison, and non-stale
   * UID-bound owner approval) from subsequent routine synchronization.
   */
  suspend fun verifyOnboardingAuthorizationForLiveSync(
    uid: String,
    currentLocalDbRevision: String,
    latestCloudFingerprint: String? = null,
    uidLiveSyncActivated: Boolean = false
  ): OnboardingAuthorizationDecision {
    val meta = syncDb.syncStateDao().getWorkspaceMetaSync(uid)
    val effectiveUidActivated = uidLiveSyncActivated || (meta?.isLiveSyncActivatedFor(uid) == true)
    val gateDecision = syncPolicy.checkSyncAllowedForUid(
      uid = uid,
      uidLiveSyncActivated = effectiveUidActivated
    )
    if (gateDecision is SyncGateDecision.Blocked && gateDecision.reason == SyncBlockReason.PHASE1_PAUSED) {
      return OnboardingAuthorizationDecision.Blocked(
        reason = SyncBlockReason.PHASE1_PAUSED.userMessage,
        blockers = listOf(SyncBlockReason.PHASE1_PAUSED.userMessage)
      )
    }
    if (meta != null &&
      (meta.initialSyncAuthorizedAtMs ?: 0L) > 0L &&
      meta.initialSyncAuthorizedUid == uid &&
      !meta.initialSyncAuthorizedBackupSha256.isNullOrBlank()
    ) {
      return OnboardingAuthorizationDecision.RoutineSyncAuthorized
    }

    val report = evaluateReadiness(
      uid = uid,
      currentLocalDbRevision = currentLocalDbRevision,
      latestCloudFingerprint = latestCloudFingerprint,
      uidLiveSyncActivated = effectiveUidActivated
    )
    if (!report.canActivateLiveCloudSync) {
      val summary = report.remainingBlockers.joinToString(" ")
        .ifBlank { SyncBlockReason.PREFLIGHT_REQUIRED.userMessage }
      return OnboardingAuthorizationDecision.Blocked(
        reason = summary,
        blockers = report.remainingBlockers
      )
    }
    return OnboardingAuthorizationDecision.InitialActivationAuthorized(report)
  }

  /**
   * Durably records that UID-bound initial production onboarding succeeded so subsequent routine
   * sync operations do not require repeating external backup export on every sync cycle.
   */
  suspend fun recordInitialSyncCompleted(
    uid: String,
    deviceId: String,
    backupSha256: String,
    nowMs: Long = System.currentTimeMillis()
  ) {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
    dao.upsertWorkspaceMeta(
      prev.copy(
        initialSyncAuthorizedAtMs = prev.initialSyncAuthorizedAtMs ?: nowMs,
        initialSyncAuthorizedUid = uid,
        initialSyncAuthorizedBackupSha256 = prev.initialSyncAuthorizedBackupSha256 ?: backupSha256,
        initialSyncAuthorizedDeviceId = prev.initialSyncAuthorizedDeviceId ?: deviceId
      )
    )
  }
}
