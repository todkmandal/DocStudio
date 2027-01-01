package com.docstudio.core.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import com.docstudio.core.common.coroutines.DefaultDispatcher
import com.docstudio.core.files.ProjectFiles
import com.docstudio.core.image.ImageProcessor
import com.docstudio.core.model.FontFamily
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.InkLayer
import com.docstudio.core.model.Layer
import com.docstudio.core.model.Page
import com.docstudio.core.model.ShapeKind
import com.docstudio.core.model.ShapeLayer
import com.docstudio.core.model.TextAlignment
import com.docstudio.core.model.TextLayer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Renders [Page]s at any DPI from the non-destructive document model. Nothing
 * here mutates the project or its assets.
 *
 * - Preview renders are single-bitmap at screen resolution.
 * - Export renders are tiled (2048 px) so intermediate memory stays bounded.
 * - Processed image layers are cached in an LRU keyed by every edit parameter.
 */
@Singleton
class DocumentRenderer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val projectFiles: ProjectFiles,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) {
    private val cache = object : LruCache<String, Bitmap>(CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.byteCount.coerceAtLeast(0)
    }

    /** Renders a screen-resolution preview whose width is [targetWidthPx]. */
    suspend fun renderPreview(page: Page, projectId: String, targetWidthPx: Int = 1080): Bitmap =
        withContext(defaultDispatcher) {
            renderPreviewSync(page, projectId, targetWidthPx)
        }

    fun renderPreviewSync(page: Page, projectId: String, targetWidthPx: Int): Bitmap {
        require(targetWidthPx > 0)
        val width = targetWidthPx
        val height = (width * page.size.heightMm / page.size.widthMm).roundToInt().coerceAtLeast(1)
        val pxPerMm = width / page.size.widthMm
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawPageContent(canvas, page, projectId, pxPerMm)
        return bitmap
    }

    /** Renders the full page at [dpi] by composing tiles into the final bitmap. */
    suspend fun renderPage(
        projectId: String,
        page: Page,
        dpi: Int,
        maxPixels: Long = RenderMath.DEFAULT_MAX_PIXELS,
    ): Bitmap = withContext(defaultDispatcher) { renderPageSync(projectId, page, dpi, maxPixels) }

    fun renderPageSync(
        projectId: String,
        page: Page,
        dpi: Int,
        maxPixels: Long = RenderMath.DEFAULT_MAX_PIXELS,
    ): Bitmap {
        val size = RenderMath.outputSizeFor(page.size, dpi, maxPixels)
        val output = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val outputCanvas = Canvas(output)
        renderTilesSync(projectId, page, dpi, RenderMath.DEFAULT_TILE_SIZE, maxPixels) { spec, tile ->
            outputCanvas.drawBitmap(tile, spec.x.toFloat(), spec.y.toFloat(), null)
        }
        return output
    }

    /**
     * Renders [page] as independent tiles. [onTile] receives each freshly
     * rendered tile together with its position in the full-size page; the tile
     * is recycled as soon as the callback returns, so callers must not retain it.
     */
    suspend fun renderTiles(
        projectId: String,
        page: Page,
        dpi: Int,
        tileSize: Int = RenderMath.DEFAULT_TILE_SIZE,
        maxPixels: Long = RenderMath.DEFAULT_MAX_PIXELS,
        onTile: (TileSpec, Bitmap) -> Unit,
    ) = withContext(defaultDispatcher) {
        renderTilesSync(projectId, page, dpi, tileSize, maxPixels, onTile)
    }

    fun renderTilesSync(
        projectId: String,
        page: Page,
        dpi: Int,
        tileSize: Int = RenderMath.DEFAULT_TILE_SIZE,
        maxPixels: Long = RenderMath.DEFAULT_MAX_PIXELS,
        onTile: (TileSpec, Bitmap) -> Unit,
    ) {
        val size = RenderMath.outputSizeFor(page.size, dpi, maxPixels)
        val pxPerMm = size.width / page.size.widthMm
        val specs = RenderMath.tiles(size.width, size.height, tileSize)
        for (spec in specs) {
            val tile = Bitmap.createBitmap(spec.width, spec.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(tile)
                canvas.translate(-spec.x.toFloat(), -spec.y.toFloat())
                drawPageContent(canvas, page, projectId, pxPerMm, includeGuides = false)
                onTile(spec, tile)
            } finally {
                tile.recycle()
            }
        }
    }

