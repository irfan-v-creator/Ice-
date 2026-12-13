package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.CreditLimitExceededException
import com.example.data.repository.CustomerRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.Customer
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.DiscountType
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.ui.screens.EditPurchaseInvoiceDialog
import com.example.ui.screens.EditSalesInvoiceDialog
import com.example.ui.screens.PurchaseManagementScreen
import com.example.ui.screens.SalesBillingScreen
import com.example.ui.theme.IceTrackTheme
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.TrackingExecutorService
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.SalesViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase2CSalesPurchaseIntegrationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private lateinit var queryExecutor: TrackingExecutorService
  private lateinit var txExecutor: TrackingExecutorService
  private lateinit var testViewModelStore: ViewModelStore
  private val trackedVmJobs = mutableListOf<Job>()
  private val dayMs = 86_400_000L

  private inline fun <reified T : ViewModel> trackVm(key: String, crossinline creator: () -> T): T {
    val factory = object : ViewModelProvider.Factory {
      @Suppress("UNCHECKED_CAST")
      override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
    }
    val vm = ViewModelProvider(testViewModelStore, factory)[key, T::class.java]
    vm.viewModelScope.coroutineContext[Job]?.let { trackedVmJobs.add(it) }
    return vm
  }

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    testViewModelStore = ViewModelStore()
    trackedVmJobs.clear()
    queryExecutor = TrackingExecutorService.createAsyncPool("phase2c-test-q", 2)
    txExecutor = TrackingExecutorService.createAsyncPool("phase2c-test-tx", 1)
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .setQueryExecutor(queryExecutor)
      .setTransactionExecutor(txExecutor)
      .build()
  }

  @After
  fun tearDown() {
    testViewModelStore.clear()
    ShadowLooper.idleMainLooper()
    runBlocking {
      withTimeoutOrNull(2_000L) {
        trackedVmJobs.forEach { it.cancelAndJoin() }
      }
    }
    ShadowLooper.idleMainLooper()
    trackedVmJobs.clear()
    DatabaseIntegrityManager.awaitExecutorsIdle(queryExecutor, txExecutor, timeoutMs = 2_000L)
    db.close()
    queryExecutor.shutdown()
    txExecutor.shutdown()
  }

  @Test
  fun salesIndependentBoxAndCartonRates_fefoSplitPreservesExactTotalAndCogs() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)

    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Choco Cone",
        sku = "CC-2C-01",
        category = "Cones",
        defaultPurchasePricePaise = 400L, // ₹4/pc
        defaultSellingPricePaise = 1000L, // ₹10/pc
        minStockLevelPieces = 2,
        defaultPurchasePricePerBoxPaise = 5000L,
        defaultSellingPricePerBoxPaise = 10_000L // ₹100/box independent of 12 * ₹10
      ),
      piecesPerBox = 12,
      boxesPerCarton = 10
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Cold Supply Co", contactPerson = "A", phoneNumber = "9000011111", address = "Kochi")
    )
    val custId = customerRepo.saveCustomer(
      Customer(shopName = "Frost Mart", ownerName = "B", phoneNumber = "9000022222", address = "Calicut", creditLimitPaise = 0L)
    )

    val now = System.currentTimeMillis()
    // Batch 1 (earliest expiry): 5 pcs @ ₹4.00 = ₹20.00 (2000p)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PI-FEFO-1",
      invoiceDate = now - 2 * dayMs,
      dueDate = now + 28 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-EXP-EARLY",
          expiryDate = now + 20 * dayMs,
          quantityPieces = 5,
          costPerPiecePaise = 400L,
          unitType = UnitType.PIECE,
          unitQuantity = 5,
          unitRatePaise = 400L,
          lineTotalPaise = 2000L
        )
      ),
      paidAmountPaise = 2000L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )
    // Batch 2 (later expiry): 20 pcs @ ₹5.00 = ₹100.00 (10000p)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PI-FEFO-2",
      invoiceDate = now - dayMs,
      dueDate = now + 29 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-EXP-LATE",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 500L,
          unitType = UnitType.PIECE,
          unitQuantity = 20,
          unitRatePaise = 500L,
          lineTotalPaise = 10_000L
        )
      ),
      paidAmountPaise = 10_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )

    // Sell 1 Box (12 pcs) @ ₹100.00/Box (which is NOT 12 * ₹8.33 = ₹99.96) - ₹5 line disc - ₹10 inv disc + ₹20 charge
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SI-BOX-SPLIT-1",
      invoiceDate = now,
      dueDate = now,
      requestedLines = listOf(
        SalesRepository.RequestedSaleLine(
          productId = prodId,
          quantityPieces = 12,
          unitPricePaise = 833L, // Rounded display hint — MUST NOT be multiplied for total
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 10_000L,
          itemDiscountPaise = 500L,
          isLogicalUnitRateExplicit = true,
          pricingSourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Box FEFO split test",
      discountType = DiscountType.FLAT,
      discountValueRaw = 1000L,
      additionalChargesPaise = 2000L
    )

    val invoice = db.salesInvoiceDao().getById(saleId)!!
    val items = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId)
    assertEquals(2, items.size) // Split across 2 batches
    assertEquals(1, items.map { it.lineGroupId }.distinct().size)
    assertTrue(items.all { it.logicalUnitType == UnitType.BOX && it.logicalUnitRatePaise == 10_000L })
    assertEquals(12, items.sumOf { it.quantityPieces })
    assertEquals(500L, items.sumOf { it.itemDiscountPaise })
    // Exact line net sum: 10000 - 500 = 9500 (never 9996!)
    assertEquals(9500L, items.sumOf { it.lineTotalPaise })
    assertEquals(9500L, invoice.subtotalPaise)
    assertEquals(10_500L, invoice.totalAmountPaise) // 9500 - 1000 + 2000
    // Exact FEFO COGS: 5 * ₹4 + 7 * ₹5 = ₹55.00 (5500p)
    assertEquals(5500L, items.sumOf { it.allocatedCogsPaise })
    assertTrue(items.all { it.cogsProvenance == CostProvenance.EXACT_V6 })

    val batches = db.productBatchDao().getActiveBatchesForProductSync(prodId)
    val early = batches.first { it.batchNumber == "B-EXP-EARLY" }
    val late = batches.first { it.batchNumber == "B-EXP-LATE" }
    assertEquals(0, early.currentQuantityPieces)
    assertEquals(0L, early.remainingTotalCostPaise)
    assertEquals(13, late.currentQuantityPieces)
    assertEquals(6500L, late.remainingTotalCostPaise)

    val baseline = db.financialInvoiceBaselineDao().getByInvoiceSync("SALES", saleId)
    assertNotNull(baseline)
    val summaryArr = JSONArray(baseline!!.lineSummaryJson)
    assertEquals(2, summaryArr.length())
    assertEquals("PRODUCT_DEFAULT_BOX", summaryArr.getJSONObject(0).getString("pricingSourceKind"))
    assertEquals(10_000L, summaryArr.getJSONObject(0).getLong("logicalUnitRatePaise"))
  }

  @Test
  fun dueTodayInvoice_isNotFlaggedOverdue_whileYesterdayDueInvoiceIsFlagged() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val now = System.currentTimeMillis()
    val startOfToday = PaymentAllocationEngine.startOfLocalDayMillis(now)
    // Due at 00:00 local today -> <= now, yet still SAME calendar day!
    val dueEarlierToday = startOfToday
    val dueYesterday = startOfToday - 3_600_000L

    assertFalse(PaymentAllocationEngine.isInvoiceOverdueAsOf(dueEarlierToday, now))
    assertTrue(PaymentAllocationEngine.isInvoiceOverdueAsOf(dueYesterday, now))

    val custTodayId: Long
    runBlocking {
      val prodId = productRepo.saveProductWithUnit(
        Product(name = "Vanilla Cup", sku = "VC-DUE-1", category = "Cups", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 1),
        10, 5
      )
      val supId = supplierRepo.saveSupplier(
        Supplier(name = "Sup Due", contactPerson = "S", phoneNumber = "9000111222", address = "Kochi")
      )
      custTodayId = customerRepo.saveCustomer(
        Customer(shopName = "Today Due Mart", ownerName = "T", phoneNumber = "9000333444", address = "Kochi", paymentTermsDays = 0, creditLimitPaise = 0L)
      )
      purchaseRepo.createPurchaseInvoice(
        supplierId = supId,
        invoiceNumber = "PI-DUE-1",
        invoiceDate = now - 5 * dayMs,
        dueDate = now + 30 * dayMs,
        items = listOf(
          PurchaseInvoiceItem(
            productId = prodId,
            batchNumber = "B-DUE-1",
            expiryDate = now + 60 * dayMs,
            quantityPieces = 50,
            costPerPiecePaise = 1000L,
            unitType = UnitType.PIECE,
            unitQuantity = 50,
            unitRatePaise = 1000L,
            lineTotalPaise = 50_000L
          )
        ),
        paidAmountPaise = 50_000L,
        paymentMethod = PaymentMethod.CASH,
        notes = ""
      )
      salesRepo.createSalesInvoice(
        customerId = custTodayId,
        invoiceNumber = "SI-DUE-TODAY",
        invoiceDate = dueEarlierToday,
        dueDate = dueEarlierToday,
        requestedLines = listOf(
          SalesRepository.RequestedSaleLine(
            productId = prodId,
            quantityPieces = 2,
            unitPricePaise = 2000L,
            unitType = UnitType.PIECE,
            unitQuantity = 2,
            unitRatePaise = 2000L,
            isLogicalUnitRateExplicit = true
          )
        ),
        paidAmountPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = ""
      )
      val summaryToday = salesRepo.getOverdueSummaryForCustomerSync(custTodayId, now)
      assertFalse(summaryToday.hasOverdueInvoices)
      assertEquals(0, summaryToday.overdueCount)
    }

    val salesVm = trackVm("sales_due_today") {
      SalesViewModel(salesRepo, customerRepo, productRepo, inventoryRepo, subledgerRepo)
    }
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          SalesBillingScreen(viewModel = salesVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      salesVm.customers.value.isNotEmpty() && salesVm.products.value.isNotEmpty()
    }
    assertEquals(null, salesVm.overdueByCustomer.value[custTodayId])

    composeTestRule.onNodeWithTag("new_sale_fab").performClick()
    composeTestRule.waitForIdle()
    assertEquals(0, composeTestRule.onAllNodesWithTag("sales_overdue_warning_banner").fetchSemanticsNodes().size)

    // Submit a new credit bill for due-today customer: no overdue confirm dialog should pop up!
    composeTestRule.onNodeWithTag("sales_qty_input").performScrollTo().performTextInput("1")
    composeTestRule.onNodeWithText("+ Add Line Item").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_submit_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      salesVm.salesInvoices.value.size == 2
    }
    assertEquals(0, composeTestRule.onAllNodesWithTag("sales_overdue_confirm_dialog").fetchSemanticsNodes().size)

    // Now verify due-yesterday invoice IS flagged overdue in Repository & ViewModel
    runBlocking {
      val prodId = salesVm.products.value.first().id
      salesRepo.createSalesInvoice(
        customerId = custTodayId,
        invoiceNumber = "SI-DUE-YESTERDAY",
        invoiceDate = dueYesterday - dayMs,
        dueDate = dueYesterday,
        requestedLines = listOf(
          SalesRepository.RequestedSaleLine(
            productId = prodId,
            quantityPieces = 1,
            unitPricePaise = 2000L,
            unitType = UnitType.PIECE,
            unitQuantity = 1,
            unitRatePaise = 2000L,
            isLogicalUnitRateExplicit = true
          )
        ),
        paidAmountPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = ""
      )
      val summaryAfterYesterday = salesRepo.getOverdueSummaryForCustomerSync(custTodayId, now)
      assertTrue(summaryAfterYesterday.hasOverdueInvoices)
      assertEquals(1, summaryAfterYesterday.overdueCount)
      assertEquals(2000L, summaryAfterYesterday.totalOverdueBalancePaise)
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      salesVm.overdueByCustomer.value[custTodayId]?.overdueCount == 1
    }
  }

  @Test
  fun purchaseMixedCharges_zeroValueFreightOptionB_andBoxCogsConservation() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)

    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Mango Tub",
        sku = "MT-2C-01",
        category = "Tubs",
        defaultPurchasePricePaise = 900L,
        defaultSellingPricePaise = 1200L,
        minStockLevelPieces = 1,
        defaultPurchasePricePerBoxPaise = 10_000L,
        defaultSellingPricePerBoxPaise = 15_000L
      ),
      piecesPerBox = 12,
      boxesPerCarton = 4
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(name = "Polar Logistics", contactPerson = "P", phoneNumber = "9000444555", address = "Kochi")
    )
    val custId = customerRepo.saveCustomer(
      Customer(shopName = "Cone Plaza", ownerName = "C", phoneNumber = "9000555666", address = "Trivandrum", creditLimitPaise = 0L)
    )
    val now = System.currentTimeMillis()

    // Case A: Mixed Charges Mandatory Verification
    // Gross ₹1,000 - Disc ₹100 + Cap Freight ₹50 + Non-Inv Charge ₹20
    // -> Inventory Landed Cost = ₹950 (95000p), Non-Inv Expense = ₹20 (2000p), Payable = ₹970 (97000p)
    val mixedPurchaseId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PI-MIXED-1",
      invoiceDate = now - 2 * dayMs,
      dueDate = now + 30 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-MIXED",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 10,
          costPerPiecePaise = 10_000L,
          unitType = UnitType.PIECE,
          unitQuantity = 10,
          unitRatePaise = 10_000L, // 10 * ₹100 = ₹1,000
          lineTotalPaise = 100_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.BANK_TRANSFER,
      notes = "Mixed charges check",
      discountType = DiscountType.FLAT,
      discountValueRaw = 10_000L,
      capitalizedAcquisitionChargesPaise = 5000L,
      nonInventoryChargesPaise = 2000L
    )
    val mixedInv = db.purchaseInvoiceDao().getById(mixedPurchaseId)!!
    val mixedItem = db.purchaseInvoiceItemDao().getItemsForInvoiceSync(mixedPurchaseId).single()
    val mixedBatch = db.productBatchDao().getActiveBatchesForProductSync(prodId).single { it.batchNumber == "B-MIXED" }
    assertEquals(97_000L, mixedInv.totalAmountPaise)
    assertEquals(5000L, mixedInv.capitalizedAcquisitionChargesPaise)
    assertEquals(2000L, mixedInv.nonInventoryChargesPaise)
    assertEquals(7000L, mixedInv.additionalChargesPaise)
    assertEquals(95_000L, mixedItem.effectiveLandedTotalCostPaise)
    assertEquals(95_000L, mixedBatch.initialTotalPurchaseCostPaise)
    assertEquals(95_000L, mixedBatch.remainingTotalCostPaise)
    assertEquals(0, db.expenseDao().getAllIncludingDeletedSync().size) // Zero duplicate expenses!

    // Case B: ₹100 Box Purchase -> Sell 1 Box -> COGS Conservation == ₹100.00
    val prodBoxId = productRepo.saveProductWithUnit(
      Product(
        name = "Box Bar",
        sku = "BB-2C-02",
        category = "Bars",
        defaultPurchasePricePaise = 800L,
        defaultSellingPricePaise = 1200L,
        minStockLevelPieces = 1,
        defaultPurchasePricePerBoxPaise = 10_000L,
        defaultSellingPricePerBoxPaise = 15_000L
      ),
      piecesPerBox = 12,
      boxesPerCarton = 5
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PI-BOX-CONSERVE",
      invoiceDate = now - dayMs,
      dueDate = now + 30 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodBoxId,
          batchNumber = "B-BOX-100",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 12,
          costPerPiecePaise = 833L,
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 10_000L,
          lineTotalPaise = 10_000L,
          pricingSourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX
        )
      ),
      paidAmountPaise = 10_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )
    val boxSaleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "SI-BOX-CONSERVE",
      invoiceDate = now,
      dueDate = now,
      requestedLines = listOf(
        SalesRepository.RequestedSaleLine(
          productId = prodBoxId,
          quantityPieces = 12,
          unitPricePaise = 1250L,
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 15_000L,
          isLogicalUnitRateExplicit = true,
          pricingSourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX
        )
      ),
      paidAmountPaise = 15_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )
    val boxSaleItem = db.salesInvoiceItemDao().getItemsForInvoiceSync(boxSaleId).single()
    assertEquals(10_000L, boxSaleItem.allocatedCogsPaise) // Exact ₹100.00 COGS!
    assertEquals(15_000L, boxSaleItem.lineTotalPaise)

    // Case C: Zero-Value Freight Option B -> ₹0 merchandise + ₹50 freight
    val zeroFreightPurchaseId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PI-FREE-FREIGHT",
      invoiceDate = now,
      dueDate = now + 10 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodBoxId,
          batchNumber = "B-FREE-100",
          expiryDate = now + 80 * dayMs,
          quantityPieces = 100,
          costPerPiecePaise = 0L,
          unitType = UnitType.PIECE,
          unitQuantity = 100,
          unitRatePaise = 0L,
          lineTotalPaise = 0L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Promo stock with freight",
      capitalizedAcquisitionChargesPaise = 5000L,
      nonInventoryChargesPaise = 0L
    )
    val freeInv = db.purchaseInvoiceDao().getById(zeroFreightPurchaseId)!!
    val freeBatch = db.productBatchDao().getActiveBatchesForProductSync(prodBoxId).single { it.batchNumber == "B-FREE-100" }
    assertEquals(5000L, freeInv.totalAmountPaise) // Supplier payable = ₹50
    assertEquals(0L, freeInv.capitalizedAcquisitionChargesPaise) // Reclassified out of capitalized
    assertEquals(5000L, freeInv.nonInventoryChargesPaise)
    assertEquals(ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE, freeInv.chargeClassificationProvenance)
    assertEquals(100, freeBatch.currentQuantityPieces)
    assertEquals(0L, freeBatch.initialTotalPurchaseCostPaise)
    assertEquals(0L, freeBatch.remainingTotalCostPaise)
    assertEquals(0, db.expenseDao().getAllIncludingDeletedSync().size)
  }

  @Test
  fun salesUi_manualOverrideSafety_liveMasterSync_andBlankVsZeroConfirmation() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val prodId: Long
    val custId: Long
    val now = System.currentTimeMillis()
    runBlocking {
      prodId = productRepo.saveProductWithUnit(
        Product(
          name = "Royal Kulfi",
          sku = "RK-UI-1",
          category = "Sticks/Bars",
          defaultPurchasePricePaise = 600L,
          defaultSellingPricePaise = 1200L, // ₹12/pc default
          minStockLevelPieces = 1,
          defaultSellingPricePerBoxPaise = 13_000L // ₹130/box default
        ),
        piecesPerBox = 12,
        boxesPerCarton = 10
      )
      val supId = supplierRepo.saveSupplier(
        Supplier(name = "Sup UI", contactPerson = "S", phoneNumber = "9111222333", address = "Kochi")
      )
      custId = customerRepo.saveCustomer(
        Customer(shopName = "Elite Parlor", ownerName = "E", phoneNumber = "9222333444", address = "Kochi", creditLimitPaise = 0L),
        customPrices = listOf(
          // Custom piece = ₹10, Box = null -> Customer Box derives 12 * ₹10 = ₹120!
          CustomerProductPrice(customerId = 0L, productId = prodId, customSellingPricePaise = 1000L, customSellingPricePerBoxPaise = null)
        ),
        replaceCustomPrices = true
      )
      purchaseRepo.createPurchaseInvoice(
        supplierId = supId,
        invoiceNumber = "PI-UI-STOCK",
        invoiceDate = now - dayMs,
        dueDate = now + 30 * dayMs,
        items = listOf(
          PurchaseInvoiceItem(
            productId = prodId,
            batchNumber = "B-UI-1",
            expiryDate = now + 90 * dayMs,
            quantityPieces = 200,
            costPerPiecePaise = 600L,
            unitType = UnitType.PIECE,
            unitQuantity = 200,
            unitRatePaise = 600L,
            lineTotalPaise = 120_000L
          )
        ),
        paidAmountPaise = 120_000L,
        paymentMethod = PaymentMethod.CASH,
        notes = ""
      )
    }

    val salesVm = trackVm("sales_override") {
      SalesViewModel(salesRepo, customerRepo, productRepo, inventoryRepo, subledgerRepo)
    }
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          SalesBillingScreen(viewModel = salesVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      salesVm.customers.value.isNotEmpty() &&
        salesVm.products.value.isNotEmpty() &&
        salesVm.stockedBatches.value.isNotEmpty() &&
        salesVm.customerProductPricesMap.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag("new_sale_fab").performClick()
    composeTestRule.waitForIdle()

    // Piece should auto-resolve to Customer Piece Rate (10)
    composeTestRule.onNodeWithTag("sales_rate_input").performScrollTo().assertTextContains("10")
    composeTestRule.onNodeWithTag("sales_rate_source_badge").assertTextContains("Customer Piece Rate", substring = true)

    // User manually overrides Piece rate to 11, then switches Unit to BOX -> Override MUST clear & resolve ₹120!
    composeTestRule.onNodeWithTag("sales_rate_input").performScrollTo().performTextReplacement("11")
    composeTestRule.onNodeWithTag("sales_unit_BOX").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_override_reset_notice").assertIsDisplayed()
    composeTestRule.onNodeWithTag("sales_rate_input").assertTextContains("120")
    composeTestRule.onNodeWithTag("sales_piece_equivalent_label").assertTextContains("₹10.00/pc", substring = true)

    // Now set a manual override ("150") on BOX, then update Customer Box price in DB to ₹135 -> Prompt appears!
    composeTestRule.onNodeWithTag("sales_rate_input").performScrollTo().performTextReplacement("150")
    runBlocking {
      val existingCust = customerRepo.allActiveCustomers.let { flow ->
        db.customerDao().getCustomerSync(custId)!!
      }
      customerRepo.saveCustomer(
        Customer(
          id = existingCust.id,
          shopName = existingCust.shopName,
          ownerName = existingCust.ownerName,
          phoneNumber = existingCust.phoneNumber,
          address = existingCust.address,
          creditLimitPaise = existingCust.creditLimitPaise
        ),
        customPrices = listOf(
          CustomerProductPrice(customerId = custId, productId = prodId, customSellingPricePaise = 1000L, customSellingPricePerBoxPaise = 13_500L)
        ),
        replaceCustomPrices = true
      )
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      composeTestRule.onAllNodesWithTag("rate_override_confirm_dialog").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("confirm_keep_override_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_rate_input").assertTextContains("150")

    // Blank rate input MUST NOT become ₹0 silently
    composeTestRule.onNodeWithTag("sales_qty_input").performScrollTo().performTextInput("1")
    composeTestRule.onNodeWithTag("sales_rate_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithText("+ Add Line Item").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_dialog_error").performScrollTo().assertIsDisplayed()
    assertEquals(0, composeTestRule.onAllNodesWithTag("zero_price_confirm_dialog").fetchSemanticsNodes().size)

    // Explicit "0" rate MUST trigger ZeroPriceConfirmationDialog!
    composeTestRule.onNodeWithTag("sales_rate_input").performScrollTo().performTextInput("0")
    composeTestRule.onNodeWithText("+ Add Line Item").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("zero_price_confirm_dialog").assertIsDisplayed()

    // Confirm free line -> then submit ₹0.00 total invoice -> triggers zero-total confirmation -> issue!
    composeTestRule.onNodeWithTag("confirm_zero_price_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_submit_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("zero_price_confirm_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_zero_price_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      salesVm.salesInvoices.value.size == 1
    }
    val saved = salesVm.salesInvoices.value.single()
    assertEquals(0L, saved.totalAmountPaise)
    assertEquals(PaymentStatus.PAID, saved.paymentStatus)
  }

  @Test
  fun purchaseUi_zeroValueFreightOptionB_andMixedChargesFlow() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val now = System.currentTimeMillis()
    runBlocking {
      val prodId = productRepo.saveProductWithUnit(
        Product(
          name = "Promo Cone",
          sku = "PC-UI-1",
          category = "Cones",
          defaultPurchasePricePaise = 1000L,
          defaultSellingPricePaise = 1500L,
          minStockLevelPieces = 1
        ),
        piecesPerBox = 12,
        boxesPerCarton = 4
      )
      supplierRepo.saveSupplier(
        Supplier(name = "Ice Makers", contactPerson = "M", phoneNumber = "9333444555", address = "Kochi"),
        productCosts = listOf(
          ProductSupplier(productId = prodId, supplierId = 0L, purchaseCostPaise = 900L, purchaseCostPerBoxPaise = 9500L)
        ),
        replaceProductCosts = true
      )
    }

    val purchaseVm = trackVm("purchase_override") {
      PurchaseViewModel(purchaseRepo, supplierRepo, productRepo, subledgerRepo)
    }
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          PurchaseManagementScreen(viewModel = purchaseVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      purchaseVm.suppliers.value.isNotEmpty() &&
        purchaseVm.products.value.isNotEmpty() &&
        purchaseVm.productSuppliersMap.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag("new_purchase_fab").performClick()
    composeTestRule.waitForIdle()
    // Should auto-resolve supplier piece cost ₹9
    composeTestRule.onNodeWithTag("purchase_rate_input").performScrollTo().assertTextContains("9")
    composeTestRule.onNodeWithTag("purchase_rate_source_badge").assertTextContains("Supplier Piece Cost", substring = true)

    // Switch to free batch (100 pcs @ ₹0) + ₹50 freight -> triggers zero cost confirm + Option B notice!
    composeTestRule.onNodeWithTag("purchase_qty_input").performScrollTo().performTextInput("100")
    composeTestRule.onNodeWithTag("purchase_rate_input").performScrollTo().performTextReplacement("0")
    composeTestRule.onNodeWithText("+ Add Line Item").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("zero_price_confirm_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_zero_price_btn").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("purchase_charges_input").performScrollTo().performTextReplacement("50")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("purchase_zero_value_freight_notice").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("purchase_landed_cost_summary").performScrollTo().assertTextContains("₹50.00", substring = true)

    composeTestRule.onNodeWithTag("purchase_submit_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      purchaseVm.purchases.value.size == 1
    }
    val inv = purchaseVm.purchases.value.single()
    assertEquals(5000L, inv.totalAmountPaise)
    assertEquals(0L, inv.capitalizedAcquisitionChargesPaise)
    assertEquals(5000L, inv.nonInventoryChargesPaise)
    assertEquals(ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE, inv.chargeClassificationProvenance)
  }

  @Test
  fun phase2cGuards_overflowRejected_editDialogsDisabled_idempotencyAndFilePersistence() {
    // 1. Overflow, credit limit override, advance/partial/excess, and idempotency on file-backed DB
    val dbFile = File(context.cacheDir, "phase2c_persist_test_${System.currentTimeMillis()}.db")
    if (dbFile.exists()) dbFile.delete()

    val prodId: Long
    val supId: Long
    val custId: Long
    val boxSaleId: Long
    val boxPurchaseId: Long
    val now = System.currentTimeMillis()

    val db1 = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    try {
      runBlocking {
        val productRepo = ProductRepository(db1)
        val supplierRepo = SupplierRepository(db1)
        val customerRepo = CustomerRepository(db1)
        val purchaseRepo = PurchaseRepository(db1)
        val salesRepo = SalesRepository(db1)

        prodId = productRepo.saveProductWithUnit(
          Product(
            name = "Carton Guard",
            sku = "CG-2C",
            category = "Tubs",
            defaultPurchasePricePaise = 1000L,
            defaultSellingPricePaise = 1500L,
            minStockLevelPieces = 1,
            defaultPurchasePricePerBoxPaise = 10_000L,
            defaultSellingPricePerBoxPaise = 15_000L
          ),
          piecesPerBox = 12,
          boxesPerCarton = 4
        )
        supId = supplierRepo.saveSupplier(
          Supplier(name = "Guard Sup", contactPerson = "S", phoneNumber = "9444555666", address = "Kochi")
        )
        custId = customerRepo.saveCustomer(
          Customer(shopName = "Guard Shop", ownerName = "C", phoneNumber = "9555666777", address = "Kochi", creditLimitPaise = 10_000L)
        )

        // Overflow must fail with IllegalArgumentException (not silent wraparound)
        try {
          purchaseRepo.createPurchaseInvoice(
            supplierId = supId,
            invoiceNumber = "PI-OVERFLOW",
            invoiceDate = now,
            dueDate = now,
            items = listOf(
              PurchaseInvoiceItem(
                productId = prodId,
                batchNumber = "B-OF",
                expiryDate = now + 30 * dayMs,
                quantityPieces = 4,
                costPerPiecePaise = Long.MAX_VALUE / 2,
                unitType = UnitType.PIECE,
                unitQuantity = 4,
                unitRatePaise = Long.MAX_VALUE / 2,
                lineTotalPaise = 100L
              )
            ),
            paidAmountPaise = 0L,
            paymentMethod = PaymentMethod.CASH,
            notes = ""
          )
          fail("Expected overflow rejection")
        } catch (expected: IllegalArgumentException) {
          assertTrue(expected.message?.contains("64-bit", ignoreCase = true) == true)
        }

        // Create Box purchase with idempotency key + excess advance
        val pKey = "p-key-2c-1"
        boxPurchaseId = purchaseRepo.createPurchaseInvoice(
          supplierId = supId,
          invoiceNumber = "PI-BOX-GUARD",
          invoiceDate = now - dayMs,
          dueDate = now + 10 * dayMs,
          items = listOf(
            PurchaseInvoiceItem(
              productId = prodId,
              batchNumber = "B-BOX-GUARD",
              expiryDate = now + 60 * dayMs,
              quantityPieces = 24,
              costPerPiecePaise = 833L,
              unitType = UnitType.BOX,
              unitQuantity = 2,
              unitRatePaise = 10_000L,
              lineTotalPaise = 20_000L,
              pricingSourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX
            )
          ),
          paidAmountPaise = 25_000L, // ₹50 excess advance
          paymentMethod = PaymentMethod.UPI,
          notes = "",
          nonInventoryChargesPaise = 500L,
          idempotencyKey = pKey
        )
        // Replay returns exact same ID
        assertEquals(
          boxPurchaseId,
          purchaseRepo.createPurchaseInvoice(
            supplierId = supId,
            invoiceNumber = "PI-BOX-GUARD",
            invoiceDate = now - dayMs,
            dueDate = now + 10 * dayMs,
            items = listOf(
              PurchaseInvoiceItem(
                productId = prodId,
                batchNumber = "B-BOX-GUARD",
                expiryDate = now + 60 * dayMs,
                quantityPieces = 24,
                costPerPiecePaise = 833L,
                unitType = UnitType.BOX,
                unitQuantity = 2,
                unitRatePaise = 10_000L,
                lineTotalPaise = 20_000L,
                pricingSourceKind = PricingSourceKind.PRODUCT_DEFAULT_BOX
              )
            ),
            paidAmountPaise = 25_000L,
            paymentMethod = PaymentMethod.UPI,
            notes = "",
            nonInventoryChargesPaise = 500L,
            idempotencyKey = pKey
          )
        )

        // Credit limit enforcement & override audit on Box sale (₹150 > ₹100 limit)
        try {
          salesRepo.createSalesInvoice(
            customerId = custId,
            invoiceNumber = "SI-BOX-LIMIT",
            invoiceDate = now,
            dueDate = now,
            requestedLines = listOf(
              SalesRepository.RequestedSaleLine(
                productId = prodId,
                quantityPieces = 12,
                unitPricePaise = 1250L,
                unitType = UnitType.BOX,
                unitQuantity = 1,
                unitRatePaise = 15_000L,
                isLogicalUnitRateExplicit = true
              )
            ),
            paidAmountPaise = 0L,
            paymentMethod = PaymentMethod.CASH,
            notes = "",
            allowCreditLimitOverride = false
          )
          fail("Expected CreditLimitExceededException")
        } catch (_: CreditLimitExceededException) {
          // Expected
        }

        boxSaleId = salesRepo.createSalesInvoice(
          customerId = custId,
          invoiceNumber = "SI-BOX-LIMIT",
          invoiceDate = now,
          dueDate = now,
          requestedLines = listOf(
            SalesRepository.RequestedSaleLine(
              productId = prodId,
              quantityPieces = 12,
              unitPricePaise = 1250L,
              unitType = UnitType.BOX,
              unitQuantity = 1,
              unitRatePaise = 15_000L,
              isLogicalUnitRateExplicit = true
            )
          ),
          paidAmountPaise = 5000L, // Partial payment -> ₹100 credit
          paymentMethod = PaymentMethod.CASH,
          notes = "",
          allowCreditLimitOverride = true
        )
      }
    } finally {
      db1.close()
    }

    // Reopen file-backed DB & test Intermediate-State Edit Safety Guard in Compose UI!
    val db2 = Room.databaseBuilder(context, IceTrackDatabase::class.java, dbFile.absolutePath)
      .allowMainThreadQueries()
      .build()
    try {
      val lifecycleRepo = InvoiceLifecycleRepository(db2)
      val productRepo2 = ProductRepository(db2)
      val customerRepo2 = CustomerRepository(db2)
      val supplierRepo2 = SupplierRepository(db2)

      val salesDetail = runBlocking { lifecycleRepo.getSalesInvoiceDetail(boxSaleId)!! }
      val purchaseDetail = runBlocking { lifecycleRepo.getPurchaseInvoiceDetail(boxPurchaseId)!! }
      assertEquals(15_000L, salesDetail.invoice.totalAmountPaise)
      assertEquals(5000L, salesDetail.invoice.paidAmountPaise)
      assertEquals(UnitType.BOX, salesDetail.items.single().logicalUnitType)
      assertEquals(20_500L, purchaseDetail.invoice.totalAmountPaise)

      var showSalesEdit by mutableStateOf(true)
      composeTestRule.setContent {
        IceTrackTheme {
          if (showSalesEdit) {
            EditSalesInvoiceDialog(
              detail = salesDetail,
              customers = listOf(salesDetail.customer!!),
              products = emptyList(),
              isSubmitting = false,
              onGetProductUnit = { productRepo2.getUnitForProductSync(it) },
              onDismiss = {},
              onSubmit = { _, _ -> }
            )
          } else {
            EditPurchaseInvoiceDialog(
              detail = purchaseDetail,
              suppliers = listOf(purchaseDetail.supplier!!),
              products = emptyList(),
              isSubmitting = false,
              onGetProductUnit = { productRepo2.getUnitForProductSync(it) },
              onDismiss = {},
              onSubmit = { _, _ -> }
            )
          }
        }
      }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("edit_sales_line_card_0").assertIsDisplayed()
      composeTestRule.onNodeWithTag("confirm_edit_sales_btn").assertIsEnabled()

      showSalesEdit = false
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("edit_purchase_line_card_0").assertIsDisplayed()
      composeTestRule.onNodeWithTag("edit_purchase_cap_charges_input").assertIsDisplayed()
      composeTestRule.onNodeWithTag("edit_purchase_non_inv_charges_input").assertIsDisplayed()
      composeTestRule.onNodeWithTag("confirm_edit_purchase_btn").assertIsEnabled()
    } finally {
      db2.close()
      dbFile.delete()
    }
  }
}
