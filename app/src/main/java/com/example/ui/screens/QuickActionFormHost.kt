package com.example.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import com.example.ui.viewmodel.PurchaseItemDraft
import com.example.ui.viewmodel.SalesItemDraft
import com.example.domain.engine.CreditLimitAssessment
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.DiscountType
import com.example.domain.model.PaymentMethod
import com.example.ui.components.IceTrackAdaptiveDialog
import com.example.ui.components.IceTrackWarningBanner
import com.example.ui.navigation.QuickActionPrerequisiteEvaluator
import com.example.ui.navigation.QuickActionPrerequisiteSnapshot
import com.example.ui.navigation.QuickActionType
import com.example.ui.navigation.Screen
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaRed
import com.example.ui.viewmodel.CustomerViewModel
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.ExpenseViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.QuickActionViewModel
import com.example.ui.viewmodel.SalesViewModel
import com.example.ui.viewmodel.SupplierViewModel
import java.util.UUID

private data class QuickActionPendingSaleOverride(
  val customerId: Long,
  val invoiceNumber: String,
  val invoiceDate: Long,
  val dueDate: Long,
  val items: List<SalesItemDraft>,
  val paidAmountPaise: Long,
  val paymentMethod: PaymentMethod?,
  val notes: String,
  val allowExpired: Boolean,
  val applyAvailableAdvance: Boolean,
  val discountType: DiscountType,
  val discountValueRaw: Long,
  val additionalChargesPaise: Long,
  val idempotencyKey: String,
  val assessment: CreditLimitAssessment
)

private data class QuickActionPendingPurchaseOverride(
  val supplierId: Long,
  val invoiceNumber: String,
  val invoiceDate: Long,
  val dueDate: Long,
  val items: List<PurchaseItemDraft>,
  val paidAmountPaise: Long,
  val paymentMethod: PaymentMethod?,
  val notes: String,
  val applyAvailableAdvance: Boolean,
  val discountType: DiscountType,
  val discountValueRaw: Long,
  val additionalChargesPaise: Long,
  val capitalizedAcquisitionChargesPaise: Long,
  val nonInventoryChargesPaise: Long,
  val idempotencyKey: String,
  val assessment: CreditLimitAssessment
)

/**
 * Direct Quick Action Form Host (Phase 5A).
 *
 * Mounts the exact existing full-screen forms directly on top of the origin screen
 * (e.g. Dashboard) without stopping at intermediate list screens, preserving:
 * - Existing ViewModels, repositories, validation, FEFO, pricing, and subledger logic.
 * - Existing FullScreenFormModal unsaved-change confirmation across all 8 forms.
 * - Separation between navigation [requestId] and [FinancialIdempotencyService] keys.
 * - Honest missing-prerequisite guidance with direct routing to prerequisite forms.
 * - Reactive Dashboard refresh + origin return upon save or clean cancellation.
 */