    /** Drops cached processed-layer bitmaps, e.g. after a large export. */
    fun clearAssetCache() {
        synchronized(cache) { cache.evictAll() }
    }

    private fun drawPageContent(
        canvas: Canvas,
        page: Page,
        projectId: String,
        pxPerMm: Double,
        includeGuides: Boolean = true,
    ) {
        val widthPx = (page.size.widthMm * pxPerMm).toFloat()
        val heightPx = (page.size.heightMm * pxPerMm).toFloat()
        canvas.save()
        canvas.clipRect(0f, 0f, widthPx, heightPx)
        canvas.drawColor(page.backgroundColorArgb)
        for (layer in page.layers) {
            if (!layer.visible) continue
            // Template guide texts/frames show on screen but never print/export.
            // The name check also covers projects saved before the guide flag existed.
            if (!includeGuides && (layer.guide || layer.name.startsWith("Guide · "))) continue
            drawLayer(canvas, layer, projectId, pxPerMm)
        }
        canvas.restore()
    }

    private fun drawLayer(canvas: Canvas, layer: Layer, projectId: String, pxPerMm: Double) {
        val transform = layer.transform
        val widthPx = (transform.widthMm * pxPerMm).toFloat()
        val heightPx = (transform.heightMm * pxPerMm).toFloat()
        val centerX = (transform.centerXmm * pxPerMm).toFloat()
        val centerY = (transform.centerYmm * pxPerMm).toFloat()
        val opacity = layer.opacity.coerceIn(0f, 1f)

        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.rotate(transform.rotationDeg.toFloat())
        val bounds = RectF(-widthPx / 2f, -heightPx / 2f, widthPx / 2f, heightPx / 2f)
        when (layer) {
            is ImageLayer -> drawImageLayer(canvas, layer, projectId, pxPerMm, bounds, opacity)
            is TextLayer -> drawTextLayer(canvas, layer, pxPerMm, bounds, opacity)
            is ShapeLayer -> drawShapeLayer(canvas, layer, pxPerMm, bounds, opacity)
            is InkLayer -> drawInkLayer(canvas, layer, pxPerMm, bounds, opacity)
        }
        canvas.restore()
    }

