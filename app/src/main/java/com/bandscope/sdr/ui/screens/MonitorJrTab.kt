package com.bandscope.sdr.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.nativebridge.JrChannelStatus
import com.bandscope.sdr.nativebridge.JrOperationReception
import com.bandscope.sdr.nativebridge.JrOperationRow
import com.bandscope.sdr.nativebridge.JrReceivePreset
import com.bandscope.sdr.nativebridge.JrReceivedMessage
import com.bandscope.sdr.nativebridge.JrSnapshot
import com.bandscope.sdr.nativebridge.StreamTelemetry
import com.bandscope.sdr.plugin.JrDataFormatter
import com.bandscope.sdr.plugin.JrDigitalPluginHelper
import com.bandscope.sdr.plugin.NoticeCardModel
import com.bandscope.sdr.plugin.ServiceInfoCardModel
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.ui.components.ConstellationView
import com.bandscope.sdr.ui.icons.BandscopeIcons
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors
import kotlin.math.roundToLong

@Composable
fun MonitorJrTab(
    settings: AppSettings,
    telemetry: StreamTelemetry,
    jrSnapshot: JrSnapshot,
    jrPresets: List<JrReceivePreset>,
    onToggleMute: () -> Unit,
    onAudioGainChange: (Float) -> Unit,
    onToggleJrPlugin: (Boolean) -> Unit,
    onSelectJrPreset: (String) -> Unit,
    onToggleJrChannel: (String, Boolean) -> Unit,
    onPinJrChannel: (String?) -> Unit,
    onApplyJrRoutes: (Set<String>) -> Unit,
    onToggleSimpleList: (Boolean) -> Unit,
    onToggleJrRecording: () -> Unit,
    onToggleIqRecording: () -> Unit,
    onTuneVfoHz: (Long) -> Unit,
    onPickRecordingFolder: () -> Unit,
    onToggleCustomFollowVfo: (Boolean) -> Unit,
    onSelectCustomVfoFormat: (String) -> Unit,
    onAddCustomChannel: (frequencyHz: Long, label: String, format: String) -> Unit,
    onAddCurrentVfoChannel: () -> Unit,
    onToggleCustomChannel: (String, Boolean) -> Unit,
    onDeleteCustomChannel: (String) -> Unit,
    onToggleAutoAcquire: (Boolean) -> Unit,
    onToggleAutoRecord: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBandscopeColors.current
    var subView by remember { mutableStateOf(0) } // 0: チャンネル一覧, 1: データ・運行
    var showRoutePicker by remember { mutableStateOf(false) }
    var showAddCustomDialog by remember { mutableStateOf(false) }
    val isCustomMode = JrDigitalPluginHelper.isCustomPreset(settings.jrPresetId)

    val activePreset = remember(jrPresets, settings.jrPresetId, isCustomMode) {
        if (isCustomMode) {
            null
        } else {
            jrPresets.firstOrNull { it.id == settings.jrPresetId } ?: jrPresets.firstOrNull()
        }
    }
    val enabledSet = remember(settings.jrEnabledChannels, activePreset, settings.jrAutoAcquire) {
        if (settings.jrAutoAcquire || settings.jrEnabledChannels.isEmpty()) {
            activePreset?.channels?.map { it.id }?.toSet() ?: emptySet()
        } else {
            settings.jrEnabledChannels.toSet()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
        contentPadding = PaddingValues(bottom = BandscopeSpace.s16),
    ) {
        item {
            // S-Meter + Audio Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(BandscopeRadius.card))
                    .background(palette.card)
                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
                    .padding(horizontal = BandscopeSpace.s12, vertical = BandscopeSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                val meterNorm = ((telemetry.channelDbfs + 115f) / 90f).coerceIn(0f, 1f)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "レベル ${"%.1f".format(telemetry.channelDbfs)} dBFS",
                            style = BandscopeType.metaMono,
                            color = palette.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (telemetry.squelchOpen) "スケルチ 開" else "スケルチ 閉",
                            style = BandscopeType.metaMono,
                            color = if (telemetry.squelchOpen) palette.positive else palette.textMuted,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Spacer(modifier = Modifier.height(BandscopeSpace.s4))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(BandscopeRadius.keycap))
                            .background(palette.raised),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(meterNorm)
                                .height(6.dp)
                                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                .background(if (telemetry.squelchOpen) palette.accent else palette.textMuted),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(BandscopeRadius.control))
                        .background(palette.raised)
                        .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                        .clickable { onToggleMute() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (settings.audioMuted) BandscopeIcons.VolumeOff else BandscopeIcons.VolumeOn,
                        contentDescription = "ミュート切替",
                        tint = if (settings.audioMuted) palette.negative else palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Slider(
                    value = settings.audioGain,
                    onValueChange = onAudioGainChange,
                    valueRange = 0.2f..2.5f,
                    modifier = Modifier.width(76.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = palette.accent,
                        activeTrackColor = palette.accent,
                        inactiveTrackColor = palette.raised,
                    ),
                )
            }
        }

        // Raw IQ Recording Bar (available across all bands/modes for capture & replay)
        item {
            val isIqRec = telemetry.iqRecording
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(BandscopeRadius.card))
                    .background(palette.card)
                    .border(
                        1.dp,
                        if (isIqRec) palette.negative else palette.hairline,
                        RoundedCornerShape(BandscopeRadius.card),
                    )
                    .padding(horizontal = BandscopeSpace.s12, vertical = BandscopeSpace.s8),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isIqRec) "IQ 生録音中 (PCM16 WAV)" else "IQ 生録音 (PCM16 WAV)",
                        style = BandscopeType.secondary,
                        color = if (isIqRec) palette.textPrimary else palette.textSecondary,
                    )
                    if (isIqRec) {
                        val mb = telemetry.iqRecBytes / 1_048_576.0
                        val dropTag = if (telemetry.iqRecDropped > 0L) {
                            " · ドロップ ${telemetry.iqRecDropped}"
                        } else {
                            ""
                        }
                        Text(
                            text = "${"%.1f".format(telemetry.iqRecSeconds)}s · ${"%.1f".format(mb)} MB$dropTag",
                            style = BandscopeType.metaMono,
                            color = palette.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(BandscopeSpace.s8))
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(BandscopeRadius.control))
                        .background(if (isIqRec) palette.negative else palette.raised)
                        .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                        .clickable { onToggleIqRecording() }
                        .padding(horizontal = BandscopeSpace.s12),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isIqRec) "IQ 停止" else "IQ 録音",
                        style = BandscopeType.bodyMedium,
                        color = if (isIqRec) palette.accentInk else palette.textPrimary,
                    )
                }
            }
        }

        // JR Digital Train Radio Plugin Header Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(BandscopeRadius.card))
                    .background(palette.card)
                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
                    .padding(BandscopeSpace.s12),
                verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "JR 在来線デジタル列車無線",
                        style = BandscopeType.sectionTitle,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = settings.jrPluginEnabled,
                        onCheckedChange = onToggleJrPlugin,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = palette.accentInk,
                            checkedTrackColor = palette.accent,
                            uncheckedThumbColor = palette.textMuted,
                            uncheckedTrackColor = palette.raised,
                        ),
                    )
                }

                if (settings.jrPluginEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                    ) {
                        jrPresets.forEach { preset ->
                            val selected = preset.id == settings.jrPresetId
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(if (selected) palette.raised else palette.bg)
                                    .border(
                                        1.dp,
                                        if (selected) palette.accent else palette.hairline,
                                        RoundedCornerShape(BandscopeRadius.control),
                                    )
                                    .clickable { onSelectJrPreset(preset.id) }
                                    .padding(horizontal = BandscopeSpace.s12, vertical = 6.dp),
                            ) {
                                Text(
                                    text = preset.label,
                                    style = BandscopeType.secondary,
                                    color = if (selected) palette.textPrimary else palette.textSecondary,
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(BandscopeRadius.control))
                                .background(if (isCustomMode) palette.raised else palette.bg)
                                .border(
                                    1.dp,
                                    if (isCustomMode) palette.accent else palette.hairline,
                                    RoundedCornerShape(BandscopeRadius.control),
                                )
                                .clickable { onSelectJrPreset(JrDigitalPluginHelper.CUSTOM_PRESET_ID) }
                                .padding(horizontal = BandscopeSpace.s12, vertical = 6.dp),
                        ) {
                            Text(
                                text = "任意周波数",
                                style = BandscopeType.secondary,
                                color = if (isCustomMode) palette.textPrimary else palette.textSecondary,
                            )
                        }
                    }

                    AutoModeRow(
                        title = "自動捕捉",
                        detail = when {
                            settings.jrAutoAcquire && telemetry.running ->
                                JrDigitalPluginHelper.autoAcquireSummary(jrSnapshot)
                            isCustomMode -> "受信帯域内で復調できる波を自動で追加"
                            else -> "受信できた系統 (D5 など) を自動で復調"
                        },
                        active = settings.jrAutoAcquire && jrSnapshot.acquiredChannels.isNotEmpty(),
                        checked = settings.jrAutoAcquire,
                        onCheckedChange = onToggleAutoAcquire,
                    )
                    val rec = jrSnapshot.recording
                    AutoModeRow(
                        title = "自動録音",
                        detail = when {
                            !settings.jrAutoRecord -> "音声を復号できた通話だけを録音"
                            rec.isManualRecording -> "手動録音中 (停止後に自動録音へ戻ります)"
                            rec.auto && rec.state == "recording" ->
                                "録音中 ${"%.1f".format(rec.pcmSamples / 8000.0)} 秒"
                            rec.auto && rec.state == "failed" -> rec.error ?: "録音に失敗しました"
                            else -> "音声待ち · 保存済み ${jrSnapshot.autoRecorded.size} 件"
                        },
                        active = rec.auto && rec.state == "recording",
                        checked = settings.jrAutoRecord,
                        onCheckedChange = onToggleAutoRecord,
                    )

                    if (!isCustomMode &&
                        jrSnapshot.running &&
                        jrSnapshot.channels.isNotEmpty() &&
                        jrSnapshot.channels.none { it.inBand }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                .background(palette.bg)
                                .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                                .padding(horizontal = BandscopeSpace.s8, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "現在の受信帯域はプリセット外です",
                                style = BandscopeType.meta,
                                color = palette.warning,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "任意周波数へ切替",
                                style = BandscopeType.meta,
                                color = palette.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                    .clickable { onSelectJrPreset(JrDigitalPluginHelper.CUSTOM_PRESET_ID) }
                                    .padding(horizontal = BandscopeSpace.s4, vertical = 2.dp),
                            )
                        }
                    }

                    if (isCustomMode) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(BandscopeRadius.control))
                                .background(palette.bg)
                                .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                .padding(horizontal = BandscopeSpace.s12, vertical = BandscopeSpace.s8),
                            verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "VFO 追従 (${"%.5f".format(settings.vfoHz / 1_000_000.0)} MHz)",
                                        style = BandscopeType.bodyMedium,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = "現在の VFO 周波数を自動復調",
                                        style = BandscopeType.meta,
                                        color = palette.textMuted,
                                    )
                                }
                                Switch(
                                    checked = settings.jrCustomFollowVfo,
                                    onCheckedChange = onToggleCustomFollowVfo,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = palette.accentInk,
                                        checkedTrackColor = palette.accent,
                                        uncheckedThumbColor = palette.textMuted,
                                        uncheckedTrackColor = palette.raised,
                                    ),
                                )
                            }

                            if (settings.jrCustomFollowVfo) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "方式",
                                        style = BandscopeType.meta,
                                        color = palette.textMuted,
                                    )
                                    listOf(
                                        "slotted" to "通常 (スロット)",
                                        "common" to "共用 (Common)",
                                    ).forEach { (fmt, lbl) ->
                                        val activeFmt =
                                            JrDigitalPluginHelper.normalizeFormat(settings.jrCustomVfoFormat) == fmt
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                                .background(if (activeFmt) palette.raised else palette.card)
                                                .border(
                                                    1.dp,
                                                    if (activeFmt) palette.accent else palette.hairline,
                                                    RoundedCornerShape(BandscopeRadius.keycap),
                                                )
                                                .clickable { onSelectCustomVfoFormat(fmt) }
                                                .padding(horizontal = BandscopeSpace.s8, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = lbl,
                                                style = BandscopeType.meta,
                                                color = if (activeFmt) palette.textPrimary else palette.textSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(palette.raised)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                    .clickable { showAddCustomDialog = true }
                                    .padding(horizontal = BandscopeSpace.s8),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "+ 周波数追加",
                                    style = BandscopeType.secondary,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(palette.raised)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                    .clickable { onAddCurrentVfoChannel() }
                                    .padding(horizontal = BandscopeSpace.s8),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "現在 VFO 登録",
                                    style = BandscopeType.secondary,
                                    color = palette.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            val isRecording = jrSnapshot.recording.isManualRecording
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(if (isRecording) palette.negative else palette.raised)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                    .clickable { onToggleJrRecording() }
                                    .padding(horizontal = BandscopeSpace.s12),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (isRecording) "録音停止" else "録音開始",
                                    style = BandscopeType.bodyMedium,
                                    color = if (isRecording) palette.accentInk else palette.textSecondary,
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(palette.raised)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                    .clickable { showRoutePicker = true }
                                    .padding(horizontal = BandscopeSpace.s12),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "路線から選ぶ (${activePreset?.routes?.size ?: 0}区間)",
                                    style = BandscopeType.bodyMedium,
                                    color = palette.textPrimary,
                                )
                            }

                            val isRecording = jrSnapshot.recording.isManualRecording
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(if (isRecording) palette.negative else palette.raised)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                    .clickable { onToggleJrRecording() }
                                    .padding(horizontal = BandscopeSpace.s12),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (isRecording) "録音停止" else "録音開始",
                                    style = BandscopeType.bodyMedium,
                                    color = if (isRecording) palette.accentInk else palette.textSecondary,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(BandscopeRadius.keycap))
                            .clickable { onPickRecordingFolder() }
                            .padding(horizontal = BandscopeSpace.s4, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "保存先: ${settings.recordingFolderLabel.ifBlank { "アプリ専用フォルダ" }}",
                            style = BandscopeType.meta,
                            color = palette.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(BandscopeSpace.s8))
                        Text(
                            text = "変更",
                            style = BandscopeType.meta,
                            color = palette.accent,
                        )
                    }
                }
            }
        }

        if (settings.jrPluginEnabled) {
            // Diagnostics & Constellation Moment
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(BandscopeRadius.card))
                        .background(palette.card)
                        .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
                        .padding(BandscopeSpace.s12),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s12),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConstellationView(
                        points = jrSnapshot.constellation,
                        evmPercent = jrSnapshot.evmPercent,
                        sizeDp = 104.dp,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
                    ) {
                        val lockedCount = jrSnapshot.channels.count { it.frameLocked }
                        val inBandCount = jrSnapshot.channels.count { it.inBand }
                        val voiceTotal = jrSnapshot.channels.sumOf { it.voiceFrames }
                        val dataTotal = jrSnapshot.channels.sumOf { it.data.validFrames }
                        val droppedTotal = jrSnapshot.channels.sumOf { it.droppedBlocks }
                        MetricLine("フレーム同期", "$lockedCount / $inBandCount 波")
                        MetricLine("デシメーション", "${jrSnapshot.decimation}x (${(jrSnapshot.effectiveRate / 1000).toInt()} kS/s)")
                        MetricLine("音声 / データ", "$voiceTotal / $dataTotal")
                        if (droppedTotal > 0L) {
                            MetricLine("ドロップ", "$droppedTotal ブロック")
                        }

                        val selCh = jrSnapshot.channels.firstOrNull { it.id == jrSnapshot.selectedChannel }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = selCh?.let {
                                    val modeTag = if (jrSnapshot.autoSelectCall) "自動" else "固定"
                                    "[$modeTag] ${it.label}"
                                } ?: "通話待機中",
                                style = BandscopeType.secondary,
                                color = if (selCh != null) palette.accent else palette.textMuted,
                            )
                            if (!jrSnapshot.autoSelectCall) {
                                Text(
                                    text = "自動へ",
                                    style = BandscopeType.meta,
                                    color = palette.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                        .clickable { onPinJrChannel(null) }
                                        .padding(horizontal = BandscopeSpace.s8, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Sub-view & Density Switch
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                        listOf("チャンネル一覧", "データ・運行").forEachIndexed { idx, title ->
                            val active = subView == idx
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(BandscopeRadius.control))
                                    .background(if (active) palette.raised else palette.card)
                                    .border(
                                        1.dp,
                                        if (active) palette.accent else palette.hairline,
                                        RoundedCornerShape(BandscopeRadius.control),
                                    )
                                    .clickable { subView = idx }
                                    .padding(horizontal = BandscopeSpace.s12, vertical = 6.dp),
                            ) {
                                Text(
                                    text = title,
                                    style = BandscopeType.secondary,
                                    color = if (active) palette.textPrimary else palette.textSecondary,
                                )
                            }
                        }
                    }

                    if (subView == 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                .background(palette.raised)
                                .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                                .clickable { onToggleSimpleList(!settings.jrSimpleList) }
                                .padding(horizontal = BandscopeSpace.s8, vertical = 4.dp),
                        ) {
                            Text(
                                text = if (settings.jrSimpleList) "簡易表示" else "詳細表示",
                                style = BandscopeType.meta,
                                color = palette.textSecondary,
                            )
                        }
                    }
                }
            }

            if (subView == 0) {
                val statusById = jrSnapshot.channels.associateBy { it.id }
                if (isCustomMode) {
                    val vfoCoveredByRegistered = settings.jrCustomChannels.any {
                        it.enabled && it.frequencyHz == settings.vfoHz
                    }
                    if (settings.jrCustomFollowVfo && !vfoCoveredByRegistered) {
                        item(key = JrDigitalPluginHelper.CUSTOM_VFO_CHANNEL_ID) {
                            val vfoSelected =
                                jrSnapshot.selectedChannel == JrDigitalPluginHelper.CUSTOM_VFO_CHANNEL_ID
                            JrChannelRow(
                                label = "VFO 追従",
                                freqHz = settings.vfoHz,
                                format = settings.jrCustomVfoFormat,
                                note = "現在 VFO を自動復調",
                                checked = true,
                                selected = vfoSelected,
                                status = statusById[JrDigitalPluginHelper.CUSTOM_VFO_CHANNEL_ID],
                                simpleMode = settings.jrSimpleList,
                                onCheckedChange = { onToggleCustomFollowVfo(it) },
                                onClickRow = {
                                    onPinJrChannel(
                                        if (vfoSelected && !jrSnapshot.autoSelectCall) {
                                            null
                                        } else {
                                            JrDigitalPluginHelper.CUSTOM_VFO_CHANNEL_ID
                                        },
                                    )
                                },
                                onDelete = null,
                            )
                        }
                    }

                    items(settings.jrCustomChannels, key = { it.id }) { ch ->
                        val st = statusById[ch.id]
                        val isSelected = jrSnapshot.selectedChannel == ch.id
                        JrChannelRow(
                            label = ch.label,
                            freqHz = ch.frequencyHz,
                            format = ch.format,
                            note = "",
                            checked = ch.enabled,
                            selected = isSelected,
                            status = st,
                            simpleMode = settings.jrSimpleList,
                            onCheckedChange = { onToggleCustomChannel(ch.id, it) },
                            onClickRow = {
                                onTuneVfoHz(ch.frequencyHz)
                                if (ch.enabled) {
                                    onPinJrChannel(if (isSelected && !jrSnapshot.autoSelectCall) null else ch.id)
                                }
                            },
                            onDelete = { onDeleteCustomChannel(ch.id) },
                        )
                    }

                    items(jrSnapshot.channels.filter { it.auto }, key = { it.id }) { ch ->
                        val hz = ch.frequencyHz.roundToLong()
                        val isSelected = jrSnapshot.selectedChannel == ch.id
                        JrChannelRow(
                            label = "自動検出",
                            freqHz = hz,
                            format = ch.format,
                            note = "",
                            checked = true,
                            selected = isSelected,
                            status = ch,
                            simpleMode = settings.jrSimpleList,
                            onCheckedChange = null,
                            onClickRow = {
                                onPinJrChannel(if (isSelected && !jrSnapshot.autoSelectCall) null else ch.id)
                            },
                            onRegister = { onAddCustomChannel(hz, "", "slotted") },
                        )
                    }

                    if (!settings.jrAutoAcquire && !settings.jrCustomFollowVfo && settings.jrCustomChannels.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(BandscopeRadius.card))
                                    .background(palette.card)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
                                    .padding(BandscopeSpace.s16),
                            ) {
                                Text(
                                    text = "自動捕捉か VFO 追従をオンにするか、周波数を追加して復調対象を登録してください",
                                    style = BandscopeType.secondary,
                                    color = palette.textMuted,
                                )
                            }
                        }
                    }
                } else {
                    val presetChannels = activePreset?.channels ?: emptyList()
                    items(presetChannels, key = { it.id }) { cfg ->
                        val st = statusById[cfg.id]
                        val isChecked = cfg.id in enabledSet
                        val isSelected = jrSnapshot.selectedChannel == cfg.id
                        val note = activePreset?.channelNotes?.get(cfg.id).orEmpty()
                        JrChannelRow(
                            label = cfg.label,
                            freqHz = cfg.frequencyHz.toLong(),
                            format = cfg.format,
                            note = note,
                            checked = isChecked,
                            selected = isSelected,
                            status = st,
                            simpleMode = settings.jrSimpleList,
                            onCheckedChange = { onToggleJrChannel(cfg.id, it) },
                            onClickRow = {
                                onTuneVfoHz(cfg.frequencyHz.toLong())
                                if (isChecked) {
                                    onPinJrChannel(if (isSelected && !jrSnapshot.autoSelectCall) null else cfg.id)
                                }
                            },
                        )
                    }
                }
            } else {
                // Operation monitor + ServiceInformation + Notice + Decoded messages
                item {
                    OperationMonitorCard(op = jrSnapshot.operationMonitor, isCustomMode = isCustomMode)
                }

                val allMessages = jrSnapshot.channels
                    .flatMap { ch -> ch.messages.map { ch.label to it } }
                val serviceMessages = allMessages.filter { it.second.message.kind == "ServiceInformation" }
                val noticeMessages = allMessages.filter { it.second.message.kind == "Notice" }
                val otherMessages = allMessages.filter {
                    it.second.message.kind != "ServiceInformation" &&
                        it.second.message.kind != "Notice" &&
                        it.second.message.kind != "OperationSummary"
                }

                if (serviceMessages.isNotEmpty()) {
                    item {
                        Text(
                            text = "旅客一斉情報 (${serviceMessages.size} 件)",
                            style = BandscopeType.sectionTitle,
                            color = palette.textPrimary,
                            modifier = Modifier.padding(top = BandscopeSpace.s4),
                        )
                    }
                    items(serviceMessages) { (chLabel, rec) ->
                        ServiceInfoCard(
                            channelLabel = chLabel,
                            rec = rec,
                            model = JrDataFormatter.parseServiceInformation(rec),
                        )
                    }
                }

                if (noticeMessages.isNotEmpty()) {
                    item {
                        Text(
                            text = "運転通告 (${noticeMessages.size} 件)",
                            style = BandscopeType.sectionTitle,
                            color = palette.textPrimary,
                            modifier = Modifier.padding(top = BandscopeSpace.s4),
                        )
                    }
                    items(noticeMessages) { (chLabel, rec) ->
                        NoticeCard(
                            channelLabel = chLabel,
                            rec = rec,
                            model = JrDataFormatter.parseNotice(rec),
                        )
                    }
                }

                item {
                    DataMessageLogHeader(
                        totalCount = otherMessages.size,
                    )
                }

                if (otherMessages.isEmpty()) {
                    if (serviceMessages.isEmpty() && noticeMessages.isEmpty() && jrSnapshot.operationMonitor == null) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(BandscopeRadius.card))
                                    .background(palette.card)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
                                    .padding(BandscopeSpace.s16),
                            ) {
                                Text(
                                    text = "復号されたデータ電文はまだありません",
                                    style = BandscopeType.secondary,
                                    color = palette.textMuted,
                                )
                            }
                        }
                    }
                } else {
                    items(otherMessages.take(40)) { (chLabel, rec) ->
                        DecodedMessageCard(chLabel = chLabel, rec = rec)
                    }
                }
            }
        }
    }

    if (showRoutePicker && activePreset != null) {
        RoutePickerDialog(
            preset = activePreset,
            onDismiss = { showRoutePicker = false },
            onApply = { selectedIds ->
                showRoutePicker = false
                onApplyJrRoutes(selectedIds)
            },
        )
    }

    if (showAddCustomDialog) {
        AddCustomChannelDialog(
            initialVfoHz = settings.vfoHz,
            initialFormat = settings.jrCustomVfoFormat,
            onDismiss = { showAddCustomDialog = false },
            onAdd = { hz, label, fmt ->
                showAddCustomDialog = false
                onAddCustomChannel(hz, label, fmt)
            },
        )
    }
}

