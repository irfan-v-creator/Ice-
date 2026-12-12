package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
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
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.engine.AdjustmentEventReportLine
import com.example.domain.engine.AuthoritativePeriodReport
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.CashFlowPeriodSummary
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.LegacyDataLimitations
import com.example.domain.engine.ProductSalesPerformance
import com.example.domain.engine.ProfitLossSummary
import com.example.domain.engine.PurchasePeriodSummary
import com.example.domain.engine.ShopSalesPerformance
import com.example.domain.engine.SupplierPurchaseSummary
import com.example.domain.model.Customer
import com.example.domain.model.Expense
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.PartyType
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.PurchaseReturn
import com.example.domain.model.RefundRecord
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SalesInvoiceItem
import com.example.domain.model.SalesReturn
import com.example.domain.model.SalesReturnItem
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.Supplier
import com.example.service.ExportDocumentService
import com.example.service.ExportFormat
import com.example.service.ExportResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TimeZone

enum class ReportExportType(val title: String) {
  PROFIT_LOSS("Profit & Loss Statement"),
  SALES("Sales Report"),
  PURCHASE("Purchase Report"),
  CUSTOMER_STATEMENT("Customer Account Statement"),
  SUPPLIER_STATEMENT("Supplier Account Statement"),
  INVENTORY_FEFO("Inventory & FEFO Report")
}

data class ReportsUiState(
  val selectedTab: Int = 0, // 0: P&L, 1: Sales, 2: Purchases, 3: Products, 4: Shops, 5: Exports
  val selectedDateRange: String = "ALL", // "ALL", "TODAY", "WEEK", "MONTH"
  val filterStartDateMillis: Long? = null,
  val filterEndDateMillis: Long? = null,
  val profitLossSummary: ProfitLossSummary = ProfitLossSummary(0, 0, 0, 0, 0, 0, 0),
  val authoritativeReport: AuthoritativePeriodReport? = null,
  val cashFlowSummary: CashFlowPeriodSummary = CashFlowPeriodSummary(),
  val purchasePeriodSummary: PurchasePeriodSummary = PurchasePeriodSummary(),
  val adjustmentEventLines: List<AdjustmentEventReportLine> = emptyList(),
  val legacyLimitations: LegacyDataLimitations = LegacyDataLimitations(),
  val productSales: List<ProductSalesPerformance> = emptyList(),
  val shopSales: List<ShopSalesPerformance> = emptyList(),
  val supplierPurchases: List<SupplierPurchaseSummary> = emptyList(),
  val salesInvoices: List<SalesInvoice> = emptyList(),
  val purchaseInvoices: List<PurchaseInvoice> = emptyList(),
  val products: List<Product> = emptyList(),
  val batches: List<ProductBatch> = emptyList(),
  val sellableStockValuePaise: Long = 0L,
  val expiredStockValuePaise: Long = 0L,
  val customers: List<Customer> = emptyList(),
  val suppliers: List<Supplier> = emptyList(),
  val expenses: List<Expense> = emptyList(),
  val subledgerEntries: List<SubledgerEntry> = emptyList(),
  val refundRecords: List<RefundRecord> = emptyList(),
  val selectedCustomerId: Long? = null,
  val selectedSupplierId: Long? = null,
  val isExporting: Boolean = false,
  val latestExport: ExportResult.Success? = null,
  val exportMessage: String? = null
)

