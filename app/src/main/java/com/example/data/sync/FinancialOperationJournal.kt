package com.example.data.sync

import com.example.data.local.IceTrackDatabase
import com.example.service.StrictJson

/**
 * Durable financial operation journal recorder wired into business repositories so every
 * atomic financial mutation (Sale+Batch+Stock+Ledger+Baseline+Audit, Payment+Allocations+Invoice,
 * Purchase+Batches, Returns+Notes+Refunds+Stock, Invoice Edits/Cancellations) records its exact
 * cross-table operation boundary in `sync_operation_journal` using a globally unique `operationId`.
 */
interface FinancialOperationJournalRecorder {
  suspend fun recordFinancialOperation(
    operationScope: String,
    members: List<Pair<String, String>>,
    occurredAtMs: Long = System.currentTimeMillis()
  ): String
}

class RoomFinancialOperationJournalRecorder(
  private val syncDb: IceTrackSyncDatabase,
  private val ownerUid: String,
  private val deviceIdProvider: suspend () -> String
) : FinancialOperationJournalRecorder {

  override suspend fun recordFinancialOperation(
    operationScope: String,
    members: List<Pair<String, String>>,
    occurredAtMs: Long
  ): String {
    val distinctMembers = members
      .map { (entity, key) -> entity.trim() to key.trim() }
      .filter { (e, k) -> e.isNotBlank() && k.isNotBlank() }
      .distinct()
    if (distinctMembers.isEmpty()) return ""

    val deviceId = deviceIdProvider()
    val operationId = SyncIdentityGenerator.newOperationId(deviceId, operationScope)
    val encodedMembers = StrictJson.stringify(
      mapOf("members" to distinctMembers.map { "${it.first}:${it.second}" }),
      indent = 0
    )
    syncDb.syncOperationJournalDao().upsert(
      SyncOperationJournalEntity(
        ownerUid = ownerUid,
        operationId = operationId,
        originDeviceId = deviceId,
        operationScope = operationScope,
        memberKeysJson = encodedMembers,
        expectedMemberCount = distinctMembers.size,
        status = "PENDING",
        createdAtMs = occurredAtMs,
        updatedAtMs = occurredAtMs
      )
    )
    return operationId
  }
}

/**
 * Resolves unified, globally unique financial operation boundaries (`txGroupId`) across:
 *  1. Durable `sync_operation_journal` records written at financial transaction commit time, AND
 *  2. Crash-recovery FK unification when a crash occurs between Room commit and journal write
 *     (uniting Sale ↔ deducted ProductBatch, Payment ↔ PaymentAllocation ↔ Invoice, and
 *     Return ↔ Note ↔ Refund ↔ Subledger ↔ ProductBatch into a single atomic group!).
 *
 * Also validates receiver-side financial completeness before applying pulled operations to Room
 * so partial financial operations are NEVER applied on another device.
 */
object CloudOperationBoundaryResolver {

  data class ResolvedBoundaries(
    val globalTxGroupByRecordKey: Map<String, String>,
    val activeJournalOperationIds: Set<String>,
    val localOperationKeysByTxGroup: Map<String, List<String>> = emptyMap()
  )

  fun parseJournalMemberKeys(memberKeysJson: String): List<String> {
    val parsed = runCatching { StrictJson.parseObject(memberKeysJson) }.getOrNull() ?: return emptyList()
    val rawList = parsed["members"] as? List<*> ?: return emptyList()
    return rawList.mapNotNull { (it as? String)?.takeIf { s -> s.contains(":") } }
  }