@Composable
private fun AutoModeRow(
    title: String,
    detail: String,
    active: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = BandscopeType.bodyMedium, color = palette.textPrimary)
            Text(
                text = detail,
                style = BandscopeType.meta,
                color = if (active) palette.accent else palette.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(BandscopeSpace.s8))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.accentInk,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textMuted,
                uncheckedTrackColor = palette.raised,
            ),
        )
    }
}

@Composable
private fun MetricLine(label: String, value: String) {
    val palette = LocalBandscopeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = BandscopeType.meta, color = palette.textMuted)
        Text(text = value, style = BandscopeType.metaMono, color = palette.textPrimary)
    }
}

@Composable
private fun JsonPreviewBox(jsonText: String) {
    val palette = LocalBandscopeColors.current
    val clipboardManager = LocalClipboardManager.current
    var copied by remember(jsonText) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.keycap))
            .background(palette.bg)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
            .padding(BandscopeSpace.s8),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "JSON",
                style = BandscopeType.metaMono,
                color = palette.textMuted,
            )
            Text(
                text = if (copied) "コピー済み" else "コピー",
                style = BandscopeType.meta,
                color = palette.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(BandscopeRadius.keycap))
                    .clickable {
                        clipboardManager.setText(AnnotatedString(jsonText))
                        copied = true
                    }
                    .padding(horizontal = BandscopeSpace.s8, vertical = 2.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            Text(
                text = jsonText,
                style = BandscopeType.metaMono,
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun OperationMonitorCard(
    op: JrOperationReception?,
    isCustomMode: Boolean = false,
) {
    val palette = LocalBandscopeColors.current
    var delayedOnly by remember { mutableStateOf(false) }
    var showJson by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.card))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
            .padding(BandscopeSpace.s12),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "列車運行モニタ",
                style = BandscopeType.sectionTitle,
                color = palette.textPrimary,
            )
            if (op != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(BandscopeRadius.keycap))
                            .background(if (delayedOnly) palette.raised else palette.bg)
                            .border(
                                1.dp,
                                if (delayedOnly) palette.accent else palette.hairline,
                                RoundedCornerShape(BandscopeRadius.keycap),
                            )
                            .clickable { delayedOnly = !delayedOnly }
                            .padding(horizontal = BandscopeSpace.s8, vertical = 3.dp),
                    ) {
                        Text(
                            text = if (delayedOnly) "遅延のみ" else "全線区",
                            style = BandscopeType.meta,
                            color = if (delayedOnly) palette.accent else palette.textSecondary,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(BandscopeRadius.keycap))
                            .background(if (showJson) palette.raised else palette.bg)
                            .border(
                                1.dp,
                                if (showJson) palette.accent else palette.hairline,
                                RoundedCornerShape(BandscopeRadius.keycap),
                            )
                            .clickable { showJson = !showJson }
                            .padding(horizontal = BandscopeSpace.s8, vertical = 3.dp),
                    ) {
                        Text(
                            text = if (showJson) "JSON 閉じる" else "JSON 表示",
                            style = BandscopeType.meta,
                            color = if (showJson) palette.accent else palette.textSecondary,
                        )
                    }
                }
            }
        }

        if (op == null) {
            Text(
                text = if (isCustomMode) {
                    "運行表データを受信すると、線区別の遅延列車・在線列車・最大遅れ・該当列番が表示されます"
                } else {
                    "旅客一斉情報波 (352.625 MHz) から運行表を受信すると、線区別の遅延列車・在線列車・最大遅れ・該当列番が表示されます"
                },
                style = BandscopeType.secondary,
                color = palette.textMuted,
            )
        } else {
            val totalOnLine = op.summary.rows.sumOf { it.onLine ?: 0 }
            val totalDelayed = op.summary.rows.sumOf { it.delayed ?: 0 }
            val maxDelay = op.summary.rows.maxOfOrNull { it.maxDelayMin ?: 0 } ?: 0
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(BandscopeRadius.control))
                    .background(palette.bg)
                    .padding(horizontal = BandscopeSpace.s8, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "在線計 $totalOnLine · 遅延計 $totalDelayed · 最大 ${maxDelay}分",
                        style = BandscopeType.metaMono,
                        color = if (totalDelayed > 0 || maxDelay > 0) palette.warning else palette.positive,
                    )
                    Text(
                        text = "受信 ${op.receptions}回",
                        style = BandscopeType.metaMono,
                        color = palette.textMuted,
                    )
                }
                Text(
                    text = "初回 ${JrDataFormatter.formatTimestampShort(op.firstReceivedAt)} · 最終 ${JrDataFormatter.formatTimestampShort(op.lastReceivedAt)}",
                    style = BandscopeType.metaMono,
                    color = palette.textMuted,
                )
            }

            if (showJson) {
                val opJson = remember(op) { JrDataFormatter.toOperationJson(op) }
                JsonPreviewBox(jsonText = opJson)
            }

            val visibleRows = if (delayedOnly) {
                op.summary.rows.filter { (it.delayed ?: 0) > 0 || (it.maxDelayMin ?: 0) > 0 }
            } else {
                op.summary.rows
            }
            if (visibleRows.isEmpty()) {
                Text(
                    text = "現在遅延が発生している線区はありません",
                    style = BandscopeType.secondary,
                    color = palette.textMuted,
                )
            } else {
                visibleRows.forEach { row ->
                    OperationRowItem(row = row)
                }
            }
        }
    }
}

