package com.bandscope.sdr.presets

import com.bandscope.sdr.settings.DemodMode
import kotlinx.serialization.Serializable

@Serializable
enum class PresetCategory(val label: String) {
    RAIL_DIGITAL("JRデジタル"),
    PRIVATE_RAIL("私鉄・その他鉄道"),
    FM_BROADCAST("FM放送"),
    AIRBAND("航空無線"),
    AMATEUR_BUSINESS("アマチュア / 業務"),
    CUSTOM("ユーザー保存"),
}

@Serializable
data class FrequencyPreset(
    val id: String,
    val name: String,
    val category: PresetCategory,
    val frequencyHz: Long,
    val centerHz: Long,
    val sampleRateHz: Int,
    val demodMode: DemodMode,
    val bandwidthHz: Double,
    val squelchDb: Float = -90f,
    val stepHz: Long = 6_250L,
    val enableJrPlugin: Boolean = false,
    val jrPresetId: String = "east",
    val note: String = "",
    val isBuiltIn: Boolean = false,
)
