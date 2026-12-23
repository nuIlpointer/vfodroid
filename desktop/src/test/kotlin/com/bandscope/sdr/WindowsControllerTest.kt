package com.bandscope.sdr

import com.bandscope.sdr.desktop.WindowsSdrPlatform
import com.bandscope.sdr.platform.AudioOutput
import com.bandscope.sdr.platform.SdrPlatform
import com.bandscope.sdr.platform.UsbDeviceInfo
import com.bandscope.sdr.platform.UsbHost
import com.bandscope.sdr.platform.UsbHostListener
import com.bandscope.sdr.service.SdrController
import com.bandscope.sdr.settings.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** 実際の DLL を読み込み、USB とスピーカー以外を通しで動かす */
class WindowsControllerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val audioSamples = AtomicLong()

    private fun platform(real: WindowsSdrPlatform) = object : SdrPlatform by real {
        override fun createUsbHost(listener: UsbHostListener) = object : UsbHost {
            override fun register() = Unit
            override fun unregister() = Unit
            override fun listAllDevices() = emptyList<UsbDeviceInfo>()
            override fun hasPermission(device: UsbDeviceInfo) = false
            override fun requestPermission(device: UsbDeviceInfo) = Unit
            override fun openConnection(device: UsbDeviceInfo) = error("unused")
        }

        override fun openAudioOutput(sampleRate: Int) = object : AudioOutput {
            override fun start() = Unit
            override fun write(samples: ShortArray, count: Int): Int {
                Thread.sleep(count * 1000L / sampleRate)
                audioSamples.addAndGet(count.toLong())
                return count
            }
            override fun pauseAndFlush() = Unit
            override fun release() = Unit
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timeout: $what" }
            Thread.sleep(20)
        }
    }

    @Test
    fun simulatorRecordingExportAndPlaybackWorkEndToEnd() {
        val real = WindowsSdrPlatform(temp.newFolder("データ"))
        val dest = temp.newFolder("保存先")
        val controller = SdrController(platform(real))
        try {
            assertEquals(listOf("east", "central", "west").size, controller.jrPresets.value.size)
            controller.updateSettings { it.copy(sourceKind = SourceKind.SIMULATOR) }
            controller.setRecordingFolder(dest.path, "保存先")
            controller.startReceiving()
            waitFor("running") { controller.telemetry.value.running }
            assertNotNull(real.session.value)
            waitFor("spectrum") { controller.spectrumFrame.value.liveDb.any { it > -80f } }
            waitFor("waterfall") { controller.getWaterfallSnapshot().size > 5 }
            waitFor("audio") { audioSamples.get() > 4_800 }

            controller.startIqRecording()
            waitFor("iq recording") { controller.telemetry.value.iqRecSeconds > 0.3 }
            controller.startJrRecording()
            waitFor("jr recording") { controller.jrSnapshot.value.recording.isManualRecording }
            controller.stopReceiving()
            waitFor("export") { dest.list()!!.count { !it.startsWith(".") } == 2 }

            val iq = dest.walk().first { it.extension == "wav" && it.parentFile.name.startsWith("iq-") }
            assertTrue(iq.length() > 44)
            controller.updateSettings { it.copy(sourceKind = SourceKind.IQ_FILE, iqFilePath = iq.path) }
            controller.startReceiving()
            waitFor("playback") { controller.telemetry.value.running }
            assertNull(controller.telemetry.value.error)
            assertEquals(iq.name, controller.activeTunerName.value)
        } finally {
            controller.release()
        }
        assertNull(real.session.value)
        assertTrue(File(real.settingsDir, "settings.json").isFile)
    }
}
