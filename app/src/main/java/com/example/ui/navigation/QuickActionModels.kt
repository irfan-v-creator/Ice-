package com.example.ui.navigation

import com.example.domain.model.ProductBatch
import java.util.UUID

/**
 * Typed Direct Quick Actions exposed on the IceTrack Dashboard (Phase 5A).
 *
 * Primary actions (4) are immediately visible; secondary actions (4) live inside
 * the collapsible "More Quick Actions" section (collapsed by default).
 */
enum class QuickActionType(
  val label: String,
  val testTag: String,
  val isPrimary: Boolean
) {
  NEW_SALE("New Sale", "quick_action_new_sale", isPrimary = true),
  NEW_PURCHASE("New Purchase", "quick_action_new_purchase", isPrimary = true),
  RECEIVE_PAYMENT("Receive Payment", "quick_action_receive_payment", isPrimary = true),
  PAY_SUPPLIER("Pay Supplier", "quick_action_pay_supplier", isPrimary = true),
  ADD_PRODUCT("Add Product", "quick_action_add_product", isPrimary = false),
  ADD_EXPENSE("Add Expense", "quick_action_add_expense", isPrimary = false),
  ADD_SHOP("Add Shop", "quick_action_add_shop", isPrimary = false),
  ADD_SUPPLIER("Add Supplier", "quick_action_add_supplier", isPrimary = false)
}

/**
 * Consumable, session-bound Direct Quick Action launch request.
 *
 * [requestId] tracks navigation launch/consumption identity and is intentionally
 * separate from [financialIdempotencyKey], which is passed to FinancialIdempotencyService
 * and remains stable across retries and configuration changes for a single submission.
 */
data class QuickActionRequest(
  val requestId: String = UUID.randomUUID().toString(),
  val action: QuickActionType,
  val origin: Screen,
  val ownerUid: String,
  val sessionToken: Long,
  val financialIdempotencyKey: String = UUID.randomUUID().toString(),
  val createdAtMillis: Long = System.currentTimeMillis()
)

/**
 * Honest prerequisite explanation shown when a Quick Action cannot open safely
 * because required master data or eligible stock does not exist yet.
 */
data class QuickActionPrerequisiteAlert(
  val requestedAction: QuickActionType,
  val title: String,
  val message: String,
  val prerequisiteAction: QuickActionType,
  val prerequisiteButtonLabel: String,
  val origin: Screen
)

/**
 * Live Room-backed snapshot used to evaluate Quick Action prerequisites without
 * fabricating placeholder entities or stock.
 */
data class QuickActionPrerequisiteSnapshot(
  val activeCustomerCount: Int,
  val activeSupplierCount: Int,
  val activeProductCount: Int,
  val eligibleSaleableBatchCount: Int,
  val expiredStockBatchCount: Int
) {
  companion object {
    fun fromBatches(
      activeCustomerCount: Int,
      activeSupplierCount: Int,
      activeProductCount: Int,
      stockedBatches: List<ProductBatch>,
      nowMillis: Long = System.currentTimeMillis()
    ): QuickActionPrerequisiteSnapshot {
      var eligible = 0
      var expired = 0
      for (batch in stockedBatches) {
        if (batch.isActive && batch.currentQuantityPieces > 0) {
          if (batch.expiryDate <= nowMillis) {
            expired++
          } else {
            eligible++
          }
        }
      }
      return QuickActionPrerequisiteSnapshot(
        activeCustomerCount = activeCustomerCount,
        activeSupplierCount = activeSupplierCount,
        activeProductCount = activeProductCount,
        eligibleSaleableBatchCount = eligible,
        expiredStockBatchCount = expired
      )
    }
  }
}

object QuickActionPrerequisiteEvaluator {

