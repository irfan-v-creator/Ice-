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
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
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
import com.example.domain.engine.PaymentAllocationEngine
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.engine.UnitConversionEngine
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.NoteStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.ProductUnit
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.SalesInvoiceDetail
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IceTrackDatePickerField(
  label: String,
  dateMillis: Long,
  onDateSelected: (Long) -> Unit,
  modifier: Modifier = Modifier,
  testTagValue: String = ""
) {
  var showPicker by remember { mutableStateOf(false) }
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = FigmaWhite,
    modifier = modifier
      .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
      .clickable { showPicker = true }
      .then(if (testTagValue.isNotBlank()) Modifier.testTag(testTagValue) else Modifier)
      .defaultMinSize(minHeight = 48.dp)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 10.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column {
        Text(text = label, fontSize = 10.sp, color = FigmaMuted)
        Text(
          text = SubledgerCalculationEngine.formatDate(dateMillis),
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          color = FigmaInk
        )
      }
      Icon(Icons.Default.CalendarToday, contentDescription = "Pick $label", tint = FigmaTeal, modifier = Modifier.size(16.dp))
    }
  }

  if (showPicker) {
    val state = rememberDatePickerState(initialSelectedDateMillis = dateMillis)
    DatePickerDialog(
      onDismissRequest = { showPicker = false },
      confirmButton = {
        TextButton(onClick = {
          state.selectedDateMillis?.let(onDateSelected)
          showPicker = false
        }) { Text("Select") }
      },
      dismissButton = {
        TextButton(onClick = { showPicker = false }) { Text("Cancel") }
      }
    ) {
      DatePicker(state = state)
    }
  }
}

