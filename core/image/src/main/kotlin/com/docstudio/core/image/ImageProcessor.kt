package com.docstudio.core.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.Matrix
import android.graphics.Paint
import com.docstudio.core.model.ImageAdjustments
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.PerspectiveQuad
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Non-destructive pixel pipeline for [ImageLayer]s. The original asset is never
 * modified; every render derives a processed bitmap at the resolution needed
 * for the current preview or export DPI.
 */
object ImageProcessor {

    /** Upper bound for decoded source images (keeps peak memory around 50 MB). */
    const val MAX_DECODE_DIM = 3600

    /** Upper bound for the background-removal working copy. */
    private const val BACKGROUND_WORK_DIM = 2048

    /** Maximum RGB Euclidean distance for two colours to count as identical. */
    private const val MAX_RGB_DISTANCE = 441.673f

    /**
     * Decodes and processes [layer]'s asset so the result fits [targetWidthPx] x
     * [targetHeightPx]. The caller owns the returned bitmap.
     */
    fun process(layer: ImageLayer, file: File, targetWidthPx: Int, targetHeightPx: Int): Bitmap {
        require(targetWidthPx > 0 && targetHeightPx > 0)
        val crop = layer.crop
        val needed = maxOf(
            targetWidthPx / crop.width,
            targetHeightPx / crop.height,
            256f,
        ).roundToInt().coerceAtMost(MAX_DECODE_DIM)

        var bitmap = ImageLoader.decode(file, needed)
        bitmap = replace(bitmap, rotate(bitmap, layer.sourceRotationDeg))
        layer.perspective?.takeUnless { it.isIdentity }?.let { quad ->
            bitmap = replace(bitmap, warpPerspective(bitmap, quad))
        }
        if (layer.removeBackground) {
            bitmap = replace(bitmap, removeBackground(bitmap, layer.backgroundColorArgb, layer.backgroundTolerance))
        }
        if (!crop.isFull) {
            bitmap = replace(bitmap, crop(bitmap, crop.left, crop.top, crop.right, crop.bottom))
        }
        bitmap = replace(bitmap, scaleTo(bitmap, targetWidthPx, targetHeightPx))
        if (usesPixelPipeline(layer)) {
            bitmap = replace(bitmap, applyPixelPipeline(bitmap, layer))
        }
        return bitmap
    }

    /** True when [layer] needs the per-pixel pipeline instead of the paint colour matrix. */
    fun usesPixelPipeline(layer: ImageLayer): Boolean =
        layer.selection != null || layer.adjustments.hasPixelEffects

    /**
     * Per-pixel pipeline for levels, tone curves and area selections. Applies
     * the same maths as [buildColorMatrix] (saturation -> contrast -> exposure
     * gain -> fade -> brightness/warmth/tint offsets), then per-channel LUTs
     * for levels + curves, blending by the selection mask when one is set.
     */
    fun applyPixelPipeline(source: Bitmap, layer: ImageLayer): Bitmap {
        if (!source.isMutable) return source
        val adj = layer.adjustments
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)

        val lutR = buildChannelLut(adj, adj.curveRed)
        val lutG = buildChannelLut(adj, adj.curveGreen)
        val lutB = buildChannelLut(adj, adj.curveBlue)
        val lutMaster = buildChannelLut(adj, adj.curveMaster)

        val saturation = if (adj.grayscale) 0f else (1f + adj.saturation * 1.5f + adj.vibrance * 0.6f).coerceAtLeast(0f)
        val contrast = (1f + adj.contrast).coerceAtLeast(0.1f)
        val gain = (1f + adj.exposure * 0.8f).coerceAtLeast(0.1f)
        val fadeScale = (1f - adj.fade.coerceIn(-1f, 1f) * 0.35f).coerceIn(0.3f, 1.35f)
        val fadeLift = adj.fade.coerceIn(-1f, 1f) * 62f
        val brightness = adj.brightness * 110f
        val warmth = adj.warmth * 36f
        val tint = adj.tint * 30f
        val selection = layer.selection

