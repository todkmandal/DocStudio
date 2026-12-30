package com.docstudio.core.image

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.ByteArrayOutputStream

/** Generates print-sharp QR codes as PNG bytes with ZXing (no network needed). */
object QrCodeGenerator {

    private const val DEFAULT_SIZE_PX = 768

    /**
     * Encodes [content] into a square QR bitmap of [sizePx] pixels, black on
     * white with a quiet zone. Returns `null` when the content is blank or too
     * long to fit.
     */
    fun encodeBitmap(content: String, sizePx: Int = DEFAULT_SIZE_PX): Bitmap? {
        if (content.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 2,
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }

    /** PNG bytes of [encodeBitmap], ready to be stored as an image asset. */
    fun encodeToPng(content: String, sizePx: Int = DEFAULT_SIZE_PX): ByteArray? {
        val bitmap = encodeBitmap(content, sizePx) ?: return null
        return try {
            ByteArrayOutputStream().use { output ->
                if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) output.toByteArray() else null
            }
        } finally {
            bitmap.recycle()
        }
    }
}
