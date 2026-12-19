package com.example.domain.engine

import java.security.MessageDigest

enum class SyncStatus {
  PENDING_UPLOAD,
  SYNCED,
  CONFLICT,
  FAILED
}

enum class ConflictResolutionStrategy {
  KEEP_LOCAL_OVERWRITE_CLOUD,
  APPLY_CLOUD_TO_LOCAL,
  /**
   * Recomputes `product_batches` remaining quantity & remaining cost pool directly from
   * `initialQuantityPieces` + all synced `stock_movements` for that batch (blocking negative
   * oversold quantities unless manually adjusted) so multi-device concurrent sales never lose
   * stock deductions from either device.
   */
  RECONCILE_STOCK_FROM_MOVEMENTS
}

enum class SyncComparisonDecision {
  NO_CHANGE,
  PUSH_TO_CLOUD,
  PULL_TO_LOCAL,
  CONFLICT_NEEDS_REVIEW
}

data class ConflictFieldDiff(
  val fieldName: String,
  val localValue: String,
  val cloudValue: String
)

data class StockConflictReconciliationPreview(
  val batchId: Long,
  val initialQtyPieces: Int,
  val localQtyPieces: Int,
  val cloudQtyPieces: Int,
  val movementDerivedQtyPieces: Int,
  val movementDerivedRemainingCostPaise: Long,
  val isOversold: Boolean,
  val explanation: String
)

data class ConflictCandidate(
  val entityType: String,
  val localId: Long,
  val cloudDocId: String,
  val displayLabel: String,
  val localContentHash: String,
  val cloudContentHash: String,
  val lastSyncedHash: String?,
  val localUpdatedAtMs: Long,
  val cloudUpdatedAtMs: Long,
  val localRevision: Int = 1,
  val cloudRevision: Int = 1,
  val cloudPayloadJson: String = "",
  val txGroupId: String = "",
  val isFinancialAggregate: Boolean = false,
  val fieldDiffs: List<ConflictFieldDiff> = emptyList(),
  val stockReconciliation: StockConflictReconciliationPreview? = null
)

data class ConflictGroup(
  val groupId: String,
  val isFinancialAggregate: Boolean,
  val title: String,
  val candidates: List<ConflictCandidate>
)

object CloudSyncConflictEngine {

  private val BACKOFF_DELAYS_MS = longArrayOf(
    30_000L,
    120_000L,
    600_000L,
    1_800_000L
  )

  private val IGNORED_HASH_KEYS = setOf(
    "createdAt",
    "updatedAt",
    "userId",
    "contentHash",
    "globalSyncId",
    "originDeviceId",
    "txGroupId",
    "stagedBatchId",
    "localUpdatedAtMs",
    "localId",
    "unitLocalId"
  )

  private val FINANCIAL_AGGREGATE_ENTITIES = setOf(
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

  fun isFinancialAggregateEntity(entityType: String): Boolean =
    entityType in FINANCIAL_AGGREGATE_ENTITIES

  fun computeSha256(canonicalPayload: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(canonicalPayload.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
  }

  /**
   * Canonical deterministic hash helper that orders keys alphabetically and strips transient
   * sync/device-local metadata so local and cloud payloads yield the exact same digest
   * whenever business fields match.
   */
  fun computeBusinessHash(fields: Map<String, Any?>): String {
    val canonical = fields.entries
      .filter { it.key !in IGNORED_HASH_KEYS && it.value != null }
      .sortedBy { it.key }
      .joinToString("|") { (k, v) -> "$k=$v" }
    return computeSha256(canonical.ifEmpty { "empty" })
  }

  /**
   * Produces a structured field-by-field diff between local and cloud payloads for
   * explicit owner reconciliation (never hiding changed amounts, quantities, or statuses).
   */
  fun computeFieldDiffs(
    localFields: Map<String, Any?>,
    cloudFields: Map<String, Any?>
  ): List<ConflictFieldDiff> {
    val allKeys = (localFields.keys + cloudFields.keys)
      .filter { it !in IGNORED_HASH_KEYS && it != "localCreatedAtMs" }
      .sorted()
    val diffs = mutableListOf<ConflictFieldDiff>()
    for (key in allKeys) {
      val localVal = formatDiffValue(localFields[key])
      val cloudVal = formatDiffValue(cloudFields[key])
      if (localVal != cloudVal) {
        diffs.add(ConflictFieldDiff(fieldName = key, localValue = localVal, cloudValue = cloudVal))
      }
    }
    return diffs
  }

  private fun formatDiffValue(value: Any?): String = when (value) {
    null -> "(absent)"
    is Number -> {
      val l = value.toLong()
      val d = value.toDouble()
      if (l.toDouble() == d) l.toString() else d.toString()
    }
    else -> value.toString()
  }

  /**
   * Groups conflict candidates by financial transaction group (`txGroupId`) so related financial
   * documents (e.g., invoice + line items + subledger + baseline) are reconciled together cleanly.
   */
  fun groupConflicts(candidates: List<ConflictCandidate>): List<ConflictGroup> {
    if (candidates.isEmpty()) return emptyList()
    return candidates
      .groupBy { c -> c.txGroupId.ifBlank { "${c.entityType}:${c.cloudDocId}" } }
      .map { (groupId, items) ->
        val isFin = items.any { it.isFinancialAggregate || isFinancialAggregateEntity(it.entityType) }
        val primary = items.firstOrNull {
          it.entityType in setOf("sales_invoices", "purchase_invoices", "sales_returns", "purchase_returns", "product_batches", "expenses")
        } ?: items.first()
        val title = if (items.size > 1) {
          "${primary.displayLabel} (+${items.size - 1} linked records)"
        } else {
          primary.displayLabel
        }
        ConflictGroup(
          groupId = groupId,
          isFinancialAggregate = isFin,
          title = title,
          candidates = items
        )
      }
      .sortedByDescending { group -> group.candidates.maxOfOrNull { it.localUpdatedAtMs } ?: 0L }
  }

  /**
   * Determines three-way merge action without ever silently overwriting newer revisions or
   * diverged local & cloud edits.
   */
  fun classifySyncAction(
    localHash: String,
    cloudHash: String?,
    lastSyncedHash: String?,
    localUpdatedAtMs: Long,
    cloudUpdatedAtMs: Long?,
    localRevision: Int = 1,
    cloudRevision: Int? = null
  ): SyncComparisonDecision {
    if (cloudHash == null) {
      return SyncComparisonDecision.PUSH_TO_CLOUD
    }
    if (localHash == cloudHash) {
      return SyncComparisonDecision.NO_CHANGE
    }
    if (lastSyncedHash != null) {
      val localChanged = localHash != lastSyncedHash
      val cloudChanged = cloudHash != lastSyncedHash
      return when {
        localChanged && !cloudChanged -> SyncComparisonDecision.PUSH_TO_CLOUD
        !localChanged && cloudChanged -> SyncComparisonDecision.PULL_TO_LOCAL
        else -> SyncComparisonDecision.CONFLICT_NEEDS_REVIEW
      }
    }
    if (localUpdatedAtMs == 0L && (cloudUpdatedAtMs ?: 0L) > 0L) {
      return SyncComparisonDecision.PULL_TO_LOCAL
    }
    return SyncComparisonDecision.CONFLICT_NEEDS_REVIEW
  }

  fun computeNextRetryAtMs(retryCount: Int, nowMs: Long = System.currentTimeMillis()): Long {
    val idx = retryCount.coerceAtLeast(0).coerceAtMost(BACKOFF_DELAYS_MS.lastIndex)
    return nowMs + BACKOFF_DELAYS_MS[idx]
  }
}