  /**
   * Unifies dirty records into complete, globally unique atomic financial operation groups:
   *  - Applies all uncommitted `sync_operation_journal` boundaries first.
   *  - Connects cross-aggregate Sale↔Batch, Payment↔Invoice, Return↔Batch/Note/Refund links
   *    present in Room V6 so NO Sale-Batch or Payment-Invoice split can occur even after a crash.
   *  - Uses Union-Find so overlapping dirty financial mutations (e.g. two un-synced sales touching
   *    the same ProductBatch) merge into one consistent atomic batch with a single global `txGroupId`.
   *  - Persists synthesized recovery journal entries durably so subsequent retries keep identical IDs.
   */
  suspend fun resolveUnifiedGlobalTxGroups(
    uid: String,
    deviceId: String,
    localDb: IceTrackDatabase,
    syncDb: IceTrackSyncDatabase,
    dirtyRecordKeys: Set<String>,
    baseLocalTxGroupByRecordKey: Map<String, String>,
    existingStateByRecordKey: Map<String, SyncRecordStateEntity>,
    nowMs: Long
  ): ResolvedBoundaries {
    if (dirtyRecordKeys.isEmpty()) {
      return ResolvedBoundaries(emptyMap(), emptySet())
    }

    val parent = mutableMapOf<String, String>()
    fun find(x: String): String {
      var cur = x
      while (parent[cur] != null && parent[cur] != cur) {
        cur = parent[cur]!!
      }
      var node = x
      while (parent[node] != null && parent[node] != cur) {
        val next = parent[node]!!
        parent[node] = cur
        node = next
      }
      return cur
    }
    fun union(a: String, b: String) {
      if (a !in dirtyRecordKeys || b !in dirtyRecordKeys) return
      parent.putIfAbsent(a, a)
      parent.putIfAbsent(b, b)
      val ra = find(a)
      val rb = find(b)
      if (ra != rb) parent[rb] = ra
    }

    dirtyRecordKeys.forEach { parent[it] = it }

    // 1a. Apply durable IN-TRANSACTION operation boundaries committed atomically inside business DB
    val preferredGlobalIdByRoot = mutableMapOf<String, String>()
    val activeJournalIds = mutableSetOf<String>()
    val localOpAnchors = mutableListOf<Pair<String, String>>() // (memberKey, operationKey)

    val localBoundaryEntries = runCatching {
      localDb.operationBoundaryJournalDao().getPendingSync()
    }.getOrDefault(emptyList())
    for (entry in localBoundaryEntries) {
      val members = parseJournalMemberKeys(entry.memberKeysJson).filter { it in dirtyRecordKeys }
      if (members.isEmpty()) continue
      val first = members.first()
      for (i in 1 until members.size) {
        union(first, members[i])
      }
      preferredGlobalIdByRoot.putIfAbsent(
        find(first),
        SyncIdentityGenerator.globalTxGroupId(deviceId, entry.operationKey)
      )
      localOpAnchors.add(first to entry.operationKey)
    }

    // 1b. Apply any legacy/external sync_operation_journal records written via FinancialOperationJournalRecorder
    val uncommittedJournals = syncDb.syncOperationJournalDao().getUncommittedSync(uid)
    for (entry in uncommittedJournals) {
      val members = parseJournalMemberKeys(entry.memberKeysJson).filter { it in dirtyRecordKeys }
      if (members.isEmpty()) continue
      activeJournalIds.add(entry.operationId)
      val first = members.first()
      for (i in 1 until members.size) {
        union(first, members[i])
      }
      preferredGlobalIdByRoot.putIfAbsent(find(first), SyncIdentityGenerator.globalTxGroupId(entry.originDeviceId.ifBlank { deviceId }, entry.operationId))
    }

    // 2. Group dirty records that already share the same base local txGroupId (e.g. invoice + items + ledger)
    val byBaseGroup = dirtyRecordKeys.groupBy { key ->
      val prevGlobal = existingStateByRecordKey[key]?.txGroupId?.takeIf { it.startsWith("g_") }
      prevGlobal ?: baseLocalTxGroupByRecordKey[key].orEmpty().ifBlank { key }
    }
    for ((groupKey, members) in byBaseGroup) {
      if (members.size > 1) {
        val first = members.first()
        for (i in 1 until members.size) {
          union(first, members[i])
        }
      }
      if (groupKey.startsWith("g_") && members.isNotEmpty()) {
        preferredGlobalIdByRoot.putIfAbsent(find(members.first()), groupKey)
      }
    }

    // 3. Crash-safe cross-entity FK boundary unification for Sale↔Batch, Return↔Batch, Purchase↔Batch
    val hasDirtyBatch = dirtyRecordKeys.any { it.startsWith("product_batches:") }
    val hasDirtyStockMovement = dirtyRecordKeys.any { it.startsWith("stock_movements:") }
    if (hasDirtyBatch || hasDirtyStockMovement) {
      val movements = localDb.stockMovementDao().getAllSync()
      for (m in movements) {
        val movKey = "stock_movements:${m.id}"
        val batchKey = m.batchId?.takeIf { it > 0L }?.let { "product_batches:$it" }
        val refKey = when (m.referenceType) {
          "SALES_INVOICE", "SALES_INVOICE_EDIT", "SALES_INVOICE_EDIT_REVERSAL", "SALES_INVOICE_CANCEL" ->
            m.referenceId?.takeIf { it > 0L }?.let { "sales_invoices:$it" }
          "PURCHASE_INVOICE", "PURCHASE_INVOICE_EDIT", "PURCHASE_INVOICE_EDIT_REMOVAL", "PURCHASE_INVOICE_CANCEL" ->
            m.referenceId?.takeIf { it > 0L }?.let { "purchase_invoices:$it" }
          "SALES_RETURN" -> m.referenceId?.takeIf { it > 0L }?.let { "sales_returns:$it" }
          "PURCHASE_RETURN" -> m.referenceId?.takeIf { it > 0L }?.let { "purchase_returns:$it" }
          else -> null
        }
        // Only link movement + batch + transaction when the movement itself OR both endpoints are dirty!
        if (movKey in dirtyRecordKeys) {
          if (batchKey != null && batchKey in dirtyRecordKeys) union(movKey, batchKey)
          if (refKey != null && refKey in dirtyRecordKeys) union(movKey, refKey)
        }
        if (batchKey != null && refKey != null && movKey in dirtyRecordKeys && batchKey in dirtyRecordKeys && refKey in dirtyRecordKeys) {
          union(batchKey, refKey)
        }
      }
    }

    // 4. Crash-safe cross-entity FK boundary unification for Payment↔Allocation↔Invoice
    val hasDirtyAllocation = dirtyRecordKeys.any { it.startsWith("payment_allocations:") }
    val hasDirtySubledger = dirtyRecordKeys.any { it.startsWith("subledger_entries:") }
    if (hasDirtyAllocation || hasDirtySubledger) {
      val allocations = localDb.paymentAllocationDao().getAllSync()
      for (a in allocations) {
        val allocKey = "payment_allocations:${a.id}"
        val payKey = "subledger_entries:${a.paymentId}"
        val invKey = a.invoiceId?.takeIf { it > 0L }?.let { invId ->
          if (a.partyType.name == "CUSTOMER") "sales_invoices:$invId" else "purchase_invoices:$invId"
        }
        if (allocKey in dirtyRecordKeys) {
          if (payKey in dirtyRecordKeys) union(allocKey, payKey)
          if (invKey != null && invKey in dirtyRecordKeys) union(allocKey, invKey)
        }
        if (payKey in dirtyRecordKeys && invKey != null && invKey in dirtyRecordKeys && allocKey in dirtyRecordKeys) {
          union(payKey, invKey)
        }
      }
    }

    // 5. Re-anchor preferred global IDs after all unions complete
    val finalPreferredByRoot = mutableMapOf<String, String>()
    for ((oldRoot, gid) in preferredGlobalIdByRoot) {
      finalPreferredByRoot.putIfAbsent(find(oldRoot), gid)
    }

    // 6. Assign deterministic globally unique txGroupId per connected component & durably journal multi-record financial groups
    val components = dirtyRecordKeys.groupBy { find(it) }
    val result = mutableMapOf<String, String>()
    val recoveryJournalsToPersist = mutableListOf<SyncOperationJournalEntity>()

    for ((root, members) in components) {
      val sortedMembers = members.sorted()
      val chosenGlobalId = finalPreferredByRoot[root] ?: run {
        // Pick deterministic primary financial anchor in priority order so retries yield the exact same global txGroupId
        val primaryKey = sortedMembers.firstOrNull {
          it.startsWith("sales_invoices:") ||
            it.startsWith("purchase_invoices:") ||
            it.startsWith("sales_returns:") ||
            it.startsWith("purchase_returns:") ||
            it.startsWith("subledger_entries:")
        } ?: sortedMembers.first()
        val existingOriginDev = existingStateByRecordKey[primaryKey]?.originDeviceId?.ifBlank { deviceId } ?: deviceId
        val baseGroup = baseLocalTxGroupByRecordKey[primaryKey]?.ifBlank { primaryKey } ?: primaryKey
        SyncIdentityGenerator.globalTxGroupId(existingOriginDev, baseGroup)
      }

      for (m in sortedMembers) {
        result[m] = chosenGlobalId
      }

      // Persist durable recovery journal entry for multi-record financial boundaries not yet journaled
      if (sortedMembers.size > 1 && chosenGlobalId !in activeJournalIds) {
        val encoded = StrictJson.stringify(mapOf("members" to sortedMembers), indent = 0)
        recoveryJournalsToPersist.add(
          SyncOperationJournalEntity(
            ownerUid = uid,
            operationId = chosenGlobalId,
            originDeviceId = deviceId,
            operationScope = "RECOVERED_FINANCIAL_BOUNDARY",
            memberKeysJson = encoded,
            expectedMemberCount = sortedMembers.size,
            status = "STAGED",
            createdAtMs = nowMs,
            updatedAtMs = nowMs
          )
        )
        activeJournalIds.add(chosenGlobalId)
      }
    }

    if (recoveryJournalsToPersist.isNotEmpty()) {
      syncDb.syncOperationJournalDao().upsertAll(recoveryJournalsToPersist)
    }

    val localOpKeysByTxGroup = mutableMapOf<String, MutableSet<String>>()
    for ((anchorMember, opKey) in localOpAnchors) {
      val txGroup = result[anchorMember] ?: continue
      localOpKeysByTxGroup.getOrPut(txGroup) { linkedSetOf() }.add(opKey)
    }

    return ResolvedBoundaries(
      globalTxGroupByRecordKey = result,
      activeJournalOperationIds = activeJournalIds,
      localOperationKeysByTxGroup = localOpKeysByTxGroup.mapValues { it.value.toList() }
    )
  }

