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
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.SalesRepository
import com.example.domain.engine.CreditLimitAssessment
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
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
import com.example.ui.components.convertQuantityToPieces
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
    val custName = customers.find { it.id == pending.customerId }?.shopName ?: "Customer #${pending.customerId}"
    AlertDialog(
      onDismissRequest = { pendingCreditOverride = null },
      title = { Text("Customer Credit Limit Exceeded", fontWeight = FontWeight.Bold, color = FigmaRed) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Shop: $custName", fontWeight = FontWeight.SemiBold, color = FigmaInk)
          Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(pending.assessment.creditLimitPaise)}", fontSize = 13.sp, color = FigmaInk)
          Text("Current Balance: ${SubledgerCalculationEngine.formatPaise(pending.assessment.currentBalancePaise)}", fontSize = 13.sp, color = FigmaMuted)
          Text("Projected Balance: ${SubledgerCalculationEngine.formatPaise(pending.assessment.projectedBalancePaise)}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FigmaRed)
          Text(
            "Exceeded by ${SubledgerCalculationEngine.formatPaise(pending.assessment.exceededByPaise)}. Override credit limit and issue bill anyway?",
            fontSize = 12.sp,
            color = FigmaMuted
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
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
          enabled = !isSubmitting,
          colors = ButtonDefaults.buttonColors(containerColor = FigmaRed, contentColor = FigmaWhite),
          modifier = Modifier.testTag("confirm_sale_credit_override_btn")
        ) {
          Text("Override & Issue Bill")
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingCreditOverride = null }) {
          Text("Cancel", color = FigmaMuted)
        }
      }
    )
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
    val custName = allCustomers.find { it.id == req.customerId }?.shopName ?: "Customer #${req.customerId}"
    AlertDialog(
      onDismissRequest = { pendingEditCreditOverride = null },
      title = { Text("Credit Limit Exceeded on Edit", fontWeight = FontWeight.Bold, color = FigmaRed) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Shop: $custName", fontWeight = FontWeight.SemiBold, color = FigmaInk)
          Text("Credit Limit: ${SubledgerCalculationEngine.formatPaise(assessment.creditLimitPaise)}", fontSize = 13.sp, color = FigmaInk)
          Text("Projected Balance: ${SubledgerCalculationEngine.formatPaise(assessment.projectedBalancePaise)}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FigmaRed)
          Text("Exceeded by ${SubledgerCalculationEngine.formatPaise(assessment.exceededByPaise)}. Override limit and save invoice edits?", fontSize = 12.sp, color = FigmaMuted)
        }
      },
      confirmButton = {
        Button(
          onClick = {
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
          enabled = !isSubmitting,
          colors = ButtonDefaults.buttonColors(containerColor = FigmaRed, contentColor = FigmaWhite)
        ) { Text("Override & Save") }
      },
      dismissButton = {
        TextButton(onClick = { pendingEditCreditOverride = null }) { Text("Cancel", color = FigmaMuted) }
      }
    )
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
  val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
  val initialNow = remember { System.currentTimeMillis() }
  var selectedCustomerId by remember { mutableStateOf(customers.firstOrNull()?.id ?: 0L) }
  var invoiceNumber by remember { mutableStateOf("") }
  var invoiceDate by remember { mutableStateOf(initialNow) }
  var dueDateManuallyEdited by remember { mutableStateOf(false) }
  var dueDate by remember {
    mutableStateOf(
      PaymentAllocationEngine.calculateDueDate(
        initialNow,
        customers.firstOrNull()?.paymentTermsDays ?: 7
      )
    )
  }
  var notes by remember { mutableStateOf("") }
  var paidAmountRupees by remember { mutableStateOf("0") }
  var paymentMethod by remember { mutableStateOf(PaymentMethod.CASH) }
  var applyAvailableAdvance by remember { mutableStateOf(true) }
  var discountType by remember { mutableStateOf(DiscountType.NONE) }
  var discountValueText by remember { mutableStateOf("0") }
  var additionalChargesText by remember { mutableStateOf("0") }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  var showCustomerPicker by remember { mutableStateOf(false) }
  var showProductPicker by remember { mutableStateOf(false) }
  var showOverdueConfirmDialog by remember { mutableStateOf(false) }

  androidx.compose.runtime.LaunchedEffect(Unit) {
    if (invoiceNumber.isBlank()) {
      invoiceNumber = onGenerateInvoiceNumber()
    }
  }

  val items = remember { mutableStateListOf<SalesItemDraft>() }
  val unitCache = remember { mutableStateMapOf<Long, ProductUnit?>() }

  var selectedProductId by remember { mutableStateOf(products.firstOrNull()?.id ?: 0L) }
  var selectedUnitType by remember { mutableStateOf(UnitType.PIECE) }
  var quantityInput by remember { mutableStateOf("") }
  var priceInput by remember { mutableStateOf("") }
  var editingItemIndex by remember { mutableStateOf<Int?>(null) }

  fun autoFillPrice(custId: Long, prodId: Long) {
    val prod = products.find { it.id == prodId } ?: return
    coroutineScope.launch {
      val pricePaise = onGetPrice(custId, prodId, prod.defaultSellingPricePaise)
      priceInput = SubledgerCalculationEngine.formatPaiseForInput(pricePaise)
    }
  }

  androidx.compose.runtime.LaunchedEffect(selectedCustomerId, selectedProductId) {
    if (selectedProductId != 0L && !unitCache.containsKey(selectedProductId)) {
      unitCache[selectedProductId] = onGetProductUnit(selectedProductId)
    }
    if (priceInput.isBlank() && selectedCustomerId != 0L && selectedProductId != 0L) {
      autoFillPrice(selectedCustomerId, selectedProductId)
    }
  }

  val selectedCustomer = customers.find { it.id == selectedCustomerId }
  val selectedProduct = products.find { it.id == selectedProductId }
  val selectedProductUnit = unitCache[selectedProductId]
  val piecesPerBox = (selectedProductUnit?.piecesPerBox ?: 1).coerceAtLeast(1)
  val boxesPerCarton = (selectedProductUnit?.boxesPerCarton ?: 1).coerceAtLeast(1)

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

  FullScreenFormModal(
    title = "New Sales Invoice",
    subtitle = "FEFO batch dispatch, shop rates & billing",
    primaryButtonText = if (isSubmitting) "Generating..." else "Generate Bill & Dispatch",
    primaryEnabled = !isSubmitting,
    primaryTestTag = "sales_submit_btn",
    modalTestTag = "sales_form_modal",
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

      val advApplied = if (applyAvailableAdvance) kotlin.math.min(selectedAdvancePaise, totalAmountPaise) else 0L
      val netCreditExposure = (totalAmountPaise - advApplied - paidPaise).coerceAtLeast(0L)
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
        selectedTitle = selectedProduct?.let { "${it.name} (Default: ${SubledgerCalculationEngine.formatPaise(it.defaultSellingPricePaise)})" } ?: "",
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

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        val qtyLabel = when (selectedUnitType) {
          UnitType.PIECE -> "Pieces"
          UnitType.BOX -> "Boxes"
          UnitType.CARTON -> "Cartons"
        }
        OutlinedTextField(
          value = quantityInput,
          onValueChange = { quantityInput = it },
          label = { Text(qtyLabel) },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("sales_qty_input")
        )
        OutlinedTextField(
          value = priceInput,
          onValueChange = { priceInput = it },
          label = { Text("Price (₹/pc)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
      }

      val previewUnitQty = quantityInput.trim().toIntOrNull() ?: 0
      val previewPieces = convertQuantityToPieces(previewUnitQty, selectedUnitType, piecesPerBox, boxesPerCarton)
      val previewPricePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(priceInput, allowNegative = false, allowEmptyAsZero = true) ?: 0L
      if (selectedUnitType != UnitType.PIECE && previewUnitQty > 0) {
        Text(
          text = "Converted quantity: $previewPieces pcs · Line amount: ${SubledgerCalculationEngine.formatPaise(previewPieces.toLong() * previewPricePaise)}",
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
            val pricePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(priceInput)

            if (prod == null || unitQty == null || unitQty <= 0 || pricePaise == null || pricePaise <= 0L) {
              errorMessage = "Please enter valid product, positive quantity, and price."
              return@Button
            }
            val qtyPieces = convertQuantityToPieces(unitQty, selectedUnitType, piecesPerBox, boxesPerCarton)
            if (qtyPieces > selectedProductAvailablePieces) {
              errorMessage = "Requested $qtyPieces pcs exceeds sellable FEFO stock ($selectedProductAvailablePieces pcs)."
              return@Button
            }

            val multiplier = convertQuantityToPieces(1, selectedUnitType, piecesPerBox, boxesPerCarton).coerceAtLeast(1)
            val draft = SalesItemDraft(
              product = prod,
              quantityPieces = qtyPieces,
              unitPricePaise = pricePaise,
              unitType = selectedUnitType,
              unitQuantity = unitQty,
              unitRatePaise = pricePaise * multiplier.toLong()
            )
            val editIdx = editingItemIndex
            if (editIdx != null && editIdx in items.indices) {
              items[editIdx] = draft
              editingItemIndex = null
            } else {
              items.add(draft)
            }
            quantityInput = ""
            selectedUnitType = UnitType.PIECE
            errorMessage = null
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
                Text(
                  text = "${formatUnitQuantitySummary(item.unitQuantity, item.unitType, item.quantityPieces)} @ ${SubledgerCalculationEngine.formatPaise(item.unitPricePaise)}/pc = ${SubledgerCalculationEngine.formatPaise(item.lineTotalPaise)}",
                  style = MaterialTheme.typography.bodySmall,
                  color = FigmaMuted,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
              }
              Row {
                IconButton(
                  onClick = {
                    editingItemIndex = idx
                    selectedProductId = item.product.id
                    selectedUnitType = item.unitType
                    quantityInput = item.unitQuantity.toString()
                    priceInput = SubledgerCalculationEngine.formatPaiseForInput(item.unitPricePaise)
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
    AlertDialog(
      onDismissRequest = { showOverdueConfirmDialog = false },
      modifier = Modifier.testTag("sales_overdue_confirm_dialog"),
      title = { Text("Overdue Invoices Warning", fontWeight = FontWeight.Bold, color = FigmaAmber) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "${selectedCustomer?.shopName ?: "This shop"} has ${selectedOverdue.overdueCount} overdue bill(s) totaling ${SubledgerCalculationEngine.formatPaise(selectedOverdue.totalOverdueBalancePaise)}.",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = FigmaInk
          )
          selectedOverdue.oldestOverdueDueDate?.let { oldest ->
            Text(
              text = "Oldest overdue date: ${SubledgerCalculationEngine.formatDate(oldest)}",
              fontSize = 12.sp,
              color = FigmaMuted
            )
          }
          Text(
            text = "Do you want to proceed with issuing another credit invoice?",
            fontSize = 12.sp,
            color = FigmaMuted
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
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
          colors = ButtonDefaults.buttonColors(containerColor = FigmaAmber, contentColor = FigmaWhite),
          modifier = Modifier.testTag("confirm_overdue_sale_proceed_btn")
        ) {
          Text("Proceed Anyway")
        }
      },
      dismissButton = {
        TextButton(onClick = { showOverdueConfirmDialog = false }) {
          Text("Cancel", color = FigmaMuted)
        }
      }
    )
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
        autoFillPrice(cust.id, selectedProductId)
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
        autoFillPrice(selectedCustomerId, prod.id)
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
  var selectedCustId by remember { mutableStateOf(customer.id) }
  var showCustomerPicker by remember { mutableStateOf(false) }
  var amountInput by remember { mutableStateOf("") }
  var paymentDate by remember { mutableStateOf(System.currentTimeMillis()) }
  var selectedMethod by remember { mutableStateOf(PaymentMethod.UPI) }
  var notes by remember { mutableStateOf("") }
  var useManualAllocation by remember { mutableStateOf(false) }
  var manualObInput by remember(selectedCustId) { mutableStateOf("") }
  var manualInvInputs by remember(selectedCustId) { mutableStateOf<Map<Long, String>>(emptyMap()) }
  val operationRef = rememberSaveable(customer.id) { UUID.randomUUID().toString() }
  var submitInFlight by remember { mutableStateOf(false) }
  var errorText by remember { mutableStateOf<String?>(null) }

  val currentCust = allCustomers.find { it.id == selectedCustId } ?: customer
  val currentDue = customerBalances[selectedCustId] ?: 0L
  val currentAdvance = customerAdvances[selectedCustId] ?: 0L
  val currentOpeningDue = customerUnpaidOpeningBalances[selectedCustId] ?: 0L
  val unpaidInvoices = remember(allSalesInvoices, selectedCustId) {
    allSalesInvoices
      .filter {
        it.customerId == selectedCustId &&
          it.invoiceStatus == InvoiceStatus.ACTIVE &&
          it.paymentStatus != PaymentStatus.PAID &&
          it.balanceDuePaise > 0L
      }
      .sortedWith(compareBy<SalesInvoice> { it.invoiceDate }.thenBy { it.id })
  }
  val hasOpenDuesForAdvance = unpaidInvoices.isNotEmpty() || currentOpeningDue > 0L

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

  FullScreenFormModal(
    title = "Receive Customer Payment",
    subtitle = currentCust.shopName,
    primaryButtonText = if (isSubmitting || submitInFlight) "Saving..." else "Record Payment",
    primaryEnabled = !isSubmitting && !submitInFlight,
    primaryTestTag = "confirm_customer_payment_btn",
    modalTestTag = "receive_customer_payment_modal",
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (isSubmitting || submitInFlight) return@FullScreenFormModal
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
        selectedCustId,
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
        selectedTitle = currentCust.shopName,
        selectedSubtitle = buildString {
          append("Net Balance: ")
          append(if (currentDue < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(currentDue))}" else SubledgerCalculationEngine.formatPaise(currentDue))
          if (currentAdvance > 0L) {
            append(" • Advance: ${SubledgerCalculationEngine.formatPaise(currentAdvance)}")
          }
        },
        buttonTestTag = "customer_payment_party_selector",
        onClick = { showCustomerPicker = true }
      )

      if (currentAdvance > 0L && hasOpenDuesForAdvance) {
        OutlinedButton(
          onClick = {
            if (submitInFlight || isSubmitting) return@OutlinedButton
            val (obP, mapP, parseErr) = parseManualAllocationsOrError()
            if (parseErr != null) {
              errorText = parseErr
              return@OutlinedButton
            }
            submitInFlight = true
            onApplyAdvance(selectedCustId, useManualAllocation, mapP, obP) { err ->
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
      options = allCustomers.map { cust ->
        val bal = customerBalances[cust.id] ?: 0L
        SearchPickerOption(
          item = cust,
          id = cust.id,
          title = cust.shopName,
          subtitle = cust.phoneNumber,
          badge = if (bal < 0L) "Adv ${SubledgerCalculationEngine.formatPaise(kotlin.math.abs(bal))}" else SubledgerCalculationEngine.formatPaise(bal)
        )
      },
      selectedId = selectedCustId,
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
