package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.local.dao.AppSettingDao
import com.example.data.local.dao.CreditDebitNoteDao
import com.example.data.local.dao.CustomerDao
import com.example.data.local.dao.CustomerPaymentReminderDao
import com.example.data.local.dao.CustomerProductPriceDao
import com.example.data.local.dao.ExpenseDao
import com.example.data.local.dao.FinancialAdjustmentEventDao
import com.example.data.local.dao.FinancialAuditLogDao
import com.example.data.local.dao.FinancialInvoiceBaselineDao
import com.example.data.local.dao.FinancialOperationDao
import com.example.data.local.dao.OperationBoundaryJournalDao
import com.example.data.local.dao.PaymentAllocationDao
import com.example.data.local.dao.ProductBatchDao
import com.example.data.local.dao.ProductDao
import com.example.data.local.dao.ProductSupplierDao
import com.example.data.local.dao.ProductUnitDao
import com.example.data.local.dao.PurchaseInvoiceDao
import com.example.data.local.dao.PurchaseInvoiceItemDao
import com.example.data.local.dao.PurchaseReturnDao
import com.example.data.local.dao.RefundRecordDao
import com.example.data.local.dao.SalesInvoiceDao
import com.example.data.local.dao.SalesInvoiceItemDao
import com.example.data.local.dao.SalesReturnDao
import com.example.data.local.dao.StockMovementDao
import com.example.data.local.dao.SubledgerDao
import com.example.data.local.dao.SupplierDao
import com.example.data.local.entity.AppSettingEntity
import com.example.data.local.entity.CreditDebitNoteEntity
import com.example.data.local.entity.CustomerEntity
import com.example.data.local.entity.CustomerPaymentReminderEntity
import com.example.data.local.entity.CustomerPaymentReminderInvoiceEntity
import com.example.data.local.entity.CustomerProductPriceEntity
import com.example.data.local.entity.ExpenseEntity
import com.example.data.local.entity.FinancialAdjustmentEventEntity
import com.example.data.local.entity.FinancialAuditLogEntity
import com.example.data.local.entity.FinancialInvoiceBaselineEntity
import com.example.data.local.entity.FinancialOperationEntity
import com.example.data.local.entity.OperationBoundaryJournalEntity
import com.example.data.local.entity.PaymentAllocationEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductSupplierEntity
import com.example.data.local.entity.ProductUnitEntity
import com.example.data.local.entity.PurchaseInvoiceEntity
import com.example.data.local.entity.PurchaseInvoiceItemEntity
import com.example.data.local.entity.PurchaseReturnEntity
import com.example.data.local.entity.PurchaseReturnItemEntity
import com.example.data.local.entity.RefundRecordEntity
import com.example.data.local.entity.SalesInvoiceEntity
import com.example.data.local.entity.SalesInvoiceItemEntity
import com.example.data.local.entity.SalesReturnEntity
import com.example.data.local.entity.SalesReturnItemEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.SubledgerEntryEntity
import com.example.data.local.entity.SupplierEntity

@Database(
  entities = [
    ProductEntity::class,
    ProductUnitEntity::class,
    ProductSupplierEntity::class,
    SupplierEntity::class,
    CustomerEntity::class,
    CustomerProductPriceEntity::class,
    SubledgerEntryEntity::class,
    PaymentAllocationEntity::class,
    AppSettingEntity::class,
    // Step 2 Entities:
    ProductBatchEntity::class,
    StockMovementEntity::class,
    PurchaseInvoiceEntity::class,
    PurchaseInvoiceItemEntity::class,
    SalesInvoiceEntity::class,
    SalesInvoiceItemEntity::class,
    ExpenseEntity::class,
    CustomerPaymentReminderEntity::class,
    CustomerPaymentReminderInvoiceEntity::class,
    // Phase 3 Entities:
    SalesReturnEntity::class,
    SalesReturnItemEntity::class,
    PurchaseReturnEntity::class,
    PurchaseReturnItemEntity::class,
    CreditDebitNoteEntity::class,
    RefundRecordEntity::class,
    FinancialAuditLogEntity::class,
    // Phase 1 (V6) Entities:
    FinancialInvoiceBaselineEntity::class,
    FinancialAdjustmentEventEntity::class,
    FinancialOperationEntity::class,
    // Cloud Sync V7 Transactional Boundary Journal:
    OperationBoundaryJournalEntity::class
  ],
  version = 7,
  exportSchema = true
)
abstract class IceTrackDatabase : RoomDatabase() {

