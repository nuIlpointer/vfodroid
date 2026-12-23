package com.bandscope.sdr

import com.bandscope.sdr.nativebridge.JrChannelConfig
import com.bandscope.sdr.nativebridge.JrDataMessage
import com.bandscope.sdr.nativebridge.JrMessageField
import com.bandscope.sdr.nativebridge.JrOperationReception
import com.bandscope.sdr.nativebridge.JrOperationRow
import com.bandscope.sdr.nativebridge.JrOperationSummary
import com.bandscope.sdr.nativebridge.JrReceivePreset
import com.bandscope.sdr.nativebridge.JrReceivedMessage
import com.bandscope.sdr.nativebridge.JrRoute
import com.bandscope.sdr.nativebridge.JrSnapshot
import com.bandscope.sdr.plugin.JrDataFormatter
import com.bandscope.sdr.plugin.JrDigitalPluginHelper
import org.junit.Assert.assertFalse
import com.bandscope.sdr.presets.PresetCategory
import com.bandscope.sdr.presets.PresetRepository
import com.bandscope.sdr.service.RecordingExporter
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.settings.DemodMode
import com.bandscope.sdr.settings.JrCustomChannel
import com.bandscope.sdr.settings.SettingsRepository
import com.bandscope.sdr.settings.ThemeMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PresetAndRouteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun builtInAndCustomPresetsRoundTripThroughJson() {
        val file = tempFolder.newFile("custom_presets.json")
        file.delete()
        val repo = PresetRepository(file)

        val initial = repo.loadAllPresets()
        assertTrue(initial.any { it.category == PresetCategory.RAIL_DIGITAL && it.enableJrPlugin })
        assertTrue(initial.any { it.category == PresetCategory.PRIVATE_RAIL })
        assertTrue(initial.any { it.category == PresetCategory.FM_BROADCAST })
        assertTrue(initial.any { it.category == PresetCategory.AIRBAND })

        val updated = repo.addCustom(
            existing = initial,
            name = "テスト波",
            frequencyHz = 145_500_000L,
            centerHz = 145_500_000L,
            sampleRateHz = 240_000,
            demodMode = DemodMode.NFM,
            bandwidthHz = 12_500.0,
            squelchDb = -86f,
            stepHz = 20_000L,
            enableJrPlugin = false,
            jrPresetId = "east",
            note = "テスト用",
        )
        assertEquals(initial.size + 1, updated.size)

        val exported = repo.exportCustomJson(updated)
        val repo2 = PresetRepository(tempFolder.newFile("custom_presets2.json").apply { delete() })
        val imported = repo2.importCustomJson(repo2.builtInPresets(), exported).getOrThrow()
        assertTrue(imported.any { it.name == "テスト波" && it.frequencyHz == 145_500_000L })

        val customId = imported.first { it.name == "テスト波" }.id
        val afterDelete = repo2.deleteCustom(imported, customId)
        assertEquals(repo2.builtInPresets().size, afterDelete.size)
    }

    @Test
    fun settingsPersistCleanlyAcrossLoads() {
        val file = tempFolder.newFile("settings.json")
        file.delete()
        val repo = SettingsRepository(file)

        val saved = AppSettings(
            centerHz = 82_500_000L,
            vfoHz = 82_500_000L,
            sampleRateHz = 1_024_000,
            demodMode = DemodMode.WFM,
            themeMode = ThemeMode.LIGHT,
            ppm = -12,
            recordingTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FVfoDroid",
            recordingFolderLabel = "内部ストレージ/Download/VfoDroid",
        )
        repo.save(saved)
        val loaded = repo.load()
        assertEquals(saved, loaded)
    }

    @Test
    fun jrRouteFilterAndChannelSelectionIncludeVoiceDataAndCommon() {
        val preset = JrReceivePreset(
            id = "east",
            label = "JR 東日本",
            channels = listOf(
                JrChannelConfig("352556250", "D1 音声第1波", 352556250.0, "voice"),
                JrChannelConfig("352618750", "D1 音声第2波", 352618750.0, "voice"),
                JrChannelConfig("352625000", "旅客一斉情報", 352625000.0, "common"),
                JrChannelConfig("352631250", "D1 データ波", 352631250.0, "data"),
                JrChannelConfig("352637500", "D2 データ波", 352637500.0, "data"),
            ),
            routes = listOf(
                JrRoute(
                    id = "r1",
                    line = "横須賀線",
                    section = "東京～久里浜",
                    designation = "D1",
                    voiceHz = listOf(352556250L, 352618750L),
                    dataHz = 352631250L,
                ),
                JrRoute(
                    id = "r2",
                    line = "中央快速線",
                    section = "四ツ谷～甲府",
                    designation = "D2",
                    voiceHz = listOf(352575000L, 352593750L),
                    dataHz = 352637500L,
                ),
            ),
        )

        val found = JrDigitalPluginHelper.filterRoutes(preset.routes, "横須賀")
        assertEquals(1, found.size)
        assertEquals("r1", found.first().id)

        val selectedChannels = JrDigitalPluginHelper.channelIdsForRoutes(preset, setOf("r1"), includeCommonWave = true)
        assertEquals(
            listOf("352556250", "352618750", "352625000", "352631250"),
            selectedChannels,
        )
    }

    @Test
    fun recordingExporterFormatsTreeIdsAndMimeTypes() {
        assertEquals(
            "内部ストレージ/Download/VfoDroid",
            RecordingExporter.formatTreeDocumentId("primary:Download/VfoDroid"),
        )
        assertEquals(
            "内部ストレージ",
            RecordingExporter.formatTreeDocumentId("primary:"),
        )
        assertEquals(
            "1234-5678/Radio",
            RecordingExporter.formatTreeDocumentId("1234-5678:Radio"),
        )
        assertEquals("audio/wav", RecordingExporter.mimeTypeForFileName("352556250Hz-000001.wav"))
        assertEquals("application/json", RecordingExporter.mimeTypeForFileName("session.json"))
        assertEquals("application/octet-stream", RecordingExporter.mimeTypeForFileName("data-messages.jsonl"))
    }

    @Test
    fun jrDataFormatterExtractsFullServiceInfoAndTimestamps() {
        val rec = JrReceivedMessage(
            message = JrDataMessage(
                kind = "ServiceInformation",
                identity = "041A",
                timestamp = "2026-11-21T08:15:30",
                fields = listOf(
                    JrMessageField("Line", "東海道線", "Tōkaidō Line"),
                    JrMessageField("From", "東京", "Tokyo"),
                    JrMessageField("To", "熱海", "Atami"),
                    JrMessageField("Direction", "下り", "Down"),
                    JrMessageField("Cause", "踏切支障", null),
                    JrMessageField("ServiceStatus", "遅延", "Delay"),
                    JrMessageField("Description", "10分程度の遅れが出ています。\n後続列車にご注意ください。", null),
                    JrMessageField("RelatedMessage", "0419", null),
                ),
                rawHex = "AABBCCDD",
            ),
            receptions = 3L,
        )

        val model = JrDataFormatter.parseServiceInformation(rec)
        assertEquals("東海道線", model.line)
        assertEquals("東京 〜 熱海", model.section)
        assertEquals("下り", model.direction)
        assertEquals("踏切支障", model.cause)
        assertEquals("遅延", model.status)
        assertTrue(model.description.contains("後続列車にご注意ください"))
        assertTrue(model.englishLines.any { it.contains("Tōkaidō Line") })
        assertTrue(model.extraFields.any { it.first == "関連ID" && it.second == "0419" })
        assertEquals("11/21 08:15:30", JrDataFormatter.formatTimestampShort("2026-11-21T08:15:30"))
        assertEquals("列車登録", JrDataFormatter.kindLabelJa("Registration"))
    }

    @Test
    fun jrDataFormatterHandlesNoticeCallSetupAndCleanJson() {
        assertEquals("運転通告", JrDataFormatter.kindLabelJa("Notice"))
        assertEquals("発呼制御", JrDataFormatter.kindLabelJa("CallSetup"))
        assertEquals("352.55625 MHz", JrDataFormatter.formatFieldValue("Frequency", "352556250"))

        val noticeRec = JrReceivedMessage(
            message = JrDataMessage(
                kind = "Notice",
                identity = "0012",
                fields = listOf(
                    JrMessageField("NoticeNumber", "05"),
                    JrMessageField("TrainNumber", "1234M"),
                    JrMessageField("From", "東京"),
                    JrMessageField("To", "品川"),
                    JrMessageField("NoticeText", "徐行区間あり 45km/h以下"),
                    JrMessageField("TextBytes", "DEADBEEF"),
                ),
                rawHex = "CAFEBABE",
            ),
            receptions = 2L,
        )

        val noticeModel = JrDataFormatter.parseNotice(noticeRec)
        assertEquals("05", noticeModel.noticeNumber)
        assertEquals("1234M", noticeModel.trainNumber)
        assertEquals("東京 〜 品川", noticeModel.section)
        assertEquals("徐行区間あり 45km/h以下", noticeModel.noticeText)

        val msgJson = JrDataFormatter.toMessageJson("D1 データ波", noticeRec)
        assertTrue(msgJson.contains("\"NoticeText\""))
        assertTrue(msgJson.contains("1234M"))
        assertFalse(msgJson.contains("raw_hex"))
        assertFalse(msgJson.contains("CAFEBABE"))
        assertFalse(msgJson.contains("TextBytes"))
        assertFalse(msgJson.contains("DEADBEEF"))

        val op = JrOperationReception(
            firstReceivedAt = "2026-11-21T08:10:00",
            lastReceivedAt = "2026-11-21T08:15:00",
            receptions = 4L,
            summary = JrOperationSummary(
                rows = listOf(
                    JrOperationRow(
                        line = "東海道線",
                        delayed = 2,
                        onLine = 18,
                        delayClasses = listOf(1, 0, 1),
                        maxDelayMin = 7,
                        trainNo = "321M",
                        rawHex = "010203",
                    ),
                ),
                prefixHex = "AA",
                expandedHex = "BB",
            ),
        )
        val opJson = JrDataFormatter.toOperationJson(op)
        assertTrue(opJson.contains("\"line\": \"東海道線\""))
        assertTrue(opJson.contains("\"train_no\": \"321M\""))
        assertFalse(opJson.contains("raw_hex"))
        assertFalse(opJson.contains("prefix_hex"))
        assertFalse(opJson.contains("expanded_hex"))
    }

    @Test
    fun settingsBackwardCompatibilityAndCustomJrChannelsRoundTrip() {
        val legacyFile = tempFolder.newFile("legacy_settings.json")
        legacyFile.writeText(
            """
            {
              "centerHz": 150000000,
              "vfoHz": 150125000,
              "sampleRateHz": 2048000,
              "jrPluginEnabled": true,
              "jrPresetId": "east"
            }
            """.trimIndent(),
            Charsets.UTF_8,
        )
        val legacyLoaded = SettingsRepository(legacyFile).load()
        assertEquals(150_125_000L, legacyLoaded.vfoHz)
        assertEquals("east", legacyLoaded.jrPresetId)
        assertTrue(legacyLoaded.jrCustomFollowVfo)
        assertEquals("slotted", legacyLoaded.jrCustomVfoFormat)
        assertTrue(legacyLoaded.jrCustomChannels.isEmpty())

        val roundTripFile = tempFolder.newFile("custom_settings.json").apply { delete() }
        val repo = SettingsRepository(roundTripFile)
        val saved = AppSettings(
            centerHz = 150_000_000L,
            vfoHz = 150_125_000L,
            sampleRateHz = 2_048_000,
            jrPresetId = JrDigitalPluginHelper.CUSTOM_PRESET_ID,
            jrCustomFollowVfo = false,
            jrCustomVfoFormat = "common",
            jrCustomChannels = listOf(
                JrCustomChannel(
                    id = "custom-150125000",
                    label = "小田急 音声1",
                    frequencyHz = 150_125_000L,
                    format = "slotted",
                    enabled = true,
                ),
                JrCustomChannel(
                    id = "custom-150187500",
                    label = "小田急 共用",
                    frequencyHz = 150_187_500L,
                    format = "common",
                    enabled = true,
                ),
            ),
        )
        repo.save(saved)
        assertEquals(saved, repo.load())
    }

    @Test
    fun customJrChannelsHelperDeduplicatesVfoAndEncodesJson() {
        val reg1 = JrCustomChannel(
            id = "custom-150125000",
            label = "CH1",
            frequencyHz = 150_125_000L,
            format = "slotted",
            enabled = true,
        )
        val disabledReg = JrCustomChannel(
            id = "custom-150250000",
            label = "DisabledCH",
            frequencyHz = 150_250_000L,
            format = "slotted",
            enabled = false,
        )

        val withSeparateVfo = AppSettings(
            vfoHz = 150_187_500L,
            jrPresetId = JrDigitalPluginHelper.CUSTOM_PRESET_ID,
            jrCustomFollowVfo = true,
            jrCustomVfoFormat = "common",
            jrCustomChannels = listOf(reg1, disabledReg),
        )
        val eff1 = JrDigitalPluginHelper.buildEffectiveCustomChannels(withSeparateVfo)
        assertEquals(2, eff1.size)
        assertEquals(JrDigitalPluginHelper.CUSTOM_VFO_CHANNEL_ID, eff1[0].id)
        assertEquals(150_187_500.0, eff1[0].frequencyHz, 0.1)
        assertEquals("common", eff1[0].format)
        assertEquals("custom-150125000", eff1[1].id)

        val encoded = JrDigitalPluginHelper.encodeCustomChannelsJson(eff1)
        assertTrue(encoded.contains("\"frequency_hz\""))
        assertTrue(encoded.contains("\"custom-vfo\""))
        assertTrue(encoded.contains("\"format\":\"common\""))

        // When VFO matches an enabled registered frequency, synthetic VFO duplicate is suppressed
        val withOverlappingVfo = withSeparateVfo.copy(vfoHz = 150_125_000L)
        val eff2 = JrDigitalPluginHelper.buildEffectiveCustomChannels(withOverlappingVfo)
        assertEquals(1, eff2.size)
        assertEquals("custom-150125000", eff2[0].id)
    }

    @Test
    fun autoModesAreOffByDefaultAndSurviveSettingsRoundTrip() {
        val file = tempFolder.newFile("auto_settings.json")
        file.writeText("""{"jrPresetId":"west"}""")
        val repo = SettingsRepository(file)
        val old = repo.load()
        assertFalse(old.jrAutoAcquire)
        assertFalse(old.jrAutoRecord)
        repo.save(old.copy(jrAutoAcquire = true, jrAutoRecord = true, jrAutoRecordHangSec = 12))
        val loaded = repo.load()
        assertTrue(loaded.jrAutoAcquire && loaded.jrAutoRecord)
        assertEquals(12, loaded.jrAutoRecordHangSec)
    }

    @Test
    fun privateRailPresetsUseBandScanOnlyWhileAutoAcquireIsOn() {
        val presets = PresetRepository().builtInPresets()
        val rail = presets.first { it.category == PresetCategory.PRIVATE_RAIL }
        val fm = presets.first { it.category == PresetCategory.FM_BROADCAST }
        val jr = presets.first { it.enableJrPlugin }
        val auto = AppSettings(jrAutoAcquire = true)
        assertTrue(JrDigitalPluginHelper.presetUsesBandScan(auto, rail))
        assertFalse(JrDigitalPluginHelper.presetUsesBandScan(AppSettings(), rail))
        assertFalse(JrDigitalPluginHelper.presetUsesBandScan(auto, fm))
        assertFalse(JrDigitalPluginHelper.presetUsesBandScan(auto, jr))
    }

    @Test
    fun nativeAutoSnapshotIsParsedAndSummarized() {
        val json = Json { ignoreUnknownKeys = true }
        val jr = json.decodeFromString<JrSnapshot>(
            """{"active_preset_id":"east","auto_acquire":true,"acquired_group":"D5",
               "acquired_channels":["352537500","352656250"],"auto_recorded":["/x/recording-1"],
               "recording":{"state":"recording","auto":true,"auto_sessions":1}}""",
        )
        assertEquals("捕捉中: D5 (同期 2 波)", JrDigitalPluginHelper.autoAcquireSummary(jr))
        assertFalse(jr.recording.isManualRecording)
        assertEquals(listOf("/x/recording-1"), jr.autoRecorded)

        val scan = json.decodeFromString<JrSnapshot>(
            """{"active_preset_id":"custom","scan":{"active":true,"carriers":1,"probing_hz":[150125000.0]}}""",
        )
        assertEquals("判定中 150.12500", JrDigitalPluginHelper.autoAcquireSummary(scan))
    }
}
