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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import kotlinx.coroutines.launch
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.util.UUID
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.LaunchedEffect
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.SalesRepository
import com.example.domain.engine.CreditLimitAssessment
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.ResolvedUnitRate
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Customer
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductUnit
import com.example.domain.model.SalesInvoice
import com.example.domain.model.UnitType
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
import com.example.ui.viewmodel.SalesItemDraft
import com.example.ui.viewmodel.SalesViewModel

private data class PendingSaleCreditOverride(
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

@Composable
fun SalesBillingScreen(
  viewModel: SalesViewModel,
  modifier: Modifier = Modifier
) {
  val salesInvoices by viewModel.salesInvoices.collectAsState()
  val customers by viewModel.customers.collectAsState()
  val allCustomers by viewModel.allCustomersIncludingArchived.collectAsState()
  val products by viewModel.products.collectAsState()
  val allProducts by viewModel.allProductsIncludingArchived.collectAsState()
  val stockedBatches by viewModel.stockedBatches.collectAsState()
  val customerBalances by viewModel.customerBalances.collectAsState()
  val customerAdvances by viewModel.customerAdvances.collectAsState()
  val customerUnpaidOpeningBalances by viewModel.customerUnpaidOpeningBalances.collectAsState()
  val overdueByCustomer by viewModel.overdueByCustomer.collectAsState()
  val productUnitsMap by viewModel.productUnitsMap.collectAsState()
  val customerProductPricesMap by viewModel.customerProductPricesMap.collectAsState()
  val isSubmitting by viewModel.isSubmitting.collectAsState()
  val selectedSalesDetail by viewModel.selectedSalesDetail.collectAsState()
  val context = LocalContext.current

  var showNewSaleDialog by remember { mutableStateOf(false) }
  var pendingCreditOverride by remember { mutableStateOf<PendingSaleCreditOverride?>(null) }
  var overrideFailureError by remember { mutableStateOf<String?>(null) }
  var showCustomerPaymentDialog by remember { mutableStateOf<Customer?>(null) }
  var showEditDetailDialog by remember { mutableStateOf(false) }
  var showReturnDetailDialog by remember { mutableStateOf(false) }
  var showCancelDetailDialog by remember { mutableStateOf(false) }
  var newSaleIdempotencyKey by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
  var pendingEditCreditOverride by remember {
    mutableStateOf<Pair<InvoiceLifecycleRepository.EditSalesInvoiceRequest, CreditLimitAssessment>?>(null)
  }
  var editExternalError by remember { mutableStateOf<String?>(null) }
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
          newSaleIdempotencyKey = UUID.randomUUID().toString()
          showNewSaleDialog = true
        },
        containerColor = FigmaTeal,
        contentColor = FigmaWhite,
        modifier = Modifier.testTag("new_sale_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "New Sale")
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
        .testTag("sales_screen"),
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
            text = "Sales & Billing",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = FigmaInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "Retail invoices & FEFO issuing",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }

        Button(
          onClick = {
            if (customers.isNotEmpty()) {
              showCustomerPaymentDialog = customers.first()
            } else {
              scope.launch {
                snackbarHostState.showSnackbar("Add a customer shop first to receive a payment.")
              }
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = FigmaSoftTeal, contentColor = FigmaTeal),
          shape = RoundedCornerShape(8.dp),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("receive_payment_header_btn")
        ) {
          Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = "Receive Payment",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
          )
        }
      }

      if (salesInvoices.isEmpty()) {
        EmptyStateView(
          icon = Icons.Default.PointOfSale,
          title = "No Sales Recorded",
          message = "Tap '+ New Sale' to create an invoice for a retail shop. Stock will be automatically issued via FEFO."
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          items(salesInvoices, key = { it.id }) { invoice ->
            val customer = allCustomers.find { it.id == invoice.customerId } ?: customers.find { it.id == invoice.customerId }
            SalesInvoiceCard(
              invoice = invoice,
              customerShopName = invoice.partyNameSnapshot.ifBlank { customer?.shopName ?: "Shop #${invoice.customerId}" },
              onClick = {
                showEditDetailDialog = false
                showReturnDetailDialog = false
                showCancelDetailDialog = false
                viewModel.loadSalesDetail(invoice.id)
              }
            )
          }
        }
      }
    }
  }

  // New Sale Dialog
  if (showNewSaleDialog) {
    CreateSalesInvoiceDialog(
      customers = customers,
      products = products,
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
      onGenerateInvoiceNumber = { viewModel.generateNextInvoiceNumber() },
      onGetPrice = { custId, prodId, defPrice ->
        viewModel.getSellingPriceForShop(custId, prodId, defPrice)
      },
      onGetProductUnit = { prodId -> viewModel.getProductUnit(prodId) },
      onDismiss = {
        pendingCreditOverride = null
        overrideFailureError = null
        showNewSaleDialog = false
      },
      onSubmit = { customerId, invNum, invDate, dueDate, items, paidAmount, method, notes, allowExpired, applyAdvance, discountType, discountRaw, chargesPaise, onError ->
        overrideFailureError = null
        viewModel.createSalesInvoice(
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
          idempotencyKey = newSaleIdempotencyKey,
          onCreditLimitExceeded = { assessment ->
            pendingCreditOverride = PendingSaleCreditOverride(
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
              idempotencyKey = newSaleIdempotencyKey,
              assessment = assessment
            )
          },
          onSuccess = {
            pendingCreditOverride = null
            overrideFailureError = null
            newSaleIdempotencyKey = UUID.randomUUID().toString()
            showNewSaleDialog = false
          },
          onError = onError
        )
      }
    )
  }

  pendingCreditOverride?.let { pending ->
    val custName = customers.find { it.id == pending.customerId }?.shopName ?: "Shop #${pending.customerId}"
    com.example.ui.components.IceTrackAdaptiveDialog(
      title = "Credit Limit Exceeded",
      onDismiss = { pendingCreditOverride = null },
      isDestructive = true,
      confirmButtonText = "Override & Issue Bill",
      confirmEnabled = !isSubmitting,
      confirmTestTag = "confirm_sale_credit_override_btn",
      onConfirm = {
        viewModel.createSalesInvoice(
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
            newSaleIdempotencyKey = UUID.randomUUID().toString()
            showNewSaleDialog = false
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
      Text("Shop: $custName", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = FigmaInk)
      Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(pending.assessment.creditLimitPaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaInk)
      Text("Current Balance: ${SubledgerCalculationEngine.formatPaise(pending.assessment.currentBalancePaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaMuted)
      Text("New Balance After Bill: ${SubledgerCalculationEngine.formatPaise(pending.assessment.projectedBalancePaise)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = FigmaRed)
      com.example.ui.components.IceTrackWarningBanner(
        message = "Exceeded by ${SubledgerCalculationEngine.formatPaise(pending.assessment.exceededByPaise)}. Override credit limit and issue bill anyway?",
        isError = true
      )
    }
  }

  // Receive Customer Payment Dialog
  showCustomerPaymentDialog?.let { currentCustomer ->
    val advanceIdemKey = rememberSaveable(currentCustomer.id) { UUID.randomUUID().toString() }
    val advanceAppliedAt = rememberSaveable(currentCustomer.id) { System.currentTimeMillis() }
    ReceiveCustomerPaymentDialog(
      customer = currentCustomer,
      allCustomers = customers,
      customerBalances = customerBalances,
      customerAdvances = customerAdvances,
      customerUnpaidOpeningBalances = customerUnpaidOpeningBalances,
      allSalesInvoices = salesInvoices,
      isSubmitting = isSubmitting,
      onDismiss = { showCustomerPaymentDialog = null },
      onApplyAdvance = { custId, useManual, manualInvoices, manualOb, onError ->
        viewModel.applyCustomerAdvance(
          customerId = custId,
          useManualAllocation = useManual,
          manualInvoiceAllocations = manualInvoices,
          manualOpeningBalancePaise = manualOb,
          appliedAt = advanceAppliedAt,
          idempotencyKey = advanceIdemKey,
          onSuccess = { applied ->
            showCustomerPaymentDialog = null
            scope.launch {
              snackbarHostState.showSnackbar("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)} to unpaid bills.")
            }
          },
          onError = onError
        )
      },
      onSubmit = { custId, amount, date, method, notes, opRef, useManual, manualInvoices, manualOb, onError ->
        viewModel.recordCustomerPayment(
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
          onSuccess = { showCustomerPaymentDialog = null },
          onError = onError
        )
      }
    )
  }

  selectedSalesDetail?.let { detail ->
    if (!showEditDetailDialog && !showReturnDetailDialog && !showCancelDetailDialog) {
      SalesInvoiceDetailDialog(
        detail = detail,
        onDismiss = { viewModel.dismissSalesDetail() },
        onEditClick = {
          editExternalError = null
          pendingEditCreditOverride = null
          showEditDetailDialog = true
        },
        onReturnClick = { showReturnDetailDialog = true },
        onCancelClick = { showCancelDetailDialog = true },
        onShareClick = {
          try {
            val intent = Intent(Intent.ACTION_SEND).apply {
              type = "text/plain"
              putExtra(Intent.EXTRA_SUBJECT, "Sales Invoice #${detail.invoice.invoiceNumber}")
              putExtra(Intent.EXTRA_TEXT, viewModel.formatSalesInvoiceSummary(detail))
            }
            context.startActivity(Intent.createChooser(intent, "Share Sales Invoice"))
          } catch (_: Exception) {
            scope.launch { snackbarHostState.showSnackbar("No app available to share invoice text.") }
          }
        }
      )
    }

    if (showEditDetailDialog) {
      val editIdemKey = rememberSaveable(detail.invoice.id, detail.invoice.revisionVersion) { UUID.randomUUID().toString() }
      EditSalesInvoiceDialog(
        detail = detail,
        customers = allCustomers.ifEmpty { customers },
        products = allProducts.ifEmpty { products },
        isSubmitting = isSubmitting,
        externalError = editExternalError,
        onClearExternalError = {
          editExternalError = null
          pendingEditCreditOverride = null
        },
        onGetProductUnit = { productId -> viewModel.getProductUnit(productId) },
        onDismiss = {
          pendingEditCreditOverride = null
          editExternalError = null
          showEditDetailDialog = false
        },
        onSubmit = { req, onErr ->
          editExternalError = null
          val reqWithKey = if (req.idempotencyKey.isNullOrBlank()) req.copy(idempotencyKey = editIdemKey) else req
          viewModel.editSalesInvoice(
            request = reqWithKey,
            onCreditLimitExceeded = { assessment ->
              pendingEditCreditOverride = reqWithKey to assessment
            },
            onSuccess = {
              pendingEditCreditOverride = null
              editExternalError = null
              showEditDetailDialog = false
              scope.launch { snackbarHostState.showSnackbar("Invoice #${detail.invoice.invoiceNumber} updated.") }
            },
            onError = onErr
          )
        }
      )
    }

    if (showReturnDetailDialog) {
      val returnIdemKey = rememberSaveable(detail.invoice.id, detail.invoice.revisionVersion) { UUID.randomUUID().toString() }
      SalesReturnDialog(
        detail = detail,
        isSubmitting = isSubmitting,
        onDismiss = { showReturnDetailDialog = false },
        onSubmit = { lines, settlement, method, reason, notes, onErr ->
          viewModel.createSalesReturn(
            salesInvoiceId = detail.invoice.id,
            lines = lines,
            settlementType = settlement,
            refundPaymentMethod = method,
            reason = reason,
            notes = notes,
            idempotencyKey = returnIdemKey,
            onSuccess = {
              showReturnDetailDialog = false
              scope.launch { snackbarHostState.showSnackbar("Sales return recorded cleanly.") }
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
        partyLabel = detail.invoice.partyNameSnapshot.ifBlank { detail.customer?.shopName ?: "Customer" },
        isSubmitting = isSubmitting,
        onDismiss = { showCancelDetailDialog = false },
        onConfirm = { reason, mode, onErr ->
          viewModel.cancelSalesInvoice(
            invoiceId = detail.invoice.id,
            reason = reason,
            paymentMode = mode,
            idempotencyKey = cancelIdemKey,
            onSuccess = {
              showCancelDetailDialog = false
              scope.launch { snackbarHostState.showSnackbar("Invoice #${detail.invoice.invoiceNumber} cancelled.") }
            },
            onError = onErr
          )
        }
      )
    }
  }

  pendingEditCreditOverride?.let { (req, assessment) ->
    val custName = allCustomers.find { it.id == req.customerId }?.shopName ?: "Shop #${req.customerId}"
    com.example.ui.components.IceTrackAdaptiveDialog(
      title = "Credit Limit Exceeded on Edit",
      onDismiss = { pendingEditCreditOverride = null },
      isDestructive = true,
      confirmButtonText = "Override & Save",
      confirmEnabled = !isSubmitting,
      onConfirm = {
        viewModel.editSalesInvoice(
          request = req.copy(allowCreditLimitOverride = true),
          onSuccess = {
            pendingEditCreditOverride = null
            editExternalError = null
            showEditDetailDialog = false
            scope.launch { snackbarHostState.showSnackbar("Invoice updated with credit limit override.") }
          },
          onError = { err ->
            pendingEditCreditOverride = null
            editExternalError = err
          }
        )
      },
      dismissButtonText = "Cancel"
    ) {
      Text("Shop: $custName", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = FigmaInk)
      Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)}", style = MaterialTheme.typography.bodyMedium, color = FigmaInk)
      Text("Projected Balance: ${SubledgerCalculationEngine.formatPaise(assessment.projectedBalancePaise)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = FigmaRed)
      com.example.ui.components.IceTrackWarningBanner(
        message = "Exceeded by ${SubledgerCalculationEngine.formatPaise(assessment.exceededByPaise)}. Override limit and save invoice edits?",
        isError = true
      )
    }
  }
}

@Composable
fun SalesInvoiceCard(
  invoice: SalesInvoice,
  customerShopName: String,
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
            text = "Bill #${invoice.invoiceNumber}",
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = FigmaInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "$customerShopName · ${SubledgerCalculationEngine.formatDate(invoice.invoiceDate)}",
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
          Text(text = "Total Bill", fontSize = 11.sp, color = FigmaMuted)
          Text(
            text = SubledgerCalculationEngine.formatPaise(invoice.totalAmountPaise),
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = FigmaInk
          )
        }

        Column(horizontalAlignment = Alignment.End) {
          Text(text = "Outstanding Due", fontSize = 11.sp, color = FigmaMuted)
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
fun CreateSalesInvoiceDialog(
  customers: List<Customer>,
  products: List<Product>,
  stockedBatches: List<ProductBatch> = emptyList(),
  customerBalances: Map<Long, Long> = emptyMap(),
  customerAdvances: Map<Long, Long> = emptyMap(),
  overdueByCustomer: Map<Long, SalesRepository.OverdueInvoiceSummary> = emptyMap(),
  productUnitsMap: Map<Long, ProductUnit> = emptyMap(),
  customerProductPricesMap: Map<Pair<Long, Long>, CustomerProductPrice> = emptyMap(),
  isSubmitting: Boolean = false,
  externalErrorMessage: String? = null,
  onClearExternalError: () -> Unit = {},
  onGenerateInvoiceNumber: suspend () -> String = { "INV-${System.currentTimeMillis() % 100000}" },
  onGetPrice: suspend (Long, Long, Long) -> Long,
  onGetProductUnit: suspend (Long) -> ProductUnit? = { null },
  onDismiss: () -> Unit,
  onSubmit: (
    customerId: Long,
    invoiceNumber: String,
    invoiceDate: Long,
    dueDate: Long,
    items: List<SalesItemDraft>,
    paidAmountPaise: Long,
    paymentMethod: PaymentMethod?,
    notes: String,
    allowExpired: Boolean,
    applyAvailableAdvance: Boolean,
    discountType: DiscountType,
    discountValueRaw: Long,
    additionalChargesPaise: Long,
    onError: (String) -> Unit
  ) -> Unit
) {
  val initialNow = rememberSaveable { System.currentTimeMillis() }
  var selectedCustomerId by rememberSaveable { mutableStateOf(customers.firstOrNull()?.id ?: 0L) }
  var invoiceNumber by rememberSaveable { mutableStateOf("") }
  var invoiceDate by rememberSaveable { mutableStateOf(initialNow) }
  var dueDateManuallyEdited by rememberSaveable { mutableStateOf(false) }
  var dueDate by rememberSaveable {
    mutableStateOf(
      PaymentAllocationEngine.calculateDueDate(
        initialNow,
        customers.firstOrNull()?.paymentTermsDays ?: 7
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
  var errorMessage by remember { mutableStateOf<String?>(null) }

  var showCustomerPicker by remember { mutableStateOf(false) }
  var showProductPicker by remember { mutableStateOf(false) }
  var showOverdueConfirmDialog by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    if (invoiceNumber.isBlank()) {
      invoiceNumber = onGenerateInvoiceNumber()
    }
  }

  val items = remember { mutableStateListOf<SalesItemDraft>() }
  val unitCache = remember { mutableStateMapOf<Long, ProductUnit?>() }

  var selectedProductId by rememberSaveable { mutableStateOf(products.firstOrNull()?.id ?: 0L) }
  var selectedUnitType by remember { mutableStateOf(UnitType.PIECE) }
  var quantityInput by rememberSaveable { mutableStateOf("") }
  var priceInput by rememberSaveable { mutableStateOf("") }
  var itemDiscountInput by rememberSaveable { mutableStateOf("0") }
  var isManualRateOverride by rememberSaveable { mutableStateOf(false) }
  var activePricingSourceKind by remember { mutableStateOf<PricingSourceKind?>(null) }
  var overrideResetBanner by remember { mutableStateOf<String?>(null) }
  var lastResolutionContext by remember { mutableStateOf<Triple<Long, Long, UnitType>?>(null) }
  var lastMasterSignature by remember { mutableStateOf<String?>(null) }
  var suppressAutoResolveOnce by remember { mutableStateOf(false) }
  var pendingMasterSyncPrompt by remember { mutableStateOf<ResolvedUnitRate?>(null) }
  var pendingZeroPriceLine by remember { mutableStateOf<SalesItemDraft?>(null) }
  var pendingZeroTotalSubmit by remember { mutableStateOf<Triple<Long, Long, Long>?>(null) }
  var editingItemIndex by remember { mutableStateOf<Int?>(null) }

  LaunchedEffect(selectedProductId) {
    if (selectedProductId != 0L && !productUnitsMap.containsKey(selectedProductId) && !unitCache.containsKey(selectedProductId)) {
      unitCache[selectedProductId] = onGetProductUnit(selectedProductId)
    }
  }

  val selectedCustomer = customers.find { it.id == selectedCustomerId }
  val selectedProduct = products.find { it.id == selectedProductId }
  val selectedProductUnit = productUnitsMap[selectedProductId] ?: unitCache[selectedProductId]
  val piecesPerBox = (selectedProductUnit?.piecesPerBox ?: 1).coerceAtLeast(1)
  val boxesPerCarton = (selectedProductUnit?.boxesPerCarton ?: 1).coerceAtLeast(1)

  val liveCustomPrice = if (selectedCustomerId != 0L && selectedProductId != 0L) {
    customerProductPricesMap[selectedCustomerId to selectedProductId]
  } else null

  fun resolveCustomerUnitRateForUi(
    prod: Product,
    unit: ProductUnit?,
    custPrice: CustomerProductPrice?,
    unitType: UnitType
  ): ResolvedUnitRate {
    val effectiveUnit = unit ?: ProductUnit(productId = prod.id, piecesPerBox = 1, boxesPerCarton = 1)
    return PricingResolutionEngine.resolveCustomerUnitPrice(
      product = prod,
      productUnit = effectiveUnit,
      customerPrice = custPrice,
      unitType = unitType
    )
  }

  val liveResolution = remember(selectedProduct, selectedProductUnit, liveCustomPrice, selectedUnitType) {
    selectedProduct?.let { prod ->
      runCatching {
        resolveCustomerUnitRateForUi(prod, selectedProductUnit, liveCustomPrice, selectedUnitType)
      }.getOrNull()
    }
  }

  val currentMasterSignature = remember(selectedProduct, selectedProductUnit, liveCustomPrice) {
    if (selectedProduct == null) {
      ""
    } else {
      "${selectedProduct.defaultSellingPricePaise}|${selectedProduct.defaultSellingPricePerBoxPaise}|" +
        "${selectedProductUnit?.piecesPerBox}|${selectedProductUnit?.boxesPerCarton}|" +
        "${liveCustomPrice?.customSellingPricePaise}|${liveCustomPrice?.customSellingPricePerBoxPaise}"
    }
  }

  LaunchedEffect(selectedCustomerId, selectedProductId, selectedUnitType, currentMasterSignature) {
    val prod = selectedProduct ?: return@LaunchedEffect
    if (selectedCustomerId == 0L) return@LaunchedEffect
    val ctx = Triple(selectedCustomerId, selectedProductId, selectedUnitType)
    if (suppressAutoResolveOnce) {
      suppressAutoResolveOnce = false
      lastResolutionContext = ctx
      lastMasterSignature = currentMasterSignature
      return@LaunchedEffect
    }

    val resolved = resolveCustomerUnitRateForUi(prod, selectedProductUnit, liveCustomPrice, selectedUnitType)
    val contextChanged = lastResolutionContext != null && lastResolutionContext != ctx
    val masterChanged = lastMasterSignature != null && lastMasterSignature != currentMasterSignature

    when {
      contextChanged -> {
        if (isManualRateOverride) {
          overrideResetBanner = "Manual rate cleared when switching context; auto-resolved new ${selectedUnitType.shortName} rate."
        } else {
          overrideResetBanner = null
        }
        isManualRateOverride = false
        priceInput = SubledgerCalculationEngine.formatPaiseForInput(resolved.ratePaise)
        activePricingSourceKind = resolved.sourceKind
      }
      lastResolutionContext == null -> {
        priceInput = SubledgerCalculationEngine.formatPaiseForInput(resolved.ratePaise)
        activePricingSourceKind = resolved.sourceKind
      }
      masterChanged && !isManualRateOverride -> {
        priceInput = SubledgerCalculationEngine.formatPaiseForInput(resolved.ratePaise)
        activePricingSourceKind = resolved.sourceKind
        overrideResetBanner = "Master price or pack size updated; active rate refreshed."
      }
      masterChanged && isManualRateOverride -> {
        pendingMasterSyncPrompt = resolved
      }
    }
    lastResolutionContext = ctx
    lastMasterSignature = currentMasterSignature
  }

  // Keep already-added auto-resolved draft lines synchronized if master product prices / pack sizes change live
  LaunchedEffect(products, productUnitsMap, customerProductPricesMap, selectedCustomerId) {
    if (items.isEmpty()) return@LaunchedEffect
    var refreshedAny = false
    for (idx in items.indices) {
      val draft = items[idx]
      val liveProd = products.find { it.id == draft.product.id } ?: continue
      val liveUnit = productUnitsMap[liveProd.id] ?: unitCache[liveProd.id]
      val custPrice = if (selectedCustomerId != 0L) customerProductPricesMap[selectedCustomerId to liveProd.id] else null
      val ppb = (liveUnit?.piecesPerBox ?: draft.piecesPerBoxSnapshot ?: 1).coerceAtLeast(1)
      val bpc = (liveUnit?.boxesPerCarton ?: draft.boxesPerCartonSnapshot ?: 1).coerceAtLeast(1)
      val newPieces = convertQuantityToPieces(draft.unitQuantity, draft.unitType, ppb, bpc)

      if (!draft.isManualRateOverride) {
        val resolved = resolveCustomerUnitRateForUi(liveProd, liveUnit, custPrice, draft.unitType)
        val unitMultiplier = convertQuantityToPieces(1, draft.unitType, ppb, bpc).coerceAtLeast(1)
        val newUnitPrice = if (draft.unitType == UnitType.PIECE) {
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
            unitPricePaise = newUnitPrice,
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
      overrideResetBanner = "Draft line items synchronized with updated master pricing / pack sizes."
    }
  }

  val selectedBalancePaise = customerBalances[selectedCustomerId] ?: 0L
  val selectedAdvancePaise = customerAdvances[selectedCustomerId] ?: 0L
  val selectedOverdue = overdueByCustomer[selectedCustomerId]

  // Live sellable non-expired FEFO stock per product minus already drafted lines (excluding row being edited)
  fun availableFefoStockFor(productId: Long): Int {
    val totalSellable = stockedBatches
      .filter { it.productId == productId && it.isActive && it.currentQuantityPieces > 0 && it.expiryDate >= invoiceDate }
      .sumOf { it.currentQuantityPieces }
    val reservedInDraft = items.mapIndexed { idx, draft ->
      if (idx != editingItemIndex && draft.product.id == productId) draft.quantityPieces else 0
    }.sum()
    return (totalSellable - reservedInDraft).coerceAtLeast(0)
  }

  val selectedProductAvailablePieces = availableFefoStockFor(selectedProductId)

  val subtotalPaise = items.sumOf { it.lineTotalPaise }
  val discRawPreview = when (discountType) {
    DiscountType.NONE -> 0L
    DiscountType.FLAT -> SubledgerCalculationEngine.parseRupeesToPaiseOrNull(discountValueText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
    DiscountType.PERCENT -> runCatching { SubledgerCalculationEngine.parsePercentToBasisPoints(discountValueText) }.getOrDefault(0L)
  }
  val chargesPaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(additionalChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
  val computedTotals = SubledgerCalculationEngine.computeInvoiceTotals(
    subtotalPaise = subtotalPaise,
    discountType = discountType,
    discountValueRaw = discRawPreview,
    additionalChargesPaise = chargesPaisePreview
  )
  val totalAmountPaise = computedTotals.totalAmountPaise

  fun executeSubmit(
    parsedDiscRaw: Long,
    parsedCharges: Long,
    paidPaise: Long
  ) {
    errorMessage = null
    onSubmit(
      selectedCustomerId,
      invoiceNumber.trim(),
      invoiceDate,
      dueDate,
      items.toList(),
      paidPaise,
      if (paidPaise > 0) paymentMethod else null,
      notes.trim(),
      false, // allowExpired = false strictly enforces FEFO non-expired stock
      applyAvailableAdvance,
      discountType,
      parsedDiscRaw,
      parsedCharges
    ) { err ->
      errorMessage = err
    }
  }

  fun commitDraftLine(draft: SalesItemDraft) {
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
    errorMessage = null
  }

  val hasUnsavedChanges = items.isNotEmpty() ||
    quantityInput.isNotBlank() ||
    notes.isNotBlank() ||
    (paidAmountRupees.isNotBlank() && paidAmountRupees != "0") ||
    (discountValueText.isNotBlank() && discountValueText != "0") ||
    (additionalChargesText.isNotBlank() && additionalChargesText != "0")

  FullScreenFormModal(
    title = "New Sales Invoice",
    subtitle = "FEFO batch dispatch, shop rates & billing",
    primaryButtonText = if (isSubmitting) "Generating..." else "Generate Bill & Dispatch",
    primaryEnabled = !isSubmitting,
    primaryTestTag = "sales_submit_btn",
    modalTestTag = "sales_form_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (selectedCustomerId == 0L) {
        errorMessage = "Please select a retail shop"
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
      val parsedCharges = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(additionalChargesText, allowNegative = false, allowEmptyAsZero = true)
        ?: run {
          errorMessage = "Invalid additional charges amount"
          return@FullScreenFormModal
        }
      val paidPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
        paidAmountRupees,
        allowNegative = false,
        allowEmptyAsZero = true
      )
      if (paidPaise == null) {
        errorMessage = "Please enter a valid payment received amount"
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
        additionalChargesPaise = parsedCharges
      )
      if (finalTotals.totalAmountPaise == 0L) {
        pendingZeroTotalSubmit = Triple(parsedDiscRaw, parsedCharges, paidPaise)
        return@FullScreenFormModal
      }

      val advApplied = if (applyAvailableAdvance) kotlin.math.min(selectedAdvancePaise, finalTotals.totalAmountPaise) else 0L
      val netCreditExposure = (finalTotals.totalAmountPaise - advApplied - paidPaise).coerceAtLeast(0L)
      if (selectedOverdue != null && netCreditExposure > 0L) {
        showOverdueConfirmDialog = true
        return@FullScreenFormModal
      }

      executeSubmit(parsedDiscRaw, parsedCharges, paidPaise)
    }
  ) {
    FormSectionCard(
      title = "1. Retail Shop & Billing Dates",
      subtitle = "Select shop and confirm invoice schedule"
    ) {
      EntitySearchSelectorField(
        label = "Retail Shop *",
        selectedTitle = selectedCustomer?.let { "${it.shopName} (${it.ownerName.ifBlank { "Owner" }})" } ?: "",
        selectedSubtitle = selectedCustomer?.let { cust ->
          val limitStr = if (cust.creditLimitPaise > 0L) SubledgerCalculationEngine.formatPaise(cust.creditLimitPaise) else "Unlimited"
          "Due: ${SubledgerCalculationEngine.formatPaise(selectedBalancePaise)} · Terms ${cust.paymentTermsDays}d · Limit $limitStr"
        },
        buttonTestTag = "sales_customer_picker_btn",
        placeholder = "Select a retail shop",
        onClick = { showCustomerPicker = true }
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
            text = "Available Customer Advance Credit: ${SubledgerCalculationEngine.formatPaise(selectedAdvancePaise)}",
            style = MaterialTheme.typography.labelMedium,
            color = FigmaTeal,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(8.dp)
          )
        }
      }

      selectedOverdue?.let { overdue ->
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaRed.copy(alpha = 0.08f),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaRed.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .testTag("sales_overdue_warning_banner")
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.WarningAmber,
              contentDescription = "Overdue invoices warning",
              tint = FigmaRed,
              modifier = Modifier.size(18.dp)
            )
            Column {
              Text(
                text = "Overdue Payment Warning (${overdue.overdueCount} invoice(s))",
                style = MaterialTheme.typography.labelMedium,
                color = FigmaRed,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "Total overdue: ${SubledgerCalculationEngine.formatPaise(overdue.totalOverdueBalancePaise)}" +
                  (overdue.oldestOverdueDueDate?.let { " · Oldest due ${SubledgerCalculationEngine.formatDate(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = FigmaInk
              )
            }
          }
        }
      }

      OutlinedTextField(
        value = invoiceNumber,
        onValueChange = {
          invoiceNumber = it
          errorMessage = null
          onClearExternalError()
        },
        label = { Text("Invoice Number / Bill No.") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("sales_invoice_number_input")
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
                selectedCustomer?.paymentTermsDays ?: 7
              )
            }
          },
          modifier = Modifier.weight(1f),
          testTagValue = "sales_invoice_date_picker"
        )
        IceTrackDatePickerField(
          label = "Due Date",
          dateMillis = dueDate,
          onDateSelected = { millis ->
            dueDateManuallyEdited = true
            dueDate = millis
          },
          modifier = Modifier.weight(1f),
          testTagValue = "sales_due_date_picker"
        )
      }
    }

    FormSectionCard(
      title = if (editingItemIndex != null) "2. Edit Bill Line Item" else "2. Add Item to Bill",
      subtitle = "Dispatches non-expired stock automatically via FEFO"
    ) {
      EntitySearchSelectorField(
        label = "Product *",
        selectedTitle = selectedProduct?.let { "${it.name} (Default: ${SubledgerCalculationEngine.formatPaise(it.defaultSellingPricePaise)}/pc)" } ?: "",
        selectedSubtitle = "1 Box = $piecesPerBox pcs · 1 Carton = ${piecesPerBox * boxesPerCarton} pcs",
        buttonTestTag = "sales_product_picker_btn",
        placeholder = "Select a product",
        onClick = { showProductPicker = true }
      )

      val stockOk = selectedProductAvailablePieces > 0
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (stockOk) FigmaSoftTeal else FigmaRed.copy(alpha = 0.08f),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, if (stockOk) FigmaLine else FigmaRed.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
          .testTag("sales_fefo_stock_badge")
      ) {
        Text(
          text = if (stockOk) {
            "FEFO Sellable Stock: $selectedProductAvailablePieces pcs available"
          } else {
            "No sellable non-expired FEFO stock available for this product"
          },
          style = MaterialTheme.typography.labelMedium,
          color = if (stockOk) FigmaTeal else FigmaRed,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        )
      }

      UnitTypeSelectorRow(
        selectedUnit = selectedUnitType,
        piecesPerBox = piecesPerBox,
        boxesPerCarton = boxesPerCarton,
        tagPrefix = "sales_unit",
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
            .testTag("sales_rate_source_badge")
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
              priceInput = SubledgerCalculationEngine.formatPaiseForInput(liveResolution.ratePaise)
              activePricingSourceKind = liveResolution.sourceKind
              overrideResetBanner = null
            },
            modifier = Modifier.defaultMinSize(minHeight = 32.dp)
          ) {
            Text("Reset Auto Rate", fontSize = 11.sp, color = FigmaTeal)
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
            .testTag("sales_override_reset_notice")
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
            .testTag("sales_qty_input")
        )
        OutlinedTextField(
          value = priceInput,
          onValueChange = {
            priceInput = it
            isManualRateOverride = true
            activePricingSourceKind = PricingSourceKind.MANUAL_OVERRIDE
            overrideResetBanner = null
            errorMessage = null
          },
          label = { Text("Rate ($rateUnitSuffix)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("sales_rate_input")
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
          .testTag("sales_item_discount_input")
      )

      val previewUnitQty = quantityInput.trim().toIntOrNull() ?: 0
      val previewPieces = convertQuantityToPieces(previewUnitQty, selectedUnitType, piecesPerBox, boxesPerCarton)
      val previewRatePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(priceInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
      val previewItemDiscPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(itemDiscountInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
      val previewMultiplier = convertQuantityToPieces(1, selectedUnitType, piecesPerBox, boxesPerCarton).coerceAtLeast(1)
      val previewGross = runCatching { Math.multiplyExact(previewUnitQty.toLong(), previewRatePaise) }.getOrDefault(0L)
      val previewNet = (previewGross - previewItemDiscPaise).coerceAtLeast(0L)

      if (selectedUnitType != UnitType.PIECE && priceInput.isNotBlank()) {
        val approxPiecePaise = (previewRatePaise + previewMultiplier / 2) / previewMultiplier
        Text(
          text = "Equivalent: ~${SubledgerCalculationEngine.formatPaise(approxPiecePaise)}/pc (${previewMultiplier} pcs/${selectedUnitType.shortName})",
          style = MaterialTheme.typography.labelSmall,
          color = FigmaMuted,
          modifier = Modifier.testTag("sales_piece_equivalent_label")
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

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        if (editingItemIndex != null) {
          OutlinedButton(
            onClick = {
              editingItemIndex = null
              quantityInput = ""
              itemDiscountInput = "0"
              isManualRateOverride = false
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
              priceInput,
              allowNegative = false,
              allowEmptyAsZero = false
            )
            val lineDiscPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
              itemDiscountInput,
              allowNegative = false,
              allowEmptyAsZero = true
            )

            if (prod == null || unitQty == null || unitQty <= 0) {
              errorMessage = "Please select a product and enter a positive quantity."
              return@Button
            }
            if (ratePaise == null) {
              errorMessage = "Please enter a valid rate (enter 0 only for intentionally free items)."
              return@Button
            }
            if (lineDiscPaise == null) {
              errorMessage = "Please enter a valid line discount amount."
              return@Button
            }
            val grossPaise = try {
              Math.multiplyExact(unitQty.toLong(), ratePaise)
            } catch (_: ArithmeticException) {
              errorMessage = "Line total exceeds supported numeric limit."
              return@Button
            }
            if (lineDiscPaise > grossPaise) {
              errorMessage = "Line discount cannot exceed line amount."
              return@Button
            }

            val qtyPieces = convertQuantityToPieces(unitQty, selectedUnitType, piecesPerBox, boxesPerCarton)
            if (qtyPieces > selectedProductAvailablePieces) {
              errorMessage = "Requested $qtyPieces pcs exceeds sellable FEFO stock ($selectedProductAvailablePieces pcs)."
              return@Button
            }

            val multiplier = convertQuantityToPieces(1, selectedUnitType, piecesPerBox, boxesPerCarton).coerceAtLeast(1)
            val approxPiecePaise = if (selectedUnitType == UnitType.PIECE) {
              ratePaise
            } else {
              (ratePaise + multiplier / 2) / multiplier
            }
            val netPaise = grossPaise - lineDiscPaise
            val draft = SalesItemDraft(
              product = prod,
              quantityPieces = qtyPieces,
              unitPricePaise = approxPiecePaise,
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
        title = "3. Bill Summary & Payment",
        subtitle = "${items.size} item(s) on invoice",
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
                  text = item.product.name,
                  style = MaterialTheme.typography.labelLarge,
                  color = FigmaInk,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                val unitRateLabel = "${SubledgerCalculationEngine.formatPaise(item.unitRatePaise)}/${item.unitType.shortName}"
                Text(
                  text = "${formatUnitQuantitySummary(item.unitQuantity, item.unitType, item.quantityPieces)} @ $unitRateLabel = ${SubledgerCalculationEngine.formatPaise(item.lineTotalPaise)}",
                  style = MaterialTheme.typography.bodySmall,
                  color = FigmaMuted,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                if (item.itemDiscountPaise > 0L || item.pricingSourceKind != null) {
                  val discSuffix = if (item.itemDiscountPaise > 0L) "Disc -${SubledgerCalculationEngine.formatPaise(item.itemDiscountPaise)} · " else ""
                  Text(
                    text = "$discSuffix${formatPricingSourceLabel(item.pricingSourceKind, item.isManualRateOverride)}",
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
                    priceInput = SubledgerCalculationEngine.formatPaiseForInput(item.unitRatePaise)
                    itemDiscountInput = SubledgerCalculationEngine.formatPaiseForInput(item.itemDiscountPaise)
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
          tagPrefix = "sales",
          onDiscountTypeChange = { discountType = it; errorMessage = null; onClearExternalError() },
          onDiscountValueChange = { discountValueText = it; errorMessage = null; onClearExternalError() },
          onAdditionalChargesChange = { additionalChargesText = it; errorMessage = null; onClearExternalError() }
        )

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Subtotal", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
              Text(SubledgerCalculationEngine.formatPaise(computedTotals.subtotalPaise), style = MaterialTheme.typography.bodySmall, color = FigmaInk)
            }
            if (computedTotals.discountAmountPaise > 0L) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Discount", style = MaterialTheme.typography.bodySmall, color = FigmaTeal)
                Text("-${SubledgerCalculationEngine.formatPaise(computedTotals.discountAmountPaise)}", style = MaterialTheme.typography.bodySmall, color = FigmaTeal)
              }
            }
            if (computedTotals.additionalChargesPaise > 0L) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Additional Charges", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
                Text("+${SubledgerCalculationEngine.formatPaise(computedTotals.additionalChargesPaise)}", style = MaterialTheme.typography.bodySmall, color = FigmaInk)
              }
            }
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(
                text = "Total Bill Amount:",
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
          label = { Text("Payment Received Now (₹)") },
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
            text = "Excess payment of ${SubledgerCalculationEngine.formatPaise(excessAdv)} will be saved as Customer Advance.",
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
                .testTag("sales_payment_method_${method.name}")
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
          label = { Text("Delivery Notes / Remarks (Optional)") },
          modifier = Modifier.fillMaxWidth()
        )
      }
    }

    val displayedError = errorMessage ?: externalErrorMessage
    FormErrorBanner(errorMessage = displayedError, testTagValue = "sales_dialog_error")
  }

  if (showOverdueConfirmDialog && selectedOverdue != null) {
    com.example.ui.components.IceTrackAdaptiveDialog(
      title = "Overdue Invoices Warning",
      onDismiss = { showOverdueConfirmDialog = false },
      isWarning = true,
      dialogTestTag = "sales_overdue_confirm_dialog",
      confirmButtonText = "Proceed Anyway",
      confirmTestTag = "confirm_overdue_sale_proceed_btn",
      onConfirm = {
        showOverdueConfirmDialog = false
        val parsedDiscRaw = when (discountType) {
          DiscountType.NONE -> 0L
          DiscountType.FLAT -> SubledgerCalculationEngine.parseRupeesToPaiseOrNull(discountValueText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
          DiscountType.PERCENT -> runCatching { SubledgerCalculationEngine.parsePercentToBasisPoints(discountValueText) }.getOrDefault(0L)
        }
        val parsedCharges = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(additionalChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        val paidPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(paidAmountRupees, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        executeSubmit(parsedDiscRaw, parsedCharges, paidPaise)
      },
      dismissButtonText = "Cancel"
    ) {
      Text(
        text = "${selectedCustomer?.shopName ?: "This shop"} has ${selectedOverdue.overdueCount} overdue bill(s) totaling ${SubledgerCalculationEngine.formatPaise(selectedOverdue.totalOverdueBalancePaise)}.",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = FigmaInk
      )
      selectedOverdue.oldestOverdueDueDate?.let { oldest ->
        Text(
          text = "Oldest overdue date: ${SubledgerCalculationEngine.formatDate(oldest)}",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )
      }
      Text(
        text = "Do you want to proceed with issuing another credit invoice?",
        style = MaterialTheme.typography.bodySmall,
        color = FigmaMuted
      )
    }
  }

  pendingZeroPriceLine?.let { pendingLine ->
    ZeroPriceConfirmationDialog(
      zeroPriceLabels = listOf(
        "${pendingLine.product.name} (${pendingLine.unitQuantity} ${pendingLine.unitType.shortName}, Net ${SubledgerCalculationEngine.formatPaise(pendingLine.lineTotalPaise)})"
      ),
      title = "Confirm ₹0.00 Sales Line",
      introText = "This line item has a ₹0.00 rate or 100% line discount:",
      hintText = "Confirm only if this stock is intentionally billed free (promotional / ₹0.00).",
      confirmButtonText = "Confirm Free Line",
      onConfirm = {
        pendingZeroPriceLine = null
        commitDraftLine(pendingLine)
      },
      onDismiss = { pendingZeroPriceLine = null }
    )
  }

  pendingZeroTotalSubmit?.let { (discRaw, charges, paid) ->
    ZeroPriceConfirmationDialog(
      zeroPriceLabels = listOf("Invoice #$invoiceNumber — Net Total ₹0.00"),
      title = "Confirm ₹0.00 Total Invoice",
      introText = "The total receivable for this sales invoice is ₹0.00:",
      hintText = "FEFO stock will still be dispatched. Confirm only if this ₹0.00 invoice is intentional.",
      confirmButtonText = "Issue ₹0.00 Bill",
      onConfirm = {
        pendingZeroTotalSubmit = null
        val advApplied = if (applyAvailableAdvance) kotlin.math.min(selectedAdvancePaise, 0L) else 0L
        val netCreditExposure = (0L - advApplied - paid).coerceAtLeast(0L)
        if (selectedOverdue != null && netCreditExposure > 0L) {
          showOverdueConfirmDialog = true
        } else {
          executeSubmit(discRaw, charges, paid)
        }
      },
      onDismiss = { pendingZeroTotalSubmit = null }
    )
  }

  pendingMasterSyncPrompt?.let { freshResolved ->
    com.example.ui.components.IceTrackAdaptiveDialog(
      title = "Master Pricing Changed",
      onDismiss = { pendingMasterSyncPrompt = null },
      dialogTestTag = "rate_override_confirm_dialog",
      confirmButtonText = "Use New Master Rate",
      confirmTestTag = "confirm_reset_auto_rate_btn",
      onConfirm = {
        pendingMasterSyncPrompt = null
        isManualRateOverride = false
        priceInput = SubledgerCalculationEngine.formatPaiseForInput(freshResolved.ratePaise)
        activePricingSourceKind = freshResolved.sourceKind
        overrideResetBanner = "Applied updated master ${selectedUnitType.shortName} rate."
      },
      dismissButtonText = "Keep Manual Override",
      dismissTestTag = "confirm_keep_override_btn"
    ) {
      Text(
        text = "Master pricing or pack size for ${selectedProduct?.name ?: "this item"} was updated while you had a manual override active.",
        style = MaterialTheme.typography.bodyMedium,
        color = FigmaInk
      )
      Text(
        text = "New Auto Rate: ${SubledgerCalculationEngine.formatPaise(freshResolved.ratePaise)}/${selectedUnitType.shortName}",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = FigmaTeal
      )
    }
  }

  if (showCustomerPicker) {
    EntitySearchSelectorDialog(
      title = "Select Retail Shop",
      options = customers.map { cust ->
        val overdueInfo = overdueByCustomer[cust.id]
        val overdueSuffix = if (overdueInfo != null) " · ${overdueInfo.overdueCount} overdue" else ""
        SearchPickerOption(
          item = cust,
          id = cust.id,
          title = cust.shopName,
          subtitle = "${cust.ownerName.ifBlank { cust.phoneNumber }}$overdueSuffix",
          badge = "Due ${SubledgerCalculationEngine.formatPaise(customerBalances[cust.id] ?: 0L)}"
        )
      },
      selectedId = selectedCustomerId,
      searchTag = "sales_customer_search",
      itemTagPrefix = "sales_customer_option",
      onDismiss = { showCustomerPicker = false },
      onSelect = { cust ->
        selectedCustomerId = cust.id
        if (!dueDateManuallyEdited) {
          dueDate = PaymentAllocationEngine.calculateDueDate(invoiceDate, cust.paymentTermsDays)
        }
        errorMessage = null
        onClearExternalError()
        showCustomerPicker = false
      }
    )
  }

  if (showProductPicker) {
    EntitySearchSelectorDialog(
      title = "Select Product",
      options = products.map { prod ->
        val stockPcs = availableFefoStockFor(prod.id)
        SearchPickerOption(
          item = prod,
          id = prod.id,
          title = prod.name,
          subtitle = "SKU: ${prod.sku} · Stock: $stockPcs pcs",
          badge = SubledgerCalculationEngine.formatPaise(prod.defaultSellingPricePaise)
        )
      },
      selectedId = selectedProductId,
      searchTag = "sales_product_search",
      itemTagPrefix = "sales_product_option",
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
fun ReceiveCustomerPaymentDialog(
  customer: Customer,
  allCustomers: List<Customer>,
  customerBalances: Map<Long, Long> = emptyMap(),
  customerAdvances: Map<Long, Long> = emptyMap(),
  customerUnpaidOpeningBalances: Map<Long, Long> = emptyMap(),
  allSalesInvoices: List<SalesInvoice> = emptyList(),
  isSubmitting: Boolean = false,
  externalOperationRef: String? = null,
  onDismiss: () -> Unit,
  onApplyAdvance: (
    customerId: Long,
    useManualAllocation: Boolean,
    manualInvoiceAllocations: Map<Long, Long>,
    manualOpeningBalancePaise: Long,
    onError: (String) -> Unit
  ) -> Unit = { _, _, _, _, _ -> },
  onSubmit: (
    customerId: Long,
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
  val activeCustomers = remember(allCustomers, customer) {
    val source = if (allCustomers.isNotEmpty()) allCustomers else listOf(customer)
    source.filter { it.isActive }
  }
  val dialogSessionKey = externalOperationRef?.takeIf { it.isNotBlank() } ?: "cust_${customer.id}"
  var selectedCustId by rememberSaveable(dialogSessionKey) { mutableStateOf(customer.id) }
  var showCustomerPicker by remember { mutableStateOf(false) }
  var amountInput by rememberSaveable(dialogSessionKey) { mutableStateOf("") }
  var paymentDate by rememberSaveable(dialogSessionKey) { mutableStateOf(System.currentTimeMillis()) }
  var selectedMethod by remember { mutableStateOf(PaymentMethod.UPI) }
  var notes by rememberSaveable(dialogSessionKey) { mutableStateOf("") }
  var useManualAllocation by rememberSaveable(dialogSessionKey) { mutableStateOf(false) }
  val generatedOperationRef = rememberSaveable(dialogSessionKey) { UUID.randomUUID().toString() }
  val operationRef = externalOperationRef?.takeIf { it.isNotBlank() } ?: generatedOperationRef
  var submitInFlight by remember { mutableStateOf(false) }
  var errorText by remember { mutableStateOf<String?>(null) }

  val currentCust = activeCustomers.find { it.id == selectedCustId }
    ?: activeCustomers.find { it.id == customer.id }
    ?: activeCustomers.firstOrNull()
  val effectiveCustId = currentCust?.id
  var manualObInput by remember(effectiveCustId) { mutableStateOf("") }
  var manualInvInputs by remember(effectiveCustId) { mutableStateOf<Map<Long, String>>(emptyMap()) }
  val currentDue = effectiveCustId?.let { customerBalances[it] } ?: 0L
  val currentAdvance = effectiveCustId?.let { customerAdvances[it] } ?: 0L
  val currentOpeningDue = effectiveCustId?.let { customerUnpaidOpeningBalances[it] } ?: 0L
  val unpaidInvoices = remember(allSalesInvoices, effectiveCustId) {
    if (effectiveCustId == null) {
      emptyList()
    } else {
      allSalesInvoices
        .filter {
          it.customerId == effectiveCustId &&
            it.invoiceStatus == InvoiceStatus.ACTIVE &&
            it.paymentStatus != PaymentStatus.PAID &&
            it.balanceDuePaise > 0L
        }
        .sortedWith(compareBy<SalesInvoice> { it.invoiceDate }.thenBy { it.id })
    }
  }
  val hasOpenDuesForAdvance = unpaidInvoices.isNotEmpty() || currentOpeningDue > 0L

  fun customerDisambiguation(cust: Customer): String = listOfNotNull(
    cust.ownerName.trim().takeIf { it.isNotEmpty() },
    cust.phoneNumber.trim().takeIf { it.isNotEmpty() },
    "ID #${cust.id}"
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
    val validById = unpaidInvoices.associateBy { it.id }
    for ((invId, txt) in manualInvInputs) {
      if (txt.isBlank()) continue
      val p = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(txt, allowNegative = false, allowEmptyAsZero = true)
        ?: return Triple(0L, emptyMap(), "Invalid amount entered for invoice #$invId.")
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
    title = "Receive Customer Payment",
    subtitle = currentCust?.shopName ?: "No active retail shop available",
    primaryButtonText = if (isSubmitting || submitInFlight) "Saving..." else "Record Payment",
    primaryEnabled = !isSubmitting && !submitInFlight && effectiveCustId != null,
    primaryTestTag = "confirm_customer_payment_btn",
    modalTestTag = "receive_customer_payment_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (isSubmitting || submitInFlight) return@FullScreenFormModal
      val targetCustId = effectiveCustId
      if (targetCustId == null) {
        errorText = "Selected retail shop is archived or unavailable."
        return@FullScreenFormModal
      }
      val paise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(amountInput)
      if (paise == null || paise <= 0L) {
        errorText = "Please enter a valid positive received amount"
        return@FullScreenFormModal
      }
      val (obP, mapP, parseErr) = parseManualAllocationsOrError()
      if (parseErr != null) {
        errorText = parseErr
        return@FullScreenFormModal
      }
      if (useManualAllocation && (obP + mapP.values.sum()) > paise) {
        errorText = "Manual invoice allocations exceed payment received amount."
        return@FullScreenFormModal
      }
      errorText = null
      submitInFlight = true
      onSubmit(
        targetCustId,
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
      title = "Retail Shop & Account Balance",
      badgeText = if (currentDue < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(currentDue))}" else "Due ${SubledgerCalculationEngine.formatPaise(currentDue)}",
      badgeColor = if (currentDue > 0L) FigmaRed else FigmaTeal
    ) {
      EntitySearchSelectorField(
        label = "Retail Shop",
        selectedTitle = currentCust?.shopName ?: "No active retail shop",
        selectedSubtitle = buildString {
          if (currentCust != null) {
            append(customerDisambiguation(currentCust))
            append(" • ")
          }
          append("Net Balance: ")
          append(if (currentDue < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(currentDue))}" else SubledgerCalculationEngine.formatPaise(currentDue))
          if (currentAdvance > 0L) {
            append(" • Advance: ${SubledgerCalculationEngine.formatPaise(currentAdvance)}")
          }
        },
        buttonTestTag = "customer_payment_party_selector",
        onClick = { if (activeCustomers.isNotEmpty()) showCustomerPicker = true }
      )

      if (currentAdvance > 0L && hasOpenDuesForAdvance && effectiveCustId != null) {
        OutlinedButton(
          onClick = {
            if (submitInFlight || isSubmitting) return@OutlinedButton
            val (obP, mapP, parseErr) = parseManualAllocationsOrError()
            if (parseErr != null) {
              errorText = parseErr
              return@OutlinedButton
            }
            submitInFlight = true
            onApplyAdvance(effectiveCustId, useManualAllocation, mapP, obP) { err ->
              submitInFlight = false
              errorText = err
            }
          },
          enabled = !isSubmitting && !submitInFlight,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("customer_apply_advance_btn")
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
        label = { Text("Amount Received (₹)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("customer_payment_amount_input")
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
            text = "Excess ${SubledgerCalculationEngine.formatPaise(excess)} above dues will be recorded as Customer Advance.",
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
        testTagValue = "customer_payment_date_field"
      )
    }

    FormSectionCard(
      title = "Allocation Strategy",
      subtitle = "Auto FIFO clears oldest dues first, or pick exact invoices below"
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
            .testTag("customer_alloc_mode_fifo")
        )
        FilterChip(
          selected = useManualAllocation,
          onClick = { useManualAllocation = true; errorText = null },
          label = { Text("Manual Invoice", fontSize = 12.sp) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FigmaSoftTeal,
            selectedLabelColor = FigmaTeal
          ),
          modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = 48.dp)
            .testTag("customer_alloc_mode_manual")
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
              text = "Specify exact amounts to allocate to dues (any leftover payment becomes Advance Credit):",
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
                    .testTag("customer_manual_alloc_opening")
                )
              }
            }
            if (unpaidInvoices.isEmpty() && currentOpeningDue <= 0L) {
              Text(
                text = "No open bills or opening dues found. Entire payment will be stored as Advance Credit.",
                fontSize = 12.sp,
                color = FigmaTeal
              )
            } else {
              unpaidInvoices.forEach { inv ->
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
                      .testTag("customer_manual_fill_inv_${inv.id}")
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
                      .testTag("customer_manual_alloc_inv_${inv.id}")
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
              .testTag("customer_payment_method_${method.name}")
          )
        }
      }

      OutlinedTextField(
        value = notes,
        onValueChange = { notes = it },
        label = { Text("Payment Ref / Notes (e.g. GPay UPI Ref)") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormErrorBanner(errorMessage = errorText, testTagValue = "customer_payment_error")
  }

  if (showCustomerPicker) {
    EntitySearchSelectorDialog(
      title = "Select Retail Shop",
      options = activeCustomers.map { cust ->
        val bal = customerBalances[cust.id] ?: 0L
        SearchPickerOption(
          item = cust,
          id = cust.id,
          title = cust.shopName,
          subtitle = customerDisambiguation(cust),
          badge = if (bal < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(bal))}" else SubledgerCalculationEngine.formatPaise(bal)
        )
      },
      selectedId = effectiveCustId ?: -1L,
      searchTag = "customer_payment_party_search",
      itemTagPrefix = "customer_payment_party_option",
      onDismiss = { showCustomerPicker = false },
      onSelect = { cust ->
        selectedCustId = cust.id
        errorText = null
        showCustomerPicker = false
      }
    )
  }
}
