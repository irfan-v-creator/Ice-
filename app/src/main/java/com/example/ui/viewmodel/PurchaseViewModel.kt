package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.CreditLimitExceededException
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.engine.CreditLimitAssessment
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.ResolvedUnitRate
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.PurchaseInvoiceDetail
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.SubledgerEntryType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class PurchaseItemDraft(
  val product: Product,
  val batchNumber: String,
  val expiryDate: Long,
  val quantityPieces: Int,
  val costPerPiecePaise: Long,
  val unitType: UnitType = UnitType.PIECE,
  val unitQuantity: Int = quantityPieces,
  val unitRatePaise: Long = costPerPiecePaise,
  val itemDiscountPaise: Long = 0L,
  val pricingSourceKind: PricingSourceKind? = null,
  val piecesPerBoxSnapshot: Int? = null,
  val boxesPerCartonSnapshot: Int? = null,
  val isManualRateOverride: Boolean = false
) {
  val grossLineTotalPaise: Long get() = Math.multiplyExact(unitQuantity.toLong(), unitRatePaise)
  val lineTotalPaise: Long get() = (grossLineTotalPaise - itemDiscountPaise).coerceAtLeast(0L)
}

data class PurchaseUiState(
  val invoices: List<PurchaseInvoice> = emptyList(),
  val suppliers: List<Supplier> = emptyList(),
  val products: List<Product> = emptyList(),
  val supplierProductPrices: Map<Long, List<ProductSupplier>> = emptyMap(),
  val isCreatingInvoice: Boolean = false,
  val isRecordingPayment: Boolean = false,
  val errorMessage: String? = null
)

