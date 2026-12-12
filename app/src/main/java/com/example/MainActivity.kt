package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.repository.SubledgerRepository
import com.example.service.NotificationService
import com.example.session.ActiveUserSession
import com.example.session.SessionScopeManager
import com.example.session.SessionState
import com.example.ui.navigation.Screen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.CreditDebitNotesAuditScreen
import com.example.ui.screens.CustomerListScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ExpensesScreen
import com.example.ui.screens.InventoryStockScreen
import com.example.ui.screens.LegacyMigrationPromptScreen
import com.example.ui.screens.MoreScreen
import com.example.ui.screens.PaymentReminderDashboardScreen
import com.example.ui.screens.ProductListScreen
import com.example.ui.screens.PurchaseManagementScreen
import com.example.ui.screens.ReminderSendConfirmationDialog
import com.example.ui.screens.ReportsAnalyticsScreen
import com.example.ui.screens.SalesBillingScreen
import com.example.ui.screens.SessionErrorScreen
import com.example.ui.screens.SessionInitializingScreen
import com.example.ui.screens.SessionRecoveryRequiredScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SignOutBlockingDialog
import com.example.ui.screens.SubledgerScreen
import com.example.ui.screens.SupplierListScreen
import com.example.ui.theme.FigmaBackground
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaNavy
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.CloudSyncViewModel
import com.example.ui.viewmodel.CustomerViewModel
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.ExpenseViewModel
import com.example.ui.viewmodel.FinanceLifecycleViewModel
import com.example.ui.viewmodel.InventoryViewModel
import com.example.ui.viewmodel.PaymentReminderViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.ReportsViewModel
import com.example.ui.viewmodel.SalesViewModel
import com.example.ui.viewmodel.SettingsViewModel
import com.example.ui.viewmodel.StockAlertFilter
import com.example.ui.viewmodel.SupplierViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    NotificationService.createNotificationChannels(applicationContext)
    val sessionManager = SessionScopeManager.getInstance(applicationContext)
    sessionManager.startObservingAuth()

    setContent {
      IceTrackTheme {
        val sessionState by sessionManager.sessionState.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val appScope = rememberCoroutineScope()
        var legacyBackupStatus by remember { mutableStateOf<String?>(null) }

        when (val state = sessionState) {
          SessionState.SignedOut -> {
            AuthScreen(
              onAuthenticated = {
                // SessionScopeManager observes FirebaseAuth state flow after startup recovery
              }
            )
          }

          is SessionState.RecoveryRequired -> {
            SessionRecoveryRequiredScreen(
              state = state,
              onRetryRecovery = {
                appScope.launch { sessionManager.retryStartupRecovery() }
              },
              onForceSignOut = {
                appScope.launch { sessionManager.signOutFromBlockedPrompt() }
              }
            )
          }

          is SessionState.Initializing -> {
            SessionInitializingScreen(state = state)
          }

          is SessionState.LegacyMigrationPrompt -> {
            LegacyMigrationPromptScreen(
              state = state,
              backupExportStatus = legacyBackupStatus,
              onExportLegacyBackupToUri = { uri ->
                appScope.launch {
                  legacyBackupStatus = "Exporting legacy backup..."
                  val res = sessionManager.exportRecoverableLegacyBackup()
                  res.fold(
                    onSuccess = { json ->
                      runCatching {
                        withContext(Dispatchers.IO) {
                          context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                            out.flush()
                          } ?: error("Cannot write to selected destination")
                        }
                      }.fold(
                        onSuccess = { legacyBackupStatus = "Recoverable V5 JSON backup exported successfully." },
                        onFailure = { err -> legacyBackupStatus = "Failed to save JSON backup: ${err.message}" }
                      )
                    },
                    onFailure = { err ->
                      legacyBackupStatus = "Backup export failed: ${err.message}"
                    }
                  )
                }
              },
              onConfirmMigrate = {
                appScope.launch {
                  sessionManager.confirmOwnerLegacyMigration(state.user)
                }
              },
              onStartFresh = {
                appScope.launch {
                  sessionManager.startFreshWithoutLegacyMigration(state.user)
                }
              },
              onSignOut = {
                appScope.launch {
                  sessionManager.signOutFromBlockedPrompt()
                }
              }
            )
          }

          is SessionState.Error -> {
            SessionErrorScreen(
              state = state,
              onRetry = {
                appScope.launch { sessionManager.retryStartupRecovery() }
              },
              onSignOut = {
                appScope.launch { sessionManager.signOutFromBlockedPrompt() }
              }
            )
          }

          is SessionState.Active -> {
            IsolatedSessionHost(
              session = state.session,
              onSignOut = {
                appScope.launch { sessionManager.requestSignOut() }
              }
            )
          }

          is SessionState.SigningOut -> {
            state.session?.let { mountedSession ->
              IsolatedSessionHost(
                session = mountedSession,
                onSignOut = {}
              )
            } ?: Box(
              modifier = Modifier
                .fillMaxSize()
                .background(FigmaBackground)
            )
            SignOutBlockingDialog(
              prompt = state.prompt,
              onWaitRetry = {
                appScope.launch { sessionManager.retryWaitForPendingWrites() }
              },
              onCancelSignOut = {
                appScope.launch { sessionManager.cancelPendingSignOut() }
              },
              onConfirmDiscardAndSignOut = {
                appScope.launch { sessionManager.confirmDiscardPendingWritesAndSignOut() }
              }
            )
          }
        }
      }
    }
  }
}

