package com.bandscope.sdr.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bandscope.sdr.settings.ThemeMode

/**
 * Unslop-grounded Design Direction:
 * - Product: Field-ready Android RTL-SDR spectrum analyzer & JR East digital train radio console.
 * - Character: exact, quiet, field-ready.
 * - World: RF bench analyzers and railway dispatch desks (Graphite neutral ramp + single Signal Teal accent).
 * - Moments: (1) Spectrum & Waterfall display with JR-D channel overlay, (2) pi/4-DQPSK Constellation & channel matrix.
 * - Signature: tabular digit-steppable VFO readout linked to hairline passband cursor.
 */
@Immutable
data class BandscopePalette(
    val isDark: Boolean,
    val bg: Color,
    val card: Color,
    val raised: Color,
    val hairline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentInk: Color,
    val primaryActionBg: Color,
    val primaryActionFg: Color,
    val positive: Color,
    val negative: Color,
    val warning: Color,
    val gridLine: Color,
)

val DarkGraphitePalette = BandscopePalette(
    isDark = true,
    bg = Color(0xFF141415),
    card = Color(0xFF19191B),
    raised = Color(0xFF232325),
    hairline = Color(0x14EDEDED), // #EDEDED at 8%
    textPrimary = Color(0xFFEDEDED),
    textSecondary = Color(0xFFA1A1A6),
    textMuted = Color(0xFF85858B),
    accent = Color(0xFF28B4A0),
    accentInk = Color(0xFF0B1F1C),
    primaryActionBg = Color(0xFFEDEDED),
    primaryActionFg = Color(0xFF141415),
    positive = Color(0xFF4CC38A),
    negative = Color(0xFFE5484D),
    warning = Color(0xFFD99B26),
    gridLine = Color(0x1AEDEDED),
)

val LightGraphitePalette = BandscopePalette(
    isDark = false,
    bg = Color(0xFFFAFAFA),
    card = Color(0xFFFFFFFF),
    raised = Color(0xFFF4F4F5),
    hairline = Color(0x14171717), // #171717 at 8%
    textPrimary = Color(0xFF171717),
    textSecondary = Color(0xFF525252),
    textMuted = Color(0xFF737373),
    accent = Color(0xFF0F766E),
    accentInk = Color(0xFFFFFFFF),
    primaryActionBg = Color(0xFF171717),
    primaryActionFg = Color(0xFFFFFFFF),
    positive = Color(0xFF16A34A),
    negative = Color(0xFFDC2626),
    warning = Color(0xFFB45309),
    gridLine = Color(0x1A171717),
)

val LocalBandscopeColors = staticCompositionLocalOf { DarkGraphitePalette }

val BandscopeEasing: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

object BandscopeSpace {
    val s4 = 4.dp
    val s8 = 8.dp
    val s12 = 12.dp
    val s16 = 16.dp
    val s20 = 20.dp
    val s24 = 24.dp
}

object BandscopeRadius {
    val keycap = 4.dp
    val control = 8.dp
    val card = 10.dp
    val panel = 12.dp
}

object BandscopeType {
    val vfoDigits = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 26.sp,
        fontFeatureSettings = "tnum",
    )

    val vfoDigitsCompact = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 22.sp,
        fontFeatureSettings = "tnum",
    )

    val sectionTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )

    val body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )

    val bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )

    val secondary = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )

    val metaMono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
    )

    val meta = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
}

@Composable
fun BandscopeTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val palette = if (useDark) DarkGraphitePalette else LightGraphitePalette

    val m3Scheme = if (useDark) {
        darkColorScheme(
            primary = palette.primaryActionBg,
            onPrimary = palette.primaryActionFg,
            secondary = palette.accent,
            onSecondary = palette.accentInk,
            background = palette.bg,
            onBackground = palette.textPrimary,
            surface = palette.card,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.raised,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.hairline,
            error = palette.negative,
        )
    } else {
        lightColorScheme(
            primary = palette.primaryActionBg,
            onPrimary = palette.primaryActionFg,
            secondary = palette.accent,
            onSecondary = palette.accentInk,
            background = palette.bg,
            onBackground = palette.textPrimary,
            surface = palette.card,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.raised,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.hairline,
            error = palette.negative,
        )
    }

    val m3Typography = Typography(
        bodyLarge = BandscopeType.body,
        bodyMedium = BandscopeType.secondary,
        bodySmall = BandscopeType.meta,
        titleMedium = BandscopeType.sectionTitle,
        labelMedium = BandscopeType.meta,
    )

    CompositionLocalProvider(LocalBandscopeColors provides palette) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = m3Typography,
            content = content,
        )
    }
}
