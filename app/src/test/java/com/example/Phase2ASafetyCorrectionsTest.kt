package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.IceTrackDatabase
import com.example.data.local.PreMigrationRecoveryManager
import com.example.data.repository.AuditRepository
import com.example.data.repository.CreditDebitNoteRepository
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.IdempotencyPayloadConflictException
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.RefundRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.repository.UnresolvedStockAdjustmentPolicyException
import com.example.domain.model.CreditDebitNoteType
import com.example.domain.model.Customer
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.NoteStatus
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.RefundExecutionStatus
import com.example.domain.model.RefundSourceType
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.StockMovementType
import com.example.domain.model.Supplier
import com.example.domain.model.SubledgerEntryType
import com.example.service.BackupRestoreService
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.SettingsViewModel
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase2ASafetyCorrectionsTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private lateinit var productRepo: ProductRepository
  private lateinit var supplierRepo: SupplierRepository
  private lateinit var customerRepo: CustomerRepository
  private lateinit var subledgerRepo: SubledgerRepository
  private lateinit var inventoryRepo: InventoryRepository
  private lateinit var purchaseRepo: PurchaseRepository
  private lateinit var salesRepo: SalesRepository
  private lateinit var lifecycleRepo: InvoiceLifecycleRepository
  private lateinit var returnRepo: ReturnRepository
  private lateinit var noteRepo: CreditDebitNoteRepository
  private lateinit var refundRepo: RefundRepository
  private lateinit var expenseRepo: ExpenseRepository
  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    productRepo = ProductRepository(db)
    supplierRepo = SupplierRepository(db)
    customerRepo = CustomerRepository(db)
    subledgerRepo = SubledgerRepository(db)
    inventoryRepo = InventoryRepository(db)
    purchaseRepo = PurchaseRepository(db)
    salesRepo = SalesRepository(db)
    lifecycleRepo = InvoiceLifecycleRepository(db)
    returnRepo = ReturnRepository(db)
    noteRepo = CreditDebitNoteRepository(db)
    refundRepo = RefundRepository(db)
    expenseRepo = ExpenseRepository(db)
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun seedProductSupplierCustomer(now: Long): Triple<Long, Long, Long> {
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Mango Bar",
        sku = "MB-01",
        category = "Bars",
        defaultPurchasePricePaise = 500L,
        defaultSellingPricePaise = 1000L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = 12,
      boxesPerCarton = 4
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(
        name = "Frost Supply",
        contactPerson = "Raju",
        phoneNumber = "9000011111",
        address = "Kochi",
        creditLimitPaise = 0L,
        creditTermsDays = 15
      )
    )
    val custId = customerRepo.saveCustomer(
      Customer(
        shopName = "Corner Mart",
        ownerName = "Anil",
        phoneNumber = "9000022222",
        address = "Thrissur",
        creditLimitPaise = 0L,
        paymentTermsDays = 7
      )
    )
    return Triple(prodId, supId, custId)
  }

  @Test
  fun idempotency_coversCancellationsReversalsAdvancesNotesRefundsExpensesAndStockAdjustments() = runBlocking {
    val now = 1_710_000_000_000L
    val (prodId, supId, custId) = seedProductSupplierCustomer(now)

    // 1. Purchase invoice cancel + idempotency
    val cancelablePurId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-CAN-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-CAN", expiryDate = now + 60 * dayMs, quantityPieces = 10, costPerPiecePaise = 500L, lineTotalPaise = 5_000L)),
      paidAmountPaise = 5_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Paid purchase"
    )
    // Retry-safe failure before valid cancellation
    try {
      lifecycleRepo.cancelPurchaseInvoice(cancelablePurId, " ", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-pur-cancel")
      fail("Blank reason must throw")
    } catch (_: IllegalArgumentException) {
    }
    // Same key succeeds after previous rollback
    lifecycleRepo.cancelPurchaseInvoice(cancelablePurId, "Wrong bill", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-pur-cancel")
    // Replay with same key succeeds silently without duplicate reversal/error
    lifecycleRepo.cancelPurchaseInvoice(cancelablePurId, "Wrong bill", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-pur-cancel")
    assertEquals(InvoiceStatus.CANCELLED, db.purchaseInvoiceDao().getById(cancelablePurId)!!.invoiceStatus)
    // Changed payload with same key conflicts
    try {
      lifecycleRepo.cancelPurchaseInvoice(cancelablePurId, "Different reason", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-pur-cancel")
      fail("Changed payload with same key must conflict")
    } catch (_: IdempotencyPayloadConflictException) {
    }
    // Distinct key on already-cancelled invoice fails
    try {
      lifecycleRepo.cancelPurchaseInvoice(cancelablePurId, "Wrong bill", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-pur-cancel-2")
      fail("Already cancelled invoice must reject distinct key")
    } catch (_: IllegalArgumentException) {
    }

    // 2. Active purchase batch for sale cancellation, payments, advances, stock adjustments
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-MAIN-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-MAIN", expiryDate = now + 60 * dayMs, quantityPieces = 20, costPerPiecePaise = 500L, lineTotalPaise = 10_000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Credit purchase",
      applyAvailableAdvance = false
    )
    val supBatchId = db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single().id

    // Stock adjustment idempotency (-5, replay -5, conflict -6)
    val adj1 = inventoryRepo.adjustStock(supBatchId, -5, "Freezer melt", StockMovementType.WASTAGE_EXPIRED, idempotencyKey = "k-adj-1")
    val adjReplay = inventoryRepo.adjustStock(supBatchId, -5, "Freezer melt", StockMovementType.WASTAGE_EXPIRED, idempotencyKey = "k-adj-1")
    assertEquals(adj1, adjReplay)
    assertEquals(15, db.productBatchDao().getById(supBatchId)!!.currentQuantityPieces)
    try {
      inventoryRepo.adjustStock(supBatchId, -6, "Freezer melt", StockMovementType.WASTAGE_EXPIRED, idempotencyKey = "k-adj-1")
      fail("Changed adjustment payload must conflict")
    } catch (_: IdempotencyPayloadConflictException) {
    }
    val adjPlus = inventoryRepo.adjustStock(supBatchId, +5, "Recovered pack", StockMovementType.STOCK_ADJUSTMENT, idempotencyKey = "k-adj-plus")
    val adjPlusReplay = inventoryRepo.adjustStock(supBatchId, +5, "Recovered pack", StockMovementType.STOCK_ADJUSTMENT, idempotencyKey = "k-adj-plus")
    assertEquals(adjPlus, adjPlusReplay)
    assertEquals(20, db.productBatchDao().getById(supBatchId)!!.currentQuantityPieces)
    assertEquals(10_000L, db.productBatchDao().getById(supBatchId)!!.remainingTotalCostPaise)

    // Sales invoice cancellation idempotency
    val cancelSaleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-CAN-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 4, 1000L)),
      paidAmountPaise = 4_000L,
      paymentMethod = PaymentMethod.UPI,
      notes = "Paid sale"
    )
    lifecycleRepo.cancelSalesInvoice(cancelSaleId, "Duplicate order", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-sale-cancel")
    lifecycleRepo.cancelSalesInvoice(cancelSaleId, "Duplicate order", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-sale-cancel")
    assertEquals(InvoiceStatus.CANCELLED, db.salesInvoiceDao().getById(cancelSaleId)!!.invoiceStatus)
    assertEquals(20, db.productBatchDao().getById(supBatchId)!!.currentQuantityPieces)
    try {
      lifecycleRepo.cancelSalesInvoice(cancelSaleId, "Changed", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE, idempotencyKey = "k-sale-cancel")
      fail("Changed cancelSalesInvoice payload must conflict")
    } catch (_: IdempotencyPayloadConflictException) {
    }

    // Customer & Supplier advance application idempotency
    // Customer currently has 4,000p advance from INV-CAN-1 cancellation
    val saleForAdv = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-ADV-1",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 5, 1000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Leave unpaid",
      applyAvailableAdvance = false
    )
    val custAdvApplied1 = salesRepo.applyAvailableCustomerAdvance(custId, appliedAt = now + 2000L, idempotencyKey = "k-cust-adv")
    val custAdvAppliedReplay = salesRepo.applyAvailableCustomerAdvance(custId, appliedAt = now + 2000L, idempotencyKey = "k-cust-adv")
    assertEquals(4_000L, custAdvApplied1)
    assertEquals(custAdvApplied1, custAdvAppliedReplay)
    assertEquals(4_000L, db.salesInvoiceDao().getById(saleForAdv)!!.paidAmountPaise)

    val supAdvApplied1 = purchaseRepo.applyAvailableSupplierAdvance(supId, appliedAt = now + 2000L, idempotencyKey = "k-sup-adv")
    val supAdvAppliedReplay = purchaseRepo.applyAvailableSupplierAdvance(supId, appliedAt = now + 2000L, idempotencyKey = "k-sup-adv")
    assertEquals(5_000L, supAdvApplied1)
    assertEquals(supAdvApplied1, supAdvAppliedReplay)
    assertEquals(5_000L, db.purchaseInvoiceDao().getById(purId)!!.paidAmountPaise)

    // Reversal idempotency (customer payment reversal + non-payment reverseEntry)
    val custPayEntryId = salesRepo.recordCustomerPayment(
      customerId = custId,
      amountPaise = 1_000L,
      paymentDate = now + 3000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Final balance",
      idempotencyKey = "k-cust-pay"
    )
    val revPay1 = subledgerRepo.reversePaymentTransaction(custPayEntryId, "Bounced", idempotencyKey = "k-rev-pay")
    val revPayReplay = subledgerRepo.reversePaymentTransaction(custPayEntryId, "Bounced", idempotencyKey = "k-rev-pay")
    assertEquals(revPay1, revPayReplay)
    assertTrue(db.subledgerDao().getByIdSync(custPayEntryId)!!.isReversed)
    try {
      subledgerRepo.reversePaymentTransaction(custPayEntryId, "Bounced", idempotencyKey = "k-rev-pay-other")
      fail("Distinct key on already reversed payment must fail")
    } catch (_: IllegalStateException) {
    }

    val supPayEntryId = purchaseRepo.recordSupplierPayment(
      supplierId = supId,
      amountPaise = 2_000L,
      paymentDate = now + 3000L,
      paymentMethod = PaymentMethod.UPI,
      notes = "Sup part pay",
      idempotencyKey = "k-sup-pay"
    )
    subledgerRepo.reverseEntry(supPayEntryId, idempotencyKey = "k-rev-sup-entry")
    subledgerRepo.reverseEntry(supPayEntryId, idempotencyKey = "k-rev-sup-entry")
    assertTrue(db.subledgerDao().getByIdSync(supPayEntryId)!!.isReversed)

    // Credit/Debit Note apply, settle as refund, cancel unused, and refund payout idempotency
    val noteToApply = noteRepo.createNote(
      noteType = CreditDebitNoteType.CREDIT_NOTE,
      partyType = PartyType.CUSTOMER,
      partyId = custId,
      amountPaise = 1_000L,
      reason = "Discount",
      applyToDues = false,
      idempotencyKey = "k-note-1"
    )
    val noteApplied1 = noteRepo.applyOpenNoteToInvoices(noteToApply, idempotencyKey = "k-apply-note")
    val noteAppliedReplay = noteRepo.applyOpenNoteToInvoices(noteToApply, idempotencyKey = "k-apply-note")
    assertEquals(1_000L, noteApplied1)
    assertEquals(noteApplied1, noteAppliedReplay)

    val noteToCancel = noteRepo.createNote(
      noteType = CreditDebitNoteType.CREDIT_NOTE,
      partyType = PartyType.CUSTOMER,
      partyId = custId,
      amountPaise = 500L,
      reason = "Mistake",
      applyToDues = false,
      idempotencyKey = "k-note-2"
    )
    noteRepo.cancelUnusedNote(noteToCancel, "Cancelled wrong entry", idempotencyKey = "k-cancel-note")
    noteRepo.cancelUnusedNote(noteToCancel, "Cancelled wrong entry", idempotencyKey = "k-cancel-note")
    assertEquals(NoteStatus.CANCELLED, db.creditDebitNoteDao().getByIdSync(noteToCancel)!!.status)

    val noteToRefund = noteRepo.createNote(
      noteType = CreditDebitNoteType.CREDIT_NOTE,
      partyType = PartyType.CUSTOMER,
      partyId = custId,
      amountPaise = 800L,
      reason = "Rebate payout",
      applyToDues = false,
      idempotencyKey = "k-note-3"
    )
    val refId1 = noteRepo.settleOpenNoteAsRefundRecord(noteToRefund, PaymentMethod.UPI, "Cashback", idempotencyKey = "k-settle-note")
    val refIdReplay = noteRepo.settleOpenNoteAsRefundRecord(noteToRefund, PaymentMethod.UPI, "Cashback", idempotencyKey = "k-settle-note")
    assertEquals(refId1, refIdReplay)
    assertEquals(1, db.refundRecordDao().getAllSync().count { it.sourceType == RefundSourceType.CREDIT_DEBIT_NOTE })

    val payoutEntry1 = refundRepo.executeRefundPayout(refId1, PaymentMethod.UPI, "UTR-99", "Paid customer", idempotencyKey = "k-payout-1")
    val payoutEntryReplay = refundRepo.executeRefundPayout(refId1, PaymentMethod.UPI, "UTR-99", "Paid customer", idempotencyKey = "k-payout-1")
    assertEquals(payoutEntry1, payoutEntryReplay)
    assertEquals(RefundExecutionStatus.PAYOUT_EXECUTED, db.refundRecordDao().getByIdSync(refId1)!!.executionStatus)
    try {
      refundRepo.executeRefundPayout(refId1, PaymentMethod.CASH, "UTR-100", "Paid customer", idempotencyKey = "k-payout-1")
      fail("Changed payout payload with same key must conflict")
    } catch (_: IdempotencyPayloadConflictException) {
    }

    // Expense softDelete idempotency (same-day cleanup permitted; prior-day blocked by Phase 2F guard)
    val expId = expenseRepo.recordExpense(
      category = ExpenseCategory.VEHICLE_FUEL,
      amountPaise = 300L,
      expenseDate = System.currentTimeMillis(),
      paymentMethod = PaymentMethod.CASH,
      referenceNumber = "EXP-1",
      notes = "Fuel",
      idempotencyKey = "k-exp-1"
    )
    expenseRepo.softDelete(expId, idempotencyKey = "k-exp-del")
    expenseRepo.softDelete(expId, idempotencyKey = "k-exp-del")
    assertNotNull(db.expenseDao().getByIdSync(expId)!!.deletedAt)
  }

  @Test
  fun concurrentDuplicateExecution_withSameIdempotencyKey_executesOnlyOnce() = runBlocking {
    val now = 1_710_000_000_000L
    val (prodId, supId, _) = seedProductSupplierCustomer(now)
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-CONC-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-CONC", expiryDate = now + 30 * dayMs, quantityPieces = 12, costPerPiecePaise = 500L, lineTotalPaise = 6_000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Concurrent test"
    )
    val batchId = db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single().id

    val results = listOf(
      async { inventoryRepo.adjustStock(batchId, -4, "Concurrent shrink", idempotencyKey = "k-conc-adj") },
      async { inventoryRepo.adjustStock(batchId, -4, "Concurrent shrink", idempotencyKey = "k-conc-adj") }
    ).awaitAll()

    assertEquals(results[0], results[1])
    assertEquals(8, db.productBatchDao().getById(batchId)!!.currentQuantityPieces)
    assertEquals(1, db.stockMovementDao().getManualAdjustmentsForBatchSync(batchId).size)
  }

  @Test
  fun adjustStock_conservesExactPaiseAcrossPartialAndFullReversalsAndBlocksUnbackedSurplus() = runBlocking {
    val now = 1_710_000_000_000L
    val (prodId, supId, custId) = seedProductSupplierCustomer(now)

    // Total 12 pcs @ 10,000p (833.333... paise/pc -> remainder 4p!)
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-COST-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-EXACT",
          expiryDate = now + 30 * dayMs,
          quantityPieces = 12,
          costPerPiecePaise = 833L,
          lineTotalPaise = 10_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Non-divisible batch cost"
    )
    val batchId = db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single().id
    assertEquals(10_000L, db.productBatchDao().getById(batchId)!!.remainingTotalCostPaise)

    // Remove 5 then 7 -> must drain exactly to 0p; restore +5 then +7 -> must conserve exact 10,000p!
    inventoryRepo.adjustStock(batchId, -5, "Remove 5")
    inventoryRepo.adjustStock(batchId, -7, "Remove 7")
    val emptyBatch = db.productBatchDao().getById(batchId)!!
    assertEquals(0, emptyBatch.currentQuantityPieces)
    assertEquals(0L, emptyBatch.remainingTotalCostPaise)

    inventoryRepo.adjustStock(batchId, +5, "Restore 5")
    inventoryRepo.adjustStock(batchId, +7, "Restore 7")
    val restoredBatch = db.productBatchDao().getById(batchId)!!
    assertEquals(12, restoredBatch.currentQuantityPieces)
    assertEquals(10_000L, restoredBatch.remainingTotalCostPaise)

    // Attempt to add unbacked surplus (+1 above verifiable removed pool = 0) -> MUST throw UnresolvedStockAdjustmentPolicyException!
    try {
      inventoryRepo.adjustStock(batchId, +1, "Found extra piece")
      fail("Adding unbacked surplus stock must throw UnresolvedStockAdjustmentPolicyException")
    } catch (_: UnresolvedStockAdjustmentPolicyException) {
    }
    assertEquals(12, db.productBatchDao().getById(batchId)!!.currentQuantityPieces)
    assertEquals(10_000L, db.productBatchDao().getById(batchId)!!.remainingTotalCostPaise)

    // Partial pool check: remove 3, then try +4 -> rejected without partial mutation
    inventoryRepo.adjustStock(batchId, -3, "Temp remove 3")
    try {
      inventoryRepo.adjustStock(batchId, +4, "Over-restore 4")
      fail("Restoring more than removed must throw UnresolvedStockAdjustmentPolicyException")
    } catch (_: UnresolvedStockAdjustmentPolicyException) {
    }
    assertEquals(9, db.productBatchDao().getById(batchId)!!.currentQuantityPieces)

    // Legacy batch touched by a sale without manual audit delta -> positive surplus blocked cleanly
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-LEGACY-TOUCH",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 2, 1000L)),
      paidAmountPaise = 2000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Sold 2 pcs"
    )
    // Restorable pool is strictly 3 pcs removed manually, NOT the 2 sold pcs!
    try {
      inventoryRepo.adjustStock(batchId, +4, "Cannot use sold pcs")
      fail("Cannot exceed manual removal pool even when sales exist")
    } catch (_: UnresolvedStockAdjustmentPolicyException) {
    }
    inventoryRepo.adjustStock(batchId, +3, "Restore the 3 manually removed pcs")
    assertEquals(10, db.productBatchDao().getById(batchId)!!.currentQuantityPieces)
  }

  @Test
  fun preMigrationRecoveryManager_flushesWalRejectsBusyOrTamperedSnapshotsAndBlocksCrossUidRestore() {
    val uidA = "phase2a-recovery-alpha"
    val uidB = "phase2a-recovery-beta"
    val hashA = DatabaseIntegrityManager.uidToSafeHash(uidA)
    val hashB = DatabaseIntegrityManager.uidToSafeHash(uidB)
    val dbName = DatabaseIntegrityManager.uidBusinessDbName(uidA)

    context.deleteDatabase(dbName)
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()

    try {
      // Seed V5 WAL database with committed frames still sitting in WAL
      val conn = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
      conn.enableWriteAheadLogging()
      conn.execSQL("PRAGMA user_version = 5")
      conn.execSQL("CREATE TABLE ledger_probe (id INTEGER PRIMARY KEY, val TEXT NOT NULL)")
      conn.execSQL("INSERT INTO ledger_probe (id, val) VALUES (1, 'committed-wal-row')")
      conn.close()

      // First prepareBackup succeeds and checkpoints WAL cleanly into snapshot
      val res = PreMigrationRecoveryManager.prepareBackupBeforeOpenIfNeeded(
        context = context,
        uidHash = hashA,
        dbName = dbName,
        targetVersion = 6
      )
      assertTrue("Backup failed: ${res.exceptionOrNull()}", res.isSuccess)
      val meta = res.getOrNull()!!
      assertEquals(5, meta.fromVersion)
      assertEquals(6, meta.targetVersion)

      // Busy/active uncommitted transaction must fail snapshot cleanly without hanging
      val lockConn = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
      try {
        lockConn.execSQL("BEGIN EXCLUSIVE")
        val busyAttempt = PreMigrationRecoveryManager.prepareBackupBeforeOpenIfNeeded(
          context = context,
          uidHash = hashA,
          dbName = dbName,
          targetVersion = 6
        )
        assertTrue("Active lock should fail cleanly", busyAttempt.isFailure)
      } finally {
        runCatching { lockConn.endTransaction() }
        runCatching { lockConn.close() }
      }

      // Corrupted snapshot checksum must be rejected before touching live DB
      val snapshotFile = File(meta.snapshotPath)
      val tamperedMeta = meta.copy(snapshotSha256 = "0".repeat(64))
      val checksumFail = PreMigrationRecoveryManager.restoreSnapshotOnFailure(
        context = context,
        expectedUidHash = hashA,
        metadata = tamperedMeta
      )
      assertTrue(checksumFail.isFailure)
      assertTrue(snapshotFile.exists())

      // Cross-UID restore blocked
      val crossUidFail = PreMigrationRecoveryManager.restoreSnapshotOnFailure(
        context = context,
        expectedUidHash = hashB,
        metadata = meta
      )
      assertTrue(crossUidFail.isFailure)

      // Corrupt live DB & verify valid restore succeeds with WAL row preserved
      dbFile.writeText("BROKEN_MIGRATION")
      val okRestore = PreMigrationRecoveryManager.restoreSnapshotOnFailure(
        context = context,
        expectedUidHash = hashA,
        metadata = meta
      )
      assertTrue("Restore failed: ${okRestore.exceptionOrNull()}", okRestore.isSuccess)
      SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { r ->
        r.rawQuery("SELECT val FROM ledger_probe WHERE id = 1", null).use { c ->
          assertTrue(c.moveToFirst())
          assertEquals("committed-wal-row", c.getString(0))
        }
      }
    } finally {
      context.deleteDatabase(dbName)
      File(File(context.filesDir, "migration_backups"), hashA).deleteRecursively()
    }
  }

  @Test
  fun settingsScreen_displays28SqliteTablesInsteadOfStale25() {
    assertEquals(28, BackupRestoreService.EXPORTED_TABLE_COUNT)
    val executor = Executors.newSingleThreadExecutor()
    val uiDb = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .setQueryExecutor(executor)
      .setTransactionExecutor(executor)
      .build()
    try {
      val settingsVm = SettingsViewModel(SettingsRepository(uiDb), uiDb)
      composeTestRule.setContent {
        IceTrackTheme {
          SettingsScreen(viewModel = settingsVm)
        }
      }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("28-Table", substring = true).performScrollTo().assertIsDisplayed()
      composeTestRule.onNodeWithText("28 SQLite tables", substring = true).performScrollTo().assertIsDisplayed()
      composeTestRule.onNodeWithText("25 SQLite tables", substring = true).assertDoesNotExist()
      composeTestRule.onNodeWithText("25-Table", substring = true).assertDoesNotExist()
    } finally {
      uiDb.close()
      executor.shutdown()
      executor.awaitTermination(2, TimeUnit.SECONDS)
    }
  }
}
