package com.auralis.music.playback

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight framework-free key/value abstraction enabling pure JVM testing.
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

class SharedPreferencesKeyValueStore(context: Context) : KeyValueStore {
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
        private const val PREFS_NAME = "auralis_playback_state"
    }
}

data class PersistedQueueItem(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUri: String?,
    val mimeType: String?,
    val durationMs: Long
)

data class PersistedPlaybackState(
    val lastTrackId: String? = null,
    val lastTrackUri: String? = null,
    val queue: List<PersistedQueueItem> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeOption = RepeatModeOption.Off,
    val updatedAtEpochMs: Long = 0L
)

data class PlaybackRestoreResult(
    val queue: List<PersistedQueueItem>,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffleEnabled: Boolean,
    val repeatMode: RepeatModeOption,
    val droppedEntryCount: Int,
    val autoPlay: Boolean = false
) {
    val hasPlayableQueue: Boolean get() = queue.isNotEmpty() && currentIndex in queue.indices
}

/**
 * Bijective, dependency-free length-prefixed serializer for playback state.
 * Safe against arbitrary Unicode characters, newlines, pipes, quotes, and delimiters.
 */
object PlaybackStateCodec {
    private const val SCHEMA_VERSION = "1"
    private const val NULL_MARKER = "N"

    fun encode(state: PersistedPlaybackState): String = buildString {
        appendField(SCHEMA_VERSION)
        appendNullableField(state.lastTrackId)
        appendNullableField(state.lastTrackUri)
        appendField(state.currentIndex.toString())
        appendField(state.positionMs.coerceAtLeast(0L).toString())
        appendField(state.shuffleEnabled.toString())
        appendField(state.repeatMode.name)
        appendField(state.updatedAtEpochMs.coerceAtLeast(0L).toString())
        appendField(state.queue.size.toString())
        for (item in state.queue) {
            appendField(item.id)
            appendField(item.uri)
            appendField(item.title)
            appendField(item.artist)
            appendField(item.album)
            appendNullableField(item.artworkUri)
            appendNullableField(item.mimeType)
            appendField(item.durationMs.coerceAtLeast(0L).toString())
        }
    }

