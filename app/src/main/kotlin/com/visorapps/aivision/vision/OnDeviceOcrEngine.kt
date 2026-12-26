package com.visorapps.aivision.vision

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class OcrResult(
    val text: String,
    val blockCount: Int,
    val durationMs: Long,
) {
    val hasText: Boolean get() = text.isNotBlank()
}

/**
 * 100% on-device offline Latin OCR powered by ML Kit Text Recognition.
 * All Google datatransport / CCT telemetry uploaders are stripped from AndroidManifest.xml.
 */
class OnDeviceOcrEngine : AutoCloseable {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun recognizeBitmap(bitmap: Bitmap): OcrResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        return process(image)
    }

    suspend fun recognizeNv21(nv21: ByteArray, width: Int, height: Int): OcrResult {
        val image = InputImage.fromByteArray(
            nv21,
            width,
            height,
            0,
            InputImage.IMAGE_FORMAT_NV21,
        )
        return process(image)
    }

    private suspend fun process(inputImage: InputImage): OcrResult {
        val startMs = SystemClock.elapsedRealtime()
        return suspendCancellableCoroutine { cont ->
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    if (cont.isActive) {
                        val cleaned = formatForSpeech(visionText)
                        val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                        cont.resume(
                            OcrResult(
                                text = cleaned,
                                blockCount = visionText.textBlocks.size,
                                durationMs = elapsed,
                            ),
                        )
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) {
                        val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                        cont.resume(OcrResult(text = "", blockCount = 0, durationMs = elapsed))
                    }
                }
        }
    }

    override fun close() {
        runCatching { recognizer.close() }
    }

    companion object {
        const val BACKEND_LABEL = "ML Kit OCR"

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val HYPHEN_WRAP_REGEX = Regex("([\\p{L}])-\\s+([\\p{L}])")
        private val HAS_ALNUM_REGEX = Regex("[\\p{L}\\p{N}]")

        fun formatForSpeech(visionText: Text): String {
            if (visionText.textBlocks.isEmpty()) return ""

            val sortedBlocks = visionText.textBlocks.sortedWith(
                compareBy<Text.TextBlock>(
                    { it.boundingBox?.top ?: Int.MAX_VALUE },
                    { it.boundingBox?.left ?: Int.MAX_VALUE },
                ),
            )

            val parts = mutableListOf<String>()
            for (block in sortedBlocks) {
                val rawBlock = block.lines
                    .map { it.text.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
                val dehyphenated = HYPHEN_WRAP_REGEX.replace(rawBlock, "$1$2")
                val normalized = WHITESPACE_REGEX.replace(dehyphenated, " ").trim()
                if (normalized.isEmpty()) continue
                if (!HAS_ALNUM_REGEX.containsMatchIn(normalized)) continue
                parts.add(normalized)
            }

            if (parts.isEmpty()) return ""

            val builder = StringBuilder()
            parts.forEachIndexed { index, part ->
                if (index > 0) {
                    val prevLast = builder.lastOrNull()
                    if (prevLast != null && prevLast !in setOf('.', '!', '?', ':', ';')) {
                        builder.append(". ")
                    } else {
                        builder.append(' ')
                    }
                }
                builder.append(part)
            }
            return builder.toString().trim()
        }
    }
}
