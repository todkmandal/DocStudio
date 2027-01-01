package com.docstudio.core.rendering

import android.content.Context
import android.graphics.Bitmap
import com.docstudio.core.common.coroutines.DefaultDispatcher
import com.docstudio.core.files.ProjectFiles
import com.docstudio.core.model.Project
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns a [Project] into shareable files in the app's exports directory:
 *
 * - PDF: multi-page, exact mm page boxes, 2048 px JPEG tiles embedded directly.
 * - JPG/PNG/WebP: one file per exported page, optional target-KB encoding.
 *
 * Exports inherit the 24 hour retention policy and are purged by the cleanup worker.
 */
@Singleton
class DocumentExporter @Inject constructor(
    @ApplicationContext context: Context,
    private val renderer: DocumentRenderer,
    private val projectFiles: ProjectFiles,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) {
    private val pdfWriter = PdfExportWriter(context)

    suspend fun export(project: Project, request: ExportRequest): ExportResult =
        withContext(defaultDispatcher) {
            try {
                exportInternal(project, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: ExportException) {
                throw error
            } catch (error: OutOfMemoryError) {
                throw ExportException(
                    "Not enough memory at ${request.dpi} DPI. Try a lower DPI or fewer pages.",
                    error,
                )
            } catch (error: IOException) {
                throw ExportException("Could not write the export file: ${error.message}", error)
            } catch (error: Exception) {
                throw ExportException("Export failed: ${error.message ?: error.javaClass.simpleName}", error)
            }
        }

    private fun exportInternal(project: Project, request: ExportRequest): ExportResult {
        if (request.dpi !in MIN_DPI..MAX_DPI) {
            throw ExportException("Unsupported DPI: ${request.dpi}. Use $MIN_DPI-$MAX_DPI.")
        }
        request.targetKb?.let { target ->
            if (target <= 0) throw ExportException("Target size must be a positive number of KB")
        }
        val pageIndices = (request.pageIndices ?: project.pages.indices.toList())
            .distinct()
            .filter { it in project.pages.indices }
        if (pageIndices.isEmpty()) throw ExportException("Select at least one page to export")

        val exportsDir = projectFiles.exportsDir()
        if (!exportsDir.exists() && !exportsDir.mkdirs()) {
            throw ExportException("Could not create the exports folder")
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val baseName = "${sanitizeExportName(project.name)}-$stamp"

        val files = when (request.format) {
            ExportFormat.PDF -> listOf(exportPdf(project, pageIndices, request, exportsDir, baseName))
            else -> exportRasterPages(project, pageIndices, request, exportsDir, baseName)
        }
        return ExportResult(format = request.format, files = files, projectName = project.name)
    }

    private fun exportPdf(
        project: Project,
        pageIndices: List<Int>,
        request: ExportRequest,
        exportsDir: File,
        baseName: String,
    ): ExportedFile {
        val file = uniqueFile(exportsDir, baseName, ExportFormat.PDF.extension)
        val targetKb = request.targetKb?.takeIf { it > 0 }
        var chosenDpi = request.dpi
        var withinTolerance: Boolean? = null
        if (targetKb == null) {
            pdfWriter.write(
                project = project,
                pageIndices = pageIndices,
                dpi = request.dpi,
                jpegQuality = request.quality,
                outputFile = file,
                renderPage = { page, onTile ->
                    renderer.renderTilesSync(project.id, page, request.dpi) { spec, tile -> onTile(spec, tile) }
                },
            )
        } else {
            // Exact-size PDF: retry with lower/higher quality and DPI until the
            // file lands within ±10% of the target (closest attempt wins).
            val targetBytes = targetKb.toLong() * 1024L
            val toleranceBytes = maxOf(targetBytes / 10, 4096L)
            var dpi = request.dpi
            var quality = request.quality.coerceIn(40, 100)
            var bestFile: File? = null
            var bestDiff = Long.MAX_VALUE
            var bestWithin = false
            val attempts = mutableListOf<File>()
            for (attempt in 0 until 4) {
                val tmp = File(exportsDir, "$baseName-attempt$attempt.pdf")
                attempts += tmp
                val attemptDpi = dpi
                val attemptQuality = quality
                pdfWriter.write(
                    project = project,
                    pageIndices = pageIndices,
                    dpi = attemptDpi,
                    jpegQuality = attemptQuality,
                    outputFile = tmp,
                    renderPage = { page, onTile ->
                        renderer.renderTilesSync(project.id, page, attemptDpi) { spec, tile -> onTile(spec, tile) }
                    },
                )
                val size = tmp.length()
                val diff = kotlin.math.abs(size - targetBytes)
                val within = diff <= toleranceBytes
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestFile = tmp
                    bestWithin = within
                    chosenDpi = attemptDpi
                }
                if (within) break
                if (size > targetBytes) {
                    if (quality > 50) quality = (quality * 0.72).toInt().coerceAtLeast(35)
                    else dpi = (dpi * 0.8).toInt().coerceAtLeast(72)
                } else {
                    if (quality < 95) quality = (quality * 1.25).toInt().coerceAtMost(98)
                    else dpi = (dpi * 1.2).toInt().coerceAtMost(MAX_DPI)
                }
            }
            val winner = bestFile ?: throw ExportException("PDF export failed")
            winner.copyTo(file, overwrite = true)
            attempts.forEach { it.delete() }
            withinTolerance = bestWithin
        }
        val firstPage = project.pages[pageIndices.first()]
        val firstSize = RenderMath.outputSizeFor(firstPage.size, chosenDpi)
        val pagesLabel = if (pageIndices.size == 1) "1 page" else "${pageIndices.size} pages"
        val targetLabel = targetKb?.let { " · target $it KB" } ?: ""
        return ExportedFile(
            file = file,
            label = "PDF · $pagesLabel · $chosenDpi DPI$targetLabel",
            mimeType = ExportFormat.PDF.mimeType,
            widthPx = firstSize.width,
            heightPx = firstSize.height,
            pageCount = pageIndices.size,
            sizeBytes = file.length(),
            targetKb = targetKb,
            targetWithinTolerance = withinTolerance,
        )
    }

    private fun exportRasterPages(
        project: Project,
        pageIndices: List<Int>,
        request: ExportRequest,
        exportsDir: File,
        baseName: String,
    ): List<ExportedFile> {
        val singlePage = pageIndices.size == 1
        val results = ArrayList<ExportedFile>(pageIndices.size)
        pageIndices.forEachIndexed { position, pageIndex ->
            val page = project.pages[pageIndex]
            val suffix = if (singlePage) "" else "-page-${(position + 1).toString().padStart(2, '0')}"
            val file = uniqueFile(exportsDir, "$baseName$suffix", request.format.extension)
            val bitmap: Bitmap = renderer.renderPageSync(project.id, page, request.dpi)
            val encoded = try {
                RasterTargetEncoder.encode(bitmap, request.format, request.quality, request.targetKb)
            } finally {
                bitmap.recycle()
            }
            FileOutputStream(file).use { output -> output.write(encoded.bytes) }
            val label = buildString {
                append(request.format.displayName)
                append(" · page ").append(pageIndex + 1)
                append(" · ${encoded.width}×${encoded.height} px")
            }
            results += ExportedFile(
                file = file,
                label = label,
                mimeType = request.format.mimeType,
                widthPx = encoded.width,
                heightPx = encoded.height,
                pageCount = 1,
                sizeBytes = file.length(),
                targetKb = request.targetKb?.takeIf { it > 0 },
                targetWithinTolerance = encoded.withinTolerance,
            )
        }
        return results
    }

    private fun sanitizeExportName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[^\\p{L}\\p{N} ._-]+"), "_")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
            .take(MAX_NAME_LENGTH)
        return cleaned.ifBlank { "DocStudio" }
    }

    private fun uniqueFile(directory: File, baseName: String, extension: String): File {
        var candidate = File(directory, "$baseName.$extension")
        var counter = 2
        while (candidate.exists()) {
            candidate = File(directory, "$baseName-$counter.$extension")
            counter++
        }
        return candidate
    }

    private companion object {
        const val MIN_DPI = 72
        const val MAX_DPI = 1200
        const val MAX_NAME_LENGTH = 48
    }
}
