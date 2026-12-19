const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function ts(offsetMs = -1000) {
  return new Date(Date.now() + offsetMs);
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

// =========================================================================
// 1. Unauthenticated Access & Cross-User Isolation
// =========================================================================

test("Unauthenticated client is denied read and write across workspace & V6 collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.doc(`users/${ALICE_UID}`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/products`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/financial_invoice_baselines`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/financial_adjustment_events`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/financial_operations`).get());
  await assertFails(
    unauthDb.collection(`users/${ALICE_UID}/products`).doc("dev_a_prod_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "dev_a_prod_1",
      originDeviceId: "dev_a",
      name: "Vanilla Cup",
      sku: "VAN-01",
      category: "Cups",
      defaultPurchasePricePaise: 1000,
      defaultSellingPricePaise: 1500,
      minStockLevelPieces: 10,
      piecesPerBox: 12,
      boxesPerCarton: 4,
      active: true,
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "hash12345678",
      createdAt: ts(-2000),
      updatedAt: ts(-2000),
    })
  );
});

test("Cross-user isolation: Alice cannot read, list, create, update, or delete Bob's V6 data", async () => {
  const created = ts(-5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.doc(`users/${BOB_UID}`).set({
      userId: BOB_UID,
      schemaVersion: 6,
      email: "bob@icetrack.test",
      createdAt: created,
      updatedAt: created,
    });
    await db.collection(`users/${BOB_UID}/customers`).doc("dev_bob_cust_1").set({
      userId: BOB_UID,
      localId: 1,
      globalSyncId: "dev_bob_cust_1",
      originDeviceId: "dev_bob",
      shopName: "Bob ChillMart",
      ownerName: "Bob",
      phoneNumber: "+919876543210",
      address: "Kochi",
      openingBalancePaise: 50000,
      openingBalanceDateEpochMs: 1700000000000,
      creditLimitPaise: 200000,
      paymentTermsDays: 14,
      active: true,
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "bobhash123456",
      createdAt: created,
      updatedAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.doc(`users/${BOB_UID}`).get());
  await assertFails(aliceDb.collection(`users/${BOB_UID}/customers`).get());
  await assertFails(aliceDb.collection(`users/${BOB_UID}/customers`).doc("dev_bob_cust_1").get());
  await assertFails(
    aliceDb.collection(`users/${BOB_UID}/customers`).doc("dev_bob_cust_1").update({
      shopName: "Hijacked",
      updatedAt: ts(-1000),
    })
  );
  await assertFails(aliceDb.collection(`users/${BOB_UID}/customers`).doc("dev_bob_cust_1").delete());
});

test("Root /users list query is denied while user-scoped V6 subcollection & paginated cursor queries succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/products`).orderBy("updatedAt").limit(50).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/sales_invoices`).where("updatedAt", ">", ts(-100000)).orderBy("updatedAt").limit(50).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/financial_invoice_baselines`).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/financial_adjustment_events`).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/financial_operations`).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/sync_batches`).get());
});

// =========================================================================
// 2. Workspace Metadata (V6 Upgrade & Timestamp Guards)
// =========================================================================

test("Owner workspace enforces schemaVersion=6, supports V5->V6 upgrade, immutable createdAt, no future timestamps", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-5000);

  // Reject V5 schemaVersion on new create
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}`).set({
      userId: ALICE_UID,
      schemaVersion: 5,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject future timestamp spoofing
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}`).set({
      userId: ALICE_UID,
      schemaVersion: 6,
      createdAt: ts(+60000),
      updatedAt: ts(-1000),
    })
  );

  // Seed legacy V5 doc and verify owner upgrade to V6 succeeds
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().doc(`users/${ALICE_UID}`).set({
      userId: ALICE_UID,
      schemaVersion: 5,
      email: "alice@icetrack.test",
      createdAt: created,
      updatedAt: created,
    });
  });

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}`).update({
      schemaVersion: 6,
      businessName: "IceTrack Kerala Cold Chain",
      deviceId: "dev_alice_phone",
      lastSyncBatchId: "batch_001",
      lastSyncAtEpochMs: 1700000005000,
      updatedAt: ts(-1000),
    })
  );

  // Reject createdAt mutation on update
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}`).update({
      createdAt: ts(-100),
      updatedAt: ts(-100),
    })
  );
});

