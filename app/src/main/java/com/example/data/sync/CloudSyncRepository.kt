package com.example.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.example.R
import com.example.data.local.IceTrackDatabase
import com.example.data.remote.FirestoreErrorHandler
import com.example.data.remote.FirestoreSyncMappers
import com.example.data.remote.OperationType
import com.example.domain.engine.CloudSyncConflictEngine
import com.example.domain.engine.ConflictCandidate
import com.example.domain.engine.ConflictResolutionStrategy
import com.example.domain.engine.StockConflictReconciliationPreview
import com.example.domain.engine.SyncComparisonDecision
import com.example.domain.engine.SyncStatus
import com.example.domain.model.StockMovementType
import com.example.session.DefaultFirestoreLifecycleGateway
import com.example.session.SessionMutationGate
import com.example.session.guardSessionMutation
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.firestoreSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class SyncSummary(
  val uploadedCount: Int,
  val pulledCount: Int,
  val conflictCount: Int,
  val skippedRetryBackoffCount: Int,
  val syncedAtEpochMs: Long,
  val committedBatchCount: Int = 0,
  val remappedCollisionCount: Int = 0,
  val deletedCount: Int = 0
)

data class CollectionComparisonSummary(
  val collectionName: String,
  val localCount: Int,
  val cloudCount: Int,
  val matchedCount: Int,
  val localOnlyCount: Int,
  val cloudOnlyCount: Int,
  val idCollisionCount: Int,
  val conflictCount: Int
)

enum class LiveRulesCompatibilityStatus(val displayLabel: String) {
  V6_COMPATIBLE("Live Firestore rules V6 compatible"),
  V6_RULES_DEPLOYMENT_REQUIRED("V6 Firestore rules deployment required before live sync"),
  UNAUTHENTICATED_OR_OFFLINE("Offline or sign-in required to inspect live Firestore rules"),
  ERROR("Unable to verify live Firestore rules compatibility")
}

data class SyncComparisonReport(
  val ownerUid: String,
  val comparedAtEpochMs: Long,
  val totalLocalRecords: Int,
  val totalCloudRecords: Int,
  val matchedRecords: Int,
  val localOnlyRecords: Int,
  val cloudOnlyRecords: Int,
  val potentialIdCollisions: Int,
  val potentialConflicts: Int,
  val collections: List<CollectionComparisonSummary>,
  val remoteWorkspaceExists: Boolean = false,
  val remoteWorkspaceSchemaVersion: Int? = null,
  val liveRulesStatus: LiveRulesCompatibilityStatus = LiveRulesCompatibilityStatus.V6_COMPATIBLE,
  val blockedV6Collections: List<String> = emptyList(),
  val cloudStateFingerprint: String = ""
) {
  fun toSummaryJson(): String {
    val map = linkedMapOf<String, Any?>(
      "ownerUid" to ownerUid,
      "comparedAtEpochMs" to comparedAtEpochMs,
      "totalLocalRecords" to totalLocalRecords,
      "totalCloudRecords" to totalCloudRecords,
      "matchedRecords" to matchedRecords,
      "localOnlyRecords" to localOnlyRecords,
      "cloudOnlyRecords" to cloudOnlyRecords,
      "potentialIdCollisions" to potentialIdCollisions,
      "potentialConflicts" to potentialConflicts,
      "collectionCount" to collections.size,
      "remoteWorkspaceExists" to remoteWorkspaceExists,
      "remoteWorkspaceSchemaVersion" to remoteWorkspaceSchemaVersion,
      "liveRulesStatus" to liveRulesStatus.name,
      "blockedV6Collections" to blockedV6Collections,
      "cloudStateFingerprint" to cloudStateFingerprint
    )
    return com.example.service.StrictJson.stringify(map, indent = 0)
  }
}

