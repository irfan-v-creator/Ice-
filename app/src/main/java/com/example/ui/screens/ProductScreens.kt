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
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.Supplier
import com.example.ui.components.CurrencyText
import com.example.ui.components.EmptyStateView
import com.example.ui.components.EntitySearchSelectorDialog
import com.example.ui.components.EntitySearchSelectorField
import com.example.ui.components.FormErrorBanner
import com.example.ui.components.FormSectionCard
import com.example.ui.components.FullScreenFormModal
import com.example.ui.components.SearchPickerOption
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
        .padding(horizontal = 24.dp, vertical = 16.dp)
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
                shape = RoundedCornerShape(12.dp)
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
                modifier = Modifier.testTag("clear_product_filters_btn")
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
      onDismiss = { showDialog = false },
      onSave = {
        viewModel.saveProduct {
          showDialog = false
        }
      },
      onUpdateForm = viewModel::updateForm
    )
  }
}

@Composable
fun ProductCard(
  product: Product,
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
          IconButton(onClick = onEdit) {
            Icon(Icons.Default.Edit, contentDescription = "Edit", tint = FigmaTeal)
          }
          IconButton(onClick = onDelete) {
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
            text = "Purchase Cost",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          CurrencyText(paise = product.defaultPurchasePricePaise, fontSize = 14)
        }

        Column {
          Text(
            text = "Selling Price",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          CurrencyText(paise = product.defaultSellingPricePaise, fontSize = 14, isReceivable = true)
        }

        Column {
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
  onUpdateForm: ((com.example.ui.viewmodel.ProductFormState) -> com.example.ui.viewmodel.ProductFormState) -> Unit
) {
  val piecesBox = (formState.piecesPerBox.toIntOrNull() ?: 1).coerceAtLeast(1)
  val boxCtn = (formState.boxesPerCarton.toIntOrNull() ?: 1).coerceAtLeast(1)
  val totalPiecesInCtn = piecesBox * boxCtn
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
  var supplierPreferred by remember(formState.id) { mutableStateOf(false) }
  var supplierMappingError by remember(formState.id) { mutableStateOf<String?>(null) }

  val costPaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
    formState.purchasePriceRupees,
    allowNegative = false,
    allowEmptyAsZero = true
  ) ?: 0L
  val sellPaisePreview = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
    formState.sellingPriceRupees,
    allowNegative = false,
    allowEmptyAsZero = true
  ) ?: 0L
  val profitPerPiece = sellPaisePreview - costPaisePreview
  val marginPercentStr = if (sellPaisePreview > 0L) {
    BigDecimal(profitPerPiece * 100L)
      .divide(BigDecimal(sellPaisePreview), 1, RoundingMode.HALF_UP)
      .toPlainString()
  } else "0.0"

  FullScreenFormModal(
    title = if (formState.id == 0L) "Add New Product" else "Edit Product",
    subtitle = "Catalog details, packaging ratios & supplier costs",
    primaryButtonText = when {
      formState.isSaving -> "Saving..."
      formState.isLoadingDetails -> "Loading..."
      else -> "Save Product"
    },
    primaryEnabled = !formState.isSaving && !formState.isLoadingDetails,
    primaryTestTag = "save_product_btn",
    modalTestTag = "product_form_modal",
    onDismiss = onDismiss,
    onPrimaryClick = onSave
  ) {
    FormErrorBanner(errorMessage = formState.errorMessage, testTagValue = "product_form_error")

    FormSectionCard(
      title = "1. Product Identity & Category",
      subtitle = "Required catalog classification"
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
        label = { Text("SKU / Product Code *") },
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
      title = "2. Pricing & Margin",
      subtitle = "Default rates per single piece"
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = formState.purchasePriceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(purchasePriceRupees = it, errorMessage = null) } },
          label = { Text("Cost Price (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("product_cost_input")
        )
        OutlinedTextField(
          value = formState.sellingPriceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(sellingPriceRupees = it, errorMessage = null) } },
          label = { Text("Sell Price (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("product_price_input")
        )
      }

      if (costPaisePreview > 0L || sellPaisePreview > 0L) {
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
      title = "3. Packaging & Stock Alert",
      subtitle = "Configure Box & Carton conversion ratios"
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = formState.piecesPerBox,
          onValueChange = { onUpdateForm { s -> s.copy(piecesPerBox = it, errorMessage = null) } },
          label = { Text("Pieces / Box (>= 1)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("pieces_per_box_input")
        )
        OutlinedTextField(
          value = formState.boxesPerCarton,
          onValueChange = { onUpdateForm { s -> s.copy(boxesPerCarton = it, errorMessage = null) } },
          label = { Text("Boxes / Carton (>= 1)") },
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
            text = "1 Carton = $boxCtn Boxes = $totalPiecesInCtn Pieces",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = FigmaTeal
          )
          if (sellPaisePreview > 0L) {
            val boxRate = sellPaisePreview * piecesBox.toLong()
            val ctnRate = sellPaisePreview * totalPiecesInCtn.toLong()
            Text(
              text = "Default Sell Rates: Box ${SubledgerCalculationEngine.formatPaise(boxRate)} · Carton ${SubledgerCalculationEngine.formatPaise(ctnRate)}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaNavy
            )
          }
        }
      }

      OutlinedTextField(
        value = formState.minStockPieces,
        onValueChange = { onUpdateForm { s -> s.copy(minStockPieces = it, errorMessage = null) } },
        label = { Text("Min Stock Alert (Pieces)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
      )
    }

    if (allSuppliers.isNotEmpty()) {
      FormSectionCard(
        title = "4. Supplier Cost Mapping (Optional)",
        subtitle = "Track factory-specific rates & preferred suppliers",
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
            label = { Text("Supplier Cost (₹/pc)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier
              .weight(1f)
              .testTag("product_supplier_cost_input")
          )
          OutlinedTextField(
            value = supplierCodeInput,
            onValueChange = { supplierCodeInput = it },
            label = { Text("Supplier SKU") },
            singleLine = true,
            modifier = Modifier
              .weight(1f)
              .testTag("product_supplier_code_input")
          )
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
            modifier = Modifier.testTag("product_supplier_preferred_chip")
          )

          OutlinedButton(
            onClick = {
              val targetSup = allSuppliers.find { it.id == selectedMappingSupplierId } ?: allSuppliers.firstOrNull()
              val parsedCost = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
                supplierCostInput,
                allowNegative = false,
                allowEmptyAsZero = false
              )
              if (targetSup == null) {
                supplierMappingError = "Please select a supplier."
                return@OutlinedButton
              }
              if (parsedCost == null || parsedCost <= 0L) {
                supplierMappingError = "Enter a valid positive supplier cost per piece."
                return@OutlinedButton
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
                    purchaseCostPaise = parsedCost,
                    isPreferredSupplier = supplierPreferred
                  )
                current.copy(supplierCosts = updatedList, errorMessage = null)
              }
              supplierCostInput = ""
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
                      text = "Cost: ${costParts.joinToString(" · ").ifBlank { "Not set" }}" +
                        if (sc.supplierProductCode.isNotBlank()) " · Code: ${sc.supplierProductCode}" else "",
                      style = MaterialTheme.typography.bodySmall,
                      color = FigmaMuted
                    )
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
        showSupplierPicker = false
      }
    )
  }
}
