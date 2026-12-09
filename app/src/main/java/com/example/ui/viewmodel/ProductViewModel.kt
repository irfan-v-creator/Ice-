package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.InventoryRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.InventoryValuationSummary
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.engine.UnitConversionEngine
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

val PREDEFINED_PRODUCT_CATEGORIES = listOf(
  "Sticks/Bars",
  "Cones",
  "Cups",
  "Family Tubs",
  "Bulk Packs",
  "Other"
)

data class ProductFormState(
  val id: Long = 0,
  val createdAt: Long = System.currentTimeMillis(),
  val name: String = "",
  val sku: String = "",
  val category: String = "",
  val isCreatingNewCategory: Boolean = false,
  val purchasePriceRupees: String = "",
  val purchaseBoxPriceRupees: String = "",
  val sellingPriceRupees: String = "",
  val sellingBoxPriceRupees: String = "",
  val minStockPieces: String = "10",
  val piecesPerBox: String = "10",
  val boxesPerCarton: String = "10",
  val supplierCosts: List<ProductSupplier> = emptyList(),
  val initialZeroPriceKeys: Set<String> = emptySet(),
  val pendingZeroPriceConfirmations: List<String> = emptyList(),
  val isLoadingDetails: Boolean = false,
  val errorMessage: String? = null,
  val isSaving: Boolean = false
)

