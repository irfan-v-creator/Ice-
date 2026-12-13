package com.example.service

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.domain.engine.AccountStatementReport
import com.example.domain.engine.AuthoritativePeriodReport
import com.example.domain.engine.BusinessReportEngine
import com.example.domain.engine.FefoInventoryEngine
import com.example.domain.engine.LegacyDataLimitations
import com.example.domain.engine.ProductSalesPerformance
import com.example.domain.engine.ProfitLossSummary
import com.example.domain.engine.ShopSalesPerformance
import com.example.domain.engine.SubledgerCalculationEngine
import com.example.domain.engine.SupplierPurchaseSummary
import com.example.domain.model.CostProvenance
import com.example.domain.model.Customer
import com.example.domain.model.PartyType
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.PurchaseInvoice
import com.example.domain.model.RefundExecutionStatus
import com.example.domain.model.RefundRecord
import com.example.domain.model.SalesInvoice
import com.example.domain.model.SubledgerEntry
import com.example.domain.model.Supplier
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipFile

enum class ExportFormat(val extension: String, val mimeType: String, val label: String) {
  PDF("pdf", "application/pdf", "PDF"),
  XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "XLSX"),
  CSV("csv", "text/csv", "CSV")
}

sealed class ExportResult {
  data class Success(
    val file: File,
    val format: ExportFormat,
    val reportTitle: String,
    val recordCount: Int
  ) : ExportResult()

  data class Error(
    val message: String,
    val cause: Throwable? = null
  ) : ExportResult()
}

internal fun interface PdfRenderBackend {
  fun render(
    file: File,
    title: String,
    subtitle: String,
    summaryCards: List<Pair<String, String>>,
    tableHeaders: List<String>,
    tableRows: List<List<String>>
  )
}

object ExportDocumentService {

  @Volatile
  private var testPdfRenderBackend: PdfRenderBackend? = null

  internal fun setPdfRenderBackendForTest(backend: PdfRenderBackend?) {
    testPdfRenderBackend = backend
  }

  private val productionPdfRenderBackend = PdfRenderBackend { file, title, subtitle, summaryCards, tableHeaders, tableRows ->
    var pdfDocument: PdfDocument? = null
    try {
      pdfDocument = PdfDocument()
      val pageWidth = 595
      val pageHeight = 842
      var pageNumber = 1

      var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
      var page = pdfDocument.startPage(pageInfo)
      var canvas = page.canvas

      val titlePaint = Paint().apply {
        color = Color.parseColor("#10283F")
        textSize = 15f
        isFakeBoldText = true
        isAntiAlias = true
      }
      val subtitlePaint = Paint().apply {
        color = Color.parseColor("#667787")
        textSize = 9f
        isAntiAlias = true
      }
      val headerPaint = Paint().apply {
        color = Color.parseColor("#10283F")
        textSize = 8.5f
        isFakeBoldText = true
        isAntiAlias = true
      }
      val textPaint = Paint().apply {
        color = Color.parseColor("#152D43")
        textSize = 8f
        isAntiAlias = true
      }
      val linePaint = Paint().apply {
        color = Color.parseColor("#E3EAED")
        strokeWidth = 0.8f
      }
      val cardBgPaint = Paint().apply {
        color = Color.parseColor("#EAF3F1")
      }
      val cardLabelPaint = Paint().apply {
        color = Color.parseColor("#397D7A")
        textSize = 7.5f
        isAntiAlias = true
      }
      val cardValPaint = Paint().apply {
        color = Color.parseColor("#10283F")
        textSize = 9.5f
        isFakeBoldText = true
        isAntiAlias = true
      }

      var currentY = 36f

      canvas.drawText("IceTrack • Ice Cream Distribution Management", 36f, currentY, subtitlePaint)
      currentY += 18f
      canvas.drawText(title, 36f, currentY, titlePaint)
      currentY += 14f
      canvas.drawText(subtitle, 36f, currentY, subtitlePaint)
      currentY += 12f
      canvas.drawLine(36f, currentY, (pageWidth - 36).toFloat(), currentY, linePaint)
      currentY += 14f

      if (summaryCards.isNotEmpty()) {
        val cardWidth = ((pageWidth - 72) - ((summaryCards.size - 1) * 8)) / summaryCards.size
        for (i in summaryCards.indices) {
          val card = summaryCards[i]
          val left = 36f + (i * (cardWidth + 8))
          val right = left + cardWidth
          val top = currentY
          val bottom = top + 34f
          canvas.drawRoundRect(left, top, right, bottom, 6f, 6f, cardBgPaint)
          canvas.drawText(card.first, left + 8f, top + 13f, cardLabelPaint)
          canvas.drawText(card.second, left + 8f, top + 26f, cardValPaint)
        }
        currentY += 44f
      }

      fun drawTableHeaders(y: Float) {
        val colWidth = (pageWidth - 72f) / tableHeaders.size.coerceAtLeast(1)
        canvas.drawRect(36f, y - 10f, (pageWidth - 36).toFloat(), y + 12f, cardBgPaint)
        for (i in tableHeaders.indices) {
          val colX = 40f + (i * colWidth)
          canvas.drawText(tableHeaders[i], colX, y + 5f, headerPaint)
        }
        canvas.drawLine(36f, y + 12f, (pageWidth - 36).toFloat(), y + 12f, linePaint)
      }

      drawTableHeaders(currentY)
      currentY += 22f

      val colWidth = (pageWidth - 72f) / tableHeaders.size.coerceAtLeast(1)
      val maxChars = (colWidth / 4.2f).toInt().coerceAtLeast(16)
      if (tableRows.isEmpty()) {
        canvas.drawText("No records found for selected period.", 40f, currentY + 8f, subtitlePaint)
      } else {
        for (row in tableRows) {
          if (currentY + 18f > pageHeight - 44f) {
            canvas.drawText("Page $pageNumber", (pageWidth - 72).toFloat(), (pageHeight - 20).toFloat(), subtitlePaint)
            pdfDocument.finishPage(page)
            pageNumber++
            pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
            page = pdfDocument.startPage(pageInfo)
            canvas = page.canvas
            currentY = 36f
            drawTableHeaders(currentY)
            currentY += 22f
          }

          for (c in row.indices) {
            val text = if (c < row.size) row[c] else ""
            val colX = 40f + (c * colWidth)
            val truncated = if (text.length > maxChars) text.take(maxChars - 2) + ".." else text
            canvas.drawText(truncated, colX, currentY + 8f, textPaint)
          }
          canvas.drawLine(36f, currentY + 12f, (pageWidth - 36).toFloat(), currentY + 12f, linePaint)
          currentY += 18f
        }
      }
      canvas.drawText("Page $pageNumber", (pageWidth - 72).toFloat(), (pageHeight - 20).toFloat(), subtitlePaint)

      pdfDocument.finishPage(page)
      FileOutputStream(file).use { pdfDocument.writeTo(it) }
    } catch (e: IOException) {
      throw e
    } catch (e: Throwable) {
      throw IOException("Failed to generate PDF: ${e.message ?: e::class.java.simpleName}", e)
    } finally {
      try {
        pdfDocument?.close()
      } catch (_: Throwable) {
      }
    }
  }

  private fun csvCell(raw: String): String {
    val noBreaks = raw.replace("\r\n", " ").replace("\r", " ").replace("\n", " ")
    val trimmedLeading = noBreaks.trimStart()
    val isSignedNumeric = Regex("^-\\s*[0-9,]+(\\.[0-9]+)?$").matches(trimmedLeading)
    val normalized = if (isSignedNumeric && trimmedLeading.startsWith("- ")) {
      "-${trimmedLeading.drop(2).trimStart()}"
    } else if (isSignedNumeric && noBreaks.startsWith(" ")) {
      trimmedLeading
    } else {
      noBreaks
    }
    val startsWithDangerousFormula = noBreaks.isNotEmpty() && (
      noBreaks[0] == '\t' ||
        (trimmedLeading.isNotEmpty() && (
          trimmedLeading[0] == '=' ||
            trimmedLeading[0] == '+' ||
            trimmedLeading[0] == '@' ||
            (trimmedLeading[0] == '-' && !isSignedNumeric)
          ))
      )
    val neutralized = if (startsWithDangerousFormula) {
      "'$normalized"
    } else {
      normalized
    }
    val escaped = neutralized.replace("\"", "\"\"")
    return "\"$escaped\""
  }

  private fun partyDisplayName(name: String, isActive: Boolean): String {
    return if (isActive || name.endsWith("(Archived)")) name else "$name (Archived)"
  }

  private fun resolveExportDir(context: Context?, overrideDir: File? = null): File {
    val base = overrideDir
      ?: if (context != null) File(context.cacheDir, "exports")
      else File(System.getProperty("java.io.tmpdir"), "icetrack_exports")
    if (base.exists() && !base.isDirectory) {
      throw IOException("Export path is not a directory: ${base.absolutePath}")
    }
    if (!base.exists() && !base.mkdirs()) {
      throw IOException("Unable to create export directory: ${base.absolutePath}")
    }
    if (!base.canWrite()) {
      throw IOException("Export directory is not writable: ${base.absolutePath}")
    }
    return base
  }

  private fun writeCsvFile(
    context: Context?,
    fileName: String,
    content: String,
    overrideDir: File? = null
  ): File {
    val dir = resolveExportDir(context, overrideDir)
    val file = File(dir, fileName)
    file.writeText(content, Charsets.UTF_8)
    if (!validateExportedFile(file, ExportFormat.CSV)) {
      throw IOException("Exported CSV failed validation: ${file.name}")
    }
    return file
  }

  private fun writeXlsxFile(
    context: Context?,
    fileName: String,
    sheets: List<XlsxSheet>,
    overrideDir: File? = null
  ): File {
    val dir = resolveExportDir(context, overrideDir)
    val file = File(dir, fileName)
    XlsxWorkbookWriter.writeWorkbook(file, sheets)
    if (!validateExportedFile(file, ExportFormat.XLSX)) {
      throw IOException("Exported XLSX failed integrity validation: ${file.name}")
    }
    return file
  }

  fun validateExportedFile(file: File, format: ExportFormat): Boolean {
    if (!file.exists() || !file.isFile || file.length() <= 0L) return false
    return when (format) {
      ExportFormat.CSV -> {
        val text = file.readText(Charsets.UTF_8)
        text.isNotBlank() && text.contains(",")
      }
      ExportFormat.PDF -> {
        val header = ByteArray(5)
        file.inputStream().use { input ->
          val read = input.read(header)
          read >= 4 && String(header, 0, 4, Charsets.US_ASCII) == "%PDF"
        }
      }
      ExportFormat.XLSX -> {
        try {
          ZipFile(file).use { zip ->
            zip.getEntry("[Content_Types].xml") != null &&
              zip.getEntry("xl/workbook.xml") != null &&
              zip.getEntry("xl/worksheets/sheet1.xml") != null
          }
        } catch (_: Exception) {
          false
        }
      }
    }
  }

  // ==========================================
  // 1. PROFIT & LOSS STATEMENT (CSV, XLSX, PDF)
  // ==========================================

