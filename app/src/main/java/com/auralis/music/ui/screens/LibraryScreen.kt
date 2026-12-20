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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.data.library.AlbumSummary
import com.auralis.music.data.library.ArtistSummary
import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.AudioTrack
import com.auralis.music.data.library.LibraryUiState
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisIcons
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.theme.AuralisColors

@Composable
fun LibraryScreen(
    selectedCategory: LibraryCategory,
    onSelectCategory: (LibraryCategory) -> Unit,
    libraryState: LibraryUiState,
    currentTrackId: String?,
    onTrackClick: (List<AudioTrack>, AudioTrack) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            AuralisScreenHeader(
                title = "Library",
                subtitle = "Local audio files from this device"
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AuralisColors.Surface)
                    .border(1.dp, AuralisColors.GlassBorderSubtle, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LibraryCategory.entries.forEach { category ->
                    val selected = category == selectedCategory
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) AuralisColors.SurfaceElevated else Color.Transparent
                            )
                            .border(
                                width = if (selected) 1.dp else 0.dp,
                                color = if (selected) Color(0x4030D5FF) else Color.Transparent,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .selectable(
                                selected = selected,
                                onClick = { onSelectCategory(category) },
                                role = Role.Tab
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelMedium.copy(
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

        when {
            selectedCategory == LibraryCategory.Playlists -> {
                item {
                    LibraryMessageCard(
                        icon = AuralisIcons.Playlist,
                        title = "No playlists created",
                        message = "Custom playlists and smart listening queues will be organized here in a future update.",
                        caption = "0 playlists"
                    )
                }
            }

            libraryState is LibraryUiState.PermissionRequired -> {
                item {
                    LibraryMessageCard(
                        icon = AuralisIcons.MusicNote,
                        title = "Allow local audio access",
                        message = "AURALIS reads music metadata stored on this device via Android MediaStore so your songs, albums, and artists appear here.",
                        actionLabel = "Allow audio access",
                        onAction = onRequestPermission
                    )
                }
            }

            libraryState is LibraryUiState.PermissionDenied -> {
                item {
                    if (libraryState.permanentlyDenied) {
                        LibraryMessageCard(
                            icon = AuralisIcons.MusicNote,
                            title = "Audio access turned off",
                            message = "Permission was denied permanently. Enable audio access in Android app settings to scan local music files.",
                            actionLabel = "Open app settings",
                            onAction = onOpenAppSettings
                        )
                    } else {
                        LibraryMessageCard(
                            icon = AuralisIcons.MusicNote,
                            title = "Audio access denied",
                            message = "Without audio permission, AURALIS cannot discover local songs, albums, or artists on this device.",
                            actionLabel = "Try again",
                            onAction = onRequestPermission
                        )
                    }
                }
            }

            libraryState is LibraryUiState.Loading -> {
                item {
                    AuralisGlassPanel(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 22.dp,
                        contentPadding = 28.dp
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(
                                color = AuralisColors.Cyan,
                                trackColor = AuralisColors.GlassBorder,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Scanning local audio library",
                                style = MaterialTheme.typography.titleSmall,
                                color = AuralisColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Reading track metadata from MediaStore.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AuralisColors.TextMuted
                            )
                        }
                    }
                }
            }

            libraryState is LibraryUiState.Error -> {
                item {
                    LibraryMessageCard(
                        icon = AuralisIcons.MusicNote,
                        title = "Could not load library",
                        message = libraryState.message,
                        actionLabel = "Retry scan",
                        onAction = onRefresh
                    )
                }
            }

            libraryState is LibraryUiState.Content -> {
                val summaryText = when (selectedCategory) {
                    LibraryCategory.Songs -> pluralLabel(libraryState.tracks.size, "track", "tracks")
                    LibraryCategory.Albums -> pluralLabel(libraryState.albums.size, "album", "albums")
                    LibraryCategory.Artists -> pluralLabel(libraryState.artists.size, "artist", "artists")
                    LibraryCategory.Playlists -> "0 playlists"
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFeatureSettings = "tnum"
                            ),
                            color = AuralisColors.TextSecondary
                        )
                        Text(
                            text = "Refresh",
                            style = MaterialTheme.typography.labelMedium,
                            color = AuralisColors.Cyan,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button, onClick = onRefresh)
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                        )
                    }
                }

                when (selectedCategory) {
                    LibraryCategory.Songs -> {
                        if (libraryState.tracks.isEmpty()) {
                            item {
                                LibraryMessageCard(
                                    icon = AuralisIcons.MusicNote,
                                    title = "No songs in your library",
                                    message = "No local audio files were found via MediaStore. Add music files to this device and tap Refresh.",
                                    caption = "0 items indexed",
                                    actionLabel = "Refresh",
                                    onAction = onRefresh
                                )
                            }
                        } else {
                            items(
                                items = libraryState.tracks,
                                key = { track -> track.id }
                            ) { track ->
                                TrackRowCard(
                                    track = track,
                                    isCurrentTrack = currentTrackId == track.id.toString(),
                                    onClick = { onTrackClick(libraryState.tracks, track) }
                                )
                            }
                        }
                    }

                    LibraryCategory.Albums -> {
                        if (libraryState.albums.isEmpty()) {
                            item {
                                LibraryMessageCard(
                                    icon = AuralisIcons.Album,
                                    title = "No albums available",
                                    message = "Albums grouped by metadata will appear once local audio files are indexed.",
                                    caption = "0 items indexed",
                                    actionLabel = "Refresh",
                                    onAction = onRefresh
                                )
                            }
                        } else {
                            items(
                                items = libraryState.albums,
                                key = { album -> "${album.albumId}_${album.title}_${album.artist}" }
                            ) { album ->
                                AlbumRowCard(album = album)
                            }
                        }
                    }

                    LibraryCategory.Artists -> {
                        if (libraryState.artists.isEmpty()) {
                            item {
                                LibraryMessageCard(
                                    icon = AuralisIcons.Artist,
                                    title = "No artists found",
                                    message = "Artists extracted from local audio metadata will appear once music files are indexed.",
                                    caption = "0 items indexed",
                                    actionLabel = "Refresh",
                                    onAction = onRefresh
                                )
                            }
                        } else {
                            items(
                                items = libraryState.artists,
                                key = { artist -> artist.name }
                            ) { artist ->
                                ArtistRowCard(artist = artist)
                            }
                        }
                    }

                    LibraryCategory.Playlists -> Unit
                }
            }
        }
    }
}

