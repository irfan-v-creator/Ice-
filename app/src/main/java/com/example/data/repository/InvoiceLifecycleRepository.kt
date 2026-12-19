package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.FinancialAdjustmentEventEntity
import com.example.data.local.entity.FinancialAuditLogEntity
import com.example.data.local.entity.PaymentAllocationEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.PurchaseInvoiceItemEntity
import com.example.data.local.entity.RefundRecordEntity
import com.example.data.local.entity.SalesInvoiceItemEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.SubledgerEntryEntity
import com.example.domain.engine.CostAllocationEngine
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PurchaseLineAllocationInput
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.AuditOperationType
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.DiscountType
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialAdjustmentEventType
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.FinancialOperationScope
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.NoteStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PurchaseInvoiceDetail
import com.example.domain.model.RefundExecutionStatus
import com.example.domain.model.RefundSourceType
import com.example.domain.model.SalesInvoiceDetail
import com.example.domain.model.StockMovementType
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.UnitType
import com.example.session.SessionMutationGate
import com.example.session.guardSessionMutation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.util.UUID

class InvoiceLifecycleRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val salesDao = db.salesInvoiceDao()
  private val salesItemDao = db.salesInvoiceItemDao()
  private val purchaseDao = db.purchaseInvoiceDao()
  private val purchaseItemDao = db.purchaseInvoiceItemDao()
  private val batchDao = db.productBatchDao()
  private val movementDao = db.stockMovementDao()
  private val subledgerDao = db.subledgerDao()
  private val allocationDao = db.paymentAllocationDao()
  private val customerDao = db.customerDao()
  private val supplierDao = db.supplierDao()
  private val productDao = db.productDao()
  private val unitDao = db.productUnitDao()
  private val salesReturnDao = db.salesReturnDao()
  private val purchaseReturnDao = db.purchaseReturnDao()
  private val noteDao = db.creditDebitNoteDao()
  private val refundDao = db.refundRecordDao()
  private val auditDao = db.financialAuditLogDao()
  private val baselineDao = db.financialInvoiceBaselineDao()
  private val adjustmentEventDao = db.financialAdjustmentEventDao()
  private val operationDao = db.financialOperationDao()

  val allBaselines: Flow<List<FinancialInvoiceBaseline>> = baselineDao.observeAll().map { list ->
    list.map { it.toDomain() }
  }

  val allAdjustmentEvents: Flow<List<FinancialAdjustmentEvent>> = adjustmentEventDao.observeAll().map { list ->
    list.map { it.toDomain() }
  }

  data class EditSalesLineRequest(
    val productId: Long,
    val productNameSnapshot: String = "",
    val quantityPieces: Int,
    val unitPricePaise: Long,
    val unitType: UnitType = UnitType.PIECE,
    val unitQuantity: Int = quantityPieces,
    val unitRatePaise: Long = unitPricePaise,
    val itemDiscountPaise: Long = 0L,
    val isLogicalUnitRateExplicit: Boolean = false,
    val piecesPerBoxSnapshot: Int? = null,
    val boxesPerCartonSnapshot: Int? = null,
    val packSizeProvenance: PackSizeProvenance? = null
  )

  data class EditSalesInvoiceRequest(
    val invoiceId: Long,
    val expectedRevisionVersion: Int,
    val customerId: Long,
    val partyNameSnapshot: String,
    val partyPhoneSnapshot: String,
    val partyAddressSnapshot: String,
    val invoiceDate: Long,
    val dueDate: Long,
    val discountType: DiscountType,
    val discountValueRaw: Long,
    val additionalChargesPaise: Long,
    val paymentMethod: PaymentMethod?,
    val notes: String,
    val lines: List<EditSalesLineRequest>,
    val allowExpired: Boolean = false,
    val allowCreditLimitOverride: Boolean = false,
    val requestedAdvanceRetentionPaise: Long? = null,
    val refundPaymentMethod: PaymentMethod = PaymentMethod.CASH,
    val reason: String,
    val idempotencyKey: String? = null
  )

  data class EditPurchaseLineRequest(
    val productId: Long,
    val productNameSnapshot: String = "",
    val batchNumber: String,
    val expiryDate: Long,
    val quantityPieces: Int,
    val costPerPiecePaise: Long,
    val unitType: UnitType = UnitType.PIECE,
    val unitQuantity: Int = quantityPieces,
    val unitRatePaise: Long = costPerPiecePaise,
    val itemDiscountPaise: Long = 0L,
    val piecesPerBoxSnapshot: Int? = null,
    val boxesPerCartonSnapshot: Int? = null,
    val packSizeProvenance: PackSizeProvenance? = null
  )

  data class EditPurchaseInvoiceRequest(
    val invoiceId: Long,
    val expectedRevisionVersion: Int,
    val supplierId: Long,
    val partyNameSnapshot: String,
    val partyPhoneSnapshot: String,
    val partyAddressSnapshot: String,
    val invoiceDate: Long,
    val dueDate: Long,
    val discountType: DiscountType,
    val discountValueRaw: Long,
    val additionalChargesPaise: Long,
    val capitalizedAcquisitionChargesPaise: Long? = null,
    val nonInventoryChargesPaise: Long = 0L,
    val paymentMethod: PaymentMethod?,
    val notes: String,
    val lines: List<EditPurchaseLineRequest>,
    val allowCreditLimitOverride: Boolean = false,
    val requestedAdvanceRetentionPaise: Long? = null,
    val refundPaymentMethod: PaymentMethod = PaymentMethod.CASH,
    val reason: String,
    val idempotencyKey: String? = null
  )

  suspend fun getSalesInvoiceDetail(invoiceId: Long): SalesInvoiceDetail? {
    val entity = salesDao.getById(invoiceId) ?: return null
    val customer = customerDao.getCustomerSync(entity.customerId)?.toDomain()
    val items = salesItemDao.getItemsForInvoiceSync(invoiceId).map { it.toDomain() }
    val allocations = allocationDao.getForInvoiceSync(PartyType.CUSTOMER, invoiceId).map { it.toDomain() }
    val returns = salesReturnDao.getForInvoiceSync(invoiceId).map { it.toDomain() }
    val returnedItems = salesReturnDao.getReturnedItemsForInvoiceSync(invoiceId)
    val returnedByProd = returnedItems.groupBy { it.productId }.mapValues { (_, list) -> list.sumOf { it.quantityPieces } }
    val returnedByOrigItem = returnedItems.mapNotNull { r -> r.originalSalesInvoiceItemId?.let { id -> id to r.quantityPieces } }
      .groupBy({ it.first }, { it.second })
      .mapValues { (_, list) -> list.sum() }
    val returnedByInvoiceItemId = items.associate { item ->
      item.id to maxOf(item.returnedQuantityPieces, returnedByOrigItem[item.id] ?: 0)
    }
    val notesList = noteDao.getForInvoiceSync(PartyType.CUSTOMER, invoiceId).map { it.toDomain() }
    val refunds = refundDao.getForSourceSync(RefundSourceType.INVOICE_EDIT_EXCESS, invoiceId) +
      refundDao.getForSourceSync(RefundSourceType.INVOICE_CANCEL, invoiceId)
    val auditLogs = auditDao.getForEntitySync("SALES_INVOICE", invoiceId).map { it.toDomain() }
    return SalesInvoiceDetail(
      invoice = entity.toDomain(),
      customer = customer,
      items = items,
      allocations = allocations,
      returns = returns,
      notesList = notesList,
      refunds = refunds.map { it.toDomain() },
      auditLogs = auditLogs,
      returnedQtyByProductId = returnedByProd,
      returnedQtyByInvoiceItemId = returnedByInvoiceItemId,
      totalReturnedAmountPaise = returns.sumOf { it.totalReturnAmountPaise }
    )
  }

  suspend fun getPurchaseInvoiceDetail(invoiceId: Long): PurchaseInvoiceDetail? {
    val entity = purchaseDao.getById(invoiceId) ?: return null
    val supplier = supplierDao.getSupplierSync(entity.supplierId)?.toDomain()
    val items = purchaseItemDao.getItemsForInvoiceSync(invoiceId).map { it.toDomain() }
    val batches = batchDao.getBatchesByPurchaseInvoiceSync(invoiceId)
    val soldMap = batches.associate { b ->
      b.batchNumber to (b.initialQuantityPieces - b.currentQuantityPieces).coerceAtLeast(0)
    }
    val allocations = allocationDao.getForInvoiceSync(PartyType.SUPPLIER, invoiceId).map { it.toDomain() }
    val returns = purchaseReturnDao.getForInvoiceSync(invoiceId).map { it.toDomain() }
    val returnedItems = purchaseReturnDao.getReturnedItemsForInvoiceSync(invoiceId)
    val returnedByProd = returnedItems.groupBy { it.productId }.mapValues { (_, list) -> list.sumOf { it.quantityPieces } }
    val returnedByOrigItem = returnedItems.mapNotNull { r -> r.originalPurchaseInvoiceItemId?.let { id -> id to r.quantityPieces } }
      .groupBy({ it.first }, { it.second })
      .mapValues { (_, list) -> list.sum() }
    val returnedByInvoiceItemId = items.associate { item ->
      item.id to maxOf(item.returnedQuantityPieces, returnedByOrigItem[item.id] ?: 0)
    }
    val notesList = noteDao.getForInvoiceSync(PartyType.SUPPLIER, invoiceId).map { it.toDomain() }
    val refunds = refundDao.getForSourceSync(RefundSourceType.INVOICE_EDIT_EXCESS, invoiceId) +
      refundDao.getForSourceSync(RefundSourceType.INVOICE_CANCEL, invoiceId)
    val auditLogs = auditDao.getForEntitySync("PURCHASE_INVOICE", invoiceId).map { it.toDomain() }
    return PurchaseInvoiceDetail(
      invoice = entity.toDomain(),
      supplier = supplier,
      items = items,
      batches = batches.map { it.toDomain() },
      soldQtyByBatchNumber = soldMap,
      allocations = allocations,
      returns = returns,
      notesList = notesList,
      refunds = refunds.map { it.toDomain() },
      auditLogs = auditLogs,
      returnedQtyByProductId = returnedByProd,
      returnedQtyByInvoiceItemId = returnedByInvoiceItemId,
      totalReturnedAmountPaise = returns.sumOf { it.totalReturnAmountPaise }
    )
  }

  suspend fun editSalesInvoice(req: EditSalesInvoiceRequest) = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val normalizedIdemKey = req.idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      buildString {
        append("ESALE|").append(req.invoiceId).append('|').append(req.expectedRevisionVersion)
        append('|').append(req.customerId).append('|').append(req.invoiceDate)
        append('|').append(req.discountType.name).append('|').append(req.discountValueRaw)
        append('|').append(req.additionalChargesPaise).append('|').append(req.reason.trim())
        req.lines.forEach {
          append(';').append(it.productId).append(':').append(it.quantityPieces)
          append(':').append(it.unitPricePaise).append(':').append(it.unitType.name)
          append(':').append(it.unitQuantity).append(':').append(it.unitRatePaise)
          append(':').append(it.itemDiscountPaise).append(':').append(it.isLogicalUnitRateExplicit)
          append(':').append(it.piecesPerBoxSnapshot ?: "").append(':').append(it.boxesPerCartonSnapshot ?: "")
          append(':').append(it.packSizeProvenance?.name ?: "")
        }
      }
    )
    if (normalizedIdemKey != null) {
      when (FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.EDIT_SALES_INVOICE,
        idempotencyKey = normalizedIdemKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction
        IdempotencyCheckResult.ProceedNew -> Unit
      }
    }

    val cleanReason = req.reason.trim()
    require(cleanReason.isNotBlank()) { "Reason for editing the invoice is mandatory" }
    require(req.lines.isNotEmpty()) { "Sales invoice must keep at least one item line" }

    val existing = salesDao.getById(req.invoiceId)
      ?: throw IllegalArgumentException("Sales invoice #${req.invoiceId} not found")
    require(existing.invoiceStatus == InvoiceStatus.ACTIVE) {
      "Cancelled invoice #${existing.invoiceNumber} cannot be edited"
    }
    if (existing.revisionVersion != req.expectedRevisionVersion) {
      throw IllegalStateException("Invoice was modified concurrently. Please reopen and retry.")
    }

    val targetCustomer = customerDao.getCustomerSync(req.customerId)
      ?: throw IllegalArgumentException("Customer #${req.customerId} not found")
    val isCustomerTransfer = req.customerId != existing.customerId

    val existingReturns = salesReturnDao.getForInvoiceSync(existing.id)
    if (existingReturns.isNotEmpty()) {
      throw IllegalStateException(
        "Sales invoice #${existing.invoiceNumber} already has ${existingReturns.size} sales return(s). Editing an invoice after returns are posted would break line-item return credit and COGS tracking."
      )
    }
    val existingNotes = noteDao.getForInvoiceSync(PartyType.CUSTOMER, existing.id)
    val activeLinkedNotes = existingNotes.filter { it.status != NoteStatus.CANCELLED }
    if (activeLinkedNotes.isNotEmpty()) {
      throw IllegalStateException(
        "Sales invoice #${existing.invoiceNumber} has ${activeLinkedNotes.size} active credit/debit note(s) linked and cannot be edited until those notes are resolved or cancelled."
      )
    }

    req.lines.forEach { line ->
      require(line.quantityPieces > 0) { "Item quantity must be positive" }
      require(line.unitQuantity > 0) { "Logical unit quantity must be positive" }
      require(line.unitPricePaise >= 0L) { "Unit price cannot be negative" }
      require(line.unitRatePaise >= 0L) { "Unit rate cannot be negative" }
      require(line.itemDiscountPaise >= 0L) { "Item discount cannot be negative" }
      val expectedGross = try {
        if (line.isLogicalUnitRateExplicit && line.unitType != UnitType.PIECE) {
          Math.multiplyExact(line.unitQuantity.toLong(), line.unitRatePaise)
        } else {
          Math.multiplyExact(line.quantityPieces.toLong(), line.unitPricePaise)
        }
      } catch (_: ArithmeticException) {
        throw IllegalArgumentException("Sales line total exceeds 64-bit integer range")
      }
      require(line.itemDiscountPaise <= expectedGross) {
        "Item discount cannot exceed gross sales line amount"
      }
    }

    val now = System.currentTimeMillis()
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("sales_invoices" to existing.id.toString())
    val oldItems = salesItemDao.getItemsForInvoiceSync(existing.id)
    var oldTotalCogsPaise = 0L

    // 1. Restore old dispatched quantities & exact remainingTotalCostPaise back into their batches before re-allocating FEFO
    for (oldItem in oldItems) {
      val batch = batchDao.getById(oldItem.batchId)
      val effectiveOldItemCogs = if (oldItem.allocatedCogsPaise > 0L ||
        oldItem.cogsProvenance == CostProvenance.EXACT_V6 ||
        oldItem.cogsProvenance == CostProvenance.ZERO_VALUE_FREE_STOCK
      ) {
        oldItem.allocatedCogsPaise
      } else {
        oldItem.quantityPieces.toLong() * (batch?.purchaseCostPerPiecePaise ?: 0L)
      }
      oldTotalCogsPaise += effectiveOldItemCogs
      val restoreCostPaise = (effectiveOldItemCogs - oldItem.returnedSaleableCogsRestoredPaise).coerceAtLeast(0L)
      if (batch != null) {
        batchDao.update(
          batch.copy(
            isActive = true,
            currentQuantityPieces = batch.currentQuantityPieces + oldItem.quantityPieces,
            remainingTotalCostPaise = batch.remainingTotalCostPaise + restoreCostPaise
          )
        )
        touchedMembers.add("product_batches" to batch.id.toString())
        val moveUnitCost = if (oldItem.quantityPieces > 0 && restoreCostPaise > 0L) {
          restoreCostPaise / oldItem.quantityPieces.toLong()
        } else {
          batch.purchaseCostPerPiecePaise
        }
        val revMovId = movementDao.insert(
          StockMovementEntity(
            productId = oldItem.productId,
            batchId = oldItem.batchId,
            movementType = StockMovementType.STOCK_ADJUSTMENT,
            quantityPieces = oldItem.quantityPieces,
            unitCostPaise = moveUnitCost,
            referenceType = "SALES_INVOICE_EDIT_REVERSAL",
            referenceId = existing.id,
            movementDate = now,
            notes = "Restored stock prior to edit on #${existing.invoiceNumber}",
            createdAt = now
          )
        )
        touchedMembers.add("stock_movements" to revMovId.toString())
      }
    }
    salesItemDao.deleteForInvoice(existing.id)

    // 2. Allocate FEFO for updated lines cleanly with exact cost conservation & pro-rata splits
    val remainingBatchPieces = mutableMapOf<Long, Int>()
    val remainingBatchCosts = mutableMapOf<Long, Long>()
    val preparedRaw = mutableListOf<Triple<SalesInvoiceItemEntity, Long, Long>>()
    var newSubtotalPaise = 0L
    var newTotalCogsPaise = 0L

    for (line in req.lines) {
      require(line.quantityPieces > 0) { "Item quantity must be positive" }
      require(line.unitPricePaise >= 0) { "Unit price cannot be negative" }
      require(line.itemDiscountPaise >= 0) { "Item discount cannot be negative" }
      val prodName = line.productNameSnapshot.ifBlank {
        productDao.getProductSync(line.productId)?.name ?: "Product #${line.productId}"
      }
      val unitSnapshot = unitDao.getForProductSync(line.productId)
      val availableBatches = batchDao.getActiveBatchesForProductSync(line.productId).map { entity ->
        val effQty = remainingBatchPieces.getOrPut(entity.id) { entity.currentQuantityPieces }
        val effCost = remainingBatchCosts.getOrPut(entity.id) { entity.remainingTotalCostPaise }
        entity.toDomain().copy(currentQuantityPieces = effQty, remainingTotalCostPaise = effCost)
      }
      val fefo = FefoInventoryEngine.allocateFefo(
        requestedPieces = line.quantityPieces,
        availableBatches = availableBatches,
        allowExpired = req.allowExpired,
        currentTimestamp = req.invoiceDate
      )
      if (fefo.remainingUnfulfilledPieces > 0) {
        throw IllegalStateException(
          "Insufficient stock for '$prodName'. Requested: ${line.quantityPieces} pcs, available: ${fefo.fulfilledPieces} pcs."
        )
      }

      val lineGroupId = UUID.randomUUID().toString()
      val snapPiecesPerBox: Int?
      val snapBoxesPerCarton: Int?
      val snapProvenance: PackSizeProvenance
      when (line.unitType) {
        UnitType.PIECE -> {
          snapPiecesPerBox = null
          snapBoxesPerCarton = null
          snapProvenance = PackSizeProvenance.NOT_APPLICABLE_PIECE
        }
        UnitType.BOX -> {
          val derived = if (line.unitQuantity > 0 && line.quantityPieces % line.unitQuantity == 0) {
            line.quantityPieces / line.unitQuantity
          } else null
          val ppb = line.piecesPerBoxSnapshot ?: if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) null else unitSnapshot?.piecesPerBox ?: derived
          if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && (ppb == null || ppb <= 0)) {
            throw IllegalStateException(
              "Historical Box conversion size is unavailable for legacy line '$prodName'. Cannot safely save Box line without fabricating pack ratio."
            )
          }
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = null
          snapProvenance = if (ppb != null && ppb > 0) PackSizeProvenance.EXACT_V6 else PackSizeProvenance.UNAVAILABLE_LEGACY
        }
        UnitType.CARTON -> {
          val ppb = line.piecesPerBoxSnapshot ?: if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) null else unitSnapshot?.piecesPerBox
          val bpc = line.boxesPerCartonSnapshot ?: if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) null else unitSnapshot?.boxesPerCarton
          if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && (ppb == null || ppb <= 0 || bpc == null || bpc <= 0)) {
            throw IllegalStateException(
              "Historical Carton conversion sizes are unavailable for legacy line '$prodName'. Cannot safely save Carton line without fabricating pack ratio."
            )
          }
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = bpc
          snapProvenance = if (ppb != null && ppb > 0 && bpc != null && bpc > 0) {
            PackSizeProvenance.EXACT_V6
          } else {
            PackSizeProvenance.UNAVAILABLE_LEGACY
          }
        }
      }

      val splitNetLineTotals: List<Long>
      val splitDiscounts: List<Long>
      if (line.isLogicalUnitRateExplicit && line.unitType != UnitType.PIECE) {
        val logicalGross = Math.multiplyExact(line.unitQuantity.toLong(), line.unitRatePaise)
        val effectiveDisc = line.itemDiscountPaise.coerceAtMost(logicalGross)
        val logicalNet = (logicalGross - effectiveDisc).coerceAtLeast(0L)
        val pieceWeights = fefo.allocations.map { it.quantityPiecesToIssue.toLong() }
        splitNetLineTotals = CostAllocationEngine.allocateProRata(logicalNet, pieceWeights)
        splitDiscounts = CostAllocationEngine.allocateProRata(effectiveDisc, pieceWeights)
      } else {
        var itemDiscountLeft = line.itemDiscountPaise
        val nets = mutableListOf<Long>()
        val discs = mutableListOf<Long>()
        fefo.allocations.forEachIndexed { idx, alloc ->
          val rawTotal = Math.multiplyExact(alloc.quantityPiecesToIssue.toLong(), line.unitPricePaise)
          val sliceDisc = if (idx == fefo.allocations.lastIndex) {
            itemDiscountLeft.coerceAtMost(rawTotal)
          } else 0L
          itemDiscountLeft -= sliceDisc
          discs += sliceDisc
          nets += (rawTotal - sliceDisc).coerceAtLeast(0L)
        }
        splitNetLineTotals = nets
        splitDiscounts = discs
      }

      fefo.allocations.forEachIndexed { idx, alloc ->
        val currentLeftPieces = remainingBatchPieces[alloc.batch.id] ?: alloc.batch.currentQuantityPieces
        val currentLeftCost = remainingBatchCosts[alloc.batch.id] ?: alloc.batch.remainingTotalCostPaise
        val sliceCogs = CostAllocationEngine.computeBatchDispatchCost(
          dispatchPieces = alloc.quantityPiecesToIssue,
          batchRemainingPieces = currentLeftPieces,
          batchRemainingTotalCostPaise = currentLeftCost
        )
        val newLeftCost = (currentLeftCost - sliceCogs).coerceAtLeast(0L)
        remainingBatchPieces[alloc.batch.id] = currentLeftPieces - alloc.quantityPiecesToIssue
        remainingBatchCosts[alloc.batch.id] = newLeftCost
        newTotalCogsPaise += sliceCogs

        val netLineTotal = splitNetLineTotals[idx]
        val sliceDiscount = splitDiscounts[idx]
        newSubtotalPaise = try {
          Math.addExact(newSubtotalPaise, netLineTotal)
        } catch (_: ArithmeticException) {
          throw IllegalArgumentException("Sales invoice subtotal exceeds 64-bit integer range")
        }

        val avgUnitCogs = if (alloc.quantityPiecesToIssue > 0) {
          sliceCogs / alloc.quantityPiecesToIssue.toLong()
        } else alloc.batch.purchaseCostPerPiecePaise

        preparedRaw.add(
          Triple(
            SalesInvoiceItemEntity(
              salesInvoiceId = existing.id,
              productId = line.productId,
              batchId = alloc.batch.id,
              quantityPieces = alloc.quantityPiecesToIssue,
              unitPricePaise = line.unitPricePaise,
              lineTotalPaise = netLineTotal,
              productNameSnapshot = prodName,
              unitType = line.unitType,
              unitQuantity = if (idx == 0 && fefo.allocations.size == 1) line.unitQuantity else alloc.quantityPiecesToIssue,
              unitRatePaise = if (idx == 0 && fefo.allocations.size == 1) line.unitRatePaise else line.unitPricePaise,
              itemDiscountPaise = sliceDiscount,
              lineGroupId = lineGroupId,
              logicalUnitType = line.unitType,
              logicalUnitQuantity = line.unitQuantity,
              logicalUnitRatePaise = line.unitRatePaise,
              allocatedInvoiceDiscountPaise = 0L,
              netRefundableLineTotalPaise = netLineTotal,
              allocatedCogsPaise = sliceCogs,
              cogsProvenance = CostProvenance.EXACT_V6,
              piecesPerBoxSnapshot = snapPiecesPerBox,
              boxesPerCartonSnapshot = snapBoxesPerCarton,
              packSizeProvenance = snapProvenance
            ),
            avgUnitCogs,
            sliceCogs
          )
        )
      }
    }

    val totals = SubledgerCalculationEngine.computeInvoiceTotals(
      subtotalPaise = newSubtotalPaise,
      discountType = req.discountType,
      discountValueRaw = req.discountValueRaw,
      additionalChargesPaise = req.additionalChargesPaise
    )
    val newTotalPaise = totals.totalAmountPaise

    val allocatedInvoiceDiscounts = CostAllocationEngine.allocateProRata(
      totalToAllocatePaise = totals.discountAmountPaise,
      weights = preparedRaw.map { it.first.lineTotalPaise }
    )
    val preparedItems = preparedRaw.mapIndexed { idx, (entity, unitCost, sliceCogs) ->
      val allocDisc = allocatedInvoiceDiscounts[idx].coerceAtMost(entity.lineTotalPaise)
      val netRefundable = (entity.lineTotalPaise - allocDisc).coerceAtLeast(0L)
      Triple(
        entity.copy(
          allocatedInvoiceDiscountPaise = allocDisc,
          netRefundableLineTotalPaise = netRefundable
        ),
        unitCost,
        sliceCogs
      )
    }

    // Insert new items & deduct batch inventory + remainingTotalCostPaise atomically
    for ((entity, costPerPiece, sliceCogs) in preparedItems) {
      salesItemDao.insertAll(listOf(entity))
      val deducted = batchDao.deductStockIfAvailable(entity.batchId, entity.quantityPieces)
      if (deducted != 1) {
        throw IllegalStateException("Concurrent stock change on batch #${entity.batchId}; edit rolled back.")
      }
      val batchAfter = batchDao.getById(entity.batchId)!!
      batchDao.update(
        batchAfter.copy(
          remainingTotalCostPaise = (batchAfter.remainingTotalCostPaise - sliceCogs).coerceAtLeast(0L)
        )
      )
      touchedMembers.add("product_batches" to entity.batchId.toString())
      val dispMovId = movementDao.insert(
        StockMovementEntity(
          productId = entity.productId,
          batchId = entity.batchId,
          movementType = StockMovementType.SALE_DISPATCH,
          quantityPieces = -entity.quantityPieces,
          unitCostPaise = costPerPiece,
          referenceType = "SALES_INVOICE_EDIT",
          referenceId = existing.id,
          movementDate = req.invoiceDate,
          notes = "Edited dispatch via #${existing.invoiceNumber}",
          createdAt = now
        )
      )
      touchedMembers.add("stock_movements" to dispMovId.toString())
    }
    salesItemDao.getItemsForInvoiceSync(existing.id).forEach { insertedItem ->
      touchedMembers.add("sales_invoice_items" to insertedItem.id.toString())
    }

    // 3. Subledger & Payment Allocation Reconciliation
    val oldActiveSubledger = subledgerDao.getActiveByReferenceSync("SALES_INVOICE", existing.id)
    for (se in oldActiveSubledger) {
      subledgerDao.markReversed(se.id, now, "Edited: $cleanReason")
      touchedMembers.add("subledger_entries" to se.id.toString())
    }
    val newInvoiceSubledgerId = subledgerDao.insert(
      SubledgerEntryEntity(
        partyType = PartyType.CUSTOMER,
        partyId = req.customerId,
        entryType = SubledgerEntryType.INVOICE,
        referenceType = "SALES_INVOICE",
        referenceId = existing.id,
        debitPaise = newTotalPaise,
        creditPaise = 0L,
        entryDate = req.invoiceDate,
        notes = "Edited Sales Invoice #${existing.invoiceNumber}: $cleanReason",
        operationRef = "REV-${existing.revisionVersion + 1}",
        createdAt = now
      )
    )
    touchedMembers.add("subledger_entries" to newInvoiceSubledgerId.toString())

    val activeAllocs = allocationDao.getForInvoiceSync(PartyType.CUSTOMER, existing.id)
    var finalPaidPaise = 0L

    if (isCustomerTransfer) {
      // Return old customer's INVOICE allocations to old customer's ADVANCE pool cleanly
      for (alloc in activeAllocs) {
        allocationDao.markReversed(alloc.id, now, "Invoice transferred to ${targetCustomer.shopName}: $cleanReason")
        touchedMembers.add("payment_allocations" to alloc.id.toString())
        val newAdvId = allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = alloc.paymentId,
            partyType = PartyType.CUSTOMER,
            partyId = existing.customerId,
            allocationType = PaymentAllocationType.ADVANCE,
            invoiceId = null,
            allocatedAmountPaise = alloc.allocatedAmountPaise,
            allocatedAt = now,
            notes = "Advance freed from transferred invoice #${existing.invoiceNumber}",
            isFromAdvanceConsumption = false
          )
        )
        touchedMembers.add("payment_allocations" to newAdvId.toString())
      }
    } else {
      val currentAllocated = activeAllocs.sumOf { it.allocatedAmountPaise }
      if (currentAllocated <= newTotalPaise) {
        finalPaidPaise = currentAllocated
      } else {
        // Excess payment occurred: reduce allocations LIFO down to newTotalPaise
        val totalExcess = currentAllocated - newTotalPaise
        val requestedAdv = req.requestedAdvanceRetentionPaise ?: totalExcess
        val split = PaymentAllocationEngine.validateExcessPaymentSplit(totalExcess, requestedAdv)

        var excessLeft = totalExcess
        var advanceLeftToAssign = split.advancePaise
        var refundLeftToAssign = split.refundLiabilityPaise

        for (alloc in activeAllocs.sortedByDescending { it.id }) {
          if (excessLeft <= 0L) break
          val trimFromAlloc = kotlin.math.min(excessLeft, alloc.allocatedAmountPaise)
          val keepOnInvoice = alloc.allocatedAmountPaise - trimFromAlloc
          allocationDao.markReversed(alloc.id, now, "Invoice edited down: $cleanReason")
          touchedMembers.add("payment_allocations" to alloc.id.toString())

          if (keepOnInvoice > 0L) {
            val keptId = allocationDao.insert(
              alloc.copy(
                id = 0L,
                allocatedAmountPaise = keepOnInvoice,
                notes = "Adjusted allocation after edit on #${existing.invoiceNumber}"
              )
            )
            touchedMembers.add("payment_allocations" to keptId.toString())
          }

          val toAdvance = kotlin.math.min(trimFromAlloc, advanceLeftToAssign)
          if (toAdvance > 0L) {
            val advId = allocationDao.insert(
              PaymentAllocationEntity(
                paymentId = alloc.paymentId,
                partyType = PartyType.CUSTOMER,
                partyId = existing.customerId,
                allocationType = PaymentAllocationType.ADVANCE,
                invoiceId = null,
                allocatedAmountPaise = toAdvance,
                allocatedAt = now,
                notes = "Excess payment retained as advance after edit on #${existing.invoiceNumber}",
                isFromAdvanceConsumption = false
              )
            )
            touchedMembers.add("payment_allocations" to advId.toString())
            advanceLeftToAssign -= toAdvance
          }

          val toRefund = trimFromAlloc - toAdvance
          if (toRefund > 0L) {
            refundLeftToAssign -= toRefund
          }
          excessLeft -= trimFromAlloc
        }

        if (split.refundLiabilityPaise > 0L) {
          val refundId = refundDao.insert(
            RefundRecordEntity(
              partyType = PartyType.CUSTOMER,
              partyId = existing.customerId,
              sourceType = RefundSourceType.INVOICE_EDIT_EXCESS,
              sourceId = existing.id,
              amountPaise = split.refundLiabilityPaise,
              paymentMethod = req.refundPaymentMethod,
              executionStatus = RefundExecutionStatus.RECORDED_PENDING_PAYOUT,
              reason = cleanReason,
              notes = "Recorded excess refund due from edit on #${existing.invoiceNumber}",
              referenceNumber = existing.invoiceNumber,
              recordedAt = now
            )
          )
          touchedMembers.add("refund_records" to refundId.toString())
        }
        finalPaidPaise = newTotalPaise
      }
    }

    // Credit limit guard against new exposure
    val targetEntries = subledgerDao.getEntriesForPartySync(PartyType.CUSTOMER, req.customerId).map { it.toDomain() }
    val targetBalance = SubledgerCalculationEngine.calculateCustomerBalance(targetEntries)
    val netDueAfterEdit = (newTotalPaise - finalPaidPaise).coerceAtLeast(0L)
    if (targetCustomer.creditLimitPaise > 0L && targetBalance > targetCustomer.creditLimitPaise) {
      val assessment = PaymentAllocationEngine.assessCreditLimit(
        currentBalancePaise = (targetBalance - netDueAfterEdit).coerceAtLeast(0L),
        newCreditExposurePaise = netDueAfterEdit,
        creditLimitPaise = targetCustomer.creditLimitPaise
      )
      if (assessment.isExceeded && !req.allowCreditLimitOverride) {
        throw CreditLimitExceededException(
          assessment = assessment,
          message = "Customer credit limit (${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)}) exceeded after edit."
        )
      }
      if (assessment.isExceeded && req.allowCreditLimitOverride) {
        val ovAuditId = auditDao.insert(
          FinancialAuditLogEntity(
            operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
            entityType = "SALES_INVOICE",
            entityId = existing.id,
            relatedPartyType = PartyType.CUSTOMER,
            relatedPartyId = req.customerId,
            reason = "Confirmed customer credit limit override on edit (${SubledgerCalculationEngine.formatPaise(assessment.projectedBalancePaise)} > ${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)}): $cleanReason",
            beforeJson = JSONObject()
              .put("currentBalancePaise", assessment.currentBalancePaise)
              .put("creditLimitPaise", assessment.creditLimitPaise)
              .toString(),
            afterJson = JSONObject()
              .put("projectedBalancePaise", assessment.projectedBalancePaise)
              .put("exceededByPaise", assessment.exceededByPaise)
              .put("newExposurePaise", assessment.newCreditExposurePaise)
              .toString(),
            operationReference = existing.invoiceNumber,
            createdAt = now
          )
        )
        touchedMembers.add("financial_audit_logs" to ovAuditId.toString())
      }
    }

    val newStatus = when {
      finalPaidPaise >= newTotalPaise && newTotalPaise > 0L -> PaymentStatus.PAID
      finalPaidPaise > 0L -> PaymentStatus.PARTIALLY_PAID
      else -> PaymentStatus.UNPAID
    }

    val updatedInvoice = existing.copy(
      customerId = req.customerId,
      invoiceDate = req.invoiceDate,
      dueDate = if (req.dueDate > 0L) req.dueDate else existing.dueDate,
      subtotalPaise = totals.subtotalPaise,
      discountType = req.discountType,
      discountValueRaw = req.discountValueRaw,
      discountAmountPaise = totals.discountAmountPaise,
      additionalChargesPaise = totals.additionalChargesPaise,
      totalAmountPaise = newTotalPaise,
      paidAmountPaise = finalPaidPaise,
      paymentStatus = newStatus,
      paymentMethod = req.paymentMethod,
      notes = req.notes.trim(),
      revisionVersion = existing.revisionVersion + 1,
      updatedAt = now,
      partyNameSnapshot = req.partyNameSnapshot.trim().ifBlank { targetCustomer.shopName },
      partyPhoneSnapshot = req.partyPhoneSnapshot.trim(),
      partyAddressSnapshot = req.partyAddressSnapshot.trim()
    )
    salesDao.update(updatedInvoice)

    val editAuditId = auditDao.insert(
      FinancialAuditLogEntity(
        operationType = AuditOperationType.INVOICE_EDIT,
        entityType = "SALES_INVOICE",
        entityId = existing.id,
        relatedPartyType = PartyType.CUSTOMER,
        relatedPartyId = req.customerId,
        reason = cleanReason,
        beforeJson = JSONObject()
          .put("customerId", existing.customerId)
          .put("totalAmountPaise", existing.totalAmountPaise)
          .put("paidAmountPaise", existing.paidAmountPaise)
          .put("revision", existing.revisionVersion)
          .toString(),
        afterJson = JSONObject()
          .put("customerId", updatedInvoice.customerId)
          .put("totalAmountPaise", updatedInvoice.totalAmountPaise)
          .put("paidAmountPaise", updatedInvoice.paidAmountPaise)
          .put("revision", updatedInvoice.revisionVersion)
          .toString(),
        operationReference = existing.invoiceNumber,
        createdAt = now
      )
    )
    touchedMembers.add("financial_audit_logs" to editAuditId.toString())

    val editAdjId = adjustmentEventDao.insert(
      FinancialAdjustmentEventEntity(
        eventType = FinancialAdjustmentEventType.SALES_INVOICE_EDIT,
        sourceEntityType = "SALES_INVOICE",
        sourceEntityId = existing.id,
        relatedPartyType = PartyType.CUSTOMER,
        relatedPartyId = req.customerId,
        effectiveDate = now,
        originalTransactionDate = existing.originalInvoiceDate,
        revenueDeltaPaise = newTotalPaise - existing.totalAmountPaise,
        cogsDeltaPaise = newTotalCogsPaise - oldTotalCogsPaise,
        reason = cleanReason,
        operationReference = existing.invoiceNumber,
        idempotencyKey = normalizedIdemKey,
        createdAt = now
      )
    )
    touchedMembers.add("financial_adjustment_events" to editAdjId.toString())

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.EDIT_SALES_INVOICE,
      idempotencyKey = normalizedIdemKey,
      payloadHash = payloadHash,
      resultEntityType = "SALES_INVOICE",
      resultEntityId = existing.id
    )
    normalizedIdemKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.EDIT_SALES_INVOICE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "EDIT_SALES_INVOICE",
      members = touchedMembers,
      occurredAtMs = now
    )
    }
  }

  suspend fun editPurchaseInvoice(req: EditPurchaseInvoiceRequest) = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val normalizedIdemKey = req.idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val effCapInput = req.capitalizedAcquisitionChargesPaise ?: req.additionalChargesPaise
    require(effCapInput >= 0L) { "Capitalized acquisition charges cannot be negative" }
    require(req.nonInventoryChargesPaise >= 0L) { "Non-inventory charges cannot be negative" }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      buildString {
        append("EPUR|").append(req.invoiceId).append('|').append(req.expectedRevisionVersion)
        append('|').append(req.supplierId).append('|').append(req.invoiceDate)
        append('|').append(req.discountType.name).append('|').append(req.discountValueRaw)
        append('|').append(effCapInput).append('|').append(req.nonInventoryChargesPaise)
        append('|').append(req.reason.trim())
        req.lines.forEach {
          append(';').append(it.productId).append(':').append(it.batchNumber.trim())
          append(':').append(it.quantityPieces).append(':').append(it.costPerPiecePaise)
          append(':').append(it.unitType.name).append(':').append(it.unitQuantity)
          append(':').append(it.unitRatePaise).append(':').append(it.itemDiscountPaise)
          append(':').append(it.piecesPerBoxSnapshot ?: "").append(':').append(it.boxesPerCartonSnapshot ?: "")
          append(':').append(it.packSizeProvenance?.name ?: "")
        }
      }
    )
    if (normalizedIdemKey != null) {
      when (FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.EDIT_PURCHASE_INVOICE,
        idempotencyKey = normalizedIdemKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction
        IdempotencyCheckResult.ProceedNew -> Unit
      }
    }

    val cleanReason = req.reason.trim()
    require(cleanReason.isNotBlank()) { "Reason for editing purchase invoice is mandatory" }
    require(req.lines.isNotEmpty()) { "Purchase invoice must keep at least one item line" }

    val existing = purchaseDao.getById(req.invoiceId)
      ?: throw IllegalArgumentException("Purchase invoice #${req.invoiceId} not found")
    require(existing.invoiceStatus == InvoiceStatus.ACTIVE) {
      "Cancelled purchase invoice #${existing.invoiceNumber} cannot be edited"
    }
    if (existing.revisionVersion != req.expectedRevisionVersion) {
      throw IllegalStateException("Purchase invoice was modified concurrently. Please reopen and retry.")
    }

    val targetSupplier = supplierDao.getSupplierSync(req.supplierId)
      ?: throw IllegalArgumentException("Supplier #${req.supplierId} not found")
    val isSupplierTransfer = req.supplierId != existing.supplierId

    val existingReturns = purchaseReturnDao.getForInvoiceSync(existing.id)
    if (existingReturns.isNotEmpty()) {
      throw IllegalStateException(
        "Purchase #${existing.invoiceNumber} already has ${existingReturns.size} purchase return(s) and cannot be edited without corrupting return credit & batch cost history."
      )
    }
    val existingNotes = noteDao.getForInvoiceSync(PartyType.SUPPLIER, existing.id)
    val activeLinkedNotes = existingNotes.filter { it.status != NoteStatus.CANCELLED }
    if (activeLinkedNotes.isNotEmpty()) {
      throw IllegalStateException(
        "Purchase #${existing.invoiceNumber} has ${activeLinkedNotes.size} active debit/credit note(s) linked and cannot be edited until resolved or cancelled."
      )
    }

    val now = System.currentTimeMillis()
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("purchase_invoices" to existing.id.toString())
    val existingBatches = batchDao.getBatchesByPurchaseInvoiceSync(existing.id)
    val oldBatchByKey = existingBatches.associateBy { it.productId to it.batchNumber }
    val seenOldBatchIds = mutableSetOf<Long>()

    // Validate duplicate (productId, batchNumber) lines & unit-aware line totals
    val seenReqKeys = mutableSetOf<Pair<Long, String>>()
    val lineGrossTotals = mutableListOf<Long>()
    val lineNetTotals = mutableListOf<Long>()
    var newSubtotalPaise = 0L
    for (line in req.lines) {
      require(line.quantityPieces > 0) { "Purchase item quantity must be positive" }
      require(line.unitQuantity > 0) { "Purchase logical unit quantity must be positive" }
      require(line.costPerPiecePaise >= 0L) { "Cost cannot be negative" }
      require(line.unitRatePaise >= 0L) { "Unit rate cannot be negative" }
      require(line.itemDiscountPaise >= 0L) { "Item discount cannot be negative" }
      require(line.batchNumber.isNotBlank()) { "Batch number cannot be blank" }
      val key = line.productId to line.batchNumber.trim()
      require(seenReqKeys.add(key)) { "Duplicate batch '${line.batchNumber}' for same product in invoice" }

      val grossLine = try {
        if (line.unitType != UnitType.PIECE) {
          Math.multiplyExact(line.unitQuantity.toLong(), line.unitRatePaise)
        } else {
          Math.multiplyExact(line.quantityPieces.toLong(), line.costPerPiecePaise)
        }
      } catch (_: ArithmeticException) {
        throw IllegalArgumentException("Purchase line total exceeds 64-bit integer range")
      }
      require(line.itemDiscountPaise <= grossLine) {
        "Purchase item discount cannot exceed gross line total"
      }
      val lineTotal = (grossLine - line.itemDiscountPaise).coerceAtLeast(0L)
      lineGrossTotals.add(grossLine)
      lineNetTotals.add(lineTotal)
      newSubtotalPaise = try {
        Math.addExact(newSubtotalPaise, lineTotal)
      } catch (_: ArithmeticException) {
        throw IllegalArgumentException("Purchase subtotal exceeds 64-bit integer range")
      }

      val existingBatch = oldBatchByKey[key]
      if (existingBatch != null) {
        val soldOrConsumed = (existingBatch.initialQuantityPieces - existingBatch.currentQuantityPieces).coerceAtLeast(0)
        if (line.quantityPieces < soldOrConsumed) {
          throw IllegalStateException(
            "Batch '${existingBatch.batchNumber}' has already sold/consumed $soldOrConsumed pcs. Quantity cannot be reduced below $soldOrConsumed pcs."
          )
        }
        seenOldBatchIds.add(existingBatch.id)
      }
    }

    // Any removed old batch must have 0 consumed stock!
    for (oldBatch in existingBatches) {
      if (oldBatch.id !in seenOldBatchIds) {
        val soldOrConsumed = (oldBatch.initialQuantityPieces - oldBatch.currentQuantityPieces).coerceAtLeast(0)
        if (soldOrConsumed > 0) {
          throw IllegalStateException(
            "Batch '${oldBatch.batchNumber}' has $soldOrConsumed pcs already sold/returned and cannot be removed from invoice #${existing.invoiceNumber}."
          )
        }
        batchDao.update(oldBatch.copy(isActive = false, currentQuantityPieces = 0, remainingTotalCostPaise = 0L))
        touchedMembers.add("product_batches" to oldBatch.id.toString())
        val remMovId = movementDao.insert(
          StockMovementEntity(
            productId = oldBatch.productId,
            batchId = oldBatch.id,
            movementType = StockMovementType.STOCK_ADJUSTMENT,
            quantityPieces = -oldBatch.currentQuantityPieces,
            unitCostPaise = oldBatch.purchaseCostPerPiecePaise,
            referenceType = "PURCHASE_INVOICE_EDIT_REMOVAL",
            referenceId = existing.id,
            movementDate = now,
            notes = "Removed unconsumed batch '${oldBatch.batchNumber}' in edit of #${existing.invoiceNumber}",
            createdAt = now
          )
        )
        touchedMembers.add("stock_movements" to remMovId.toString())
      }
    }

    val totalAddCharges = try {
      Math.addExact(effCapInput, req.nonInventoryChargesPaise)
    } catch (_: ArithmeticException) {
      throw IllegalArgumentException("Additional charges exceed 64-bit integer range")
    }
    val totals = SubledgerCalculationEngine.computeInvoiceTotals(
      subtotalPaise = newSubtotalPaise,
      discountType = req.discountType,
      discountValueRaw = req.discountValueRaw,
      additionalChargesPaise = totalAddCharges
    )
    val newTotalPaise = totals.totalAmountPaise

    val allocationResult = CostAllocationEngine.allocatePurchaseLandedCost(
      lines = req.lines.mapIndexed { idx, line ->
        PurchaseLineAllocationInput(
          grossLineTotalPaise = lineGrossTotals[idx],
          itemDiscountPaise = line.itemDiscountPaise,
          quantityPieces = line.quantityPieces
        )
      },
      invoiceDiscountPaise = totals.discountAmountPaise,
      capitalizedAcquisitionChargesPaise = effCapInput,
      nonInventoryChargesPaise = req.nonInventoryChargesPaise
    )

    if (allocationResult.isZeroValueFreightReclassified) {
      val freightAuditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "PURCHASE_INVOICE",
          entityId = existing.id,
          relatedPartyType = PartyType.SUPPLIER,
          relatedPartyId = req.supplierId,
          reason = "Zero-value merchandise freight (${SubledgerCalculationEngine.formatPaise(effCapInput)}) reclassified to non-inventory expense on edit (Option B)",
          beforeJson = JSONObject().put("capitalizedRequestedPaise", effCapInput).toString(),
          afterJson = JSONObject().put("nonInventoryChargesPaise", allocationResult.nonInventoryChargesTotalPaise).toString(),
          operationReference = existing.invoiceNumber,
          createdAt = now
        )
      )
      touchedMembers.add("financial_audit_logs" to freightAuditId.toString())
    }

    purchaseItemDao.deleteForInvoice(existing.id)
    req.lines.forEachIndexed { idx, line ->
      val lineOut = allocationResult.lines[idx]
      val cleanBatch = line.batchNumber.trim()
      val key = line.productId to cleanBatch
      val prodName = line.productNameSnapshot.ifBlank {
        productDao.getProductSync(line.productId)?.name ?: "Product #${line.productId}"
      }
      val unitSnapshot = unitDao.getForProductSync(line.productId)
      val snapPiecesPerBox: Int?
      val snapBoxesPerCarton: Int?
      val snapProvenance: PackSizeProvenance
      when (line.unitType) {
        UnitType.PIECE -> {
          snapPiecesPerBox = null
          snapBoxesPerCarton = null
          snapProvenance = PackSizeProvenance.NOT_APPLICABLE_PIECE
        }
        UnitType.BOX -> {
          val derived = if (line.unitQuantity > 0 && line.quantityPieces % line.unitQuantity == 0) {
            line.quantityPieces / line.unitQuantity
          } else null
          val ppb = line.piecesPerBoxSnapshot ?: if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) null else unitSnapshot?.piecesPerBox ?: derived
          if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && (ppb == null || ppb <= 0)) {
            throw IllegalStateException(
              "Historical Box conversion size is unavailable for legacy purchase line '$prodName'. Cannot safely save Box line without fabricating pack ratio."
            )
          }
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = null
          snapProvenance = if (ppb != null && ppb > 0) PackSizeProvenance.EXACT_V6 else PackSizeProvenance.UNAVAILABLE_LEGACY
        }
        UnitType.CARTON -> {
          val ppb = line.piecesPerBoxSnapshot ?: if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) null else unitSnapshot?.piecesPerBox
          val bpc = line.boxesPerCartonSnapshot ?: if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) null else unitSnapshot?.boxesPerCarton
          if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && (ppb == null || ppb <= 0 || bpc == null || bpc <= 0)) {
            throw IllegalStateException(
              "Historical Carton conversion sizes are unavailable for legacy purchase line '$prodName'. Cannot safely save Carton line without fabricating pack ratio."
            )
          }
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = bpc
          snapProvenance = if (ppb != null && ppb > 0 && bpc != null && bpc > 0) {
            PackSizeProvenance.EXACT_V6
          } else {
            PackSizeProvenance.UNAVAILABLE_LEGACY
          }
        }
      }
      val lineTotal = lineNetTotals[idx]

      purchaseItemDao.insertAll(
        listOf(
          PurchaseInvoiceItemEntity(
            purchaseInvoiceId = existing.id,
            productId = line.productId,
            batchNumber = cleanBatch,
            expiryDate = line.expiryDate,
            quantityPieces = line.quantityPieces,
            costPerPiecePaise = lineOut.roundedDisplayCostPerPiecePaise,
            lineTotalPaise = lineTotal,
            productNameSnapshot = prodName,
            unitType = line.unitType,
            unitQuantity = line.unitQuantity,
            unitRatePaise = line.unitRatePaise,
            itemDiscountPaise = line.itemDiscountPaise,
            allocatedInvoiceDiscountPaise = lineOut.allocatedInvoiceDiscountPaise,
            allocatedAcquisitionChargePaise = lineOut.allocatedAcquisitionChargePaise,
            effectiveLandedTotalCostPaise = lineOut.effectiveLandedTotalCostPaise,
            nonInventoryExpenseReclassifiedPaise = lineOut.nonInventoryExpenseReclassifiedPaise,
            piecesPerBoxSnapshot = snapPiecesPerBox,
            boxesPerCartonSnapshot = snapBoxesPerCarton,
            packSizeProvenance = snapProvenance
          )
        )
      )

      val oldBatch = oldBatchByKey[key]
      if (oldBatch != null) {
        val soldOrConsumed = (oldBatch.initialQuantityPieces - oldBatch.currentQuantityPieces).coerceAtLeast(0)
        val consumedCost = (oldBatch.initialTotalPurchaseCostPaise - oldBatch.remainingTotalCostPaise).coerceAtLeast(0L)
        if (soldOrConsumed > 0 && lineOut.effectiveLandedTotalCostPaise < consumedCost) {
          throw IllegalStateException(
            "Batch '$cleanBatch' already consumed ${SubledgerCalculationEngine.formatPaise(consumedCost)} in COGS across $soldOrConsumed pcs; total landed cost cannot be reduced below already-consumed COGS."
          )
        }
        val newCurrent = (line.quantityPieces - soldOrConsumed).coerceAtLeast(0)
        val newRemainingCost = (lineOut.effectiveLandedTotalCostPaise - consumedCost).coerceAtLeast(0L)
        val delta = newCurrent - oldBatch.currentQuantityPieces
        batchDao.update(
          oldBatch.copy(
            purchaseDate = req.invoiceDate,
            expiryDate = line.expiryDate,
            initialQuantityPieces = line.quantityPieces,
            currentQuantityPieces = newCurrent,
            purchaseCostPerPiecePaise = lineOut.roundedDisplayCostPerPiecePaise,
            initialTotalPurchaseCostPaise = lineOut.effectiveLandedTotalCostPaise,
            remainingTotalCostPaise = newRemainingCost,
            costProvenance = CostProvenance.EXACT_V6,
            isActive = true
          )
        )
        touchedMembers.add("product_batches" to oldBatch.id.toString())
        if (delta != 0) {
          val adjMovId = movementDao.insert(
            StockMovementEntity(
              productId = line.productId,
              batchId = oldBatch.id,
              movementType = StockMovementType.STOCK_ADJUSTMENT,
              quantityPieces = delta,
              unitCostPaise = lineOut.roundedDisplayCostPerPiecePaise,
              referenceType = "PURCHASE_INVOICE_EDIT",
              referenceId = existing.id,
              movementDate = req.invoiceDate,
              notes = "Batch '$cleanBatch' adjusted by $delta pcs on edit of #${existing.invoiceNumber}",
              createdAt = now
            )
          )
          touchedMembers.add("stock_movements" to adjMovId.toString())
        }
      } else {
        val newBatchId = batchDao.insert(
          ProductBatchEntity(
            productId = line.productId,
            batchNumber = cleanBatch,
            purchaseInvoiceId = existing.id,
            purchaseDate = req.invoiceDate,
            expiryDate = line.expiryDate,
            initialQuantityPieces = line.quantityPieces,
            currentQuantityPieces = line.quantityPieces,
            purchaseCostPerPiecePaise = lineOut.roundedDisplayCostPerPiecePaise,
            initialTotalPurchaseCostPaise = lineOut.effectiveLandedTotalCostPaise,
            remainingTotalCostPaise = lineOut.effectiveLandedTotalCostPaise,
            costProvenance = CostProvenance.EXACT_V6
          )
        )
        touchedMembers.add("product_batches" to newBatchId.toString())
        val addMovId = movementDao.insert(
          StockMovementEntity(
            productId = line.productId,
            batchId = newBatchId,
            movementType = StockMovementType.PURCHASE_RECEIPT,
            quantityPieces = line.quantityPieces,
            unitCostPaise = lineOut.roundedDisplayCostPerPiecePaise,
            referenceType = "PURCHASE_INVOICE_EDIT",
            referenceId = existing.id,
            movementDate = req.invoiceDate,
            notes = "Added batch '$cleanBatch' during edit of #${existing.invoiceNumber}",
            createdAt = now
          )
        )
        touchedMembers.add("stock_movements" to addMovId.toString())
      }
    }
    purchaseItemDao.getItemsForInvoiceSync(existing.id).forEach { insertedItem ->
      touchedMembers.add("purchase_invoice_items" to insertedItem.id.toString())
    }

    val oldActiveSubledger = subledgerDao.getActiveByReferenceSync("PURCHASE_INVOICE", existing.id)
    for (se in oldActiveSubledger) {
      subledgerDao.markReversed(se.id, now, "Edited: $cleanReason")
      touchedMembers.add("subledger_entries" to se.id.toString())
    }
    val newSubId = subledgerDao.insert(
      SubledgerEntryEntity(
        partyType = PartyType.SUPPLIER,
        partyId = req.supplierId,
        entryType = SubledgerEntryType.INVOICE,
        referenceType = "PURCHASE_INVOICE",
        referenceId = existing.id,
        debitPaise = 0L,
        creditPaise = newTotalPaise,
        entryDate = req.invoiceDate,
        notes = "Edited Purchase Invoice #${existing.invoiceNumber}: $cleanReason",
        operationRef = "REV-${existing.revisionVersion + 1}",
        createdAt = now
      )
    )
    touchedMembers.add("subledger_entries" to newSubId.toString())

    val activeAllocs = allocationDao.getForInvoiceSync(PartyType.SUPPLIER, existing.id)
    var finalPaidPaise = 0L

    if (isSupplierTransfer) {
      for (alloc in activeAllocs) {
        allocationDao.markReversed(alloc.id, now, "Purchase transferred to ${targetSupplier.name}: $cleanReason")
        touchedMembers.add("payment_allocations" to alloc.id.toString())
        val newAdvId = allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = alloc.paymentId,
            partyType = PartyType.SUPPLIER,
            partyId = existing.supplierId,
            allocationType = PaymentAllocationType.ADVANCE,
            invoiceId = null,
            allocatedAmountPaise = alloc.allocatedAmountPaise,
            allocatedAt = now,
            notes = "Advance freed from transferred purchase #${existing.invoiceNumber}",
            isFromAdvanceConsumption = false
          )
        )
        touchedMembers.add("payment_allocations" to newAdvId.toString())
      }
    } else {
      val currentAllocated = activeAllocs.sumOf { it.allocatedAmountPaise }
      if (currentAllocated <= newTotalPaise) {
        finalPaidPaise = currentAllocated
      } else {
        val totalExcess = currentAllocated - newTotalPaise
        val requestedAdv = req.requestedAdvanceRetentionPaise ?: totalExcess
        val split = PaymentAllocationEngine.validateExcessPaymentSplit(totalExcess, requestedAdv)

        var excessLeft = totalExcess
        var advanceLeft = split.advancePaise
        for (alloc in activeAllocs.sortedByDescending { it.id }) {
          if (excessLeft <= 0L) break
          val trim = kotlin.math.min(excessLeft, alloc.allocatedAmountPaise)
          val keep = alloc.allocatedAmountPaise - trim
          allocationDao.markReversed(alloc.id, now, "Purchase edited down: $cleanReason")
          touchedMembers.add("payment_allocations" to alloc.id.toString())
          if (keep > 0L) {
            val keptId = allocationDao.insert(
              alloc.copy(
                id = 0L,
                allocatedAmountPaise = keep,
                notes = "Adjusted allocation after edit on #${existing.invoiceNumber}"
              )
            )
            touchedMembers.add("payment_allocations" to keptId.toString())
          }
          val toAdv = kotlin.math.min(trim, advanceLeft)
          if (toAdv > 0L) {
            val advId = allocationDao.insert(
              PaymentAllocationEntity(
                paymentId = alloc.paymentId,
                partyType = PartyType.SUPPLIER,
                partyId = existing.supplierId,
                allocationType = PaymentAllocationType.ADVANCE,
                invoiceId = null,
                allocatedAmountPaise = toAdv,
                allocatedAt = now,
                notes = "Excess supplier payment retained as advance from #${existing.invoiceNumber}",
                isFromAdvanceConsumption = false
              )
            )
            touchedMembers.add("payment_allocations" to advId.toString())
            advanceLeft -= toAdv
          }
          excessLeft -= trim
        }

        if (split.refundLiabilityPaise > 0L) {
          val refundId = refundDao.insert(
            RefundRecordEntity(
              partyType = PartyType.SUPPLIER,
              partyId = existing.supplierId,
              sourceType = RefundSourceType.INVOICE_EDIT_EXCESS,
              sourceId = existing.id,
              amountPaise = split.refundLiabilityPaise,
              paymentMethod = req.refundPaymentMethod,
              executionStatus = RefundExecutionStatus.RECORDED_PENDING_PAYOUT,
              reason = cleanReason,
              notes = "Recorded excess supplier refund from edit on #${existing.invoiceNumber}",
              referenceNumber = existing.invoiceNumber,
              recordedAt = now
            )
          )
          touchedMembers.add("refund_records" to refundId.toString())
        }
        finalPaidPaise = newTotalPaise
      }
    }

    val newStatus = when {
      finalPaidPaise >= newTotalPaise && newTotalPaise > 0L -> PaymentStatus.PAID
      finalPaidPaise > 0L -> PaymentStatus.PARTIALLY_PAID
      else -> PaymentStatus.UNPAID
    }

    val updatedInvoice = existing.copy(
      supplierId = req.supplierId,
      invoiceDate = req.invoiceDate,
      dueDate = if (req.dueDate > 0L) req.dueDate else existing.dueDate,
      subtotalPaise = totals.subtotalPaise,
      discountType = req.discountType,
      discountValueRaw = req.discountValueRaw,
      discountAmountPaise = totals.discountAmountPaise,
      additionalChargesPaise = totals.additionalChargesPaise,
      capitalizedAcquisitionChargesPaise = allocationResult.capitalizedChargesAllocatedPaise,
      nonInventoryChargesPaise = allocationResult.nonInventoryChargesTotalPaise,
      chargeClassificationProvenance = allocationResult.chargeProvenance,
      totalAmountPaise = newTotalPaise,
      paidAmountPaise = finalPaidPaise,
      paymentStatus = newStatus,
      paymentMethod = req.paymentMethod,
      notes = req.notes.trim(),
      revisionVersion = existing.revisionVersion + 1,
      updatedAt = now,
      partyNameSnapshot = req.partyNameSnapshot.trim().ifBlank { targetSupplier.name },
      partyPhoneSnapshot = req.partyPhoneSnapshot.trim(),
      partyAddressSnapshot = req.partyAddressSnapshot.trim()
    )
    purchaseDao.update(updatedInvoice)

    val editAuditId = auditDao.insert(
      FinancialAuditLogEntity(
        operationType = AuditOperationType.INVOICE_EDIT,
        entityType = "PURCHASE_INVOICE",
        entityId = existing.id,
        relatedPartyType = PartyType.SUPPLIER,
        relatedPartyId = req.supplierId,
        reason = cleanReason,
        beforeJson = JSONObject()
          .put("supplierId", existing.supplierId)
          .put("totalAmountPaise", existing.totalAmountPaise)
          .put("paidAmountPaise", existing.paidAmountPaise)
          .put("revision", existing.revisionVersion)
          .toString(),
        afterJson = JSONObject()
          .put("supplierId", updatedInvoice.supplierId)
          .put("totalAmountPaise", updatedInvoice.totalAmountPaise)
          .put("paidAmountPaise", updatedInvoice.paidAmountPaise)
          .put("revision", updatedInvoice.revisionVersion)
          .toString(),
        operationReference = existing.invoiceNumber,
        createdAt = now
      )
    )
    touchedMembers.add("financial_audit_logs" to editAuditId.toString())

    val editAdjId = adjustmentEventDao.insert(
      FinancialAdjustmentEventEntity(
        eventType = FinancialAdjustmentEventType.PURCHASE_INVOICE_EDIT,
        sourceEntityType = "PURCHASE_INVOICE",
        sourceEntityId = existing.id,
        relatedPartyType = PartyType.SUPPLIER,
        relatedPartyId = req.supplierId,
        effectiveDate = now,
        originalTransactionDate = existing.originalInvoiceDate,
        purchaseDeltaPaise = newTotalPaise - existing.totalAmountPaise,
        nonInventoryExpenseDeltaPaise = allocationResult.nonInventoryChargesTotalPaise - existing.nonInventoryChargesPaise,
        reason = cleanReason,
        operationReference = existing.invoiceNumber,
        idempotencyKey = normalizedIdemKey,
        createdAt = now
      )
    )
    touchedMembers.add("financial_adjustment_events" to editAdjId.toString())

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.EDIT_PURCHASE_INVOICE,
      idempotencyKey = normalizedIdemKey,
      payloadHash = payloadHash,
      resultEntityType = "PURCHASE_INVOICE",
      resultEntityId = existing.id
    )
    normalizedIdemKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.EDIT_PURCHASE_INVOICE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "EDIT_PURCHASE_INVOICE",
      members = touchedMembers,
      occurredAtMs = now
    )
    }
  }

  /**
   * Soft-cancels a Sales Invoice (never deletes row, never reuses invoiceNumber).
   * - Supports both BLOCK_IF_PAYMENTS_EXIST and CONVERT_TO_ADVANCE.
   * - Restores dispatched batch quantities & logs reversal stock movements.
   */
  suspend fun cancelSalesInvoice(
    invoiceId: Long,
    reason: String,
    paymentMode: InvoiceCancellationPaymentMode = InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE,
    idempotencyKey: String? = null
  ) = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val cleanReason = reason.trim()
    val normalizedIdemKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "CSALE|$invoiceId|$cleanReason|${paymentMode.name}"
    )
    if (normalizedIdemKey != null) {
      when (FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.CANCEL_SALES_INVOICE,
        idempotencyKey = normalizedIdemKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction
        IdempotencyCheckResult.ProceedNew -> Unit
      }
    }
    require(cleanReason.isNotBlank()) { "Cancellation reason is mandatory" }

    val invoice = salesDao.getById(invoiceId)
      ?: throw IllegalArgumentException("Sales invoice #$invoiceId not found")
    require(invoice.invoiceStatus == InvoiceStatus.ACTIVE) {
      "Invoice #${invoice.invoiceNumber} is already cancelled"
    }
    val returns = salesReturnDao.getForInvoiceSync(invoiceId)
    if (returns.isNotEmpty()) {
      throw IllegalStateException(
        "Invoice #${invoice.invoiceNumber} already has ${returns.size} sales return(s) and cannot be cancelled."
      )
    }
    val activeLinkedNotes = noteDao.getForInvoiceSync(PartyType.CUSTOMER, invoiceId).filter { it.status != NoteStatus.CANCELLED }
    if (activeLinkedNotes.isNotEmpty()) {
      throw IllegalStateException(
        "Invoice #${invoice.invoiceNumber} has ${activeLinkedNotes.size} active credit/debit note(s) linked and cannot be cancelled."
      )
    }

    val activeAllocs = allocationDao.getForInvoiceSync(PartyType.CUSTOMER, invoiceId)
    if (activeAllocs.isNotEmpty() && paymentMode == InvoiceCancellationPaymentMode.BLOCK_IF_PAYMENTS_EXIST) {
      throw IllegalStateException(
        "Invoice #${invoice.invoiceNumber} has active payment allocations (${SubledgerCalculationEngine.formatPaise(activeAllocs.sumOf { it.allocatedAmountPaise })}). " +
          "Reverse payments first OR choose 'Cancel & Convert Payments to Advance'."
      )
    }

    val now = System.currentTimeMillis()
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("sales_invoices" to invoiceId.toString())
    for (alloc in activeAllocs) {
      allocationDao.markReversed(alloc.id, now, "Cancelled invoice #${invoice.invoiceNumber}: $cleanReason")
      touchedMembers.add("payment_allocations" to alloc.id.toString())
      val newAdvId = allocationDao.insert(
        PaymentAllocationEntity(
          paymentId = alloc.paymentId,
          partyType = PartyType.CUSTOMER,
          partyId = invoice.customerId,
          allocationType = PaymentAllocationType.ADVANCE,
          invoiceId = null,
          allocatedAmountPaise = alloc.allocatedAmountPaise,
          allocatedAt = now,
          notes = "Advance from cancelled Sale #${invoice.invoiceNumber}",
          isFromAdvanceConsumption = false
        )
      )
      touchedMembers.add("payment_allocations" to newAdvId.toString())
    }

    val items = salesItemDao.getItemsForInvoiceSync(invoiceId)
    var cancelledCogsTotalPaise = 0L
    for (item in items) {
      val batch = batchDao.getById(item.batchId)
      val restoreCost = if (item.allocatedCogsPaise > 0L ||
        item.cogsProvenance == CostProvenance.EXACT_V6 ||
        item.cogsProvenance == CostProvenance.ZERO_VALUE_FREE_STOCK
      ) {
        item.allocatedCogsPaise
      } else {
        item.quantityPieces.toLong() * (batch?.purchaseCostPerPiecePaise ?: 0L)
      }
      cancelledCogsTotalPaise += restoreCost
      if (batch != null) {
        batchDao.update(
          batch.copy(
            isActive = true,
            currentQuantityPieces = batch.currentQuantityPieces + item.quantityPieces,
            remainingTotalCostPaise = batch.remainingTotalCostPaise + restoreCost
          )
        )
        touchedMembers.add("product_batches" to batch.id.toString())
        val movId = movementDao.insert(
          StockMovementEntity(
            productId = item.productId,
            batchId = item.batchId,
            movementType = StockMovementType.STOCK_ADJUSTMENT,
            quantityPieces = item.quantityPieces,
            unitCostPaise = if (item.quantityPieces > 0 && restoreCost > 0L) restoreCost / item.quantityPieces.toLong() else batch.purchaseCostPerPiecePaise,
            referenceType = "SALES_INVOICE_CANCEL",
            referenceId = invoiceId,
            movementDate = now,
            notes = "Restored from cancelled Sale #${invoice.invoiceNumber}: $cleanReason",
            createdAt = now
          )
        )
        touchedMembers.add("stock_movements" to movId.toString())
      }
    }

    val subledgerEntries = subledgerDao.getActiveByReferenceSync("SALES_INVOICE", invoiceId)
    for (se in subledgerEntries) {
      subledgerDao.markReversed(se.id, now, "Invoice cancelled: $cleanReason")
      touchedMembers.add("subledger_entries" to se.id.toString())
    }

    salesDao.update(
      invoice.copy(
        invoiceStatus = InvoiceStatus.CANCELLED,
        paidAmountPaise = 0L,
        paymentStatus = PaymentStatus.UNPAID,
        cancelledAt = now,
        cancellationReason = cleanReason,
        revisionVersion = invoice.revisionVersion + 1,
        updatedAt = now
      )
    )

    val cancelAuditId = auditDao.insert(
      FinancialAuditLogEntity(
        operationType = AuditOperationType.INVOICE_CANCEL,
        entityType = "SALES_INVOICE",
        entityId = invoiceId,
        relatedPartyType = PartyType.CUSTOMER,
        relatedPartyId = invoice.customerId,
        reason = cleanReason,
        beforeJson = JSONObject()
          .put("invoiceStatus", invoice.invoiceStatus.name)
          .put("totalAmountPaise", invoice.totalAmountPaise)
          .put("paidAmountPaise", invoice.paidAmountPaise)
          .toString(),
        afterJson = JSONObject()
          .put("invoiceStatus", InvoiceStatus.CANCELLED.name)
          .put("convertedPaymentsToAdvancePaise", activeAllocs.sumOf { it.allocatedAmountPaise })
          .toString(),
        operationReference = invoice.invoiceNumber,
        createdAt = now
      )
    )
    touchedMembers.add("financial_audit_logs" to cancelAuditId.toString())

    val cancelAdjId = adjustmentEventDao.insert(
      FinancialAdjustmentEventEntity(
        eventType = FinancialAdjustmentEventType.SALES_INVOICE_CANCEL,
        sourceEntityType = "SALES_INVOICE",
        sourceEntityId = invoiceId,
        relatedPartyType = PartyType.CUSTOMER,
        relatedPartyId = invoice.customerId,
        effectiveDate = now,
        originalTransactionDate = invoice.originalInvoiceDate,
        revenueDeltaPaise = -invoice.totalAmountPaise,
        cogsDeltaPaise = -cancelledCogsTotalPaise,
        reason = cleanReason,
        operationReference = invoice.invoiceNumber,
        idempotencyKey = normalizedIdemKey?.let { "CANCEL_SALE:$it" },
        createdAt = now
      )
    )
    touchedMembers.add("financial_adjustment_events" to cancelAdjId.toString())

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.CANCEL_SALES_INVOICE,
      idempotencyKey = normalizedIdemKey,
      payloadHash = payloadHash,
      resultEntityType = "SALES_INVOICE",
      resultEntityId = invoiceId
    )
    normalizedIdemKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.CANCEL_SALES_INVOICE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "CANCEL_SALES_INVOICE",
      members = touchedMembers,
      occurredAtMs = now
    )
    }
  }

  /**
   * Soft-cancels a Purchase Invoice only if none of its received batches have been sold or returned.
   */
  suspend fun cancelPurchaseInvoice(
    invoiceId: Long,
    reason: String,
    paymentMode: InvoiceCancellationPaymentMode = InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE,
    idempotencyKey: String? = null
  ) = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val cleanReason = reason.trim()
    val normalizedIdemKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "CPUR|$invoiceId|$cleanReason|${paymentMode.name}"
    )
    if (normalizedIdemKey != null) {
      when (FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.CANCEL_PURCHASE_INVOICE,
        idempotencyKey = normalizedIdemKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction
        IdempotencyCheckResult.ProceedNew -> Unit
      }
    }
    require(cleanReason.isNotBlank()) { "Cancellation reason is mandatory" }

    val invoice = purchaseDao.getById(invoiceId)
      ?: throw IllegalArgumentException("Purchase invoice #$invoiceId not found")
    require(invoice.invoiceStatus == InvoiceStatus.ACTIVE) {
      "Purchase invoice #${invoice.invoiceNumber} is already cancelled"
    }
    val returns = purchaseReturnDao.getForInvoiceSync(invoiceId)
    if (returns.isNotEmpty()) {
      throw IllegalStateException(
        "Purchase #${invoice.invoiceNumber} has existing purchase returns and cannot be cancelled."
      )
    }
    val activeLinkedNotes = noteDao.getForInvoiceSync(PartyType.SUPPLIER, invoiceId).filter { it.status != NoteStatus.CANCELLED }
    if (activeLinkedNotes.isNotEmpty()) {
      throw IllegalStateException(
        "Purchase #${invoice.invoiceNumber} has ${activeLinkedNotes.size} active debit/credit note(s) linked and cannot be cancelled."
      )
    }

    val batches = batchDao.getBatchesByPurchaseInvoiceSync(invoiceId)
    for (b in batches) {
      if (b.currentQuantityPieces < b.initialQuantityPieces) {
        val used = b.initialQuantityPieces - b.currentQuantityPieces
        throw IllegalStateException(
          "Cannot cancel Purchase #${invoice.invoiceNumber}: batch '${b.batchNumber}' has $used pcs already sold or adjusted."
        )
      }
    }

    val activeAllocs = allocationDao.getForInvoiceSync(PartyType.SUPPLIER, invoiceId)
    if (activeAllocs.isNotEmpty() && paymentMode == InvoiceCancellationPaymentMode.BLOCK_IF_PAYMENTS_EXIST) {
      throw IllegalStateException(
        "Purchase #${invoice.invoiceNumber} has active payment allocations (${SubledgerCalculationEngine.formatPaise(activeAllocs.sumOf { it.allocatedAmountPaise })}). " +
          "Reverse payments first OR convert payments to supplier Advance."
      )
    }

    val now = System.currentTimeMillis()
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("purchase_invoices" to invoiceId.toString())
    for (alloc in activeAllocs) {
      allocationDao.markReversed(alloc.id, now, "Cancelled purchase #${invoice.invoiceNumber}: $cleanReason")
      touchedMembers.add("payment_allocations" to alloc.id.toString())
      val newAdvId = allocationDao.insert(
        PaymentAllocationEntity(
          paymentId = alloc.paymentId,
          partyType = PartyType.SUPPLIER,
          partyId = invoice.supplierId,
          allocationType = PaymentAllocationType.ADVANCE,
          invoiceId = null,
          allocatedAmountPaise = alloc.allocatedAmountPaise,
          allocatedAt = now,
          notes = "Advance from cancelled Purchase #${invoice.invoiceNumber}",
          isFromAdvanceConsumption = false
        )
      )
      touchedMembers.add("payment_allocations" to newAdvId.toString())
    }

    for (b in batches) {
      val qtyToRemove = b.currentQuantityPieces
      batchDao.update(b.copy(isActive = false, currentQuantityPieces = 0, remainingTotalCostPaise = 0L))
      touchedMembers.add("product_batches" to b.id.toString())
      if (qtyToRemove > 0) {
        val movId = movementDao.insert(
          StockMovementEntity(
            productId = b.productId,
            batchId = b.id,
            movementType = StockMovementType.STOCK_ADJUSTMENT,
            quantityPieces = -qtyToRemove,
            unitCostPaise = b.purchaseCostPerPiecePaise,
            referenceType = "PURCHASE_INVOICE_CANCEL",
            referenceId = invoiceId,
            movementDate = now,
            notes = "Deactivated batch '${b.batchNumber}' from cancelled Purchase #${invoice.invoiceNumber}: $cleanReason",
            createdAt = now
          )
        )
        touchedMembers.add("stock_movements" to movId.toString())
      }
    }

    val subledgerEntries = subledgerDao.getActiveByReferenceSync("PURCHASE_INVOICE", invoiceId)
    for (se in subledgerEntries) {
      subledgerDao.markReversed(se.id, now, "Purchase cancelled: $cleanReason")
      touchedMembers.add("subledger_entries" to se.id.toString())
    }

    purchaseDao.update(
      invoice.copy(
        invoiceStatus = InvoiceStatus.CANCELLED,
        paidAmountPaise = 0L,
        paymentStatus = PaymentStatus.UNPAID,
        cancelledAt = now,
        cancellationReason = cleanReason,
        revisionVersion = invoice.revisionVersion + 1,
        updatedAt = now
      )
    )

    val cancelAuditId = auditDao.insert(
      FinancialAuditLogEntity(
        operationType = AuditOperationType.INVOICE_CANCEL,
        entityType = "PURCHASE_INVOICE",
        entityId = invoiceId,
        relatedPartyType = PartyType.SUPPLIER,
        relatedPartyId = invoice.supplierId,
        reason = cleanReason,
        beforeJson = JSONObject()
          .put("invoiceStatus", invoice.invoiceStatus.name)
          .put("totalAmountPaise", invoice.totalAmountPaise)
          .toString(),
        afterJson = JSONObject()
          .put("invoiceStatus", InvoiceStatus.CANCELLED.name)
          .put("convertedPaymentsToAdvancePaise", activeAllocs.sumOf { it.allocatedAmountPaise })
          .toString(),
        operationReference = invoice.invoiceNumber,
        createdAt = now
      )
    )
    touchedMembers.add("financial_audit_logs" to cancelAuditId.toString())

    val cancelAdjId = adjustmentEventDao.insert(
      FinancialAdjustmentEventEntity(
        eventType = FinancialAdjustmentEventType.PURCHASE_INVOICE_CANCEL,
        sourceEntityType = "PURCHASE_INVOICE",
        sourceEntityId = invoiceId,
        relatedPartyType = PartyType.SUPPLIER,
        relatedPartyId = invoice.supplierId,
        effectiveDate = now,
        originalTransactionDate = invoice.originalInvoiceDate,
        purchaseDeltaPaise = -invoice.totalAmountPaise,
        nonInventoryExpenseDeltaPaise = -invoice.nonInventoryChargesPaise,
        reason = cleanReason,
        operationReference = invoice.invoiceNumber,
        idempotencyKey = normalizedIdemKey?.let { "CANCEL_PURCHASE:$it" },
        createdAt = now
      )
    )
    touchedMembers.add("financial_adjustment_events" to cancelAdjId.toString())

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.CANCEL_PURCHASE_INVOICE,
      idempotencyKey = normalizedIdemKey,
      payloadHash = payloadHash,
      resultEntityType = "PURCHASE_INVOICE",
      resultEntityId = invoiceId
    )
    normalizedIdemKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.CANCEL_PURCHASE_INVOICE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "CANCEL_PURCHASE_INVOICE",
      members = touchedMembers,
      occurredAtMs = now
    )
    }
  }
}
