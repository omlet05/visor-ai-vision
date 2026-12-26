package com.visorapps.aivision.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import androidx.core.graphics.scale
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Memory-safe image decoding, resizing, and JPEG normalization utilities shared across
 * HD glasses photos (JPEG/HEIC), live video frames, and multimodal AI inference.
 */
object ImageUtils {
    const val MAX_IMAGE_DIMENSION = 1024
    private const val DEFAULT_JPEG_QUALITY = 85

    /**
     * Parses a `data:image/...;base64,<payload>` URI or raw base64 string into raw image bytes.
     * Remote http/https URLs are intentionally refused for privacy.
     */
    fun decodeDataUri(url: String): ByteArray? {
        val trimmed = url.trim()
        val base64Payload = when {
            trimmed.startsWith("data:", ignoreCase = true) -> {
                val commaIndex = trimmed.indexOf(',')
                if (commaIndex <= 0) return null
                val header = trimmed.substring(0, commaIndex)
                if (!header.contains(";base64", ignoreCase = true)) return null
                trimmed.substring(commaIndex + 1)
            }
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> return null
            else -> trimmed
        }
        return runCatching {
            Base64.decode(base64Payload.trim(), Base64.DEFAULT)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Decodes a content:// URI (JPEG, HEIC, PNG, etc.) into an upright, software-backed [Bitmap]
     * bounded to [maxDimension] on its longest edge.
     */
    fun decodeBitmapFromUri(
        context: Context,
        uriString: String,
        maxDimension: Int,
    ): Bitmap? {
        val uri = uriString.toUri()
        return try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val longest = max(width, height)
                if (longest > maxDimension && longest > 0) {
                    val scale = maxDimension.toFloat() / longest.toFloat()
                    val targetW = max(1, (width * scale).roundToInt())
                    val targetH = max(1, (height * scale).roundToInt())
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        } catch (_: Exception) {
            decodeWithBitmapFactoryFallback(context, uri, maxDimension)
        }
    }

    /**
     * Decodes [bytes] into an ARGB_8888 [Bitmap] bounded to [maxDimension] px on its longest side.
     * Caller owns the returned [Bitmap] and MUST recycle it when finished.
     */
    fun decodeRescaledBitmap(bytes: ByteArray, maxDimension: Int = MAX_IMAGE_DIMENSION): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val rawWidth = bounds.outWidth
        val rawHeight = bounds.outHeight
        if (rawWidth <= 0 || rawHeight <= 0) return null

        var sampleSize = 1
        while (max(rawWidth / sampleSize, rawHeight / sampleSize) > maxDimension * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        }.getOrNull() ?: return null

        val scaled = scaleDownIfNeeded(decoded, maxDimension)
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return scaled
    }

    /** Normalizes any image payload (PNG/WebP/large JPEG) to a <= [maxDimension] JPEG byte array. */
    fun normalizeToJpegBytes(bytes: ByteArray, maxDimension: Int = MAX_IMAGE_DIMENSION): ByteArray? {
        val bitmap = decodeRescaledBitmap(bytes, maxDimension) ?: return null
        return try {
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, DEFAULT_JPEG_QUALITY, out)
                out.toByteArray()
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Downscales [bitmap] if needed so its longest edge is at most [maxDimension], then encodes as JPEG.
     * Does not recycle the caller's [bitmap]; recycles any temporary scaled copy.
     */
    fun compressToJpeg(
        bitmap: Bitmap,
        maxDimension: Int,
        quality: Int = 82,
    ): ByteArray {
        val scaled = scaleDownIfNeeded(bitmap, maxDimension)
        return try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 95), out)
            out.toByteArray()
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    fun scaleDownIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDimension || longest <= 0) return bitmap
        val scale = maxDimension.toFloat() / longest.toFloat()
        val targetW = max(1, (bitmap.width * scale).roundToInt())
        val targetH = max(1, (bitmap.height * scale).roundToInt())
        return bitmap.scale(targetW, targetH)
    }

    private fun decodeWithBitmapFactoryFallback(
        context: Context,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sampleSize = 1
        while (max(rawW / sampleSize, rawH / sampleSize) > maxDimension * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val scaled = scaleDownIfNeeded(decoded, maxDimension)
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return scaled
    }
}
