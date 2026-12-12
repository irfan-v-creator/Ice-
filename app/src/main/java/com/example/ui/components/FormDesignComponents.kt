package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.DiscountType
import com.example.domain.model.UnitType
import com.example.ui.theme.FigmaBackground
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaNavy
import com.example.ui.theme.FigmaRed
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite

/**
 * Full-screen responsive Material 3 form modal with sticky header,
 * max-width centered scrollable form body, and keyboard/navigation-bar aware sticky footer.
 */
@Composable
fun FullScreenFormModal(
  title: String,
  subtitle: String? = null,
  primaryButtonText: String,
  primaryEnabled: Boolean = true,
  primaryTestTag: String? = null,
  modalTestTag: String? = null,
  hasUnsavedChanges: Boolean = false,
  onDismiss: () -> Unit,
  onPrimaryClick: () -> Unit,
  content: @Composable ColumnScope.() -> Unit
) {
  var showUnsavedConfirm by remember { mutableStateOf(false) }
  val requestDismiss: () -> Unit = {
    if (hasUnsavedChanges) {
      showUnsavedConfirm = true
    } else {
      onDismiss()
    }
  }

  BackHandler(onBack = requestDismiss)

  Dialog(
    onDismissRequest = requestDismiss,
    properties = DialogProperties(
      usePlatformDefaultWidth = false,
      decorFitsSystemWindows = false
    )
  ) {
    Surface(
      color = FigmaBackground,
      modifier = Modifier
        .fillMaxSize()
        .then(if (modalTestTag != null) Modifier.testTag(modalTestTag) else Modifier)
    ) {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .statusBarsPadding()
      ) {
        // Sticky Header
        Surface(color = FigmaWhite, shadowElevation = 0.dp) {
          Column(modifier = Modifier.fillMaxWidth()) {
            Row(
              modifier = Modifier
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                  text = title,
                  style = MaterialTheme.typography.titleLarge,
                  color = FigmaInk,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                  Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = FigmaMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                }
              }
              IconButton(
                onClick = requestDismiss,
                modifier = Modifier
                  .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                  .testTag("form_modal_close_btn")
              ) {
                Icon(
                  imageVector = Icons.Default.Close,
                  contentDescription = "Close $title",
                  tint = FigmaInk
                )
              }
            }
            HorizontalDivider(thickness = 1.dp, color = FigmaLine)
          }
        }

        // Scrollable Body
        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
          contentAlignment = Alignment.TopCenter
        ) {
          Column(
            modifier = Modifier
              .widthIn(max = 640.dp)
              .fillMaxWidth()
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
          )
        }

        // Sticky Footer
        Surface(color = FigmaWhite, shadowElevation = 0.dp) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .navigationBarsPadding()
              .imePadding()
          ) {
            HorizontalDivider(thickness = 1.dp, color = FigmaLine)
            Row(
              modifier = Modifier
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              OutlinedButton(
                onClick = requestDismiss,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("form_modal_cancel_btn")
              ) {
                Text(text = "Cancel", color = FigmaInk, fontWeight = FontWeight.SemiBold)
              }

              Button(
                onClick = onPrimaryClick,
                enabled = primaryEnabled,
                colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                modifier = Modifier
                  .weight(1f)
                  .defaultMinSize(minHeight = 48.dp)
                  .then(if (primaryTestTag != null) Modifier.testTag(primaryTestTag) else Modifier)
              ) {
                Text(
                  text = primaryButtonText,
                  fontWeight = FontWeight.SemiBold,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }
      }
    }
  }

  if (showUnsavedConfirm) {
    IceTrackAdaptiveDialog(
      title = "Discard unsaved changes?",
      onDismiss = { showUnsavedConfirm = false },
      isDestructive = true,
      dialogTestTag = "unsaved_changes_dialog",
      confirmButtonText = "Discard",
      confirmTestTag = "discard_changes_btn",
      onConfirm = {
        showUnsavedConfirm = false
        onDismiss()
      },
      dismissButtonText = "Keep Editing",
      dismissTestTag = "keep_editing_btn"
    ) {
      Text(
        text = "You have unsaved details in this form. If you leave now, those changes will be lost.",
        style = MaterialTheme.typography.bodyMedium,
        color = FigmaInk
      )
    }
  }
}

