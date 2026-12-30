package com.docstudio.core.templates

import com.docstudio.core.model.Layer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.Page
import com.docstudio.core.model.Project
import kotlin.math.floor

/**
 * Computes the grid of photo frames for [standard] on [paper], filling column
 * by column so each column can be cut as a strip. The optional [maxCopies]
 * limits how many frames are produced.
 */
fun passportSheetSlots(
    standard: PhotoStandard,
    paper: SheetPaper,
    maxCopies: Int? = null,
): List<LayerTransform> = passportSheetSlots(standard, paper.toSheetSize(), maxCopies)

/** Same layout as [passportSheetSlots] for an arbitrary / custom [SheetSize]. */
fun passportSheetSlots(
    standard: PhotoStandard,
    sheet: SheetSize,
    maxCopies: Int? = null,
): List<LayerTransform> = photoGridSlots(
    photoWidthMm = standard.widthMm,
    photoHeightMm = standard.heightMm,
    sheet = sheet,
    maxCopies = maxCopies,
)

/** Computes the photo grid for a catalog [PassportStandard] on any [SheetSize]. */
fun passportSheetSlots(
    standard: PassportStandard,
    sheet: SheetSize,
    maxCopies: Int? = null,
): List<LayerTransform> = photoGridSlots(
    photoWidthMm = standard.widthMm,
    photoHeightMm = standard.heightMm,
    sheet = sheet,
    maxCopies = maxCopies,
)

/** Convenience overload for the legacy paper presets. */
fun passportSheetSlots(
    standard: PassportStandard,
    paper: SheetPaper,
    maxCopies: Int? = null,
): List<LayerTransform> = passportSheetSlots(standard, paper.toSheetSize(), maxCopies)

private fun photoGridSlots(
    photoWidthMm: Double,
    photoHeightMm: Double,
    sheet: SheetSize,
    maxCopies: Int?,
): List<LayerTransform> {
    val page = sheet.pageSize
    val areaWidth = page.widthMm - 2.0 * sheet.marginMm
    val areaHeight = page.heightMm - sheet.topReserveMm - sheet.marginMm
    if (areaWidth < photoWidthMm || areaHeight < photoHeightMm) return emptyList()
    val columns = floor((areaWidth + sheet.gapMm) / (photoWidthMm + sheet.gapMm)).toInt().coerceAtLeast(1)
    val rows = floor((areaHeight + sheet.gapMm) / (photoHeightMm + sheet.gapMm)).toInt().coerceAtLeast(1)
    val capacity = columns * rows
    val count = (maxCopies ?: capacity).coerceIn(0, capacity)
    if (count == 0) return emptyList()
    val gridWidth = columns * photoWidthMm + (columns - 1) * sheet.gapMm
    val gridHeight = rows * photoHeightMm + (rows - 1) * sheet.gapMm
    val (originX, originY) = gridOrigin(
        pageWidthMm = page.widthMm,
        pageHeightMm = page.heightMm,
        marginMm = sheet.marginMm,
        topReserveMm = sheet.topReserveMm,
        gridWidthMm = gridWidth,
        gridHeightMm = gridHeight,
    )
    val slots = ArrayList<LayerTransform>(count)
    for (column in 0 until columns) {
        for (row in 0 until rows) {
            if (slots.size >= count) return slots
            slots += LayerTransform(
                xMm = originX + column * (photoWidthMm + sheet.gapMm),
                yMm = originY + row * (photoHeightMm + sheet.gapMm),
                widthMm = photoWidthMm,
                heightMm = photoHeightMm,
            )
        }
    }
    return slots
}

/** Maximum number of photos of [standard] that fit on [paper]. */
fun passportSheetCapacity(standard: PhotoStandard, paper: SheetPaper): Int =
    passportSheetSlots(standard, paper).size

/** Maximum number of photos that fit on a custom / arbitrary [sheet]. */
fun passportSheetCapacity(standard: PhotoStandard, sheet: SheetSize): Int =
    passportSheetSlots(standard, sheet).size

fun passportSheetCapacity(standard: PassportStandard, paper: SheetPaper): Int =
    passportSheetSlots(standard, paper).size

fun passportSheetCapacity(standard: PassportStandard, sheet: SheetSize): Int =
    passportSheetSlots(standard, sheet).size

/**
 * Builds a single-page project with labeled photo frames. The returned project
 * has fresh ids and is ready to be saved; fill the frames from the editor with
 * "Fill all frames".
 */
fun buildPassportSheetProject(
    standard: PhotoStandard,
    paper: SheetPaper = SheetPaper.A4,
    maxCopies: Int? = null,
): Project = buildLegacySheetProject(standard = standard, sheet = paper.toSheetSize(), maxCopies = maxCopies)

