package com.docstudio.core.rendering

import android.content.Context
import android.graphics.Bitmap
import com.docstudio.core.model.Page
import com.docstudio.core.model.Project
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Writes a multi-page PDF where every page has its exact physical dimensions
 * (mm -> PDF points) and is composed from high-DPI JPEG tiles rendered by the
 * caller. JPEG bytes are embedded directly (DCTDecode) with no extra loss and
 * without re-compression.
 */
internal class PdfExportWriter(context: Context) {

    private val appContext = context.applicationContext

    fun write(
        project: Project,
        pageIndices: List<Int>,
        dpi: Int,
        jpegQuality: Int,
        outputFile: File,
        renderPage: (Page, (TileSpec, Bitmap) -> Unit) -> Unit,
    ) {
        PDFBoxResourceLoader.init(appContext)
        val quality = jpegQuality.coerceIn(40, 100)
        val document = PDDocument()
        try {
            var tileCounter = 0
            pageIndices.forEachIndexed { logicalPageIndex, pageIndex ->
                val page = project.pages[pageIndex]
                val size = RenderMath.outputSizeFor(page.size, dpi)
                val pageWidthPt = RenderMath.mmToPdfPoints(page.size.widthMm)
                val pageHeightPt = RenderMath.mmToPdfPoints(page.size.heightMm)
                val pdfPage = PDPage(PDRectangle(pageWidthPt, pageHeightPt))
                document.addPage(pdfPage)

                val stream = PDPageContentStream(document, pdfPage)
                try {
                    renderPage(page) { spec, tile ->
                        val jpeg = ByteArrayOutputStream().use { output ->
                            if (!tile.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                                throw ExportException("Could not encode PDF tile")
                            }
                            output.toByteArray()
                        }
                        val image = PDImageXObject.createFromByteArray(
                            document,
                            jpeg,
                            "page${logicalPageIndex + 1}-tile${tileCounter++}",
                        )
                        val widthPt = spec.width.toFloat() / size.width * pageWidthPt
                        val heightPt = spec.height.toFloat() / size.height * pageHeightPt
                        val leftPt = spec.x.toFloat() / size.width * pageWidthPt
                        val topPt = spec.y.toFloat() / size.height * pageHeightPt
                        // PDF origin is bottom-left: flip the tile's top offset.
                        stream.drawImage(image, leftPt, pageHeightPt - topPt - heightPt, widthPt, heightPt)
                    }
                } finally {
                    stream.close()
                }
            }
            FileOutputStream(outputFile).use { output -> document.save(output) }
        } finally {
            document.close()
        }
    }
}
