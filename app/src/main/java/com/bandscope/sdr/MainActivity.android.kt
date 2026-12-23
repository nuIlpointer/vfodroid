package com.bandscope.sdr

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.content.ContextCompat
import com.bandscope.sdr.platform.AndroidUsbDevice
import com.bandscope.sdr.service.AndroidRecordingStore
import com.bandscope.sdr.service.SdrController
import com.bandscope.sdr.settings.OrientationMode
import com.bandscope.sdr.ui.MainScreen
import com.bandscope.sdr.ui.theme.BandscopeTheme
import com.bandscope.sdr.usb.UsbPermissionManager
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var controller: SdrController

    private val requestNotificationPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private val exportPresetsLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            val json = controller.exportCustomPresetsJson()
            runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
            }
        }

    private val importPresetsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val text = input.bufferedReader(Charsets.UTF_8).readText()
                    controller.importCustomPresetsJson(text)
                }
            }
        }

    private val importExternalJrLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val text = input.bufferedReader(Charsets.UTF_8).readText()
                    controller.loadExternalJrPresetsJson(text)
                }
            }
        }

    private val pickIqFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            copyUriToLocalIqCache(uri)
        }

    private val pickRecordingFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            controller.setRecordingFolder(uri.toString(), AndroidRecordingStore.formatTreeUriLabel(uri))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller = (application as BandscopeApp).controller
        requestNotificationPermissionIfNeeded()
        handleUsbIntent(intent)

        setContent {
            val settings by controller.settings.collectAsState()
            val telemetry by controller.telemetry.collectAsState()

            LaunchedEffect(settings.orientationMode) {
                requestedOrientation = when (settings.orientationMode) {
                    OrientationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }

            LaunchedEffect(settings.keepScreenAwake, telemetry.running) {
                if (settings.keepScreenAwake && telemetry.running) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            BandscopeTheme(themeMode = settings.themeMode) {
                val orientation = LocalConfiguration.current.orientation
                MainScreen(
                    controller = controller,
                    forceLandscape = if (orientation == Configuration.ORIENTATION_LANDSCAPE) true else null,
                    onExportPresets = { exportPresetsLauncher.launch("vfodroid_presets.json") },
                    onImportPresets = { importPresetsLauncher.launch(arrayOf("application/json", "*/*")) },
                    onPickIqFile = { pickIqFileLauncher.launch(arrayOf("audio/wav", "application/octet-stream", "*/*")) },
                    onPickExternalJrPresets = { importExternalJrLauncher.launch(arrayOf("application/json", "*/*")) },
                    onPickRecordingFolder = { pickRecordingFolderLauncher.launch(null) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controller.refreshUsbDevices(autoSelectUsb = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUsbIntent(intent)
    }

    private fun handleUsbIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val attached = UsbPermissionManager.extractUsbDevice(intent)
            controller.onUsbDeviceAttached(attached?.let(::AndroidUsbDevice))
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestNotificationPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun copyUriToLocalIqCache(uri: Uri) {
        Thread {
            runCatching {
                val name = resolveFileName(uri) ?: "iq_input.wav"
                val ext = name.substringAfterLast('.', "wav")
                val dest = File(cacheDir, "iq_playback.$ext")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out ->
                        input.copyTo(out, bufferSize = 65536)
                    }
                }
                controller.updateSettings { it.copy(iqFilePath = dest.absolutePath) }
            }
        }.start()
    }

    private fun resolveFileName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }
}
