package com.docstudio.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateSlotsTest {

    @Test
    fun templateSlotsOnlyReturnsMarkedShapeLayers() {
        val slot = ShapeLayer(
            transform = LayerTransform(10.0, 20.0, 35.0, 45.0),
            fillColorArgb = null,
            strokeColorArgb = 0xFF94A3B8.toInt(),
            strokeWidthMm = 0.25,
            slotLabel = "Photo 1",
        )
        val plainShape = ShapeLayer(transform = LayerTransform(0.0, 0.0, 20.0, 20.0))
        val text = TextLayer(transform = LayerTransform(0.0, 0.0, 40.0, 10.0), text = "Slot 1")
        val page = Page(layers = listOf(plainShape, slot, text))

        val slots = page.templateSlots()
        assertEquals(1, slots.size)
        val only = slots.single()
        assertEquals(slot.id, only.layerId)
        assertEquals("Photo 1", only.label)
        assertEquals(35.0, only.widthMm, 1e-9)
        assertEquals(45.0, only.heightMm, 1e-9)
        assertEquals(35.0 / 45.0, only.aspectRatio, 1e-9)
    }

    @Test
    fun centerCropToAspectTrimsWidthForSquareSlotFromLandscapePhoto() {
        val full = CropRect.FULL
        // 4:3 source content cropped to 1:1 -> keep full height, trim width to 0.75.
        val cropped = full.centerCropToAspect(contentAspect = 4.0 / 3.0, targetAspect = 1.0)
        assertEquals(0.75f, cropped.width, 1e-4f)
        assertEquals(0.0f, cropped.top, 1e-6f)
        assertEquals(1.0f, cropped.bottom, 1e-6f)
        assertEquals(0.125f, cropped.left, 1e-4f)
        assertEquals(0.875f, cropped.right, 1e-4f)
    }

    @Test
    fun centerCropToAspectTrimsHeightForPortraitSlotFromLandscapePhoto() {
        val cropped = CropRect.FULL.centerCropToAspect(contentAspect = 1.0, targetAspect = 2.0)
        assertEquals(1.0f, cropped.width, 1e-6f)
        assertEquals(0.5f, cropped.height, 1e-4f)
        assertEquals(0.25f, cropped.top, 1e-4f)
        assertEquals(0.75f, cropped.bottom, 1e-4f)
    }

    @Test
    fun centerCropStaysInsideExistingCropAndNeverGrows() {
        val base = CropRect(left = 0.2f, top = 0.1f, right = 0.8f, bottom = 0.9f)
        val square = base.centerCropToAspect(contentAspect = 2.0, targetAspect = 1.0)
        assertTrue(square.left >= base.left - 1e-6f)
        assertTrue(square.right <= base.right + 1e-6f)
        assertEquals(base.top, square.top, 1e-6f)
        assertEquals(base.bottom, square.bottom, 1e-6f)
        assertEquals(base.width * 0.5f, square.width, 1e-4f)
        assertEquals(0.5f, (square.left + square.right) / 2f, 1e-4f)

        val tall = base.centerCropToAspect(contentAspect = 0.5, targetAspect = 1.0)
        assertTrue(tall.top >= base.top - 1e-6f)
        assertTrue(tall.bottom <= base.bottom + 1e-6f)
        assertEquals(base.left, tall.left, 1e-6f)
        assertEquals(base.right, tall.right, 1e-6f)
        assertEquals(base.height * 0.5f, tall.height, 1e-4f)
    }

    @Test
    fun centerCropKeepsRectWhenAspectAlreadyMatches() {
        val base = CropRect(left = 0.1f, top = 0.2f, right = 0.7f, bottom = 0.8f)
        assertEquals(base, base.centerCropToAspect(contentAspect = 1.0, targetAspect = 1.0))
        // Invalid aspects are ignored.
        assertEquals(base, base.centerCropToAspect(contentAspect = 0.0, targetAspect = 1.0))
        assertEquals(base, base.centerCropToAspect(contentAspect = 1.0, targetAspect = Double.NaN))
    }

    @Test
    fun containWithinFitsAndCentersWithoutChangingAspect() {
        val wide = LayerTransform(xMm = 0.0, yMm = 0.0, widthMm = 100.0, heightMm = 50.0, rotationDeg = 12.0)
        val box = LayerTransform(xMm = 10.0, yMm = 20.0, widthMm = 40.0, heightMm = 40.0)
        val fitted = wide.containWithin(box)
        assertEquals(40.0, fitted.widthMm, 1e-9)
        assertEquals(20.0, fitted.heightMm, 1e-9)
        assertEquals(10.0, fitted.xMm, 1e-9)
        assertEquals(30.0, fitted.yMm, 1e-9)
        assertEquals(0.0, fitted.rotationDeg, 1e-9)
    }
}