@Composable
private fun IsolatedSessionHost(
  session: ActiveUserSession,
  onSignOut: () -> Unit
) {
  key(session.sessionToken) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides session.viewModelStoreOwner) {
      val token = session.sessionToken
      val dashboardViewModel: DashboardViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "dashboard_$token",
        factory = DashboardViewModel.Factory(
          productRepository = session.productRepo,
          supplierRepository = session.supplierRepo,
          customerRepository = session.customerRepo,
          subledgerRepository = session.subledgerRepo,
          salesRepository = session.salesRepo,
          purchaseRepository = session.purchaseRepo,
          inventoryRepository = session.inventoryRepo,
          expenseRepository = session.expenseRepo,
          returnRepository = session.returnRepo,
          lifecycleRepository = session.lifecycleRepo,
          refundRepository = session.refundRepo,
          settingsRepository = session.settingsRepo
        )
      )
      val productViewModel: ProductViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "product_$token",
        factory = ProductViewModel.Factory(session.productRepo, session.supplierRepo, session.inventoryRepo)
      )
      val supplierViewModel: SupplierViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "supplier_$token",
        factory = SupplierViewModel.Factory(session.supplierRepo, session.subledgerRepo, session.productRepo)
      )
      val customerViewModel: CustomerViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "customer_$token",
        factory = CustomerViewModel.Factory(session.customerRepo, session.productRepo, session.subledgerRepo)
      )
      val settingsViewModel: SettingsViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "settings_$token",
        factory = SettingsViewModel.Factory(session.settingsRepo, session.database, session.mutationGate)
      )
      val inventoryViewModel: InventoryViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "inventory_$token",
        factory = InventoryViewModel.Factory(session.inventoryRepo, session.productRepo)
      )
      val purchaseViewModel: PurchaseViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "purchase_$token",
        factory = PurchaseViewModel.Factory(
          session.purchaseRepo,
          session.supplierRepo,
          session.productRepo,
          session.subledgerRepo,
          session.lifecycleRepo,
          session.returnRepo
        )
      )
      val salesViewModel: SalesViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "sales_$token",
        factory = SalesViewModel.Factory(
          session.salesRepo,
          session.customerRepo,
          session.productRepo,
          session.inventoryRepo,
          session.subledgerRepo,
          session.lifecycleRepo,
          session.returnRepo
        )
      )
      val expenseViewModel: ExpenseViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "expense_$token",
        factory = ExpenseViewModel.Factory(session.expenseRepo)
      )
      val reportsViewModel: ReportsViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "reports_$token",
        factory = ReportsViewModel.Factory(
          salesRepo = session.salesRepo,
          purchaseRepo = session.purchaseRepo,
          productRepo = session.productRepo,
          customerRepo = session.customerRepo,
          supplierRepo = session.supplierRepo,
          inventoryRepo = session.inventoryRepo,
          expenseRepo = session.expenseRepo,
          subledgerRepo = session.subledgerRepo,
          returnRepo = session.returnRepo,
          lifecycleRepo = session.lifecycleRepo,
          refundRepo = session.refundRepo
        )
      )
      val paymentReminderViewModel: PaymentReminderViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "reminder_$token",
        factory = PaymentReminderViewModel.Factory(
          customerRepository = session.customerRepo,
          salesRepository = session.salesRepo,
          subledgerRepository = session.subledgerRepo,
          reminderRepository = session.reminderRepo
        )
      )
      val financeLifecycleViewModel: FinanceLifecycleViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "finance_$token",
        factory = FinanceLifecycleViewModel.Factory(
          subledgerRepo = session.subledgerRepo,
          noteRepo = session.noteRepo,
          refundRepo = session.refundRepo,
          auditRepo = session.auditRepo,
          customerRepo = session.customerRepo,
          supplierRepo = session.supplierRepo,
          salesRepo = session.salesRepo,
          purchaseRepo = session.purchaseRepo
        )
      )
      val cloudSyncViewModel: CloudSyncViewModel = viewModel(
        viewModelStoreOwner = session.viewModelStoreOwner,
        key = "cloud_sync_$token",
        factory = CloudSyncViewModel.Factory(
          uid = session.uid,
          userEmail = session.userEmail,
          userDisplayName = session.userDisplayName,
          syncRepository = session.cloudSyncRepo,
          isReconciliationRequired = { session.reconciliationRequired },
          mutationGate = session.mutationGate
        )
      )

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
        subledgerRepo = session.subledgerRepo,
        cloudSyncViewModel = cloudSyncViewModel,
        onSignOut = onSignOut
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainAppContent(
  dashboardViewModel: DashboardViewModel,
  productViewModel: ProductViewModel,
  supplierViewModel: SupplierViewModel,
  customerViewModel: CustomerViewModel,
  settingsViewModel: SettingsViewModel,
  inventoryViewModel: InventoryViewModel,
  purchaseViewModel: PurchaseViewModel,
  salesViewModel: SalesViewModel,
  expenseViewModel: ExpenseViewModel,
  reportsViewModel: ReportsViewModel,
  paymentReminderViewModel: PaymentReminderViewModel,
  financeLifecycleViewModel: FinanceLifecycleViewModel,
  subledgerRepo: SubledgerRepository,
  cloudSyncViewModel: CloudSyncViewModel? = null,
  onSignOut: (() -> Unit)? = null
) {
  var currentScreen by remember { mutableStateOf(Screen.DASHBOARD) }
  var selectedLedgerCustomerId by remember { mutableStateOf<Long?>(null) }
  var selectedLedgerCustomerName by remember { mutableStateOf<String?>(null) }
  var selectedLedgerSupplierId by remember { mutableStateOf<Long?>(null) }
  var selectedLedgerSupplierName by remember { mutableStateOf<String?>(null) }
  var ledgerReturnScreen by remember { mutableStateOf<Screen?>(null) }
  val globalPendingConfirmation by paymentReminderViewModel.pendingConfirmation.collectAsState()
  val customerShopNamesById by paymentReminderViewModel.customerShopNamesById.collectAsState()
  val allCustomersForNames by salesViewModel.allCustomersIncludingArchived.collectAsState()
  val allSuppliersForNames by purchaseViewModel.allSuppliersIncludingArchived.collectAsState()
  val customerNamesMap = remember(customerShopNamesById, allCustomersForNames) {
    customerShopNamesById + allCustomersForNames.associate { it.id to it.shopName }
  }
  val supplierNamesMap = remember(allSuppliersForNames) {
    allSuppliersForNames.associate { it.id to it.name }
  }

  fun clearLedgerSelection() {
    selectedLedgerCustomerId = null
    selectedLedgerCustomerName = null
    selectedLedgerSupplierId = null
    selectedLedgerSupplierName = null
    ledgerReturnScreen = null
  }

  // BackHandler: Return from party-filtered ledger to origin screen, or sub-screens to Dashboard
  if (currentScreen != Screen.DASHBOARD) {
    BackHandler {
      val targetBack = ledgerReturnScreen
      if (currentScreen == Screen.LEDGER && targetBack != null) {
        clearLedgerSelection()
        currentScreen = targetBack
      } else if (currentScreen == Screen.NOTES_REFUNDS_AUDIT) {
        currentScreen = Screen.MORE
      } else {
        clearLedgerSelection()
        currentScreen = Screen.DASHBOARD
      }
    }
  }

  val isRootDestination = currentScreen in listOf(
    Screen.DASHBOARD,
    Screen.STOCK,
    Screen.SALES,
    Screen.PURCHASE,
    Screen.LEDGER,
    Screen.REPORTS
  ) && !(currentScreen == Screen.LEDGER && ledgerReturnScreen != null)

  Scaffold(
    containerColor = FigmaBackground,
    topBar = {
      CenterAlignedTopAppBar(
        title = {
          Text(
            text = when (currentScreen) {
              Screen.DASHBOARD -> "IceTrack"
              Screen.PRODUCTS -> "Product Catalog"
              Screen.CUSTOMERS -> "Retail Shops"
              Screen.SUPPLIERS -> "Suppliers"
              Screen.PAYMENT_REMINDERS -> "Payment Reminders"
              Screen.NOTES_REFUNDS_AUDIT -> "Notes, Refunds & Audit"
              Screen.LEDGER -> when {
                selectedLedgerCustomerId != null || selectedLedgerSupplierId != null -> "Account Statement"
                else -> "Transaction Subledger"
              }
              Screen.SETTINGS -> "Business Settings"
              Screen.STOCK -> "Inventory Stock"
              Screen.SALES -> "Sales & Billing"
              Screen.PURCHASE -> "Purchases"
              Screen.EXPENSES -> "Business Expenses"
              Screen.REPORTS -> "Reports & Analytics"
              Screen.MORE -> "More Menu"
            },
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = FigmaInk
          )
        },
        navigationIcon = {
          if (!isRootDestination) {
            IconButton(
              onClick = {
                val targetBack = ledgerReturnScreen
                if (currentScreen == Screen.LEDGER && targetBack != null) {
                  clearLedgerSelection()
                  currentScreen = targetBack
                } else if (currentScreen == Screen.NOTES_REFUNDS_AUDIT) {
                  currentScreen = Screen.MORE
                } else {
                  clearLedgerSelection()
                  currentScreen = Screen.DASHBOARD
                }
              },
              modifier = Modifier.testTag("nav_back_button")
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = if (currentScreen == Screen.LEDGER && ledgerReturnScreen == Screen.PAYMENT_REMINDERS) {
                  "Back to Payment Reminders"
                } else if (currentScreen == Screen.LEDGER && ledgerReturnScreen != null) {
                  "Back to Parties"
                } else {
                  "Back to Dashboard"
                },
                tint = FigmaNavy
              )
            }
          }
        },
        actions = {
          IconButton(
            onClick = { currentScreen = Screen.SETTINGS },
            modifier = Modifier.testTag("nav_settings_button")
          ) {
            Icon(
              imageVector = Icons.Default.Settings,
              contentDescription = "Settings",
              tint = if (currentScreen == Screen.SETTINGS) FigmaTeal else FigmaMuted
            )
          }
        },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
          containerColor = FigmaWhite,
          titleContentColor = FigmaInk
        ),
        modifier = Modifier.border(0.5.dp, FigmaLine)
      )
    },
    bottomBar = {
      NavigationBar(
        containerColor = FigmaWhite,
        modifier = Modifier
          .testTag("bottom_nav_bar")
          .border(0.5.dp, FigmaLine)
      ) {
        NavigationBarItem(
          selected = currentScreen == Screen.DASHBOARD,
          onClick = { currentScreen = Screen.DASHBOARD },
          icon = { Icon(Icons.Default.Dashboard, contentDescription = "Dashboard") },
          label = { Text("Dashboard", fontSize = 10.sp, maxLines = 1, fontWeight = if (currentScreen == Screen.DASHBOARD) FontWeight.Bold else FontWeight.Normal) },
          colors = NavigationBarItemDefaults.colors(
            indicatorColor = FigmaSoftTeal,
            selectedIconColor = FigmaTeal,
            selectedTextColor = FigmaTeal,
            unselectedIconColor = FigmaMuted,
            unselectedTextColor = FigmaMuted
          )
        )
        NavigationBarItem(
          selected = currentScreen == Screen.STOCK,
          onClick = {
            inventoryViewModel.setAlertFilter(StockAlertFilter.ALL)
            currentScreen = Screen.STOCK
          },
          icon = { Icon(Icons.Default.Inventory2, contentDescription = "Stock") },
          label = { Text("Stock", fontSize = 10.sp, maxLines = 1, fontWeight = if (currentScreen == Screen.STOCK) FontWeight.Bold else FontWeight.Normal) },
          colors = NavigationBarItemDefaults.colors(
            indicatorColor = FigmaSoftTeal,
            selectedIconColor = FigmaTeal,
            selectedTextColor = FigmaTeal,
            unselectedIconColor = FigmaMuted,
            unselectedTextColor = FigmaMuted
          )
        )
        NavigationBarItem(
          selected = currentScreen == Screen.SALES,
          onClick = { currentScreen = Screen.SALES },
          icon = { Icon(Icons.Default.PointOfSale, contentDescription = "Sales") },
          label = { Text("Sales", fontSize = 10.sp, maxLines = 1, fontWeight = if (currentScreen == Screen.SALES) FontWeight.Bold else FontWeight.Normal) },
          colors = NavigationBarItemDefaults.colors(
            indicatorColor = FigmaSoftTeal,
            selectedIconColor = FigmaTeal,
            selectedTextColor = FigmaTeal,
            unselectedIconColor = FigmaMuted,
            unselectedTextColor = FigmaMuted
          )
        )
        NavigationBarItem(
          selected = currentScreen == Screen.PURCHASE,
          onClick = {
            purchaseViewModel.setOverdueOnlyFilter(false)
            currentScreen = Screen.PURCHASE
          },
          icon = { Icon(Icons.Default.ShoppingCart, contentDescription = "Purchase") },
          label = { Text("Purchase", fontSize = 10.sp, maxLines = 1, fontWeight = if (currentScreen == Screen.PURCHASE) FontWeight.Bold else FontWeight.Normal) },
          colors = NavigationBarItemDefaults.colors(
            indicatorColor = FigmaSoftTeal,
            selectedIconColor = FigmaTeal,
            selectedTextColor = FigmaTeal,
            unselectedIconColor = FigmaMuted,
            unselectedTextColor = FigmaMuted
          )
        )
        NavigationBarItem(
          selected = currentScreen == Screen.LEDGER,
          onClick = {
            clearLedgerSelection()
            currentScreen = Screen.LEDGER
          },
          icon = { Icon(Icons.Default.AccountBalanceWallet, contentDescription = "Ledger") },
          label = { Text("Ledger", fontSize = 10.sp, maxLines = 1, fontWeight = if (currentScreen == Screen.LEDGER) FontWeight.Bold else FontWeight.Normal) },
          colors = NavigationBarItemDefaults.colors(
            indicatorColor = FigmaSoftTeal,
            selectedIconColor = FigmaTeal,
            selectedTextColor = FigmaTeal,
            unselectedIconColor = FigmaMuted,
            unselectedTextColor = FigmaMuted
          )
        )
        NavigationBarItem(
          selected = currentScreen in listOf(Screen.REPORTS, Screen.MORE, Screen.PRODUCTS, Screen.SUPPLIERS, Screen.CUSTOMERS, Screen.EXPENSES, Screen.PAYMENT_REMINDERS, Screen.NOTES_REFUNDS_AUDIT),
          onClick = { currentScreen = Screen.MORE },
          icon = { Icon(Icons.Default.Assessment, contentDescription = "More") },
          label = { Text("More", fontSize = 10.sp, maxLines = 1, fontWeight = if (currentScreen in listOf(Screen.REPORTS, Screen.MORE, Screen.PRODUCTS, Screen.SUPPLIERS, Screen.CUSTOMERS, Screen.EXPENSES, Screen.PAYMENT_REMINDERS, Screen.NOTES_REFUNDS_AUDIT)) FontWeight.Bold else FontWeight.Normal) },
          colors = NavigationBarItemDefaults.colors(
            indicatorColor = FigmaSoftTeal,
            selectedIconColor = FigmaTeal,
            selectedTextColor = FigmaTeal,
            unselectedIconColor = FigmaMuted,
            unselectedTextColor = FigmaMuted
          )
        )
      }
    },
    modifier = Modifier.fillMaxSize()
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(FigmaBackground)
        .padding(innerPadding)
    ) {
      when (currentScreen) {
        Screen.DASHBOARD -> DashboardScreen(
          viewModel = dashboardViewModel,
          onNavigate = {
            if (it == Screen.PAYMENT_REMINDERS) {
              paymentReminderViewModel.onToggleOverdueOnly(false)
            }
            currentScreen = it
          },
          onQuickAddProduct = {
            productViewModel.openAddDialog()
            currentScreen = Screen.PRODUCTS
          },
          onQuickAddCustomer = {
            customerViewModel.openAddDialog()
            currentScreen = Screen.CUSTOMERS
          },
          onQuickAddSupplier = {
            supplierViewModel.openAddDialog()
            currentScreen = Screen.SUPPLIERS
          },
          onOpenLowStockAlert = {
            inventoryViewModel.setSelectedTab(0)
            inventoryViewModel.setAlertFilter(StockAlertFilter.LOW_STOCK)
            currentScreen = Screen.STOCK
          },
          onOpenExpiringSoonAlert = {
            inventoryViewModel.setSelectedTab(0)
            inventoryViewModel.setAlertFilter(StockAlertFilter.EXPIRING_SOON)
            currentScreen = Screen.STOCK
          },
          onOpenExpiredStockAlert = {
            inventoryViewModel.setSelectedTab(0)
            inventoryViewModel.setAlertFilter(StockAlertFilter.EXPIRED)
            currentScreen = Screen.STOCK
          },
          onOpenOverdueCustomersAlert = {
            paymentReminderViewModel.onToggleOutstandingOnly(true)
            paymentReminderViewModel.onToggleOverdueOnly(true)
            currentScreen = Screen.PAYMENT_REMINDERS
          },
          onOpenOverdueSuppliersAlert = {
            purchaseViewModel.setOverdueOnlyFilter(true)
            currentScreen = Screen.PURCHASE
          }
        )
        Screen.PRODUCTS -> ProductListScreen(viewModel = productViewModel)
        Screen.CUSTOMERS -> CustomerListScreen(
          viewModel = customerViewModel,
          onViewCustomerStatement = { customer ->
            clearLedgerSelection()
            selectedLedgerCustomerId = customer.id
            selectedLedgerCustomerName = customer.shopName
            ledgerReturnScreen = Screen.CUSTOMERS
            currentScreen = Screen.LEDGER
          }
        )
        Screen.SUPPLIERS -> SupplierListScreen(
          viewModel = supplierViewModel,
          onViewSupplierStatement = { supplier ->
            clearLedgerSelection()
            selectedLedgerSupplierId = supplier.id
            selectedLedgerSupplierName = supplier.name
            ledgerReturnScreen = Screen.SUPPLIERS
            currentScreen = Screen.LEDGER
          }
        )
        Screen.PAYMENT_REMINDERS -> PaymentReminderDashboardScreen(
          viewModel = paymentReminderViewModel,
          showPendingConfirmationDialog = false,
          onViewCustomerLedger = { customer ->
            clearLedgerSelection()
            selectedLedgerCustomerId = customer.id
            selectedLedgerCustomerName = customer.shopName
            ledgerReturnScreen = Screen.PAYMENT_REMINDERS
            currentScreen = Screen.LEDGER
          }
        )
        Screen.NOTES_REFUNDS_AUDIT -> CreditDebitNotesAuditScreen(viewModel = financeLifecycleViewModel)
        Screen.LEDGER -> SubledgerScreen(
          subledgerRepository = subledgerRepo,
          filteredCustomerId = selectedLedgerCustomerId,
          filteredCustomerName = selectedLedgerCustomerName,
          onClearCustomerFilter = { clearLedgerSelection() },
          filteredSupplierId = selectedLedgerSupplierId,
          filteredSupplierName = selectedLedgerSupplierName,
          onClearSupplierFilter = { clearLedgerSelection() },
          customerNamesById = customerNamesMap,
          supplierNamesById = supplierNamesMap,
          salesViewModel = salesViewModel,
          purchaseViewModel = purchaseViewModel,
          financeViewModel = financeLifecycleViewModel,
          onOpenNotesAndAudit = { currentScreen = Screen.NOTES_REFUNDS_AUDIT }
        )
        Screen.SETTINGS -> SettingsScreen(
          viewModel = settingsViewModel,
          cloudSyncViewModel = cloudSyncViewModel,
          onSignOut = onSignOut
        )
        Screen.MORE -> MoreScreen(onNavigate = {
          if (it == Screen.LEDGER) {
            clearLedgerSelection()
          }
          currentScreen = it
        })
        Screen.STOCK -> InventoryStockScreen(
          viewModel = inventoryViewModel,
          onNavigateToPurchase = { currentScreen = Screen.PURCHASE }
        )
        Screen.SALES -> SalesBillingScreen(viewModel = salesViewModel)
        Screen.PURCHASE -> PurchaseManagementScreen(viewModel = purchaseViewModel)
        Screen.EXPENSES -> ExpensesScreen(viewModel = expenseViewModel)
        Screen.REPORTS -> ReportsAnalyticsScreen(viewModel = reportsViewModel)
      }
    }
  }

  // Global process-death recovery prompt: surfaces even if OS kills app during WhatsApp switch and restarts at Dashboard
  globalPendingConfirmation?.let { pending ->
    val customerName = customerShopNamesById[pending.customerId] ?: "Customer #${pending.customerId}"
    ReminderSendConfirmationDialog(
      customerName = customerName,
      reminder = pending,
      onConfirmSent = { paymentReminderViewModel.confirmPendingReminderSent(pending.id) },
      onNotSent = { paymentReminderViewModel.markPendingReminderNotSent(pending.id) },
      onFailed = { paymentReminderViewModel.markPendingReminderFailed(pending.id) }
    )
  }
}
