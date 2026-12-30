package com.docstudio.core.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {

    @Test
    fun `25 point 4 mm renders as 300 pixels at 300 dpi`() {
        assertEquals(300.0, Units.mmToPx(25.4, Units.PRINT_DPI), 1e-9)
        assertEquals(600.0, Units.mmToPx(25.4, Units.HIGH_PRINT_DPI), 1e-9)
        assertEquals(25.4, Units.pxToMm(300.0, 300.0), 1e-9)
    }

    @Test
    fun `a4 at 300 dpi is 2480 by 3508 pixels`() {
        assertEquals(2480.31, Units.mmToPx(210.0, 300.0), 0.01)
        assertEquals(3507.87, Units.mmToPx(297.0, 300.0), 0.01)
    }

    @Test
    fun `points convert through inches`() {
        assertEquals(1.0, Units.mmToInch(25.4), 1e-9)
        assertEquals(25.4, Units.inchToMm(1.0), 1e-9)
        assertEquals(12.0 * 25.4 / 72.0, Units.ptToMm(12.0), 1e-9)
        assertEquals(72.0, Units.mmToPt(25.4), 1e-9)
        assertEquals(50.0, Units.ptToPx(12.0, 300.0), 1e-9)
    }

    @Test
    fun `rect geometry basics`() {
        val rect = Rect(left = 10.0, top = 20.0, width = 100.0, height = 50.0)
        assertEquals(110.0, rect.right, 0.0)
        assertEquals(70.0, rect.bottom, 0.0)
        assertEquals(60.0, rect.centerX, 0.0)
        assertEquals(45.0, rect.centerY, 0.0)
        assertEquals(5000.0, rect.area, 0.0)
        assertTrue(rect.contains(Point(10.0, 20.0)))
        assertTrue(rect.contains(rect.center))
        assertFalse(rect.contains(Point(110.1, 70.0)))
    }

    @Test
    fun `intersection returns overlap or null`() {
        val a = Rect(0.0, 0.0, 10.0, 10.0)
        val b = Rect(5.0, 5.0, 10.0, 10.0)
        val overlap = a.intersect(b)
        assertNotNull(overlap)
        assertEquals(Rect(5.0, 5.0, 5.0, 5.0), overlap)

        assertNull(a.intersect(Rect(10.0, 0.0, 5.0, 5.0)))
        assertNull(a.intersect(Rect(20.0, 20.0, 5.0, 5.0)))
    }

    @Test
    fun `fromLTRB and translate behave as expected`() {
        val rect = Rect.fromLTRB(10.0, 10.0, 30.0, 40.0)
        assertEquals(Rect(10.0, 10.0, 20.0, 30.0), rect)
        assertEquals(Rect(15.0, 8.0, 20.0, 30.0), rect.translate(5.0, -2.0))
        assertTrue(runCatching { Rect.fromLTRB(10.0, 0.0, 5.0, 1.0) }.isFailure)
    }

    @Test
    fun `fit contain and cover preserve aspect ratio`() {
        val content = Size(200.0, 100.0)
        val bounds = Size(100.0, 100.0)

        assertEquals(Size(100.0, 50.0), fitSize(content, bounds, FitMode.CONTAIN))
        assertEquals(Size(200.0, 100.0), fitSize(content, bounds, FitMode.COVER))

        val portrait = Size(100.0, 200.0)
        val contained = fitSize(portrait, bounds, FitMode.CONTAIN)
        assertEquals(50.0, contained.width, 1e-9)
        assertEquals(100.0, contained.height, 1e-9)
    }

    @Test
    fun `centered rect shares the bounds centre`() {
        val bounds = Rect(0.0, 0.0, 210.0, 297.0)
        val centered = Rect.centered(Size(85.6, 53.98), bounds)
        assertEquals(105.0, centered.centerX, 1e-9)
        assertEquals(148.5, centered.centerY, 1e-9)
    }
}
