package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.engine.UnitConversionEngine
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.ui.components.CurrencyText
import com.example.ui.components.EmptyStateView
import com.example.ui.components.EntitySearchSelectorDialog
import com.example.ui.components.EntitySearchSelectorField
import com.example.ui.components.FormErrorBanner
import com.example.ui.components.FormSectionCard
import com.example.ui.components.FullScreenFormModal
import com.example.ui.components.SearchPickerOption
import com.example.ui.components.ZeroPriceConfirmationDialog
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
import com.example.ui.viewmodel.PREDEFINED_PRODUCT_CATEGORIES
import com.example.ui.viewmodel.ProductViewModel
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun ProductListScreen(
  viewModel: ProductViewModel,
  modifier: Modifier = Modifier
) {
  val products by viewModel.products.collectAsState()
  val productUnits by viewModel.allProductUnits.collectAsState()
  val inventoryValuation by viewModel.inventoryValuation.collectAsState()
  val searchQuery by viewModel.searchQuery.collectAsState()
  val selectedCategory by viewModel.selectedCategory.collectAsState()
  val filterCategories by viewModel.filterCategories.collectAsState()
  val hasAnyCatalogProducts by viewModel.hasAnyCatalogProducts.collectAsState()
  val customCatalogCategories by viewModel.customCatalogCategories.collectAsState()
  val allSuppliers by viewModel.allSuppliers.collectAsState()
  val formState by viewModel.formState.collectAsState()

  var showDialog by remember { mutableStateOf(false) }

  Scaffold(
    containerColor = FigmaBackground,
    floatingActionButton = {
      FloatingActionButton(
        onClick = {
          viewModel.openAddDialog()
          showDialog = true
        },
        containerColor = FigmaTeal,
        contentColor = FigmaWhite,
        modifier = Modifier.testTag("add_product_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "Add Product")
      }
    },
    modifier = modifier.fillMaxSize()
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(FigmaBackground)
        .padding(padding)
        .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
      // Search Bar (White background, Line border)
      OutlinedTextField(
        value = searchQuery,
        onValueChange = viewModel::onSearchQueryChanged,
        placeholder = { Text("Search name or SKU...", color = FigmaMuted) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = FigmaMuted) },
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
          focusedContainerColor = FigmaWhite,
          unfocusedContainerColor = FigmaWhite,
          focusedBorderColor = FigmaTeal,
          unfocusedBorderColor = FigmaLine
        ),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("product_search_input")
      )

      Spacer(modifier = Modifier.height(12.dp))

      // Category Filter Chips (Predefined + distinct DB categories)
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("product_filter_row")
      ) {
        items(filterCategories) { category ->
          FilterChip(
            selected = selectedCategory == category,
            onClick = { viewModel.onCategorySelected(category) },
            label = { Text(category, fontSize = 12.sp) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("product_filter_chip_$category"),
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal,
              containerColor = FigmaWhite,
              labelColor = FigmaInk
            ),
            border = FilterChipDefaults.filterChipBorder(
              borderColor = FigmaLine,
              selectedBorderColor = FigmaTeal,
              enabled = true,
              selected = selectedCategory == category
            )
          )
        }
      }

      Spacer(modifier = Modifier.height(12.dp))

      // Stock Summary Card (White, Line border)
      Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = FigmaWhite),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      ) {
        Column(modifier = Modifier.padding(16.dp)) {
          Text(text = "Sellable inventory at cost", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = SubledgerCalculationEngine.formatPaise(inventoryValuation.sellableValuePaise),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = FigmaInk,
            modifier = Modifier.testTag("product_catalog_stock_value")
          )
          Text(
            text = "${products.size} products registered · ${inventoryValuation.sellablePieces} sellable pcs" +
              if (inventoryValuation.expiredValuePaise > 0L) {
                " · Expired: ${SubledgerCalculationEngine.formatPaise(inventoryValuation.expiredValuePaise)}"
              } else "",
            style = MaterialTheme.typography.labelSmall,
            color = if (inventoryValuation.expiredValuePaise > 0L) FigmaRed else FigmaMuted
          )
        }
      }

      Spacer(modifier = Modifier.height(14.dp))

      // Product List or Empty State (distinguish catalog empty vs active filter empty)
      if (products.isEmpty()) {
        if (!hasAnyCatalogProducts) {
          EmptyStateView(
            icon = Icons.Default.Inventory2,
            title = "No Products in Catalog",
            message = "Add your first ice cream product to configure Piece, Box, and Carton units.",
            actionButton = {
              Button(
                onClick = {
                  viewModel.openAddDialog()
                  showDialog = true
                },
                colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
              ) {
                Text("Add Product")
              }
            }
          )
        } else {
          EmptyStateView(
            icon = Icons.Default.Search,
            title = "No Matching Products",
            message = "No active products match your current search or category filter.",
            actionButton = {
              Button(
                onClick = {
                  viewModel.onSearchQueryChanged("")
                  viewModel.onCategorySelected("All")
                },
                colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("clear_product_filters_btn")
              ) {
                Text("Clear Filters")
              }
            }
          )
        }
      } else {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier
            .fillMaxSize()
            .testTag("product_list")
        ) {
          items(products, key = { it.id }) { product ->
            ProductCard(
              product = product,
              productUnit = productUnits[product.id],
              onEdit = {
                viewModel.openEditDialog(product)
                showDialog = true
              },
              onDelete = { viewModel.deleteProduct(product.id) }
            )
          }
        }
      }
    }
  }

  if (showDialog) {
    AddEditProductDialog(
      formState = formState,
      existingCustomCategories = customCatalogCategories,
      allSuppliers = allSuppliers,
      onDismiss = {
        viewModel.dismissZeroPriceConfirmation()
        showDialog = false
      },
      onSave = {
        viewModel.saveProduct {
          showDialog = false
        }
      },
      onConfirmZeroPriceSave = {
        viewModel.saveProduct(confirmZeroPrices = true) {
          showDialog = false
        }
      },
      onDismissZeroPriceDialog = viewModel::dismissZeroPriceConfirmation,
      onUpdateForm = viewModel::updateForm
    )
  }
}

