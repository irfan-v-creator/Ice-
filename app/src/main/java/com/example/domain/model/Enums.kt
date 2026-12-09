package com.example.domain.model

enum class UnitType(val displayName: String, val shortName: String) {
  PIECE("Piece", "Pcs"),
  BOX("Box", "Box"),
  CARTON("Carton", "Ctn")
}

enum class PartyType {
  CUSTOMER,
  SUPPLIER
}

enum class SubledgerEntryType(val displayName: String) {
  OPENING_BALANCE("Opening Balance"),
  INVOICE("Invoice"),
  PAYMENT("Payment"),
  CREDIT_NOTE("Credit Note"),
  DEBIT_NOTE("Debit Note"),
  ADJUSTMENT("Adjustment")
}

enum class PaymentStatus(val displayName: String) {
  UNPAID("Unpaid"),
  PARTIALLY_PAID("Partially Paid"),
  PAID("Paid")
}

enum class PaymentMethod(val displayName: String) {
  CASH("Cash"),
  UPI("UPI"),
  BANK_TRANSFER("Bank Transfer"),
  CHEQUE("Cheque")
}

enum class StockMovementType(val displayName: String) {
  PURCHASE_RECEIPT("Purchase Receipt"),
  PURCHASE_RETURN("Purchase Return"),
  SALE_DISPATCH("Sale Dispatch"),
  SALE_RETURN("Sale Return"),
  WASTAGE_EXPIRED("Wastage / Expired"),
  STOCK_ADJUSTMENT("Stock Adjustment")
}

enum class ExpenseCategory(val displayName: String) {
  VEHICLE_FUEL("Vehicle Fuel"),
  VEHICLE_MAINTENANCE("Vehicle Maintenance & Service"),
  ELECTRICITY_COLD_STORAGE("Electricity & Cold Storage"),
  ICE_SALT_PACKAGING("Dry Ice, Salt & Packaging"),
  SHOP_RENT_OFFICE("Warehouse / Office Rent"),
  SALARY_LABOUR("Staff & Loading Labour"),
  MISCELLANEOUS("Miscellaneous / Other")
}

enum class PaymentAllocationType(val displayName: String) {
  INVOICE("Invoice Payment"),
  ADVANCE("Advance / Unallocated"),
  OPENING_BALANCE("Opening Balance Settlement")
}

enum class ReminderStatus(val displayName: String) {
  DRAFT("Draft"),
  WHATSAPP_OPENED("WhatsApp Opened"),
  USER_CONFIRMED_SENT("Confirmed Sent"),
  FAILED("Failed")
}

enum class ReminderDueKind(val displayName: String) {
  INVOICE_BASED("Invoice Dues"),
  ACCOUNT_DUE("Opening / Account Due")
}

// ==========================================
// Phase 3 Enums: Lifecycle, Returns, Notes, Refunds & Audit
// ==========================================

enum class InvoiceStatus(val displayName: String) {
  ACTIVE("Active"),
  CANCELLED("Cancelled")
}

enum class DiscountType(val displayName: String) {
  NONE("No Discount"),
  FLAT("Flat (₹)"),
  PERCENT("Percentage (%)")
}

enum class ReturnCondition(val displayName: String, val isSaleable: Boolean) {
  RESELLABLE("Resellable Stock", true),
  DAMAGED("Damaged (Non-Saleable)", false),
  MELTED("Melted (Non-Saleable)", false),
  EXPIRED("Expired (Non-Saleable)", false)
}

enum class ReturnSettlementType(val displayName: String) {
  CREDIT_NOTE("Credit Note"),
  DEBIT_NOTE("Debit Note"),
  CASH_REFUND("Recorded Cash Refund"),
  ADVANCE("Keep as Advance Credit")
}

enum class CreditDebitNoteType(val displayName: String) {
  CREDIT_NOTE("Credit Note"),
  DEBIT_NOTE("Debit Note")
}

enum class NoteStatus(val displayName: String) {
  OPEN("Open"),
  APPLIED("Partially / Applied"),
  SETTLED("Settled"),
  CANCELLED("Cancelled")
}

enum class AdvanceReversalStrategy(val displayName: String) {
  BLOCK_IF_CONSUMED("Block if Advance Used"),
  CASCADE_UNAPPLY("Unapply Used Advance & Reverse")
}

enum class InvoiceCancellationPaymentMode(val displayName: String) {
  BLOCK_IF_PAYMENTS_EXIST("Block if Active Payments Exist"),
  CONVERT_TO_ADVANCE("Convert Payments to Advance")
}

enum class RefundSourceType(val displayName: String) {
  INVOICE_EDIT_EXCESS("Invoice Edit Overpayment"),
  INVOICE_CANCEL("Cancelled Invoice Payment"),
  SALES_RETURN("Sales Return"),
  PURCHASE_RETURN("Purchase Return"),
  CREDIT_DEBIT_NOTE("Credit / Debit Note Settlement")
}

enum class RefundExecutionStatus(val displayName: String) {
  RECORDED_PENDING_PAYOUT("Recorded Liability (Pending Payout)"),
  PAYOUT_EXECUTED("Payout Executed")
}

enum class AuditOperationType(val displayName: String) {
  INVOICE_EDIT("Invoice Edit"),
  INVOICE_CANCEL("Invoice Cancellation"),
  PAYMENT_REVERSAL("Payment Reversal"),
  SALES_RETURN("Sales Return"),
  PURCHASE_RETURN("Purchase Return"),
  CREDIT_NOTE("Credit Note"),
  DEBIT_NOTE("Debit Note"),
  OPENING_BALANCE_EDIT("Opening Balance Edit"),
  EXCESS_SETTLEMENT("Excess Settlement"),
  REFUND_PAYOUT("Refund Payout"),
  FINANCIAL_ADJUSTMENT("Financial Adjustment"),
  BACKUP_RESTORE("Backup Restore")
}

