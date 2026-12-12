package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import com.example.domain.engine.AuthoritativePeriodReport
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.DateWindow
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.LegacyDataLimitations
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Customer
import com.example.domain.model.Expense
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialAdjustmentEventType
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.PaymentStatus
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.PurchaseReturn
import com.example.domain.model.RefundExecutionStatus
import com.example.domain.model.RefundRecord
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SalesInvoiceItem
import com.example.domain.model.SalesReturn
import com.example.domain.model.SalesReturnItem
import com.example.domain.model.StockMovement
import com.example.domain.model.StockMovementType
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.Supplier
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.util.TimeZone
import kotlin.coroutines.cancellation.CancellationException

enum class DashboardDateFilter(
  val rangeKey: String,
  val label: String
) {
  TODAY("TODAY", "Today"),
  YESTERDAY("YESTERDAY", "Yesterday"),
  THIS_WEEK("THIS_WEEK", "This Week"),
  THIS_MONTH("THIS_MONTH", "This Month")
}

enum class DashboardLoadState {
  LOADING,
  LOADED,
  EMPTY,
  ERROR
}

enum class DashboardActivityKind(val badgeLabel: String) {
  SALE("Sale"),
  PURCHASE("Purchase"),
  CUSTOMER_RECEIPT("Receipt"),
  SUPPLIER_PAYMENT("Paid"),
  PAYMENT_REVERSAL("Reversal"),
  EXPENSE("Expense"),
  SALES_RETURN("Sale Return"),
  PURCHASE_RETURN("Purchase Return"),
  CUSTOMER_REFUND("Refund Paid"),
  SUPPLIER_REFUND("Refund Recd"),
  INVOICE_ADJUSTMENT("Adjustment"),
  STOCK_ADJUSTMENT("Stock Adj")
}

data class DashboardActivityItem(
  val stableId: String,
  val kind: DashboardActivityKind,
  val title: String,
  val subtitle: String,
  val amountPaise: Long?,
  val quantityLabel: String? = null,
  val timestampMillis: Long,
  val createdAtMillis: Long,
  val isPositiveImpact: Boolean? = null
)

data class DashboardAlertsSummary(
  val lowStockCount: Int = 0,
  val expiringBatchCount: Int = 0,
  val expiredBatchCount: Int = 0,
  val expiredPiecesCount: Int = 0,
  val overdueCustomerInvoiceCount: Int = 0,
  val overdueCustomerAmountPaise: Long = 0L,
  val overdueSupplierBillCount: Int = 0,
  val overdueSupplierAmountPaise: Long = 0L
) {
  val totalOverdueBillCount: Int
    get() = overdueCustomerInvoiceCount + overdueSupplierBillCount

  val hasAnyAlert: Boolean
    get() = lowStockCount > 0 ||
      expiringBatchCount > 0 ||
      expiredBatchCount > 0 ||
      overdueCustomerInvoiceCount > 0 ||
      overdueSupplierBillCount > 0
}

data class DashboardUiState(
  val loadState: DashboardLoadState = DashboardLoadState.LOADING,
  val isRefreshing: Boolean = false,
  val errorMessage: String? = null,
  val selectedDateFilter: DashboardDateFilter = DashboardDateFilter.TODAY,
  val dateWindow: DateWindow? = null,
  val businessName: String = "IceTrack Wholesale",
  val lastUpdatedMillis: Long = 0L,

  // 6 Authoritative Primary Metrics (strictly from BusinessReportEngine.calculateAuthoritativePeriodReport)
  val totalSalesPaise: Long = 0L,
  val totalPurchasesPaise: Long = 0L,
  val moneyReceivedPaise: Long = 0L,
  val paidToSuppliersPaise: Long = 0L,
  val totalExpensesPaise: Long = 0L,
  val operatingExpensesPaise: Long = 0L,
  val nonInventoryPurchaseChargesPaise: Long = 0L,
  val grossProfitPaise: Long = 0L,
  val recognizedCogsPaise: Long = 0L,
  val salesAdjustmentDeltaPaise: Long = 0L,
  val purchaseCapitalizedChargesPaise: Long = 0L,
  val purchaseAdjustmentDeltaPaise: Long = 0L,

  // Separate Refund Information (executed cash vs pending liability/receivable)
  val customerRefundsPaidPaise: Long = 0L,
  val supplierRefundsReceivedPaise: Long = 0L,
  val pendingCustomerRefundsPaise: Long = 0L,
  val pendingSupplierRefundsPaise: Long = 0L,

  // Live Outstanding Balances (independent of selected Dashboard period)
  val totalReceivablesPaise: Long = 0L,
  val totalPayablesPaise: Long = 0L,
  val totalCustomerAdvancesPaise: Long = 0L,
  val totalSupplierAdvancesPaise: Long = 0L,
  val archivedReceivablesPaise: Long = 0L,
  val archivedPayablesPaise: Long = 0L,
  val archivedCustomerAdvancesPaise: Long = 0L,
  val archivedSupplierAdvancesPaise: Long = 0L,

  // Alerts, Activity, and Audit Disclosures
  val alerts: DashboardAlertsSummary = DashboardAlertsSummary(),
  val recentActivity: List<DashboardActivityItem> = emptyList(),
  val legacyLimitations: LegacyDataLimitations = LegacyDataLimitations(),
  val authoritativeReport: AuthoritativePeriodReport? = null,

  // Master directory & backward-compatible properties preserved for existing screens/tests
  val productCount: Int = 0,
  val supplierCount: Int = 0,
  val customerCount: Int = 0,
  val todaySalesPaise: Long = 0L,
  val todaySalesCount: Int = 0,
  val todayPurchasesPaise: Long = 0L,
  val sellableStockValuePaise: Long = 0L,
  val expiredStockValuePaise: Long = 0L,
  val lowStockCount: Int = 0,
  val expiringBatchCount: Int = 0
)

