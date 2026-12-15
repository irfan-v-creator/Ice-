package com.example.data.sync

import androidx.room.withTransaction
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.*
import com.example.data.remote.FirestoreFinanceMappers
import com.example.data.remote.FirestoreSyncMappers
import com.example.session.SessionMutationGate
import com.example.session.guardSessionMutation

/**
 * Applies pulled Cloud Firestore snapshots cleanly into Room V6 inside an atomic transaction
 * respecting SQLite foreign-key parent-to-child order without resetting balances or wiping
 * unrelated local records during incremental pulls.
 *
 * Fixes:
 * - Guarded by [SessionMutationGate] so sign-out cannot race `db.close()` during restore.
 * - Matches [ProductUnitEntity] by `productId` (never assuming `unit.id == product.id`).
 * - Updates modified [PurchaseInvoiceItemEntity] & [SalesInvoiceItemEntity] rows AND applies
 *   remote deletions / tombstones cleanly for invoice items, customer prices & product suppliers.
 * - Supports cross-device colliding `localId` remapping when a remote device created a record
 *   whose auto-increment `localId` already belongs to a different `globalSyncId` locally.
 */
object CloudRestoreApplicator {

  data class RemoteSnapshotBundle(
    val products: List<Pair<ProductEntity, ProductUnitEntity>> = emptyList(),
    val suppliers: List<SupplierEntity> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val customerPrices: List<CustomerProductPriceEntity> = emptyList(),
    val productSuppliers: List<ProductSupplierEntity> = emptyList(),
    val batches: List<ProductBatchEntity> = emptyList(),
    val stockMovements: List<StockMovementEntity> = emptyList(),
    val purchaseInvoices: List<PurchaseInvoiceEntity> = emptyList(),
    val purchaseInvoiceItems: List<PurchaseInvoiceItemEntity> = emptyList(),
    val salesInvoices: List<SalesInvoiceEntity> = emptyList(),
    val salesInvoiceItems: List<SalesInvoiceItemEntity> = emptyList(),
    val salesReturns: List<SalesReturnEntity> = emptyList(),
    val salesReturnItems: List<SalesReturnItemEntity> = emptyList(),
    val purchaseReturns: List<PurchaseReturnEntity> = emptyList(),
    val purchaseReturnItems: List<PurchaseReturnItemEntity> = emptyList(),
    val subledgerEntries: List<SubledgerEntryEntity> = emptyList(),
    val paymentAllocations: List<PaymentAllocationEntity> = emptyList(),
    val creditDebitNotes: List<CreditDebitNoteEntity> = emptyList(),
    val refundRecords: List<RefundRecordEntity> = emptyList(),
    val expenses: List<ExpenseEntity> = emptyList(),
    val paymentReminders: List<CustomerPaymentReminderEntity> = emptyList(),
    val paymentReminderInvoices: List<CustomerPaymentReminderInvoiceEntity> = emptyList(),
    val appSettings: List<AppSettingEntity> = emptyList(),
    val auditLogs: List<FinancialAuditLogEntity> = emptyList(),
    val financialBaselines: List<FinancialInvoiceBaselineEntity> = emptyList(),
    val financialAdjustmentEvents: List<FinancialAdjustmentEventEntity> = emptyList(),
    val financialOperations: List<FinancialOperationEntity> = emptyList(),
    // Explicit remote deletions / tombstones to remove cleanly inside the same transaction
    val deletedCustomerPriceIds: Set<Long> = emptySet(),
    val deletedProductSupplierIds: Set<Long> = emptySet(),
    val deletedPurchaseInvoiceItemIds: Set<Long> = emptySet(),
    val deletedSalesInvoiceItemIds: Set<Long> = emptySet()
  ) {
    fun totalCount(): Int =
      products.size + suppliers.size + customers.size + customerPrices.size +
        productSuppliers.size + batches.size + stockMovements.size +
        purchaseInvoices.size + purchaseInvoiceItems.size + salesInvoices.size +
        salesInvoiceItems.size + salesReturns.size + salesReturnItems.size +
        purchaseReturns.size + purchaseReturnItems.size + subledgerEntries.size +
        paymentAllocations.size + creditDebitNotes.size + refundRecords.size +
        expenses.size + paymentReminders.size + paymentReminderInvoices.size +
        appSettings.size + auditLogs.size + financialBaselines.size +
        financialAdjustmentEvents.size + financialOperations.size +
        deletedCustomerPriceIds.size + deletedProductSupplierIds.size +
        deletedPurchaseInvoiceItemIds.size + deletedSalesInvoiceItemIds.size
  }

