package com.bandscope.sdr.service

import com.bandscope.sdr.platform.RecordingStore
import java.io.File

object RecordingExporter {
    data class ExportSummary(
        val sessionName: String,
        val wavCount: Int,
        val totalFiles: Int,
    )

    data class BulkExportSummary(
        val exportedSessions: Int,
        val skippedSessions: Int,
        val wavCount: Int,
    )

    fun formatTreeDocumentId(docId: String): String {
        return when {
            docId.startsWith("primary:") -> {
                val rel = docId.removePrefix("primary:").trimStart('/')
                if (rel.isEmpty()) "内部ストレージ" else "内部ストレージ/$rel"
            }
            docId.contains(':') -> {
                val vol = docId.substringBefore(':')
                val rel = docId.substringAfter(':').trimStart('/')
                if (rel.isEmpty()) vol else "$vol/$rel"
            }
            else -> docId
        }
    }

    fun mimeTypeForFileName(name: String): String {
        return when {
            name.endsWith(".wav", ignoreCase = true) -> "audio/wav"
            name.endsWith(".json", ignoreCase = true) -> "application/json"
            else -> "application/octet-stream"
        }
    }

    /** 書き出し対象のファイル (録音中マーカーは除く) */
    fun sessionFiles(sessionDir: File): List<File> {
        require(sessionDir.exists() && sessionDir.isDirectory) {
            "録音フォルダが見つかりません: ${sessionDir.name}"
        }
        return sessionDir.listFiles()
            ?.filter { it.isFile && it.name != "INCOMPLETE" }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    fun summarize(sessionName: String, files: List<File>): ExportSummary = ExportSummary(
        sessionName = sessionName,
        wavCount = files.count { it.name.endsWith(".wav", ignoreCase = true) },
        totalFiles = files.size,
    )

    fun exportAllSessions(
        store: RecordingStore,
        stagingRoot: File,
        location: String,
    ): Result<BulkExportSummary> = runCatching {
        val sessions = stagingRoot.listFiles()
            ?.filter {
                it.isDirectory &&
                    (it.name.startsWith("recording-") || it.name.startsWith("iq-")) &&
                    !File(it, "INCOMPLETE").exists()
            }
            ?.sortedBy { it.name }
            .orEmpty()
        if (sessions.isEmpty()) {
            return@runCatching BulkExportSummary(0, 0, 0)
        }
        val existing = store.existingSessionNames(location)
        var exportedSessions = 0
        var skippedSessions = 0
        var totalWavs = 0
        for (dir in sessions) {
            if (dir.name in existing) {
                skippedSessions++
                continue
            }
            val res = store.exportSession(dir, location).getOrThrow()
            exportedSessions++
            totalWavs += res.wavCount
        }
        BulkExportSummary(
            exportedSessions = exportedSessions,
            skippedSessions = skippedSessions,
            wavCount = totalWavs,
        )
    }
}