class CloudSyncRepository(
  private val context: Context,
  private val localDb: IceTrackDatabase,
  private val syncDb: IceTrackSyncDatabase,
  private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
  private val syncGate: CloudSyncSafetyPolicy = CloudSyncSafetyGate,
  private val mutationGate: SessionMutationGate? = null,
  private val isReconciliationRequired: () -> Boolean = { false },
  private val firestoreProvider: () -> FirebaseFirestore = {
    createConfiguredFirestore(context)
  },
  private val transport: CloudSyncTransport? = null,
  private val pullPageSize: Int = CloudSyncTransport.DEFAULT_PAGE_SIZE,
  private val currentUidProvider: () -> String? = { auth.currentUser?.uid },
  private val preFlight: CloudSyncActivationPreFlight? = null,
  private val enforceInitialPreFlight: Boolean = true,
  private val networkChecker: ((SyncNetworkPreference) -> Boolean)? = null
) {
  private val syncMutex = Mutex()
  private val refreshMutex = Mutex()
  private val specs = SyncCollectionSpec.buildAllSpecs()
  private val specOrderByName = specs.mapIndexed { idx, s -> s.collectionName to idx }.toMap()
  private val activeListeners = mutableListOf<ListenerRegistration>()
  private val signOutAborted = AtomicBoolean(false)
  private val activeSyncJob = AtomicReference<Job?>(null)
  private val lastScannedRevisionByUid = java.util.concurrent.ConcurrentHashMap<String, String>()
  private val localTableScanPassCount = java.util.concurrent.atomic.AtomicInteger(0)
  private val activeAuthorizedTransportUids = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

  private val firestore: FirebaseFirestore by lazy { firestoreProvider() }
  private val effectivePreFlight: CloudSyncActivationPreFlight by lazy {
    preFlight ?: CloudSyncActivationPreFlight(syncDb, syncGate)
  }
  private val rawSyncTransport: CloudSyncTransport by lazy {
    transport ?: FirebaseFirestoreSyncTransport(firestoreProvider)
  }
  private val syncTransport: CloudSyncTransport by lazy {
    AuthorizedCloudSyncTransport(
      delegate = rawSyncTransport,
      requireWriteAuthorized = { targetUid ->
        requireTransportWriteAuthorized(targetUid)
      }
    )
  }

  /**
   * Returns the authorization-guarded transport instance used by all repository cloud writes.
   * Exposed strictly for audit & verification testing of transport-layer Pre-Flight enforcement.
   */
  internal fun guardedTransportForVerification(): CloudSyncTransport = syncTransport

  private suspend fun isUidLiveSyncActivated(uid: String?): Boolean {
    if (uid.isNullOrBlank()) return false
    return syncDb.syncStateDao().getWorkspaceMetaSync(uid)?.isLiveSyncActivatedFor(uid) == true
  }

  /**
   * Transport-level write barrier: prevents any write (`ensureWorkspace` or `commitAtomicBatch`)
   * from reaching Firestore if the Safety Gate is blocked, the authenticated UID mismatches,
   * or initial onboarding Pre-Flight authorization is missing/stale.
   */
  private suspend fun requireTransportWriteAuthorized(targetUid: String) {
    val activeUid = currentUidProvider()
    val uidActivated = isUidLiveSyncActivated(activeUid)
    val gateDecision = syncGate.checkSyncAllowedForUid(
      uid = activeUid,
      uidLiveSyncActivated = uidActivated,
      mutationGate = mutationGate,
      recoveryPending = isReconciliationRequired()
    )
    if (gateDecision is SyncGateDecision.Blocked) {
      throw CloudSyncPausedException(gateDecision.reason, gateDecision.details)
    }
    if (activeUid.isNullOrBlank() || activeUid != targetUid) {
      throw CloudSyncPausedException(
        SyncBlockReason.UNAUTHENTICATED,
        "Cloud transport write rejected: authenticated UID does not match target workspace."
      )
    }
    if (!enforceInitialPreFlight) return
    if (activeAuthorizedTransportUids[targetUid] == true) return
    val decision = verifyRuntimeActivationAuthorized(targetUid)
    if (decision is OnboardingAuthorizationDecision.Blocked) {
      throw CloudSyncPausedException(
        SyncBlockReason.PREFLIGHT_REQUIRED,
        decision.blockers.joinToString(" ")
      )
    }
  }

  /**
   * Runtime Pre-Flight verifier separating initial production onboarding authorization from
   * subsequent routine synchronization:
   * - Once initial onboarding succeeds for THIS exact UID (`initialSyncAuthorizedUid == uid`),
   *   subsequent routine syncs proceed without requiring a fresh external backup export every time.
   * - Before initial onboarding completes, verifies fresh local DB revision, fresh live cloud
   *   comparison & V6 rules compatibility, verified external encrypted backup export, and
   *   UID-bound owner approval matching both local DB and cloud state fingerprints.
   */
  private suspend fun verifyRuntimeActivationAuthorized(uid: String): OnboardingAuthorizationDecision {
    if (!enforceInitialPreFlight) {
      return OnboardingAuthorizationDecision.RoutineSyncAuthorized
    }
    val meta = syncDb.syncStateDao().getWorkspaceMetaSync(uid)
    if (meta?.initialSyncAuthorizedAtMs != null &&
      meta.initialSyncAuthorizedUid == uid &&
      !meta.initialSyncAuthorizedBackupSha256.isNullOrBlank()
    ) {
      return OnboardingAuthorizationDecision.RoutineSyncAuthorized
    }

    val currentLocalRev = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
    val liveComparison = runNonDestructiveComparison(uid)
    if (liveComparison.isFailure) {
      val msg = "Initial activation blocked: unable to verify live cloud comparison and rules compatibility (${liveComparison.exceptionOrNull()?.message ?: "unknown error"})."
      return OnboardingAuthorizationDecision.Blocked(
        reason = msg,
        blockers = listOf(msg)
      )
    }
    val compReport = liveComparison.getOrThrow()
    if (compReport.liveRulesStatus != LiveRulesCompatibilityStatus.V6_COMPATIBLE) {
      val msg = "Initial activation blocked: live Firestore rules are not V6 compatible (${compReport.liveRulesStatus.displayLabel})."
      return OnboardingAuthorizationDecision.Blocked(
        reason = msg,
        blockers = listOf(msg)
      )
    }
    return effectivePreFlight.verifyOnboardingAuthorizationForLiveSync(
      uid = uid,
      currentLocalDbRevision = currentLocalRev,
      latestCloudFingerprint = compReport.cloudStateFingerprint,
      uidLiveSyncActivated = meta?.isLiveSyncActivatedFor(uid) == true
    )
  }

  /**
   * Explicitly activates live Cloud Sync for this exact UID ONLY after verifying live V6 rules,
   * fresh local DB revision, fresh non-destructive comparison, verified SAF external encrypted
   * backup export, and non-stale UID-bound owner approval.
   */
  suspend fun activateLiveCloudSync(uid: String): Result<SyncWorkspaceMetaEntity> = syncMutex.withLock {
    withContext(Dispatchers.IO) {
      val activeUid = currentUidProvider()
      if (activeUid.isNullOrBlank() || activeUid != uid) {
        return@withContext Result.failure(
          CloudSyncPausedException(SyncBlockReason.UNAUTHENTICATED, SyncBlockReason.UNAUTHENTICATED.userMessage)
        )
      }
      if (isReconciliationRequired()) {
        return@withContext Result.failure(
          CloudSyncPausedException(SyncBlockReason.RECOVERY_REQUIRED, SyncBlockReason.RECOVERY_REQUIRED.userMessage)
        )
      }
      guardSessionMutation(mutationGate, notifyCommit = false) {
        val currentLocalRev = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
        val liveComparison = runNonDestructiveComparison(uid)
        if (liveComparison.isFailure) {
          return@guardSessionMutation Result.failure(
            IllegalStateException(
              "Cannot activate Cloud Sync: live rules & comparison check failed (${liveComparison.exceptionOrNull()?.message ?: "unknown error"})."
            )
          )
        }
        val compReport = liveComparison.getOrThrow()
        if (compReport.liveRulesStatus != LiveRulesCompatibilityStatus.V6_COMPATIBLE) {
          return@guardSessionMutation Result.failure(
            IllegalStateException(
              "Cannot activate Cloud Sync: live Firestore rules are not V6 compatible (${compReport.liveRulesStatus.displayLabel})."
            )
          )
        }
        val readiness = effectivePreFlight.evaluateReadiness(
          uid = uid,
          currentLocalDbRevision = currentLocalRev,
          latestCloudFingerprint = compReport.cloudStateFingerprint,
          uidLiveSyncActivated = true
        )
        if (!readiness.isReadyToActivateLiveSync) {
          val reason = readiness.remainingBlockers.joinToString(" ")
            .ifBlank { SyncBlockReason.PREFLIGHT_REQUIRED.userMessage }
          return@guardSessionMutation Result.failure(
            CloudSyncPausedException(SyncBlockReason.PREFLIGHT_REQUIRED, reason)
          )
        }
        val dao = syncDb.syncStateDao()
        val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
        val now = System.currentTimeMillis()
        val updated = prev.copy(
          liveSyncActivatedAtMs = now,
          liveSyncActivatedUid = uid,
          liveSyncActivatedBackupSha256 = readiness.backupSha256
        )
        dao.upsertWorkspaceMeta(updated)
        if (updated.autoSyncDailyEnabled) {
          DailyCloudSyncScheduler.scheduleDailySync(context, uid, updated.resolvedNetworkPreference())
        }
        Result.success(updated)
      }
    }
  }

  /**
   * Pauses live Cloud Sync and cancels any scheduled daily WorkManager job for this UID while
   * preserving ALL local data, pending sync queues, cursors, and pre-flight proofs intact.
   */
  suspend fun pauseCloudSyncForUid(uid: String): Result<SyncWorkspaceMetaEntity> = syncMutex.withLock {
    withContext(Dispatchers.IO) {
      val dao = syncDb.syncStateDao()
      val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
      val updated = prev.copy(
        liveSyncActivatedAtMs = null,
        liveSyncActivatedUid = null,
        liveSyncActivatedBackupSha256 = null,
        autoSyncDailyEnabled = false
      )
      dao.upsertWorkspaceMeta(updated)
      DailyCloudSyncScheduler.cancelDailySync(context, uid)
      Result.success(updated)
    }
  }

  /**
   * Persists daily automatic Cloud Sync toggle and network preference (`WIFI_ONLY` / `ANY_NETWORK`)
   * and updates the UID-scoped WorkManager schedule immediately.
   */
  suspend fun updateAutoSyncSettings(
    uid: String,
    dailyEnabled: Boolean,
    networkPreference: SyncNetworkPreference
  ): Result<SyncWorkspaceMetaEntity> = withContext(Dispatchers.IO) {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid) ?: SyncWorkspaceMetaEntity(ownerUid = uid)
    val effectiveDaily = dailyEnabled && prev.isLiveSyncActivatedFor(uid)
    val updated = prev.copy(
      autoSyncDailyEnabled = effectiveDaily,
      syncNetworkPreference = networkPreference.name
    )
    dao.upsertWorkspaceMeta(updated)
    if (effectiveDaily) {
      DailyCloudSyncScheduler.scheduleDailySync(context, uid, networkPreference)
    } else {
      DailyCloudSyncScheduler.cancelDailySync(context, uid)
    }
    Result.success(updated)
  }

  /** Diagnostic counter of full 27-table local scans performed by this repository instance. */
  fun getLocalScanPassCount(): Int = localTableScanPassCount.get()

  /** Computes the lightweight deterministic SHA-256 fingerprint of the local Room V6 database. */
  suspend fun computeCurrentLocalDbRevision(): String = withContext(Dispatchers.IO) {
    LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
  }

  /**
   * Immediately signals any in-flight sync loop to halt between pages/batches and cancels its
   * coroutine so [com.example.session.SignOutCoordinator] can drain [SessionMutationGate]
   * deterministically without racing `db.close()`.
   */
  fun abortInFlightSyncForSignOut() {
    signOutAborted.set(true)
    activeSyncJob.getAndSet(null)?.cancel(CancellationException("Cloud sync aborted for sign-out."))
  }

  fun resetSignOutAbortFlag() {
    signOutAborted.set(false)
  }

  private suspend fun ensureSyncCanProceed() {
    if (signOutAborted.get() || mutationGate?.isFrozen() == true) {
      throw CancellationException("Cloud sync halted: session is frozen or signing out.")
    }
    currentCoroutineContext().ensureActive()
  }

  fun observeWorkspaceMeta(uid: String): Flow<SyncWorkspaceMetaEntity?> =
    syncDb.syncStateDao().observeWorkspaceMeta(uid)

  fun observeConflicts(uid: String): Flow<List<ConflictCandidate>> =
    syncDb.syncStateDao().observeConflicts(uid).map { rows ->
      if (rows.isEmpty()) return@map emptyList()
      withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val localFieldsByKey = mutableMapOf<String, Map<String, Any>>()
        val neededEntityTypes = rows.map { it.entityType }.toSet()
        for (spec in specs) {
          if (spec.collectionName !in neededEntityTypes) continue
          runCatching {
            spec.loadLocalRows(uid, localDb, now).forEach { row ->
              localFieldsByKey["${spec.collectionName}:${row.localKey}"] = row.fields
            }
          }
        }
        val allStockMovements = if ("product_batches" in neededEntityTypes) {
          runCatching { localDb.stockMovementDao().getAllSync() }.getOrDefault(emptyList())
        } else {
          emptyList()
        }
        rows.map { r ->
          val remoteMap = runCatching {
            SyncCollectionSpec.parseRemotePayloadForConflict(r.remotePayloadJson ?: "{}")
          }.getOrDefault(emptyMap())
          val localMap = localFieldsByKey["${r.entityType}:${r.localKey}"].orEmpty()
          val diffs = if (localMap.isNotEmpty() && remoteMap.isNotEmpty()) {
            CloudSyncConflictEngine.computeFieldDiffs(localMap, remoteMap)
          } else {
            emptyList()
          }
          val stockPreview = if (r.entityType == "product_batches" && r.localId > 0L) {
            runCatching {
              computeStockConflictReconciliationPreview(
                batchId = r.localId,
                remoteMap = remoteMap,
                allMovements = allStockMovements
              )
            }.getOrNull()
          } else {
            null
          }
          ConflictCandidate(
            entityType = r.entityType,
            localId = r.localId,
            cloudDocId = r.cloudDocId,
            displayLabel = r.displayLabel,
            localContentHash = r.currentLocalHash,
            cloudContentHash = r.remoteConflictHash ?: "",
            lastSyncedHash = r.lastSyncedHash,
            localUpdatedAtMs = r.localUpdatedAtMs,
            cloudUpdatedAtMs = r.remoteUpdatedAtMs,
            localRevision = r.localRevision,
            cloudRevision = r.remoteRevision,
            cloudPayloadJson = r.remotePayloadJson ?: "{}",
            txGroupId = r.txGroupId,
            isFinancialAggregate = CloudSyncConflictEngine.isFinancialAggregateEntity(r.entityType),
            fieldDiffs = diffs,
            stockReconciliation = stockPreview
          )
        }
      }
    }

  private suspend fun computeStockConflictReconciliationPreview(
    batchId: Long,
    remoteMap: Map<String, Any?>,
    allMovements: List<com.example.data.local.entity.StockMovementEntity>
  ): StockConflictReconciliationPreview? {
    val batch = localDb.productBatchDao().getById(batchId) ?: return null
    val cloudQty = (remoteMap["currentQuantityPieces"] as? Number)?.toInt() ?: batch.currentQuantityPieces
    val nonReceiptDelta = allMovements
      .asSequence()
      .filter { it.batchId == batchId && it.movementType != StockMovementType.PURCHASE_RECEIPT }
      .sumOf { it.quantityPieces }
    val derivedQty = batch.initialQuantityPieces + nonReceiptDelta
    val isOversold = derivedQty < 0
    val derivedRemainingCostPaise = when {
      derivedQty <= 0 -> 0L
      batch.initialQuantityPieces > 0 -> {
        ((batch.initialTotalPurchaseCostPaise * derivedQty.toLong() + batch.initialQuantityPieces.toLong() / 2L) /
          batch.initialQuantityPieces.toLong()).coerceIn(0L, batch.initialTotalPurchaseCostPaise)
      }
      else -> derivedQty.toLong() * batch.purchaseCostPerPiecePaise
    }
    val explanation = if (isOversold) {
      "Combined multi-device movements exceed initial batch quantity (${batch.initialQuantityPieces} pcs -> $derivedQty pcs). Review and adjust oversold invoices before reconciling."
    } else {
      "Initial ${batch.initialQuantityPieces} pcs + combined movements ($nonReceiptDelta pcs) = $derivedQty pcs remaining (Local: ${batch.currentQuantityPieces}, Cloud: $cloudQty)."
    }
    return StockConflictReconciliationPreview(
      batchId = batchId,
      initialQtyPieces = batch.initialQuantityPieces,
      localQtyPieces = batch.currentQuantityPieces,
      cloudQtyPieces = cloudQty,
      movementDerivedQtyPieces = derivedQty,
      movementDerivedRemainingCostPaise = derivedRemainingCostPaise,
      isOversold = isOversold,
      explanation = explanation
    )
  }

  /**
   * User-scoped realtime workspace observer so changes pushed from another signed-in device
   * surface immediately in UI state when Cloud Sync is enabled.
   * During Phase 1 pause / recovery / frozen state, completes cleanly without initializing Firestore.
   */
  fun observeRemoteWorkspaceVersion(uid: String): Flow<Long?> = callbackFlow {
    val activeUid = currentUidProvider()
    val meta = if (uid.isNotBlank() && activeUid == uid) {
      withContext(Dispatchers.IO) { syncDb.syncStateDao().getWorkspaceMetaSync(uid) }
    } else {
      null
    }
    val decision = syncGate.checkSyncAllowedForUid(
      uid = activeUid,
      uidLiveSyncActivated = meta?.isLiveSyncActivatedFor(uid) == true,
      mutationGate = mutationGate,
      recoveryPending = isReconciliationRequired()
    )
    if (uid.isBlank() || activeUid != uid || decision is SyncGateDecision.Blocked) {
      trySend(null)
      awaitClose { }
      return@callbackFlow
    }
    if (enforceInitialPreFlight) {
      if (meta?.initialSyncAuthorizedAtMs == null || meta.initialSyncAuthorizedUid != uid) {
        trySend(null)
        awaitClose { }
        return@callbackFlow
      }
    }
    val docPath = "users/$uid"
    val registration = firestore.document(docPath)
      .addSnapshotListener { snapshot, error ->
        if (error != null) {
          FirestoreErrorHandler.handleFirestoreError(error, OperationType.GET, docPath)
          close(error)
          return@addSnapshotListener
        }
        val remoteSyncMs = snapshot?.getLong("lastSyncAtEpochMs")
        trySend(remoteSyncMs)
      }
    synchronized(activeListeners) { activeListeners.add(registration) }
    awaitClose {
      registration.remove()
      synchronized(activeListeners) { activeListeners.remove(registration) }
    }
  }

  suspend fun detachAllListenersStrict(): Result<Unit> {
    val snapshot = synchronized(activeListeners) {
      val copy = activeListeners.toList()
      activeListeners.clear()
      copy
    }
    var firstFailure: Throwable? = null
    for (registration in snapshot) {
      try {
        registration.remove()
      } catch (e: CancellationException) {
        throw e
      } catch (t: Throwable) {
        if (firstFailure == null) firstFailure = t
      }
    }
    return firstFailure?.let { Result.failure(it) } ?: Result.success(Unit)
  }

  suspend fun detachAllListeners() {
    detachAllListenersStrict()
  }

  /** Returns this workspace's persistent device ID, initializing and backfilling legacy metadata if needed. */
  suspend fun getOrCreateDeviceId(uid: String): String = ensureDeviceIdAndBackfillLegacyStates(uid)

  /**
   * Ensures this workspace has a stable persistent `deviceId` and backfills any V1->V5 migrated
   * `sync_record_states` / uncommitted `sync_outbox_entries` rows that lack a `globalSyncId` or
   * still carry legacy bare local-ID-only `txGroupId`s WITHOUT losing pending upload states or
   * altering already-synced cloud document IDs.
   */
  suspend fun ensureDeviceIdAndBackfillLegacyStates(uid: String, now: Long = System.currentTimeMillis()): String {
    val dao = syncDb.syncStateDao()
    val outboxDao = syncDb.syncOutboxDao()
    val prevMeta = dao.getWorkspaceMetaSync(uid)
    val deviceId = prevMeta?.deviceId?.takeIf { it.isNotBlank() } ?: SyncIdentityGenerator.newDeviceId()
    if (prevMeta == null || prevMeta.deviceId.isBlank()) {
      dao.upsertWorkspaceMeta(
        (prevMeta ?: SyncWorkspaceMetaEntity(ownerUid = uid)).copy(deviceId = deviceId)
      )
    }

    val existingRows = dao.getAllForUserSync(uid)
    val originByKey = HashMap<String, String>(existingRows.size)
    val backfilled = mutableListOf<SyncRecordStateEntity>()
    for (row in existingRows) {
      val originDev = row.originDeviceId.ifBlank { deviceId }
      originByKey["${row.entityType}:${row.localKey}"] = originDev
      val needsGlobalId = row.globalSyncId.isBlank()
      val needsOriginDev = row.originDeviceId.isBlank()
      val needsGlobalTxGroup = row.txGroupId.isNotBlank() && !row.txGroupId.startsWith("g_")
      if (needsGlobalId || needsOriginDev || needsGlobalTxGroup) {
        val isSingletonKey = row.entityType == "app_settings"
        val assignedGlobalId = if (!needsGlobalId) {
          row.globalSyncId
        } else {
          when {
            isSingletonKey -> row.cloudDocId.ifBlank { SyncIdentityGenerator.sanitizeDocId(row.localKey) }
            row.lastSyncedHash != null && row.cloudDocId.isNotBlank() -> row.cloudDocId
            else -> SyncIdentityGenerator.newGlobalSyncId(deviceId, row.entityType)
          }
        }
        val effectiveCloudDocId = if (row.lastSyncedHash != null && row.cloudDocId.isNotBlank()) {
          row.cloudDocId
        } else {
          assignedGlobalId
        }
        val normalizedTxGroup = if (needsGlobalTxGroup) {
          SyncIdentityGenerator.globalTxGroupId(originDev, row.txGroupId)
        } else {
          row.txGroupId
        }
        backfilled.add(
          row.copy(
            globalSyncId = assignedGlobalId,
            cloudDocId = effectiveCloudDocId,
            originDeviceId = originDev,
            txGroupId = normalizedTxGroup
          )
        )
      }
    }

    val uncommittedOutbox = outboxDao.getUncommittedEntriesSync(uid)
    val backfilledOutbox = uncommittedOutbox.mapNotNull { entry ->
      if (entry.txGroupId.isNotBlank() && !entry.txGroupId.startsWith("g_")) {
        val originDev = originByKey["${entry.entityType}:${entry.localKey}"] ?: deviceId
        entry.copy(
          txGroupId = SyncIdentityGenerator.globalTxGroupId(originDev, entry.txGroupId),
          updatedAtMs = now
        )
      } else {
        null
      }
    }

    if (backfilled.isNotEmpty() || backfilledOutbox.isNotEmpty()) {
      syncDb.withTransaction {
        if (backfilled.isNotEmpty()) dao.upsertAllRecords(backfilled)
        if (backfilledOutbox.isNotEmpty()) outboxDao.upsertAll(backfilledOutbox)
      }
    }
    return deviceId
  }

  suspend fun refreshLocalPendingQueueSummary(
    forceFullScan: Boolean = false
  ): SyncWorkspaceMetaEntity? = refreshMutex.withLock {
    withContext(Dispatchers.IO) {
      guardSessionMutation(mutationGate, notifyCommit = false) {
        val uid = currentUidProvider() ?: return@guardSessionMutation null
        val currentRevision = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
        val cachedRevision = lastScannedRevisionByUid[uid]
        val existingMeta = syncDb.syncStateDao().getWorkspaceMetaSync(uid)
        if (!forceFullScan && cachedRevision == currentRevision && existingMeta != null) {
          return@guardSessionMutation existingMeta
        }
        val now = System.currentTimeMillis()
        val deviceId = ensureDeviceIdAndBackfillLegacyStates(uid, now)
        stageLocalChangesAndDeletions(uid, deviceId, now)
        lastScannedRevisionByUid[uid] = currentRevision
        recomputeWorkspaceMeta(uid, lastSyncedAtMs = null, lastError = null)
      }
    }
  }

  private data class StagedLocalScanResult(
    val rowsByCollection: Map<String, List<LocalSyncRow>>,
    val localOperationKeysByTxGroup: Map<String, List<String>>
  )

  private suspend fun stageLocalChangesAndDeletions(
    uid: String,
    deviceId: String,
    now: Long
  ): StagedLocalScanResult {
    localTableScanPassCount.incrementAndGet()
    val dao = syncDb.syncStateDao()
    val outboxDao = syncDb.syncOutboxDao()
    val existing = dao.getAllForUserSync(uid).associateBy { "${it.entityType}:${it.localKey}" }
    val stateUpdates = mutableListOf<SyncRecordStateEntity>()
    val outboxUpserts = mutableListOf<SyncOutboxEntryEntity>()
    val scannedRowsByCollection = LinkedHashMap<String, List<LocalSyncRow>>(specs.size)

    // Pass 1: Scan all 27 collections and collect dirty record keys + base local txGroups
    val dirtyRecordKeys = LinkedHashSet<String>()
    val baseLocalTxGroups = LinkedHashMap<String, String>()
    for (spec in specs) {
      ensureSyncCanProceed()
      val localRows = spec.loadLocalRows(uid, localDb, now)
      scannedRowsByCollection[spec.collectionName] = localRows
      for (row in localRows) {
        val stateKey = "${spec.collectionName}:${row.localKey}"
        val prev = existing[stateKey]
        val isDirty = prev == null || prev.lastSyncedHash != row.contentHash || prev.isDeleted
        if (row.txGroupId.isNotBlank()) {
          baseLocalTxGroups[stateKey] = row.txGroupId
        }
        if (isDirty && prev?.syncStatus != SyncStatus.CONFLICT.name) {
          dirtyRecordKeys.add(stateKey)
        }
      }
    }

    // Pass 2: Resolve unified globally-unique operation boundaries from durable sync_operation_journal
    // + crash-recovery FK boundary reconstruction (unifying Sale+Batch, Payment+Invoice, Return+Note/Batch!)
    val resolvedBoundaries = CloudOperationBoundaryResolver.resolveUnifiedGlobalTxGroups(
      uid = uid,
      deviceId = deviceId,
      localDb = localDb,
      syncDb = syncDb,
      dirtyRecordKeys = dirtyRecordKeys,
      baseLocalTxGroupByRecordKey = baseLocalTxGroups,
      existingStateByRecordKey = existing,
      nowMs = now
    )
    val unifiedGlobalTxGroups = resolvedBoundaries.globalTxGroupByRecordKey

    // Pass 3: Stage SyncRecordState + transactional SyncOutboxEntry with globally unique txGroupId
    for (spec in specs) {
      ensureSyncCanProceed()
      val localRows = scannedRowsByCollection[spec.collectionName].orEmpty()
      val seenLocalKeys = HashSet<String>(localRows.size)

      for (row in localRows) {
        seenLocalKeys.add(row.localKey)
        val stateKey = "${spec.collectionName}:${row.localKey}"
        val prev = existing[stateKey]
        val globalId = resolveGlobalSyncId(spec, row, prev, deviceId)
        val cloudDocId = resolveCloudDocId(spec, prev, globalId, row.cloudDocId)
        val originDev = prev?.originDeviceId?.ifBlank { deviceId } ?: deviceId

        val isDirty = prev == null || prev.lastSyncedHash != row.contentHash || prev.isDeleted
        val resolvedTxGroupId = unifiedGlobalTxGroups[stateKey]
          ?: prev?.txGroupId?.takeIf { it.startsWith("g_") && !isDirty }
          ?: SyncIdentityGenerator.globalTxGroupId(
            originDeviceId = originDev,
            localGroupKey = row.txGroupId.ifBlank { "${spec.collectionName}_${row.localKey}" }
          )

        if (isDirty) {
          if (prev?.syncStatus != SyncStatus.CONFLICT.name) {
            stateUpdates.add(
              SyncRecordStateEntity(
                ownerUid = uid,
                entityType = spec.collectionName,
                localKey = row.localKey,
                localId = row.localId,
                cloudDocId = cloudDocId,
                displayLabel = row.displayLabel,
                syncStatus = SyncStatus.PENDING_UPLOAD.name,
                lastSyncedHash = prev?.lastSyncedHash,
                currentLocalHash = row.contentHash,
                localRevision = row.revisionVersion,
                remoteRevision = prev?.remoteRevision ?: 1,
                localUpdatedAtMs = row.localUpdatedAtMs,
                remoteUpdatedAtMs = prev?.remoteUpdatedAtMs ?: 0L,
                lastSyncedAtMs = prev?.lastSyncedAtMs,
                retryCount = prev?.retryCount ?: 0,
                nextRetryAtMs = prev?.nextRetryAtMs ?: 0L,
                lastError = prev?.lastError,
                globalSyncId = globalId,
                originDeviceId = originDev,
                originLocalId = prev?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                txGroupId = resolvedTxGroupId,
                isDeleted = false,
                deletedAtMs = null,
                lastServerUpdatedAtMs = prev?.lastServerUpdatedAtMs ?: 0L
              )
            )
            val existingOutbox = outboxDao.getActiveEntryForRecordSync(uid, spec.collectionName, row.localKey)
            if (existingOutbox == null ||
              existingOutbox.payloadHash != row.contentHash ||
              existingOutbox.operationType != "UPSERT" ||
              existingOutbox.txGroupId != resolvedTxGroupId
            ) {
              outboxUpserts.add(
                SyncOutboxEntryEntity(
                  outboxId = existingOutbox?.outboxId ?: 0L,
                  ownerUid = uid,
                  txGroupId = resolvedTxGroupId,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  globalSyncId = globalId,
                  operationType = "UPSERT",
                  payloadHash = row.contentHash,
                  status = "PENDING",
                  attemptCount = existingOutbox?.attemptCount ?: 0,
                  nextRetryAtMs = existingOutbox?.nextRetryAtMs ?: 0L,
                  createdAtMs = existingOutbox?.createdAtMs ?: now,
                  updatedAtMs = now,
                  lastError = existingOutbox?.lastError
                )
              )
            }
          }
        } else if (prev != null && (prev.globalSyncId.isBlank() || prev.txGroupId.isBlank() || !prev.txGroupId.startsWith("g_") || (prev.originLocalId == 0L && row.localId > 0L))) {
          stateUpdates.add(
            prev.copy(
              globalSyncId = globalId,
              cloudDocId = cloudDocId,
              originDeviceId = originDev,
              originLocalId = prev.originLocalId.takeIf { it > 0L } ?: row.localId,
              txGroupId = resolvedTxGroupId
            )
          )
        }
      }

      // Detect local deletions on collections that support deletion / tombstones
      if (spec.supportsDeletion) {
        for (prev in existing.values) {
          if (prev.entityType != spec.collectionName) continue
          if (prev.localKey in seenLocalKeys) continue
          if (prev.isDeleted && prev.syncStatus == SyncStatus.SYNCED.name) continue
          if (prev.lastSyncedHash == null) continue // never uploaded, nothing to tombstone remotely

          val delHash = CloudSyncConflictEngine.computeSha256("DELETED:${spec.collectionName}:${prev.cloudDocId}")
          val delOriginDev = prev.originDeviceId.ifBlank { deviceId }
          val delTxGroup = prev.txGroupId.takeIf { it.startsWith("g_") }
            ?: SyncIdentityGenerator.globalTxGroupId(
              originDeviceId = delOriginDev,
              localGroupKey = prev.txGroupId.ifBlank { "del_${spec.collectionName}_${prev.localKey}" }
            )
          stateUpdates.add(
            prev.copy(
              syncStatus = SyncStatus.PENDING_UPLOAD.name,
              currentLocalHash = delHash,
              localUpdatedAtMs = now,
              isDeleted = true,
              deletedAtMs = prev.deletedAtMs ?: now,
              txGroupId = delTxGroup
            )
          )
          val existingOutbox = outboxDao.getActiveEntryForRecordSync(uid, spec.collectionName, prev.localKey)
          if (existingOutbox == null || existingOutbox.operationType != "DELETE" || existingOutbox.txGroupId != delTxGroup) {
            outboxUpserts.add(
              SyncOutboxEntryEntity(
                outboxId = existingOutbox?.outboxId ?: 0L,
                ownerUid = uid,
                txGroupId = delTxGroup,
                entityType = spec.collectionName,
                localKey = prev.localKey,
                globalSyncId = prev.globalSyncId.ifBlank { prev.cloudDocId },
                operationType = "DELETE",
                payloadHash = delHash,
                status = "PENDING",
                attemptCount = existingOutbox?.attemptCount ?: 0,
                nextRetryAtMs = 0L,
                createdAtMs = existingOutbox?.createdAtMs ?: now,
                updatedAtMs = now,
                lastError = null
              )
            )
          }
        }
      }
    }

    if (stateUpdates.isNotEmpty() || outboxUpserts.isNotEmpty()) {
      syncDb.withTransaction {
        if (stateUpdates.isNotEmpty()) dao.upsertAllRecords(stateUpdates)
        if (outboxUpserts.isNotEmpty()) outboxDao.upsertAll(outboxUpserts)
      }
    }
    return StagedLocalScanResult(
      rowsByCollection = scannedRowsByCollection,
      localOperationKeysByTxGroup = resolvedBoundaries.localOperationKeysByTxGroup
    )
  }

  private fun resolveGlobalSyncId(
    spec: SyncCollectionSpec,
    row: LocalSyncRow,
    prev: SyncRecordStateEntity?,
    deviceId: String
  ): String {
    if (spec.collectionName == "app_settings") {
      return SyncIdentityGenerator.sanitizeDocId(row.localKey)
    }
    if (!prev?.globalSyncId.isNullOrBlank()) return prev!!.globalSyncId
    if (prev?.lastSyncedHash != null && prev.cloudDocId.isNotBlank()) return prev.cloudDocId
    return SyncIdentityGenerator.newGlobalSyncId(deviceId, spec.collectionName)
  }

  private fun resolveCloudDocId(
    spec: SyncCollectionSpec,
    prev: SyncRecordStateEntity?,
    globalSyncId: String,
    defaultDocId: String
  ): String {
    if (spec.collectionName == "app_settings") return defaultDocId
    if (prev?.lastSyncedHash != null && prev.cloudDocId.isNotBlank()) return prev.cloudDocId
    return globalSyncId
  }

  suspend fun syncNow(
    forceRetryFailed: Boolean = true,
    forceFullReconciliation: Boolean = false
  ): Result<SyncSummary> = syncMutex.withLock {
    withContext(Dispatchers.IO) {
      val uid = currentUidProvider()
      val uidActivated = isUidLiveSyncActivated(uid)
      val gateDecision = syncGate.checkSyncAllowedForUid(
        uid = uid,
        uidLiveSyncActivated = uidActivated,
        mutationGate = mutationGate,
        recoveryPending = isReconciliationRequired()
      )
      if (gateDecision is SyncGateDecision.Blocked) {
        return@withContext Result.failure(
          CloudSyncPausedException(gateDecision.reason, gateDecision.details)
        )
      }
      val resolvedUid = uid ?: return@withContext Result.failure(
        IllegalStateException("Google Sign-In required before accessing Firestore.")
      )
      if (networkChecker != null) {
        val pref = syncDb.syncStateDao().getWorkspaceMetaSync(resolvedUid)?.resolvedNetworkPreference()
          ?: SyncNetworkPreference.WIFI_ONLY
        if (!networkChecker.invoke(pref)) {
          return@withContext Result.failure(
            CloudSyncPausedException(
              SyncBlockReason.NETWORK_CONSTRAINED,
              if (pref == SyncNetworkPreference.WIFI_ONLY) {
                "Cloud Sync deferred: connect to Wi-Fi (unmetered) or change your network preference to 'Wi-Fi or mobile data'."
              } else {
                "Cloud Sync deferred: no active internet connection."
              }
            )
          )
        }
      }

      guardSessionMutation(mutationGate, notifyCommit = false) {
        val onboardingDecision = verifyRuntimeActivationAuthorized(resolvedUid)
        if (onboardingDecision is OnboardingAuthorizationDecision.Blocked) {
          return@guardSessionMutation Result.failure(
            CloudSyncPausedException(
              SyncBlockReason.PREFLIGHT_REQUIRED,
              onboardingDecision.blockers.joinToString(" ")
            )
          )
        }
        val currentJob = currentCoroutineContext().job
        activeSyncJob.set(currentJob)
        activeAuthorizedTransportUids[resolvedUid] = true
        try {
          val syncResult = executeSyncNowInternal(resolvedUid, forceRetryFailed, forceFullReconciliation)
          if (syncResult.isSuccess && onboardingDecision is OnboardingAuthorizationDecision.InitialActivationAuthorized) {
            val deviceId = ensureDeviceIdAndBackfillLegacyStates(resolvedUid, syncResult.getOrThrow().syncedAtEpochMs)
            effectivePreFlight.recordInitialSyncCompleted(
              uid = resolvedUid,
              deviceId = deviceId,
              backupSha256 = onboardingDecision.report.backupSha256 ?: "",
              nowMs = syncResult.getOrThrow().syncedAtEpochMs
            )
          }
          syncResult
        } finally {
          activeAuthorizedTransportUids.remove(resolvedUid)
          activeSyncJob.compareAndSet(currentJob, null)
        }
      }
    }
  }

  private data class PendingBatchPushItem(
    val spec: SyncCollectionSpec,
    val txGroupId: String,
    val batchOp: SyncBatchOp,
    val successState: SyncRecordStateEntity,
    val prevState: SyncRecordStateEntity?,
    val outboxId: Long?,
    val isDelete: Boolean
  )

  private data class PendingPulledRecordMeta(
    val entityType: String,
    val originalRemoteLocalId: Long,
    val originalLocalKey: String,
    val cloudDocId: String,
    val globalSyncId: String,
    val originDeviceId: String,
    val txGroupId: String,
    val remoteHash: String,
    val remoteRevision: Int,
    val remoteUpdatedAtMs: Long,
    val serverUpdatedAtMs: Long,
    val isDeleted: Boolean,
    val payload: Map<String, Any?> = emptyMap()
  )

  private suspend fun executeSyncNowInternal(
    uid: String,
    forceRetryFailed: Boolean,
    forceFullReconciliation: Boolean = false
  ): Result<SyncSummary> {
    val now = System.currentTimeMillis()
    val syncDao = syncDb.syncStateDao()
    val outboxDao = syncDb.syncOutboxDao()
    val cursorDao = syncDb.syncCollectionCursorDao()

    return try {
      ensureSyncCanProceed()
      val deviceId = ensureDeviceIdAndBackfillLegacyStates(uid, now)

      // 0. Recover any crash-interrupted IN_FLIGHT outbox entries & stage local changes/deletions ONCE
      outboxDao.recoverStuckInFlightSync(uid, now)
      val stagedScan = stageLocalChangesAndDeletions(uid, deviceId, now)
      val stagedLocalRowsByCollection = stagedScan.rowsByCollection
      lastScannedRevisionByUid[uid] = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)

      ensureSyncCanProceed()
      val user = auth.currentUser
      val businessName = localDb.appSettingDao().getSync("business_name")?.value
      syncTransport.ensureWorkspace(
        uid = uid,
        createMap = FirestoreSyncMappers.workspaceCreateMap(
          uid = uid,
          email = user?.email,
          displayName = user?.displayName,
          businessName = businessName,
          lastSyncAtEpochMs = now,
          deviceId = deviceId
        ),
        updateMap = FirestoreSyncMappers.workspaceUpdateMap(
          email = user?.email,
          displayName = user?.displayName,
          businessName = businessName,
          lastSyncAtEpochMs = now,
          deviceId = deviceId
        )
      )

      val existingStates = syncDao.getAllForUserSync(uid).associateBy { "${it.entityType}:${it.localKey}" }
      val activeOutboxByKey = outboxDao.getUncommittedEntriesSync(uid)
        .associateBy { "${it.entityType}:${it.localKey}" }
      val preExistingOriginRemapsByDevice: Map<String, Map<String, Long>> =
        syncDao.getRemappedOriginRecordsSync(uid)
          .groupBy { it.originDeviceId }
          .mapValues { (_, records) ->
            records.associate { "${it.entityType}:${it.originLocalId}" to it.localId }
          }

      var uploadedCount = 0
      var deletedCount = 0
      var conflictCount = 0
      var skippedRetry = 0
      var committedBatchCount = 0
      var lastCommittedBatchId: String? = null

      var directUpdatePulledBundle = CloudRestoreApplicator.RemoteSnapshotBundle()
      val existingLocalIdsByCollection = mutableMapOf<String, MutableSet<Long>>()
      val pendingNewPulledDocs = mutableListOf<PendingPulledRecordMeta>()
      val conflictOutboxKeys = mutableListOf<Pair<String, String>>()
      val committedOutboxIds = mutableListOf<Long>()
      val immediateStateUpserts = mutableListOf<SyncRecordStateEntity>()
      val pendingPushItems = mutableListOf<PendingBatchPushItem>()
      val pendingCursorUpdates = mutableListOf<SyncCollectionCursorEntity>()

      // 1. Pre-load committed VALIDATED_CHUNKS manifests so oversized staged documents remain
      //    strictly invisible until their complete parent manifest & SHA-256 digest validate!
      ensureSyncCanProceed()
      val appliedBatchDao = syncDb.syncAppliedBatchDao()
      val alreadyAppliedBatchIds = appliedBatchDao.getAllAppliedBatchIdsSync(uid).toHashSet()
      val committedValidatedManifests = runCatching {
        syncTransport.fetchCommittedValidatedManifests(uid)
      }.getOrElse { emptyList() }.associateBy { it.batchId }
      val stagedBatchesToMarkApplied = mutableListOf<SyncAppliedBatchEntity>()
      val verifiedValidatedBatchIds = mutableSetOf<String>()
      val stagedHeldBackCollections = mutableSetOf<String>()
      val quarantinedByBatchId = linkedMapOf<String, MutableList<Pair<SyncCollectionSpec, RemoteDocSnapshot>>>()
      val visibleDocsByCollection = linkedMapOf<String, MutableList<RemoteDocSnapshot>>()
      val afterServerMsByCollection = mutableMapOf<String, Long>()

      // 1a. Pull Pass across all 27 collections: partition stagedBatchId-tagged docs into quarantine
      for (spec in specs) {
        ensureSyncCanProceed()

        // Paginated incremental pull with periodic 24h full reconciliation & anchor-loop protection
        val prevCursor = cursorDao.getCursorSync(uid, spec.collectionName)
        val needsPeriodicFullScan = prevCursor == null ||
          forceFullReconciliation ||
          prevCursor.lastFullScanAtMs <= 0L ||
          (now - prevCursor.lastFullScanAtMs) >= CloudSyncTransport.FULL_RECONCILIATION_INTERVAL_MS
        val afterServerMs = if (needsPeriodicFullScan) 0L else prevCursor!!.lastServerUpdatedAtMs
        afterServerMsByCollection[spec.collectionName] = afterServerMs
        var startAfterDocId: String? = null
        var startAfterServerMs: Long? = null
        var maxServerMsSeen = prevCursor?.lastServerUpdatedAtMs ?: 0L
        var lastDocIdSeen = prevCursor?.lastDocId ?: ""
        val pulledDocsById = linkedMapOf<String, RemoteDocSnapshot>()
        val seenCursorAnchors = mutableSetOf<String>()
        var safetyPageCounter = 0
        var paginationCompletedCleanly = true
        val maxPages = 10_000

        do {
          ensureSyncCanProceed()
          val page = syncTransport.fetchCollectionPage(
            uid = uid,
            collectionName = spec.collectionName,
            afterServerUpdatedAtMs = afterServerMs,
            startAfterDocId = startAfterDocId,
            pageSize = pullPageSize,
            startAfterServerUpdatedAtMs = startAfterServerMs
          )
          for (doc in page.docs) {
            pulledDocsById[doc.docId] = doc
          }
          if (page.maxServerUpdatedAtMs > maxServerMsSeen) {
            maxServerMsSeen = page.maxServerUpdatedAtMs
          }
          if (!page.nextCursorDocId.isNullOrBlank()) {
            lastDocIdSeen = page.nextCursorDocId
          } else if (page.docs.isNotEmpty()) {
            lastDocIdSeen = page.docs.last().docId
          }
          val nextDocId = page.nextCursorDocId
          val nextTs = page.nextCursorServerUpdatedAtMs ?: page.docs.lastOrNull()?.serverUpdatedAtMs
          safetyPageCounter++
          if (page.hasMore) {
            if (nextDocId.isNullOrBlank() || !seenCursorAnchors.add("$nextDocId:${nextTs ?: 0L}") || safetyPageCounter >= maxPages) {
              paginationCompletedCleanly = false
              break
            }
          }
          startAfterDocId = nextDocId
          startAfterServerMs = nextTs
        } while (page.hasMore)

        val pulledDocs = pulledDocsById.values.toList()

        if (paginationCompletedCleanly && (pulledDocs.isNotEmpty() || prevCursor == null || afterServerMs == 0L)) {
          pendingCursorUpdates.add(
            SyncCollectionCursorEntity(
              ownerUid = uid,
              collectionName = spec.collectionName,
              lastServerUpdatedAtMs = maxServerMsSeen,
              lastDocId = lastDocIdSeen,
              lastFullScanAtMs = if (afterServerMs == 0L) now else (prevCursor?.lastFullScanAtMs ?: now),
              pageSize = pullPageSize,
              updatedAtMs = now
            )
          )
        }

        val visibleList = visibleDocsByCollection.getOrPut(spec.collectionName) { mutableListOf() }
        for (doc in pulledDocs) {
          val stagedId = (doc.data["stagedBatchId"] as? String)?.takeIf { it.isNotBlank() }
          if (stagedId != null) {
            quarantinedByBatchId.getOrPut(stagedId) { mutableListOf() }.add(spec to doc)
          } else {
            visibleList.add(doc)
          }
        }
      }

      // 1b. Validate & promote quarantined VALIDATED_CHUNKS docs strictly atomically per batchId.
      //     Missing manifest, incomplete doc count, or SHA-256 mismatch -> promote ZERO docs & hold back cursors!
      for ((batchId, entries) in quarantinedByBatchId) {
        ensureSyncCanProceed()
        val manifest = committedValidatedManifests[batchId]
          ?: runCatching { syncTransport.getCommittedValidatedManifest(uid, batchId) }.getOrNull()
        val digests = entries.map { (spec, doc) ->
          StagedBatchCodec.extractDocDigest(spec.collectionName, doc)
        }
        val isVerified = manifest != null && StagedBatchCodec.verifyCommittedValidatedBatch(manifest, digests)
        if (isVerified) {
          verifiedValidatedBatchIds.add(batchId)
          for ((spec, doc) in entries) {
            visibleDocsByCollection.getOrPut(spec.collectionName) { mutableListOf() }.add(doc)
          }
          if (batchId !in alreadyAppliedBatchIds) {
            stagedBatchesToMarkApplied.add(
              SyncAppliedBatchEntity(
                ownerUid = uid,
                batchId = manifest!!.batchId,
                txGroupId = SyncIdentityGenerator.globalTxGroupId(manifest.originDeviceId, manifest.txGroupId),
                manifestSha256 = manifest.manifestSha256,
                operationCount = manifest.operationCount,
                appliedAtMs = now
              )
            )
          }
        } else {
          for ((spec, _) in entries) {
            stagedHeldBackCollections.add(spec.collectionName)
          }
        }
      }

      // 1c. Process Pass across all 27 collections using strictly visible (verified) remote docs
      for (spec in specs) {
        ensureSyncCanProceed()
        val afterServerMs = afterServerMsByCollection[spec.collectionName] ?: 0L
        val pulledDocs = visibleDocsByCollection[spec.collectionName].orEmpty()

        val remoteByDocId = pulledDocs.associateBy { it.docId }
        val remoteByGlobalId = pulledDocs.mapNotNull { doc ->
          val gid = (doc.data["globalSyncId"] as? String)?.takeIf { it.isNotBlank() } ?: doc.docId
          gid to doc
        }.toMap()
        val remoteByNaturalKey = pulledDocs.mapNotNull { doc ->
          val nk = spec.extractNaturalUniqueKey(doc.data)
          if (!nk.isNullOrBlank()) nk to doc else null
        }.toMap()

        // Reuse the single-pass staged local rows (eliminating duplicate 27-table Room reads!)
        val localRows = stagedLocalRowsByCollection[spec.collectionName] ?: spec.loadLocalRows(uid, localDb, now)
        val localByLocalId = localRows.associateBy { it.localId }
        existingLocalIdsByCollection
          .getOrPut(spec.collectionName) { mutableSetOf() }
          .addAll(localByLocalId.keys)
        val matchedRemoteDocIds = mutableSetOf<String>()

        // 2. Evaluate all local records against pulled remote snapshots + baseline
        for (row in localRows) {
          ensureSyncCanProceed()
          val stateKey = "${spec.collectionName}:${row.localKey}"
          val prevState = existingStates[stateKey]
          val globalId = resolveGlobalSyncId(spec, row, prevState, deviceId)
          val cloudDocId = resolveCloudDocId(spec, prevState, globalId, row.cloudDocId)
          val originDev = prevState?.originDeviceId?.ifBlank { deviceId } ?: deviceId
          val outboxEntry = activeOutboxByKey[stateKey]
          val effectiveTxGroupId = prevState?.txGroupId?.takeIf { it.startsWith("g_") }
            ?: outboxEntry?.txGroupId?.takeIf { it.startsWith("g_") }
            ?: SyncIdentityGenerator.globalTxGroupId(
              originDeviceId = originDev,
              localGroupKey = row.txGroupId.ifBlank { "${spec.collectionName}_${row.localKey}" }
            )

          // Locate remote document by globalSyncId, cloudDocId, or naturalUniqueKey (duplicate prevention!)
          var remoteSnap: RemoteDocSnapshot? =
            remoteByGlobalId[globalId]
              ?: remoteByDocId[cloudDocId]
              ?: row.naturalUniqueKey?.let { remoteByNaturalKey[it] }

          val isLocalDirty = prevState == null || prevState.lastSyncedHash != row.contentHash || prevState.syncStatus != SyncStatus.SYNCED.name

          // Under incremental cursors, if local has a pending change and the remote doc wasn't in the delta page,
          // fetch the exact target cloud doc before writing so we NEVER silently overwrite a diverged cloud state!
          var fallbackQuarantined = false
          if (remoteSnap == null && isLocalDirty && prevState?.lastSyncedHash != null) {
            val fetched = syncTransport.getDocument(uid, spec.collectionName, cloudDocId)
            val fbStagedId = (fetched?.data?.get("stagedBatchId") as? String)?.takeIf { it.isNotBlank() }
            if (fbStagedId != null && fbStagedId !in verifiedValidatedBatchIds) {
              stagedHeldBackCollections.add(spec.collectionName)
              fallbackQuarantined = true
              remoteSnap = null
            } else {
              remoteSnap = fetched
            }
          }
          if (fallbackQuarantined) {
            continue
          }

          if (remoteSnap != null) {
            matchedRemoteDocIds.add(remoteSnap.docId)
          }

          val remoteData = remoteSnap?.data
          val remoteDeleted = (remoteData?.get("deleted") as? Boolean) == true
          val rawRemoteHash = remoteData?.get("contentHash") as? String
          val remoteOriginDevForHash = (remoteData?.get("originDeviceId") as? String)?.ifBlank { originDev } ?: originDev
          val originRemapsForRow = preExistingOriginRemapsByDevice[remoteOriginDevForHash].orEmpty()
          val fkRemappedRemoteData = if (remoteData != null && !remoteDeleted && originRemapsForRow.isNotEmpty()) {
            CloudRestoreApplicator.remapRemotePayloadForeignKeys(
              entityType = spec.collectionName,
              payload = remoteData,
              originRemaps = originRemapsForRow
            )
          } else {
            remoteData
          }
          val remoteHash = if (fkRemappedRemoteData != null && !remoteDeleted && originRemapsForRow.isNotEmpty()) {
            CloudSyncConflictEngine.computeBusinessHash(fkRemappedRemoteData)
          } else {
            rawRemoteHash
          }
          val remoteRev = remoteData?.let { spec.extractRemoteRevision(it) }
          val remoteUpd = remoteData?.let { spec.extractRemoteUpdatedAtMs(it) }
          val effectiveCloudDocId = remoteSnap?.docId ?: cloudDocId
          val effectiveGlobalId = (remoteData?.get("globalSyncId") as? String)?.takeIf { it.isNotBlank() } ?: globalId

          if (!forceRetryFailed &&
            prevState?.syncStatus == SyncStatus.FAILED.name &&
            now < prevState.nextRetryAtMs
          ) {
            skippedRetry++
            continue
          }

          if (prevState?.syncStatus == SyncStatus.CONFLICT.name &&
            prevState.remoteConflictHash == remoteHash &&
            prevState.currentLocalHash == row.contentHash
          ) {
            conflictCount++
            continue
          }

          // Handle remote deletion tombstone for an existing local record
          if (spec.supportsDeletion && remoteDeleted && remoteSnap != null) {
            val localChangedSinceSync = prevState?.lastSyncedHash != null && prevState.lastSyncedHash != row.contentHash
            if (localChangedSinceSync) {
              conflictCount++
              conflictOutboxKeys.add(spec.collectionName to row.localKey)
              immediateStateUpserts.add(
                SyncRecordStateEntity(
                  ownerUid = uid,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  localId = row.localId,
                  cloudDocId = effectiveCloudDocId,
                  displayLabel = row.displayLabel,
                  syncStatus = SyncStatus.CONFLICT.name,
                  lastSyncedHash = prevState?.lastSyncedHash,
                  currentLocalHash = row.contentHash,
                  remoteConflictHash = remoteHash ?: "REMOTE_DELETED",
                  remotePayloadJson = SyncCollectionSpec.serializeRemotePayloadForConflict(remoteData!!),
                  localRevision = row.revisionVersion,
                  remoteRevision = remoteRev ?: 1,
                  localUpdatedAtMs = row.localUpdatedAtMs,
                  remoteUpdatedAtMs = remoteUpd ?: now,
                  lastSyncedAtMs = prevState?.lastSyncedAtMs,
                  globalSyncId = effectiveGlobalId,
                  originDeviceId = originDev,
                  originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                  txGroupId = effectiveTxGroupId,
                  lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                )
              )
            } else {
              directUpdatePulledBundle = CloudRestoreApplicator.parseConflictCandidateToApply(
                entityType = spec.collectionName,
                payload = remoteData!!,
                bundle = directUpdatePulledBundle,
                overrideLocalId = row.localId
              )
              if (outboxEntry != null) committedOutboxIds.add(outboxEntry.outboxId)
              immediateStateUpserts.add(
                SyncRecordStateEntity(
                  ownerUid = uid,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  localId = row.localId,
                  cloudDocId = effectiveCloudDocId,
                  displayLabel = row.displayLabel,
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = remoteHash ?: "REMOTE_DELETED",
                  currentLocalHash = remoteHash ?: "REMOTE_DELETED",
                  localRevision = remoteRev ?: 1,
                  remoteRevision = remoteRev ?: 1,
                  localUpdatedAtMs = remoteUpd ?: now,
                  remoteUpdatedAtMs = remoteUpd ?: now,
                  lastSyncedAtMs = now,
                  globalSyncId = effectiveGlobalId,
                  originDeviceId = originDev,
                  originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                  txGroupId = effectiveTxGroupId,
                  isDeleted = true,
                  deletedAtMs = (remoteData["deletedAtEpochMs"] as? Number)?.toLong() ?: now,
                  lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                )
              )
            }
            continue
          }

          // If incremental pull returned no remote update AND local has no dirty change since last sync, skip cleanly
          if (remoteSnap == null && !isLocalDirty && prevState?.lastSyncedHash == row.contentHash) {
            continue
          }

          val effectiveCloudHash = remoteHash ?: prevState?.lastSyncedHash?.takeIf { remoteSnap == null && afterServerMs > 0L }
          val decision = CloudSyncConflictEngine.classifySyncAction(
            localHash = row.contentHash,
            cloudHash = effectiveCloudHash,
            lastSyncedHash = prevState?.lastSyncedHash,
            localUpdatedAtMs = row.localUpdatedAtMs,
            cloudUpdatedAtMs = remoteUpd,
            localRevision = row.revisionVersion,
            cloudRevision = remoteRev
          )

          when (decision) {
            SyncComparisonDecision.NO_CHANGE -> {
              immediateStateUpserts.add(
                SyncRecordStateEntity(
                  ownerUid = uid,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  localId = row.localId,
                  cloudDocId = effectiveCloudDocId,
                  displayLabel = row.displayLabel,
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = row.contentHash,
                  currentLocalHash = row.contentHash,
                  localRevision = row.revisionVersion,
                  remoteRevision = remoteRev ?: row.revisionVersion,
                  localUpdatedAtMs = row.localUpdatedAtMs,
                  remoteUpdatedAtMs = remoteUpd ?: row.localUpdatedAtMs,
                  lastSyncedAtMs = now,
                  globalSyncId = effectiveGlobalId,
                  originDeviceId = originDev,
                  originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                  txGroupId = effectiveTxGroupId,
                  lastServerUpdatedAtMs = remoteSnap?.serverUpdatedAtMs ?: (prevState?.lastServerUpdatedAtMs ?: 0L)
                )
              )
              if (outboxEntry != null) {
                committedOutboxIds.add(outboxEntry.outboxId)
              }
            }

            SyncComparisonDecision.PULL_TO_LOCAL -> {
              if (fkRemappedRemoteData != null && remoteData != null && remoteHash != null) {
                // Target THIS local record's localId while preserving FK-remapped parent references!
                val patchedRemoteData = fkRemappedRemoteData.toMutableMap().apply {
                  if (row.localId > 0L && containsKey("localId")) {
                    put("localId", row.localId)
                  }
                }
                directUpdatePulledBundle = CloudRestoreApplicator.parseConflictCandidateToApply(
                  entityType = spec.collectionName,
                  payload = patchedRemoteData,
                  bundle = directUpdatePulledBundle,
                  overrideLocalId = row.localId
                )
                if (outboxEntry != null) committedOutboxIds.add(outboxEntry.outboxId)
                immediateStateUpserts.add(
                  SyncRecordStateEntity(
                    ownerUid = uid,
                    entityType = spec.collectionName,
                    localKey = row.localKey,
                    localId = row.localId,
                    cloudDocId = effectiveCloudDocId,
                    displayLabel = row.displayLabel,
                    syncStatus = SyncStatus.SYNCED.name,
                    lastSyncedHash = remoteHash,
                    currentLocalHash = remoteHash,
                    localRevision = remoteRev ?: 1,
                    remoteRevision = remoteRev ?: 1,
                    localUpdatedAtMs = remoteUpd ?: row.localUpdatedAtMs,
                    remoteUpdatedAtMs = remoteUpd ?: row.localUpdatedAtMs,
                    lastSyncedAtMs = now,
                    globalSyncId = effectiveGlobalId,
                    originDeviceId = (remoteData["originDeviceId"] as? String)?.ifBlank { originDev } ?: originDev,
                    originLocalId = prevState?.originLocalId?.takeIf { it > 0L }
                      ?: ((remoteData["localId"] as? Number)?.toLong()?.takeIf { it > 0L } ?: row.localId),
                    txGroupId = (remoteData["txGroupId"] as? String)?.takeIf { it.isNotBlank() }?.let {
                      SyncIdentityGenerator.globalTxGroupId(remoteOriginDevForHash, it)
                    } ?: effectiveTxGroupId,
                    lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                  )
                )
              }
            }

            SyncComparisonDecision.CONFLICT_NEEDS_REVIEW -> {
              conflictCount++
              conflictOutboxKeys.add(spec.collectionName to row.localKey)
              immediateStateUpserts.add(
                SyncRecordStateEntity(
                  ownerUid = uid,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  localId = row.localId,
                  cloudDocId = effectiveCloudDocId,
                  displayLabel = row.displayLabel,
                  syncStatus = SyncStatus.CONFLICT.name,
                  lastSyncedHash = prevState?.lastSyncedHash,
                  currentLocalHash = row.contentHash,
                  remoteConflictHash = remoteHash,
                  remotePayloadJson = remoteData?.let { SyncCollectionSpec.serializeRemotePayloadForConflict(it) },
                  localRevision = row.revisionVersion,
                  remoteRevision = remoteRev ?: 1,
                  localUpdatedAtMs = row.localUpdatedAtMs,
                  remoteUpdatedAtMs = remoteUpd ?: 0L,
                  lastSyncedAtMs = prevState?.lastSyncedAtMs,
                  globalSyncId = effectiveGlobalId,
                  originDeviceId = originDev,
                  originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                  txGroupId = effectiveTxGroupId,
                  lastServerUpdatedAtMs = remoteSnap?.serverUpdatedAtMs ?: (prevState?.lastServerUpdatedAtMs ?: 0L)
                )
              )
            }

            SyncComparisonDecision.PUSH_TO_CLOUD -> {
              if (remoteSnap == null) {
                val payload = FirestoreSyncMappers.attachSyncIdentity(
                  map = row.fields.toMutableMap(),
                  globalSyncId = effectiveGlobalId,
                  originDeviceId = originDev,
                  txGroupId = effectiveTxGroupId
                )
                // Always attach updatedAt (permitted by V6 rules even on append-only creates) so incremental cursors catch every doc!
                val createPayload = FirestoreSyncMappers.attachCreateTimestamps(
                  payload,
                  hasUpdatedAt = true
                )
                pendingPushItems.add(
                  PendingBatchPushItem(
                    spec = spec,
                    txGroupId = effectiveTxGroupId,
                    batchOp = SyncBatchOp.SetDoc(spec.collectionName, effectiveCloudDocId, createPayload),
                    successState = SyncRecordStateEntity(
                      ownerUid = uid,
                      entityType = spec.collectionName,
                      localKey = row.localKey,
                      localId = row.localId,
                      cloudDocId = effectiveCloudDocId,
                      displayLabel = row.displayLabel,
                      syncStatus = SyncStatus.SYNCED.name,
                      lastSyncedHash = row.contentHash,
                      currentLocalHash = row.contentHash,
                      localRevision = row.revisionVersion,
                      remoteRevision = row.revisionVersion,
                      localUpdatedAtMs = row.localUpdatedAtMs,
                      remoteUpdatedAtMs = row.localUpdatedAtMs,
                      lastSyncedAtMs = now,
                      globalSyncId = effectiveGlobalId,
                      originDeviceId = originDev,
                      originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                      txGroupId = effectiveTxGroupId,
                      lastServerUpdatedAtMs = now
                    ),
                    prevState = prevState,
                    outboxId = outboxEntry?.outboxId,
                    isDelete = false
                  )
                )
              } else if (spec.appendOnly || remoteData == null || !spec.canUpdateRemote(row.fields, remoteData)) {
                conflictCount++
                conflictOutboxKeys.add(spec.collectionName to row.localKey)
                immediateStateUpserts.add(
                  SyncRecordStateEntity(
                    ownerUid = uid,
                    entityType = spec.collectionName,
                    localKey = row.localKey,
                    localId = row.localId,
                    cloudDocId = effectiveCloudDocId,
                    displayLabel = row.displayLabel,
                    syncStatus = SyncStatus.CONFLICT.name,
                    lastSyncedHash = prevState?.lastSyncedHash,
                    currentLocalHash = row.contentHash,
                    remoteConflictHash = remoteHash,
                    remotePayloadJson = remoteData?.let { SyncCollectionSpec.serializeRemotePayloadForConflict(it) },
                    localRevision = row.revisionVersion,
                    remoteRevision = remoteRev ?: 1,
                    localUpdatedAtMs = row.localUpdatedAtMs,
                    remoteUpdatedAtMs = remoteUpd ?: 0L,
                    lastSyncedAtMs = prevState?.lastSyncedAtMs,
                    globalSyncId = effectiveGlobalId,
                    originDeviceId = originDev,
                    originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                    txGroupId = effectiveTxGroupId,
                    lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                  )
                )
              } else {
                val updateFieldsWithGroup = row.fields.toMutableMap().apply {
                  put("txGroupId", effectiveTxGroupId)
                }
                val updatePayload = FirestoreSyncMappers.attachUpdateTimestamp(
                  fullMap = updateFieldsWithGroup,
                  immutableKeys = spec.immutableUpdateKeys
                )
                pendingPushItems.add(
                  PendingBatchPushItem(
                    spec = spec,
                    txGroupId = effectiveTxGroupId,
                    batchOp = SyncBatchOp.UpdateDoc(spec.collectionName, effectiveCloudDocId, updatePayload),
                    successState = SyncRecordStateEntity(
                      ownerUid = uid,
                      entityType = spec.collectionName,
                      localKey = row.localKey,
                      localId = row.localId,
                      cloudDocId = effectiveCloudDocId,
                      displayLabel = row.displayLabel,
                      syncStatus = SyncStatus.SYNCED.name,
                      lastSyncedHash = row.contentHash,
                      currentLocalHash = row.contentHash,
                      localRevision = row.revisionVersion,
                      remoteRevision = row.revisionVersion,
                      localUpdatedAtMs = row.localUpdatedAtMs,
                      remoteUpdatedAtMs = row.localUpdatedAtMs,
                      lastSyncedAtMs = now,
                      globalSyncId = effectiveGlobalId,
                      originDeviceId = originDev,
                      originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                      txGroupId = effectiveTxGroupId,
                      lastServerUpdatedAtMs = now
                    ),
                    prevState = prevState,
                    outboxId = outboxEntry?.outboxId,
                    isDelete = false
                  )
                )
              }
            }
          }
        }

        // 3. Stage remote tombstone updates for locally deleted rows on deletion-capable collections
        if (spec.supportsDeletion) {
          val deletedStates = syncDao.getAllForEntitySync(uid, spec.collectionName)
            .filter { it.isDeleted && it.syncStatus != SyncStatus.SYNCED.name && it.lastSyncedHash != null }
          for (delState in deletedStates) {
            val delOutbox = activeOutboxByKey["${spec.collectionName}:${delState.localKey}"]
            val delAt = delState.deletedAtMs ?: now
            val delOriginDev = delState.originDeviceId.ifBlank { deviceId }
            val delTxGroup = delState.txGroupId.takeIf { it.startsWith("g_") }
              ?: SyncIdentityGenerator.globalTxGroupId(
                originDeviceId = delOriginDev,
                localGroupKey = delState.txGroupId.ifBlank { "del_${spec.collectionName}_${delState.localKey}" }
              )
            val tombstonePayload = linkedMapOf<String, Any>(
              "deleted" to true,
              "deletedAtEpochMs" to delAt,
              "localUpdatedAtMs" to delAt,
              "txGroupId" to delTxGroup,
              "contentHash" to delState.currentLocalHash,
              "updatedAt" to FieldValue.serverTimestamp()
            )
            pendingPushItems.add(
              PendingBatchPushItem(
                spec = spec,
                txGroupId = delTxGroup,
                batchOp = SyncBatchOp.UpdateDoc(spec.collectionName, delState.cloudDocId, tombstonePayload),
                successState = delState.copy(
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = delState.currentLocalHash,
                  lastSyncedAtMs = now,
                  txGroupId = delTxGroup,
                  lastError = null,
                  lastServerUpdatedAtMs = now
                ),
                prevState = delState,
                outboxId = delOutbox?.outboxId,
                isDelete = true
              )
            )
          }
        }

        // 4. Evaluate cloud-only documents (created on another device / new install restore)
        for (remoteSnap in pulledDocs) {
          if (remoteSnap.docId in matchedRemoteDocIds) continue
          val remoteData = remoteSnap.data
          if ((remoteData["deleted"] as? Boolean) == true) continue
          val remoteHash = remoteData["contentHash"] as? String ?: continue
          val remoteLocalId = (remoteData["localId"] as? Number)?.toLong() ?: 0L
          val remoteLocalKey = (remoteData["settingKey"] as? String)
            ?: remoteLocalId.takeIf { it > 0L }?.toString()
            ?: remoteSnap.docId
          val remoteGlobalId = (remoteData["globalSyncId"] as? String)?.takeIf { it.isNotBlank() } ?: remoteSnap.docId
          val remoteOriginDev = (remoteData["originDeviceId"] as? String)?.ifBlank { "remote" } ?: "remote"
          val rawRemoteTxGroup = (remoteData["txGroupId"] as? String) ?: ""
          val remoteTxGroup = if (rawRemoteTxGroup.isNotBlank()) {
            SyncIdentityGenerator.globalTxGroupId(remoteOriginDev, rawRemoteTxGroup)
          } else {
            ""
          }

          pendingNewPulledDocs.add(
            PendingPulledRecordMeta(
              entityType = spec.collectionName,
              originalRemoteLocalId = remoteLocalId,
              originalLocalKey = remoteLocalKey,
              cloudDocId = remoteSnap.docId,
              globalSyncId = remoteGlobalId,
              originDeviceId = remoteOriginDev,
              txGroupId = remoteTxGroup,
              remoteHash = remoteHash,
              remoteRevision = spec.extractRemoteRevision(remoteData),
              remoteUpdatedAtMs = spec.extractRemoteUpdatedAtMs(remoteData),
              serverUpdatedAtMs = remoteSnap.serverUpdatedAtMs,
              isDeleted = false,
              payload = remoteData
            )
          )
        }
      }

      // Obsolete sync_staged_chunks (opsJson blob) pull path removed in favor of schema-validated
      // VALIDATED_CHUNKS direct publication verified above in Step 1b.

      // 5. Receiver-side financial operation completeness check:
      //    NEVER apply a partial financial transaction (e.g., invoice items or payment allocations
      //    without their parent header) into Room! Hold back incomplete groups + their cursors cleanly.
      val incompletePulledTxGroups = CloudOperationBoundaryResolver.findIncompletePulledFinancialGroups(
        localDb = localDb,
        pulledRecords = pendingNewPulledDocs.map { meta ->
          CloudOperationBoundaryResolver.PulledRecordRef(
            entityType = meta.entityType,
            originalRemoteLocalId = meta.originalRemoteLocalId,
            cloudDocId = meta.cloudDocId,
            originDeviceId = meta.originDeviceId,
            txGroupId = meta.txGroupId,
            payload = meta.payload,
            originRemaps = preExistingOriginRemapsByDevice[meta.originDeviceId].orEmpty()
          )
        }
      )
      val heldBackCollections = if (incompletePulledTxGroups.isEmpty()) {
        emptySet()
      } else {
        pendingNewPulledDocs
          .filter { it.txGroupId.isNotBlank() && it.txGroupId in incompletePulledTxGroups }
          .map { it.entityType }
          .toSet()
      }
      val completePendingNewPulledDocs = if (incompletePulledTxGroups.isEmpty()) {
        pendingNewPulledDocs
      } else {
        pendingNewPulledDocs.filterNot { it.txGroupId.isNotBlank() && it.txGroupId in incompletePulledTxGroups }
      }
      val eligibleStagedBatchesToMarkApplied = if (incompletePulledTxGroups.isEmpty()) {
        stagedBatchesToMarkApplied
      } else {
        stagedBatchesToMarkApplied.filterNot { it.txGroupId in incompletePulledTxGroups }
      }

      // 5b. Apply in-place remote updates AND remap cross-device colliding localIds per originDeviceId
      //     (consulting previously persisted cross-pull originLocalId -> localId remaps so child FKs stay intact!)
      ensureSyncCanProceed()
      var pulledCount = 0
      var totalRemappedCollisions = 0

      if (directUpdatePulledBundle.totalCount() > 0) {
        CloudRestoreApplicator.applyBundleTransactionally(localDb, directUpdatePulledBundle, mutationGate)
        pulledCount += directUpdatePulledBundle.totalCount()
      }

      if (completePendingNewPulledDocs.isNotEmpty()) {
        val groupedByOrigin = completePendingNewPulledDocs.groupBy { it.originDeviceId }
        for ((originDev, originMetas) in groupedByOrigin) {
          ensureSyncCanProceed()
          val orderedOriginMetas = originMetas.sortedBy { specOrderByName[it.entityType] ?: Int.MAX_VALUE }
          var originBundle = CloudRestoreApplicator.RemoteSnapshotBundle()
          val originCollidingKeys = mutableSetOf<String>()
          for (meta in orderedOriginMetas) {
            val occupied = existingLocalIdsByCollection.getOrPut(meta.entityType) { mutableSetOf() }
            if (meta.entityType != "app_settings" && meta.originalRemoteLocalId > 0L && meta.originalRemoteLocalId in occupied) {
              originCollidingKeys.add("${meta.entityType}:${meta.originalRemoteLocalId}")
            }
            originBundle = CloudRestoreApplicator.parseConflictCandidateToApply(
              entityType = meta.entityType,
              payload = meta.payload,
              bundle = originBundle
            )
          }

          val remapOutcome = CloudRestoreApplicator.remapCollidingRemoteIds(
            db = localDb,
            bundle = originBundle,
            collidingKeys = originCollidingKeys,
            preExistingOriginRemaps = preExistingOriginRemapsByDevice[originDev].orEmpty()
          )
          val finalOriginBundle = remapOutcome.remappedBundle
          val originPulledCount = finalOriginBundle.totalCount()
          if (originPulledCount > 0) {
            CloudRestoreApplicator.applyBundleTransactionally(localDb, finalOriginBundle, mutationGate)
            pulledCount += originPulledCount
          }
          totalRemappedCollisions += remapOutcome.assignedLocalIds.size

          val combinedOriginRemaps = preExistingOriginRemapsByDevice[originDev].orEmpty() + remapOutcome.assignedLocalIds

          for (meta in orderedOriginMetas) {
            val remappedId = remapOutcome.assignedLocalIds["${meta.entityType}:${meta.originalRemoteLocalId}"]
              ?: meta.originalRemoteLocalId
            if (meta.entityType != "app_settings" && remappedId > 0L) {
              existingLocalIdsByCollection.getOrPut(meta.entityType) { mutableSetOf() }.add(remappedId)
            }
            val finalLocalKey = if (meta.entityType == "app_settings") meta.originalLocalKey else remappedId.toString()
            val localSpaceHash = if (combinedOriginRemaps.isNotEmpty() && !meta.isDeleted && meta.payload.isNotEmpty()) {
              val fkRemappedPayload = CloudRestoreApplicator.remapRemotePayloadForeignKeys(
                entityType = meta.entityType,
                payload = meta.payload,
                originRemaps = combinedOriginRemaps
              )
              CloudSyncConflictEngine.computeBusinessHash(fkRemappedPayload)
            } else {
              meta.remoteHash
            }
            immediateStateUpserts.add(
              SyncRecordStateEntity(
                ownerUid = uid,
                entityType = meta.entityType,
                localKey = finalLocalKey,
                localId = remappedId,
                cloudDocId = meta.cloudDocId,
                displayLabel = "${meta.entityType} #$finalLocalKey",
                syncStatus = SyncStatus.SYNCED.name,
                lastSyncedHash = localSpaceHash,
                currentLocalHash = localSpaceHash,
                localRevision = meta.remoteRevision,
                remoteRevision = meta.remoteRevision,
                localUpdatedAtMs = meta.remoteUpdatedAtMs,
                remoteUpdatedAtMs = meta.remoteUpdatedAtMs,
                lastSyncedAtMs = now,
                globalSyncId = meta.globalSyncId,
                originDeviceId = meta.originDeviceId,
                originLocalId = meta.originalRemoteLocalId,
                txGroupId = meta.txGroupId,
                isDeleted = meta.isDeleted,
                lastServerUpdatedAtMs = meta.serverUpdatedAtMs
              )
            )
          }
        }
      }

      if (pulledCount > 0) {
        lastScannedRevisionByUid[uid] = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(localDb)
      }

      val allHeldBackCollections = heldBackCollections + stagedHeldBackCollections
      val safeCursorUpdates = if (allHeldBackCollections.isEmpty()) {
        pendingCursorUpdates
      } else {
        pendingCursorUpdates.filterNot { it.collectionName in allHeldBackCollections }
      }

      // Persist pulled SyncRecordState, outbox transitions, applied staged batches, and incremental cursors ATOMICALLY in Sync DB!
      if (immediateStateUpserts.isNotEmpty() ||
        safeCursorUpdates.isNotEmpty() ||
        committedOutboxIds.isNotEmpty() ||
        conflictOutboxKeys.isNotEmpty() ||
        eligibleStagedBatchesToMarkApplied.isNotEmpty()
      ) {
        syncDb.withTransaction {
          if (immediateStateUpserts.isNotEmpty()) {
            syncDao.upsertAllRecords(immediateStateUpserts)
          }
          if (committedOutboxIds.isNotEmpty()) {
            outboxDao.updateBatchStatus(committedOutboxIds, "COMMITTED", now, null, 0, 0L)
          }
          for ((cEntity, cKey) in conflictOutboxKeys) {
            outboxDao.updateStatusForRecordSync(uid, cEntity, cKey, "CONFLICT_HELD", now, "Pending owner conflict review")
          }
          for (applied in eligibleStagedBatchesToMarkApplied) {
            appliedBatchDao.markApplied(applied)
          }
          for (cursor in safeCursorUpdates) {
            cursorDao.upsert(cursor)
          }
        }
      }

      // 6. Commit pending pushes atomically per transaction group (`txGroupId`) via WriteBatch + receipt
      val groupedPushes = pendingPushItems
        .groupBy { it.txGroupId }
        .entries
        .sortedBy { (_, items) -> items.minOfOrNull { specOrderByName[it.spec.collectionName] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE }

      for ((txGroupId, groupItems) in groupedPushes) {
        ensureSyncCanProceed()
        val orderedItems = groupItems.sortedBy { specOrderByName[it.spec.collectionName] ?: Int.MAX_VALUE }
        val groupFingerprint = orderedItems.joinToString("|") {
          "${it.spec.collectionName}:${it.batchOp.docId}:${it.successState.currentLocalHash}:${it.isDelete}"
        }
        val deterministicBatchId = SyncIdentityGenerator.sanitizeDocId(
          "b_${deviceId.take(12)}_${CloudSyncConflictEngine.computeSha256("$txGroupId|$groupFingerprint").take(24)}"
        )
        val outboxIds = orderedItems.mapNotNull { it.outboxId }

        try {
          if (outboxIds.isNotEmpty()) {
            outboxDao.updateBatchStatus(outboxIds, "IN_FLIGHT", now, null, 0, 0L)
          }
          // Crash-safe idempotency check: if a previous attempt committed on server before network dropped,
          // the append-only receipt already exists and we MUST NOT re-commit duplicates!
          val alreadyCommitted = syncTransport.hasBatchReceipt(uid, deterministicBatchId)
          if (!alreadyCommitted) {
            syncTransport.commitAtomicBatch(
              uid = uid,
              batchId = deterministicBatchId,
              txGroupId = txGroupId,
              originDeviceId = deviceId,
              ops = orderedItems.map { it.batchOp },
              committedAtEpochMs = now
            )
          }
          committedBatchCount++
          lastCommittedBatchId = deterministicBatchId
          uploadedCount += orderedItems.count { !it.isDelete }
          deletedCount += orderedItems.count { it.isDelete }
          syncDb.withTransaction {
            syncDao.upsertAllRecords(orderedItems.map { it.successState })
            if (outboxIds.isNotEmpty()) {
              outboxDao.updateBatchStatus(outboxIds, "COMMITTED", now, null, 1, 0L)
            }
            syncDb.syncOperationJournalDao().markCommittedByTxGroupSync(uid, txGroupId, now)
          }
          val localOpKeys = stagedScan.localOperationKeysByTxGroup[txGroupId].orEmpty()
          if (localOpKeys.isNotEmpty()) {
            localDb.operationBoundaryJournalDao().markCommittedByKeysSync(localOpKeys, now)
          }
        } catch (e: CancellationException) {
          // Leave outbox recoverable on next launch; abort cleanly for sign-out
          throw e
        } catch (e: Exception) {
          val friendlyError = FirestoreErrorHandler.userFriendlyMessage(e)
          val failedStates = orderedItems.map { item ->
            val nextRetryCount = (item.prevState?.retryCount ?: 0) + 1
            item.successState.copy(
              syncStatus = SyncStatus.FAILED.name,
              lastSyncedHash = item.prevState?.lastSyncedHash,
              lastSyncedAtMs = item.prevState?.lastSyncedAtMs,
              retryCount = nextRetryCount,
              nextRetryAtMs = CloudSyncConflictEngine.computeNextRetryAtMs(nextRetryCount - 1, now),
              lastError = friendlyError
            )
          }
          syncDb.withTransaction {
            syncDao.upsertAllRecords(failedStates)
            if (outboxIds.isNotEmpty()) {
              val maxRetry = orderedItems.maxOfOrNull { it.prevState?.retryCount ?: 0 } ?: 0
              outboxDao.updateBatchStatus(
                ids = outboxIds,
                status = "FAILED",
                nowMs = now,
                lastError = friendlyError,
                attemptDelta = 1,
                nextRetryAtMs = CloudSyncConflictEngine.computeNextRetryAtMs(maxRetry, now)
              )
            }
          }
        }
      }

      // Prune committed outbox & operation journal entries older than 7 days to keep sync DB lean
      val pruneBeforeMs = now - 7L * 24L * 60L * 60L * 1000L
      outboxDao.pruneCommittedBeforeSync(uid, pruneBeforeMs)
      syncDb.syncOperationJournalDao().pruneCommittedBeforeSync(uid, pruneBeforeMs)
      localDb.operationBoundaryJournalDao().pruneCommittedBeforeSync(pruneBeforeMs)

      recomputeWorkspaceMeta(
        uid = uid,
        lastSyncedAtMs = now,
        lastError = null,
        lastSyncBatchId = lastCommittedBatchId
      )

      Result.success(
        SyncSummary(
          uploadedCount = uploadedCount,
          pulledCount = pulledCount,
          conflictCount = conflictCount,
          skippedRetryBackoffCount = skippedRetry,
          syncedAtEpochMs = now,
          committedBatchCount = committedBatchCount,
          remappedCollisionCount = totalRemappedCollisions,
          deletedCount = deletedCount
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val msg = FirestoreErrorHandler.userFriendlyMessage(e)
      recomputeWorkspaceMeta(uid, lastSyncedAtMs = null, lastError = msg)
      Result.failure(e)
    }
  }

  /**
   * Performs a strictly READ-ONLY non-destructive comparison between local Room records and
   * cloud Firestore documents (zero local or cloud mutations) for Pre-Activation Safety Pre-Flight.
   *
   * Also probes live Firestore workspace schema version and detects whether V6 collections
   * (`financial_invoice_baselines`, `financial_adjustment_events`, `financial_operations`) are
   * blocked by legacy V5 deployed Firestore rules (`PERMISSION_DENIED`) so the owner sees an
   * explicit deployment readiness verdict without aborting comparison of existing collections.
   */
  suspend fun runNonDestructiveComparison(uid: String): Result<SyncComparisonReport> = withContext(Dispatchers.IO) {
    try {
      val now = System.currentTimeMillis()
      val existingStates = syncDb.syncStateDao().getAllForUserSync(uid)
        .associateBy { "${it.entityType}:${it.localKey}" }
      val collectionSummaries = mutableListOf<CollectionComparisonSummary>()
      val blockedV6Collections = mutableListOf<String>()

      val workspaceInfo = runCatching { syncTransport.getWorkspaceInfo(uid) }.getOrElse { err ->
        val fsEx = FirestoreErrorHandler.unwrapFirestoreException(err)
        if (fsEx?.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
          fsEx?.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
        ) {
          return@withContext Result.failure(err)
        }
        RemoteWorkspaceInfo(exists = false)
      }

      val v6NewCollections = setOf(
        "financial_invoice_baselines",
        "financial_adjustment_events",
        "financial_operations"
      )

      val cloudFingerprintParts = mutableListOf<String>()
      cloudFingerprintParts.add("ws:${workspaceInfo.exists}:${workspaceInfo.schemaVersion ?: -1}")

      val committedValidatedManifests = runCatching {
        syncTransport.fetchCommittedValidatedManifests(uid)
      }.getOrElse { emptyList() }.associateBy { it.batchId }
      val pulledNonDeletedByCollection = linkedMapOf<String, MutableList<RemoteDocSnapshot>>()
      val quarantinedComparisonByBatchId = linkedMapOf<String, MutableList<Pair<SyncCollectionSpec, RemoteDocSnapshot>>>()
      val blockedCollectionSet = mutableSetOf<String>()

      for (spec in specs) {
        ensureSyncCanProceed()
        val remoteDocsById = linkedMapOf<String, RemoteDocSnapshot>()
        var startAfter: String? = null
        var startAfterServerMs: Long? = null
        val seenAnchors = mutableSetOf<String>()
        var pages = 0
        var v6RuleBlocked = false
        try {
          do {
            val page = syncTransport.fetchCollectionPage(
              uid = uid,
              collectionName = spec.collectionName,
              afterServerUpdatedAtMs = 0L,
              startAfterDocId = startAfter,
              pageSize = pullPageSize,
              startAfterServerUpdatedAtMs = startAfterServerMs
            )
            page.docs
              .filter { (it.data["deleted"] as? Boolean) != true }
              .forEach { remoteDocsById[it.docId] = it }
            val nextDocId = page.nextCursorDocId
            val nextTs = page.nextCursorServerUpdatedAtMs ?: page.docs.lastOrNull()?.serverUpdatedAtMs
            pages++
            if (page.hasMore && (nextDocId.isNullOrBlank() || !seenAnchors.add("$nextDocId:${nextTs ?: 0L}") || pages >= 10_000)) {
              break
            }
            startAfter = nextDocId
            startAfterServerMs = nextTs
          } while (page.hasMore)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          val fsEx = FirestoreErrorHandler.unwrapFirestoreException(e)
          val isPermissionDenied = fsEx?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
            e.message?.contains("PERMISSION_DENIED", ignoreCase = true) == true
          if (isPermissionDenied && spec.collectionName in v6NewCollections) {
            v6RuleBlocked = true
            blockedV6Collections.add(spec.collectionName)
            blockedCollectionSet.add(spec.collectionName)
          } else {
            throw e
          }
        }

        if (!v6RuleBlocked) {
          val visibleList = pulledNonDeletedByCollection.getOrPut(spec.collectionName) { mutableListOf() }
          for (doc in remoteDocsById.values) {
            val stagedId = (doc.data["stagedBatchId"] as? String)?.takeIf { it.isNotBlank() }
            if (stagedId != null) {
              quarantinedComparisonByBatchId.getOrPut(stagedId) { mutableListOf() }.add(spec to doc)
            } else {
              visibleList.add(doc)
            }
          }
        }
      }

      // Strictly promote only verified VALIDATED_CHUNKS batches into non-destructive comparison
      for ((batchId, entries) in quarantinedComparisonByBatchId) {
        val manifest = committedValidatedManifests[batchId]
          ?: runCatching { syncTransport.getCommittedValidatedManifest(uid, batchId) }.getOrNull()
        val digests = entries.map { (spec, doc) ->
          StagedBatchCodec.extractDocDigest(spec.collectionName, doc)
        }
        if (manifest != null && StagedBatchCodec.verifyCommittedValidatedBatch(manifest, digests)) {
          for ((spec, doc) in entries) {
            pulledNonDeletedByCollection.getOrPut(spec.collectionName) { mutableListOf() }.add(doc)
          }
        }
      }

      for (spec in specs) {
        ensureSyncCanProceed()
        val v6RuleBlocked = spec.collectionName in blockedCollectionSet
        val remoteDocs = pulledNonDeletedByCollection[spec.collectionName].orEmpty()
        val localRows = spec.loadLocalRows(uid, localDb, now)
        if (v6RuleBlocked) {
          cloudFingerprintParts.add("${spec.collectionName}:BLOCKED")
          collectionSummaries.add(
            CollectionComparisonSummary(
              collectionName = spec.collectionName,
              localCount = localRows.size,
              cloudCount = 0,
              matchedCount = 0,
              localOnlyCount = localRows.size,
              cloudOnlyCount = 0,
              idCollisionCount = 0,
              conflictCount = 0
            )
          )
          continue
        }

        val colRemoteDigest = remoteDocs
          .sortedBy { it.docId }
          .joinToString(",") { d -> "${d.docId}=${d.data["contentHash"] ?: ""}" }
        cloudFingerprintParts.add("${spec.collectionName}:${remoteDocs.size}:${CloudSyncConflictEngine.computeSha256(colRemoteDigest).take(16)}")

        val localById = localRows.associateBy { it.localId }
        val remoteByDocId = remoteDocs.associateBy { it.docId }
        val remoteByGlobalId = remoteDocs.mapNotNull { doc ->
          val gid = (doc.data["globalSyncId"] as? String)?.takeIf { it.isNotBlank() } ?: doc.docId
          gid to doc
        }.toMap()
        val remoteByNaturalKey = remoteDocs.mapNotNull { doc ->
          val nk = spec.extractNaturalUniqueKey(doc.data)
          if (!nk.isNullOrBlank()) nk to doc else null
        }.toMap()

        var matched = 0
        var localOnly = 0
        var conflicts = 0
        var collisions = 0
        val matchedDocIds = mutableSetOf<String>()

        for (row in localRows) {
          val prev = existingStates["${spec.collectionName}:${row.localKey}"]
          val remote = prev?.globalSyncId?.takeIf { it.isNotBlank() }?.let { remoteByGlobalId[it] }
            ?: prev?.cloudDocId?.let { remoteByDocId[it] }
            ?: remoteByDocId[row.cloudDocId]
            ?: row.naturalUniqueKey?.let { remoteByNaturalKey[it] }

          if (remote == null) {
            localOnly++
          } else {
            matchedDocIds.add(remote.docId)
            val remoteHash = remote.data["contentHash"] as? String
            val decision = CloudSyncConflictEngine.classifySyncAction(
              localHash = row.contentHash,
              cloudHash = remoteHash,
              lastSyncedHash = prev?.lastSyncedHash,
              localUpdatedAtMs = row.localUpdatedAtMs,
              cloudUpdatedAtMs = spec.extractRemoteUpdatedAtMs(remote.data),
              localRevision = row.revisionVersion,
              cloudRevision = spec.extractRemoteRevision(remote.data)
            )
            if (decision == SyncComparisonDecision.CONFLICT_NEEDS_REVIEW) {
              conflicts++
            } else {
              matched++
            }
          }
        }

        var cloudOnly = 0
        for (doc in remoteDocs) {
          if (doc.docId in matchedDocIds) continue
          cloudOnly++
          val remoteLocalId = (doc.data["localId"] as? Number)?.toLong() ?: 0L
          if (spec.collectionName != "app_settings" && remoteLocalId > 0L && remoteLocalId in localById) {
            collisions++
          }
        }

        collectionSummaries.add(
          CollectionComparisonSummary(
            collectionName = spec.collectionName,
            localCount = localRows.size,
            cloudCount = remoteDocs.size,
            matchedCount = matched,
            localOnlyCount = localOnly,
            cloudOnlyCount = cloudOnly,
            idCollisionCount = collisions,
            conflictCount = conflicts
          )
        )
      }

      // Probe sync_batches (canonical manifest/receipt collection for ATOMIC_SINGLE_BATCH & VALIDATED_CHUNKS)
      try {
        syncTransport.fetchCollectionPage(
          uid = uid,
          collectionName = "sync_batches",
          afterServerUpdatedAtMs = 0L,
          startAfterDocId = null,
          pageSize = 1,
          startAfterServerUpdatedAtMs = null
        )
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        val fsEx = FirestoreErrorHandler.unwrapFirestoreException(e)
        val isPermissionDenied = fsEx?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
          e.message?.contains("PERMISSION_DENIED", ignoreCase = true) == true
        if (isPermissionDenied) {
          blockedV6Collections.add("sync_batches")
        }
      }

      val liveRulesStatus = if (blockedV6Collections.isNotEmpty()) {
        LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED
      } else {
        LiveRulesCompatibilityStatus.V6_COMPATIBLE
      }
      cloudFingerprintParts.add("rules:${liveRulesStatus.name}:${blockedV6Collections.sorted().joinToString(",")}")
      val cloudStateFingerprint = CloudSyncConflictEngine.computeSha256(cloudFingerprintParts.joinToString("|"))

      Result.success(
        SyncComparisonReport(
          ownerUid = uid,
          comparedAtEpochMs = now,
          totalLocalRecords = collectionSummaries.sumOf { it.localCount },
          totalCloudRecords = collectionSummaries.sumOf { it.cloudCount },
          matchedRecords = collectionSummaries.sumOf { it.matchedCount },
          localOnlyRecords = collectionSummaries.sumOf { it.localOnlyCount },
          cloudOnlyRecords = collectionSummaries.sumOf { it.cloudOnlyCount },
          potentialIdCollisions = collectionSummaries.sumOf { it.idCollisionCount },
          potentialConflicts = collectionSummaries.sumOf { it.conflictCount },
          collections = collectionSummaries,
          remoteWorkspaceExists = workspaceInfo.exists,
          remoteWorkspaceSchemaVersion = workspaceInfo.schemaVersion,
          liveRulesStatus = liveRulesStatus,
          blockedV6Collections = blockedV6Collections.toList(),
          cloudStateFingerprint = cloudStateFingerprint
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  /**
   * Atomically reconciles an entire financial conflict group (`txGroupId`) under explicit owner
   * direction so linked invoice/item/subledger/baseline records NEVER end up split across local
   * and cloud versions.
   */
  suspend fun resolveConflictGroup(
    txGroupId: String,
    strategy: ConflictResolutionStrategy
  ): Result<Unit> = syncMutex.withLock {
    withContext(Dispatchers.IO) {
      val uid = currentUidProvider()
      val uidActivated = isUidLiveSyncActivated(uid)
      val gateDecision = syncGate.checkSyncAllowedForUid(
        uid = uid,
        uidLiveSyncActivated = uidActivated,
        mutationGate = mutationGate,
        recoveryPending = isReconciliationRequired()
      )
      if (gateDecision is SyncGateDecision.Blocked) {
        return@withContext Result.failure(
          CloudSyncPausedException(gateDecision.reason, gateDecision.details)
        )
      }
      val resolvedUid = uid ?: return@withContext Result.failure(
        IllegalStateException("Google Sign-In required before resolving conflicts.")
      )
      guardSessionMutation(mutationGate, notifyCommit = false) {
        val onboardingDecision = verifyRuntimeActivationAuthorized(resolvedUid)
        if (onboardingDecision is OnboardingAuthorizationDecision.Blocked) {
          return@guardSessionMutation Result.failure(
            CloudSyncPausedException(
              SyncBlockReason.PREFLIGHT_REQUIRED,
              onboardingDecision.blockers.joinToString(" ")
            )
          )
        }
        activeAuthorizedTransportUids[resolvedUid] = true
        try {
          executeResolveConflictGroupInternal(resolvedUid, txGroupId, strategy)
        } finally {
          activeAuthorizedTransportUids.remove(resolvedUid)
        }
      }
    }
  }

  private suspend fun executeResolveConflictGroupInternal(
    uid: String,
    txGroupId: String,
    strategy: ConflictResolutionStrategy
  ): Result<Unit> {
    val now = System.currentTimeMillis()
    val syncDao = syncDb.syncStateDao()
    val deviceId = ensureDeviceIdAndBackfillLegacyStates(uid, now)
    val groupRows = syncDao.getConflictsByTxGroupSync(uid, txGroupId)
      .sortedBy { specOrderByName[it.entityType] ?: Int.MAX_VALUE }
    if (groupRows.isEmpty()) {
      return Result.failure(IllegalStateException("No pending conflicts found for group $txGroupId."))
    }

    // Hard stock-conflict protection: NEVER allow blind Keep Local / Use Cloud overwrite on product_batches.
    // Both sales and append-only stock movements MUST be preserved; owner must reconcile from verified movements.
    val hasStockBatchConflict = groupRows.any { it.entityType == "product_batches" }
    if (hasStockBatchConflict && (
        strategy == ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL ||
        strategy == ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD
      )
    ) {
      return Result.failure(
        IllegalStateException(
          "Stock batch conflicts cannot be resolved using Keep Local or Use Cloud overwrite. " +
            "Both original sales and stock movements must be preserved; use movement-based stock reconciliation " +
            "(after creating a legitimate corrective transaction if oversold)."
        )
      )
    }

    return try {
      when (strategy) {
        ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL -> {
          val originRemapsByDevice = syncDao.getRemappedOriginRecordsSync(uid)
            .groupBy { it.originDeviceId }
            .mapValues { (_, records) -> records.associate { "${it.entityType}:${it.originLocalId}" to it.localId } }
          var bundle = CloudRestoreApplicator.RemoteSnapshotBundle()
          val resolvedStates = mutableListOf<SyncRecordStateEntity>()
          for (row in groupRows) {
            val payload = SyncCollectionSpec.parseRemotePayloadForConflict(row.remotePayloadJson ?: "{}")
            val originDev = (payload["originDeviceId"] as? String)?.ifBlank { row.originDeviceId } ?: row.originDeviceId
            val fkRemapped = CloudRestoreApplicator.remapRemotePayloadForeignKeys(
              entityType = row.entityType,
              payload = payload,
              originRemaps = originRemapsByDevice[originDev].orEmpty()
            )
            val patched = fkRemapped.toMutableMap().apply {
              if (row.localId > 0L && containsKey("localId")) put("localId", row.localId)
            }
            bundle = CloudRestoreApplicator.parseConflictCandidateToApply(
              entityType = row.entityType,
              payload = patched,
              bundle = bundle,
              overrideLocalId = row.localId
            )
            val resolvedHash = row.remoteConflictHash ?: (payload["contentHash"] as? String) ?: row.currentLocalHash
            resolvedStates.add(
              row.copy(
                syncStatus = SyncStatus.SYNCED.name,
                lastSyncedHash = resolvedHash,
                currentLocalHash = resolvedHash,
                remoteConflictHash = null,
                remotePayloadJson = null,
                localRevision = row.remoteRevision,
                localUpdatedAtMs = row.remoteUpdatedAtMs,
                lastSyncedAtMs = now,
                lastError = null
              )
            )
          }
          CloudRestoreApplicator.applyBundleTransactionally(localDb, bundle, mutationGate)
          lastScannedRevisionByUid.remove(uid)
          syncDb.withTransaction {
            syncDao.upsertAllRecords(resolvedStates)
            for (r in resolvedStates) {
              syncDb.syncOutboxDao().updateStatusForRecordSync(uid, r.entityType, r.localKey, "COMMITTED", now, null)
            }
          }
        }

        ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD -> {
          val batchOps = mutableListOf<SyncBatchOp>()
          val resolvedStates = mutableListOf<SyncRecordStateEntity>()
          for (row in groupRows) {
            val spec = specs.firstOrNull { it.collectionName == row.entityType }
              ?: return Result.failure(IllegalArgumentException("Unknown entityType ${row.entityType}"))
            val localRow = spec.loadLocalRows(uid, localDb, now).firstOrNull { it.localKey == row.localKey }
              ?: return Result.failure(IllegalStateException("Local record ${row.displayLabel} no longer exists."))
            val remoteSnap = syncTransport.getDocument(uid, spec.collectionName, row.cloudDocId)
            if (remoteSnap == null) {
              val createMap = FirestoreSyncMappers.attachCreateTimestamps(
                FirestoreSyncMappers.attachSyncIdentity(
                  localRow.fields.toMutableMap(),
                  row.globalSyncId.ifBlank { row.cloudDocId },
                  row.originDeviceId.ifBlank { deviceId },
                  txGroupId
                ),
                hasUpdatedAt = true
              )
              batchOps.add(SyncBatchOp.SetDoc(spec.collectionName, row.cloudDocId, createMap))
              resolvedStates.add(
                row.copy(
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = localRow.contentHash,
                  currentLocalHash = localRow.contentHash,
                  remoteConflictHash = null,
                  remotePayloadJson = null,
                  remoteRevision = localRow.revisionVersion,
                  remoteUpdatedAtMs = localRow.localUpdatedAtMs,
                  lastSyncedAtMs = now,
                  lastError = null
                )
              )
            } else {
              if (spec.appendOnly) {
                return Result.failure(
                  IllegalStateException("Immutable financial/audit record (${row.displayLabel}) cannot overwrite cloud history. Use 'Use Cloud' for this group.")
                )
              }
              val adjustedFields = localRow.fields.toMutableMap()
              if (adjustedFields.containsKey("localUpdatedAtMs")) {
                adjustedFields["localUpdatedAtMs"] = maxOf(
                  (adjustedFields["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L,
                  row.remoteUpdatedAtMs + 1L
                )
              }
              if (adjustedFields.containsKey("revisionVersion")) {
                adjustedFields["revisionVersion"] = maxOf(
                  (adjustedFields["revisionVersion"] as? Number)?.toInt() ?: 1,
                  row.remoteRevision
                )
              }
              val (rehashedFields, rehash) = FirestoreSyncMappers.businessFieldsWithHash(adjustedFields)
              if (!spec.canUpdateRemote(rehashedFields, remoteSnap.data)) {
                return Result.failure(
                  IllegalStateException("Cloud record (${row.displayLabel}) reached a locked financial state and cannot be overwritten.")
                )
              }
              val updateMap = FirestoreSyncMappers.attachUpdateTimestamp(rehashedFields, spec.immutableUpdateKeys)
              batchOps.add(SyncBatchOp.UpdateDoc(spec.collectionName, row.cloudDocId, updateMap))
              resolvedStates.add(
                row.copy(
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = rehash,
                  currentLocalHash = rehash,
                  remoteConflictHash = null,
                  remotePayloadJson = null,
                  remoteRevision = localRow.revisionVersion,
                  remoteUpdatedAtMs = localRow.localUpdatedAtMs,
                  lastSyncedAtMs = now,
                  lastError = null
                )
              )
            }
          }
          val batchId = SyncIdentityGenerator.newBatchId(deviceId)
          syncTransport.commitAtomicBatch(
            uid = uid,
            batchId = batchId,
            txGroupId = txGroupId,
            originDeviceId = deviceId,
            ops = batchOps,
            committedAtEpochMs = now
          )
          syncDb.withTransaction {
            syncDao.upsertAllRecords(resolvedStates)
            for (r in resolvedStates) {
              syncDb.syncOutboxDao().updateStatusForRecordSync(uid, r.entityType, r.localKey, "COMMITTED", now, null)
            }
          }
        }

        ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS -> {
          val batchRows = groupRows.filter { it.entityType == "product_batches" }
          if (batchRows.isEmpty()) {
            return Result.failure(IllegalArgumentException("Stock movement reconciliation applies only to product batch conflicts."))
          }
          for (row in batchRows) {
            val res = reconcileSingleStockBatchConflict(uid, deviceId, row, now)
            if (res.isFailure) return res
          }
        }
      }
      recomputeWorkspaceMeta(uid, lastSyncedAtMs = now, lastError = null)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  suspend fun resolveConflict(
    candidate: ConflictCandidate,
    strategy: ConflictResolutionStrategy
  ): Result<Unit> = syncMutex.withLock {
    withContext(Dispatchers.IO) {
      val uid = currentUidProvider()
      val uidActivated = isUidLiveSyncActivated(uid)
      val gateDecision = syncGate.checkSyncAllowedForUid(
        uid = uid,
        uidLiveSyncActivated = uidActivated,
        mutationGate = mutationGate,
        recoveryPending = isReconciliationRequired()
      )
      if (gateDecision is SyncGateDecision.Blocked) {
        return@withContext Result.failure(
          CloudSyncPausedException(gateDecision.reason, gateDecision.details)
        )
      }
      val resolvedUid = uid ?: return@withContext Result.failure(
        IllegalStateException("Google Sign-In required before resolving conflicts.")
      )
      guardSessionMutation(mutationGate, notifyCommit = false) {
        val onboardingDecision = verifyRuntimeActivationAuthorized(resolvedUid)
        if (onboardingDecision is OnboardingAuthorizationDecision.Blocked) {
          return@guardSessionMutation Result.failure(
            CloudSyncPausedException(
              SyncBlockReason.PREFLIGHT_REQUIRED,
              onboardingDecision.blockers.joinToString(" ")
            )
          )
        }
        activeAuthorizedTransportUids[resolvedUid] = true
        try {
          executeResolveConflictInternal(resolvedUid, candidate, strategy)
        } finally {
          activeAuthorizedTransportUids.remove(resolvedUid)
        }
      }
    }
  }

  private suspend fun executeResolveConflictInternal(
    uid: String,
    candidate: ConflictCandidate,
    strategy: ConflictResolutionStrategy
  ): Result<Unit> {
    val now = System.currentTimeMillis()
    val syncDao = syncDb.syncStateDao()
    val deviceId = ensureDeviceIdAndBackfillLegacyStates(uid, now)
    val spec = specs.firstOrNull { it.collectionName == candidate.entityType }
      ?: return Result.failure(IllegalArgumentException("Unknown entityType ${candidate.entityType}"))

    // Hard stock-conflict protection: block blind Keep Local / Use Cloud overwrite on product_batches!
    if (spec.collectionName == "product_batches" && (
        strategy == ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL ||
        strategy == ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD
      )
    ) {
      return Result.failure(
        IllegalStateException(
          "Stock batch conflicts cannot be resolved using Keep Local or Use Cloud overwrite. " +
            "Both original sales and stock movements must be preserved; use movement-based stock reconciliation " +
            "(after creating a legitimate corrective transaction if oversold)."
        )
      )
    }

    val localKey = if (spec.collectionName == "app_settings") {
      SyncCollectionSpec.parseRemotePayloadForConflict(candidate.cloudPayloadJson)["settingKey"] as? String
        ?: candidate.cloudDocId
    } else {
      candidate.localId.toString()
    }
    val prevState = syncDao.getRecordSync(uid, spec.collectionName, localKey)

    return try {
      when (strategy) {
        ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL -> {
          val payload = SyncCollectionSpec.parseRemotePayloadForConflict(candidate.cloudPayloadJson)
          val originDev = (payload["originDeviceId"] as? String)?.ifBlank { prevState?.originDeviceId ?: "" }
            ?: (prevState?.originDeviceId ?: "")
          val originRemaps = if (originDev.isNotBlank()) {
            syncDao.getRemappedOriginRecordsSync(uid)
              .filter { it.originDeviceId == originDev }
              .associate { "${it.entityType}:${it.originLocalId}" to it.localId }
          } else {
            emptyMap()
          }
          val fkRemapped = CloudRestoreApplicator.remapRemotePayloadForeignKeys(
            entityType = spec.collectionName,
            payload = payload,
            originRemaps = originRemaps
          )
          val patched = fkRemapped.toMutableMap().apply {
            if (candidate.localId > 0L && containsKey("localId")) put("localId", candidate.localId)
          }
          val bundle = CloudRestoreApplicator.parseConflictCandidateToApply(
            entityType = spec.collectionName,
            payload = patched,
            bundle = CloudRestoreApplicator.RemoteSnapshotBundle(),
            overrideLocalId = candidate.localId
          )
          CloudRestoreApplicator.applyBundleTransactionally(localDb, bundle, mutationGate)
          lastScannedRevisionByUid.remove(uid)
          syncDb.withTransaction {
            syncDao.upsertRecord(
              SyncRecordStateEntity(
                ownerUid = uid,
                entityType = spec.collectionName,
                localKey = localKey,
                localId = candidate.localId,
                cloudDocId = candidate.cloudDocId,
                displayLabel = candidate.displayLabel,
                syncStatus = SyncStatus.SYNCED.name,
                lastSyncedHash = candidate.cloudContentHash,
                currentLocalHash = candidate.cloudContentHash,
                localRevision = candidate.cloudRevision,
                remoteRevision = candidate.cloudRevision,
                localUpdatedAtMs = candidate.cloudUpdatedAtMs,
                remoteUpdatedAtMs = candidate.cloudUpdatedAtMs,
                lastSyncedAtMs = now,
                globalSyncId = prevState?.globalSyncId?.ifBlank { candidate.cloudDocId } ?: candidate.cloudDocId,
                originDeviceId = prevState?.originDeviceId?.ifBlank { deviceId } ?: deviceId,
                originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: candidate.localId,
                txGroupId = candidate.txGroupId.ifBlank { prevState?.txGroupId ?: "" }
              )
            )
            syncDb.syncOutboxDao().updateStatusForRecordSync(uid, spec.collectionName, localKey, "COMMITTED", now, null)
          }
        }

        ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD -> {
          val row = spec.loadLocalRows(uid, localDb, now).firstOrNull { it.localKey == localKey || it.cloudDocId == candidate.cloudDocId }
            ?: return Result.failure(IllegalStateException("Local record no longer exists."))
          val remoteSnap = syncTransport.getDocument(uid, spec.collectionName, candidate.cloudDocId)
          val batchId = SyncIdentityGenerator.newBatchId(deviceId)
          if (remoteSnap == null) {
            val createMap = FirestoreSyncMappers.attachCreateTimestamps(
              FirestoreSyncMappers.attachSyncIdentity(
                row.fields.toMutableMap(),
                prevState?.globalSyncId?.ifBlank { candidate.cloudDocId } ?: candidate.cloudDocId,
                prevState?.originDeviceId?.ifBlank { deviceId } ?: deviceId,
                row.txGroupId
              ),
              hasUpdatedAt = true
            )
            syncTransport.commitAtomicBatch(
              uid = uid,
              batchId = batchId,
              txGroupId = row.txGroupId,
              originDeviceId = deviceId,
              ops = listOf(SyncBatchOp.SetDoc(spec.collectionName, candidate.cloudDocId, createMap)),
              committedAtEpochMs = now
            )
            syncDb.withTransaction {
              syncDao.upsertRecord(
                SyncRecordStateEntity(
                  ownerUid = uid,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  localId = row.localId,
                  cloudDocId = candidate.cloudDocId,
                  displayLabel = row.displayLabel,
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = row.contentHash,
                  currentLocalHash = row.contentHash,
                  localRevision = row.revisionVersion,
                  remoteRevision = row.revisionVersion,
                  localUpdatedAtMs = row.localUpdatedAtMs,
                  remoteUpdatedAtMs = row.localUpdatedAtMs,
                  lastSyncedAtMs = now,
                  globalSyncId = prevState?.globalSyncId?.ifBlank { candidate.cloudDocId } ?: candidate.cloudDocId,
                  originDeviceId = prevState?.originDeviceId?.ifBlank { deviceId } ?: deviceId,
                  originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                  txGroupId = row.txGroupId
                )
              )
              syncDb.syncOutboxDao().updateStatusForRecordSync(uid, spec.collectionName, row.localKey, "COMMITTED", now, null)
            }
          } else {
            if (spec.appendOnly) {
              return Result.failure(
                IllegalStateException("Immutable financial/audit records cannot overwrite cloud history. Choose Apply Cloud instead.")
              )
            }
            val adjustedFields = row.fields.toMutableMap()
            if (adjustedFields.containsKey("localUpdatedAtMs")) {
              adjustedFields["localUpdatedAtMs"] = maxOf(
                (adjustedFields["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L,
                candidate.cloudUpdatedAtMs + 1L
              )
            }
            if (adjustedFields.containsKey("revisionVersion")) {
              adjustedFields["revisionVersion"] = maxOf(
                (adjustedFields["revisionVersion"] as? Number)?.toInt() ?: 1,
                candidate.cloudRevision
              )
            }
            val (rehashedFields, rehash) = FirestoreSyncMappers.businessFieldsWithHash(adjustedFields)
            if (!spec.canUpdateRemote(rehashedFields, remoteSnap.data)) {
              return Result.failure(
                IllegalStateException("Cloud record reached a locked financial state and cannot be overwritten.")
              )
            }
            val updateMap = FirestoreSyncMappers.attachUpdateTimestamp(rehashedFields, spec.immutableUpdateKeys)
            syncTransport.commitAtomicBatch(
              uid = uid,
              batchId = batchId,
              txGroupId = row.txGroupId,
              originDeviceId = deviceId,
              ops = listOf(SyncBatchOp.UpdateDoc(spec.collectionName, candidate.cloudDocId, updateMap)),
              committedAtEpochMs = now
            )
            syncDb.withTransaction {
              syncDao.upsertRecord(
                SyncRecordStateEntity(
                  ownerUid = uid,
                  entityType = spec.collectionName,
                  localKey = row.localKey,
                  localId = row.localId,
                  cloudDocId = candidate.cloudDocId,
                  displayLabel = row.displayLabel,
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = rehash,
                  currentLocalHash = rehash,
                  localRevision = row.revisionVersion,
                  remoteRevision = row.revisionVersion,
                  localUpdatedAtMs = row.localUpdatedAtMs,
                  remoteUpdatedAtMs = row.localUpdatedAtMs,
                  lastSyncedAtMs = now,
                  globalSyncId = prevState?.globalSyncId?.ifBlank { candidate.cloudDocId } ?: candidate.cloudDocId,
                  originDeviceId = prevState?.originDeviceId?.ifBlank { deviceId } ?: deviceId,
                  originLocalId = prevState?.originLocalId?.takeIf { it > 0L } ?: row.localId,
                  txGroupId = row.txGroupId
                )
              )
              syncDb.syncOutboxDao().updateStatusForRecordSync(uid, spec.collectionName, row.localKey, "COMMITTED", now, null)
            }
          }
        }

        ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS -> {
          if (spec.collectionName != "product_batches") {
            return Result.failure(IllegalArgumentException("Stock movement reconciliation applies only to product_batches conflicts."))
          }
          val rowState = prevState
            ?: return Result.failure(IllegalStateException("No pending conflict state found for ${candidate.displayLabel}."))
          val res = reconcileSingleStockBatchConflict(uid, deviceId, rowState, now)
          if (res.isFailure) return res
        }
      }
      recomputeWorkspaceMeta(uid, lastSyncedAtMs = now, lastError = null)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.UPDATE, "users/$uid/${spec.collectionName}/${candidate.cloudDocId}")
      Result.failure(e)
    }
  }

  /**
   * Reconciles a multi-device stock batch conflict mathematically from combined append-only
   * `stock_movements` (excluding `PURCHASE_RECEIPT`, already counted in `initialQuantityPieces`).
   * Rejects oversold negative stock (`derivedQty < 0`) so negative stock can never be committed.
   */
  private suspend fun reconcileSingleStockBatchConflict(
    uid: String,
    deviceId: String,
    rowState: SyncRecordStateEntity,
    now: Long
  ): Result<Unit> {
    val spec = specs.firstOrNull { it.collectionName == "product_batches" }
      ?: return Result.failure(IllegalStateException("product_batches spec missing."))
    val remoteMap = runCatching {
      SyncCollectionSpec.parseRemotePayloadForConflict(rowState.remotePayloadJson ?: "{}")
    }.getOrDefault(emptyMap())
    val allMovements = localDb.stockMovementDao().getAllSync()
    val preview = computeStockConflictReconciliationPreview(
      batchId = rowState.localId,
      remoteMap = remoteMap,
      allMovements = allMovements
    ) ?: return Result.failure(IllegalStateException("Local stock batch #${rowState.localId} not found."))

    if (preview.isOversold) {
      return Result.failure(
        IllegalStateException(
          "Oversold stock conflict detected (${preview.movementDerivedQtyPieces} pcs). " +
            "Cannot commit negative stock; review and adjust conflicting sales invoices first."
        )
      )
    }

    val currentBatch = localDb.productBatchDao().getById(rowState.localId)
      ?: return Result.failure(IllegalStateException("Local stock batch #${rowState.localId} not found."))
    val reconciledBatch = currentBatch.copy(
      currentQuantityPieces = preview.movementDerivedQtyPieces,
      remainingTotalCostPaise = preview.movementDerivedRemainingCostPaise
    )
    localDb.withTransaction {
      localDb.productBatchDao().update(reconciledBatch)
    }

    val effectiveUpdatedAtMs = maxOf(now, rowState.remoteUpdatedAtMs + 1L)
    val (rehashedFields, rehash) = FirestoreSyncMappers.toBatchFields(
      uid = uid,
      b = reconciledBatch,
      updatedAtMs = effectiveUpdatedAtMs
    )
    val remoteSnap = syncTransport.getDocument(uid, spec.collectionName, rowState.cloudDocId)
    val batchId = SyncIdentityGenerator.newBatchId(deviceId)
    val op: SyncBatchOp = if (remoteSnap == null) {
      val createMap = FirestoreSyncMappers.attachCreateTimestamps(
        FirestoreSyncMappers.attachSyncIdentity(
          rehashedFields.toMutableMap(),
          rowState.globalSyncId.ifBlank { rowState.cloudDocId },
          rowState.originDeviceId.ifBlank { deviceId },
          rowState.txGroupId
        ),
        hasUpdatedAt = true
      )
      SyncBatchOp.SetDoc(spec.collectionName, rowState.cloudDocId, createMap)
    } else {
      val updateMap = FirestoreSyncMappers.attachUpdateTimestamp(rehashedFields, spec.immutableUpdateKeys)
      SyncBatchOp.UpdateDoc(spec.collectionName, rowState.cloudDocId, updateMap)
    }

    syncTransport.commitAtomicBatch(
      uid = uid,
      batchId = batchId,
      txGroupId = rowState.txGroupId.ifBlank { "batch_reconcile_${rowState.localId}" },
      originDeviceId = deviceId,
      ops = listOf(op),
      committedAtEpochMs = now
    )

    syncDb.withTransaction {
      syncDb.syncStateDao().upsertRecord(
        rowState.copy(
          syncStatus = SyncStatus.SYNCED.name,
          lastSyncedHash = rehash,
          currentLocalHash = rehash,
          remoteConflictHash = null,
          remotePayloadJson = null,
          localUpdatedAtMs = maxOf(now, rowState.remoteUpdatedAtMs + 1L),
          remoteUpdatedAtMs = maxOf(now, rowState.remoteUpdatedAtMs + 1L),
          lastSyncedAtMs = now,
          lastError = null
        )
      )
      syncDb.syncOutboxDao().updateStatusForRecordSync(uid, spec.collectionName, rowState.localKey, "COMMITTED", now, null)
    }
    return Result.success(Unit)
  }

  private suspend fun recomputeWorkspaceMeta(
    uid: String,
    lastSyncedAtMs: Long?,
    lastError: String?,
    lastSyncBatchId: String? = null
  ): SyncWorkspaceMetaEntity {
    val dao = syncDb.syncStateDao()
    val prev = dao.getWorkspaceMetaSync(uid)
    val meta = SyncWorkspaceMetaEntity(
      ownerUid = uid,
      lastSuccessfulSyncAtMs = lastSyncedAtMs ?: prev?.lastSuccessfulSyncAtMs,
      lastPullAtMs = lastSyncedAtMs ?: prev?.lastPullAtMs,
      lastErrorMessage = lastError,
      pendingCount = dao.countByStatusSync(uid, SyncStatus.PENDING_UPLOAD.name),
      syncedCount = dao.countByStatusSync(uid, SyncStatus.SYNCED.name),
      conflictCount = dao.countByStatusSync(uid, SyncStatus.CONFLICT.name),
      failedCount = dao.countByStatusSync(uid, SyncStatus.FAILED.name),
      deviceId = prev?.deviceId ?: "",
      lastSyncBatchId = lastSyncBatchId ?: prev?.lastSyncBatchId,
      preFlightBackupSha256 = prev?.preFlightBackupSha256,
      preFlightBackupVerifiedAtMs = prev?.preFlightBackupVerifiedAtMs,
      preFlightBackupFilePath = prev?.preFlightBackupFilePath,
      preFlightComparisonSummaryJson = prev?.preFlightComparisonSummaryJson,
      preFlightLiveRulesStatus = prev?.preFlightLiveRulesStatus,
      ownerActivationApprovedAtMs = prev?.ownerActivationApprovedAtMs,
      preFlightLocalDbRevision = prev?.preFlightLocalDbRevision,
      preFlightComparisonLocalDbRevision = prev?.preFlightComparisonLocalDbRevision,
      preFlightComparisonCloudFingerprint = prev?.preFlightComparisonCloudFingerprint,
      preFlightApprovedLocalDbRevision = prev?.preFlightApprovedLocalDbRevision,
      preFlightApprovedCloudFingerprint = prev?.preFlightApprovedCloudFingerprint,
      preFlightBackupExportedAtMs = prev?.preFlightBackupExportedAtMs,
      initialSyncAuthorizedAtMs = prev?.initialSyncAuthorizedAtMs,
      initialSyncAuthorizedUid = prev?.initialSyncAuthorizedUid,
      initialSyncAuthorizedBackupSha256 = prev?.initialSyncAuthorizedBackupSha256,
      initialSyncAuthorizedDeviceId = prev?.initialSyncAuthorizedDeviceId,
      liveSyncActivatedAtMs = prev?.liveSyncActivatedAtMs,
      liveSyncActivatedUid = prev?.liveSyncActivatedUid,
      liveSyncActivatedBackupSha256 = prev?.liveSyncActivatedBackupSha256,
      autoSyncDailyEnabled = prev?.autoSyncDailyEnabled ?: false,
      syncNetworkPreference = prev?.syncNetworkPreference ?: SyncNetworkPreference.WIFI_ONLY.name
    )
    dao.upsertWorkspaceMeta(meta)
    return meta
  }

  companion object {
    /**
     * Phase 1 Data Safety Mode:
     * Uses MemoryCacheSettings (disabling Firestore's automatic on-disk persistent mutation replay
     * queue across process restarts) so pending SDK mutations can NEVER replay before startup crash
     * recovery, UID verification, and CloudSyncSafetyGate checks complete.
     * Local offline durability is provided strictly by the per-UID Room databases (business + sync).
     */
    fun createConfiguredFirestore(context: Context): FirebaseFirestore {
      val databaseId = context.getString(R.string.firestore_database_id)
      val instance = FirebaseFirestore.getInstance(databaseId)
      runCatching {
        instance.firestoreSettings = firestoreSettings {
          setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
        }
      }
      DefaultFirestoreLifecycleGateway.markFirestoreInstanceCreated()
      return instance
    }
  }
}
