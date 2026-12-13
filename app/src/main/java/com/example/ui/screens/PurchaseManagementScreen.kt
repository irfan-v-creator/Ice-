package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.util.UUID
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import com.example.domain.engine.CostAllocationEngine
import com.example.domain.engine.CreditLimitAssessment
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.PurchaseLineAllocationInput
import com.example.domain.engine.ResolvedUnitRate
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.ui.components.CurrencyText
import com.example.ui.components.EmptyStateView
import com.example.ui.components.EntitySearchSelectorDialog
import com.example.ui.components.EntitySearchSelectorField
import com.example.ui.components.FormErrorBanner
import com.example.ui.components.FormSectionCard
import com.example.ui.components.FullScreenFormModal
import com.example.ui.components.InvoiceDiscountAndChargesInputs
import com.example.ui.components.SearchPickerOption
import com.example.ui.components.UnitTypeSelectorRow
import com.example.ui.components.ZeroPriceConfirmationDialog
import com.example.ui.components.convertQuantityToPieces
import com.example.ui.components.formatPricingSourceLabel
import com.example.ui.components.formatUnitQuantitySummary
import com.example.ui.theme.FigmaAmber
import com.example.ui.theme.FigmaBackground
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaNavy
import com.example.ui.theme.FigmaRed
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite
import com.example.ui.viewmodel.PurchaseItemDraft
import com.example.ui.viewmodel.PurchaseViewModel
import androidx.compose.material.icons.filled.Edit
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.mutableStateMapOf

private data class PendingPurchaseCreditOverride(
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

@Composable
fun PurchaseManagementScreen(
  viewModel: PurchaseViewModel,
  modifier: Modifier = Modifier
) {
  val invoices by viewModel.purchases.collectAsState()
  val suppliers by viewModel.suppliers.collectAsState()
  val allSuppliers by viewModel.allSuppliersIncludingArchived.collectAsState()
  val products by viewModel.products.collectAsState()
  val allProducts by viewModel.allProductsIncludingArchived.collectAsState()
  val supplierBalances by viewModel.supplierBalances.collectAsState()
  val supplierAdvances by viewModel.supplierAdvances.collectAsState()
  val supplierUnpaidOpeningBalances by viewModel.supplierUnpaidOpeningBalances.collectAsState()
  val productUnitsMap by viewModel.productUnitsMap.collectAsState()
  val productSuppliersMap by viewModel.productSuppliersMap.collectAsState()
  val isSubmitting by viewModel.isSubmitting.collectAsState()
  val selectedPurchaseDetail by viewModel.selectedPurchaseDetail.collectAsState()
  val overdueOnlyFilter by viewModel.overdueOnlyFilter.collectAsState()
  val context = LocalContext.current

  var showNewInvoiceDialog by remember { mutableStateOf(false) }
  var pendingCreditOverride by remember { mutableStateOf<PendingPurchaseCreditOverride?>(null) }
  var overrideFailureError by remember { mutableStateOf<String?>(null) }
  var showPaymentDialog by remember { mutableStateOf<Supplier?>(null) }
  var showEditDetailDialog by remember { mutableStateOf(false) }
  var showReturnDetailDialog by remember { mutableStateOf(false) }
  var showCancelDetailDialog by remember { mutableStateOf(false) }
  var newPurchaseIdempotencyKey by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()

  Scaffold(
    containerColor = FigmaBackground,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    floatingActionButton = {
      FloatingActionButton(
        onClick = {
          overrideFailureError = null
          pendingCreditOverride = null
          newPurchaseIdempotencyKey = UUID.randomUUID().toString()
          showNewInvoiceDialog = true
        },
        containerColor = FigmaTeal,
        contentColor = FigmaWhite,
        modifier = Modifier.testTag("new_purchase_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "New Purchase")
      }
    },
    modifier = modifier.fillMaxSize()
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(FigmaBackground)
        .padding(padding)
        .padding(horizontal = 24.dp, vertical = 12.dp)
        .testTag("purchase_screen"),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      // Header Section
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(
          modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp)
        ) {
          Text(
            text = "Purchases & Inward",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = FigmaInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "Receive batches & payables",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        Button(
          onClick = {
            if (suppliers.isNotEmpty()) {
              showPaymentDialog = suppliers.first()
            } else {
              scope.launch {
                snackbarHostState.showSnackbar("Add a supplier first to record a payment.")
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = FigmaSoftTeal, contentColor = FigmaTeal),
          shape = RoundedCornerShape(8.dp),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("pay_supplier_header_btn")
        ) {
          Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = "Pay Supplier",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
          )
        }
      }

      val displayedInvoices = remember(invoices, overdueOnlyFilter) {
        if (!overdueOnlyFilter) {
          invoices
        } else {
          val now = System.currentTimeMillis()
          invoices.filter { inv ->
            inv.invoiceStatus == InvoiceStatus.ACTIVE &&
              inv.paymentStatus != PaymentStatus.PAID &&
              inv.balanceDuePaise > 0L &&
              PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, now)
          }
        }
      }

      if (overdueOnlyFilter) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaRed.copy(alpha = 0.08f),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaRed.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .testTag("purchase_overdue_filter_banner")
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "Showing overdue supplier bills (${displayedInvoices.size})",
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.SemiBold,
              color = FigmaRed,
              modifier = Modifier.weight(1f)
            )
            TextButton(
              onClick = { viewModel.setOverdueOnlyFilter(false) },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("purchase_clear_overdue_filter_btn")
            ) {
              Text("Show All", color = FigmaTeal, fontWeight = FontWeight.SemiBold)
            }
          }
        }
      }

      if (displayedInvoices.isEmpty()) {
        EmptyStateView(
          icon = Icons.Default.ShoppingCart,
          title = if (overdueOnlyFilter) "No Overdue Supplier Bills" else "No Purchases Recorded",
          message = if (overdueOnlyFilter) {
            "All unpaid supplier bills are within their due dates."
          } else {
            "Tap '+ New Purchase' to record a purchase invoice from a factory supplier."
          }
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          items(displayedInvoices, key = { it.id }) { invoice ->
            val supplier = allSuppliers.find { it.id == invoice.supplierId } ?: suppliers.find { it.id == invoice.supplierId }
            PurchaseInvoiceCard(
              invoice = invoice,
              supplierName = invoice.partyNameSnapshot.ifBlank { supplier?.name ?: "Supplier #${invoice.supplierId}" },
              onClick = {
                showEditDetailDialog = false
                showReturnDetailDialog = false
                showCancelDetailDialog = false
                viewModel.loadPurchaseDetail(invoice.id)
              }
            )
          }
        }
      }
    }
  }

  // Create Purchase Invoice Dialog
  if (showNewInvoiceDialog) {
    CreatePurchaseInvoiceDialog(
      suppliers = suppliers,
      products = products,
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
      onGenerateInvoiceNumber = { viewModel.generateNextInvoiceNumber() },
      onGetProductUnit = { prodId -> viewModel.getProductUnit(prodId) },
      onDismiss = {
        pendingCreditOverride = null
        overrideFailureError = null
        showNewInvoiceDialog = false
      },
      onSubmit = { supplierId, invNum, invDate, dueDate, items, paidAmount, method, notes, applyAdvance, discountType, discountRaw, capChargesPaise, nonInvChargesPaise, onError ->
        overrideFailureError = null
        val totalChargesPaise = capChargesPaise + nonInvChargesPaise
        viewModel.createPurchaseInvoice(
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
          idempotencyKey = newPurchaseIdempotencyKey,
          onCreditLimitExceeded = { assessment ->
            pendingCreditOverride = PendingPurchaseCreditOverride(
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
              idempotencyKey = newPurchaseIdempotencyKey,
              assessment = assessment
            )
          },
          onSuccess = {
            pendingCreditOverride = null
            overrideFailureError = null
            newPurchaseIdempotencyKey = UUID.randomUUID().toString()
            showNewInvoiceDialog = false
          },
          onError = onError
        )
      }
    )
  }

  pendingCreditOverride?.let { pending ->
    val supName = suppliers.find { it.id == pending.supplierId }?.name ?: "Supplier #${pending.supplierId}"
    com.example.ui.components.IceTrackAdaptiveDialog(
      title = "Supplier Credit Limit Exceeded",
      onDismiss = { pendingCreditOverride = null },
      isDestructive = true,
      confirmButtonText = "Override & Confirm",
      confirmEnabled = !isSubmitting,
      confirmTestTag = "confirm_purchase_credit_override_btn",
      onConfirm = {
        viewModel.createPurchaseInvoice(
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
            newPurchaseIdempotencyKey = UUID.randomUUID().toString()
            showNewInvoiceDialog = false
          },
          onError = { err ->
            pendingCreditOverride = null
            overrideFailureError = err
            scope.launch { snackbarHostState.showSnackbar(err) }
          }
        )
      },
      dismissButtonText = "Cancel"
    ) {
      Text("Supplier: $supName", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = FigmaInk)
      Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(pending.assessment.creditLimitPaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaInk)
      Text("Current Payable: ${SubledgerCalculationEngine.formatPaise(pending.assessment.currentBalancePaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaMuted)
      Text("Projected Payable: ${SubledgerCalculationEngine.formatPaise(pending.assessment.projectedBalancePaise)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = FigmaRed)
      com.example.ui.components.IceTrackWarningBanner(
        message = "Exceeded by ${SubledgerCalculationEngine.formatPaise(pending.assessment.exceededByPaise)}. Override supplier credit limit and confirm purchase?",
        isError = true
      )
    }
  }

  // Record Supplier Payment Dialog
  showPaymentDialog?.let { currentSupplier ->
    val advanceIdemKey = rememberSaveable(currentSupplier.id) { UUID.randomUUID().toString() }
    val advanceAppliedAt = rememberSaveable(currentSupplier.id) { System.currentTimeMillis() }
    RecordSupplierPaymentDialog(
      supplier = currentSupplier,
      allSuppliers = suppliers,
      supplierBalances = supplierBalances,
      supplierAdvances = supplierAdvances,
      supplierUnpaidOpeningBalances = supplierUnpaidOpeningBalances,
      allPurchaseInvoices = invoices,
      isSubmitting = isSubmitting,
      onDismiss = { showPaymentDialog = null },
      onApplyAdvance = { supId, useManual, manualInvoices, manualOb, onError ->
        viewModel.applySupplierAdvance(
          supplierId = supId,
          useManualAllocation = useManual,
          manualInvoiceAllocations = manualInvoices,
          manualOpeningBalancePaise = manualOb,
          appliedAt = advanceAppliedAt,
          idempotencyKey = advanceIdemKey,
          onSuccess = { applied ->
            showPaymentDialog = null
            scope.launch {
              snackbarHostState.showSnackbar("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)} to unpaid bills.")
            }
          },
          onError = onError
        )
      },
      onSubmit = { supId, amount, date, method, notes, opRef, useManual, manualInvoices, manualOb, onError ->
        viewModel.recordSupplierPayment(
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
          onSuccess = { showPaymentDialog = null },
          onError = onError
        )
      }
    )
  }

  selectedPurchaseDetail?.let { detail ->
    if (!showEditDetailDialog && !showReturnDetailDialog && !showCancelDetailDialog) {
      PurchaseInvoiceDetailDialog(
        detail = detail,
        onDismiss = { viewModel.dismissPurchaseDetail() },
        onEditClick = { showEditDetailDialog = true },
        onReturnClick = { showReturnDetailDialog = true },
        onCancelClick = { showCancelDetailDialog = true },
        onShareClick = {
          try {
            val intent = Intent(Intent.ACTION_SEND).apply {
              type = "text/plain"
              putExtra(Intent.EXTRA_SUBJECT, "Purchase Invoice #${detail.invoice.invoiceNumber}")
              putExtra(Intent.EXTRA_TEXT, viewModel.formatPurchaseInvoiceSummary(detail))
            }
            context.startActivity(Intent.createChooser(intent, "Share Purchase Invoice"))
          } catch (_: Exception) {
            scope.launch { snackbarHostState.showSnackbar("No app available to share invoice text.") }
          }
        }
      )
    }

    if (showEditDetailDialog) {
      val editIdemKey = rememberSaveable(detail.invoice.id, detail.invoice.revisionVersion) { UUID.randomUUID().toString() }
      EditPurchaseInvoiceDialog(
        detail = detail,
        suppliers = allSuppliers.ifEmpty { suppliers },
        products = allProducts.ifEmpty { products },
        isSubmitting = isSubmitting,
        onGetProductUnit = { productId -> viewModel.getProductUnit(productId) },
        onDismiss = { showEditDetailDialog = false },
        onSubmit = { req, onErr ->
          val reqWithKey = if (req.idempotencyKey.isNullOrBlank()) req.copy(idempotencyKey = editIdemKey) else req
          viewModel.editPurchaseInvoice(
            request = reqWithKey,
            onSuccess = {
              showEditDetailDialog = false
              scope.launch { snackbarHostState.showSnackbar("Purchase #${detail.invoice.invoiceNumber} updated.") }
            },
            onError = onErr
          )
        }
      )
    }

    if (showReturnDetailDialog) {
      val returnIdemKey = rememberSaveable(detail.invoice.id, detail.invoice.revisionVersion) { UUID.randomUUID().toString() }
      PurchaseReturnDialog(
        detail = detail,
        isSubmitting = isSubmitting,
        onDismiss = { showReturnDetailDialog = false },
        onSubmit = { lines, settlement, method, reason, notes, onErr ->
          viewModel.createPurchaseReturn(
            purchaseInvoiceId = detail.invoice.id,
            lines = lines,
            settlementType = settlement,
            refundPaymentMethod = method,
            reason = reason,
            notes = notes,
            idempotencyKey = returnIdemKey,
            onSuccess = {
              showReturnDetailDialog = false
              scope.launch { snackbarHostState.showSnackbar("Purchase return recorded cleanly.") }
            },
            onError = onErr
          )
        }
      )
    }

    if (showCancelDetailDialog) {
      val cancelIdemKey = rememberSaveable(detail.invoice.id, detail.invoice.revisionVersion) { UUID.randomUUID().toString() }
      CancelInvoiceDialog(
        invoiceNumber = detail.invoice.invoiceNumber,
        paidAmountPaise = detail.invoice.paidAmountPaise,
        partyLabel = detail.invoice.partyNameSnapshot.ifBlank { detail.supplier?.name ?: "Supplier" },
        isSubmitting = isSubmitting,
        onDismiss = { showCancelDetailDialog = false },
        onConfirm = { reason, mode, onErr ->
          viewModel.cancelPurchaseInvoice(
            invoiceId = detail.invoice.id,
            reason = reason,
            paymentMode = mode,
            idempotencyKey = cancelIdemKey,
            onSuccess = {
              showCancelDetailDialog = false
              scope.launch { snackbarHostState.showSnackbar("Purchase #${detail.invoice.invoiceNumber} cancelled.") }
            },
            onError = onErr
          )
        }
      )
    }
  }
}

