package com.docstudio.core.model

import kotlin.math.abs
import kotlin.math.min

/**
 * A placeholder frame defined by a template guide layer. Photo layers can be
 * fitted into the frame without touching the original asset bytes.
 */
data class PageSlot(
    val layerId: String,
    val label: String,
    val transform: LayerTransform,
) {
    val widthMm: Double get() = transform.widthMm
    val heightMm: Double get() = transform.heightMm
    val aspectRatio: Double get() = transform.widthMm / transform.heightMm
}

/** All template frames on the page, in layer order. */
fun Page.templateSlots(): List<PageSlot> = layers.mapNotNull { layer ->
    if (layer is ShapeLayer && layer.slotLabel != null) {
        PageSlot(layerId = layer.id, label = layer.slotLabel, transform = layer.transform)
    } else {
        null
    }
}

private const val MIN_CROP_DIMENSION = 0.001f

/**
 * Center-crops this rectangle so that the visible content matches [targetAspect]
 * (width / height), where [contentAspect] is the aspect of the content inside
 * the whole rectangle before cropping. The result is always contained in this
 * rectangle, so crop operations never grow the visible area.
 */
fun CropRect.centerCropToAspect(contentAspect: Double, targetAspect: Double): CropRect {
    if (!contentAspect.isFinite() || contentAspect <= 0.0) return this
    if (!targetAspect.isFinite() || targetAspect <= 0.0) return this
    if (abs(contentAspect - targetAspect) / targetAspect < 0.005) return this
    return if (contentAspect > targetAspect) {
        val newWidth = (width * (targetAspect / contentAspect)).toFloat().coerceIn(MIN_CROP_DIMENSION, width)
        val center = left + width / 2f
        var newLeft = center - newWidth / 2f
        var newRight = newLeft + newWidth
        if (newLeft < 0f) {
            newRight -= newLeft
            newLeft = 0f
        }
        if (newRight > 1f) {
            newLeft -= newRight - 1f
            newRight = 1f
        }
        CropRect(
            left = newLeft.coerceAtLeast(0f),
            top = top,
            right = newRight.coerceAtMost(1f),
            bottom = bottom,
        )
    } else {
        val newHeight = (height * (contentAspect / targetAspect)).toFloat().coerceIn(MIN_CROP_DIMENSION, height)
        val center = top + height / 2f
        var newTop = center - newHeight / 2f
        var newBottom = newTop + newHeight
        if (newTop < 0f) {
            newBottom -= newTop
            newTop = 0f
        }
        if (newBottom > 1f) {
            newTop -= newBottom - 1f
            newBottom = 1f
        }
        CropRect(
            left = left,
            top = newTop.coerceAtLeast(0f),
            right = right,
            bottom = newBottom.coerceAtMost(1f),
        )
    }
}

/**
 * Largest transform with the same aspect as this one that fits inside [box],
 * centered on the box and unrotated.
 */
fun LayerTransform.containWithin(box: LayerTransform): LayerTransform {
    val scale = min(box.widthMm / widthMm, box.heightMm / heightMm)
    val fittedWidth = widthMm * scale
    val fittedHeight = heightMm * scale
    return LayerTransform(
        xMm = box.xMm + (box.widthMm - fittedWidth) / 2.0,
        yMm = box.yMm + (box.heightMm - fittedHeight) / 2.0,
        widthMm = fittedWidth,
        heightMm = fittedHeight,
        rotationDeg = 0.0,
    )
}