// ==========================================
// Phase 1 (V6) Enums: Pricing, Cost Conservation, Provenance & Adjustment Events
// ==========================================

enum class CostProvenance(val displayName: String) {
  EXACT_V6("Exact Landed Cost (V6)"),
  LEGACY_V5_PIECE_COST("Legacy V5 Piece Cost"),
  ZERO_VALUE_FREE_STOCK("Free / Promotional Stock (₹0)")
}

enum class PackSizeProvenance(val displayName: String) {
  EXACT_V6("Exact Snapshot (V6)"),
  RECOVERED_VERIFIABLE("Recovered from V5 Box Ratio"),
  NOT_APPLICABLE_PIECE("Piece Unit (N/A)"),
  UNAVAILABLE_LEGACY("Unavailable Legacy Snapshot")
}

enum class ChargeClassificationProvenance(val displayName: String) {
  NONE("No Additional Charges"),
  EXPLICIT_V6_CLASSIFIED("Classified (V6)"),
  RECLASSIFIED_ZERO_VALUE_EXPENSE("Reclassified Zero-Value Expense"),
  LEGACY_UNCLASSIFIED("Legacy V5 Unclassified Charges")
}

enum class PurchaseChargeCategory(val displayName: String, val capitalizeIntoInventory: Boolean) {
  FREIGHT_INWARD("Freight / Transport Inward", true),
  HANDLING_COLD_CHAIN("Handling / Ice / Packaging (Capitalized)", true),
  NON_INVENTORY_EXPENSE("Non-Inventory / Misc Expense", false)
}

enum class FinancialAdjustmentEventType(val displayName: String) {
  SALES_INVOICE_EDIT("Sales Invoice Edit Adjustment"),
  SALES_INVOICE_CANCEL("Sales Invoice Cancellation"),
  PURCHASE_INVOICE_EDIT("Purchase Invoice Edit Adjustment"),
  PURCHASE_INVOICE_CANCEL("Purchase Invoice Cancellation"),
  SALE_RETURN("Sales Return Adjustment"),
  PURCHASE_RETURN("Purchase Return Adjustment"),
  CREDIT_DEBIT_NOTE("Credit/Debit Note Adjustment"),
  PAYMENT_REVERSAL("Payment Reversal"),
  ZERO_VALUE_PURCHASE_FREIGHT_EXPENSE("Zero-Value Purchase Freight Expense")
}

enum class FinancialOperationScope(val displayName: String) {
  CREATE_SALES_INVOICE("Create Sales Invoice"),
  EDIT_SALES_INVOICE("Edit Sales Invoice"),
  CANCEL_SALES_INVOICE("Cancel Sales Invoice"),
  CREATE_PURCHASE_INVOICE("Create Purchase Invoice"),
  EDIT_PURCHASE_INVOICE("Edit Purchase Invoice"),
  CANCEL_PURCHASE_INVOICE("Cancel Purchase Invoice"),
  CREATE_SALES_RETURN("Create Sales Return"),
  CREATE_PURCHASE_RETURN("Create Purchase Return"),
  RECORD_CUSTOMER_PAYMENT("Record Customer Payment"),
  RECORD_SUPPLIER_PAYMENT("Record Supplier Payment"),
  REVERSE_CUSTOMER_PAYMENT("Reverse Customer Payment"),
  REVERSE_SUPPLIER_PAYMENT("Reverse Supplier Payment"),
  REVERSE_SUBLEDGER_ENTRY("Reverse Subledger Entry"),
  APPLY_CUSTOMER_ADVANCE("Apply Customer Advance"),
  APPLY_SUPPLIER_ADVANCE("Apply Supplier Advance"),
  CREATE_CREDIT_DEBIT_NOTE("Create Credit/Debit Note"),
  APPLY_CREDIT_DEBIT_NOTE("Apply Credit/Debit Note"),
  SETTLE_NOTE_AS_REFUND("Settle Note as Refund"),
  CANCEL_CREDIT_DEBIT_NOTE("Cancel Credit/Debit Note"),
  EXECUTE_REFUND_PAYOUT("Execute Refund Payout"),
  RECORD_EXPENSE("Record Expense"),
  SOFT_DELETE_EXPENSE("Soft-Delete Expense"),
  ADJUST_STOCK("Adjust Stock")
}

enum class PricingSourceKind(val displayName: String) {
  CUSTOMER_PIECE_OVERRIDE("Customer Piece Price"),
  CUSTOMER_BOX_OVERRIDE("Customer Box Price"),
  CUSTOMER_PIECE_DERIVED_BOX("Customer Box (Derived from Customer Piece × Pcs/Box)"),
  SUPPLIER_PIECE_OVERRIDE("Supplier Piece Cost"),
  SUPPLIER_BOX_OVERRIDE("Supplier Box Cost"),
  SUPPLIER_PIECE_DERIVED_BOX("Supplier Box (Derived from Supplier Piece × Pcs/Box)"),
  PRODUCT_DEFAULT_PIECE("Product Default Piece"),
  PRODUCT_DEFAULT_BOX("Product Default Box"),
  PRODUCT_PIECE_DERIVED_BOX("Product Box (Derived from Default Piece × Pcs/Box)"),
  CARTON_DERIVED_FROM_BOX("Carton (Derived from Effective Box × Boxes/Carton)"),
  MANUAL_OVERRIDE("Manual Rate Override")
}
