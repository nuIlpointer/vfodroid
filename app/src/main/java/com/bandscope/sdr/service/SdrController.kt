package com.bandscope.sdr.service

import android.content.Context
import android.hardware.usb.UsbDevice
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Process
import com.bandscope.sdr.nativebridge.JrReceivePreset
import com.bandscope.sdr.nativebridge.JrSnapshot
import com.bandscope.sdr.nativebridge.SdrNativeEngine
import com.bandscope.sdr.nativebridge.StreamTelemetry
import com.bandscope.sdr.plugin.JrDigitalPluginHelper
import com.bandscope.sdr.presets.FrequencyPreset
import com.bandscope.sdr.presets.PresetCategory
import com.bandscope.sdr.presets.PresetRepository
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.settings.DemodMode
import com.bandscope.sdr.settings.JrCustomChannel
import com.bandscope.sdr.settings.SettingsRepository
import com.bandscope.sdr.settings.SourceKind
import com.bandscope.sdr.usb.Rtl2832uHardware
import com.bandscope.sdr.usb.RtlSdrUsbDriver
import com.bandscope.sdr.usb.UsbPermissionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

data class UsbDeviceSummary(
    val deviceName: String,
    val label: String,
    val vendorId: Int,
    val productId: Int,
    val hasPermission: Boolean,
    val device: UsbDevice,
    val isKnownRtl: Boolean = true,
    val hasBulkIn: Boolean = true,
)

data class SpectrumFrame(
    val bins: Int = SPECTRUM_BINS,
    val liveDb: FloatArray = FloatArray(SPECTRUM_BINS) { -105f },
    val peakDb: FloatArray = FloatArray(SPECTRUM_BINS) { -105f },
    val centerHz: Long = 352_603_125L,
    val sampleRateHz: Int = 240_000,
    val vfoHz: Long = 352_625_000L,
    val seq: Long = 0L,
) {
    companion object {
        const val SPECTRUM_BINS = 512
        const val WATERFALL_HISTORY = 240
    }
}

