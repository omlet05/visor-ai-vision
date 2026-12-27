package com.visorapps.aivision.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmResamplerTest {

    @Test
    fun sixteenKilohertzMonoPassesThrough() {
        val samples = shortArrayOf(0, 1, -1, 1234, -1234, Short.MAX_VALUE, Short.MIN_VALUE)
        val resampler = PcmResampler()

        assertArrayEquals(samples, resampler.resampleToMonoShorts(samples, 16_000, 1))
        assertArrayEquals(
            PcmResampler.shortsToLe16Bytes(samples),
            resampler.resampleToPcm16kBytes(samples, 16_000, 1),
        )
    }

    @Test
    fun fortyEightKilohertzDownsamplesToSixteenKilohertz() {
        val input = ShortArray(48_000) { (it % 2_000 - 1_000).toShort() }

        val output = PcmResampler().resampleToMonoShorts(input, 48_000, 1)

        assertEquals(16_000, output.size)
        for (index in output.indices) {
            val srcPos = index * 3
            val posInCycle = srcPos % 2_000
            // Away from the sawtooth wrap discontinuity, the symmetric 5-tap anti-aliasing filter preserves linear ramps exactly.
            if (posInCycle in 2..1_997) {
                assertEquals("sample at output index $index", input[srcPos], output[index])
            }
        }
    }

    @Test
    fun fortyEightKilohertzAntiAliasingAttenuatesNyquistNoise() {
        // 24 kHz alternating square/Nyquist energy at 48 kHz should be strongly attenuated before 16 kHz decimation.
        val input = ShortArray(4_800) { i -> if (i % 2 == 0) 10_000 else -10_000 }

        val output = PcmResampler().resampleToMonoShorts(input, 48_000, 1)

        assertEquals(1_600, output.size)
        val interiorMax = output.slice(4 until output.size - 4).maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("Expected Nyquist noise to be attenuated, got peak $interiorMax", interiorMax < 100)
    }

    @Test
    fun twentyFourKilohertzDownsamplesToSixteenKilohertz() {
        val input = ShortArray(24_000) { 1_200 }

        val output = PcmResampler().resampleToMonoShorts(input, 24_000, 1)

        assertEquals(16_000, output.size)
        assertTrue(output.all { it == 1_200.toShort() })
    }

    @Test
    fun stereoIsDownmixedToMonoBeforeResampling() {
        val stereo = shortArrayOf(1_000, 3_000, -2_000, 2_000, 300, 100)

        val mono = PcmResampler().resampleToMonoShorts(stereo, 16_000, 2)

        assertArrayEquals(shortArrayOf(2_000, 0, 200), mono)
    }

    @Test
    fun pcmBytesAreLittleEndian() {
        val bytes = PcmResampler.shortsToLe16Bytes(shortArrayOf(0x1234, -2))

        assertArrayEquals(byteArrayOf(0x34, 0x12, 0xFE.toByte(), 0xFF.toByte()), bytes)
    }
}
