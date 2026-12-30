package com.docstudio.core.print

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.docstudio.core.model.PageSize
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Sends an already-rendered PDF to Android's print framework, which discovers
 * Wi-Fi/IPP/Bluetooth printers through the system print service and offers
 * "Save as PDF". The PDF page box already carries the exact physical size, so
 * the job is handed over without re-rendering or rasterising.
 */
@Singleton
class SystemPrintService @Inject constructor() {

    /**
     * Opens the system print dialog for [pdfFile]. Returns false when no print
     * service is available or the file is missing.
     */
    fun printPdf(
        context: Context,
        jobName: String,
        pdfFile: File,
        pageSize: PageSize,
        pageCount: Int,
    ): Boolean {
        if (!pdfFile.isFile) return false
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
        val attributes = PrintAttributes.Builder()
            .setMediaSize(pageSize.toAndroidMediaSize())
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        val adapter = PdfFilePrintAdapter(jobName, pdfFile, pageCount)
        return try {
            printManager.print(jobName, adapter, attributes)
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Maps document page sizes to Android print media sizes in mils (1/1000 inch). */
internal fun PageSize.toAndroidMediaSize(): PrintAttributes.MediaSize {
    val portraitSize = portrait()
    val landscape = isLandscape
    val base = when {
        portraitSize.matches(PageSize.A4) -> PrintAttributes.MediaSize.ISO_A4
        portraitSize.matches(PageSize.A5) -> PrintAttributes.MediaSize.ISO_A5
        portraitSize.matches(PageSize.A3) -> PrintAttributes.MediaSize.ISO_A3
        portraitSize.matches(PageSize.LETTER) -> PrintAttributes.MediaSize.NA_LETTER
        portraitSize.matches(PageSize.LEGAL) -> PrintAttributes.MediaSize.NA_LEGAL
        else -> {
            val widthMils = (portraitSize.widthMm / 25.4 * 1000.0).roundToInt()
            val heightMils = (portraitSize.heightMm / 25.4 * 1000.0).roundToInt()
            PrintAttributes.MediaSize(
                "DOCSTUDIO_${widthMils}x${heightMils}",
                "DocStudio ${formatMm(portraitSize.widthMm)} × ${formatMm(portraitSize.heightMm)} mm",
                widthMils,
                heightMils,
            )
        }
    }
    return if (landscape) base.asLandscape() else base.asPortrait()
}

private fun PageSize.matches(other: PageSize): Boolean =
    abs(widthMm - other.widthMm) <= 1.0 && abs(heightMm - other.heightMm) <= 1.0

private fun formatMm(value: Double): String =
    if (abs(value - value.roundToInt()) < 0.05) value.roundToInt().toString() else String.format("%.1f", value)

private class PdfFilePrintAdapter(
    private val jobName: String,
    private val pdfFile: File,
    private val pageCount: Int,
) : PrintDocumentAdapter() {

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback?,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback?.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder(jobName)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(pageCount)
            .build()
        callback?.onLayoutFinished(info, oldAttributes != newAttributes)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor?,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback?,
    ) {
        if (destination == null) {
            callback?.onWriteFailed(null)
            return
        }
        try {
            FileOutputStream(destination.fileDescriptor).use { output ->
                pdfFile.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancellationSignal?.isCanceled == true) {
                            callback?.onWriteCancelled()
                            return
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (error: IOException) {
            callback?.onWriteFailed(error.message)
        } finally {
            runCatching { destination.close() }
        }
    }
}