  /**
   * Evaluates whether [action] has all required live master/stock prerequisites.
   *
   * Notes:
   * - Receive Payment and Pay Supplier require at least one active Shop / Supplier,
   *   but intentionally do NOT require an outstanding balance so advance payments
   *   remain supported.
   * - Master-creation and Expense forms have no blocking master prerequisites.
   */
  fun evaluate(
    action: QuickActionType,
    snapshot: QuickActionPrerequisiteSnapshot,
    origin: Screen
  ): QuickActionPrerequisiteAlert? {
    return when (action) {
      QuickActionType.NEW_SALE -> when {
        snapshot.activeCustomerCount <= 0 -> QuickActionPrerequisiteAlert(
          requestedAction = action,
          title = "Add a Retail Shop First",
          message = "There are no active retail shops yet. Add a retail shop before creating a sale bill.",
          prerequisiteAction = QuickActionType.ADD_SHOP,
          prerequisiteButtonLabel = "Add Shop Now",
          origin = origin
        )
        snapshot.activeProductCount <= 0 -> QuickActionPrerequisiteAlert(
          requestedAction = action,
          title = "Add a Product First",
          message = "There are no active products in your catalog yet. Add a product before creating a sale bill.",
          prerequisiteAction = QuickActionType.ADD_PRODUCT,
          prerequisiteButtonLabel = "Add Product Now",
          origin = origin
        )
        snapshot.eligibleSaleableBatchCount <= 0 -> {
          val stockMessage = if (snapshot.expiredStockBatchCount > 0) {
            "No fresh saleable stock is available. Only expired stock batches remain. Record a new purchase to add fresh stock."
          } else {
            "No available stock is in inventory yet. Record a purchase first to receive stock before making a sale."
          }
          val nextPrerequisite = if (snapshot.activeSupplierCount <= 0) {
            QuickActionType.ADD_SUPPLIER
          } else {
            QuickActionType.NEW_PURCHASE
          }
          val nextButtonLabel = if (snapshot.activeSupplierCount <= 0) {
            "Add Supplier First"
          } else {
            "Record Purchase"
          }
          QuickActionPrerequisiteAlert(
            requestedAction = action,
            title = "Stock Needed for Sale",
            message = stockMessage,
            prerequisiteAction = nextPrerequisite,
            prerequisiteButtonLabel = nextButtonLabel,
            origin = origin
          )
        }
        else -> null
      }

      QuickActionType.NEW_PURCHASE -> when {
        snapshot.activeSupplierCount <= 0 -> QuickActionPrerequisiteAlert(
          requestedAction = action,
          title = "Add a Supplier First",
          message = "There are no active suppliers yet. Add a supplier before recording a purchase.",
          prerequisiteAction = QuickActionType.ADD_SUPPLIER,
          prerequisiteButtonLabel = "Add Supplier Now",
          origin = origin
        )
        snapshot.activeProductCount <= 0 -> QuickActionPrerequisiteAlert(
          requestedAction = action,
          title = "Add a Product First",
          message = "There are no active products in your catalog yet. Add a product before recording a purchase.",
          prerequisiteAction = QuickActionType.ADD_PRODUCT,
          prerequisiteButtonLabel = "Add Product Now",
          origin = origin
        )
        else -> null
      }

      QuickActionType.RECEIVE_PAYMENT -> {
        if (snapshot.activeCustomerCount <= 0) {
          QuickActionPrerequisiteAlert(
            requestedAction = action,
            title = "Add a Retail Shop First",
            message = "There are no active retail shops yet. Add a retail shop before receiving a payment.",
            prerequisiteAction = QuickActionType.ADD_SHOP,
            prerequisiteButtonLabel = "Add Shop Now",
            origin = origin
          )
        } else {
          null
        }
      }

      QuickActionType.PAY_SUPPLIER -> {
        if (snapshot.activeSupplierCount <= 0) {
          QuickActionPrerequisiteAlert(
            requestedAction = action,
            title = "Add a Supplier First",
            message = "There are no active suppliers yet. Add a supplier before recording a supplier payment.",
            prerequisiteAction = QuickActionType.ADD_SUPPLIER,
            prerequisiteButtonLabel = "Add Supplier Now",
            origin = origin
          )
        } else {
          null
        }
      }

      QuickActionType.ADD_PRODUCT,
      QuickActionType.ADD_EXPENSE,
      QuickActionType.ADD_SHOP,
      QuickActionType.ADD_SUPPLIER -> null
    }
  }
}