private data class DashboardMasterBundle(
  val productCount: Int,
  val supplierCount: Int,
  val customerCount: Int,
  val activeProducts: List<Product>,
  val allProducts: List<Product>,
  val businessName: String
)

private data class DashboardPartiesBundle(
  val allCustomers: List<Customer>,
  val allSuppliers: List<Supplier>,
  val archivedCustomerIds: Set<Long>,
  val archivedSupplierIds: Set<Long>,
  val totalCustomerAdvancesPaise: Long,
  val archivedCustomerAdvancesPaise: Long,
  val totalSupplierAdvancesPaise: Long,
  val archivedSupplierAdvancesPaise: Long
)

private data class DashboardSalesAndExpensesBundle(
  val sales: List<SalesInvoice>,
  val salesItems: List<SalesInvoiceItem>,
  val expenses: List<Expense>,
  val salesReturns: List<SalesReturn>,
  val salesReturnItems: List<SalesReturnItem>
)

private data class DashboardPurchasesAndStockBundle(
  val purchases: List<PurchaseInvoice>,
  val purchaseItems: List<PurchaseInvoiceItem>,
  val purchaseReturns: List<PurchaseReturn>,
  val stockedBatches: List<ProductBatch>,
  val allBatches: List<ProductBatch>,
  val recentMovements: List<StockMovement>
)

private data class DashboardAccountingBundle(
  val subledgerEntries: List<SubledgerEntry>,
  val baselines: List<FinancialInvoiceBaseline>,
  val adjustmentEvents: List<FinancialAdjustmentEvent>,
  val refunds: List<RefundRecord>
)

private data class DashboardControlState(
  val dateFilter: DashboardDateFilter,
  val refreshNonce: Long
)