@Composable
private fun OperationRowItem(row: JrOperationRow) {
    val palette = LocalBandscopeColors.current
    val delayMin = row.maxDelayMin ?: 0
    val delayedCnt = row.delayed ?: 0
    val statusColor = when {
        delayMin >= 10 -> palette.negative
        delayMin > 0 || delayedCnt > 0 -> palette.warning
        else -> palette.positive
    }
    val statusText = if (delayMin > 0) "最大 ${delayMin}分遅れ" else if (delayedCnt > 0) "遅延あり" else "平常"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.keycap))
            .background(palette.raised)
            .padding(horizontal = BandscopeSpace.s8, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = row.line.ifEmpty { "-" },
                style = BandscopeType.bodyMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!row.trainNo.isNullOrBlank()) {
                    Text(
                        text = "列番 ${row.trainNo}",
                        style = BandscopeType.metaMono,
                        color = palette.accent,
                    )
                }
                Text(
                    text = statusText,
                    style = BandscopeType.metaMono,
                    color = statusColor,
                )
            }
        }

        val classParts = row.delayClasses.map { it?.toString() ?: "-" }
        val classSummary = if (row.delayClasses.any { it != null }) {
            " · 遅延区分 ${classParts.joinToString("/")}"
        } else {
            ""
        }
        Text(
            text = "遅延 ${row.delayed ?: 0} / 在線 ${row.onLine ?: 0}$classSummary",
            style = BandscopeType.metaMono,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun ServiceInfoCard(
    channelLabel: String,
    rec: JrReceivedMessage,
    model: ServiceInfoCardModel,
) {
    val palette = LocalBandscopeColors.current
    var showJson by remember { mutableStateOf(false) }
    val statusColor = when {
        model.status.contains("見合わせ") || model.status.contains("運休") -> palette.negative
        model.status.contains("遅れ") || model.status.contains("遅延") -> palette.warning
        else -> palette.accent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.card))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
            .clickable { showJson = !showJson }
            .padding(BandscopeSpace.s12),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = model.line.ifBlank { "$channelLabel · 旅客一斉情報" },
                    style = BandscopeType.bodyMedium,
                    color = palette.textPrimary,
                )
                if (model.status.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(BandscopeRadius.keycap))
                            .background(palette.raised)
                            .border(1.dp, statusColor, RoundedCornerShape(BandscopeRadius.keycap))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = model.status,
                            style = BandscopeType.meta,
                            color = statusColor,
                        )
                    }
                }
            }
            Text(
                text = "${model.timestamp} (x${model.receptions})",
                style = BandscopeType.metaMono,
                color = palette.textMuted,
            )
        }

        val routeLine = buildString {
            if (model.section.isNotBlank()) append(model.section)
            if (model.direction.isNotBlank()) {
                if (isNotEmpty()) append(" ")
                append("(${model.direction})")
            }
            if (model.cause.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append("原因: ${model.cause}")
            }
        }
        if (routeLine.isNotBlank()) {
            Text(
                text = routeLine,
                style = BandscopeType.secondary,
                color = palette.accent,
            )
        }

        if (model.description.isNotBlank()) {
            Text(
                text = model.description,
                style = BandscopeType.body,
                color = palette.textPrimary,
            )
        }

        if (model.englishLines.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(BandscopeRadius.keycap))
                    .background(palette.raised)
                    .padding(BandscopeSpace.s8),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                model.englishLines.forEach { line ->
                    Text(
                        text = line,
                        style = BandscopeType.meta,
                        color = palette.textSecondary,
                    )
                }
            }
        }

        if (model.extraFields.isNotEmpty()) {
            Text(
                text = model.extraFields.joinToString(" · ") { "${it.first}: ${it.second}" } +
                    " · ID ${model.id}",
                style = BandscopeType.metaMono,
                color = palette.textMuted,
            )
        }

        Text(
            text = if (showJson) "タップで JSON を閉じる" else "タップで JSON を表示",
            style = BandscopeType.meta,
            color = palette.accent,
        )

        if (showJson) {
            val jsonText = remember(rec) { JrDataFormatter.toMessageJson(channelLabel, rec) }
            JsonPreviewBox(jsonText = jsonText)
        }
    }
}

