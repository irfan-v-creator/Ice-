package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.ProductRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.model.Product
import com.example.ui.screens.ProductListScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.PREDEFINED_PRODUCT_CATEGORIES
import com.example.ui.viewmodel.ProductViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class CustomCategoryAuditTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase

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
  fun predefinedOtherExists_createNewCategoryValidatesEmptyAndDuplicates_preservesEdit_andFiltersCatalog() {
    // 1. Verify all 6 required predefined categories including "Other"
    assertEquals(
      listOf("Sticks/Bars", "Cones", "Cups", "Family Tubs", "Bulk Packs", "Other"),
      PREDEFINED_PRODUCT_CATEGORIES
    )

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

    // 2. Open Add Product -> verify "Other" and "+ Create New Category" chips are shown
    composeTestRule.onNodeWithTag("add_product_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_category_chip_Other").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("product_category_custom_chip").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("+ Create New Category").assertIsDisplayed()

    // 3. Tap "+ Create New Category" with empty input -> save blocked cleanly
    composeTestRule.onNodeWithTag("product_name_input").performScrollTo().performTextInput("Fruit Sundae")
    composeTestRule.onNodeWithTag("product_sku_input").performScrollTo().performTextInput("FS-01")
    composeTestRule.onNodeWithTag("product_cost_input").performScrollTo().performTextInput("18")
    composeTestRule.onNodeWithTag("product_price_input").performScrollTo().performTextInput("30")
    composeTestRule.onNodeWithTag("product_category_custom_chip").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_form_error").assertIsDisplayed()
    assertTrue(runBlocking { productRepo.allActiveProducts.first().isEmpty() })

    // 4. Typing a duplicate of a predefined category ("cones") is rejected
    composeTestRule.onNodeWithTag("product_category_custom_input").performScrollTo().performTextInput("cones")
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_form_error").assertIsDisplayed()
    assertTrue(runBlocking { productRepo.allActiveProducts.first().isEmpty() })

    // 5. Enter unique custom category "Sundaes" -> save succeeds & persists in products.category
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
    assertTrue(vm.filterCategories.value.contains("Other"))
    assertTrue(vm.filterCategories.value.contains("Sundaes"))

    // 6. Attempt creating another product with duplicate custom category ("sundaes") -> rejected
    composeTestRule.onNodeWithTag("add_product_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_name_input").performScrollTo().performTextInput("Berry Sundae")
    composeTestRule.onNodeWithTag("product_sku_input").performScrollTo().performTextInput("BS-02")
    composeTestRule.onNodeWithTag("product_cost_input").performScrollTo().performTextInput("20")
    composeTestRule.onNodeWithTag("product_price_input").performScrollTo().performTextInput("35")
    composeTestRule.onNodeWithTag("product_category_custom_chip").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("product_category_custom_input").performScrollTo().performTextInput("sundaes")
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("product_form_error").assertIsDisplayed()
    assertEquals(1, runBlocking { productRepo.allActiveProducts.first().size })

    // Select existing "Sundaes" chip -> save succeeds!
    composeTestRule.onNodeWithTag("product_category_chip_Sundaes").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("save_product_btn").performClick()
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { productRepo.allActiveProducts.first().size == 2 } &&
        !vm.formState.value.isSaving &&
        vm.formState.value.name.isEmpty()
    }

    // 7. Edit existing product preserving its custom category "Sundaes" succeeds cleanly
    val editTarget = runBlocking { productRepo.allActiveProducts.first().first { it.sku == "FS-01" } }
    vm.openEditDialog(editTarget)
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      !vm.formState.value.isLoadingDetails
    }
    assertEquals("Sundaes", vm.formState.value.category)
    var editSaved = false
    vm.updateForm { it.copy(name = "Fruit Sundae Deluxe") }
    vm.saveProduct { editSaved = true }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      editSaved
    }
    val reloaded = runBlocking { db.productDao().getProductSync(editTarget.id)!! }
    assertEquals("Fruit Sundae Deluxe", reloaded.name)
    assertEquals("Sundaes", reloaded.category)

    // 8. ProductListScreen category filter shows "Sundaes" and filters accurately
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      vm.products.value.any { it.name == "Fruit Sundae Deluxe" }
    }
    composeTestRule.onNodeWithTag("product_filter_row").performScrollToNode(hasTestTag("product_filter_chip_Sundaes"))
    composeTestRule.onNodeWithTag("product_filter_chip_Sundaes").performClick()
    composeTestRule.waitForIdle()
    assertEquals("Sundaes", vm.selectedCategory.value)
    composeTestRule.onNodeWithText("Fruit Sundae Deluxe").assertIsDisplayed()
  }
}