@Composable
fun ProductCard(
  product: Product,
  productUnit: ProductUnit? = null,
  onEdit: () -> Unit,
  onDelete: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("product_card_${product.id}")
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = product.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = FigmaInk
          )
          Spacer(modifier = Modifier.height(3.dp))
          Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = FigmaSoftTeal
            ) {
              Text(
                text = product.category,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = FigmaTeal,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
              )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "SKU: ${product.sku}",
              style = MaterialTheme.typography.labelSmall,
              color = FigmaMuted
            )
          }
        }

        Row {
          IconButton(
            onClick = onEdit,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
          ) {
            Icon(Icons.Default.Edit, contentDescription = "Edit", tint = FigmaTeal)
          }
          IconButton(
            onClick = onDelete,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
          ) {
            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = FigmaRed)
          }
        }
      }

      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column {
          Text(
            text = "Buy / Piece",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          CurrencyText(paise = product.defaultPurchasePricePaise, fontSize = 14)
          product.defaultPurchasePricePerBoxPaise?.let { boxCost ->
            Text(
              text = "Box: ${SubledgerCalculationEngine.formatPaise(boxCost)}",
              style = MaterialTheme.typography.labelSmall,
              color = FigmaMuted
            )
          }
        }

        Column {
          Text(
            text = "Sell / Piece",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          CurrencyText(paise = product.defaultSellingPricePaise, fontSize = 14, isReceivable = true)
          product.defaultSellingPricePerBoxPaise?.let { boxSell ->
            Text(
              text = "Box: ${SubledgerCalculationEngine.formatPaise(boxSell)}",
              style = MaterialTheme.typography.labelSmall,
              color = FigmaTeal
            )
          }
        }

        Column(horizontalAlignment = Alignment.End) {
          Text(
            text = "Min Stock Alert",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          Text(
            text = "${product.minStockLevelPieces} Pcs",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = FigmaInk
          )
          productUnit?.let { unit ->
            Text(
              text = "${unit.piecesPerBox}/box · ${unit.boxesPerCarton}/ctn",
              style = MaterialTheme.typography.labelSmall,
              color = FigmaMuted
            )
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddEditProductDialog(
  formState: com.example.ui.viewmodel.ProductFormState,
  existingCustomCategories: List<String> = emptyList(),
  allSuppliers: List<Supplier> = emptyList(),
  onDismiss: () -> Unit,
  onSave: () -> Unit,
  onConfirmZeroPriceSave: () -> Unit = onSave,
  onDismissZeroPriceDialog: () -> Unit = {},
  onUpdateForm: ((com.example.ui.viewmodel.ProductFormState) -> com.example.ui.viewmodel.ProductFormState) -> Unit
) {
  val parsedPiecesPerBox = formState.piecesPerBox.trim().toIntOrNull()
  val parsedBoxesPerCarton = formState.boxesPerCarton.trim().toIntOrNull()
  val validUnit = remember(parsedPiecesPerBox, parsedBoxesPerCarton) {
    if (parsedPiecesPerBox != null && parsedBoxesPerCarton != null && parsedPiecesPerBox > 0 && parsedBoxesPerCarton > 0) {
      try {
        UnitConversionEngine.derivePiecesPerCarton(parsedPiecesPerBox, parsedBoxesPerCarton)
        ProductUnit(productId = formState.id, piecesPerBox = parsedPiecesPerBox, boxesPerCarton = parsedBoxesPerCarton)
      } catch (_: Exception) {
        null
      }
    } else null
  }
  val totalPiecesInCtn = validUnit?.piecesPerCarton

  val initialEditCategory = remember(formState.id) {
    if (formState.id != 0L) formState.category.trim() else ""
  }
  val selectableCategories = remember(existingCustomCategories, initialEditCategory) {
    val seen = HashSet<String>()
    buildList {
      PREDEFINED_PRODUCT_CATEGORIES.forEach { if (seen.add(it.lowercase())) add(it) }
      existingCustomCategories.forEach { if (seen.add(it.lowercase())) add(it) }
      if (initialEditCategory.isNotEmpty() && seen.add(initialEditCategory.lowercase())) {
        add(initialEditCategory)
      }
    }
  }

  var supplierMappingExpanded by remember(formState.id) {
    mutableStateOf(formState.supplierCosts.isNotEmpty())
  }
  var showSupplierPicker by remember { mutableStateOf(false) }
  var selectedMappingSupplierId by remember(formState.id, allSuppliers) {
    mutableStateOf(allSuppliers.firstOrNull()?.id ?: 0L)
  }
  var supplierCodeInput by remember(formState.id) { mutableStateOf("") }
  var supplierCostInput by remember(formState.id) { mutableStateOf("") }
  var supplierBoxCostInput by remember(formState.id) { mutableStateOf("") }
  var supplierPreferred by remember(formState.id) { mutableStateOf(false) }
  var supplierMappingError by remember(formState.id) { mutableStateOf<String?>(null) }

  val purchasePiecePaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
    formState.purchasePriceRupees,
    allowNegative = false,
    allowEmptyAsZero = false
  )
  val purchaseBoxPaisePreview = if (formState.purchaseBoxPriceRupees.isBlank()) {
    null
  } else {
    SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
      formState.purchaseBoxPriceRupees,
      allowNegative = false,
      allowEmptyAsZero = false
    )
  }
  val sellingPiecePaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
    formState.sellingPriceRupees,
    allowNegative = false,
    allowEmptyAsZero = false
  )
  val sellingBoxPaisePreview = if (formState.sellingBoxPriceRupees.isBlank()) {
    null
  } else {
    SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
      formState.sellingBoxPriceRupees,
      allowNegative = false,
      allowEmptyAsZero = false
    )
  }

  val previewProduct = remember(
    formState.id,
    formState.name,
    purchasePiecePaisePreview,
    purchaseBoxPaisePreview,
    sellingPiecePaisePreview,
    sellingBoxPaisePreview
  ) {
    Product(
      id = formState.id,
      name = formState.name.ifBlank { "Product" },
      sku = formState.sku,
      category = formState.category,
      defaultPurchasePricePaise = purchasePiecePaisePreview ?: 0L,
      defaultSellingPricePaise = sellingPiecePaisePreview ?: 0L,
      minStockLevelPieces = 0,
      defaultPurchasePricePerBoxPaise = purchaseBoxPaisePreview,
      defaultSellingPricePerBoxPaise = sellingBoxPaisePreview
    )
  }

  val derivedPurchaseSchedule = remember(previewProduct, validUnit, purchasePiecePaisePreview, formState.purchaseBoxPriceRupees) {
    if (purchasePiecePaisePreview != null && validUnit != null && (formState.purchaseBoxPriceRupees.isBlank() || purchaseBoxPaisePreview != null)) {
      try {
        Result.success(PricingResolutionEngine.resolveSupplierSchedule(previewProduct, validUnit, null))
      } catch (e: Exception) {
        Result.failure(e)
      }
    } else null
  }
  val derivedSellingSchedule = remember(previewProduct, validUnit, sellingPiecePaisePreview, formState.sellingBoxPriceRupees) {
    if (sellingPiecePaisePreview != null && validUnit != null && (formState.sellingBoxPriceRupees.isBlank() || sellingBoxPaisePreview != null)) {
      try {
        Result.success(PricingResolutionEngine.resolveCustomerSchedule(previewProduct, validUnit, null))
      } catch (e: Exception) {
        Result.failure(e)
      }
    } else null
  }

  val initialSnapshot = remember(formState.id, formState.isLoadingDetails) {
    if (formState.isLoadingDetails) null else formState.copy(errorMessage = null, isSaving = false, isLoadingDetails = false)
  }
  val hasUnsavedChanges = initialSnapshot != null &&
    formState.copy(errorMessage = null, isSaving = false, isLoadingDetails = false) != initialSnapshot

  FullScreenFormModal(
    title = if (formState.id == 0L) "Add New Product" else "Edit Product",
    subtitle = "Product details, unit prices & supplier costs",
    primaryButtonText = when {
      formState.isSaving -> "Saving..."
      formState.isLoadingDetails -> "Loading..."
      else -> "Save Product"
    },
    primaryEnabled = !formState.isSaving && !formState.isLoadingDetails,
    primaryTestTag = "save_product_btn",
    modalTestTag = "product_form_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = onSave
  ) {
    FormErrorBanner(errorMessage = formState.errorMessage, testTagValue = "product_form_error")

    FormSectionCard(
      title = "1. Product Details & Category",
      subtitle = "Name and category are required; Item Code is optional"
    ) {
      OutlinedTextField(
        value = formState.name,
        onValueChange = { onUpdateForm { s -> s.copy(name = it, errorMessage = null) } },
        label = { Text("Product Name *") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("product_name_input")
      )

      OutlinedTextField(
        value = formState.sku,
        onValueChange = { onUpdateForm { s -> s.copy(sku = it, errorMessage = null) } },
        label = { Text("Item Code / SKU (Optional)") },
        placeholder = { Text("Leave blank to auto-generate") },
        supportingText = {
          Text(
            text = if (formState.id == 0L) {
              "Optional. A unique code is auto-generated if left blank."
            } else {
              "Existing code is kept unless changed to a new unique code."
            },
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
        },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("product_sku_input")
      )

      Text(
        text = "Product Category *",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = FigmaNavy
      )

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
      ) {
        selectableCategories.forEach { cat ->
          val selected = !formState.isCreatingNewCategory && formState.category.equals(cat, ignoreCase = true)
          FilterChip(
            selected = selected,
            onClick = {
              onUpdateForm { s ->
                s.copy(
                  category = cat,
                  isCreatingNewCategory = false,
                  errorMessage = null
                )
              }
            },
            label = { Text(cat, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal
            ),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("product_category_chip_$cat")
          )
        }
        FilterChip(
          selected = formState.isCreatingNewCategory,
          onClick = {
            onUpdateForm { s ->
              s.copy(
                category = "",
                isCreatingNewCategory = true,
                errorMessage = null
              )
            }
          },
          label = { Text("+ Create New Category", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FigmaSoftTeal,
            selectedLabelColor = FigmaTeal
          ),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("product_category_custom_chip")
        )
      }

      if (formState.isCreatingNewCategory) {
        OutlinedTextField(
          value = formState.category,
          onValueChange = { onUpdateForm { s -> s.copy(category = it, errorMessage = null) } },
          label = { Text("New Category Name *") },
          placeholder = { Text("e.g. Sundaes, Candy, Tubs Mini") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("product_category_custom_input")
        )
      }
    }

    FormSectionCard(
      title = "2. Product Prices (Piece & Box)",
      subtitle = "Piece prices are required. Box prices are optional (blank = auto from piece)."
    ) {
      Text(
        text = "Purchase Price (Buying Rate)",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = FigmaNavy
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = formState.purchasePriceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(purchasePriceRupees = it, errorMessage = null) } },
          label = { Text("Piece Cost (₹) *") },
          placeholder = { Text("Required (0 if free)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("product_cost_input")
        )
        OutlinedTextField(
          value = formState.purchaseBoxPriceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(purchaseBoxPriceRupees = it, errorMessage = null) } },
          label = { Text("Box Cost (₹, Optional)") },
          placeholder = { Text("Auto from piece") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("product_box_cost_input")
        )
      }

      Text(
        text = "Selling Price (Customer Rate)",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = FigmaNavy
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = formState.sellingPriceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(sellingPriceRupees = it, errorMessage = null) } },
          label = { Text("Piece Sell (₹) *") },
          placeholder = { Text("Required (0 if free)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("product_price_input")
        )
        OutlinedTextField(
          value = formState.sellingBoxPriceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(sellingBoxPriceRupees = it, errorMessage = null) } },
          label = { Text("Box Sell (₹, Optional)") },
          placeholder = { Text("Auto from piece") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("product_box_price_input")
        )
      }

      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaSoftTeal,
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
          .testTag("product_derived_carton_preview")
      ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = "Derived Box & Carton Prices (Read-Only)",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = FigmaTeal
          )
          if (derivedPurchaseSchedule == null) {
            Text(
              text = "Carton Purchase: Enter Piece Purchase Price and valid Pack Size",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          } else if (derivedPurchaseSchedule.isFailure) {
            Text(
              text = "Carton Purchase: Overflows supported amount range",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaRed
            )
          } else {
            val sch = derivedPurchaseSchedule.getOrThrow()
            val boxLabel = if (sch.box.sourceKind == PricingSourceKind.PRODUCT_DEFAULT_BOX) "Custom Box" else "From Piece"
            Text(
              text = "Purchase · Box ($boxLabel): ${SubledgerCalculationEngine.formatPaise(sch.box.ratePaise)} · Carton: ${SubledgerCalculationEngine.formatPaise(sch.carton.ratePaise)}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaInk
            )
          }

          if (derivedSellingSchedule == null) {
            Text(
              text = "Carton Selling: Enter Piece Selling Price and valid Pack Size",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          } else if (derivedSellingSchedule.isFailure) {
            Text(
              text = "Carton Selling: Overflows supported amount range",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaRed
            )
          } else {
            val sch = derivedSellingSchedule.getOrThrow()
            val boxLabel = if (sch.box.sourceKind == PricingSourceKind.PRODUCT_DEFAULT_BOX) "Custom Box" else "From Piece"
            Text(
              text = "Selling · Box ($boxLabel): ${SubledgerCalculationEngine.formatPaise(sch.box.ratePaise)} · Carton: ${SubledgerCalculationEngine.formatPaise(sch.carton.ratePaise)}",
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.SemiBold,
              color = FigmaNavy
            )
          }
        }
      }

      if (purchasePiecePaisePreview != null && sellingPiecePaisePreview != null) {
        val profitPerPiece = sellingPiecePaisePreview - purchasePiecePaisePreview
        val marginPercentStr = if (sellingPiecePaisePreview > 0L) {
          BigDecimal(profitPerPiece).multiply(BigDecimal(100L))
            .divide(BigDecimal(sellingPiecePaisePreview), 1, RoundingMode.HALF_UP)
            .toPlainString()
        } else "0.0"
        val marginColor = if (profitPerPiece >= 0L) FigmaTeal else FigmaRed
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = marginColor.copy(alpha = 0.08f),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, marginColor.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "Unit Profit: ${SubledgerCalculationEngine.formatPaise(profitPerPiece)} / pc",
              style = MaterialTheme.typography.labelMedium,
              color = marginColor,
              fontWeight = FontWeight.SemiBold
            )
            Text(
              text = "Margin: $marginPercentStr%",
              style = MaterialTheme.typography.labelMedium,
              color = marginColor,
              fontWeight = FontWeight.Bold
            )
          }
        }
      }
    }

    FormSectionCard(
      title = "3. Pack Size & Stock Alert",
      subtitle = "How many Pieces in a Box, and Boxes in a Carton"
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = formState.piecesPerBox,
          onValueChange = { onUpdateForm { s -> s.copy(piecesPerBox = it, errorMessage = null) } },
          label = { Text("Pieces / Box (>= 1) *") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("pieces_per_box_input")
        )
        OutlinedTextField(
          value = formState.boxesPerCarton,
          onValueChange = { onUpdateForm { s -> s.copy(boxesPerCarton = it, errorMessage = null) } },
          label = { Text("Boxes / Carton (>= 1) *") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("boxes_per_carton_input")
        )
      }

      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaSoftTeal,
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
      ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = if (validUnit != null && totalPiecesInCtn != null) {
              "1 Carton = ${validUnit.boxesPerCarton} Boxes = $totalPiecesInCtn Pieces"
            } else {
              "Enter valid whole numbers (>= 1) for Pieces/Box and Boxes/Carton"
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (validUnit != null) FigmaTeal else FigmaRed
          )
        }
      }

      OutlinedTextField(
        value = formState.minStockPieces,
        onValueChange = { onUpdateForm { s -> s.copy(minStockPieces = it, errorMessage = null) } },
        label = { Text("Min Stock Alert (Pieces)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("product_min_stock_input")
      )
    }

    if (allSuppliers.isNotEmpty()) {
      FormSectionCard(
        title = "4. Supplier Purchase Prices (Optional)",
        subtitle = "Set independent Piece & Box supplier costs (blank uses product default)",
        badgeText = "${formState.supplierCosts.size} mapped",
        collapsible = true,
        expanded = supplierMappingExpanded,
        onToggleExpand = { supplierMappingExpanded = !supplierMappingExpanded },
        toggleTestTag = "product_supplier_mapping_toggle"
      ) {
        val activeSelectedSup = allSuppliers.find { it.id == selectedMappingSupplierId } ?: allSuppliers.firstOrNull()
        activeSelectedSup?.let { sup ->
          EntitySearchSelectorField(
            label = "Supplier",
            selectedTitle = sup.name,
            selectedSubtitle = sup.contactPerson.ifBlank { sup.phoneNumber }.ifBlank { "Tap to choose supplier" },
            buttonTestTag = "product_supplier_picker_btn",
            onClick = { showSupplierPicker = true }
          )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
          OutlinedTextField(
            value = supplierCostInput,
            onValueChange = {
              supplierCostInput = it
              supplierMappingError = null
            },
            label = { Text("Piece Cost (₹, Opt)") },
            placeholder = { Text("Default") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier
              .weight(1f)
              .testTag("product_supplier_cost_input")
          )
          OutlinedTextField(
            value = supplierBoxCostInput,
            onValueChange = {
              supplierBoxCostInput = it
              supplierMappingError = null
            },
            label = { Text("Box Cost (₹, Opt)") },
            placeholder = { Text("Auto") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier
              .weight(1f)
              .testTag("product_supplier_box_cost_input")
          )
        }

        OutlinedTextField(
          value = supplierCodeInput,
          onValueChange = { supplierCodeInput = it },
          label = { Text("Supplier Item Code (Optional)") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("product_supplier_code_input")
        )

        val supPieceDraft = if (supplierCostInput.isBlank()) {
          null
        } else {
          SubledgerCalculationEngine.parseRupeesToPaiseOrNull(supplierCostInput, allowNegative = false, allowEmptyAsZero = false)
        }
        val supBoxDraft = if (supplierBoxCostInput.isBlank()) {
          null
        } else {
          SubledgerCalculationEngine.parseRupeesToPaiseOrNull(supplierBoxCostInput, allowNegative = false, allowEmptyAsZero = false)
        }
        if (validUnit != null &&
          (supplierCostInput.isBlank() || supPieceDraft != null) &&
          (supplierBoxCostInput.isBlank() || supBoxDraft != null) &&
          (supPieceDraft != null || supBoxDraft != null)
        ) {
          val draftMapping = ProductSupplier(
            productId = formState.id,
            supplierId = activeSelectedSup?.id ?: 0L,
            purchaseCostPaise = supPieceDraft,
            purchaseCostPerBoxPaise = supBoxDraft
          )
          val draftSchedule = try {
            Result.success(PricingResolutionEngine.resolveSupplierSchedule(previewProduct, validUnit, draftMapping))
          } catch (e: Exception) {
            Result.failure(e)
          }
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = FigmaSoftTeal,
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = if (draftSchedule.isSuccess) {
                val sch = draftSchedule.getOrThrow()
                "Preview: Piece ${SubledgerCalculationEngine.formatPaise(sch.piece.ratePaise)} · Box ${SubledgerCalculationEngine.formatPaise(sch.box.ratePaise)} · Carton ${SubledgerCalculationEngine.formatPaise(sch.carton.ratePaise)}"
              } else {
                "Preview overflows supported amount range"
              },
              style = MaterialTheme.typography.labelSmall,
              color = if (draftSchedule.isSuccess) FigmaNavy else FigmaRed,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          FilterChip(
            selected = supplierPreferred,
            onClick = { supplierPreferred = !supplierPreferred },
            label = { Text("Preferred Supplier", fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal
            ),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("product_supplier_preferred_chip")
          )

          OutlinedButton(
            onClick = {
              val targetSup = allSuppliers.find { it.id == selectedMappingSupplierId } ?: allSuppliers.firstOrNull()
              if (targetSup == null) {
                supplierMappingError = "Please select a supplier."
                return@OutlinedButton
              }
              val parsedPieceCost = if (supplierCostInput.isBlank()) {
                null
              } else {
                SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
                  supplierCostInput,
                  allowNegative = false,
                  allowEmptyAsZero = false
                ) ?: run {
                  supplierMappingError = "Enter 0 or a valid positive supplier piece cost, or leave blank."
                  return@OutlinedButton
                }
              }
              val parsedBoxCost = if (supplierBoxCostInput.isBlank()) {
                null
              } else {
                SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
                  supplierBoxCostInput,
                  allowNegative = false,
                  allowEmptyAsZero = false
                ) ?: run {
                  supplierMappingError = "Enter 0 or a valid positive supplier box cost, or leave blank."
                  return@OutlinedButton
                }
              }
              if (parsedPieceCost == null && parsedBoxCost == null && supplierCodeInput.isBlank() && !supplierPreferred) {
                supplierMappingError = "Enter a Piece cost, Box cost, Supplier SKU, or mark Preferred."
                return@OutlinedButton
              }
              if (validUnit != null) {
                try {
                  PricingResolutionEngine.resolveSupplierSchedule(
                    previewProduct,
                    validUnit,
                    ProductSupplier(
                      productId = formState.id,
                      supplierId = targetSup.id,
                      purchaseCostPaise = parsedPieceCost,
                      purchaseCostPerBoxPaise = parsedBoxCost
                    )
                  )
                } catch (e: IllegalArgumentException) {
                  supplierMappingError = e.message ?: "Derived supplier carton cost overflows range."
                  return@OutlinedButton
                }
              }
              supplierMappingError = null
              onUpdateForm { current ->
                val existingEntry = current.supplierCosts.find { it.supplierId == targetSup.id }
                val updatedList = current.supplierCosts
                  .filter { it.supplierId != targetSup.id }
                  .map { if (supplierPreferred) it.copy(isPreferredSupplier = false) else it } +
                  ProductSupplier(
                    id = existingEntry?.id ?: 0L,
                    productId = current.id,
                    supplierId = targetSup.id,
                    supplierProductCode = supplierCodeInput.trim(),
                    purchaseCostPaise = parsedPieceCost,
                    isPreferredSupplier = supplierPreferred,
                    purchaseCostPerBoxPaise = parsedBoxCost
                  )
                current.copy(supplierCosts = updatedList, errorMessage = null)
              }
              supplierCostInput = ""
              supplierBoxCostInput = ""
              supplierCodeInput = ""
              supplierPreferred = false
            },
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("add_supplier_cost_btn")
          ) {
            Text("+ Map Cost", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
          }
        }

        FormErrorBanner(errorMessage = supplierMappingError, testTagValue = "product_supplier_mapping_error")

        if (formState.supplierCosts.isNotEmpty()) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            formState.supplierCosts.forEach { sc ->
              val supName = allSuppliers.find { it.id == sc.supplierId }?.name ?: "Supplier #${sc.supplierId}"
              val resolvedSup = if (validUnit != null) {
                try {
                  PricingResolutionEngine.resolveSupplierSchedule(previewProduct, validUnit, sc)
                } catch (_: Exception) {
                  null
                }
              } else null
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = FigmaBackground,
                modifier = Modifier
                  .fillMaxWidth()
                  .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                      Text(
                        text = supName,
                        style = MaterialTheme.typography.labelLarge,
                        color = FigmaInk
                      )
                      if (sc.isPreferredSupplier) {
                        Icon(
                          imageVector = Icons.Default.Star,
                          contentDescription = "Preferred",
                          tint = FigmaAmber,
                          modifier = Modifier.size(14.dp)
                        )
                      }
                    }
                    val costParts = listOfNotNull(
                      sc.purchaseCostPaise?.let { "${SubledgerCalculationEngine.formatPaise(it)}/pc" },
                      sc.purchaseCostPerBoxPaise?.let { "${SubledgerCalculationEngine.formatPaise(it)}/box" }
                    )
                    Text(
                      text = "Set: ${costParts.joinToString(" · ").ifBlank { "Product default" }}" +
                        if (sc.supplierProductCode.isNotBlank()) " · Code: ${sc.supplierProductCode}" else "",
                      style = MaterialTheme.typography.bodySmall,
                      color = FigmaMuted
                    )
                    resolvedSup?.let { sch ->
                      Text(
                        text = "Effective: ${SubledgerCalculationEngine.formatPaise(sch.piece.ratePaise)}/pc · ${SubledgerCalculationEngine.formatPaise(sch.box.ratePaise)}/box · ${SubledgerCalculationEngine.formatPaise(sch.carton.ratePaise)}/ctn",
                        style = MaterialTheme.typography.labelSmall,
                        color = FigmaTeal
                      )
                    }
                  }
                  Row {
                    IconButton(
                      onClick = {
                        selectedMappingSupplierId = sc.supplierId
                        supplierCostInput = sc.purchaseCostPaise?.let { SubledgerCalculationEngine.formatPaiseForInput(it) } ?: ""
                        supplierBoxCostInput = sc.purchaseCostPerBoxPaise?.let { SubledgerCalculationEngine.formatPaiseForInput(it) } ?: ""
                        supplierCodeInput = sc.supplierProductCode
                        supplierPreferred = sc.isPreferredSupplier
                        supplierMappingError = null
                      },
                      modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("edit_supplier_cost_${sc.supplierId}")
                    ) {
                      Icon(Icons.Default.Edit, contentDescription = "Edit supplier mapping", tint = FigmaTeal)
                    }
                    IconButton(
                      onClick = {
                        onUpdateForm { current ->
                          current.copy(supplierCosts = current.supplierCosts.filterNot { it.supplierId == sc.supplierId })
                        }
                      },
                      modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("remove_supplier_cost_${sc.supplierId}")
                    ) {
                      Icon(Icons.Default.Delete, contentDescription = "Remove supplier mapping", tint = FigmaRed)
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  if (showSupplierPicker && allSuppliers.isNotEmpty()) {
    EntitySearchSelectorDialog(
      title = "Select Supplier",
      options = allSuppliers.map { sup ->
        SearchPickerOption(
          item = sup,
          id = sup.id,
          title = sup.name,
          subtitle = sup.contactPerson.ifBlank { sup.phoneNumber },
          badge = "Terms ${sup.creditTermsDays}d"
        )
      },
      selectedId = selectedMappingSupplierId,
      searchTag = "product_supplier_picker_search",
      itemTagPrefix = "product_supplier_option",
      onDismiss = { showSupplierPicker = false },
      onSelect = { sup ->
        selectedMappingSupplierId = sup.id
        val existingEntry = formState.supplierCosts.find { it.supplierId == sup.id }
        if (existingEntry != null) {
          supplierCostInput = existingEntry.purchaseCostPaise?.let { SubledgerCalculationEngine.formatPaiseForInput(it) } ?: ""
          supplierBoxCostInput = existingEntry.purchaseCostPerBoxPaise?.let { SubledgerCalculationEngine.formatPaiseForInput(it) } ?: ""
          supplierCodeInput = existingEntry.supplierProductCode
          supplierPreferred = existingEntry.isPreferredSupplier
        } else {
          supplierCostInput = ""
          supplierBoxCostInput = ""
          supplierCodeInput = ""
          supplierPreferred = false
        }
        supplierMappingError = null
        showSupplierPicker = false
      }
    )
  }

  if (formState.pendingZeroPriceConfirmations.isNotEmpty()) {
    ZeroPriceConfirmationDialog(
      zeroPriceLabels = formState.pendingZeroPriceConfirmations,
      onConfirm = onConfirmZeroPriceSave,
      onDismiss = onDismissZeroPriceDialog
    )
  }
}

