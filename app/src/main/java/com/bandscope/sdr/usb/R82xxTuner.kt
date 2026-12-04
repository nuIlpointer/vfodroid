package com.bandscope.sdr.usb

import kotlin.math.roundToInt

/**
 * Rafael Micro R820T / R820T2 / R828D tuner driver (register, IF filter & PLL math).
 * Matches osmocom/rtl-sdr tuner_r82xx register sequence and calibration flow.
 */
object R82xxMath {
    const val R820T_I2C_ADDR = 0x34
    const val R828D_I2C_ADDR = 0x74
    const val R82XX_CHECK_VAL = 0x69
    const val R82XX_IF_FREQ_HZ = 3_570_000L
    const val R828D_XTAL_HZ = 16_000_000L

    private const val FILT_HP_BW1 = 350_000
    private const val FILT_HP_BW2 = 380_000
    private val IF_LP_BW_TABLE = intArrayOf(
        1_700_000, 1_600_000, 1_550_000, 1_450_000, 1_200_000,
        900_000, 700_000, 550_000, 450_000, 350_000
    )

    // Standard R820T 29-step gain table in tenths of a dB (0.0 .. 49.6 dB)
    val GAIN_STEPS_TENTH_DB = intArrayOf(
        0, 9, 14, 27, 37, 77, 87, 125, 144, 157,
        166, 197, 207, 229, 254, 280, 297, 328, 338, 364,
        372, 386, 402, 421, 434, 439, 445, 480, 496
    )

    private val BIT_REV_LUT = intArrayOf(
        0x0, 0x8, 0x4, 0xc, 0x2, 0xa, 0x6, 0xe,
        0x1, 0x9, 0x5, 0xd, 0x3, 0xb, 0x7, 0xf
    )

    fun bitReverseByte(v: Int): Int {
        val lo = BIT_REV_LUT[v and 0x0F] shl 4
        val hi = BIT_REV_LUT[(v shr 4) and 0x0F]
        return lo or hi
    }

    data class PllParams(
        val mixDiv: Int,
        val divNum: Int,
        val nint: Int,
        val sdm: Int,
        val si: Int,
        val ni: Int,
    )

    data class BandwidthConfig(
        val reg0a: Int,
        val reg0b: Int,
        val intFreqHz: Long,
    )

    fun computePll(loFreqHz: Long, xtalFreqHz: Long, vcoPowerRef: Int = 2, vcoFineTune: Int = 2): PllParams {
        val freqKhz = (loFreqHz + 500L) / 1000L
        val vcoMinKhz = 1_770_000L
        val vcoMaxKhz = vcoMinKhz * 2L
        var mixDiv = 2
        var divNum = 0
        while (mixDiv <= 64) {
            val vcoKhz = freqKhz * mixDiv
            if (vcoKhz in vcoMinKhz until vcoMaxKhz) {
                var divBuf = mixDiv
                while (divBuf > 2) {
                    divBuf = divBuf ushr 1
                    divNum++
                }
                break
            }
            mixDiv *= 2
        }
        if (vcoFineTune > vcoPowerRef) {
            divNum = (divNum - 1).coerceAtLeast(0)
        } else if (vcoFineTune < vcoPowerRef) {
            divNum = (divNum + 1).coerceAtMost(7)
        }

        val vcoFreq = loFreqHz * mixDiv.toLong()
        val vcoDiv = (xtalFreqHz + 65536L * vcoFreq) / (2L * xtalFreqHz)
        val nint = (vcoDiv / 65536L).toInt()
        val sdm = (vcoDiv % 65536L).toInt()

        val ni = ((nint - 13) / 4).coerceIn(0, 63)
        val si = (nint - 4 * ni - 13).coerceIn(0, 3)
        return PllParams(
            mixDiv = mixDiv,
            divNum = divNum,
            nint = nint,
            sdm = sdm,
            si = si,
            ni = ni,
        )
    }

