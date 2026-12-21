package com.auralis.music.data.playlist

import com.auralis.music.data.library.AudioTrack

/**
 * Framework-independent representation of a user-created playlist.
 * Stores ordered MediaStore track IDs so playlists remain lightweight, durable,
 * and safe when underlying local files are moved or deleted.
 */
data class UserPlaylist(
    val id: String,
    val name: String,
    val trackIds: List<Long>,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

/**
 * Result of resolving a playlist's ordered track IDs against the currently
 * indexed library tracks. Missing or deleted files are counted separately
 * without mutating or corrupting the saved playlist.
 */
data class ResolvedPlaylist(
    val playlist: UserPlaylist,
    val availableTracks: List<AudioTrack>,
    val missingTrackCount: Int
)

/**
 * Pure Kotlin, immutable playlist operations enabling deterministic unit testing.
 */
object PlaylistOperations {
    const val MAX_PLAYLIST_NAME_LENGTH = 64

    fun normalizeName(raw: String): String? {
        val collapsed = raw.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isEmpty()) return null
        return collapsed.take(MAX_PLAYLIST_NAME_LENGTH)
    }

    fun create(
        playlists: List<UserPlaylist>,
        rawName: String,
        id: String,
        nowEpochMs: Long
    ): Result<List<UserPlaylist>> {
        val normalized = normalizeName(rawName)
            ?: return Result.failure(IllegalArgumentException("Enter a playlist name."))
        if (id.isBlank()) {
            return Result.failure(IllegalArgumentException("Invalid playlist identifier."))
        }
        val hasDuplicate = playlists.any { it.name.equals(normalized, ignoreCase = true) }
        if (hasDuplicate) {
            return Result.failure(IllegalArgumentException("A playlist named \"$normalized\" already exists."))
        }
        val playlist = UserPlaylist(
            id = id,
            name = normalized,
            trackIds = emptyList(),
            createdAtEpochMs = nowEpochMs.coerceAtLeast(0L),
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
        return Result.success(playlists + playlist)
    }

    fun rename(
        playlists: List<UserPlaylist>,
        playlistId: String,
        rawNewName: String,
        nowEpochMs: Long
    ): Result<List<UserPlaylist>> {
        val normalized = normalizeName(rawNewName)
            ?: return Result.failure(IllegalArgumentException("Enter a playlist name."))
        val targetIndex = playlists.indexOfFirst { it.id == playlistId }
        if (targetIndex < 0) {
            return Result.failure(IllegalArgumentException("Playlist not found."))
        }
        val hasDuplicate = playlists.any {
            it.id != playlistId && it.name.equals(normalized, ignoreCase = true)
        }
        if (hasDuplicate) {
            return Result.failure(IllegalArgumentException("A playlist named \"$normalized\" already exists."))
        }
        val updated = playlists.mapIndexed { index, playlist ->
            if (index == targetIndex) {
                playlist.copy(
                    name = normalized,
                    updatedAtEpochMs = nowEpochMs.coerceAtLeast(playlist.createdAtEpochMs)
                )
            } else {
                playlist
            }
        }
        return Result.success(updated)
    }

    fun delete(
        playlists: List<UserPlaylist>,
        playlistId: String
    ): List<UserPlaylist> = playlists.filterNot { it.id == playlistId }

    fun addTrack(
        playlists: List<UserPlaylist>,
        playlistId: String,
        trackId: Long,
        nowEpochMs: Long
    ): List<UserPlaylist> = playlists.map { playlist ->
        if (playlist.id != playlistId || trackId in playlist.trackIds) {
            playlist
        } else {
            playlist.copy(
                trackIds = playlist.trackIds + trackId,
                updatedAtEpochMs = nowEpochMs.coerceAtLeast(playlist.createdAtEpochMs)
            )
        }
    }

    fun removeTrack(
        playlists: List<UserPlaylist>,
        playlistId: String,
        trackId: Long,
        nowEpochMs: Long
    ): List<UserPlaylist> = playlists.map { playlist ->
        if (playlist.id != playlistId || trackId !in playlist.trackIds) {
            playlist
        } else {
            playlist.copy(
                trackIds = playlist.trackIds.filterNot { it == trackId },
                updatedAtEpochMs = nowEpochMs.coerceAtLeast(playlist.createdAtEpochMs)
            )
        }
    }

    fun resolve(
        playlist: UserPlaylist,
        libraryTracks: List<AudioTrack>
    ): ResolvedPlaylist {
        if (playlist.trackIds.isEmpty()) {
            return ResolvedPlaylist(
                playlist = playlist,
                availableTracks = emptyList(),
                missingTrackCount = 0
            )
        }
        val tracksById = libraryTracks.associateBy { it.id }
        val available = mutableListOf<AudioTrack>()
        var missing = 0
        for (trackId in playlist.trackIds) {
            val match = tracksById[trackId]
            if (match != null) {
                available.add(match)
            } else {
                missing++
            }
        }
        return ResolvedPlaylist(
            playlist = playlist,
            availableTracks = available,
            missingTrackCount = missing
        )
    }

    fun filterPlaylists(
        playlists: List<UserPlaylist>,
        rawQuery: String
    ): List<UserPlaylist> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return playlists
        return playlists.filter { it.name.contains(query, ignoreCase = true) }
    }
}
