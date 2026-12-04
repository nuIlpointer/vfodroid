package com.bandscope.sdr.ui.components

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.nativebridge.JrSnapshot
import com.bandscope.sdr.service.SpectrumFrame
import com.bandscope.sdr.settings.AppSettings
import com.bandscope.sdr.settings.WaterfallColormap
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun SpectrumWaterfallView(
    frame: SpectrumFrame,
    settings: AppSettings,
    viewZoom: Pair<Float, Float>,
    jrSnapshot: JrSnapshot,
    waterfallHistoryProvider: () -> List<FloatArray>,
    onTuneVfoHz: (Long) -> Unit,
    onSetZoom: (Float, Float) -> Unit,
    onResetZoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBandscopeColors.current
    val bins = SpectrumFrame.SPECTRUM_BINS
    val rows = SpectrumFrame.WATERFALL_HISTORY

    val lut = remember(settings.colormap) { buildColormapLut(settings.colormap) }
    val waterfallBitmap = remember {
        Bitmap.createBitmap(bins, rows, Bitmap.Config.ARGB_8888)
    }
    val pixelBuffer = remember { IntArray(bins * rows) }
    var bitmapTick by remember { mutableStateOf(0L) }

    LaunchedEffect(frame.seq, settings.dbMin, settings.dbMax, settings.colormap) {
        val history = waterfallHistoryProvider()
        val floor = settings.dbMin
        val span = (settings.dbMax - settings.dbMin).coerceAtLeast(10f)
        val baseBg = lut[0]
        pixelBuffer.fill(baseBg)
        val copyRows = history.size.coerceAtMost(rows)
        for (r in 0 until copyRows) {
            val line = history[r]
            val offset = r * bins
            val n = line.size.coerceAtMost(bins)
            for (c in 0 until n) {
                val norm = ((line[c] - floor) / span).coerceIn(0f, 1f)
                val idx = (norm * 255f).roundToInt().coerceIn(0, 255)
                pixelBuffer[offset + c] = lut[idx]
            }
        }
        waterfallBitmap.setPixels(pixelBuffer, 0, bins, 0, 0, bins, rows)
        bitmapTick = frame.seq
    }

    val currentSettings by rememberUpdatedState(settings)
    val currentZoom by rememberUpdatedState(viewZoom)
    val currentFrame by rememberUpdatedState(frame)

    val viewStart = viewZoom.first
    val viewEnd = viewZoom.second
    val totalLowHz = frame.centerHz - frame.sampleRateHz / 2.0
    val viewLowHz = totalLowHz + viewStart * frame.sampleRateHz
    val viewHighHz = totalLowHz + viewEnd * frame.sampleRateHz
    val viewSpanHz = (viewHighHz - viewLowHz).coerceAtLeast(1_000.0)
    val zoomFactor = 1f / (viewEnd - viewStart).coerceAtLeast(0.04f)

    val fieldBg = if (palette.isDark) Color(0xFF101113) else Color(0xFFF0F2F4)
    val labelPaint = remember(palette.textMuted) {
        Paint().apply {
            isAntiAlias = true
            color = palette.textMuted.toArgb()
            textSize = 24f
            typeface = Typeface.MONOSPACE
        }
    }
    val chLabelPaint = remember(palette.accent) {
        Paint().apply {
            isAntiAlias = true
            color = palette.accent.toArgb()
            textSize = 22f
            typeface = Typeface.MONOSPACE
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(BandscopeRadius.panel))
            .background(fieldBg)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.panel))
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { onResetZoom() },
                    onTap = { pos ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val frac = (pos.x / w).coerceIn(0f, 1f)
                        val fLow = (currentFrame.centerHz - currentFrame.sampleRateHz / 2.0) +
                            currentZoom.first * currentFrame.sampleRateHz
                        val fSpan = (currentZoom.second - currentZoom.first) * currentFrame.sampleRateHz
                        val rawHz = fLow + frac * fSpan
                        val snap = currentSettings.gridSnapHz
                        val tuned = if (snap > 0L) {
                            (rawHz / snap).roundToLong() * snap
                        } else {
                            rawHz.roundToLong()
                        }
                        onTuneVfoHz(tuned)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val (s0, e0) = currentZoom
                    val span0 = (e0 - s0).coerceAtLeast(0.04f)
                    if (kotlin.math.abs(zoom - 1f) > 0.01f) {
                        val anchorFrac = (centroid.x / w).coerceIn(0f, 1f)
                        val anchorNorm = s0 + anchorFrac * span0
                        val nextSpan = (span0 / zoom).coerceIn(0.04f, 1f)
                        var ns = anchorNorm - anchorFrac * nextSpan
                        var ne = ns + nextSpan
                        if (ns < 0f) {
                            ns = 0f
                            ne = nextSpan
                        }
                        if (ne > 1f) {
                            ne = 1f
                            ns = (1f - nextSpan).coerceAtLeast(0f)
                        }
                        onSetZoom(ns, ne)
                    } else if (kotlin.math.abs(pan.x) > 1.5f && span0 < 0.999f) {
                        val deltaNorm = -(pan.x / w) * span0
                        val ns = (s0 + deltaNorm).coerceIn(0f, 1f - span0)
                        onSetZoom(ns, ns + span0)
                    } else if (kotlin.math.abs(pan.x) > 1.5f) {
                        val fSpan = currentFrame.sampleRateHz.toDouble()
                        val rawHz = currentSettings.vfoHz + ((pan.x / w) * fSpan).roundToLong()
                        val snap = currentSettings.gridSnapHz
                        val tuned = if (snap > 0L) {
                            (rawHz.toDouble() / snap).roundToLong() * snap
                        } else {
                            rawHz
                        }
                        onTuneVfoHz(tuned)
                    }
                }
            },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Spectrum Analyzer Canvas
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(settings.spectrumSplitRatio.coerceIn(0.28f, 0.72f)),
            ) {
                val w = size.width
                val h = size.height
                val bottomAxisPad = 24f
                val plotH = (h - bottomAxisPad).coerceAtLeast(20f)
                val dbMin = settings.dbMin
                val dbMax = settings.dbMax
                val dbSpan = (dbMax - dbMin).coerceAtLeast(10f)

                // Horizontal dB graticules
                val stepDb = 20f
                var db = kotlin.math.ceil(dbMin / stepDb) * stepDb
                while (db <= dbMax) {
                    val y = plotH * (1f - (db - dbMin) / dbSpan)
                    drawLine(
                        color = palette.gridLine,
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1f,
                    )
                    drawContext.canvas.nativeCanvas.drawText(
                        "${db.toInt()}",
                        8f,
                        (y - 4f).coerceAtLeast(22f),
                        labelPaint,
                    )
                    db += stepDb
                }

                // Vertical MHz graticules
                val ticks = 5
                for (i in 1 until ticks) {
                    val frac = i.toFloat() / ticks
                    val x = w * frac
                    drawLine(
                        color = palette.gridLine,
                        start = Offset(x, 0f),
                        end = Offset(x, plotH),
                        strokeWidth = 1f,
                    )
                    val tickMhz = (viewLowHz + frac * viewSpanHz) / 1_000_000.0
                    val text = "%.3f".format(tickMhz)
                    drawContext.canvas.nativeCanvas.drawText(
                        text,
                        (x - 32f).coerceIn(4f, w - 84f),
                        h - 4f,
                        labelPaint,
                    )
                }

                // JR-D Channel markers overlay
                if (settings.jrPluginEnabled && settings.showJrOverlay) {
                    for (ch in jrSnapshot.channels) {
                        if (ch.frequencyHz < viewLowHz || ch.frequencyHz > viewHighHz) continue
                        val x = ((ch.frequencyHz - viewLowHz) / viewSpanHz).toFloat() * w
                        val isSelected = jrSnapshot.selectedChannel == ch.id
                        val isActiveCall = ch.id in jrSnapshot.activeCalls
                        val markerColor = when {
                            isSelected || isActiveCall -> palette.accent
                            ch.frameLocked || ch.carrierLocked -> palette.positive
                            else -> palette.textMuted.copy(alpha = 0.35f)
                        }
                        drawLine(
                            color = markerColor,
                            start = Offset(x, 0f),
                            end = Offset(x, plotH),
                            strokeWidth = if (isSelected) 2.5f else 1.2f,
                        )
                        if (zoomFactor >= 1.5f || isSelected) {
                            val shortTag = ch.label.substringBefore(" ")
                            drawContext.canvas.nativeCanvas.drawText(
                                shortTag,
                                (x + 3f).coerceAtMost(w - 40f),
                                24f,
                                chLabelPaint,
                            )
                        }
                    }
                }

                // VFO Passband overlay + cursor
                val bw = settings.bandwidthHz.coerceAtLeast(1_000.0)
                val vfoLeftX = (((settings.vfoHz - bw * 0.5) - viewLowHz) / viewSpanHz).toFloat() * w
                val vfoRightX = (((settings.vfoHz + bw * 0.5) - viewLowHz) / viewSpanHz).toFloat() * w
                val vfoCenterX = ((settings.vfoHz - viewLowHz) / viewSpanHz).toFloat() * w
                if (vfoRightX >= 0f && vfoLeftX <= w) {
                    val leftClamped = vfoLeftX.coerceIn(0f, w)
                    val rightClamped = vfoRightX.coerceIn(0f, w)
                    drawRect(
                        color = palette.accent.copy(alpha = 0.14f),
                        topLeft = Offset(leftClamped, 0f),
                        size = Size((rightClamped - leftClamped).coerceAtLeast(2f), plotH),
                    )
                }
                if (vfoCenterX in 0f..w) {
                    drawLine(
                        color = palette.accent,
                        start = Offset(vfoCenterX, 0f),
                        end = Offset(vfoCenterX, plotH),
                        strokeWidth = 2f,
                    )
                }

                // Peak Hold trace
                if (settings.peakHold && frame.peakDb.size == bins) {
                    val peakPath = Path()
                    for (i in 0 until bins) {
                        val x = (i.toFloat() / (bins - 1)) * w
                        val y = (plotH * (1f - (frame.peakDb[i] - dbMin) / dbSpan)).coerceIn(0f, plotH)
                        if (i == 0) peakPath.moveTo(x, y) else peakPath.lineTo(x, y)
                    }
                    drawPath(
                        path = peakPath,
                        color = palette.textMuted.copy(alpha = 0.55f),
                        style = Stroke(width = 1.4f),
                    )
                }

                // Live Spectrum trace + quiet fill
                if (frame.liveDb.size == bins) {
                    val linePath = Path()
                    val fillPath = Path()
                    for (i in 0 until bins) {
                        val x = (i.toFloat() / (bins - 1)) * w
                        val y = (plotH * (1f - (frame.liveDb[i] - dbMin) / dbSpan)).coerceIn(0f, plotH)
                        if (i == 0) {
                            linePath.moveTo(x, y)
                            fillPath.moveTo(x, plotH)
                            fillPath.lineTo(x, y)
                        } else {
                            linePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }
                    fillPath.lineTo(w, plotH)
                    fillPath.close()

                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                palette.accent.copy(alpha = 0.22f),
                                Color.Transparent,
                            ),
                            startY = 0f,
                            endY = plotH,
                        ),
                    )
                    drawPath(
                        path = linePath,
                        color = palette.accent,
                        style = Stroke(width = 2.2f),
                    )
                }

                // Axis divider hairline
                drawLine(
                    color = palette.hairline,
                    start = Offset(0f, plotH),
                    end = Offset(w, plotH),
                    strokeWidth = 1f,
                )
            }

            // Bottom Waterfall Canvas
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight((1f - settings.spectrumSplitRatio.coerceIn(0.28f, 0.72f))),
            ) {
                @Suppress("UNUSED_VARIABLE")
                val trigger = bitmapTick
                drawImage(
                    image = waterfallBitmap.asImageBitmap(),
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bins, rows),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                )

                val w = size.width
                val h = size.height
                val vfoCenterX = ((settings.vfoHz - viewLowHz) / viewSpanHz).toFloat() * w
                if (vfoCenterX in 0f..w) {
                    drawLine(
                        color = palette.accent.copy(alpha = 0.65f),
                        start = Offset(vfoCenterX, 0f),
                        end = Offset(vfoCenterX, h),
                        strokeWidth = 1.5f,
                    )
                }
            }
        }

        // Top-right quiet telemetry & zoom badge
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(BandscopeSpace.s8),
            horizontalArrangement = Arrangement.spacedBy(BandscopeSpace.s8),
        ) {
            val spanKhz = viewSpanHz / 1_000.0
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(BandscopeRadius.keycap))
                    .background(palette.card.copy(alpha = 0.85f))
                    .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                    .padding(horizontal = BandscopeSpace.s8, vertical = 2.dp),
            ) {
                Text(
                    text = if (spanKhz >= 1000.0) {
                        "SPAN ${"%.2f".format(spanKhz / 1000.0)} MHz"
                    } else {
                        "SPAN ${"%.0f".format(spanKhz)} kHz"
                    },
                    style = BandscopeType.metaMono,
                    color = palette.textSecondary,
                )
            }

            if (zoomFactor > 1.05f) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(BandscopeRadius.keycap))
                        .background(palette.raised)
                        .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.keycap))
                        .clickable { onResetZoom() }
                        .padding(horizontal = BandscopeSpace.s8, vertical = 2.dp),
                ) {
                    Text(
                        text = "${"%.1f".format(zoomFactor)}x リセット",
                        style = BandscopeType.metaMono,
                        color = palette.accent,
                    )
                }
            }
        }
    }
}

