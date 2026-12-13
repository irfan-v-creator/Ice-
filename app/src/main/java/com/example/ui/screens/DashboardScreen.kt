package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.ui.components.StatCard
import com.example.ui.navigation.QuickActionType
import com.example.ui.navigation.Screen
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
import com.example.ui.viewmodel.DashboardActivityItem
import com.example.ui.viewmodel.DashboardDateFilter
import com.example.ui.viewmodel.DashboardLoadState
import com.example.ui.viewmodel.DashboardUiState
import com.example.ui.viewmodel.DashboardViewModel

@Composable
fun DashboardScreen(
  viewModel: DashboardViewModel,
  onNavigate: (Screen) -> Unit,
  onQuickAddProduct: () -> Unit,
  onQuickAddCustomer: () -> Unit,
  onQuickAddSupplier: () -> Unit,
  onQuickAction: ((QuickActionType) -> Unit)? = null,
  onOpenLowStockAlert: () -> Unit = { onNavigate(Screen.STOCK) },
  onOpenExpiringSoonAlert: () -> Unit = { onNavigate(Screen.STOCK) },
  onOpenExpiredStockAlert: () -> Unit = { onNavigate(Screen.STOCK) },
  onOpenOverdueCustomersAlert: () -> Unit = { onNavigate(Screen.PAYMENT_REMINDERS) },
  onOpenOverdueSuppliersAlert: () -> Unit = { onNavigate(Screen.PURCHASE) },
  modifier: Modifier = Modifier
) {
  val state by viewModel.uiState.collectAsState()
  val lifecycleOwner = LocalLifecycleOwner.current

  DisposableEffect(lifecycleOwner, viewModel) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.refreshNow(showRefreshingIndicator = false)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  DashboardContent(
    state = state,
    onSelectDateFilter = viewModel::setDateFilter,
    onRefresh = { viewModel.refreshNow(showRefreshingIndicator = true) },
    onNavigate = onNavigate,
    onQuickAddProduct = onQuickAddProduct,
    onQuickAddCustomer = onQuickAddCustomer,
    onQuickAddSupplier = onQuickAddSupplier,
    onQuickAction = onQuickAction,
    onOpenLowStockAlert = onOpenLowStockAlert,
    onOpenExpiringSoonAlert = onOpenExpiringSoonAlert,
    onOpenExpiredStockAlert = onOpenExpiredStockAlert,
    onOpenOverdueCustomersAlert = onOpenOverdueCustomersAlert,
    onOpenOverdueSuppliersAlert = onOpenOverdueSuppliersAlert,
    modifier = modifier
  )
}

