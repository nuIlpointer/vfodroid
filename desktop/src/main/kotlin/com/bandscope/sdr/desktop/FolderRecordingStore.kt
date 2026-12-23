package com.bandscope.sdr.desktop

import com.bandscope.sdr.platform.RecordingStore
import com.bandscope.sdr.service.RecordingExporter
import java.io.File
import java.nio.file.Files

/** 通常のフォルダへ録音を書き出す。保存先はフォルダの絶対パス */
internal class FolderRecordingStore : RecordingStore {
    override fun isValidLocation(location: String): Boolean =
        location.isNotBlank() && File(location).isAbsolute

    override fun existingSessionNames(location: String): Set<String> =
        File(location).list()?.toSet().orEmpty()

    override fun exportSession(
        sessionDir: File,
        location: String,
    ): Result<RecordingExporter.ExportSummary> = runCatching {
        val files = RecordingExporter.sessionFiles(sessionDir)
        val root = File(location)
        if (root.canonicalFile == sessionDir.parentFile?.canonicalFile) {
            return@runCatching RecordingExporter.summarize(sessionDir.name, files)
        }
        check(root.isDirectory || root.mkdirs()) { "保存先フォルダを開けません: $root" }

        val target = generateSequence(0) { it + 1 }
            .map { File(root, if (it == 0) sessionDir.name else "${sessionDir.name} ($it)") }
            .first { !it.exists() }
        // 途中で失敗したコピーを書き出し済みと見なさないよう、完了してから正式な名前にする
        val partial = Files.createTempDirectory(root.toPath(), ".${sessionDir.name}-").toFile()
        try {
            for (src in files) src.copyTo(File(partial, src.name))
            Files.move(partial.toPath(), target.toPath())
        } catch (e: Throwable) {
            partial.deleteRecursively()
            throw e
        }
        RecordingExporter.summarize(target.name, files)
    }
}