  fun generateProfitLossCsv(
    summary: ProfitLossSummary,
    dateFilter: String = "All Time",
    authoritativeReport: AuthoritativePeriodReport? = null
  ): String {
    val sb = StringBuilder()
    sb.append("IceTrack - Business Profit & Loss Statement\n")
    sb.append("Filter Period,${csvCell(dateFilter)}\n\n")
    sb.append("Metric,Amount (INR),Notes\n")
    sb.append("Total Sales Revenue,${csvCell(SubledgerCalculationEngine.formatPaise(summary.totalSalesRevenuePaise, false))},Net accrual sales after effective-date adjustments\n")
    sb.append("Cost of Goods Sold (COGS),${csvCell(SubledgerCalculationEngine.formatPaise(summary.totalCogsPaise, false))},Based on actual batch landed costs & saleable returns\n")
    sb.append("Gross Profit,${csvCell(SubledgerCalculationEngine.formatPaise(summary.grossProfitPaise, false))},Revenue minus COGS\n")
    sb.append("Operating Expenses,${csvCell(SubledgerCalculationEngine.formatPaise(summary.totalOperatingExpensesPaise, false))},Fuel vehicle cold storage and labour\n")
    if (summary.nonInventoryPurchaseChargesPaise != 0L) {
      sb.append("Non-Inventory Supplier Charges,${csvCell(SubledgerCalculationEngine.formatPaise(summary.nonInventoryPurchaseChargesPaise, false))},Freight & supplier non-inventory expenses\n")
    }
    sb.append("Net Business Profit,${csvCell(SubledgerCalculationEngine.formatPaise(summary.netProfitPaise, false))},Final net profit after operating & non-inventory expenses\n")
    sb.append("Total Pieces Sold,${summary.totalPiecesSold},Net pieces after returns & cancellations\n")
    sb.append("Total Invoices,${summary.invoiceCount},Active invoices in period\n")

    if (summary.usesAuthoritativeBaselineModel || summary.adjustmentEventCount > 0 || authoritativeReport != null) {
      sb.append("\n--- EFFECTIVE-DATE REVENUE & COGS BRIDGE ---\n")
      sb.append("Component,Amount (INR),Notes\n")
      sb.append("Original Baseline Sales,${csvCell(SubledgerCalculationEngine.formatPaise(summary.baselineSalesRevenuePaise, false))},${summary.baselineInvoiceCount} invoice(s) on original date\n")
      sb.append("Sales Adjustment Delta,${csvCell(SubledgerCalculationEngine.formatPaise(summary.salesAdjustmentDeltaPaise, false))},Edits/Cancellations/Returns on effective date\n")
      sb.append("Sales Return Delta,${csvCell(SubledgerCalculationEngine.formatPaise(summary.salesReturnDeltaPaise, false))},Effective-date returns\n")
      sb.append("Sales Edit Delta,${csvCell(SubledgerCalculationEngine.formatPaise(summary.salesEditDeltaPaise, false))},Effective-date edits\n")
      sb.append("Sales Cancellation Delta,${csvCell(SubledgerCalculationEngine.formatPaise(summary.salesCancelDeltaPaise, false))},Effective-date cancellations\n")
      sb.append("Baseline COGS,${csvCell(SubledgerCalculationEngine.formatPaise(summary.baselineCogsPaise, false))},Original dispatched batch cost\n")
      sb.append("COGS Adjustment Delta,${csvCell(SubledgerCalculationEngine.formatPaise(summary.cogsAdjustmentDeltaPaise, false))},Saleable returns/edits/cancels\n")
    }

    authoritativeReport?.let { rep ->
      sb.append("\n--- CASH FLOW SUMMARY (SEPARATE FROM ACCRUAL REVENUE) ---\n")
      sb.append("Cash Metric,Amount (INR),Notes\n")
      sb.append("Customer Cash Receipts,${csvCell(SubledgerCalculationEngine.formatPaise(rep.cashFlow.customerCashReceiptsPaise, false))},Net cash receipts on entry and reversal effective dates (excludes advance consumption)\n")
      sb.append("Supplier Cash Payments,${csvCell(SubledgerCalculationEngine.formatPaise(rep.cashFlow.supplierCashPaymentsPaise, false))},Net supplier payments on entry and reversal effective dates\n")
      sb.append("Customer Refunds Paid Out,${csvCell(SubledgerCalculationEngine.formatPaise(rep.cashFlow.customerRefundsPaidPaise, false))},Executed cash refund payouts\n")
      sb.append("Pending Customer Refunds,${csvCell(SubledgerCalculationEngine.formatPaise(rep.cashFlow.pendingCustomerRefundsPaise, false))},Recorded liability pending payout\n")
      sb.append("Supplier Refunds Collected,${csvCell(SubledgerCalculationEngine.formatPaise(rep.cashFlow.supplierRefundsCollectedPaise, false))},Executed supplier refund receipts\n")

      if (rep.adjustmentLines.isNotEmpty()) {
        sb.append("\n--- EFFECTIVE-DATE ADJUSTMENT EVENTS (${rep.adjustmentLines.size}) ---\n")
        sb.append("Effective Date,Original Date,Type,Reference,Party,Revenue Delta (INR),Purchase Delta (INR),COGS Delta (INR),Non-Inv Delta (INR),Reason\n")
        rep.adjustmentLines.forEach { ev ->
          sb.append(
            "${csvCell(SubledgerCalculationEngine.formatDate(ev.effectiveDate))}," +
              "${csvCell(SubledgerCalculationEngine.formatDate(ev.originalTransactionDate))}," +
              "${csvCell(ev.eventType.displayName)}," +
              "${csvCell(ev.operationReference)}," +
              "${csvCell(ev.partyName)}," +
              "${csvCell(SubledgerCalculationEngine.formatPaise(ev.revenueDeltaPaise, false))}," +
              "${csvCell(SubledgerCalculationEngine.formatPaise(ev.purchaseDeltaPaise, false))}," +
              "${csvCell(SubledgerCalculationEngine.formatPaise(ev.cogsDeltaPaise, false))}," +
              "${csvCell(SubledgerCalculationEngine.formatPaise(ev.nonInventoryExpenseDeltaPaise, false))}," +
              "${csvCell(ev.reason)}\n"
          )
        }
      }

      if (rep.legacyLimitations.hasAnyLimitations) {
        sb.append("\n--- LEGACY DATA LIMITATIONS DISCLOSURE ---\n")
        sb.append("Limitation,Details\n")
        rep.legacyLimitations.toDisclosureMessages().forEach { msg ->
          sb.append("V5 Legacy Disclosure,${csvCell(msg)}\n")
        }
      }
    }
    return sb.toString()
  }

