package com.example.data.sync

import com.example.data.remote.FirestoreErrorHandler
import com.example.data.remote.FirestoreSyncMappers
import com.example.data.remote.OperationType
import com.example.domain.engine.CloudSyncConflictEngine
import com.example.service.StrictJson
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Date

data class RemoteDocSnapshot(
  val docId: String,
  val data: Map<String, Any?>,
  val serverUpdatedAtMs: Long
)

data class RemoteWorkspaceInfo(
  val exists: Boolean,
  val schemaVersion: Int? = null,
  val lastSyncAtEpochMs: Long? = null,
  val deviceId: String? = null
)

data class RemotePageResult(
  val docs: List<RemoteDocSnapshot>,
  val nextCursorDocId: String?,
  val maxServerUpdatedAtMs: Long,
  val hasMore: Boolean,
  val nextCursorServerUpdatedAtMs: Long? = null
)

data class ValidatedBatchDocDigest(
  val collectionName: String,
  val docId: String,
  val contentHash: String
)

data class CommittedValidatedManifest(
  val batchId: String,
  val txGroupId: String,
  val originDeviceId: String,
  val operationCount: Int,
  val upsertedDocCount: Int,
  val totalChunks: Int,
  val manifestSha256: String,
  val committedAtEpochMs: Long,
  val publicationMode: String
)

sealed interface SyncBatchOp {
  val collectionName: String
  val docId: String

  data class SetDoc(
    override val collectionName: String,
    override val docId: String,
    val data: Map<String, Any>
  ) : SyncBatchOp

  data class UpdateDoc(
    override val collectionName: String,
    override val docId: String,
    val data: Map<String, Any>
  ) : SyncBatchOp

  data class DeleteDoc(
    override val collectionName: String,
    override val docId: String
  ) : SyncBatchOp
}

/**
 * Deterministic serializer & SHA-256 manifest validator for oversized batches (`> 440` ops)
 * published directly to real schema-validated Firestore subcollections in `VALIDATED_CHUNKS` mode.
 *
 * Every document written before the final commit receipt is tagged with `stagedBatchId = batchId`
 * and held invisible by receivers until the parent `sync_batches/{batchId}` manifest commits with
 * matching `upsertedDocCount` and SHA-256 digest over `(collectionName, docId, contentHash)`.
 */
object StagedBatchCodec {
  const val PUBLICATION_MODE_ATOMIC_SINGLE = "ATOMIC_SINGLE_BATCH"
  const val PUBLICATION_MODE_VALIDATED_CHUNKS = "VALIDATED_CHUNKS"

  fun tagOpWithStagedBatchId(op: SyncBatchOp, batchId: String): SyncBatchOp = when (op) {
    is SyncBatchOp.SetDoc -> op.copy(data = op.data.toMutableMap().apply { put("stagedBatchId", batchId) })
    is SyncBatchOp.UpdateDoc -> op.copy(data = op.data.toMutableMap().apply { put("stagedBatchId", batchId) })
    is SyncBatchOp.DeleteDoc -> op
  }

  fun extractDocDigest(op: SyncBatchOp): ValidatedBatchDocDigest? = when (op) {
    is SyncBatchOp.SetDoc -> ValidatedBatchDocDigest(
      collectionName = op.collectionName,
      docId = op.docId,
      contentHash = (op.data["contentHash"] as? String).orEmpty()
    )
    is SyncBatchOp.UpdateDoc -> ValidatedBatchDocDigest(
      collectionName = op.collectionName,
      docId = op.docId,
      contentHash = (op.data["contentHash"] as? String).orEmpty()
    )
    is SyncBatchOp.DeleteDoc -> null
  }

  fun extractDocDigest(collectionName: String, doc: RemoteDocSnapshot): ValidatedBatchDocDigest =
    ValidatedBatchDocDigest(
      collectionName = collectionName,
      docId = doc.docId,
      contentHash = (doc.data["contentHash"] as? String).orEmpty()
    )

  fun computeValidatedManifestSha256(
    batchId: String,
    txGroupId: String,
    digests: List<ValidatedBatchDocDigest>
  ): String {
    val canonicalDocs = digests
      .sortedWith(compareBy({ it.collectionName }, { it.docId }, { it.contentHash }))
      .joinToString("|") { "${it.collectionName}/${it.docId}=${it.contentHash}" }
    return CloudSyncConflictEngine.computeSha256("$batchId|$txGroupId|$canonicalDocs")
  }

