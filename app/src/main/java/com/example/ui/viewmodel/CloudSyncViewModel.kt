package com.example.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.IceTrackDatabase
import com.example.data.remote.FirestoreErrorHandler
import com.example.data.sync.CloudSyncActivationPreFlight
import com.example.data.sync.CloudSyncPausedException
import com.example.data.sync.CloudSyncRepository
import com.example.data.sync.CloudSyncSafetyGate
import com.example.data.sync.CloudSyncSafetyPolicy
import com.example.data.sync.LiveRulesCompatibilityStatus
import com.example.data.sync.RecoveryPreviewSummary
import com.example.data.sync.SyncBlockReason
import com.example.data.sync.SyncComparisonReport
import com.example.data.sync.SyncNetworkPreference
import com.example.data.sync.SyncSummary
import com.example.data.sync.SyncWorkspaceMetaEntity
import com.example.domain.engine.CloudSyncConflictEngine
import com.example.domain.engine.ConflictCandidate
import com.example.domain.engine.ConflictGroup
import com.example.domain.engine.ConflictResolutionStrategy
import com.example.session.SessionMutationGate
import com.google.firebase.auth.FirebaseAuth
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PreFlightBusyStep {
  NONE,
  CREATING_BACKUP,
  COMPARING_DATA,
  RECORDING_APPROVAL,
  ACTIVATING_LIVE_SYNC
}

data class PreFlightUiState(
  val isAvailable: Boolean = false,
  val busyStep: PreFlightBusyStep = PreFlightBusyStep.NONE,
  val backupVerified: Boolean = false,
  val backupStale: Boolean = false,
  val backupSha256: String? = null,
  val backupVerifiedAtMs: Long? = null,
  val backupFilePath: String? = null,
  val hasExportableBackupJson: Boolean = false,
  val externalBackupExported: Boolean = false,
  val externalBackupExportedAtMs: Long? = null,
  val comparisonDone: Boolean = false,
  val comparisonStale: Boolean = false,
  val comparisonSummaryJson: String? = null,
  val latestComparison: SyncComparisonReport? = null,
  val liveRulesStatus: LiveRulesCompatibilityStatus? = null,
  val recoveryPreview: RecoveryPreviewSummary? = null,
  val ownerApproved: Boolean = false,
  val ownerApprovedAtMs: Long? = null,
  val liveSyncActivated: Boolean = false,
  val readyToActivateLiveSync: Boolean = false,
  val productionPauseActive: Boolean = CloudSyncSafetyGate.isPhase1SyncPaused,
  val remainingBlockers: List<String> = emptyList(),
  val stalenessNotice: String? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null
)

data class CloudSyncUiState(
  val uid: String = "",
  val userEmail: String = "",
  val userDisplayName: String = "",
  val isSyncing: Boolean = false,
  val isOfflineQueueReady: Boolean = true,
  val isCloudSyncPaused: Boolean = CloudSyncSafetyGate.isPhase1SyncPaused,
  val isLiveSyncActivatedForUid: Boolean = false,
  val autoSyncDailyEnabled: Boolean = false,
  val syncNetworkPreference: SyncNetworkPreference = SyncNetworkPreference.WIFI_ONLY,
  val reconciliationRequired: Boolean = false,
  val pauseBannerMessage: String? = if (CloudSyncSafetyGate.isPhase1SyncPaused) {
    SyncBlockReason.PHASE1_PAUSED.userMessage
  } else null,
  val syncedCount: Int = 0,
  val pendingCount: Int = 0,
  val conflictCount: Int = 0,
  val failedCount: Int = 0,
  val lastSyncedAtEpochMs: Long? = null,
  val lastSummaryMessage: String? = null,
  val errorMessage: String? = null,
  val conflicts: List<ConflictCandidate> = emptyList(),
  val conflictGroups: List<ConflictGroup> = emptyList(),
  val remoteLastSyncEpochMs: Long? = null,
  val preFlightBackupVerified: Boolean = false,
  val preFlightComparisonDone: Boolean = false,
  val preFlightOwnerApproved: Boolean = false,
  val preFlight: PreFlightUiState = PreFlightUiState()
)

