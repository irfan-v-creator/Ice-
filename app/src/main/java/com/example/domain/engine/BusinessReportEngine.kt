package com.example.domain.engine

import com.example.domain.model.Expense
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PartyType
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SalesInvoiceItem
import com.example.domain.model.SalesReturn
import com.example.domain.model.SalesReturnItem
import com.example.domain.model.SubledgerEntry
import java.util.Calendar

data class ProfitLossSummary(
  val totalSalesRevenuePaise: Long,
  val totalCogsPaise: Long,
  val grossProfitPaise: Long,
  val totalOperatingExpensesPaise: Long,
  val netProfitPaise: Long,
  val invoiceCount: Int,
  val totalPiecesSold: Int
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

  fun computeStartDate(range: String, nowMillis: Long = System.currentTimeMillis()): Long? {
    if (range == "ALL") return null
    val cal = Calendar.getInstance().apply {
      timeInMillis = nowMillis
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    return when (range) {
      "TODAY" -> cal.timeInMillis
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

  fun formatDateRangeLabel(range: String): String = when (range) {
    "TODAY" -> "Today"
    "WEEK" -> "Last 7 Days"
    "MONTH" -> "Last 30 Days"
    else -> "All Time"
  }

  fun filterSalesByDateRange(
    salesInvoices: List<SalesInvoice>,
    startDate: Long? = null,
    endDate: Long? = null
  ): List<SalesInvoice> {
    return salesInvoices.filter { invoice ->
      invoice.invoiceStatus == InvoiceStatus.ACTIVE &&
      (startDate == null || invoice.invoiceDate >= startDate) &&
      (endDate == null || invoice.invoiceDate <= endDate)
    }
  }

  fun filterPurchasesByDateRange(
    purchases: List<PurchaseInvoice>,
    startDate: Long? = null,
    endDate: Long? = null
  ): List<PurchaseInvoice> {
    return purchases.filter { invoice ->
      invoice.invoiceStatus == InvoiceStatus.ACTIVE &&
      (startDate == null || invoice.invoiceDate >= startDate) &&
      (endDate == null || invoice.invoiceDate <= endDate)
    }
  }

  /**
   * Calculates comprehensive Profit & Loss using actual batch purchase costs (COGS),
   * excluding CANCELLED invoices and subtracting sales returns (restoring COGS only for
   * resellable returned stock).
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
      (startDate == null || ret.returnDate >= startDate) &&
      (endDate == null || ret.returnDate <= endDate)
    }
    val filteredReturnIds = filteredReturns.map { it.id }.toSet()
    val relevantReturnItems = salesReturnItems.filter { it.salesReturnId in filteredReturnIds }
    val returnRevenueReduction = filteredReturns.sumOf { it.totalReturnAmountPaise }

    val totalSalesRevenue = (itemSubtotal + invoiceNetAdjust - returnRevenueReduction).coerceAtLeast(0L)

    val grossCogs = relevantItems.sumOf { item ->
      if (item.allocatedCogsPaise > 0L) item.allocatedCogsPaise
      else {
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
    val totalCogs = (grossCogs - resellableReturnCogs).coerceAtLeast(0L)

    val grossProfit = totalSalesRevenue - totalCogs

    val filteredExpenses = expenses.filter { exp ->
      (startDate == null || exp.expenseDate >= startDate) &&
      (endDate == null || exp.expenseDate <= endDate)
    }
    val totalExpenses = filteredExpenses.sumOf { it.amountPaise }

    val netProfit = grossProfit - totalExpenses
    val totalPieces = (relevantItems.sumOf { it.quantityPieces } - relevantReturnItems.sumOf { it.quantityPieces }).coerceAtLeast(0)

    return ProfitLossSummary(
      totalSalesRevenuePaise = totalSalesRevenue,
      totalCogsPaise = totalCogs,
      grossProfitPaise = grossProfit,
      totalOperatingExpensesPaise = totalExpenses,
      netProfitPaise = netProfit,
      invoiceCount = filteredSales.size,
      totalPiecesSold = totalPieces
    )
  }

  /**
   * Calculates Product-wise sales performance including pieces sold, revenue, COGS, and gross margin.
   */
  fun calculateProductSales(
    products: List<Product>,
    salesItems: List<SalesInvoiceItem>,
    batchCostMap: Map<Long, Long>
  ): List<ProductSalesPerformance> {
    val itemsByProduct = salesItems.groupBy { it.productId }

    return products.map { product ->
      val items = itemsByProduct[product.id] ?: emptyList()
      val pieces = items.sumOf { it.quantityPieces }
      val revenue = items.sumOf { it.lineTotalPaise }
      val cogs = items.sumOf { item ->
        if (item.allocatedCogsPaise > 0L) item.allocatedCogsPaise
        else {
          val cost = batchCostMap[item.batchId] ?: 0L
          item.quantityPieces.toLong() * cost
        }
      }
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
    fun inWindow(ts: Long): Boolean =
      (startDate == null || ts >= startDate) && (endDate == null || ts <= endDate)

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
      (startDate == null || entry.entryDate >= startDate) &&
      (endDate == null || entry.entryDate <= endDate)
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