class ProductViewModel(
  private val productRepository: ProductRepository,
  private val supplierRepository: SupplierRepository,
  private val inventoryRepository: InventoryRepository? = null
) : ViewModel() {

  val searchQuery = MutableStateFlow("")
  val selectedCategory = MutableStateFlow("All")

  val allSuppliers: StateFlow<List<Supplier>> = supplierRepository.allActiveSuppliers
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  val allProductUnits: StateFlow<Map<Long, ProductUnit>> = productRepository.allProductUnits
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

  val inventoryValuation: StateFlow<InventoryValuationSummary> =
    (inventoryRepository?.allStockedBatches ?: flowOf(emptyList()))
      .map { batches -> FefoInventoryEngine.calculateInventoryValuation(batches) }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        InventoryValuationSummary(0, 0, 0L, 0L)
      )

  val hasAnyCatalogProducts: StateFlow<Boolean> = productRepository.activeProductCount
    .map { it > 0 }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

  val customCatalogCategories: StateFlow<List<String>> = productRepository.allActiveProducts
    .map { list ->
      val seen = HashSet<String>()
      PREDEFINED_PRODUCT_CATEGORIES.forEach { seen.add(it.lowercase()) }
      buildList {
        list.map { it.category.trim() }
          .filter { it.isNotEmpty() }
          .forEach { cat ->
            if (seen.add(cat.lowercase())) {
              add(cat)
            }
          }
      }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  val filterCategories: StateFlow<List<String>> = productRepository.allActiveProducts
    .map { list ->
      val seen = HashSet<String>()
      val merged = mutableListOf<String>()
      (PREDEFINED_PRODUCT_CATEGORIES + list.map { it.category.trim() }.filter { it.isNotEmpty() }).forEach { cat ->
        if (seen.add(cat.lowercase())) {
          merged.add(cat)
        }
      }
      listOf("All") + merged
    }
    .stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(5000),
      listOf("All") + PREDEFINED_PRODUCT_CATEGORIES
    )

  @OptIn(ExperimentalCoroutinesApi::class)
  val products: StateFlow<List<Product>> = searchQuery.flatMapLatest { query ->
    productRepository.searchProducts(query)
  }.combine(selectedCategory) { list, category ->
    if (category == "All") list else list.filter { it.category.equals(category, ignoreCase = true) }
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  private val _formState = MutableStateFlow(ProductFormState())
  val formState: StateFlow<ProductFormState> = _formState.asStateFlow()

  fun onSearchQueryChanged(newQuery: String) {
    searchQuery.value = newQuery
  }

  fun onCategorySelected(category: String) {
    selectedCategory.value = category
  }

  fun openAddDialog() {
    _formState.value = ProductFormState()
  }

  fun openEditDialog(product: Product) {
    val initialZeroKeys = buildSet {
      if (product.defaultPurchasePricePaise == 0L) add("PROD_PURCHASE_PIECE")
      if (product.defaultPurchasePricePerBoxPaise == 0L) add("PROD_PURCHASE_BOX")
      if (product.defaultSellingPricePaise == 0L) add("PROD_SELL_PIECE")
      if (product.defaultSellingPricePerBoxPaise == 0L) add("PROD_SELL_BOX")
    }
    _formState.value = ProductFormState(
      id = product.id,
      createdAt = product.createdAt,
      name = product.name,
      sku = product.sku,
      category = product.category,
      isCreatingNewCategory = false,
      purchasePriceRupees = SubledgerCalculationEngine.formatPaiseForInput(product.defaultPurchasePricePaise),
      purchaseBoxPriceRupees = product.defaultPurchasePricePerBoxPaise?.let {
        SubledgerCalculationEngine.formatPaiseForInput(it)
      } ?: "",
      sellingPriceRupees = SubledgerCalculationEngine.formatPaiseForInput(product.defaultSellingPricePaise),
      sellingBoxPriceRupees = product.defaultSellingPricePerBoxPaise?.let {
        SubledgerCalculationEngine.formatPaiseForInput(it)
      } ?: "",
      minStockPieces = product.minStockLevelPieces.toString(),
      initialZeroPriceKeys = initialZeroKeys,
      isLoadingDetails = true
    )

    viewModelScope.launch {
      try {
        val existingUnit = productRepository.getUnitForProductSync(product.id)
        val existingSuppliers = productRepository.getSuppliersForProductSync(product.id)
        if (_formState.value.id == product.id) {
          val supZeroKeys = buildSet {
            addAll(_formState.value.initialZeroPriceKeys)
            existingSuppliers.forEach { sc ->
              if (sc.purchaseCostPaise == 0L) add("SUP_PIECE_${sc.supplierId}")
              if (sc.purchaseCostPerBoxPaise == 0L) add("SUP_BOX_${sc.supplierId}")
            }
          }
          _formState.value = _formState.value.copy(
            piecesPerBox = (existingUnit?.piecesPerBox ?: 10).toString(),
            boxesPerCarton = (existingUnit?.boxesPerCarton ?: 10).toString(),
            supplierCosts = existingSuppliers,
            initialZeroPriceKeys = supZeroKeys,
            isLoadingDetails = false
          )
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (_formState.value.id == product.id) {
          _formState.value = _formState.value.copy(
            isLoadingDetails = false,
            errorMessage = "Failed to load unit conversions: ${e.message}"
          )
        }
      }
    }
  }

  fun updateForm(transform: (ProductFormState) -> ProductFormState) {
    _formState.value = transform(_formState.value)
  }

  fun dismissZeroPriceConfirmation() {
    _formState.value = _formState.value.copy(pendingZeroPriceConfirmations = emptyList())
  }

  fun saveProduct(confirmZeroPrices: Boolean = false, onSuccess: () -> Unit) {
    val state = _formState.value
    if (state.isSaving || state.isLoadingDetails) return

    if (state.name.isBlank()) {
      _formState.value = state.copy(errorMessage = "Product name cannot be empty")
      return
    }
    val cleanCategory = state.category.trim()
    if (cleanCategory.isEmpty()) {
      _formState.value = state.copy(errorMessage = "Please select or enter a product category")
      return
    }

    val existingKnownCategories = PREDEFINED_PRODUCT_CATEGORIES + customCatalogCategories.value
    if (state.isCreatingNewCategory && existingKnownCategories.any { it.equals(cleanCategory, ignoreCase = true) }) {
      _formState.value = state.copy(
        errorMessage = "Category \"$cleanCategory\" already exists. Select it from the list above or enter a unique category name."
      )
      return
    }

    val piecesPerBox = state.piecesPerBox.trim().toIntOrNull()
    val boxesPerCarton = state.boxesPerCarton.trim().toIntOrNull()
    if (piecesPerBox == null || boxesPerCarton == null) {
      _formState.value = state.copy(errorMessage = "Unit ratios must be valid whole numbers (>= 1)")
      return
    }

    try {
      UnitConversionEngine.validateRatios(piecesPerBox, boxesPerCarton)
      UnitConversionEngine.derivePiecesPerCarton(piecesPerBox, boxesPerCarton)
    } catch (e: Exception) {
      _formState.value = state.copy(errorMessage = e.message ?: "Invalid unit conversion ratios")
      return
    }

    if (state.purchasePriceRupees.isBlank()) {
      _formState.value = state.copy(
        errorMessage = "Purchase Price / Piece is required (enter 0 for free or promotional items)."
      )
      return
    }
    val purchasePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
      state.purchasePriceRupees,
      allowNegative = false,
      allowEmptyAsZero = false
    )
    if (purchasePaise == null) {
      _formState.value = state.copy(
        errorMessage = "Invalid Purchase Price / Piece. Enter 0 or a positive amount (up to 2 decimal places)."
      )
      return
    }

    val purchaseBoxPaise = if (state.purchaseBoxPriceRupees.isBlank()) {
      null
    } else {
      SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
        state.purchaseBoxPriceRupees,
        allowNegative = false,
        allowEmptyAsZero = false
      ) ?: run {
        _formState.value = state.copy(
          errorMessage = "Invalid Purchase Price / Box. Leave blank or enter a non-negative amount (up to 2 decimal places)."
        )
        return
      }
    }

    if (state.sellingPriceRupees.isBlank()) {
      _formState.value = state.copy(
        errorMessage = "Selling Price / Piece is required (enter 0 for free or promotional items)."
      )
      return
    }
    val sellingPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
      state.sellingPriceRupees,
      allowNegative = false,
      allowEmptyAsZero = false
    )
    if (sellingPaise == null) {
      _formState.value = state.copy(
        errorMessage = "Invalid Selling Price / Piece. Enter 0 or a positive amount (up to 2 decimal places)."
      )
      return
    }

    val sellingBoxPaise = if (state.sellingBoxPriceRupees.isBlank()) {
      null
    } else {
      SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
        state.sellingBoxPriceRupees,
        allowNegative = false,
        allowEmptyAsZero = false
      ) ?: run {
        _formState.value = state.copy(
          errorMessage = "Invalid Selling Price / Box. Leave blank or enter a non-negative amount (up to 2 decimal places)."
        )
        return
      }
    }

    val minStock = if (state.minStockPieces.isBlank()) 0 else state.minStockPieces.trim().toIntOrNull()
    if (minStock == null || minStock < 0) {
      _formState.value = state.copy(errorMessage = "Minimum stock alert must be 0 or greater")
      return
    }

    val productCandidate = Product(
      id = state.id,
      name = state.name.trim(),
      sku = state.sku.trim(),
      category = cleanCategory,
      defaultPurchasePricePaise = purchasePaise,
      defaultSellingPricePaise = sellingPaise,
      minStockLevelPieces = minStock,
      createdAt = state.createdAt,
      defaultPurchasePricePerBoxPaise = purchaseBoxPaise,
      defaultSellingPricePerBoxPaise = sellingBoxPaise
    )
    val unitCandidate = ProductUnit(productId = state.id, piecesPerBox = piecesPerBox, boxesPerCarton = boxesPerCarton)

    try {
      PricingResolutionEngine.resolveSupplierUnitCost(productCandidate, unitCandidate, null, UnitType.CARTON)
      PricingResolutionEngine.resolveCustomerUnitPrice(productCandidate, unitCandidate, null, UnitType.CARTON)
      state.supplierCosts.forEach { sc ->
        PricingResolutionEngine.resolveSupplierUnitCost(productCandidate, unitCandidate, sc, UnitType.CARTON)
      }
    } catch (e: IllegalArgumentException) {
      _formState.value = state.copy(errorMessage = e.message ?: "Derived Box or Carton price overflows allowed range.")
      return
    }

    if (!confirmZeroPrices) {
      val suppliersById = allSuppliers.value.associateBy { it.id }
      val zeroLabels = buildList {
        if (purchasePaise == 0L && "PROD_PURCHASE_PIECE" !in state.initialZeroPriceKeys) {
          add("Purchase Price / Piece: ₹0.00")
        }
        if (purchaseBoxPaise == 0L && "PROD_PURCHASE_BOX" !in state.initialZeroPriceKeys) {
          add("Purchase Price / Box: ₹0.00")
        }
        if (sellingPaise == 0L && "PROD_SELL_PIECE" !in state.initialZeroPriceKeys) {
          add("Selling Price / Piece: ₹0.00")
        }
        if (sellingBoxPaise == 0L && "PROD_SELL_BOX" !in state.initialZeroPriceKeys) {
          add("Selling Price / Box: ₹0.00")
        }
        state.supplierCosts.forEach { sc ->
          val supName = suppliersById[sc.supplierId]?.name ?: "Supplier #${sc.supplierId}"
          if (sc.purchaseCostPaise == 0L && "SUP_PIECE_${sc.supplierId}" !in state.initialZeroPriceKeys) {
            add("$supName Piece Cost: ₹0.00")
          }
          if (sc.purchaseCostPerBoxPaise == 0L && "SUP_BOX_${sc.supplierId}" !in state.initialZeroPriceKeys) {
            add("$supName Box Cost: ₹0.00")
          }
        }
      }
      if (zeroLabels.isNotEmpty()) {
        _formState.value = state.copy(
          pendingZeroPriceConfirmations = zeroLabels,
          errorMessage = null
        )
        return
      }
    }

    viewModelScope.launch {
      _formState.value = _formState.value.copy(
        isSaving = true,
        errorMessage = null,
        pendingZeroPriceConfirmations = emptyList()
      )
      try {
        // Also re-check against live repository snapshot before writing to block stale duplicate custom categories
        if (state.isCreatingNewCategory) {
          val liveCats = productRepository.allActiveProducts.firstOrNull().orEmpty()
            .map { it.category.trim() }
            .filter { it.isNotEmpty() }
          if ((PREDEFINED_PRODUCT_CATEGORIES + liveCats).any { it.equals(cleanCategory, ignoreCase = true) }) {
            _formState.value = _formState.value.copy(
              isSaving = false,
              errorMessage = "Category \"$cleanCategory\" already exists. Select it from the list above or enter a unique category name."
            )
            return@launch
          }
        }
        productRepository.saveProductWithUnit(
          product = productCandidate,
          piecesPerBox = piecesPerBox,
          boxesPerCarton = boxesPerCarton,
          supplierCosts = state.supplierCosts,
          replaceSupplierCosts = true
        )
        _formState.value = ProductFormState()
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _formState.value = _formState.value.copy(isSaving = false, errorMessage = e.message ?: "Error saving product")
      }
    }
  }

  fun deleteProduct(productId: Long) {
    viewModelScope.launch {
      try {
        productRepository.softDelete(productId)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _formState.value = _formState.value.copy(errorMessage = "Error deleting product: ${e.message}")
      }
    }
  }

  class Factory(
    private val productRepository: ProductRepository,
    private val supplierRepository: SupplierRepository,
    private val inventoryRepository: InventoryRepository? = null
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return ProductViewModel(productRepository, supplierRepository, inventoryRepository) as T
    }
  }
}
