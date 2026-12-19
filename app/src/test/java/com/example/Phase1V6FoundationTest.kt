package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.local.DatabaseIntegrityManager
import com.example.data.local.DatabaseMigrations
import com.example.data.local.IceTrackDatabase
import com.example.data.local.PreMigrationRecoveryManager
import com.example.data.sync.IceTrackSyncDatabase
import com.example.data.sync.SyncRecordStateEntity
import com.example.data.local.entity.ExpenseEntity
import com.example.data.local.entity.FinancialAdjustmentEventEntity
import com.example.data.local.entity.FinancialInvoiceBaselineEntity
import com.example.data.repository.CustomerRepository
import com.example.data.repository.FinancialIdempotencyService
import com.example.data.repository.IdempotencyCheckResult
import com.example.data.repository.IdempotencyPayloadConflictException
import com.example.data.repository.InvoiceLifecycleRepository
import com.example.data.repository.ProductRepository
import com.example.data.repository.PurchaseRepository
import com.example.data.repository.ReturnRepository
import com.example.data.repository.SalesRepository
import com.example.data.repository.SubledgerRepository
import com.example.data.repository.SupplierRepository
import com.example.data.repository.toDomain
import com.example.data.sync.CloudSyncSafetyGate
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.CostAllocationEngine
import com.example.domain.engine.PricingResolutionEngine
import com.example.domain.engine.PurchaseLineAllocationInput
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.engine.SyncStatus
import com.example.domain.engine.UnitConversionEngine
import com.example.domain.model.ChargeClassificationProvenance
import com.example.domain.model.CostProvenance
import com.example.domain.model.Customer
import com.example.domain.model.CustomerProductPrice
import com.example.domain.model.DiscountType
import com.example.domain.model.Expense
import com.example.domain.model.ExpenseCategory
import com.example.domain.model.FinancialAdjustmentEvent
import com.example.domain.model.FinancialAdjustmentEventType
import com.example.domain.model.FinancialInvoiceBaseline
import com.example.domain.model.FinancialOperationScope
import com.example.domain.model.PackSizeProvenance
import com.example.domain.model.PartyType
import com.example.domain.model.PaymentMethod
import com.example.domain.model.PricingSourceKind
import com.example.domain.model.Product
import com.example.domain.model.ProductSupplier
import com.example.domain.model.ProductUnit
import com.example.domain.model.PurchaseInvoiceItem
import com.example.domain.model.ReturnCondition
import com.example.domain.model.ReturnSettlementType
import com.example.domain.model.Supplier
import com.example.domain.model.UnitType
import com.example.service.BackupRestoreService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1V6FoundationTest {

  @get:Rule
  val migrationHelper = MigrationTestHelper(
    InstrumentationRegistry.getInstrumentation(),
    IceTrackDatabase::class.java,
    emptyList(),
    FrameworkSQLiteOpenHelperFactory()
  )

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

  // ---------------------------------------------------------------------------
  // 1 & 2. Independent Unit Pricing Engine & Unit Conversion Engine
  // ---------------------------------------------------------------------------
  @Test
  fun pricingAndUnitConversion_enforcesZeroVsNullOverridesAndDerivedCarton() {
    val unit = ProductUnit(id = 1L, productId = 10L, piecesPerBox = 12, boxesPerCarton = 4)
    assertEquals(48, UnitConversionEngine.derivePiecesPerCarton(unit.piecesPerBox, unit.boxesPerCarton))
    assertEquals(160_000L, UnitConversionEngine.deriveCartonRateFromBox(40_000L, unit.boxesPerCarton))

    // Product with explicit default box selling price (₹110 = 11000p instead of 12 * 1000p = 12000p)
    val productWithBox = Product(
      id = 10L,
      name = "Choco Cone",
      sku = "CC-10",
      category = "Cones",
      defaultPurchasePricePaise = 700L,
      defaultSellingPricePaise = 1000L,
      minStockLevelPieces = 10,
      defaultPurchasePricePerBoxPaise = 8000L,
      defaultSellingPricePerBoxPaise = 11000L
    )

    // Box uses explicit product box price; Carton derives strictly from Effective Box * boxesPerCarton
    val boxDefault = PricingResolutionEngine.resolveCustomerUnitPrice(productWithBox, unit, null, UnitType.BOX)
    assertEquals(11000L, boxDefault.ratePaise)
    assertEquals(PricingSourceKind.PRODUCT_DEFAULT_BOX, boxDefault.sourceKind)

    val cartonDefault = PricingResolutionEngine.resolveCustomerUnitPrice(productWithBox, unit, null, UnitType.CARTON)
    assertEquals(44000L, cartonDefault.ratePaise)
    assertEquals(PricingSourceKind.CARTON_DERIVED_FROM_BOX, cartonDefault.sourceKind)

    // Explicit 0L customer custom box price must NOT fall back to piece*piecesPerBox
    val zeroCustomBox = CustomerProductPrice(
      customerId = 1L,
      productId = 10L,
      customSellingPricePaise = null,
      customSellingPricePerBoxPaise = 0L
    )
    val resolvedZeroBox = PricingResolutionEngine.resolveCustomerUnitPrice(productWithBox, unit, zeroCustomBox, UnitType.BOX)
    assertEquals(0L, resolvedZeroBox.ratePaise)
    assertEquals(PricingSourceKind.CUSTOMER_BOX_OVERRIDE, resolvedZeroBox.sourceKind)

    // Null product box price & null custom box price derives from effective piece * piecesPerBox
    val productNullBox = productWithBox.copy(
      defaultPurchasePricePerBoxPaise = null,
      defaultSellingPricePerBoxPaise = null
    )
    val customPieceOnly = CustomerProductPrice(
      customerId = 1L,
      productId = 10L,
      customSellingPricePaise = 900L,
      customSellingPricePerBoxPaise = null
    )
    val derivedBox = PricingResolutionEngine.resolveCustomerUnitPrice(productNullBox, unit, customPieceOnly, UnitType.BOX)
    assertEquals(10800L, derivedBox.ratePaise)
    assertEquals(PricingSourceKind.CUSTOMER_PIECE_DERIVED_BOX, derivedBox.sourceKind)

    // Supplier Box override + derived Carton
    val supOverride = ProductSupplier(
      productId = 10L,
      supplierId = 5L,
      purchaseCostPaise = null,
      purchaseCostPerBoxPaise = 7500L
    )
    val resolvedSupBox = PricingResolutionEngine.resolveSupplierUnitCost(productNullBox, unit, supOverride, UnitType.BOX)
    assertEquals(7500L, resolvedSupBox.ratePaise)
    assertEquals(PricingSourceKind.SUPPLIER_BOX_OVERRIDE, resolvedSupBox.sourceKind)
    val resolvedSupCarton = PricingResolutionEngine.resolveSupplierUnitCost(productNullBox, unit, supOverride, UnitType.CARTON)
    assertEquals(30000L, resolvedSupCarton.ratePaise)
    assertEquals(PricingSourceKind.CARTON_DERIVED_FROM_BOX, resolvedSupCarton.sourceKind)

    // Manual override preservation
    val manual = PricingResolutionEngine.resolveRatePreservingManualOverride(
      manualOverrideRatePaise = 12345L,
      hasManualOverride = true,
      autoResolvedRatePaise = 11000L
    )
    assertNotNull(manual)
    assertEquals(12345L, manual!!.ratePaise)
    assertEquals(PricingSourceKind.MANUAL_OVERRIDE, manual.sourceKind)
    assertNull(PricingResolutionEngine.resolveRatePreservingManualOverride(null, false, 11000L))

    // Reject negative pricing
    try {
      PricingResolutionEngine.resolveCustomerUnitPrice(
        productWithBox.copy(defaultSellingPricePaise = -1L),
        unit,
        null,
        UnitType.PIECE
      )
      fail("Expected negative price to be rejected")
    } catch (_: IllegalArgumentException) {
    }
  }

  // ---------------------------------------------------------------------------
  // 3A. Exact Batch Cost Conservation (₹100 / 12 pieces sold 1 pc × 12)
  // ---------------------------------------------------------------------------
  @Test
  fun costAllocationAndFefo_conservesExactBatchCostAcrossPieceByPieceDispatches() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)

    val now = 1_710_000_000_000L
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Individually Sold Bar",
        sku = "ISB-12",
        category = "Sticks/Bars",
        defaultPurchasePricePaise = 833L,
        defaultSellingPricePaise = 1200L,
        minStockLevelPieces = 2
      ),
      piecesPerBox = 12,
      boxesPerCarton = 1
    )
    val supId = supplierRepo.saveSupplier(Supplier(name = "Sup1", contactPerson = "A", phoneNumber = "9000000001", address = "Addr"))
    val custId = customerRepo.saveCustomer(Customer(shopName = "Shop1", ownerName = "B", phoneNumber = "9000000002", address = "Addr"))

    // Purchase 12 pcs for exactly ₹100.00 (10,000 paise)
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-CONS-01",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-CONS",
          expiryDate = now + 90 * dayMs,
          quantityPieces = 12,
          costPerPiecePaise = 833L,
          lineTotalPaise = 10_000L,
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 10_000L
        )
      ),
      paidAmountPaise = 10_000L,
      paymentMethod = PaymentMethod.CASH,
      notes = "₹100 box"
    )

    val batchInitial = db.productBatchDao().getActiveBatchesForProductSync(prodId).single()
    assertEquals(10_000L, batchInitial.initialTotalPurchaseCostPaise)
    assertEquals(10_000L, batchInitial.remainingTotalCostPaise)

    // Sell 1 piece × 12 separate invoices
    for (i in 1..12) {
      salesRepo.createSalesInvoice(
        customerId = custId,
        invoiceNumber = "INV-CONS-$i",
        invoiceDate = now + i * 1000L,
        dueDate = now + 7 * dayMs,
        requestedLines = listOf(
          SalesRepository.RequestedSaleLine(
            productId = prodId,
            quantityPieces = 1,
            unitPricePaise = 1200L
          )
        ),
        paidAmountPaise = 1200L,
        paymentMethod = PaymentMethod.CASH,
        notes = "Piece $i"
      )
    }

    val batchFinal = db.productBatchDao().getById(batchInitial.id)!!
    assertEquals(0, batchFinal.currentQuantityPieces)
    assertEquals(0L, batchFinal.remainingTotalCostPaise)

    val allSalesItems = db.salesInvoiceItemDao().getAllItemsSync()
    assertEquals(12, allSalesItems.size)
    assertEquals(10_000L, allSalesItems.sumOf { it.allocatedCogsPaise })
  }

  // ---------------------------------------------------------------------------
  // 3B. Actual Landed Cost, Mixed Charges, and Zero-Value Purchase Freight Option B
  // ---------------------------------------------------------------------------
  @Test
  fun purchaseLandedCost_andZeroValueFreightOptionB_behavesStrictly() = runBlocking {
    // Pure engine check for mixed charges + pro-rata invariance
    val proRata = CostAllocationEngine.allocateProRata(10_000L, listOf(1L, 1L, 1L))
    assertEquals(10_000L, proRata.sum())
    assertEquals(listOf(3334L, 3333L, 3333L), proRata)

    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val subledgerRepo = SubledgerRepository(db)

    val now = 1_710_000_000_000L
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Promo Sample Cup",
        sku = "PSC-0",
        category = "Cups",
        defaultPurchasePricePaise = 0L,
        defaultSellingPricePaise = 500L,
        minStockLevelPieces = 1
      ),
      piecesPerBox = 10,
      boxesPerCarton = 1
    )
    val supId = supplierRepo.saveSupplier(Supplier(name = "Transport Co Sup", contactPerson = "S", phoneNumber = "9111111111", address = "Kochi"))

    // Zero-value merchandise (0L) with ₹500 freight passed in capitalizedAcquisitionChargesPaise
    val purId = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-ZERO-01",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-FREE",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 0L,
          lineTotalPaise = 0L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Free promotional stock + freight",
      capitalizedAcquisitionChargesPaise = 50_000L,
      nonInventoryChargesPaise = 0L
    )

    val invoice = db.purchaseInvoiceDao().getById(purId)!!
    assertEquals(50_000L, invoice.totalAmountPaise)
    assertEquals(0L, invoice.capitalizedAcquisitionChargesPaise)
    assertEquals(50_000L, invoice.nonInventoryChargesPaise)
    assertEquals(ChargeClassificationProvenance.RECLASSIFIED_ZERO_VALUE_EXPENSE, invoice.chargeClassificationProvenance)

    val item = db.purchaseInvoiceItemDao().getItemsForInvoiceSync(purId).single()
    assertEquals(0L, item.effectiveLandedTotalCostPaise)
    assertEquals(50_000L, item.nonInventoryExpenseReclassifiedPaise)

    val batch = db.productBatchDao().getBatchesByPurchaseInvoiceSync(purId).single()
    assertEquals(0L, batch.initialTotalPurchaseCostPaise)
    assertEquals(0L, batch.remainingTotalCostPaise)
    assertEquals(0L, batch.purchaseCostPerPiecePaise)

    // Supplier payable must still equal ₹500 (50,000p)
    val supEntries = db.subledgerDao().getEntriesForPartySync(PartyType.SUPPLIER, supId).map { it.toDomain() }
    assertEquals(50_000L, SubledgerCalculationEngine.calculateSupplierBalance(supEntries))

    // ZERO duplicate ExpenseEntity records may exist
    assertEquals(0, db.expenseDao().getAllIncludingDeletedSync().size)

    // P&L summary must deduct ₹500 as nonInventoryPurchaseChargesPaise
    val summary = BusinessReportEngine.calculateBaselineAndEventSummary(
      baselines = db.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() },
      adjustmentEvents = db.financialAdjustmentEventDao().getAllSync().map { it.toDomain() },
      expenses = emptyList(),
      startDate = now - 1000L,
      endDate = now + 1000L
    )
    assertEquals(50_000L, summary.nonInventoryPurchaseChargesPaise)
    assertEquals(-50_000L, summary.netProfitPaise)
  }

  // ---------------------------------------------------------------------------
  // 4. Discounted Sales Return (Option A) & Order-Independent Mixed-Condition COGS
  // ---------------------------------------------------------------------------
  @Test
  fun salesReturn_optionADiscountAndMixedConditionOrderIndependence_isExact() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val returnRepo = ReturnRepository(db)

    val now = 1_710_000_000_000L
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Mango Dolly",
        sku = "MD-10",
        category = "Sticks/Bars",
        defaultPurchasePricePaise = 1000L, // ₹10
        defaultSellingPricePaise = 2000L,  // ₹20
        minStockLevelPieces = 1
      ),
      piecesPerBox = 10,
      boxesPerCarton = 1
    )
    val supId = supplierRepo.saveSupplier(Supplier(name = "Sup", contactPerson = "S", phoneNumber = "9000010001", address = "A"))
    val custA = customerRepo.saveCustomer(Customer(shopName = "Shop A", ownerName = "A", phoneNumber = "9000010002", address = "B"))
    val custB = customerRepo.saveCustomer(Customer(shopName = "Shop B", ownerName = "B", phoneNumber = "9000010003", address = "C"))

    // 20 pcs @ ₹10 = ₹200
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-RET-01",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-RET",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 1000L,
          lineTotalPaise = 20_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "20 pcs @ ₹10"
    )

    // Invoice 1 (10 pcs @ ₹20 = ₹200 subtotal, ₹20 flat invoice discount -> ₹180 net)
    val inv1 = salesRepo.createSalesInvoice(
      customerId = custA,
      invoiceNumber = "INV-RET-A",
      invoiceDate = now + 1000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 2000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Order 4D+6R",
      discountType = DiscountType.FLAT,
      discountValueRaw = 2000L
    )
    val item1Id = db.salesInvoiceItemDao().getItemsForInvoiceSync(inv1).single().id

    // Return 4 DAMAGED first, then 6 RESELLABLE
    val sr1 = returnRepo.createSalesReturn(
      salesInvoiceId = inv1,
      returnDate = now + 2000L,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(item1Id, 4, ReturnCondition.DAMAGED)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "4 melted"
    )
    val sr2 = returnRepo.createSalesReturn(
      salesInvoiceId = inv1,
      returnDate = now + 3000L,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(item1Id, 6, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "6 good"
    )

    val sr1Obj = db.salesReturnDao().getByIdSync(sr1)!!
    val sr2Obj = db.salesReturnDao().getByIdSync(sr2)!!
    // Option A refund credits: 4/10 * ₹180 = ₹72 (7200p), 6/10 * ₹180 = ₹108 (10800p), sum = ₹180 (18000p)
    assertEquals(7200L, sr1Obj.totalReturnAmountPaise)
    assertEquals(10_800L, sr2Obj.totalReturnAmountPaise)

    val item1Updated = db.salesInvoiceItemDao().getItemsForInvoiceSync(inv1).single()
    assertEquals(10_000L, item1Updated.returnedTotalCogsConsumedPaise)
    assertEquals(6_000L, item1Updated.returnedSaleableCogsRestoredPaise)
    assertEquals(4_000L, item1Updated.returnedNonSaleableCogsPaise)

    // Invoice 2 (10 pcs @ ₹20 = ₹200 subtotal, ₹20 flat discount -> ₹180 net) in REVERSE return order: 6 RESELLABLE, then 4 DAMAGED
    val inv2 = salesRepo.createSalesInvoice(
      customerId = custB,
      invoiceNumber = "INV-RET-B",
      invoiceDate = now + 4000L,
      dueDate = now + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 2000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Order 6R+4D",
      discountType = DiscountType.FLAT,
      discountValueRaw = 2000L
    )
    val item2Id = db.salesInvoiceItemDao().getItemsForInvoiceSync(inv2).single().id

    returnRepo.createSalesReturn(
      salesInvoiceId = inv2,
      returnDate = now + 5000L,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(item2Id, 6, ReturnCondition.RESELLABLE)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "6 good"
    )
    returnRepo.createSalesReturn(
      salesInvoiceId = inv2,
      returnDate = now + 6000L,
      requestedLines = listOf(ReturnRepository.RequestedSalesReturnLine(item2Id, 4, ReturnCondition.DAMAGED)),
      settlementType = ReturnSettlementType.CREDIT_NOTE,
      reason = "4 damaged"
    )

    val item2Updated = db.salesInvoiceItemDao().getItemsForInvoiceSync(inv2).single()
    assertEquals(item1Updated.returnedCreditAmountPaise, item2Updated.returnedCreditAmountPaise)
    assertEquals(item1Updated.returnedTotalCogsConsumedPaise, item2Updated.returnedTotalCogsConsumedPaise)
    assertEquals(item1Updated.returnedSaleableCogsRestoredPaise, item2Updated.returnedSaleableCogsRestoredPaise)
    assertEquals(item1Updated.returnedNonSaleableCogsPaise, item2Updated.returnedNonSaleableCogsPaise)
    assertEquals(6_000L, item2Updated.returnedSaleableCogsRestoredPaise)

    // Only 12 pcs were resellable out of 20 originally purchased (8 pcs damaged/non-saleable); batch must hold 12 pcs & ₹120 remaining cost
    val batch = db.productBatchDao().getActiveBatchesForProductSync(prodId).single()
    assertEquals(12, batch.currentQuantityPieces)
    assertEquals(12_000L, batch.remainingTotalCostPaise)
  }

  // ---------------------------------------------------------------------------
  // 5. Immutable Day-0 Baselines & Effective-Date Adjustment Events
  // ---------------------------------------------------------------------------
  @Test
  fun immutableBaselinesAndEffectiveDateEvents_doNotRewriteClosedDayReports() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val salesRepo = SalesRepository(db)
    val lifecycleRepo = InvoiceLifecycleRepository(db)

    val day1Start = 1_710_000_000_000L
    val day1Noon = day1Start + 12 * 3_600_000L
    val day1End = day1Start + dayMs - 1L
    val day2Start = day1Start + dayMs
    val day2End = day2Start + dayMs - 1L

    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "Tub 1L",
        sku = "TUB-1",
        category = "Tubs",
        defaultPurchasePricePaise = 20_000L,
        defaultSellingPricePaise = 50_000L,
        minStockLevelPieces = 1
      ),
      piecesPerBox = 1,
      boxesPerCarton = 1
    )
    val supId = supplierRepo.saveSupplier(Supplier(name = "Sup", contactPerson = "S", phoneNumber = "9000020001", address = "A"))
    val custId = customerRepo.saveCustomer(Customer(shopName = "Shop", ownerName = "C", phoneNumber = "9000020002", address = "B"))

    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-DAY1",
      invoiceDate = day1Start + 1000L,
      dueDate = day1Start + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-D1",
          expiryDate = day1Start + 90 * dayMs,
          quantityPieces = 20,
          costPerPiecePaise = 20_000L,
          lineTotalPaise = 400_000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Day 1 stock"
    )

    // Day 1: Create ₹5,000 sale (10 pcs @ ₹500 = 500,000p)
    val saleId = salesRepo.createSalesInvoice(
      customerId = custId,
      invoiceNumber = "INV-DAY1",
      invoiceDate = day1Noon,
      dueDate = day1Start + 7 * dayMs,
      requestedLines = listOf(SalesRepository.RequestedSaleLine(prodId, 10, 50_000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Day 1 sale"
    )

    // Day 2: Edit invoice down by ₹500 (9 pcs @ ₹500 = 450,000p) -> effectiveDate is Day 2
    val inv = db.salesInvoiceDao().getById(saleId)!!
    lifecycleRepo.editSalesInvoice(
      InvoiceLifecycleRepository.EditSalesInvoiceRequest(
        invoiceId = saleId,
        expectedRevisionVersion = inv.revisionVersion,
        customerId = custId,
        partyNameSnapshot = inv.partyNameSnapshot,
        partyPhoneSnapshot = inv.partyPhoneSnapshot,
        partyAddressSnapshot = inv.partyAddressSnapshot,
        invoiceDate = inv.invoiceDate, // Even if kept on Day 1, edit event effectiveDate is 'now' (or explicit)
        dueDate = inv.dueDate,
        discountType = DiscountType.NONE,
        discountValueRaw = 0L,
        additionalChargesPaise = 0L,
        paymentMethod = null,
        notes = "Reduced 1 pc",
        lines = listOf(InvoiceLifecycleRepository.EditSalesLineRequest(prodId, "Tub 1L", 9, 50_000L)),
        reason = "Returned 1 tub before delivery"
      )
    )

    // Note: InvoiceLifecycleRepository sets effectiveDate = System.currentTimeMillis() (~now > day2Start),
    // while baseline remains anchored at day1Noon!
    val baselines = db.financialInvoiceBaselineDao().getAllSync().map { it.toDomain() }
    val events = db.financialAdjustmentEventDao().getAllSync().map { it.toDomain() }
    assertEquals(1, events.size)
    assertEquals(-50_000L, events.single().revenueDeltaPaise)
    assertEquals(-20_000L, events.single().cogsDeltaPaise)

    // Closed Day 1 window still reports exact ₹5,000 (500,000p) revenue & ₹2,000 (200,000p) COGS
    val day1Report = BusinessReportEngine.calculateBaselineAndEventSummary(
      baselines = baselines,
      adjustmentEvents = events,
      expenses = emptyList(),
      startDate = day1Start,
      endDate = day1End
    )
    assertEquals(500_000L, day1Report.baselineRevenuePaise)
    assertEquals(0L, day1Report.adjustmentRevenueDeltaPaise)
    assertEquals(500_000L, day1Report.netRevenuePaise)
    assertEquals(200_000L, day1Report.netCogsPaise)

    // Cumulative window covering Day 1 through present nets cleanly to ₹4,500 (450,000p) & ₹1,800 (180,000p) COGS
    val combinedReport = BusinessReportEngine.calculateBaselineAndEventSummary(
      baselines = baselines,
      adjustmentEvents = events,
      expenses = emptyList(),
      startDate = day1Start,
      endDate = System.currentTimeMillis() + 10_000L
    )
    assertEquals(500_000L, combinedReport.baselineRevenuePaise)
    assertEquals(-50_000L, combinedReport.adjustmentRevenueDeltaPaise)
    assertEquals(450_000L, combinedReport.netRevenuePaise)
    assertEquals(180_000L, combinedReport.netCogsPaise)
  }

  // ---------------------------------------------------------------------------
  // 6. Transactional Idempotency Registry (Replay vs Payload Conflict)
  // ---------------------------------------------------------------------------
  @Test
  fun idempotencyServiceAndRepos_replayIdenticalAndRejectPayloadConflict() = runBlocking {
    val opDao = db.financialOperationDao()
    val h1 = FinancialIdempotencyService.hashCanonicalPayload("SALE|1|INV-1|1000")
    val h2 = FinancialIdempotencyService.hashCanonicalPayload("SALE|1|INV-1|2000")

    assertTrue(
      FinancialIdempotencyService.checkExisting(opDao, FinancialOperationScope.CREATE_SALES_INVOICE, "k-1", h1)
        is IdempotencyCheckResult.ProceedNew
    )
    FinancialIdempotencyService.recordCommitted(
      dao = opDao,
      scope = FinancialOperationScope.CREATE_SALES_INVOICE,
      idempotencyKey = "k-1",
      payloadHash = h1,
      resultEntityType = "SALES_INVOICE",
      resultEntityId = 42L
    )

    val replay = FinancialIdempotencyService.checkExisting(opDao, FinancialOperationScope.CREATE_SALES_INVOICE, "k-1", h1)
    assertTrue(replay is IdempotencyCheckResult.ReplayExisting)
    assertEquals(42L, (replay as IdempotencyCheckResult.ReplayExisting).resultEntityId)

    try {
      FinancialIdempotencyService.checkExisting(opDao, FinancialOperationScope.CREATE_SALES_INVOICE, "k-1", h2)
      fail("Expected IdempotencyPayloadConflictException")
    } catch (_: IdempotencyPayloadConflictException) {
    }

    // End-to-end repository replay check
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val purchaseRepo = PurchaseRepository(db)
    val now = 1_710_000_000_000L
    val prodId = productRepo.saveProductWithUnit(
      Product(name = "P", sku = "P1", category = "Cups", defaultPurchasePricePaise = 500L, defaultSellingPricePaise = 800L, minStockLevelPieces = 1),
      piecesPerBox = 10,
      boxesPerCarton = 2
    )
    val supId = supplierRepo.saveSupplier(Supplier(name = "Sup", contactPerson = "S", phoneNumber = "9000030001", address = "A"))

    val pur1 = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-IDEM-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B1", expiryDate = now + 30 * dayMs, quantityPieces = 10, costPerPiecePaise = 500L, lineTotalPaise = 5000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Idem",
      idempotencyKey = "idem-pur-001"
    )
    val purReplay = purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-IDEM-1",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B1", expiryDate = now + 30 * dayMs, quantityPieces = 10, costPerPiecePaise = 500L, lineTotalPaise = 5000L)),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "Idem",
      idempotencyKey = "idem-pur-001"
    )
    assertEquals(pur1, purReplay)
    assertEquals(1, db.purchaseInvoiceDao().getAllSync().size)

    try {
      purchaseRepo.createPurchaseInvoice(
        supplierId = supId,
        invoiceNumber = "PUR-IDEM-1",
        invoiceDate = now,
        dueDate = now + 7 * dayMs,
        items = listOf(PurchaseInvoiceItem(productId = prodId, batchNumber = "B1", expiryDate = now + 30 * dayMs, quantityPieces = 12, costPerPiecePaise = 500L, lineTotalPaise = 6000L)),
        paidAmountPaise = 0L,
        paymentMethod = null,
        notes = "Idem conflict",
        idempotencyKey = "idem-pur-001"
      )
      fail("Expected IdempotencyPayloadConflictException on changed payload")
    } catch (_: IdempotencyPayloadConflictException) {
    }
  }

  // ---------------------------------------------------------------------------
  // 7. Real MIGRATION_5_6 SQL Verification
  // ---------------------------------------------------------------------------
  @Test
  fun migration5To6_preservesNullVsZeroRecoverablePackSizesAndChronologicalReturns() {
    val uid = "v5-to-v6-migration-uid"
    val syncDbName = DatabaseIntegrityManager.uidSyncDbName(uid)
    val dbName = DatabaseIntegrityManager.uidBusinessDbName(uid)
    val now = 1_710_000_000_000L

    context.deleteDatabase(dbName)
    context.deleteDatabase(syncDbName)

    // Seed pending sync queue in IceTrackSyncDatabase prior to business DB upgrade
    val syncDb = IceTrackSyncDatabase.openForUid(context, uid)
    try {
      runBlocking {
        syncDb.syncStateDao().upsertRecord(
          SyncRecordStateEntity(
            ownerUid = uid,
            entityType = "SALES_INVOICE",
            localKey = "INV-V5-1",
            localId = 1L,
            cloudDocId = "sales_1",
            displayLabel = "INV-V5-1",
            syncStatus = SyncStatus.PENDING_UPLOAD.name,
            currentLocalHash = "hash-v5-pending",
            localUpdatedAtMs = now
          )
        )
      }

      // Build genuine V5 schema from authentic V4 (4.json) + real MIGRATION_4_5 (without fabricating 5.json)
      migrationHelper.createDatabase(dbName, 4).apply {
        DatabaseMigrations.MIGRATION_4_5.migrate(this)
        execSQL("PRAGMA user_version = 5")

        // Product 1: NULL box prices (unconfigured); Product 2: explicit 0L piece cost on supplier
        execSQL(
          "INSERT INTO products (id, name, sku, category, defaultPurchasePricePaise, defaultSellingPricePaise, minStockLevelPieces, isActive, createdAt, deletedAt) " +
            "VALUES (1, 'NullBoxProd', 'NB-1', 'Cups', 500, 1000, 5, 1, $now, NULL), " +
            "(2, 'ZeroBoxProd', 'ZB-2', 'Cones', 500, 1000, 5, 1, $now, NULL)"
        )
        // Deliberately set product_units piecesPerBox=99 to prove historical lines NEVER copy mutable product_units!
        execSQL("INSERT INTO product_units (id, productId, piecesPerBox, boxesPerCarton) VALUES (1, 1, 99, 7), (2, 2, 88, 6)")
        execSQL("INSERT INTO suppliers (id, name, contactPerson, phoneNumber, address, openingBalancePaise, openingBalanceDate, creditTermsDays, creditLimitPaise, isActive, createdAt, deletedAt) VALUES (1, 'Sup', 'S', '999', 'A', 0, $now, 15, 0, 1, $now, NULL)")
        execSQL("INSERT INTO customers (id, shopName, ownerName, phoneNumber, address, openingBalancePaise, openingBalanceDate, creditLimitPaise, paymentTermsDays, isActive, createdAt, deletedAt) VALUES (1, 'Cust', 'C', '888', 'B', 0, $now, 0, 7, 1, $now, NULL)")
        execSQL("INSERT INTO customer_product_prices (id, customerId, productId, customSellingPricePaise) VALUES (1, 1, 1, 950), (2, 1, 2, 0)")
        execSQL("INSERT INTO product_suppliers (id, productId, supplierId, supplierProductCode, purchaseCostPaise, isPreferredSupplier) VALUES (1, 1, 1, 'S1', 450, 1), (2, 2, 1, 'S2', 0, 0)")

        execSQL(
          "INSERT INTO purchase_invoices (id, invoiceNumber, supplierId, invoiceDate, dueDate, totalAmountPaise, paidAmountPaise, paymentStatus, paymentMethod, notes, isConfirmed, createdAt, subtotalPaise, discountType, discountValueRaw, discountAmountPaise, additionalChargesPaise, invoiceStatus, cancelledAt, cancellationReason, revisionVersion, updatedAt, partyNameSnapshot, partyPhoneSnapshot, partyAddressSnapshot) " +
            "VALUES (1, 'PUR-V5-1', 1, $now, ${now + dayMs}, 12000, 0, 'UNPAID', NULL, '', 1, $now, 12000, 'NONE', 0, 0, 0, 'ACTIVE', NULL, NULL, 1, $now, 'Sup', '999', 'A')"
        )
        execSQL(
          "INSERT INTO product_batches (id, productId, batchNumber, purchaseInvoiceId, purchaseDate, expiryDate, initialQuantityPieces, currentQuantityPieces, purchaseCostPerPiecePaise, isActive, createdAt) " +
            "VALUES (1, 1, 'B-V5', 1, $now, ${now + 30 * dayMs}, 24, 14, 500, 1, $now)"
        )
        execSQL(
          "INSERT INTO purchase_invoice_items (id, purchaseInvoiceId, productId, batchNumber, expiryDate, quantityPieces, costPerPiecePaise, lineTotalPaise, productNameSnapshot, unitType, unitQuantity, unitRatePaise, itemDiscountPaise) " +
            "VALUES (1, 1, 1, 'B-V5', ${now + 30 * dayMs}, 24, 500, 12000, 'NullBoxProd', 'BOX', 2, 6000, 0), " +
            "(2, 1, 2, 'B-V5-C', ${now + 30 * dayMs}, 24, 500, 12000, 'ZeroBoxProd', 'CARTON', 1, 12000, 0)"
        )
        execSQL(
          "INSERT INTO sales_invoices (id, invoiceNumber, customerId, invoiceDate, dueDate, totalAmountPaise, paidAmountPaise, paymentStatus, paymentMethod, notes, isConfirmed, createdAt, subtotalPaise, discountType, discountValueRaw, discountAmountPaise, additionalChargesPaise, invoiceStatus, cancelledAt, cancellationReason, revisionVersion, updatedAt, partyNameSnapshot, partyPhoneSnapshot, partyAddressSnapshot) " +
            "VALUES (1, 'INV-V5-1', 1, $now, ${now + dayMs}, 10000, 0, 'UNPAID', NULL, '', 1, $now, 10000, 'NONE', 0, 0, 0, 'ACTIVE', NULL, NULL, 1, $now, 'Cust', '888', 'B')"
        )
        execSQL(
          "INSERT INTO sales_invoice_items (id, salesInvoiceId, productId, batchId, quantityPieces, unitPricePaise, lineTotalPaise, productNameSnapshot, unitType, unitQuantity, unitRatePaise, itemDiscountPaise) " +
            "VALUES (1, 1, 1, 1, 10, 1000, 10000, 'NullBoxProd', 'BOX', 1, 10000, 0)"
        )
        // Two chronological returns: 4 damaged, then 6 resellable
        execSQL(
          "INSERT INTO sales_returns (id, returnNumber, salesInvoiceId, customerId, returnDate, totalReturnAmountPaise, settlementType, creditNoteId, refundRecordId, subledgerEntryId, reason, notes, createdAt) " +
            "VALUES (1, 'SR-V5-1', 1, 1, ${now + 1000L}, 4000, 'CREDIT_NOTE', NULL, NULL, NULL, 'Damaged', '', ${now + 1000L}), " +
            "(2, 'SR-V5-2', 1, 1, ${now + 2000L}, 6000, 'CREDIT_NOTE', NULL, NULL, NULL, 'Good', '', ${now + 2000L})"
        )
        execSQL(
          "INSERT INTO sales_return_items (id, salesReturnId, originalSalesInvoiceItemId, productId, batchId, productNameSnapshot, quantityPieces, unitPricePaise, lineTotalPaise, condition, restoredToSaleableStock) " +
            "VALUES (1, 1, 1, 1, 1, 'NullBoxProd', 4, 1000, 4000, 'DAMAGED', 0), " +
            "(2, 2, 1, 1, 1, 'NullBoxProd', 6, 1000, 6000, 'RESELLABLE', 1)"
        )
        close()
      }

      val migratedDb = migrationHelper.runMigrationsAndValidate(
        dbName,
        7,
        true,
        DatabaseMigrations.MIGRATION_5_6,
        DatabaseMigrations.MIGRATION_6_7
      )

      // Verify NULL vs 0L preserved on products/prices/suppliers
      migratedDb.query("SELECT defaultPurchasePricePerBoxPaise, defaultSellingPricePerBoxPaise FROM products WHERE id = 1").use { c ->
        assertTrue(c.moveToFirst())
        assertTrue(c.isNull(0))
        assertTrue(c.isNull(1))
      }
      migratedDb.query("SELECT customSellingPricePaise, customSellingPricePerBoxPaise FROM customer_product_prices WHERE id = 2").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals(0L, c.getLong(0))
        assertTrue(c.isNull(1))
      }

      // Verify pack-size provenance: BOX divisible (24/2=12) -> RECOVERED_VERIFIABLE (NOT 99!); CARTON -> UNAVAILABLE_LEGACY
      migratedDb.query("SELECT piecesPerBoxSnapshot, boxesPerCartonSnapshot, packSizeProvenance FROM purchase_invoice_items WHERE id = 1").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals(12, c.getInt(0))
        assertTrue(c.isNull(1))
        assertEquals(PackSizeProvenance.RECOVERED_VERIFIABLE.name, c.getString(2))
      }
      migratedDb.query("SELECT piecesPerBoxSnapshot, boxesPerCartonSnapshot, packSizeProvenance FROM purchase_invoice_items WHERE id = 2").use { c ->
        assertTrue(c.moveToFirst())
        assertTrue(c.isNull(0))
        assertTrue(c.isNull(1))
        assertEquals(PackSizeProvenance.UNAVAILABLE_LEGACY.name, c.getString(2))
      }

      // Verify return COGS backfill + saleable restoration
      migratedDb.query("SELECT returnedQuantityPieces, returnedTotalCogsConsumedPaise, returnedSaleableCogsRestoredPaise, returnedNonSaleableCogsPaise FROM sales_invoice_items WHERE id = 1").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals(10, c.getInt(0))
        assertEquals(5000L, c.getLong(1))
        assertEquals(3000L, c.getLong(2))
        assertEquals(2000L, c.getLong(3))
      }

      // Verify immutable baselines + adjustment events backfilled
      migratedDb.query("SELECT invoiceType, provenance, originalTotalAmountPaise FROM financial_invoice_baselines ORDER BY id ASC").use { c ->
        assertEquals(2, c.count)
        assertTrue(c.moveToFirst())
        assertEquals("SALES", c.getString(0))
        assertEquals("LEGACY_V5_UNEDITED", c.getString(1))
        assertEquals(10_000L, c.getLong(2))
      }
      migratedDb.query("SELECT COUNT(*) FROM financial_adjustment_events WHERE eventType = 'SALE_RETURN'").use { c ->
        assertTrue(c.moveToFirst())
        assertEquals(2, c.getInt(0))
      }

      // Verify pending sync queue in IceTrackSyncDatabase survived business DB migration completely intact
      runBlocking {
        val pendingCount = syncDb.syncStateDao().countByStatusSync(uid, SyncStatus.PENDING_UPLOAD.name)
        val pendingRecord = syncDb.syncStateDao().getRecordSync(uid, "SALES_INVOICE", "INV-V5-1")
        assertEquals(1, pendingCount)
        assertNotNull(pendingRecord)
        assertEquals("hash-v5-pending", pendingRecord!!.currentLocalHash)
      }

      migratedDb.close()
    } finally {
      IceTrackSyncDatabase.closeForUid(uid)
      context.deleteDatabase(dbName)
      context.deleteDatabase(syncDbName)
    }
  }

  // ---------------------------------------------------------------------------
  // 8. PreMigrationRecoveryManager: WAL-Safe Backup, Integrity & Rollback
  // ---------------------------------------------------------------------------
  @Test
  fun preMigrationRecoveryManager_checkpointsWalVerifiesIntegrityAndRestoresSafely() {
    val uidA = "user-alpha-123"
    val uidB = "user-beta-999"
    val hashA = DatabaseIntegrityManager.uidToSafeHash(uidA)
    val hashB = DatabaseIntegrityManager.uidToSafeHash(uidB)
    val dbName = DatabaseIntegrityManager.uidBusinessDbName(uidA)

    context.deleteDatabase(dbName)
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()

    try {
      // Seed a V5 WAL SQLite database
      val seedDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
      seedDb.enableWriteAheadLogging()
      seedDb.execSQL("PRAGMA user_version = 5")
      seedDb.execSQL("CREATE TABLE ledger_probe (id INTEGER PRIMARY KEY, val TEXT NOT NULL)")
      seedDb.execSQL("INSERT INTO ledger_probe (id, val) VALUES (1, 'pre-migration-safe-row')")
      seedDb.close()

      val backupResult = PreMigrationRecoveryManager.prepareBackupBeforeOpenIfNeeded(
        context = context,
        uidHash = hashA,
        dbName = dbName,
        targetVersion = 6
      )
      assertTrue("Backup failed: ${backupResult.exceptionOrNull()}", backupResult.isSuccess)
      val meta = backupResult.getOrNull()
      assertNotNull(meta)
      assertEquals(5, meta!!.fromVersion)
      assertEquals(6, meta.targetVersion)
      assertTrue(File(meta.snapshotPath).exists())

      // Cross-UID restore must be blocked
      val crossUidRestore = PreMigrationRecoveryManager.restoreSnapshotOnFailure(
        context = context,
        expectedUidHash = hashB,
        metadata = meta
      )
      assertTrue(crossUidRestore.isFailure)

      // Simulate failed migration corrupting live DB and leaving stale -wal sidecar
      dbFile.writeText("CORRUPTED_BYTES_FROM_FAILED_MIGRATION")
      File(dbFile.absolutePath + "-wal").writeText("STALE_WAL")

      val restoreResult = PreMigrationRecoveryManager.restoreSnapshotOnFailure(
        context = context,
        expectedUidHash = hashA,
        metadata = meta
      )
      assertTrue("Restore failed: ${restoreResult.exceptionOrNull()}", restoreResult.isSuccess)
      assertFalse(File(dbFile.absolutePath + "-wal").exists())

      val restoredDb = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
      restoredDb.use { r ->
        r.rawQuery("PRAGMA user_version", null).use { c ->
          assertTrue(c.moveToFirst())
          assertEquals(5, c.getInt(0))
        }
        r.rawQuery("SELECT val FROM ledger_probe WHERE id = 1", null).use { c ->
          assertTrue(c.moveToFirst())
          assertEquals("pre-migration-safe-row", c.getString(0))
        }
      }
    } finally {
      context.deleteDatabase(dbName)
      File(File(context.filesDir, "migration_backups"), hashA).deleteRecursively()
    }
  }

  // ---------------------------------------------------------------------------
  // 9. BackupRestoreService V6 Roundtrip & V5 Compatibility
  // ---------------------------------------------------------------------------
  @Test
  fun backupRestoreService_v6RoundtripAndV5BackwardCompatibility_succeeds() = runBlocking {
    val productRepo = ProductRepository(db)
    val supplierRepo = SupplierRepository(db)
    val customerRepo = CustomerRepository(db)
    val purchaseRepo = PurchaseRepository(db)

    val now = 1_710_000_000_000L
    // Product with explicit 0L box selling price vs null purchase box price
    val prodId = productRepo.saveProductWithUnit(
      Product(
        name = "ZeroBox Roundtrip",
        sku = "ZBR-1",
        category = "Cones",
        defaultPurchasePricePaise = 500L,
        defaultSellingPricePaise = 1000L,
        minStockLevelPieces = 5,
        defaultPurchasePricePerBoxPaise = null,
        defaultSellingPricePerBoxPaise = 0L
      ),
      piecesPerBox = 12,
      boxesPerCarton = 4
    )
    val supId = supplierRepo.saveSupplier(Supplier(name = "SupBR", contactPerson = "S", phoneNumber = "9000040001", address = "A"))
    customerRepo.saveCustomer(Customer(shopName = "CustBR", ownerName = "C", phoneNumber = "9000040002", address = "B"))
    purchaseRepo.createPurchaseInvoice(
      supplierId = supId,
      invoiceNumber = "PUR-BR-01",
      invoiceDate = now,
      dueDate = now + 7 * dayMs,
      items = listOf(
        PurchaseInvoiceItem(
          productId = prodId,
          batchNumber = "B-BR",
          expiryDate = now + 60 * dayMs,
          quantityPieces = 12,
          costPerPiecePaise = 500L,
          lineTotalPaise = 6000L,
          unitType = UnitType.BOX,
          unitQuantity = 1,
          unitRatePaise = 6000L
        )
      ),
      paidAmountPaise = 0L,
      paymentMethod = null,
      notes = "BR test",
      idempotencyKey = "br-pur-01"
    )

    val jsonV6 = BackupRestoreService.exportDatabaseFromDatabase(db)
    val validationV6 = BackupRestoreService.validateBackupJson(jsonV6)
    assertTrue(validationV6.isValid)
    assertEquals(6, validationV6.schemaVersion)
    assertEquals(1, validationV6.baselineCount)
    assertEquals(1, validationV6.operationCount)

    // Restore into a fresh DB and confirm null vs 0L preserved
    val targetDb = Room.inMemoryDatabaseBuilder(context, IceTrackDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val restoredResult = BackupRestoreService.restoreDatabaseFromJson(targetDb, jsonV6)
      assertTrue(restoredResult.isValid)
      val restoredProd = targetDb.productDao().getProductSync(prodId)!!
      assertNull(restoredProd.defaultPurchasePricePerBoxPaise)
      assertEquals(0L, restoredProd.defaultSellingPricePerBoxPaise)
      val restoredBaseline = targetDb.financialInvoiceBaselineDao().getAllSync().single()
      assertEquals("PURCHASE", restoredBaseline.invoiceType)

      // V5 backup backward compatibility check (without baselines/operations tables)
      val v5Json = """
        {
          "app": "IceTrack",
          "schemaVersion": 5,
          "exportedAt": $now,
          "products": [{"id": 1, "name": "V5 Prod", "sku": "V5-1", "category": "Cups", "defaultPurchasePricePaise": 500, "defaultSellingPricePaise": 1000, "minStockLevelPieces": 5, "isActive": true, "createdAt": $now}],
          "product_units": [{"id": 1, "productId": 1, "piecesPerBox": 10, "boxesPerCarton": 2}],
          "product_suppliers": [],
          "suppliers": [{"id": 1, "name": "V5 Sup", "contactPerson": "S", "phoneNumber": "999", "address": "A", "openingBalancePaise": 0, "openingBalanceDate": $now, "creditTermsDays": 15, "creditLimitPaise": 0, "isActive": true, "createdAt": $now}],
          "customers": [{"id": 1, "shopName": "V5 Shop", "ownerName": "C", "phoneNumber": "888", "address": "B", "openingBalancePaise": 0, "openingBalanceDate": $now, "creditLimitPaise": 0, "paymentTermsDays": 7, "isActive": true, "createdAt": $now}],
          "customer_product_prices": [],
          "product_batches": [{"id": 1, "productId": 1, "batchNumber": "B1", "purchaseInvoiceId": 1, "purchaseDate": $now, "expiryDate": ${now + 30 * dayMs}, "initialQuantityPieces": 10, "currentQuantityPieces": 10, "purchaseCostPerPiecePaise": 500, "isActive": true, "createdAt": $now}],
          "stock_movements": [],
          "purchase_invoices": [{"id": 1, "invoiceNumber": "PUR-5", "supplierId": 1, "invoiceDate": $now, "dueDate": ${now + dayMs}, "totalAmountPaise": 5000, "paidAmountPaise": 0, "paymentStatus": "UNPAID", "paymentMethod": null, "notes": "", "isConfirmed": true, "createdAt": $now}],
          "purchase_invoice_items": [{"id": 1, "purchaseInvoiceId": 1, "productId": 1, "batchNumber": "B1", "expiryDate": ${now + 30 * dayMs}, "quantityPieces": 10, "costPerPiecePaise": 500, "lineTotalPaise": 5000}],
          "sales_invoices": [],
          "sales_invoice_items": [],
          "sales_returns": [],
          "sales_return_items": [],
          "purchase_returns": [],
          "purchase_return_items": [],
          "subledger_entries": [],
          "payment_allocations": [],
          "credit_debit_notes": [],
          "refund_records": [],
          "expenses": [],
          "customer_payment_reminders": [],
          "customer_payment_reminder_invoices": [],
          "app_settings": [],
          "financial_audit_logs": []
        }
      """.trimIndent()
      val v5Res = BackupRestoreService.restoreDatabaseFromJson(targetDb, v5Json)
      assertTrue(v5Res.isValid)
      assertEquals(5, v5Res.schemaVersion)
      val synthesizedBaseline = targetDb.financialInvoiceBaselineDao().getAllSync().single()
      assertEquals("PURCHASE", synthesizedBaseline.invoiceType)
      assertEquals("LEGACY_V5_UNEDITED", synthesizedBaseline.provenance)

      // Reject schemaVersion > 6
      val futureJson = """{"app":"IceTrack","schemaVersion":7}"""
      assertFalse(BackupRestoreService.validateBackupJson(futureJson).isValid)
    } finally {
      targetDb.close()
    }
  }

  // ---------------------------------------------------------------------------
  // 10. Cloud Sync Safety Gate Preservation
  // ---------------------------------------------------------------------------
  @Test
  fun cloudSyncSafetyGate_remainsStrictlyPausedInPhase1() {
    assertTrue(CloudSyncSafetyGate.OWNER_PHASE1_CLOUD_SYNC_PAUSED)
    assertTrue(CloudSyncSafetyGate.isPhase1SyncPaused)
    assertFalse(CloudSyncSafetyGate.canAutoSync("uid-test"))
    assertFalse(CloudSyncSafetyGate.canRunBackgroundWorker("uid-test"))
  }
}
