package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ReturnRepository
import com.example.domain.engine.CostAllocationEngine
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.NoteStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoiceDetail
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.Supplier
import androidx.compose.material3.FilterChipDefaults
import com.example.domain.model.UnitType
import com.example.ui.components.EntitySearchSelectorDialog
import com.example.ui.components.EntitySearchSelectorField
import com.example.ui.components.FormErrorBanner
import com.example.ui.components.FormSectionCard
import com.example.ui.components.FullScreenFormModal
import com.example.ui.components.SearchPickerOption
import com.example.ui.theme.FigmaAmber
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaNavy
import com.example.ui.theme.FigmaRed
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite
import kotlinx.coroutines.launch

@Composable
fun PurchaseInvoiceDetailDialog(
  detail: PurchaseInvoiceDetail,
  onDismiss: () -> Unit,
  onEditClick: () -> Unit,
  onReturnClick: () -> Unit,
  onCancelClick: () -> Unit,
  onShareClick: () -> Unit
) {
  val inv = detail.invoice
  val isCancelled = inv.invoiceStatus == InvoiceStatus.CANCELLED
  val partyName = inv.partyNameSnapshot.ifBlank { detail.supplier?.name ?: "Supplier #${inv.supplierId}" }

  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    modifier = Modifier
      .fillMaxWidth(0.94f)
      .widthIn(max = 540.dp)
      .testTag("purchase_detail_dialog"),
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(text = "Purchase #${inv.invoiceNumber}", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = FigmaInk)
          Text(
            text = "Rev v${inv.revisionVersion} • ${inv.paymentStatus.displayName}",
            fontSize = 11.sp,
            color = FigmaMuted
          )
        }
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = if (isCancelled) FigmaRed.copy(alpha = 0.14f) else FigmaSoftTeal
        ) {
          Text(
            text = inv.invoiceStatus.displayName,
            color = if (isCancelled) FigmaRed else FigmaTeal,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
          )
        }
      }
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(text = "Supplier: $partyName", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
            if (detail.supplier != null && detail.supplier.name != partyName) {
              Text(text = "Linked Account: ${detail.supplier.name}", fontSize = 11.sp, color = FigmaNavy)
            }
            if (inv.partyPhoneSnapshot.isNotBlank()) {
              Text(text = "Phone: ${inv.partyPhoneSnapshot}", fontSize = 11.sp, color = FigmaMuted)
            }
            Text(
              text = "Date: ${SubledgerCalculationEngine.formatDate(inv.invoiceDate)} • Due: ${SubledgerCalculationEngine.formatDate(inv.dueDate)}",
              fontSize = 11.sp,
              color = FigmaMuted
            )
            if (inv.notes.isNotBlank()) {
              Text(text = "Notes: ${inv.notes}", fontSize = 11.sp, color = FigmaInk)
            }
            if (isCancelled && !inv.cancellationReason.isNullOrBlank()) {
              Text(text = "Cancel Reason: ${inv.cancellationReason}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = FigmaRed)
            }
          }
        }

        Text(text = "Batches & Line Items (${detail.items.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
        detail.items.forEach { item ->
          val soldQty = detail.soldQtyByBatchNumber[item.batchNumber] ?: 0
          val returnedQty = maxOf(item.returnedQuantityPieces, detail.returnedQtyByInvoiceItemId[item.id] ?: 0)
          val liveRem = detail.batches.find { it.batchNumber == item.batchNumber && it.productId == item.productId }?.currentQuantityPieces ?: 0
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = FigmaWhite,
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "${item.productNameSnapshot.ifBlank { "Product #${item.productId}" }} [${item.batchNumber}]",
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 12.sp,
                  color = FigmaInk
                )
                val unitSummary = if (item.unitType != UnitType.PIECE) {
                  "${item.unitQuantity} ${item.unitType.shortName} (${item.quantityPieces} pcs) @ ${SubledgerCalculationEngine.formatPaise(item.unitRatePaise)}/${item.unitType.shortName}"
                } else {
                  "${item.quantityPieces} pcs @ ${SubledgerCalculationEngine.formatPaise(item.costPerPiecePaise)}/pc"
                }
                Text(
                  text = "$unitSummary • Live Stock: $liveRem pcs (Sold/Used: $soldQty)",
                  fontSize = 10.sp,
                  color = FigmaMuted
                )
                if (item.itemDiscountPaise > 0L) {
                  Text(
                    text = "Line Discount: -${SubledgerCalculationEngine.formatPaise(item.itemDiscountPaise)}",
                    fontSize = 10.sp,
                    color = FigmaAmber
                  )
                }
                if (returnedQty > 0) {
                  Text(
                    text = "Returned to supplier: $returnedQty pcs",
                    fontSize = 10.sp,
                    color = FigmaNavy
                  )
                }
              }
              Text(
                text = SubledgerCalculationEngine.formatPaise(item.lineTotalPaise),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = FigmaInk
              )
            }
          }
        }

        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
        ) {
          val totalLandedInventory = detail.items.sumOf { it.effectiveLandedTotalCostPaise }
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DetailAmountRow("Subtotal", inv.subtotalPaise)
            if (inv.discountAmountPaise > 0L) {
              DetailAmountRow("Discount", -inv.discountAmountPaise, valueColor = FigmaAmber)
            }
            if (inv.capitalizedAcquisitionChargesPaise > 0L) {
              DetailAmountRow("Capitalized Acquisition Charges", inv.capitalizedAcquisitionChargesPaise)
            }
            if (inv.nonInventoryChargesPaise > 0L) {
              DetailAmountRow("Non-Inventory Expense Charges", inv.nonInventoryChargesPaise, valueColor = FigmaAmber)
            }
            if (inv.additionalChargesPaise > 0L && inv.capitalizedAcquisitionChargesPaise == 0L && inv.nonInventoryChargesPaise == 0L) {
              DetailAmountRow("Additional Charges", inv.additionalChargesPaise)
            }
            if (inv.chargeClassificationProvenance == ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE) {
              Text(
                text = "Zero-value merchandise freight reclassified to non-inventory expense (Option B).",
                fontSize = 10.sp,
                color = FigmaAmber,
                fontWeight = FontWeight.SemiBold
              )
            }
            if (totalLandedInventory > 0L || inv.chargeClassificationProvenance == ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE) {
              DetailAmountRow("Inventory Acquisition Cost", totalLandedInventory, valueColor = FigmaNavy)
            }
            HorizontalDivider(color = FigmaLine)
            DetailAmountRow("Supplier Payable Total", inv.totalAmountPaise, bold = true)
            DetailAmountRow("Paid", inv.paidAmountPaise, valueColor = FigmaTeal)
            DetailAmountRow("Balance Payable", inv.balanceDuePaise, bold = true, valueColor = if (inv.balanceDuePaise > 0L) FigmaRed else FigmaTeal)
          }
        }

        if (detail.returns.isNotEmpty()) {
          Text(text = "Purchase Returns (${detail.returns.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
          detail.returns.forEach { ret ->
            Text(
              text = "• ${ret.returnNumber}: ${SubledgerCalculationEngine.formatPaise(ret.totalReturnAmountPaise)} (${ret.settlementType.displayName}) — ${ret.reason}",
              fontSize = 11.sp,
              color = FigmaNavy
            )
          }
        }
        if (detail.auditLogs.isNotEmpty()) {
          Text(text = "Audit Trail (${detail.auditLogs.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
          detail.auditLogs.take(5).forEach { log ->
            Text(
              text = "• ${log.operationType.displayName} (${SubledgerCalculationEngine.formatDate(log.createdAt)}): ${log.reason}",
              fontSize = 10.sp,
              color = FigmaMuted
            )
          }
        }
      }
    },
    confirmButton = {
      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          OutlinedButton(
            onClick = onShareClick,
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("purchase_detail_share_btn")
          ) {
            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Share", fontSize = 12.sp)
          }
          if (!isCancelled) {
            Button(
              onClick = onEditClick,
              colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("purchase_detail_edit_btn")
            ) {
              Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(4.dp))
              Text("Edit", fontSize = 12.sp)
            }
          }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          if (!isCancelled) {
            OutlinedButton(
              onClick = onReturnClick,
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("purchase_detail_return_btn")
            ) {
              Icon(Icons.AutoMirrored.Filled.KeyboardReturn, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(4.dp))
              Text("Return", fontSize = 12.sp)
            }
            OutlinedButton(
              onClick = onCancelClick,
              colors = ButtonDefaults.outlinedButtonColors(contentColor = FigmaRed),
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("purchase_detail_cancel_btn")
            ) {
              Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(4.dp))
              Text("Cancel Bill", fontSize = 12.sp)
            }
          }
          TextButton(
            onClick = onDismiss,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          ) { Text("Close", color = FigmaMuted) }
        }
      }
    }
  )
}