// =========================================================================
// 3. V6 Master Entities, Box-Only Pricing, Global IDs & Ghost Field Rejection
// =========================================================================

test("Products V6 box prices & unitLocalId succeed; immutable globalSyncId & stale localUpdatedAtMs enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-10000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/products`).doc("dev_a_prod_uuid1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "dev_a_prod_uuid1",
      originDeviceId: "dev_a",
      unitLocalId: 9,
      name: "Mango Dolly",
      sku: "MNG-01",
      category: "Bars",
      defaultPurchasePricePaise: 1200,
      defaultSellingPricePaise: 2000,
      defaultPurchasePricePerBoxPaise: 28000,
      defaultSellingPricePerBoxPaise: 46000,
      minStockLevelPieces: 24,
      piecesPerBox: 24,
      boxesPerCarton: 6,
      active: true,
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "prodhash123456",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid update raising box price
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/products`).doc("dev_a_prod_uuid1").update({
      defaultSellingPricePerBoxPaise: 48000,
      localUpdatedAtMs: 1700000001000,
      contentHash: "prodhash123457",
      updatedAt: ts(-1000),
    })
  );

  // Reject mutating globalSyncId
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/products`).doc("dev_a_prod_uuid1").update({
      globalSyncId: "dev_hijacked",
      localUpdatedAtMs: 1700000002000,
      contentHash: "prodhash123458",
      updatedAt: ts(-500),
    })
  );

  // Reject stale localUpdatedAtMs
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/products`).doc("dev_a_prod_uuid1").update({
      defaultSellingPricePaise: 1800,
      localUpdatedAtMs: 1699999999000,
      contentHash: "prodhash_stale",
      updatedAt: ts(-500),
    })
  );

  // Reject ghost 'id' field
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/products`).doc("dev_a_prod_uuid2").set({
      id: "2",
      userId: ALICE_UID,
      localId: 2,
      name: "Chocolate Cone",
      sku: "CHO-02",
      category: "Cones",
      defaultPurchasePricePaise: 1500,
      defaultSellingPricePaise: 2500,
      minStockLevelPieces: 10,
      piecesPerBox: 12,
      boxesPerCarton: 4,
      active: true,
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "prodhash222222",
      createdAt: created,
      updatedAt: created,
    })
  );
});

test("Box-only pricing succeeds for customer_product_prices and product_suppliers without piece price", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-6000);

  // Customer box-only override (no customSellingPricePaise)
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/customer_product_prices`).doc("cpp_box_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "cpp_box_1",
      originDeviceId: "dev_a",
      customerLocalId: 1,
      productLocalId: 1,
      customSellingPricePerBoxPaise: 44000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "cpphash123456",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject customer_product_prices with NEITHER piece nor box price (unless tombstoned)
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/customer_product_prices`).doc("cpp_empty").set({
      userId: ALICE_UID,
      localId: 2,
      customerLocalId: 1,
      productLocalId: 2,
      localUpdatedAtMs: 1700000000000,
      contentHash: "cpphash_empty",
      createdAt: created,
      updatedAt: created,
    })
  );

  // ProductSupplier box-only cost (no purchaseCostPaise)
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/product_suppliers`).doc("ps_box_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "ps_box_1",
      originDeviceId: "dev_a",
      productLocalId: 1,
      supplierLocalId: 1,
      supplierProductCode: "SUP-MNG-BOX",
      purchaseCostPerBoxPaise: 26000,
      preferredSupplier: true,
      localUpdatedAtMs: 1700000000000,
      contentHash: "pshash1234567",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Soft-tombstone update succeeds
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/customer_product_prices`).doc("cpp_box_1").update({
      deleted: true,
      deletedAtEpochMs: 1700001000000,
      localUpdatedAtMs: 1700001000000,
      contentHash: "cpphash_tomb",
      updatedAt: ts(-1000),
    })
  );
});

// =========================================================================
// 4. V6 Batches, Purchase & Sales Invoices & Items (Full V6 Field Parity)
// =========================================================================