@Composable
private fun NoticeCard(
    channelLabel: String,
    rec: JrReceivedMessage,
    model: NoticeCardModel,
) {
    val palette = LocalBandscopeColors.current
    var showJson by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.card))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
            .clickable { showJson = !showJson }
            .padding(BandscopeSpace.s12),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val title = buildString {
                append("$channelLabel · 運転通告")
                if (model.noticeNumber.isNotBlank()) append(" #${model.noticeNumber}")
            }
            Text(
                text = title,
                style = BandscopeType.bodyMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            val trainPart = if (model.trainNumber.isNotBlank()) "列番 ${model.trainNumber} · " else ""
            Text(
                text = "$trainPart${model.id} (x${model.receptions})",
                style = BandscopeType.metaMono,
                color = palette.accent,
            )
        }

        if (model.section.isNotBlank()) {
            Text(
                text = model.section,
                style = BandscopeType.secondary,
                color = palette.accent,
            )
        }

        if (model.noticeText.isNotBlank()) {
            Text(
                text = model.noticeText,
                style = BandscopeType.body,
                color = palette.textPrimary,
            )
        }

        if (model.extraFields.isNotEmpty()) {
            model.extraFields.chunked(2).forEach { pair ->
                Text(
                    text = pair.joinToString(" · ") { "${it.first}: ${it.second}" },
                    style = BandscopeType.metaMono,
                    color = palette.textMuted,
                )
            }
        }

        Text(
            text = if (showJson) "タップで JSON を閉じる" else "タップで JSON を表示",
            style = BandscopeType.meta,
            color = palette.accent,
        )

        if (showJson) {
            val jsonText = remember(rec) { JrDataFormatter.toMessageJson(channelLabel, rec) }
            JsonPreviewBox(jsonText = jsonText)
        }
    }
}

