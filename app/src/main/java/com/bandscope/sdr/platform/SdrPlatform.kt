package com.bandscope.sdr.platform

import com.bandscope.sdr.service.RecordingExporter
import java.io.File

/** [com.bandscope.sdr.service.SdrController] が OS に依頼する処理。Android 版と Windows 版がそれぞれ実装する。 */
interface SdrPlatform {
    /** settings.json / custom_presets.json の置き場所 */
    val settingsDir: File

    /** 録音の一次保存先 (直下に jrd / iq を作る) */
    val recordingsDir: File

    /** 画面に出す [recordingsDir] の表記 */
    val recordingsDirLabel: String

    /** USB 機器が 1 台も見つからないときの案内 */
    val noUsbDeviceMessage: String

    /** USB 機器へのアクセスが許可されなかったときの案内 */
    val usbAccessDeniedMessage: String

    val recordingStore: RecordingStore

    fun createUsbHost(listener: UsbHostListener): UsbHost

    /** 48 kHz などのモノラル PCM16 出力を開く。使えるデバイスがなければ null */
    fun openAudioOutput(sampleRate: Int): AudioOutput?

    /** 音声スレッドの先頭で呼ばれる */
    fun raiseAudioThreadPriority()

    /** 受信中の常駐 (Android: フォアグラウンドサービス / Windows: タスクトレイ) を開始する */
    fun startSession(subtitle: String)

    fun stopSession()
}

interface AudioOutput {
    fun start()

    /** 書き込めるまでブロックする。負値は回復にデバイスの開き直しが必要なエラー */
    fun write(samples: ShortArray, count: Int): Int

    /** 別スレッドからも呼べる。溜まっている音を捨てて直ちに止める */
    fun pauseAndFlush()

    fun release()
}

/** ユーザーが選んだ録音の保存先への書き出し */
interface RecordingStore {
    fun isValidLocation(location: String): Boolean

    fun exportSession(sessionDir: File, location: String): Result<RecordingExporter.ExportSummary>

    fun existingSessionNames(location: String): Set<String>
}

interface UsbDeviceInfo {
    /** 接続中の機器を一意に識別する名前 */
    val deviceName: String
    val vendorId: Int
    val productId: Int
    val productName: String?
    val hasBulkInEndpoint: Boolean
}

interface UsbHostListener {
    fun onDeviceAttached(device: UsbDeviceInfo?)
    fun onDeviceDetached(device: UsbDeviceInfo?)
    fun onPermissionGranted(device: UsbDeviceInfo)
    fun onPermissionDenied(device: UsbDeviceInfo)
}

interface UsbHost {
    fun register()
    fun unregister()
    fun listAllDevices(): List<UsbDeviceInfo>
    fun hasPermission(device: UsbDeviceInfo): Boolean
    fun requestPermission(device: UsbDeviceInfo)

    /** 開けなければ理由つきの例外を投げる */
    fun openConnection(device: UsbDeviceInfo): UsbConnection
}

interface UsbConnection {
    val manufacturerName: String?
    val productName: String?

    /** Bulk-IN を持つインターフェースを占有する */
    fun claimBulkInterface()

    /** 転送バイト数、失敗時は負値 */
    fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray,
        length: Int,
        timeoutMs: Int,
    ): Int

    fun openBulkStream(packetSize: Int, queueDepth: Int): UsbBulkStream

    fun close()
}

/** 複数の転送を先行して積んだ Bulk-IN ストリーム。1 本のスレッドから使う */
interface UsbBulkStream {
    /** 受信バイト数 (0 もあり得る)。[timeoutMs] 以内に届かなければ [TIMEOUT]、切断時は例外 */
    fun read(buffer: ByteArray, timeoutMs: Long): Int

    fun close()

    companion object {
        const val TIMEOUT = -1
    }
}
