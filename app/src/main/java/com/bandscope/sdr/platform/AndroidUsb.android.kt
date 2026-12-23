package com.bandscope.sdr.platform

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

class AndroidUsbDevice(val device: UsbDevice) : UsbDeviceInfo {
    override val deviceName: String get() = device.deviceName
    override val vendorId: Int get() = device.vendorId
    override val productId: Int get() = device.productId
    override val productName: String? get() = runCatching { device.productName }.getOrNull()
    override val hasBulkInEndpoint: Boolean
        get() = (0 until device.interfaceCount).any { device.getInterface(it).bulkInEndpoint() != null }
}

private fun UsbInterface.bulkInEndpoint(): UsbEndpoint? =
    (0 until endpointCount)
        .map { getEndpoint(it) }
        .firstOrNull {
            it.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                it.direction == UsbConstants.USB_DIR_IN
        }

class AndroidUsbConnection(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
) : UsbConnection {
    private var usbInterface: UsbInterface? = null
    private var bulkIn: UsbEndpoint? = null

    override val manufacturerName: String?
        get() = runCatching { device.manufacturerName }.getOrNull()

    override val productName: String?
        get() = runCatching { device.productName }.getOrNull()

    override fun claimBulkInterface() {
        val iface = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.bulkInEndpoint() != null }
            ?: error("RTL2832U Bulk-IN エンドポイントが見つかりません")
        check(connection.claimInterface(iface, true)) {
            "USB インターフェースの占有に失敗しました"
        }
        usbInterface = iface
        bulkIn = iface.bulkInEndpoint()
    }

    override fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray,
        length: Int,
        timeoutMs: Int,
    ): Int = connection.controlTransfer(requestType, request, value, index, buffer, length, timeoutMs)

    override fun openBulkStream(packetSize: Int, queueDepth: Int): UsbBulkStream {
        val ep = checkNotNull(bulkIn) { "USB Bulk エンドポイントが未初期化です" }
        return AndroidBulkStream(connection, ep, packetSize, queueDepth)
    }

    override fun close() {
        usbInterface?.let {
            try {
                connection.releaseInterface(it)
            } catch (_: Throwable) {
            }
        }
        try {
            connection.close()
        } catch (_: Throwable) {
        }
    }
}

private class AndroidBulkStream(
    private val connection: UsbDeviceConnection,
    endpoint: UsbEndpoint,
    packetSize: Int,
    queueDepth: Int,
) : UsbBulkStream {
    private val buffers = Array(queueDepth) { ByteBuffer.allocateDirect(packetSize) }
    private val requests = Array(queueDepth) { idx ->
        UsbRequest().apply {
            initialize(connection, endpoint)
            clientData = idx
        }
    }

    init {
        for (i in requests.indices) {
            buffers[i].clear()
            requests[i].queue(buffers[i])
        }
    }

    override fun read(buffer: ByteArray, timeoutMs: Long): Int {
        val done = try {
            connection.requestWait(timeoutMs)
        } catch (_: TimeoutException) {
            return UsbBulkStream.TIMEOUT
        } ?: return 0
        val idx = (done.clientData as? Int) ?: return 0
        val buf = buffers[idx]
        val len = buf.position().coerceAtMost(buffer.size)
        if (len > 0) {
            buf.flip()
            buf.get(buffer, 0, len)
        }
        buf.clear()
        done.queue(buf)
        return len
    }

    override fun close() {
        for (req in requests) {
            try {
                req.cancel()
                req.close()
            } catch (_: Throwable) {
            }
        }
    }
}
