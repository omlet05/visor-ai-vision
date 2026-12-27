package com.visorapps.aivision.astra

import android.os.SystemClock
import com.macedonga.visor.kit.protocol.MotionSample
import com.visorapps.aivision.vision.CapturedYuvFrame
import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * Sensitivity presets for luminance Mean Absolute Difference (MAD) scene-change detection.
 * Values are on the 0..255 8-bit Y-plane luminance scale.
 */
enum class SceneSensitivity(
    val wireName: String,
    val madThreshold: Float,
) {
    LOW("low", 22f),
    MEDIUM("medium", 14f),
    HIGH("high", 9f);

    companion object {
        fun fromWireName(name: String?): SceneSensitivity =
            entries.firstOrNull { it.wireName.equals(name?.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

/**
 * Ultra-fast (< 2 ms), allocation-free hot-path scene-change and head-stability gate for
 * real-time smart-glasses vision.
 *
 * - Downsamples the NV21 Y-plane into reusable 16×16 luminance grids (`IntArray(256)`) and
 *   computes Mean Absolute Difference (MAD) against the last analyzed frame.
 * - Optionally ingests glasses gyroscope [MotionSample] updates to skip blurry frames during
 *   rapid head turns and trigger promptly once the wearer's gaze settles on a new direction.
 * - Synchronized for safe concurrent access between the MediaCodec decoder thread, the
 *   Visor motion coroutine, and live-vision lifecycle resets.
 */
class YuvSceneChangeDetector(
    private val movingThresholdRadPerSec: Float = DEFAULT_MOVING_THRESHOLD_RAD_PER_SEC,
    private val settledThresholdRadPerSec: Float = DEFAULT_SETTLED_THRESHOLD_RAD_PER_SEC,
    private val settleDurationMs: Long = DEFAULT_SETTLE_DURATION_MS,
    private val motionStaleTimeoutMs: Long = DEFAULT_MOTION_STALE_TIMEOUT_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {

    enum class TriggerReason {
        INITIAL,
        SCENE_CHANGED,
        HEAD_SETTLED,
        INTERVAL_TICK,
        SKIPPED_STATIC,
        SKIPPED_MOVING,
        SKIPPED_COOLDOWN,
    }

    data class Decision(
        val shouldAnalyze: Boolean,
        val reason: TriggerReason,
        val madScore: Float,
    )

    private val lock = Any()

    // Reusable 16x16 luma grids (zero per-frame array allocations).
    private val referenceGrid = IntArray(GRID_SIZE)
    private val currentGrid = IntArray(GRID_SIZE)

    private var hasReference: Boolean = false
    private var lastAnalyzedMs: Long = 0L

    // Head-motion state machine (driven by optional MotionSample gyroscope readings).
    private var hasMotionData: Boolean = false
    private var lastMotionReceivedMs: Long = NO_TIMESTAMP
    private var hasSensorTime: Boolean = false
    private var lastSensorTimeNs: Long = 0L
    private var isMovingFast: Boolean = false
    private var hadTurnSinceLastAnalysis: Boolean = false
    private var stillAccumulatedMs: Long = 0L
    private var stillSinceReceivedMs: Long = NO_TIMESTAMP
    private var headSettledPending: Boolean = false

    /**
     * Ingests an optional gyroscope [MotionSample] from the glasses (`rad/s`).
     * Uses sensor timestamp differences (`sample.time`, glasses monotonic ns) for accurate
     * settle duration tracking without mixing glasses and phone clock epochs.
     */
    fun onMotionSample(sample: MotionSample) {
        val gyro = sample.gyroscope ?: return
        val omega = sqrt(gyro.x * gyro.x + gyro.y * gyro.y + gyro.z * gyro.z)
        if (!omega.isFinite()) return

        val receivedAtMs = clockMs()
        synchronized(lock) {
            val dtMs = computeMotionDeltaMs(
                sensorTimeNs = sample.time,
                receivedAtMs = receivedAtMs,
            )

            hasMotionData = true
            lastMotionReceivedMs = receivedAtMs
            hasSensorTime = true
            lastSensorTimeNs = sample.time

            when {
                omega >= movingThresholdRadPerSec -> {
                    isMovingFast = true
                    hadTurnSinceLastAnalysis = true
                    stillAccumulatedMs = 0L
                    stillSinceReceivedMs = NO_TIMESTAMP
                    headSettledPending = false
                }

                omega < settledThresholdRadPerSec -> {
                    isMovingFast = false
                    if (stillSinceReceivedMs == NO_TIMESTAMP) {
                        stillSinceReceivedMs = receivedAtMs
                        stillAccumulatedMs = 0L
                    } else {
                        stillAccumulatedMs += dtMs
                    }
                    val wallStillMs = (receivedAtMs - stillSinceReceivedMs).coerceAtLeast(0L)
                    if (hadTurnSinceLastAnalysis && maxOf(stillAccumulatedMs, wallStillMs) >= settleDurationMs) {
                        headSettledPending = true
                    }
                }

                else -> {
                    // Intermediate deceleration band: neither fast blur nor fully settled.
                    isMovingFast = false
                    stillAccumulatedMs = 0L
                    stillSinceReceivedMs = NO_TIMESTAMP
                }
            }
        }
    }

    /**
     * Evaluates whether [frame] should trigger vision/OCR analysis right now.
     *
     * Does NOT mutate the reference frame; callers must invoke [markAnalyzed] once the frame
     * is actually accepted for analysis so busy/dropped frames never hide a real scene change.
     */
    fun evaluate(
        frame: CapturedYuvFrame,
        nowMs: Long,
        minIntervalMs: Long,
        smartGatingEnabled: Boolean = true,
        sensitivity: SceneSensitivity = SceneSensitivity.MEDIUM,
    ): Decision = synchronized(lock) {
        if (!computeLumaGrid(frame.nv21, frame.width, frame.height, currentGrid)) {
            return Decision(
                shouldAnalyze = false,
                reason = TriggerReason.SKIPPED_STATIC,
                madScore = 0f,
            )
        }
        evaluateCurrentGridLocked(
            nowMs = nowMs,
            minIntervalMs = minIntervalMs,
            smartGatingEnabled = smartGatingEnabled,
            sensitivity = sensitivity,
        )
    }

    /**
     * Zero-allocation hot-path evaluation directly over an [android.media.Image] Y-plane
     * [ByteBuffer] without copying NV21/chroma bytes for skipped frames.
     * Does not mutate [yBuffer]'s position or limit.
     */
    fun evaluateYPlane(
        yBuffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        cropLeft: Int,
        cropTop: Int,
        width: Int,
        height: Int,
        nowMs: Long,
        minIntervalMs: Long,
        smartGatingEnabled: Boolean = true,
        sensitivity: SceneSensitivity = SceneSensitivity.MEDIUM,
    ): Decision = synchronized(lock) {
        if (!computeLumaGridFromYPlane(yBuffer, rowStride, pixelStride, cropLeft, cropTop, width, height, currentGrid)) {
            return Decision(
                shouldAnalyze = false,
                reason = TriggerReason.SKIPPED_STATIC,
                madScore = 0f,
            )
        }
        evaluateCurrentGridLocked(
            nowMs = nowMs,
            minIntervalMs = minIntervalMs,
            smartGatingEnabled = smartGatingEnabled,
            sensitivity = sensitivity,
        )
    }

    private fun evaluateCurrentGridLocked(
        nowMs: Long,
        minIntervalMs: Long,
        smartGatingEnabled: Boolean,
        sensitivity: SceneSensitivity,
    ): Decision {
        if (!hasReference) {
            return Decision(
                shouldAnalyze = true,
                reason = TriggerReason.INITIAL,
                madScore = 0f,
            )
        }

        val mad = computeMad(currentGrid, referenceGrid)
        val effectiveMinInterval = minIntervalMs.coerceAtLeast(0L)
        val elapsedSinceLast = nowMs - lastAnalyzedMs
        val inCooldown = elapsedSinceLast in 0L until effectiveMinInterval

        if (!smartGatingEnabled) {
            return if (inCooldown) {
                Decision(
                    shouldAnalyze = false,
                    reason = TriggerReason.SKIPPED_COOLDOWN,
                    madScore = mad,
                )
            } else {
                Decision(
                    shouldAnalyze = true,
                    reason = TriggerReason.INTERVAL_TICK,
                    madScore = mad,
                )
            }
        }

        if (inCooldown) {
            return Decision(
                shouldAnalyze = false,
                reason = TriggerReason.SKIPPED_COOLDOWN,
                madScore = mad,
            )
        }

        val nowPhoneMs = clockMs()
        val motionFresh = hasMotionData && (nowPhoneMs - lastMotionReceivedMs) in 0L..motionStaleTimeoutMs
        if (motionFresh) {
            if (isMovingFast) {
                return Decision(
                    shouldAnalyze = false,
                    reason = TriggerReason.SKIPPED_MOVING,
                    madScore = mad,
                )
            }

            if (!headSettledPending &&
                hadTurnSinceLastAnalysis &&
                stillSinceReceivedMs != NO_TIMESTAMP &&
                (nowPhoneMs - stillSinceReceivedMs) >= settleDurationMs
            ) {
                headSettledPending = true
            }

            if (headSettledPending) {
                return Decision(
                    shouldAnalyze = true,
                    reason = TriggerReason.HEAD_SETTLED,
                    madScore = mad,
                )
            }
        }

        return if (mad >= sensitivity.madThreshold) {
            Decision(
                shouldAnalyze = true,
                reason = TriggerReason.SCENE_CHANGED,
                madScore = mad,
            )
        } else {
            Decision(
                shouldAnalyze = false,
                reason = TriggerReason.SKIPPED_STATIC,
                madScore = mad,
            )
        }
    }

    /**
     * Records [frame] as the new reference baseline at [nowMs] and clears any pending
     * post-turn head-settled trigger.
     */
    fun markAnalyzed(frame: CapturedYuvFrame, nowMs: Long) {
        synchronized(lock) {
            if (computeLumaGrid(frame.nv21, frame.width, frame.height, referenceGrid)) {
                hasReference = true
                lastAnalyzedMs = nowMs
                hadTurnSinceLastAnalysis = false
                headSettledPending = false
            }
        }
    }

    /** Clears all cached frame grids and head-motion state (call when starting/stopping live mode). */
    fun reset() {
        synchronized(lock) {
            referenceGrid.fill(0)
            currentGrid.fill(0)
            hasReference = false
            lastAnalyzedMs = 0L
            hasMotionData = false
            lastMotionReceivedMs = NO_TIMESTAMP
            hasSensorTime = false
            lastSensorTimeNs = 0L
            isMovingFast = false
            hadTurnSinceLastAnalysis = false
            stillAccumulatedMs = 0L
            stillSinceReceivedMs = NO_TIMESTAMP
            headSettledPending = false
        }
    }

    private fun computeMotionDeltaMs(sensorTimeNs: Long, receivedAtMs: Long): Long {
        if (!hasMotionData) return 0L
        if (hasSensorTime && sensorTimeNs > lastSensorTimeNs) {
            val sensorDeltaMs = (sensorTimeNs - lastSensorTimeNs) / NANOS_PER_MS
            if (sensorDeltaMs in 1L..MAX_REASONABLE_MOTION_GAP_MS) {
                return sensorDeltaMs
            }
        }
        return (receivedAtMs - lastMotionReceivedMs).coerceIn(0L, MAX_FALLBACK_MOTION_STEP_MS)
    }

    private fun computeLumaGrid(
        nv21: ByteArray,
        width: Int,
        height: Int,
        out: IntArray,
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val yPlaneSize = width.toLong() * height.toLong()
        if (yPlaneSize <= 0L || nv21.size.toLong() < yPlaneSize) return false

        var gridIdx = 0
        for (gy in 0 until GRID_DIM) {
            val yStart = (gy * height) / GRID_DIM
            val yRawEnd = ((gy + 1) * height) / GRID_DIM
            val yEnd = if (yRawEnd > yStart) yRawEnd else (yStart + 1).coerceAtMost(height)
            val yStep = ((yEnd - yStart) / SUBSAMPLES_PER_AXIS).coerceAtLeast(1)

            for (gx in 0 until GRID_DIM) {
                val xStart = (gx * width) / GRID_DIM
                val xRawEnd = ((gx + 1) * width) / GRID_DIM
                val xEnd = if (xRawEnd > xStart) xRawEnd else (xStart + 1).coerceAtMost(width)
                val xStep = ((xEnd - xStart) / SUBSAMPLES_PER_AXIS).coerceAtLeast(1)

                var sum = 0
                var count = 0
                var y = yStart
                while (y < yEnd) {
                    val rowOffset = y * width
                    var x = xStart
                    while (x < xEnd) {
                        sum += nv21[rowOffset + x].toInt() and 0xFF
                        count++
                        x += xStep
                    }
                    y += yStep
                }
                out[gridIdx++] = if (count > 0) sum / count else 0
            }
        }
        return true
    }

    private fun computeLumaGridFromYPlane(
        yBuffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        cropLeft: Int,
        cropTop: Int,
        width: Int,
        height: Int,
        out: IntArray,
    ): Boolean {
        if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0 || cropLeft < 0 || cropTop < 0) {
            return false
        }
        val limit = yBuffer.limit()
        if (limit <= 0) return false

        var gridIdx = 0
        for (gy in 0 until GRID_DIM) {
            val yStart = (gy * height) / GRID_DIM
            val yRawEnd = ((gy + 1) * height) / GRID_DIM
            val yEnd = if (yRawEnd > yStart) yRawEnd else (yStart + 1).coerceAtMost(height)
            val yStep = ((yEnd - yStart) / SUBSAMPLES_PER_AXIS).coerceAtLeast(1)

            for (gx in 0 until GRID_DIM) {
                val xStart = (gx * width) / GRID_DIM
                val xRawEnd = ((gx + 1) * width) / GRID_DIM
                val xEnd = if (xRawEnd > xStart) xRawEnd else (xStart + 1).coerceAtMost(width)
                val xStep = ((xEnd - xStart) / SUBSAMPLES_PER_AXIS).coerceAtLeast(1)

                var sum = 0
                var count = 0
                var y = yStart
                while (y < yEnd) {
                    val rowOffset = (cropTop + y) * rowStride + cropLeft * pixelStride
                    var x = xStart
                    while (x < xEnd) {
                        val idx = rowOffset + x * pixelStride
                        if (idx in 0 until limit) {
                            sum += yBuffer.get(idx).toInt() and 0xFF
                            count++
                        }
                        x += xStep
                    }
                    y += yStep
                }
                out[gridIdx++] = if (count > 0) sum / count else 0
            }
        }
        return true
    }

    private fun computeMad(a: IntArray, b: IntArray): Float {
        var sumDiff = 0
        for (i in 0 until GRID_SIZE) {
            val diff = a[i] - b[i]
            sumDiff += if (diff >= 0) diff else -diff
        }
        return sumDiff.toFloat() / GRID_SIZE.toFloat()
    }

    companion object {
        const val GRID_DIM: Int = 16
        const val GRID_SIZE: Int = GRID_DIM * GRID_DIM
        private const val SUBSAMPLES_PER_AXIS: Int = 4

        const val DEFAULT_MOVING_THRESHOLD_RAD_PER_SEC: Float = 0.65f
        const val DEFAULT_SETTLED_THRESHOLD_RAD_PER_SEC: Float = 0.25f
        const val DEFAULT_SETTLE_DURATION_MS: Long = 450L
        const val DEFAULT_MOTION_STALE_TIMEOUT_MS: Long = 1_500L

        private const val NO_TIMESTAMP: Long = -1L
        private const val NANOS_PER_MS: Long = 1_000_000L
        private const val MAX_REASONABLE_MOTION_GAP_MS: Long = 5_000L
        private const val MAX_FALLBACK_MOTION_STEP_MS: Long = 500L
    }
}
