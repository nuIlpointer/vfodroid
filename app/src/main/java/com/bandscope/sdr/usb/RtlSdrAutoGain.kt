package com.bandscope.sdr.usb

/**
 * Software AGC for RTL-SDR CU8 streams ported from `soltia48/jr-conventional-line-radio-receiver`.
 * Disables R820T2 hardware wideband TV AGC and runs manual gain starting at maximum, stepping
 * down cleanly whenever 8-bit ADC clipping (0x00 / 0xFF) is detected.
 */
class RtlSdrAutoGain(
    private val gainCount: Int,
    sampleRate: Int,
) {
    private var sampleRate: Int = sampleRate.coerceAtLeast(1)
    private var index: Int = (gainCount - 1).coerceAtLeast(0)
    private var settle: Long = 131_072L + this.sampleRate / 5L
    private var holdoff: Long = settle
    private var window: Long = (this.sampleRate / 20L).coerceAtLeast(1L)
    private var seen: Long = 0L
    private var clipped: Long = 0L
    private var strikes: Int = 0

    fun currentIndex(): Int = index

    fun reset(newSampleRate: Int = sampleRate) {
        sampleRate = newSampleRate.coerceAtLeast(1)
        index = (gainCount - 1).coerceAtLeast(0)
        settle = 131_072L + sampleRate / 5L
        holdoff = settle
        window = (sampleRate / 20L).coerceAtLeast(1L)
        seen = 0L
        clipped = 0L
        strikes = 0
    }

    fun observe(bytes: ByteArray, length: Int = bytes.size): Int? {
        val safeLen = length.coerceIn(0, bytes.size) and 1.inv()
        var samples = (safeLen / 2).toLong()
        var start = 0
        if (holdoff > 0L) {
            val skip = minOf(holdoff, samples)
            holdoff -= skip
            samples -= skip
            start = skip.toInt() * 2
        }
        if (samples == 0L || index == 0) {
            return null
        }

        seen += samples
        for (i in start until safeLen) {
            val v = bytes[i].toInt() and 0xFF
            if (v == 0 || v == 255) {
                clipped++
            }
        }
        if (seen < window) {
            return null
        }

        // Evaluate in basis points (0.01% = 1 bp) so brief 0.05%-0.09% ADC saturation
        // bursts trigger gain backoff before corrupting voice frames.
        val rateBps = clipped * 10_000L / seen
        seen = 0L
        clipped = 0L
        val step = when (rateBps) {
            0L -> {
                strikes = 0
                return null
            }
            in 1L..4L -> {
                strikes += 1
                if (strikes < 12) {
                    return null
                }
                1
            }
            in 5L..99L -> {
                strikes += 2
                if (strikes < 10) {
                    return null
                }
                1
            }
            in 100L..399L -> 2
            else -> 3
        }
        strikes = 0
        index = (index - step).coerceAtLeast(0)
        holdoff = settle
        return index
    }
}
