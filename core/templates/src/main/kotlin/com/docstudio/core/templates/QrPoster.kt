package com.docstudio.core.templates

import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.Layer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.Page
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.Project
import com.docstudio.core.model.ShapeKind
import com.docstudio.core.model.ShapeLayer
import com.docstudio.core.model.TextAlignment
import com.docstudio.core.model.TextLayer

/** Content of a printable QR poster. [qrAssetPath] must point at a stored PNG. */
data class QrPosterContent(
    val title: String,
    val subtitle: String = "",
    val caption: String = "Scan to open",
    val footer: String = "",
    val qrAssetPath: String,
    val themeColorArgb: Int = 0xFF1D4ED8.toInt(),
    val pageSize: PageSize = PageSize.A4,
)

/**
 * Builds a single-page A4 QR poster: coloured header with title and subtitle,
 * a large print-sharp QR code in a bordered card, a bold caption and an
 * optional footer. Coordinates are designed for A4 and scale with page width.
 */
fun buildQrPosterProject(projectId: String, content: QrPosterContent): Project {
    require(content.qrAssetPath.isNotBlank()) { "QR asset path must not be blank" }
    val pageWidth = content.pageSize.widthMm
    val pageHeight = content.pageSize.heightMm
    val s = (pageWidth / 210.0).coerceIn(0.5, 2.0)
    val margin = 15.0 * s
    val contentWidth = pageWidth - 2.0 * margin
    val title = content.title.trim().ifBlank { "QR poster" }
    val subtitle = content.subtitle.trim()
    val caption = content.caption.trim().ifBlank { "Scan to open" }
    val footer = content.footer.trim()
    val layers = ArrayList<Layer>()

    // Header band + accent strip.
    layers += ShapeLayer(
        name = "Header band",
        transform = LayerTransform(xMm = 0.0, yMm = 0.0, widthMm = pageWidth, heightMm = 58.0 * s),
        shape = ShapeKind.RECTANGLE,
        fillColorArgb = content.themeColorArgb,
        strokeColorArgb = null,
        strokeWidthMm = 0.0,
    )
    layers += ShapeLayer(
        name = "Accent bar",
        transform = LayerTransform(xMm = 0.0, yMm = 58.0 * s, widthMm = pageWidth, heightMm = 3.0 * s),
        shape = ShapeKind.RECTANGLE,
        fillColorArgb = 0xFFFBBF24.toInt(),
        strokeColorArgb = null,
        strokeWidthMm = 0.0,
    )
    layers += TextLayer(
        name = "Title",
        transform = LayerTransform(
            xMm = margin,
            yMm = (if (subtitle.isEmpty()) 16.0 else 10.0) * s,
            widthMm = contentWidth,
            heightMm = 25.0 * s,
        ),
        text = title,
        fontSizePt = 26f * s.toFloat(),
        colorArgb = 0xFFFFFFFF.toInt(),
        bold = true,
        alignment = TextAlignment.CENTER,
    )
    if (subtitle.isNotEmpty()) {
        layers += TextLayer(
            name = "Subtitle",
            transform = LayerTransform(
                xMm = margin,
                yMm = 37.0 * s,
                widthMm = contentWidth,
                heightMm = 16.0 * s,
            ),
            text = subtitle,
            fontSizePt = 12f * s.toFloat(),
            colorArgb = 0xFFDBEAFE.toInt(),
            alignment = TextAlignment.CENTER,
        )
    }

    // QR card + QR image.
    val qrSize = 118.0 * s
    val qrX = (pageWidth - qrSize) / 2.0
    val qrY = 84.0 * s
    val cardPad = 5.0 * s
    layers += ShapeLayer(
        name = "QR card",
        transform = LayerTransform(
            xMm = qrX - cardPad,
            yMm = qrY - cardPad,
            widthMm = qrSize + 2.0 * cardPad,
            heightMm = qrSize + 2.0 * cardPad,
        ),
        shape = ShapeKind.RECTANGLE,
        fillColorArgb = 0xFFFFFFFF.toInt(),
        strokeColorArgb = 0xFFCBD5E1.toInt(),
        strokeWidthMm = 0.4 * s,
    )
    layers += ImageLayer(
        name = "QR code",
        transform = LayerTransform(xMm = qrX, yMm = qrY, widthMm = qrSize, heightMm = qrSize),
        assetPath = content.qrAssetPath,
        backgroundColorArgb = 0xFFFFFFFF.toInt(),
    )

    layers += TextLayer(
        name = "Caption",
        transform = LayerTransform(
            xMm = margin,
            yMm = 218.0 * s,
            widthMm = contentWidth,
            heightMm = 13.0 * s,
        ),
        text = caption,
        fontSizePt = 18f * s.toFloat(),
        colorArgb = 0xFF0F172A.toInt(),
        bold = true,
        alignment = TextAlignment.CENTER,
    )
    if (footer.isNotEmpty()) {
        layers += TextLayer(
            name = "Footer",
            transform = LayerTransform(
                xMm = margin,
                yMm = 234.0 * s,
                widthMm = contentWidth,
                heightMm = 22.0 * s,
            ),
            text = footer,
            fontSizePt = 11f * s.toFloat(),
            colorArgb = 0xFF475569.toInt(),
            alignment = TextAlignment.CENTER,
        )
    }
    // Bottom band anchored to the page bottom.
    val bandHeight = 18.0 * s
    layers += ShapeLayer(
        name = "Footer band",
        transform = LayerTransform(xMm = 0.0, yMm = pageHeight - bandHeight, widthMm = pageWidth, heightMm = bandHeight),
        shape = ShapeKind.RECTANGLE,
        fillColorArgb = content.themeColorArgb,
        strokeColorArgb = null,
        strokeWidthMm = 0.0,
    )

    val page = Page(size = content.pageSize, backgroundColorArgb = 0xFFFFFFFF.toInt(), layers = layers)
    return Project(id = projectId, name = title, pages = listOf(page))
}