@Composable
fun InvoiceErrorBanner(error: String?, testTagValue: String = "dialog_error_banner") {
  error?.let { msg ->
    Surface(
      color = FigmaRed.copy(alpha = 0.08f),
      shape = RoundedCornerShape(8.dp),
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaRed.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
        .testTag(testTagValue)
    ) {
      Text(text = msg, color = FigmaRed, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
    }
  }
}

@Composable
fun SalesInvoiceDetailDialog(
  detail: SalesInvoiceDetail,
  onDismiss: () -> Unit,
  onEditClick: () -> Unit,
  onReturnClick: () -> Unit,
  onCancelClick: () -> Unit,
  onShareClick: () -> Unit
) {
  val inv = detail.invoice
  val isCancelled = inv.invoiceStatus == InvoiceStatus.CANCELLED
  val partyName = inv.partyNameSnapshot.ifBlank { detail.customer?.shopName ?: "Customer #${inv.customerId}" }

  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    modifier = Modifier
      .fillMaxWidth(0.94f)
      .widthIn(max = 540.dp)
      .testTag("sales_detail_dialog"),
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(text = "Bill #${inv.invoiceNumber}", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = FigmaInk)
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
            Text(text = "Shop: $partyName", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaInk)
            if (detail.customer != null && detail.customer.shopName != partyName) {
              Text(text = "Linked Account: ${detail.customer.shopName}", fontSize = 11.sp, color = FigmaNavy)
            }
            if (inv.partyPhoneSnapshot.isNotBlank()) {
              Text(text = "Phone: ${inv.partyPhoneSnapshot}", fontSize = 11.sp, color = FigmaMuted)
            }
            if (inv.partyAddressSnapshot.isNotBlank()) {
              Text(text = "Address: ${inv.partyAddressSnapshot}", fontSize = 11.sp, color = FigmaMuted)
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

        Text(text = "Line Items (${detail.items.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
        detail.items.forEach { item ->
          val returnedQty = maxOf(item.returnedQuantityPieces, detail.returnedQtyByInvoiceItemId[item.id] ?: 0)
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
                  text = item.productNameSnapshot.ifBlank { "Product #${item.productId}" } +
                    if (item.batchId > 0L) " [Batch #${item.batchId}]" else "",
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 12.sp,
                  color = FigmaInk
                )
                val rateSuffix = if (item.logicalUnitType != UnitType.PIECE) {
                  "${item.logicalUnitQuantity} ${item.logicalUnitType.shortName} (${item.quantityPieces} pcs) @ ${SubledgerCalculationEngine.formatPaise(item.logicalUnitRatePaise)}/${item.logicalUnitType.shortName}"
                } else {
                  "${item.unitQuantity} ${item.unitType.shortName} (${item.quantityPieces} pcs) @ ${SubledgerCalculationEngine.formatPaise(item.unitPricePaise)}/pc"
                }
                Text(
                  text = rateSuffix,
                  fontSize = 11.sp,
                  color = FigmaMuted
                )
                if (item.itemDiscountPaise > 0L) {
                  Text(text = "Line Discount: -${SubledgerCalculationEngine.formatPaise(item.itemDiscountPaise)}", fontSize = 10.sp, color = FigmaAmber)
                }
                if (returnedQty > 0) {
                  Text(text = "Returned on line: $returnedQty pcs", fontSize = 10.sp, color = FigmaNavy)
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
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DetailAmountRow("Subtotal", inv.subtotalPaise)
            if (inv.discountAmountPaise > 0L) {
              DetailAmountRow("Discount (${inv.discountType.displayName})", -inv.discountAmountPaise, valueColor = FigmaAmber)
            }
            if (inv.additionalChargesPaise > 0L) {
              DetailAmountRow("Additional Charges", inv.additionalChargesPaise)
            }
            HorizontalDivider(color = FigmaLine)
            DetailAmountRow("Grand Total", inv.totalAmountPaise, bold = true)
            DetailAmountRow("Paid / Allocated", inv.paidAmountPaise, valueColor = FigmaTeal)
            DetailAmountRow("Balance Due", inv.balanceDuePaise, bold = true, valueColor = if (inv.balanceDuePaise > 0L) FigmaRed else FigmaTeal)
          }
        }

        if (detail.allocations.isNotEmpty()) {
          Text(text = "Payment Allocations (${detail.allocations.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
          detail.allocations.forEach { alloc ->
            Text(
              text = "• ${SubledgerCalculationEngine.formatDate(alloc.allocatedAt)}: ${SubledgerCalculationEngine.formatPaise(alloc.allocatedAmountPaise)} (${alloc.notes})",
              fontSize = 11.sp,
              color = FigmaMuted
            )
          }
        }

        if (detail.returns.isNotEmpty()) {
          Text(text = "Sales Returns (${detail.returns.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
          detail.returns.forEach { ret ->
            Text(
              text = "• ${ret.returnNumber}: ${SubledgerCalculationEngine.formatPaise(ret.totalReturnAmountPaise)} (${ret.settlementType.displayName}) — ${ret.reason}",
              fontSize = 11.sp,
              color = FigmaNavy
            )
          }
        }

        if (detail.refunds.isNotEmpty()) {
          Text(text = "Refund Records (${detail.refunds.size})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
          detail.refunds.forEach { rf ->
            Text(
              text = "• ${SubledgerCalculationEngine.formatPaise(rf.amountPaise)} via ${rf.paymentMethod.displayName} — ${rf.executionStatus.displayName}",
              fontSize = 11.sp,
              color = FigmaAmber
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
              .testTag("sales_detail_share_btn")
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
                .testTag("sales_detail_edit_btn")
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
                .testTag("sales_detail_return_btn")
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
                .testTag("sales_detail_cancel_btn")
            ) {
              Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(4.dp))
              Text("Cancel Bill", fontSize = 12.sp)
            }
          }
          TextButton(
            onClick = onDismiss,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("sales_detail_close_btn")
          ) {
            Text("Close", color = FigmaMuted)
          }
        }
      }
    }
  )
}

@Composable
fun DetailAmountRow(
  label: String,
  amountPaise: Long,
  bold: Boolean = false,
  valueColor: androidx.compose.ui.graphics.Color = FigmaInk
) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(
      text = label,
      fontSize = if (bold) 13.sp else 11.sp,
      fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
      color = if (bold) FigmaInk else FigmaMuted
    )
    Text(
      text = SubledgerCalculationEngine.formatPaise(amountPaise),
      fontSize = if (bold) 13.sp else 11.sp,
      fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
      color = valueColor
    )
  }
}

