package com.docstudio.core.templates

import com.docstudio.core.model.Layer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.Page
import com.docstudio.core.model.ShapeKind
import com.docstudio.core.model.ShapeLayer
import com.docstudio.core.model.TextAlignment
import com.docstudio.core.model.TextLayer
import kotlin.math.round

/** Layer-name prefix that marks every template helper layer (frames, labels). */
const val GUIDE_NAME_PREFIX: String = "Guide · "

internal const val GUIDE_STROKE_ARGB: Int = 0xFF94A3B8.toInt()
internal const val GUIDE_TEXT_ARGB: Int = 0xFF475569.toInt()
internal const val GUIDE_STROKE_WIDTH_MM: Double = 0.25

/** True for helper layers created by a template (slot frames, labels, hints). */
fun Layer.isTemplateGuide(): Boolean = name.startsWith(GUIDE_NAME_PREFIX)

/** Returns a copy of the page without any template guide layers. */
fun Page.withoutTemplateGuides(): Page = copy(layers = layers.filterNot { it.isTemplateGuide() })

internal fun guideSlot(label: String, transform: LayerTransform): ShapeLayer = ShapeLayer(
    name = "$GUIDE_NAME_PREFIX" + "Slot · $label",
    locked = true,
    guide = true,
    transform = transform,
    shape = ShapeKind.RECTANGLE,
    fillColorArgb = null,
    strokeColorArgb = GUIDE_STROKE_ARGB,
    strokeWidthMm = GUIDE_STROKE_WIDTH_MM,
    slotLabel = label,
)

internal fun guideText(
    text: String,
    xMm: Double,
    yMm: Double,
    widthMm: Double,
    heightMm: Double,
    fontSizePt: Float,
    colorArgb: Int = GUIDE_TEXT_ARGB,
    bold: Boolean = false,
    alignment: TextAlignment = TextAlignment.START,
): TextLayer = TextLayer(
    name = "$GUIDE_NAME_PREFIX" + "Label · " + text.lineSequence().first().take(28),
    locked = true,
    guide = true,
    transform = LayerTransform(xMm = xMm, yMm = yMm, widthMm = widthMm, heightMm = heightMm),
    text = text,
    fontSizePt = fontSizePt,
    colorArgb = colorArgb,
    bold = bold,
    alignment = alignment,
)

/** Top-left corner of a grid centered in the printable area below the header. */
internal fun gridOrigin(
    pageWidthMm: Double,
    pageHeightMm: Double,
    marginMm: Double,
    topReserveMm: Double,
    gridWidthMm: Double,
    gridHeightMm: Double,
): Pair<Double, Double> {
    val areaWidth = pageWidthMm - 2.0 * marginMm
    val areaHeight = pageHeightMm - topReserveMm - marginMm
    val x = marginMm + (areaWidth - gridWidthMm).coerceAtLeast(0.0) / 2.0
    val y = topReserveMm + (areaHeight - gridHeightMm).coerceAtLeast(0.0) / 2.0
    return x to y
}

/** Formats millimetres without a trailing ".0" (e.g. 35.0 -> "35", 53.98 -> "53.98"). */
internal fun formatMm(valueMm: Double): String {
    val rounded = round(valueMm * 100.0) / 100.0
    return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
}
