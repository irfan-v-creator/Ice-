package com.example

import com.example.service.ExportDocumentService
import com.example.service.PdfRenderBackend
import org.junit.rules.ExternalResource
import java.io.File

/**
 * JVM / Robolectric test-only PDF rendering backend.
 * Production code in app/src/main uses Android's native PdfDocument directly and never writes stub PDFs.
 */
object TestPdfBackendSupport {

  private fun escapePdfLiteral(raw: String): String {
    return raw
      .replace("\\", "\\\\")
      .replace("(", "\\(")
      .replace(")", "\\)")
      .replace("\r", " ")
      .replace("\n", " ")
  }

  private val jvmTestPdfBackend = PdfRenderBackend { file: File,
    title: String,
    subtitle: String,
    summaryCards: List<Pair<String, String>>,
    tableHeaders: List<String>,
    tableRows: List<List<String>> ->
    val rowsPerPage = 42
    val rowChunks = if (tableRows.isEmpty()) listOf(emptyList()) else tableRows.chunked(rowsPerPage)
    val objects = mutableListOf<Pair<Int, String>>()
    val pageIds = mutableListOf<Int>()
    var nextObjId = 3
    val fontObjId = nextObjId++
    objects.add(fontObjId to "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")

    rowChunks.forEachIndexed { pageIdx, chunk ->
      val pageObjId = nextObjId++
      val contentObjId = nextObjId++
      pageIds.add(pageObjId)
      val bodyContent = buildString {
        var y = 800
        if (pageIdx == 0) {
          appendLine("BT /F1 12 Tf 36 $y Td (${escapePdfLiteral(title)}) Tj ET")
          y -= 18
          appendLine("BT /F1 9 Tf 36 $y Td (${escapePdfLiteral(subtitle)}) Tj ET")
          y -= 16
          if (summaryCards.isNotEmpty()) {
            appendLine("BT /F1 8 Tf 36 $y Td (${escapePdfLiteral(summaryCards.joinToString(" | ") { "${it.first}: ${it.second}" })}) Tj ET")
            y -= 16
          }
        } else {
          appendLine("BT /F1 10 Tf 36 $y Td (${escapePdfLiteral("$title (cont.)")}) Tj ET")
          y -= 18
        }
        appendLine("BT /F1 9 Tf 36 $y Td (Headers: ${escapePdfLiteral(tableHeaders.joinToString(" | "))}) Tj ET")
        y -= 16
        if (chunk.isEmpty()) {
          appendLine("BT /F1 8 Tf 36 $y Td (No records found for selected period.) Tj ET")
        } else {
          chunk.forEach { r ->
            appendLine("BT /F1 8 Tf 36 $y Td (${escapePdfLiteral(r.joinToString(" | "))}) Tj ET")
            y -= 14
          }
        }
        appendLine("BT /F1 8 Tf 520 20 Td (Page ${pageIdx + 1}) Tj ET")
      }
      objects.add(
        pageObjId to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 $fontObjId 0 R >> >> /Contents $contentObjId 0 R >>"
      )
      objects.add(
        contentObjId to "<< /Length ${bodyContent.toByteArray(Charsets.ISO_8859_1).size} >>\nstream\n${bodyContent}endstream"
      )
    }

    val pdfBytes = buildString {
      append("%PDF-1.4\n")
      append("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
      append("2 0 obj << /Type /Pages /Kids [${pageIds.joinToString(" ") { "$it 0 R" }}] /Count ${pageIds.size} >> endobj\n")
      objects.forEach { (id, body) ->
        append("$id 0 obj $body endobj\n")
      }
      append("%%EOF\n")
    }
    file.writeText(pdfBytes, Charsets.ISO_8859_1)
  }

  fun install() {
    ExportDocumentService.setPdfRenderBackendForTest(jvmTestPdfBackend)
  }

  fun reset() {
    ExportDocumentService.setPdfRenderBackendForTest(null)
  }
}

class TestPdfBackendRule : ExternalResource() {
  override fun before() {
    TestPdfBackendSupport.install()
  }

  override fun after() {
    TestPdfBackendSupport.reset()
  }
}
