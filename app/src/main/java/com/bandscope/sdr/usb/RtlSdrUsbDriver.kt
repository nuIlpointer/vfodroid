package com.bandscope.sdr.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

object Rtl2832uHardware {
    const val DEF_RTL_XTAL_FREQ = 28_800_000L

    const val BLOCK_DEMOD = 0
    const val BLOCK_USB = 1
    const val BLOCK_SYS = 2
    const val BLOCK_IICB = 6

    const val USB_SYSCTL = 0x2000
    const val USB_EPA_CTL = 0x2148
    const val USB_EPA_MAXPKT = 0x2158

    const val SYS_DEMOD_CTL = 0x3000
    const val SYS_GPO = 0x3001
    const val SYS_GPOE = 0x3003
    const val SYS_GPD = 0x3004
    const val SYS_DEMOD_CTL_1 = 0x300b

    val FIR_DEFAULT = intArrayOf(
        -54, -36, -41, -40, -32, -14, 14, 53,
        101, 156, 215, 273, 327, 372, 404, 421
    )

    val KNOWN_DEVICES = setOf(
        0x0BDA to 0x2832, // Generic RTL2832U
        0x0BDA to 0x2838, // RTL2838 / RTL-SDR Blog V3 / V4
        0x0413 to 0x6680, // DigitalNow Quad DVB-T
        0x0413 to 0x6F0F, // Leadtek WinFast DTV Dongle mini D
        0x0458 to 0x707F, // Genius TVGo DVB-T03
        0x0CCD to 0x00A9, // Terratec Cinergy T Stick Black (rev 1)
        0x0CCD to 0x00B3, // Terratec NOXON DAB/DAB+ (rev 1)
        0x0CCD to 0x00B4, // Terratec DeutschlanRadio DAB
        0x0CCD to 0x00B5, // Terratec NOXON DAB Stick - Radio Energy
        0x0CCD to 0x00B7, // Terratec Media Broadcast DAB
        0x0CCD to 0x00B8, // Terratec BR DAB
        0x0CCD to 0x00B9, // Terratec WDR DAB
        0x0CCD to 0x00C0, // Terratec MuellerVerlag DAB
        0x0CCD to 0x00C6, // Terratec Fraenkisch DAB
        0x0CCD to 0x00D3, // Terratec Cinergy T Stick RC (rev 3)
        0x0CCD to 0x00D7, // Terratec T Stick PLUS
        0x0CCD to 0x00E0, // Terratec NOXON DAB/DAB+ (rev 2)
        0x1554 to 0x5020, // PixelView PV-DT235U(RN)
        0x15F4 to 0x0131, // Astrometa DVB-T/T2
        0x15F4 to 0x0133, // HanfTek DAB+FM+DVB-T
        0x185B to 0x0620, // Compro Videomate U620F
        0x185B to 0x0650, // Compro Videomate U650F
        0x185B to 0x0680, // Compro Videomate U680F
        0x1B80 to 0xD393, // GIGABYTE GT-U7300
        0x1B80 to 0xD394, // DIKOM USB-DVBT HD
        0x1B80 to 0xD395, // Peak 102569AGPK
        0x1B80 to 0xD397, // KWorld KW-UB450-T
        0x1B80 to 0xD398, // Zaapa ZT-MINDVBZP
        0x1B80 to 0xD39D, // Sveon STV20
        0x1B80 to 0xD3A4, // Twintech UT-40
        0x1B80 to 0xD3A8, // ASUS U3100MINI_PLUS_V2
        0x1B80 to 0xD3AF, // SVEON STV27
        0x1B80 to 0xD3B0, // SVEON STV21
        0x1D19 to 0x1101, // Dexatek DK DVB-T (Logilink VG0002A)
        0x1D19 to 0x1102, // Dexatek DK DVB-T Mini
        0x1D19 to 0x1103, // Dexatek Technology Ltd. DK 5217
        0x1D19 to 0x1104, // MSI DigiVox Micro HD
        0x1F4D to 0xA803, // Sweex DVB-T
        0x1F4D to 0xB803, // GTek T803
        0x1F4D to 0xC803, // Lifeview LV5TDeluxe
        0x1F4D to 0xD286, // MyGica TD312
        0x1F4D to 0xD803, // PROlectrix DV107669
    )

