package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.engine.AdjustmentEventReportLine
import com.example.domain.engine.AuthoritativePeriodReport
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.CashFlowPeriodSummary
import com.example.domain.engine.LegacyDataLimitations
import com.example.domain.engine.ProductSalesPerformance
import com.example.domain.engine.ProfitLossSummary
import com.example.domain.engine.PurchasePeriodSummary
import com.example.domain.engine.ShopSalesPerformance
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Customer
import com.example.domain.model.PaymentStatus
import com.example.domain.model.ProductBatch
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.SalesInvoice
import com.example.ui.components.EntitySearchSelectorDialog
import com.example.ui.components.SearchPickerOption
import com.example.domain.model.Supplier
import com.example.service.ExportFormat
import com.example.service.ExportResult
import com.example.ui.components.EmptyStateView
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
import com.example.ui.viewmodel.ReportExportType
import com.example.ui.viewmodel.ReportsViewModel

@Composable
fun ReportsAnalyticsScreen(
  viewModel: ReportsViewModel,
  modifier: Modifier = Modifier
) {
  val state by viewModel.uiState.collectAsState()
  val context = LocalContext.current
  val snackbarHostState = remember { SnackbarHostState() }

  val saveDocumentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("*/*")
  ) { uri: Uri? ->
    if (uri != null) {
      viewModel.saveLatestExportToUri(context, uri)
    }
  }

  LaunchedEffect(state.exportMessage) {
    state.exportMessage?.let {
      snackbarHostState.showSnackbar(it)
      viewModel.clearExportMessage()
    }
  }

  Scaffold(
    containerColor = FigmaBackground,
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    modifier = modifier.fillMaxSize()
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(FigmaBackground)
        .padding(padding)
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .testTag("reports_screen"),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      // Header Headline
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Reports & Analytics",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = FigmaInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "Profit & Loss, Sales, Purchases & Statements",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      // Date Range Filters: ALL, TODAY, WEEK, MONTH
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        listOf(
          "ALL" to "All Time",
          "TODAY" to "Today",
          "WEEK" to "7 Days",
          "MONTH" to "30 Days"
        ).forEach { (key, label) ->
          val selected = state.selectedDateRange == key
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (selected) FigmaNavy else FigmaWhite,
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .border(1.dp, if (selected) FigmaNavy else FigmaLine, RoundedCornerShape(10.dp))
              .clickable { viewModel.setDateRange(key) }
              .testTag("date_filter_$key")
          ) {
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
            ) {
              Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) FigmaWhite else FigmaInk,
                maxLines = 1,
                softWrap = false
              )
            }
          }
        }
      }

      // Scrollable Tab navigation
      val tabTitles = listOf("Profit & Loss", "Sales", "Purchases", "Products", "Shops", "Exports")
      ScrollableTabRow(
        selectedTabIndex = state.selectedTab.coerceIn(0, tabTitles.lastIndex),
        containerColor = FigmaWhite,
        contentColor = FigmaTeal,
        edgePadding = 0.dp,
        indicator = { tabPositions ->
          val idx = state.selectedTab.coerceIn(0, tabPositions.lastIndex)
          TabRowDefaults.SecondaryIndicator(
            Modifier.tabIndicatorOffset(tabPositions[idx]),
            color = FigmaTeal
          )
        },
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
      ) {
        tabTitles.forEachIndexed { index, title ->
          Tab(
            selected = state.selectedTab == index,
            onClick = { viewModel.setTab(index) },
            modifier = Modifier.testTag("report_tab_$index"),
            text = {
              Text(
                text = title,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
              )
            }
          )
        }
      }

      if (state.isExporting) {
        LinearProgressIndicator(
          color = FigmaTeal,
          trackColor = FigmaSoftTeal,
          modifier = Modifier.fillMaxWidth()
        )
      }

      // Tab content
      Box(modifier = Modifier.weight(1f)) {
        when (state.selectedTab) {
          0 -> ProfitLossReportTab(
            summary = state.profitLossSummary,
            cashFlowSummary = state.cashFlowSummary,
            adjustmentLines = state.adjustmentEventLines,
            legacyLimitations = state.legacyLimitations
          )
          1 -> SalesOverviewTab(
            salesInvoices = state.salesInvoices,
            customerNames = state.customers.associate {
              it.id to if (it.isActive) it.shopName else "${it.shopName} (Archived)"
            }
          )
          2 -> PurchasesOverviewTab(
            purchaseInvoices = state.purchaseInvoices,
            supplierNames = state.suppliers.associate {
              it.id to if (it.isActive) it.name else "${it.name} (Archived)"
            },
            purchaseSummary = state.purchasePeriodSummary
          )
          3 -> ProductPerformanceTab(products = state.productSales)
          4 -> ShopPerformanceTab(shops = state.shopSales)
          5 -> ExportDocumentsTab(
            dateRangeLabel = BusinessReportEngine.formatDateRangeLabel(state.selectedDateRange),
            profitLossSummary = state.profitLossSummary,
            purchaseSummary = state.purchasePeriodSummary,
            salesInvoices = state.salesInvoices,
            purchaseInvoices = state.purchaseInvoices,
            customers = state.customers,
            suppliers = state.suppliers,
            batches = state.batches,
            sellableStockValuePaise = state.sellableStockValuePaise,
            expiredStockValuePaise = state.expiredStockValuePaise,
            selectedCustomerId = state.selectedCustomerId,
            selectedSupplierId = state.selectedSupplierId,
            onSelectCustomer = viewModel::selectCustomerForStatement,
            onSelectSupplier = viewModel::selectSupplierForStatement,
            onExport = { type, format ->
              viewModel.generateExport(context, type, format)
            }
          )
        }
      }
    }
  }

  // Export Ready Save & Share Dialog
  state.latestExport?.let { artifact ->
    ExportReadyDialog(
      artifact = artifact,
      onShare = { viewModel.shareLatestExport(context) },
      onSaveToDevice = { saveDocumentLauncher.launch(artifact.file.name) },
      onDismiss = { viewModel.dismissLatestExport() }
    )
  }
}

