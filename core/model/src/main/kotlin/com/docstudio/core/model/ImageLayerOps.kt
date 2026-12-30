package com.docstudio.core.model

import kotlin.math.cos
import kotlin.math.sin

/** A point on a page in millimetres. */
data class PagePoint(val xMm: Double, val yMm: Double)

/** Maps normalised coordinates inside a layer's box (0..1, 0..1) to page millimetres. */
fun LayerTransform.localToPage(fractionX: Double, fractionY: Double): PagePoint {
    val dx = (fractionX - 0.5) * widthMm
    val dy = (fractionY - 0.5) * heightMm
    val radians = Math.toRadians(rotationDeg)
    val cos = cos(radians)
    val sin = sin(radians)
    return PagePoint(
        xMm = centerXmm + dx * cos - dy * sin,
        yMm = centerYmm + dx * sin + dy * cos,
    )
}

/** Inverse of [localToPage]: page millimetres to normalised coordinates inside the layer box. */
fun LayerTransform.pageToLocal(xMm: Double, yMm: Double): Pair<Double, Double> {
    val dx = xMm - centerXmm
    val dy = yMm - centerYmm
    val radians = Math.toRadians(-rotationDeg)
    val cos = cos(radians)
    val sin = sin(radians)
    val localX = dx * cos - dy * sin
    val localY = dx * sin + dy * cos
    return (localX / widthMm + 0.5) to (localY / heightMm + 0.5)
}

/** True when [xMm]/[yMm] falls inside the (possibly rotated) layer box. */
fun LayerTransform.containsPagePoint(xMm: Double, yMm: Double): Boolean {
    val (fx, fy) = pageToLocal(xMm, yMm)
    return fx in 0.0..1.0 && fy in 0.0..1.0
}

private fun rotateCropClockwise(crop: CropRect): CropRect = CropRect(
    left = (1f - crop.bottom).coerceIn(0f, 1f),
    top = crop.left.coerceIn(0f, 1f),
    right = (1f - crop.top).coerceIn(0f, 1f),
    bottom = crop.right.coerceIn(0f, 1f),
)

/** Rotates a normalised point 90 degrees clockwise: (u, v) -> (1 - v, u). */
private fun rotatePointClockwise(point: NormalizedPoint): NormalizedPoint =
    NormalizedPoint((1f - point.y).coerceIn(0f, 1f), point.x.coerceIn(0f, 1f))

private fun PerspectiveQuad.rotateClockwise(): PerspectiveQuad = PerspectiveQuad(
    topLeft = rotatePointClockwise(bottomLeft),
    topRight = rotatePointClockwise(topLeft),
    bottomRight = rotatePointClockwise(topRight),
    bottomLeft = rotatePointClockwise(bottomRight),
)

/**
 * Rotates the image content clockwise by 90 degrees * [stepsClockwise] while
 * preserving the non-destructive pipeline: the source orientation changes, the
 * crop and perspective quad are mapped into the new orientation, and for odd
 * turns the layer box swaps width/height around the same centre.
 *
 * Negative values rotate counter-clockwise.
 */
fun ImageLayer.rotateSource(stepsClockwise: Int): ImageLayer {
    val steps = ((stepsClockwise % 4) + 4) % 4
    if (steps == 0) return this

    var newCrop = crop
    var newQuad = perspective
    repeat(steps) {
        newCrop = rotateCropClockwise(newCrop)
        newQuad = newQuad?.rotateClockwise()
    }

    val current = transform
    val newTransform = if (steps % 2 == 1) {
        LayerTransform(
            xMm = current.centerXmm - current.heightMm / 2.0,
            yMm = current.centerYmm - current.widthMm / 2.0,
            widthMm = current.heightMm,
            heightMm = current.widthMm,
            rotationDeg = current.rotationDeg,
        )
    } else {
        current
    }

    return copy(
        sourceRotationDeg = (((sourceRotationDeg / 90) + steps) % 4) * 90,
        crop = newCrop,
        perspective = newQuad,
        transform = newTransform,
    )
}

/** Returns a copy of the project with the page at [pageIndex] replaced by [transform]'s result. */
fun Project.updatePage(pageIndex: Int, transform: (Page) -> Page): Project {
    if (pageIndex !in pages.indices) return this
    val updated = pages.toMutableList()
    updated[pageIndex] = transform(updated[pageIndex])
    return copy(pages = updated)
}

/** Replaces the layer with the same id, keeping its stacking order. */
fun Page.updateLayer(layer: Layer): Page {
    if (layers.none { it.id == layer.id }) return this
    return copy(layers = layers.map { if (it.id == layer.id) layer else it })
}
