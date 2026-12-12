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
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Store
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
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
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
import com.example.ui.viewmodel.CustomerViewModel
import com.example.ui.viewmodel.CustomerWithBalance

@Composable
fun CustomerListScreen(
  viewModel: CustomerViewModel,
  modifier: Modifier = Modifier,
  onViewCustomerStatement: ((com.example.domain.model.Customer) -> Unit)? = null
) {
  val customersWithBalance by viewModel.customersWithBalance.collectAsState()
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
        modifier = Modifier.testTag("add_customer_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "Add Shop")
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
      // Search Bar (White, Line border)
      OutlinedTextField(
        value = searchQuery,
        onValueChange = viewModel::onSearchQueryChanged,
        placeholder = { Text("Search shop name, owner or phone...", color = FigmaMuted) },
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
          .testTag("customer_search_input")
      )

      Spacer(modifier = Modifier.height(10.dp))

      if (listSummary.totalAllReceivablesPaise > 0L || listSummary.totalAllAdvancesPaise > 0L || listSummary.archivedCount > 0) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = FigmaWhite,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
            .testTag("customer_ssot_summary")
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
                text = "Total Receivables: ${SubledgerCalculationEngine.formatPaise(listSummary.totalAllReceivablesPaise)}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = FigmaInk
              )
              if (listSummary.totalArchivedReceivablesPaise > 0L || listSummary.totalAllAdvancesPaise > 0L) {
                val detail = buildString {
                  if (listSummary.totalArchivedReceivablesPaise > 0L) {
                    append("Archived due: ${SubledgerCalculationEngine.formatPaise(listSummary.totalArchivedReceivablesPaise)}")
                  }
                  if (listSummary.totalAllAdvancesPaise > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append("Adv credit: ${SubledgerCalculationEngine.formatPaise(listSummary.totalAllAdvancesPaise)}")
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
                  .testTag("toggle_archived_customers")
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

      if (customersWithBalance.isEmpty()) {
        EmptyStateView(
          icon = Icons.Default.Store,
          title = "No Retail Shops Registered",
          message = "Register retail grocery and bakery shops to track sales, custom prices, and credit receivables.",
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
              Text("Add Shop", fontWeight = FontWeight.SemiBold)
            }
          }
        )
      } else {
        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier
            .fillMaxSize()
            .testTag("customer_list")
        ) {
          items(customersWithBalance, key = { it.customer.id }) { item ->
            CustomerCard(
              item = item,
              onEdit = {
                viewModel.openEditDialog(item.customer)
                showDialog = true
              },
              onDelete = { viewModel.deleteCustomer(item.customer.id) },
              onViewStatement = onViewCustomerStatement?.let { cb -> { cb(item.customer) } },
              onDialError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
            )
          }
        }
      }
    }
  }

  if (showDialog) {
    AddEditCustomerDialog(
      formState = formState,
      allProducts = allProducts,
      allProductUnits = allProductUnits,
      onDismiss = {
        viewModel.dismissZeroPriceConfirmation()
        showDialog = false
      },
      onSave = {
        viewModel.saveCustomer {
          showDialog = false
        }
      },
      onConfirmZeroPriceSave = {
        viewModel.saveCustomer(confirmZeroPrices = true) {
          showDialog = false
        }
      },
      onDismissZeroPriceDialog = viewModel::dismissZeroPriceConfirmation,
      onUpdateForm = viewModel::updateForm,
      onSetCustomPrice = viewModel::setCustomPrice,
      onSetCustomBoxPrice = viewModel::setCustomBoxPrice
    )
  }
}