class DashboardViewModel(
  private val productRepository: ProductRepository,
  private val supplierRepository: SupplierRepository,
  private val customerRepository: CustomerRepository,
  private val subledgerRepository: SubledgerRepository,
  private val salesRepository: SalesRepository,
  private val purchaseRepository: PurchaseRepository,
  private val inventoryRepository: InventoryRepository,
  private val expenseRepository: ExpenseRepository? = null,
  private val returnRepository: ReturnRepository? = null,
  private val lifecycleRepository: InvoiceLifecycleRepository? = null,
  private val refundRepository: RefundRepository? = null,
  private val settingsRepository: SettingsRepository? = null,
  private val clockMillis: () -> Long = { System.currentTimeMillis() },
  private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() },
  private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {

  private val _selectedDateFilter = MutableStateFlow(DashboardDateFilter.TODAY)
  val selectedDateFilter: StateFlow<DashboardDateFilter> = _selectedDateFilter.asStateFlow()

  private val _refreshNonce = MutableStateFlow(0L)
  private val _isRefreshing = MutableStateFlow(false)
  private val _retryToken = MutableStateFlow(0)

  private fun buildDashboardStream(): Flow<DashboardUiState> {
    val masterFlow = combine(
      productRepository.activeProductCount,
      supplierRepository.activeSupplierCount,
      customerRepository.activeCustomerCount,
      productRepository.allProductsIncludingArchived,
      settingsRepository?.getSetting("business_name", "IceTrack Wholesale") ?: flowOf("IceTrack Wholesale")
    ) { prodCount, supCount, custCount, allProducts, bizName ->
      DashboardMasterBundle(
        productCount = prodCount,
        supplierCount = supCount,
        customerCount = custCount,
        activeProducts = allProducts.filter { it.isActive },
        allProducts = allProducts,
        businessName = bizName.ifBlank { "IceTrack Wholesale" }
      )
    }

    val partiesFlow = combine(
      customerRepository.allCustomersIncludingArchived,
      supplierRepository.allSuppliersIncludingArchived,
      subledgerRepository.getAllActiveAllocationsByPartyType(PartyType.CUSTOMER),
      subledgerRepository.getAllActiveAllocationsByPartyType(PartyType.SUPPLIER)
    ) { allCusts, allSups, custAllocs, supAllocs ->
      val archivedCustIds = allCusts.filter { !it.isActive }.map { it.id }.toSet()
      val archivedSupIds = allSups.filter { !it.isActive }.map { it.id }.toSet()

      val activeCustAdv = custAllocs.filter { !it.isReversed && it.allocationType == PaymentAllocationType.ADVANCE }
      val activeSupAdv = supAllocs.filter { !it.isReversed && it.allocationType == PaymentAllocationType.ADVANCE }

      DashboardPartiesBundle(
        allCustomers = allCusts,
        allSuppliers = allSups,
        archivedCustomerIds = archivedCustIds,
        archivedSupplierIds = archivedSupIds,
        totalCustomerAdvancesPaise = sumExact(activeCustAdv.map { it.allocatedAmountPaise }),
        archivedCustomerAdvancesPaise = sumExact(activeCustAdv.filter { it.partyId in archivedCustIds }.map { it.allocatedAmountPaise }),
        totalSupplierAdvancesPaise = sumExact(activeSupAdv.map { it.allocatedAmountPaise }),
        archivedSupplierAdvancesPaise = sumExact(activeSupAdv.filter { it.partyId in archivedSupIds }.map { it.allocatedAmountPaise })
      )
    }

    val salesAndExpensesFlow = combine(
      salesRepository.allSales,
      salesRepository.allSalesItems,
      expenseRepository?.allExpenses ?: flowOf(emptyList()),
      returnRepository?.allSalesReturns ?: flowOf(emptyList()),
      returnRepository?.allSalesReturnItems ?: flowOf(emptyList())
    ) { sales, salesItems, expenses, salesReturns, salesReturnItems ->
      DashboardSalesAndExpensesBundle(sales, salesItems, expenses, salesReturns, salesReturnItems)
    }

    val purchasesAndStockFlow = combine(
      combine(
        purchaseRepository.allPurchases,
        purchaseRepository.allPurchaseItems,
        returnRepository?.allPurchaseReturns ?: flowOf(emptyList())
      ) { purchases, purchaseItems, purchaseReturns ->
        Triple(purchases, purchaseItems, purchaseReturns)
      },
      combine(
        inventoryRepository.allStockedBatches,
        inventoryRepository.allBatchesIncludingInactive,
        inventoryRepository.recentMovements
      ) { stocked, allBatches, movements ->
        Triple(stocked, allBatches, movements)
      }
    ) { (purchases, purchaseItems, purchaseReturns), (stocked, allBatches, movements) ->
      DashboardPurchasesAndStockBundle(
        purchases = purchases,
        purchaseItems = purchaseItems,
        purchaseReturns = purchaseReturns,
        stockedBatches = stocked,
        allBatches = allBatches,
        recentMovements = movements
      )
    }

    val accountingFlow = combine(
      subledgerRepository.allEntries,
      lifecycleRepository?.allBaselines ?: flowOf(emptyList()),
      lifecycleRepository?.allAdjustmentEvents ?: flowOf(emptyList()),
      refundRepository?.allRefunds ?: flowOf(emptyList())
    ) { entries, baselines, events, refunds ->
      DashboardAccountingBundle(entries, baselines, events, refunds)
    }

    val controlFlow = combine(
      _selectedDateFilter,
      _refreshNonce
    ) { filter, nonce ->
      DashboardControlState(filter, nonce)
    }

    val dataBundleFlow = combine(
      masterFlow,
      partiesFlow,
      salesAndExpensesFlow,
      purchasesAndStockFlow,
      accountingFlow
    ) { master, parties, salesExp, purStock, accounting ->
      DashboardDataSnapshot(master, parties, salesExp, purStock, accounting)
    }

    val computedFlow = combine(dataBundleFlow, controlFlow) { snapshot, control ->
      computeDashboardState(
        snapshot = snapshot,
        dateFilter = control.dateFilter,
        nowMillis = clockMillis(),
        timeZone = timeZoneProvider()
      )
    }
      .flowOn(computeDispatcher)
      .onEach { _isRefreshing.value = false }
      .catch { throwable ->
        if (throwable is CancellationException) throw throwable
        _isRefreshing.value = false
        val safeMsg = when (throwable) {
          is ArithmeticException -> "Financial calculation overflow detected. Please verify recorded amounts."
          else -> "Unable to load business overview right now. Tap Retry to try again."
        }
        emit(
          DashboardUiState(
            loadState = DashboardLoadState.ERROR,
            isRefreshing = false,
            errorMessage = safeMsg,
            selectedDateFilter = _selectedDateFilter.value
          )
        )
      }

    return combine(computedFlow, _isRefreshing) { state, refreshing ->
      state.copy(isRefreshing = refreshing)
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<DashboardUiState> = _retryToken
    .flatMapLatest { buildDashboardStream() }
    .stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5000),
      initialValue = DashboardUiState(loadState = DashboardLoadState.LOADING)
    )

  fun setDateFilter(filter: DashboardDateFilter) {
    if (_selectedDateFilter.value != filter) {
      _selectedDateFilter.value = filter
    }
  }

  fun refreshNow(showRefreshingIndicator: Boolean = false) {
    if (showRefreshingIndicator) {
      _isRefreshing.value = true
    }
    if (uiState.value.loadState == DashboardLoadState.ERROR) {
      _retryToken.value = _retryToken.value + 1
    } else {
      _refreshNonce.value = _refreshNonce.value + 1L
    }
  }

  private data class DashboardDataSnapshot(
    val master: DashboardMasterBundle,
    val parties: DashboardPartiesBundle,
    val salesExp: DashboardSalesAndExpensesBundle,
    val purStock: DashboardPurchasesAndStockBundle,
    val accounting: DashboardAccountingBundle
  )

  private fun computeDashboardState(
    snapshot: DashboardDataSnapshot,
    dateFilter: DashboardDateFilter,
    nowMillis: Long,
    timeZone: TimeZone
  ): DashboardUiState {
    val master = snapshot.master
    val parties = snapshot.parties
    val salesExp = snapshot.salesExp
    val purStock = snapshot.purStock
    val accounting = snapshot.accounting

    val dateWindow = BusinessReportEngine.computeDateWindow(
      range = dateFilter.rangeKey,
      nowMillis = nowMillis,
      timeZone = timeZone
    )

    val customerNamesById = parties.allCustomers.associate {
      it.id to if (it.isActive) it.shopName else "${it.shopName} (Archived)"
    }
    val supplierNamesById = parties.allSuppliers.associate {
      it.id to if (it.isActive) it.name else "${it.name} (Archived)"
    }
    val productNamesById = master.allProducts.associate { it.id to it.name }

    val authoritativeReport = BusinessReportEngine.calculateAuthoritativePeriodReport(
      baselines = accounting.baselines,
      adjustmentEvents = accounting.adjustmentEvents,
      salesInvoices = salesExp.sales,
      salesItems = salesExp.salesItems,
      purchaseInvoices = purStock.purchases,
      purchaseItems = purStock.purchaseItems,
      expenses = salesExp.expenses,
      salesReturns = salesExp.salesReturns,
      salesReturnItems = salesExp.salesReturnItems,
      purchaseReturns = purStock.purchaseReturns,
      subledgerEntries = accounting.subledgerEntries,
      refundRecords = accounting.refunds,
      batches = purStock.allBatches,
      customerNames = customerNamesById,
      supplierNames = supplierNamesById,
      dateWindow = dateWindow,
      nowMillis = nowMillis
    )

    // Live Outstanding Balances (independent of Dashboard period; includes archived parties; never nets across parties)
    val activeEntries = accounting.subledgerEntries.filter { !it.isReversed }
    val customerEntriesByParty = activeEntries
      .filter { it.partyType == PartyType.CUSTOMER }
      .groupBy { it.partyId }
    var totalReceivables = 0L
    var archivedReceivables = 0L
    customerEntriesByParty.forEach { (custId, partyEntries) ->
      val bal = SubledgerCalculationEngine.calculateCustomerBalance(partyEntries).coerceAtLeast(0L)
      totalReceivables = Math.addExact(totalReceivables, bal)
      if (custId in parties.archivedCustomerIds) {
        archivedReceivables = Math.addExact(archivedReceivables, bal)
      }
    }

    val supplierEntriesByParty = activeEntries
      .filter { it.partyType == PartyType.SUPPLIER }
      .groupBy { it.partyId }
    var totalPayables = 0L
    var archivedPayables = 0L
    supplierEntriesByParty.forEach { (supId, partyEntries) ->
      val bal = SubledgerCalculationEngine.calculateSupplierBalance(partyEntries).coerceAtLeast(0L)
      totalPayables = Math.addExact(totalPayables, bal)
      if (supId in parties.archivedSupplierIds) {
        archivedPayables = Math.addExact(archivedPayables, bal)
      }
    }

    // Inventory & Overdue Alerts
    val valuation = FefoInventoryEngine.calculateInventoryValuation(purStock.stockedBatches, nowMillis)
    val lowStockCount = FefoInventoryEngine.computeLowStockCount(master.activeProducts, purStock.stockedBatches, nowMillis)
    val expiringBatches = FefoInventoryEngine.getExpiringBatches(purStock.stockedBatches, 7, nowMillis)
    val expiredBatches = FefoInventoryEngine.getExpiredBatches(purStock.stockedBatches, nowMillis)
    val expiredPiecesCount = expiredBatches.sumOf { it.currentQuantityPieces }

    val overdueCustomerInvoices = salesExp.sales.filter { inv ->
      inv.invoiceStatus == InvoiceStatus.ACTIVE &&
        inv.paymentStatus != PaymentStatus.PAID &&
        inv.balanceDuePaise > 0L &&
        PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, nowMillis)
    }
    val overdueSupplierBills = purStock.purchases.filter { inv ->
      inv.invoiceStatus == InvoiceStatus.ACTIVE &&
        inv.paymentStatus != PaymentStatus.PAID &&
        inv.balanceDuePaise > 0L &&
        PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, nowMillis)
    }

    val alerts = DashboardAlertsSummary(
      lowStockCount = lowStockCount,
      expiringBatchCount = expiringBatches.size,
      expiredBatchCount = expiredBatches.size,
      expiredPiecesCount = expiredPiecesCount,
      overdueCustomerInvoiceCount = overdueCustomerInvoices.size,
      overdueCustomerAmountPaise = sumExact(overdueCustomerInvoices.map { it.balanceDuePaise }),
      overdueSupplierBillCount = overdueSupplierBills.size,
      overdueSupplierAmountPaise = sumExact(overdueSupplierBills.map { it.balanceDuePaise })
    )

    val recentActivity = buildRecentActivity(
      sales = salesExp.sales,
      purchases = purStock.purchases,
      subledgerEntries = accounting.subledgerEntries,
      expenses = salesExp.expenses,
      salesReturns = salesExp.salesReturns,
      purchaseReturns = purStock.purchaseReturns,
      refunds = accounting.refunds,
      adjustmentEvents = accounting.adjustmentEvents,
      stockMovements = purStock.recentMovements,
      customerNames = customerNamesById,
      supplierNames = supplierNamesById,
      productNames = productNamesById
    )

    val isDatabaseEmpty = master.allProducts.isEmpty() &&
      parties.allCustomers.isEmpty() &&
      parties.allSuppliers.isEmpty() &&
      salesExp.sales.isEmpty() &&
      purStock.purchases.isEmpty() &&
      salesExp.expenses.none { it.deletedAt == null } &&
      accounting.subledgerEntries.isEmpty() &&
      purStock.allBatches.isEmpty() &&
      purStock.recentMovements.isEmpty() &&
      accounting.refunds.isEmpty() &&
      salesExp.salesReturns.isEmpty() &&
      purStock.purchaseReturns.isEmpty() &&
      accounting.adjustmentEvents.isEmpty()

    val profitLoss = authoritativeReport.profitLoss
    val purchaseSummary = authoritativeReport.purchaseSummary
    val cashFlow = authoritativeReport.cashFlow

    val todaySalesCountForCompatibility = if (dateFilter == DashboardDateFilter.TODAY) {
      BusinessReportEngine.filterSalesByDateWindow(salesExp.sales, dateWindow).size
    } else {
      val todayWindow = BusinessReportEngine.computeDateWindow(DashboardDateFilter.TODAY.rangeKey, nowMillis, timeZone)
      BusinessReportEngine.filterSalesByDateWindow(salesExp.sales, todayWindow).size
    }

    return DashboardUiState(
      loadState = if (isDatabaseEmpty) DashboardLoadState.EMPTY else DashboardLoadState.LOADED,
      isRefreshing = false,
      errorMessage = null,
      selectedDateFilter = dateFilter,
      dateWindow = dateWindow,
      businessName = master.businessName,
      lastUpdatedMillis = nowMillis,
      totalSalesPaise = profitLoss.totalSalesRevenuePaise,
      totalPurchasesPaise = purchaseSummary.netPurchasesPaise,
      moneyReceivedPaise = cashFlow.customerCashReceiptsPaise,
      paidToSuppliersPaise = cashFlow.supplierCashPaymentsPaise,
      totalExpensesPaise = profitLoss.totalAllExpensesPaise,
      operatingExpensesPaise = profitLoss.totalOperatingExpensesPaise,
      nonInventoryPurchaseChargesPaise = profitLoss.nonInventoryPurchaseChargesPaise,
      grossProfitPaise = profitLoss.grossProfitPaise,
      recognizedCogsPaise = profitLoss.totalCogsPaise,
      salesAdjustmentDeltaPaise = profitLoss.salesAdjustmentDeltaPaise,
      purchaseCapitalizedChargesPaise = purchaseSummary.capitalizedChargesPaise,
      purchaseAdjustmentDeltaPaise = purchaseSummary.purchaseAdjustmentDeltaPaise,
      customerRefundsPaidPaise = cashFlow.customerRefundsPaidPaise,
      supplierRefundsReceivedPaise = cashFlow.supplierRefundsCollectedPaise,
      pendingCustomerRefundsPaise = cashFlow.pendingCustomerRefundsPaise,
      pendingSupplierRefundsPaise = cashFlow.pendingSupplierRefundsPaise,
      totalReceivablesPaise = totalReceivables,
      totalPayablesPaise = totalPayables,
      totalCustomerAdvancesPaise = parties.totalCustomerAdvancesPaise,
      totalSupplierAdvancesPaise = parties.totalSupplierAdvancesPaise,
      archivedReceivablesPaise = archivedReceivables,
      archivedPayablesPaise = archivedPayables,
      archivedCustomerAdvancesPaise = parties.archivedCustomerAdvancesPaise,
      archivedSupplierAdvancesPaise = parties.archivedSupplierAdvancesPaise,
      alerts = alerts,
      recentActivity = recentActivity,
      legacyLimitations = authoritativeReport.legacyLimitations,
      authoritativeReport = authoritativeReport,
      productCount = master.productCount,
      supplierCount = master.supplierCount,
      customerCount = master.customerCount,
      todaySalesPaise = profitLoss.totalSalesRevenuePaise,
      todaySalesCount = todaySalesCountForCompatibility,
      todayPurchasesPaise = purchaseSummary.netPurchasesPaise,
      sellableStockValuePaise = valuation.sellableValuePaise,
      expiredStockValuePaise = valuation.expiredValuePaise,
      lowStockCount = lowStockCount,
      expiringBatchCount = expiringBatches.size
    )
  }

  companion object {
    private val INVOICE_TIME_PAYMENT_REFS = setOf("SALES_PAYMENT", "PURCHASE_PAYMENT")
    private val MANUAL_STOCK_MOVEMENT_TYPES = setOf(
      StockMovementType.STOCK_ADJUSTMENT,
      StockMovementType.WASTAGE_EXPIRED
    )
    private val EDIT_OR_CANCEL_EVENT_TYPES = setOf(
      FinancialAdjustmentEventType.SALES_INVOICE_EDIT,
      FinancialAdjustmentEventType.SALES_INVOICE_CANCEL,
      FinancialAdjustmentEventType.PURCHASE_INVOICE_EDIT,
      FinancialAdjustmentEventType.PURCHASE_INVOICE_CANCEL
    )

    private fun sumExact(values: Iterable<Long>): Long {
      var total = 0L
      for (value in values) {
        total = Math.addExact(total, value)
      }
      return total
    }

    /**
     * Builds the top 5 most recent genuine business transactions with deterministic sorting
     * and zero duplicate entries across multi-table writes of the same logical operation.
     */
    fun buildRecentActivity(
      sales: List<SalesInvoice>,
      purchases: List<PurchaseInvoice>,
      subledgerEntries: List<SubledgerEntry>,
      expenses: List<Expense>,
      salesReturns: List<SalesReturn>,
      purchaseReturns: List<PurchaseReturn>,
      refunds: List<RefundRecord>,
      adjustmentEvents: List<FinancialAdjustmentEvent>,
      stockMovements: List<StockMovement>,
      customerNames: Map<Long, String>,
      supplierNames: Map<Long, String>,
      productNames: Map<Long, String>,
      limit: Int = 5
    ): List<DashboardActivityItem> {
      val items = ArrayList<DashboardActivityItem>()

      // 1. Sales invoices
      sales.forEach { inv ->
        val partyName = inv.partyNameSnapshot.ifBlank { customerNames[inv.customerId] ?: "Customer #${inv.customerId}" }
        val statusSuffix = if (inv.invoiceStatus == InvoiceStatus.CANCELLED) "Cancelled" else inv.paymentStatus.displayName
        items.add(
          DashboardActivityItem(
            stableId = "SALE:${inv.id}",
            kind = DashboardActivityKind.SALE,
            title = "Sale #${inv.invoiceNumber}",
            subtitle = "$partyName · $statusSuffix",
            amountPaise = inv.totalAmountPaise,
            timestampMillis = inv.invoiceDate,
            createdAtMillis = inv.createdAt,
            isPositiveImpact = true
          )
        )
      }

      // 2. Purchase invoices
      purchases.forEach { inv ->
        val partyName = inv.partyNameSnapshot.ifBlank { supplierNames[inv.supplierId] ?: "Supplier #${inv.supplierId}" }
        val statusSuffix = if (inv.invoiceStatus == InvoiceStatus.CANCELLED) "Cancelled" else inv.paymentStatus.displayName
        items.add(
          DashboardActivityItem(
            stableId = "PURCHASE:${inv.id}",
            kind = DashboardActivityKind.PURCHASE,
            title = "Purchase #${inv.invoiceNumber}",
            subtitle = "$partyName · $statusSuffix",
            amountPaise = inv.totalAmountPaise,
            timestampMillis = inv.invoiceDate,
            createdAtMillis = inv.createdAt,
            isPositiveImpact = false
          )
        )
      }

      // 3 & 4. Standalone customer receipts & supplier payments (excluding invoice-time payment rows to prevent duplicates)
      // 5. Payment reversals (emitted at reversedAt for any reversed payment entry)
      subledgerEntries.forEach { entry ->
        if (entry.entryType != SubledgerEntryType.PAYMENT) return@forEach
        val isStandalone = entry.referenceType !in INVOICE_TIME_PAYMENT_REFS
        when (entry.partyType) {
          PartyType.CUSTOMER -> {
            val partyName = customerNames[entry.partyId] ?: "Customer #${entry.partyId}"
            if (isStandalone && entry.creditPaise > 0L) {
              items.add(
                DashboardActivityItem(
                  stableId = "CUST_PAY:${entry.id}",
                  kind = DashboardActivityKind.CUSTOMER_RECEIPT,
                  title = "Money Received",
                  subtitle = "$partyName · ${entry.notes.ifBlank { "Customer payment" }}",
                  amountPaise = entry.creditPaise,
                  timestampMillis = entry.entryDate,
                  createdAtMillis = entry.createdAt,
                  isPositiveImpact = true
                )
              )
            }
            if (entry.isReversed && entry.reversedAt != null && entry.creditPaise > 0L) {
              items.add(
                DashboardActivityItem(
                  stableId = "PAY_REV:${entry.id}",
                  kind = DashboardActivityKind.PAYMENT_REVERSAL,
                  title = "Receipt Reversed",
                  subtitle = "$partyName · ${entry.reversalReason?.ifBlank { "Reversed payment" } ?: "Reversed payment"}",
                  amountPaise = -entry.creditPaise,
                  timestampMillis = entry.reversedAt,
                  createdAtMillis = entry.reversedAt,
                  isPositiveImpact = false
                )
              )
            }
          }
          PartyType.SUPPLIER -> {
            val partyName = supplierNames[entry.partyId] ?: "Supplier #${entry.partyId}"
            if (isStandalone && entry.debitPaise > 0L) {
              items.add(
                DashboardActivityItem(
                  stableId = "SUP_PAY:${entry.id}",
                  kind = DashboardActivityKind.SUPPLIER_PAYMENT,
                  title = "Paid to Supplier",
                  subtitle = "$partyName · ${entry.notes.ifBlank { "Supplier payment" }}",
                  amountPaise = -entry.debitPaise,
                  timestampMillis = entry.entryDate,
                  createdAtMillis = entry.createdAt,
                  isPositiveImpact = false
                )
              )
            }
            if (entry.isReversed && entry.reversedAt != null && entry.debitPaise > 0L) {
              items.add(
                DashboardActivityItem(
                  stableId = "PAY_REV:${entry.id}",
                  kind = DashboardActivityKind.PAYMENT_REVERSAL,
                  title = "Supplier Payment Reversed",
                  subtitle = "$partyName · ${entry.reversalReason?.ifBlank { "Reversed payment" } ?: "Reversed payment"}",
                  amountPaise = entry.debitPaise,
                  timestampMillis = entry.reversedAt,
                  createdAtMillis = entry.reversedAt,
                  isPositiveImpact = true
                )
              )
            }
          }
        }
      }

      // 6. Operating expenses
      expenses.filter { it.deletedAt == null }.forEach { exp ->
        items.add(
          DashboardActivityItem(
            stableId = "EXPENSE:${exp.id}",
            kind = DashboardActivityKind.EXPENSE,
            title = exp.category.displayName,
            subtitle = exp.notes.ifBlank { exp.paymentMethod.displayName },
            amountPaise = -exp.amountPaise,
            timestampMillis = exp.expenseDate,
            createdAtMillis = exp.createdAt,
            isPositiveImpact = false
          )
        )
      }

      // 7. Sales returns
      salesReturns.forEach { ret ->
        val partyName = customerNames[ret.customerId] ?: "Customer #${ret.customerId}"
        items.add(
          DashboardActivityItem(
            stableId = "SALE_RET:${ret.id}",
            kind = DashboardActivityKind.SALES_RETURN,
            title = "Sales Return #${ret.returnNumber}",
            subtitle = "$partyName · ${ret.reason.ifBlank { ret.settlementType.displayName }}",
            amountPaise = -ret.totalReturnAmountPaise,
            timestampMillis = ret.returnDate,
            createdAtMillis = ret.createdAt,
            isPositiveImpact = false
          )
        )
      }

      // 8. Purchase returns
      purchaseReturns.forEach { ret ->
        val partyName = supplierNames[ret.supplierId] ?: "Supplier #${ret.supplierId}"
        items.add(
          DashboardActivityItem(
            stableId = "PUR_RET:${ret.id}",
            kind = DashboardActivityKind.PURCHASE_RETURN,
            title = "Purchase Return #${ret.returnNumber}",
            subtitle = "$partyName · ${ret.reason.ifBlank { ret.settlementType.displayName }}",
            amountPaise = ret.totalReturnAmountPaise,
            timestampMillis = ret.returnDate,
            createdAtMillis = ret.createdAt,
            isPositiveImpact = true
          )
        )
      }

      // 9. Executed refunds only (pending refunds are liabilities/receivables, not executed cash activity)
      refunds
        .filter { it.executionStatus == RefundExecutionStatus.PAYOUT_EXECUTED && it.amountPaise > 0L }
        .forEach { refund ->
          val isCustomer = refund.partyType == PartyType.CUSTOMER
          val partyName = if (isCustomer) {
            customerNames[refund.partyId] ?: "Customer #${refund.partyId}"
          } else {
            supplierNames[refund.partyId] ?: "Supplier #${refund.partyId}"
          }
          items.add(
            DashboardActivityItem(
              stableId = "REFUND:${refund.id}",
              kind = if (isCustomer) DashboardActivityKind.CUSTOMER_REFUND else DashboardActivityKind.SUPPLIER_REFUND,
              title = if (isCustomer) "Customer Refund Paid" else "Supplier Refund Received",
              subtitle = "$partyName · ${refund.paymentMethod.displayName}",
              amountPaise = if (isCustomer) -refund.amountPaise else refund.amountPaise,
              timestampMillis = refund.executedAt ?: refund.recordedAt,
              createdAtMillis = refund.recordedAt,
              isPositiveImpact = !isCustomer
            )
          )
        }

      // 10. Invoice edits and cancellations (distinct from returns & payment reversals)
      adjustmentEvents
        .filter { it.eventType in EDIT_OR_CANCEL_EVENT_TYPES }
        .forEach { ev ->
          val partyName = when (ev.relatedPartyType) {
            PartyType.CUSTOMER -> ev.relatedPartyId?.let { customerNames[it] } ?: "Customer"
            PartyType.SUPPLIER -> ev.relatedPartyId?.let { supplierNames[it] } ?: "Supplier"
            null -> ""
          }
          val isSale = ev.eventType == FinancialAdjustmentEventType.SALES_INVOICE_EDIT ||
            ev.eventType == FinancialAdjustmentEventType.SALES_INVOICE_CANCEL
          val amount = if (isSale) ev.revenueDeltaPaise else ev.purchaseDeltaPaise
          val label = when (ev.eventType) {
            FinancialAdjustmentEventType.SALES_INVOICE_EDIT -> "Sale Edited"
            FinancialAdjustmentEventType.SALES_INVOICE_CANCEL -> "Sale Cancelled"
            FinancialAdjustmentEventType.PURCHASE_INVOICE_EDIT -> "Purchase Edited"
            FinancialAdjustmentEventType.PURCHASE_INVOICE_CANCEL -> "Purchase Cancelled"
            else -> ev.eventType.displayName
          }
          items.add(
            DashboardActivityItem(
              stableId = "ADJ:${ev.id}",
              kind = DashboardActivityKind.INVOICE_ADJUSTMENT,
              title = label,
              subtitle = listOfNotNull(
                partyName.takeIf { it.isNotBlank() },
                ev.reason.takeIf { it.isNotBlank() }
              ).joinToString(" · "),
              amountPaise = amount,
              timestampMillis = ev.effectiveDate,
              createdAtMillis = ev.createdAt,
              isPositiveImpact = amount >= 0L
            )
          )
        }

      // 11. Manual stock adjustments & expired wastage (excludes automated sale/purchase/return movements)
      stockMovements
        .filter { it.movementType in MANUAL_STOCK_MOVEMENT_TYPES }
        .forEach { mv ->
          val productName = productNames[mv.productId] ?: "Product #${mv.productId}"
          val qtyPrefix = if (mv.quantityPieces > 0) "+" else ""
          items.add(
            DashboardActivityItem(
              stableId = "STOCK_ADJ:${mv.id}",
              kind = DashboardActivityKind.STOCK_ADJUSTMENT,
              title = mv.movementType.displayName,
              subtitle = listOfNotNull(
                productName,
                mv.notes.takeIf { it.isNotBlank() }
              ).joinToString(" · "),
              amountPaise = null,
              quantityLabel = "$qtyPrefix${mv.quantityPieces} pcs",
              timestampMillis = mv.movementDate,
              createdAtMillis = mv.createdAt,
              isPositiveImpact = mv.quantityPieces > 0
            )
          )
        }

      return items
        .distinctBy { it.stableId }
        .sortedWith(
          compareByDescending<DashboardActivityItem> { it.timestampMillis }
            .thenByDescending { it.createdAtMillis }
            .thenByDescending { it.stableId }
        )
        .take(limit)
    }
  }

  class Factory(
    private val productRepository: ProductRepository,
    private val supplierRepository: SupplierRepository,
    private val customerRepository: CustomerRepository,
    private val subledgerRepository: SubledgerRepository,
    private val salesRepository: SalesRepository,
    private val purchaseRepository: PurchaseRepository,
    private val inventoryRepository: InventoryRepository,
    private val expenseRepository: ExpenseRepository? = null,
    private val returnRepository: ReturnRepository? = null,
    private val lifecycleRepository: InvoiceLifecycleRepository? = null,
    private val refundRepository: RefundRepository? = null,
    private val settingsRepository: SettingsRepository? = null,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() }
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return DashboardViewModel(
        productRepository = productRepository,
        supplierRepository = supplierRepository,
        customerRepository = customerRepository,
        subledgerRepository = subledgerRepository,
        salesRepository = salesRepository,
        purchaseRepository = purchaseRepository,
        inventoryRepository = inventoryRepository,
        expenseRepository = expenseRepository,
        returnRepository = returnRepository,
        lifecycleRepository = lifecycleRepository,
        refundRepository = refundRepository,
        settingsRepository = settingsRepository,
        clockMillis = clockMillis,
        timeZoneProvider = timeZoneProvider
      ) as T
    }
  }
}