@Composable
private fun DataMessageLogHeader(totalCount: Int) {
    val palette = LocalBandscopeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = BandscopeSpace.s4),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "受信データ電文ログ ($totalCount 件)",
            style = BandscopeType.sectionTitle,
            color = palette.textPrimary,
        )
        Text(
            text = "タップで JSON 表示",
            style = BandscopeType.meta,
            color = palette.textMuted,
        )
    }
}

@Composable
private fun DecodedMessageCard(chLabel: String, rec: JrReceivedMessage) {
    val palette = LocalBandscopeColors.current
    var showJson by remember { mutableStateOf(false) }
    val msg = rec.message
    val visibleFields = msg.fields.filter { it.field !in JrDataFormatter.RAW_BINARY_FIELDS }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.card))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card))
            .clickable { showJson = !showJson }
            .padding(BandscopeSpace.s12),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$chLabel · ${JrDataFormatter.kindLabelJa(msg.kind)}",
                style = BandscopeType.bodyMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            val stamp = if (!msg.timestamp.isNullOrBlank()) {
                " · ${JrDataFormatter.formatTimestampShort(msg.timestamp)}"
            } else {
                ""
            }
            Text(
                text = "${msg.identity} (x${rec.receptions})$stamp",
                style = BandscopeType.metaMono,
                color = palette.accent,
            )
        }

        if (visibleFields.isNotEmpty()) {
            visibleFields.chunked(2).forEach { pair ->
                val line = pair.joinToString(" · ") { f ->
                    val lbl = JrDataFormatter.fieldLabelJa(f.field)
                    val formattedVal = JrDataFormatter.formatFieldValue(f.field, f.value)
                    val enPart = f.english?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    "$lbl: $formattedVal$enPart"
                }
                Text(
                    text = line,
                    style = BandscopeType.metaMono,
                    color = palette.textSecondary,
                )
            }
        }

        if (showJson) {
            val jsonText = remember(rec) { JrDataFormatter.toMessageJson(chLabel, rec) }
            JsonPreviewBox(jsonText = jsonText)
        }
    }
}