class PurchaseViewModel(
  private val purchaseRepo: PurchaseRepository,
  private val supplierRepo: SupplierRepository,
  private val productRepo: ProductRepository,
  private val subledgerRepo: SubledgerRepository? = null,
  private val lifecycleRepo: InvoiceLifecycleRepository? = null,
  private val returnRepo: ReturnRepository? = null
) : ViewModel() {

  private val _isSubmitting = MutableStateFlow(false)
  val isSubmitting: StateFlow<Boolean> = _isSubmitting.asStateFlow()

  private val _selectedPurchaseDetail = MutableStateFlow<PurchaseInvoiceDetail?>(null)
  val selectedPurchaseDetail: StateFlow<PurchaseInvoiceDetail?> = _selectedPurchaseDetail.asStateFlow()

  private val _isLoadingDetail = MutableStateFlow(false)
  val isLoadingDetail: StateFlow<Boolean> = _isLoadingDetail.asStateFlow()

  private val _overdueOnlyFilter = MutableStateFlow(false)
  val overdueOnlyFilter: StateFlow<Boolean> = _overdueOnlyFilter.asStateFlow()

  fun setOverdueOnlyFilter(enabled: Boolean) {
    _overdueOnlyFilter.value = enabled
  }

  val suppliers = supplierRepo.allActiveSuppliers.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = emptyList()
  )

  val allSuppliersIncludingArchived = supplierRepo.allSuppliersIncludingArchived.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = emptyList()
  )

  val products = productRepo.allActiveProducts.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = emptyList()
  )

  val allProductsIncludingArchived = productRepo.allProductsIncludingArchived.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = emptyList()
  )

  val purchases = purchaseRepo.allPurchases.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5000),
    initialValue = emptyList()
  )

  val supplierBalances: StateFlow<Map<Long, Long>> =
    (subledgerRepo?.allEntries ?: flowOf(emptyList()))
      .map { entries ->
        entries
          .filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }
          .groupBy { it.partyId }
          .mapValues { (_, list) -> SubledgerCalculationEngine.calculateSupplierBalance(list) }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

  val supplierAdvances: StateFlow<Map<Long, Long>> =
    (subledgerRepo?.getAllActiveAllocationsByPartyType(PartyType.SUPPLIER) ?: flowOf(emptyList()))
      .map { allocs ->
        allocs
          .filter { !it.isReversed && it.allocationType == PaymentAllocationType.ADVANCE }
          .groupBy { it.partyId }
          .mapValues { (_, list) -> list.sumOf { it.allocatedAmountPaise } }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

  val supplierUnpaidOpeningBalances: StateFlow<Map<Long, Long>> =
    combine(
      subledgerRepo?.allEntries ?: flowOf(emptyList()),
      subledgerRepo?.getAllActiveAllocationsByPartyType(PartyType.SUPPLIER) ?: flowOf(emptyList())
    ) { entries, allocs ->
      val openingCreditsBySup = entries
        .filter { !it.isReversed && it.partyType == PartyType.SUPPLIER && it.entryType == SubledgerEntryType.OPENING_BALANCE && it.creditPaise > 0L }
        .groupBy { it.partyId }
        .mapValues { (_, list) -> list.sumOf { it.creditPaise } }
      val openingAllocBySup = allocs
        .filter { !it.isReversed && it.allocationType == PaymentAllocationType.OPENING_BALANCE }
        .groupBy { it.partyId }
        .mapValues { (_, list) -> list.sumOf { it.allocatedAmountPaise } }
      openingCreditsBySup.mapValues { (supId, origCredit) ->
        (origCredit - (openingAllocBySup[supId] ?: 0L)).coerceAtLeast(0L)
      }.filterValues { it > 0L }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

  val productUnitsMap: StateFlow<Map<Long, ProductUnit>> =
    productRepo.allProductUnits.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5000),
      initialValue = emptyMap()
    )

  val productSuppliersMap: StateFlow<Map<Pair<Long, Long>, ProductSupplier>> =
    supplierRepo.allProductSuppliers
      .map { list -> list.associateBy { it.productId to it.supplierId } }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyMap()
      )

  fun resolveSupplierUnitRate(
    supplierId: Long,
    product: Product,
    productUnit: ProductUnit?,
    unitType: UnitType
  ): Result<ResolvedUnitRate> = runCatching {
    val mapping = if (supplierId != 0L) productSuppliersMap.value[product.id to supplierId] else null
    PricingResolutionEngine.resolveSupplierUnitCost(
      product = product,
      productUnit = productUnit,
      supplierMapping = mapping,
      unitType = unitType
    )
  }

  suspend fun generateNextInvoiceNumber(): String {
    return purchaseRepo.generateNextInvoiceNumber()
  }

  suspend fun getProductUnit(productId: Long): ProductUnit? {
    return productRepo.getUnitForProductSync(productId)
  }

  fun loadPurchaseDetail(invoiceId: Long) {
    val repo = lifecycleRepo ?: return
    viewModelScope.launch {
      _isLoadingDetail.value = true
      try {
        _selectedPurchaseDetail.value = repo.getPurchaseInvoiceDetail(invoiceId)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        _selectedPurchaseDetail.value = null
      } finally {
        _isLoadingDetail.value = false
      }
    }
  }

  fun dismissPurchaseDetail() {
    _selectedPurchaseDetail.value = null
  }

  fun formatPurchaseInvoiceSummary(detail: PurchaseInvoiceDetail): String {
    val inv = detail.invoice
    val supName = inv.partyNameSnapshot.ifBlank { detail.supplier?.name ?: "Supplier #${inv.supplierId}" }
    return buildString {
      appendLine("IceTrack Purchase Invoice #${inv.invoiceNumber}")
      if (inv.invoiceStatus == InvoiceStatus.CANCELLED) {
        val cancelDate = inv.cancelledAt?.let { SubledgerCalculationEngine.formatDate(it) } ?: ""
        appendLine("*** CANCELLED BILL *** ${if (cancelDate.isNotBlank()) "on $cancelDate " else ""}(Reason: ${inv.cancellationReason ?: "Cancelled"})")
      }
      if (inv.revisionVersion > 1) {
        appendLine("Revision: v${inv.revisionVersion}")
      }
      appendLine("Supplier: $supName")
      appendLine("Date: ${SubledgerCalculationEngine.formatDate(inv.invoiceDate)}")
      appendLine("Status: ${inv.invoiceStatus.displayName} • ${inv.paymentStatus.displayName}")
      appendLine("Batches / Items:")
      detail.items.forEach { item ->
        val name = item.productNameSnapshot.ifBlank { "Product #${item.productId}" }
        val unitLabel = item.unitType.shortName
        val qtyDisplay = if (item.unitType == UnitType.PIECE) {
          "${item.quantityPieces} pcs"
        } else {
          "${item.unitQuantity} $unitLabel (${item.quantityPieces} pcs)"
        }
        val rateDisplay = "@ ${SubledgerCalculationEngine.formatPaise(item.unitRatePaise)}/$unitLabel"
        val discDisplay = if (item.itemDiscountPaise > 0L) " - Disc ${SubledgerCalculationEngine.formatPaise(item.itemDiscountPaise)}" else ""
        val legacyWarning = if (item.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY) {
          " [Legacy pack ratio unavailable]"
        } else ""
        appendLine("- $name [${item.batchNumber}]: $qtyDisplay $rateDisplay$discDisplay = ${SubledgerCalculationEngine.formatPaise(item.lineTotalPaise)}$legacyWarning")
      }
      appendLine("Subtotal: ${SubledgerCalculationEngine.formatPaise(inv.subtotalPaise)}")
      if (inv.discountAmountPaise > 0L) {
        appendLine("Bill Discount: -${SubledgerCalculationEngine.formatPaise(inv.discountAmountPaise)}")
      }
      if (inv.capitalizedAcquisitionChargesPaise > 0L) {
        appendLine("Capitalized Freight/Handling: ${SubledgerCalculationEngine.formatPaise(inv.capitalizedAcquisitionChargesPaise)}")
      }
      if (inv.nonInventoryChargesPaise > 0L) {
        appendLine("Non-Inventory Supplier Charges: ${SubledgerCalculationEngine.formatPaise(inv.nonInventoryChargesPaise)}")
      } else if (inv.additionalChargesPaise > 0L && inv.capitalizedAcquisitionChargesPaise == 0L) {
        appendLine("Additional Charges: ${SubledgerCalculationEngine.formatPaise(inv.additionalChargesPaise)}")
      }
      appendLine("Total: ${SubledgerCalculationEngine.formatPaise(inv.totalAmountPaise)}")
      if (detail.totalReturnedAmountPaise > 0L) {
        appendLine("Returned: -${SubledgerCalculationEngine.formatPaise(detail.totalReturnedAmountPaise)} (${detail.returns.size} return(s))")
      }
      appendLine("Paid: ${SubledgerCalculationEngine.formatPaise(inv.paidAmountPaise)}")
      append("Balance Payable: ${SubledgerCalculationEngine.formatPaise(inv.balanceDuePaise)}")
    }
  }

  fun editPurchaseInvoice(
    request: InvoiceLifecycleRepository.EditPurchaseInvoiceRequest,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
  ) {
    val repo = lifecycleRepo ?: run {
      onError("Lifecycle repository unavailable.")
      return
    }
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      try {
        repo.editPurchaseInvoice(request)
        _selectedPurchaseDetail.value = repo.getPurchaseInvoiceDetail(request.invoiceId)
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError(e.message ?: "Failed to update purchase invoice")
      } finally {
        _isSubmitting.value = false
      }
    }
  }

  fun cancelPurchaseInvoice(
    invoiceId: Long,
    reason: String,
    paymentMode: InvoiceCancellationPaymentMode,
    idempotencyKey: String? = null,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
  ) {
    val repo = lifecycleRepo ?: run {
      onError("Lifecycle repository unavailable.")
      return
    }
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      try {
        repo.cancelPurchaseInvoice(
          invoiceId = invoiceId,
          reason = reason,
          paymentMode = paymentMode,
          idempotencyKey = idempotencyKey
        )
        _selectedPurchaseDetail.value = repo.getPurchaseInvoiceDetail(invoiceId)
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError(e.message ?: "Failed to cancel purchase invoice")
      } finally {
        _isSubmitting.value = false
      }
    }
  }

  fun createPurchaseReturn(
    purchaseInvoiceId: Long,
    lines: List<ReturnRepository.RequestedPurchaseReturnLine>,
    settlementType: ReturnSettlementType,
    refundPaymentMethod: PaymentMethod,
    reason: String,
    notes: String = "",
    idempotencyKey: String? = null,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
  ) {
    val repo = returnRepo ?: run {
      onError("Return repository unavailable.")
      return
    }
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      try {
        repo.createPurchaseReturn(
          purchaseInvoiceId = purchaseInvoiceId,
          requestedLines = lines,
          settlementType = settlementType,
          refundPaymentMethod = refundPaymentMethod,
          reason = reason,
          notes = notes,
          idempotencyKey = idempotencyKey
        )
        _selectedPurchaseDetail.value = lifecycleRepo?.getPurchaseInvoiceDetail(purchaseInvoiceId)
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError(e.message ?: "Failed to record purchase return")
      } finally {
        _isSubmitting.value = false
      }
    }
  }

  fun createPurchaseInvoice(
    supplierId: Long,
    invoiceNumber: String,
    invoiceDate: Long,
    dueDate: Long,
    items: List<PurchaseItemDraft>,
    paidAmountPaise: Long,
    paymentMethod: PaymentMethod?,
    notes: String,
    applyAvailableAdvance: Boolean = true,
    allowCreditLimitOverride: Boolean = false,
    discountType: DiscountType = DiscountType.NONE,
    discountValueRaw: Long = 0L,
    additionalChargesPaise: Long = 0L,
    capitalizedAcquisitionChargesPaise: Long? = null,
    nonInventoryChargesPaise: Long = 0L,
    idempotencyKey: String? = null,
    onCreditLimitExceeded: ((CreditLimitAssessment) -> Unit)? = null,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
  ) {
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      try {
        val invoiceItems = items.map { draft ->
          PurchaseInvoiceItem(
            productId = draft.product.id,
            batchNumber = draft.batchNumber,
            expiryDate = draft.expiryDate,
            quantityPieces = draft.quantityPieces,
            costPerPiecePaise = draft.costPerPiecePaise,
            lineTotalPaise = draft.lineTotalPaise,
            unitType = draft.unitType,
            unitQuantity = draft.unitQuantity,
            unitRatePaise = draft.unitRatePaise,
            itemDiscountPaise = draft.itemDiscountPaise,
            piecesPerBoxSnapshot = draft.piecesPerBoxSnapshot,
            boxesPerCartonSnapshot = draft.boxesPerCartonSnapshot,
            pricingSourceKind = draft.pricingSourceKind
          )
        }

        purchaseRepo.createPurchaseInvoice(
          supplierId = supplierId,
          invoiceNumber = invoiceNumber,
          invoiceDate = invoiceDate,
          dueDate = dueDate,
          items = invoiceItems,
          paidAmountPaise = paidAmountPaise,
          paymentMethod = paymentMethod,
          notes = notes,
          applyAvailableAdvance = applyAvailableAdvance,
          allowCreditLimitOverride = allowCreditLimitOverride,
          discountType = discountType,
          discountValueRaw = discountValueRaw,
          additionalChargesPaise = additionalChargesPaise,
          capitalizedAcquisitionChargesPaise = capitalizedAcquisitionChargesPaise,
          nonInventoryChargesPaise = nonInventoryChargesPaise,
          idempotencyKey = idempotencyKey
        )
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: CreditLimitExceededException) {
        if (onCreditLimitExceeded != null) {
          onCreditLimitExceeded(e.assessment)
        } else {
          onError(e.message)
        }
      } catch (e: Exception) {
        onError(e.message ?: "Failed to record purchase invoice")
      } finally {
        _isSubmitting.value = false
      }
    }
  }

  fun recordSupplierPayment(
    supplierId: Long,
    amountPaise: Long,
    paymentDate: Long,
    paymentMethod: PaymentMethod,
    notes: String,
    operationRef: String = UUID.randomUUID().toString(),
    useManualAllocation: Boolean = false,
    manualInvoiceAllocations: Map<Long, Long> = emptyMap(),
    manualOpeningBalancePaise: Long = 0L,
    idempotencyKey: String? = operationRef,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
  ) {
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      try {
        purchaseRepo.recordSupplierPayment(
          supplierId = supplierId,
          amountPaise = amountPaise,
          paymentDate = paymentDate,
          paymentMethod = paymentMethod,
          notes = notes,
          operationRef = operationRef,
          useManualAllocation = useManualAllocation,
          manualInvoiceAllocations = manualInvoiceAllocations,
          manualOpeningBalancePaise = manualOpeningBalancePaise,
          idempotencyKey = idempotencyKey
        )
        onSuccess()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError(e.message ?: "Failed to record payment")
      } finally {
        _isSubmitting.value = false
      }
    }
  }

  fun applySupplierAdvance(
    supplierId: Long,
    useManualAllocation: Boolean = false,
    manualInvoiceAllocations: Map<Long, Long> = emptyMap(),
    manualOpeningBalancePaise: Long = 0L,
    appliedAt: Long = System.currentTimeMillis(),
    idempotencyKey: String? = null,
    onSuccess: (Long) -> Unit,
    onError: (String) -> Unit
  ) {
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      try {
        val applied = purchaseRepo.applyAvailableSupplierAdvance(
          supplierId = supplierId,
          appliedAt = appliedAt,
          useManualAllocation = useManualAllocation,
          manualInvoiceAllocations = manualInvoiceAllocations,
          manualOpeningBalancePaise = manualOpeningBalancePaise,
          idempotencyKey = idempotencyKey
        )
        onSuccess(applied)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError(e.message ?: "Failed to apply supplier advance")
      } finally {
        _isSubmitting.value = false
      }
    }
  }

  class Factory(
    private val purchaseRepo: PurchaseRepository,
    private val supplierRepo: SupplierRepository,
    private val productRepo: ProductRepository,
    private val subledgerRepo: SubledgerRepository? = null,
    private val lifecycleRepo: InvoiceLifecycleRepository? = null,
    private val returnRepo: ReturnRepository? = null
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return PurchaseViewModel(purchaseRepo, supplierRepo, productRepo, subledgerRepo, lifecycleRepo, returnRepo) as T
    }
  }
}
