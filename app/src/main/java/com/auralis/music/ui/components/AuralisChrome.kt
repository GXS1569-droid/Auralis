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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.theme.AuralisColors

@Composable
fun AuralisBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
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
                    colors = listOf(Color(0x1C30D5FF), Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.08f),
                    radius = size.maxDimension * 0.52f
                ),
                center = Offset(size.width * 0.14f, size.height * 0.08f),
                radius = size.maxDimension * 0.52f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x1A8E5CFF), Color.Transparent),
                    center = Offset(size.width * 0.9f, size.height * 0.24f),
                    radius = size.maxDimension * 0.48f
                ),
                center = Offset(size.width * 0.9f, size.height * 0.24f),
                radius = size.maxDimension * 0.48f
            )
        }
        content()
    }
}

@Composable
fun AuralisGlassPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    borderColor: Color = AuralisColors.GlassBorder,
    backgroundColor: Color = AuralisColors.GlassSurface,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val baseModifier = modifier
        .clip(shape)
        .background(backgroundColor)
        .border(width = 1.dp, color = borderColor, shape = shape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(contentPadding)

    Column(modifier = baseModifier, content = content)
}

@Composable
fun AuralisSectionHeader(
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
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
                color = AuralisColors.Cyan,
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
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(Color(0xFF060A18))
            .border(1.dp, AuralisColors.GlassBorder, shape),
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
                    colors = listOf(AuralisColors.Cyan, AuralisColors.Violet)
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
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(AuralisColors.GlassSurfaceStrong)
            .navigationBarsPadding()
    ) {
        HorizontalDivider(thickness = 1.dp, color = AuralisColors.GlassBorderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AuralisDestination.entries.forEach { destination ->
                val selected = destination == current
                val icon = destinationIcon(destination)
                val accentColor = if (selected) AuralisColors.Cyan else AuralisColors.TextMuted

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp)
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
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            AuralisColors.CyanMuted,
                                            AuralisColors.VioletMuted
                                        )
                                    )
                                )
                                .border(
                                    width = 1.dp,
                                    color = Color(0x4030D5FF),
                                    shape = RoundedCornerShape(12.dp)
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
                        Spacer(modifier = Modifier.height(3.dp))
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
