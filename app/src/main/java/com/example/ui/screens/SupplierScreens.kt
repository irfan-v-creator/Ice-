package com.example.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.ui.components.CurrencyText
import com.example.ui.components.EmptyStateView
import com.example.ui.components.FormErrorBanner
import com.example.ui.components.FormSectionCard
import com.example.ui.components.FullScreenFormModal
import com.example.ui.components.ZeroPriceConfirmationDialog
import com.example.ui.theme.FigmaBackground
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaNavy
import com.example.ui.theme.FigmaRed
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite
import com.example.ui.viewmodel.SupplierViewModel
import com.example.ui.viewmodel.SupplierWithBalance

@Composable
fun SupplierListScreen(
  viewModel: SupplierViewModel,
  modifier: Modifier = Modifier,
  onViewSupplierStatement: ((com.example.domain.model.Supplier) -> Unit)? = null
) {
  val suppliersWithBalance by viewModel.suppliersWithBalance.collectAsState()
  val searchQuery by viewModel.searchQuery.collectAsState()
  val includeArchived by viewModel.includeArchived.collectAsState()
  val listSummary by viewModel.listSummary.collectAsState()
  val formState by viewModel.formState.collectAsState()
  val allProducts by viewModel.allProducts.collectAsState()
  val allProductUnits by viewModel.allProductUnits.collectAsState()

  var showDialog by remember { mutableStateOf(false) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()

  Scaffold(
    containerColor = FigmaBackground,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    floatingActionButton = {
      FloatingActionButton(
        onClick = {
          viewModel.openAddDialog()
          showDialog = true
        },
        containerColor = FigmaTeal,
        contentColor = FigmaWhite,
        modifier = Modifier.testTag("add_supplier_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "Add Supplier")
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
      // Search Input (White, Line border)
      OutlinedTextField(
        value = searchQuery,
        onValueChange = viewModel::onSearchQueryChanged,
        placeholder = { Text("Search supplier name or contact...", color = FigmaMuted) },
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
          .testTag("supplier_search_input")
      )

      Spacer(modifier = Modifier.height(10.dp))

      if (listSummary.totalAllPayablesPaise > 0L || listSummary.totalAllAdvancesPaise > 0L || listSummary.archivedCount > 0) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
            .testTag("supplier_ssot_summary")
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Total Payables: ${SubledgerCalculationEngine.formatPaise(listSummary.totalAllPayablesPaise)}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = FigmaInk
              )
              if (listSummary.totalArchivedPayablesPaise > 0L || listSummary.totalAllAdvancesPaise > 0L) {
                val detail = buildString {
                  if (listSummary.totalArchivedPayablesPaise > 0L) {
                    append("Archived due: ${SubledgerCalculationEngine.formatPaise(listSummary.totalArchivedPayablesPaise)}")
                  }
                  if (listSummary.totalAllAdvancesPaise > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append("Adv paid: ${SubledgerCalculationEngine.formatPaise(listSummary.totalAllAdvancesPaise)}")
                  }
                }
                Text(text = detail, fontSize = 11.sp, color = FigmaTeal)
              }
            }
            if (listSummary.archivedCount > 0) {
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (includeArchived) FigmaNavy else FigmaSoftTeal,
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .border(1.dp, if (includeArchived) FigmaNavy else FigmaTeal, RoundedCornerShape(8.dp))
                  .clickable { viewModel.toggleIncludeArchived() }
                  .testTag("toggle_archived_suppliers")
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Text(
                    text = if (includeArchived) "Showing Archived (${listSummary.archivedCount})" else "Show Archived (${listSummary.archivedCount})",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (includeArchived) FigmaWhite else FigmaNavy
                  )
                }
              }
            }
          }
        }
        Spacer(modifier = Modifier.height(10.dp))
      }

      if (suppliersWithBalance.isEmpty()) {
        EmptyStateView(
          icon = Icons.Default.Business,
          title = "No Suppliers Registered",
          message = "Register your ice cream factories and production suppliers to track purchasing and payables.",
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
              Text("Add Supplier", fontWeight = FontWeight.SemiBold)
            }
          }
        )
      } else {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier
            .fillMaxSize()
            .testTag("supplier_list")
        ) {
          items(suppliersWithBalance, key = { it.supplier.id }) { item ->
            SupplierCard(
              item = item,
              onEdit = {
                viewModel.openEditDialog(item.supplier)
                showDialog = true
              },
              onDelete = { viewModel.deleteSupplier(item.supplier.id) },
              onViewStatement = onViewSupplierStatement?.let { cb -> { cb(item.supplier) } },
              onDialError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
          }
        }
      }
    }
  }

  if (showDialog) {
    AddEditSupplierDialog(
      formState = formState,
      allProducts = allProducts,
      allProductUnits = allProductUnits,
      onDismiss = {
        viewModel.dismissZeroPriceConfirmation()
        showDialog = false
      },
      onSave = {
        viewModel.saveSupplier {
          showDialog = false
        }
      },
      onConfirmZeroPriceSave = {
        viewModel.saveSupplier(confirmZeroPrices = true) {
          showDialog = false
        }
      },
      onDismissZeroPriceDialog = viewModel::dismissZeroPriceConfirmation,
      onUpdateForm = viewModel::updateForm,
      onSetProductPieceCost = viewModel::setProductPieceCost,
      onSetProductBoxCost = viewModel::setProductBoxCost,
      onSetProductSupplierCode = viewModel::setProductSupplierCode,
      onTogglePreferredProduct = viewModel::togglePreferredProduct
    )
  }
}