    fun computeBandwidthConfig(bwInputHz: Int): BandwidthConfig {
        var bw = bwInputHz
        var reg0a: Int
        var reg0b: Int
        var intFreq: Int
        if (bw > 7_000_000) {
            reg0a = 0x10
            reg0b = 0x0b
            intFreq = 4_570_000
        } else if (bw > 6_000_000) {
            reg0a = 0x10
            reg0b = 0x2a
            intFreq = 4_570_000
        } else if (bw > IF_LP_BW_TABLE[0] + FILT_HP_BW1 + FILT_HP_BW2) {
            reg0a = 0x10
            reg0b = 0x6b
            intFreq = 3_570_000
        } else {
            reg0a = 0x00
            reg0b = 0x80
            intFreq = 2_300_000
            var realBw = 0
            if (bw > IF_LP_BW_TABLE[0] + FILT_HP_BW1) {
                bw -= FILT_HP_BW2
                intFreq += FILT_HP_BW2
                realBw += FILT_HP_BW2
            } else {
                reg0b = reg0b or 0x20
            }
            if (bw > IF_LP_BW_TABLE[0]) {
                bw -= FILT_HP_BW1
                intFreq += FILT_HP_BW1
                realBw += FILT_HP_BW1
            } else {
                reg0b = reg0b or 0x40
            }
            var idx = 0
            while (idx < IF_LP_BW_TABLE.size) {
                if (bw > IF_LP_BW_TABLE[idx]) break
                idx++
            }
            idx = (idx - 1).coerceIn(0, IF_LP_BW_TABLE.lastIndex)
            reg0b = reg0b or (15 - idx)
            realBw += IF_LP_BW_TABLE[idx]
            intFreq -= realBw / 2
        }
        return BandwidthConfig(reg0a, reg0b, intFreq.toLong())
    }

    fun nearestGainIndex(gainDb: Double): Int {
        val target = (gainDb * 10.0).roundToInt()
        var bestIdx = 0
        var bestDiff = Int.MAX_VALUE
        for (i in GAIN_STEPS_TENTH_DB.indices) {
            val d = kotlin.math.abs(GAIN_STEPS_TENTH_DB[i] - target)
            if (d < bestDiff) {
                bestDiff = d
                bestIdx = i
            }
        }
        return bestIdx
    }
}

private data class FreqRangeEntry(
    val freqMhz: Int,
    val openD: Int,
    val rfMuxPoly: Int,
    val tfC: Int,
)