/** Builds a legacy-enum sheet using an arbitrary / custom [SheetSize]. */
fun buildPassportSheetProject(
    standard: PhotoStandard,
    sheet: SheetSize,
    maxCopies: Int? = null,
): Project = buildLegacySheetProject(standard = standard, sheet = sheet, maxCopies = maxCopies)

/** Builds a catalog sheet (all countries) on one of the paper presets. */
fun buildPassportSheetProject(
    standard: PassportStandard,
    paper: SheetPaper = SheetPaper.A4,
    maxCopies: Int? = null,
): Project = buildPassportSheetProject(standard, paper.toSheetSize(), maxCopies)

/** Builds a catalog sheet (all countries) on any custom [SheetSize]. */
fun buildPassportSheetProject(
    standard: PassportStandard,
    sheet: SheetSize,
    maxCopies: Int? = null,
): Project {
    val pageSize = sheet.pageSize
    val slots = passportSheetSlots(standard, sheet, maxCopies)
    val layers = sheetHeaderLayers(
        pageSize = pageSize,
        sheet = sheet,
        title = "${standard.countryName} ${standard.documentLabel.lowercase()} photos · " +
            "${formatMm(standard.widthMm)} × ${formatMm(standard.heightMm)} mm",
        hint = standard.sheetHint,
    ).toMutableList<Layer>()
    slots.forEachIndexed { index, transform ->
        layers += guideSlot("Photo ${index + 1}", transform)
    }
    if (slots.isEmpty()) {
        layers += emptySheetGuide(pageSize, sheet, standard.widthMm, standard.heightMm)
    }
    return Project(
        name = "${standard.countryName} ${standard.documentLabel.lowercase()} photos (" +
            "${formatMm(standard.widthMm)} × ${formatMm(standard.heightMm)} mm)",
        pages = listOf(Page(size = pageSize, layers = layers)),
    )
}

private fun buildLegacySheetProject(
    standard: PhotoStandard,
    sheet: SheetSize,
    maxCopies: Int?,
): Project {
    val pageSize = sheet.pageSize
    val slots = passportSheetSlots(standard, sheet, maxCopies)
    val layers = sheetHeaderLayers(
        pageSize = pageSize,
        sheet = sheet,
        title = "${standard.shortName} passport photos · " +
            "${formatMm(standard.widthMm)} × ${formatMm(standard.heightMm)} mm",
        hint = "${standard.headNote} · ${standard.backgroundNote} · Print at 100%, cut on the frames",
    ).toMutableList<Layer>()
    slots.forEachIndexed { index, transform ->
        layers += guideSlot("Photo ${index + 1}", transform)
    }
    if (slots.isEmpty()) {
        layers += emptySheetGuide(pageSize, sheet, standard.widthMm, standard.heightMm)
    }
    val page = Page(size = pageSize, layers = layers)
    return Project(
        name = "${standard.shortName} passport photos (" +
            "${formatMm(standard.widthMm)} × ${formatMm(standard.heightMm)} mm)",
        pages = listOf(page),
    )
}

private fun sheetHeaderLayers(
    pageSize: com.docstudio.core.model.PageSize,
    sheet: SheetSize,
    title: String,
    hint: String,
): List<Layer> {
    val compact = pageSize.heightMm < 180.0
    val padding = 4.0
    val titleSize = if (compact) 6.5f else 9.5f
    val hintSize = if (compact) 5.0f else 6.5f
    val titleY = if (compact) 1.2 else 2.2
    val titleHeight = if (compact) 3.8 else 5.0
    val hintY = titleY + titleHeight - (if (compact) 0.4 else 0.6)
    val hintHeight = if (compact) 3.2 else 4.2
    val textWidth = pageSize.widthMm - 2.0 * padding
    return listOf(
        guideText(
            text = title,
            xMm = padding,
            yMm = titleY,
            widthMm = textWidth,
            heightMm = titleHeight,
            fontSizePt = titleSize,
            bold = true,
        ),
        guideText(
            text = hint,
            xMm = padding,
            yMm = hintY,
            widthMm = textWidth,
            heightMm = hintHeight,
            fontSizePt = hintSize,
        ),
    )
}

private fun emptySheetGuide(
    pageSize: com.docstudio.core.model.PageSize,
    sheet: SheetSize,
    photoWidthMm: Double,
    photoHeightMm: Double,
): Layer {
    val textWidth = pageSize.widthMm - 8.0
    return guideText(
        text = "${formatMm(photoWidthMm)} × ${formatMm(photoHeightMm)} mm photo does not fit on ${sheet.displayName}.",
        xMm = 4.0,
        yMm = pageSize.heightMm / 2.0,
        widthMm = textWidth,
        heightMm = 10.0,
        fontSizePt = 10f,
        bold = true,
    )
}
