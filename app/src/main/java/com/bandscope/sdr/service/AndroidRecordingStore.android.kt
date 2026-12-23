package com.bandscope.sdr.service

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.bandscope.sdr.platform.RecordingStore
import java.io.File

/** SAF のドキュメントツリーへ録音を書き出す */
class AndroidRecordingStore(private val context: Context) : RecordingStore {
    companion object {
        fun formatTreeUriLabel(uri: Uri): String {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            if (!docId.isNullOrBlank()) {
                return RecordingExporter.formatTreeDocumentId(docId)
            }
            return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: uri.toString()
        }
    }

    override fun isValidLocation(location: String): Boolean =
        location.isNotBlank() && runCatching { Uri.parse(location) }.isSuccess

    override fun existingSessionNames(location: String): Set<String> = runCatching {
        val treeUri = Uri.parse(location)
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

    override fun exportSession(
        sessionDir: File,
        location: String,
    ): Result<RecordingExporter.ExportSummary> = runCatching {
        val files = RecordingExporter.sessionFiles(sessionDir)
        val treeUri = Uri.parse(location)
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val sessionDocUri = DocumentsContract.createDocument(
            resolver,
            rootDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            sessionDir.name,
        ) ?: error("保存先にフォルダを作成できませんでした (権限を再設定してください)")

        for (src in files) {
            val mime = RecordingExporter.mimeTypeForFileName(src.name)
            val destUri = DocumentsContract.createDocument(resolver, sessionDocUri, mime, src.name)
                ?: error("${src.name} を保存先に作成できませんでした")
            resolver.openOutputStream(destUri)?.use { out ->
                src.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 65536)
                }
            } ?: error("${src.name} への書き込みに失敗しました")
        }
        RecordingExporter.summarize(sessionDir.name, files)
    }
}
