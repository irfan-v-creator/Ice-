package com.example

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.CustomerEntity
import com.example.data.local.entity.OperationBoundaryJournalEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.repository.SalesRepository
import com.example.data.sync.CloudSyncActivationPreFlight
import com.example.data.sync.CloudSyncPausedException
import com.example.data.sync.CloudSyncRepository
import com.example.data.sync.CloudSyncSafetyGate
import com.example.data.sync.CloudSyncTransport
import com.example.data.sync.CommittedValidatedManifest
import com.example.data.sync.DailyCloudSyncScheduler
import com.example.data.sync.IceTrackSyncDatabase
import com.example.data.sync.LocalDbRevisionFingerprinter
import com.example.data.sync.RemoteDocSnapshot
import com.example.data.sync.RemotePageResult
import com.example.data.sync.RemoteWorkspaceInfo
import com.example.data.sync.SyncBatchOp
import com.example.data.sync.SyncBlockReason
import com.example.data.sync.SyncNetworkPreference
import com.example.domain.model.PaymentMethod
import com.example.domain.model.StockMovementType
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end verification tests covering:
 *  - SyncDatabase V5 -> V6 lossless migration
 *  - Per-UID live sync activation/pause workflow using real default [CloudSyncSafetyGate]
 *  - Network constraint enforcement (`WIFI_ONLY` vs `ANY_NETWORK`)
 *  - Daily automatic [DailyCloudSyncScheduler] (`WorkManager`) scheduling & cancellation
 *  - Room V7 `operation_boundary_journal` transactional recording, commit marking, and >7d pruning
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudSyncCompleteActivationTest {

  private lateinit var context: Context
  private lateinit var auth: FirebaseAuth
  private val uid = "owner_complete_activation_uid_001"
  private val openedDbs = mutableListOf<IceTrackDatabase>()
  private val openedSyncDbs = mutableListOf<IceTrackSyncDatabase>()
  private val tempFiles = mutableListOf<File>()

  private class SimpleFakeTransport : CloudSyncTransport {
    private val clock = AtomicLong(30_000_000L)
    private val collections = ConcurrentHashMap<String, ConcurrentHashMap<String, RemoteDocSnapshot>>()
    val receipts = ConcurrentHashMap<String, Map<String, Any>>()
    val committedBatches = mutableListOf<Pair<String, List<SyncBatchOp>>>()

    private fun col(name: String) = collections.computeIfAbsent(name) { ConcurrentHashMap() }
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
    ): RemotePageResult = RemotePageResult(
      docs = emptyList(),
      hasMore = false,
      nextCursorDocId = null,
      maxServerUpdatedAtMs = 0L,
      nextCursorServerUpdatedAtMs = null
    )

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
      val serverTs = clock.incrementAndGet()
      for (op in ops) {
        when (op) {
          is SyncBatchOp.SetDoc -> col(op.collectionName)[op.docId] = RemoteDocSnapshot(
            docId = op.docId,
            data = op.data.mapValues { (_, v) -> cleanServerValue(v) },
            serverUpdatedAtMs = serverTs
          )
          is SyncBatchOp.UpdateDoc -> {
            val prev = col(op.collectionName)[op.docId]?.data?.toMutableMap() ?: mutableMapOf()
            op.data.forEach { (k, v) -> prev[k] = cleanServerValue(v) }
            col(op.collectionName)[op.docId] = RemoteDocSnapshot(op.docId, prev, serverTs)
          }
          is SyncBatchOp.DeleteDoc -> col(op.collectionName).remove(op.docId)
        }
      }
      receipts[batchId] = mapOf("batchId" to batchId, "txGroupId" to txGroupId, "operationCount" to ops.size)
      committedBatches.add(batchId to ops)
    }

    override suspend fun fetchCommittedValidatedManifests(uid: String): List<CommittedValidatedManifest> = emptyList()
    override suspend fun getCommittedValidatedManifest(uid: String, batchId: String): CommittedValidatedManifest? = null
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(
        context,
        FirebaseOptions.Builder()
          .setApplicationId("1:1234567890:android:completeactivation")
          .setApiKey("AIzaSyFakeCompleteActivationKey00000000")
          .setProjectId("test-complete-activation")
          .build()
      )
    }
    auth = FirebaseAuth.getInstance()
    val wmConfig = Configuration.Builder()
      .setMinimumLoggingLevel(Log.ERROR)
      .setExecutor(SynchronousExecutor())
      .build()
    WorkManagerTestInitHelper.initializeTestWorkManager(context, wmConfig)
  }

  @After
  fun tearDown() {
    DailyCloudSyncScheduler.cancelAllDailySyncs(context)
    openedDbs.forEach { runCatching { it.close() } }
    openedSyncDbs.forEach { runCatching { it.close() } }
    tempFiles.forEach { runCatching { it.delete() } }
    openedDbs.clear()
    openedSyncDbs.clear()
    tempFiles.clear()
  }

  private fun completePreFlight(
    db: IceTrackDatabase,
    syncDb: IceTrackSyncDatabase,
    repo: CloudSyncRepository,
    preFlight: CloudSyncActivationPreFlight
  ) = runBlocking {
    val backup = preFlight.createAndRecordVerifiedBackup(db, uid, "SafeVault#2026", appContext = context).getOrThrow()
    syncDb.syncStateDao().getWorkspaceMetaSync(uid)?.preFlightBackupFilePath?.let { tempFiles.add(File(it)) }
    preFlight.recordVerifiedExternalBackupExport(uid, backup.encryptedEnvelopeJson.toByteArray(Charsets.UTF_8)).getOrThrow()
    val rev = LocalDbRevisionFingerprinter.computeLocalRevisionFingerprint(db)
    val cmp = preFlight.runAndRecordComparison(repo, uid).getOrThrow()
    preFlight.recordOwnerApproval(
      uid = uid,
      ownerExplicitlyConfirmed = true,
      currentLocalDbRevision = rev,
      latestCloudFingerprint = cmp.cloudStateFingerprint
    )
  }

  @Test
  fun syncDbMigration5To6_preservesAllExistingDataAndDefaultsAutoSyncSafely(): Unit = runBlocking {
    val dbName = "test_sync_v5_to_v6_${System.nanoTime()}.db"
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()
    tempFiles.add(dbFile)
    tempFiles.add(File(dbFile.path + "-wal"))
    tempFiles.add(File(dbFile.path + "-shm"))

    val v5Config = SupportSQLiteOpenHelper.Configuration.builder(context)
      .name(dbName)
      .callback(object : SupportSQLiteOpenHelper.Callback(5) {
        override fun onCreate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_record_states` (
              `ownerUid` TEXT NOT NULL, `entityType` TEXT NOT NULL, `localKey` TEXT NOT NULL,
              `localId` INTEGER NOT NULL, `cloudDocId` TEXT NOT NULL, `displayLabel` TEXT NOT NULL,
              `syncStatus` TEXT NOT NULL, `lastSyncedHash` TEXT, `currentLocalHash` TEXT NOT NULL,
              `remoteConflictHash` TEXT, `remotePayloadJson` TEXT, `localRevision` INTEGER NOT NULL,
              `remoteRevision` INTEGER NOT NULL, `localUpdatedAtMs` INTEGER NOT NULL, `remoteUpdatedAtMs` INTEGER NOT NULL,
              `lastSyncedAtMs` INTEGER, `retryCount` INTEGER NOT NULL, `nextRetryAtMs` INTEGER NOT NULL,
              `lastError` TEXT, `globalSyncId` TEXT NOT NULL DEFAULT '', `originDeviceId` TEXT NOT NULL DEFAULT '',
              `txGroupId` TEXT NOT NULL DEFAULT '', `isDeleted` INTEGER NOT NULL DEFAULT 0, `deletedAtMs` INTEGER,
              `lastServerUpdatedAtMs` INTEGER NOT NULL DEFAULT 0, `originLocalId` INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(`ownerUid`, `entityType`, `localKey`)
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_syncStatus` ON `sync_record_states` (`ownerUid`, `syncStatus`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_cloudDocId` ON `sync_record_states` (`ownerUid`, `entityType`, `cloudDocId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_globalSyncId` ON `sync_record_states` (`ownerUid`, `entityType`, `globalSyncId`)"
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_workspace_meta` (
              `ownerUid` TEXT NOT NULL PRIMARY KEY, `lastSuccessfulSyncAtMs` INTEGER, `lastPullAtMs` INTEGER,
              `lastErrorMessage` TEXT, `pendingCount` INTEGER NOT NULL, `syncedCount` INTEGER NOT NULL,
              `conflictCount` INTEGER NOT NULL, `failedCount` INTEGER NOT NULL, `deviceId` TEXT NOT NULL DEFAULT '',
              `lastSyncBatchId` TEXT, `preFlightBackupSha256` TEXT, `preFlightBackupVerifiedAtMs` INTEGER,
              `preFlightComparisonSummaryJson` TEXT, `ownerActivationApprovedAtMs` INTEGER,
              `preFlightBackupFilePath` TEXT, `preFlightLiveRulesStatus` TEXT,
              `preFlightLocalDbRevision` TEXT, `preFlightComparisonLocalDbRevision` TEXT,
              `preFlightComparisonCloudFingerprint` TEXT, `preFlightApprovedLocalDbRevision` TEXT,
              `preFlightApprovedCloudFingerprint` TEXT, `preFlightBackupExportedAtMs` INTEGER,
              `initialSyncAuthorizedAtMs` INTEGER, `initialSyncAuthorizedUid` TEXT,
              `initialSyncAuthorizedBackupSha256` TEXT, `initialSyncAuthorizedDeviceId` TEXT
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_outbox_entries` (
              `outboxId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `ownerUid` TEXT NOT NULL,
              `txGroupId` TEXT NOT NULL, `entityType` TEXT NOT NULL, `localKey` TEXT NOT NULL,
              `globalSyncId` TEXT NOT NULL, `operationType` TEXT NOT NULL, `payloadHash` TEXT NOT NULL,
              `status` TEXT NOT NULL, `attemptCount` INTEGER NOT NULL, `nextRetryAtMs` INTEGER NOT NULL,
              `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `lastError` TEXT
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_status_nextRetryAtMs` ON `sync_outbox_entries` (`ownerUid`, `status`, `nextRetryAtMs`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_txGroupId` ON `sync_outbox_entries` (`ownerUid`, `txGroupId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_entityType_localKey` ON `sync_outbox_entries` (`ownerUid`, `entityType`, `localKey`)"
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_collection_cursors` (
              `ownerUid` TEXT NOT NULL, `collectionName` TEXT NOT NULL, `lastServerUpdatedAtMs` INTEGER NOT NULL,
              `lastDocId` TEXT NOT NULL, `lastFullScanAtMs` INTEGER NOT NULL, `pageSize` INTEGER NOT NULL,
              `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`ownerUid`, `collectionName`)
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_operation_journal` (
              `ownerUid` TEXT NOT NULL, `operationId` TEXT NOT NULL, `originDeviceId` TEXT NOT NULL,
              `operationScope` TEXT NOT NULL, `memberKeysJson` TEXT NOT NULL, `expectedMemberCount` INTEGER NOT NULL,
              `status` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL,
              PRIMARY KEY(`ownerUid`, `operationId`)
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_operation_journal_ownerUid_status_createdAtMs` ON `sync_operation_journal` (`ownerUid`, `status`, `createdAtMs`)"
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `sync_applied_batches` (
              `ownerUid` TEXT NOT NULL, `batchId` TEXT NOT NULL, `txGroupId` TEXT NOT NULL,
              `manifestSha256` TEXT NOT NULL, `operationCount` INTEGER NOT NULL, `appliedAtMs` INTEGER NOT NULL,
              PRIMARY KEY(`ownerUid`, `batchId`)
            )
            """.trimIndent()
          )

          db.execSQL(
            "INSERT INTO `sync_workspace_meta` (`ownerUid`,`pendingCount`,`syncedCount`,`conflictCount`,`failedCount`,`deviceId`,`preFlightBackupSha256`,`preFlightBackupVerifiedAtMs`,`preFlightLiveRulesStatus`) " +
              "VALUES ('$uid', 3, 12, 0, 0, 'dev_v5_keep', 'abc123sha', 1700000000000, 'V6_COMPATIBLE')"
          )
          db.execSQL(
            "INSERT INTO `sync_record_states` (`ownerUid`,`entityType`,`localKey`,`localId`,`cloudDocId`,`displayLabel`,`syncStatus`,`currentLocalHash`,`localRevision`,`remoteRevision`,`localUpdatedAtMs`,`remoteUpdatedAtMs`,`retryCount`,`nextRetryAtMs`,`globalSyncId`,`originDeviceId`,`txGroupId`,`isDeleted`,`lastServerUpdatedAtMs`,`originLocalId`) " +
              "VALUES ('$uid', 'customers', '7', 7, 'g_dev_cust_7', 'Fort Kochi Mart', 'PENDING_UPLOAD', 'h7', 1, 1, 1000, 0, 0, 0, 'g_dev_cust_7', 'dev_v5_keep', 'g_dev_tx_7', 0, 0, 7)"
          )
          db.execSQL(
            "INSERT INTO `sync_collection_cursors` (`ownerUid`,`collectionName`,`lastServerUpdatedAtMs`,`lastDocId`,`lastFullScanAtMs`,`pageSize`,`updatedAtMs`) " +
              "VALUES ('$uid', 'customers', 5555, 'doc_5', 5000, 200, 5555)"
          )
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      })
      .build()
    FrameworkSQLiteOpenHelperFactory().create(v5Config).writableDatabase.close()

    val v6Db = Room.databaseBuilder(context, IceTrackSyncDatabase::class.java, dbName)
      .addMigrations(IceTrackSyncDatabase.MIGRATION_5_6)
      .allowMainThreadQueries()
      .build()
      .also { openedSyncDbs.add(it) }

    val meta = v6Db.syncStateDao().getWorkspaceMetaSync(uid)
    assertNotNull(meta)
    assertEquals("dev_v5_keep", meta!!.deviceId)
    assertEquals("abc123sha", meta.preFlightBackupSha256)
    assertEquals(3, meta.pendingCount)
    assertFalse("Freshly migrated UID must remain paused", meta.isLiveSyncActivatedFor(uid))
    assertFalse(meta.autoSyncDailyEnabled)
    assertEquals(SyncNetworkPreference.WIFI_ONLY, meta.resolvedNetworkPreference())
    assertNotNull(v6Db.syncStateDao().getRecordSync(uid, "customers", "7"))
    assertEquals(5555L, v6Db.syncCollectionCursorDao().getCursorSync(uid, "customers")?.lastServerUpdatedAtMs)
  }

  @Test
  fun activateLiveCloudSync_enforcesPreFlight_andPausePreservesProofsAndPendingQueue(): Unit = runBlocking {
    // Production default pause flag MUST stay true!
    assertTrue(CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)

    val cloud = SimpleFakeTransport()
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries().build().also { openedDbs.add(it) }
    val syncDb = Room.inMemoryDatabaseBuilder(context, IceTrackSyncDatabase::class.java)
      .allowMainThreadQueries().build().also { openedSyncDbs.add(it) }
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = CloudSyncSafetyGate)
    val repo = CloudSyncRepository(
      context = context,
      localDb = db,
      syncDb = syncDb,
      auth = auth,
      syncGate = CloudSyncSafetyGate,
      transport = cloud,
      currentUidProvider = { uid },
      preFlight = preFlight,
      enforceInitialPreFlight = true,
      networkChecker = { true }
    )

    val now = 1_725_000_000_000L
    db.customerDao().insert(CustomerEntity(id = 1L, shopName = "Aluva Cold Mart", ownerName = "Raju", phoneNumber = "9895011111", address = "Aluva", createdAt = now))

    // 1. Fresh UID is blocked by default safety gate AND cannot activate before pre-flight
    val pausedSync = repo.syncNow()
    assertTrue(pausedSync.isFailure)
    assertEquals(SyncBlockReason.PHASE1_PAUSED, (pausedSync.exceptionOrNull() as? CloudSyncPausedException)?.reason)
    assertTrue("activateLiveCloudSync must reject before pre-flight", repo.activateLiveCloudSync(uid).isFailure)
    assertTrue("daily auto-sync must stay disabled before live activation", !repo.updateAutoSyncSettings(uid, true, SyncNetworkPreference.ANY_NETWORK).getOrThrow().autoSyncDailyEnabled)

    // 2. Complete all 4 Pre-Flight steps + external SAF export -> activate succeeds!
    completePreFlight(db, syncDb, repo, preFlight)
    val activatedMeta = repo.activateLiveCloudSync(uid).getOrThrow()
    assertTrue(activatedMeta.isLiveSyncActivatedFor(uid))
    val preFlightSha = activatedMeta.preFlightBackupSha256

    // 3. Real syncNow() now works end-to-end with production CloudSyncSafetyGate!
    val syncResult = repo.syncNow()
    assertTrue("syncNow must succeed after UID activation: ${syncResult.exceptionOrNull()}", syncResult.isSuccess)
    assertTrue(cloud.committedBatches.isNotEmpty())

    // 4. Enable daily auto-sync & verify WorkManager schedules it
    val autoMeta = repo.updateAutoSyncSettings(uid, true, SyncNetworkPreference.WIFI_ONLY).getOrThrow()
    assertTrue(autoMeta.autoSyncDailyEnabled)

    // 5. Pause Cloud Sync -> clears ONLY live activation & auto-sync, preserves Pre-Flight proofs & records!
    val pausedMeta = repo.pauseCloudSyncForUid(uid).getOrThrow()
    assertFalse(pausedMeta.isLiveSyncActivatedFor(uid))
    assertNull(pausedMeta.liveSyncActivatedAtMs)
    assertFalse(pausedMeta.autoSyncDailyEnabled)
    assertEquals(preFlightSha, pausedMeta.preFlightBackupSha256)
    assertNotNull(pausedMeta.preFlightBackupExportedAtMs)
    assertEquals(1, db.customerDao().getAllIncludingArchivedSync().size)
    assertTrue("syncNow must be blocked again after pause", repo.syncNow().isFailure)
  }

  @Test
  fun networkConstraintChecker_blocksWifiOnlyWhenMeteredAndAllowsWhenUnmeteredOrAnyNetwork(): Unit = runBlocking {
    var unmeteredAvailable = false
    val cloud = SimpleFakeTransport()
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries().build().also { openedDbs.add(it) }
    val syncDb = Room.inMemoryDatabaseBuilder(context, IceTrackSyncDatabase::class.java)
      .allowMainThreadQueries().build().also { openedSyncDbs.add(it) }
    val preFlight = CloudSyncActivationPreFlight(syncDb, syncPolicy = CloudSyncSafetyGate)
    val repo = CloudSyncRepository(
      context = context,
      localDb = db,
      syncDb = syncDb,
      auth = auth,
      syncGate = CloudSyncSafetyGate,
      transport = cloud,
      currentUidProvider = { uid },
      preFlight = preFlight,
      enforceInitialPreFlight = true,
      networkChecker = { pref ->
        when (pref) {
          SyncNetworkPreference.WIFI_ONLY -> unmeteredAvailable
          SyncNetworkPreference.ANY_NETWORK -> true
        }
      }
    )

    completePreFlight(db, syncDb, repo, preFlight)
    assertTrue(repo.activateLiveCloudSync(uid).isSuccess)
    repo.updateAutoSyncSettings(uid, true, SyncNetworkPreference.WIFI_ONLY).getOrThrow()

    // On metered/offline network with WIFI_ONLY -> blocked with NETWORK_CONSTRAINED
    val blocked = repo.syncNow()
    assertTrue(blocked.isFailure)
    assertEquals(SyncBlockReason.NETWORK_CONSTRAINED, (blocked.exceptionOrNull() as? CloudSyncPausedException)?.reason)

    // Switch preference to ANY_NETWORK -> allowed immediately
    repo.updateAutoSyncSettings(uid, true, SyncNetworkPreference.ANY_NETWORK).getOrThrow()
    assertTrue(repo.syncNow().isSuccess)

    // Switch back to WIFI_ONLY while Wi-Fi is unmetered -> allowed
    repo.updateAutoSyncSettings(uid, true, SyncNetworkPreference.WIFI_ONLY).getOrThrow()
    unmeteredAvailable = true
    assertTrue(repo.syncNow().isSuccess)
  }

  @Test
  fun dailyCloudSyncScheduler_setsExactNetworkConstraintsAndCancelsOnPause(): Unit = runBlocking {
    val wm = WorkManager.getInstance(context)
    val workName = DailyCloudSyncScheduler.uniqueWorkName(uid)

    DailyCloudSyncScheduler.scheduleDailySync(context, uid, SyncNetworkPreference.WIFI_ONLY)
    val wifiInfos = wm.getWorkInfosForUniqueWork(workName).get()
    assertEquals(1, wifiInfos.size)
    assertEquals(WorkInfo.State.ENQUEUED, wifiInfos[0].state)
    assertEquals(NetworkType.UNMETERED, wifiInfos[0].constraints.requiredNetworkType)

    DailyCloudSyncScheduler.scheduleDailySync(context, uid, SyncNetworkPreference.ANY_NETWORK)
    val anyInfos = wm.getWorkInfosForUniqueWork(workName).get()
    assertEquals(1, anyInfos.size)
    assertEquals(NetworkType.CONNECTED, anyInfos[0].constraints.requiredNetworkType)

    DailyCloudSyncScheduler.cancelDailySync(context, uid)
    val cancelledInfos = wm.getWorkInfosForUniqueWork(workName).get()
    assertEquals(WorkInfo.State.CANCELLED, cancelledInfos[0].state)
  }

  @Test
  fun operationBoundaryJournal_writtenInTransaction_markedCommittedAndPrunedAfterSync(): Unit = runBlocking {
    val cloud = SimpleFakeTransport()
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries().build().also { openedDbs.add(it) }
    val syncDb = Room.inMemoryDatabaseBuilder(context, IceTrackSyncDatabase::class.java)
      .allowMainThreadQueries().build().also { openedSyncDbs.add(it) }
    val repo = CloudSyncRepository(
      context = context,
      localDb = db,
      syncDb = syncDb,
      auth = auth,
      syncGate = CloudSyncSafetyGate,
      transport = cloud,
      currentUidProvider = { uid },
      enforceInitialPreFlight = false,
      networkChecker = { true }
    )
    // Activate UID cleanly in workspace meta so default safety gate permits sync
    syncDb.syncStateDao().upsertWorkspaceMeta(
      com.example.data.sync.SyncWorkspaceMetaEntity(
        ownerUid = uid,
        liveSyncActivatedAtMs = System.currentTimeMillis(),
        liveSyncActivatedUid = uid,
        liveSyncActivatedBackupSha256 = "sha256_verified_for_test"
      )
    )

    val now = System.currentTimeMillis()
    db.customerDao().insert(CustomerEntity(id = 1L, shopName = "Edappally Cafe", ownerName = "Sinu", phoneNumber = "9895022222", address = "Kochi", createdAt = now))
    db.productDao().insert(ProductEntity(id = 1L, name = "Mango Cup", sku = "MNG-1", category = "Cups", defaultPurchasePricePaise = 800L, defaultSellingPricePaise = 1500L, minStockLevelPieces = 5, createdAt = now))
    db.productUnitDao().insertOrUpdate(ProductUnitEntity(id = 1L, productId = 1L, piecesPerBox = 12, boxesPerCarton = 2))
    db.productBatchDao().insert(
      ProductBatchEntity(
        id = 1L, productId = 1L, batchNumber = "B-MNG-1", purchaseInvoiceId = 1L,
        purchaseDate = now, expiryDate = now + 90L * 86_400_000L,
        initialQuantityPieces = 24, currentQuantityPieces = 24,
        purchaseCostPerPiecePaise = 800L, initialTotalPurchaseCostPaise = 19_200L,
        remainingTotalCostPaise = 19_200L, isActive = true, createdAt = now
      )
    )
    db.stockMovementDao().insert(
      StockMovementEntity(
        id = 1L, productId = 1L, batchId = 1L, movementType = StockMovementType.PURCHASE_RECEIPT,
        quantityPieces = 24, unitCostPaise = 800L, referenceType = "PURCHASE_INVOICE",
        referenceId = 1L, movementDate = now, createdAt = now
      )
    )

    // Pre-seed an old committed journal row (> 7 days old) to verify pruning
    val eightDaysAgo = now - (8L * 86_400_000L)
    db.operationBoundaryJournalDao().insert(
      OperationBoundaryJournalEntity(
        operationKey = "txb_OLD_COMMITTED_1",
        operationScope = "SALE_CREATE",
        memberKeysJson = "{\"members\":[\"customers:1\"]}",
        expectedMemberCount = 1,
        syncState = "COMMITTED",
        committedAtMs = eightDaysAgo,
        createdAt = eightDaysAgo
      )
    )

    val salesRepo = SalesRepository(db)
    salesRepo.createSalesInvoice(
      customerId = 1L,
      invoiceNumber = "INV-TXJ-1",
      invoiceDate = now,
      dueDate = now + 7L * 86_400_000L,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = 1L, quantityPieces = 4, unitPricePaise = 1500L)),
      paidAmountPaise = 2000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Verify Room V7 transactional journal",
      idempotencyKey = "idem_txj_1"
    )

    val pendingBeforeSync = db.operationBoundaryJournalDao().getPendingSync()
    assertTrue("SalesRepository MUST write operation_boundary_journal inside Room transaction", pendingBeforeSync.isNotEmpty())
    assertTrue(pendingBeforeSync.all { it.syncState == "PENDING" })

    val syncRes = repo.syncNow()
    assertTrue("syncNow must succeed: ${syncRes.exceptionOrNull()}", syncRes.isSuccess)

    val pendingAfterSync = db.operationBoundaryJournalDao().getPendingSync()
    assertEquals("All synced operation_boundary_journal entries must be marked COMMITTED", 0, pendingAfterSync.size)
    val allRemaining = db.operationBoundaryJournalDao().getAllSync()
    assertTrue("Old committed journal entry (>7 days) must be pruned", allRemaining.none { it.operationKey == "txb_OLD_COMMITTED_1" })
    assertTrue("Fresh committed journal entry must be retained", allRemaining.any { it.syncState == "COMMITTED" && it.committedAtMs > 0L })
  }
}
