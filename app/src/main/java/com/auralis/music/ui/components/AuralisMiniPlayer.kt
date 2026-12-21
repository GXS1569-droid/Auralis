package com.auralis.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.playback.PlaybackUiState
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

/**
 * Compact, persistent glass mini-player synchronized with the active Media3 session.
 * Renders nothing when there is no active track.
 */
@Composable
fun AuralisMiniPlayer(
    playbackState: PlaybackUiState,
    onOpenPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentTrack = playbackState.currentTrack ?: return
    val palette = AuralisPalette.current
    val progress = playbackState.progressFraction.coerceIn(0f, 1f)
    val percent = (progress * 100f).toInt()

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        AuralisGlassPanel(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .semantics {
                    contentDescription = "Now playing: ${currentTrack.title} by ${currentTrack.artist}. Open player."
                    stateDescription = if (playbackState.isPlaying) "Playing, $percent percent" else "Paused, $percent percent"
                },
            cornerRadius = 18.dp,
            tier = AuralisGlassTier.Primary,
            accentBorder = true,
            onClick = onOpenPlayer,
            contentPadding = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AuralisArtworkThumbnail(
                    artworkUri = currentTrack.artworkUri,
                    contentDescription = null,
                    size = 44.dp,
                    cornerRadius = 11.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = currentTrack.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = AuralisColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = currentTrack.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = AuralisColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(palette.accent, palette.secondary)
                            )
                        )
                        .border(0.8.dp, AuralisColors.GlassHighlight, CircleShape)
                        .clickable(role = Role.Button, onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) AuralisIcons.Pause else AuralisIcons.Play,
                        contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                        tint = palette.onAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(2.dp))
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(
                            enabled = playbackState.canSkipNext,
                            role = Role.Button,
                            onClick = onSkipNext
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AuralisIcons.SkipNext,
                        contentDescription = "Next track",
                        tint = if (playbackState.canSkipNext) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .padding(horizontal = 12.dp)
            ) {
                val y = size.height / 2f
                drawLine(
                    color = AuralisColors.GlassBorderSubtle,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = size.height,
                    cap = StrokeCap.Round
                )
                if (progress > 0f) {
                    val activeEnd = (size.width * progress).coerceIn(0f, size.width)
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(palette.accent, palette.secondary)
                        ),
                        start = Offset(0f, y),
                        end = Offset(activeEnd, y),
                        strokeWidth = size.height,
                        cap = StrokeCap.Round
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}
