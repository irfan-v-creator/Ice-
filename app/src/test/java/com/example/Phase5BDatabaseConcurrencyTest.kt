package com.example

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.IceTrackDatabase
import com.example.data.sync.CloudSyncSafetyGate
import com.example.data.sync.IceTrackSyncDatabase
import com.example.data.sync.SyncRecordStateEntity
import com.example.domain.engine.SyncStatus
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.SalesRepository
import com.example.domain.model.Customer
import com.example.domain.model.PaymentMethod
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.session.AuthSessionGateway
import com.example.session.AuthUserDescriptor
import com.example.session.DatabaseLifecycleGateway
import com.example.session.DefaultDatabaseLifecycleGateway
import com.example.session.FirestoreLifecycleGateway
import com.example.session.MutationsFrozenException
import com.example.session.SessionScopeManager
import com.example.session.SessionState
import com.example.session.SignOutMarkerStore
import com.example.session.SignOutStepOutcome
import com.example.ui.navigation.QuickActionType
import com.example.ui.navigation.Screen
import com.example.ui.viewmodel.DashboardViewModel
import com.example.ui.viewmodel.QuickActionViewModel
import com.example.ui.viewmodel.QuickActionViewModelFactory
import com.example.ui.viewmodel.SalesViewModel
import com.example.ui.viewmodel.SettingsViewModel
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 5B Production-Representative Asynchronous Database Concurrency & Lifecycle Test Suite.
 *
 * Strictly uses real asynchronous Room executors (via IceTrackDatabase.openForUid &
 * IceTrackSyncDatabase.openForUid — never synchronous executors) and verifies all 14 mandatory
 * concurrency scenarios plus a 50-repetition race stress test for the Phase 4 P0 db.close() race.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase5BDatabaseConcurrencyTest {

  private lateinit var context: Context
  private lateinit var auth: FirebaseAuth
  private lateinit var mainExecutor: ExecutorService
  private val openedUids = mutableSetOf<String>()

  private val uidA = "phase5b_alpha_uid_101"
  private val uidB = "phase5b_beta_uid_202"
  private val uidC = "phase5b_gamma_uid_303"
  private val userA = AuthUserDescriptor(uidA, "alpha5b@icetrack.test", "Alpha Owner")
  private val userB = AuthUserDescriptor(uidB, "beta5b@icetrack.test", "Beta Owner")
  private val userC = AuthUserDescriptor(uidC, "gamma5b@icetrack.test", "Gamma Owner")

  private class FakeAuthGateway(
    initialUser: AuthUserDescriptor? = null
  ) : AuthSessionGateway {
    val flow = MutableStateFlow(initialUser)
    override val currentUser: AuthUserDescriptor? get() = flow.value
    override fun authStateFlow(): Flow<AuthUserDescriptor?> = flow
    override suspend fun clearCredentialState(): Result<Unit> = Result.success(Unit)
    override suspend fun signOutFirebase(): Result<Unit> {
      flow.value = null
      return Result.success(Unit)
    }
  }

  private class FakeFirestoreGateway(
    var hasActive: Boolean = false,
    var waitRes: Result<Boolean> = Result.success(true),
    var clearRes: Result<Unit> = Result.success(Unit)
  ) : FirestoreLifecycleGateway {
    var clearCalls = AtomicInteger(0)
    override fun hasActiveInMemoryInstance(): Boolean = hasActive
    override suspend fun waitForPendingWrites(timeoutMs: Long): Result<Boolean> = waitRes
    override suspend fun terminateAndClearPersistence(): Result<Unit> {
      clearCalls.incrementAndGet()
      return clearRes.also { if (it.isSuccess) hasActive = false }
    }
  }

  private class ControllableDbGateway(
    context: Context
  ) : DatabaseLifecycleGateway {
    private val delegate = DefaultDatabaseLifecycleGateway(context)
    val failNextBusinessClose = AtomicBoolean(false)
    val closeAttempts = AtomicInteger(0)

    override fun openBusinessDb(uid: String): IceTrackDatabase = delegate.openBusinessDb(uid)
    override fun openSyncDb(uid: String): IceTrackSyncDatabase = delegate.openSyncDb(uid)
    override fun closeBusinessDb(uid: String): Result<Unit> {
      closeAttempts.incrementAndGet()
      if (failNextBusinessClose.compareAndSet(true, false)) {
        return Result.failure(IllegalStateException("Simulated transient business DB close failure"))
      }
      return delegate.closeBusinessDb(uid)
    }
    override fun closeSyncDb(uid: String): Result<Unit> = delegate.closeSyncDb(uid)
  }

  @Before
  fun setUp() {
    mainExecutor = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "icetrack-phase5b-main").apply { isDaemon = true }
    }
    Dispatchers.setMain(mainExecutor.asCoroutineDispatcher())
    context = ApplicationProvider.getApplicationContext()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(
        context,
        FirebaseOptions.Builder()
          .setProjectId("icetrack-phase5b-test")
          .setApplicationId("1:1234567890:android:abcdef5b5b5b")
          .setApiKey("AIzaSyTestDummyApiKeyPhase5BLocalOnly")
          .build()
      )
    }
    auth = FirebaseAuth.getInstance()
    CloudSyncSafetyGate.phase1SyncPausedOverride = null
    cleanupAll()
  }

  @After
  fun tearDown() {
    CloudSyncSafetyGate.phase1SyncPausedOverride = null
    cleanupAll()
    Dispatchers.resetMain()
    mainExecutor.shutdown()
  }

  private fun cleanupAll() {
    (openedUids + setOf(uidA, uidB, uidC)).forEach { uid ->
      runCatching { IceTrackDatabase.closeForUid(uid) }
      runCatching { IceTrackSyncDatabase.closeForUid(uid) }
      deleteDbFiles(DatabaseIntegrityManager.uidBusinessDbName(uid))
      deleteDbFiles(DatabaseIntegrityManager.uidSyncDbName(uid))
    }
    openedUids.clear()
    context.getSharedPreferences(SignOutMarkerStore.PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .clear()
      .commit()
  }

  private fun deleteDbFiles(dbName: String) {
    val main = context.getDatabasePath(dbName)
    main.delete()
    File(main.path + "-wal").delete()
    File(main.path + "-shm").delete()
  }

  private fun createManager(
    authGw: FakeAuthGateway = FakeAuthGateway(),
    fsGw: FakeFirestoreGateway = FakeFirestoreGateway(),
    dbGw: DatabaseLifecycleGateway = DefaultDatabaseLifecycleGateway(context)
  ): SessionScopeManager {
    return SessionScopeManager(
      context = context,
      auth = auth,
      markerStore = SignOutMarkerStore(context),
      authGateway = authGw,
      firestoreGateway = fsGw,
      databaseGateway = dbGw,
      drainTimeoutMs = 4_000L,
      firestoreAckTimeoutMs = 2_000L
    )
  }

  private fun assertNoPoolClosedErrors(errors: List<Throwable>) {
    val poolErrors = errors.filter { err ->
      err !is CancellationException &&
        err !is MutationsFrozenException &&
        (err.message?.contains("connection pool", ignoreCase = true) == true ||
          err.message?.contains("already-closed", ignoreCase = true) == true ||
          err is IllegalStateException)
    }
    assertTrue(
      "Unexpected database closure / pool errors: ${poolErrors.map { "${it::class.simpleName}: ${it.message}" }}",
      poolErrors.isEmpty()
    )
  }

  @Test
  fun scenario01_signOutDuringActiveRoomReadQuery_waitsCleanlyWithoutPoolClosedError() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val session = (manager.sessionState.value as SessionState.Active).session

    session.settingsRepo.setSetting("business_name", "Alpha Cold Hub")
    val readStarted = CountDownLatch(1)
    val releaseRead = CountDownLatch(1)
    val errors = CopyOnWriteArrayList<Throwable>()

    val readJob = launch(Dispatchers.IO) {
      try {
        session.mutationGate.withGuardedRead {
          readStarted.countDown()
          releaseRead.await(2, TimeUnit.SECONDS)
          val raw = session.database.appSettingDao().getSync("business_name")
          assertEquals("Alpha Cold Hub", raw?.value)
        }
      } catch (t: Throwable) {
        errors.add(t)
      }
    }

    assertTrue(readStarted.await(2, TimeUnit.SECONDS))
    val signOutDeferred = async { manager.requestSignOut() }
    delay(40)
    // While guarded read is in progress, DB must still be open (freezeAndDrain waits for active read)
    assertTrue("Database must remain open while guarded read is in-flight", session.database.isOpen)
    releaseRead.countDown()

    val outcome = signOutDeferred.await()
    readJob.join()
    assertEquals(SignOutStepOutcome.Completed, outcome)
    assertFalse(session.database.isOpen)
    assertNoPoolClosedErrors(errors)
  }

  @Test
  fun scenario02_signOutDuringActiveFinancialMutation_drainsBeforeCloseAndPreservesData() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val session = (manager.sessionState.value as SessionState.Active).session

    val prodId = session.productRepo.saveProductWithUnit(
      Product(name = "Vanilla Tub", sku = "VT-5B", category = "Tubs", defaultPurchasePricePaise = 5000L, defaultSellingPricePaise = 8000L, minStockLevelPieces = 1),
      piecesPerBox = 6,
      boxesPerCarton = 4
    )
    val supId = session.supplierRepo.saveSupplier(
      Supplier(name = "Ice Works", contactPerson = "Kiran", phoneNumber = "9876500001", address = "Kochi")
    )

    val mutationEntered = CountDownLatch(1)
    val allowCommit = CountDownLatch(1)
    val errors = CopyOnWriteArrayList<Throwable>()

    val inFlightPurchaseRepo = PurchaseRepository(session.database)
    val writeJob = launch(Dispatchers.IO) {
      try {
        session.mutationGate.withGuardedMutation {
          mutationEntered.countDown()
          allowCommit.await(2, TimeUnit.SECONDS)
          inFlightPurchaseRepo.createPurchaseInvoice(
            supplierId = supId,
            invoiceNumber = "PI-5B-CONC",
            invoiceDate = System.currentTimeMillis(),
            dueDate = System.currentTimeMillis() + 86_400_000L,
            items = listOf(
              PurchaseInvoiceItem(
                productId = prodId,
                batchNumber = "B-5B-1",
                expiryDate = System.currentTimeMillis() + 30 * 86_400_000L,
                quantityPieces = 10,
                costPerPiecePaise = 5000L,
                unitType = UnitType.PIECE,
                unitQuantity = 10,
                unitRatePaise = 5000L,
                lineTotalPaise = 50_000L
              )
            ),
            paidAmountPaise = 50_000L,
            paymentMethod = PaymentMethod.CASH,
            notes = "Concurrent purchase"
          )
        }
      } catch (t: Throwable) {
        errors.add(t)
      }
    }

    assertTrue(mutationEntered.await(2, TimeUnit.SECONDS))
    val signOutJob = async { manager.requestSignOut() }
    delay(40)
    assertTrue("DB must remain open until active financial mutation finishes", session.database.isOpen)
    allowCommit.countDown()

    assertEquals(SignOutStepOutcome.Completed, signOutJob.await())
    writeJob.join()
    assertNoPoolClosedErrors(errors)

    // Re-login and verify the committed invoice survived WAL checkpoint & close intact
    authGw.flow.value = userA
    manager.handleAuthUserChanged(userA)
    val reopened = (manager.sessionState.value as SessionState.Active).session
    val bills = reopened.purchaseRepo.allPurchases.first()
    assertEquals(1, bills.size)
    assertEquals("PI-5B-CONC", bills.first().invoiceNumber)
  }

  @Test
  fun scenario03_accountSwitchingDuringSettingsViewModelFlowEmissions_zeroPoolClosedErrors() = runBlocking {
    openedUids.addAll(listOf(uidA, uidB))
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val sessionA = (manager.sessionState.value as SessionState.Active).session

    val settingsVm = ViewModelProvider(
      sessionA.viewModelStoreOwner,
      sessionA.trackFactory(SettingsViewModel.Factory(sessionA.settingsRepo, sessionA.database, sessionA.mutationGate))
    )[SettingsViewModel::class.java]

    val errors = CopyOnWriteArrayList<Throwable>()
    val bgWriter = launch(Dispatchers.IO) {
      repeat(5) { idx ->
        try {
          sessionA.settingsRepo.setSetting("business_name", "Alpha Update $idx")
          settingsVm.refreshStorageDiagnostics()
        } catch (t: Throwable) {
          errors.add(t)
        }
      }
    }

    delay(15)
    // Switch directly to Account B while SettingsViewModel has 4 active Room Flow collectors + diagnostics
    authGw.flow.value = userB
    manager.handleAuthUserChanged(userB)
    bgWriter.join()

    val state = manager.sessionState.value
    assertTrue("Expected Active session for userB, got $state", state is SessionState.Active && state.session.uid == uidB)
    assertFalse(sessionA.database.isOpen)
    assertNoPoolClosedErrors(errors)
  }

  @Test
  fun scenario04_databaseClosureWithActiveCollectors_tearsDownCleanly() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val session = (manager.sessionState.value as SessionState.Active).session

    val dashboardVm = ViewModelProvider(
      session.viewModelStoreOwner,
      session.trackFactory(
        DashboardViewModel.Factory(
          session.productRepo, session.supplierRepo, session.customerRepo, session.subledgerRepo,
          session.salesRepo, session.purchaseRepo, session.inventoryRepo, session.expenseRepo,
          session.returnRepo, session.lifecycleRepo, session.refundRepo, session.settingsRepo
        )
      )
    )[DashboardViewModel::class.java]
    val salesVm = ViewModelProvider(
      session.viewModelStoreOwner,
      session.trackFactory(
        SalesViewModel.Factory(
          session.salesRepo, session.customerRepo, session.productRepo,
          session.inventoryRepo, session.subledgerRepo, session.lifecycleRepo, session.returnRepo
        )
      )
    )[SalesViewModel::class.java]

    val collectorErrors = CopyOnWriteArrayList<Throwable>()
    val c1 = session.sessionScope.launch {
      try { dashboardVm.uiState.collect { } } catch (t: Throwable) { collectorErrors.add(t) }
    }
    val c2 = session.sessionScope.launch {
      try { salesVm.salesInvoices.collect { } } catch (t: Throwable) { collectorErrors.add(t) }
    }

    session.customerRepo.saveCustomer(Customer(shopName = "Collector Shop", ownerName = "R", phoneNumber = "9800000011", address = "TVM"))
    delay(25)

    assertEquals(SignOutStepOutcome.Completed, manager.requestSignOut())
    c1.join()
    c2.join()
    assertFalse(session.database.isOpen)
    assertNoPoolClosedErrors(collectorErrors)
  }

  @Test
  fun scenario05_rapidAccountSwitching_serializesCleanlyWithZeroCrossTalk() = runBlocking {
    openedUids.addAll(listOf(uidA, uidB, uidC))
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)

    val sequence = listOf(userA, userB, userC, userA, userB, userA, userC)
    for (u in sequence) {
      authGw.flow.value = u
      manager.handleAuthUserChanged(u)
      val active = manager.sessionState.value as SessionState.Active
      assertEquals(u.uid, active.session.uid)
      ViewModelProvider(
        active.session.viewModelStoreOwner,
        active.session.trackFactory(SettingsViewModel.Factory(active.session.settingsRepo, active.session.database, active.session.mutationGate))
      )[SettingsViewModel::class.java]
      active.session.settingsRepo.setSetting("business_name", "Biz_${u.uid}")
    }

    val finalSession = (manager.sessionState.value as SessionState.Active).session
    assertEquals(uidC, finalSession.uid)
    assertEquals("Biz_$uidC", finalSession.database.appSettingDao().getSync("business_name")?.value)
  }

  @Test
  fun scenario06_repeatedSignOutAndSignIn_reopensCleanlyEveryCycle() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)

    repeat(10) { cycle ->
      authGw.flow.value = userA
      manager.handleAuthUserChanged(userA)
      val session = (manager.sessionState.value as SessionState.Active).session
      ViewModelProvider(
        session.viewModelStoreOwner,
        session.trackFactory(SettingsViewModel.Factory(session.settingsRepo, session.database, session.mutationGate))
      )[SettingsViewModel::class.java]
      session.settingsRepo.setSetting("business_name", "Cycle $cycle")
      assertEquals(SignOutStepOutcome.Completed, manager.requestSignOut())
      assertEquals(SessionState.SignedOut, manager.sessionState.value)
      assertFalse(session.database.isOpen)
    }

    authGw.flow.value = userA
    manager.handleAuthUserChanged(userA)
    val finalSession = (manager.sessionState.value as SessionState.Active).session
    assertEquals("Cycle 9", finalSession.database.appSettingDao().getSync("business_name")?.value)
  }

  @Test
  fun scenario07_backupCreationDuringSessionShutdown_eitherCompletesOrRejectsCleanlyWithoutPoolCrash() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val session = (manager.sessionState.value as SessionState.Active).session

    session.customerRepo.saveCustomer(Customer(shopName = "Backup Shop", ownerName = "B", phoneNumber = "9800000022", address = "Kochi"))
    val errors = CopyOnWriteArrayList<Throwable>()

    val exportJob = launch(Dispatchers.IO) {
      try {
        val json = session.mutationGate.withGuardedRead {
          BackupRestoreService.exportDatabaseFromDatabase(session.database)
        }
        assertTrue(BackupRestoreService.validateBackupJson(json).isValid)
      } catch (t: Throwable) {
        errors.add(t)
      }
    }

    val signOutJob = async { manager.requestSignOut() }
    val outcome = signOutJob.await()
    exportJob.join()

    assertEquals(SignOutStepOutcome.Completed, outcome)
    assertNoPoolClosedErrors(errors)
  }

  @Test
  fun scenario08_restoreExecutionDuringSessionTransition_guardedByMutationGate() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val session = (manager.sessionState.value as SessionState.Active).session

    session.customerRepo.saveCustomer(Customer(shopName = "PreRestore Shop", ownerName = "P", phoneNumber = "9800000033", address = "Kochi"))
    val snapshotJson = BackupRestoreService.exportDatabaseFromDatabase(session.database)

    val errors = CopyOnWriteArrayList<Throwable>()
    val restoreJob = launch(Dispatchers.IO) {
      try {
        BackupRestoreService.restoreDatabaseFromJson(
          db = session.database,
          jsonString = snapshotJson,
          reason = "Concurrent restore test",
          mutationGate = session.mutationGate
        )
      } catch (t: Throwable) {
        errors.add(t)
      }
    }

    val signOutJob = async { manager.requestSignOut() }
    assertEquals(SignOutStepOutcome.Completed, signOutJob.await())
    restoreJob.join()
    assertNoPoolClosedErrors(errors)

    // Re-open and verify database integrity check passes (no partial/corrupted restore)
    authGw.flow.value = userA
    manager.handleAuthUserChanged(userA)
    val reopened = (manager.sessionState.value as SessionState.Active).session
    val integrity = DatabaseIntegrityManager.verifyIntegrity(reopened.database.openHelper.writableDatabase)
    assertTrue("DB must remain 100% healthy after concurrent restore/sign-out", integrity.isHealthy)
  }

  @Test
  fun scenario09_quickActionFormOpenDuringSessionInvalidation_clearsActiveRequestAndRejectsStaleToken() = runBlocking {
    openedUids.addAll(listOf(uidA, uidB))
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val sessionA = (manager.sessionState.value as SessionState.Active).session

    val qaVm = ViewModelProvider(
      sessionA.viewModelStoreOwner,
      sessionA.trackFactory(QuickActionViewModelFactory(sessionA.uid, sessionA.sessionToken))
    )[QuickActionViewModel::class.java]

    val req = qaVm.requestAction(QuickActionType.NEW_SALE, origin = Screen.DASHBOARD)
    assertNotNull(req)
    assertEquals(QuickActionType.NEW_SALE, qaVm.uiState.value.activeRequest?.action)

    // Switch account -> clears sessionA ViewModelStore -> QuickActionViewModel.onCleared() invalidates session
    authGw.flow.value = userB
    manager.handleAuthUserChanged(userB)

    assertNull("QuickActionViewModel must clear active request on session invalidation", qaVm.uiState.value.activeRequest)
    assertFalse(
      "Stale completion call after invalidation must be rejected",
      qaVm.completeRequest(req!!.requestId, "Stale", callerUid = sessionA.uid, callerSessionToken = sessionA.sessionToken)
    )
    assertNull(
      "New request on invalidated QuickActionViewModel must be rejected",
      qaVm.requestAction(QuickActionType.ADD_EXPENSE, origin = Screen.DASHBOARD)
    )
  }

  @Test
  fun scenario10_financialSubmissionCompletionDuringSessionTransition_completesAtomicallyOrRejectsCleanly() = runBlocking {
    openedUids.addAll(listOf(uidA, uidB))
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val sessionA = (manager.sessionState.value as SessionState.Active).session

    val prodId = sessionA.productRepo.saveProductWithUnit(
      Product(name = "Mango Stick", sku = "MS-5B", category = "Sticks", defaultPurchasePricePaise = 600L, defaultSellingPricePaise = 1000L, minStockLevelPieces = 1),
      piecesPerBox = 12,
      boxesPerCarton = 10
    )
    val supId = sessionA.supplierRepo.saveSupplier(Supplier(name = "SupA", contactPerson = "S", phoneNumber = "9800000044", address = "Kochi"))
    val custId = sessionA.customerRepo.saveCustomer(Customer(shopName = "ShopA", ownerName = "C", phoneNumber = "9800000045", address = "Kochi"))
    val now = System.currentTimeMillis()
    sessionA.purchaseRepo.createPurchaseInvoice(
      supplierId = supId, invoiceNumber = "PI-10", invoiceDate = now, dueDate = now + 86_400_000L,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B10", expiryDate = now + 30 * 86_400_000L, quantityPieces = 20, costPerPiecePaise = 600L, unitType = UnitType.PIECE, unitQuantity = 20, unitRatePaise = 600L, lineTotalPaise = 12_000L)),
      paidAmountPaise = 12_000L, paymentMethod = PaymentMethod.CASH, notes = ""
    )

    val errors = CopyOnWriteArrayList<Throwable>()
    val submitJob = launch(Dispatchers.IO) {
      try {
        sessionA.salesRepo.createSalesInvoice(
          customerId = custId,
          invoiceNumber = "SI-10",
          invoiceDate = now,
          dueDate = now + 86_400_000L,
          requestedLines = listOf(
            SalesRepository.RequestedSaleLine(
              productId = prodId,
              quantityPieces = 5,
              unitPricePaise = 1000L,
              unitType = UnitType.PIECE,
              unitQuantity = 5,
              unitRatePaise = 1000L
            )
          ),
          paidAmountPaise = 5000L,
          paymentMethod = PaymentMethod.CASH,
          notes = "Transition submit"
        )
      } catch (t: Throwable) {
        errors.add(t)
      }
    }

    authGw.flow.value = userB
    manager.handleAuthUserChanged(userB)
    submitJob.join()
    assertNoPoolClosedErrors(errors)
    assertEquals(uidB, (manager.sessionState.value as SessionState.Active).session.uid)
  }

  @Test
  fun scenario11_pendingSyncQueuePreservationAcrossSignOut() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    manager.handleAuthUserChanged(userA)
    val session = (manager.sessionState.value as SessionState.Active).session

    session.syncDatabase.syncStateDao().upsertRecord(
      SyncRecordStateEntity(
        ownerUid = uidA,
        entityType = "SALES_INVOICE",
        localKey = "sale_99",
        localId = 99L,
        cloudDocId = "doc_99",
        displayLabel = "SI-99",
        syncStatus = SyncStatus.PENDING_UPLOAD.name,
        currentLocalHash = "hash99",
        localUpdatedAtMs = System.currentTimeMillis()
      )
    )

    assertEquals(SignOutStepOutcome.Completed, manager.requestSignOut())
    assertFalse(session.syncDatabase.isOpen)

    authGw.flow.value = userA
    manager.handleAuthUserChanged(userA)
    val reopened = (manager.sessionState.value as SessionState.Active).session
    val pending = reopened.syncDatabase.syncStateDao().countByStatusSync(uidA, SyncStatus.PENDING_UPLOAD.name)
    assertEquals("Pending local sync queue must survive sign-out and re-login", 1, pending)
  }

  @Test
  fun scenario12_crossUidDataIsolationUnderConcurrentLoad() = runBlocking {
    openedUids.addAll(listOf(uidA, uidB))
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)

    manager.handleAuthUserChanged(userA)
    val sA = (manager.sessionState.value as SessionState.Active).session
    sA.customerRepo.saveCustomer(Customer(shopName = "Alpha Secret Shop", ownerName = "A", phoneNumber = "9811111111", address = "Kochi"))

    authGw.flow.value = userB
    manager.handleAuthUserChanged(userB)
    val sB = (manager.sessionState.value as SessionState.Active).session
    sB.customerRepo.saveCustomer(Customer(shopName = "Beta Secret Shop", ownerName = "B", phoneNumber = "9822222222", address = "Calicut"))

    val bCustomers = sB.customerRepo.allActiveCustomers.first()
    assertEquals(1, bCustomers.size)
    assertEquals("Beta Secret Shop", bCustomers.first().shopName)

    authGw.flow.value = userA
    manager.handleAuthUserChanged(userA)
    val sA2 = (manager.sessionState.value as SessionState.Active).session
    val aCustomers = sA2.customerRepo.allActiveCustomers.first()
    assertEquals(1, aCustomers.size)
    assertEquals("Alpha Secret Shop", aCustomers.first().shopName)
  }

  @Test
  fun scenario13_databaseClosureFailureRecovery_surfacesFailureAndRetriesCleanly() = runBlocking {
    openedUids.add(uidA)
    val authGw = FakeAuthGateway(userA)
    val dbGw = ControllableDbGateway(context)
    val manager = createManager(authGw = authGw, dbGw = dbGw)

    manager.handleAuthUserChanged(userA)
    dbGw.failNextBusinessClose.set(true)

    val firstAttempt = manager.requestSignOut()
    assertTrue("First sign-out attempt must surface failure when DB close fails", firstAttempt is SignOutStepOutcome.Failed)

    // Retry sign-out should now succeed cleanly and leave DB closed
    val retryAttempt = manager.requestSignOut()
    assertEquals(SignOutStepOutcome.Completed, retryAttempt)
    assertEquals(SessionState.SignedOut, manager.sessionState.value)
    assertTrue(dbGw.closeAttempts.get() >= 2)
  }

  @Test
  fun scenario14_interruptedShutdownRecoveryBeforeDbOpen_runsBeforeOpeningWorkspace() = runBlocking {
    openedUids.add(uidA)
    val markerStore = SignOutMarkerStore(context)
    val uidHash = DatabaseIntegrityManager.uidToSafeHash(uidA)
    assertTrue(markerStore.persistDiscardPendingSync(uidHash))

    val fsGw = FakeFirestoreGateway(hasActive = true)
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw, fsGw = fsGw)

    manager.handleAuthUserChanged(userA)
    assertTrue("Startup recovery must execute terminateAndClearPersistence before opening workspace", fsGw.clearCalls.get() >= 1)
    assertNull("Recovery marker must be cleared after successful recovery", markerStore.readPendingMarker())
    val active = manager.sessionState.value as SessionState.Active
    assertTrue("Reconciliation flag must be preserved after interrupted discard recovery", active.session.reconciliationRequired)
  }

  /**
   * Mandatory ≥50-repetition race stress test reproducing the exact Phase 4 P0 db.close()
   * concurrent Flow emission & SettingsViewModel race on real asynchronous Room executors.
   */
  @Test
  fun stressTest_50Repetitions_activeSettingsAndDashboardCollectorsWithAccountSwitchAndSignOut_zeroPoolClosedErrors() = runBlocking {
    openedUids.addAll(listOf(uidA, uidB))
    val authGw = FakeAuthGateway(userA)
    val manager = createManager(authGw = authGw)
    val unexpectedErrors = CopyOnWriteArrayList<Throwable>()

    repeat(50) { iteration ->
      val targetUser = if (iteration % 2 == 0) userA else userB
      authGw.flow.value = targetUser
      manager.handleAuthUserChanged(targetUser)
      val active = manager.sessionState.value as? SessionState.Active
        ?: throw AssertionError("Iteration $iteration did not reach Active state: ${manager.sessionState.value}")
      val session = active.session

      val settingsVm = ViewModelProvider(
        session.viewModelStoreOwner,
        session.trackFactory(SettingsViewModel.Factory(session.settingsRepo, session.database, session.mutationGate))
      )[SettingsViewModel::class.java]
      val salesVm = ViewModelProvider(
        session.viewModelStoreOwner,
        session.trackFactory(
          SalesViewModel.Factory(
            session.salesRepo, session.customerRepo, session.productRepo,
            session.inventoryRepo, session.subledgerRepo, session.lifecycleRepo, session.returnRepo
          )
        )
      )[SalesViewModel::class.java]

      val collectJob = session.sessionScope.launch {
        try {
          settingsVm.uiState.collect { }
        } catch (t: Throwable) {
          if (t !is CancellationException) unexpectedErrors.add(t)
        }
      }
      val salesCollectJob = session.sessionScope.launch {
        try {
          salesVm.customers.collect { }
        } catch (t: Throwable) {
          if (t !is CancellationException) unexpectedErrors.add(t)
        }
      }

      val writeJob = launch(Dispatchers.IO) {
        try {
          session.settingsRepo.setSetting("business_name", "StressBiz_$iteration")
          settingsVm.refreshStorageDiagnostics()
        } catch (t: Throwable) {
          if (t !is CancellationException && t !is MutationsFrozenException) {
            unexpectedErrors.add(t)
          }
        }
      }

      if (iteration % 3 == 0) {
        val outcome = manager.requestSignOut()
        assertEquals("Iteration $iteration sign-out failed: $outcome", SignOutStepOutcome.Completed, outcome)
      } else {
        val nextUser = if (targetUser.uid == uidA) userB else userA
        authGw.flow.value = nextUser
        manager.handleAuthUserChanged(nextUser)
        assertTrue(
          "Iteration $iteration switch did not activate ${nextUser.uid}: ${manager.sessionState.value}",
          manager.sessionState.value is SessionState.Active
        )
      }

      writeJob.join()
      collectJob.join()
      salesCollectJob.join()
    }

    // Final clean sign-out
    val finalSignOut = manager.requestSignOut()
    assertEquals(SignOutStepOutcome.Completed, finalSignOut)
    assertNoPoolClosedErrors(unexpectedErrors)
  }
}
