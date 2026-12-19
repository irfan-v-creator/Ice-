package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.sync.LiveRulesCompatibilityStatus
import com.example.ui.theme.FigmaAmber
import com.example.ui.theme.FigmaInk
import com.example.ui.theme.FigmaLine
import com.example.ui.theme.FigmaMuted
import com.example.ui.theme.FigmaNavy
import com.example.ui.theme.FigmaRed
import com.example.ui.theme.FigmaSoftTeal
import com.example.ui.theme.FigmaTeal
import com.example.ui.theme.FigmaWhite
import com.example.ui.viewmodel.CloudSyncViewModel
import com.example.ui.viewmodel.PreFlightBusyStep
import com.example.ui.viewmodel.PreFlightUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CloudSyncPreActivationCard(
  preFlight: PreFlightUiState,
  cloudSyncViewModel: CloudSyncViewModel,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val formatter = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }

  var passphrase by rememberSaveable { mutableStateOf("") }
  var confirmPassphrase by rememberSaveable { mutableStateOf("") }
  var showPassphrase by rememberSaveable { mutableStateOf(false) }
  var ownerChecked by rememberSaveable(preFlight.ownerApproved) {
    mutableStateOf(preFlight.ownerApproved)
  }

  val exportBackupLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json")
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    coroutineScope.launch {
      val json = cloudSyncViewModel.loadVerifiedBackupJsonForExport()
      if (json.isNullOrBlank()) {
        cloudSyncViewModel.reportBackupExportOutcome(
          success = false,
          message = "Create and verify an encrypted backup first before saving a copy."
        )
        return@launch
      }
      val writeAndReadBackResult = withContext(Dispatchers.IO) {
        runCatching {
          val payloadBytes = json.toByteArray(Charsets.UTF_8)
          context.contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(payloadBytes)
            stream.flush()
          } ?: error("Unable to open destination file.")
          context.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes()
          } ?: payloadBytes
        }
      }
      writeAndReadBackResult.fold(
        onSuccess = { readBackBytes ->
          cloudSyncViewModel.verifyAndRecordExternalBackupExport(readBackBytes)
        },
        onFailure = { err ->
          cloudSyncViewModel.reportBackupExportOutcome(
            success = false,
            message = err.message ?: "Failed to save encrypted backup copy."
          )
        }
      )
    }
  }

  val isBusy = preFlight.busyStep != PreFlightBusyStep.NONE

  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = FigmaWhite),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    modifier = modifier
      .fillMaxWidth()
      .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
      .testTag("cloud_sync_preflight_card")
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Icon(Icons.Default.Shield, contentDescription = null, tint = FigmaNavy)
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Cloud Sync Activation Preparation",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = FigmaInk
          )
          Text(
            text = "Complete these 4 non-destructive safety checks before requesting live Cloud Sync activation.",
            style = MaterialTheme.typography.bodySmall,
            color = FigmaMuted
          )
        }
      }

      preFlight.statusMessage?.let { msg ->
        Surface(
          color = FigmaSoftTeal,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaTeal, RoundedCornerShape(10.dp))
            .testTag("preflight_status_banner")
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = msg,
              style = MaterialTheme.typography.bodySmall,
              color = FigmaInk,
              modifier = Modifier.weight(1f)
            )
            TextButton(
              onClick = cloudSyncViewModel::clearPreFlightMessages,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
              Text("OK", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
            }
          }
        }
      }

      preFlight.errorMessage?.let { err ->
        Surface(
          color = FigmaRed.copy(alpha = 0.08f),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaRed.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .testTag("preflight_error_banner")
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = FigmaRed,
              modifier = Modifier.weight(1f)
            )
            TextButton(
              onClick = cloudSyncViewModel::clearPreFlightMessages,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
              Text("Dismiss", color = FigmaRed, fontWeight = FontWeight.SemiBold)
            }
          }
        }
      }

      preFlight.stalenessNotice?.let { staleMsg ->
        Surface(
          color = FigmaAmber.copy(alpha = 0.12f),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaAmber.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
            .testTag("preflight_stale_warning_banner")
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = FigmaAmber, modifier = Modifier.size(18.dp))
            Text(
              text = staleMsg,
              style = MaterialTheme.typography.bodySmall,
              color = FigmaInk,
              modifier = Modifier.weight(1f)
            )
          }
        }
      }

      HorizontalDivider(color = FigmaLine)

      // STEP 1: Verified Encrypted Safety Backup
      PreFlightStepHeader(
        stepNumber = 1,
        title = "Verified Encrypted Safety Backup",
        completed = preFlight.backupVerified
      )
      Text(
        text = "Creates an AES-256-GCM encrypted backup of all 28 business tables and verifies round-trip decryption and SHA-256 integrity.",
        style = MaterialTheme.typography.bodySmall,
        color = FigmaMuted
      )
      if (preFlight.backupVerified) {
        val verifiedTime = preFlight.backupVerifiedAtMs?.let { formatter.format(Date(it)) } ?: ""
        Surface(
          color = FigmaSoftTeal,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaTeal.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .testTag("preflight_backup_verified_badge")
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = "Backup Verified (SHA-256: ${preFlight.backupSha256?.take(16).orEmpty()}…)",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = FigmaNavy
            )
            if (verifiedTime.isNotBlank()) {
              Text(
                text = "Verified on $verifiedTime",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaMuted
              )
            }
            if (preFlight.externalBackupExported) {
              val exportTime = preFlight.externalBackupExportedAtMs?.let { formatter.format(Date(it)) } ?: ""
              Text(
                text = if (exportTime.isNotBlank()) "External copy SHA-256 verified on $exportTime" else "External copy SHA-256 verified",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = FigmaTeal,
                modifier = Modifier.testTag("preflight_external_export_badge")
              )
            }
          }
        }
      }

      OutlinedTextField(
        value = passphrase,
        onValueChange = { passphrase = it },
        label = { Text("Backup Passphrase (min 8 characters)") },
        singleLine = true,
        enabled = !isBusy,
        visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
          IconButton(onClick = { showPassphrase = !showPassphrase }) {
            Icon(
              imageVector = if (showPassphrase) Icons.Default.VisibilityOff else Icons.Default.Visibility,
              contentDescription = if (showPassphrase) "Hide passphrase" else "Show passphrase"
            )
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("preflight_passphrase_input")
      )

      OutlinedTextField(
        value = confirmPassphrase,
        onValueChange = { confirmPassphrase = it },
        label = { Text("Confirm Backup Passphrase") },
        singleLine = true,
        enabled = !isBusy,
        visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("preflight_confirm_passphrase_input")
      )

      Button(
        onClick = {
          cloudSyncViewModel.createVerifiedEncryptedBackup(passphrase, confirmPassphrase)
        },
        enabled = !isBusy,
        colors = ButtonDefaults.buttonColors(containerColor = FigmaNavy, contentColor = FigmaWhite),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 48.dp)
          .testTag("preflight_create_backup_btn")
      ) {
        if (preFlight.busyStep == PreFlightBusyStep.CREATING_BACKUP) {
          CircularProgressIndicator(color = FigmaWhite, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text("Encrypting & Verifying Backup...")
        } else {
          Icon(Icons.Default.Lock, contentDescription = null)
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (preFlight.backupVerified) "Re-create & Verify Backup" else "Create & Verify Encrypted Backup",
            fontWeight = FontWeight.SemiBold
          )
        }
      }

      if (preFlight.hasExportableBackupJson) {
        OutlinedButton(
          onClick = {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            exportBackupLauncher.launch("icetrack_safety_backup_$timestamp.enc.json")
          },
          enabled = !isBusy,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("preflight_export_backup_btn")
        ) {
          Icon(Icons.Default.SaveAlt, contentDescription = null, tint = FigmaTeal)
          Spacer(modifier = Modifier.width(8.dp))
          Text("Save Encrypted Copy to Device", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
        }
      }

      HorizontalDivider(color = FigmaLine)

      // STEP 2: Non-Destructive Local vs Cloud Comparison & Live Rules Probe
      PreFlightStepHeader(
        stepNumber = 2,
        title = "Non-Destructive Local vs Cloud Comparison",
        completed = preFlight.comparisonDone
      )
      Text(
        text = "Inspects your local database against live Firestore (strictly read-only — zero local or cloud edits) and verifies V6 security rules compatibility.",
        style = MaterialTheme.typography.bodySmall,
        color = FigmaMuted
      )

      OutlinedButton(
        onClick = { cloudSyncViewModel.runLocalVsCloudComparison() },
        enabled = !isBusy,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .defaultMinSize(minHeight = 48.dp)
          .testTag("preflight_compare_btn")
      ) {
        if (preFlight.busyStep == PreFlightBusyStep.COMPARING_DATA) {
          CircularProgressIndicator(color = FigmaNavy, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text("Comparing Local & Cloud...", color = FigmaNavy)
        } else {
          Icon(Icons.Default.CompareArrows, contentDescription = null, tint = FigmaNavy)
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (preFlight.comparisonDone) "Re-run Read-Only Comparison" else "Compare Local & Cloud Data",
            color = FigmaNavy,
            fontWeight = FontWeight.SemiBold
          )
        }
      }

      preFlight.liveRulesStatus?.let { rulesStatus ->
        val needsDeploy = rulesStatus == LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED
        val bgColor = if (needsDeploy) FigmaAmber.copy(alpha = 0.12f) else FigmaSoftTeal
        val borderColor = if (needsDeploy) FigmaAmber.copy(alpha = 0.6f) else FigmaTeal.copy(alpha = 0.6f)
        Surface(
          color = bgColor,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .testTag("preflight_rules_status_badge")
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Text(
              text = rulesStatus.displayLabel,
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = if (needsDeploy) FigmaInk else FigmaNavy
            )
            preFlight.latestComparison?.let { report ->
              val wsText = if (report.remoteWorkspaceExists) {
                "Cloud Workspace: Schema V${report.remoteWorkspaceSchemaVersion ?: "legacy"}"
              } else {
                "Cloud Workspace: Not created yet (first sync)"
              }
              Text(wsText, style = MaterialTheme.typography.labelSmall, color = FigmaMuted)
              Text(
                text = "Local: ${report.totalLocalRecords} | Cloud: ${report.totalCloudRecords} | Matched: ${report.matchedRecords} | Collisions: ${report.potentialIdCollisions} | Conflicts: ${report.potentialConflicts}",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaInk
              )
              if (report.blockedV6Collections.isNotEmpty()) {
                Text(
                  text = "Blocked V6 collections until rules deploy: ${report.blockedV6Collections.joinToString(", ")}",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaRed
                )
              }
            }
          }
        }
      }

      HorizontalDivider(color = FigmaLine)

      // STEP 3: Recovery Preview
      PreFlightStepHeader(
        stepNumber = 3,
        title = "Non-Destructive Recovery Preview",
        completed = preFlight.backupVerified && preFlight.comparisonDone
      )
      val preview = preFlight.recoveryPreview
      if (preview != null) {
        Surface(
          color = FigmaWhite,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaLine, RoundedCornerShape(8.dp))
            .testTag("preflight_recovery_preview_box")
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            preview.summaryLines.forEach { line ->
              Text(
                text = "• $line",
                style = MaterialTheme.typography.bodySmall,
                color = FigmaInk
              )
            }
          }
        }
      } else if (preFlight.backupVerified && preFlight.comparisonDone) {
        Text(
          text = "Both backup and comparison are persisted for your account. Tap 'Re-run Read-Only Comparison' above to view detailed per-collection counts.",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )
      } else {
        Text(
          text = "Complete Step 1 (Verified Backup) and Step 2 (Read-Only Comparison) to generate your recovery preview.",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )
      }

      HorizontalDivider(color = FigmaLine)

      // STEP 4: Explicit Owner Confirmation
      PreFlightStepHeader(
        stepNumber = 4,
        title = "Explicit Owner Confirmation",
        completed = preFlight.ownerApproved
      )
      val canConfirm = preFlight.backupVerified &&
        !preFlight.backupStale &&
        preFlight.comparisonDone &&
        !preFlight.comparisonStale &&
        preFlight.liveRulesStatus != LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED &&
        !isBusy

      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
      ) {
        Checkbox(
          checked = ownerChecked,
          onCheckedChange = { ownerChecked = it },
          enabled = canConfirm && !preFlight.ownerApproved,
          modifier = Modifier.testTag("preflight_owner_confirm_checkbox")
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
          text = "I have verified my encrypted safety backup and reviewed the non-destructive local/cloud comparison. I confirm readiness for Cloud Sync activation once V6 rules are authorized.",
          style = MaterialTheme.typography.bodySmall,
          color = if (canConfirm) FigmaInk else FigmaMuted,
          modifier = Modifier.weight(1f)
        )
      }

      if (preFlight.ownerApproved) {
        val approvedTime = preFlight.ownerApprovedAtMs?.let { formatter.format(Date(it)) } ?: ""
        Surface(
          color = FigmaSoftTeal,
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaTeal, RoundedCornerShape(8.dp))
            .testTag("preflight_owner_approved_badge")
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = "Owner Pre-Activation Confirmation Recorded",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = FigmaNavy
            )
            if (approvedTime.isNotBlank()) {
              Text(
                text = "Confirmed on $approvedTime",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaMuted
              )
            }
          }
        }
        OutlinedButton(
          onClick = {
            ownerChecked = false
            cloudSyncViewModel.revokeOwnerPreFlightApproval()
          },
          enabled = !isBusy,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("preflight_revoke_approval_btn")
        ) {
          Text("Revoke Owner Confirmation", color = FigmaRed, fontWeight = FontWeight.SemiBold)
        }
      } else {
        Button(
          onClick = { cloudSyncViewModel.recordOwnerPreFlightApproval(ownerChecked) },
          enabled = canConfirm && ownerChecked,
          colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("preflight_record_approval_btn")
        ) {
          if (preFlight.busyStep == PreFlightBusyStep.RECORDING_APPROVAL) {
            CircularProgressIndicator(color = FigmaWhite, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Recording Confirmation...")
          } else {
            Text("Record Owner Confirmation", fontWeight = FontWeight.SemiBold)
          }
        }
      }

      if (preFlight.remainingBlockers.isNotEmpty()) {
        Surface(
          color = FigmaAmber.copy(alpha = 0.08f),
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaAmber.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .testTag("preflight_blockers_box")
        ) {
          Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              Icon(Icons.Default.Warning, contentDescription = null, tint = FigmaAmber, modifier = Modifier.size(16.dp))
              Text(
                text = "Remaining Activation Requirements",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = FigmaInk
              )
            }
            preFlight.remainingBlockers.forEach { blocker ->
              Text(
                text = "• $blocker",
                style = MaterialTheme.typography.labelSmall,
                color = FigmaInk
              )
            }
          }
        }
      }

      if (preFlight.liveSyncActivated) {
        Surface(
          color = FigmaSoftTeal,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, FigmaTeal, RoundedCornerShape(10.dp))
            .testTag("preflight_live_sync_active_badge")
        ) {
          Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = FigmaTeal, modifier = Modifier.size(20.dp))
            Text(
              text = "Live Cloud Sync is active for this account.",
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.SemiBold,
              color = FigmaNavy,
              modifier = Modifier.weight(1f)
            )
          }
        }
      } else {
        Button(
          onClick = { cloudSyncViewModel.activateLiveCloudSync() },
          enabled = preFlight.readyToActivateLiveSync && !isBusy,
          colors = ButtonDefaults.buttonColors(containerColor = FigmaNavy, contentColor = FigmaWhite),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("preflight_activate_live_sync_btn")
        ) {
          if (preFlight.busyStep == PreFlightBusyStep.ACTIVATING_LIVE_SYNC) {
            CircularProgressIndicator(color = FigmaWhite, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Verifying & Activating...")
          } else {
            Icon(Icons.Default.Shield, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Activate Live Cloud Sync", fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }
  }
}

@Composable
private fun PreFlightStepHeader(
  stepNumber: Int,
  title: String,
  completed: Boolean
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    Icon(
      imageVector = Icons.Default.CheckCircle,
      contentDescription = if (completed) "Completed" else "Pending",
      tint = if (completed) FigmaTeal else FigmaLine,
      modifier = Modifier.size(20.dp)
    )
    Text(
      text = "Step $stepNumber: $title",
      style = MaterialTheme.typography.bodyMedium,
      fontWeight = FontWeight.SemiBold,
      color = FigmaInk,
      modifier = Modifier.weight(1f)
    )
    Text(
      text = if (completed) "Done" else "Pending",
      style = MaterialTheme.typography.labelSmall,
      fontWeight = FontWeight.Bold,
      color = if (completed) FigmaTeal else FigmaAmber
    )
  }
}
