package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.example.data.repository.SubledgerRepository
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.AdvanceReversalStrategy
import com.example.domain.model.Customer
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocation
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.Supplier
import com.example.ui.components.CurrencyText
import com.example.ui.components.EmptyStateView
import com.example.ui.components.IceTrackAdaptiveDialog
import com.example.ui.components.IceTrackWarningBanner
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
import com.example.ui.viewmodel.FinanceLifecycleViewModel
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.SalesViewModel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private enum class StatementTab(val label: String) {
  LEDGER("Ledger Timeline"),
  INVOICES("Invoices & Bills"),
  ALLOCATIONS("Advance & Allocations")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubledgerScreen(
  subledgerRepository: SubledgerRepository,
  modifier: Modifier = Modifier,
  filteredCustomerId: Long? = null,
  filteredCustomerName: String? = null,
  onClearCustomerFilter: (() -> Unit)? = null,
  filteredSupplierId: Long? = null,
  filteredSupplierName: String? = null,
  onClearSupplierFilter: (() -> Unit)? = null,
  customerNamesById: Map<Long, String> = emptyMap(),
  supplierNamesById: Map<Long, String> = emptyMap(),
  salesViewModel: SalesViewModel? = null,
  purchaseViewModel: PurchaseViewModel? = null,
  financeViewModel: FinanceLifecycleViewModel? = null,
  onOpenNotesAndAudit: (() -> Unit)? = null
) {
  val entries by subledgerRepository.allEntries.collectAsState(initial = emptyList())
  val vmCustomers by (salesViewModel?.allCustomersIncludingArchived ?: flowOf(emptyList())).collectAsState(initial = emptyList())
  val vmSuppliers by (purchaseViewModel?.allSuppliersIncludingArchived ?: flowOf(emptyList())).collectAsState(initial = emptyList())
  val vmSalesInvoices by (salesViewModel?.salesInvoices ?: flowOf(emptyList())).collectAsState(initial = emptyList())
  val vmPurchaseInvoices by (purchaseViewModel?.purchases ?: flowOf(emptyList())).collectAsState(initial = emptyList())
  val customerBalances by (salesViewModel?.customerBalances ?: flowOf(emptyMap())).collectAsState(initial = emptyMap())
  val customerAdvances by (salesViewModel?.customerAdvances ?: flowOf(emptyMap())).collectAsState(initial = emptyMap())
  val customerUnpaidOpening by (salesViewModel?.customerUnpaidOpeningBalances ?: flowOf(emptyMap())).collectAsState(initial = emptyMap())
  val supplierBalances by (purchaseViewModel?.supplierBalances ?: flowOf(emptyMap())).collectAsState(initial = emptyMap())
  val supplierAdvances by (purchaseViewModel?.supplierAdvances ?: flowOf(emptyMap())).collectAsState(initial = emptyMap())
  val supplierUnpaidOpening by (purchaseViewModel?.supplierUnpaidOpeningBalances ?: flowOf(emptyMap())).collectAsState(initial = emptyMap())
  val salesSubmitting by (salesViewModel?.isSubmitting ?: flowOf(false)).collectAsState(initial = false)
  val purchaseSubmitting by (purchaseViewModel?.isSubmitting ?: flowOf(false)).collectAsState(initial = false)

  val resolvedCustomerNames = remember(customerNamesById, vmCustomers) {
    val merged = customerNamesById.toMutableMap()
    vmCustomers.forEach { merged[it.id] = it.shopName }
    merged
  }
  val resolvedSupplierNames = remember(supplierNamesById, vmSuppliers) {
    val merged = supplierNamesById.toMutableMap()
    vmSuppliers.forEach { merged[it.id] = it.name }
    merged
  }

  val activePartyType = when {
    filteredCustomerId != null -> PartyType.CUSTOMER
    filteredSupplierId != null -> PartyType.SUPPLIER
    else -> null
  }
  val activePartyId = filteredCustomerId ?: filteredSupplierId

  val partyAllocationsFlow = remember(activePartyType, activePartyId, subledgerRepository) {
    if (activePartyType != null && activePartyId != null) {
      subledgerRepository.getAllAllocationsIncludingReversedForParty(activePartyType, activePartyId)
    } else {
      flowOf(emptyList())
    }
  }
  val partyAllocations by partyAllocationsFlow.collectAsState(initial = emptyList())

  val partyAdvanceFlow = remember(activePartyType, activePartyId, subledgerRepository) {
    if (activePartyType != null && activePartyId != null) {
      subledgerRepository.getAvailableAdvancePaise(activePartyType, activePartyId)
    } else {
      flowOf(0L)
    }
  }
  val partyAvailableAdvance by partyAdvanceFlow.collectAsState(initial = 0L)

  var selectedFilter by remember(filteredCustomerId, filteredSupplierId) {
    mutableStateOf(
      when {
        filteredCustomerId != null -> "CUSTOMER"
        filteredSupplierId != null -> "SUPPLIER"
        else -> "ALL"
      }
    )
  }
  var statementTab by remember(activePartyType, activePartyId) { mutableStateOf(StatementTab.LEDGER) }
  var entryToReverse by remember { mutableStateOf<SubledgerEntry?>(null) }
  var reverseError by remember { mutableStateOf<String?>(null) }
  var reverseReason by remember { mutableStateOf("") }
  var reverseStrategy by remember { mutableStateOf(AdvanceReversalStrategy.BLOCK_IF_CONSUMED) }
  var showReceiveCustomerPaymentDialog by remember { mutableStateOf<Customer?>(null) }
  var showRecordSupplierPaymentDialog by remember { mutableStateOf<Supplier?>(null) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val isSubmitting = financeViewModel?.uiState?.collectAsState()?.value?.isSubmitting ?: false

  val filteredEntries = remember(entries, filteredCustomerId, filteredSupplierId, selectedFilter) {
    entries.filter { entry ->
      when {
        filteredCustomerId != null -> entry.partyType == PartyType.CUSTOMER && entry.partyId == filteredCustomerId
        filteredSupplierId != null -> entry.partyType == PartyType.SUPPLIER && entry.partyId == filteredSupplierId
        selectedFilter == "CUSTOMER" -> entry.partyType == PartyType.CUSTOMER
        selectedFilter == "SUPPLIER" -> entry.partyType == PartyType.SUPPLIER
        else -> true
      }
    }
  }

  // Chronological running balance per entryId when viewing a single party statement
  val runningBalanceByEntryId = remember(filteredEntries, activePartyType) {
    if (activePartyType == null) {
      emptyMap()
    } else {
      val map = mutableMapOf<Long, Long>()
      var running = 0L
      val chronological = filteredEntries.sortedWith(compareBy<SubledgerEntry> { it.entryDate }.thenBy { it.id })
      for (entry in chronological) {
        if (!entry.isReversed) {
          running += if (activePartyType == PartyType.CUSTOMER) {
            entry.debitPaise - entry.creditPaise
          } else {
            entry.creditPaise - entry.debitPaise
          }
          map[entry.id] = running
        }
      }
      map
    }
  }

  val partySalesInvoices = remember(vmSalesInvoices, filteredCustomerId) {
    if (filteredCustomerId == null) emptyList()
    else vmSalesInvoices.filter { it.customerId == filteredCustomerId }
  }
  val partyPurchaseInvoices = remember(vmPurchaseInvoices, filteredSupplierId) {
    if (filteredSupplierId == null) emptyList()
    else vmPurchaseInvoices.filter { it.supplierId == filteredSupplierId }
  }

  val selectedCustomerObj = remember(vmCustomers, filteredCustomerId, filteredCustomerName) {
    filteredCustomerId?.let { cid ->
      vmCustomers.find { it.id == cid } ?: Customer(
        id = cid,
        shopName = filteredCustomerName ?: "Customer #$cid",
        ownerName = "",
        phoneNumber = "",
        address = ""
      )
    }
  }
  val selectedSupplierObj = remember(vmSuppliers, filteredSupplierId, filteredSupplierName) {
    filteredSupplierId?.let { sid ->
      vmSuppliers.find { it.id == sid } ?: Supplier(
        id = sid,
        name = filteredSupplierName ?: "Supplier #$sid",
        contactPerson = "",
        phoneNumber = "",
        address = ""
      )
    }
  }

  Scaffold(
    containerColor = FigmaBackground,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    modifier = modifier.fillMaxSize()
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(FigmaBackground)
        .padding(innerPadding)
        .padding(horizontal = 20.dp, vertical = 12.dp)
        .testTag("subledger_screen")
    ) {
      if (activePartyType == null) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
        ) {
          Column(modifier = Modifier.padding(14.dp)) {
            Text(
              text = "Immutable Transaction Subledger",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = FigmaInk
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = "Customer receivables and supplier payables are derived dynamically from these records. No arbitrary balance modifications permitted.",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
            if (onOpenNotesAndAudit != null) {
              Spacer(modifier = Modifier.height(8.dp))
              OutlinedButton(
                onClick = onOpenNotesAndAudit,
                modifier = Modifier
                  .fillMaxWidth()
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("open_notes_refunds_audit_btn")
              ) {
                Text("Credit/Debit Notes, Refunds & Audit Log", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FigmaNavy)
              }
            }
          }
        }
        Spacer(modifier = Modifier.height(12.dp))
      }

      if (filteredCustomerId != null) {
        val activePartyEntries = filteredEntries.filter { !it.isReversed }
        val customerBalance = SubledgerCalculationEngine.calculateCustomerBalance(activePartyEntries)
        val totalBilled = activePartyEntries.filter { it.entryType == SubledgerEntryType.INVOICE }.sumOf { it.debitPaise }
        val totalReceived = activePartyEntries.filter { it.entryType == SubledgerEntryType.PAYMENT }.sumOf { it.creditPaise }
        val openingNet = activePartyEntries.filter { it.entryType == SubledgerEntryType.OPENING_BALANCE }.sumOf { it.debitPaise - it.creditPaise }
        val now = System.currentTimeMillis()
        val overdueInvoices = partySalesInvoices.filter {
          it.invoiceStatus == InvoiceStatus.ACTIVE && it.paymentStatus != PaymentStatus.PAID &&
            PaymentAllocationEngine.isInvoiceOverdueAsOf(it.dueDate, now) && it.balanceDuePaise > 0L
        }

        // Preserve exact testTag & title for reminder/statement tests
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaTeal, RoundedCornerShape(10.dp))
            .testTag("subledger_customer_filter_banner")
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Customer Ledger: ${filteredCustomerName ?: resolvedCustomerNames[filteredCustomerId] ?: "Customer #$filteredCustomerId"}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FigmaInk
              )
              Text(
                text = "Live SSOT Outstanding: ${SubledgerCalculationEngine.formatPaise(customerBalance)} • ${filteredEntries.size} entries",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaTeal
              )
            }
            if (onClearCustomerFilter != null) {
              TextButton(
                onClick = onClearCustomerFilter,
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("clear_subledger_customer_filter_btn")
              ) {
                Text("Show All", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        var customerAdvanceIdemKey by rememberSaveable(filteredCustomerId, partyAvailableAdvance) {
          mutableStateOf(UUID.randomUUID().toString())
        }
        val customerAdvanceAppliedAt by rememberSaveable(filteredCustomerId, partyAvailableAdvance) {
          mutableStateOf(System.currentTimeMillis())
        }

        // Account Statement Summary Card
        AccountStatementSummaryCard(
          isCustomer = true,
          netBalancePaise = customerBalance,
          grossVolumeLabel = "Total Billed",
          grossVolumePaise = totalBilled,
          settledLabel = "Total Received",
          settledPaise = totalReceived,
          openingNetPaise = openingNet,
          availableAdvancePaise = partyAvailableAdvance,
          overdueCount = overdueInvoices.size,
          overdueTotalPaise = overdueInvoices.sumOf { it.balanceDuePaise },
          creditLimitPaise = selectedCustomerObj?.creditLimitPaise ?: 0L,
          paymentTermsDays = selectedCustomerObj?.paymentTermsDays ?: 7,
          primaryActionLabel = if (salesViewModel != null) "Receive Payment" else null,
          primaryActionTestTag = "statement_receive_payment_btn",
          onPrimaryAction = {
            selectedCustomerObj?.let { showReceiveCustomerPaymentDialog = it }
          },
          applyAdvanceTestTag = "statement_apply_advance_btn",
          onApplyAdvance = if (
            salesViewModel != null &&
            partyAvailableAdvance > 0L &&
            (
              partySalesInvoices.any { it.invoiceStatus == InvoiceStatus.ACTIVE && it.paymentStatus != PaymentStatus.PAID && it.balanceDuePaise > 0L } ||
                customerBalance > 0L ||
                (openingNet > 0L && customerBalance + partyAvailableAdvance > 0L)
              )
          ) {
            {
              salesViewModel.applyCustomerAdvance(
                customerId = filteredCustomerId,
                appliedAt = customerAdvanceAppliedAt,
                idempotencyKey = customerAdvanceIdemKey,
                onSuccess = { applied ->
                  customerAdvanceIdemKey = UUID.randomUUID().toString()
                  scope.launch {
                    snackbarHostState.showSnackbar("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)}.")
                  }
                },
                onError = { err -> scope.launch { snackbarHostState.showSnackbar(err) } }
              )
            }
          } else null
        )

        Spacer(modifier = Modifier.height(10.dp))
        StatementTabRow(
          selectedTab = statementTab,
          entryCount = filteredEntries.size,
          invoiceCount = partySalesInvoices.size,
          allocationCount = partyAllocations.size,
          onSelect = { statementTab = it }
        )
      } else if (filteredSupplierId != null) {
        val activePartyEntries = filteredEntries.filter { !it.isReversed }
        val supplierBalance = SubledgerCalculationEngine.calculateSupplierBalance(activePartyEntries)
        val totalPurchased = activePartyEntries.filter { it.entryType == SubledgerEntryType.INVOICE }.sumOf { it.creditPaise }
        val totalPaid = activePartyEntries.filter { it.entryType == SubledgerEntryType.PAYMENT }.sumOf { it.debitPaise }
        val openingNet = activePartyEntries.filter { it.entryType == SubledgerEntryType.OPENING_BALANCE }.sumOf { it.creditPaise - it.debitPaise }
        val now = System.currentTimeMillis()
        val overdueBills = partyPurchaseInvoices.filter {
          it.invoiceStatus == InvoiceStatus.ACTIVE && it.paymentStatus != PaymentStatus.PAID &&
            PaymentAllocationEngine.isInvoiceOverdueAsOf(it.dueDate, now) && it.balanceDuePaise > 0L
        }

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaTeal, RoundedCornerShape(10.dp))
            .testTag("subledger_supplier_filter_banner")
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Supplier Ledger: ${filteredSupplierName ?: resolvedSupplierNames[filteredSupplierId] ?: "Supplier #$filteredSupplierId"}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FigmaInk
              )
              Text(
                text = "Live SSOT Payable: ${SubledgerCalculationEngine.formatPaise(supplierBalance)} • ${filteredEntries.size} entries",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaTeal
              )
            }
            if (onClearSupplierFilter != null) {
              TextButton(
                onClick = onClearSupplierFilter,
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("clear_subledger_supplier_filter_btn")
              ) {
                Text("Show All", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        var supplierAdvanceIdemKey by rememberSaveable(filteredSupplierId, partyAvailableAdvance) {
          mutableStateOf(UUID.randomUUID().toString())
        }
        val supplierAdvanceAppliedAt by rememberSaveable(filteredSupplierId, partyAvailableAdvance) {
          mutableStateOf(System.currentTimeMillis())
        }

        AccountStatementSummaryCard(
          isCustomer = false,
          netBalancePaise = supplierBalance,
          grossVolumeLabel = "Total Purchased",
          grossVolumePaise = totalPurchased,
          settledLabel = "Total Paid",
          settledPaise = totalPaid,
          openingNetPaise = openingNet,
          availableAdvancePaise = partyAvailableAdvance,
          overdueCount = overdueBills.size,
          overdueTotalPaise = overdueBills.sumOf { it.balanceDuePaise },
          creditLimitPaise = selectedSupplierObj?.creditLimitPaise ?: 0L,
          paymentTermsDays = selectedSupplierObj?.creditTermsDays ?: 15,
          primaryActionLabel = if (purchaseViewModel != null) "Pay Supplier" else null,
          primaryActionTestTag = "statement_pay_supplier_btn",
          onPrimaryAction = {
            selectedSupplierObj?.let { showRecordSupplierPaymentDialog = it }
          },
          applyAdvanceTestTag = "statement_apply_supplier_advance_btn",
          onApplyAdvance = if (
            purchaseViewModel != null &&
            partyAvailableAdvance > 0L &&
            (
              partyPurchaseInvoices.any { it.invoiceStatus == InvoiceStatus.ACTIVE && it.paymentStatus != PaymentStatus.PAID && it.balanceDuePaise > 0L } ||
                supplierBalance > 0L ||
                (openingNet > 0L && supplierBalance + partyAvailableAdvance > 0L)
              )
          ) {
            {
              purchaseViewModel.applySupplierAdvance(
                supplierId = filteredSupplierId,
                appliedAt = supplierAdvanceAppliedAt,
                idempotencyKey = supplierAdvanceIdemKey,
                onSuccess = { applied ->
                  supplierAdvanceIdemKey = UUID.randomUUID().toString()
                  scope.launch {
                    snackbarHostState.showSnackbar("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)}.")
                  }
                },
                onError = { err -> scope.launch { snackbarHostState.showSnackbar(err) } }
              )
            }
          } else null
        )

        Spacer(modifier = Modifier.height(10.dp))
        StatementTabRow(
          selectedTab = statementTab,
          entryCount = filteredEntries.size,
          invoiceCount = partyPurchaseInvoices.size,
          allocationCount = partyAllocations.size,
          onSelect = { statementTab = it }
        )
      } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(
            selected = selectedFilter == "ALL",
            onClick = { selectedFilter = "ALL" },
            label = { Text("All Records (${entries.size})") },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal,
              containerColor = FigmaWhite,
              labelColor = FigmaInk
            ),
            border = FilterChipDefaults.filterChipBorder(
              borderColor = FigmaLine,
              selectedBorderColor = FigmaTeal,
              enabled = true,
              selected = selectedFilter == "ALL"
            )
          )
          FilterChip(
            selected = selectedFilter == "CUSTOMER",
            onClick = { selectedFilter = "CUSTOMER" },
            label = { Text("Shop AR") },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal,
              containerColor = FigmaWhite,
              labelColor = FigmaInk
            ),
            border = FilterChipDefaults.filterChipBorder(
              borderColor = FigmaLine,
              selectedBorderColor = FigmaTeal,
              enabled = true,
              selected = selectedFilter == "CUSTOMER"
            )
          )
          FilterChip(
            selected = selectedFilter == "SUPPLIER",
            onClick = { selectedFilter = "SUPPLIER" },
            label = { Text("Supplier AP") },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal,
              containerColor = FigmaWhite,
              labelColor = FigmaInk
            ),
            border = FilterChipDefaults.filterChipBorder(
              borderColor = FigmaLine,
              selectedBorderColor = FigmaTeal,
              enabled = true,
              selected = selectedFilter == "SUPPLIER"
            )
          )
        }
      }

      Spacer(modifier = Modifier.height(12.dp))

      when {
        activePartyType != null && statementTab == StatementTab.INVOICES -> {
          StatementInvoicesList(
            isCustomer = activePartyType == PartyType.CUSTOMER,
            salesInvoices = partySalesInvoices,
            purchaseInvoices = partyPurchaseInvoices
          )
        }
        activePartyType != null && statementTab == StatementTab.ALLOCATIONS -> {
          StatementAllocationsList(allocations = partyAllocations)
        }
        filteredEntries.isEmpty() -> {
          EmptyStateView(
            icon = Icons.Default.AccountBalanceWallet,
            title = "No Subledger Transactions Yet",
            message = "Opening balances and transactions will be recorded here immutably as you add shops and suppliers."
          )
        }
        else -> {
          LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
              .fillMaxSize()
              .testTag("subledger_entry_list")
          ) {
            items(filteredEntries, key = { it.id }) { entry ->
              val partyLabel = when (entry.partyType) {
                PartyType.CUSTOMER -> resolvedCustomerNames[entry.partyId] ?: "Shop #${entry.partyId}"
                PartyType.SUPPLIER -> resolvedSupplierNames[entry.partyId] ?: "Supplier #${entry.partyId}"
              }
              SubledgerEntryCard(
                entry = entry,
                partyLabel = partyLabel,
                runningBalancePaise = runningBalanceByEntryId[entry.id],
                canReversePayment = financeViewModel != null &&
                  entry.entryType == SubledgerEntryType.PAYMENT &&
                  !entry.isReversed,
                onReverseClick = {
                  reverseReason = ""
                  reverseError = null
                  reverseStrategy = AdvanceReversalStrategy.BLOCK_IF_CONSUMED
                  entryToReverse = entry
                }
              )
            }
          }
        }
      }
    }
  }

  // Statement direct Customer Payment Dialog
  showReceiveCustomerPaymentDialog?.let { targetCustomer ->
    if (salesViewModel != null) {
      var dialogAdvanceIdemKey by rememberSaveable(targetCustomer.id, customerAdvances[targetCustomer.id] ?: 0L) {
        mutableStateOf(UUID.randomUUID().toString())
      }
      val dialogAdvanceAppliedAt by rememberSaveable(targetCustomer.id, customerAdvances[targetCustomer.id] ?: 0L) {
        mutableStateOf(System.currentTimeMillis())
      }
      ReceiveCustomerPaymentDialog(
        customer = targetCustomer,
        allCustomers = vmCustomers.ifEmpty { listOf(targetCustomer) },
        customerBalances = customerBalances,
        customerAdvances = customerAdvances,
        customerUnpaidOpeningBalances = customerUnpaidOpening,
        allSalesInvoices = vmSalesInvoices,
        isSubmitting = salesSubmitting,
        onDismiss = { showReceiveCustomerPaymentDialog = null },
        onApplyAdvance = { custId, useManual, manualInvoices, manualOb, onError ->
          salesViewModel.applyCustomerAdvance(
            customerId = custId,
            useManualAllocation = useManual,
            manualInvoiceAllocations = manualInvoices,
            manualOpeningBalancePaise = manualOb,
            appliedAt = dialogAdvanceAppliedAt,
            idempotencyKey = dialogAdvanceIdemKey,
            onSuccess = { applied ->
              dialogAdvanceIdemKey = UUID.randomUUID().toString()
              showReceiveCustomerPaymentDialog = null
              scope.launch {
                snackbarHostState.showSnackbar("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)}.")
              }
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
            onSuccess = {
              showReceiveCustomerPaymentDialog = null
              scope.launch { snackbarHostState.showSnackbar("Customer payment recorded.") }
            },
            onError = onError
          )
        }
      )
    }
  }

  // Statement direct Supplier Payment Dialog
  showRecordSupplierPaymentDialog?.let { targetSupplier ->
    if (purchaseViewModel != null) {
      var dialogSupAdvanceIdemKey by rememberSaveable(targetSupplier.id, supplierAdvances[targetSupplier.id] ?: 0L) {
        mutableStateOf(UUID.randomUUID().toString())
      }
      val dialogSupAdvanceAppliedAt by rememberSaveable(targetSupplier.id, supplierAdvances[targetSupplier.id] ?: 0L) {
        mutableStateOf(System.currentTimeMillis())
      }
      RecordSupplierPaymentDialog(
        supplier = targetSupplier,
        allSuppliers = vmSuppliers.ifEmpty { listOf(targetSupplier) },
        supplierBalances = supplierBalances,
        supplierAdvances = supplierAdvances,
        supplierUnpaidOpeningBalances = supplierUnpaidOpening,
        allPurchaseInvoices = vmPurchaseInvoices,
        isSubmitting = purchaseSubmitting,
        onDismiss = { showRecordSupplierPaymentDialog = null },
        onApplyAdvance = { supId, useManual, manualInvoices, manualOb, onError ->
          purchaseViewModel.applySupplierAdvance(
            supplierId = supId,
            useManualAllocation = useManual,
            manualInvoiceAllocations = manualInvoices,
            manualOpeningBalancePaise = manualOb,
            appliedAt = dialogSupAdvanceAppliedAt,
            idempotencyKey = dialogSupAdvanceIdemKey,
            onSuccess = { applied ->
              dialogSupAdvanceIdemKey = UUID.randomUUID().toString()
              showRecordSupplierPaymentDialog = null
              scope.launch {
                snackbarHostState.showSnackbar("Applied advance of ${SubledgerCalculationEngine.formatPaise(applied)}.")
              }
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
            onSuccess = {
              showRecordSupplierPaymentDialog = null
              scope.launch { snackbarHostState.showSnackbar("Supplier payment recorded.") }
            },
            onError = onError
          )
        }
      )
    }
  }

  entryToReverse?.let { target ->
    val reverseIdemKey = rememberSaveable(target.id) { UUID.randomUUID().toString() }
    IceTrackAdaptiveDialog(
      title = "Reverse Payment #${target.id}",
      onDismiss = { entryToReverse = null },
      isDestructive = true,
      dialogTestTag = "reverse_payment_dialog",
      confirmButtonText = if (isSubmitting) "Reversing..." else "Reverse Payment",
      confirmEnabled = !isSubmitting,
      confirmTestTag = "confirm_reverse_payment_btn",
      onConfirm = {
        if (reverseReason.isBlank()) {
          reverseError = "Mandatory reversal reason is required."
          return@IceTrackAdaptiveDialog
        }
        financeViewModel?.reversePayment(
          entryId = target.id,
          reason = reverseReason,
          strategy = reverseStrategy,
          idempotencyKey = reverseIdemKey,
          onSuccess = { entryToReverse = null },
          onError = { reverseError = it }
        )
      },
      dismissButtonText = "Cancel"
    ) {
      val amtPaise = maxOf(target.debitPaise, target.creditPaise)
      Text(
        text = "${if (target.partyType == PartyType.CUSTOMER) "Shop Receipt" else "Supplier Payment"}: ${SubledgerCalculationEngine.formatPaise(amtPaise)}",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = FigmaInk
      )
      IceTrackWarningBanner(
        message = "This creates a permanent reversal audit entry and updates affected invoice balances. Enter a clear reason before confirming.",
        isError = false
      )
      Text(
        text = "If part of this payment created Advance Credit that was later used:",
        style = MaterialTheme.typography.bodySmall,
        color = FigmaMuted
      )
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AdvanceReversalStrategy.values().forEach { strategy ->
          FilterChip(
            selected = reverseStrategy == strategy,
            onClick = { reverseStrategy = strategy },
            label = { Text(strategy.displayName, style = MaterialTheme.typography.labelMedium) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaNavy
            ),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          )
        }
      }
      OutlinedTextField(
        value = reverseReason,
        onValueChange = { reverseReason = it; reverseError = null },
        label = { Text("Reason for Reversal *") },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("reverse_payment_reason_input")
      )
      InvoiceErrorBanner(reverseError, "reverse_payment_error")
    }
  }
}

