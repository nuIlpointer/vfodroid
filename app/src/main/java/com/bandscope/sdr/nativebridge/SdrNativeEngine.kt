package com.bandscope.sdr.nativebridge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class StreamTelemetry(
    val running: Boolean = false,
    @SerialName("source_kind") val sourceKind: Int = 3,
    @SerialName("sample_rate") val sampleRate: Double = 240_000.0,
    @SerialName("center_hz") val centerHz: Double = 352_603_125.0,
    val progress: Double = 0.0,
    val error: String? = null,
    @SerialName("channel_dbfs") val channelDbfs: Float = -90f,
    @SerialName("squelch_open") val squelchOpen: Boolean = false,
    @SerialName("iq_recording") val iqRecording: Boolean = false,
    @SerialName("iq_rec_seconds") val iqRecSeconds: Double = 0.0,
    @SerialName("iq_rec_bytes") val iqRecBytes: Long = 0L,
    @SerialName("iq_rec_dropped") val iqRecDropped: Long = 0L,
)

@Serializable
data class JrDataStats(
    @SerialName("valid_frames") val validFrames: Long = 0,
    @SerialName("corrected_frames") val correctedFrames: Long = 0,
    @SerialName("rejected_frames") val rejectedFrames: Long = 0,
    @SerialName("rejected_messages") val rejectedMessages: Long = 0,
)

@Serializable
data class JrMessageField(
    val field: String = "",
    val value: String = "",
    val english: String? = null,
)

@Serializable
data class JrDataMessage(
    val kind: String = "",
    val identity: String = "",
    val timestamp: String? = null,
    val fields: List<JrMessageField> = emptyList(),
    @SerialName("raw_hex") val rawHex: String = "",
    @SerialName("first_bit") val firstBit: Long = 0,
    @SerialName("last_bit") val lastBit: Long = 0,
)

@Serializable
data class JrReceivedMessage(
    val message: JrDataMessage = JrDataMessage(),
    val receptions: Long = 1,
)

@Serializable
data class JrOperationRow(
    val line: String = "",
    val delayed: Int? = null,
    @SerialName("on_line") val onLine: Int? = null,
    @SerialName("delay_classes") val delayClasses: List<Int?> = emptyList(),
    @SerialName("max_delay_min") val maxDelayMin: Int? = null,
    @SerialName("train_no") val trainNo: String? = null,
    @SerialName("raw_hex") val rawHex: String = "",
)

@Serializable
data class JrOperationSummary(
    val rows: List<JrOperationRow> = emptyList(),
    @SerialName("prefix_hex") val prefixHex: String = "",
    @SerialName("expanded_hex") val expandedHex: String = "",
    @SerialName("prefix_sum_matches") val prefixSumMatches: Boolean = false,
)

@Serializable
data class JrOperationReception(
    @SerialName("first_received_at") val firstReceivedAt: String = "",
    @SerialName("last_received_at") val lastReceivedAt: String = "",
    val receptions: Long = 0,
    val summary: JrOperationSummary = JrOperationSummary(),
)

@Serializable
data class JrChannelStatus(
    val id: String = "",
    val label: String = "",
    @SerialName("frequency_hz") val frequencyHz: Double = 0.0,
    val format: String = "",
    @SerialName("in_band") val inBand: Boolean = false,
    @SerialName("carrier_locked") val carrierLocked: Boolean = false,
    @SerialName("frame_locked") val frameLocked: Boolean = false,
    @SerialName("input_dbfs") val inputDbfs: Double = -120.0,
    @SerialName("evm_percent") val evmPercent: Double = 0.0,
    @SerialName("frequency_error_hz") val frequencyErrorHz: Double = 0.0,
    val frames: Long = 0,
    @SerialName("synchronized_frames") val synchronizedFrames: Long = 0,
    @SerialName("voice_frames") val voiceFrames: Long = 0,
    @SerialName("rejected_voice") val rejectedVoice: Long = 0,
    @SerialName("corrected_bits") val correctedBits: Long = 0,
    @SerialName("audio_frames") val audioFrames: Long = 0,
    val data: JrDataStats = JrDataStats(),
    @SerialName("dropped_blocks") val droppedBlocks: Long = 0,
    @SerialName("audio_drops") val audioDrops: Long = 0,
    val messages: List<JrReceivedMessage> = emptyList(),
    @SerialName("operation_monitor") val operationMonitor: JrOperationReception? = null,
    val auto: Boolean = false,
)

