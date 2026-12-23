package com.bandscope.sdr.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.SystemFont
import com.bandscope.sdr.desktop.WINUSB_SETUP_HINT
import com.bandscope.sdr.settings.SourceKind
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

private const val MONO_FAMILY = "Consolas"

object PlatformUi {
    val sansFont: FontFamily = systemFamily("Yu Gothic UI")
    val monoFont: FontFamily = systemFamily(MONO_FAMILY)

    const val DEFAULT_RECORDING_FOLDER = "アプリ専用フォルダ (%LOCALAPPDATA%/VfoDroid/recordings)"
    const val USB_READY = "WinUSB 適用済"
    const val USB_NOT_READY = "WinUSB 未適用"

    val usbSetupHint: String? = WINUSB_SETUP_HINT

    fun sourceLabel(kind: SourceKind): String =
        if (kind == SourceKind.USB_OTG) "USB (RTL2832U)" else kind.label

    fun usbNotFound(connectedCount: Int): String =
        "RTL2832U USB デバイス未検出 (Windows 認識 USB: ${connectedCount}件)"

    @Composable
    fun appLogo(): Painter = remember { AppIconPainter(background = null) }
}

@OptIn(ExperimentalTextApi::class)
private fun systemFamily(name: String): FontFamily = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
        .map { SystemFont(name, it) },
)

/** Android 版は実機の画素密度 (約 2.6) を前提にした px 値なので、同じ見た目の大きさに揃える */
fun DrawScope.plotUnit(): Float = density * 0.46f

class PlotLabelStyle(color: Color, private val sizeUnits: Float) {
    private val paint = Paint().apply { this.color = color.toArgb() }
    private val font = Font(FontMgr.default.matchFamilyStyle(MONO_FAMILY, FontStyle.NORMAL))

    fun draw(scope: DrawScope, text: String, x: Float, y: Float) {
        font.size = sizeUnits * scope.plotUnit()
        scope.drawContext.canvas.nativeCanvas.drawString(text, x, y, font, paint)
    }
}

class PixelBitmap(width: Int, height: Int) {
    private val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
    private val rowBytes = width * 4
    private val bytes = ByteBuffer.allocate(rowBytes * height).order(ByteOrder.LITTLE_ENDIAN)
    private val bitmap = Bitmap().apply { allocPixels(info) }

    val image: ImageBitmap = bitmap.asComposeImageBitmap()

    /** [argb] は左上から行順 */
    fun setPixels(argb: IntArray) {
        bytes.asIntBuffer().put(argb)
        bitmap.installPixels(info, bytes.array(), rowBytes)
    }
}

/**
 * マウス操作。クリック = 同調、ダブルクリック = ズーム解除、ドラッグ = VFO / 表示範囲の移動、
 * ホイール = カーソル位置を中心に拡大縮小 (ピンチ操作の代わり)、Shift + ホイール = 表示範囲の移動。
 */
fun Modifier.spectrumGestures(
    onTap: (fraction: Float) -> Unit,
    onDoubleTap: () -> Unit,
    onTransform: (anchor: Float, panFraction: Float, panPx: Float, zoom: Float) -> Float,
): Modifier = this
    .pointerInput(Unit) {
        detectTapGestures(
            onDoubleTap = { onDoubleTap() },
            onTap = { pos: Offset ->
                onTap((pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f))
            },
        )
    }
    .pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var pendingPx = 0f
            fun move(dx: Float, x: Float) {
                val w = size.width.toFloat().coerceAtLeast(1f)
                pendingPx += dx
                // 周波数スナップなどで反映されなかった分は次の移動に繰り越す
                pendingPx -= onTransform((x / w).coerceIn(0f, 1f), pendingPx / w, pendingPx, 1f) * w
            }
            val start = awaitTouchSlopOrCancellation(down.id) { change, over ->
                change.consume()
                move(over.x, change.position.x)
            } ?: return@awaitEachGesture
            drag(start.id) { change ->
                val dx = change.positionChange().x
                change.consume()
                move(dx, change.position.x)
            }
        }
    }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                val change = event.changes.firstOrNull() ?: continue
                val w = size.width.toFloat().coerceAtLeast(1f)
                val anchor = (change.position.x / w).coerceIn(0f, 1f)
                val delta = change.scrollDelta
                if (delta.x != 0f) {
                    onTransform(anchor, -delta.x * 0.08f, -delta.x * 0.08f * w, 1f)
                } else if (delta.y != 0f) {
                    onTransform(anchor, 0f, 0f, 1.2f.pow(-delta.y))
                }
                change.consume()
            }
        }
    }

/** 幅に収まらないボタン列。Shift + ホイールに加え、タッチと同じ感覚でドラッグしても動かせる */
@Composable
fun Modifier.chipRowScroll(): Modifier {
    val state = rememberScrollState()
    val drag = rememberDraggableState { state.dispatchRawDelta(-it) }
    return draggable(drag, Orientation.Horizontal).horizontalScroll(state)
}

/** ic_launcher_foreground.xml と同じ図柄 */
class AppIconPainter(private val background: Color? = Color(0xFF141415)) : Painter() {
    private class Layer(data: String, val color: Color, val stroke: Float?) {
        val path = PathParser().parsePathString(data).toPath()
    }

    private val layers = listOf(
        Layer("M46,26H62V68H46Z", Color(0x3828B4A0), null),
        Layer("M25,73H83", Color(0xFF4A4A52), 1.2f),
        Layer("M29,73V76.5 M37,73V76.5 M45,73V76.5 M63,73V76.5 M71,73V76.5 M79,73V76.5", Color(0xFF4A4A52), 1f),
        Layer("M33,73V78 M54,73V78 M75,73V78", Color(0xFF7A7A82), 1.3f),
        Layer("M54,25V78", Color(0xFF28B4A0), 2.2f),
        Layer(
            "M25,66L31,65.5C34,65 35.2,51 37,51C38.8,51 40,62 43.5,62C47.5,62 50,31 54,31" +
                "C58,31 60.5,61 64.5,61C67.5,61 69,48 71,48C73,48 74.5,65 77.5,65.5L83,66",
            Color(0xFFEDEDED),
            3f,
        ),
        Layer("M54,28L57.5,31.5L54,35L50.5,31.5Z", Color(0xFF28B4A0), null),
        Layer("M54,30.2A1.3,1.3 0 1,0 54,32.8A1.3,1.3 0 1,0 54,30.2Z", Color(0xFF141415), null),
        Layer("M45,81.5H63", Color(0xFF28B4A0), 2.4f),
    )

    override val intrinsicSize: Size = Size(108f, 108f)

    override fun DrawScope.onDraw() {
        // 背景つき (ウィンドウ・トレイ用) では余白を切り詰めて小さい表示でも読めるようにする
        val zoom = if (background != null) 1.6f else 1f
        background?.let {
            drawRoundRect(it, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.18f))
        }
        val unit = size.minDimension / 108f
        scale(unit, unit, pivot = Offset.Zero) {
            scale(zoom, zoom, pivot = Offset(54f, 54f)) {
                for (layer in layers) {
                    if (layer.stroke == null) {
                        drawPath(layer.path, layer.color)
                    } else {
                        drawPath(
                            layer.path,
                            layer.color,
                            style = Stroke(layer.stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }
        }
    }
}
