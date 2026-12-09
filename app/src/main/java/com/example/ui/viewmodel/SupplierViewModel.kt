package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.ProductRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.Supplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SupplierWithBalance(
  val supplier: Supplier,
  val outstandingPayablePaise: Long,
  val availableAdvancePaise: Long = 0L
)

data class SupplierFormState(
  val id: Long = 0,
  val createdAt: Long = System.currentTimeMillis(),
  val name: String = "",
  val contactPerson: String = "",
  val phoneNumber: String = "",
  val address: String = "",
  val openingBalanceRupees: String = "0",
  val openingBalanceIsAdvance: Boolean = false,
  val openingBalanceDate: Long = System.currentTimeMillis(),
  val openingBalanceEditReason: String = "",
  val creditTermsDays: String = "15",
  val creditLimitRupees: String = "0",
  val productPieceCosts: Map<Long, String> = emptyMap(),
  val productBoxCosts: Map<Long, String> = emptyMap(),
  val productSupplierCodes: Map<Long, String> = emptyMap(),
  val preferredProductIds: Set<Long> = emptySet(),
  val initialZeroPriceKeys: Set<String> = emptySet(),
  val pendingZeroPriceConfirmations: List<String> = emptyList(),
  val isLoadingDetails: Boolean = false,
  val errorMessage: String? = null,
  val isSaving: Boolean = false
)

data class SupplierListSummary(
  val totalActivePayablesPaise: Long = 0L,
  val totalArchivedPayablesPaise: Long = 0L,
  val totalAllPayablesPaise: Long = 0L,
  val totalAllAdvancesPaise: Long = 0L,
  val archivedCount: Int = 0
)

