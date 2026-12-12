package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.domain.engine.LegacyDataLimitations
import com.example.ui.navigation.Screen
import com.example.ui.screens.DashboardContent
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.DashboardActivityItem
import com.example.ui.viewmodel.DashboardActivityKind
import com.example.ui.viewmodel.DashboardAlertsSummary
import com.example.ui.viewmodel.DashboardDateFilter
import com.example.ui.viewmodel.DashboardLoadState
import com.example.ui.viewmodel.DashboardUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-420dpi")
class Phase3DashboardUiTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun dashboardUi_loadingState_neverDisplaysTemporaryZeroMetrics() {
    composeTestRule.setContent {
      IceTrackTheme {
        DashboardContent(
          state = DashboardUiState(loadState = DashboardLoadState.LOADING),
          onSelectDateFilter = {},
          onRefresh = {},
          onNavigate = {},
          onQuickAddProduct = {},
          onQuickAddCustomer = {},
          onQuickAddSupplier = {},
          onOpenLowStockAlert = {},
          onOpenExpiringSoonAlert = {},
          onOpenExpiredStockAlert = {},
          onOpenOverdueCustomersAlert = {},
          onOpenOverdueSuppliersAlert = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("dashboard_loading_state").assertIsDisplayed()
    assertTrue(composeTestRule.onAllNodesWithTag("metric_total_sales").fetchSemanticsNodes().isEmpty())
    assertTrue(composeTestRule.onAllNodesWithTag("dashboard_alerts_card").fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun dashboardUi_errorState_displaysRetryAndInvokesRefresh() {
    var retried = false
    composeTestRule.setContent {
      IceTrackTheme {
        DashboardContent(
          state = DashboardUiState(
            loadState = DashboardLoadState.ERROR,
            errorMessage = "Unable to load business overview right now."
          ),
          onSelectDateFilter = {},
          onRefresh = { retried = true },
          onNavigate = {},
          onQuickAddProduct = {},
          onQuickAddCustomer = {},
          onQuickAddSupplier = {},
          onOpenLowStockAlert = {},
          onOpenExpiringSoonAlert = {},
          onOpenExpiredStockAlert = {},
          onOpenOverdueCustomersAlert = {},
          onOpenOverdueSuppliersAlert = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("dashboard_error_state").assertIsDisplayed()
    composeTestRule.onNodeWithTag("dashboard_retry_btn").performClick()
    assertTrue(retried)
  }

  @Test
  fun dashboardUi_emptyState_showsEmptyBannerAndValidZeroMetrics() {
    composeTestRule.setContent {
      IceTrackTheme {
        DashboardContent(
          state = DashboardUiState(loadState = DashboardLoadState.EMPTY),
          onSelectDateFilter = {},
          onRefresh = {},
          onNavigate = {},
          onQuickAddProduct = {},
          onQuickAddCustomer = {},
          onQuickAddSupplier = {},
          onOpenLowStockAlert = {},
          onOpenExpiringSoonAlert = {},
          onOpenExpiredStockAlert = {},
          onOpenOverdueCustomersAlert = {},
          onOpenOverdueSuppliersAlert = {}
        )
      }
    }

    composeTestRule.onNodeWithTag("dashboard_empty_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_total_sales").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_gross_profit").assertIsDisplayed()
  }

  @Test
  fun dashboardUi_loadedState_rendersSixMetricsNegativeValueRefundsAlertsAndCollapsibleActivity() {
    var selectedFilter: DashboardDateFilter? = null
    val clickedAlerts = mutableListOf<String>()
    var navigatedScreen: Screen? = null

    val loadedState = DashboardUiState(
      loadState = DashboardLoadState.LOADED,
      businessName = "Kochi Ice Hub",
      selectedDateFilter = DashboardDateFilter.TODAY,
      totalSalesPaise = -100_000L, // -₹1,000.00 (cross-day sales return)
      totalPurchasesPaise = 97_000L,
      moneyReceivedPaise = 200_000L,
      paidToSuppliersPaise = 80_000L,
      totalExpensesPaise = 17_000L,
      operatingExpensesPaise = 15_000L,
      nonInventoryPurchaseChargesPaise = 2_000L,
      grossProfitPaise = -60_000L,
      recognizedCogsPaise = -40_000L,
      customerRefundsPaidPaise = 50_000L,
      supplierRefundsReceivedPaise = 10_000L,
      pendingCustomerRefundsPaise = 25_000L,
      totalReceivablesPaise = 120_000L,
      archivedReceivablesPaise = 30_000L,
      totalPayablesPaise = 90_000L,
      totalCustomerAdvancesPaise = 50_000L,
      totalSupplierAdvancesPaise = 15_000L,
      alerts = DashboardAlertsSummary(
        lowStockCount = 2,
        expiringBatchCount = 3,
        expiredBatchCount = 1,
        expiredPiecesCount = 15,
        overdueCustomerInvoiceCount = 2,
        overdueCustomerAmountPaise = 45_000L,
        overdueSupplierBillCount = 1,
        overdueSupplierAmountPaise = 40_000L
      ),
      recentActivity = listOf(
        DashboardActivityItem(
          stableId = "SALE:1",
          kind = DashboardActivityKind.SALE,
          title = "Sale #INV-001",
          subtitle = "Sunrise Mart · Paid",
          amountPaise = 50_000L,
          timestampMillis = 1_750_000_000_000L,
          createdAtMillis = 1_750_000_000_000L,
          isPositiveImpact = true
        )
      ),
      legacyLimitations = LegacyDataLimitations(legacyUnclassifiedPurchaseChargesCount = 1)
    )

    composeTestRule.setContent {
      IceTrackTheme {
        DashboardContent(
          state = loadedState,
          onSelectDateFilter = { selectedFilter = it },
          onRefresh = {},
          onNavigate = { navigatedScreen = it },
          onQuickAddProduct = {},
          onQuickAddCustomer = {},
          onQuickAddSupplier = {},
          onOpenLowStockAlert = { clickedAlerts.add("LOW_STOCK") },
          onOpenExpiringSoonAlert = { clickedAlerts.add("EXPIRING_SOON") },
          onOpenExpiredStockAlert = { clickedAlerts.add("EXPIRED") },
          onOpenOverdueCustomersAlert = { clickedAlerts.add("OVERDUE_CUST") },
          onOpenOverdueSuppliersAlert = { clickedAlerts.add("OVERDUE_SUP") }
        )
      }
    }

    // 4 Date Filters
    composeTestRule.onNodeWithTag("dashboard_filter_YESTERDAY").performClick()
    assertEquals(DashboardDateFilter.YESTERDAY, selectedFilter)

    // Legacy Data Limitations Disclosure
    composeTestRule.onNodeWithTag("dashboard_legacy_limitations_banner").performClick()
    assertEquals(Screen.REPORTS, navigatedScreen)

    // 6 Primary Metrics + Negative Value rendering
    composeTestRule.onNodeWithTag("metric_total_sales").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_total_purchases").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_money_received").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_paid_to_suppliers").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_expenses").assertIsDisplayed()
    composeTestRule.onNodeWithTag("metric_gross_profit").assertIsDisplayed()
    composeTestRule.onNodeWithText("- ₹1,000.00").assertIsDisplayed()

    // Separate Refunds + Pending Refund Notice
    composeTestRule.onNodeWithTag("dashboard_refunds_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("dashboard_pending_refunds_notice", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

    // Live Outstanding Balances
    composeTestRule.onNodeWithTag("dashboard_outstanding_card").performScrollTo().assertIsDisplayed()

    // All 4 Alerts (Customer & Supplier Overdue distinct)
    composeTestRule.onNodeWithTag("alert_low_stock").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("alert_expiring_soon").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("alert_expired_stock").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("alert_overdue_customer").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("alert_overdue_supplier").performScrollTo().performClick()
    assertEquals(listOf("LOW_STOCK", "EXPIRING_SOON", "EXPIRED", "OVERDUE_CUST", "OVERDUE_SUP"), clickedAlerts)

    // Collapsible Recent Activity starts collapsed and expands on tap
    composeTestRule.onNodeWithTag("dashboard_recent_activity_toggle").performScrollTo()
    assertTrue(composeTestRule.onAllNodesWithTag("recent_activity_item_SALE:1").fetchSemanticsNodes().isEmpty())
    composeTestRule.onNodeWithTag("dashboard_recent_activity_toggle").performClick()
    composeTestRule.onNodeWithTag("recent_activity_item_SALE:1").performScrollTo().assertIsDisplayed()
  }
}
