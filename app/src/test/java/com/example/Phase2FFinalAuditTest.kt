package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.DatabaseMigrations
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.FinancialInvoiceBaselineEntity
import com.example.data.local.entity.SubledgerEntryEntity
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
import com.example.data.repository.UnresolvedExpenseReversalPolicyException
import com.example.data.repository.UnresolvedStockAdjustmentPolicyException
import com.example.data.repository.toDomain
import com.example.data.sync.CloudSyncSafetyGate
import com.example.data.sync.SyncBlockReason
import com.example.data.sync.SyncGateDecision
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.DateWindow
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.Customer
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.DiscountType
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.service.ExportDocumentService
import com.example.service.ExportFormat
import com.example.service.NewerLocalDataOverwriteException
import com.example.session.MutationsFrozenException
import com.example.session.SessionMutationGate
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase2FFinalAuditTest {

  private val composeTestRule = createComposeRule()
  private val migrationHelper = MigrationTestHelper(
    InstrumentationRegistry.getInstrumentation(),
    IceTrackDatabase::class.java,
    emptyList(),
    FrameworkSQLiteOpenHelperFactory()
  )
  private val viewModelStore = ViewModelStore()
  private lateinit var queryExecutor: ExecutorService
  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase

  private lateinit var productRepo: ProductRepository
  private lateinit var supplierRepo: SupplierRepository
  private lateinit var customerRepo: CustomerRepository
  private lateinit var inventoryRepo: InventoryRepository
  private lateinit var purchaseRepo: PurchaseRepository
  private lateinit var salesRepo: SalesRepository
  private lateinit var expenseRepo: ExpenseRepository
  private lateinit var subledgerRepo: SubledgerRepository
  private lateinit var lifecycleRepo: InvoiceLifecycleRepository
  private lateinit var returnRepo: ReturnRepository
  private lateinit var refundRepo: RefundRepository

  private val dayMs = 86_400_000L

  @get:Rule
  val ruleChain: RuleChain = RuleChain
    .outerRule(migrationHelper)
    .around(object : ExternalResource() {
      override fun before() {
        TestPdfBackendSupport.install()
        context = ApplicationProvider.getApplicationContext()
        queryExecutor = Executors.newFixedThreadPool(2)
        db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
          .allowMainThreadQueries()
          .setQueryExecutor(queryExecutor)
          .build()
        productRepo = ProductRepository(db)
        supplierRepo = SupplierRepository(db)
        customerRepo = CustomerRepository(db)
        inventoryRepo = InventoryRepository(db)
        purchaseRepo = PurchaseRepository(db)
        salesRepo = SalesRepository(db)
        expenseRepo = ExpenseRepository(db)
        subledgerRepo = SubledgerRepository(db)
        lifecycleRepo = InvoiceLifecycleRepository(db)
        returnRepo = ReturnRepository(db)
        refundRepo = RefundRepository(db)
      }

      override fun after() {
        viewModelStore.clear()
        ShadowLooper.idleMainLooper()
        queryExecutor.shutdown()
        queryExecutor.awaitTermination(5, TimeUnit.SECONDS)
        db.close()
        TestPdfBackendSupport.reset()
      }
    })
    .around(composeTestRule)

  private fun <T : ViewModel> trackVm(vm: T): T {
    viewModelStore.put(vm::class.java.name + "@" + System.identityHashCode(vm), vm)
    return vm
  }

  private fun midDayMillis(offsetDays: Int): Long {
    return Calendar.getInstance().apply {
      add(Calendar.DAY_OF_YEAR, offsetDays)
      set(Calendar.HOUR_OF_DAY, 12)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  private suspend fun computeReport(window: DateWindow, nowMillis: Long) =
    BusinessReportEngine.calculateAuthoritativePeriodReport(
      baselines = db.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() },
      adjustmentEvents = db.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
      salesInvoices = db.salesInvoiceDao().getAllSync().map { it.toDomain() },
      salesItems = db.salesInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
      purchaseInvoices = db.purchaseInvoiceDao().getAllSync().map { it.toDomain() },
      purchaseItems = db.purchaseInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
      expenses = db.expenseDao().getAllIncludingDeletedSync().map { it.toDomain() },
      salesReturns = db.salesReturnDao().getAllSync().map { it.toDomain() },
      salesReturnItems = db.salesReturnDao().getAllItemsSync().map { it.toDomain() },
      purchaseReturns = db.purchaseReturnDao().getAllSync().map { it.toDomain() },
      subledgerEntries = db.subledgerDao().getAllEntriesSync().map { it.toDomain() },
      refundRecords = db.refundRecordDao().getAllSync().map { it.toDomain() },
      batches = db.productBatchDao().getAllBatchesSync().map { it.toDomain() },
      dateWindow = window,
      nowMillis = nowMillis
    )

  // 1. Cross-day payment reversal cash flow + missing-reversedAt legacy V5 disclosure
  @Test
  fun crossDayPaymentReversal_preservesYesterdayCashFlowShowsNegativeTodayAndDisclosesMissingTimestamp() {
    runBlocking {
      val today = System.currentTimeMillis()
      val yesterday = midDayMillis(-1)

      val supId = supplierRepo.saveSupplier(
        Supplier(name = "Dairy King", contactPerson = "S", phoneNumber = "9847000100", address = "Kochi")
      )
      val custId = customerRepo.saveCustomer(
        Customer(shopName = "Snow Spot", ownerName = "A", phoneNumber = "9847000200", address = "Calicut")
      )

      // Yesterday: customer paid ₹5,000, business paid supplier ₹3,000
      val custPayId = salesRepo.recordCustomerPayment(
        customerId = custId,
        amountPaise = 500_000L,
        paymentDate = yesterday,
        paymentMethod = PaymentMethod.UPI,
        notes = "Yesterday customer receipt"
      )
      val supPayId = purchaseRepo.recordSupplierPayment(
        supplierId = supId,
        amountPaise = 300_000L,
        paymentDate = yesterday,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        notes = "Yesterday supplier payment"
      )

      // Today: reverse both payments
      subledgerRepo.reversePaymentTransaction(custPayId, "Cheque/UPI bounced today")
      subledgerRepo.reversePaymentTransaction(supPayId, "Supplier transfer reversed today")

      // Also insert 1 legacy V5 reversed payment missing reversedAt timestamp
      db.subledgerDao().insert(
        SubledgerEntryEntity(
          partyType = PartyType.CUSTOMER,
          partyId = custId,
          entryType = SubledgerEntryType.PAYMENT,
          referenceType = "LEGACY_V5_PAYMENT",
          referenceId = 999L,
          debitPaise = 0L,
          creditPaise = 100_000L,
          entryDate = yesterday,
          isReversed = true,
          reversedAt = null,
          notes = "Legacy V5 reversed without timestamp"
        )
      )

      val yesterdayWindow = DateWindow(
        rangeKey = "YESTERDAY",
        label = "Yesterday",
        startMillis = BusinessReportEngine.startOfLocalDayMillis(yesterday),
        endMillis = BusinessReportEngine.endOfLocalDayMillis(yesterday)
      )
      val todayWindow = BusinessReportEngine.computeDateWindow("TODAY", today)
      val allWindow = BusinessReportEngine.computeDateWindow("ALL", today)

      val yestRep = computeReport(yesterdayWindow, today)
      assertEquals(500_000L, yestRep.cashFlow.customerCashReceiptsPaise)
      assertEquals(300_000L, yestRep.cashFlow.supplierCashPaymentsPaise)

      val todayRep = computeReport(todayWindow, today)
      assertEquals(-500_000L, todayRep.cashFlow.customerCashReceiptsPaise)
      assertEquals(-300_000L, todayRep.cashFlow.supplierCashPaymentsPaise)
      // Payment reversals must never be conflated into Refunds Paid/Collected
      assertEquals(0L, todayRep.cashFlow.customerRefundsPaidPaise)
      assertEquals(0L, todayRep.cashFlow.supplierRefundsCollectedPaise)

      val allRep = computeReport(allWindow, today)
      assertEquals(0L, allRep.cashFlow.customerCashReceiptsPaise)
      assertEquals(0L, allRep.cashFlow.supplierCashPaymentsPaise)
      assertEquals(1, allRep.legacyLimitations.legacyReversedPaymentsWithoutDateCount)
      assertTrue(allRep.legacyLimitations.hasCriticalMissingHistory)
    }
  }

  // 2. Prior-day historical expense soft-delete is blocked while same-day cleanup remains allowed
  @Test
  fun historicalExpenseSoftDelete_isBlockedWithoutReversalPolicyWhileSameDayCleanupWorks() {
    runBlocking {
      val today = System.currentTimeMillis()
      val yesterday = midDayMillis(-1)

      val yesterdayExpenseId = expenseRepo.recordExpense(
        category = ExpenseCategory.VEHICLE_FUEL,
        amountPaise = 80_000L,
        expenseDate = yesterday,
        paymentMethod = PaymentMethod.CASH,
        referenceNumber = "FUEL-YEST",
        notes = "Yesterday fuel"
      )
      val todayExpenseId = expenseRepo.recordExpense(
        category = ExpenseCategory.ICE_SALT_PACKAGING,
        amountPaise = 20_000L,
        expenseDate = today,
        paymentMethod = PaymentMethod.CASH,
        referenceNumber = "ICE-TODAY",
        notes = "Accidental today entry"
      )

      try {
        expenseRepo.softDelete(yesterdayExpenseId)
        fail("Historical prior-day expense soft-delete must throw UnresolvedExpenseReversalPolicyException")
      } catch (_: UnresolvedExpenseReversalPolicyException) {
      }
      assertEquals(null, db.expenseDao().getByIdSync(yesterdayExpenseId)!!.deletedAt)

      // Same-day delete succeeds cleanly
      expenseRepo.softDelete(todayExpenseId)
      assertNotNull(db.expenseDao().getByIdSync(todayExpenseId)!!.deletedAt)

      val yestWin = DateWindow(
        rangeKey = "YESTERDAY",
        label = "Yesterday",
        startMillis = BusinessReportEngine.startOfLocalDayMillis(yesterday),
        endMillis = BusinessReportEngine.endOfLocalDayMillis(yesterday)
      )
      val yestRep = computeReport(yestWin, today)
      assertEquals(80_000L, yestRep.profitLoss.totalOperatingExpensesPaise)
      assertEquals(80_000L, yestRep.cashFlow.operatingCashExpensesPaise)

      val todayRep = computeReport(BusinessReportEngine.computeDateWindow("TODAY", today), today)
      assertEquals(0L, todayRep.profitLoss.totalOperatingExpensesPaise)
    }
  }

  // 3. CSV whitespace-padded formula injection protection + XLSX inlineStr + Production PDF strict error propagation
  @Test
  fun exportSecurity_neutralizesWhitespacePaddedCsvFormulasAndFailsLoudlyWithoutPdfTestStub() {
    val now = midDayMillis(0)
    val attacks = listOf(
      "=SUM(A1)",
      "  =SUM(A1)",
      " \t+cmd|' /C calc'!A0",
      "\t-1+1",
      " -1+1",
      "\r@SUM(1,2)"
    )

    attacks.forEachIndexed { idx, payload ->
      val csv = ExportDocumentService.generateSalesReportCsv(
        salesInvoices = listOf(
          SalesInvoice(
            id = (idx + 1).toLong(),
            invoiceNumber = "INV-SEC-$idx",
            customerId = 1L,
            invoiceDate = now,
            dueDate = now + dayMs,
            totalAmountPaise = 10_000L
          )
        ),
        customers = mapOf(1L to payload),
        productSales = emptyList(),
        shopSales = emptyList(),
        dateFilter = "Today"
      )
      val expectedNormalized = payload.replace("\r\n", " ").replace("\r", " ").replace("\n", " ")
      assertTrue(
        "CSV must prefix leading apostrophe for formula payload [$payload]",
        csv.contains("\"'$expectedNormalized\"")
      )
    }

    // Valid negative currency values remain unmangled in CSV and XLSX uses inlineStr (zero <f> tags)
    val negSummary = com.example.domain.engine.ProfitLossSummary(
      totalSalesRevenuePaise = -100_000L,
      totalCogsPaise = 0L,
      grossProfitPaise = -100_000L,
      totalOperatingExpensesPaise = 0L,
      netProfitPaise = -100_000L,
      invoiceCount = 0,
      totalPiecesSold = 0,
      usesAuthoritativeBaselineModel = true
    )
    val plCsv = ExportDocumentService.generateProfitLossCsv(negSummary, "Today")
    assertTrue(plCsv.contains("\"-1,000.00\""))

    val exportDir = File(context.cacheDir, "p2f_export_sec").apply { mkdirs() }
    try {
      val xlsxFile = ExportDocumentService.generateSalesReportXlsx(
        context = context,
        salesInvoices = listOf(
          SalesInvoice(
            id = 99L,
            invoiceNumber = "INV-XLSX-SEC",
            customerId = 1L,
            invoiceDate = now,
            dueDate = now + dayMs,
            totalAmountPaise = 10_000L
          )
        ),
        customers = mapOf(1L to "=2+2"),
        productSales = emptyList(),
        dateFilter = "Today",
        overrideDir = exportDir
      )
      assertTrue(ExportDocumentService.validateExportedFile(xlsxFile, ExportFormat.XLSX))
      ZipFile(xlsxFile).use { zip ->
        val sheetXml = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
        assertFalse("XLSX must never emit Excel formula <f> tags", sheetXml.contains("<f>"))
        assertTrue(sheetXml.contains("inlineStr"))
      }

      // Production PDF backend (no test stub) must fail loudly with IOException in Robolectric/JVM instead of writing a fake stub
      TestPdfBackendSupport.reset()
      val prodPdfTarget = File(exportDir, "prod_should_fail.pdf")
      var threwIo = false
      try {
        ExportDocumentService.renderPdfSafely(
          context = context,
          fileName = prodPdfTarget.name,
          title = "Production Strict PDF Check",
          subtitle = "Must throw IOException when PdfDocument unavailable",
          tableHeaders = listOf("Col1", "Col2"),
          tableRows = listOf(listOf("A", "B")),
          overrideDir = exportDir
        )
      } catch (_: IOException) {
        threwIo = true
      }
      assertTrue("Production renderPdfSafely must throw IOException on PdfDocument failure", threwIo)
      assertFalse(
        "Production must never emit fallback stub PDF on failure",
        ExportDocumentService.validateExportedFile(prodPdfTarget, ExportFormat.PDF)
      )
    } finally {
      TestPdfBackendSupport.install()
      exportDir.deleteRecursively()
    }
  }

  // 4. Financial Addendum Examples A-F: Odd-lot cost conservation, Box/Carton pricing, Return COGS, Zero-value stock & surplus block
  @Test
  fun addendumNumericalExamples_conserveExactPaiseAcrossPurchasesPricingEditsAndReturns() {
    runBlocking {
      val today = midDayMillis(0)
      val yesterday = midDayMillis(-1)

      val prodId = productRepo.saveProductWithUnit(
        product = Product(
          name = "Choco Cone Special",
          sku = "CCS-12",
          category = "Cones",
          defaultPurchasePricePaise = 833L,
          defaultPurchasePricePerBoxPaise = 19_000L,
          defaultSellingPricePaise = 1_500L,
          defaultSellingPricePerBoxPaise = 28_000L,
          minStockLevelPieces = 2
        ),
        piecesPerBox = 20,
        boxesPerCarton = 5
      )
      val supId = supplierRepo.saveSupplier(
        Supplier(name = "Creamland Dairy", contactPerson = "K", phoneNumber = "9847000301", address = "Kochi")
      )
      val custId = customerRepo.saveCustomer(
        Customer(shopName = "Metro Chillers", ownerName = "M", phoneNumber = "9847000302", address = "Trivandrum")
      )

      // Customer custom Box price ₹275.00/Box (27,500p), custom Piece price unconfigured (null) -> PricingResolutionEngine
      db.customerProductPriceDao().insertOrUpdate(
        com.example.data.local.entity.CustomerProductPriceEntity(
          customerId = custId,
          productId = prodId,
          customSellingPricePaise = null,
          customSellingPricePerBoxPaise = 27_500L
        )
      )
      val loadedProd = db.productDao().getProductSync(prodId)!!.toDomain()
      val loadedUnit = ProductUnit(productId = prodId, piecesPerBox = 20, boxesPerCarton = 5)
      val loadedCustPrice = db.customerProductPriceDao().getPrice(custId, prodId)?.toDomain()

      val resolvedBox = PricingResolutionEngine.resolveCustomerUnitPrice(
        product = loadedProd,
        productUnit = loadedUnit,
        customerPrice = loadedCustPrice,
        unitType = UnitType.BOX
      )
      assertEquals(27_500L, resolvedBox.ratePaise)
      assertEquals(PricingSourceKind.CUSTOMER_BOX_OVERRIDE, resolvedBox.sourceKind)
      // Carton derived ONLY from custom Box * 5 (independent of Piece price!) -> 137,500p
      val resolvedCarton = PricingResolutionEngine.resolveCustomerUnitPrice(
        product = loadedProd,
        productUnit = loadedUnit,
        customerPrice = loadedCustPrice,
        unitType = UnitType.CARTON
      )
      assertEquals(137_500L, resolvedCarton.ratePaise)

      // Example A: Purchase 12 pcs total ₹100 (10,000p -> odd 833.33...p/pc) + ₹15 (1,500p) capitalized freight + ₹10 (1,000p) non-inv
      val purId = purchaseRepo.createPurchaseInvoice(
        supplierId = supId,
        invoiceNumber = "PUR-EXA-01",
        invoiceDate = yesterday,
        dueDate = yesterday + 15 * dayMs,
        items = listOf(
          PurchaseInvoiceItem(
            productId = prodId,
            batchNumber = "B-EXA",
            expiryDate = today + 60 * dayMs,
            quantityPieces = 12,
            costPerPiecePaise = 833L,
            lineTotalPaise = 10_000L
          )
        ),
        paidAmountPaise = 0L,
        paymentMethod = null,
        notes = "Odd lot + split freight",
        additionalChargesPaise = 2_500L,
        capitalizedAcquisitionChargesPaise = 1_500L,
        nonInventoryChargesPaise = 1_000L
      )
      val batchId = db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single().id
      assertEquals(11_500L, db.productBatchDao().getById(batchId)!!.remainingTotalCostPaise)

      // Also test Example E: Free batch (₹0 cost) requesting capitalized freight ₹40 -> reclassified non-inventory
      val freePurId = purchaseRepo.createPurchaseInvoice(
        supplierId = supId,
        invoiceNumber = "PUR-FREE-01",
        invoiceDate = yesterday,
        dueDate = yesterday + 15 * dayMs,
        items = listOf(
          PurchaseInvoiceItem(
            productId = prodId,
            batchNumber = "B-FREE",
            expiryDate = today + 120 * dayMs,
            quantityPieces = 10,
            costPerPiecePaise = 0L,
            lineTotalPaise = 0L
          )
        ),
        paidAmountPaise = 0L,
        paymentMethod = null,
        notes = "Promo free batch",
        additionalChargesPaise = 4_000L,
        capitalizedAcquisitionChargesPaise = 4_000L,
        nonInventoryChargesPaise = 0L
      )
      val freeBill = db.purchaseInvoiceDao().getAllSync().first { it.id == freePurId }
      assertEquals(ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE, freeBill.chargeClassificationProvenance)
      assertEquals(4_000L, freeBill.nonInventoryChargesPaise)
      val freeBatch = db.productBatchDao().getBatchesByPurchaseInvoiceSync(freePurId).single()
      assertEquals(0L, freeBatch.remainingTotalCostPaise)

      // Unbacked surplus stock adjustment (+1) must be blocked by UnresolvedStockAdjustmentPolicyException
      try {
        inventoryRepo.adjustStock(batchId, +1, "Unbacked extra piece")
        fail("Unbacked +1 adjustment must throw UnresolvedStockAdjustmentPolicyException")
      } catch (_: UnresolvedStockAdjustmentPolicyException) {
      }

      // Yesterday: Sale ₹5,000 (10 pcs @ ₹500 each, 50_000p each from B-EXA) -> Today: Return 2 pcs ₹1,000 (1 resellable + 1 melted)
      val saleId = salesRepo.createSalesInvoice(
        customerId = custId,
        invoiceNumber = "INV-EXF-01",
        invoiceDate = yesterday,
        dueDate = yesterday + 7 * dayMs,
        requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 50_000L)),
        paidAmountPaise = 0L,
        paymentMethod = null,
        notes = "Yesterday 5000 sale"
      )
      val batchAfterSale = db.productBatchDao().getById(batchId)!!
      val saleItem = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).single()
      assertEquals(11_500L, saleItem.allocatedCogsPaise + batchAfterSale.remainingTotalCostPaise)

      returnRepo.createSalesReturn(
        salesInvoiceId = saleId,
        returnDate = today,
        requestedLines = listOf(
          ReturnRepository.RequestedSalesReturnLine(saleItem.id, 1, ReturnCondition.RESELLABLE),
          ReturnRepository.RequestedSalesReturnLine(saleItem.id, 1, ReturnCondition.MELTED)
        ),
        settlementType = ReturnSettlementType.CREDIT_NOTE,
        reason = "1 resellable + 1 melted"
      )

      val yestWin = DateWindow("YESTERDAY", "Yesterday", BusinessReportEngine.startOfLocalDayMillis(yesterday), BusinessReportEngine.endOfLocalDayMillis(yesterday))
      val todayWin = BusinessReportEngine.computeDateWindow("TODAY", today)
      val allWin = BusinessReportEngine.computeDateWindow("ALL", today)

      val yestRep = computeReport(yestWin, today)
      val todayRep = computeReport(todayWin, today)
      val allRep = computeReport(allWin, today)

      assertEquals(500_000L, yestRep.profitLoss.totalSalesRevenuePaise)
      assertEquals(-100_000L, todayRep.profitLoss.totalSalesRevenuePaise)
      assertEquals(400_000L, allRep.profitLoss.totalSalesRevenuePaise)
      // Non-inventory charges = 1,000 (bill 1) + 4,000 (bill 2 Option B) = 5,000p; operating expenses = 0
      assertEquals(5_000L, allRep.profitLoss.nonInventoryPurchaseChargesPaise)
      assertEquals(0L, allRep.profitLoss.totalOperatingExpensesPaise)
      // Total remaining batch cost + net COGS still equals 11,500p exact conservation (zero drift!)
      val currentBatchAfterReturn = db.productBatchDao().getById(batchId)!!
      assertEquals(11_500L, currentBatchAfterReturn.remainingTotalCostPaise + allRep.profitLoss.totalCogsPaise)
    }
  }

  // 5. Populated V5 -> V6 Migration (authentic V4 + MIGRATION_4_5 -> MIGRATION_5_6 -> Room V6 open)
  @Test
  fun populatedV5ToV6Migration_preservesAllHistoryAndOpensRoomV6Cleanly() {
    val dbName = "icetrack_p2f_v5_v6.db"
    val now = midDayMillis(-2)
    context.deleteDatabase(dbName)

    migrationHelper.createDatabase(dbName, 4).apply {
      DatabaseMigrations.MIGRATION_4_5.migrate(this)
      execSQL("PRAGMA user_version = 5")

      execSQL("INSERT INTO products (id, name, sku, category, defaultPurchasePricePaise, defaultSellingPricePaise, minStockLevelPieces, isActive, createdAt, deletedAt) VALUES (1, 'Kulfi Bar', 'KB-1', 'Sticks', 500, 1000, 5, 1, $now, NULL)")
      execSQL("INSERT INTO product_units (id, productId, piecesPerBox, boxesPerCarton) VALUES (1, 1, 20, 5)")
      execSQL("INSERT INTO suppliers (id, name, contactPerson, phoneNumber, address, openingBalancePaise, openingBalanceDate, creditTermsDays, creditLimitPaise, isActive, createdAt, deletedAt) VALUES (1, 'V5 Sup', 'S', '999', 'A', 0, $now, 15, 0, 1, $now, NULL)")
      execSQL("INSERT INTO customers (id, shopName, ownerName, phoneNumber, address, openingBalancePaise, openingBalanceDate, creditLimitPaise, paymentTermsDays, isActive, createdAt, deletedAt) VALUES (1, 'V5 Cust', 'C', '888', 'B', 1000, $now, 0, 7, 1, $now, NULL)")
      execSQL("INSERT INTO customer_product_prices (id, customerId, productId, customSellingPricePaise) VALUES (1, 1, 1, 900)")
      execSQL("INSERT INTO product_suppliers (id, productId, supplierId, supplierProductCode, purchaseCostPaise, isPreferredSupplier) VALUES (1, 1, 1, 'VS1', 450, 1)")
      execSQL("INSERT INTO purchase_invoices (id, invoiceNumber, supplierId, invoiceDate, dueDate, totalAmountPaise, paidAmountPaise, paymentStatus, paymentMethod, notes, isConfirmed, createdAt, subtotalPaise, discountType, discountValueRaw, discountAmountPaise, additionalChargesPaise, invoiceStatus, cancelledAt, cancellationReason, revisionVersion, updatedAt, partyNameSnapshot, partyPhoneSnapshot, partyAddressSnapshot) VALUES (1, 'PUR-V5', 1, $now, ${now + 7 * dayMs}, 10500, 5000, 'PARTIALLY_PAID', 'CASH', '', 1, $now, 10000, 'NONE', 0, 0, 500, 'ACTIVE', NULL, NULL, 1, $now, 'V5 Sup', '999', 'A')")
      execSQL("INSERT INTO product_batches (id, productId, batchNumber, purchaseInvoiceId, purchaseDate, expiryDate, initialQuantityPieces, currentQuantityPieces, purchaseCostPerPiecePaise, isActive, createdAt) VALUES (1, 1, 'B-V5', 1, $now, ${now + 30 * dayMs}, 20, 10, 500, 1, $now)")
      execSQL("INSERT INTO purchase_invoice_items (id, purchaseInvoiceId, productId, batchNumber, expiryDate, quantityPieces, costPerPiecePaise, lineTotalPaise, productNameSnapshot, unitType, unitQuantity, unitRatePaise, itemDiscountPaise) VALUES (1, 1, 1, 'B-V5', ${now + 30 * dayMs}, 20, 500, 10000, 'Kulfi Bar', 'BOX', 1, 10000, 0)")
      execSQL("INSERT INTO sales_invoices (id, invoiceNumber, customerId, invoiceDate, dueDate, totalAmountPaise, paidAmountPaise, paymentStatus, paymentMethod, notes, isConfirmed, createdAt, subtotalPaise, discountType, discountValueRaw, discountAmountPaise, additionalChargesPaise, invoiceStatus, cancelledAt, cancellationReason, revisionVersion, updatedAt, partyNameSnapshot, partyPhoneSnapshot, partyAddressSnapshot) VALUES (1, 'INV-V5', 1, $now, ${now + 7 * dayMs}, 9000, 9000, 'PAID', 'CASH', '', 1, $now, 9000, 'NONE', 0, 0, 0, 'ACTIVE', NULL, NULL, 1, $now, 'V5 Cust', '888', 'B')")
      execSQL("INSERT INTO sales_invoice_items (id, salesInvoiceId, productId, batchId, quantityPieces, unitPricePaise, lineTotalPaise, productNameSnapshot, unitType, unitQuantity, unitRatePaise, itemDiscountPaise) VALUES (1, 1, 1, 1, 10, 900, 9000, 'Kulfi Bar', 'PIECE', 10, 900, 0)")
      execSQL("INSERT INTO subledger_entries (id, partyType, partyId, entryType, referenceType, referenceId, debitPaise, creditPaise, entryDate, createdAt, notes, isReversed) VALUES (1, 'CUSTOMER', 1, 'OPENING_BALANCE', 'CUST_OB', 1, 1000, 0, $now, $now, 'OB', 0), (2, 'CUSTOMER', 1, 'INVOICE', 'SALES_INVOICE', 1, 9000, 0, $now, $now, 'Sale', 0), (3, 'CUSTOMER', 1, 'PAYMENT', 'SALES_PAYMENT', 1, 0, 9000, $now, $now, 'Paid', 0), (4, 'CUSTOMER', 1, 'PAYMENT', 'CUST_PAY', 1, 0, 2000, $now, $now, 'Reversed V5 pay', 1)")
      close()
    }

    val migrated = migrationHelper.runMigrationsAndValidate(
      dbName,
      7,
      true,
      DatabaseMigrations.MIGRATION_5_6,
      DatabaseMigrations.MIGRATION_6_7
    )
    migrated.close()

    val reopened = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbName)
      .addMigrations(
        DatabaseMigrations.MIGRATION_1_2,
        DatabaseMigrations.MIGRATION_2_3,
        DatabaseMigrations.MIGRATION_3_4,
        DatabaseMigrations.MIGRATION_4_5,
        DatabaseMigrations.MIGRATION_5_6,
        DatabaseMigrations.MIGRATION_6_7
      )
      .allowMainThreadQueries()
      .build()
    try {
      runBlocking {
        val baselines = reopened.financialInvoiceBaselineDao().getAllSync()
        assertEquals(2, baselines.size)
        assertTrue(baselines.all { it.provenance == "LEGACY_V5_UNEDITED" })

        val batches = reopened.productBatchDao().getAllBatchesSync()
        assertEquals(CostProvenance.LEGACY_V5_PIECE_COST, batches.single().costProvenance)

        val rep = BusinessReportEngine.calculateAuthoritativePeriodReport(
          baselines = baselines.map { it.toDomain() },
          adjustmentEvents = reopened.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
          salesInvoices = reopened.salesInvoiceDao().getAllSync().map { it.toDomain() },
          salesItems = reopened.salesInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
          purchaseInvoices = reopened.purchaseInvoiceDao().getAllSync().map { it.toDomain() },
          purchaseItems = reopened.purchaseInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
          expenses = reopened.expenseDao().getAllIncludingDeletedSync().map { it.toDomain() },
          subledgerEntries = reopened.subledgerDao().getAllEntriesSync().map { it.toDomain() },
          batches = batches.map { it.toDomain() },
          dateWindow = BusinessReportEngine.computeDateWindow("ALL", System.currentTimeMillis()),
          nowMillis = System.currentTimeMillis()
        )
        assertEquals(1, rep.legacyLimitations.legacyUnclassifiedPurchaseChargesCount)
        assertEquals(1, rep.legacyLimitations.legacyV5PieceCostBatchCount)
        assertEquals(1, rep.legacyLimitations.legacyReversedPaymentsWithoutDateCount)
        // Only valid dated payment (9,000p) counts in receipts; un-timestamped V5 reversed pay is excluded safely
        assertEquals(9_000L, rep.cashFlow.customerCashReceiptsPaise)
      }
    } finally {
      reopened.close()
      context.deleteDatabase(dbName)
    }
  }

  // 6. Backup/Restore newer-local-data overwrite protection (Service + SettingsViewModel + SettingsScreen checkbox)
  @Test
  fun backupRestore_protectsNewerLocalDataUntilExplicitlyConfirmedInSettingsUi() {
    runBlocking {
      val now = System.currentTimeMillis()
      val prodId = productRepo.saveProductWithUnit(
        Product(name = "Mango Bar", sku = "MB-BR", category = "Sticks", defaultPurchasePricePaise = 500L, defaultSellingPricePaise = 1000L, minStockLevelPieces = 1),
        10, 4
      )
      val supId = supplierRepo.saveSupplier(Supplier(name = "Sup BR", contactPerson = "A", phoneNumber = "9847111111", address = "A"))
      val custId = customerRepo.saveCustomer(Customer(shopName = "Shop BR", ownerName = "B", phoneNumber = "9847222222", address = "B"))
      purchaseRepo.createPurchaseInvoice(
        supId, "PUR-BR-1", now - 2_000L, now + 7 * dayMs,
        listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-BR", expiryDate = now + 30 * dayMs, quantityPieces = 20, costPerPiecePaise = 500L, lineTotalPaise = 10_000L)),
        0L, null, ""
      )

      val olderBackupJson = BackupRestoreService.exportDatabaseFromDatabase(db)
      val backupParsed = BackupRestoreService.validateBackupJson(olderBackupJson)
      assertTrue(backupParsed.isValid)
      assertTrue(backupParsed.exportedAt > 0L)

      // Advance clock and create newer local sale AFTER backup timestamp
      Thread.sleep(20)
      salesRepo.createSalesInvoice(
        custId, "INV-NEWER-LOCAL", System.currentTimeMillis(), now + 7 * dayMs,
        listOf(SalesRepository.RequestedSaleLine(prodId, 5, 1000L)),
        0L, null, "Newer transaction"
      )
      assertEquals(1, db.salesInvoiceDao().getAllSync().size)

      // Guarded restore WITHOUT confirmation throws NewerLocalDataOverwriteException and keeps newer sale
      var blocked = false
      try {
        BackupRestoreService.restoreDatabaseFromJson(
          db = db,
          jsonString = olderBackupJson,
          reason = "Unconfirmed overwrite attempt",
          blockIfLocalDataIsNewerWithoutConfirmation = true,
          confirmedOverwriteNewerLocalData = false
        )
      } catch (_: NewerLocalDataOverwriteException) {
        blocked = true
      }
      assertTrue(blocked)
      assertEquals(1, db.salesInvoiceDao().getAllSync().size)

      // SettingsViewModel + SettingsScreen require explicit checkbox before Replace & Restore enables
      val backupFile = File(context.cacheDir, "p2f_older_backup.json").apply { writeText(olderBackupJson) }
      try {
        val settingsVm = trackVm(SettingsViewModel(SettingsRepository(db), database = db))
        settingsVm.inspectBackupFromUri(context, Uri.fromFile(backupFile))

        composeTestRule.setContent {
          IceTrackTheme {
            Box(modifier = Modifier.width(411.dp).height(900.dp)) {
              SettingsScreen(viewModel = settingsVm)
            }
          }
        }

        composeTestRule.waitUntil(5000L) {
          ShadowLooper.idleMainLooper()
          settingsVm.uiState.value.pendingRestoreValidation != null
        }
        composeTestRule.waitForIdle()

        assertTrue(settingsVm.uiState.value.pendingRestoreConflict?.hasNewerLocalDataThanBackup == true)
        assertFalse(settingsVm.uiState.value.confirmedOverwriteNewerData)

        composeTestRule.onNodeWithTag("restore_newer_local_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("confirm_restore_backup_btn").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("confirm_newer_overwrite_checkbox").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_restore_backup_btn").assertIsEnabled().performClick()

        composeTestRule.waitUntil(5000L) {
          ShadowLooper.idleMainLooper()
          settingsVm.uiState.value.pendingRestoreValidation == null &&
            settingsVm.uiState.value.backupMessage?.contains("Restore complete") == true
        }
        assertEquals(0, db.salesInvoiceDao().getAllSync().size)
        assertTrue(db.financialAuditLogDao().getAllSync().any { it.operationType.name == "BACKUP_RESTORE" })
      } finally {
        backupFile.delete()
      }
    }
  }

  // 7. Idempotency rollback-safe retry + conflict + CloudSyncPaused + SessionMutationGate lock
  @Test
  fun idempotencyRetryConflict_andCloudSyncPauseAndSessionMutationGate_holdAcrossAudit() {
    runBlocking {
      val now = System.currentTimeMillis()
      val prodId = productRepo.saveProductWithUnit(
        Product(name = "Retry Cup", sku = "RC-1", category = "Cups", defaultPurchasePricePaise = 400L, defaultSellingPricePaise = 800L, minStockLevelPieces = 1),
        10, 4
      )
      val supId = supplierRepo.saveSupplier(Supplier(name = "Retry Sup", contactPerson = "S", phoneNumber = "9847333333", address = "A"))
      val custId = customerRepo.saveCustomer(SupplierCompatCustomer("Retry Shop"))
      purchaseRepo.createPurchaseInvoice(
        supId, "PUR-RET-1", now - dayMs, now + dayMs,
        listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-RET", expiryDate = now + 30 * dayMs, quantityPieces = 5, costPerPiecePaise = 400L, lineTotalPaise = 2_000L)),
        0L, null, ""
      )

      // 1) Failed sale (insufficient stock 10 > 5) must NOT leave failed idempotency blocker preventing valid retry or same-key cleanup
      val opKey = "sale-retry-audit-key"
      try {
        salesRepo.createSalesInvoice(
          custId, "INV-FAIL-STOCK", now, now + 7 * dayMs,
          listOf(SalesRepository.RequestedSaleLine(prodId, 10, 800L)),
          0L, null, "", idempotencyKey = opKey
        )
        fail("Insufficient stock must fail")
      } catch (e: Exception) {
        assertTrue(
          "Expected insufficient stock error, got: ${e.message}",
          (e.message ?: "").contains("stock", ignoreCase = true)
        )
      }

      // Same key with valid qty=3 now commits cleanly
      val committedId = salesRepo.createSalesInvoice(
        custId, "INV-RETRY-OK", now, now + 7 * dayMs,
        listOf(SalesRepository.RequestedSaleLine(prodId, 3, 800L)),
        0L, null, "", idempotencyKey = opKey
      )
      // Duplicate exact replay returns same ID without deducting extra stock
      val replayId = salesRepo.createSalesInvoice(
        custId, "INV-RETRY-OK", now, now + 7 * dayMs,
        listOf(SalesRepository.RequestedSaleLine(prodId, 3, 800L)),
        0L, null, "", idempotencyKey = opKey
      )
      assertEquals(committedId, replayId)
      assertEquals(2, db.productBatchDao().getActiveBatchesForProductSync(prodId).sumOf { it.currentQuantityPieces })

      // Different payload with committed key rejects loudly
      try {
        salesRepo.createSalesInvoice(
          custId, "INV-RETRY-OK", now, now + 7 * dayMs,
          listOf(SalesRepository.RequestedSaleLine(prodId, 4, 800L)),
          0L, null, "", idempotencyKey = opKey
        )
        fail("Different payload with committed key must throw IdempotencyPayloadConflictException")
      } catch (_: IdempotencyPayloadConflictException) {
      }

      // 2) Cloud Sync remains paused in Phase 2F (Phase 1 owner decision preserved)
      assertTrue(CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)
      assertTrue(CloudSyncSafetyGate.isPhase1SyncPaused)
      val syncDecision = CloudSyncSafetyGate.checkSyncAllowed("uid-123")
      assertTrue(syncDecision is SyncGateDecision.Blocked && syncDecision.reason == SyncBlockReason.PHASE1_PAUSED)

      // 3) SessionMutationGate frozen state blocks financial writes
      val gate = SessionMutationGate()
      gate.freezeAndDrain(isDbInTransaction = { false }, timeoutMs = 500L)
      val gatedExpenseRepo = ExpenseRepository(db, gate)
      try {
        gatedExpenseRepo.recordExpense(ExpenseCategory.MISCELLANEOUS, 500L, now, PaymentMethod.CASH, "Gated", "")
        fail("Frozen SessionMutationGate must block financial mutation")
      } catch (_: MutationsFrozenException) {
      }
    }
  }

  private fun SupplierCompatCustomer(name: String): Customer = Customer(
    shopName = name,
    ownerName = "Owner",
    phoneNumber = "9847000999",
    address = "Address"
  )
}