    fun isSupportedVidPid(vendorId: Int, productId: Int): Boolean {
        return (vendorId to productId) in KNOWN_DEVICES ||
            (vendorId == 0x0BDA && (productId and 0xFF00) == 0x2800)
    }

    fun isSupportedDevice(device: UsbDevice): Boolean {
        return isSupportedVidPid(device.vendorId, device.productId)
    }

    fun hasBulkInEndpoint(device: UsbDevice): Boolean {
        return (0 until device.interfaceCount).any { idx ->
            val intf = device.getInterface(idx)
            (0 until intf.endpointCount).any { epIdx ->
                val ep = intf.getEndpoint(epIdx)
                ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    ep.direction == UsbConstants.USB_DIR_IN
            }
        }
    }

    fun computeSampleRateRatio(rateHz: Int, xtalHz: Long = DEF_RTL_XTAL_FREQ): Pair<Long, Double> {
        val clamped = rateHz.coerceIn(225_001, 3_200_000)
        var rsampRatio = ((xtalHz.toDouble() * (1L shl 22)) / clamped.toDouble()).toLong()
        rsampRatio = rsampRatio and 0x0FFFFFFCL
        val realRsampRatio = rsampRatio or ((rsampRatio and 0x08000000L) shl 1)
        val realRate = (xtalHz.toDouble() * (1L shl 22)) / realRsampRatio.toDouble()
        return rsampRatio to realRate
    }

    fun computePpmCorrectedXtal(ppm: Int, baseXtalHz: Long = DEF_RTL_XTAL_FREQ): Long {
        return (baseXtalHz.toDouble() * (1.0 + ppm.toDouble() / 1_000_000.0)).roundToLong()
    }

    fun computeIfFreqRegister(ifFreqHz: Long, rtlXtalHz: Long = DEF_RTL_XTAL_FREQ): IntArray {
        val ifVal = (-(ifFreqHz.toDouble() * (1L shl 22)) / rtlXtalHz.toDouble()).roundToLong().toInt()
        return intArrayOf(
            (ifVal ushr 16) and 0x3f,
            (ifVal ushr 8) and 0xff,
            ifVal and 0xff,
        )
    }
}

