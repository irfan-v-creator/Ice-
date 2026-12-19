package com.example.session

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.AuditRepository
import com.example.data.repository.CreditDebitNoteRepository
import com.example.data.repository.CustomerRepository
import com.example.data.repository.ExpenseRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.PaymentReminderRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.RefundRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.sync.CloudSyncActivationPreFlight
import com.example.data.sync.CloudSyncRepository
import com.example.data.sync.CloudSyncSafetyGate
import com.example.data.sync.CloudSyncSafetyPolicy
import com.example.data.sync.IceTrackSyncDatabase
import com.google.firebase.auth.FirebaseAuth
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Isolated runtime container for one authenticated Firebase UID session.
 * Owns dedicated UID-scoped Room DBs, Repositories, ViewModelStoreOwner (covering all session ViewModels),
 * mutation gate, and CoroutineScope. Disposed cleanly on sign-out or account switch.
 */
class ActiveUserSession(
  val uid: String,
  val uidHash: String,
  val userEmail: String,
  val userDisplayName: String,
  val sessionToken: Long,
  val database: IceTrackDatabase,
  val syncDatabase: IceTrackSyncDatabase,
  val mutationGate: SessionMutationGate,
  val viewModelStore: ViewModelStore = ViewModelStore(),
  val sessionJob: Job = SupervisorJob(),
  appContext: Context,
  auth: FirebaseAuth,
  syncSafetyPolicy: CloudSyncSafetyPolicy = CloudSyncSafetyGate,
  val reconciliationRequired: Boolean = false
) {
  private val trackedViewModelJobs = CopyOnWriteArrayList<Job>()

  val sessionScope: CoroutineScope = CoroutineScope(sessionJob + Dispatchers.Main.immediate)

  val viewModelStoreOwner: ViewModelStoreOwner = object : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore
      get() = this@ActiveUserSession.viewModelStore
  }

  val appContext: Context = appContext.applicationContext

  val cloudSyncPreFlight = CloudSyncActivationPreFlight(
    syncDb = syncDatabase,
    syncPolicy = syncSafetyPolicy
  )

  val cloudSyncRepo = CloudSyncRepository(
    context = this.appContext,
    localDb = database,
    syncDb = syncDatabase,
    auth = auth,
    syncGate = syncSafetyPolicy,
    mutationGate = mutationGate,
    isReconciliationRequired = { reconciliationRequired },
    preFlight = cloudSyncPreFlight,
    enforceInitialPreFlight = true,
    networkChecker = { pref ->
      com.example.data.sync.SyncNetworkConstraintChecker(this.appContext).isNetworkAllowed(pref)
    }
  )

  val operationJournalRecorder: com.example.data.sync.FinancialOperationJournalRecorder =
    com.example.data.sync.RoomFinancialOperationJournalRecorder(
      syncDb = syncDatabase,
      ownerUid = uid,
      deviceIdProvider = { cloudSyncRepo.getOrCreateDeviceId(uid) }
    )

  val productRepo = ProductRepository(database, mutationGate)
  val supplierRepo = SupplierRepository(database, mutationGate)
  val customerRepo = CustomerRepository(database, mutationGate)
  val subledgerRepo = SubledgerRepository(database, mutationGate)
  val settingsRepo = SettingsRepository(database, mutationGate)
  val inventoryRepo = InventoryRepository(database, mutationGate)
  val purchaseRepo = PurchaseRepository(database, mutationGate, operationJournalRecorder)
  val salesRepo = SalesRepository(database, mutationGate, operationJournalRecorder)
  val expenseRepo = ExpenseRepository(database, mutationGate)
  val reminderRepo = PaymentReminderRepository(database, mutationGate)
  val returnRepo = ReturnRepository(database, mutationGate)
  val noteRepo = CreditDebitNoteRepository(database, mutationGate)
  val refundRepo = RefundRepository(database, mutationGate)
  val auditRepo = AuditRepository(database, mutationGate)
  val lifecycleRepo = InvoiceLifecycleRepository(database, mutationGate)

  /**
   * Registers a ViewModel's [viewModelScope] Job so session teardown deterministically waits for
   * all active Room Flow collectors and background coroutines to cancel before database closure.
   */
  fun <T : ViewModel> registerViewModel(viewModel: T): T {
    viewModel.viewModelScope.coroutineContext[Job]?.let { job ->
      trackedViewModelJobs.addIfAbsent(job)
    }
    return viewModel
  }

  /**
   * Wraps a [ViewModelProvider.Factory] to register every created ViewModel with this session.
   */
  fun trackFactory(delegate: ViewModelProvider.Factory): ViewModelProvider.Factory {
    return object : ViewModelProvider.Factory {
      override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return registerViewModel(delegate.create(modelClass))
      }

      override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        return registerViewModel(delegate.create(modelClass, extras))
      }
    }
  }

  suspend fun cancelJobsAndClearViewModels() {
    runCatching { com.example.data.sync.DailyCloudSyncScheduler.cancelDailySync(appContext, uid) }
    runCatching { cloudSyncRepo.detachAllListeners() }
    viewModelStore.clear()
    withTimeoutOrNull(3_000L) {
      trackedViewModelJobs.forEach { job ->
        job.cancelAndJoin()
      }
      sessionJob.cancelAndJoin()
    }
    trackedViewModelJobs.clear()
  }
}
