package com.docstudio.core.rendering

import com.docstudio.core.model.PageSize
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class PixelSize(val width: Int, val height: Int)

/** Position and size of one render tile in full-page output pixels. */
data class TileSpec(val x: Int, val y: Int, val width: Int, val height: Int)

/** Pure size/tiling math shared by preview, raster export and tile-based PDF export. */
object RenderMath {

    /** Default tile edge in pixels; keeps every intermediate bitmap under ~16 MB. */
    const val DEFAULT_TILE_SIZE: Int = 2048

    /** Safety cap so a huge custom page at 600 DPI cannot exhaust memory. */
    const val DEFAULT_MAX_PIXELS: Long = 48_000_000L

    const val MM_PER_INCH: Double = 25.4
    const val POINTS_PER_INCH: Double = 72.0

    /**
     * Full-page pixel size at [dpi]. When the page would exceed [maxPixels] the
     * output is scaled down uniformly (the renderer then uses the effective
     * DPI derived from the actual pixel width so geometry stays exact).
     */
    fun outputSizeFor(
        pageSize: PageSize,
        dpi: Int,
        maxPixels: Long = DEFAULT_MAX_PIXELS,
    ): PixelSize {
        require(dpi > 0) { "dpi must be positive" }
        val pxPerMm = dpi / MM_PER_INCH
        var width = max(1, (pageSize.widthMm * pxPerMm).roundToInt())
        var height = max(1, (pageSize.heightMm * pxPerMm).roundToInt())
        val pixels = width.toLong() * height.toLong()
        if (pixels > maxPixels) {
            val factor = sqrt(maxPixels.toDouble() / pixels.toDouble())
            width = max(1, (width * factor).toInt())
            height = max(1, (height * factor).toInt())
        }
        return PixelSize(width, height)
    }

    /** Splits a page bitmap into row-major tiles of at most [tileSize] pixels per edge. */
    fun tiles(width: Int, height: Int, tileSize: Int = DEFAULT_TILE_SIZE): List<TileSpec> {
        require(width > 0 && height > 0 && tileSize > 0)
        val result = ArrayList<TileSpec>()
        var y = 0
        while (y < height) {
            val tileHeight = minOf(tileSize, height - y)
            var x = 0
            while (x < width) {
                val tileWidth = minOf(tileSize, width - x)
                result += TileSpec(x = x, y = y, width = tileWidth, height = tileHeight)
                x += tileSize
            }
            y += tileSize
        }
        return result
    }

    fun mmToPdfPoints(mm: Double): Float = (mm / MM_PER_INCH * POINTS_PER_INCH).toFloat()

    fun pointsToMm(points: Double): Double = points / POINTS_PER_INCH * MM_PER_INCH
}