private fun buildColormapLut(colormap: WaterfallColormap): IntArray {
    val lut = IntArray(256)
    for (i in 0 until 256) {
        val t = i / 255f
        val (r, g, b) = when (colormap) {
            WaterfallColormap.SLATE_AMBER -> {
                when {
                    t < 0.25f -> lerpRgb(t / 0.25f, 16, 18, 22, 24, 48, 62)
                    t < 0.55f -> lerpRgb((t - 0.25f) / 0.30f, 24, 48, 62, 40, 180, 160)
                    t < 0.82f -> lerpRgb((t - 0.55f) / 0.27f, 40, 180, 160, 229, 169, 60)
                    else -> lerpRgb((t - 0.82f) / 0.18f, 229, 169, 60, 248, 244, 232)
                }
            }
            WaterfallColormap.VIRIDIS -> {
                when {
                    t < 0.33f -> lerpRgb(t / 0.33f, 22, 20, 42, 45, 92, 130)
                    t < 0.66f -> lerpRgb((t - 0.33f) / 0.33f, 45, 92, 130, 56, 178, 128)
                    else -> lerpRgb((t - 0.66f) / 0.34f, 56, 178, 128, 244, 228, 72)
                }
            }
            WaterfallColormap.STEEL -> {
                when {
                    t < 0.4f -> lerpRgb(t / 0.4f, 14, 17, 24, 38, 72, 120)
                    t < 0.78f -> lerpRgb((t - 0.4f) / 0.38f, 38, 72, 120, 96, 182, 224)
                    else -> lerpRgb((t - 0.78f) / 0.22f, 96, 182, 224, 242, 246, 250)
                }
            }
            WaterfallColormap.MONOCHROME -> {
                val v = (18 + t * 230).roundToInt().coerceIn(0, 255)
                Triple(v, v, v)
            }
        }
        lut[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    return lut
}

private fun lerpRgb(
    u: Float,
    r0: Int,
    g0: Int,
    b0: Int,
    r1: Int,
    g1: Int,
    b1: Int,
): Triple<Int, Int, Int> {
    val c = u.coerceIn(0f, 1f)
    return Triple(
        (r0 + (r1 - r0) * c).roundToInt().coerceIn(0, 255),
        (g0 + (g1 - g0) * c).roundToInt().coerceIn(0, 255),
        (b0 + (b1 - b0) * c).roundToInt().coerceIn(0, 255),
    )
}