    private fun drawImageLayer(
        canvas: Canvas,
        layer: ImageLayer,
        projectId: String,
        pxPerMm: Double,
        bounds: RectF,
        opacity: Float,
    ) {
        val targetWidth = ceil(bounds.width()).toInt().coerceAtLeast(1).coerceAtMost(MAX_LAYER_RENDER_DIM)
        val targetHeight = ceil(bounds.height()).toInt().coerceAtLeast(1).coerceAtMost(MAX_LAYER_RENDER_DIM)
        val bitmap = processedBitmap(layer, projectId, targetWidth, targetHeight, pxPerMm) ?: return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (opacity * 255f).roundToInt().coerceIn(0, 255)
            // Levels/curves/selection are baked per-pixel in ImageProcessor;
            // applying the matrix here too would double-apply the effect.
            if (!ImageProcessor.usesPixelPipeline(layer)) {
                ImageProcessor.buildColorMatrix(layer.adjustments)?.let { matrix ->
                    colorFilter = ColorMatrixColorFilter(matrix)
                }
            }
        }
        canvas.drawBitmap(bitmap, null, bounds, paint)
    }

    private fun drawTextLayer(
        canvas: Canvas,
        layer: TextLayer,
        pxPerMm: Double,
        bounds: RectF,
        opacity: Float,
    ) {
        if (layer.text.isEmpty()) return
        val widthPx = bounds.width().toInt().coerceAtLeast(1)
        val textSizePx = (layer.fontSizePt * pxPerMm * (RenderMath.MM_PER_INCH / RenderMath.POINTS_PER_INCH)).toFloat()
        val style = when {
            layer.bold && layer.italic -> Typeface.BOLD_ITALIC
            layer.bold -> Typeface.BOLD
            layer.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = layer.colorArgb
            textSize = textSizePx.coerceAtLeast(1f)
            typeface = Typeface.create(
                when (layer.fontFamily) {
                    FontFamily.SANS -> "sans-serif"
                    FontFamily.SERIF -> "serif"
                    FontFamily.MONO -> "monospace"
                    FontFamily.CURSIVE -> "cursive"
                    FontFamily.CONDENSED -> "sans-serif-condensed"
                },
                style,
            )
            alpha = (opacity * Color.alpha(layer.colorArgb)).roundToInt().coerceIn(0, 255)
            isUnderlineText = layer.underline
            isStrikeThruText = layer.strikeThrough
            letterSpacing = layer.letterSpacing
            if (layer.shadowEnabled) {
                setShadowLayer(
                    (layer.shadowBlurMm * pxPerMm).toFloat(),
                    (layer.shadowOffsetMm * pxPerMm).toFloat(),
                    (layer.shadowOffsetMm * pxPerMm).toFloat(),
                    layer.shadowColorArgb,
                )
            }
        }
        val alignment = when (layer.alignment) {
            TextAlignment.START -> Layout.Alignment.ALIGN_NORMAL
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val layout = StaticLayout.Builder
            .obtain(layer.text, 0, layer.text.length, paint, widthPx)
            .setAlignment(alignment)
            .setIncludePad(false)
            .setLineSpacing(0f, layer.lineSpacing)
            .build()
        canvas.save()
        canvas.translate(bounds.left, bounds.top)
        layer.backgroundColorArgb?.let { bg ->
            val pad = (layer.backgroundPaddingMm * pxPerMm).toFloat()
            val layoutW = layout.width.toFloat()
            val layoutH = layout.height.toFloat()
            val x0 = when (layer.alignment) {
                TextAlignment.START -> 0f
                TextAlignment.CENTER -> (bounds.width() - layoutW) / 2f
                TextAlignment.END -> bounds.width() - layoutW
            }
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bg
                alpha = (opacity * Color.alpha(bg)).roundToInt().coerceIn(0, 255)
            }
            canvas.drawRoundRect(x0 - pad, -pad, x0 + layoutW + pad, layoutH + pad, pad.coerceAtLeast(0f), pad.coerceAtLeast(0f), bgPaint)
        }
        if (layer.outlineWidthMm > 0.0) {
            val originalStyle = paint.style
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (layer.outlineWidthMm * pxPerMm).toFloat().coerceAtLeast(1f)
            paint.color = layer.outlineColorArgb
            layout.draw(canvas)
            paint.style = originalStyle
            paint.color = layer.colorArgb
        }
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawShapeLayer(
        canvas: Canvas,
        layer: ShapeLayer,
        pxPerMm: Double,
        bounds: RectF,
        opacity: Float,
    ) {
        if (layer.shape == ShapeKind.LINE) {
            val color = layer.strokeColorArgb ?: layer.fillColorArgb ?: Color.BLACK
            val strokeWidth = (maxOf(layer.strokeWidthMm, 0.2) * pxPerMm).toFloat().coerceAtLeast(1f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                strokeCap = Paint.Cap.ROUND
                alpha = (opacity * Color.alpha(color)).roundToInt().coerceIn(0, 255)
            }
            canvas.drawLine(bounds.left, 0f, bounds.right, 0f, paint)
            return
        }
        layer.fillColorArgb?.let { color ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
                alpha = (opacity * Color.alpha(color)).roundToInt().coerceIn(0, 255)
            }
            drawShapePath(canvas, layer.shape, bounds, paint, (layer.cornerRadiusMm * pxPerMm).toFloat())
        }
        layer.strokeColorArgb?.let { color ->
            if (layer.strokeWidthMm > 0.0) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    style = Paint.Style.STROKE
                    strokeWidth = (layer.strokeWidthMm * pxPerMm).toFloat().coerceAtLeast(1f)
                    alpha = (opacity * Color.alpha(color)).roundToInt().coerceIn(0, 255)
                }
                drawShapePath(canvas, layer.shape, bounds, paint, (layer.cornerRadiusMm * pxPerMm).toFloat())
            }
        }
    }

    private fun drawShapePath(canvas: Canvas, kind: ShapeKind, bounds: RectF, paint: Paint, cornerRadiusPx: Float = 0f) {
        when (kind) {
            ShapeKind.RECTANGLE -> if (cornerRadiusPx > 0f) {
                canvas.drawRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, paint)
            } else {
                canvas.drawRect(bounds, paint)
            }
            ShapeKind.ROUNDED_RECTANGLE -> {
                val radius = cornerRadiusPx.coerceAtLeast(1f)
                canvas.drawRoundRect(bounds, radius, radius, paint)
            }
            ShapeKind.ELLIPSE -> canvas.drawOval(bounds, paint)
            ShapeKind.LINE -> canvas.drawLine(bounds.left, 0f, bounds.right, 0f, paint)
            ShapeKind.TRIANGLE -> {
                val path = Path()
                path.moveTo(bounds.centerX(), bounds.top)
                path.lineTo(bounds.right, bounds.bottom)
                path.lineTo(bounds.left, bounds.bottom)
                path.close()
                canvas.drawPath(path, paint)
            }
            ShapeKind.STAR -> {
                val path = Path()
                val cx = bounds.centerX()
                val cy = bounds.centerY()
                val outerX = bounds.width() / 2f
                val outerY = bounds.height() / 2f
                for (i in 0 until 10) {
                    val angle = -Math.PI / 2.0 + i * Math.PI / 5.0
                    val radiusScale = if (i % 2 == 0) 1.0 else 0.45
                    val x = cx + (kotlin.math.cos(angle) * outerX * radiusScale).toFloat()
                    val y = cy + (kotlin.math.sin(angle) * outerY * radiusScale).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                canvas.drawPath(path, paint)
            }
        }
    }

    private fun drawInkLayer(
        canvas: Canvas,
        layer: InkLayer,
        pxPerMm: Double,
        bounds: RectF,
        opacity: Float,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layer.colorArgb
            style = Paint.Style.STROKE
            strokeWidth = (layer.strokeWidthMm * pxPerMm).toFloat().coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            alpha = (opacity * Color.alpha(layer.colorArgb)).roundToInt().coerceIn(0, 255)
        }
        val path = Path()
        layer.points.forEachIndexed { index, point ->
            val x = bounds.left + point.x * bounds.width()
            val y = bounds.top + point.y * bounds.height()
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (layer.points.size == 1) {
            val point = layer.points.first()
            val x = bounds.left + point.x * bounds.width()
            val y = bounds.top + point.y * bounds.height()
            canvas.drawPoint(x, y, paint)
        } else {
            canvas.drawPath(path, paint)
        }
    }

    private fun processedBitmap(
        layer: ImageLayer,
        projectId: String,
        targetWidth: Int,
        targetHeight: Int,
        pxPerMm: Double,
    ): Bitmap? {
        val file = resolveAsset(projectId, layer.assetPath) ?: return null
        val key = buildString {
            append(layer.id).append('|')
            append(file.absolutePath).append('|').append(file.lastModified()).append('|').append(file.length())
            append('|').append(layer.sourceRotationDeg)
            append('|').append(layer.crop)
            append('|').append(layer.perspective)
            append('|').append(layer.removeBackground)
            append('|').append(layer.backgroundColorArgb)
            append('|').append(layer.backgroundTolerance)
            append('|').append(targetWidth).append('x').append(targetHeight)
        }
        synchronized(cache) { cache.get(key) }?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val processed = try {
            ImageProcessor.process(layer, file, targetWidth, targetHeight)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        synchronized(cache) { cache.put(key, processed) }
        return processed
    }

    private fun resolveAsset(projectId: String, relativePath: String): File? {
        val file = runCatching { projectFiles.resolveAsset(projectId, relativePath) }.getOrNull() ?: return null
        return file.takeIf { it.isFile }
    }

    private companion object {
        const val TAG = "DocumentRenderer"
        const val CACHE_MAX_BYTES = 64 * 1024 * 1024
        const val MAX_LAYER_RENDER_DIM = 4096
    }
}
