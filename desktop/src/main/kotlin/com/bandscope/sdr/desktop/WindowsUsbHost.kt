package com.bandscope.sdr.desktop

import com.bandscope.sdr.platform.UsbBulkStream
import com.bandscope.sdr.platform.UsbConnection
import com.bandscope.sdr.platform.UsbDeviceInfo
import com.bandscope.sdr.platform.UsbHost
import com.bandscope.sdr.platform.UsbHostListener
import com.bandscope.sdr.usb.Rtl2832uHardware
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class NativeUsbDevice(
    val id: String,
    @SerialName("vendor_id") val vendorId: Int,
    @SerialName("product_id") val productId: Int,
    val product: String? = null,
    val winusb: Boolean = false,
    @SerialName("vendor_specific") val vendorSpecific: Boolean = false,
)

@Serializable
private data class NativeUsbOpenResult(
    val ok: Boolean,
    val handle: Long = 0,
    val manufacturer: String? = null,
    val product: String? = null,
    val error: String? = null,
)

private val json = Json { ignoreUnknownKeys = true }

internal class WindowsUsbDevice(
    override val deviceName: String,
    override val vendorId: Int,
    override val productId: Int,
    override val productName: String?,
    override val hasBulkInEndpoint: Boolean,
    val hasWinUsbDriver: Boolean,
) : UsbDeviceInfo

/** Android の USB 権限に当たるものとして、WinUSB ドライバーの有無を扱う */
internal class WindowsUsbHost(private val listener: UsbHostListener) : UsbHost {
    @Volatile
    private var watching = false

    override fun register() {
        if (watching) return
        watching = true
        Thread({ watchDevices() }, "usb-hotplug").apply {
            isDaemon = true
            start()
        }
    }

    override fun unregister() {
        watching = false
    }

    private fun watchDevices() {
        var known = listAllDevices().associateBy { it.deviceName }
        var recheck = false
        while (watching) {
            val changed = WindowsHostNative.nativeUsbWaitHotplug(1_000)
            if (!changed && !recheck) continue
            // 接続直後は子インターフェースのドライバーがまだ決まっていないことがあるので、少し後にもう一度見る
            recheck = changed
            val now = listAllDevices().associateBy { it.deviceName }
            for ((name, dev) in known) {
                if (name !in now) listener.onDeviceDetached(dev)
            }
            for ((name, dev) in now) {
                val before = known[name] as WindowsUsbDevice?
                val driverReady = before != null && !before.hasWinUsbDriver && hasPermission(dev)
                // onDeviceAttached は受信機として記憶するので、RTL2832U だけを知らせる
                if ((before == null || driverReady) && Rtl2832uHardware.isSupportedDevice(dev)) {
                    listener.onDeviceAttached(dev)
                }
            }
            known = now
        }
    }

    override fun listAllDevices(): List<UsbDeviceInfo> =
        runCatching { json.decodeFromString<List<NativeUsbDevice>>(WindowsHostNative.nativeUsbList()) }
            .getOrDefault(emptyList())
            .map {
                WindowsUsbDevice(
                    deviceName = it.id,
                    vendorId = it.vendorId,
                    productId = it.productId,
                    productName = it.product,
                    hasBulkInEndpoint = it.vendorSpecific,
                    hasWinUsbDriver = it.winusb,
                )
            }

    override fun hasPermission(device: UsbDeviceInfo): Boolean =
        (device as WindowsUsbDevice).hasWinUsbDriver

    override fun requestPermission(device: UsbDeviceInfo) {
        val current = listAllDevices().firstOrNull { it.deviceName == device.deviceName }
        if (current != null && hasPermission(current)) {
            listener.onPermissionGranted(current)
        } else {
            listener.onPermissionDenied(device)
        }
    }

    override fun openConnection(device: UsbDeviceInfo): UsbConnection {
        val result = json.decodeFromString<NativeUsbOpenResult>(
            WindowsHostNative.nativeUsbOpen(device.deviceName),
        )
        check(result.ok) { result.error ?: "USB デバイスを開けませんでした" }
        return WindowsUsbConnection(result.handle, result.manufacturer, result.product)
    }
}

private class WindowsUsbConnection(
    private val handle: Long,
    override val manufacturerName: String?,
    override val productName: String?,
) : UsbConnection {
    /** nativeUsbOpen が開く時点で占有済み */
    override fun claimBulkInterface() = Unit

    override fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray,
        length: Int,
        timeoutMs: Int,
    ): Int = WindowsHostNative.nativeUsbControl(
        handle, requestType, request, value, index, buffer, length, timeoutMs,
    )

    override fun openBulkStream(packetSize: Int, queueDepth: Int): UsbBulkStream {
        check(WindowsHostNative.nativeUsbStartStream(handle, packetSize, queueDepth)) {
            "USB 受信を開始できませんでした"
        }
        return object : UsbBulkStream {
            override fun read(buffer: ByteArray, timeoutMs: Long): Int {
                val n = WindowsHostNative.nativeUsbReadStream(handle, buffer, timeoutMs.toInt())
                if (n < UsbBulkStream.TIMEOUT) error("デバイスが切断されました")
                return n
            }

            override fun close() = WindowsHostNative.nativeUsbStopStream(handle)
        }
    }

    override fun close() = WindowsHostNative.nativeUsbClose(handle)
}
