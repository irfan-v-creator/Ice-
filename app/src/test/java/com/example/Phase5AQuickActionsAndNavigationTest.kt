package com.example

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.AuditRepository
import com.example.data.repository.CreditDebitNoteRepository
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.PaymentReminderRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.RefundRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.sync.CloudSyncSafetyGate
import com.example.domain.model.Customer
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.Supplier
import com.example.service.BackupRestoreService
import com.example.session.SessionMutationGate
import com.example.ui.navigation.QuickActionPrerequisiteEvaluator
import com.example.ui.navigation.QuickActionPrerequisiteSnapshot
import com.example.ui.navigation.QuickActionType
import com.example.ui.navigation.Screen
import com.example.ui.screens.DashboardContent
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.CustomerViewModel
import com.example.ui.viewmodel.DashboardDateFilter
import com.example.ui.viewmodel.DashboardLoadState
import com.example.ui.viewmodel.DashboardUiState
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.ExpenseViewModel
import com.example.ui.viewmodel.FinanceLifecycleViewModel
import com.example.ui.viewmodel.InventoryViewModel
import com.example.ui.viewmodel.PaymentReminderViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.QuickActionViewModel
import com.example.ui.viewmodel.QuickActionViewModelFactory
import com.example.ui.viewmodel.ReportsViewModel
import com.example.ui.viewmodel.SalesViewModel
import com.example.ui.viewmodel.SettingsViewModel
import com.example.ui.viewmodel.SupplierViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-420dpi")
class Phase5AQuickActionsAndNavigationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private lateinit var gate: SessionMutationGate
  private lateinit var viewModelStore: ViewModelStore

  private lateinit var productRepo: ProductRepository
  private lateinit var supplierRepo: SupplierRepository
  private lateinit var customerRepo: CustomerRepository
  private lateinit var subledgerRepo: SubledgerRepository
  private lateinit var settingsRepo: SettingsRepository
  private lateinit var inventoryRepo: InventoryRepository
  private lateinit var purchaseRepo: PurchaseRepository
  private lateinit var salesRepo: SalesRepository
  private lateinit var expenseRepo: ExpenseRepository
  private lateinit var reminderRepo: PaymentReminderRepository
  private lateinit var returnRepo: ReturnRepository
  private lateinit var noteRepo: CreditDebitNoteRepository
  private lateinit var refundRepo: RefundRepository
  private lateinit var auditRepo: AuditRepository
  private lateinit var lifecycleRepo: InvoiceLifecycleRepository

  private lateinit var dashboardViewModel: DashboardViewModel
  private lateinit var productViewModel: ProductViewModel
  private lateinit var supplierViewModel: SupplierViewModel
  private lateinit var customerViewModel: CustomerViewModel
  private lateinit var settingsViewModel: SettingsViewModel
  private lateinit var inventoryViewModel: InventoryViewModel
  private lateinit var purchaseViewModel: PurchaseViewModel
  private lateinit var salesViewModel: SalesViewModel
  private lateinit var expenseViewModel: ExpenseViewModel
  private lateinit var reportsViewModel: ReportsViewModel
  private lateinit var paymentReminderViewModel: PaymentReminderViewModel
  private lateinit var financeLifecycleViewModel: FinanceLifecycleViewModel

  private val nowMillis = System.currentTimeMillis()
  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    val directExecutor = java.util.concurrent.Executor { runnable -> runnable.run() }
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .setQueryExecutor(directExecutor)
      .setTransactionExecutor(directExecutor)
      .build()
    gate = SessionMutationGate()
    viewModelStore = ViewModelStore()

    productRepo = ProductRepository(db, gate)
    supplierRepo = SupplierRepository(db, gate)
    customerRepo = CustomerRepository(db, gate)
    subledgerRepo = SubledgerRepository(db, gate)
    settingsRepo = SettingsRepository(db, gate)
    inventoryRepo = InventoryRepository(db, gate)
    purchaseRepo = PurchaseRepository(db, gate)
    salesRepo = SalesRepository(db, gate)
    expenseRepo = ExpenseRepository(db, gate)
    reminderRepo = PaymentReminderRepository(db, gate)
    returnRepo = ReturnRepository(db, gate)
    noteRepo = CreditDebitNoteRepository(db, gate)
    refundRepo = RefundRepository(db, gate)
    auditRepo = AuditRepository(db, gate)
    lifecycleRepo = InvoiceLifecycleRepository(db, gate)

    val storeOwner = object : ViewModelStoreOwner {
      override val viewModelStore: ViewModelStore = this@Phase5AQuickActionsAndNavigationTest.viewModelStore
    }

    dashboardViewModel = ViewModelProvider(
      storeOwner,
      DashboardViewModel.Factory(
        productRepo, supplierRepo, customerRepo, subledgerRepo,
        salesRepo, purchaseRepo, inventoryRepo, expenseRepo,
        returnRepo, lifecycleRepo, refundRepo, settingsRepo
      )
    )[DashboardViewModel::class.java]
    productViewModel = ViewModelProvider(storeOwner, ProductViewModel.Factory(productRepo, supplierRepo, inventoryRepo))[ProductViewModel::class.java]
    supplierViewModel = ViewModelProvider(storeOwner, SupplierViewModel.Factory(supplierRepo, subledgerRepo, productRepo))[SupplierViewModel::class.java]
    customerViewModel = ViewModelProvider(storeOwner, CustomerViewModel.Factory(customerRepo, productRepo, subledgerRepo))[CustomerViewModel::class.java]
    settingsViewModel = ViewModelProvider(storeOwner, SettingsViewModel.Factory(settingsRepo, db, gate))[SettingsViewModel::class.java]
    inventoryViewModel = ViewModelProvider(storeOwner, InventoryViewModel.Factory(inventoryRepo, productRepo))[InventoryViewModel::class.java]
    purchaseViewModel = ViewModelProvider(
      storeOwner,
      PurchaseViewModel.Factory(purchaseRepo, supplierRepo, productRepo, subledgerRepo, lifecycleRepo, returnRepo)
    )[PurchaseViewModel::class.java]
    salesViewModel = ViewModelProvider(
      storeOwner,
      SalesViewModel.Factory(salesRepo, customerRepo, productRepo, inventoryRepo, subledgerRepo, lifecycleRepo, returnRepo)
    )[SalesViewModel::class.java]
    expenseViewModel = ViewModelProvider(storeOwner, ExpenseViewModel.Factory(expenseRepo))[ExpenseViewModel::class.java]
    reportsViewModel = ViewModelProvider(
      storeOwner,
      ReportsViewModel.Factory(
        salesRepo, purchaseRepo, productRepo, customerRepo, supplierRepo,
        inventoryRepo, expenseRepo, subledgerRepo, returnRepo, lifecycleRepo, refundRepo
      )
    )[ReportsViewModel::class.java]
    paymentReminderViewModel = ViewModelProvider(
      storeOwner,
      PaymentReminderViewModel.Factory(customerRepo, salesRepo, subledgerRepo, reminderRepo)
    )[PaymentReminderViewModel::class.java]
    financeLifecycleViewModel = ViewModelProvider(
      storeOwner,
      FinanceLifecycleViewModel.Factory(subledgerRepo, noteRepo, refundRepo, auditRepo, customerRepo, supplierRepo, salesRepo, purchaseRepo)
    )[FinanceLifecycleViewModel::class.java]
  }

  @After
  fun tearDown() {
    viewModelStore.clear()
    ShadowLooper.idleMainLooper()
    if (::db.isInitialized && db.isOpen) {
      db.close()
    }
  }

  private fun seedMasterDataAndStock(includeStockPurchase: Boolean = true): Triple<Long, Long, Long> = runBlocking {
    val productId = productRepo.saveProductWithUnit(
      Product(
        name = "Vanilla Cup 100ml",
        sku = "VC-100",
        category = "Cups",
        defaultPurchasePricePaise = 1_500L,
        defaultSellingPricePaise = 2_000L,
        minStockLevelPieces = 10
      ),
      piecesPerBox = 12,
      boxesPerCarton = 4
    )
    val supplierId = supplierRepo.saveSupplier(
      Supplier(
        name = "Malabar Dairy Factory",
        contactPerson = "Suresh",
        phoneNumber = "9876543210",
        address = "Kochi",
        creditTermsDays = 15,
        openingBalanceDate = nowMillis - 2 * dayMs
      )
    )
    val customerId = customerRepo.saveCustomer(
      Customer(
        shopName = "Kochi Corner Mart",
        ownerName = "Rajan",
        phoneNumber = "9847000001",
        address = "Ernakulam",
        paymentTermsDays = 7,
        openingBalanceDate = nowMillis - 2 * dayMs
      )
    )
    if (includeStockPurchase) {
      purchaseRepo.createPurchaseInvoice(
        supplierId = supplierId,
        invoiceNumber = "PUR-SEED-001",
        invoiceDate = nowMillis - 3 * dayMs,
        dueDate = nowMillis + 12 * dayMs,
        items = listOf(
          PurchaseInvoiceItem(
            productId = productId,
            batchNumber = "B-FRESH-01",
            expiryDate = nowMillis + 60 * dayMs,
            quantityPieces = 100,
            costPerPiecePaise = 1_500L,
            lineTotalPaise = 150_000L
          )
        ),
        paidAmountPaise = 150_000L,
        paymentMethod = PaymentMethod.UPI,
        notes = "Seed stock"
      )
    }
    Triple(supplierId, customerId, productId)
  }

  private suspend fun <T> awaitState(
    flow: StateFlow<T>,
    timeoutMs: Long = 5_000L,
    predicate: (T) -> Boolean
  ): T {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val job = scope.launch { flow.collect {} }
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
      scope.cancel()
    }
  }

  private fun waitForLoadedDashboard() {
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      composeTestRule.onAllNodesWithTag("dashboard_quick_actions_card").fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun waitForTag(tag: String) {
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun waitUntilGone(tag: String) {
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
    }
  }

  private fun mountMainApp(
    quickActionViewModel: QuickActionViewModel,
    uid: String = "uid-owner-1",
    token: Long = 101L
  ) {
    composeTestRule.setContent {
      IceTrackTheme {
        MainAppContent(
          dashboardViewModel = dashboardViewModel,
          productViewModel = productViewModel,
          supplierViewModel = supplierViewModel,
          customerViewModel = customerViewModel,
          settingsViewModel = settingsViewModel,
          inventoryViewModel = inventoryViewModel,
          purchaseViewModel = purchaseViewModel,
          salesViewModel = salesViewModel,
          expenseViewModel = expenseViewModel,
          reportsViewModel = reportsViewModel,
          paymentReminderViewModel = paymentReminderViewModel,
          financeLifecycleViewModel = financeLifecycleViewModel,
          subledgerRepo = subledgerRepo,
          quickActionViewModel = quickActionViewModel,
          sessionUid = uid,
          sessionToken = token
        )
      }
    }
  }

  // 1. Dashboard Quick Actions layout: 4 primary immediately visible + collapsible More Quick Actions
  @Test
  fun dashboardQuickActions_fourPrimaryVisible_andMoreSectionCollapsedByDefault() {
    val clicked = mutableListOf<QuickActionType>()
    composeTestRule.setContent {
      IceTrackTheme {
        DashboardContent(
          state = DashboardUiState(loadState = DashboardLoadState.LOADED),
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
          onOpenOverdueSuppliersAlert = {},
          onQuickAction = { clicked.add(it) }
        )
      }
    }

    listOf(
      QuickActionType.NEW_SALE,
      QuickActionType.NEW_PURCHASE,
      QuickActionType.RECEIVE_PAYMENT,
      QuickActionType.PAY_SUPPLIER
    ).forEach { type ->
      composeTestRule.onNodeWithTag(type.testTag)
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .performClick()
    }

    // Secondary actions collapsed by default
    assertTrue(composeTestRule.onAllNodesWithTag("more_quick_actions_grid").fetchSemanticsNodes().isEmpty())
    assertTrue(composeTestRule.onAllNodesWithTag(QuickActionType.ADD_PRODUCT.testTag).fetchSemanticsNodes().isEmpty())
    assertTrue(composeTestRule.onAllNodesWithTag(QuickActionType.ADD_EXPENSE.testTag).fetchSemanticsNodes().isEmpty())
    assertTrue(composeTestRule.onAllNodesWithTag(QuickActionType.ADD_SHOP.testTag).fetchSemanticsNodes().isEmpty())
    assertTrue(composeTestRule.onAllNodesWithTag(QuickActionType.ADD_SUPPLIER.testTag).fetchSemanticsNodes().isEmpty())

    // Expand More Quick Actions
    composeTestRule.onNodeWithTag("more_quick_actions_toggle")
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    composeTestRule.onNodeWithTag("more_quick_actions_grid").assertIsDisplayed()

    listOf(
      QuickActionType.ADD_PRODUCT,
      QuickActionType.ADD_EXPENSE,
      QuickActionType.ADD_SHOP,
      QuickActionType.ADD_SUPPLIER
    ).forEach { type ->
      composeTestRule.onNodeWithTag(type.testTag)
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .performClick()
    }

    assertEquals(QuickActionType.entries.toList(), clicked)
  }

  // 2. All 8 direct actions open their actual forms directly from Dashboard without intermediate list screens
  @Test
  fun allEightQuickActions_openActualFormsDirectly_andCleanCancelReturnsToDashboard() {
    seedMasterDataAndStock(includeStockPurchase = true)
    var now = 10_000L
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L, clock = { now })
    mountMainApp(quickVm)
    waitForLoadedDashboard()

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      salesViewModel.customers.value.isNotEmpty() &&
        purchaseViewModel.suppliers.value.isNotEmpty() &&
        salesViewModel.products.value.isNotEmpty() &&
        salesViewModel.stockedBatches.value.isNotEmpty()
    }

    val expectedModals = listOf(
      QuickActionType.NEW_SALE to "sales_form_modal",
      QuickActionType.NEW_PURCHASE to "purchase_form_modal",
      QuickActionType.RECEIVE_PAYMENT to "receive_customer_payment_modal",
      QuickActionType.PAY_SUPPLIER to "record_supplier_payment_modal",
      QuickActionType.ADD_PRODUCT to "product_form_modal",
      QuickActionType.ADD_EXPENSE to "record_expense_modal",
      QuickActionType.ADD_SHOP to "customer_form_modal",
      QuickActionType.ADD_SUPPLIER to "supplier_form_modal"
    )

    composeTestRule.onNodeWithTag("more_quick_actions_toggle").performClick()
    composeTestRule.waitForIdle()

    for ((action, modalTag) in expectedModals) {
      now += 1_000L
      composeTestRule.onNodeWithTag(action.testTag).performScrollTo().performClick()
      waitForTag(modalTag)
      composeTestRule.onNodeWithTag(modalTag).assertIsDisplayed()
      composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
      waitUntilGone(modalTag)
      assertTrue(composeTestRule.onAllNodesWithTag("unsaved_changes_dialog").fetchSemanticsNodes().isEmpty())
      composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()
    }

    runBlocking {
      assertEquals(0, db.salesInvoiceDao().getAllSync().size)
      assertEquals(1, db.purchaseInvoiceDao().getAllSync().size) // only the seeded stock purchase
      assertEquals(0, db.expenseDao().getAllIncludingDeletedSync().size)
    }
  }

  // 3. Dirty form discard confirmation + Keep Editing preserves input + Discard returns to Dashboard
  @Test
  fun dirtyFormClose_promptsUnsavedChanges_keepEditingPreservesInput_discardReturnsToDashboard() {
    seedMasterDataAndStock(includeStockPurchase = false)
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    mountMainApp(quickVm)
    waitForLoadedDashboard()

    composeTestRule.onNodeWithTag("more_quick_actions_toggle").performClick()
    composeTestRule.onNodeWithTag(QuickActionType.ADD_EXPENSE.testTag).performScrollTo().performClick()
    waitForTag("record_expense_modal")

    composeTestRule.onNodeWithTag("expense_amount_input").performTextInput("450")
    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()

    waitForTag("unsaved_changes_dialog")
    composeTestRule.onNodeWithTag("unsaved_changes_dialog").assertIsDisplayed()

    composeTestRule.onNodeWithTag("keep_editing_btn").performClick()
    waitUntilGone("unsaved_changes_dialog")
    composeTestRule.onNodeWithTag("expense_amount_input").assertTextContains("450")

    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
    waitForTag("unsaved_changes_dialog")
    composeTestRule.onNodeWithTag("discard_changes_btn").performClick()
    waitUntilGone("record_expense_modal")
    composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()

    runBlocking {
      assertEquals(0, db.expenseDao().getAllIncludingDeletedSync().size)
    }
  }

  // 4. Dirty unsaved-change protection active on Receive Customer Payment & Pay Supplier forms
  @Test
  fun paymentForms_dirtyCloseTriggersUnsavedChangesConfirmation() {
    seedMasterDataAndStock(includeStockPurchase = false)
    var now = 20_000L
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L, clock = { now })
    mountMainApp(quickVm)
    waitForLoadedDashboard()
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      salesViewModel.customers.value.isNotEmpty() && purchaseViewModel.suppliers.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag(QuickActionType.RECEIVE_PAYMENT.testTag).performClick()
    waitForTag("receive_customer_payment_modal")
    composeTestRule.onNodeWithTag("customer_payment_amount_input").performTextInput("250")
    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
    waitForTag("unsaved_changes_dialog")
    composeTestRule.onNodeWithTag("discard_changes_btn").performClick()
    waitUntilGone("receive_customer_payment_modal")

    now += 1_000L
    composeTestRule.onNodeWithTag(QuickActionType.PAY_SUPPLIER.testTag).performClick()
    waitForTag("record_supplier_payment_modal")
    composeTestRule.onNodeWithTag("supplier_payment_amount_input").performTextInput("300")
    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
    waitForTag("unsaved_changes_dialog")
    composeTestRule.onNodeWithTag("discard_changes_btn").performClick()
    waitUntilGone("record_supplier_payment_modal")
    composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()
  }

  // 5. Validation failure stays inside form and preserves entered state
  @Test
  fun validationFailure_staysInForm_andPreservesEnteredInput() {
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    mountMainApp(quickVm)
    waitForLoadedDashboard()

    composeTestRule.onNodeWithTag("more_quick_actions_toggle").performClick()
    composeTestRule.onNodeWithTag(QuickActionType.ADD_EXPENSE.testTag).performScrollTo().performClick()
    waitForTag("record_expense_modal")

    composeTestRule.onNodeWithTag("expense_amount_input").performTextInput("0")
    composeTestRule.onNodeWithTag("save_expense_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("record_expense_modal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("expense_form_error").assertIsDisplayed()
    composeTestRule.onNodeWithTag("expense_amount_input").assertTextContains("0")
    assertNotNull(quickVm.uiState.value.activeRequest)
  }

  // 6. Successful direct Expense save returns to Dashboard, persists to Room, updates Dashboard metrics, and preserves date filter
  @Test
  fun directExpenseSave_persistsToRoom_updatesDashboardMetrics_andPreservesSelectedDateFilter() {
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    mountMainApp(quickVm)
    waitForLoadedDashboard()

    composeTestRule.onNodeWithTag("dashboard_filter_THIS_WEEK").performClick()
    composeTestRule.waitForIdle()
    assertEquals(DashboardDateFilter.THIS_WEEK, dashboardViewModel.uiState.value.selectedDateFilter)

    composeTestRule.onNodeWithTag("more_quick_actions_toggle").performClick()
    composeTestRule.onNodeWithTag(QuickActionType.ADD_EXPENSE.testTag).performScrollTo().performClick()
    waitForTag("record_expense_modal")

    composeTestRule.onNodeWithTag("expense_amount_input").performTextInput("750")
    composeTestRule.onNodeWithTag("save_expense_btn").performClick()

    waitUntilGone("record_expense_modal")
    composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()
    assertEquals(DashboardDateFilter.THIS_WEEK, dashboardViewModel.uiState.value.selectedDateFilter)

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      dashboardViewModel.uiState.value.totalExpensesPaise == 75_000L
    }
    runBlocking {
      val savedExpenses = db.expenseDao().getAllIncludingDeletedSync()
      assertEquals(1, savedExpenses.size)
      assertEquals(75_000L, savedExpenses.first().amountPaise)
    }
  }

  // 7. Direct Receive Payment & Pay Supplier saves (advance payment when ₹0 due) update Dashboard live
  @Test
  fun directReceivePaymentAndPaySupplier_withZeroDueAdvance_persistAndRefreshDashboard() {
    seedMasterDataAndStock(includeStockPurchase = false)
    var now = 50_000L
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L, clock = { now })
    mountMainApp(quickVm)
    waitForLoadedDashboard()
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      salesViewModel.customers.value.isNotEmpty() && purchaseViewModel.suppliers.value.isNotEmpty()
    }

    // Receive ₹1,200 advance payment from active shop with ₹0 outstanding due
    composeTestRule.onNodeWithTag(QuickActionType.RECEIVE_PAYMENT.testTag).performClick()
    waitForTag("receive_customer_payment_modal")
    composeTestRule.onNodeWithTag("customer_payment_amount_input").performTextInput("1200")
    composeTestRule.onNodeWithTag("confirm_customer_payment_btn").performClick()
    waitUntilGone("receive_customer_payment_modal")
    composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      dashboardViewModel.uiState.value.moneyReceivedPaise == 120_000L
    }

    // Pay ₹500 advance to active supplier with ₹0 payable
    now += 1_000L
    composeTestRule.onNodeWithTag(QuickActionType.PAY_SUPPLIER.testTag).performClick()
    waitForTag("record_supplier_payment_modal")
    composeTestRule.onNodeWithTag("supplier_payment_amount_input").performTextInput("500")
    composeTestRule.onNodeWithTag("confirm_supplier_payment_btn").performClick()
    waitUntilGone("record_supplier_payment_modal")
    composeTestRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      dashboardViewModel.uiState.value.paidToSuppliersPaise == 50_000L
    }
    assertEquals(120_000L, dashboardViewModel.uiState.value.totalCustomerAdvancesPaise)
    assertEquals(50_000L, dashboardViewModel.uiState.value.totalSupplierAdvancesPaise)
  }

  // 8. Normal module entry point preserves module-origin navigation (never jumps back to Dashboard)
  @Test
  fun normalModuleOrigin_staysOnModuleScreenAfterCancel() {
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    mountMainApp(quickVm)
    waitForLoadedDashboard()

    composeTestRule.onNodeWithText("More").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Business Expenses").performScrollTo().performClick()
    waitForTag("add_expense_fab")

    composeTestRule.onNodeWithTag("add_expense_fab").performClick()
    waitForTag("record_expense_modal")
    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
    waitUntilGone("record_expense_modal")

    composeTestRule.onNodeWithTag("add_expense_fab").assertIsDisplayed()
    assertTrue(composeTestRule.onAllNodesWithTag("dashboard_screen").fetchSemanticsNodes().isEmpty())
  }

  // 9. Missing prerequisite handling: unit matrix + advance payment support
  @Test
  fun missingPrerequisites_evaluateHonestly_andPreserveAdvancePayments() {
    val empty = QuickActionPrerequisiteSnapshot(0, 0, 0, 0, 0)
    assertEquals(QuickActionType.ADD_SHOP, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.NEW_SALE, empty, Screen.DASHBOARD)?.prerequisiteAction)
    assertEquals(QuickActionType.ADD_SUPPLIER, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.NEW_PURCHASE, empty, Screen.DASHBOARD)?.prerequisiteAction)
    assertEquals(QuickActionType.ADD_SHOP, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.RECEIVE_PAYMENT, empty, Screen.DASHBOARD)?.prerequisiteAction)
    assertEquals(QuickActionType.ADD_SUPPLIER, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.PAY_SUPPLIER, empty, Screen.DASHBOARD)?.prerequisiteAction)

    assertNull(QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.ADD_PRODUCT, empty, Screen.DASHBOARD))
    assertNull(QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.ADD_EXPENSE, empty, Screen.DASHBOARD))
    assertNull(QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.ADD_SHOP, empty, Screen.DASHBOARD))
    assertNull(QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.ADD_SUPPLIER, empty, Screen.DASHBOARD))

    val shopOnly = QuickActionPrerequisiteSnapshot(1, 0, 0, 0, 0)
    assertEquals(QuickActionType.ADD_PRODUCT, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.NEW_SALE, shopOnly, Screen.DASHBOARD)?.prerequisiteAction)
    assertNull(QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.RECEIVE_PAYMENT, shopOnly, Screen.DASHBOARD))

    val supplierOnly = QuickActionPrerequisiteSnapshot(0, 1, 0, 0, 0)
    assertEquals(QuickActionType.ADD_PRODUCT, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.NEW_PURCHASE, supplierOnly, Screen.DASHBOARD)?.prerequisiteAction)
    assertNull(QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.PAY_SUPPLIER, supplierOnly, Screen.DASHBOARD))

    val expiredOnly = QuickActionPrerequisiteSnapshot(1, 1, 1, eligibleSaleableBatchCount = 0, expiredStockBatchCount = 2)
    val expiredAlert = QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.NEW_SALE, expiredOnly, Screen.DASHBOARD)
    assertNotNull(expiredAlert)
    assertTrue(expiredAlert!!.message.contains("expired", ignoreCase = true))
    assertEquals(QuickActionType.NEW_PURCHASE, expiredAlert.prerequisiteAction)

    val noStockNoSup = QuickActionPrerequisiteSnapshot(1, 0, 1, 0, 0)
    assertEquals(QuickActionType.ADD_SUPPLIER, QuickActionPrerequisiteEvaluator.evaluate(QuickActionType.NEW_SALE, noStockNoSup, Screen.DASHBOARD)?.prerequisiteAction)
  }

  // 10. Interactive prerequisite UI routes directly to missing prerequisite creation form
  @Test
  fun missingPrerequisiteUi_routesDirectlyIntoPrerequisiteCreationForm() {
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    mountMainApp(quickVm)
    waitForLoadedDashboard()

    composeTestRule.onNodeWithTag(QuickActionType.NEW_PURCHASE.testTag).performClick()
    waitForTag("quick_action_prerequisite_dialog")
    composeTestRule.onNodeWithTag("quick_action_prerequisite_dialog").assertIsDisplayed()

    composeTestRule.onNodeWithTag("quick_action_prerequisite_proceed_btn").performClick()
    waitForTag("supplier_form_modal")
    composeTestRule.onNodeWithTag("supplier_form_modal").assertIsDisplayed()
  }

  // 11. Lifecycle safety: single consumption, rapid-tap guard, process recreation, UID/session isolation
  @Test
  fun quickActionViewModel_enforcesSingleConsumption_rapidTapGuard_processRecreation_andUidIsolation() {
    var clockMillis = 1_000L
    val vm = QuickActionViewModel(ownerUid = "uid-A", sessionToken = 55L, clock = { clockMillis })

    // Cross-UID & stale sessionToken rejected
    assertNull(vm.requestAction(QuickActionType.ADD_EXPENSE, callerUid = "uid-B", callerSessionToken = 55L))
    assertNull(vm.requestAction(QuickActionType.ADD_EXPENSE, callerUid = "uid-A", callerSessionToken = 99L))
    assertNull(vm.uiState.value.activeRequest)

    val req1 = vm.requestAction(QuickActionType.ADD_EXPENSE, requestId = "req-fixed-1")
    assertNotNull(req1)
    assertNotEquals(req1!!.requestId, req1.financialIdempotencyKey)

    // Overlapping requests while active are rejected
    assertNull(vm.requestAction(QuickActionType.NEW_SALE))
    assertNull(vm.requestAction(QuickActionType.ADD_EXPENSE))
    assertEquals("req-fixed-1", vm.uiState.value.activeRequest?.requestId)

    assertTrue(vm.completeRequest("req-fixed-1", feedbackMessage = "Expense recorded."))
    assertNull(vm.uiState.value.activeRequest)

    // Replaying completed requestId is rejected
    clockMillis += 1_000L
    assertNull(vm.requestAction(QuickActionType.ADD_EXPENSE, requestId = "req-fixed-1"))

    // Rapid repeated tap within RAPID_TAP_GUARD_MS (400ms) is rejected
    clockMillis = 1_100L
    assertNull(vm.requestAction(QuickActionType.ADD_EXPENSE, requestId = "req-rapid-2"))

    // Process recreation: recreated ViewModel seeded with completed IDs refuses replay
    val recreatedVm = QuickActionViewModel(ownerUid = "uid-A", sessionToken = 55L, clock = { 50_000L })
    recreatedVm.seedCompletedRequestIds(vm.snapshotCompletedRequestIds())
    assertTrue(recreatedVm.isRequestCompletedOrConsumed("req-fixed-1"))
    assertNull(recreatedVm.requestAction(QuickActionType.ADD_EXPENSE, requestId = "req-fixed-1"))

    // Sign-out / account switch invalidation via ViewModelStore.clear()
    val ownerStore = ViewModelStore()
    val storeOwner = object : ViewModelStoreOwner {
      override val viewModelStore: ViewModelStore = ownerStore
    }
    val sessionVm = ViewModelProvider(
      storeOwner,
      QuickActionViewModelFactory("uid-A", 55L)
    )[QuickActionViewModel::class.java]
    assertNotNull(sessionVm.requestAction(QuickActionType.ADD_PRODUCT))
    ownerStore.clear()
    assertTrue(sessionVm.uiState.value.isSessionInvalidated)
    assertNull(sessionVm.uiState.value.activeRequest)
    assertNull(sessionVm.requestAction(QuickActionType.ADD_PRODUCT))
  }

  // 12. Recomposition safety: parent recomposition never reopens a cancelled/completed form
  @Test
  fun recompositionAfterCancel_neverReopensForm() {
    var recomposeTick by mutableIntStateOf(0)
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)

    composeTestRule.setContent {
      @Suppress("UNUSED_VARIABLE")
      val observed = recomposeTick
      IceTrackTheme {
        MainAppContent(
          dashboardViewModel = dashboardViewModel,
          productViewModel = productViewModel,
          supplierViewModel = supplierViewModel,
          customerViewModel = customerViewModel,
          settingsViewModel = settingsViewModel,
          inventoryViewModel = inventoryViewModel,
          purchaseViewModel = purchaseViewModel,
          salesViewModel = salesViewModel,
          expenseViewModel = expenseViewModel,
          reportsViewModel = reportsViewModel,
          paymentReminderViewModel = paymentReminderViewModel,
          financeLifecycleViewModel = financeLifecycleViewModel,
          subledgerRepo = subledgerRepo,
          quickActionViewModel = quickVm,
          sessionUid = "uid-owner-1",
          sessionToken = 101L
        )
      }
    }

    waitForLoadedDashboard()
    composeTestRule.onNodeWithTag("more_quick_actions_toggle").performClick()
    composeTestRule.onNodeWithTag(QuickActionType.ADD_EXPENSE.testTag).performScrollTo().performClick()
    waitForTag("record_expense_modal")
    composeTestRule.onNodeWithTag("form_modal_close_btn").performClick()
    waitUntilGone("record_expense_modal")

    repeat(5) {
      composeTestRule.runOnIdle { recomposeTick++ }
      composeTestRule.waitForIdle()
    }

    assertTrue(composeTestRule.onAllNodesWithTag("record_expense_modal").fetchSemanticsNodes().isEmpty())
    assertNull(quickVm.uiState.value.activeRequest)
  }

  // 13. Financial idempotency separation: duplicate submission executes once, rolled-back failure stays retryable
  @Test
  fun financialIdempotency_preventsDuplicateWrite_andAllowsRetryAfterFailure() = runBlocking {
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    val req = quickVm.requestAction(QuickActionType.ADD_EXPENSE)!!
    assertNotEquals(req.requestId, req.financialIdempotencyKey)

    val firstFailure = runCatching {
      expenseRepo.recordExpense(
        category = ExpenseCategory.VEHICLE_FUEL,
        amountPaise = 0L,
        expenseDate = nowMillis,
        paymentMethod = PaymentMethod.CASH,
        referenceNumber = "REF-1",
        notes = "Invalid test",
        idempotencyKey = req.financialIdempotencyKey
      )
    }
    assertTrue(firstFailure.isFailure)

    val firstId = expenseRepo.recordExpense(
      category = ExpenseCategory.VEHICLE_FUEL,
      amountPaise = 35_000L,
      expenseDate = nowMillis,
      paymentMethod = PaymentMethod.CASH,
      referenceNumber = "REF-1",
      notes = "Diesel",
      idempotencyKey = req.financialIdempotencyKey
    )
    val duplicateId = expenseRepo.recordExpense(
      category = ExpenseCategory.VEHICLE_FUEL,
      amountPaise = 35_000L,
      expenseDate = nowMillis,
      paymentMethod = PaymentMethod.CASH,
      referenceNumber = "REF-1",
      notes = "Diesel",
      idempotencyKey = req.financialIdempotencyKey
    )
    assertEquals(firstId, duplicateId)
    assertEquals(1, db.expenseDao().getAllIncludingDeletedSync().size)
  }

  // 14. Reactive Dashboard updates from real Room Purchase + Sale transactions
  @Test
  fun reactiveDashboardOverview_reflectsDirectPurchaseAndSaleTransactions() = runBlocking {
    val (supplierId, customerId, productId) = seedMasterDataAndStock(includeStockPurchase = false)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supplierId,
      invoiceNumber = "PUR-5A-01",
      invoiceDate = nowMillis,
      dueDate = nowMillis + 15 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = productId,
          batchNumber = "B-5A-NEW",
          expiryDate = nowMillis + 90 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 1_500L,
          lineTotalPaise = 30_000L
        )
      ),
      paidAmountPaise = 10_000L,
      paymentMethod = PaymentMethod.UPI,
      notes = "Quick purchase"
    )

    salesRepo.createSalesInvoice(
      customerId = customerId,
      invoiceNumber = "INV-5A-01",
      invoiceDate = nowMillis,
      dueDate = nowMillis + 7 * dayMs,
      requestedLines = listOf(
        SalesRepository.RequestedSaleLine(
          productId = productId,
          quantityPieces = 10,
          unitPricePaise = 2_000L
        )
      ),
      paidAmountPaise = 15_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Quick sale"
    )

    dashboardViewModel.refreshNow(showRefreshingIndicator = false)
    val state = awaitState(dashboardViewModel.uiState) {
      it.loadState == DashboardLoadState.LOADED &&
        it.totalSalesPaise == 20_000L &&
        it.totalPurchasesPaise == 30_000L
    }
    assertEquals(20_000L, state.totalSalesPaise)
    assertEquals(30_000L, state.totalPurchasesPaise)
    assertEquals(15_000L, state.moneyReceivedPaise)
    assertEquals(10_000L, state.paidToSuppliersPaise)
    assertEquals(5_000L, state.grossProfitPaise)
  }

  // 15. All 6 bottom navigation tabs preserved + compact 320dp & 200% font scale accessibility
  @Test
  @Config(sdk = [36], qualifiers = "w320dp-h640dp-mdpi")
  fun allSixBottomNavTabs_andCompact200PercentFontScale_remainAccessible() {
    val quickVm = QuickActionViewModel(ownerUid = "uid-owner-1", sessionToken = 101L)
    composeTestRule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
        IceTrackTheme {
          MainAppContent(
            dashboardViewModel = dashboardViewModel,
            productViewModel = productViewModel,
            supplierViewModel = supplierViewModel,
            customerViewModel = customerViewModel,
            settingsViewModel = settingsViewModel,
            inventoryViewModel = inventoryViewModel,
            purchaseViewModel = purchaseViewModel,
            salesViewModel = salesViewModel,
            expenseViewModel = expenseViewModel,
            reportsViewModel = reportsViewModel,
            paymentReminderViewModel = paymentReminderViewModel,
            financeLifecycleViewModel = financeLifecycleViewModel,
            subledgerRepo = subledgerRepo,
            quickActionViewModel = quickVm,
            sessionUid = "uid-owner-1",
            sessionToken = 101L
          )
        }
      }
    }

    waitForLoadedDashboard()
    composeTestRule.onNodeWithTag("bottom_nav_bar").assertIsDisplayed()
    listOf("Dashboard", "Stock", "Sales", "Purchase", "Ledger", "More").forEach { tabLabel ->
      composeTestRule.onNodeWithText(tabLabel).assertIsDisplayed()
    }
    composeTestRule.onNodeWithTag(QuickActionType.NEW_SALE.testTag)
      .performScrollTo()
      .assertHeightIsAtLeast(48.dp)
      .assertIsDisplayed()
    composeTestRule.onNodeWithTag("more_quick_actions_toggle")
      .performScrollTo()
      .assertHeightIsAtLeast(48.dp)
      .assertIsDisplayed()
  }

  // 16. Protected baseline invariants remain untouched
  @Test
  fun protectedPhase1AndPhase2Invariants_remainIntact() {
    assertTrue(CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)
    assertEquals(28, BackupRestoreService.EXPORTED_TABLE_COUNT)
    assertEquals(7, db.openHelper.readableDatabase.version)
  }
}
