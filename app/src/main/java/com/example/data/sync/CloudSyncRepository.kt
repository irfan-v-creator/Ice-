package com.example.data.sync

import android.content.Context
import com.example.R
import com.example.data.local.IceTrackDatabase
import com.example.data.remote.FirestoreErrorHandler
import com.example.data.remote.FirestoreSyncMappers
import com.example.data.remote.OperationType
import com.example.domain.engine.CloudSyncConflictEngine
import com.example.domain.engine.ConflictCandidate
import com.example.domain.engine.ConflictResolutionStrategy
import com.example.domain.engine.SyncComparisonDecision
import com.example.domain.engine.SyncStatus
import com.example.session.DefaultFirestoreLifecycleGateway
import com.example.session.SessionMutationGate
import com.example.session.guardSessionMutation
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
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
  val collections: List<CollectionComparisonSummary>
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
      "collectionCount" to collections.size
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
  private val currentUidProvider: () -> String? = { auth.currentUser?.uid }
) {
  private val syncMutex = Mutex()
  private val specs = SyncCollectionSpec.buildAllSpecs()
  private val specOrderByName = specs.mapIndexed { idx, s -> s.collectionName to idx }.toMap()
  private val activeListeners = mutableListOf<ListenerRegistration>()
  private val signOutAborted = AtomicBoolean(false)
  private val activeSyncJob = AtomicReference<Job?>(null)

  private val firestore: FirebaseFirestore by lazy { firestoreProvider() }
  private val syncTransport: CloudSyncTransport by lazy {
    transport ?: FirebaseFirestoreSyncTransport(firestoreProvider)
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
            fieldDiffs = diffs
          )
        }
      }
    }

  /**
   * User-scoped realtime workspace observer so changes pushed from another signed-in device
   * surface immediately in UI state when Cloud Sync is enabled.
   * During Phase 1 pause / recovery / frozen state, completes cleanly without initializing Firestore.
   */
  fun observeRemoteWorkspaceVersion(uid: String): Flow<Long?> = callbackFlow {
    val activeUid = currentUidProvider()
    val decision = syncGate.checkSyncAllowed(
      uid = activeUid,
      mutationGate = mutationGate,
      recoveryPending = isReconciliationRequired()
    )
    if (uid.isBlank() || activeUid != uid || decision is SyncGateDecision.Blocked) {
      trySend(null)
      awaitClose { }
      return@callbackFlow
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

  /**
   * Ensures this workspace has a stable persistent `deviceId` and backfills any V1->V2 migrated
   * `sync_record_states` rows that lack a `globalSyncId` WITHOUT losing pending upload states or
   * altering already-synced cloud document IDs.
   */
  suspend fun ensureDeviceIdAndBackfillLegacyStates(uid: String, now: Long = System.currentTimeMillis()): String {
    val dao = syncDb.syncStateDao()
    val prevMeta = dao.getWorkspaceMetaSync(uid)
    val deviceId = prevMeta?.deviceId?.takeIf { it.isNotBlank() } ?: SyncIdentityGenerator.newDeviceId()
    if (prevMeta == null || prevMeta.deviceId.isBlank()) {
      dao.upsertWorkspaceMeta(
        (prevMeta ?: SyncWorkspaceMetaEntity(ownerUid = uid)).copy(deviceId = deviceId)
      )
    }

    val existingRows = dao.getAllForUserSync(uid)
    val backfilled = mutableListOf<SyncRecordStateEntity>()
    for (row in existingRows) {
      if (row.globalSyncId.isBlank()) {
        val isSingletonKey = row.entityType == "app_settings"
        val assignedGlobalId = when {
          isSingletonKey -> row.cloudDocId.ifBlank { SyncIdentityGenerator.sanitizeDocId(row.localKey) }
          row.lastSyncedHash != null && row.cloudDocId.isNotBlank() -> row.cloudDocId
          else -> SyncIdentityGenerator.newGlobalSyncId(deviceId, row.entityType)
        }
        val effectiveCloudDocId = if (row.lastSyncedHash != null && row.cloudDocId.isNotBlank()) {
          row.cloudDocId
        } else {
          assignedGlobalId
        }
        backfilled.add(
          row.copy(
            globalSyncId = assignedGlobalId,
            cloudDocId = effectiveCloudDocId,
            originDeviceId = row.originDeviceId.ifBlank { deviceId }
          )
        )
      }
    }
    if (backfilled.isNotEmpty()) {
      dao.upsertAllRecords(backfilled)
    }
    return deviceId
  }

  suspend fun refreshLocalPendingQueueSummary(): SyncWorkspaceMetaEntity? = withContext(Dispatchers.IO) {
    guardSessionMutation(mutationGate, notifyCommit = false) {
      val uid = currentUidProvider() ?: return@guardSessionMutation null
      val now = System.currentTimeMillis()
      val deviceId = ensureDeviceIdAndBackfillLegacyStates(uid, now)
      stageLocalChangesAndDeletions(uid, deviceId, now)
      recomputeWorkspaceMeta(uid, lastSyncedAtMs = null, lastError = null)
    }
  }

  private suspend fun stageLocalChangesAndDeletions(
    uid: String,
    deviceId: String,
    now: Long
  ) {
    val dao = syncDb.syncStateDao()
    val outboxDao = syncDb.syncOutboxDao()
    val existing = dao.getAllForUserSync(uid).associateBy { "${it.entityType}:${it.localKey}" }
    val stateUpdates = mutableListOf<SyncRecordStateEntity>()
    val outboxUpserts = mutableListOf<SyncOutboxEntryEntity>()

    for (spec in specs) {
      ensureSyncCanProceed()
      val localRows = spec.loadLocalRows(uid, localDb, now)
      val seenLocalKeys = HashSet<String>(localRows.size)

      for (row in localRows) {
        seenLocalKeys.add(row.localKey)
        val stateKey = "${spec.collectionName}:${row.localKey}"
        val prev = existing[stateKey]
        val globalId = resolveGlobalSyncId(spec, row, prev, deviceId)
        val cloudDocId = resolveCloudDocId(spec, prev, globalId, row.cloudDocId)
        val originDev = prev?.originDeviceId?.ifBlank { deviceId } ?: deviceId

        val isDirty = prev == null || prev.lastSyncedHash != row.contentHash || prev.isDeleted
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
                txGroupId = row.txGroupId,
                isDeleted = false,
                deletedAtMs = null,
                lastServerUpdatedAtMs = prev?.lastServerUpdatedAtMs ?: 0L
              )
            )
            val existingOutbox = outboxDao.getActiveEntryForRecordSync(uid, spec.collectionName, row.localKey)
            if (existingOutbox == null || existingOutbox.payloadHash != row.contentHash || existingOutbox.operationType != "UPSERT") {
              outboxUpserts.add(
                SyncOutboxEntryEntity(
                  outboxId = existingOutbox?.outboxId ?: 0L,
                  ownerUid = uid,
                  txGroupId = row.txGroupId,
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
        } else if (prev != null && (prev.globalSyncId.isBlank() || prev.txGroupId.isBlank())) {
          stateUpdates.add(
            prev.copy(
              globalSyncId = globalId,
              cloudDocId = cloudDocId,
              originDeviceId = originDev,
              txGroupId = row.txGroupId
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
          val delTxGroup = prev.txGroupId.ifBlank { "del_${spec.collectionName}_${prev.localKey}" }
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
          if (existingOutbox == null || existingOutbox.operationType != "DELETE") {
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

    if (stateUpdates.isNotEmpty()) dao.upsertAllRecords(stateUpdates)
    if (outboxUpserts.isNotEmpty()) outboxDao.upsertAll(outboxUpserts)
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

  suspend fun syncNow(forceRetryFailed: Boolean = true): Result<SyncSummary> = syncMutex.withLock {
    withContext(Dispatchers.IO) {
      val uid = currentUidProvider()
      val gateDecision = syncGate.checkSyncAllowed(
        uid = uid,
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

      guardSessionMutation(mutationGate, notifyCommit = false) {
        val currentJob = currentCoroutineContext().job
        activeSyncJob.set(currentJob)
        try {
          executeSyncNowInternal(resolvedUid, forceRetryFailed)
        } finally {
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
    val isDeleted: Boolean
  )

  private suspend fun executeSyncNowInternal(
    uid: String,
    forceRetryFailed: Boolean
  ): Result<SyncSummary> {
    val now = System.currentTimeMillis()
    val syncDao = syncDb.syncStateDao()
    val outboxDao = syncDb.syncOutboxDao()
    val cursorDao = syncDb.syncCollectionCursorDao()

    return try {
      ensureSyncCanProceed()
      val deviceId = ensureDeviceIdAndBackfillLegacyStates(uid, now)

      // 0. Recover any crash-interrupted IN_FLIGHT outbox entries & stage local changes/deletions
      outboxDao.recoverStuckInFlightSync(uid, now)
      stageLocalChangesAndDeletions(uid, deviceId, now)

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

      var uploadedCount = 0
      var deletedCount = 0
      var conflictCount = 0
      var skippedRetry = 0
      var committedBatchCount = 0
      var lastCommittedBatchId: String? = null

      var pulledBundle = CloudRestoreApplicator.RemoteSnapshotBundle()
      val collidingKeys = mutableSetOf<String>()
      val pendingPulledMetas = mutableListOf<PendingPulledRecordMeta>()
      val immediateStateUpserts = mutableListOf<SyncRecordStateEntity>()
      val pendingPushItems = mutableListOf<PendingBatchPushItem>()
      val pendingCursorUpdates = mutableListOf<SyncCollectionCursorEntity>()

      for (spec in specs) {
        ensureSyncCanProceed()

        // 1. Paginated incremental pull for this collection
        val prevCursor = cursorDao.getCursorSync(uid, spec.collectionName)
        val afterServerMs = prevCursor?.lastServerUpdatedAtMs ?: 0L
        var startAfterDocId: String? = null
        var maxServerMsSeen = afterServerMs
        var lastDocIdSeen = prevCursor?.lastDocId ?: ""
        val pulledDocs = mutableListOf<RemoteDocSnapshot>()
        var safetyPageCounter = 0

        do {
          ensureSyncCanProceed()
          val page = syncTransport.fetchCollectionPage(
            uid = uid,
            collectionName = spec.collectionName,
            afterServerUpdatedAtMs = afterServerMs,
            startAfterDocId = startAfterDocId,
            pageSize = pullPageSize
          )
          pulledDocs.addAll(page.docs)
          if (page.maxServerUpdatedAtMs > maxServerMsSeen) {
            maxServerMsSeen = page.maxServerUpdatedAtMs
          }
          if (!page.nextCursorDocId.isNullOrBlank()) {
            lastDocIdSeen = page.nextCursorDocId
          } else if (page.docs.isNotEmpty()) {
            lastDocIdSeen = page.docs.last().docId
          }
          startAfterDocId = page.nextCursorDocId
          safetyPageCounter++
        } while (page.hasMore && !startAfterDocId.isNullOrBlank() && safetyPageCounter < 10_000)

        if (pulledDocs.isNotEmpty() || prevCursor == null) {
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

        val remoteByDocId = pulledDocs.associateBy { it.docId }
        val remoteByGlobalId = pulledDocs.mapNotNull { doc ->
          val gid = (doc.data["globalSyncId"] as? String)?.takeIf { it.isNotBlank() } ?: doc.docId
          gid to doc
        }.toMap()
        val remoteByNaturalKey = pulledDocs.mapNotNull { doc ->
          val nk = spec.extractNaturalUniqueKey(doc.data)
          if (!nk.isNullOrBlank()) nk to doc else null
        }.toMap()

        val localRows = spec.loadLocalRows(uid, localDb, now)
        val localByLocalId = localRows.associateBy { it.localId }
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

          // Locate remote document by globalSyncId, cloudDocId, or naturalUniqueKey (duplicate prevention!)
          var remoteSnap: RemoteDocSnapshot? =
            remoteByGlobalId[globalId]
              ?: remoteByDocId[cloudDocId]
              ?: row.naturalUniqueKey?.let { remoteByNaturalKey[it] }

          val isLocalDirty = prevState == null || prevState.lastSyncedHash != row.contentHash || prevState.syncStatus != SyncStatus.SYNCED.name

          // Under incremental cursors, if local has a pending change and the remote doc wasn't in the delta page,
          // fetch the exact target cloud doc before writing so we NEVER silently overwrite a diverged cloud state!
          if (remoteSnap == null && isLocalDirty && prevState?.lastSyncedHash != null) {
            remoteSnap = syncTransport.getDocument(uid, spec.collectionName, cloudDocId)
          }

          if (remoteSnap != null) {
            matchedRemoteDocIds.add(remoteSnap.docId)
          }

          val remoteData = remoteSnap?.data
          val remoteDeleted = (remoteData?.get("deleted") as? Boolean) == true
          val remoteHash = remoteData?.get("contentHash") as? String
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
                  txGroupId = row.txGroupId,
                  lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                )
              )
            } else {
              pulledBundle = CloudRestoreApplicator.parseConflictCandidateToApply(
                entityType = spec.collectionName,
                payload = remoteData!!,
                bundle = pulledBundle,
                overrideLocalId = row.localId
              )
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
                  txGroupId = row.txGroupId,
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
                  txGroupId = row.txGroupId,
                  lastServerUpdatedAtMs = remoteSnap?.serverUpdatedAtMs ?: (prevState?.lastServerUpdatedAtMs ?: 0L)
                )
              )
              if (outboxEntry != null) {
                outboxDao.updateBatchStatus(listOf(outboxEntry.outboxId), "COMMITTED", now, null, 0, 0L)
              }
            }

            SyncComparisonDecision.PULL_TO_LOCAL -> {
              if (remoteData != null && remoteHash != null) {
                // Ensure the pulled update targets THIS local record's localId even if previously remapped
                val patchedRemoteData = remoteData.toMutableMap().apply {
                  if (row.localId > 0L && containsKey("localId")) {
                    put("localId", row.localId)
                  }
                }
                pulledBundle = CloudRestoreApplicator.parseConflictCandidateToApply(
                  entityType = spec.collectionName,
                  payload = patchedRemoteData,
                  bundle = pulledBundle,
                  overrideLocalId = row.localId
                )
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
                    txGroupId = row.txGroupId,
                    lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                  )
                )
              }
            }

            SyncComparisonDecision.CONFLICT_NEEDS_REVIEW -> {
              conflictCount++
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
                  txGroupId = row.txGroupId,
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
                  txGroupId = row.txGroupId
                )
                // Always attach updatedAt (permitted by V6 rules even on append-only creates) so incremental cursors catch every doc!
                val createPayload = FirestoreSyncMappers.attachCreateTimestamps(
                  payload,
                  hasUpdatedAt = true
                )
                pendingPushItems.add(
                  PendingBatchPushItem(
                    spec = spec,
                    txGroupId = row.txGroupId.ifBlank { "${spec.collectionName}:${row.localKey}" },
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
                      txGroupId = row.txGroupId,
                      lastServerUpdatedAtMs = now
                    ),
                    prevState = prevState,
                    outboxId = outboxEntry?.outboxId,
                    isDelete = false
                  )
                )
              } else if (spec.appendOnly || remoteData == null || !spec.canUpdateRemote(row.fields, remoteData)) {
                conflictCount++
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
                    txGroupId = row.txGroupId,
                    lastServerUpdatedAtMs = remoteSnap.serverUpdatedAtMs
                  )
                )
              } else {
                val updatePayload = FirestoreSyncMappers.attachUpdateTimestamp(
                  fullMap = row.fields,
                  immutableKeys = spec.immutableUpdateKeys
                )
                pendingPushItems.add(
                  PendingBatchPushItem(
                    spec = spec,
                    txGroupId = row.txGroupId.ifBlank { "${spec.collectionName}:${row.localKey}" },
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
                      txGroupId = row.txGroupId,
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
            val tombstonePayload = linkedMapOf<String, Any>(
              "deleted" to true,
              "deletedAtEpochMs" to delAt,
              "updatedAt" to FieldValue.serverTimestamp()
            )
            pendingPushItems.add(
              PendingBatchPushItem(
                spec = spec,
                txGroupId = delState.txGroupId.ifBlank { "del_${spec.collectionName}_${delState.localKey}" },
                batchOp = SyncBatchOp.UpdateDoc(spec.collectionName, delState.cloudDocId, tombstonePayload),
                successState = delState.copy(
                  syncStatus = SyncStatus.SYNCED.name,
                  lastSyncedHash = delState.currentLocalHash,
                  lastSyncedAtMs = now,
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
          val remoteTxGroup = (remoteData["txGroupId"] as? String) ?: ""

          // Detect multi-device Room auto-increment localId collision!
          if (spec.collectionName != "app_settings" && remoteLocalId > 0L && remoteLocalId in localByLocalId) {
            collidingKeys.add("${spec.collectionName}:$remoteLocalId")
          }

          pulledBundle = CloudRestoreApplicator.parseConflictCandidateToApply(
            entityType = spec.collectionName,
            payload = remoteData,
            bundle = pulledBundle
          )
          pendingPulledMetas.add(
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
              isDeleted = false
            )
          )
        }
      }

      // 5. Remap any colliding cross-device localIds cleanly & apply pulled bundle transactionally!
      ensureSyncCanProceed()
      val remapOutcome = CloudRestoreApplicator.remapCollidingRemoteIds(
        db = localDb,
        bundle = pulledBundle,
        collidingKeys = collidingKeys
      )
      val finalPulledBundle = remapOutcome.remappedBundle
      val pulledCount = finalPulledBundle.totalCount()
      if (pulledCount > 0) {
        CloudRestoreApplicator.applyBundleTransactionally(localDb, finalPulledBundle, mutationGate)
      }

      // Persist SyncRecordState for newly pulled records using their final (remapped if needed) localIds
      for (meta in pendingPulledMetas) {
        val remappedId = remapOutcome.assignedLocalIds["${meta.entityType}:${meta.originalRemoteLocalId}"]
          ?: meta.originalRemoteLocalId
        val finalLocalKey = if (meta.entityType == "app_settings") meta.originalLocalKey else remappedId.toString()
        immediateStateUpserts.add(
          SyncRecordStateEntity(
            ownerUid = uid,
            entityType = meta.entityType,
            localKey = finalLocalKey,
            localId = remappedId,
            cloudDocId = meta.cloudDocId,
            displayLabel = "${meta.entityType} #$finalLocalKey",
            syncStatus = SyncStatus.SYNCED.name,
            lastSyncedHash = meta.remoteHash,
            currentLocalHash = meta.remoteHash,
            localRevision = meta.remoteRevision,
            remoteRevision = meta.remoteRevision,
            localUpdatedAtMs = meta.remoteUpdatedAtMs,
            remoteUpdatedAtMs = meta.remoteUpdatedAtMs,
            lastSyncedAtMs = now,
            globalSyncId = meta.globalSyncId,
            originDeviceId = meta.originDeviceId,
            txGroupId = meta.txGroupId,
            isDeleted = meta.isDeleted,
            lastServerUpdatedAtMs = meta.serverUpdatedAtMs
          )
        )
      }

      if (immediateStateUpserts.isNotEmpty()) {
        syncDao.upsertAllRecords(immediateStateUpserts)
      }

      // Advance incremental cursors ONLY after local Room commit succeeded!
      for (cursor in pendingCursorUpdates) {
        cursorDao.upsert(cursor)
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
          syncDao.upsertAllRecords(orderedItems.map { it.successState })
          if (outboxIds.isNotEmpty()) {
            outboxDao.updateBatchStatus(outboxIds, "COMMITTED", now, null, 1, 0L)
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

      // Prune committed outbox entries older than 7 days to keep sync DB lean
      outboxDao.pruneCommittedBeforeSync(uid, now - 7L * 24L * 60L * 60L * 1000L)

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
          remappedCollisionCount = remapOutcome.assignedLocalIds.size,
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
   */
  suspend fun runNonDestructiveComparison(uid: String): Result<SyncComparisonReport> = withContext(Dispatchers.IO) {
    try {
      val now = System.currentTimeMillis()
      val existingStates = syncDb.syncStateDao().getAllForUserSync(uid)
        .associateBy { "${it.entityType}:${it.localKey}" }
      val collectionSummaries = mutableListOf<CollectionComparisonSummary>()

      for (spec in specs) {
        ensureSyncCanProceed()
        val remoteDocs = mutableListOf<RemoteDocSnapshot>()
        var startAfter: String? = null
        var pages = 0
        do {
          val page = syncTransport.fetchCollectionPage(
            uid = uid,
            collectionName = spec.collectionName,
            afterServerUpdatedAtMs = 0L,
            startAfterDocId = startAfter,
            pageSize = pullPageSize
          )
          remoteDocs.addAll(page.docs.filter { (it.data["deleted"] as? Boolean) != true })
          startAfter = page.nextCursorDocId
          pages++
        } while (page.hasMore && !startAfter.isNullOrBlank() && pages < 10_000)

        val localRows = spec.loadLocalRows(uid, localDb, now)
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
          collections = collectionSummaries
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
      val gateDecision = syncGate.checkSyncAllowed(
        uid = uid,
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
        executeResolveConflictGroupInternal(resolvedUid, txGroupId, strategy)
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

    return try {
      when (strategy) {
        ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL -> {
          var bundle = CloudRestoreApplicator.RemoteSnapshotBundle()
          val resolvedStates = mutableListOf<SyncRecordStateEntity>()
          for (row in groupRows) {
            val payload = SyncCollectionSpec.parseRemotePayloadForConflict(row.remotePayloadJson ?: "{}")
            val patched = payload.toMutableMap().apply {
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
          syncDao.upsertAllRecords(resolvedStates)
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
          syncDao.upsertAllRecords(resolvedStates)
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
      val gateDecision = syncGate.checkSyncAllowed(
        uid = uid,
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
        executeResolveConflictInternal(resolvedUid, candidate, strategy)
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
          val patched = payload.toMutableMap().apply {
            if (candidate.localId > 0L && containsKey("localId")) put("localId", candidate.localId)
          }
          val bundle = CloudRestoreApplicator.parseConflictCandidateToApply(
            entityType = spec.collectionName,
            payload = patched,
            bundle = CloudRestoreApplicator.RemoteSnapshotBundle(),
            overrideLocalId = candidate.localId
          )
          CloudRestoreApplicator.applyBundleTransactionally(localDb, bundle, mutationGate)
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
              txGroupId = candidate.txGroupId.ifBlank { prevState?.txGroupId ?: "" }
            )
          )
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
                txGroupId = row.txGroupId
              )
            )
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
                txGroupId = row.txGroupId
              )
            )
          }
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
      preFlightComparisonSummaryJson = prev?.preFlightComparisonSummaryJson,
      ownerActivationApprovedAtMs = prev?.ownerActivationApprovedAtMs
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