class RtlSdrUsbDriver(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
) {
    private var usbInterface: UsbInterface? = null
    private var bulkIn: UsbEndpoint? = null
    private var tuner: TunerDriver? = null

    private var ppm: Int = 0
    private var directSampling: Int = 0
    private var offsetTuning: Boolean = false
    private var sampleRateHz: Int = 240_000
    private var centerHz: Long = 352_603_125L

    private val running = AtomicBoolean(false)
    private val controlLock = Any()
    @Volatile
    private var autoGainEnabled: Boolean = false
    @Volatile
    private var autoGain: RtlSdrAutoGain? = null
    private var readerThread: Thread? = null
    private var dispatchThread: Thread? = null

    val tunerName: String
        get() = tuner?.name ?: "未検出"

    val gainStepsDb: List<Double>
        get() = tuner?.gainStepsDb ?: emptyList()

    fun open(): Result<Unit> = runCatching {
        val iface = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { intf ->
                (0 until intf.endpointCount).any { epIdx ->
                    val ep = intf.getEndpoint(epIdx)
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                        ep.direction == UsbConstants.USB_DIR_IN
                }
            } ?: error("RTL2832U Bulk-IN エンドポイントが見つかりません")

        check(connection.claimInterface(iface, true)) {
            "USB インターフェースの占有に失敗しました"
        }
        usbInterface = iface
        bulkIn = (0 until iface.endpointCount)
            .map { iface.getEndpoint(it) }
            .first {
                it.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    it.direction == UsbConstants.USB_DIR_IN
            }

        if (!writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_SYSCTL, 0x09, 1)) {
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
            }
            check(writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_SYSCTL, 0x09, 1)) {
                "RTL2832U USB 制御転送に失敗しました (応答なし)"
            }
        }
        initBaseband()
        i2cRepeater(true)
        tuner = probeTuner()
        check(tuner!!.init()) { "${tuner!!.name} チューナー初期化に失敗しました" }
        if (tuner!!.ifFreqHz != 0L) {
            demodWriteReg(1, 0xb1, 0x1a, 1) // Disable Zero-IF
            demodWriteReg(0, 0x08, 0x4d, 1) // In-phase ADC input only
            setIfFreq(tuner!!.ifFreqHz)
            demodWriteReg(1, 0x15, 0x01, 1) // Spectrum inversion
        } else {
            setIfFreq(0L)
            demodWriteReg(0, 0x08, 0xcd, 1)
            demodWriteReg(1, 0xb1, 0x1b, 1)
        }
        i2cRepeater(false)

        setSampleRate(sampleRateHz)
        setCenterFrequency(centerHz)
        setGain(manual = false, gainDb = 0.0)
    }

    private fun initBaseband() {
        writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_SYSCTL, 0x09, 1)
        writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_EPA_MAXPKT, 0x0002, 2)
        writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_EPA_CTL, 0x1002, 2)

        writeReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_DEMOD_CTL_1, 0x22, 1)
        writeReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_DEMOD_CTL, 0xe8, 1)

        demodWriteReg(1, 0x01, 0x14, 1)
        demodWriteReg(1, 0x01, 0x10, 1)

        demodWriteReg(1, 0x15, 0x00, 1)
        demodWriteReg(1, 0x16, 0x0000, 2)

        for (i in 0..5) {
            demodWriteReg(1, 0x16 + i, 0x00, 1)
        }
        setFirCoefficients(Rtl2832uHardware.FIR_DEFAULT)

        demodWriteReg(0, 0x19, 0x05, 1)
        demodWriteReg(1, 0x93, 0xf0, 1)
        demodWriteReg(1, 0x94, 0x0f, 1)
        demodWriteReg(1, 0x11, 0x00, 1)
        demodWriteReg(1, 0x04, 0x00, 1)
        demodWriteReg(0, 0x61, 0x60, 1)
        demodWriteReg(0, 0x06, 0x80, 1)
        demodWriteReg(1, 0xb1, 0x1b, 1)
        demodWriteReg(0, 0x0d, 0x83, 1)
    }

    private fun setFirCoefficients(coeffs: IntArray) {
        val fir = ByteArray(20)
        for (i in 0 until 8) {
            fir[i] = coeffs[i].toByte()
        }
        var i = 0
        while (i < 8) {
            val val0 = coeffs[8 + i]
            val val1 = coeffs[8 + i + 1]
            val idx = 8 + (i / 2) * 3
            fir[idx] = (val0 shr 4).toByte()
            fir[idx + 1] = (((val0 shl 4) and 0xf0) or ((val1 shr 8) and 0x0f)).toByte()
            fir[idx + 2] = (val1 and 0xff).toByte()
            i += 2
        }
        for (k in fir.indices) {
            demodWriteReg(1, 0x1c + k, fir[k].toInt() and 0xff, 1)
        }
    }

    private fun probeTuner(): TunerDriver {
        val prod = runCatching { device.productName }.getOrNull().orEmpty()
        val mfg = runCatching { device.manufacturerName }.getOrNull().orEmpty()
        val isBlogV4 = prod.contains("Blog V4", ignoreCase = true) ||
            (mfg.contains("RTLSDRBlog", ignoreCase = true) && prod.contains("V4", ignoreCase = true))

        // Probe R820T / R820T2 (0x34)
        val r820 = R82xxTuner(
            i2cAddr = R82xxMath.R820T_I2C_ADDR,
            isR828d = false,
            isBlogV4 = false,
            i2cWrite = ::i2cWrite,
            i2cRead = ::i2cRead,
            setGpio = ::setGpio,
        )
        if (r820.verifyChipId()) {
            return R82xxTunerAdapter("R820T/R820T2", r820)
        }

        // Probe R828D (0x74)
        val r828 = R82xxTuner(
            i2cAddr = R82xxMath.R828D_I2C_ADDR,
            isR828d = true,
            isBlogV4 = isBlogV4,
            i2cWrite = ::i2cWrite,
            i2cRead = ::i2cRead,
            setGpio = ::setGpio,
        )
        if (r828.verifyChipId()) {
            return R82xxTunerAdapter(if (isBlogV4) "R828D (Blog V4)" else "R828D", r828)
        }

        // Probe E4000 (0xC8, reg 0x02 == 0x40)
        val e4k = i2cReadReg(0xC8, 0x02)
        if (e4k == 0x40) {
            return LegacyZeroIfTuner("E4000", 0xC8, i2cWrite = ::i2cWrite)
        }
        // Probe FC0012 / FC0013 (0xC6, reg 0x00 == 0xA1 / 0xA3)
        val fc = i2cReadReg(0xC6, 0x00)
        if (fc == 0xA1) return LegacyZeroIfTuner("FC0012", 0xC6, i2cWrite = ::i2cWrite)
        if (fc == 0xA3) return LegacyZeroIfTuner("FC0013", 0xC6, i2cWrite = ::i2cWrite)

        val r820Raw = i2cReadReg(R82xxMath.R820T_I2C_ADDR, 0x00)
        val r828Raw = i2cReadReg(R82xxMath.R828D_I2C_ADDR, 0x00)
        val fmtProbe = { v: Int -> if (v < 0) "N/A" else "0x%02x".format(v) }
        error(
            "対応チューナー IC 未検出 (%04x:%04x, R820T=%s, R828D=%s, E4K=%s, FC=%s)".format(
                device.vendorId,
                device.productId,
                fmtProbe(r820Raw),
                fmtProbe(r828Raw),
                fmtProbe(e4k),
                fmtProbe(fc),
            ),
        )
    }

    fun setSampleRate(rateHz: Int): Double = synchronized(controlLock) {
        val (rsampRatio, realRate) = Rtl2832uHardware.computeSampleRateRatio(
            rateHz,
            Rtl2832uHardware.computePpmCorrectedXtal(ppm),
        )
        sampleRateHz = rateHz
        demodWriteReg(1, 0x9f, ((rsampRatio ushr 16) and 0xffff).toInt(), 2)
        demodWriteReg(1, 0xa1, (rsampRatio and 0xffff).toInt(), 2)
        // Reset demodulator FIFO
        demodWriteReg(1, 0x01, 0x14, 1)
        demodWriteReg(1, 0x01, 0x10, 1)
        i2cRepeater(true)
        tuner?.setBandwidth(realRate.toInt())
        i2cRepeater(false)
        if (tuner != null && tuner!!.ifFreqHz != 0L && directSampling == 0) {
            setIfFreq(tuner!!.ifFreqHz)
        }
        setCenterFrequency(centerHz)
        realRate
    }

    fun setCenterFrequency(freqHz: Long) = synchronized(controlLock) {
        centerHz = freqHz
        if (directSampling > 0) {
            setIfFreq(freqHz)
            return@synchronized
        }
        val physicalHz = if (offsetTuning && (tuner?.ifFreqHz ?: 0L) == 0L) {
            freqHz + sampleRateHz / 4L
        } else {
            freqHz
        }
        i2cRepeater(true)
        tuner?.setFrequency(physicalHz)
        i2cRepeater(false)
        resetAutoGainIfActiveLocked()
    }

    private fun resetAutoGainIfActiveLocked() {
        val steps = gainStepsDb
        if (autoGainEnabled && steps.isNotEmpty()) {
            val ag = autoGain ?: RtlSdrAutoGain(steps.size, sampleRateHz).also { autoGain = it }
            ag.reset(sampleRateHz)
            i2cRepeater(true)
            tuner?.setGain(true, steps[ag.currentIndex()])
            i2cRepeater(false)
        }
    }

    fun setGain(manual: Boolean, gainDb: Double) = synchronized(controlLock) {
        val steps = gainStepsDb
        if (!manual && steps.isNotEmpty()) {
            autoGainEnabled = true
            val ag = RtlSdrAutoGain(steps.size, sampleRateHz)
            autoGain = ag
            i2cRepeater(true)
            tuner?.setGain(true, steps[ag.currentIndex()])
            i2cRepeater(false)
        } else {
            autoGainEnabled = false
            autoGain = null
            i2cRepeater(true)
            tuner?.setGain(manual, gainDb)
            i2cRepeater(false)
        }
        // Set RTL2832U digital AGC off for predictable spectrum levels
        demodWriteReg(0, 0x19, 0x05, 1)
    }

    fun setPpm(ppmValue: Int): Double = synchronized(controlLock) {
        ppm = ppmValue.coerceIn(-1000, 1000)
        val corrected = Rtl2832uHardware.computePpmCorrectedXtal(ppm)
        tuner?.updateXtal(corrected)
        setSampleRate(sampleRateHz)
    }

    fun setDirectSampling(mode: Int) = synchronized(controlLock) {
        directSampling = mode.coerceIn(0, 2)
        if (directSampling > 0) {
            i2cRepeater(true)
            tuner?.exit()
            i2cRepeater(false)
            demodWriteReg(1, 0x15, 0x01, 1) // Disable Zero-IF
            demodWriteReg(0, 0x06, 0x80, 1)
            setCenterFrequency(centerHz)
        } else {
            i2cRepeater(true)
            tuner?.init()
            if (tuner != null && tuner!!.ifFreqHz != 0L) {
                demodWriteReg(1, 0xb1, 0x1a, 1)
                demodWriteReg(0, 0x08, 0x4d, 1)
                setIfFreq(tuner!!.ifFreqHz)
                demodWriteReg(1, 0x15, 0x01, 1)
            } else {
                setIfFreq(0L)
                demodWriteReg(0, 0x08, 0xcd, 1)
                demodWriteReg(1, 0xb1, 0x1b, 1)
            }
            i2cRepeater(false)
            setCenterFrequency(centerHz)
        }
    }

    fun setOffsetTuning(enabled: Boolean) = synchronized(controlLock) {
        offsetTuning = enabled
        setCenterFrequency(centerHz)
    }

    fun setBiasTee(enabled: Boolean) = synchronized(controlLock) {
        setGpio(0, enabled)
    }

    fun startStreaming(
        onPacket: (ByteArray, Int) -> Unit,
        onError: (String) -> Unit,
        onDiscontinuity: () -> Unit = {},
    ) {
        val ep = bulkIn ?: run {
            onError("USB Bulk エンドポイントが未初期化です")
            return
        }
        if (running.getAndSet(true)) return

        // Reset USB endpoint buffer cleanly before queuing bulk reads
        writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_EPA_CTL, 0x1002, 2)
        writeReg(Rtl2832uHardware.BLOCK_USB, Rtl2832uHardware.USB_EPA_CTL, 0x0000, 2)

        val packetSize = 16384
        val queueDepth = 16
        val poolCapacity = 128

        class PacketSlot(val data: ByteArray, var length: Int = 0)

        val freeQueue = ArrayBlockingQueue<PacketSlot>(poolCapacity + 4)
        val filledQueue = ArrayBlockingQueue<PacketSlot>(poolCapacity + 4)
        repeat(poolCapacity) {
            freeQueue.offer(PacketSlot(ByteArray(packetSize)))
        }

        dispatchThread = Thread({
            while (running.get()) {
                val slot = try {
                    filledQueue.poll(100L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    continue
                } ?: continue
                if (running.get() && slot.length > 0) {
                    onPacket(slot.data, slot.length)
                    val newGainIdx = if (autoGainEnabled) {
                        autoGain?.observe(slot.data, slot.length)
                    } else {
                        null
                    }
                    if (newGainIdx != null && running.get()) {
                        synchronized(controlLock) {
                            val steps = gainStepsDb
                            if (autoGainEnabled && newGainIdx in steps.indices && running.get()) {
                                i2cRepeater(true)
                                tuner?.setGain(true, steps[newGainIdx])
                                i2cRepeater(false)
                            }
                        }
                    }
                }
                slot.length = 0
                freeQueue.offer(slot)
            }
        }, "rtlsdr-usb-dsp").apply {
            priority = (Thread.NORM_PRIORITY + 2).coerceAtMost(Thread.MAX_PRIORITY)
            start()
        }

        readerThread = Thread({
            val buffers = Array(queueDepth) { ByteBuffer.allocateDirect(packetSize) }
            val requests = Array(queueDepth) { idx ->
                UsbRequest().apply {
                    initialize(connection, ep)
                    clientData = idx
                }
            }

            try {
                var consecutiveTimeouts = 0
                for (i in 0 until queueDepth) {
                    buffers[i].clear()
                    requests[i].queue(buffers[i])
                }
                while (running.get()) {
                    val done = try {
                        connection.requestWait(500L)
                    } catch (_: TimeoutException) {
                        consecutiveTimeouts++
                        if (consecutiveTimeouts >= 10) {
                            if (running.get()) {
                                onError("USB 受信タイムアウト (データ応答なし)")
                            }
                            break
                        }
                        continue
                    } catch (t: Throwable) {
                        if (running.get()) {
                            onError("USB 受信中断: ${t.message ?: "デバイスエラー"}")
                        }
                        break
                    }
                    if (done == null) continue
                    consecutiveTimeouts = 0
                    val idx = (done.clientData as? Int) ?: continue
                    val buf = buffers[idx]
                    val len = buf.position()
                    if (len > 0 && running.get()) {
                        buf.flip()
                        val readLen = len.coerceAtMost(packetSize)
                        val slot = freeQueue.poll()
                        if (slot != null) {
                            buf.get(slot.data, 0, readLen)
                            slot.length = readLen
                        }
                        buf.clear()
                        done.queue(buf)
                        if (slot != null) {
                            filledQueue.offer(slot)
                        } else {
                            onDiscontinuity()
                        }
                    } else if (running.get()) {
                        buf.clear()
                        done.queue(buf)
                    }
                }
            } finally {
                for (req in requests) {
                    try {
                        req.cancel()
                        req.close()
                    } catch (_: Throwable) {
                    }
                }
            }
        }, "rtlsdr-usb-rx").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stopStreaming() {
        running.set(false)
        readerThread?.let { th ->
            try {
                th.join(1000)
            } catch (_: InterruptedException) {
            }
        }
        readerThread = null
        dispatchThread?.let { th ->
            try {
                th.join(1000)
            } catch (_: InterruptedException) {
            }
        }
        dispatchThread = null
    }

    fun close() {
        stopStreaming()
        synchronized(controlLock) {
            try {
                i2cRepeater(true)
                tuner?.exit()
                i2cRepeater(false)
            } catch (_: Throwable) {
            }
            usbInterface?.let {
                try {
                    connection.releaseInterface(it)
                } catch (_: Throwable) {
                }
            }
            try {
                connection.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun setIfFreq(ifFreqHz: Long) {
        val bytes = Rtl2832uHardware.computeIfFreqRegister(
            ifFreqHz,
            Rtl2832uHardware.computePpmCorrectedXtal(ppm),
        )
        demodWriteReg(1, 0x19, bytes[0], 1)
        demodWriteReg(1, 0x1a, bytes[1], 1)
        demodWriteReg(1, 0x1b, bytes[2], 1)
    }

    private fun setGpio(gpio: Int, high: Boolean) {
        val mask = 1 shl gpio
        val gpd = readReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_GPD, 1)
        writeReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_GPD, gpd and mask.inv(), 1)
        val gpoe = readReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_GPOE, 1)
        writeReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_GPOE, gpoe or mask, 1)
        val gpo = readReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_GPO, 1)
        val next = if (high) (gpo or mask) else (gpo and mask.inv())
        writeReg(Rtl2832uHardware.BLOCK_SYS, Rtl2832uHardware.SYS_GPO, next, 1)
    }

    private fun i2cRepeater(enable: Boolean) {
        demodWriteReg(1, 0x01, if (enable) 0x18 else 0x10, 1)
    }

    private fun readReg(block: Int, addr: Int, len: Int): Int {
        val buf = ByteArray(len)
        val idx = block shl 8
        val r = connection.controlTransfer(0xC0, 0, addr, idx, buf, len, 300)
        if (r < 0) return 0
        var v = 0
        for (i in 0 until len) {
            v = v or ((buf[i].toInt() and 0xff) shl (8 * i))
        }
        return v
    }

    private fun writeReg(block: Int, addr: Int, value: Int, len: Int): Boolean {
        val buf = ByteArray(len)
        if (len == 1) {
            buf[0] = (value and 0xff).toByte()
        } else {
            buf[0] = ((value ushr 8) and 0xff).toByte()
            buf[1] = (value and 0xff).toByte()
        }
        val idx = (block shl 8) or 0x10
        return connection.controlTransfer(0x40, 0, addr, idx, buf, len, 300) >= 0
    }

    private fun demodReadReg(page: Int, addr: Int, len: Int): Int {
        val buf = ByteArray(len)
        val idx = page and 0x0f
        val vAddr = (addr shl 8) or 0x20
        val r = connection.controlTransfer(0xC0, 0, vAddr, idx, buf, len, 300)
        if (r < 0) return 0
        var v = 0
        for (i in 0 until len) {
            v = v or ((buf[i].toInt() and 0xff) shl (8 * i))
        }
        return v
    }

    private fun demodWriteReg(page: Int, addr: Int, value: Int, len: Int): Boolean {
        val buf = ByteArray(len)
        if (len == 1) {
            buf[0] = (value and 0xff).toByte()
        } else {
            buf[0] = ((value ushr 8) and 0xff).toByte()
            buf[1] = (value and 0xff).toByte()
        }
        val idx = 0x10 or (page and 0x0f)
        val vAddr = (addr shl 8) or 0x20
        val ok = connection.controlTransfer(0x40, 0, vAddr, idx, buf, len, 300) >= 0
        demodReadReg(0x0a, 0x01, 1)
        return ok
    }

    private fun i2cWrite(i2cAddr: Int, data: ByteArray): Boolean {
        val idx = (Rtl2832uHardware.BLOCK_IICB shl 8) or 0x10
        return connection.controlTransfer(0x40, 0, i2cAddr, idx, data, data.size, 300) >= 0
    }

    private fun i2cRead(i2cAddr: Int, len: Int): ByteArray? {
        val buf = ByteArray(len)
        val idx = Rtl2832uHardware.BLOCK_IICB shl 8
        val r = connection.controlTransfer(0xC0, 0, i2cAddr, idx, buf, len, 300)
        return if (r == len) buf else null
    }

    private fun i2cReadReg(i2cAddr: Int, reg: Int): Int {
        if (!i2cWrite(i2cAddr, byteArrayOf(reg.toByte()))) return -1
        val b = i2cRead(i2cAddr, 1) ?: return -1
        return b[0].toInt() and 0xff
    }
}
