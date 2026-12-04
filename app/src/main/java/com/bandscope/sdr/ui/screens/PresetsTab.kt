package com.bandscope.sdr.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.plugin.JrDigitalPluginHelper
import com.bandscope.sdr.presets.FrequencyPreset
import com.bandscope.sdr.presets.PresetCategory
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.ui.icons.BandscopeIcons
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors

@Composable
fun PresetsTab(
    settings: AppSettings,
    presets: List<FrequencyPreset>,
    onApplyPreset: (FrequencyPreset) -> Unit,
    onSaveCurrentPreset: (name: String, note: String) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onExportPresets: () -> Unit,
    onImportPresets: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBandscopeColors.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<PresetCategory?>(null) }
    var showSaveDialog by remember { mutableStateOf(false) }

    val filtered = remember(presets, searchQuery, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        presets.filter { p ->
            val catOk = selectedCategory == null || p.category == selectedCategory
            val qOk = q.isEmpty() ||
                p.name.lowercase().contains(q) ||
                p.note.lowercase().contains(q) ||
                "%.4f".format(p.frequencyHz / 1_000_000.0).contains(q)
            catOk && qOk
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = BandscopeSpace.s12),
        verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
    ) {
        Spacer(modifier = Modifier.height(BandscopeSpace.s4))

        // Search + Save Current / Export / Import
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                placeholder = { Text("検索", style = BandscopeType.secondary) },
                leadingIcon = {
                    Icon(
                        imageVector = BandscopeIcons.Search,
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                },
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(BandscopeRadius.control))
                    .background(palette.primaryActionBg)
                    .clickable { showSaveDialog = true }
                    .padding(horizontal = BandscopeSpace.s12),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "現在値保存",
                    style = BandscopeType.bodyMedium,
                    color = palette.primaryActionFg,
                )
            }
        }

        // Category Filter Row + Import/Export
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CategoryChip("すべて", selectedCategory == null) { selectedCategory = null }
            PresetCategory.entries.forEach { cat ->
                CategoryChip(cat.label, selectedCategory == cat) { selectedCategory = cat }
            }
            CategoryChip("JSON書出", false) { onExportPresets() }
            CategoryChip("JSON読込", false) { onImportPresets() }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
        ) {
            items(filtered, key = { it.id }) { item ->
                val isCurrent = item.frequencyHz == settings.vfoHz && item.demodMode == settings.demodMode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(BandscopeRadius.card))
                        .background(if (isCurrent) palette.raised else palette.card)
                        .border(
                            1.dp,
                            if (isCurrent) palette.accent else palette.hairline,
                            RoundedCornerShape(BandscopeRadius.card),
                        )
                        .clickable { onApplyPreset(item) }
                        .padding(horizontal = BandscopeSpace.s12, vertical = BandscopeSpace.s8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = item.name,
                            style = BandscopeType.bodyMedium,
                            color = palette.textPrimary,
                        )
                        val meta = buildString {
                            append(item.demodMode.shortLabel)
                            append(" · ")
                            append("${"%.1f".format(item.bandwidthHz / 1000.0)} kHz")
                            if (item.enableJrPlugin) {
                                append(
                                    if (item.jrPresetId == JrDigitalPluginHelper.CUSTOM_PRESET_ID) {
                                        " · 任意デジタル"
                                    } else {
                                        " · JR-D"
                                    },
                                )
                            }
                            if (item.note.isNotEmpty()) {
                                append(" · ")
                                append(item.note)
                            }
                        }
                        Text(
                            text = meta,
                            style = BandscopeType.meta,
                            color = palette.textMuted,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
                    ) {
                        Text(
                            text = "%.4f MHz".format(item.frequencyHz / 1_000_000.0),
                            style = BandscopeType.metaMono,
                            color = if (isCurrent) palette.accent else palette.textSecondary,
                        )
                        if (!item.isBuiltIn) {
                            Icon(
                                imageVector = BandscopeIcons.Trash,
                                contentDescription = "削除",
                                tint = palette.textMuted,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { onDeleteCustomPreset(item.id) },
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(BandscopeSpace.s16)) }
        }
    }

    if (showSaveDialog) {
        SavePresetDialog(
            vfoHz = settings.vfoHz,
            modeLabel = settings.demodMode.shortLabel,
            onDismiss = { showSaveDialog = false },
            onSave = { name, note ->
                showSaveDialog = false
                onSaveCurrentPreset(name, note)
            },
        )
    }
}

@Composable
private fun CategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalBandscopeColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(BandscopeRadius.control))
            .background(if (selected) palette.raised else palette.card)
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
private fun SavePresetDialog(
    vfoHz: Long,
    modeLabel: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    val palette = LocalBandscopeColors.current
    var name by remember { mutableStateOf("%.4f MHz %s".format(vfoHz / 1_000_000.0, modeLabel)) }
    var note by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text(
                text = "現在の受信設定を保存",
                style = BandscopeType.sectionTitle,
                color = palette.textPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(BandscopeSpace.s12)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("プリセット名", style = BandscopeType.meta) },
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    singleLine = true,
                    label = { Text("メモ (任意)", style = BandscopeType.meta) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, note) }) {
                Text("保存", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = palette.textSecondary)
            }
        },
    )
}
