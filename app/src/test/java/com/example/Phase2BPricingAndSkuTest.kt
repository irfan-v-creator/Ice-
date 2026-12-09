package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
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
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.CustomerRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.repository.toDomain
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Customer
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.ui.screens.CustomerListScreen
import com.example.ui.screens.ProductListScreen
import com.example.ui.screens.SupplierListScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.CustomerViewModel
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.SupplierViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase2BPricingAndSkuTest {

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

  // ---------------------------------------------------------------------------
  // 1 & 2. PricingResolutionEngine: Mandatory Section 6 Scenario & Full Hierarchy
  // ---------------------------------------------------------------------------
  @Test
  fun pricingResolutionEngine_enforcesCustomerAndSupplierPriorityHierarchyAndDerivedCarton() {
    // Section 6 mandatory example:
    // Product Piece = ₹12 (1200p), Product Box = ₹130 (13000p)
    // Customer Piece = ₹10 (1000p), Customer Box = null
    // Pcs/Box = 12, Boxes/Carton = 10
    // Expected: Effective Piece = ₹10, Effective Box = ₹120 (from Customer Piece), Carton = ₹1,200
    val unit = ProductUnit(id = 1L, productId = 10L, piecesPerBox = 12, boxesPerCarton = 10)
    val product = Product(
      id = 10L,
      name = "Choco Stick",
      sku = "ICE-0010",
      category = "Sticks/Bars",
      defaultPurchasePricePaise = 1200L, // ₹12 buy piece
      defaultSellingPricePaise = 1200L,  // ₹12 sell piece
      minStockLevelPieces = 10,
      defaultPurchasePricePerBoxPaise = 13_000L, // ₹130 buy box
      defaultSellingPricePerBoxPaise = 13_000L   // ₹130 sell box
    )

    val custPieceOnly = CustomerProductPrice(
      customerId = 1L,
      productId = 10L,
      customSellingPricePaise = 1000L,      // ₹10
      customSellingPricePerBoxPaise = null
    )
    val custSchedule = PricingResolutionEngine.resolveCustomerSchedule(product, unit, custPieceOnly)
    assertEquals(1000L, custSchedule.piece.ratePaise)
    assertEquals(PricingSourceKind.CUSTOMER_PIECE_OVERRIDE, custSchedule.piece.sourceKind)
    assertEquals(12_000L, custSchedule.box.ratePaise)
    assertEquals(PricingSourceKind.CUSTOMER_PIECE_DERIVED_BOX, custSchedule.box.sourceKind)
    assertEquals(120_000L, custSchedule.carton.ratePaise)
    assertEquals(PricingSourceKind.CARTON_DERIVED_FROM_BOX, custSchedule.carton.sourceKind)

    // Customer Box-only override -> Piece falls back to ₹12, Box uses custom ₹125, Carton = ₹1,250
    val custBoxOnly = CustomerProductPrice(
      customerId = 1L,
      productId = 10L,
      customSellingPricePaise = null,
      customSellingPricePerBoxPaise = 12_500L
    )
    val custBoxSch = PricingResolutionEngine.resolveCustomerSchedule(product, unit, custBoxOnly)
    assertEquals(1200L, custBoxSch.piece.ratePaise)
    assertEquals(PricingSourceKind.PRODUCT_DEFAULT_PIECE, custBoxSch.piece.sourceKind)
    assertEquals(12_500L, custBoxSch.box.ratePaise)
    assertEquals(PricingSourceKind.CUSTOMER_BOX_OVERRIDE, custBoxSch.box.sourceKind)
    assertEquals(125_000L, custBoxSch.carton.ratePaise)

    // Both Customer Piece & Box configured -> independent overrides respected
    val custBoth = CustomerProductPrice(
      customerId = 1L,
      productId = 10L,
      customSellingPricePaise = 1100L,
      customSellingPricePerBoxPaise = 12_200L
    )
    val custBothSch = PricingResolutionEngine.resolveCustomerSchedule(product, unit, custBoth)
    assertEquals(1100L, custBothSch.piece.ratePaise)
    assertEquals(12_200L, custBothSch.box.ratePaise)
    assertEquals(122_000L, custBothSch.carton.ratePaise)

    // Neither configured -> Product Default Piece ₹12, Product Default Box ₹130, Carton ₹1,300
    val custNeither = PricingResolutionEngine.resolveCustomerSchedule(product, unit, null)
    assertEquals(1200L, custNeither.piece.ratePaise)
    assertEquals(13_000L, custNeither.box.ratePaise)
    assertEquals(PricingSourceKind.PRODUCT_DEFAULT_BOX, custNeither.box.sourceKind)
    assertEquals(130_000L, custNeither.carton.ratePaise)

    // Supplier mandatory mirror scenario:
    // Product Buy Piece = ₹12, Buy Box = ₹130, Supplier Piece = ₹10, Supplier Box = null
    // Expected: Supplier Piece = ₹10, Supplier Box = ₹120, Supplier Carton = ₹1,200
    val supPieceOnly = ProductSupplier(
      productId = 10L,
      supplierId = 7L,
      purchaseCostPaise = 1000L,
      purchaseCostPerBoxPaise = null
    )
    val supSchedule = PricingResolutionEngine.resolveSupplierSchedule(product, unit, supPieceOnly)
    assertEquals(1000L, supSchedule.piece.ratePaise)
    assertEquals(PricingSourceKind.SUPPLIER_PIECE_OVERRIDE, supSchedule.piece.sourceKind)
    assertEquals(12_000L, supSchedule.box.ratePaise)
    assertEquals(PricingSourceKind.SUPPLIER_PIECE_DERIVED_BOX, supSchedule.box.sourceKind)
    assertEquals(120_000L, supSchedule.carton.ratePaise)

    // Supplier Box-only override
    val supBoxOnly = ProductSupplier(
      productId = 10L,
      supplierId = 7L,
      purchaseCostPaise = null,
      purchaseCostPerBoxPaise = 11_800L
    )
    val supBoxSch = PricingResolutionEngine.resolveSupplierSchedule(product, unit, supBoxOnly)
    assertEquals(1200L, supBoxSch.piece.ratePaise)
    assertEquals(PricingSourceKind.PRODUCT_DEFAULT_PIECE, supBoxSch.piece.sourceKind)
    assertEquals(11_800L, supBoxSch.box.ratePaise)
    assertEquals(PricingSourceKind.SUPPLIER_BOX_OVERRIDE, supBoxSch.box.sourceKind)
    assertEquals(118_000L, supBoxSch.carton.ratePaise)
  }

  // ---------------------------------------------------------------------------
  // 3. Product Pricing Integration + Derived Carton + Blank Optional Box stays null + Category Preserved
  // ---------------------------------------------------------------------------
  @Test
  fun productForm_savesIndependentPieceAndBoxPrices_derivesCarton_andSupportsBlankOptionalSkuAndCustomCategory() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val vm = ProductViewModel(productRepo, supplierRepo)

    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          ProductListScreen(viewModel = vm)
        }
      }
    }
    ShadowLooper.idleMainLooper()
    composeTestRule.waitForIdle()

    // Create Product #1: Blank SKU (auto-generated), Custom Category "Artisan Gelato",
    // Buy Piece = ₹12, Buy Box = ₹130, Sell Piece = ₹20, Sell Box = blank (null), Pcs/Box = 12, Boxes/Ctn = 10
    composeTestRule.onNodeWithTag("add_product_fab").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("product_name_input").performScrollTo().performTextInput("Pistachio Gelato")
    // Leave product_sku_input blank intentionally!
    composeTestRule.onNodeWithTag("product_category_custom_chip").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("product_category_custom_input").performScrollTo().performTextInput("Artisan Gelato")
    composeTestRule.onNodeWithTag("product_cost_input").performScrollTo().performTextInput("12")
    composeTestRule.onNodeWithTag("product_box_cost_input").performScrollTo().performTextInput("130")
    composeTestRule.onNodeWithTag("product_price_input").performScrollTo().performTextInput("20")
    // Leave product_box_price_input blank -> auto Box Sell = 20 * 12 = ₹240, Carton Sell = ₹2,400
    composeTestRule.onNodeWithTag("pieces_per_box_input").performScrollTo().performTextReplacement("12")
    composeTestRule.onNodeWithTag("boxes_per_carton_input").performScrollTo().performTextReplacement("10")
    composeTestRule.waitForIdle()

    // Verify read-only derived Box & Carton preview displays exact computed rates
    composeTestRule.onNodeWithTag("product_derived_carton_preview").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Purchase · Box (Custom Box): ₹130.00 · Carton: ₹1,300.00")
      .performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Selling · Box (From Piece): ₹240.00 · Carton: ₹2,400.00")
      .performScrollTo().assertIsDisplayed()

    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { productRepo.allActiveProducts.first().size == 1 } &&
        vm.filterCategories.value.contains("Artisan Gelato") &&
        !vm.formState.value.isSaving &&
        vm.formState.value.name.isEmpty()
    }

    val p1 = runBlocking { productRepo.allActiveProducts.first().single() }
    assertEquals("ICE-0001", p1.sku)
    assertEquals("Artisan Gelato", p1.category)
    assertEquals(1200L, p1.defaultPurchasePricePaise)
    assertEquals(13_000L, p1.defaultPurchasePricePerBoxPaise)
    assertEquals(2000L, p1.defaultSellingPricePaise)
    assertNull(p1.defaultSellingPricePerBoxPaise) // Blank optional Box stays null, NOT 0!
    assertTrue(vm.filterCategories.value.contains("Artisan Gelato"))

    // Verify Card renders Buy Box and unit ratios cleanly
    composeTestRule.onNodeWithTag("product_card_${p1.id}").assertIsDisplayed()
    composeTestRule.onNodeWithText("SKU: ICE-0001").assertIsDisplayed()

    // Edit P1: ensure loaded form preserves Purchase Box price and leaves blank Selling Box empty (not "0")
    vm.openEditDialog(p1)
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !vm.formState.value.isLoadingDetails
    }
    assertEquals("130", vm.formState.value.purchaseBoxPriceRupees)
    assertEquals("", vm.formState.value.sellingBoxPriceRupees)
    assertEquals("ICE-0001", vm.formState.value.sku)
  }

  // ---------------------------------------------------------------------------
  // 4. Optional SKU Collision-Free Auto-Gen & Uniqueness Enforcement
  // ---------------------------------------------------------------------------
  @Test
  fun productSku_autoGeneratesCollisionFree_rejectsDuplicatesCaseInsensitive_andPreservesOnEdit() = runBlocking {
    val productRepo = ProductRepository(db)

    // Manually insert ICE-0002 first
    val manualId = productRepo.saveProductWithUnit(
      Product(
        name = "Manual SKU Bar",
        sku = "ICE-0002",
        category = "Sticks/Bars",
        defaultPurchasePricePaise = 1000L,
        defaultSellingPricePaise = 1500L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = 10,
      boxesPerCarton = 5
    )

    // Blank SKU create #1 -> gets ICE-0003 (since count+1=2 collides with ICE-0002!)
    val auto1Id = productRepo.saveProductWithUnit(
      Product(
        name = "Blank SKU 1",
        sku = "",
        category = "Cones",
        defaultPurchasePricePaise = 1000L,
        defaultSellingPricePaise = 1500L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = 10,
      boxesPerCarton = 5
    )
    // Blank SKU create #2 -> gets ICE-0004 (or distinct ICE-000x never colliding!)
    val auto2Id = productRepo.saveProductWithUnit(
      Product(
        name = "Blank SKU 2",
        sku = "   ",
        category = "Cups",
        defaultPurchasePricePaise = 1000L,
        defaultSellingPricePaise = 1500L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = 10,
      boxesPerCarton = 5
    )

    val manualProd = db.productDao().getProductSync(manualId)!!.toDomain()
    val auto1Prod = db.productDao().getProductSync(auto1Id)!!.toDomain()
    val auto2Prod = db.productDao().getProductSync(auto2Id)!!.toDomain()
    assertEquals("ICE-0002", manualProd.sku)
    assertTrue(auto1Prod.sku.startsWith("ICE-"))
    assertTrue(auto2Prod.sku.startsWith("ICE-"))
    assertNotEquals(manualProd.sku, auto1Prod.sku)
    assertNotEquals(auto1Prod.sku, auto2Prod.sku)

    // Manual duplicate SKU (case-insensitive) must be rejected on create and on edit
    try {
      productRepo.saveProductWithUnit(
        Product(
          name = "Dup Create",
          sku = "ice-0002",
          category = "Cups",
          defaultPurchasePricePaise = 500L,
          defaultSellingPricePaise = 1000L,
          minStockLevelPieces = 1
        ),
        10, 5
      )
      fail("Expected duplicate SKU create to fail")
    } catch (_: IllegalArgumentException) {
    }

    try {
      productRepo.saveProductWithUnit(
        auto1Prod.copy(sku = "ice-0002"),
        10, 5
      )
      fail("Expected duplicate SKU edit to fail")
    } catch (_: IllegalArgumentException) {
    }

    // Editing auto1Prod with blank SKU preserves existing valid SKU (never rewrites it!)
    productRepo.saveProductWithUnit(
      auto1Prod.copy(name = "Blank SKU 1 Renamed", sku = ""),
      10, 5
    )
    val reloadedAuto1 = db.productDao().getProductSync(auto1Id)!!
    assertEquals("Blank SKU 1 Renamed", reloadedAuto1.name)
    assertEquals(auto1Prod.sku, reloadedAuto1.sku)
  }

  // ---------------------------------------------------------------------------
  // 5. Customer Special Pricing UI (Piece-only, Box-only, Both, Blank, Section 6 Live Preview)
  // ---------------------------------------------------------------------------
  @Test
  fun customerForm_supportsIndependentPieceAndBoxOverrides_liveEffectivePreview_andClearing() {
    val productRepo = ProductRepository(db)
    val customerRepo = CustomerRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    // Product P1: Sell Piece = ₹12, Sell Box = ₹130, Pcs/Box = 12, Boxes/Ctn = 10
    // Product P2: Sell Piece = ₹20, Sell Box = ₹220, Pcs/Box = 12, Boxes/Ctn = 5
    val (p1Id, p2Id) = runBlocking {
      val id1 = productRepo.saveProductWithUnit(
        Product(
          name = "Section Six Bar",
          sku = "SS-01",
          category = "Sticks/Bars",
          defaultPurchasePricePaise = 800L,
          defaultSellingPricePaise = 1200L,
          minStockLevelPieces = 5,
          defaultPurchasePricePerBoxPaise = 9000L,
          defaultSellingPricePerBoxPaise = 13_000L
        ),
        piecesPerBox = 12,
        boxesPerCarton = 10
      )
      val id2 = productRepo.saveProductWithUnit(
        Product(
          name = "Box Only Cone",
          sku = "BO-02",
          category = "Cones",
          defaultPurchasePricePaise = 1200L,
          defaultSellingPricePaise = 2000L,
          minStockLevelPieces = 5,
          defaultPurchasePricePerBoxPaise = 13_000L,
          defaultSellingPricePerBoxPaise = 22_000L
        ),
        piecesPerBox = 12,
        boxesPerCarton = 5
      )
      id1 to id2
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
      custVm.allProducts.value.size == 2 && custVm.allProductUnits.value.size == 2
    }

    composeTestRule.onNodeWithTag("add_customer_fab").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("customer_shop_name_input").performScrollTo().performTextInput("Kochi Cool Mart")
    composeTestRule.onNodeWithTag("customer_custom_prices_toggle").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    // P1: Customer Piece = ₹10, Box = blank -> preview MUST show Piece ₹10.00 · Box ₹120.00 · Carton ₹1,200.00
    composeTestRule.onNodeWithTag("custom_price_input_$p1Id").performScrollTo().performTextInput("10")
    // P2: Customer Piece = blank, Box = ₹205 -> preview MUST show Piece ₹20.00 · Box ₹205.00 · Carton ₹1,025.00
    composeTestRule.onNodeWithTag("custom_box_price_input_$p2Id").performScrollTo().performTextInput("205")
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("customer_effective_preview_$p1Id").performScrollTo()
      .assertTextContains("Piece ₹10.00", substring = true)
    composeTestRule.onNodeWithTag("customer_effective_preview_$p1Id")
      .assertTextContains("Box ₹120.00", substring = true)
    composeTestRule.onNodeWithTag("customer_effective_preview_$p1Id")
      .assertTextContains("Carton ₹1,200.00", substring = true)

    composeTestRule.onNodeWithTag("customer_effective_preview_$p2Id").performScrollTo()
      .assertTextContains("Piece ₹20.00", substring = true)
    composeTestRule.onNodeWithTag("customer_effective_preview_$p2Id")
      .assertTextContains("Box ₹205.00", substring = true)
    composeTestRule.onNodeWithTag("customer_effective_preview_$p2Id")
      .assertTextContains("Carton ₹1,025.00", substring = true)

    composeTestRule.onNodeWithTag("save_customer_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      custVm.customersWithBalance.value.any { it.customer.shopName == "Kochi Cool Mart" }
    }

    val savedCust = custVm.customersWithBalance.value.first { it.customer.shopName == "Kochi Cool Mart" }.customer
    val entry1 = runBlocking { customerRepo.getCustomPriceEntrySync(savedCust.id, p1Id)!! }
    val entry2 = runBlocking { customerRepo.getCustomPriceEntrySync(savedCust.id, p2Id)!! }

    assertEquals(1000L, entry1.customSellingPricePaise)
    assertNull(entry1.customSellingPricePerBoxPaise)
    assertNull(entry2.customSellingPricePaise)
    assertEquals(20_500L, entry2.customSellingPricePerBoxPaise)

    // Edit customer -> verify loaded piece/box inputs and clearing P2 removes P2 row completely
    custVm.openEditDialog(savedCust)
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !custVm.formState.value.isLoadingDetails
    }
    assertEquals("10", custVm.formState.value.customPrices[p1Id])
    assertNull(custVm.formState.value.customBoxPrices[p1Id])
    assertEquals("205", custVm.formState.value.customBoxPrices[p2Id])

    custVm.setCustomBoxPrice(p2Id, "")
    var editDone = false
    custVm.saveCustomer { editDone = true }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      editDone
    }
    assertNull(runBlocking { customerRepo.getCustomPriceEntrySync(savedCust.id, p2Id) })
    assertNotNull(runBlocking { customerRepo.getCustomPriceEntrySync(savedCust.id, p1Id) })
  }

  // ---------------------------------------------------------------------------
  // 6. Supplier Pricing Integration (BOTH Product Form & Supplier Form + Preferred Exclusivity)
  // ---------------------------------------------------------------------------
  @Test
  fun supplierPricing_worksBidirectionallyFromProductAndSupplierForms_andEnforcesPreferredExclusivity() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    // Seed Product P1 (Buy Piece = ₹12, Buy Box = ₹130, Pcs/Box = 12, Boxes/Ctn = 10)
    // and two suppliers S1, S2
    val (p1Id, s1Id, s2Id) = runBlocking {
      val pid = productRepo.saveProductWithUnit(
        Product(
          name = "Kulfi Brick",
          sku = "KB-01",
          category = "Family Tubs",
          defaultPurchasePricePaise = 1200L,
          defaultSellingPricePaise = 2000L,
          minStockLevelPieces = 5,
          defaultPurchasePricePerBoxPaise = 13_000L,
          defaultSellingPricePerBoxPaise = 22_000L
        ),
        piecesPerBox = 12,
        boxesPerCarton = 10
      )
      val sup1 = supplierRepo.saveSupplier(Supplier(name = "Alpha Creamery", contactPerson = "A", phoneNumber = "9001", address = "Kochi"))
      val sup2 = supplierRepo.saveSupplier(Supplier(name = "Beta Cold Depot", contactPerson = "B", phoneNumber = "9002", address = "Calicut"))
      Triple(pid, sup1, sup2)
    }

    val supVm = SupplierViewModel(supplierRepo, subledgerRepo, productRepo)
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          SupplierListScreen(viewModel = supVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      supVm.allProducts.value.size == 1 && supVm.suppliersWithBalance.value.size == 2
    }

    // Edit S1 via SupplierForm UI: set Piece = ₹10, Box = blank, Code = AL-10, Preferred = true
    // Mirror scenario -> effective Piece ₹10, Box ₹120, Carton ₹1,200
    composeTestRule.onNodeWithTag("edit_supplier_$s1Id").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !supVm.formState.value.isLoadingDetails && supVm.formState.value.id == s1Id
    }
    composeTestRule.onNodeWithTag("supplier_form_modal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("supplier_product_costs_toggle").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("supplier_piece_cost_input_$p1Id").performScrollTo().performTextInput("10")
    composeTestRule.onNodeWithTag("supplier_prod_code_input_$p1Id").performScrollTo().performTextInput("AL-10")
    composeTestRule.onNodeWithTag("supplier_prod_preferred_chip_$p1Id").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("supplier_effective_preview_$p1Id").performScrollTo()
      .assertTextContains("Piece ₹10.00", substring = true)
    composeTestRule.onNodeWithTag("supplier_effective_preview_$p1Id")
      .assertTextContains("Box ₹120.00", substring = true)
    composeTestRule.onNodeWithTag("supplier_effective_preview_$p1Id")
      .assertTextContains("Carton ₹1,200.00", substring = true)

    composeTestRule.onNodeWithTag("save_supplier_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      supVm.formState.value.name.isEmpty() &&
        runBlocking { productRepo.getSuppliersForProductSync(p1Id).size == 1 }
    }

    val s1Mapping = runBlocking { productRepo.getSuppliersForProductSync(p1Id).single() }
    assertEquals(1000L, s1Mapping.purchaseCostPaise)
    assertNull(s1Mapping.purchaseCostPerBoxPaise)
    assertEquals("AL-10", s1Mapping.supplierProductCode)
    assertTrue(s1Mapping.isPreferredSupplier)

    // Edit S2 via ViewModel: set Box-only = ₹115 (11500p), Preferred = true -> clears Preferred on S1!
    val s2 = supVm.suppliersWithBalance.value.first { it.supplier.id == s2Id }.supplier
    supVm.openEditDialog(s2)
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !supVm.formState.value.isLoadingDetails
    }
    supVm.setProductBoxCost(p1Id, "115")
    supVm.togglePreferredProduct(p1Id)
    var s2Saved = false
    supVm.saveSupplier { s2Saved = true }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      s2Saved
    }

    val allMappings = runBlocking { productRepo.getSuppliersForProductSync(p1Id) }.associateBy { it.supplierId }
    assertEquals(2, allMappings.size)
    assertFalse(allMappings[s1Id]!!.isPreferredSupplier) // Exclusivity cleared S1 preferred!
    assertTrue(allMappings[s2Id]!!.isPreferredSupplier)
    assertNull(allMappings[s2Id]!!.purchaseCostPaise)
    assertEquals(11_500L, allMappings[s2Id]!!.purchaseCostPerBoxPaise)

    // Now verify ProductViewModel edits both Piece & Box supplier costs cleanly too
    val prodVm = ProductViewModel(productRepo, supplierRepo)
    val p1 = runBlocking { db.productDao().getProductSync(p1Id)!!.toDomain() }
    prodVm.openEditDialog(p1)
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !prodVm.formState.value.isLoadingDetails
    }
    assertEquals(2, prodVm.formState.value.supplierCosts.size)
  }

  // ---------------------------------------------------------------------------
  // 7. Zero-Price Confirmation Dialog & Non-Silent Empty Piece Rejection Across All 3 Forms
  // ---------------------------------------------------------------------------
  @Test
  fun zeroPriceConfirmation_andNonSilentEmptyPieceRejection_workAcrossProductCustomerSupplier() {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val prodVm = ProductViewModel(productRepo, supplierRepo)

    // Part A: Product blank Piece prices must NEVER silently become 0L
    prodVm.openAddDialog()
    prodVm.updateForm {
      it.copy(
        name = "Blank Price Rejection",
        category = "Cups",
        purchasePriceRupees = "",
        sellingPriceRupees = "25"
      )
    }
    prodVm.saveProduct { fail("Should not save blank purchase piece price") }
    assertTrue(prodVm.formState.value.errorMessage?.contains("Purchase Price / Piece is required") == true)
    assertTrue(prodVm.formState.value.pendingZeroPriceConfirmations.isEmpty())

    prodVm.updateForm { it.copy(purchasePriceRupees = "10", sellingPriceRupees = "") }
    prodVm.saveProduct { fail("Should not save blank selling piece price") }
    assertTrue(prodVm.formState.value.errorMessage?.contains("Selling Price / Piece is required") == true)

    // Negative / overflow rejection
    prodVm.updateForm { it.copy(purchasePriceRupees = "-5", sellingPriceRupees = "25") }
    prodVm.saveProduct { fail("Should not save negative price") }
    assertNotNull(prodVm.formState.value.errorMessage)

    // Invalid packaging ratios (<= 0) rejected
    prodVm.updateForm { it.copy(purchasePriceRupees = "10", sellingPriceRupees = "25", piecesPerBox = "0") }
    prodVm.saveProduct { fail("Should not save 0 piecesPerBox") }
    assertNotNull(prodVm.formState.value.errorMessage)

    // Overflow on Carton rate rejected cleanly
    prodVm.updateForm {
      it.copy(
        purchasePriceRupees = "10",
        sellingPriceRupees = "999999999999999",
        piecesPerBox = "1000",
        boxesPerCarton = "1000"
      )
    }
    prodVm.saveProduct { fail("Should not save overflowing carton price") }
    assertNotNull(prodVm.formState.value.errorMessage)

    // Part B: Explicit 0 on ProductListScreen triggers ZeroPriceConfirmationDialog -> Cancel aborts, Confirm saves 0L
    prodVm.openAddDialog()
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(900.dp)) {
          ProductListScreen(viewModel = prodVm)
        }
      }
    }
    ShadowLooper.idleMainLooper()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("add_product_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_name_input").performScrollTo().performTextInput("Promo Free Cone")
    composeTestRule.onNodeWithTag("product_category_chip_Cones").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("product_cost_input").performScrollTo().performTextInput("0")
    composeTestRule.onNodeWithTag("product_price_input").performScrollTo().performTextInput("15")
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitForIdle()

    // Confirmation dialog shown; Cancel aborts save
    composeTestRule.onNodeWithTag("zero_price_confirm_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cancel_zero_price_btn").performClick()
    composeTestRule.waitForIdle()
    assertTrue(runBlocking { productRepo.allActiveProducts.first().isEmpty() })

    // Retry Save -> Confirm -> saves 0L purchase price & null optional box price
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("zero_price_confirm_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_zero_price_btn").performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { productRepo.allActiveProducts.first().size == 1 } &&
        !prodVm.formState.value.isSaving &&
        prodVm.formState.value.name.isEmpty()
    }
    val promoProd = runBlocking { productRepo.allActiveProducts.first().single() }
    assertEquals(0L, promoProd.defaultPurchasePricePaise)
    assertNull(promoProd.defaultPurchasePricePerBoxPaise)

    // Pre-existing legitimate 0L must NOT re-prompt when editing unrelated fields like name
    prodVm.openEditDialog(promoProd)
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !prodVm.formState.value.isLoadingDetails
    }
    prodVm.updateForm { it.copy(name = "Promo Free Cone V2") }
    var editedWithoutPrompt = false
    prodVm.saveProduct { editedWithoutPrompt = true }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      editedWithoutPrompt
    }
    assertTrue(prodVm.formState.value.pendingZeroPriceConfirmations.isEmpty())

    // Part C: Customer explicit 0L confirmation flow (ViewModel & state check)
    val custVm = CustomerViewModel(customerRepo, productRepo, subledgerRepo)
    custVm.openAddDialog()
    custVm.updateForm { it.copy(shopName = "Promo Shop") }
    custVm.setCustomBoxPrice(promoProd.id, "0")
    custVm.saveCustomer(confirmZeroPrices = false) { fail("Expected customer zero price confirmation") }
    assertEquals(1, custVm.formState.value.pendingZeroPriceConfirmations.size)
    custVm.dismissZeroPriceConfirmation()
    assertTrue(custVm.formState.value.pendingZeroPriceConfirmations.isEmpty())

    var custZeroSaved = false
    custVm.saveCustomer(confirmZeroPrices = true) { custZeroSaved = true }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      custZeroSaved
    }
    val savedCust = runBlocking { customerRepo.allActiveCustomers.first().single() }
    val savedCustPrice = runBlocking { customerRepo.getCustomPriceEntrySync(savedCust.id, promoProd.id)!! }
    assertNull(savedCustPrice.customSellingPricePaise)
    assertEquals(0L, savedCustPrice.customSellingPricePerBoxPaise)

    // Part D: Supplier explicit 0L confirmation flow
    val supVm = SupplierViewModel(supplierRepo, subledgerRepo, productRepo)
    supVm.openAddDialog()
    supVm.updateForm { it.copy(name = "Sample Donor Depot") }
    supVm.setProductPieceCost(promoProd.id, "0")
    supVm.saveSupplier(confirmZeroPrices = false) { fail("Expected supplier zero price confirmation") }
    assertEquals(1, supVm.formState.value.pendingZeroPriceConfirmations.size)

    var supZeroSaved = false
    supVm.saveSupplier(confirmZeroPrices = true) { supZeroSaved = true }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      supZeroSaved
    }
    val supMap = runBlocking { productRepo.getSuppliersForProductSync(promoProd.id).single() }
    assertEquals(0L, supMap.purchaseCostPaise)
    assertNull(supMap.purchaseCostPerBoxPaise)
  }

  // ---------------------------------------------------------------------------
  // 8. File-Backed Room Persistence Across Restart & BackupRestoreService V6 Roundtrip
  // ---------------------------------------------------------------------------
  @Test
  fun fileBackedDatabaseRestartAndBackupRestore_preservePhase2BPricesNullVsZeroAndSkus() = runBlocking {
    val uid = "uid_phase2b_persist_test"
    val dbName = DatabaseIntegrityManager.uidBusinessDbName(uid)
    context.deleteDatabase(dbName)
    IceTrackDatabase.closeForUid(uid)

    try {
      var prodId: Long
      var custId: Long
      var supId: Long

      val db1 = IceTrackDatabase.openForUid(context, uid)
      val productRepo1 = ProductRepository(db1)
      val customerRepo1 = CustomerRepository(db1)
      val supplierRepo1 = SupplierRepository(db1)

      prodId = productRepo1.saveProductWithUnit(
        Product(
          name = "Restart Tub",
          sku = "",
          category = "Family Tubs",
          defaultPurchasePricePaise = 1200L,
          defaultSellingPricePaise = 2000L,
          minStockLevelPieces = 5,
          defaultPurchasePricePerBoxPaise = 0L,      // Explicit 0L
          defaultSellingPricePerBoxPaise = null    // Unconfigured null
        ),
        piecesPerBox = 8,
        boxesPerCarton = 5
      )
      supId = supplierRepo1.saveSupplier(
        supplier = Supplier(name = "Persist Sup", contactPerson = "S", phoneNumber = "9001", address = "A"),
        productCosts = listOf(
          ProductSupplier(
            productId = prodId,
            supplierId = 0L,
            supplierProductCode = "PS-8",
            purchaseCostPaise = 950L,
            isPreferredSupplier = true,
            purchaseCostPerBoxPaise = 7200L
          )
        ),
        replaceProductCosts = true
      )
      custId = customerRepo1.saveCustomer(
        customer = Customer(shopName = "Persist Shop", ownerName = "C", phoneNumber = "9002", address = "B"),
        customPrices = listOf(
          CustomerProductPrice(
            customerId = 0L,
            productId = prodId,
            customSellingPricePaise = 0L,        // Explicit 0L
            customSellingPricePerBoxPaise = 14_000L
          )
        ),
        replaceCustomPrices = true
      )

      val exportedJson = BackupRestoreService.exportDatabaseFromDatabase(db1)

      // Close & reopen DB (simulating process/app restart)
      IceTrackDatabase.closeForUid(uid)
      val db2 = IceTrackDatabase.openForUid(context, uid)
      val reopenedProd = db2.productDao().getProductSync(prodId)!!
      assertEquals("ICE-0001", reopenedProd.sku)
      assertEquals(0L, reopenedProd.defaultPurchasePricePerBoxPaise)
      assertNull(reopenedProd.defaultSellingPricePerBoxPaise)

      val reopenedCustPrice = CustomerRepository(db2).getCustomPriceEntrySync(custId, prodId)!!
      assertEquals(0L, reopenedCustPrice.customSellingPricePaise)
      assertEquals(14_000L, reopenedCustPrice.customSellingPricePerBoxPaise)

      val reopenedSupPrice = SupplierRepository(db2).getProductCostsForSupplierSync(supId).single()
      assertEquals(950L, reopenedSupPrice.purchaseCostPaise)
      assertEquals(7200L, reopenedSupPrice.purchaseCostPerBoxPaise)

      // Verify JSON backup restore preserves all Phase 2B fields intact
      val targetInMem = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
        .allowMainThreadQueries()
        .build()
      try {
        val restored = BackupRestoreService.restoreDatabaseFromJson(targetInMem, exportedJson)
        assertTrue(restored.isValid)
        val restoredProd = targetInMem.productDao().getProductSync(prodId)!!
        assertEquals("ICE-0001", restoredProd.sku)
        assertEquals(0L, restoredProd.defaultPurchasePricePerBoxPaise)
        assertNull(restoredProd.defaultSellingPricePerBoxPaise)
        val restoredCust = CustomerRepository(targetInMem).getCustomPriceEntrySync(custId, prodId)!!
        assertEquals(0L, restoredCust.customSellingPricePaise)
        assertEquals(14_000L, restoredCust.customSellingPricePerBoxPaise)
        val restoredSup = SupplierRepository(targetInMem).getProductCostsForSupplierSync(supId).single()
        assertEquals(950L, restoredSup.purchaseCostPaise)
        assertEquals(7200L, restoredSup.purchaseCostPerBoxPaise)
      } finally {
        targetInMem.close()
      }
    } finally {
      IceTrackDatabase.closeForUid(uid)
      context.deleteDatabase(dbName)
    }
  }

  // ---------------------------------------------------------------------------
  // 9. Historical Invoice Preservation When Product / Customer / Supplier Prices Change
  // ---------------------------------------------------------------------------
  @Test
  fun editingMasterCustomerOrSupplierPrices_neverMutatesHistoricalInvoicesReturnsBaselinesOrLedgers() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val returnRepo = ReturnRepository(db)

    val now = 1_715_000_000_000L
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Historical Cream Cup",
        sku = "HCC-1",
        category = "Cups",
        defaultPurchasePricePaise = 1000L,
        defaultSellingPricePaise = 2000L,
        minStockLevelPieces = 5,
        defaultPurchasePricePerBoxPaise = 11_000L,
        defaultSellingPricePerBoxPaise = 21_000L
      ),
      piecesPerBox = 12,
      boxesPerCarton = 5
    )
    val supId = supplierRepo.saveSupplier(
      supplier = Supplier(name = "Hist Sup", contactPerson = "A", phoneNumber = "9111", address = "Kochi"),
      productCosts = listOf(ProductSupplier(productId = prodId, supplierId = 0L, purchaseCostPaise = 900L, purchaseCostPerBoxPaise = 10_000L)),
      replaceProductCosts = true
    )
    val custId = customerRepo.saveCustomer(
      customer = Customer(shopName = "Hist Shop", ownerName = "B", phoneNumber = "9222", address = "Kochi"),
      customPrices = listOf(CustomerProductPrice(customerId = 0L, productId = prodId, customSellingPricePaise = 1800L, customSellingPricePerBoxPaise = 19_500L)),
      replaceCustomPrices = true
    )

    // Historical Purchase (24 pcs @ 900p = ₹216 = 21,600p)
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-HIST-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-HIST",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 24,
          costPerPiecePaise = 900L,
          lineTotalPaise = 21_600L,
          unitType = UnitType.BOX,
          unitQuantity = 2,
          unitRatePaise = 10_800L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Historical purchase"
    )

    // Historical Sale (10 pcs @ 1800p = ₹180 = 18,000p)
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-HIST-1",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 1800L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Historical sale"
    )
    val saleItemBefore = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).single()

    // Historical Sales Return (2 pcs @ 1800p = ₹36 = 3,600p)
    val retId = returnRepo.createSalesReturn(
      salesInvoiceId = saleId,
      returnDate = now + 2000L,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(saleItemBefore.id, 2, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "2 returned"
    )

    // Snapshot all historical records before editing prices
    val purInvBefore = db.purchaseInvoiceDao().getById(purId)!!
    val purItemBefore = db.purchaseInvoiceItemDao().getItemsForInvoiceSync(purId).single()
    val saleInvBefore = db.salesInvoiceDao().getById(saleId)!!
    val saleItemSnap = db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).single()
    val retBefore = db.salesReturnDao().getByIdSync(retId)!!
    val baselinesBefore = db.financialInvoiceBaselineDao().getAllSync()
    val batchBefore = db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single()
    val custBalanceBefore = SubledgerCalculationEngine.calculateCustomerBalance(
      db.subledgerDao().getEntriesForPartySync(PartyType.CUSTOMER, custId).map { it.toDomain() }
    )
    val supBalanceBefore = SubledgerCalculationEngine.calculateSupplierBalance(
      db.subledgerDao().getEntriesForPartySync(PartyType.SUPPLIER, supId).map { it.toDomain() }
    )

    // Dramatically mutate ALL master, customer, and supplier prices in Phase 2B
    productRepo.saveProductWithUnit(
      db.productDao().getProductSync(prodId)!!.toDomain().copy(
        defaultPurchasePricePaise = 5000L,
        defaultPurchasePricePerBoxPaise = 55_000L,
        defaultSellingPricePaise = 9000L,
        defaultSellingPricePerBoxPaise = 99_000L
      ),
      piecesPerBox = 24,
      boxesPerCarton = 10
    )
    customerRepo.saveCustomer(
      customer = db.customerDao().getCustomerSync(custId)!!.toDomain(),
      customPrices = listOf(CustomerProductPrice(customerId = custId, productId = prodId, customSellingPricePaise = 7777L, customSellingPricePerBoxPaise = 88_888L)),
      replaceCustomPrices = true
    )
    supplierRepo.saveSupplier(
      supplier = db.supplierDao().getSupplierSync(supId)!!.toDomain(),
      productCosts = listOf(ProductSupplier(productId = prodId, supplierId = supId, purchaseCostPaise = 4444L, purchaseCostPerBoxPaise = 48_000L)),
      replaceProductCosts = true
    )

    // Verify ZERO historical financial impact
    assertEquals(purInvBefore, db.purchaseInvoiceDao().getById(purId)!!)
    assertEquals(purItemBefore, db.purchaseInvoiceItemDao().getItemsForInvoiceSync(purId).single())
    assertEquals(saleInvBefore, db.salesInvoiceDao().getById(saleId)!!)
    assertEquals(saleItemSnap, db.salesInvoiceItemDao().getItemsForInvoiceSync(saleId).single())
    assertEquals(retBefore, db.salesReturnDao().getByIdSync(retId)!!)
    assertEquals(baselinesBefore, db.financialInvoiceBaselineDao().getAllSync())
    assertEquals(batchBefore, db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single())
    assertEquals(
      custBalanceBefore,
      SubledgerCalculationEngine.calculateCustomerBalance(
        db.subledgerDao().getEntriesForPartySync(PartyType.CUSTOMER, custId).map { it.toDomain() }
      )
    )
    assertEquals(
      supBalanceBefore,
      SubledgerCalculationEngine.calculateSupplierBalance(
        db.subledgerDao().getEntriesForPartySync(PartyType.SUPPLIER, supId).map { it.toDomain() }
      )
    )
  }
}
