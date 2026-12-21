package com.auralis.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.AuralisNavigationLayout
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

/**
 * Visual elevation hierarchy for translucent glass containers so primary hero cards,
 * standard content panels, and quiet supporting surfaces remain visually distinct.
 */
enum class AuralisGlassTier {
    Primary,
    Secondary,
    Subtle
}

@Composable
fun AuralisBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val palette = AuralisPalette.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AuralisColors.Background)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0A1024),
                        AuralisColors.Background,
                        AuralisColors.BackgroundDeep
                    )
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.ambientPrimary, Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.08f),
                    radius = size.maxDimension * 0.54f
                ),
                center = Offset(size.width * 0.14f, size.height * 0.08f),
                radius = size.maxDimension * 0.54f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.ambientSecondary, Color.Transparent),
                    center = Offset(size.width * 0.90f, size.height * 0.24f),
                    radius = size.maxDimension * 0.50f
                ),
                center = Offset(size.width * 0.90f, size.height * 0.24f),
                radius = size.maxDimension * 0.50f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.ambientPrimary.copy(alpha = palette.ambientPrimary.alpha * 0.45f), Color.Transparent),
                    center = Offset(size.width * 0.50f, size.height * 0.96f),
                    radius = size.maxDimension * 0.45f
                ),
                center = Offset(size.width * 0.50f, size.height * 0.96f),
                radius = size.maxDimension * 0.45f
            )
        }
        content()
    }
}

@Composable
fun AuralisGlassPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    borderColor: Color? = null,
    backgroundColor: Color? = null,
    tier: AuralisGlassTier = AuralisGlassTier.Secondary,
    accentBorder: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = AuralisPalette.current
    val shape = RoundedCornerShape(cornerRadius)

    val surfaceBrush = when {
        backgroundColor != null -> Brush.verticalGradient(
            colors = listOf(backgroundColor, backgroundColor)
        )
        tier == AuralisGlassTier.Primary -> Brush.verticalGradient(
            colors = listOf(
                AuralisColors.GlassSurfaceStrong,
                Color(0xC8090F20)
            )
        )
        tier == AuralisGlassTier.Subtle -> Brush.verticalGradient(
            colors = listOf(
                AuralisColors.GlassSurfaceSubtle,
                Color(0x66080D1B)
            )
        )
        else -> Brush.verticalGradient(
            colors = listOf(
                AuralisColors.GlassSurface,
                Color(0x9E090E1E)
            )
        )
    }

    val topTintAlpha = when (tier) {
        AuralisGlassTier.Primary -> palette.surfaceTint.alpha * 1.45f
        AuralisGlassTier.Secondary -> palette.surfaceTint.alpha * 0.85f
        AuralisGlassTier.Subtle -> 0f
    }

    val resolvedBorderBrush = when {
        borderColor != null -> Brush.verticalGradient(
            colors = listOf(
                borderColor,
                borderColor.copy(alpha = (borderColor.alpha * 0.65f).coerceAtLeast(0.18f))
            )
        )
        accentBorder -> Brush.verticalGradient(
            colors = listOf(
                palette.borderHighlight,
                AuralisColors.GlassBorderSubtle
            )
        )
        tier == AuralisGlassTier.Primary -> Brush.verticalGradient(
            colors = listOf(
                AuralisColors.GlassHighlight,
                AuralisColors.GlassBorder,
                AuralisColors.GlassBorderSubtle
            )
        )
        tier == AuralisGlassTier.Subtle -> Brush.verticalGradient(
            colors = listOf(
                AuralisColors.GlassBorderSubtle,
                Color(0x80151E35)
            )
        )
        else -> Brush.verticalGradient(
            colors = listOf(
                Color(0x16F2F6FF),
                AuralisColors.GlassBorderSubtle
            )
        )
    }

    val containerModifier = modifier
        .clip(shape)
        .background(surfaceBrush)
        .let { current ->
            if (topTintAlpha > 0f) {
                current.background(
                    Brush.verticalGradient(
                        colors = listOf(
                            palette.accent.copy(alpha = topTintAlpha),
                            Color.Transparent
                        )
                    )
                )
            } else {
                current
            }
        }
        .border(width = 0.9.dp, brush = resolvedBorderBrush, shape = shape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(contentPadding)

    Column(modifier = containerModifier, content = content)
}