@Composable
fun ExportReadyDialog(
  artifact: ExportResult.Success,
  onShare: () -> Unit,
  onSaveToDevice: () -> Unit,
  onDismiss: () -> Unit
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = FigmaWhite,
    shape = RoundedCornerShape(16.dp),
    modifier = Modifier.testTag("export_ready_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Default.CheckCircle,
        contentDescription = null,
        tint = FigmaTeal,
        modifier = Modifier.size(32.dp)
      )
    },
    title = {
      Text(
        text = "${artifact.format.label} Export Ready",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = FigmaInk
      )
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Text(
          text = artifact.reportTitle,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = FigmaNavy
        )
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaBackground,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "File: ${artifact.file.name}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaInk,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = "Size: ${artifact.file.length()} bytes • Records: ${artifact.recordCount}",
              style = MaterialTheme.typography.labelSmall,
              color = FigmaMuted
            )
          }
        }
        Text(
          text = "Save to your phone Downloads folder or share through WhatsApp, Email, Excel, or a PDF viewer.",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )
        Spacer(modifier = Modifier.height(2.dp))
        Button(
          onClick = onShare,
          colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("export_share_button")
        ) {
          Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text("Share File", fontWeight = FontWeight.SemiBold)
        }
        OutlinedButton(
          onClick = onSaveToDevice,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("export_save_button")
        ) {
          Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp), tint = FigmaNavy)
          Spacer(modifier = Modifier.width(8.dp))
          Text("Save to Device", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
      ) {
        Text("Close", color = FigmaInk, fontWeight = FontWeight.SemiBold)
      }
    }
  )
}

