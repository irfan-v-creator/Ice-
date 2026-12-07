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
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.CustomerRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.ui.screens.CustomerListScreen
import com.example.ui.screens.ProductListScreen
import com.example.ui.screens.PurchaseManagementScreen
import com.example.ui.screens.SalesBillingScreen
import com.example.ui.screens.SupplierListScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.CustomerViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.SalesViewModel
import com.example.ui.viewmodel.SupplierViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class Phase3FormRedesignAndUnitTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private val dayMs = 86400000L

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
  fun productFullScreenForm_savesAndReplacesCollapsibleSupplierCostMappings() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val inventoryRepo = InventoryRepository(db)

    val supId = runBlocking {
      supplierRepo.saveSupplier(Supplier(name = "Dairy Best Ltd", contactPerson = "Kiran", phoneNumber = "9800001111", address = "Kochi"))
    }
    val vm = ProductViewModel(productRepo, supplierRepo, inventoryRepo)

    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          ProductListScreen(viewModel = vm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      vm.allSuppliers.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag("add_product_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_form_modal").assertIsDisplayed()

    composeTestRule.onNodeWithTag("product_name_input").performScrollTo().performTextInput("Belgian Cone")
    composeTestRule.onNodeWithTag("product_sku_input").performScrollTo().performTextInput("BC-101")
    composeTestRule.onNodeWithTag("product_category_chip_Cones").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("product_cost_input").performScrollTo().performTextInput("20")
    composeTestRule.onNodeWithTag("product_price_input").performScrollTo().performTextInput("35")
    composeTestRule.onNodeWithTag("pieces_per_box_input").performScrollTo().performTextReplacement("12")
    composeTestRule.onNodeWithTag("boxes_per_carton_input").performScrollTo().performTextReplacement("4")

    // Expand optional collapsible Supplier Cost Mapping section
    composeTestRule.onNodeWithTag("product_supplier_mapping_toggle").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_supplier_cost_input").performScrollTo().performTextInput("18.50")
    composeTestRule.onNodeWithTag("product_supplier_code_input").performScrollTo().performTextInput("SUP-BC-18")
    composeTestRule.onNodeWithTag("product_supplier_preferred_chip").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("add_supplier_cost_btn").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("save_product_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      vm.products.value.any { it.sku == "BC-101" }
    }

    val savedProd = vm.products.value.first { it.sku == "BC-101" }
    val savedMappings = runBlocking { productRepo.getSuppliersForProductSync(savedProd.id) }
    assertEquals(1, savedMappings.size)
    assertEquals(supId, savedMappings.first().supplierId)
    assertEquals(1850L, savedMappings.first().purchaseCostPaise)
    assertTrue(savedMappings.first().isPreferredSupplier)

    // Edit and remove the supplier mapping -> save should delete removed row
    composeTestRule.onNodeWithTag("product_card_${savedProd.id}").assertIsDisplayed()
    runBlocking {
      productRepo.saveProductWithUnit(savedProd, 12, 4, supplierCosts = emptyList(), replaceSupplierCosts = true)
    }
    val afterRemoval = runBlocking { productRepo.getSuppliersForProductSync(savedProd.id) }
    assertEquals(0, afterRemoval.size)
  }

  @Test
  fun purchaseFullScreenForm_convertsBoxUnitsAndAppliesDiscountAndCharges() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val prodId = runBlocking {
      supplierRepo.saveSupplier(Supplier(name = "Snow Factory", contactPerson = "Raj", phoneNumber = "9911223344", address = "Calicut"))
      productRepo.saveProductWithUnit(
        Product(name = "Choco Cup", sku = "CC-12", category = "Cups", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 5),
        piecesPerBox = 12,
        boxesPerCarton = 4
      )
    }
    val vm = PurchaseViewModel(purchaseRepo, supplierRepo, productRepo, subledgerRepo)

    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          PurchaseManagementScreen(viewModel = vm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      vm.suppliers.value.isNotEmpty() && vm.products.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag("new_purchase_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("purchase_form_modal").assertIsDisplayed()

    // Select Box unit (12 pcs/box) -> 2 Boxes = 24 pcs * ₹10 = ₹240 subtotal
    composeTestRule.onNodeWithTag("purchase_unit_BOX").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("purchase_qty_input").performScrollTo().performTextInput("2")
    composeTestRule.onNodeWithText("+ Add Line Item").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Apply 10% discount (-₹24) + ₹14 extra charges -> Net Total = ₹230 (23000 paise)
    composeTestRule.onNodeWithTag("purchase_discount_type_PERCENT").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("purchase_discount_input").performScrollTo().performTextReplacement("10")
    composeTestRule.onNodeWithTag("purchase_charges_input").performScrollTo().performTextReplacement("14")

    composeTestRule.onNodeWithTag("purchase_submit_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { purchaseRepo.allPurchases.first().isNotEmpty() }
    }

    val saved = runBlocking { purchaseRepo.allPurchases.first().first() }
    assertEquals(24000L, saved.subtotalPaise)
    assertEquals(DiscountType.PERCENT, saved.discountType)
    assertEquals(2400L, saved.discountAmountPaise)
    assertEquals(1400L, saved.additionalChargesPaise)
    assertEquals(23000L, saved.totalAmountPaise)

    val items = runBlocking { db.purchaseInvoiceItemDao().getItemsForInvoiceSync(saved.id) }
    assertEquals(1, items.size)
    assertEquals(prodId, items.first().productId)
    assertEquals(UnitType.BOX, items.first().unitType)
    assertEquals(2, items.first().unitQuantity)
    assertEquals(24, items.first().quantityPieces)
  }

  @Test
  fun salesFullScreenForm_showsOverdueWarningAndRequiresProceedConfirmationForCreditSale() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val now = System.currentTimeMillis()
    runBlocking {
      val prodId = productRepo.saveProductWithUnit(
        Product(name = "Mango Bar", sku = "MB-1", category = "Sticks/Bars", defaultPurchasePricePaise = 1000L, defaultSellingPricePaise = 2000L, minStockLevelPieces = 2),
        piecesPerBox = 6,
        boxesPerCarton = 4
      )
      val supId = supplierRepo.saveSupplier(Supplier(name = "Sup Overdue", contactPerson = "", phoneNumber = "", address = ""))
      val custId = customerRepo.saveCustomer(Customer(shopName = "Late Payer Mart", ownerName = "Siva", phoneNumber = "", address = ""))
      purchaseRepo.createPurchaseInvoice(
        supId, "PUR-OV-1", now - 20 * dayMs, 0L,
        listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "BOV-1", expiryDate = now + 90 * dayMs, quantityPieces = 100, costPerPiecePaise = 1000L, lineTotalPaise = 100000L)),
        0L, null, ""
      )
      // Overdue unpaid invoice (dueDate in past)
      salesRepo.createSalesInvoice(
        custId, "INV-OLD-DUE", now - 15 * dayMs, now - 5 * dayMs,
        listOf(SalesRepository.RequestedSaleLine(prodId, 5, 2000L)),
        0L, null, ""
      )
    }

    val salesVm = SalesViewModel(salesRepo, customerRepo, productRepo, inventoryRepo, subledgerRepo, InvoiceLifecycleRepository(db))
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
        salesVm.overdueByCustomer.value.isNotEmpty() &&
        salesVm.stockedBatches.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag("new_sale_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_form_modal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("sales_overdue_warning_banner").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("sales_fefo_stock_badge").performScrollTo().assertIsDisplayed()

    // Select Carton unit (6 * 4 = 24 pcs) -> 1 Carton = 24 pcs * ₹20 = ₹480
    composeTestRule.onNodeWithTag("sales_unit_CARTON").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("sales_qty_input").performScrollTo().performTextInput("1")
    composeTestRule.onNodeWithText("+ Add Line Item").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // Submit credit invoice (paid = 0) -> Overdue confirmation dialog appears
    composeTestRule.onNodeWithTag("sales_submit_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_overdue_confirm_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_overdue_sale_proceed_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { salesRepo.allSales.first().size == 2 }
    }
    val newBill = runBlocking { salesRepo.allSales.first().first { it.invoiceNumber != "INV-OLD-DUE" } }
    assertEquals(48000L, newBill.totalAmountPaise)
    val items = runBlocking { db.salesInvoiceItemDao().getItemsForInvoiceSync(newBill.id) }
    assertEquals(1, items.size)
    assertEquals(UnitType.CARTON, items.first().unitType)
    assertEquals(1, items.first().unitQuantity)
    assertEquals(24, items.first().quantityPieces)
  }

  @Test
  fun customerAndSupplierFullScreenForms_saveEntitiesAndSearchableCustomPrices() {
    val productRepo = ProductRepository(db)
    val customerRepo = CustomerRepository(db)
    val supplierRepo = SupplierRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val prodId = runBlocking {
      productRepo.saveProductWithUnit(
        Product(name = "Pista Kulfi", sku = "PK-50", category = "Sticks/Bars", defaultPurchasePricePaise = 1500L, defaultSellingPricePaise = 3000L, minStockLevelPieces = 5),
        10, 5
      )
    }

    val custVm = CustomerViewModel(customerRepo, productRepo, subledgerRepo)
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          CustomerListScreen(viewModel = custVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      custVm.allProducts.value.isNotEmpty()
    }

    composeTestRule.onNodeWithTag("add_customer_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("customer_form_modal").assertIsDisplayed()

    composeTestRule.onNodeWithTag("customer_shop_name_input").performScrollTo().performTextInput("Marina Corner")
    composeTestRule.onNodeWithTag("customer_opening_balance_input").performScrollTo().performTextReplacement("150")
    composeTestRule.onNodeWithTag("customer_custom_prices_toggle").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("customer_custom_price_search").performScrollTo().performTextInput("Pista")
    composeTestRule.onNodeWithTag("custom_price_input_$prodId").performScrollTo().performTextInput("27.50")
    composeTestRule.onNodeWithTag("save_customer_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      custVm.customersWithBalance.value.any { it.customer.shopName == "Marina Corner" }
    }
    val savedCust = custVm.customersWithBalance.value.first { it.customer.shopName == "Marina Corner" }
    assertEquals(15000L, savedCust.outstandingReceivablePaise)
    val customRate = runBlocking { customerRepo.getPriceForCustomerProduct(savedCust.customer.id, prodId) }
    assertEquals(2750L, customRate)
  }

  @Test
  fun supplierFullScreenForm_savesSupplierAndCreditTermsThroughUi() {
    val supplierRepo = SupplierRepository(db)
    val subledgerRepo = SubledgerRepository(db)
    val supVm = SupplierViewModel(supplierRepo, subledgerRepo)

    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          SupplierListScreen(viewModel = supVm)
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("add_supplier_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("supplier_form_modal").assertIsDisplayed()

    composeTestRule.onNodeWithTag("supplier_name_input").performScrollTo().performTextInput("ColdChain Corp")
    composeTestRule.onNodeWithTag("supplier_opening_balance_input").performScrollTo().performTextReplacement("500")
    composeTestRule.onNodeWithTag("supplier_credit_limit_input").performScrollTo().performTextReplacement("10000")
    composeTestRule.onNodeWithTag("save_supplier_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      supVm.suppliersWithBalance.value.any { it.supplier.name == "ColdChain Corp" }
    }
    val savedSup = supVm.suppliersWithBalance.value.first { it.supplier.name == "ColdChain Corp" }
    assertEquals(50000L, savedSup.outstandingPayablePaise)
    assertEquals(1000000L, savedSup.supplier.creditLimitPaise)
  }
}