@Composable
private fun JrChannelRow(
    label: String,
    freqHz: Long,
    format: String,
    note: String,
    checked: Boolean,
    selected: Boolean,
    status: JrChannelStatus?,
    simpleMode: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    onClickRow: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onRegister: (() -> Unit)? = null,
) {
    val palette = LocalBandscopeColors.current
    val dotColor = when {
        status == null || !checked -> palette.textMuted.copy(alpha = 0.35f)
        !status.inBand -> palette.negative
        selected -> palette.accent
        status.frameLocked -> palette.positive
        status.carrierLocked -> palette.warning
        else -> palette.textMuted
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BandscopeRadius.control))
            .background(if (selected) palette.raised else palette.card)
            .border(
                1.dp,
                if (selected) palette.accent else palette.hairline,
                RoundedCornerShape(BandscopeRadius.control),
            )
            .clickable { onClickRow() }
            .padding(horizontal = BandscopeSpace.s8, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    enabled = onCheckedChange != null,
                    modifier = Modifier.size(28.dp),
                    colors = CheckboxDefaults.colors(
                        checkedColor = palette.accent,
                        uncheckedColor = palette.textMuted,
                    ),
                )
                Spacer(modifier = Modifier.width(BandscopeSpace.s4))
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(modifier = Modifier.width(BandscopeSpace.s8))
                Text(
                    text = label,
                    style = BandscopeType.bodyMedium,
                    color = if (checked) palette.textPrimary else palette.textMuted,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                Text(
                    text = "%.5f MHz".format(freqHz / 1_000_000.0),
                    style = BandscopeType.metaMono,
                    color = if (selected) palette.accent else palette.textSecondary,
                )
                if (onRegister != null) {
                    Text(
                        text = "登録",
                        style = BandscopeType.meta,
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(BandscopeRadius.keycap))
                            .clickable { onRegister() }
                            .padding(horizontal = BandscopeSpace.s8, vertical = 2.dp),
                    )
                }
                if (onDelete != null) {
                    Icon(
                        imageVector = BandscopeIcons.Trash,
                        contentDescription = "削除",
                        tint = palette.textMuted,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { onDelete() },
                    )
                }
            }
        }

        if (!simpleMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 40.dp, top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val tag = if (format.equals("common", true)) "共用" else "通常"
                val detail = if (status != null && checked) {
                    "$tag · ${"%.1f".format(status.inputDbfs)} dB · 音${status.voiceFrames} / デ${status.data.validFrames}"
                } else if (note.isNotEmpty()) {
                    note
                } else {
                    tag
                }
                Text(
                    text = detail,
                    style = BandscopeType.metaMono,
                    color = palette.textMuted,
                )
            }
        }
    }
}