private data class PreFlightRuntimeState(
  val busyStep: PreFlightBusyStep = PreFlightBusyStep.NONE,
  val latestBackupJson: String? = null,
  val latestComparison: SyncComparisonReport? = null,
  val currentLocalDbRevision: String? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null
)

@OptIn(FlowPreview::class)
class CloudSyncViewModel(
  private val uid: String,
  private val userEmail: String,
  private val userDisplayName: String,
  private val syncRepository: CloudSyncRepository,
  private val syncGate: CloudSyncSafetyPolicy = CloudSyncSafetyGate,
  private val isReconciliationRequired: () -> Boolean = { false },
  private val mutationGate: SessionMutationGate? = null,
  private val localDb: IceTrackDatabase? = null,
  private val preFlight: CloudSyncActivationPreFlight? = null,
  private val appContext: Context? = null
) : ViewModel() {

  private val _busyAndStatus = MutableStateFlow(
    Triple<Boolean, String?, String?>(false, null, null)
  )

  private val _preFlightRuntime = MutableStateFlow(PreFlightRuntimeState())

  private val remoteWorkspaceStream: Flow<Long?> =
    syncRepository.observeRemoteWorkspaceVersion(uid)
      .catch { error ->
        val firestoreEx = FirestoreErrorHandler.unwrapFirestoreException(error)
        if (firestoreEx != null) {
          FirestoreErrorHandler.handleFirestoreError(
            firestoreEx,
            com.example.data.remote.OperationType.GET,
            "users/$uid"
          )
          _busyAndStatus.value = Triple(
            _busyAndStatus.value.first,
            _busyAndStatus.value.second,
            FirestoreErrorHandler.userFriendlyMessage(firestoreEx)
          )
          emit(null)
        } else if (error is CancellationException) {
          throw error
        } else {
          emit(null)
        }
      }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<CloudSyncUiState> = combine(
    syncRepository.observeWorkspaceMeta(uid),
    syncRepository.observeConflicts(uid),
    remoteWorkspaceStream,
    _busyAndStatus,
    _preFlightRuntime
  ) { meta: SyncWorkspaceMetaEntity?, conflicts, remoteSyncMs, busyTuple, pfRuntime ->
    val (isBusy, summaryMsg, uiErr) = busyTuple
    val reconcile = isReconciliationRequired()
    val uidActivated = meta?.isLiveSyncActivatedFor(uid) == true
    val policyDecision = syncGate.checkSyncAllowedForUid(
      uid = uid,
      uidLiveSyncActivated = uidActivated,
      recoveryPending = reconcile
    )
    val phase1BlockedForUid = policyDecision is com.example.data.sync.SyncGateDecision.Blocked &&
      policyDecision.reason == SyncBlockReason.PHASE1_PAUSED
    val paused = phase1BlockedForUid || reconcile
    val pauseBanner = when {
      reconcile -> SyncBlockReason.RECOVERY_REQUIRED.userMessage
      phase1BlockedForUid -> SyncBlockReason.PHASE1_PAUSED.userMessage
      else -> null
    }
    val grouped = CloudSyncConflictEngine.groupConflicts(conflicts)

    val backupRecorded = !meta?.preFlightBackupSha256.isNullOrBlank() &&
      (meta?.preFlightBackupVerifiedAtMs ?: 0L) > 0L
    val comparisonRecorded = !meta?.preFlightComparisonSummaryJson.isNullOrBlank() ||
      pfRuntime.latestComparison != null

    val currentRev = pfRuntime.currentLocalDbRevision
    val backupStale = backupRecorded && (
      (!currentRev.isNullOrBlank() &&
        !meta?.preFlightLocalDbRevision.isNullOrBlank() &&
        meta?.preFlightLocalDbRevision != currentRev) ||
      (!meta?.preFlightLocalDbRevision.isNullOrBlank() &&
        !meta?.preFlightComparisonLocalDbRevision.isNullOrBlank() &&
        meta?.preFlightLocalDbRevision != meta?.preFlightComparisonLocalDbRevision)
    )
    val latestCloudFp = pfRuntime.latestComparison?.cloudStateFingerprint?.takeIf { it.isNotBlank() }
    val comparisonStale = comparisonRecorded && (
      (!currentRev.isNullOrBlank() &&
        !meta?.preFlightComparisonLocalDbRevision.isNullOrBlank() &&
        meta?.preFlightComparisonLocalDbRevision != currentRev) ||
      (!latestCloudFp.isNullOrBlank() &&
        !meta?.preFlightComparisonCloudFingerprint.isNullOrBlank() &&
        meta?.preFlightComparisonCloudFingerprint != latestCloudFp)
    )

    val backupVerified = backupRecorded && !backupStale
    val comparisonDone = comparisonRecorded && !comparisonStale
    val approvalRevMatches = currentRev.isNullOrBlank() ||
      meta?.preFlightApprovedLocalDbRevision.isNullOrBlank() ||
      meta?.preFlightApprovedLocalDbRevision == currentRev
    val approvalCloudMatches = latestCloudFp.isNullOrBlank() ||
      meta?.preFlightApprovedCloudFingerprint.isNullOrBlank() ||
      meta?.preFlightApprovedCloudFingerprint == latestCloudFp
    val ownerApproved = (meta?.ownerActivationApprovedAtMs ?: 0L) > 0L &&
      backupVerified && comparisonDone && approvalRevMatches && approvalCloudMatches
    val liveRulesStatus = pfRuntime.latestComparison?.liveRulesStatus
      ?: meta?.preFlightLiveRulesStatus?.let { raw ->
        runCatching { LiveRulesCompatibilityStatus.valueOf(raw) }.getOrNull()
      }

    val stalenessNotice = when {
      backupStale && comparisonStale ->
        "Local business data changed after your backup and comparison. Re-create your encrypted backup and re-run comparison before confirming."
      backupStale ->
        "Local business data changed since your encrypted safety backup. Re-create a fresh backup before confirming."
      comparisonStale ->
        "Local or cloud data changed since your last comparison. Re-run the read-only comparison before confirming."
      else -> null
    }

    val recoveryPreview = if (backupVerified && pfRuntime.latestComparison != null && preFlight != null) {
      preFlight.buildRecoveryPreview(
        uid = uid,
        backupSha256 = meta?.preFlightBackupSha256.orEmpty(),
        schemaVersion = 6,
        comparison = pfRuntime.latestComparison
      )
    } else {
      null
    }

    val backupFileExists = !meta?.preFlightBackupFilePath.isNullOrBlank() &&
      runCatching { File(meta!!.preFlightBackupFilePath!!).exists() }.getOrDefault(false)
    val externalExportedAt = meta?.preFlightBackupExportedAtMs?.takeIf { it > 0L && !backupStale }
    val readyToActivate = backupVerified &&
      externalExportedAt != null &&
      comparisonDone &&
      liveRulesStatus == LiveRulesCompatibilityStatus.V6_COMPATIBLE &&
      ownerApproved &&
      !reconcile

    val blockers = buildList {
      if (!backupRecorded) add("Step 1: Create & verify AES-256-GCM encrypted safety backup.")
      else if (backupStale) add("Step 1: Re-create encrypted backup (local data changed since last backup).")
      if (backupRecorded && externalExportedAt == null) {
        add("Step 1: Save encrypted backup copy to device (SAF SHA-256 verification required).")
      }
      if (!comparisonRecorded) add("Step 2: Run non-destructive local vs cloud comparison.")
      else if (comparisonStale) add("Step 2: Re-run local vs cloud comparison (data changed since last comparison).")
      if (liveRulesStatus == LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED) {
        add("Live Firestore V6 security rules must be deployed with separate owner authorization.")
      } else if (liveRulesStatus != LiveRulesCompatibilityStatus.V6_COMPATIBLE) {
        add("Step 2: Verify live Firestore V6 rules compatibility.")
      }
      if (!ownerApproved) add("Step 4: Record explicit owner activation confirmation.")
      if (phase1BlockedForUid && !readyToActivate) {
        add("Complete all checks above to unlock Live Cloud Sync activation.")
      }
      if (reconcile) {
        add("Resolve pending startup recovery reconciliation before syncing.")
      }
    }

    val preFlightUi = PreFlightUiState(
      isAvailable = preFlight != null && localDb != null,
      busyStep = pfRuntime.busyStep,
      backupVerified = backupVerified,
      backupStale = backupStale,
      backupSha256 = meta?.preFlightBackupSha256,
      backupVerifiedAtMs = meta?.preFlightBackupVerifiedAtMs,
      backupFilePath = meta?.preFlightBackupFilePath,
      hasExportableBackupJson = pfRuntime.latestBackupJson != null || backupFileExists,
      externalBackupExported = externalExportedAt != null,
      externalBackupExportedAtMs = externalExportedAt,
      comparisonDone = comparisonDone,
      comparisonStale = comparisonStale,
      comparisonSummaryJson = meta?.preFlightComparisonSummaryJson,
      latestComparison = pfRuntime.latestComparison,
      liveRulesStatus = liveRulesStatus,
      recoveryPreview = recoveryPreview,
      ownerApproved = ownerApproved,
      ownerApprovedAtMs = if (ownerApproved) meta?.ownerActivationApprovedAtMs else null,
      liveSyncActivated = uidActivated,
      readyToActivateLiveSync = readyToActivate,
      productionPauseActive = phase1BlockedForUid,
      remainingBlockers = blockers,
      stalenessNotice = stalenessNotice,
      statusMessage = pfRuntime.statusMessage,
      errorMessage = pfRuntime.errorMessage
    )

    CloudSyncUiState(
      uid = uid,
      userEmail = userEmail,
      userDisplayName = userDisplayName,
      isSyncing = isBusy,
      isCloudSyncPaused = paused,
      isLiveSyncActivatedForUid = uidActivated,
      autoSyncDailyEnabled = meta?.autoSyncDailyEnabled ?: false,
      syncNetworkPreference = meta?.resolvedNetworkPreference() ?: SyncNetworkPreference.WIFI_ONLY,
      reconciliationRequired = reconcile,
      pauseBannerMessage = pauseBanner,
      syncedCount = meta?.syncedCount ?: 0,
      pendingCount = meta?.pendingCount ?: 0,
      conflictCount = conflicts.size,
      failedCount = meta?.failedCount ?: 0,
      lastSyncedAtEpochMs = meta?.lastSuccessfulSyncAtMs,
      lastSummaryMessage = summaryMsg,
      errorMessage = uiErr ?: meta?.lastErrorMessage,
      conflicts = conflicts,
      conflictGroups = grouped,
      remoteLastSyncEpochMs = remoteSyncMs,
      preFlightBackupVerified = backupVerified,
      preFlightComparisonDone = comparisonDone,
      preFlightOwnerApproved = ownerApproved,
      preFlight = preFlightUi
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000L),
    initialValue = CloudSyncUiState(
      uid = uid,
      userEmail = userEmail,
      userDisplayName = userDisplayName,
      isCloudSyncPaused = syncGate.isPhase1SyncPaused || isReconciliationRequired(),
      reconciliationRequired = isReconciliationRequired(),
      pauseBannerMessage = when {
        isReconciliationRequired() -> SyncBlockReason.RECOVERY_REQUIRED.userMessage
        syncGate.isPhase1SyncPaused -> SyncBlockReason.PHASE1_PAUSED.userMessage
        else -> null
      },
      preFlight = PreFlightUiState(
        isAvailable = preFlight != null && localDb != null,
        productionPauseActive = syncGate.isPhase1SyncPaused
      )
    )
  )

  init {
    refreshLocalQueueSummaryIfSignedIn()
    refreshCurrentLocalDbRevisionAndCheckStaleness()
    if (mutationGate != null) {
      viewModelScope.launch {
        mutationGate.localDataMutations
          .conflate()
          .debounce(1_200L)
          .collect {
            refreshLocalQueueSummaryIfSignedIn()
            refreshCurrentLocalDbRevisionAndCheckStaleness()
          }
      }
    }
  }

  private fun refreshCurrentLocalDbRevisionAndCheckStaleness() {
    if (localDb == null && preFlight == null) return
    viewModelScope.launch {
      val rev = runCatching { syncRepository.computeCurrentLocalDbRevision() }.getOrNull() ?: return@launch
      val invalidated = runCatching {
        preFlight?.invalidateStaleApprovalIfChanged(uid, rev) ?: false
      }.getOrDefault(false)
      _preFlightRuntime.update {
        it.copy(
          currentLocalDbRevision = rev,
          statusMessage = if (invalidated) {
            "Local business data changed — previous owner pre-activation confirmation was automatically cleared."
          } else {
            it.statusMessage
          }
        )
      }
    }
  }

  /**
   * Phase 1 Option 1: App launch refreshes ONLY the local pending sync queue summary
   * in Room without invoking Firestore or auto-starting cloud sync.
   */
  fun refreshLocalQueueSummaryIfSignedIn() {
    if (FirebaseAuth.getInstance().currentUser?.uid != uid) return
    viewModelScope.launch {
      runCatching { syncRepository.refreshLocalPendingQueueSummary() }
    }
  }

  /**
   * Pre-Activation Step 1: Creates and round-trip verifies an AES-256-GCM encrypted safety backup
   * of all 28 Room V6 business tables, saving it to app-private storage and recording its SHA-256.
   */
  fun createVerifiedEncryptedBackup(
    passphrase: String,
    confirmPassphrase: String
  ) {
    val pf = preFlight ?: return
    val db = localDb ?: return
    if (_preFlightRuntime.value.busyStep != PreFlightBusyStep.NONE) return

    val trimmed = passphrase.trim()
    if (trimmed.length < 8) {
      _preFlightRuntime.update {
        it.copy(errorMessage = "Backup passphrase must be at least 8 characters.", statusMessage = null)
      }
      return
    }
    if (trimmed != confirmPassphrase.trim()) {
      _preFlightRuntime.update {
        it.copy(errorMessage = "Passphrases do not match. Re-enter both fields identically.", statusMessage = null)
      }
      return
    }

    viewModelScope.launch {
      _preFlightRuntime.update {
        it.copy(busyStep = PreFlightBusyStep.CREATING_BACKUP, errorMessage = null, statusMessage = null)
      }
      val result = pf.createAndRecordVerifiedBackup(
        localDb = db,
        uid = uid,
        passphrase = trimmed,
        appContext = appContext,
        mutationGate = mutationGate
      )
      result.fold(
        onSuccess = { verified ->
          val rev = runCatching { syncRepository.computeCurrentLocalDbRevision() }.getOrNull()
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              latestBackupJson = verified.encryptedEnvelopeJson,
              currentLocalDbRevision = rev ?: it.currentLocalDbRevision,
              statusMessage = "Encrypted backup created & round-trip verified (SHA-256: ${verified.envelopeSha256.take(12)}…, Schema V${verified.schemaVersion}).",
              errorMessage = null
            )
          }
        },
        onFailure = { err ->
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              statusMessage = null,
              errorMessage = err.message ?: "Failed to create verified encrypted backup."
            )
          }
        }
      )
    }
  }

  /**
   * Returns the latest verified encrypted safety backup JSON payload for optional zero-permission
   * SAF export copy ("Save Copy to Device").
   */
  suspend fun loadVerifiedBackupJsonForExport(): String? = withContext(Dispatchers.IO) {
    _preFlightRuntime.value.latestBackupJson?.let { return@withContext it }
    val path = uiState.value.preFlight.backupFilePath ?: return@withContext null
    runCatching {
      val f = File(path)
      if (f.exists()) f.readText(Charsets.UTF_8) else null
    }.getOrNull()
  }

  /**
   * Verifies the SHA-256 of bytes read back from the user's chosen external SAF destination and
   * persists `preFlightBackupExportedAtMs` in `sync_workspace_meta`.
   */
  fun verifyAndRecordExternalBackupExport(readBackBytes: ByteArray) {
    val pf = preFlight
    if (pf == null) {
      reportBackupExportOutcome(
        success = true,
        message = "Encrypted safety backup copy saved to your chosen device location."
      )
      return
    }
    viewModelScope.launch {
      val verifyResult = pf.recordVerifiedExternalBackupExport(uid = uid, exportedBytes = readBackBytes)
      verifyResult.fold(
        onSuccess = {
          reportBackupExportOutcome(
            success = true,
            message = "Encrypted safety backup copy saved and SHA-256 verified on your device."
          )
        },
        onFailure = { err ->
          reportBackupExportOutcome(
            success = false,
            message = err.message ?: "External backup verification failed."
          )
        }
      )
    }
  }

  fun reportBackupExportOutcome(success: Boolean, message: String) {
    _preFlightRuntime.update {
      if (success) {
        it.copy(statusMessage = message, errorMessage = null)
      } else {
        it.copy(errorMessage = message)
      }
    }
  }

  /**
   * Pre-Activation Step 2 & 3: Runs a strictly READ-ONLY non-destructive local vs cloud comparison
   * plus live Firestore V6 rules compatibility probe, and updates the Recovery Preview.
   */
  fun runLocalVsCloudComparison() {
    val pf = preFlight ?: return
    if (_preFlightRuntime.value.busyStep != PreFlightBusyStep.NONE) return

    viewModelScope.launch {
      _preFlightRuntime.update {
        it.copy(busyStep = PreFlightBusyStep.COMPARING_DATA, errorMessage = null, statusMessage = null)
      }
      val result = pf.runAndRecordComparison(syncRepository = syncRepository, uid = uid)
      result.fold(
        onSuccess = { report ->
          val rev = runCatching { syncRepository.computeCurrentLocalDbRevision() }.getOrNull()
          val rulesNote = when (report.liveRulesStatus) {
            LiveRulesCompatibilityStatus.V6_COMPATIBLE -> "Live Firestore rules V6 compatible."
            LiveRulesCompatibilityStatus.V6_RULES_DEPLOYMENT_REQUIRED ->
              "V6 Firestore rules deployment required (${report.blockedV6Collections.size} new V6 collections blocked)."
            else -> report.liveRulesStatus.displayLabel
          }
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              latestComparison = report,
              currentLocalDbRevision = rev ?: it.currentLocalDbRevision,
              statusMessage = "Read-only comparison complete: ${report.totalLocalRecords} local, ${report.totalCloudRecords} cloud, ${report.potentialIdCollisions} ID collisions to remap, ${report.potentialConflicts} conflicts. $rulesNote",
              errorMessage = null
            )
          }
        },
        onFailure = { err ->
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              statusMessage = null,
              errorMessage = FirestoreErrorHandler.userFriendlyMessage(err)
            )
          }
        }
      )
    }
  }

  /**
   * Pre-Activation Step 4: Records explicit owner confirmation ONLY after verified encrypted
   * backup and non-destructive comparison match the current local DB revision & cloud state.
   * Does NOT bypass CloudSyncSafetyGate.
   */
  fun recordOwnerPreFlightApproval(ownerExplicitlyConfirmed: Boolean) {
    val pf = preFlight ?: return
    if (_preFlightRuntime.value.busyStep != PreFlightBusyStep.NONE) return

    viewModelScope.launch {
      _preFlightRuntime.update {
        it.copy(busyStep = PreFlightBusyStep.RECORDING_APPROVAL, errorMessage = null, statusMessage = null)
      }
      val currentRev = runCatching { syncRepository.computeCurrentLocalDbRevision() }.getOrNull()
      val latestCloudFp = _preFlightRuntime.value.latestComparison?.cloudStateFingerprint?.takeIf { it.isNotBlank() }
      val result = pf.recordOwnerApproval(
        uid = uid,
        ownerExplicitlyConfirmed = ownerExplicitlyConfirmed,
        currentLocalDbRevision = currentRev,
        latestCloudFingerprint = latestCloudFp
      )
      result.fold(
        onSuccess = { readiness ->
          val status = if (readiness.productionPauseStillActive) {
            "Owner pre-activation approval recorded. Production Cloud Sync remains safely paused pending separate activation authorization."
          } else {
            "Owner pre-activation approval recorded."
          }
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              currentLocalDbRevision = currentRev ?: it.currentLocalDbRevision,
              statusMessage = status,
              errorMessage = null
            )
          }
        },
        onFailure = { err ->
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              currentLocalDbRevision = currentRev ?: it.currentLocalDbRevision,
              statusMessage = null,
              errorMessage = err.message ?: "Unable to record owner approval."
            )
          }
        }
      )
    }
  }

  fun revokeOwnerPreFlightApproval() {
    val pf = preFlight ?: return
    if (_preFlightRuntime.value.busyStep != PreFlightBusyStep.NONE) return

    viewModelScope.launch {
      pf.revokeOwnerApproval(uid)
      _preFlightRuntime.update {
        it.copy(
          statusMessage = "Owner pre-activation approval revoked.",
          errorMessage = null
        )
      }
    }
  }

  fun clearPreFlightMessages() {
    _preFlightRuntime.update { it.copy(statusMessage = null, errorMessage = null) }
  }

  /**
   * Activates live Cloud Sync strictly for this signed-in UID once all 4 pre-flight checks,
   * external SAF backup SHA-256 verification, and live V6 Firestore rules compatibility pass.
   */
  fun activateLiveCloudSync() {
    if (_preFlightRuntime.value.busyStep != PreFlightBusyStep.NONE) return
    viewModelScope.launch {
      _preFlightRuntime.update {
        it.copy(busyStep = PreFlightBusyStep.ACTIVATING_LIVE_SYNC, errorMessage = null, statusMessage = null)
      }
      val res = syncRepository.activateLiveCloudSync(uid)
      res.fold(
        onSuccess = {
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              statusMessage = "Live Cloud Sync activated for your account. Tap 'Sync Now' to start your first verified sync.",
              errorMessage = null
            )
          }
        },
        onFailure = { err ->
          _preFlightRuntime.update {
            it.copy(
              busyStep = PreFlightBusyStep.NONE,
              statusMessage = null,
              errorMessage = err.message ?: "Unable to activate Live Cloud Sync."
            )
          }
        }
      )
    }
  }

  fun pauseCloudSync() {
    viewModelScope.launch {
      val res = syncRepository.pauseCloudSyncForUid(uid)
      res.fold(
        onSuccess = {
          _busyAndStatus.value = Triple(false, "Cloud Sync paused. Local records and pending queue remain safe on this device.", null)
        },
        onFailure = { err ->
          _busyAndStatus.value = Triple(false, null, err.message ?: "Unable to pause Cloud Sync.")
        }
      )
    }
  }

  fun setDailyAutoSyncEnabled(enabled: Boolean) {
    val currentPref = uiState.value.syncNetworkPreference
    viewModelScope.launch {
      val res = syncRepository.updateAutoSyncSettings(uid, enabled, currentPref)
      res.fold(
        onSuccess = { updated ->
          val msg = if (updated.autoSyncDailyEnabled) {
            "Daily automatic Cloud Sync enabled (${updated.resolvedNetworkPreference().displayLabel})."
          } else {
            "Daily automatic Cloud Sync turned off."
          }
          _busyAndStatus.value = Triple(false, msg, null)
        },
        onFailure = { err ->
          _busyAndStatus.value = Triple(false, null, err.message ?: "Failed to update daily auto-sync setting.")
        }
      )
    }
  }

  fun setSyncNetworkPreference(preference: SyncNetworkPreference) {
    val currentDaily = uiState.value.autoSyncDailyEnabled
    viewModelScope.launch {
      val res = syncRepository.updateAutoSyncSettings(uid, currentDaily, preference)
      res.fold(
        onSuccess = {
          _busyAndStatus.value = Triple(false, "Sync network preference set to ${preference.displayLabel}.", null)
        },
        onFailure = { err ->
          _busyAndStatus.value = Triple(false, null, err.message ?: "Failed to update network preference.")
        }
      )
    }
  }

  fun syncNow(forceRetryFailed: Boolean = true) {
    if (_busyAndStatus.value.first) return
    viewModelScope.launch {
      _busyAndStatus.value = Triple(true, null, null)
      val result: Result<SyncSummary> = syncRepository.syncNow(forceRetryFailed = forceRetryFailed)
      result.fold(
        onSuccess = { summary ->
          val msg = "Cloud sync complete: ${summary.uploadedCount} uploaded, ${summary.pulledCount} pulled" +
            (if (summary.deletedCount > 0) ", ${summary.deletedCount} deletions synced" else "") +
            (if (summary.remappedCollisionCount > 0) ", ${summary.remappedCollisionCount} IDs remapped safely" else "") +
            (if (summary.conflictCount > 0) ", ${summary.conflictCount} conflicts need review" else "") +
            (if (summary.skippedRetryBackoffCount > 0) " (${summary.skippedRetryBackoffCount} queued for backoff)" else "")
          _busyAndStatus.value = Triple(false, msg, null)
        },
        onFailure = { error ->
          val msg = if (error is CloudSyncPausedException) {
            error.message ?: SyncBlockReason.PHASE1_PAUSED.userMessage
          } else {
            FirestoreErrorHandler.userFriendlyMessage(error)
          }
          _busyAndStatus.value = Triple(false, null, msg)
        }
      )
    }
  }

  fun resolveConflict(
    candidate: ConflictCandidate,
    strategy: ConflictResolutionStrategy
  ) {
    if (_busyAndStatus.value.first) return
    viewModelScope.launch {
      _busyAndStatus.value = Triple(true, null, null)
      val result = syncRepository.resolveConflict(candidate, strategy)
      result.fold(
        onSuccess = {
          val label = if (strategy == ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS) {
            "Stock reconciled from movements for ${candidate.displayLabel}."
          } else {
            "Conflict resolved for ${candidate.displayLabel}."
          }
          _busyAndStatus.value = Triple(false, label, null)
        },
        onFailure = { error ->
          val msg = if (error is CloudSyncPausedException) {
            error.message ?: SyncBlockReason.PHASE1_PAUSED.userMessage
          } else {
            FirestoreErrorHandler.userFriendlyMessage(error)
          }
          _busyAndStatus.value = Triple(false, null, msg)
        }
      )
    }
  }

  fun reconcileStockConflict(candidate: ConflictCandidate) {
    resolveConflict(candidate, ConflictResolutionStrategy.RECONCILE_STOCK_FROM_MOVEMENTS)
  }

  fun resolveConflictGroup(
    group: ConflictGroup,
    strategy: ConflictResolutionStrategy
  ) {
    if (_busyAndStatus.value.first) return
    viewModelScope.launch {
      _busyAndStatus.value = Triple(true, null, null)
      val result = if (group.candidates.size == 1 && group.candidates.first().txGroupId.isBlank()) {
        syncRepository.resolveConflict(group.candidates.first(), strategy)
      } else {
        syncRepository.resolveConflictGroup(group.groupId, strategy)
      }
      result.fold(
        onSuccess = {
          _busyAndStatus.value = Triple(false, "Conflict group reconciled: ${group.title}.", null)
        },
        onFailure = { error ->
          val msg = if (error is CloudSyncPausedException) {
            error.message ?: SyncBlockReason.PHASE1_PAUSED.userMessage
          } else {
            FirestoreErrorHandler.userFriendlyMessage(error)
          }
          _busyAndStatus.value = Triple(false, null, msg)
        }
      )
    }
  }

  fun clearMessages() {
    _busyAndStatus.value = Triple(_busyAndStatus.value.first, null, null)
  }

  suspend fun cleanupOnSignOut(): Result<Unit> {
    syncRepository.abortInFlightSyncForSignOut()
    return syncRepository.detachAllListenersStrict()
  }

  class Factory(
    private val uid: String,
    private val userEmail: String,
    private val userDisplayName: String,
    private val syncRepository: CloudSyncRepository,
    private val syncGate: CloudSyncSafetyPolicy = CloudSyncSafetyGate,
    private val isReconciliationRequired: () -> Boolean = { false },
    private val mutationGate: SessionMutationGate? = null,
    private val localDb: IceTrackDatabase? = null,
    private val preFlight: CloudSyncActivationPreFlight? = null,
    private val appContext: Context? = null
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return CloudSyncViewModel(
        uid = uid,
        userEmail = userEmail,
        userDisplayName = userDisplayName,
        syncRepository = syncRepository,
        syncGate = syncGate,
        isReconciliationRequired = isReconciliationRequired,
        mutationGate = mutationGate,
        localDb = localDb,
        preFlight = preFlight,
        appContext = appContext
      ) as T
    }
  }
}