/**
 * Standardized Figma-styled responsive confirmation/info dialog with scrollable content,
 * WCAG-accessible contrast, and >= 48dp touch targets on all action buttons.
 */
@Composable
fun IceTrackAdaptiveDialog(
  title: String,
  onDismiss: () -> Unit,
  confirmButtonText: String? = null,
  onConfirm: (() -> Unit)? = null,
  confirmEnabled: Boolean = true,
  confirmTestTag: String? = null,
  dismissButtonText: String = "Cancel",
  dismissTestTag: String? = null,
  dialogTestTag: String? = null,
  isDestructive: Boolean = false,
  isWarning: Boolean = false,
  dismissOnBackPress: Boolean = true,
  dismissOnClickOutside: Boolean = true,
  content: @Composable ColumnScope.() -> Unit
) {
  val accentColor = when {
    isDestructive -> FigmaRed
    isWarning -> com.example.ui.theme.FigmaAmber
    else -> FigmaTeal
  }
  val titleColor = when {
    isDestructive -> FigmaRed
    isWarning -> com.example.ui.theme.FigmaAmber
    else -> FigmaInk
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(
      usePlatformDefaultWidth = false,
      dismissOnBackPress = dismissOnBackPress,
      dismissOnClickOutside = dismissOnClickOutside
    ),
    containerColor = FigmaWhite,
    shape = RoundedCornerShape(16.dp),
    modifier = Modifier
      .fillMaxWidth(0.94f)
      .widthIn(max = 520.dp)
      .then(if (dialogTestTag != null) Modifier.testTag(dialogTestTag) else Modifier),
    title = {
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = titleColor
      )
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
      )
    },
    confirmButton = {
      if (confirmButtonText != null && onConfirm != null) {
        Button(
          onClick = onConfirm,
          enabled = confirmEnabled,
          colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = FigmaWhite),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .then(if (confirmTestTag != null) Modifier.testTag(confirmTestTag) else Modifier)
        ) {
          Text(confirmButtonText, fontWeight = FontWeight.SemiBold)
        }
      }
    },
    dismissButton = {
      OutlinedButton(
        onClick = onDismiss,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .then(if (dismissTestTag != null) Modifier.testTag(dismissTestTag) else Modifier)
      ) {
        Text(dismissButtonText, color = FigmaInk, fontWeight = FontWeight.Medium)
      }
    }
  )
}

@Composable
fun IceTrackWarningBanner(
  message: String,
  modifier: Modifier = Modifier,
  isError: Boolean = false,
  testTagValue: String? = null
) {
  val accent = if (isError) FigmaRed else com.example.ui.theme.FigmaAmber
  Surface(
    color = accent.copy(alpha = if (isError) 0.08f else 0.12f),
    shape = RoundedCornerShape(10.dp),
    modifier = modifier
      .fillMaxWidth()
      .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
      .then(if (testTagValue != null) Modifier.testTag(testTagValue) else Modifier)
  ) {
    Row(
      modifier = Modifier.padding(12.dp),
      verticalAlignment = Alignment.Top,
      horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Icon(
        imageVector = Icons.Default.WarningAmber,
        contentDescription = if (isError) "Error notice" else "Important warning",
        tint = accent,
        modifier = Modifier.size(20.dp)
      )
      Text(
        text = message,
        color = if (isError) FigmaRed else FigmaInk,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium
      )
    }
  }
}