test("V6 product_batches, purchase_invoices, purchase_invoice_items, sales_invoices, sales_invoice_items succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-10000);

  // Batch with V6 cost conservation fields
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/product_batches`).doc("batch_v6_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "batch_v6_1",
      originDeviceId: "dev_a",
      productLocalId: 1,
      batchNumber: "B-2026-01",
      purchaseInvoiceLocalId: 10,
      purchaseDateEpochMs: 1700000000000,
      expiryDateEpochMs: 1720000000000,
      initialQuantityPieces: 100,
      currentQuantityPieces: 88,
      purchaseCostPerPiecePaise: 1250,
      initialTotalPurchaseCostPaise: 125000,
      remainingTotalCostPaise: 110000,
      costProvenance: "EXACT_V6",
      active: true,
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "batchhash1234",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Purchase Invoice with V6 charge classification & baselines
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/purchase_invoices`).doc("pinv_v6_10").set({
      userId: ALICE_UID,
      localId: 10,
      globalSyncId: "pinv_v6_10",
      originDeviceId: "dev_a",
      txGroupId: "tx_pinv_10",
      invoiceNumber: "PUR-2026-0010",
      supplierLocalId: 1,
      invoiceDateEpochMs: 1700000000000,
      dueDateEpochMs: 1700604800000,
      subtotalPaise: 120000,
      discountType: "NONE",
      discountValueRaw: 0,
      discountAmountPaise: 0,
      additionalChargesPaise: 5000,
      capitalizedAcquisitionChargesPaise: 5000,
      nonInventoryChargesPaise: 0,
      chargeClassificationProvenance: "EXPLICIT_V6_CLASSIFIED",
      totalAmountPaise: 125000,
      originalTotalAmountPaise: 125000,
      originalInvoiceDateEpochMs: 1700000000000,
      paidAmountPaise: 0,
      paymentStatus: "UNPAID",
      invoiceStatus: "ACTIVE",
      revisionVersion: 1,
      notes: "Cold truck receipt",
      confirmed: true,
      partyNameSnapshot: "Arun Dairy",
      partyPhoneSnapshot: "+919895000001",
      partyAddressSnapshot: "Thrissur",
      idempotencyKey: "pinv-idem-10",
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "pinvhash12345",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject mutating originalTotalAmountPaise on purchase invoice update
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/purchase_invoices`).doc("pinv_v6_10").update({
      originalTotalAmountPaise: 99999,
      revisionVersion: 2,
      localUpdatedAtMs: 1700001000000,
      contentHash: "pinvhash_bad",
      updatedAt: ts(-1000),
    })
  );

  // Purchase Invoice Item with V6 fields
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/purchase_invoice_items`).doc("pitem_v6_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "pitem_v6_1",
      originDeviceId: "dev_a",
      txGroupId: "tx_pinv_10",
      purchaseInvoiceLocalId: 10,
      productLocalId: 1,
      batchNumber: "B-2026-01",
      expiryDateEpochMs: 1720000000000,
      quantityPieces: 100,
      costPerPiecePaise: 1250,
      lineTotalPaise: 120000,
      productNameSnapshot: "Mango Dolly",
      unitType: "BOX",
      unitQuantity: 5,
      unitRatePaise: 24000,
      itemDiscountPaise: 0,
      allocatedInvoiceDiscountPaise: 0,
      allocatedAcquisitionChargePaise: 5000,
      effectiveLandedTotalCostPaise: 125000,
      nonInventoryExpenseReclassifiedPaise: 0,
      piecesPerBoxSnapshot: 20,
      boxesPerCartonSnapshot: 4,
      packSizeProvenance: "EXACT_V6",
      returnedQuantityPieces: 0,
      returnedCreditAmountPaise: 0,
      localUpdatedAtMs: 1700000000000,
      contentHash: "pitemhash1234",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Sales Invoice with V6 fields
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/sales_invoices`).doc("sinv_v6_10").set({
      userId: ALICE_UID,
      localId: 10,
      globalSyncId: "sinv_v6_10",
      originDeviceId: "dev_a",
      txGroupId: "tx_sinv_10",
      invoiceNumber: "INV-2026-0010",
      customerLocalId: 1,
      invoiceDateEpochMs: 1700000000000,
      dueDateEpochMs: 1700604800000,
      subtotalPaise: 24000,
      discountType: "NONE",
      discountValueRaw: 0,
      discountAmountPaise: 0,
      additionalChargesPaise: 0,
      totalAmountPaise: 24000,
      originalTotalAmountPaise: 24000,
      originalInvoiceDateEpochMs: 1700000000000,
      paidAmountPaise: 0,
      paymentStatus: "UNPAID",
      invoiceStatus: "ACTIVE",
      revisionVersion: 1,
      notes: "Morning dispatch",
      confirmed: true,
      partyNameSnapshot: "Kochi Dairy Mart",
      partyPhoneSnapshot: "+919895000000",
      partyAddressSnapshot: "MG Road",
      idempotencyKey: "sinv-idem-10",
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "sinvhash12345",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Sales Invoice Item with V6 exact COGS & logical unit fields
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/sales_invoice_items`).doc("sitem_v6_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "sitem_v6_1",
      originDeviceId: "dev_a",
      txGroupId: "tx_sinv_10",
      salesInvoiceLocalId: 10,
      productLocalId: 1,
      batchLocalId: 1,
      quantityPieces: 12,
      unitPricePaise: 2000,
      lineTotalPaise: 24000,
      productNameSnapshot: "Mango Dolly",
      unitType: "PIECE",
      unitQuantity: 12,
      unitRatePaise: 2000,
      itemDiscountPaise: 0,
      lineGroupId: "lg_1",
      logicalUnitType: "BOX",
      logicalUnitQuantity: 1,
      logicalUnitRatePaise: 24000,
      allocatedInvoiceDiscountPaise: 0,
      netRefundableLineTotalPaise: 24000,
      allocatedCogsPaise: 15000,
      cogsProvenance: "EXACT_V6",
      piecesPerBoxSnapshot: 12,
      boxesPerCartonSnapshot: 4,
      packSizeProvenance: "EXACT_V6",
      returnedQuantityPieces: 0,
      returnedCreditAmountPaise: 0,
      returnedTotalCogsConsumedPaise: 0,
      returnedSaleableCogsRestoredPaise: 0,
      returnedNonSaleableCogsPaise: 0,
      localUpdatedAtMs: 1700000000000,
      contentHash: "sitemhash1234",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Sales Return Item with V6 COGS breakdown (append-only)
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/sales_return_items`).doc("sritem_v6_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "sritem_v6_1",
      originDeviceId: "dev_a",
      salesReturnLocalId: 1,
      originalSalesInvoiceItemLocalId: 1,
      productLocalId: 1,
      batchLocalId: 1,
      productNameSnapshot: "Mango Dolly",
      quantityPieces: 6,
      unitPricePaise: 2000,
      lineTotalPaise: 12000,
      condition: "RESELLABLE",
      restoredToSaleableStock: true,
      costConsumedPaise: 7500,
      costRestoredToSaleablePaise: 7500,
      costNonSaleablePaise: 0,
      contentHash: "sritemhash123",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sales_return_items`).doc("sritem_v6_1").update({ costConsumedPaise: 0 })
  );
});