@Composable
internal fun DashboardContent(
  state: DashboardUiState,
  onSelectDateFilter: (DashboardDateFilter) -> Unit,
  onRefresh: () -> Unit,
  onNavigate: (Screen) -> Unit,
  onQuickAddProduct: () -> Unit,
  onQuickAddCustomer: () -> Unit,
  onQuickAddSupplier: () -> Unit,
  onOpenLowStockAlert: () -> Unit,
  onOpenExpiringSoonAlert: () -> Unit,
  onOpenExpiredStockAlert: () -> Unit,
  onOpenOverdueCustomersAlert: () -> Unit,
  onOpenOverdueSuppliersAlert: () -> Unit,
  onQuickAction: ((QuickActionType) -> Unit)? = null,
  modifier: Modifier = Modifier
) {
  val scrollState = rememberScrollState()
  var recentActivityExpanded by rememberSaveable { mutableStateOf(false) }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(FigmaBackground)
      .testTag("dashboard_screen"),
    contentAlignment = Alignment.TopCenter
  ) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 680.dp)
      .verticalScroll(scrollState)
      .padding(horizontal = 16.dp, vertical = 14.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // Compact Header
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
        Text(
          text = state.businessName,
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
          color = FigmaInk,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = "Business Overview · ${state.selectedDateFilter.label}",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
      }

      IconButton(
        onClick = onRefresh,
        modifier = Modifier
          .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
          .testTag("dashboard_refresh_btn")
      ) {
        if (state.isRefreshing) {
          CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = FigmaTeal
          )
        } else {
          Icon(
            imageVector = Icons.Default.Refresh,
            contentDescription = "Refresh Dashboard",
            tint = FigmaNavy
          )
        }
      }
    }

    // State-driven primary body (never displays premature ₹0.00 during LOADING)
    when (state.loadState) {
      DashboardLoadState.LOADING -> {
        DashboardLoadingCard()
      }

      DashboardLoadState.ERROR -> {
        DashboardErrorCard(
          message = state.errorMessage ?: "Unable to load business overview.",
          onRetry = onRefresh
        )
      }

      DashboardLoadState.EMPTY, DashboardLoadState.LOADED -> {
        // 4 Date Filter Chips
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          DashboardDateFilter.entries.forEach { filter ->
            val selected = state.selectedDateFilter == filter
            FilterChip(
              selected = selected,
              onClick = { onSelectDateFilter(filter) },
              label = { Text(filter.label, maxLines = 1, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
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
                selected = selected
              ),
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("dashboard_filter_${filter.name}")
            )
          }
        }

        if (state.loadState == DashboardLoadState.EMPTY) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = FigmaSoftTeal,
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
              .testTag("dashboard_empty_banner")
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.Info, contentDescription = null, tint = FigmaTeal, modifier = Modifier.size(18.dp))
              Text(
                text = "No transactions recorded yet. Add products, suppliers, or sales to see live business figures.",
                style = MaterialTheme.typography.bodySmall,
                color = FigmaInk
              )
            }
          }
        }

        // Legacy Data Limitations Disclosure (if present in database)
        if (state.legacyLimitations.hasAnyLimitations) {
          val messages = state.legacyLimitations.toDisclosureMessages()
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = FigmaAmber.copy(alpha = 0.10f),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaAmber.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
              .clickable { onNavigate(Screen.REPORTS) }
              .defaultMinSize(minHeight = 48.dp)
              .testTag("dashboard_legacy_limitations_banner")
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.Warning, contentDescription = "Legacy Data Disclosure", tint = FigmaAmber, modifier = Modifier.size(18.dp))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Legacy V5 data notice (${messages.size})",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = FigmaAmber
                )
                Text(
                  text = messages.firstOrNull() ?: "Some migrated V5 records lack complete historical breakdown. Tap to view Reports.",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaInk,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }

        // Direct Quick Actions (4 primary visible + collapsible 4 secondary)
        val dispatchQuickAction: (QuickActionType) -> Unit = { actionType ->
          if (onQuickAction != null) {
            onQuickAction(actionType)
          } else {
            when (actionType) {
              QuickActionType.NEW_SALE -> onNavigate(Screen.SALES)
              QuickActionType.NEW_PURCHASE -> onNavigate(Screen.PURCHASE)
              QuickActionType.RECEIVE_PAYMENT -> onNavigate(Screen.SALES)
              QuickActionType.PAY_SUPPLIER -> onNavigate(Screen.PURCHASE)
              QuickActionType.ADD_PRODUCT -> onQuickAddProduct()
              QuickActionType.ADD_EXPENSE -> onNavigate(Screen.EXPENSES)
              QuickActionType.ADD_SHOP -> onQuickAddCustomer()
              QuickActionType.ADD_SUPPLIER -> onQuickAddSupplier()
            }
          }
        }
        DashboardQuickActionsCard(onQuickAction = dispatchQuickAction)

        // 6 Primary Metrics (2x3 Compact Grid)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            DashboardMetricTile(
              label = "Total Sales",
              amountPaise = state.totalSalesPaise,
              subtitle = if (state.salesAdjustmentDeltaPaise != 0L) {
                "Incl. adj ${formatSignedPaise(state.salesAdjustmentDeltaPaise)}"
              } else {
                state.selectedDateFilter.label
              },
              testTagValue = "metric_total_sales",
              modifier = Modifier.weight(1f)
            )
            DashboardMetricTile(
              label = "Total Purchases",
              amountPaise = state.totalPurchasesPaise,
              subtitle = if (state.purchaseCapitalizedChargesPaise > 0L) {
                "Cap. freight ${SubledgerCalculationEngine.formatPaise(state.purchaseCapitalizedChargesPaise)}"
              } else if (state.purchaseAdjustmentDeltaPaise != 0L) {
                "Incl. adj ${formatSignedPaise(state.purchaseAdjustmentDeltaPaise)}"
              } else {
                "Net billed purchases"
              },
              testTagValue = "metric_total_purchases",
              modifier = Modifier.weight(1f)
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            DashboardMetricTile(
              label = "Money Received",
              amountPaise = state.moneyReceivedPaise,
              subtitle = "Customer cash/bank in",
              accentPositive = FigmaTeal,
              testTagValue = "metric_money_received",
              modifier = Modifier.weight(1f)
            )
            DashboardMetricTile(
              label = "Paid to Suppliers",
              amountPaise = state.paidToSuppliersPaise,
              subtitle = "Supplier cash/bank out",
              testTagValue = "metric_paid_to_suppliers",
              modifier = Modifier.weight(1f)
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            DashboardMetricTile(
              label = "Expenses",
              amountPaise = state.totalExpensesPaise,
              subtitle = if (state.nonInventoryPurchaseChargesPaise > 0L) {
                "OpEx ${SubledgerCalculationEngine.formatPaise(state.operatingExpensesPaise)} + Non-inv ${SubledgerCalculationEngine.formatPaise(state.nonInventoryPurchaseChargesPaise)}"
              } else {
                "Operating expenses"
              },
              testTagValue = "metric_expenses",
              modifier = Modifier.weight(1f)
            )
            DashboardMetricTile(
              label = "Gross Profit",
              amountPaise = state.grossProfitPaise,
              subtitle = "Sales minus COGS (${SubledgerCalculationEngine.formatPaise(state.recognizedCogsPaise)})",
              accentPositive = FigmaTeal,
              testTagValue = "metric_gross_profit",
              modifier = Modifier.weight(1f)
            )
          }
        }

        // Separate Refund Information Card (strictly separate from sales, cash collections, and pending liabilities)
        Card(
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
            .clickable { onNavigate(Screen.NOTES_REFUNDS_AUDIT) }
            .testTag("dashboard_refunds_card")
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = "Refunds (${state.selectedDateFilter.label})",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = FigmaInk
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Customer Refunds Paid",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaMuted
                )
                Text(
                  text = SubledgerCalculationEngine.formatPaise(state.customerRefundsPaidPaise),
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = if (state.customerRefundsPaidPaise > 0L) FigmaRed else FigmaInk,
                  modifier = Modifier.testTag("metric_customer_refunds_paid")
                )
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Supplier Refunds Received",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaMuted
                )
                Text(
                  text = SubledgerCalculationEngine.formatPaise(state.supplierRefundsReceivedPaise),
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = if (state.supplierRefundsReceivedPaise > 0L) FigmaTeal else FigmaInk,
                  modifier = Modifier.testTag("metric_supplier_refunds_received")
                )
              }
            }
            if (state.pendingCustomerRefundsPaise > 0L || state.pendingSupplierRefundsPaise > 0L) {
              HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)
              val pendingParts = buildList {
                if (state.pendingCustomerRefundsPaise > 0L) {
                  add("Pending customer payout: ${SubledgerCalculationEngine.formatPaise(state.pendingCustomerRefundsPaise)}")
                }
                if (state.pendingSupplierRefundsPaise > 0L) {
                  add("Pending supplier recovery: ${SubledgerCalculationEngine.formatPaise(state.pendingSupplierRefundsPaise)}")
                }
              }
              Text(
                text = "${pendingParts.joinToString(" · ")} (not yet paid/received)",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaAmber,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("dashboard_pending_refunds_notice")
              )
            }
          }
        }

        // Prominent "+ New sale" action button (preserved existing action)
        Button(
          onClick = { onNavigate(Screen.SALES) },
          colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("new_sale_action_btn")
        ) {
          Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text("New sale", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }

        // Live Outstanding Balances Card (All-Time, independent of selected Dashboard period)
        Card(
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
            .testTag("dashboard_outstanding_card")
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = "Live Outstanding Balances",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = FigmaInk
              )
              Text(
                text = "All Time",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaMuted
              )
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              BalanceItemCell(
                label = "Customer Receivables",
                amountPaise = state.totalReceivablesPaise,
                archivedNote = if (state.archivedReceivablesPaise > 0L) {
                  "Incl. ${SubledgerCalculationEngine.formatPaise(state.archivedReceivablesPaise)} archived"
                } else null,
                valueColor = if (state.totalReceivablesPaise > 0L) FigmaInk else FigmaMuted,
                onClick = { onNavigate(Screen.CUSTOMERS) },
                testTagValue = "balance_customer_receivables",
                modifier = Modifier.weight(1f)
              )
              BalanceItemCell(
                label = "Supplier Payables",
                amountPaise = state.totalPayablesPaise,
                archivedNote = if (state.archivedPayablesPaise > 0L) {
                  "Incl. ${SubledgerCalculationEngine.formatPaise(state.archivedPayablesPaise)} archived"
                } else null,
                valueColor = if (state.totalPayablesPaise > 0L) FigmaRed else FigmaMuted,
                onClick = { onNavigate(Screen.SUPPLIERS) },
                testTagValue = "balance_supplier_payables",
                modifier = Modifier.weight(1f)
              )
            }

            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              BalanceItemCell(
                label = "Customer Advances",
                amountPaise = state.totalCustomerAdvancesPaise,
                archivedNote = if (state.archivedCustomerAdvancesPaise > 0L) {
                  "Incl. ${SubledgerCalculationEngine.formatPaise(state.archivedCustomerAdvancesPaise)} archived"
                } else null,
                valueColor = if (state.totalCustomerAdvancesPaise > 0L) FigmaTeal else FigmaMuted,
                onClick = { onNavigate(Screen.CUSTOMERS) },
                testTagValue = "balance_customer_advances",
                modifier = Modifier.weight(1f)
              )
              BalanceItemCell(
                label = "Supplier Advances",
                amountPaise = state.totalSupplierAdvancesPaise,
                archivedNote = if (state.archivedSupplierAdvancesPaise > 0L) {
                  "Incl. ${SubledgerCalculationEngine.formatPaise(state.archivedSupplierAdvancesPaise)} archived"
                } else null,
                valueColor = if (state.totalSupplierAdvancesPaise > 0L) FigmaTeal else FigmaMuted,
                onClick = { onNavigate(Screen.SUPPLIERS) },
                testTagValue = "balance_supplier_advances",
                modifier = Modifier.weight(1f)
              )
            }
          }
        }

        // 4 Business Alerts Card (clickable to corresponding screen & exact filter)
        Card(
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
            .testTag("dashboard_alerts_card")
        ) {
          Column(modifier = Modifier.padding(14.dp)) {
            Text(
              text = "Business Alerts",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = FigmaInk
            )
            Spacer(modifier = Modifier.height(6.dp))

            AlertNavigationRow(
              title = "Low Stock",
              valueText = "${state.alerts.lowStockCount} product(s)",
              subtitle = "Sellable stock at or below minimum level",
              highlightColor = if (state.alerts.lowStockCount > 0) FigmaAmber else FigmaTeal,
              onClick = onOpenLowStockAlert,
              testTagValue = "alert_low_stock"
            )
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)

            AlertNavigationRow(
              title = "Expiring Soon",
              valueText = "${state.alerts.expiringBatchCount} batch(es)",
              subtitle = "Active batches expiring within 7 days",
              highlightColor = if (state.alerts.expiringBatchCount > 0) FigmaAmber else FigmaTeal,
              onClick = onOpenExpiringSoonAlert,
              testTagValue = "alert_expiring_soon"
            )
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)

            AlertNavigationRow(
              title = "Expired Stock",
              valueText = "${state.alerts.expiredBatchCount} batch(es)",
              subtitle = if (state.alerts.expiredPiecesCount > 0) {
                "${state.alerts.expiredPiecesCount} pcs unsellable · Value ${SubledgerCalculationEngine.formatPaise(state.expiredStockValuePaise)}"
              } else {
                "No expired stocked batches"
              },
              highlightColor = if (state.alerts.expiredBatchCount > 0) FigmaRed else FigmaTeal,
              onClick = onOpenExpiredStockAlert,
              testTagValue = "alert_expired_stock"
            )
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)

            // Overdue Payments — Customer & Supplier kept explicitly separate (never combining receivables + payables rupees)
            AlertNavigationRow(
              title = "Overdue Payments · Customers",
              valueText = "${state.alerts.overdueCustomerInvoiceCount} invoice(s)",
              subtitle = if (state.alerts.overdueCustomerAmountPaise > 0L) {
                "Past due: ${SubledgerCalculationEngine.formatPaise(state.alerts.overdueCustomerAmountPaise)}"
              } else {
                "No overdue customer invoices"
              },
              highlightColor = if (state.alerts.overdueCustomerInvoiceCount > 0) FigmaRed else FigmaTeal,
              onClick = onOpenOverdueCustomersAlert,
              testTagValue = "alert_overdue_customer"
            )
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)

            AlertNavigationRow(
              title = "Overdue Payments · Suppliers",
              valueText = "${state.alerts.overdueSupplierBillCount} bill(s)",
              subtitle = if (state.alerts.overdueSupplierAmountPaise > 0L) {
                "Past due: ${SubledgerCalculationEngine.formatPaise(state.alerts.overdueSupplierAmountPaise)}"
              } else {
                "No overdue supplier bills"
              },
              highlightColor = if (state.alerts.overdueSupplierBillCount > 0) FigmaRed else FigmaTeal,
              onClick = onOpenOverdueSuppliersAlert,
              testTagValue = "alert_overdue_supplier"
            )
          }
        }

        // Collapsible Recent Activity Card (5 most recent genuine persisted business transactions)
        Card(
          shape = RoundedCornerShape(12.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
            .testTag("dashboard_recent_activity_card")
        ) {
          Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable { recentActivityExpanded = !recentActivityExpanded }
                .testTag("dashboard_recent_activity_toggle"),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Recent Activity (${state.recentActivity.size})",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = FigmaInk
                )
                Text(
                  text = if (recentActivityExpanded) "Latest 5 genuine transactions" else "Tap to view latest 5 transactions",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaMuted
                )
              }
              Icon(
                imageVector = if (recentActivityExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (recentActivityExpanded) "Collapse Recent Activity" else "Expand Recent Activity",
                tint = FigmaNavy
              )
            }

            if (recentActivityExpanded) {
              HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)
              Spacer(modifier = Modifier.height(6.dp))
              if (state.recentActivity.isEmpty()) {
                Text(
                  text = "No recent transactions yet.",
                  style = MaterialTheme.typography.bodySmall,
                  color = FigmaMuted,
                  modifier = Modifier
                    .padding(vertical = 8.dp)
                    .testTag("dashboard_recent_activity_empty")
                )
              } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                  state.recentActivity.forEach { item ->
                    RecentActivityRow(item = item)
                  }
                }
                Spacer(modifier = Modifier.height(6.dp))
              }
            }
          }
        }

        // Preserved Master Directory & Existing Quick Entry Actions
        Text(
          text = "Master Directory",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = FigmaInk
        )

        StatCard(
          title = "Catalog Products",
          value = "${state.productCount} Products",
          subtitle = "Sellable stock value: ${SubledgerCalculationEngine.formatPaise(state.sellableStockValuePaise)}",
          icon = Icons.Default.Inventory2,
          accentColor = FigmaTeal,
          onClick = { onNavigate(Screen.PRODUCTS) },
          modifier = Modifier.testTag("products_stat_card")
        )

        StatCard(
          title = "Registered Retail Shops",
          value = "${state.customerCount} Customers",
          subtitle = "Shop-specific pricing and credit limits",
          icon = Icons.Default.Store,
          accentColor = FigmaTeal,
          onClick = { onNavigate(Screen.CUSTOMERS) },
          modifier = Modifier.testTag("customers_stat_card")
        )

        StatCard(
          title = "Factory Suppliers",
          value = "${state.supplierCount} Suppliers",
          subtitle = "Purchase price mapping & credit terms",
          icon = Icons.Default.Business,
          accentColor = FigmaNavy,
          onClick = { onNavigate(Screen.SUPPLIERS) },
          modifier = Modifier.testTag("suppliers_stat_card")
        )
      }
    }
  }
  }
}

