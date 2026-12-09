package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SupplierRepository
import com.example.data.sync.CloudSyncSafetyGate
import com.example.data.sync.IceTrackSyncDatabase
import com.example.domain.model.AuditOperationType
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.session.SessionMutationGate
import com.example.ui.screens.ProductListScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.ProductViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase1PersistenceAndCategoryTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun fileBackedDatabases_enforceWalMode_passIntegrity_andBackupV5RoundtripWorks() = runBlocking {
    val testUid = "uid_phase1_wal_test"
    val bizDb = IceTrackDatabase.openForUid(context, testUid)
    val syncDb = IceTrackSyncDatabase.openForUid(context, testUid)
    try {
      assertTrue(CloudSyncSafetyGate.isPhase1SyncPaused)

      val bizReport = DatabaseIntegrityManager.verifyIntegrity(bizDb.openHelper.writableDatabase)
      assertTrue(bizReport.isHealthy)
      assertTrue("Expected WAL active, got ${bizReport.journalMode}", bizReport.isWalActive)

      val syncReport = DatabaseIntegrityManager.verifyIntegrity(syncDb.openHelper.writableDatabase)
      assertTrue(syncReport.isHealthy)
      assertTrue("Expected Sync DB WAL active, got ${syncReport.journalMode}", syncReport.isWalActive)

      val productRepo = ProductRepository(bizDb)
      productRepo.saveProductWithUnit(
        Product(name = "Mango Dolly", sku = "MD-01", category = "Sticks/Bars", defaultPurchasePricePaise = 800L, defaultSellingPricePaise = 1200L, minStockLevelPieces = 10),
        piecesPerBox = 20,
        boxesPerCarton = 4
      )

      val exportedJson = BackupRestoreService.exportDatabaseFromDatabase(bizDb)
      val validation = BackupRestoreService.validateBackupJson(exportedJson)
      assertTrue(validation.isValid)
      assertEquals(6, validation.schemaVersion)
      assertEquals(1, validation.productCount)

      val restored = BackupRestoreService.restoreDatabaseFromJson(
        db = bizDb,
        jsonString = exportedJson,
        reason = "Phase1 roundtrip test"
      )
      assertTrue(restored.isValid)
      assertEquals(1, bizDb.productDao().getAllIncludingArchivedSync().size)
    } finally {
      IceTrackDatabase.closeForUid(testUid)
      IceTrackSyncDatabase.closeForUid(testUid)
      context.deleteDatabase(DatabaseIntegrityManager.uidBusinessDbName(testUid))
      context.deleteDatabase(DatabaseIntegrityManager.uidSyncDbName(testUid))
    }
  }

  @Test
  fun expenseSoftDeletesAndCreditLimitOverrides_createTransactionalFinancialAuditLogs() = runBlocking {
    val gate = SessionMutationGate()
    var commitCount = 0
    val collectJob = launch {
      gate.localDataMutations.collect { commitCount++ }
    }

    val productRepo = ProductRepository(db, gate)
    val supplierRepo = SupplierRepository(db, gate)
    val customerRepo = CustomerRepository(db, gate)
    val purchaseRepo = PurchaseRepository(db, gate)
    val salesRepo = SalesRepository(db, gate)
    val expenseRepo = ExpenseRepository(db, gate)
    val lifecycleRepo = InvoiceLifecycleRepository(db, gate)

    val now = System.currentTimeMillis()
    val prodId = productRepo.saveProductWithUnit(
      Product(name = "Choco Cone", sku = "CC-01", category = "Cones", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 5),
      10, 5
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Sup Credit", contactPerson = "", phoneNumber = "", address = "", creditLimitPaise = 5000L)
    )
    val custId = customerRepo.saveCustomer(
      Customer(shopName = "Shop Credit", ownerName = "", phoneNumber = "", address = "", creditLimitPaise = 5000L, paymentTermsDays = 7)
    )

    // Supplier credit limit override -> ₹100 > ₹50 limit
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-OVR-1",
      invoiceDate = now - 20 * dayMs,
      dueDate = now - 5 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B1", expiryDate = now + 90 * dayMs, quantityPieces = 10, costPerPiecePaise = 1000L, lineTotalPaise = 10000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "",
      allowCreditLimitOverride = true
    )
    assertTrue(purId > 0L)

    // Customer credit limit override on sale (and also overdue date check) -> ₹100 > ₹50 limit
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-OVR-1",
      invoiceDate = now - 15 * dayMs,
      dueDate = now - 3 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(productId = prodId, quantityPieces = 5, unitPricePaise = 2000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "",
      allowCreditLimitOverride = true
    )
    assertTrue(saleId > 0L)

    // Overdue summary detects INV-OVR-1
    val overdue = salesRepo.getOverdueSummaryForCustomerSync(custId, asOfDate = now)
    assertTrue(overdue.hasOverdueInvoices)
    assertEquals(1, overdue.overdueCount)
    assertEquals(10000L, overdue.totalOverdueBalancePaise)

    // Edit sale with higher qty & credit limit override -> creates audit log
    val invBeforeEdit = db.salesInvoiceDao().getById(saleId)!!
    lifecycleRepo.editSalesInvoice(
      InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = saleId,
        expectedRevisionVersion = invBeforeEdit.revisionVersion,
        customerId = custId,
        partyNameSnapshot = "Shop Credit",
        partyPhoneSnapshot = "",
        partyAddressSnapshot = "",
        invoiceDate = invBeforeEdit.invoiceDate,
        dueDate = invBeforeEdit.dueDate,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 0L,
        paymentMethod = null,
        notes = "",
        lines = listOf(InvoiceLifecycleRepository.EditSalesLineRequest(productId = prodId, quantityPieces = 6, unitPricePaise = 2000L, unitType = UnitType.PIECE)),
        allowCreditLimitOverride = true,
        reason = "Increase qty override test"
      )
    )

    // Expense record & softDelete -> audit logs
    val expId = expenseRepo.recordExpense(ExpenseCategory.VEHICLE_FUEL, 2500L, now, PaymentMethod.CASH, "FUEL-1", "Van diesel")
    expenseRepo.softDelete(expId)
    productRepo.softDelete(prodId)
    supplierRepo.softDelete(supId)
    customerRepo.softDelete(custId)

    // Non-notifying mutation should not increment commitCount
    val countBeforeSilent = commitCount
    gate.withGuardedMutation(notifyCommit = false) { "sync meta write" }
    ShadowLooper.idleMainLooper()
    assertEquals(countBeforeSilent, commitCount)
    assertTrue(commitCount >= 8)

    val logs = db.financialAuditLogDao().getAllSync()
    assertTrue(logs.any { it.entityType == "PURCHASE_INVOICE" && it.operationType == AuditOperationType.FINANCIAL_ADJUSTMENT && it.reason.contains("override", ignoreCase = true) })
    assertTrue(logs.any { it.entityType == "SALES_INVOICE" && it.operationType == AuditOperationType.FINANCIAL_ADJUSTMENT && it.reason.contains("override", ignoreCase = true) })
    assertTrue(logs.any { it.entityType == "SALES_INVOICE" && it.reason.contains("override on edit", ignoreCase = true) })
    assertTrue(logs.count { it.entityType == "EXPENSE" && it.operationType == AuditOperationType.FINANCIAL_ADJUSTMENT } == 2)
    assertTrue(logs.any { it.entityType == "PRODUCT" && it.entityId == prodId })
    assertTrue(logs.any { it.entityType == "SUPPLIER" && it.entityId == supId })
    assertTrue(logs.any { it.entityType == "CUSTOMER" && it.entityId == custId })

    collectJob.cancel()
  }

  @Test
  fun productCategory_defaultsEmpty_requiresSelection_supportsCustom_andDistinguishesEmptyFilter() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val vm = ProductViewModel(productRepo, supplierRepo)

    // New product defaults to empty category
    vm.openAddDialog()
    assertEquals("", vm.formState.value.category)

    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          ProductListScreen(viewModel = vm)
        }
      }
    }
    ShadowLooper.idleMainLooper()
    composeTestRule.waitForIdle()

    // Empty catalog initially
    composeTestRule.onNodeWithText("No Products in Catalog").assertIsDisplayed()

    // Try saving without category -> blocked with validation message
    composeTestRule.onNodeWithTag("add_product_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_name_input").performScrollTo().performTextInput("Kesar Pista")
    composeTestRule.onNodeWithTag("product_sku_input").performScrollTo().performTextInput("KP-01")
    composeTestRule.onNodeWithTag("product_cost_input").performScrollTo().performTextInput("15")
    composeTestRule.onNodeWithTag("product_price_input").performScrollTo().performTextInput("25")
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_form_error").assertIsDisplayed()
    assertTrue(runBlocking { productRepo.allActiveProducts.first().isEmpty() })

    // Choose Custom category -> enter "Sundaes" -> save succeeds
    composeTestRule.onNodeWithTag("product_category_custom_chip").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("product_category_custom_input").performScrollTo().performTextInput("Sundaes")
    composeTestRule.onNodeWithTag("save_product_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { productRepo.allActiveProducts.first().size == 1 } &&
        vm.filterCategories.value.contains("Sundaes")
    }
    val saved = runBlocking { productRepo.allActiveProducts.first().first() }
    assertEquals("Sundaes", saved.category)
    assertTrue(vm.filterCategories.value.contains("Sundaes"))

    // Search mismatch shows "No Matching Products" + "Clear Filters" instead of "No Products in Catalog"
    composeTestRule.onNodeWithTag("product_search_input").performTextInput("NON_EXISTENT_XYZ")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("No Matching Products").assertIsDisplayed()
    composeTestRule.onNodeWithTag("clear_product_filters_btn").performClick()
    composeTestRule.waitForIdle()
    assertFalse(vm.searchQuery.value.isNotEmpty())
    composeTestRule.onNodeWithText("Kesar Pista").assertIsDisplayed()
  }
}