  fun exportProfitLossCsvFile(
    context: Context?,
    summary: ProfitLossSummary,
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File = writeCsvFile(
    context = context,
    fileName = "IceTrack_ProfitLoss_${System.currentTimeMillis()}.csv",
    content = generateProfitLossCsv(summary, dateFilter, authoritativeReport),
    overrideDir = overrideDir
  )

  fun generateProfitLossXlsx(
    context: Context?,
    summary: ProfitLossSummary,
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File {
    val plRows = mutableListOf(
      listOf(XlsxCell.Text("Original Baseline Sales Revenue"), XlsxCell.Currency(summary.baselineSalesRevenuePaise), XlsxCell.Text("Anchored to original invoice date (${summary.baselineInvoiceCount} bills)")),
      listOf(XlsxCell.Text("Effective-Date Sales Adjustments"), XlsxCell.Currency(summary.salesAdjustmentDeltaPaise), XlsxCell.Text("Edits (${SubledgerCalculationEngine.formatPaise(summary.salesEditDeltaPaise)}), Cancels (${SubledgerCalculationEngine.formatPaise(summary.salesCancelDeltaPaise)}), Returns (${SubledgerCalculationEngine.formatPaise(summary.salesReturnDeltaPaise)})")),
      listOf(XlsxCell.Text("Total Sales Revenue", isBold = true), XlsxCell.Currency(summary.totalSalesRevenuePaise, isBold = true), XlsxCell.Text("Net accrual sales in period (can be negative for return-only days)")),
      listOf(XlsxCell.Text("Cost of Goods Sold (COGS)"), XlsxCell.Currency(summary.totalCogsPaise), XlsxCell.Text("Baseline ${SubledgerCalculationEngine.formatPaise(summary.baselineCogsPaise)} + Adjustments ${SubledgerCalculationEngine.formatPaise(summary.cogsAdjustmentDeltaPaise)}")),
      listOf(XlsxCell.Text("Gross Profit", isBold = true), XlsxCell.Currency(summary.grossProfitPaise, isBold = true), XlsxCell.Text("Sales Revenue minus Batch COGS")),
      listOf(XlsxCell.Text("Operating Expenses"), XlsxCell.Currency(summary.totalOperatingExpensesPaise), XlsxCell.Text("Fuel, cold storage, maintenance & labour"))
    )
    if (summary.nonInventoryPurchaseChargesPaise != 0L) {
      plRows.add(
        listOf(
          XlsxCell.Text("Non-Inventory Supplier Charges"),
          XlsxCell.Currency(summary.nonInventoryPurchaseChargesPaise),
          XlsxCell.Text("Expensed supplier freight & misc charges (not duplicated in Expenses)")
        )
      )
    }
    plRows.add(listOf(XlsxCell.Text("Active Invoices Count"), XlsxCell.WholeNumber(summary.invoiceCount.toLong()), XlsxCell.Text("Active sales invoices")))
    plRows.add(listOf(XlsxCell.Text("Net Volume Sold (Pieces)"), XlsxCell.WholeNumber(summary.totalPiecesSold.toLong()), XlsxCell.Text("Fundamental pieces net of returns")))

    val plSheet = XlsxSheet(
      name = "Profit & Loss",
      titleBanner = "IceTrack - Business Profit & Loss Statement",
      subtitleBanner = "Period: $dateFilter | Effective-Date Baseline & Batch COGS Accounting",
      headers = listOf("Financial Metric", "Amount (INR)", "Operational Notes"),
      rows = plRows,
      footerRows = listOf(
        listOf(XlsxCell.Text("Net Business Profit / (Loss)"), XlsxCell.Currency(summary.netProfitPaise), XlsxCell.Text("Gross Profit minus Operating & Non-Inventory Charges"))
      )
    )

    val sheets = mutableListOf(plSheet)

    authoritativeReport?.let { rep ->
      val cashRows = mutableListOf(
        listOf(XlsxCell.Text("Customer Cash Receipts"), XlsxCell.Currency(rep.cashFlow.customerCashReceiptsPaise), XlsxCell.Text("Net cash/UPI/bank receipts on entry and reversal effective dates (excludes advance consumption)")),
        listOf(XlsxCell.Text("Supplier Cash Payments"), XlsxCell.Currency(rep.cashFlow.supplierCashPaymentsPaise), XlsxCell.Text("Net supplier payments on entry and reversal effective dates")),
        listOf(XlsxCell.Text("Customer Refunds Paid Out"), XlsxCell.Currency(rep.cashFlow.customerRefundsPaidPaise), XlsxCell.Text("Executed cash refund payouts")),
        listOf(XlsxCell.Text("Supplier Refunds Collected"), XlsxCell.Currency(rep.cashFlow.supplierRefundsCollectedPaise), XlsxCell.Text("Executed supplier refund receipts")),
        listOf(XlsxCell.Text("Pending Customer Refund Liability"), XlsxCell.Currency(rep.cashFlow.pendingCustomerRefundsPaise), XlsxCell.Text("Recorded refund obligation awaiting payout")),
        listOf(XlsxCell.Text("Operating Cash Expenses"), XlsxCell.Currency(rep.cashFlow.operatingCashExpensesPaise), XlsxCell.Text("Active operating expenses in period"))
      )
      rep.legacyLimitations.toDisclosureMessages().forEach { msg ->
        cashRows.add(listOf(XlsxCell.Text("Legacy Disclosure"), XlsxCell.Currency(0L), XlsxCell.Text(msg)))
      }
      sheets.add(
        XlsxSheet(
          name = "Cash Flow & Notes",
          titleBanner = "IceTrack - Cash Flow Separation & Legacy Disclosures",
          subtitleBanner = "Period: $dateFilter",
          headers = listOf("Cash / Disclosure Item", "Amount (INR)", "Notes"),
          rows = cashRows
        )
      )

      if (rep.adjustmentLines.isNotEmpty()) {
        sheets.add(
          XlsxSheet(
            name = "Adjustment Events",
            titleBanner = "IceTrack - Effective-Date Adjustment Events",
            subtitleBanner = "Period: $dateFilter | Events: ${rep.adjustmentLines.size}",
            headers = listOf("Effective Date", "Orig Date", "Type", "Reference", "Party", "Rev Delta (INR)", "Purch Delta (INR)", "COGS Delta (INR)", "Reason"),
            rows = rep.adjustmentLines.map { ev ->
              listOf(
                XlsxCell.Text(SubledgerCalculationEngine.formatDate(ev.effectiveDate)),
                XlsxCell.Text(SubledgerCalculationEngine.formatDate(ev.originalTransactionDate)),
                XlsxCell.Text(ev.eventType.displayName),
                XlsxCell.Text(ev.operationReference),
                XlsxCell.Text(ev.partyName),
                XlsxCell.Currency(ev.revenueDeltaPaise),
                XlsxCell.Currency(ev.purchaseDeltaPaise),
                XlsxCell.Currency(ev.cogsDeltaPaise),
                XlsxCell.Text(ev.reason)
              )
            }
          )
        )
      }
    }

    return writeXlsxFile(
      context = context,
      fileName = "IceTrack_ProfitLoss_${System.currentTimeMillis()}.xlsx",
      sheets = sheets,
      overrideDir = overrideDir
    )
  }

  fun generateProfitLossPdf(
    context: Context?,
    summary: ProfitLossSummary,
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File {
    val headers = listOf("Metric", "Amount (INR)", "Operational Notes")
    val rows = mutableListOf(
      listOf("Baseline Sales", SubledgerCalculationEngine.formatPaise(summary.baselineSalesRevenuePaise), "Original invoice dates (${summary.baselineInvoiceCount} bills)"),
      listOf("Sales Adjustments", SubledgerCalculationEngine.formatPaise(summary.salesAdjustmentDeltaPaise), "Edits/Cancels/Returns (${summary.adjustmentEventCount} events)"),
      listOf("Total Sales Revenue", SubledgerCalculationEngine.formatPaise(summary.totalSalesRevenuePaise), "Net accrual revenue in period"),
      listOf("Cost of Goods Sold (COGS)", SubledgerCalculationEngine.formatPaise(summary.totalCogsPaise), "Actual batch costs net of saleable returns"),
      listOf("Gross Profit", SubledgerCalculationEngine.formatPaise(summary.grossProfitPaise), "Trading profit before expenses"),
      listOf("Operating Expenses", SubledgerCalculationEngine.formatPaise(summary.totalOperatingExpensesPaise), "Fuel, electricity, vehicle service, rent")
    )
    if (summary.nonInventoryPurchaseChargesPaise != 0L) {
      rows.add(
        listOf("Non-Inv Charges", SubledgerCalculationEngine.formatPaise(summary.nonInventoryPurchaseChargesPaise), "Supplier non-inventory charges")
      )
    }
    rows.add(listOf("Net Operating Profit", SubledgerCalculationEngine.formatPaise(summary.netProfitPaise), "True bottom-line business profit"))
    rows.add(listOf("Net Pieces Sold", "${summary.totalPiecesSold} Pieces", "Net pieces across units"))
    rows.add(listOf("Active Invoices", "${summary.invoiceCount} Bills", "Active sales invoices"))

    authoritativeReport?.let { rep ->
      rows.add(listOf("Customer Cash Receipts", SubledgerCalculationEngine.formatPaise(rep.cashFlow.customerCashReceiptsPaise), "Cash/UPI/Bank receipts (not accrual sales)"))
      rows.add(listOf("Supplier Cash Payments", SubledgerCalculationEngine.formatPaise(rep.cashFlow.supplierCashPaymentsPaise), "Cash/UPI/Bank payouts to suppliers"))
      if (rep.cashFlow.customerRefundsPaidPaise > 0L) {
        rows.add(listOf("Customer Refunds Paid", SubledgerCalculationEngine.formatPaise(rep.cashFlow.customerRefundsPaidPaise), "Executed cash refund payouts"))
      }
      if (rep.cashFlow.pendingCustomerRefundsPaise > 0L) {
        rows.add(listOf("Pending Refunds", SubledgerCalculationEngine.formatPaise(rep.cashFlow.pendingCustomerRefundsPaise), "Recorded customer refund liabilities"))
      }
      rep.legacyLimitations.toDisclosureMessages().forEach { msg ->
        rows.add(listOf("Legacy Note", "V5 Disclosure", msg))
      }
    }

    val cards = listOf(
      "Net Revenue" to SubledgerCalculationEngine.formatPaise(summary.totalSalesRevenuePaise),
      "Net COGS" to SubledgerCalculationEngine.formatPaise(summary.totalCogsPaise),
      "Gross Profit" to SubledgerCalculationEngine.formatPaise(summary.grossProfitPaise),
      "Net Profit" to SubledgerCalculationEngine.formatPaise(summary.netProfitPaise)
    )
    return renderPdfSafely(
      context = context,
      fileName = "IceTrack_ProfitLoss_${System.currentTimeMillis()}.pdf",
      title = "Profit & Loss Statement",
      subtitle = "Period: $dateFilter • Authoritative Effective-Date & Batch COGS Accounting",
      tableHeaders = headers,
      tableRows = rows,
      summaryCards = cards,
      overrideDir = overrideDir
    )
  }

  // ==========================================
  // 2. SALES REPORTS (CSV, XLSX, PDF)
  // ==========================================

  fun generateSalesReportCsv(
    salesInvoices: List<SalesInvoice>,
    customers: Map<Long, String>,
    productSales: List<ProductSalesPerformance>,
    shopSales: List<ShopSalesPerformance> = emptyList(),
    dateFilter: String = "All Time",
    authoritativeReport: AuthoritativePeriodReport? = null
  ): String {
    val sb = StringBuilder()
    sb.append("IceTrack - Sales & Invoicing Performance Report\n")
    sb.append("Filter Period,${csvCell(dateFilter)}\n\n")

    authoritativeReport?.let { rep ->
      sb.append("--- AUTHORITATIVE PERIOD REVENUE SUMMARY ---\n")
      sb.append("Baseline Sales (Original Dates),${csvCell(SubledgerCalculationEngine.formatPaise(rep.profitLoss.baselineSalesRevenuePaise, false))}\n")
      sb.append("Effective-Date Sales Adjustments,${csvCell(SubledgerCalculationEngine.formatPaise(rep.profitLoss.salesAdjustmentDeltaPaise, false))}\n")
      sb.append("Net Accrual Sales Revenue,${csvCell(SubledgerCalculationEngine.formatPaise(rep.profitLoss.totalSalesRevenuePaise, false))}\n")
      sb.append("Customer Cash Receipts,${csvCell(SubledgerCalculationEngine.formatPaise(rep.cashFlow.customerCashReceiptsPaise, false))}\n\n")
    }

    sb.append("--- SALES INVOICES ---\n")
    sb.append("Date,Invoice Number,Customer Shop,Total (INR),Paid (INR),Balance Due (INR),Payment Status,Payment Method\n")
    for (inv in salesInvoices) {
      val custName = customers[inv.customerId] ?: "Customer #${inv.customerId}"
      val date = SubledgerCalculationEngine.formatDate(inv.invoiceDate)
      val total = SubledgerCalculationEngine.formatPaise(inv.totalAmountPaise, false)
      val paid = SubledgerCalculationEngine.formatPaise(inv.paidAmountPaise, false)
      val due = SubledgerCalculationEngine.formatPaise(inv.balanceDuePaise, false)
      val method = inv.paymentMethod?.displayName ?: "Credit / Unpaid"
      sb.append("${csvCell(date)},${csvCell(inv.invoiceNumber)},${csvCell(custName)},${csvCell(total)},${csvCell(paid)},${csvCell(due)},${csvCell(inv.paymentStatus.displayName)},${csvCell(method)}\n")
    }
    val sumTotal = salesInvoices.sumOf { it.totalAmountPaise }
    val sumPaid = salesInvoices.sumOf { it.paidAmountPaise }
    val sumDue = salesInvoices.sumOf { it.balanceDuePaise }
    sb.append("TOTAL (${salesInvoices.size} Bills),,,${csvCell(SubledgerCalculationEngine.formatPaise(sumTotal, false))},${csvCell(SubledgerCalculationEngine.formatPaise(sumPaid, false))},${csvCell(SubledgerCalculationEngine.formatPaise(sumDue, false))},,\n")

    if (productSales.isNotEmpty()) {
      sb.append("\n--- PRODUCT SALES PERFORMANCE ---\n")
      sb.append("Product Name,Pieces Sold,Revenue (INR),Batch COGS (INR),Gross Margin (INR)\n")
      for (ps in productSales) {
        val rev = SubledgerCalculationEngine.formatPaise(ps.totalRevenuePaise, false)
        val cogs = SubledgerCalculationEngine.formatPaise(ps.totalCogsPaise, false)
        val profit = SubledgerCalculationEngine.formatPaise(ps.grossProfitPaise, false)
        sb.append("${csvCell(ps.productName)},${ps.totalPiecesSold},${csvCell(rev)},${csvCell(cogs)},${csvCell(profit)}\n")
      }
    }

    if (shopSales.isNotEmpty()) {
      sb.append("\n--- SHOP-WISE BILLING SUMMARY ---\n")
      sb.append("Shop Name,Invoices Count,Total Sales (INR),Total Paid (INR),Outstanding Dues (INR)\n")
      for (ss in shopSales) {
        val total = SubledgerCalculationEngine.formatPaise(ss.totalSalesPaise, false)
        val paid = SubledgerCalculationEngine.formatPaise(ss.paidAmountPaise, false)
        val due = SubledgerCalculationEngine.formatPaise(ss.outstandingDuesPaise, false)
        sb.append("${csvCell(ss.shopName)},${ss.invoiceCount},${csvCell(total)},${csvCell(paid)},${csvCell(due)}\n")
      }
    }

    authoritativeReport?.adjustmentLines?.filter { it.revenueDeltaPaise != 0L }?.takeIf { it.isNotEmpty() }?.let { salesAdj ->
      sb.append("\n--- EFFECTIVE-DATE SALES ADJUSTMENTS ---\n")
      sb.append("Effective Date,Reference,Type,Party,Revenue Delta (INR),Reason\n")
      salesAdj.forEach { ev ->
        sb.append(
          "${csvCell(SubledgerCalculationEngine.formatDate(ev.effectiveDate))}," +
            "${csvCell(ev.operationReference)},${csvCell(ev.eventType.displayName)}," +
            "${csvCell(ev.partyName)},${csvCell(SubledgerCalculationEngine.formatPaise(ev.revenueDeltaPaise, false))},${csvCell(ev.reason)}\n"
        )
      }
    }

    return sb.toString()
  }

  fun exportSalesReportCsvFile(
    context: Context?,
    salesInvoices: List<SalesInvoice>,
    customers: Map<Long, String>,
    productSales: List<ProductSalesPerformance>,
    shopSales: List<ShopSalesPerformance> = emptyList(),
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File = writeCsvFile(
    context = context,
    fileName = "IceTrack_SalesReport_${System.currentTimeMillis()}.csv",
    content = generateSalesReportCsv(salesInvoices, customers, productSales, shopSales, dateFilter, authoritativeReport),
    overrideDir = overrideDir
  )

  fun generateSalesReportXlsx(
    context: Context?,
    salesInvoices: List<SalesInvoice>,
    customers: Map<Long, String>,
    productSales: List<ProductSalesPerformance>,
    shopSales: List<ShopSalesPerformance> = emptyList(),
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File {
    val totalRevenue = salesInvoices.sumOf { it.totalAmountPaise }
    val totalCollected = salesInvoices.sumOf { it.paidAmountPaise }
    val totalDues = salesInvoices.sumOf { it.balanceDuePaise }

    val footerRows = mutableListOf(
      listOf(
        XlsxCell.Text("ACTIVE INVOICES TOTAL"),
        XlsxCell.WholeNumber(salesInvoices.size.toLong()),
        XlsxCell.Text("Bills"),
        XlsxCell.Currency(totalRevenue),
        XlsxCell.Currency(totalCollected),
        XlsxCell.Currency(totalDues),
        XlsxCell.Text(""),
        XlsxCell.Text("")
      )
    )
    authoritativeReport?.let { rep ->
      footerRows.add(
        listOf(
          XlsxCell.Text("NET PERIOD REVENUE (WITH ADJUSTMENTS)"),
          XlsxCell.WholeNumber(rep.profitLoss.adjustmentEventCount.toLong()),
          XlsxCell.Text("Adjustments"),
          XlsxCell.Currency(rep.profitLoss.totalSalesRevenuePaise),
          XlsxCell.Currency(rep.cashFlow.customerCashReceiptsPaise),
          XlsxCell.Currency(rep.profitLoss.salesAdjustmentDeltaPaise),
          XlsxCell.Text("Net Accrual vs Cash"),
          XlsxCell.Text("")
        )
      )
    }

    val invoiceSheet = XlsxSheet(
      name = "Sales Invoices",
      titleBanner = "IceTrack - Sales & Invoicing Report",
      subtitleBanner = "Period: $dateFilter | Active Invoices: ${salesInvoices.size}",
      headers = listOf("Date", "Invoice #", "Customer Shop", "Total (INR)", "Paid (INR)", "Balance Due (INR)", "Status", "Method"),
      rows = salesInvoices.map { inv ->
        listOf(
          XlsxCell.Text(SubledgerCalculationEngine.formatDate(inv.invoiceDate)),
          XlsxCell.Text(inv.invoiceNumber),
          XlsxCell.Text(customers[inv.customerId] ?: "Customer #${inv.customerId}"),
          XlsxCell.Currency(inv.totalAmountPaise),
          XlsxCell.Currency(inv.paidAmountPaise),
          XlsxCell.Currency(inv.balanceDuePaise),
          XlsxCell.Text(inv.paymentStatus.displayName),
          XlsxCell.Text(inv.paymentMethod?.displayName ?: "Credit")
        )
      },
      footerRows = footerRows
    )

    val productSheet = XlsxSheet(
      name = "Product Performance",
      titleBanner = "IceTrack - Product-wise Sales & Margins",
      subtitleBanner = "Period: $dateFilter",
      headers = listOf("Product Name", "Pieces Sold", "Revenue (INR)", "Batch COGS (INR)", "Gross Profit (INR)"),
      rows = productSales.map { ps ->
        listOf(
          XlsxCell.Text(ps.productName),
          XlsxCell.WholeNumber(ps.totalPiecesSold.toLong()),
          XlsxCell.Currency(ps.totalRevenuePaise),
          XlsxCell.Currency(ps.totalCogsPaise),
          XlsxCell.Currency(ps.grossProfitPaise)
        )
      },
      footerRows = listOf(
        listOf(
          XlsxCell.Text("TOTAL"),
          XlsxCell.WholeNumber(productSales.sumOf { it.totalPiecesSold.toLong() }),
          XlsxCell.Currency(productSales.sumOf { it.totalRevenuePaise }),
          XlsxCell.Currency(productSales.sumOf { it.totalCogsPaise }),
          XlsxCell.Currency(productSales.sumOf { it.grossProfitPaise })
        )
      )
    )

    val shopSheet = XlsxSheet(
      name = "Shop Billing",
      titleBanner = "IceTrack - Shop-wise Sales & Receivables",
      subtitleBanner = "Period: $dateFilter",
      headers = listOf("Shop Name", "Bills Count", "Total Sales (INR)", "Paid (INR)", "Outstanding Due (INR)"),
      rows = shopSales.map { ss ->
        listOf(
          XlsxCell.Text(ss.shopName),
          XlsxCell.WholeNumber(ss.invoiceCount.toLong()),
          XlsxCell.Currency(ss.totalSalesPaise),
          XlsxCell.Currency(ss.paidAmountPaise),
          XlsxCell.Currency(ss.outstandingDuesPaise)
        )
      }
    )

    val sheets = mutableListOf(invoiceSheet)
    if (productSales.isNotEmpty()) sheets.add(productSheet)
    if (shopSales.isNotEmpty()) sheets.add(shopSheet)
    authoritativeReport?.adjustmentLines?.filter { it.revenueDeltaPaise != 0L }?.takeIf { it.isNotEmpty() }?.let { salesAdj ->
      sheets.add(
        XlsxSheet(
          name = "Sales Adjustments",
          titleBanner = "IceTrack - Effective-Date Sales Adjustments",
          subtitleBanner = "Period: $dateFilter",
          headers = listOf("Effective Date", "Orig Date", "Reference", "Type", "Shop", "Rev Delta (INR)", "COGS Delta (INR)", "Reason"),
          rows = salesAdj.map { ev ->
            listOf(
              XlsxCell.Text(SubledgerCalculationEngine.formatDate(ev.effectiveDate)),
              XlsxCell.Text(SubledgerCalculationEngine.formatDate(ev.originalTransactionDate)),
              XlsxCell.Text(ev.operationReference),
              XlsxCell.Text(ev.eventType.displayName),
              XlsxCell.Text(ev.partyName),
              XlsxCell.Currency(ev.revenueDeltaPaise),
              XlsxCell.Currency(ev.cogsDeltaPaise),
              XlsxCell.Text(ev.reason)
            )
          }
        )
      )
    }

    return writeXlsxFile(
      context = context,
      fileName = "IceTrack_SalesReport_${System.currentTimeMillis()}.xlsx",
      sheets = sheets,
      overrideDir = overrideDir
    )
  }

  fun generateSalesReportPdf(
    context: Context?,
    salesInvoices: List<SalesInvoice>,
    customers: Map<Long, String>,
    productSales: List<ProductSalesPerformance>,
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File {
    val headers = listOf("Date", "Invoice #", "Customer Shop", "Total", "Paid", "Due", "Status")
    val rows = salesInvoices.map { inv ->
      val custName = customers[inv.customerId] ?: "Customer #${inv.customerId}"
      listOf(
        SubledgerCalculationEngine.formatDate(inv.invoiceDate),
        inv.invoiceNumber,
        custName,
        SubledgerCalculationEngine.formatPaise(inv.totalAmountPaise),
        SubledgerCalculationEngine.formatPaise(inv.paidAmountPaise),
        SubledgerCalculationEngine.formatPaise(inv.balanceDuePaise),
        inv.paymentStatus.displayName
      )
    }.toMutableList()
    authoritativeReport?.adjustmentLines?.filter { it.revenueDeltaPaise != 0L }?.forEach { ev ->
      rows.add(
        listOf(
          SubledgerCalculationEngine.formatDate(ev.effectiveDate),
          ev.operationReference,
          ev.partyName,
          SubledgerCalculationEngine.formatPaise(ev.revenueDeltaPaise),
          "-",
          "-",
          ev.eventType.displayName
        )
      )
    }

    val netSales = authoritativeReport?.profitLoss?.totalSalesRevenuePaise ?: salesInvoices.sumOf { it.totalAmountPaise }
    val totalCollected = authoritativeReport?.cashFlow?.customerCashReceiptsPaise ?: salesInvoices.sumOf { it.paidAmountPaise }
    val totalDues = salesInvoices.sumOf { it.balanceDuePaise }
    val cards = listOf(
      "Net Revenue" to SubledgerCalculationEngine.formatPaise(netSales),
      "Cash Receipts" to SubledgerCalculationEngine.formatPaise(totalCollected),
      "Pending Dues" to SubledgerCalculationEngine.formatPaise(totalDues),
      "Active Bills" to "${salesInvoices.size}"
    )

    return renderPdfSafely(
      context = context,
      fileName = "IceTrack_SalesReport_${System.currentTimeMillis()}.pdf",
      title = "Sales & Invoicing Report",
      subtitle = "Period: $dateFilter • ${salesInvoices.size} Active Bills",
      tableHeaders = headers,
      tableRows = rows,
      summaryCards = cards,
      overrideDir = overrideDir
    )
  }

  // ==========================================
  // 3. PURCHASE REPORTS (CSV, XLSX, PDF)
  // ==========================================

  fun generatePurchaseReportCsv(
    purchases: List<PurchaseInvoice>,
    suppliers: Map<Long, String>,
    supplierSummaries: List<SupplierPurchaseSummary> = emptyList(),
    dateFilter: String = "All Time",
    authoritativeReport: AuthoritativePeriodReport? = null
  ): String {
    val sb = StringBuilder()
    sb.append("IceTrack - Purchases & Inward Stock Report\n")
    sb.append("Filter Period,${csvCell(dateFilter)}\n\n")

    authoritativeReport?.purchaseSummary?.let { ps ->
      sb.append("--- PURCHASE & CHARGES SUMMARY ---\n")
      sb.append("Baseline Purchases (Original Dates),${csvCell(SubledgerCalculationEngine.formatPaise(ps.baselinePurchasesPaise, false))}\n")
      sb.append("Effective-Date Purchase Adjustments,${csvCell(SubledgerCalculationEngine.formatPaise(ps.purchaseAdjustmentDeltaPaise, false))}\n")
      sb.append("Net Purchases,${csvCell(SubledgerCalculationEngine.formatPaise(ps.netPurchasesPaise, false))}\n")
      sb.append("Capitalized Freight & Handling,${csvCell(SubledgerCalculationEngine.formatPaise(ps.capitalizedChargesPaise, false))}\n")
      sb.append("Non-Inventory Supplier Charges,${csvCell(SubledgerCalculationEngine.formatPaise(ps.nonInventoryChargesPaise, false))}\n\n")
    }

    sb.append("--- PURCHASE BILLS ---\n")
    sb.append("Date,Bill Number,Supplier Name,Total (INR),Paid (INR),Balance Due (INR),Status,Payment Method\n")
    for (p in purchases) {
      val supName = suppliers[p.supplierId] ?: "Supplier #${p.supplierId}"
      val date = SubledgerCalculationEngine.formatDate(p.invoiceDate)
      val total = SubledgerCalculationEngine.formatPaise(p.totalAmountPaise, false)
      val paid = SubledgerCalculationEngine.formatPaise(p.paidAmountPaise, false)
      val due = SubledgerCalculationEngine.formatPaise(p.balanceDuePaise, false)
      val method = p.paymentMethod?.displayName ?: "Credit / Unpaid"
      sb.append("${csvCell(date)},${csvCell(p.invoiceNumber)},${csvCell(supName)},${csvCell(total)},${csvCell(paid)},${csvCell(due)},${csvCell(p.paymentStatus.displayName)},${csvCell(method)}\n")
    }
    val sumTotal = purchases.sumOf { it.totalAmountPaise }
    val sumPaid = purchases.sumOf { it.paidAmountPaise }
    val sumDue = purchases.sumOf { it.balanceDuePaise }
    sb.append("TOTAL (${purchases.size} Bills),,,${csvCell(SubledgerCalculationEngine.formatPaise(sumTotal, false))},${csvCell(SubledgerCalculationEngine.formatPaise(sumPaid, false))},${csvCell(SubledgerCalculationEngine.formatPaise(sumDue, false))},,\n")

    if (supplierSummaries.isNotEmpty()) {
      sb.append("\n--- SUPPLIER-WISE PURCHASE BREAKDOWN ---\n")
      sb.append("Supplier Name,Bills Count,Total Purchased (INR),Total Paid (INR),Balance Payable (INR)\n")
      for (ss in supplierSummaries) {
        val total = SubledgerCalculationEngine.formatPaise(ss.totalPurchasedPaise, false)
        val paid = SubledgerCalculationEngine.formatPaise(ss.totalPaidPaise, false)
        val payable = SubledgerCalculationEngine.formatPaise(ss.balancePayablePaise, false)
        sb.append("${csvCell(ss.supplierName)},${ss.billCount},${csvCell(total)},${csvCell(paid)},${csvCell(payable)}\n")
      }
    }

    authoritativeReport?.adjustmentLines?.filter { it.purchaseDeltaPaise != 0L || it.nonInventoryExpenseDeltaPaise != 0L }?.takeIf { it.isNotEmpty() }?.let { purAdj ->
      sb.append("\n--- EFFECTIVE-DATE PURCHASE ADJUSTMENTS ---\n")
      sb.append("Effective Date,Reference,Type,Party,Purchase Delta (INR),Non-Inv Delta (INR),Reason\n")
      purAdj.forEach { ev ->
        sb.append(
          "${csvCell(SubledgerCalculationEngine.formatDate(ev.effectiveDate))}," +
            "${csvCell(ev.operationReference)},${csvCell(ev.eventType.displayName)}," +
            "${csvCell(ev.partyName)},${csvCell(SubledgerCalculationEngine.formatPaise(ev.purchaseDeltaPaise, false))}," +
            "${csvCell(SubledgerCalculationEngine.formatPaise(ev.nonInventoryExpenseDeltaPaise, false))},${csvCell(ev.reason)}\n"
        )
      }
    }

    return sb.toString()
  }

  fun exportPurchaseReportCsvFile(
    context: Context?,
    purchases: List<PurchaseInvoice>,
    suppliers: Map<Long, String>,
    supplierSummaries: List<SupplierPurchaseSummary> = emptyList(),
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File = writeCsvFile(
    context = context,
    fileName = "IceTrack_PurchaseReport_${System.currentTimeMillis()}.csv",
    content = generatePurchaseReportCsv(purchases, suppliers, supplierSummaries, dateFilter, authoritativeReport),
    overrideDir = overrideDir
  )

  fun generatePurchaseReportXlsx(
    context: Context?,
    purchases: List<PurchaseInvoice>,
    suppliers: Map<Long, String>,
    supplierSummaries: List<SupplierPurchaseSummary> = emptyList(),
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File {
    val totalPurchases = purchases.sumOf { it.totalAmountPaise }
    val totalPaid = purchases.sumOf { it.paidAmountPaise }
    val totalPayable = purchases.sumOf { it.balanceDuePaise }

    val footerRows = mutableListOf(
      listOf(
        XlsxCell.Text("TOTAL"),
        XlsxCell.WholeNumber(purchases.size.toLong()),
        XlsxCell.Text("Bills"),
        XlsxCell.Currency(totalPurchases),
        XlsxCell.Currency(totalPaid),
        XlsxCell.Currency(totalPayable),
        XlsxCell.Text(""),
        XlsxCell.Text("")
      )
    )
    authoritativeReport?.purchaseSummary?.let { ps ->
      footerRows.add(
        listOf(
          XlsxCell.Text("NET PURCHASES / CHARGES"),
          XlsxCell.WholeNumber(ps.baselineBillCount.toLong()),
          XlsxCell.Text("Baseline"),
          XlsxCell.Currency(ps.netPurchasesPaise),
          XlsxCell.Currency(ps.capitalizedChargesPaise),
          XlsxCell.Currency(ps.nonInventoryChargesPaise),
          XlsxCell.Text("Cap vs Non-Inv"),
          XlsxCell.Text("")
        )
      )
    }

    val billsSheet = XlsxSheet(
      name = "Purchase Bills",
      titleBanner = "IceTrack - Purchases & Inward Stock Report",
      subtitleBanner = "Period: $dateFilter | Purchase Bills: ${purchases.size}",
      headers = listOf("Date", "Bill #", "Supplier Name", "Total (INR)", "Paid (INR)", "Balance Due (INR)", "Status", "Method"),
      rows = purchases.map { p ->
        listOf(
          XlsxCell.Text(SubledgerCalculationEngine.formatDate(p.invoiceDate)),
          XlsxCell.Text(p.invoiceNumber),
          XlsxCell.Text(suppliers[p.supplierId] ?: "Supplier #${p.supplierId}"),
          XlsxCell.Currency(p.totalAmountPaise),
          XlsxCell.Currency(p.paidAmountPaise),
          XlsxCell.Currency(p.balanceDuePaise),
          XlsxCell.Text(p.paymentStatus.displayName),
          XlsxCell.Text(p.paymentMethod?.displayName ?: "Credit")
        )
      },
      footerRows = footerRows
    )

    val sheets = mutableListOf(billsSheet)
    if (supplierSummaries.isNotEmpty()) {
      sheets.add(
        XlsxSheet(
          name = "Supplier Summary",
          titleBanner = "IceTrack - Supplier-wise Purchase Summary",
          subtitleBanner = "Period: $dateFilter",
          headers = listOf("Supplier Name", "Bills", "Total Purchased (INR)", "Paid (INR)", "Payable (INR)"),
          rows = supplierSummaries.map { ss ->
            listOf(
              XlsxCell.Text(ss.supplierName),
              XlsxCell.WholeNumber(ss.billCount.toLong()),
              XlsxCell.Currency(ss.totalPurchasedPaise),
              XlsxCell.Currency(ss.totalPaidPaise),
              XlsxCell.Currency(ss.balancePayablePaise)
            )
          }
        )
      )
    }

    return writeXlsxFile(
      context = context,
      fileName = "IceTrack_PurchaseReport_${System.currentTimeMillis()}.xlsx",
      sheets = sheets,
      overrideDir = overrideDir
    )
  }

  fun generatePurchaseReportPdf(
    context: Context?,
    purchases: List<PurchaseInvoice>,
    suppliers: Map<Long, String>,
    dateFilter: String = "All Time",
    overrideDir: File? = null,
    authoritativeReport: AuthoritativePeriodReport? = null
  ): File {
    val headers = listOf("Date", "Bill #", "Supplier", "Total", "Paid", "Due", "Status")
    val rows = purchases.map { p ->
      val supName = suppliers[p.supplierId] ?: "Supplier #${p.supplierId}"
      listOf(
        SubledgerCalculationEngine.formatDate(p.invoiceDate),
        p.invoiceNumber,
        supName,
        SubledgerCalculationEngine.formatPaise(p.totalAmountPaise),
        SubledgerCalculationEngine.formatPaise(p.paidAmountPaise),
        SubledgerCalculationEngine.formatPaise(p.balanceDuePaise),
        p.paymentStatus.displayName
      )
    }
    val totalPurchases = authoritativeReport?.purchaseSummary?.netPurchasesPaise ?: purchases.sumOf { it.totalAmountPaise }
    val totalPaid = authoritativeReport?.cashFlow?.supplierCashPaymentsPaise ?: purchases.sumOf { it.paidAmountPaise }
    val totalPayable = purchases.sumOf { it.balanceDuePaise }
    val nonInv = authoritativeReport?.purchaseSummary?.nonInventoryChargesPaise ?: purchases.sumOf { it.nonInventoryChargesPaise }
    val cards = listOf(
      "Net Purchases" to SubledgerCalculationEngine.formatPaise(totalPurchases),
      "Cash Paid" to SubledgerCalculationEngine.formatPaise(totalPaid),
      "Payable" to SubledgerCalculationEngine.formatPaise(totalPayable),
      "Non-Inv Charges" to SubledgerCalculationEngine.formatPaise(nonInv)
    )

    return renderPdfSafely(
      context = context,
      fileName = "IceTrack_PurchaseReport_${System.currentTimeMillis()}.pdf",
      title = "Purchases & Inward Stock Report",
      subtitle = "Period: $dateFilter • ${purchases.size} Purchase Bills",
      tableHeaders = headers,
      tableRows = rows,
      summaryCards = cards,
      overrideDir = overrideDir
    )
  }

  // ==========================================
  // 4. CUSTOMER ACCOUNT STATEMENTS (CSV, XLSX, PDF)
  // ==========================================

  fun generateAccountStatementCsv(
    partyName: String,
    partyType: String,
    entries: List<SubledgerEntry>
  ): String {
    val type = if (partyType.equals("CUSTOMER", ignoreCase = true)) PartyType.CUSTOMER else PartyType.SUPPLIER
    val partyId = entries.firstOrNull()?.partyId ?: 0L
    val report = BusinessReportEngine.buildAccountStatement(
      partyId = partyId,
      partyName = partyName,
      partyType = type,
      contactDetails = "",
      entries = entries
    )
    return formatStatementReportCsv(report)
  }

  private fun formatStatementReportCsv(
    report: AccountStatementReport,
    pendingRefundsPaise: Long = 0L
  ): String {
    val sb = StringBuilder()
    sb.append("${csvCell("Account Statement for: ${report.partyName} (${report.partyType.name})")}\n")
    if (report.contactDetails.isNotBlank()) {
      sb.append("${csvCell(report.contactDetails)}\n")
    }
    sb.append("Period,${csvCell(report.periodLabel)}\n\n")
    sb.append("Entry Date,Reference,Type,Debit (INR),Credit (INR),Running Balance (INR),Notes\n")

    val openingStr = SubledgerCalculationEngine.formatPaise(report.openingBalancePaise, false)
    sb.append("Opening Balance,B/F,Opening Balance,\"0.00\",\"0.00\",${csvCell(openingStr)},Balance brought forward\n")

    for (line in report.lines) {
      val debit = if (line.debitPaise > 0) SubledgerCalculationEngine.formatPaise(line.debitPaise, false) else "0.00"
      val credit = if (line.creditPaise > 0) SubledgerCalculationEngine.formatPaise(line.creditPaise, false) else "0.00"
      val balance = SubledgerCalculationEngine.formatPaise(line.runningBalancePaise, false)
      val date = SubledgerCalculationEngine.formatDate(line.date)
      sb.append("${csvCell(date)},${csvCell(line.reference)},${csvCell(line.entryTypeLabel)},${csvCell(debit)},${csvCell(credit)},${csvCell(balance)},${csvCell(line.notes)}\n")
    }

    val totalDebitStr = SubledgerCalculationEngine.formatPaise(report.totalDebitsPaise, false)
    val totalCreditStr = SubledgerCalculationEngine.formatPaise(report.totalCreditsPaise, false)
    val closingStr = SubledgerCalculationEngine.formatPaise(report.closingBalancePaise, false)
    sb.append("\nClosing Balance,C/F,Closing Summary,${csvCell(totalDebitStr)},${csvCell(totalCreditStr)},${csvCell(closingStr)},Net Closing Balance\n")
    if (pendingRefundsPaise > 0L) {
      sb.append("Pending Refund Liability,REFUND,Pending Payout,\"0.00\",\"0.00\",${csvCell(SubledgerCalculationEngine.formatPaise(pendingRefundsPaise, false))},Recorded refund awaiting payout\n")
    }
    return sb.toString()
  }

  fun generateCustomerStatementCsv(
    customer: Customer?,
    entries: List<SubledgerEntry>,
    allCustomers: List<Customer> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    refundRecords: List<RefundRecord> = emptyList()
  ): String {
    if (customer != null) {
      val displayName = partyDisplayName(customer.shopName, customer.isActive)
      val report = BusinessReportEngine.buildAccountStatement(
        partyId = customer.id,
        partyName = displayName,
        partyType = PartyType.CUSTOMER,
        contactDetails = "Owner: ${customer.ownerName} | Ph: ${customer.phoneNumber} | ${customer.address}",
        entries = entries,
        startDate = startDate,
        endDate = endDate,
        periodLabel = periodLabel
      )
      val pendingRefund = refundRecords
        .filter { it.partyType == PartyType.CUSTOMER && it.partyId == customer.id && it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT }
        .sumOf { it.amountPaise }
      return formatStatementReportCsv(report, pendingRefund)
    }

    val sb = StringBuilder()
    sb.append("IceTrack - All Customers Accounts & Receivables Summary\n")
    sb.append("Period,${csvCell(periodLabel)}\n\n")
    sb.append("Shop Name,Owner Name,Phone Number,Opening Balance (INR),Current Balance Due (INR),Credit Limit (INR)\n")
    val entriesByCust = entries.filter { !it.isReversed && it.partyType == PartyType.CUSTOMER }.groupBy { it.partyId }
    var totalDue = 0L
    var totalAdvance = 0L
    for (c in allCustomers) {
      val custEntries = entriesByCust[c.id] ?: emptyList()
      val curBalance = SubledgerCalculationEngine.calculateCustomerBalance(custEntries, endDate)
      totalDue += curBalance.coerceAtLeast(0L)
      totalAdvance += (-curBalance).coerceAtLeast(0L)
      val op = SubledgerCalculationEngine.formatPaise(c.openingBalancePaise, false)
      val bal = SubledgerCalculationEngine.formatPaise(curBalance, false)
      val limit = SubledgerCalculationEngine.formatPaise(c.creditLimitPaise, false)
      sb.append("${csvCell(partyDisplayName(c.shopName, c.isActive))},${csvCell(c.ownerName)},${csvCell(c.phoneNumber)},${csvCell(op)},${csvCell(bal)},${csvCell(limit)}\n")
    }
    sb.append("\nTOTAL RECEIVABLES,,,,${csvCell(SubledgerCalculationEngine.formatPaise(totalDue, false))},\n")
    if (totalAdvance > 0L) {
      sb.append("TOTAL ADVANCES,,,,${csvCell(SubledgerCalculationEngine.formatPaise(totalAdvance, false))},\n")
    }
    return sb.toString()
  }

  fun exportCustomerStatementCsvFile(
    context: Context?,
    customer: Customer?,
    entries: List<SubledgerEntry>,
    allCustomers: List<Customer> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    overrideDir: File? = null,
    refundRecords: List<RefundRecord> = emptyList()
  ): File {
    val label = (customer?.shopName ?: "All_Customers").replace(Regex("[^A-Za-z0-9_-]"), "_")
    return writeCsvFile(
      context = context,
      fileName = "CustomerStatement_${label}_${System.currentTimeMillis()}.csv",
      content = generateCustomerStatementCsv(customer, entries, allCustomers, startDate, endDate, periodLabel, refundRecords),
      overrideDir = overrideDir
    )
  }

  fun generateCustomerStatementXlsx(
    context: Context?,
    customer: Customer?,
    entries: List<SubledgerEntry>,
    allCustomers: List<Customer> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    overrideDir: File? = null,
    refundRecords: List<RefundRecord> = emptyList()
  ): File {
    if (customer != null) {
      val displayName = partyDisplayName(customer.shopName, customer.isActive)
      val report = BusinessReportEngine.buildAccountStatement(
        partyId = customer.id,
        partyName = displayName,
        partyType = PartyType.CUSTOMER,
        contactDetails = "Owner: ${customer.ownerName} | Ph: ${customer.phoneNumber}",
        entries = entries,
        startDate = startDate,
        endDate = endDate,
        periodLabel = periodLabel
      )
      val rows = mutableListOf(
        listOf(
          XlsxCell.Text("Opening Balance"),
          XlsxCell.Text("B/F"),
          XlsxCell.Text("Opening Balance"),
          XlsxCell.Currency(0L),
          XlsxCell.Currency(0L),
          XlsxCell.Currency(report.openingBalancePaise),
          XlsxCell.Text("Balance brought forward")
        )
      )
      report.lines.forEach { line ->
        rows.add(
          listOf(
            XlsxCell.Text(SubledgerCalculationEngine.formatDate(line.date)),
            XlsxCell.Text(line.reference),
            XlsxCell.Text(line.entryTypeLabel),
            XlsxCell.Currency(line.debitPaise),
            XlsxCell.Currency(line.creditPaise),
            XlsxCell.Currency(line.runningBalancePaise),
            XlsxCell.Text(line.notes)
          )
        )
      }
      val footerRows = mutableListOf(
        listOf(
          XlsxCell.Text("Closing Balance"),
          XlsxCell.Text("C/F"),
          XlsxCell.Text("Total"),
          XlsxCell.Currency(report.totalDebitsPaise),
          XlsxCell.Currency(report.totalCreditsPaise),
          XlsxCell.Currency(report.closingBalancePaise),
          XlsxCell.Text("Net Balance Receivable / (Advance)")
        )
      )
      val pendingRefund = refundRecords
        .filter { it.partyType == PartyType.CUSTOMER && it.partyId == customer.id && it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT }
        .sumOf { it.amountPaise }
      if (pendingRefund > 0L) {
        footerRows.add(
          listOf(
            XlsxCell.Text("Pending Refund Liability"),
            XlsxCell.Text("REFUND"),
            XlsxCell.Text("Pending Payout"),
            XlsxCell.Currency(0L),
            XlsxCell.Currency(0L),
            XlsxCell.Currency(pendingRefund),
            XlsxCell.Text("Recorded customer refund awaiting payout")
          )
        )
      }
      val sheet = XlsxSheet(
        name = "Customer Statement",
        titleBanner = "Customer Account Statement: $displayName",
        subtitleBanner = "${report.contactDetails} | Period: $periodLabel",
        headers = listOf("Date", "Reference", "Type", "Debit (+)", "Credit (-)", "Running Balance", "Notes"),
        rows = rows,
        footerRows = footerRows
      )
      val label = customer.shopName.replace(Regex("[^A-Za-z0-9_-]"), "_")
      return writeXlsxFile(
        context = context,
        fileName = "CustomerStatement_${label}_${System.currentTimeMillis()}.xlsx",
        sheets = listOf(sheet),
        overrideDir = overrideDir
      )
    } else {
      val entriesByCust = entries.filter { !it.isReversed && it.partyType == PartyType.CUSTOMER }.groupBy { it.partyId }
      var totalDue = 0L
      var totalAdvance = 0L
      val rows = allCustomers.map { c ->
        val curBalance = SubledgerCalculationEngine.calculateCustomerBalance(entriesByCust[c.id] ?: emptyList(), endDate)
        totalDue += curBalance.coerceAtLeast(0L)
        totalAdvance += (-curBalance).coerceAtLeast(0L)
        listOf(
          XlsxCell.Text(partyDisplayName(c.shopName, c.isActive)),
          XlsxCell.Text(c.ownerName),
          XlsxCell.Text(c.phoneNumber),
          XlsxCell.Currency(c.openingBalancePaise),
          XlsxCell.Currency(curBalance),
          XlsxCell.Currency(c.creditLimitPaise)
        )
      }
      val footerRows = mutableListOf(
        listOf(
          XlsxCell.Text("TOTAL RECEIVABLES"),
          XlsxCell.WholeNumber(allCustomers.size.toLong()),
          XlsxCell.Text("Shops"),
          XlsxCell.Text(""),
          XlsxCell.Currency(totalDue),
          XlsxCell.Text("")
        )
      )
      if (totalAdvance > 0L) {
        footerRows.add(
          listOf(
            XlsxCell.Text("TOTAL CUSTOMER ADVANCES"),
            XlsxCell.Text(""),
            XlsxCell.Text(""),
            XlsxCell.Text(""),
            XlsxCell.Currency(totalAdvance),
            XlsxCell.Text("")
          )
        )
      }
      val sheet = XlsxSheet(
        name = "All Customers",
        titleBanner = "IceTrack - All Customer Accounts Summary",
        subtitleBanner = "Period: $periodLabel | Shops: ${allCustomers.size}",
        headers = listOf("Shop Name", "Owner Name", "Phone", "Opening Bal (INR)", "Current Due (INR)", "Credit Limit (INR)"),
        rows = rows,
        footerRows = footerRows
      )
      return writeXlsxFile(
        context = context,
        fileName = "IceTrack_CustomerReceivables_${System.currentTimeMillis()}.xlsx",
        sheets = listOf(sheet),
        overrideDir = overrideDir
      )
    }
  }

  fun generateCustomerStatementPdf(
    context: Context?,
    customer: Customer?,
    entries: List<SubledgerEntry>,
    allCustomers: List<Customer> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    overrideDir: File? = null,
    refundRecords: List<RefundRecord> = emptyList()
  ): File {
    if (customer != null) {
      val displayName = partyDisplayName(customer.shopName, customer.isActive)
      val report = BusinessReportEngine.buildAccountStatement(
        partyId = customer.id,
        partyName = displayName,
        partyType = PartyType.CUSTOMER,
        contactDetails = "$displayName (${customer.ownerName}) • Ph: ${customer.phoneNumber}",
        entries = entries,
        startDate = startDate,
        endDate = endDate,
        periodLabel = periodLabel
      )
      val headers = listOf("Date", "Reference", "Type", "Debit (+)", "Credit (-)", "Balance")
      val rows = mutableListOf(
        listOf(
          "Opening",
          "B/F",
          "Opening Bal",
          "-",
          "-",
          SubledgerCalculationEngine.formatPaise(report.openingBalancePaise)
        )
      )
      report.lines.forEach { line ->
        rows.add(
          listOf(
            SubledgerCalculationEngine.formatDate(line.date),
            line.reference,
            line.entryTypeLabel,
            if (line.debitPaise > 0) SubledgerCalculationEngine.formatPaise(line.debitPaise) else "-",
            if (line.creditPaise > 0) SubledgerCalculationEngine.formatPaise(line.creditPaise) else "-",
            SubledgerCalculationEngine.formatPaise(line.runningBalancePaise)
          )
        )
      }
      rows.add(
        listOf(
          "Closing",
          "C/F",
          "Closing Bal",
          SubledgerCalculationEngine.formatPaise(report.totalDebitsPaise),
          SubledgerCalculationEngine.formatPaise(report.totalCreditsPaise),
          SubledgerCalculationEngine.formatPaise(report.closingBalancePaise)
        )
      )
      val pendingRefund = refundRecords
        .filter { it.partyType == PartyType.CUSTOMER && it.partyId == customer.id && it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT }
        .sumOf { it.amountPaise }
      if (pendingRefund > 0L) {
        rows.add(
          listOf(
            "Refund",
            "LIABILITY",
            "Pending Payout",
            "-",
            "-",
            SubledgerCalculationEngine.formatPaise(pendingRefund)
          )
        )
      }
      val cards = listOf(
        "Opening Bal" to SubledgerCalculationEngine.formatPaise(report.openingBalancePaise),
        "Invoiced (+)" to SubledgerCalculationEngine.formatPaise(report.totalDebitsPaise),
        "Credits (-)" to SubledgerCalculationEngine.formatPaise(report.totalCreditsPaise),
        "Closing Bal" to SubledgerCalculationEngine.formatPaise(report.closingBalancePaise)
      )

      val label = customer.shopName.replace(Regex("[^A-Za-z0-9_-]"), "_")
      return renderPdfSafely(
        context = context,
        fileName = "CustomerStatement_${label}_${System.currentTimeMillis()}.pdf",
        title = "Customer Account Statement",
        subtitle = "${report.contactDetails} • $periodLabel",
        tableHeaders = headers,
        tableRows = rows,
        summaryCards = cards,
        overrideDir = overrideDir
      )
    } else {
      val headers = listOf("Shop Name", "Owner", "Phone", "Opening Bal", "Current Due", "Credit Limit")
      val entriesByCust = entries.filter { !it.isReversed && it.partyType == PartyType.CUSTOMER }.groupBy { it.partyId }
      val rows = allCustomers.map { c ->
        val custEntries = entriesByCust[c.id] ?: emptyList()
        val curBalance = SubledgerCalculationEngine.calculateCustomerBalance(custEntries, endDate)
        listOf(
          partyDisplayName(c.shopName, c.isActive),
          c.ownerName,
          c.phoneNumber,
          SubledgerCalculationEngine.formatPaise(c.openingBalancePaise),
          SubledgerCalculationEngine.formatPaise(curBalance),
          SubledgerCalculationEngine.formatPaise(c.creditLimitPaise)
        )
      }
      var totalDue = 0L
      var totalAdvance = 0L
      allCustomers.forEach { c ->
        val bal = SubledgerCalculationEngine.calculateCustomerBalance(entriesByCust[c.id] ?: emptyList(), endDate)
        totalDue += bal.coerceAtLeast(0L)
        totalAdvance += (-bal).coerceAtLeast(0L)
      }
      val cards = buildList {
        add("Total Receivables" to SubledgerCalculationEngine.formatPaise(totalDue))
        if (totalAdvance > 0L) {
          add("Total Advances" to SubledgerCalculationEngine.formatPaise(totalAdvance))
        }
        add("Shops Included" to "${allCustomers.size}")
      }

      return renderPdfSafely(
        context = context,
        fileName = "IceTrack_CustomerReceivablesSummary_${System.currentTimeMillis()}.pdf",
        title = "Customer Accounts Summary",
        subtitle = "Period: $periodLabel • ${allCustomers.size} Retail Shops",
        tableHeaders = headers,
        tableRows = rows,
        summaryCards = cards,
        overrideDir = overrideDir
      )
    }
  }

  // ==========================================
  // 5. SUPPLIER ACCOUNT STATEMENTS (CSV, XLSX, PDF)
  // ==========================================

  fun generateSupplierStatementCsv(
    supplier: Supplier?,
    entries: List<SubledgerEntry>,
    allSuppliers: List<Supplier> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    refundRecords: List<RefundRecord> = emptyList()
  ): String {
    if (supplier != null) {
      val displayName = partyDisplayName(supplier.name, supplier.isActive)
      val report = BusinessReportEngine.buildAccountStatement(
        partyId = supplier.id,
        partyName = displayName,
        partyType = PartyType.SUPPLIER,
        contactDetails = "Contact: ${supplier.contactPerson} | Ph: ${supplier.phoneNumber} | ${supplier.address}",
        entries = entries,
        startDate = startDate,
        endDate = endDate,
        periodLabel = periodLabel
      )
      val pendingRefund = refundRecords
        .filter { it.partyType == PartyType.SUPPLIER && it.partyId == supplier.id && it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT }
        .sumOf { it.amountPaise }
      return formatStatementReportCsv(report, pendingRefund)
    }

    val sb = StringBuilder()
    sb.append("IceTrack - All Suppliers Accounts & Payables Summary\n")
    sb.append("Period,${csvCell(periodLabel)}\n\n")
    sb.append("Supplier Name,Contact Person,Phone Number,Opening Balance (INR),Current Payable (INR),Credit Terms (Days)\n")
    val entriesBySup = entries.filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }.groupBy { it.partyId }
    var totalPayable = 0L
    var totalAdvance = 0L
    for (s in allSuppliers) {
      val supEntries = entriesBySup[s.id] ?: emptyList()
      val curBalance = SubledgerCalculationEngine.calculateSupplierBalance(supEntries, endDate)
      totalPayable += curBalance.coerceAtLeast(0L)
      totalAdvance += (-curBalance).coerceAtLeast(0L)
      val op = SubledgerCalculationEngine.formatPaise(s.openingBalancePaise, false)
      val bal = SubledgerCalculationEngine.formatPaise(curBalance, false)
      sb.append("${csvCell(partyDisplayName(s.name, s.isActive))},${csvCell(s.contactPerson)},${csvCell(s.phoneNumber)},${csvCell(op)},${csvCell(bal)},${s.creditTermsDays}\n")
    }
    sb.append("\nTOTAL PAYABLES,,,,${csvCell(SubledgerCalculationEngine.formatPaise(totalPayable, false))},\n")
    if (totalAdvance > 0L) {
      sb.append("TOTAL ADVANCES PAID,,,,${csvCell(SubledgerCalculationEngine.formatPaise(totalAdvance, false))},\n")
    }
    return sb.toString()
  }

  fun exportSupplierStatementCsvFile(
    context: Context?,
    supplier: Supplier?,
    entries: List<SubledgerEntry>,
    allSuppliers: List<Supplier> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    overrideDir: File? = null,
    refundRecords: List<RefundRecord> = emptyList()
  ): File {
    val label = (supplier?.name ?: "All_Suppliers").replace(Regex("[^A-Za-z0-9_-]"), "_")
    return writeCsvFile(
      context = context,
      fileName = "SupplierStatement_${label}_${System.currentTimeMillis()}.csv",
      content = generateSupplierStatementCsv(supplier, entries, allSuppliers, startDate, endDate, periodLabel, refundRecords),
      overrideDir = overrideDir
    )
  }

  fun generateSupplierStatementXlsx(
    context: Context?,
    supplier: Supplier?,
    entries: List<SubledgerEntry>,
    allSuppliers: List<Supplier> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    overrideDir: File? = null,
    refundRecords: List<RefundRecord> = emptyList()
  ): File {
    if (supplier != null) {
      val displayName = partyDisplayName(supplier.name, supplier.isActive)
      val report = BusinessReportEngine.buildAccountStatement(
        partyId = supplier.id,
        partyName = displayName,
        partyType = PartyType.SUPPLIER,
        contactDetails = "Contact: ${supplier.contactPerson} | Ph: ${supplier.phoneNumber}",
        entries = entries,
        startDate = startDate,
        endDate = endDate,
        periodLabel = periodLabel
      )
      val rows = mutableListOf(
        listOf(
          XlsxCell.Text("Opening Balance"),
          XlsxCell.Text("B/F"),
          XlsxCell.Text("Opening Balance"),
          XlsxCell.Currency(0L),
          XlsxCell.Currency(0L),
          XlsxCell.Currency(report.openingBalancePaise),
          XlsxCell.Text("Balance brought forward")
        )
      )
      report.lines.forEach { line ->
        rows.add(
          listOf(
            XlsxCell.Text(SubledgerCalculationEngine.formatDate(line.date)),
            XlsxCell.Text(line.reference),
            XlsxCell.Text(line.entryTypeLabel),
            XlsxCell.Currency(line.debitPaise),
            XlsxCell.Currency(line.creditPaise),
            XlsxCell.Currency(line.runningBalancePaise),
            XlsxCell.Text(line.notes)
          )
        )
      }
      val footerRows = mutableListOf(
        listOf(
          XlsxCell.Text("Closing Balance"),
          XlsxCell.Text("C/F"),
          XlsxCell.Text("Total"),
          XlsxCell.Currency(report.totalDebitsPaise),
          XlsxCell.Currency(report.totalCreditsPaise),
          XlsxCell.Currency(report.closingBalancePaise),
          XlsxCell.Text("Net Balance Payable / (Advance)")
        )
      )
      val pendingRefund = refundRecords
        .filter { it.partyType == PartyType.SUPPLIER && it.partyId == supplier.id && it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT }
        .sumOf { it.amountPaise }
      if (pendingRefund > 0L) {
        footerRows.add(
          listOf(
            XlsxCell.Text("Pending Supplier Refund"),
            XlsxCell.Text("REFUND"),
            XlsxCell.Text("Pending Receipt"),
            XlsxCell.Currency(0L),
            XlsxCell.Currency(0L),
            XlsxCell.Currency(pendingRefund),
            XlsxCell.Text("Recorded refund receivable from supplier")
          )
        )
      }
      val sheet = XlsxSheet(
        name = "Supplier Statement",
        titleBanner = "Supplier Account Statement: $displayName",
        subtitleBanner = "${report.contactDetails} | Period: $periodLabel",
        headers = listOf("Date", "Reference", "Type", "Payments/Debit (-)", "Bills/Credit (+)", "Payable Balance", "Notes"),
        rows = rows,
        footerRows = footerRows
      )
      val label = supplier.name.replace(Regex("[^A-Za-z0-9_-]"), "_")
      return writeXlsxFile(
        context = context,
        fileName = "SupplierStatement_${label}_${System.currentTimeMillis()}.xlsx",
        sheets = listOf(sheet),
        overrideDir = overrideDir
      )
    } else {
      val entriesBySup = entries.filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }.groupBy { it.partyId }
      var totalPayable = 0L
      var totalAdvance = 0L
      val rows = allSuppliers.map { s ->
        val curBalance = SubledgerCalculationEngine.calculateSupplierBalance(entriesBySup[s.id] ?: emptyList(), endDate)
        totalPayable += curBalance.coerceAtLeast(0L)
        totalAdvance += (-curBalance).coerceAtLeast(0L)
        listOf(
          XlsxCell.Text(partyDisplayName(s.name, s.isActive)),
          XlsxCell.Text(s.contactPerson),
          XlsxCell.Text(s.phoneNumber),
          XlsxCell.Currency(s.openingBalancePaise),
          XlsxCell.Currency(curBalance),
          XlsxCell.WholeNumber(s.creditTermsDays.toLong())
        )
      }
      val footerRows = mutableListOf(
        listOf(
          XlsxCell.Text("TOTAL PAYABLES"),
          XlsxCell.WholeNumber(allSuppliers.size.toLong()),
          XlsxCell.Text("Suppliers"),
          XlsxCell.Text(""),
          XlsxCell.Currency(totalPayable),
          XlsxCell.Text("")
        )
      )
      if (totalAdvance > 0L) {
        footerRows.add(
          listOf(
            XlsxCell.Text("TOTAL ADVANCES PAID"),
            XlsxCell.Text(""),
            XlsxCell.Text(""),
            XlsxCell.Text(""),
            XlsxCell.Currency(totalAdvance),
            XlsxCell.Text("")
          )
        )
      }
      val sheet = XlsxSheet(
        name = "All Suppliers",
        titleBanner = "IceTrack - All Supplier Accounts Summary",
        subtitleBanner = "Period: $periodLabel | Suppliers: ${allSuppliers.size}",
        headers = listOf("Supplier Name", "Contact", "Phone", "Opening Bal (INR)", "Current Payable (INR)", "Credit Terms (Days)"),
        rows = rows,
        footerRows = footerRows
      )
      return writeXlsxFile(
        context = context,
        fileName = "IceTrack_SupplierPayables_${System.currentTimeMillis()}.xlsx",
        sheets = listOf(sheet),
        overrideDir = overrideDir
      )
    }
  }

  fun generateSupplierStatementPdf(
    context: Context?,
    supplier: Supplier?,
    entries: List<SubledgerEntry>,
    allSuppliers: List<Supplier> = emptyList(),
    startDate: Long? = null,
    endDate: Long? = null,
    periodLabel: String = "All Time",
    overrideDir: File? = null,
    refundRecords: List<RefundRecord> = emptyList()
  ): File {
    if (supplier != null) {
      val displayName = partyDisplayName(supplier.name, supplier.isActive)
      val report = BusinessReportEngine.buildAccountStatement(
        partyId = supplier.id,
        partyName = displayName,
        partyType = PartyType.SUPPLIER,
        contactDetails = "$displayName • Contact: ${supplier.contactPerson} (Ph: ${supplier.phoneNumber})",
        entries = entries,
        startDate = startDate,
        endDate = endDate,
        periodLabel = periodLabel
      )
      val headers = listOf("Date", "Reference", "Type", "Payments (-)", "Bills (+)", "Payable")
      val rows = mutableListOf(
        listOf(
          "Opening",
          "B/F",
          "Opening Bal",
          "-",
          "-",
          SubledgerCalculationEngine.formatPaise(report.openingBalancePaise)
        )
      )
      report.lines.forEach { line ->
        rows.add(
          listOf(
            SubledgerCalculationEngine.formatDate(line.date),
            line.reference,
            line.entryTypeLabel,
            if (line.debitPaise > 0) SubledgerCalculationEngine.formatPaise(line.debitPaise) else "-",
            if (line.creditPaise > 0) SubledgerCalculationEngine.formatPaise(line.creditPaise) else "-",
            SubledgerCalculationEngine.formatPaise(line.runningBalancePaise)
          )
        )
      }
      rows.add(
        listOf(
          "Closing",
          "C/F",
          "Closing Bal",
          SubledgerCalculationEngine.formatPaise(report.totalDebitsPaise),
          SubledgerCalculationEngine.formatPaise(report.totalCreditsPaise),
          SubledgerCalculationEngine.formatPaise(report.closingBalancePaise)
        )
      )
      val pendingRefund = refundRecords
        .filter { it.partyType == PartyType.SUPPLIER && it.partyId == supplier.id && it.executionStatus == RefundExecutionStatus.RECORDED_PENDING_PAYOUT }
        .sumOf { it.amountPaise }
      if (pendingRefund > 0L) {
        rows.add(
          listOf(
            "Refund",
            "RECEIVABLE",
            "Pending Receipt",
            "-",
            "-",
            SubledgerCalculationEngine.formatPaise(pendingRefund)
          )
        )
      }
      val cards = listOf(
        "Opening Bal" to SubledgerCalculationEngine.formatPaise(report.openingBalancePaise),
        "Inward/Credits (+)" to SubledgerCalculationEngine.formatPaise(report.totalCreditsPaise),
        "Paid/Debits (-)" to SubledgerCalculationEngine.formatPaise(report.totalDebitsPaise),
        "Closing Bal" to SubledgerCalculationEngine.formatPaise(report.closingBalancePaise)
      )

      val label = supplier.name.replace(Regex("[^A-Za-z0-9_-]"), "_")
      return renderPdfSafely(
        context = context,
        fileName = "SupplierStatement_${label}_${System.currentTimeMillis()}.pdf",
        title = "Supplier Account Statement",
        subtitle = "${report.contactDetails} • $periodLabel",
        tableHeaders = headers,
        tableRows = rows,
        summaryCards = cards,
        overrideDir = overrideDir
      )
    } else {
      val headers = listOf("Supplier Name", "Contact", "Phone", "Opening Bal", "Current Payable", "Terms")
      val entriesBySup = entries.filter { !it.isReversed && it.partyType == PartyType.SUPPLIER }.groupBy { it.partyId }
      val rows = allSuppliers.map { s ->
        val supEntries = entriesBySup[s.id] ?: emptyList()
        val curBalance = SubledgerCalculationEngine.calculateSupplierBalance(supEntries, endDate)
        listOf(
          partyDisplayName(s.name, s.isActive),
          s.contactPerson,
          s.phoneNumber,
          SubledgerCalculationEngine.formatPaise(s.openingBalancePaise),
          SubledgerCalculationEngine.formatPaise(curBalance),
          "${s.creditTermsDays} Days"
        )
      }
      var totalPayable = 0L
      var totalAdvance = 0L
      allSuppliers.forEach { s ->
        val bal = SubledgerCalculationEngine.calculateSupplierBalance(entriesBySup[s.id] ?: emptyList(), endDate)
        totalPayable += bal.coerceAtLeast(0L)
        totalAdvance += (-bal).coerceAtLeast(0L)
      }
      val cards = buildList {
        add("Total Payables" to SubledgerCalculationEngine.formatPaise(totalPayable))
        if (totalAdvance > 0L) {
          add("Advances Paid" to SubledgerCalculationEngine.formatPaise(totalAdvance))
        }
        add("Suppliers Included" to "${allSuppliers.size}")
      }

      return renderPdfSafely(
        context = context,
        fileName = "IceTrack_SupplierPayablesSummary_${System.currentTimeMillis()}.pdf",
        title = "Supplier Payables Summary",
        subtitle = "Period: $periodLabel • ${allSuppliers.size} Factory Suppliers",
        tableHeaders = headers,
        tableRows = rows,
        summaryCards = cards,
        overrideDir = overrideDir
      )
    }
  }

  // ==========================================
  // 6. INVENTORY & FEFO VALUATION (CSV, XLSX, PDF)
  // ==========================================

  private fun batchExactValuationPaise(b: ProductBatch): Long {
    return if (b.remainingTotalCostPaise >= 0L) b.remainingTotalCostPaise
    else b.currentQuantityPieces.toLong() * b.purchaseCostPerPiecePaise
  }

  fun generateInventoryCsv(
    products: List<Product>,
    batches: List<ProductBatch>,
    legacyLimitations: LegacyDataLimitations? = null
  ): String {
    val sb = StringBuilder()
    sb.append("IceTrack - Inventory Valuation & FEFO Stock Status\n\n")
    val productMap = products.associateBy { it.id }
    val now = System.currentTimeMillis()
    val sortedBatches = batches.sortedWith(compareBy<ProductBatch> { it.expiryDate }.thenBy { it.purchaseDate })
    val valuation = FefoInventoryEngine.calculateInventoryValuation(sortedBatches, now)
    sb.append("Sellable Stock Value (INR),${csvCell(SubledgerCalculationEngine.formatPaise(valuation.sellableValuePaise, false))},Sellable Pieces,${valuation.sellablePieces}\n")
    sb.append("Expired Stock Value (INR),${csvCell(SubledgerCalculationEngine.formatPaise(valuation.expiredValuePaise, false))},Expired Pieces,${valuation.expiredPieces}\n\n")
    sb.append("Product Name,SKU,Category,Batch Number,Current Stock (Pcs),Cost/Pc (INR),Total Valuation (INR),Expiry Date,Status\n")

    var totalPieces = 0L
    var totalValuation = 0L
    for (b in sortedBatches) {
      val prod = productMap[b.productId]
      val status = when {
        b.expiryDate <= now -> "EXPIRED"
        b.expiryDate <= now + (7 * 86400000L) -> "EXPIRING_SOON"
        else -> "GOOD"
      }
      val valuationPaise = batchExactValuationPaise(b)
      totalPieces += b.currentQuantityPieces
      totalValuation += valuationPaise
      val cost = SubledgerCalculationEngine.formatPaise(b.purchaseCostPerPiecePaise, false)
      val valStr = SubledgerCalculationEngine.formatPaise(valuationPaise, false)
      val exp = SubledgerCalculationEngine.formatDate(b.expiryDate)
      sb.append("${csvCell(prod?.name ?: "Unknown")},${csvCell(prod?.sku ?: "")},${csvCell(prod?.category ?: "")},${csvCell(b.batchNumber)},${b.currentQuantityPieces},${csvCell(cost)},${csvCell(valStr)},${csvCell(exp)},$status\n")
    }
    sb.append("\nTOTAL (ALL BATCHES),,,,$totalPieces,,${csvCell(SubledgerCalculationEngine.formatPaise(totalValuation, false))},,\n")
    val legacyBatchCount = legacyLimitations?.legacyV5PieceCostBatchCount ?: sortedBatches.count { it.costProvenance == CostProvenance.LEGACY_V5_PIECE_COST }
    if (legacyBatchCount > 0) {
      sb.append("\nLEGACY COST DISCLOSURE,${csvCell("Legacy V5 Piece Cost estimate used for $legacyBatchCount batch(es)")}\n")
    }
    return sb.toString()
  }

  fun exportInventoryCsvFile(
    context: Context?,
    products: List<Product>,
    batches: List<ProductBatch>,
    overrideDir: File? = null,
    legacyLimitations: LegacyDataLimitations? = null
  ): File = writeCsvFile(
    context = context,
    fileName = "IceTrack_InventoryFEFO_${System.currentTimeMillis()}.csv",
    content = generateInventoryCsv(products, batches, legacyLimitations),
    overrideDir = overrideDir
  )

  fun generateInventoryXlsx(
    context: Context?,
    products: List<Product>,
    batches: List<ProductBatch>,
    overrideDir: File? = null,
    legacyLimitations: LegacyDataLimitations? = null
  ): File {
    val productMap = products.associateBy { it.id }
    val now = System.currentTimeMillis()
    val sortedBatches = batches.sortedWith(compareBy<ProductBatch> { it.expiryDate }.thenBy { it.purchaseDate })
    val invValuation = FefoInventoryEngine.calculateInventoryValuation(sortedBatches, now)
    val legacyBatchCount = legacyLimitations?.legacyV5PieceCostBatchCount ?: sortedBatches.count { it.costProvenance == CostProvenance.LEGACY_V5_PIECE_COST }

    val footerRows = mutableListOf(
      listOf(
        XlsxCell.Text("SELLABLE STOCK"),
        XlsxCell.Text(""),
        XlsxCell.Text(""),
        XlsxCell.WholeNumber(sortedBatches.count { it.expiryDate > now }.toLong()),
        XlsxCell.WholeNumber(invValuation.sellablePieces.toLong()),
        XlsxCell.Text(""),
        XlsxCell.Currency(invValuation.sellableValuePaise),
        XlsxCell.Text(""),
        XlsxCell.Text("GOOD")
      ),
      listOf(
        XlsxCell.Text("EXPIRED STOCK"),
        XlsxCell.Text(""),
        XlsxCell.Text(""),
        XlsxCell.WholeNumber(sortedBatches.count { it.expiryDate <= now }.toLong()),
        XlsxCell.WholeNumber(invValuation.expiredPieces.toLong()),
        XlsxCell.Text(""),
        XlsxCell.Currency(invValuation.expiredValuePaise),
        XlsxCell.Text(""),
        XlsxCell.Text("EXPIRED")
      ),
      listOf(
        XlsxCell.Text("TOTAL STOCK", isBold = true),
        XlsxCell.Text(""),
        XlsxCell.Text(""),
        XlsxCell.WholeNumber(sortedBatches.size.toLong()),
        XlsxCell.WholeNumber(invValuation.totalPieces.toLong()),
        XlsxCell.Text(""),
        XlsxCell.Currency(invValuation.totalValuePaise, isBold = true),
        XlsxCell.Text(""),
        XlsxCell.Text("ALL")
      )
    )
    if (legacyBatchCount > 0) {
      footerRows.add(
        listOf(
          XlsxCell.Text("LEGACY V5 COST NOTE"),
          XlsxCell.WholeNumber(legacyBatchCount.toLong()),
          XlsxCell.Text("Batches"),
          XlsxCell.Text(""),
          XlsxCell.Text(""),
          XlsxCell.Text(""),
          XlsxCell.Text("Legacy V5 piece-cost batches present"),
          XlsxCell.Text(""),
          XlsxCell.Text("DISCLOSED")
        )
      )
    }

    val batchSheet = XlsxSheet(
      name = "FEFO Batches",
      titleBanner = "IceTrack - Inventory Valuation & FEFO Batches",
      subtitleBanner = "Sorted by Expiry (FEFO) | Sellable: ${invValuation.sellablePieces} pcs | Expired: ${invValuation.expiredPieces} pcs",
      headers = listOf("Product Name", "SKU", "Category", "Batch #", "Stock (Pcs)", "Cost/Pc (INR)", "Valuation (INR)", "Expiry Date", "Status"),
      rows = sortedBatches.map { b ->
        val prod = productMap[b.productId]
        val status = when {
          b.expiryDate <= now -> "EXPIRED"
          b.expiryDate <= now + (7 * 86400000L) -> "EXPIRING_SOON"
          else -> "GOOD"
        }
        val valuation = batchExactValuationPaise(b)
        listOf(
          XlsxCell.Text(prod?.name ?: "Product #${b.productId}"),
          XlsxCell.Text(prod?.sku ?: ""),
          XlsxCell.Text(prod?.category ?: ""),
          XlsxCell.Text(b.batchNumber),
          XlsxCell.WholeNumber(b.currentQuantityPieces.toLong()),
          XlsxCell.Currency(b.purchaseCostPerPiecePaise),
          XlsxCell.Currency(valuation),
          XlsxCell.Text(SubledgerCalculationEngine.formatDate(b.expiryDate)),
          XlsxCell.Text(status)
        )
      },
      footerRows = footerRows
    )

    val batchesByProd = sortedBatches.groupBy { it.productId }
    val prodSummarySheet = XlsxSheet(
      name = "Product Stock Summary",
      titleBanner = "IceTrack - Product-level Stock & Reorder Status",
      subtitleBanner = "Products in Catalog: ${products.size}",
      headers = listOf("Product Name", "SKU", "Sellable Stock (Pcs)", "Min Reorder Level", "Sellable Value (INR)", "Alert"),
      rows = products.map { p ->
        val pBatches = batchesByProd[p.id] ?: emptyList()
        val prodVal = FefoInventoryEngine.calculateInventoryValuation(pBatches, now)
        val alert = if (FefoInventoryEngine.isProductLowStock(p, pBatches, now)) "LOW STOCK" else "OK"
        listOf(
          XlsxCell.Text(p.name),
          XlsxCell.Text(p.sku),
          XlsxCell.WholeNumber(prodVal.sellablePieces.toLong()),
          XlsxCell.WholeNumber(p.minStockLevelPieces.toLong()),
          XlsxCell.Currency(prodVal.sellableValuePaise),
          XlsxCell.Text(alert)
        )
      }
    )

    return writeXlsxFile(
      context = context,
      fileName = "IceTrack_InventoryFEFO_${System.currentTimeMillis()}.xlsx",
      sheets = listOf(batchSheet, prodSummarySheet),
      overrideDir = overrideDir
    )
  }

  fun generateInventoryPdf(
    context: Context?,
    products: List<Product>,
    batches: List<ProductBatch>,
    overrideDir: File? = null,
    legacyLimitations: LegacyDataLimitations? = null
  ): File {
    val productMap = products.associateBy { it.id }
    val now = System.currentTimeMillis()
    val sortedBatches = batches.sortedWith(compareBy<ProductBatch> { it.expiryDate }.thenBy { it.purchaseDate })
    val invValuation = FefoInventoryEngine.calculateInventoryValuation(sortedBatches, now)
    val legacyBatchCount = legacyLimitations?.legacyV5PieceCostBatchCount ?: sortedBatches.count { it.costProvenance == CostProvenance.LEGACY_V5_PIECE_COST }
    val headers = listOf("Product", "SKU", "Batch #", "Stock", "Cost/Pc", "Valuation", "Expiry", "Status")
    val rows = sortedBatches.map { b ->
      val prod = productMap[b.productId]
      val status = when {
        b.expiryDate <= now -> "EXPIRED"
        b.expiryDate <= now + (7 * 86400000L) -> "EXPIRING"
        else -> "GOOD"
      }
      val totalValuation = batchExactValuationPaise(b)
      listOf(
        prod?.name ?: "Product #${b.productId}",
        prod?.sku ?: "",
        b.batchNumber,
        "${b.currentQuantityPieces}",
        SubledgerCalculationEngine.formatPaise(b.purchaseCostPerPiecePaise),
        SubledgerCalculationEngine.formatPaise(totalValuation),
        SubledgerCalculationEngine.formatDate(b.expiryDate),
        status
      )
    }
    val cards = listOf(
      "Sellable Value" to SubledgerCalculationEngine.formatPaise(invValuation.sellableValuePaise),
      "Sellable Pcs" to "${invValuation.sellablePieces} Pcs",
      "Expired Value" to SubledgerCalculationEngine.formatPaise(invValuation.expiredValuePaise),
      "Expired Pcs" to "${invValuation.expiredPieces} Pcs"
    )
    val subtitleNote = if (legacyBatchCount > 0) {
      "Cold Storage Sellable vs Expired • $legacyBatchCount legacy V5 piece-cost batch(es)"
    } else {
      "Cold Storage Sellable vs Expired Stock Valuation & Expiry Status"
    }

    return renderPdfSafely(
      context = context,
      fileName = "IceTrack_InventoryFEFO_${System.currentTimeMillis()}.pdf",
      title = "Inventory Valuation & FEFO Batches",
      subtitle = subtitleNote,
      tableHeaders = headers,
      tableRows = rows,
      summaryCards = cards,
      overrideDir = overrideDir
    )
  }

  // ==========================================
  // SHARED UTILITY, SAVE TO DEVICE & SHARE
  // ==========================================

  fun copyFileToDestinationUri(context: Context, sourceFile: File, destUri: Uri): Result<Long> {
    return try {
      val bytes = sourceFile.readBytes()
      context.contentResolver.openOutputStream(destUri)?.use { output ->
        output.write(bytes)
        output.flush()
      } ?: return Result.failure(IOException("Unable to open destination file stream"))
      Result.success(bytes.size.toLong())
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  fun shareFile(context: Context, file: File, mimeType: String, title: String): Result<Unit> {
    return try {
      val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
      )
      val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      val chooser = Intent.createChooser(intent, "Share $title").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(chooser)
      Result.success(Unit)
    } catch (e: Exception) {
      android.util.Log.e("ExportService", "Failed to share file: ${e.message}", e)
      Result.failure(e)
    }
  }

  /**
   * Safe A4 PDF renderer delegating to Android's native [PdfDocument] backend in production.
   * Genuine I/O or rendering errors are propagated loudly via [IOException] with zero silent stub fallbacks.
   */
  fun renderPdfSafely(
    context: Context?,
    fileName: String,
    title: String,
    subtitle: String,
    tableHeaders: List<String>,
    tableRows: List<List<String>>,
    summaryCards: List<Pair<String, String>> = emptyList(),
    overrideDir: File? = null
  ): File {
    val exportDir = resolveExportDir(context, overrideDir)
    val file = File(exportDir, fileName)
    val backend = testPdfRenderBackend ?: productionPdfRenderBackend
    backend.render(file, title, subtitle, summaryCards, tableHeaders, tableRows)

    if (!validateExportedFile(file, ExportFormat.PDF)) {
      throw IOException("Generated PDF failed validation: ${file.name}")
    }
    return file
  }
}