@Composable
fun QuickActionFormHost(
  quickActionViewModel: QuickActionViewModel,
  sessionUid: String,
  sessionToken: Long,
  dashboardViewModel: DashboardViewModel,
  salesViewModel: SalesViewModel,
  purchaseViewModel: PurchaseViewModel,
  productViewModel: ProductViewModel,
  customerViewModel: CustomerViewModel,
  supplierViewModel: SupplierViewModel,
  expenseViewModel: ExpenseViewModel,
  onReturnToOrigin: (Screen) -> Unit,
  onFeedbackMessage: (String) -> Unit = {}
) {
  val quickState by quickActionViewModel.uiState.collectAsState()

  // Persist recently completed/cancelled request IDs across process recreation so finished
  // requests can never be replayed.
  var savedCompletedIdsCsv by rememberSaveable(sessionUid, sessionToken) { mutableStateOf("") }
  LaunchedEffect(quickActionViewModel, savedCompletedIdsCsv) {
    val ids = savedCompletedIdsCsv.split(',').filter { it.isNotBlank() }
    if (ids.isNotEmpty()) {
      quickActionViewModel.seedCompletedRequestIds(ids)
    }
  }

  fun rememberCompletedId(requestId: String) {
    val updated = (savedCompletedIdsCsv.split(',').filter { it.isNotBlank() } + requestId)
      .distinct()
      .takeLast(60)
    savedCompletedIdsCsv = updated.joinToString(",")
  }

  LaunchedEffect(quickState.lastCompletedMessage) {
    val msg = quickState.lastCompletedMessage
    if (!msg.isNullOrBlank()) {
      onFeedbackMessage(msg)
      quickActionViewModel.consumeFeedbackMessage()
    }
  }

  // Live master & stock flows for prerequisite checks and direct form data
  val customers by salesViewModel.customers.collectAsState()
  val salesProducts by salesViewModel.products.collectAsState()
  val stockedBatches by salesViewModel.stockedBatches.collectAsState()
  val suppliers by purchaseViewModel.suppliers.collectAsState()
  val purchaseProducts by purchaseViewModel.products.collectAsState()

  fun evaluateCurrentPrerequisite(action: QuickActionType, origin: Screen) =
    QuickActionPrerequisiteEvaluator.evaluate(
      action = action,
      snapshot = QuickActionPrerequisiteSnapshot.fromBatches(
        activeCustomerCount = customers.size,
        activeSupplierCount = suppliers.size,
        activeProductCount = maxOf(salesProducts.size, purchaseProducts.size),
        stockedBatches = stockedBatches
      ),
      origin = origin
    )

  // Missing prerequisite dialog with direct working route to prerequisite creation form
  quickState.prerequisiteAlert?.let { alert ->
    IceTrackAdaptiveDialog(
      title = alert.title,
      onDismiss = { quickActionViewModel.dismissPrerequisiteAlert() },
      confirmButtonText = alert.prerequisiteButtonLabel,
      confirmTestTag = "quick_action_prerequisite_proceed_btn",
      dismissButtonText = "Cancel",
      dialogTestTag = "quick_action_prerequisite_dialog",
      onConfirm = {
        quickActionViewModel.launchPrerequisiteAction(
          callerUid = sessionUid,
          callerSessionToken = sessionToken,
          prerequisiteCheckForTarget = { nextAction ->
            evaluateCurrentPrerequisite(nextAction, alert.origin)
          }
        )
      }
    ) {
      Text(
        text = alert.message,
        style = MaterialTheme.typography.bodyMedium,
        color = FigmaInk
      )
    }
  }

  val activeRequest = quickState.activeRequest ?: return

  // Enforce strict UID & session-token binding before rendering any form
  if (activeRequest.ownerUid != sessionUid || activeRequest.sessionToken != sessionToken) {
    return
  }

  fun handleComplete(message: String) {
    val completed = quickActionViewModel.completeRequest(
      requestId = activeRequest.requestId,
      feedbackMessage = message,
      callerUid = sessionUid,
      callerSessionToken = sessionToken
    )
    if (completed) {
      rememberCompletedId(activeRequest.requestId)
      dashboardViewModel.refreshNow(showRefreshingIndicator = false)
      onReturnToOrigin(activeRequest.origin)
    }
  }

  fun handleCancel() {
    val cancelled = quickActionViewModel.cancelRequest(
      requestId = activeRequest.requestId,
      callerUid = sessionUid,
      callerSessionToken = sessionToken
    )
    if (cancelled) {
      rememberCompletedId(activeRequest.requestId)
      onReturnToOrigin(activeRequest.origin)
    }
  }

  key(activeRequest.requestId) {
    when (activeRequest.action) {
      QuickActionType.NEW_SALE -> {
        val customerBalances by salesViewModel.customerBalances.collectAsState()
        val customerAdvances by salesViewModel.customerAdvances.collectAsState()
        val overdueByCustomer by salesViewModel.overdueByCustomer.collectAsState()
        val productUnitsMap by salesViewModel.productUnitsMap.collectAsState()
        val customerProductPricesMap by salesViewModel.customerProductPricesMap.collectAsState()
        val isSubmitting by salesViewModel.isSubmitting.collectAsState()
        var pendingCreditOverride by remember { mutableStateOf<QuickActionPendingSaleOverride?>(null) }
        var overrideFailureError by remember { mutableStateOf<String?>(null) }

        CreateSalesInvoiceDialog(
          customers = customers,
          products = salesProducts,
          stockedBatches = stockedBatches,
          customerBalances = customerBalances,
          customerAdvances = customerAdvances,
          overdueByCustomer = overdueByCustomer,
          productUnitsMap = productUnitsMap,
          customerProductPricesMap = customerProductPricesMap,
          isSubmitting = isSubmitting,
          externalErrorMessage = overrideFailureError,
          onClearExternalError = {
            overrideFailureError = null
            pendingCreditOverride = null
          },
          onGenerateInvoiceNumber = { salesViewModel.generateNextInvoiceNumber() },
          onGetPrice = { custId, prodId, defPrice ->
            salesViewModel.getSellingPriceForShop(custId, prodId, defPrice)
          },
          onGetProductUnit = { prodId -> salesViewModel.getProductUnit(prodId) },
          onDismiss = {
            pendingCreditOverride = null
            overrideFailureError = null
            handleCancel()
          },
          onSubmit = { customerId, invNum, invDate, dueDate, items, paidAmount, method, notes, allowExpired, applyAdvance, discountType, discountRaw, chargesPaise, onError ->
            overrideFailureError = null
            salesViewModel.createSalesInvoice(
              customerId = customerId,
              invoiceNumber = invNum,
              invoiceDate = invDate,
              dueDate = dueDate,
              items = items,
              paidAmountPaise = paidAmount,
              paymentMethod = method,
              notes = notes,
              allowExpired = allowExpired,
              applyAvailableAdvance = applyAdvance,
              allowCreditLimitOverride = false,
              discountType = discountType,
              discountValueRaw = discountRaw,
              additionalChargesPaise = chargesPaise,
              idempotencyKey = activeRequest.financialIdempotencyKey,
              onCreditLimitExceeded = { assessment ->
                pendingCreditOverride = QuickActionPendingSaleOverride(
                  customerId = customerId,
                  invoiceNumber = invNum,
                  invoiceDate = invDate,
                  dueDate = dueDate,
                  items = items,
                  paidAmountPaise = paidAmount,
                  paymentMethod = method,
                  notes = notes,
                  allowExpired = allowExpired,
                  applyAvailableAdvance = applyAdvance,
                  discountType = discountType,
                  discountValueRaw = discountRaw,
                  additionalChargesPaise = chargesPaise,
                  idempotencyKey = activeRequest.financialIdempotencyKey,
                  assessment = assessment
                )
              },
              onSuccess = {
                pendingCreditOverride = null
                overrideFailureError = null
                handleComplete("Sale bill #$invNum saved.")
              },
              onError = onError
            )
          }
        )

        pendingCreditOverride?.let { pending ->
          val custName = customers.find { it.id == pending.customerId }?.shopName ?: "Shop #${pending.customerId}"
          IceTrackAdaptiveDialog(
            title = "Credit Limit Exceeded",
            onDismiss = { pendingCreditOverride = null },
            isDestructive = true,
            confirmButtonText = "Override & Issue Bill",
            confirmEnabled = !isSubmitting,
            confirmTestTag = "confirm_sale_credit_override_btn",
            onConfirm = {
              salesViewModel.createSalesInvoice(
                customerId = pending.customerId,
                invoiceNumber = pending.invoiceNumber,
                invoiceDate = pending.invoiceDate,
                dueDate = pending.dueDate,
                items = pending.items,
                paidAmountPaise = pending.paidAmountPaise,
                paymentMethod = pending.paymentMethod,
                notes = pending.notes,
                allowExpired = pending.allowExpired,
                applyAvailableAdvance = pending.applyAvailableAdvance,
                allowCreditLimitOverride = true,
                discountType = pending.discountType,
                discountValueRaw = pending.discountValueRaw,
                additionalChargesPaise = pending.additionalChargesPaise,
                idempotencyKey = pending.idempotencyKey,
                onSuccess = {
                  pendingCreditOverride = null
                  overrideFailureError = null
                  handleComplete("Sale bill #${pending.invoiceNumber} saved.")
                },
                onError = { err ->
                  pendingCreditOverride = null
                  overrideFailureError = err
                }
              )
            },
            dismissButtonText = "Cancel"
          ) {
            Text("Shop: $custName", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = FigmaInk)
            Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(pending.assessment.creditLimitPaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaInk)
            Text("Current Balance: ${SubledgerCalculationEngine.formatPaise(pending.assessment.currentBalancePaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaMuted)
            Text("New Balance After Bill: ${SubledgerCalculationEngine.formatPaise(pending.assessment.projectedBalancePaise)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = FigmaRed)
            IceTrackWarningBanner(
              message = "Exceeded by ${SubledgerCalculationEngine.formatPaise(pending.assessment.exceededByPaise)}. Override credit limit and issue bill anyway?",
              isError = true
            )
          }
        }
      }

      QuickActionType.NEW_PURCHASE -> {
        val supplierBalances by purchaseViewModel.supplierBalances.collectAsState()
        val supplierAdvances by purchaseViewModel.supplierAdvances.collectAsState()
        val productUnitsMap by purchaseViewModel.productUnitsMap.collectAsState()
        val productSuppliersMap by purchaseViewModel.productSuppliersMap.collectAsState()
        val isSubmitting by purchaseViewModel.isSubmitting.collectAsState()
        var pendingCreditOverride by remember { mutableStateOf<QuickActionPendingPurchaseOverride?>(null) }
        var overrideFailureError by remember { mutableStateOf<String?>(null) }

        CreatePurchaseInvoiceDialog(
          suppliers = suppliers,
          products = purchaseProducts,
          supplierBalances = supplierBalances,
          supplierAdvances = supplierAdvances,
          productUnitsMap = productUnitsMap,
          productSuppliersMap = productSuppliersMap,
          isSubmitting = isSubmitting,
          externalErrorMessage = overrideFailureError,
          onClearExternalError = {
            overrideFailureError = null
            pendingCreditOverride = null
          },
          onGenerateInvoiceNumber = { purchaseViewModel.generateNextInvoiceNumber() },
          onGetProductUnit = { prodId -> purchaseViewModel.getProductUnit(prodId) },
          onDismiss = {
            pendingCreditOverride = null
            overrideFailureError = null
            handleCancel()
          },
          onSubmit = { supplierId, invNum, invDate, dueDate, items, paidAmount, method, notes, applyAdvance, discountType, discountRaw, capChargesPaise, nonInvChargesPaise, onError ->
            overrideFailureError = null
            val totalChargesPaise = capChargesPaise + nonInvChargesPaise
            purchaseViewModel.createPurchaseInvoice(
              supplierId = supplierId,
              invoiceNumber = invNum,
              invoiceDate = invDate,
              dueDate = dueDate,
              items = items,
              paidAmountPaise = paidAmount,
              paymentMethod = method,
              notes = notes,
              applyAvailableAdvance = applyAdvance,
              allowCreditLimitOverride = false,
              discountType = discountType,
              discountValueRaw = discountRaw,
              additionalChargesPaise = totalChargesPaise,
              capitalizedAcquisitionChargesPaise = capChargesPaise,
              nonInventoryChargesPaise = nonInvChargesPaise,
              idempotencyKey = activeRequest.financialIdempotencyKey,
              onCreditLimitExceeded = { assessment ->
                pendingCreditOverride = QuickActionPendingPurchaseOverride(
                  supplierId = supplierId,
                  invoiceNumber = invNum,
                  invoiceDate = invDate,
                  dueDate = dueDate,
                  items = items,
                  paidAmountPaise = paidAmount,
                  paymentMethod = method,
                  notes = notes,
                  applyAvailableAdvance = applyAdvance,
                  discountType = discountType,
                  discountValueRaw = discountRaw,
                  additionalChargesPaise = totalChargesPaise,
                  capitalizedAcquisitionChargesPaise = capChargesPaise,
                  nonInventoryChargesPaise = nonInvChargesPaise,
                  idempotencyKey = activeRequest.financialIdempotencyKey,
                  assessment = assessment
                )
              },
              onSuccess = {
                pendingCreditOverride = null
                overrideFailureError = null
                handleComplete("Purchase #$invNum saved.")
              },
              onError = onError
            )
          }
        )

        pendingCreditOverride?.let { pending ->
          val supName = suppliers.find { it.id == pending.supplierId }?.name ?: "Supplier #${pending.supplierId}"
          IceTrackAdaptiveDialog(
            title = "Supplier Credit Limit Exceeded",
            onDismiss = { pendingCreditOverride = null },
            isDestructive = true,
            confirmButtonText = "Override & Confirm",
            confirmEnabled = !isSubmitting,
            confirmTestTag = "confirm_purchase_credit_override_btn",
            onConfirm = {
              purchaseViewModel.createPurchaseInvoice(
                supplierId = pending.supplierId,
                invoiceNumber = pending.invoiceNumber,
                invoiceDate = pending.invoiceDate,
                dueDate = pending.dueDate,
                items = pending.items,
                paidAmountPaise = pending.paidAmountPaise,
                paymentMethod = pending.paymentMethod,
                notes = pending.notes,
                applyAvailableAdvance = pending.applyAvailableAdvance,
                allowCreditLimitOverride = true,
                discountType = pending.discountType,
                discountValueRaw = pending.discountValueRaw,
                additionalChargesPaise = pending.additionalChargesPaise,
                capitalizedAcquisitionChargesPaise = pending.capitalizedAcquisitionChargesPaise,
                nonInventoryChargesPaise = pending.nonInventoryChargesPaise,
                idempotencyKey = pending.idempotencyKey,
                onSuccess = {
                  pendingCreditOverride = null
                  overrideFailureError = null
                  handleComplete("Purchase #${pending.invoiceNumber} saved.")
                },
                onError = { err ->
                  pendingCreditOverride = null
                  overrideFailureError = err
                }
              )
            },
            dismissButtonText = "Cancel"
          ) {
            Text("Supplier: $supName", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = FigmaInk)
            Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(pending.assessment.creditLimitPaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaInk)
            Text("Current Payable: ${SubledgerCalculationEngine.formatPaise(pending.assessment.currentBalancePaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaMuted)
            Text("Projected Payable: ${SubledgerCalculationEngine.formatPaise(pending.assessment.projectedBalancePaise)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = FigmaRed)
            IceTrackWarningBanner(
              message = "Exceeded by ${SubledgerCalculationEngine.formatPaise(pending.assessment.exceededByPaise)}. Override supplier credit limit and confirm purchase?",
              isError = true
            )
          }
        }
      }

      QuickActionType.RECEIVE_PAYMENT -> {
        val customerBalances by salesViewModel.customerBalances.collectAsState()
        val customerAdvances by salesViewModel.customerAdvances.collectAsState()
        val customerUnpaidOpeningBalances by salesViewModel.customerUnpaidOpeningBalances.collectAsState()
        val salesInvoices by salesViewModel.salesInvoices.collectAsState()
        val isSubmitting by salesViewModel.isSubmitting.collectAsState()

        val initialCustomer = remember(customers, customerBalances) {
          customers.firstOrNull { (customerBalances[it.id] ?: 0L) > 0L } ?: customers.firstOrNull()
        }
        val advanceIdemKey = rememberSaveable(activeRequest.requestId) { UUID.randomUUID().toString() }
        val advanceAppliedAt = rememberSaveable(activeRequest.requestId) { System.currentTimeMillis() }

        if (initialCustomer != null) {
          ReceiveCustomerPaymentDialog(
            customer = initialCustomer,
            allCustomers = customers,
            customerBalances = customerBalances,
            customerAdvances = customerAdvances,
            customerUnpaidOpeningBalances = customerUnpaidOpeningBalances,
            allSalesInvoices = salesInvoices,
            isSubmitting = isSubmitting,
            externalOperationRef = activeRequest.financialIdempotencyKey,
            onDismiss = { handleCancel() },
            onApplyAdvance = { custId, useManual, manualInvoices, manualOb, onError ->
              salesViewModel.applyCustomerAdvance(
                customerId = custId,
                useManualAllocation = useManual,
                manualInvoiceAllocations = manualInvoices,
                manualOpeningBalancePaise = manualOb,
                appliedAt = advanceAppliedAt,
                idempotencyKey = advanceIdemKey,
                onSuccess = { applied ->
                  handleComplete("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)}.")
                },
                onError = onError
              )
            },
            onSubmit = { custId, amount, date, method, notes, opRef, useManual, manualInvoices, manualOb, onError ->
              salesViewModel.recordCustomerPayment(
                customerId = custId,
                amountPaise = amount,
                paymentDate = date,
                paymentMethod = method,
                notes = notes,
                operationRef = opRef,
                useManualAllocation = useManual,
                manualInvoiceAllocations = manualInvoices,
                manualOpeningBalancePaise = manualOb,
                idempotencyKey = opRef,
                onSuccess = { handleComplete("Customer payment recorded.") },
                onError = onError
              )
            }
          )
        }
      }

      QuickActionType.PAY_SUPPLIER -> {
        val supplierBalances by purchaseViewModel.supplierBalances.collectAsState()
        val supplierAdvances by purchaseViewModel.supplierAdvances.collectAsState()
        val supplierUnpaidOpeningBalances by purchaseViewModel.supplierUnpaidOpeningBalances.collectAsState()
        val invoices by purchaseViewModel.purchases.collectAsState()
        val isSubmitting by purchaseViewModel.isSubmitting.collectAsState()

        val initialSupplier = remember(suppliers, supplierBalances) {
          suppliers.firstOrNull { (supplierBalances[it.id] ?: 0L) > 0L } ?: suppliers.firstOrNull()
        }
        val advanceIdemKey = rememberSaveable(activeRequest.requestId) { UUID.randomUUID().toString() }
        val advanceAppliedAt = rememberSaveable(activeRequest.requestId) { System.currentTimeMillis() }

        if (initialSupplier != null) {
          RecordSupplierPaymentDialog(
            supplier = initialSupplier,
            allSuppliers = suppliers,
            supplierBalances = supplierBalances,
            supplierAdvances = supplierAdvances,
            supplierUnpaidOpeningBalances = supplierUnpaidOpeningBalances,
            allPurchaseInvoices = invoices,
            isSubmitting = isSubmitting,
            externalOperationRef = activeRequest.financialIdempotencyKey,
            onDismiss = { handleCancel() },
            onApplyAdvance = { supId, useManual, manualInvoices, manualOb, onError ->
              purchaseViewModel.applySupplierAdvance(
                supplierId = supId,
                useManualAllocation = useManual,
                manualInvoiceAllocations = manualInvoices,
                manualOpeningBalancePaise = manualOb,
                appliedAt = advanceAppliedAt,
                idempotencyKey = advanceIdemKey,
                onSuccess = { applied ->
                  handleComplete("Applied supplier advance of ${SubledgerCalculationEngine.formatPaise(applied)}.")
                },
                onError = onError
              )
            },
            onSubmit = { supId, amount, date, method, notes, opRef, useManual, manualInvoices, manualOb, onError ->
              purchaseViewModel.recordSupplierPayment(
                supplierId = supId,
                amountPaise = amount,
                paymentDate = date,
                paymentMethod = method,
                notes = notes,
                operationRef = opRef,
                useManualAllocation = useManual,
                manualInvoiceAllocations = manualInvoices,
                manualOpeningBalancePaise = manualOb,
                idempotencyKey = opRef,
                onSuccess = { handleComplete("Supplier payment recorded.") },
                onError = onError
              )
            }
          )
        }
      }

      QuickActionType.ADD_PRODUCT -> {
        val formState by productViewModel.formState.collectAsState()
        val customCatalogCategories by productViewModel.customCatalogCategories.collectAsState()
        val allSuppliers by productViewModel.allSuppliers.collectAsState()
        var initializedRequestId by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(activeRequest.requestId) {
          productViewModel.openAddDialog()
          initializedRequestId = activeRequest.requestId
        }

        if (initializedRequestId == activeRequest.requestId) {
          AddEditProductDialog(
            formState = formState,
            existingCustomCategories = customCatalogCategories,
            allSuppliers = allSuppliers,
            onDismiss = {
              productViewModel.dismissZeroPriceConfirmation()
              handleCancel()
            },
            onSave = {
              productViewModel.saveProduct {
                handleComplete("Product saved.")
              }
            },
            onConfirmZeroPriceSave = {
              productViewModel.saveProduct(confirmZeroPrices = true) {
                handleComplete("Product saved.")
              }
            },
            onDismissZeroPriceDialog = productViewModel::dismissZeroPriceConfirmation,
            onUpdateForm = productViewModel::updateForm
          )
        }
      }

      QuickActionType.ADD_EXPENSE -> {
        val isSubmitting by expenseViewModel.isSubmitting.collectAsState()

        RecordExpenseDialog(
          isSubmitting = isSubmitting,
          onDismiss = { handleCancel() },
          onSubmit = { cat, amount, date, method, ref, notes, onError ->
            expenseViewModel.recordExpense(
              category = cat,
              amountPaise = amount,
              expenseDate = date,
              paymentMethod = method,
              referenceNumber = ref,
              notes = notes,
              idempotencyKey = activeRequest.financialIdempotencyKey,
              onSuccess = { handleComplete("Expense recorded.") },
              onError = onError
            )
          }
        )
      }

      QuickActionType.ADD_SHOP -> {
        val formState by customerViewModel.formState.collectAsState()
        val allProducts by customerViewModel.allProducts.collectAsState()
        val allProductUnits by customerViewModel.allProductUnits.collectAsState()
        var initializedRequestId by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(activeRequest.requestId) {
          customerViewModel.openAddDialog()
          initializedRequestId = activeRequest.requestId
        }

        if (initializedRequestId == activeRequest.requestId) {
          AddEditCustomerDialog(
            formState = formState,
            allProducts = allProducts,
            allProductUnits = allProductUnits,
            onDismiss = {
              customerViewModel.dismissZeroPriceConfirmation()
              handleCancel()
            },
            onSave = {
              customerViewModel.saveCustomer {
                handleComplete("Retail shop saved.")
              }
            },
            onConfirmZeroPriceSave = {
              customerViewModel.saveCustomer(confirmZeroPrices = true) {
                handleComplete("Retail shop saved.")
              }
            },
            onDismissZeroPriceDialog = customerViewModel::dismissZeroPriceConfirmation,
            onUpdateForm = customerViewModel::updateForm,
            onSetCustomPrice = customerViewModel::setCustomPrice,
            onSetCustomBoxPrice = customerViewModel::setCustomBoxPrice
          )
        }
      }

      QuickActionType.ADD_SUPPLIER -> {
        val formState by supplierViewModel.formState.collectAsState()
        val allProducts by supplierViewModel.allProducts.collectAsState()
        val allProductUnits by supplierViewModel.allProductUnits.collectAsState()
        var initializedRequestId by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(activeRequest.requestId) {
          supplierViewModel.openAddDialog()
          initializedRequestId = activeRequest.requestId
        }

        if (initializedRequestId == activeRequest.requestId) {
          AddEditSupplierDialog(
            formState = formState,
            allProducts = allProducts,
            allProductUnits = allProductUnits,
            onDismiss = {
              supplierViewModel.dismissZeroPriceConfirmation()
              handleCancel()
            },
            onSave = {
              supplierViewModel.saveSupplier {
                handleComplete("Supplier saved.")
              }
            },
            onConfirmZeroPriceSave = {
              supplierViewModel.saveSupplier(confirmZeroPrices = true) {
                handleComplete("Supplier saved.")
              }
            },
            onDismissZeroPriceDialog = supplierViewModel::dismissZeroPriceConfirmation,
            onUpdateForm = supplierViewModel::updateForm,
            onSetProductPieceCost = supplierViewModel::setProductPieceCost,
            onSetProductBoxCost = supplierViewModel::setProductBoxCost,
            onSetProductSupplierCode = supplierViewModel::setProductSupplierCode,
            onTogglePreferredProduct = supplierViewModel::togglePreferredProduct
          )
        }
      }
    }
  }
}
