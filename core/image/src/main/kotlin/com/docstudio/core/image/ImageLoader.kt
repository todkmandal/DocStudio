package com.docstudio.core.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes raster images from disk (JPEG, PNG, WebP, BMP, GIF, and HEIC/HEIF on
 * Android 9+). Decoding is always subsampled so that the longest edge does not
 * exceed the requested dimension, keeping memory bounded during live preview.
 */
object ImageLoader {

    /**
     * Decodes [file] into a software bitmap whose longest edge is at most
     * [maxDimension]. EXIF orientation is applied on Android 9+.
     *
     * @throws IOException when the file is missing or cannot be decoded.
     */
    fun decode(file: File, maxDimension: Int): Bitmap {
        require(maxDimension > 0) { "maxDimension must be positive" }
        if (!file.isFile) throw IOException("Image file not found: ${file.name}")
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decodeWithImageDecoder(file, maxDimension)
            } else {
                decodeWithBitmapFactory(file, maxDimension)
            }
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            throw IOException("Unable to decode image ${file.name}", error)
        } catch (error: OutOfMemoryError) {
            throw IOException("Not enough memory to decode ${file.name}", error)
        }
    }

    private fun decodeWithImageDecoder(file: File, maxDimension: Int): Bitmap {
        val source = ImageDecoder.createSource(file)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val longEdge = max(width, height)
            if (longEdge > maxDimension) {
                val scale = maxDimension.toFloat() / longEdge
                decoder.setTargetSize(
                    (width * scale).roundToInt().coerceAtLeast(1),
                    (height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
    }

    private fun decodeWithBitmapFactory(file: File, maxDimension: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unsupported or corrupt image: ${file.name}")
        }
        var sample = 1
        var longEdge = max(bounds.outWidth, bounds.outHeight)
        while (longEdge / 2 >= maxDimension) {
            sample *= 2
            longEdge /= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
            ?: throw IOException("Unable to decode image: ${file.name}")
    }
}
