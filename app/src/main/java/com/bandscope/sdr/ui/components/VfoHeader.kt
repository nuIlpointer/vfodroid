package com.bandscope.sdr.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.settings.DemodMode
import com.bandscope.sdr.settings.SourceKind
import com.bandscope.sdr.ui.PlatformUi
import com.bandscope.sdr.ui.icons.BandscopeIcons
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors
import kotlin.math.roundToLong

@Composable
fun VfoHeader(
    settings: AppSettings,
    running: Boolean,
    tunerName: String,
    compact: Boolean,
    onStepVfo: (Int) -> Unit,
    onDirectTuneHz: (Long) -> Unit,
    onSelectMode: (DemodMode) -> Unit,
    onSelectSource: (SourceKind) -> Unit,
    onToggleReceiving: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBandscopeColors.current
    var showFreqDialog by remember { mutableStateOf(false) }

    val cardModifier = modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(BandscopeRadius.panel))
        .background(palette.card)
        .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.panel))
        .padding(horizontal = BandscopeSpace.s12, vertical = BandscopeSpace.s8)

    if (compact) {
        Row(
            modifier = cardModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                SourceSelectorChip(
                    settings = settings,
                    running = running,
                    onSelectSource = onSelectSource,
                )
                VfoStepperButton(
                    icon = BandscopeIcons.Minus,
                    contentDescription = "周波数ダウン",
                    sizeDp = 32.dp,
                    onClick = { onStepVfo(-1) },
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(BandscopeRadius.control))
                        .clickable { showFreqDialog = true }
                        .padding(horizontal = BandscopeSpace.s4, vertical = 2.dp),
                ) {
                    Text(
                        text = formatVfoReadout(settings.vfoHz),
                        style = BandscopeType.vfoDigitsCompact,
                        color = palette.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                VfoStepperButton(
                    icon = BandscopeIcons.Plus,
                    contentDescription = "周波数アップ",
                    sizeDp = 32.dp,
                    onClick = { onStepVfo(+1) },
                )
            }
            ModeAndActionControls(
                settings = settings,
                running = running,
                onSelectMode = onSelectMode,
                onToggleReceiving = onToggleReceiving,
            )
        }
    } else {
        Column(
            modifier = cardModifier,
            verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                SourceSelectorChip(
                    settings = settings,
                    running = running,
                    onSelectSource = onSelectSource,
                )
                Text(
                    text = "$tunerName · ${"%.0f".format(settings.sampleRateHz / 1_000.0)}k",
                    style = BandscopeType.metaMono,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ModeAndActionControls(
                    settings = settings,
                    running = running,
                    onSelectMode = onSelectMode,
                    onToggleReceiving = onToggleReceiving,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            ) {
                VfoStepperButton(
                    icon = BandscopeIcons.Minus,
                    contentDescription = "周波数ダウン",
                    sizeDp = 36.dp,
                    onClick = { onStepVfo(-1) },
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(BandscopeRadius.control))
                        .clickable { showFreqDialog = true }
                        .padding(vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = formatVfoReadout(settings.vfoHz),
                        style = BandscopeType.vfoDigits,
                        color = palette.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                VfoStepperButton(
                    icon = BandscopeIcons.Plus,
                    contentDescription = "周波数アップ",
                    sizeDp = 36.dp,
                    onClick = { onStepVfo(+1) },
                )
            }
        }
    }

    if (showFreqDialog) {
        FrequencyInputDialog(
            initialHz = settings.vfoHz,
            onDismiss = { showFreqDialog = false },
            onConfirm = { hz ->
                showFreqDialog = false
                onDirectTuneHz(hz)
            },
        )
    }
}

@Composable
private fun SourceSelectorChip(
    settings: AppSettings,
    running: Boolean,
    onSelectSource: (SourceKind) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    var showSourceMenu by remember { mutableStateOf(false) }

    val statusDotColor = when {
        running && settings.sourceKind == SourceKind.SIMULATOR -> palette.warning
        running -> palette.positive
        else -> palette.textMuted
    }
    val sourceShort = when (settings.sourceKind) {
        SourceKind.USB_OTG -> "USB"
        SourceKind.RTL_TCP -> "TCP"
        SourceKind.IQ_FILE -> "FILE"
        SourceKind.SIMULATOR -> "SIM"
    }

    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                .background(palette.raised)
                .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                .clickable { showSourceMenu = true }
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusDotColor),
            )
            Text(
                text = sourceShort,
                style = BandscopeType.metaMono,
                color = palette.textSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
        DropdownMenu(
            expanded = showSourceMenu,
            onDismissRequest = { showSourceMenu = false },
            containerColor = palette.card,
        ) {
            SourceKind.entries.forEach { src ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = PlatformUi.sourceLabel(src),
                            style = BandscopeType.body,
                            color = if (src == settings.sourceKind) palette.accent else palette.textPrimary,
                        )
                    },
                    onClick = {
                        showSourceMenu = false
                        onSelectSource(src)
                    },
                )
            }
        }
    }
}

