package com.bandscope.sdr.service

/**
 * Circular PCM jitter buffer that paces bursts from JNI (e.g. 40 ms JR-D voice frames or continuous
 * analog demod output) into steady 10 ms frames with continuous silence when idle so AudioTrack HAL
 * never stalls on Android 10+.
 */
internal class AudioPlayoutBuffer {
    companion object {
        const val FRAME_SAMPLES = 480 // 10 ms @ 48 kHz mono
        const val CAPACITY = 96_000 // 2.0 sec
        const val PRIME_TARGET = 5_760 // 120 ms (3 JR-D frames, safely covers 68.3 ms beat + jitter)
        const val MAX_PRIME_WAIT_FRAMES = 12 // 120 ms max wait for single isolated burst
        const val OVERFLOW_HIGH = 72_000 // 1.5 sec
        const val OVERFLOW_TRIM_TO = 24_000 // 500 ms
        const val FADE_SAMPLES = 96 // 2 ms ramp
    }

    private val ring = ShortArray(CAPACITY)
    private var head = 0
    private var count = 0
    private var playing = false
    private var primeWaitFrames = 0
    private var fadeInRemaining = 0
    private var lastSample = 0

    fun bufferedSamples(): Int = count

    fun reset() {
        head = 0
        count = 0
        playing = false
        primeWaitFrames = 0
        fadeInRemaining = 0
        lastSample = 0
    }

    fun push(samples: ShortArray, sampleCount: Int = samples.size) {
        val n = sampleCount.coerceIn(0, samples.size)
        if (n == 0) return

        if (n >= CAPACITY) {
            val start = n - CAPACITY
            System.arraycopy(samples, start, ring, 0, CAPACITY)
            head = 0
            count = CAPACITY
        } else {
            val overflow = count + n - CAPACITY
            if (overflow > 0) {
                head = (head + overflow) % CAPACITY
                count -= overflow
            }
            val writePos = (head + count) % CAPACITY
            val firstPart = (CAPACITY - writePos).coerceAtMost(n)
            System.arraycopy(samples, 0, ring, writePos, firstPart)
            if (firstPart < n) {
                System.arraycopy(samples, firstPart, ring, 0, n - firstPart)
            }
            count += n
        }

        if (count > OVERFLOW_HIGH) {
            val trim = count - OVERFLOW_TRIM_TO
            head = (head + trim) % CAPACITY
            count = OVERFLOW_TRIM_TO
        }
    }

    fun fillFrame(out: ShortArray) {
        if (out.isEmpty()) return

        if (!playing) {
            val ready = count >= PRIME_TARGET || (count > 0 && primeWaitFrames >= MAX_PRIME_WAIT_FRAMES)
            if (ready) {
                playing = true
                primeWaitFrames = 0
                fadeInRemaining = FADE_SAMPLES
            } else {
                primeWaitFrames = if (count > 0) primeWaitFrames + 1 else 0
                out.fill(0)
                return
            }
        }

        var outIdx = 0
        while (outIdx < out.size && count > 0) {
            var s = ring[head].toInt()
            head = (head + 1) % CAPACITY
            count--
            if (fadeInRemaining > 0) {
                val step = FADE_SAMPLES - fadeInRemaining + 1
                s = (s * step) / FADE_SAMPLES
                fadeInRemaining--
            }
            out[outIdx++] = s.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            lastSample = s
        }

        if (outIdx < out.size) {
            val fadeLen = minOf(FADE_SAMPLES, out.size - outIdx)
            if (lastSample != 0 && fadeLen > 0) {
                for (k in 0 until fadeLen) {
                    val scaled = (lastSample * (fadeLen - 1 - k)) / fadeLen
                    out[outIdx++] =
                        scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            while (outIdx < out.size) {
                out[outIdx++] = 0
            }
            lastSample = 0
            playing = false
            primeWaitFrames = 0
            fadeInRemaining = 0
        }
    }
}
