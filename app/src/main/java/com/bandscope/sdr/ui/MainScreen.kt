package com.bandscope.sdr.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.service.SdrController
import com.bandscope.sdr.settings.DemodMode
import com.bandscope.sdr.ui.components.SpectrumWaterfallView
import com.bandscope.sdr.ui.components.VfoHeader
import com.bandscope.sdr.ui.icons.BandscopeIcons
import com.bandscope.sdr.ui.screens.MonitorJrTab
import com.bandscope.sdr.ui.screens.PresetsTab
import com.bandscope.sdr.ui.screens.SettingsTab
import com.bandscope.sdr.ui.theme.BandscopeEasing
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors

private enum class WorkspaceTab(val label: String) {
    MONITOR("モニター"),
    PRESETS("プリセット"),
    SETTINGS("設定"),
}

@Composable
fun MainScreen(
    controller: SdrController,
    onExportPresets: () -> Unit,
    onImportPresets: () -> Unit,
    onPickIqFile: () -> Unit,
    onPickExternalJrPresets: () -> Unit,
    onPickRecordingFolder: () -> Unit,
    /** 横 2 ペインにするか。null ならウィンドウの縦横比で決める */
    forceLandscape: Boolean? = null,
    /** 録音フォルダをファイルマネージャーで開く。null なら項目を出さない */
    onOpenRecordingFolder: (() -> Unit)? = null,
) {
    val palette = LocalBandscopeColors.current
    val settings by controller.settings.collectAsState()
    val telemetry by controller.telemetry.collectAsState()
    val jrSnapshot by controller.jrSnapshot.collectAsState()
    val jrPresets by controller.jrPresets.collectAsState()
    val frequencyPresets by controller.frequencyPresets.collectAsState()
    val usbDevices by controller.usbDevices.collectAsState()
    val allUsbDevices by controller.allUsbDevices.collectAsState()
    val selectedUsbDeviceName by controller.selectedUsbDeviceName.collectAsState()
    val tunerName by controller.activeTunerName.collectAsState()
    val spectrumFrame by controller.spectrumFrame.collectAsState()
    val viewZoom by controller.viewZoom.collectAsState()
    val notice by controller.statusNotice.collectAsState()

    var activeTab by rememberSaveable { mutableStateOf(WorkspaceTab.MONITOR) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .systemBarsPadding(),
    ) {
        val isLandscape = forceLandscape ?: (maxWidth > maxHeight * 1.15f)

        val bannerMsg = telemetry.error ?: jrSnapshot.error ?: notice

        if (isLandscape) {
            // Dual-pane bench instrument layout for landscape
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(BandscopeSpace.s8),
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                // Left Pane: VFO + Full-Height Spectrum/Waterfall + Slim RF Quick Strip
                Column(
                    modifier = Modifier
                        .weight(0.60f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    VfoHeader(
                        settings = settings,
                        running = telemetry.running,
                        tunerName = tunerName,
                        compact = true,
                        onStepVfo = { controller.stepVfo(it) },
                        onDirectTuneHz = { controller.tuneVfo(it) },
                        onSelectMode = { mode ->
                            controller.updateSettings {
                                it.copy(demodMode = mode, bandwidthHz = mode.defaultBwHz)
                            }
                        },
                        onSelectSource = { src ->
                            controller.updateSettings { it.copy(sourceKind = src) }
                        },
                        onToggleReceiving = { controller.toggleReceiving() },
                    )

                    if (!bannerMsg.isNullOrBlank()) {
                        NoticeStrip(message = bannerMsg, onDismiss = { controller.clearNotice() })
                    }

                    SpectrumWaterfallView(
                        frame = spectrumFrame,
                        settings = settings,
                        viewZoom = viewZoom,
                        jrSnapshot = jrSnapshot,
                        waterfallHistoryProvider = { controller.getWaterfallSnapshot() },
                        liveVfoHz = { controller.settings.value.vfoHz },
                        liveZoom = { controller.viewZoom.value },
                        onTuneVfoHz = { controller.tuneVfo(it) },
                        onSetZoom = { s, e -> controller.setZoomSpan(s, e) },
                        onResetZoom = { controller.resetZoom() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )

                    QuickRfStrip(
                        settings = settings,
                        onCycleStep = { nextStep ->
                            controller.updateSettings { it.copy(stepHz = nextStep, gridSnapHz = nextStep) }
                        },
                        onCycleBw = { nextBw ->
                            controller.updateSettings { it.copy(bandwidthHz = nextBw) }
                        },
                        onToggleAgc = {
                            controller.updateSettings { it.copy(autoGain = !it.autoGain) }
                        },
                        onCycleSquelch = { nextSql ->
                            controller.updateSettings { it.copy(squelchDb = nextSql) }
                        },
                        onCenterToVfo = { controller.tuneCenter(settings.vfoHz) },
                    )
                }

                // Hairline vertical divider
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(palette.hairline),
                )

                // Right Pane: Inspector Tabs
                Column(
                    modifier = Modifier
                        .weight(0.40f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    TabStrip(
                        activeTab = activeTab,
                        onSelect = { activeTab = it },
                    )
                    TabBody(
                        activeTab = activeTab,
                        controller = controller,
                        settings = settings,
                        telemetry = telemetry,
                        jrSnapshot = jrSnapshot,
                        jrPresets = jrPresets,
                        frequencyPresets = frequencyPresets,
                        usbDevices = usbDevices,
                        allUsbDevices = allUsbDevices,
                        selectedUsbDeviceName = selectedUsbDeviceName,
                        onExportPresets = onExportPresets,
                        onImportPresets = onImportPresets,
                        onPickIqFile = onPickIqFile,
                        onPickExternalJrPresets = onPickExternalJrPresets,
                        onPickRecordingFolder = onPickRecordingFolder,
                        onOpenRecordingFolder = onOpenRecordingFolder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            }
        } else {
            // Vertical handheld layout for portrait
            val spectrumHeight = (maxHeight * 0.35f).coerceIn(196.dp, 310.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = BandscopeSpace.s8, vertical = BandscopeSpace.s8),
                verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                VfoHeader(
                    settings = settings,
                    running = telemetry.running,
                    tunerName = tunerName,
                    compact = false,
                    onStepVfo = { controller.stepVfo(it) },
                    onDirectTuneHz = { controller.tuneVfo(it) },
                    onSelectMode = { mode ->
                        controller.updateSettings {
                            it.copy(demodMode = mode, bandwidthHz = mode.defaultBwHz)
                        }
                    },
                    onSelectSource = { src ->
                        controller.updateSettings { it.copy(sourceKind = src) }
                    },
                    onToggleReceiving = { controller.toggleReceiving() },
                )

                if (!bannerMsg.isNullOrBlank()) {
                    NoticeStrip(message = bannerMsg, onDismiss = { controller.clearNotice() })
                }

                SpectrumWaterfallView(
                    frame = spectrumFrame,
                    settings = settings,
                    viewZoom = viewZoom,
                    jrSnapshot = jrSnapshot,
                    waterfallHistoryProvider = { controller.getWaterfallSnapshot() },
                    liveVfoHz = { controller.settings.value.vfoHz },
                    liveZoom = { controller.viewZoom.value },
                    onTuneVfoHz = { controller.tuneVfo(it) },
                    onSetZoom = { s, e -> controller.setZoomSpan(s, e) },
                    onResetZoom = { controller.resetZoom() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(spectrumHeight),
                )

                QuickRfStrip(
                    settings = settings,
                    onCycleStep = { nextStep ->
                        controller.updateSettings { it.copy(stepHz = nextStep, gridSnapHz = nextStep) }
                    },
                    onCycleBw = { nextBw ->
                        controller.updateSettings { it.copy(bandwidthHz = nextBw) }
                    },
                    onToggleAgc = {
                        controller.updateSettings { it.copy(autoGain = !it.autoGain) }
                    },
                    onCycleSquelch = { nextSql ->
                        controller.updateSettings { it.copy(squelchDb = nextSql) }
                    },
                    onCenterToVfo = { controller.tuneCenter(settings.vfoHz) },
                )

                TabStrip(
                    activeTab = activeTab,
                    onSelect = { activeTab = it },
                )

                TabBody(
                    activeTab = activeTab,
                    controller = controller,
                    settings = settings,
                    telemetry = telemetry,
                    jrSnapshot = jrSnapshot,
                    jrPresets = jrPresets,
                    frequencyPresets = frequencyPresets,
                    usbDevices = usbDevices,
                    allUsbDevices = allUsbDevices,
                    selectedUsbDeviceName = selectedUsbDeviceName,
                    onExportPresets = onExportPresets,
                    onImportPresets = onImportPresets,
                    onPickIqFile = onPickIqFile,
                    onPickExternalJrPresets = onPickExternalJrPresets,
                    onPickRecordingFolder = onPickRecordingFolder,
                    onOpenRecordingFolder = onOpenRecordingFolder,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TabStrip(
    activeTab: WorkspaceTab,
    onSelect: (WorkspaceTab) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.control))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
            .padding(BandscopeSpace.s4),
        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
    ) {
        WorkspaceTab.entries.forEach { tab ->
            val selected = tab == activeTab
            val bg by animateColorAsState(
                targetValue = if (selected) palette.raised else palette.card,
                animationSpec = tween(160, easing = BandscopeEasing),
                label = "tabBg",
            )
            val icon = when (tab) {
                WorkspaceTab.MONITOR -> BandscopeIcons.Radio
                WorkspaceTab.PRESETS -> BandscopeIcons.Bookmark
                WorkspaceTab.SETTINGS -> BandscopeIcons.Sliders
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(BandscopeRadius.keycap))
                    .background(bg)
                    .then(
                        if (selected) {
                            Modifier.border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                        } else {
                            Modifier
                        },
                    )
                    .clickable { onSelect(tab) }
                    .padding(horizontal = BandscopeSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) palette.accent else palette.textMuted,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(BandscopeSpace.s4))
                Text(
                    text = tab.label,
                    style = BandscopeType.secondary,
                    color = if (selected) palette.textPrimary else palette.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TabBody(
    activeTab: WorkspaceTab,
    controller: SdrController,
    settings: com.bandscope.sdr.settings.AppSettings,
    telemetry: com.bandscope.sdr.nativebridge.StreamTelemetry,
    jrSnapshot: com.bandscope.sdr.nativebridge.JrSnapshot,
    jrPresets: List<com.bandscope.sdr.nativebridge.JrReceivePreset>,
    frequencyPresets: List<com.bandscope.sdr.presets.FrequencyPreset>,
    usbDevices: List<com.bandscope.sdr.service.UsbDeviceSummary>,
    allUsbDevices: List<com.bandscope.sdr.service.UsbDeviceSummary>,
    selectedUsbDeviceName: String?,
    onExportPresets: () -> Unit,
    onImportPresets: () -> Unit,
    onPickIqFile: () -> Unit,
    onPickExternalJrPresets: () -> Unit,
    onPickRecordingFolder: () -> Unit,
    onOpenRecordingFolder: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        when (activeTab) {
            WorkspaceTab.MONITOR -> MonitorJrTab(
                settings = settings,
                telemetry = telemetry,
                jrSnapshot = jrSnapshot,
                jrPresets = jrPresets,
                onToggleMute = { controller.updateSettings { it.copy(audioMuted = !it.audioMuted) } },
                onAudioGainChange = { g -> controller.updateSettings { it.copy(audioGain = g) } },
                onToggleJrPlugin = { en -> controller.updateSettings { it.copy(jrPluginEnabled = en) } },
                onSelectJrPreset = { id -> controller.selectJrPreset(id) },
                onToggleJrChannel = { chId, en -> controller.setJrChannelEnabled(chId, en) },
                onPinJrChannel = { chId -> controller.setJrPinnedChannel(chId) },
                onApplyJrRoutes = { routeIds -> controller.applyJrRoutes(routeIds) },
                onToggleSimpleList = { simple -> controller.updateSettings { it.copy(jrSimpleList = simple) } },
                onToggleJrRecording = {
                    if (jrSnapshot.recording.isManualRecording) {
                        controller.stopJrRecording()
                    } else {
                        controller.startJrRecording()
                    }
                },
                onToggleIqRecording = {
                    if (telemetry.iqRecording) {
                        controller.stopIqRecording()
                    } else {
                        controller.startIqRecording()
                    }
                },
                onTuneVfoHz = { hz -> controller.tuneVfo(hz) },
                onPickRecordingFolder = onPickRecordingFolder,
                onToggleCustomFollowVfo = { controller.setJrCustomFollowVfo(it) },
                onSelectCustomVfoFormat = { controller.setJrCustomVfoFormat(it) },
                onAddCustomChannel = { hz, lbl, fmt -> controller.addJrCustomChannel(hz, lbl, fmt) },
                onAddCurrentVfoChannel = { controller.addCurrentVfoAsCustomChannel() },
                onToggleCustomChannel = { id, en -> controller.toggleJrCustomChannel(id, en) },
                onDeleteCustomChannel = { id -> controller.deleteJrCustomChannel(id) },
                onToggleAutoAcquire = { controller.setJrAutoAcquire(it) },
                onToggleAutoRecord = { controller.setJrAutoRecord(it) },
            )

            WorkspaceTab.PRESETS -> PresetsTab(
                settings = settings,
                presets = frequencyPresets,
                onApplyPreset = { controller.applyFrequencyPreset(it) },
                onSaveCurrentPreset = { name, note -> controller.saveCurrentAsCustomPreset(name, note) },
                onDeleteCustomPreset = { id -> controller.deleteCustomPreset(id) },
                onExportPresets = onExportPresets,
                onImportPresets = onImportPresets,
            )

            WorkspaceTab.SETTINGS -> SettingsTab(
                settings = settings,
                usbDevices = usbDevices,
                allUsbDevices = allUsbDevices,
                selectedUsbDeviceName = selectedUsbDeviceName,
                onUpdateSettings = { controller.updateSettings(it) },
                onRefreshUsb = { controller.refreshUsbDevices() },
                onSelectUsbDevice = { devName -> controller.selectUsbDevice(devName) },
                onPickIqFile = onPickIqFile,
                onPickExternalJrPresets = onPickExternalJrPresets,
                onResetBuiltinJrPresets = { controller.resetBuiltinJrPresets() },
                onClearPeakHold = { controller.resetPeakHold() },
                onPickRecordingFolder = onPickRecordingFolder,
                onClearRecordingFolder = { controller.clearRecordingFolder() },
                onOpenRecordingFolder = onOpenRecordingFolder,
                onExportExistingRecordings = { controller.exportExistingRecordingsToFolder() },
            )
        }
    }
}

@Composable
private fun QuickRfStrip(
    settings: com.bandscope.sdr.settings.AppSettings,
    onCycleStep: (Long) -> Unit,
    onCycleBw: (Double) -> Unit,
    onToggleAgc: () -> Unit,
    onCycleSquelch: (Float) -> Unit,
    onCenterToVfo: () -> Unit,
) {
    val palette = LocalBandscopeColors.current
    val stepOptions = listOf(6_250L, 12_500L, 25_000L, 100_000L)
    val sqlOptions = listOf(-120f, -95f, -85f, -70f)
    val bwOptions = when (settings.demodMode) {
        DemodMode.WFM -> listOf(120_000.0, 180_000.0, 210_000.0)
        DemodMode.CW -> listOf(300.0, 500.0, 1_000.0)
        DemodMode.USB, DemodMode.LSB -> listOf(2_400.0, 2_800.0, 3_600.0)
        else -> listOf(6_250.0, 10_000.0, 12_500.0, 25_000.0)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .chipRowScroll(),
        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
    ) {
        QuickKeycap(
            label = "STEP ${formatKhz(settings.stepHz.toDouble())}",
            onClick = {
                val curIdx = stepOptions.indexOf(settings.stepHz)
                val next = stepOptions[(curIdx + 1) % stepOptions.size]
                onCycleStep(next)
            },
        )
        QuickKeycap(
            label = "BW ${formatKhz(settings.bandwidthHz)}",
            onClick = {
                val curIdx = bwOptions.indexOfFirst { kotlin.math.abs(it - settings.bandwidthHz) < 200.0 }
                val next = bwOptions[(curIdx + 1) % bwOptions.size]
                onCycleBw(next)
            },
        )
        QuickKeycap(
            label = if (settings.autoGain) "GAIN AGC" else "GAIN ${"%.1f".format(settings.gainDb)}dB",
            onClick = onToggleAgc,
        )
        QuickKeycap(
            label = "CENTER ${"%.3f".format(settings.centerHz / 1_000_000.0)}",
            onClick = onCenterToVfo,
        )
        QuickKeycap(
            label = if (settings.squelchDb <= -115f) "SQL OFF" else "SQL ${settings.squelchDb.toInt()}dB",
            onClick = {
                val curIdx = sqlOptions.indexOfFirst { kotlin.math.abs(it - settings.squelchDb) < 5f }
                val next = sqlOptions[(curIdx + 1) % sqlOptions.size]
                onCycleSquelch(next)
            },
        )
    }
}

@Composable
private fun QuickKeycap(label: String, onClick: () -> Unit) {
    val palette = LocalBandscopeColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(BandscopeRadius.keycap))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
            .clickable { onClick() }
            .padding(horizontal = BandscopeSpace.s8, vertical = BandscopeSpace.s4),
    ) {
        Text(
            text = label,
            style = BandscopeType.metaMono,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun NoticeStrip(message: String, onDismiss: () -> Unit) {
    val palette = LocalBandscopeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.control))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
            .padding(horizontal = BandscopeSpace.s12, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = BandscopeType.secondary,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "閉じる",
            style = BandscopeType.meta,
            color = palette.accent,
            modifier = Modifier
                .clickable { onDismiss() }
                .padding(start = BandscopeSpace.s8),
        )
    }
}

private fun formatKhz(hz: Double): String {
    val khz = hz / 1_000.0
    return if (khz % 1.0 == 0.0) "${khz.toInt()}k" else "${"%.2f".format(khz)}k"
}
