package com.docstudio.core.rendering

import java.io.File

enum class ExportFormat(val extension: String, val mimeType: String, val displayName: String) {
    PDF("pdf", "application/pdf", "PDF"),
    JPG("jpg", "image/jpeg", "JPG"),
    PNG("png", "image/png", "PNG"),
    WEBP("webp", "image/webp", "WebP"),
}

data class ExportRequest(
    val format: ExportFormat,
    val dpi: Int = ExportDefaults.DEFAULT_DPI,
    /** Used for lossy formats when [targetKb] is null, and as PDF tile JPEG quality. */
    val quality: Int = ExportDefaults.DEFAULT_QUALITY,
    /** Target file size in kilobytes for JPG/PNG/WebP. Ignored for PDF. */
    val targetKb: Int? = null,
    /** Indices into [com.docstudio.core.model.Project.pages]; null means every page. */
    val pageIndices: List<Int>? = null,
)

object ExportDefaults {
    const val DEFAULT_DPI = 300
    const val DEFAULT_QUALITY = 92
    val DPI_OPTIONS = listOf(150, 300, 600)

    /** Target-size exports aim for the requested KB within +/- 10% (minimum 4 KB). */
    const val TOLERANCE_FRACTION = 0.10
    const val MIN_TOLERANCE_BYTES = 4096L
}

/** One produced output file. For raster formats each exported page is its own file. */
data class ExportedFile(
    val file: File,
    val label: String,
    val mimeType: String,
    val widthPx: Int,
    val heightPx: Int,
    val pageCount: Int,
    val sizeBytes: Long,
    val targetKb: Int? = null,
    /** `null` when no target size was requested; false when the closest possible size is outside tolerance. */
    val targetWithinTolerance: Boolean? = null,
)

data class ExportResult(
    val format: ExportFormat,
    val files: List<ExportedFile>,
    val projectName: String,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
    val mimeType: String get() = format.mimeType
}

class ExportException(message: String, cause: Throwable? = null) : Exception(message, cause)