@Composable
private fun AccountStatementSummaryCard(
  isCustomer: Boolean,
  netBalancePaise: Long,
  grossVolumeLabel: String,
  grossVolumePaise: Long,
  settledLabel: String,
  settledPaise: Long,
  openingNetPaise: Long,
  availableAdvancePaise: Long,
  overdueCount: Int,
  overdueTotalPaise: Long,
  creditLimitPaise: Long,
  paymentTermsDays: Int,
  primaryActionLabel: String?,
  primaryActionTestTag: String,
  onPrimaryAction: () -> Unit,
  applyAdvanceTestTag: String,
  onApplyAdvance: (() -> Unit)?
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("party_account_statement")
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column {
          Text(
            text = when {
              netBalancePaise < 0L -> if (isCustomer) "Net Customer Advance" else "Net Advance Paid"
              isCustomer -> "Net Receivable"
              else -> "Net Payable"
            },
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          val displayAmt = kotlin.math.abs(netBalancePaise)
          Text(
            text = SubledgerCalculationEngine.formatPaise(displayAmt),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = when {
              netBalancePaise > 0L -> FigmaRed
              netBalancePaise < 0L -> FigmaTeal
              else -> FigmaInk
            }
          )
        }

        Column(horizontalAlignment = Alignment.End) {
          Text(
            text = "Terms: $paymentTermsDays days",
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = FigmaInk
          )
          Text(
            text = if (creditLimitPaise > 0L) "Limit: ${SubledgerCalculationEngine.formatPaise(creditLimitPaise)}" else "No credit limit",
            fontSize = 11.sp,
            color = FigmaMuted
          )
        }
      }

      HorizontalDivider(color = FigmaLine)

      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        StatementMetricCell(label = grossVolumeLabel, value = SubledgerCalculationEngine.formatPaise(grossVolumePaise))
        StatementMetricCell(label = settledLabel, value = SubledgerCalculationEngine.formatPaise(settledPaise))
        StatementMetricCell(
          label = "Available Adv",
          value = SubledgerCalculationEngine.formatPaise(availableAdvancePaise),
          valueColor = if (availableAdvancePaise > 0L) FigmaTeal else FigmaMuted
        )
      }

      if (openingNetPaise != 0L || overdueCount > 0) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          if (openingNetPaise != 0L) {
            Text(
              text = "Opening Bal: ${SubledgerCalculationEngine.formatPaise(openingNetPaise)}",
              fontSize = 11.sp,
              color = FigmaMuted
            )
          }
          if (overdueCount > 0) {
            Text(
              text = "$overdueCount Overdue Bills (${SubledgerCalculationEngine.formatPaise(overdueTotalPaise)})",
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              color = FigmaRed
            )
          }
        }
      }

      if (primaryActionLabel != null || onApplyAdvance != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
          if (primaryActionLabel != null) {
            Button(
              onClick = onPrimaryAction,
              colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag(primaryActionTestTag)
            ) {
              Text(primaryActionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
          }
          if (onApplyAdvance != null) {
            OutlinedButton(
              onClick = onApplyAdvance,
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag(applyAdvanceTestTag)
            ) {
              Text("Apply Advance", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FigmaTeal)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun StatementMetricCell(
  label: String,
  value: String,
  valueColor: androidx.compose.ui.graphics.Color = FigmaInk
) {
  Column {
    Text(text = label, fontSize = 10.sp, color = FigmaMuted)
    Text(text = value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = valueColor)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatementTabRow(
  selectedTab: StatementTab,
  entryCount: Int,
  invoiceCount: Int,
  allocationCount: Int,
  onSelect: (StatementTab) -> Unit
) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    StatementTab.values().forEach { tab ->
      val countSuffix = when (tab) {
        StatementTab.LEDGER -> " ($entryCount)"
        StatementTab.INVOICES -> " ($invoiceCount)"
        StatementTab.ALLOCATIONS -> " ($allocationCount)"
      }
      val tag = when (tab) {
        StatementTab.LEDGER -> "statement_tab_ledger"
        StatementTab.INVOICES -> "statement_tab_invoices"
        StatementTab.ALLOCATIONS -> "statement_tab_allocations"
      }
      FilterChip(
        selected = selectedTab == tab,
        onClick = { onSelect(tab) },
        label = { Text("${tab.label}$countSuffix", fontSize = 11.sp) },
        colors = FilterChipDefaults.filterChipColors(
          selectedContainerColor = FigmaSoftTeal,
          selectedLabelColor = FigmaTeal,
          containerColor = FigmaWhite,
          labelColor = FigmaInk
        ),
        border = FilterChipDefaults.filterChipBorder(
          borderColor = FigmaLine,
          selectedBorderColor = FigmaTeal,
          enabled = true,
          selected = selectedTab == tab
        ),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag(tag)
      )
    }
  }
}

@Composable
private fun StatementInvoicesList(
  isCustomer: Boolean,
  salesInvoices: List<SalesInvoice>,
  purchaseInvoices: List<PurchaseInvoice>
) {
  val now = System.currentTimeMillis()
  if ((isCustomer && salesInvoices.isEmpty()) || (!isCustomer && purchaseInvoices.isEmpty())) {
    EmptyStateView(
      icon = Icons.Default.AccountBalanceWallet,
      title = if (isCustomer) "No Sales Invoices" else "No Purchase Bills",
      message = "Invoices recorded for this account will show payment allocation breakdown here."
    )
    return
  }

  LazyColumn(
    verticalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier
      .fillMaxSize()
      .testTag("statement_invoices_list")
  ) {
    if (isCustomer) {
      items(salesInvoices, key = { it.id }) { inv ->
        val isOverdue = inv.invoiceStatus == InvoiceStatus.ACTIVE &&
          inv.paymentStatus != PaymentStatus.PAID &&
          PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, now) && inv.balanceDuePaise > 0L
        StatementInvoiceBreakdownCard(
          invoiceNumber = inv.invoiceNumber,
          invoiceDate = inv.invoiceDate,
          dueDate = inv.dueDate,
          totalPaise = inv.totalAmountPaise,
          paidPaise = inv.paidAmountPaise,
          balanceDuePaise = inv.balanceDuePaise,
          statusText = when {
            inv.invoiceStatus == InvoiceStatus.CANCELLED -> "CANCELLED"
            isOverdue -> "OVERDUE"
            else -> inv.paymentStatus.displayName
          },
          isOverdue = isOverdue,
          isPaid = inv.paymentStatus == PaymentStatus.PAID
        )
      }
    } else {
      items(purchaseInvoices, key = { it.id }) { inv ->
        val isOverdue = inv.invoiceStatus == InvoiceStatus.ACTIVE &&
          inv.paymentStatus != PaymentStatus.PAID &&
          PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, now) && inv.balanceDuePaise > 0L
        StatementInvoiceBreakdownCard(
          invoiceNumber = inv.invoiceNumber,
          invoiceDate = inv.invoiceDate,
          dueDate = inv.dueDate,
          totalPaise = inv.totalAmountPaise,
          paidPaise = inv.paidAmountPaise,
          balanceDuePaise = inv.balanceDuePaise,
          statusText = when {
            inv.invoiceStatus == InvoiceStatus.CANCELLED -> "CANCELLED"
            isOverdue -> "OVERDUE"
            else -> inv.paymentStatus.displayName
          },
          isOverdue = isOverdue,
          isPaid = inv.paymentStatus == PaymentStatus.PAID
        )
      }
    }
  }
}

@Composable
private fun StatementInvoiceBreakdownCard(
  invoiceNumber: String,
  invoiceDate: Long,
  dueDate: Long,
  totalPaise: Long,
  paidPaise: Long,
  balanceDuePaise: Long,
  statusText: String,
  isOverdue: Boolean,
  isPaid: Boolean
) {
  Card(
    shape = RoundedCornerShape(10.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, if (isOverdue) FigmaRed.copy(alpha = 0.45f) else FigmaLine, RoundedCornerShape(10.dp))
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(invoiceNumber, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = when {
            isOverdue -> FigmaRed.copy(alpha = 0.12f)
            isPaid -> FigmaSoftTeal
            else -> FigmaAmber.copy(alpha = 0.14f)
          }
        ) {
          Text(
            text = statusText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = when {
              isOverdue -> FigmaRed
              isPaid -> FigmaTeal
              else -> FigmaAmber
            },
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
          )
        }
      }
      Text(
        text = buildString {
          append("Date: ${SubledgerCalculationEngine.formatDate(invoiceDate)}")
          if (dueDate > 0L) append(" • Due: ${SubledgerCalculationEngine.formatDate(dueDate)}")
        },
        fontSize = 11.sp,
        color = FigmaMuted
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Total: ${SubledgerCalculationEngine.formatPaise(totalPaise)}", fontSize = 12.sp, color = FigmaInk)
        Text("Paid: ${SubledgerCalculationEngine.formatPaise(paidPaise)}", fontSize = 12.sp, color = FigmaTeal, fontWeight = FontWeight.SemiBold)
        Text(
          text = "Due: ${SubledgerCalculationEngine.formatPaise(balanceDuePaise)}",
          fontSize = 12.sp,
          fontWeight = FontWeight.Bold,
          color = if (balanceDuePaise > 0L) FigmaRed else FigmaTeal
        )
      }
    }
  }
}

@Composable
private fun StatementAllocationsList(
  allocations: List<PaymentAllocation>
) {
  if (allocations.isEmpty()) {
    EmptyStateView(
      icon = Icons.Default.AccountBalanceWallet,
      title = "No Advance or Payment Allocations",
      message = "FIFO and manual invoice payment allocations plus unallocated advances will appear here."
    )
    return
  }

  LazyColumn(
    verticalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier
      .fillMaxSize()
      .testTag("statement_allocations_list")
  ) {
    items(allocations, key = { it.id }) { alloc ->
      Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = if (alloc.isReversed) FigmaBackground else FigmaWhite),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, if (alloc.isReversed) FigmaRed.copy(alpha = 0.3f) else FigmaLine, RoundedCornerShape(10.dp))
      ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
              Surface(
                shape = RoundedCornerShape(6.dp),
                color = when {
                  alloc.isReversed -> FigmaRed.copy(alpha = 0.12f)
                  alloc.allocationType == PaymentAllocationType.ADVANCE -> FigmaSoftTeal
                  else -> FigmaBackground
                }
              ) {
                Text(
                  text = if (alloc.isReversed) "${alloc.allocationType.name} (CONSUMED/REV)" else alloc.allocationType.name,
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Bold,
                  color = if (alloc.isReversed) FigmaRed else FigmaTeal,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
              }
              if (alloc.isFromAdvanceConsumption) {
                Text("From Adv", fontSize = 10.sp, color = FigmaNavy, fontWeight = FontWeight.SemiBold)
              }
            }
            Text(
              text = SubledgerCalculationEngine.formatPaise(alloc.allocatedAmountPaise),
              fontWeight = FontWeight.Bold,
              fontSize = 13.sp,
              color = if (alloc.isReversed) FigmaMuted else FigmaInk
            )
          }
          Text(
            text = buildString {
              append("Payment #${alloc.paymentId}")
              alloc.invoiceId?.let { append(" -> Inv #$it") }
              append(" • ${SubledgerCalculationEngine.formatDate(alloc.allocatedAt)}")
            },
            fontSize = 11.sp,
            color = FigmaMuted
          )
          if (alloc.notes.isNotBlank()) {
            Text(text = alloc.notes, fontSize = 11.sp, color = FigmaInk)
          }
        }
      }
    }
  }
}