  abstract fun productDao(): ProductDao
  abstract fun productUnitDao(): ProductUnitDao
  abstract fun productSupplierDao(): ProductSupplierDao
  abstract fun supplierDao(): SupplierDao
  abstract fun customerDao(): CustomerDao
  abstract fun customerProductPriceDao(): CustomerProductPriceDao
  abstract fun subledgerDao(): SubledgerDao
  abstract fun paymentAllocationDao(): PaymentAllocationDao
  abstract fun appSettingDao(): AppSettingDao

  // Step 2 DAOs
  abstract fun productBatchDao(): ProductBatchDao
  abstract fun stockMovementDao(): StockMovementDao
  abstract fun purchaseInvoiceDao(): PurchaseInvoiceDao
  abstract fun purchaseInvoiceItemDao(): PurchaseInvoiceItemDao
  abstract fun salesInvoiceDao(): SalesInvoiceDao
  abstract fun salesInvoiceItemDao(): SalesInvoiceItemDao
  abstract fun expenseDao(): ExpenseDao
  abstract fun customerPaymentReminderDao(): CustomerPaymentReminderDao

  // Phase 3 DAOs
  abstract fun salesReturnDao(): SalesReturnDao
  abstract fun purchaseReturnDao(): PurchaseReturnDao
  abstract fun creditDebitNoteDao(): CreditDebitNoteDao
  abstract fun refundRecordDao(): RefundRecordDao
  abstract fun financialAuditLogDao(): FinancialAuditLogDao

  // Phase 1 (V6) DAOs
  abstract fun financialInvoiceBaselineDao(): FinancialInvoiceBaselineDao
  abstract fun financialAdjustmentEventDao(): FinancialAdjustmentEventDao
  abstract fun financialOperationDao(): FinancialOperationDao
  abstract fun operationBoundaryJournalDao(): OperationBoundaryJournalDao

