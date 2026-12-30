package com.docstudio.core.rendering

import android.graphics.Bitmap
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Encodes raster exports. Without a target size the bitmap is encoded at the
 * requested [quality]. With a target KB the encoder searches for the highest
 * quality (or, for PNG, the largest scale) that lands inside the allowed
 * tolerance window around the target, downscaling only when even the lowest
 * quality is too large.
 */
internal object RasterTargetEncoder {

    private const val MIN_QUALITY = 5
    private const val MAX_QUALITY = 100
    private const val MAX_DOWNSCALE_STEPS = 8
    private const val DOWNSCALE_FACTOR = 0.85
    private const val PNG_MIN_SCALE = 0.1
    private const val PNG_SEARCH_STEPS = 7

    data class EncodedBitmap(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val quality: Int?,
        val withinTolerance: Boolean?,
    )

    fun encode(bitmap: Bitmap, format: ExportFormat, quality: Int, targetKb: Int?): EncodedBitmap {
        if (format == ExportFormat.PDF) throw ExportException("PDF is encoded separately")
        if (targetKb == null || targetKb <= 0) {
            val q = quality.coerceIn(1, MAX_QUALITY)
            val bytes = compress(bitmap, format, q)
                ?: throw ExportException("Could not encode ${format.displayName}")
            return EncodedBitmap(
                bytes = bytes,
                width = bitmap.width,
                height = bitmap.height,
                quality = if (format == ExportFormat.PNG) null else q,
                withinTolerance = null,
            )
        }
        val targetBytes = targetKb.toLong() * 1024L
        return when (format) {
            ExportFormat.PNG -> encodePngToTarget(bitmap, targetBytes)
            ExportFormat.JPG, ExportFormat.WEBP -> encodeLossyToTarget(bitmap, format, targetBytes)
            ExportFormat.PDF -> throw ExportException("PDF target size is not supported")
        }
    }

    private fun encodeLossyToTarget(bitmap: Bitmap, format: ExportFormat, targetBytes: Long): EncodedBitmap {
        val tolerance = toleranceFor(targetBytes)
        val upper = targetBytes + tolerance
        val lower = max(1L, targetBytes - tolerance)
        var work: Bitmap = bitmap
        var owned = false
        try {
            var scale = 1.0
            for (attempt in 0..MAX_DOWNSCALE_STEPS) {
                val found = bestQualityUnder(work, format, upper)
                if (found != null) {
                    return EncodedBitmap(
                        bytes = found.first,
                        width = work.width,
                        height = work.height,
                        quality = found.second,
                        withinTolerance = found.first.size.toLong() in lower..upper,
                    )
                }
                if (attempt == MAX_DOWNSCALE_STEPS) break
                scale *= DOWNSCALE_FACTOR
                val nextWidth = max(1, (bitmap.width * scale).roundToInt())
                val nextHeight = max(1, (bitmap.height * scale).roundToInt())
                if (nextWidth == work.width && nextHeight == work.height) continue
                val next = Bitmap.createScaledBitmap(bitmap, nextWidth, nextHeight, true)
                if (next === bitmap) break
                if (owned && work !== bitmap) work.recycle()
                work = next
                owned = true
            }
            val fallback = compress(work, format, MIN_QUALITY)
                ?: throw ExportException("Could not encode ${format.displayName}")
            return EncodedBitmap(
                bytes = fallback,
                width = work.width,
                height = work.height,
                quality = MIN_QUALITY,
                withinTolerance = fallback.size.toLong() in lower..upper,
            )
        } finally {
            if (owned && work !== bitmap) work.recycle()
        }
    }

    /** Highest quality in [MIN_QUALITY, MAX_QUALITY] whose output fits in [maxBytes], or null if none fit. */
    private fun bestQualityUnder(bitmap: Bitmap, format: ExportFormat, maxBytes: Long): Pair<ByteArray, Int>? {
        val bestCase = compress(bitmap, format, MAX_QUALITY) ?: return null
        if (bestCase.size <= maxBytes) return bestCase to MAX_QUALITY
        val worstCase = compress(bitmap, format, MIN_QUALITY) ?: return null
        if (worstCase.size > maxBytes) return null
        var low = MIN_QUALITY
        var high = MAX_QUALITY - 1
        var bestBytes = worstCase
        var bestQuality = MIN_QUALITY
        while (low <= high) {
            val mid = (low + high) ushr 1
            val bytes = compress(bitmap, format, mid) ?: break
            if (bytes.size <= maxBytes) {
                bestBytes = bytes
                bestQuality = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return bestBytes to bestQuality
    }

    private fun encodePngToTarget(bitmap: Bitmap, targetBytes: Long): EncodedBitmap {
        val tolerance = toleranceFor(targetBytes)
        val upper = targetBytes + tolerance
        val lower = max(1L, targetBytes - tolerance)
        val full = compress(bitmap, ExportFormat.PNG, 100)
            ?: throw ExportException("Could not encode PNG")
        if (full.size <= upper) {
            return EncodedBitmap(full, bitmap.width, bitmap.height, null, full.size.toLong() >= lower)
        }
        var low = PNG_MIN_SCALE
        var high = 1.0
        var best: EncodedBitmap? = null
        repeat(PNG_SEARCH_STEPS) {
            val mid = (low + high) / 2.0
            val width = max(1, (bitmap.width * mid).roundToInt())
            val height = max(1, (bitmap.height * mid).roundToInt())
            val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
            val bytes = try {
                compress(scaled, ExportFormat.PNG, 100)
            } finally {
                scaled.recycle()
            } ?: throw ExportException("Could not encode PNG")
            if (bytes.size <= upper) {
                val candidate = EncodedBitmap(bytes, width, height, null, bytes.size.toLong() >= lower)
                val current = best
                if (current == null || candidate.bytes.size > current.bytes.size) best = candidate
                low = mid
            } else {
                high = mid
            }
        }
        best?.let { return it }
        val width = max(1, (bitmap.width * PNG_MIN_SCALE).roundToInt())
        val height = max(1, (bitmap.height * PNG_MIN_SCALE).roundToInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val bytes = try {
            compress(scaled, ExportFormat.PNG, 100)
        } finally {
            scaled.recycle()
        } ?: throw ExportException("Could not encode PNG")
        return EncodedBitmap(bytes, width, height, null, false)
    }

    private fun toleranceFor(targetBytes: Long): Long =
        max(ExportDefaults.MIN_TOLERANCE_BYTES, (targetBytes * ExportDefaults.TOLERANCE_FRACTION).toLong())

    private fun compress(bitmap: Bitmap, format: ExportFormat, quality: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val ok = when (format) {
            ExportFormat.JPG -> bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            ExportFormat.PNG -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            ExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, output)
            } else {
                @Suppress("DEPRECATION")
                bitmap.compress(Bitmap.CompressFormat.WEBP, quality, output)
            }
            ExportFormat.PDF -> false
        }
        return if (ok && output.size() > 0) output.toByteArray() else null
    }
}