@Composable
private fun ModeAndActionControls(
    settings: AppSettings,
    running: Boolean,
    onSelectMode: (DemodMode) -> Unit,
    onToggleReceiving: () -> Unit,
) {
    val palette = LocalBandscopeColors.current
    var showModeMenu by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
    ) {
        Box {
            Box(
                modifier = Modifier
                    .height(36.dp)
                    .clip(RoundedCornerShape(BandscopeRadius.control))
                    .background(palette.raised)
                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
                    .clickable { showModeMenu = true }
                    .padding(horizontal = BandscopeSpace.s12),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = settings.demodMode.shortLabel,
                    style = BandscopeType.metaMono,
                    color = palette.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            DropdownMenu(
                expanded = showModeMenu,
                onDismissRequest = { showModeMenu = false },
                containerColor = palette.card,
            ) {
                DemodMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "${mode.shortLabel} (${"%.1f".format(mode.defaultBwHz / 1000.0)} kHz)",
                                style = BandscopeType.body,
                                color = if (mode == settings.demodMode) palette.accent else palette.textPrimary,
                            )
                        },
                        onClick = {
                            showModeMenu = false
                            onSelectMode(mode)
                        },
                    )
                }
            }
        }

        val btnBg = if (running) palette.negative else palette.primaryActionBg
        val btnFg = if (running) palette.accentInk else palette.primaryActionFg
        Row(
            modifier = Modifier
                .height(36.dp)
                .clip(RoundedCornerShape(BandscopeRadius.control))
                .background(btnBg)
                .clickable { onToggleReceiving() }
                .padding(horizontal = BandscopeSpace.s12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s4),
        ) {
            Icon(
                imageVector = if (running) BandscopeIcons.Stop else BandscopeIcons.Play,
                contentDescription = null,
                tint = btnFg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = if (running) "停止" else "受信",
                style = BandscopeType.bodyMedium,
                color = btnFg,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun VfoStepperButton(
    icon: ImageVector,
    contentDescription: String,
    sizeDp: Dp,
    onClick: () -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Box(
        modifier = Modifier
            .size(sizeDp)
            .clip(RoundedCornerShape(BandscopeRadius.control))
            .background(palette.raised)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.control))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun FrequencyInputDialog(
    initialHz: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    var text by remember { mutableStateOf("%.6f".format(initialHz / 1_000_000.0)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text(
                text = "周波数を直接入力 (MHz)",
                style = BandscopeType.sectionTitle,
                color = palette.textPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s12)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = BandscopeType.vfoDigitsCompact,
                    label = { Text("MHz (例: 352.625000)", style = BandscopeType.meta) },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8)) {
                    listOf(
                        "JR-D" to "352.625000",
                        "FM" to "82.500000",
                        "航空" to "118.100000",
                    ).forEach { (label, valStr) ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(BandscopeRadius.keycap))
                                .background(palette.raised)
                                .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                                .clickable { text = valStr }
                                .padding(horizontal = BandscopeSpace.s8, vertical = BandscopeSpace.s4),
                        ) {
                            Text(text = label, style = BandscopeType.meta, color = palette.textSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val mhz = text.trim().toDoubleOrNull()
                    if (mhz != null && mhz in 0.1..1766.0) {
                        onConfirm((mhz * 1_000_000.0).roundToLong())
                    }
                },
            ) {
                Text("決定", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = palette.textSecondary)
            }
        },
    )
}

fun formatVfoReadout(hz: Long): String {
    val mhz = hz / 1_000_000L
    val khz = (hz % 1_000_000L) / 1_000L
    val sub = hz % 1_000L
    return "%d.%03d.%03d".format(mhz, khz, sub)
}