  companion object {
    const val CURRENT_SCHEMA_VERSION = 7
    const val LEGACY_GLOBAL_DB_NAME = "icetrack_database.db"

    private data class ManagedDbHandle(
      val db: IceTrackDatabase,
      val queryExecutor: TrackingExecutorService,
      val transactionExecutor: TrackingExecutorService
    )

    private val openInstances = mutableMapOf<String, ManagedDbHandle>()

    /**
     * Unauthenticated global database opening is explicitly prohibited by Phase 1 P0 Data Isolation.
     */
    @Deprecated(
      message = "Global unauthenticated database access is prohibited. Use openForUid(context, uid) via SessionScopeManager.",
      level = DeprecationLevel.ERROR
    )
    fun getInstance(context: Context): IceTrackDatabase {
      throw IllegalStateException(
        "Unauthenticated global IceTrackDatabase access is prohibited. Sign in and use SessionScopeManager."
      )
    }

    fun openForUid(context: Context, uid: String): IceTrackDatabase {
      val trimmedUid = uid.trim()
      require(trimmedUid.isNotEmpty()) { "Cannot open business database without a valid authenticated UID." }
      val uidHash = DatabaseIntegrityManager.uidToSafeHash(trimmedUid)
      val dbName = DatabaseIntegrityManager.uidBusinessDbName(trimmedUid)
      val appContext = context.applicationContext
      return synchronized(openInstances) {
        val existing = openInstances[uidHash]
        if (existing != null && existing.db.isOpen && !existing.queryExecutor.isShutdown && !existing.transactionExecutor.isShutdown) {
          existing.db
        } else {
          val preBackup = PreMigrationRecoveryManager.prepareBackupBeforeOpenIfNeeded(
            context = appContext,
            uidHash = uidHash,
            dbName = dbName,
            targetVersion = CURRENT_SCHEMA_VERSION
          ).getOrElse { err ->
            throw IllegalStateException(
              "Pre-migration WAL checkpoint & safety backup failed for account ($uidHash): ${err.message}",
              err
            )
          }

          val queryExecutor = TrackingExecutorService.createAsyncPool("icetrack-biz-$uidHash-q", 2)
          val transactionExecutor = TrackingExecutorService.createAsyncPool("icetrack-biz-$uidHash-tx", 1)
          val built = buildRoomDatabase(appContext, dbName, queryExecutor, transactionExecutor)
          try {
            val report = DatabaseIntegrityManager.verifyIntegrity(built.openHelper.writableDatabase)
            if (!report.isHealthy) {
              throw IllegalStateException(
                "Database integrity verification failed for account ($uidHash): ${report.integrityMessage}, fkViolations=${report.foreignKeyViolationCount}"
              )
            }
          } catch (t: Throwable) {
            runCatching { built.close() }
            runCatching { queryExecutor.shutdown() }
            runCatching { transactionExecutor.shutdown() }
            if (preBackup != null) {
              PreMigrationRecoveryManager.restoreSnapshotOnFailure(
                context = appContext,
                expectedUidHash = uidHash,
                metadata = preBackup
              )
            }
            throw t
          }
          openInstances[uidHash] = ManagedDbHandle(built, queryExecutor, transactionExecutor)
          built
        }
      }
    }

    fun closeForUid(uid: String): Result<Unit> {
      val trimmedUid = uid.trim()
      if (trimmedUid.isEmpty()) return Result.success(Unit)
      val uidHash = DatabaseIntegrityManager.uidToSafeHash(trimmedUid)
      val handle = synchronized(openInstances) { openInstances[uidHash] } ?: return Result.success(Unit)
      val idle = DatabaseIntegrityManager.awaitExecutorsIdle(
        queryExecutor = handle.queryExecutor,
        transactionExecutor = handle.transactionExecutor,
        timeoutMs = 3_000L
      )
      if (!idle) {
        return Result.failure(
          IllegalStateException(
            "Timed out waiting for in-flight business DB tasks before close " +
              "(query=${handle.queryExecutor.activeTaskCount()}, tx=${handle.transactionExecutor.activeTaskCount()})."
          )
        )
      }
      val closeResult = DatabaseIntegrityManager.closeSafely(handle.db)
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

    internal fun openMigratedLegacyDatabase(context: Context): IceTrackDatabase {
      val appContext = context.applicationContext
      PreMigrationRecoveryManager.prepareBackupBeforeOpenIfNeeded(
        context = appContext,
        uidHash = "legacy_global",
        dbName = LEGACY_GLOBAL_DB_NAME,
        targetVersion = CURRENT_SCHEMA_VERSION
      ).getOrElse { err ->
        throw IllegalStateException("Legacy pre-migration backup failed: ${err.message}", err)
      }
      return buildRoomDatabase(appContext, LEGACY_GLOBAL_DB_NAME)
    }

    internal fun buildRoomDatabase(
      context: Context,
      dbName: String,
      queryExecutor: java.util.concurrent.Executor? = null,
      transactionExecutor: java.util.concurrent.Executor? = null
    ): IceTrackDatabase {
      val builder = Room.databaseBuilder(
        context.applicationContext,
        IceTrackDatabase::class.java,
        dbName
      )
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .addMigrations(
          DatabaseMigrations.MIGRATION_1_2,
          DatabaseMigrations.MIGRATION_2_3,
          DatabaseMigrations.MIGRATION_3_4,
          DatabaseMigrations.MIGRATION_4_5,
          DatabaseMigrations.MIGRATION_5_6,
          DatabaseMigrations.MIGRATION_6_7
        )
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
