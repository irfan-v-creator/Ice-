package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.AppSettingEntity
import com.example.data.local.entity.CustomerEntity
import com.example.data.local.entity.CustomerProductPriceEntity
import com.example.data.local.entity.ExpenseEntity
import com.example.data.local.entity.FinancialAdjustmentEventEntity
import com.example.data.local.entity.FinancialAuditLogEntity
import com.example.data.local.entity.FinancialInvoiceBaselineEntity
import com.example.data.local.entity.FinancialOperationEntity
import com.example.data.local.entity.PaymentAllocationEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductSupplierEntity
import com.example.data.local.entity.ProductUnitEntity
import com.example.data.local.entity.PurchaseInvoiceEntity
import com.example.data.local.entity.PurchaseInvoiceItemEntity
import com.example.data.local.entity.SalesInvoiceEntity
import com.example.data.local.entity.SalesInvoiceItemEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.SubledgerEntryEntity
import com.example.data.local.entity.SupplierEntity
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.CostAllocationEngine
import com.example.domain.engine.CreditLimitAssessment
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.InvoiceAllocationTarget
import com.example.domain.engine.OpeningBalanceAllocationTarget
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PurchaseLineAllocationInput
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.engine.UnitConversionEngine
import com.example.domain.model.AdvanceReversalStrategy
import com.example.domain.model.AppSetting
import com.example.domain.model.AuditOperationType
import com.example.domain.model.CostProvenance
import com.example.domain.model.Customer
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.DiscountType
import com.example.domain.model.Expense
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.FinancialOperation
import com.example.domain.model.FinancialOperationScope
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocation
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SalesInvoiceItem
import com.example.domain.model.StockMovement
import com.example.domain.model.StockMovementType
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import com.example.session.SessionMutationGate
import com.example.session.guardSessionMutation
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

class CreditLimitExceededException(
  val assessment: CreditLimitAssessment,
  override val message: String
) : IllegalStateException(message)

class UnresolvedStockAdjustmentPolicyException(
  override val message: String
) : IllegalStateException(message)

class UnresolvedExpenseReversalPolicyException(
  override val message: String
) : IllegalStateException(message)

class ProductRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val productDao = db.productDao()
  private val unitDao = db.productUnitDao()
  private val productSupplierDao = db.productSupplierDao()
  private val auditDao = db.financialAuditLogDao()

  val allActiveProducts: Flow<List<Product>> = productDao.getAllActive().map { list ->
    list.map { it.toDomain() }
  }

  val allProductsIncludingArchived: Flow<List<Product>> = productDao.getAllIncludingArchived().map { list ->
    list.map { it.toDomain() }
  }

  val activeProductCount: Flow<Int> = productDao.countActive()

  fun searchProducts(query: String): Flow<List<Product>> {
    return if (query.isBlank()) allActiveProducts else productDao.search(query).map { list ->
      list.map { it.toDomain() }
    }
  }

  val allProductUnits: Flow<Map<Long, ProductUnit>> = unitDao.getAll().map { list ->
    list.associate { it.productId to it.toDomain() }
  }

  val allProductSuppliers: Flow<List<ProductSupplier>> = productSupplierDao.getAll().map { list ->
    list.map { it.toDomain() }
  }

  fun getUnitForProduct(productId: Long): Flow<ProductUnit?> {
    return unitDao.getForProduct(productId).map { it?.toDomain() }
  }

  fun getSuppliersForProduct(productId: Long): Flow<List<ProductSupplier>> {
    return productSupplierDao.getSuppliersForProduct(productId).map { list ->
      list.map { it.toDomain() }
    }
  }

  suspend fun getUnitForProductSync(productId: Long): ProductUnit? {
    return unitDao.getForProductSync(productId)?.toDomain()
  }

  suspend fun getSuppliersForProductSync(productId: Long): List<ProductSupplier> {
    return productSupplierDao.getSuppliersForProductSync(productId).map { it.toDomain() }
  }

  private suspend fun resolveUniqueSkuInTransaction(
    requestedSku: String,
    existingProduct: ProductEntity?,
    excludeProductId: Long
  ): String {
    val cleanRequested = requestedSku.trim()
    if (cleanRequested.isNotEmpty()) {
      if (productDao.existsBySkuIgnoreCaseExcludingIdSync(cleanRequested, excludeProductId)) {
        throw IllegalArgumentException(
          "Item Code / SKU '$cleanRequested' is already used by another product."
        )
      }
      return cleanRequested
    }
    if (existingProduct != null && existingProduct.sku.isNotBlank()) {
      return existingProduct.sku
    }
    var seq = productDao.getAllIncludingArchivedSync().size + 1
    while (true) {
      val candidate = "ICE-${seq.toString().padStart(4, '0')}"
      if (productDao.getBySkuIgnoreCaseSync(candidate) == null) {
        return candidate
      }
      seq++
    }
  }

  suspend fun saveProductWithUnit(
    product: Product,
    piecesPerBox: Int,
    boxesPerCarton: Int,
    supplierCosts: List<ProductSupplier> = emptyList(),
    replaceSupplierCosts: Boolean = false
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
      require(product.name.isNotBlank()) { "Product name cannot be empty" }
      require(product.category.isNotBlank()) { "Product category cannot be empty" }
      require(product.defaultPurchasePricePaise >= 0L) { "Default purchase piece price cannot be negative" }
      require(product.defaultSellingPricePaise >= 0L) { "Default selling piece price cannot be negative" }
      product.defaultPurchasePricePerBoxPaise?.let {
        require(it >= 0L) { "Default purchase box price cannot be negative" }
      }
      product.defaultSellingPricePerBoxPaise?.let {
        require(it >= 0L) { "Default selling box price cannot be negative" }
      }
      require(product.minStockLevelPieces >= 0) { "Minimum stock alert cannot be negative" }
      UnitConversionEngine.validateRatios(piecesPerBox, boxesPerCarton)
      UnitConversionEngine.derivePiecesPerCarton(piecesPerBox, boxesPerCarton)

      val existingProduct = if (product.id != 0L) productDao.getProductSync(product.id) else null
      val resolvedSku = resolveUniqueSkuInTransaction(
        requestedSku = product.sku,
        existingProduct = existingProduct,
        excludeProductId = product.id
      )
      val normalizedProduct = product.copy(
        name = product.name.trim(),
        sku = resolvedSku,
        category = product.category.trim()
      )
      val entity = normalizedProduct.toEntity().let {
        if (existingProduct != null) {
          it.copy(
            isActive = existingProduct.isActive,
            createdAt = existingProduct.createdAt,
            deletedAt = existingProduct.deletedAt
          )
        } else it
      }

      val productId = if (product.id == 0L) {
        productDao.insert(entity)
      } else {
        productDao.update(entity)
        product.id
      }

      val existingUnit = unitDao.getForProductSync(productId)
      unitDao.insertOrUpdate(
        ProductUnitEntity(
          id = existingUnit?.id ?: 0L,
          productId = productId,
          piecesPerBox = piecesPerBox,
          boxesPerCarton = boxesPerCarton
        )
      )

      if (replaceSupplierCosts) {
        val keptSupplierIds = supplierCosts.map { it.supplierId }.toSet()
        val existingRows = productSupplierDao.getSuppliersForProductSync(productId)
        existingRows
          .filter { it.supplierId !in keptSupplierIds }
          .forEach { productSupplierDao.delete(it) }
      }

      val touchedMembers = mutableListOf<Pair<String, String>>()
      touchedMembers.add("products" to productId.toString())

      for (sc in supplierCosts) {
        if (sc.purchaseCostPaise != null) {
          require(sc.purchaseCostPaise >= 0L) { "Supplier piece cost cannot be negative" }
        }
        if (sc.purchaseCostPerBoxPaise != null) {
          require(sc.purchaseCostPerBoxPaise >= 0L) { "Supplier box cost cannot be negative" }
        }
        val existingSc = productSupplierDao.getSpecificSupplierCost(productId, sc.supplierId)
        val scId = productSupplierDao.insertOrUpdate(
          ProductSupplierEntity(
            id = existingSc?.id ?: sc.id,
            productId = productId,
            supplierId = sc.supplierId,
            supplierProductCode = sc.supplierProductCode.trim(),
            purchaseCostPaise = sc.purchaseCostPaise,
            isPreferredSupplier = sc.isPreferredSupplier,
            purchaseCostPerBoxPaise = sc.purchaseCostPerBoxPaise
          )
        )
        touchedMembers.add("product_suppliers" to scId.toString())
        if (sc.isPreferredSupplier) {
          productSupplierDao.clearPreferredForOtherSuppliers(productId, sc.supplierId)
        }
      }

      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "SAVE_PRODUCT",
        members = touchedMembers
      )
      productId
    }
  }

  suspend fun softDelete(productId: Long) = guardSessionMutation(mutationGate) {
    db.withTransaction {
      val existing = productDao.getProductSync(productId) ?: return@withTransaction
      if (!existing.isActive) return@withTransaction
      val now = System.currentTimeMillis()
      productDao.softDelete(productId, now)
      val auditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "PRODUCT",
          entityId = productId,
          reason = "Product archived / soft-deleted",
          beforeJson = JSONObject()
            .put("name", existing.name)
            .put("sku", existing.sku)
            .put("category", existing.category)
            .put("isActive", existing.isActive)
            .toString(),
          afterJson = JSONObject()
            .put("isActive", false)
            .put("deletedAt", now)
            .toString(),
          operationReference = existing.sku,
          createdAt = now
        )
      )
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "SOFT_DELETE_PRODUCT",
        members = listOf(
          "products" to productId.toString(),
          "financial_audit_logs" to auditId.toString()
        ),
        occurredAtMs = now
      )
    }
  }
}

class SupplierRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val supplierDao = db.supplierDao()
  private val subledgerDao = db.subledgerDao()
  private val allocationDao = db.paymentAllocationDao()
  private val purchaseDao = db.purchaseInvoiceDao()
  private val productSupplierDao = db.productSupplierDao()
  private val auditDao = db.financialAuditLogDao()

  val allProductSuppliers: Flow<List<ProductSupplier>> = productSupplierDao.getAll().map { list ->
    list.map { it.toDomain() }
  }

  suspend fun getProductCostsForSupplierSync(supplierId: Long): List<ProductSupplier> {
    return productSupplierDao.getProductsForSupplierSync(supplierId).map { it.toDomain() }
  }

  val allActiveSuppliers: Flow<List<Supplier>> = supplierDao.getAllActive().map { list ->
    list.map { it.toDomain() }
  }

  val allSuppliersIncludingArchived: Flow<List<Supplier>> = supplierDao.getAllIncludingArchived().map { list ->
    list.map { it.toDomain() }
  }

  val activeSupplierCount: Flow<Int> = supplierDao.countActive()

  fun searchSuppliers(query: String): Flow<List<Supplier>> {
    return if (query.isBlank()) allActiveSuppliers else supplierDao.search(query).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun getSupplierWithBalance(supplierId: Long): Flow<Pair<Supplier?, Long>> {
    val supplierFlow = supplierDao.getById(supplierId).map { it?.toDomain() }
    val entriesFlow = subledgerDao.getEntriesForParty(PartyType.SUPPLIER, supplierId).map { list ->
      list.map { it.toDomain() }
    }

    return combine(supplierFlow, entriesFlow) { supplier, entries ->
      val balance = SubledgerCalculationEngine.calculateSupplierBalance(entries)
      supplier to balance
    }
  }

  private suspend fun buildSupplierOpeningTargets(supplierId: Long): List<OpeningBalanceAllocationTarget> {
    val openingEntries = subledgerDao.getActiveEntriesByTypeForPartySync(
      partyType = PartyType.SUPPLIER,
      partyId = supplierId,
      entryType = SubledgerEntryType.OPENING_BALANCE
    ).filter { it.creditPaise > 0L }
    var alreadyAllocated = allocationDao.getTotalAllocatedOpeningBalancePaiseSync(PartyType.SUPPLIER, supplierId)
    return openingEntries.map { entry ->
      val consumedForEntry = kotlin.math.min(alreadyAllocated, entry.creditPaise)
      alreadyAllocated -= consumedForEntry
      OpeningBalanceAllocationTarget(
        subledgerEntryId = entry.id,
        originalAmountPaise = entry.creditPaise,
        alreadyAllocatedPaise = consumedForEntry,
        entryDate = entry.entryDate
      )
    }
  }

  suspend fun saveSupplier(
    supplier: Supplier,
    openingEditReason: String = "Opening balance updated",
    productCosts: List<ProductSupplier> = emptyList(),
    replaceProductCosts: Boolean = false
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val isNew = supplier.id == 0L
    val existing = if (!isNew) {
      supplierDao.getSupplierSync(supplier.id)
        ?: throw IllegalArgumentException("Supplier #${supplier.id} not found")
    } else null

    val entityToSave = supplier.toEntity().let {
      if (existing != null) {
        it.copy(
          isActive = existing.isActive,
          createdAt = existing.createdAt,
          deletedAt = existing.deletedAt
        )
      } else it
    }

    val supplierId = if (isNew) {
      supplierDao.insert(entityToSave)
    } else {
      supplierDao.update(entityToSave)
      supplier.id
    }
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("suppliers" to supplierId.toString())

    val openingChanged = existing == null ||
      existing.openingBalancePaise != supplier.openingBalancePaise ||
      existing.openingBalanceDate != supplier.openingBalanceDate

    if (openingChanged) {
      val freedOpeningPaymentAllocations = mutableListOf<PaymentAllocationEntity>()
      var hadOldOpeningAdvanceSettledInvoices = false

      if (existing != null) {
        val activeOpeningEntries = subledgerDao.getActiveEntriesByTypeForPartySync(
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          entryType = SubledgerEntryType.OPENING_BALANCE
        )
        val oldOpeningEntryIds = activeOpeningEntries.map { it.id }.toSet()

        // 1. Reverse allocations sourced from old negative opening balance advance entries
        val invoiceReversalTotals = mutableMapOf<Long, Long>()
        for (oldEntryId in oldOpeningEntryIds) {
          val oldOpeningAllocs = allocationDao.getActiveForPaymentSync(oldEntryId)
          for (alloc in oldOpeningAllocs) {
            allocationDao.markReversed(alloc.id)
            touchedMembers.add("payment_allocations" to alloc.id.toString())
            if (alloc.allocationType == PaymentAllocationType.INVOICE && alloc.invoiceId != null) {
              hadOldOpeningAdvanceSettledInvoices = true
              invoiceReversalTotals[alloc.invoiceId] =
                (invoiceReversalTotals[alloc.invoiceId] ?: 0L) + alloc.allocatedAmountPaise
            }
          }
        }
        for ((invId, reversedAmt) in invoiceReversalTotals) {
          val inv = purchaseDao.getById(invId) ?: continue
          val newPaid = (inv.paidAmountPaise - reversedAmt).coerceIn(0L, inv.totalAmountPaise)
          val newStatus = when {
            newPaid >= inv.totalAmountPaise -> PaymentStatus.PAID
            newPaid > 0L -> PaymentStatus.PARTIALLY_PAID
            else -> PaymentStatus.UNPAID
          }
          purchaseDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = newStatus))
          touchedMembers.add("purchase_invoices" to invId.toString())
        }

        // 2. Collect & reverse active OPENING_BALANCE settlement allocations tied to old opening entries
        val activeObAllocations = allocationDao.getActiveAllocationsByTypeForPartySync(
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          allocationType = PaymentAllocationType.OPENING_BALANCE
        )
        for (alloc in activeObAllocations) {
          allocationDao.markReversed(alloc.id)
          touchedMembers.add("payment_allocations" to alloc.id.toString())
          if (alloc.paymentId !in oldOpeningEntryIds) {
            freedOpeningPaymentAllocations.add(alloc)
          }
        }

        // 3. Reverse old opening subledger entries (immutable audit trail preserved)
        for (oldEntry in activeOpeningEntries) {
          subledgerDao.markReversed(oldEntry.id)
          touchedMembers.add("subledger_entries" to oldEntry.id.toString())
        }
      }

      // 4. Insert new opening subledger entry and negative-balance ADVANCE allocation if applicable
      var newNegativeOpeningAdvId: Long? = null
      if (supplier.openingBalancePaise != 0L) {
        val credit = if (supplier.openingBalancePaise > 0L) supplier.openingBalancePaise else 0L
        val debit = if (supplier.openingBalancePaise < 0L) kotlin.math.abs(supplier.openingBalancePaise) else 0L
        val noteText = if (existing == null) {
          "Initial opening balance payable"
        } else {
          "Updated opening balance payable (previous: ${SubledgerCalculationEngine.formatPaise(existing.openingBalancePaise)})"
        }
        val newOpeningId = subledgerDao.insert(
          SubledgerEntryEntity(
            partyType = PartyType.SUPPLIER,
            partyId = supplierId,
            entryType = SubledgerEntryType.OPENING_BALANCE,
            referenceType = "SUPPLIER_OPENING",
            referenceId = supplierId,
            debitPaise = debit,
            creditPaise = credit,
            entryDate = supplier.openingBalanceDate,
            notes = noteText
          )
        )
        touchedMembers.add("subledger_entries" to newOpeningId.toString())
        if (supplier.openingBalancePaise < 0L) {
          newNegativeOpeningAdvId = allocationDao.insert(
            PaymentAllocationEntity(
              paymentId = newOpeningId,
              partyType = PartyType.SUPPLIER,
              partyId = supplierId,
              allocationType = PaymentAllocationType.ADVANCE,
              invoiceId = null,
              allocatedAmountPaise = kotlin.math.abs(customerSafeOpening(supplier.openingBalancePaise)),
              allocatedAt = supplier.openingBalanceDate,
              notes = "Opening balance advance credit"
            )
          )
          touchedMembers.add("payment_allocations" to newNegativeOpeningAdvId.toString())
        }
      }

      // 5. Reconcile freed OPENING_BALANCE payment allocations FIFO across new OB, unpaid bills, or ADVANCE
      for (freedAlloc in freedOpeningPaymentAllocations.sortedWith(compareBy<PaymentAllocationEntity> { it.allocatedAt }.thenBy { it.id })) {
        val openingTargets = buildSupplierOpeningTargets(supplierId)
        val unpaidInvoices = purchaseDao.getUnpaidForSupplier(supplierId)
        val invoiceTargets = unpaidInvoices.map { inv ->
          InvoiceAllocationTarget(
            invoiceId = inv.id,
            totalAmountPaise = inv.totalAmountPaise,
            alreadyPaidPaise = inv.paidAmountPaise,
            invoiceDate = inv.invoiceDate
          )
        }
        val reconciled = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
          paymentId = freedAlloc.paymentId,
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          totalPaymentPaise = freedAlloc.allocatedAmountPaise,
          openingBalances = openingTargets,
          invoices = invoiceTargets,
          allocatedAt = freedAlloc.allocatedAt,
          advanceNote = "Reconciled supplier advance after opening balance edit"
        )
        for (alloc in reconciled.allocations) {
          val note = when (alloc.allocationType) {
            PaymentAllocationType.OPENING_BALANCE -> "Reconciled opening balance settlement"
            PaymentAllocationType.INVOICE -> "Reconciled invoice allocation after opening balance edit"
            PaymentAllocationType.ADVANCE -> alloc.notes
          }
          val insId = allocationDao.insert(alloc.copy(notes = note).toEntity())
          touchedMembers.add("payment_allocations" to insId.toString())
        }
        for ((invId, addedPaid) in reconciled.invoiceAdditionalPaidPaise) {
          if (addedPaid <= 0L) continue
          val inv = unpaidInvoices.first { it.id == invId }
          val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
          val status = reconciled.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
          purchaseDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
          touchedMembers.add("purchase_invoices" to invId.toString())
        }
      }

      // 6. If positive opening balance increased/created and active advances exist, apply advances to remaining OB only
      if (supplier.openingBalancePaise > 0L) {
        val activeAdvances = allocationDao.getActiveAllocationsByTypeForPartySync(
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          allocationType = PaymentAllocationType.ADVANCE
        )
        for (adv in activeAdvances) {
          val openingTargets = buildSupplierOpeningTargets(supplierId)
          if (openingTargets.none { it.remainingUnpaidPaise > 0L }) break
          val result = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
            paymentId = adv.paymentId,
            partyType = PartyType.SUPPLIER,
            partyId = supplierId,
            totalPaymentPaise = adv.allocatedAmountPaise,
            openingBalances = openingTargets,
            invoices = emptyList(),
            allocatedAt = adv.allocatedAt,
            advanceNote = adv.notes
          )
          if (result.openingBalanceAllocatedPaise <= 0L) break
          allocationDao.markReversed(adv.id)
          touchedMembers.add("payment_allocations" to adv.id.toString())
          for (alloc in result.allocations) {
            val updatedNote = if (alloc.allocationType == PaymentAllocationType.OPENING_BALANCE) {
              "Reconciled advance to updated opening balance"
            } else alloc.notes
            val insId = allocationDao.insert(alloc.copy(notes = updatedNote).toEntity())
            touchedMembers.add("payment_allocations" to insId.toString())
          }
        }
      }

      // 7. If an edited negative opening balance previously had advance applied to invoices, re-apply up to new advance
      if (newNegativeOpeningAdvId != null && hadOldOpeningAdvanceSettledInvoices) {
        val advEntity = allocationDao.getActiveAllocationsByTypeForPartySync(
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          allocationType = PaymentAllocationType.ADVANCE
        ).firstOrNull { it.id == newNegativeOpeningAdvId }
        if (advEntity != null) {
          val unpaidInvoices = purchaseDao.getUnpaidForSupplier(supplierId)
          if (unpaidInvoices.isNotEmpty()) {
            val invoiceTargets = unpaidInvoices.map { inv ->
              InvoiceAllocationTarget(
                invoiceId = inv.id,
                totalAmountPaise = inv.totalAmountPaise,
                alreadyPaidPaise = inv.paidAmountPaise,
                invoiceDate = inv.invoiceDate
              )
            }
            val result = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
              paymentId = advEntity.paymentId,
              partyType = PartyType.SUPPLIER,
              partyId = supplierId,
              totalPaymentPaise = advEntity.allocatedAmountPaise,
              openingBalances = emptyList(),
              invoices = invoiceTargets,
              allocatedAt = supplier.openingBalanceDate,
              advanceNote = "Remaining opening balance advance credit"
            )
            if (result.invoiceAdditionalPaidPaise.values.sum() > 0L) {
              allocationDao.markReversed(advEntity.id)
              touchedMembers.add("payment_allocations" to advEntity.id.toString())
              for (alloc in result.allocations) {
                val insId = allocationDao.insert(alloc.toEntity())
                touchedMembers.add("payment_allocations" to insId.toString())
              }
              for ((invId, addedPaid) in result.invoiceAdditionalPaidPaise) {
                if (addedPaid <= 0L) continue
                val inv = unpaidInvoices.first { it.id == invId }
                val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
                val status = result.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
                purchaseDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
                touchedMembers.add("purchase_invoices" to invId.toString())
              }
            }
          }
        }
      }
      if (existing != null) {
        val beforeSnap = JSONObject()
          .put("openingBalancePaise", existing.openingBalancePaise)
          .put("openingBalanceDate", existing.openingBalanceDate)
          .toString()
        val afterSnap = JSONObject()
          .put("openingBalancePaise", supplier.openingBalancePaise)
          .put("openingBalanceDate", supplier.openingBalanceDate)
          .toString()
        val obAuditId = auditDao.insert(
          FinancialAuditLogEntity(
            operationType = AuditOperationType.OPENING_BALANCE_EDIT,
            entityType = "SUPPLIER",
            entityId = supplierId,
            relatedPartyType = PartyType.SUPPLIER,
            relatedPartyId = supplierId,
            reason = openingEditReason.ifBlank { "Customer opening balance updated" }.let {
              if (it == "Opening balance updated" || it == "Customer opening balance updated") "Supplier opening balance updated" else it
            },
            beforeJson = beforeSnap,
            afterJson = afterSnap,
            operationReference = supplier.name
          )
        )
        touchedMembers.add("financial_audit_logs" to obAuditId.toString())
      }
    }

      if (replaceProductCosts) {
        val keptProductIds = productCosts.map { it.productId }.toSet()
        val existingRows = productSupplierDao.getProductsForSupplierSync(supplierId)
        existingRows
          .filter { it.productId !in keptProductIds }
          .forEach { productSupplierDao.delete(it) }
      }

      for (sc in productCosts) {
        if (sc.purchaseCostPaise != null) {
          require(sc.purchaseCostPaise >= 0L) { "Supplier piece cost cannot be negative" }
        }
        if (sc.purchaseCostPerBoxPaise != null) {
          require(sc.purchaseCostPerBoxPaise >= 0L) { "Supplier box cost cannot be negative" }
        }
        val existingSc = productSupplierDao.getSpecificSupplierCost(sc.productId, supplierId)
        val scId = productSupplierDao.insertOrUpdate(
          ProductSupplierEntity(
            id = existingSc?.id ?: sc.id,
            productId = sc.productId,
            supplierId = supplierId,
            supplierProductCode = sc.supplierProductCode.trim(),
            purchaseCostPaise = sc.purchaseCostPaise,
            isPreferredSupplier = sc.isPreferredSupplier,
            purchaseCostPerBoxPaise = sc.purchaseCostPerBoxPaise
          )
        )
        touchedMembers.add("product_suppliers" to scId.toString())
        if (sc.isPreferredSupplier) {
          productSupplierDao.clearPreferredForOtherSuppliers(sc.productId, supplierId)
        }
      }

      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "SAVE_SUPPLIER",
        members = touchedMembers
      )
      supplierId
    }
  }

  private fun customerSafeOpening(amount: Long): Long = kotlin.math.abs(amount)

  suspend fun softDelete(supplierId: Long) = guardSessionMutation(mutationGate) {
    db.withTransaction {
      val existing = supplierDao.getSupplierSync(supplierId) ?: return@withTransaction
      if (!existing.isActive) return@withTransaction
      val now = System.currentTimeMillis()
      supplierDao.softDelete(supplierId, now)
      val auditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "SUPPLIER",
          entityId = supplierId,
          relatedPartyType = PartyType.SUPPLIER,
          relatedPartyId = supplierId,
          reason = "Supplier archived / soft-deleted",
          beforeJson = JSONObject()
            .put("name", existing.name)
            .put("isActive", existing.isActive)
            .toString(),
          afterJson = JSONObject()
            .put("isActive", false)
            .put("deletedAt", now)
            .toString(),
          operationReference = existing.name,
          createdAt = now
        )
      )
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "SOFT_DELETE_SUPPLIER",
        members = listOf(
          "suppliers" to supplierId.toString(),
          "financial_audit_logs" to auditId.toString()
        ),
        occurredAtMs = now
      )
    }
  }
}

class CustomerRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val customerDao = db.customerDao()
  private val subledgerDao = db.subledgerDao()
  private val priceDao = db.customerProductPriceDao()
  private val allocationDao = db.paymentAllocationDao()
  private val salesDao = db.salesInvoiceDao()
  private val auditDao = db.financialAuditLogDao()

  val allActiveCustomers: Flow<List<Customer>> = customerDao.getAllActive().map { list ->
    list.map { it.toDomain() }
  }

  val allCustomersIncludingArchived: Flow<List<Customer>> = customerDao.getAllIncludingArchived().map { list ->
    list.map { it.toDomain() }
  }

  val activeCustomerCount: Flow<Int> = customerDao.countActive()

  fun searchCustomers(query: String): Flow<List<Customer>> {
    return if (query.isBlank()) allActiveCustomers else customerDao.search(query).map { list ->
      list.map { it.toDomain() }
    }
  }

  val allCustomerProductPrices: Flow<List<CustomerProductPrice>> = priceDao.getAll().map { list ->
    list.map { it.toDomain() }
  }

  fun getCustomPrices(customerId: Long): Flow<List<CustomerProductPrice>> {
    return priceDao.getCustomPricesForCustomer(customerId).map { list ->
      list.map { it.toDomain() }
    }
  }

  suspend fun getCustomPricesSync(customerId: Long): List<CustomerProductPrice> {
    return priceDao.getCustomPricesForCustomerSync(customerId).map { it.toDomain() }
  }

  suspend fun getPriceForCustomerProduct(customerId: Long, productId: Long): Long? {
    return priceDao.getPrice(customerId, productId)?.customSellingPricePaise
  }

  suspend fun getCustomPriceEntrySync(customerId: Long, productId: Long): CustomerProductPrice? {
    return priceDao.getPrice(customerId, productId)?.toDomain()
  }

  private suspend fun buildCustomerOpeningTargets(customerId: Long): List<OpeningBalanceAllocationTarget> {
    val openingEntries = subledgerDao.getActiveEntriesByTypeForPartySync(
      partyType = PartyType.CUSTOMER,
      partyId = customerId,
      entryType = SubledgerEntryType.OPENING_BALANCE
    ).filter { it.debitPaise > 0L }
    var alreadyAllocated = allocationDao.getTotalAllocatedOpeningBalancePaiseSync(PartyType.CUSTOMER, customerId)
    return openingEntries.map { entry ->
      val consumedForEntry = kotlin.math.min(alreadyAllocated, entry.debitPaise)
      alreadyAllocated -= consumedForEntry
      OpeningBalanceAllocationTarget(
        subledgerEntryId = entry.id,
        originalAmountPaise = entry.debitPaise,
        alreadyAllocatedPaise = consumedForEntry,
        entryDate = entry.entryDate
      )
    }
  }

  suspend fun saveCustomer(
    customer: Customer,
    customPrices: List<CustomerProductPrice> = emptyList(),
    replaceCustomPrices: Boolean = false,
    openingEditReason: String = "Opening balance updated"
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val isNew = customer.id == 0L
    val existing = if (!isNew) {
      customerDao.getCustomerSync(customer.id)
        ?: throw IllegalArgumentException("Customer #${customer.id} not found")
    } else null

    val entityToSave = customer.toEntity().let {
      if (existing != null) {
        it.copy(
          isActive = existing.isActive,
          createdAt = existing.createdAt,
          deletedAt = existing.deletedAt
        )
      } else it
    }

    val customerId = if (isNew) {
      customerDao.insert(entityToSave)
    } else {
      customerDao.update(entityToSave)
      customer.id
    }
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("customers" to customerId.toString())

    val openingChanged = existing == null ||
      existing.openingBalancePaise != customer.openingBalancePaise ||
      existing.openingBalanceDate != customer.openingBalanceDate

    if (openingChanged) {
      val freedOpeningPaymentAllocations = mutableListOf<PaymentAllocationEntity>()
      var hadOldOpeningAdvanceSettledInvoices = false

      if (existing != null) {
        val activeOpeningEntries = subledgerDao.getActiveEntriesByTypeForPartySync(
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          entryType = SubledgerEntryType.OPENING_BALANCE
        )
        val oldOpeningEntryIds = activeOpeningEntries.map { it.id }.toSet()

        // 1. Reverse allocations sourced from old negative opening balance advance entries
        val invoiceReversalTotals = mutableMapOf<Long, Long>()
        for (oldEntryId in oldOpeningEntryIds) {
          val oldOpeningAllocs = allocationDao.getActiveForPaymentSync(oldEntryId)
          for (alloc in oldOpeningAllocs) {
            allocationDao.markReversed(alloc.id)
            touchedMembers.add("payment_allocations" to alloc.id.toString())
            if (alloc.allocationType == PaymentAllocationType.INVOICE && alloc.invoiceId != null) {
              hadOldOpeningAdvanceSettledInvoices = true
              invoiceReversalTotals[alloc.invoiceId] =
                (invoiceReversalTotals[alloc.invoiceId] ?: 0L) + alloc.allocatedAmountPaise
            }
          }
        }
        for ((invId, reversedAmt) in invoiceReversalTotals) {
          val inv = salesDao.getById(invId) ?: continue
          val newPaid = (inv.paidAmountPaise - reversedAmt).coerceIn(0L, inv.totalAmountPaise)
          val newStatus = when {
            newPaid >= inv.totalAmountPaise -> PaymentStatus.PAID
            newPaid > 0L -> PaymentStatus.PARTIALLY_PAID
            else -> PaymentStatus.UNPAID
          }
          salesDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = newStatus))
          touchedMembers.add("sales_invoices" to invId.toString())
        }

        // 2. Collect & reverse active OPENING_BALANCE settlement allocations tied to old opening entries
        val activeObAllocations = allocationDao.getActiveAllocationsByTypeForPartySync(
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          allocationType = PaymentAllocationType.OPENING_BALANCE
        )
        for (alloc in activeObAllocations) {
          allocationDao.markReversed(alloc.id)
          touchedMembers.add("payment_allocations" to alloc.id.toString())
          if (alloc.paymentId !in oldOpeningEntryIds) {
            freedOpeningPaymentAllocations.add(alloc)
          }
        }

        // 3. Reverse old opening subledger entries (immutable audit trail preserved)
        for (oldEntry in activeOpeningEntries) {
          subledgerDao.markReversed(oldEntry.id)
          touchedMembers.add("subledger_entries" to oldEntry.id.toString())
        }
      }

      // 4. Insert new opening subledger entry and negative-balance ADVANCE allocation if applicable
      var newNegativeOpeningAdvId: Long? = null
      if (customer.openingBalancePaise != 0L) {
        val debit = if (customer.openingBalancePaise > 0L) customer.openingBalancePaise else 0L
        val credit = if (customer.openingBalancePaise < 0L) kotlin.math.abs(customer.openingBalancePaise) else 0L
        val noteText = if (existing == null) {
          "Initial opening balance receivable"
        } else {
          "Updated opening balance receivable (previous: ${SubledgerCalculationEngine.formatPaise(existing.openingBalancePaise)})"
        }
        val newOpeningId = subledgerDao.insert(
          SubledgerEntryEntity(
            partyType = PartyType.CUSTOMER,
            partyId = customerId,
            entryType = SubledgerEntryType.OPENING_BALANCE,
            referenceType = "CUSTOMER_OPENING",
            referenceId = customerId,
            debitPaise = debit,
            creditPaise = credit,
            entryDate = customer.openingBalanceDate,
            notes = noteText
          )
        )
        touchedMembers.add("subledger_entries" to newOpeningId.toString())
        if (customer.openingBalancePaise < 0L) {
          newNegativeOpeningAdvId = allocationDao.insert(
            PaymentAllocationEntity(
              paymentId = newOpeningId,
              partyType = PartyType.CUSTOMER,
              partyId = customerId,
              allocationType = PaymentAllocationType.ADVANCE,
              invoiceId = null,
              allocatedAmountPaise = kotlin.math.abs(customer.openingBalancePaise),
              allocatedAt = customer.openingBalanceDate,
              notes = "Opening balance advance credit"
            )
          )
          touchedMembers.add("payment_allocations" to newNegativeOpeningAdvId.toString())
        }
      }

      // 5. Reconcile freed OPENING_BALANCE payment allocations FIFO across new OB, unpaid invoices, or ADVANCE
      for (freedAlloc in freedOpeningPaymentAllocations.sortedWith(compareBy<PaymentAllocationEntity> { it.allocatedAt }.thenBy { it.id })) {
        val openingTargets = buildCustomerOpeningTargets(customerId)
        val unpaidInvoices = salesDao.getUnpaidForCustomer(customerId)
        val invoiceTargets = unpaidInvoices.map { inv ->
          InvoiceAllocationTarget(
            invoiceId = inv.id,
            totalAmountPaise = inv.totalAmountPaise,
            alreadyPaidPaise = inv.paidAmountPaise,
            invoiceDate = inv.invoiceDate
          )
        }
        val reconciled = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
          paymentId = freedAlloc.paymentId,
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          totalPaymentPaise = freedAlloc.allocatedAmountPaise,
          openingBalances = openingTargets,
          invoices = invoiceTargets,
          allocatedAt = freedAlloc.allocatedAt,
          advanceNote = "Reconciled customer advance after opening balance edit"
        )
        for (alloc in reconciled.allocations) {
          val note = when (alloc.allocationType) {
            PaymentAllocationType.OPENING_BALANCE -> "Reconciled opening balance settlement"
            PaymentAllocationType.INVOICE -> "Reconciled invoice allocation after opening balance edit"
            PaymentAllocationType.ADVANCE -> alloc.notes
          }
          val insId = allocationDao.insert(alloc.copy(notes = note).toEntity())
          touchedMembers.add("payment_allocations" to insId.toString())
        }
        for ((invId, addedPaid) in reconciled.invoiceAdditionalPaidPaise) {
          if (addedPaid <= 0L) continue
          val inv = unpaidInvoices.first { it.id == invId }
          val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
          val status = reconciled.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
          salesDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
          touchedMembers.add("sales_invoices" to invId.toString())
        }
      }

      // 6. If positive opening balance increased/created and active advances exist, apply advances to remaining OB only
      if (customer.openingBalancePaise > 0L) {
        val activeAdvances = allocationDao.getActiveAllocationsByTypeForPartySync(
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          allocationType = PaymentAllocationType.ADVANCE
        )
        for (adv in activeAdvances) {
          val openingTargets = buildCustomerOpeningTargets(customerId)
          if (openingTargets.none { it.remainingUnpaidPaise > 0L }) break
          val result = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
            paymentId = adv.paymentId,
            partyType = PartyType.CUSTOMER,
            partyId = customerId,
            totalPaymentPaise = adv.allocatedAmountPaise,
            openingBalances = openingTargets,
            invoices = emptyList(),
            allocatedAt = adv.allocatedAt,
            advanceNote = adv.notes
          )
          if (result.openingBalanceAllocatedPaise <= 0L) break
          allocationDao.markReversed(adv.id)
          touchedMembers.add("payment_allocations" to adv.id.toString())
          for (alloc in result.allocations) {
            val updatedNote = if (alloc.allocationType == PaymentAllocationType.OPENING_BALANCE) {
              "Reconciled advance to updated opening balance"
            } else alloc.notes
            val insId = allocationDao.insert(alloc.copy(notes = updatedNote).toEntity())
            touchedMembers.add("payment_allocations" to insId.toString())
          }
        }
      }

      // 7. If an edited negative opening balance previously had advance applied to invoices, re-apply up to new advance
      if (newNegativeOpeningAdvId != null && hadOldOpeningAdvanceSettledInvoices) {
        val advEntity = allocationDao.getActiveAllocationsByTypeForPartySync(
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          allocationType = PaymentAllocationType.ADVANCE
        ).firstOrNull { it.id == newNegativeOpeningAdvId }
        if (advEntity != null) {
          val unpaidInvoices = salesDao.getUnpaidForCustomer(customerId)
          if (unpaidInvoices.isNotEmpty()) {
            val invoiceTargets = unpaidInvoices.map { inv ->
              InvoiceAllocationTarget(
                invoiceId = inv.id,
                totalAmountPaise = inv.totalAmountPaise,
                alreadyPaidPaise = inv.paidAmountPaise,
                invoiceDate = inv.invoiceDate
              )
            }
            val result = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
              paymentId = advEntity.paymentId,
              partyType = PartyType.CUSTOMER,
              partyId = customerId,
              totalPaymentPaise = advEntity.allocatedAmountPaise,
              openingBalances = emptyList(),
              invoices = invoiceTargets,
              allocatedAt = customer.openingBalanceDate,
              advanceNote = "Remaining opening balance advance credit"
            )
            if (result.invoiceAdditionalPaidPaise.values.sum() > 0L) {
              allocationDao.markReversed(advEntity.id)
              touchedMembers.add("payment_allocations" to advEntity.id.toString())
              for (alloc in result.allocations) {
                val insId = allocationDao.insert(alloc.toEntity())
                touchedMembers.add("payment_allocations" to insId.toString())
              }
              for ((invId, addedPaid) in result.invoiceAdditionalPaidPaise) {
                if (addedPaid <= 0L) continue
                val inv = unpaidInvoices.first { it.id == invId }
                val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
                val status = result.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
                salesDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
                touchedMembers.add("sales_invoices" to invId.toString())
              }
            }
          }
        }
      }
      if (existing != null) {
        val beforeSnap = JSONObject()
          .put("openingBalancePaise", existing.openingBalancePaise)
          .put("openingBalanceDate", existing.openingBalanceDate)
          .toString()
        val afterSnap = JSONObject()
          .put("openingBalancePaise", customer.openingBalancePaise)
          .put("openingBalanceDate", customer.openingBalanceDate)
          .toString()
        val obAuditId = auditDao.insert(
          FinancialAuditLogEntity(
            operationType = AuditOperationType.OPENING_BALANCE_EDIT,
            entityType = "CUSTOMER",
            entityId = customerId,
            relatedPartyType = PartyType.CUSTOMER,
            relatedPartyId = customerId,
            reason = openingEditReason.ifBlank { "Customer opening balance updated" },
            beforeJson = beforeSnap,
            afterJson = afterSnap,
            operationReference = customer.shopName
          )
        )
        touchedMembers.add("financial_audit_logs" to obAuditId.toString())
      }
    }

    if (replaceCustomPrices) {
      priceDao.deleteAllForCustomer(customerId)
    }

    for (cp in customPrices) {
      if (cp.customSellingPricePaise != null) {
        require(cp.customSellingPricePaise >= 0L) { "Custom piece price cannot be negative" }
      }
      if (cp.customSellingPricePerBoxPaise != null) {
        require(cp.customSellingPricePerBoxPaise >= 0L) { "Custom box price cannot be negative" }
      }
      if (cp.customSellingPricePaise == null && cp.customSellingPricePerBoxPaise == null) {
        if (!replaceCustomPrices) {
          priceDao.delete(customerId, cp.productId)
        }
        continue
      }
      val existingPrice = if (!replaceCustomPrices) priceDao.getPrice(customerId, cp.productId) else null
      val cpId = priceDao.insertOrUpdate(
        CustomerProductPriceEntity(
          id = existingPrice?.id ?: 0L,
          customerId = customerId,
          productId = cp.productId,
          customSellingPricePaise = cp.customSellingPricePaise,
          customSellingPricePerBoxPaise = cp.customSellingPricePerBoxPaise
        )
      )
      touchedMembers.add("customer_product_prices" to cpId.toString())
    }

    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "SAVE_CUSTOMER",
      members = touchedMembers
    )
    customerId
    }
  }

  suspend fun softDelete(customerId: Long) = guardSessionMutation(mutationGate) {
    db.withTransaction {
      val existing = customerDao.getCustomerSync(customerId) ?: return@withTransaction
      if (!existing.isActive) return@withTransaction
      val now = System.currentTimeMillis()
      customerDao.softDelete(customerId, now)
      val auditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "CUSTOMER",
          entityId = customerId,
          relatedPartyType = PartyType.CUSTOMER,
          relatedPartyId = customerId,
          reason = "Customer archived / soft-deleted",
          beforeJson = JSONObject()
            .put("shopName", existing.shopName)
            .put("isActive", existing.isActive)
            .toString(),
          afterJson = JSONObject()
            .put("isActive", false)
            .put("deletedAt", now)
            .toString(),
          operationReference = existing.shopName,
          createdAt = now
        )
      )
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "SOFT_DELETE_CUSTOMER",
        members = listOf(
          "customers" to customerId.toString(),
          "financial_audit_logs" to auditId.toString()
        ),
        occurredAtMs = now
      )
    }
  }
}

class SubledgerRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val subledgerDao = db.subledgerDao()
  private val allocationDao = db.paymentAllocationDao()
  private val purchaseDao = db.purchaseInvoiceDao()
  private val salesDao = db.salesInvoiceDao()
  private val auditDao = db.financialAuditLogDao()
  private val operationDao = db.financialOperationDao()

  val allEntries: Flow<List<SubledgerEntry>> = subledgerDao.getAllEntries().map { list ->
    list.map { it.toDomain() }
  }

  fun getEntriesForParty(partyType: PartyType, partyId: Long): Flow<List<SubledgerEntry>> {
    return subledgerDao.getEntriesForParty(partyType, partyId).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun getActiveAllocationsForParty(partyType: PartyType, partyId: Long): Flow<List<PaymentAllocation>> {
    return allocationDao.getActiveAllocationsForParty(partyType, partyId).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun getAllAllocationsIncludingReversedForParty(partyType: PartyType, partyId: Long): Flow<List<PaymentAllocation>> {
    return allocationDao.getAllIncludingReversedForParty(partyType, partyId).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun getAvailableAdvancePaise(partyType: PartyType, partyId: Long): Flow<Long> {
    return allocationDao.getAvailableAdvancePaise(partyType, partyId)
  }

  suspend fun getAvailableAdvancePaiseSync(partyType: PartyType, partyId: Long): Long {
    return allocationDao.getAvailableAdvancePaiseSync(partyType, partyId)
  }

  fun getAllActiveAllocationsByPartyType(partyType: PartyType): Flow<List<PaymentAllocation>> {
    return allocationDao.getAllActiveAllocationsByPartyType(partyType).map { list ->
      list.map { it.toDomain() }
    }
  }

  suspend fun recordEntry(entry: SubledgerEntry): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
      val entryId = subledgerDao.insert(entry.toEntity())
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "RECORD_SUBLEDGER_ENTRY",
        members = listOf("subledger_entries" to entryId.toString()),
        occurredAtMs = entry.entryDate
      )
      entryId
    }
  }

  suspend fun reverseEntry(
    entryId: Long,
    idempotencyKey: String? = null
  ) = guardSessionMutation(mutationGate) {
    val entry = subledgerDao.getByIdSync(entryId)
      ?: throw IllegalArgumentException("Subledger entry #$entryId not found")
    if (entry.entryType == SubledgerEntryType.PAYMENT) {
      reversePaymentTransaction(
        entryId = entryId,
        reason = "Manual payment reversal",
        advanceStrategy = AdvanceReversalStrategy.CASCADE_UNAPPLY,
        idempotencyKey = idempotencyKey
      )
    } else {
      db.withTransaction {
        val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
        val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
          "REV_ENTRY|$entryId|${entry.partyType.name}|${entry.partyId}|${entry.entryType.name}"
        )
        when (FinancialIdempotencyService.checkExisting(
          dao = operationDao,
          scope = FinancialOperationScope.REVERSE_SUBLEDGER_ENTRY,
          idempotencyKey = normalizedKey,
          payloadHash = payloadHash
        )) {
          is IdempotencyCheckResult.ReplayExisting -> return@withTransaction
          IdempotencyCheckResult.ProceedNew -> Unit
        }
        val latest = subledgerDao.getByIdSync(entryId)
          ?: throw IllegalArgumentException("Subledger entry #$entryId not found")
        if (latest.isReversed) {
          throw IllegalStateException("Subledger entry #$entryId is already reversed")
        }
        val now = System.currentTimeMillis()
        subledgerDao.markReversed(entryId, now, "Manual entry reversal")
        val auditId = auditDao.insert(
          FinancialAuditLogEntity(
            operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
            entityType = "SUBLEDGER_ENTRY",
            entityId = entryId,
            relatedPartyType = latest.partyType,
            relatedPartyId = latest.partyId,
            reason = "Manual entry reversal",
            beforeJson = JSONObject().put("isReversed", false).put("entryType", latest.entryType.name).toString(),
            afterJson = JSONObject().put("isReversed", true).toString(),
            operationReference = "${latest.referenceType}#${latest.referenceId}",
            createdAt = now
          )
        )
        FinancialIdempotencyService.recordCommitted(
          dao = operationDao,
          scope = FinancialOperationScope.REVERSE_SUBLEDGER_ENTRY,
          idempotencyKey = normalizedKey,
          payloadHash = payloadHash,
          resultEntityType = "SUBLEDGER_ENTRY_REVERSAL",
          resultEntityId = entryId
        )
        val touchedMembers = mutableListOf(
          "subledger_entries" to entryId.toString(),
          "financial_audit_logs" to auditId.toString()
        )
        normalizedKey?.let { key ->
          operationDao.getByScopeAndKeySync(FinancialOperationScope.REVERSE_SUBLEDGER_ENTRY, key)?.let { op ->
            touchedMembers.add("financial_operations" to op.id.toString())
          }
        }
        TransactionalOperationJournal.recordInTransaction(
          db = db,
          operationScope = "REVERSE_SUBLEDGER_ENTRY",
          members = touchedMembers,
          occurredAtMs = now
        )
      }
    }
  }

  suspend fun reversePaymentTransaction(
    entryId: Long,
    reason: String,
    advanceStrategy: AdvanceReversalStrategy = AdvanceReversalStrategy.BLOCK_IF_CONSUMED,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val cleanReason = reason.trim()
    require(cleanReason.isNotBlank()) { "Payment reversal reason is mandatory" }

    val entry = subledgerDao.getByIdSync(entryId)
      ?: throw IllegalArgumentException("Subledger payment entry #$entryId not found")
    val scope = if (entry.partyType == PartyType.CUSTOMER) {
      FinancialOperationScope.REVERSE_CUSTOMER_PAYMENT
    } else {
      FinancialOperationScope.REVERSE_SUPPLIER_PAYMENT
    }
    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "REVPAY|$entryId|${entry.partyType.name}|$cleanReason|${advanceStrategy.name}"
    )
    when (val check = FinancialIdempotencyService.checkExisting(
      dao = operationDao,
      scope = scope,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash
    )) {
      is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
      IdempotencyCheckResult.ProceedNew -> Unit
    }

    if (entry.isReversed) {
      throw IllegalStateException("Payment entry #$entryId is already reversed")
    }
    require(entry.entryType == SubledgerEntryType.PAYMENT) {
      "Only PAYMENT entries can be reversed through payment reversal (entry #${entry.id} is ${entry.entryType.displayName})"
    }

    val activeAllocations = allocationDao.getActiveForPaymentSync(entryId)
    val consumedAdvances = activeAllocations.filter { it.isFromAdvanceConsumption }
    if (consumedAdvances.isNotEmpty() && advanceStrategy == AdvanceReversalStrategy.BLOCK_IF_CONSUMED) {
      val consumedTotal = consumedAdvances.sumOf { it.allocatedAmountPaise }
      throw IllegalStateException(
        "Payment #$entryId created an advance of ${SubledgerCalculationEngine.formatPaise(consumedTotal)} already applied to other dues. " +
          "Reverse using 'Unapply Used Advance & Reverse' to reopen those invoices."
      )
    }

    val now = System.currentTimeMillis()
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("subledger_entries" to entryId.toString())
    val invoiceReductions = mutableMapOf<Long, Long>()

    for (alloc in activeAllocations) {
      allocationDao.markReversed(alloc.id, now, cleanReason)
      touchedMembers.add("payment_allocations" to alloc.id.toString())
      if (alloc.allocationType == PaymentAllocationType.INVOICE && alloc.invoiceId != null) {
        invoiceReductions[alloc.invoiceId] =
          (invoiceReductions[alloc.invoiceId] ?: 0L) + alloc.allocatedAmountPaise
      }
    }

    for ((invoiceId, reducedAmount) in invoiceReductions) {
      if (entry.partyType == PartyType.CUSTOMER) {
        val inv = salesDao.getById(invoiceId) ?: continue
        val newPaid = (inv.paidAmountPaise - reducedAmount).coerceIn(0L, inv.totalAmountPaise)
        val newStatus = when {
          newPaid >= inv.totalAmountPaise && inv.totalAmountPaise > 0L -> PaymentStatus.PAID
          newPaid > 0L -> PaymentStatus.PARTIALLY_PAID
          else -> PaymentStatus.UNPAID
        }
        salesDao.update(
          inv.copy(
            paidAmountPaise = newPaid,
            paymentStatus = newStatus,
            updatedAt = now
          )
        )
        touchedMembers.add("sales_invoices" to invoiceId.toString())
      } else {
        val inv = purchaseDao.getById(invoiceId) ?: continue
        val newPaid = (inv.paidAmountPaise - reducedAmount).coerceIn(0L, inv.totalAmountPaise)
        val newStatus = when {
          newPaid >= inv.totalAmountPaise && inv.totalAmountPaise > 0L -> PaymentStatus.PAID
          newPaid > 0L -> PaymentStatus.PARTIALLY_PAID
          else -> PaymentStatus.UNPAID
        }
        purchaseDao.update(
          inv.copy(
            paidAmountPaise = newPaid,
            paymentStatus = newStatus,
            updatedAt = now
          )
        )
        touchedMembers.add("purchase_invoices" to invoiceId.toString())
      }
    }

    subledgerDao.markReversed(entryId, now, cleanReason)

    val beforeJson = JSONObject()
      .put("paymentId", entryId)
      .put("amountPaise", entry.debitPaise + entry.creditPaise)
      .put("activeAllocationCount", activeAllocations.size)
      .put("consumedAdvanceCount", consumedAdvances.size)
      .toString()
    val afterJson = JSONObject()
      .put("paymentId", entryId)
      .put("isReversed", true)
      .put("strategy", advanceStrategy.name)
      .put("affectedInvoicesCount", invoiceReductions.size)
      .toString()

    val auditId = auditDao.insert(
      FinancialAuditLogEntity(
        operationType = AuditOperationType.PAYMENT_REVERSAL,
        entityType = "PAYMENT",
        entityId = entryId,
        relatedPartyType = entry.partyType,
        relatedPartyId = entry.partyId,
        reason = cleanReason,
        beforeJson = beforeJson,
        afterJson = afterJson,
        operationReference = "${entry.referenceType}#${entry.referenceId}",
        createdAt = now
      )
    )
    touchedMembers.add("financial_audit_logs" to auditId.toString())

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = scope,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash,
      resultEntityType = "SUBLEDGER_PAYMENT_REVERSAL",
      resultEntityId = entryId
    )
    normalizedKey?.let { key ->
      operationDao.getByScopeAndKeySync(scope, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = scope.name,
      members = touchedMembers,
      occurredAtMs = now
    )
    entryId
    }
  }
}

class SettingsRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val appSettingDao = db.appSettingDao()

  fun getSetting(key: String, defaultValue: String = ""): Flow<String> {
    return appSettingDao.get(key).map { it?.value ?: defaultValue }
  }

  suspend fun setSetting(key: String, value: String) = guardSessionMutation(mutationGate) {
    appSettingDao.set(AppSettingEntity(key = key, value = value))
  }
}

// ==========================================
// Step 2 Repositories: Inventory, Purchases, Sales & Expenses
// ==========================================

class InventoryRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val batchDao = db.productBatchDao()
  private val movementDao = db.stockMovementDao()
  private val auditDao = db.financialAuditLogDao()
  private val operationDao = db.financialOperationDao()
  private val salesItemDao = db.salesInvoiceItemDao()
  private val purchaseReturnDao = db.purchaseReturnDao()

  fun getBatchesForProduct(productId: Long): Flow<List<ProductBatch>> {
    return batchDao.getActiveBatchesForProduct(productId).map { list ->
      list.map { it.toDomain() }
    }
  }

  val allStockedBatches: Flow<List<ProductBatch>> = batchDao.getAllStockedBatches().map { list ->
    list.map { it.toDomain() }
  }

  val allActiveBatches: Flow<List<ProductBatch>> = batchDao.getAllActiveBatches().map { list ->
    list.map { it.toDomain() }
  }

  val allBatchesIncludingInactive: Flow<List<ProductBatch>> = batchDao.getAllBatchesIncludingInactive().map { list ->
    list.map { it.toDomain() }
  }

  fun getMovementsForProduct(productId: Long): Flow<List<StockMovement>> {
    return movementDao.getMovementsForProduct(productId).map { list ->
      list.map { it.toDomain() }
    }
  }

  val recentMovements: Flow<List<StockMovement>> = movementDao.getRecentMovements().map { list ->
    list.map { it.toDomain() }
  }

  private suspend fun computeVerifiableManualRemovalPool(batch: ProductBatchEntity): Pair<Int, Long> {
    val logs = auditDao.getForEntityChronologicalSync("PRODUCT_BATCH", batch.id)
    var restorablePieces = 0
    var restorableCostPaise = 0L
    var foundAdjustmentLogs = false

    for (log in logs) {
      val after = runCatching { JSONObject(log.afterJson) }.getOrNull() ?: continue
      if (after.optString("action") != "MANUAL_STOCK_ADJUSTMENT") continue
      foundAdjustmentLogs = true
      val qtyDelta = after.optInt("quantityDeltaPieces", 0)
      val costDelta = after.optLong("costDeltaPaise", 0L)
      if (qtyDelta < 0) {
        restorablePieces += -qtyDelta
        restorableCostPaise += -costDelta
      } else if (qtyDelta > 0) {
        restorablePieces = (restorablePieces - qtyDelta).coerceAtLeast(0)
        restorableCostPaise = (restorableCostPaise - costDelta).coerceAtLeast(0L)
      }
    }

    if (!foundAdjustmentLogs &&
      salesItemDao.countForBatchSync(batch.id) == 0 &&
      purchaseReturnDao.countItemsForBatchSync(batch.id) == 0
    ) {
      val manualMovements = movementDao.getManualAdjustmentsForBatchSync(batch.id)
      val manualDelta = manualMovements.sumOf { it.quantityPieces }
      val expectedDelta = batch.currentQuantityPieces - batch.initialQuantityPieces
      if (manualDelta < 0 && manualDelta == expectedDelta) {
        val exactRemovedPieces = -manualDelta
        val exactRemovedCost = (batch.initialTotalPurchaseCostPaise - batch.remainingTotalCostPaise).coerceAtLeast(0L)
        return exactRemovedPieces to exactRemovedCost
      }
    }

    return restorablePieces to restorableCostPaise
  }

  suspend fun getRestorableManualRemovalPiecesSync(batchId: Long): Int {
    val batch = batchDao.getById(batchId) ?: return 0
    if (!batch.isActive) return 0
    return computeVerifiableManualRemovalPool(batch).first
  }

  suspend fun adjustStock(
    batchId: Long,
    adjustmentPieces: Int,
    reason: String,
    movementType: StockMovementType = StockMovementType.STOCK_ADJUSTMENT,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
    require(adjustmentPieces != 0) { "Adjustment quantity must be non-zero" }
    val cleanReason = reason.trim()
    require(cleanReason.isNotBlank()) { "Adjustment reason cannot be empty" }

    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "ADJ|$batchId|$adjustmentPieces|$cleanReason|${movementType.name}"
    )
    when (val check = FinancialIdempotencyService.checkExisting(
      dao = operationDao,
      scope = FinancialOperationScope.ADJUST_STOCK,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash
    )) {
      is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
      IdempotencyCheckResult.ProceedNew -> Unit
    }

    val batch = batchDao.getById(batchId) ?: throw IllegalArgumentException("Batch $batchId not found")
    if (!batch.isActive) {
      throw IllegalStateException("Batch ${batch.batchNumber} is inactive and cannot be adjusted")
    }

    val now = System.currentTimeMillis()
    val unitMovementCost: Long
    val costDeltaPaise: Long
    val newRemainingCostPaise: Long

    if (adjustmentPieces > 0) {
      val (restorablePieces, restorableCostPaise) = computeVerifiableManualRemovalPool(batch)
      if (restorablePieces <= 0 || adjustmentPieces > restorablePieces) {
        throw UnresolvedStockAdjustmentPolicyException(
          "Cannot add +$adjustmentPieces pcs to batch '${batch.batchNumber}': only $restorablePieces pcs of manually removed stock with verifiable cost are restorable. " +
            "Adding unbacked surplus stock requires an explicit accounting policy (Purchase Invoice, Free Stock ₹0, or Inventory Gain valuation)."
        )
      }
      val restoredCost = CostAllocationEngine.computeBatchDispatchCost(
        dispatchPieces = adjustmentPieces,
        batchRemainingPieces = restorablePieces,
        batchRemainingTotalCostPaise = restorableCostPaise
      )
      val updated = batchDao.addStockIfActive(batchId, adjustmentPieces)
      if (updated != 1) {
        throw IllegalStateException("Failed to add stock to batch ${batch.batchNumber}")
      }
      val refreshed = batchDao.getById(batchId)
        ?: throw IllegalStateException("Batch $batchId missing after update")
      newRemainingCostPaise = (refreshed.remainingTotalCostPaise + restoredCost).coerceAtLeast(0L)
      batchDao.update(refreshed.copy(remainingTotalCostPaise = newRemainingCostPaise))
      costDeltaPaise = restoredCost
      unitMovementCost = if (adjustmentPieces > 0) restoredCost / adjustmentPieces.toLong() else batch.purchaseCostPerPiecePaise
    } else {
      val deductPieces = kotlin.math.abs(adjustmentPieces)
      val updated = batchDao.deductStockIfAvailable(batchId, deductPieces)
      if (updated != 1) {
        throw IllegalStateException(
          "Cannot reduce stock below zero (current: ${batch.currentQuantityPieces}, deduct: $deductPieces)"
        )
      }
      val costDeducted = CostAllocationEngine.computeBatchDispatchCost(
        dispatchPieces = deductPieces,
        batchRemainingPieces = batch.currentQuantityPieces,
        batchRemainingTotalCostPaise = batch.remainingTotalCostPaise
      )
      val refreshed = batchDao.getById(batchId)
        ?: throw IllegalStateException("Batch $batchId missing after deduction")
      newRemainingCostPaise = (refreshed.remainingTotalCostPaise - costDeducted).coerceAtLeast(0L)
      batchDao.update(refreshed.copy(remainingTotalCostPaise = newRemainingCostPaise))
      costDeltaPaise = -costDeducted
      unitMovementCost = if (deductPieces > 0) costDeducted / deductPieces.toLong() else batch.purchaseCostPerPiecePaise
    }

    val movementId = movementDao.insert(
      StockMovementEntity(
        productId = batch.productId,
        batchId = batchId,
        movementType = movementType,
        quantityPieces = adjustmentPieces,
        unitCostPaise = unitMovementCost,
        referenceType = "MANUAL_ADJUSTMENT",
        referenceId = batchId,
        movementDate = now,
        notes = cleanReason
      )
    )

    val auditId = auditDao.insert(
      FinancialAuditLogEntity(
        operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
        entityType = "PRODUCT_BATCH",
        entityId = batchId,
        reason = cleanReason,
        beforeJson = JSONObject()
          .put("quantityPieces", batch.currentQuantityPieces)
          .put("remainingTotalCostPaise", batch.remainingTotalCostPaise)
          .toString(),
        afterJson = JSONObject()
          .put("action", "MANUAL_STOCK_ADJUSTMENT")
          .put("movementId", movementId)
          .put("movementType", movementType.name)
          .put("quantityDeltaPieces", adjustmentPieces)
          .put("costDeltaPaise", costDeltaPaise)
          .put("quantityPieces", batch.currentQuantityPieces + adjustmentPieces)
          .put("remainingTotalCostPaise", newRemainingCostPaise)
          .toString(),
        operationReference = batch.batchNumber,
        createdAt = now
      )
    )

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.ADJUST_STOCK,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash,
      resultEntityType = "STOCK_MOVEMENT",
      resultEntityId = movementId
    )

    val touchedMembers = mutableListOf(
      "product_batches" to batchId.toString(),
      "stock_movements" to movementId.toString(),
      "financial_audit_logs" to auditId.toString()
    )
    normalizedKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.ADJUST_STOCK, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "ADJUST_STOCK",
      members = touchedMembers,
      occurredAtMs = now
    )

    movementId
    }
  }
}

class PurchaseRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null,
  private val journalRecorder: com.example.data.sync.FinancialOperationJournalRecorder? = null
) {
  private val purchaseDao = db.purchaseInvoiceDao()
  private val itemDao = db.purchaseInvoiceItemDao()
  private val batchDao = db.productBatchDao()
  private val movementDao = db.stockMovementDao()
  private val subledgerDao = db.subledgerDao()
  private val allocationDao = db.paymentAllocationDao()
  private val auditDao = db.financialAuditLogDao()

  private val appSettingDao = db.appSettingDao()
  private val unitDao = db.productUnitDao()
  private val baselineDao = db.financialInvoiceBaselineDao()
  private val operationDao = db.financialOperationDao()

  val allPurchases: Flow<List<PurchaseInvoice>> = purchaseDao.getAll().map { list ->
    list.map { it.toDomain() }
  }

  val allPurchaseItems: Flow<List<PurchaseInvoiceItem>> = itemDao.observeAllItems().map { list ->
    list.map { it.toDomain() }
  }

  fun getPurchasesForSupplier(supplierId: Long): Flow<List<PurchaseInvoice>> {
    return purchaseDao.getForSupplier(supplierId).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun getItemsForPurchase(invoiceId: Long): Flow<List<PurchaseInvoiceItem>> {
    return itemDao.getItemsForInvoice(invoiceId).map { list ->
      list.map { it.toDomain() }
    }
  }

  suspend fun generateNextInvoiceNumber(nowMillis: Long = System.currentTimeMillis()): String {
    val dateTag = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(nowMillis))
    val storedSeq = appSettingDao.getSync("seq_purchase_invoice")?.value?.toIntOrNull()
    var seq = (storedSeq ?: purchaseDao.countInvoices()) + 1
    var candidate = "PUR-$dateTag-${seq.toString().padStart(4, '0')}"
    while (purchaseDao.existsByInvoiceNumber(candidate) > 0) {
      seq++
      candidate = "PUR-$dateTag-${seq.toString().padStart(4, '0')}"
    }
    return candidate
  }

  suspend fun createPurchaseInvoice(
    supplierId: Long,
    invoiceNumber: String,
    invoiceDate: Long,
    dueDate: Long,
    items: List<PurchaseInvoiceItem>,
    paidAmountPaise: Long,
    paymentMethod: PaymentMethod?,
    notes: String,
    applyAvailableAdvance: Boolean = true,
    allowCreditLimitOverride: Boolean = false,
    discountType: DiscountType = DiscountType.NONE,
    discountValueRaw: Long = 0L,
    additionalChargesPaise: Long = 0L,
    capitalizedAcquisitionChargesPaise: Long? = null,
    nonInventoryChargesPaise: Long = 0L,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    var journalMembersToWrite: List<Pair<String, String>> = emptyList()
    val resultInvoiceId = db.withTransaction {
    val cleanInvoiceNumber = invoiceNumber.trim()
    require(cleanInvoiceNumber.isNotBlank()) { "Purchase invoice number cannot be blank" }
    require(items.isNotEmpty()) { "Purchase invoice must have at least one product line" }
    require(paidAmountPaise >= 0) { "Paid amount cannot be negative" }
    require(additionalChargesPaise >= 0L) { "Additional charges cannot be negative" }
    require(nonInventoryChargesPaise >= 0L) { "Non-inventory charges cannot be negative" }
    items.forEach { item ->
      require(item.quantityPieces > 0) { "Purchase item quantity must be positive" }
      require(item.unitQuantity > 0) { "Purchase item unit quantity must be positive" }
      require(item.costPerPiecePaise >= 0) { "Purchase item cost cannot be negative" }
      require(item.unitRatePaise >= 0) { "Purchase item unit rate cannot be negative" }
      require(item.itemDiscountPaise >= 0) { "Purchase item discount cannot be negative" }
      require(item.lineTotalPaise >= 0) { "Purchase item total cannot be negative" }
      require(item.batchNumber.isNotBlank()) { "Batch number cannot be blank" }
      val expectedGross = try {
        Math.multiplyExact(item.unitQuantity.toLong(), item.unitRatePaise)
      } catch (_: ArithmeticException) {
        throw IllegalArgumentException("Purchase line total exceeds 64-bit integer range")
      }
      require(item.itemDiscountPaise <= expectedGross) {
        "Item discount cannot exceed gross purchase line amount"
      }
      if (item.unitType != UnitType.PIECE || item.pricingSourceKind != null || item.itemDiscountPaise > 0L) {
        val expectedNet = expectedGross - item.itemDiscountPaise
        require(item.lineTotalPaise == expectedNet) {
          "Purchase line total mismatch (${item.lineTotalPaise} != $expectedNet)"
        }
      }
    }

    val effectiveCapCharges = capitalizedAcquisitionChargesPaise ?: additionalChargesPaise
    val effectiveNonInvCharges = nonInventoryChargesPaise
    require(effectiveCapCharges >= 0L) { "Capitalized acquisition charges cannot be negative" }
    val totalAdditionalCharges = try {
      Math.addExact(effectiveCapCharges, effectiveNonInvCharges)
    } catch (_: ArithmeticException) {
      throw IllegalArgumentException("Total additional charges exceed 64-bit integer range")
    }

    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val canonicalPayload = buildString {
      append("PUR|").append(supplierId).append('|').append(cleanInvoiceNumber)
      append('|').append(invoiceDate).append('|').append(dueDate)
      append('|').append(paidAmountPaise).append('|').append(paymentMethod?.name ?: "")
      append('|').append(discountType.name).append('|').append(discountValueRaw)
      append('|').append(effectiveCapCharges).append('|').append(effectiveNonInvCharges)
      items.forEach { item ->
        append(";").append(item.productId).append(':').append(item.batchNumber)
        append(':').append(item.quantityPieces).append(':').append(item.lineTotalPaise)
        append(':').append(item.unitType.name).append(':').append(item.unitQuantity)
        append(':').append(item.unitRatePaise).append(':').append(item.itemDiscountPaise)
      }
    }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(canonicalPayload)
    when (val check = FinancialIdempotencyService.checkExisting(
      dao = operationDao,
      scope = FinancialOperationScope.CREATE_PURCHASE_INVOICE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash
    )) {
      is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
      IdempotencyCheckResult.ProceedNew -> Unit
    }

    if (purchaseDao.existsByInvoiceNumber(cleanInvoiceNumber) > 0) {
      throw IllegalStateException("Purchase invoice number '$cleanInvoiceNumber' already exists. Please use a unique invoice number.")
    }

    val supplier = db.supplierDao().getSupplierSync(supplierId)
      ?: throw IllegalArgumentException("Supplier #$supplierId not found")
    val effectiveDueDate = if (dueDate > 0L) dueDate else PaymentAllocationEngine.calculateDueDate(invoiceDate, supplier.creditTermsDays)

    val subtotalPaise = items.fold(0L) { acc, item ->
      try {
        Math.addExact(acc, item.lineTotalPaise)
      } catch (_: ArithmeticException) {
        throw IllegalArgumentException("Purchase invoice subtotal exceeds 64-bit integer range")
      }
    }
    val totals = SubledgerCalculationEngine.computeInvoiceTotals(
      subtotalPaise = subtotalPaise,
      discountType = discountType,
      discountValueRaw = discountValueRaw,
      additionalChargesPaise = totalAdditionalCharges
    )
    val totalAmountPaise = totals.totalAmountPaise

    // Actual Landed Cost allocation + Mixed Charges + Zero-Value Freight Option B (Non-Inventory Expense)
    val allocationResult = CostAllocationEngine.allocatePurchaseLandedCost(
      lines = items.map { item ->
        PurchaseLineAllocationInput(
          grossLineTotalPaise = Math.addExact(item.lineTotalPaise, item.itemDiscountPaise),
          itemDiscountPaise = item.itemDiscountPaise,
          quantityPieces = item.quantityPieces
        )
      },
      invoiceDiscountPaise = totals.discountAmountPaise,
      capitalizedAcquisitionChargesPaise = effectiveCapCharges,
      nonInventoryChargesPaise = effectiveNonInvCharges
    )

    // Enforce supplier credit limit against current subledger payable + net unpaid credit exposure
    val existingEntries = subledgerDao.getEntriesForPartySync(PartyType.SUPPLIER, supplierId).map { it.toDomain() }
    val currentBalance = SubledgerCalculationEngine.calculateSupplierBalance(existingEntries)
    val netExposure = (totalAmountPaise - paidAmountPaise).coerceAtLeast(0L)
    val assessment = PaymentAllocationEngine.assessCreditLimit(
      currentBalancePaise = currentBalance,
      newCreditExposurePaise = netExposure,
      creditLimitPaise = supplier.creditLimitPaise
    )
    if (assessment.isExceeded && !allowCreditLimitOverride) {
      throw CreditLimitExceededException(
        assessment = assessment,
        message = "Supplier credit limit (${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)}) exceeded by ${SubledgerCalculationEngine.formatPaise(assessment.exceededByPaise)}."
      )
    }

    val availableAdvance = if (applyAvailableAdvance) {
      allocationDao.getAvailableAdvancePaiseSync(PartyType.SUPPLIER, supplierId)
    } else 0L
    val advanceAppliedToInvoice = kotlin.math.min(availableAdvance, totalAmountPaise)
    val remainingAfterAdvance = totalAmountPaise - advanceAppliedToInvoice
    val cashAllocatedToInvoice = kotlin.math.min(paidAmountPaise, remainingAfterAdvance)
    val excessCashAdvance = paidAmountPaise - cashAllocatedToInvoice
    val headerPaidAmountPaise = advanceAppliedToInvoice + cashAllocatedToInvoice

    val paymentStatus = when {
      headerPaidAmountPaise >= totalAmountPaise -> PaymentStatus.PAID
      headerPaidAmountPaise > 0 -> PaymentStatus.PARTIALLY_PAID
      else -> PaymentStatus.UNPAID
    }

    val now = System.currentTimeMillis()
    val invoiceEntity = PurchaseInvoiceEntity(
      invoiceNumber = cleanInvoiceNumber,
      supplierId = supplierId,
      invoiceDate = invoiceDate,
      dueDate = effectiveDueDate,
      totalAmountPaise = totalAmountPaise,
      paidAmountPaise = headerPaidAmountPaise,
      paymentStatus = paymentStatus,
      paymentMethod = paymentMethod,
      notes = notes,
      isConfirmed = true,
      subtotalPaise = totals.subtotalPaise,
      discountType = discountType,
      discountValueRaw = discountValueRaw,
      discountAmountPaise = totals.discountAmountPaise,
      additionalChargesPaise = totals.additionalChargesPaise,
      updatedAt = now,
      partyNameSnapshot = supplier.name,
      partyPhoneSnapshot = supplier.phoneNumber,
      partyAddressSnapshot = supplier.address,
      capitalizedAcquisitionChargesPaise = allocationResult.capitalizedChargesAllocatedPaise,
      nonInventoryChargesPaise = allocationResult.nonInventoryChargesTotalPaise,
      chargeClassificationProvenance = allocationResult.chargeProvenance,
      originalTotalAmountPaise = totalAmountPaise,
      originalInvoiceDate = invoiceDate,
      idempotencyKey = normalizedKey
    )
    val invoiceId = purchaseDao.insert(invoiceEntity)
    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("purchase_invoices" to invoiceId.toString())

    if (assessment.isExceeded && allowCreditLimitOverride) {
      val ovAuditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "PURCHASE_INVOICE",
          entityId = invoiceId,
          relatedPartyType = PartyType.SUPPLIER,
          relatedPartyId = supplierId,
          reason = "Confirmed supplier credit limit override (${SubledgerCalculationEngine.formatPaise(assessment.projectedBalancePaise)} > ${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)})",
          beforeJson = JSONObject()
            .put("currentBalancePaise", assessment.currentBalancePaise)
            .put("creditLimitPaise", assessment.creditLimitPaise)
            .toString(),
          afterJson = JSONObject()
            .put("projectedBalancePaise", assessment.projectedBalancePaise)
            .put("exceededByPaise", assessment.exceededByPaise)
            .put("newExposurePaise", assessment.newCreditExposurePaise)
            .toString(),
          operationReference = cleanInvoiceNumber,
          createdAt = now
        )
      )
      touchedMembers.add("financial_audit_logs" to ovAuditId.toString())
    }

    if (allocationResult.isZeroValueFreightReclassified) {
      val frAuditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "PURCHASE_INVOICE",
          entityId = invoiceId,
          relatedPartyType = PartyType.SUPPLIER,
          relatedPartyId = supplierId,
          reason = "Zero-value merchandise freight (${SubledgerCalculationEngine.formatPaise(effectiveCapCharges)}) reclassified to non-inventory expense (Option B)",
          beforeJson = JSONObject().put("capitalizedRequestedPaise", effectiveCapCharges).toString(),
          afterJson = JSONObject().put("nonInventoryChargesPaise", allocationResult.nonInventoryChargesTotalPaise).toString(),
          operationReference = cleanInvoiceNumber,
          createdAt = now
        )
      )
      touchedMembers.add("financial_audit_logs" to frAuditId.toString())
    }

    val parsedTrailingSeq = cleanInvoiceNumber.substringAfterLast("-").toIntOrNull()
    val currentSeq = appSettingDao.getSync("seq_purchase_invoice")?.value?.toIntOrNull() ?: 0
    val nextSeqValue = maxOf(currentSeq + 1, parsedTrailingSeq ?: 0)
    appSettingDao.set(AppSettingEntity("seq_purchase_invoice", nextSeqValue.toString()))

    // 2. Insert Invoice Items (with landed cost & pack-size snapshots) and create inventory Batches + Movements
    val purchaseBaselineLines = JSONArray()
    items.forEachIndexed { idx, item ->
      val lineOut = allocationResult.lines[idx]
      val prodName = item.productNameSnapshot.ifBlank {
        db.productDao().getProductSync(item.productId)?.name ?: "Product #${item.productId}"
      }
      val unitSnapshot = unitDao.getForProductSync(item.productId)
      val snapPiecesPerBox: Int?
      val snapBoxesPerCarton: Int?
      val snapProvenance: PackSizeProvenance
      when (item.unitType) {
        UnitType.PIECE -> {
          snapPiecesPerBox = null
          snapBoxesPerCarton = null
          snapProvenance = PackSizeProvenance.NOT_APPLICABLE_PIECE
        }
        UnitType.BOX -> {
          val ppb = item.piecesPerBoxSnapshot ?: unitSnapshot?.piecesPerBox
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = null
          snapProvenance = if (ppb != null && ppb > 0) PackSizeProvenance.EXACT_V6 else PackSizeProvenance.UNAVAILABLE_LEGACY
        }
        UnitType.CARTON -> {
          val ppb = item.piecesPerBoxSnapshot ?: unitSnapshot?.piecesPerBox
          val bpc = item.boxesPerCartonSnapshot ?: unitSnapshot?.boxesPerCarton
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = bpc
          snapProvenance = if (ppb != null && ppb > 0 && bpc != null && bpc > 0) {
            PackSizeProvenance.EXACT_V6
          } else {
            PackSizeProvenance.UNAVAILABLE_LEGACY
          }
        }
      }

      itemDao.insertAll(
        listOf(
          PurchaseInvoiceItemEntity(
            purchaseInvoiceId = invoiceId,
            productId = item.productId,
            batchNumber = item.batchNumber,
            expiryDate = item.expiryDate,
            quantityPieces = item.quantityPieces,
            costPerPiecePaise = lineOut.roundedDisplayCostPerPiecePaise,
            lineTotalPaise = item.lineTotalPaise,
            productNameSnapshot = prodName,
            unitType = item.unitType,
            unitQuantity = item.unitQuantity,
            unitRatePaise = item.unitRatePaise,
            itemDiscountPaise = item.itemDiscountPaise,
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

      purchaseBaselineLines.put(
        JSONObject()
          .put("productId", item.productId)
          .put("productName", prodName)
          .put("batchNumber", item.batchNumber)
          .put("unitType", item.unitType.name)
          .put("unitQuantity", item.unitQuantity)
          .put("quantityPieces", item.quantityPieces)
          .put("unitRatePaise", item.unitRatePaise)
          .put("itemDiscountPaise", item.itemDiscountPaise)
          .put("lineTotalPaise", item.lineTotalPaise)
          .put("allocatedInvoiceDiscountPaise", lineOut.allocatedInvoiceDiscountPaise)
          .put("allocatedAcquisitionChargePaise", lineOut.allocatedAcquisitionChargePaise)
          .put("effectiveLandedTotalCostPaise", lineOut.effectiveLandedTotalCostPaise)
          .put("nonInventoryExpenseReclassifiedPaise", lineOut.nonInventoryExpenseReclassifiedPaise)
          .put("piecesPerBoxSnapshot", snapPiecesPerBox ?: JSONObject.NULL)
          .put("boxesPerCartonSnapshot", snapBoxesPerCarton ?: JSONObject.NULL)
          .put("pricingSourceKind", item.pricingSourceKind?.name ?: JSONObject.NULL)
      )

      val batchId = batchDao.insert(
        ProductBatchEntity(
          productId = item.productId,
          batchNumber = item.batchNumber,
          purchaseInvoiceId = invoiceId,
          purchaseDate = invoiceDate,
          expiryDate = item.expiryDate,
          initialQuantityPieces = item.quantityPieces,
          currentQuantityPieces = item.quantityPieces,
          purchaseCostPerPiecePaise = lineOut.roundedDisplayCostPerPiecePaise,
          initialTotalPurchaseCostPaise = lineOut.effectiveLandedTotalCostPaise,
          remainingTotalCostPaise = lineOut.effectiveLandedTotalCostPaise,
          costProvenance = CostProvenance.EXACT_V6
        )
      )
      touchedMembers.add("product_batches" to batchId.toString())

      val movId = movementDao.insert(
        StockMovementEntity(
          productId = item.productId,
          batchId = batchId,
          movementType = StockMovementType.PURCHASE_RECEIPT,
          quantityPieces = item.quantityPieces,
          unitCostPaise = lineOut.roundedDisplayCostPerPiecePaise,
          referenceType = "PURCHASE_INVOICE",
          referenceId = invoiceId,
          movementDate = invoiceDate,
          notes = "Received via Invoice #$cleanInvoiceNumber"
        )
      )
      touchedMembers.add("stock_movements" to movId.toString())
    }
    itemDao.getItemsForInvoiceSync(invoiceId).forEach { insertedItem ->
      touchedMembers.add("purchase_invoice_items" to insertedItem.id.toString())
    }

    // Immutable Day-0 Financial Baseline
    val baseId = baselineDao.insert(
      FinancialInvoiceBaselineEntity(
        invoiceType = "PURCHASE",
        invoiceId = invoiceId,
        invoiceNumberSnapshot = cleanInvoiceNumber,
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        partyNameSnapshot = supplier.name,
        originalInvoiceDate = invoiceDate,
        originalSubtotalPaise = totals.subtotalPaise,
        originalDiscountAmountPaise = totals.discountAmountPaise,
        originalAdditionalChargesPaise = totals.additionalChargesPaise,
        originalCapitalizedChargesPaise = allocationResult.capitalizedChargesAllocatedPaise,
        originalNonInventoryChargesPaise = allocationResult.nonInventoryChargesTotalPaise,
        originalTotalAmountPaise = totalAmountPaise,
        originalCogsOrLandedCostPaise = allocationResult.totalEffectiveLandedCostPaise,
        provenance = "EXACT_V6",
        lineSummaryJson = purchaseBaselineLines.toString(),
        createdAt = now
      )
    )
    if (baseId > 0L) touchedMembers.add("financial_invoice_baselines" to baseId.toString())

    // 3. Subledger Accounts Payable Credit
    val invSubId = subledgerDao.insert(
      SubledgerEntryEntity(
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        entryType = SubledgerEntryType.INVOICE,
        referenceType = "PURCHASE_INVOICE",
        referenceId = invoiceId,
        debitPaise = 0L,
        creditPaise = totalAmountPaise,
        entryDate = invoiceDate,
        notes = "Purchase Invoice #$cleanInvoiceNumber"
      )
    )
    touchedMembers.add("subledger_entries" to invSubId.toString())

    // 4. Consume existing available supplier ADVANCE allocations FIFO
    if (advanceAppliedToInvoice > 0L) {
      var remainingNeed = advanceAppliedToInvoice
      val activeAdvances = allocationDao.getActiveAllocationsByTypeForPartySync(
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        allocationType = PaymentAllocationType.ADVANCE
      )
      for (adv in activeAdvances) {
        if (remainingNeed <= 0L) break
        val take = kotlin.math.min(remainingNeed, adv.allocatedAmountPaise)
        allocationDao.markReversed(adv.id)
        touchedMembers.add("payment_allocations" to adv.id.toString())
        val appAllocId = allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = adv.paymentId,
            partyType = PartyType.SUPPLIER,
            partyId = supplierId,
            allocationType = PaymentAllocationType.INVOICE,
            invoiceId = invoiceId,
            allocatedAmountPaise = take,
            allocatedAt = invoiceDate,
            notes = "Advance applied to Purchase #$cleanInvoiceNumber",
            isFromAdvanceConsumption = true
          )
        )
        touchedMembers.add("payment_allocations" to appAllocId.toString())
        val leftover = adv.allocatedAmountPaise - take
        if (leftover > 0L) {
          val leftAllocId = allocationDao.insert(
            PaymentAllocationEntity(
              paymentId = adv.paymentId,
              partyType = PartyType.SUPPLIER,
              partyId = supplierId,
              allocationType = PaymentAllocationType.ADVANCE,
              invoiceId = null,
              allocatedAmountPaise = leftover,
              allocatedAt = invoiceDate,
              notes = "Remaining advance after Purchase #$cleanInvoiceNumber",
              isFromAdvanceConsumption = false
            )
          )
          touchedMembers.add("payment_allocations" to leftAllocId.toString())
        }
        remainingNeed -= take
      }
    }

    // 5. Subledger Accounts Payable Debit for cash paid at purchase time
    if (paidAmountPaise > 0) {
      val paymentSubledgerId = subledgerDao.insert(
        SubledgerEntryEntity(
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          entryType = SubledgerEntryType.PAYMENT,
          referenceType = "PURCHASE_PAYMENT",
          referenceId = invoiceId,
          debitPaise = paidAmountPaise,
          creditPaise = 0L,
          entryDate = invoiceDate,
          notes = "Payment for Purchase #$cleanInvoiceNumber (${paymentMethod?.displayName ?: "Direct"})"
        )
      )
      touchedMembers.add("subledger_entries" to paymentSubledgerId.toString())

      if (cashAllocatedToInvoice > 0L) {
        val cashAllocId = allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = paymentSubledgerId,
            partyType = PartyType.SUPPLIER,
            partyId = supplierId,
            allocationType = PaymentAllocationType.INVOICE,
            invoiceId = invoiceId,
            allocatedAmountPaise = cashAllocatedToInvoice,
            allocatedAt = invoiceDate,
            notes = "Direct payment on Purchase #$cleanInvoiceNumber"
          )
        )
        touchedMembers.add("payment_allocations" to cashAllocId.toString())
      }

      if (excessCashAdvance > 0L) {
        val advCashAllocId = allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = paymentSubledgerId,
            partyType = PartyType.SUPPLIER,
            partyId = supplierId,
            allocationType = PaymentAllocationType.ADVANCE,
            invoiceId = null,
            allocatedAmountPaise = excessCashAdvance,
            allocatedAt = invoiceDate,
            notes = "Overpayment advance from Purchase #$cleanInvoiceNumber"
          )
        )
        touchedMembers.add("payment_allocations" to advCashAllocId.toString())
      }
    }

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.CREATE_PURCHASE_INVOICE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash,
      resultEntityType = "PURCHASE_INVOICE",
      resultEntityId = invoiceId
    )
    normalizedKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.CREATE_PURCHASE_INVOICE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "CREATE_PURCHASE_INVOICE",
      members = touchedMembers,
      occurredAtMs = now
    )
    journalMembersToWrite = touchedMembers
    invoiceId
    }
    if (journalMembersToWrite.isNotEmpty()) {
      runCatching {
        journalRecorder?.recordFinancialOperation(
          operationScope = "CREATE_PURCHASE_INVOICE",
          members = journalMembersToWrite
        )
      }
    }
    resultInvoiceId
  }

  private suspend fun buildSupplierOpeningTargets(supplierId: Long): List<OpeningBalanceAllocationTarget> {
    val openingEntries = subledgerDao.getActiveEntriesByTypeForPartySync(
      partyType = PartyType.SUPPLIER,
      partyId = supplierId,
      entryType = SubledgerEntryType.OPENING_BALANCE
    ).filter { it.creditPaise > 0L }
    var alreadyAllocated = allocationDao.getTotalAllocatedOpeningBalancePaiseSync(PartyType.SUPPLIER, supplierId)
    return openingEntries.map { entry ->
      val consumedForEntry = kotlin.math.min(alreadyAllocated, entry.creditPaise)
      alreadyAllocated -= consumedForEntry
      OpeningBalanceAllocationTarget(
        subledgerEntryId = entry.id,
        originalAmountPaise = entry.creditPaise,
        alreadyAllocatedPaise = consumedForEntry,
        entryDate = entry.entryDate
      )
    }
  }

  suspend fun recordSupplierPayment(
    supplierId: Long,
    amountPaise: Long,
    paymentDate: Long,
    paymentMethod: PaymentMethod,
    notes: String,
    operationRef: String = "",
    useManualAllocation: Boolean = false,
    manualInvoiceAllocations: Map<Long, Long> = emptyMap(),
    manualOpeningBalancePaise: Long = 0L,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    var journalMembersToWrite: List<Pair<String, String>> = emptyList()
    val resultId = db.withTransaction {
    require(amountPaise > 0) { "Payment amount must be greater than zero" }

    val cleanRef = operationRef.trim()
    val normalizedIdemKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "SPAY|$supplierId|$amountPaise|$paymentDate|${paymentMethod.name}|$useManualAllocation|$manualOpeningBalancePaise|${manualInvoiceAllocations.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }}"
    )

    if (normalizedIdemKey != null) {
      when (val check = FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.RECORD_SUPPLIER_PAYMENT,
        idempotencyKey = normalizedIdemKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
        IdempotencyCheckResult.ProceedNew -> Unit
      }
    } else if (cleanRef.isNotBlank()) {
      val existingPayment = subledgerDao.getPaymentByOperationRefSync(
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        operationRef = cleanRef
      )
      if (existingPayment != null) {
        return@withTransaction existingPayment.id
      }
    }

    val openingTargets = buildSupplierOpeningTargets(supplierId)
    val unpaidInvoices = purchaseDao.getUnpaidForSupplier(supplierId)
    val invoiceTargets = unpaidInvoices.map { inv ->
      InvoiceAllocationTarget(
        invoiceId = inv.id,
        totalAmountPaise = inv.totalAmountPaise,
        alreadyPaidPaise = inv.paidAmountPaise,
        invoiceDate = inv.invoiceDate
      )
    }

    // Validate allocation inputs before inserting subledger entry
    val previewAllocationResult = if (useManualAllocation) {
      PaymentAllocationEngine.allocateManualAcrossDuesAndAdvance(
        paymentId = 0L,
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        totalPaymentPaise = amountPaise,
        openingBalances = openingTargets,
        invoices = invoiceTargets,
        requestedOpeningBalancePaise = manualOpeningBalancePaise,
        requestedInvoiceAllocations = manualInvoiceAllocations,
        allocatedAt = paymentDate,
        advanceNote = "Supplier advance payment (${paymentMethod.displayName})${if (notes.isNotBlank()) " - $notes" else ""}",
        allowExcessAsAdvance = true
      )
    } else {
      PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
        paymentId = 0L,
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        totalPaymentPaise = amountPaise,
        openingBalances = openingTargets,
        invoices = invoiceTargets,
        allocatedAt = paymentDate,
        advanceNote = "Supplier advance payment (${paymentMethod.displayName})${if (notes.isNotBlank()) " - $notes" else ""}"
      )
    }

    // 1. Record in Subledger (Debit AP, reducing what we owe)
    val subledgerId = subledgerDao.insert(
      SubledgerEntryEntity(
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        entryType = SubledgerEntryType.PAYMENT,
        referenceType = "SUPPLIER_PAYMENT",
        referenceId = supplierId,
        debitPaise = amountPaise,
        creditPaise = 0L,
        entryDate = paymentDate,
        notes = "Supplier Payment (${paymentMethod.displayName}) - $notes",
        operationRef = cleanRef
      )
    )

    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("subledger_entries" to subledgerId.toString())

    // 2. Persist validated allocations linked to subledgerId
    for (alloc in previewAllocationResult.allocations) {
      val allocId = allocationDao.insert(alloc.copy(paymentId = subledgerId).toEntity())
      touchedMembers.add("payment_allocations" to allocId.toString())
    }

    for ((invId, addedPaid) in previewAllocationResult.invoiceAdditionalPaidPaise) {
      if (addedPaid <= 0L) continue
      val inv = unpaidInvoices.first { it.id == invId }
      val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
      val status = previewAllocationResult.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
      purchaseDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
      touchedMembers.add("purchase_invoices" to invId.toString())
    }

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.RECORD_SUPPLIER_PAYMENT,
      idempotencyKey = normalizedIdemKey,
      payloadHash = payloadHash,
      resultEntityType = "SUBLEDGER_PAYMENT",
      resultEntityId = subledgerId
    )
    normalizedIdemKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.RECORD_SUPPLIER_PAYMENT, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "RECORD_SUPPLIER_PAYMENT",
      members = touchedMembers,
      occurredAtMs = paymentDate
    )
    journalMembersToWrite = touchedMembers
    subledgerId
    }
    if (journalMembersToWrite.isNotEmpty()) {
      runCatching {
        journalRecorder?.recordFinancialOperation(
          operationScope = "RECORD_SUPPLIER_PAYMENT",
          members = journalMembersToWrite
        )
      }
    }
    resultId
  }

  suspend fun applyAvailableSupplierAdvance(
    supplierId: Long,
    appliedAt: Long = System.currentTimeMillis(),
    useManualAllocation: Boolean = false,
    manualInvoiceAllocations: Map<Long, Long> = emptyMap(),
    manualOpeningBalancePaise: Long = 0L,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "SUP_ADV|$supplierId|$appliedAt|$useManualAllocation|$manualOpeningBalancePaise|${manualInvoiceAllocations.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }}"
    )
    when (val check = FinancialIdempotencyService.checkExisting(
      dao = operationDao,
      scope = FinancialOperationScope.APPLY_SUPPLIER_ADVANCE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash
    )) {
      is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
      IdempotencyCheckResult.ProceedNew -> Unit
    }

    val activeAdvances = allocationDao.getActiveAllocationsByTypeForPartySync(
      partyType = PartyType.SUPPLIER,
      partyId = supplierId,
      allocationType = PaymentAllocationType.ADVANCE
    )
    if (activeAdvances.isEmpty()) {
      FinancialIdempotencyService.recordCommitted(
        dao = operationDao,
        scope = FinancialOperationScope.APPLY_SUPPLIER_ADVANCE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        resultEntityType = "SUPPLIER_ADVANCE_APPLICATION",
        resultEntityId = 0L
      )
      return@withTransaction 0L
    }

    if (useManualAllocation) {
      val totalAvailable = activeAdvances.sumOf { it.allocatedAmountPaise }
      val requestedTotal = manualOpeningBalancePaise + manualInvoiceAllocations.values.sum()
      require(requestedTotal > 0L) { "Enter at least one bill or opening balance amount to apply advance." }
      require(requestedTotal <= totalAvailable) {
        "Requested allocation (${SubledgerCalculationEngine.formatPaise(requestedTotal)}) exceeds available advance (${SubledgerCalculationEngine.formatPaise(totalAvailable)})."
      }

      val initialOpeningTargets = buildSupplierOpeningTargets(supplierId)
      val initialUnpaid = purchaseDao.getUnpaidForSupplier(supplierId)
      val initialInvoiceTargets = initialUnpaid.map { inv ->
        InvoiceAllocationTarget(inv.id, inv.totalAmountPaise, inv.paidAmountPaise, inv.invoiceDate)
      }
      PaymentAllocationEngine.allocateManualAcrossDuesAndAdvance(
        paymentId = activeAdvances.first().paymentId,
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        totalPaymentPaise = totalAvailable,
        openingBalances = initialOpeningTargets,
        invoices = initialInvoiceTargets,
        requestedOpeningBalancePaise = manualOpeningBalancePaise,
        requestedInvoiceAllocations = manualInvoiceAllocations,
        allocatedAt = appliedAt,
        allowExcessAsAdvance = true
      )

      val touchedMembers = mutableListOf<Pair<String, String>>()
      var obRemaining = manualOpeningBalancePaise
      val invRemaining = manualInvoiceAllocations.filterValues { it > 0L }.toMutableMap()
      var totalApplied = 0L

      for (adv in activeAdvances) {
        val neededNow = obRemaining + invRemaining.values.sum()
        if (neededNow <= 0L) break
        var advBudget = adv.allocatedAmountPaise
        if (advBudget <= 0L) continue

        val takeOb = kotlin.math.min(advBudget, obRemaining)
        advBudget -= takeOb
        val takeInv = mutableMapOf<Long, Long>()
        for ((invId, remAmt) in invRemaining) {
          if (advBudget <= 0L) break
          if (remAmt <= 0L) continue
          val slice = kotlin.math.min(advBudget, remAmt)
          takeInv[invId] = slice
          advBudget -= slice
        }
        val consumedNow = takeOb + takeInv.values.sum()
        if (consumedNow <= 0L) continue

        val stepOpening = buildSupplierOpeningTargets(supplierId)
        val stepInvoices = purchaseDao.getUnpaidForSupplier(supplierId)
        val stepTargets = stepInvoices.map { inv ->
          InvoiceAllocationTarget(inv.id, inv.totalAmountPaise, inv.paidAmountPaise, inv.invoiceDate)
        }
        val stepResult = PaymentAllocationEngine.allocateManualAcrossDuesAndAdvance(
          paymentId = adv.paymentId,
          partyType = PartyType.SUPPLIER,
          partyId = supplierId,
          totalPaymentPaise = adv.allocatedAmountPaise,
          openingBalances = stepOpening,
          invoices = stepTargets,
          requestedOpeningBalancePaise = takeOb,
          requestedInvoiceAllocations = takeInv,
          allocatedAt = appliedAt,
          advanceNote = "Remaining supplier advance (Payment #${adv.paymentId})",
          allowExcessAsAdvance = true
        )

        allocationDao.markReversed(adv.id, appliedAt, "Applied supplier advance manually")
        touchedMembers.add("payment_allocations" to adv.id.toString())
        for (alloc in stepResult.allocations) {
          val updatedNotes = when (alloc.allocationType) {
            PaymentAllocationType.INVOICE -> "Applied supplier advance manually (Payment #${adv.paymentId})"
            PaymentAllocationType.OPENING_BALANCE -> "Applied supplier advance manually to opening balance (Payment #${adv.paymentId})"
            PaymentAllocationType.ADVANCE -> alloc.notes
          }
          val consumedFlag = alloc.allocationType != PaymentAllocationType.ADVANCE
          val insId = allocationDao.insert(alloc.copy(notes = updatedNotes, isFromAdvanceConsumption = consumedFlag).toEntity())
          touchedMembers.add("payment_allocations" to insId.toString())
        }
        for ((invId, addedPaid) in stepResult.invoiceAdditionalPaidPaise) {
          if (addedPaid <= 0L) continue
          val inv = stepInvoices.first { it.id == invId }
          val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
          val status = stepResult.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
          purchaseDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
          touchedMembers.add("purchase_invoices" to invId.toString())
        }

        obRemaining -= takeOb
        for ((invId, taken) in takeInv) {
          val left = (invRemaining[invId] ?: 0L) - taken
          if (left <= 0L) invRemaining.remove(invId) else invRemaining[invId] = left
        }
        totalApplied += consumedNow
      }
      FinancialIdempotencyService.recordCommitted(
        dao = operationDao,
        scope = FinancialOperationScope.APPLY_SUPPLIER_ADVANCE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        resultEntityType = "SUPPLIER_ADVANCE_APPLICATION",
        resultEntityId = totalApplied
      )
      normalizedKey?.let { key ->
        operationDao.getByScopeAndKeySync(FinancialOperationScope.APPLY_SUPPLIER_ADVANCE, key)?.let { op ->
          touchedMembers.add("financial_operations" to op.id.toString())
        }
      }
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "APPLY_SUPPLIER_ADVANCE",
        members = touchedMembers,
        occurredAtMs = appliedAt
      )
      return@withTransaction totalApplied
    }

    val touchedMembers = mutableListOf<Pair<String, String>>()
    var totalApplied = 0L
    for (adv in activeAdvances) {
      val openingTargets = buildSupplierOpeningTargets(supplierId)
      val unpaidInvoices = purchaseDao.getUnpaidForSupplier(supplierId)
      val invoiceTargets = unpaidInvoices.map { inv ->
        InvoiceAllocationTarget(
          invoiceId = inv.id,
          totalAmountPaise = inv.totalAmountPaise,
          alreadyPaidPaise = inv.paidAmountPaise,
          invoiceDate = inv.invoiceDate
        )
      }
      if (openingTargets.none { it.remainingUnpaidPaise > 0L } && invoiceTargets.none { it.remainingUnpaidPaise > 0L }) {
        break
      }

      val result = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
        paymentId = adv.paymentId,
        partyType = PartyType.SUPPLIER,
        partyId = supplierId,
        totalPaymentPaise = adv.allocatedAmountPaise,
        openingBalances = openingTargets,
        invoices = invoiceTargets,
        allocatedAt = appliedAt,
        advanceNote = "Remaining supplier advance (Payment #${adv.paymentId})"
      )
      val settled = result.openingBalanceAllocatedPaise + result.invoiceAdditionalPaidPaise.values.sum()
      if (settled <= 0L) break

      allocationDao.markReversed(adv.id)
      touchedMembers.add("payment_allocations" to adv.id.toString())
      for (alloc in result.allocations) {
        val updatedNotes = when (alloc.allocationType) {
          PaymentAllocationType.INVOICE -> "Applied supplier advance (Payment #${adv.paymentId})"
          PaymentAllocationType.OPENING_BALANCE -> "Applied supplier advance to opening balance (Payment #${adv.paymentId})"
          PaymentAllocationType.ADVANCE -> alloc.notes
        }
        val consumedFlag = alloc.allocationType != PaymentAllocationType.ADVANCE
        val insId = allocationDao.insert(alloc.copy(notes = updatedNotes, isFromAdvanceConsumption = consumedFlag).toEntity())
        touchedMembers.add("payment_allocations" to insId.toString())
      }
      for ((invId, addedPaid) in result.invoiceAdditionalPaidPaise) {
        if (addedPaid <= 0L) continue
        val inv = unpaidInvoices.first { it.id == invId }
        val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
        val status = result.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
        purchaseDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
        touchedMembers.add("purchase_invoices" to invId.toString())
      }
      totalApplied += settled
    }
    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.APPLY_SUPPLIER_ADVANCE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash,
      resultEntityType = "SUPPLIER_ADVANCE_APPLICATION",
      resultEntityId = totalApplied
    )
    normalizedKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.APPLY_SUPPLIER_ADVANCE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "APPLY_SUPPLIER_ADVANCE",
      members = touchedMembers,
      occurredAtMs = appliedAt
    )
    totalApplied
    }
  }
}

class SalesRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null,
  private val journalRecorder: com.example.data.sync.FinancialOperationJournalRecorder? = null
) {
  private val salesDao = db.salesInvoiceDao()
  private val itemDao = db.salesInvoiceItemDao()
  private val batchDao = db.productBatchDao()
  private val movementDao = db.stockMovementDao()
  private val subledgerDao = db.subledgerDao()
  private val allocationDao = db.paymentAllocationDao()
  private val auditDao = db.financialAuditLogDao()

  private val appSettingDao = db.appSettingDao()
  private val unitDao = db.productUnitDao()
  private val baselineDao = db.financialInvoiceBaselineDao()
  private val operationDao = db.financialOperationDao()

  val allSales: Flow<List<SalesInvoice>> = salesDao.getAll().map { list ->
    list.map { it.toDomain() }
  }

  fun getSalesForCustomer(customerId: Long): Flow<List<SalesInvoice>> {
    return salesDao.getForCustomer(customerId).map { list ->
      list.map { it.toDomain() }
    }
  }

  fun getItemsForSale(invoiceId: Long): Flow<List<SalesInvoiceItem>> {
    return itemDao.getItemsForInvoice(invoiceId).map { list ->
      list.map { it.toDomain() }
    }
  }

  val allSalesItems: Flow<List<SalesInvoiceItem>> = itemDao.getAllItems().map { list ->
    list.map { it.toDomain() }
  }

  data class OverdueInvoiceSummary(
    val overdueCount: Int,
    val totalOverdueBalancePaise: Long,
    val oldestOverdueDueDate: Long?
  ) {
    val hasOverdueInvoices: Boolean get() = overdueCount > 0
  }

  suspend fun getOverdueSummaryForCustomerSync(
    customerId: Long,
    asOfDate: Long = System.currentTimeMillis()
  ): OverdueInvoiceSummary {
    val unpaid = salesDao.getUnpaidForCustomer(customerId)
    val overdue = unpaid.filter {
      PaymentAllocationEngine.isInvoiceOverdueAsOf(it.dueDate, asOfDate) &&
        (it.totalAmountPaise - it.paidAmountPaise) > 0L
    }
    return OverdueInvoiceSummary(
      overdueCount = overdue.size,
      totalOverdueBalancePaise = overdue.sumOf { (it.totalAmountPaise - it.paidAmountPaise).coerceAtLeast(0L) },
      oldestOverdueDueDate = overdue.minOfOrNull { it.dueDate }
    )
  }

  data class RequestedSaleLine(
    val productId: Long,
    val quantityPieces: Int,
    val unitPricePaise: Long,
    val unitType: UnitType = UnitType.PIECE,
    val unitQuantity: Int = quantityPieces,
    val unitRatePaise: Long = unitPricePaise,
    val itemDiscountPaise: Long = 0L,
    val isLogicalUnitRateExplicit: Boolean = false,
    val pricingSourceKind: PricingSourceKind? = null
  )

  suspend fun generateNextInvoiceNumber(nowMillis: Long = System.currentTimeMillis()): String {
    val dateTag = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(nowMillis))
    val storedSeq = appSettingDao.getSync("seq_sales_invoice")?.value?.toIntOrNull()
    var seq = (storedSeq ?: salesDao.countInvoices()) + 1
    var candidate = "INV-$dateTag-${seq.toString().padStart(4, '0')}"
    while (salesDao.existsByInvoiceNumber(candidate) > 0) {
      seq++
      candidate = "INV-$dateTag-${seq.toString().padStart(4, '0')}"
    }
    return candidate
  }

  private data class PreparedSaleDispatchLine(
    val item: SalesInvoiceItemEntity,
    val unitPurchaseCostPaise: Long,
    val updatedRemainingBatchCostPaise: Long,
    val pricingSourceKind: PricingSourceKind? = null
  )

  suspend fun createSalesInvoice(
    customerId: Long,
    invoiceNumber: String,
    invoiceDate: Long,
    dueDate: Long,
    requestedLines: List<RequestedSaleLine>,
    paidAmountPaise: Long,
    paymentMethod: PaymentMethod?,
    notes: String,
    allowExpired: Boolean = false,
    applyAvailableAdvance: Boolean = true,
    allowCreditLimitOverride: Boolean = false,
    discountType: DiscountType = DiscountType.NONE,
    discountValueRaw: Long = 0L,
    additionalChargesPaise: Long = 0L,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    var journalMembersToWrite: List<Pair<String, String>> = emptyList()
    val resultInvoiceId = db.withTransaction {
    val cleanInvoiceNumber = invoiceNumber.trim()
    require(cleanInvoiceNumber.isNotBlank()) { "Sales invoice number cannot be blank" }
    require(requestedLines.isNotEmpty()) { "Sales invoice must have at least one product line" }
    require(paidAmountPaise >= 0) { "Paid amount cannot be negative" }
    requestedLines.forEach { line ->
      require(line.quantityPieces > 0) { "Line quantity must be greater than zero" }
      require(line.unitQuantity > 0) { "Logical unit quantity must be greater than zero" }
      require(line.unitPricePaise >= 0) { "Unit selling price cannot be negative" }
      require(line.unitRatePaise >= 0) { "Unit rate cannot be negative" }
      require(line.itemDiscountPaise >= 0) { "Item discount cannot be negative" }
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

    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val canonicalPayload = buildString {
      append("SALE|").append(customerId).append('|').append(cleanInvoiceNumber)
      append('|').append(invoiceDate).append('|').append(dueDate)
      append('|').append(paidAmountPaise).append('|').append(paymentMethod?.name ?: "")
      append('|').append(discountType.name).append('|').append(discountValueRaw)
      append('|').append(additionalChargesPaise)
      requestedLines.forEach { line ->
        append(";").append(line.productId).append(':').append(line.quantityPieces)
        append(':').append(line.unitPricePaise).append(':').append(line.unitType.name)
        append(':').append(line.unitQuantity).append(':').append(line.unitRatePaise)
        append(':').append(line.itemDiscountPaise).append(':').append(line.isLogicalUnitRateExplicit)
      }
    }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(canonicalPayload)
    when (val check = FinancialIdempotencyService.checkExisting(
      dao = operationDao,
      scope = FinancialOperationScope.CREATE_SALES_INVOICE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash
    )) {
      is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
      IdempotencyCheckResult.ProceedNew -> Unit
    }

    if (salesDao.existsByInvoiceNumber(cleanInvoiceNumber) > 0) {
      throw IllegalStateException("Sales invoice number '$cleanInvoiceNumber' already exists. Please use a unique invoice number.")
    }

    val customer = db.customerDao().getCustomerSync(customerId)
      ?: throw IllegalArgumentException("Customer #$customerId not found")
    val effectiveDueDate = if (dueDate > 0L) dueDate else PaymentAllocationEngine.calculateDueDate(invoiceDate, customer.paymentTermsDays)

    // 1. Validate and execute FEFO stock allocation with exact batch cost conservation
    val preparedRaw = mutableListOf<PreparedSaleDispatchLine>()
    val remainingBatchPieces = mutableMapOf<Long, Int>()
    val remainingBatchCosts = mutableMapOf<Long, Long>()
    var subtotalPaise = 0L

    for (line in requestedLines) {
      val prod = db.productDao().getProductSync(line.productId)
      val prodName = prod?.name ?: "Product #${line.productId}"
      val unitSnapshot = unitDao.getForProductSync(line.productId)
      val availableBatches = batchDao.getActiveBatchesForProductSync(line.productId).map { entity ->
        val effectiveQty = remainingBatchPieces.getOrPut(entity.id) { entity.currentQuantityPieces }
        val effectiveCost = remainingBatchCosts.getOrPut(entity.id) { entity.remainingTotalCostPaise }
        entity.toDomain().copy(currentQuantityPieces = effectiveQty, remainingTotalCostPaise = effectiveCost)
      }
      val fefoResult = FefoInventoryEngine.allocateFefo(
        requestedPieces = line.quantityPieces,
        availableBatches = availableBatches,
        allowExpired = allowExpired,
        currentTimestamp = invoiceDate
      )

      if (fefoResult.remainingUnfulfilledPieces > 0) {
        throw IllegalStateException(
          "Insufficient stock for '$prodName'. " +
          "Requested: ${line.quantityPieces} pcs, available in non-expired batches: ${fefoResult.fulfilledPieces} pcs."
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
          val derivedFromQty = if (line.unitQuantity > 0 && line.quantityPieces % line.unitQuantity == 0) {
            line.quantityPieces / line.unitQuantity
          } else null
          val ppb = unitSnapshot?.piecesPerBox ?: derivedFromQty
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = null
          snapProvenance = if (ppb != null && ppb > 0) PackSizeProvenance.EXACT_V6 else PackSizeProvenance.UNAVAILABLE_LEGACY
        }
        UnitType.CARTON -> {
          val ppb = unitSnapshot?.piecesPerBox
          val bpc = unitSnapshot?.boxesPerCarton
          snapPiecesPerBox = ppb
          snapBoxesPerCarton = bpc
          snapProvenance = if (ppb != null && ppb > 0 && bpc != null && bpc > 0) {
            PackSizeProvenance.EXACT_V6
          } else {
            PackSizeProvenance.UNAVAILABLE_LEGACY
          }
        }
      }

      // Compute split line totals: exact logical unit billing (Box/Carton) OR legacy piece billing
      val splitNetLineTotals: List<Long>
      val splitDiscounts: List<Long>
      if (line.isLogicalUnitRateExplicit && line.unitType != UnitType.PIECE) {
        val logicalGross = Math.multiplyExact(line.unitQuantity.toLong(), line.unitRatePaise)
        val effectiveDisc = line.itemDiscountPaise.coerceAtMost(logicalGross)
        val logicalNet = (logicalGross - effectiveDisc).coerceAtLeast(0L)
        val pieceWeights = fefoResult.allocations.map { it.quantityPiecesToIssue.toLong() }
        splitNetLineTotals = CostAllocationEngine.allocateProRata(logicalNet, pieceWeights)
        splitDiscounts = CostAllocationEngine.allocateProRata(effectiveDisc, pieceWeights)
      } else {
        var lineItemDiscountRemaining = line.itemDiscountPaise
        val nets = mutableListOf<Long>()
        val discs = mutableListOf<Long>()
        fefoResult.allocations.forEachIndexed { idx, alloc ->
          val rawTotal = Math.multiplyExact(alloc.quantityPiecesToIssue.toLong(), line.unitPricePaise)
          val sliceDisc = if (idx == fefoResult.allocations.lastIndex) {
            lineItemDiscountRemaining.coerceAtMost(rawTotal)
          } else 0L
          lineItemDiscountRemaining -= sliceDisc
          discs += sliceDisc
          nets += (rawTotal - sliceDisc).coerceAtLeast(0L)
        }
        splitNetLineTotals = nets
        splitDiscounts = discs
      }

      fefoResult.allocations.forEachIndexed { idx, alloc ->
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

        val lineTotal = splitNetLineTotals[idx]
        val sliceDiscount = splitDiscounts[idx]
        subtotalPaise = try {
          Math.addExact(subtotalPaise, lineTotal)
        } catch (_: ArithmeticException) {
          throw IllegalArgumentException("Sales invoice subtotal exceeds 64-bit integer range")
        }

        val avgUnitCogs = if (alloc.quantityPiecesToIssue > 0) {
          sliceCogs / alloc.quantityPiecesToIssue.toLong()
        } else alloc.batch.purchaseCostPerPiecePaise

        preparedRaw.add(
          PreparedSaleDispatchLine(
            item = SalesInvoiceItemEntity(
              salesInvoiceId = 0L,
              productId = line.productId,
              batchId = alloc.batch.id,
              quantityPieces = alloc.quantityPiecesToIssue,
              unitPricePaise = line.unitPricePaise,
              lineTotalPaise = lineTotal,
              productNameSnapshot = prodName,
              unitType = line.unitType,
              unitQuantity = if (idx == 0 && fefoResult.allocations.size == 1) line.unitQuantity else alloc.quantityPiecesToIssue,
              unitRatePaise = if (idx == 0 && fefoResult.allocations.size == 1) line.unitRatePaise else line.unitPricePaise,
              itemDiscountPaise = sliceDiscount,
              lineGroupId = lineGroupId,
              logicalUnitType = line.unitType,
              logicalUnitQuantity = line.unitQuantity,
              logicalUnitRatePaise = line.unitRatePaise,
              allocatedInvoiceDiscountPaise = 0L,
              netRefundableLineTotalPaise = lineTotal,
              allocatedCogsPaise = sliceCogs,
              cogsProvenance = CostProvenance.EXACT_V6,
              piecesPerBoxSnapshot = snapPiecesPerBox,
              boxesPerCartonSnapshot = snapBoxesPerCarton,
              packSizeProvenance = snapProvenance
            ),
            unitPurchaseCostPaise = avgUnitCogs,
            updatedRemainingBatchCostPaise = newLeftCost,
            pricingSourceKind = line.pricingSourceKind
          )
        )
      }
    }

    val totals = SubledgerCalculationEngine.computeInvoiceTotals(
      subtotalPaise = subtotalPaise,
      discountType = discountType,
      discountValueRaw = discountValueRaw,
      additionalChargesPaise = additionalChargesPaise
    )
    val totalAmountPaise = totals.totalAmountPaise

    // Pro-rata invoice discount allocation onto items for Option A return refunds
    val allocatedInvoiceDiscounts = CostAllocationEngine.allocateProRata(
      totalToAllocatePaise = totals.discountAmountPaise,
      weights = preparedRaw.map { it.item.lineTotalPaise }
    )
    val itemsToInsert = preparedRaw.mapIndexed { idx, prep ->
      val allocDisc = allocatedInvoiceDiscounts[idx].coerceAtMost(prep.item.lineTotalPaise)
      val netRefundable = (prep.item.lineTotalPaise - allocDisc).coerceAtLeast(0L)
      prep.copy(
        item = prep.item.copy(
          allocatedInvoiceDiscountPaise = allocDisc,
          netRefundableLineTotalPaise = netRefundable
        )
      )
    }

    // Enforce customer credit limit against current subledger receivable + net unpaid exposure
    val existingEntries = subledgerDao.getEntriesForPartySync(PartyType.CUSTOMER, customerId).map { it.toDomain() }
    val currentBalance = SubledgerCalculationEngine.calculateCustomerBalance(existingEntries)
    val netExposure = (totalAmountPaise - paidAmountPaise).coerceAtLeast(0L)
    val assessment = PaymentAllocationEngine.assessCreditLimit(
      currentBalancePaise = currentBalance,
      newCreditExposurePaise = netExposure,
      creditLimitPaise = customer.creditLimitPaise
    )
    if (assessment.isExceeded && !allowCreditLimitOverride) {
      throw CreditLimitExceededException(
        assessment = assessment,
        message = "Customer credit limit (${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)}) exceeded by ${SubledgerCalculationEngine.formatPaise(assessment.exceededByPaise)}."
      )
    }

    val availableAdvance = if (applyAvailableAdvance) {
      allocationDao.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, customerId)
    } else 0L
    val advanceAppliedToInvoice = kotlin.math.min(availableAdvance, totalAmountPaise)
    val remainingAfterAdvance = totalAmountPaise - advanceAppliedToInvoice
    val cashAllocatedToInvoice = kotlin.math.min(paidAmountPaise, remainingAfterAdvance)
    val excessCashAdvance = paidAmountPaise - cashAllocatedToInvoice
    val headerPaidAmountPaise = advanceAppliedToInvoice + cashAllocatedToInvoice

    val paymentStatus = when {
      headerPaidAmountPaise >= totalAmountPaise -> PaymentStatus.PAID
      headerPaidAmountPaise > 0 -> PaymentStatus.PARTIALLY_PAID
      else -> PaymentStatus.UNPAID
    }

    val now = System.currentTimeMillis()
    val headerEntity = SalesInvoiceEntity(
      invoiceNumber = cleanInvoiceNumber,
      customerId = customerId,
      invoiceDate = invoiceDate,
      dueDate = effectiveDueDate,
      totalAmountPaise = totalAmountPaise,
      paidAmountPaise = headerPaidAmountPaise,
      paymentStatus = paymentStatus,
      paymentMethod = paymentMethod,
      notes = notes,
      isConfirmed = true,
      subtotalPaise = totals.subtotalPaise,
      discountType = discountType,
      discountValueRaw = discountValueRaw,
      discountAmountPaise = totals.discountAmountPaise,
      additionalChargesPaise = totals.additionalChargesPaise,
      updatedAt = now,
      partyNameSnapshot = customer.shopName,
      partyPhoneSnapshot = customer.phoneNumber,
      partyAddressSnapshot = customer.address,
      originalTotalAmountPaise = totalAmountPaise,
      originalInvoiceDate = invoiceDate,
      idempotencyKey = normalizedKey
    )
    val invoiceId = salesDao.insert(headerEntity)
    var creditLimitAuditId: Long? = null

    if (assessment.isExceeded && allowCreditLimitOverride) {
      creditLimitAuditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "SALES_INVOICE",
          entityId = invoiceId,
          relatedPartyType = PartyType.CUSTOMER,
          relatedPartyId = customerId,
          reason = "Confirmed customer credit limit override (${SubledgerCalculationEngine.formatPaise(assessment.projectedBalancePaise)} > ${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)})",
          beforeJson = JSONObject()
            .put("currentBalancePaise", assessment.currentBalancePaise)
            .put("creditLimitPaise", assessment.creditLimitPaise)
            .toString(),
          afterJson = JSONObject()
            .put("projectedBalancePaise", assessment.projectedBalancePaise)
            .put("exceededByPaise", assessment.exceededByPaise)
            .put("newExposurePaise", assessment.newCreditExposurePaise)
            .toString(),
          operationReference = cleanInvoiceNumber,
          createdAt = now
        )
      )
    }

    val parsedTrailingSeq = cleanInvoiceNumber.substringAfterLast("-").toIntOrNull()
    val currentSeq = appSettingDao.getSync("seq_sales_invoice")?.value?.toIntOrNull() ?: 0
    val nextSeqValue = maxOf(currentSeq + 1, parsedTrailingSeq ?: 0)
    appSettingDao.set(AppSettingEntity("seq_sales_invoice", nextSeqValue.toString()))

    var totalCogsPaise = 0L
    val salesBaselineLines = JSONArray()
    // 3. Guarded atomic stock deduction, exact remainingTotalCostPaise update, insert items & movements
    for (prepared in itemsToInsert) {
      val itemWithHeader = prepared.item.copy(salesInvoiceId = invoiceId)
      totalCogsPaise = Math.addExact(totalCogsPaise, itemWithHeader.allocatedCogsPaise)
      itemDao.insertAll(listOf(itemWithHeader))

      salesBaselineLines.put(
        JSONObject()
          .put("lineGroupId", itemWithHeader.lineGroupId)
          .put("productId", itemWithHeader.productId)
          .put("productName", itemWithHeader.productNameSnapshot)
          .put("batchId", itemWithHeader.batchId)
          .put("logicalUnitType", itemWithHeader.logicalUnitType.name)
          .put("logicalUnitQuantity", itemWithHeader.logicalUnitQuantity)
          .put("logicalUnitRatePaise", itemWithHeader.logicalUnitRatePaise)
          .put("quantityPieces", itemWithHeader.quantityPieces)
          .put("unitPricePaise", itemWithHeader.unitPricePaise)
          .put("itemDiscountPaise", itemWithHeader.itemDiscountPaise)
          .put("allocatedInvoiceDiscountPaise", itemWithHeader.allocatedInvoiceDiscountPaise)
          .put("lineTotalPaise", itemWithHeader.lineTotalPaise)
          .put("allocatedCogsPaise", itemWithHeader.allocatedCogsPaise)
          .put("piecesPerBoxSnapshot", itemWithHeader.piecesPerBoxSnapshot ?: JSONObject.NULL)
          .put("boxesPerCartonSnapshot", itemWithHeader.boxesPerCartonSnapshot ?: JSONObject.NULL)
          .put("pricingSourceKind", prepared.pricingSourceKind?.name ?: JSONObject.NULL)
      )

      val updatedRows = batchDao.deductStockIfAvailable(itemWithHeader.batchId, itemWithHeader.quantityPieces)
      if (updatedRows != 1) {
        throw IllegalStateException("Insufficient or inactive stock in batch #${itemWithHeader.batchId}; transaction rolled back.")
      }
      val updatedBatch = batchDao.getById(itemWithHeader.batchId)
      if (updatedBatch != null) {
        val newRemCost = (updatedBatch.remainingTotalCostPaise - itemWithHeader.allocatedCogsPaise).coerceAtLeast(0L)
        batchDao.update(updatedBatch.copy(remainingTotalCostPaise = newRemCost))
      }

      movementDao.insert(
        StockMovementEntity(
          productId = itemWithHeader.productId,
          batchId = itemWithHeader.batchId,
          movementType = StockMovementType.SALE_DISPATCH,
          quantityPieces = -itemWithHeader.quantityPieces,
          unitCostPaise = prepared.unitPurchaseCostPaise,
          referenceType = "SALES_INVOICE",
          referenceId = invoiceId,
          movementDate = invoiceDate,
          notes = "Dispatched via Sales Invoice #$cleanInvoiceNumber"
        )
      )
    }

    // Immutable Day-0 Financial Baseline
    baselineDao.insert(
      FinancialInvoiceBaselineEntity(
        invoiceType = "SALES",
        invoiceId = invoiceId,
        invoiceNumberSnapshot = cleanInvoiceNumber,
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        partyNameSnapshot = customer.shopName,
        originalInvoiceDate = invoiceDate,
        originalSubtotalPaise = totals.subtotalPaise,
        originalDiscountAmountPaise = totals.discountAmountPaise,
        originalAdditionalChargesPaise = totals.additionalChargesPaise,
        originalTotalAmountPaise = totalAmountPaise,
        originalCogsOrLandedCostPaise = totalCogsPaise,
        provenance = "EXACT_V6",
        lineSummaryJson = salesBaselineLines.toString(),
        createdAt = now
      )
    )

    // 4. Subledger Accounts Receivable Debit
    subledgerDao.insert(
      SubledgerEntryEntity(
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        entryType = SubledgerEntryType.INVOICE,
        referenceType = "SALES_INVOICE",
        referenceId = invoiceId,
        debitPaise = totalAmountPaise,
        creditPaise = 0L,
        entryDate = invoiceDate,
        notes = "Sales Invoice #$cleanInvoiceNumber"
      )
    )

    // 5. Consume existing available customer ADVANCE allocations FIFO
    if (advanceAppliedToInvoice > 0L) {
      var remainingNeed = advanceAppliedToInvoice
      val activeAdvances = allocationDao.getActiveAllocationsByTypeForPartySync(
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        allocationType = PaymentAllocationType.ADVANCE
      )
      for (adv in activeAdvances) {
        if (remainingNeed <= 0L) break
        val take = kotlin.math.min(remainingNeed, adv.allocatedAmountPaise)
        allocationDao.markReversed(adv.id)
        allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = adv.paymentId,
            partyType = PartyType.CUSTOMER,
            partyId = customerId,
            allocationType = PaymentAllocationType.INVOICE,
            invoiceId = invoiceId,
            allocatedAmountPaise = take,
            allocatedAt = invoiceDate,
            notes = "Advance applied to Sale #$cleanInvoiceNumber",
            isFromAdvanceConsumption = true
          )
        )
        val leftover = adv.allocatedAmountPaise - take
        if (leftover > 0L) {
          allocationDao.insert(
            PaymentAllocationEntity(
              paymentId = adv.paymentId,
              partyType = PartyType.CUSTOMER,
              partyId = customerId,
              allocationType = PaymentAllocationType.ADVANCE,
              invoiceId = null,
              allocatedAmountPaise = leftover,
              allocatedAt = invoiceDate,
              notes = "Remaining advance after Sale #$cleanInvoiceNumber",
              isFromAdvanceConsumption = false
            )
          )
        }
        remainingNeed -= take
      }
    }

    // 6. Subledger Accounts Receivable Credit for cash received
    if (paidAmountPaise > 0) {
      val paymentSubledgerId = subledgerDao.insert(
        SubledgerEntryEntity(
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          entryType = SubledgerEntryType.PAYMENT,
          referenceType = "SALES_PAYMENT",
          referenceId = invoiceId,
          debitPaise = 0L,
          creditPaise = paidAmountPaise,
          entryDate = invoiceDate,
          notes = "Payment received for Sale #$cleanInvoiceNumber (${paymentMethod?.displayName ?: "Direct"})"
        )
      )

      if (cashAllocatedToInvoice > 0L) {
        allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = paymentSubledgerId,
            partyType = PartyType.CUSTOMER,
            partyId = customerId,
            allocationType = PaymentAllocationType.INVOICE,
            invoiceId = invoiceId,
            allocatedAmountPaise = cashAllocatedToInvoice,
            allocatedAt = invoiceDate,
            notes = "Direct payment on Sale #$cleanInvoiceNumber"
          )
        )
      }

      if (excessCashAdvance > 0L) {
        allocationDao.insert(
          PaymentAllocationEntity(
            paymentId = paymentSubledgerId,
            partyType = PartyType.CUSTOMER,
            partyId = customerId,
            allocationType = PaymentAllocationType.ADVANCE,
            invoiceId = null,
            allocatedAmountPaise = excessCashAdvance,
            allocatedAt = invoiceDate,
            notes = "Overpayment advance from Sale #$cleanInvoiceNumber"
          )
        )
      }
    }

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.CREATE_SALES_INVOICE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash,
      resultEntityType = "SALES_INVOICE",
      resultEntityId = invoiceId
    )

    val journalMembers = mutableListOf<Pair<String, String>>()
    journalMembers.add("sales_invoices" to invoiceId.toString())
    creditLimitAuditId?.let { journalMembers.add("financial_audit_logs" to it.toString()) }
    itemsToInsert.forEach { p -> journalMembers.add("product_batches" to p.item.batchId.toString()) }
    itemDao.getItemsForInvoiceSync(invoiceId).forEach { it ->
      journalMembers.add("sales_invoice_items" to it.id.toString())
    }
    movementDao.getAllSync()
      .filter { it.referenceType == "SALES_INVOICE" && it.referenceId == invoiceId }
      .forEach { m -> journalMembers.add("stock_movements" to m.id.toString()) }
    baselineDao.getByInvoiceSync("SALES", invoiceId)?.let { b ->
      journalMembers.add("financial_invoice_baselines" to b.id.toString())
    }
    subledgerDao.getAllEntriesSync()
      .filter { (it.referenceType == "SALES_INVOICE" || it.referenceType == "SALES_PAYMENT") && it.referenceId == invoiceId }
      .forEach { s -> journalMembers.add("subledger_entries" to s.id.toString()) }
    allocationDao.getAllSync()
      .filter { it.invoiceId == invoiceId && it.partyType == PartyType.CUSTOMER }
      .forEach { a -> journalMembers.add("payment_allocations" to a.id.toString()) }
    normalizedKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.CREATE_SALES_INVOICE, key)?.let { op ->
        journalMembers.add("financial_operations" to op.id.toString())
      }
    }

    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "CREATE_SALES_INVOICE",
      members = journalMembers,
      occurredAtMs = now
    )
    journalMembersToWrite = journalMembers
    invoiceId
    }
    if (journalMembersToWrite.isNotEmpty()) {
      runCatching {
        journalRecorder?.recordFinancialOperation(
          operationScope = "CREATE_SALES_INVOICE",
          members = journalMembersToWrite
        )
      }
    }
    resultInvoiceId
  }

  private suspend fun buildCustomerOpeningTargets(customerId: Long): List<OpeningBalanceAllocationTarget> {
    val openingEntries = subledgerDao.getActiveEntriesByTypeForPartySync(
      partyType = PartyType.CUSTOMER,
      partyId = customerId,
      entryType = SubledgerEntryType.OPENING_BALANCE
    ).filter { it.debitPaise > 0L }
    var alreadyAllocated = allocationDao.getTotalAllocatedOpeningBalancePaiseSync(PartyType.CUSTOMER, customerId)
    return openingEntries.map { entry ->
      val consumedForEntry = kotlin.math.min(alreadyAllocated, entry.debitPaise)
      alreadyAllocated -= consumedForEntry
      OpeningBalanceAllocationTarget(
        subledgerEntryId = entry.id,
        originalAmountPaise = entry.debitPaise,
        alreadyAllocatedPaise = consumedForEntry,
        entryDate = entry.entryDate
      )
    }
  }

  suspend fun recordCustomerPayment(
    customerId: Long,
    amountPaise: Long,
    paymentDate: Long,
    paymentMethod: PaymentMethod,
    notes: String,
    operationRef: String = "",
    useManualAllocation: Boolean = false,
    manualInvoiceAllocations: Map<Long, Long> = emptyMap(),
    manualOpeningBalancePaise: Long = 0L,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    var journalMembersToWrite: List<Pair<String, String>> = emptyList()
    val resultId = db.withTransaction {
    require(amountPaise > 0) { "Payment amount must be greater than zero" }

    val cleanRef = operationRef.trim()
    val normalizedIdemKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "CPAY|$customerId|$amountPaise|$paymentDate|${paymentMethod.name}|$useManualAllocation|$manualOpeningBalancePaise|${manualInvoiceAllocations.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }}"
    )

    if (normalizedIdemKey != null) {
      when (val check = FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.RECORD_CUSTOMER_PAYMENT,
        idempotencyKey = normalizedIdemKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
        IdempotencyCheckResult.ProceedNew -> Unit
      }
    } else if (cleanRef.isNotBlank()) {
      val existingPayment = subledgerDao.getPaymentByOperationRefSync(
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        operationRef = cleanRef
      )
      if (existingPayment != null) {
        return@withTransaction existingPayment.id
      }
    }

    val openingTargets = buildCustomerOpeningTargets(customerId)
    val unpaidInvoices = salesDao.getUnpaidForCustomer(customerId)
    val invoiceTargets = unpaidInvoices.map { inv ->
      InvoiceAllocationTarget(
        invoiceId = inv.id,
        totalAmountPaise = inv.totalAmountPaise,
        alreadyPaidPaise = inv.paidAmountPaise,
        invoiceDate = inv.invoiceDate
      )
    }

    val previewAllocationResult = if (useManualAllocation) {
      PaymentAllocationEngine.allocateManualAcrossDuesAndAdvance(
        paymentId = 0L,
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        totalPaymentPaise = amountPaise,
        openingBalances = openingTargets,
        invoices = invoiceTargets,
        requestedOpeningBalancePaise = manualOpeningBalancePaise,
        requestedInvoiceAllocations = manualInvoiceAllocations,
        allocatedAt = paymentDate,
        advanceNote = "Customer advance payment (${paymentMethod.displayName})${if (notes.isNotBlank()) " - $notes" else ""}",
        allowExcessAsAdvance = true
      )
    } else {
      PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
        paymentId = 0L,
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        totalPaymentPaise = amountPaise,
        openingBalances = openingTargets,
        invoices = invoiceTargets,
        allocatedAt = paymentDate,
        advanceNote = "Customer advance payment (${paymentMethod.displayName})${if (notes.isNotBlank()) " - $notes" else ""}"
      )
    }

    // 1. Record in Subledger (Credit AR, reducing customer debt)
    val subledgerId = subledgerDao.insert(
      SubledgerEntryEntity(
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        entryType = SubledgerEntryType.PAYMENT,
        referenceType = "CUSTOMER_PAYMENT",
        referenceId = customerId,
        debitPaise = 0L,
        creditPaise = amountPaise,
        entryDate = paymentDate,
        notes = "Payment received (${paymentMethod.displayName}) - $notes",
        operationRef = cleanRef
      )
    )

    val touchedMembers = mutableListOf<Pair<String, String>>()
    touchedMembers.add("subledger_entries" to subledgerId.toString())

    // 2. Persist validated allocations linked to subledgerId
    for (alloc in previewAllocationResult.allocations) {
      val allocId = allocationDao.insert(alloc.copy(paymentId = subledgerId).toEntity())
      touchedMembers.add("payment_allocations" to allocId.toString())
    }

    for ((invId, addedPaid) in previewAllocationResult.invoiceAdditionalPaidPaise) {
      if (addedPaid <= 0L) continue
      val inv = unpaidInvoices.first { it.id == invId }
      val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
      val status = previewAllocationResult.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
      salesDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
      touchedMembers.add("sales_invoices" to invId.toString())
    }

    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.RECORD_CUSTOMER_PAYMENT,
      idempotencyKey = normalizedIdemKey,
      payloadHash = payloadHash,
      resultEntityType = "SUBLEDGER_PAYMENT",
      resultEntityId = subledgerId
    )
    normalizedIdemKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.RECORD_CUSTOMER_PAYMENT, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "RECORD_CUSTOMER_PAYMENT",
      members = touchedMembers,
      occurredAtMs = paymentDate
    )

    journalMembersToWrite = touchedMembers
    subledgerId
    }
    if (journalMembersToWrite.isNotEmpty()) {
      runCatching {
        journalRecorder?.recordFinancialOperation(
          operationScope = "RECORD_CUSTOMER_PAYMENT",
          members = journalMembersToWrite
        )
      }
    }
    resultId
  }

  suspend fun applyAvailableCustomerAdvance(
    customerId: Long,
    appliedAt: Long = System.currentTimeMillis(),
    useManualAllocation: Boolean = false,
    manualInvoiceAllocations: Map<Long, Long> = emptyMap(),
    manualOpeningBalancePaise: Long = 0L,
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
    val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
      "CUST_ADV|$customerId|$appliedAt|$useManualAllocation|$manualOpeningBalancePaise|${manualInvoiceAllocations.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }}"
    )
    when (val check = FinancialIdempotencyService.checkExisting(
      dao = operationDao,
      scope = FinancialOperationScope.APPLY_CUSTOMER_ADVANCE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash
    )) {
      is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
      IdempotencyCheckResult.ProceedNew -> Unit
    }

    val activeAdvances = allocationDao.getActiveAllocationsByTypeForPartySync(
      partyType = PartyType.CUSTOMER,
      partyId = customerId,
      allocationType = PaymentAllocationType.ADVANCE
    )
    if (activeAdvances.isEmpty()) {
      FinancialIdempotencyService.recordCommitted(
        dao = operationDao,
        scope = FinancialOperationScope.APPLY_CUSTOMER_ADVANCE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        resultEntityType = "CUSTOMER_ADVANCE_APPLICATION",
        resultEntityId = 0L
      )
      return@withTransaction 0L
    }

    if (useManualAllocation) {
      val totalAvailable = activeAdvances.sumOf { it.allocatedAmountPaise }
      val requestedTotal = manualOpeningBalancePaise + manualInvoiceAllocations.values.sum()
      require(requestedTotal > 0L) { "Enter at least one invoice or opening balance amount to apply advance." }
      require(requestedTotal <= totalAvailable) {
        "Requested allocation (${SubledgerCalculationEngine.formatPaise(requestedTotal)}) exceeds available advance (${SubledgerCalculationEngine.formatPaise(totalAvailable)})."
      }

      val initialOpeningTargets = buildCustomerOpeningTargets(customerId)
      val initialUnpaid = salesDao.getUnpaidForCustomer(customerId)
      val initialInvoiceTargets = initialUnpaid.map { inv ->
        InvoiceAllocationTarget(inv.id, inv.totalAmountPaise, inv.paidAmountPaise, inv.invoiceDate)
      }
      PaymentAllocationEngine.allocateManualAcrossDuesAndAdvance(
        paymentId = activeAdvances.first().paymentId,
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        totalPaymentPaise = totalAvailable,
        openingBalances = initialOpeningTargets,
        invoices = initialInvoiceTargets,
        requestedOpeningBalancePaise = manualOpeningBalancePaise,
        requestedInvoiceAllocations = manualInvoiceAllocations,
        allocatedAt = appliedAt,
        allowExcessAsAdvance = true
      )

      val touchedMembers = mutableListOf<Pair<String, String>>()
      var obRemaining = manualOpeningBalancePaise
      val invRemaining = manualInvoiceAllocations.filterValues { it > 0L }.toMutableMap()
      var totalApplied = 0L

      for (adv in activeAdvances) {
        val neededNow = obRemaining + invRemaining.values.sum()
        if (neededNow <= 0L) break
        var advBudget = adv.allocatedAmountPaise
        if (advBudget <= 0L) continue

        val takeOb = kotlin.math.min(advBudget, obRemaining)
        advBudget -= takeOb
        val takeInv = mutableMapOf<Long, Long>()
        for ((invId, remAmt) in invRemaining) {
          if (advBudget <= 0L) break
          if (remAmt <= 0L) continue
          val slice = kotlin.math.min(advBudget, remAmt)
          takeInv[invId] = slice
          advBudget -= slice
        }
        val consumedNow = takeOb + takeInv.values.sum()
        if (consumedNow <= 0L) continue

        val stepOpening = buildCustomerOpeningTargets(customerId)
        val stepInvoices = salesDao.getUnpaidForCustomer(customerId)
        val stepTargets = stepInvoices.map { inv ->
          InvoiceAllocationTarget(inv.id, inv.totalAmountPaise, inv.paidAmountPaise, inv.invoiceDate)
        }
        val stepResult = PaymentAllocationEngine.allocateManualAcrossDuesAndAdvance(
          paymentId = adv.paymentId,
          partyType = PartyType.CUSTOMER,
          partyId = customerId,
          totalPaymentPaise = adv.allocatedAmountPaise,
          openingBalances = stepOpening,
          invoices = stepTargets,
          requestedOpeningBalancePaise = takeOb,
          requestedInvoiceAllocations = takeInv,
          allocatedAt = appliedAt,
          advanceNote = "Remaining customer advance (Payment #${adv.paymentId})",
          allowExcessAsAdvance = true
        )

        allocationDao.markReversed(adv.id, appliedAt, "Applied customer advance manually")
        touchedMembers.add("payment_allocations" to adv.id.toString())
        for (alloc in stepResult.allocations) {
          val updatedNotes = when (alloc.allocationType) {
            PaymentAllocationType.INVOICE -> "Applied customer advance manually (Payment #${adv.paymentId})"
            PaymentAllocationType.OPENING_BALANCE -> "Applied customer advance manually to opening balance (Payment #${adv.paymentId})"
            PaymentAllocationType.ADVANCE -> alloc.notes
          }
          val consumedFlag = alloc.allocationType != PaymentAllocationType.ADVANCE
          val insId = allocationDao.insert(alloc.copy(notes = updatedNotes, isFromAdvanceConsumption = consumedFlag).toEntity())
          touchedMembers.add("payment_allocations" to insId.toString())
        }
        for ((invId, addedPaid) in stepResult.invoiceAdditionalPaidPaise) {
          if (addedPaid <= 0L) continue
          val inv = stepInvoices.first { it.id == invId }
          val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
          val status = stepResult.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
          salesDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
          touchedMembers.add("sales_invoices" to invId.toString())
        }

        obRemaining -= takeOb
        for ((invId, taken) in takeInv) {
          val left = (invRemaining[invId] ?: 0L) - taken
          if (left <= 0L) invRemaining.remove(invId) else invRemaining[invId] = left
        }
        totalApplied += consumedNow
      }
      FinancialIdempotencyService.recordCommitted(
        dao = operationDao,
        scope = FinancialOperationScope.APPLY_CUSTOMER_ADVANCE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        resultEntityType = "CUSTOMER_ADVANCE_APPLICATION",
        resultEntityId = totalApplied
      )
      normalizedKey?.let { key ->
        operationDao.getByScopeAndKeySync(FinancialOperationScope.APPLY_CUSTOMER_ADVANCE, key)?.let { op ->
          touchedMembers.add("financial_operations" to op.id.toString())
        }
      }
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "APPLY_CUSTOMER_ADVANCE",
        members = touchedMembers,
        occurredAtMs = appliedAt
      )
      return@withTransaction totalApplied
    }

    val touchedMembers = mutableListOf<Pair<String, String>>()
    var totalApplied = 0L
    for (adv in activeAdvances) {
      val openingTargets = buildCustomerOpeningTargets(customerId)
      val unpaidInvoices = salesDao.getUnpaidForCustomer(customerId)
      val invoiceTargets = unpaidInvoices.map { inv ->
        InvoiceAllocationTarget(
          invoiceId = inv.id,
          totalAmountPaise = inv.totalAmountPaise,
          alreadyPaidPaise = inv.paidAmountPaise,
          invoiceDate = inv.invoiceDate
        )
      }
      if (openingTargets.none { it.remainingUnpaidPaise > 0L } && invoiceTargets.none { it.remainingUnpaidPaise > 0L }) {
        break
      }

      val result = PaymentAllocationEngine.allocateFifoAcrossDuesAndAdvance(
        paymentId = adv.paymentId,
        partyType = PartyType.CUSTOMER,
        partyId = customerId,
        totalPaymentPaise = adv.allocatedAmountPaise,
        openingBalances = openingTargets,
        invoices = invoiceTargets,
        allocatedAt = appliedAt,
        advanceNote = "Remaining customer advance (Payment #${adv.paymentId})"
      )
      val settled = result.openingBalanceAllocatedPaise + result.invoiceAdditionalPaidPaise.values.sum()
      if (settled <= 0L) break

      allocationDao.markReversed(adv.id)
      touchedMembers.add("payment_allocations" to adv.id.toString())
      for (alloc in result.allocations) {
        val updatedNotes = when (alloc.allocationType) {
          PaymentAllocationType.INVOICE -> "Applied customer advance (Payment #${adv.paymentId})"
          PaymentAllocationType.OPENING_BALANCE -> "Applied customer advance to opening balance (Payment #${adv.paymentId})"
          PaymentAllocationType.ADVANCE -> alloc.notes
        }
        val consumedFlag = alloc.allocationType != PaymentAllocationType.ADVANCE
        val insId = allocationDao.insert(alloc.copy(notes = updatedNotes, isFromAdvanceConsumption = consumedFlag).toEntity())
        touchedMembers.add("payment_allocations" to insId.toString())
      }
      for ((invId, addedPaid) in result.invoiceAdditionalPaidPaise) {
        if (addedPaid <= 0L) continue
        val inv = unpaidInvoices.first { it.id == invId }
        val newPaid = (inv.paidAmountPaise + addedPaid).coerceAtMost(inv.totalAmountPaise)
        val status = result.invoiceStatuses[invId] ?: PaymentStatus.PARTIALLY_PAID
        salesDao.update(inv.copy(paidAmountPaise = newPaid, paymentStatus = status))
        touchedMembers.add("sales_invoices" to invId.toString())
      }
      totalApplied += settled
    }
    FinancialIdempotencyService.recordCommitted(
      dao = operationDao,
      scope = FinancialOperationScope.APPLY_CUSTOMER_ADVANCE,
      idempotencyKey = normalizedKey,
      payloadHash = payloadHash,
      resultEntityType = "CUSTOMER_ADVANCE_APPLICATION",
      resultEntityId = totalApplied
    )
    normalizedKey?.let { key ->
      operationDao.getByScopeAndKeySync(FinancialOperationScope.APPLY_CUSTOMER_ADVANCE, key)?.let { op ->
        touchedMembers.add("financial_operations" to op.id.toString())
      }
    }
    TransactionalOperationJournal.recordInTransaction(
      db = db,
      operationScope = "APPLY_CUSTOMER_ADVANCE",
      members = touchedMembers,
      occurredAtMs = appliedAt
    )
    totalApplied
    }
  }
}