@Composable
private fun TrackRowCard(
    track: AudioTrack,
    isCurrentTrack: Boolean,
    onClick: () -> Unit
) {
    AuralisGlassPanel(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                if (isCurrentTrack) {
                    stateDescription = "Currently playing"
                }
            },
        cornerRadius = 16.dp,
        borderColor = if (isCurrentTrack) Color(0x6630D5FF) else AuralisColors.GlassBorderSubtle,
        backgroundColor = if (isCurrentTrack) AuralisColors.SurfaceElevated else AuralisColors.GlassSurface,
        onClick = onClick,
        contentPadding = 12.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuralisColors.SurfaceElevated)
                    .border(1.dp, AuralisColors.GlassBorder, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.MusicNote,
                    contentDescription = null,
                    tint = AuralisColors.Cyan,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = AuralisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${track.artist} · ${track.album}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AuralisColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = AudioMetadataMapper.formatDuration(track.durationMs),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFeatureSettings = "tnum"
                ),
                color = AuralisColors.TextMuted,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AlbumRowCard(album: AlbumSummary) {
    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        borderColor = AuralisColors.GlassBorderSubtle,
        contentPadding = 12.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuralisColors.VioletMuted)
                    .border(1.dp, Color(0x338E5CFF), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.Album,
                    contentDescription = null,
                    tint = AuralisColors.Violet,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = album.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = AuralisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                val yearSuffix = album.year?.let { " · $it" }.orEmpty()
                Text(
                    text = "${album.artist}$yearSuffix",
                    style = MaterialTheme.typography.bodySmall,
                    color = AuralisColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = pluralLabel(album.trackCount, "track", "tracks"),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFeatureSettings = "tnum"
                ),
                color = AuralisColors.TextMuted,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ArtistRowCard(artist: ArtistSummary) {
    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        borderColor = AuralisColors.GlassBorderSubtle,
        contentPadding = 12.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuralisColors.SurfaceElevated)
                    .border(1.dp, AuralisColors.GlassBorder, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.Artist,
                    contentDescription = null,
                    tint = AuralisColors.Cyan,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = artist.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = AuralisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${pluralLabel(artist.albumCount, "album", "albums")} · ${pluralLabel(artist.trackCount, "track", "tracks")}",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum"
                    ),
                    color = AuralisColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LibraryMessageCard(
    icon: ImageVector,
    title: String,
    message: String,
    caption: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        contentPadding = 28.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(AuralisColors.CyanMuted)
                    .border(1.dp, Color(0x3030D5FF), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = AuralisColors.Cyan,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AuralisColors.TextPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = AuralisColors.TextSecondary,
                textAlign = TextAlign.Center
            )
            if (caption != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = caption,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum"
                    ),
                    color = AuralisColors.TextMuted
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(18.dp))
                val shape = RoundedCornerShape(12.dp)
                Box(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(shape)
                        .background(AuralisColors.CyanMuted)
                        .border(1.dp, Color(0x5530D5FF), shape)
                        .clickable(onClick = onAction)
                        .padding(horizontal = 22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = AuralisColors.TextPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun pluralLabel(count: Int, singular: String, plural: String): String =
    "$count ${if (count == 1) singular else plural}"
