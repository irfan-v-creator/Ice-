package com.example.domain.engine

import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.ReturnCondition
import java.math.BigInteger

data class PurchaseLineAllocationInput(
  val grossLineTotalPaise: Long,
  val itemDiscountPaise: Long = 0L,
  val quantityPieces: Int
)

data class PurchaseLineAllocationOutput(
  val grossLineTotalPaise: Long,
  val itemDiscountPaise: Long,
  val netBeforeInvoiceDiscountPaise: Long,
  val allocatedInvoiceDiscountPaise: Long,
  val netAfterInvoiceDiscountPaise: Long,
  val allocatedAcquisitionChargePaise: Long,
  val effectiveLandedTotalCostPaise: Long,
  val nonInventoryExpenseReclassifiedPaise: Long,
  val roundedDisplayCostPerPiecePaise: Long
)

data class PurchaseCostAllocationResult(
  val lines: List<PurchaseLineAllocationOutput>,
  val netMerchandiseAfterDiscountPaise: Long,
  val capitalizedChargesAllocatedPaise: Long,
  val nonInventoryChargesTotalPaise: Long,
  val totalEffectiveLandedCostPaise: Long,
  val isZeroValueFreightReclassified: Boolean,
  val chargeProvenance: ChargeClassificationProvenance
)

data class SalesReturnLineAllocation(
  val returnQuantityPieces: Int,
  val returnCreditPaise: Long,
  val costConsumedPaise: Long,
  val costRestoredToSaleablePaise: Long,
  val costNonSaleablePaise: Long
)

object CostAllocationEngine {

  /**
   * Exact integer pro-rata allocation using BigInteger with deterministic largest-remainder tie-breaking
   * (sorted by descending remainder, then earliest line index).
   * Guarantees sum(output) == totalToAllocatePaise when weights is non-empty.
   * Handles both non-negative and negative totals safely without floating-point rounding drift.
   */
  fun allocateProRata(
    totalToAllocatePaise: Long,
    weights: List<Long>
  ): List<Long> {
    if (weights.isEmpty()) return emptyList()
    if (totalToAllocatePaise == 0L) return List(weights.size) { 0L }

    val sign = if (totalToAllocatePaise < 0L) -1L else 1L
    val absTotal = kotlin.math.abs(totalToAllocatePaise)

    val safeWeights = weights.map { it.coerceAtLeast(0L) }
    val totalWeightBig = safeWeights.fold(BigInteger.ZERO) { acc, w -> acc.add(BigInteger.valueOf(w)) }

    if (totalWeightBig == BigInteger.ZERO) {
      val count = weights.size.toLong()
      val base = absTotal / count
      val rem = (absTotal % count).toInt()
      return List(weights.size) { idx ->
        val allocated = if (idx < rem) base + 1L else base
        allocated * sign
      }
    }

    val totalBig = BigInteger.valueOf(absTotal)
    val floors = LongArray(weights.size)
    val remainders = ArrayList<Pair<Int, BigInteger>>(weights.size)
    var sumFloor = 0L

    safeWeights.forEachIndexed { idx, w ->
      val prod = totalBig.multiply(BigInteger.valueOf(w))
      val divRem = prod.divideAndRemainder(totalWeightBig)
      val floorVal = divRem[0].toLong()
      floors[idx] = floorVal
      sumFloor += floorVal
      remainders += idx to divRem[1]
    }

    var leftover = (absTotal - sumFloor).toInt()
    if (leftover > 0) {
      val ranked = remainders.sortedWith(
        compareByDescending<Pair<Int, BigInteger>> { it.second }.thenBy { it.first }
      )
      var i = 0
      while (leftover > 0 && i < ranked.size) {
        floors[ranked[i].first] += 1L
        leftover--
        i++
      }
    }

    return floors.map { it * sign }
  }

