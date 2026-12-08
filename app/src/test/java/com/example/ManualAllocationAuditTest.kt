package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.repository.CustomerRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.domain.model.AdvanceReversalStrategy
import com.example.domain.model.Customer
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentAllocationType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.Product
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.Supplier
import com.example.ui.screens.PurchaseManagementScreen
import com.example.ui.screens.SalesBillingScreen
import com.example.ui.theme.IceTrackTheme
import com.example.ui.viewmodel.PurchaseViewModel
import com.example.ui.viewmodel.SalesViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class ManualAllocationAuditTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun seedCatalogAndStock(
    targetDb: IceTrackDatabase,
    now: Long
  ): Triple<Long, Long, Long> {
    val productRepo = ProductRepository(targetDb)
    val supplierRepo = SupplierRepository(targetDb)
    val customerRepo = CustomerRepository(targetDb)
    val purchaseRepo = PurchaseRepository(targetDb)

    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Audit Chocobar",
        sku = "AUD-CB-1",
        category = "Sticks/Bars",
        defaultPurchasePricePaise = 1000L,
        defaultSellingPricePaise = 2000L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = 10,
      boxesPerCarton = 5
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(
        name = "Audit Dairy Supplier",
        contactPerson = "Suresh",
        phoneNumber = "9847000011",
        address = "Ernakulam",
        openingBalancePaise = 0L
      )
    )
    val custId = customerRepo.saveCustomer(
      Customer(
        shopName = "Audit Corner Shop",
        ownerName = "Manoj",
        phoneNumber = "9847000022",
        address = "Aluva",
        openingBalancePaise = 0L,
        paymentTermsDays = 7
      )
    )
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-SEED-001",
      invoiceDate = now - 20 * dayMs,
      dueDate = now - 10 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-AUD-1",
          expiryDate = now + 180 * dayMs,
          quantityPieces = 500,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 500_000L
        )
      ),
      paidAmountPaise = 500_000L,
      paymentMethod = PaymentMethod.BANK_TRANSFER,
      notes = "Fully paid initial stock seed"
    )
    return Triple(prodId, supId, custId)
  }

  @Test
  fun auditAllTenManualAllocationScenarios_forCustomerAndSupplier() = runBlocking {
    val now = 1_730_000_000_000L
    val (prodId, supId, custId) = seedCatalogAndStock(db, now)
    val salesRepo = SalesRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    // Create 3 customer invoices: C1=₹300, C2=₹400, C3=₹500
    val cInv1 = salesRepo.createSalesInvoice(custId, "C-INV-1", now - 5 * dayMs, now + 2 * dayMs, listOf(SalesRepository.RequestedSaleLine(prodId, 15, 2000L)), 0L, null, "")
    val cInv2 = salesRepo.createSalesInvoice(custId, "C-INV-2", now - 4 * dayMs, now + 3 * dayMs, listOf(SalesRepository.RequestedSaleLine(prodId, 20, 2000L)), 0L, null, "")
    val cInv3 = salesRepo.createSalesInvoice(custId, "C-INV-3", now - 3 * dayMs, now + 4 * dayMs, listOf(SalesRepository.RequestedSaleLine(prodId, 25, 2000L)), 0L, null, "")

    // Create 3 unpaid supplier invoices: S1=₹300, S2=₹400, S3=₹500
    val sInv1 = purchaseRepo.createPurchaseInvoice(supId, "S-PUR-1", now - 5 * dayMs, now + 5 * dayMs, listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B1", expiryDate = now + 90 * dayMs, quantityPieces = 30, costPerPiecePaise = 1000L, lineTotalPaise = 30_000L)), 0L, null, "")
    val sInv2 = purchaseRepo.createPurchaseInvoice(supId, "S-PUR-2", now - 4 * dayMs, now + 6 * dayMs, listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B2", expiryDate = now + 90 * dayMs, quantityPieces = 40, costPerPiecePaise = 1000L, lineTotalPaise = 40_000L)), 0L, null, "")
    val sInv3 = purchaseRepo.createPurchaseInvoice(supId, "S-PUR-3", now - 3 * dayMs, now + 7 * dayMs, listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B3", expiryDate = now + 90 * dayMs, quantityPieces = 50, costPerPiecePaise = 1000L, lineTotalPaise = 50_000L)), 0L, null, "")

    // SCENARIO 1: Partial invoice allocation (C2 balance ₹400 -> pay ₹150 manually to C2; S2 balance ₹400 -> pay ₹150 manually to S2)
    val cPay1 = salesRepo.recordCustomerPayment(custId, 15_000L, now, PaymentMethod.CASH, "S1 partial", "AUD-S1-C", true, mapOf(cInv2 to 15_000L))
    val sPay1 = purchaseRepo.recordSupplierPayment(supId, 15_000L, now, PaymentMethod.CASH, "S1 partial", "AUD-S1-S", true, mapOf(sInv2 to 15_000L))
    assertEquals(15_000L, db.salesInvoiceDao().getById(cInv2)!!.paidAmountPaise)
    assertEquals(PaymentStatus.PARTIALLY_PAID, db.salesInvoiceDao().getById(cInv2)!!.paymentStatus)
    assertEquals(25_000L, db.salesInvoiceDao().getById(cInv2)!!.let { it.totalAmountPaise - it.paidAmountPaise })
    assertEquals(0L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, custId))
    assertEquals(1, db.paymentAllocationDao().getActiveForPaymentSync(cPay1).size)
    assertEquals(15_000L, db.purchaseInvoiceDao().getById(sInv2)!!.paidAmountPaise)
    assertEquals(PaymentStatus.PARTIALLY_PAID, db.purchaseInvoiceDao().getById(sInv2)!!.paymentStatus)

    // SCENARIO 2: Multiple invoice allocation from one payment (Pay ₹550 -> ₹300 to Inv1 + ₹250 to Inv3, skipping Inv2)
    val cPay2 = salesRepo.recordCustomerPayment(custId, 55_000L, now, PaymentMethod.UPI, "S2 multi", "AUD-S2-C", true, mapOf(cInv1 to 30_000L, cInv3 to 25_000L))
    val sPay2 = purchaseRepo.recordSupplierPayment(supId, 55_000L, now, PaymentMethod.UPI, "S2 multi", "AUD-S2-S", true, mapOf(sInv1 to 30_000L, sInv3 to 25_000L))
    assertEquals(PaymentStatus.PAID, db.salesInvoiceDao().getById(cInv1)!!.paymentStatus)
    assertEquals(PaymentStatus.PARTIALLY_PAID, db.salesInvoiceDao().getById(cInv3)!!.paymentStatus)
    assertEquals(25_000L, db.salesInvoiceDao().getById(cInv3)!!.let { it.totalAmountPaise - it.paidAmountPaise })
    assertEquals(2, db.paymentAllocationDao().getActiveForPaymentSync(cPay2).size)
    assertEquals(PaymentStatus.PAID, db.purchaseInvoiceDao().getById(sInv1)!!.paymentStatus)
    assertEquals(25_000L, db.purchaseInvoiceDao().getById(sInv3)!!.let { it.totalAmountPaise - it.paidAmountPaise })
    assertEquals(2, db.paymentAllocationDao().getActiveForPaymentSync(sPay2).size)

    // SCENARIO 3: Allocation total exceeding payment amount -> MUST reject and leave DB unchanged
    val cEntriesBeforeS3 = db.subledgerDao().getActiveEntriesByTypeForPartySync(PartyType.CUSTOMER, custId, com.example.domain.model.SubledgerEntryType.PAYMENT).size
    val sEntriesBeforeS3 = db.subledgerDao().getActiveEntriesByTypeForPartySync(PartyType.SUPPLIER, supId, com.example.domain.model.SubledgerEntryType.PAYMENT).size
    try {
      salesRepo.recordCustomerPayment(custId, 20_000L, now, PaymentMethod.CASH, "Bad sum", "AUD-S3-C", true, mapOf(cInv2 to 15_000L, cInv3 to 10_000L))
      fail("Customer allocation exceeding payment must throw")
    } catch (_: IllegalArgumentException) {}
    try {
      purchaseRepo.recordSupplierPayment(supId, 20_000L, now, PaymentMethod.CASH, "Bad sum", "AUD-S3-S", true, mapOf(sInv2 to 15_000L, sInv3 to 10_000L))
      fail("Supplier allocation exceeding payment must throw")
    } catch (_: IllegalArgumentException) {}
    assertEquals(cEntriesBeforeS3, db.subledgerDao().getActiveEntriesByTypeForPartySync(PartyType.CUSTOMER, custId, com.example.domain.model.SubledgerEntryType.PAYMENT).size)
    assertEquals(sEntriesBeforeS3, db.subledgerDao().getActiveEntriesByTypeForPartySync(PartyType.SUPPLIER, supId, com.example.domain.model.SubledgerEntryType.PAYMENT).size)

    // SCENARIO 4: Allocation exceeding an invoice's remaining balance (Inv2 has ₹250 left, pay ₹400, try allocating ₹300 to Inv2 -> MUST reject)
    try {
      salesRepo.recordCustomerPayment(custId, 40_000L, now, PaymentMethod.UPI, "Bad inv max", "AUD-S4-C", true, mapOf(cInv2 to 30_000L))
      fail("Customer allocation exceeding invoice balance must throw")
    } catch (_: IllegalArgumentException) {}
    try {
      purchaseRepo.recordSupplierPayment(supId, 40_000L, now, PaymentMethod.UPI, "Bad inv max", "AUD-S4-S", true, mapOf(sInv2 to 30_000L))
      fail("Supplier allocation exceeding bill balance must throw")
    } catch (_: IllegalArgumentException) {}
    assertEquals(15_000L, db.salesInvoiceDao().getById(cInv2)!!.paidAmountPaise)
    assertEquals(15_000L, db.purchaseInvoiceDao().getById(sInv2)!!.paidAmountPaise)

    // SCENARIO 5: Excess payment becoming Advance Credit (Pay ₹450: allocate ₹250 to Inv2 closing it -> ₹200 Advance)
    val cPay5 = salesRepo.recordCustomerPayment(custId, 45_000L, now, PaymentMethod.BANK_TRANSFER, "S5 excess", "AUD-S5-C", true, mapOf(cInv2 to 25_000L))
    val sPay5 = purchaseRepo.recordSupplierPayment(supId, 45_000L, now, PaymentMethod.BANK_TRANSFER, "S5 excess", "AUD-S5-S", true, mapOf(sInv2 to 25_000L))
    assertEquals(PaymentStatus.PAID, db.salesInvoiceDao().getById(cInv2)!!.paymentStatus)
    assertEquals(PaymentStatus.PAID, db.purchaseInvoiceDao().getById(sInv2)!!.paymentStatus)
    assertEquals(20_000L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, custId))
    assertEquals(20_000L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.SUPPLIER, supId))
    assertTrue(db.paymentAllocationDao().getActiveForPaymentSync(cPay5).any { it.allocationType == PaymentAllocationType.ADVANCE && it.allocatedAmountPaise == 20_000L })
    assertTrue(db.paymentAllocationDao().getActiveForPaymentSync(sPay5).any { it.allocationType == PaymentAllocationType.ADVANCE && it.allocatedAmountPaise == 20_000L })

    // SCENARIO 6: Applying existing Advance Credit (₹200) to a future invoice (C4=₹160 -> ₹40 advance left; S4=₹160 -> ₹40 advance left)
    val cInv4 = salesRepo.createSalesInvoice(custId, "C-INV-4", now, now + 7 * dayMs, listOf(SalesRepository.RequestedSaleLine(prodId, 8, 2000L)), 0L, null, "", applyAvailableAdvance = false)
    val sInv4 = purchaseRepo.createPurchaseInvoice(supId, "S-PUR-4", now, now + 7 * dayMs, listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B4", expiryDate = now + 90 * dayMs, quantityPieces = 16, costPerPiecePaise = 1000L, lineTotalPaise = 16_000L)), 0L, null, "", applyAvailableAdvance = false)
    val cAdvApplied = salesRepo.applyAvailableCustomerAdvance(custId, now + 1000L, useManualAllocation = true, manualInvoiceAllocations = mapOf(cInv4 to 16_000L))
    val sAdvApplied = purchaseRepo.applyAvailableSupplierAdvance(supId, now + 1000L, useManualAllocation = true, manualInvoiceAllocations = mapOf(sInv4 to 16_000L))
    assertEquals(16_000L, cAdvApplied)
    assertEquals(16_000L, sAdvApplied)
    assertEquals(PaymentStatus.PAID, db.salesInvoiceDao().getById(cInv4)!!.paymentStatus)
    assertEquals(PaymentStatus.PAID, db.purchaseInvoiceDao().getById(sInv4)!!.paymentStatus)
    assertEquals(4_000L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, custId))
    assertEquals(4_000L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.SUPPLIER, supId))

    // SCENARIO 7: Duplicate payment submission (same operationRef on Inv3 balance ₹250 -> second call returns existing ID cleanly)
    val cPay7First = salesRepo.recordCustomerPayment(custId, 10_000L, now, PaymentMethod.UPI, "S7 pay", "AUD-DUP-REF-C", true, mapOf(cInv3 to 10_000L))
    val cPay7Dup = salesRepo.recordCustomerPayment(custId, 10_000L, now, PaymentMethod.UPI, "S7 pay retry", "AUD-DUP-REF-C", true, mapOf(cInv3 to 10_000L))
    val sPay7First = purchaseRepo.recordSupplierPayment(supId, 10_000L, now, PaymentMethod.UPI, "S7 pay", "AUD-DUP-REF-S", true, mapOf(sInv3 to 10_000L))
    val sPay7Dup = purchaseRepo.recordSupplierPayment(supId, 10_000L, now, PaymentMethod.UPI, "S7 pay retry", "AUD-DUP-REF-S", true, mapOf(sInv3 to 10_000L))
    assertEquals(cPay7First, cPay7Dup)
    assertEquals(sPay7First, sPay7Dup)
    assertEquals(35_000L, db.salesInvoiceDao().getById(cInv3)!!.paidAmountPaise)
    assertEquals(35_000L, db.purchaseInvoiceDao().getById(sInv3)!!.paidAmountPaise)

    // SCENARIO 8: Payment reversal after allocation (Reverse cPay5 + sPay5 using CASCADE_UNAPPLY because its advance was consumed on C4/S4!)
    try {
      subledgerRepo.reversePaymentTransaction(cPay5, "Try block", AdvanceReversalStrategy.BLOCK_IF_CONSUMED)
      fail("BLOCK_IF_CONSUMED must prevent reversal when advance already consumed")
    } catch (_: IllegalStateException) {}
    subledgerRepo.reversePaymentTransaction(cPay5, "Bounced bank transfer", AdvanceReversalStrategy.CASCADE_UNAPPLY)
    subledgerRepo.reversePaymentTransaction(sPay5, "Returned bank transfer", AdvanceReversalStrategy.CASCADE_UNAPPLY)
    // Inv2 goes back to 15_000 paid (PARTIALLY_PAID) and Inv4 goes back to 0 paid (UNPAID), Advance drops to 0!
    assertEquals(15_000L, db.salesInvoiceDao().getById(cInv2)!!.paidAmountPaise)
    assertEquals(PaymentStatus.PARTIALLY_PAID, db.salesInvoiceDao().getById(cInv2)!!.paymentStatus)
    assertEquals(0L, db.salesInvoiceDao().getById(cInv4)!!.paidAmountPaise)
    assertEquals(PaymentStatus.UNPAID, db.salesInvoiceDao().getById(cInv4)!!.paymentStatus)
    assertEquals(0L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, custId))
    assertEquals(15_000L, db.purchaseInvoiceDao().getById(sInv2)!!.paidAmountPaise)
    assertEquals(PaymentStatus.PARTIALLY_PAID, db.purchaseInvoiceDao().getById(sInv2)!!.paymentStatus)
    assertEquals(0L, db.purchaseInvoiceDao().getById(sInv4)!!.paidAmountPaise)
    assertEquals(PaymentStatus.UNPAID, db.purchaseInvoiceDao().getById(sInv4)!!.paymentStatus)
    assertEquals(0L, subledgerRepo.getAvailableAdvancePaiseSync(PartyType.SUPPLIER, supId))
  }

  @Test
  fun scenario10_manualAllocationsPersistAcrossRealDatabaseRestart() = runBlocking {
    val uid = "uid_manual_restart_audit"
    val now = 1_730_000_000_000L
    val db1 = IceTrackDatabase.openForUid(context, uid)
    var cInvId = 0L
    var sInvId = 0L
    var custId = 0L
    var supId = 0L

    try {
      val (prodId, seededSupId, seededCustId) = seedCatalogAndStock(db1, now)
      supId = seededSupId
      custId = seededCustId
      val salesRepo1 = SalesRepository(db1)
      val purchaseRepo1 = PurchaseRepository(db1)

      cInvId = salesRepo1.createSalesInvoice(custId, "REST-C-1", now, now + 5 * dayMs, listOf(SalesRepository.RequestedSaleLine(prodId, 20, 2000L)), 0L, null, "") // ₹400
      sInvId = purchaseRepo1.createPurchaseInvoice(supId, "REST-S-1", now, now + 5 * dayMs, listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-R", expiryDate = now + 90 * dayMs, quantityPieces = 40, costPerPiecePaise = 1000L, lineTotalPaise = 40_000L)), 0L, null, "") // ₹400

      // Manual allocate ₹250 to invoice + ₹100 excess advance on ₹350 payment (both customer & supplier)
      salesRepo1.recordCustomerPayment(custId, 35_000L, now, PaymentMethod.UPI, "Persist test", "REST-OP-C", true, mapOf(cInvId to 25_000L))
      purchaseRepo1.recordSupplierPayment(supId, 35_000L, now, PaymentMethod.UPI, "Persist test", "REST-OP-S", true, mapOf(sInvId to 25_000L))
    } finally {
      IceTrackDatabase.closeForUid(uid)
    }

    // Reopen brand new Room DB instance simulating full process restart
    val db2 = IceTrackDatabase.openForUid(context, uid)
    try {
      val subledgerRepo2 = SubledgerRepository(db2)
      val cInvAfter = db2.salesInvoiceDao().getById(cInvId)!!
      val sInvAfter = db2.purchaseInvoiceDao().getById(sInvId)!!
      assertEquals(25_000L, cInvAfter.paidAmountPaise)
      assertEquals(PaymentStatus.PARTIALLY_PAID, cInvAfter.paymentStatus)
      assertEquals(25_000L, sInvAfter.paidAmountPaise)
      assertEquals(PaymentStatus.PARTIALLY_PAID, sInvAfter.paymentStatus)
      assertEquals(10_000L, subledgerRepo2.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, custId))
      assertEquals(10_000L, subledgerRepo2.getAvailableAdvancePaiseSync(PartyType.SUPPLIER, supId))
      val cAllocs = db2.paymentAllocationDao().getForInvoiceSync(PartyType.CUSTOMER, cInvId)
      val sAllocs = db2.paymentAllocationDao().getForInvoiceSync(PartyType.SUPPLIER, sInvId)
      assertEquals(25_000L, cAllocs.sumOf { it.allocatedAmountPaise })
      assertEquals(25_000L, sAllocs.sumOf { it.allocatedAmountPaise })
    } finally {
      IceTrackDatabase.closeForUid(uid)
      val dbFile = context.getDatabasePath(com.example.data.local.DatabaseIntegrityManager.uidBusinessDbName(uid))
      listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm")).forEach { if (it.exists()) it.delete() }
    }
  }

  @Test
  fun customerManualPaymentUi_validatesLimits_andAppliesAdvanceEvenWhenNetBalanceIsNonPositive() {
    val now = 1_730_000_000_000L
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    var custId = 0L
    var invId = 0L
    runBlocking {
      val (prodId, _, cId) = seedCatalogAndStock(db, now)
      custId = cId
      // Create ₹500 advance first
      salesRepo.recordCustomerPayment(custId, 50_000L, now - dayMs, PaymentMethod.UPI, "Adv credit", "UI-ADV-C", false)
      // Create ₹200 invoice (net balance = -₹300 <= 0, yet unpaid invoice exists!)
      invId = salesRepo.createSalesInvoice(
        custId, "UI-C-ADV", now, now + 5 * dayMs,
        listOf(SalesRepository.RequestedSaleLine(prodId, 10, 2000L)),
        0L, null, "", applyAvailableAdvance = false
      )
    }

    val salesVm = SalesViewModel(salesRepo, customerRepo, productRepo, inventoryRepo, subledgerRepo)
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(915.dp)) {
          SalesBillingScreen(viewModel = salesVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      salesVm.customers.value.isNotEmpty() && salesVm.salesInvoices.value.size == 1 && (salesVm.customerAdvances.value[custId] ?: 0L) == 50_000L
    }

    composeTestRule.onNodeWithTag("receive_payment_header_btn").performClick()
    composeTestRule.waitForIdle()

    // Switch to manual mode -> verify excess allocation validation blocks save cleanly
    composeTestRule.onNodeWithTag("customer_alloc_mode_manual").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("customer_manual_alloc_inv_$invId").performScrollTo().performTextInput("150")
    composeTestRule.onNodeWithTag("customer_payment_amount_input").performScrollTo().performTextInput("100")
    composeTestRule.onNodeWithTag("confirm_customer_payment_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("customer_payment_error").performScrollTo().assertIsDisplayed()

    // Exceeding invoice balance (₹200 due, allocate ₹250) -> rejected
    composeTestRule.onNodeWithTag("customer_payment_amount_input").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("customer_payment_amount_input").performScrollTo().performTextInput("300")
    composeTestRule.onNodeWithTag("customer_manual_alloc_inv_$invId").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("customer_manual_alloc_inv_$invId").performScrollTo().performTextInput("250")
    composeTestRule.onNodeWithTag("confirm_customer_payment_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("customer_payment_error").performScrollTo().assertIsDisplayed()

    // Even though net balance is -₹300 (<= 0), Apply Advance button MUST be visible and apply ₹200 manually!
    composeTestRule.onNodeWithTag("customer_manual_alloc_inv_$invId").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("customer_manual_alloc_inv_$invId").performScrollTo().performTextInput("200")
    composeTestRule.onNodeWithTag("customer_apply_advance_btn").performScrollTo().assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { db.salesInvoiceDao().getById(invId)?.paymentStatus == PaymentStatus.PAID }
    }
    assertEquals(30_000L, runBlocking { subledgerRepo.getAvailableAdvancePaiseSync(PartyType.CUSTOMER, custId) })
  }

  @Test
  fun supplierManualPaymentUi_validatesLimits_andAppliesAdvanceEvenWhenNetBalanceIsNonPositive() {
    val now = 1_730_000_000_000L
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val inventoryRepo = InventoryRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    var supId = 0L
    var purId = 0L
    runBlocking {
      val (prodId, sId, _) = seedCatalogAndStock(db, now)
      supId = sId
      // Create ₹500 supplier advance first
      purchaseRepo.recordSupplierPayment(supId, 50_000L, now - dayMs, PaymentMethod.BANK_TRANSFER, "Adv paid", "UI-ADV-S", false)
      // Create ₹200 purchase bill (net payable = -₹300 <= 0, yet unpaid bill exists!)
      purId = purchaseRepo.createPurchaseInvoice(
        supId, "UI-S-ADV", now, now + 5 * dayMs,
        listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-UI-S", expiryDate = now + 90 * dayMs, quantityPieces = 20, costPerPiecePaise = 1000L, lineTotalPaise = 20_000L)),
        0L, null, "", applyAvailableAdvance = false
      )
    }

    val purchaseVm = PurchaseViewModel(purchaseRepo, supplierRepo, productRepo, subledgerRepo)
    composeTestRule.setContent {
      IceTrackTheme {
        Box(modifier = Modifier.width(411.dp).height(915.dp)) {
          PurchaseManagementScreen(viewModel = purchaseVm)
        }
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      purchaseVm.suppliers.value.isNotEmpty() && purchaseVm.purchases.value.size == 2 && (purchaseVm.supplierAdvances.value[supId] ?: 0L) == 50_000L
    }

    composeTestRule.onNodeWithTag("pay_supplier_header_btn").performClick()
    composeTestRule.waitForIdle()

    // Switch to manual mode -> verify excess allocation validation blocks save cleanly
    composeTestRule.onNodeWithTag("supplier_alloc_mode_manual").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("supplier_manual_alloc_inv_$purId").performScrollTo().performTextInput("150")
    composeTestRule.onNodeWithTag("supplier_payment_amount_input").performScrollTo().performTextInput("100")
    composeTestRule.onNodeWithTag("confirm_supplier_payment_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("supplier_payment_error").performScrollTo().assertIsDisplayed()

    // Even though net balance is -₹300 (<= 0), Apply Advance button MUST be visible and apply ₹200 manually!
    composeTestRule.onNodeWithTag("supplier_manual_alloc_inv_$purId").performScrollTo().performTextClearance()
    composeTestRule.onNodeWithTag("supplier_manual_alloc_inv_$purId").performScrollTo().performTextInput("200")
    composeTestRule.onNodeWithTag("supplier_apply_advance_btn").performScrollTo().assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 5000) {
      ShadowLooper.idleMainLooper()
      runBlocking { db.purchaseInvoiceDao().getById(purId)?.paymentStatus == PaymentStatus.PAID }
    }
    assertEquals(30_000L, runBlocking { subledgerRepo.getAvailableAdvancePaiseSync(PartyType.SUPPLIER, supId) })
  }
}
