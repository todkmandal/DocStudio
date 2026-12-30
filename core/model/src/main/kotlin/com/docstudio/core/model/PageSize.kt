package com.docstudio.core.model

import kotlinx.serialization.Serializable

/**
 * Physical page size in millimetres. The document model always stores real
 * world dimensions so that rendering at 300/600 DPI maps to exact paper sizes.
 */
@Serializable
data class PageSize(
    val widthMm: Double,
    val heightMm: Double,
) {
    init {
        require(widthMm > 0.0 && heightMm > 0.0) { "Page size must be positive" }
    }

    val aspectRatio: Double get() = widthMm / heightMm
    val isLandscape: Boolean get() = widthMm > heightMm

    fun portrait(): PageSize = if (heightMm >= widthMm) this else PageSize(heightMm, widthMm)
    fun landscape(): PageSize = if (widthMm >= heightMm) this else PageSize(heightMm, widthMm)
    fun rotated(): PageSize = PageSize(heightMm, widthMm)

    companion object {
        val A3 = PageSize(297.0, 420.0)
        val A4 = PageSize(210.0, 297.0)
        val A5 = PageSize(148.0, 210.0)
        val LETTER = PageSize(215.9, 279.4)
        val LEGAL = PageSize(215.9, 355.6)

        /** ISO/IEC 7810 ID-1 card size (Aadhaar, PAN, credit cards). */
        val ID_CARD = PageSize(85.6, 53.98)

        /** ICAO passport photo size used by India, EU and many other countries. */
        val PASSPORT_PHOTO = PageSize(35.0, 45.0)
    }
}

/** Standard paper presets offered when creating or resizing a page. */
enum class PaperPreset(val pageSize: PageSize) {
    A3(PageSize.A3),
    A4(PageSize.A4),
    A5(PageSize.A5),
    LETTER(PageSize.LETTER),
    LEGAL(PageSize.LEGAL),
}
