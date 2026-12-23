package com.bandscope.sdr.desktop

import com.bandscope.sdr.nativebridge.loadBandscopeEngine

/** native/bandscope-engine/src/windows_host.rs の JNI 宣言 */
internal object WindowsHostNative {
    init {
        loadBandscopeEngine()
    }

    external fun nativeUsbList(): String
    external fun nativeUsbWaitHotplug(timeoutMs: Int): Boolean
    external fun nativeUsbOpen(id: String): String
    external fun nativeUsbControl(
        handle: Long,
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray,
        length: Int,
        timeoutMs: Int,
    ): Int
    external fun nativeUsbStartStream(handle: Long, packetSize: Int, queueDepth: Int): Boolean
    external fun nativeUsbReadStream(handle: Long, buffer: ByteArray, timeoutMs: Int): Int
    external fun nativeUsbStopStream(handle: Long)
    external fun nativeUsbClose(handle: Long)

    external fun nativeSetKeepAwake(system: Boolean, display: Boolean)
}
