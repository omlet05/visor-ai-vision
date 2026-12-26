package com.visorapps.aivision.vision

import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import com.visorapps.aivision.domain.ImageUtils
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Immutable NV21 snapshot copied synchronously from a MediaCodec [Image] before it is closed.
 */
class CapturedYuvFrame(
    val nv21: ByteArray,
    val width: Int,
    val height: Int,
)

/**
 * Safe YUV_420_888 -> NV21 / JPEG converter for [com.macedonga.visor.kit.LiveVideoDecoder].
 * Handles arbitrary vendor rowStride, pixelStride, padding, and cropRect without retaining [Image].
 */
object YuvFrameConverter {

    fun extractFrame(image: Image): CapturedYuvFrame? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val planes = image.planes
        if (planes.size < 3) return null

        val crop = image.cropRect
        val cropLeft = (crop.left.coerceAtLeast(0)) and 1.inv()
        val cropTop = (crop.top.coerceAtLeast(0)) and 1.inv()
        val rawWidth = (crop.width().coerceAtMost(image.width - cropLeft)) and 1.inv()
        val rawHeight = (crop.height().coerceAtMost(image.height - cropTop)) and 1.inv()
        if (rawWidth <= 0 || rawHeight <= 0) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()

        val yLimit = yBuffer.limit()
        val uLimit = uBuffer.limit()
        val vLimit = vBuffer.limit()

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val ySize = rawWidth * rawHeight
        val nv21 = ByteArray(ySize + (ySize / 2))

        var dstIndex = 0
        for (row in 0 until rawHeight) {
            val srcRowOffset = (cropTop + row) * yRowStride + cropLeft * yPixelStride
            if (yPixelStride == 1 && srcRowOffset >= 0 && srcRowOffset + rawWidth <= yLimit) {
                yBuffer.position(srcRowOffset)
                yBuffer.get(nv21, dstIndex, rawWidth)
                dstIndex += rawWidth
            } else {
                for (col in 0 until rawWidth) {
                    val idx = srcRowOffset + col * yPixelStride
                    nv21[dstIndex++] = if (idx in 0 until yLimit) yBuffer.get(idx) else 0
                }
            }
        }

        val chromaHeight = rawHeight / 2
        val chromaWidth = rawWidth / 2
        val chromaTop = cropTop / 2
        val chromaLeft = cropLeft / 2

        for (row in 0 until chromaHeight) {
            val vRowOffset = (chromaTop + row) * vRowStride + chromaLeft * vPixelStride
            val uRowOffset = (chromaTop + row) * uRowStride + chromaLeft * uPixelStride
            for (col in 0 until chromaWidth) {
                val vIdx = vRowOffset + col * vPixelStride
                val uIdx = uRowOffset + col * uPixelStride
                nv21[dstIndex++] = if (vIdx in 0 until vLimit) vBuffer.get(vIdx) else NEUTRAL_CHROMA
                nv21[dstIndex++] = if (uIdx in 0 until uLimit) uBuffer.get(uIdx) else NEUTRAL_CHROMA
            }
        }

        return CapturedYuvFrame(nv21 = nv21, width = rawWidth, height = rawHeight)
    }

    fun toJpeg(
        frame: CapturedYuvFrame,
        maxDimension: Int = 640,
        quality: Int = 75,
    ): ByteArray {
        val yuvImage = YuvImage(frame.nv21, ImageFormat.NV21, frame.width, frame.height, null)
        val rawOut = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, frame.width, frame.height), quality.coerceIn(45, 92), rawOut)
        val rawBytes = rawOut.toByteArray()

        if (max(frame.width, frame.height) <= maxDimension) {
            return rawBytes
        }

        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        return try {
            ImageUtils.compressToJpeg(bitmap, maxDimension = maxDimension, quality = quality)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private const val NEUTRAL_CHROMA: Byte = 128.toByte()
}
