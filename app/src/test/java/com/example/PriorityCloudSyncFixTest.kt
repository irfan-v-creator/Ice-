package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.*
import com.example.data.sync.*
import com.example.domain.engine.CloudSyncConflictEngine
import com.example.domain.engine.ConflictResolutionStrategy
import com.example.domain.engine.SyncStatus
import com.example.domain.model.*
import com.example.service.EncryptedSafetyBackupService
import com.example.session.DrainResult
import com.example.session.SessionMutationGate
import com.example.ui.viewmodel.CloudSyncViewModel
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PriorityCloudSyncFixTest {

  private lateinit var context: Context
  private lateinit var auth: FirebaseAuth
  private val uid = "owner_priority_sync_uid_001"
  private val openedDbs = mutableListOf<IceTrackDatabase>()
  private val openedSyncDbs = mutableListOf<IceTrackSyncDatabase>()

  /**
   * Test-only policy allowing CloudSyncRepository unit tests to exercise live sync logic
   * while verifying that production [CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED]
   * stays strictly `true`.
   */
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

  /**
   * Deterministic in-memory multi-device Firestore simulator implementing [CloudSyncTransport]:
   * - Enforces atomic `WriteBatch` commits + append-only `sync_batches/{batchId}` receipts.
   * - Assigns monotonic server timestamps (`updatedAt`) for realistic incremental pagination.
   * - Supports fault injection (post-commit network drop, mid-pull pause for sign-out testing).
   */
  private class InMemoryCloudSyncTransport : CloudSyncTransport {
    private val clock = AtomicLong(1_000_000L)
    private val collections = ConcurrentHashMap<String, ConcurrentHashMap<String, RemoteDocSnapshot>>()
    val receipts = ConcurrentHashMap<String, Map<String, Any>>()
    val pageFetchCountByCollection = ConcurrentHashMap<String, AtomicInteger>()
    val commitBatchCalls = AtomicInteger(0)
    @Volatile var throwAfterNextCommit: Boolean = false
    @Volatile var onBeforeFetchPage: (suspend (collectionName: String) -> Unit)? = null
    @Volatile var workspaceInfo: RemoteWorkspaceInfo = RemoteWorkspaceInfo(exists = true, schemaVersion = 6)
    @Volatile var deniedCollections: Set<String> = emptySet()
    @Volatile var forcedCommitTimestampMs: Long? = null

    private fun col(name: String) = collections.computeIfAbsent(name) { ConcurrentHashMap() }

    fun allDocs(collectionName: String): List<RemoteDocSnapshot> =
      col(collectionName).values.toList()

    private fun cleanServerValue(v: Any): Any =
      if (v is FieldValue) clock.get() else v

    override suspend fun getWorkspaceInfo(uid: String): RemoteWorkspaceInfo = workspaceInfo

    override suspend fun ensureWorkspace(
      uid: String,
      createMap: Map<String, Any>,
      updateMap: Map<String, Any>
    ) = Unit

    override suspend fun fetchCollectionPage(
      uid: String,
      collectionName: String,
      afterServerUpdatedAtMs: Long,
      startAfterDocId: String?,
      pageSize: Int,
      startAfterServerUpdatedAtMs: Long?
    ): RemotePageResult {
      onBeforeFetchPage?.invoke(collectionName)
      if (collectionName in deniedCollections) {
        throw FirebaseFirestoreException(
          "Simulated V5 rules PERMISSION_DENIED on $collectionName",
          FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
      }
      pageFetchCountByCollection.computeIfAbsent(collectionName) { AtomicInteger(0) }.incrementAndGet()

      val sorted = if (afterServerUpdatedAtMs > 0L) {
        val safeFloor = (afterServerUpdatedAtMs - CloudSyncTransport.CURSOR_SAFETY_OVERLAP_MS).coerceAtLeast(1L)
        col(collectionName).values
          .filter { it.serverUpdatedAtMs >= safeFloor }
          .sortedWith(compareBy<RemoteDocSnapshot> { it.serverUpdatedAtMs }.thenBy { it.docId })
      } else {
        col(collectionName).values
          .sortedBy { it.docId }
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
      return RemotePageResult(
        docs = slice,
        nextCursorDocId = nextCursor,
        maxServerUpdatedAtMs = maxTs,
        hasMore = hasMore,
        nextCursorServerUpdatedAtMs = nextCursorTs
      )
    }

    override suspend fun getDocument(
      uid: String,
      collectionName: String,
      docId: String
    ): RemoteDocSnapshot? = col(collectionName)[docId]

    override suspend fun hasBatchReceipt(uid: String, batchId: String): Boolean =
      receipts.containsKey(batchId)

    override suspend fun commitAtomicBatch(
      uid: String,
      batchId: String,
      txGroupId: String,
      originDeviceId: String,
      ops: List<SyncBatchOp>,
      committedAtEpochMs: Long
    ) {
      commitBatchCalls.incrementAndGet()
      val commitTs = forcedCommitTimestampMs ?: clock.addAndGet(10L)
      for (op in ops) {
        val targetCol = col(op.collectionName)
        when (op) {
          is SyncBatchOp.SetDoc -> {
            val cleaned = op.data.mapValues { (_, v) -> cleanServerValue(v) }
            targetCol[op.docId] = RemoteDocSnapshot(op.docId, cleaned, commitTs)
          }
          is SyncBatchOp.UpdateDoc -> {
            val existing = targetCol[op.docId]
              ?: throw IllegalStateException("Cannot update missing doc ${op.collectionName}/${op.docId}")
            val merged = existing.data.toMutableMap()
            for ((k, v) in op.data) {
              merged[k] = cleanServerValue(v)
            }
            targetCol[op.docId] = RemoteDocSnapshot(op.docId, merged, commitTs)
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
        "operationCount" to ops.size,
        "committedAtEpochMs" to committedAtEpochMs
      )

      if (throwAfterNextCommit) {
        throwAfterNextCommit = false
        throw RuntimeException("Simulated network drop immediately after server batch commit.")
      }
    }
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(
        context,
        FirebaseOptions.Builder()
          .setApplicationId("1:123456789012:android:testicetrack")
          .setApiKey("AIzaSyTestDummyKeyForRobolectric00000")
          .setProjectId("icetrack-test-project")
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

  private fun newDevicePair(
    transport: CloudSyncTransport,
    pageSize: Int = CloudSyncTransport.DEFAULT_PAGE_SIZE,
    mutationGate: SessionMutationGate? = null,
    policy: CloudSyncSafetyPolicy = testAllowSyncPolicy,
    enforceInitialPreFlight: Boolean = false
  ): Triple<IceTrackDatabase, IceTrackSyncDatabase, CloudSyncRepository> {
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build().also { openedDbs.add(it) }
    val syncDb = Room.inMemoryDatabaseBuilder(context, IceTrackSyncDatabase::class.java)
      .allowMainThreadQueries()
      .build().also { openedSyncDbs.add(it) }
    val repo = CloudSyncRepository(
      context = context,
      localDb = db,
      syncDb = syncDb,
      auth = auth,
      syncGate = policy,
      mutationGate = mutationGate,
      transport = transport,
      pullPageSize = pageSize,
      currentUidProvider = { uid },
      enforceInitialPreFlight = enforceInitialPreFlight
    )
    return Triple(db, syncDb, repo)
  }

  private fun customer(id: Long, shopName: String, phone: String = "9000000001", now: Long = 1_700_000_000_000L) =
    CustomerEntity(
      id = id,
      shopName = shopName,
      ownerName = "Owner $id",
      phoneNumber = phone,
      address = "Main Street $id",
      createdAt = now
    )

  private fun product(
    id: Long,
    name: String,
    sku: String,
    purchasePaise: Long = 1000L,
    sellPaise: Long = 1500L,
    purchaseBoxPaise: Long? = null,
    sellBoxPaise: Long? = null,
    now: Long = 1_700_000_000_000L
  ) = ProductEntity(
    id = id,
    name = name,
    sku = sku,
    category = "IceCream",
    defaultPurchasePricePaise = purchasePaise,
    defaultSellingPricePaise = sellPaise,
    minStockLevelPieces = 10,
    createdAt = now,
    defaultPurchasePricePerBoxPaise = purchaseBoxPaise,
    defaultSellingPricePerBoxPaise = sellBoxPaise
  )

  private fun batch(
    id: Long,
    productId: Long,
    batchNumber: String,
    initialQty: Int = 50,
    currentQty: Int = 40,
    costPaise: Long = 1000L,
    now: Long = 1_700_000_000_000L
  ) = ProductBatchEntity(
    id = id,
    productId = productId,
    batchNumber = batchNumber,
    purchaseDate = now,
    expiryDate = now + 90L * 86_400_000L,
    initialQuantityPieces = initialQty,
    currentQuantityPieces = currentQty,
    purchaseCostPerPiecePaise = costPaise,
    createdAt = now
  )

  private fun salesInvoice(
    id: Long,
    invoiceNumber: String,
    customerId: Long,
    totalPaise: Long,
    revision: Int = 1,
    notes: String = "",
    idempotencyKey: String? = null,
    now: Long = 1_700_000_000_000L
  ) = SalesInvoiceEntity(
    id = id,
    invoiceNumber = invoiceNumber,
    customerId = customerId,
    invoiceDate = now,
    dueDate = now + 7L * 86_400_000L,
    totalAmountPaise = totalPaise,
    subtotalPaise = totalPaise,
    notes = notes,
    revisionVersion = revision,
    createdAt = now,
    updatedAt = now,
    originalTotalAmountPaise = totalPaise,
    originalInvoiceDate = now,
    idempotencyKey = idempotencyKey
  )

  private fun salesItem(
    id: Long,
    invoiceId: Long,
    productId: Long,
    batchId: Long,
    qtyPieces: Int,
    unitPricePaise: Long,
    lineTotalPaise: Long,
    cogsPaise: Long
  ) = SalesInvoiceItemEntity(
    id = id,
    salesInvoiceId = invoiceId,
    productId = productId,
    batchId = batchId,
    quantityPieces = qtyPieces,
    unitPricePaise = unitPricePaise,
    lineTotalPaise = lineTotalPaise,
    unitType = UnitType.PIECE,
    unitQuantity = qtyPieces,
    unitRatePaise = unitPricePaise,
    allocatedCogsPaise = cogsPaise
  )

  @Test
  fun syncDbMigrationV1ToV2_preservesAll126PendingRecordsAndBackfillsStableGlobalIds(): Unit = runBlocking {
    val dbName = "test_sync_v1_to_v2_${System.nanoTime()}.db"
    context.deleteDatabase(dbName)

    // 1. Create an authentic V1 sync SQLite database and seed 126 PENDING_UPLOAD records
    val openHelper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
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
                `remoteConflictHash` TEXT,
                `remotePayloadJson` TEXT,
                `localRevision` INTEGER NOT NULL,
                `remoteRevision` INTEGER NOT NULL,
                `localUpdatedAtMs` INTEGER NOT NULL,
                `remoteUpdatedAtMs` INTEGER NOT NULL,
                `lastSyncedAtMs` INTEGER,
                `retryCount` INTEGER NOT NULL,
                `nextRetryAtMs` INTEGER NOT NULL,
                `lastError` TEXT,
                PRIMARY KEY(`ownerUid`, `entityType`, `localKey`)
              )
              """.trimIndent()
            )
            db.execSQL(
              "CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_syncStatus` " +
                "ON `sync_record_states` (`ownerUid`, `syncStatus`)"
            )
            db.execSQL(
              "CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_cloudDocId` " +
                "ON `sync_record_states` (`ownerUid`, `entityType`, `cloudDocId`)"
            )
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
            for (i in 1..126) {
              db.execSQL(
                "INSERT INTO `sync_record_states` VALUES (?, 'products', ?, ?, ?, ?, 'PENDING_UPLOAD', NULL, ?, NULL, NULL, 1, 1, 1000, 0, NULL, 0, 0, NULL)",
                arrayOf(uid, i.toString(), i, i.toString(), "Product #$i", "hash_$i")
              )
            }
            db.execSQL(
              "INSERT INTO `sync_workspace_meta` VALUES (?, NULL, NULL, NULL, 126, 0, 0, 0)",
              arrayOf(uid)
            )
          }

          override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        })
        .build()
    )
    openHelper.writableDatabase.close()
    openHelper.close()

    // 2. Open with IceTrackSyncDatabase V2 running MIGRATION_1_2
    val migratedSyncDb = IceTrackSyncDatabase.buildSyncDatabase(context, dbName).also { openedSyncDbs.add(it) }
    val localDb = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries().build().also { openedDbs.add(it) }
    val repo = CloudSyncRepository(
      context = context,
      localDb = localDb,
      syncDb = migratedSyncDb,
      auth = auth,
      syncGate = testAllowSyncPolicy,
      transport = InMemoryCloudSyncTransport(),
      currentUidProvider = { uid }
    )

    val rowsBeforeBackfill = migratedSyncDb.syncStateDao().getAllForUserSync(uid)
    assertEquals("All 126 V1 pending rows must survive MIGRATION_1_2", 126, rowsBeforeBackfill.size)
    assertTrue(rowsBeforeBackfill.all { it.syncStatus == SyncStatus.PENDING_UPLOAD.name })

    // 3. Backfill stable globalSyncIds & deviceId
    val deviceId = repo.ensureDeviceIdAndBackfillLegacyStates(uid)
    assertTrue("Persistent deviceId must be generated", deviceId.startsWith("dev_"))
    val rowsAfterBackfill = migratedSyncDb.syncStateDao().getAllForUserSync(uid)
    assertEquals(126, rowsAfterBackfill.size)
    assertEquals(
      "Every backfilled pending row must receive a unique stable globalSyncId",
      126,
      rowsAfterBackfill.map { it.globalSyncId }.toSet().size
    )
    assertTrue(rowsAfterBackfill.all { it.syncStatus == SyncStatus.PENDING_UPLOAD.name && it.originDeviceId == deviceId })

    // 4. Verify new V2 tables work cleanly
    assertEquals(0, migratedSyncDb.syncOutboxDao().countUncommittedSync(uid))
    assertEquals(0, migratedSyncDb.syncCollectionCursorDao().getAllForUserSync(uid).size)

    migratedSyncDb.close()
    context.deleteDatabase(dbName)
  }

  @Test
  fun multiDeviceOfflineIdCollision_remapsSafelyWithZeroOverwriteAndPreservesChildFKs() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, _, repoA) = newDevicePair(cloud)
    val (dbB, _, repoB) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    // Device A offline creates Customer id=1, Product id=1, Batch id=1, SalesInvoice id=1, SalesInvoiceItem id=1
    dbA.customerDao().insert(customer(1L, "Alpha Mart", "9000000001", now))
    dbA.productDao().insert(product(1L, "Vanilla Cup", "SKU-A-1", 1000L, 1500L, now = now))
    dbA.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 12, boxesPerCarton = 4))
    dbA.productBatchDao().insert(batch(1L, 1L, "B-A1", 50, 40, 1000L, now))
    dbA.salesInvoiceDao().insert(salesInvoice(1L, "INV-A-001", 1L, 15000L, now = now))
    dbA.salesInvoiceItemDao().insertAll(listOf(salesItem(1L, 1L, 1L, 1L, 10, 1500L, 15000L, 10000L)))

    // Device B ALSO offline creates Customer id=1, Product id=1, Batch id=1, SalesInvoice id=1, SalesInvoiceItem id=1
    dbB.customerDao().insert(customer(1L, "Beta Foods", "9000000002", now + 100))
    dbB.productDao().insert(product(1L, "Mango Bar", "SKU-B-1", 1200L, 2000L, now = now + 100))
    dbB.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 20, boxesPerCarton = 5))
    dbB.productBatchDao().insert(batch(1L, 1L, "B-B1", 60, 55, 1200L, now + 100))
    dbB.salesInvoiceDao().insert(salesInvoice(1L, "INV-B-001", 1L, 10000L, now = now + 100))
    dbB.salesInvoiceItemDao().insertAll(listOf(salesItem(1L, 1L, 1L, 1L, 5, 2000L, 10000L, 6000L)))

    // 1. Device B syncs first
    val resB1 = repoB.syncNow()
    assertTrue("Device B initial sync failed: ${resB1.exceptionOrNull()}", resB1.isSuccess)

    // 2. Device A syncs: pulls Device B's colliding id=1 records (remapping them to id=2!) & pushes Device A's records
    val resA1 = repoA.syncNow()
    assertTrue("Device A sync failed: ${resA1.exceptionOrNull()}", resA1.isSuccess)
    assertTrue("Expected collided IDs to be remapped on Device A", resA1.getOrThrow().remappedCollisionCount >= 5)

    // 3. Device B syncs again to pull Device A's records
    val resB2 = repoB.syncNow()
    assertTrue("Device B second sync failed: ${resB2.exceptionOrNull()}", resB2.isSuccess)

    // Verify Device A has BOTH customers, BOTH products, BOTH invoices, BOTH items with intact FKs!
    val customersA = dbA.customerDao().getAllIncludingArchivedSync()
    assertEquals(setOf("Alpha Mart", "Beta Foods"), customersA.map { it.shopName }.toSet())

    val invoicesA = dbA.salesInvoiceDao().getAllSync()
    assertEquals(setOf("INV-A-001", "INV-B-001"), invoicesA.map { it.invoiceNumber }.toSet())

    val betaCustomerOnA = customersA.first { it.shopName == "Beta Foods" }
    val betaInvoiceOnA = invoicesA.first { it.invoiceNumber == "INV-B-001" }
    assertEquals("Remapped invoice customerId must point to remapped Beta Foods", betaCustomerOnA.id, betaInvoiceOnA.customerId)

    val betaItemsOnA = dbA.salesInvoiceItemDao().getItemsForInvoiceSync(betaInvoiceOnA.id)
    assertEquals(1, betaItemsOnA.size)
    val mangoProductOnA = dbA.productDao().getAllIncludingArchivedSync().first { it.sku == "SKU-B-1" }
    assertEquals("Remapped invoice item productId must point to remapped Mango Bar", mangoProductOnA.id, betaItemsOnA.first().productId)

    // Verify Device B ALSO has both invoices without overwriting its own data!
    assertEquals(setOf("INV-A-001", "INV-B-001"), dbB.salesInvoiceDao().getAllSync().map { it.invoiceNumber }.toSet())
    // Verify cloud holds 2 distinct globalSyncId docs for sales_invoices
    assertEquals(2, cloud.allDocs("sales_invoices").size)
  }

  @Test
  fun atomicFinancialBatchAndInterruptedSyncRetry_commitsWithReceiptAndPreventsDuplicates() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (db, syncDb, repo) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    // Seed a complete financial sales transaction (all sharing txGroupId = tx_sinv_1)
    db.customerDao().insert(customer(1L, "Polar Shop", now = now))
    db.productDao().insert(product(1L, "Choco Stick", "CS-1", 800L, 1200L, now = now))
    db.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 10, boxesPerCarton = 5))
    db.productBatchDao().insert(batch(1L, 1L, "B1", 20, 15, 800L, now))
    db.salesInvoiceDao().insert(salesInvoice(1L, "INV-FIN-001", 1L, 6000L, idempotencyKey = "idem_sinv_1", now = now))
    db.salesInvoiceItemDao().insertAll(listOf(salesItem(1L, 1L, 1L, 1L, 5, 1200L, 6000L, 4000L)))
    db.stockMovementDao().insert(
      StockMovementEntity(
        id = 1L,
        productId = 1L,
        batchId = 1L,
        movementType = StockMovementType.SALE_DISPATCH,
        quantityPieces = -5,
        unitCostPaise = 800L,
        referenceType = "SALES_INVOICE",
        referenceId = 1L,
        movementDate = now,
        createdAt = now
      )
    )
    db.subledgerDao().insert(
      SubledgerEntryEntity(
        id = 1L,
        partyType = PartyType.CUSTOMER,
        partyId = 1L,
        entryType = SubledgerEntryType.INVOICE,
        referenceType = "SALES_INVOICE",
        referenceId = 1L,
        debitPaise = 6000L,
        creditPaise = 0L,
        entryDate = now,
        createdAt = now
      )
    )
    db.financialInvoiceBaselineDao().insert(
      FinancialInvoiceBaselineEntity(
        id = 1L,
        invoiceType = "SALES",
        invoiceId = 1L,
        invoiceNumberSnapshot = "INV-FIN-001",
        partyType = PartyType.CUSTOMER,
        partyId = 1L,
        partyNameSnapshot = "Polar Shop",
        originalInvoiceDate = now,
        originalSubtotalPaise = 6000L,
        originalDiscountAmountPaise = 0L,
        originalAdditionalChargesPaise = 0L,
        originalTotalAmountPaise = 6000L,
        originalCogsOrLandedCostPaise = 4000L,
        provenance = "EXACT_V6",
        createdAt = now
      )
    )
    db.financialOperationDao().insert(
      FinancialOperationEntity(
        id = 1L,
        operationScope = FinancialOperationScope.CREATE_SALES_INVOICE,
        idempotencyKey = "idem_sinv_1",
        payloadHash = "req_hash_1",
        resultEntityType = "SALES_INVOICE",
        resultEntityId = 1L,
        createdAt = now
      )
    )

    // Inject network failure immediately AFTER the first batch commits on server!
    cloud.throwAfterNextCommit = true
    val firstRun = repo.syncNow(forceRetryFailed = true)
    assertTrue(firstRun.isSuccess)
    val commitsAfterFirstRun = cloud.commitBatchCalls.get()
    assertTrue("Server must have recorded commit receipt before drop", cloud.receipts.isNotEmpty())
    assertTrue("At least one record must be marked FAILED locally after post-commit timeout", syncDb.syncStateDao().countByStatusSync(uid, SyncStatus.FAILED.name) > 0)

    // Retry sync: deterministic batchId receipt check must recognize already-committed batch & NOT re-commit duplicates!
    val secondRun = repo.syncNow(forceRetryFailed = true)
    assertTrue(secondRun.isSuccess)
    assertEquals("Retry must NOT re-commit an already-receipted batch", commitsAfterFirstRun, cloud.commitBatchCalls.get())
    assertEquals("Zero FAILED records should remain after idempotent recovery", 0, syncDb.syncStateDao().countByStatusSync(uid, SyncStatus.FAILED.name))
    assertEquals("Zero uncommitted outbox entries should remain", 0, syncDb.syncOutboxDao().countUncommittedSync(uid))
    // Verify V6 collections synced cleanly to cloud!
    assertEquals(1, cloud.allDocs("financial_invoice_baselines").size)
    assertEquals(1, cloud.allDocs("financial_operations").size)
    assertEquals(1, cloud.allDocs("sales_invoices").size)
  }

  @Test
  fun invoiceItemUpdateDeletionTombstoneAndProductUnitMapping_propagatesCleanlyAcrossDevices() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, _, repoA) = newDevicePair(cloud)
    val (dbB, _, repoB) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    // Product id=1 with NON-MATCHING ProductUnitEntity id=9 (fixes unit.id == product.id bug!)
    dbA.customerDao().insert(customer(1L, "Arctic Mart", now = now))
    dbA.productDao().insert(product(1L, "Kulfi Pack", "KUL-1", 500L, 900L, 12000L, 21600L, now))
    dbA.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 9L, productId = 1L, piecesPerBox = 24, boxesPerCarton = 6))
    dbA.productBatchDao().insert(batch(1L, 1L, "KB1", 100, 80, 500L, now))
    dbA.salesInvoiceDao().insert(salesInvoice(1L, "INV-DEL-1", 1L, 18000L, revision = 1, now = now))
    dbA.salesInvoiceItemDao().insertAll(
      listOf(
        salesItem(1L, 1L, 1L, 1L, 10, 900L, 9000L, 5000L),
        salesItem(2L, 1L, 1L, 1L, 10, 900L, 9000L, 5000L)
      )
    )

    // Initial sync A -> Cloud -> B
    assertTrue(repoA.syncNow().isSuccess)
    assertTrue(repoB.syncNow().isSuccess)

    // Verify ProductUnitEntity restored cleanly on B with piecesPerBox=24, boxesPerCarton=6 matched by productId=1
    val unitOnB = dbB.productUnitDao().getForProductSync(1L)
    assertNotNull(unitOnB)
    assertEquals(24, unitOnB!!.piecesPerBox)
    assertEquals(6, unitOnB.boxesPerCarton)
    assertEquals(2, dbB.salesInvoiceItemDao().getItemsForInvoiceSync(1L).size)

    // Now on Device A: UPDATE item #1 (qty 10 -> 15, total 9000 -> 13500) and DELETE item #2!
    dbA.salesInvoiceItemDao().update(salesItem(1L, 1L, 1L, 1L, 15, 900L, 13500L, 7500L))
    dbA.salesInvoiceItemDao().deleteById(2L)
    dbA.salesInvoiceDao().update(
      dbA.salesInvoiceDao().getById(1L)!!.copy(
        subtotalPaise = 13500L,
        totalAmountPaise = 13500L,
        revisionVersion = 2,
        updatedAt = now + 5_000L
      )
    )

    val syncA2 = repoA.syncNow()
    assertTrue(syncA2.isSuccess)
    assertEquals("One tombstone deletion must be pushed", 1, syncA2.getOrThrow().deletedCount)

    // Device B pulls incremental updates + tombstone
    val syncB2 = repoB.syncNow()
    assertTrue(syncB2.isSuccess)

    val itemsOnB = dbB.salesInvoiceItemDao().getItemsForInvoiceSync(1L)
    assertEquals("Deleted item #2 must be removed on Device B", 1, itemsOnB.size)
    assertEquals("Updated item #1 quantity must propagate to Device B", 15, itemsOnB.first().quantityPieces)
    assertEquals("Updated item #1 lineTotal must propagate to Device B", 13500L, itemsOnB.first().lineTotalPaise)
    assertEquals("Invoice total must match updated revision", 13500L, dbB.salesInvoiceDao().getById(1L)!!.totalAmountPaise)
  }

  @Test
  fun incrementalPaginatedCursorPull_fetchesMultiPageThenDeltaOnly() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, _, repoA) = newDevicePair(cloud)
    val (dbB, syncDbB, repoB) = newDevicePair(cloud, pageSize = 2)
    val now = 1_700_000_000_000L

    for (i in 1L..5L) {
      dbA.customerDao().insert(customer(i, "Shop $i", "980000000$i", now + i))
    }
    assertTrue(repoA.syncNow().isSuccess)

    // Reset page counters before Device B pulls with pageSize = 2
    cloud.pageFetchCountByCollection.clear()
    val pull1 = repoB.syncNow()
    assertTrue(pull1.isSuccess)
    assertEquals(5, dbB.customerDao().getAllIncludingArchivedSync().size)
    assertTrue(
      "Expected >=3 paginated fetches for 5 customers with pageSize=2",
      (cloud.pageFetchCountByCollection["customers"]?.get() ?: 0) >= 3
    )
    val cursor1 = syncDbB.syncCollectionCursorDao().getCursorSync(uid, "customers")
    assertNotNull(cursor1)
    assertTrue(cursor1!!.lastServerUpdatedAtMs > 0L)

    // Second sync with zero cloud changes -> delta pull must pull 0 items!
    val pull2 = repoB.syncNow()
    assertTrue(pull2.isSuccess)
    assertEquals(0, pull2.getOrThrow().pulledCount)

    // Add 1 new customer on Device A -> third sync on Device B pulls ONLY 1 delta customer!
    dbA.customerDao().insert(customer(6L, "Shop 6", "9800000006", now + 99))
    assertTrue(repoA.syncNow().isSuccess)

    val pull3 = repoB.syncNow()
    assertTrue(pull3.isSuccess)
    assertEquals(1, pull3.getOrThrow().pulledCount)
    assertEquals(6, dbB.customerDao().getAllIncludingArchivedSync().size)
  }

  @Test
  fun signOutAbortAndMutationGateFreeze_haltsInFlightSyncDeterministically() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val gate = SessionMutationGate()
    val (_, _, repo) = newDevicePair(cloud, mutationGate = gate)

    val enteredSync = CompletableDeferred<Unit>()
    val releaseGate = CompletableDeferred<Unit>()
    cloud.onBeforeFetchPage = {
      enteredSync.complete(Unit)
      releaseGate.await()
    }

    val syncJob = launch(Dispatchers.IO) {
      repo.syncNow()
    }

    withTimeout(3_000L) { enteredSync.await() }

    // Simulate SignOutCoordinator calling abortInFlightSyncForSignOut() + freezeAndDrain()
    repo.abortInFlightSyncForSignOut()
    releaseGate.complete(Unit)
    val drainResult = gate.freezeAndDrain(isDbInTransaction = { false }, timeoutMs = 2_000L)
    assertEquals("SessionMutationGate must drain cleanly once in-flight sync aborts", DrainResult.Drained, drainResult)
    syncJob.join()

    // While frozen, any further syncNow() is blocked cleanly
    val blockedResult = repo.syncNow()
    assertTrue(blockedResult.isFailure)
    assertTrue(blockedResult.exceptionOrNull() is CloudSyncPausedException)
  }

  @Test
  fun financialConflictDetectionFieldDiffsAndGroupedReconciliation_neverSilentlyOverwrites() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, _, repoA) = newDevicePair(cloud)
    val (dbB, _, repoB) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    // Seed and sync baseline invoice + item to both devices
    dbA.customerDao().insert(customer(1L, "Snow Cone Hub", now = now))
    dbA.productDao().insert(product(1L, "Berry Tub", "BT-1", 2000L, 3000L, now = now))
    dbA.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 6, boxesPerCarton = 2))
    dbA.productBatchDao().insert(batch(1L, 1L, "BTB1", 50, 40, 2000L, now))
    dbA.salesInvoiceDao().insert(salesInvoice(1L, "INV-CONF-1", 1L, 30000L, revision = 1, notes = "Baseline", now = now))
    dbA.salesInvoiceItemDao().insertAll(listOf(salesItem(1L, 1L, 1L, 1L, 10, 3000L, 30000L, 20000L)))

    assertTrue(repoA.syncNow().isSuccess)
    assertTrue(repoB.syncNow().isSuccess)

    // Offline divergent edits on BOTH Device A and Device B for BOTH invoice & line item!
    dbA.salesInvoiceDao().update(dbA.salesInvoiceDao().getById(1L)!!.copy(totalAmountPaise = 27000L, subtotalPaise = 27000L, revisionVersion = 2, notes = "Device A edit", updatedAt = now + 2000))
    dbA.salesInvoiceItemDao().update(dbA.salesInvoiceItemDao().getItemsForInvoiceSync(1L).first().copy(quantityPieces = 9, unitQuantity = 9, lineTotalPaise = 27000L))

    dbB.salesInvoiceDao().update(dbB.salesInvoiceDao().getById(1L)!!.copy(totalAmountPaise = 33000L, subtotalPaise = 33000L, revisionVersion = 2, notes = "Device B edit", updatedAt = now + 3000))
    dbB.salesInvoiceItemDao().update(dbB.salesInvoiceItemDao().getItemsForInvoiceSync(1L).first().copy(quantityPieces = 11, unitQuantity = 11, lineTotalPaise = 33000L))

    // Device B pushes first
    assertTrue(repoB.syncNow().isSuccess)

    // Device A syncs -> MUST flag BOTH invoice & item as CONFLICTS without silently overwriting either!
    val syncA = repoA.syncNow()
    assertTrue(syncA.isSuccess)
    assertEquals(2, syncA.getOrThrow().conflictCount)
    assertEquals("Local invoice must NOT be silently overwritten", 27000L, dbA.salesInvoiceDao().getById(1L)!!.totalAmountPaise)

    val conflicts = repoA.observeConflicts(uid).first()
    assertEquals(2, conflicts.size)
    val invoiceConflict = conflicts.first { it.entityType == "sales_invoices" }
    assertTrue("Field diffs must highlight totalAmountPaise difference", invoiceConflict.fieldDiffs.any { it.fieldName == "totalAmountPaise" && it.localValue == "27000" && it.cloudValue == "33000" })

    // Grouped conflict reconciliation
    val groups = CloudSyncConflictEngine.groupConflicts(conflicts)
    assertEquals("Linked invoice + item conflicts must form 1 financial group", 1, groups.size)
    assertTrue(groups.first().isFinancialAggregate)

    // Owner explicitly chooses APPLY_CLOUD_TO_LOCAL for the entire group
    val resolved = repoA.resolveConflictGroup(groups.first().groupId, ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL)
    assertTrue("Grouped resolution failed: ${resolved.exceptionOrNull()}", resolved.isSuccess)
    assertEquals(0, repoA.observeConflicts(uid).first().size)
    assertEquals(33000L, dbA.salesInvoiceDao().getById(1L)!!.totalAmountPaise)
    assertEquals(11, dbA.salesInvoiceItemDao().getItemsForInvoiceSync(1L).first().quantityPieces)
  }

  @Test
  fun expensesImmutabilityAndAppendOnlyProtection_rejectsIllegalCloudOverwrite() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, _, repoA) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    dbA.expenseDao().insert(
      ExpenseEntity(
        id = 1L,
        category = ExpenseCategory.ELECTRICITY_COLD_STORAGE,
        amountPaise = 45000L,
        expenseDate = now,
        paymentMethod = PaymentMethod.UPI,
        idempotencyKey = "exp_1",
        createdAt = now
      )
    )
    assertTrue(repoA.syncNow().isSuccess)

    // Illegal local tamper of immutable expense amount -> must flag conflict & refuse KEEP_LOCAL_OVERWRITE_CLOUD
    val exp = dbA.expenseDao().getAllIncludingDeletedSync().first()
    dbA.expenseDao().update(exp.copy(amountPaise = 99999L))
    val syncAfterTamper = repoA.syncNow()
    assertTrue(syncAfterTamper.isSuccess)
    assertEquals(1, syncAfterTamper.getOrThrow().conflictCount)

    val conflict = repoA.observeConflicts(uid).first().first()
    val keepLocalResult = repoA.resolveConflict(conflict, ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD)
    assertTrue("Immutable expense amount overwrite MUST be rejected", keepLocalResult.isFailure)
  }

  @Test
  fun encryptedSafetyBackup_roundTripVerifiesAndRejectsWrongPasswordTamperingOrCrossUid() = runBlocking {
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries().build().also { openedDbs.add(it) }
    val now = 1_700_000_000_000L
    db.customerDao().insert(customer(1L, "Frosty Treats", now = now))
    db.productDao().insert(product(1L, "Mint Cone", "MC-1", 1000L, 1800L, now = now))

    val passphrase = "IceTrack#Safety2026"
    val created = EncryptedSafetyBackupService.createAndVerifyEncryptedBackup(
      db = db,
      ownerUid = uid,
      passphrase = passphrase,
      kdfIterations = 20_000
    )
    assertTrue("Encrypted safety backup creation failed: ${created.exceptionOrNull()}", created.isSuccess)
    val backup = created.getOrThrow()
    assertTrue(backup.roundTripVerified)
    assertEquals(6, backup.schemaVersion)
    assertEquals(1, backup.validationSummary.productCount)
    assertEquals(1, backup.validationSummary.customerCount)

    // 1. Wrong passphrase rejected
    val wrongPass = EncryptedSafetyBackupService.decryptAndVerifyBackup(backup.encryptedEnvelopeJson, uid, "WrongPass#999")
    assertTrue("Wrong passphrase must fail decryption", wrongPass.isFailure)

    // 2. Cross-UID rejected
    val wrongUid = EncryptedSafetyBackupService.decryptAndVerifyBackup(backup.encryptedEnvelopeJson, "other_user_uid", passphrase)
    assertTrue("Cross-UID backup decryption must be rejected", wrongUid.isFailure)

    // 3. Tampered ciphertext/envelope rejected
    val tampered = backup.encryptedEnvelopeJson.replace(
      backup.plaintextSha256.take(8),
      "deadbeef"
    )
    val tamperedResult = EncryptedSafetyBackupService.decryptAndVerifyBackup(tampered, uid, passphrase)
    assertTrue("Tampered encrypted envelope must fail checksum verification", tamperedResult.isFailure)
  }

  @Test
  fun preFlightActivationGate_requiresAllFourStepsAndPreservesCloudSyncSafetyGatePause() = runBlocking {
    // 0. Mandatory invariant: production CloudSyncSafetyGate MUST stay paused!
    assertTrue("CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED MUST remain true", CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)
    assertTrue(CloudSyncSafetyGate.isPhase1SyncPaused)

    val cloud = InMemoryCloudSyncTransport()
    val (db, syncDb, repo) = newDevicePair(cloud, policy = CloudSyncSafetyGate)
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = CloudSyncSafetyGate)
    val now = 1_700_000_000_000L
    db.customerDao().insert(customer(1L, "Glacier Dairy", now = now))

    // Approval BEFORE backup & comparison MUST fail
    assertTrue(preFlight.recordOwnerApproval(uid, ownerExplicitlyConfirmed = true).isFailure)
    val initialReport = preFlight.evaluateReadiness(uid)
    assertFalse(initialReport.allPreFlightChecksPassed)
    assertFalse(initialReport.canActivateLiveCloudSync)

    // Step 1: Verified encrypted safety backup
    val backupRes = preFlight.createAndRecordVerifiedBackup(db, uid, "OwnerVault#2026")
    assertTrue(backupRes.isSuccess)
    // Approval BEFORE comparison MUST still fail
    assertTrue(preFlight.recordOwnerApproval(uid, ownerExplicitlyConfirmed = true).isFailure)

    // Step 2: Non-destructive local vs cloud comparison (zero writes to cloud or local!)
    val compRes = preFlight.runAndRecordComparison(repo, uid)
    assertTrue(compRes.isSuccess)
    val comp = compRes.getOrThrow()
    assertEquals(1, comp.totalLocalRecords)
    assertEquals(0, comp.totalCloudRecords)
    assertEquals(0, cloud.commitBatchCalls.get())

    // Step 3: Recovery preview
    val preview = preFlight.buildRecoveryPreview(uid, backupRes.getOrThrow(), comp)
    assertEquals(1, preview.toUploadFromLocal)
    assertTrue(preview.summaryLines.isNotEmpty())

    // Step 4: Explicit owner approval
    val approvedReport = preFlight.recordOwnerApproval(uid, ownerExplicitlyConfirmed = true).getOrThrow()
    assertTrue("All 4 pre-flight checks must pass", approvedReport.allPreFlightChecksPassed)
    assertTrue("Production safety pause must STILL remain active", approvedReport.productionPauseStillActive)
    assertFalse("Live sync cannot activate while CloudSyncSafetyGate pause is active", approvedReport.canActivateLiveCloudSync)
  }

  @Test
  fun syncDbMigrationV2ToV3_preservesPendingRecordsAndAddsOriginLocalIdAndPreFlightColumns(): Unit = runBlocking {
    val dbName = "test_sync_v2_to_v3_${System.nanoTime()}.db"
    context.deleteDatabase(dbName)

    val openHelper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(object : SupportSQLiteOpenHelper.Callback(2) {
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
                `remoteConflictHash` TEXT,
                `remotePayloadJson` TEXT,
                `localRevision` INTEGER NOT NULL,
                `remoteRevision` INTEGER NOT NULL,
                `localUpdatedAtMs` INTEGER NOT NULL,
                `remoteUpdatedAtMs` INTEGER NOT NULL,
                `lastSyncedAtMs` INTEGER,
                `retryCount` INTEGER NOT NULL,
                `nextRetryAtMs` INTEGER NOT NULL,
                `lastError` TEXT,
                `globalSyncId` TEXT NOT NULL DEFAULT '',
                `originDeviceId` TEXT NOT NULL DEFAULT '',
                `txGroupId` TEXT NOT NULL DEFAULT '',
                `isDeleted` INTEGER NOT NULL DEFAULT 0,
                `deletedAtMs` INTEGER,
                `lastServerUpdatedAtMs` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`ownerUid`, `entityType`, `localKey`)
              )
              """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_syncStatus` ON `sync_record_states` (`ownerUid`, `syncStatus`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_cloudDocId` ON `sync_record_states` (`ownerUid`, `entityType`, `cloudDocId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_globalSyncId` ON `sync_record_states` (`ownerUid`, `entityType`, `globalSyncId`)")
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
                `deviceId` TEXT NOT NULL DEFAULT '',
                `lastSyncBatchId` TEXT,
                `preFlightBackupSha256` TEXT,
                `preFlightBackupVerifiedAtMs` INTEGER,
                `preFlightComparisonSummaryJson` TEXT,
                `ownerActivationApprovedAtMs` INTEGER,
                PRIMARY KEY(`ownerUid`)
              )
              """.trimIndent()
            )
            db.execSQL(
              """
              CREATE TABLE IF NOT EXISTS `sync_outbox_entries` (
                `outboxId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `ownerUid` TEXT NOT NULL,
                `txGroupId` TEXT NOT NULL,
                `entityType` TEXT NOT NULL,
                `localKey` TEXT NOT NULL,
                `globalSyncId` TEXT NOT NULL,
                `operationType` TEXT NOT NULL,
                `payloadHash` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `attemptCount` INTEGER NOT NULL,
                `nextRetryAtMs` INTEGER NOT NULL,
                `createdAtMs` INTEGER NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                `lastError` TEXT
              )
              """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_status_nextRetryAtMs` ON `sync_outbox_entries` (`ownerUid`, `status`, `nextRetryAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_txGroupId` ON `sync_outbox_entries` (`ownerUid`, `txGroupId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_entityType_localKey` ON `sync_outbox_entries` (`ownerUid`, `entityType`, `localKey`)")
            db.execSQL(
              """
              CREATE TABLE IF NOT EXISTS `sync_collection_cursors` (
                `ownerUid` TEXT NOT NULL,
                `collectionName` TEXT NOT NULL,
                `lastServerUpdatedAtMs` INTEGER NOT NULL,
                `lastDocId` TEXT NOT NULL,
                `lastFullScanAtMs` INTEGER NOT NULL,
                `pageSize` INTEGER NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`ownerUid`, `collectionName`)
              )
              """.trimIndent()
            )
            db.execSQL(
              "INSERT INTO `sync_record_states` VALUES (?, 'customers', '1', 1, 'gsid_c1', 'Shop 1', 'PENDING_UPLOAD', NULL, 'h1', NULL, NULL, 1, 1, 1000, 0, NULL, 0, 0, NULL, 'gsid_c1', 'dev_1', 'tx_1', 0, NULL, 0)",
              arrayOf(uid)
            )
            db.execSQL(
              "INSERT INTO `sync_workspace_meta` VALUES (?, NULL, NULL, NULL, 1, 0, 0, 0, 'dev_1', NULL, 'sha_prev', 9999, '{}', NULL)",
              arrayOf(uid)
            )
          }

          override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        })
        .build()
    )
    openHelper.writableDatabase.close()
    openHelper.close()

    val migrated = IceTrackSyncDatabase.buildSyncDatabase(context, dbName).also { openedSyncDbs.add(it) }
    val rows = migrated.syncStateDao().getAllForUserSync(uid)
    assertEquals(1, rows.size)
    assertEquals("gsid_c1", rows.first().globalSyncId)
    assertEquals(0L, rows.first().originLocalId)
    val meta = migrated.syncStateDao().getWorkspaceMetaSync(uid)
    assertNotNull(meta)
    assertEquals("sha_prev", meta!!.preFlightBackupSha256)
    assertEquals(null, meta.preFlightBackupFilePath)
    assertEquals(null, meta.preFlightLiveRulesStatus)

    migrated.close()
    context.deleteDatabase(dbName)
  }

  @Test
  fun crossPullMultiDeviceFkRemapping_linksLaterChildInvoiceToPreviouslyRemappedParentCustomer() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, syncDbA, repoA) = newDevicePair(cloud)
    val (dbB, _, repoB) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    // Pull 1: Both Device A and Device B create colliding Customer id=1 offline
    dbA.customerDao().insert(customer(1L, "Device A Shop", "9111111111", now))
    dbB.customerDao().insert(customer(1L, "Device B Shop", "9222222222", now + 50))

    assertTrue(repoB.syncNow().isSuccess)
    val pullA1 = repoA.syncNow()
    assertTrue(pullA1.isSuccess)
    assertEquals(1, pullA1.getOrThrow().remappedCollisionCount)

    val remappedBShopOnA = dbA.customerDao().getAllIncludingArchivedSync().first { it.shopName == "Device B Shop" }
    assertTrue("Device B's customer id=1 must remap to a new localId != 1 on Device A", remappedBShopOnA.id != 1L)
    val remappedRecords = syncDbA.syncStateDao().getRemappedOriginRecordsSync(uid)
    assertTrue(remappedRecords.any { it.entityType == "customers" && it.originLocalId == 1L && it.localId == remappedBShopOnA.id })

    // Pull 2 (LATER sync): Device B creates a new SalesInvoice referencing ITS customerId=1!
    dbB.salesInvoiceDao().insert(salesInvoice(10L, "INV-LATER-B", customerId = 1L, totalPaise = 8500L, now = now + 5000))
    assertTrue(repoB.syncNow().isSuccess)

    val pullA2 = repoA.syncNow()
    assertTrue("Second pull on Device A failed: ${pullA2.exceptionOrNull()}", pullA2.isSuccess)

    val laterInvoiceOnA = dbA.salesInvoiceDao().getAllSync().first { it.invoiceNumber == "INV-LATER-B" }
    assertEquals(
      "Later child invoice pulled from Device B must link to previously remapped Device B Shop (NOT Device A Shop id=1)!",
      remappedBShopOnA.id,
      laterInvoiceOnA.customerId
    )
  }

  @Test
  fun cursorSafetyOverlapWindow_neverSkipsSameMillisecondWritesAndProducesZeroDuplicates() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, _, repoA) = newDevicePair(cloud)
    val (dbB, _, repoB) = newDevicePair(cloud, pageSize = 2)
    val now = 1_700_000_000_000L

    // Force identical server timestamp across two separate commits (same-millisecond edge case!)
    cloud.forcedCommitTimestampMs = 2_000_000L
    dbA.customerDao().insert(customer(1L, "SameMs Shop 1", "9300000001", now))
    assertTrue(repoA.syncNow().isSuccess)

    // Device B pulls first doc at serverUpdatedAtMs = 2_000_000L
    assertTrue(repoB.syncNow().isSuccess)
    assertEquals(1, dbB.customerDao().getAllIncludingArchivedSync().size)

    // Now Device A commits a second doc with the EXACT SAME server timestamp (2_000_000L)!
    dbA.customerDao().insert(customer(2L, "SameMs Shop 2", "9300000002", now + 1))
    assertTrue(repoA.syncNow().isSuccess)

    // Because of the 5-second safety overlap window, Device B MUST NOT skip doc #2 AND must not duplicate doc #1!
    val pull2 = repoB.syncNow()
    assertTrue(pull2.isSuccess)
    assertEquals(1, pull2.getOrThrow().pulledCount)
    assertEquals(
      setOf("SameMs Shop 1", "SameMs Shop 2"),
      dbB.customerDao().getAllIncludingArchivedSync().map { it.shopName }.toSet()
    )

    // Re-syncing inside overlap window with no new docs must yield 0 duplicate pulls
    val pull3 = repoB.syncNow()
    assertTrue(pull3.isSuccess)
    assertEquals(0, pull3.getOrThrow().pulledCount)
    assertEquals(2, dbB.customerDao().getAllIncludingArchivedSync().size)
  }

  @Test
  fun multiDeviceStockBatchConflict_reconcilesFromCombinedMovementsAndRejectsOversoldStock() = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (dbA, syncDbA, repoA) = newDevicePair(cloud)
    val (dbB, _, repoB) = newDevicePair(cloud)
    val now = 1_700_000_000_000L

    // Initial synced baseline: Batch #1 with initial=40 pcs, current=40 pcs, 1000 paise/pc (total 40000 paise)
    dbA.productDao().insert(product(1L, "Pistachio Tub", "PT-1", 1000L, 1500L, now = now))
    dbA.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 10, boxesPerCarton = 2))
    dbA.productBatchDao().insert(batch(1L, 1L, "BATCH-STOCK-1", initialQty = 40, currentQty = 40, costPaise = 1000L, now = now))
    dbA.stockMovementDao().insert(
      StockMovementEntity(
        id = 1L,
        productId = 1L,
        batchId = 1L,
        movementType = StockMovementType.PURCHASE_RECEIPT,
        quantityPieces = 40,
        unitCostPaise = 1000L,
        referenceType = "PURCHASE_INVOICE",
        referenceId = 1L,
        movementDate = now,
        createdAt = now
      )
    )
    assertTrue(repoA.syncNow().isSuccess)
    assertTrue(repoB.syncNow().isSuccess)

    // OFFLINE concurrent sales from the SAME batch:
    // Device A sells 5 pcs -> 40 -> 35
    dbA.productBatchDao().update(
      dbA.productBatchDao().getById(1L)!!.copy(currentQuantityPieces = 35, remainingTotalCostPaise = 35_000L)
    )
    dbA.stockMovementDao().insert(
      StockMovementEntity(
        id = 2L,
        productId = 1L,
        batchId = 1L,
        movementType = StockMovementType.SALE_DISPATCH,
        quantityPieces = -5,
        unitCostPaise = 1000L,
        referenceType = "SALES_INVOICE",
        referenceId = 101L,
        movementDate = now + 1000,
        createdAt = now + 1000
      )
    )

    // Device B sells 3 pcs -> 40 -> 37
    dbB.productBatchDao().update(
      dbB.productBatchDao().getById(1L)!!.copy(currentQuantityPieces = 37, remainingTotalCostPaise = 37_000L)
    )
    dbB.stockMovementDao().insert(
      StockMovementEntity(
        id = 2L,
        productId = 1L,
        batchId = 1L,
        movementType = StockMovementType.SALE_DISPATCH,
        quantityPieces = -3,
        unitCostPaise = 1000L,
        referenceType = "SALES_INVOICE",
        referenceId = 201L,
        movementDate = now + 2000,
        createdAt = now + 2000
      )
    )

    // Device B pushes first, then Device A syncs -> pulls Device B's -3 movement AND flags product_batches CONFLICT!
    assertTrue(repoB.syncNow().isSuccess)
    val syncA = repoA.syncNow()
    assertTrue(syncA.isSuccess)
    assertEquals(1, syncA.getOrThrow().conflictCount)

    // Outbox entry for conflicted product_batches must transition cleanly to CONFLICT_HELD!
    val batchOutbox = syncDbA.syncOutboxDao().getActiveEntryForRecordSync(uid, "product_batches", "1")
    assertEquals("CONFLICT_HELD", batchOutbox?.status)

    // Verify conflict candidate surfaces exact movement-reconciled preview: 40 - 5 - 3 = 32 pcs!
    val conflict = repoA.observeConflicts(uid).first().single { it.entityType == "product_batches" }
    val preview = conflict.stockReconciliation
    assertNotNull("Product batch conflict must include movement reconciliation preview", preview)
    assertEquals(40, preview!!.initialQtyPieces)
    assertEquals(35, preview.localQtyPieces)
    assertEquals(37, preview.cloudQtyPieces)
    assertEquals(32, preview.movementDerivedQtyPieces)
    assertEquals(32_000L, preview.movementDerivedRemainingCostPaise)
    assertFalse(preview.isOversold)

    // Reconcile stock from combined movements -> commits 32 pcs to local & cloud, marks outbox COMMITTED!
    val reconcileRes = repoA.resolveConflict(conflict, ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS)
    assertTrue("Stock reconciliation failed: ${reconcileRes.exceptionOrNull()}", reconcileRes.isSuccess)
    assertEquals(32, dbA.productBatchDao().getById(1L)!!.currentQuantityPieces)
    assertEquals(32_000L, dbA.productBatchDao().getById(1L)!!.remainingTotalCostPaise)
    assertEquals(0, syncDbA.syncOutboxDao().countUncommittedSync(uid))

    // Device B pulls reconciled 32 pcs -> BOTH devices converge accurately to 32 pcs!
    assertTrue(repoB.syncNow().isSuccess)
    assertEquals(32, dbB.productBatchDao().getById(1L)!!.currentQuantityPieces)

    // Oversold guard test: if combined movements exceed initial stock (40 - 5 - 3 - 40 = -8), reject!
    dbA.stockMovementDao().insert(
      StockMovementEntity(
        id = 99L,
        productId = 1L,
        batchId = 1L,
        movementType = StockMovementType.SALE_DISPATCH,
        quantityPieces = -40,
        unitCostPaise = 1000L,
        referenceType = "SALES_INVOICE",
        referenceId = 999L,
        movementDate = now + 5000,
        createdAt = now + 5000
      )
    )
    dbA.productBatchDao().update(dbA.productBatchDao().getById(1L)!!.copy(currentQuantityPieces = 2))
    dbB.productBatchDao().update(dbB.productBatchDao().getById(1L)!!.copy(currentQuantityPieces = 30))
    assertTrue(repoB.syncNow().isSuccess)
    assertTrue(repoA.syncNow().isSuccess)
    val oversoldConflict = repoA.observeConflicts(uid).first().single { it.entityType == "product_batches" }
    assertTrue("Oversold batch must flag isOversold=true", oversoldConflict.stockReconciliation!!.isOversold)
    assertEquals(-8, oversoldConflict.stockReconciliation!!.movementDerivedQtyPieces)
    val oversoldRes = repoA.resolveConflict(oversoldConflict, ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS)
    assertTrue("Oversold negative stock reconciliation MUST be rejected", oversoldRes.isFailure)
  }

  @Test
  fun liveFirebaseV5RulesCompatibilityProbe_flagsBlockedV6CollectionsWhileComparingV5Collections() = runBlocking {
    val cloud = InMemoryCloudSyncTransport().apply {
      workspaceInfo = RemoteWorkspaceInfo(exists = true, schemaVersion = 5)
      deniedCollections = setOf(
        "financial_invoice_baselines",
        "financial_adjustment_events",
        "financial_operations"
      )
    }
    val (db, syncDb, repo) = newDevicePair(cloud, policy = CloudSyncSafetyGate)
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = CloudSyncSafetyGate)
    val now = 1_700_000_000_000L
    db.customerDao().insert(customer(1L, "Legacy V5 Customer", now = now))

    val comparisonRes = preFlight.runAndRecordComparison(repo, uid)
    assertTrue("Comparison must succeed even when V6 collections return PERMISSION_DENIED", comparisonRes.isSuccess)
    val report = comparisonRes.getOrThrow()
    assertEquals(5, report.remoteWorkspaceSchemaVersion)
    assertEquals(LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED, report.liveRulesStatus)
    assertEquals(
      setOf("financial_invoice_baselines", "financial_adjustment_events", "financial_operations"),
      report.blockedV6Collections.toSet()
    )
    assertEquals(1, report.totalLocalRecords)

    // Pre-flight readiness must surface V6 rules deployment blocker even if pause were lifted!
    val unpausedPreFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = testAllowSyncPolicy)
    assertTrue(unpausedPreFlight.createAndRecordVerifiedBackup(db, uid, "OwnerVault#2026").isSuccess)
    assertTrue(unpausedPreFlight.recordOwnerApproval(uid, ownerExplicitlyConfirmed = true).isSuccess)
    val readiness = unpausedPreFlight.evaluateReadiness(uid)
    assertEquals(LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED, readiness.liveRulesCompatibilityStatus)
    assertFalse("Activation MUST stay blocked when live rules are still V5", readiness.canActivateLiveCloudSync)
    assertTrue(readiness.remainingBlockers.any { it.contains("V6 security rules", ignoreCase = true) })
  }

  @Test
  fun businessSettingsPreActivationViewModelFlow_createsPrivateBackupComparesAndRecordsApprovalWhilePaused(): Unit = runBlocking {
    val cloud = InMemoryCloudSyncTransport()
    val (db, syncDb, repo) = newDevicePair(cloud, policy = CloudSyncSafetyGate)
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = CloudSyncSafetyGate)
    val now = 1_700_000_000_000L
    db.customerDao().insert(customer(1L, "Settings PreFlight Shop", now = now))

    val vm = CloudSyncViewModel(
      uid = uid,
      userEmail = "owner@icetrack.test",
      userDisplayName = "IceTrack Owner",
      syncRepository = repo,
      syncGate = CloudSyncSafetyGate,
      localDb = db,
      preFlight = preFlight,
      appContext = context
    )

    // Keep stateIn active during test
    val collector = launch(Dispatchers.Default) { vm.uiState.collect {} }

    suspend fun waitForCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
      withTimeout(timeoutMs) {
        while (!predicate()) {
          Shadows.shadowOf(Looper.getMainLooper()).idle()
          delay(20)
        }
      }
    }

    // Wait for initial combine emission
    waitForCondition(3_000L) { vm.uiState.value.preFlight.isAvailable }

    // 1. Short/mismatched passphrases rejected cleanly
    vm.createVerifiedEncryptedBackup("short", "short")
    waitForCondition(3_000L) { vm.uiState.value.preFlight.errorMessage != null }
    assertFalse(vm.uiState.value.preFlight.backupVerified)

    // 2. Valid passphrase creates round-trip verified AES-256-GCM private backup file
    vm.createVerifiedEncryptedBackup("SafeOwner#2026", "SafeOwner#2026")
    waitForCondition(10_000L) { vm.uiState.value.preFlight.backupVerified }
    val backupPath = vm.uiState.value.preFlight.backupFilePath
    assertNotNull("Verified encrypted backup must persist to app-private storage", backupPath)
    assertTrue("Private backup file must exist on disk", File(backupPath!!).exists())
    assertNotNull("Exportable backup JSON must be readable for SAF copy", vm.loadVerifiedBackupJsonForExport())

    // 3. Non-destructive local vs cloud comparison + Recovery Preview
    vm.runLocalVsCloudComparison()
    waitForCondition(5_000L) {
      vm.uiState.value.preFlight.comparisonDone && vm.uiState.value.preFlight.recoveryPreview != null
    }
    assertEquals(0, cloud.commitBatchCalls.get())
    assertEquals(1, vm.uiState.value.preFlight.recoveryPreview!!.toUploadFromLocal)

    // 4. Explicit owner confirmation recorded while CloudSyncSafetyGate remains strictly PAUSED!
    vm.recordOwnerPreFlightApproval(ownerExplicitlyConfirmed = true)
    waitForCondition(5_000L) { vm.uiState.value.preFlight.ownerApproved }
    assertTrue(vm.uiState.value.preFlightOwnerApproved)
    assertTrue("CloudSyncSafetyGate pause MUST remain active", vm.uiState.value.isCloudSyncPaused)
    assertTrue(CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)

    // 5. Revoking owner confirmation clears approval cleanly
    vm.revokeOwnerPreFlightApproval()
    waitForCondition(5_000L) { !vm.uiState.value.preFlight.ownerApproved }
    assertFalse(vm.uiState.value.preFlightOwnerApproved)

    collector.cancel()
    File(backupPath).delete()
  }
}
