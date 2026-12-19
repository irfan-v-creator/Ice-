package com.example.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.math.BigInteger

object DatabaseMigrations {

  val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
      // 1. Create product_batches table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `product_batches` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `productId` INTEGER NOT NULL,
          `batchNumber` TEXT NOT NULL,
          `purchaseInvoiceId` INTEGER,
          `purchaseDate` INTEGER NOT NULL,
          `expiryDate` INTEGER NOT NULL,
          `initialQuantityPieces` INTEGER NOT NULL,
          `currentQuantityPieces` INTEGER NOT NULL,
          `purchaseCostPerPiecePaise` INTEGER NOT NULL,
          `isActive` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_productId` ON `product_batches` (`productId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_expiryDate` ON `product_batches` (`expiryDate`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_purchaseDate` ON `product_batches` (`purchaseDate`)")

      // 2. Create stock_movements table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `stock_movements` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `productId` INTEGER NOT NULL,
          `batchId` INTEGER,
          `movementType` TEXT NOT NULL,
          `quantityPieces` INTEGER NOT NULL,
          `unitCostPaise` INTEGER NOT NULL,
          `referenceType` TEXT NOT NULL,
          `referenceId` INTEGER NOT NULL,
          `movementDate` INTEGER NOT NULL,
          `notes` TEXT NOT NULL,
          `createdAt` INTEGER NOT NULL,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_productId` ON `stock_movements` (`productId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_batchId` ON `stock_movements` (`batchId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_movementDate` ON `stock_movements` (`movementDate`)")

      // 3. Create purchase_invoices table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `purchase_invoices` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `invoiceNumber` TEXT NOT NULL,
          `supplierId` INTEGER NOT NULL,
          `invoiceDate` INTEGER NOT NULL,
          `dueDate` INTEGER NOT NULL,
          `totalAmountPaise` INTEGER NOT NULL,
          `paidAmountPaise` INTEGER NOT NULL,
          `paymentStatus` TEXT NOT NULL,
          `paymentMethod` TEXT,
          `notes` TEXT NOT NULL,
          `isConfirmed` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL,
          FOREIGN KEY(`supplierId`) REFERENCES `suppliers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_invoices_invoiceNumber` ON `purchase_invoices` (`invoiceNumber`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_invoices_supplierId` ON `purchase_invoices` (`supplierId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_invoices_invoiceDate` ON `purchase_invoices` (`invoiceDate`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_invoices_dueDate` ON `purchase_invoices` (`dueDate`)")

      // 4. Create purchase_invoice_items table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `purchase_invoice_items` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `purchaseInvoiceId` INTEGER NOT NULL,
          `productId` INTEGER NOT NULL,
          `batchNumber` TEXT NOT NULL,
          `expiryDate` INTEGER NOT NULL,
          `quantityPieces` INTEGER NOT NULL,
          `costPerPiecePaise` INTEGER NOT NULL,
          `lineTotalPaise` INTEGER NOT NULL,
          FOREIGN KEY(`purchaseInvoiceId`) REFERENCES `purchase_invoices`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_invoice_items_purchaseInvoiceId` ON `purchase_invoice_items` (`purchaseInvoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_invoice_items_productId` ON `purchase_invoice_items` (`productId`)")

      // 5. Create sales_invoices table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `sales_invoices` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `invoiceNumber` TEXT NOT NULL,
          `customerId` INTEGER NOT NULL,
          `invoiceDate` INTEGER NOT NULL,
          `dueDate` INTEGER NOT NULL,
          `totalAmountPaise` INTEGER NOT NULL,
          `paidAmountPaise` INTEGER NOT NULL,
          `paymentStatus` TEXT NOT NULL,
          `paymentMethod` TEXT,
          `notes` TEXT NOT NULL,
          `isConfirmed` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL,
          FOREIGN KEY(`customerId`) REFERENCES `customers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_invoices_invoiceNumber` ON `sales_invoices` (`invoiceNumber`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_invoices_customerId` ON `sales_invoices` (`customerId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_invoices_invoiceDate` ON `sales_invoices` (`invoiceDate`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_invoices_dueDate` ON `sales_invoices` (`dueDate`)")

      // 6. Create sales_invoice_items table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `sales_invoice_items` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `salesInvoiceId` INTEGER NOT NULL,
          `productId` INTEGER NOT NULL,
          `batchId` INTEGER NOT NULL,
          `quantityPieces` INTEGER NOT NULL,
          `unitPricePaise` INTEGER NOT NULL,
          `lineTotalPaise` INTEGER NOT NULL,
          FOREIGN KEY(`salesInvoiceId`) REFERENCES `sales_invoices`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_invoice_items_salesInvoiceId` ON `sales_invoice_items` (`salesInvoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_invoice_items_productId` ON `sales_invoice_items` (`productId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_invoice_items_batchId` ON `sales_invoice_items` (`batchId`)")

      // 7. Create expenses table
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `expenses` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `category` TEXT NOT NULL,
          `amountPaise` INTEGER NOT NULL,
          `expenseDate` INTEGER NOT NULL,
          `paymentMethod` TEXT NOT NULL,
          `referenceNumber` TEXT NOT NULL,
          `notes` TEXT NOT NULL,
          `createdAt` INTEGER NOT NULL,
          `deletedAt` INTEGER
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_category` ON `expenses` (`category`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_expenseDate` ON `expenses` (`expenseDate`)")
    }
  }

  val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
      // 1. Rebuild payment_allocations with partyType, partyId, allocationType, nullable invoiceId, notes.
      //    Never silently assign unmatched rows to partyId = 0; quarantine invalid/orphan references with isReversed = 1.
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `payment_allocations_v3` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `paymentId` INTEGER NOT NULL,
          `partyType` TEXT NOT NULL,
          `partyId` INTEGER NOT NULL,
          `allocationType` TEXT NOT NULL,
          `invoiceId` INTEGER,
          `allocatedAmountPaise` INTEGER NOT NULL,
          `allocatedAt` INTEGER NOT NULL,
          `notes` TEXT NOT NULL,
          `isReversed` INTEGER NOT NULL
        )
        """.trimIndent()
      )

      migrateExistingV2Allocations(db)

      db.execSQL("DROP TABLE `payment_allocations`")
      db.execSQL("ALTER TABLE `payment_allocations_v3` RENAME TO `payment_allocations`")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_allocations_paymentId` ON `payment_allocations` (`paymentId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_allocations_invoiceId` ON `payment_allocations` (`invoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_allocations_partyType_partyId` ON `payment_allocations` (`partyType`, `partyId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_payment_allocations_allocationType` ON `payment_allocations` (`allocationType`)")

      // 2. Reconstruct INVOICE allocations for genuine V2 invoice-time payments (SALES_PAYMENT / PURCHASE_PAYMENT)
      //    that had no V2 payment_allocations rows, verifying invoice existence and party ownership.
      reconstructV2InvoiceTimePayments(db)

      // 3. Normalize any V2 overpaid sales or purchase invoices without altering subledger_entries
      normalizeOverpaidInvoices(
        db = db,
        tableName = "sales_invoices",
        partyType = "CUSTOMER",
        partyIdColumn = "customerId"
      )
      normalizeOverpaidInvoices(
        db = db,
        tableName = "purchase_invoices",
        partyType = "SUPPLIER",
        partyIdColumn = "supplierId"
      )

      // 4. Reconcile any remaining unallocated active PAYMENT subledger entries into explicit ADVANCE rows
      reconcileUnallocatedPaymentsToAdvance(db)

      // 5. Reconcile any active negative OPENING_BALANCE credits into explicit ADVANCE rows
      reconcileNegativeOpeningBalancesToAdvance(db)
    }

    private fun migrateExistingV2Allocations(db: SupportSQLiteDatabase) {
      val v2Cursor = db.query(
        """
        SELECT
          pa.`id`,
          pa.`paymentId`,
          pa.`invoiceId`,
          pa.`allocatedAmountPaise`,
          pa.`allocatedAt`,
          pa.`isReversed`,
          se.`id` AS `seId`,
          se.`partyType`,
          se.`partyId`,
          se.`isReversed` AS `seIsReversed`
        FROM `payment_allocations` pa
        LEFT JOIN `subledger_entries` se ON se.`id` = pa.`paymentId`
        ORDER BY pa.`id` ASC
        """.trimIndent()
      )
      v2Cursor.use { cursor ->
        while (cursor.moveToNext()) {
          val id = cursor.getLong(0)
          val paymentId = cursor.getLong(1)
          val invoiceId = if (cursor.isNull(2)) null else cursor.getLong(2)
          val allocatedAmount = cursor.getLong(3)
          val allocatedAt = cursor.getLong(4)
          val paReversed = cursor.getInt(5)
          val hasSubledgerParent = !cursor.isNull(6)
          val partyType = if (!cursor.isNull(7)) cursor.getString(7) else null
          val partyId = if (!cursor.isNull(8)) cursor.getLong(8) else -1L
          val seReversed = if (!cursor.isNull(9)) cursor.getInt(9) else 1

          if (!hasSubledgerParent || partyType == null || partyId <= 0L) {
            db.execSQL(
              """
              INSERT INTO `payment_allocations_v3` (
                `id`, `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
              ) VALUES (?, ?, ?, -1, 'INVOICE', ?, ?, ?, ?, 1)
              """.trimIndent(),
              arrayOf<Any>(
                id,
                paymentId,
                partyType ?: "CUSTOMER",
                invoiceId ?: -1L,
                allocatedAmount,
                allocatedAt,
                "Quarantined orphaned V2 allocation #$id (missing payment #$paymentId)"
              )
            )
            continue
          }

          val invoiceOwnedByParty = if (invoiceId != null) {
            invoiceBelongsToParty(db, partyType, partyId, invoiceId)
          } else false

          if (!invoiceOwnedByParty) {
            // Quarantine invalid invoice reference as reversed; if payment is active, Step 4 preserves the full amount as ADVANCE for partyId.
            db.execSQL(
              """
              INSERT INTO `payment_allocations_v3` (
                `id`, `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
              ) VALUES (?, ?, ?, ?, 'INVOICE', ?, ?, ?, ?, 1)
              """.trimIndent(),
              arrayOf<Any>(
                id,
                paymentId,
                partyType,
                partyId,
                invoiceId ?: -1L,
                allocatedAmount,
                allocatedAt,
                "Quarantined V2 allocation #$id (invalid or mismatched invoice #${invoiceId ?: "NULL"})"
              )
            )
            continue
          }

          val finalReversed = if (paReversed == 1 || seReversed == 1) 1 else 0
          db.execSQL(
            """
            INSERT INTO `payment_allocations_v3` (
              `id`, `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
              `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
            ) VALUES (?, ?, ?, ?, 'INVOICE', ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any>(
              id,
              paymentId,
              partyType,
              partyId,
              invoiceId!!,
              allocatedAmount,
              allocatedAt,
              "Migrated V2 invoice allocation",
              finalReversed
            )
          )
        }
      }
    }

    private fun invoiceBelongsToParty(
      db: SupportSQLiteDatabase,
      partyType: String,
      partyId: Long,
      invoiceId: Long
    ): Boolean {
      val (table, partyCol) = when (partyType) {
        "CUSTOMER" -> "sales_invoices" to "customerId"
        "SUPPLIER" -> "purchase_invoices" to "supplierId"
        else -> return false
      }
      val checkCursor = db.query(
        "SELECT 1 FROM `$table` WHERE `id` = ? AND `$partyCol` = ? LIMIT 1",
        arrayOf<Any>(invoiceId, partyId)
      )
      return checkCursor.use { it.moveToFirst() }
    }

    private fun reconstructV2InvoiceTimePayments(db: SupportSQLiteDatabase) {
      val directPaymentsCursor = db.query(
        """
        SELECT `id`, `partyType`, `partyId`, `referenceType`, `referenceId`, (`debitPaise` + `creditPaise`) AS `paymentTotal`, `entryDate`
        FROM `subledger_entries`
        WHERE `entryType` = 'PAYMENT'
          AND `isReversed` = 0
          AND `partyId` > 0
          AND `referenceType` IN ('SALES_PAYMENT', 'PURCHASE_PAYMENT')
          AND (`debitPaise` + `creditPaise`) > 0
        ORDER BY `entryDate` ASC, `id` ASC
        """.trimIndent()
      )
      directPaymentsCursor.use { cursor ->
        while (cursor.moveToNext()) {
          val paymentId = cursor.getLong(0)
          val partyType = cursor.getString(1)
          val partyId = cursor.getLong(2)
          val referenceType = cursor.getString(3)
          val invoiceId = cursor.getLong(4)
          val paymentTotal = cursor.getLong(5)
          val entryDate = cursor.getLong(6)

          // Skip if V2 already had active allocation rows for this paymentId
          val existingCountCursor = db.query(
            "SELECT COUNT(*) FROM `payment_allocations` WHERE `paymentId` = ? AND `isReversed` = 0",
            arrayOf<Any>(paymentId)
          )
          val existingCount = existingCountCursor.use { ec ->
            if (ec.moveToFirst()) ec.getInt(0) else 0
          }
          if (existingCount > 0) continue

          val matchesType = (partyType == "CUSTOMER" && referenceType == "SALES_PAYMENT") ||
            (partyType == "SUPPLIER" && referenceType == "PURCHASE_PAYMENT")
          if (matchesType && invoiceBelongsToParty(db, partyType, partyId, invoiceId)) {
            db.execSQL(
              """
              INSERT INTO `payment_allocations` (
                `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
              ) VALUES (?, ?, ?, 'INVOICE', ?, ?, ?, ?, 0)
              """.trimIndent(),
              arrayOf<Any>(
                paymentId,
                partyType,
                partyId,
                invoiceId,
                paymentTotal,
                entryDate,
                "Reconstructed V2 direct invoice payment (V2->V3)"
              )
            )
          }
        }
      }
    }

    private fun normalizeOverpaidInvoices(
      db: SupportSQLiteDatabase,
      tableName: String,
      partyType: String,
      partyIdColumn: String
    ) {
      val overpaidCursor = db.query(
        """
        SELECT inv.`id`, inv.`$partyIdColumn`, inv.`invoiceNumber`, inv.`totalAmountPaise`, inv.`paidAmountPaise`
        FROM `$tableName` inv
        WHERE inv.`paidAmountPaise` > inv.`totalAmountPaise`
           OR (
             SELECT COALESCE(SUM(pa.`allocatedAmountPaise`), 0)
             FROM `payment_allocations` pa
             WHERE pa.`partyType` = ?
               AND pa.`invoiceId` = inv.`id`
               AND pa.`allocationType` = 'INVOICE'
               AND pa.`isReversed` = 0
           ) > inv.`totalAmountPaise`
        """.trimIndent(),
        arrayOf<Any>(partyType)
      )
      overpaidCursor.use { cursor ->
        while (cursor.moveToNext()) {
          val invoiceId = cursor.getLong(0)
          val partyId = cursor.getLong(1)
          val invoiceNumber = cursor.getString(2)
          val totalAmount = cursor.getLong(3)
          val originalHeaderPaid = cursor.getLong(4)

          var remainingCap = totalAmount
          var activeInvoiceAllocSum = 0L
          val allocCursor = db.query(
            """
            SELECT `id`, `paymentId`, `allocatedAmountPaise`, `allocatedAt`
            FROM `payment_allocations`
            WHERE `partyType` = ? AND `invoiceId` = ? AND `allocationType` = 'INVOICE' AND `isReversed` = 0
            ORDER BY `allocatedAt` ASC, `id` ASC
            """.trimIndent(),
            arrayOf<Any>(partyType, invoiceId)
          )
          allocCursor.use { ac ->
            while (ac.moveToNext()) {
              val allocId = ac.getLong(0)
              val paymentId = ac.getLong(1)
              val allocAmount = ac.getLong(2)
              val allocatedAt = ac.getLong(3)

              if (allocAmount <= remainingCap) {
                remainingCap -= allocAmount
                activeInvoiceAllocSum += allocAmount
              } else {
                val allowedOnInvoice = remainingCap
                val excessAdvance = allocAmount - allowedOnInvoice
                remainingCap = 0L
                activeInvoiceAllocSum += allowedOnInvoice

                db.execSQL("UPDATE `payment_allocations` SET `isReversed` = 1 WHERE `id` = ?", arrayOf<Any>(allocId))
                if (allowedOnInvoice > 0L) {
                  db.execSQL(
                    """
                    INSERT INTO `payment_allocations` (
                      `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                      `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
                    ) VALUES (?, ?, ?, 'INVOICE', ?, ?, ?, ?, 0)
                    """.trimIndent(),
                    arrayOf<Any>(
                      paymentId,
                      partyType,
                      partyId,
                      invoiceId,
                      allowedOnInvoice,
                      allocatedAt,
                      "Normalized invoice allocation for #$invoiceNumber (V2->V3)"
                    )
                  )
                }
                if (excessAdvance > 0L) {
                  db.execSQL(
                    """
                    INSERT INTO `payment_allocations` (
                      `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                      `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
                    ) VALUES (?, ?, ?, 'ADVANCE', NULL, ?, ?, ?, 0)
                    """.trimIndent(),
                    arrayOf<Any>(
                      paymentId,
                      partyType,
                      partyId,
                      excessAdvance,
                      allocatedAt,
                      "Migrated overpayment advance from #$invoiceNumber (V2->V3)"
                    )
                  )
                }
              }
            }
          }

          val finalHeaderPaid = if (activeInvoiceAllocSum > 0L) {
            minOf(totalAmount, activeInvoiceAllocSum)
          } else {
            minOf(totalAmount, originalHeaderPaid)
          }
          val finalStatus = when {
            finalHeaderPaid >= totalAmount -> "PAID"
            finalHeaderPaid > 0L -> "PARTIALLY_PAID"
            else -> "UNPAID"
          }
          db.execSQL(
            "UPDATE `$tableName` SET `paidAmountPaise` = ?, `paymentStatus` = ? WHERE `id` = ?",
            arrayOf<Any>(finalHeaderPaid, finalStatus, invoiceId)
          )
        }
      }
    }

    private fun reconcileUnallocatedPaymentsToAdvance(db: SupportSQLiteDatabase) {
      val paymentsCursor = db.query(
        """
        SELECT `id`, `partyType`, `partyId`, `referenceType`, `referenceId`, (`debitPaise` + `creditPaise`) AS `paymentTotal`, `entryDate`
        FROM `subledger_entries`
        WHERE `entryType` = 'PAYMENT'
          AND `isReversed` = 0
          AND `partyId` > 0
          AND (`debitPaise` + `creditPaise`) > 0
        ORDER BY `entryDate` ASC, `id` ASC
        """.trimIndent()
      )
      paymentsCursor.use { cursor ->
        while (cursor.moveToNext()) {
          val paymentId = cursor.getLong(0)
          val partyType = cursor.getString(1)
          val partyId = cursor.getLong(2)
          val referenceType = cursor.getString(3)
          val referenceId = cursor.getLong(4)
          val paymentTotal = cursor.getLong(5)
          val entryDate = cursor.getLong(6)

          var allocatedSum = 0L
          val sumCursor = db.query(
            "SELECT COALESCE(SUM(`allocatedAmountPaise`), 0) FROM `payment_allocations` WHERE `paymentId` = ? AND `isReversed` = 0",
            arrayOf<Any>(paymentId)
          )
          sumCursor.use { sc ->
            if (sc.moveToFirst()) allocatedSum = sc.getLong(0)
          }

          val unallocatedExcess = paymentTotal - allocatedSum
          if (unallocatedExcess > 0L) {
            val advNote = if (referenceType == "SALES_PAYMENT" || referenceType == "PURCHASE_PAYMENT") {
              "Migrated unallocated V2 payment advance (missing/unmatched invoice #$referenceId)"
            } else {
              "Migrated unallocated payment advance (V2->V3)"
            }
            db.execSQL(
              """
              INSERT INTO `payment_allocations` (
                `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
              ) VALUES (?, ?, ?, 'ADVANCE', NULL, ?, ?, ?, 0)
              """.trimIndent(),
              arrayOf<Any>(
                paymentId,
                partyType,
                partyId,
                unallocatedExcess,
                entryDate,
                advNote
              )
            )
          }
        }
      }
    }

    private fun reconcileNegativeOpeningBalancesToAdvance(db: SupportSQLiteDatabase) {
      val obCursor = db.query(
        """
        SELECT `id`, `partyType`, `partyId`, `debitPaise`, `creditPaise`, `entryDate`
        FROM `subledger_entries`
        WHERE `entryType` = 'OPENING_BALANCE'
          AND `isReversed` = 0
          AND `partyId` > 0
          AND (
            (`partyType` = 'CUSTOMER' AND `creditPaise` > 0)
            OR (`partyType` = 'SUPPLIER' AND `debitPaise` > 0)
          )
        ORDER BY `entryDate` ASC, `id` ASC
        """.trimIndent()
      )
      obCursor.use { cursor ->
        while (cursor.moveToNext()) {
          val entryId = cursor.getLong(0)
          val partyType = cursor.getString(1)
          val partyId = cursor.getLong(2)
          val debit = cursor.getLong(3)
          val credit = cursor.getLong(4)
          val entryDate = cursor.getLong(5)
          val advanceCredit = if (partyType == "CUSTOMER") credit else debit

          val existingAlloc = db.query(
            "SELECT COALESCE(SUM(`allocatedAmountPaise`), 0) FROM `payment_allocations` WHERE `paymentId` = ? AND `isReversed` = 0",
            arrayOf<Any>(entryId)
          ).use { sc -> if (sc.moveToFirst()) sc.getLong(0) else 0L }

          val remainingAdvance = advanceCredit - existingAlloc
          if (remainingAdvance > 0L) {
            db.execSQL(
              """
              INSERT INTO `payment_allocations` (
                `paymentId`, `partyType`, `partyId`, `allocationType`, `invoiceId`,
                `allocatedAmountPaise`, `allocatedAt`, `notes`, `isReversed`
              ) VALUES (?, ?, ?, 'ADVANCE', NULL, ?, ?, ?, 0)
              """.trimIndent(),
              arrayOf<Any>(
                entryId,
                partyType,
                partyId,
                remainingAdvance,
                entryDate,
                "Migrated negative opening balance advance credit (V2->V3)"
              )
            )
          }
        }
      }
    }
  }

  val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `customer_payment_reminders` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `customerId` INTEGER NOT NULL,
          `targetPhoneE164` TEXT NOT NULL,
          `dueKind` TEXT NOT NULL,
          `status` TEXT NOT NULL,
          `snapshotPendingInvoiceCount` INTEGER NOT NULL,
          `snapshotTotalInvoicePaise` INTEGER NOT NULL,
          `snapshotTotalInvoicePendingPaise` INTEGER NOT NULL,
          `snapshotNetOutstandingPaise` INTEGER NOT NULL,
          `renderedMessage` TEXT NOT NULL,
          `whatsappPackageUsed` TEXT,
          `failureReason` TEXT,
          `awaitingUserConfirmation` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL,
          `whatsappOpenedAt` INTEGER,
          `confirmedSentAt` INTEGER,
          `updatedAt` INTEGER NOT NULL,
          FOREIGN KEY(`customerId`) REFERENCES `customers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_payment_reminders_customerId` ON `customer_payment_reminders` (`customerId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_payment_reminders_status` ON `customer_payment_reminders` (`status`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_payment_reminders_whatsappOpenedAt` ON `customer_payment_reminders` (`whatsappOpenedAt`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_payment_reminders_createdAt` ON `customer_payment_reminders` (`createdAt`)")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `customer_payment_reminder_invoices` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `reminderId` INTEGER NOT NULL,
          `salesInvoiceId` INTEGER NOT NULL,
          `invoiceDateSnapshot` INTEGER NOT NULL,
          `totalAmountPaiseSnapshot` INTEGER NOT NULL,
          `pendingAmountPaiseSnapshot` INTEGER NOT NULL,
          FOREIGN KEY(`reminderId`) REFERENCES `customer_payment_reminders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
          FOREIGN KEY(`salesInvoiceId`) REFERENCES `sales_invoices`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_payment_reminder_invoices_reminderId` ON `customer_payment_reminder_invoices` (`reminderId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_payment_reminder_invoices_salesInvoiceId` ON `customer_payment_reminder_invoices` (`salesInvoiceId`)")
    }
  }

  val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
      // 1. Subledger reversal metadata
      db.execSQL("ALTER TABLE `subledger_entries` ADD COLUMN `operationRef` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `subledger_entries` ADD COLUMN `reversedAt` INTEGER")
      db.execSQL("ALTER TABLE `subledger_entries` ADD COLUMN `reversalReason` TEXT")

      // 2. Payment allocations consumption & reversal metadata
      db.execSQL("ALTER TABLE `payment_allocations` ADD COLUMN `isFromAdvanceConsumption` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `payment_allocations` ADD COLUMN `reversedAt` INTEGER")
      db.execSQL("ALTER TABLE `payment_allocations` ADD COLUMN `reversalReason` TEXT")

      // 3. Index on product_batches.purchaseInvoiceId
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_purchaseInvoiceId` ON `product_batches` (`purchaseInvoiceId`)")

      // 4. Purchase invoices Phase 3 lifecycle, discount, charges & party snapshot columns
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `subtotalPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `discountType` TEXT NOT NULL DEFAULT 'NONE'")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `discountValueRaw` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `discountAmountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `additionalChargesPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `invoiceStatus` TEXT NOT NULL DEFAULT 'ACTIVE'")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `cancelledAt` INTEGER")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `cancellationReason` TEXT")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `revisionVersion` INTEGER NOT NULL DEFAULT 1")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `partyNameSnapshot` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `partyPhoneSnapshot` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `partyAddressSnapshot` TEXT NOT NULL DEFAULT ''")

      db.execSQL(
        """
        UPDATE `purchase_invoices`
        SET `subtotalPaise` = `totalAmountPaise`,
            `updatedAt` = `createdAt`,
            `partyNameSnapshot` = COALESCE((SELECT s.`name` FROM `suppliers` s WHERE s.`id` = `purchase_invoices`.`supplierId`), ''),
            `partyPhoneSnapshot` = COALESCE((SELECT s.`phoneNumber` FROM `suppliers` s WHERE s.`id` = `purchase_invoices`.`supplierId`), ''),
            `partyAddressSnapshot` = COALESCE((SELECT s.`address` FROM `suppliers` s WHERE s.`id` = `purchase_invoices`.`supplierId`), '')
        """.trimIndent()
      )

      // 5. Purchase invoice items Phase 3 unit & product snapshot columns
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `productNameSnapshot` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `unitType` TEXT NOT NULL DEFAULT 'PIECE'")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `unitQuantity` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `unitRatePaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `itemDiscountPaise` INTEGER NOT NULL DEFAULT 0")

      db.execSQL(
        """
        UPDATE `purchase_invoice_items`
        SET `productNameSnapshot` = COALESCE((SELECT p.`name` FROM `products` p WHERE p.`id` = `purchase_invoice_items`.`productId`), ''),
            `unitQuantity` = `quantityPieces`,
            `unitRatePaise` = `costPerPiecePaise`
        """.trimIndent()
      )

      // 6. Sales invoices Phase 3 lifecycle, discount, charges & party snapshot columns
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `subtotalPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `discountType` TEXT NOT NULL DEFAULT 'NONE'")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `discountValueRaw` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `discountAmountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `additionalChargesPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `invoiceStatus` TEXT NOT NULL DEFAULT 'ACTIVE'")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `cancelledAt` INTEGER")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `cancellationReason` TEXT")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `revisionVersion` INTEGER NOT NULL DEFAULT 1")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `partyNameSnapshot` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `partyPhoneSnapshot` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `partyAddressSnapshot` TEXT NOT NULL DEFAULT ''")

      db.execSQL(
        """
        UPDATE `sales_invoices`
        SET `subtotalPaise` = `totalAmountPaise`,
            `updatedAt` = `createdAt`,
            `partyNameSnapshot` = COALESCE((SELECT c.`shopName` FROM `customers` c WHERE c.`id` = `sales_invoices`.`customerId`), ''),
            `partyPhoneSnapshot` = COALESCE((SELECT c.`phoneNumber` FROM `customers` c WHERE c.`id` = `sales_invoices`.`customerId`), ''),
            `partyAddressSnapshot` = COALESCE((SELECT c.`address` FROM `customers` c WHERE c.`id` = `sales_invoices`.`customerId`), '')
        """.trimIndent()
      )

      // 7. Sales invoice items Phase 3 unit & product snapshot columns
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `productNameSnapshot` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `unitType` TEXT NOT NULL DEFAULT 'PIECE'")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `unitQuantity` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `unitRatePaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `itemDiscountPaise` INTEGER NOT NULL DEFAULT 0")

      db.execSQL(
        """
        UPDATE `sales_invoice_items`
        SET `productNameSnapshot` = COALESCE((SELECT p.`name` FROM `products` p WHERE p.`id` = `sales_invoice_items`.`productId`), ''),
            `unitQuantity` = `quantityPieces`,
            `unitRatePaise` = `unitPricePaise`
        """.trimIndent()
      )

      // 8. Create sales_returns & sales_return_items
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `sales_returns` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `returnNumber` TEXT NOT NULL,
          `salesInvoiceId` INTEGER NOT NULL,
          `customerId` INTEGER NOT NULL,
          `returnDate` INTEGER NOT NULL,
          `totalReturnAmountPaise` INTEGER NOT NULL,
          `settlementType` TEXT NOT NULL,
          `creditNoteId` INTEGER,
          `refundRecordId` INTEGER,
          `subledgerEntryId` INTEGER,
          `reason` TEXT NOT NULL,
          `notes` TEXT NOT NULL,
          `idempotencyKey` TEXT,
          `createdAt` INTEGER NOT NULL,
          FOREIGN KEY(`salesInvoiceId`) REFERENCES `sales_invoices`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
          FOREIGN KEY(`customerId`) REFERENCES `customers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_returns_returnNumber` ON `sales_returns` (`returnNumber`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_returns_salesInvoiceId` ON `sales_returns` (`salesInvoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_returns_customerId` ON `sales_returns` (`customerId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_returns_returnDate` ON `sales_returns` (`returnDate`)")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_returns_idempotencyKey` ON `sales_returns` (`idempotencyKey`)")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `sales_return_items` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `salesReturnId` INTEGER NOT NULL,
          `originalSalesInvoiceItemId` INTEGER,
          `productId` INTEGER NOT NULL,
          `batchId` INTEGER NOT NULL,
          `productNameSnapshot` TEXT NOT NULL,
          `quantityPieces` INTEGER NOT NULL,
          `unitPricePaise` INTEGER NOT NULL,
          `lineTotalPaise` INTEGER NOT NULL,
          `condition` TEXT NOT NULL,
          `restoredToSaleableStock` INTEGER NOT NULL,
          FOREIGN KEY(`salesReturnId`) REFERENCES `sales_returns`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_return_items_salesReturnId` ON `sales_return_items` (`salesReturnId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_return_items_productId` ON `sales_return_items` (`productId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_return_items_batchId` ON `sales_return_items` (`batchId`)")

      // 9. Create purchase_returns & purchase_return_items
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `purchase_returns` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `returnNumber` TEXT NOT NULL,
          `purchaseInvoiceId` INTEGER NOT NULL,
          `supplierId` INTEGER NOT NULL,
          `returnDate` INTEGER NOT NULL,
          `totalReturnAmountPaise` INTEGER NOT NULL,
          `settlementType` TEXT NOT NULL,
          `debitNoteId` INTEGER,
          `refundRecordId` INTEGER,
          `subledgerEntryId` INTEGER,
          `reason` TEXT NOT NULL,
          `notes` TEXT NOT NULL,
          `idempotencyKey` TEXT,
          `createdAt` INTEGER NOT NULL,
          FOREIGN KEY(`purchaseInvoiceId`) REFERENCES `purchase_invoices`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
          FOREIGN KEY(`supplierId`) REFERENCES `suppliers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_returns_returnNumber` ON `purchase_returns` (`returnNumber`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_returns_purchaseInvoiceId` ON `purchase_returns` (`purchaseInvoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_returns_supplierId` ON `purchase_returns` (`supplierId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_returns_returnDate` ON `purchase_returns` (`returnDate`)")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_returns_idempotencyKey` ON `purchase_returns` (`idempotencyKey`)")

      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `purchase_return_items` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `purchaseReturnId` INTEGER NOT NULL,
          `originalPurchaseInvoiceItemId` INTEGER,
          `productId` INTEGER NOT NULL,
          `batchId` INTEGER NOT NULL,
          `productNameSnapshot` TEXT NOT NULL,
          `batchNumberSnapshot` TEXT NOT NULL,
          `quantityPieces` INTEGER NOT NULL,
          `costPerPiecePaise` INTEGER NOT NULL,
          `lineTotalPaise` INTEGER NOT NULL,
          `condition` TEXT NOT NULL,
          FOREIGN KEY(`purchaseReturnId`) REFERENCES `purchase_returns`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
          FOREIGN KEY(`batchId`) REFERENCES `product_batches`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_return_items_purchaseReturnId` ON `purchase_return_items` (`purchaseReturnId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_return_items_productId` ON `purchase_return_items` (`productId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_return_items_batchId` ON `purchase_return_items` (`batchId`)")

      // 10. Create credit_debit_notes
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `credit_debit_notes` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `noteNumber` TEXT NOT NULL,
          `noteType` TEXT NOT NULL,
          `partyType` TEXT NOT NULL,
          `partyId` INTEGER NOT NULL,
          `linkedInvoiceId` INTEGER,
          `linkedReturnId` INTEGER,
          `subledgerEntryId` INTEGER,
          `amountPaise` INTEGER NOT NULL,
          `appliedAmountPaise` INTEGER NOT NULL,
          `status` TEXT NOT NULL,
          `issueDate` INTEGER NOT NULL,
          `reason` TEXT NOT NULL,
          `notes` TEXT NOT NULL,
          `idempotencyKey` TEXT,
          `createdAt` INTEGER NOT NULL,
          `updatedAt` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_debit_notes_noteNumber` ON `credit_debit_notes` (`noteNumber`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_credit_debit_notes_partyType_partyId` ON `credit_debit_notes` (`partyType`, `partyId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_credit_debit_notes_linkedInvoiceId` ON `credit_debit_notes` (`linkedInvoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_credit_debit_notes_linkedReturnId` ON `credit_debit_notes` (`linkedReturnId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_credit_debit_notes_issueDate` ON `credit_debit_notes` (`issueDate`)")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_debit_notes_idempotencyKey` ON `credit_debit_notes` (`idempotencyKey`)")

      // 11. Create refund_records
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `refund_records` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `partyType` TEXT NOT NULL,
          `partyId` INTEGER NOT NULL,
          `sourceType` TEXT NOT NULL,
          `sourceId` INTEGER NOT NULL,
          `amountPaise` INTEGER NOT NULL,
          `paymentMethod` TEXT NOT NULL,
          `executionStatus` TEXT NOT NULL,
          `reason` TEXT NOT NULL,
          `notes` TEXT NOT NULL,
          `referenceNumber` TEXT NOT NULL,
          `subledgerEntryId` INTEGER,
          `recordedAt` INTEGER NOT NULL,
          `executedAt` INTEGER,
          `idempotencyKey` TEXT
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_refund_records_partyType_partyId` ON `refund_records` (`partyType`, `partyId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_refund_records_sourceType_sourceId` ON `refund_records` (`sourceType`, `sourceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_refund_records_executionStatus` ON `refund_records` (`executionStatus`)")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_refund_records_idempotencyKey` ON `refund_records` (`idempotencyKey`)")

      // 12. Create financial_audit_logs (append-only)
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `financial_audit_logs` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `operationType` TEXT NOT NULL,
          `entityType` TEXT NOT NULL,
          `entityId` INTEGER NOT NULL,
          `relatedPartyType` TEXT,
          `relatedPartyId` INTEGER,
          `actorLabel` TEXT NOT NULL,
          `reason` TEXT NOT NULL,
          `beforeJson` TEXT NOT NULL,
          `afterJson` TEXT NOT NULL,
          `operationReference` TEXT NOT NULL,
          `createdAt` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_audit_logs_operationType` ON `financial_audit_logs` (`operationType`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_audit_logs_entityType_entityId` ON `financial_audit_logs` (`entityType`, `entityId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_audit_logs_relatedPartyType_relatedPartyId` ON `financial_audit_logs` (`relatedPartyType`, `relatedPartyId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_audit_logs_createdAt` ON `financial_audit_logs` (`createdAt`)")
    }
  }

  val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
      // 1. Products: independent optional box prices
      db.execSQL("ALTER TABLE `products` ADD COLUMN `defaultPurchasePricePerBoxPaise` INTEGER")
      db.execSQL("ALTER TABLE `products` ADD COLUMN `defaultSellingPricePerBoxPaise` INTEGER")

      // 2. Rebuild product_suppliers: purchaseCostPaise becomes nullable, add purchaseCostPerBoxPaise (preserving 0L vs null)
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `product_suppliers_v6` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `productId` INTEGER NOT NULL,
          `supplierId` INTEGER NOT NULL,
          `supplierProductCode` TEXT NOT NULL,
          `purchaseCostPaise` INTEGER,
          `isPreferredSupplier` INTEGER NOT NULL,
          `purchaseCostPerBoxPaise` INTEGER,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
          FOREIGN KEY(`supplierId`) REFERENCES `suppliers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL(
        """
        INSERT INTO `product_suppliers_v6` (
          `id`, `productId`, `supplierId`, `supplierProductCode`,
          `purchaseCostPaise`, `isPreferredSupplier`, `purchaseCostPerBoxPaise`
        )
        SELECT `id`, `productId`, `supplierId`, `supplierProductCode`,
               `purchaseCostPaise`, `isPreferredSupplier`, NULL
        FROM `product_suppliers`
        """.trimIndent()
      )
      db.execSQL("DROP TABLE `product_suppliers`")
      db.execSQL("ALTER TABLE `product_suppliers_v6` RENAME TO `product_suppliers`")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_suppliers_productId_supplierId` ON `product_suppliers` (`productId`, `supplierId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_suppliers_supplierId` ON `product_suppliers` (`supplierId`)")

      // 3. Rebuild customer_product_prices: customSellingPricePaise becomes nullable, add customSellingPricePerBoxPaise
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `customer_product_prices_v6` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `customerId` INTEGER NOT NULL,
          `productId` INTEGER NOT NULL,
          `customSellingPricePaise` INTEGER,
          `customSellingPricePerBoxPaise` INTEGER,
          FOREIGN KEY(`customerId`) REFERENCES `customers`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
          FOREIGN KEY(`productId`) REFERENCES `products`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
        )
        """.trimIndent()
      )
      db.execSQL(
        """
        INSERT INTO `customer_product_prices_v6` (
          `id`, `customerId`, `productId`, `customSellingPricePaise`, `customSellingPricePerBoxPaise`
        )
        SELECT `id`, `customerId`, `productId`, `customSellingPricePaise`, NULL
        FROM `customer_product_prices`
        """.trimIndent()
      )
      db.execSQL("DROP TABLE `customer_product_prices`")
      db.execSQL("ALTER TABLE `customer_product_prices_v6` RENAME TO `customer_product_prices`")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_customer_product_prices_customerId_productId` ON `customer_product_prices` (`customerId`, `productId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_product_prices_productId` ON `customer_product_prices` (`productId`)")

      // 4. product_batches: exact batch cost conservation & provenance
      db.execSQL("ALTER TABLE `product_batches` ADD COLUMN `initialTotalPurchaseCostPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `product_batches` ADD COLUMN `remainingTotalCostPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `product_batches` ADD COLUMN `costProvenance` TEXT NOT NULL DEFAULT 'LEGACY_V5_PIECE_COST'")
      db.execSQL(
        """
        UPDATE `product_batches`
        SET `initialTotalPurchaseCostPaise` = `initialQuantityPieces` * `purchaseCostPerPiecePaise`,
            `remainingTotalCostPaise` = `currentQuantityPieces` * `purchaseCostPerPiecePaise`,
            `costProvenance` = 'LEGACY_V5_PIECE_COST'
        """.trimIndent()
      )

      // 5. purchase_invoices: charge classification, original baseline snapshots, idempotencyKey
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `capitalizedAcquisitionChargesPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `nonInventoryChargesPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `chargeClassificationProvenance` TEXT NOT NULL DEFAULT 'NONE'")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `originalTotalAmountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `originalInvoiceDate` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoices` ADD COLUMN `idempotencyKey` TEXT")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_invoices_idempotencyKey` ON `purchase_invoices` (`idempotencyKey`)")
      db.execSQL(
        """
        UPDATE `purchase_invoices`
        SET `originalTotalAmountPaise` = `totalAmountPaise`,
            `originalInvoiceDate` = `invoiceDate`,
            `chargeClassificationProvenance` = CASE
              WHEN `additionalChargesPaise` > 0 THEN 'LEGACY_UNCLASSIFIED'
              ELSE 'NONE'
            END
        """.trimIndent()
      )

      // 6. purchase_invoice_items: landed cost, pack-size recovery (never touching product_units), return counters
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `allocatedInvoiceDiscountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `allocatedAcquisitionChargePaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `effectiveLandedTotalCostPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `nonInventoryExpenseReclassifiedPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `piecesPerBoxSnapshot` INTEGER")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `boxesPerCartonSnapshot` INTEGER")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `packSizeProvenance` TEXT NOT NULL DEFAULT 'NOT_APPLICABLE_PIECE'")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `returnedQuantityPieces` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `purchase_invoice_items` ADD COLUMN `returnedCreditAmountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL(
        """
        UPDATE `purchase_invoice_items`
        SET `effectiveLandedTotalCostPaise` = `lineTotalPaise`,
            `piecesPerBoxSnapshot` = CASE
              WHEN `unitType` = 'BOX' AND `unitQuantity` > 0 AND `quantityPieces` > 0 AND (`quantityPieces` % `unitQuantity`) = 0
              THEN (`quantityPieces` / `unitQuantity`)
              ELSE NULL
            END,
            `boxesPerCartonSnapshot` = NULL,
            `packSizeProvenance` = CASE
              WHEN `unitType` = 'PIECE' THEN 'NOT_APPLICABLE_PIECE'
              WHEN `unitType` = 'BOX' AND `unitQuantity` > 0 AND `quantityPieces` > 0 AND (`quantityPieces` % `unitQuantity`) = 0
              THEN 'RECOVERED_VERIFIABLE'
              ELSE 'UNAVAILABLE_LEGACY'
            END
        """.trimIndent()
      )
      backfillPurchaseDiscountsAndReturnsV5(db)

      // 7. sales_invoices: original baseline snapshots & idempotencyKey
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `originalTotalAmountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `originalInvoiceDate` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoices` ADD COLUMN `idempotencyKey` TEXT")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_invoices_idempotencyKey` ON `sales_invoices` (`idempotencyKey`)")
      db.execSQL(
        """
        UPDATE `sales_invoices`
        SET `originalTotalAmountPaise` = `totalAmountPaise`,
            `originalInvoiceDate` = `invoiceDate`
        """.trimIndent()
      )

      // 8. sales_invoice_items & sales_return_items: logical lines, discount, COGS, pack-size recovery, return backfill
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `lineGroupId` TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `logicalUnitType` TEXT NOT NULL DEFAULT 'PIECE'")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `logicalUnitQuantity` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `logicalUnitRatePaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `allocatedInvoiceDiscountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `netRefundableLineTotalPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `allocatedCogsPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `cogsProvenance` TEXT NOT NULL DEFAULT 'LEGACY_V5_PIECE_COST'")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `piecesPerBoxSnapshot` INTEGER")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `boxesPerCartonSnapshot` INTEGER")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `packSizeProvenance` TEXT NOT NULL DEFAULT 'NOT_APPLICABLE_PIECE'")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `returnedQuantityPieces` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `returnedCreditAmountPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `returnedTotalCogsConsumedPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `returnedSaleableCogsRestoredPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_invoice_items` ADD COLUMN `returnedNonSaleableCogsPaise` INTEGER NOT NULL DEFAULT 0")

      db.execSQL(
        """
        UPDATE `sales_invoice_items`
        SET `lineGroupId` = 'legacy-sii-' || `id`,
            `logicalUnitType` = `unitType`,
            `logicalUnitQuantity` = `unitQuantity`,
            `logicalUnitRatePaise` = `unitRatePaise`,
            `netRefundableLineTotalPaise` = `lineTotalPaise`,
            `allocatedCogsPaise` = COALESCE(
              (SELECT pb.`purchaseCostPerPiecePaise` FROM `product_batches` pb WHERE pb.`id` = `sales_invoice_items`.`batchId`),
              0
            ) * `quantityPieces`,
            `cogsProvenance` = 'LEGACY_V5_PIECE_COST',
            `piecesPerBoxSnapshot` = CASE
              WHEN `unitType` = 'BOX' AND `unitQuantity` > 0 AND `quantityPieces` > 0 AND (`quantityPieces` % `unitQuantity`) = 0
              THEN (`quantityPieces` / `unitQuantity`)
              ELSE NULL
            END,
            `boxesPerCartonSnapshot` = NULL,
            `packSizeProvenance` = CASE
              WHEN `unitType` = 'PIECE' THEN 'NOT_APPLICABLE_PIECE'
              WHEN `unitType` = 'BOX' AND `unitQuantity` > 0 AND `quantityPieces` > 0 AND (`quantityPieces` % `unitQuantity`) = 0
              THEN 'RECOVERED_VERIFIABLE'
              ELSE 'UNAVAILABLE_LEGACY'
            END
        """.trimIndent()
      )

      db.execSQL("ALTER TABLE `sales_return_items` ADD COLUMN `costConsumedPaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_return_items` ADD COLUMN `costRestoredToSaleablePaise` INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE `sales_return_items` ADD COLUMN `costNonSaleablePaise` INTEGER NOT NULL DEFAULT 0")

      backfillSalesDiscountsAndReturnsV5(db)

      // 9. expenses: idempotencyKey
      db.execSQL("ALTER TABLE `expenses` ADD COLUMN `idempotencyKey` TEXT")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_expenses_idempotencyKey` ON `expenses` (`idempotencyKey`)")

      // 10. Create financial_invoice_baselines
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `financial_invoice_baselines` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `invoiceType` TEXT NOT NULL,
          `invoiceId` INTEGER NOT NULL,
          `invoiceNumberSnapshot` TEXT NOT NULL,
          `partyType` TEXT NOT NULL,
          `partyId` INTEGER NOT NULL,
          `partyNameSnapshot` TEXT NOT NULL,
          `originalInvoiceDate` INTEGER NOT NULL,
          `originalSubtotalPaise` INTEGER NOT NULL,
          `originalDiscountAmountPaise` INTEGER NOT NULL,
          `originalAdditionalChargesPaise` INTEGER NOT NULL,
          `originalCapitalizedChargesPaise` INTEGER NOT NULL,
          `originalNonInventoryChargesPaise` INTEGER NOT NULL,
          `originalTotalAmountPaise` INTEGER NOT NULL,
          `originalCogsOrLandedCostPaise` INTEGER NOT NULL,
          `provenance` TEXT NOT NULL,
          `lineSummaryJson` TEXT NOT NULL,
          `createdAt` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_financial_invoice_baselines_invoiceType_invoiceId` ON `financial_invoice_baselines` (`invoiceType`, `invoiceId`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_invoice_baselines_originalInvoiceDate` ON `financial_invoice_baselines` (`originalInvoiceDate`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_invoice_baselines_partyType_partyId` ON `financial_invoice_baselines` (`partyType`, `partyId`)")

      // 11. Create financial_adjustment_events
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `financial_adjustment_events` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `eventType` TEXT NOT NULL,
          `sourceEntityType` TEXT NOT NULL,
          `sourceEntityId` INTEGER NOT NULL,
          `relatedPartyType` TEXT,
          `relatedPartyId` INTEGER,
          `effectiveDate` INTEGER NOT NULL,
          `originalTransactionDate` INTEGER NOT NULL,
          `revenueDeltaPaise` INTEGER NOT NULL,
          `purchaseDeltaPaise` INTEGER NOT NULL,
          `cogsDeltaPaise` INTEGER NOT NULL,
          `nonInventoryExpenseDeltaPaise` INTEGER NOT NULL,
          `reason` TEXT NOT NULL,
          `operationReference` TEXT NOT NULL,
          `idempotencyKey` TEXT,
          `createdAt` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_adjustment_events_effectiveDate` ON `financial_adjustment_events` (`effectiveDate`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_adjustment_events_originalTransactionDate` ON `financial_adjustment_events` (`originalTransactionDate`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_adjustment_events_sourceEntityType_sourceEntityId` ON `financial_adjustment_events` (`sourceEntityType`, `sourceEntityId`)")
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_financial_adjustment_events_idempotencyKey` ON `financial_adjustment_events` (`idempotencyKey`)")

      // 12. Create financial_operations
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `financial_operations` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `operationScope` TEXT NOT NULL,
          `idempotencyKey` TEXT NOT NULL,
          `payloadHash` TEXT NOT NULL,
          `status` TEXT NOT NULL,
          `resultEntityType` TEXT NOT NULL,
          `resultEntityId` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_financial_operations_operationScope_idempotencyKey` ON `financial_operations` (`operationScope`, `idempotencyKey`)")
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_operations_createdAt` ON `financial_operations` (`createdAt`)")

      // 13. Backfill immutable baselines & verifiable V5 return adjustment events
      backfillV5BaselinesAndReturnEvents(db)
    }

    private fun backfillPurchaseDiscountsAndReturnsV5(db: SupportSQLiteDatabase) {
      val invoiceCursor = db.query(
        "SELECT `id`, `discountAmountPaise` FROM `purchase_invoices` WHERE `discountAmountPaise` > 0"
      )
      val invoiceDiscounts = mutableListOf<Pair<Long, Long>>()
      invoiceCursor.use { c ->
        while (c.moveToNext()) {
          invoiceDiscounts += c.getLong(0) to c.getLong(1)
        }
      }
      for ((invoiceId, discount) in invoiceDiscounts) {
        val items = mutableListOf<Pair<Long, Long>>()
        db.query(
          "SELECT `id`, `lineTotalPaise` FROM `purchase_invoice_items` WHERE `purchaseInvoiceId` = ? ORDER BY `id` ASC",
          arrayOf<Any>(invoiceId)
        ).use { c ->
          while (c.moveToNext()) {
            items += c.getLong(0) to c.getLong(1).coerceAtLeast(0L)
          }
        }
        if (items.isEmpty()) continue
        val allocated = allocateProRataDeterministic(discount, items.map { it.second })
        items.forEachIndexed { idx, (itemId, lineTotal) ->
          val itemDiscount = allocated[idx].coerceAtMost(lineTotal)
          val landed = (lineTotal - itemDiscount).coerceAtLeast(0L)
          db.execSQL(
            "UPDATE `purchase_invoice_items` SET `allocatedInvoiceDiscountPaise` = ?, `effectiveLandedTotalCostPaise` = ? WHERE `id` = ?",
            arrayOf<Any>(itemDiscount, landed, itemId)
          )
        }
      }

      // Backfill cumulative purchase returns onto purchase_invoice_items
      val prCursor = db.query(
        """
        SELECT pri.`originalPurchaseInvoiceItemId`, pr.`purchaseInvoiceId`, pri.`productId`,
               pri.`batchNumberSnapshot`, pri.`quantityPieces`, pri.`lineTotalPaise`
        FROM `purchase_return_items` pri
        INNER JOIN `purchase_returns` pr ON pr.`id` = pri.`purchaseReturnId`
        ORDER BY pr.`returnDate` ASC, pri.`id` ASC
        """.trimIndent()
      )
      prCursor.use { c ->
        while (c.moveToNext()) {
          val origId = if (c.isNull(0)) null else c.getLong(0)
          val invoiceId = c.getLong(1)
          val productId = c.getLong(2)
          val batchNo = c.getString(3) ?: ""
          val qty = c.getInt(4).coerceAtLeast(0)
          val lineTotal = c.getLong(5).coerceAtLeast(0L)

          val targetItemId = origId ?: db.query(
            """
            SELECT `id` FROM `purchase_invoice_items`
            WHERE `purchaseInvoiceId` = ? AND `productId` = ?
            ORDER BY CASE WHEN `batchNumber` = ? THEN 0 ELSE 1 END, `id` ASC
            LIMIT 1
            """.trimIndent(),
            arrayOf<Any>(invoiceId, productId, batchNo)
          ).use { ic -> if (ic.moveToFirst()) ic.getLong(0) else null }

          if (targetItemId != null) {
            db.execSQL(
              """
              UPDATE `purchase_invoice_items`
              SET `returnedQuantityPieces` = `returnedQuantityPieces` + ?,
                  `returnedCreditAmountPaise` = `returnedCreditAmountPaise` + ?
              WHERE `id` = ?
              """.trimIndent(),
              arrayOf<Any>(qty, lineTotal, targetItemId)
            )
          }
        }
      }
    }

    private fun backfillSalesDiscountsAndReturnsV5(db: SupportSQLiteDatabase) {
      val invoiceCursor = db.query(
        "SELECT `id`, `discountAmountPaise` FROM `sales_invoices` WHERE `discountAmountPaise` > 0"
      )
      val invoiceDiscounts = mutableListOf<Pair<Long, Long>>()
      invoiceCursor.use { c ->
        while (c.moveToNext()) {
          invoiceDiscounts += c.getLong(0) to c.getLong(1)
        }
      }
      for ((invoiceId, discount) in invoiceDiscounts) {
        val items = mutableListOf<Pair<Long, Long>>()
        db.query(
          "SELECT `id`, `lineTotalPaise` FROM `sales_invoice_items` WHERE `salesInvoiceId` = ? ORDER BY `id` ASC",
          arrayOf<Any>(invoiceId)
        ).use { c ->
          while (c.moveToNext()) {
            items += c.getLong(0) to c.getLong(1).coerceAtLeast(0L)
          }
        }
        if (items.isEmpty()) continue
        val allocated = allocateProRataDeterministic(discount, items.map { it.second })
        items.forEachIndexed { idx, (itemId, lineTotal) ->
          val itemDiscount = allocated[idx].coerceAtMost(lineTotal)
          val netRefundable = (lineTotal - itemDiscount).coerceAtLeast(0L)
          db.execSQL(
            "UPDATE `sales_invoice_items` SET `allocatedInvoiceDiscountPaise` = ?, `netRefundableLineTotalPaise` = ? WHERE `id` = ?",
            arrayOf<Any>(itemDiscount, netRefundable, itemId)
          )
        }
      }

      // Backfill cumulative sales returns & per-return COGS conservation
      data class ReturnRow(
        val returnItemId: Long,
        val origItemId: Long?,
        val invoiceId: Long,
        val productId: Long,
        val batchId: Long,
        val qty: Int,
        val lineTotal: Long,
        val restoredToSaleable: Boolean
      )
      val returnRows = mutableListOf<ReturnRow>()
      db.query(
        """
        SELECT sri.`id`, sri.`originalSalesInvoiceItemId`, sr.`salesInvoiceId`, sri.`productId`,
               sri.`batchId`, sri.`quantityPieces`, sri.`lineTotalPaise`, sri.`restoredToSaleableStock`
        FROM `sales_return_items` sri
        INNER JOIN `sales_returns` sr ON sr.`id` = sri.`salesReturnId`
        ORDER BY sr.`returnDate` ASC, sri.`id` ASC
        """.trimIndent()
      ).use { c ->
        while (c.moveToNext()) {
          returnRows += ReturnRow(
            returnItemId = c.getLong(0),
            origItemId = if (c.isNull(1)) null else c.getLong(1),
            invoiceId = c.getLong(2),
            productId = c.getLong(3),
            batchId = c.getLong(4),
            qty = c.getInt(5).coerceAtLeast(0),
            lineTotal = c.getLong(6).coerceAtLeast(0L),
            restoredToSaleable = c.getInt(7) == 1
          )
        }
      }

      for (row in returnRows) {
        val targetItemId = row.origItemId ?: db.query(
          """
          SELECT `id` FROM `sales_invoice_items`
          WHERE `salesInvoiceId` = ? AND `productId` = ?
          ORDER BY CASE WHEN `batchId` = ? THEN 0 ELSE 1 END, `id` ASC
          LIMIT 1
          """.trimIndent(),
          arrayOf<Any>(row.invoiceId, row.productId, row.batchId)
        ).use { ic -> if (ic.moveToFirst()) ic.getLong(0) else null }

        val costConsumed = if (targetItemId != null) {
          val poolInfo = db.query(
            """
            SELECT `quantityPieces`, `returnedQuantityPieces`, `allocatedCogsPaise`, `returnedTotalCogsConsumedPaise`
            FROM `sales_invoice_items` WHERE `id` = ? LIMIT 1
            """.trimIndent(),
            arrayOf<Any>(targetItemId)
          ).use { ic ->
            if (ic.moveToFirst()) {
              val origQty = ic.getInt(0)
              val prevRetQty = ic.getInt(1)
              val origCogs = ic.getLong(2)
              val prevRetCogs = ic.getLong(3)
              Triple(
                (origQty - prevRetQty).coerceAtLeast(0),
                (origCogs - prevRetCogs).coerceAtLeast(0L),
                origQty
              )
            } else null
          }
          if (poolInfo != null && poolInfo.first > 0 && row.qty > 0) {
            val remQty = poolInfo.first
            val remCogs = poolInfo.second
            val returnSlice = row.qty.coerceAtMost(remQty)
            if (returnSlice == remQty) {
              remCogs
            } else {
              (BigInteger.valueOf(remCogs)
                .multiply(BigInteger.valueOf(returnSlice.toLong()))
                .divide(BigInteger.valueOf(remQty.toLong()))).toLong()
            }
          } else {
            val batchCost = db.query(
              "SELECT `purchaseCostPerPiecePaise` FROM `product_batches` WHERE `id` = ? LIMIT 1",
              arrayOf<Any>(row.batchId)
            ).use { bc -> if (bc.moveToFirst()) bc.getLong(0) else 0L }
            batchCost * row.qty.toLong()
          }
        } else {
          val batchCost = db.query(
            "SELECT `purchaseCostPerPiecePaise` FROM `product_batches` WHERE `id` = ? LIMIT 1",
            arrayOf<Any>(row.batchId)
          ).use { bc -> if (bc.moveToFirst()) bc.getLong(0) else 0L }
          batchCost * row.qty.toLong()
        }

        val restoredCogs = if (row.restoredToSaleable) costConsumed else 0L
        val nonSaleableCogs = if (row.restoredToSaleable) 0L else costConsumed

        db.execSQL(
          """
          UPDATE `sales_return_items`
          SET `costConsumedPaise` = ?,
              `costRestoredToSaleablePaise` = ?,
              `costNonSaleablePaise` = ?
          WHERE `id` = ?
          """.trimIndent(),
          arrayOf<Any>(costConsumed, restoredCogs, nonSaleableCogs, row.returnItemId)
        )

        if (targetItemId != null) {
          db.execSQL(
            """
            UPDATE `sales_invoice_items`
            SET `returnedQuantityPieces` = `returnedQuantityPieces` + ?,
                `returnedCreditAmountPaise` = `returnedCreditAmountPaise` + ?,
                `returnedTotalCogsConsumedPaise` = `returnedTotalCogsConsumedPaise` + ?,
                `returnedSaleableCogsRestoredPaise` = `returnedSaleableCogsRestoredPaise` + ?,
                `returnedNonSaleableCogsPaise` = `returnedNonSaleableCogsPaise` + ?
            WHERE `id` = ?
            """.trimIndent(),
            arrayOf<Any>(
              row.qty,
              row.lineTotal,
              costConsumed,
              restoredCogs,
              nonSaleableCogs,
              targetItemId
            )
          )
        }
      }
    }

    private fun backfillV5BaselinesAndReturnEvents(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        INSERT OR IGNORE INTO `financial_invoice_baselines` (
          `invoiceType`, `invoiceId`, `invoiceNumberSnapshot`, `partyType`, `partyId`,
          `partyNameSnapshot`, `originalInvoiceDate`, `originalSubtotalPaise`,
          `originalDiscountAmountPaise`, `originalAdditionalChargesPaise`,
          `originalCapitalizedChargesPaise`, `originalNonInventoryChargesPaise`,
          `originalTotalAmountPaise`, `originalCogsOrLandedCostPaise`,
          `provenance`, `lineSummaryJson`, `createdAt`
        )
        SELECT
          'SALES',
          si.`id`,
          si.`invoiceNumber`,
          'CUSTOMER',
          si.`customerId`,
          si.`partyNameSnapshot`,
          si.`invoiceDate`,
          si.`subtotalPaise`,
          si.`discountAmountPaise`,
          si.`additionalChargesPaise`,
          0,
          0,
          si.`totalAmountPaise`,
          COALESCE((SELECT SUM(sii.`allocatedCogsPaise`) FROM `sales_invoice_items` sii WHERE sii.`salesInvoiceId` = si.`id`), 0),
          CASE
            WHEN si.`revisionVersion` = 1 AND si.`invoiceStatus` = 'ACTIVE' THEN 'LEGACY_V5_UNEDITED'
            ELSE 'LEGACY_V5_PRE_EDIT_UNAVAILABLE'
          END,
          '[]',
          si.`createdAt`
        FROM `sales_invoices` si
        """.trimIndent()
      )

      db.execSQL(
        """
        INSERT OR IGNORE INTO `financial_invoice_baselines` (
          `invoiceType`, `invoiceId`, `invoiceNumberSnapshot`, `partyType`, `partyId`,
          `partyNameSnapshot`, `originalInvoiceDate`, `originalSubtotalPaise`,
          `originalDiscountAmountPaise`, `originalAdditionalChargesPaise`,
          `originalCapitalizedChargesPaise`, `originalNonInventoryChargesPaise`,
          `originalTotalAmountPaise`, `originalCogsOrLandedCostPaise`,
          `provenance`, `lineSummaryJson`, `createdAt`
        )
        SELECT
          'PURCHASE',
          pi.`id`,
          pi.`invoiceNumber`,
          'SUPPLIER',
          pi.`supplierId`,
          pi.`partyNameSnapshot`,
          pi.`invoiceDate`,
          pi.`subtotalPaise`,
          pi.`discountAmountPaise`,
          pi.`additionalChargesPaise`,
          pi.`capitalizedAcquisitionChargesPaise`,
          pi.`nonInventoryChargesPaise`,
          pi.`totalAmountPaise`,
          COALESCE((SELECT SUM(pii.`effectiveLandedTotalCostPaise`) FROM `purchase_invoice_items` pii WHERE pii.`purchaseInvoiceId` = pi.`id`), 0),
          CASE
            WHEN pi.`revisionVersion` = 1 AND pi.`invoiceStatus` = 'ACTIVE' THEN 'LEGACY_V5_UNEDITED'
            ELSE 'LEGACY_V5_PRE_EDIT_UNAVAILABLE'
          END,
          '[]',
          pi.`createdAt`
        FROM `purchase_invoices` pi
        """.trimIndent()
      )

      // Verifiable V5 sales return events
      db.execSQL(
        """
        INSERT OR IGNORE INTO `financial_adjustment_events` (
          `eventType`, `sourceEntityType`, `sourceEntityId`, `relatedPartyType`, `relatedPartyId`,
          `effectiveDate`, `originalTransactionDate`, `revenueDeltaPaise`, `purchaseDeltaPaise`,
          `cogsDeltaPaise`, `nonInventoryExpenseDeltaPaise`, `reason`, `operationReference`,
          `idempotencyKey`, `createdAt`
        )
        SELECT
          'SALE_RETURN',
          'SALES_RETURN',
          sr.`id`,
          'CUSTOMER',
          sr.`customerId`,
          sr.`returnDate`,
          COALESCE((SELECT si.`invoiceDate` FROM `sales_invoices` si WHERE si.`id` = sr.`salesInvoiceId`), sr.`returnDate`),
          -sr.`totalReturnAmountPaise`,
          0,
          -COALESCE((SELECT SUM(sri.`costRestoredToSaleablePaise`) FROM `sales_return_items` sri WHERE sri.`salesReturnId` = sr.`id`), 0),
          0,
          sr.`reason`,
          sr.`returnNumber`,
          'legacy-v5-sr-' || sr.`id`,
          sr.`createdAt`
        FROM `sales_returns` sr
        """.trimIndent()
      )

      // Verifiable V5 purchase return events
      db.execSQL(
        """
        INSERT OR IGNORE INTO `financial_adjustment_events` (
          `eventType`, `sourceEntityType`, `sourceEntityId`, `relatedPartyType`, `relatedPartyId`,
          `effectiveDate`, `originalTransactionDate`, `revenueDeltaPaise`, `purchaseDeltaPaise`,
          `cogsDeltaPaise`, `nonInventoryExpenseDeltaPaise`, `reason`, `operationReference`,
          `idempotencyKey`, `createdAt`
        )
        SELECT
          'PURCHASE_RETURN',
          'PURCHASE_RETURN',
          pr.`id`,
          'SUPPLIER',
          pr.`supplierId`,
          pr.`returnDate`,
          COALESCE((SELECT pi.`invoiceDate` FROM `purchase_invoices` pi WHERE pi.`id` = pr.`purchaseInvoiceId`), pr.`returnDate`),
          0,
          -pr.`totalReturnAmountPaise`,
          0,
          0,
          pr.`reason`,
          pr.`returnNumber`,
          'legacy-v5-pr-' || pr.`id`,
          pr.`createdAt`
        FROM `purchase_returns` pr
        """.trimIndent()
      )
    }

    private fun allocateProRataDeterministic(totalToAllocate: Long, weights: List<Long>): List<Long> {
      if (weights.isEmpty()) return emptyList()
      if (totalToAllocate <= 0L) return List(weights.size) { 0L }
      val totalWeight = weights.sumOf { it.coerceAtLeast(0L) }
      if (totalWeight <= 0L) {
        val count = weights.size.toLong()
        val base = totalToAllocate / count
        var rem = (totalToAllocate % count).toInt()
        return List(weights.size) { idx ->
          if (idx < rem) base + 1L else base
        }
      }
      val totalBig = BigInteger.valueOf(totalToAllocate)
      val weightSumBig = BigInteger.valueOf(totalWeight)
      val floors = LongArray(weights.size)
      val remainders = Array(weights.size) { idx -> idx to BigInteger.ZERO }
      var sumFloor = 0L
      weights.forEachIndexed { idx, w ->
        val safeW = BigInteger.valueOf(w.coerceAtLeast(0L))
        val prod = totalBig.multiply(safeW)
        val divRem = prod.divideAndRemainder(weightSumBig)
        val fl = divRem[0].toLong()
        floors[idx] = fl
        sumFloor += fl
        remainders[idx] = idx to divRem[1]
      }
      var leftover = (totalToAllocate - sumFloor).toInt()
      if (leftover > 0) {
        val sorted = remainders.sortedWith(
          compareByDescending<Pair<Int, BigInteger>> { it.second }.thenBy { it.first }
        )
        var i = 0
        while (leftover > 0 && i < sorted.size) {
          floors[sorted[i].first] += 1L
          leftover--
          i++
        }
      }
      return floors.toList()
    }
  }

  val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `operation_boundary_journal` (
          `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
          `operationKey` TEXT NOT NULL,
          `operationScope` TEXT NOT NULL,
          `memberKeysJson` TEXT NOT NULL,
          `expectedMemberCount` INTEGER NOT NULL,
          `syncState` TEXT NOT NULL,
          `committedAtMs` INTEGER NOT NULL,
          `createdAt` INTEGER NOT NULL
        )
        """.trimIndent()
      )
      db.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_operation_boundary_journal_operationKey` " +
          "ON `operation_boundary_journal` (`operationKey`)"
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_operation_boundary_journal_syncState_createdAt` " +
          "ON `operation_boundary_journal` (`syncState`, `createdAt`)"
      )
    }
  }
}