  /**
   * Remaps incoming remote `localId`s that collide with DIFFERENT existing local records
   * (identified by distinct `globalSyncId`), rewriting child foreign keys across the bundle
   * consistently so multi-device offline creations NEVER overwrite each other.
   */
  data class RemapOutcome(
    val remappedBundle: RemoteSnapshotBundle,
    /** Map of ("entityType:originalRemoteLocalId" -> assignedLocalId) */
    val assignedLocalIds: Map<String, Long>
  )

  suspend fun remapCollidingRemoteIds(
    db: IceTrackDatabase,
    bundle: RemoteSnapshotBundle,
    collidingKeys: Set<String>
  ): RemapOutcome {
    if (collidingKeys.isEmpty()) return RemapOutcome(bundle, emptyMap())

    val assigned = mutableMapOf<String, Long>()
    fun remapId(entityType: String, remoteId: Long, nextIdProvider: () -> Long): Long {
      val key = "$entityType:$remoteId"
      assigned[key]?.let { return it }
      return if (key in collidingKeys) {
        val fresh = nextIdProvider()
        assigned[key] = fresh
        fresh
      } else {
        remoteId
      }
    }

    var nextProductId = (db.productDao().getAllIncludingArchivedSync().maxOfOrNull { it.id } ?: 0L)
    var nextSupplierId = (db.supplierDao().getAllIncludingArchivedSync().maxOfOrNull { it.id } ?: 0L)
    var nextCustomerId = (db.customerDao().getAllIncludingArchivedSync().maxOfOrNull { it.id } ?: 0L)
    var nextCustPriceId = (db.customerProductPriceDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextProdSupId = (db.productSupplierDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextBatchId = (db.productBatchDao().getAllBatchesSync().maxOfOrNull { it.id } ?: 0L)
    var nextMovementId = (db.stockMovementDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextPInvId = (db.purchaseInvoiceDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextPItemId = (db.purchaseInvoiceItemDao().getAllItemsSync().maxOfOrNull { it.id } ?: 0L)
    var nextSInvId = (db.salesInvoiceDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextSItemId = (db.salesInvoiceItemDao().getAllItemsSync().maxOfOrNull { it.id } ?: 0L)
    var nextSRetId = (db.salesReturnDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextSRetItemId = (db.salesReturnDao().getAllItemsSync().maxOfOrNull { it.id } ?: 0L)
    var nextPRetId = (db.purchaseReturnDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextPRetItemId = (db.purchaseReturnDao().getAllItemsSync().maxOfOrNull { it.id } ?: 0L)
    var nextSubledgerId = (db.subledgerDao().getAllEntriesSync().maxOfOrNull { it.id } ?: 0L)
    var nextAllocId = (db.paymentAllocationDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextNoteId = (db.creditDebitNoteDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextRefundId = (db.refundRecordDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextExpenseId = (db.expenseDao().getAllIncludingDeletedSync().maxOfOrNull { it.id } ?: 0L)
    var nextReminderId = (db.customerPaymentReminderDao().getAllRemindersSync().maxOfOrNull { it.id } ?: 0L)
    var nextRemInvId = (db.customerPaymentReminderDao().getAllReminderInvoicesSync().maxOfOrNull { it.id } ?: 0L)
    var nextAuditId = (db.financialAuditLogDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextBaselineId = (db.financialInvoiceBaselineDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextAdjId = (db.financialAdjustmentEventDao().getAllSync().maxOfOrNull { it.id } ?: 0L)
    var nextOpId = (db.financialOperationDao().getAllSync().maxOfOrNull { it.id } ?: 0L)

    fun mapFk(entityType: String, remoteId: Long): Long = assigned["$entityType:$remoteId"] ?: remoteId
    fun mapFkOrNull(entityType: String, remoteId: Long?): Long? = remoteId?.let { mapFk(entityType, it) }

    val products = bundle.products.map { (p, u) ->
      val newPid = remapId("products", p.id) { ++nextProductId }
      p.copy(id = newPid) to u.copy(id = 0L, productId = newPid)
    }
    val suppliers = bundle.suppliers.map { s ->
      s.copy(id = remapId("suppliers", s.id) { ++nextSupplierId })
    }
    val customers = bundle.customers.map { c ->
      c.copy(id = remapId("customers", c.id) { ++nextCustomerId })
    }
    val customerPrices = bundle.customerPrices.map { cp ->
      cp.copy(
        id = remapId("customer_product_prices", cp.id) { ++nextCustPriceId },
        customerId = mapFk("customers", cp.customerId),
        productId = mapFk("products", cp.productId)
      )
    }
    val productSuppliers = bundle.productSuppliers.map { ps ->
      ps.copy(
        id = remapId("product_suppliers", ps.id) { ++nextProdSupId },
        productId = mapFk("products", ps.productId),
        supplierId = mapFk("suppliers", ps.supplierId)
      )
    }
    val purchaseInvoices = bundle.purchaseInvoices.map { inv ->
      inv.copy(
        id = remapId("purchase_invoices", inv.id) { ++nextPInvId },
        supplierId = mapFk("suppliers", inv.supplierId)
      )
    }
    val batches = bundle.batches.map { b ->
      b.copy(
        id = remapId("product_batches", b.id) { ++nextBatchId },
        productId = mapFk("products", b.productId),
        purchaseInvoiceId = mapFkOrNull("purchase_invoices", b.purchaseInvoiceId)
      )
    }
    val purchaseInvoiceItems = bundle.purchaseInvoiceItems.map { item ->
      item.copy(
        id = remapId("purchase_invoice_items", item.id) { ++nextPItemId },
        purchaseInvoiceId = mapFk("purchase_invoices", item.purchaseInvoiceId),
        productId = mapFk("products", item.productId)
      )
    }
    val salesInvoices = bundle.salesInvoices.map { inv ->
      inv.copy(
        id = remapId("sales_invoices", inv.id) { ++nextSInvId },
        customerId = mapFk("customers", inv.customerId)
      )
    }
    val salesInvoiceItems = bundle.salesInvoiceItems.map { item ->
      item.copy(
        id = remapId("sales_invoice_items", item.id) { ++nextSItemId },
        salesInvoiceId = mapFk("sales_invoices", item.salesInvoiceId),
        productId = mapFk("products", item.productId),
        batchId = mapFk("product_batches", item.batchId)
      )
    }
    val stockMovements = bundle.stockMovements.map { m ->
      val mappedRefId = when (m.referenceType) {
        "SALES_INVOICE" -> mapFk("sales_invoices", m.referenceId)
        "PURCHASE_INVOICE" -> mapFk("purchase_invoices", m.referenceId)
        "SALES_RETURN" -> mapFk("sales_returns", m.referenceId)
        "PURCHASE_RETURN" -> mapFk("purchase_returns", m.referenceId)
        else -> m.referenceId
      }
      m.copy(
        id = remapId("stock_movements", m.id) { ++nextMovementId },
        productId = mapFk("products", m.productId),
        batchId = mapFkOrNull("product_batches", m.batchId),
        referenceId = mappedRefId
      )
    }
    val salesReturns = bundle.salesReturns.map { r ->
      r.copy(
        id = remapId("sales_returns", r.id) { ++nextSRetId },
        salesInvoiceId = mapFk("sales_invoices", r.salesInvoiceId),
        customerId = mapFk("customers", r.customerId)
      )
    }
    val salesReturnItems = bundle.salesReturnItems.map { item ->
      item.copy(
        id = remapId("sales_return_items", item.id) { ++nextSRetItemId },
        salesReturnId = mapFk("sales_returns", item.salesReturnId),
        originalSalesInvoiceItemId = mapFkOrNull("sales_invoice_items", item.originalSalesInvoiceItemId),
        productId = mapFk("products", item.productId),
        batchId = mapFk("product_batches", item.batchId)
      )
    }
    val purchaseReturns = bundle.purchaseReturns.map { r ->
      r.copy(
        id = remapId("purchase_returns", r.id) { ++nextPRetId },
        purchaseInvoiceId = mapFk("purchase_invoices", r.purchaseInvoiceId),
        supplierId = mapFk("suppliers", r.supplierId)
      )
    }
    val purchaseReturnItems = bundle.purchaseReturnItems.map { item ->
      item.copy(
        id = remapId("purchase_return_items", item.id) { ++nextPRetItemId },
        purchaseReturnId = mapFk("purchase_returns", item.purchaseReturnId),
        originalPurchaseInvoiceItemId = mapFkOrNull("purchase_invoice_items", item.originalPurchaseInvoiceItemId),
        productId = mapFk("products", item.productId),
        batchId = mapFk("product_batches", item.batchId)
      )
    }
    val subledgerEntries = bundle.subledgerEntries.map { entry ->
      val partyEntity = if (entry.partyType.name == "CUSTOMER") "customers" else "suppliers"
      val mappedRef = when (entry.referenceType) {
        "SALES_INVOICE" -> mapFk("sales_invoices", entry.referenceId)
        "PURCHASE_INVOICE" -> mapFk("purchase_invoices", entry.referenceId)
        "SALES_RETURN" -> mapFk("sales_returns", entry.referenceId)
        "PURCHASE_RETURN" -> mapFk("purchase_returns", entry.referenceId)
        else -> entry.referenceId
      }
      entry.copy(
        id = remapId("subledger_entries", entry.id) { ++nextSubledgerId },
        partyId = mapFk(partyEntity, entry.partyId),
        referenceId = mappedRef
      )
    }
    val paymentAllocations = bundle.paymentAllocations.map { alloc ->
      val partyEntity = if (alloc.partyType.name == "CUSTOMER") "customers" else "suppliers"
      val invEntity = if (alloc.partyType.name == "CUSTOMER") "sales_invoices" else "purchase_invoices"
      alloc.copy(
        id = remapId("payment_allocations", alloc.id) { ++nextAllocId },
        paymentId = mapFk("subledger_entries", alloc.paymentId),
        partyId = mapFk(partyEntity, alloc.partyId),
        invoiceId = mapFkOrNull(invEntity, alloc.invoiceId)
      )
    }
    val creditDebitNotes = bundle.creditDebitNotes.map { n ->
      val partyEntity = if (n.partyType.name == "CUSTOMER") "customers" else "suppliers"
      val invEntity = if (n.partyType.name == "CUSTOMER") "sales_invoices" else "purchase_invoices"
      val retEntity = if (n.partyType.name == "CUSTOMER") "sales_returns" else "purchase_returns"
      n.copy(
        id = remapId("credit_debit_notes", n.id) { ++nextNoteId },
        partyId = mapFk(partyEntity, n.partyId),
        linkedInvoiceId = mapFkOrNull(invEntity, n.linkedInvoiceId),
        linkedReturnId = mapFkOrNull(retEntity, n.linkedReturnId),
        subledgerEntryId = mapFkOrNull("subledger_entries", n.subledgerEntryId)
      )
    }
    val refundRecords = bundle.refundRecords.map { r ->
      val partyEntity = if (r.partyType.name == "CUSTOMER") "customers" else "suppliers"
      r.copy(
        id = remapId("refund_records", r.id) { ++nextRefundId },
        partyId = mapFk(partyEntity, r.partyId),
        subledgerEntryId = mapFkOrNull("subledger_entries", r.subledgerEntryId)
      )
    }
    val expenses = bundle.expenses.map { e ->
      e.copy(id = remapId("expenses", e.id) { ++nextExpenseId })
    }
    val paymentReminders = bundle.paymentReminders.map { rem ->
      rem.copy(
        id = remapId("payment_reminders", rem.id) { ++nextReminderId },
        customerId = mapFk("customers", rem.customerId)
      )
    }
    val paymentReminderInvoices = bundle.paymentReminderInvoices.map { ri ->
      ri.copy(
        id = remapId("payment_reminder_invoices", ri.id) { ++nextRemInvId },
        reminderId = mapFk("payment_reminders", ri.reminderId),
        salesInvoiceId = mapFk("sales_invoices", ri.salesInvoiceId)
      )
    }
    val auditLogs = bundle.auditLogs.map { log ->
      log.copy(id = remapId("financial_audit_logs", log.id) { ++nextAuditId })
    }
    val financialBaselines = bundle.financialBaselines.map { b ->
      val invEntity = if (b.invoiceType == "SALES") "sales_invoices" else "purchase_invoices"
      val partyEntity = if (b.partyType.name == "CUSTOMER") "customers" else "suppliers"
      b.copy(
        id = remapId("financial_invoice_baselines", b.id) { ++nextBaselineId },
        invoiceId = mapFk(invEntity, b.invoiceId),
        partyId = mapFk(partyEntity, b.partyId)
      )
    }
    val financialAdjustmentEvents = bundle.financialAdjustmentEvents.map { ev ->
      val srcEntity = when (ev.sourceEntityType) {
        "SALES_INVOICE" -> "sales_invoices"
        "PURCHASE_INVOICE" -> "purchase_invoices"
        else -> null
      }
      val partyEntity = ev.relatedPartyType?.let { if (it.name == "CUSTOMER") "customers" else "suppliers" }
      ev.copy(
        id = remapId("financial_adjustment_events", ev.id) { ++nextAdjId },
        sourceEntityId = if (srcEntity != null) mapFk(srcEntity, ev.sourceEntityId) else ev.sourceEntityId,
        relatedPartyId = if (partyEntity != null) mapFkOrNull(partyEntity, ev.relatedPartyId) else ev.relatedPartyId
      )
    }
    val financialOperations = bundle.financialOperations.map { op ->
      op.copy(id = remapId("financial_operations", op.id) { ++nextOpId })
    }

    return RemapOutcome(
      remappedBundle = bundle.copy(
        products = products,
        suppliers = suppliers,
        customers = customers,
        customerPrices = customerPrices,
        productSuppliers = productSuppliers,
        batches = batches,
        stockMovements = stockMovements,
        purchaseInvoices = purchaseInvoices,
        purchaseInvoiceItems = purchaseInvoiceItems,
        salesInvoices = salesInvoices,
        salesInvoiceItems = salesInvoiceItems,
        salesReturns = salesReturns,
        salesReturnItems = salesReturnItems,
        purchaseReturns = purchaseReturns,
        purchaseReturnItems = purchaseReturnItems,
        subledgerEntries = subledgerEntries,
        paymentAllocations = paymentAllocations,
        creditDebitNotes = creditDebitNotes,
        refundRecords = refundRecords,
        expenses = expenses,
        paymentReminders = paymentReminders,
        paymentReminderInvoices = paymentReminderInvoices,
        auditLogs = auditLogs,
        financialBaselines = financialBaselines,
        financialAdjustmentEvents = financialAdjustmentEvents,
        financialOperations = financialOperations
      ),
      assignedLocalIds = assigned
    )
  }

  suspend fun applyBundleTransactionally(
    db: IceTrackDatabase,
    bundle: RemoteSnapshotBundle,
    mutationGate: SessionMutationGate? = null
  ) {
    if (bundle.totalCount() == 0) return

    guardSessionMutation(mutationGate, notifyCommit = false) {
      db.withTransaction {
        // 1. Master parents (Products + Units matched by productId, Suppliers, Customers, Settings, Expenses)
        bundle.products.forEach { (product, unit) ->
          val existing = db.productDao().getProductSync(product.id)
          if (existing == null) db.productDao().insert(product) else db.productDao().update(product)

          // Match ProductUnitEntity by productId (NEVER assume unit.id == product.id!)
          val existingUnit = db.productUnitDao().getForProductSync(product.id)
          val resolvedUnit = if (existingUnit != null) {
            existingUnit.copy(
              piecesPerBox = unit.piecesPerBox.coerceAtLeast(1),
              boxesPerCarton = unit.boxesPerCarton.coerceAtLeast(1)
            )
          } else {
            val requestedId = unit.id.takeIf { it > 0L }
            val allUnits = if (requestedId != null) db.productUnitDao().getAllSync() else emptyList()
            val idTakenByOtherProduct = requestedId != null && allUnits.any { it.id == requestedId && it.productId != product.id }
            ProductUnitEntity(
              id = if (requestedId != null && !idTakenByOtherProduct) requestedId else 0L,
              productId = product.id,
              piecesPerBox = unit.piecesPerBox.coerceAtLeast(1),
              boxesPerCarton = unit.boxesPerCarton.coerceAtLeast(1)
            )
          }
          db.productUnitDao().insertOrUpdate(resolvedUnit)
        }
        bundle.suppliers.forEach { s ->
          val existing = db.supplierDao().getSupplierSync(s.id)
          if (existing == null) db.supplierDao().insert(s) else db.supplierDao().update(s)
        }
        bundle.customers.forEach { c ->
          val existing = db.customerDao().getCustomerSync(c.id)
          if (existing == null) db.customerDao().insert(c) else db.customerDao().update(c)
        }
        bundle.appSettings.forEach { db.appSettingDao().set(it) }

        val existingExpenseIds = db.expenseDao().getAllIncludingDeletedSync().map { it.id }.toSet()
        bundle.expenses.forEach { e ->
          if (e.id in existingExpenseIds) db.expenseDao().update(e) else db.expenseDao().insert(e)
        }

        // 2. Product links & prices (upserts + explicit remote deletions)
        bundle.customerPrices.forEach { db.customerProductPriceDao().insertOrUpdate(it) }
        bundle.deletedCustomerPriceIds.forEach { db.customerProductPriceDao().deleteById(it) }
        bundle.productSuppliers.forEach { db.productSupplierDao().insertOrUpdate(it) }
        bundle.deletedProductSupplierIds.forEach { db.productSupplierDao().deleteById(it) }

        // 3. Batches & Immutable Stock Movements
        bundle.batches.forEach { b ->
          val existing = db.productBatchDao().getById(b.id)
          if (existing == null) db.productBatchDao().insert(b) else db.productBatchDao().update(b)
        }
        val existingMovementIds = db.stockMovementDao().getAllSync().map { it.id }.toSet()
        bundle.stockMovements.forEach { m ->
          if (m.id !in existingMovementIds) db.stockMovementDao().insert(m)
        }

        // 4. Invoices & Items (preserve parent before items; UPDATE existing items & DELETE tombstoned items!)
        bundle.purchaseInvoices.forEach { inv ->
          val existing = db.purchaseInvoiceDao().getById(inv.id)
          if (existing == null) db.purchaseInvoiceDao().insert(inv) else db.purchaseInvoiceDao().update(inv)
        }
        val existingPItemIds = db.purchaseInvoiceItemDao().getAllItemsSync().map { it.id }.toSet()
        val newPItems = mutableListOf<PurchaseInvoiceItemEntity>()
        for (item in bundle.purchaseInvoiceItems) {
          if (item.id in existingPItemIds) {
            db.purchaseInvoiceItemDao().update(item)
          } else {
            newPItems.add(item)
          }
        }
        if (newPItems.isNotEmpty()) db.purchaseInvoiceItemDao().insertAll(newPItems)
        bundle.deletedPurchaseInvoiceItemIds.forEach { db.purchaseInvoiceItemDao().deleteById(it) }

        bundle.salesInvoices.forEach { inv ->
          val existing = db.salesInvoiceDao().getById(inv.id)
          if (existing == null) db.salesInvoiceDao().insert(inv) else db.salesInvoiceDao().update(inv)
        }
        val existingSItemIds = db.salesInvoiceItemDao().getAllItemsSync().map { it.id }.toSet()
        val newSItems = mutableListOf<SalesInvoiceItemEntity>()
        for (item in bundle.salesInvoiceItems) {
          if (item.id in existingSItemIds) {
            db.salesInvoiceItemDao().update(item)
          } else {
            newSItems.add(item)
          }
        }
        if (newSItems.isNotEmpty()) db.salesInvoiceItemDao().insertAll(newSItems)
        bundle.deletedSalesInvoiceItemIds.forEach { db.salesInvoiceItemDao().deleteById(it) }

        // 5. Returns & Return Items
        bundle.salesReturns.forEach { r ->
          if (db.salesReturnDao().getByIdSync(r.id) == null) db.salesReturnDao().insertReturn(r)
        }
        val existingSrItemIds = db.salesReturnDao().getAllItemsSync().map { it.id }.toSet()
        val newSrItems = bundle.salesReturnItems.filter { it.id !in existingSrItemIds }
        if (newSrItems.isNotEmpty()) db.salesReturnDao().insertItems(newSrItems)

        bundle.purchaseReturns.forEach { r ->
          if (db.purchaseReturnDao().getByIdSync(r.id) == null) db.purchaseReturnDao().insertReturn(r)
        }
        val existingPrItemIds = db.purchaseReturnDao().getAllItemsSync().map { it.id }.toSet()
        val newPrItems = bundle.purchaseReturnItems.filter { it.id !in existingPrItemIds }
        if (newPrItems.isNotEmpty()) db.purchaseReturnDao().insertItems(newPrItems)

        // 6. Subledger, Allocations, Notes, Refunds
        bundle.subledgerEntries.forEach { entry ->
          val existing = db.subledgerDao().getByIdSync(entry.id)
          if (existing == null) {
            db.subledgerDao().insert(entry)
          } else if (!existing.isReversed && entry.isReversed) {
            db.subledgerDao().markReversed(
              id = entry.id,
              reversedAt = entry.reversedAt ?: System.currentTimeMillis(),
              reversalReason = entry.reversalReason ?: ""
            )
          }
        }

        val existingAllocs = db.paymentAllocationDao().getAllSync().associateBy { it.id }
        bundle.paymentAllocations.forEach { alloc ->
          val existing = existingAllocs[alloc.id]
          if (existing == null) {
            db.paymentAllocationDao().insert(alloc)
          } else if (!existing.isReversed && alloc.isReversed) {
            db.paymentAllocationDao().markReversed(
              id = alloc.id,
              reversedAt = alloc.reversedAt ?: System.currentTimeMillis(),
              reversalReason = alloc.reversalReason ?: ""
            )
          }
        }

        bundle.creditDebitNotes.forEach { n ->
          val existing = db.creditDebitNoteDao().getByIdSync(n.id)
          if (existing == null) db.creditDebitNoteDao().insert(n) else db.creditDebitNoteDao().update(n)
        }

        bundle.refundRecords.forEach { r ->
          val existing = db.refundRecordDao().getByIdSync(r.id)
          if (existing == null) db.refundRecordDao().insert(r) else db.refundRecordDao().update(r)
        }

        // 7. Reminders & Immutable Audit Logs
        bundle.paymentReminders.forEach { rem ->
          val existing = db.customerPaymentReminderDao().getByIdSync(rem.id)
          if (existing == null) db.customerPaymentReminderDao().insertReminder(rem)
          else db.customerPaymentReminderDao().updateReminder(rem)
        }
        val existingRemInvIds = db.customerPaymentReminderDao().getAllReminderInvoicesSync().map { it.id }.toSet()
        val newRemInvs = bundle.paymentReminderInvoices.filter { it.id !in existingRemInvIds }
        if (newRemInvs.isNotEmpty()) db.customerPaymentReminderDao().insertReminderInvoices(newRemInvs)

        val existingAuditIds = db.financialAuditLogDao().getAllSync().map { it.id }.toSet()
        bundle.auditLogs.forEach { log ->
          if (log.id !in existingAuditIds) db.financialAuditLogDao().insert(log)
        }

        // 8. V6 Baselines, Adjustment Events & Operations
        val existingBaselineKeys = db.financialInvoiceBaselineDao().getAllSync().map { it.invoiceType to it.invoiceId }.toSet()
        bundle.financialBaselines.forEach { b ->
          if ((b.invoiceType to b.invoiceId) !in existingBaselineKeys) {
            db.financialInvoiceBaselineDao().insert(b)
          }
        }

        val existingEventIds = db.financialAdjustmentEventDao().getAllSync().map { it.id }.toSet()
        bundle.financialAdjustmentEvents.forEach { ev ->
          if (ev.id !in existingEventIds) db.financialAdjustmentEventDao().insert(ev)
        }

        val existingOpKeys = db.financialOperationDao().getAllSync().map { it.operationScope to it.idempotencyKey }.toSet()
        bundle.financialOperations.forEach { op ->
          if ((op.operationScope to op.idempotencyKey) !in existingOpKeys) {
            db.financialOperationDao().insert(op)
          }
        }
      }
    }
  }

  fun parseConflictCandidateToApply(
    entityType: String,
    payload: Map<String, Any?>,
    bundle: RemoteSnapshotBundle,
    overrideLocalId: Long? = null
  ): RemoteSnapshotBundle {
    val isDeleted = (payload["deleted"] as? Boolean) == true
    val effectiveLocalId = overrideLocalId ?: (payload["localId"] as? Number)?.toLong() ?: 0L
    if (isDeleted && effectiveLocalId > 0L) {
      return when (entityType) {
        "customer_product_prices" -> bundle.copy(deletedCustomerPriceIds = bundle.deletedCustomerPriceIds + effectiveLocalId)
        "product_suppliers" -> bundle.copy(deletedProductSupplierIds = bundle.deletedProductSupplierIds + effectiveLocalId)
        "purchase_invoice_items" -> bundle.copy(deletedPurchaseInvoiceItemIds = bundle.deletedPurchaseInvoiceItemIds + effectiveLocalId)
        "sales_invoice_items" -> bundle.copy(deletedSalesInvoiceItemIds = bundle.deletedSalesInvoiceItemIds + effectiveLocalId)
        else -> bundle
      }
    }
    return when (entityType) {
      "products" -> bundle.copy(products = bundle.products + FirestoreSyncMappers.fromProductDoc(payload))
      "suppliers" -> bundle.copy(suppliers = bundle.suppliers + FirestoreSyncMappers.fromSupplierDoc(payload))
      "customers" -> bundle.copy(customers = bundle.customers + FirestoreSyncMappers.fromCustomerDoc(payload))
      "customer_product_prices" -> bundle.copy(customerPrices = bundle.customerPrices + FirestoreSyncMappers.fromCustomerPriceDoc(payload))
      "product_suppliers" -> bundle.copy(productSuppliers = bundle.productSuppliers + FirestoreSyncMappers.fromProductSupplierDoc(payload))
      "product_batches" -> bundle.copy(batches = bundle.batches + FirestoreSyncMappers.fromBatchDoc(payload))
      "stock_movements" -> bundle.copy(stockMovements = bundle.stockMovements + FirestoreSyncMappers.fromStockMovementDoc(payload))
      "purchase_invoices" -> bundle.copy(purchaseInvoices = bundle.purchaseInvoices + FirestoreSyncMappers.fromPurchaseInvoiceDoc(payload))
      "purchase_invoice_items" -> bundle.copy(purchaseInvoiceItems = bundle.purchaseInvoiceItems + FirestoreSyncMappers.fromPurchaseInvoiceItemDoc(payload))
      "sales_invoices" -> bundle.copy(salesInvoices = bundle.salesInvoices + FirestoreSyncMappers.fromSalesInvoiceDoc(payload))
      "sales_invoice_items" -> bundle.copy(salesInvoiceItems = bundle.salesInvoiceItems + FirestoreSyncMappers.fromSalesInvoiceItemDoc(payload))
      "subledger_entries" -> bundle.copy(subledgerEntries = bundle.subledgerEntries + FirestoreFinanceMappers.fromSubledgerDoc(payload))
      "payment_allocations" -> bundle.copy(paymentAllocations = bundle.paymentAllocations + FirestoreFinanceMappers.fromPaymentAllocationDoc(payload))
      "sales_returns" -> bundle.copy(salesReturns = bundle.salesReturns + FirestoreFinanceMappers.fromSalesReturnDoc(payload))
      "sales_return_items" -> bundle.copy(salesReturnItems = bundle.salesReturnItems + FirestoreFinanceMappers.fromSalesReturnItemDoc(payload))
      "purchase_returns" -> bundle.copy(purchaseReturns = bundle.purchaseReturns + FirestoreFinanceMappers.fromPurchaseReturnDoc(payload))
      "purchase_return_items" -> bundle.copy(purchaseReturnItems = bundle.purchaseReturnItems + FirestoreFinanceMappers.fromPurchaseReturnItemDoc(payload))
      "credit_debit_notes" -> bundle.copy(creditDebitNotes = bundle.creditDebitNotes + FirestoreFinanceMappers.fromCreditDebitNoteDoc(payload))
      "refund_records" -> bundle.copy(refundRecords = bundle.refundRecords + FirestoreFinanceMappers.fromRefundRecordDoc(payload))
      "expenses" -> bundle.copy(expenses = bundle.expenses + FirestoreFinanceMappers.fromExpenseDoc(payload))
      "payment_reminders" -> bundle.copy(paymentReminders = bundle.paymentReminders + FirestoreFinanceMappers.fromPaymentReminderDoc(payload))
      "payment_reminder_invoices" -> bundle.copy(paymentReminderInvoices = bundle.paymentReminderInvoices + FirestoreFinanceMappers.fromPaymentReminderInvoiceDoc(payload))
      "app_settings" -> bundle.copy(appSettings = bundle.appSettings + FirestoreFinanceMappers.fromAppSettingDoc(payload))
      "financial_audit_logs" -> bundle.copy(auditLogs = bundle.auditLogs + FirestoreFinanceMappers.fromAuditLogDoc(payload))
      "financial_invoice_baselines" -> bundle.copy(financialBaselines = bundle.financialBaselines + FirestoreFinanceMappers.fromFinancialBaselineDoc(payload))
      "financial_adjustment_events" -> bundle.copy(financialAdjustmentEvents = bundle.financialAdjustmentEvents + FirestoreFinanceMappers.fromFinancialAdjustmentEventDoc(payload))
      "financial_operations" -> bundle.copy(financialOperations = bundle.financialOperations + FirestoreFinanceMappers.fromFinancialOperationDoc(payload))
      else -> bundle
    }
  }
}
