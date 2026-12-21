package com.auralis.music.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object AuralisColors {
    val Background = Color(0xFF050711)
    val BackgroundDeep = Color(0xFF02040B)
    val Surface = Color(0xFF0B1020)
    val SurfaceElevated = Color(0xFF10172B)
    val GlassSurface = Color(0xAD0E1529)
    val GlassSurfaceStrong = Color(0xD90D1428)
    val GlassSurfaceSubtle = Color(0x7A0B1122)
    val GlassBorder = Color(0xFF23304F)
    val GlassBorderSubtle = Color(0xFF161F38)
    val GlassHighlight = Color(0x1CF2F6FF)

    val Cyan = Color(0xFF30D5FF)
    val CyanMuted = Color(0x2630D5FF)
    val Violet = Color(0xFF8E5CFF)
    val VioletMuted = Color(0x268E5CFF)

    val TextPrimary = Color(0xFFF2F6FF)
    val TextSecondary = Color(0xFF9AA8C7)
    val TextMuted = Color(0xFF707FA1)
}

@Immutable
data class AuralisAccentPalette(
    val accent: Color,
    val accentMuted: Color,
    val secondary: Color,
    val secondaryMuted: Color,
    val ambientPrimary: Color,
    val ambientSecondary: Color,
    val surfaceTint: Color,
    val borderHighlight: Color,
    val onAccent: Color,
    val isDefault: Boolean
) {
    companion object {
        val Default: AuralisAccentPalette = AuralisAccentPalette(
            accent = AuralisColors.Cyan,
            accentMuted = AuralisColors.CyanMuted,
            secondary = AuralisColors.Violet,
            secondaryMuted = AuralisColors.VioletMuted,
            ambientPrimary = Color(AdaptiveColorTokens.Default.ambientPrimaryArgb),
            ambientSecondary = Color(AdaptiveColorTokens.Default.ambientSecondaryArgb),
            surfaceTint = Color(AdaptiveColorTokens.Default.surfaceTintArgb),
            borderHighlight = Color(AdaptiveColorTokens.Default.borderHighlightArgb),
            onAccent = Color(AdaptiveColorTokens.Default.onAccentArgb),
            isDefault = true
        )
    }
}

private val LocalAuralisPalette = compositionLocalOf { AuralisAccentPalette.Default }

object AuralisPalette {
    val current: AuralisAccentPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalAuralisPalette.current
}

private val AuralisTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
        color = AuralisColors.TextPrimary
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
        color = AuralisColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp,
        color = AuralisColors.TextPrimary
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
        color = AuralisColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
        color = AuralisColors.TextSecondary
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp,
        color = AuralisColors.TextMuted
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        color = AuralisColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.1.sp,
        color = AuralisColors.TextMuted
    )
)

private val AuralisShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

private const val THEME_TRANSITION_MS = 420

@Composable
fun AuralisTheme(
    adaptiveTokens: AdaptiveColorTokens = AdaptiveColorTokens.Default,
    content: @Composable () -> Unit
) {
    val transitionSpec = remember { tween<Color>(durationMillis = THEME_TRANSITION_MS) }

    val accent by animateColorAsState(
        targetValue = Color(adaptiveTokens.accentArgb),
        animationSpec = transitionSpec,
        label = "auralis_accent"
    )
    val secondary by animateColorAsState(
        targetValue = Color(adaptiveTokens.secondaryArgb),
        animationSpec = transitionSpec,
        label = "auralis_secondary"
    )
    val ambientPrimary by animateColorAsState(
        targetValue = Color(adaptiveTokens.ambientPrimaryArgb),
        animationSpec = transitionSpec,
        label = "auralis_ambient_primary"
    )
    val ambientSecondary by animateColorAsState(
        targetValue = Color(adaptiveTokens.ambientSecondaryArgb),
        animationSpec = transitionSpec,
        label = "auralis_ambient_secondary"
    )
    val surfaceTint by animateColorAsState(
        targetValue = Color(adaptiveTokens.surfaceTintArgb),
        animationSpec = transitionSpec,
        label = "auralis_surface_tint"
    )
    val borderHighlight by animateColorAsState(
        targetValue = Color(adaptiveTokens.borderHighlightArgb),
        animationSpec = transitionSpec,
        label = "auralis_border_highlight"
    )
    val onAccent by animateColorAsState(
        targetValue = Color(adaptiveTokens.onAccentArgb),
        animationSpec = transitionSpec,
        label = "auralis_on_accent"
    )

    val palette = remember(
        accent,
        secondary,
        ambientPrimary,
        ambientSecondary,
        surfaceTint,
        borderHighlight,
        onAccent,
        adaptiveTokens.isDefault
    ) {
        AuralisAccentPalette(
            accent = accent,
            accentMuted = accent.copy(alpha = 0.15f),
            secondary = secondary,
            secondaryMuted = secondary.copy(alpha = 0.15f),
            ambientPrimary = ambientPrimary,
            ambientSecondary = ambientSecondary,
            surfaceTint = surfaceTint,
            borderHighlight = borderHighlight,
            onAccent = onAccent,
            isDefault = adaptiveTokens.isDefault
        )
    }

    val colorScheme = remember(accent, secondary, onAccent) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.16f),
            onPrimaryContainer = AuralisColors.TextPrimary,
            secondary = secondary,
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = secondary.copy(alpha = 0.16f),
            onSecondaryContainer = AuralisColors.TextPrimary,
            background = AuralisColors.Background,
            onBackground = AuralisColors.TextPrimary,
            surface = AuralisColors.Surface,
            onSurface = AuralisColors.TextPrimary,
            surfaceVariant = AuralisColors.SurfaceElevated,
            onSurfaceVariant = AuralisColors.TextSecondary,
            outline = AuralisColors.GlassBorder,
            outlineVariant = AuralisColors.GlassBorderSubtle
        )
    }

    CompositionLocalProvider(LocalAuralisPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AuralisTypography,
            shapes = AuralisShapes,
            content = content
        )
    }
}
