package com.example.ui.screens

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
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.sync.SyncNetworkPreference
import com.example.domain.engine.ConflictResolutionStrategy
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CloudSyncSection(
  cloudSyncViewModel: CloudSyncViewModel,
  onSignOut: () -> Unit,
  modifier: Modifier = Modifier
) {
  val syncState by cloudSyncViewModel.uiState.collectAsStateWithLifecycle()
  val formatter = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
  val lastSyncLabel = syncState.lastSyncedAtEpochMs?.let { formatter.format(Date(it)) } ?: "Not synced yet"

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Text(
      text = "Cloud Sync & Google Account (Firestore)",
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.Bold,
      color = FigmaInk
    )

    Card(
      shape = RoundedCornerShape(12.dp),
      colors = CardDefaults.cardColors(containerColor = FigmaWhite),
      elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
      modifier = Modifier
        .fillMaxWidth()
        .border(1.dp, FigmaLine, RoundedCornerShape(12.dp))
        .testTag("cloud_sync_card")
    ) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(Icons.Default.CloudDone, contentDescription = null, tint = FigmaTeal)
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = syncState.userDisplayName.ifBlank { "Signed-in Business Owner" },
              fontWeight = FontWeight.SemiBold,
              style = MaterialTheme.typography.bodyMedium,
              color = FigmaInk
            )
            Text(
              text = syncState.userEmail.ifBlank { "UID: ${syncState.uid}" },
              style = MaterialTheme.typography.bodySmall,
              color = FigmaMuted
            )
          }
        }

        Text(
          text = "Synced: ${syncState.syncedCount} | Pending: ${syncState.pendingCount} | Conflicts: ${syncState.conflictCount} | Failed: ${syncState.failedCount}",
          style = MaterialTheme.typography.bodySmall,
          fontWeight = FontWeight.Medium,
          color = FigmaNavy
        )
        Text(
          text = "Last Cloud Sync: $lastSyncLabel",
          style = MaterialTheme.typography.bodySmall,
          color = FigmaMuted
        )

        syncState.pauseBannerMessage?.let { pauseMsg ->
          Surface(
            color = FigmaAmber.copy(alpha = 0.12f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaAmber.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
              .testTag("cloud_sync_paused_banner")
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.Warning, contentDescription = null, tint = FigmaAmber, modifier = Modifier.size(18.dp))
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(pauseMsg, fontSize = 12.sp, color = FigmaInk)
                Text(
                  text = "Pre-Activation Gate: Encrypted Backup=${if (syncState.preFlightBackupVerified) "Verified" else "Required"} | Comparison=${if (syncState.preFlightComparisonDone) "Done" else "Required"} | Approval=${if (syncState.preFlightOwnerApproved) "Recorded" else "Required"}",
                  fontSize = 11.sp,
                  color = FigmaMuted
                )
              }
            }
          }
        }

        syncState.lastSummaryMessage?.let { summary ->
          Surface(
            color = FigmaSoftTeal,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaTeal, RoundedCornerShape(10.dp))
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(summary, style = MaterialTheme.typography.bodySmall, color = FigmaInk, modifier = Modifier.weight(1f))
              TextButton(
                onClick = cloudSyncViewModel::clearMessages,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
              ) {
                Text("Dismiss", style = MaterialTheme.typography.labelMedium, color = FigmaNavy, fontWeight = FontWeight.SemiBold)
              }
            }
          }
        }

        syncState.errorMessage?.let { err ->
          Surface(
            color = FigmaRed.copy(alpha = 0.08f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaRed.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
              .testTag("cloud_sync_error_banner")
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(err, style = MaterialTheme.typography.bodySmall, color = FigmaRed, modifier = Modifier.weight(1f))
              TextButton(
                onClick = cloudSyncViewModel::clearMessages,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
              ) {
                Text("Dismiss", style = MaterialTheme.typography.labelMedium, color = FigmaRed, fontWeight = FontWeight.SemiBold)
              }
            }
          }
        }

        if (syncState.conflictGroups.isNotEmpty()) {
          Surface(
            color = FigmaAmber.copy(alpha = 0.08f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .border(1.dp, FigmaAmber.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
              .testTag("cloud_sync_conflicts_panel")
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = FigmaAmber)
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = "${syncState.conflicts.size} Sync Conflicts (${syncState.conflictGroups.size} Groups) Require Owner Review",
                  fontWeight = FontWeight.Bold,
                  style = MaterialTheme.typography.bodyMedium,
                  color = FigmaInk
                )
              }

              // Render ALL conflict groups without truncation so financial conflicts are never hidden
              syncState.conflictGroups.forEach { group ->
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, if (group.isFinancialAggregate) FigmaRed.copy(alpha = 0.45f) else FigmaLine, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Text(
                    text = group.title,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodySmall,
                    color = FigmaInk
                  )
                  if (group.isFinancialAggregate) {
                    Text(
                      text = "Financial Transaction Group — Reconcile together to preserve ledger, stock & invoice balance.",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Medium,
                      color = FigmaRed
                    )
                  }
                  group.candidates.forEach { conflict ->
                    Column(
                      modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                      verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                      Text(
                        text = "${conflict.displayLabel} (Local Rev ${conflict.localRevision} vs Cloud Rev ${conflict.cloudRevision})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = FigmaNavy
                      )
                      conflict.fieldDiffs.forEach { diff ->
                        Text(
                          text = "• ${diff.fieldName}: Local=${diff.localValue} | Cloud=${diff.cloudValue}",
                          style = MaterialTheme.typography.labelSmall,
                          color = FigmaMuted
                        )
                      }
                      conflict.stockReconciliation?.let { stock ->
                        Surface(
                          color = if (stock.isOversold) FigmaRed.copy(alpha = 0.08f) else FigmaSoftTeal,
                          shape = RoundedCornerShape(8.dp),
                          modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .border(
                              1.dp,
                              if (stock.isOversold) FigmaRed.copy(alpha = 0.5f) else FigmaTeal.copy(alpha = 0.6f),
                              RoundedCornerShape(8.dp)
                            )
                            .testTag("stock_conflict_preview_${conflict.localId}")
                        ) {
                          Column(
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                          ) {
                            Text(
                              text = if (stock.isOversold) {
                                "OVERSOLD STOCK WARNING (${stock.movementDerivedQtyPieces} pcs)"
                              } else {
                                "Movement-Reconciled Balance: ${stock.movementDerivedQtyPieces} pcs"
                              },
                              style = MaterialTheme.typography.labelSmall,
                              fontWeight = FontWeight.Bold,
                              color = if (stock.isOversold) FigmaRed else FigmaNavy
                            )
                            Text(
                              text = stock.explanation,
                              style = MaterialTheme.typography.labelSmall,
                              color = FigmaInk
                            )
                            if (!stock.isOversold) {
                              Button(
                                onClick = { cloudSyncViewModel.reconcileStockConflict(conflict) },
                                enabled = !syncState.isSyncing && !syncState.isCloudSyncPaused,
                                colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                  .fillMaxWidth()
                                  .defaultMinSize(minHeight = 48.dp)
                                  .testTag("conflict_reconcile_stock_${conflict.localId}")
                              ) {
                                Text(
                                  text = "Reconcile Stock (${stock.movementDerivedQtyPieces} pcs)",
                                  style = MaterialTheme.typography.labelMedium,
                                  fontWeight = FontWeight.SemiBold
                                )
                              }
                            }
                          }
                        }
                      }
                    }
                  }
                  val containsStockBatchConflict = group.candidates.any { it.entityType == "product_batches" }
                  val hasOversoldStock = group.candidates.any { it.stockReconciliation?.isOversold == true }
                  if (containsStockBatchConflict) {
                    Surface(
                      color = if (hasOversoldStock) FigmaRed.copy(alpha = 0.08f) else FigmaAmber.copy(alpha = 0.10f),
                      shape = RoundedCornerShape(8.dp),
                      modifier = Modifier
                        .fillMaxWidth()
                        .border(
                          1.dp,
                          if (hasOversoldStock) FigmaRed.copy(alpha = 0.45f) else FigmaAmber.copy(alpha = 0.5f),
                          RoundedCornerShape(8.dp)
                        )
                        .testTag("stock_conflict_unsafe_actions_blocked_${group.groupId}")
                    ) {
                      Text(
                        text = if (hasOversoldStock) {
                          "Keep Local / Use Cloud disabled for stock safety. Both original sales and stock movements are preserved. Record a legitimate sales edit, return, or stock receipt first, then reconcile from verified movements."
                        } else {
                          "Keep Local / Use Cloud disabled for stock batches. Use Reconcile Stock from verified movements above to preserve all sales and stock history."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasOversoldStock) FigmaRed else FigmaInk,
                        modifier = Modifier.padding(10.dp)
                      )
                    }
                  } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                      OutlinedButton(
                        onClick = {
                          cloudSyncViewModel.resolveConflictGroup(
                            group,
                            ConflictResolutionStrategy.KEEP_LOCAL_OVERWRITE_CLOUD
                          )
                        },
                        enabled = !syncState.isSyncing && !syncState.isCloudSyncPaused,
                        modifier = Modifier
                          .weight(1f)
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag("conflict_keep_local_${group.groupId}")
                      ) {
                        Text(
                          text = if (group.candidates.size > 1) "Keep Local Group" else "Keep Local",
                          style = MaterialTheme.typography.labelMedium,
                          color = FigmaNavy,
                          fontWeight = FontWeight.SemiBold
                        )
                      }
                      OutlinedButton(
                        onClick = {
                          cloudSyncViewModel.resolveConflictGroup(
                            group,
                            ConflictResolutionStrategy.APPLY_CLOUD_TO_LOCAL
                          )
                        },
                        enabled = !syncState.isSyncing && !syncState.isCloudSyncPaused,
                        modifier = Modifier
                          .weight(1f)
                          .defaultMinSize(minHeight = 48.dp)
                          .testTag("conflict_use_cloud_${group.groupId}")
                      ) {
                        Text(
                          text = if (group.candidates.size > 1) "Use Cloud Group" else "Use Cloud",
                          style = MaterialTheme.typography.labelMedium,
                          color = FigmaTeal,
                          fontWeight = FontWeight.SemiBold
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }

        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          if (!syncState.isCloudSyncPaused) {
            HorizontalDivider(color = FigmaLine)
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Daily Automatic Cloud Sync",
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = FigmaInk
                )
                Text(
                  text = "Runs once every 24 hours in the background via WorkManager.",
                  style = MaterialTheme.typography.labelSmall,
                  color = FigmaMuted
                )
              }
              Switch(
                checked = syncState.autoSyncDailyEnabled,
                onCheckedChange = { cloudSyncViewModel.setDailyAutoSyncEnabled(it) },
                enabled = !syncState.isSyncing && syncState.isLiveSyncActivatedForUid,
                modifier = Modifier.testTag("cloud_auto_sync_daily_switch")
              )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Text(
                text = "Network Preference",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = FigmaInk
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SyncNetworkPreference.entries.forEach { pref ->
                  val selected = syncState.syncNetworkPreference == pref
                  FilterChip(
                    selected = selected,
                    onClick = { cloudSyncViewModel.setSyncNetworkPreference(pref) },
                    label = {
                      Text(
                        text = if (pref == SyncNetworkPreference.WIFI_ONLY) "Wi-Fi only" else "Wi-Fi or mobile",
                        style = MaterialTheme.typography.labelMedium
                      )
                    },
                    modifier = Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("cloud_network_pref_${pref.name.lowercase()}")
                  )
                }
              }
            }
          }

          Button(
            onClick = { cloudSyncViewModel.syncNow(forceRetryFailed = true) },
            enabled = !syncState.isSyncing && !syncState.isCloudSyncPaused,
            colors = ButtonDefaults.buttonColors(containerColor = FigmaTeal, contentColor = FigmaWhite),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("cloud_sync_now_btn")
          ) {
            if (syncState.isSyncing) {
              CircularProgressIndicator(color = FigmaWhite, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("Syncing...")
            } else if (syncState.isCloudSyncPaused) {
              Icon(Icons.Default.Sync, contentDescription = null)
              Spacer(modifier = Modifier.width(8.dp))
              Text("Sync Paused", fontWeight = FontWeight.SemiBold)
            } else {
              Icon(Icons.Default.Sync, contentDescription = null)
              Spacer(modifier = Modifier.width(8.dp))
              Text("Sync Now", fontWeight = FontWeight.SemiBold)
            }
          }

          if (syncState.isLiveSyncActivatedForUid) {
            OutlinedButton(
              onClick = { cloudSyncViewModel.pauseCloudSync() },
              enabled = !syncState.isSyncing,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("cloud_pause_sync_btn")
            ) {
              Text("Pause Cloud Sync", color = FigmaNavy, fontWeight = FontWeight.SemiBold)
            }
          }

          OutlinedButton(
            onClick = onSignOut,
            enabled = !syncState.isSyncing,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .testTag("cloud_sign_out_btn")
          ) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, tint = FigmaRed)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Sign Out", color = FigmaRed, fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }

    if (syncState.preFlight.isAvailable) {
      CloudSyncPreActivationCard(
        preFlight = syncState.preFlight,
        cloudSyncViewModel = cloudSyncViewModel
      )
    }
  }
}
