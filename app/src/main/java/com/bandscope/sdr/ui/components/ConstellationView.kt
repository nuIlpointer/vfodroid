package com.bandscope.sdr.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bandscope.sdr.ui.theme.BandscopeRadius
import com.bandscope.sdr.ui.theme.BandscopeSpace
import com.bandscope.sdr.ui.theme.BandscopeType
import com.bandscope.sdr.ui.theme.LocalBandscopeColors

@Composable
fun ConstellationView(
    points: List<List<Float>>,
    evmPercent: Double,
    sizeDp: Dp = 112.dp,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBandscopeColors.current
    Box(
        modifier = modifier
            .size(sizeDp)
            .clip(RoundedCornerShape(BandscopeRadius.card))
            .background(palette.card)
            .border(1.dp, palette.hairline, RoundedCornerShape(BandscopeRadius.card)),
    ) {
        Canvas(modifier = Modifier.matchParentSize().padding(BandscopeSpace.s8)) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val scale = w.coerceAtMost(h) * 0.34f

            // Hairline axes and unit circle
            drawLine(palette.gridLine, Offset(0f, cy), Offset(w, cy), strokeWidth = 1f)
            drawLine(palette.gridLine, Offset(cx, 0f), Offset(cx, h), strokeWidth = 1f)
            drawCircle(
                color = palette.gridLine,
                radius = scale,
                center = Offset(cx, cy),
                style = Stroke(width = 1f),
            )

            // Ideal pi/4-DQPSK diagonal target crosshairs (+-0.707, +-0.707)
            val d = 0.7071f * scale
            val arm = 4f
            for (sx in listOf(-1f, 1f)) {
                for (sy in listOf(-1f, 1f)) {
                    val tx = cx + sx * d
                    val ty = cy - sy * d
                    drawLine(
                        palette.textMuted.copy(alpha = 0.55f),
                        Offset(tx - arm, ty),
                        Offset(tx + arm, ty),
                        strokeWidth = 1.2f,
                    )
                    drawLine(
                        palette.textMuted.copy(alpha = 0.55f),
                        Offset(tx, ty - arm),
                        Offset(tx, ty + arm),
                        strokeWidth = 1.2f,
                    )
                }
            }

            // Received scatter points
            for (pt in points) {
                if (pt.size < 2) continue
                val px = (cx + pt[0] * scale).coerceIn(0f, w)
                val py = (cy - pt[1] * scale).coerceIn(0f, h)
                drawCircle(
                    color = palette.accent.copy(alpha = 0.85f),
                    radius = 2.2f,
                    center = Offset(px, py),
                )
            }
        }

        Text(
            text = if (points.isEmpty()) "EVM --" else "EVM ${"%.1f".format(evmPercent)}%",
            style = BandscopeType.metaMono,
            color = palette.textMuted,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(BandscopeSpace.s4),
        )
    }
}