    fun decode(encoded: String?): PersistedPlaybackState? {
        if (encoded.isNullOrEmpty()) return null
        return try {
            val reader = FieldReader(encoded)
            val version = reader.readRequired()
            if (version != SCHEMA_VERSION) return null

            val lastTrackId = reader.readNullable()
            val lastTrackUri = reader.readNullable()
            val currentIndex = reader.readRequired().toIntOrNull() ?: return null
            val positionMs = reader.readRequired().toLongOrNull()?.coerceAtLeast(0L) ?: return null
            val shuffleEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
            val repeatModeName = reader.readRequired()
            val repeatMode = RepeatModeOption.entries.firstOrNull { it.name == repeatModeName }
                ?: RepeatModeOption.Off
            val updatedAt = reader.readRequired().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val queueCount = reader.readRequired().toIntOrNull() ?: return null
            if (queueCount < 0 || queueCount > MAX_QUEUE_SIZE) return null

            val queue = buildList(queueCount) {
                repeat(queueCount) {
                    val id = reader.readRequired()
                    val uri = reader.readRequired()
                    val title = reader.readRequired()
                    val artist = reader.readRequired()
                    val album = reader.readRequired()
                    val artworkUri = reader.readNullable()
                    val mimeType = reader.readNullable()
                    val durationMs = reader.readRequired().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    add(
                        PersistedQueueItem(
                            id = id,
                            uri = uri,
                            title = title,
                            artist = artist,
                            album = album,
                            artworkUri = artworkUri,
                            mimeType = mimeType,
                            durationMs = durationMs
                        )
                    )
                }
            }

            if (!reader.isAtEnd()) return null

            PersistedPlaybackState(
                lastTrackId = lastTrackId,
                lastTrackUri = lastTrackUri,
                queue = queue,
                currentIndex = currentIndex,
                positionMs = positionMs,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                updatedAtEpochMs = updatedAt
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private fun StringBuilder.appendNullableField(value: String?) {
        if (value == null) {
            append(NULL_MARKER)
            append(';')
        } else {
            appendField(value)
        }
    }

    private class FieldReader(private val input: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos == input.length

        fun readRequired(): String =
            readNullable() ?: throw IllegalArgumentException("Unexpected null field")

        fun readNullable(): String? {
            if (pos >= input.length) throw IllegalArgumentException("Unexpected end of payload")
            return when (input[pos]) {
                'N' -> {
                    pos++
                    expectSemicolon()
                    null
                }
                'S' -> {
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
                    expectSemicolon()
                    value
                }
                else -> throw IllegalArgumentException("Unknown field marker")
            }
        }

        private fun expectSemicolon() {
            if (pos >= input.length || input[pos] != ';') {
                throw IllegalArgumentException("Missing field terminator")
            }
            pos++
        }
    }

    private const val MAX_QUEUE_SIZE = 10_000
}

/**
 * Pure Kotlin validation and restoration rules preventing crashes or invalid state
 * after files are deleted, URIs become unreadable, or saved indices go out of range.
 */
object PlaybackRestoreLogic {
    fun isValidMediaUri(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        val trimmed = uri.trim()
        return trimmed.startsWith("content://") || trimmed.startsWith("file://")
    }

    fun resolveRestore(
        persisted: PersistedPlaybackState?,
        accessibleUris: Set<String>?
    ): PlaybackRestoreResult {
        if (persisted == null) {
            return PlaybackRestoreResult(
                queue = emptyList(),
                currentIndex = -1,
                positionMs = 0L,
                shuffleEnabled = false,
                repeatMode = RepeatModeOption.Off,
                droppedEntryCount = 0,
                autoPlay = false
            )
        }

        val validQueue = mutableListOf<PersistedQueueItem>()
        var droppedCount = 0
        for (item in persisted.queue) {
            val validIdentity = item.id.isNotBlank() && isValidMediaUri(item.uri)
            val isAccessible = accessibleUris == null || item.uri in accessibleUris
            if (validIdentity && isAccessible) {
                validQueue.add(item)
            } else {
                droppedCount++
            }
        }

        if (validQueue.isEmpty()) {
            return PlaybackRestoreResult(
                queue = emptyList(),
                currentIndex = -1,
                positionMs = 0L,
                shuffleEnabled = persisted.shuffleEnabled,
                repeatMode = persisted.repeatMode,
                droppedEntryCount = droppedCount,
                autoPlay = false
            )
        }

        val matchedByIdOrUri = validQueue.indexOfFirst { item ->
            (persisted.lastTrackId != null && item.id == persisted.lastTrackId) ||
                (persisted.lastTrackUri != null && item.uri == persisted.lastTrackUri)
        }

        val restoredIndex: Int
        val preservedOriginalTrack: Boolean
        if (matchedByIdOrUri >= 0) {
            restoredIndex = matchedByIdOrUri
            preservedOriginalTrack = true
        } else {
            restoredIndex = persisted.currentIndex.coerceIn(0, validQueue.lastIndex)
            preservedOriginalTrack = false
        }

        val selectedItem = validQueue[restoredIndex]
        val restoredPosition = if (!preservedOriginalTrack) {
            0L
        } else if (selectedItem.durationMs > 0L) {
            PlaybackQueueLogic.clampSeekPosition(persisted.positionMs, selectedItem.durationMs)
        } else {
            persisted.positionMs.coerceAtLeast(0L)
        }

        return PlaybackRestoreResult(
            queue = validQueue,
            currentIndex = restoredIndex,
            positionMs = restoredPosition,
            shuffleEnabled = persisted.shuffleEnabled,
            repeatMode = persisted.repeatMode,
            droppedEntryCount = droppedCount,
            autoPlay = false
        )
    }
}

class PlaybackStateStore(private val store: KeyValueStore) {
    fun save(state: PersistedPlaybackState) {
        store.putString(KEY_PLAYBACK_STATE, PlaybackStateCodec.encode(state))
    }

    fun savePreferences(shuffleEnabled: Boolean, repeatMode: RepeatModeOption) {
        val current = load() ?: PersistedPlaybackState()
        save(
            current.copy(
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    fun load(): PersistedPlaybackState? =
        PlaybackStateCodec.decode(store.getString(KEY_PLAYBACK_STATE))

    fun clear() {
        store.remove(KEY_PLAYBACK_STATE)
    }

    companion object {
        private const val KEY_PLAYBACK_STATE = "playback_snapshot_v1"
    }
}