@Composable
fun PurchaseInvoiceCard(
  invoice: PurchaseInvoice,
  supplierName: String,
  onClick: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .clickable(onClick = onClick)
  ) {
    Column(modifier = Modifier.padding(14.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(
          modifier = Modifier
            .weight(1f)
            .padding(end = 8.dp)
        ) {
          Text(
            text = "Invoice #${invoice.invoiceNumber}",
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = FigmaInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "$supplierName · ${SubledgerCalculationEngine.formatDate(invoice.invoiceDate)}",
            fontSize = 12.sp,
            color = FigmaMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        val isCancelled = invoice.invoiceStatus == InvoiceStatus.CANCELLED
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = if (isCancelled) {
            FigmaRed.copy(alpha = 0.14f)
          } else when (invoice.paymentStatus) {
            PaymentStatus.PAID -> FigmaSoftTeal
            PaymentStatus.PARTIALLY_PAID -> FigmaAmber.copy(alpha = 0.15f)
            PaymentStatus.UNPAID -> FigmaRed.copy(alpha = 0.12f)
          }
        ) {
          Text(
            text = if (isCancelled) "Cancelled" else invoice.paymentStatus.displayName,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isCancelled) {
              FigmaRed
            } else when (invoice.paymentStatus) {
              PaymentStatus.PAID -> FigmaTeal
              PaymentStatus.PARTIALLY_PAID -> FigmaAmber
              PaymentStatus.UNPAID -> FigmaRed
            }
          )
        }
      }

      Spacer(modifier = Modifier.height(10.dp))
      HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)
      Spacer(modifier = Modifier.height(8.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column {
          Text(text = "Total Amount", fontSize = 11.sp, color = FigmaMuted)
          Text(
            text = SubledgerCalculationEngine.formatPaise(invoice.totalAmountPaise),
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = FigmaInk
          )
        }

        Column(horizontalAlignment = Alignment.End) {
          Text(text = "Balance Due", fontSize = 11.sp, color = FigmaMuted)
          Text(
            text = SubledgerCalculationEngine.formatPaise(invoice.balanceDuePaise),
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = if (invoice.balanceDuePaise > 0) FigmaRed else FigmaTeal
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreatePurchaseInvoiceDialog(
  suppliers: List<Supplier>,
  products: List<Product>,
  supplierBalances: Map<Long, Long> = emptyMap(),
  supplierAdvances: Map<Long, Long> = emptyMap(),
  productUnitsMap: Map<Long, ProductUnit> = emptyMap(),
  productSuppliersMap: Map<Pair<Long, Long>, ProductSupplier> = emptyMap(),
  isSubmitting: Boolean = false,
  externalErrorMessage: String? = null,
  onClearExternalError: () -> Unit = {},
  onGenerateInvoiceNumber: suspend () -> String = { "PUR-${System.currentTimeMillis() % 100000}" },
  onGetProductUnit: suspend (Long) -> ProductUnit? = { null },
  onDismiss: () -> Unit,
  onSubmit: (
    supplierId: Long,
    invoiceNumber: String,
    invoiceDate: Long,
    dueDate: Long,
    items: List<PurchaseItemDraft>,
    paidAmountPaise: Long,
    paymentMethod: PaymentMethod?,
    notes: String,
    applyAvailableAdvance: Boolean,
    discountType: DiscountType,
    discountValueRaw: Long,
    capitalizedAcquisitionChargesPaise: Long,
    nonInventoryChargesPaise: Long,
    onError: (String) -> Unit
  ) -> Unit
) {
  val initialNow = rememberSaveable { System.currentTimeMillis() }
  var selectedSupplierId by rememberSaveable { mutableStateOf(suppliers.firstOrNull()?.id ?: 0L) }
  var invoiceNumber by rememberSaveable { mutableStateOf("") }
  var invoiceDate by rememberSaveable { mutableStateOf(initialNow) }
  var dueDateManuallyEdited by rememberSaveable { mutableStateOf(false) }
  var dueDate by rememberSaveable {
    mutableStateOf(
      PaymentAllocationEngine.calculateDueDate(
        initialNow,
        suppliers.firstOrNull()?.creditTermsDays ?: 15
      )
    )
  }
  var notes by rememberSaveable { mutableStateOf("") }
  var paidAmountRupees by rememberSaveable { mutableStateOf("0") }
  var paymentMethod by remember { mutableStateOf(PaymentMethod.CASH) }
  var applyAvailableAdvance by rememberSaveable { mutableStateOf(true) }
  var discountType by remember { mutableStateOf(DiscountType.NONE) }
  var discountValueText by rememberSaveable { mutableStateOf("0") }
  var additionalChargesText by rememberSaveable { mutableStateOf("0") }
  var nonInventoryChargesText by rememberSaveable { mutableStateOf("0") }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  var showSupplierPicker by remember { mutableStateOf(false) }
  var showProductPicker by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    if (invoiceNumber.isBlank()) {
      invoiceNumber = onGenerateInvoiceNumber()
    }
  }

  val items = remember { mutableStateListOf<PurchaseItemDraft>() }
  val unitCache = remember { mutableStateMapOf<Long, ProductUnit?>() }

  var selectedProductId by rememberSaveable { mutableStateOf(products.firstOrNull()?.id ?: 0L) }
  var selectedUnitType by remember { mutableStateOf(UnitType.PIECE) }
  var batchNumberInput by rememberSaveable { mutableStateOf("B-${(100..999).random()}") }
  var quantityInput by rememberSaveable { mutableStateOf("") }
  var costInput by rememberSaveable { mutableStateOf("") }
  var itemDiscountInput by rememberSaveable { mutableStateOf("0") }
  var expiryDate by rememberSaveable { mutableStateOf(initialNow + (90 * 86400000L)) }
  var isManualRateOverride by rememberSaveable { mutableStateOf(false) }
  var activePricingSourceKind by remember { mutableStateOf<PricingSourceKind?>(null) }
  var overrideResetBanner by remember { mutableStateOf<String?>(null) }
  var lastResolutionContext by remember { mutableStateOf<Triple<Long, Long, UnitType>?>(null) }
  var lastMasterSignature by remember { mutableStateOf<String?>(null) }
  var suppressAutoResolveOnce by remember { mutableStateOf(false) }
  var pendingMasterSyncPrompt by remember { mutableStateOf<ResolvedUnitRate?>(null) }
  var pendingZeroPriceLine by remember { mutableStateOf<PurchaseItemDraft?>(null) }
  var pendingZeroTotalSubmit by remember { mutableStateOf<List<Long>?>(null) }
  var editingItemIndex by remember { mutableStateOf<Int?>(null) }

  LaunchedEffect(selectedProductId) {
    if (selectedProductId != 0L && !productUnitsMap.containsKey(selectedProductId) && !unitCache.containsKey(selectedProductId)) {
      unitCache[selectedProductId] = onGetProductUnit(selectedProductId)
    }
  }

  val selectedSupplier = suppliers.find { it.id == selectedSupplierId }
  val selectedProduct = products.find { it.id == selectedProductId }
  val selectedProductUnit = productUnitsMap[selectedProductId] ?: unitCache[selectedProductId]
  val piecesPerBox = (selectedProductUnit?.piecesPerBox ?: 1).coerceAtLeast(1)
  val boxesPerCarton = (selectedProductUnit?.boxesPerCarton ?: 1).coerceAtLeast(1)

  val liveSupplierMapping = if (selectedSupplierId != 0L && selectedProductId != 0L) {
    productSuppliersMap[selectedProductId to selectedSupplierId]
  } else null

  fun resolveSupplierUnitRateForUi(
    prod: Product,
    unit: ProductUnit?,
    mapping: ProductSupplier?,
    unitType: UnitType
  ): ResolvedUnitRate {
    val effectiveUnit = unit ?: ProductUnit(productId = prod.id, piecesPerBox = 1, boxesPerCarton = 1)
    return PricingResolutionEngine.resolveSupplierUnitCost(
      product = prod,
      productUnit = effectiveUnit,
      supplierMapping = mapping,
      unitType = unitType
    )
  }

  val liveResolution = remember(selectedProduct, selectedProductUnit, liveSupplierMapping, selectedUnitType) {
    selectedProduct?.let { prod ->
      runCatching {
        resolveSupplierUnitRateForUi(prod, selectedProductUnit, liveSupplierMapping, selectedUnitType)
      }.getOrNull()
    }
  }

  val currentMasterSignature = remember(selectedProduct, selectedProductUnit, liveSupplierMapping) {
    if (selectedProduct == null) {
      ""
    } else {
      "${selectedProduct.defaultPurchasePricePaise}|${selectedProduct.defaultPurchasePricePerBoxPaise}|" +
        "${selectedProductUnit?.piecesPerBox}|${selectedProductUnit?.boxesPerCarton}|" +
        "${liveSupplierMapping?.purchaseCostPaise}|${liveSupplierMapping?.purchaseCostPerBoxPaise}"
    }
  }

  LaunchedEffect(selectedSupplierId, selectedProductId, selectedUnitType, currentMasterSignature) {
    val prod = selectedProduct ?: return@LaunchedEffect
    if (selectedSupplierId == 0L) return@LaunchedEffect
    val ctx = Triple(selectedSupplierId, selectedProductId, selectedUnitType)
    if (suppressAutoResolveOnce) {
      suppressAutoResolveOnce = false
      lastResolutionContext = ctx
      lastMasterSignature = currentMasterSignature
      return@LaunchedEffect
    }

    val resolved = resolveSupplierUnitRateForUi(prod, selectedProductUnit, liveSupplierMapping, selectedUnitType)
    val contextChanged = lastResolutionContext != null && lastResolutionContext != ctx
    val masterChanged = lastMasterSignature != null && lastMasterSignature != currentMasterSignature

    when {
      contextChanged -> {
        if (isManualRateOverride) {
          overrideResetBanner = "Manual cost cleared when switching context; auto-resolved new ${selectedUnitType.shortName} cost."
        } else {
          overrideResetBanner = null
        }
        isManualRateOverride = false
        costInput = SubledgerCalculationEngine.formatPaiseForInput(resolved.ratePaise)
        activePricingSourceKind = resolved.sourceKind
      }
      lastResolutionContext == null -> {
        costInput = SubledgerCalculationEngine.formatPaiseForInput(resolved.ratePaise)
        activePricingSourceKind = resolved.sourceKind
      }
      masterChanged && !isManualRateOverride -> {
        costInput = SubledgerCalculationEngine.formatPaiseForInput(resolved.ratePaise)
        activePricingSourceKind = resolved.sourceKind
        overrideResetBanner = "Master cost or pack size updated; active rate refreshed."
      }
      masterChanged && isManualRateOverride -> {
        pendingMasterSyncPrompt = resolved
      }
    }
    lastResolutionContext = ctx
    lastMasterSignature = currentMasterSignature
  }

  // Keep already-added auto-resolved purchase draft lines synchronized if master cost / pack sizes change live
  LaunchedEffect(products, productUnitsMap, productSuppliersMap, selectedSupplierId) {
    if (items.isEmpty()) return@LaunchedEffect
    var refreshedAny = false
    for (idx in items.indices) {
      val draft = items[idx]
      val liveProd = products.find { it.id == draft.product.id } ?: continue
      val liveUnit = productUnitsMap[liveProd.id] ?: unitCache[liveProd.id]
      val mapping = if (selectedSupplierId != 0L) productSuppliersMap[liveProd.id to selectedSupplierId] else null
      val ppb = (liveUnit?.piecesPerBox ?: draft.piecesPerBoxSnapshot ?: 1).coerceAtLeast(1)
      val bpc = (liveUnit?.boxesPerCarton ?: draft.boxesPerCartonSnapshot ?: 1).coerceAtLeast(1)
      val newPieces = convertQuantityToPieces(draft.unitQuantity, draft.unitType, ppb, bpc)

      if (!draft.isManualRateOverride) {
        val resolved = resolveSupplierUnitRateForUi(liveProd, liveUnit, mapping, draft.unitType)
        val unitMultiplier = convertQuantityToPieces(1, draft.unitType, ppb, bpc).coerceAtLeast(1)
        val newUnitCost = if (draft.unitType == UnitType.PIECE) {
          resolved.ratePaise
        } else {
          (resolved.ratePaise + unitMultiplier / 2) / unitMultiplier
        }
        if (
          draft.unitRatePaise != resolved.ratePaise ||
          draft.quantityPieces != newPieces ||
          draft.piecesPerBoxSnapshot != liveUnit?.piecesPerBox ||
          draft.boxesPerCartonSnapshot != liveUnit?.boxesPerCarton
        ) {
          val maxDisc = Math.multiplyExact(draft.unitQuantity.toLong(), resolved.ratePaise)
          items[idx] = draft.copy(
            product = liveProd,
            quantityPieces = newPieces,
            costPerPiecePaise = newUnitCost,
            unitRatePaise = resolved.ratePaise,
            itemDiscountPaise = draft.itemDiscountPaise.coerceAtMost(maxDisc),
            pricingSourceKind = resolved.sourceKind,
            piecesPerBoxSnapshot = liveUnit?.piecesPerBox,
            boxesPerCartonSnapshot = liveUnit?.boxesPerCarton
          )
          refreshedAny = true
        }
      } else if (
        draft.quantityPieces != newPieces ||
        draft.piecesPerBoxSnapshot != liveUnit?.piecesPerBox ||
        draft.boxesPerCartonSnapshot != liveUnit?.boxesPerCarton
      ) {
        items[idx] = draft.copy(
          product = liveProd,
          quantityPieces = newPieces,
          piecesPerBoxSnapshot = liveUnit?.piecesPerBox,
          boxesPerCartonSnapshot = liveUnit?.boxesPerCarton
        )
        refreshedAny = true
      }
    }
    if (refreshedAny) {
      overrideResetBanner = "Draft purchase items synchronized with updated master cost / pack sizes."
    }
  }

  val selectedBalancePaise = supplierBalances[selectedSupplierId] ?: 0L
  val selectedAdvancePaise = supplierAdvances[selectedSupplierId] ?: 0L

  val subtotalPaise = items.sumOf { it.lineTotalPaise }
  val discRawPreview = when (discountType) {
    DiscountType.NONE -> 0L
    DiscountType.FLAT -> SubledgerCalculationEngine.parseRupeesToPaiseOrNull(discountValueText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
    DiscountType.PERCENT -> runCatching { SubledgerCalculationEngine.parsePercentToBasisPoints(discountValueText) }.getOrDefault(0L)
  }
  val capChargesPaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(additionalChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
  val nonInvChargesPaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(nonInventoryChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
  val totalAdditionalPreview = capChargesPaisePreview + nonInvChargesPaisePreview
  val computedTotals = SubledgerCalculationEngine.computeInvoiceTotals(
    subtotalPaise = subtotalPaise,
    discountType = discountType,
    discountValueRaw = discRawPreview,
    additionalChargesPaise = totalAdditionalPreview
  )
  val totalAmountPaise = computedTotals.totalAmountPaise
  val allocationPreview = remember(items.toList(), computedTotals.discountAmountPaise, capChargesPaisePreview, nonInvChargesPaisePreview) {
    if (items.isEmpty()) {
      null
    } else {
      CostAllocationEngine.allocatePurchaseLandedCost(
        lines = items.map { draft ->
          PurchaseLineAllocationInput(
            grossLineTotalPaise = draft.grossLineTotalPaise,
            itemDiscountPaise = draft.itemDiscountPaise,
            quantityPieces = draft.quantityPieces
          )
        },
        invoiceDiscountPaise = computedTotals.discountAmountPaise,
        capitalizedAcquisitionChargesPaise = capChargesPaisePreview,
        nonInventoryChargesPaise = nonInvChargesPaisePreview
      )
    }
  }

  fun commitDraftLine(draft: PurchaseItemDraft) {
    val editIdx = editingItemIndex
    if (editIdx != null && editIdx in items.indices) {
      items[editIdx] = draft
      editingItemIndex = null
    } else {
      items.add(draft)
    }
    quantityInput = ""
    itemDiscountInput = "0"
    selectedUnitType = UnitType.PIECE
    isManualRateOverride = false
    overrideResetBanner = null
    batchNumberInput = "B-${(100..999).random()}"
    errorMessage = null
  }

  fun executeSubmit(
    parsedDiscRaw: Long,
    parsedCapCharges: Long,
    parsedNonInvCharges: Long,
    paidPaise: Long
  ) {
    errorMessage = null
    onSubmit(
      selectedSupplierId,
      invoiceNumber.trim(),
      invoiceDate,
      dueDate,
      items.toList(),
      paidPaise,
      if (paidPaise > 0) paymentMethod else null,
      notes.trim(),
      applyAvailableAdvance,
      discountType,
      parsedDiscRaw,
      parsedCapCharges,
      parsedNonInvCharges
    ) { err ->
      errorMessage = err
    }
  }

  val hasUnsavedChanges = items.isNotEmpty() ||
    quantityInput.isNotBlank() ||
    notes.isNotBlank() ||
    (paidAmountRupees.isNotBlank() && paidAmountRupees != "0") ||
    (discountValueText.isNotBlank() && discountValueText != "0") ||
    (additionalChargesText.isNotBlank() && additionalChargesText != "0") ||
    (nonInventoryChargesText.isNotBlank() && nonInventoryChargesText != "0")

  FullScreenFormModal(
    title = "New Purchase Invoice",
    subtitle = "Stock receipt, landed cost & supplier payable",
    primaryButtonText = if (isSubmitting) "Saving..." else "Confirm & Receive Stock",
    primaryEnabled = !isSubmitting,
    primaryTestTag = "purchase_submit_btn",
    modalTestTag = "purchase_form_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (selectedSupplierId == 0L) {
        errorMessage = "Please select a supplier"
        return@FullScreenFormModal
      }
      if (invoiceNumber.isBlank()) {
        errorMessage = "Invoice number cannot be empty"
        return@FullScreenFormModal
      }
      if (items.isEmpty()) {
        errorMessage = "Please add at least one line item"
        return@FullScreenFormModal
      }
      val parsedDiscRaw = when (discountType) {
        DiscountType.NONE -> 0L
        DiscountType.FLAT -> SubledgerCalculationEngine.parseRupeesToPaiseOrNull(discountValueText, allowNegative = false, allowEmptyAsZero = true)
          ?: run {
            errorMessage = "Invalid flat discount amount"
            return@FullScreenFormModal
          }
        DiscountType.PERCENT -> runCatching { SubledgerCalculationEngine.parsePercentToBasisPoints(discountValueText) }
          .getOrElse {
            errorMessage = "Invalid percent discount (0 - 100%)"
            return@FullScreenFormModal
          }
      }
      val parsedCapCharges = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(additionalChargesText, allowNegative = false, allowEmptyAsZero = true)
        ?: run {
          errorMessage = "Invalid capitalized acquisition charges amount"
          return@FullScreenFormModal
        }
      val parsedNonInvCharges = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(nonInventoryChargesText, allowNegative = false, allowEmptyAsZero = true)
        ?: run {
          errorMessage = "Invalid non-inventory charges amount"
          return@FullScreenFormModal
        }
      val paidPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
        paidAmountRupees,
        allowNegative = false,
        allowEmptyAsZero = true
      )
      if (paidPaise == null) {
        errorMessage = "Please enter a valid initial payment amount"
        return@FullScreenFormModal
      }
      if (dueDate < invoiceDate) {
        errorMessage = "Due date cannot be earlier than invoice date"
        return@FullScreenFormModal
      }

      val finalTotals = SubledgerCalculationEngine.computeInvoiceTotals(
        subtotalPaise = subtotalPaise,
        discountType = discountType,
        discountValueRaw = parsedDiscRaw,
        additionalChargesPaise = parsedCapCharges + parsedNonInvCharges
      )
      if (finalTotals.totalAmountPaise == 0L) {
        pendingZeroTotalSubmit = listOf(parsedDiscRaw, parsedCapCharges, parsedNonInvCharges, paidPaise)
        return@FullScreenFormModal
      }

      executeSubmit(parsedDiscRaw, parsedCapCharges, parsedNonInvCharges, paidPaise)
    }
  ) {
    FormSectionCard(
      title = "1. Supplier & Invoice Dates",
      subtitle = "Select supplier and verify billing timeline"
    ) {
      EntitySearchSelectorField(
        label = "Supplier *",
        selectedTitle = selectedSupplier?.name ?: "",
        selectedSubtitle = selectedSupplier?.let { sup ->
          val limitStr = if (sup.creditLimitPaise > 0L) SubledgerCalculationEngine.formatPaise(sup.creditLimitPaise) else "Unlimited"
          "Payable: ${SubledgerCalculationEngine.formatPaise(selectedBalancePaise)} · Terms ${sup.creditTermsDays}d · Limit $limitStr"
        },
        buttonTestTag = "purchase_supplier_picker_btn",
        placeholder = "Select a supplier",
        onClick = { showSupplierPicker = true }
      )

      if (selectedAdvancePaise > 0L) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
        ) {
          Text(
            text = "Available Supplier Advance Credit: ${SubledgerCalculationEngine.formatPaise(selectedAdvancePaise)}",
            style = MaterialTheme.typography.labelMedium,
            color = FigmaTeal,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(8.dp)
          )
        }
      }

      OutlinedTextField(
        value = invoiceNumber,
        onValueChange = {
          invoiceNumber = it
          errorMessage = null
          onClearExternalError()
        },
        label = { Text("Invoice Number / Ref") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("purchase_invoice_number_input")
      )

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        IceTrackDatePickerField(
          label = "Invoice Date",
          dateMillis = invoiceDate,
          onDateSelected = { millis ->
            invoiceDate = millis
            if (!dueDateManuallyEdited) {
              dueDate = PaymentAllocationEngine.calculateDueDate(
                millis,
                selectedSupplier?.creditTermsDays ?: 15
              )
            }
          },
          modifier = Modifier.weight(1f),
          testTagValue = "purchase_invoice_date_picker"
        )
        IceTrackDatePickerField(
          label = "Due Date",
          dateMillis = dueDate,
          onDateSelected = { millis ->
            dueDateManuallyEdited = true
            dueDate = millis
          },
          modifier = Modifier.weight(1f),
          testTagValue = "purchase_due_date_picker"
        )
      }
    }

    FormSectionCard(
      title = if (editingItemIndex != null) "2. Edit Batch Line Item" else "2. Add Product Batch Item",
      subtitle = "Enter quantity and supplier cost in Pieces, Boxes, or Cartons"
    ) {
      EntitySearchSelectorField(
        label = "Product *",
        selectedTitle = selectedProduct?.let { "${it.name} (${it.sku})" } ?: "",
        selectedSubtitle = "1 Box = $piecesPerBox pcs · 1 Carton = ${piecesPerBox * boxesPerCarton} pcs",
        buttonTestTag = "purchase_product_picker_btn",
        placeholder = "Select a product",
        onClick = { showProductPicker = true }
      )

      UnitTypeSelectorRow(
        selectedUnit = selectedUnitType,
        piecesPerBox = piecesPerBox,
        boxesPerCarton = boxesPerCarton,
        tagPrefix = "purchase_unit",
        onSelectUnit = { selectedUnitType = it }
      )

      val rateUnitSuffix = when (selectedUnitType) {
        UnitType.PIECE -> "₹/pc"
        UnitType.BOX -> "₹/Box"
        UnitType.CARTON -> "₹/Ctn"
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = if (isManualRateOverride) FigmaAmber.copy(alpha = 0.14f) else FigmaSoftTeal,
          modifier = Modifier
            .semantics(mergeDescendants = true) {}
            .testTag("purchase_rate_source_badge")
        ) {
          Text(
            text = formatPricingSourceLabel(activePricingSourceKind, isManualRateOverride),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (isManualRateOverride) FigmaAmber else FigmaTeal,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
        if (isManualRateOverride && liveResolution != null) {
          TextButton(
            onClick = {
              isManualRateOverride = false
              costInput = SubledgerCalculationEngine.formatPaiseForInput(liveResolution.ratePaise)
              activePricingSourceKind = liveResolution.sourceKind
              overrideResetBanner = null
            },
            modifier = Modifier.defaultMinSize(minHeight = 32.dp)
          ) {
            Text("Reset Auto Cost", fontSize = 11.sp, color = FigmaTeal)
          }
        }
      }

      overrideResetBanner?.let { banner ->
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaAmber.copy(alpha = 0.12f),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaAmber.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .testTag("purchase_override_reset_notice")
        ) {
          Text(
            text = banner,
            style = MaterialTheme.typography.labelSmall,
            color = FigmaInk,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
          )
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = batchNumberInput,
          onValueChange = { batchNumberInput = it; errorMessage = null },
          label = { Text("Batch #") },
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
        val qtyLabel = when (selectedUnitType) {
          UnitType.PIECE -> "Pieces"
          UnitType.BOX -> "Boxes"
          UnitType.CARTON -> "Cartons"
        }
        OutlinedTextField(
          value = quantityInput,
          onValueChange = { quantityInput = it; errorMessage = null },
          label = { Text(qtyLabel) },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("purchase_qty_input")
        )
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = costInput,
          onValueChange = {
            costInput = it
            isManualRateOverride = true
            activePricingSourceKind = PricingSourceKind.MANUAL_OVERRIDE
            overrideResetBanner = null
            errorMessage = null
          },
          label = { Text("Cost ($rateUnitSuffix)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("purchase_rate_input")
        )
        IceTrackDatePickerField(
          label = "Expiry Date",
          dateMillis = expiryDate,
          onDateSelected = { expiryDate = it },
          modifier = Modifier.weight(1f),
          testTagValue = "purchase_expiry_date_picker"
        )
      }

      OutlinedTextField(
        value = itemDiscountInput,
        onValueChange = { itemDiscountInput = it; errorMessage = null },
        label = { Text("Line Discount (₹ Optional)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("purchase_item_discount_input")
      )

      val previewUnitQty = quantityInput.trim().toIntOrNull() ?: 0
      val previewPieces = convertQuantityToPieces(previewUnitQty, selectedUnitType, piecesPerBox, boxesPerCarton)
      val previewRatePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(costInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
      val previewItemDiscPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(itemDiscountInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
      val previewMultiplier = convertQuantityToPieces(1, selectedUnitType, piecesPerBox, boxesPerCarton).coerceAtLeast(1)
      val previewGross = runCatching { Math.multiplyExact(previewUnitQty.toLong(), previewRatePaise) }.getOrDefault(0L)
      val previewNet = (previewGross - previewItemDiscPaise).coerceAtLeast(0L)

      if (selectedUnitType != UnitType.PIECE && costInput.isNotBlank()) {
        val approxPiecePaise = (previewRatePaise + previewMultiplier / 2) / previewMultiplier
        Text(
          text = "Equivalent: ~${SubledgerCalculationEngine.formatPaise(approxPiecePaise)}/pc ($previewMultiplier pcs/${selectedUnitType.shortName})",
          style = MaterialTheme.typography.labelSmall,
          color = FigmaMuted,
          modifier = Modifier.testTag("purchase_piece_equivalent_label")
        )
      }

      if (previewUnitQty > 0) {
        Text(
          text = if (selectedUnitType != UnitType.PIECE) {
            "Converted: $previewPieces pcs · Line net: ${SubledgerCalculationEngine.formatPaise(previewNet)}"
          } else {
            "Line net: ${SubledgerCalculationEngine.formatPaise(previewNet)}"
          },
          style = MaterialTheme.typography.labelSmall,
          color = FigmaTeal,
          fontWeight = FontWeight.SemiBold
        )
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        listOf(30, 90, 180).forEach { days ->
          FilterChip(
            selected = false,
            onClick = { expiryDate = invoiceDate + (days * 86400000L) },
            label = { Text("+${days}d", fontSize = 11.sp) },
            modifier = Modifier.testTag("purchase_expiry_preset_${days}d")
          )
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        if (editingItemIndex != null) {
          OutlinedButton(
            onClick = {
              editingItemIndex = null
              quantityInput = ""
              itemDiscountInput = "0"
              isManualRateOverride = false
              batchNumberInput = "B-${(100..999).random()}"
            },
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) {
            Text("Cancel Edit", color = FigmaMuted)
          }
        }
        Button(
          onClick = {
            val prod = products.find { it.id == selectedProductId }
            val unitQty = quantityInput.trim().toIntOrNull()
            val ratePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
              costInput,
              allowNegative = false,
              allowEmptyAsZero = false
            )
            val lineDiscPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
              itemDiscountInput,
              allowNegative = false,
              allowEmptyAsZero = true
            )

            if (prod == null || unitQty == null || unitQty <= 0 || batchNumberInput.isBlank()) {
              errorMessage = "Please enter valid product, batch #, and positive quantity."
              return@Button
            }
            if (ratePaise == null) {
              errorMessage = "Please enter a valid cost (enter 0 only for intentionally free stock)."
              return@Button
            }
            if (lineDiscPaise == null) {
              errorMessage = "Please enter a valid line discount amount."
              return@Button
            }
            val grossPaise = try {
              Math.multiplyExact(unitQty.toLong(), ratePaise)
            } catch (_: ArithmeticException) {
              errorMessage = "Purchase line total exceeds supported numeric limit."
              return@Button
            }
            if (lineDiscPaise > grossPaise) {
              errorMessage = "Line discount cannot exceed line amount."
              return@Button
            }
            if (expiryDate <= invoiceDate) {
              errorMessage = "Expiry date must be after the invoice date."
              return@Button
            }

            val qtyPieces = convertQuantityToPieces(unitQty, selectedUnitType, piecesPerBox, boxesPerCarton)
            val multiplier = convertQuantityToPieces(1, selectedUnitType, piecesPerBox, boxesPerCarton).coerceAtLeast(1)
            val approxPiecePaise = if (selectedUnitType == UnitType.PIECE) {
              ratePaise
            } else {
              (ratePaise + multiplier / 2) / multiplier
            }
            val netPaise = grossPaise - lineDiscPaise
            val draft = PurchaseItemDraft(
              product = prod,
              batchNumber = batchNumberInput.trim(),
              expiryDate = expiryDate,
              quantityPieces = qtyPieces,
              costPerPiecePaise = approxPiecePaise,
              unitType = selectedUnitType,
              unitQuantity = unitQty,
              unitRatePaise = ratePaise,
              itemDiscountPaise = lineDiscPaise,
              pricingSourceKind = if (isManualRateOverride) {
                PricingSourceKind.MANUAL_OVERRIDE
              } else {
                activePricingSourceKind ?: liveResolution?.sourceKind
              },
              piecesPerBoxSnapshot = selectedProductUnit?.piecesPerBox,
              boxesPerCartonSnapshot = selectedProductUnit?.boxesPerCarton,
              isManualRateOverride = isManualRateOverride
            )

            if (ratePaise == 0L || netPaise == 0L) {
              pendingZeroPriceLine = draft
              return@Button
            }
            commitDraftLine(draft)
          },
          colors = ButtonDefaults.buttonColors(containerColor = FigmaNavy, contentColor = FigmaWhite),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
        ) {
          Text(if (editingItemIndex != null) "Update Line Item" else "+ Add Line Item")
        }
      }
    }

    if (items.isNotEmpty()) {
      FormSectionCard(
        title = "3. Invoice Items & Settlement",
        subtitle = "${items.size} batch item(s) ready to receive",
        badgeText = SubledgerCalculationEngine.formatPaise(totalAmountPaise)
      ) {
        items.forEachIndexed { idx, item ->
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = FigmaBackground,
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(
                modifier = Modifier
                  .weight(1f)
                  .padding(end = 8.dp)
              ) {
                Text(
                  text = "${item.product.name} · Batch ${item.batchNumber}",
                  style = MaterialTheme.typography.labelLarge,
                  color = FigmaInk,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                val unitRateLabel = "${SubledgerCalculationEngine.formatPaise(item.unitRatePaise)}/${item.unitType.shortName}"
                Text(
                  text = "${formatUnitQuantitySummary(item.unitQuantity, item.unitType, item.quantityPieces)} @ $unitRateLabel · Exp ${SubledgerCalculationEngine.formatDate(item.expiryDate)}",
                  style = MaterialTheme.typography.bodySmall,
                  color = FigmaMuted,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                val discInfo = if (item.itemDiscountPaise > 0L) " · Disc -${SubledgerCalculationEngine.formatPaise(item.itemDiscountPaise)}" else ""
                Text(
                  text = "Line Net: ${SubledgerCalculationEngine.formatPaise(item.lineTotalPaise)}$discInfo",
                  style = MaterialTheme.typography.labelMedium,
                  color = FigmaInk,
                  fontWeight = FontWeight.Bold
                )
                if (item.pricingSourceKind != null) {
                  Text(
                    text = formatPricingSourceLabel(item.pricingSourceKind, item.isManualRateOverride),
                    style = MaterialTheme.typography.labelSmall,
                    color = FigmaTeal
                  )
                }
              }
              Row {
                IconButton(
                  onClick = {
                    editingItemIndex = idx
                    suppressAutoResolveOnce = true
                    selectedProductId = item.product.id
                    selectedUnitType = item.unitType
                    quantityInput = item.unitQuantity.toString()
                    batchNumberInput = item.batchNumber
                    costInput = SubledgerCalculationEngine.formatPaiseForInput(item.unitRatePaise)
                    itemDiscountInput = SubledgerCalculationEngine.formatPaiseForInput(item.itemDiscountPaise)
                    expiryDate = item.expiryDate
                    isManualRateOverride = item.isManualRateOverride
                    activePricingSourceKind = item.pricingSourceKind
                    overrideResetBanner = null
                  },
                  modifier = Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                ) {
                  Icon(Icons.Default.Edit, contentDescription = "Edit Line", tint = FigmaTeal, modifier = Modifier.size(18.dp))
                }
                IconButton(
                  onClick = {
                    if (editingItemIndex == idx) editingItemIndex = null
                    items.removeAt(idx)
                  },
                  modifier = Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                ) {
                  Icon(Icons.Default.Delete, contentDescription = "Remove", tint = FigmaRed, modifier = Modifier.size(18.dp))
                }
              }
            }
          }
        }

        HorizontalDivider(thickness = 1.dp, color = FigmaLine)

        InvoiceDiscountAndChargesInputs(
          discountType = discountType,
          discountValueText = discountValueText,
          additionalChargesText = additionalChargesText,
          tagPrefix = "purchase",
          chargesLabel = "Capitalized Freight / Handling (₹)",
          onDiscountTypeChange = { discountType = it; errorMessage = null; onClearExternalError() },
          onDiscountValueChange = { discountValueText = it; errorMessage = null; onClearExternalError() },
          onAdditionalChargesChange = { additionalChargesText = it; errorMessage = null; onClearExternalError() }
        )

        OutlinedTextField(
          value = nonInventoryChargesText,
          onValueChange = { nonInventoryChargesText = it; errorMessage = null; onClearExternalError() },
          label = { Text("Non-Inventory Supplier Charges (₹)") },
          supportingText = { Text("Service / admin fees excluded from inventory cost valuation", fontSize = 11.sp, color = FigmaMuted) },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("purchase_non_inventory_charges_input")
        )

        if (allocationPreview?.isZeroValueFreightReclassified == true) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = FigmaAmber.copy(alpha = 0.12f),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaAmber.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
              .testTag("purchase_zero_value_freight_notice")
          ) {
            Text(
              text = "Zero-Value Merchandise Freight (Option B): Net merchandise is ₹0.00, so freight (${SubledgerCalculationEngine.formatPaise(capChargesPaisePreview)}) is reclassified as Non-Inventory Expense and excluded from inventory valuation.",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaInk,
              fontWeight = FontWeight.Medium,
              modifier = Modifier.padding(10.dp)
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
            .semantics(mergeDescendants = true) {}
            .testTag("purchase_landed_cost_summary")
        ) {
          val netMerchandise = allocationPreview?.netMerchandiseAfterDiscountPaise ?: (computedTotals.subtotalPaise - computedTotals.discountAmountPaise).coerceAtLeast(0L)
          val capitalizedAllocated = allocationPreview?.capitalizedChargesAllocatedPaise ?: capChargesPaisePreview
          val inventoryLandedCost = allocationPreview?.totalEffectiveLandedCostPaise ?: (netMerchandise + capitalizedAllocated)
          val nonInvExpenseTotal = allocationPreview?.nonInventoryChargesTotalPaise ?: nonInvChargesPaisePreview

          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Subtotal (After Line Disc.)", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
              Text(SubledgerCalculationEngine.formatPaise(computedTotals.subtotalPaise), style = MaterialTheme.typography.bodySmall, color = FigmaInk)
            }
            if (computedTotals.discountAmountPaise > 0L) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Invoice Discount", style = MaterialTheme.typography.bodySmall, color = FigmaTeal)
                Text("-${SubledgerCalculationEngine.formatPaise(computedTotals.discountAmountPaise)}", style = MaterialTheme.typography.bodySmall, color = FigmaTeal)
              }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Net Merchandise", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
              Text(SubledgerCalculationEngine.formatPaise(netMerchandise), style = MaterialTheme.typography.bodySmall, color = FigmaInk)
            }
            if (capitalizedAllocated > 0L) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Capitalized Acquisition Charges", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
                Text("+${SubledgerCalculationEngine.formatPaise(capitalizedAllocated)}", style = MaterialTheme.typography.bodySmall, color = FigmaInk)
              }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Inventory Acquisition Cost", style = MaterialTheme.typography.labelMedium, color = FigmaNavy, fontWeight = FontWeight.SemiBold)
              Text(SubledgerCalculationEngine.formatPaise(inventoryLandedCost), style = MaterialTheme.typography.labelMedium, color = FigmaNavy, fontWeight = FontWeight.SemiBold)
            }
            if (nonInvExpenseTotal > 0L) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Non-Inventory Expense", style = MaterialTheme.typography.labelMedium, color = FigmaAmber, fontWeight = FontWeight.SemiBold)
                Text("+${SubledgerCalculationEngine.formatPaise(nonInvExpenseTotal)}", style = MaterialTheme.typography.labelMedium, color = FigmaAmber, fontWeight = FontWeight.SemiBold)
              }
            }
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(
                text = "Total Supplier Payable:",
                style = MaterialTheme.typography.titleSmall,
                color = FigmaInk,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = SubledgerCalculationEngine.formatPaise(totalAmountPaise),
                style = MaterialTheme.typography.titleSmall,
                color = FigmaInk,
                fontWeight = FontWeight.Bold
              )
            }
          }
        }

        if (selectedAdvancePaise > 0L) {
          val applicableAdv = kotlin.math.min(selectedAdvancePaise, totalAmountPaise)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable {
                applyAvailableAdvance = !applyAvailableAdvance
                onClearExternalError()
              },
            verticalAlignment = Alignment.CenterVertically
          ) {
            Checkbox(
              checked = applyAvailableAdvance,
              onCheckedChange = {
                applyAvailableAdvance = it
                onClearExternalError()
              },
              colors = CheckboxDefaults.colors(checkedColor = FigmaTeal)
            )
            Text(
              text = "Apply available advance (${SubledgerCalculationEngine.formatPaise(applicableAdv)})",
              fontSize = 12.sp,
              fontWeight = FontWeight.SemiBold,
              color = FigmaTeal
            )
          }
        }

        OutlinedTextField(
          value = paidAmountRupees,
          onValueChange = {
            paidAmountRupees = it
            errorMessage = null
            onClearExternalError()
          },
          label = { Text("Initial Payment Made (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier.fillMaxWidth()
        )

        val advAppliedPreview = if (applyAvailableAdvance) kotlin.math.min(selectedAdvancePaise, totalAmountPaise) else 0L
        val netAfterAdvancePreview = (totalAmountPaise - advAppliedPreview).coerceAtLeast(0L)
        val parsedCashPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(paidAmountRupees, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        if (parsedCashPaise > netAfterAdvancePreview && totalAmountPaise > 0L) {
          val excessAdv = parsedCashPaise - netAfterAdvancePreview
          Text(
            text = "Excess payment of ${SubledgerCalculationEngine.formatPaise(excessAdv)} will be saved as Supplier Advance.",
            fontSize = 11.sp,
            color = FigmaTeal,
            fontWeight = FontWeight.Medium
          )
        }

        Text(text = "Payment Method:", fontSize = 12.sp, color = FigmaMuted)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          PaymentMethod.values().forEach { method ->
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = if (paymentMethod == method) FigmaTeal else FigmaWhite,
              modifier = Modifier
                .border(1.dp, if (paymentMethod == method) FigmaTeal else FigmaLine, RoundedCornerShape(8.dp))
                .clickable {
                  paymentMethod = method
                  onClearExternalError()
                }
                .testTag("purchase_payment_method_${method.name}")
                .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
              Text(
                text = method.displayName,
                fontSize = 12.sp,
                color = if (paymentMethod == method) FigmaWhite else FigmaInk
              )
            }
          }
        }

        OutlinedTextField(
          value = notes,
          onValueChange = { notes = it },
          label = { Text("Notes / Remarks (Optional)") },
          modifier = Modifier.fillMaxWidth()
        )
      }
    }

    val displayedError = errorMessage ?: externalErrorMessage
    FormErrorBanner(errorMessage = displayedError, testTagValue = "purchase_dialog_error")
  }

  pendingZeroPriceLine?.let { pendingLine ->
    ZeroPriceConfirmationDialog(
      zeroPriceLabels = listOf(
        "${pendingLine.product.name} (${pendingLine.unitQuantity} ${pendingLine.unitType.shortName}, Net ${SubledgerCalculationEngine.formatPaise(pendingLine.lineTotalPaise)})"
      ),
      title = "Confirm ₹0.00 Purchase Line",
      introText = "This purchase batch has a ₹0.00 supplier cost or 100% line discount:",
      hintText = "Confirm only if this batch is intentionally free of charge (e.g., bonus/promotional stock).",
      confirmButtonText = "Confirm Free Batch",
      onConfirm = {
        pendingZeroPriceLine = null
        commitDraftLine(pendingLine)
      },
      onDismiss = { pendingZeroPriceLine = null }
    )
  }

  pendingZeroTotalSubmit?.let { params ->
    val (discRaw, capCharges, nonInvCharges, paid) = params
    ZeroPriceConfirmationDialog(
      zeroPriceLabels = listOf("Purchase #$invoiceNumber — Total Payable ₹0.00"),
      title = "Confirm ₹0.00 Total Purchase",
      introText = "The total supplier payable for this purchase invoice is ₹0.00:",
      hintText = "Stock will be received at ₹0.00 valuation. Confirm only if this ₹0.00 purchase invoice is intentional.",
      confirmButtonText = "Save ₹0.00 Purchase",
      onConfirm = {
        pendingZeroTotalSubmit = null
        executeSubmit(discRaw, capCharges, nonInvCharges, paid)
      },
      onDismiss = { pendingZeroTotalSubmit = null }
    )
  }

  pendingMasterSyncPrompt?.let { freshResolved ->
    com.example.ui.components.IceTrackAdaptiveDialog(
      title = "Master Cost Changed",
      onDismiss = { pendingMasterSyncPrompt = null },
      dialogTestTag = "rate_override_confirm_dialog",
      confirmButtonText = "Use New Master Cost",
      confirmTestTag = "confirm_reset_auto_rate_btn",
      onConfirm = {
        pendingMasterSyncPrompt = null
        isManualRateOverride = false
        costInput = SubledgerCalculationEngine.formatPaiseForInput(freshResolved.ratePaise)
        activePricingSourceKind = freshResolved.sourceKind
        overrideResetBanner = "Applied updated master ${selectedUnitType.shortName} cost."
      },
      dismissButtonText = "Keep Manual Override",
      dismissTestTag = "confirm_keep_override_btn"
    ) {
      Text(
        text = "Master supplier cost or pack size for ${selectedProduct?.name ?: "this item"} was updated while you had a manual override active.",
        style = MaterialTheme.typography.bodyMedium,
        color = FigmaInk
      )
      Text(
        text = "New Auto Cost: ${SubledgerCalculationEngine.formatPaise(freshResolved.ratePaise)}/${selectedUnitType.shortName}",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = FigmaTeal
      )
    }
  }

  if (showSupplierPicker) {
    EntitySearchSelectorDialog(
      title = "Select Supplier",
      options = suppliers.map { sup ->
        SearchPickerOption(
          item = sup,
          id = sup.id,
          title = sup.name,
          subtitle = sup.contactPerson.ifBlank { sup.phoneNumber },
          badge = "Due ${SubledgerCalculationEngine.formatPaise(supplierBalances[sup.id] ?: 0L)}"
        )
      },
      selectedId = selectedSupplierId,
      searchTag = "purchase_supplier_search",
      itemTagPrefix = "purchase_supplier_option",
      onDismiss = { showSupplierPicker = false },
      onSelect = { sup ->
        selectedSupplierId = sup.id
        if (!dueDateManuallyEdited) {
          dueDate = PaymentAllocationEngine.calculateDueDate(invoiceDate, sup.creditTermsDays)
        }
        errorMessage = null
        onClearExternalError()
        showSupplierPicker = false
      }
    )
  }

  if (showProductPicker) {
    EntitySearchSelectorDialog(
      title = "Select Product",
      options = products.map { prod ->
        SearchPickerOption(
          item = prod,
          id = prod.id,
          title = prod.name,
          subtitle = "SKU: ${prod.sku} · ${prod.category}",
          badge = SubledgerCalculationEngine.formatPaise(prod.defaultPurchasePricePaise)
        )
      },
      selectedId = selectedProductId,
      searchTag = "purchase_product_search",
      itemTagPrefix = "purchase_product_option",
      onDismiss = { showProductPicker = false },
      onSelect = { prod ->
        selectedProductId = prod.id
        showProductPicker = false
      }
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecordSupplierPaymentDialog(
  supplier: Supplier,
  allSuppliers: List<Supplier>,
  supplierBalances: Map<Long, Long> = emptyMap(),
  supplierAdvances: Map<Long, Long> = emptyMap(),
  supplierUnpaidOpeningBalances: Map<Long, Long> = emptyMap(),
  allPurchaseInvoices: List<PurchaseInvoice> = emptyList(),
  isSubmitting: Boolean = false,
  externalOperationRef: String? = null,
  onDismiss: () -> Unit,
  onApplyAdvance: (
    supplierId: Long,
    useManualAllocation: Boolean,
    manualInvoiceAllocations: Map<Long, Long>,
    manualOpeningBalancePaise: Long,
    onError: (String) -> Unit
  ) -> Unit = { _, _, _, _, _ -> },
  onSubmit: (
    supplierId: Long,
    amountPaise: Long,
    paymentDate: Long,
    paymentMethod: PaymentMethod,
    notes: String,
    operationRef: String,
    useManualAllocation: Boolean,
    manualInvoiceAllocations: Map<Long, Long>,
    manualOpeningBalancePaise: Long,
    onError: (String) -> Unit
  ) -> Unit
) {
  val activeSuppliers = remember(allSuppliers, supplier) {
    val source = if (allSuppliers.isNotEmpty()) allSuppliers else listOf(supplier)
    source.filter { it.isActive }
  }
  val dialogSessionKey = externalOperationRef?.takeIf { it.isNotBlank() } ?: "sup_${supplier.id}"
  var selectedSupId by rememberSaveable(dialogSessionKey) { mutableStateOf(supplier.id) }
  var showSupplierPicker by remember { mutableStateOf(false) }
  var amountInput by rememberSaveable(dialogSessionKey) { mutableStateOf("") }
  var paymentDate by rememberSaveable(dialogSessionKey) { mutableStateOf(System.currentTimeMillis()) }
  var selectedMethod by remember { mutableStateOf(PaymentMethod.UPI) }
  var notes by rememberSaveable(dialogSessionKey) { mutableStateOf("") }
  var useManualAllocation by rememberSaveable(dialogSessionKey) { mutableStateOf(false) }
  val generatedOperationRef = rememberSaveable(dialogSessionKey) { UUID.randomUUID().toString() }
  val operationRef = externalOperationRef?.takeIf { it.isNotBlank() } ?: generatedOperationRef
  var submitInFlight by remember { mutableStateOf(false) }
  var errorText by remember { mutableStateOf<String?>(null) }

  val currentSup = activeSuppliers.find { it.id == selectedSupId }
    ?: activeSuppliers.find { it.id == supplier.id }
    ?: activeSuppliers.firstOrNull()
  val effectiveSupId = currentSup?.id
  var manualObInput by remember(effectiveSupId) { mutableStateOf("") }
  var manualInvInputs by remember(effectiveSupId) { mutableStateOf<Map<Long, String>>(emptyMap()) }
  val currentDue = effectiveSupId?.let { supplierBalances[it] } ?: 0L
  val currentAdvance = effectiveSupId?.let { supplierAdvances[it] } ?: 0L
  val currentOpeningDue = effectiveSupId?.let { supplierUnpaidOpeningBalances[it] } ?: 0L
  val unpaidBills = remember(allPurchaseInvoices, effectiveSupId) {
    if (effectiveSupId == null) {
      emptyList()
    } else {
      allPurchaseInvoices
        .filter {
          it.supplierId == effectiveSupId &&
            it.invoiceStatus == InvoiceStatus.ACTIVE &&
            it.paymentStatus != PaymentStatus.PAID &&
            it.balanceDuePaise > 0L
        }
        .sortedWith(compareBy<PurchaseInvoice> { it.invoiceDate }.thenBy { it.id })
    }
  }
  val hasOpenDuesForAdvance = unpaidBills.isNotEmpty() || currentOpeningDue > 0L

  fun supplierDisambiguation(sup: Supplier): String = listOfNotNull(
    sup.contactPerson.trim().takeIf { it.isNotEmpty() },
    sup.phoneNumber.trim().takeIf { it.isNotEmpty() },
    "ID #${sup.id}"
  ).joinToString(" • ")

  fun parseManualAllocationsOrError(): Triple<Long, Map<Long, Long>, String?> {
    if (!useManualAllocation) return Triple(0L, emptyMap(), null)
    val obPaise = if (manualObInput.isBlank()) {
      0L
    } else {
      val p = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(manualObInput, allowNegative = false, allowEmptyAsZero = true)
      if (p == null) return Triple(0L, emptyMap(), "Invalid opening balance allocation amount.")
      if (p > currentOpeningDue) return Triple(0L, emptyMap(), "Opening balance allocation exceeds remaining due.")
      p
    }
    val map = mutableMapOf<Long, Long>()
    val validById = unpaidBills.associateBy { it.id }
    for ((invId, txt) in manualInvInputs) {
      if (txt.isBlank()) continue
      val p = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(txt, allowNegative = false, allowEmptyAsZero = true)
        ?: return Triple(0L, emptyMap(), "Invalid amount entered for bill #$invId.")
      if (p > 0L) {
        val inv = validById[invId] ?: continue
        if (p > inv.balanceDuePaise) {
          return Triple(0L, emptyMap(), "Allocated amount for #${inv.invoiceNumber} exceeds remaining balance ${SubledgerCalculationEngine.formatPaise(inv.balanceDuePaise)}.")
        }
        map[invId] = p
      }
    }
    return Triple(obPaise, map, null)
  }

  val hasUnsavedChanges = amountInput.isNotBlank() ||
    notes.isNotBlank() ||
    manualObInput.isNotBlank() ||
    manualInvInputs.values.any { it.isNotBlank() }

  FullScreenFormModal(
    title = "Record Supplier Payment",
    subtitle = currentSup?.name ?: "No active supplier available",
    primaryButtonText = if (isSubmitting || submitInFlight) "Saving..." else "Record Payment",
    primaryEnabled = !isSubmitting && !submitInFlight && effectiveSupId != null,
    primaryTestTag = "confirm_supplier_payment_btn",
    modalTestTag = "record_supplier_payment_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (isSubmitting || submitInFlight) return@FullScreenFormModal
      val targetSupId = effectiveSupId
      if (targetSupId == null) {
        errorText = "Selected supplier is archived or unavailable."
        return@FullScreenFormModal
      }
      val paise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(amountInput)
      if (paise == null || paise <= 0L) {
        errorText = "Please enter a valid positive payment amount"
        return@FullScreenFormModal
      }
      val (obP, mapP, parseErr) = parseManualAllocationsOrError()
      if (parseErr != null) {
        errorText = parseErr
        return@FullScreenFormModal
      }
      if (useManualAllocation && (obP + mapP.values.sum()) > paise) {
        errorText = "Manual bill allocations exceed payment amount."
        return@FullScreenFormModal
      }
      errorText = null
      submitInFlight = true
      onSubmit(
        targetSupId,
        paise,
        paymentDate,
        selectedMethod,
        notes,
        operationRef,
        useManualAllocation,
        mapP,
        obP
      ) { err ->
        submitInFlight = false
        errorText = err
      }
    }
  ) {
    FormSectionCard(
      title = "Supplier & Payable Balance",
      badgeText = if (currentDue < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(currentDue))}" else "Due ${SubledgerCalculationEngine.formatPaise(currentDue)}",
      badgeColor = if (currentDue > 0L) FigmaRed else FigmaTeal
    ) {
      EntitySearchSelectorField(
        label = "Supplier",
        selectedTitle = currentSup?.name ?: "No active supplier",
        selectedSubtitle = buildString {
          if (currentSup != null) {
            append(supplierDisambiguation(currentSup))
            append(" • ")
          }
          append("Net Payable: ")
          append(if (currentDue < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(currentDue))}" else SubledgerCalculationEngine.formatPaise(currentDue))
          if (currentAdvance > 0L) {
            append(" • Advance: ${SubledgerCalculationEngine.formatPaise(currentAdvance)}")
          }
        },
        buttonTestTag = "supplier_payment_party_selector",
        onClick = { if (activeSuppliers.isNotEmpty()) showSupplierPicker = true }
      )

      if (currentAdvance > 0L && hasOpenDuesForAdvance && effectiveSupId != null) {
        OutlinedButton(
          onClick = {
            if (submitInFlight || isSubmitting) return@OutlinedButton
            val (obP, mapP, parseErr) = parseManualAllocationsOrError()
            if (parseErr != null) {
              errorText = parseErr
              return@OutlinedButton
            }
            submitInFlight = true
            onApplyAdvance(effectiveSupId, useManualAllocation, mapP, obP) { err ->
              submitInFlight = false
              errorText = err
            }
          },
          enabled = !isSubmitting && !submitInFlight,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("supplier_apply_advance_btn")
        ) {
          Text(
            text = if (useManualAllocation) {
              "Apply Existing Advance (${SubledgerCalculationEngine.formatPaise(currentAdvance)}) Manually"
            } else {
              "Apply Existing Advance (${SubledgerCalculationEngine.formatPaise(currentAdvance)})"
            },
            fontSize = 12.sp,
            color = FigmaTeal,
            fontWeight = FontWeight.SemiBold
          )
        }
      }
    }

    FormSectionCard(title = "Payment Amount & Date") {
      OutlinedTextField(
        value = amountInput,
        onValueChange = { amountInput = it; errorText = null },
        label = { Text("Payment Amount (₹)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("supplier_payment_amount_input")
      )

      val parsedAmt = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(amountInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
      if (parsedAmt > currentDue.coerceAtLeast(0L) && parsedAmt > 0L) {
        val excess = parsedAmt - currentDue.coerceAtLeast(0L)
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaSoftTeal,
          modifier = Modifier.fillMaxWidth()
        ) {
          Text(
            text = "Excess ${SubledgerCalculationEngine.formatPaise(excess)} above payables will be recorded as Supplier Advance.",
            fontSize = 12.sp,
            color = FigmaTeal,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(10.dp)
          )
        }
      }

      IceTrackDatePickerField(
        label = "Payment Date",
        dateMillis = paymentDate,
        onDateSelected = { paymentDate = it },
        modifier = Modifier.fillMaxWidth(),
        testTagValue = "supplier_payment_date_field"
      )
    }

    FormSectionCard(
      title = "Allocation Strategy",
      subtitle = "Auto FIFO clears oldest bills first, or pick exact bills below"
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        FilterChip(
          selected = !useManualAllocation,
          onClick = { useManualAllocation = false; errorText = null },
          label = { Text("Auto FIFO (Default)", fontSize = 12.sp) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FigmaSoftTeal,
            selectedLabelColor = FigmaTeal
          ),
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("supplier_alloc_mode_fifo")
        )
        FilterChip(
          selected = useManualAllocation,
          onClick = { useManualAllocation = true; errorText = null },
          label = { Text("Manual Bill", fontSize = 12.sp) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FigmaSoftTeal,
            selectedLabelColor = FigmaTeal
          ),
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("supplier_alloc_mode_manual")
        )
      }

      if (useManualAllocation) {
        val parsedAmt = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(amountInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        val (obP, mapP, _) = parseManualAllocationsOrError()
        val manualSum = obP + mapP.values.sum()

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaBackground,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(10.dp)
          ) {
            Text(
              text = "Specify exact amounts to allocate to purchase bills (leftover becomes Advance Credit):",
              fontSize = 12.sp,
              color = FigmaMuted
            )
            if (currentOpeningDue > 0L) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text("Opening Balance", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FigmaInk)
                  Text("Due: ${SubledgerCalculationEngine.formatPaise(currentOpeningDue)}", fontSize = 11.sp, color = FigmaMuted)
                }
                TextButton(
                  onClick = { manualObInput = SubledgerCalculationEngine.formatPaiseForInput(currentOpeningDue) },
                  modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                  Text("Full", fontSize = 12.sp, color = FigmaTeal)
                }
                OutlinedTextField(
                  value = manualObInput,
                  onValueChange = { manualObInput = it; errorText = null },
                  label = { Text("₹", fontSize = 11.sp) },
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                  singleLine = true,
                  modifier = Modifier
                    .width(108.dp)
                    .testTag("supplier_manual_alloc_opening")
                )
              }
            }
            if (unpaidBills.isEmpty() && currentOpeningDue <= 0L) {
              Text(
                text = "No unpaid purchase bills or opening dues found. Entire payment will be stored as Supplier Advance.",
                fontSize = 12.sp,
                color = FigmaTeal
              )
            } else {
              unpaidBills.forEach { inv ->
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(inv.invoiceNumber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FigmaInk)
                    Text(
                      "${SubledgerCalculationEngine.formatDate(inv.invoiceDate)} • Due ${SubledgerCalculationEngine.formatPaise(inv.balanceDuePaise)}",
                      fontSize = 11.sp,
                      color = FigmaMuted
                    )
                  }
                  TextButton(
                    onClick = {
                      manualInvInputs = manualInvInputs + (inv.id to SubledgerCalculationEngine.formatPaiseForInput(inv.balanceDuePaise))
                    },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("supplier_manual_fill_inv_${inv.id}")
                  ) {
                    Text("Full", fontSize = 12.sp, color = FigmaTeal)
                  }
                  OutlinedTextField(
                    value = manualInvInputs[inv.id] ?: "",
                    onValueChange = { txt ->
                      manualInvInputs = manualInvInputs + (inv.id to txt)
                      errorText = null
                    },
                    label = { Text("₹", fontSize = 11.sp) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                      .width(108.dp)
                      .testTag("supplier_manual_alloc_inv_${inv.id}")
                  )
                }
              }
            }
            Text(
              text = "Manual allocated: ${SubledgerCalculationEngine.formatPaise(manualSum)} of ${SubledgerCalculationEngine.formatPaise(parsedAmt)}",
              fontSize = 12.sp,
              color = if (parsedAmt in 1 until manualSum) FigmaRed else FigmaTeal,
              fontWeight = FontWeight.SemiBold
            )
          }
        }
      }
    }

    FormSectionCard(title = "Payment Method & Notes") {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        PaymentMethod.values().forEach { method ->
          FilterChip(
            selected = selectedMethod == method,
            onClick = { selectedMethod = method },
            label = { Text(method.displayName, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal
            ),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("supplier_payment_method_${method.name}")
          )
        }
      }

      OutlinedTextField(
        value = notes,
        onValueChange = { notes = it },
        label = { Text("Reference / Notes (e.g. UPI Ref, Cheque No.)") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormErrorBanner(errorMessage = errorText, testTagValue = "supplier_payment_error")
  }

  if (showSupplierPicker) {
    EntitySearchSelectorDialog(
      title = "Select Supplier",
      options = activeSuppliers.map { sup ->
        val bal = supplierBalances[sup.id] ?: 0L
        SearchPickerOption(
          item = sup,
          id = sup.id,
          title = sup.name,
          subtitle = supplierDisambiguation(sup),
          badge = if (bal < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(bal))}" else SubledgerCalculationEngine.formatPaise(bal)
        )
      },
      selectedId = effectiveSupId ?: -1L,
      searchTag = "supplier_payment_party_search",
      itemTagPrefix = "supplier_payment_party_option",
      onDismiss = { showSupplierPicker = false },
      onSelect = { sup ->
        selectedSupId = sup.id
        errorText = null
        showSupplierPicker = false
      }
    )
  }
}