@Composable
private fun DashboardQuickActionsCard(
  onQuickAction: (QuickActionType) -> Unit
) {
  var moreActionsExpanded by rememberSaveable { mutableStateOf(false) }

  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("dashboard_quick_actions_card")
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = "Quick Actions",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = FigmaInk
        )
        Text(
          text = "Direct Entry",
          style = MaterialTheme.typography.labelSmall,
          color = FigmaMuted
        )
      }

      // 4 Primary Quick Actions (2x2 clean grid, >= 48dp touch targets)
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        QuickActionTile(
          label = QuickActionType.NEW_SALE.label,
          icon = Icons.AutoMirrored.Filled.ReceiptLong,
          containerColor = FigmaTeal,
          contentColor = FigmaWhite,
          borderColor = FigmaTeal,
          testTagValue = QuickActionType.NEW_SALE.testTag,
          onClick = { onQuickAction(QuickActionType.NEW_SALE) },
          modifier = Modifier.weight(1f)
        )
        QuickActionTile(
          label = QuickActionType.NEW_PURCHASE.label,
          icon = Icons.Default.ShoppingCart,
          containerColor = FigmaNavy,
          contentColor = FigmaWhite,
          borderColor = FigmaNavy,
          testTagValue = QuickActionType.NEW_PURCHASE.testTag,
          onClick = { onQuickAction(QuickActionType.NEW_PURCHASE) },
          modifier = Modifier.weight(1f)
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        QuickActionTile(
          label = QuickActionType.RECEIVE_PAYMENT.label,
          icon = Icons.Default.Payments,
          containerColor = FigmaSoftTeal,
          contentColor = FigmaTeal,
          borderColor = FigmaTeal.copy(alpha = 0.35f),
          testTagValue = QuickActionType.RECEIVE_PAYMENT.testTag,
          onClick = { onQuickAction(QuickActionType.RECEIVE_PAYMENT) },
          modifier = Modifier.weight(1f)
        )
        QuickActionTile(
          label = QuickActionType.PAY_SUPPLIER.label,
          icon = Icons.Default.AccountBalanceWallet,
          containerColor = FigmaWhite,
          contentColor = FigmaNavy,
          borderColor = FigmaLine,
          testTagValue = QuickActionType.PAY_SUPPLIER.testTag,
          onClick = { onQuickAction(QuickActionType.PAY_SUPPLIER) },
          modifier = Modifier.weight(1f)
        )
      }

      HorizontalDivider(color = FigmaLine, thickness = 0.5.dp)

      // Collapsible "More Quick Actions" (collapsed by default)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 48.dp)
          .clickable { moreActionsExpanded = !moreActionsExpanded }
          .padding(horizontal = 4.dp, vertical = 4.dp)
          .testTag("more_quick_actions_toggle"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "More Quick Actions",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = FigmaInk
          )
          Text(
            text = if (moreActionsExpanded) "Tap to hide" else "Product, Expense, Shop, Supplier",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
        Icon(
          imageVector = if (moreActionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
          contentDescription = if (moreActionsExpanded) "Collapse More Quick Actions" else "Expand More Quick Actions",
          tint = FigmaNavy
        )
      }

      if (moreActionsExpanded) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("more_quick_actions_grid"),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            QuickActionTile(
              label = QuickActionType.ADD_PRODUCT.label,
              icon = Icons.Default.Inventory2,
              containerColor = FigmaBackground,
              contentColor = FigmaInk,
              borderColor = FigmaLine,
              iconTint = FigmaTeal,
              testTagValue = QuickActionType.ADD_PRODUCT.testTag,
              onClick = { onQuickAction(QuickActionType.ADD_PRODUCT) },
              modifier = Modifier.weight(1f)
            )
            QuickActionTile(
              label = QuickActionType.ADD_EXPENSE.label,
              icon = Icons.Default.Receipt,
              containerColor = FigmaBackground,
              contentColor = FigmaInk,
              borderColor = FigmaLine,
              iconTint = FigmaTeal,
              testTagValue = QuickActionType.ADD_EXPENSE.testTag,
              onClick = { onQuickAction(QuickActionType.ADD_EXPENSE) },
              modifier = Modifier.weight(1f)
            )
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            QuickActionTile(
              label = QuickActionType.ADD_SHOP.label,
              icon = Icons.Default.Store,
              containerColor = FigmaBackground,
              contentColor = FigmaInk,
              borderColor = FigmaLine,
              iconTint = FigmaNavy,
              testTagValue = QuickActionType.ADD_SHOP.testTag,
              onClick = { onQuickAction(QuickActionType.ADD_SHOP) },
              modifier = Modifier.weight(1f)
            )
            QuickActionTile(
              label = QuickActionType.ADD_SUPPLIER.label,
              icon = Icons.Default.Business,
              containerColor = FigmaBackground,
              contentColor = FigmaInk,
              borderColor = FigmaLine,
              iconTint = FigmaNavy,
              testTagValue = QuickActionType.ADD_SUPPLIER.testTag,
              onClick = { onQuickAction(QuickActionType.ADD_SUPPLIER) },
              modifier = Modifier.weight(1f)
            )
          }
        }
      }
    }
  }
}