@Composable
fun ProfitLossReportTab(
  summary: ProfitLossSummary,
  cashFlowSummary: CashFlowPeriodSummary = CashFlowPeriodSummary(),
  adjustmentLines: List<AdjustmentEventReportLine> = emptyList(),
  legacyLimitations: LegacyDataLimitations = LegacyDataLimitations()
) {
  val scrollState = rememberScrollState()

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(scrollState),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // Net Profit Hero Card
    Card(
      shape = RoundedCornerShape(12.dp),
      colors = CardDefaults.cardColors(containerColor = FigmaWhite),
      elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
        .testTag("pl_hero_card")
    ) {
      Column(modifier = Modifier.padding(16.dp)) {
        Text(
          text = if (summary.netProfitPaise < 0L) "Net Business Loss" else "Net Business Profit",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = SubledgerCalculationEngine.formatPaise(summary.netProfitPaise),
          style = MaterialTheme.typography.headlineLarge,
          fontWeight = FontWeight.Bold,
          color = if (summary.netProfitPaise >= 0L) FigmaTeal else FigmaRed,
          modifier = Modifier.testTag("pl_net_profit_hero_value")
        )
        Text(
          text = "Gross Profit minus Operating & Non-Inventory Expenses",
          style = MaterialTheme.typography.labelSmall,
          color = FigmaMuted
        )
      }
    }

    // Legacy Data Limitations Disclosure (only when present; never fabricates V5 history)
    if (legacyLimitations.hasAnyLimitations) {
      Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = FigmaWhite),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaAmber, RoundedCornerShape(12.dp))
          .testTag("pl_legacy_limitations_card")
      ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
              imageVector = Icons.Default.Info,
              contentDescription = "Legacy Data Notice",
              tint = FigmaAmber,
              modifier = Modifier.size(18.dp)
            )
            Text(
              text = "Legacy Data Limitations",
              fontWeight = FontWeight.Bold,
              fontSize = 13.sp,
              color = FigmaNavy
            )
          }
          legacyLimitations.toDisclosureMessages().forEach { message ->
            Text(
              text = "• $message",
              fontSize = 11.sp,
              color = FigmaInk
            )
          }
        }
      }
    }

    // Authoritative Operational Financial Statement Card
    Card(
      shape = RoundedCornerShape(12.dp),
      colors = CardDefaults.cardColors(containerColor = FigmaWhite),
      elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
        .testTag("pl_statement_card")
    ) {
      Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(text = "Operational Financial Statement", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = FigmaInk)

        if (summary.usesAuthoritativeBaselineModel || summary.adjustmentEventCount > 0 || summary.salesAdjustmentDeltaPaise != 0L) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("pl_baseline_sales_row"),
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text(
              text = "Original Baseline Sales (${summary.baselineInvoiceCount})",
              color = FigmaMuted,
              fontSize = 12.sp
            )
            Text(
              text = SubledgerCalculationEngine.formatPaise(summary.baselineSalesRevenuePaise),
              fontWeight = FontWeight.Medium,
              fontSize = 12.sp,
              color = FigmaInk
            )
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("pl_sales_adjustments_row"),
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text(text = "Effective-Date Sales Adjustments", color = FigmaMuted, fontSize = 12.sp)
            Text(
              text = SubledgerCalculationEngine.formatPaise(summary.salesAdjustmentDeltaPaise),
              fontWeight = FontWeight.SemiBold,
              fontSize = 12.sp,
              color = if (summary.salesAdjustmentDeltaPaise < 0L) FigmaRed else FigmaTeal
            )
          }

          if (summary.salesEditDeltaPaise != 0L || summary.salesCancelDeltaPaise != 0L || summary.salesReturnDeltaPaise != 0L) {
            val parts = buildList {
              if (summary.salesEditDeltaPaise != 0L) add("Edits: ${SubledgerCalculationEngine.formatPaise(summary.salesEditDeltaPaise)}")
              if (summary.salesCancelDeltaPaise != 0L) add("Cancels: ${SubledgerCalculationEngine.formatPaise(summary.salesCancelDeltaPaise)}")
              if (summary.salesReturnDeltaPaise != 0L) add("Returns: ${SubledgerCalculationEngine.formatPaise(summary.salesReturnDeltaPaise)}")
            }
            Text(
              text = parts.joinToString(" · "),
              fontSize = 11.sp,
              color = FigmaMuted
            )
          }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(
            text = if (summary.usesAuthoritativeBaselineModel) "Net Sales Revenue" else "Total Sales Revenue",
            color = FigmaMuted,
            fontSize = 13.sp
          )
          Text(
            text = SubledgerCalculationEngine.formatPaise(summary.totalSalesRevenuePaise),
            fontWeight = FontWeight.Bold,
            color = if (summary.totalSalesRevenuePaise < 0L) FigmaRed else FigmaInk,
            modifier = Modifier.testTag("pl_net_sales_value")
          )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = "Cost of Goods Sold (COGS)", color = FigmaMuted, fontSize = 13.sp)
            val cogsText = if (summary.totalCogsPaise < 0L) {
              "+ ${SubledgerCalculationEngine.formatPaise(-summary.totalCogsPaise)} (Restored)"
            } else {
              "- ${SubledgerCalculationEngine.formatPaise(summary.totalCogsPaise)}"
            }
            Text(
              text = cogsText,
              fontWeight = FontWeight.SemiBold,
              color = if (summary.totalCogsPaise < 0L) FigmaTeal else FigmaRed,
              modifier = Modifier.testTag("pl_net_cogs_value")
            )
          }
          if (summary.cogsAdjustmentDeltaPaise != 0L) {
            Text(
              text = "Baseline: ${SubledgerCalculationEngine.formatPaise(summary.baselineCogsPaise)} · Adj: ${SubledgerCalculationEngine.formatPaise(summary.cogsAdjustmentDeltaPaise)}",
              fontSize = 11.sp,
              color = FigmaMuted
            )
          }
        }

        HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Gross Profit", fontWeight = FontWeight.Bold, color = FigmaInk, fontSize = 13.sp)
          Text(
            text = SubledgerCalculationEngine.formatPaise(summary.grossProfitPaise),
            fontWeight = FontWeight.Bold,
            color = if (summary.grossProfitPaise >= 0L) FigmaTeal else FigmaRed,
            modifier = Modifier.testTag("pl_gross_profit_value")
          )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Business Operating Expenses", color = FigmaMuted, fontSize = 13.sp)
          Text(
            text = "- ${SubledgerCalculationEngine.formatPaise(summary.totalOperatingExpensesPaise)}",
            fontWeight = FontWeight.SemiBold,
            color = if (summary.totalOperatingExpensesPaise > 0L) FigmaRed else FigmaInk
          )
        }

        if (summary.nonInventoryPurchaseChargesPaise != 0L) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("pl_non_inventory_charges_row"),
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text(text = "Non-Inventory Supplier Charges", color = FigmaMuted, fontSize = 13.sp)
            val chargeText = if (summary.nonInventoryPurchaseChargesPaise >= 0L) {
              "- ${SubledgerCalculationEngine.formatPaise(summary.nonInventoryPurchaseChargesPaise)}"
            } else {
              "+ ${SubledgerCalculationEngine.formatPaise(-summary.nonInventoryPurchaseChargesPaise)}"
            }
            Text(
              text = chargeText,
              fontWeight = FontWeight.SemiBold,
              color = if (summary.nonInventoryPurchaseChargesPaise > 0L) FigmaRed else FigmaTeal
            )
          }
        }

        HorizontalDivider(thickness = 1.dp, color = FigmaLine)

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Net Profit / (Loss)", fontWeight = FontWeight.Bold, color = FigmaInk, fontSize = 14.sp)
          Text(
            text = SubledgerCalculationEngine.formatPaise(summary.netProfitPaise),
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = if (summary.netProfitPaise >= 0L) FigmaTeal else FigmaRed,
            modifier = Modifier.testTag("pl_net_profit_statement_value")
          )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Net Pieces Sold: ${summary.totalPiecesSold} Pcs", fontSize = 11.sp, color = FigmaMuted)
          val countText = if (summary.adjustmentEventCount > 0) {
            "Bills: ${summary.invoiceCount} · Adj: ${summary.adjustmentEventCount}"
          } else {
            "Invoices: ${summary.invoiceCount}"
          }
          Text(text = countText, fontSize = 11.sp, color = FigmaMuted)
        }
      }
    }

    // Cash Flow Summary Card (strictly separated from Accrual Revenue & Advance Consumption)
    Card(
      shape = RoundedCornerShape(12.dp),
      colors = CardDefaults.cardColors(containerColor = FigmaWhite),
      elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
        .testTag("pl_cash_flow_card")
    ) {
      Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "Cash Flow & Settlements", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = FigmaInk)
        Text(
          text = "Actual cash receipts & payouts (separate from accrual sales & advance consumption)",
          fontSize = 11.sp,
          color = FigmaMuted
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Customer Cash Collected", color = FigmaMuted, fontSize = 13.sp)
          Text(
            text = SubledgerCalculationEngine.formatPaise(cashFlowSummary.customerCashReceiptsPaise),
            fontWeight = FontWeight.SemiBold,
            color = if (cashFlowSummary.customerCashReceiptsPaise >= 0L) FigmaTeal else FigmaRed,
            modifier = Modifier.testTag("pl_cash_receipts_value")
          )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Supplier Cash Paid", color = FigmaMuted, fontSize = 13.sp)
          Text(
            text = SubledgerCalculationEngine.formatPaise(cashFlowSummary.supplierCashPaymentsPaise),
            fontWeight = FontWeight.SemiBold,
            color = if (cashFlowSummary.supplierCashPaymentsPaise >= 0L) FigmaInk else FigmaTeal,
            modifier = Modifier.testTag("pl_supplier_cash_paid_value")
          )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(text = "Customer Refunds Paid Out", color = FigmaMuted, fontSize = 13.sp)
          Text(
            text = SubledgerCalculationEngine.formatPaise(cashFlowSummary.customerRefundsPaidPaise),
            fontWeight = FontWeight.SemiBold,
            color = if (cashFlowSummary.customerRefundsPaidPaise > 0L) FigmaRed else FigmaMuted,
            modifier = Modifier.testTag("pl_customer_refunds_paid_value")
          )
        }

        if (cashFlowSummary.supplierRefundsCollectedPaise > 0L) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = "Supplier Refunds Collected", color = FigmaMuted, fontSize = 13.sp)
            Text(
              text = SubledgerCalculationEngine.formatPaise(cashFlowSummary.supplierRefundsCollectedPaise),
              fontWeight = FontWeight.SemiBold,
              color = FigmaTeal
            )
          }
        }

        if (cashFlowSummary.pendingCustomerRefundsPaise > 0L) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = "Pending Customer Refund Liability", color = FigmaAmber, fontSize = 12.sp)
            Text(
              text = SubledgerCalculationEngine.formatPaise(cashFlowSummary.pendingCustomerRefundsPaise),
              fontWeight = FontWeight.Bold,
              fontSize = 12.sp,
              color = FigmaAmber,
              modifier = Modifier.testTag("pl_pending_customer_refunds_value")
            )
          }
        }

        if (cashFlowSummary.pendingSupplierRefundsPaise > 0L) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = "Pending Supplier Refund Receivable", color = FigmaAmber, fontSize = 12.sp)
            Text(
              text = SubledgerCalculationEngine.formatPaise(cashFlowSummary.pendingSupplierRefundsPaise),
              fontWeight = FontWeight.Bold,
              fontSize = 12.sp,
              color = FigmaAmber
            )
          }
        }
      }
    }

    // Effective-Date Adjustment Events Card
    if (adjustmentLines.isNotEmpty()) {
      Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = FigmaWhite),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
          .testTag("pl_adjustment_events_card")
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = "Effective-Date Adjustment Log (${adjustmentLines.size})",
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = FigmaInk
          )
          adjustmentLines.takeLast(8).reversed().forEach { ev ->
            val primaryDelta = when {
              ev.revenueDeltaPaise != 0L -> ev.revenueDeltaPaise
              ev.purchaseDeltaPaise != 0L -> ev.purchaseDeltaPaise
              else -> ev.nonInventoryExpenseDeltaPaise
            }
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.Top
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                  text = "${ev.eventType.displayName} · ${ev.operationReference}",
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 12.sp,
                  color = FigmaInk
                )
                Text(
                  text = "Eff: ${SubledgerCalculationEngine.formatDate(ev.effectiveDate)} · Orig: ${SubledgerCalculationEngine.formatDate(ev.originalTransactionDate)} · ${ev.partyName}",
                  fontSize = 11.sp,
                  color = FigmaMuted,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
                if (ev.reason.isNotBlank()) {
                  Text(
                    text = ev.reason,
                    fontSize = 10.sp,
                    color = FigmaMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
              Text(
                text = SubledgerCalculationEngine.formatPaise(primaryDelta),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = if (primaryDelta < 0L) FigmaRed else FigmaTeal
              )
            }
            HorizontalDivider(thickness = 0.5.dp, color = FigmaLine)
          }
        }
      }
    }

    Spacer(modifier = Modifier.height(8.dp))
  }
}