@Composable
private fun RoutePickerDialog(
    preset: JrReceivePreset,
    onDismiss: () -> Unit,
    onApply: (Set<String>) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    var query by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    val filtered = remember(preset.routes, query) {
        JrDigitalPluginHelper.filterRoutes(preset.routes, query)
    }
    val previewCount = remember(selectedIds, preset) {
        if (selectedIds.isEmpty()) preset.channels.size
        else JrDigitalPluginHelper.channelIdsForRoutes(preset, selectedIds, includeCommonWave = true).size
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text(
                text = "路線・区間から受信波を選択",
                style = BandscopeType.sectionTitle,
                color = palette.textPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("路線名・駅名・D番号", style = BandscopeType.secondary) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = if (selectedIds.isEmpty()) {
                        "未選択時は全波 (${preset.channels.size}波) が対象"
                    } else {
                        "選択区間 ${selectedIds.size}件 · 対象 ${previewCount}波 (音声+データ+共用)"
                    },
                    style = BandscopeType.metaMono,
                    color = palette.textSecondary,
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
                ) {
                    items(filtered, key = { it.id }) { route ->
                        val checked = route.id in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(BandscopeRadius.control))
                                .background(if (checked) palette.raised else palette.bg)
                                .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                                .clickable {
                                    selectedIds = if (checked) selectedIds - route.id else selectedIds + route.id
                                }
                                .padding(horizontal = BandscopeSpace.s8, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedIds = if (it) selectedIds + route.id else selectedIds - route.id
                                    },
                                    modifier = Modifier.size(28.dp),
                                )
                                Spacer(modifier = Modifier.width(BandscopeSpace.s4))
                                Column {
                                    Text(
                                        text = route.line,
                                        style = BandscopeType.bodyMedium,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = route.section,
                                        style = BandscopeType.meta,
                                        color = palette.textMuted,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                    .background(palette.card)
                                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = route.designation,
                                    style = BandscopeType.metaMono,
                                    color = palette.accent,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(selectedIds) }) {
                Text("適用 ($previewCount 波)", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", color = palette.textSecondary)
            }
        },
    )
}

