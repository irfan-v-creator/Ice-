package com.example.data.sync

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.engine.SyncStatus
import kotlinx.coroutines.flow.Flow
import java.util.UUID

object SyncIdentityGenerator {
  fun newDeviceId(): String =
    "dev_" + UUID.randomUUID().toString().replace("-", "").take(12)

  fun newGlobalSyncId(deviceId: String, entityType: String): String {
    val cleanDev = deviceId.replace(Regex("[^a-zA-Z0-9]"), "").take(12).ifBlank { "dev" }
    val cleanEnt = entityType.replace(Regex("[^a-zA-Z0-9]"), "").take(16).ifBlank { "rec" }
    val rand = UUID.randomUUID().toString().replace("-", "").take(16)
    return "${cleanDev}_${cleanEnt}_${rand}".take(120)
  }

  fun newBatchId(deviceId: String): String {
    val cleanDev = deviceId.replace(Regex("[^a-zA-Z0-9]"), "").take(12).ifBlank { "dev" }
    val rand = UUID.randomUUID().toString().replace("-", "").take(16)
    return "batch_${cleanDev}_${rand}".take(120)
  }

  fun sanitizeDocId(raw: String): String =
    raw.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "default" }.take(128)
}

@Entity(
  tableName = "sync_record_states",
  primaryKeys = ["ownerUid", "entityType", "localKey"],
  indices = [
    Index(value = ["ownerUid", "syncStatus"]),
    Index(value = ["ownerUid", "entityType", "cloudDocId"]),
    Index(value = ["ownerUid", "entityType", "globalSyncId"])
  ]
)
data class SyncRecordStateEntity(
  val ownerUid: String,
  val entityType: String,
  val localKey: String,
  val localId: Long,
  val cloudDocId: String,
  val displayLabel: String,
  val syncStatus: String = SyncStatus.PENDING_UPLOAD.name,
  val lastSyncedHash: String? = null,
  val currentLocalHash: String = "",
  val remoteConflictHash: String? = null,
  val remotePayloadJson: String? = null,
  val localRevision: Int = 1,
  val remoteRevision: Int = 1,
  val localUpdatedAtMs: Long = 0L,
  val remoteUpdatedAtMs: Long = 0L,
  val lastSyncedAtMs: Long? = null,
  val retryCount: Int = 0,
  val nextRetryAtMs: Long = 0L,
  val lastError: String? = null,
  // V2 fields: Stable global identity, multi-device origin, atomic transaction group & tombstones
  val globalSyncId: String = "",
  val originDeviceId: String = "",
  val txGroupId: String = "",
  val isDeleted: Boolean = false,
  val deletedAtMs: Long? = null,
  val lastServerUpdatedAtMs: Long = 0L
)

@Entity(
  tableName = "sync_workspace_meta",
  primaryKeys = ["ownerUid"]
)
data class SyncWorkspaceMetaEntity(
  val ownerUid: String,
  val lastSuccessfulSyncAtMs: Long? = null,
  val lastPullAtMs: Long? = null,
  val lastErrorMessage: String? = null,
  val pendingCount: Int = 0,
  val syncedCount: Int = 0,
  val conflictCount: Int = 0,
  val failedCount: Int = 0,
  // V2 fields: persistent device identity & pre-activation safety pre-flight proofs
  val deviceId: String = "",
  val lastSyncBatchId: String? = null,
  val preFlightBackupSha256: String? = null,
  val preFlightBackupVerifiedAtMs: Long? = null,
  val preFlightComparisonSummaryJson: String? = null,
  val ownerActivationApprovedAtMs: Long? = null
)

@Entity(
  tableName = "sync_outbox_entries",
  indices = [
    Index(value = ["ownerUid", "status", "nextRetryAtMs"]),
    Index(value = ["ownerUid", "txGroupId"]),
    Index(value = ["ownerUid", "entityType", "localKey"])
  ]
)
data class SyncOutboxEntryEntity(
  @androidx.room.PrimaryKey(autoGenerate = true)
  val outboxId: Long = 0L,
  val ownerUid: String,
  val txGroupId: String,
  val entityType: String,
  val localKey: String,
  val globalSyncId: String,
  val operationType: String, // "UPSERT" or "DELETE"
  val payloadHash: String,
  val status: String = "PENDING", // "PENDING", "IN_FLIGHT", "COMMITTED", "FAILED"
  val attemptCount: Int = 0,
  val nextRetryAtMs: Long = 0L,
  val createdAtMs: Long,
  val updatedAtMs: Long,
  val lastError: String? = null
)