@Composable
fun SalesOverviewTab(
  salesInvoices: List<SalesInvoice>,
  customerNames: Map<Long, String>
) {
  if (salesInvoices.isEmpty()) {
    EmptyStateView(
      icon = Icons.Default.PointOfSale,
      title = "No Sales Data",
      message = "Sales invoices recorded for retail shops will appear in this report."
    )
  } else {
    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      items(salesInvoices, key = { it.id }) { inv ->
        Card(
          shape = RoundedCornerShape(10.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(0.5.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "Bill #${inv.invoiceNumber}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
              Text(
                text = "${customerNames[inv.customerId] ?: "Customer #${inv.customerId}"} · ${SubledgerCalculationEngine.formatDate(inv.invoiceDate)}",
                fontSize = 11.sp,
                color = FigmaMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
            Column(horizontalAlignment = Alignment.End) {
              Text(text = SubledgerCalculationEngine.formatPaise(inv.totalAmountPaise), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
              Text(text = inv.paymentStatus.displayName, fontSize = 10.sp, color = if (inv.balanceDuePaise > 0) FigmaRed else FigmaTeal)
            }
          }
        }
      }
    }
  }
}

@Composable
fun PurchasesOverviewTab(
  purchaseInvoices: List<PurchaseInvoice>,
  supplierNames: Map<Long, String>,
  purchaseSummary: PurchasePeriodSummary = PurchasePeriodSummary()
) {
  val hasChargeOrAdjustmentSummary = purchaseSummary.nonInventoryChargesPaise != 0L ||
    purchaseSummary.capitalizedChargesPaise != 0L ||
    purchaseSummary.purchaseAdjustmentDeltaPaise != 0L

  if (purchaseInvoices.isEmpty() && !hasChargeOrAdjustmentSummary) {
    EmptyStateView(
      icon = Icons.Default.ShoppingCart,
      title = "No Purchase Data",
      message = "Purchase bills recorded from factory suppliers will appear in this report."
    )
  } else {
    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      if (hasChargeOrAdjustmentSummary) {
        item(key = "purchase_summary_header") {
          Card(
            shape = RoundedCornerShape(10.dp),
            colors = CardDefaults.cardColors(containerColor = FigmaWhite),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
              .testTag("purchases_summary_card")
          ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(text = "Net Period Purchases", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
                Text(
                  text = SubledgerCalculationEngine.formatPaise(purchaseSummary.netPurchasesPaise),
                  fontWeight = FontWeight.Bold,
                  fontSize = 13.sp,
                  color = if (purchaseSummary.netPurchasesPaise < 0L) FigmaRed else FigmaNavy
                )
              }
              if (purchaseSummary.purchaseAdjustmentDeltaPaise != 0L) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text(text = "Effective-Date Adjustments", fontSize = 11.sp, color = FigmaMuted)
                  Text(
                    text = SubledgerCalculationEngine.formatPaise(purchaseSummary.purchaseAdjustmentDeltaPaise),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (purchaseSummary.purchaseAdjustmentDeltaPaise < 0L) FigmaRed else FigmaTeal
                  )
                }
              }
              if (purchaseSummary.capitalizedChargesPaise != 0L || purchaseSummary.nonInventoryChargesPaise != 0L) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text(
                    text = "Capitalized: ${SubledgerCalculationEngine.formatPaise(purchaseSummary.capitalizedChargesPaise)}",
                    fontSize = 11.sp,
                    color = FigmaMuted
                  )
                  Text(
                    text = "Non-Inv Expense: ${SubledgerCalculationEngine.formatPaise(purchaseSummary.nonInventoryChargesPaise)}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FigmaRed
                  )
                }
              }
              if (purchaseSummary.zeroValueFreightReclassifiedCount > 0) {
                Text(
                  text = "${purchaseSummary.zeroValueFreightReclassifiedCount} bill(s): charges treated as non-inventory expense due to ₹0 stock value.",
                  fontSize = 10.sp,
                  color = FigmaAmber
                )
              }
            }
          }
        }
      }

      items(purchaseInvoices, key = { it.id }) { bill ->
        Card(
          shape = RoundedCornerShape(10.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(0.5.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "Bill #${bill.invoiceNumber}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
              Text(
                text = "${supplierNames[bill.supplierId] ?: "Supplier #${bill.supplierId}"} · ${SubledgerCalculationEngine.formatDate(bill.invoiceDate)}",
                fontSize = 11.sp,
                color = FigmaMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
            Column(horizontalAlignment = Alignment.End) {
              Text(text = SubledgerCalculationEngine.formatPaise(bill.totalAmountPaise), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
              val statusColor = when (bill.paymentStatus) {
                PaymentStatus.PAID -> FigmaTeal
                PaymentStatus.PARTIALLY_PAID -> FigmaAmber
                PaymentStatus.UNPAID -> FigmaRed
              }
              Text(text = bill.paymentStatus.displayName, fontSize = 10.sp, color = statusColor)
            }
          }
        }
      }
    }
  }
}