// =========================================================================
// 5. V6 New Append-Only Collections (Baselines, Adjustments, Operations, Sync Batches)
// =========================================================================

test("V6 financial_invoice_baselines, financial_adjustment_events, financial_operations, sync_batches are strictly append-only", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-5000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/financial_invoice_baselines`).doc("base_sales_10").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "base_sales_10",
      originDeviceId: "dev_a",
      txGroupId: "tx_sinv_10",
      invoiceType: "SALES",
      invoiceLocalId: 10,
      invoiceNumberSnapshot: "INV-2026-0010",
      partyType: "CUSTOMER",
      partyLocalId: 1,
      partyNameSnapshot: "Kochi Dairy Mart",
      originalInvoiceDateEpochMs: 1700000000000,
      originalSubtotalPaise: 24000,
      originalDiscountAmountPaise: 0,
      originalAdditionalChargesPaise: 0,
      originalCapitalizedChargesPaise: 0,
      originalNonInventoryChargesPaise: 0,
      originalTotalAmountPaise: 24000,
      originalCogsOrLandedCostPaise: 15000,
      provenance: "EXACT_V6",
      lineSummaryJson: "[]",
      localCreatedAtMs: 1700000000000,
      contentHash: "basehash12345",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/financial_invoice_baselines`).doc("base_sales_10").update({ originalTotalAmountPaise: 0 }));
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/financial_invoice_baselines`).doc("base_sales_10").delete());

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/financial_adjustment_events`).doc("adj_ev_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "adj_ev_1",
      originDeviceId: "dev_a",
      eventType: "SALES_INVOICE_EDIT",
      sourceEntityType: "SALES_INVOICE",
      sourceEntityId: 10,
      relatedPartyType: "CUSTOMER",
      relatedPartyLocalId: 1,
      effectiveDateEpochMs: 1700005000000,
      originalTransactionDateEpochMs: 1700000000000,
      revenueDeltaPaise: -2000,
      purchaseDeltaPaise: 0,
      cogsDeltaPaise: -1250,
      nonInventoryExpenseDeltaPaise: 0,
      reason: "Quantity correction",
      operationReference: "EDIT-10-R2",
      idempotencyKey: "adj-idem-1",
      localCreatedAtMs: 1700005000000,
      contentHash: "adjhash123456",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/financial_adjustment_events`).doc("adj_ev_1").update({ revenueDeltaPaise: 0 }));
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/financial_adjustment_events`).doc("adj_ev_1").delete());

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/financial_operations`).doc("finop_1").set({
      userId: ALICE_UID,
      localId: 1,
      globalSyncId: "finop_1",
      originDeviceId: "dev_a",
      operationScope: "CREATE_SALES_INVOICE",
      idempotencyKey: "sinv-idem-10",
      payloadHash: "payloadhash1234",
      status: "COMMITTED",
      resultEntityType: "SALES_INVOICE",
      resultEntityId: 10,
      localCreatedAtMs: 1700000000000,
      contentHash: "finophash1234",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/financial_operations`).doc("finop_1").update({ status: "FAILED" }));
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/financial_operations`).doc("finop_1").delete());

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_tx_001").set({
      userId: ALICE_UID,
      batchId: "batch_tx_001",
      originDeviceId: "dev_a",
      txGroupId: "tx_sinv_10",
      operationCount: 4,
      batchHash: "batchhash12345",
      committedAtEpochMs: 1700000001000,
      entityTypesSummary: "sales_invoices:1,sales_invoice_items:1,financial_invoice_baselines:1,financial_operations:1",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_tx_001").update({ operationCount: 99 }));
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_tx_001").delete());
});

// =========================================================================
// 6. Expenses Immutability, Subledger Reversal & Terminal Locks
// =========================================================================

test("Expenses lock financial fields and allow ONLY one-time soft-delete transition", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-8000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_v6_11").set({
      userId: ALICE_UID,
      localId: 11,
      globalSyncId: "exp_v6_11",
      originDeviceId: "dev_a",
      category: "MISCELLANEOUS",
      amountPaise: 15000,
      expenseDateEpochMs: 1700000000000,
      paymentMethod: "UPI",
      referenceNumber: "UPI-EXP-11",
      notes: "Cold box seal replacement",
      idempotencyKey: "exp-idem-11",
      localCreatedAtMs: 1700000000000,
      contentHash: "exphash11001",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject mutating expense amountPaise
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_v6_11").update({
      amountPaise: 99999,
      deletedAtEpochMs: 1700001000000,
      contentHash: "exphash_bad",
      updatedAt: ts(-1000),
    })
  );

  // Valid soft-delete transition
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_v6_11").update({
      deletedAtEpochMs: 1700001000000,
      contentHash: "exphash11002",
      updatedAt: ts(-1000),
    })
  );

  // Reject second mutation after already soft-deleted
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_v6_11").update({
      deletedAtEpochMs: 1700002000000,
      contentHash: "exphash11003",
      updatedAt: ts(-500),
    })
  );

  // Reject hard delete
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_v6_11").delete());
});

test("Subledger entries lock amounts and only allow false -> true reversal transition", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-10000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/subledger_entries`).doc("sub_50").set({
      userId: ALICE_UID,
      localId: 50,
      globalSyncId: "sub_50",
      originDeviceId: "dev_a",
      partyType: "CUSTOMER",
      partyLocalId: 1,
      entryType: "PAYMENT",
      referenceType: "PAYMENT",
      referenceId: 50,
      debitPaise: 0,
      creditPaise: 50000,
      entryDateEpochMs: 1700000000000,
      notes: "Cash collection",
      reversed: false,
      operationRef: "PAY-50",
      localCreatedAtMs: 1700000000000,
      contentHash: "subhash500000",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/subledger_entries`).doc("sub_50").update({
      creditPaise: 99999,
      reversed: true,
      reversedAtEpochMs: 1700001000000,
      reversalReason: "Reversal",
      contentHash: "subhash500001",
      updatedAt: ts(-1000),
    })
  );

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/subledger_entries`).doc("sub_50").update({
      reversed: true,
      reversedAtEpochMs: 1700001000000,
      reversalReason: "Bounced payment",
      contentHash: "subhash500002",
      updatedAt: ts(-1000),
    })
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/subledger_entries`).doc("sub_50").update({
      reversed: false,
      contentHash: "subhash500003",
      updatedAt: ts(-500),
    })
  );
});

test("Manual refund_records & credit_debit_notes enforce terminal locks", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = ts(-5000);

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/refund_records`).doc("ref_7").set({
      userId: ALICE_UID,
      localId: 7,
      partyType: "CUSTOMER",
      partyLocalId: 1,
      sourceType: "SALES_RETURN",
      sourceId: 3,
      amountPaise: 25000,
      paymentMethod: "CASH",
      executionStatus: "RECORDED_PENDING_PAYOUT",
      reason: "Damaged return cash refund",
      notes: "Pending handover",
      referenceNumber: "",
      recordedAtEpochMs: 1700000000000,
      contentHash: "refhash70001",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/refund_records`).doc("ref_7").update({
      paymentMethod: "UPI",
      executionStatus: "PAYOUT_EXECUTED",
      referenceNumber: "UPI-REF-991",
      executedAtEpochMs: 1700002000000,
      contentHash: "refhash70002",
      updatedAt: ts(-1000),
    })
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/refund_records`).doc("ref_7").update({
      notes: "Modified after payout",
      updatedAt: ts(-500),
    })
  );

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/credit_debit_notes`).doc("note_21").set({
      userId: ALICE_UID,
      localId: 21,
      noteNumber: "CN-2026-0021",
      noteType: "CREDIT_NOTE",
      partyType: "CUSTOMER",
      partyLocalId: 1,
      linkedInvoiceLocalId: 10,
      amountPaise: 40000,
      appliedAmountPaise: 10000,
      status: "APPLIED",
      issueDateEpochMs: 1700000000000,
      reason: "Partial shortage adjustment",
      notes: "Applied partly",
      localCreatedAtMs: 1700000000000,
      localUpdatedAtMs: 1700000000000,
      contentHash: "notehash2101",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/credit_debit_notes`).doc("note_21").update({
      appliedAmountPaise: 40000,
      status: "SETTLED",
      localUpdatedAtMs: 1700001000000,
      contentHash: "notehash2102",
      updatedAt: ts(-1000),
    })
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/credit_debit_notes`).doc("note_21").update({
      status: "OPEN",
      localUpdatedAtMs: 1700002000000,
      contentHash: "notehash2103",
      updatedAt: ts(-500),
    })
  );
});

// =========================================================================
// 7. Secure Oversized Batch Publication (VALIDATED_CHUNKS & sync_staged_chunks lockout)
// =========================================================================

test("VALIDATED_CHUNKS enforces full schema validation per doc, SHA-256 manifest rules & locks sync_staged_chunks writes", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = ts(-4000);
  const validSha64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  // 1. ALL client writes to legacy sync_staged_chunks MUST be denied (zero unvalidated opsJson blobs)
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sync_staged_chunks`).doc("batch_big_1_c1").set({
      userId: ALICE_UID,
      batchId: "batch_big_1",
      txGroupId: "g_devA_tx_sinv_500",
      originDeviceId: "devA",
      chunkIndex: 1,
      totalChunks: 2,
      operationCount: 200,
      chunkSha256: validSha64,
      opsJson: "{\"ops\":[]}",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sync_staged_chunks`).doc("batch_big_1_c1").update({
      opsJson: "{\"ops\":[1]}",
    })
  );
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sync_staged_chunks`).doc("batch_big_1_c1").delete()
  );
  // Cross-user read on sync_staged_chunks denied
  await assertFails(
    bobDb.collection(`users/${ALICE_UID}/sync_staged_chunks`).doc("batch_big_1_c1").get()
  );

  // 2. Valid financial document tagged with stagedBatchId passes full Firestore rules validation
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_staged_ok").set({
      userId: ALICE_UID,
      localId: 901,
      globalSyncId: "exp_staged_ok",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_exp_901",
      stagedBatchId: "batch_big_1",
      category: "MISCELLANEOUS",
      amountPaise: 5000,
      expenseDateEpochMs: 1700000000000,
      paymentMethod: "CASH",
      referenceNumber: "REF-901",
      notes: "Validated chunk expense",
      idempotencyKey: "exp-staged-901",
      localCreatedAtMs: 1700000000000,
      contentHash: "exphash90101",
      createdAt: created,
      updatedAt: created,
    })
  );

  // 3. Invalid financial payload MUST STILL be rejected even when tagged with stagedBatchId
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_staged_bad").set({
      userId: ALICE_UID,
      localId: 902,
      globalSyncId: "exp_staged_bad",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_exp_902",
      stagedBatchId: "batch_big_1",
      category: "MISCELLANEOUS",
      amountPaise: -500, // negative amount violates accounting invariant
      expenseDateEpochMs: 1700000000000,
      paymentMethod: "CASH",
      referenceNumber: "REF-902",
      notes: "Invalid negative expense",
      idempotencyKey: "exp-staged-902",
      localCreatedAtMs: 1700000000000,
      contentHash: "exphash90201",
      createdAt: created,
      updatedAt: created,
    })
  );

  // 4. Reject invalid stagedBatchId format (spaces / unsafe chars)
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/expenses`).doc("exp_staged_badid").set({
      userId: ALICE_UID,
      localId: 903,
      globalSyncId: "exp_staged_badid",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_exp_903",
      stagedBatchId: "bad id with spaces!",
      category: "MISCELLANEOUS",
      amountPaise: 5000,
      expenseDateEpochMs: 1700000000000,
      paymentMethod: "CASH",
      referenceNumber: "REF-903",
      notes: "Bad stagedBatchId",
      idempotencyKey: "exp-staged-903",
      localCreatedAtMs: 1700000000000,
      contentHash: "exphash90301",
      createdAt: created,
      updatedAt: created,
    })
  );

  // 5. Reject legacy STAGED_CHUNKS publicationMode on sync_batches
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_legacy_rejected").set({
      userId: ALICE_UID,
      batchId: "batch_legacy_rejected",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_sinv_500",
      operationCount: 460,
      batchHash: validSha64,
      committedAtEpochMs: 1700000005000,
      entityTypesSummary: "products:460",
      publicationMode: "STAGED_CHUNKS",
      totalChunks: 3,
      manifestSha256: validSha64,
      createdAt: created,
      updatedAt: created,
    })
  );

  // 6. Reject VALIDATED_CHUNKS manifest missing upsertedDocCount or invalid manifestSha256
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_big_missing_cnt").set({
      userId: ALICE_UID,
      batchId: "batch_big_missing_cnt",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_sinv_500",
      operationCount: 460,
      batchHash: validSha64,
      committedAtEpochMs: 1700000005000,
      entityTypesSummary: "products:460",
      publicationMode: "VALIDATED_CHUNKS",
      totalChunks: 2,
      manifestSha256: validSha64,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_big_bad_sha").set({
      userId: ALICE_UID,
      batchId: "batch_big_bad_sha",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_sinv_500",
      operationCount: 460,
      upsertedDocCount: 460,
      batchHash: validSha64,
      committedAtEpochMs: 1700000005000,
      entityTypesSummary: "products:460",
      publicationMode: "VALIDATED_CHUNKS",
      totalChunks: 2,
      manifestSha256: "short_not_sha256",
      createdAt: created,
      updatedAt: created,
    })
  );

  // 7. Accept valid VALIDATED_CHUNKS manifest receipt (64-char hex SHA-256 + upsertedDocCount)
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_big_1").set({
      userId: ALICE_UID,
      batchId: "batch_big_1",
      originDeviceId: "devA",
      txGroupId: "g_devA_tx_sinv_500",
      operationCount: 460,
      upsertedDocCount: 460,
      batchHash: validSha64,
      committedAtEpochMs: 1700000005000,
      entityTypesSummary: "products:460",
      publicationMode: "VALIDATED_CHUNKS",
      totalChunks: 2,
      manifestSha256: validSha64,
      createdAt: created,
      updatedAt: created,
    })
  );

  // 8. Manifest remains strictly append-only (no update/delete) and owner-isolated
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_big_1").update({ upsertedDocCount: 1 }));
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_big_1").delete());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/sync_batches`).doc("batch_big_1").get());
});