@Composable
private fun AddCustomChannelDialog(
    initialVfoHz: Long,
    initialFormat: String,
    onDismiss: () -> Unit,
    onAdd: (frequencyHz: Long, label: String, format: String) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    var freqText by remember { mutableStateOf("%.5f".format(initialVfoHz / 1_000_000.0)) }
    var labelText by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(JrDigitalPluginHelper.normalizeFormat(initialFormat)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text(
                text = "任意デジタル波を追加",
                style = BandscopeType.sectionTitle,
                color = palette.textPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                OutlinedTextField(
                    value = freqText,
                    onValueChange = {
                        freqText = it
                        errorMsg = null
                    },
                    singleLine = true,
                    label = { Text("周波数 MHz (例: 150.12500)", style = BandscopeType.meta) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = labelText,
                    onValueChange = { labelText = it },
                    singleLine = true,
                    label = { Text("名称 (任意)", style = BandscopeType.meta) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "方式",
                    style = BandscopeType.meta,
                    color = palette.textMuted,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                ) {
                    listOf(
                        "slotted" to "通常 (スロット)",
                        "common" to "共用 (Common)",
                    ).forEach { (fmt, lbl) ->
                        val active = format == fmt
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                .background(if (active) palette.raised else palette.bg)
                                .border(
                                    1.dp,
                                    if (active) palette.accent else palette.hairline,
                                    RoundedCornerShape(BandscopeRadius.keycap),
                                )
                                .clickable { format = fmt }
                                .padding(horizontal = BandscopeSpace.s12, vertical = 6.dp),
                        ) {
                            Text(
                                text = lbl,
                                style = BandscopeType.meta,
                                color = if (active) palette.textPrimary else palette.textSecondary,
                            )
                        }
                    }
                }
                if (errorMsg != null) {
                    Text(
                        text = errorMsg.orEmpty(),
                        style = BandscopeType.meta,
                        color = palette.negative,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val mhz = freqText.trim().toDoubleOrNull()
                    if (mhz == null || mhz !in 0.1..1766.0) {
                        errorMsg = "0.10000〜1766.00000 MHz の範囲で入力してください"
                    } else {
                        onAdd((mhz * 1_000_000.0).roundToLong(), labelText, format)
                    }
                },
            ) {
                Text("追加", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", color = palette.textSecondary)
            }
        },
    )
}
