package com.auralis.music.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisIcons
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.theme.AuralisColors

@Composable
fun PlayerScreen(
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AuralisScreenHeader(
            title = "Player",
            subtitle = "Standby — no active media session"
        )

        Spacer(modifier = Modifier.height(28.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .widthIn(max = 320.dp)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(28.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF0F1933),
                            Color(0xFF100E26),
                            Color(0xFF070B18)
                        )
                    )
                )
                .border(1.dp, AuralisColors.GlassBorder, RoundedCornerShape(28.dp)),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x2830D5FF), Color.Transparent),
                        center = Offset(size.width * 0.3f, size.height * 0.25f),
                        radius = size.minDimension * 0.65f
                    ),
                    center = Offset(size.width * 0.3f, size.height * 0.25f),
                    radius = size.minDimension * 0.65f
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x248E5CFF), Color.Transparent),
                        center = Offset(size.width * 0.72f, size.height * 0.74f),
                        radius = size.minDimension * 0.65f
                    ),
                    center = Offset(size.width * 0.72f, size.height * 0.74f),
                    radius = size.minDimension * 0.65f
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(AuralisColors.SurfaceElevated.copy(alpha = 0.75f))
                        .border(1.dp, AuralisColors.GlassBorder, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AuralisIcons.MusicNote,
                        contentDescription = "Album artwork placeholder",
                        tint = AuralisColors.Cyan,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Artwork placeholder",
                    style = MaterialTheme.typography.bodySmall,
                    color = AuralisColors.TextMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = "Nothing playing",
            style = MaterialTheme.typography.headlineSmall,
            color = AuralisColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "No track or artist selected",
            style = MaterialTheme.typography.bodyMedium,
            color = AuralisColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(28.dp))

        Column(modifier = Modifier.fillMaxWidth()) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp)
                    .semantics { contentDescription = "Playback progress placeholder at zero" }
            ) {
                val centerY = size.height / 2f
                drawLine(
                    color = AuralisColors.GlassBorder,
                    start = Offset(0f, centerY),
                    end = Offset(size.width, centerY),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = AuralisColors.TextMuted,
                    radius = 6.dp.toPx(),
                    center = Offset(6.dp.toPx(), centerY)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "0:00",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
                Text(
                    text = "--:--",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            StandbyTransportIcon(AuralisIcons.Shuffle, "Shuffle unavailable")
            StandbyTransportIcon(AuralisIcons.SkipPrevious, "Previous track unavailable")
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                AuralisColors.Cyan.copy(alpha = 0.28f),
                                AuralisColors.Violet.copy(alpha = 0.28f)
                            )
                        )
                    )
                    .border(1.dp, AuralisColors.GlassBorder, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.Play,
                    contentDescription = "Play control preview (inactive)",
                    tint = AuralisColors.TextSecondary,
                    modifier = Modifier.size(28.dp)
                )
            }
            StandbyTransportIcon(AuralisIcons.SkipNext, "Next track unavailable")
            StandbyTransportIcon(AuralisIcons.Repeat, "Repeat unavailable")
        }

        Spacer(modifier = Modifier.height(28.dp))

        AuralisGlassPanel(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            borderColor = AuralisColors.GlassBorderSubtle,
            contentPadding = 14.dp
        ) {
            Text(
                text = "Playback controls are preview-only until the AndroidX Media3 playback service is connected.",
                style = MaterialTheme.typography.bodySmall,
                color = AuralisColors.TextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun StandbyTransportIcon(
    icon: ImageVector,
    description: String
) {
    Box(
        modifier = Modifier.size(44.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = AuralisColors.TextMuted,
            modifier = Modifier.size(22.dp)
        )
    }
}