@Composable
fun FormSectionCard(
  title: String,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  badgeText: String? = null,
  badgeColor: Color = FigmaTeal,
  collapsible: Boolean = false,
  expanded: Boolean = true,
  onToggleExpand: (() -> Unit)? = null,
  toggleTestTag: String? = null,
  content: @Composable ColumnScope.() -> Unit
) {
  Card(
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(14.dp))
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .then(
            if (collapsible && onToggleExpand != null) {
              Modifier
                .defaultMinSize(minHeight = 48.dp)
                .clickable(onClick = onToggleExpand)
                .then(if (toggleTestTag != null) Modifier.testTag(toggleTestTag) else Modifier)
            } else {
              Modifier
            }
          ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
          Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = FigmaInk
          )
          if (!subtitle.isNullOrBlank()) {
            Text(
              text = subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          }
        }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          if (!badgeText.isNullOrBlank()) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = badgeColor.copy(alpha = 0.12f)
            ) {
              Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = badgeColor,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
              )
            }
          }
          if (collapsible) {
            Icon(
              imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
              contentDescription = if (expanded) "Collapse $title" else "Expand $title",
              tint = FigmaMuted
            )
          }
        }
      }

      if (!collapsible || expanded) {
        content()
      }
    }
  }
}

@Composable
fun FormErrorBanner(
  errorMessage: String?,
  testTagValue: String = "form_error_banner"
) {
  errorMessage?.let { msg ->
    Surface(
      color = FigmaRed.copy(alpha = 0.08f),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaRed.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
        .testTag(testTagValue)
    ) {
      Row(
        modifier = Modifier.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Icon(
          imageVector = Icons.Default.WarningAmber,
          contentDescription = "Error",
          tint = FigmaRed,
          modifier = Modifier.size(18.dp)
        )
        Text(
          text = msg,
          color = FigmaRed,
          style = MaterialTheme.typography.bodySmall,
          fontWeight = FontWeight.Medium
        )
      }
    }
  }
}

data class SearchPickerOption<T>(
  val item: T,
  val id: Long,
  val title: String,
  val subtitle: String = "",
  val badge: String = ""
)

