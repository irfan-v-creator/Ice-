package com.example.domain.engine

import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.Expense
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialAdjustmentEventType
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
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
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.SubledgerEntryType
import java.util.Calendar
import java.util.TimeZone

data class DateWindow(
  val rangeKey: String,
  val label: String,
  val startMillis: Long?,
  val endMillis: Long?,
  val endExclusiveMillis: Long? = null
)

data class ProfitLossSummary(
  val totalSalesRevenuePaise: Long,
  val totalCogsPaise: Long,
  val grossProfitPaise: Long,
  val totalOperatingExpensesPaise: Long,
  val netProfitPaise: Long,
  val invoiceCount: Int,
  val totalPiecesSold: Int,
  val baselineSalesRevenuePaise: Long = totalSalesRevenuePaise,
  val salesAdjustmentDeltaPaise: Long = 0L,
  val salesEditDeltaPaise: Long = 0L,
  val salesCancelDeltaPaise: Long = 0L,
  val salesReturnDeltaPaise: Long = 0L,
  val baselineCogsPaise: Long = totalCogsPaise,
  val cogsAdjustmentDeltaPaise: Long = 0L,
  val nonInventoryPurchaseChargesPaise: Long = 0L,
  val totalAllExpensesPaise: Long = totalOperatingExpensesPaise + nonInventoryPurchaseChargesPaise,
  val baselineInvoiceCount: Int = invoiceCount,
  val adjustmentEventCount: Int = 0,
  val usesAuthoritativeBaselineModel: Boolean = false
)

data class BaselineEventPeriodSummary(
  val baselineRevenuePaise: Long,
  val adjustmentRevenueDeltaPaise: Long,
  val netRevenuePaise: Long,
  val baselineCogsPaise: Long,
  val adjustmentCogsDeltaPaise: Long,
  val netCogsPaise: Long,
  val operatingExpensesPaise: Long,
  val nonInventoryPurchaseChargesPaise: Long,
  val netProfitPaise: Long
)

data class PurchasePeriodSummary(
  val baselinePurchasesPaise: Long = 0L,
  val purchaseAdjustmentDeltaPaise: Long = 0L,
  val netPurchasesPaise: Long = 0L,
  val capitalizedChargesPaise: Long = 0L,
  val nonInventoryChargesPaise: Long = 0L,
  val zeroValueFreightReclassifiedCount: Int = 0,
  val activeBillCount: Int = 0,
  val baselineBillCount: Int = 0
)

data class CashFlowPeriodSummary(
  val customerCashReceiptsPaise: Long = 0L,
  val supplierCashPaymentsPaise: Long = 0L,
  val customerRefundsPaidPaise: Long = 0L,
  val supplierRefundsCollectedPaise: Long = 0L,
  val pendingCustomerRefundsPaise: Long = 0L,
  val pendingSupplierRefundsPaise: Long = 0L,
  val operatingCashExpensesPaise: Long = 0L,
  val nonInventoryPurchaseChargesPaise: Long = 0L
) {
  val netCashPositionChangePaise: Long
    get() = customerCashReceiptsPaise + supplierRefundsCollectedPaise -
      supplierCashPaymentsPaise - customerRefundsPaidPaise - operatingCashExpensesPaise
}

data class AdjustmentEventReportLine(
  val eventId: Long,
  val eventType: FinancialAdjustmentEventType,
  val operationReference: String,
  val effectiveDate: Long,
  val originalTransactionDate: Long,
  val partyType: PartyType?,
  val partyId: Long?,
  val partyName: String,
  val revenueDeltaPaise: Long,
  val purchaseDeltaPaise: Long,
  val cogsDeltaPaise: Long,
  val nonInventoryExpenseDeltaPaise: Long,
  val reason: String
)

data class LegacyDataLimitations(
  val legacyV5UneditedInvoicesCount: Int = 0,
  val legacyV5PreEditUnavailableCount: Int = 0,
  val legacyUnclassifiedPurchaseChargesCount: Int = 0,
  val legacyV5PieceCostBatchCount: Int = 0,
  val unavailableLegacyPackLineCount: Int = 0,
  val legacyReversedPaymentsWithoutDateCount: Int = 0
) {
  val hasAnyLimitations: Boolean
    get() = legacyV5PreEditUnavailableCount > 0 ||
      legacyUnclassifiedPurchaseChargesCount > 0 ||
      legacyV5PieceCostBatchCount > 0 ||
      unavailableLegacyPackLineCount > 0 ||
      legacyReversedPaymentsWithoutDateCount > 0 ||
      legacyV5UneditedInvoicesCount > 0

  val hasCriticalMissingHistory: Boolean
    get() = legacyV5PreEditUnavailableCount > 0 ||
      legacyUnclassifiedPurchaseChargesCount > 0 ||
      legacyV5PieceCostBatchCount > 0 ||
      unavailableLegacyPackLineCount > 0 ||
      legacyReversedPaymentsWithoutDateCount > 0

  fun toDisclosureMessages(): List<String> = buildList {
    if (legacyV5PreEditUnavailableCount > 0) {
      add(
        "$legacyV5PreEditUnavailableCount migrated V5 invoice(s) were edited or cancelled prior to V6; pre-edit V5 snapshots are unavailable and reported from migrated state."
      )
    }
    if (legacyUnclassifiedPurchaseChargesCount > 0) {
      add(
        "$legacyUnclassifiedPurchaseChargesCount legacy V5 purchase bill(s) have unclassified additional charges; historical freight vs non-inventory split was not recorded in V5."
      )
    }
    if (unavailableLegacyPackLineCount > 0) {
      add(
        "$unavailableLegacyPackLineCount historical invoice line(s) have unavailable V5 pack-size snapshots and cannot be decomposed into historical Box/Carton ratios."
      )
    }
    if (legacyV5PieceCostBatchCount > 0) {
      add(
        "$legacyV5PieceCostBatchCount inventory batch(es) carry legacy V5 per-piece cost estimates rather than V6 exact batch landed cost conservation."
      )
    }
    if (legacyReversedPaymentsWithoutDateCount > 0) {
      add(
        "$legacyReversedPaymentsWithoutDateCount reversed V5 payment entry(s) lack a reversal timestamp (reversedAt) and are excluded from period cash flow rather than fabricating a reversal date."
      )
    }
    if (legacyV5UneditedInvoicesCount > 0) {
      add(
        "$legacyV5UneditedInvoicesCount unedited V5 invoice(s) migrated with V5-derived baselines."
      )
    }
  }
}