@Composable
fun ProductPerformanceTab(products: List<ProductSalesPerformance>) {
  if (products.isEmpty()) {
    EmptyStateView(
      icon = Icons.Default.Inventory2,
      title = "No Product Sales",
      message = "Product sales analysis and margins will populate as sales occur."
    )
  } else {
    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      items(products, key = { it.productId }) { p ->
        Card(
          shape = RoundedCornerShape(10.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(0.5.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(text = p.productName, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk, modifier = Modifier.weight(1f).padding(end = 8.dp))
              Text(text = "${p.totalPiecesSold} Pcs", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaNavy)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(text = "Revenue: ${SubledgerCalculationEngine.formatPaise(p.totalRevenuePaise)}", fontSize = 11.sp, color = FigmaMuted)
              Text(text = "Margin: ${SubledgerCalculationEngine.formatPaise(p.grossProfitPaise)}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = FigmaTeal)
            }
          }
        }
      }
    }
  }
}

@Composable
fun ShopPerformanceTab(shops: List<ShopSalesPerformance>) {
  if (shops.isEmpty()) {
    EmptyStateView(
      icon = Icons.AutoMirrored.Filled.ReceiptLong,
      title = "No Retail Shops",
      message = "Shop billing summaries and outstanding balances will appear here."
    )
  } else {
    LazyColumn(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      items(shops, key = { it.customerId }) { s ->
        Card(
          shape = RoundedCornerShape(10.dp),
          colors = CardDefaults.cardColors(containerColor = FigmaWhite),
          elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(0.5.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(text = s.shopName, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk, modifier = Modifier.weight(1f).padding(end = 8.dp))
              Text(text = "${s.invoiceCount} Bills", fontSize = 11.sp, color = FigmaMuted)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text(text = "Sales: ${SubledgerCalculationEngine.formatPaise(s.totalSalesPaise)}", fontSize = 11.sp, color = FigmaMuted)
              val balLabel = if (s.advanceCreditPaise > 0L) {
                "Adv: ${SubledgerCalculationEngine.formatPaise(s.advanceCreditPaise)}"
              } else {
                "Due: ${SubledgerCalculationEngine.formatPaise(s.outstandingDuesPaise)}"
              }
              Text(
                text = balLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (s.outstandingDuesPaise > 0L) FigmaRed else FigmaTeal
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun ExportDocumentsTab(
  dateRangeLabel: String,
  profitLossSummary: ProfitLossSummary,
  purchaseSummary: PurchasePeriodSummary = PurchasePeriodSummary(),
  salesInvoices: List<SalesInvoice>,
  purchaseInvoices: List<PurchaseInvoice>,
  customers: List<Customer>,
  suppliers: List<Supplier>,
  batches: List<ProductBatch>,
  sellableStockValuePaise: Long = 0L,
  expiredStockValuePaise: Long = 0L,
  selectedCustomerId: Long?,
  selectedSupplierId: Long?,
  onSelectCustomer: (Long?) -> Unit,
  onSelectSupplier: (Long?) -> Unit,
  onExport: (ReportExportType, ExportFormat) -> Unit
) {
  val scrollState = rememberScrollState()

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(scrollState)
      .testTag("export_documents_tab"),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // Active filter banner
    Surface(
      shape = RoundedCornerShape(10.dp),
      color = FigmaSoftTeal,
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Text(
          text = "Export Period: $dateRangeLabel",
          fontWeight = FontWeight.Bold,
          fontSize = 12.sp,
          color = FigmaNavy
        )
        Text(
          text = "PDF · XLSX · CSV",
          fontWeight = FontWeight.SemiBold,
          fontSize = 11.sp,
          color = FigmaTeal
        )
      }
    }

    // 1. Profit & Loss Statement
    val adjSuffix = if (profitLossSummary.adjustmentEventCount > 0) " • ${profitLossSummary.adjustmentEventCount} adj" else ""
    ReportExportCard(
      title = "1. Profit & Loss Statement",
      subtitle = "Net Profit: ${SubledgerCalculationEngine.formatPaise(profitLossSummary.netProfitPaise)} • ${profitLossSummary.invoiceCount} bills$adjSuffix",
      icon = Icons.Default.Assessment,
      testTagPrefix = "export_pl",
      onExport = { format -> onExport(ReportExportType.PROFIT_LOSS, format) }
    )

    // 2. Sales Report
    ReportExportCard(
      title = "2. Sales & Invoicing Report",
      subtitle = "${salesInvoices.size} active invoices • Net: ${SubledgerCalculationEngine.formatPaise(profitLossSummary.totalSalesRevenuePaise)}",
      icon = Icons.Default.PointOfSale,
      testTagPrefix = "export_sales",
      onExport = { format -> onExport(ReportExportType.SALES, format) }
    )

    // 3. Purchase Report
    val netPurchasesDisplay = if (purchaseSummary.netPurchasesPaise != 0L || purchaseSummary.purchaseAdjustmentDeltaPaise != 0L) {
      purchaseSummary.netPurchasesPaise
    } else {
      purchaseInvoices.sumOf { it.totalAmountPaise }
    }
    ReportExportCard(
      title = "3. Purchase & Inward Report",
      subtitle = "${purchaseInvoices.size} active bills • Net: ${SubledgerCalculationEngine.formatPaise(netPurchasesDisplay)}",
      icon = Icons.Default.ShoppingCart,
      testTagPrefix = "export_purchase",
      onExport = { format -> onExport(ReportExportType.PURCHASE, format) }
    )

    // 4. Customer Account Statement (with optional specific Customer selector, preserving archived accounts)
    val selectedCustomerName = customers.find { it.id == selectedCustomerId }?.let {
      if (it.isActive) it.shopName else "${it.shopName} (Archived)"
    } ?: "All Retail Shops (Summary)"
    ReportExportCard(
      title = "4. Customer Account Statements",
      subtitle = "Opening balance, bills, payments, refunds, adjustments & closing balance",
      icon = Icons.Default.Store,
      testTagPrefix = "export_customer_stmt",
      selectorContent = {
        PartySelectorDropdown(
          selectedLabel = selectedCustomerName,
          allOptionLabel = "All Retail Shops (Summary)",
          items = customers.map {
            it.id to (if (it.isActive) it.shopName else "${it.shopName} (Archived)")
          },
          onSelect = onSelectCustomer,
          testTag = "customer_statement_selector"
        )
      },
      onExport = { format -> onExport(ReportExportType.CUSTOMER_STATEMENT, format) }
    )

    // 5. Supplier Account Statement (with optional specific Supplier selector, preserving archived accounts)
    val selectedSupplierName = suppliers.find { it.id == selectedSupplierId }?.let {
      if (it.isActive) it.name else "${it.name} (Archived)"
    } ?: "All Suppliers (Summary)"
    ReportExportCard(
      title = "5. Supplier Account Statements",
      subtitle = "Opening balance, inward bills, payments, refunds & closing payable",
      icon = Icons.Default.Business,
      testTagPrefix = "export_supplier_stmt",
      selectorContent = {
        PartySelectorDropdown(
          selectedLabel = selectedSupplierName,
          allOptionLabel = "All Suppliers (Summary)",
          items = suppliers.map {
            it.id to (if (it.isActive) it.name else "${it.name} (Archived)")
          },
          onSelect = onSelectSupplier,
          testTag = "supplier_statement_selector"
        )
      },
      onExport = { format -> onExport(ReportExportType.SUPPLIER_STATEMENT, format) }
    )

    // 6. Inventory Valuation & FEFO Batches
    val expiredSuffix = if (expiredStockValuePaise > 0L) {
      " • Expired: ${SubledgerCalculationEngine.formatPaise(expiredStockValuePaise)}"
    } else ""
    ReportExportCard(
      title = "6. Inventory Valuation & FEFO",
      subtitle = "${batches.size} active batches • Sellable: ${SubledgerCalculationEngine.formatPaise(sellableStockValuePaise)}$expiredSuffix",
      icon = Icons.Default.Inventory2,
      testTagPrefix = "export_inventory",
      onExport = { format -> onExport(ReportExportType.INVENTORY_FEFO, format) }
    )

    Spacer(modifier = Modifier.height(12.dp))
  }
}

@Composable
private fun ReportExportCard(
  title: String,
  subtitle: String,
  icon: ImageVector,
  testTagPrefix: String,
  selectorContent: (@Composable () -> Unit)? = null,
  onExport: (ExportFormat) -> Unit
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaSoftTeal,
          modifier = Modifier.size(38.dp)
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = FigmaTeal, modifier = Modifier.size(20.dp))
          }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = title,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = FigmaInk
          )
          Text(
            text = subtitle,
            fontSize = 11.sp,
            color = FigmaMuted
          )
        }
      }

      if (selectorContent != null) {
        selectorContent()
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        ExportFormatButton(
          label = "PDF",
          icon = Icons.Default.PictureAsPdf,
          containerColor = FigmaNavy,
          contentColor = FigmaWhite,
          modifier = Modifier
            .weight(1f)
            .testTag("${testTagPrefix}_pdf"),
          onClick = { onExport(ExportFormat.PDF) }
        )
        ExportFormatButton(
          label = "XLSX",
          icon = Icons.Default.TableChart,
          containerColor = FigmaTeal,
          contentColor = FigmaWhite,
          modifier = Modifier
            .weight(1f)
            .testTag("${testTagPrefix}_xlsx"),
          onClick = { onExport(ExportFormat.XLSX) }
        )
        ExportFormatButton(
          label = "CSV",
          icon = Icons.Default.Description,
          containerColor = FigmaSoftTeal,
          contentColor = FigmaNavy,
          modifier = Modifier
            .weight(1f)
            .testTag("${testTagPrefix}_csv"),
          onClick = { onExport(ExportFormat.CSV) }
        )
      }
    }
  }
}

