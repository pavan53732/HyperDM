package com.hyperdm.app.features.pdf

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream

/**
 * Exports webpage text content to a paginated A4 PDF using the platform [PdfDocument] API
 * (minSdk 26, no manifest permissions or third-party libraries required) (2.18.13, 2.25.5).
 */
object PdfExporter {

    private const val PAGE_WIDTH = 595 // A4 in points
    private const val PAGE_HEIGHT = 842
    private const val MARGIN_X = 40f
    private const val MARGIN_TOP = 48f
    private const val LINE_HEIGHT = 16f

    fun writePdf(outputStream: OutputStream, title: String, bodyText: String) {
        val document = PdfDocument()
        try {
            val pages = PdfPaginator.paginate(
                bodyText,
                maxCharsPerLine = PdfPaginator.MAX_LINE_CHARS,
                maxLinesPerPage = PdfPaginator.MAX_LINES_PER_PAGE,
            )
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                textSize = 11f
                typeface = Typeface.SANS_SERIF
            }
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.DKGRAY
                textSize = 15f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.GRAY
                textSize = 9f
            }

            pages.forEachIndexed { index, lines ->
                val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, index + 1).create()
                val page = document.startPage(info)
                try {
                    val canvas = page.canvas
                    var y = MARGIN_TOP
                    if (index == 0) {
                        val safeTitle = title.ifBlank { "Page" }
                        canvas.drawText(safeTitle.take(110), MARGIN_X, y, headerPaint)
                        y += 28f
                    }
                    for (line in lines) {
                        if (line.isNotEmpty()) {
                            canvas.drawText(line, MARGIN_X, y, bodyPaint)
                        }
                        y += LINE_HEIGHT
                    }
                    canvas.drawText("${index + 1} / ${pages.size}", PAGE_WIDTH / 2f - 14f, PAGE_HEIGHT - 20f, footerPaint)
                } finally {
                    document.finishPage(page)
                }
            }
            document.writeTo(outputStream)
        } finally {
            document.close()
        }
    }
}
