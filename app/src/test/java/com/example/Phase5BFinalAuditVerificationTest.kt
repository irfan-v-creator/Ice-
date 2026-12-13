package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.IceTrackDatabase
import com.example.data.local.TrackingExecutorService
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.DateWindow
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PaymentReminderEngine
import com.example.domain.engine.ReminderCompositionResult
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.service.ExportDocumentService
import com.example.service.NewerLocalDataOverwriteException
import com.example.service.XlsxCell
import com.example.service.XlsxSheet
import com.example.service.XlsxWorkbookWriter
import com.example.ui.screens.ReceiveCustomerPaymentDialog
import com.example.ui.screens.RecordSupplierPaymentDialog
import com.example.ui.theme.IceTrackTheme
import java.io.File
import java.util.Calendar
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 5B Final Audit Verification Suite covering:
 * - Backup overwrite TOCTOU protection (inside-transaction check + localStateFingerprint)
 * - Quick Action payment selection safety (duplicate disambiguation, archived guard, zero-due advance)
 * - Overdue rule parity (due today != overdue, cancelled invoices excluded from reminders)
 * - CSV formula injection with leading whitespace/tabs & XLSX XML safety
 * - Responsive layouts across 320dp/840dp and 1.5x/2.0x font scales
 * - Exact Mandatory Financial Regression Scenarios A through F (Phase 5B Master §12)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase5BFinalAuditVerificationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private lateinit var queryExecutor: TrackingExecutorService
  private lateinit var txExecutor: TrackingExecutorService
  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    queryExecutor = TrackingExecutorService.createAsyncPool("phase5b-audit-q", 2)
    txExecutor = TrackingExecutorService.createAsyncPool("phase5b-audit-tx", 1)
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .setQueryExecutor(queryExecutor)
      .setTransactionExecutor(txExecutor)
      .build()
  }

  @After
  fun tearDown() {
    DatabaseIntegrityManager.awaitExecutorsIdle(queryExecutor, txExecutor, 2_000L)
    db.close()
    queryExecutor.shutdown()
    txExecutor.shutdown()
  }

  // ==================== 1. BACKUP OVERWRITE TOCTOU PROTECTION ====================

  @Test
  fun backupRestore_toctouProtection_blocksSilentOverwriteWhenNewLocalDataArrivesAfterPreview() = runBlocking {
    val customerRepo = CustomerRepository(db)
    customerRepo.saveCustomer(Customer(shopName = "Shop One", ownerName = "Owner 1", phoneNumber = "9800000101", address = "Kochi"))

    val backupJson = BackupRestoreService.exportDatabaseFromDatabase(db)
    val validation = BackupRestoreService.validateBackupJson(backupJson)
    assertTrue(validation.isValid)

    val previewConflict = BackupRestoreService.checkLocalOverwriteConflict(db, validation.exportedAt)
    assertFalse(previewConflict.hasNewerLocalDataThanBackup)
    assertTrue(previewConflict.localStateFingerprint.isNotBlank())

    // Simulate new local record created AFTER backup preview was opened (TOCTOU window)
    Thread.sleep(5)
    customerRepo.saveCustomer(Customer(shopName = "Shop Two Newer", ownerName = "Owner 2", phoneNumber = "9800000102", address = "Kochi"))

    // Attempt 1: without confirmation -> blocked
    try {
      BackupRestoreService.restoreDatabaseFromJson(
        db = db,
        jsonString = backupJson,
        blockIfLocalDataIsNewerWithoutConfirmation = true,
        confirmedOverwriteNewerLocalData = false,
        expectedLocalStateFingerprint = previewConflict.localStateFingerprint
      )
      fail("Expected NewerLocalDataOverwriteException when newer local data arrived after preview")
    } catch (_: NewerLocalDataOverwriteException) {
      // Expected
    }

    // Attempt 2: even with confirmation flag true, stale fingerprint -> blocked
    try {
      BackupRestoreService.restoreDatabaseFromJson(
        db = db,
        jsonString = backupJson,
        blockIfLocalDataIsNewerWithoutConfirmation = true,
        confirmedOverwriteNewerLocalData = true,
        expectedLocalStateFingerprint = previewConflict.localStateFingerprint
      )
      fail("Expected NewerLocalDataOverwriteException when local DB fingerprint changed after preview")
    } catch (_: NewerLocalDataOverwriteException) {
      // Expected
    }

    assertEquals(2, customerRepo.allActiveCustomers.first().size)

    // Re-inspecting fresh state and confirming restores cleanly
    val freshConflict = BackupRestoreService.checkLocalOverwriteConflict(db, validation.exportedAt)
    assertTrue(freshConflict.hasNewerLocalDataThanBackup)
    val restored = BackupRestoreService.restoreDatabaseFromJson(
      db = db,
      jsonString = backupJson,
      blockIfLocalDataIsNewerWithoutConfirmation = true,
      confirmedOverwriteNewerLocalData = true,
      expectedLocalStateFingerprint = freshConflict.localStateFingerprint
    )
    assertTrue(restored.isValid)
    assertEquals(1, customerRepo.allActiveCustomers.first().size)
  }

  // ==================== 2. QUICK ACTION PAYMENT SELECTION SAFETY ====================

  @Test
  fun receiveCustomerPaymentDialog_disambiguatesDuplicatesExcludesArchivedAndAllowsZeroDueAdvance() {
    val cust1 = Customer(id = 10L, shopName = "Snowmart", ownerName = "Arun", phoneNumber = "9800001111", address = "Kochi", isActive = true)
    val cust2 = Customer(id = 20L, shopName = "Snowmart", ownerName = "Binu", phoneNumber = "9800002222", address = "Calicut", isActive = true)
    val archivedCust = Customer(id = 30L, shopName = "Archived Mart", ownerName = "Old", phoneNumber = "9800003333", address = "Thrissur", isActive = false)
    val now = System.currentTimeMillis()
    val inv1 = SalesInvoice(id = 101L, customerId = 10L, invoiceNumber = "SI-101", invoiceDate = now - dayMs, dueDate = now + dayMs, totalAmountPaise = 10_000L, paidAmountPaise = 0L, paymentStatus = PaymentStatus.UNPAID, invoiceStatus = InvoiceStatus.ACTIVE)

    var submittedCustId: Long? = null
    var submittedAmount: Long? = null

    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          ReceiveCustomerPaymentDialog(
            customer = archivedCust,
            allCustomers = listOf(cust1, cust2, archivedCust),
            customerBalances = mapOf(10L to 10_000L, 20L to 0L, 30L to 5_000L),
            allSalesInvoices = listOf(inv1),
            externalOperationRef = "qa-cust-pay-ref-1",
            onDismiss = {},
            onSubmit = { cid, amt, _, _, _, _, _, _, _, _ ->
              submittedCustId = cid
              submittedAmount = amt
            }
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Arun • 9800001111 • ID #10", substring = true).assertIsDisplayed()

    composeTestRule.onNodeWithTag("customer_payment_party_selector").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Arun • 9800001111 • ID #10").assertIsDisplayed()
    composeTestRule.onNodeWithText("Binu • 9800002222 • ID #20").assertIsDisplayed()
    assertEquals(0, composeTestRule.onAllNodesWithText("Archived Mart").fetchSemanticsNodes().size)

    composeTestRule.onNodeWithTag("customer_payment_party_option_20").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Binu • 9800002222 • ID #20", substring = true).assertIsDisplayed()

    composeTestRule.onNodeWithTag("customer_payment_amount_input").performScrollTo().performTextInput("250")
    composeTestRule.onNodeWithTag("confirm_customer_payment_btn").performClick()
    composeTestRule.waitForIdle()

    assertEquals(20L, submittedCustId)
    assertEquals(25_000L, submittedAmount)
  }

  @Test
  fun recordSupplierPaymentDialog_disablesSubmitWhenOnlyArchivedSuppliersExist() {
    val archivedSup = Supplier(id = 40L, name = "Closed Cold Storage", contactPerson = "X", phoneNumber = "9800004444", address = "Kochi", isActive = false)
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          RecordSupplierPaymentDialog(
            supplier = archivedSup,
            allSuppliers = listOf(archivedSup),
            externalOperationRef = "qa-sup-pay-ref-1",
            onDismiss = {},
            onSubmit = { _, _, _, _, _, _, _, _, _, _ -> }
          )
        }
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("confirm_supplier_payment_btn").assertIsNotEnabled()
  }

  // ==================== 3. OVERDUE PARITY & REMINDER SAFETY ====================

  @Test
  fun overdueParityAndPaymentReminderEngine_dueTodayNotOverdueAndCancelledInvoiceExcluded() {
    val cal = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 14); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val now = cal.timeInMillis
    val dueEarlierToday = now - 3_600_000L
    val dueYesterday = now - dayMs

    assertFalse("Invoice due today must NOT be overdue", PaymentAllocationEngine.isInvoiceOverdueAsOf(dueEarlierToday, now))
    assertTrue("Invoice due yesterday MUST be overdue", PaymentAllocationEngine.isInvoiceOverdueAsOf(dueYesterday, now))

    val customer = Customer(id = 1L, shopName = "Chill Point", ownerName = "C", phoneNumber = "9876543210", address = "Kochi")
    val entries = listOf(
      SubledgerEntry(
        id = 1L, partyType = PartyType.CUSTOMER, partyId = 1L,
        entryType = SubledgerEntryType.OPENING_BALANCE,
        referenceType = "OPENING", referenceId = 1L,
        debitPaise = 50_000L, creditPaise = 0L,
        entryDate = now - 5 * dayMs
      )
    )
    val cancelledInv = SalesInvoice(
      id = 55L, customerId = 1L, invoiceNumber = "SI-CANCEL", invoiceDate = now - 2 * dayMs, dueDate = dueYesterday,
      totalAmountPaise = 20_000L, paidAmountPaise = 0L,
      paymentStatus = PaymentStatus.UNPAID, invoiceStatus = InvoiceStatus.CANCELLED
    )
    val res = PaymentReminderEngine.composeReminder(
      customer = customer,
      businessName = "IceTrack Wholesale",
      subledgerEntries = entries,
      customerSalesInvoices = listOf(cancelledInv)
    )
    assertTrue(res is ReminderCompositionResult.Ready)
    val ready = res as ReminderCompositionResult.Ready
    assertTrue("Cancelled invoice must never appear in payment reminder invoice list", ready.reminder.pendingInvoices.isEmpty())
  }

  // ==================== 4. EXPORT FORMULA INJECTION & XLSX SAFETY ====================

  @Test
  fun exportSecurity_neutralizesLeadingWhitespaceCsvFormulaInjectionAndEscapesXlsxInlineStr() {
    val now = System.currentTimeMillis()
    val entries = listOf(
      SubledgerEntry(id = 1L, partyType = PartyType.CUSTOMER, partyId = 1L, entryType = SubledgerEntryType.INVOICE, referenceType = "SALES_INVOICE", referenceId = 1L, debitPaise = 10_000L, creditPaise = 0L, entryDate = now, notes = " =CMD|' /C calc'!A0"),
      SubledgerEntry(id = 2L, partyType = PartyType.CUSTOMER, partyId = 1L, entryType = SubledgerEntryType.PAYMENT, referenceType = "PAYMENT", referenceId = 2L, debitPaise = 0L, creditPaise = 10_000L, entryDate = now, notes = "\t+SUM(1,2)"),
      SubledgerEntry(id = 3L, partyType = PartyType.CUSTOMER, partyId = 1L, entryType = SubledgerEntryType.CREDIT_NOTE, referenceType = "CREDIT_NOTE", referenceId = 3L, debitPaise = 0L, creditPaise = 5_000L, entryDate = now, notes = " -2+3"),
      SubledgerEntry(id = 4L, partyType = PartyType.CUSTOMER, partyId = 1L, entryType = SubledgerEntryType.PAYMENT, referenceType = "PAYMENT", referenceId = 4L, debitPaise = 0L, creditPaise = 1_000L, entryDate = now, notes = "@EvilFormula")
    )
    val csv = ExportDocumentService.generateAccountStatementCsv(
      partyName = "Arctic, =CMD|' /C calc'!A0",
      partyType = "CUSTOMER",
      entries = entries
    )
    assertTrue("Header with comma + formula must be quoted as a single CSV cell", csv.startsWith("\"Account Statement for: Arctic, =CMD|' /C calc'!A0 (CUSTOMER)\""))
    assertTrue("Leading space + '=' formula must be neutralized with single quote", csv.contains("' =CMD"))
    assertTrue("Leading tab + '+' formula must be neutralized with single quote", csv.contains("'\t+SUM(1,2)"))
    assertTrue("Leading space + non-numeric '-' formula must be neutralized", csv.contains("' -2+3"))
    assertTrue("Leading '@' cell must be neutralized with single quote", csv.contains("'@EvilFormula"))

    val xlsxFile = File(context.cacheDir, "phase5b_formula_test.xlsx")
    try {
      XlsxWorkbookWriter.writeWorkbook(
        outputFile = xlsxFile,
        sheets = listOf(
          XlsxSheet(
            name = "Audit",
            titleBanner = "Security Audit",
            subtitleBanner = "Formula Safety",
            headers = listOf("Col1", "Col2"),
            rows = listOf(
              listOf(
                XlsxCell.Text("=HYPERLINK(\"http://evil\")"),
                XlsxCell.Text("<script>&\"'")
              )
            )
          )
        )
      )
      assertTrue(xlsxFile.exists() && xlsxFile.length() > 0L)
      ZipFile(xlsxFile).use { zip ->
        val sheetXml = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
        assertTrue("XLSX must emit typed inlineStr cells", sheetXml.contains("t=\"inlineStr\""))
        assertTrue("XLSX must XML-escape special characters", sheetXml.contains("&lt;script&gt;&amp;&quot;&apos;"))
        assertFalse("XLSX must never emit executable formula <f> tags", sheetXml.contains("<f>"))
      }
    } finally {
      xlsxFile.delete()
    }
  }

  // ==================== 5. RESPONSIVE WIDTH & FONT SCALE VERIFICATION ====================

  @Test
  fun responsiveUi_320dpAnd200PercentFontScale_rendersPaymentDialogWithoutCrash() {
    val cust = Customer(id = 1L, shopName = "Arctic Wholesale Corner Store", ownerName = "Suresh Kumar", phoneNumber = "9876543210", address = "Kochi")
    composeTestRule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2.0f)) {
        IceTrackTheme {
          Box(modifier = Modifier.width(320.dp).height(640.dp)) {
            ReceiveCustomerPaymentDialog(
              customer = cust,
              allCustomers = listOf(cust),
              customerBalances = mapOf(1L to 250_000L),
              externalOperationRef = "responsive-320-2x",
              onDismiss = {},
              onSubmit = { _, _, _, _, _, _, _, _, _, _ -> }
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("receive_customer_payment_modal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_customer_payment_btn").assertIsDisplayed()
  }

  @Test
  fun responsiveUi_840dpTabletWidthAnd150PercentFontScale_rendersPaymentDialogWithoutCrash() {
    val sup = Supplier(id = 2L, name = "Kerala Dairy & Cold Logistics", contactPerson = "Manoj", phoneNumber = "9876501234", address = "Ernakulam")
    composeTestRule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
        IceTrackTheme {
          Box(modifier = Modifier.width(840.dp).height(700.dp)) {
            RecordSupplierPaymentDialog(
              supplier = sup,
              allSuppliers = listOf(sup),
              supplierBalances = mapOf(2L to 120_000L),
              externalOperationRef = "responsive-840-15x",
              onDismiss = {},
              onSubmit = { _, _, _, _, _, _, _, _, _, _ -> }
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("record_supplier_payment_modal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_supplier_payment_btn").assertIsDisplayed()
  }

  // ==================== 6. MANDATORY FINANCIAL SCENARIOS A–F (MASTER §12) ====================

  @Test
  fun mandatoryFinancialScenarioA_effectiveDateReturns_yesterday5000TodayMinus1000Cumulative4000() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val returnRepo = ReturnRepository(db)
    val lifecycleRepo = InvoiceLifecycleRepository(db)
    val expenseRepo = ExpenseRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val calToday = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 11); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val todayNoon = calToday.timeInMillis
    val yesterdayNoon = todayNoon - dayMs
    val yesterdayStart = Calendar.getInstance().apply {
      timeInMillis = yesterdayNoon
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val todayStart = yesterdayStart + dayMs
    val tomorrowStart = todayStart + dayMs

    val yesterdayWindow = DateWindow("YEST", "Yesterday", yesterdayStart, todayStart - 1L, todayStart)
    val todayWindow = DateWindow("TODAY", "Today", todayStart, tomorrowStart - 1L, tomorrowStart)
    val cumulativeWindow = DateWindow("CUM", "Cumulative", yesterdayStart, tomorrowStart - 1L, tomorrowStart)

    val supId = supplierRepo.saveSupplier(Supplier(name = "SupA", contactPerson = "S", phoneNumber = "9800100101", address = "Kochi"))
    val custId = customerRepo.saveCustomer(Customer(shopName = "ShopA", ownerName = "C", phoneNumber = "9800200201", address = "Kochi", creditLimitPaise = 0L))
    val prodId = productRepo.saveProductWithUnit(
      Product(name = "Tub 1L", sku = "T1L-A", category = "Tubs", defaultPurchasePricePaise = 50_000L, defaultSellingPricePaise = 100_000L, minStockLevelPieces = 1),
      piecesPerBox = 5, boxesPerCarton = 4
    )

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId, invoiceNumber = "PI-A1", invoiceDate = yesterdayNoon - 3_600_000L, dueDate = todayNoon + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "BA1", expiryDate = todayNoon + 30 * dayMs, quantityPieces = 10, costPerPiecePaise = 50_000L, unitType = UnitType.PIECE, unitQuantity = 10, unitRatePaise = 50_000L, lineTotalPaise = 500_000L)),
      paidAmountPaise = 500_000L, paymentMethod = PaymentMethod.CASH, notes = ""
    )

    // Yesterday sale: 5 pcs @ ₹1,000 = ₹5,000 (500,000p)
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId, invoiceNumber = "SI-A1", invoiceDate = yesterdayNoon, dueDate = todayNoon + 10 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 5, unitPricePaise = 100_000L, unitType = UnitType.PIECE, unitQuantity = 5, unitRatePaise = 100_000L)),
      paidAmountPaise = 0L, paymentMethod = PaymentMethod.CASH, notes = ""
    )
    val saleItemId = salesRepo.allSalesItems.first().first { it.salesInvoiceId == saleId }.id

    // Today return: 1 pc = ₹1,000 (100,000p)
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = todayNoon,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItemId, 1, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Scenario A return"
    )

    val baselines = lifecycleRepo.allBaselines.first()
    val events = lifecycleRepo.allAdjustmentEvents.first()
    val sales = salesRepo.allSales.first()
    val salesItems = salesRepo.allSalesItems.first()
    val purchases = purchaseRepo.allPurchases.first()
    val purchaseItems = purchaseRepo.allPurchaseItems.first()
    val expenses = expenseRepo.allExpenses.first()
    val salesReturns = returnRepo.allSalesReturns.first()
    val salesReturnItems = returnRepo.allSalesReturnItems.first()
    val purchaseReturns = returnRepo.allPurchaseReturns.first()
    val subledger = subledgerRepo.allEntries.first()
    val batches = inventoryRepo.allBatchesIncludingInactive.first()

    val yest = BusinessReportEngine.calculateAuthoritativePeriodReport(baselines, events, sales, salesItems, purchases, purchaseItems, expenses, salesReturns, salesReturnItems, purchaseReturns, subledger, batches = batches, dateWindow = yesterdayWindow, nowMillis = todayNoon)
    val today = BusinessReportEngine.calculateAuthoritativePeriodReport(baselines, events, sales, salesItems, purchases, purchaseItems, expenses, salesReturns, salesReturnItems, purchaseReturns, subledger, batches = batches, dateWindow = todayWindow, nowMillis = todayNoon)
    val cum = BusinessReportEngine.calculateAuthoritativePeriodReport(baselines, events, sales, salesItems, purchases, purchaseItems, expenses, salesReturns, salesReturnItems, purchaseReturns, subledger, batches = batches, dateWindow = cumulativeWindow, nowMillis = todayNoon)

    assertEquals(500_000L, yest.profitLoss.totalSalesRevenuePaise)
    assertEquals(-100_000L, today.profitLoss.totalSalesRevenuePaise)
    assertEquals(400_000L, cum.profitLoss.totalSalesRevenuePaise)
  }

  @Test
  fun mandatoryFinancialScenariosBtoF_exactCostConservationMixedChargesDiscountedReturnsMixedConditionsAndCrossDayReversal() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val returnRepo = ReturnRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val subledgerRepo = SubledgerRepository(db)
    val lifecycleRepo = InvoiceLifecycleRepository(db)
    val expenseRepo = ExpenseRepository(db)

    val now = System.currentTimeMillis()
    val supId = supplierRepo.saveSupplier(Supplier(name = "SupBF", contactPerson = "S", phoneNumber = "9800100102", address = "Kochi"))
    val custId = customerRepo.saveCustomer(Customer(shopName = "ShopBF", ownerName = "C", phoneNumber = "9800200202", address = "Kochi", creditLimitPaise = 0L))

    // --- Scenario B: 12 pieces purchased for ₹100 (10,000p) -> exact total acquisition cost conserved ---
    val prodB = productRepo.saveProductWithUnit(
      Product(name = "Candy 12pk", sku = "SCEN-B", category = "Candies", defaultPurchasePricePaise = 833L, defaultSellingPricePaise = 1500L, minStockLevelPieces = 1),
      piecesPerBox = 12, boxesPerCarton = 10
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId, invoiceNumber = "PI-SCEN-B", invoiceDate = now - 2 * dayMs, dueDate = now + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodB, batchNumber = "B-SCEN-B", expiryDate = now + 30 * dayMs, quantityPieces = 12, costPerPiecePaise = 833L, unitType = UnitType.BOX, unitQuantity = 1, unitRatePaise = 10_000L, lineTotalPaise = 10_000L)),
      paidAmountPaise = 10_000L, paymentMethod = PaymentMethod.CASH, notes = "Scenario B"
    )
    val batchB = inventoryRepo.allBatchesIncludingInactive.first().first { it.batchNumber == "B-SCEN-B" }
    assertEquals("Exact total acquisition cost ₹100 (10,000p) must be conserved with zero drift", 10_000L, batchB.initialTotalPurchaseCostPaise)
    // Sell all 12 pieces across two sales (5 pcs + 7 pcs) and verify exact sum of COGS == 10,000p
    salesRepo.createSalesInvoice(
      customerId = custId, invoiceNumber = "SI-B1", invoiceDate = now - dayMs, dueDate = now + 10 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodB, 5, 1500L)),
      paidAmountPaise = 7500L, paymentMethod = PaymentMethod.CASH, notes = ""
    )
    salesRepo.createSalesInvoice(
      customerId = custId, invoiceNumber = "SI-B2", invoiceDate = now - dayMs, dueDate = now + 10 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodB, 7, 1500L)),
      paidAmountPaise = 10_500L, paymentMethod = PaymentMethod.CASH, notes = ""
    )
    val cogsSumB = salesRepo.allSalesItems.first().filter { it.productId == prodB }.sumOf { it.allocatedCogsPaise }
    assertEquals("Sum of split COGS across all 12 pieces must exactly conserve 10,000p", 10_000L, cogsSumB)

    // --- Scenario C: Purchase ₹1,000, Discount ₹100, Capitalized freight ₹50, Non-inventory charges ₹20 ---
    val prodC = productRepo.saveProductWithUnit(
      Product(name = "Cone C", sku = "SCEN-C", category = "Cones", defaultPurchasePricePaise = 10_000L, defaultSellingPricePaise = 15_000L, minStockLevelPieces = 1),
      piecesPerBox = 10, boxesPerCarton = 5
    )
    val piCId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId, invoiceNumber = "PI-SCEN-C", invoiceDate = now - dayMs, dueDate = now + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodC, batchNumber = "B-SCEN-C", expiryDate = now + 30 * dayMs, quantityPieces = 10, costPerPiecePaise = 10_000L, unitType = UnitType.PIECE, unitQuantity = 10, unitRatePaise = 10_000L, lineTotalPaise = 100_000L)),
      paidAmountPaise = 0L, paymentMethod = PaymentMethod.CASH, notes = "Scenario C",
      discountType = DiscountType.FLAT, discountValueRaw = 10_000L, // ₹100
      additionalChargesPaise = 7_000L,
      capitalizedAcquisitionChargesPaise = 5_000L, // ₹50 capitalized freight
      nonInventoryChargesPaise = 2_000L // ₹20 non-inventory expense
    )
    val piC = purchaseRepo.allPurchases.first().first { it.id == piCId }
    val batchC = inventoryRepo.allBatchesIncludingInactive.first().first { it.batchNumber == "B-SCEN-C" }
    assertEquals("Inventory cost must be ₹950 (95,000p)", 95_000L, batchC.initialTotalPurchaseCostPaise)
    assertEquals("Non-inventory expense must be ₹20 (2,000p)", 2_000L, piC.nonInventoryChargesPaise)
    assertEquals("Total billed payable before settlement must be ₹970 (97,000p)", 97_000L, piC.totalAmountPaise)

    // --- Scenario D: 10 pieces sold @ ₹100 each, Invoice discount ₹100, Return 2 pieces -> Return credit ₹180 ---
    val prodD = productRepo.saveProductWithUnit(
      Product(name = "Stick D", sku = "SCEN-D", category = "Sticks", defaultPurchasePricePaise = 5_000L, defaultSellingPricePaise = 10_000L, minStockLevelPieces = 1),
      piecesPerBox = 10, boxesPerCarton = 5
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId, invoiceNumber = "PI-SCEN-D", invoiceDate = now - 2 * dayMs, dueDate = now + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodD, batchNumber = "B-SCEN-D", expiryDate = now + 30 * dayMs, quantityPieces = 10, costPerPiecePaise = 5_000L, unitType = UnitType.PIECE, unitQuantity = 10, unitRatePaise = 5_000L, lineTotalPaise = 50_000L)),
      paidAmountPaise = 50_000L, paymentMethod = PaymentMethod.CASH, notes = ""
    )
    val saleDId = salesRepo.createSalesInvoice(
      customerId = custId, invoiceNumber = "SI-SCEN-D", invoiceDate = now - dayMs, dueDate = now + 10 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodD, 10, 10_000L)),
      paidAmountPaise = 0L, paymentMethod = PaymentMethod.CASH, notes = "Scenario D",
      discountType = DiscountType.FLAT, discountValueRaw = 10_000L // ₹100 invoice discount -> net ₹900
    )
    val saleDItem = salesRepo.allSalesItems.first().first { it.salesInvoiceId == saleDId }
    val retDId = returnRepo.createSalesReturn(
      salesInvoiceId = saleDId, returnDate = now,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleDItem.id, 2, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Scenario D 2pc return"
    )
    val retD = returnRepo.allSalesReturns.first().first { it.id == retDId }
    assertEquals("Return credit for 2 discounted pieces must be ₹180 (18,000p)", 18_000L, retD.totalReturnAmountPaise)

    // --- Scenario E: Original COGS ₹100 across 10 pcs; Return 4 damaged & 6 resellable (both orders identical) ---
    val prodE = productRepo.saveProductWithUnit(
      Product(name = "Bar E", sku = "SCEN-E", category = "Bars", defaultPurchasePricePaise = 1_000L, defaultSellingPricePaise = 2_000L, minStockLevelPieces = 1),
      piecesPerBox = 10, boxesPerCarton = 5
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId, invoiceNumber = "PI-SCEN-E", invoiceDate = now - 2 * dayMs, dueDate = now + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodE, batchNumber = "B-SCEN-E", expiryDate = now + 30 * dayMs, quantityPieces = 20, costPerPiecePaise = 1_000L, unitType = UnitType.PIECE, unitQuantity = 20, unitRatePaise = 1_000L, lineTotalPaise = 20_000L)),
      paidAmountPaise = 20_000L, paymentMethod = PaymentMethod.CASH, notes = ""
    )
    // Order 1: 4 DAMAGED then 6 RESELLABLE
    val saleE1Id = salesRepo.createSalesInvoice(
      customerId = custId, invoiceNumber = "SI-E1", invoiceDate = now - dayMs, dueDate = now + 10 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodE, 10, 2_000L)),
      paidAmountPaise = 0L, paymentMethod = PaymentMethod.CASH, notes = "Order 1"
    )
    val saleE1Item = salesRepo.allSalesItems.first().first { it.salesInvoiceId == saleE1Id }
    val retE1Damaged = returnRepo.createSalesReturn(saleE1Id, now, listOf(ReturnRepository.RequestedSalesReturnLine(saleE1Item.id, 4, ReturnCondition.DAMAGED)), ReturnSettlementType.CREDIT_NOTE, reason = "E1 damaged")
    val retE1Resellable = returnRepo.createSalesReturn(saleE1Id, now + 1000L, listOf(ReturnRepository.RequestedSalesReturnLine(saleE1Item.id, 6, ReturnCondition.RESELLABLE)), ReturnSettlementType.CREDIT_NOTE, reason = "E1 resellable")

    // Order 2: 6 RESELLABLE then 4 DAMAGED
    val saleE2Id = salesRepo.createSalesInvoice(
      customerId = custId, invoiceNumber = "SI-E2", invoiceDate = now - dayMs, dueDate = now + 10 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodE, 10, 2_000L)),
      paidAmountPaise = 0L, paymentMethod = PaymentMethod.CASH, notes = "Order 2"
    )
    val saleE2Item = salesRepo.allSalesItems.first().first { it.salesInvoiceId == saleE2Id }
    val retE2Resellable = returnRepo.createSalesReturn(saleE2Id, now, listOf(ReturnRepository.RequestedSalesReturnLine(saleE2Item.id, 6, ReturnCondition.RESELLABLE)), ReturnSettlementType.CREDIT_NOTE, reason = "E2 resellable")
    val retE2Damaged = returnRepo.createSalesReturn(saleE2Id, now + 1000L, listOf(ReturnRepository.RequestedSalesReturnLine(saleE2Item.id, 4, ReturnCondition.DAMAGED)), ReturnSettlementType.CREDIT_NOTE, reason = "E2 damaged")

    val allEvents = lifecycleRepo.allAdjustmentEvents.first()
    val cogsDeltaE1 = allEvents.filter { it.sourceEntityType == "SALES_RETURN" && it.sourceEntityId in setOf(retE1Damaged, retE1Resellable) }.sumOf { it.cogsDeltaPaise }
    val cogsDeltaE2 = allEvents.filter { it.sourceEntityType == "SALES_RETURN" && it.sourceEntityId in setOf(retE2Resellable, retE2Damaged) }.sumOf { it.cogsDeltaPaise }
    assertEquals("Order 1 must restore exactly ₹60 (6,000p) COGS", -6_000L, cogsDeltaE1)
    assertEquals("Order 2 must restore exactly ₹60 (6,000p) COGS regardless of order", cogsDeltaE1, cogsDeltaE2)
    val batchEAfter = inventoryRepo.allBatchesIncludingInactive.first().first { it.batchNumber == "B-SCEN-E" }
    assertEquals("Only the 12 resellable pieces (6+6) should be restored to inventory", 12, batchEAfter.currentQuantityPieces)

    // --- Scenario F: Cross-day payment reversal preserves original-day record & applies effective-date reversal ---
    val custF = customerRepo.saveCustomer(Customer(shopName = "ShopF", ownerName = "F", phoneNumber = "9800200209", address = "Kochi", creditLimitPaise = 0L))
    val calToday = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 11); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val todayNoon = calToday.timeInMillis
    val yesterdayNoon = todayNoon - dayMs
    val yesterdayStart = Calendar.getInstance().apply {
      timeInMillis = yesterdayNoon
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val todayStart = yesterdayStart + dayMs
    val tomorrowStart = todayStart + dayMs

    val payEntryId = salesRepo.recordCustomerPayment(
      customerId = custF,
      amountPaise = 30_000L, // ₹300 received yesterday
      paymentDate = yesterdayNoon,
      paymentMethod = PaymentMethod.UPI,
      notes = "Scenario F payment"
    )
    subledgerRepo.reversePaymentTransaction(
      entryId = payEntryId,
      reason = "Scenario F cross-day reversal"
    )

    val fEntries = subledgerRepo.allEntries.first().filter { it.partyId == custF }
    assertEquals("Net balance after payment + reversal must be ₹0", 0L, SubledgerCalculationEngine.calculateCustomerBalance(fEntries))
    val yestCash = BusinessReportEngine.calculateAuthoritativePeriodReport(
      lifecycleRepo.allBaselines.first(), lifecycleRepo.allAdjustmentEvents.first(),
      salesRepo.allSales.first(), salesRepo.allSalesItems.first(),
      purchaseRepo.allPurchases.first(), purchaseRepo.allPurchaseItems.first(),
      expenseRepo.allExpenses.first(), subledgerEntries = fEntries,
      dateWindow = DateWindow("YEST", "Yesterday", yesterdayStart, todayStart - 1L, todayStart),
      nowMillis = todayNoon
    ).cashFlow
    val todayCash = BusinessReportEngine.calculateAuthoritativePeriodReport(
      lifecycleRepo.allBaselines.first(), lifecycleRepo.allAdjustmentEvents.first(),
      salesRepo.allSales.first(), salesRepo.allSalesItems.first(),
      purchaseRepo.allPurchases.first(), purchaseRepo.allPurchaseItems.first(),
      expenseRepo.allExpenses.first(), subledgerEntries = fEntries,
      dateWindow = DateWindow("TODAY", "Today", todayStart, tomorrowStart - 1L, tomorrowStart),
      nowMillis = todayNoon
    ).cashFlow
    assertEquals("Original yesterday receipt ₹300 must remain preserved on yesterday", 30_000L, yestCash.customerCashReceiptsPaise)
    assertEquals("Today effective-date reversal must reduce today cash receipts by -₹300", -30_000L, todayCash.customerCashReceiptsPaise)
  }
}
