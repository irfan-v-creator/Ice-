package com.example.data.sync

import com.example.data.remote.FirestoreErrorHandler
import com.example.data.remote.FirestoreSyncMappers
import com.example.data.remote.OperationType
import com.example.domain.engine.CloudSyncConflictEngine
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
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

data class RemotePageResult(
  val docs: List<RemoteDocSnapshot>,
  val nextCursorDocId: String?,
  val maxServerUpdatedAtMs: Long,
  val hasMore: Boolean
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
 * Abstraction over Firestore batch commits and paginated incremental reads.
 * Production uses [FirebaseFirestoreSyncTransport]; tests can inject deterministic /
 * fault-injecting implementations to verify interrupted sync, multi-device collisions,
 * atomic financial commits, and pagination without network flakiness.
 */
interface CloudSyncTransport {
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
    pageSize: Int = DEFAULT_PAGE_SIZE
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
   * Commits a group of operations atomically along with an append-only `sync_batches/{batchId}`
   * commit receipt inside a single Firestore WriteBatch (chunked safely under Firestore's 500-op limit).
   */
  suspend fun commitAtomicBatch(
    uid: String,
    batchId: String,
    txGroupId: String,
    originDeviceId: String,
    ops: List<SyncBatchOp>,
    committedAtEpochMs: Long
  )

  companion object {
    const val DEFAULT_PAGE_SIZE = 200
    // Leave ample headroom below Firestore's 500 write-operation batch limit (+1 receipt doc)
    const val MAX_OPS_PER_FIRESTORE_BATCH = 440
  }
}

class FirebaseFirestoreSyncTransport(
  private val firestoreProvider: () -> FirebaseFirestore
) : CloudSyncTransport {

  private val firestore: FirebaseFirestore by lazy { firestoreProvider() }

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
    pageSize: Int
  ): RemotePageResult {
    val colPath = "users/$uid/$collectionName"
    val colRef = firestore.collection(colPath)
    return try {
      val safeLimit = pageSize.coerceIn(1, 500).toLong()
      val anchorSnap: DocumentSnapshot? = if (!startAfterDocId.isNullOrBlank()) {
        val snap = colRef.document(startAfterDocId).get().await()
        snap.takeIf { it.exists() }
      } else null

      // Prefer incremental cursor query ordered by server updatedAt; fall back gracefully if
      // initial legacy collection contains append-only docs without updatedAt.
      var query: Query = if (afterServerUpdatedAtMs > 0L) {
        colRef
          .whereGreaterThan("updatedAt", Timestamp(Date(afterServerUpdatedAtMs)))
          .orderBy("updatedAt", Query.Direction.ASCENDING)
          .limit(safeLimit)
      } else {
        colRef.limit(safeLimit)
      }
      if (anchorSnap != null) {
        query = query.startAfter(anchorSnap)
      }

      val snap = query.get().await()
      val docs = snap.documents.map { doc ->
        val data = FirestoreSyncMappers.serverEstimate(doc)
        val serverMs = extractServerTimestampMs(doc, data)
        RemoteDocSnapshot(docId = doc.id, data = data, serverUpdatedAtMs = serverMs)
      }
      val maxServerMs = docs.maxOfOrNull { it.serverUpdatedAtMs } ?: afterServerUpdatedAtMs
      val hasMore = snap.documents.size.toLong() >= safeLimit
      val nextDocId = if (hasMore) snap.documents.lastOrNull()?.id else null
      RemotePageResult(
        docs = docs,
        nextCursorDocId = nextDocId,
        maxServerUpdatedAtMs = maxServerMs,
        hasMore = hasMore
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
    } catch (_: Exception) {
      false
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
    val chunks = ops.chunked(CloudSyncTransport.MAX_OPS_PER_FIRESTORE_BATCH)
    chunks.forEachIndexed { chunkIdx, chunkOps ->
      val effectiveBatchId = if (chunks.size == 1) batchId else "${batchId}_c${chunkIdx + 1}"
      val batch = firestore.batch()
      for (op in chunkOps) {
        val docRef = firestore.document("users/$uid/${op.collectionName}/${op.docId}")
        when (op) {
          is SyncBatchOp.SetDoc -> batch.set(docRef, op.data)
          is SyncBatchOp.UpdateDoc -> batch.update(docRef, op.data)
          is SyncBatchOp.DeleteDoc -> batch.delete(docRef)
        }
      }
      val summary = chunkOps.groupingBy { it.collectionName }.eachCount()
        .entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }.take(500)
      val batchHash = CloudSyncConflictEngine.computeSha256(
        "$effectiveBatchId|$txGroupId|${chunkOps.joinToString(",") { "${it.collectionName}/${it.docId}" }}"
      )
      val receiptMap = linkedMapOf<String, Any>(
        "userId" to uid,
        "batchId" to effectiveBatchId,
        "originDeviceId" to originDeviceId.ifBlank { "device_unknown" }.take(80),
        "operationCount" to chunkOps.size,
        "batchHash" to batchHash,
        "committedAtEpochMs" to committedAtEpochMs.coerceAtLeast(0L),
        "entityTypesSummary" to summary,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
      )
      if (txGroupId.isNotBlank()) {
        receiptMap["txGroupId"] = txGroupId.take(128)
      }
      val receiptRef = firestore.document("users/$uid/sync_batches/$effectiveBatchId")
      batch.set(receiptRef, receiptMap)
      try {
        batch.commit().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, "users/$uid/sync_batches/$effectiveBatchId")
        throw e
      }
    }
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