  /**
   * Computes Actual Landed Cost per purchase line with:
   * - Pro-rata invoice discount deduction
   * - Explicit separation of capitalized acquisition charges vs non-inventory charges
   * - Owner-approved Option B for Zero-Value Purchase Freight:
   *   When net merchandise value after discounts == 0L, ALL acquisition/freight charges are
   *   reclassified to non-inventory expense (effective landed inventory cost = 0L, never divided by qty).
   */
  fun allocatePurchaseLandedCost(
    lines: List<PurchaseLineAllocationInput>,
    invoiceDiscountPaise: Long = 0L,
    capitalizedAcquisitionChargesPaise: Long = 0L,
    nonInventoryChargesPaise: Long = 0L
  ): PurchaseCostAllocationResult {
    require(lines.isNotEmpty()) { "Purchase must contain at least one item line." }
    require(invoiceDiscountPaise >= 0L) { "Invoice discount cannot be negative." }
    require(capitalizedAcquisitionChargesPaise >= 0L) { "Capitalized acquisition charges cannot be negative." }
    require(nonInventoryChargesPaise >= 0L) { "Non-inventory charges cannot be negative." }

    val netBeforeInvoiceDiscount = lines.map { line ->
      require(line.grossLineTotalPaise >= 0L) { "Line total cannot be negative." }
      require(line.itemDiscountPaise >= 0L) { "Item discount cannot be negative." }
      require(line.quantityPieces > 0) { "Line quantity in pieces must be positive." }
      (line.grossLineTotalPaise - line.itemDiscountPaise).coerceAtLeast(0L)
    }

    val sumNetBeforeDiscount = netBeforeInvoiceDiscount.sum()
    val effectiveDiscount = invoiceDiscountPaise.coerceAtMost(sumNetBeforeDiscount)
    val allocatedDiscounts = if (sumNetBeforeDiscount > 0L) {
      allocateProRata(effectiveDiscount, netBeforeInvoiceDiscount)
    } else {
      List(lines.size) { 0L }
    }

    val netAfterInvoiceDiscount = netBeforeInvoiceDiscount.mapIndexed { idx, net ->
      (net - allocatedDiscounts[idx]).coerceAtLeast(0L)
    }
    val totalNetMerchandise = netAfterInvoiceDiscount.sum()

    // ZERO-VALUE PURCHASE FREIGHT = OPTION B (NON-INVENTORY EXPENSE)
    val zeroValueFreightReclassified = totalNetMerchandise == 0L && capitalizedAcquisitionChargesPaise > 0L
    val allocatedCapCharges: List<Long>
    val reclassifiedChargesPerLine: List<Long>
    val effectiveCapitalizedTotal: Long
    val effectiveNonInventoryTotal: Long

    if (totalNetMerchandise == 0L) {
      allocatedCapCharges = List(lines.size) { 0L }
      reclassifiedChargesPerLine = if (capitalizedAcquisitionChargesPaise > 0L) {
        allocateProRata(
          capitalizedAcquisitionChargesPaise,
          lines.map { it.quantityPieces.toLong() }
        )
      } else {
        List(lines.size) { 0L }
      }
      effectiveCapitalizedTotal = 0L
      effectiveNonInventoryTotal = nonInventoryChargesPaise + capitalizedAcquisitionChargesPaise
    } else {
      allocatedCapCharges = allocateProRata(capitalizedAcquisitionChargesPaise, netAfterInvoiceDiscount)
      reclassifiedChargesPerLine = List(lines.size) { 0L }
      effectiveCapitalizedTotal = capitalizedAcquisitionChargesPaise
      effectiveNonInventoryTotal = nonInventoryChargesPaise
    }

    val outputLines = lines.mapIndexed { idx, line ->
      val landed = if (totalNetMerchandise == 0L) {
        0L
      } else {
        netAfterInvoiceDiscount[idx] + allocatedCapCharges[idx]
      }
      val displayUnitCost = if (line.quantityPieces > 0) {
        landed / line.quantityPieces.toLong()
      } else {
        0L
      }
      PurchaseLineAllocationOutput(
        grossLineTotalPaise = line.grossLineTotalPaise,
        itemDiscountPaise = line.itemDiscountPaise,
        netBeforeInvoiceDiscountPaise = netBeforeInvoiceDiscount[idx],
        allocatedInvoiceDiscountPaise = allocatedDiscounts[idx],
        netAfterInvoiceDiscountPaise = netAfterInvoiceDiscount[idx],
        allocatedAcquisitionChargePaise = allocatedCapCharges[idx],
        effectiveLandedTotalCostPaise = landed,
        nonInventoryExpenseReclassifiedPaise = reclassifiedChargesPerLine[idx],
        roundedDisplayCostPerPiecePaise = displayUnitCost
      )
    }

    val chargeProvenance = when {
      zeroValueFreightReclassified -> ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE
      capitalizedAcquisitionChargesPaise > 0L || nonInventoryChargesPaise > 0L ->
        ChargeClassificationProvenance.EXPLICIT_V6_CLASSIFIED
      else -> ChargeClassificationProvenance.NONE
    }

    return PurchaseCostAllocationResult(
      lines = outputLines,
      netMerchandiseAfterDiscountPaise = totalNetMerchandise,
      capitalizedChargesAllocatedPaise = effectiveCapitalizedTotal,
      nonInventoryChargesTotalPaise = effectiveNonInventoryTotal,
      totalEffectiveLandedCostPaise = outputLines.sumOf { it.effectiveLandedTotalCostPaise },
      isZeroValueFreightReclassified = zeroValueFreightReclassified,
      chargeProvenance = chargeProvenance
    )
  }