@Serializable
data class JrRecordingStatus(
    val state: String = "idle",
    val directory: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("finished_at") val finishedAt: String? = null,
    val files: Long = 0,
    @SerialName("pcm_samples") val pcmSamples: Long = 0,
    @SerialName("raw_frames") val rawFrames: Long = 0,
    @SerialName("data_messages") val dataMessages: Long = 0,
    val error: String? = null,
    val auto: Boolean = false,
    @SerialName("auto_sessions") val autoSessions: Long = 0,
) {
    /** 手動録音中か (自動録音の待機・録音中は含まない) */
    val isManualRecording: Boolean get() = state == "recording" && !auto
}

@Serializable
data class JrScanStatus(
    val active: Boolean = false,
    val carriers: Int = 0,
    @SerialName("probing_hz") val probingHz: List<Double> = emptyList(),
)

@Serializable
data class JrSnapshot(
    val enabled: Boolean = false,
    @SerialName("active_preset_id") val activePresetId: String = "east",
    @SerialName("active_preset_label") val activePresetLabel: String = "",
    val running: Boolean = false,
    @SerialName("input_rate") val inputRate: Double = 240_000.0,
    @SerialName("input_center_hz") val inputCenterHz: Double = 352_603_125.0,
    @SerialName("effective_rate") val effectiveRate: Double = 240_000.0,
    @SerialName("effective_center_hz") val effectiveCenterHz: Double = 352_603_125.0,
    val decimation: Int = 1,
    @SerialName("auto_select_call") val autoSelectCall: Boolean = true,
    @SerialName("pinned_channel") val pinnedChannel: String? = null,
    @SerialName("selected_channel") val selectedChannel: String? = null,
    @SerialName("active_calls") val activeCalls: List<String> = emptyList(),
    val constellation: List<List<Float>> = emptyList(),
    @SerialName("evm_percent") val evmPercent: Double = 0.0,
    val channels: List<JrChannelStatus> = emptyList(),
    @SerialName("operation_monitor") val operationMonitor: JrOperationReception? = null,
    val recording: JrRecordingStatus = JrRecordingStatus(),
    val error: String? = null,
    @SerialName("auto_acquire") val autoAcquire: Boolean = false,
    @SerialName("acquired_group") val acquiredGroup: String? = null,
    @SerialName("acquired_channels") val acquiredChannels: List<String> = emptyList(),
    val scan: JrScanStatus = JrScanStatus(),
    @SerialName("auto_recorded") val autoRecorded: List<String> = emptyList(),
)

@Serializable
data class JrChannelConfig(
    val id: String = "",
    val label: String = "",
    @SerialName("frequency_hz") val frequencyHz: Double = 0.0,
    val format: String = "slotted",
)

@Serializable
data class JrRoute(
    val id: String = "",
    val line: String = "",
    val section: String = "",
    val designation: String = "",
    @SerialName("voice_hz") val voiceHz: List<Long> = emptyList(),
    @SerialName("data_hz") val dataHz: Long = 0L,
    val note: String = "",
)

@Serializable
data class JrReceivePreset(
    val id: String = "",
    val label: String = "",
    val region: String = "east",
    @SerialName("center_hz") val centerHz: Double = 352_603_125.0,
    @SerialName("sample_rate") val sampleRate: Double = 240_000.0,
    val note: String = "",
    @SerialName("channel_notes") val channelNotes: Map<String, String> = emptyMap(),
    val channels: List<JrChannelConfig> = emptyList(),
    val routes: List<JrRoute> = emptyList(),
)

