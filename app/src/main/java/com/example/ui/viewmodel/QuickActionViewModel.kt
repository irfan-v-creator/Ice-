package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.ui.navigation.QuickActionPrerequisiteAlert
import com.example.ui.navigation.QuickActionRequest
import com.example.ui.navigation.QuickActionType
import com.example.ui.navigation.Screen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class QuickActionUiState(
  val activeRequest: QuickActionRequest? = null,
  val prerequisiteAlert: QuickActionPrerequisiteAlert? = null,
  val lastCompletedMessage: String? = null,
  val isSessionInvalidated: Boolean = false
)

/**
 * Session-scoped, lifecycle-safe coordinator for Direct Quick Actions (Phase 5A).
 *
 * Guarantees:
 * - Strictly bound to one Firebase UID ([ownerUid]) and [sessionToken].
 * - Never lives as an uncontrolled process-wide singleton.
 * - Consumes each [QuickActionRequest.requestId] at most once.
 * - Rejects rapid duplicate taps and prevents overlapping forms.
 * - Rejects cross-UID or stale-session requests.
 * - Separates navigation [QuickActionRequest.requestId] from
 *   [QuickActionRequest.financialIdempotencyKey].
 * - Clears all active state cleanly in [onCleared] when the user signs out or switches accounts.
 */
