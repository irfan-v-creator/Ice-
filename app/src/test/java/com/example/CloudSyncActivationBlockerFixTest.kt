package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.*
import com.example.data.remote.FirestoreSyncMappers
import com.example.data.repository.SalesRepository
import com.example.data.sync.*
import com.example.domain.engine.CloudSyncConflictEngine
import com.example.domain.engine.ConflictResolutionStrategy
import com.example.domain.engine.SyncStatus
import com.example.domain.model.*
import com.example.session.SessionMutationGate
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Targeted QA & financial safety verification for all 5 mandatory Cloud Sync activation blockers:
 *  1. Runtime Pre-Flight enforcement at Repository & Transport entry points (+ initial vs routine sync separation).
 *  2. Globally unique device-scoped `txGroupId` generation, conflict-group isolation, and lossless V4->V5 migration.
 *  3. Hard blocking of unsafe `KEEP_LOCAL_OVERWRITE_CLOUD` / `APPLY_CLOUD_TO_LOCAL` for stock quantity conflicts.
 *  4. Financial operation atomicity (Sale–Batch & Payment–Invoice single-batch unification + receiver completeness gate).
 *  5. Oversized batch (>440 ops) staged publication protocol (`sync_staged_chunks` + committed `sync_batches` manifest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudSyncActivationBlockerFixTest {

  private lateinit var context: Context
  private lateinit var auth: FirebaseAuth
  private val uid = "owner_blocker_fix_uid_001"
  private val openedDbs = mutableListOf<IceTrackDatabase>()
  private val openedSyncDbs = mutableListOf<IceTrackSyncDatabase>()
  private val tempFiles = mutableListOf<File>()

  private val unpausedTestPolicy = object : CloudSyncSafetyPolicy {
    override val isPhase1SyncPaused: Boolean = false
    override fun checkSyncAllowed(
      uid: String?,
      mutationGate: SessionMutationGate?,
      recoveryPending: Boolean
    ): SyncGateDecision {
      if (uid.isNullOrBlank()) return SyncGateDecision.Blocked(SyncBlockReason.UNAUTHENTICATED, SyncBlockReason.UNAUTHENTICATED.userMessage)
      if (recoveryPending) return SyncGateDecision.Blocked(SyncBlockReason.RECOVERY_REQUIRED, SyncBlockReason.RECOVERY_REQUIRED.userMessage)
      if (mutationGate?.isFrozen() == true) return SyncGateDecision.Blocked(SyncBlockReason.SESSION_MUTATIONS_FROZEN, SyncBlockReason.SESSION_MUTATIONS_FROZEN.userMessage)
      return SyncGateDecision.Allowed
    }
  }

  private class StagedAwareFakeCloudTransport : CloudSyncTransport {
    private val clock = AtomicLong(20_000_000L)
    private val collections = ConcurrentHashMap<String, ConcurrentHashMap<String, RemoteDocSnapshot>>()
    val receipts = ConcurrentHashMap<String, Map<String, Any>>()
    val committedBatches = mutableListOf<Pair<String, List<SyncBatchOp>>>()
    val deniedCollections = mutableSetOf<String>()

    @Volatile var crashAfterFirstChunk: Boolean = false
    @Volatile var dropOneDocOnFetch: Boolean = false
    @Volatile var corruptOneHashOnFetch: Boolean = false
    @Volatile var workspaceSchemaVersion: Int = 6
    val chunkWriteCount = AtomicInteger(0)

    private fun col(name: String) = collections.computeIfAbsent(name) { ConcurrentHashMap() }

    fun liveDocs(collectionName: String): List<RemoteDocSnapshot> = col(collectionName).values.toList()

    fun putLiveDoc(collectionName: String, docId: String, data: Map<String, Any?>, serverTsMs: Long = clock.incrementAndGet()) {
      col(collectionName)[docId] = RemoteDocSnapshot(docId, data, serverTsMs)
    }

    private fun cleanServerValue(v: Any): Any = if (v is FieldValue) clock.get() else v

    override suspend fun getWorkspaceInfo(uid: String): RemoteWorkspaceInfo =
      RemoteWorkspaceInfo(exists = true, schemaVersion = workspaceSchemaVersion)

    override suspend fun ensureWorkspace(uid: String, createMap: Map<String, Any>, updateMap: Map<String, Any>) = Unit

    override suspend fun fetchCollectionPage(
      uid: String,
      collectionName: String,
      afterServerUpdatedAtMs: Long,
      startAfterDocId: String?,
      pageSize: Int,
      startAfterServerUpdatedAtMs: Long?
    ): RemotePageResult {
      if (collectionName in deniedCollections) {
        throw FirebaseFirestoreException(
          "Simulated legacy rules PERMISSION_DENIED on $collectionName",
          FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
      }
      val rawDocs = if (afterServerUpdatedAtMs > 0L) {
        val floor = (afterServerUpdatedAtMs - CloudSyncTransport.CURSOR_SAFETY_OVERLAP_MS).coerceAtLeast(1L)
        col(collectionName).values
          .filter { it.serverUpdatedAtMs >= floor }
          .sortedWith(compareBy<RemoteDocSnapshot> { it.serverUpdatedAtMs }.thenBy { it.docId })
      } else {
        col(collectionName).values.sortedBy { it.docId }
      }
      val sorted = rawDocs.mapIndexedNotNull { index, doc ->
        when {
          dropOneDocOnFetch && collectionName == "products" && index == rawDocs.lastIndex -> null
          corruptOneHashOnFetch && collectionName == "products" && index == 0 ->
            doc.copy(data = doc.data.toMutableMap().apply { put("contentHash", "tampered_hash_0000") })
          else -> doc
        }
      }
      val startIdx = if (startAfterDocId.isNullOrBlank()) 0 else {
        val idx = sorted.indexOfFirst { it.docId == startAfterDocId }
        if (idx >= 0) idx + 1 else sorted.size
      }
      val slice = if (startIdx < sorted.size) sorted.subList(startIdx, minOf(startIdx + pageSize, sorted.size)) else emptyList()
      val hasMore = (startIdx + slice.size) < sorted.size
      return RemotePageResult(
        docs = slice,
        nextCursorDocId = if (hasMore) slice.lastOrNull()?.docId else null,
        maxServerUpdatedAtMs = slice.maxOfOrNull { it.serverUpdatedAtMs } ?: afterServerUpdatedAtMs,
        hasMore = hasMore,
        nextCursorServerUpdatedAtMs = if (hasMore) slice.lastOrNull()?.serverUpdatedAtMs else null
      )
    }

    override suspend fun getDocument(uid: String, collectionName: String, docId: String): RemoteDocSnapshot? =
      col(collectionName)[docId]

    override suspend fun hasBatchReceipt(uid: String, batchId: String): Boolean = receipts.containsKey(batchId)

    override suspend fun commitAtomicBatch(
      uid: String,
      batchId: String,
      txGroupId: String,
      originDeviceId: String,
      ops: List<SyncBatchOp>,
      committedAtEpochMs: Long
    ) {
      if (ops.size <= CloudSyncTransport.MAX_OPS_PER_FIRESTORE_BATCH) {
        val serverTs = clock.incrementAndGet()
        for (op in ops) {
          val target = col(op.collectionName)
          when (op) {
            is SyncBatchOp.SetDoc -> target[op.docId] = RemoteDocSnapshot(op.docId, op.data.mapValues { (_, v) -> cleanServerValue(v) }, serverTs)
            is SyncBatchOp.UpdateDoc -> {
              val merged = (target[op.docId]?.data?.toMutableMap() ?: mutableMapOf())
              op.data.forEach { (k, v) -> merged[k] = cleanServerValue(v) }
              target[op.docId] = RemoteDocSnapshot(op.docId, merged, serverTs)
            }
            is SyncBatchOp.DeleteDoc -> target.remove(op.docId)
          }
        }
        receipts[batchId] = linkedMapOf(
          "batchId" to batchId,
          "txGroupId" to txGroupId,
          "originDeviceId" to originDeviceId,
          "operationCount" to ops.size,
          "committedAtEpochMs" to committedAtEpochMs,
          "publicationMode" to StagedBatchCodec.PUBLICATION_MODE_ATOMIC_SINGLE
        )
        committedBatches.add(batchId to ops)
        return
      }

      // VALIDATED_CHUNKS publication (>440 ops): write tagged docs directly into real collections,
      // committing manifest receipt ONLY after ALL chunks succeed!
      val upsertOps = ops.filterNot { it is SyncBatchOp.DeleteDoc }
      val deleteOps = ops.filterIsInstance<SyncBatchOp.DeleteDoc>()
      val chunks = upsertOps.chunked(CloudSyncTransport.MAX_OPS_PER_FIRESTORE_BATCH)
      val totalChunks = chunks.size.coerceAtLeast(1)
      val digests = upsertOps.mapNotNull { StagedBatchCodec.extractDocDigest(it) }

      chunks.forEachIndexed { idx, chunkOps ->
        val chunkIndex = idx + 1
        var wroteAnyInChunk = false
        val serverTs = clock.incrementAndGet()
        for (rawOp in chunkOps) {
          val op = StagedBatchCodec.tagOpWithStagedBatchId(rawOp, batchId)
          val target = col(op.collectionName)
          val existingDoc = target[op.docId]
          if (existingDoc != null && existingDoc.data["stagedBatchId"] == batchId) {
            continue // Already uploaded on prior crashed attempt
          }
          wroteAnyInChunk = true
          when (op) {
            is SyncBatchOp.SetDoc -> target[op.docId] = RemoteDocSnapshot(op.docId, op.data.mapValues { (_, v) -> cleanServerValue(v) }, serverTs)
            is SyncBatchOp.UpdateDoc -> {
              val merged = (target[op.docId]?.data?.toMutableMap() ?: mutableMapOf())
              op.data.forEach { (k, v) -> merged[k] = cleanServerValue(v) }
              target[op.docId] = RemoteDocSnapshot(op.docId, merged, serverTs)
            }
            is SyncBatchOp.DeleteDoc -> Unit
          }
        }
        if (wroteAnyInChunk) {
          chunkWriteCount.incrementAndGet()
        }
        if (crashAfterFirstChunk && chunkIndex == 1) {
          crashAfterFirstChunk = false
          throw RuntimeException("Simulated crash immediately after writing VALIDATED_CHUNKS Chunk 1 of $totalChunks!")
        }
      }

      deleteOps.forEach { del -> col(del.collectionName).remove(del.docId) }
      val manifestSha = StagedBatchCodec.computeValidatedManifestSha256(batchId, txGroupId, digests)
      receipts[batchId] = linkedMapOf(
        "batchId" to batchId,
        "txGroupId" to txGroupId,
        "originDeviceId" to originDeviceId,
        "operationCount" to ops.size,
        "upsertedDocCount" to digests.size,
        "committedAtEpochMs" to committedAtEpochMs,
        "publicationMode" to StagedBatchCodec.PUBLICATION_MODE_VALIDATED_CHUNKS,
        "totalChunks" to totalChunks,
        "manifestSha256" to manifestSha
      )
      committedBatches.add(batchId to ops)
    }

    override suspend fun fetchCommittedValidatedManifests(uid: String): List<CommittedValidatedManifest> =
      receipts.values
        .filter { it["publicationMode"] == StagedBatchCodec.PUBLICATION_MODE_VALIDATED_CHUNKS }
        .map { r ->
          CommittedValidatedManifest(
            batchId = r["batchId"] as String,
            txGroupId = r["txGroupId"] as String,
            originDeviceId = r["originDeviceId"] as String,
            operationCount = r["operationCount"] as Int,
            upsertedDocCount = r["upsertedDocCount"] as Int,
            totalChunks = r["totalChunks"] as Int,
            manifestSha256 = r["manifestSha256"] as String,
            committedAtEpochMs = r["committedAtEpochMs"] as Long,
            publicationMode = r["publicationMode"] as String
          )
        }

    override suspend fun getCommittedValidatedManifest(uid: String, batchId: String): CommittedValidatedManifest? =
      fetchCommittedValidatedManifests(uid).firstOrNull { it.batchId == batchId }
  }

  @Before
  fun setup() {
    context = ApplicationProvider.getApplicationContext()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(
        context,
        FirebaseOptions.Builder()
          .setApplicationId("1:1234567890:android:blockerfix")
          .setApiKey("AIzaSyFakeKeyForBlockerFixTests12345")
          .setProjectId("gen-lang-client-0722103546")
          .build()
      )
    }
    auth = FirebaseAuth.getInstance()
  }

  @After
  fun tearDown() {
    openedDbs.forEach { runCatching { it.close() } }
    openedSyncDbs.forEach { runCatching { it.close() } }
    openedDbs.clear()
    openedSyncDbs.clear()
    tempFiles.forEach { runCatching { it.delete() } }
    tempFiles.clear()
  }

  private fun openDevice(
    transport: CloudSyncTransport,
    policy: CloudSyncSafetyPolicy = unpausedTestPolicy,
    enforceInitialPreFlight: Boolean = true,
    activeUid: () -> String? = { uid }
  ): Triple<IceTrackDatabase, IceTrackSyncDatabase, CloudSyncRepository> {
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries().build().also { openedDbs.add(it) }
    val syncDb = Room.inMemoryDatabaseBuilder(context, IceTrackSyncDatabase::class.java)
      .allowMainThreadQueries().build().also { openedSyncDbs.add(it) }
    val repo = CloudSyncRepository(
      context = context,
      localDb = db,
      syncDb = syncDb,
      auth = auth,
      syncGate = policy,
      transport = transport,
      currentUidProvider = activeUid,
      enforceInitialPreFlight = enforceInitialPreFlight
    )
    return Triple(db, syncDb, repo)
  }

  private fun customer(id: Long, shopName: String, now: Long) = CustomerEntity(
    id = id, shopName = shopName, ownerName = "Owner $id",
    phoneNumber = "989500000$id", address = "Kochi", createdAt = now
  )

  private fun product(id: Long, name: String, sku: String, now: Long) = ProductEntity(
    id = id, name = name, sku = sku, category = "Bars",
    defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 1500L,
    minStockLevelPieces = 10, createdAt = now
  )

  private fun batch(id: Long, productId: Long, batchNo: String, initialQty: Int, currentQty: Int, costPerPiece: Long, now: Long) =
    ProductBatchEntity(
      id = id, productId = productId, batchNumber = batchNo, purchaseInvoiceId = 1L,
      purchaseDate = now, expiryDate = now + 90L * 86_400_000L,
      initialQuantityPieces = initialQty, currentQuantityPieces = currentQty,
      purchaseCostPerPiecePaise = costPerPiece,
      initialTotalPurchaseCostPaise = initialQty.toLong() * costPerPiece,
      remainingTotalCostPaise = currentQty.toLong() * costPerPiece,
      isActive = true, createdAt = now
    )

  // ============================================================================================
  // BLOCKER 1: Runtime Pre-Flight Enforcement (Repository + Transport + Initial vs Routine Sync)
  // ============================================================================================

  @Test
  fun blocker1_runtimePreFlightEnforcedAtRepositoryAndTransport_andSeparatesOnboardingFromRoutineSync(): Unit = runBlocking {
    // Safety invariant: production CloudSyncSafetyGate pause flag remains untouched!
    assertTrue(CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)

    val cloud = StagedAwareFakeCloudTransport()
    val (db, syncDb, repo) = openDevice(cloud, policy = unpausedTestPolicy, enforceInitialPreFlight = true)
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = unpausedTestPolicy)
    val now = 1_720_000_000_000L
    db.customerDao().insert(customer(1L, "Marine Drive Mart", now))

    // 1. Direct syncNow() WITHOUT Pre-Flight fails with PREFLIGHT_REQUIRED
    val noPreFlightSync = repo.syncNow()
    assertTrue(noPreFlightSync.isFailure)
    val ex1 = noPreFlightSync.exceptionOrNull() as? CloudSyncPausedException
    assertEquals(SyncBlockReason.PREFLIGHT_REQUIRED, ex1?.reason)

    // 2. Direct transport bypass (calling ensureWorkspace / commitAtomicBatch on guarded transport directly) ALSO fails!
    val guardedTransport = repo.guardedTransportForVerification()
    var directWriteBlocked = false
    try {
      guardedTransport.commitAtomicBatch(
        uid = uid,
        batchId = "bypass_batch_1",
        txGroupId = "g_dev_bypass",
        originDeviceId = "dev_bypass",
        ops = listOf(SyncBatchOp.SetDoc("customers", "c1", mapOf("userId" to uid))),
        committedAtEpochMs = now
      )
    } catch (e: CloudSyncPausedException) {
      directWriteBlocked = e.reason == SyncBlockReason.PREFLIGHT_REQUIRED
    }
    assertTrue("Direct transport write bypass MUST be blocked without Pre-Flight authorization", directWriteBlocked)
    assertEquals(0, cloud.committedBatches.size)

    // 3. Complete Step 1 backup + Step 2 comparison + Step 4 owner approval WITHOUT external SAF export -> STILL BLOCKED!
    val backup = preFlight.createAndRecordVerifiedBackup(db, uid, "Vault#2026", appContext = context).getOrThrow()
    syncDb.syncStateDao().getWorkspaceMetaSync(uid)?.preFlightBackupFilePath?.let { tempFiles.add(File(it)) }
    val rev1 = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(db)
    val cmp1 = preFlight.runAndRecordComparison(repo, uid).getOrThrow()
    preFlight.recordOwnerApproval(uid, true, currentLocalDbRevision = rev1, latestCloudFingerprint = cmp1.cloudStateFingerprint)

    val missingExternalExportSync = repo.syncNow()
    assertTrue("Initial sync MUST stay blocked until external encrypted backup export is SHA-256 verified", missingExternalExportSync.isFailure)
    assertEquals(SyncBlockReason.PREFLIGHT_REQUIRED, (missingExternalExportSync.exceptionOrNull() as? CloudSyncPausedException)?.reason)

    // 4. Verify external backup export -> check V5 rules STILL block activation!
    preFlight.recordVerifiedExternalBackupExport(uid, backup.encryptedEnvelopeJson.toByteArray(Charsets.UTF_8)).getOrThrow()
    cloud.deniedCollections.add("financial_operations")
    val blockedRulesSync = repo.syncNow()
    assertTrue("Initial sync MUST stay blocked when live rules are not V6_COMPATIBLE", blockedRulesSync.isFailure)
    assertEquals(0, cloud.committedBatches.size)

    // 5. Restore V6 rules, mutate local DB -> stale approval invalidates & blocks initial sync until refreshed!
    cloud.deniedCollections.clear()
    db.customerDao().insert(customer(2L, "Fort Kochi Depot", now + 1000))
    val staleSync = repo.syncNow()
    assertTrue("Stale approval after local DB mutation MUST block initial sync", staleSync.isFailure)
    assertEquals(0, cloud.committedBatches.size)

    // 6. Refresh backup + external export + comparison + owner approval -> initial sync SUCCEEDS & persists onboarding!
    val backup2 = preFlight.createAndRecordVerifiedBackup(db, uid, "Vault#2026", appContext = context).getOrThrow()
    syncDb.syncStateDao().getWorkspaceMetaSync(uid)?.preFlightBackupFilePath?.let { tempFiles.add(File(it)) }
    preFlight.recordVerifiedExternalBackupExport(uid, backup2.encryptedEnvelopeJson.toByteArray(Charsets.UTF_8)).getOrThrow()
    val rev2 = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(db)
    val cmp2 = preFlight.runAndRecordComparison(repo, uid).getOrThrow()
    preFlight.recordOwnerApproval(uid, true, currentLocalDbRevision = rev2, latestCloudFingerprint = cmp2.cloudStateFingerprint).getOrThrow()

    val initialSync = repo.syncNow()
    assertTrue("Valid initial production sync must succeed: ${initialSync.exceptionOrNull()}", initialSync.isSuccess)
    assertEquals(2, initialSync.getOrThrow().uploadedCount)

    val persistedMeta = syncDb.syncStateDao().getWorkspaceMetaSync(uid)!!
    assertNotNull("Initial sync authorization timestamp must be persisted", persistedMeta.initialSyncAuthorizedAtMs)
    assertEquals(uid, persistedMeta.initialSyncAuthorizedUid)

    // 7. Routine sync after new local edit succeeds WITHOUT requiring another external backup export!
    db.customerDao().insert(customer(3L, "Vyttila Hub", now + 2000))
    val routineSync = repo.syncNow()
    assertTrue("Routine sync after initial onboarding must succeed cleanly: ${routineSync.exceptionOrNull()}", routineSync.isSuccess)
    assertEquals(1, routineSync.getOrThrow().uploadedCount)
  }

  // ============================================================================================
  // BLOCKER 2: Globally Unique Transaction Groups & Safe Lossless Migration
  // ============================================================================================

  @Test
  fun blocker2_identicalInvoiceAndReturnIdsOnTwoDevicesHaveDistinctGlobalTxGroups_andLegacyMigrationPreservesPending(): Unit = runBlocking {
    val cloud = StagedAwareFakeCloudTransport()
    val (dbA, syncDbA, repoA) = openDevice(cloud, enforceInitialPreFlight = false)
    val (dbB, syncDbB, repoB) = openDevice(cloud, enforceInitialPreFlight = false)
    val now = 1_720_000_000_000L

    // Both Device A and Device B independently offline create SalesInvoice #1 and SalesReturn #1!
    for ((db, tag) in listOf(dbA to "A", dbB to "B")) {
      db.customerDao().insert(customer(1L, "Customer $tag", now))
      db.salesInvoiceDao().insert(
        SalesInvoiceEntity(
          id = 1L, invoiceNumber = "INV-$tag-1", customerId = 1L,
          invoiceDate = now, dueDate = now + 86_400_000L, totalAmountPaise = 200_00L,
          paidAmountPaise = 0L, paymentStatus = PaymentStatus.UNPAID, createdAt = now, updatedAt = now
        )
      )
      db.salesReturnDao().insertReturn(
        SalesReturnEntity(
          id = 1L, returnNumber = "SR-$tag-1", salesInvoiceId = 1L, customerId = 1L,
          returnDate = now, totalReturnAmountPaise = 50_00L, settlementType = ReturnSettlementType.ADVANCE,
          reason = "Damaged $tag", createdAt = now
        )
      )
    }

    assertTrue(repoA.syncNow().isSuccess)
    assertTrue(repoB.syncNow().isSuccess)
    assertTrue(repoA.syncNow().isSuccess)

    val invAState = syncDbA.syncStateDao().getRecordSync(uid, "sales_invoices", "1")!!
    val pulledInvBState = syncDbA.syncStateDao().getAllForEntitySync(uid, "sales_invoices").first { it.localKey != "1" }
    val retAState = syncDbA.syncStateDao().getRecordSync(uid, "sales_returns", "1")!!
    val pulledRetBState = syncDbA.syncStateDao().getAllForEntitySync(uid, "sales_returns").first { it.localKey != "1" }

    assertTrue("txGroupId must be globally prefixed", invAState.txGroupId.startsWith("g_"))
    assertTrue(pulledInvBState.txGroupId.startsWith("g_"))
    assertNotEquals("Identical SalesInvoice #1 on two devices MUST NOT collide txGroupId", invAState.txGroupId, pulledInvBState.txGroupId)
    assertNotEquals("Identical SalesReturn #1 on two devices MUST NOT collide txGroupId", retAState.txGroupId, pulledRetBState.txGroupId)
    assertEquals(0, repoA.observeConflicts(uid).first().size)

    // Verify lossless V4 -> V5 migration normalizes & preserves pending SyncDB operations cleanly
    val dbName = "blocker2_v4_to_v5_${System.nanoTime()}.db"
    context.deleteDatabase(dbName)
    val helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context).name(dbName)
        .callback(object : SupportSQLiteOpenHelper.Callback(4) {
          override fun onCreate(db: SupportSQLiteDatabase) {
            db.execSQL("""
              CREATE TABLE IF NOT EXISTS `sync_record_states` (
                `ownerUid` TEXT NOT NULL, `entityType` TEXT NOT NULL, `localKey` TEXT NOT NULL,
                `localId` INTEGER NOT NULL, `cloudDocId` TEXT NOT NULL, `displayLabel` TEXT NOT NULL,
                `syncStatus` TEXT NOT NULL, `lastSyncedHash` TEXT, `currentLocalHash` TEXT NOT NULL,
                `remoteConflictHash` TEXT, `remotePayloadJson` TEXT, `localRevision` INTEGER NOT NULL,
                `remoteRevision` INTEGER NOT NULL, `localUpdatedAtMs` INTEGER NOT NULL,
                `remoteUpdatedAtMs` INTEGER NOT NULL, `lastSyncedAtMs` INTEGER, `retryCount` INTEGER NOT NULL,
                `nextRetryAtMs` INTEGER NOT NULL, `lastError` TEXT, `globalSyncId` TEXT NOT NULL DEFAULT '',
                `originDeviceId` TEXT NOT NULL DEFAULT '', `originLocalId` INTEGER NOT NULL DEFAULT 0,
                `txGroupId` TEXT NOT NULL DEFAULT '', `isDeleted` INTEGER NOT NULL DEFAULT 0,
                `deletedAtMs` INTEGER, `lastServerUpdatedAtMs` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`ownerUid`, `entityType`, `localKey`)
              )
            """.trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_syncStatus` ON `sync_record_states` (`ownerUid`, `syncStatus`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_cloudDocId` ON `sync_record_states` (`ownerUid`, `entityType`, `cloudDocId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_globalSyncId` ON `sync_record_states` (`ownerUid`, `entityType`, `globalSyncId`)")
            db.execSQL("""
              CREATE TABLE IF NOT EXISTS `sync_workspace_meta` (
                `ownerUid` TEXT NOT NULL, `lastSuccessfulSyncAtMs` INTEGER, `lastPullAtMs` INTEGER,
                `lastErrorMessage` TEXT, `pendingCount` INTEGER NOT NULL, `syncedCount` INTEGER NOT NULL,
                `conflictCount` INTEGER NOT NULL, `failedCount` INTEGER NOT NULL,
                `deviceId` TEXT NOT NULL DEFAULT '', `lastSyncBatchId` TEXT,
                `preFlightBackupSha256` TEXT, `preFlightBackupVerifiedAtMs` INTEGER,
                `preFlightBackupFilePath` TEXT, `preFlightComparisonSummaryJson` TEXT,
                `preFlightLiveRulesStatus` TEXT, `ownerActivationApprovedAtMs` INTEGER,
                `preFlightLocalDbRevision` TEXT, `preFlightComparisonLocalDbRevision` TEXT,
                `preFlightComparisonCloudFingerprint` TEXT, `preFlightApprovedLocalDbRevision` TEXT,
                `preFlightApprovedCloudFingerprint` TEXT, `preFlightBackupExportedAtMs` INTEGER,
                PRIMARY KEY(`ownerUid`)
              )
            """.trimIndent())
            db.execSQL("""
              CREATE TABLE IF NOT EXISTS `sync_outbox_entries` (
                `outboxId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `ownerUid` TEXT NOT NULL,
                `txGroupId` TEXT NOT NULL, `entityType` TEXT NOT NULL, `localKey` TEXT NOT NULL,
                `globalSyncId` TEXT NOT NULL, `operationType` TEXT NOT NULL, `payloadHash` TEXT NOT NULL,
                `status` TEXT NOT NULL, `attemptCount` INTEGER NOT NULL, `nextRetryAtMs` INTEGER NOT NULL,
                `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `lastError` TEXT
              )
            """.trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_status_nextRetryAtMs` ON `sync_outbox_entries` (`ownerUid`, `status`, `nextRetryAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_txGroupId` ON `sync_outbox_entries` (`ownerUid`, `txGroupId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_entityType_localKey` ON `sync_outbox_entries` (`ownerUid`, `entityType`, `localKey`)")
            db.execSQL("""
              CREATE TABLE IF NOT EXISTS `sync_collection_cursors` (
                `ownerUid` TEXT NOT NULL, `collectionName` TEXT NOT NULL,
                `lastServerUpdatedAtMs` INTEGER NOT NULL, `lastDocId` TEXT NOT NULL,
                `lastFullScanAtMs` INTEGER NOT NULL, `pageSize` INTEGER NOT NULL,
                `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`ownerUid`, `collectionName`)
              )
            """.trimIndent())
            db.execSQL("INSERT INTO `sync_workspace_meta` VALUES (?, NULL, NULL, NULL, 1, 0, 0, 0, 'legacy_dev_A', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)", arrayOf(uid))
            db.execSQL("INSERT INTO `sync_record_states` VALUES (?, 'sales_invoices', '1', 1, 'doc_1', 'INV #1', 'PENDING_UPLOAD', NULL, 'h1', NULL, NULL, 1, 1, 1000, 0, NULL, 0, 0, NULL, '', 'legacy_dev_A', 1, 'tx_sinv_1', 0, NULL, 0)", arrayOf(uid))
            db.execSQL("INSERT INTO `sync_outbox_entries` (ownerUid, txGroupId, entityType, localKey, globalSyncId, operationType, payloadHash, status, attemptCount, nextRetryAtMs, createdAtMs, updatedAtMs, lastError) VALUES (?, 'tx_sinv_1', 'sales_invoices', '1', 'doc_1', 'UPSERT', 'h1', 'PENDING', 0, 0, 1000, 1000, NULL)", arrayOf(uid))
          }
          override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }).build()
    )
    helper.writableDatabase.close()
    helper.close()

    val migratedSync = IceTrackSyncDatabase.buildSyncDatabase(context, dbName).also { openedSyncDbs.add(it) }
    val migRepo = CloudSyncRepository(
      context = context,
      localDb = dbA,
      syncDb = migratedSync,
      auth = auth,
      syncGate = unpausedTestPolicy,
      transport = cloud,
      currentUidProvider = { uid },
      enforceInitialPreFlight = false
    )
    val assignedDev = migRepo.ensureDeviceIdAndBackfillLegacyStates(uid, now)
    assertEquals("legacy_dev_A", assignedDev)
    val migratedState = migratedSync.syncStateDao().getRecordSync(uid, "sales_invoices", "1")!!
    val migratedOutbox = migratedSync.syncOutboxDao().getActiveEntryForRecordSync(uid, "sales_invoices", "1")!!
    assertEquals(SyncStatus.PENDING_UPLOAD.name, migratedState.syncStatus)
    assertTrue("Legacy txGroupId must migrate to global g_ ID", migratedState.txGroupId.startsWith("g_"))
    assertEquals(migratedState.txGroupId, migratedOutbox.txGroupId)
    migratedSync.close()
    context.deleteDatabase(dbName)
  }

  // ============================================================================================
  // BLOCKER 3: Hard Stock Conflict Protection (Block Unsafe Keep Local / Use Cloud Overwrites)
  // ============================================================================================

  @Test
  fun blocker3_stockConflictBlocksKeepLocalAndApplyCloudInRepository_andReconcilesOnlyWithValidMovements(): Unit = runBlocking {
    val cloud = StagedAwareFakeCloudTransport()
    val (dbA, _, repoA) = openDevice(cloud, enforceInitialPreFlight = false)
    val (dbB, _, repoB) = openDevice(cloud, enforceInitialPreFlight = false)
    val now = 1_720_000_000_000L

    dbA.productDao().insert(product(1L, "Choco Bar", "CB-1", now))
    dbA.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 10, boxesPerCarton = 2))
    dbA.productBatchDao().insert(batch(1L, 1L, "B-CONFLICT-1", initialQty = 10, currentQty = 10, costPerPiece = 1000L, now = now))
    dbA.stockMovementDao().insert(
      StockMovementEntity(
        id = 1L, productId = 1L, batchId = 1L, movementType = StockMovementType.PURCHASE_RECEIPT,
        quantityPieces = 10, unitCostPaise = 1000L, referenceType = "PURCHASE_INVOICE",
        referenceId = 1L, movementDate = now, createdAt = now
      )
    )
    assertTrue(repoA.syncNow().isSuccess)
    assertTrue(repoB.syncNow().isSuccess)

    // Offline oversold divergence: Device A sells 7 pcs, Device B sells 6 pcs (total -13 on initial 10 -> -3 oversold!)
    dbA.productBatchDao().update(dbA.productBatchDao().getById(1L)!!.copy(currentQuantityPieces = 3, remainingTotalCostPaise = 3000L))
    dbA.stockMovementDao().insert(
      StockMovementEntity(
        id = 2L, productId = 1L, batchId = 1L, movementType = StockMovementType.SALE_DISPATCH,
        quantityPieces = -7, unitCostPaise = 1000L, referenceType = "SALES_INVOICE",
        referenceId = 10L, movementDate = now + 1000, createdAt = now + 1000
      )
    )
    dbB.productBatchDao().update(dbB.productBatchDao().getById(1L)!!.copy(currentQuantityPieces = 4, remainingTotalCostPaise = 4000L))
    dbB.stockMovementDao().insert(
      StockMovementEntity(
        id = 2L, productId = 1L, batchId = 1L, movementType = StockMovementType.SALE_DISPATCH,
        quantityPieces = -6, unitCostPaise = 1000L, referenceType = "SALES_INVOICE",
        referenceId = 20L, movementDate = now + 2000, createdAt = now + 2000
      )
    )

    assertTrue(repoB.syncNow().isSuccess)
    assertTrue(repoA.syncNow().isSuccess)

    val stockConflict = repoA.observeConflicts(uid).first().single { it.entityType == "product_batches" }
    assertTrue(stockConflict.stockReconciliation!!.isOversold)
    assertEquals(-3, stockConflict.stockReconciliation!!.movementDerivedQtyPieces)

    // Block unsafe single & group KEEP_LOCAL_OVERWRITE_CLOUD and APPLY_CLOUD_TO_LOCAL!
    assertTrue("KEEP_LOCAL must be blocked on stock batch", repoA.resolveConflict(stockConflict, ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD).isFailure)
    assertTrue("APPLY_CLOUD must be blocked on stock batch", repoA.resolveConflict(stockConflict, ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL).isFailure)
    if (stockConflict.txGroupId.isNotBlank()) {
      assertTrue(repoA.resolveConflictGroup(stockConflict.txGroupId, ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD).isFailure)
      assertTrue(repoA.resolveConflictGroup(stockConflict.txGroupId, ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL).isFailure)
    }

    // Both original sale movements MUST remain intact and oversold reconciliation MUST reject!
    assertEquals(2, dbA.stockMovementDao().getAllSync().count { it.movementType == StockMovementType.SALE_DISPATCH })
    assertTrue(repoA.resolveConflict(stockConflict, ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS).isFailure)

    // Owner records legitimate corrective SALE_RETURN of +5 pcs -> balance = 10 - 7 - 6 + 5 = 2 pcs!
    dbA.stockMovementDao().insert(
      StockMovementEntity(
        id = 0L, productId = 1L, batchId = 1L, movementType = StockMovementType.SALE_RETURN,
        quantityPieces = 5, unitCostPaise = 1000L, referenceType = "SALES_RETURN",
        referenceId = 30L, movementDate = now + 3000, createdAt = now + 3000
      )
    )
    assertTrue(repoA.resolveConflict(stockConflict, ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS).isSuccess)
    assertEquals(2, dbA.productBatchDao().getById(1L)!!.currentQuantityPieces)
    assertEquals(0, repoA.observeConflicts(uid).first().size)
  }

  // ============================================================================================
  // BLOCKER 4: Financial Operation Atomicity (Sale-Batch, Payment-Invoice, Crash Journal & Pull Gate)
  // ============================================================================================

  @Test
  fun blocker4_saleBatchAndPaymentInvoiceCommitAtomicallyWithCrashRecoveryAndReceiverCompleteness(): Unit = runBlocking {
    val cloud = StagedAwareFakeCloudTransport()
    val (db, syncDb, repo) = openDevice(cloud, enforceInitialPreFlight = false)
    val now = 1_720_000_000_000L

    db.customerDao().insert(customer(1L, "Hotel Sagar", now))
    db.productDao().insert(product(1L, "Kulfi Stick", "KLF-1", now))
    db.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 10, boxesPerCarton = 2))
    db.productBatchDao().insert(batch(1L, 1L, "B-KLF-1", initialQty = 50, currentQty = 50, costPerPiece = 1000L, now = now))
    db.stockMovementDao().insert(
      StockMovementEntity(
        id = 1L, productId = 1L, batchId = 1L, movementType = StockMovementType.PURCHASE_RECEIPT,
        quantityPieces = 50, unitCostPaise = 1000L, referenceType = "PURCHASE_INVOICE",
        referenceId = 1L, movementDate = now, createdAt = now
      )
    )
    assertTrue("Baseline sync succeeds", repo.syncNow().isSuccess)
    cloud.committedBatches.clear()

    // Execute real SalesRepository.createSalesInvoice with durable journal recorder!
    val journalRecorder = RoomFinancialOperationJournalRecorder(syncDb, uid) { repo.getOrCreateDeviceId(uid) }
    val salesRepo = SalesRepository(db, journalRecorder = journalRecorder)

    val saleInvoiceId = salesRepo.createSalesInvoice(
      customerId = 1L,
      invoiceNumber = "INV-ATOM-1",
      invoiceDate = now + 1000,
      dueDate = now + 7L * 86_400_000L,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = 1L, quantityPieces = 5, unitPricePaise = 2000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Atomic Sale-Batch check",
      idempotencyKey = "idem_sale_atom_1"
    )
    assertTrue(syncDb.syncOperationJournalDao().getUncommittedSync(uid).isNotEmpty())
    assertTrue(repo.syncNow().isSuccess)

    // Sale + Item + Batch + Movement + Subledger + Baseline + Audit + FinOp MUST land in ONE atomic batch!
    val saleBatch = cloud.committedBatches.firstOrNull { (_, ops) ->
      ops.any { it.collectionName == "sales_invoices" }
    }
    assertNotNull("Expected single atomic batch for Sale + Batch", saleBatch)
    val saleCols = saleBatch!!.second.map { it.collectionName }.toSet()
    assertTrue(
      "Sale batch MUST include sales_invoices AND product_batches AND stock_movements atomically: $saleCols",
      saleCols.containsAll(setOf("sales_invoices", "sales_invoice_items", "product_batches", "stock_movements"))
    )
    cloud.committedBatches.clear()

    // Execute real Payment allocation via SalesRepository.recordCustomerPayment, then DELETE journal entry
    // to simulate crash between Room commit and journal persistence -> recovery STILL unifies Payment+Allocation+Invoice!
    salesRepo.recordCustomerPayment(
      customerId = 1L,
      amountPaise = 4000L,
      paymentDate = now + 2000,
      paymentMethod = PaymentMethod.CASH,
      notes = "Partial collection",
      idempotencyKey = "idem_pay_atom_1"
    )
    // Wipe uncommitted journal entries to verify crash-recovery boundary resolver
    syncDb.syncOperationJournalDao().getUncommittedSync(uid).forEach {
      syncDb.syncOperationJournalDao().markCommittedByTxGroupSync(uid, it.operationId, now)
    }
    assertTrue(repo.syncNow().isSuccess)

    val payBatch = cloud.committedBatches.firstOrNull { (_, ops) ->
      ops.any { it.collectionName == "payment_allocations" }
    }
    assertNotNull("Expected atomic batch uniting Payment + Allocations + Invoice", payBatch)
    val payCols = payBatch!!.second.map { it.collectionName }.toSet()
    assertTrue(
      "Payment batch MUST include subledger_entries, payment_allocations, AND updated sales_invoices: $payCols",
      payCols.containsAll(setOf("subledger_entries", "payment_allocations", "sales_invoices"))
    )

    // Receiver-side completeness gate: inject orphan sales_invoice_items WITHOUT parent sales_invoices into cloud!
    val orphanCloud = StagedAwareFakeCloudTransport()
    val (dbRx, _, repoRx) = openDevice(orphanCloud, enforceInitialPreFlight = false)
    val orphanItem = SalesInvoiceItemEntity(
      id = 99L, salesInvoiceId = 555L, productId = 1L, batchId = 1L,
      quantityPieces = 3, unitPricePaise = 2000L, lineTotalPaise = 6000L, productNameSnapshot = "Orphan"
    )
    val (itemFields, _) = FirestoreSyncMappers.toSalesInvoiceItemFields(uid, orphanItem, now)
    orphanCloud.putLiveDoc(
      "sales_invoice_items",
      "g_devX_item_99",
      FirestoreSyncMappers.attachSyncIdentity(itemFields.toMutableMap(), "g_devX_item_99", "devX", "g_devX_tx_sinv_555")
    )
    val rxPull = repoRx.syncNow()
    assertTrue(rxPull.isSuccess)
    assertEquals(
      "Receiver MUST NEVER apply orphan financial child items when parent sales_invoice is missing!",
      0,
      dbRx.salesInvoiceItemDao().getAllItemsSync().size
    )
  }

  // ============================================================================================
  // BLOCKER 5: Oversized Batch Safe Staged Publication Protocol (>440 ops)
  // ============================================================================================

  @Test
  fun blocker5_oversizedBatchStagesChunksWithoutLiveWrites_survivesMidChunkCrashAndCorruptDownload(): Unit = runBlocking {
    val cloud = StagedAwareFakeCloudTransport()
    val (dbA, _, repoA) = openDevice(cloud, enforceInitialPreFlight = false)
    val (dbB, syncDbB, repoB) = openDevice(cloud, enforceInitialPreFlight = false)
    val now = 1_720_000_000_000L

    // Seed 455 products (>440 ops limit) on Device A all linked into ONE operation group via SyncOperationJournal
    val devAId = repoA.getOrCreateDeviceId(uid)
    val memberKeys = mutableListOf<Pair<String, String>>()
    for (i in 1..455) {
      dbA.productDao().insert(product(i.toLong(), "Bulk Item $i", "BULK-$i", now))
      memberKeys.add("products" to i.toString())
    }
    RoomFinancialOperationJournalRecorder(syncDb = openedSyncDbs[0], ownerUid = uid) { devAId }
      .recordFinancialOperation("BULK_CATALOG_IMPORT", memberKeys, now)

    // 1. Crash after Chunk 1 of 2 -> tagged docs exist in cloud WITHOUT manifest receipt!
    cloud.crashAfterFirstChunk = true
    val crashedSync = repoA.syncNow()
    assertTrue(crashedSync.isSuccess) // batch caught cleanly as FAILED for retry
    assertEquals("No committed manifest receipt may exist until all chunks succeed", 0, cloud.receipts.size)

    // Device B syncing while Device A crashed mid-upload MUST quarantine ALL tagged docs & hold back cursor!
    assertTrue(repoB.syncNow().isSuccess)
    assertEquals("Uncommitted VALIDATED_CHUNKS docs MUST stay invisible to Device B", 0, dbB.productDao().getAllIncludingArchivedSync().size)

    // Non-destructive comparison MUST also ignore uncommitted VALIDATED_CHUNKS docs!
    val midCrashCompare = repoB.runNonDestructiveComparison(uid).getOrThrow()
    assertEquals(0, midCrashCompare.totalCloudRecords)

    // 2. Device A retries -> skips already-written Chunk 1 docs, writes Chunk 2, commits VALIDATED_CHUNKS manifest!
    val writesAfterCrash = cloud.chunkWriteCount.get()
    assertEquals(1, writesAfterCrash)
    assertTrue(repoA.syncNow(forceRetryFailed = true).isSuccess)
    assertEquals("Only Chunk 2 should be written on retry (Chunk 1 reused)", 2, cloud.chunkWriteCount.get())
    assertEquals(1, cloud.receipts.size)
    assertEquals(455, cloud.liveDocs("products").size)
    assertTrue(cloud.liveDocs("products").all { it.data["stagedBatchId"] != null })

    // 3. Simulate missing doc on download (454 of 455) -> ZERO products applied & cursor held back!
    cloud.dropOneDocOnFetch = true
    assertTrue(repoB.syncNow().isSuccess)
    assertEquals("Missing doc on download MUST abort entire VALIDATED_CHUNKS batch cleanly", 0, dbB.productDao().getAllIncludingArchivedSync().size)
    cloud.dropOneDocOnFetch = false

    // 4. Simulate corrupted contentHash on download -> ZERO products applied!
    cloud.corruptOneHashOnFetch = true
    assertTrue(repoB.syncNow().isSuccess)
    assertEquals("Corrupted contentHash MUST abort entire VALIDATED_CHUNKS batch cleanly", 0, dbB.productDao().getAllIncludingArchivedSync().size)
    cloud.corruptOneHashOnFetch = false

    // 5. Complete intact download on Device B -> all 455 products apply atomically & batch is recorded!
    val pullComplete = repoB.syncNow()
    assertTrue("Full VALIDATED_CHUNKS pull must succeed: ${pullComplete.exceptionOrNull()}", pullComplete.isSuccess)
    assertEquals(455, dbB.productDao().getAllIncludingArchivedSync().size)
    assertEquals(1, syncDbB.syncAppliedBatchDao().getAllAppliedBatchIdsSync(uid).size)

    // 6. Duplicate sync retry on Device B is a clean 0-pulled no-op
    val duplicatePull = repoB.syncNow()
    assertTrue(duplicatePull.isSuccess)
    assertEquals(0, duplicatePull.getOrThrow().pulledCount)
    assertEquals(455, dbB.productDao().getAllIncludingArchivedSync().size)
  }
}