class SdrController private constructor(private val appContext: Context) {
    companion object {
        @Volatile
        private var instance: SdrController? = null

        fun getInstance(context: Context): SdrController {
            return instance ?: synchronized(this) {
                instance ?: SdrController(context.applicationContext).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    private val settingsRepo = SettingsRepository(File(appContext.filesDir, "settings.json"))
    private val presetRepo = PresetRepository(File(appContext.filesDir, "custom_presets.json"))

    private val enginePtr: Long = SdrNativeEngine.nativeCreate()

    private val _settings = MutableStateFlow(settingsRepo.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _telemetry = MutableStateFlow(StreamTelemetry())
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _jrSnapshot = MutableStateFlow(JrSnapshot())
    val jrSnapshot: StateFlow<JrSnapshot> = _jrSnapshot.asStateFlow()

    private val _jrPresets = MutableStateFlow<List<JrReceivePreset>>(emptyList())
    val jrPresets: StateFlow<List<JrReceivePreset>> = _jrPresets.asStateFlow()

    private val _frequencyPresets = MutableStateFlow(presetRepo.loadAllPresets())
    val frequencyPresets: StateFlow<List<FrequencyPreset>> = _frequencyPresets.asStateFlow()

    private val _usbDevices = MutableStateFlow<List<UsbDeviceSummary>>(emptyList())
    val usbDevices: StateFlow<List<UsbDeviceSummary>> = _usbDevices.asStateFlow()

    private val _allUsbDevices = MutableStateFlow<List<UsbDeviceSummary>>(emptyList())
    val allUsbDevices: StateFlow<List<UsbDeviceSummary>> = _allUsbDevices.asStateFlow()

    private val _selectedUsbDeviceName = MutableStateFlow<String?>(null)
    val selectedUsbDeviceName: StateFlow<String?> = _selectedUsbDeviceName.asStateFlow()

    private val _activeTunerName = MutableStateFlow("未接続")
    val activeTunerName: StateFlow<String> = _activeTunerName.asStateFlow()

    private val _usbGainSteps = MutableStateFlow<List<Double>>(emptyList())
    val usbGainSteps: StateFlow<List<Double>> = _usbGainSteps.asStateFlow()

    private val _spectrumFrame = MutableStateFlow(SpectrumFrame())
    val spectrumFrame: StateFlow<SpectrumFrame> = _spectrumFrame.asStateFlow()

    // Ring buffer of recent waterfall spectrum slices preserved across orientation switches
    private val waterfallHistory = ArrayDeque<FloatArray>(SpectrumFrame.WATERFALL_HISTORY)
    private val waterfallLock = Any()

    private val _statusNotice = MutableStateFlow<String?>(null)
    val statusNotice: StateFlow<String?> = _statusNotice.asStateFlow()

    private val _viewZoom = MutableStateFlow(0f to 1f)
    val viewZoom: StateFlow<Pair<Float, Float>> = _viewZoom.asStateFlow()

    private var usbDriver: RtlSdrUsbDriver? = null
    private var pendingUsbStart = false
    private var lastAttachedDevice: UsbDevice? = null
    private val usbOpening = AtomicBoolean(false)

    @Volatile
    private var activeRecordingDirPath: String? = null
    @Volatile
    private var activeIqRecordingDirPath: String? = null
    @Volatile
    private var jrPinnedChannel: String = ""

    private val audioRunning = AtomicBoolean(false)
    private var audioThread: Thread? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    private var pollJob: Job? = null
    private val exportedAutoSessions = HashSet<String>()
    private var seqCounter = 0L
    private var waterfallTick = 0

    private val usbManager = UsbPermissionManager(
        context = appContext,
        onDeviceAttached = { dev -> onUsbDeviceAttached(dev) },
        onDeviceDetached = { dev -> onUsbDeviceDetached(dev) },
        onPermissionGranted = { dev ->
            onUsbDeviceAttached(dev)
            if (pendingUsbStart) {
                pendingUsbStart = false
                startUsbWithDevice(dev)
            }
        },
        onPermissionDenied = {
            pendingUsbStart = false
            _statusNotice.value = "USB デバイスのアクセス権限が拒否されました"
        },
    )

    init {
        usbManager.register()
        refreshUsbDevices(autoSelectUsb = true)
        val rawJr = SdrNativeEngine.nativeGetJrPresetsJson(enginePtr)
        _jrPresets.value = JrDigitalPluginHelper.parsePresets(rawJr)
        syncAllSettingsToNative(_settings.value)
        startPollLoop()
    }

    fun getWaterfallSnapshot(): List<FloatArray> = synchronized(waterfallLock) {
        waterfallHistory.toList()
    }

    fun clearNotice() {
        _statusNotice.value = null
    }

    fun onUsbDeviceAttached(device: UsbDevice?) {
        if (device != null) {
            lastAttachedDevice = device
        }
        refreshUsbDevices(autoSelectUsb = true)
    }

    fun onUsbDeviceDetached(device: UsbDevice?) {
        val detachedName = device?.deviceName
        if (detachedName == null || lastAttachedDevice?.deviceName == detachedName) {
            lastAttachedDevice = null
        }
        if (detachedName != null && _selectedUsbDeviceName.value == detachedName) {
            _selectedUsbDeviceName.value = null
        }
        refreshUsbDevices(autoSelectUsb = false)
    }

    fun selectUsbDevice(deviceName: String?) {
        _selectedUsbDeviceName.value = deviceName
    }

    fun refreshUsbDevices(autoSelectUsb: Boolean = false) {
        val merged = LinkedHashMap<String, UsbDevice>()
        for (dev in usbManager.listAllDevices()) {
            merged[dev.deviceName] = dev
        }
        lastAttachedDevice?.let { attached ->
            if (attached.deviceName !in merged) {
                merged[attached.deviceName] = attached
            }
        }
        val allSummaries = merged.values.map { dev ->
            val product = runCatching { dev.productName }.getOrNull()?.takeIf { it.isNotBlank() }
            val idTag = "%04x:%04x".format(dev.vendorId, dev.productId)
            val known = Rtl2832uHardware.isSupportedDevice(dev) ||
                dev.deviceName == lastAttachedDevice?.deviceName
            val bulkIn = Rtl2832uHardware.hasBulkInEndpoint(dev)
            val label = product ?: if (known) "RTL2832U ($idTag)" else "USB ($idTag)"
            UsbDeviceSummary(
                deviceName = dev.deviceName,
                label = label,
                vendorId = dev.vendorId,
                productId = dev.productId,
                hasPermission = usbManager.hasPermission(dev),
                device = dev,
                isKnownRtl = known,
                hasBulkIn = bulkIn,
            )
        }
        val compatible = allSummaries.filter { it.isKnownRtl }
        _allUsbDevices.value = allSummaries
        _usbDevices.value = compatible
        if (autoSelectUsb && compatible.isNotEmpty() && !_telemetry.value.running && _settings.value.sourceKind != SourceKind.USB_OTG) {
            updateSettings { it.copy(sourceKind = SourceKind.USB_OTG) }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val prev = _settings.value
        val next = transform(prev)
        if (prev == next) return
        _settings.value = next
        settingsRepo.save(next)
        syncAllSettingsToNative(next, prev)
        if (prev.sourceKind != next.sourceKind && _telemetry.value.running) {
            stopReceiving()
            startReceiving()
        }
    }

    private fun syncAllSettingsToNative(s: AppSettings, prev: AppSettings? = null) {
        SdrNativeEngine.nativeConfigureSpectrum(
            enginePtr,
            s.fftSize,
            s.windowKind.nativeId,
            s.averaging,
            s.peakHold,
            s.dcRemove,
        )

        var usbRealRate: Double? = null
        usbDriver?.let { drv ->
            if (prev == null || prev.sampleRateHz != s.sampleRateHz) {
                usbRealRate = drv.setSampleRate(s.sampleRateHz)
            }
            if (prev == null || prev.centerHz != s.centerHz) {
                drv.setCenterFrequency(s.centerHz)
            }
            if (prev == null || prev.autoGain != s.autoGain || prev.gainDb != s.gainDb) {
                drv.setGain(!s.autoGain, s.gainDb)
            }
            if (prev == null || prev.ppm != s.ppm) {
                usbRealRate = drv.setPpm(s.ppm)
            }
            if (prev == null || prev.directSampling != s.directSampling) {
                drv.setDirectSampling(s.directSampling)
            }
            if (prev == null || prev.offsetTuning != s.offsetTuning) {
                drv.setOffsetTuning(s.offsetTuning)
            }
            if (prev == null || prev.biasTee != s.biasTee) {
                drv.setBiasTee(s.biasTee)
            }
        }

        val streamParamsChanged = prev == null ||
            prev.centerHz != s.centerHz ||
            prev.sampleRateHz != s.sampleRateHz ||
            usbRealRate != null

        if (streamParamsChanged) {
            SdrNativeEngine.nativeUpdateStreamCenter(
                enginePtr,
                usbRealRate ?: s.sampleRateHz.toDouble(),
                s.centerHz.toDouble(),
            )
        }

        val vfoOffset = (s.vfoHz - s.centerHz).toDouble()
        SdrNativeEngine.nativeConfigureDemod(
            enginePtr,
            vfoOffset,
            s.demodMode.nativeId,
            s.bandwidthHz,
            s.squelchDb,
            s.deemphasisUs,
            if (s.audioMuted) 0f else s.audioGain,
            s.jrAudioPriority,
        )

        if (s.sourceKind == SourceKind.RTL_TCP && _telemetry.value.running && (
                prev == null ||
                prev.autoGain != s.autoGain ||
                prev.gainDb != s.gainDb ||
                prev.ppm != s.ppm ||
                prev.directSampling != s.directSampling ||
                prev.offsetTuning != s.offsetTuning ||
                prev.biasTee != s.biasTee
            )
        ) {
            SdrNativeEngine.nativeUpdateRtlTcpRfParams(
                enginePtr,
                if (s.autoGain) -999.0 else s.gainDb,
                s.ppm,
                s.directSampling,
                s.offsetTuning,
                s.biasTee,
            )
        }

        val shouldSyncCustom = prev == null ||
            s.jrPresetId == JrDigitalPluginHelper.CUSTOM_PRESET_ID ||
            prev.jrPresetId == JrDigitalPluginHelper.CUSTOM_PRESET_ID ||
            prev.jrCustomChannels != s.jrCustomChannels ||
            prev.jrCustomFollowVfo != s.jrCustomFollowVfo ||
            prev.jrCustomVfoFormat != s.jrCustomVfoFormat ||
            (s.jrCustomFollowVfo && prev.vfoHz != s.vfoHz)
        if (shouldSyncCustom) {
            val effective = JrDigitalPluginHelper.buildEffectiveCustomChannels(s)
            SdrNativeEngine.nativeSetJrCustomChannelsJson(
                enginePtr,
                JrDigitalPluginHelper.encodeCustomChannelsJson(effective),
            )
        }

        SdrNativeEngine.nativeSetJrAutoMode(
            enginePtr,
            s.jrAutoAcquire,
            if (s.jrAutoRecord) recordingStagingRoot().apply { mkdirs() }.absolutePath else "",
            s.jrRecordRawFrames,
            s.jrRecordDataMessages,
            s.jrAutoRecordHangSec,
        )

        val csv = s.jrEnabledChannels.joinToString(",")
        SdrNativeEngine.nativeSetJrConfig(
            enginePtr,
            s.jrPluginEnabled,
            s.jrPresetId,
            csv,
            s.jrAutoSelectCall,
            jrPinnedChannel,
        )
    }

    fun setZoomSpan(start: Float, end: Float) {
        val s = start.coerceIn(0f, 0.96f)
        val e = end.coerceIn(s + 0.04f, 1f)
        _viewZoom.value = s to e
    }

    fun resetZoom() {
        _viewZoom.value = 0f to 1f
    }

    fun resetPeakHold() {
        SdrNativeEngine.nativeResetPeakHold(enginePtr)
    }

    fun tuneVfo(newVfoHz: Long, recenterIfOutside: Boolean = true) {
        val clamped = newVfoHz.coerceIn(100_000L, 1_766_000_000L)
        updateSettings { cur ->
            val halfSpan = (cur.sampleRateHz * 0.44).toLong()
            val nextCenter = if (recenterIfOutside && kotlin.math.abs(clamped - cur.centerHz) > halfSpan) {
                clamped
            } else {
                cur.centerHz
            }
            cur.copy(vfoHz = clamped, centerHz = nextCenter)
        }
    }

    fun stepVfo(direction: Int) {
        val cur = _settings.value
        val step = cur.stepHz.coerceAtLeast(100L)
        val snapped = if (cur.gridSnapHz > 0L) {
            ((cur.vfoHz + direction * step).toDouble() / cur.gridSnapHz).roundToLong() * cur.gridSnapHz
        } else {
            cur.vfoHz + direction * step
        }
        tuneVfo(snapped)
    }

    fun tuneCenter(newCenterHz: Long) {
        val clamped = newCenterHz.coerceIn(100_000L, 1_766_000_000L)
        updateSettings { cur ->
            val halfSpan = (cur.sampleRateHz * 0.45).toLong()
            val vfo = cur.vfoHz.coerceIn(clamped - halfSpan, clamped + halfSpan)
            cur.copy(centerHz = clamped, vfoHz = vfo)
        }
    }

    fun toggleReceiving() {
        if (_telemetry.value.running) {
            stopReceiving()
            SdrForegroundService.stop(appContext)
        } else {
            startReceiving()
        }
    }

    fun startReceiving() {
        val s = _settings.value
        _statusNotice.value = null
        when (s.sourceKind) {
            SourceKind.SIMULATOR -> {
                closeUsbDriver()
                SdrNativeEngine.nativeStartSimulator(
                    enginePtr,
                    s.sampleRateHz.toDouble(),
                    s.centerHz.toDouble(),
                )
                _activeTunerName.value = "内蔵シミュレータ"
                startAudioThread()
                SdrForegroundService.start(appContext, "シミュレータ受信中 (${formatMhz(s.centerHz)} MHz)")
            }

            SourceKind.RTL_TCP -> {
                closeUsbDriver()
                val err = SdrNativeEngine.nativeStartRtlTcp(
                    enginePtr,
                    s.rtlTcpHost,
                    s.rtlTcpPort,
                    s.sampleRateHz,
                    s.centerHz,
                    if (s.autoGain) -999.0 else s.gainDb,
                    s.ppm,
                    s.directSampling,
                    s.offsetTuning,
                    s.biasTee,
                )
                if (err.isNotBlank()) {
                    _statusNotice.value = err
                    return
                }
                _activeTunerName.value = "RTL-TCP (${s.rtlTcpHost}:${s.rtlTcpPort})"
                startAudioThread()
                SdrForegroundService.start(appContext, "RTL-TCP 受信中 (${s.rtlTcpHost}:${s.rtlTcpPort})")
            }

            SourceKind.IQ_FILE -> {
                closeUsbDriver()
                if (s.iqFilePath.isBlank()) {
                    _statusNotice.value = "設定タブから IQ ファイルを選択してください"
                    return
                }
                val err = SdrNativeEngine.nativeStartIqFile(
                    enginePtr,
                    s.iqFilePath,
                    s.sampleRateHz.toDouble(),
                    s.centerHz.toDouble(),
                    s.iqFileLoop,
                )
                if (err.isNotBlank()) {
                    _statusNotice.value = err
                    return
                }
                _activeTunerName.value = File(s.iqFilePath).name
                startAudioThread()
                SdrForegroundService.start(appContext, "IQ ファイル再生中")
            }

            SourceKind.USB_OTG -> {
                refreshUsbDevices()
                val manualTarget = _selectedUsbDeviceName.value?.let { name ->
                    _allUsbDevices.value.firstOrNull { it.deviceName == name }
                }
                val target = manualTarget ?: _usbDevices.value.firstOrNull()
                if (target == null) {
                    val all = _allUsbDevices.value
                    _statusNotice.value = if (all.isEmpty()) {
                        "RTL2832U USB デバイスが見つかりません (Android 認識 USB: 0件)。OTG ポート・給電を確認してください"
                    } else {
                        val ids = all.joinToString(", ") { "%04x:%04x".format(it.vendorId, it.productId) }
                        "対応 RTL2832U が見つかりません (接続中 USB: $ids)。設定タブから手動選択できます"
                    }
                    return
                }
                if (!usbManager.hasPermission(target.device)) {
                    pendingUsbStart = true
                    usbManager.requestPermission(target.device)
                } else {
                    startUsbWithDevice(target.device)
                }
            }
        }
    }

    private fun startUsbWithDevice(device: UsbDevice) {
        if (!usbOpening.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                val s = _settings.value
                val conn = usbManager.openConnection(device) ?: run {
                    if (lastAttachedDevice?.deviceName == device.deviceName) {
                        lastAttachedDevice = null
                        refreshUsbDevices()
                    }
                    _statusNotice.value = "USB デバイスを開けませんでした (${"%04x:%04x".format(device.vendorId, device.productId)})"
                    return@launch
                }
                closeUsbDriver()
                val drv = RtlSdrUsbDriver(device, conn)
                drv.open().onFailure { e ->
                    drv.close()
                    _statusNotice.value = e.message ?: "RTL2832U の初期化に失敗しました"
                    return@launch
                }
                drv.setSampleRate(s.sampleRateHz)
                val realRate = drv.setPpm(s.ppm)
                if (s.directSampling > 0) drv.setDirectSampling(s.directSampling)
                drv.setCenterFrequency(s.centerHz)
                drv.setGain(!s.autoGain, s.gainDb)
                if (s.biasTee) drv.setBiasTee(true)

                usbDriver = drv
                _activeTunerName.value = drv.tunerName
                _usbGainSteps.value = drv.gainStepsDb

                SdrNativeEngine.nativeStartExternalUsb(enginePtr, realRate, s.centerHz.toDouble())
                drv.startStreaming(
                    onPacket = { data, len ->
                        SdrNativeEngine.nativeFeedCu8(enginePtr, data, len)
                    },
                    onError = { msg ->
                        _statusNotice.value = msg
                        SdrNativeEngine.nativeNotifyDiscontinuity(enginePtr)
                        stopReceiving()
                        SdrForegroundService.stop(appContext)
                    },
                    onDiscontinuity = {
                        SdrNativeEngine.nativeNotifyDiscontinuity(enginePtr)
                    },
                )
                startAudioThread()
                SdrForegroundService.start(appContext, "USB (${drv.tunerName}) 受信中")
            } finally {
                usbOpening.set(false)
            }
        }
    }

    fun stopReceiving() {
        pendingUsbStart = false
        closeUsbDriver()
        if (activeRecordingDirPath != null || _jrSnapshot.value.recording.isManualRecording) {
            stopJrRecording()
        }
        if (activeIqRecordingDirPath != null || _telemetry.value.iqRecording) {
            stopIqRecording()
        }
        SdrNativeEngine.nativeStopSource(enginePtr)
        stopAudioThread()
    }

    private fun closeUsbDriver() {
        usbDriver?.let {
            it.close()
            usbDriver = null
        }
    }

    fun applyFrequencyPreset(preset: FrequencyPreset) {
        val wasRunning = _telemetry.value.running
        updateSettings { cur ->
            val targetIsCustom = preset.enableJrPlugin &&
                preset.jrPresetId == JrDigitalPluginHelper.CUSTOM_PRESET_ID
            val preserveCustomMode = JrDigitalPluginHelper.presetUsesBandScan(cur, preset) || (
                !preset.enableJrPlugin &&
                    cur.jrPluginEnabled &&
                    cur.jrPresetId == JrDigitalPluginHelper.CUSTOM_PRESET_ID &&
                    (preset.category == PresetCategory.PRIVATE_RAIL || preset.category == PresetCategory.RAIL_DIGITAL)
                )

            val nextJrEnabled = preset.enableJrPlugin || preserveCustomMode
            val nextJrPresetId = when {
                targetIsCustom || preserveCustomMode -> JrDigitalPluginHelper.CUSTOM_PRESET_ID
                preset.enableJrPlugin -> preset.jrPresetId
                else -> cur.jrPresetId
            }
            if (nextJrPresetId != cur.jrPresetId) {
                jrPinnedChannel = ""
            }
            val jrChannels = if (preset.enableJrPlugin && !targetIsCustom) {
                val p = _jrPresets.value.firstOrNull { it.id == preset.jrPresetId }
                p?.channels?.map { it.id } ?: emptyList()
            } else {
                cur.jrEnabledChannels
            }
            val nextFollowVfo = if (targetIsCustom && !cur.jrCustomFollowVfo && cur.jrCustomChannels.none { it.enabled }) {
                true
            } else {
                cur.jrCustomFollowVfo
            }
            cur.copy(
                centerHz = preset.centerHz,
                vfoHz = preset.frequencyHz,
                sampleRateHz = preset.sampleRateHz,
                demodMode = preset.demodMode,
                bandwidthHz = preset.bandwidthHz,
                squelchDb = preset.squelchDb,
                stepHz = preset.stepHz,
                gridSnapHz = if (nextJrEnabled) 6_250L else preset.stepHz,
                jrPluginEnabled = nextJrEnabled,
                jrPresetId = nextJrPresetId,
                jrEnabledChannels = jrChannels,
                jrCustomFollowVfo = nextFollowVfo,
            )
        }
        if (wasRunning && _settings.value.sourceKind == SourceKind.IQ_FILE) {
            // Keep file playback seamless
        }
        _statusNotice.value = "${preset.name} を適用しました"
    }

    fun saveCurrentAsCustomPreset(name: String, note: String) {
        val s = _settings.value
        _frequencyPresets.value = presetRepo.addCustom(
            existing = _frequencyPresets.value,
            name = name,
            frequencyHz = s.vfoHz,
            centerHz = s.centerHz,
            sampleRateHz = s.sampleRateHz,
            demodMode = s.demodMode,
            bandwidthHz = s.bandwidthHz,
            squelchDb = s.squelchDb,
            stepHz = s.stepHz,
            enableJrPlugin = s.jrPluginEnabled,
            jrPresetId = s.jrPresetId,
            note = note,
        )
        _statusNotice.value = "プリセットを保存しました"
    }

    fun deleteCustomPreset(id: String) {
        _frequencyPresets.value = presetRepo.deleteCustom(_frequencyPresets.value, id)
    }

    fun exportCustomPresetsJson(): String = presetRepo.exportCustomJson(_frequencyPresets.value)

    fun importCustomPresetsJson(raw: String) {
        presetRepo.importCustomJson(_frequencyPresets.value, raw)
            .onSuccess {
                _frequencyPresets.value = it
                _statusNotice.value = "プリセットを読み込みました"
            }
            .onFailure {
                _statusNotice.value = "プリセット JSON の読み込みに失敗しました: ${it.message}"
            }
    }

    fun selectJrPreset(presetId: String) {
        jrPinnedChannel = ""
        if (presetId == JrDigitalPluginHelper.CUSTOM_PRESET_ID) {
            updateSettings { cur ->
                val needsVfoFallback = !cur.jrCustomFollowVfo && cur.jrCustomChannels.none { it.enabled }
                cur.copy(
                    jrPluginEnabled = true,
                    jrPresetId = JrDigitalPluginHelper.CUSTOM_PRESET_ID,
                    jrAutoSelectCall = true,
                    jrCustomFollowVfo = if (needsVfoFallback) true else cur.jrCustomFollowVfo,
                )
            }
            return
        }
        val target = _jrPresets.value.firstOrNull { it.id == presetId } ?: return
        val allIds = target.channels.map { it.id }
        updateSettings { cur ->
            cur.copy(
                jrPluginEnabled = true,
                jrPresetId = target.id,
                jrAutoSelectCall = true,
                jrEnabledChannels = allIds,
                centerHz = target.centerHz.toLong(),
                vfoHz = target.centerHz.toLong(),
                sampleRateHz = target.sampleRate.toInt(),
                demodMode = DemodMode.NFM,
                bandwidthHz = 6_250.0,
                stepHz = 6_250L,
                gridSnapHz = 6_250L,
            )
        }
    }

    fun setJrCustomFollowVfo(enabled: Boolean) {
        if (!enabled && jrPinnedChannel == JrDigitalPluginHelper.CUSTOM_VFO_CHANNEL_ID) {
            jrPinnedChannel = ""
        }
        updateSettings { cur ->
            val clearAuto = !enabled && jrPinnedChannel.isEmpty() && !cur.jrAutoSelectCall
            cur.copy(
                jrCustomFollowVfo = enabled,
                jrAutoSelectCall = if (clearAuto) true else cur.jrAutoSelectCall,
            )
        }
    }

    fun setJrCustomVfoFormat(format: String) {
        val norm = JrDigitalPluginHelper.normalizeFormat(format)
        updateSettings { cur -> cur.copy(jrCustomVfoFormat = norm) }
    }

    fun addJrCustomChannel(frequencyHz: Long, label: String, format: String) {
        val clampedHz = frequencyHz.coerceIn(100_000L, 1_766_000_000L)
        val normFormat = JrDigitalPluginHelper.normalizeFormat(format)
        val existing = _settings.value.jrCustomChannels
        val dup = existing.firstOrNull { it.frequencyHz == clampedHz }
        if (dup != null) {
            if (!dup.enabled) {
                updateSettings { cur ->
                    cur.copy(
                        jrCustomChannels = cur.jrCustomChannels.map {
                            if (it.id == dup.id) it.copy(enabled = true) else it
                        },
                    )
                }
            }
            _statusNotice.value = "同じ周波数がすでに登録されています"
            return
        }
        if (existing.size >= JrDigitalPluginHelper.MAX_CUSTOM_CHANNELS) {
            _statusNotice.value = "任意チャンネルは最大 64 波まで登録できます"
            return
        }
        val baseId = "custom-$clampedHz"
        val uniqueId = if (existing.none { it.id == baseId }) {
            baseId
        } else {
            "$baseId-${existing.size + 1}"
        }
        val cleanLabel = label.trim().ifEmpty { "%.5f MHz".format(clampedHz / 1_000_000.0) }
        val entry = JrCustomChannel(
            id = uniqueId,
            label = cleanLabel,
            frequencyHz = clampedHz,
            format = normFormat,
            enabled = true,
        )
        updateSettings { cur ->
            cur.copy(jrCustomChannels = cur.jrCustomChannels + entry)
        }
        _statusNotice.value = "${"%.5f".format(clampedHz / 1_000_000.0)} MHz を任意チャンネルに追加しました"
    }

    fun addCurrentVfoAsCustomChannel() {
        val s = _settings.value
        addJrCustomChannel(s.vfoHz, "", s.jrCustomVfoFormat)
    }

    fun toggleJrCustomChannel(channelId: String, enabled: Boolean) {
        val clearedPin = !enabled && jrPinnedChannel == channelId
        if (clearedPin) {
            jrPinnedChannel = ""
        }
        updateSettings { cur ->
            cur.copy(
                jrCustomChannels = cur.jrCustomChannels.map {
                    if (it.id == channelId) it.copy(enabled = enabled) else it
                },
                jrAutoSelectCall = if (clearedPin) true else cur.jrAutoSelectCall,
            )
        }
    }

    fun deleteJrCustomChannel(channelId: String) {
        val clearedPin = jrPinnedChannel == channelId
        if (clearedPin) {
            jrPinnedChannel = ""
        }
        updateSettings { cur ->
            cur.copy(
                jrCustomChannels = cur.jrCustomChannels.filterNot { it.id == channelId },
                jrAutoSelectCall = if (clearedPin) true else cur.jrAutoSelectCall,
            )
        }
    }

    fun setJrChannelEnabled(channelId: String, enabled: Boolean) {
        val preset = _jrPresets.value.firstOrNull { it.id == _settings.value.jrPresetId } ?: return
        val current = _settings.value.jrEnabledChannels.ifEmpty { preset.channels.map { it.id } }.toMutableSet()
        if (enabled) current.add(channelId) else current.remove(channelId)
        val wasAuto = _settings.value.jrAutoAcquire
        updateSettings { it.copy(jrEnabledChannels = current.toList(), jrAutoAcquire = false) }
        if (wasAuto) _statusNotice.value = "波を手動で選んだため自動捕捉をオフにしました"
    }

    fun applyJrRoutes(selectedRouteIds: Set<String>) {
        val preset = _jrPresets.value.firstOrNull { it.id == _settings.value.jrPresetId } ?: return
        val ids = JrDigitalPluginHelper.channelIdsForRoutes(preset, selectedRouteIds, includeCommonWave = true)
        updateSettings { it.copy(jrPluginEnabled = true, jrEnabledChannels = ids, jrAutoAcquire = false) }
        _statusNotice.value = "${ids.size} 波を選択して適用しました"
    }

    fun setJrAutoAcquire(enabled: Boolean) {
        if (enabled) jrPinnedChannel = ""
        updateSettings {
            it.copy(
                jrAutoAcquire = enabled,
                jrAutoSelectCall = if (enabled) true else it.jrAutoSelectCall,
            )
        }
    }

    fun setJrAutoRecord(enabled: Boolean) {
        updateSettings { it.copy(jrAutoRecord = enabled) }
    }

    /** 自動録音が 1 セッション閉じるたびに、設定済みの保存先へ書き出す */
    private fun exportFinishedAutoRecordings(finished: List<String>) {
        val fresh = finished.filter { exportedAutoSessions.add(it) }
        if (fresh.isEmpty()) return
        val s = _settings.value
        val treeUri = s.recordingTreeUri.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (treeUri == null) {
            _statusNotice.value = "自動録音を保存しました (${File(fresh.last()).name})"
            return
        }
        scope.launch(Dispatchers.IO) {
            for (path in fresh) {
                RecordingExporter.exportSessionToTree(appContext, File(path), treeUri)
                    .onSuccess {
                        _statusNotice.value = "自動録音を保存しました: ${s.recordingFolderLabel}/${it.sessionName}"
                    }
                    .onFailure { e ->
                        _statusNotice.value =
                            "自動録音の書き出しに失敗: ${e.message ?: "権限を再設定してください"} (アプリ専用フォルダには保存済み)"
                    }
            }
        }
    }

    fun setJrPinnedChannel(channelId: String?) {
        val pin = channelId.orEmpty()
        val auto = channelId == null
        jrPinnedChannel = pin
        updateSettings { it.copy(jrAutoSelectCall = auto) }
        val s = _settings.value
        SdrNativeEngine.nativeSetJrConfig(
            enginePtr,
            s.jrPluginEnabled,
            s.jrPresetId,
            s.jrEnabledChannels.joinToString(","),
            auto,
            jrPinnedChannel,
        )
    }

    fun loadExternalJrPresetsJson(rawJson: String) {
        val respJson = SdrNativeEngine.nativeLoadJrExternalPresetsJson(enginePtr, rawJson)
        runCatching {
            val obj = json.parseToJsonElement(respJson).jsonObject
            if (obj["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                val catalogJson = obj["presets_json"]?.jsonPrimitive?.content.orEmpty()
                val parsed = JrDigitalPluginHelper.parsePresets(catalogJson)
                _jrPresets.value = parsed
                parsed.firstOrNull()?.let { selectJrPreset(it.id) }
                _statusNotice.value = "外部 JR プリセットを読み込みました"
            } else {
                _statusNotice.value = obj["error"]?.jsonPrimitive?.content ?: "読み込みに失敗しました"
            }
        }
    }

    fun resetBuiltinJrPresets() {
        val raw = SdrNativeEngine.nativeResetJrPresets(enginePtr)
        val parsed = JrDigitalPluginHelper.parsePresets(raw)
        _jrPresets.value = parsed
        parsed.firstOrNull()?.let { selectJrPreset(it.id) }
        _statusNotice.value = "組み込みの 3 社プリセットに戻しました"
    }

    private fun recordingStagingRoot(): File =
        File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "recordings/jrd")

    private fun iqRecordingStagingRoot(): File =
        File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "recordings/iq")

    fun setRecordingFolderUri(uri: Uri) {
        val label = RecordingExporter.formatTreeUriLabel(uri)
        updateSettings {
            it.copy(
                recordingTreeUri = uri.toString(),
                recordingFolderLabel = label,
            )
        }
        _statusNotice.value = "録音の保存先を設定しました: $label"
    }

    fun clearRecordingFolderUri() {
        updateSettings {
            it.copy(
                recordingTreeUri = "",
                recordingFolderLabel = "",
            )
        }
        _statusNotice.value = "録音の保存先をアプリ専用フォルダに戻しました"
    }

    fun exportExistingRecordingsToFolder() {
        val s = _settings.value
        if (s.recordingTreeUri.isBlank()) {
            _statusNotice.value = "先に録音の保存先フォルダを選択してください"
            return
        }
        val treeUri = runCatching { Uri.parse(s.recordingTreeUri) }.getOrNull() ?: run {
            _statusNotice.value = "保存先 URI が無効です"
            return
        }
        _statusNotice.value = "既存録音を ${s.recordingFolderLabel} へ書き出し中..."
        scope.launch(Dispatchers.IO) {
            runCatching {
                val jrd = RecordingExporter.exportAllSessionsToTree(appContext, recordingStagingRoot(), treeUri)
                    .getOrThrow()
                val iq = RecordingExporter.exportAllSessionsToTree(appContext, iqRecordingStagingRoot(), treeUri)
                    .getOrThrow()
                val totalExported = jrd.exportedSessions + iq.exportedSessions
                val totalSkipped = jrd.skippedSessions + iq.skippedSessions
                val totalWav = jrd.wavCount + iq.wavCount
                _statusNotice.value = when {
                    totalExported > 0 ->
                        "$totalExported セッション (WAV $totalWav 件) を ${s.recordingFolderLabel} へ書き出しました"
                    totalSkipped > 0 ->
                        "未書き出しの録音はありません (既存 $totalSkipped 件)"
                    else -> "書き出し対象の録音がまだありません"
                }
            }.onFailure { e ->
                _statusNotice.value = "書き出し失敗: ${e.message ?: "権限を確認してください"}"
            }
        }
    }

    fun startJrRecording() {
        val s = _settings.value
        val recDir = recordingStagingRoot()
        recDir.mkdirs()
        val res = SdrNativeEngine.nativeStartJrRecording(
            enginePtr,
            recDir.absolutePath,
            s.jrRecordAudio,
            s.jrRecordRawFrames,
            s.jrRecordDataMessages,
        )
        runCatching {
            val obj = json.parseToJsonElement(res).jsonObject
            if (obj["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                _statusNotice.value = obj["error"]?.jsonPrimitive?.content ?: "録音を開始できませんでした"
            } else {
                activeRecordingDirPath =
                    obj["recording"]?.jsonObject?.get("directory")?.jsonPrimitive?.contentOrNull
                _statusNotice.value = if (s.recordingTreeUri.isNotBlank()) {
                    "録音を開始しました (停止時に ${s.recordingFolderLabel} へ保存)"
                } else {
                    "録音を開始しました (${recDir.name})"
                }
            }
        }
    }

    fun stopJrRecording() {
        val s = _settings.value
        val raw = SdrNativeEngine.nativeStopJrRecording(enginePtr)
        val parsedDir = runCatching {
            json.parseToJsonElement(raw).jsonObject["directory"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val sessionPath = activeRecordingDirPath ?: parsedDir
        activeRecordingDirPath = null

        if (s.recordingTreeUri.isNotBlank() && !sessionPath.isNullOrBlank()) {
            val sessionDir = File(sessionPath)
            val treeUri = runCatching { Uri.parse(s.recordingTreeUri) }.getOrNull()
            if (treeUri != null && sessionDir.isDirectory) {
                _statusNotice.value = "録音を ${s.recordingFolderLabel} へ書き出し中..."
                scope.launch(Dispatchers.IO) {
                    RecordingExporter.exportSessionToTree(appContext, sessionDir, treeUri)
                        .onSuccess { summary ->
                            _statusNotice.value =
                                "保存完了: ${s.recordingFolderLabel}/${summary.sessionName} (WAV ${summary.wavCount} 件)"
                        }
                        .onFailure { e ->
                            _statusNotice.value = "保存先への書き出しに失敗: ${e.message ?: "権限を再設定してください"}"
                        }
                }
                return
            }
        }
        _statusNotice.value = "録音を停止しました (Android/data/${appContext.packageName}/files/recordings/jrd)"
    }

    fun startIqRecording() {
        val tele = _telemetry.value
        if (!tele.running) {
            _statusNotice.value = "先に受信を開始してから IQ 生録音してください"
            return
        }
        val s = _settings.value
        val iqDir = iqRecordingStagingRoot()
        iqDir.mkdirs()
        val sampleRate = tele.sampleRate.takeIf { it > 0.0 } ?: s.sampleRateHz.toDouble()
        val res = SdrNativeEngine.nativeStartIqRecording(
            enginePtr,
            iqDir.absolutePath,
            s.centerHz.toDouble(),
            sampleRate,
        )
        runCatching {
            val obj = json.parseToJsonElement(res).jsonObject
            if (obj["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                _statusNotice.value = obj["error"]?.jsonPrimitive?.content ?: "IQ 生録音を開始できませんでした"
            } else {
                activeIqRecordingDirPath =
                    obj["recording"]?.jsonObject?.get("directory")?.jsonPrimitive?.contentOrNull
                _statusNotice.value = if (s.recordingTreeUri.isNotBlank()) {
                    "IQ 生録音を開始しました (停止時に ${s.recordingFolderLabel} へ保存)"
                } else {
                    "IQ 生録音を開始しました (${iqDir.name})"
                }
            }
        }
    }

    fun stopIqRecording() {
        val s = _settings.value
        val raw = SdrNativeEngine.nativeStopIqRecording(enginePtr)
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        val parsedDir = obj?.get("directory")?.jsonPrimitive?.contentOrNull
        val recSeconds = obj?.get("duration_sec")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
        val recBytes = obj?.get("bytes")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val sessionPath = activeIqRecordingDirPath ?: parsedDir
        activeIqRecordingDirPath = null

        if (s.recordingTreeUri.isNotBlank() && !sessionPath.isNullOrBlank()) {
            val sessionDir = File(sessionPath)
            val treeUri = runCatching { Uri.parse(s.recordingTreeUri) }.getOrNull()
            if (treeUri != null && sessionDir.isDirectory) {
                _statusNotice.value = "IQ 生録音を ${s.recordingFolderLabel} へ書き出し中..."
                scope.launch(Dispatchers.IO) {
                    RecordingExporter.exportSessionToTree(appContext, sessionDir, treeUri)
                        .onSuccess { summary ->
                            val mb = recBytes / 1_048_576.0
                            _statusNotice.value =
                                "IQ 保存完了: ${s.recordingFolderLabel}/${summary.sessionName} (${"%.1f".format(recSeconds)}s / ${"%.1f".format(mb)} MB)"
                        }
                        .onFailure { e ->
                            _statusNotice.value = "IQ 保存先への書き出しに失敗: ${e.message ?: "権限を再設定してください"}"
                        }
                }
                return
            }
        }
        val mb = recBytes / 1_048_576.0
        _statusNotice.value =
            "IQ 録音を停止しました (${"%.1f".format(recSeconds)}s / ${"%.1f".format(mb)} MB · Android/data/${appContext.packageName}/files/recordings/iq)"
    }

    private fun startPollLoop() {
        pollJob?.cancel()
        pollJob = scope.launch {
            val liveBuf = FloatArray(SpectrumFrame.SPECTRUM_BINS)
            val peakBuf = FloatArray(SpectrumFrame.SPECTRUM_BINS)
            var jrCounter = 0
            while (isActive) {
                val tJson = SdrNativeEngine.nativeGetStreamTelemetryJson(enginePtr)
                val tele = runCatching { json.decodeFromString<StreamTelemetry>(tJson) }
                    .getOrElse { StreamTelemetry() }
                _telemetry.value = tele

                val (vs, ve) = _viewZoom.value
                val count = SdrNativeEngine.nativeReadSpectrum(
                    enginePtr,
                    liveBuf,
                    peakBuf,
                    SpectrumFrame.SPECTRUM_BINS,
                    vs,
                    ve,
                )
                if (count > 0) {
                    val liveCopy = liveBuf.copyOf()
                    val peakCopy = peakBuf.copyOf()
                    val s = _settings.value
                    if (tele.running) {
                        waterfallTick = (waterfallTick + 1) % s.waterfallSpeed.coerceIn(1, 4)
                        if (waterfallTick == 0) {
                            synchronized(waterfallLock) {
                                if (waterfallHistory.size >= SpectrumFrame.WATERFALL_HISTORY) {
                                    waterfallHistory.removeLast()
                                }
                                waterfallHistory.addFirst(liveCopy)
                            }
                        }
                    }
                    seqCounter++
                    _spectrumFrame.value = SpectrumFrame(
                        bins = SpectrumFrame.SPECTRUM_BINS,
                        liveDb = liveCopy,
                        peakDb = peakCopy,
                        centerHz = s.centerHz,
                        sampleRateHz = s.sampleRateHz,
                        vfoHz = s.vfoHz,
                        seq = seqCounter,
                    )
                }

                jrCounter = (jrCounter + 1) % 3
                if (jrCounter == 0) {
                    val jrJson = SdrNativeEngine.nativePollJrSnapshotJson(enginePtr)
                    runCatching { json.decodeFromString<JrSnapshot>(jrJson) }
                        .onSuccess {
                            _jrSnapshot.value = it
                            exportFinishedAutoRecordings(it.autoRecorded)
                        }
                }

                delay(33L)
            }
        }
    }

    private fun buildAudioTrack(sampleRate: Int, minBuf: Int): AudioTrack? {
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
                    return candidate
                }
                runCatching { candidate.release() }
            }
        }
        return null
    }

    private fun releaseAudioTrack(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            track.pause()
            track.flush()
        }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    private fun startAudioThread() {
        if (audioRunning.getAndSet(true)) return
        val th = Thread({
            var track: AudioTrack? = null
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                val sampleRate = 48_000
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(4096)

                track = buildAudioTrack(sampleRate, minBuf)
                if (track == null) {
                    _statusNotice.value = "オーディオ出力の初期化に失敗しました"
                    return@Thread
                }
                activeAudioTrack = track
                track.play()

                val playout = AudioPlayoutBuffer()
                val readBuf = ShortArray(2048)
                val outBuf = ShortArray(AudioPlayoutBuffer.FRAME_SAMPLES)

                while (audioRunning.get()) {
                    var drains = 0
                    while (drains < 8) {
                        val n = SdrNativeEngine.nativeReadAudio(enginePtr, readBuf, readBuf.size)
                        if (n <= 0) break
                        playout.push(readBuf, n)
                        drains++
                    }

                    playout.fillFrame(outBuf)

                    val active = track ?: break
                    val written = active.write(outBuf, 0, outBuf.size, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) {
                        if (!audioRunning.get()) break
                        activeAudioTrack = null
                        releaseAudioTrack(active)
                        track = buildAudioTrack(sampleRate, minBuf)
                        if (track == null) {
                            _statusNotice.value = "オーディオ出力が中断されました (code=$written)"
                            break
                        }
                        activeAudioTrack = track
                        track.play()
                    }
                }
            } catch (t: Throwable) {
                if (audioRunning.get()) {
                    _statusNotice.value = "オーディオ再生エラー: ${t.message ?: t.javaClass.simpleName}"
                }
            } finally {
                activeAudioTrack = null
                releaseAudioTrack(track)
                if (audioThread === Thread.currentThread()) {
                    audioRunning.set(false)
                }
            }
        }, "bandscope-audio")
        audioThread = th
        th.start()
    }

    private fun stopAudioThread() {
        audioRunning.set(false)
        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
        }
        audioThread?.let { th ->
            try {
                th.join(500)
            } catch (_: InterruptedException) {
            }
        }
        audioThread = null
    }

    fun release() {
        stopReceiving()
        pollJob?.cancel()
        usbManager.unregister()
        SdrNativeEngine.nativeDestroy(enginePtr)
    }

    private fun formatMhz(hz: Long): String = "%.4f".format(hz / 1_000_000.0)
}