  /**
   * Strictly validates a downloaded set of `stagedBatchId`-tagged documents against a committed
   * `sync_batches/{batchId}` manifest (`publicationMode == "VALIDATED_CHUNKS"`):
   *  - Exact `upsertedDocCount` match (zero missing chunks/docs from interrupted uploads).
   *  - Valid 64-char SHA-256 `manifestSha256` matching recomputed digest of `(collection, docId, contentHash)`.
   */
  fun verifyCommittedValidatedBatch(
    manifest: CommittedValidatedManifest,
    receivedDocDigests: List<ValidatedBatchDocDigest>
  ): Boolean {
    if (manifest.publicationMode != PUBLICATION_MODE_VALIDATED_CHUNKS) return false
    if (manifest.totalChunks <= 0 || manifest.upsertedDocCount < 0) return false
    if (manifest.manifestSha256.length != 64) return false
    if (receivedDocDigests.size != manifest.upsertedDocCount) return false
    val expectedSha = computeValidatedManifestSha256(
      batchId = manifest.batchId,
      txGroupId = manifest.txGroupId,
      digests = receivedDocDigests
    )
    return expectedSha.equals(manifest.manifestSha256, ignoreCase = true)
  }
}

/**
 * Abstraction over Firestore batch commits, validated oversized-batch publication, read-only workspace
 * probes, and paginated incremental reads with cursor overlap safety.
 */
interface CloudSyncTransport {
  suspend fun getWorkspaceInfo(uid: String): RemoteWorkspaceInfo

  suspend fun ensureWorkspace(
    uid: String,
    createMap: Map<String, Any>,
    updateMap: Map<String, Any>
  )

  suspend fun fetchCollectionPage(
    uid: String,
    collectionName: String,
    afterServerUpdatedAtMs: Long,
    startAfterDocId: String?,
    pageSize: Int = DEFAULT_PAGE_SIZE,
    startAfterServerUpdatedAtMs: Long? = null
  ): RemotePageResult

  suspend fun getDocument(
    uid: String,
    collectionName: String,
    docId: String
  ): RemoteDocSnapshot?

  suspend fun hasBatchReceipt(
    uid: String,
    batchId: String
  ): Boolean

  /**
   * Commits a group of operations:
   *  - For `ops.size <= MAX_OPS_PER_FIRESTORE_BATCH` (440): single atomic Firestore WriteBatch
   *    committing all ops + append-only `sync_batches/{batchId}` receipt.
   *  - For oversized groups (`ops.size > 440`): writes schema-validated upserts in `<= 440`-op
   *    `WriteBatch` chunks directly to target Firestore collections tagged with `stagedBatchId`,
   *    and atomically commits deletes + `sync_batches/{batchId}` (`VALIDATED_CHUNKS` manifest)
   *    ONLY after every chunk succeeds.
   */
  suspend fun commitAtomicBatch(
    uid: String,
    batchId: String,
    txGroupId: String,
    originDeviceId: String,
    ops: List<SyncBatchOp>,
    committedAtEpochMs: Long
  )

  /** Fetches committed `sync_batches` manifests published in `VALIDATED_CHUNKS` mode. */
  suspend fun fetchCommittedValidatedManifests(uid: String): List<CommittedValidatedManifest> = emptyList()

  /** Fetches a single committed `sync_batches/{batchId}` `VALIDATED_CHUNKS` manifest if present. */
  suspend fun getCommittedValidatedManifest(uid: String, batchId: String): CommittedValidatedManifest? = null

  companion object {
    const val DEFAULT_PAGE_SIZE = 200
    // Leave ample headroom below Firestore's 500 write-operation batch limit (+1 receipt doc)
    const val MAX_OPS_PER_FIRESTORE_BATCH = 440
    // 60-second cursor overlap safety window + periodic full reconciliation catches delayed/skewed writes
    const val CURSOR_SAFETY_OVERLAP_MS = 60_000L
    // Periodic full-reconciliation scan interval (24 hours) guarantees delayed records outside overlap are caught
    const val FULL_RECONCILIATION_INTERVAL_MS = 24L * 60L * 60L * 1000L
  }
}

/**
 * Transport-level runtime authorization guard ensuring NO live cloud write (`ensureWorkspace`,
 * `commitAtomicBatch`) can execute unless safety policy & initial pre-flight activation checks
 * have been authorized — preventing alternate sync entry-point bypasses even if invoked directly.
 */
