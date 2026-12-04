package com.bandscope.sdr.service

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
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

    fun formatTreeUriLabel(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        if (!docId.isNullOrBlank()) {
            return formatTreeDocumentId(docId)
        }
        return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: uri.toString()
    }

    fun mimeTypeForFileName(name: String): String {
        return when {
            name.endsWith(".wav", ignoreCase = true) -> "audio/wav"
            name.endsWith(".json", ignoreCase = true) -> "application/json"
            else -> "application/octet-stream"
        }
    }

    fun listExistingChildNames(context: Context, treeUri: Uri): Set<String> = runCatching {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val names = HashSet<String>()
        context.contentResolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val col = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (col >= 0) {
                while (cursor.moveToNext()) {
                    cursor.getString(col)?.let { names.add(it) }
                }
            }
        }
        names
    }.getOrDefault(emptySet())

    fun exportSessionToTree(
        context: Context,
        sessionDir: File,
        treeUri: Uri,
    ): Result<ExportSummary> = runCatching {
        require(sessionDir.exists() && sessionDir.isDirectory) {
            "録音フォルダが見つかりません: ${sessionDir.name}"
        }
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val sessionDocUri = DocumentsContract.createDocument(
            resolver,
            rootDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            sessionDir.name,
        ) ?: error("保存先にフォルダを作成できませんでした (権限を再設定してください)")

        val files = sessionDir.listFiles()
            ?.filter { it.isFile && it.name != "INCOMPLETE" }
            ?.sortedBy { it.name }
            .orEmpty()

        var wavCount = 0
        var totalFiles = 0
        for (src in files) {
            val mime = mimeTypeForFileName(src.name)
            val destUri = DocumentsContract.createDocument(resolver, sessionDocUri, mime, src.name)
                ?: error("${src.name} を保存先に作成できませんでした")
            resolver.openOutputStream(destUri)?.use { out ->
                src.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 65536)
                }
            } ?: error("${src.name} への書き込みに失敗しました")
            if (src.name.endsWith(".wav", ignoreCase = true)) {
                wavCount++
            }
            totalFiles++
        }
        ExportSummary(sessionName = sessionDir.name, wavCount = wavCount, totalFiles = totalFiles)
    }

    fun exportAllSessionsToTree(
        context: Context,
        stagingRoot: File,
        treeUri: Uri,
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
        val existing = listExistingChildNames(context, treeUri)
        var exportedSessions = 0
        var skippedSessions = 0
        var totalWavs = 0
        for (dir in sessions) {
            if (dir.name in existing) {
                skippedSessions++
                continue
            }
            val res = exportSessionToTree(context, dir, treeUri).getOrThrow()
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
