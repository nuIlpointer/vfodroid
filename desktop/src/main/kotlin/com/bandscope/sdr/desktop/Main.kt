package com.bandscope.sdr.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.bandscope.sdr.service.SdrController
import com.bandscope.sdr.settings.OrientationMode
import com.bandscope.sdr.ui.AppIconPainter
import com.bandscope.sdr.ui.MainScreen
import com.bandscope.sdr.ui.theme.BandscopeTheme
import kotlinx.coroutines.delay
import java.awt.Desktop
import java.awt.Dimension
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JOptionPane
import javax.swing.UIManager
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private val LANDSCAPE_SIZE = DpSize(1280.dp, 800.dp)
private val PORTRAIT_SIZE = DpSize(480.dp, 900.dp)

fun main() {
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    val platform = WindowsSdrPlatform()
    val instance = SingleInstance(platform.settingsDir)
    if (!instance.isPrimary) {
        instance.askPrimaryToShow()
        return
    }
    val controller = try {
        SdrController(platform)
    } catch (e: LinkageError) {
        JOptionPane.showMessageDialog(
            null,
            "SDR エンジンを読み込めませんでした。\n${e.message}",
            "VfoDroid",
            JOptionPane.ERROR_MESSAGE,
        )
        exitProcess(1)
    }
    val released = AtomicBoolean(false)
    val releaseOnce = {
        if (released.compareAndSet(false, true)) runCatching { controller.release() }
    }
    // ログオフや異常終了でも録音ファイルを閉じる
    Runtime.getRuntime().addShutdownHook(Thread { releaseOnce() })
    runApp(platform, controller, instance) { releaseOnce() }
    exitProcess(0)
}

private fun runApp(
    platform: WindowsSdrPlatform,
    controller: SdrController,
    instance: SingleInstance,
    release: () -> Unit,
) = application(exitProcessOnExit = false) {
    val settings by controller.settings.collectAsState()
    val telemetry by controller.telemetry.collectAsState()
    val session by platform.session.collectAsState()
    val icon = remember { AppIconPainter() }
    val trayState = rememberTrayState()
    val windowState = rememberWindowState(
        size = if (settings.orientationMode == OrientationMode.PORTRAIT) PORTRAIT_SIZE else LANDSCAPE_SIZE,
    )
    var visible by remember { mutableStateOf(true) }
    var showCount by remember { mutableStateOf(0) }
    var quitting by remember { mutableStateOf(false) }

    fun show() {
        visible = true
        windowState.isMinimized = false
        showCount++
    }

    fun quit() {
        if (quitting) return
        quitting = true
        visible = false
        // 録音の確定と書き出しに時間がかかることがあるため UI スレッドを塞がない
        thread(name = "shutdown") {
            release()
            exitApplication()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (instance.consumeShowRequest()) show()
            delay(500)
        }
    }

    LaunchedEffect(settings.keepScreenAwake, telemetry.running) {
        KeepAwake.set(
            system = telemetry.running,
            display = telemetry.running && settings.keepScreenAwake,
        )
    }

    Tray(
        icon = icon,
        state = trayState,
        tooltip = if (quitting) "VfoDroid - 録音を保存して終了中" else "VfoDroid - ${session ?: "停止中"}",
        onAction = { if (!quitting) show() },
        menu = {
            Item("開く", enabled = !quitting) { show() }
            Item("受信を停止", enabled = !quitting && session != null) {
                controller.stopReceiving()
                platform.stopSession()
            }
            Separator()
            Item("終了", enabled = !quitting) { quit() }
        },
    )

    Window(
        // 受信中に閉じたときは Android 版のバックグラウンド受信と同じく、トレイで受信を続ける
        onCloseRequest = { if (telemetry.running) visible = false else quit() },
        state = windowState,
        visible = visible,
        title = "VfoDroid",
        icon = icon,
    ) {
        LaunchedEffect(Unit) { window.minimumSize = Dimension(400, 560) }

        LaunchedEffect(showCount) {
            if (showCount > 0) {
                window.toFront()
                window.requestFocus()
            }
        }

        // 縦・横画面固定は、レイアウトの固定とそれに合うウィンドウ形状への変更に読み替える
        var appliedOrientation by remember { mutableStateOf(settings.orientationMode) }
        LaunchedEffect(settings.orientationMode) {
            if (settings.orientationMode == appliedOrientation) return@LaunchedEffect
            appliedOrientation = settings.orientationMode
            val target = when (settings.orientationMode) {
                OrientationMode.AUTO -> return@LaunchedEffect
                OrientationMode.PORTRAIT -> PORTRAIT_SIZE
                OrientationMode.LANDSCAPE -> LANDSCAPE_SIZE
            }
            windowState.placement = WindowPlacement.Floating
            windowState.size = target
        }

        LaunchedEffect(visible) {
            if (visible) controller.refreshUsbDevices(autoSelectUsb = true)
        }

        BandscopeTheme(themeMode = settings.themeMode) {
            MainScreen(
                controller = controller,
                onExportPresets = {
                    FileDialogs.save(window, "プリセットを書き出す", "vfodroid_presets.json")?.let { file ->
                        runCatching { file.writeText(controller.exportCustomPresetsJson()) }
                            .onFailure { controller.showNotice("プリセットを書き出せませんでした: ${it.message}") }
                    }
                },
                onImportPresets = {
                    FileDialogs.open(window, "プリセットを読み込む", "*.json")
                        ?.readTextOrNotify(controller)
                        ?.let(controller::importCustomPresetsJson)
                },
                onPickIqFile = {
                    FileDialogs.open(window, "IQ ファイルを選択", "*.wav;*.cu8;*.iq;*.bin;*.raw")?.let { file ->
                        controller.updateSettings { it.copy(iqFilePath = file.absolutePath) }
                    }
                },
                onPickExternalJrPresets = {
                    FileDialogs.open(window, "外部 JR プリセットを読み込む", "*.json")
                        ?.readTextOrNotify(controller)
                        ?.let(controller::loadExternalJrPresetsJson)
                },
                onPickRecordingFolder = {
                    val current = settings.recordingTreeUri.ifBlank { null }?.let(::File)
                    FileDialogs.folder(window, "録音の保存先を選択", current)?.let { dir ->
                        controller.setRecordingFolder(dir.path, dir.path.replace('\\', '/'))
                    }
                },
                forceLandscape = when (settings.orientationMode) {
                    OrientationMode.AUTO -> null
                    OrientationMode.PORTRAIT -> false
                    OrientationMode.LANDSCAPE -> true
                },
                onOpenRecordingFolder = {
                    val dir = settings.recordingTreeUri.ifBlank { null }?.let(::File) ?: platform.recordingsDir
                    runCatching {
                        dir.mkdirs()
                        Desktop.getDesktop().open(dir)
                    }.onFailure { controller.showNotice("フォルダを開けませんでした: $dir") }
                },
            )
        }
    }
}

private fun File.readTextOrNotify(controller: SdrController): String? =
    runCatching { readText(Charsets.UTF_8).removePrefix("\uFEFF") }
        .onFailure { controller.showNotice("ファイルを読み込めませんでした: ${it.message}") }
        .getOrNull()
