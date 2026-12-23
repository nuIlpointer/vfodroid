package com.bandscope.sdr.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.bandscope.sdr.platform.AndroidUsbConnection
import com.bandscope.sdr.platform.AndroidUsbDevice
import com.bandscope.sdr.platform.UsbConnection
import com.bandscope.sdr.platform.UsbDeviceInfo
import com.bandscope.sdr.platform.UsbHost
import com.bandscope.sdr.platform.UsbHostListener

class UsbPermissionManager(
    private val context: Context,
    private val listener: UsbHostListener,
) : UsbHost {
    companion object {
        @Suppress("DEPRECATION")
        fun extractUsbDevice(intent: Intent): UsbDevice? {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
        }
    }

    private val actionUsbPermission = "${context.packageName}.USB_PERMISSION"
    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    @Volatile
    private var pendingPermissionDevice: UsbDevice? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                actionUsbPermission -> {
                    val device = extractUsbDevice(intent) ?: pendingPermissionDevice ?: return
                    pendingPermissionDevice = null
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) ||
                        hasPermission(device)
                    if (granted) {
                        listener.onPermissionGranted(AndroidUsbDevice(device))
                    } else {
                        listener.onPermissionDenied(AndroidUsbDevice(device))
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED ->
                    listener.onDeviceAttached(extractUsbDevice(intent)?.let(::AndroidUsbDevice))
                UsbManager.ACTION_USB_DEVICE_DETACHED ->
                    listener.onDeviceDetached(extractUsbDevice(intent)?.let(::AndroidUsbDevice))
            }
        }
    }

    private var registered = false

    override fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(actionUsbPermission)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        registered = true
    }

    override fun unregister() {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
        registered = false
    }

    override fun listAllDevices(): List<UsbDeviceInfo> {
        return usbManager?.deviceList?.values?.map(::AndroidUsbDevice).orEmpty()
    }

    override fun hasPermission(device: UsbDeviceInfo): Boolean =
        hasPermission((device as AndroidUsbDevice).device)

    private fun hasPermission(device: UsbDevice): Boolean {
        return usbManager?.hasPermission(device) == true
    }

    override fun openConnection(device: UsbDeviceInfo): UsbConnection {
        val raw = (device as AndroidUsbDevice).device
        val conn = usbManager?.openDevice(raw)
            ?: error("USB デバイスを開けませんでした (${"%04x:%04x".format(raw.vendorId, raw.productId)})")
        return AndroidUsbConnection(raw, conn)
    }

    override fun requestPermission(device: UsbDeviceInfo) =
        requestPermission((device as AndroidUsbDevice).device)

    private fun requestPermission(device: UsbDevice) {
        val mgr = usbManager ?: return
        if (mgr.hasPermission(device)) {
            pendingPermissionDevice = null
            listener.onPermissionGranted(AndroidUsbDevice(device))
            return
        }
        pendingPermissionDevice = device
        val intent = Intent(actionUsbPermission).setPackage(context.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 0, intent, flags)
        mgr.requestPermission(device, pi)
    }
}
