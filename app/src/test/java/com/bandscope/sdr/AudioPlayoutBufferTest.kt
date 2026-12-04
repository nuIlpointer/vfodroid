package com.bandscope.sdr

import com.bandscope.sdr.service.AudioPlayoutBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPlayoutBufferTest {
    @Test
    fun idleOutputsContinuousSilence() {
        val buf = AudioPlayoutBuffer()
        val out = ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES) { 123 }
        buf.fillFrame(out)
        assertArrayEquals(ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES), out)
        assertEquals(0, buf.bufferedSamples())
    }

    @Test
    fun twoJrFramesArriveFortyMsApartAndPlayWithoutUnderrunGaps() {
        val buf = AudioPlayoutBuffer()
        val frame1 = ShortArray(1920) { 10_000 }
        val frame2 = ShortArray(1920) { 12_000 }
        val frame3 = ShortArray(1920) { 11_000 }
        val out = ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES)

        buf.push(frame1, frame1.size)
        repeat(4) {
            buf.fillFrame(out)
            assertArrayEquals(ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES), out)
        }
        buf.push(frame2, frame2.size)
        repeat(4) {
            buf.fillFrame(out)
            assertArrayEquals(ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES), out)
        }

        // Third 40 ms burst arrives -> count reaches 5760 >= PRIME_TARGET -> starts playing cleanly
        buf.push(frame3, frame3.size)
        var nonZeroSamples = 0
        repeat(12) { tick ->
            buf.fillFrame(out)
            val tail = out[AudioPlayoutBuffer.FRAME_SAMPLES - 1].toInt()
            assertTrue("tick $tick unexpectedly silent at tail ($tail)", tail >= 9_000)
            nonZeroSamples += out.count { it.toInt() > 0 }
        }
        assertEquals(0, buf.bufferedSamples())
        assertEquals(5760, nonZeroSamples)
    }

    @Test
    fun jitteryUsbAndJrdCadencePlaysContinuouslyWithZeroUnderruns() {
        val buf = AudioPlayoutBuffer()
        val rng = java.util.Random(42L)
        val usbPeriodMs = 8192.0 / 240_000.0 * 1000.0
        val arrivals = mutableListOf<Double>()
        var tFrame = 40.0
        while (tFrame < 2_000.0) {
            val blockIdx = (tFrame / usbPeriodMs).toInt() + 1
            val tArrive = blockIdx * usbPeriodMs + rng.nextDouble() * 80.0
            arrivals.add(tArrive)
            tFrame += 40.0
        }
        arrivals.sort()

        val burst = ShortArray(1920) { 9_000 }
        val out = ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES)
        var arrIdx = 0
        var started = false
        var silentAfterStart = 0
        for (tick in 0 until 200) {
            val nowMs = tick * 10.0
            while (arrIdx < arrivals.size && arrivals[arrIdx] <= nowMs) {
                buf.push(burst, burst.size)
                arrIdx++
            }
            buf.fillFrame(out)
            val anyNonZero = out.any { it.toInt() != 0 }
            if (anyNonZero) {
                started = true
            } else if (started && tick < 185) {
                silentAfterStart++
            }
        }
        assertTrue("expected playback to start cleanly", started)
        assertEquals("expected zero silent underrun ticks under 80 ms jitter", 0, silentAfterStart)
    }

    @Test
    fun isolatedSingleBurstPlaysAfterMaxPrimeWaitFrames() {
        val buf = AudioPlayoutBuffer()
        val single = ShortArray(1920) { 8_000 }
        val out = ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES)

        buf.push(single, single.size)
        repeat(AudioPlayoutBuffer.MAX_PRIME_WAIT_FRAMES) {
            buf.fillFrame(out)
            assertArrayEquals(ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES), out)
        }

        var playedCount = 0
        repeat(4) {
            buf.fillFrame(out)
            assertTrue("expected non-zero tail after prime wait", out.last().toInt() > 7_000)
            playedCount += out.count { it.toInt() > 0 }
        }
        assertEquals(1920, playedCount)
        assertEquals(0, buf.bufferedSamples())
    }

    @Test
    fun overflowTrimsOldestSamplesToBoundedTarget() {
        val buf = AudioPlayoutBuffer()
        val big = ShortArray(80_000) { i -> (i % 1000).toShort() }
        buf.push(big, big.size)
        assertEquals(AudioPlayoutBuffer.OVERFLOW_TRIM_TO, buf.bufferedSamples())
    }

    @Test
    fun largeCallStartBurstIsPreservedWithoutDropping() {
        val buf = AudioPlayoutBuffer()
        val burst = ShortArray(24_000) { i -> ((i % 200) - 100).toShort() }
        buf.push(burst, burst.size)
        assertEquals(24_000, buf.bufferedSamples())
    }
}
