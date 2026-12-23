package com.bandscope.sdr

import com.bandscope.sdr.desktop.WindowsSdrPlatform
import com.bandscope.sdr.platform.AudioOutput
import com.bandscope.sdr.platform.SdrPlatform
import com.bandscope.sdr.service.SdrController
import com.bandscope.sdr.settings.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** RTL-SDR を接続した PC でだけ実行する (環境変数 VFODROID_USB_TEST=1)。バイアスティーには触れない */
class UsbHardwareTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun receivesFromRealDongleAndSurvivesRetuneAndRestart() {
        assumeTrue(System.getenv("VFODROID_USB_TEST") == "1")
        val real = WindowsSdrPlatform(temp.newFolder("data"))
        val platform = object : SdrPlatform by real {
            override fun openAudioOutput(sampleRate: Int) = object : AudioOutput {
                override fun start() = Unit
                override fun write(samples: ShortArray, count: Int): Int {
                    Thread.sleep(count * 1000L / sampleRate)
                    return count
                }
                override fun pauseAndFlush() = Unit
                override fun release() = Unit
            }
        }
        val controller = SdrController(platform)
        try {
            assertEquals(1, controller.usbDevices.value.size)
            assertTrue(controller.usbDevices.value.first().hasPermission)
            assertEquals(SourceKind.USB_OTG, controller.settings.value.sourceKind)

            for (rate in listOf(240_000, 1_024_000, 2_400_000)) {
                controller.updateSettings { it.copy(sampleRateHz = rate, centerHz = 82_500_000L, vfoHz = 82_500_000L) }
                controller.startReceiving()
                val deadline = System.nanoTime() + 10_000_000_000L
                while (!controller.telemetry.value.running) {
                    check(System.nanoTime() < deadline) { "開始できません: ${controller.statusNotice.value}" }
                    Thread.sleep(20)
                }
                // 受信中の設定変更 (制御転送と Bulk 転送の並行)
                controller.updateSettings { it.copy(autoGain = false, gainDb = 28.0) }
                controller.updateSettings { it.copy(ppm = 5) }
                controller.tuneCenter(80_000_000L)
                controller.updateSettings { it.copy(autoGain = true, ppm = 0) }

                controller.startIqRecording()
                val t0 = System.nanoTime()
                Thread.sleep(3_000)
                val tele = controller.telemetry.value
                val elapsed = (System.nanoTime() - t0) / 1e9
                val measured = tele.iqRecSeconds / elapsed
                println("rate=$rate tuner=${controller.activeTunerName.value} ratio=${"%.3f".format(measured)} dropped=${tele.iqRecDropped}")
                assertNull(tele.error)
                assertTrue("実効レート比 $measured", measured in 0.9..1.1)
                assertEquals(0L, tele.iqRecDropped)
                val live = controller.spectrumFrame.value.liveDb
                assertTrue("信号なし", live.max() - live.min() > 3f)
                controller.stopReceiving()
                assertTrue(!controller.telemetry.value.running || run { Thread.sleep(200); !controller.telemetry.value.running })
            }
        } finally {
            controller.release()
        }
    }
}
