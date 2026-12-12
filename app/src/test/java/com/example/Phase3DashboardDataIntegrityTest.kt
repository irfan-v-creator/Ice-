package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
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
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.StockMovementType
import com.example.domain.model.Supplier
import com.example.service.BackupRestoreService
import com.example.ui.viewmodel.DashboardActivityKind
import com.example.ui.viewmodel.DashboardDateFilter
import com.example.ui.viewmodel.DashboardLoadState
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.InventoryViewModel
import com.example.ui.viewmodel.ReportsViewModel
import com.example.ui.viewmodel.StockAlertFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3DashboardDataIntegrityTest {

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private lateinit var productRepo: ProductRepository
  private lateinit var supplierRepo: SupplierRepository
  private lateinit var customerRepo: CustomerRepository
  private lateinit var subledgerRepo: SubledgerRepository
  private lateinit var salesRepo: SalesRepository
  private lateinit var purchaseRepo: PurchaseRepository
  private lateinit var inventoryRepo: InventoryRepository
  private lateinit var expenseRepo: ExpenseRepository
  private lateinit var returnRepo: ReturnRepository
  private lateinit var lifecycleRepo: InvoiceLifecycleRepository
  private lateinit var refundRepo: RefundRepository
  private lateinit var settingsRepo: SettingsRepository

  private val dayMs = 86_400_000L
  private val istTz: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    initRepos(db)
  }

  private fun initRepos(database: IceTrackDatabase) {
    productRepo = ProductRepository(database)
    supplierRepo = SupplierRepository(database)
    customerRepo = CustomerRepository(database)
    subledgerRepo = SubledgerRepository(database)
    salesRepo = SalesRepository(database)
    purchaseRepo = PurchaseRepository(database)
    inventoryRepo = InventoryRepository(database)
    expenseRepo = ExpenseRepository(database)
    returnRepo = ReturnRepository(database)
    lifecycleRepo = InvoiceLifecycleRepository(database)
    refundRepo = RefundRepository(database)
    settingsRepo = SettingsRepository(database)
  }

  @After
  fun tearDown() {
    if (::db.isInitialized && db.isOpen) {
      db.close()
    }
  }

  private fun localMillis(
    year: Int,
    monthOneBased: Int,
    day: Int,
    hour: Int = 10,
    minute: Int = 0,
    tz: TimeZone = istTz
  ): Long {
    val cal = Calendar.getInstance(tz)
    cal.set(year, monthOneBased - 1, day, hour, minute, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
  }

  private fun createDashboardVm(
    database: IceTrackDatabase = db,
    clock: () -> Long,
    tz: () -> TimeZone = { istTz }
  ): DashboardViewModel {
    return DashboardViewModel(
      productRepository = ProductRepository(database),
      supplierRepository = SupplierRepository(database),
      customerRepository = CustomerRepository(database),
      subledgerRepository = SubledgerRepository(database),
      salesRepository = SalesRepository(database),
      purchaseRepository = PurchaseRepository(database),
      inventoryRepository = InventoryRepository(database),
      expenseRepository = ExpenseRepository(database),
      returnRepository = ReturnRepository(database),
      lifecycleRepository = InvoiceLifecycleRepository(database),
      refundRepository = RefundRepository(database),
      settingsRepository = SettingsRepository(database),
      clockMillis = clock,
      timeZoneProvider = tz
    )
  }

  private fun createReportsVm(
    database: IceTrackDatabase = db,
    clock: () -> Long,
    tz: () -> TimeZone = { istTz }
  ): ReportsViewModel {
    return ReportsViewModel(
      salesRepo = SalesRepository(database),
      purchaseRepo = PurchaseRepository(database),
      productRepo = ProductRepository(database),
      customerRepo = CustomerRepository(database),
      supplierRepo = SupplierRepository(database),
      inventoryRepo = InventoryRepository(database),
      expenseRepo = ExpenseRepository(database),
      subledgerRepo = SubledgerRepository(database),
      returnRepo = ReturnRepository(database),
      lifecycleRepo = InvoiceLifecycleRepository(database),
      refundRepo = RefundRepository(database),
      clockMillis = clock,
      timeZoneProvider = tz
    )
  }

  private suspend fun <T> awaitState(
    flow: StateFlow<T>,
    timeoutMs: Long = 5000L,
    predicate: (T) -> Boolean
  ): T {
    val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val job = collectorScope.launch { flow.collect {} }
    try {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (System.currentTimeMillis() < deadline) {
        ShadowLooper.idleMainLooper()
        val current = flow.value
        if (predicate(current)) return current
        kotlinx.coroutines.delay(15L)
      }
      ShadowLooper.idleMainLooper()
      return flow.value
    } finally {
      job.cancel()
      collectorScope.cancel()
    }
  }

  private suspend fun seedBasicCatalogAndParties(now: Long): Triple<Long, Long, Long> {
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Vanilla Cone",
        sku = "VC-01",
        category = "Cones",
        defaultPurchasePricePaise = 2000L,
        defaultSellingPricePaise = 5000L,
        minStockLevelPieces = 10
      ),
      piecesPerBox = 12,
      boxesPerCarton = 4
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(
        name = "Malabar Dairy",
        contactPerson = "Rajan",
        phoneNumber = "9847000001",
        address = "Kochi",
        creditTermsDays = 15,
        openingBalanceDate = now
      )
    )
    val custId = customerRepo.saveCustomer(
      Customer(
        shopName = "Sunrise Mart",
        ownerName = "Anil",
        phoneNumber = "9847000002",
        address = "Kochi",
        paymentTermsDays = 7,
        openingBalanceDate = now
      )
    )
    return Triple(prodId, supId, custId)
  }

  // =========================================================================
  // SCENARIO A: Cross-Day Sales Return (Yesterday ₹5,000, Today Return ₹1,000)
  // =========================================================================
  @Test
  fun scenarioA_crossDaySalesReturn_dashboardAndReportsExactParityAcrossFilters() = runBlocking {
    val yesterday = localMillis(2026, 6, 17, 14, 0) // Wed
    val today = localMillis(2026, 6, 18, 11, 0)     // Thu
    val (prodId, supId, custId) = seedBasicCatalogAndParties(yesterday - dayMs)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-A1",
      invoiceDate = yesterday - dayMs,
      dueDate = yesterday + 10 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-A1",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 200,
          costPerPiecePaise = 2000L,
          lineTotalPaise = 400_000L
        )
      ),
      paidAmountPaise = 400_000L,
      paymentMethod = PaymentMethod.BANK_TRANSFER,
      notes = "Opening stock"
    )

    // Yesterday: Sale ₹5,000 (100 pcs @ ₹50)
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-A1",
      invoiceDate = yesterday,
      dueDate = yesterday + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 100, unitPricePaise = 5000L)),
      paidAmountPaise = 500_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Yesterday sale"
    )
    val saleItems = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId)

    // Today: Return ₹1,000 (20 pcs @ ₹50, resellable)
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = today,
      requestedLines = listOf(
        ReturnRepository.RequestedSalesReturnLine(
          salesInvoiceItemId = saleItems.first().id,
          quantityPieces = 20,
          condition = ReturnCondition.RESELLABLE
        )
      ),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Excess stock"
    )

    val dashVm = createDashboardVm(clock = { today })
    val repVm = createReportsVm(clock = { today })

    // TODAY: -₹1,000 sales
    val dashToday = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED }
    repVm.setDateRange("TODAY")
    val repToday = awaitState(repVm.uiState) { it.selectedDateRange == "TODAY" && it.authoritativeReport != null }
    assertEquals(-100_000L, dashToday.totalSalesPaise)
    assertEquals(repToday.profitLossSummary.totalSalesRevenuePaise, dashToday.totalSalesPaise)
    assertEquals(repToday.profitLossSummary.grossProfitPaise, dashToday.grossProfitPaise)

    // YESTERDAY: ₹5,000 sales (original preserved!)
    dashVm.setDateFilter(DashboardDateFilter.YESTERDAY)
    repVm.setDateRange("YESTERDAY")
    val dashYest = awaitState(dashVm.uiState) { it.selectedDateFilter == DashboardDateFilter.YESTERDAY && it.totalSalesPaise == 500_000L }
    val repYest = awaitState(repVm.uiState) { it.selectedDateRange == "YESTERDAY" && it.profitLossSummary.totalSalesRevenuePaise == 500_000L }
    assertEquals(500_000L, dashYest.totalSalesPaise)
    assertEquals(repYest.profitLossSummary.totalSalesRevenuePaise, dashYest.totalSalesPaise)
    assertEquals(repYest.profitLossSummary.grossProfitPaise, dashYest.grossProfitPaise)

    // THIS_WEEK & THIS_MONTH: Cumulative net ₹4,000
    dashVm.setDateFilter(DashboardDateFilter.THIS_WEEK)
    repVm.setDateRange("THIS_WEEK")
    val dashWeek = awaitState(dashVm.uiState) { it.selectedDateFilter == DashboardDateFilter.THIS_WEEK && it.totalSalesPaise == 400_000L }
    val repWeek = awaitState(repVm.uiState) { it.selectedDateRange == "THIS_WEEK" && it.profitLossSummary.totalSalesRevenuePaise == 400_000L }
    assertEquals(400_000L, dashWeek.totalSalesPaise)
    assertEquals(repWeek.profitLossSummary.totalSalesRevenuePaise, dashWeek.totalSalesPaise)
    assertEquals(repWeek.profitLossSummary.grossProfitPaise, dashWeek.grossProfitPaise)

    dashVm.setDateFilter(DashboardDateFilter.THIS_MONTH)
    repVm.setDateRange("THIS_MONTH")
    val dashMonth = awaitState(dashVm.uiState) { it.selectedDateFilter == DashboardDateFilter.THIS_MONTH && it.totalSalesPaise == 400_000L }
    val repMonth = awaitState(repVm.uiState) { it.selectedDateRange == "THIS_MONTH" && it.profitLossSummary.totalSalesRevenuePaise == 400_000L }
    assertEquals(400_000L, dashMonth.totalSalesPaise)
    assertEquals(repMonth.profitLossSummary.totalSalesRevenuePaise, dashMonth.totalSalesPaise)
    assertEquals(repMonth.profitLossSummary.grossProfitPaise, dashMonth.grossProfitPaise)
  }

  // =========================================================================
  // SCENARIO B: 12 pcs for ₹100 Exact COGS Conservation & Gross Profit Formula
  // =========================================================================
  @Test
  fun scenarioB_exactBatchLandedCostConservation_grossProfitExcludesOperatingExpenses() = runBlocking {
    val today = localMillis(2026, 6, 18, 12, 0)
    val (prodId, supId, custId) = seedBasicCatalogAndParties(today)

    // Buy 12 pcs for ₹100.00 (10_000 paise -> 833.333... paise/pc; must conserve exact 10_000 paise!)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-B1",
      invoiceDate = today,
      dueDate = today + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-12PCS",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 12,
          costPerPiecePaise = 833L,
          lineTotalPaise = 10_000L
        )
      ),
      paidAmountPaise = 10_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "12 pcs exact 100 INR"
    )

    // Sell all 12 pieces individually @ ₹15.00 each (1_500 paise -> total sales = 18_000 paise)
    for (i in 1..12) {
      salesRepo.createSalesInvoice(
        customerId = custId,
        invoiceNumber = "SAL-B$i",
        invoiceDate = today + i * 1000L,
        dueDate = today + 7 * dayMs,
        requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 1, unitPricePaise = 1500L)),
        paidAmountPaise = 1500L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Piece $i"
      )
    }

    // Add ₹30 operating expense (must NOT reduce Gross Profit!)
    expenseRepo.recordExpense(
      category = ExpenseCategory.ELECTRICITY_COLD_STORAGE,
      amountPaise = 3000L,
      expenseDate = today + 60_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Freezer power"
    )

    val dashVm = createDashboardVm(clock = { today + 120_000L })
    val state = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalSalesPaise == 18_000L }

    assertEquals(18_000L, state.totalSalesPaise)
    assertEquals(10_000L, state.recognizedCogsPaise) // Exact conservation: 0 paise drift!
    assertEquals(8_000L, state.grossProfitPaise)     // 18_000 - 10_000 (Operating Expense ₹30 NOT subtracted)
    assertEquals(3_000L, state.totalExpensesPaise)
    assertEquals(3_000L, state.operatingExpensesPaise)
  }

  // =========================================================================
  // SCENARIO C: Mixed Purchase Charges (Capitalized vs Non-Inventory)
  // =========================================================================
  @Test
  fun scenarioC_mixedPurchaseCharges_distinguishesPurchasesLandedCostAndExpenses() = runBlocking {
    val today = localMillis(2026, 6, 18, 10, 0)
    val (prodId, supId, _) = seedBasicCatalogAndParties(today)

    // Subtotal ₹1,000 - Discount ₹100 + Capitalized Freight ₹50 + Non-Inventory Fee ₹20 = Total ₹970
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-C1",
      invoiceDate = today,
      dueDate = today + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-C1",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 10,
          costPerPiecePaise = 10_000L,
          lineTotalPaise = 100_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Mixed charges",
      discountType = DiscountType.FLAT,
      discountValueRaw = 10_000L,
      additionalChargesPaise = 7_000L,
      capitalizedAcquisitionChargesPaise = 5_000L,
      nonInventoryChargesPaise = 2_000L
    )

    val dashVm = createDashboardVm(clock = { today + 1000L })
    val state = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalPurchasesPaise == 97_000L }

    assertEquals(97_000L, state.totalPurchasesPaise)
    assertEquals(5_000L, state.purchaseCapitalizedChargesPaise)
    assertEquals(2_000L, state.nonInventoryPurchaseChargesPaise)
    assertEquals(0L, state.operatingExpensesPaise)
    assertEquals(2_000L, state.totalExpensesPaise)        // Only non-inventory ₹20, NEVER capitalized ₹50!
    assertEquals(95_000L, state.sellableStockValuePaise)  // Inventory acquisition cost = ₹950
    assertEquals(97_000L, state.totalPayablesPaise)       // Supplier payable = ₹970
    assertEquals(0L, state.paidToSuppliersPaise)
  }

  // =========================================================================
  // SCENARIO D: Free Stock (₹0) with ₹50 Freight -> Reclassified Non-Inventory Expense
  // =========================================================================
  @Test
  fun scenarioD_freeStockWithFreight_zeroInventoryValueAndNonInventoryExpense() = runBlocking {
    val today = localMillis(2026, 6, 18, 10, 0)
    val (prodId, supId, _) = seedBasicCatalogAndParties(today)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-D1",
      invoiceDate = today,
      dueDate = today + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-FREE",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 10,
          costPerPiecePaise = 0L,
          lineTotalPaise = 0L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Promotional free stock",
      additionalChargesPaise = 5_000L,
      capitalizedAcquisitionChargesPaise = 5_000L,
      nonInventoryChargesPaise = 0L
    )

    val dashVm = createDashboardVm(clock = { today + 1000L })
    val state = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalPurchasesPaise == 5_000L }

    assertEquals(5_000L, state.totalPurchasesPaise)
    assertEquals(0L, state.sellableStockValuePaise)
    assertEquals(5_000L, state.totalPayablesPaise)
    assertEquals(5_000L, state.nonInventoryPurchaseChargesPaise)
    assertEquals(5_000L, state.totalExpensesPaise)
  }

  // =========================================================================
  // SCENARIO E: Customer Advance Creation & Later Consumption (Zero Duplicate Cash)
  // =========================================================================
  @Test
  fun scenarioE_customerAdvanceCreationAndLaterConsumption_doesNotDoubleCountCash() = runBlocking {
    val yesterday = localMillis(2026, 6, 17, 10, 0)
    val today = localMillis(2026, 6, 18, 10, 0)
    val (prodId, supId, custId) = seedBasicCatalogAndParties(yesterday - dayMs)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-E1",
      invoiceDate = yesterday - dayMs,
      dueDate = yesterday + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-E1",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 100,
          costPerPiecePaise = 2000L,
          lineTotalPaise = 200_000L
        )
      ),
      paidAmountPaise = 200_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Stock"
    )

    // Yesterday: Sale ₹1,500 unpaid, then customer pays ₹2,000 -> ₹1,500 clears bill, ₹500 becomes advance
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-E1",
      invoiceDate = yesterday,
      dueDate = yesterday + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 30, unitPricePaise = 5000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Credit sale"
    )
    salesRepo.recordCustomerPayment(
      customerId = custId,
      amountPaise = 200_000L,
      paymentDate = yesterday + 60_000L,
      paymentMethod = PaymentMethod.UPI,
      notes = "Paid 2000"
    )

    val dashVm = createDashboardVm(clock = { yesterday + 120_000L })
    val stateAfterAdvance = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.moneyReceivedPaise == 200_000L }
    assertEquals(200_000L, stateAfterAdvance.moneyReceivedPaise)
    assertEquals(0L, stateAfterAdvance.totalReceivablesPaise)
    assertEquals(50_000L, stateAfterAdvance.totalCustomerAdvancesPaise)

    // Today: New sale ₹800 consumes ₹500 advance, ₹0 cash paid today -> ₹300 receivable, ₹0 advance, ₹0 cash today
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-E2",
      invoiceDate = today,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 16, unitPricePaise = 5000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Consumes advance",
      applyAvailableAdvance = true
    )

    val dashTodayVm = createDashboardVm(clock = { today + 60_000L })
    val stateToday = awaitState(dashTodayVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalSalesPaise == 80_000L }
    assertEquals(80_000L, stateToday.totalSalesPaise)
    assertEquals(0L, stateToday.moneyReceivedPaise)         // Advance consumption is NOT new cash!
    assertEquals(30_000L, stateToday.totalReceivablesPaise) // ₹800 - ₹500 = ₹300
    assertEquals(0L, stateToday.totalCustomerAdvancesPaise)
  }

  // =========================================================================
  // SCENARIO F: Pending Refund Liability vs Executed Refund Cash Movement
  // =========================================================================
  @Test
  fun scenarioF_pendingRefundExcludedFromExecutedCashUntilPayoutExecuted() = runBlocking {
    val today = System.currentTimeMillis()
    val (prodId, supId, custId) = seedBasicCatalogAndParties(today - dayMs)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-F1",
      invoiceDate = today - dayMs,
      dueDate = today + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-F1",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 50,
          costPerPiecePaise = 2000L,
          lineTotalPaise = 100_000L
        )
      ),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Stock"
    )

    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-F1",
      invoiceDate = today,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 20, unitPricePaise = 5000L)),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Paid sale"
    )
    val saleItems = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId)

    // Record return with CASH_REFUND settlement (creates RECORDED_PENDING_PAYOUT refund of ₹500)
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = today,
      requestedLines = listOf(
        ReturnRepository.RequestedSalesReturnLine(
          salesInvoiceItemId = saleItems.first().id,
          quantityPieces = 10,
          condition = ReturnCondition.RESELLABLE
        )
      ),
      settlementType = ReturnSettlementType.CASH_REFUND,
      refundPaymentMethod = PaymentMethod.CASH,
      reason = "Customer requested cash refund"
    )

    val dashVm = createDashboardVm(clock = { System.currentTimeMillis() }, tz = { TimeZone.getDefault() })
    val pendingState = awaitState(dashVm.uiState) {
      it.loadState == DashboardLoadState.LOADED && it.pendingCustomerRefundsPaise == 50_000L
    }
    assertEquals(0L, pendingState.customerRefundsPaidPaise)
    assertEquals(50_000L, pendingState.pendingCustomerRefundsPaise)

    // Now execute the payout -> moves from pending to executed Customer Refunds Paid
    val pendingRefund = refundRepo.allRefunds.first().first()
    refundRepo.executeRefundPayout(
      refundRecordId = pendingRefund.id,
      paymentMethod = PaymentMethod.CASH,
      referenceNumber = "REF-F1",
      reason = "Paid cash to shop"
    )

    dashVm.refreshNow()
    val executedState = awaitState(dashVm.uiState) {
      it.loadState == DashboardLoadState.LOADED && it.customerRefundsPaidPaise == 50_000L
    }
    assertEquals(50_000L, executedState.customerRefundsPaidPaise)
    assertEquals(0L, executedState.pendingCustomerRefundsPaise)
  }

  // =========================================================================
  // SCENARIO G: Archived Customer & Deactivated Supplier Unsettled Balances + No Cross-Party Netting
  // =========================================================================
  @Test
  fun scenarioG_archivedCustomerAndDeactivatedSupplierIncluded_advancesNeverNettedAcrossParties() = runBlocking {
    val today = localMillis(2026, 6, 18, 10, 0)
    val archivedCustId = customerRepo.saveCustomer(
      Customer(
        shopName = "Old Corner Store",
        ownerName = "Babu",
        phoneNumber = "9847111111",
        address = "Thrissur",
        openingBalancePaise = 120_000L,
        openingBalanceDate = today - 5 * dayMs
      )
    )
    val activeCustId = customerRepo.saveCustomer(
      Customer(
        shopName = "Advance Mart",
        ownerName = "Deepa",
        phoneNumber = "9847222222",
        address = "Kochi",
        openingBalancePaise = 0L,
        openingBalanceDate = today - 5 * dayMs
      )
    )
    val deactivatedSupId = supplierRepo.saveSupplier(
      Supplier(
        name = "Old Ice Factory",
        contactPerson = "Sasi",
        phoneNumber = "9847333333",
        address = "Aluva",
        openingBalancePaise = 90_000L,
        openingBalanceDate = today - 5 * dayMs
      )
    )

    // Advance Mart pays ₹500 advance (must NOT net against Old Corner Store's ₹1,200 receivable!)
    salesRepo.recordCustomerPayment(
      customerId = activeCustId,
      amountPaise = 50_000L,
      paymentDate = today,
      paymentMethod = PaymentMethod.CASH,
      notes = "Advance deposit"
    )

    // Archive customer and deactivate supplier
    customerRepo.softDelete(archivedCustId)
    supplierRepo.softDelete(deactivatedSupId)

    val dashVm = createDashboardVm(clock = { today + 1000L })
    val state = awaitState(dashVm.uiState) {
      it.loadState == DashboardLoadState.LOADED && it.totalReceivablesPaise == 120_000L
    }

    assertEquals(120_000L, state.totalReceivablesPaise)
    assertEquals(120_000L, state.archivedReceivablesPaise)
    assertEquals(50_000L, state.totalCustomerAdvancesPaise) // Not netted against ₹1,200 receivable!
    assertEquals(90_000L, state.totalPayablesPaise)
    assertEquals(90_000L, state.archivedPayablesPaise)
  }

  // =========================================================================
  // SCENARIO H: Due-Today Invoice NOT Overdue & Separate Customer/Supplier Overdue Alerts
  // =========================================================================
  @Test
  fun scenarioH_invoiceDueTodayNotOverdue_andCustomerSupplierOverdueKeptDistinct() = runBlocking {
    val today = localMillis(2026, 6, 18, 15, 0)
    val yesterday = localMillis(2026, 6, 17, 15, 0)
    val (prodId, supId, custId) = seedBasicCatalogAndParties(today - 10 * dayMs)

    // Overdue supplier bill (due yesterday, unpaid ₹400)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-OVERDUE",
      invoiceDate = today - 5 * dayMs,
      dueDate = yesterday,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-H1",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 2000L,
          lineTotalPaise = 40_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Overdue bill"
    )

    // Supplier bill due TODAY (must NOT be counted as overdue!)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-DUETODAY",
      invoiceDate = today - 2 * dayMs,
      dueDate = today,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-H2",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 2000L,
          lineTotalPaise = 40_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Due today bill"
    )

    // Customer invoice due TODAY (must NOT be overdue!)
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-DUETODAY",
      invoiceDate = today - 2 * dayMs,
      dueDate = today,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 5, unitPricePaise = 5000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Due today"
    )

    // Customer invoice due YESTERDAY (overdue ₹350)
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-OVERDUE",
      invoiceDate = today - 4 * dayMs,
      dueDate = yesterday,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 7, unitPricePaise = 5000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Past due"
    )

    val dashVm = createDashboardVm(clock = { today })
    val state = awaitState(dashVm.uiState) {
      it.loadState == DashboardLoadState.LOADED && it.alerts.overdueCustomerInvoiceCount == 1
    }

    assertEquals(1, state.alerts.overdueCustomerInvoiceCount)
    assertEquals(35_000L, state.alerts.overdueCustomerAmountPaise)
    assertEquals(1, state.alerts.overdueSupplierBillCount)
    assertEquals(40_000L, state.alerts.overdueSupplierAmountPaise)
  }

  // =========================================================================
  // SCENARIO I: Empty Database & Loading State Distinction (No Premature Zero Flash)
  // =========================================================================
  @Test
  fun scenarioI_emptyDatabase_startsLoadingThenTransitionsToEmptyWithValidZeros() = runBlocking {
    val today = localMillis(2026, 6, 18, 10, 0)
    val dashVm = createDashboardVm(clock = { today })

    // Initial state MUST be LOADING (never premature LOADED with ₹0.00)
    assertEquals(DashboardLoadState.LOADING, dashVm.uiState.value.loadState)

    val emptyState = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.EMPTY }
    assertEquals(DashboardLoadState.EMPTY, emptyState.loadState)
    assertEquals(0L, emptyState.totalSalesPaise)
    assertEquals(0L, emptyState.totalPurchasesPaise)
    assertEquals(0L, emptyState.moneyReceivedPaise)
    assertEquals(0L, emptyState.paidToSuppliersPaise)
    assertEquals(0L, emptyState.totalExpensesPaise)
    assertEquals(0L, emptyState.grossProfitPaise)
    assertFalse(emptyState.alerts.hasAnyAlert)
    assertTrue(emptyState.recentActivity.isEmpty())
  }

  // =========================================================================
  // SCENARIO J: Complex Mixed Operations + 100% Parity With ReportsViewModel
  // =========================================================================
  @Test
  fun scenarioJ_mixedOperations_dashboardMatchesReportsAcrossAllFourDateFilters() = runBlocking {
    val yesterday = localMillis(2026, 6, 17, 11, 0)
    val today = localMillis(2026, 6, 18, 14, 0)
    val (prodId, supId, custId) = seedBasicCatalogAndParties(yesterday - dayMs)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-J1",
      invoiceDate = yesterday,
      dueDate = yesterday + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-J1",
          expiryDate = today + 60 * dayMs,
          quantityPieces = 100,
          costPerPiecePaise = 2000L,
          lineTotalPaise = 200_000L
        )
      ),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.BANK_TRANSFER,
      notes = "Mixed ops stock"
    )

    // Sale 1 (Yesterday, 20 pcs @ ₹50 = ₹1,000, paid ₹1,000)
    val sale1Id = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-J1",
      invoiceDate = yesterday + 3600_000L,
      dueDate = yesterday + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 20, unitPricePaise = 5000L)),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Sale 1"
    )

    // Sale 2 (Today, 10 pcs @ ₹50 = ₹500, paid ₹500) -> then cancelled today!
    val sale2Id = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-J2",
      invoiceDate = today - 3600_000L,
      dueDate = today + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 10, unitPricePaise = 5000L)),
      paidAmountPaise = 50_000L,
      paymentMethod = PaymentMethod.UPI,
      notes = "Sale 2 to cancel"
    )
    lifecycleRepo.cancelSalesInvoice(
      invoiceId = sale2Id,
      reason = "Customer cancelled",
      paymentMode = InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE
    )

    // Mixed-condition return on Sale 1 today: 2 resellable + 2 damaged
    val sale1Item = db.salesInvoiceItemDao().getItemsForInvoiceSync(sale1Id).first()
    returnRepo.createSalesReturn(
      salesInvoiceId = sale1Id,
      returnDate = today,
      requestedLines = listOf(
        ReturnRepository.RequestedSalesReturnLine(sale1Item.id, 2, ReturnCondition.RESELLABLE),
        ReturnRepository.RequestedSalesReturnLine(sale1Item.id, 2, ReturnCondition.DAMAGED)
      ),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "2 good, 2 melted"
    )

    // Standalone customer payment + payment reversal
    val payEntryId = salesRepo.recordCustomerPayment(
      customerId = custId,
      amountPaise = 25_000L,
      paymentDate = today,
      paymentMethod = PaymentMethod.CASH,
      notes = "Wrong entry"
    )
    subledgerRepo.reversePaymentTransaction(
      entryId = payEntryId,
      reason = "Entered against wrong shop"
    )

    // Operating expense
    expenseRepo.recordExpense(
      category = ExpenseCategory.VEHICLE_FUEL,
      amountPaise = 15_000L,
      expenseDate = today,
      paymentMethod = PaymentMethod.CASH,
      notes = "Van diesel"
    )

    // Manual stock adjustment (-3 pcs)
    val batch = inventoryRepo.allStockedBatches.first().first()
    inventoryRepo.adjustStock(
      batchId = batch.id,
      adjustmentPieces = -3,
      reason = "Broken cones",
      movementType = StockMovementType.STOCK_ADJUSTMENT
    )

    val evalClock = System.currentTimeMillis().coerceAtLeast(today + 60_000L)
    val dashVm = createDashboardVm(clock = { evalClock })
    val repVm = createReportsVm(clock = { evalClock })

    for (filter in DashboardDateFilter.entries) {
      dashVm.setDateFilter(filter)
      repVm.setDateRange(filter.rangeKey)

      val dState = awaitState(dashVm.uiState) {
        it.loadState == DashboardLoadState.LOADED && it.selectedDateFilter == filter
      }
      val rState = awaitState(repVm.uiState) {
        it.selectedDateRange == filter.rangeKey && it.authoritativeReport != null
      }

      assertEquals("Sales mismatch for ${filter.name}", rState.profitLossSummary.totalSalesRevenuePaise, dState.totalSalesPaise)
      assertEquals("Purchases mismatch for ${filter.name}", rState.purchasePeriodSummary.netPurchasesPaise, dState.totalPurchasesPaise)
      assertEquals("Money Received mismatch for ${filter.name}", rState.cashFlowSummary.customerCashReceiptsPaise, dState.moneyReceivedPaise)
      assertEquals("Paid to Suppliers mismatch for ${filter.name}", rState.cashFlowSummary.supplierCashPaymentsPaise, dState.paidToSuppliersPaise)
      assertEquals("Expenses mismatch for ${filter.name}", rState.profitLossSummary.totalAllExpensesPaise, dState.totalExpensesPaise)
      assertEquals("Gross Profit mismatch for ${filter.name}", rState.profitLossSummary.grossProfitPaise, dState.grossProfitPaise)
      assertEquals("Customer Refunds mismatch for ${filter.name}", rState.cashFlowSummary.customerRefundsPaidPaise, dState.customerRefundsPaidPaise)
      assertEquals("Supplier Refunds mismatch for ${filter.name}", rState.cashFlowSummary.supplierRefundsCollectedPaise, dState.supplierRefundsReceivedPaise)
    }
  }

  // =========================================================================
  // DATE FILTERS: Week Monday Across Year Boundary, Midnight Rollover & Timezone Change
  // =========================================================================
  @Test
  fun dateFilters_mondayAcrossYearBoundary_midnightRollover_andTimezoneChange() = runBlocking {
    // 1. Cross-year Monday boundary: Wed Jan 1, 2025 -> THIS_WEEK starts Mon Dec 30, 2024 00:00
    val jan1 = localMillis(2025, 1, 1, 14, 0, istTz)
    val weekWindow = BusinessReportEngine.computeDateWindow("THIS_WEEK", jan1, istTz)
    val expectedMon = localMillis(2024, 12, 30, 0, 0, istTz)
    val expectedJan2 = localMillis(2025, 1, 2, 0, 0, istTz)
    assertEquals(expectedMon, weekWindow.startMillis)
    assertEquals(expectedJan2, weekWindow.endExclusiveMillis)

    // 2. THIS_MONTH starts 1st of month
    val monthWindow = BusinessReportEngine.computeDateWindow("THIS_MONTH", localMillis(2025, 3, 19, 18, 30, istTz), istTz)
    assertEquals(localMillis(2025, 3, 1, 0, 0, istTz), monthWindow.startMillis)

    // 3. Midnight rollover via clock advance + refreshNow()
    val june18Late = localMillis(2026, 6, 18, 23, 55, istTz)
    val june19Early = localMillis(2026, 6, 19, 0, 5, istTz)
    val clockRef = AtomicLong(june18Late)
    val tzRef = AtomicReference(istTz)

    val (prodId, supId, custId) = seedBasicCatalogAndParties(june18Late - dayMs)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-MID",
      invoiceDate = june18Late - dayMs,
      dueDate = june18Late + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-MID", expiryDate = june18Late + 60 * dayMs, quantityPieces = 50, costPerPiecePaise = 2000L, lineTotalPaise = 100_000L)),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Stock"
    )
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-MID",
      invoiceDate = june18Late,
      dueDate = june18Late + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 4, unitPricePaise = 5000L)),
      paidAmountPaise = 20_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Late night sale"
    )

    val dashVm = createDashboardVm(clock = { clockRef.get() }, tz = { tzRef.get() })
    val beforeMidnight = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalSalesPaise == 20_000L }
    assertEquals(20_000L, beforeMidnight.totalSalesPaise)

    // Advance past midnight -> refreshNow() moves late sale out of TODAY into YESTERDAY
    clockRef.set(june19Early)
    dashVm.refreshNow()
    val afterMidnightToday = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalSalesPaise == 0L }
    assertEquals(0L, afterMidnightToday.totalSalesPaise)

    dashVm.setDateFilter(DashboardDateFilter.YESTERDAY)
    val afterMidnightYesterday = awaitState(dashVm.uiState) { it.selectedDateFilter == DashboardDateFilter.YESTERDAY && it.totalSalesPaise == 20_000L }
    assertEquals(20_000L, afterMidnightYesterday.totalSalesPaise)

    // 4. Timezone change: 2026-06-18 23:55 IST == 2026-06-18 18:25 UTC; at 2026-06-19 00:05 IST == 2026-06-18 18:35 UTC!
    // Switching timezone from IST to UTC puts BOTH timestamps on June 18 UTC (so TODAY in UTC = ₹200!)
    tzRef.set(TimeZone.getTimeZone("UTC"))
    dashVm.setDateFilter(DashboardDateFilter.TODAY)
    dashVm.refreshNow()
    val utcToday = awaitState(dashVm.uiState) { it.selectedDateFilter == DashboardDateFilter.TODAY && it.totalSalesPaise == 20_000L }
    assertEquals(20_000L, utcToday.totalSalesPaise)
  }

  // =========================================================================
  // INVENTORY ALERTS PARITY: Low Stock, Expiring Soon, Expired Stock
  // =========================================================================
  @Test
  fun inventoryAlerts_expiredExcludedFromLowStockAndExpiringSoon_zeroQtyExpiredExcluded() = runBlocking {
    val now = System.currentTimeMillis()
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Dairy", contactPerson = "K", phoneNumber = "9847000099", address = "Kochi", openingBalanceDate = now)
    )
    // Product 1: minStock = 10, only has 20 EXPIRED pcs -> Low Stock = YES, Expired = 1 batch, Expiring Soon = 0
    val pExpired = productRepo.saveProductWithUnit(
      Product(name = "Expired Bar", sku = "EXP-1", category = "Bars", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 10),
      piecesPerBox = 10,
      boxesPerCarton = 2
    )
    // Product 2: minStock = 10, has 25 pcs expiring in 3 days -> Low Stock = NO, Expiring Soon = 1 batch, Expired = 0
    val pExpiring = productRepo.saveProductWithUnit(
      Product(name = "Soon Bar", sku = "SOON-1", category = "Bars", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 10),
      piecesPerBox = 10,
      boxesPerCarton = 2
    )
    // Product 3: minStock = 0 (unconfigured), 0 stock -> NOT Low Stock
    productRepo.saveProductWithUnit(
      Product(name = "No Min Bar", sku = "NOMIN-1", category = "Bars", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 0),
      piecesPerBox = 10,
      boxesPerCarton = 2
    )

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-ALERTS",
      invoiceDate = now - 10 * dayMs,
      dueDate = now + 10 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(productId = pExpired, batchNumber = "B-EXP", expiryDate = now - 2 * dayMs, quantityPieces = 20, costPerPiecePaise = 1000L, lineTotalPaise = 20_000L),
        PurchaseInvoiceItem(productId = pExpiring, batchNumber = "B-SOON", expiryDate = now + 3 * dayMs, quantityPieces = 25, costPerPiecePaise = 1000L, lineTotalPaise = 25_000L)
      ),
      paidAmountPaise = 45_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Alert test batches"
    )

    // Deplete another expired batch completely (0 qty) -> must NOT appear in Expired Stock count!
    val pDepleted = productRepo.saveProductWithUnit(
      Product(name = "Depleted Bar", sku = "DEP-1", category = "Bars", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 0),
      piecesPerBox = 10,
      boxesPerCarton = 2
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-DEP",
      invoiceDate = now - 10 * dayMs,
      dueDate = now + 10 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(productId = pDepleted, batchNumber = "B-DEP", expiryDate = now - dayMs, quantityPieces = 5, costPerPiecePaise = 1000L, lineTotalPaise = 5_000L)
      ),
      paidAmountPaise = 5_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Will adjust to 0"
    )
    val depBatch = inventoryRepo.allStockedBatches.first().first { it.batchNumber == "B-DEP" }
    inventoryRepo.adjustStock(depBatch.id, -5, "Discarded expired", StockMovementType.WASTAGE_EXPIRED)

    val dashVm = createDashboardVm(clock = { now })
    val invVm = InventoryViewModel(inventoryRepo, productRepo)

    val dashState = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.alerts.expiredBatchCount == 1 }
    assertEquals(1, dashState.alerts.lowStockCount)
    assertEquals(1, dashState.alerts.expiringBatchCount)
    assertEquals(1, dashState.alerts.expiredBatchCount)
    assertEquals(20, dashState.alerts.expiredPiecesCount)

    // Verify InventoryViewModel filter matches Dashboard alerts
    invVm.setAlertFilter(StockAlertFilter.EXPIRED)
    val invExpired = awaitState(invVm.uiState) { it.alertFilter == StockAlertFilter.EXPIRED && it.stockSummaries.isNotEmpty() }
    assertEquals(1, invExpired.stockSummaries.size)
    assertEquals(pExpired, invExpired.stockSummaries.first().product.id)

    invVm.setAlertFilter(StockAlertFilter.LOW_STOCK)
    val invLow = awaitState(invVm.uiState) { it.alertFilter == StockAlertFilter.LOW_STOCK && it.stockSummaries.isNotEmpty() }
    assertEquals(1, invLow.stockSummaries.size)
    assertEquals(pExpired, invLow.stockSummaries.first().product.id)
  }

  // =========================================================================
  // RECENT ACTIVITY: Deterministic Top 5 & Zero Duplicates Across Multi-Table Writes
  // =========================================================================
  @Test
  fun recentActivity_deterministicTop5AndZeroDuplicates() = runBlocking {
    val base = localMillis(2026, 6, 18, 9, 0)
    val (prodId, supId, custId) = seedBasicCatalogAndParties(base - dayMs)

    // 1. Purchase paid in cash -> should produce ONLY 1 PURCHASE activity (no duplicate PURCHASE_PAYMENT or PURCHASE_RECEIPT)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-RA1",
      invoiceDate = base + 1_000L,
      dueDate = base + 10 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-RA1", expiryDate = base + 60 * dayMs, quantityPieces = 50, costPerPiecePaise = 2000L, lineTotalPaise = 100_000L)),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Cash purchase"
    )
    // 2. Sale paid in cash -> should produce ONLY 1 SALE activity (no duplicate SALES_PAYMENT or SALE_DISPATCH)
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SAL-RA1",
      invoiceDate = base + 2_000L,
      dueDate = base + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 10, unitPricePaise = 5000L)),
      paidAmountPaise = 50_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Cash sale"
    )
    // 3. Standalone customer receipt
    salesRepo.recordCustomerPayment(custId, 10_000L, base + 3_000L, PaymentMethod.UPI, "Advance")
    // 4. Operating expense
    expenseRepo.recordExpense(ExpenseCategory.ICE_SALT_PACKAGING, 5_000L, base + 4_000L, PaymentMethod.CASH, notes = "Boxes")
    // 5. Sales return -> should produce ONLY 1 SALES_RETURN activity (no duplicate FinancialAdjustmentEvent)
    val saleItem = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).first()
    returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = base + 5_000L,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItem.id, 1, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "One returned"
    )
    // 6. Newer expense (pushes oldest Purchase out of top 5)
    expenseRepo.recordExpense(ExpenseCategory.ELECTRICITY_COLD_STORAGE, 8_000L, base + 6_000L, PaymentMethod.CASH, notes = "Power")

    val dashVm = createDashboardVm(clock = { base + 10_000L })
    val state = awaitState(dashVm.uiState) { it.loadState == DashboardLoadState.LOADED && it.recentActivity.size == 5 }

    assertEquals(5, state.recentActivity.size)
    // Strict newest-first order with zero duplicates
    assertEquals(DashboardActivityKind.EXPENSE, state.recentActivity[0].kind)
    assertEquals(-8_000L, state.recentActivity[0].amountPaise)
    assertEquals(DashboardActivityKind.SALES_RETURN, state.recentActivity[1].kind)
    assertEquals(DashboardActivityKind.EXPENSE, state.recentActivity[2].kind)
    assertEquals(-5_000L, state.recentActivity[2].amountPaise)
    assertEquals(DashboardActivityKind.CUSTOMER_RECEIPT, state.recentActivity[3].kind)
    assertEquals(DashboardActivityKind.SALE, state.recentActivity[4].kind)
    assertEquals(5, state.recentActivity.map { it.stableId }.toSet().size)
  }

  // =========================================================================
  // REACTIVE UPDATES, DISK PERSISTENCE, BACKUP/RESTORE & UID ISOLATION
  // =========================================================================
  @Test
  fun reactiveUpdate_diskReopen_backupRestore_andUidDatabaseIsolation() = runBlocking {
    val today = localMillis(2026, 6, 18, 12, 0)
    val dbNameA = "phase3_uid_alpha_test.db"
    val dbNameB = "phase3_uid_beta_test.db"
    val dbNameRestored = "phase3_restored_test.db"
    context.deleteDatabase(dbNameA)
    context.deleteDatabase(dbNameB)
    context.deleteDatabase(dbNameRestored)

    val diskDbA = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbNameA)
      .allowMainThreadQueries()
      .build()
    val diskDbB = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbNameB)
      .allowMainThreadQueries()
      .build()
    val restoredDb = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbNameRestored)
      .allowMainThreadQueries()
      .build()

    try {
      val prodRepoA = ProductRepository(diskDbA)
      val supRepoA = SupplierRepository(diskDbA)
      val custRepoA = CustomerRepository(diskDbA)
      val purRepoA = PurchaseRepository(diskDbA)
      val salRepoA = SalesRepository(diskDbA)
      val expRepoA = ExpenseRepository(diskDbA)
      val setRepoA = SettingsRepository(diskDbA)

      setRepoA.setSetting("business_name", "Alpha Cold Chain")
      val pId = prodRepoA.saveProductWithUnit(
        Product(name = "Mango Cup", sku = "MC-1", category = "Cups", defaultPurchasePricePaise = 1500L, defaultSellingPricePaise = 3000L, minStockLevelPieces = 5),
        piecesPerBox = 10,
        boxesPerCarton = 2
      )
      val sId = supRepoA.saveSupplier(Supplier(name = "Sup A", contactPerson = "A", phoneNumber = "9847000111", address = "Kochi", openingBalanceDate = today))
      val cId = custRepoA.saveCustomer(Customer(shopName = "Shop A", ownerName = "A", phoneNumber = "9847000222", address = "Kochi", openingBalanceDate = today))
      purRepoA.createPurchaseInvoice(
        supplierId = sId,
        invoiceNumber = "PUR-ISO1",
        invoiceDate = today,
        dueDate = today + 10 * dayMs,
        items = listOf(PurchaseInvoiceItem(productId = pId, batchNumber = "B-ISO1", expiryDate = today + 60 * dayMs, quantityPieces = 20, costPerPiecePaise = 1500L, lineTotalPaise = 30_000L)),
        paidAmountPaise = 30_000L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Stock"
      )

      val dashVmA = createDashboardVm(database = diskDbA, clock = { today + 60_000L })
      val beforeSale = awaitState(dashVmA.uiState) { it.loadState == DashboardLoadState.LOADED && it.totalPurchasesPaise == 30_000L }
      assertEquals("Alpha Cold Chain", beforeSale.businessName)
      assertEquals(0L, beforeSale.totalSalesPaise)

      // Reactive update: insert sale & expense -> Dashboard updates automatically
      salRepoA.createSalesInvoice(
        customerId = cId,
        invoiceNumber = "SAL-ISO1",
        invoiceDate = today + 10_000L,
        dueDate = today + 7 * dayMs,
        requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = pId, quantityPieces = 10, unitPricePaise = 3000L)),
        paidAmountPaise = 20_000L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Partial paid"
      )
      expRepoA.recordExpense(ExpenseCategory.SHOP_RENT_OFFICE, 5_000L, today + 20_000L, PaymentMethod.CASH, notes = "Shop rent")

      val afterSale = awaitState(dashVmA.uiState) {
        it.totalSalesPaise == 30_000L && it.totalExpensesPaise == 5_000L
      }
      assertEquals(30_000L, afterSale.totalSalesPaise)
      assertEquals(20_000L, afterSale.moneyReceivedPaise)
      assertEquals(15_000L, afterSale.grossProfitPaise)
      assertEquals(10_000L, afterSale.totalReceivablesPaise)

      // UID Isolation: UID Beta database has ZERO financial leakage from UID Alpha
      val dashVmB = createDashboardVm(database = diskDbB, clock = { today + 60_000L })
      val stateB = awaitState(dashVmB.uiState) { it.loadState == DashboardLoadState.EMPTY }
      assertEquals(DashboardLoadState.EMPTY, stateB.loadState)
      assertEquals(0L, stateB.totalSalesPaise)
      assertEquals(0L, stateB.totalReceivablesPaise)

      // Backup Export & Restore into fresh DB -> 100% identical Dashboard figures
      val backupJson = BackupRestoreService.exportDatabaseFromDatabase(diskDbA)
      val restoreResult = BackupRestoreService.restoreDatabaseFromJson(restoredDb, backupJson)
      assertTrue(restoreResult.isValid)

      val dashVmRestored = createDashboardVm(database = restoredDb, clock = { today + 60_000L })
      val restoredState = awaitState(dashVmRestored.uiState) {
        it.loadState == DashboardLoadState.LOADED && it.totalSalesPaise == 30_000L
      }
      assertEquals(afterSale.totalSalesPaise, restoredState.totalSalesPaise)
      assertEquals(afterSale.totalPurchasesPaise, restoredState.totalPurchasesPaise)
      assertEquals(afterSale.moneyReceivedPaise, restoredState.moneyReceivedPaise)
      assertEquals(afterSale.paidToSuppliersPaise, restoredState.paidToSuppliersPaise)
      assertEquals(afterSale.totalExpensesPaise, restoredState.totalExpensesPaise)
      assertEquals(afterSale.grossProfitPaise, restoredState.grossProfitPaise)
      assertEquals(afterSale.totalReceivablesPaise, restoredState.totalReceivablesPaise)
      assertEquals(afterSale.businessName, restoredState.businessName)

      // Database close & reopen persistence check
      diskDbA.close()
      val reopenedDbA = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbNameA)
        .allowMainThreadQueries()
        .build()
      try {
        val dashVmReopened = createDashboardVm(database = reopenedDbA, clock = { today + 60_000L })
        val reopenedState = awaitState(dashVmReopened.uiState) {
          it.loadState == DashboardLoadState.LOADED && it.totalSalesPaise == 30_000L
        }
        assertEquals(afterSale.totalSalesPaise, reopenedState.totalSalesPaise)
        assertEquals(afterSale.grossProfitPaise, reopenedState.grossProfitPaise)
        assertEquals(afterSale.totalReceivablesPaise, reopenedState.totalReceivablesPaise)
      } finally {
        reopenedDbA.close()
      }
    } finally {
      if (diskDbA.isOpen) diskDbA.close()
      if (diskDbB.isOpen) diskDbB.close()
      if (restoredDb.isOpen) restoredDb.close()
      context.deleteDatabase(dbNameA)
      context.deleteDatabase(dbNameB)
      context.deleteDatabase(dbNameRestored)
    }
  }
}