class ReportsViewModel(
  private val salesRepo: SalesRepository,
  private val purchaseRepo: PurchaseRepository,
  private val productRepo: ProductRepository,
  private val customerRepo: CustomerRepository,
  private val supplierRepo: SupplierRepository,
  private val inventoryRepo: InventoryRepository,
  private val expenseRepo: ExpenseRepository,
  private val subledgerRepo: SubledgerRepository,
  private val returnRepo: ReturnRepository? = null,
  private val lifecycleRepo: InvoiceLifecycleRepository? = null,
  private val refundRepo: RefundRepository? = null,
  private val clockMillis: () -> Long = { System.currentTimeMillis() },
  private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() }
) : ViewModel() {

  private val _selectedTab = MutableStateFlow(0)
  val selectedTab = _selectedTab.asStateFlow()

  private val _dateRange = MutableStateFlow("ALL")
  val dateRange = _dateRange.asStateFlow()

  private val _selectedCustomerId = MutableStateFlow<Long?>(null)
  val selectedCustomerId = _selectedCustomerId.asStateFlow()

  private val _selectedSupplierId = MutableStateFlow<Long?>(null)
  val selectedSupplierId = _selectedSupplierId.asStateFlow()

  private val _isExporting = MutableStateFlow(false)
  private val _latestExport = MutableStateFlow<ExportResult.Success?>(null)
  private val _exportMessage = MutableStateFlow<String?>(null)
  val exportMessage = _exportMessage.asStateFlow()

  private data class ReportsSalesBundle(
    val sales: List<SalesInvoice>,
    val items: List<SalesInvoiceItem>,
    val expenses: List<Expense>,
    val salesReturns: List<SalesReturn>,
    val salesReturnItems: List<SalesReturnItem>
  )

  private data class ReportsCatalogBundle(
    val products: List<Product>,
    val batches: List<ProductBatch>,
    val purchases: List<PurchaseInvoice>,
    val purchaseItems: List<PurchaseInvoiceItem>,
    val purchaseReturns: List<PurchaseReturn>
  )

  private data class ReportsAccountingBundle(
    val customers: List<Customer>,
    val suppliers: List<Supplier>,
    val ledger: List<SubledgerEntry>,
    val baselines: List<FinancialInvoiceBaseline>,
    val adjustmentEvents: List<FinancialAdjustmentEvent>,
    val refunds: List<RefundRecord>
  )

  private val salesAndReturnsFlow = combine(
    salesRepo.allSales,
    salesRepo.allSalesItems,
    expenseRepo.allExpenses,
    returnRepo?.allSalesReturns ?: flowOf(emptyList()),
    returnRepo?.allSalesReturnItems ?: flowOf(emptyList())
  ) { sales, items, expenses, salesReturns, salesReturnItems ->
    ReportsSalesBundle(sales, items, expenses, salesReturns, salesReturnItems)
  }

  private val catalogAndPurchasesFlow = combine(
    productRepo.allProductsIncludingArchived,
    inventoryRepo.allBatchesIncludingInactive,
    purchaseRepo.allPurchases,
    purchaseRepo.allPurchaseItems,
    returnRepo?.allPurchaseReturns ?: flowOf(emptyList())
  ) { prods, allBatches, purchases, purchaseItems, purchaseReturns ->
    ReportsCatalogBundle(prods, allBatches, purchases, purchaseItems, purchaseReturns)
  }

  private val partiesAndLifecycleFlow = combine(
    combine(
      customerRepo.allCustomersIncludingArchived,
      supplierRepo.allSuppliersIncludingArchived,
      subledgerRepo.allEntries
    ) { custs, sups, ledger -> Triple(custs, sups, ledger) },
    combine(
      lifecycleRepo?.allBaselines ?: flowOf(emptyList()),
      lifecycleRepo?.allAdjustmentEvents ?: flowOf(emptyList()),
      refundRepo?.allRefunds ?: flowOf(emptyList())
    ) { baselines, events, refunds -> Triple(baselines, events, refunds) }
  ) { (custs, sups, ledger), (baselines, events, refunds) ->
    ReportsAccountingBundle(custs, sups, ledger, baselines, events, refunds)
  }

  val uiState: StateFlow<ReportsUiState> = combine(
    salesAndReturnsFlow,
    catalogAndPurchasesFlow,
    partiesAndLifecycleFlow,
    combine(_selectedTab, _dateRange, _selectedCustomerId, _selectedSupplierId) { tab, range, custId, supId ->
      listOf(tab, range, custId, supId)
    },
    combine(_isExporting, _latestExport, _exportMessage) { exporting, latest, msg ->
      Triple(exporting, latest, msg)
    }
  ) { salesBundle, catalogBundle, accountingBundle, navList, exportTuple ->
    val sales = salesBundle.sales
    val items = salesBundle.items
    val expenses = salesBundle.expenses
    val salesReturns = salesBundle.salesReturns
    val salesReturnItems = salesBundle.salesReturnItems

    val allProds = catalogBundle.products
    val allBatches = catalogBundle.batches
    val purchases = catalogBundle.purchases
    val purchaseItems = catalogBundle.purchaseItems
    val purchaseReturns = catalogBundle.purchaseReturns

    val allCusts = accountingBundle.customers
    val allSups = accountingBundle.suppliers
    val ledger = accountingBundle.ledger
    val baselines = accountingBundle.baselines
    val adjustmentEvents = accountingBundle.adjustmentEvents
    val refunds = accountingBundle.refunds

    val tab = navList[0] as Int
    val range = navList[1] as String
    val custId = navList[2] as Long?
    val supId = navList[3] as Long?
    val now = clockMillis()
    val timeZone = timeZoneProvider()

    val dateWindow = BusinessReportEngine.computeDateWindow(range, now, timeZone)
    val startDate = dateWindow.startMillis
    val endDate = dateWindow.endMillis

    // Use ALL batches (including deactivated & depleted) so historical COGS never disappears
    val batchCostMap = allBatches.associate { it.id to it.purchaseCostPerPiecePaise }
    // Current active stocked batches (isActive && qty > 0) for inventory valuation & FEFO batch report
    val stockedBatches = allBatches.filter { it.isActive && it.currentQuantityPieces > 0 }
    val invValuation = FefoInventoryEngine.calculateInventoryValuation(stockedBatches, now)

    val filteredSales = BusinessReportEngine.filterSalesByDateWindow(sales, dateWindow)
    val filteredSaleIds = filteredSales.map { it.id }.toSet()
    val filteredSalesItems = items.filter { it.salesInvoiceId in filteredSaleIds }
    val filteredReturnsInWindowIds = salesReturns
      .filter { BusinessReportEngine.isInWindow(it.returnDate, dateWindow) }
      .map { it.id }
      .toSet()
    val filteredSalesReturnItems = salesReturnItems.filter { it.salesReturnId in filteredReturnsInWindowIds }
    val filteredPurchases = BusinessReportEngine.filterPurchasesByDateWindow(purchases, dateWindow)

    // Keep all active entities + archived entities that still have financial/transaction/stock history
    val referencedProductIds = (items.map { it.productId } + stockedBatches.map { it.productId }).toSet()
    val relevantProducts = allProds.filter { it.isActive || it.id in referencedProductIds }

    val referencedCustomerIds = (
      sales.map { it.customerId } +
        salesReturns.map { it.customerId } +
        refunds.filter { it.partyType == PartyType.CUSTOMER }.map { it.partyId } +
        ledger.filter { !it.isReversed && it.partyType == PartyType.CUSTOMER }.map { it.partyId }
      ).toSet()
    val relevantCustomers = allCusts.filter {
      it.isActive || it.id in referencedCustomerIds || it.openingBalancePaise != 0L
    }

    val referencedSupplierIds = (
      purchases.map { it.supplierId } +
        purchaseReturns.map { it.supplierId } +
        refunds.filter { it.partyType == PartyType.SUPPLIER }.map { it.partyId } +
        ledger.filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }.map { it.partyId }
      ).toSet()
    val relevantSuppliers = allSups.filter {
      it.isActive || it.id in referencedSupplierIds || it.openingBalancePaise != 0L
    }

    val custMapWithArchive = relevantCustomers.associate {
      it.id to if (it.isActive) it.shopName else "${it.shopName} (Archived)"
    }
    val supMapWithArchive = relevantSuppliers.associate {
      it.id to if (it.isActive) it.name else "${it.name} (Archived)"
    }

    val authoritativeReport = BusinessReportEngine.calculateAuthoritativePeriodReport(
      baselines = baselines,
      adjustmentEvents = adjustmentEvents,
      salesInvoices = sales,
      salesItems = items,
      purchaseInvoices = purchases,
      purchaseItems = purchaseItems,
      expenses = expenses,
      salesReturns = salesReturns,
      salesReturnItems = salesReturnItems,
      purchaseReturns = purchaseReturns,
      subledgerEntries = ledger,
      refundRecords = refunds,
      batches = allBatches,
      customerNames = custMapWithArchive,
      supplierNames = supMapWithArchive,
      dateWindow = dateWindow,
      nowMillis = now
    )

    val prodSales = BusinessReportEngine.calculateProductSales(
      products = relevantProducts,
      salesItems = filteredSalesItems,
      batchCostMap = batchCostMap,
      salesReturnItemsInWindow = filteredSalesReturnItems
    )

    val shpSales = BusinessReportEngine.calculateShopSales(
      customers = custMapWithArchive,
      salesInvoices = filteredSales,
      subledgerEntries = ledger
    )

    val supPurchases = BusinessReportEngine.calculateSupplierPurchases(
      suppliers = supMapWithArchive,
      purchaseInvoices = filteredPurchases,
      subledgerEntries = ledger
    )

    ReportsUiState(
      selectedTab = tab,
      selectedDateRange = range,
      filterStartDateMillis = startDate,
      filterEndDateMillis = endDate,
      profitLossSummary = authoritativeReport.profitLoss,
      authoritativeReport = authoritativeReport,
      cashFlowSummary = authoritativeReport.cashFlow,
      purchasePeriodSummary = authoritativeReport.purchaseSummary,
      adjustmentEventLines = authoritativeReport.adjustmentLines,
      legacyLimitations = authoritativeReport.legacyLimitations,
      productSales = prodSales,
      shopSales = shpSales,
      supplierPurchases = supPurchases,
      salesInvoices = filteredSales,
      purchaseInvoices = filteredPurchases,
      products = relevantProducts,
      batches = stockedBatches,
      sellableStockValuePaise = invValuation.sellableValuePaise,
      expiredStockValuePaise = invValuation.expiredValuePaise,
      customers = relevantCustomers,
      suppliers = relevantSuppliers,
      expenses = expenses.filter { it.deletedAt == null },
      subledgerEntries = ledger,
      refundRecords = refunds,
      selectedCustomerId = custId,
      selectedSupplierId = supId,
      isExporting = exportTuple.first,
      latestExport = exportTuple.second,
      exportMessage = exportTuple.third
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = ReportsUiState()
  )

  fun setTab(tab: Int) {
    _selectedTab.value = tab
  }

  fun setDateRange(range: String) {
    _dateRange.value = range
  }

  fun selectCustomerForStatement(customerId: Long?) {
    _selectedCustomerId.value = customerId
  }

  fun selectSupplierForStatement(supplierId: Long?) {
    _selectedSupplierId.value = supplierId
  }

  fun dismissLatestExport() {
    _latestExport.value = null
  }

  fun generateExport(context: Context, type: ReportExportType, format: ExportFormat) {
    if (_isExporting.value) return
    val state = uiState.value
    val dateLabel = BusinessReportEngine.formatDateRangeLabel(state.selectedDateRange)
    val startDate = state.filterStartDateMillis
    val endDate = state.filterEndDateMillis
    val custMap = state.customers.associate {
      it.id to if (it.isActive) it.shopName else "${it.shopName} (Archived)"
    }
    val supMap = state.suppliers.associate {
      it.id to if (it.isActive) it.name else "${it.name} (Archived)"
    }
    val authReport = state.authoritativeReport

    viewModelScope.launch {
      _isExporting.value = true
      try {
        val result = withContext(Dispatchers.IO) {
          val file = when (type) {
            ReportExportType.PROFIT_LOSS -> when (format) {
              ExportFormat.CSV -> ExportDocumentService.exportProfitLossCsvFile(
                context = context,
                summary = state.profitLossSummary,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
              ExportFormat.XLSX -> ExportDocumentService.generateProfitLossXlsx(
                context = context,
                summary = state.profitLossSummary,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
              ExportFormat.PDF -> ExportDocumentService.generateProfitLossPdf(
                context = context,
                summary = state.profitLossSummary,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
            }
            ReportExportType.SALES -> when (format) {
              ExportFormat.CSV -> ExportDocumentService.exportSalesReportCsvFile(
                context = context,
                salesInvoices = state.salesInvoices,
                customers = custMap,
                productSales = state.productSales,
                shopSales = state.shopSales,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
              ExportFormat.XLSX -> ExportDocumentService.generateSalesReportXlsx(
                context = context,
                salesInvoices = state.salesInvoices,
                customers = custMap,
                productSales = state.productSales,
                shopSales = state.shopSales,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
              ExportFormat.PDF -> ExportDocumentService.generateSalesReportPdf(
                context = context,
                salesInvoices = state.salesInvoices,
                customers = custMap,
                productSales = state.productSales,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
            }
            ReportExportType.PURCHASE -> when (format) {
              ExportFormat.CSV -> ExportDocumentService.exportPurchaseReportCsvFile(
                context = context,
                purchases = state.purchaseInvoices,
                suppliers = supMap,
                supplierSummaries = state.supplierPurchases,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
              ExportFormat.XLSX -> ExportDocumentService.generatePurchaseReportXlsx(
                context = context,
                purchases = state.purchaseInvoices,
                suppliers = supMap,
                supplierSummaries = state.supplierPurchases,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
              ExportFormat.PDF -> ExportDocumentService.generatePurchaseReportPdf(
                context = context,
                purchases = state.purchaseInvoices,
                suppliers = supMap,
                dateFilter = dateLabel,
                authoritativeReport = authReport
              )
            }
            ReportExportType.CUSTOMER_STATEMENT -> {
              val selectedCust = state.selectedCustomerId?.let { id -> state.customers.find { it.id == id } }
              when (format) {
                ExportFormat.CSV -> ExportDocumentService.exportCustomerStatementCsvFile(
                  context = context,
                  customer = selectedCust,
                  entries = state.subledgerEntries,
                  allCustomers = state.customers,
                  startDate = startDate,
                  endDate = endDate,
                  periodLabel = dateLabel,
                  refundRecords = state.refundRecords
                )
                ExportFormat.XLSX -> ExportDocumentService.generateCustomerStatementXlsx(
                  context = context,
                  customer = selectedCust,
                  entries = state.subledgerEntries,
                  allCustomers = state.customers,
                  startDate = startDate,
                  endDate = endDate,
                  periodLabel = dateLabel,
                  refundRecords = state.refundRecords
                )
                ExportFormat.PDF -> ExportDocumentService.generateCustomerStatementPdf(
                  context = context,
                  customer = selectedCust,
                  entries = state.subledgerEntries,
                  allCustomers = state.customers,
                  startDate = startDate,
                  endDate = endDate,
                  periodLabel = dateLabel,
                  refundRecords = state.refundRecords
                )
              }
            }
            ReportExportType.SUPPLIER_STATEMENT -> {
              val selectedSup = state.selectedSupplierId?.let { id -> state.suppliers.find { it.id == id } }
              when (format) {
                ExportFormat.CSV -> ExportDocumentService.exportSupplierStatementCsvFile(
                  context = context,
                  supplier = selectedSup,
                  entries = state.subledgerEntries,
                  allSuppliers = state.suppliers,
                  startDate = startDate,
                  endDate = endDate,
                  periodLabel = dateLabel,
                  refundRecords = state.refundRecords
                )
                ExportFormat.XLSX -> ExportDocumentService.generateSupplierStatementXlsx(
                  context = context,
                  supplier = selectedSup,
                  entries = state.subledgerEntries,
                  allSuppliers = state.suppliers,
                  startDate = startDate,
                  endDate = endDate,
                  periodLabel = dateLabel,
                  refundRecords = state.refundRecords
                )
                ExportFormat.PDF -> ExportDocumentService.generateSupplierStatementPdf(
                  context = context,
                  supplier = selectedSup,
                  entries = state.subledgerEntries,
                  allSuppliers = state.suppliers,
                  startDate = startDate,
                  endDate = endDate,
                  periodLabel = dateLabel,
                  refundRecords = state.refundRecords
                )
              }
            }
            ReportExportType.INVENTORY_FEFO -> when (format) {
              ExportFormat.CSV -> ExportDocumentService.exportInventoryCsvFile(
                context = context,
                products = state.products,
                batches = state.batches,
                legacyLimitations = state.legacyLimitations
              )
              ExportFormat.XLSX -> ExportDocumentService.generateInventoryXlsx(
                context = context,
                products = state.products,
                batches = state.batches,
                legacyLimitations = state.legacyLimitations
              )
              ExportFormat.PDF -> ExportDocumentService.generateInventoryPdf(
                context = context,
                products = state.products,
                batches = state.batches,
                legacyLimitations = state.legacyLimitations
              )
            }
          }

          val recordCount = when (type) {
            ReportExportType.PROFIT_LOSS -> state.profitLossSummary.invoiceCount + state.profitLossSummary.adjustmentEventCount
            ReportExportType.SALES -> state.salesInvoices.size
            ReportExportType.PURCHASE -> state.purchaseInvoices.size
            ReportExportType.CUSTOMER_STATEMENT -> state.selectedCustomerId?.let { id ->
              state.subledgerEntries.count { !it.isReversed && it.partyType == PartyType.CUSTOMER && it.partyId == id }
            } ?: state.customers.size
            ReportExportType.SUPPLIER_STATEMENT -> state.selectedSupplierId?.let { id ->
              state.subledgerEntries.count { !it.isReversed && it.partyType == PartyType.SUPPLIER && it.partyId == id }
            } ?: state.suppliers.size
            ReportExportType.INVENTORY_FEFO -> state.batches.size
          }

          ExportResult.Success(
            file = file,
            format = format,
            reportTitle = type.title,
            recordCount = recordCount
          )
        }
        _latestExport.value = result
        _exportMessage.value = "${result.reportTitle} (${result.format.label}) ready (${result.file.length()} bytes)"
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _exportMessage.value = "Export failed: ${e.message ?: "Unknown error"}"
      } finally {
        _isExporting.value = false
      }
    }
  }

  fun shareLatestExport(context: Context) {
    val artifact = _latestExport.value ?: return
    val shareResult = ExportDocumentService.shareFile(
      context = context,
      file = artifact.file,
      mimeType = artifact.format.mimeType,
      title = "IceTrack - ${artifact.reportTitle}"
    )
    shareResult.onFailure { err ->
      _exportMessage.value = "Unable to open share sheet: ${err.message}"
    }
  }

  fun saveLatestExportToUri(context: Context, uri: Uri) {
    val artifact = _latestExport.value ?: return
    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.IO) {
          ExportDocumentService.copyFileToDestinationUri(context, artifact.file, uri)
        }
        result.onSuccess { bytesWritten ->
          _exportMessage.value = "Saved ${artifact.file.name} to device ($bytesWritten bytes)"
        }.onFailure { err ->
          _exportMessage.value = "Save failed: ${err.message}"
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _exportMessage.value = "Save failed: ${e.message}"
      }
    }
  }

  // Direct string exports for backward compatibility and unit tests
  fun exportProfitLossCsv(): String {
    val state = uiState.value
    val dateLabel = BusinessReportEngine.formatDateRangeLabel(state.selectedDateRange)
    val csv = ExportDocumentService.generateProfitLossCsv(
      summary = state.profitLossSummary,
      dateFilter = dateLabel,
      authoritativeReport = state.authoritativeReport
    )
    _exportMessage.value = "Profit & Loss CSV exported successfully (${csv.length} bytes)"
    return csv
  }

  fun exportInventoryCsv(): String {
    val state = uiState.value
    val csv = ExportDocumentService.generateInventoryCsv(
      products = state.products,
      batches = state.batches,
      legacyLimitations = state.legacyLimitations
    )
    _exportMessage.value = "Inventory CSV exported successfully (${csv.length} bytes)"
    return csv
  }

  fun clearExportMessage() {
    _exportMessage.value = null
  }

  class Factory(
    private val salesRepo: SalesRepository,
    private val purchaseRepo: PurchaseRepository,
    private val productRepo: ProductRepository,
    private val customerRepo: CustomerRepository,
    private val supplierRepo: SupplierRepository,
    private val inventoryRepo: InventoryRepository,
    private val expenseRepo: ExpenseRepository,
    private val subledgerRepo: SubledgerRepository,
    private val returnRepo: ReturnRepository? = null,
    private val lifecycleRepo: InvoiceLifecycleRepository? = null,
    private val refundRepo: RefundRepository? = null,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() }
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ReportsViewModel(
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
        clockMillis = clockMillis,
        timeZoneProvider = timeZoneProvider
      ) as T
    }
  }
}
