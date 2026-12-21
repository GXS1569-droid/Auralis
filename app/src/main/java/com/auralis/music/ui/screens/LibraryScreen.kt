package com.auralis.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.data.library.AlbumSummary
import com.auralis.music.data.library.ArtistSummary
import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.AudioTrack
import com.auralis.music.data.library.LibraryQuery
import com.auralis.music.data.library.LibrarySortOption
import com.auralis.music.data.library.LibraryUiState
import com.auralis.music.ui.components.AuralisArtworkThumbnail
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisIcons
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

@Composable
fun LibraryScreen(
    selectedCategory: LibraryCategory,
    onSelectCategory: (LibraryCategory) -> Unit,
    libraryState: LibraryUiState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    sortOption: LibrarySortOption,
    onSelectSortOption: (LibrarySortOption) -> Unit,
    selectedAlbum: AlbumSummary?,
    onSelectAlbum: (AlbumSummary?) -> Unit,
    selectedArtistName: String?,
    onSelectArtist: (String?) -> Unit,
    currentTrackId: String?,
    isPlaying: Boolean,
    onTrackClick: (List<AudioTrack>, AudioTrack) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    val inDrillDown = selectedAlbum != null || selectedArtistName != null

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    .border(0.9.dp, AuralisColors.GlassBorderSubtle, RoundedCornerShape(14.dp))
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
                                width = if (selected) 0.9.dp else 0.dp,
                                color = if (selected) palette.borderHighlight else Color.Transparent,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .selectable(
                                selected = selected,
                                onClick = {
                                    onSelectAlbum(null)
                                    onSelectArtist(null)
                                    onSelectCategory(category)
                                },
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
                        tier = AuralisGlassTier.Primary,
                        contentPadding = 28.dp
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(
                                color = palette.accent,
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
                if (libraryState.tracks.isNotEmpty() && !inDrillDown) {
                    item {
                        LibrarySearchBar(
                            query = searchQuery,
                            onQueryChange = onSearchQueryChange
                        )
                    }
                }

                when {
                    selectedAlbum != null && selectedCategory == LibraryCategory.Albums -> {
                        val albumTracks = LibraryQuery.tracksForAlbum(
                            tracks = libraryState.tracks,
                            albumId = selectedAlbum.albumId,
                            albumTitle = selectedAlbum.title,
                            artistName = selectedAlbum.artist
                        )
                        item {
                            DrillDownHeader(
                                title = selectedAlbum.title,
                                subtitle = buildString {
                                    append(selectedAlbum.artist)
                                    selectedAlbum.year?.let { append(" · $it") }
                                    append(" · ${pluralLabel(albumTracks.size, "track", "tracks")}")
                                },
                                artworkUri = selectedAlbum.artworkUri,
                                fallbackIcon = AuralisIcons.Album,
                                backDescription = "Back to Albums",
                                playLabel = "Play album",
                                onBack = { onSelectAlbum(null) },
                                onPlayAll = if (albumTracks.isNotEmpty()) {
                                    { onTrackClick(albumTracks, albumTracks.first()) }
                                } else null
                            )
                        }
                        if (albumTracks.isEmpty()) {
                            item {
                                LibraryMessageCard(
                                    icon = AuralisIcons.Album,
                                    title = "No tracks available",
                                    message = "This album no longer has playable tracks in your current library.",
                                    actionLabel = "Back to Albums",
                                    onAction = { onSelectAlbum(null) }
                                )
                            }
                        } else {
                            items(
                                items = albumTracks,
                                key = { track -> "album_${selectedAlbum.albumId}_${track.id}" }
                            ) { track ->
                                TrackRowCard(
                                    track = track,
                                    isCurrentTrack = currentTrackId == track.id.toString(),
                                    isPlaying = isPlaying && currentTrackId == track.id.toString(),
                                    showTrackNumber = true,
                                    onClick = { onTrackClick(albumTracks, track) }
                                )
                            }
                        }
                    }

                    selectedArtistName != null && selectedCategory == LibraryCategory.Artists -> {
                        val artistTracks = LibraryQuery.tracksForArtist(
                            tracks = libraryState.tracks,
                            artistName = selectedArtistName
                        )
                        val artistArtwork = artistTracks.firstNotNullOfOrNull { it.artworkUri }
                        item {
                            DrillDownHeader(
                                title = selectedArtistName,
                                subtitle = pluralLabel(artistTracks.size, "track", "tracks"),
                                artworkUri = artistArtwork,
                                fallbackIcon = AuralisIcons.Artist,
                                backDescription = "Back to Artists",
                                playLabel = "Play all",
                                onBack = { onSelectArtist(null) },
                                onPlayAll = if (artistTracks.isNotEmpty()) {
                                    { onTrackClick(artistTracks, artistTracks.first()) }
                                } else null
                            )
                        }
                        if (artistTracks.isEmpty()) {
                            item {
                                LibraryMessageCard(
                                    icon = AuralisIcons.Artist,
                                    title = "No tracks available",
                                    message = "This artist no longer has playable tracks in your current library.",
                                    actionLabel = "Back to Artists",
                                    onAction = { onSelectArtist(null) }
                                )
                            }
                        } else {
                            items(
                                items = artistTracks,
                                key = { track -> "artist_${selectedArtistName}_${track.id}" }
                            ) { track ->
                                TrackRowCard(
                                    track = track,
                                    isCurrentTrack = currentTrackId == track.id.toString(),
                                    isPlaying = isPlaying && currentTrackId == track.id.toString(),
                                    showTrackNumber = false,
                                    onClick = { onTrackClick(artistTracks, track) }
                                )
                            }
                        }
                    }

                    else -> {
                        val filteredTracks = remember(libraryState.tracks, searchQuery, sortOption) {
                            LibraryQuery.sortTracks(
                                LibraryQuery.filterTracks(libraryState.tracks, searchQuery),
                                sortOption
                            )
                        }
                        val filteredAlbums = remember(libraryState.albums, searchQuery) {
                            LibraryQuery.filterAlbums(libraryState.albums, searchQuery)
                        }
                        val filteredArtists = remember(libraryState.artists, searchQuery) {
                            LibraryQuery.filterArtists(libraryState.artists, searchQuery)
                        }
                        val hasActiveSearch = searchQuery.isNotBlank()

                        if (selectedCategory == LibraryCategory.Songs && libraryState.tracks.isNotEmpty()) {
                            item {
                                SortOptionsRow(
                                    selectedSort = sortOption,
                                    onSelectSort = onSelectSortOption
                                )
                            }
                        }

                        val summaryText = when (selectedCategory) {
                            LibraryCategory.Songs -> pluralLabel(filteredTracks.size, "track", "tracks")
                            LibraryCategory.Albums -> pluralLabel(filteredAlbums.size, "album", "albums")
                            LibraryCategory.Artists -> pluralLabel(filteredArtists.size, "artist", "artists")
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
                                    text = if (hasActiveSearch) "$summaryText matching" else summaryText,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = AuralisColors.TextSecondary
                                )
                                Text(
                                    text = "Refresh",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.accent,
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
                                } else if (filteredTracks.isEmpty()) {
                                    item {
                                        LibraryMessageCard(
                                            icon = AuralisIcons.Search,
                                            title = "No matching songs",
                                            message = "No tracks match \"${searchQuery.trim()}\". Try a different title, artist, or album.",
                                            actionLabel = "Clear search",
                                            onAction = { onSearchQueryChange("") }
                                        )
                                    }
                                } else {
                                    items(
                                        items = filteredTracks,
                                        key = { track -> track.id }
                                    ) { track ->
                                        TrackRowCard(
                                            track = track,
                                            isCurrentTrack = currentTrackId == track.id.toString(),
                                            isPlaying = isPlaying && currentTrackId == track.id.toString(),
                                            showTrackNumber = false,
                                            onClick = { onTrackClick(filteredTracks, track) }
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
                                } else if (filteredAlbums.isEmpty()) {
                                    item {
                                        LibraryMessageCard(
                                            icon = AuralisIcons.Search,
                                            title = "No matching albums",
                                            message = "No albums match \"${searchQuery.trim()}\".",
                                            actionLabel = "Clear search",
                                            onAction = { onSearchQueryChange("") }
                                        )
                                    }
                                } else {
                                    items(
                                        items = filteredAlbums,
                                        key = { album -> "${album.albumId}_${album.title}_${album.artist}" }
                                    ) { album ->
                                        AlbumRowCard(
                                            album = album,
                                            onClick = { onSelectAlbum(album) }
                                        )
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
                                } else if (filteredArtists.isEmpty()) {
                                    item {
                                        LibraryMessageCard(
                                            icon = AuralisIcons.Search,
                                            title = "No matching artists",
                                            message = "No artists match \"${searchQuery.trim()}\".",
                                            actionLabel = "Clear search",
                                            onAction = { onSearchQueryChange("") }
                                        )
                                    }
                                } else {
                                    items(
                                        items = filteredArtists,
                                        key = { artist -> artist.name }
                                    ) { artist ->
                                        ArtistRowCard(
                                            artist = artist,
                                            onClick = { onSelectArtist(artist.name) }
                                        )
                                    }
                                }
                            }

                            LibraryCategory.Playlists -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibrarySearchBar(
    query: String,
    onQueryChange: (String) -> Unit
) {
    val palette = AuralisPalette.current
    var isFocused by remember { mutableStateOf(false) }

    AuralisGlassPanel(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        cornerRadius = 15.dp,
        tier = AuralisGlassTier.Subtle,
        accentBorder = isFocused || query.isNotBlank(),
        contentPadding = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = AuralisIcons.Search,
                contentDescription = null,
                tint = if (isFocused || query.isNotBlank()) palette.accent else AuralisColors.TextMuted,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search songs, artists, albums",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AuralisColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = AuralisColors.TextPrimary
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isFocused = it.isFocused }
                        .semantics { contentDescription = "Search library" }
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { onQueryChange("") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AuralisIcons.Close,
                        contentDescription = "Clear search",
                        tint = AuralisColors.TextSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SortOptionsRow(
    selectedSort: LibrarySortOption,
    onSelectSort: (LibrarySortOption) -> Unit
) {
    val palette = AuralisPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Sort",
            style = MaterialTheme.typography.labelSmall,
            color = AuralisColors.TextMuted,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp)
        )
        LibrarySortOption.entries.forEach { option ->
            val selected = option == selectedSort
            val shape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .height(40.dp)
                    .clip(shape)
                    .background(if (selected) palette.accentMuted else AuralisColors.Surface)
                    .border(
                        width = 0.9.dp,
                        color = if (selected) palette.borderHighlight else AuralisColors.GlassBorderSubtle,
                        shape = shape
                    )
                    .selectable(
                        selected = selected,
                        onClick = { onSelectSort(option) },
                        role = Role.RadioButton
                    )
                    .padding(horizontal = 13.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (selected) AuralisColors.TextPrimary else AuralisColors.TextSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun DrillDownHeader(
    title: String,
    subtitle: String,
    artworkUri: String?,
    fallbackIcon: ImageVector,
    backDescription: String,
    playLabel: String,
    onBack: () -> Unit,
    onPlayAll: (() -> Unit)?
) {
    val palette = AuralisPalette.current
    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        tier = AuralisGlassTier.Primary,
        accentBorder = true,
        contentPadding = 14.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(AuralisColors.SurfaceElevated.copy(alpha = 0.7f))
                    .border(0.8.dp, AuralisColors.GlassBorder, CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.ArrowBack,
                    contentDescription = backDescription,
                    tint = AuralisColors.TextPrimary,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            if (artworkUri != null) {
                AuralisArtworkThumbnail(
                    artworkUri = artworkUri,
                    contentDescription = null,
                    size = 52.dp,
                    cornerRadius = 13.dp
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.secondaryMuted)
                        .border(0.9.dp, palette.secondary.copy(alpha = 0.28f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = fallbackIcon,
                        contentDescription = null,
                        tint = palette.secondary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = AuralisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum"
                    ),
                    color = AuralisColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (onPlayAll != null) {
            Spacer(modifier = Modifier.height(12.dp))
            val shape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(shape)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(palette.accent, palette.secondary)
                        )
                    )
                    .clickable(role = Role.Button, onClick = onPlayAll),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.Play,
                    contentDescription = null,
                    tint = palette.onAccent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = playLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = palette.onAccent
                )
            }
        }
    }
}

@Composable
private fun TrackRowCard(
    track: AudioTrack,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    showTrackNumber: Boolean,
    onClick: () -> Unit
) {
    val palette = AuralisPalette.current
    AuralisGlassPanel(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                if (isCurrentTrack) {
                    stateDescription = if (isPlaying) "Playing" else "Currently selected track"
                }
            },
        cornerRadius = 16.dp,
        tier = if (isCurrentTrack) AuralisGlassTier.Primary else AuralisGlassTier.Secondary,
        accentBorder = isCurrentTrack,
        onClick = onClick,
        contentPadding = 10.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showTrackNumber) {
                Text(
                    text = track.trackNumber?.toString() ?: "–",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFeatureSettings = "tnum",
                        fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (isCurrentTrack) palette.accent else AuralisColors.TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(24.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            AuralisArtworkThumbnail(
                artworkUri = track.artworkUri,
                contentDescription = null,
                size = 48.dp,
                cornerRadius = 12.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (isCurrentTrack) palette.accent else AuralisColors.TextPrimary,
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
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = AudioMetadataMapper.formatDuration(track.durationMs),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFeatureSettings = "tnum"
                    ),
                    color = if (isCurrentTrack) palette.accent else AuralisColors.TextMuted,
                    maxLines = 1
                )
                if (isCurrentTrack) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Icon(
                        imageVector = if (isPlaying) AuralisIcons.Pause else AuralisIcons.Play,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumRowCard(
    album: AlbumSummary,
    onClick: () -> Unit
) {
    val palette = AuralisPalette.current
    AuralisGlassPanel(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Open album ${album.title} by ${album.artist}" },
        cornerRadius = 16.dp,
        tier = AuralisGlassTier.Secondary,
        onClick = onClick,
        contentPadding = 10.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (album.artworkUri != null) {
                AuralisArtworkThumbnail(
                    artworkUri = album.artworkUri,
                    contentDescription = null,
                    size = 48.dp,
                    cornerRadius = 12.dp
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.secondaryMuted)
                        .border(0.9.dp, palette.secondary.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AuralisIcons.Album,
                        contentDescription = null,
                        tint = palette.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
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
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = pluralLabel(album.trackCount, "track", "tracks"),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFeatureSettings = "tnum"
                ),
                color = AuralisColors.TextMuted,
                maxLines = 1
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = AuralisIcons.ChevronRight,
                contentDescription = null,
                tint = AuralisColors.TextMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun ArtistRowCard(
    artist: ArtistSummary,
    onClick: () -> Unit
) {
    val palette = AuralisPalette.current
    AuralisGlassPanel(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Open artist ${artist.name}" },
        cornerRadius = 16.dp,
        tier = AuralisGlassTier.Secondary,
        onClick = onClick,
        contentPadding = 10.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuralisColors.SurfaceElevated)
                    .border(0.9.dp, AuralisColors.GlassBorder, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AuralisIcons.Artist,
                    contentDescription = null,
                    tint = palette.accent,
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
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = AuralisIcons.ChevronRight,
                contentDescription = null,
                tint = AuralisColors.TextMuted,
                modifier = Modifier.size(16.dp)
            )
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
    val palette = AuralisPalette.current
    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        tier = AuralisGlassTier.Primary,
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
                    .background(palette.accentMuted)
                    .border(0.9.dp, palette.borderHighlight, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = palette.accent,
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
                        .background(palette.accentMuted)
                        .border(0.9.dp, palette.borderHighlight, shape)
                        .clickable(role = Role.Button, onClick = onAction)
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
