package com.auralis.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.components.AuralisBrandMark
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisIcons
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

@Composable
fun HomeScreen(
    onOpenLibraryCategory: (LibraryCategory) -> Unit,
    onNavigate: (AuralisDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AuralisBrandMark(size = 38.dp)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AURALIS",
                        style = MaterialTheme.typography.headlineSmall,
                        color = AuralisColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Native Android music player",
                        style = MaterialTheme.typography.bodySmall,
                        color = AuralisColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        item {
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 24.dp,
                tier = AuralisGlassTier.Primary,
                accentBorder = true,
                contentPadding = 20.dp
            ) {
                Text(
                    text = "Quiet studio foundation",
                    style = MaterialTheme.typography.titleMedium,
                    color = AuralisColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Local MediaStore discovery, Media3 playback, and session persistence are connected. Browse your Library to start listening.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AuralisColors.TextSecondary
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickActionStrip(
                        label = "Open Library",
                        accent = palette.accent,
                        onClick = { onNavigate(AuralisDestination.Library) },
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionStrip(
                        label = "Open Player",
                        accent = palette.secondary,
                        onClick = { onNavigate(AuralisDestination.Player) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Recently played",
                    subtitle = "Tracks you listen to will appear here"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    tier = AuralisGlassTier.Secondary,
                    contentPadding = 20.dp
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(AuralisColors.SurfaceElevated)
                                .border(1.dp, AuralisColors.GlassBorder, RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AuralisIcons.MusicNote,
                                contentDescription = null,
                                tint = AuralisColors.TextMuted,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "No recent listening history",
                                style = MaterialTheme.typography.titleSmall,
                                color = AuralisColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Start a track from your Library to build your listening session.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AuralisColors.TextMuted
                            )
                        }
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Library quick access",
                    actionLabel = "View all",
                    onActionClick = { onNavigate(AuralisDestination.Library) }
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LibraryQuickCard(
                            title = "Songs",
                            detail = "All indexed tracks",
                            icon = AuralisIcons.MusicNote,
                            accent = palette.accent,
                            onClick = { onOpenLibraryCategory(LibraryCategory.Songs) },
                            modifier = Modifier.weight(1f)
                        )
                        LibraryQuickCard(
                            title = "Albums",
                            detail = "Organized releases",
                            icon = AuralisIcons.Album,
                            accent = palette.secondary,
                            onClick = { onOpenLibraryCategory(LibraryCategory.Albums) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LibraryQuickCard(
                            title = "Artists",
                            detail = "Browse creators",
                            icon = AuralisIcons.Artist,
                            accent = palette.secondary,
                            onClick = { onOpenLibraryCategory(LibraryCategory.Artists) },
                            modifier = Modifier.weight(1f)
                        )
                        LibraryQuickCard(
                            title = "Playlists",
                            detail = "Saved collections",
                            icon = AuralisIcons.Playlist,
                            accent = palette.accent,
                            onClick = { onOpenLibraryCategory(LibraryCategory.Playlists) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Featured music",
                    subtitle = "Highlights will populate when media sources are connected"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                    tier = AuralisGlassTier.Subtle,
                    contentPadding = 0.dp
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(128.dp)
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        palette.ambientPrimary.copy(alpha = 0.16f),
                                        palette.ambientSecondary.copy(alpha = 0.14f),
                                        Color(0xFF090E1D)
                                    )
                                )
                            )
                            .padding(20.dp),
                        contentAlignment = Alignment.BottomStart
                    ) {
                        Column {
                            Text(
                                text = "Curated showcase unavailable",
                                style = MaterialTheme.typography.titleMedium,
                                color = AuralisColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "AURALIS does not display placeholder tracks as playable media.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AuralisColors.TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionStrip(
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = AuralisColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LibraryQuickCard(
    title: String,
    detail: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AuralisGlassPanel(
        modifier = modifier,
        cornerRadius = 18.dp,
        tier = AuralisGlassTier.Secondary,
        onClick = onClick,
        contentPadding = 16.dp
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = AuralisColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = AuralisColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
