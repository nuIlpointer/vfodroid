package com.bandscope.sdr

import com.bandscope.sdr.usb.R82xxMath
import com.bandscope.sdr.usb.R82xxTuner
import com.bandscope.sdr.usb.Rtl2832uHardware
import com.bandscope.sdr.usb.RtlSdrAutoGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class HardwareMathTest {

    @Test
    fun r82xxBitReverseMatchesChipId() {
        // R820T wire reg 0x00 value 0x69 bit-reverses to datasheet 0x96 (and vice versa)
        assertEquals(0x96, R82xxMath.bitReverseByte(0x69))
        assertEquals(0x69, R82xxMath.bitReverseByte(0x96))
        assertEquals(0x00, R82xxMath.bitReverseByte(0x00))
        assertEquals(0xFF, R82xxMath.bitReverseByte(0xFF))
        assertEquals(0x80, R82xxMath.bitReverseByte(0x01))
    }

    @Test
    fun r82xxPllKeepsVcoWithinRangeAcrossBands() {
        val xtal = 28_800_000L
        for (freqHz in listOf(80_000_000L, 118_100_000L, 352_603_125L, 900_000_000L)) {
            val lo = freqHz + R82xxMath.R82XX_IF_FREQ_HZ
            val pll = R82xxMath.computePll(lo, xtal)
            val vco = lo * pll.mixDiv
            assertTrue("VCO out of range for $freqHz: $vco", vco in 1_770_000_000L..3_540_000_000L)
            assertTrue("si out of bounds", pll.si in 0..3)
            assertTrue("ni out of bounds", pll.ni in 0..63)
        }

        val bwNarrow = R82xxMath.computeBandwidthConfig(240_000)
        assertTrue(bwNarrow.intFreqHz in 1_000_000L..3_000_000L)
        val bwWide = R82xxMath.computeBandwidthConfig(2_048_000)
        assertTrue(bwWide.intFreqHz in 1_000_000L..3_570_000L)
    }

    @Test
    fun r82xxNearestGainMapsAccurately() {
        assertEquals(0, R82xxMath.nearestGainIndex(0.0))
        assertEquals(28, R82xxMath.nearestGainIndex(50.0))
        val idx197 = R82xxMath.nearestGainIndex(19.7)
        assertEquals(197, R82xxMath.GAIN_STEPS_TENTH_DB[idx197])
    }

    @Test
    fun rtl2832uSampleRateAndIfRegistersMatchSpec() {
        val (ratio240, real240) = Rtl2832uHardware.computeSampleRateRatio(240_000)
        assertEquals(0L, ratio240 and 3L)
        assertEquals(240_000.0, real240, 2.0)

        val (ratio2048, real2048) = Rtl2832uHardware.computeSampleRateRatio(2_048_000)
        assertEquals(0L, ratio2048 and 3L)
        assertEquals(2_048_000.0, real2048, 5.0)

        val xtalPlus50 = Rtl2832uHardware.computePpmCorrectedXtal(50)
        assertEquals(28_801_440L, xtalPlus50)

        val ifRegs = Rtl2832uHardware.computeIfFreqRegister(R82xxMath.R82XX_IF_FREQ_HZ)
        assertEquals(3, ifRegs.size)
        // -3.57 MHz / 28.8 MHz * 2^22 = -519893 (0x38_11_2b masked to 22 bits)
        val reconstructed22 = (ifRegs[0] shl 16) or (ifRegs[1] shl 8) or ifRegs[2]
        assertTrue((reconstructed22 and (1 shl 21)) != 0)
    }

    @Test
    fun r82xxTunerVerifyChipIdAndChunkedInit() {
        val writes = mutableListOf<ByteArray>()
        var wireChipId = R82xxMath.R82XX_CHECK_VAL // 0x69
        var lastWriteWasZeroReg = false
        var readCount = 0

        val tuner = R82xxTuner(
            i2cAddr = R82xxMath.R820T_I2C_ADDR,
            isR828d = false,
            isBlogV4 = false,
            i2cWrite = { _, data ->
                assertTrue("I2C write exceeded 8 bytes: ${data.size}", data.size in 1..8)
                writes += data.copyOf()
                lastWriteWasZeroReg = data.size == 1 && data[0] == 0x00.toByte()
                true
            },
            i2cRead = { _, len ->
                assertTrue("Expected preceding reg 0x00 write before i2cRead", lastWriteWasZeroReg)
                lastWriteWasZeroReg = false
                readCount++
                ByteArray(len) { idx ->
                    when (idx) {
                        0 -> wireChipId.toByte()
                        2 -> 0x02 // bitReverse(0x02) == 0x40 (PLL locked)
                        4 -> 0x84.toByte() // bitReverse(0x84) == 0x21 (filCalCode=1, vcoFineTune=2)
                        else -> 0x00
                    }
                }
            },
            setGpio = { _, _ -> },
        )

        assertTrue(tuner.verifyChipId())
        wireChipId = 0x96
        assertFalse(tuner.verifyChipId())
        wireChipId = 0x00
        assertFalse(tuner.verifyChipId())

        wireChipId = R82xxMath.R82XX_CHECK_VAL
        writes.clear()
        readCount = 0
        assertTrue(tuner.init())
        assertTrue(readCount > 0)
        assertTrue("Init wrote ${writes.size} I2C transactions", writes.size >= 4)
        assertTrue(writes.all { it.size in 1..8 })
    }

    @Test
    fun r82xxBlogV4Uses28m8XtalWhileGenericR828dUses16m() {
        fun captureReg14For100Mhz(isBlogV4: Boolean): Int {
            var reg14 = -1
            var lastWriteWasZeroReg = false
            val tuner = R82xxTuner(
                i2cAddr = R82xxMath.R828D_I2C_ADDR,
                isR828d = true,
                isBlogV4 = isBlogV4,
                i2cWrite = { _, data ->
                    lastWriteWasZeroReg = data.size == 1 && data[0] == 0x00.toByte()
                    if (data.size == 2 && (data[0].toInt() and 0xff) == 0x14) {
                        reg14 = data[1].toInt() and 0xff
                    }
                    true
                },
                i2cRead = { _, len ->
                    assertTrue(lastWriteWasZeroReg)
                    lastWriteWasZeroReg = false
                    ByteArray(len) { idx ->
                        when (idx) {
                            0 -> R82xxMath.R82XX_CHECK_VAL.toByte()
                            2 -> 0x02
                            // bitReverse(0x28)=0x14 -> vcoFineTune=1 (matches R828D vcoPowerRef=1), filCalCode=4
                            4 -> 0x28
                            else -> 0x00
                        }
                    }
                },
                setGpio = { _, _ -> },
            )
            assertTrue(tuner.init())
            assertTrue(tuner.setFrequency(100_000_000L))
            return reg14
        }

        val blogV4Reg14 = captureReg14For100Mhz(isBlogV4 = true)
        val genericReg14 = captureReg14For100Mhz(isBlogV4 = false)
        val lo = 100_000_000L + R82xxMath.R82XX_IF_FREQ_HZ
        val expectedV4 = R82xxMath.computePll(lo, 28_800_000L, vcoPowerRef = 1, vcoFineTune = 1)
        val expectedGeneric = R82xxMath.computePll(lo, R82xxMath.R828D_XTAL_HZ, vcoPowerRef = 1, vcoFineTune = 1)
        assertEquals(expectedV4.ni or (expectedV4.si shl 6), blogV4Reg14)
        assertEquals(expectedGeneric.ni or (expectedGeneric.si shl 6), genericReg14)
        assertTrue(blogV4Reg14 != genericReg14)
    }

    @Test
    fun deviceFilterXmlMatchesKnownDevices() {
        val file = listOf(
            File("src/main/res/xml/device_filter.xml"),
            File("app/src/main/res/xml/device_filter.xml"),
        ).firstOrNull { it.exists() } ?: error("device_filter.xml not found")

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("usb-device")
        val pairs = (0 until nodes.length).map { idx ->
            val attrs = nodes.item(idx).attributes
            val vid = attrs.getNamedItem("vendor-id").nodeValue.toInt()
            val pid = attrs.getNamedItem("product-id").nodeValue.toInt()
            vid to pid
        }

        assertTrue("Expected at least 40 devices in device_filter.xml, found ${pairs.size}", pairs.size >= 40)
        assertTrue(pairs.all { (vid, pid) -> Rtl2832uHardware.isSupportedVidPid(vid, pid) })
        assertTrue(pairs.toSet().containsAll(Rtl2832uHardware.KNOWN_DEVICES))
    }

    @Test
    fun rtlSdrAutoGainStepsDownOnClippingAndIgnoresCleanSignal() {
        val sampleRate = 240_000
        val gainCount = 29
        val ag = RtlSdrAutoGain(gainCount, sampleRate)
        assertEquals(gainCount - 1, ag.currentIndex())

        // Clean mid-scale signal over > settle + multiple windows must keep max gain
        val clean = ByteArray(16_384) { 128.toByte() }
        repeat(30) {
            assertEquals(null, ag.observe(clean, clean.size))
        }
        assertEquals(gainCount - 1, ag.currentIndex())

        // Clipped bytes (>= 4% per sample -> rate >= 40) after window must step down by 3
        val heavyClip = ByteArray(16_384) { i -> if (i % 20 == 0) 0xFF.toByte() else 128.toByte() }
        var changedIdx: Int? = null
        repeat(4) {
            val res = ag.observe(heavyClip, heavyClip.size)
            if (res != null) changedIdx = res
        }
        assertEquals(gainCount - 4, changedIdx)
        assertEquals(gainCount - 4, ag.currentIndex())

        // Reset restores max gain
        ag.reset(sampleRate)
        assertEquals(gainCount - 1, ag.currentIndex())
    }

    @Test
    fun rtlSdrAutoGainCatchesSubPermilleSaturationBurst() {
        val sampleRate = 240_000
        val gainCount = 29
        val ag = RtlSdrAutoGain(gainCount, sampleRate)

        // ~0.08% (8 bps) byte clipping over 0.3s must step down by 1 instead of rounding to 0
        val subPermille = ByteArray(24_000) { i ->
            if (i % 1250 == 0) 0xFF.toByte() else 128.toByte()
        }
        var changedIdx: Int? = null
        // Advance past initial holdoff (131_072 + 48_000 samples = 358_144 bytes) then feed ~0.35s
        repeat(24) {
            val res = ag.observe(subPermille, subPermille.size)
            if (res != null && changedIdx == null) changedIdx = res
        }
        assertEquals(gainCount - 2, changedIdx)
        assertEquals(gainCount - 2, ag.currentIndex())
    }
}