class SupplierViewModel(
  private val supplierRepository: SupplierRepository,
  private val subledgerRepository: SubledgerRepository,
  private val productRepository: ProductRepository? = null
) : ViewModel() {

  val searchQuery = MutableStateFlow("")
  val includeArchived = MutableStateFlow(false)

  val allProducts: StateFlow<List<Product>> = (productRepository?.allActiveProducts ?: flowOf(emptyList()))
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  val allProductUnits: StateFlow<Map<Long, ProductUnit>> = (productRepository?.allProductUnits ?: flowOf(emptyMap()))
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

  val suppliersWithBalance: StateFlow<List<SupplierWithBalance>> = combine(
    supplierRepository.allSuppliersIncludingArchived,
    searchQuery,
    includeArchived,
    subledgerRepository.allEntries,
    subledgerRepository.getAllActiveAllocationsByPartyType(PartyType.SUPPLIER)
  ) { allSuppliers, query, showArchived, entries, allocations ->
    val activeEntries = entries.filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }
    val entriesBySupplier = activeEntries.groupBy { it.partyId }
    val advancesBySupplier = allocations
      .filter { !it.isReversed && it.allocationType == PaymentAllocationType.ADVANCE }
      .groupBy { it.partyId }
      .mapValues { (_, list) -> list.sumOf { it.allocatedAmountPaise } }

    val q = query.trim().lowercase()
    allSuppliers
      .filter { sup ->
        (showArchived || sup.isActive) &&
          (q.isEmpty() ||
            sup.name.lowercase().contains(q) ||
            sup.contactPerson.lowercase().contains(q) ||
            sup.phoneNumber.lowercase().contains(q))
      }
      .map { supplier ->
        val partyEntries = entriesBySupplier[supplier.id] ?: emptyList()
        val payable = SubledgerCalculationEngine.calculateSupplierBalance(partyEntries)
        val advance = advancesBySupplier[supplier.id] ?: 0L
        SupplierWithBalance(supplier, payable, advance)
      }
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  val listSummary: StateFlow<SupplierListSummary> = combine(
    supplierRepository.allSuppliersIncludingArchived,
    subledgerRepository.allEntries,
    subledgerRepository.getAllActiveAllocationsByPartyType(PartyType.SUPPLIER)
  ) { allSuppliers, entries, allocations ->
    val activeSupplierIds = allSuppliers.filter { it.isActive }.map { it.id }.toSet()
    val entriesBySupplier = entries
      .filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }
      .groupBy { it.partyId }

    var activePay = 0L
    var archivedPay = 0L
    entriesBySupplier.forEach { (supId, partyEntries) ->
      val due = SubledgerCalculationEngine.calculateSupplierBalance(partyEntries).coerceAtLeast(0L)
      if (supId in activeSupplierIds) {
        activePay += due
      } else {
        archivedPay += due
      }
    }
    val totalAdvances = allocations
      .filter { !it.isReversed && it.allocationType == PaymentAllocationType.ADVANCE }
      .sumOf { it.allocatedAmountPaise }

    SupplierListSummary(
      totalActivePayablesPaise = activePay,
      totalArchivedPayablesPaise = archivedPay,
      totalAllPayablesPaise = activePay + archivedPay,
      totalAllAdvancesPaise = totalAdvances,
      archivedCount = allSuppliers.count { !it.isActive }
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SupplierListSummary())

  private val _formState = MutableStateFlow(SupplierFormState())
  val formState: StateFlow<SupplierFormState> = _formState.asStateFlow()

  fun onSearchQueryChanged(query: String) {
    searchQuery.value = query
  }

  fun toggleIncludeArchived() {
    includeArchived.value = !includeArchived.value
  }

  fun openAddDialog() {
    _formState.value = SupplierFormState()
  }

  fun openEditDialog(supplier: Supplier) {
    _formState.value = SupplierFormState(
      id = supplier.id,
      createdAt = supplier.createdAt,
      name = supplier.name,
      contactPerson = supplier.contactPerson,
      phoneNumber = supplier.phoneNumber,
      address = supplier.address,
      openingBalanceRupees = SubledgerCalculationEngine.formatPaiseForInput(kotlin.math.abs(supplier.openingBalancePaise)),
      openingBalanceIsAdvance = supplier.openingBalancePaise < 0L,
      openingBalanceDate = supplier.openingBalanceDate,
      openingBalanceEditReason = "",
      creditTermsDays = supplier.creditTermsDays.toString(),
      creditLimitRupees = SubledgerCalculationEngine.formatPaiseForInput(supplier.creditLimitPaise),
      isLoadingDetails = productRepository != null
    )

    if (productRepository != null) {
      viewModelScope.launch {
        try {
          val mappings = supplierRepository.getProductCostsForSupplierSync(supplier.id)
          val pieceMap = mappings.mapNotNull { sc ->
            sc.purchaseCostPaise?.let { sc.productId to SubledgerCalculationEngine.formatPaiseForInput(it) }
          }.toMap()
          val boxMap = mappings.mapNotNull { sc ->
            sc.purchaseCostPerBoxPaise?.let { sc.productId to SubledgerCalculationEngine.formatPaiseForInput(it) }
          }.toMap()
          val codeMap = mappings.mapNotNull { sc ->
            sc.supplierProductCode.takeIf { it.isNotBlank() }?.let { sc.productId to it }
          }.toMap()
          val preferredSet = mappings.filter { it.isPreferredSupplier }.map { it.productId }.toSet()
          val zeroKeys = buildSet {
            mappings.forEach { sc ->
              if (sc.purchaseCostPaise == 0L) add("SUP_PROD_PIECE_${sc.productId}")
              if (sc.purchaseCostPerBoxPaise == 0L) add("SUP_PROD_BOX_${sc.productId}")
            }
          }
          if (_formState.value.id == supplier.id) {
            _formState.value = _formState.value.copy(
              productPieceCosts = pieceMap,
              productBoxCosts = boxMap,
              productSupplierCodes = codeMap,
              preferredProductIds = preferredSet,
              initialZeroPriceKeys = zeroKeys,
              isLoadingDetails = false
            )
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          if (_formState.value.id == supplier.id) {
            _formState.value = _formState.value.copy(
              isLoadingDetails = false,
              errorMessage = "Failed to load supplier product costs: ${e.message}"
            )
          }
        }
      }
    }
  }

  fun updateForm(transform: (SupplierFormState) -> SupplierFormState) {
    _formState.value = transform(_formState.value)
  }

  fun setProductPieceCost(productId: Long, priceRupees: String) {
    val current = _formState.value.productPieceCosts.toMutableMap()
    if (priceRupees.isBlank()) current.remove(productId) else current[productId] = priceRupees
    _formState.value = _formState.value.copy(productPieceCosts = current, errorMessage = null)
  }

  fun setProductBoxCost(productId: Long, priceRupees: String) {
    val current = _formState.value.productBoxCosts.toMutableMap()
    if (priceRupees.isBlank()) current.remove(productId) else current[productId] = priceRupees
    _formState.value = _formState.value.copy(productBoxCosts = current, errorMessage = null)
  }

  fun setProductSupplierCode(productId: Long, code: String) {
    val current = _formState.value.productSupplierCodes.toMutableMap()
    if (code.isBlank()) current.remove(productId) else current[productId] = code
    _formState.value = _formState.value.copy(productSupplierCodes = current, errorMessage = null)
  }

  fun togglePreferredProduct(productId: Long) {
    val current = _formState.value.preferredProductIds.toMutableSet()
    if (!current.add(productId)) current.remove(productId)
    _formState.value = _formState.value.copy(preferredProductIds = current, errorMessage = null)
  }

  fun dismissZeroPriceConfirmation() {
    _formState.value = _formState.value.copy(pendingZeroPriceConfirmations = emptyList())
  }

  fun saveSupplier(confirmZeroPrices: Boolean = false, onSuccess: () -> Unit) {
    val state = _formState.value
    if (state.isSaving || state.isLoadingDetails) return

    if (state.name.isBlank()) {
      _formState.value = state.copy(errorMessage = "Supplier name cannot be empty")
      return
    }

    val parsedOpening = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
      state.openingBalanceRupees,
      allowNegative = true,
      allowEmptyAsZero = true
    )
    if (parsedOpening == null) {
      _formState.value = state.copy(errorMessage = "Invalid opening balance amount. Enter a valid number with up to 2 decimal places.")
      return
    }
    val openingPaise = when {
      parsedOpening < 0L -> parsedOpening
      state.openingBalanceIsAdvance -> -parsedOpening
      else -> parsedOpening
    }

    val creditLimitPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
      state.creditLimitRupees,
      allowNegative = false,
      allowEmptyAsZero = true
    )
    if (creditLimitPaise == null) {
      _formState.value = state.copy(errorMessage = "Invalid credit limit amount. Enter a non-negative number.")
      return
    }

    val termsDays = if (state.creditTermsDays.isBlank()) 15 else state.creditTermsDays.trim().toIntOrNull()
    if (termsDays == null || termsDays < 0) {
      _formState.value = state.copy(errorMessage = "Credit terms must be 0 or greater days")
      return
    }

    val productsById = allProducts.value.associateBy { it.id }
    val unitsById = allProductUnits.value
    val editedProductIds = (
      state.productPieceCosts.keys +
        state.productBoxCosts.keys +
        state.productSupplierCodes.keys +
        state.preferredProductIds
      ).distinct()

    val productCostEntries = mutableListOf<ProductSupplier>()
    val zeroLabels = mutableListOf<String>()

    for (productId in editedProductIds) {
      val pieceStr = state.productPieceCosts[productId].orEmpty()
      val boxStr = state.productBoxCosts[productId].orEmpty()
      val codeStr = state.productSupplierCodes[productId].orEmpty().trim()
      val isPreferred = productId in state.preferredProductIds

      if (pieceStr.isBlank() && boxStr.isBlank() && codeStr.isEmpty() && !isPreferred) continue

      val product = productsById[productId]
      val prodLabel = product?.name ?: "Product #$productId"

      val piecePaise = if (pieceStr.isBlank()) {
        null
      } else {
        SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
          pieceStr,
          allowNegative = false,
          allowEmptyAsZero = false
        ) ?: run {
          _formState.value = state.copy(
            errorMessage = "Invalid piece cost '$pieceStr' for $prodLabel. Enter 0 or a positive amount, or leave blank."
          )
          return
        }
      }

      val boxPaise = if (boxStr.isBlank()) {
        null
      } else {
        SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
          boxStr,
          allowNegative = false,
          allowEmptyAsZero = false
        ) ?: run {
          _formState.value = state.copy(
            errorMessage = "Invalid box cost '$boxStr' for $prodLabel. Enter 0 or a positive amount, or leave blank."
          )
          return
        }
      }

      val mapping = ProductSupplier(
        productId = productId,
        supplierId = state.id,
        supplierProductCode = codeStr,
        purchaseCostPaise = piecePaise,
        isPreferredSupplier = isPreferred,
        purchaseCostPerBoxPaise = boxPaise
      )
      if (product != null) {
        val unit = unitsById[productId] ?: ProductUnit(productId = productId, piecesPerBox = 10, boxesPerCarton = 10)
        try {
          PricingResolutionEngine.resolveSupplierSchedule(product, unit, mapping)
        } catch (e: IllegalArgumentException) {
          _formState.value = state.copy(errorMessage = "Invalid derived cost for $prodLabel: ${e.message}")
          return
        }
      }

      if (piecePaise == 0L && "SUP_PROD_PIECE_$productId" !in state.initialZeroPriceKeys) {
        zeroLabels.add("$prodLabel — Supplier Piece Cost: ₹0.00")
      }
      if (boxPaise == 0L && "SUP_PROD_BOX_$productId" !in state.initialZeroPriceKeys) {
        zeroLabels.add("$prodLabel — Supplier Box Cost: ₹0.00")
      }

      productCostEntries.add(mapping)
    }

    if (!confirmZeroPrices && zeroLabels.isNotEmpty()) {
      _formState.value = state.copy(
        pendingZeroPriceConfirmations = zeroLabels,
        errorMessage = null
      )
      return
    }

    viewModelScope.launch {
      _formState.value = _formState.value.copy(
        isSaving = true,
        errorMessage = null,
        pendingZeroPriceConfirmations = emptyList()
      )
      try {
        val supplier = Supplier(
          id = state.id,
          name = state.name.trim(),
          contactPerson = state.contactPerson.trim(),
          phoneNumber = state.phoneNumber.trim(),
          address = state.address.trim(),
          openingBalancePaise = openingPaise,
          openingBalanceDate = state.openingBalanceDate,
          creditTermsDays = termsDays,
          creditLimitPaise = creditLimitPaise,
          createdAt = state.createdAt
        )
        supplierRepository.saveSupplier(
          supplier = supplier,
          openingEditReason = state.openingBalanceEditReason.trim().ifBlank { "Supplier opening balance updated" },
          productCosts = productCostEntries,
          replaceProductCosts = productRepository != null
        )
        _formState.value = SupplierFormState()
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _formState.value = _formState.value.copy(isSaving = false, errorMessage = "Error saving supplier: ${e.message}")
      }
    }
  }

  fun deleteSupplier(supplierId: Long) {
    viewModelScope.launch {
      try {
        supplierRepository.softDelete(supplierId)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _formState.value = _formState.value.copy(errorMessage = "Error deleting supplier: ${e.message}")
      }
    }
  }

  class Factory(
    private val supplierRepository: SupplierRepository,
    private val subledgerRepository: SubledgerRepository,
    private val productRepository: ProductRepository? = null
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return SupplierViewModel(supplierRepository, subledgerRepository, productRepository) as T
    }
  }
}