        for (y in 0 until height) {
            val ny = if (height > 1) y.toFloat() / (height - 1) else 0f
            val row = y * width
            for (x in 0 until width) {
                val index = row + x
                val argb = pixels[index]
                var r = Color.red(argb).toFloat()
                var g = Color.green(argb).toFloat()
                var b = Color.blue(argb).toFloat()

                // Saturation (luminance mix, same coefficients as ColorMatrix).
                if (saturation != 1f) {
                    val luma = 0.213f * r + 0.715f * g + 0.072f * b
                    r = luma + saturation * (r - luma)
                    g = luma + saturation * (g - luma)
                    b = luma + saturation * (b - luma)
                }
                // Contrast around mid-grey.
                r = (r - 128f) * contrast + 128f
                g = (g - 128f) * contrast + 128f
                b = (b - 128f) * contrast + 128f
                // Exposure gain.
                r *= gain; g *= gain; b *= gain
                // Fade: lift blacks, compress range.
                r = r * fadeScale + fadeLift
                g = g * fadeScale + fadeLift
                b = b * fadeScale + fadeLift
                // Offsets: brightness, warmth (red/blue), tint (green/magenta).
                r += brightness + warmth - tint * 0.5f
                g += brightness + tint
                b += brightness - warmth - tint * 0.5f

                var ri = r.roundToInt().coerceIn(0, 255)
                var gi = g.roundToInt().coerceIn(0, 255)
                var bi = b.roundToInt().coerceIn(0, 255)
                ri = lutMaster[lutR[ri]]
                gi = lutMaster[lutG[gi]]
                bi = lutMaster[lutB[bi]]

                if (selection != null) {
                    val nx = if (width > 1) x.toFloat() / (width - 1) else 0f
                    val alpha = selectionAlpha(selection, nx, ny)
                    if (alpha <= 0f) continue
                    if (alpha < 1f) {
                        val oa = Color.alpha(argb)
                        r = Color.red(argb) + (ri - Color.red(argb)) * alpha
                        g = Color.green(argb) + (gi - Color.green(argb)) * alpha
                        b = Color.blue(argb) + (bi - Color.blue(argb)) * alpha
                        pixels[index] = Color.argb(
                            oa,
                            r.roundToInt().coerceIn(0, 255),
                            g.roundToInt().coerceIn(0, 255),
                            b.roundToInt().coerceIn(0, 255),
                        )
                        continue
                    }
                }
                pixels[index] = Color.argb(Color.alpha(argb), ri, gi, bi)
            }
        }
        source.setPixels(pixels, 0, width, 0, 0, width, height)
        return source
    }

    private fun selectionAlpha(sel: com.docstudio.core.model.ImageSelection, nx: Float, ny: Float): Float {
        val feather = sel.feather.coerceAtLeast(0f)
        var inside: Float
        if (sel.ellipse) {
            val cx = (sel.left + sel.right) / 2f
            val cy = (sel.top + sel.bottom) / 2f
            val rx = ((sel.right - sel.left) / 2f).coerceAtLeast(0.001f)
            val ry = ((sel.bottom - sel.top) / 2f).coerceAtLeast(0.001f)
            val ex = (nx - cx) / rx
            val ey = (ny - cy) / ry
            val d = sqrt(ex * ex + ey * ey)
            inside = if (feather <= 0f) {
                if (d <= 1f) 1f else 0f
            } else {
                ((1f - d) / feather).coerceIn(0f, 1f)
            }
        } else {
            val outX = when {
                nx < sel.left -> sel.left - nx
                nx > sel.right -> nx - sel.right
                else -> 0f
            }
            val outY = when {
                ny < sel.top -> sel.top - ny
                ny > sel.bottom -> ny - sel.bottom
                else -> 0f
            }
            val dist = max(outX, outY)
            inside = if (feather <= 0f) {
                if (dist <= 0f) 1f else 0f
            } else {
                (1f - dist / feather).coerceIn(0f, 1f)
            }
        }
        return if (sel.invert) 1f - inside else inside
    }

    /** Builds a 256-entry LUT: levels (in/gamma/out) followed by a tone curve. */
    private fun buildChannelLut(
        adj: ImageAdjustments,
        curve: List<com.docstudio.core.model.NormalizedPoint>,
    ): IntArray {
        val inMin = adj.levelsInMin.coerceIn(0f, 1f)
        val inMax = adj.levelsInMax.coerceIn(0f, 1f).coerceAtLeast(inMin + 0.001f)
        val invGamma = (1.0 / adj.levelsGamma.coerceIn(0.1f, 5f).toDouble())
        val outMin = adj.levelsOutMin.coerceIn(0f, 1f)
        val outMax = adj.levelsOutMax.coerceIn(0f, 1f)
        val sorted = curve.sortedBy { it.x }
        val lut = IntArray(256)
        for (i in 0..255) {
            var v = (i / 255f - inMin) / (inMax - inMin)
            v = v.coerceIn(0f, 1f)
            v = Math.pow(v.toDouble(), invGamma).toFloat()
            v = applyCurve(sorted, v)
            v = outMin + v * (outMax - outMin)
            lut[i] = (v * 255f).roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    private fun applyCurve(points: List<com.docstudio.core.model.NormalizedPoint>, input: Float): Float {
        if (points.isEmpty()) return input
        if (points.size == 1) return points.first().y.coerceIn(0f, 1f)
        val x = input.coerceIn(0f, 1f)
        if (x <= points.first().x) return points.first().y.coerceIn(0f, 1f)
        if (x >= points.last().x) return points.last().y.coerceIn(0f, 1f)
        for (i in 1 until points.size) {
            val right = points[i]
            if (x <= right.x) {
                val left = points[i - 1]
                val span = (right.x - left.x).coerceAtLeast(0.0001f)
                val t = (x - left.x) / span
                return (left.y + t * (right.y - left.y)).coerceIn(0f, 1f)
            }
        }
        return x
    }

    private fun replace(old: Bitmap, new: Bitmap): Bitmap {
        if (new !== old) old.recycle()
        return new
    }

    /** Rotates clockwise by [degrees] (any angle, normally multiples of 90). */
    fun rotate(source: Bitmap, degrees: Int): Bitmap {
        val normalised = ((degrees % 360) + 360) % 360
        if (normalised == 0) return source
        val matrix = Matrix().apply { postRotate(normalised.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * Crops with normalised coordinates relative to [source]. Values are clamped
     * so the crop is always at least one pixel wide/high.
     */
    fun crop(source: Bitmap, left: Float, top: Float, right: Float, bottom: Float): Bitmap {
        val width = source.width
        val height = source.height
        val l = (left * width).roundToInt().coerceIn(0, width - 1)
        val t = (top * height).roundToInt().coerceIn(0, height - 1)
        val r = (right * width).roundToInt().coerceIn(l + 1, width)
        val b = (bottom * height).roundToInt().coerceIn(t + 1, height)
        if (l == 0 && t == 0 && r == width && b == height) return source
        return Bitmap.createBitmap(source, l, t, r - l, b - t)
    }

    /**
     * Perspective-corrects [source] by mapping the quadrilateral [quad] (in
     * normalised source coordinates) onto a full rectangle. The output size is
     * derived from the quad's edge lengths so no resolution is wasted.
     */
    fun warpPerspective(source: Bitmap, quad: PerspectiveQuad): Bitmap {
        val width = source.width.toFloat()
        val height = source.height.toFloat()
        val tl = quad.topLeft
        val tr = quad.topRight
        val br = quad.bottomRight
        val bl = quad.bottomLeft

        val src = floatArrayOf(
            tl.x * width, tl.y * height,
            tr.x * width, tr.y * height,
            br.x * width, br.y * height,
            bl.x * width, bl.y * height,
        )
        val topWidth = distance(tl.x * width, tl.y * height, tr.x * width, tr.y * height)
        val bottomWidth = distance(bl.x * width, bl.y * height, br.x * width, br.y * height)
        val leftHeight = distance(tl.x * width, tl.y * height, bl.x * width, bl.y * height)
        val rightHeight = distance(tr.x * width, tr.y * height, br.x * width, br.y * height)
        val outWidth = max(topWidth, bottomWidth).roundToInt().coerceIn(1, 4096)
        val outHeight = max(leftHeight, rightHeight).roundToInt().coerceIn(1, 4096)
        val dst = floatArrayOf(0f, 0f, outWidth.toFloat(), 0f, outWidth.toFloat(), outHeight.toFloat(), 0f, outHeight.toFloat())

        val matrix = Matrix()
        if (!matrix.setPolyToPoly(src, 0, dst, 0, 4)) return source

        val output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return output
    }

    /** Scales [source] to exactly [width] x [height]. */
    fun scaleTo(source: Bitmap, width: Int, height: Int): Bitmap {
        if (source.width == width && source.height == height) return source
        return Bitmap.createScaledBitmap(source, width, height, true)
    }

    /**
     * Heuristic plain-background removal: floods inwards from the image border
     * and replaces pixels close to the average border colour with [colorArgb].
     * Ideal for documents and passport photos shot on a plain wall or paper.
     * Large inputs are processed at up to 2048 px on the long edge.
     */
    fun removeBackground(source: Bitmap, colorArgb: Int, tolerance: Float): Bitmap {
        val maxEdge = max(source.width, source.height)
        val working = if (maxEdge > BACKGROUND_WORK_DIM) {
            val scale = BACKGROUND_WORK_DIM.toFloat() / maxEdge
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).roundToInt().coerceAtLeast(1),
                (source.height * scale).roundToInt().coerceAtLeast(1),
                true,
            )
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        } ?: return source
        if (!working.isMutable) return working

        val width = working.width
        val height = working.height
        val pixels = IntArray(width * height)
        working.getPixels(pixels, 0, width, 0, 0, width, height)

        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        fun accumulate(index: Int) {
            val color = pixels[index]
            rSum += Color.red(color)
            gSum += Color.green(color)
            bSum += Color.blue(color)
            count++
        }
        for (x in 0 until width) {
            accumulate(x)
            accumulate((height - 1) * width + x)
        }
        for (y in 1 until height - 1) {
            accumulate(y * width)
            accumulate(y * width + width - 1)
        }
        if (count == 0L) return working
        val refR = (rSum / count).toInt()
        val refG = (gSum / count).toInt()
        val refB = (bSum / count).toInt()
        val maxDistance = tolerance.coerceIn(0.01f, 0.45f) * MAX_RGB_DISTANCE
        val maxDistanceSq = maxDistance * maxDistance

        fun isBackground(color: Int): Boolean {
            val dr = Color.red(color) - refR
            val dg = Color.green(color) - refG
            val db = Color.blue(color) - refB
            return (dr * dr + dg * dg + db * db) <= maxDistanceSq
        }

        val background = BooleanArray(width * height)
        val queue = IntArray(width * height)
        var head = 0
        var tail = 0
        fun seed(index: Int) {
            if (!background[index] && isBackground(pixels[index])) {
                background[index] = true
                queue[tail++] = index
            }
        }
        for (x in 0 until width) {
            seed(x)
            seed((height - 1) * width + x)
        }
        for (y in 1 until height - 1) {
            seed(y * width)
            seed(y * width + width - 1)
        }
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            if (x > 0) seed(index - 1)
            if (x < width - 1) seed(index + 1)
            if (y > 0) seed(index - width)
            if (y < height - 1) seed(index + width)
        }

        var replaced = false
        for (index in pixels.indices) {
            if (background[index]) {
                pixels[index] = colorArgb
                replaced = true
            }
        }
        if (replaced) working.setPixels(pixels, 0, width, 0, 0, width, height)
        return working
    }

    /**
     * Builds a colour matrix for [adjustments], or `null` when the default
     * (no-op) adjustments are active. Sharpness is reserved for a later phase.
     */
    fun buildColorMatrix(adjustments: ImageAdjustments): ColorMatrix? {
        if (adjustments.isDefault) return null
        val matrix = ColorMatrix()

        val saturation = if (adjustments.grayscale) 0f else (1f + adjustments.saturation * 1.5f + adjustments.vibrance * 0.6f).coerceAtLeast(0f)
        if (saturation != 1f) {
            val satMatrix = ColorMatrix().apply { setSaturation(saturation) }
            matrix.postConcat(satMatrix)
        }

        val contrast = (1f + adjustments.contrast).coerceAtLeast(0.1f)
        if (contrast != 1f) {
            val translate = 128f * (1f - contrast)
            val contrastMatrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            matrix.postConcat(contrastMatrix)
        }

        val gain = (1f + adjustments.exposure * 0.8f).coerceAtLeast(0.1f)
        if (gain != 1f) {
            val gainMatrix = ColorMatrix(
                floatArrayOf(
                    gain, 0f, 0f, 0f, 0f,
                    0f, gain, 0f, 0f, 0f,
                    0f, 0f, gain, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            matrix.postConcat(gainMatrix)
        }

        if (adjustments.fade != 0f) {
            val fade = adjustments.fade.coerceIn(-1f, 1f)
            val scale = (1f - fade * 0.35f).coerceIn(0.3f, 1.35f)
            val lift = fade * 62f
            val fadeMatrix = ColorMatrix(
                floatArrayOf(
                    scale, 0f, 0f, 0f, lift,
                    0f, scale, 0f, 0f, lift,
                    0f, 0f, scale, 0f, lift,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            matrix.postConcat(fadeMatrix)
        }

        val brightness = adjustments.brightness * 110f
        val warmth = adjustments.warmth * 36f
        val tint = adjustments.tint * 30f
        if (brightness != 0f || warmth != 0f || tint != 0f) {
            val offsetMatrix = ColorMatrix(
                floatArrayOf(
                    1f, 0f, 0f, 0f, brightness + warmth - tint * 0.5f,
                    0f, 1f, 0f, 0f, brightness + tint,
                    0f, 0f, 1f, 0f, brightness - warmth - tint * 0.5f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            matrix.postConcat(offsetMatrix)
        }
        return matrix
    }

    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2
        val dy = y1 - y2
        return sqrt(dx * dx + dy * dy)
    }
}
