package com.docstudio.core.templates

/**
 * Common passport / visa photo standards used to generate print sheets.
 * All measurements are millimetres. Rules change from time to time, so the UI
 * asks operators to confirm the current requirement with the concerned
 * authority before printing.
 */
enum class PhotoStandard(
    val displayName: String,
    val shortName: String,
    val widthMm: Double,
    val heightMm: Double,
    val headNote: String,
    val backgroundNote: String,
) {
    INDIA_PASSPORT(
        displayName = "India Passport (35 × 45 mm)",
        shortName = "India Passport",
        widthMm = 35.0,
        heightMm = 45.0,
        headNote = "Head 32–36 mm",
        backgroundNote = "plain white background",
    ),
    US(
        displayName = "United States (2 × 2 in)",
        shortName = "USA",
        widthMm = 51.0,
        heightMm = 51.0,
        headNote = "Head 25–35 mm",
        backgroundNote = "white background",
    ),
    UK(
        displayName = "United Kingdom (35 × 45 mm)",
        shortName = "UK",
        widthMm = 35.0,
        heightMm = 45.0,
        headNote = "Head 29–34 mm",
        backgroundNote = "plain light background",
    ),
    SCHENGEN(
        displayName = "Schengen / EU (35 × 45 mm)",
        shortName = "Schengen",
        widthMm = 35.0,
        heightMm = 45.0,
        headNote = "Head 32–36 mm",
        backgroundNote = "light plain background",
    ),
    CANADA(
        displayName = "Canada (50 × 70 mm)",
        shortName = "Canada",
        widthMm = 50.0,
        heightMm = 70.0,
        headNote = "Face 31–36 mm",
        backgroundNote = "white background",
    ),
    AUSTRALIA(
        displayName = "Australia (35 × 45 mm)",
        shortName = "Australia",
        widthMm = 35.0,
        heightMm = 45.0,
        headNote = "Head 32–36 mm",
        backgroundNote = "white or light grey background",
    ),
    CHINA(
        displayName = "China (33 × 48 mm)",
        shortName = "China",
        widthMm = 33.0,
        heightMm = 48.0,
        headNote = "Head 28–33 mm",
        backgroundNote = "white background",
    ),
    JAPAN(
        displayName = "Japan (35 × 45 mm)",
        shortName = "Japan",
        widthMm = 35.0,
        heightMm = 45.0,
        headNote = "Head about 34 mm",
        backgroundNote = "white background",
    ),
    UAE(
        displayName = "UAE (43 × 55 mm)",
        shortName = "UAE",
        widthMm = 43.0,
        heightMm = 55.0,
        headNote = "Face centred, 70–80% of height",
        backgroundNote = "white background",
    ),
}

/** Sheet papers offered for photo sheets, with their layout margins. */
enum class SheetPaper(
    val displayName: String,
    val pageSize: com.docstudio.core.model.PageSize,
    val marginMm: Double,
    val topReserveMm: Double,
    val gapMm: Double,
) {
    A4(
        displayName = "A4",
        pageSize = com.docstudio.core.model.PageSize.A4,
        marginMm = 5.0,
        topReserveMm = 12.0,
        gapMm = 2.0,
    ),
    A5(
        displayName = "A5",
        pageSize = com.docstudio.core.model.PageSize.A5,
        marginMm = 5.0,
        topReserveMm = 11.0,
        gapMm = 2.0,
    ),
    FOUR_BY_SIX(
        displayName = "4 × 6 in",
        pageSize = com.docstudio.core.model.PageSize(102.0, 152.0),
        marginMm = 3.0,
        topReserveMm = 8.0,
        gapMm = 2.0,
    ),
}

/**
 * Sheet layout for passport photo printing. Unlike [SheetPaper], this accepts
 * any width × height in millimetres so a shop can use photo paper, roll paper
 * or a custom sheet size. [pageSize] is written into the project document, so
 * export, share and print all use the same custom dimensions.
 */
data class SheetSize(
    val displayName: String,
    val widthMm: Double,
    val heightMm: Double,
    val marginMm: Double,
    val topReserveMm: Double,
    val gapMm: Double = 2.0,
) {
    init {
        require(widthMm in MIN_SIDE_MM..MAX_SIDE_MM) { "Sheet width must be between $MIN_SIDE_MM and $MAX_SIDE_MM mm" }
        require(heightMm in MIN_SIDE_MM..MAX_SIDE_MM) { "Sheet height must be between $MIN_SIDE_MM and $MAX_SIDE_MM mm" }
        require(marginMm >= 0.0 && topReserveMm >= 0.0 && gapMm >= 0.0) { "Sheet spacing must not be negative" }
    }

    val pageSize: com.docstudio.core.model.PageSize
        get() = com.docstudio.core.model.PageSize(widthMm, heightMm)

    val isCustom: Boolean get() = SheetPaper.entries.none { it.toSheetSize() == this }

    companion object {
        const val MIN_SIDE_MM = 40.0
        const val MAX_SIDE_MM = 1200.0

        fun from(paper: SheetPaper): SheetSize = SheetSize(
            displayName = paper.displayName,
            widthMm = paper.pageSize.widthMm,
            heightMm = paper.pageSize.heightMm,
            marginMm = paper.marginMm,
            topReserveMm = paper.topReserveMm,
            gapMm = paper.gapMm,
        )

        /** Custom sheet with margins scaled safely for small or large paper. */
        fun custom(widthMm: Double, heightMm: Double, gapMm: Double = 2.0): SheetSize {
            val shortSide = minOf(widthMm, heightMm)
            val margin = (shortSide * 0.035).coerceIn(2.0, 8.0)
            val header = (shortSide * 0.085).coerceIn(7.0, 14.0)
            return SheetSize(
                displayName = "Custom ${formatSheetMm(widthMm)} × ${formatSheetMm(heightMm)} mm",
                widthMm = widthMm,
                heightMm = heightMm,
                marginMm = margin,
                topReserveMm = header,
                gapMm = gapMm.coerceIn(0.5, 8.0),
            )
        }

        fun formatSheetMm(value: Double): String {
            val rounded = kotlin.math.round(value * 10.0) / 10.0
            return if (rounded % 1.0 == 0.0) rounded.toInt().toString()
            else String.format(java.util.Locale.US, "%.1f", rounded)
        }
    }
}

fun SheetPaper.toSheetSize(): SheetSize = SheetSize.from(this)