private data class EditPurchaseLineState(
  val productId: Long,
  val productName: String,
  val batchNumber: String,
  val expiryDate: Long,
  val unitType: UnitType,
  val unitQuantityText: String,
  val unitRateText: String,
  val itemDiscountText: String,
  val minSoldOrConsumedPieces: Int,
  val productUnit: ProductUnit?,
  val piecesPerBoxSnapshot: Int? = null,
  val boxesPerCartonSnapshot: Int? = null,
  val packSizeProvenance: PackSizeProvenance? = null,
  val isHistoricalLine: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditPurchaseInvoiceDialog(
  detail: PurchaseInvoiceDetail,
  suppliers: List<Supplier>,
  products: List<Product>,
  isSubmitting: Boolean,
  onGetProductUnit: suspend (Long) -> ProductUnit?,
  onDismiss: () -> Unit,
  onSubmit: (InvoiceLifecycleRepository.EditPurchaseInvoiceRequest, (String) -> Unit) -> Unit
) {
  val inv = detail.invoice
  val scope = rememberCoroutineScope()
  var selectedSupplierId by remember { mutableStateOf(inv.supplierId) }
  var showSupplierPicker by remember { mutableStateOf(false) }
  var showAddProductPicker by remember { mutableStateOf(false) }
  var partyNameSnapshot by remember { mutableStateOf(inv.partyNameSnapshot.ifBlank { detail.supplier?.name.orEmpty() }) }
  var partyPhoneSnapshot by remember { mutableStateOf(inv.partyPhoneSnapshot.ifBlank { detail.supplier?.phoneNumber.orEmpty() }) }
  var partyAddressSnapshot by remember { mutableStateOf(inv.partyAddressSnapshot.ifBlank { detail.supplier?.address.orEmpty() }) }
  var invoiceDate by remember { mutableStateOf(inv.invoiceDate) }
  var dueDate by remember { mutableStateOf(inv.dueDate) }
  var notes by remember { mutableStateOf(inv.notes) }
  var paymentMethod by remember { mutableStateOf(inv.paymentMethod ?: PaymentMethod.CASH) }
  var discountType by remember { mutableStateOf(inv.discountType) }
  var discountValueText by remember {
    mutableStateOf(
      when (inv.discountType) {
        DiscountType.NONE -> "0"
        DiscountType.FLAT -> SubledgerCalculationEngine.formatPaiseForInput(inv.discountValueRaw)
        DiscountType.PERCENT -> SubledgerCalculationEngine.formatBasisPointsAsPercent(inv.discountValueRaw)
      }
    )
  }
  var capitalizedChargesText by remember {
    mutableStateOf(
      SubledgerCalculationEngine.formatPaiseForInput(
        if (inv.capitalizedAcquisitionChargesPaise > 0L || inv.nonInventoryChargesPaise > 0L) {
          inv.capitalizedAcquisitionChargesPaise
        } else {
          inv.additionalChargesPaise
        }
      )
    )
  }
  var nonInventoryChargesText by remember {
    mutableStateOf(SubledgerCalculationEngine.formatPaiseForInput(inv.nonInventoryChargesPaise))
  }
  var editReason by remember { mutableStateOf("") }
  var advanceRetentionText by remember { mutableStateOf("") }
  var refundPaymentMethod by remember { mutableStateOf(PaymentMethod.CASH) }
  var error by remember { mutableStateOf<String?>(null) }

  val unitCache = remember { mutableStateMapOf<Long, ProductUnit?>() }
  val editLines = remember { mutableStateListOf<EditPurchaseLineState>() }

  LaunchedEffect(inv.id, inv.revisionVersion) {
    editLines.clear()
    detail.items.forEach { item ->
      val unit = onGetProductUnit(item.productId)
      unitCache[item.productId] = unit
      val soldMin = detail.soldQtyByBatchNumber[item.batchNumber] ?: 0
      val initUnitQty = if (item.unitType != UnitType.PIECE && item.unitQuantity > 0) item.unitQuantity else item.quantityPieces
      val initUnitRate = if (item.unitType != UnitType.PIECE) item.unitRatePaise else item.costPerPiecePaise
      editLines.add(
        EditPurchaseLineState(
          productId = item.productId,
          productName = item.productNameSnapshot.ifBlank { products.find { it.id == item.productId }?.name ?: "Product #${item.productId}" },
          batchNumber = item.batchNumber,
          expiryDate = item.expiryDate,
          unitType = item.unitType,
          unitQuantityText = initUnitQty.toString(),
          unitRateText = SubledgerCalculationEngine.formatPaiseForInput(initUnitRate),
          itemDiscountText = SubledgerCalculationEngine.formatPaiseForInput(item.itemDiscountPaise),
          minSoldOrConsumedPieces = soldMin,
          productUnit = unit,
          piecesPerBoxSnapshot = item.piecesPerBoxSnapshot,
          boxesPerCartonSnapshot = item.boxesPerCartonSnapshot,
          packSizeProvenance = item.packSizeProvenance,
          isHistoricalLine = true
        )
      )
    }
  }

  var addProductId by remember { mutableStateOf(products.firstOrNull()?.id ?: 0L) }

  fun effectivePiecesPerBox(line: EditPurchaseLineState): Int? {
    if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && line.piecesPerBoxSnapshot == null) {
      return null
    }
    return line.piecesPerBoxSnapshot?.takeIf { it > 0 }
      ?: (line.productUnit ?: unitCache[line.productId])?.piecesPerBox?.takeIf { it > 0 }
  }

  fun effectiveBoxesPerCarton(line: EditPurchaseLineState): Int? {
    if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && line.boxesPerCartonSnapshot == null) {
      return null
    }
    return line.boxesPerCartonSnapshot?.takeIf { it > 0 }
      ?: (line.productUnit ?: unitCache[line.productId])?.boxesPerCarton?.takeIf { it > 0 }
  }

  fun hasUnavailablePackConversion(line: EditPurchaseLineState): Boolean {
    return when (line.unitType) {
      UnitType.PIECE -> false
      UnitType.BOX -> effectivePiecesPerBox(line) == null
      UnitType.CARTON -> effectivePiecesPerBox(line) == null || effectiveBoxesPerCarton(line) == null
    }
  }

  fun computeLinePieces(line: EditPurchaseLineState): Int {
    val qty = line.unitQuantityText.trim().toIntOrNull() ?: 0
    if (qty <= 0) return 0
    return when (line.unitType) {
      UnitType.PIECE -> qty
      UnitType.BOX -> {
        val ppb = effectivePiecesPerBox(line) ?: return 0
        runCatching { Math.multiplyExact(qty, ppb) }.getOrDefault(0)
      }
      UnitType.CARTON -> {
        val ppb = effectivePiecesPerBox(line) ?: return 0
        val bpc = effectiveBoxesPerCarton(line) ?: return 0
        runCatching { Math.multiplyExact(qty, Math.multiplyExact(ppb, bpc)) }.getOrDefault(0)
      }
    }
  }

  fun computeLineGrossPaise(line: EditPurchaseLineState): Long {
    val unitQty = line.unitQuantityText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
    val rate = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(line.unitRateText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
    return runCatching { Math.multiplyExact(unitQty.toLong(), rate) }.getOrDefault(0L)
  }

  val subtotalPaise = editLines.sumOf { line ->
    val gross = computeLineGrossPaise(line)
    val disc = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(line.itemDiscountText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
    (gross - disc).coerceAtLeast(0L)
  }
  val discRaw = when (discountType) {
    DiscountType.NONE -> 0L
    DiscountType.FLAT -> SubledgerCalculationEngine.parseRupeesToPaiseOrNull(discountValueText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
    DiscountType.PERCENT -> runCatching { SubledgerCalculationEngine.parsePercentToBasisPoints(discountValueText) }.getOrDefault(0L)
  }
  val capChargesPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(capitalizedChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
  val nonInvChargesPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(nonInventoryChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
  val totalChargesPaise = capChargesPaise + nonInvChargesPaise
  val previewDiscRaw = when (discountType) {
    DiscountType.NONE -> 0L
    DiscountType.FLAT -> discRaw.coerceIn(0L, subtotalPaise)
    DiscountType.PERCENT -> discRaw.coerceIn(0L, 10_000L)
  }
  val computedTotals = SubledgerCalculationEngine.computeInvoiceTotals(subtotalPaise, discountType, previewDiscRaw, totalChargesPaise)
  val netMerchandiseAfterDisc = (subtotalPaise - computedTotals.discountAmountPaise).coerceAtLeast(0L)
  val isZeroValueOptionB = netMerchandiseAfterDisc == 0L && capChargesPaise > 0L
  val excessPaidPaise = (inv.paidAmountPaise - computedTotals.totalAmountPaise).coerceAtLeast(0L)

  LaunchedEffect(excessPaidPaise) {
    advanceRetentionText = if (excessPaidPaise > 0L) SubledgerCalculationEngine.formatPaiseForInput(excessPaidPaise) else ""
  }

  val currentSupplier = suppliers.find { it.id == selectedSupplierId }
  val activeLinkedNotes = remember(detail.notesList) { detail.notesList.filter { it.status != NoteStatus.CANCELLED } }
  val hasLifecycleConflict = detail.returns.isNotEmpty() || activeLinkedNotes.isNotEmpty()
  val hasLegacyPackIssue = editLines.any { hasUnavailablePackConversion(it) }

  FullScreenFormModal(
    title = "Edit Purchase #${inv.invoiceNumber}",
    subtitle = currentSupplier?.name ?: partyNameSnapshot,
    primaryButtonText = if (isSubmitting) "Updating..." else "Save Changes",
    primaryEnabled = !isSubmitting && editLines.isNotEmpty(),
    primaryTestTag = "confirm_edit_purchase_btn",
    modalTestTag = "edit_purchase_dialog",
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (hasLifecycleConflict) {
        error = "Cannot edit purchase invoice after returns or active debit/credit notes exist."
        return@FullScreenFormModal
      }
      if (editReason.isBlank()) {
        error = "Mandatory edit reason is required."
        return@FullScreenFormModal
      }
      if (discountType == DiscountType.FLAT && discRaw > subtotalPaise) {
        error = "Flat discount cannot exceed invoice subtotal."
        return@FullScreenFormModal
      }
      if (discountType == DiscountType.PERCENT && discRaw !in 0L..10_000L) {
        error = "Percentage discount must be between 0% and 100%."
        return@FullScreenFormModal
      }
      val capParsed = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(capitalizedChargesText, allowNegative = false, allowEmptyAsZero = true)
      val nonInvParsed = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(nonInventoryChargesText, allowNegative = false, allowEmptyAsZero = true)
      if (capParsed == null || nonInvParsed == null) {
        error = "Charges must be valid non-negative rupee amounts."
        return@FullScreenFormModal
      }
      val reqLines = mutableListOf<InvoiceLifecycleRepository.EditPurchaseLineRequest>()
      for (l in editLines) {
        if (hasUnavailablePackConversion(l)) {
          error = "Historical packaging snapshot is unavailable for '${l.productName}' (${l.unitType.displayName}). Cannot safely compute piece conversion."
          return@FullScreenFormModal
        }
        val uQty = l.unitQuantityText.trim().toIntOrNull()
        val pcs = computeLinePieces(l)
        val uRate = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(l.unitRateText, allowNegative = false, allowEmptyAsZero = true)
        val disc = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(l.itemDiscountText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        if (uQty == null || uQty <= 0 || pcs <= 0 || uRate == null || uRate < 0L) {
          error = "Each line item must have positive quantity and valid cost."
          return@FullScreenFormModal
        }
        val gross = try {
          Math.multiplyExact(uQty.toLong(), uRate)
        } catch (_: ArithmeticException) {
          error = "Line cost overflow for '${l.productName}'."
          return@FullScreenFormModal
        }
        if (disc > gross) {
          error = "Line discount cannot exceed gross cost for '${l.productName}'."
          return@FullScreenFormModal
        }
        val effPpb = if (l.unitType != UnitType.PIECE) effectivePiecesPerBox(l) else l.piecesPerBoxSnapshot
        val effBpc = if (l.unitType == UnitType.CARTON) effectiveBoxesPerCarton(l) else l.boxesPerCartonSnapshot
        val derivedCostPerPiece = if (pcs > 0) gross / pcs.toLong() else uRate
        reqLines.add(
          InvoiceLifecycleRepository.EditPurchaseLineRequest(
            productId = l.productId,
            productNameSnapshot = l.productName,
            batchNumber = l.batchNumber,
            expiryDate = l.expiryDate,
            quantityPieces = pcs,
            costPerPiecePaise = derivedCostPerPiece,
            unitType = l.unitType,
            unitQuantity = uQty,
            unitRatePaise = uRate,
            itemDiscountPaise = disc,
            piecesPerBoxSnapshot = effPpb,
            boxesPerCartonSnapshot = effBpc,
            packSizeProvenance = when {
              l.unitType == UnitType.PIECE -> PackSizeProvenance.NOT_APPLICABLE_PIECE
              l.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY -> PackSizeProvenance.UNAVAILABLE_LEGACY
              else -> PackSizeProvenance.EXACT_V6
            }
          )
        )
      }
      val advRetention = if (excessPaidPaise > 0L) {
        val parsed = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(advanceRetentionText, allowNegative = false, allowEmptyAsZero = true)
        if (parsed == null || parsed > excessPaidPaise) {
          error = "Advance retention must not exceed excess paid amount."
          return@FullScreenFormModal
        }
        parsed
      } else null

      val totalCapAndNonInv = try {
        Math.addExact(capParsed, nonInvParsed)
      } catch (_: ArithmeticException) {
        error = "Combined charges overflowed numeric bounds."
        return@FullScreenFormModal
      }
      val req = InvoiceLifecycleRepository.EditPurchaseInvoiceRequest(
        invoiceId = inv.id,
        expectedRevisionVersion = inv.revisionVersion,
        supplierId = selectedSupplierId,
        partyNameSnapshot = partyNameSnapshot,
        partyPhoneSnapshot = partyPhoneSnapshot,
        partyAddressSnapshot = partyAddressSnapshot,
        invoiceDate = invoiceDate,
        dueDate = dueDate,
        discountType = discountType,
        discountValueRaw = discRaw,
        additionalChargesPaise = totalCapAndNonInv,
        capitalizedAcquisitionChargesPaise = capParsed,
        nonInventoryChargesPaise = nonInvParsed,
        paymentMethod = paymentMethod,
        notes = notes,
        lines = reqLines,
        requestedAdvanceRetentionPaise = advRetention,
        refundPaymentMethod = refundPaymentMethod,
        reason = editReason
      )
      error = null
      onSubmit(req) { error = it }
    }
  ) {
    if (hasLifecycleConflict) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaRed.copy(alpha = 0.09f),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaRed.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
          .testTag("edit_purchase_lifecycle_block_banner")
      ) {
        Text(
          text = "Editing is blocked because this purchase invoice already has recorded returns or active credit/debit notes.",
          fontSize = 12.sp,
          color = FigmaRed,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.padding(10.dp)
        )
      }
    }
    if (hasLegacyPackIssue) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaAmber.copy(alpha = 0.14f),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaAmber.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
          .testTag("edit_purchase_legacy_pack_guard_banner")
      ) {
        Text(
          text = "One or more historical lines lack packaging conversion snapshots (legacy V5 record). Pack ratios will not be fabricated.",
          fontSize = 12.sp,
          color = FigmaInk,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.padding(10.dp)
        )
      }
    }
    FormSectionCard(title = "Supplier Account & Dates") {
      EntitySearchSelectorField(
        label = "Supplier Account",
        selectedTitle = currentSupplier?.name ?: "Supplier #$selectedSupplierId",
        selectedSubtitle = currentSupplier?.phoneNumber,
        buttonTestTag = "edit_purchase_supplier_selector",
        onClick = { showSupplierPicker = true }
      )
      OutlinedTextField(
        value = partyNameSnapshot,
        onValueChange = { partyNameSnapshot = it },
        label = { Text("Supplier Snapshot Name") },
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceTrackDatePickerField("Invoice Date", invoiceDate, { invoiceDate = it }, Modifier.weight(1f))
        IceTrackDatePickerField("Due Date", dueDate, { dueDate = it }, Modifier.weight(1f))
      }
    }

    FormSectionCard(
      title = "Batch Lines",
      badgeText = "${editLines.size} batches"
    ) {
      editLines.forEachIndexed { idx, line ->
        val unitQty = line.unitQuantityText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        val pcs = computeLinePieces(line)
        val gross = computeLineGrossPaise(line)
        val disc = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(line.itemDiscountText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        val netLine = (gross - disc).coerceAtLeast(0L)
        val effPpb = effectivePiecesPerBox(line)
        val effBpc = effectiveBoxesPerCarton(line)
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
            .testTag("edit_purchase_line_card_$idx")
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "${line.productName} [${line.batchNumber}] ($unitQty ${line.unitType.shortName} = $pcs pcs • ${SubledgerCalculationEngine.formatPaise(netLine)})",
                  fontWeight = FontWeight.Bold,
                  fontSize = 12.sp,
                  color = FigmaInk
                )
                if (line.unitType != UnitType.PIECE) {
                  val snapInfo = if (effPpb != null) {
                    val bpcSuffix = if (line.unitType == UnitType.CARTON) " • ${effBpc ?: "?"} boxes/ctn" else ""
                    "Pack: $effPpb pcs/box$bpcSuffix"
                  } else {
                    "Pack snapshot unavailable"
                  }
                  Text(
                    text = snapInfo,
                    fontSize = 10.sp,
                    color = if (hasUnavailablePackConversion(line)) FigmaRed else FigmaMuted
                  )
                }
                if (line.minSoldOrConsumedPieces > 0) {
                  Text(
                    text = "Sold/Used: ${line.minSoldOrConsumedPieces} pcs (cannot drop below)",
                    fontSize = 11.sp,
                    color = FigmaAmber
                  )
                }
              }
              if (editLines.size > 1 && line.minSoldOrConsumedPieces == 0) {
                IconButton(
                  onClick = { editLines.removeAt(idx) },
                  modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                  Icon(Icons.Default.Delete, contentDescription = "Remove batch line", tint = FigmaRed, modifier = Modifier.size(18.dp))
                }
              }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              UnitType.values().forEach { ut ->
                FilterChip(
                  selected = line.unitType == ut,
                  onClick = {
                    if (ut == line.unitType) return@FilterChip
                    val curUnit = line.productUnit ?: unitCache[line.productId]
                    if (line.isHistoricalLine && line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && ut != UnitType.PIECE && line.piecesPerBoxSnapshot == null) {
                      error = "Cannot convert legacy batch '${line.productName}' to ${ut.displayName} without historical pack snapshot."
                      return@FilterChip
                    }
                    val ppb = line.piecesPerBoxSnapshot?.takeIf { it > 0 } ?: curUnit?.piecesPerBox?.takeIf { it > 0 }
                    val bpc = line.boxesPerCartonSnapshot?.takeIf { it > 0 } ?: curUnit?.boxesPerCarton?.takeIf { it > 0 }
                    if ((ut == UnitType.BOX && ppb == null) || (ut == UnitType.CARTON && (ppb == null || bpc == null))) {
                      error = "Pack ratio is not configured for '${line.productName}' (${ut.displayName})."
                      return@FilterChip
                    }
                    val newRateText = if (!line.isHistoricalLine) {
                      val prod = products.find { it.id == line.productId }
                      if (prod != null) {
                        runCatching {
                          SubledgerCalculationEngine.formatPaiseForInput(
                            PricingResolutionEngine.resolveSupplierUnitCost(prod, curUnit, null, ut).ratePaise
                          )
                        }.getOrDefault(line.unitRateText)
                      } else line.unitRateText
                    } else {
                      val curRatePaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(line.unitRateText, allowNegative = false, allowEmptyAsZero = true)
                      if (curRatePaise != null && ppb != null) {
                        val factorFrom = when (line.unitType) {
                          UnitType.PIECE -> 1L
                          UnitType.BOX -> ppb.toLong()
                          UnitType.CARTON -> ppb.toLong() * (bpc ?: 1).toLong()
                        }
                        val factorTo = when (ut) {
                          UnitType.PIECE -> 1L
                          UnitType.BOX -> ppb.toLong()
                          UnitType.CARTON -> ppb.toLong() * (bpc ?: 1).toLong()
                        }
                        val pieceEquiv = curRatePaise / factorFrom
                        val converted = if (factorTo >= factorFrom) {
                          runCatching { Math.multiplyExact(curRatePaise, factorTo / factorFrom) }.getOrDefault(curRatePaise)
                        } else {
                          runCatching { Math.multiplyExact(pieceEquiv, factorTo) }.getOrDefault(curRatePaise)
                        }
                        SubledgerCalculationEngine.formatPaiseForInput(converted)
                      } else line.unitRateText
                    }
                    error = null
                    editLines[idx] = line.copy(
                      unitType = ut,
                      unitRateText = newRateText,
                      piecesPerBoxSnapshot = ppb ?: line.piecesPerBoxSnapshot,
                      boxesPerCartonSnapshot = bpc ?: line.boxesPerCartonSnapshot,
                      packSizeProvenance = if (ut == UnitType.PIECE) PackSizeProvenance.NOT_APPLICABLE_PIECE else PackSizeProvenance.EXACT_V6
                    )
                  },
                  label = { Text(ut.displayName, fontSize = 12.sp) },
                  colors = FilterChipDefaults.filterChipColors(selectedContainerColor = FigmaSoftTeal, selectedLabelColor = FigmaTeal),
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("edit_purchase_unit_${idx}_${ut.name}")
                )
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              OutlinedTextField(
                value = line.unitQuantityText,
                onValueChange = { editLines[idx] = line.copy(unitQuantityText = it); error = null },
                label = { Text("Qty (${line.unitType.shortName})") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier
                  .weight(1f)
                  .testTag("edit_purchase_qty_$idx")
              )
              OutlinedTextField(
                value = line.unitRateText,
                onValueChange = { editLines[idx] = line.copy(unitRateText = it); error = null },
                label = { Text("Cost ₹/${line.unitType.shortName}") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                  .weight(1f)
                  .testTag("edit_purchase_rate_$idx")
              )
              OutlinedTextField(
                value = line.itemDiscountText,
                onValueChange = { editLines[idx] = line.copy(itemDiscountText = it); error = null },
                label = { Text("Disc ₹") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                  .weight(1f)
                  .testTag("edit_purchase_disc_$idx")
              )
            }
          }
        }
      }

      if (products.isNotEmpty()) {
        val picked = products.find { it.id == addProductId } ?: products.first()
        EntitySearchSelectorField(
          label = "Product Batch to Add",
          selectedTitle = picked.name,
          selectedSubtitle = "Default Cost: ${SubledgerCalculationEngine.formatPaise(picked.defaultPurchasePricePaise)}/pc",
          buttonTestTag = "edit_purchase_add_product_selector",
          onClick = { showAddProductPicker = true }
        )
        Button(
          onClick = {
            scope.launch {
              val unit = onGetProductUnit(picked.id)
              unitCache[picked.id] = unit
              editLines.add(
                EditPurchaseLineState(
                  productId = picked.id,
                  productName = picked.name,
                  batchNumber = "B-${(100..999).random()}",
                  expiryDate = System.currentTimeMillis() + 90L * 86400000L,
                  unitType = UnitType.PIECE,
                  unitQuantityText = "1",
                  unitRateText = SubledgerCalculationEngine.formatPaiseForInput(picked.defaultPurchasePricePaise),
                  itemDiscountText = "0",
                  minSoldOrConsumedPieces = 0,
                  productUnit = unit,
                  piecesPerBoxSnapshot = unit?.piecesPerBox,
                  boxesPerCartonSnapshot = unit?.boxesPerCarton,
                  packSizeProvenance = PackSizeProvenance.NOT_APPLICABLE_PIECE,
                  isHistoricalLine = false
                )
              )
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = FigmaNavy, contentColor = FigmaWhite),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
        ) {
          Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Add Batch (${picked.name})", fontSize = 12.sp)
        }
      }
    }

    FormSectionCard(title = "Discount, Charges & Updated Total") {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DiscountType.values().forEach { dt ->
          FilterChip(
            selected = discountType == dt,
            onClick = { discountType = dt },
            label = { Text(dt.displayName, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = FigmaSoftTeal, selectedLabelColor = FigmaTeal),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
          )
        }
      }
      if (discountType != DiscountType.NONE) {
        OutlinedTextField(
          value = discountValueText,
          onValueChange = { discountValueText = it },
          label = { Text(if (discountType == DiscountType.FLAT) "Discount (₹)" else "Discount (%)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier.fillMaxWidth()
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = capitalizedChargesText,
          onValueChange = { capitalizedChargesText = it; error = null },
          label = { Text("Capitalized Freight (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("edit_purchase_cap_charges_input")
        )
        OutlinedTextField(
          value = nonInventoryChargesText,
          onValueChange = { nonInventoryChargesText = it; error = null },
          label = { Text("Non-Inventory Charges (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("edit_purchase_non_inv_charges_input")
        )
      }
      if (isZeroValueOptionB) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaAmber.copy(alpha = 0.14f),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaAmber.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .testTag("edit_purchase_option_b_banner")
        ) {
          Text(
            text = "Zero-value merchandise detected: Freight (${SubledgerCalculationEngine.formatPaise(capChargesPaise)}) will be reclassified to Non-Inventory Expense (Option B) with ₹0.00 batch cost.",
            fontSize = 11.sp,
            color = FigmaInk,
            modifier = Modifier.padding(8.dp)
          )
        }
      }

      Surface(shape = RoundedCornerShape(10.dp), color = FigmaSoftTeal, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
          DetailAmountRow("Merchandise Subtotal", computedTotals.subtotalPaise)
          if (computedTotals.discountAmountPaise > 0L) {
            DetailAmountRow("Invoice Discount", -computedTotals.discountAmountPaise, valueColor = FigmaAmber)
          }
          DetailAmountRow("Inventory Acquisition Cost", if (isZeroValueOptionB) 0L else netMerchandiseAfterDisc + capChargesPaise, valueColor = FigmaNavy)
          DetailAmountRow("Non-Inventory Charges", if (isZeroValueOptionB) capChargesPaise + nonInvChargesPaise else nonInvChargesPaise, valueColor = FigmaAmber)
          DetailAmountRow("Updated Total Payable", computedTotals.totalAmountPaise, bold = true)
          DetailAmountRow("Already Paid", inv.paidAmountPaise, valueColor = FigmaTeal)
        }
      }

      if (excessPaidPaise > 0L) {
        val advReq = (SubledgerCalculationEngine.parseRupeesToPaiseOrNull(advanceRetentionText, allowNegative = false, allowEmptyAsZero = true) ?: 0L).coerceAtMost(excessPaidPaise)
        val refundLiability = (excessPaidPaise - advReq).coerceAtLeast(0L)
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaAmber.copy(alpha = 0.1f),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaAmber, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Overpayment Split (${SubledgerCalculationEngine.formatPaise(excessPaidPaise)} excess)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
            OutlinedTextField(
              value = advanceRetentionText,
              onValueChange = { advanceRetentionText = it },
              label = { Text("Retain as Supplier Advance (₹)") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              singleLine = true,
              modifier = Modifier.fillMaxWidth()
            )
            Text("Recorded Refund Receivable Liability: ${SubledgerCalculationEngine.formatPaise(refundLiability)}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FigmaRed)
            if (refundLiability > 0L) {
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PaymentMethod.values().forEach { pm ->
                  FilterChip(
                    selected = refundPaymentMethod == pm,
                    onClick = { refundPaymentMethod = pm },
                    label = { Text(pm.displayName, fontSize = 12.sp) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                  )
                }
              }
            }
          }
        }
      }
    }

    FormSectionCard(title = "Audit Reason & Notes") {
      OutlinedTextField(
        value = notes,
        onValueChange = { notes = it },
        label = { Text("Notes") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
      OutlinedTextField(
        value = editReason,
        onValueChange = { editReason = it; error = null },
        label = { Text("Mandatory Edit Reason *") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("purchase_edit_reason_input")
      )
    }

    FormErrorBanner(errorMessage = error, testTagValue = "purchase_edit_error")
  }

  if (showSupplierPicker) {
    EntitySearchSelectorDialog(
      title = "Select Supplier Account",
      options = suppliers.map { sup ->
        SearchPickerOption(item = sup, id = sup.id, title = sup.name, subtitle = sup.phoneNumber)
      },
      selectedId = selectedSupplierId,
      searchTag = "edit_purchase_supplier_search",
      itemTagPrefix = "edit_purchase_supplier_option",
      onDismiss = { showSupplierPicker = false },
      onSelect = { sup ->
        selectedSupplierId = sup.id
        partyNameSnapshot = sup.name
        partyPhoneSnapshot = sup.phoneNumber
        partyAddressSnapshot = sup.address
        showSupplierPicker = false
      }
    )
  }

  if (showAddProductPicker) {
    EntitySearchSelectorDialog(
      title = "Select Product",
      options = products.map { prod ->
        SearchPickerOption(
          item = prod,
          id = prod.id,
          title = prod.name,
          subtitle = prod.category,
          badge = "${SubledgerCalculationEngine.formatPaise(prod.defaultPurchasePricePaise)}/pc"
        )
      },
      selectedId = addProductId,
      searchTag = "edit_purchase_product_search",
      itemTagPrefix = "edit_purchase_product_option",
      onDismiss = { showAddProductPicker = false },
      onSelect = { prod ->
        addProductId = prod.id
        showAddProductPicker = false
      }
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PurchaseReturnDialog(
  detail: PurchaseInvoiceDetail,
  isSubmitting: Boolean,
  onDismiss: () -> Unit,
  onSubmit: (List<ReturnRepository.RequestedPurchaseReturnLine>, ReturnSettlementType, PaymentMethod, String, String, (String) -> Unit) -> Unit
) {
  val qtyByItemId = remember { mutableStateMapOf<Long, String>() }
  val condByItemId = remember { mutableStateMapOf<Long, ReturnCondition>() }
  var settlement by remember { mutableStateOf(ReturnSettlementType.DEBIT_NOTE) }
  var refundMethod by remember { mutableStateOf(PaymentMethod.CASH) }
  var reason by remember { mutableStateOf("") }
  var notes by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<String?>(null) }

  FullScreenFormModal(
    title = "Purchase Return • #${detail.invoice.invoiceNumber}",
    subtitle = detail.supplier?.name ?: detail.invoice.partyNameSnapshot,
    primaryButtonText = if (isSubmitting) "Processing..." else "Confirm Return",
    primaryEnabled = !isSubmitting,
    primaryTestTag = "confirm_purchase_return_btn",
    modalTestTag = "purchase_return_dialog",
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (reason.isBlank()) {
        error = "Return reason is mandatory."
        return@FullScreenFormModal
      }
      val lines = detail.items.mapNotNull { item ->
        val q = qtyByItemId[item.id]?.trim()?.toIntOrNull() ?: 0
        if (q > 0) {
          ReturnRepository.RequestedPurchaseReturnLine(
            purchaseInvoiceItemId = item.id,
            quantityPieces = q,
            condition = condByItemId[item.id] ?: ReturnCondition.DAMAGED
          )
        } else null
      }
      if (lines.isEmpty()) {
        error = "Enter a positive return quantity for at least one batch."
        return@FullScreenFormModal
      }
      onSubmit(lines, settlement, refundMethod, reason, notes) { error = it }
    }
  ) {
    if (detail.invoice.nonInventoryChargesPaise > 0L) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaSoftTeal,
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
          .testTag("purchase_return_non_inv_notice")
      ) {
        Text(
          text = "Note: Non-inventory supplier charges (${SubledgerCalculationEngine.formatPaise(detail.invoice.nonInventoryChargesPaise)}) are excluded from batch landed return credit.",
          fontSize = 11.sp,
          color = FigmaInk,
          modifier = Modifier.padding(10.dp)
        )
      }
    }

    var previewLandedReturnPaise = 0L
    FormSectionCard(title = "Batches to Return", badgeText = "${detail.items.size} lines") {
      detail.items.forEach { item ->
        val liveStock = detail.batches.find { it.productId == item.productId && it.batchNumber == item.batchNumber }?.currentQuantityPieces ?: 0
        val prevRet = maxOf(item.returnedQuantityPieces, detail.returnedQtyByInvoiceItemId[item.id] ?: 0)
        val remainingFromOrig = (item.quantityPieces - prevRet).coerceAtLeast(0)
        val maxRet = kotlin.math.min(liveStock, remainingFromOrig)
        val cond = condByItemId[item.id] ?: ReturnCondition.DAMAGED
        val enteredQty = qtyByItemId[item.id]?.trim()?.toIntOrNull() ?: 0
        val remainingCreditPool = (item.effectiveLandedTotalCostPaise - item.returnedCreditAmountPaise).coerceAtLeast(0L)
        val lineEst = if (enteredQty in 1..maxRet && remainingFromOrig > 0) {
          if (enteredQty == remainingFromOrig) remainingCreditPool
          else (remainingCreditPool * enteredQty.toLong()) / remainingFromOrig.toLong()
        } else 0L
        previewLandedReturnPaise += lineEst

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = "${item.productNameSnapshot.ifBlank { "Product #${item.productId}" }} [${item.batchNumber}] (Available to return: $maxRet pcs)",
              fontWeight = FontWeight.SemiBold,
              fontSize = 13.sp,
              color = FigmaInk
            )
            Text(
              text = "Effective Landed Cost: ${SubledgerCalculationEngine.formatPaise(item.effectiveLandedTotalCostPaise)}" +
                if (prevRet > 0) " • Already returned: $prevRet pcs" else "",
              fontSize = 11.sp,
              color = FigmaMuted
            )
            OutlinedTextField(
              value = qtyByItemId[item.id] ?: "",
              onValueChange = { qtyByItemId[item.id] = it; error = null },
              label = { Text("Return Pieces (0 to $maxRet)") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("purchase_return_qty_${item.id}")
            )
            if (lineEst > 0L) {
              Text(
                text = "Landed return credit: ${SubledgerCalculationEngine.formatPaise(lineEst)}",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = FigmaTeal
              )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              ReturnCondition.values().forEach { rc ->
                FilterChip(
                  selected = cond == rc,
                  onClick = { condByItemId[item.id] = rc },
                  label = { Text(rc.displayName, fontSize = 12.sp) },
                  colors = FilterChipDefaults.filterChipColors(selectedContainerColor = FigmaSoftTeal, selectedLabelColor = FigmaTeal),
                  modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("purchase_return_cond_${item.id}_${rc.name}")
                )
              }
            }
          }
        }
      }
      if (previewLandedReturnPaise > 0L) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("purchase_return_preview_total")
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text("Estimated Landed Return Credit", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
            Text(SubledgerCalculationEngine.formatPaise(previewLandedReturnPaise), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaTeal)
          }
        }
      }
    }

    FormSectionCard(title = "Settlement Mode") {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(ReturnSettlementType.DEBIT_NOTE, ReturnSettlementType.ADVANCE, ReturnSettlementType.CASH_REFUND).forEach { st ->
          FilterChip(
            selected = settlement == st,
            onClick = { settlement = st },
            label = { Text(st.displayName, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = FigmaSoftTeal, selectedLabelColor = FigmaTeal),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("purchase_return_settlement_${st.name}")
          )
        }
      }
      if (settlement == ReturnSettlementType.CASH_REFUND) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          PaymentMethod.values().forEach { pm ->
            FilterChip(
              selected = refundMethod == pm,
              onClick = { refundMethod = pm },
              label = { Text(pm.displayName, fontSize = 12.sp) },
              colors = FilterChipDefaults.filterChipColors(selectedContainerColor = FigmaSoftTeal, selectedLabelColor = FigmaTeal),
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
          }
        }
      }
    }

    FormSectionCard(title = "Return Reason & Notes") {
      OutlinedTextField(
        value = reason,
        onValueChange = { reason = it; error = null },
        label = { Text("Mandatory Return Reason *") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("purchase_return_reason_input")
      )
      OutlinedTextField(
        value = notes,
        onValueChange = { notes = it },
        label = { Text("Notes (Optional)") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormErrorBanner(errorMessage = error, testTagValue = "purchase_return_error")
  }
}
