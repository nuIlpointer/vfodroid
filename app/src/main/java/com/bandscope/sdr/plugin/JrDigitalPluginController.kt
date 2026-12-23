package com.bandscope.sdr.plugin

import com.bandscope.sdr.nativebridge.JrChannelConfig
import com.bandscope.sdr.nativebridge.JrReceivePreset
import com.bandscope.sdr.nativebridge.JrRoute
import com.bandscope.sdr.nativebridge.JrSnapshot
import com.bandscope.sdr.presets.FrequencyPreset
import com.bandscope.sdr.presets.PresetCategory
import com.bandscope.sdr.settings.AppSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object JrDigitalPluginHelper {
    const val CUSTOM_PRESET_ID = "custom"
    const val CUSTOM_VFO_CHANNEL_ID = "custom-vfo"
    const val MAX_CUSTOM_CHANNELS = 64

    private val json = Json { ignoreUnknownKeys = true }

    fun isCustomPreset(presetId: String): Boolean = presetId == CUSTOM_PRESET_ID

    /**
     * 自動捕捉中に鉄道帯のアナログ用プリセットを選んだときは、帯域スキャンが働く
     * 任意周波数モードへ切り替える。
     */
    fun presetUsesBandScan(settings: AppSettings, preset: FrequencyPreset): Boolean =
        settings.jrAutoAcquire &&
            !preset.enableJrPlugin &&
            (preset.category == PresetCategory.PRIVATE_RAIL || preset.category == PresetCategory.RAIL_DIGITAL)

    /** 自動捕捉の現在状態を 1 行で表す */
    fun autoAcquireSummary(snapshot: JrSnapshot): String {
        val count = snapshot.acquiredChannels.size
        if (!isCustomPreset(snapshot.activePresetId)) {
            val group = snapshot.acquiredGroup
            return when {
                count == 0 -> "受信できる系統を探しています"
                group != null -> "捕捉中: $group (同期 $count 波)"
                else -> "捕捉中: 同期 $count 波"
            }
        }
        val scan = snapshot.scan
        val scanText = when {
            !scan.active -> "帯域スキャン待機中"
            scan.probingHz.isNotEmpty() ->
                "判定中 " + scan.probingHz.joinToString(", ") { "%.5f".format(it / 1_000_000.0) }
            else -> "帯域スキャン中 (未判定・対象外の電波 ${scan.carriers})"
        }
        return if (count > 0) "捕捉中: $count 波 · $scanText" else scanText
    }

    fun normalizeFormat(format: String): String =
        if (format.trim().equals("common", ignoreCase = true)) "common" else "slotted"

    fun buildEffectiveCustomChannels(settings: AppSettings): List<JrChannelConfig> {
        val result = ArrayList<JrChannelConfig>(MAX_CUSTOM_CHANNELS)
        val seenIds = HashSet<String>()
        val seenFreqs = HashSet<Long>()

        val registered = ArrayList<JrChannelConfig>()
        for (ch in settings.jrCustomChannels) {
            if (!ch.enabled) continue
            if (ch.frequencyHz !in 100_000L..10_000_000_000L) continue
            val cleanId = ch.id.trim().ifEmpty { "custom-${ch.frequencyHz}" }
            if (cleanId in seenIds || ch.frequencyHz in seenFreqs) continue
            seenIds.add(cleanId)
            seenFreqs.add(ch.frequencyHz)
            val cleanLabel = ch.label.trim().ifEmpty { "%.5f MHz".format(ch.frequencyHz / 1_000_000.0) }
            registered.add(
                JrChannelConfig(
                    id = cleanId,
                    label = cleanLabel,
                    frequencyHz = ch.frequencyHz.toDouble(),
                    format = normalizeFormat(ch.format),
                ),
            )
            if (registered.size >= MAX_CUSTOM_CHANNELS) break
        }

        if (settings.jrCustomFollowVfo &&
            settings.vfoHz in 100_000L..10_000_000_000L &&
            settings.vfoHz !in seenFreqs
        ) {
            result.add(
                JrChannelConfig(
                    id = CUSTOM_VFO_CHANNEL_ID,
                    label = "VFO 追従",
                    frequencyHz = settings.vfoHz.toDouble(),
                    format = normalizeFormat(settings.jrCustomVfoFormat),
                ),
            )
        }

        for (item in registered) {
            if (result.size >= MAX_CUSTOM_CHANNELS) break
            result.add(item)
        }
        return result
    }

    fun encodeCustomChannelsJson(channels: List<JrChannelConfig>): String =
        json.encodeToString(channels)

    fun parsePresets(rawJson: String): List<JrReceivePreset> {
        return runCatching {
            json.decodeFromString<List<JrReceivePreset>>(rawJson)
        }.getOrElse { emptyList() }
    }

    fun filterRoutes(routes: List<JrRoute>, query: String): List<JrRoute> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return routes
        return routes.filter { r ->
            r.line.lowercase().contains(q) ||
                r.section.lowercase().contains(q) ||
                r.designation.lowercase().contains(q) ||
                r.note.lowercase().contains(q)
        }
    }

    fun channelIdsForRoutes(
        preset: JrReceivePreset,
        selectedRouteIds: Set<String>,
        includeCommonWave: Boolean = true,
    ): List<String> {
        val freqs = linkedSetOf<Long>()
        if (includeCommonWave) {
            preset.channels
                .filter { it.format.equals("common", ignoreCase = true) }
                .forEach { freqs.add(it.frequencyHz.toLong()) }
        }
        preset.routes
            .filter { it.id in selectedRouteIds }
            .forEach { r ->
                freqs.addAll(r.voiceHz)
                if (r.dataHz > 0L) freqs.add(r.dataHz)
            }
        if (freqs.isEmpty()) {
            return preset.channels.map { it.id }
        }
        val freqStrings = freqs.map { it.toString() }.toSet()
        return preset.channels
            .filter { it.id in freqStrings }
            .map { it.id }
    }
}
