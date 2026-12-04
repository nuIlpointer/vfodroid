package com.bandscope.sdr.usb

/**
 * Fallback tuner abstractions for legacy RTL2832U dongles (E4000 / FC0012 / FC0013).
 */
interface TunerDriver {
    val name: String
    val ifFreqHz: Long
    val supportsGainTable: Boolean
    val gainStepsDb: List<Double>
    fun init(): Boolean
    fun setFrequency(freqHz: Long): Boolean
    fun setGain(manual: Boolean, gainDb: Double): Boolean
    fun setBandwidth(bwHz: Int): Boolean
    fun updateXtal(corrected28m8Hz: Long) {}
    fun exit() {}
}

class R82xxTunerAdapter(
    override val name: String,
    private val inner: R82xxTuner,
) : TunerDriver {
    override val ifFreqHz: Long
        get() = inner.ifFreqHz
    override val supportsGainTable: Boolean = true
    override val gainStepsDb: List<Double> = R82xxMath.GAIN_STEPS_TENTH_DB.map { it / 10.0 }

    override fun init(): Boolean = inner.init()
    override fun setFrequency(freqHz: Long): Boolean = inner.setFrequency(freqHz)
    override fun setGain(manual: Boolean, gainDb: Double): Boolean = inner.setGain(manual, gainDb)
    override fun setBandwidth(bwHz: Int): Boolean {
        inner.setBandwidth(bwHz)
        return true
    }
    override fun updateXtal(corrected28m8Hz: Long) = inner.updateXtal(corrected28m8Hz)
    override fun exit() = inner.exit()
}

class LegacyZeroIfTuner(
    override val name: String,
    private val i2cAddr: Int,
    private val xtalHz: Long = 28_800_000L,
    private val i2cWrite: (addr: Int, data: ByteArray) -> Boolean,
) : TunerDriver {
    override val ifFreqHz: Long = 0L
    override val supportsGainTable: Boolean = true
    override val gainStepsDb: List<Double> = listOf(0.0, 5.0, 10.0, 15.0, 20.0, 25.0, 30.0, 35.0, 40.0)

    override fun init(): Boolean {
        return when (name) {
            "E4000" -> {
                i2cWrite(i2cAddr, byteArrayOf(0x00, 0x01))
                i2cWrite(i2cAddr, byteArrayOf(0x07, 0x01))
                i2cWrite(i2cAddr, byteArrayOf(0x09, 0x00))
                true
            }
            else -> {
                // FC0012 / FC0013 zero-IF baseline init
                i2cWrite(i2cAddr, byteArrayOf(0x01, 0x05))
                i2cWrite(i2cAddr, byteArrayOf(0x02, 0x10))
                true
            }
        }
    }

    override fun setFrequency(freqHz: Long): Boolean {
        if (name == "E4000") {
            val z = ((freqHz.toDouble() / xtalHz) * 65536.0).toLong()
            val y = ((z ushr 16) and 0xff).toByte()
            val x = (z and 0xff).toByte()
            val k = ((z ushr 8) and 0xff).toByte()
            i2cWrite(i2cAddr, byteArrayOf(0x09, y))
            i2cWrite(i2cAddr, byteArrayOf(0x0a, k))
            i2cWrite(i2cAddr, byteArrayOf(0x0b, x))
            return true
        }
        // FC0012 / FC0013 PLL divider
        val div = (freqHz / xtalHz).coerceIn(1L, 255L).toByte()
        return i2cWrite(i2cAddr, byteArrayOf(0x01, div))
    }

    override fun setGain(manual: Boolean, gainDb: Double): Boolean {
        return if (name == "E4000") {
            val reg = if (manual) (gainDb / 3.0).toInt().coerceIn(0, 15) else 0x15
            i2cWrite(i2cAddr, byteArrayOf(0x14, reg.toByte()))
        } else {
            val reg = if (manual) (gainDb / 4.0).toInt().coerceIn(0, 15) else 0x00
            i2cWrite(i2cAddr, byteArrayOf(0x0d, reg.toByte()))
        }
    }

    override fun setBandwidth(bwHz: Int): Boolean = true
}