object SdrNativeEngine {
    init {
        System.loadLibrary("bandscope_engine")
    }

    external fun nativeCreate(): Long
    external fun nativeDestroy(ptr: Long)

    external fun nativeConfigureSpectrum(
        ptr: Long,
        fftSize: Int,
        windowKind: Int,
        averaging: Float,
        peakHold: Boolean,
        dcRemove: Boolean,
    )

    external fun nativeResetPeakHold(ptr: Long)

    external fun nativeConfigureDemod(
        ptr: Long,
        vfoOffsetHz: Double,
        mode: Int,
        bandwidthHz: Double,
        squelchDb: Float,
        deemphasisUs: Int,
        audioGain: Float,
        jrAudioPriority: Boolean,
    )

    external fun nativeStartExternalUsb(ptr: Long, sampleRate: Double, centerHz: Double)
    external fun nativeUpdateStreamCenter(ptr: Long, sampleRate: Double, centerHz: Double)
    external fun nativeUpdateRtlTcpRfParams(
        ptr: Long,
        gainDb: Double,
        ppm: Int,
        directSampling: Int,
        offsetTuning: Boolean,
        biasTee: Boolean,
    )
    external fun nativeFeedCu8(ptr: Long, data: ByteArray, length: Int)
    external fun nativeNotifyDiscontinuity(ptr: Long)

    external fun nativeStartRtlTcp(
        ptr: Long,
        host: String,
        port: Int,
        sampleRate: Int,
        centerHz: Long,
        gainDb: Double,
        ppm: Int,
        directSampling: Int,
        offsetTuning: Boolean,
        biasTee: Boolean,
    ): String

    external fun nativeStartIqFile(
        ptr: Long,
        path: String,
        fallbackRate: Double,
        centerHz: Double,
        loopFile: Boolean,
    ): String

    external fun nativeStartSimulator(ptr: Long, sampleRate: Double, centerHz: Double)
    external fun nativeStopSource(ptr: Long)

    external fun nativeReadSpectrum(
        ptr: Long,
        liveOut: FloatArray,
        peakOut: FloatArray,
        bins: Int,
        viewStart: Float,
        viewEnd: Float,
    ): Int

    external fun nativeReadAudio(ptr: Long, pcmOut: ShortArray, maxSamples: Int): Int
    external fun nativeGetStreamTelemetryJson(ptr: Long): String

    external fun nativeGetJrPresetsJson(ptr: Long): String
    external fun nativeLoadJrExternalPresetsJson(ptr: Long, jsonText: String): String
    external fun nativeResetJrPresets(ptr: Long): String

    external fun nativeSetJrConfig(
        ptr: Long,
        enabled: Boolean,
        presetId: String,
        enabledChannelsCsv: String,
        autoSelectCall: Boolean,
        pinnedChannel: String,
    )

    external fun nativeSetJrCustomChannelsJson(ptr: Long, channelsJson: String)

    /** recordDir が空なら音声トリガー録音は無効 */
    external fun nativeSetJrAutoMode(
        ptr: Long,
        autoAcquire: Boolean,
        recordDir: String,
        rawFrames: Boolean,
        dataMessages: Boolean,
        hangSeconds: Int,
    )

    external fun nativePollJrSnapshotJson(ptr: Long): String

    external fun nativeStartJrRecording(
        ptr: Long,
        dirPath: String,
        audio: Boolean,
        rawFrames: Boolean,
        dataMessages: Boolean,
    ): String

    external fun nativeStopJrRecording(ptr: Long): String

    external fun nativeStartIqRecording(
        ptr: Long,
        dirPath: String,
        centerHz: Double,
        sampleRate: Double,
    ): String

    external fun nativeStopIqRecording(ptr: Long): String
}
