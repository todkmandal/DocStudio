package com.docstudio.core.geometry

/** A point in a two-dimensional coordinate system (millimetres for pages). */
data class Point(val x: Double, val y: Double)

/** Width/height pair in the same unit as the surrounding calculation. */
data class Size(val width: Double, val height: Double) {
    init {
        require(width >= 0.0 && height >= 0.0) { "Size must not be negative" }
    }

    val aspectRatio: Double get() = if (height == 0.0) 0.0 else width / height
}

/** Axis-aligned rectangle described by its top-left corner and size. */
data class Rect(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    init {
        require(width >= 0.0 && height >= 0.0) { "Rect size must not be negative" }
    }

    val right: Double get() = left + width
    val bottom: Double get() = top + height
    val centerX: Double get() = left + width / 2.0
    val centerY: Double get() = top + height / 2.0
    val center: Point get() = Point(centerX, centerY)
    val area: Double get() = width * height

    fun contains(point: Point): Boolean =
        point.x >= left && point.x <= right && point.y >= top && point.y <= bottom

    /** Returns the overlapping region, or `null` when the rectangles are disjoint. */
    fun intersect(other: Rect): Rect? {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        return if (r <= l || b <= t) null else Rect(l, t, r - l, b - t)
    }

    fun translate(dx: Double, dy: Double): Rect = Rect(left + dx, top + dy, width, height)

    fun scale(factor: Double): Rect {
        require(factor >= 0.0) { "Scale factor must not be negative" }
        return Rect(left * factor, top * factor, width * factor, height * factor)
    }

    companion object {
        fun fromLTRB(left: Double, top: Double, right: Double, bottom: Double): Rect {
            require(right >= left && bottom >= top) { "Right/bottom must not precede left/top" }
            return Rect(left, top, right - left, bottom - top)
        }

        fun centered(size: Size, within: Rect): Rect = Rect(
            left = within.centerX - size.width / 2.0,
            top = within.centerY - size.height / 2.0,
            width = size.width,
            height = size.height,
        )
    }
}

/** Scaling modes used when fitting content into a target box. */
enum class FitMode {
    /** Entire content is visible inside the bounds. */
    CONTAIN,

    /** Bounds are fully covered; content may be cropped. */
    COVER,
}

/**
 * Scales [content] into [bounds] using [mode], preserving aspect ratio.
 */
fun fitSize(content: Size, bounds: Size, mode: FitMode = FitMode.CONTAIN): Size {
    require(content.width > 0.0 && content.height > 0.0) { "Content size must be positive" }
    require(bounds.width > 0.0 && bounds.height > 0.0) { "Bounds must be positive" }
    val scale = when (mode) {
        FitMode.CONTAIN -> minOf(bounds.width / content.width, bounds.height / content.height)
        FitMode.COVER -> maxOf(bounds.width / content.width, bounds.height / content.height)
    }
    return Size(content.width * scale, content.height * scale)
}