@Composable
fun SubledgerEntryCard(
  entry: SubledgerEntry,
  partyLabel: String = "",
  runningBalancePaise: Long? = null,
  canReversePayment: Boolean = false,
  onReverseClick: () -> Unit = {}
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = if (entry.isReversed) FigmaBackground else FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, if (entry.isReversed) FigmaRed.copy(alpha = 0.35f) else FigmaLine, RoundedCornerShape(12.dp))
  ) {
    Column(modifier = Modifier.padding(14.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (entry.isReversed) FigmaRed.copy(alpha = 0.12f) else FigmaSoftTeal
          ) {
            Text(
              text = if (entry.isReversed) "REVERSED" else if (entry.partyType == PartyType.CUSTOMER) "SHOP AR" else "SUPPLIER AP",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = if (entry.isReversed) FigmaRed else FigmaTeal,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
          }

          Spacer(modifier = Modifier.padding(4.dp))

          Text(
            text = entry.entryType.displayName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (entry.isReversed) FigmaMuted else FigmaInk
          )
        }

        Text(
          text = SubledgerCalculationEngine.formatDate(entry.entryDate),
          style = MaterialTheme.typography.labelSmall,
          color = FigmaMuted
        )
      }

      if (partyLabel.isNotBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = partyLabel,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = FigmaNavy,
          modifier = Modifier.testTag("subledger_party_name_${entry.id}")
        )
      }

      Spacer(modifier = Modifier.height(6.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
          Text(
            text = if (entry.notes.isNotBlank()) entry.notes else "Ref: ${entry.referenceType} #${entry.referenceId}",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted
          )
          if (runningBalancePaise != null && !entry.isReversed) {
            Text(
              text = "Running Balance: ${SubledgerCalculationEngine.formatPaise(runningBalancePaise)}",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = if (runningBalancePaise > 0L) FigmaInk else FigmaTeal,
              modifier = Modifier.testTag("running_balance_${entry.id}")
            )
          }
          if (entry.isReversed && !entry.reversalReason.isNullOrBlank()) {
            Text(
              text = "Reversed: ${entry.reversalReason}",
              style = MaterialTheme.typography.labelSmall,
              color = FigmaRed
            )
          }
        }

        Row {
          if (entry.debitPaise > 0L) {
            Column(horizontalAlignment = Alignment.End) {
              Text(
                text = "Debit",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaMuted
              )
              CurrencyText(paise = entry.debitPaise, fontSize = 14)
            }
          }
          if (entry.creditPaise > 0L) {
            Column(horizontalAlignment = Alignment.End) {
              Text(
                text = "Credit",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaMuted
              )
              CurrencyText(paise = entry.creditPaise, fontSize = 14, isReceivable = false)
            }
          }
        }
      }

      if (canReversePayment) {
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
          onClick = onReverseClick,
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("reverse_payment_btn_${entry.id}")
        ) {
          Text("Reverse Payment", fontSize = 12.sp, color = FigmaRed, fontWeight = FontWeight.SemiBold)
        }
      }
    }
  }
}
