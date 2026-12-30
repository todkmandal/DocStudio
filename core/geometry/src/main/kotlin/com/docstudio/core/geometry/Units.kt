package com.docstudio.core.geometry

/**
 * Unit conversions between millimetres (the document model) and device /
 * print units (pixels at a given DPI, PostScript points, inches).
 */
object Units {
    const val MM_PER_INCH: Double = 25.4
    const val MM_PER_POINT: Double = MM_PER_INCH / 72.0

    /** Standard print quality used by DocStudio's export pipeline. */
    const val PRINT_DPI: Double = 300.0

    /** High quality print DPI for small text, passport photos and ID cards. */
    const val HIGH_PRINT_DPI: Double = 600.0

    fun mmToPx(mm: Double, dpi: Double): Double {
        require(dpi > 0.0) { "DPI must be positive" }
        return mm / MM_PER_INCH * dpi
    }

    fun pxToMm(px: Double, dpi: Double): Double {
        require(dpi > 0.0) { "DPI must be positive" }
        return px / dpi * MM_PER_INCH
    }

    fun mmToInch(mm: Double): Double = mm / MM_PER_INCH
    fun inchToMm(inch: Double): Double = inch * MM_PER_INCH

    fun ptToMm(pt: Double): Double = pt * MM_PER_POINT
    fun mmToPt(mm: Double): Double = mm / MM_PER_POINT

    fun ptToPx(pt: Double, dpi: Double): Double = mmToPx(ptToMm(pt), dpi)
}
