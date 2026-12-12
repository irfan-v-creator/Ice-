package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.InventoryRepository
import com.example.data.repository.ProductRepository
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductUnit
import com.example.domain.model.StockMovement
import com.example.domain.model.StockMovementType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class StockAlertFilter(val label: String) {
  ALL("All Stock"),
  LOW_STOCK("Low Stock"),
  EXPIRING_SOON("Expiring Soon"),
  EXPIRED("Expired Stock")
}

data class ProductStockSummary(
  val product: Product,
  val unit: ProductUnit?,
  val totalPiecesInStock: Int,
  val batches: List<ProductBatch>,
  val isLowStock: Boolean,
  val hasExpiredStock: Boolean,
  val nearExpiryBatchCount: Int,
  val expiredBatchCount: Int = 0
)

data class InventoryUiState(
  val stockSummaries: List<ProductStockSummary> = emptyList(),
  val recentMovements: List<StockMovement> = emptyList(),
  val totalStockValuePaise: Long = 0L,
  val sellableStockValuePaise: Long = 0L,
  val expiredStockValuePaise: Long = 0L,
  val lowStockItemCount: Int = 0,
  val expiringBatchCount: Int = 0,
  val expiredBatchCount: Int = 0,
  val searchQuery: String = "",
  val selectedTab: Int = 0, // 0: Stock by Product, 1: Movement History
  val alertFilter: StockAlertFilter = StockAlertFilter.ALL
)

class InventoryViewModel(
  private val inventoryRepo: InventoryRepository,
  private val productRepo: ProductRepository
) : ViewModel() {

  private val _searchQuery = MutableStateFlow("")
  val searchQuery = _searchQuery.asStateFlow()

  private val _selectedTab = MutableStateFlow(0)
  val selectedTab = _selectedTab.asStateFlow()

  private val _alertFilter = MutableStateFlow(StockAlertFilter.ALL)
  val alertFilter: StateFlow<StockAlertFilter> = _alertFilter.asStateFlow()

  private val _isAdjusting = MutableStateFlow(false)
  val isAdjusting: StateFlow<Boolean> = _isAdjusting.asStateFlow()

  val uiState: StateFlow<InventoryUiState> = combine(
    productRepo.allProductsIncludingArchived,
    inventoryRepo.allStockedBatches,
    inventoryRepo.recentMovements,
    combine(_searchQuery, _selectedTab, _alertFilter) { query, tab, filter -> Triple(query, tab, filter) }
  ) { allProducts, allBatches, movements, (query, tab, filter) ->
    val now = System.currentTimeMillis()
    val batchesByProduct = allBatches.groupBy { it.productId }
    val visibleProducts = allProducts.filter { it.isActive || it.id in batchesByProduct.keys }

    val summaries = visibleProducts.map { product ->
      val batches = batchesByProduct[product.id] ?: emptyList()
      val totalPieces = batches.sumOf { it.currentQuantityPieces }
      val isLowStock = product.isActive && FefoInventoryEngine.isProductLowStock(product, batches, now)
      val expiredBatches = FefoInventoryEngine.getExpiredBatches(batches, now)
      val nearExpiryCount = FefoInventoryEngine.getExpiringBatches(batches, 7, now).size

      ProductStockSummary(
        product = product,
        unit = null,
        totalPiecesInStock = totalPieces,
        batches = batches,
        isLowStock = isLowStock,
        hasExpiredStock = expiredBatches.isNotEmpty(),
        nearExpiryBatchCount = nearExpiryCount,
        expiredBatchCount = expiredBatches.size
      )
    }

    val alertFilteredSummaries = when (filter) {
      StockAlertFilter.ALL -> summaries.filter { it.product.isActive }
      StockAlertFilter.LOW_STOCK -> summaries.filter { it.isLowStock }
      StockAlertFilter.EXPIRING_SOON -> summaries.filter { it.nearExpiryBatchCount > 0 }
      StockAlertFilter.EXPIRED -> summaries.filter { it.hasExpiredStock }
    }

    val filteredSummaries = if (query.isBlank()) {
      alertFilteredSummaries
    } else {
      alertFilteredSummaries.filter {
        it.product.name.contains(query, ignoreCase = true) ||
        it.product.sku.contains(query, ignoreCase = true) ||
        it.product.category.contains(query, ignoreCase = true)
      }
    }

    val valuation = FefoInventoryEngine.calculateInventoryValuation(allBatches, now)
    val lowStockCount = summaries.count { it.isLowStock }
    val totalExpiring = FefoInventoryEngine.getExpiringBatches(allBatches, 7, now).size
    val totalExpired = FefoInventoryEngine.getExpiredBatches(allBatches, now).size

    InventoryUiState(
      stockSummaries = filteredSummaries,
      recentMovements = movements,
      totalStockValuePaise = valuation.sellableValuePaise,
      sellableStockValuePaise = valuation.sellableValuePaise,
      expiredStockValuePaise = valuation.expiredValuePaise,
      lowStockItemCount = lowStockCount,
      expiringBatchCount = totalExpiring,
      expiredBatchCount = totalExpired,
      searchQuery = query,
      selectedTab = tab,
      alertFilter = filter
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = InventoryUiState()
  )

  fun setSearchQuery(query: String) {
    _searchQuery.value = query
  }

  fun setSelectedTab(tab: Int) {
    _selectedTab.value = tab
  }

  fun setAlertFilter(filter: StockAlertFilter) {
    _alertFilter.value = filter
  }

  suspend fun getRestorableManualRemovalPieces(batchId: Long): Int {
    return inventoryRepo.getRestorableManualRemovalPiecesSync(batchId)
  }

  fun adjustStock(
    batchId: Long,
    quantityPieces: Int,
    reason: String,
    idempotencyKey: String? = null,
    onDone: () -> Unit = {},
    onError: (String) -> Unit = {}
  ) {
    if (_isAdjusting.value) return
    viewModelScope.launch {
      _isAdjusting.value = true
      try {
        inventoryRepo.adjustStock(
          batchId = batchId,
          adjustmentPieces = quantityPieces,
          reason = reason,
          movementType = StockMovementType.STOCK_ADJUSTMENT,
          idempotencyKey = idempotencyKey
        )
        onDone()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError(e.message ?: "Failed to adjust stock")
      } finally {
        _isAdjusting.value = false
      }
    }
  }

  class Factory(
    private val inventoryRepo: InventoryRepository,
    private val productRepo: ProductRepository
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return InventoryViewModel(inventoryRepo, productRepo) as T
    }
  }
}