@Entity(
  tableName = "sync_collection_cursors",
  primaryKeys = ["ownerUid", "collectionName"]
)
data class SyncCollectionCursorEntity(
  val ownerUid: String,
  val collectionName: String,
  val lastServerUpdatedAtMs: Long = 0L,
  val lastDocId: String = "",
  val lastFullScanAtMs: Long = 0L,
  val pageSize: Int = 200,
  val updatedAtMs: Long = 0L
)

@Dao
interface SyncStateDao {
  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid")
  suspend fun getAllForUserSync(uid: String): List<SyncRecordStateEntity>

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND entityType = :entityType")
  suspend fun getAllForEntitySync(uid: String, entityType: String): List<SyncRecordStateEntity>

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND entityType = :entityType AND localKey = :localKey LIMIT 1")
  suspend fun getRecordSync(uid: String, entityType: String, localKey: String): SyncRecordStateEntity?

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND entityType = :entityType AND globalSyncId = :globalSyncId LIMIT 1")
  suspend fun getRecordByGlobalSyncIdSync(uid: String, entityType: String, globalSyncId: String): SyncRecordStateEntity?

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND entityType = :entityType AND cloudDocId = :cloudDocId LIMIT 1")
  suspend fun getRecordByCloudDocIdSync(uid: String, entityType: String, cloudDocId: String): SyncRecordStateEntity?

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND syncStatus = 'CONFLICT' ORDER BY localUpdatedAtMs DESC")
  fun observeConflicts(uid: String): Flow<List<SyncRecordStateEntity>>

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND syncStatus = 'CONFLICT' ORDER BY localUpdatedAtMs DESC")
  suspend fun getConflictsSync(uid: String): List<SyncRecordStateEntity>

  @Query("SELECT * FROM sync_record_states WHERE ownerUid = :uid AND txGroupId = :txGroupId AND syncStatus = 'CONFLICT'")
  suspend fun getConflictsByTxGroupSync(uid: String, txGroupId: String): List<SyncRecordStateEntity>

  @Query("SELECT COUNT(*) FROM sync_record_states WHERE ownerUid = :uid AND syncStatus = :status")
  suspend fun countByStatusSync(uid: String, status: String): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRecord(record: SyncRecordStateEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertAllRecords(records: List<SyncRecordStateEntity>)

  @Query("DELETE FROM sync_record_states WHERE ownerUid = :uid")
  suspend fun clearForUser(uid: String)

  @Query("SELECT * FROM sync_workspace_meta WHERE ownerUid = :uid LIMIT 1")
  fun observeWorkspaceMeta(uid: String): Flow<SyncWorkspaceMetaEntity?>

  @Query("SELECT * FROM sync_workspace_meta WHERE ownerUid = :uid LIMIT 1")
  suspend fun getWorkspaceMetaSync(uid: String): SyncWorkspaceMetaEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertWorkspaceMeta(meta: SyncWorkspaceMetaEntity)
}

@Dao
interface SyncOutboxDao {
  @Query("SELECT * FROM sync_outbox_entries WHERE ownerUid = :uid AND status IN ('PENDING', 'FAILED') AND nextRetryAtMs <= :nowMs ORDER BY createdAtMs ASC, outboxId ASC")
  suspend fun getRunnableEntriesSync(uid: String, nowMs: Long): List<SyncOutboxEntryEntity>

  @Query("SELECT * FROM sync_outbox_entries WHERE ownerUid = :uid AND status != 'COMMITTED' ORDER BY createdAtMs ASC, outboxId ASC")
  suspend fun getUncommittedEntriesSync(uid: String): List<SyncOutboxEntryEntity>

  @Query("SELECT * FROM sync_outbox_entries WHERE ownerUid = :uid AND entityType = :entityType AND localKey = :localKey AND status != 'COMMITTED' LIMIT 1")
  suspend fun getActiveEntryForRecordSync(uid: String, entityType: String, localKey: String): SyncOutboxEntryEntity?

  @Query("SELECT COUNT(*) FROM sync_outbox_entries WHERE ownerUid = :uid AND status IN ('PENDING', 'FAILED', 'IN_FLIGHT')")
  suspend fun countUncommittedSync(uid: String): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entry: SyncOutboxEntryEntity): Long

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertAll(entries: List<SyncOutboxEntryEntity>)

  @Query("UPDATE sync_outbox_entries SET status = :status, updatedAtMs = :nowMs, lastError = :lastError, attemptCount = attemptCount + :attemptDelta, nextRetryAtMs = :nextRetryAtMs WHERE outboxId IN (:ids)")
  suspend fun updateBatchStatus(
    ids: List<Long>,
    status: String,
    nowMs: Long,
    lastError: String?,
    attemptDelta: Int,
    nextRetryAtMs: Long
  )