@Composable
private fun ExportFormatButton(
  label: String,
  icon: ImageVector,
  containerColor: androidx.compose.ui.graphics.Color,
  contentColor: androidx.compose.ui.graphics.Color,
  modifier: Modifier = Modifier,
  onClick: () -> Unit
) {
  Button(
    onClick = onClick,
    colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
    shape = RoundedCornerShape(8.dp),
    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    modifier = modifier.defaultMinSize(minHeight = 48.dp)
  ) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
    Spacer(modifier = Modifier.width(4.dp))
    Text(
      text = label,
      fontSize = 12.sp,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      softWrap = false
    )
  }
}

@Composable
private fun PartySelectorDropdown(
  selectedLabel: String,
  allOptionLabel: String,
  items: List<Pair<Long, String>>,
  onSelect: (Long?) -> Unit,
  testTag: String
) {
  var showPicker by remember { mutableStateOf(false) }

  Surface(
    shape = RoundedCornerShape(8.dp),
    color = FigmaBackground,
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
      .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
      .clickable { showPicker = true }
      .testTag(testTag)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Row(
        modifier = Modifier.weight(1f),
        verticalAlignment = Alignment.CenterVertically
      ) {
        Icon(Icons.Default.AccountBalance, contentDescription = null, tint = FigmaTeal, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = selectedLabel,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          color = FigmaInk,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
      Icon(Icons.Default.ArrowDropDown, contentDescription = "Select Account", tint = FigmaMuted)
    }
  }

  if (showPicker) {
    val allOpt = SearchPickerOption<Long?>(
      item = null,
      id = -1L,
      title = allOptionLabel,
      subtitle = "Combined statement across all accounts"
    )
    val selectedId = items.find { it.second == selectedLabel }?.first ?: -1L
    EntitySearchSelectorDialog(
      title = "Select Account Statement",
      options = listOf(allOpt) + items.map { (id, name) ->
        SearchPickerOption<Long?>(
          item = id,
          id = id,
          title = name
        )
      },
      selectedId = selectedId,
      searchTag = "${testTag}_search",
      itemTagPrefix = "${testTag}_option",
      onDismiss = { showPicker = false },
      onSelect = { id ->
        onSelect(id)
        showPicker = false
      }
    )
  }
}