  /**
   * Conserves exact batch total cost during partial or full FEFO dispatch so
   * cumulative COGS over the life of a batch equals initialTotalPurchaseCostPaise with zero paise loss.
   */
  fun computeBatchDispatchCost(
    dispatchPieces: Int,
    batchRemainingPieces: Int,
    batchRemainingTotalCostPaise: Long
  ): Long {
    require(dispatchPieces >= 0) { "Dispatch pieces cannot be negative: $dispatchPieces" }
    require(batchRemainingPieces >= 0) { "Batch remaining pieces cannot be negative: $batchRemainingPieces" }
    require(dispatchPieces <= batchRemainingPieces) {
      "Cannot dispatch $dispatchPieces pieces from batch with only $batchRemainingPieces remaining."
    }
    if (dispatchPieces == 0 || batchRemainingTotalCostPaise <= 0L) return 0L
    if (dispatchPieces == batchRemainingPieces) return batchRemainingTotalCostPaise

    return BigInteger.valueOf(batchRemainingTotalCostPaise)
      .multiply(BigInteger.valueOf(dispatchPieces.toLong()))
      .divide(BigInteger.valueOf(batchRemainingPieces.toLong()))
      .toLong()
  }

  /**
   * Computes Discounted Sales Return credit (Owner Decision Option A: pro-rated net after invoice discount)
   * and exact order-independent cumulative COGS consumption vs saleable restoration.
   */
  fun computeSalesReturnLine(
    originalQuantityPieces: Int,
    previouslyReturnedPieces: Int,
    returnQuantityPieces: Int,
    netRefundableLineTotalPaise: Long,
    previouslyReturnedCreditAmountPaise: Long,
    allocatedCogsPaise: Long,
    previouslyReturnedTotalCogsConsumedPaise: Long,
    condition: ReturnCondition
  ): SalesReturnLineAllocation {
    require(originalQuantityPieces > 0) { "Original quantity must be positive." }
    require(previouslyReturnedPieces in 0..originalQuantityPieces) {
      "Previously returned pieces ($previouslyReturnedPieces) exceed original ($originalQuantityPieces)."
    }
    val remainingReturnablePieces = originalQuantityPieces - previouslyReturnedPieces
    require(returnQuantityPieces in 1..remainingReturnablePieces) {
      "Return quantity ($returnQuantityPieces) must be within remaining returnable pieces ($remainingReturnablePieces)."
    }

    val remainingCreditPool = (netRefundableLineTotalPaise - previouslyReturnedCreditAmountPaise).coerceAtLeast(0L)
    val returnCredit = if (returnQuantityPieces == remainingReturnablePieces) {
      remainingCreditPool
    } else {
      BigInteger.valueOf(remainingCreditPool)
        .multiply(BigInteger.valueOf(returnQuantityPieces.toLong()))
        .divide(BigInteger.valueOf(remainingReturnablePieces.toLong()))
        .toLong()
    }

    val remainingCogsPool = (allocatedCogsPaise - previouslyReturnedTotalCogsConsumedPaise).coerceAtLeast(0L)
    val costConsumed = if (returnQuantityPieces == remainingReturnablePieces) {
      remainingCogsPool
    } else {
      BigInteger.valueOf(remainingCogsPool)
        .multiply(BigInteger.valueOf(returnQuantityPieces.toLong()))
        .divide(BigInteger.valueOf(remainingReturnablePieces.toLong()))
        .toLong()
    }

    val isSaleable = condition == ReturnCondition.RESELLABLE
    return SalesReturnLineAllocation(
      returnQuantityPieces = returnQuantityPieces,
      returnCreditPaise = returnCredit,
      costConsumedPaise = costConsumed,
      costRestoredToSaleablePaise = if (isSaleable) costConsumed else 0L,
      costNonSaleablePaise = if (isSaleable) 0L else costConsumed
    )
  }
}