  @Query("UPDATE sync_outbox_entries SET status = 'PENDING', updatedAtMs = :nowMs WHERE ownerUid = :uid AND status = 'IN_FLIGHT'")
  suspend fun recoverStuckInFlightSync(uid: String, nowMs: Long): Int

  @Query("DELETE FROM sync_outbox_entries WHERE ownerUid = :uid AND status = 'COMMITTED' AND updatedAtMs < :olderThanMs")
  suspend fun pruneCommittedBeforeSync(uid: String, olderThanMs: Long)
}

@Dao
interface SyncCollectionCursorDao {
  @Query("SELECT * FROM sync_collection_cursors WHERE ownerUid = :uid AND collectionName = :collectionName LIMIT 1")
  suspend fun getCursorSync(uid: String, collectionName: String): SyncCollectionCursorEntity?

  @Query("SELECT * FROM sync_collection_cursors WHERE ownerUid = :uid")
  suspend fun getAllForUserSync(uid: String): List<SyncCollectionCursorEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(cursor: SyncCollectionCursorEntity)

  @Query("DELETE FROM sync_collection_cursors WHERE ownerUid = :uid")
  suspend fun clearForUser(uid: String)
}

/**
 * Companion Room database storing per-user Firestore sync state, stable global IDs,
 * transactional outbox entries, incremental collection cursors, retry backoff schedules,
 * and pre-activation safety gate proofs.
 *
 * Kept strictly separate from [com.example.data.local.IceTrackDatabase] so Room V6 financial
 * schemas (28 tables) and offline JSON backup compatibility remain 100% untouched.
 */
@Database(
  entities = [
    SyncRecordStateEntity::class,
    SyncWorkspaceMetaEntity::class,
    SyncOutboxEntryEntity::class,
    SyncCollectionCursorEntity::class
  ],
  version = 2,
  exportSchema = false
)
abstract class IceTrackSyncDatabase : RoomDatabase() {
  abstract fun syncStateDao(): SyncStateDao
  abstract fun syncOutboxDao(): SyncOutboxDao
  abstract fun syncCollectionCursorDao(): SyncCollectionCursorDao