  /**
   * Receiver-side financial completeness validation: verifies that no pulled financial child record
   * (invoice item, return item, payment allocation, stock movement referencing an invoice/return)
   * is applied without its parent header existing either in the same pulled bundle OR already in Room.
   *
   * Returns the set of incomplete `txGroupId`s that MUST be held back from local application until
   * their missing parent documents arrive.
   */
  suspend fun findIncompletePulledFinancialGroups(
    localDb: IceTrackDatabase,
    pulledRecords: List<PulledRecordRef>
  ): Set<String> {
    if (pulledRecords.isEmpty()) return emptySet()

    val existingSalesInvIds = localDb.salesInvoiceDao().getAllSync().map { it.id }.toHashSet()
    val existingPurchaseInvIds = localDb.purchaseInvoiceDao().getAllSync().map { it.id }.toHashSet()
    val existingSalesReturnIds = localDb.salesReturnDao().getAllSync().map { it.id }.toHashSet()
    val existingPurchaseReturnIds = localDb.purchaseReturnDao().getAllSync().map { it.id }.toHashSet()
    val existingSubledgerIds = localDb.subledgerDao().getAllEntriesSync().map { it.id }.toHashSet()
    val existingBatchIds = localDb.productBatchDao().getAllBatchesSync().map { it.id }.toHashSet()
    val existingNoteIds = localDb.creditDebitNoteDao().getAllSync().map { it.id }.toHashSet()

    // Track remote parent IDs per originDeviceId present in THIS pulled snapshot
    val pulledParentsByOrigin = pulledRecords
      .groupBy { it.originDeviceId }
      .mapValues { (_, list) ->
        list.map { "${it.entityType}:${it.originalRemoteLocalId}" }.toSet()
      }

    fun hasParent(originDev: String, collection: String, parentRemoteId: Long, existingLocalIds: Set<Long>, originRemaps: Map<String, Long>): Boolean {
      if (parentRemoteId <= 0L) return true
      if ("$collection:$parentRemoteId" in pulledParentsByOrigin[originDev].orEmpty()) return true
      val mappedLocalId = originRemaps["$collection:$parentRemoteId"] ?: parentRemoteId
      return mappedLocalId in existingLocalIds
    }

    val incompleteGroups = mutableSetOf<String>()
    for (rec in pulledRecords) {
      val groupKey = rec.txGroupId.ifBlank { "${rec.entityType}:${rec.cloudDocId}" }
      val data = rec.payload
      val missingParent = when (rec.entityType) {
        "sales_invoice_items" -> {
          val invId = (data["salesInvoiceLocalId"] as? Number)?.toLong() ?: 0L
          !hasParent(rec.originDeviceId, "sales_invoices", invId, existingSalesInvIds, rec.originRemaps)
        }
        "purchase_invoice_items" -> {
          val invId = (data["purchaseInvoiceLocalId"] as? Number)?.toLong() ?: 0L
          !hasParent(rec.originDeviceId, "purchase_invoices", invId, existingPurchaseInvIds, rec.originRemaps)
        }
        "sales_return_items" -> {
          val retId = (data["salesReturnLocalId"] as? Number)?.toLong() ?: 0L
          !hasParent(rec.originDeviceId, "sales_returns", retId, existingSalesReturnIds, rec.originRemaps)
        }
        "purchase_return_items" -> {
          val retId = (data["purchaseReturnLocalId"] as? Number)?.toLong() ?: 0L
          !hasParent(rec.originDeviceId, "purchase_returns", retId, existingPurchaseReturnIds, rec.originRemaps)
        }
        "payment_allocations" -> {
          val payId = (data["paymentLocalId"] as? Number)?.toLong() ?: 0L
          val invId = (data["invoiceLocalId"] as? Number)?.toLong() ?: 0L
          val party = (data["partyType"] as? String)?.uppercase()
          val payMissing = !hasParent(rec.originDeviceId, "subledger_entries", payId, existingSubledgerIds, rec.originRemaps)
          val invMissing = if (invId > 0L && party == "CUSTOMER") {
            !hasParent(rec.originDeviceId, "sales_invoices", invId, existingSalesInvIds, rec.originRemaps)
          } else if (invId > 0L && party == "SUPPLIER") {
            !hasParent(rec.originDeviceId, "purchase_invoices", invId, existingPurchaseInvIds, rec.originRemaps)
          } else false
          payMissing || invMissing
        }
        "stock_movements" -> {
          val batchId = (data["batchLocalId"] as? Number)?.toLong() ?: 0L
          batchId > 0L && !hasParent(rec.originDeviceId, "product_batches", batchId, existingBatchIds, rec.originRemaps)
        }
        "financial_invoice_baselines" -> {
          val invId = (data["invoiceLocalId"] as? Number)?.toLong() ?: 0L
          val invType = (data["invoiceType"] as? String)?.uppercase()
          when {
            invId <= 0L -> false
            invType == "SALES" -> !hasParent(rec.originDeviceId, "sales_invoices", invId, existingSalesInvIds, rec.originRemaps)
            invType == "PURCHASE" -> !hasParent(rec.originDeviceId, "purchase_invoices", invId, existingPurchaseInvIds, rec.originRemaps)
            else -> false
          }
        }
        "credit_debit_notes" -> {
          val party = (data["partyType"] as? String)?.uppercase()
          val invId = (data["linkedInvoiceLocalId"] as? Number)?.toLong() ?: 0L
          val retId = (data["linkedReturnLocalId"] as? Number)?.toLong() ?: 0L
          val invMissing = when {
            invId <= 0L -> false
            party == "CUSTOMER" -> !hasParent(rec.originDeviceId, "sales_invoices", invId, existingSalesInvIds, rec.originRemaps)
            party == "SUPPLIER" -> !hasParent(rec.originDeviceId, "purchase_invoices", invId, existingPurchaseInvIds, rec.originRemaps)
            else -> false
          }
          val retMissing = when {
            retId <= 0L -> false
            party == "CUSTOMER" -> !hasParent(rec.originDeviceId, "sales_returns", retId, existingSalesReturnIds, rec.originRemaps)
            party == "SUPPLIER" -> !hasParent(rec.originDeviceId, "purchase_returns", retId, existingPurchaseReturnIds, rec.originRemaps)
            else -> false
          }
          invMissing || retMissing
        }
        "refund_records" -> {
          val srcType = (data["sourceType"] as? String)?.uppercase()
          val srcId = (data["sourceId"] as? Number)?.toLong() ?: 0L
          val party = (data["partyType"] as? String)?.uppercase()
          when {
            srcId <= 0L -> false
            srcType == "SALES_RETURN" -> !hasParent(rec.originDeviceId, "sales_returns", srcId, existingSalesReturnIds, rec.originRemaps)
            srcType == "PURCHASE_RETURN" -> !hasParent(rec.originDeviceId, "purchase_returns", srcId, existingPurchaseReturnIds, rec.originRemaps)
            srcType == "CREDIT_DEBIT_NOTE" -> !hasParent(rec.originDeviceId, "credit_debit_notes", srcId, existingNoteIds, rec.originRemaps)
            srcType == "INVOICE_EDIT_EXCESS" || srcType == "INVOICE_CANCEL" -> {
              if (party == "CUSTOMER") !hasParent(rec.originDeviceId, "sales_invoices", srcId, existingSalesInvIds, rec.originRemaps)
              else if (party == "SUPPLIER") !hasParent(rec.originDeviceId, "purchase_invoices", srcId, existingPurchaseInvIds, rec.originRemaps)
              else false
            }
            else -> false
          }
        }
        "subledger_entries" -> {
          val refType = (data["referenceType"] as? String)?.uppercase()
          val refId = (data["referenceId"] as? Number)?.toLong() ?: 0L
          when {
            refId <= 0L -> false
            refType == "SALES_INVOICE" -> !hasParent(rec.originDeviceId, "sales_invoices", refId, existingSalesInvIds, rec.originRemaps)
            refType == "PURCHASE_INVOICE" -> !hasParent(rec.originDeviceId, "purchase_invoices", refId, existingPurchaseInvIds, rec.originRemaps)
            refType == "SALES_RETURN" -> !hasParent(rec.originDeviceId, "sales_returns", refId, existingSalesReturnIds, rec.originRemaps)
            refType == "PURCHASE_RETURN" -> !hasParent(rec.originDeviceId, "purchase_returns", refId, existingPurchaseReturnIds, rec.originRemaps)
            else -> false
          }
        }
        else -> false
      }
      if (missingParent) {
        incompleteGroups.add(groupKey)
      }
    }
    return incompleteGroups
  }

  data class PulledRecordRef(
    val entityType: String,
    val originalRemoteLocalId: Long,
    val cloudDocId: String,
    val originDeviceId: String,
    val txGroupId: String,
    val payload: Map<String, Any?>,
    val originRemaps: Map<String, Long>
  )
}
