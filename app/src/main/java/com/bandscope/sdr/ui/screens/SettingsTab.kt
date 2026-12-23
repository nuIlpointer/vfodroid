package com.bandscope.sdr.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.service.UsbDeviceSummary
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.settings.OrientationMode
import com.bandscope.sdr.settings.SourceKind
import com.bandscope.sdr.settings.ThemeMode
import com.bandscope.sdr.settings.WaterfallColormap
import com.bandscope.sdr.settings.WindowKind
import com.bandscope.sdr.ui.chipRowScroll
import com.bandscope.sdr.ui.PlatformUi
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors
import kotlin.math.roundToInt

@Composable
fun SettingsTab(
    settings: AppSettings,
    usbDevices: List<UsbDeviceSummary>,
    allUsbDevices: List<UsbDeviceSummary>,
    selectedUsbDeviceName: String?,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onRefreshUsb: () -> Unit,
    onSelectUsbDevice: (String?) -> Unit,
    onPickIqFile: () -> Unit,
    onPickExternalJrPresets: () -> Unit,
    onResetBuiltinJrPresets: () -> Unit,
    onClearPeakHold: () -> Unit,
    onPickRecordingFolder: () -> Unit,
    onClearRecordingFolder: () -> Unit,
    onExportExistingRecordings: () -> Unit,
    onOpenRecordingFolder: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBandscopeColors.current
    var showBiasConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
        contentPadding = PaddingValues(bottom = BandscopeSpace.s16),
    ) {
        // 1. Input Source
        item {
            SettingsCard("入力ソース") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    SourceKind.entries.forEach { src ->
                        OptionChip(PlatformUi.sourceLabel(src), settings.sourceKind == src) {
                            onUpdateSettings { it.copy(sourceKind = src) }
                        }
                    }
                }

                when (settings.sourceKind) {
                    SourceKind.USB_OTG -> {
                        val activeDev = selectedUsbDeviceName?.let { name ->
                            allUsbDevices.firstOrNull { it.deviceName == name }
                        } ?: usbDevices.firstOrNull()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (activeDev != null) {
                                    val permText = if (activeDev.hasPermission) PlatformUi.USB_READY else PlatformUi.USB_NOT_READY
                                    "検出: ${activeDev.label} (${"%04x:%04x".format(activeDev.vendorId, activeDev.productId)}, $permText)"
                                } else {
                                    PlatformUi.usbNotFound(allUsbDevices.size)
                                },
                                style = BandscopeType.secondary,
                                color = palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            OptionChip("再検索", false) { onRefreshUsb() }
                        }
                        PlatformUi.usbSetupHint?.takeIf { activeDev?.hasPermission != true }?.let { hint ->
                            Text(text = hint, style = BandscopeType.meta, color = palette.warning)
                        }
                        if (allUsbDevices.isNotEmpty()) {
                            Text(
                                text = "検出中の USB デバイス (タップで手動選択)",
                                style = BandscopeType.meta,
                                color = palette.textMuted,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .chipRowScroll(),
                                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                            ) {
                                allUsbDevices.forEach { dev ->
                                    val tag = if (dev.isKnownRtl) "RTL" else "USB"
                                    val isSelected = activeDev?.deviceName == dev.deviceName
                                    OptionChip(
                                        label = "[$tag] ${dev.label} (${"%04x:%04x".format(dev.vendorId, dev.productId)})",
                                        selected = isSelected,
                                    ) {
                                        onSelectUsbDevice(dev.deviceName)
                                    }
                                }
                            }
                        }
                    }

                    SourceKind.RTL_TCP -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                        ) {
                            OutlinedTextField(
                                value = settings.rtlTcpHost,
                                onValueChange = { v -> onUpdateSettings { it.copy(rtlTcpHost = v) } },
                                singleLine = true,
                                label = { Text("ホスト / IP", style = BandscopeType.meta) },
                                modifier = Modifier.weight(1.7f),
                            )
                            OutlinedTextField(
                                value = settings.rtlTcpPort.toString(),
                                onValueChange = { v ->
                                    val port = v.filter { c -> c.isDigit() }.toIntOrNull() ?: 1234
                                    onUpdateSettings { it.copy(rtlTcpPort = port.coerceIn(1, 65535)) }
                                },
                                singleLine = true,
                                label = { Text("ポート", style = BandscopeType.meta) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    SourceKind.IQ_FILE -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = settings.iqFilePath.substringAfterLast('/').substringAfterLast('\\').ifEmpty { "未選択 (.wav / .cu8)" },
                                style = BandscopeType.secondary,
                                color = palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            OptionChip("ファイル選択", false) { onPickIqFile() }
                        }
                        SettingSwitchRow("ループ再生", settings.iqFileLoop) { v ->
                            onUpdateSettings { it.copy(iqFileLoop = v) }
                        }
                    }

                    SourceKind.SIMULATOR -> {
                        Text(
                            text = "内蔵テスト信号 (80–90 MHz FM / 118 MHz 航空 / 352.6 MHz JR-D 22波キャリア)",
                            style = BandscopeType.meta,
                            color = palette.textMuted,
                        )
                    }
                }
            }
        }

        // 2. RF Tuning
        item {
            SettingsCard("RF チューニング") {
                Text("サンプルレート", style = BandscopeType.meta, color = palette.textMuted)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    listOf(
                        240_000 to "240k",
                        256_000 to "256k",
                        300_000 to "300k",
                        1_024_000 to "1.024M",
                        2_048_000 to "2.048M",
                        2_400_000 to "2.4M",
                    ).forEach { (rate, label) ->
                        OptionChip(label, settings.sampleRateHz == rate) {
                            onUpdateSettings { it.copy(sampleRateHz = rate) }
                        }
                    }
                }

                SettingSwitchRow("自動ゲイン制御 (AGC)", settings.autoGain) { v ->
                    onUpdateSettings { it.copy(autoGain = v) }
                }

                if (!settings.autoGain) {
                    SettingSliderRow(
                        label = "RF ゲイン",
                        valueText = "${"%.1f".format(settings.gainDb)} dB",
                        value = settings.gainDb.toFloat(),
                        range = 0f..49.6f,
                        onChange = { v -> onUpdateSettings { it.copy(gainDb = (v * 10f).roundToInt() / 10.0) } },
                    )
                }

                SettingSliderRow(
                    label = "周波数補正 (PPM)",
                    valueText = "${settings.ppm} ppm",
                    value = settings.ppm.toFloat(),
                    range = -100f..100f,
                    onChange = { v -> onUpdateSettings { it.copy(ppm = v.roundToInt()) } },
                )

                Text("ダイレクトサンプリング", style = BandscopeType.meta, color = palette.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                    listOf(0 to "無効", 1 to "I ブランチ", 2 to "Q ブランチ (HF)").forEach { (mode, label) ->
                        OptionChip(label, settings.directSampling == mode) {
                            onUpdateSettings { it.copy(directSampling = mode) }
                        }
                    }
                }

                SettingSwitchRow("オフセットチューニング", settings.offsetTuning) { v ->
                    onUpdateSettings { it.copy(offsetTuning = v) }
                }

                SettingSwitchRow("バイアスティー給電 (DC)", settings.biasTee) { v ->
                    if (v) {
                        showBiasConfirm = true
                    } else {
                        onUpdateSettings { it.copy(biasTee = false) }
                    }
                }
            }
        }

        // 3. Spectrum & Waterfall
        item {
            SettingsCard("スペアナ・ウォーターフォール") {
                Text("FFT ポイント数", style = BandscopeType.meta, color = palette.textMuted)
                Row(
                    modifier = Modifier.chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    listOf(512, 1024, 2048, 4096, 8192).forEach { sz ->
                        OptionChip("$sz", settings.fftSize == sz) {
                            onUpdateSettings { it.copy(fftSize = sz) }
                        }
                    }
                }

                Text("窓関数", style = BandscopeType.meta, color = palette.textMuted)
                Row(
                    modifier = Modifier.chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    WindowKind.entries.forEach { w ->
                        OptionChip(w.label, settings.windowKind == w) {
                            onUpdateSettings { it.copy(windowKind = w) }
                        }
                    }
                }

                SettingSliderRow(
                    label = "平均化応答 (EMA)",
                    valueText = "${"%.2f".format(settings.averaging)}",
                    value = settings.averaging,
                    range = 0.08f..1.0f,
                    onChange = { v -> onUpdateSettings { it.copy(averaging = v) } },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("ピークホールド", style = BandscopeType.body, color = palette.textPrimary)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OptionChip("リセット", false) { onClearPeakHold() }
                        Switch(
                            checked = settings.peakHold,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(peakHold = v) } },
                            colors = switchColors(),
                        )
                    }
                }

                SettingSwitchRow("DC スパイク除去", settings.dcRemove) { v ->
                    onUpdateSettings { it.copy(dcRemove = v) }
                }

                SettingSliderRow(
                    label = "下限レベル (Floor)",
                    valueText = "${settings.dbMin.roundToInt()} dB",
                    value = settings.dbMin,
                    range = -125f..-50f,
                    onChange = { v ->
                        val nextMin = v.roundToInt().toFloat().coerceAtMost(settings.dbMax - 15f)
                        onUpdateSettings { it.copy(dbMin = nextMin) }
                    },
                )

                SettingSliderRow(
                    label = "上限レベル (Ceiling)",
                    valueText = "${settings.dbMax.roundToInt()} dB",
                    value = settings.dbMax,
                    range = -40f..0f,
                    onChange = { v ->
                        val nextMax = v.roundToInt().toFloat().coerceAtLeast(settings.dbMin + 15f)
                        onUpdateSettings { it.copy(dbMax = nextMax) }
                    },
                )

                Text("ウォーターフォール配色", style = BandscopeType.meta, color = palette.textMuted)
                Row(
                    modifier = Modifier.chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    WaterfallColormap.entries.forEach { cmap ->
                        OptionChip(cmap.label, settings.colormap == cmap) {
                            onUpdateSettings { it.copy(colormap = cmap) }
                        }
                    }
                }

                SettingSliderRow(
                    label = "スペアナ分割比率",
                    valueText = "${(settings.spectrumSplitRatio * 100).roundToInt()}%",
                    value = settings.spectrumSplitRatio,
                    range = 0.30f..0.70f,
                    onChange = { v -> onUpdateSettings { it.copy(spectrumSplitRatio = v) } },
                )
            }
        }

        // 4. Audio, Recording & JR Plugin
        item {
            SettingsCard("音声・録音・JR-D プラグイン") {
                SettingSliderRow(
                    label = "スケルチしきい値",
                    valueText = "${settings.squelchDb.roundToInt()} dBFS",
                    value = settings.squelchDb,
                    range = -120f..-20f,
                    onChange = { v -> onUpdateSettings { it.copy(squelchDb = v.roundToInt().toFloat()) } },
                )

                Text("FM ディエンファシス", style = BandscopeType.meta, color = palette.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                    listOf(50 to "50 µs (日本)", 75 to "75 µs (米国)", 0 to "オフ").forEach { (us, lbl) ->
                        OptionChip(lbl, settings.deemphasisUs == us) {
                            onUpdateSettings { it.copy(deemphasisUs = us) }
                        }
                    }
                }

                SettingSwitchRow("JR-D 通話音声を優先再生", settings.jrAudioPriority) { v ->
                    onUpdateSettings { it.copy(jrAudioPriority = v) }
                }
                SettingSwitchRow("スペアナ上に JR-D 波マーカー表示", settings.showJrOverlay) { v ->
                    onUpdateSettings { it.copy(showJrOverlay = v) }
                }
                SettingSwitchRow("録音: 通話音声 (.wav)", settings.jrRecordAudio) { v ->
                    onUpdateSettings { it.copy(jrRecordAudio = v) }
                }
                SettingSwitchRow("録音: データ電文 (.jsonl)", settings.jrRecordDataMessages) { v ->
                    onUpdateSettings { it.copy(jrRecordDataMessages = v) }
                }
                SettingSwitchRow("録音: 生フレーム (.jsonl)", settings.jrRecordRawFrames) { v ->
                    onUpdateSettings { it.copy(jrRecordRawFrames = v) }
                }

                SettingSliderRow(
                    label = "自動録音: 無音で区切るまで",
                    valueText = "${settings.jrAutoRecordHangSec} 秒",
                    value = settings.jrAutoRecordHangSec.toFloat(),
                    range = 2f..30f,
                    onChange = { v ->
                        onUpdateSettings { it.copy(jrAutoRecordHangSec = v.roundToInt()) }
                    },
                )

                Text("録音保存先", style = BandscopeType.meta, color = palette.textMuted)
                Text(
                    text = settings.recordingFolderLabel.ifBlank {
                        PlatformUi.DEFAULT_RECORDING_FOLDER
                    },
                    style = BandscopeType.secondary,
                    color = palette.textSecondary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    OptionChip("保存先を選択", false) { onPickRecordingFolder() }
                    onOpenRecordingFolder?.let { open -> OptionChip("フォルダを開く", false) { open() } }
                    if (settings.recordingTreeUri.isNotBlank()) {
                        OptionChip("既存録音を書き出し", false) { onExportExistingRecordings() }
                        OptionChip("標準に戻す", false) { onClearRecordingFolder() }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                    OptionChip("外部 JR プリセット読込", false) { onPickExternalJrPresets() }
                    OptionChip("組み込みに戻す", false) { onResetBuiltinJrPresets() }
                }
            }
        }

        // 5. Display & Operation
        item {
            SettingsCard("表示・操作") {
                Text("配色テーマ", style = BandscopeType.meta, color = palette.textMuted)
                Row(
                    modifier = Modifier.chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    ThemeMode.entries.forEach { t ->
                        OptionChip(t.label, settings.themeMode == t) {
                            onUpdateSettings { it.copy(themeMode = t) }
                        }
                    }
                }

                Text("画面向き", style = BandscopeType.meta, color = palette.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                    OrientationMode.entries.forEach { o ->
                        OptionChip(o.label, settings.orientationMode == o) {
                            onUpdateSettings { it.copy(orientationMode = o) }
                        }
                    }
                }

                SettingSwitchRow("受信中は画面消灯を抑止", settings.keepScreenAwake) { v ->
                    onUpdateSettings { it.copy(keepScreenAwake = v) }
                }

                Text("同調ステップ / スナップ", style = BandscopeType.meta, color = palette.textMuted)
                Row(
                    modifier = Modifier.chipRowScroll(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    listOf(
                        6_250L to "6.25 kHz",
                        12_500L to "12.5 kHz",
                        25_000L to "25 kHz",
                        100_000L to "100 kHz",
                    ).forEach { (step, lbl) ->
                        OptionChip(lbl, settings.stepHz == step) {
                            onUpdateSettings { it.copy(stepHz = step, gridSnapHz = step) }
                        }
                    }
                }
            }
        }

        // 6. Legal & Attribution
        item {
            SettingsCard("法令・ライセンス情報") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s12),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(BandscopeRadius.control))
                            .background(palette.bg)
                            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = PlatformUi.appLogo(),
                            contentDescription = "VfoDroid ロゴ",
                            modifier = Modifier
                                .size(36.dp)
                                .graphicsLayer(scaleX = 1.35f, scaleY = 1.35f),
                        )
                    }
                    Text(
                        text = "VfoDroid 1.0.0",
                        style = BandscopeType.bodyMedium,
                        color = palette.textPrimary,
                    )
                }
                Text(
                    text = "電波法第59条に基づき、特定の相手方に対して行われる無線通信を傍受してその存在や内容を第三者に漏らし、または窃用することは禁じられています。技術検証および法規を遵守した範囲でご利用ください。",
                    style = BandscopeType.secondary,
                    color = palette.textSecondary,
                )
                Text(
                    text = "JR-D 復調・音声合成エンジン: soltia48/jr-conventional-line-radio-receiver (MIT License, Copyright (c) 2026 KIRISHIKI Yudai)",
                    style = BandscopeType.meta,
                    color = palette.textMuted,
                )
                Text(
                    text = "RTL2832U / R82xx USB ドライバー実装参考: osmocom/rtl-sdr (GPL-2.0-or-later)",
                    style = BandscopeType.meta,
                    color = palette.textMuted,
                )
                Text(
                    text = "UI デザインシステム: unslop by Damir Sokolovsky (@heydamir, CC BY 4.0)",
                    style = BandscopeType.meta,
                    color = palette.textMuted,
                )
            }
        }
    }

    if (showBiasConfirm) {
        AlertDialog(
            onDismissRequest = { showBiasConfirm = false },
            containerColor = palette.card,
            title = {
                Text("バイアスティー給電を有効にしますか", style = BandscopeType.sectionTitle, color = palette.textPrimary)
            },
            text = {
                Text(
                    "チューナーのアンテナ端子から DC 電圧を供給します。DC 短絡するアンテナに直接接続すると故障の原因になります。外部 LNA 等を接続している場合のみ有効にしてください。",
                    style = BandscopeType.body,
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBiasConfirm = false
                        onUpdateSettings { it.copy(biasTee = true) }
                    },
                ) {
                    Text("有効にする", color = palette.warning)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBiasConfirm = false }) {
                    Text("キャンセル", color = palette.textSecondary)
                }
            },
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.card))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
            .padding(BandscopeSpace.s16),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s12),
    ) {
        Text(text = title, style = BandscopeType.sectionTitle, color = palette.textPrimary)
        content()
    }
}

@Composable
private fun OptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(BandscopeRadius.control))
            .background(if (selected) palette.raised else palette.bg)
            .border(
                1.dp,
                if (selected) palette.accent else palette.hairline,
                RoundedCornerShape(BandscopeRadius.control),
            )
            .clickable { onClick() }
            .padding(horizontal = BandscopeSpace.s12, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = BandscopeType.secondary,
            color = if (selected) palette.textPrimary else palette.textSecondary,
        )
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = BandscopeType.body, color = palette.textPrimary)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = switchColors(),
        )
    }
}

@Composable
private fun SettingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, style = BandscopeType.secondary, color = palette.textSecondary)
            Text(text = valueText, style = BandscopeType.metaMono, color = palette.textPrimary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
                inactiveTrackColor = palette.raised,
            ),
        )
    }
}

@Composable
private fun switchColors() = LocalBandscopeColors.current.let { palette ->
    SwitchDefaults.colors(
        checkedThumbColor = palette.accentInk,
        checkedTrackColor = palette.accent,
        uncheckedThumbColor = palette.textMuted,
        uncheckedTrackColor = palette.raised,
    )
}