  companion object {
    const val LEGACY_GLOBAL_SYNC_DB_NAME = "icetrack_sync.db"

    /**
     * Lossless V1 -> V2 migration preserving ALL existing sync_record_states (e.g. pending
     * upload queues) and sync_workspace_meta while adding stable globalSyncId, originDeviceId,
     * txGroupId, deletion tombstone columns, transactional outbox table, and incremental cursors.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        // 1. Expand sync_record_states losslessly (preserving all existing pending/synced/conflict rows)
        db.execSQL("ALTER TABLE `sync_record_states` ADD COLUMN `globalSyncId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `sync_record_states` ADD COLUMN `originDeviceId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `sync_record_states` ADD COLUMN `txGroupId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `sync_record_states` ADD COLUMN `isDeleted` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `sync_record_states` ADD COLUMN `deletedAtMs` INTEGER")
        db.execSQL("ALTER TABLE `sync_record_states` ADD COLUMN `lastServerUpdatedAtMs` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sync_record_states_ownerUid_entityType_globalSyncId` " +
            "ON `sync_record_states` (`ownerUid`, `entityType`, `globalSyncId`)"
        )

        // 2. Expand sync_workspace_meta losslessly
        db.execSQL("ALTER TABLE `sync_workspace_meta` ADD COLUMN `deviceId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `sync_workspace_meta` ADD COLUMN `lastSyncBatchId` TEXT")
        db.execSQL("ALTER TABLE `sync_workspace_meta` ADD COLUMN `preFlightBackupSha256` TEXT")
        db.execSQL("ALTER TABLE `sync_workspace_meta` ADD COLUMN `preFlightBackupVerifiedAtMs` INTEGER")
        db.execSQL("ALTER TABLE `sync_workspace_meta` ADD COLUMN `preFlightComparisonSummaryJson` TEXT")
        db.execSQL("ALTER TABLE `sync_workspace_meta` ADD COLUMN `ownerActivationApprovedAtMs` INTEGER")

        // 3. Create transactional outbox table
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
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_status_nextRetryAtMs` " +
            "ON `sync_outbox_entries` (`ownerUid`, `status`, `nextRetryAtMs`)"
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_txGroupId` " +
            "ON `sync_outbox_entries` (`ownerUid`, `txGroupId`)"
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_sync_outbox_entries_ownerUid_entityType_localKey` " +
            "ON `sync_outbox_entries` (`ownerUid`, `entityType`, `localKey`)"
        )

        // 4. Create incremental pagination cursors table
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
      }
    }

    private data class ManagedSyncDbHandle(
      val db: IceTrackSyncDatabase,
      val queryExecutor: com.example.data.local.TrackingExecutorService,
      val transactionExecutor: com.example.data.local.TrackingExecutorService
    )

    private val openInstances = mutableMapOf<String, ManagedSyncDbHandle>()

    @Deprecated(
      message = "Global unauthenticated sync database access is prohibited. Use openForUid(context, uid).",
      level = DeprecationLevel.ERROR
    )
    fun getInstance(context: Context): IceTrackSyncDatabase {
      throw IllegalStateException(
        "Unauthenticated global IceTrackSyncDatabase access is prohibited. Sign in and use SessionScopeManager."
      )
    }

    fun openForUid(context: Context, uid: String): IceTrackSyncDatabase {
      val trimmedUid = uid.trim()
      require(trimmedUid.isNotEmpty()) { "Cannot open sync database without a valid authenticated UID." }
      val uidHash = com.example.data.local.DatabaseIntegrityManager.uidToSafeHash(trimmedUid)
      val dbName = com.example.data.local.DatabaseIntegrityManager.uidSyncDbName(trimmedUid)
      return synchronized(openInstances) {
        val existing = openInstances[uidHash]
        if (existing != null && existing.db.isOpen && !existing.queryExecutor.isShutdown && !existing.transactionExecutor.isShutdown) {
          existing.db
        } else {
          val queryExecutor = com.example.data.local.TrackingExecutorService.createAsyncPool("icetrack-sync-$uidHash-q", 2)
          val transactionExecutor = com.example.data.local.TrackingExecutorService.createAsyncPool("icetrack-sync-$uidHash-tx", 1)
          val built = buildSyncDatabase(context.applicationContext, dbName, queryExecutor, transactionExecutor)
          try {
            val report = com.example.data.local.DatabaseIntegrityManager.verifyIntegrity(built.openHelper.writableDatabase)
            if (!report.isHealthy) {
              throw IllegalStateException(
                "Sync database integrity verification failed for account ($uidHash): ${report.integrityMessage}"
              )
            }
          } catch (t: Throwable) {
            runCatching { built.close() }
            runCatching { queryExecutor.shutdown() }
            runCatching { transactionExecutor.shutdown() }
            throw t
          }
          openInstances[uidHash] = ManagedSyncDbHandle(built, queryExecutor, transactionExecutor)
          built
        }
      }
    }

    fun closeForUid(uid: String): Result<Unit> {
      val trimmedUid = uid.trim()
      if (trimmedUid.isEmpty()) return Result.success(Unit)
      val uidHash = com.example.data.local.DatabaseIntegrityManager.uidToSafeHash(trimmedUid)
      val handle = synchronized(openInstances) { openInstances[uidHash] } ?: return Result.success(Unit)
      val idle = com.example.data.local.DatabaseIntegrityManager.awaitExecutorsIdle(
        queryExecutor = handle.queryExecutor,
        transactionExecutor = handle.transactionExecutor,
        timeoutMs = 3_000L
      )
      if (!idle) {
        return Result.failure(
          IllegalStateException(
            "Timed out waiting for in-flight sync DB tasks before close " +
              "(query=${handle.queryExecutor.activeTaskCount()}, tx=${handle.transactionExecutor.activeTaskCount()})."
          )
        )
      }
      val closeResult = com.example.data.local.DatabaseIntegrityManager.closeSafely(handle.db)
      if (closeResult.isSuccess) {
        synchronized(openInstances) {
          if (openInstances[uidHash] === handle) {
            openInstances.remove(uidHash)
          }
        }
        runCatching { handle.queryExecutor.shutdown() }
        runCatching { handle.transactionExecutor.shutdown() }
      }
      return closeResult
    }

    internal fun openLegacySyncDatabase(context: Context): IceTrackSyncDatabase {
      return buildSyncDatabase(context.applicationContext, LEGACY_GLOBAL_SYNC_DB_NAME)
    }

    internal fun buildSyncDatabase(
      context: Context,
      dbName: String,
      queryExecutor: java.util.concurrent.Executor? = null,
      transactionExecutor: java.util.concurrent.Executor? = null
    ): IceTrackSyncDatabase {
      val builder = Room.databaseBuilder(
        context.applicationContext,
        IceTrackSyncDatabase::class.java,
        dbName
      )
        .addMigrations(MIGRATION_1_2)
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
      if (queryExecutor != null) {
        builder.setQueryExecutor(queryExecutor)
      }
      if (transactionExecutor != null) {
        builder.setTransactionExecutor(transactionExecutor)
      }
      return builder.build()
    }
  }
}
