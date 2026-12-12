package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.CreditDebitNoteEntity
import com.example.data.local.entity.SalesInvoiceEntity
import com.example.data.local.entity.SalesInvoiceItemEntity
import com.example.data.repository.AuditRepository
import com.example.data.repository.CreditDebitNoteRepository
import com.example.data.repository.CustomerRepository
import com.example.data.repository.InventoryRepository
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.RefundRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.repository.UnresolvedStockAdjustmentPolicyException
import com.example.data.repository.toDomain
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.model.AdvanceReversalStrategy
import com.example.domain.model.AuditOperationType
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.CreditDebitNoteType
import com.example.domain.model.Customer
import com.example.domain.model.DiscountType
import com.example.domain.model.InvoiceCancellationPaymentMode
import com.example.domain.model.InvoiceStatus
import com.example.domain.model.NoteStatus
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PaymentStatus
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.RefundExecutionStatus
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import com.example.ui.screens.EditPurchaseInvoiceDialog
import com.example.ui.screens.EditSalesInvoiceDialog
import com.example.ui.screens.PurchaseReturnDialog
import com.example.ui.screens.SalesReturnDialog
import com.example.ui.screens.StockAdjustmentDialog
import com.example.ui.theme.IceTrackTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class Phase2DLifecycleReturnsIntegrationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: IceTrackDatabase
  private lateinit var productRepo: ProductRepository
  private lateinit var supplierRepo: SupplierRepository
  private lateinit var customerRepo: CustomerRepository
  private lateinit var inventoryRepo: InventoryRepository
  private lateinit var purchaseRepo: PurchaseRepository
  private lateinit var salesRepo: SalesRepository
  private lateinit var lifecycleRepo: InvoiceLifecycleRepository
  private lateinit var returnRepo: ReturnRepository
  private lateinit var noteRepo: CreditDebitNoteRepository
  private lateinit var refundRepo: RefundRepository
  private lateinit var subledgerRepo: SubledgerRepository
  private lateinit var auditRepo: AuditRepository

  private val dayMs = 86_400_000L

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    productRepo = ProductRepository(db)
    supplierRepo = SupplierRepository(db)
    customerRepo = CustomerRepository(db)
    inventoryRepo = InventoryRepository(db)
    purchaseRepo = PurchaseRepository(db)
    salesRepo = SalesRepository(db)
    lifecycleRepo = InvoiceLifecycleRepository(db)
    returnRepo = ReturnRepository(db)
    noteRepo = CreditDebitNoteRepository(db)
    refundRepo = RefundRepository(db)
    subledgerRepo = SubledgerRepository(db)
    auditRepo = AuditRepository(db)
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun seedCore(
    now: Long = System.currentTimeMillis(),
    piecesPerBox: Int = 10,
    boxesPerCarton: Int = 4
  ): Triple<Long, Long, Long> {
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Choco Cone",
        sku = "CC-01",
        category = "Cones",
        defaultPurchasePricePaise = 1000L,
        defaultSellingPricePaise = 1500L,
        defaultPurchasePricePerBoxPaise = 9500L,
        defaultSellingPricePerBoxPaise = 13000L,
        minStockLevelPieces = 5
      ),
      piecesPerBox = piecesPerBox,
      boxesPerCarton = boxesPerCarton
    )
    val supId = supplierRepo.saveSupplier(
      Supplier(
        name = "Snow Suppliers",
        contactPerson = "Mani",
        phoneNumber = "9847000222",
        address = "Kochi",
        openingBalancePaise = 0L,
        openingBalanceDate = now
      )
    )
    val custId = customerRepo.saveCustomer(
      Customer(
        shopName = "Frozen Hub",
        ownerName = "Biju",
        phoneNumber = "9847111333",
        address = "Thrissur",
        openingBalancePaise = 0L,
        openingBalanceDate = now,
        creditLimitPaise = 0L,
        paymentTermsDays = 7
      )
    )
    return Triple(prodId, supId, custId)
  }

  @Test
  fun editSalesInvoice_preservesHistoricalPackSnapshotAndBoxRateAfterMasterMutation_andBlocksLegacyMissingPack() = runBlocking {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId) = seedCore(now = now, piecesPerBox = 10, boxesPerCarton = 4)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-2D-HIST-1",
      invoiceDate = now - 2 * dayMs,
      dueDate = now + 5 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-HIST",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 100,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 100_000L
        )
      ),
      paidAmountPaise = 100_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Initial batch"
    )

    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-2D-HIST-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(
        SalesRepository.RequestedSaleLine(
          productId = prodId,
          quantityPieces = 20, // 2 boxes * 10 pcs/box
          unitPricePaise = 1300L,
          unitType = UnitType.BOX,
          unitQuantity = 2,
          unitRatePaise = 13_000L, // Rs 130 / box
          isLogicalUnitRateExplicit = true
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Box sale",
      allowCreditLimitOverride = true
    )

    // Mutate master product price AND master packaging (10 -> 15 pcs/box) AFTER invoice creation
    productRepo.saveProductWithUnit(
      product = db.productDao().getProductSync(prodId)!!.toDomain().copy(
        defaultSellingPricePaise = 2500L,
        defaultSellingPricePerBoxPaise = 36_000L
      ),
      piecesPerBox = 15,
      boxesPerCarton = 6
    )

    // Edit sale from 2 boxes -> 3 boxes while preserving original historical pack snapshot (10 pcs/box) & rate (₹130/box)
    val detailBefore = lifecycleRepo.getSalesInvoiceDetail(saleId)!!
    val origItem = detailBefore.items.single()
    assertEquals(10, origItem.piecesPerBoxSnapshot)
    assertEquals(13_000L, origItem.logicalUnitRatePaise)

    lifecycleRepo.editSalesInvoice(
      InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = saleId,
        expectedRevisionVersion = detailBefore.invoice.revisionVersion,
        customerId = custId,
        partyNameSnapshot = detailBefore.invoice.partyNameSnapshot,
        partyPhoneSnapshot = detailBefore.invoice.partyPhoneSnapshot,
        partyAddressSnapshot = detailBefore.invoice.partyAddressSnapshot,
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Updated to 3 boxes",
        lines = listOf(
          InvoiceLifecycleRepository.EditSalesLineRequest(
            productId = prodId,
            productNameSnapshot = origItem.productNameSnapshot,
            quantityPieces = 3 * origItem.piecesPerBoxSnapshot!!,
            unitPricePaise = 1300L,
            unitType = UnitType.BOX,
            unitQuantity = 3,
            unitRatePaise = 13_000L,
            isLogicalUnitRateExplicit = true,
            piecesPerBoxSnapshot = origItem.piecesPerBoxSnapshot,
            boxesPerCartonSnapshot = origItem.boxesPerCartonSnapshot,
            packSizeProvenance = origItem.packSizeProvenance
          )
        ),
        allowCreditLimitOverride = true,
        reason = "Customer increased order to 3 boxes"
      )
    )

    val detailAfter = lifecycleRepo.getSalesInvoiceDetail(saleId)!!
    assertEquals(2, detailAfter.invoice.revisionVersion)
    assertEquals(39_000L, detailAfter.invoice.totalAmountPaise)
    assertEquals(30, detailAfter.items.single().quantityPieces)
    assertEquals(10, detailAfter.items.single().piecesPerBoxSnapshot)
    assertEquals(70, db.productBatchDao().getActiveBatchesForProductSync(prodId).single().currentQuantityPieces)
    // Immutable baseline remains anchored at original ₹260
    val baseline = db.financialInvoiceBaselineDao().getByInvoiceSync("SALES", saleId)!!
    assertEquals(26_000L, baseline.originalTotalAmountPaise)

    // Verify UNAVAILABLE_LEGACY missing pack snapshot fails explicitly instead of fabricating ratios
    val legacyInvoiceId = db.salesInvoiceDao().insert(
      SalesInvoiceEntity(
        invoiceNumber = "INV-LEGACY-001",
        customerId = custId,
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        totalAmountPaise = 13_000L,
        paidAmountPaise = 0L,
        paymentStatus = PaymentStatus.UNPAID,
        subtotalPaise = 13_000L,
        revisionVersion = 1,
        originalTotalAmountPaise = 13_000L,
        originalInvoiceDate = now
      )
    )
    db.salesInvoiceItemDao().insertAll(
      listOf(
        SalesInvoiceItemEntity(
          salesInvoiceId = legacyInvoiceId,
          productId = prodId,
          batchId = db.productBatchDao().getActiveBatchesForProductSync(prodId).single().id,
          quantityPieces = 10,
          unitPricePaise = 1300L,
          lineTotalPaise = 13_000L,
          productNameSnapshot = "Choco Cone",
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 13_000L,
          logicalUnitType = UnitType.BOX,
          logicalUnitQuantity = 1,
          logicalUnitRatePaise = 13_000L,
          piecesPerBoxSnapshot = null,
          boxesPerCartonSnapshot = null,
          packSizeProvenance = PackSizeProvenance.UNAVAILABLE_LEGACY
        )
      )
    )
    try {
      lifecycleRepo.editSalesInvoice(
        InvoiceLifecycleRepository.EditSalesInvoiceRequest(
          invoiceId = legacyInvoiceId,
          expectedRevisionVersion = 1,
          customerId = custId,
          partyNameSnapshot = "Frozen Hub",
          partyPhoneSnapshot = "",
          partyAddressSnapshot = "",
          invoiceDate = now,
          dueDate = now + 7 * dayMs,
          discountType = DiscountType.NONE,
          discountValueRaw = 0L,
          additionalChargesPaise = 0L,
          paymentMethod = PaymentMethod.CASH,
          notes = "Attempt legacy box edit",
          lines = listOf(
            InvoiceLifecycleRepository.EditSalesLineRequest(
              productId = prodId,
              quantityPieces = 20,
              unitPricePaise = 1300L,
              unitType = UnitType.BOX,
              unitQuantity = 2,
              unitRatePaise = 13_000L,
              isLogicalUnitRateExplicit = true,
              packSizeProvenance = PackSizeProvenance.UNAVAILABLE_LEGACY
            )
          ),
          allowCreditLimitOverride = true,
          reason = "Legacy edit"
        )
      )
      fail("Expected UNAVAILABLE_LEGACY edit without snapshot to be rejected")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("unavailable", ignoreCase = true))
    }
  }

  @Test
  fun editPurchaseInvoice_supportsBoxRatesSeparatedChargesConsumedFloorAndOptionB() = runBlocking {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId) = seedCore(now = now, piecesPerBox = 10, boxesPerCarton = 4)

    // 2 boxes @ ₹100/box = ₹200 merchandise + ₹20 capitalized freight + ₹15 non-inventory = ₹235 total
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-2D-OPTB-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-OPTB",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 20_000L,
          unitType = UnitType.BOX,
          unitQuantity = 2,
          unitRatePaise = 10_000L
        )
      ),
      capitalizedAcquisitionChargesPaise = 2_000L,
      nonInventoryChargesPaise = 1_500L,
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Box purchase"
    )
    // Consume 5 pcs via sale -> COGS = 5 * 22000 / 20 = ₹55 (5500 paise)
    salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-2D-CONSUME-1",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 5, 1500L)),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Consume 5 pcs",
      allowCreditLimitOverride = true
    )

    val detail1 = lifecycleRepo.getPurchaseInvoiceDetail(purId)!!
    val item1 = detail1.items.single()
    assertEquals(22_000L, item1.effectiveLandedTotalCostPaise)

    // 1) Guard: cannot reduce qty below consumed 5 pcs (or below 1 box = 10 if still box, try 0) or reduce landed cost below ₹55 consumed COGS
    try {
      lifecycleRepo.editPurchaseInvoice(
        InvoiceLifecycleRepository.EditPurchaseInvoiceRequest(
          invoiceId = purId,
          expectedRevisionVersion = detail1.invoice.revisionVersion,
          supplierId = supId,
          partyNameSnapshot = detail1.invoice.partyNameSnapshot,
          partyPhoneSnapshot = "",
          partyAddressSnapshot = "",
          invoiceDate = now,
          dueDate = now + 7 * dayMs,
          discountType = DiscountType.NONE,
          discountValueRaw = 0L,
          additionalChargesPaise = 0L,
          capitalizedAcquisitionChargesPaise = 0L,
          nonInventoryChargesPaise = 0L,
          paymentMethod = PaymentMethod.CASH,
          notes = "Zero rate attempt below consumed COGS",
          lines = listOf(
            InvoiceLifecycleRepository.EditPurchaseLineRequest(
              productId = prodId,
              batchNumber = "B-OPTB",
              expiryDate = item1.expiryDate,
              quantityPieces = 20,
              costPerPiecePaise = 100L,
              unitType = UnitType.BOX,
              unitQuantity = 2,
              unitRatePaise = 1_000L, // ₹20 total < ₹55 already consumed!
              piecesPerBoxSnapshot = 10,
              packSizeProvenance = PackSizeProvenance.EXACT_V6
            )
          ),
          reason = "Invalid cost reduction"
        )
      )
      fail("Expected reduction of effective landed cost below consumed COGS to fail")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("already consumed"))
    }

    // 2) Valid edit increasing box rate & adjusting separated charges
    lifecycleRepo.editPurchaseInvoice(
      InvoiceLifecycleRepository.EditPurchaseInvoiceRequest(
        invoiceId = purId,
        expectedRevisionVersion = detail1.invoice.revisionVersion,
        supplierId = supId,
        partyNameSnapshot = detail1.invoice.partyNameSnapshot,
        partyPhoneSnapshot = "",
        partyAddressSnapshot = "",
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 4_500L,
        capitalizedAcquisitionChargesPaise = 3_000L,
        nonInventoryChargesPaise = 1_500L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Updated box rate + freight",
        lines = listOf(
          InvoiceLifecycleRepository.EditPurchaseLineRequest(
            productId = prodId,
            batchNumber = "B-OPTB",
            expiryDate = item1.expiryDate,
            quantityPieces = 30, // 3 boxes
            costPerPiecePaise = 1100L,
            unitType = UnitType.BOX,
            unitQuantity = 3,
            unitRatePaise = 11_000L, // 3 * ₹110 = ₹330
            piecesPerBoxSnapshot = 10,
            packSizeProvenance = PackSizeProvenance.EXACT_V6
          )
        ),
        reason = "Updated box invoice rate & qty"
      )
    )
    val detail2 = lifecycleRepo.getPurchaseInvoiceDetail(purId)!!
    assertEquals(37_500L, detail2.invoice.totalAmountPaise) // 33,000 + 3,000 + 1,500
    assertEquals(36_000L, detail2.items.single().effectiveLandedTotalCostPaise)
    val batchAfter = db.productBatchDao().getActiveBatchesForProductSync(prodId).single()
    assertEquals(25, batchAfter.currentQuantityPieces) // 30 - 5 consumed
    assertEquals(36_000L - 5_500L, batchAfter.remainingTotalCostPaise) // Conserved exactly!

    // 3) Option B Zero-Value Purchase Freight Reclassification during edit on an unconsumed zero-value purchase
    val zeroPurId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-2D-ZERO-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-FREE",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 10,
          costPerPiecePaise = 500L,
          lineTotalPaise = 5_000L
        )
      ),
      capitalizedAcquisitionChargesPaise = 1_000L,
      nonInventoryChargesPaise = 0L,
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Will convert to free sample + freight"
    )
    val zeroDetailBefore = lifecycleRepo.getPurchaseInvoiceDetail(zeroPurId)!!
    lifecycleRepo.editPurchaseInvoice(
      InvoiceLifecycleRepository.EditPurchaseInvoiceRequest(
        invoiceId = zeroPurId,
        expectedRevisionVersion = zeroDetailBefore.invoice.revisionVersion,
        supplierId = supId,
        partyNameSnapshot = zeroDetailBefore.invoice.partyNameSnapshot,
        partyPhoneSnapshot = "",
        partyAddressSnapshot = "",
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 2_000L,
        capitalizedAcquisitionChargesPaise = 2_000L,
        nonInventoryChargesPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Free goods with freight",
        lines = listOf(
          InvoiceLifecycleRepository.EditPurchaseLineRequest(
            productId = prodId,
            batchNumber = "B-FREE",
            expiryDate = zeroDetailBefore.items.single().expiryDate,
            quantityPieces = 10,
            costPerPiecePaise = 0L,
            unitType = UnitType.PIECE,
            unitQuantity = 10,
            unitRatePaise = 0L
          )
        ),
        reason = "Supplier made goods free of charge; freight billed separately"
      )
    )
    val zeroDetailAfter = lifecycleRepo.getPurchaseInvoiceDetail(zeroPurId)!!
    assertEquals(ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE, zeroDetailAfter.invoice.chargeClassificationProvenance)
    assertEquals(0L, zeroDetailAfter.invoice.capitalizedAcquisitionChargesPaise)
    assertEquals(2_000L, zeroDetailAfter.invoice.nonInventoryChargesPaise)
    assertEquals(0L, zeroDetailAfter.items.single().effectiveLandedTotalCostPaise)
    assertTrue(
      zeroDetailAfter.auditLogs.any { it.operationType == AuditOperationType.FINANCIAL_ADJUSTMENT && it.reason.contains("Option B") }
    )
  }

  @Test
  fun lifecycleGuards_blockEditAndCancelWhenReturnsOrActiveNotesExist_andNeverReuseCancelledNumbers() = runBlocking {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId) = seedCore(now = now)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = purchaseRepo.generateNextInvoiceNumber(now),
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-GUARD",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 40,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 40_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )

    val sale1Id = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = salesRepo.generateNextInvoiceNumber(now),
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 1500L)),
      paidAmountPaise = 5000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "",
      allowCreditLimitOverride = true
    )
    val sale1Num = db.salesInvoiceDao().getById(sale1Id)!!.invoiceNumber

    // Cancel without ALLOW_ADVANCE blocked by payments -> then cancel with CONVERT_TO_ADVANCE
    try {
      lifecycleRepo.cancelSalesInvoice(sale1Id, "Mistake", InvoiceCancellationPaymentMode.BLOCK_IF_PAYMENTS_EXIST)
      fail("Expected BLOCK_IF_PAYMENTS_EXIST to fail")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("active payment allocations"))
    }
    lifecycleRepo.cancelSalesInvoice(sale1Id, "Convert to advance", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE)
    assertEquals(InvoiceStatus.CANCELLED, db.salesInvoiceDao().getById(sale1Id)!!.invoiceStatus)

    // Create another sale -> number must NOT reuse cancelled invoice's number
    val sale2Id = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = salesRepo.generateNextInvoiceNumber(now + 1000L),
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 1500L)),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "",
      allowCreditLimitOverride = true
    )
    val sale2Num = db.salesInvoiceDao().getById(sale2Id)!!.invoiceNumber
    assertTrue("Cancelled number must never be reused", sale2Num != sale1Num)

    // Issue linked active Credit Note on sale2 -> both edit & cancel must be blocked!
    val noteId = noteRepo.createNote(
      noteType = CreditDebitNoteType.CREDIT_NOTE,
      partyType = PartyType.CUSTOMER,
      partyId = custId,
      amountPaise = 1000L,
      linkedInvoiceId = sale2Id,
      reason = "Price allowance",
      applyToDues = false
    )
    assertNotNull(noteId)
    val sale2Detail = lifecycleRepo.getSalesInvoiceDetail(sale2Id)!!
    try {
      lifecycleRepo.editSalesInvoice(
        InvoiceLifecycleRepository.EditSalesInvoiceRequest(
          invoiceId = sale2Id,
          expectedRevisionVersion = 1,
          customerId = custId,
          partyNameSnapshot = sale2Detail.invoice.partyNameSnapshot,
          partyPhoneSnapshot = "",
          partyAddressSnapshot = "",
          invoiceDate = now,
          dueDate = now + 7 * dayMs,
          discountType = DiscountType.NONE,
          discountValueRaw = 0L,
          additionalChargesPaise = 0L,
          paymentMethod = PaymentMethod.CASH,
          notes = "",
          lines = listOf(InvoiceLifecycleRepository.EditSalesLineRequest(prodId, quantityPieces = 8, unitPricePaise = 1500L)),
          allowCreditLimitOverride = true,
          reason = "Blocked edit"
        )
      )
      fail("Expected editSalesInvoice to fail while non-cancelled linked note exists")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("credit/debit note"))
    }
    try {
      lifecycleRepo.cancelSalesInvoice(sale2Id, "Cancel blocked", InvoiceCancellationPaymentMode.CONVERT_TO_ADVANCE)
      fail("Expected cancelSalesInvoice to fail while non-cancelled linked note exists")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("credit/debit note"))
    }
  }

  @Test
  fun salesReturns_discountAdjustedRepeatedPartialIndivisibleMixedConditionsAndChargesExcluded() = runBlocking {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId) = seedCore(now = now, piecesPerBox = 12, boxesPerCarton = 2)

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-2D-RET-1",
      invoiceDate = now - dayMs,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-RET",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 50,
          costPerPiecePaise = 6000L, // ₹60/pc
          lineTotalPaise = 300_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )

    // Case A: 10 pcs @ ₹100 = ₹1000, invoice flat discount ₹100, extra charge ₹50 -> Total ₹950, Net refundable line = ₹900
    val saleAId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-2D-RETA-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 10_000L)),
      discountType = DiscountType.FLAT,
      discountValueRaw = 10_000L,
      additionalChargesPaise = 5_000L,
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Discount + Extra charge",
      allowCreditLimitOverride = true
    )
    val itemA = lifecycleRepo.getSalesInvoiceDetail(saleAId)!!.items.single()
    assertEquals(90_000L, itemA.netRefundableLineTotalPaise)

    val ret1 = returnRepo.createSalesReturn(
      salesInvoiceId = saleAId,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(itemA.id, 2, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "2 pcs extra"
    )
    assertEquals(18_000L, db.salesReturnDao().getByIdSync(ret1)!!.totalReturnAmountPaise)

    val ret2 = returnRepo.createSalesReturn(
      salesInvoiceId = saleAId,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(itemA.id, 3, ReturnCondition.DAMAGED)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "3 pcs melted"
    )
    assertEquals(27_000L, db.salesReturnDao().getByIdSync(ret2)!!.totalReturnAmountPaise)

    val ret3 = returnRepo.createSalesReturn(
      salesInvoiceId = saleAId,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(itemA.id, 5, ReturnCondition.EXPIRED)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Remaining 5 pcs expired"
    )
    assertEquals(45_000L, db.salesReturnDao().getByIdSync(ret3)!!.totalReturnAmountPaise)

    val detailAfterAll = lifecycleRepo.getSalesInvoiceDetail(saleAId)!!
    val updatedItemA = detailAfterAll.items.single()
    assertEquals(10, detailAfterAll.returnedQtyByInvoiceItemId[itemA.id])
    // Exact sum = ₹900; ₹50 extra charge was NEVER auto-refunded!
    assertEquals(90_000L, updatedItemA.returnedCreditAmountPaise)
    assertEquals(60_000L, updatedItemA.returnedTotalCogsConsumedPaise)
    assertEquals(12_000L, updatedItemA.returnedSaleableCogsRestoredPaise) // 2 pcs * 6000
    assertEquals(48_000L, updatedItemA.returnedNonSaleableCogsPaise) // 8 pcs * 6000
    assertEquals(42, db.productBatchDao().getActiveBatchesForProductSync(prodId).single().currentQuantityPieces) // 50 - 10 + 2

    // Over-return guard
    try {
      returnRepo.createSalesReturn(
        salesInvoiceId = saleAId,
        requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(itemA.id, 1, ReturnCondition.RESELLABLE)),
        settlementType = ReturnSettlementType.CREDIT_NOTE,
        reason = "Over return"
      )
      fail("Expected over-return to fail")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("remaining returnable"))
    }

    // Case B: Indivisible Box (12 pcs @ ₹130 = 13,000 paise) -> 5 pcs then 7 pcs = exact 13,000 paise
    val saleBId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-2D-RETB-1",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(
        SalesRepository.RequestedSaleLine(
          productId = prodId,
          quantityPieces = 12,
          unitPricePaise = 1083L,
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 13_000L,
          isLogicalUnitRateExplicit = true
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Indivisible box",
      allowCreditLimitOverride = true
    )
    val itemB = lifecycleRepo.getSalesInvoiceDetail(saleBId)!!.items.single()
    val rB1 = returnRepo.createSalesReturn(
      salesInvoiceId = saleBId,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(itemB.id, 5, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Part 1"
    )
    val rB2 = returnRepo.createSalesReturn(
      salesInvoiceId = saleBId,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(itemB.id, 7, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "Part 2"
    )
    assertEquals(5416L, db.salesReturnDao().getByIdSync(rB1)!!.totalReturnAmountPaise)
    assertEquals(7584L, db.salesReturnDao().getByIdSync(rB2)!!.totalReturnAmountPaise)
    assertEquals(13_000L, lifecycleRepo.getSalesInvoiceDetail(saleBId)!!.items.single().returnedCreditAmountPaise)
  }

  @Test
  fun purchaseReturns_refundPayoutPaymentReversalStockPolicyAndFullV6BackupRoundTrip() = runBlocking {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId) = seedCore(now = now)

    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-2D-PR-1",
      invoiceDate = now - 3 * dayMs,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-PR",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 20_000L
        )
      ),
      capitalizedAcquisitionChargesPaise = 2_000L, // effective landed = ₹220 (1100/pc)
      nonInventoryChargesPaise = 1_000L,           // excluded from landed return!
      paidAmountPaise = 23_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )
    val purDetail = lifecycleRepo.getPurchaseInvoiceDetail(purId)!!
    val purItem = purDetail.items.single()
    val batchId = db.productBatchDao().getActiveBatchesForProductSync(prodId).single().id

    // Purchase return 5 pcs -> 5 * 22000 / 20 = ₹55 (5500 paise)
    val pRetId = returnRepo.createPurchaseReturn(
      purchaseInvoiceId = purId,
      requestedLines = listOf(ReturnRepository.RequestedPurchaseReturnLine(purItem.id, 5, ReturnCondition.DAMAGED)),
      settlementType = ReturnSettlementType.DEBIT_NOTE,
      reason = "Damaged in transit"
    )
    assertEquals(5_500L, db.purchaseReturnDao().getByIdSync(pRetId)!!.totalReturnAmountPaise)
    val batchAfterPR = db.productBatchDao().getById(batchId)!!
    assertEquals(15, batchAfterPR.currentQuantityPieces)
    assertEquals(16_500L, batchAfterPR.remainingTotalCostPaise)

    // Stock adjustment policy: unbacked +1 blocked, manual -3 -> restorable pool = 3 -> +2 restores 2 (pool = 1)
    try {
      inventoryRepo.adjustStock(batchId, +1, "Unbacked addition")
      fail("Expected UnresolvedStockAdjustmentPolicyException")
    } catch (_: UnresolvedStockAdjustmentPolicyException) {
      // expected
    }
    inventoryRepo.adjustStock(batchId, -3, "Physical count shrinkage")
    assertEquals(3, inventoryRepo.getRestorableManualRemovalPiecesSync(batchId))
    inventoryRepo.adjustStock(batchId, +2, "Found 2 missing pcs")
    assertEquals(1, inventoryRepo.getRestorableManualRemovalPiecesSync(batchId))
    assertEquals(14, db.productBatchDao().getById(batchId)!!.currentQuantityPieces)

    // Sales invoice + overpayment edit -> execute refund payout + payment reversal strategy
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-2D-PAY-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 1500L)), // ₹150
      paidAmountPaise = 15_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "",
      allowCreditLimitOverride = true
    )
    val saleDetail = lifecycleRepo.getSalesInvoiceDetail(saleId)!!
    lifecycleRepo.editSalesInvoice(
      InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = saleId,
        expectedRevisionVersion = saleDetail.invoice.revisionVersion,
        customerId = custId,
        partyNameSnapshot = saleDetail.invoice.partyNameSnapshot,
        partyPhoneSnapshot = "",
        partyAddressSnapshot = "",
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Reduced to 6 pcs",
        lines = listOf(InvoiceLifecycleRepository.EditSalesLineRequest(prodId, quantityPieces = 6, unitPricePaise = 1500L)), // ₹90 -> excess ₹60
        requestedAdvanceRetentionPaise = 2_000L, // ₹20 advance, ₹40 refund liability
        refundPaymentMethod = PaymentMethod.UPI,
        allowCreditLimitOverride = true,
        reason = "Qty reduced"
      )
    )
    val pendingRefund = db.refundRecordDao().getAllSync().single()
    assertEquals(4_000L, pendingRefund.amountPaise)
    assertEquals(RefundExecutionStatus.RECORDED_PENDING_PAYOUT, pendingRefund.executionStatus)
    refundRepo.executeRefundPayout(
      refundRecordId = pendingRefund.id,
      paymentMethod = PaymentMethod.UPI,
      referenceNumber = "UTR-2D-01",
      reason = "Paid back via UPI",
      idempotencyKey = "idem-refund-payout-1"
    )
    assertEquals(RefundExecutionStatus.PAYOUT_EXECUTED, db.refundRecordDao().getByIdSync(pendingRefund.id)!!.executionStatus)

    // Full V6 Backup & Restore round-trip
    val backupJson = BackupRestoreService.exportDatabaseFromDatabase(db)
    val validation = BackupRestoreService.validateBackupJson(backupJson)
    assertTrue(validation.isValid)
    assertEquals(6, validation.schemaVersion)
    assertTrue(validation.returnCount >= 1)
    assertTrue(validation.noteCount >= 1)
    assertTrue(validation.refundCount >= 1)
    assertTrue(validation.operationCount >= 1)

    val db2 = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      BackupRestoreService.restoreDatabaseFromJson(db2, backupJson, "Verify 2D V6 restore")
      val restoredSale = InvoiceLifecycleRepository(db2).getSalesInvoiceDetail(saleId)!!
      val restoredPur = InvoiceLifecycleRepository(db2).getPurchaseInvoiceDetail(purId)!!
      assertEquals(6, restoredSale.items.single().quantityPieces)
      assertEquals(1, restoredSale.refunds.size)
      assertEquals(RefundExecutionStatus.PAYOUT_EXECUTED, restoredSale.refunds.single().executionStatus)
      assertEquals(5, restoredPur.returnedQtyByInvoiceItemId[purItem.id])
      assertEquals(1_000L, restoredPur.invoice.nonInventoryChargesPaise)
    } finally {
      db2.close()
    }
  }

  @Test
  fun paymentReversal_enforcesBlockIfConsumedVsCascadeUnapply() = runBlocking {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId) = seedCore(now = now)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-2D-REV-1",
      invoiceDate = now - dayMs,
      dueDate = now + 7 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B-PAY", expiryDate = now + 60 * dayMs, quantityPieces = 20, costPerPiecePaise = 1000L, lineTotalPaise = 20_000L)),
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = ""
    )
    // Record advance payment of ₹200 -> consumes ₹100 into a ₹100 invoice
    val payId = salesRepo.recordCustomerPayment(
      customerId = custId,
      amountPaise = 20_000L,
      paymentDate = now,
      paymentMethod = PaymentMethod.CASH,
      notes = "Advance",
      operationRef = "REC-1"
    )
    val revSaleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-2D-REV-1",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 1000L)), // ₹100
      paidAmountPaise = 0L,
      paymentMethod = PaymentMethod.CASH,
      notes = "Use ₹100 advance",
      applyAvailableAdvance = true,
      allowCreditLimitOverride = true
    )

    try {
      subledgerRepo.reversePaymentTransaction(payId, "Wrong entry", AdvanceReversalStrategy.BLOCK_IF_CONSUMED)
      fail("Expected BLOCK_IF_CONSUMED to fail")
    } catch (expected: IllegalStateException) {
      assertTrue(expected.message!!.contains("advance", ignoreCase = true))
    }

    subledgerRepo.reversePaymentTransaction(payId, "Wrong entry - cascade", AdvanceReversalStrategy.CASCADE_UNAPPLY)
    assertTrue(db.subledgerDao().getByIdSync(payId)!!.isReversed)
    assertEquals(10_000L, lifecycleRepo.getSalesInvoiceDetail(revSaleId)!!.invoice.balanceDuePaise)
  }

  @Test
  fun phase2DUiDialogs_supportFefoBoxEditSeparatedChargesReturnsAndStockAdjustmentPolicy() {
    val now = 1_750_000_000_000L
    val (prodId, supId, custId, saleDetail, purDetail, batch) = runBlocking {
      val (pId, sId, cId) = seedCore(now = now, piecesPerBox = 10, boxesPerCarton = 4)
      val p1 = purchaseRepo.createPurchaseInvoice(
        supplierId = sId,
        invoiceNumber = "PUR-2D-UI-1",
        invoiceDate = now - 3 * dayMs,
        dueDate = now + 7 * dayMs,
        items = listOf(PurchaseInvoiceItem(productId = pId, batchNumber = "B-UI-1", expiryDate = now + 10 * dayMs, quantityPieces = 5, costPerPiecePaise = 1000L, lineTotalPaise = 5_000L)),
        paidAmountPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = ""
      )
      val p2 = purchaseRepo.createPurchaseInvoice(
        supplierId = sId,
        invoiceNumber = "PUR-2D-UI-2",
        invoiceDate = now - 2 * dayMs,
        dueDate = now + 7 * dayMs,
        items = listOf(
          PurchaseInvoiceItem(
            productId = pId,
            batchNumber = "B-UI-2",
            expiryDate = now + 30 * dayMs,
            quantityPieces = 20,
            costPerPiecePaise = 1000L,
            lineTotalPaise = 20_000L,
            unitType = UnitType.BOX,
            unitQuantity = 2,
            unitRatePaise = 10_000L
          )
        ),
        capitalizedAcquisitionChargesPaise = 1_000L,
        nonInventoryChargesPaise = 500L,
        paidAmountPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = ""
      )
      assertTrue(p1 > 0L)
      // Sell 1 box (10 pcs) spanning B-UI-1 (5 pcs) + B-UI-2 (5 pcs) -> FEFO split sharing one lineGroupId!
      val sIdOut = salesRepo.createSalesInvoice(
        customerId = cId,
        invoiceNumber = "INV-2D-UI-1",
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        requestedLines = listOf(
          SalesRepository.RequestedSaleLine(
            productId = pId,
            quantityPieces = 10,
            unitPricePaise = 1300L,
            unitType = UnitType.BOX,
            unitQuantity = 1,
            unitRatePaise = 13_000L,
            isLogicalUnitRateExplicit = true
          )
        ),
        discountType = DiscountType.FLAT,
        discountValueRaw = 1_000L,
        additionalChargesPaise = 500L,
        paidAmountPaise = 0L,
        paymentMethod = PaymentMethod.CASH,
        notes = "FEFO Box",
        allowCreditLimitOverride = true
      )
      val sd = lifecycleRepo.getSalesInvoiceDetail(sIdOut)!!
      val pd = lifecycleRepo.getPurchaseInvoiceDetail(p2)!!
      val b = db.productBatchDao().getActiveBatchesForProductSync(pId).last()
      val batchDomain = ProductBatch(
        id = b.id,
        productId = b.productId,
        batchNumber = b.batchNumber,
        purchaseInvoiceId = b.purchaseInvoiceId,
        purchaseDate = b.purchaseDate,
        expiryDate = b.expiryDate,
        initialQuantityPieces = b.initialQuantityPieces,
        currentQuantityPieces = b.currentQuantityPieces,
        purchaseCostPerPiecePaise = b.purchaseCostPerPiecePaise
      )
      Tuple6(pId, sId, cId, sd, pd, batchDomain)
    }

    var submittedSalesReq: InvoiceLifecycleRepository.EditSalesInvoiceRequest? = null
    var submittedPurReq: InvoiceLifecycleRepository.EditPurchaseInvoiceRequest? = null
    var mode by mutableStateOf(0) // 0=EditSales, 1=EditPurchase, 2=SalesReturn, 3=PurchaseReturn, 4=StockAdjust

    composeTestRule.setContent {
      IceTrackTheme {
        when (mode) {
          0 -> EditSalesInvoiceDialog(
            detail = saleDetail,
            customers = listOf(saleDetail.customer!!),
            products = emptyList(),
            isSubmitting = false,
            onGetProductUnit = { productRepo.getUnitForProductSync(it) },
            onDismiss = {},
            onSubmit = { req, _ -> submittedSalesReq = req }
          )
          1 -> EditPurchaseInvoiceDialog(
            detail = purDetail,
            suppliers = listOf(purDetail.supplier!!),
            products = emptyList(),
            isSubmitting = false,
            onGetProductUnit = { productRepo.getUnitForProductSync(it) },
            onDismiss = {},
            onSubmit = { req, _ -> submittedPurReq = req }
          )
          2 -> SalesReturnDialog(
            detail = saleDetail,
            isSubmitting = false,
            onDismiss = {},
            onSubmit = { _, _, _, _, _, _ -> }
          )
          else -> PurchaseReturnDialog(
            detail = purDetail,
            isSubmitting = false,
            onDismiss = {},
            onSubmit = { _, _, _, _, _, _ -> }
          )
        }
      }
    }

    // 0: FEFO multi-batch Box sale renders as 1 logical line card & preserves historical snapshot on submit
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("edit_sales_line_card_0").assertIsDisplayed()
    composeTestRule.onNodeWithTag("sales_edit_reason_input").performScrollTo().performTextInput("Adjust FEFO box qty")
    composeTestRule.onNodeWithTag("confirm_edit_sales_btn").performClick()
    composeTestRule.waitForIdle()
    assertNotNull(submittedSalesReq)
    assertEquals(1, submittedSalesReq!!.lines.size)
    assertEquals(UnitType.BOX, submittedSalesReq!!.lines.single().unitType)
    assertEquals(10, submittedSalesReq!!.lines.single().piecesPerBoxSnapshot)

    // 1: Purchase edit exposes separated Cap & Non-Inventory charges and Option B preview on ₹0 rate
    mode = 1
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("edit_purchase_cap_charges_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("edit_purchase_non_inv_charges_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("edit_purchase_rate_0").performTextReplacement("0")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("edit_purchase_option_b_banner").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("purchase_edit_reason_input").performScrollTo().performTextInput("Free sample")
    composeTestRule.onNodeWithTag("confirm_edit_purchase_btn").performClick()
    composeTestRule.waitForIdle()
    assertNotNull(submittedPurReq)
    assertEquals(1000L, submittedPurReq!!.capitalizedAcquisitionChargesPaise)
    assertEquals(500L, submittedPurReq!!.nonInventoryChargesPaise)

    // 2: SalesReturnDialog shows extra-charges exclusion notice + discount-adjusted credit preview
    mode = 2
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_return_charges_notice").assertIsDisplayed()
    val firstSaleItemId = saleDetail.items.first().id
    composeTestRule.onNodeWithTag("sales_return_qty_$firstSaleItemId").performTextInput("2")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("sales_return_preview_total").performScrollTo().assertIsDisplayed()

    // 3: PurchaseReturnDialog shows non-inventory notice + landed credit preview
    mode = 3
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("purchase_return_non_inv_notice").assertIsDisplayed()
    val purItemId = purDetail.items.single().id
    composeTestRule.onNodeWithTag("purchase_return_qty_$purItemId").performTextInput("2")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("purchase_return_preview_total").performScrollTo().assertIsDisplayed()
    assertNotNull(batch)
  }

  @Test
  fun stockAdjustmentDialog_displaysRestorablePoolAndUnbackedPolicyBanner() {
    val now = 1_750_000_000_000L
    val sampleBatch = ProductBatch(
      id = 10L,
      productId = 1L,
      batchNumber = "B-UI-ADJ",
      purchaseInvoiceId = 1L,
      purchaseDate = now - 5 * dayMs,
      expiryDate = now + 30 * dayMs,
      initialQuantityPieces = 20,
      currentQuantityPieces = 15,
      purchaseCostPerPiecePaise = 1000L
    )
    var poolSize by mutableStateOf(0)
    composeTestRule.setContent {
      IceTrackTheme {
        StockAdjustmentDialog(
          batch = sampleBatch,
          restorableManualRemovalPieces = poolSize,
          isAdjusting = false,
          onDismiss = {},
          onConfirm = { _, _, _ -> }
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("stock_adjust_add_btn").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("stock_adjustment_policy_banner").assertIsDisplayed()
    composeTestRule.onNodeWithText("Restorable manual-removal pool: 0 pcs").assertIsDisplayed()

    poolSize = 3
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Restorable manual-removal pool: 3 pcs").assertIsDisplayed()
    composeTestRule.onNodeWithText(
      "Up to 3 pcs of prior manual reductions can be restored at historical cost."
    ).assertIsDisplayed()
  }

  private data class Tuple6<A, B, C, D, E, F>(
    val a: A,
    val b: B,
    val c: C,
    val d: D,
    val e: E,
    val f: F
  )
}
