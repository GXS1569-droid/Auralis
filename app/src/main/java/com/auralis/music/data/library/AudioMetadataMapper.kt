package com.auralis.music.data.library

object AudioPermissionNames {
    const val READ_MEDIA_AUDIO: String = "android.permission.READ_MEDIA_AUDIO"
    const val READ_EXTERNAL_STORAGE: String = "android.permission.READ_EXTERNAL_STORAGE"
    const val POST_NOTIFICATIONS: String = "android.permission.POST_NOTIFICATIONS"
    const val API_TIRAMISU: Int = 33
}

/**
 * Pure Kotlin metadata normalization, URI construction, permission resolution,
 * and grouping helpers kept free of Android runtime stubs for unit testing.
 */
object AudioMetadataMapper {
    const val UNKNOWN_TITLE: String = "Unknown title"
    const val UNKNOWN_ARTIST: String = "Unknown artist"
    const val UNKNOWN_ALBUM: String = "Unknown album"

    private const val MEDIA_STORE_UNKNOWN: String = "<unknown>"
    private const val EXTERNAL_AUDIO_URI_PREFIX: String = "content://media/external/audio/media/"
    private const val ALBUM_ART_URI_PREFIX: String = "content://media/external/audio/albumart/"

    fun resolveAudioPermission(sdkInt: Int): String =
        if (sdkInt >= AudioPermissionNames.API_TIRAMISU) {
            AudioPermissionNames.READ_MEDIA_AUDIO
        } else {
            AudioPermissionNames.READ_EXTERNAL_STORAGE
        }

    fun requiresNotificationPermission(sdkInt: Int): Boolean =
        sdkInt >= AudioPermissionNames.API_TIRAMISU

    fun normalizeTitle(rawTitle: String?, displayName: String?): String {
        val cleanedTitle = cleanMetadataValue(rawTitle)
        if (cleanedTitle != null) return cleanedTitle

        val cleanedFile = cleanMetadataValue(displayName)
        if (cleanedFile != null) {
            val withoutExtension = cleanedFile.substringBeforeLast('.')
            if (withoutExtension.isNotBlank()) return withoutExtension.trim()
            return cleanedFile
        }
        return UNKNOWN_TITLE
    }

    fun normalizeArtist(rawArtist: String?): String =
        cleanMetadataValue(rawArtist) ?: UNKNOWN_ARTIST

    fun normalizeAlbum(rawAlbum: String?): String =
        cleanMetadataValue(rawAlbum) ?: UNKNOWN_ALBUM

    fun normalizeTrackNumber(rawTrack: Int?): Int? {
        if (rawTrack == null || rawTrack <= 0) return null
        // MediaStore encodes disc/track as (disc * 1000) + trackNumber
        val decoded = if (rawTrack >= 1000) rawTrack % 1000 else rawTrack
        return decoded.takeIf { it > 0 }
    }

    fun buildTrackContentUri(trackId: Long): String =
        "$EXTERNAL_AUDIO_URI_PREFIX$trackId"

    fun buildAlbumArtworkUri(albumId: Long): String? =
        if (albumId > 0L) "$ALBUM_ART_URI_PREFIX$albumId" else null

    fun mapRawTrack(row: RawAudioRow): AudioTrack = AudioTrack(
        id = row.id,
        title = normalizeTitle(row.title, row.displayName),
        artist = normalizeArtist(row.artist),
        album = normalizeAlbum(row.album),
        albumId = row.albumId.coerceAtLeast(0L),
        durationMs = row.durationMs.coerceAtLeast(0L),
        contentUri = buildTrackContentUri(row.id),
        artworkUri = buildAlbumArtworkUri(row.albumId),
        mimeType = row.mimeType?.trim()?.takeIf { it.isNotEmpty() },
        displayName = row.displayName?.trim()?.takeIf { it.isNotEmpty() },
        sizeBytes = row.sizeBytes.coerceAtLeast(0L),
        dateAddedSeconds = row.dateAddedSeconds.coerceAtLeast(0L),
        trackNumber = normalizeTrackNumber(row.trackNumber),
        year = row.year?.takeIf { it > 0 }
    )

    fun formatDuration(durationMs: Long): String {
        val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    fun buildAlbumSummaries(tracks: List<AudioTrack>): List<AlbumSummary> =
        tracks
            .groupBy { Triple(it.albumId, it.album, it.artist) }
            .map { (key, albumTracks) ->
                AlbumSummary(
                    albumId = key.first,
                    title = key.second,
                    artist = key.third,
                    artworkUri = albumTracks.firstNotNullOfOrNull { it.artworkUri },
                    trackCount = albumTracks.size,
                    year = albumTracks.mapNotNull { it.year }.maxOrNull()
                )
            }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })

    fun buildArtistSummaries(tracks: List<AudioTrack>): List<ArtistSummary> =
        tracks
            .groupBy { it.artist }
            .map { (artistName, artistTracks) ->
                ArtistSummary(
                    name = artistName,
                    albumCount = artistTracks.map { it.albumId to it.album }.toSet().size,
                    trackCount = artistTracks.size
                )
            }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    private fun cleanMetadataValue(value: String?): String? {
        val trimmed = value?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        if (trimmed.equals(MEDIA_STORE_UNKNOWN, ignoreCase = true)) return null
        return trimmed
    }
}
