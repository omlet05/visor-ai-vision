package com.visorapps.aivision.astra

import com.macedonga.visor.kit.protocol.MotionSample
import com.macedonga.visor.kit.protocol.Vector3
import com.visorapps.aivision.vision.CapturedYuvFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class YuvSceneChangeDetectorTest {

    @Test
    fun initialFrameTriggersAndIdenticalFrameIsSkipped() {
        val detector = YuvSceneChangeDetector(clockMs = { 0L })
        val frame = frame(luma = 40)

        val initial = detector.evaluate(frame, nowMs = 0L, minIntervalMs = 0L)
        detector.markAnalyzed(frame, nowMs = 0L)
        val identical = detector.evaluate(frame, nowMs = 1_000L, minIntervalMs = 0L)

        assertTrue(initial.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.INITIAL, initial.reason)
        assertFalse(identical.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.SKIPPED_STATIC, identical.reason)
        assertEquals(0f, identical.madScore, 0f)
    }

    @Test
    fun majorLuminanceChangeTriggersSceneChanged() {
        val detector = YuvSceneChangeDetector(clockMs = { 0L })
        detector.evaluate(frame(40), nowMs = 0L, minIntervalMs = 0L)
        detector.markAnalyzed(frame(40), nowMs = 0L)

        val decision = detector.evaluate(frame(200), nowMs = 1_000L, minIntervalMs = 0L)

        assertTrue(decision.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.SCENE_CHANGED, decision.reason)
        assertEquals(160f, decision.madScore, 0.001f)
    }

    @Test
    fun sensitivityThresholdsControlSceneChanges() {
        assertEquals(
            YuvSceneChangeDetector.TriggerReason.SKIPPED_STATIC,
            decisionForDelta(delta = 20, sensitivity = SceneSensitivity.LOW).reason,
        )
        assertEquals(
            YuvSceneChangeDetector.TriggerReason.SCENE_CHANGED,
            decisionForDelta(delta = 20, sensitivity = SceneSensitivity.MEDIUM).reason,
        )
        assertEquals(
            YuvSceneChangeDetector.TriggerReason.SCENE_CHANGED,
            decisionForDelta(delta = 20, sensitivity = SceneSensitivity.HIGH).reason,
        )
        assertEquals(
            YuvSceneChangeDetector.TriggerReason.SCENE_CHANGED,
            decisionForDelta(delta = 12, sensitivity = SceneSensitivity.HIGH).reason,
        )
        assertEquals(
            YuvSceneChangeDetector.TriggerReason.SKIPPED_STATIC,
            decisionForDelta(delta = 12, sensitivity = SceneSensitivity.MEDIUM).reason,
        )
    }

    @Test
    fun rapidMotionIsSkippedAndSettledHeadTriggersAnalysis() {
        var phoneNowMs = 1_000L
        val detector = YuvSceneChangeDetector(
            settleDurationMs = 100L,
            motionStaleTimeoutMs = 1_000L,
            clockMs = { phoneNowMs },
        )
        val frame = frame(luma = 80)
        detector.evaluate(frame, nowMs = 0L, minIntervalMs = 0L)
        detector.markAnalyzed(frame, nowMs = 0L)

        detector.onMotionSample(motionSample(timeNs = 0L, angularSpeed = 1.0f))
        val moving = detector.evaluate(frame, nowMs = 1_000L, minIntervalMs = 0L)
        assertFalse(moving.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.SKIPPED_MOVING, moving.reason)

        phoneNowMs = 1_100L
        detector.onMotionSample(motionSample(timeNs = 100_000_000L, angularSpeed = 0.1f))
        phoneNowMs = 1_200L
        detector.onMotionSample(motionSample(timeNs = 200_000_000L, angularSpeed = 0.1f))
        val settled = detector.evaluate(frame, nowMs = 1_200L, minIntervalMs = 0L)

        assertTrue(settled.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.HEAD_SETTLED, settled.reason)
    }

    @Test
    fun periodicHeartbeatTriggersWhenSmartGatingIsDisabled() {
        val detector = YuvSceneChangeDetector(clockMs = { 0L })
        val frame = frame(luma = 80)
        detector.evaluate(frame, nowMs = 0L, minIntervalMs = 0L)
        detector.markAnalyzed(frame, nowMs = 0L)

        val decision = detector.evaluate(
            frame,
            nowMs = 1_000L,
            minIntervalMs = 500L,
            smartGatingEnabled = false,
        )

        assertTrue(decision.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.INTERVAL_TICK, decision.reason)
    }

    @Test
    fun evaluateYPlaneMatchesEvaluateWithoutAllocatingNv21() {
        val detector = YuvSceneChangeDetector(clockMs = { 0L })
        val baseline = frame(luma = 40)
        detector.evaluate(baseline, nowMs = 0L, minIntervalMs = 0L)
        detector.markAnalyzed(baseline, nowMs = 0L)

        val sameY = ByteBuffer.wrap(ByteArray(16 * 16) { 40.toByte() })
        val staticDecision = detector.evaluateYPlane(
            yBuffer = sameY,
            rowStride = 16,
            pixelStride = 1,
            cropLeft = 0,
            cropTop = 0,
            width = 16,
            height = 16,
            nowMs = 1_000L,
            minIntervalMs = 0L,
        )
        assertFalse(staticDecision.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.SKIPPED_STATIC, staticDecision.reason)

        val changedY = ByteBuffer.wrap(ByteArray(16 * 16) { 200.toByte() })
        val changedDecision = detector.evaluateYPlane(
            yBuffer = changedY,
            rowStride = 16,
            pixelStride = 1,
            cropLeft = 0,
            cropTop = 0,
            width = 16,
            height = 16,
            nowMs = 1_000L,
            minIntervalMs = 0L,
        )
        assertTrue(changedDecision.shouldAnalyze)
        assertEquals(YuvSceneChangeDetector.TriggerReason.SCENE_CHANGED, changedDecision.reason)
        assertEquals(160f, changedDecision.madScore, 0.001f)
    }

    private fun decisionForDelta(delta: Int, sensitivity: SceneSensitivity): YuvSceneChangeDetector.Decision {
        val detector = YuvSceneChangeDetector(clockMs = { 0L })
        detector.evaluate(frame(50), nowMs = 0L, minIntervalMs = 0L)
        detector.markAnalyzed(frame(50), nowMs = 0L)
        return detector.evaluate(
            frame(50 + delta),
            nowMs = 1_000L,
            minIntervalMs = 0L,
            sensitivity = sensitivity,
        )
    }

    private fun frame(luma: Int): CapturedYuvFrame {
        val ySize = 16 * 16
        val nv21 = ByteArray(ySize * 3 / 2)
        for (index in 0 until ySize) nv21[index] = luma.toByte()
        for (index in ySize until nv21.size) nv21[index] = 128.toByte()
        return CapturedYuvFrame(nv21, width = 16, height = 16)
    }

    @OptIn(com.macedonga.visor.kit.protocol.KitInternal::class)
    private fun motionSample(timeNs: Long, angularSpeed: Float): MotionSample =
        MotionSample(
            time = timeNs,
            gyroscope = Vector3(angularSpeed, 0f, 0f),
        )
}
