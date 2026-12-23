package com.bandscope.sdr.nativebridge

import java.io.File

private const val LIBRARY_FILE = "bandscope_engine.dll"

/** 配布物では同梱リソース、開発・テスト時は vfodroid.native.dir から DLL を読み込む */
internal fun loadBandscopeEngine() {
    val dll = listOf("vfodroid.native.dir", "compose.application.resources.dir")
        .mapNotNull { System.getProperty(it) }
        .map { File(it, LIBRARY_FILE) }
        .firstOrNull { it.isFile }
        ?: throw UnsatisfiedLinkError("$LIBRARY_FILE が見つかりません")
    @Suppress("UnsafeDynamicallyLoadedCode")
    System.load(dll.absolutePath)
}
