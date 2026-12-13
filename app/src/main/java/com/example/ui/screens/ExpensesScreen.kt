package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.util.UUID
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.Expense
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.PaymentMethod
import com.example.ui.components.EmptyStateView
import com.example.ui.components.FormErrorBanner
import com.example.ui.components.FormSectionCard
import com.example.ui.components.FullScreenFormModal
import com.example.ui.theme.FigmaBackground
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaRed
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite
import com.example.ui.viewmodel.ExpenseViewModel
import kotlinx.coroutines.launch

@Composable
fun ExpensesScreen(
  viewModel: ExpenseViewModel,
  modifier: Modifier = Modifier
) {
  val expenses by viewModel.allExpenses.collectAsState()
  val isSubmitting by viewModel.isSubmitting.collectAsState()
  var showAddDialog by remember { mutableStateOf(false) }
  var expenseIdemKey by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()

  val totalExpensePaise = expenses.sumOf { it.amountPaise }

  Scaffold(
    containerColor = FigmaBackground,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    floatingActionButton = {
      FloatingActionButton(
        onClick = {
          expenseIdemKey = UUID.randomUUID().toString()
          showAddDialog = true
        },
        containerColor = FigmaTeal,
        contentColor = FigmaWhite,
        modifier = Modifier.testTag("add_expense_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "Record Expense")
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
        .testTag("expenses_screen"),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = FigmaWhite),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
          .fillMaxWidth()
          .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      ) {
        Column(modifier = Modifier.padding(16.dp)) {
          Text(text = "Total Recorded Expenses", style = MaterialTheme.typography.bodySmall, color = FigmaMuted)
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = SubledgerCalculationEngine.formatPaise(totalExpensePaise),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = FigmaInk
          )
          Text(
            text = "Vehicle fuel, maintenance, cold storage electricity & operational costs",
            style = MaterialTheme.typography.labelSmall,
            color = FigmaMuted
          )
        }
      }

      if (expenses.isEmpty()) {
        EmptyStateView(
          icon = Icons.AutoMirrored.Filled.ReceiptLong,
          title = "No Expenses Logged",
          message = "Record distribution fuel, vehicle repairs, dry ice, and cold storage bills to track net business profitability."
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          items(expenses, key = { it.id }) { expense ->
            val deleteIdemKey = rememberSaveable(expense.id) { UUID.randomUUID().toString() }
            ExpenseItemCard(
              expense = expense,
              onDelete = {
                viewModel.softDeleteExpense(expense.id, idempotencyKey = deleteIdemKey) { err ->
                  scope.launch { snackbarHostState.showSnackbar(err) }
                }
              }
            )
          }
        }
      }
    }
  }

  if (showAddDialog) {
    RecordExpenseDialog(
      isSubmitting = isSubmitting,
      onDismiss = { showAddDialog = false },
      onSubmit = { cat, amount, date, method, ref, notes, onError ->
        viewModel.recordExpense(
          category = cat,
          amountPaise = amount,
          expenseDate = date,
          paymentMethod = method,
          referenceNumber = ref,
          notes = notes,
          idempotencyKey = expenseIdemKey,
          onSuccess = {
            expenseIdemKey = UUID.randomUUID().toString()
            showAddDialog = false
          },
          onError = onError
        )
      }
    )
  }
}