@Composable
private fun QuickActionTile(
  label: String,
  icon: ImageVector,
  containerColor: Color,
  contentColor: Color,
  borderColor: Color,
  testTagValue: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  iconTint: Color = contentColor
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(10.dp),
    color = containerColor,
    modifier = modifier
      .defaultMinSize(minHeight = 48.dp)
      .border(1.dp, borderColor, RoundedCornerShape(10.dp))
      .testTag(testTagValue)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 10.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = iconTint,
        modifier = Modifier.size(18.dp)
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = contentColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
private fun DashboardLoadingCard() {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("dashboard_loading_state")
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      CircularProgressIndicator(color = FigmaTeal, strokeWidth = 2.5.dp)
      Text(
        text = "Loading business overview...",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = FigmaInk
      )
      Text(
        text = "Calculating verified totals from local database",
        style = MaterialTheme.typography.bodySmall,
        color = FigmaMuted
      )
    }
  }
}

@Composable
private fun DashboardErrorCard(
  message: String,
  onRetry: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaRed.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
      .testTag("dashboard_error_state")
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Icon(Icons.Default.ErrorOutline, contentDescription = "Error", tint = FigmaRed)
        Text(
          text = "Could not load overview",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = FigmaRed
        )
      }
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = FigmaInk
      )
      Button(
        onClick = onRetry,
        colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("dashboard_retry_btn")
      ) {
        Text("Retry", fontWeight = FontWeight.SemiBold)
      }
    }
  }
}