data class AuthoritativePeriodReport(
  val dateWindow: DateWindow,
  val profitLoss: ProfitLossSummary,
  val baselineSummary: BaselineEventPeriodSummary,
  val purchaseSummary: PurchasePeriodSummary,
  val cashFlow: CashFlowPeriodSummary,
  val adjustmentLines: List<AdjustmentEventReportLine>,
  val inventoryValuation: InventoryValuationSummary,
  val legacyLimitations: LegacyDataLimitations
)

data class ProductSalesPerformance(
  val productId: Long,
  val productName: String,
  val totalPiecesSold: Int,
  val totalRevenuePaise: Long,
  val totalCogsPaise: Long,
  val grossProfitPaise: Long
)

data class ShopSalesPerformance(
  val customerId: Long,
  val shopName: String,
  val invoiceCount: Int,
  val totalSalesPaise: Long,
  val paidAmountPaise: Long,
  val outstandingDuesPaise: Long,
  val advanceCreditPaise: Long = 0L
)

data class SupplierPurchaseSummary(
  val supplierId: Long,
  val supplierName: String,
  val billCount: Int,
  val totalPurchasedPaise: Long,
  val totalPaidPaise: Long,
  val balancePayablePaise: Long,
  val advanceCreditPaise: Long = 0L
)

data class AccountStatementLine(
  val date: Long,
  val reference: String,
  val entryTypeLabel: String,
  val debitPaise: Long,
  val creditPaise: Long,
  val runningBalancePaise: Long,
  val notes: String
)

data class AccountStatementReport(
  val partyName: String,
  val partyType: PartyType,
  val contactDetails: String,
  val openingBalancePaise: Long,
  val closingBalancePaise: Long,
  val totalDebitsPaise: Long,
  val totalCreditsPaise: Long,
  val lines: List<AccountStatementLine>,
  val periodLabel: String
)

object BusinessReportEngine {

  private fun safeAdd(a: Long, b: Long): Long = Math.addExact(a, b)

  private fun safeSubtract(a: Long, b: Long): Long = Math.subtractExact(a, b)

  private inline fun <T> Iterable<T>.sumOfExact(selector: (T) -> Long): Long {
    var acc = 0L
    for (item in this) {
      acc = Math.addExact(acc, selector(item))
    }
    return acc
  }