class ExpenseRepository(
  private val db: IceTrackDatabase,
  private val mutationGate: SessionMutationGate? = null
) {
  private val expenseDao = db.expenseDao()
  private val auditDao = db.financialAuditLogDao()
  private val operationDao = db.financialOperationDao()

  val allExpenses: Flow<List<Expense>> = expenseDao.getAllActive().map { list ->
    list.map { it.toDomain() }
  }

  suspend fun recordExpense(
    category: ExpenseCategory,
    amountPaise: Long,
    expenseDate: Long,
    paymentMethod: PaymentMethod,
    referenceNumber: String = "",
    notes: String = "",
    idempotencyKey: String? = null
  ): Long = guardSessionMutation(mutationGate) {
    db.withTransaction {
      require(amountPaise > 0) { "Expense amount must be greater than zero" }
      val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
      val payloadHash = FinancialIdempotencyService.hashCanonicalPayload(
        "EXP|${category.name}|$amountPaise|$expenseDate|${paymentMethod.name}|${referenceNumber.trim()}|${notes.trim()}"
      )
      when (val check = FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.RECORD_EXPENSE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction check.resultEntityId
        IdempotencyCheckResult.ProceedNew -> Unit
      }

      val now = System.currentTimeMillis()
      val expenseId = expenseDao.insert(
        ExpenseEntity(
          category = category,
          amountPaise = amountPaise,
          expenseDate = expenseDate,
          paymentMethod = paymentMethod,
          referenceNumber = referenceNumber,
          notes = notes,
          createdAt = now,
          idempotencyKey = normalizedKey
        )
      )
      val auditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "EXPENSE",
          entityId = expenseId,
          reason = "Recorded ${category.displayName} expense",
          beforeJson = "{}",
          afterJson = JSONObject()
            .put("category", category.name)
            .put("amountPaise", amountPaise)
            .put("paymentMethod", paymentMethod.name)
            .put("expenseDate", expenseDate)
            .toString(),
          operationReference = referenceNumber.ifBlank { "EXP-$expenseId" },
          createdAt = now
        )
      )

      FinancialIdempotencyService.recordCommitted(
        dao = operationDao,
        scope = FinancialOperationScope.RECORD_EXPENSE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        resultEntityType = "EXPENSE",
        resultEntityId = expenseId
      )
      val touchedMembers = mutableListOf(
        "expenses" to expenseId.toString(),
        "financial_audit_logs" to auditId.toString()
      )
      normalizedKey?.let { key ->
        operationDao.getByScopeAndKeySync(FinancialOperationScope.RECORD_EXPENSE, key)?.let { op ->
          touchedMembers.add("financial_operations" to op.id.toString())
        }
      }
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "RECORD_EXPENSE",
        members = touchedMembers,
        occurredAtMs = now
      )

      expenseId
    }
  }

  suspend fun softDelete(
    expenseId: Long,
    idempotencyKey: String? = null
  ) = guardSessionMutation(mutationGate) {
    db.withTransaction {
      val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
      val payloadHash = FinancialIdempotencyService.hashCanonicalPayload("SOFTDEL_EXP|$expenseId")
      when (FinancialIdempotencyService.checkExisting(
        dao = operationDao,
        scope = FinancialOperationScope.SOFT_DELETE_EXPENSE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash
      )) {
        is IdempotencyCheckResult.ReplayExisting -> return@withTransaction
        IdempotencyCheckResult.ProceedNew -> Unit
      }

      val existing = expenseDao.getByIdSync(expenseId) ?: return@withTransaction
      if (existing.deletedAt != null) return@withTransaction
      val now = System.currentTimeMillis()
      val todayStart = BusinessReportEngine.startOfLocalDayMillis(now)
      if (existing.expenseDate < todayStart) {
        throw UnresolvedExpenseReversalPolicyException(
          "Cannot delete historical prior-day expense (${existing.category.displayName}): silent modification of closed historical P&L is blocked until an owner-approved expense reversal policy is implemented."
        )
      }
      expenseDao.softDelete(expenseId, now)
      val auditId = auditDao.insert(
        FinancialAuditLogEntity(
          operationType = AuditOperationType.FINANCIAL_ADJUSTMENT,
          entityType = "EXPENSE",
          entityId = expenseId,
          reason = "Expense soft-deleted (${existing.category.displayName})",
          beforeJson = JSONObject()
            .put("category", existing.category.name)
            .put("amountPaise", existing.amountPaise)
            .toString(),
          afterJson = JSONObject()
            .put("deletedAt", now)
            .toString(),
          operationReference = existing.referenceNumber.ifBlank { "EXP-$expenseId" },
          createdAt = now
        )
      )
      FinancialIdempotencyService.recordCommitted(
        dao = operationDao,
        scope = FinancialOperationScope.SOFT_DELETE_EXPENSE,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        resultEntityType = "EXPENSE_SOFT_DELETE",
        resultEntityId = expenseId
      )
      val touchedMembers = mutableListOf(
        "expenses" to expenseId.toString(),
        "financial_audit_logs" to auditId.toString()
      )
      normalizedKey?.let { key ->
        operationDao.getByScopeAndKeySync(FinancialOperationScope.SOFT_DELETE_EXPENSE, key)?.let { op ->
          touchedMembers.add("financial_operations" to op.id.toString())
        }
      }
      TransactionalOperationJournal.recordInTransaction(
        db = db,
        operationScope = "SOFT_DELETE_EXPENSE",
        members = touchedMembers,
        occurredAtMs = now
      )
    }
  }
}