@Composable
fun ExpenseItemCard(
  expense: Expense,
  onDelete: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("expense_card_${expense.id}")
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
          text = expense.category.displayName,
          fontWeight = FontWeight.Bold,
          fontSize = 14.sp,
          color = FigmaInk
        )
        Text(
          text = buildString {
            append(SubledgerCalculationEngine.formatDate(expense.expenseDate))
            append(" · ")
            append(expense.paymentMethod.displayName)
            if (expense.referenceNumber.isNotBlank()) append(" · Ref: ${expense.referenceNumber}")
            if (expense.notes.isNotBlank()) append(" · ${expense.notes}")
          },
          fontSize = 12.sp,
          color = FigmaMuted
        )
      }

      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          text = SubledgerCalculationEngine.formatPaise(expense.amountPaise),
          fontWeight = FontWeight.Bold,
          fontSize = 14.sp,
          color = FigmaInk
        )
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
          onClick = onDelete,
          modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag("delete_expense_btn_${expense.id}")
        ) {
          Icon(
            Icons.Default.Delete,
            contentDescription = "Delete expense",
            tint = FigmaRed,
            modifier = Modifier.size(20.dp)
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecordExpenseDialog(
  isSubmitting: Boolean = false,
  onDismiss: () -> Unit,
  onSubmit: (ExpenseCategory, Long, Long, PaymentMethod, String, String, (String) -> Unit) -> Unit
) {
  var selectedCategory by remember { mutableStateOf(ExpenseCategory.VEHICLE_FUEL) }
  var amountInput by rememberSaveable { mutableStateOf("") }
  var expenseDate by rememberSaveable { mutableLongStateOf(System.currentTimeMillis()) }
  var selectedMethod by remember { mutableStateOf(PaymentMethod.UPI) }
  var referenceInput by rememberSaveable { mutableStateOf("") }
  var notesInput by rememberSaveable { mutableStateOf("") }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  val hasUnsavedChanges = amountInput.isNotBlank() || referenceInput.isNotBlank() || notesInput.isNotBlank()

  FullScreenFormModal(
    title = "Record Business Expense",
    subtitle = "Log operating costs for accurate profit tracking",
    primaryButtonText = if (isSubmitting) "Saving..." else "Save Expense",
    primaryEnabled = !isSubmitting,
    primaryTestTag = "save_expense_btn",
    modalTestTag = "record_expense_modal",
    hasUnsavedChanges = hasUnsavedChanges,
    onDismiss = onDismiss,
    onPrimaryClick = {
      val paise = SubledgerCalculationEngine.parseRupeesToPaiseOrNull(
        amountInput,
        allowNegative = false,
        allowEmptyAsZero = false
      )
      if (paise == null || paise <= 0L) {
        errorMessage = "Please enter a valid positive expense amount."
        return@FullScreenFormModal
      }
      errorMessage = null
      onSubmit(
        selectedCategory,
        paise,
        expenseDate,
        selectedMethod,
        referenceInput.trim(),
        notesInput.trim()
      ) { err ->
        errorMessage = err
      }
    }
  ) {
    FormErrorBanner(errorMessage = errorMessage, testTagValue = "expense_form_error")

    FormSectionCard(
      title = "1. Category & Date",
      subtitle = "Select expense classification"
    ) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
      ) {
        ExpenseCategory.values().forEach { cat ->
          val selected = selectedCategory == cat
          FilterChip(
            selected = selected,
            onClick = { selectedCategory = cat; errorMessage = null },
            label = { Text(cat.displayName, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal
            ),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("expense_category_chip_${cat.name}")
          )
        }
      }

      IceTrackDatePickerField(
        label = "Expense Date",
        dateMillis = expenseDate,
        onDateSelected = { expenseDate = it },
        modifier = Modifier.fillMaxWidth()
      )
    }

    FormSectionCard(
      title = "2. Amount & Payment Details",
      subtitle = "Enter spend, mode, and optional receipt reference"
    ) {
      OutlinedTextField(
        value = amountInput,
        onValueChange = { amountInput = it; errorMessage = null },
        label = { Text("Amount (₹) *") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("expense_amount_input")
      )

      Text(
        text = "Payment Method",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = FigmaInk
      )

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
      ) {
        PaymentMethod.values().forEach { method ->
          FilterChip(
            selected = selectedMethod == method,
            onClick = { selectedMethod = method },
            label = { Text(method.displayName, fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = FigmaSoftTeal,
              selectedLabelColor = FigmaTeal
            ),
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("expense_payment_method_${method.name}")
          )
        }
      }

      OutlinedTextField(
        value = referenceInput,
        onValueChange = { referenceInput = it },
        label = { Text("Bill / UPI Reference # (Optional)") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("expense_reference_input")
      )

      OutlinedTextField(
        value = notesInput,
        onValueChange = { notesInput = it },
        label = { Text("Notes (e.g. 50L Diesel, Cold Room Service)") },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("expense_notes_input")
      )
    }
  }
}