class QuickActionViewModel(
  val ownerUid: String,
  val sessionToken: Long,
  private val clock: () -> Long = System::currentTimeMillis
) : ViewModel() {

  companion object {
    const val RAPID_TAP_GUARD_MS: Long = 400L
    private const val MAX_TRACKED_REQUEST_IDS = 250
  }

  private val _uiState = MutableStateFlow(QuickActionUiState())
  val uiState: StateFlow<QuickActionUiState> = _uiState.asStateFlow()

  private val consumedRequestIds = LinkedHashSet<String>()
  private val completedRequestIds = LinkedHashSet<String>()
  private var lastLaunchMillis: Long = Long.MIN_VALUE
  private var lastLaunchAction: QuickActionType? = null
  private var invalidated: Boolean = false

  /**
   * Seeds previously completed/cancelled request IDs (e.g. from saved instance state across
   * process recreation) so already finished requests can never be replayed.
   */
  fun seedCompletedRequestIds(ids: Collection<String>) {
    if (invalidated) return
    ids.forEach { id ->
      if (id.isNotBlank()) {
        completedRequestIds.add(id)
        consumedRequestIds.add(id)
      }
    }
    trimTrackedIds()
  }

  fun isRequestCompletedOrConsumed(requestId: String): Boolean {
    return requestId in consumedRequestIds || requestId in completedRequestIds
  }

  fun snapshotCompletedRequestIds(): List<String> = completedRequestIds.toList()

  /**
   * Launches a consumable Direct Quick Action if:
   * 1. Session is active and [callerUid]/[callerSessionToken] match this session.
   * 2. [requestId] has not already been consumed or completed.
   * 3. No other Quick Action form is currently open.
   * 4. The tap is not a rapid duplicate bounce within [RAPID_TAP_GUARD_MS].
   * 5. All prerequisites pass (otherwise surfaces [QuickActionPrerequisiteAlert]).
   */
  fun requestAction(
    action: QuickActionType,
    origin: Screen = Screen.DASHBOARD,
    callerUid: String = ownerUid,
    callerSessionToken: Long = sessionToken,
    requestId: String = UUID.randomUUID().toString(),
    prerequisiteCheck: () -> QuickActionPrerequisiteAlert? = { null }
  ): QuickActionRequest? {
    if (!isCallerAuthorized(callerUid, callerSessionToken)) {
      return null
    }
    if (requestId.isBlank() || isRequestCompletedOrConsumed(requestId)) {
      return null
    }

    val current = _uiState.value
    if (current.activeRequest != null) {
      return null
    }

    val now = clock()
    if (lastLaunchAction == action && lastLaunchMillis != Long.MIN_VALUE && (now - lastLaunchMillis) < RAPID_TAP_GUARD_MS) {
      return null
    }

    val missingPrereq = prerequisiteCheck()
    if (missingPrereq != null) {
      lastLaunchAction = action
      lastLaunchMillis = now
      _uiState.update {
        it.copy(
          prerequisiteAlert = missingPrereq,
          lastCompletedMessage = null
        )
      }
      return null
    }

    val request = QuickActionRequest(
      requestId = requestId,
      action = action,
      origin = origin,
      ownerUid = ownerUid,
      sessionToken = sessionToken,
      financialIdempotencyKey = UUID.randomUUID().toString(),
      createdAtMillis = now
    )
    consumedRequestIds.add(request.requestId)
    trimTrackedIds()
    lastLaunchAction = action
    lastLaunchMillis = now

    _uiState.update {
      it.copy(
        activeRequest = request,
        prerequisiteAlert = null,
        lastCompletedMessage = null
      )
    }
    return request
  }

  /**
   * Routes directly from a [QuickActionPrerequisiteAlert] into the missing prerequisite's
   * actual creation form (e.g. Add Shop, Add Product, Add Supplier, or Record Purchase).
   */
  fun launchPrerequisiteAction(
    callerUid: String = ownerUid,
    callerSessionToken: Long = sessionToken,
    prerequisiteCheckForTarget: (QuickActionType) -> QuickActionPrerequisiteAlert? = { null }
  ): QuickActionRequest? {
    if (!isCallerAuthorized(callerUid, callerSessionToken)) {
      return null
    }
    val alert = _uiState.value.prerequisiteAlert ?: return null
    _uiState.update { it.copy(prerequisiteAlert = null) }
    // Allow immediate transition to the prerequisite action without debounce rejection.
    lastLaunchAction = null
    lastLaunchMillis = Long.MIN_VALUE
    return requestAction(
      action = alert.prerequisiteAction,
      origin = alert.origin,
      callerUid = callerUid,
      callerSessionToken = callerSessionToken,
      prerequisiteCheck = { prerequisiteCheckForTarget(alert.prerequisiteAction) }
    )
  }

  fun dismissPrerequisiteAlert() {
    _uiState.update { it.copy(prerequisiteAlert = null) }
  }

  /**
   * Marks the currently active request as completed (after a confirmed save) and closes
   * the direct form cleanly so the user returns to [QuickActionRequest.origin].
   */
  fun completeRequest(
    requestId: String,
    feedbackMessage: String? = null,
    callerUid: String = ownerUid,
    callerSessionToken: Long = sessionToken
  ): Boolean {
    if (!isCallerAuthorized(callerUid, callerSessionToken)) {
      return false
    }
    val active = _uiState.value.activeRequest ?: return false
    if (active.requestId != requestId) {
      return false
    }
    completedRequestIds.add(requestId)
    consumedRequestIds.add(requestId)
    trimTrackedIds()
    _uiState.update {
      it.copy(
        activeRequest = null,
        prerequisiteAlert = null,
        lastCompletedMessage = feedbackMessage
      )
    }
    return true
  }

  /**
   * Marks the currently active request as cancelled/discarded and closes the direct form
   * cleanly without creating any transaction.
   */
  fun cancelRequest(
    requestId: String,
    callerUid: String = ownerUid,
    callerSessionToken: Long = sessionToken
  ): Boolean {
    if (!isCallerAuthorized(callerUid, callerSessionToken)) {
      return false
    }
    val active = _uiState.value.activeRequest ?: return false
    if (active.requestId != requestId) {
      return false
    }
    completedRequestIds.add(requestId)
    consumedRequestIds.add(requestId)
    trimTrackedIds()
    _uiState.update {
      it.copy(
        activeRequest = null,
        prerequisiteAlert = null
      )
    }
    return true
  }

  fun consumeFeedbackMessage() {
    _uiState.update { it.copy(lastCompletedMessage = null) }
  }

  /**
   * Explicitly invalidates all pending/active requests during sign-out or account switch.
   */
  fun invalidateForSessionChange() {
    invalidated = true
    lastLaunchAction = null
    lastLaunchMillis = Long.MIN_VALUE
    consumedRequestIds.clear()
    completedRequestIds.clear()
    _uiState.value = QuickActionUiState(
      activeRequest = null,
      prerequisiteAlert = null,
      lastCompletedMessage = null,
      isSessionInvalidated = true
    )
  }

  override fun onCleared() {
    invalidateForSessionChange()
    super.onCleared()
  }

  private fun isCallerAuthorized(callerUid: String, callerSessionToken: Long): Boolean {
    return !invalidated &&
      callerUid.isNotBlank() &&
      callerUid == ownerUid &&
      callerSessionToken == sessionToken
  }

  private fun trimTrackedIds() {
    while (consumedRequestIds.size > MAX_TRACKED_REQUEST_IDS) {
      val first = consumedRequestIds.firstOrNull() ?: break
      consumedRequestIds.remove(first)
    }
    while (completedRequestIds.size > MAX_TRACKED_REQUEST_IDS) {
      val first = completedRequestIds.firstOrNull() ?: break
      completedRequestIds.remove(first)
    }
  }
}

class QuickActionViewModelFactory(
  private val ownerUid: String,
  private val sessionToken: Long
) : ViewModelProvider.Factory {
  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: Class<T>): T {
    if (modelClass.isAssignableFrom(QuickActionViewModel::class.java)) {
      return QuickActionViewModel(ownerUid = ownerUid, sessionToken = sessionToken) as T
    }
    throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
  }
}