class R82xxTuner(
    private val i2cAddr: Int,
    private val isR828d: Boolean,
    private val isBlogV4: Boolean,
    private val i2cWrite: (addr: Int, data: ByteArray) -> Boolean,
    private val i2cRead: (addr: Int, len: Int) -> ByteArray?,
    private val setGpio: (gpio: Int, high: Boolean) -> Unit,
) {
    private val regs = IntArray(32)
    private val uses16MhzXtal: Boolean = isR828d && !isBlogV4
    private var xtalHz: Long = if (uses16MhzXtal) R82xxMath.R828D_XTAL_HZ else 28_800_000L
    private var initDone = false
    private var filCalCode = 0
    private var currentBand = -1

    var ifFreqHz: Long = R82xxMath.R82XX_IF_FREQ_HZ
        private set

    companion object {
        private const val VER_NUM = 49
        private val INIT_ARRAY = intArrayOf(
            0x83, 0x32, 0x75,             // 05..07
            0xc0, 0x40, 0xd6, 0x6c,       // 08..0b
            0xf5, 0x63, 0x75, 0x68,       // 0c..0f
            0x6c, 0x83, 0x80, 0x00,       // 10..13
            0x0f, 0x00, 0xc0, 0x30,       // 14..17
            0x48, 0xcc, 0x60, 0x00,       // 18..1b
            0x54, 0xae, 0x4a, 0xc0        // 1c..1f
        )

        private val FREQ_RANGES = listOf(
            FreqRangeEntry(0, 0x08, 0x02, 0xdf),
            FreqRangeEntry(50, 0x08, 0x02, 0xbe),
            FreqRangeEntry(55, 0x08, 0x02, 0x8b),
            FreqRangeEntry(60, 0x08, 0x02, 0x7b),
            FreqRangeEntry(65, 0x08, 0x02, 0x69),
            FreqRangeEntry(70, 0x08, 0x02, 0x58),
            FreqRangeEntry(75, 0x00, 0x02, 0x44),
            FreqRangeEntry(80, 0x00, 0x02, 0x44),
            FreqRangeEntry(90, 0x00, 0x02, 0x34),
            FreqRangeEntry(100, 0x00, 0x02, 0x34),
            FreqRangeEntry(110, 0x00, 0x02, 0x24),
            FreqRangeEntry(120, 0x00, 0x02, 0x24),
            FreqRangeEntry(140, 0x00, 0x02, 0x14),
            FreqRangeEntry(180, 0x00, 0x02, 0x13),
            FreqRangeEntry(220, 0x00, 0x02, 0x13),
            FreqRangeEntry(250, 0x00, 0x02, 0x11),
            FreqRangeEntry(280, 0x00, 0x02, 0x00),
            FreqRangeEntry(310, 0x00, 0x41, 0x00),
            FreqRangeEntry(450, 0x00, 0x41, 0x00),
            FreqRangeEntry(588, 0x00, 0x40, 0x00),
            FreqRangeEntry(650, 0x00, 0x40, 0x00),
        )

        private val LNA_GAIN_STEPS = intArrayOf(
            0, 9, 13, 40, 38, 13, 31, 22, 26, 31, 26, 14, 19, 5, 35, 13
        )
        private val MIX_GAIN_STEPS = intArrayOf(
            0, 5, 10, 10, 19, 9, 10, 25, 17, 10, 8, 16, 13, 6, 3, -8
        )
    }

    fun updateXtal(corrected28m8Hz: Long) {
        if (!uses16MhzXtal) {
            xtalHz = corrected28m8Hz
        }
    }

    fun init(): Boolean {
        for (i in INIT_ARRAY.indices) {
            regs[5 + i] = INIT_ARRAY[i]
        }
        if (!writeRegs(0x05, INIT_ARRAY)) return false
        if (!setTvStandard()) return false
        if (!sysFreqSel()) return false
        initDone = true
        return true
    }

    private fun setTvStandard(): Boolean {
        val hpCor = 0x6b
        val filtCalLoHz = 56_000_000L
        writeRegMask(0x0c, 0x00, 0x0f)
        writeRegMask(0x13, VER_NUM, 0x3f)
        writeRegMask(0x1d, 0x00, 0x38)
        ifFreqHz = R82xxMath.R82XX_IF_FREQ_HZ

        for (attempt in 0 until 2) {
            writeRegMask(0x0b, hpCor, 0x60)
            writeRegMask(0x0f, 0x04, 0x04) // cali clk on
            writeRegMask(0x10, 0x00, 0x03)
            setPll(filtCalLoHz)
            writeRegMask(0x0b, 0x10, 0x10) // start trigger
            try {
                Thread.sleep(2)
            } catch (_: InterruptedException) {
            }
            writeRegMask(0x0b, 0x00, 0x10) // stop trigger
            writeRegMask(0x0f, 0x00, 0x04) // cali clk off
            val data = readRegs(5) ?: break
            filCalCode = data[4] and 0x0f
            if (filCalCode != 0 && filCalCode != 0x0f) break
        }
        if (filCalCode == 0x0f) filCalCode = 0

        writeRegMask(0x0a, 0x10 or filCalCode, 0x1f)
        writeRegMask(0x0b, hpCor, 0xef)
        writeRegMask(0x07, 0x00, 0x80) // img negative
        writeRegMask(0x06, 0x10, 0x30) // filt_3dB +3dB
        writeRegMask(0x1e, 0x60, 0x60) // channel filter extension
        writeRegMask(0x05, 0x00, 0x80) // loop through off (bit 7 = 0)
        writeRegMask(0x1f, 0x00, 0x80)
        writeRegMask(0x0f, 0x00, 0x80)
        writeRegMask(0x19, 0x60, 0x60)
        return true
    }

    private fun sysFreqSel(): Boolean {
        writeRegMask(0x1d, 0xe5, 0xc7)
        writeRegMask(0x1c, 0x24, 0xf8)
        writeReg(0x0d, 0x53)
        writeReg(0x0e, 0x75)
        writeRegMask(0x05, 0x00, 0x60)
        writeRegMask(0x06, 0x00, 0x08)
        writeRegMask(0x11, 0x38, 0x38)
        writeRegMask(0x17, 0x30, 0x30)
        writeRegMask(0x0a, 0x40, 0x60)
        // Set LNA normal mode & AGC clock 250 Hz
        writeRegMask(0x1d, 0x00, 0x38)
        writeRegMask(0x1c, 0x00, 0x04)
        writeRegMask(0x06, 0x00, 0x40)
        writeRegMask(0x1a, 0x30, 0x30)
        return true
    }

    fun setFrequency(freqHz: Long): Boolean {
        if (!initDone && !init()) return false
        var tuneFreq = freqHz
        if (isBlogV4 && freqHz < 28_800_000L) {
            tuneFreq = freqHz + 28_800_000L
        }
        val loFreq = tuneFreq + ifFreqHz
        setMux(loFreq)
        if (!setPll(loFreq)) return false

        if (isBlogV4) {
            val openD = if (
                freqHz <= 2_200_000L ||
                freqHz in 85_000_000L..112_000_000L ||
                freqHz in 172_000_000L..242_000_000L
            ) 0x00 else 0x08
            writeRegMask(0x17, openD, 0x08)

            val band = when {
                freqHz <= 28_800_000L -> 0 // HF
                freqHz < 250_000_000L -> 1 // VHF
                else -> 2 // UHF
            }
            if (band == 0) {
                writeRegMask(0x1a, 0x40, 0xc3)
                writeReg(0x1b, 0x00)
            }
            if (band != currentBand) {
                currentBand = band
                // Blog V4 input switch via GPO/R828D air-cable mux
                setGpio(5, band == 0)
                setGpio(4, band == 1)
                when (band) {
                    0 -> {
                        writeRegMask(0x05, 0x00, 0x60)
                        writeRegMask(0x06, 0x08, 0x08) // cable2_in
                    }
                    1 -> {
                        writeRegMask(0x05, 0x40, 0x60) // cable1_in
                        writeRegMask(0x06, 0x00, 0x08)
                    }
                    else -> {
                        writeRegMask(0x05, 0x00, 0x60) // air_in
                        writeRegMask(0x06, 0x00, 0x08)
                    }
                }
            }
        }
        return true
    }

    private fun setPll(loFreqHz: Long): Boolean {
        // PLL autotune = 128 kHz
        writeRegMask(0x1a, 0x00, 0x0c)
        val vcoPowerRef = if (isR828d) 1 else 2
        val basePll = R82xxMath.computePll(loFreqHz, xtalHz, vcoPowerRef, vcoPowerRef)
        writeRegMask(0x10, (basePll.divNum shl 5) and 0xe0, 0xf0)

        val statusData = readRegs(5)
        val vcoFineTune = if (statusData != null) {
            (statusData[4] and 0x30) ushr 4
        } else {
            vcoPowerRef
        }

        val pll = R82xxMath.computePll(loFreqHz, xtalHz, vcoPowerRef, vcoFineTune)
        if (pll.divNum != basePll.divNum) {
            writeRegMask(0x10, (pll.divNum shl 5) and 0xe0, 0xf0)
        }
        writeRegMask(0x12, 0x80 or if (pll.sdm == 0) 0x08 else 0x00, 0xe8)
        writeReg(0x14, pll.ni or (pll.si shl 6))
        writeReg(0x15, pll.sdm and 0xff)
        writeReg(0x16, (pll.sdm ushr 8) and 0xff)

        for (attempt in 0 until 2) {
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
            }
            val check = readRegs(3) ?: break
            if ((check[2] and 0x40) != 0) {
                break
            }
            if (attempt == 0) {
                writeRegMask(0x12, 0x60, 0xe0)
            }
        }
        return true
    }

    fun setGain(manual: Boolean, gainDb: Double): Boolean {
        if (!initDone && !init()) return false
        return if (!manual) {
            writeRegMask(0x05, 0x00, 0x10)
            writeRegMask(0x07, 0x10, 0x10)
            writeRegMask(0x0c, 0x0b, 0x9f) // VGA fixed +26.5 dB
            true
        } else {
            val idx = R82xxMath.nearestGainIndex(gainDb)
            val targetTenth = R82xxMath.GAIN_STEPS_TENTH_DB[idx]
            var lnaIdx = 0
            var mixIdx = 0
            var total = 0
            while (total < targetTenth && (lnaIdx < 15 || mixIdx < 15)) {
                if (lnaIdx < 15) {
                    lnaIdx++
                    total += LNA_GAIN_STEPS[lnaIdx]
                }
                if (total >= targetTenth) break
                if (mixIdx < 15) {
                    mixIdx++
                    total += MIX_GAIN_STEPS[mixIdx]
                }
            }
            writeRegMask(0x05, 0x10, 0x10) // LNA auto off
            writeRegMask(0x07, 0x00, 0x10) // Mixer auto off
            writeRegMask(0x0c, 0x08, 0x9f) // VGA fixed +16.3 dB
            writeRegMask(0x05, lnaIdx and 0x0f, 0x0f)
            writeRegMask(0x07, mixIdx and 0x0f, 0x0f)
            true
        }
    }

    fun setBandwidth(bwHz: Int): Long {
        if (!initDone && !init()) return ifFreqHz
        val cfg = R82xxMath.computeBandwidthConfig(bwHz)
        ifFreqHz = cfg.intFreqHz
        writeRegMask(0x0a, cfg.reg0a, 0x10)
        writeRegMask(0x0b, cfg.reg0b, 0xef)
        return ifFreqHz
    }

    private fun setMux(loFreqHz: Long) {
        val mhz = (loFreqHz / 1_000_000L).toInt()
        var range = FREQ_RANGES[0]
        for (i in 0 until FREQ_RANGES.lastIndex) {
            if (mhz < FREQ_RANGES[i + 1].freqMhz) {
                range = FREQ_RANGES[i]
                break
            }
            range = FREQ_RANGES[i + 1]
        }
        writeRegMask(0x17, range.openD, 0x08)
        writeRegMask(0x1a, range.rfMuxPoly, 0xc3)
        writeReg(0x1b, range.tfC)
        writeRegMask(0x10, 0x00, 0x0b)
        writeRegMask(0x08, 0x00, 0x3f)
        writeRegMask(0x09, 0x00, 0x3f)
    }

    fun exit() {
        writeRegMask(0x06, 0x00, 0x80)
        writeRegMask(0x05, 0x80, 0x80)
    }

    private fun writeReg(reg: Int, value: Int): Boolean {
        if (reg in regs.indices) regs[reg] = value and 0xff
        return i2cWrite(i2cAddr, byteArrayOf(reg.toByte(), (value and 0xff).toByte()))
    }

    private fun writeRegs(startReg: Int, values: IntArray): Boolean {
        val maxDataPerChunk = 7 // RTL2832U I2C repeater max_i2c_msg_len = 8 (1 reg + 7 data bytes)
        var offset = 0
        var reg = startReg
        while (offset < values.size) {
            val count = minOf(maxDataPerChunk, values.size - offset)
            val payload = ByteArray(1 + count)
            payload[0] = reg.toByte()
            for (i in 0 until count) {
                val v = values[offset + i] and 0xff
                if (reg + i in regs.indices) {
                    regs[reg + i] = v
                }
                payload[1 + i] = v.toByte()
            }
            if (!i2cWrite(i2cAddr, payload)) return false
            offset += count
            reg += count
        }
        return true
    }

    private fun writeRegMask(reg: Int, value: Int, mask: Int): Boolean {
        val cur = regs.getOrElse(reg) { 0 }
        val next = (cur and mask.inv()) or (value and mask)
        return writeReg(reg, next)
    }

    private fun readRegs(len: Int): IntArray? {
        if (!i2cWrite(i2cAddr, byteArrayOf(0x00))) return null
        val raw = i2cRead(i2cAddr, len) ?: return null
        if (raw.size < len) return null
        return IntArray(len) { i -> R82xxMath.bitReverseByte(raw[i].toInt() and 0xff) }
    }

    fun verifyChipId(): Boolean {
        if (!i2cWrite(i2cAddr, byteArrayOf(0x00))) return false
        val raw = i2cRead(i2cAddr, 1) ?: return false
        if (raw.isEmpty()) return false
        // librtlsdr compares raw reg 0x00 byte against R82XX_CHECK_VAL (0x69) without bit-reversing
        return (raw[0].toInt() and 0xff) == R82xxMath.R82XX_CHECK_VAL
    }
}
