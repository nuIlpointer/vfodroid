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

class UsbPermissionManager(
    private val context: Context,
    private val onDeviceAttached: (UsbDevice?) -> Unit,
    private val onDeviceDetached: (UsbDevice?) -> Unit,
    private val onPermissionGranted: (UsbDevice) -> Unit,
    private val onPermissionDenied: (UsbDevice) -> Unit,
) {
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
                        onPermissionGranted(device)
                    } else {
                        onPermissionDenied(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> onDeviceAttached(extractUsbDevice(intent))
                UsbManager.ACTION_USB_DEVICE_DETACHED -> onDeviceDetached(extractUsbDevice(intent))
            }
        }
    }

    private var registered = false

    fun register() {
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

    fun unregister() {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
        registered = false
    }

    fun listAllDevices(): List<UsbDevice> {
        return usbManager?.deviceList?.values?.toList().orEmpty()
    }

    fun listCompatibleDevices(): List<UsbDevice> {
        return listAllDevices().filter { Rtl2832uHardware.isSupportedDevice(it) }
    }

    fun hasPermission(device: UsbDevice): Boolean {
        return usbManager?.hasPermission(device) == true
    }

    fun openConnection(device: UsbDevice) = usbManager?.openDevice(device)

    fun requestPermission(device: UsbDevice) {
        val mgr = usbManager ?: return
        if (mgr.hasPermission(device)) {
            pendingPermissionDevice = null
            onPermissionGranted(device)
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
