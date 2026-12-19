package com.example.data.sync

import com.example.data.local.IceTrackDatabase
import com.example.domain.engine.CloudSyncConflictEngine

/**
 * Computes a fast, deterministic SHA-256 revision fingerprint of the local Room V6 business
 * database using lightweight SQLite aggregate queries (COUNT + MAX(id) + key mutable sums/timestamps)
 * across all 28 tables.
 *
 * Used for:
 * 1. Avoiding redundant full 27-collection Room scans & SHA-256 row hashing when local data has not changed.
 * 2. Binding Pre-Activation Safety Backups, Comparisons, and Owner Approvals to the exact local
 *    database revision so any subsequent business mutation immediately invalidates stale approvals.
 */
object LocalDbRevisionFingerprinter {

  private data class TableProbe(
    val tableName: String,
    val sql: String
  )

  private val probes = listOf(
    TableProbe("products", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(defaultSellingPricePaise),0), COALESCE(SUM(defaultPurchasePricePaise),0), COALESCE(SUM(CASE WHEN isActive THEN 1 ELSE 0 END),0), COALESCE(GROUP_CONCAT(id || ':' || name || ':' || sku || ':' || COALESCE(deletedAt,0), '|'),'') FROM products"),
    TableProbe("product_units", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(piecesPerBox),0), COALESCE(SUM(boxesPerCarton),0) FROM product_units"),
    TableProbe("product_suppliers", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(COALESCE(purchaseCostPaise,0)),0), COALESCE(SUM(COALESCE(purchaseCostPerBoxPaise,0)),0) FROM product_suppliers"),
    TableProbe("suppliers", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(openingBalancePaise),0), COALESCE(SUM(CASE WHEN isActive THEN 1 ELSE 0 END),0), COALESCE(GROUP_CONCAT(id || ':' || name || ':' || phoneNumber || ':' || COALESCE(deletedAt,0), '|'),'') FROM suppliers"),
    TableProbe("customers", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(openingBalancePaise),0), COALESCE(SUM(CASE WHEN isActive THEN 1 ELSE 0 END),0), COALESCE(GROUP_CONCAT(id || ':' || shopName || ':' || ownerName || ':' || phoneNumber || ':' || COALESCE(deletedAt,0), '|'),'') FROM customers"),
    TableProbe("customer_product_prices", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(COALESCE(customSellingPricePaise,0)),0), COALESCE(SUM(COALESCE(customSellingPricePerBoxPaise,0)),0) FROM customer_product_prices"),
    TableProbe("product_batches", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(currentQuantityPieces),0), COALESCE(SUM(remainingTotalCostPaise),0) FROM product_batches"),
    TableProbe("stock_movements", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(quantityPieces),0), COALESCE(MAX(createdAt),0) FROM stock_movements"),
    TableProbe("purchase_invoices", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(totalAmountPaise),0), COALESCE(SUM(paidAmountPaise),0), COALESCE(SUM(revisionVersion),0), COALESCE(MAX(updatedAt),0) FROM purchase_invoices"),
    TableProbe("purchase_invoice_items", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(quantityPieces),0), COALESCE(SUM(lineTotalPaise),0), COALESCE(SUM(returnedQuantityPieces),0) FROM purchase_invoice_items"),
    TableProbe("sales_invoices", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(totalAmountPaise),0), COALESCE(SUM(paidAmountPaise),0), COALESCE(SUM(revisionVersion),0), COALESCE(MAX(updatedAt),0) FROM sales_invoices"),
    TableProbe("sales_invoice_items", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(quantityPieces),0), COALESCE(SUM(lineTotalPaise),0), COALESCE(SUM(returnedQuantityPieces),0) FROM sales_invoice_items"),
    TableProbe("sales_returns", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(totalReturnAmountPaise),0), COALESCE(MAX(createdAt),0) FROM sales_returns"),
    TableProbe("sales_return_items", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(quantityPieces),0), COALESCE(SUM(lineTotalPaise),0) FROM sales_return_items"),
    TableProbe("purchase_returns", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(totalReturnAmountPaise),0), COALESCE(MAX(createdAt),0) FROM purchase_returns"),
    TableProbe("purchase_return_items", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(quantityPieces),0), COALESCE(SUM(lineTotalPaise),0) FROM purchase_return_items"),
    TableProbe("subledger_entries", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(debitPaise),0), COALESCE(SUM(creditPaise),0), COALESCE(SUM(CASE WHEN isReversed THEN 1 ELSE 0 END),0) FROM subledger_entries"),
    TableProbe("payment_allocations", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(allocatedAmountPaise),0), COALESCE(SUM(CASE WHEN isReversed THEN 1 ELSE 0 END),0) FROM payment_allocations"),
    TableProbe("credit_debit_notes", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(amountPaise),0), COALESCE(SUM(appliedAmountPaise),0), COALESCE(MAX(updatedAt),0) FROM credit_debit_notes"),
    TableProbe("refund_records", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(amountPaise),0), COALESCE(MAX(COALESCE(executedAt, recordedAt)),0) FROM refund_records"),
    TableProbe("expenses", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(amountPaise),0), COALESCE(SUM(CASE WHEN deletedAt IS NOT NULL THEN 1 ELSE 0 END),0) FROM expenses"),
    TableProbe("customer_payment_reminders", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(MAX(updatedAt),0) FROM customer_payment_reminders"),
    TableProbe("customer_payment_reminder_invoices", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(pendingAmountPaiseSnapshot),0) FROM customer_payment_reminder_invoices"),
    TableProbe("app_settings", "SELECT COUNT(*), COALESCE(SUM(LENGTH(value)),0), COALESCE(GROUP_CONCAT(key || '=' || value, '|'),'') FROM app_settings"),
    TableProbe("financial_audit_logs", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(MAX(createdAt),0) FROM financial_audit_logs"),
    TableProbe("financial_invoice_baselines", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(originalTotalAmountPaise),0) FROM financial_invoice_baselines"),
    TableProbe("financial_adjustment_events", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(SUM(revenueDeltaPaise),0), COALESCE(SUM(cogsDeltaPaise),0) FROM financial_adjustment_events"),
    TableProbe("financial_operations", "SELECT COUNT(*), COALESCE(MAX(id),0), COALESCE(MAX(createdAt),0) FROM financial_operations")
  )

  fun computeLocalRevisionFingerprint(db: IceTrackDatabase): String {
    val sqlite = db.openHelper.readableDatabase
    val sb = StringBuilder(1024)
    sb.append("v6_rev|")
    for (probe in probes) {
      sb.append(probe.tableName).append(':')
      sqlite.query(probe.sql).use { cursor ->
        if (cursor.moveToFirst()) {
          for (i in 0 until cursor.columnCount) {
            if (i > 0) sb.append(',')
            sb.append(cursor.getString(i) ?: "null")
          }
        }
      }
      sb.append(';')
    }
    return CloudSyncConflictEngine.computeSha256(sb.toString())
  }
}
