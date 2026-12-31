package com.docstudio.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Placement of a layer on its page. All values are millimetres / degrees.
 * [rotationDeg] is clockwise around the layer's centre.
 */
@Serializable
data class LayerTransform(
    val xMm: Double = 0.0,
    val yMm: Double = 0.0,
    val widthMm: Double,
    val heightMm: Double,
    val rotationDeg: Double = 0.0,
) {
    init {
        require(widthMm > 0.0 && heightMm > 0.0) { "Layer size must be positive" }
    }

    val centerXmm: Double get() = xMm + widthMm / 2.0
    val centerYmm: Double get() = yMm + heightMm / 2.0
}

/**
 * A point normalised to 0..1 inside a rectangle (source image, page or layer
 * bounds depending on context).
 */
@Serializable
data class NormalizedPoint(
    val x: Float,
    val y: Float,
) {
    init {
        require(x in 0f..1f && y in 0f..1f) { "Normalised point out of range: ($x, $y)" }
    }
}

/**
 * Four corners of a quadrilateral in normalised source coordinates, ordered
 * clockwise from the top-left. Used for non-destructive perspective correction.
 */
@Serializable
data class PerspectiveQuad(
    val topLeft: NormalizedPoint = NormalizedPoint(0f, 0f),
    val topRight: NormalizedPoint = NormalizedPoint(1f, 0f),
    val bottomRight: NormalizedPoint = NormalizedPoint(1f, 1f),
    val bottomLeft: NormalizedPoint = NormalizedPoint(0f, 1f),
) {
    val isIdentity: Boolean
        get() = topLeft == NormalizedPoint(0f, 0f) &&
            topRight == NormalizedPoint(1f, 0f) &&
            bottomRight == NormalizedPoint(1f, 1f) &&
            bottomLeft == NormalizedPoint(0f, 1f)

    /** Returns the quad with corner [index] (0=TL, 1=TR, 2=BR, 3=BL) moved to [point]. */
    fun withCorner(index: Int, point: NormalizedPoint): PerspectiveQuad = when (index) {
        0 -> copy(topLeft = point)
        1 -> copy(topRight = point)
        2 -> copy(bottomRight = point)
        3 -> copy(bottomLeft = point)
        else -> throw IllegalArgumentException("Corner index must be 0..3, was $index")
    }

    fun corner(index: Int): NormalizedPoint = when (index) {
        0 -> topLeft
        1 -> topRight
        2 -> bottomRight
        3 -> bottomLeft
        else -> throw IllegalArgumentException("Corner index must be 0..3, was $index")
    }
}

/** Non-destructive image adjustments. Values are normalised to -1f..1f unless noted. */
@Serializable
data class ImageAdjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val exposure: Float = 0f,
    val warmth: Float = 0f,
    val sharpness: Float = 0f,
    val grayscale: Boolean = false,
    /** Green (+1) to magenta (-1) colour cast shift. */
    val tint: Float = 0f,
    /** Lifts blacks and softens contrast like faded film when positive. */
    val fade: Float = 0f,
    /** Boosts muted colours more than already-saturated ones. */
    val vibrance: Float = 0f,
) {
    val isDefault: Boolean
        get() = brightness == 0f && contrast == 0f && saturation == 0f && exposure == 0f &&
            warmth == 0f && sharpness == 0f && !grayscale &&
            tint == 0f && fade == 0f && vibrance == 0f
}

/** Normalised crop rectangle (0..1) within the (oriented) source image. */
@Serializable
data class CropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    init {
        require(left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f) {
            "Crop values must be normalised to 0..1"
        }
        require(right > left && bottom > top) { "Crop rectangle must be non-empty" }
    }

    val isFull: Boolean get() = left == 0f && top == 0f && right == 1f && bottom == 1f
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    companion object {
        val FULL = CropRect()
    }
}

@Serializable
enum class TextAlignment { START, CENTER, END }

@Serializable
enum class FontFamily(val label: String) {
    SANS("Sans"),
    SERIF("Serif"),
    MONO("Mono"),
    CURSIVE("Cursive"),
    CONDENSED("Condensed"),
}

@Serializable
enum class ShapeKind { RECTANGLE, ELLIPSE, LINE, TRIANGLE, STAR, ROUNDED_RECTANGLE }

/**
 * A single non-destructive layer on a page. Layers are stored bottom-to-top
 * inside [Page.layers]; the renderer draws them in order.
 */
@Serializable
sealed interface Layer {
    val id: String
    val name: String
    val visible: Boolean
    val locked: Boolean
    val opacity: Float
    val transform: LayerTransform
}

/**
 * Raster/vector image placed on the page. [assetPath] is relative to the
 * project directory and always points at the untouched original bytes.
 *
 * Processing order is non-destructive and fixed:
 * 1. rotate source by [sourceRotationDeg] (clockwise multiples of 90),
 * 2. optional perspective warp ([perspective]) and plain background removal,
 * 3. crop with [crop],
 * 4. apply [adjustments].
 */
