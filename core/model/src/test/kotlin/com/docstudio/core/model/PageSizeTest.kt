package com.docstudio.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSizeTest {

    @Test
    fun `a4 dimensions match iso 216`() {
        assertEquals(210.0, PageSize.A4.widthMm, 0.001)
        assertEquals(297.0, PageSize.A4.heightMm, 0.001)
        assertFalse(PageSize.A4.isLandscape)
        assertEquals(210.0 / 297.0, PageSize.A4.aspectRatio, 1e-9)
    }

    @Test
    fun `portrait and landscape are idempotent`() {
        val landscape = PageSize.A4.landscape()
        assertTrue(landscape.isLandscape)
        assertEquals(297.0, landscape.widthMm, 0.001)
        assertEquals(210.0, landscape.heightMm, 0.001)
        assertEquals(landscape, landscape.landscape())
        assertEquals(PageSize.A4, landscape.portrait())
        assertEquals(PageSize.A4, PageSize.A4.portrait())
        assertEquals(PageSize.A4, landscape.rotated())
    }

    @Test
    fun `presets reference the standard sizes`() {
        assertEquals(PageSize.A4, PaperPreset.A4.pageSize)
        assertEquals(PageSize.LETTER, PaperPreset.LETTER.pageSize)
        assertEquals(85.6, PageSize.ID_CARD.widthMm, 0.001)
        assertEquals(53.98, PageSize.ID_CARD.heightMm, 0.001)
        assertEquals(35.0, PageSize.PASSPORT_PHOTO.widthMm, 0.001)
        assertEquals(45.0, PageSize.PASSPORT_PHOTO.heightMm, 0.001)
    }

    @Test
    fun `invalid page sizes are rejected`() {
        assertTrue(runCatching { PageSize(0.0, 100.0) }.isFailure)
        assertTrue(runCatching { PageSize(100.0, -1.0) }.isFailure)
    }

    @Test
    fun `retention defaults to 24 hours`() {
        val updatedAt = 1_000_000L
        assertEquals(24L * 60 * 60 * 1000, Retention.TTL_MILLIS)
        assertEquals(updatedAt + Retention.TTL_MILLIS, Retention.expiresAt(updatedAt))
    }
}
