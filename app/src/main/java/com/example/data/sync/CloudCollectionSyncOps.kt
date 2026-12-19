package com.example.data.sync

import com.example.data.local.IceTrackDatabase
import com.example.data.remote.FirestoreFinanceMappers
import com.example.data.remote.FirestoreSyncMappers
import com.example.service.StrictJson

internal data class LocalSyncRow(
  val localKey: String,
  val localId: Long,
  val cloudDocId: String,
  val displayLabel: String,
  val fields: Map<String, Any>,
  val contentHash: String,
  val localUpdatedAtMs: Long,
  val revisionVersion: Int,
  val txGroupId: String = "",
  val naturalUniqueKey: String? = null
)

internal class SyncCollectionSpec(
  val collectionName: String,
  val appendOnly: Boolean,
  val supportsDeletion: Boolean = false,
  val isFinancialAggregate: Boolean = false,
  val immutableUpdateKeys: Set<String>,
  val loadLocalRows: suspend (uid: String, db: IceTrackDatabase, nowMs: Long) -> List<LocalSyncRow>,
  val canUpdateRemote: (localFields: Map<String, Any>, remoteData: Map<String, Any?>) -> Boolean = { _, _ -> true },
  val extractRemoteRevision: (Map<String, Any?>) -> Int = { (it["revisionVersion"] as? Number)?.toInt() ?: 1 },
  val extractRemoteUpdatedAtMs: (Map<String, Any?>) -> Long = {
    (it["localUpdatedAtMs"] as? Number)?.toLong()
      ?: (it["localCreatedAtMs"] as? Number)?.toLong()
      ?: 0L
  },
  val extractNaturalUniqueKey: (Map<String, Any?>) -> String? = { null }
) {
  companion object {
    private val IMMUTABLE_IDENTITY_KEYS = setOf("globalSyncId", "originDeviceId")

    private fun sanitizedKey(raw: String): String =
      SyncIdentityGenerator.sanitizeDocId(raw)

    fun isFinancialCollection(collectionName: String): Boolean = collectionName in setOf(
      "purchase_invoices",
      "purchase_invoice_items",
      "sales_invoices",
      "sales_invoice_items",
      "product_batches",
      "stock_movements",
      "subledger_entries",
      "payment_allocations",
      "sales_returns",
      "sales_return_items",
      "purchase_returns",
      "purchase_return_items",
      "credit_debit_notes",
      "refund_records",
      "expenses",
      "financial_audit_logs",
      "financial_invoice_baselines",
      "financial_adjustment_events",
      "financial_operations"
    )

    fun buildAllSpecs(): List<SyncCollectionSpec> = listOf(
      SyncCollectionSpec(
        collectionName = "products",
        appendOnly = false,
        immutableUpdateKeys = setOf("userId", "localId", "localCreatedAtMs") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          val unitsByProduct = db.productUnitDao().getAllSync().associateBy { it.productId }
          db.productDao().getAllIncludingArchivedSync().map { p ->
            val (fields, hash) = FirestoreSyncMappers.toProductFields(uid, p, unitsByProduct[p.id], now)
            LocalSyncRow(
              localKey = p.id.toString(),
              localId = p.id,
              cloudDocId = p.id.toString(),
              displayLabel = "Product: ${p.name} (${p.sku})",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = (fields["localUpdatedAtMs"] as Number).toLong(),
              revisionVersion = 1,
              txGroupId = "master_product_${p.id}",
              naturalUniqueKey = p.sku.trim().lowercase().takeIf { it.isNotBlank() }?.let { "sku:$it" }
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val localUpd = (local["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteUpd = (remote["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          localUpd >= remoteUpd
        },
        extractNaturalUniqueKey = { (it["sku"] as? String)?.trim()?.lowercase()?.takeIf { s -> s.isNotBlank() }?.let { s -> "sku:$s" } }
      ),
      SyncCollectionSpec(
        collectionName = "suppliers",
        appendOnly = false,
        immutableUpdateKeys = setOf("userId", "localId", "localCreatedAtMs") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.supplierDao().getAllIncludingArchivedSync().map { s ->
            val (fields, hash) = FirestoreSyncMappers.toSupplierFields(uid, s, now)
            LocalSyncRow(
              localKey = s.id.toString(),
              localId = s.id,
              cloudDocId = s.id.toString(),
              displayLabel = "Supplier: ${s.name}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = (fields["localUpdatedAtMs"] as Number).toLong(),
              revisionVersion = 1,
              txGroupId = "master_supplier_${s.id}"
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val localUpd = (local["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteUpd = (remote["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          localUpd >= remoteUpd
        }
      ),
      SyncCollectionSpec(
        collectionName = "customers",
        appendOnly = false,
        immutableUpdateKeys = setOf("userId", "localId", "localCreatedAtMs") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.customerDao().getAllIncludingArchivedSync().map { c ->
            val (fields, hash) = FirestoreSyncMappers.toCustomerFields(uid, c, now)
            LocalSyncRow(
              localKey = c.id.toString(),
              localId = c.id,
              cloudDocId = c.id.toString(),
              displayLabel = "Customer: ${c.shopName}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = (fields["localUpdatedAtMs"] as Number).toLong(),
              revisionVersion = 1,
              txGroupId = "master_customer_${c.id}"
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val localUpd = (local["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteUpd = (remote["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          localUpd >= remoteUpd
        }
      ),
      SyncCollectionSpec(
        collectionName = "customer_product_prices",
        appendOnly = false,
        supportsDeletion = true,
        immutableUpdateKeys = setOf("userId", "localId", "customerLocalId", "productLocalId") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.customerProductPriceDao().getAllSync().map { cp ->
            val (fields, hash) = FirestoreSyncMappers.toCustomerPriceFields(uid, cp, now)
            LocalSyncRow(
              localKey = cp.id.toString(),
              localId = cp.id,
              cloudDocId = cp.id.toString(),
              displayLabel = "Customer Price #${cp.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = now,
              revisionVersion = 1,
              txGroupId = "master_customer_${cp.customerId}"
            )
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "product_suppliers",
        appendOnly = false,
        supportsDeletion = true,
        immutableUpdateKeys = setOf("userId", "localId", "productLocalId", "supplierLocalId") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.productSupplierDao().getAllSync().map { ps ->
            val (fields, hash) = FirestoreSyncMappers.toProductSupplierFields(uid, ps, now)
            LocalSyncRow(
              localKey = ps.id.toString(),
              localId = ps.id,
              cloudDocId = ps.id.toString(),
              displayLabel = "Product Supplier #${ps.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = now,
              revisionVersion = 1,
              txGroupId = "master_product_${ps.productId}"
            )
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "product_batches",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf("userId", "localId", "productLocalId", "purchaseInvoiceLocalId", "purchaseDateEpochMs", "localCreatedAtMs") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.productBatchDao().getAllBatchesSync().map { b ->
            val (fields, hash) = FirestoreSyncMappers.toBatchFields(uid, b, now)
            val txGroup = if (b.purchaseInvoiceId != null) "tx_pinv_${b.purchaseInvoiceId}" else "tx_batch_${b.id}"
            LocalSyncRow(
              localKey = b.id.toString(),
              localId = b.id,
              cloudDocId = b.id.toString(),
              displayLabel = "Batch ${b.batchNumber}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = (fields["localUpdatedAtMs"] as Number).toLong(),
              revisionVersion = 1,
              txGroupId = txGroup
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val localUpd = (local["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteUpd = (remote["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val sameProd = (local["productLocalId"] as? Number)?.toLong() == (remote["productLocalId"] as? Number)?.toLong()
          localUpd >= remoteUpd && sameProd
        }
      ),
      SyncCollectionSpec(
        collectionName = "stock_movements",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.stockMovementDao().getAllSync().map { m ->
            val (fields, hash) = FirestoreSyncMappers.toStockMovementFields(uid, m)
            val txGroup = when (m.referenceType) {
              "SALES_INVOICE", "SALES_INVOICE_EDIT", "SALES_INVOICE_EDIT_REVERSAL", "SALES_INVOICE_CANCEL" ->
                "tx_sinv_${m.referenceId}"
              "PURCHASE_INVOICE", "PURCHASE_INVOICE_EDIT", "PURCHASE_INVOICE_EDIT_REMOVAL", "PURCHASE_INVOICE_CANCEL" ->
                "tx_pinv_${m.referenceId}"
              "SALES_RETURN" -> "tx_sret_${m.referenceId}"
              "PURCHASE_RETURN" -> "tx_pret_${m.referenceId}"
              else -> "tx_stock_${m.id}"
            }
            LocalSyncRow(
              localKey = m.id.toString(),
              localId = m.id,
              cloudDocId = m.id.toString(),
              displayLabel = "Stock ${m.movementType.name} #${m.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = m.createdAt,
              revisionVersion = 1,
              txGroupId = txGroup
            )
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "purchase_invoices",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "invoiceNumber", "originalTotalAmountPaise",
          "originalInvoiceDateEpochMs", "localCreatedAtMs"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.purchaseInvoiceDao().getAllSync().map { inv ->
            val (fields, hash) = FirestoreSyncMappers.toPurchaseInvoiceFields(uid, inv)
            LocalSyncRow(
              localKey = inv.id.toString(),
              localId = inv.id,
              cloudDocId = inv.id.toString(),
              displayLabel = "Purchase ${inv.invoiceNumber}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = (fields["localUpdatedAtMs"] as Number).toLong(),
              revisionVersion = inv.revisionVersion,
              txGroupId = "tx_pinv_${inv.id}",
              naturalUniqueKey = inv.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
                ?: "pinv:${inv.invoiceNumber.trim().lowercase()}"
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val localRev = (local["revisionVersion"] as? Number)?.toInt() ?: 1
          val remoteRev = (remote["revisionVersion"] as? Number)?.toInt() ?: 1
          val localUpd = (local["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteUpd = (remote["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteStatus = remote["invoiceStatus"] as? String
          val localStatus = local["invoiceStatus"] as? String
          localRev >= remoteRev && localUpd >= remoteUpd && (remoteStatus != "CANCELLED" || localStatus == "CANCELLED")
        },
        extractNaturalUniqueKey = { data ->
          (data["idempotencyKey"] as? String)?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            ?: (data["invoiceNumber"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { "pinv:$it" }
        }
      ),
      SyncCollectionSpec(
        collectionName = "purchase_invoice_items",
        appendOnly = false,
        supportsDeletion = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf("userId", "localId", "purchaseInvoiceLocalId") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.purchaseInvoiceItemDao().getAllItemsSync().map { item ->
            val (fields, hash) = FirestoreSyncMappers.toPurchaseInvoiceItemFields(uid, item, now)
            LocalSyncRow(
              localKey = item.id.toString(),
              localId = item.id,
              cloudDocId = item.id.toString(),
              displayLabel = "Purchase Item #${item.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = now,
              revisionVersion = 1,
              txGroupId = "tx_pinv_${item.purchaseInvoiceId}"
            )
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "sales_invoices",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "invoiceNumber", "originalTotalAmountPaise",
          "originalInvoiceDateEpochMs", "localCreatedAtMs"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.salesInvoiceDao().getAllSync().map { inv ->
            val (fields, hash) = FirestoreSyncMappers.toSalesInvoiceFields(uid, inv)
            LocalSyncRow(
              localKey = inv.id.toString(),
              localId = inv.id,
              cloudDocId = inv.id.toString(),
              displayLabel = "Sales ${inv.invoiceNumber}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = (fields["localUpdatedAtMs"] as Number).toLong(),
              revisionVersion = inv.revisionVersion,
              txGroupId = "tx_sinv_${inv.id}",
              naturalUniqueKey = inv.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
                ?: "sinv:${inv.invoiceNumber.trim().lowercase()}"
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val localRev = (local["revisionVersion"] as? Number)?.toInt() ?: 1
          val remoteRev = (remote["revisionVersion"] as? Number)?.toInt() ?: 1
          val localUpd = (local["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteUpd = (remote["localUpdatedAtMs"] as? Number)?.toLong() ?: 0L
          val remoteStatus = remote["invoiceStatus"] as? String
          val localStatus = local["invoiceStatus"] as? String
          localRev >= remoteRev && localUpd >= remoteUpd && (remoteStatus != "CANCELLED" || localStatus == "CANCELLED")
        },
        extractNaturalUniqueKey = { data ->
          (data["idempotencyKey"] as? String)?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            ?: (data["invoiceNumber"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { "sinv:$it" }
        }
      ),
      SyncCollectionSpec(
        collectionName = "sales_invoice_items",
        appendOnly = false,
        supportsDeletion = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf("userId", "localId", "salesInvoiceLocalId") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.salesInvoiceItemDao().getAllItemsSync().map { item ->
            val (fields, hash) = FirestoreSyncMappers.toSalesInvoiceItemFields(uid, item, now)
            LocalSyncRow(
              localKey = item.id.toString(),
              localId = item.id,
              cloudDocId = item.id.toString(),
              displayLabel = "Sales Item #${item.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = now,
              revisionVersion = 1,
              txGroupId = "tx_sinv_${item.salesInvoiceId}"
            )
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "subledger_entries",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "partyType", "partyLocalId", "entryType",
          "referenceType", "referenceId", "debitPaise", "creditPaise",
          "entryDateEpochMs", "notes", "operationRef", "localCreatedAtMs"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.subledgerDao().getAllEntriesSync().map { s ->
            val (fields, hash) = FirestoreFinanceMappers.toSubledgerFields(uid, s)
            val txGroup = when (s.referenceType) {
              "SALES_INVOICE", "SALES_INVOICE_EDIT", "SALES_INVOICE_CANCEL" -> "tx_sinv_${s.referenceId}"
              "PURCHASE_INVOICE", "PURCHASE_INVOICE_EDIT", "PURCHASE_INVOICE_CANCEL" -> "tx_pinv_${s.referenceId}"
              "SALES_RETURN" -> "tx_sret_${s.referenceId}"
              "PURCHASE_RETURN" -> "tx_pret_${s.referenceId}"
              else -> "tx_ledger_${s.id}"
            }
            LocalSyncRow(
              localKey = s.id.toString(),
              localId = s.id,
              cloudDocId = s.id.toString(),
              displayLabel = "Ledger ${s.entryType.name} #${s.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = s.reversedAt ?: s.createdAt,
              revisionVersion = if (s.isReversed) 2 else 1,
              txGroupId = txGroup
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val remoteRev = (remote["reversed"] as? Boolean) ?: false
          val localRev = (local["reversed"] as? Boolean) ?: false
          !remoteRev && localRev
        },
        extractRemoteRevision = { if ((it["reversed"] as? Boolean) == true) 2 else 1 }
      ),
      SyncCollectionSpec(
        collectionName = "payment_allocations",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "paymentLocalId", "partyType", "partyLocalId",
          "allocationType", "invoiceLocalId", "allocatedAmountPaise",
          "allocatedAtEpochMs", "notes", "fromAdvanceConsumption"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.paymentAllocationDao().getAllSync().map { a ->
            val (fields, hash) = FirestoreFinanceMappers.toPaymentAllocationFields(uid, a)
            LocalSyncRow(
              localKey = a.id.toString(),
              localId = a.id,
              cloudDocId = a.id.toString(),
              displayLabel = "Allocation #${a.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = a.reversedAt ?: a.allocatedAt,
              revisionVersion = if (a.isReversed) 2 else 1,
              txGroupId = "tx_ledger_${a.paymentId}"
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val remoteRev = (remote["reversed"] as? Boolean) ?: false
          val localRev = (local["reversed"] as? Boolean) ?: false
          !remoteRev && localRev
        },
        extractRemoteRevision = { if ((it["reversed"] as? Boolean) == true) 2 else 1 }
      ),
      SyncCollectionSpec(
        collectionName = "sales_returns",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.salesReturnDao().getAllSync().map { r ->
            val (fields, hash) = FirestoreFinanceMappers.toSalesReturnFields(uid, r)
            LocalSyncRow(
              localKey = r.id.toString(),
              localId = r.id,
              cloudDocId = r.id.toString(),
              displayLabel = "Sales Return ${r.returnNumber}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = r.createdAt,
              revisionVersion = 1,
              txGroupId = "tx_sret_${r.id}",
              naturalUniqueKey = r.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
                ?: "sret:${r.returnNumber.trim().lowercase()}"
            )
          }
        },
        extractNaturalUniqueKey = { data ->
          (data["idempotencyKey"] as? String)?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            ?: (data["returnNumber"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { "sret:$it" }
        }
      ),
      SyncCollectionSpec(
        collectionName = "sales_return_items",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.salesReturnDao().getAllItemsSync().map { item ->
            val (fields, hash) = FirestoreFinanceMappers.toSalesReturnItemFields(uid, item)
            LocalSyncRow(item.id.toString(), item.id, item.id.toString(), "Sales Return Item #${item.id}", fields, hash, 0L, 1, "tx_sret_${item.salesReturnId}")
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "purchase_returns",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.purchaseReturnDao().getAllSync().map { r ->
            val (fields, hash) = FirestoreFinanceMappers.toPurchaseReturnFields(uid, r)
            LocalSyncRow(
              localKey = r.id.toString(),
              localId = r.id,
              cloudDocId = r.id.toString(),
              displayLabel = "Purchase Return ${r.returnNumber}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = r.createdAt,
              revisionVersion = 1,
              txGroupId = "tx_pret_${r.id}",
              naturalUniqueKey = r.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
                ?: "pret:${r.returnNumber.trim().lowercase()}"
            )
          }
        },
        extractNaturalUniqueKey = { data ->
          (data["idempotencyKey"] as? String)?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            ?: (data["returnNumber"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { "pret:$it" }
        }
      ),
      SyncCollectionSpec(
        collectionName = "purchase_return_items",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.purchaseReturnDao().getAllItemsSync().map { item ->
            val (fields, hash) = FirestoreFinanceMappers.toPurchaseReturnItemFields(uid, item)
            LocalSyncRow(item.id.toString(), item.id, item.id.toString(), "Purchase Return Item #${item.id}", fields, hash, 0L, 1, "tx_pret_${item.purchaseReturnId}")
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "credit_debit_notes",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "noteNumber", "noteType", "partyType", "partyLocalId",
          "linkedInvoiceLocalId", "linkedReturnLocalId", "amountPaise", "issueDateEpochMs",
          "reason", "idempotencyKey", "localCreatedAtMs"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.creditDebitNoteDao().getAllSync().map { n ->
            val (fields, hash) = FirestoreFinanceMappers.toCreditDebitNoteFields(uid, n)
            val txGroup = when {
              n.linkedReturnId != null && n.partyType.name == "CUSTOMER" -> "tx_sret_${n.linkedReturnId}"
              n.linkedReturnId != null && n.partyType.name == "SUPPLIER" -> "tx_pret_${n.linkedReturnId}"
              n.linkedInvoiceId != null && n.partyType.name == "CUSTOMER" -> "tx_sinv_${n.linkedInvoiceId}"
              n.linkedInvoiceId != null && n.partyType.name == "SUPPLIER" -> "tx_pinv_${n.linkedInvoiceId}"
              else -> "tx_note_${n.id}"
            }
            LocalSyncRow(
              localKey = n.id.toString(),
              localId = n.id,
              cloudDocId = n.id.toString(),
              displayLabel = "Note ${n.noteNumber}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = n.updatedAt,
              revisionVersion = 1,
              txGroupId = txGroup,
              naturalUniqueKey = n.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
                ?: "note:${n.noteNumber.trim().lowercase()}"
            )
          }
        },
        canUpdateRemote = { _, remote ->
          val st = remote["status"] as? String
          st == "OPEN" || st == "APPLIED"
        },
        extractNaturalUniqueKey = { data ->
          (data["idempotencyKey"] as? String)?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            ?: (data["noteNumber"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { "note:$it" }
        }
      ),
      SyncCollectionSpec(
        collectionName = "refund_records",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "partyType", "partyLocalId", "sourceType", "sourceId",
          "amountPaise", "reason", "recordedAtEpochMs", "idempotencyKey"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.refundRecordDao().getAllSync().map { r ->
            val (fields, hash) = FirestoreFinanceMappers.toRefundRecordFields(uid, r)
            val txGroup = when (r.sourceType.name) {
              "SALES_RETURN" -> "tx_sret_${r.sourceId}"
              "PURCHASE_RETURN" -> "tx_pret_${r.sourceId}"
              "INVOICE_EDIT_EXCESS", "INVOICE_CANCEL" ->
                if (r.partyType.name == "CUSTOMER") "tx_sinv_${r.sourceId}" else "tx_pinv_${r.sourceId}"
              "CREDIT_DEBIT_NOTE" -> "tx_note_${r.sourceId}"
              else -> "tx_refund_${r.id}"
            }
            LocalSyncRow(
              localKey = r.id.toString(),
              localId = r.id,
              cloudDocId = r.id.toString(),
              displayLabel = "Refund #${r.id} (${r.executionStatus.name})",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = r.executedAt ?: r.recordedAt,
              revisionVersion = if (r.executionStatus.name == "PAYOUT_EXECUTED") 2 else 1,
              txGroupId = txGroup,
              naturalUniqueKey = r.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            )
          }
        },
        canUpdateRemote = { local, remote ->
          val rStatus = remote["executionStatus"] as? String
          val lStatus = local["executionStatus"] as? String
          rStatus == "RECORDED_PENDING_PAYOUT" && lStatus == "PAYOUT_EXECUTED"
        },
        extractRemoteRevision = { if ((it["executionStatus"] as? String) == "PAYOUT_EXECUTED") 2 else 1 },
        extractNaturalUniqueKey = { (it["idempotencyKey"] as? String)?.takeIf { k -> k.isNotBlank() }?.let { k -> "idem:$k" } }
      ),
      SyncCollectionSpec(
        collectionName = "financial_audit_logs",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.financialAuditLogDao().getAllSync().map { a ->
            val (fields, hash) = FirestoreFinanceMappers.toAuditLogFields(uid, a)
            val txGroup = when (a.entityType) {
              "SALES_INVOICE" -> "tx_sinv_${a.entityId}"
              "PURCHASE_INVOICE" -> "tx_pinv_${a.entityId}"
              "SALES_RETURN" -> "tx_sret_${a.entityId}"
              "PURCHASE_RETURN" -> "tx_pret_${a.entityId}"
              "SUBLEDGER_ENTRY", "PAYMENT", "PAYMENT_ALLOCATION" -> "tx_ledger_${a.entityId}"
              "CREDIT_DEBIT_NOTE" -> "tx_note_${a.entityId}"
              "REFUND_RECORD" -> "tx_refund_${a.entityId}"
              "EXPENSE" -> "tx_expense_${a.entityId}"
              "PRODUCT" -> "master_product_${a.entityId}"
              "SUPPLIER" -> "master_supplier_${a.entityId}"
              "CUSTOMER" -> "master_customer_${a.entityId}"
              "PRODUCT_BATCH" -> "tx_batch_${a.entityId}"
              else -> "tx_audit_${a.id}"
            }
            LocalSyncRow(a.id.toString(), a.id, a.id.toString(), "Audit #${a.id} (${a.operationType.name})", fields, hash, a.createdAt, 1, txGroup)
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "expenses",
        appendOnly = false,
        isFinancialAggregate = true,
        immutableUpdateKeys = setOf(
          "userId", "localId", "category", "amountPaise", "expenseDateEpochMs",
          "paymentMethod", "referenceNumber", "notes", "idempotencyKey", "localCreatedAtMs"
        ) + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.expenseDao().getAllIncludingDeletedSync().map { e ->
            val (fields, hash) = FirestoreFinanceMappers.toExpenseFields(uid, e)
            LocalSyncRow(
              localKey = e.id.toString(),
              localId = e.id,
              cloudDocId = e.id.toString(),
              displayLabel = "Expense ${e.category.name} #${e.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = e.deletedAt ?: e.createdAt,
              revisionVersion = if (e.deletedAt != null) 2 else 1,
              txGroupId = "tx_expense_${e.id}",
              naturalUniqueKey = e.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            )
          }
        },
        canUpdateRemote = { local, remote ->
          remote["deletedAtEpochMs"] == null && local["deletedAtEpochMs"] != null
        },
        extractRemoteRevision = { if (it["deletedAtEpochMs"] != null) 2 else 1 },
        extractNaturalUniqueKey = { (it["idempotencyKey"] as? String)?.takeIf { k -> k.isNotBlank() }?.let { k -> "idem:$k" } }
      ),
      SyncCollectionSpec(
        collectionName = "payment_reminders",
        appendOnly = false,
        immutableUpdateKeys = setOf("userId", "localId", "localCreatedAtMs") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, _ ->
          db.customerPaymentReminderDao().getAllRemindersSync().map { r ->
            val (fields, hash) = FirestoreFinanceMappers.toPaymentReminderFields(uid, r)
            LocalSyncRow(
              localKey = r.id.toString(),
              localId = r.id,
              cloudDocId = r.id.toString(),
              displayLabel = "Reminder #${r.id} (${r.status.name})",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = r.updatedAt,
              revisionVersion = 1,
              txGroupId = "tx_rem_${r.id}"
            )
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "payment_reminder_invoices",
        appendOnly = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.customerPaymentReminderDao().getAllReminderInvoicesSync().map { item ->
            val (fields, hash) = FirestoreFinanceMappers.toPaymentReminderInvoiceFields(uid, item)
            LocalSyncRow(item.id.toString(), item.id, item.id.toString(), "Reminder Invoice #${item.id}", fields, hash, 0L, 1, "tx_rem_${item.reminderId}")
          }
        }
      ),
      SyncCollectionSpec(
        collectionName = "app_settings",
        appendOnly = false,
        immutableUpdateKeys = setOf("userId", "settingKey") + IMMUTABLE_IDENTITY_KEYS,
        loadLocalRows = { uid, db, now ->
          db.appSettingDao().getAllSync().map { s ->
            val (fields, hash) = FirestoreFinanceMappers.toAppSettingFields(uid, s, now)
            LocalSyncRow(
              localKey = s.key,
              localId = 0L,
              cloudDocId = sanitizedKey(s.key),
              displayLabel = "Setting: ${s.key}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = now,
              revisionVersion = 1,
              txGroupId = "settings_${sanitizedKey(s.key)}",
              naturalUniqueKey = "setting:${s.key}"
            )
          }
        },
        extractNaturalUniqueKey = { (it["settingKey"] as? String)?.let { k -> "setting:$k" } }
      ),
      SyncCollectionSpec(
        collectionName = "financial_invoice_baselines",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.financialInvoiceBaselineDao().getAllSync().map { b ->
            val (fields, hash) = FirestoreFinanceMappers.toFinancialBaselineFields(uid, b)
            val txGroup = if (b.invoiceType == "SALES") "tx_sinv_${b.invoiceId}" else "tx_pinv_${b.invoiceId}"
            LocalSyncRow(
              localKey = b.id.toString(),
              localId = b.id,
              cloudDocId = b.id.toString(),
              displayLabel = "Baseline ${b.invoiceNumberSnapshot}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = b.createdAt,
              revisionVersion = 1,
              txGroupId = txGroup,
              naturalUniqueKey = "baseline:${b.invoiceType}:${b.invoiceNumberSnapshot.trim().lowercase()}"
            )
          }
        },
        extractNaturalUniqueKey = { data ->
          val t = data["invoiceType"] as? String
          val num = (data["invoiceNumberSnapshot"] as? String)?.trim()?.lowercase()
          if (!t.isNullOrBlank() && !num.isNullOrBlank()) "baseline:$t:$num" else null
        }
      ),
      SyncCollectionSpec(
        collectionName = "financial_adjustment_events",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.financialAdjustmentEventDao().getAllSync().map { ev ->
            val (fields, hash) = FirestoreFinanceMappers.toFinancialAdjustmentEventFields(uid, ev)
            val txGroup = when (ev.sourceEntityType) {
              "SALES_INVOICE" -> "tx_sinv_${ev.sourceEntityId}"
              "PURCHASE_INVOICE" -> "tx_pinv_${ev.sourceEntityId}"
              "SALES_RETURN" -> "tx_sret_${ev.sourceEntityId}"
              "PURCHASE_RETURN" -> "tx_pret_${ev.sourceEntityId}"
              "SUBLEDGER_ENTRY", "PAYMENT", "SUBLEDGER_PAYMENT" -> "tx_ledger_${ev.sourceEntityId}"
              "CREDIT_DEBIT_NOTE" -> "tx_note_${ev.sourceEntityId}"
              else -> "tx_adj_${ev.id}"
            }
            LocalSyncRow(
              localKey = ev.id.toString(),
              localId = ev.id,
              cloudDocId = ev.id.toString(),
              displayLabel = "Event ${ev.eventType.name} #${ev.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = ev.createdAt,
              revisionVersion = 1,
              txGroupId = txGroup,
              naturalUniqueKey = ev.idempotencyKey?.takeIf { it.isNotBlank() }?.let { "idem:$it" }
            )
          }
        },
        extractNaturalUniqueKey = { (it["idempotencyKey"] as? String)?.takeIf { k -> k.isNotBlank() }?.let { k -> "idem:$k" } }
      ),
      SyncCollectionSpec(
        collectionName = "financial_operations",
        appendOnly = true,
        isFinancialAggregate = true,
        immutableUpdateKeys = emptySet(),
        loadLocalRows = { uid, db, _ ->
          db.financialOperationDao().getAllSync().map { op ->
            val (fields, hash) = FirestoreFinanceMappers.toFinancialOperationFields(uid, op)
            val txGroup = when (op.resultEntityType) {
              "SALES_INVOICE" -> "tx_sinv_${op.resultEntityId}"
              "PURCHASE_INVOICE" -> "tx_pinv_${op.resultEntityId}"
              "SALES_RETURN" -> "tx_sret_${op.resultEntityId}"
              "PURCHASE_RETURN" -> "tx_pret_${op.resultEntityId}"
              "SUBLEDGER_ENTRY", "PAYMENT", "SUBLEDGER_PAYMENT", "SUBLEDGER_PAYMENT_REVERSAL" -> "tx_ledger_${op.resultEntityId}"
              "CREDIT_DEBIT_NOTE" -> "tx_note_${op.resultEntityId}"
              "REFUND_RECORD" -> "tx_refund_${op.resultEntityId}"
              "EXPENSE" -> "tx_expense_${op.resultEntityId}"
              else -> "tx_op_${op.id}"
            }
            LocalSyncRow(
              localKey = op.id.toString(),
              localId = op.id,
              cloudDocId = op.id.toString(),
              displayLabel = "Op ${op.operationScope.name} #${op.id}",
              fields = fields,
              contentHash = hash,
              localUpdatedAtMs = op.createdAt,
              revisionVersion = 1,
              txGroupId = txGroup,
              naturalUniqueKey = "finop:${op.operationScope.name}:${op.idempotencyKey}"
            )
          }
        },
        extractNaturalUniqueKey = { data ->
          val scope = data["operationScope"] as? String
          val key = data["idempotencyKey"] as? String
          if (!scope.isNullOrBlank() && !key.isNullOrBlank()) "finop:$scope:$key" else null
        }
      )
    )

    fun serializeRemotePayloadForConflict(data: Map<String, Any?>): String {
      val jsonSafe = linkedMapOf<String, Any?>()
      for ((k, v) in data) {
        if (k != "createdAt" && k != "updatedAt") {
          jsonSafe[k] = v
        }
      }
      return StrictJson.stringify(jsonSafe, indent = 0)
    }

    fun parseRemotePayloadForConflict(json: String): Map<String, Any?> =
      StrictJson.parseObject(json)
  }
}