@Composable
fun SupplierCard(
  item: SupplierWithBalance,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
  onViewStatement: (() -> Unit)? = null,
  onDialError: (String) -> Unit = {}
) {
  val context = LocalContext.current
  val supplier = item.supplier

  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("supplier_card_${supplier.id}")
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = if (supplier.isActive) supplier.name else "${supplier.name} (Archived)",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (supplier.isActive) FigmaInk else FigmaMuted
          )
          if (supplier.contactPerson.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = "Contact: ${supplier.contactPerson}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          }
          if (supplier.phoneNumber.isNotBlank()) {
            Text(
              text = "Ph: ${supplier.phoneNumber}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          }
        }

        Row {
          if (supplier.phoneNumber.isNotBlank()) {
            IconButton(
              onClick = {
                try {
                  val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${supplier.phoneNumber}"))
                  context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                  onDialError("No phone dialer app available on this device.")
                }
              }
            ) {
              Icon(Icons.Default.Call, contentDescription = "Call", tint = FigmaTeal)
            }
          }
          IconButton(
            onClick = onEdit,
            modifier = Modifier
              .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
              .testTag("edit_supplier_${supplier.id}")
          ) {
            Icon(Icons.Default.Edit, contentDescription = "Edit", tint = FigmaTeal)
          }
          if (supplier.isActive) {
            IconButton(
              onClick = onDelete,
              modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("delete_supplier_${supplier.id}")
            ) {
              Icon(Icons.Default.Delete, contentDescription = "Delete", tint = FigmaRed)
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(10.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column {
          Text(
            text = "Credit Terms",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          Text(
            text = "${supplier.creditTermsDays} Days",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = FigmaInk
          )
        }

        Column(horizontalAlignment = Alignment.End) {
          val isNetAdvance = item.outstandingPayablePaise < 0L
          Text(
            text = if (isNetAdvance) "Advance Credit Paid" else "Outstanding Payable",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          if (isNetAdvance) {
            Text(
              text = SubledgerCalculationEngine.formatPaise(kotlin.math.abs(item.outstandingPayablePaise)),
              fontSize = 16.sp,
              fontWeight = FontWeight.Bold,
              color = FigmaTeal
            )
          } else {
            CurrencyText(
              paise = item.outstandingPayablePaise,
              isReceivable = false,
              fontSize = 16,
              fontWeight = FontWeight.Bold
            )
            if (item.availableAdvancePaise > 0L) {
              Text(
                text = "Adv: ${SubledgerCalculationEngine.formatPaise(item.availableAdvancePaise)}",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaTeal,
                fontWeight = FontWeight.Medium
              )
            }
          }
        }
      }

      if (onViewStatement != null) {
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
          onClick = onViewStatement,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("supplier_statement_btn_${supplier.id}")
        ) {
          Text(
            text = "View Account Statement & Ledger",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = FigmaNavy
          )
        }
      }
    }
  }
}

@Composable
fun AddEditSupplierDialog(
  formState: com.example.ui.viewmodel.SupplierFormState,
  allProducts: List<Product> = emptyList(),
  allProductUnits: Map<Long, ProductUnit> = emptyMap(),
  onDismiss: () -> Unit,
  onSave: () -> Unit,
  onConfirmZeroPriceSave: () -> Unit = onSave,
  onDismissZeroPriceDialog: () -> Unit = {},
  onUpdateForm: ((com.example.ui.viewmodel.SupplierFormState) -> com.example.ui.viewmodel.SupplierFormState) -> Unit,
  onSetProductPieceCost: (Long, String) -> Unit = { _, _ -> },
  onSetProductBoxCost: (Long, String) -> Unit = { _, _ -> },
  onSetProductSupplierCode: (Long, String) -> Unit = { _, _ -> },
  onTogglePreferredProduct: (Long) -> Unit = {}
) {
  val customCostCount = remember(
    formState.productPieceCosts,
    formState.productBoxCosts,
    formState.productSupplierCodes,
    formState.preferredProductIds
  ) {
    (formState.productPieceCosts.keys + formState.productBoxCosts.keys + formState.productSupplierCodes.keys + formState.preferredProductIds)
      .distinct()
      .count { pid ->
        !formState.productPieceCosts[pid].isNullOrBlank() ||
          !formState.productBoxCosts[pid].isNullOrBlank() ||
          !formState.productSupplierCodes[pid].isNullOrBlank() ||
          pid in formState.preferredProductIds
      }
  }
  var productCostsExpanded by remember(formState.id) {
    mutableStateOf(customCostCount > 0)
  }
  var productCostSearch by remember(formState.id) { mutableStateOf("") }
  val filteredProducts = remember(allProducts, productCostSearch) {
    val clean = productCostSearch.trim()
    if (clean.isEmpty()) allProducts else allProducts.filter {
      it.name.contains(clean, ignoreCase = true) || it.sku.contains(clean, ignoreCase = true)
    }
  }

  val initialSnapshot = remember(formState.id, formState.isLoadingDetails) {
    if (formState.isLoadingDetails) null else formState.copy(errorMessage = null, isSaving = false, isLoadingDetails = false)
  }
  val hasUnsavedChanges = initialSnapshot != null &&
    formState.copy(errorMessage = null, isSaving = false, isLoadingDetails = false) != initialSnapshot

  FullScreenFormModal(
    title = if (formState.id == 0L) "Add Supplier" else "Edit Supplier",
    subtitle = "Supplier details, credit terms & product purchase costs",
    primaryButtonText = when {
      formState.isSaving -> "Saving..."
      formState.isLoadingDetails -> "Loading..."
      else -> "Save Supplier"
    },
    primaryEnabled = !formState.isSaving && !formState.isLoadingDetails,
    primaryTestTag = "save_supplier_btn",
    modalTestTag = "supplier_form_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = onSave
  ) {
    FormErrorBanner(errorMessage = formState.errorMessage, testTagValue = "supplier_form_error")

    FormSectionCard(
      title = "1. Supplier Identity & Contact",
      subtitle = "Company, contact person & depot location"
    ) {
      OutlinedTextField(
        value = formState.name,
        onValueChange = { onUpdateForm { s -> s.copy(name = it, errorMessage = null) } },
        label = { Text("Supplier / Company Name *") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("supplier_name_input")
      )

      OutlinedTextField(
        value = formState.contactPerson,
        onValueChange = { onUpdateForm { s -> s.copy(contactPerson = it) } },
        label = { Text("Contact Person") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
      )

      OutlinedTextField(
        value = formState.phoneNumber,
        onValueChange = { onUpdateForm { s -> s.copy(phoneNumber = it) } },
        label = { Text("Phone Number") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
      )

      OutlinedTextField(
        value = formState.address,
        onValueChange = { onUpdateForm { s -> s.copy(address = it) } },
        label = { Text("Factory / Depot Address") },
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormSectionCard(
      title = "2. Opening Balance & Credit Terms",
      subtitle = "Baseline payable or advance credit & payment terms"
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
          value = formState.openingBalanceRupees,
          onValueChange = { onUpdateForm { s -> s.copy(openingBalanceRupees = it, errorMessage = null) } },
          label = { Text("Opening Balance (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("supplier_opening_balance_input")
        )

        OutlinedTextField(
          value = formState.creditTermsDays,
          onValueChange = { onUpdateForm { s -> s.copy(creditTermsDays = it) } },
          label = { Text("Credit Terms (Days)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
          selected = !formState.openingBalanceIsAdvance,
          onClick = { onUpdateForm { s -> s.copy(openingBalanceIsAdvance = false) } },
          label = { Text("Payable Due", fontSize = 12.sp) },
          modifier = Modifier.testTag("supplier_opening_due_chip")
        )
        FilterChip(
          selected = formState.openingBalanceIsAdvance,
          onClick = { onUpdateForm { s -> s.copy(openingBalanceIsAdvance = true) } },
          label = { Text("Advance Paid", fontSize = 12.sp) },
          modifier = Modifier.testTag("supplier_opening_advance_chip")
        )
      }

      IceTrackDatePickerField(
        label = "Opening Balance Date",
        dateMillis = formState.openingBalanceDate,
        onDateSelected = { millis -> onUpdateForm { s -> s.copy(openingBalanceDate = millis) } },
        testTagValue = "supplier_opening_date_picker"
      )

      if (formState.id != 0L) {
        OutlinedTextField(
          value = formState.openingBalanceEditReason,
          onValueChange = { onUpdateForm { s -> s.copy(openingBalanceEditReason = it) } },
          label = { Text("Opening Balance Change Reason (Audit)") },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("supplier_opening_reason_input")
        )
      }

      OutlinedTextField(
        value = formState.creditLimitRupees,
        onValueChange = { onUpdateForm { s -> s.copy(creditLimitRupees = it) } },
        label = { Text("Credit Limit (₹, 0 = Unlimited)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("supplier_credit_limit_input")
      )

      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaSoftTeal,
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
      ) {
        Text(
          text = "Creates an audited baseline subledger ${if (formState.openingBalanceIsAdvance) "advance paid" else "payable"} entry.",
          style = MaterialTheme.typography.labelSmall,
          color = FigmaInk,
          modifier = Modifier.padding(10.dp)
        )
      }
    }

    if (allProducts.isNotEmpty()) {
      FormSectionCard(
        title = "3. Supplier Product Costs (Optional)",
        subtitle = "Set independent Piece and Box purchase costs (blank uses product default)",
        badgeText = if (customCostCount > 0) "$customCostCount set" else "Default costs",
        collapsible = true,
        expanded = productCostsExpanded,
        onToggleExpand = { productCostsExpanded = !productCostsExpanded },
        toggleTestTag = "supplier_product_costs_toggle"
      ) {
        OutlinedTextField(
          value = productCostSearch,
          onValueChange = { productCostSearch = it },
          placeholder = { Text("Search product or SKU...", color = FigmaMuted) },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = FigmaMuted) },
          singleLine = true,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("supplier_product_cost_search")
        )

        if (filteredProducts.isEmpty()) {
          Text(
            text = "No matching products.",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted
          )
        } else {
          filteredProducts.forEach { prod ->
            val unit = allProductUnits[prod.id] ?: ProductUnit(productId = prod.id, piecesPerBox = 10, boxesPerCarton = 10)
            val pieceText = formState.productPieceCosts[prod.id] ?: ""
            val boxText = formState.productBoxCosts[prod.id] ?: ""
            val codeText = formState.productSupplierCodes[prod.id] ?: ""
            val isPreferred = prod.id in formState.preferredProductIds
            val parsedPiece = if (pieceText.isBlank()) null else SubledgerCalculationEngine.parseRupeesToPaiseOrNull(pieceText)
            val parsedBox = if (boxText.isBlank()) null else SubledgerCalculationEngine.parseRupeesToPaiseOrNull(boxText)
            val previewSchedule = if ((pieceText.isBlank() || parsedPiece != null) && (boxText.isBlank() || parsedBox != null)) {
              try {
                Result.success(
                  PricingResolutionEngine.resolveSupplierSchedule(
                    product = prod,
                    productUnit = unit,
                    supplierMapping = if (parsedPiece != null || parsedBox != null) {
                      ProductSupplier(
                        productId = prod.id,
                        supplierId = formState.id,
                        purchaseCostPaise = parsedPiece,
                        purchaseCostPerBoxPaise = parsedBox
                      )
                    } else null
                  )
                )
              } catch (e: Exception) {
                Result.failure(e)
              }
            } else null

            Surface(
              shape = RoundedCornerShape(10.dp),
              color = FigmaBackground,
              modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
                .testTag("supplier_cost_card_${prod.id}")
            ) {
              Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Text(
                  text = prod.name,
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold,
                  color = FigmaInk
                )
                val prodBoxStr = prod.defaultPurchasePricePerBoxPaise?.let {
                  " · Box ${SubledgerCalculationEngine.formatPaise(it)}"
                } ?: ""
                Text(
                  text = "Default Buy: ${SubledgerCalculationEngine.formatPaise(prod.defaultPurchasePricePaise)}/pc$prodBoxStr · ${unit.piecesPerBox} pcs/box · ${unit.boxesPerCarton} boxes/ctn",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaMuted
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                  OutlinedTextField(
                    value = pieceText,
                    onValueChange = { onSetProductPieceCost(prod.id, it) },
                    label = { Text("Piece Cost (₹, Opt)") },
                    placeholder = { Text(SubledgerCalculationEngine.formatPaiseForInput(prod.defaultPurchasePricePaise)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("supplier_piece_cost_input_${prod.id}")
                  )
                  OutlinedTextField(
                    value = boxText,
                    onValueChange = { onSetProductBoxCost(prod.id, it) },
                    label = { Text("Box Cost (₹, Opt)") },
                    placeholder = {
                      Text(
                        prod.defaultPurchasePricePerBoxPaise?.let { SubledgerCalculationEngine.formatPaiseForInput(it) }
                          ?: "Auto"
                      )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("supplier_box_cost_input_${prod.id}")
                  )
                }

                Row(
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  modifier = Modifier.fillMaxWidth()
                ) {
                  OutlinedTextField(
                    value = codeText,
                    onValueChange = { onSetProductSupplierCode(prod.id, it) },
                    label = { Text("Supplier SKU (Opt)") },
                    singleLine = true,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("supplier_prod_code_input_${prod.id}")
                  )
                  FilterChip(
                    selected = isPreferred,
                    onClick = { onTogglePreferredProduct(prod.id) },
                    label = { Text("Preferred", fontSize = 12.sp) },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("supplier_prod_preferred_chip_${prod.id}")
                  )
                }

                if (previewSchedule == null) {
                  Text(
                    text = "Enter valid non-negative costs (or leave blank for defaults)",
                    style = MaterialTheme.typography.labelSmall,
                    color = FigmaRed
                  )
                } else if (previewSchedule.isFailure) {
                  Text(
                    text = "Derived Carton cost overflows allowed range",
                    style = MaterialTheme.typography.labelSmall,
                    color = FigmaRed
                  )
                } else {
                  val sch = previewSchedule.getOrThrow()
                  val boxSrc = when (sch.box.sourceKind) {
                    PricingSourceKind.SUPPLIER_BOX_OVERRIDE -> "Supplier Box"
                    PricingSourceKind.SUPPLIER_PIECE_DERIVED_BOX -> "From Supplier Piece"
                    PricingSourceKind.PRODUCT_DEFAULT_BOX -> "Product Box"
                    else -> "From Product Piece"
                  }
                  Text(
                    text = "Effective: Piece ${SubledgerCalculationEngine.formatPaise(sch.piece.ratePaise)} · Box ${SubledgerCalculationEngine.formatPaise(sch.box.ratePaise)} ($boxSrc) · Carton ${SubledgerCalculationEngine.formatPaise(sch.carton.ratePaise)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = FigmaTeal,
                    modifier = Modifier.testTag("supplier_effective_preview_${prod.id}")
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  if (formState.pendingZeroPriceConfirmations.isNotEmpty()) {
    ZeroPriceConfirmationDialog(
      zeroPriceLabels = formState.pendingZeroPriceConfirmations,
      onConfirm = onConfirmZeroPriceSave,
      onDismiss = onDismissZeroPriceDialog
    )
  }
}