private data class EditSalesLineState(
  val lineGroupId: String,
  val productId: Long,
  val productName: String,
  val unitType: UnitType,
  val unitQuantityText: String,
  val unitRateText: String,
  val itemDiscountText: String,
  val productUnit: ProductUnit?,
  val piecesPerBoxSnapshot: Int? = null,
  val boxesPerCartonSnapshot: Int? = null,
  val packSizeProvenance: PackSizeProvenance? = null,
  val isHistoricalLine: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditSalesInvoiceDialog(
  detail: SalesInvoiceDetail,
  customers: List<Customer>,
  products: List<Product>,
  isSubmitting: Boolean,
  externalError: String? = null,
  onClearExternalError: () -> Unit = {},
  onGetProductUnit: suspend (Long) -> ProductUnit?,
  onDismiss: () -> Unit,
  onSubmit: (InvoiceLifecycleRepository.EditSalesInvoiceRequest, (String) -> Unit) -> Unit
) {
  val inv = detail.invoice
  val scope = rememberCoroutineScope()
  var selectedCustomerId by remember { mutableStateOf(inv.customerId) }
  var showCustomerPicker by remember { mutableStateOf(false) }
  var showAddProductPicker by remember { mutableStateOf(false) }
  var partyNameSnapshot by remember { mutableStateOf(inv.partyNameSnapshot.ifBlank { detail.customer?.shopName.orEmpty() }) }
  var partyPhoneSnapshot by remember { mutableStateOf(inv.partyPhoneSnapshot.ifBlank { detail.customer?.phoneNumber.orEmpty() }) }
  var partyAddressSnapshot by remember { mutableStateOf(inv.partyAddressSnapshot.ifBlank { detail.customer?.address.orEmpty() }) }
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
  var additionalChargesText by remember { mutableStateOf(SubledgerCalculationEngine.formatPaiseForInput(inv.additionalChargesPaise)) }
  var editReason by remember { mutableStateOf("") }
  var advanceRetentionText by remember { mutableStateOf("") }
  var refundPaymentMethod by remember { mutableStateOf(PaymentMethod.CASH) }
  var localError by remember { mutableStateOf<String?>(null) }

  val unitCache = remember { mutableStateMapOf<Long, ProductUnit?>() }
  val editLines = remember { mutableStateListOf<EditSalesLineState>() }

  LaunchedEffect(inv.id, inv.revisionVersion) {
    editLines.clear()
    val grouped = detail.items.groupBy { it.lineGroupId.ifBlank { "LEGACY_${it.id}" } }
    grouped.forEach { (groupKey, itemsForGroup) ->
      val first = itemsForGroup.first()
      val unit = onGetProductUnit(first.productId)
      unitCache[first.productId] = unit
      val initUnitType = first.logicalUnitType
      val totalPieces = itemsForGroup.sumOf { it.quantityPieces }
      val initUnitQty = if (initUnitType != UnitType.PIECE && first.logicalUnitQuantity > 0) {
        first.logicalUnitQuantity
      } else {
        totalPieces
      }
      val initUnitRate = when {
        initUnitType != UnitType.PIECE -> first.logicalUnitRatePaise
        first.unitType == UnitType.PIECE && first.unitRatePaise > 0L -> first.unitRatePaise
        else -> first.unitPricePaise
      }
      val totalLineDisc = itemsForGroup.sumOf { it.itemDiscountPaise }
      editLines.add(
        EditSalesLineState(
          lineGroupId = groupKey,
          productId = first.productId,
          productName = first.productNameSnapshot.ifBlank { products.find { it.id == first.productId }?.name ?: "Product #${first.productId}" },
          unitType = initUnitType,
          unitQuantityText = initUnitQty.toString(),
          unitRateText = SubledgerCalculationEngine.formatPaiseForInput(initUnitRate),
          itemDiscountText = SubledgerCalculationEngine.formatPaiseForInput(totalLineDisc),
          productUnit = unit,
          piecesPerBoxSnapshot = first.piecesPerBoxSnapshot,
          boxesPerCartonSnapshot = first.boxesPerCartonSnapshot,
          packSizeProvenance = first.packSizeProvenance,
          isHistoricalLine = true
        )
      )
    }
  }

  var addProductId by remember { mutableStateOf(products.firstOrNull()?.id ?: 0L) }

  fun effectivePiecesPerBox(line: EditSalesLineState): Int? {
    if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && line.piecesPerBoxSnapshot == null) {
      return null
    }
    return line.piecesPerBoxSnapshot?.takeIf { it > 0 }
      ?: (line.productUnit ?: unitCache[line.productId])?.piecesPerBox?.takeIf { it > 0 }
  }

  fun effectiveBoxesPerCarton(line: EditSalesLineState): Int? {
    if (line.packSizeProvenance == PackSizeProvenance.UNAVAILABLE_LEGACY && line.boxesPerCartonSnapshot == null) {
      return null
    }
    return line.boxesPerCartonSnapshot?.takeIf { it > 0 }
      ?: (line.productUnit ?: unitCache[line.productId])?.boxesPerCarton?.takeIf { it > 0 }
  }

  fun hasUnavailablePackConversion(line: EditSalesLineState): Boolean {
    return when (line.unitType) {
      UnitType.PIECE -> false
      UnitType.BOX -> effectivePiecesPerBox(line) == null
      UnitType.CARTON -> effectivePiecesPerBox(line) == null || effectiveBoxesPerCarton(line) == null
    }
  }

  fun computeLinePieces(line: EditSalesLineState): Int {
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

  fun computeLineGrossPaise(line: EditSalesLineState): Long {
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
  val chargesPaise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(additionalChargesText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
  val previewDiscRaw = when (discountType) {
    DiscountType.NONE -> 0L
    DiscountType.FLAT -> discRaw.coerceIn(0L, subtotalPaise)
    DiscountType.PERCENT -> discRaw.coerceIn(0L, 10_000L)
  }
  val computedTotals = SubledgerCalculationEngine.computeInvoiceTotals(subtotalPaise, discountType, previewDiscRaw, chargesPaise)
  val excessPaidPaise = (inv.paidAmountPaise - computedTotals.totalAmountPaise).coerceAtLeast(0L)

  LaunchedEffect(excessPaidPaise) {
    if (excessPaidPaise > 0L) {
      advanceRetentionText = SubledgerCalculationEngine.formatPaiseForInput(excessPaidPaise)
    } else {
      advanceRetentionText = ""
    }
  }

  val currentCustomer = customers.find { it.id == selectedCustomerId }
  val activeLinkedNotes = remember(detail.notesList) { detail.notesList.filter { it.status != NoteStatus.CANCELLED } }
  val hasLifecycleConflict = detail.returns.isNotEmpty() || activeLinkedNotes.isNotEmpty()
  val hasLegacyPackIssue = editLines.any { hasUnavailablePackConversion(it) }

  FullScreenFormModal(
    title = "Edit Sales Invoice #${inv.invoiceNumber}",
    subtitle = currentCustomer?.shopName ?: partyNameSnapshot,
    primaryButtonText = if (isSubmitting) "Updating..." else "Save Changes",
    primaryEnabled = !isSubmitting && editLines.isNotEmpty(),
    primaryTestTag = "confirm_edit_sales_btn",
    modalTestTag = "edit_sales_dialog",
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (hasLifecycleConflict) {
        localError = "Cannot edit invoice after returns or active credit/debit notes exist."
        return@FullScreenFormModal
      }
      if (editReason.isBlank()) {
        localError = "Mandatory edit reason is required."
        return@FullScreenFormModal
      }
      if (discountType == DiscountType.FLAT && discRaw > subtotalPaise) {
        localError = "Flat discount cannot exceed invoice subtotal."
        return@FullScreenFormModal
      }
      if (discountType == DiscountType.PERCENT && discRaw !in 0L..10_000L) {
        localError = "Percentage discount must be between 0% and 100%."
        return@FullScreenFormModal
      }
      val reqLines = mutableListOf<InvoiceLifecycleRepository.EditSalesLineRequest>()
      for (l in editLines) {
        if (hasUnavailablePackConversion(l)) {
          localError = "Historical packaging snapshot is unavailable for '${l.productName}' (${l.unitType.displayName}). Cannot safely compute piece conversion."
          return@FullScreenFormModal
        }
        val uQty = l.unitQuantityText.trim().toIntOrNull()
        val pcs = computeLinePieces(l)
        val uRate = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(l.unitRateText, allowNegative = false, allowEmptyAsZero = true)
        val disc = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(l.itemDiscountText, allowNegative = false, allowEmptyAsZero = true) ?: 0L
        if (uQty == null || uQty <= 0 || pcs <= 0 || uRate == null || uRate < 0L) {
          localError = "Each line item must have positive quantity and valid rate."
          return@FullScreenFormModal
        }
        val gross = try {
          Math.multiplyExact(uQty.toLong(), uRate)
        } catch (_: ArithmeticException) {
          localError = "Line amount overflow for '${l.productName}'."
          return@FullScreenFormModal
        }
        if (disc > gross) {
          localError = "Line discount cannot exceed gross amount for '${l.productName}'."
          return@FullScreenFormModal
        }
        val effPpb = if (l.unitType != UnitType.PIECE) effectivePiecesPerBox(l) else l.piecesPerBoxSnapshot
        val effBpc = if (l.unitType == UnitType.CARTON) effectiveBoxesPerCarton(l) else l.boxesPerCartonSnapshot
        val derivedPiecePrice = if (pcs > 0) gross / pcs.toLong() else uRate
        reqLines.add(
          InvoiceLifecycleRepository.EditSalesLineRequest(
            productId = l.productId,
            productNameSnapshot = l.productName,
            quantityPieces = pcs,
            unitPricePaise = derivedPiecePrice,
            unitType = l.unitType,
            unitQuantity = uQty,
            unitRatePaise = uRate,
            itemDiscountPaise = disc,
            isLogicalUnitRateExplicit = (l.unitType != UnitType.PIECE),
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
          localError = "Advance retention must be between ₹0.00 and ${SubledgerCalculationEngine.formatPaise(excessPaidPaise)}."
          return@FullScreenFormModal
        }
        parsed
      } else null

      val req = InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = inv.id,
        expectedRevisionVersion = inv.revisionVersion,
        customerId = selectedCustomerId,
        partyNameSnapshot = partyNameSnapshot,
        partyPhoneSnapshot = partyPhoneSnapshot,
        partyAddressSnapshot = partyAddressSnapshot,
        invoiceDate = invoiceDate,
        dueDate = dueDate,
        discountType = discountType,
        discountValueRaw = discRaw,
        additionalChargesPaise = chargesPaise,
        paymentMethod = paymentMethod,
        notes = notes,
        lines = reqLines,
        requestedAdvanceRetentionPaise = advRetention,
        refundPaymentMethod = refundPaymentMethod,
        reason = editReason
      )
      localError = null
      onSubmit(req) { localError = it }
    }
  ) {
    if (hasLifecycleConflict) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaRed.copy(alpha = 0.09f),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaRed.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
          .testTag("edit_sales_lifecycle_block_banner")
      ) {
        Text(
          text = "Editing is blocked because this invoice already has recorded returns or active credit/debit notes.",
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
          .testTag("edit_sales_legacy_pack_guard_banner")
      ) {
        Text(
          text = "One or more historical lines lack packaging conversion snapshots (legacy V5 record). Pack ratios will not be fabricated; use Return or Cancel Bill if conversion is needed.",
          fontSize = 12.sp,
          color = FigmaInk,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.padding(10.dp)
        )
      }
    }
    FormSectionCard(title = "Customer Account & Billing Snapshot") {
      EntitySearchSelectorField(
        label = "Customer Account (Mode B Transfer or Keep)",
        selectedTitle = currentCustomer?.shopName ?: "Customer #$selectedCustomerId",
        selectedSubtitle = currentCustomer?.phoneNumber,
        buttonTestTag = "edit_sales_customer_selector",
        onClick = { showCustomerPicker = true }
      )
      OutlinedTextField(
        value = partyNameSnapshot,
        onValueChange = { partyNameSnapshot = it },
        label = { Text("Billed Party Name") },
        singleLine = true,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = partyPhoneSnapshot,
          onValueChange = { partyPhoneSnapshot = it },
          label = { Text("Phone") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
          singleLine = true,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.weight(1f)
        )
        OutlinedTextField(
          value = partyAddressSnapshot,
          onValueChange = { partyAddressSnapshot = it },
          label = { Text("Address") },
          singleLine = true,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.weight(1f)
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceTrackDatePickerField("Invoice Date", invoiceDate, { invoiceDate = it }, Modifier.weight(1f))
        IceTrackDatePickerField("Due Date", dueDate, { dueDate = it }, Modifier.weight(1f))
      }
    }

    FormSectionCard(
      title = "Line Items",
      badgeText = "${editLines.size} items"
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
            .testTag("edit_sales_line_card_$idx")
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "${line.productName} ($unitQty ${line.unitType.shortName} = $pcs pcs • ${SubledgerCalculationEngine.formatPaise(netLine)})",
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
                  val eqPerPiece = if (pcs > 0) netLine / pcs.toLong() else 0L
                  Text(
                    text = "$snapInfo • ~${SubledgerCalculationEngine.formatPaise(eqPerPiece)}/pc",
                    fontSize = 10.sp,
                    color = if (hasUnavailablePackConversion(line)) FigmaRed else FigmaMuted
                  )
                }
              }
              if (editLines.size > 1) {
                IconButton(
                  onClick = { editLines.removeAt(idx) },
                  modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                  Icon(Icons.Default.Delete, contentDescription = "Remove line", tint = FigmaRed, modifier = Modifier.size(18.dp))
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
                      localError = "Cannot convert legacy item '${line.productName}' to ${ut.displayName} without historical pack snapshot."
                      return@FilterChip
                    }
                    val ppb = line.piecesPerBoxSnapshot?.takeIf { it > 0 } ?: curUnit?.piecesPerBox?.takeIf { it > 0 }
                    val bpc = line.boxesPerCartonSnapshot?.takeIf { it > 0 } ?: curUnit?.boxesPerCarton?.takeIf { it > 0 }
                    if ((ut == UnitType.BOX && ppb == null) || (ut == UnitType.CARTON && (ppb == null || bpc == null))) {
                      localError = "Pack ratio is not configured for '${line.productName}' (${ut.displayName})."
                      return@FilterChip
                    }
                    val newRateText = if (!line.isHistoricalLine) {
                      val prod = products.find { it.id == line.productId }
                      if (prod != null) {
                        runCatching {
                          SubledgerCalculationEngine.formatPaiseForInput(
                            PricingResolutionEngine.resolveCustomerUnitPrice(prod, curUnit, null, ut).ratePaise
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
                    localError = null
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
                    .testTag("edit_sales_unit_${idx}_${ut.name}")
                )
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              OutlinedTextField(
                value = line.unitQuantityText,
                onValueChange = { editLines[idx] = line.copy(unitQuantityText = it); localError = null },
                label = { Text("Qty (${line.unitType.shortName})") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier
                  .weight(1f)
                  .testTag("edit_sales_qty_$idx")
              )
              OutlinedTextField(
                value = line.unitRateText,
                onValueChange = { editLines[idx] = line.copy(unitRateText = it); localError = null },
                label = { Text("Rate ₹/${line.unitType.shortName}") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                  .weight(1f)
                  .testTag("edit_sales_rate_$idx")
              )
              OutlinedTextField(
                value = line.itemDiscountText,
                onValueChange = { editLines[idx] = line.copy(itemDiscountText = it); localError = null },
                label = { Text("Disc ₹") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                  .weight(1f)
                  .testTag("edit_sales_disc_$idx")
              )
            }
          }
        }
      }

      if (products.isNotEmpty()) {
        val picked = products.find { it.id == addProductId } ?: products.first()
        EntitySearchSelectorField(
          label = "Product to Add",
          selectedTitle = picked.name,
          selectedSubtitle = "Default Selling Rate: ${SubledgerCalculationEngine.formatPaise(picked.defaultSellingPricePaise)}/pc",
          buttonTestTag = "edit_sales_add_product_selector",
          onClick = { showAddProductPicker = true }
        )
        Button(
          onClick = {
            scope.launch {
              val unit = onGetProductUnit(picked.id)
              unitCache[picked.id] = unit
              editLines.add(
                EditSalesLineState(
                  lineGroupId = "NEW_${picked.id}_${System.nanoTime()}",
                  productId = picked.id,
                  productName = picked.name,
                  unitType = UnitType.PIECE,
                  unitQuantityText = "1",
                  unitRateText = SubledgerCalculationEngine.formatPaiseForInput(picked.defaultSellingPricePaise),
                  itemDiscountText = "0",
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
          Text("Add ${picked.name}", fontSize = 12.sp)
        }
      }
    }

    FormSectionCard(title = "Invoice Discount, Charges & Summary") {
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
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (discountType != DiscountType.NONE) {
          OutlinedTextField(
            value = discountValueText,
            onValueChange = { discountValueText = it },
            label = { Text(if (discountType == DiscountType.FLAT) "Discount (₹)" else "Discount (%)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f)
          )
        }
        OutlinedTextField(
          value = additionalChargesText,
          onValueChange = { additionalChargesText = it },
          label = { Text("Extra Charges (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
      }

      Surface(shape = RoundedCornerShape(10.dp), color = FigmaSoftTeal, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
          DetailAmountRow("Updated Subtotal", computedTotals.subtotalPaise)
          DetailAmountRow("Updated Discount", -computedTotals.discountAmountPaise, valueColor = FigmaAmber)
          DetailAmountRow("Extra Charges", computedTotals.additionalChargesPaise)
          DetailAmountRow("Updated Grand Total", computedTotals.totalAmountPaise, bold = true)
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
            Text(
              text = "Overpayment Split (${SubledgerCalculationEngine.formatPaise(excessPaidPaise)} excess)",
              fontWeight = FontWeight.Bold,
              fontSize = 12.sp,
              color = FigmaInk
            )
            OutlinedTextField(
              value = advanceRetentionText,
              onValueChange = { advanceRetentionText = it },
              label = { Text("Retain as Customer Advance (₹)") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sales_excess_advance_input")
            )
            Text(
              text = "Recorded Refund Payout Liability: ${SubledgerCalculationEngine.formatPaise(refundLiability)}",
              fontSize = 12.sp,
              fontWeight = FontWeight.SemiBold,
              color = FigmaRed
            )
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
        label = { Text("Invoice Notes") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
      OutlinedTextField(
        value = editReason,
        onValueChange = {
          editReason = it
          localError = null
        },
        label = { Text("Mandatory Edit Reason *") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("sales_edit_reason_input")
      )
    }

    FormErrorBanner(errorMessage = localError ?: externalError, testTagValue = "sales_edit_error")
  }

  if (showCustomerPicker) {
    EntitySearchSelectorDialog(
      title = "Select Customer Account",
      options = customers.map { cust ->
        SearchPickerOption(item = cust, id = cust.id, title = cust.shopName, subtitle = cust.phoneNumber)
      },
      selectedId = selectedCustomerId,
      searchTag = "edit_sales_customer_search",
      itemTagPrefix = "edit_sales_customer_option",
      onDismiss = { showCustomerPicker = false },
      onSelect = { cust ->
        selectedCustomerId = cust.id
        partyNameSnapshot = cust.shopName
        partyPhoneSnapshot = cust.phoneNumber
        partyAddressSnapshot = cust.address
        onClearExternalError()
        showCustomerPicker = false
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
          badge = "${SubledgerCalculationEngine.formatPaise(prod.defaultSellingPricePaise)}/pc"
        )
      },
      selectedId = addProductId,
      searchTag = "edit_sales_product_search",
      itemTagPrefix = "edit_sales_product_option",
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
fun SalesReturnDialog(
  detail: SalesInvoiceDetail,
  isSubmitting: Boolean,
  onDismiss: () -> Unit,
  onSubmit: (List<ReturnRepository.RequestedSalesReturnLine>, ReturnSettlementType, PaymentMethod, String, String, (String) -> Unit) -> Unit
) {
  val qtyByItemId = remember { mutableStateMapOf<Long, String>() }
  val condByItemId = remember { mutableStateMapOf<Long, ReturnCondition>() }
  var settlement by remember { mutableStateOf(ReturnSettlementType.CREDIT_NOTE) }
  var refundMethod by remember { mutableStateOf(PaymentMethod.CASH) }
  var reason by remember { mutableStateOf("") }
  var notes by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<String?>(null) }

  FullScreenFormModal(
    title = "Sales Return • #${detail.invoice.invoiceNumber}",
    subtitle = detail.customer?.shopName ?: detail.invoice.partyNameSnapshot,
    primaryButtonText = if (isSubmitting) "Processing..." else "Confirm Return",
    primaryEnabled = !isSubmitting,
    primaryTestTag = "confirm_sales_return_btn",
    modalTestTag = "sales_return_dialog",
    onDismiss = onDismiss,
    onPrimaryClick = {
      if (reason.isBlank()) {
        error = "Return reason is mandatory."
        return@FullScreenFormModal
      }
      val lines = detail.items.mapNotNull { item ->
        val q = qtyByItemId[item.id]?.trim()?.toIntOrNull() ?: 0
        if (q > 0) {
          ReturnRepository.RequestedSalesReturnLine(
            salesInvoiceItemId = item.id,
            quantityPieces = q,
            condition = condByItemId[item.id] ?: ReturnCondition.RESELLABLE
          )
        } else null
      }
      if (lines.isEmpty()) {
        error = "Enter a positive return quantity for at least one item."
        return@FullScreenFormModal
      }
      onSubmit(lines, settlement, refundMethod, reason, notes) { error = it }
    }
  ) {
    if (detail.invoice.additionalChargesPaise > 0L) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaSoftTeal,
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
          .testTag("sales_return_charges_notice")
      ) {
        Text(
          text = "Note: Invoice extra charges (${SubledgerCalculationEngine.formatPaise(detail.invoice.additionalChargesPaise)}) are not automatically refunded on item returns.",
          fontSize = 11.sp,
          color = FigmaInk,
          modifier = Modifier.padding(10.dp)
        )
      }
    }

    var previewCreditPaise = 0L
    FormSectionCard(title = "Items to Return", badgeText = "${detail.items.size} items") {
      detail.items.forEach { item ->
        val prevRet = maxOf(item.returnedQuantityPieces, detail.returnedQtyByInvoiceItemId[item.id] ?: 0)
        val remaining = (item.quantityPieces - prevRet).coerceAtLeast(0)
        val cond = condByItemId[item.id] ?: ReturnCondition.RESELLABLE
        val enteredQty = qtyByItemId[item.id]?.trim()?.toIntOrNull() ?: 0
        val lineEst = if (enteredQty in 1..remaining && item.quantityPieces > 0) {
          runCatching {
            CostAllocationEngine.computeSalesReturnLine(
              originalQuantityPieces = item.quantityPieces,
              previouslyReturnedPieces = prevRet,
              returnQuantityPieces = enteredQty,
              netRefundableLineTotalPaise = item.netRefundableLineTotalPaise,
              previouslyReturnedCreditAmountPaise = item.returnedCreditAmountPaise,
              allocatedCogsPaise = item.allocatedCogsPaise,
              previouslyReturnedTotalCogsConsumedPaise = item.returnedTotalCogsConsumedPaise,
              condition = cond
            ).returnCreditPaise
          }.getOrDefault(0L)
        } else 0L
        previewCreditPaise += lineEst

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = "${item.productNameSnapshot.ifBlank { "Product #${item.productId}" }} [Batch #${item.batchId}] (Max returnable: $remaining pcs)",
              fontWeight = FontWeight.SemiBold,
              fontSize = 13.sp,
              color = FigmaInk
            )
            Text(
              text = "Net Refundable Line Total: ${SubledgerCalculationEngine.formatPaise(item.netRefundableLineTotalPaise)}" +
                if (prevRet > 0) " • Already returned: $prevRet pcs" else "",
              fontSize = 11.sp,
              color = FigmaMuted
            )
            OutlinedTextField(
              value = qtyByItemId[item.id] ?: "",
              onValueChange = { qtyByItemId[item.id] = it; error = null },
              label = { Text("Return Pieces (0 to $remaining)") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("sales_return_qty_${item.id}")
            )
            if (lineEst > 0L) {
              Text(
                text = "Discount-adjusted credit: ${SubledgerCalculationEngine.formatPaise(lineEst)}",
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
                    .testTag("sales_return_cond_${item.id}_${rc.name}")
                )
              }
            }
          }
        }
      }
      if (previewCreditPaise > 0L) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = FigmaSoftTeal,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("sales_return_preview_total")
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text("Estimated Net Return Credit", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FigmaInk)
            Text(SubledgerCalculationEngine.formatPaise(previewCreditPaise), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FigmaTeal)
          }
        }
      }
    }

    FormSectionCard(title = "Settlement Mode") {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(ReturnSettlementType.CREDIT_NOTE, ReturnSettlementType.ADVANCE, ReturnSettlementType.CASH_REFUND).forEach { st ->
          FilterChip(
            selected = settlement == st,
            onClick = { settlement = st },
            label = { Text(st.displayName, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = FigmaSoftTeal, selectedLabelColor = FigmaTeal),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("sales_return_settlement_${st.name}")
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
          .testTag("sales_return_reason_input")
      )
      OutlinedTextField(
        value = notes,
        onValueChange = { notes = it },
        label = { Text("Notes (Optional)") },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormErrorBanner(errorMessage = error, testTagValue = "sales_return_error")
  }
}

@Composable
fun CancelInvoiceDialog(
  invoiceNumber: String,
  paidAmountPaise: Long,
  partyLabel: String,
  isSubmitting: Boolean,
  onDismiss: () -> Unit,
  onConfirm: (String, InvoiceCancellationPaymentMode, (String) -> Unit) -> Unit
) {
  var reason by remember { mutableStateOf("") }
  var mode by remember { mutableStateOf(InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE) }
  var error by remember { mutableStateOf<String?>(null) }

  com.example.ui.components.IceTrackAdaptiveDialog(
    title = "Cancel #$invoiceNumber?",
    onDismiss = onDismiss,
    isDestructive = true,
    dialogTestTag = "cancel_invoice_dialog",
    confirmButtonText = if (isSubmitting) "Cancelling..." else "Cancel Invoice",
    confirmEnabled = !isSubmitting,
    confirmTestTag = "confirm_cancel_invoice_btn",
    onConfirm = {
      if (reason.isBlank()) {
        error = "Cancellation reason is mandatory."
        return@IceTrackAdaptiveDialog
      }
      onConfirm(reason, mode) { error = it }
    },
    dismissButtonText = "Keep Active"
  ) {
    com.example.ui.components.IceTrackWarningBanner(
      message = "This bill will be permanently cancelled for $partyLabel. Its bill number cannot be reused.",
      isError = true
    )
    if (paidAmountPaise > 0L) {
      Text(
        text = "Amount Already Paid: ${SubledgerCalculationEngine.formatPaise(paidAmountPaise)}",
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        color = FigmaAmber
      )
      InvoiceCancellationPaymentMode.values().forEach { opt ->
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable { mode = opt }
            .background(if (mode == opt) FigmaSoftTeal else FigmaWhite, RoundedCornerShape(8.dp))
            .border(1.dp, if (mode == opt) FigmaTeal else FigmaLine, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
          Text(
            text = opt.displayName,
            fontSize = 13.sp,
            fontWeight = if (mode == opt) FontWeight.Bold else FontWeight.Normal,
            color = FigmaInk
          )
        }
      }
    }
    OutlinedTextField(
      value = reason,
      onValueChange = { reason = it; error = null },
      label = { Text("Reason for Cancellation *") },
      modifier = Modifier
        .fillMaxWidth()
        .testTag("cancel_invoice_reason_input")
    )
    FormErrorBanner(errorMessage = error, testTagValue = "cancel_invoice_error")
  }
}