@Serializable
@SerialName("image")
data class ImageLayer(
    override val id: String = newDocumentId(),
    override val name: String = "Image",
    override val visible: Boolean = true,
    override val locked: Boolean = false,
    override val opacity: Float = 1f,
    override val transform: LayerTransform,
    val assetPath: String,
    val sourceRotationDeg: Int = 0,
    val perspective: PerspectiveQuad? = null,
    val crop: CropRect = CropRect.FULL,
    val removeBackground: Boolean = false,
    val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    val backgroundTolerance: Float = 0.10f,
    val adjustments: ImageAdjustments = ImageAdjustments(),
) : Layer {
    init {
        require(opacity in 0f..1f) { "Opacity must be in 0..1" }
        require(assetPath.isNotBlank()) { "assetPath must not be blank" }
        require(sourceRotationDeg % 90 == 0) { "Source rotation must be a multiple of 90" }
        require(backgroundTolerance in 0.01f..0.45f) { "Background tolerance must be in 0.01..0.45" }
    }
}

/** Editable text layer. [fontSizePt] is stored in PostScript points (1/72 inch). */
@Serializable
@SerialName("text")
data class TextLayer(
    override val id: String = newDocumentId(),
    override val name: String = "Text",
    override val visible: Boolean = true,
    override val locked: Boolean = false,
    override val opacity: Float = 1f,
    override val transform: LayerTransform,
    val text: String,
    val fontSizePt: Float = 12f,
    val colorArgb: Int = 0xFF111111.toInt(),
    val bold: Boolean = false,
    val italic: Boolean = false,
    val alignment: TextAlignment = TextAlignment.START,
    val fontFamily: FontFamily = FontFamily.SANS,
    val underline: Boolean = false,
    val strikeThrough: Boolean = false,
    /** Extra spacing between letters, in ems (0 = normal). */
    val letterSpacing: Float = 0f,
    /** Line height multiplier for multi-line text. */
    val lineSpacing: Float = 1.15f,
    /** Hollow outline drawn behind the filled glyphs when > 0. */
    val outlineWidthMm: Double = 0.0,
    val outlineColorArgb: Int = 0xFF000000.toInt(),
    val shadowEnabled: Boolean = false,
    val shadowColorArgb: Int = 0x66000000,
    val shadowBlurMm: Double = 0.6,
    val shadowOffsetMm: Double = 0.4,
    /** Highlight/background box colour, or null for none. */
    val backgroundColorArgb: Int? = null,
    val backgroundPaddingMm: Double = 0.0,
) : Layer {
    init {
        require(opacity in 0f..1f) { "Opacity must be in 0..1" }
        require(fontSizePt > 0f) { "Font size must be positive" }
        require(letterSpacing in -0.1f..1f) { "Letter spacing must be between -0.1 and 1 em" }
        require(lineSpacing in 0.5f..3f) { "Line spacing must be between 0.5 and 3" }
        require(outlineWidthMm >= 0.0) { "Outline width must not be negative" }
        require(shadowBlurMm >= 0.0 && shadowOffsetMm >= 0.0) { "Shadow size must not be negative" }
        require(backgroundPaddingMm >= 0.0) { "Background padding must not be negative" }
    }
}

/** Simple vector shapes: rectangles, ellipses and straight lines. */
@Serializable
@SerialName("shape")
data class ShapeLayer(
    override val id: String = newDocumentId(),
    override val name: String = "Shape",
    override val visible: Boolean = true,
    override val locked: Boolean = false,
    override val opacity: Float = 1f,
    override val transform: LayerTransform,
    val shape: ShapeKind = ShapeKind.RECTANGLE,
    val fillColorArgb: Int? = 0xFFE5E7EB.toInt(),
    val strokeColorArgb: Int? = null,
    val strokeWidthMm: Double = 0.0,
    /**
     * Non-null on guide rectangles that mark a photo/QR placeholder frame in a
     * template (passport sheet, ID card sheet). The value is the frame label
     * shown to the user, e.g. "Front" or "Photo 1".
     */
    val slotLabel: String? = null,
    /** Corner radius for RECTANGLE / ROUNDED_RECTANGLE shapes. */
    val cornerRadiusMm: Double = 0.0,
) : Layer {
    init {
        require(opacity in 0f..1f) { "Opacity must be in 0..1" }
        require(strokeWidthMm >= 0.0) { "Stroke width must not be negative" }
        require(cornerRadiusMm >= 0.0) { "Corner radius must not be negative" }
    }
}

/**
 * Freehand stroke (pen drawing or signature). [points] are normalised to the
 * layer's [transform] box and drawn as one smooth polyline.
 */
@Serializable
@SerialName("ink")
data class InkLayer(
    override val id: String = newDocumentId(),
    override val name: String = "Signature",
    override val visible: Boolean = true,
    override val locked: Boolean = false,
    override val opacity: Float = 1f,
    override val transform: LayerTransform,
    val points: List<NormalizedPoint>,
    val colorArgb: Int = 0xFF111111.toInt(),
    val strokeWidthMm: Double = 0.8,
) : Layer {
    init {
        require(opacity in 0f..1f) { "Opacity must be in 0..1" }
        require(points.isNotEmpty()) { "Ink stroke must have at least one point" }
        require(strokeWidthMm > 0.0) { "Ink stroke width must be positive" }
    }
}
