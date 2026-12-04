package com.bandscope.sdr.settings

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class SettingsRepository(private val settingsFile: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun load(): AppSettings {
        if (!settingsFile.isFile) return AppSettings()
        return runCatching {
            val text = settingsFile.readText(Charsets.UTF_8)
            json.decodeFromString<AppSettings>(text)
        }.getOrElse { AppSettings() }
    }

    fun save(settings: AppSettings) {
        runCatching {
            settingsFile.parentFile?.mkdirs()
            val tmp = File(settingsFile.parentFile, "${settingsFile.name}.tmp")
            tmp.writeText(json.encodeToString(settings), Charsets.UTF_8)
            if (settingsFile.exists()) {
                settingsFile.delete()
            }
            tmp.renameTo(settingsFile)
        }
    }
}