// Entity <-> Domain Mappers
fun ProductEntity.toDomain() = Product(
  id = id,
  name = name,
  sku = sku,
  category = category,
  defaultPurchasePricePaise = defaultPurchasePricePaise,
  defaultSellingPricePaise = defaultSellingPricePaise,
  minStockLevelPieces = minStockLevelPieces,
  isActive = isActive,
  createdAt = createdAt,
  defaultPurchasePricePerBoxPaise = defaultPurchasePricePerBoxPaise,
  defaultSellingPricePerBoxPaise = defaultSellingPricePerBoxPaise
)

fun Product.toEntity() = ProductEntity(
  id = id,
  name = name,
  sku = sku,
  category = category,
  defaultPurchasePricePaise = defaultPurchasePricePaise,
  defaultSellingPricePaise = defaultSellingPricePaise,
  minStockLevelPieces = minStockLevelPieces,
  isActive = isActive,
  createdAt = createdAt,
  defaultPurchasePricePerBoxPaise = defaultPurchasePricePerBoxPaise,
  defaultSellingPricePerBoxPaise = defaultSellingPricePerBoxPaise
)

fun ProductUnitEntity.toDomain() = ProductUnit(
  id = id,
  productId = productId,
  piecesPerBox = piecesPerBox,
  boxesPerCarton = boxesPerCarton
)

