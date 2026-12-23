package com.bandscope.sdr.desktop

import com.bandscope.sdr.platform.AudioOutput
import com.bandscope.sdr.platform.RecordingStore
import com.bandscope.sdr.platform.SdrPlatform
import com.bandscope.sdr.platform.UsbHost
import com.bandscope.sdr.platform.UsbHostListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

internal const val WINUSB_SETUP_HINT =
    "WinUSB ドライバーが必要です。Zadig で「Bulk-In, Interface (Interface 0)」に WinUSB を割り当ててください"

class WindowsSdrPlatform(private val dataDir: File = defaultDataDir()) : SdrPlatform {
    companion object {
        fun defaultDataDir(): File {
            System.getProperty("vfodroid.data.dir")?.let { return File(it) }
            val base = System.getenv("LOCALAPPDATA")?.let(::File)
                ?: File(System.getProperty("user.home"), "AppData/Local")
            return File(base, "VfoDroid")
        }
    }

    private val _session = MutableStateFlow<String?>(null)

    /** 受信セッションの説明。受信していなければ null */
    val session: StateFlow<String?> = _session.asStateFlow()

    override val settingsDir: File get() = dataDir
    override val recordingsDir: File = File(dataDir, "recordings")
    override val recordingsDirLabel: String get() = recordingsDir.path.replace('\\', '/')

    override val noUsbDeviceMessage: String
        get() = "RTL2832U USB デバイスが見つかりません (Windows 認識 USB: 0件)。USB ポートと接続を確認してください"

    override val usbAccessDeniedMessage: String get() = WINUSB_SETUP_HINT

    override val recordingStore: RecordingStore = FolderRecordingStore()

    override fun createUsbHost(listener: UsbHostListener): UsbHost = WindowsUsbHost(listener)

    override fun openAudioOutput(sampleRate: Int): AudioOutput? = WindowsAudioOutput.open(sampleRate)

    override fun raiseAudioThreadPriority() {
        Thread.currentThread().priority = Thread.MAX_PRIORITY
    }

    override fun startSession(subtitle: String) {
        _session.value = subtitle
    }

    override fun stopSession() {
        _session.value = null
    }
}
