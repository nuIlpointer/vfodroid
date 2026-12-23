package com.bandscope.sdr.settings

import kotlinx.serialization.Serializable

@Serializable
enum class SourceKind(val label: String) {
    USB_OTG("USB OTG (RTL2832U)"),
    RTL_TCP("RTL-TCP ネットワーク"),
    IQ_FILE("IQ ファイル再生"),
    SIMULATOR("内蔵 RF シミュレータ"),
}

@Serializable
enum class DemodMode(val nativeId: Int, val shortLabel: String, val defaultBwHz: Double) {
    WFM(0, "WFM", 180_000.0),
    NFM(1, "NFM", 12_500.0),
    AM(2, "AM", 10_000.0),
    USB(3, "USB", 2_800.0),
    LSB(4, "LSB", 2_800.0),
    CW(5, "CW", 500.0),
    RAW_OFF(6, "RAW", 24_000.0),
}

@Serializable
enum class WindowKind(val nativeId: Int, val label: String) {
    HANN(0, "Hann"),
    BLACKMAN_HARRIS(1, "Blackman-Harris"),
    FLAT_TOP(2, "Flat-Top"),
}

@Serializable
enum class WaterfallColormap(val label: String) {
    SLATE_AMBER("Slate / Amber"),
    VIRIDIS("Viridis"),
    STEEL("Steel Blue"),
    MONOCHROME("Monochrome"),
}

@Serializable
enum class ThemeMode(val label: String) {
    DARK("ダーク (Graphite)"),
    LIGHT("ライト (Graphite)"),
    SYSTEM("システム連動"),
}

@Serializable
enum class OrientationMode(val label: String) {
    AUTO("自動 (縦/横)"),
    PORTRAIT("縦画面固定"),
    LANDSCAPE("横画面固定"),
}

@Serializable
data class JrCustomChannel(
    val id: String,
    val label: String,
    val frequencyHz: Long,
    val format: String = "slotted", // "slotted" | "common"
    val enabled: Boolean = true,
)

@Serializable
data class AppSettings(
    // Input source
    val sourceKind: SourceKind = SourceKind.USB_OTG,
    val rtlTcpHost: String = "127.0.0.1",
    val rtlTcpPort: Int = 1234,
    val iqFilePath: String = "",
    val iqFileLoop: Boolean = true,

    // RF tuning
    val centerHz: Long = 352_603_125L,
    val vfoHz: Long = 352_625_000L,
    val sampleRateHz: Int = 240_000,
    val autoGain: Boolean = true,
    val gainDb: Double = 28.0,
    val ppm: Int = 0,
    val directSampling: Int = 0,
    val offsetTuning: Boolean = false,
    val biasTee: Boolean = false,
    val stepHz: Long = 6_250L,
    val gridSnapHz: Long = 6_250L,
    val demodMode: DemodMode = DemodMode.NFM,
    val bandwidthHz: Double = 12_500.0,

    // Spectrum & waterfall
    val fftSize: Int = 2048,
    val windowKind: WindowKind = WindowKind.BLACKMAN_HARRIS,
    val averaging: Float = 0.35f,
    val peakHold: Boolean = true,
    val dcRemove: Boolean = true,
    val dbMin: Float = -105f,
    val dbMax: Float = -15f,
    val colormap: WaterfallColormap = WaterfallColormap.SLATE_AMBER,
    val waterfallSpeed: Int = 1,
    val spectrumSplitRatio: Float = 0.48f,

    // Audio & recording
    val squelchDb: Float = -92f,
    val deemphasisUs: Int = 50,
    val audioGain: Float = 1.0f,
    val audioMuted: Boolean = false,
    val jrAudioPriority: Boolean = true,
    val jrRecordAudio: Boolean = true,
    val jrRecordDataMessages: Boolean = true,
    val jrRecordRawFrames: Boolean = false,
    val recordingTreeUri: String = "",
    val recordingFolderLabel: String = "",

    // Display & JR plugin
    val themeMode: ThemeMode = ThemeMode.DARK,
    val orientationMode: OrientationMode = OrientationMode.AUTO,
    val keepScreenAwake: Boolean = true,
    val showJrOverlay: Boolean = true,
    val jrPluginEnabled: Boolean = true,
    val jrPresetId: String = "east",
    val jrSimpleList: Boolean = true,
    val jrAutoSelectCall: Boolean = true,
    val jrAutoAcquire: Boolean = false,
    val jrAutoRecord: Boolean = false,
    val jrAutoRecordHangSec: Int = 5,
    val jrEnabledChannels: List<String> = emptyList(),
    val jrCustomFollowVfo: Boolean = true,
    val jrCustomVfoFormat: String = "slotted",
    val jrCustomChannels: List<JrCustomChannel> = emptyList(),
)
