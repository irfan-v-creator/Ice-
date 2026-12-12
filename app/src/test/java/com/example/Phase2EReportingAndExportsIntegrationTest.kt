package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.FinancialInvoiceBaselineEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.PurchaseInvoiceEntity
import com.example.data.local.entity.SalesInvoiceEntity
import com.example.data.local.entity.SalesInvoiceItemEntity
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.RefundRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.repository.toDomain
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.DateWindow
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.ProfitLossSummary
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.RefundExecutionStatus
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.SalesInvoice
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.service.ExportDocumentService
import com.example.service.ExportFormat
import com.example.ui.screens.ReportsAnalyticsScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.ReportsViewModel
import com.example.ui.viewmodel.SalesViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.Calendar
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase2EReportingAndExportsIntegrationTest {

  private val composeTestRule = createComposeRule()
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
    .outerRule(object : ExternalResource() {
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

  private fun <T> awaitState(
    flow: StateFlow<T>,
    timeoutMs: Long = 5000L,
    predicate: (T) -> Boolean
  ): T {
    val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    val job = scope.launch { flow.collect {} }
    try {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (!predicate(flow.value) && System.currentTimeMillis() < deadline) {
        ShadowLooper.idleMainLooper()
        Thread.sleep(15)
      }
      assertTrue("Timed out waiting for StateFlow predicate; last=${flow.value}", predicate(flow.value))
      return flow.value
    } finally {
      job.cancel()
      scope.cancel()
    }
  }

  private fun makeReportsVm(clockNowMillis: () -> Long): ReportsViewModel = trackVm(
    ReportsViewModel(
      salesRepo = salesRepo,
      purchaseRepo = purchaseRepo,
      productRepo = productRepo,
      customerRepo = customerRepo,
      supplierRepo = supplierRepo,
      inventoryRepo = inventoryRepo,
      expenseRepo = expenseRepo,
      subledgerRepo = subledgerRepo,
      returnRepo = returnRepo,
      lifecycleRepo = lifecycleRepo,
      refundRepo = refundRepo,
      clockMillis = clockNowMillis
    )
  )

  private fun midDayMillis(daysOffset: Int = 0): Long {
    val startToday = BusinessReportEngine.startOfLocalDayMillis(System.currentTimeMillis())
    return startToday + daysOffset * dayMs + (12L * 60L * 60L * 1000L)
  }

  private suspend fun seedCatalogAndStock(
    purchaseDate: Long,
    qtyPieces: Int = 1000,
    purchaseCostPaise: Long = 500L,
    sellingPricePaise: Long = 1000L
  ): Triple<Long, Long, Long> {
    val prodId = productRepo.saveProductWithUnit(
      product = Product(
        name = "Choco Cone",
        sku = "CC-${System.nanoTime()}",
        category = "Cones",
        defaultPurchasePricePaise = purchaseCostPaise,
        defaultPurchasePricePerBoxPaise = purchaseCostPaise * 20,
        defaultSellingPricePaise = sellingPricePaise,
        defaultSellingPricePerBoxPaise = sellingPricePaise * 20,
        minStockLevelPieces = 10
      ),
      piecesPerBox = 20,
      boxesPerCarton = 5
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(
        name = "Polar Dairy",
        contactPerson = "Mani",
        phoneNumber = "9847000101",
        address = "Ernakulam",
        openingBalancePaise = 0L,
        openingBalanceDate = purchaseDate
      )
    )
    val custId = customerRepo.saveCustomer(
      Customer(
        shopName = "Marine Drive Scoop",
        ownerName = "Deepak",
        phoneNumber = "9847000202",
        address = "Marine Drive",
        openingBalancePaise = 0L,
        openingBalanceDate = purchaseDate,
        creditLimitPaise = 0L,
        paymentTermsDays = 7
      )
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-SEED-${System.nanoTime()}",
      invoiceDate = purchaseDate,
      dueDate = purchaseDate + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-SEED-${System.nanoTime()}",
          expiryDate = purchaseDate + 120 * dayMs,
          quantityPieces = qtyPieces,
          costPerPiecePaise = purchaseCostPaise,
          lineTotalPaise = qtyPieces.toLong() * purchaseCostPaise
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Seed stock"
    )
    return Triple(prodId, supId, custId)
  }

  private suspend fun computeReportForWindow(window: DateWindow, nowMillis: Long) =
    BusinessReportEngine.calculateAuthoritativePeriodReport(
      baselines = db.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() },
      adjustmentEvents = db.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
      salesInvoices = db.salesInvoiceDao().getAllSync().map { it.toDomain() },
      salesItems = db.salesInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
      purchaseInvoices = db.purchaseInvoiceDao().getAllSync().map { it.toDomain() },
      purchaseItems = db.purchaseInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
      expenses = db.expenseDao().getAllIncludingDeletedSync().filter { it.deletedAt == null }.map { it.toDomain() },
      salesReturns = db.salesReturnDao().getAllSync().map { it.toDomain() },
      salesReturnItems = db.salesReturnDao().getAllItemsSync().map { it.toDomain() },
      purchaseReturns = db.purchaseReturnDao().getAllSync().map { it.toDomain() },
      subledgerEntries = db.subledgerDao().getAllEntriesSync().map { it.toDomain() },
      refundRecords = db.refundRecordDao().getAllSync().map { it.toDomain() },
      batches = db.productBatchDao().getAllBatchesSync().map { it.toDomain() },
      customerNames = db.customerDao().getAllIncludingArchivedSync().associate { it.id to it.shopName },
      supplierNames = db.supplierDao().getAllIncludingArchivedSync().associate { it.id to it.name },
      dateWindow = window,
      nowMillis = nowMillis
    )

  // 1. Mandatory Example: Yesterday Rs 5,000 Sale + Today Rs -1,000 Return + CSV/XLSX/PDF parity
  @Test
  fun yesterdaySaleAndTodayReturn_reportsAndAllExportsAgreeAcrossWindows() {
    val (today, todayRep) = runBlocking {
    val today = midDayMillis(0)
    val yesterday = midDayMillis(-1)
    val twoDaysAgo = midDayMillis(-2)
    val (prodId, _, custId) = seedCatalogAndStock(twoDaysAgo, qtyPieces = 1000, purchaseCostPaise = 500L, sellingPricePaise = 1000L)

    // Yesterday: Rs 5,000 sale (500 pcs @ Rs 10; COGS = 500 * Rs 5 = Rs 2,500)
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-YEST-5000",
      invoiceDate = yesterday,
      dueDate = yesterday + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 500, 1000L)),
      paidAmountPaise = 500_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Yesterday full sale"
    )
    val saleItemId = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).first().id

    // Today: Rs 1,000 return (100 pcs RESELLABLE -> restores Rs 500 COGS)
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = today,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItemId, 100, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Today return of 100 pcs"
    )

    val yesterdayWin = DateWindow(
      "YESTERDAY",
      "Yesterday",
      BusinessReportEngine.startOfLocalDayMillis(yesterday),
      BusinessReportEngine.endOfLocalDayMillis(yesterday)
    )
    val todayWin = BusinessReportEngine.computeDateWindow("TODAY", today)
    val allWin = BusinessReportEngine.computeDateWindow("ALL", today)

    val yestRep = computeReportForWindow(yesterdayWin, today)
    val todayRep = computeReportForWindow(todayWin, today)
    val allRep = computeReportForWindow(allWin, today)

    // Yesterday must still show full Rs 5,000 original sale & Rs 2,500 COGS
    assertEquals(500_000L, yestRep.profitLoss.baselineSalesRevenuePaise)
    assertEquals(0L, yestRep.profitLoss.salesAdjustmentDeltaPaise)
    assertEquals(500_000L, yestRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(250_000L, yestRep.profitLoss.totalCogsPaise)
    assertEquals(250_000L, yestRep.profitLoss.grossProfitPaise)

    // Today must show -Rs 1,000 negative adjustment (NEVER clamped to 0!)
    assertEquals(0L, todayRep.profitLoss.baselineSalesRevenuePaise)
    assertEquals(-100_000L, todayRep.profitLoss.salesAdjustmentDeltaPaise)
    assertEquals(-100_000L, todayRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(-50_000L, todayRep.profitLoss.totalCogsPaise)
    assertEquals(-50_000L, todayRep.profitLoss.grossProfitPaise)
    assertEquals(-50_000L, todayRep.profitLoss.netProfitPaise)
    assertEquals(-100, todayRep.profitLoss.totalPiecesSold)

    // Cumulative All Time = Rs 4,000 net sales, Rs 2,000 COGS, Rs 2,000 profit
    assertEquals(500_000L, allRep.profitLoss.baselineSalesRevenuePaise)
    assertEquals(-100_000L, allRep.profitLoss.salesAdjustmentDeltaPaise)
    assertEquals(400_000L, allRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(200_000L, allRep.profitLoss.totalCogsPaise)
    assertEquals(200_000L, allRep.profitLoss.netProfitPaise)

    today to todayRep
  }
    // ViewModel Today filter + CSV / XLSX / PDF export consistency (outside runBlocking so Main dispatcher stays unblocked)
    val vm = makeReportsVm { today }
    vm.setDateRange("TODAY")
    val vmState = awaitState(vm.uiState) {
      it.selectedDateRange == "TODAY" && it.profitLossSummary.usesAuthoritativeBaselineModel
    }
    assertEquals(-100_000L, vmState.profitLossSummary.totalSalesRevenuePaise)
    val csv = ExportDocumentService.generateProfitLossCsv(
      summary = todayRep.profitLoss,
      dateFilter = "Today",
      authoritativeReport = todayRep
    )
    assertTrue(csv.contains("-1,000.00"))

    val exportDir = File(context.cacheDir, "p2e_test1_exports").apply { mkdirs() }
    val xlsxFile = ExportDocumentService.generateProfitLossXlsx(
      context = context,
      summary = todayRep.profitLoss,
      dateFilter = "Today",
      overrideDir = exportDir,
      authoritativeReport = todayRep
    )
    assertTrue(ExportDocumentService.validateExportedFile(xlsxFile, ExportFormat.XLSX))
    ZipFile(xlsxFile).use { zip ->
      val stylesXml = zip.getInputStream(zip.getEntry("xl/styles.xml")).bufferedReader().readText()
      val sheet1Xml = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
      assertTrue("Styles must support negative currency display", stylesXml.contains("[&lt;0]"))
      assertTrue("XLSX must store numeric -1000.00 for Today negative net sales", sheet1Xml.contains("<v>-1000.00</v>"))
      assertNotNull("XLSX should include Adjustment Events sheet", zip.getEntry("xl/worksheets/sheet2.xml"))
    }

    val pdfFile = ExportDocumentService.generateProfitLossPdf(
      context = context,
      summary = todayRep.profitLoss,
      dateFilter = "Today",
      overrideDir = exportDir,
      authoritativeReport = todayRep
    )
    assertTrue(ExportDocumentService.validateExportedFile(pdfFile, ExportFormat.PDF))
    exportDir.deleteRecursively()
  }

  // 2. Cross-period Edit, Cancellation, and Edit-then-Cancel
  @Test
  fun crossPeriodEditCancellationAndEditThenCancel_preserveBaselinesAndPostEffectiveDateDeltas() { runBlocking {
    val todayNow = System.currentTimeMillis()
    val twoDaysAgo = todayNow - 2 * dayMs
    val threeDaysAgo = todayNow - 3 * dayMs
    val (prodId, _, custId) = seedCatalogAndStock(threeDaysAgo, qtyPieces = 200, purchaseCostPaise = 1000L, sellingPricePaise = 2000L)

    // Sale A two days ago: 20 pcs @ Rs 20 = Rs 400 (40,000p), COGS 20,000p
    val saleAId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-HIST-A",
      invoiceDate = twoDaysAgo,
      dueDate = twoDaysAgo + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 20, 2000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Sale A"
    )
    // Sale B two days ago: 10 pcs @ Rs 20 = Rs 200 (20,000p), COGS 10,000p
    val saleBId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-HIST-B",
      invoiceDate = twoDaysAgo,
      dueDate = twoDaysAgo + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 2000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Sale B"
    )

    // Edit Sale A today (now) down to 12 pcs = 24,000p (delta -16,000p revenue, -8,000p COGS)
    val detailA = lifecycleRepo.getSalesInvoiceDetail(saleAId)!!
    lifecycleRepo.editSalesInvoice(
      InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = saleAId,
        expectedRevisionVersion = detailA.invoice.revisionVersion,
        customerId = custId,
        partyNameSnapshot = "Marine Drive Scoop",
        partyPhoneSnapshot = "9847000202",
        partyAddressSnapshot = "Marine Drive",
        invoiceDate = twoDaysAgo,
        dueDate = twoDaysAgo + 7 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 0L,
        paymentMethod = null,
        notes = "Reduced A",
        lines = listOf(InvoiceLifecycleRepository.EditSalesLineRequest(prodId, "Choco Cone", 12, 2000L)),
        reason = "Customer reduced A qty"
      )
    )

    // Edit Sale B today up to 15 pcs = 30,000p (+10,000p), THEN cancel Sale B today (-30,000p)
    val detailB = lifecycleRepo.getSalesInvoiceDetail(saleBId)!!
    lifecycleRepo.editSalesInvoice(
      InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = saleBId,
        expectedRevisionVersion = detailB.invoice.revisionVersion,
        customerId = custId,
        partyNameSnapshot = "Marine Drive Scoop",
        partyPhoneSnapshot = "9847000202",
        partyAddressSnapshot = "Marine Drive",
        invoiceDate = twoDaysAgo,
        dueDate = twoDaysAgo + 7 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 0L,
        paymentMethod = null,
        notes = "Upsized B",
        lines = listOf(InvoiceLifecycleRepository.EditSalesLineRequest(prodId, "Choco Cone", 15, 2000L)),
        reason = "Customer increased B qty"
      )
    )
    lifecycleRepo.cancelSalesInvoice(saleBId, "Cancelled B later same day", InvoiceCancellationPaymentMode.BLOCK_IF_PAYMENTS_EXIST)

    val dayTwoWin = DateWindow(
      "DAY2",
      "Two Days Ago",
      BusinessReportEngine.startOfLocalDayMillis(twoDaysAgo),
      BusinessReportEngine.endOfLocalDayMillis(twoDaysAgo)
    )
    val todayWin = BusinessReportEngine.computeDateWindow("TODAY", todayNow)
    val allWin = BusinessReportEngine.computeDateWindow("ALL", todayNow)

    val dayTwoRep = computeReportForWindow(dayTwoWin, todayNow)
    val todayRep = computeReportForWindow(todayWin, todayNow)
    val allRep = computeReportForWindow(allWin, todayNow)

    // Original historical day stays completely intact: 40,000 + 20,000 = 60,000p
    assertEquals(60_000L, dayTwoRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(30_000L, dayTwoRep.profitLoss.totalCogsPaise)
    assertEquals(0, dayTwoRep.profitLoss.adjustmentEventCount)

    // Today reflects all effective-date adjustments: -16,000 (edit A) + 10,000 (edit B) - 30,000 (cancel B) = -36,000p
    assertEquals(-36_000L, todayRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(-18_000L, todayRep.profitLoss.totalCogsPaise)
    assertEquals(-6_000L, todayRep.profitLoss.salesEditDeltaPaise)
    assertEquals(-30_000L, todayRep.profitLoss.salesCancelDeltaPaise)

    // Cumulative equals live active reality: 24,000p (Sale A), 12,000p COGS
    assertEquals(24_000L, allRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(12_000L, allRep.profitLoss.totalCogsPaise)
    assertEquals(12_000L, allRep.profitLoss.netProfitPaise)
  } }

  // 3. Cash vs Accrual Revenue, Advance Consumption, Payment Reversal, Pending vs Executed Refund
  @Test
  fun cashReceiptsAdvanceConsumptionPaymentReversalAndRefundPayout_separateCashFromAccrualRevenue() { runBlocking {
    val today = midDayMillis(0)
    val yesterday = midDayMillis(-1)
    val twoDaysAgo = midDayMillis(-2)
    val (prodId, _, custId) = seedCatalogAndStock(twoDaysAgo, qtyPieces = 500, purchaseCostPaise = 500L, sellingPricePaise = 1000L)

    // Yesterday: Sale Rs 2,000 (200 pcs @ 1000p), customer overpays Rs 3,000 cash -> Rs 1,000 Advance created!
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-ADV-01",
      invoiceDate = yesterday,
      dueDate = yesterday + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 200, 1000L)),
      paidAmountPaise = 300_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Overpaid yesterday"
    )

    // Today: Sale Rs 1,500 (150 pcs @ 1000p) applying Rs 1,000 advance + Rs 200 fresh cash today
    val saleTodayId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-ADV-02",
      invoiceDate = today,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 150, 1000L)),
      paidAmountPaise = 20_000L,
      paymentMethod = PaymentMethod.UPI,
      notes = "Today sale consuming advance",
      applyAvailableAdvance = true
    )

    val todayWin = BusinessReportEngine.computeDateWindow("TODAY", today)
    val beforeRefundRep = computeReportForWindow(todayWin, today)
    // Accrual revenue today = 150,000p; Cash receipts today = 20,000p ONLY (100,000p advance is NOT new cash!)
    assertEquals(150_000L, beforeRefundRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(20_000L, beforeRefundRep.cashFlow.customerCashReceiptsPaise)

    // Record return Rs 500 (50 pcs) settled as CASH_REFUND (RECORDED_PENDING_PAYOUT)
    val saleTodayItemId = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleTodayId).first().id
    returnRepo.createSalesReturn(
      salesInvoiceId = saleTodayId,
      returnDate = today,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleTodayItemId, 50, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CASH_REFUND,
      refundPaymentMethod = PaymentMethod.CASH,
      reason = "Cash refund due"
    )
    val afterPendingRep = computeReportForWindow(todayWin, today)
    assertEquals(100_000L, afterPendingRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(50_000L, afterPendingRep.cashFlow.pendingCustomerRefundsPaise)
    assertEquals(0L, afterPendingRep.cashFlow.customerRefundsPaidPaise)

    // Execute Refund Payout: cash outflow moves from pending -> paid, WITHOUT double-reducing Net Sales!
    val refundId = db.refundRecordDao().getAllSync().first().id
    refundRepo.executeRefundPayout(refundId, PaymentMethod.CASH, "PAY-01", "Paid refund cash")
    val afterExecutedRep = computeReportForWindow(todayWin, today)
    assertEquals(100_000L, afterExecutedRep.profitLoss.totalSalesRevenuePaise)
    assertEquals(0L, afterExecutedRep.cashFlow.pendingCustomerRefundsPaise)
    assertEquals(50_000L, afterExecutedRep.cashFlow.customerRefundsPaidPaise)

    // Reverse today's Rs 200 UPI cash payment: cash receipts drop to 0, accrual net sales stay 100,000p
    val upiPaymentEntryId = db.subledgerDao().getEntriesForPartySync(PartyType.CUSTOMER, custId)
      .first { !it.isReversed && it.creditPaise == 20_000L }.id
    subledgerRepo.reversePaymentTransaction(upiPaymentEntryId, "UPI reversed")
    val afterReversalRep = computeReportForWindow(todayWin, today)
    assertEquals(0L, afterReversalRep.cashFlow.customerCashReceiptsPaise)
    assertEquals(100_000L, afterReversalRep.profitLoss.totalSalesRevenuePaise)
  } }

  // 4. Mixed-condition return (RESELLABLE vs MELTED)
  @Test
  fun mixedConditionReturn_saleableRestoresCogsWhileMeltedStaysInCogs() { runBlocking {
    val today = midDayMillis(0)
    val yesterday = midDayMillis(-1)
    val (prodId, _, custId) = seedCatalogAndStock(yesterday, qtyPieces = 50, purchaseCostPaise = 1000L, sellingPricePaise = 2000L)

    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-MIX-RET",
      invoiceDate = today,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 2000L)),
      paidAmountPaise = 20_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Mixed condition test"
    )
    val itemId = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).first().id
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = today,
      requestedLines = listOf(
        ReturnRepository.RequestedSalesReturnLine(itemId, 3, ReturnCondition.RESELLABLE),
        ReturnRepository.RequestedSalesReturnLine(itemId, 2, ReturnCondition.MELTED)
      ),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "3 good, 2 melted"
    )

    val rep = computeReportForWindow(BusinessReportEngine.computeDateWindow("ALL", today), today)
    assertEquals(10_000L, rep.profitLoss.totalSalesRevenuePaise)
    // Original COGS 10,000p - 3,000p restored (melted 2,000p remains in COGS) = 7,000p
    assertEquals(7_000L, rep.profitLoss.totalCogsPaise)
    assertEquals(3_000L, rep.profitLoss.grossProfitPaise)
    val batch = db.productBatchDao().getAllBatchesSync().first { it.productId == prodId }
    assertEquals(43, batch.currentQuantityPieces)
    assertEquals(43_000L, batch.remainingTotalCostPaise)
  } }

  // 5. Capitalized vs Non-Inventory Charges, Option B Zero-Value Reclassification, Edit Adjustment, No Expense Duplication
  @Test
  fun capitalizedVsNonInventoryPurchaseChargesAndZeroValueReclassification_avoidDoubleCountingExpenses() { runBlocking {
    val today = System.currentTimeMillis()
    val (prodId, supId, _) = seedCatalogAndStock(today - 3 * dayMs, qtyPieces = 10, purchaseCostPaise = 10_000L)

    // Bill 1: Rs 1,000 base + Rs 50 capitalized freight + Rs 30 non-inventory charge = Rs 1,080
    val bill1Id = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-CH-1",
      invoiceDate = today,
      dueDate = today + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-CH-1",
          expiryDate = today + 90 * dayMs,
          quantityPieces = 10,
          costPerPiecePaise = 10_000L,
          lineTotalPaise = 100_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Split charges",
      additionalChargesPaise = 8_000L,
      capitalizedAcquisitionChargesPaise = 5_000L,
      nonInventoryChargesPaise = 3_000L
    )

    // Bill 2 (Option B zero-value stock): 10 pcs @ Rs 0, requested capitalized freight Rs 40 -> reclassified to non-inventory!
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-FREE-OPTB",
      invoiceDate = today,
      dueDate = today + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-FREE-1",
          expiryDate = today + 90 * dayMs,
          quantityPieces = 10,
          costPerPiecePaise = 0L,
          lineTotalPaise = 0L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Free stock with freight",
      additionalChargesPaise = 4_000L,
      capitalizedAcquisitionChargesPaise = 4_000L,
      nonInventoryChargesPaise = 0L
    )

    // Separate Operating Expense Rs 20 (must not overlap with supplier charges!)
    expenseRepo.recordExpense(
      category = ExpenseCategory.ICE_SALT_PACKAGING,
      amountPaise = 2_000L,
      expenseDate = today,
      paymentMethod = PaymentMethod.CASH,
      notes = "Dry ice"
    )

    // Assert NO ExpenseEntity was fabricated for supplier non-inventory charges
    assertEquals(1, db.expenseDao().getAllIncludingDeletedSync().count { it.deletedAt == null })

    val repBeforeEdit = computeReportForWindow(BusinessReportEngine.computeDateWindow("TODAY", today), today)
    assertEquals(5_000L, repBeforeEdit.purchaseSummary.capitalizedChargesPaise)
    assertEquals(7_000L, repBeforeEdit.purchaseSummary.nonInventoryChargesPaise) // 3,000 + 4,000 reclassified
    assertEquals(1, repBeforeEdit.purchaseSummary.zeroValueFreightReclassifiedCount)
    assertEquals(2_000L, repBeforeEdit.profitLoss.totalOperatingExpensesPaise)
    assertEquals(7_000L, repBeforeEdit.profitLoss.nonInventoryPurchaseChargesPaise)
    assertEquals(9_000L, repBeforeEdit.profitLoss.totalAllExpensesPaise)
    assertEquals(-9_000L, repBeforeEdit.profitLoss.netProfitPaise)

    // Edit Bill 1 non-inventory charge from 3,000p -> 5,000p (+2,000p delta)
    val bill1Detail = lifecycleRepo.getPurchaseInvoiceDetail(bill1Id)!!
    lifecycleRepo.editPurchaseInvoice(
      InvoiceLifecycleRepository.EditPurchaseInvoiceRequest(
        invoiceId = bill1Id,
        expectedRevisionVersion = bill1Detail.invoice.revisionVersion,
        supplierId = supId,
        partyNameSnapshot = "Polar Dairy",
        partyPhoneSnapshot = "9847000101",
        partyAddressSnapshot = "Ernakulam",
        invoiceDate = today,
        dueDate = today + 15 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 10_000L,
        capitalizedAcquisitionChargesPaise = 5_000L,
        nonInventoryChargesPaise = 5_000L,
        paymentMethod = null,
        notes = "Updated freight",
        lines = listOf(
          InvoiceLifecycleRepository.EditPurchaseLineRequest(
            productId = prodId,
            batchNumber = "B-CH-1",
            expiryDate = today + 90 * dayMs,
            quantityPieces = 10,
            costPerPiecePaise = 10_000L
          )
        ),
        reason = "Extra unloading charge"
      )
    )
    val repAfterEdit = computeReportForWindow(BusinessReportEngine.computeDateWindow("TODAY", today), today)
    assertEquals(9_000L, repAfterEdit.profitLoss.nonInventoryPurchaseChargesPaise)
    assertEquals(11_000L, repAfterEdit.profitLoss.totalAllExpensesPaise)
    assertEquals(-11_000L, repAfterEdit.profitLoss.netProfitPaise)
  } }

  // 6. Inventory Sellable vs Expired vs Exact remainingTotalCostPaise Valuation
  @Test
  fun inventoryValuationAndFefoExports_reconcileSellableExpiredAndExactRemainingTotalCost() { runBlocking {
    val today = midDayMillis(0)
    val prodId = productRepo.saveProductWithUnit(
      product = Product(
        name = "Exact Cost Tub",
        sku = "ECT-1",
        category = "Tubs",
        defaultPurchasePricePaise = 100L,
        defaultSellingPricePaise = 200L,
        minStockLevelPieces = 1
      ),
      piecesPerBox = 10,
      boxesPerCarton = 4
    )
    // Sellable batch with odd remainder total cost 301p (vs 3 * 100 = 300p!)
    db.productBatchDao().insert(
      ProductBatchEntity(
        productId = prodId,
        batchNumber = "B-SELLABLE-ODD",
        purchaseDate = today - 2 * dayMs,
        expiryDate = today + 30 * dayMs,
        initialQuantityPieces = 10,
        currentQuantityPieces = 3,
        purchaseCostPerPiecePaise = 100L,
        isActive = true,
        initialTotalPurchaseCostPaise = 1001L,
        remainingTotalCostPaise = 301L,
        costProvenance = CostProvenance.EXACT_V6
      )
    )
    // Expired batch (5 pcs @ 200p = 1000p)
    db.productBatchDao().insert(
      ProductBatchEntity(
        productId = prodId,
        batchNumber = "B-EXPIRED",
        purchaseDate = today - 40 * dayMs,
        expiryDate = today - dayMs,
        initialQuantityPieces = 5,
        currentQuantityPieces = 5,
        purchaseCostPerPiecePaise = 200L,
        isActive = true,
        initialTotalPurchaseCostPaise = 1000L,
        remainingTotalCostPaise = 1000L,
        costProvenance = CostProvenance.EXACT_V6
      )
    )
    // Zero-stock depleted batch (0 pcs, must NOT inflate valuation!)
    db.productBatchDao().insert(
      ProductBatchEntity(
        productId = prodId,
        batchNumber = "B-DEPLETED",
        purchaseDate = today - 10 * dayMs,
        expiryDate = today + 20 * dayMs,
        initialQuantityPieces = 10,
        currentQuantityPieces = 0,
        purchaseCostPerPiecePaise = 100L,
        isActive = true,
        initialTotalPurchaseCostPaise = 1000L,
        remainingTotalCostPaise = 0L,
        costProvenance = CostProvenance.EXACT_V6
      )
    )

    val allBatches = db.productBatchDao().getAllBatchesSync().map { it.toDomain() }
    val stocked = allBatches.filter { it.isActive && it.currentQuantityPieces > 0 }
    val valSummary = FefoInventoryEngine.calculateInventoryValuation(stocked, today)
    assertEquals(301L, valSummary.sellableValuePaise)
    assertEquals(1000L, valSummary.expiredValuePaise)
    assertEquals(1301L, valSummary.totalValuePaise)

    val prods = db.productDao().getAllIncludingArchivedSync().map { it.toDomain() }
    val invCsv = ExportDocumentService.generateInventoryCsv(prods, stocked)
    assertTrue("Inventory CSV must report exact 3.01 valuation", invCsv.contains("3.01"))
    assertTrue("Inventory CSV must report exact 13.01 total valuation", invCsv.contains("13.01"))
    assertFalse("Depleted zero-stock batch must not appear in stocked FEFO CSV", invCsv.contains("B-DEPLETED"))

    val exportDir = File(context.cacheDir, "p2e_inv_exports").apply { mkdirs() }
    val xlsx = ExportDocumentService.generateInventoryXlsx(context, prods, stocked, overrideDir = exportDir)
    val pdf = ExportDocumentService.generateInventoryPdf(context, prods, stocked, overrideDir = exportDir)
    assertTrue(ExportDocumentService.validateExportedFile(xlsx, ExportFormat.XLSX))
    assertTrue(ExportDocumentService.validateExportedFile(pdf, ExportFormat.PDF))
    ZipFile(xlsx).use { zip ->
      val sheet1 = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
      assertTrue(sheet1.contains("<v>3.01</v>"))
      assertTrue(sheet1.contains("<v>13.01</v>"))
    }
    exportDir.deleteRecursively()
  } }

  // 7. Customer & Supplier Statements + Archived Parties Retention
  @Test
  fun customerAndSupplierStatements_reconcileOpeningMovementsClosingAndRetainArchivedParties() { runBlocking {
    val today = midDayMillis(0)
    val tenDaysAgo = midDayMillis(-10)
    val twentyDaysAgo = midDayMillis(-20)
    val prodId = productRepo.saveProductWithUnit(
      Product(name = "Kulfi Stick", sku = "KS-STMT", category = "Sticks", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 5),
      piecesPerBox = 10,
      boxesPerCarton = 4
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Old Supplier", contactPerson = "Raj", phoneNumber = "9847000333", address = "Calicut", openingBalancePaise = 20_000L, openingBalanceDate = twentyDaysAgo)
    )
    val custId = customerRepo.saveCustomer(
      Customer(shopName = "Old Corner Mart", ownerName = "Kiran", phoneNumber = "9847000444", address = "Kollam", openingBalancePaise = 10_000L, openingBalanceDate = twentyDaysAgo)
    )

    // Pre-window activity (10 days ago)
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-STMT-1",
      invoiceDate = tenDaysAgo,
      dueDate = tenDaysAgo + 15 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-STMT-1", expiryDate = today + 90 * dayMs, quantityPieces = 50, costPerPiecePaise = 1000L, lineTotalPaise = 50_000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = ""
    )

    // In-window (today): Sale 25,000p, cash payment 15,000p, sale return 5,000p
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-STMT-1",
      invoiceDate = today,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 12, 2000L)), // 24,000p + 1,000p delivery = 25,000p
      additionalChargesPaise = 1_000L,
      paidAmountPaise = 15_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "In window sale"
    )
    val saleItemId = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).first().id
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = today,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItemId, 2, ReturnCondition.RESELLABLE)), // 4,000p
      settlementType = ReturnSettlementType.CASH_REFUND,
      refundPaymentMethod = PaymentMethod.CASH,
      reason = "2 pcs returned"
    )
    // Pay supplier Rs 250 today
    purchaseRepo.recordSupplierPayment(supId, 25_000L, today, PaymentMethod.UPI, "Part supplier payment")

    // Archive both customer and supplier even though they have open balances!
    customerRepo.softDelete(custId)
    supplierRepo.softDelete(supId)

    val startToday = BusinessReportEngine.startOfLocalDayMillis(today)
    val endToday = BusinessReportEngine.endOfLocalDayMillis(today)
    val entries = db.subledgerDao().getAllEntriesSync().map { it.toDomain() }
    val cust = db.customerDao().getCustomerSync(custId)!!.toDomain()
    val sup = db.supplierDao().getSupplierSync(supId)!!.toDomain()

    val custStmt = BusinessReportEngine.buildAccountStatement(
      partyId = custId,
      partyName = "${cust.shopName} (Archived)",
      partyType = PartyType.CUSTOMER,
      contactDetails = cust.phoneNumber,
      entries = entries,
      startDate = startToday,
      endDate = endToday,
      periodLabel = "Today"
    )
    // Customer: Opening = 10,000p; Today = +25,000 debit - 15,000 credit - 4,000 credit = 16,000p closing!
    assertEquals(10_000L, custStmt.openingBalancePaise)
    assertEquals(custStmt.openingBalancePaise + custStmt.totalDebitsPaise - custStmt.totalCreditsPaise, custStmt.closingBalancePaise)
    assertEquals(16_000L, custStmt.closingBalancePaise)

    val supStmt = BusinessReportEngine.buildAccountStatement(
      partyId = supId,
      partyName = "${sup.name} (Archived)",
      partyType = PartyType.SUPPLIER,
      contactDetails = sup.phoneNumber,
      entries = entries,
      startDate = startToday,
      endDate = endToday,
      periodLabel = "Today"
    )
    // Supplier: Opening before today = 20,000 + 50,000 = 70,000p; Today = -25,000 debit -> 45,000p closing!
    assertEquals(70_000L, supStmt.openingBalancePaise)
    assertEquals(supStmt.openingBalancePaise + supStmt.totalCreditsPaise - supStmt.totalDebitsPaise, supStmt.closingBalancePaise)
    assertEquals(45_000L, supStmt.closingBalancePaise)

    val custCsv = ExportDocumentService.generateCustomerStatementCsv(
      customer = cust,
      entries = entries,
      startDate = startToday,
      endDate = endToday,
      periodLabel = "Today",
      refundRecords = db.refundRecordDao().getAllSync().map { it.toDomain() }
    )
    assertTrue(custCsv.contains("Old Corner Mart (Archived)"))
    assertTrue(custCsv.contains("Pending Refund Liability"))

    val supCsv = ExportDocumentService.generateSupplierStatementCsv(
      supplier = sup,
      entries = entries,
      startDate = startToday,
      endDate = endToday,
      periodLabel = "Today"
    )
    assertTrue(supCsv.contains("Old Supplier (Archived)"))
    Triple(today, custId, supId)
  }.let { (today, custId, supId) ->
    // Verify ReportsViewModel keeps both archived parties outside runBlocking
    val vm = makeReportsVm { today }
    val vmState = awaitState(vm.uiState) { it.customers.isNotEmpty() && it.suppliers.isNotEmpty() }
    assertTrue(vmState.customers.any { it.id == custId && !it.isActive })
    assertTrue(vmState.suppliers.any { it.id == supId && !it.isActive })
  } }

  // 8. Midnight / Timezone Boundary & Same-Day Due Date Not Overdue
  @Test
  fun midnightBoundaryAndSameDayDueDate_neverMisclassifyWindowOrOverdue() {
    val cal1 = Calendar.getInstance().apply {
      set(2026, Calendar.MAY, 10, 23, 59, 59)
      set(Calendar.MILLISECOND, 999)
    }
    val endMay10 = cal1.timeInMillis

    val cal2 = Calendar.getInstance().apply {
      set(2026, Calendar.MAY, 11, 0, 0, 0)
      set(Calendar.MILLISECOND, 0)
    }
    val startMay11 = cal2.timeInMillis

    val may10Window = BusinessReportEngine.computeDateWindow("TODAY", endMay10)
    val may11Window = BusinessReportEngine.computeDateWindow("TODAY", startMay11)

    assertTrue(BusinessReportEngine.isInWindow(endMay10, may10Window.startMillis, may10Window.endMillis))
    assertFalse(BusinessReportEngine.isInWindow(startMay11, may10Window.startMillis, may10Window.endMillis))
    assertTrue(BusinessReportEngine.isInWindow(startMay11, may11Window.startMillis, may11Window.endMillis))
    assertFalse(BusinessReportEngine.isInWindow(endMay10, may11Window.startMillis, may11Window.endMillis))

    // Due today -> NEVER overdue
    assertFalse(PaymentAllocationEngine.isInvoiceOverdueAsOf(dueDateMillis = endMay10, asOfDateMillis = endMay10))
    assertFalse(PaymentAllocationEngine.isInvoiceOverdueAsOf(dueDateMillis = startMay11, asOfDateMillis = endMay10 + 1L))
    // Due yesterday (< start of May 11) -> overdue as of May 11
    assertTrue(PaymentAllocationEngine.isInvoiceOverdueAsOf(dueDateMillis = endMay10, asOfDateMillis = startMay11))
  }

  // 9. Legacy V5 Provenance Disclosures Without Fabricating Missing Data
  @Test
  fun legacyV5ProvenanceLimitations_disclosedHonestlyWithoutFabricatingMissingData() { runBlocking {
    val today = midDayMillis(0)
    val prodId = productRepo.saveProductWithUnit(
      Product(name = "Legacy Cone", sku = "LC-5", category = "Cones", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 1500L, minStockLevelPieces = 1),
      piecesPerBox = 20,
      boxesPerCarton = 5
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Legacy Sup", contactPerson = "Ali", phoneNumber = "9847000777", address = "Kochi")
    )
    val custId = customerRepo.saveCustomer(
      Customer(shopName = "Legacy Shop", ownerName = "Babu", phoneNumber = "9847000888", address = "Aluva")
    )

    // Insert legacy unclassified purchase bill, legacy piece-cost batch, legacy unavailable pack-size sales line, and pre-edit baseline
    val purId = db.purchaseInvoiceDao().insert(
      PurchaseInvoiceEntity(
        invoiceNumber = "PUR-LEG-5",
        supplierId = supId,
        invoiceDate = today,
        dueDate = today + 15 * dayMs,
        totalAmountPaise = 10_500L,
        additionalChargesPaise = 500L,
        chargeClassificationProvenance = ChargeClassificationProvenance.LEGACY_UNCLASSIFIED
      )
    )
    val batchId = db.productBatchDao().insert(
      ProductBatchEntity(
        productId = prodId,
        batchNumber = "B-LEG-5",
        purchaseInvoiceId = purId,
        purchaseDate = today,
        expiryDate = today + 60 * dayMs,
        initialQuantityPieces = 10,
        currentQuantityPieces = 5,
        purchaseCostPerPiecePaise = 1000L,
        costProvenance = CostProvenance.LEGACY_V5_PIECE_COST
      )
    )
    val saleId = db.salesInvoiceDao().insert(
      SalesInvoiceEntity(
        invoiceNumber = "INV-LEG-5",
        customerId = custId,
        invoiceDate = today,
        dueDate = today + 7 * dayMs,
        totalAmountPaise = 7_500L
      )
    )
    db.salesInvoiceItemDao().insertAll(
      listOf(
        SalesInvoiceItemEntity(
          salesInvoiceId = saleId,
          productId = prodId,
          batchId = batchId,
          quantityPieces = 5,
          unitPricePaise = 1500L,
          lineTotalPaise = 7_500L,
          packSizeProvenance = PackSizeProvenance.UNAVAILABLE_LEGACY
        )
      )
    )
    db.financialInvoiceBaselineDao().insert(
      FinancialInvoiceBaselineEntity(
        invoiceType = "SALES",
        invoiceId = saleId,
        invoiceNumberSnapshot = "INV-LEG-5",
        partyType = PartyType.CUSTOMER,
        partyId = custId,
        partyNameSnapshot = "Legacy Shop",
        originalInvoiceDate = today,
        originalSubtotalPaise = 7_500L,
        originalDiscountAmountPaise = 0L,
        originalAdditionalChargesPaise = 0L,
        originalTotalAmountPaise = 7_500L,
        originalCogsOrLandedCostPaise = 5_000L,
        provenance = "LEGACY_V5_PRE_EDIT_UNAVAILABLE"
      )
    )

    val rep = computeReportForWindow(BusinessReportEngine.computeDateWindow("ALL", today), today)
    assertTrue(rep.legacyLimitations.hasAnyLimitations)
    assertEquals(1, rep.legacyLimitations.legacyV5PreEditUnavailableCount)
    assertEquals(1, rep.legacyLimitations.legacyUnclassifiedPurchaseChargesCount)
    assertEquals(1, rep.legacyLimitations.legacyV5PieceCostBatchCount)
    assertEquals(1, rep.legacyLimitations.unavailableLegacyPackLineCount)
    assertEquals(4, rep.legacyLimitations.toDisclosureMessages().size)

    val csv = ExportDocumentService.generateProfitLossCsv(rep.profitLoss, "All Time", rep)
    assertTrue(csv.contains("LEGACY DATA LIMITATIONS DISCLOSURE"))
    assertTrue(csv.contains("LEGACY V5") || csv.contains("V5"))
    val invCsv = ExportDocumentService.generateInventoryCsv(
      products = db.productDao().getAllIncludingArchivedSync().map { it.toDomain() },
      batches = db.productBatchDao().getAllBatchesSync().map { it.toDomain() },
      legacyLimitations = rep.legacyLimitations
    )
    assertTrue(invCsv.contains("Legacy V5 Piece Cost"))
  } }

  // 10. CSV Escaping / Formula Neutralization, XLSX Negative Format & Multi-Page A4 PDF (> 50 rows)
  @Test
  fun csvEscapingXlsxFormattingAndMultiPagePdfOver50Rows_passAllStructuralChecks() {
    val now = midDayMillis(0)
    val dangerousName = "=SUM(A1), \"Ice\" Depot\nNorth"
    val invoices = (1..65).map { idx ->
      SalesInvoice(
        id = idx.toLong(),
        invoiceNumber = "INV-PAGE-$idx",
        customerId = 1L,
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        totalAmountPaise = 10_000L * idx,
        paidAmountPaise = 5_000L * idx,
        paymentStatus = PaymentStatus.PARTIALLY_PAID,
        paymentMethod = PaymentMethod.CASH,
        notes = "Page check $idx"
      )
    }
    val salesCsv = ExportDocumentService.generateSalesReportCsv(
      salesInvoices = invoices.take(1),
      customers = mapOf(1L to dangerousName),
      productSales = emptyList(),
      shopSales = emptyList(),
      dateFilter = "Today"
    )
    assertTrue("Formula prefix must be neutralized with leading apostrophe", salesCsv.contains("'=SUM(A1)"))
    assertTrue("Quotes inside CSV cell must be doubled", salesCsv.contains("\"\"Ice\"\""))

    val plNeg = ProfitLossSummary(
      totalSalesRevenuePaise = -100_000L,
      totalCogsPaise = -50_000L,
      grossProfitPaise = -50_000L,
      totalOperatingExpensesPaise = 0L,
      netProfitPaise = -50_000L,
      invoiceCount = 0,
      totalPiecesSold = -100,
      usesAuthoritativeBaselineModel = true
    )
    val negCsv = ExportDocumentService.generateProfitLossCsv(plNeg, "Today")
    // Negative numbers must NOT be mangled by formula-prefix escaping!
    assertTrue(negCsv.contains("\"-1,000.00\""))

    val exportDir = File(context.cacheDir, "p2e_pdf_multi").apply { mkdirs() }
    val multiPagePdf = ExportDocumentService.generateSalesReportPdf(
      context = context,
      salesInvoices = invoices,
      customers = mapOf(1L to "Safe Shop"),
      productSales = emptyList(),
      dateFilter = "Today",
      overrideDir = exportDir
    )
    assertTrue(ExportDocumentService.validateExportedFile(multiPagePdf, ExportFormat.PDF))
    val pdfBytes = multiPagePdf.readText(Charsets.ISO_8859_1)
    assertTrue("Multi-page PDF with 65 rows must contain > 1 /Page object", Regex("/Type\\s*/Page\\b").findAll(pdfBytes).count() >= 2)
    exportDir.deleteRecursively()
  }

  // 11. Historical Sales & Purchase Invoice Summaries (Grouped FEFO + Units + Lifecycle + Legacy Warnings)
  @Test
  fun historicalSalesAndPurchaseInvoiceSummaries_groupFefoLinesAndPreserveUnitsAndLifecycle() { runBlocking {
    val today = midDayMillis(0)
    val yesterday = midDayMillis(-1)
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Butterscotch Tub",
        sku = "BT-GRP",
        category = "Tubs",
        defaultPurchasePricePaise = 1000L,
        defaultPurchasePricePerBoxPaise = 19_000L,
        defaultSellingPricePaise = 1500L,
        defaultSellingPricePerBoxPaise = 28_000L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = 20,
      boxesPerCarton = 5
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Creamery Unit", contactPerson = "Saji", phoneNumber = "9847000555", address = "Kottayam")
    )
    val custId = customerRepo.saveCustomer(
      Customer(shopName = "Highway Dairy", ownerName = "Jijo", phoneNumber = "9847000666", address = "Alappuzha")
    )

    // Two batches of 25 pcs each -> selling 2 Boxes (40 pcs) splits across BOTH batches under one lineGroupId!
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-GRP-01",
      invoiceDate = yesterday,
      dueDate = yesterday + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-EXP-1",
          expiryDate = today + 20 * dayMs,
          quantityPieces = 25,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 25_000L,
          unitType = UnitType.CARTON,
          unitQuantity = 1,
          unitRatePaise = 25_000L,
          piecesPerBoxSnapshot = 20,
          boxesPerCartonSnapshot = 5,
          packSizeProvenance = PackSizeProvenance.EXACT_V6
        ),
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-EXP-2",
          expiryDate = today + 40 * dayMs,
          quantityPieces = 25,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 25_000L,
          unitType = UnitType.PIECE,
          unitQuantity = 25,
          unitRatePaise = 1000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Split stock",
      additionalChargesPaise = 1_500L,
      capitalizedAcquisitionChargesPaise = 1_000L,
      nonInventoryChargesPaise = 500L
    )

    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-GRP-01",
      invoiceDate = today,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(
        SalesRepository.RequestedSaleLine(
          productId = prodId,
          quantityPieces = 40,
          unitPricePaise = 1400L,
          unitType = UnitType.BOX,
          unitQuantity = 2,
          unitRatePaise = 28_000L,
          itemDiscountPaise = 1_000L,
          isLogicalUnitRateExplicit = true,
          pricingSourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Grouped FEFO sale"
    )

    val saleDetail = lifecycleRepo.getSalesInvoiceDetail(saleId)!!
    assertEquals("FEFO should split 40 pcs across 2 batches", 2, saleDetail.items.size)
    assertEquals(1, saleDetail.items.map { it.lineGroupId }.distinct().size)

    val salesVm = trackVm(SalesViewModel(salesRepo, customerRepo, productRepo, inventoryRepo, subledgerRepo, lifecycleRepo, returnRepo))
    val purchaseVm = trackVm(PurchaseViewModel(purchaseRepo, supplierRepo, productRepo, subledgerRepo, lifecycleRepo, returnRepo))

    val saleSummary = salesVm.formatSalesInvoiceSummary(saleDetail)
    assertTrue("Grouped logical unit qty should appear as 2 Box (40 pcs)", saleSummary.contains("2 Box (40 pcs)"))
    assertTrue("Original Box rate ₹280.00/Box must appear", saleSummary.contains("280.00/Box"))
    assertTrue("FEFO batch split count must appear", saleSummary.contains("2 FEFO batches"))

    val purDetail = lifecycleRepo.getPurchaseInvoiceDetail(purId)!!
    val purSummary = purchaseVm.formatPurchaseInvoiceSummary(purDetail)
    assertTrue("Capitalized Freight/Handling must appear", purSummary.contains("Capitalized Freight/Handling"))
    assertTrue("Non-Inventory Supplier Charges must appear", purSummary.contains("Non-Inventory Supplier Charges"))
    assertTrue("Carton historical unit must appear", purSummary.contains("1 Ctn"))

    // Cancel sale and verify summary reflects CANCELLED banner
    lifecycleRepo.cancelSalesInvoice(saleId, "Customer cancelled order", InvoiceCancellationPaymentMode.BLOCK_IF_PAYMENTS_EXIST)
    val cancelledSaleSummary = salesVm.formatSalesInvoiceSummary(lifecycleRepo.getSalesInvoiceDetail(saleId)!!)
    assertTrue(cancelledSaleSummary.contains("*** CANCELLED INVOICE ***"))
  } }

  // 12. Room Close/Reopen + Backup/Restore Round-Trip Preserves Exact Phase 2E Totals
  @Test
  fun roomReopenAndBackupRestoreRoundTrip_preserveExactReportAndStatementTotals() { runBlocking {
    val dbName = "icetrack_phase2e_roundtrip.db"
    context.deleteDatabase(dbName)
    val diskDb1 = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbName)
      .allowMainThreadQueries()
      .build()
    val today = midDayMillis(0)
    val yesterday = midDayMillis(-1)

    val pRepo = ProductRepository(diskDb1)
    val sRepo = SupplierRepository(diskDb1)
    val cRepo = CustomerRepository(diskDb1)
    val purRepo = PurchaseRepository(diskDb1)
    val slRepo = SalesRepository(diskDb1)
    val retRepo = ReturnRepository(diskDb1)
    val refRepo = RefundRepository(diskDb1)

    val prodId = pRepo.saveProductWithUnit(
      Product(name = "Vanilla Cup", sku = "VC-RT", category = "Cups", defaultPurchasePricePaise = 500L, defaultSellingPricePaise = 1000L, minStockLevelPieces = 5),
      piecesPerBox = 24,
      boxesPerCarton = 4
    )
    val supId = sRepo.saveSupplier(Supplier(name = "RT Dairy", contactPerson = "X", phoneNumber = "9847000901", address = "City"))
    val custId = cRepo.saveCustomer(Customer(shopName = "RT Shop", ownerName = "Y", phoneNumber = "9847000902", address = "Town", openingBalancePaise = 2_000L, openingBalanceDate = yesterday))

    purRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-RT-1",
      invoiceDate = yesterday,
      dueDate = today + 15 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-RT-1", expiryDate = today + 90 * dayMs, quantityPieces = 100, costPerPiecePaise = 500L, lineTotalPaise = 50_000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "",
      additionalChargesPaise = 1_500L,
      capitalizedAcquisitionChargesPaise = 1_000L,
      nonInventoryChargesPaise = 500L
    )
    val saleId = slRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-RT-1",
      invoiceDate = yesterday,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 40, 1000L)),
      paidAmountPaise = 40_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )
    val saleItemId = diskDb1.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).first().id
    retRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = today,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItemId, 10, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CASH_REFUND,
      refundPaymentMethod = PaymentMethod.CASH,
      reason = "Round trip return"
    )
    val refundId = diskDb1.refundRecordDao().getAllSync().first().id
    refRepo.executeRefundPayout(refundId, PaymentMethod.CASH, "RT-PAY", "Executed before backup")

    val allWin = BusinessReportEngine.computeDateWindow("ALL", today)
    val beforeRep = BusinessReportEngine.calculateAuthoritativePeriodReport(
      baselines = diskDb1.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() },
      adjustmentEvents = diskDb1.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
      salesInvoices = diskDb1.salesInvoiceDao().getAllSync().map { it.toDomain() },
      salesItems = diskDb1.salesInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
      purchaseInvoices = diskDb1.purchaseInvoiceDao().getAllSync().map { it.toDomain() },
      purchaseItems = diskDb1.purchaseInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
      expenses = diskDb1.expenseDao().getAllIncludingDeletedSync().filter { it.deletedAt == null }.map { it.toDomain() },
      salesReturns = diskDb1.salesReturnDao().getAllSync().map { it.toDomain() },
      salesReturnItems = diskDb1.salesReturnDao().getAllItemsSync().map { it.toDomain() },
      purchaseReturns = diskDb1.purchaseReturnDao().getAllSync().map { it.toDomain() },
      subledgerEntries = diskDb1.subledgerDao().getAllEntriesSync().map { it.toDomain() },
      refundRecords = diskDb1.refundRecordDao().getAllSync().map { it.toDomain() },
      batches = diskDb1.productBatchDao().getAllBatchesSync().map { it.toDomain() },
      dateWindow = allWin,
      nowMillis = today
    )
    val beforeStmt = BusinessReportEngine.buildAccountStatement(
      partyId = custId,
      partyName = "RT Shop",
      partyType = PartyType.CUSTOMER,
      contactDetails = "9847000902",
      entries = diskDb1.subledgerDao().getAllEntriesSync().map { it.toDomain() },
      periodLabel = "All Time"
    )
    val backupJson = BackupRestoreService.exportDatabaseFromDatabase(diskDb1)
    diskDb1.close()

    // Reopen closed file-backed Room DB -> verify exact match
    val diskDb2 = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbName)
      .allowMainThreadQueries()
      .build()
    try {
      val reopenedRep = BusinessReportEngine.calculateAuthoritativePeriodReport(
        baselines = diskDb2.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() },
        adjustmentEvents = diskDb2.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
        salesInvoices = diskDb2.salesInvoiceDao().getAllSync().map { it.toDomain() },
        salesItems = diskDb2.salesInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
        purchaseInvoices = diskDb2.purchaseInvoiceDao().getAllSync().map { it.toDomain() },
        purchaseItems = diskDb2.purchaseInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
        expenses = diskDb2.expenseDao().getAllIncludingDeletedSync().filter { it.deletedAt == null }.map { it.toDomain() },
        salesReturns = diskDb2.salesReturnDao().getAllSync().map { it.toDomain() },
        salesReturnItems = diskDb2.salesReturnDao().getAllItemsSync().map { it.toDomain() },
        purchaseReturns = diskDb2.purchaseReturnDao().getAllSync().map { it.toDomain() },
        subledgerEntries = diskDb2.subledgerDao().getAllEntriesSync().map { it.toDomain() },
        refundRecords = diskDb2.refundRecordDao().getAllSync().map { it.toDomain() },
        batches = diskDb2.productBatchDao().getAllBatchesSync().map { it.toDomain() },
        dateWindow = allWin,
        nowMillis = today
      )
      assertEquals(beforeRep.profitLoss, reopenedRep.profitLoss)
      assertEquals(beforeRep.cashFlow, reopenedRep.cashFlow)
      assertEquals(beforeRep.purchaseSummary, reopenedRep.purchaseSummary)
    } finally {
      diskDb2.close()
      context.deleteDatabase(dbName)
    }

    // Restore backup JSON into fresh in-memory DB -> verify exact match
    val restoredDb = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java).allowMainThreadQueries().build()
    try {
      assertTrue(BackupRestoreService.restoreDatabaseFromJson(restoredDb, backupJson, "Phase 2E parity test").isValid)
      val restoredRep = BusinessReportEngine.calculateAuthoritativePeriodReport(
        baselines = restoredDb.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() },
        adjustmentEvents = restoredDb.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
        salesInvoices = restoredDb.salesInvoiceDao().getAllSync().map { it.toDomain() },
        salesItems = restoredDb.salesInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
        purchaseInvoices = restoredDb.purchaseInvoiceDao().getAllSync().map { it.toDomain() },
        purchaseItems = restoredDb.purchaseInvoiceItemDao().getAllItemsSync().map { it.toDomain() },
        expenses = restoredDb.expenseDao().getAllIncludingDeletedSync().filter { it.deletedAt == null }.map { it.toDomain() },
        salesReturns = restoredDb.salesReturnDao().getAllSync().map { it.toDomain() },
        salesReturnItems = restoredDb.salesReturnDao().getAllItemsSync().map { it.toDomain() },
        purchaseReturns = restoredDb.purchaseReturnDao().getAllSync().map { it.toDomain() },
        subledgerEntries = restoredDb.subledgerDao().getAllEntriesSync().map { it.toDomain() },
        refundRecords = restoredDb.refundRecordDao().getAllSync().map { it.toDomain() },
        batches = restoredDb.productBatchDao().getAllBatchesSync().map { it.toDomain() },
        dateWindow = allWin,
        nowMillis = today
      )
      assertEquals(beforeRep.profitLoss, restoredRep.profitLoss)
      assertEquals(beforeRep.cashFlow, restoredRep.cashFlow)
      assertEquals(beforeRep.purchaseSummary, restoredRep.purchaseSummary)
      val restoredStmt = BusinessReportEngine.buildAccountStatement(
        partyId = custId,
        partyName = "RT Shop",
        partyType = PartyType.CUSTOMER,
        contactDetails = "9847000902",
        entries = restoredDb.subledgerDao().getAllEntriesSync().map { it.toDomain() },
        periodLabel = "All Time"
      )
      assertEquals(beforeStmt, restoredStmt)
      assertEquals(2_000L, restoredStmt.closingBalancePaise)
    } finally {
      restoredDb.close()
    }
  } }

  // 13. Compose UI Verification: Negative Revenue, Cash Flow Card, Legacy Warning & Archived Party Export
  @Test
  fun reportsAnalyticsScreen_uiRendersNegativeAdjustmentsCashFlowLegacyWarningAndArchivedExport() {
    val today = midDayMillis(0)
    val yesterday = midDayMillis(-1)
    val twoDaysAgo = midDayMillis(-2)

    var archivedCustId = 0L
    runBlocking {
      val (prodId, supId, custId) = seedCatalogAndStock(twoDaysAgo, qtyPieces = 1000, purchaseCostPaise = 500L, sellingPricePaise = 1000L)
      archivedCustId = custId

      // Yesterday Rs 5,000 sale (partly unpaid so archived customer retains balance)
      val saleId = salesRepo.createSalesInvoice(
        customerId = custId,
        invoiceNumber = "INV-UI-2E-01",
        invoiceDate = yesterday,
        dueDate = yesterday + 7 * dayMs,
        requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 500, 1000L)),
        paidAmountPaise = 300_000L,
        paymentMethod = PaymentMethod.CASH,
        notes = "UI test"
      )
      val saleItemId = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).first().id
      // Today Rs 1,000 return
      returnRepo.createSalesReturn(
        salesInvoiceId = saleId,
        returnDate = today,
        requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItemId, 100, ReturnCondition.RESELLABLE)),
        settlementType = ReturnSettlementType.CREDIT_NOTE,
        reason = "UI return test"
      )
      // Also archive customer + insert 1 legacy unclassified bill so legacy notice displays
      customerRepo.softDelete(custId)
      db.purchaseInvoiceDao().insert(
        PurchaseInvoiceEntity(
          invoiceNumber = "PUR-UI-LEG",
          supplierId = supId,
          invoiceDate = twoDaysAgo,
          dueDate = twoDaysAgo + 15 * dayMs,
          totalAmountPaise = 1_200L,
          additionalChargesPaise = 200L,
          chargeClassificationProvenance = ChargeClassificationProvenance.LEGACY_UNCLASSIFIED
        )
      )
    }

    val reportsVm = makeReportsVm { today }
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          ReportsAnalyticsScreen(viewModel = reportsVm)
        }
      }
    }
    composeTestRule.waitForIdle()

    // Select TODAY filter -> should show negative sales - ₹1,000.00, adjustment log, cash flow, legacy warning
    composeTestRule.onNodeWithTag("date_filter_TODAY").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      reportsVm.uiState.value.selectedDateRange == "TODAY" &&
        reportsVm.uiState.value.profitLossSummary.totalSalesRevenuePaise == -100_000L
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pl_hero_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pl_net_sales_value").assertTextContains("- ₹1,000.00")
    composeTestRule.onNodeWithTag("pl_sales_adjustments_row").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pl_legacy_limitations_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pl_cash_flow_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("pl_adjustment_events_card").performScrollTo().assertIsDisplayed()

    // Switch to Exports tab -> verify archived customer appears with "(Archived)" and P&L XLSX export succeeds
    composeTestRule.onNodeWithTag("report_tab_5").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("customer_statement_selector").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Marine Drive Scoop (Archived)").performClick()
    composeTestRule.waitForIdle()
    assertEquals(archivedCustId, reportsVm.uiState.value.selectedCustomerId)

    composeTestRule.onNodeWithTag("export_pl_xlsx").performScrollTo().performClick()
    val deadline = System.currentTimeMillis() + 8000L
    while (reportsVm.uiState.value.latestExport == null && System.currentTimeMillis() < deadline) {
      ShadowLooper.idleMainLooper()
      composeTestRule.mainClock.advanceTimeByFrame()
      Thread.sleep(25)
    }
    val exported = reportsVm.uiState.value.latestExport
    assertNotNull(exported)
    assertEquals(ExportFormat.XLSX, exported!!.format)
    assertTrue(ExportDocumentService.validateExportedFile(exported.file, ExportFormat.XLSX))
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("export_ready_dialog").assertIsDisplayed()
  }
}