class AuthorizedCloudSyncTransport(
  private val delegate: CloudSyncTransport,
  private val requireWriteAuthorized: suspend (uid: String) -> Unit
) : CloudSyncTransport {

  override suspend fun getWorkspaceInfo(uid: String): RemoteWorkspaceInfo =
    delegate.getWorkspaceInfo(uid)

  override suspend fun ensureWorkspace(
    uid: String,
    createMap: Map<String, Any>,
    updateMap: Map<String, Any>
  ) {
    requireWriteAuthorized(uid)
    delegate.ensureWorkspace(uid, createMap, updateMap)
  }

  override suspend fun fetchCollectionPage(
    uid: String,
    collectionName: String,
    afterServerUpdatedAtMs: Long,
    startAfterDocId: String?,
    pageSize: Int,
    startAfterServerUpdatedAtMs: Long?
  ): RemotePageResult = delegate.fetchCollectionPage(
    uid = uid,
    collectionName = collectionName,
    afterServerUpdatedAtMs = afterServerUpdatedAtMs,
    startAfterDocId = startAfterDocId,
    pageSize = pageSize,
    startAfterServerUpdatedAtMs = startAfterServerUpdatedAtMs
  )

  override suspend fun getDocument(
    uid: String,
    collectionName: String,
    docId: String
  ): RemoteDocSnapshot? = delegate.getDocument(uid, collectionName, docId)

  override suspend fun hasBatchReceipt(uid: String, batchId: String): Boolean =
    delegate.hasBatchReceipt(uid, batchId)

  override suspend fun commitAtomicBatch(
    uid: String,
    batchId: String,
    txGroupId: String,
    originDeviceId: String,
    ops: List<SyncBatchOp>,
    committedAtEpochMs: Long
  ) {
    requireWriteAuthorized(uid)
    delegate.commitAtomicBatch(uid, batchId, txGroupId, originDeviceId, ops, committedAtEpochMs)
  }

  override suspend fun fetchCommittedValidatedManifests(uid: String): List<CommittedValidatedManifest> =
    delegate.fetchCommittedValidatedManifests(uid)

  override suspend fun getCommittedValidatedManifest(uid: String, batchId: String): CommittedValidatedManifest? =
    delegate.getCommittedValidatedManifest(uid, batchId)
}

