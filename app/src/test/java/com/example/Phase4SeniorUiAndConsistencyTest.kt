package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.CustomerEntity
import com.example.data.local.entity.PurchaseInvoiceEntity
import com.example.data.local.entity.SalesInvoiceEntity
import com.example.data.local.entity.SupplierEntity
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.RefundRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.sync.CloudSyncSafetyGate
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PaymentStatus
import com.example.service.BackupRestoreService
import com.example.session.SignOutFlowState
import com.example.session.SignOutUiPrompt
import com.example.ui.components.ErrorStateView
import com.example.ui.components.FullScreenFormModal
import com.example.ui.components.IceTrackAdaptiveDialog
import com.example.ui.components.LoadingStateView
import com.example.ui.navigation.Screen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.DashboardContent
import com.example.ui.screens.MoreScreen
import com.example.ui.screens.SignOutBlockingDialog
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.DashboardAlertsSummary
import com.example.ui.viewmodel.DashboardDateFilter
import com.example.ui.viewmodel.DashboardLoadState
import com.example.ui.viewmodel.DashboardUiState
import com.example.ui.viewmodel.DashboardViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-420dpi")
class Phase4SeniorUiAndConsistencyTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private suspend fun <T> awaitState(
    flow: StateFlow<T>,
    timeoutMs: Long = 5000L,
    predicate: (T) -> Boolean
  ): T {
    val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val job = collectorScope.launch { flow.collect {} }
    try {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (System.currentTimeMillis() < deadline) {
        ShadowLooper.idleMainLooper()
        val current = flow.value
        if (predicate(current)) return current
        delay(15L)
      }
      ShadowLooper.idleMainLooper()
      return flow.value
    } finally {
      job.cancel()
      collectorScope.cancel()
    }
  }

  // =========================================================================
  // 1. MANDATORY CROSS-SCREEN OVERDUE CONSISTENCY RULE (SPEC SECTION 15)
  // =========================================================================

  @Test
  fun overdueRule_yesterdayUnpaidIsOverdue_todayAndTomorrowAreNotOverdue() {
    val now = System.currentTimeMillis()
    val startOfToday = PaymentAllocationEngine.startOfLocalDayMillis(now)
    val dayMs = 86_400_000L

    val yesterdayNoon = startOfToday - (dayMs / 2L)
    val earlierToday = startOfToday + 1_000L
    val laterToday = startOfToday + (12L * 3_600_000L)
    val tomorrowMorning = startOfToday + dayMs + 3_600_000L

    assertTrue(
      "Invoice due yesterday must be overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(yesterdayNoon, now)
    )
    assertFalse(
      "Invoice due earlier today must NOT be overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(earlierToday, now)
    )
    assertFalse(
      "Invoice due later today must NOT be overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(laterToday, now)
    )
    assertFalse(
      "Invoice due tomorrow must NOT be overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(tomorrowMorning, now)
    )
  }

  @Test
  fun overdueRule_localMidnightBoundary_oneMillisecondBeforeMidnightVsExactMidnight() {
    val now = System.currentTimeMillis()
    val localMidnight = PaymentAllocationEngine.startOfLocalDayMillis(now)

    assertTrue(
      "1ms before local midnight belongs to yesterday and must be overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(localMidnight - 1L, now)
    )
    assertFalse(
      "Exact local midnight (00:00:00.000) belongs to today and must NOT be overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(localMidnight, now)
    )
    assertFalse(
      "Zero/unset due date must never be flagged as overdue",
      PaymentAllocationEngine.isInvoiceOverdueAsOf(0L, now)
    )
  }

  @Test
  fun overdueRule_customerSupplierDashboardAndSubledgerParity_andPaidInvoiceExclusion() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()

    try {
      val now = System.currentTimeMillis()
      val startOfToday = PaymentAllocationEngine.startOfLocalDayMillis(now)
      val yesterday = startOfToday - 3_600_000L
      val todayDue = startOfToday + 1_000L
      val tomorrowDue = startOfToday + 86_400_000L + 3_600_000L

      val cOverdueId = db.customerDao().insert(CustomerEntity(shopName = "Yesterday Due Shop", ownerName = "A", phoneNumber = "9876543210", address = "Kochi"))
      val cTodayId = db.customerDao().insert(CustomerEntity(shopName = "Today Due Shop", ownerName = "B", phoneNumber = "9876543211", address = "Kochi"))
      val cPaidId = db.customerDao().insert(CustomerEntity(shopName = "Paid Historical Shop", ownerName = "C", phoneNumber = "9876543212", address = "Kochi"))

      val sOverdueId = db.supplierDao().insert(SupplierEntity(name = "Yesterday Due Factory", contactPerson = "Mgr A", phoneNumber = "9876543213", address = "Ernakulam"))
      val sTodayId = db.supplierDao().insert(SupplierEntity(name = "Today Due Factory", contactPerson = "Mgr B", phoneNumber = "9876543214", address = "Ernakulam"))
      val sPaidId = db.supplierDao().insert(SupplierEntity(name = "Paid Historical Factory", contactPerson = "Mgr C", phoneNumber = "9876543215", address = "Ernakulam"))

      // Customer invoices: yesterday unpaid (OVERDUE), today unpaid (NOT overdue), tomorrow unpaid (NOT overdue), yesterday PAID (NOT overdue)
      db.salesInvoiceDao().insert(
        SalesInvoiceEntity(
          invoiceNumber = "INV-OV-1",
          customerId = cOverdueId,
          invoiceDate = yesterday - 86_400_000L,
          dueDate = yesterday,
          totalAmountPaise = 200_000L,
          paidAmountPaise = 50_000L,
          paymentStatus = PaymentStatus.PARTIALLY_PAID
        )
      )
      db.salesInvoiceDao().insert(
        SalesInvoiceEntity(
          invoiceNumber = "INV-TD-1",
          customerId = cTodayId,
          invoiceDate = yesterday,
          dueDate = todayDue,
          totalAmountPaise = 150_000L,
          paidAmountPaise = 0L,
          paymentStatus = PaymentStatus.UNPAID
        )
      )
      db.salesInvoiceDao().insert(
        SalesInvoiceEntity(
          invoiceNumber = "INV-TM-1",
          customerId = cTodayId,
          invoiceDate = now,
          dueDate = tomorrowDue,
          totalAmountPaise = 100_000L,
          paidAmountPaise = 0L,
          paymentStatus = PaymentStatus.UNPAID
        )
      )
      db.salesInvoiceDao().insert(
        SalesInvoiceEntity(
          invoiceNumber = "INV-PD-1",
          customerId = cPaidId,
          invoiceDate = yesterday - 86_400_000L,
          dueDate = yesterday,
          totalAmountPaise = 300_000L,
          paidAmountPaise = 300_000L,
          paymentStatus = PaymentStatus.PAID
        )
      )

      // Supplier invoices: exact mirror for customer/supplier parity
      db.purchaseInvoiceDao().insert(
        PurchaseInvoiceEntity(
          invoiceNumber = "PUR-OV-1",
          supplierId = sOverdueId,
          invoiceDate = yesterday - 86_400_000L,
          dueDate = yesterday,
          totalAmountPaise = 400_000L,
          paidAmountPaise = 100_000L,
          paymentStatus = PaymentStatus.PARTIALLY_PAID
        )
      )
      db.purchaseInvoiceDao().insert(
        PurchaseInvoiceEntity(
          invoiceNumber = "PUR-TD-1",
          supplierId = sTodayId,
          invoiceDate = yesterday,
          dueDate = todayDue,
          totalAmountPaise = 250_000L,
          paidAmountPaise = 0L,
          paymentStatus = PaymentStatus.UNPAID
        )
      )
      db.purchaseInvoiceDao().insert(
        PurchaseInvoiceEntity(
          invoiceNumber = "PUR-PD-1",
          supplierId = sPaidId,
          invoiceDate = yesterday - 86_400_000L,
          dueDate = yesterday,
          totalAmountPaise = 500_000L,
          paidAmountPaise = 500_000L,
          paymentStatus = PaymentStatus.PAID
        )
      )

      val dashboardVm = DashboardViewModel(
        productRepository = ProductRepository(db),
        supplierRepository = SupplierRepository(db),
        customerRepository = CustomerRepository(db),
        subledgerRepository = SubledgerRepository(db),
        salesRepository = SalesRepository(db),
        purchaseRepository = PurchaseRepository(db),
        inventoryRepository = InventoryRepository(db),
        expenseRepository = ExpenseRepository(db),
        returnRepository = ReturnRepository(db),
        lifecycleRepository = InvoiceLifecycleRepository(db),
        refundRepository = RefundRepository(db),
        settingsRepository = SettingsRepository(db),
        clockMillis = { now }
      )

      val loadedDash = awaitState(dashboardVm.uiState) { it.loadState == DashboardLoadState.LOADED }
      val dashAlerts = loadedDash.alerts

      // Dashboard must count ONLY 1 overdue customer invoice (₹1,500) and 1 overdue supplier bill (₹3,000)
      assertEquals("Only yesterday unpaid customer invoice is overdue", 1, dashAlerts.overdueCustomerInvoiceCount)
      assertEquals(150_000L, dashAlerts.overdueCustomerAmountPaise)
      assertEquals("Only yesterday unpaid supplier bill is overdue", 1, dashAlerts.overdueSupplierBillCount)
      assertEquals(300_000L, dashAlerts.overdueSupplierAmountPaise)

      // SubledgerScreen's exact overdue rule on loaded sales/purchase invoices must match Dashboard 100%
      val salesInvoices = db.salesInvoiceDao().getAllSync()
      val purchaseInvoices = db.purchaseInvoiceDao().getAllSync()

      val subledgerOverdueSales = salesInvoices.filter { inv ->
        val rem = (inv.totalAmountPaise - inv.paidAmountPaise).coerceAtLeast(0L)
        inv.invoiceStatus != InvoiceStatus.CANCELLED && rem > 0L && PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, now)
      }
      val subledgerOverduePurchases = purchaseInvoices.filter { inv ->
        val rem = (inv.totalAmountPaise - inv.paidAmountPaise).coerceAtLeast(0L)
        inv.invoiceStatus != InvoiceStatus.CANCELLED && rem > 0L && PaymentAllocationEngine.isInvoiceOverdueAsOf(inv.dueDate, now)
      }

      assertEquals(dashAlerts.overdueCustomerInvoiceCount, subledgerOverdueSales.size)
      assertEquals(
        dashAlerts.overdueCustomerAmountPaise,
        subledgerOverdueSales.sumOf { (it.totalAmountPaise - it.paidAmountPaise).coerceAtLeast(0L) }
      )
      assertEquals(dashAlerts.overdueSupplierBillCount, subledgerOverduePurchases.size)
      assertEquals(
        dashAlerts.overdueSupplierAmountPaise,
        subledgerOverduePurchases.sumOf { (it.totalAmountPaise - it.paidAmountPaise).coerceAtLeast(0L) }
      )
    } finally {
      db.close()
    }
  }

  // =========================================================================
  // 2. UNSAVED FORM CHANGES PROTECTION (FULLSCREENFORMMODAL)
  // =========================================================================

  @Test
  fun fullScreenFormModal_unsavedChangesGuard_promptsKeepEditingOrDiscard() {
    var dismissCount = 0
    var hasUnsaved by mutableStateOf(true)

    composeTestRule.setContent {
      IceTrackTheme {
        FullScreenFormModal(
          title = "Add Product",
          subtitle = "Pack size & rates",
          primaryButtonText = "Save Product",
          hasUnsavedChanges = hasUnsaved,
          onDismiss = { dismissCount++ },
          onPrimaryClick = {}
        ) {
          Text("Form fields")
        }
      }
    }

    // Clicking Cancel when dirty opens unsaved-changes confirmation dialog
    composeTestRule.onNodeWithTag("form_modal_cancel_btn").performClick()
    composeTestRule.onNodeWithTag("unsaved_changes_dialog").assertIsDisplayed()
    assertEquals(0, dismissCount)

    // Clicking Keep Editing closes warning dialog and keeps form open
    composeTestRule.onNodeWithTag("keep_editing_btn").performClick()
    assertTrue(composeTestRule.onAllNodesWithTag("unsaved_changes_dialog").fetchSemanticsNodes().isEmpty())
    assertEquals(0, dismissCount)

    // Clicking Close icon -> Discard actually dismisses the form
    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
    composeTestRule.onNodeWithTag("unsaved_changes_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("discard_changes_btn").performClick()
    assertEquals(1, dismissCount)
  }

  @Test
  fun fullScreenFormModal_cleanForm_dismissesImmediatelyWithoutWarning() {
    var dismissCount = 0
    composeTestRule.setContent {
      IceTrackTheme {
        FullScreenFormModal(
          title = "Add Shop",
          primaryButtonText = "Save Shop",
          hasUnsavedChanges = false,
          onDismiss = { dismissCount++ },
          onPrimaryClick = {}
        ) {
          Text("Clean form")
        }
      }
    }

    composeTestRule.onNodeWithTag("form_modal_cancel_btn").performClick()
    assertTrue(composeTestRule.onAllNodesWithTag("unsaved_changes_dialog").fetchSemanticsNodes().isEmpty())
    assertEquals(1, dismissCount)
  }

  // =========================================================================
  // 3. COMPACT 320dp WIDTH & 100%–200% SYSTEM FONT SCALING + >=48dp TARGETS
  // =========================================================================

  @Test
  fun dashboardUi_compact320dpAnd200PercentFontScale_rendersAllKeyTotalsAnd48dpTargets() {
    val loadedState = DashboardUiState(
      loadState = DashboardLoadState.LOADED,
      businessName = "Kairali Wholesale Ice Cream Distributors",
      selectedDateFilter = DashboardDateFilter.THIS_MONTH,
      totalSalesPaise = 12_450_000L,
      totalPurchasesPaise = 7_500_000L,
      moneyReceivedPaise = 9_800_000L,
      paidToSuppliersPaise = 6_400_000L,
      totalExpensesPaise = 125_000L,
      grossProfitPaise = -250_000L,
      totalReceivablesPaise = 3_400_000L,
      totalPayablesPaise = 1_900_000L,
      alerts = DashboardAlertsSummary(
        lowStockCount = 3,
        expiringBatchCount = 2,
        expiredBatchCount = 1,
        expiredPiecesCount = 12,
        overdueCustomerInvoiceCount = 4,
        overdueCustomerAmountPaise = 850_000L,
        overdueSupplierBillCount = 2,
        overdueSupplierAmountPaise = 420_000L
      )
    )

    var fontScale by mutableStateOf(1.0f)

    composeTestRule.setContent {
      val currentDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = currentDensity.density, fontScale = fontScale)
      ) {
        IceTrackTheme {
          Box(modifier = Modifier.width(320.dp)) {
            DashboardContent(
              state = loadedState,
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
      }
    }

    for (scale in listOf(1.0f, 1.3f, 1.5f, 2.0f)) {
      fontScale = scale
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()
      composeTestRule.onNodeWithTag("metric_total_sales").performScrollTo().assertIsDisplayed()
      composeTestRule.onNodeWithTag("metric_gross_profit").performScrollTo().assertIsDisplayed()

      val refreshBounds = composeTestRule.onNodeWithTag("dashboard_refresh_btn").getUnclippedBoundsInRoot()
      assertTrue(
        "Refresh button height must be >= 48dp at fontScale=$scale (was ${refreshBounds.height})",
        refreshBounds.height >= 47.5.dp
      )
    }
  }

  @Test
  fun moreScreen_compact320dpAnd200PercentFontScale_plainEnglishAndNavigation() {
    var navigatedScreen: Screen? = null
    composeTestRule.setContent {
      val currentDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = currentDensity.density, fontScale = 2.0f)
      ) {
        IceTrackTheme {
          Box(modifier = Modifier.width(320.dp)) {
            MoreScreen(onNavigate = { navigatedScreen = it })
          }
        }
      }
    }

    composeTestRule.onNodeWithTag("more_screen").assertIsDisplayed()
    composeTestRule.onNodeWithText("Customer & Supplier Ledger").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Business Settings").performScrollTo().performClick()
    assertEquals(Screen.SETTINGS, navigatedScreen)
  }

  @Test
  fun authScreen_compact320dpAnd200PercentFontScale_readableAnd48dpSignInButton() {
    composeTestRule.setContent {
      val currentDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalDensity provides Density(density = currentDensity.density, fontScale = 2.0f)
      ) {
        IceTrackTheme {
          Box(modifier = Modifier.width(320.dp)) {
            AuthScreen(onAuthenticated = {})
          }
        }
      }
    }

    composeTestRule.onNodeWithTag("auth_screen").assertIsDisplayed()
    val signInBtn = composeTestRule.onNodeWithTag("google_sign_in_button")
    signInBtn.performScrollTo().assertIsDisplayed()
    assertTrue(
      "Google Sign-In button must be >= 48dp tall",
      signInBtn.getUnclippedBoundsInRoot().height >= 47.5.dp
    )
  }

  // =========================================================================
  // 4. SHARED UI COMPONENTS & SAFETY DIALOGS
  // =========================================================================

  @Test
  fun signOutBlockingDialog_pendingWritesBlocked_shows48dpStackedControls() {
    var waitClicked = false
    var discardClicked = false
    var cancelClicked = false

    composeTestRule.setContent {
      IceTrackTheme {
        SignOutBlockingDialog(
          prompt = SignOutUiPrompt(
            uid = "test-uid",
            uidHash = "hash-1234",
            state = SignOutFlowState.PENDING_WRITES_BLOCKED,
            pendingLocalSyncCount = 3,
            statusMessage = ""
          ),
          onWaitRetry = { waitClicked = true },
          onCancelSignOut = { cancelClicked = true },
          onConfirmDiscardAndSignOut = { discardClicked = true }
        )
      }
    }

    val waitBtn = composeTestRule.onNodeWithTag("signout_wait_btn")
    val discardBtn = composeTestRule.onNodeWithTag("signout_discard_btn")
    val cancelBtn = composeTestRule.onNodeWithTag("signout_cancel_btn")

    assertTrue(waitBtn.getUnclippedBoundsInRoot().height >= 47.5.dp)
    assertTrue(discardBtn.getUnclippedBoundsInRoot().height >= 47.5.dp)
    assertTrue(cancelBtn.getUnclippedBoundsInRoot().height >= 47.5.dp)

    waitBtn.performClick()
    discardBtn.performClick()
    cancelBtn.performClick()

    assertTrue(waitClicked)
    assertTrue(discardClicked)
    assertTrue(cancelClicked)
  }

  @Test
  fun sharedStateComponents_loadingErrorAndAdaptiveDialog_workCorrectly() {
    var retryClicked = false
    var confirmed = false

    composeTestRule.setContent {
      IceTrackTheme {
        LoadingStateView(message = "Loading records...")
        ErrorStateView(
          message = "Could not load records.",
          onRetry = { retryClicked = true }
        )
        IceTrackAdaptiveDialog(
          title = "Confirm Action",
          onDismiss = {},
          confirmButtonText = "Proceed",
          onConfirm = { confirmed = true },
          confirmTestTag = "adaptive_confirm_btn"
        ) {
          Text("Action details")
        }
      }
    }

    composeTestRule.onNodeWithTag("adaptive_confirm_btn").performClick()
    assertTrue(confirmed)
    composeTestRule.onNodeWithTag("error_state_retry_btn").performClick()
    assertTrue(retryClicked)
  }

  // =========================================================================
  // 5. PROTECTED INVARIANT CHECKS (CLOUD SYNC PAUSED, ROOM V6 / 28 TABLES)
  // =========================================================================

  @Test
  fun protectedInvariants_cloudSyncRemainsPaused_and28TablesExported() {
    assertTrue(
      "Cloud Sync MUST remain paused in Phase 4",
      CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED
    )
    assertEquals(
      "Room V6 28-table backup scope must remain unchanged",
      28,
      BackupRestoreService.EXPORTED_TABLE_COUNT
    )
  }
}