@Composable
fun AuralisSectionHeader(
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AuralisColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = AuralisColors.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (actionLabel != null && onActionClick != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onActionClick)
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
fun AuralisScreenHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = AuralisColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AuralisColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun AuralisBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp
) {
    val palette = AuralisPalette.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(Color(0xFF060A18))
            .border(
                width = 0.9.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(AuralisColors.GlassHighlight, AuralisColors.GlassBorder)
                ),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size * 0.68f)) {
            val w = this.size.width
            val h = this.size.height
            val path = Path().apply {
                moveTo(w * 0.08f, h * 0.88f)
                lineTo(w * 0.48f, h * 0.14f)
                lineTo(w * 0.92f, h * 0.88f)
                moveTo(w * 0.56f, h * 0.82f)
                lineTo(w * 0.56f, h * 0.48f)
                lineTo(w * 0.72f, h * 0.56f)
            }
            drawPath(
                path = path,
                brush = Brush.linearGradient(
                    colors = listOf(palette.accent, palette.secondary)
                ),
                style = Stroke(
                    width = w * 0.13f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}

@Composable
fun AuralisBottomBar(
    current: AuralisDestination,
    onSelect: (AuralisDestination) -> Unit,
    modifier: Modifier = Modifier,
    availableWidthDp: Int = 400
) {
    val palette = AuralisPalette.current
    val isVeryCompact = AuralisNavigationLayout.isVeryCompact(availableWidthDp)
    val horizontalPadding = AuralisNavigationLayout.horizontalBarPaddingDp(availableWidthDp).dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xCC0A1020),
                        AuralisColors.GlassSurfaceStrong
                    )
                )
            )
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(
                thickness = 0.8.dp,
                color = AuralisColors.GlassHighlight.copy(alpha = 0.10f)
            )
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp)
                        .height(if (isVeryCompact) 60.dp else 64.dp)
                        .padding(horizontal = horizontalPadding),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AuralisDestination.entries.forEach { destination ->
                        val selected = destination == current
                        val icon = destinationIcon(destination)
                        val accentColor = if (selected) palette.accent else AuralisColors.TextMuted

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(if (isVeryCompact) 52.dp else 56.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .semantics { contentDescription = destination.title }
                                .selectable(
                                    selected = selected,
                                    onClick = { onSelect(destination) },
                                    role = Role.Tab
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) {
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .padding(
                                            horizontal = if (isVeryCompact) 2.dp else 4.dp,
                                            vertical = 4.dp
                                        )
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    palette.accentMuted,
                                                    palette.secondaryMuted
                                                )
                                            )
                                        )
                                        .border(
                                            width = 0.9.dp,
                                            brush = Brush.verticalGradient(
                                                colors = listOf(
                                                    palette.borderHighlight,
                                                    palette.secondary.copy(alpha = 0.22f)
                                                )
                                            ),
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                )
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(horizontal = 1.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(if (isVeryCompact) 19.dp else 21.dp)
                                )
                                Spacer(modifier = Modifier.height(if (isVeryCompact) 2.dp else 3.dp))
                                Text(
                                    text = destination.navLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = if (isVeryCompact) 9.sp else 10.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (selected) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Glass side navigation rail used on expanded displays (tablets / large landscape screens)
 * to preserve all six destinations without stretching a phone bottom bar too wide.
 */
@Composable
fun AuralisNavigationRail(
    current: AuralisDestination,
    onSelect: (AuralisDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    Row(
        modifier = modifier
            .fillMaxHeight()
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        AuralisColors.GlassSurfaceStrong,
                        Color(0xC2090F20)
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .width(84.dp)
                .fillMaxHeight()
                .padding(vertical = 18.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AuralisBrandMark(size = 36.dp)
            Spacer(modifier = Modifier.height(10.dp))
            AuralisDestination.entries.forEach { destination ->
                val selected = destination == current
                val icon = destinationIcon(destination)
                val accentColor = if (selected) palette.accent else AuralisColors.TextMuted

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .semantics { contentDescription = destination.title }
                        .selectable(
                            selected = selected,
                            onClick = { onSelect(destination) },
                            role = Role.Tab
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            palette.accentMuted,
                                            palette.secondaryMuted
                                        )
                                    )
                                )
                                .border(
                                    width = 0.9.dp,
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            palette.borderHighlight,
                                            palette.secondary.copy(alpha = 0.22f)
                                        )
                                    ),
                                    shape = RoundedCornerShape(14.dp)
                                )
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(21.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = destination.navLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .width(0.8.dp)
                .fillMaxHeight()
                .background(AuralisColors.GlassHighlight.copy(alpha = 0.10f))
        )
    }
}

private fun destinationIcon(destination: AuralisDestination): ImageVector = when (destination) {
    AuralisDestination.Home -> AuralisIcons.Home
    AuralisDestination.Library -> AuralisIcons.Library
    AuralisDestination.Player -> AuralisIcons.Player
    AuralisDestination.Equalizer -> AuralisIcons.Equalizer
    AuralisDestination.AudioLab -> AuralisIcons.AudioLab
    AuralisDestination.Settings -> AuralisIcons.Settings
}