class FirebaseFirestoreSyncTransport(
  private val firestoreProvider: () -> FirebaseFirestore
) : CloudSyncTransport {

  private val firestore: FirebaseFirestore by lazy { firestoreProvider() }

  override suspend fun getWorkspaceInfo(uid: String): RemoteWorkspaceInfo {
    val userDocPath = "users/$uid"
    return try {
      val snap = firestore.document(userDocPath).get().await()
      if (!snap.exists()) {
        RemoteWorkspaceInfo(exists = false, schemaVersion = null, lastSyncAtEpochMs = null, deviceId = null)
      } else {
        RemoteWorkspaceInfo(
          exists = true,
          schemaVersion = snap.getLong("schemaVersion")?.toInt(),
          lastSyncAtEpochMs = snap.getLong("lastSyncAtEpochMs"),
          deviceId = snap.getString("deviceId")
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.GET, userDocPath)
      throw e
    }
  }

  override suspend fun ensureWorkspace(
    uid: String,
    createMap: Map<String, Any>,
    updateMap: Map<String, Any>
  ) {
    val userDocPath = "users/$uid"
    val ref = firestore.document(userDocPath)
    val snap = ref.get().await()
    if (!snap.exists()) {
      ref.set(createMap).await()
    } else {
      ref.update(updateMap).await()
    }
  }

  override suspend fun fetchCollectionPage(
    uid: String,
    collectionName: String,
    afterServerUpdatedAtMs: Long,
    startAfterDocId: String?,
    pageSize: Int,
    startAfterServerUpdatedAtMs: Long?
  ): RemotePageResult {
    val colPath = "users/$uid/$collectionName"
    val colRef = firestore.collection(colPath)
    return try {
      val safeLimit = pageSize.coerceIn(1, 500).toLong()
      val anchorSnap: DocumentSnapshot? = if (!startAfterDocId.isNullOrBlank()) {
        val snap = colRef.document(startAfterDocId).get().await()
        snap.takeIf { it.exists() }
      } else null

      var query: Query = if (afterServerUpdatedAtMs > 0L) {
        val safeFloorMs = (afterServerUpdatedAtMs - CloudSyncTransport.CURSOR_SAFETY_OVERLAP_MS).coerceAtLeast(0L)
        colRef
          .whereGreaterThanOrEqualTo("updatedAt", Timestamp(Date(safeFloorMs)))
          .orderBy("updatedAt", Query.Direction.ASCENDING)
          .orderBy(FieldPath.documentId(), Query.Direction.ASCENDING)
          .limit(safeLimit)
      } else {
        colRef
          .orderBy(FieldPath.documentId(), Query.Direction.ASCENDING)
          .limit(safeLimit)
      }
      if (anchorSnap != null) {
        query = query.startAfter(anchorSnap)
      } else if (!startAfterDocId.isNullOrBlank()) {
        query = if (afterServerUpdatedAtMs > 0L && startAfterServerUpdatedAtMs != null && startAfterServerUpdatedAtMs > 0L) {
          query.startAfter(Timestamp(Date(startAfterServerUpdatedAtMs)), startAfterDocId)
        } else {
          query.startAfter(startAfterDocId)
        }
      }

      val snap = query.get().await()
      val docs = snap.documents.map { doc ->
        val data = FirestoreSyncMappers.serverEstimate(doc)
        val serverMs = extractServerTimestampMs(doc, data)
        RemoteDocSnapshot(docId = doc.id, data = data, serverUpdatedAtMs = serverMs)
      }
      val maxServerMs = docs.maxOfOrNull { it.serverUpdatedAtMs } ?: afterServerUpdatedAtMs
      val hasMore = snap.documents.size.toLong() >= safeLimit
      val lastDoc = docs.lastOrNull()
      val nextDocId = if (hasMore) lastDoc?.docId else null
      val nextServerMs = if (hasMore) lastDoc?.serverUpdatedAtMs else null
      RemotePageResult(
        docs = docs,
        nextCursorDocId = nextDocId,
        maxServerUpdatedAtMs = maxServerMs,
        hasMore = hasMore,
        nextCursorServerUpdatedAtMs = nextServerMs
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.LIST, colPath)
      throw e
    }
  }

  override suspend fun getDocument(
    uid: String,
    collectionName: String,
    docId: String
  ): RemoteDocSnapshot? {
    val docPath = "users/$uid/$collectionName/$docId"
    return try {
      val snap = firestore.document(docPath).get().await()
      if (!snap.exists()) return null
      val data = FirestoreSyncMappers.serverEstimate(snap)
      RemoteDocSnapshot(
        docId = snap.id,
        data = data,
        serverUpdatedAtMs = extractServerTimestampMs(snap, data)
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.GET, docPath)
      throw e
    }
  }

  override suspend fun hasBatchReceipt(uid: String, batchId: String): Boolean {
    val docPath = "users/$uid/sync_batches/$batchId"
    return try {
      firestore.document(docPath).get().await().exists()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // NEVER swallow network/auth/permission errors as "false" — doing so could cause duplicate writes!
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.GET, docPath)
      throw e
    }
  }

  override suspend fun commitAtomicBatch(
    uid: String,
    batchId: String,
    txGroupId: String,
    originDeviceId: String,
    ops: List<SyncBatchOp>,
    committedAtEpochMs: Long
  ) {
    if (ops.isEmpty()) return

    // Fast path: fits in a single truly atomic Firestore WriteBatch (<= 440 ops + 1 receipt doc)
    if (ops.size <= CloudSyncTransport.MAX_OPS_PER_FIRESTORE_BATCH) {
      val batch = firestore.batch()
      for (op in ops) {
        val docRef = firestore.document("users/$uid/${op.collectionName}/${op.docId}")
        when (op) {
          is SyncBatchOp.SetDoc -> batch.set(docRef, op.data)
          is SyncBatchOp.UpdateDoc -> batch.update(docRef, op.data)
          is SyncBatchOp.DeleteDoc -> batch.delete(docRef)
        }
      }
      val summary = ops.groupingBy { it.collectionName }.eachCount()
        .entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }.take(500)
      val batchHash = CloudSyncConflictEngine.computeSha256(
        "$batchId|$txGroupId|${ops.joinToString(",") { "${it.collectionName}/${it.docId}" }}"
      )
      val receiptMap = buildReceiptMap(
        uid = uid,
        batchId = batchId,
        txGroupId = txGroupId,
        originDeviceId = originDeviceId,
        operationCount = ops.size,
        upsertedDocCount = ops.count { it !is SyncBatchOp.DeleteDoc },
        batchHash = batchHash,
        committedAtEpochMs = committedAtEpochMs,
        summary = summary,
        publicationMode = StagedBatchCodec.PUBLICATION_MODE_ATOMIC_SINGLE,
        totalChunks = 1,
        manifestSha256 = null
      )
      batch.set(firestore.document("users/$uid/sync_batches/$batchId"), receiptMap)
      try {
        batch.commit().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, "users/$uid/sync_batches/$batchId")
        throw e
      }
      return
    }

    // Oversized batch (> 440 ops): Zero-Backend Validated Publication Architecture!
    // Every upsert op is written directly to its real Firestore subcollection in <=440-op WriteBatches
    // so firestore.rules enforces full schema, ownership, and immutability on every payload, while
    // `stagedBatchId` keeps docs invisible to receivers until `sync_batches/{batchId}` commits!
    if (hasBatchReceipt(uid, batchId)) return

    val upsertOps = ops.filter { it !is SyncBatchOp.DeleteDoc }
      .map { StagedBatchCodec.tagOpWithStagedBatchId(it, batchId) }
    val deleteOps = ops.filterIsInstance<SyncBatchOp.DeleteDoc>()

    val upsertChunks = upsertOps.chunked(CloudSyncTransport.MAX_OPS_PER_FIRESTORE_BATCH)
    val deleteChunks = if (deleteOps.isEmpty()) emptyList() else deleteOps.chunked(CloudSyncTransport.MAX_OPS_PER_FIRESTORE_BATCH)
    val totalChunks = (upsertChunks.size + deleteChunks.size).coerceAtLeast(1)

    for (chunkOps in upsertChunks) {
      val chunkBatch = firestore.batch()
      var writesInChunk = 0
      for (op in chunkOps) {
        val docPath = "users/$uid/${op.collectionName}/${op.docId}"
        val docRef = firestore.document(docPath)
        val expectedHash = when (op) {
          is SyncBatchOp.SetDoc -> op.data["contentHash"] as? String
          is SyncBatchOp.UpdateDoc -> op.data["contentHash"] as? String
          is SyncBatchOp.DeleteDoc -> null
        }
        // Crash/retry idempotency: skip docs already committed by a prior chunk attempt of this exact batch
        val existingSnap = docRef.get().await()
        if (existingSnap.exists() &&
          existingSnap.getString("stagedBatchId") == batchId &&
          expectedHash != null &&
          existingSnap.getString("contentHash") == expectedHash
        ) {
          continue
        }
        when (op) {
          is SyncBatchOp.SetDoc -> chunkBatch.set(docRef, op.data)
          is SyncBatchOp.UpdateDoc -> chunkBatch.update(docRef, op.data)
          is SyncBatchOp.DeleteDoc -> chunkBatch.delete(docRef)
        }
        writesInChunk++
      }
      if (writesInChunk > 0) {
        try {
          chunkBatch.commit().await()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, "users/$uid/sync_batches/$batchId")
          throw e
        }
      }
    }

    val digests = upsertOps.mapNotNull { StagedBatchCodec.extractDocDigest(it) }
    val manifestSha = StagedBatchCodec.computeValidatedManifestSha256(
      batchId = batchId,
      txGroupId = txGroupId,
      digests = digests
    )
    val fullSummary = ops.groupingBy { it.collectionName }.eachCount()
      .entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }.take(500)
    val parentReceipt = buildReceiptMap(
      uid = uid,
      batchId = batchId,
      txGroupId = txGroupId,
      originDeviceId = originDeviceId,
      operationCount = ops.size,
      upsertedDocCount = upsertOps.size,
      batchHash = manifestSha,
      committedAtEpochMs = committedAtEpochMs,
      summary = fullSummary,
      publicationMode = StagedBatchCodec.PUBLICATION_MODE_VALIDATED_CHUNKS,
      totalChunks = totalChunks,
      manifestSha256 = manifestSha
    )

    val receiptRef = firestore.document("users/$uid/sync_batches/$batchId")
    try {
      if (deleteChunks.isEmpty()) {
        receiptRef.set(parentReceipt).await()
      } else {
        for (i in 0 until deleteChunks.lastIndex) {
          val delBatch = firestore.batch()
          for (delOp in deleteChunks[i]) {
            delBatch.delete(firestore.document("users/$uid/${delOp.collectionName}/${delOp.docId}"))
          }
          delBatch.commit().await()
        }
        val finalBatch = firestore.batch()
        for (delOp in deleteChunks.last()) {
          finalBatch.delete(firestore.document("users/$uid/${delOp.collectionName}/${delOp.docId}"))
        }
        finalBatch.set(receiptRef, parentReceipt)
        finalBatch.commit().await()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, "users/$uid/sync_batches/$batchId")
      throw e
    }
  }

  override suspend fun fetchCommittedValidatedManifests(uid: String): List<CommittedValidatedManifest> {
    val colPath = "users/$uid/sync_batches"
    return try {
      val snap = firestore.collection(colPath)
        .whereEqualTo("publicationMode", StagedBatchCodec.PUBLICATION_MODE_VALIDATED_CHUNKS)
        .get()
        .await()
      snap.documents.mapNotNull { parseCommittedValidatedManifest(it) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.LIST, colPath)
      throw e
    }
  }

  override suspend fun getCommittedValidatedManifest(uid: String, batchId: String): CommittedValidatedManifest? {
    val docPath = "users/$uid/sync_batches/$batchId"
    return try {
      val snap = firestore.document(docPath).get().await()
      if (!snap.exists()) null else parseCommittedValidatedManifest(snap)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      FirestoreErrorHandler.handleFirestoreError(e, OperationType.GET, docPath)
      throw e
    }
  }

  private fun parseCommittedValidatedManifest(doc: DocumentSnapshot): CommittedValidatedManifest? {
    val batchId = doc.getString("batchId") ?: doc.id
    val txGroupId = doc.getString("txGroupId") ?: ""
    val originDev = doc.getString("originDeviceId") ?: "remote"
    val opCount = doc.getLong("operationCount")?.toInt() ?: 0
    val upsertedCount = doc.getLong("upsertedDocCount")?.toInt() ?: -1
    val totalChunks = doc.getLong("totalChunks")?.toInt() ?: 0
    val manifestSha = doc.getString("manifestSha256") ?: ""
    val committedAt = doc.getLong("committedAtEpochMs") ?: 0L
    val mode = doc.getString("publicationMode") ?: ""
    return if (totalChunks > 0 &&
      upsertedCount >= 0 &&
      manifestSha.length == 64 &&
      mode == StagedBatchCodec.PUBLICATION_MODE_VALIDATED_CHUNKS
    ) {
      CommittedValidatedManifest(
        batchId = batchId,
        txGroupId = txGroupId,
        originDeviceId = originDev,
        operationCount = opCount,
        upsertedDocCount = upsertedCount,
        totalChunks = totalChunks,
        manifestSha256 = manifestSha,
        committedAtEpochMs = committedAt,
        publicationMode = mode
      )
    } else {
      null
    }
  }

  private fun buildReceiptMap(
    uid: String,
    batchId: String,
    txGroupId: String,
    originDeviceId: String,
    operationCount: Int,
    upsertedDocCount: Int,
    batchHash: String,
    committedAtEpochMs: Long,
    summary: String,
    publicationMode: String?,
    totalChunks: Int?,
    manifestSha256: String?
  ): Map<String, Any> {
    val receiptMap = linkedMapOf<String, Any>(
      "userId" to uid,
      "batchId" to batchId,
      "originDeviceId" to originDeviceId.ifBlank { "device_unknown" }.take(80),
      "operationCount" to operationCount.coerceAtLeast(1),
      "upsertedDocCount" to upsertedDocCount.coerceAtLeast(0),
      "batchHash" to batchHash,
      "committedAtEpochMs" to committedAtEpochMs.coerceAtLeast(0L),
      "entityTypesSummary" to summary,
      "createdAt" to FieldValue.serverTimestamp(),
      "updatedAt" to FieldValue.serverTimestamp()
    )
    if (txGroupId.isNotBlank()) {
      receiptMap["txGroupId"] = txGroupId.take(128)
    }
    if (!publicationMode.isNullOrBlank()) {
      receiptMap["publicationMode"] = publicationMode
    }
    if (totalChunks != null && totalChunks > 0) {
      receiptMap["totalChunks"] = totalChunks
    }
    if (!manifestSha256.isNullOrBlank()) {
      receiptMap["manifestSha256"] = manifestSha256
    }
    return receiptMap
  }

  private fun extractServerTimestampMs(doc: DocumentSnapshot, data: Map<String, Any?>): Long {
    val updatedTs = doc.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
      ?: doc.getTimestamp("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    if (updatedTs != null) return updatedTs.toDate().time
    return (data["localUpdatedAtMs"] as? Number)?.toLong()
      ?: (data["localCreatedAtMs"] as? Number)?.toLong()
      ?: 0L
  }
}