@Composable
fun CustomerCard(
  item: CustomerWithBalance,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
  onViewStatement: (() -> Unit)? = null,
  onDialError: (String) -> Unit = {}
) {
  val context = LocalContext.current
  val customer = item.customer

  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("customer_card_${customer.id}")
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = if (customer.isActive) customer.shopName else "${customer.shopName} (Archived)",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (customer.isActive) FigmaInk else FigmaMuted
          )
          if (customer.ownerName.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = "Owner: ${customer.ownerName}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          }
          if (customer.phoneNumber.isNotBlank()) {
            Text(
              text = "Ph: ${customer.phoneNumber}",
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          }
        }

        Row {
          if (customer.phoneNumber.isNotBlank()) {
            IconButton(
              onClick = {
                try {
                  val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${customer.phoneNumber}"))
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
              .testTag("edit_customer_${customer.id}")
          ) {
            Icon(Icons.Default.Edit, contentDescription = "Edit", tint = FigmaTeal)
          }
          if (customer.isActive) {
            IconButton(
              onClick = onDelete,
              modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("delete_customer_${customer.id}")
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
            text = "Payment Terms",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          Text(
            text = "${customer.paymentTermsDays} Days",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = FigmaInk
          )
        }

        Column(horizontalAlignment = Alignment.End) {
          val isNetAdvance = item.outstandingReceivablePaise < 0L
          Text(
            text = if (isNetAdvance) "Advance Credit" else "Outstanding Receivable",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
          if (isNetAdvance) {
            Text(
              text = SubledgerCalculationEngine.formatPaise(kotlin.math.abs(item.outstandingReceivablePaise)),
              fontSize = 16.sp,
              fontWeight = FontWeight.Bold,
              color = FigmaTeal
            )
          } else {
            CurrencyText(
              paise = item.outstandingReceivablePaise,
              isReceivable = true,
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
            .testTag("customer_statement_btn_${customer.id}")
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
fun AddEditCustomerDialog(
  formState: com.example.ui.viewmodel.CustomerFormState,
  allProducts: List<Product>,
  allProductUnits: Map<Long, ProductUnit> = emptyMap(),
  onDismiss: () -> Unit,
  onSave: () -> Unit,
  onConfirmZeroPriceSave: () -> Unit = onSave,
  onDismissZeroPriceDialog: () -> Unit = {},
  onUpdateForm: ((com.example.ui.viewmodel.CustomerFormState) -> com.example.ui.viewmodel.CustomerFormState) -> Unit,
  onSetCustomPrice: (Long, String) -> Unit,
  onSetCustomBoxPrice: (Long, String) -> Unit = { _, _ -> }
) {
  val customPriceCount = remember(formState.customPrices, formState.customBoxPrices) {
    (formState.customPrices.keys + formState.customBoxPrices.keys).count { pid ->
      !formState.customPrices[pid].isNullOrBlank() || !formState.customBoxPrices[pid].isNullOrBlank()
    }
  }
  var customPricesExpanded by remember(formState.id) {
    mutableStateOf(customPriceCount > 0)
  }
  var customPriceSearch by remember(formState.id) { mutableStateOf("") }

  val filteredProducts = remember(allProducts, customPriceSearch) {
    val clean = customPriceSearch.trim()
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
    title = if (formState.id == 0L) "Add Retail Shop" else "Edit Shop Details",
    subtitle = "Shop profile, credit terms, opening ledger & pricing",
    primaryButtonText = when {
      formState.isSaving -> "Saving..."
      formState.isLoadingDetails -> "Loading..."
      else -> "Save Shop"
    },
    primaryEnabled = !formState.isSaving && !formState.isLoadingDetails,
    primaryTestTag = "save_customer_btn",
    modalTestTag = "customer_form_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = onSave
  ) {
    FormErrorBanner(errorMessage = formState.errorMessage, testTagValue = "customer_form_error")

    FormSectionCard(
      title = "1. Shop Identity & Contact",
      subtitle = "Retail store details for billing & reminders"
    ) {
      OutlinedTextField(
        value = formState.shopName,
        onValueChange = { onUpdateForm { s -> s.copy(shopName = it, errorMessage = null) } },
        label = { Text("Shop / Store Name *") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("customer_shop_name_input")
      )

      OutlinedTextField(
        value = formState.ownerName,
        onValueChange = { onUpdateForm { s -> s.copy(ownerName = it) } },
        label = { Text("Owner / Contact Person") },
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
        label = { Text("Shop Location / Address") },
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormSectionCard(
      title = "2. Opening Balance & Credit Terms",
      subtitle = "Baseline subledger receivable/advance and credit control"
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
            .testTag("customer_opening_balance_input")
        )

        OutlinedTextField(
          value = formState.creditLimitRupees,
          onValueChange = { onUpdateForm { s -> s.copy(creditLimitRupees = it, errorMessage = null) } },
          label = { Text("Credit Limit (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
          selected = !formState.openingBalanceIsAdvance,
          onClick = { onUpdateForm { s -> s.copy(openingBalanceIsAdvance = false) } },
          label = { Text("Receivable Due", fontSize = 12.sp) },
          modifier = Modifier.testTag("customer_opening_due_chip")
        )
        FilterChip(
          selected = formState.openingBalanceIsAdvance,
          onClick = { onUpdateForm { s -> s.copy(openingBalanceIsAdvance = true) } },
          label = { Text("Advance Credit", fontSize = 12.sp) },
          modifier = Modifier.testTag("customer_opening_advance_chip")
        )
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        IceTrackDatePickerField(
          label = "Opening Balance Date",
          dateMillis = formState.openingBalanceDate,
          onDateSelected = { millis -> onUpdateForm { s -> s.copy(openingBalanceDate = millis) } },
          modifier = Modifier.weight(1f),
          testTagValue = "customer_opening_date_picker"
        )

        OutlinedTextField(
          value = formState.paymentTermsDays,
          onValueChange = { onUpdateForm { s -> s.copy(paymentTermsDays = it) } },
          label = { Text("Payment Terms (Days)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier.weight(1f)
        )
      }

      if (formState.id != 0L) {
        OutlinedTextField(
          value = formState.openingBalanceEditReason,
          onValueChange = { onUpdateForm { s -> s.copy(openingBalanceEditReason = it) } },
          label = { Text("Opening Balance Change Reason (Audit)") },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("customer_opening_reason_input")
        )
      }

      Surface(
        shape = RoundedCornerShape(10.dp),
        color = FigmaSoftTeal,
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
      ) {
        Text(
          text = "Creates an audited baseline subledger ${if (formState.openingBalanceIsAdvance) "advance credit" else "receivable"} entry.",
          style = MaterialTheme.typography.labelSmall,
          color = FigmaInk,
          modifier = Modifier.padding(10.dp)
        )
      }
    }

    if (allProducts.isNotEmpty()) {
      FormSectionCard(
        title = "3. Shop Special Prices (Optional)",
        subtitle = "Set independent Piece and Box prices (blank uses product default)",
        badgeText = if (customPriceCount > 0) "$customPriceCount set" else "Default prices",
        collapsible = true,
        expanded = customPricesExpanded,
        onToggleExpand = { customPricesExpanded = !customPricesExpanded },
        toggleTestTag = "customer_custom_prices_toggle"
      ) {
        OutlinedTextField(
          value = customPriceSearch,
          onValueChange = { customPriceSearch = it },
          placeholder = { Text("Search product or SKU...", color = FigmaMuted) },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = FigmaMuted) },
          singleLine = true,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("customer_custom_price_search")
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
            val pieceText = formState.customPrices[prod.id] ?: ""
            val boxText = formState.customBoxPrices[prod.id] ?: ""
            val parsedPiece = if (pieceText.isBlank()) null else SubledgerCalculationEngine.parseRupeesToPaiseOrNull(pieceText)
            val parsedBox = if (boxText.isBlank()) null else SubledgerCalculationEngine.parseRupeesToPaiseOrNull(boxText)
            val previewSchedule = if ((pieceText.isBlank() || parsedPiece != null) && (boxText.isBlank() || parsedBox != null)) {
              try {
                Result.success(
                  PricingResolutionEngine.resolveCustomerSchedule(
                    product = prod,
                    productUnit = unit,
                    customerPrice = if (parsedPiece != null || parsedBox != null) {
                      CustomerProductPrice(
                        customerId = formState.id,
                        productId = prod.id,
                        customSellingPricePaise = parsedPiece,
                        customSellingPricePerBoxPaise = parsedBox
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
                .testTag("customer_price_card_${prod.id}")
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
                val prodBoxStr = prod.defaultSellingPricePerBoxPaise?.let {
                  " · Box ${SubledgerCalculationEngine.formatPaise(it)}"
                } ?: ""
                Text(
                  text = "Default: ${SubledgerCalculationEngine.formatPaise(prod.defaultSellingPricePaise)}/pc$prodBoxStr · ${unit.piecesPerBox} pcs/box · ${unit.boxesPerCarton} boxes/ctn",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaMuted
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                  OutlinedTextField(
                    value = pieceText,
                    onValueChange = { onSetCustomPrice(prod.id, it) },
                    label = { Text("Piece (₹, Opt)") },
                    placeholder = { Text(SubledgerCalculationEngine.formatPaiseForInput(prod.defaultSellingPricePaise)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("custom_price_input_${prod.id}")
                  )
                  OutlinedTextField(
                    value = boxText,
                    onValueChange = { onSetCustomBoxPrice(prod.id, it) },
                    label = { Text("Box (₹, Opt)") },
                    placeholder = {
                      Text(
                        prod.defaultSellingPricePerBoxPaise?.let { SubledgerCalculationEngine.formatPaiseForInput(it) }
                          ?: "Auto"
                      )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                      .weight(1f)
                      .testTag("custom_box_price_input_${prod.id}")
                  )
                }

                if (previewSchedule == null) {
                  Text(
                    text = "Enter valid non-negative prices (or leave blank for defaults)",
                    style = MaterialTheme.typography.labelSmall,
                    color = FigmaRed
                  )
                } else if (previewSchedule.isFailure) {
                  Text(
                    text = "Derived Carton price overflows allowed range",
                    style = MaterialTheme.typography.labelSmall,
                    color = FigmaRed
                  )
                } else {
                  val sch = previewSchedule.getOrThrow()
                  val boxSrc = when (sch.box.sourceKind) {
                    PricingSourceKind.CUSTOMER_BOX_OVERRIDE -> "Custom Box"
                    PricingSourceKind.CUSTOMER_PIECE_DERIVED_BOX -> "From Custom Piece"
                    PricingSourceKind.PRODUCT_DEFAULT_BOX -> "Product Box"
                    else -> "From Product Piece"
                  }
                  Text(
                    text = "Effective: Piece ${SubledgerCalculationEngine.formatPaise(sch.piece.ratePaise)} · Box ${SubledgerCalculationEngine.formatPaise(sch.box.ratePaise)} ($boxSrc) · Carton ${SubledgerCalculationEngine.formatPaise(sch.carton.ratePaise)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = FigmaTeal,
                    modifier = Modifier.testTag("customer_effective_preview_${prod.id}")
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
