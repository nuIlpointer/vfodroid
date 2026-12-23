package com.bandscope.sdr.desktop

import java.util.concurrent.Executors

/** スリープと画面消灯の抑止。Win32 の実行状態はスレッドに紐づくので 1 本のスレッドに固定する */
internal object KeepAwake {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "keep-awake").apply { isDaemon = true }
    }

    fun set(system: Boolean, display: Boolean) {
        executor.execute { WindowsHostNative.nativeSetKeepAwake(system, display) }
    }
}
