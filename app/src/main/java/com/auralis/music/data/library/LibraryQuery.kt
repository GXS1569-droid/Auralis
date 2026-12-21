package com.auralis.music.data.library

enum class LibrarySortOption(val label: String) {
    Title("Title"),
    Artist("Artist"),
    Album("Album"),
    Duration("Duration"),
    DateAdded("Recent");

    companion object {
        fun fromName(name: String?): LibrarySortOption =
            entries.firstOrNull { it.name == name } ?: Title
    }
}

/**
 * Pure Kotlin search, sorting, and album/artist drill-down helpers operating on
 * already-loaded MediaStore results so typing or sorting never triggers extra DB queries.
 */
object LibraryQuery {
    fun filterTracks(tracks: List<AudioTrack>, rawQuery: String): List<AudioTrack> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return tracks
        return tracks.filter { track ->
            track.title.contains(query, ignoreCase = true) ||
                track.artist.contains(query, ignoreCase = true) ||
                track.album.contains(query, ignoreCase = true)
        }
    }

    fun filterAlbums(albums: List<AlbumSummary>, rawQuery: String): List<AlbumSummary> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return albums
        return albums.filter { album ->
            album.title.contains(query, ignoreCase = true) ||
                album.artist.contains(query, ignoreCase = true)
        }
    }

    fun filterArtists(artists: List<ArtistSummary>, rawQuery: String): List<ArtistSummary> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return artists
        return artists.filter { artist ->
            artist.name.contains(query, ignoreCase = true)
        }
    }

    fun sortTracks(tracks: List<AudioTrack>, sortOption: LibrarySortOption): List<AudioTrack> =
        when (sortOption) {
            LibrarySortOption.Title -> tracks.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            LibrarySortOption.Artist -> tracks.sortedWith(
                compareBy<AudioTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.album }
                    .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            LibrarySortOption.Album -> tracks.sortedWith(
                compareBy<AudioTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.album }
                    .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            LibrarySortOption.Duration -> tracks.sortedWith(
                compareByDescending<AudioTrack> { it.durationMs }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            LibrarySortOption.DateAdded -> tracks.sortedWith(
                compareByDescending<AudioTrack> { it.dateAddedSeconds }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
        }

    fun tracksForAlbum(
        tracks: List<AudioTrack>,
        albumId: Long,
        albumTitle: String,
        artistName: String? = null
    ): List<AudioTrack> = tracks
        .filter { track ->
            track.albumId == albumId &&
                track.album == albumTitle &&
                (artistName == null || track.artist == artistName)
        }
        .sortedWith(
            compareBy<AudioTrack> { it.trackNumber ?: Int.MAX_VALUE }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )

    fun tracksForArtist(
        tracks: List<AudioTrack>,
        artistName: String
    ): List<AudioTrack> = tracks
        .filter { track -> track.artist == artistName }
        .sortedWith(
            compareBy<AudioTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.album }
                .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )
}