@Composable
private fun DashboardMetricTile(
  label: String,
  amountPaise: Long,
  subtitle: String,
  testTagValue: String,
  modifier: Modifier = Modifier,
  accentPositive: Color = FigmaInk
) {
  val valueColor = when {
    amountPaise < 0L -> FigmaRed
    amountPaise > 0L -> accentPositive
    else -> FigmaInk
  }

  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = modifier
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag(testTagValue)
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = FigmaMuted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
      Text(
        text = SubledgerCalculationEngine.formatPaise(amountPaise),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = valueColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.labelSmall,
        color = FigmaMuted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
private fun BalanceItemCell(
  label: String,
  amountPaise: Long,
  archivedNote: String?,
  valueColor: Color,
  onClick: () -> Unit,
  testTagValue: String,
  modifier: Modifier = Modifier
) {
  Column(
    modifier = modifier
      .defaultMinSize(minHeight = 48.dp)
      .clickable(onClick = onClick)
      .padding(vertical = 4.dp)
      .testTag(testTagValue),
    verticalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = FigmaMuted,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis
    )
    Text(
      text = SubledgerCalculationEngine.formatPaise(amountPaise),
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.Bold,
      color = valueColor,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis
    )
    if (!archivedNote.isNullOrBlank()) {
      Text(
        text = archivedNote,
        style = MaterialTheme.typography.labelSmall,
        color = FigmaMuted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
private fun AlertNavigationRow(
  title: String,
  valueText: String,
  subtitle: String,
  highlightColor: Color,
  onClick: () -> Unit,
  testTagValue: String
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 52.dp)
      .clickable(onClick = onClick)
      .padding(vertical = 8.dp)
      .testTag(testTagValue),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = FigmaInk,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.labelSmall,
        color = FigmaMuted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = highlightColor.copy(alpha = 0.12f)
    ) {
      Text(
        text = valueText,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = highlightColor,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
      )
    }
  }
}

@Composable
private fun RecentActivityRow(item: DashboardActivityItem) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .background(FigmaBackground, RoundedCornerShape(8.dp))
      .padding(horizontal = 10.dp, vertical = 8.dp)
      .testTag("recent_activity_item_${item.stableId}"),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
      Text(
        text = item.title,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Bold,
        color = FigmaInk,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
      Text(
        text = "${SubledgerCalculationEngine.formatDate(item.timestampMillis)} · ${item.subtitle}",
        style = MaterialTheme.typography.labelSmall,
        color = FigmaMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
    val rightText = when {
      item.amountPaise != null -> SubledgerCalculationEngine.formatPaise(item.amountPaise)
      !item.quantityLabel.isNullOrBlank() -> item.quantityLabel
      else -> ""
    }
    val rightColor = when {
      item.amountPaise != null && item.amountPaise < 0L -> FigmaRed
      item.isPositiveImpact == true -> FigmaTeal
      item.isPositiveImpact == false -> FigmaRed
      else -> FigmaInk
    }
    Text(
      text = rightText,
      style = MaterialTheme.typography.bodySmall,
      fontWeight = FontWeight.Bold,
      color = rightColor,
      maxLines = 1
    )
  }
}

private fun formatSignedPaise(paise: Long): String {
  return if (paise > 0L) "+${SubledgerCalculationEngine.formatPaise(paise)}"
  else SubledgerCalculationEngine.formatPaise(paise)
}
