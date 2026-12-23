package com.bandscope.sdr.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

/** 二重起動を防ぎ、2 つ目の起動では既存のウィンドウを前面に出す */
internal class SingleInstance(dataDir: File) {
    private val showRequest = File(dataDir, "show.request")
    private val lock: FileLock?

    init {
        dataDir.mkdirs()
        lock = runCatching {
            RandomAccessFile(File(dataDir, "app.lock"), "rw").channel.tryLock()
        }.getOrNull()
        if (isPrimary) showRequest.delete()
    }

    val isPrimary: Boolean get() = lock != null

    fun askPrimaryToShow() {
        runCatching { showRequest.writeText("") }
    }

    fun consumeShowRequest(): Boolean = showRequest.exists() && showRequest.delete()
}
