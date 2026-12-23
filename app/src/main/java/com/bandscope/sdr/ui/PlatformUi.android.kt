package com.bandscope.sdr.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import com.bandscope.sdr.BuildConfig
import com.bandscope.sdr.R
import com.bandscope.sdr.settings.SourceKind

object PlatformUi {
    val sansFont: FontFamily = FontFamily.SansSerif
    val monoFont: FontFamily = FontFamily.Monospace

    const val DEFAULT_RECORDING_FOLDER = "アプリ専用フォルダ (Android/data/${BuildConfig.APPLICATION_ID}/...)"
    const val USB_READY = "許可済"
    const val USB_NOT_READY = "未許可"

    /** USB の許可・ドライバーについての補足。不要なら null */
    val usbSetupHint: String? = null

    fun sourceLabel(kind: SourceKind): String = kind.label

    fun usbNotFound(connectedCount: Int): String =
        "RTL2832U USB デバイス未検出 (Android 認識 USB: ${connectedCount}件)"

    @Composable
    fun appLogo(): Painter = painterResource(R.drawable.ic_launcher_foreground)
}

/** スペアナ内の目盛り・余白に使う 1 単位のピクセル数 */
fun DrawScope.plotUnit(): Float = 1f

class PlotLabelStyle(color: Color, private val sizeUnits: Float) {
    private val paint = Paint().apply {
        isAntiAlias = true
        this.color = color.toArgb()
        typeface = Typeface.MONOSPACE
    }

    fun draw(scope: DrawScope, text: String, x: Float, y: Float) {
        paint.textSize = sizeUnits * scope.plotUnit()
        scope.drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
    }
}

class PixelBitmap(private val width: Int, private val height: Int) {
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    val image: ImageBitmap get() = bitmap.asImageBitmap()

    /** [argb] は左上から行順 */
    fun setPixels(argb: IntArray) = bitmap.setPixels(argb, 0, width, 0, 0, width, height)
}

/**
 * スペアナの操作。[onTransform] の引数は (中心 x の割合, 横移動量 / 幅, 横移動量 px, 拡大率) で、
 * 実際に反映できた横移動量 / 幅を返す。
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
        detectTransformGestures { centroid, pan, zoom, _ ->
            val w = size.width.toFloat().coerceAtLeast(1f)
            onTransform((centroid.x / w).coerceIn(0f, 1f), pan.x / w, pan.x, zoom)
        }
    }

/** 幅に収まらないボタン列の横スクロール */
@Composable
fun Modifier.chipRowScroll(): Modifier = horizontalScroll(rememberScrollState())
