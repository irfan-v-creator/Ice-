package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.local.PreMigrationRecoveryManager
import com.example.data.local.entity.*
import com.example.data.remote.FirestoreSyncMappers
import com.example.data.sync.*
import com.example.domain.engine.SyncStatus
import com.example.domain.model.*
import com.example.session.SessionMutationGate
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudSyncFinalAuditVerificationTest {

  private lateinit var context: Context
  private lateinit var auth: FirebaseAuth
  private val uid = "owner_final_audit_uid_001"
  private val openedDbs = mutableListOf<IceTrackDatabase>()
  private val openedSyncDbs = mutableListOf<IceTrackSyncDatabase>()

  private val testAllowSyncPolicy = object : CloudSyncSafetyPolicy {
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

  private class AuditFakeCloudTransport : CloudSyncTransport {
    private val clock = AtomicLong(10_000_000L)
    private val collections = ConcurrentHashMap<String, ConcurrentHashMap<String, RemoteDocSnapshot>>()
    val receipts = ConcurrentHashMap<String, Map<String, Any>>()
    val committedBatches = mutableListOf<Pair<String, List<SyncBatchOp>>>()
    val fullScanCounts = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile var failHasBatchReceiptWith: Exception? = null
    @Volatile var deleteAnchorAfterFirstPage: Pair<String, String>? = null
    private val anchorDeleted = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun col(name: String) = collections.computeIfAbsent(name) { ConcurrentHashMap() }

    fun putRemoteDoc(collectionName: String, docId: String, data: Map<String, Any?>, serverTsMs: Long) {
      col(collectionName)[docId] = RemoteDocSnapshot(docId, data, serverTsMs)
    }

    fun getRemoteDoc(collectionName: String, docId: String): RemoteDocSnapshot? = col(collectionName)[docId]

    private fun cleanServerValue(v: Any): Any = if (v is FieldValue) clock.get() else v

    override suspend fun getWorkspaceInfo(uid: String): RemoteWorkspaceInfo =
      RemoteWorkspaceInfo(exists = true, schemaVersion = 6)

    override suspend fun ensureWorkspace(uid: String, createMap: Map<String, Any>, updateMap: Map<String, Any>) = Unit

    override suspend fun fetchCollectionPage(
      uid: String,
      collectionName: String,
      afterServerUpdatedAtMs: Long,
      startAfterDocId: String?,
      pageSize: Int,
      startAfterServerUpdatedAtMs: Long?
    ): RemotePageResult {
      if (afterServerUpdatedAtMs == 0L && startAfterDocId == null) {
        fullScanCounts.computeIfAbsent(collectionName) { AtomicInteger(0) }.incrementAndGet()
      }

      val sorted = if (afterServerUpdatedAtMs > 0L) {
        val safeFloor = (afterServerUpdatedAtMs - CloudSyncTransport.CURSOR_SAFETY_OVERLAP_MS).coerceAtLeast(1L)
        col(collectionName).values
          .filter { it.serverUpdatedAtMs >= safeFloor }
          .sortedWith(compareBy<RemoteDocSnapshot> { it.serverUpdatedAtMs }.thenBy { it.docId })
      } else {
        col(collectionName).values.sortedBy { it.docId }
      }

      val startIdx = if (startAfterDocId.isNullOrBlank()) {
        0
      } else {
        val anchorPos = sorted.indexOfFirst { it.docId == startAfterDocId }
        if (anchorPos >= 0) {
          anchorPos + 1
        } else if (afterServerUpdatedAtMs > 0L && startAfterServerUpdatedAtMs != null) {
          sorted.indexOfFirst {
            it.serverUpdatedAtMs > startAfterServerUpdatedAtMs ||
              (it.serverUpdatedAtMs == startAfterServerUpdatedAtMs && it.docId > startAfterDocId)
          }.let { if (it >= 0) it else sorted.size }
        } else {
          sorted.indexOfFirst { it.docId > startAfterDocId }.let { if (it >= 0) it else sorted.size }
        }
      }

      val slice = if (startIdx < sorted.size) {
        sorted.subList(startIdx, minOf(startIdx + pageSize, sorted.size))
      } else {
        emptyList()
      }
      val hasMore = (startIdx + slice.size) < sorted.size
      val nextCursor = if (hasMore) slice.lastOrNull()?.docId else null
      val nextCursorTs = if (hasMore) slice.lastOrNull()?.serverUpdatedAtMs else null
      val maxTs = slice.maxOfOrNull { it.serverUpdatedAtMs } ?: afterServerUpdatedAtMs

      // Optional mid-pagination anchor deletion simulation
      val target = deleteAnchorAfterFirstPage
      if (target != null && target.first == collectionName && nextCursor == target.second && anchorDeleted.compareAndSet(false, true)) {
        col(collectionName).remove(target.second)
      }

      return RemotePageResult(
        docs = slice,
        nextCursorDocId = nextCursor,
        maxServerUpdatedAtMs = maxTs,
        hasMore = hasMore,
        nextCursorServerUpdatedAtMs = nextCursorTs
      )
    }

    override suspend fun getDocument(uid: String, collectionName: String, docId: String): RemoteDocSnapshot? =
      col(collectionName)[docId]

    override suspend fun hasBatchReceipt(uid: String, batchId: String): Boolean {
      failHasBatchReceiptWith?.let { throw it }
      return receipts.containsKey(batchId)
    }

    override suspend fun commitAtomicBatch(
      uid: String,
      batchId: String,
      txGroupId: String,
      originDeviceId: String,
      ops: List<SyncBatchOp>,
      committedAtEpochMs: Long
    ) {
      val serverTs = clock.addAndGet(100L)
      for (op in ops) {
        val targetCol = col(op.collectionName)
        when (op) {
          is SyncBatchOp.SetDoc -> {
            val cleaned = op.data.mapValues { (_, v) -> cleanServerValue(v) }
            targetCol[op.docId] = RemoteDocSnapshot(op.docId, cleaned, serverTs)
          }
          is SyncBatchOp.UpdateDoc -> {
            val existing = targetCol[op.docId]?.data?.toMutableMap() ?: mutableMapOf()
            op.data.forEach { (k, v) -> existing[k] = cleanServerValue(v) }
            targetCol[op.docId] = RemoteDocSnapshot(op.docId, existing, serverTs)
          }
          is SyncBatchOp.DeleteDoc -> {
            targetCol.remove(op.docId)
          }
        }
      }
      receipts[batchId] = mapOf(
        "batchId" to batchId,
        "txGroupId" to txGroupId,
        "originDeviceId" to originDeviceId,
        "operationCount" to ops.size
      )
      committedBatches.add(batchId to ops)
    }
  }

  private fun makeCustomer(id: Long, shopName: String, now: Long) = CustomerEntity(
    id = id,
    shopName = shopName,
    ownerName = "Owner $id",
    phoneNumber = "98765432$id",
    address = "Main Street $id",
    createdAt = now
  )

  private fun makeProduct(id: Long, name: String, now: Long) = ProductEntity(
    id = id,
    name = name,
    sku = "SKU-$id",
    category = "Ice Cream",
    defaultPurchasePricePaise = 15_00L,
    defaultSellingPricePaise = 25_00L,
    minStockLevelPieces = 10,
    createdAt = now
  )

  private fun makeSalesInvoice(id: Long, number: String, customerId: Long, totalPaise: Long, now: Long) =
    SalesInvoiceEntity(
      id = id,
      invoiceNumber = number,
      customerId = customerId,
      invoiceDate = now,
      dueDate = now + 7L * 86_400_000L,
      totalAmountPaise = totalPaise,
      paidAmountPaise = totalPaise,
      paymentStatus = PaymentStatus.PAID,
      createdAt = now,
      updatedAt = now
    )

  private fun sha256File(file: File): String =
    MessageDigest.getInstance("SHA-256")
      .digest(file.readBytes())
      .joinToString("") { "%02x".format(it) }

  @Before
  fun setup() {
    context = ApplicationProvider.getApplicationContext()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(
        context,
        FirebaseOptions.Builder()
          .setApplicationId("1:1234567890:android:auditverification")
          .setApiKey("AIzaSyFakeKeyForLocalJvmAuditTests12345")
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
  }

  private fun openPair(
    cloud: CloudSyncTransport,
    policy: CloudSyncSafetyPolicy = testAllowSyncPolicy,
    pageSize: Int = 50,
    enforceInitialPreFlight: Boolean = false
  ): Triple<IceTrackDatabase, IceTrackSyncDatabase, CloudSyncRepository> {
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    val syncDb = Room.inMemoryDatabaseBuilder(context, IceTrackSyncDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    openedDbs.add(db)
    openedSyncDbs.add(syncDb)
    val repo = CloudSyncRepository(
      context = context,
      localDb = db,
      syncDb = syncDb,
      auth = auth,
      syncGate = policy,
      transport = cloud,
      pullPageSize = pageSize,
      currentUidProvider = { uid },
      enforceInitialPreFlight = enforceInitialPreFlight
    )
    return Triple(db, syncDb, repo)
  }

  @Test
  fun productionSafetyGateRemainsPaused() {
    assertTrue(
      "CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED MUST stay true before explicit activation authorization",
      CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED
    )
    assertTrue(CloudSyncSafetyGate.isPhase1SyncPaused)
  }

  @Test
  fun interruptedStagingRecovery_reconstructsUnifiedTxGroupIdAcrossReturnNoteRefundAuditAndOperation(): Unit = runBlocking {
    val cloud = AuditFakeCloudTransport()
    val (db, syncDb, repo) = openPair(cloud)
    val now = 1_710_000_000_000L

    db.customerDao().insert(makeCustomer(1L, "Kochi Mart", now))
    db.salesInvoiceDao().insert(makeSalesInvoice(10L, "SI-0010", 1L, 500_00L, now))
    db.salesReturnDao().insertReturn(
      SalesReturnEntity(
        id = 7L, returnNumber = "SR-0007", salesInvoiceId = 10L, customerId = 1L, returnDate = now,
        totalReturnAmountPaise = 200_00L, settlementType = ReturnSettlementType.CREDIT_NOTE,
        creditNoteId = 3L, refundRecordId = 4L, subledgerEntryId = 5L, reason = "Damaged pack", createdAt = now
      )
    )
    db.creditDebitNoteDao().insert(
      CreditDebitNoteEntity(
        id = 3L, noteNumber = "CN-0003", noteType = CreditDebitNoteType.CREDIT_NOTE, partyType = PartyType.CUSTOMER,
        partyId = 1L, linkedInvoiceId = 10L, linkedReturnId = 7L, amountPaise = 200_00L,
        appliedAmountPaise = 0L, reason = "Return credit", subledgerEntryId = 5L,
        issueDate = now, createdAt = now, updatedAt = now
      )
    )
    db.refundRecordDao().insert(
      RefundRecordEntity(
        id = 4L, partyType = PartyType.CUSTOMER, partyId = 1L, sourceType = RefundSourceType.SALES_RETURN,
        sourceId = 7L, amountPaise = 200_00L, paymentMethod = PaymentMethod.CASH,
        reason = "Return refund", subledgerEntryId = 5L, recordedAt = now
      )
    )
    db.subledgerDao().insert(
      SubledgerEntryEntity(
        id = 5L, partyType = PartyType.CUSTOMER, partyId = 1L,
        entryType = SubledgerEntryType.CREDIT_NOTE, referenceType = "SALES_RETURN",
        referenceId = 7L, debitPaise = 0L, creditPaise = 200_00L, entryDate = now, createdAt = now
      )
    )
    db.financialAuditLogDao().insert(
      FinancialAuditLogEntity(
        id = 6L, operationType = AuditOperationType.SALES_RETURN, entityType = "SALES_RETURN",
        entityId = 7L, relatedPartyType = PartyType.CUSTOMER, relatedPartyId = 1L,
        reason = "Return audit", createdAt = now
      )
    )
    db.financialAdjustmentEventDao().insert(
      FinancialAdjustmentEventEntity(
        id = 8L, eventType = FinancialAdjustmentEventType.SALE_RETURN, sourceEntityType = "SALES_RETURN",
        sourceEntityId = 7L, relatedPartyType = PartyType.CUSTOMER, relatedPartyId = 1L,
        effectiveDate = now, originalTransactionDate = now, revenueDeltaPaise = -200_00L,
        reason = "Return revenue adjustment", createdAt = now
      )
    )
    db.financialOperationDao().insert(
      FinancialOperationEntity(
        id = 9L, operationScope = FinancialOperationScope.CREATE_SALES_RETURN,
        idempotencyKey = "sr_idem_7", payloadHash = "abc123",
        resultEntityType = "SALES_RETURN", resultEntityId = 7L, createdAt = now
      )
    )

    // Simulate crash right after business DB commit (Sync DB is completely empty!)
    assertTrue(syncDb.syncOutboxDao().getUncommittedEntriesSync(uid).isEmpty())

    // Restart recovery stages all rows from Business DB into Sync DB and syncs them atomically
    val res = repo.syncNow()
    assertTrue("Sync after interrupted staging must succeed: ${res.exceptionOrNull()}", res.isSuccess)

    // Verify all 7 linked sales-return records share the EXACT same deterministic GLOBALLY UNIQUE txGroupId
    val states = syncDb.syncStateDao().getAllForUserSync(uid)
      .associateBy { "${it.entityType}:${it.localKey}" }
    val deviceId = syncDb.syncStateDao().getWorkspaceMetaSync(uid)!!.deviceId
    val expectedTxGroup = SyncIdentityGenerator.globalTxGroupId(deviceId, "tx_sret_7")
    assertTrue("Global txGroupId must carry device prefix g_", expectedTxGroup.startsWith("g_"))
    assertEquals(expectedTxGroup, states["sales_returns:7"]?.txGroupId)
    assertEquals(expectedTxGroup, states["credit_debit_notes:3"]?.txGroupId)
    assertEquals(expectedTxGroup, states["refund_records:4"]?.txGroupId)
    assertEquals(expectedTxGroup, states["subledger_entries:5"]?.txGroupId)
    assertEquals(expectedTxGroup, states["financial_audit_logs:6"]?.txGroupId)
    assertEquals(expectedTxGroup, states["financial_adjustment_events:8"]?.txGroupId)
    assertEquals(expectedTxGroup, states["financial_operations:9"]?.txGroupId)

    // And verify they were committed together in ONE atomic batch!
    val returnBatch = cloud.committedBatches.firstOrNull { (_, ops) ->
      ops.any { it.collectionName == "sales_returns" }
    }
    assertNotNull("Expected atomic batch for sales return group", returnBatch)
    val collectionsInBatch = returnBatch!!.second.map { it.collectionName }.toSet()
    assertTrue(collectionsInBatch.containsAll(setOf(
      "sales_returns", "credit_debit_notes", "refund_records",
      "subledger_entries", "financial_audit_logs", "financial_adjustment_events", "financial_operations"
    )))
  }

  @Test
  fun hasBatchReceiptFailure_propagatesAndPreventsDuplicateCommit(): Unit = runBlocking {
    val cloud = AuditFakeCloudTransport()
    val (db, syncDb, repo) = openPair(cloud)
    val now = 1_710_000_000_000L

    db.customerDao().insert(makeCustomer(1L, "Safe Receipt Shop", now))
    cloud.failHasBatchReceiptWith = FirebaseFirestoreException(
      "Transient network error checking receipt",
      FirebaseFirestoreException.Code.UNAVAILABLE
    )

    val firstAttempt = repo.syncNow()
    assertTrue("Sync call returns summary with failed batch tracked", firstAttempt.isSuccess)
    assertEquals("Batch MUST NOT commit when hasBatchReceipt throws!", 0, cloud.committedBatches.size)
    val failedState = syncDb.syncStateDao().getRecordSync(uid, "customers", "1")
    assertEquals(SyncStatus.FAILED.name, failedState?.syncStatus)

    // Once network recovers, retry commits cleanly ONCE
    cloud.failHasBatchReceiptWith = null
    val secondAttempt = repo.syncNow(forceRetryFailed = true)
    assertTrue(secondAttempt.isSuccess)
    assertEquals(1, cloud.committedBatches.size)
    assertEquals(SyncStatus.SYNCED.name, syncDb.syncStateDao().getRecordSync(uid, "customers", "1")?.syncStatus)
  }

  @Test
  fun cursorPagination_handlesEqualTimestampsDeletedAnchorAndPeriodicFullReconciliation(): Unit = runBlocking {
    val cloud = AuditFakeCloudTransport()
    val (db, syncDb, repo) = openPair(cloud, pageSize = 2)
    val now = 1_710_000_000_000L

    // Seed 5 remote customers with IDENTICAL serverUpdatedAtMs = 5_000_000L
    val identicalTs = 5_000_000L
    for (i in 1..5) {
      val c = makeCustomer(i.toLong(), "EqualTs Cust $i", now)
      val (fields, _) = FirestoreSyncMappers.toCustomerFields(uid, c, now)
      val payload = FirestoreSyncMappers.attachSyncIdentity(
        fields.toMutableMap(), "g_cust_$i", "dev_other", "cust_$i"
      )
      cloud.putRemoteDoc("customers", "g_cust_$i", payload, identicalTs)
    }

    // Delete the page-1 anchor doc (`g_cust_2`) mid-pagination!
    cloud.deleteAnchorAfterFirstPage = "customers" to "g_cust_2"

    val sync1 = repo.syncNow()
    assertTrue("First sync must succeed even with deleted anchor: ${sync1.exceptionOrNull()}", sync1.isSuccess)
    val localCustomers = db.customerDao().getAllIncludingArchivedSync()
    assertEquals("All 5 equal-timestamp customers must be pulled without skip or restart loop", 5, localCustomers.size)

    // Now inject a delayed remote customer with an OLD server timestamp far below cursor - 60s
    val delayedCust = makeCustomer(6L, "Delayed Cust 6", now)
    val (dFields, _) = FirestoreSyncMappers.toCustomerFields(uid, delayedCust, now)
    val dPayload = FirestoreSyncMappers.attachSyncIdentity(
      dFields.toMutableMap(), "g_cust_6", "dev_other", "cust_6"
    )
    cloud.putRemoteDoc("customers", "g_cust_6", dPayload, identicalTs - 300_000L) // 5 minutes older!

    // Normal incremental sync won't see a 5-min-older doc
    repo.syncNow()
    assertEquals(5, db.customerDao().getAllIncludingArchivedSync().size)

    // Expire lastFullScanAtMs (>24h ago) so periodic full reconciliation triggers automatically!
    val cursor = syncDb.syncCollectionCursorDao().getCursorSync(uid, "customers")!!
    syncDb.syncCollectionCursorDao().upsert(
      cursor.copy(lastFullScanAtMs = System.currentTimeMillis() - CloudSyncTransport.FULL_RECONCILIATION_INTERVAL_MS - 1_000L)
    )
    val sync3 = repo.syncNow()
    assertTrue(sync3.isSuccess)
    assertEquals(
      "Periodic 24h full reconciliation MUST catch delayed remote docs missed by incremental window",
      6,
      db.customerDao().getAllIncludingArchivedSync().size
    )
  }

  @Test
  fun twoPassBidirectionalFkRemap_andPulledUpdatePreservesRemappedParentFk_andTombstoneParity(): Unit = runBlocking {
    val cloud = AuditFakeCloudTransport()
    val (dbA, syncDbA, repoA) = openPair(cloud)
    val (dbB, _, repoB) = openPair(cloud)
    val now = 1_710_000_000_000L

    // Device A creates local records with id = 1 across Customer, SalesInvoice, SalesReturn, Note, Refund, Subledger, Product, Price
    dbA.customerDao().insert(makeCustomer(1L, "DeviceA Customer", now))
    dbA.salesInvoiceDao().insert(makeSalesInvoice(1L, "SI-A-1", 1L, 100_00L, now))
    dbA.salesReturnDao().insertReturn(
      SalesReturnEntity(
        id = 1L, returnNumber = "SR-A-1", salesInvoiceId = 1L, customerId = 1L, returnDate = now,
        totalReturnAmountPaise = 50_00L, settlementType = ReturnSettlementType.CREDIT_NOTE,
        creditNoteId = 1L, refundRecordId = 1L, subledgerEntryId = 1L, reason = "A return", createdAt = now
      )
    )
    dbA.creditDebitNoteDao().insert(
      CreditDebitNoteEntity(
        id = 1L, noteNumber = "CN-A-1", noteType = CreditDebitNoteType.CREDIT_NOTE, partyType = PartyType.CUSTOMER,
        partyId = 1L, linkedInvoiceId = 1L, linkedReturnId = 1L, amountPaise = 50_00L,
        appliedAmountPaise = 0L, reason = "A note", subledgerEntryId = 1L, issueDate = now, createdAt = now, updatedAt = now
      )
    )
    dbA.refundRecordDao().insert(
      RefundRecordEntity(
        id = 1L, partyType = PartyType.CUSTOMER, partyId = 1L, sourceType = RefundSourceType.SALES_RETURN,
        sourceId = 1L, amountPaise = 50_00L, paymentMethod = PaymentMethod.CASH,
        reason = "A refund", subledgerEntryId = 1L, recordedAt = now
      )
    )
    dbA.subledgerDao().insert(
      SubledgerEntryEntity(
        id = 1L, partyType = PartyType.CUSTOMER, partyId = 1L, entryType = SubledgerEntryType.CREDIT_NOTE,
        referenceType = "SALES_RETURN", referenceId = 1L, debitPaise = 0L, creditPaise = 50_00L,
        entryDate = now, createdAt = now
      )
    )
    dbA.productDao().insert(makeProduct(1L, "Vanilla Cone", now))
    dbA.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 12, boxesPerCarton = 4))
    dbA.customerProductPriceDao().insertOrUpdate(
      CustomerProductPriceEntity(id = 1L, customerId = 1L, productId = 1L, customSellingPricePaise = 25_00L)
    )

    // Device B ALSO creates colliding id = 1 records offline and pushes to cloud first!
    dbB.customerDao().insert(makeCustomer(1L, "DeviceB Customer", now))
    dbB.salesInvoiceDao().insert(makeSalesInvoice(1L, "SI-B-1", 1L, 300_00L, now))
    dbB.salesReturnDao().insertReturn(
      SalesReturnEntity(
        id = 1L, returnNumber = "SR-B-1", salesInvoiceId = 1L, customerId = 1L, returnDate = now,
        totalReturnAmountPaise = 120_00L, settlementType = ReturnSettlementType.CREDIT_NOTE,
        creditNoteId = 1L, refundRecordId = 1L, subledgerEntryId = 1L, reason = "B return", createdAt = now
      )
    )
    dbB.creditDebitNoteDao().insert(
      CreditDebitNoteEntity(
        id = 1L, noteNumber = "CN-B-1", noteType = CreditDebitNoteType.CREDIT_NOTE, partyType = PartyType.CUSTOMER,
        partyId = 1L, linkedInvoiceId = 1L, linkedReturnId = 1L, amountPaise = 120_00L,
        appliedAmountPaise = 0L, reason = "B note", subledgerEntryId = 1L, issueDate = now, createdAt = now, updatedAt = now
      )
    )
    dbB.refundRecordDao().insert(
      RefundRecordEntity(
        id = 1L, partyType = PartyType.CUSTOMER, partyId = 1L, sourceType = RefundSourceType.SALES_RETURN,
        sourceId = 1L, amountPaise = 120_00L, paymentMethod = PaymentMethod.CASH,
        reason = "B refund", subledgerEntryId = 1L, recordedAt = now
      )
    )
    dbB.subledgerDao().insert(
      SubledgerEntryEntity(
        id = 1L, partyType = PartyType.CUSTOMER, partyId = 1L, entryType = SubledgerEntryType.CREDIT_NOTE,
        referenceType = "SALES_RETURN", referenceId = 1L, debitPaise = 0L, creditPaise = 120_00L,
        entryDate = now, createdAt = now
      )
    )
    assertTrue(repoB.syncNow().isSuccess)

    // Device A syncs -> Device B's colliding id=1 records must all remap cleanly to id=2 with ALL bidirectional FKs consistent!
    val syncARes = repoA.syncNow()
    assertTrue("Device A sync must succeed: ${syncARes.exceptionOrNull()}", syncARes.isSuccess)
    val pulledReturnB = dbA.salesReturnDao().getAllSync().first { it.returnNumber == "SR-B-1" }
    val pulledNoteB = dbA.creditDebitNoteDao().getAllSync().first { it.noteNumber == "CN-B-1" }
    val pulledRefundB = dbA.refundRecordDao().getAllSync().first { it.reason == "B refund" }
    val pulledSubB = dbA.subledgerDao().getAllEntriesSync().first { it.creditPaise == 120_00L }
    val pulledInvB = dbA.salesInvoiceDao().getAllSync().first { it.invoiceNumber == "SI-B-1" }
    val pulledCustB = dbA.customerDao().getAllIncludingArchivedSync().first { it.shopName == "DeviceB Customer" }

    assertEquals("SalesReturn.creditNoteId must point to remapped Note B", pulledNoteB.id, pulledReturnB.creditNoteId)
    assertEquals("SalesReturn.refundRecordId must point to remapped Refund B", pulledRefundB.id, pulledReturnB.refundRecordId)
    assertEquals("SalesReturn.subledgerEntryId must point to remapped Subledger B", pulledSubB.id, pulledReturnB.subledgerEntryId)
    assertEquals("CreditDebitNote.linkedReturnId must point to remapped Return B", pulledReturnB.id, pulledNoteB.linkedReturnId)
    assertEquals("RefundRecord.sourceId must point to remapped Return B", pulledReturnB.id, pulledRefundB.sourceId)
    assertEquals("SubledgerEntry.referenceId must point to remapped Return B", pulledReturnB.id, pulledSubB.referenceId)
    assertEquals("SalesInvoice B customerId must point to remapped Customer B", pulledCustB.id, pulledInvB.customerId)

    // NOW Device B edits its SalesInvoice #1 (which still has customerId=1 on Device B!) and pushes
    val updatedInvBOnB = dbB.salesInvoiceDao().getById(1L)!!.copy(
      notes = "Edited on Device B",
      revisionVersion = 2,
      updatedAt = now + 5_000L
    )
    dbB.salesInvoiceDao().update(updatedInvBOnB)
    assertTrue(repoB.syncNow().isSuccess)

    // Device A pulls the update (PULL_TO_LOCAL) -> MUST preserve remapped customerId = pulledCustB.id (2L), NOT clobber back to 1L!
    assertTrue(repoA.syncNow().isSuccess)
    val afterPullInvB = dbA.salesInvoiceDao().getById(pulledInvB.id)!!
    assertEquals("Edited on Device B", afterPullInvB.notes)
    assertEquals(
      "Pulled update to remapped record MUST preserve remapped parent customerId!",
      pulledCustB.id,
      afterPullInvB.customerId
    )

    // Tombstone payload parity: Device A deletes synced CustomerProductPrice #1 and pushes
    val priceStateBefore = syncDbA.syncStateDao().getRecordSync(uid, "customer_product_prices", "1")!!
    dbA.customerProductPriceDao().deleteById(1L)
    assertTrue(repoA.syncNow().isSuccess)
    val remoteTombstone = cloud.getRemoteDoc("customer_product_prices", priceStateBefore.cloudDocId)
    assertNotNull(remoteTombstone)
    assertEquals(true, remoteTombstone!!.data["deleted"])
    assertNotNull("Tombstone must include deletedAtEpochMs", remoteTombstone.data["deletedAtEpochMs"])
    assertNotNull("Tombstone must include localUpdatedAtMs", remoteTombstone.data["localUpdatedAtMs"])
    assertNotNull("Tombstone must include contentHash", remoteTombstone.data["contentHash"])
  }

  @Test
  fun performance_singlePassSyncScan_andFingerprintSkipsUnchangedQueueRefreshes(): Unit = runBlocking {
    val cloud = AuditFakeCloudTransport()
    val (db, _, repo) = openPair(cloud)
    val now = 1_710_000_000_000L

    db.customerDao().insert(makeCustomer(1L, "Perf Customer", now))
    assertEquals(0, repo.getLocalScanPassCount())

    // 1. syncNow() must perform ONLY ONE full 27-table scan (not two!)
    assertTrue(repo.syncNow().isSuccess)
    assertEquals("syncNow() must scan local tables ONCE, not twice", 1, repo.getLocalScanPassCount())

    // 2. Repeated refreshLocalPendingQueueSummary() with unchanged DB must skip full scan (0 extra passes)
    repo.refreshLocalPendingQueueSummary()
    repo.refreshLocalPendingQueueSummary()
    repo.refreshLocalPendingQueueSummary()
    assertEquals("Unchanged DB refreshes must be skipped via fingerprint cache", 1, repo.getLocalScanPassCount())

    // 3. Mutate local DB -> next refresh detects revision change and runs exactly 1 scan
    db.customerDao().insert(makeCustomer(2L, "Perf Customer 2", now))
    repo.refreshLocalPendingQueueSummary()
    assertEquals("DB mutation must trigger exactly 1 fresh scan pass", 2, repo.getLocalScanPassCount())
  }

  @Test
  fun preFlight_revisionAndCloudFingerprintBinding_invalidatesStaleApprovalAndVerifiesExternalExport(): Unit = runBlocking {
    val cloud = AuditFakeCloudTransport()
    val (db, syncDb, repo) = openPair(cloud, policy = CloudSyncSafetyGate)
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = CloudSyncSafetyGate)
    val now = 1_710_000_000_000L

    db.customerDao().insert(makeCustomer(1L, "PreFlight Store", now))
    val rev1 = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(db)

    // Step 1: Verified encrypted backup bound to rev1
    val backupRes = preFlight.createAndRecordVerifiedBackup(db, uid, "OwnerStrong#2026", appContext = context)
    assertTrue(backupRes.isSuccess)
    val backup = backupRes.getOrThrow()

    // External backup export verification: corrupted bytes rejected, exact bytes accepted
    val badExport = preFlight.recordVerifiedExternalBackupExport(uid, "corrupted-json".toByteArray())
    assertTrue("Corrupted external export bytes must fail SHA-256 check", badExport.isFailure)
    val goodExport = preFlight.recordVerifiedExternalBackupExport(uid, backup.encryptedEnvelopeJson.toByteArray(Charsets.UTF_8))
    assertTrue("Matching external export bytes must pass SHA-256 check", goodExport.isSuccess)

    // Step 2: Non-destructive comparison bound to rev1 + cloudStateFingerprint
    val cmp1 = preFlight.runAndRecordComparison(repo, uid).getOrThrow()
    assertTrue(cmp1.cloudStateFingerprint.isNotBlank())

    // Step 4: Owner confirmation succeeds for fresh rev1 + cmp1
    val approveRes = preFlight.recordOwnerApproval(
      uid = uid,
      ownerExplicitlyConfirmed = true,
      currentLocalDbRevision = rev1,
      latestCloudFingerprint = cmp1.cloudStateFingerprint
    )
    assertTrue(approveRes.isSuccess)
    val freshReadiness = approveRes.getOrThrow()
    assertTrue(freshReadiness.allPreFlightChecksPassed)
    assertTrue(freshReadiness.externalBackupExported)
    assertFalse(freshReadiness.backupStale)
    assertFalse(freshReadiness.comparisonStale)
    assertFalse("Production pause gate must still block live activation", freshReadiness.canActivateLiveCloudSync)

    // Mutate local Room DB -> revision changes -> approval MUST automatically invalidate!
    db.customerDao().insert(makeCustomer(2L, "New Offline Customer", now + 1000L))
    val rev2 = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(db)
    assertNotEquals("Local DB revision fingerprint must change after mutation", rev1, rev2)

    val invalidated = preFlight.invalidateStaleApprovalIfChanged(uid, rev2)
    assertTrue("Stale approval must be invalidated when local DB changes", invalidated)

    val staleReadiness = preFlight.evaluateReadiness(uid, currentLocalDbRevision = rev2)
    assertTrue("Backup must be flagged stale after local DB edit", staleReadiness.backupStale)
    assertTrue("Comparison must be flagged stale after local DB edit", staleReadiness.comparisonStale)
    assertFalse("Owner approval must no longer be valid", staleReadiness.ownerApprovalRecorded)
    assertFalse(staleReadiness.allPreFlightChecksPassed)

    // Re-confirming without refreshing backup & comparison MUST fail
    val staleConfirm = preFlight.recordOwnerApproval(uid, ownerExplicitlyConfirmed = true, currentLocalDbRevision = rev2)
    assertTrue("Approval must be rejected while backup/comparison are stale", staleConfirm.isFailure)

    // Refresh Step 1 + Step 2 on rev2, then confirm
    assertTrue(preFlight.createAndRecordVerifiedBackup(db, uid, "OwnerStrong#2026", appContext = context).isSuccess)
    val cmp2 = preFlight.runAndRecordComparison(repo, uid).getOrThrow()
    assertTrue(
      preFlight.recordOwnerApproval(uid, true, currentLocalDbRevision = rev2, latestCloudFingerprint = cmp2.cloudStateFingerprint).isSuccess
    )

    // Now mutate CLOUD state only -> cloudStateFingerprint changes -> comparison & approval become stale!
    val remoteOnly = makeCustomer(99L, "Other Device Customer", now)
    val (rFields, _) = FirestoreSyncMappers.toCustomerFields(uid, remoteOnly, now)
    cloud.putRemoteDoc("customers", "g_remote_99", rFields, 10_500_000L)
    val cmp3 = repo.runNonDestructiveComparison(uid).getOrThrow()
    assertNotEquals("Cloud state fingerprint must change when remote doc is added", cmp2.cloudStateFingerprint, cmp3.cloudStateFingerprint)

    val cloudStaleReadiness = preFlight.evaluateReadiness(
      uid = uid,
      currentLocalDbRevision = rev2,
      latestCloudFingerprint = cmp3.cloudStateFingerprint
    )
    assertTrue("Comparison must be flagged stale when cloud state changes", cloudStaleReadiness.comparisonStale)
    assertFalse("Owner approval must be invalidated when cloud state changes", cloudStaleReadiness.ownerApprovalRecorded)
    assertNotNull(cloudStaleReadiness.approvalInvalidatedReason)
  }

  @Test
  fun syncDatabase_v1ToV4Migration_preservesPendingRecords_andPreMigrationRollbackRestoresSyncDb(): Unit = runBlocking {
    val uidHash = "auditmig1234abcd"
    val dbName = "icetrack_sync_${uidHash}.db"
    context.deleteDatabase(dbName)

    // 1. Create a genuine V1 Sync SQLite database populated with a pending upload record + meta
    val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
      .name(dbName)
      .callback(object : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_record_states` (
              `ownerUid` TEXT NOT NULL,
              `entityType` TEXT NOT NULL,
              `localKey` TEXT NOT NULL,
              `localId` INTEGER NOT NULL,
              `cloudDocId` TEXT NOT NULL,
              `displayLabel` TEXT NOT NULL,
              `syncStatus` TEXT NOT NULL,
              `lastSyncedHash` TEXT,
              `currentLocalHash` TEXT NOT NULL,
              `localRevision` INTEGER NOT NULL,
              `remoteRevision` INTEGER NOT NULL,
              `localUpdatedAtMs` INTEGER NOT NULL,
              `remoteUpdatedAtMs` INTEGER NOT NULL,
              `lastSyncedAtMs` INTEGER,
              `retryCount` INTEGER NOT NULL,
              `nextRetryAtMs` INTEGER NOT NULL,
              `lastError` TEXT,
              `remoteConflictHash` TEXT,
              `remotePayloadJson` TEXT,
              PRIMARY KEY(`ownerUid`, `entityType`, `localKey`)
            )
            """.trimIndent()
          )
          db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_syncStatus` ON `sync_record_states` (`ownerUid`, `syncStatus`)")
          db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_cloudDocId` ON `sync_record_states` (`ownerUid`, `entityType`, `cloudDocId`)")
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_workspace_meta` (
              `ownerUid` TEXT NOT NULL,
              `lastSuccessfulSyncAtMs` INTEGER,
              `lastPullAtMs` INTEGER,
              `lastErrorMessage` TEXT,
              `pendingCount` INTEGER NOT NULL,
              `syncedCount` INTEGER NOT NULL,
              `conflictCount` INTEGER NOT NULL,
              `failedCount` INTEGER NOT NULL,
              PRIMARY KEY(`ownerUid`)
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            INSERT INTO sync_record_states (
              ownerUid, entityType, localKey, localId, cloudDocId, displayLabel,
              syncStatus, lastSyncedHash, currentLocalHash, localRevision, remoteRevision,
              localUpdatedAtMs, remoteUpdatedAtMs, lastSyncedAtMs, retryCount, nextRetryAtMs,
              lastError, remoteConflictHash, remotePayloadJson
            ) VALUES (
              '$uid', 'sales_invoices', '42', 42, '42', 'Invoice #42',
              'PENDING_UPLOAD', NULL, 'hash_pending_42', 1, 1,
              1700000000000, 0, NULL, 0, 0, NULL, NULL, NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            INSERT INTO sync_workspace_meta (
              ownerUid, lastSuccessfulSyncAtMs, lastPullAtMs, lastErrorMessage,
              pendingCount, syncedCount, conflictCount, failedCount
            ) VALUES ('$uid', NULL, NULL, NULL, 1, 0, 0, 0)
            """.trimIndent()
          )
        }
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      })
      .build()
    val v1Helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
    v1Helper.writableDatabase.close()
    v1Helper.close()

    // 2. Capture pre-migration WAL-checkpointed backup via PreMigrationRecoveryManager (now enabled for Sync DB!)
    val backupRes = PreMigrationRecoveryManager.prepareBackupBeforeOpenIfNeeded(
      context = context,
      uidHash = uidHash,
      dbName = dbName,
      targetVersion = IceTrackSyncDatabase.CURRENT_SYNC_SCHEMA_VERSION
    )
    assertTrue("Pre-migration Sync DB snapshot must succeed: ${backupRes.exceptionOrNull()}", backupRes.isSuccess)
    val snapshotInfo = backupRes.getOrThrow()
    assertNotNull("Pre-migration snapshot metadata must be created before V1->V4 upgrade", snapshotInfo)
    assertTrue(File(snapshotInfo!!.snapshotPath).exists())

    // 3. Migrate V1 -> V2 -> V3 -> V4 -> V5 via Room
    val migrated = Room.databaseBuilder(context, IceTrackSyncDatabase::class.java, dbName)
      .addMigrations(
        IceTrackSyncDatabase.MIGRATION_1_2,
        IceTrackSyncDatabase.MIGRATION_2_3,
        IceTrackSyncDatabase.MIGRATION_3_4,
        IceTrackSyncDatabase.MIGRATION_4_5,
        IceTrackSyncDatabase.MIGRATION_5_6
      )
      .allowMainThreadQueries()
      .build()
    openedSyncDbs.add(migrated)

    // Verify preserved V1 pending record AND all new V4 columns work cleanly!
    val preserved = migrated.syncStateDao().getRecordSync(uid, "sales_invoices", "42")
    assertNotNull("Pending V1 record must survive V1->V4 migration intact", preserved)
    assertEquals(SyncStatus.PENDING_UPLOAD.name, preserved!!.syncStatus)
    assertEquals("hash_pending_42", preserved.currentLocalHash)

    val meta = migrated.syncStateDao().getWorkspaceMetaSync(uid)
    assertNotNull(meta)
    assertNull(meta!!.preFlightLocalDbRevision)
    migrated.syncStateDao().upsertWorkspaceMeta(
      meta.copy(
        preFlightLocalDbRevision = "rev_abc",
        preFlightComparisonLocalDbRevision = "rev_abc",
        preFlightComparisonCloudFingerprint = "cloud_xyz",
        preFlightApprovedLocalDbRevision = "rev_abc",
        preFlightApprovedCloudFingerprint = "cloud_xyz",
        preFlightBackupExportedAtMs = 1_710_000_000_000L
      )
    )
    val updatedMeta = migrated.syncStateDao().getWorkspaceMetaSync(uid)!!
    assertEquals("rev_abc", updatedMeta.preFlightLocalDbRevision)
    assertEquals("cloud_xyz", updatedMeta.preFlightApprovedCloudFingerprint)
    assertEquals(1_710_000_000_000L, updatedMeta.preFlightBackupExportedAtMs)
    migrated.close()
    openedSyncDbs.remove(migrated)

    // 4. Simulate corruption of Sync DB and verify PreMigrationRecoveryManager restores the V1 snapshot cleanly!
    val liveDbFile = context.getDatabasePath(dbName)
    liveDbFile.writeBytes("CORRUPTED_SYNC_DB_BYTES".toByteArray())
    val restoreRes = PreMigrationRecoveryManager.restoreSnapshotOnFailure(
      context = context,
      expectedUidHash = uidHash,
      metadata = snapshotInfo
    )
    assertTrue("PreMigrationRecoveryManager must restore Sync DB snapshot on migration failure: ${restoreRes.exceptionOrNull()}", restoreRes.isSuccess)
    assertEquals(
      "Restored Sync DB bytes must match original SHA-256 snapshot",
      snapshotInfo.snapshotSha256,
      sha256File(liveDbFile)
    )

    context.deleteDatabase(dbName)
    File(snapshotInfo.snapshotPath).delete()
  }
}