fun ProductSupplierEntity.toDomain() = ProductSupplier(
  id = id,
  productId = productId,
  supplierId = supplierId,
  supplierProductCode = supplierProductCode,
  purchaseCostPaise = purchaseCostPaise,
  isPreferredSupplier = isPreferredSupplier,
  purchaseCostPerBoxPaise = purchaseCostPerBoxPaise
)

fun SupplierEntity.toDomain() = Supplier(
  id = id,
  name = name,
  contactPerson = contactPerson,
  phoneNumber = phoneNumber,
  address = address,
  openingBalancePaise = openingBalancePaise,
  openingBalanceDate = openingBalanceDate,
  creditTermsDays = creditTermsDays,
  creditLimitPaise = creditLimitPaise,
  isActive = isActive,
  createdAt = createdAt
)

fun Supplier.toEntity() = SupplierEntity(
  id = id,
  name = name,
  contactPerson = contactPerson,
  phoneNumber = phoneNumber,
  address = address,
  openingBalancePaise = openingBalancePaise,
  openingBalanceDate = openingBalanceDate,
  creditTermsDays = creditTermsDays,
  creditLimitPaise = creditLimitPaise,
  isActive = isActive,
  createdAt = createdAt
)

fun CustomerEntity.toDomain() = Customer(
  id = id,
  shopName = shopName,
  ownerName = ownerName,
  phoneNumber = phoneNumber,
  address = address,
  openingBalancePaise = openingBalancePaise,
  openingBalanceDate = openingBalanceDate,
  creditLimitPaise = creditLimitPaise,
  paymentTermsDays = paymentTermsDays,
  isActive = isActive,
  createdAt = createdAt
)

fun Customer.toEntity() = CustomerEntity(
  id = id,
  shopName = shopName,
  ownerName = ownerName,
  phoneNumber = phoneNumber,
  address = address,
  openingBalancePaise = openingBalancePaise,
  openingBalanceDate = openingBalanceDate,
  creditLimitPaise = creditLimitPaise,
  paymentTermsDays = paymentTermsDays,
  isActive = isActive,
  createdAt = createdAt
)

fun CustomerProductPriceEntity.toDomain() = CustomerProductPrice(
  id = id,
  customerId = customerId,
  productId = productId,
  customSellingPricePaise = customSellingPricePaise,
  customSellingPricePerBoxPaise = customSellingPricePerBoxPaise
)

fun SubledgerEntryEntity.toDomain() = SubledgerEntry(
  id = id,
  partyType = partyType,
  partyId = partyId,
  entryType = entryType,
  referenceType = referenceType,
  referenceId = referenceId,
  debitPaise = debitPaise,
  creditPaise = creditPaise,
  entryDate = entryDate,
  createdAt = createdAt,
  notes = notes,
  isReversed = isReversed,
  operationRef = operationRef,
  reversedAt = reversedAt,
  reversalReason = reversalReason
)

fun SubledgerEntry.toEntity() = SubledgerEntryEntity(
  id = id,
  partyType = partyType,
  partyId = partyId,
  entryType = entryType,
  referenceType = referenceType,
  referenceId = referenceId,
  debitPaise = debitPaise,
  creditPaise = creditPaise,
  entryDate = entryDate,
  createdAt = createdAt,
  notes = notes,
  isReversed = isReversed,
  operationRef = operationRef,
  reversedAt = reversedAt,
  reversalReason = reversalReason
)

fun PaymentAllocationEntity.toDomain() = PaymentAllocation(
  id = id,
  paymentId = paymentId,
  partyType = partyType,
  partyId = partyId,
  allocationType = allocationType,
  invoiceId = invoiceId,
  allocatedAmountPaise = allocatedAmountPaise,
  allocatedAt = allocatedAt,
  notes = notes,
  isReversed = isReversed,
  isFromAdvanceConsumption = isFromAdvanceConsumption,
  reversedAt = reversedAt,
  reversalReason = reversalReason
)

fun PaymentAllocation.toEntity() = PaymentAllocationEntity(
  id = id,
  paymentId = paymentId,
  partyType = partyType,
  partyId = partyId,
  allocationType = allocationType,
  invoiceId = invoiceId,
  allocatedAmountPaise = allocatedAmountPaise,
  allocatedAt = allocatedAt,
  notes = notes,
  isReversed = isReversed,
  isFromAdvanceConsumption = isFromAdvanceConsumption,
  reversedAt = reversedAt,
  reversalReason = reversalReason
)

fun ProductBatchEntity.toDomain() = ProductBatch(
  id = id,
  productId = productId,
  batchNumber = batchNumber,
  purchaseInvoiceId = purchaseInvoiceId,
  purchaseDate = purchaseDate,
  expiryDate = expiryDate,
  initialQuantityPieces = initialQuantityPieces,
  currentQuantityPieces = currentQuantityPieces,
  purchaseCostPerPiecePaise = purchaseCostPerPiecePaise,
  isActive = isActive,
  createdAt = createdAt,
  initialTotalPurchaseCostPaise = initialTotalPurchaseCostPaise,
  remainingTotalCostPaise = remainingTotalCostPaise,
  costProvenance = costProvenance
)

fun StockMovementEntity.toDomain() = StockMovement(
  id = id,
  productId = productId,
  batchId = batchId,
  movementType = movementType,
  quantityPieces = quantityPieces,
  unitCostPaise = unitCostPaise,
  referenceType = referenceType,
  referenceId = referenceId,
  movementDate = movementDate,
  notes = notes,
  createdAt = createdAt
)

fun PurchaseInvoiceEntity.toDomain() = PurchaseInvoice(
  id = id,
  invoiceNumber = invoiceNumber,
  supplierId = supplierId,
  invoiceDate = invoiceDate,
  dueDate = dueDate,
  totalAmountPaise = totalAmountPaise,
  paidAmountPaise = paidAmountPaise,
  paymentStatus = paymentStatus,
  paymentMethod = paymentMethod,
  notes = notes,
  isConfirmed = isConfirmed,
  createdAt = createdAt,
  subtotalPaise = subtotalPaise,
  discountType = discountType,
  discountValueRaw = discountValueRaw,
  discountAmountPaise = discountAmountPaise,
  additionalChargesPaise = additionalChargesPaise,
  invoiceStatus = invoiceStatus,
  cancelledAt = cancelledAt,
  cancellationReason = cancellationReason,
  revisionVersion = revisionVersion,
  updatedAt = updatedAt,
  partyNameSnapshot = partyNameSnapshot,
  partyPhoneSnapshot = partyPhoneSnapshot,
  partyAddressSnapshot = partyAddressSnapshot,
  capitalizedAcquisitionChargesPaise = capitalizedAcquisitionChargesPaise,
  nonInventoryChargesPaise = nonInventoryChargesPaise,
  chargeClassificationProvenance = chargeClassificationProvenance,
  originalTotalAmountPaise = originalTotalAmountPaise,
  originalInvoiceDate = originalInvoiceDate,
  idempotencyKey = idempotencyKey
)

fun PurchaseInvoiceItemEntity.toDomain() = PurchaseInvoiceItem(
  id = id,
  purchaseInvoiceId = purchaseInvoiceId,
  productId = productId,
  batchNumber = batchNumber,
  expiryDate = expiryDate,
  quantityPieces = quantityPieces,
  costPerPiecePaise = costPerPiecePaise,
  lineTotalPaise = lineTotalPaise,
  productNameSnapshot = productNameSnapshot,
  unitType = unitType,
  unitQuantity = unitQuantity,
  unitRatePaise = unitRatePaise,
  itemDiscountPaise = itemDiscountPaise,
  allocatedInvoiceDiscountPaise = allocatedInvoiceDiscountPaise,
  allocatedAcquisitionChargePaise = allocatedAcquisitionChargePaise,
  effectiveLandedTotalCostPaise = effectiveLandedTotalCostPaise,
  nonInventoryExpenseReclassifiedPaise = nonInventoryExpenseReclassifiedPaise,
  piecesPerBoxSnapshot = piecesPerBoxSnapshot,
  boxesPerCartonSnapshot = boxesPerCartonSnapshot,
  packSizeProvenance = packSizeProvenance,
  returnedQuantityPieces = returnedQuantityPieces,
  returnedCreditAmountPaise = returnedCreditAmountPaise
)

fun SalesInvoiceEntity.toDomain() = SalesInvoice(
  id = id,
  invoiceNumber = invoiceNumber,
  customerId = customerId,
  invoiceDate = invoiceDate,
  dueDate = dueDate,
  totalAmountPaise = totalAmountPaise,
  paidAmountPaise = paidAmountPaise,
  paymentStatus = paymentStatus,
  paymentMethod = paymentMethod,
  notes = notes,
  isConfirmed = isConfirmed,
  createdAt = createdAt,
  subtotalPaise = subtotalPaise,
  discountType = discountType,
  discountValueRaw = discountValueRaw,
  discountAmountPaise = discountAmountPaise,
  additionalChargesPaise = additionalChargesPaise,
  invoiceStatus = invoiceStatus,
  cancelledAt = cancelledAt,
  cancellationReason = cancellationReason,
  revisionVersion = revisionVersion,
  updatedAt = updatedAt,
  partyNameSnapshot = partyNameSnapshot,
  partyPhoneSnapshot = partyPhoneSnapshot,
  partyAddressSnapshot = partyAddressSnapshot,
  originalTotalAmountPaise = originalTotalAmountPaise,
  originalInvoiceDate = originalInvoiceDate,
  idempotencyKey = idempotencyKey
)

fun SalesInvoiceItemEntity.toDomain() = SalesInvoiceItem(
  id = id,
  salesInvoiceId = salesInvoiceId,
  productId = productId,
  batchId = batchId,
  quantityPieces = quantityPieces,
  unitPricePaise = unitPricePaise,
  lineTotalPaise = lineTotalPaise,
  productNameSnapshot = productNameSnapshot,
  unitType = unitType,
  unitQuantity = unitQuantity,
  unitRatePaise = unitRatePaise,
  itemDiscountPaise = itemDiscountPaise,
  lineGroupId = lineGroupId,
  logicalUnitType = logicalUnitType,
  logicalUnitQuantity = logicalUnitQuantity,
  logicalUnitRatePaise = logicalUnitRatePaise,
  allocatedInvoiceDiscountPaise = allocatedInvoiceDiscountPaise,
  netRefundableLineTotalPaise = netRefundableLineTotalPaise,
  allocatedCogsPaise = allocatedCogsPaise,
  cogsProvenance = cogsProvenance,
  piecesPerBoxSnapshot = piecesPerBoxSnapshot,
  boxesPerCartonSnapshot = boxesPerCartonSnapshot,
  packSizeProvenance = packSizeProvenance,
  returnedQuantityPieces = returnedQuantityPieces,
  returnedCreditAmountPaise = returnedCreditAmountPaise,
  returnedTotalCogsConsumedPaise = returnedTotalCogsConsumedPaise,
  returnedSaleableCogsRestoredPaise = returnedSaleableCogsRestoredPaise,
  returnedNonSaleableCogsPaise = returnedNonSaleableCogsPaise
)

fun ExpenseEntity.toDomain() = Expense(
  id = id,
  category = category,
  amountPaise = amountPaise,
  expenseDate = expenseDate,
  paymentMethod = paymentMethod,
  referenceNumber = referenceNumber,
  notes = notes,
  createdAt = createdAt,
  deletedAt = deletedAt,
  idempotencyKey = idempotencyKey
)

fun FinancialInvoiceBaselineEntity.toDomain() = FinancialInvoiceBaseline(
  id = id,
  invoiceType = invoiceType,
  invoiceId = invoiceId,
  invoiceNumberSnapshot = invoiceNumberSnapshot,
  partyType = partyType,
  partyId = partyId,
  partyNameSnapshot = partyNameSnapshot,
  originalInvoiceDate = originalInvoiceDate,
  originalSubtotalPaise = originalSubtotalPaise,
  originalDiscountAmountPaise = originalDiscountAmountPaise,
  originalAdditionalChargesPaise = originalAdditionalChargesPaise,
  originalCapitalizedChargesPaise = originalCapitalizedChargesPaise,
  originalNonInventoryChargesPaise = originalNonInventoryChargesPaise,
  originalTotalAmountPaise = originalTotalAmountPaise,
  originalCogsOrLandedCostPaise = originalCogsOrLandedCostPaise,
  provenance = provenance,
  lineSummaryJson = lineSummaryJson,
  createdAt = createdAt
)

fun FinancialAdjustmentEventEntity.toDomain() = FinancialAdjustmentEvent(
  id = id,
  eventType = eventType,
  sourceEntityType = sourceEntityType,
  sourceEntityId = sourceEntityId,
  relatedPartyType = relatedPartyType,
  relatedPartyId = relatedPartyId,
  effectiveDate = effectiveDate,
  originalTransactionDate = originalTransactionDate,
  revenueDeltaPaise = revenueDeltaPaise,
  purchaseDeltaPaise = purchaseDeltaPaise,
  cogsDeltaPaise = cogsDeltaPaise,
  nonInventoryExpenseDeltaPaise = nonInventoryExpenseDeltaPaise,
  reason = reason,
  operationReference = operationReference,
  idempotencyKey = idempotencyKey,
  createdAt = createdAt
)

fun FinancialOperationEntity.toDomain() = FinancialOperation(
  id = id,
  operationScope = operationScope,
  idempotencyKey = idempotencyKey,
  payloadHash = payloadHash,
  status = status,
  resultEntityType = resultEntityType,
  resultEntityId = resultEntityId,
  createdAt = createdAt
)
