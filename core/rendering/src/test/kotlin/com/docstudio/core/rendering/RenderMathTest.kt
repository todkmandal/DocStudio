package com.docstudio.core.rendering

import com.docstudio.core.model.PageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderMathTest {

    @Test
    fun `A4 at 300 and 600 dpi matches exact paper pixels`() {
        assertEquals(PixelSize(2480, 3508), RenderMath.outputSizeFor(PageSize.A4, 300))
        assertEquals(PixelSize(4961, 7016), RenderMath.outputSizeFor(PageSize.A4, 600))
        assertEquals(PixelSize(637, 900), RenderMath.outputSizeFor(PageSize.A4, 77)) // arbitrary dpi stays proportional
    }

    @Test
    fun `oversized pages are scaled down to the pixel budget while keeping aspect`() {
        val huge = PageSize(500.0, 700.0)
        val size = RenderMath.outputSizeFor(huge, 600, maxPixels = 10_000_000L)
        val pixels = size.width.toLong() * size.height.toLong()
        assertTrue(pixels <= 10_000_000L)
        assertTrue(pixels > 9_000_000L)
        val aspect = size.width.toDouble() / size.height
        assertEquals(500.0 / 700.0, aspect, 0.002)
    }

    @Test
    fun `tiles split A4 300 dpi into four tiles`() {
        val tiles = RenderMath.tiles(2480, 3508, tileSize = 2048)
        assertEquals(
            listOf(
                TileSpec(0, 0, 2048, 2048),
                TileSpec(2048, 0, 432, 2048),
                TileSpec(0, 2048, 2048, 1460),
                TileSpec(2048, 2048, 432, 1460),
            ),
            tiles,
        )
    }

    @Test
    fun `tiles cover every pixel exactly once`() {
        val width = 4096
        val height = 3000
        val tileSize = 1024
        val tiles = RenderMath.tiles(width, height, tileSize)
        var area = 0L
        for (tile in tiles) {
            assertTrue(tile.x >= 0 && tile.y >= 0)
            assertTrue(tile.x + tile.width <= width)
            assertTrue(tile.y + tile.height <= height)
            assertTrue(tile.width <= tileSize && tile.height <= tileSize)
            area += tile.width.toLong() * tile.height.toLong()
        }
        assertEquals(width.toLong() * height.toLong(), area)
        assertEquals(12, tiles.size)
    }

    @Test
    fun `exact tile multiples do not produce empty tiles`() {
        val tiles = RenderMath.tiles(100, 50, tileSize = 50)
        assertEquals(listOf(TileSpec(0, 0, 50, 50), TileSpec(50, 0, 50, 50)), tiles)
    }

    @Test
    fun `millimetres convert to PDF points`() {
        assertEquals(595.28f, RenderMath.mmToPdfPoints(210.0), 0.01f)
        assertEquals(841.89f, RenderMath.mmToPdfPoints(297.0), 0.01f)
        assertEquals(25.4, RenderMath.pointsToMm(72.0), 1e-6)
    }
}
