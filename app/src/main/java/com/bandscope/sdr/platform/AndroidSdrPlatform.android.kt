package com.bandscope.sdr.platform

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.bandscope.sdr.service.AndroidRecordingStore
import com.bandscope.sdr.service.SdrController
import com.bandscope.sdr.service.SdrForegroundService
import com.bandscope.sdr.usb.UsbPermissionManager
import java.io.File

class AndroidSdrPlatform(private val appContext: Context) : SdrPlatform {
    companion object {
        @Volatile
        private var instance: SdrController? = null

        /** Activity と Service が共有するコントローラ */
        fun controller(context: Context): SdrController {
            return instance ?: synchronized(this) {
                instance ?: SdrController(AndroidSdrPlatform(context.applicationContext)).also { instance = it }
            }
        }
    }

    override val settingsDir: File get() = appContext.filesDir

    override val recordingsDir: File
        get() = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "recordings")

    override val recordingsDirLabel: String
        get() = "Android/data/${appContext.packageName}/files/recordings"

    override val noUsbDeviceMessage: String
        get() = "RTL2832U USB デバイスが見つかりません (Android 認識 USB: 0件)。OTG ポート・給電を確認してください"

    override val usbAccessDeniedMessage: String
        get() = "USB デバイスのアクセス権限が拒否されました"

    override val recordingStore: RecordingStore = AndroidRecordingStore(appContext)

    override fun createUsbHost(listener: UsbHostListener): UsbHost = UsbPermissionManager(appContext, listener)

    override fun raiseAudioThreadPriority() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
    }

    override fun startSession(subtitle: String) = SdrForegroundService.start(appContext, subtitle)

    override fun stopSession() = SdrForegroundService.stop(appContext)

    override fun openAudioOutput(sampleRate: Int): AudioOutput? {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)
        val candidates = listOf(maxOf(minBuf * 3, 16_384), minBuf * 2, minBuf).distinct()
        for (bufBytes in candidates) {
            val candidate = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufBytes)
                    .build()
            }.getOrNull()
            if (candidate != null) {
                if (candidate.state == AudioTrack.STATE_INITIALIZED) {
                    return AndroidAudioOutput(candidate)
                }
                runCatching { candidate.release() }
            }
        }
        return null
    }
}

private class AndroidAudioOutput(private val track: AudioTrack) : AudioOutput {
    override fun start() = track.play()

    override fun write(samples: ShortArray, count: Int): Int =
        track.write(samples, 0, count, AudioTrack.WRITE_BLOCKING)

    override fun pauseAndFlush() {
        runCatching {
            track.pause()
            track.flush()
        }
    }

    override fun release() {
        pauseAndFlush()
        runCatching { track.stop() }
        runCatching { track.release() }
    }
}
