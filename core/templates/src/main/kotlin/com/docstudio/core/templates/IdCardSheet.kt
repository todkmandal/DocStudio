package com.docstudio.core.templates

import com.docstudio.core.model.Layer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.Page
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.Project
import com.docstudio.core.model.TextAlignment

/** ISO/IEC 7810 ID-1 card width in millimetres (Aadhaar, PAN, credit cards). */
const val ID_CARD_WIDTH_MM: Double = 85.6

/** ISO/IEC 7810 ID-1 card height in millimetres. */
const val ID_CARD_HEIGHT_MM: Double = 53.98

/** Front + back ID card sheets offered on the Home screen. */
enum class IdCardTemplate(
    val displayName: String,
    val projectName: String,
    val footerHint: String,
) {
    AADHAAR(
        displayName = "Aadhaar card",
        projectName = "Aadhaar card — front & back",
        footerHint = "Place the Aadhaar front scan in the FRONT frame and the back scan in the BACK frame.",
    ),
    PAN(
        displayName = "PAN card",
        projectName = "PAN card — front & back",
        footerHint = "Place the PAN front scan in the FRONT frame and the back scan in the BACK frame.",
    ),
}

/** The two card frames (front, back) on a sheet of [paper]. */
fun idCardSheetSlots(paper: PageSize = PageSize.A4): List<LayerTransform> {
    val small = paper.heightMm < 240.0
    val cardWidth = ID_CARD_WIDTH_MM
    val cardHeight = ID_CARD_HEIGHT_MM
    val labelHeight = if (small) 4.0 else 5.0
    val gap = if (small) 8.0 else 14.0
    val firstLabelY = if (small) 24.0 else 44.0
    val frontY = firstLabelY + labelHeight
    val backY = frontY + cardHeight + gap + labelHeight
    val x = (paper.widthMm - cardWidth) / 2.0
    return listOf(
        LayerTransform(xMm = x, yMm = frontY, widthMm = cardWidth, heightMm = cardHeight),
        LayerTransform(xMm = x, yMm = backY, widthMm = cardWidth, heightMm = cardHeight),
    )
}

/**
 * Builds a one-page sheet with FRONT and BACK frames at the exact physical card
 * size (85.6 × 54 mm), a print-at-100% reminder and cut-ready frame outlines.
 */
fun buildIdCardSheetProject(
    template: IdCardTemplate,
    paper: PageSize = PageSize.A4,
): Project {
    val small = paper.heightMm < 240.0
    val pageWidth = paper.widthMm
    val padding = if (small) 6.0 else 8.0
    val textWidth = pageWidth - 2.0 * padding
    val slots = idCardSheetSlots(paper)
    val layers = ArrayList<Layer>()

    layers += guideText(
        text = template.projectName,
        xMm = padding,
        yMm = if (small) 7.0 else 13.0,
        widthMm = textWidth,
        heightMm = if (small) 6.0 else 9.0,
        fontSizePt = if (small) 10f else 13f,
        bold = true,
        alignment = TextAlignment.CENTER,
    )
    layers += guideText(
        text = "Actual size ${formatMm(ID_CARD_WIDTH_MM)} × 54 mm · Print at 100% (scaling off)",
        xMm = padding,
        yMm = if (small) 13.5 else 22.0,
        widthMm = textWidth,
        heightMm = if (small) 5.0 else 6.5,
        fontSizePt = if (small) 5.5f else 7.5f,
        alignment = TextAlignment.CENTER,
    )

    val frontLabelY = if (small) 24.0 else 44.0
    val labelHeight = if (small) 4.0 else 5.0
    val frontSlot = slots[0]
    val backSlot = slots[1]
    val gap = if (small) 8.0 else 14.0
    val backLabelY = frontSlot.yMm + frontSlot.heightMm + gap

    val frontLabel = if (small) "FRONT · ${formatMm(ID_CARD_WIDTH_MM)} × 54 mm" else "FRONT — place the front scan below (${formatMm(ID_CARD_WIDTH_MM)} × 54 mm)"
    val backLabel = if (small) "BACK · ${formatMm(ID_CARD_WIDTH_MM)} × 54 mm" else "BACK — place the back scan below (${formatMm(ID_CARD_WIDTH_MM)} × 54 mm)"
    layers += guideText(
        text = frontLabel,
        xMm = frontSlot.xMm,
        yMm = frontLabelY,
        widthMm = textWidth,
        heightMm = labelHeight,
        fontSizePt = if (small) 6.5f else 8f,
        bold = true,
    )
    layers += guideText(
        text = backLabel,
        xMm = backSlot.xMm,
        yMm = backLabelY,
        widthMm = textWidth,
        heightMm = labelHeight,
        fontSizePt = if (small) 6.5f else 8f,
        bold = true,
    )
    layers += guideSlot("Front", frontSlot)
    layers += guideSlot("Back", backSlot)

    val footerY = backSlot.yMm + backSlot.heightMm + (if (small) 7.0 else 10.0)
    layers += guideText(
        text = template.footerHint,
        xMm = padding,
        yMm = footerY,
        widthMm = textWidth,
        heightMm = if (small) 10.0 else 12.0,
        fontSizePt = if (small) 5.5f else 7.5f,
        alignment = TextAlignment.CENTER,
    )
    layers += guideText(
        text = "Photo size and card guides are approximate; verify with the issuing authority.",
        xMm = padding,
        yMm = footerY + (if (small) 11.0 else 14.0),
        widthMm = textWidth,
        heightMm = 8.0,
        fontSizePt = if (small) 5f else 6.5f,
        alignment = TextAlignment.CENTER,
    )

    val page = Page(size = paper, layers = layers)
    return Project(name = template.projectName, pages = listOf(page))
}
