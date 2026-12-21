package com.auralis.music.data.playlist

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.auralis.music.playback.KeyValueStore
import java.util.UUID

/**
 * Dedicated SharedPreferences adapter reusing [KeyValueStore] so playlist records
 * remain isolated from playback snapshot storage without extra dependencies.
 */
class PlaylistSharedPreferencesStore(context: Context) : KeyValueStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        private const val PREFS_NAME = "auralis_playlists"
    }
}

/**
 * Bijective, dependency-free length-prefixed serializer for user playlists.
 * Safe against arbitrary Unicode characters, quotes, newlines, pipes, and semicolons.
 */
object PlaylistCodec {
    private const val SCHEMA_VERSION = "1"
    private const val MAX_PLAYLISTS = 500
    private const val MAX_TRACKS_PER_PLAYLIST = 10_000

    fun encode(playlists: List<UserPlaylist>): String = buildString {
        appendField(SCHEMA_VERSION)
        val bounded = playlists.take(MAX_PLAYLISTS)
        appendField(bounded.size.toString())
        for (playlist in bounded) {
            appendField(playlist.id)
            appendField(playlist.name)
            appendField(playlist.createdAtEpochMs.coerceAtLeast(0L).toString())
            appendField(playlist.updatedAtEpochMs.coerceAtLeast(0L).toString())
            val boundedTracks = playlist.trackIds.take(MAX_TRACKS_PER_PLAYLIST)
            appendField(boundedTracks.size.toString())
            for (trackId in boundedTracks) {
                appendField(trackId.toString())
            }
        }
    }

    fun decode(encoded: String?): List<UserPlaylist> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return try {
            val reader = FieldReader(encoded)
            val version = reader.readRequired()
            if (version != SCHEMA_VERSION) return emptyList()

            val playlistCount = reader.readRequired().toIntOrNull() ?: return emptyList()
            if (playlistCount < 0 || playlistCount > MAX_PLAYLISTS) return emptyList()

            val playlists = buildList(playlistCount) {
                repeat(playlistCount) {
                    val id = reader.readRequired()
                    val name = reader.readRequired()
                    val createdAt = reader.readRequired().toLongOrNull()?.coerceAtLeast(0L)
                        ?: return emptyList()
                    val updatedAt = reader.readRequired().toLongOrNull()?.coerceAtLeast(0L)
                        ?: return emptyList()
                    val trackCount = reader.readRequired().toIntOrNull() ?: return emptyList()
                    if (trackCount < 0 || trackCount > MAX_TRACKS_PER_PLAYLIST) return emptyList()

                    val trackIds = buildList(trackCount) {
                        repeat(trackCount) {
                            val trackId = reader.readRequired().toLongOrNull() ?: return emptyList()
                            add(trackId)
                        }
                    }

                    if (id.isNotBlank() && name.isNotBlank()) {
                        add(
                            UserPlaylist(
                                id = id,
                                name = name,
                                trackIds = trackIds,
                                createdAtEpochMs = createdAt,
                                updatedAtEpochMs = updatedAt
                            )
                        )
                    }
                }
            }

            if (!reader.isAtEnd()) return emptyList()
            playlists
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private class FieldReader(private val input: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos == input.length

        fun readRequired(): String {
            if (pos >= input.length || input[pos] != 'S') {
                throw IllegalArgumentException("Expected string field marker")
            }
            pos++
            val colonIndex = input.indexOf(':', pos)
            if (colonIndex < 0) throw IllegalArgumentException("Missing length delimiter")
            val length = input.substring(pos, colonIndex).toIntOrNull()
                ?: throw IllegalArgumentException("Invalid field length")
            if (length < 0) throw IllegalArgumentException("Negative field length")
            val start = colonIndex + 1
            val end = start + length
            if (end > input.length) throw IllegalArgumentException("Truncated field")
            val value = input.substring(start, end)
            pos = end
            if (pos >= input.length || input[pos] != ';') {
                throw IllegalArgumentException("Missing field terminator")
            }
            pos++
            return value
        }
    }
}

class PlaylistStore(private val store: KeyValueStore) {
    fun load(): List<UserPlaylist> =
        PlaylistCodec.decode(store.getString(KEY_PLAYLISTS))

    fun save(playlists: List<UserPlaylist>) {
        store.putString(KEY_PLAYLISTS, PlaylistCodec.encode(playlists))
    }

    fun clear() {
        store.remove(KEY_PLAYLISTS)
    }

    companion object {
        private const val KEY_PLAYLISTS = "playlists_v1"
    }
}

/**
 * Stateful playlist coordinator synchronizing immutable playlist updates with persistent
 * storage and Compose UI state.
 */
class PlaylistController(
    private val store: PlaylistStore,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _playlists = mutableStateOf(store.load())
    val playlists: State<List<UserPlaylist>> = _playlists

    /**
     * Creates a new playlist (optionally seeded with [initialTrackId]) and persists it immediately.
     * Returns an error message on invalid/duplicate names, or null on success.
     */
    fun createPlaylist(rawName: String, initialTrackId: Long? = null): String? {
        val now = clockMs()
        val id = idProvider()
        val result = PlaylistOperations.create(
            playlists = _playlists.value,
            rawName = rawName,
            id = id,
            nowEpochMs = now
        )
        return result.fold(
            onSuccess = { created ->
                val updated = if (initialTrackId != null) {
                    PlaylistOperations.addTrack(created, id, initialTrackId, now)
                } else {
                    created
                }
                commit(updated)
                null
            },
            onFailure = { error -> error.message ?: "Could not create playlist." }
        )
    }

    /**
     * Renames an existing playlist and persists the change immediately.
     * Returns an error message on invalid/duplicate names, or null on success.
     */
    fun renamePlaylist(playlistId: String, rawNewName: String): String? {
        val result = PlaylistOperations.rename(
            playlists = _playlists.value,
            playlistId = playlistId,
            rawNewName = rawNewName,
            nowEpochMs = clockMs()
        )
        return result.fold(
            onSuccess = { updated ->
                commit(updated)
                null
            },
            onFailure = { error -> error.message ?: "Could not rename playlist." }
        )
    }

    fun deletePlaylist(playlistId: String) {
        val updated = PlaylistOperations.delete(_playlists.value, playlistId)
        if (updated.size != _playlists.value.size) {
            commit(updated)
        }
    }

    /**
     * Adds a track ID to the target playlist if not already present.
     * Returns true when the track was newly added.
     */
    fun addTrackToPlaylist(playlistId: String, trackId: Long): Boolean {
        val current = _playlists.value
        val updated = PlaylistOperations.addTrack(current, playlistId, trackId, clockMs())
        if (updated == current) return false
        commit(updated)
        return true
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: Long) {
        val current = _playlists.value
        val updated = PlaylistOperations.removeTrack(current, playlistId, trackId, clockMs())
        if (updated != current) {
            commit(updated)
        }
    }

    private fun commit(updated: List<UserPlaylist>) {
        _playlists.value = updated
        store.save(updated)
    }
}