@Composable
fun EntitySearchSelectorField(
  label: String,
  selectedTitle: String,
  selectedSubtitle: String?,
  buttonTestTag: String,
  placeholder: String = "Tap to choose",
  onClick: () -> Unit
) {
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = FigmaBackground,
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(10.dp))
      .defaultMinSize(minHeight = 52.dp)
      .clickable(onClick = onClick)
      .testTag(buttonTestTag)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = FigmaMuted)
        Text(
          text = selectedTitle.ifBlank { placeholder },
          style = MaterialTheme.typography.titleSmall,
          color = if (selectedTitle.isBlank()) FigmaMuted else FigmaInk,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        if (!selectedSubtitle.isNullOrBlank()) {
          Text(
            text = selectedSubtitle,
            style = MaterialTheme.typography.bodySmall,
            color = FigmaNavy,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
      Surface(
        shape = RoundedCornerShape(6.dp),
        color = FigmaSoftTeal
      ) {
        Text(
          text = "Change",
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = FigmaTeal,
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
      }
    }
  }
}

@Composable
fun <T> EntitySearchSelectorDialog(
  title: String,
  options: List<SearchPickerOption<T>>,
  selectedId: Long,
  searchTag: String = "entity_picker_search",
  itemTagPrefix: String = "entity_picker_item",
  onDismiss: () -> Unit,
  onSelect: (T) -> Unit
) {
  var query by remember { mutableStateOf("") }
  val filtered = remember(options, query) {
    val clean = query.trim()
    if (clean.isEmpty()) options else options.filter {
      it.title.contains(clean, ignoreCase = true) ||
        it.subtitle.contains(clean, ignoreCase = true) ||
        it.badge.contains(clean, ignoreCase = true)
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    containerColor = FigmaWhite,
    shape = RoundedCornerShape(16.dp),
    modifier = Modifier
      .fillMaxWidth(0.94f)
      .widthIn(max = 520.dp),
    title = { Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = FigmaInk) },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          placeholder = { Text("Search...", color = FigmaMuted) },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = FigmaMuted) },
          singleLine = true,
          shape = RoundedCornerShape(10.dp),
          colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = FigmaWhite,
            unfocusedContainerColor = FigmaWhite,
            focusedBorderColor = FigmaTeal,
            unfocusedBorderColor = FigmaLine
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag(searchTag)
        )

        if (filtered.isEmpty()) {
          Text(
            text = "No matching entries found.",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted,
            modifier = Modifier.padding(vertical = 12.dp)
          )
        } else {
          LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            items(filtered, key = { it.id }) { opt ->
              val isSelected = opt.id == selectedId
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) FigmaSoftTeal else FigmaWhite,
                modifier = Modifier
                  .fillMaxWidth()
                  .border(
                    width = 1.dp,
                    color = if (isSelected) FigmaTeal else FigmaLine,
                    shape = RoundedCornerShape(10.dp)
                  )
                  .defaultMinSize(minHeight = 48.dp)
                  .clickable { onSelect(opt.item) }
                  .testTag("${itemTagPrefix}_${opt.id}")
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                      text = opt.title,
                      style = MaterialTheme.typography.titleSmall,
                      color = if (isSelected) FigmaTeal else FigmaInk,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                    if (opt.subtitle.isNotBlank()) {
                      Text(
                        text = opt.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = FigmaMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                    }
                  }
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                  ) {
                    if (opt.badge.isNotBlank()) {
                      Text(
                        text = opt.badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FigmaNavy
                      )
                    }
                    if (isSelected) {
                      Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Selected",
                        tint = FigmaTeal,
                        modifier = Modifier.size(18.dp)
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      OutlinedButton(
        onClick = onDismiss,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
      ) {
        Text("Close", color = FigmaInk, fontWeight = FontWeight.SemiBold)
      }
    }
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnitTypeSelectorRow(
  selectedUnit: UnitType,
  piecesPerBox: Int,
  boxesPerCarton: Int,
  tagPrefix: String,
  onSelectUnit: (UnitType) -> Unit
) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    UnitType.values().forEach { unit ->
      val labelText = when (unit) {
        UnitType.PIECE -> "Piece (1 pc)"
        UnitType.BOX -> "Box ($piecesPerBox pcs)"
        UnitType.CARTON -> "Carton (${piecesPerBox * boxesPerCarton} pcs)"
      }
      FilterChip(
        selected = selectedUnit == unit,
        onClick = { onSelectUnit(unit) },
        label = { Text(labelText, style = MaterialTheme.typography.labelMedium) },
        colors = FilterChipDefaults.filterChipColors(
          selectedContainerColor = FigmaSoftTeal,
          selectedLabelColor = FigmaNavy
        ),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("${tagPrefix}_${unit.name}")
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InvoiceDiscountAndChargesInputs(
  discountType: DiscountType,
  discountValueText: String,
  additionalChargesText: String,
  tagPrefix: String,
  onDiscountTypeChange: (DiscountType) -> Unit,
  onDiscountValueChange: (String) -> Unit,
  onAdditionalChargesChange: (String) -> Unit,
  chargesLabel: String = "Extra Charges (₹)"
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
    Text(
      text = "Invoice Discount & Extra Charges",
      style = MaterialTheme.typography.labelLarge,
      color = FigmaNavy,
      fontWeight = FontWeight.SemiBold
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      DiscountType.values().forEach { dtype ->
        val label = when (dtype) {
          DiscountType.NONE -> "No Discount"
          DiscountType.FLAT -> "Flat (₹)"
          DiscountType.PERCENT -> "Percent (%)"
        }
        FilterChip(
          selected = discountType == dtype,
          onClick = { onDiscountTypeChange(dtype) },
          label = { Text(label, style = MaterialTheme.typography.labelMedium) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FigmaSoftTeal,
            selectedLabelColor = FigmaNavy
          ),
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("${tagPrefix}_discount_type_${dtype.name}")
        )
      }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
      if (discountType != DiscountType.NONE) {
        OutlinedTextField(
          value = discountValueText,
          onValueChange = onDiscountValueChange,
          label = { Text(if (discountType == DiscountType.PERCENT) "Discount (%)" else "Discount (₹)") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          singleLine = true,
          modifier = Modifier
            .weight(1f)
            .testTag("${tagPrefix}_discount_input")
        )
      }
      OutlinedTextField(
        value = additionalChargesText,
        onValueChange = onAdditionalChargesChange,
        label = { Text(chargesLabel) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier
          .weight(1f)
          .testTag("${tagPrefix}_charges_input")
      )
    }
  }
}

fun convertQuantityToPieces(
  unitQuantity: Int,
  unitType: UnitType,
  piecesPerBox: Int,
  boxesPerCarton: Int
): Int {
  if (unitQuantity <= 0) return 0
  val safeBox = piecesPerBox.coerceAtLeast(1)
  val safeCtn = boxesPerCarton.coerceAtLeast(1)
  return when (unitType) {
    UnitType.PIECE -> unitQuantity
    UnitType.BOX -> unitQuantity * safeBox
    UnitType.CARTON -> unitQuantity * safeBox * safeCtn
  }
}

fun formatUnitQuantitySummary(
  unitQuantity: Int,
  unitType: UnitType,
  quantityPieces: Int
): String {
  return when (unitType) {
    UnitType.PIECE -> "$quantityPieces pcs"
    UnitType.BOX -> "$unitQuantity Box ($quantityPieces pcs)"
    UnitType.CARTON -> "$unitQuantity Ctn ($quantityPieces pcs)"
  }
}

@Composable
fun ZeroPriceConfirmationDialog(
  zeroPriceLabels: List<String>,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  title: String = "Confirm ₹0.00 Price",
  introText: String = "You entered ₹0.00 (free or promotional rate) for:",
  hintText: String = "Leave optional fields blank if you want them to use the default price instead. Save with ₹0.00?",
  confirmButtonText: String = "Yes, Save ₹0.00"
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = FigmaWhite,
    modifier = Modifier.testTag("zero_price_confirm_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Default.WarningAmber,
        contentDescription = "Zero price warning",
        tint = FigmaRed
      )
    },
    title = {
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = FigmaInk
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = introText,
          style = MaterialTheme.typography.bodyMedium,
          color = FigmaInk
        )
        zeroPriceLabels.forEach { label ->
          Text(
            text = "• $label",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = FigmaNavy
          )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = hintText,
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirm,
        colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("confirm_zero_price_btn")
      ) {
        Text(confirmButtonText, fontWeight = FontWeight.SemiBold)
      }
    },
    dismissButton = {
      OutlinedButton(
        onClick = onDismiss,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("cancel_zero_price_btn")
      ) {
        Text("Go Back", color = FigmaMuted)
      }
    }
  )
}

fun formatPricingSourceLabel(
  sourceKind: com.example.domain.model.PricingSourceKind?,
  isManualOverride: Boolean = false
): String {
  if (isManualOverride) return "Manual Override"
  return when (sourceKind) {
    com.example.domain.model.PricingSourceKind.CUSTOMER_PIECE_OVERRIDE -> "Customer Piece Rate"
    com.example.domain.model.PricingSourceKind.CUSTOMER_BOX_OVERRIDE -> "Customer Box Rate"
    com.example.domain.model.PricingSourceKind.CUSTOMER_PIECE_DERIVED_BOX -> "Customer Piece × Pack"
    com.example.domain.model.PricingSourceKind.SUPPLIER_PIECE_OVERRIDE -> "Supplier Piece Cost"
    com.example.domain.model.PricingSourceKind.SUPPLIER_BOX_OVERRIDE -> "Supplier Box Cost"
    com.example.domain.model.PricingSourceKind.SUPPLIER_PIECE_DERIVED_BOX -> "Supplier Piece × Pack"
    com.example.domain.model.PricingSourceKind.PRODUCT_DEFAULT_BOX -> "Product Box Rate"
    com.example.domain.model.PricingSourceKind.PRODUCT_PIECE_DERIVED_BOX -> "Default Piece × Pack"
    com.example.domain.model.PricingSourceKind.PRODUCT_DEFAULT_PIECE -> "Default Piece Rate"
    com.example.domain.model.PricingSourceKind.CARTON_DERIVED_FROM_BOX -> "Derived Carton (Box × N)"
    com.example.domain.model.PricingSourceKind.MANUAL_OVERRIDE -> "Manual Override"
    null -> "Standard Rate"
  }
}