  fun startOfLocalDayMillis(
    timestampMillis: Long,
    timeZone: TimeZone = TimeZone.getDefault()
  ): Long {
    val cal = Calendar.getInstance(timeZone).apply {
      timeInMillis = timestampMillis
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    return cal.timeInMillis
  }

  fun startOfNextLocalDayMillis(
    timestampMillis: Long,
    timeZone: TimeZone = TimeZone.getDefault()
  ): Long {
    val cal = Calendar.getInstance(timeZone).apply {
      timeInMillis = timestampMillis
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
      add(Calendar.DAY_OF_YEAR, 1)
    }
    return cal.timeInMillis
  }

  fun endOfLocalDayMillis(
    timestampMillis: Long,
    timeZone: TimeZone = TimeZone.getDefault()
  ): Long {
    return startOfNextLocalDayMillis(timestampMillis, timeZone) - 1L
  }

  fun computeStartDate(
    range: String,
    nowMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
  ): Long? {
    if (range == "ALL") return null
    val cal = Calendar.getInstance(timeZone).apply {
      timeInMillis = nowMillis
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    return when (range) {
      "TODAY" -> cal.timeInMillis
      "YESTERDAY" -> {
        cal.add(Calendar.DAY_OF_YEAR, -1)
        cal.timeInMillis
      }
      "THIS_WEEK" -> {
        // Monday through today in local calendar timezone
        val daysSinceMonday = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
        cal.add(Calendar.DAY_OF_YEAR, -daysSinceMonday)
        cal.timeInMillis
      }
      "THIS_MONTH" -> {
        // First calendar day of current month through today
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.timeInMillis
      }
      "WEEK" -> {
        cal.add(Calendar.DAY_OF_YEAR, -6)
        cal.timeInMillis
      }
      "MONTH" -> {
        cal.add(Calendar.DAY_OF_YEAR, -29)
        cal.timeInMillis
      }
      else -> null
    }
  }

  fun computeDateWindow(
    range: String,
    nowMillis: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
  ): DateWindow {
    val start = computeStartDate(range, nowMillis, timeZone)
    val endExclusive = when {
      start == null -> null
      range == "YESTERDAY" -> startOfLocalDayMillis(nowMillis, timeZone)
      else -> startOfNextLocalDayMillis(nowMillis, timeZone)
    }
    val endInclusive = endExclusive?.let { it - 1L }
    return DateWindow(
      rangeKey = range,
      label = formatDateRangeLabel(range),
      startMillis = start,
      endMillis = endInclusive,
      endExclusiveMillis = endExclusive
    )
  }

  fun formatDateRangeLabel(range: String): String = when (range) {
    "TODAY" -> "Today"
    "YESTERDAY" -> "Yesterday"
    "THIS_WEEK" -> "This Week"
    "THIS_MONTH" -> "This Month"
    "WEEK" -> "Last 7 Days"
    "MONTH" -> "Last 30 Days"
    else -> "All Time"
  }

  fun isInWindow(timestampMillis: Long, startDate: Long?, endDate: Long?): Boolean {
    return (startDate == null || timestampMillis >= startDate) &&
      (endDate == null || timestampMillis <= endDate)
  }

  fun isInWindow(timestampMillis: Long, dateWindow: DateWindow): Boolean {
    val afterStart = dateWindow.startMillis == null || timestampMillis >= dateWindow.startMillis
    val beforeEnd = when {
      dateWindow.endExclusiveMillis != null -> timestampMillis < dateWindow.endExclusiveMillis
      dateWindow.endMillis != null -> timestampMillis <= dateWindow.endMillis
      else -> true
    }
    return afterStart && beforeEnd
  }

  fun filterSalesByDateRange(
    salesInvoices: List<SalesInvoice>,
    startDate: Long? = null,
    endDate: Long? = null
  ): List<SalesInvoice> {
    return salesInvoices.filter { invoice ->
      invoice.invoiceStatus == InvoiceStatus.ACTIVE &&
        isInWindow(invoice.invoiceDate, startDate, endDate)
    }
  }

  fun filterSalesByDateWindow(
    salesInvoices: List<SalesInvoice>,
    dateWindow: DateWindow
  ): List<SalesInvoice> {
    return salesInvoices.filter { invoice ->
      invoice.invoiceStatus == InvoiceStatus.ACTIVE &&
        isInWindow(invoice.invoiceDate, dateWindow)
    }
  }

  fun filterPurchasesByDateRange(
    purchases: List<PurchaseInvoice>,
    startDate: Long? = null,
    endDate: Long? = null
  ): List<PurchaseInvoice> {
    return purchases.filter { invoice ->
      invoice.invoiceStatus == InvoiceStatus.ACTIVE &&
        isInWindow(invoice.invoiceDate, startDate, endDate)
    }
  }

  fun filterPurchasesByDateWindow(
    purchases: List<PurchaseInvoice>,
    dateWindow: DateWindow
  ): List<PurchaseInvoice> {
    return purchases.filter { invoice ->
      invoice.invoiceStatus == InvoiceStatus.ACTIVE &&
        isInWindow(invoice.invoiceDate, dateWindow)
    }
  }

  /**
   * Calculates comprehensive Profit & Loss using actual batch purchase costs (COGS),
   * excluding CANCELLED invoices and subtracting sales returns (restoring COGS only for
   * resellable returned stock). Kept intact for direct unit test callers without baseline tables.
   */
  fun calculateProfitAndLoss(
    salesInvoices: List<SalesInvoice>,
    salesItems: List<SalesInvoiceItem>,
    batchCostMap: Map<Long, Long>, // batchId -> costPerPiecePaise
    expenses: List<Expense>,
    startDate: Long? = null,
    endDate: Long? = null,
    salesReturns: List<SalesReturn> = emptyList(),
    salesReturnItems: List<SalesReturnItem> = emptyList()
  ): ProfitLossSummary {
    val filteredSales = filterSalesByDateRange(salesInvoices, startDate, endDate)

    val filteredInvoiceIds = filteredSales.map { it.id }.toSet()
    val relevantItems = salesItems.filter { it.salesInvoiceId in filteredInvoiceIds }

    val itemSubtotal = relevantItems.sumOf { it.lineTotalPaise }
    val invoiceNetAdjust = filteredSales.sumOf { it.additionalChargesPaise - it.discountAmountPaise }

    val filteredReturns = salesReturns.filter { ret ->
      isInWindow(ret.returnDate, startDate, endDate)
    }
    val filteredReturnIds = filteredReturns.map { it.id }.toSet()
    val relevantReturnItems = salesReturnItems.filter { it.salesReturnId in filteredReturnIds }
    val returnRevenueReduction = filteredReturns.sumOf { it.totalReturnAmountPaise }

    val totalSalesRevenue = itemSubtotal + invoiceNetAdjust - returnRevenueReduction

    val grossCogs = relevantItems.sumOf { item ->
      if (item.allocatedCogsPaise > 0L || item.cogsProvenance == CostProvenance.ZERO_VALUE_FREE_STOCK) {
        item.allocatedCogsPaise
      } else {
        val costPerPiece = batchCostMap[item.batchId] ?: 0L
        item.quantityPieces.toLong() * costPerPiece
      }
    }
    // Only resellable items returned to saleable inventory reduce COGS; damaged/melted/expired remain write-off COGS
    val resellableReturnCogs = relevantReturnItems
      .filter { it.restoredToSaleableStock }
      .sumOf { retItem ->
        if (retItem.costRestoredToSaleablePaise > 0L) retItem.costRestoredToSaleablePaise
        else {
          val costPerPiece = batchCostMap[retItem.batchId] ?: 0L
          retItem.quantityPieces.toLong() * costPerPiece
        }
      }
    val totalCogs = grossCogs - resellableReturnCogs

    val grossProfit = totalSalesRevenue - totalCogs

    val filteredExpenses = expenses.filter { exp ->
      exp.deletedAt == null && isInWindow(exp.expenseDate, startDate, endDate)
    }
    val totalExpenses = filteredExpenses.sumOf { it.amountPaise }

    val netProfit = grossProfit - totalExpenses
    val totalPieces = relevantItems.sumOf { it.quantityPieces } - relevantReturnItems.sumOf { it.quantityPieces }

    return ProfitLossSummary(
      totalSalesRevenuePaise = totalSalesRevenue,
      totalCogsPaise = totalCogs,
      grossProfitPaise = grossProfit,
      totalOperatingExpensesPaise = totalExpenses,
      netProfitPaise = netProfit,
      invoiceCount = filteredSales.size,
      totalPiecesSold = totalPieces,
      baselineSalesRevenuePaise = itemSubtotal + invoiceNetAdjust,
      salesAdjustmentDeltaPaise = -returnRevenueReduction,
      salesReturnDeltaPaise = -returnRevenueReduction,
      baselineCogsPaise = grossCogs,
      cogsAdjustmentDeltaPaise = -resellableReturnCogs,
      adjustmentEventCount = filteredReturns.size,
      baselineInvoiceCount = filteredSales.size,
      usesAuthoritativeBaselineModel = false
    )
  }

  /**
   * Single Authoritative Financial Calculation Model for Phase 2E reporting and all exports.
   *
   * Anchors original sales and purchase bills to [FinancialInvoiceBaseline.originalInvoiceDate],
   * anchors all edits, cancellations, and returns to [FinancialAdjustmentEvent.effectiveDate],
   * includes non-inventory supplier purchase charges without duplicating [Expense] records,
   * cleanly separates cash collections/payouts from accrual revenue, and surfaces honest V5
   * provenance limitations without fabricating unavailable history.
   */
  fun calculateAuthoritativePeriodReport(
    baselines: List<FinancialInvoiceBaseline>,
    adjustmentEvents: List<FinancialAdjustmentEvent>,
    salesInvoices: List<SalesInvoice>,
    salesItems: List<SalesInvoiceItem>,
    purchaseInvoices: List<PurchaseInvoice>,
    purchaseItems: List<PurchaseInvoiceItem> = emptyList(),
    expenses: List<Expense>,
    salesReturns: List<SalesReturn> = emptyList(),
    salesReturnItems: List<SalesReturnItem> = emptyList(),
    purchaseReturns: List<PurchaseReturn> = emptyList(),
    subledgerEntries: List<SubledgerEntry> = emptyList(),
    refundRecords: List<RefundRecord> = emptyList(),
    batches: List<ProductBatch> = emptyList(),
    customerNames: Map<Long, String> = emptyMap(),
    supplierNames: Map<Long, String> = emptyMap(),
    dateWindow: DateWindow,
    nowMillis: Long = System.currentTimeMillis()
  ): AuthoritativePeriodReport {
    val startDate = dateWindow.startMillis
    val endDate = dateWindow.endMillis
    val batchCostMap = batches.associate { it.id to it.purchaseCostPerPiecePaise }
    val stockedBatches = batches.filter { it.isActive && it.currentQuantityPieces > 0 }
    val invValuation = FefoInventoryEngine.calculateInventoryValuation(stockedBatches, nowMillis)

    val activeExpensesInWindow = expenses.filter {
      it.deletedAt == null && isInWindow(it.expenseDate, dateWindow)
    }
    val operatingExpensesPaise = activeExpensesInWindow.sumOfExact { it.amountPaise }

    val hasBaselineModel = baselines.isNotEmpty() || adjustmentEvents.isNotEmpty()

    val profitLoss: ProfitLossSummary
    val baselinePeriodSummary: BaselineEventPeriodSummary
    val purchasePeriodSummary: PurchasePeriodSummary
    val periodEvents: List<FinancialAdjustmentEvent>

    if (hasBaselineModel) {
      val salesBaselinesInWindow = baselines.filter {
        it.invoiceType == "SALES" && isInWindow(it.originalInvoiceDate, dateWindow)
      }
      val purchaseBaselinesInWindow = baselines.filter {
        it.invoiceType == "PURCHASE" && isInWindow(it.originalInvoiceDate, dateWindow)
      }
      periodEvents = adjustmentEvents
        .filter { isInWindow(it.effectiveDate, dateWindow) }
        .sortedWith(compareBy<FinancialAdjustmentEvent> { it.effectiveDate }.thenBy { it.id })

      val baseSalesRev = salesBaselinesInWindow.sumOfExact { it.originalTotalAmountPaise }
      val editRevDelta = periodEvents
        .filter { it.eventType == FinancialAdjustmentEventType.SALES_INVOICE_EDIT }
        .sumOfExact { it.revenueDeltaPaise }
      val cancelRevDelta = periodEvents
        .filter { it.eventType == FinancialAdjustmentEventType.SALES_INVOICE_CANCEL }
        .sumOfExact { it.revenueDeltaPaise }
      val returnRevDelta = periodEvents
        .filter { it.eventType == FinancialAdjustmentEventType.SALE_RETURN }
        .sumOfExact { it.revenueDeltaPaise }
      val otherRevDelta = periodEvents
        .filter {
          it.eventType !in setOf(
            FinancialAdjustmentEventType.SALES_INVOICE_EDIT,
            FinancialAdjustmentEventType.SALES_INVOICE_CANCEL,
            FinancialAdjustmentEventType.SALE_RETURN
          )
        }
        .sumOfExact { it.revenueDeltaPaise }
      val totalRevAdj = safeAdd(safeAdd(editRevDelta, cancelRevDelta), safeAdd(returnRevDelta, otherRevDelta))
      val netSalesRev = safeAdd(baseSalesRev, totalRevAdj)

      val baseCogs = salesBaselinesInWindow.sumOfExact { it.originalCogsOrLandedCostPaise }
      val adjCogs = periodEvents.sumOfExact { it.cogsDeltaPaise }
      val netCogs = safeAdd(baseCogs, adjCogs)
      val grossProfit = safeSubtract(netSalesRev, netCogs)

      val baseNonInvCharges = purchaseBaselinesInWindow.sumOfExact { it.originalNonInventoryChargesPaise }
      val adjNonInvCharges = periodEvents.sumOfExact { it.nonInventoryExpenseDeltaPaise }
      val netNonInvCharges = safeAdd(baseNonInvCharges, adjNonInvCharges)
      val totalAllExpenses = safeAdd(operatingExpensesPaise, netNonInvCharges)
      val netProfit = safeSubtract(grossProfit, totalAllExpenses)

      val activeSalesInWindow = filterSalesByDateWindow(salesInvoices, dateWindow)
      val baselineSaleIdsInWindow = salesBaselinesInWindow.map { it.invoiceId }.toSet()
      val itemsOnBaselineInvoices = salesItems.filter { it.salesInvoiceId in baselineSaleIdsInWindow }
      val returnsInWindowIds = salesReturns
        .filter { isInWindow(it.returnDate, dateWindow) }
        .map { it.id }
        .toSet()
      val returnedPiecesInWindow = salesReturnItems
        .filter { it.salesReturnId in returnsInWindowIds }
        .sumOf { it.quantityPieces }
      val cancelledInWindowIds = salesInvoices
        .filter { it.invoiceStatus == InvoiceStatus.CANCELLED && it.cancelledAt != null && isInWindow(it.cancelledAt, dateWindow) }
        .map { it.id }
        .toSet()
      val cancelledPiecesInWindow = salesItems
        .filter { it.salesInvoiceId in cancelledInWindowIds }
        .sumOf { it.quantityPieces }
      val netPiecesSold = itemsOnBaselineInvoices.sumOf { it.quantityPieces } -
        returnedPiecesInWindow -
        cancelledPiecesInWindow

      baselinePeriodSummary = BaselineEventPeriodSummary(
        baselineRevenuePaise = baseSalesRev,
        adjustmentRevenueDeltaPaise = totalRevAdj,
        netRevenuePaise = netSalesRev,
        baselineCogsPaise = baseCogs,
        adjustmentCogsDeltaPaise = adjCogs,
        netCogsPaise = netCogs,
        operatingExpensesPaise = operatingExpensesPaise,
        nonInventoryPurchaseChargesPaise = netNonInvCharges,
        netProfitPaise = netProfit
      )

      profitLoss = ProfitLossSummary(
        totalSalesRevenuePaise = netSalesRev,
        totalCogsPaise = netCogs,
        grossProfitPaise = grossProfit,
        totalOperatingExpensesPaise = operatingExpensesPaise,
        netProfitPaise = netProfit,
        invoiceCount = activeSalesInWindow.size,
        totalPiecesSold = netPiecesSold,
        baselineSalesRevenuePaise = baseSalesRev,
        salesAdjustmentDeltaPaise = totalRevAdj,
        salesEditDeltaPaise = editRevDelta,
        salesCancelDeltaPaise = cancelRevDelta,
        salesReturnDeltaPaise = returnRevDelta,
        baselineCogsPaise = baseCogs,
        cogsAdjustmentDeltaPaise = adjCogs,
        nonInventoryPurchaseChargesPaise = netNonInvCharges,
        totalAllExpensesPaise = totalAllExpenses,
        baselineInvoiceCount = salesBaselinesInWindow.size,
        adjustmentEventCount = periodEvents.size,
        usesAuthoritativeBaselineModel = true
      )

      val basePurchases = purchaseBaselinesInWindow.sumOfExact { it.originalTotalAmountPaise }
      val adjPurchases = periodEvents.sumOfExact { it.purchaseDeltaPaise }
      val activePurchasesInWindow = filterPurchasesByDateWindow(purchaseInvoices, dateWindow)
      val baseCapCharges = purchaseBaselinesInWindow.sumOfExact { it.originalCapitalizedChargesPaise }
      val reclassifiedZeroCount = activePurchasesInWindow.count {
        it.chargeClassificationProvenance == ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE
      }
      purchasePeriodSummary = PurchasePeriodSummary(
        baselinePurchasesPaise = basePurchases,
        purchaseAdjustmentDeltaPaise = adjPurchases,
        netPurchasesPaise = safeAdd(basePurchases, adjPurchases),
        capitalizedChargesPaise = baseCapCharges,
        nonInventoryChargesPaise = netNonInvCharges,
        zeroValueFreightReclassifiedCount = reclassifiedZeroCount,
        activeBillCount = activePurchasesInWindow.size,
        baselineBillCount = purchaseBaselinesInWindow.size
      )
    } else {
      periodEvents = emptyList()
      val effectiveEndInclusive = dateWindow.endExclusiveMillis?.let { it - 1L } ?: endDate
      val basePl = calculateProfitAndLoss(
        salesInvoices = salesInvoices,
        salesItems = salesItems,
        batchCostMap = batchCostMap,
        expenses = expenses,
        startDate = startDate,
        endDate = effectiveEndInclusive,
        salesReturns = salesReturns,
        salesReturnItems = salesReturnItems
      )
      val activePurchasesInWindow = filterPurchasesByDateWindow(purchaseInvoices, dateWindow)
      val purchaseReturnsInWindow = purchaseReturns.filter { isInWindow(it.returnDate, dateWindow) }
      val nonInvCharges = activePurchasesInWindow.sumOfExact { it.nonInventoryChargesPaise }
      val netPurchases = safeSubtract(
        activePurchasesInWindow.sumOfExact { it.totalAmountPaise },
        purchaseReturnsInWindow.sumOfExact { it.totalReturnAmountPaise }
      )
      val totalAllExpenses = safeAdd(basePl.totalOperatingExpensesPaise, nonInvCharges)
      val netProfitWithNonInv = safeSubtract(basePl.grossProfitPaise, totalAllExpenses)

      profitLoss = basePl.copy(
        netProfitPaise = netProfitWithNonInv,
        nonInventoryPurchaseChargesPaise = nonInvCharges,
        totalAllExpensesPaise = totalAllExpenses,
        usesAuthoritativeBaselineModel = false
      )
      baselinePeriodSummary = BaselineEventPeriodSummary(
        baselineRevenuePaise = profitLoss.baselineSalesRevenuePaise,
        adjustmentRevenueDeltaPaise = profitLoss.salesAdjustmentDeltaPaise,
        netRevenuePaise = profitLoss.totalSalesRevenuePaise,
        baselineCogsPaise = profitLoss.baselineCogsPaise,
        adjustmentCogsDeltaPaise = profitLoss.cogsAdjustmentDeltaPaise,
        netCogsPaise = profitLoss.totalCogsPaise,
        operatingExpensesPaise = profitLoss.totalOperatingExpensesPaise,
        nonInventoryPurchaseChargesPaise = nonInvCharges,
        netProfitPaise = netProfitWithNonInv
      )
      purchasePeriodSummary = PurchasePeriodSummary(
        baselinePurchasesPaise = activePurchasesInWindow.sumOfExact { it.totalAmountPaise },
        purchaseAdjustmentDeltaPaise = -purchaseReturnsInWindow.sumOfExact { it.totalReturnAmountPaise },
        netPurchasesPaise = netPurchases,
        capitalizedChargesPaise = activePurchasesInWindow.sumOfExact { it.capitalizedAcquisitionChargesPaise },
        nonInventoryChargesPaise = nonInvCharges,
        zeroValueFreightReclassifiedCount = activePurchasesInWindow.count {
          it.chargeClassificationProvenance == ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE
        },
        activeBillCount = activePurchasesInWindow.size,
        baselineBillCount = activePurchasesInWindow.size
      )
    }

    // Authoritative Cash Flow Summary (strictly separated from Accrual Revenue and Advance Consumption):
    // Original payment receipts/payments stay on entryDate; payment reversals apply as negative cash delta
    // on their effective reversal timestamp (reversedAt) so closed historical days are never erased.
    val paymentEntries = subledgerEntries.filter { it.entryType == SubledgerEntryType.PAYMENT }
    val legacyReversedPaymentsWithoutDate = paymentEntries.count { it.isReversed && it.reversedAt == null }
    val datedPayments = paymentEntries.filter { !it.isReversed || it.reversedAt != null }

    var customerCashReceipts = 0L
    var supplierCashPayments = 0L
    for (entry in datedPayments) {
      val revAt = entry.reversedAt
      if (isInWindow(entry.entryDate, dateWindow)) {
        when (entry.partyType) {
          PartyType.CUSTOMER -> customerCashReceipts = safeAdd(customerCashReceipts, entry.creditPaise)
          PartyType.SUPPLIER -> supplierCashPayments = safeAdd(supplierCashPayments, entry.debitPaise)
        }
      }
      if (entry.isReversed && revAt != null && isInWindow(revAt, dateWindow)) {
        when (entry.partyType) {
          PartyType.CUSTOMER -> customerCashReceipts = safeSubtract(customerCashReceipts, entry.creditPaise)
          PartyType.SUPPLIER -> supplierCashPayments = safeSubtract(supplierCashPayments, entry.debitPaise)
        }
      }
    }

    val executedRefundsInWindow = refundRecords.filter {
      it.executionStatus == RefundExecutionStatus.PAYOUT_EXECUTED &&
        isInWindow(it.executedAt ?: it.recordedAt, dateWindow)
    }
    val customerRefundsPaid = executedRefundsInWindow
      .filter { it.partyType == PartyType.CUSTOMER }
      .sumOfExact { it.amountPaise }
    val supplierRefundsCollected = executedRefundsInWindow
      .filter { it.partyType == PartyType.SUPPLIER }
      .sumOfExact { it.amountPaise }

    val pendingRefundsAsOf = refundRecords.filter {
      it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT &&
        when {
          dateWindow.endExclusiveMillis != null -> it.recordedAt < dateWindow.endExclusiveMillis
          endDate != null -> it.recordedAt <= endDate
          else -> true
        }
    }
    val pendingCustomerRefunds = pendingRefundsAsOf
      .filter { it.partyType == PartyType.CUSTOMER }
      .sumOfExact { it.amountPaise }
    val pendingSupplierRefunds = pendingRefundsAsOf
      .filter { it.partyType == PartyType.SUPPLIER }
      .sumOfExact { it.amountPaise }

    val cashFlow = CashFlowPeriodSummary(
      customerCashReceiptsPaise = customerCashReceipts,
      supplierCashPaymentsPaise = supplierCashPayments,
      customerRefundsPaidPaise = customerRefundsPaid,
      supplierRefundsCollectedPaise = supplierRefundsCollected,
      pendingCustomerRefundsPaise = pendingCustomerRefunds,
      pendingSupplierRefundsPaise = pendingSupplierRefunds,
      operatingCashExpensesPaise = operatingExpensesPaise,
      nonInventoryPurchaseChargesPaise = profitLoss.nonInventoryPurchaseChargesPaise
    )

    val adjustmentLines = periodEvents.map { ev ->
      val partyName = when (ev.relatedPartyType) {
        PartyType.CUSTOMER -> customerNames[ev.relatedPartyId] ?: "Customer #${ev.relatedPartyId ?: 0}"
        PartyType.SUPPLIER -> supplierNames[ev.relatedPartyId] ?: "Supplier #${ev.relatedPartyId ?: 0}"
        null -> "Internal"
      }
      AdjustmentEventReportLine(
        eventId = ev.id,
        eventType = ev.eventType,
        operationReference = ev.operationReference.ifBlank { "${ev.sourceEntityType} #${ev.sourceEntityId}" },
        effectiveDate = ev.effectiveDate,
        originalTransactionDate = ev.originalTransactionDate,
        partyType = ev.relatedPartyType,
        partyId = ev.relatedPartyId,
        partyName = partyName,
        revenueDeltaPaise = ev.revenueDeltaPaise,
        purchaseDeltaPaise = ev.purchaseDeltaPaise,
        cogsDeltaPaise = ev.cogsDeltaPaise,
        nonInventoryExpenseDeltaPaise = ev.nonInventoryExpenseDeltaPaise,
        reason = ev.reason
      )
    }

    val legacyLimitations = LegacyDataLimitations(
      legacyV5UneditedInvoicesCount = baselines.count { it.provenance == "LEGACY_V5_UNEDITED" },
      legacyV5PreEditUnavailableCount = baselines.count { it.provenance == "LEGACY_V5_PRE_EDIT_UNAVAILABLE" },
      legacyUnclassifiedPurchaseChargesCount = purchaseInvoices.count {
        it.chargeClassificationProvenance == ChargeClassificationProvenance.LEGACY_UNCLASSIFIED
      },
      legacyV5PieceCostBatchCount = batches.count {
        it.costProvenance == CostProvenance.LEGACY_V5_PIECE_COST
      },
      unavailableLegacyPackLineCount =
        salesItems.count { it.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY } +
          purchaseItems.count { it.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY },
      legacyReversedPaymentsWithoutDateCount = legacyReversedPaymentsWithoutDate
    )

    return AuthoritativePeriodReport(
      dateWindow = dateWindow,
      profitLoss = profitLoss,
      baselineSummary = baselinePeriodSummary,
      purchaseSummary = purchasePeriodSummary,
      cashFlow = cashFlow,
      adjustmentLines = adjustmentLines,
      inventoryValuation = invValuation,
      legacyLimitations = legacyLimitations
    )
  }

  /**
   * Calculates Product-wise sales performance including pieces sold, net revenue (after invoice
   * discount pro-rata & sales returns when provided), COGS (accounting for free ₹0 stock &
   * restored saleable returns), and gross margin.
   */
  fun calculateProductSales(
    products: List<Product>,
    salesItems: List<SalesInvoiceItem>,
    batchCostMap: Map<Long, Long>,
    salesReturnItemsInWindow: List<SalesReturnItem> = emptyList()
  ): List<ProductSalesPerformance> {
    val itemsByProduct = salesItems.groupBy { it.productId }
    val returnsByProduct = salesReturnItemsInWindow.groupBy { it.productId }

    return products.map { product ->
      val items = itemsByProduct[product.id] ?: emptyList()
      val returnItems = returnsByProduct[product.id] ?: emptyList()
      val pieces = items.sumOf { it.quantityPieces } - returnItems.sumOf { it.quantityPieces }
      val revenue = items.sumOf { it.netRefundableLineTotalPaise } - returnItems.sumOf { it.lineTotalPaise }
      val grossCogs = items.sumOf { item ->
        if (item.allocatedCogsPaise > 0L || item.cogsProvenance == CostProvenance.ZERO_VALUE_FREE_STOCK) {
          item.allocatedCogsPaise
        } else {
          val cost = batchCostMap[item.batchId] ?: 0L
          item.quantityPieces.toLong() * cost
        }
      }
      val restoredCogs = returnItems
        .filter { it.restoredToSaleableStock }
        .sumOf { retItem ->
          if (retItem.costRestoredToSaleablePaise > 0L) retItem.costRestoredToSaleablePaise
          else {
            val cost = batchCostMap[retItem.batchId] ?: 0L
            retItem.quantityPieces.toLong() * cost
          }
        }
      val cogs = grossCogs - restoredCogs
      val grossProfit = revenue - cogs

      ProductSalesPerformance(
        productId = product.id,
        productName = product.name,
        totalPiecesSold = pieces,
        totalRevenuePaise = revenue,
        totalCogsPaise = cogs,
        grossProfitPaise = grossProfit
      )
    }.sortedByDescending { it.totalRevenuePaise }
  }

  /**
   * Computes historical period performance using immutable invoice baselines anchored to
   * [FinancialInvoiceBaseline.originalInvoiceDate] plus effective-date [FinancialAdjustmentEvent]s
   * anchored to [FinancialAdjustmentEvent.effectiveDate], ensuring backdated edits/cancellations/returns
   * never silently rewrite previously closed days.
   */
  fun calculateBaselineAndEventSummary(
    baselines: List<FinancialInvoiceBaseline>,
    adjustmentEvents: List<FinancialAdjustmentEvent>,
    expenses: List<Expense>,
    startDate: Long? = null,
    endDate: Long? = null
  ): BaselineEventPeriodSummary {
    fun inWindow(ts: Long): Boolean = isInWindow(ts, startDate, endDate)

    val salesBaselines = baselines.filter { it.invoiceType == "SALES" && inWindow(it.originalInvoiceDate) }
    val purchaseBaselines = baselines.filter { it.invoiceType == "PURCHASE" && inWindow(it.originalInvoiceDate) }
    val periodEvents = adjustmentEvents.filter { inWindow(it.effectiveDate) }
    val periodExpenses = expenses.filter { it.deletedAt == null && inWindow(it.expenseDate) }

    val baseRev = salesBaselines.sumOf { it.originalTotalAmountPaise }
    val adjRev = periodEvents.sumOf { it.revenueDeltaPaise }
    val netRev = baseRev + adjRev

    val baseCogs = salesBaselines.sumOf { it.originalCogsOrLandedCostPaise }
    val adjCogs = periodEvents.sumOf { it.cogsDeltaPaise }
    val netCogs = baseCogs + adjCogs

    val opEx = periodExpenses.sumOf { it.amountPaise }
    val nonInvPurchaseExpense = purchaseBaselines.sumOf { it.originalNonInventoryChargesPaise } +
      periodEvents.sumOf { it.nonInventoryExpenseDeltaPaise }

    val netProfit = (netRev - netCogs) - opEx - nonInvPurchaseExpense

    return BaselineEventPeriodSummary(
      baselineRevenuePaise = baseRev,
      adjustmentRevenueDeltaPaise = adjRev,
      netRevenuePaise = netRev,
      baselineCogsPaise = baseCogs,
      adjustmentCogsDeltaPaise = adjCogs,
      netCogsPaise = netCogs,
      operatingExpensesPaise = opEx,
      nonInventoryPurchaseChargesPaise = nonInvPurchaseExpense,
      netProfitPaise = netProfit
    )
  }

  /**
   * Calculates Shop-wise sales performance and outstanding receivables per customer.
   * When [subledgerEntries] is provided, outstanding dues and advance credits come directly
   * from the authoritative subledger (including opening balances, adjustments, and advances).
   */
  fun calculateShopSales(
    customers: Map<Long, String>, // customerId -> shopName
    salesInvoices: List<SalesInvoice>,
    subledgerEntries: List<SubledgerEntry>? = null
  ): List<ShopSalesPerformance> {
    val activeInvoices = salesInvoices.filter { it.invoiceStatus == InvoiceStatus.ACTIVE }
    val invoicesByCustomer = activeInvoices.groupBy { it.customerId }
    val entriesByCustomer = subledgerEntries
      ?.filter { !it.isReversed && it.partyType == PartyType.CUSTOMER }
      ?.groupBy { it.partyId }

    return customers.map { (customerId, shopName) ->
      val invoices = invoicesByCustomer[customerId] ?: emptyList()
      val totalSales = invoices.sumOf { it.totalAmountPaise }
      val paidAmount = invoices.sumOf { it.paidAmountPaise }
      val outstanding: Long
      val advanceCredit: Long
      if (entriesByCustomer != null) {
        val ledgerBalance = SubledgerCalculationEngine.calculateCustomerBalance(
          entriesByCustomer[customerId] ?: emptyList()
        )
        outstanding = ledgerBalance.coerceAtLeast(0L)
        advanceCredit = (-ledgerBalance).coerceAtLeast(0L)
      } else {
        outstanding = (totalSales - paidAmount).coerceAtLeast(0L)
        advanceCredit = 0L
      }

      ShopSalesPerformance(
        customerId = customerId,
        shopName = shopName,
        invoiceCount = invoices.size,
        totalSalesPaise = totalSales,
        paidAmountPaise = paidAmount,
        outstandingDuesPaise = outstanding,
        advanceCreditPaise = advanceCredit
      )
    }.sortedByDescending { it.totalSalesPaise }
  }

  /**
   * Calculates Supplier-wise purchase totals and payables across filtered active purchase invoices.
   * When [subledgerEntries] is provided, payable and advance credit balances come directly
   * from the authoritative subledger.
   */
  fun calculateSupplierPurchases(
    suppliers: Map<Long, String>,
    purchaseInvoices: List<PurchaseInvoice>,
    subledgerEntries: List<SubledgerEntry>? = null
  ): List<SupplierPurchaseSummary> {
    val activeBills = purchaseInvoices.filter { it.invoiceStatus == InvoiceStatus.ACTIVE }
    val bySupplier = activeBills.groupBy { it.supplierId }
    val entriesBySupplier = subledgerEntries
      ?.filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }
      ?.groupBy { it.partyId }

    return suppliers.map { (supplierId, supplierName) ->
      val bills = bySupplier[supplierId] ?: emptyList()
      val total = bills.sumOf { it.totalAmountPaise }
      val paid = bills.sumOf { it.paidAmountPaise }
      val payable: Long
      val advanceCredit: Long
      if (entriesBySupplier != null) {
        val ledgerBalance = SubledgerCalculationEngine.calculateSupplierBalance(
          entriesBySupplier[supplierId] ?: emptyList()
        )
        payable = ledgerBalance.coerceAtLeast(0L)
        advanceCredit = (-ledgerBalance).coerceAtLeast(0L)
      } else {
        payable = (total - paid).coerceAtLeast(0L)
        advanceCredit = 0L
      }
      SupplierPurchaseSummary(
        supplierId = supplierId,
        supplierName = supplierName,
        billCount = bills.size,
        totalPurchasedPaise = total,
        totalPaidPaise = paid,
        balancePayablePaise = payable,
        advanceCreditPaise = advanceCredit
      )
    }.sortedByDescending { it.totalPurchasedPaise }
  }

  /**
   * Builds a complete Account Statement with brought-forward Opening Balance,
   * chronological transactions/payments/adjustments within the date window,
   * exact running balances, and Closing Balance.
   */
  fun buildAccountStatement(
    partyId: Long,
    partyName: String,
    partyType: PartyType,
    contactDetails: String,
    entries: List<SubledgerEntry>,
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time"
  ): AccountStatementReport {
    val activePartyEntries = entries
      .filter { !it.isReversed && it.partyType == partyType && it.partyId == partyId }
      .sortedWith(compareBy<SubledgerEntry> { it.entryDate }.thenBy { it.id })

    fun delta(entry: SubledgerEntry): Long {
      return if (partyType == PartyType.CUSTOMER) {
        entry.debitPaise - entry.creditPaise
      } else {
        entry.creditPaise - entry.debitPaise
      }
    }

    val openingBalancePaise = if (startDate != null) {
      activePartyEntries
        .filter { it.entryDate < startDate }
        .fold(0L) { acc, entry -> acc + delta(entry) }
    } else {
      0L
    }

    val periodEntries = activePartyEntries.filter { entry ->
      isInWindow(entry.entryDate, startDate, endDate)
    }

    var runningBalance = openingBalancePaise
    var totalDebits = 0L
    var totalCredits = 0L

    val lines = periodEntries.map { entry ->
      runningBalance += delta(entry)
      totalDebits += entry.debitPaise
      totalCredits += entry.creditPaise
      AccountStatementLine(
        date = entry.entryDate,
        reference = "${entry.referenceType} #${entry.referenceId}",
        entryTypeLabel = entry.entryType.displayName,
        debitPaise = entry.debitPaise,
        creditPaise = entry.creditPaise,
        runningBalancePaise = runningBalance,
        notes = entry.notes
      )
    }

    return AccountStatementReport(
      partyName = partyName,
      partyType = partyType,
      contactDetails = contactDetails,
      openingBalancePaise = openingBalancePaise,
      closingBalancePaise = runningBalance,
      totalDebitsPaise = totalDebits,
      totalCreditsPaise = totalCredits,
      lines = lines,
      periodLabel = periodLabel
    )
  }
}
