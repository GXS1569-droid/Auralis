package com.auralis.music.playback

import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.AudioTrack

enum class PlaybackStatus {
    Idle,
    Buffering,
    Ready,
    Ended
}

enum class RepeatModeOption {
    Off,
    All,
    One
}

data class PlaybackTrackSummary(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUri: String?,
    val durationMs: Long
) {
    companion object {
        fun fromAudioTrack(track: AudioTrack): PlaybackTrackSummary = PlaybackTrackSummary(
            id = track.id.toString(),
            title = track.title,
            artist = track.artist,
            album = track.album,
            artworkUri = track.artworkUri,
            durationMs = track.durationMs
        )
    }
}

data class PlaybackUiState(
    val isConnected: Boolean = false,
    val queue: List<PlaybackTrackSummary> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val status: PlaybackStatus = PlaybackStatus.Idle,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeOption = RepeatModeOption.Off,
    val errorMessage: String? = null
) {
    val currentTrack: PlaybackTrackSummary?
        get() = queue.getOrNull(currentIndex)

    val hasQueue: Boolean
        get() = queue.isNotEmpty()

    val canSkipPrevious: Boolean
        get() = queue.isNotEmpty() && (currentIndex > 0 || repeatMode == RepeatModeOption.All || positionMs > PlaybackQueueLogic.RESTART_THRESHOLD_MS)

    val canSkipNext: Boolean
        get() = queue.isNotEmpty() && (currentIndex < queue.lastIndex || repeatMode == RepeatModeOption.All)

    val progressFraction: Float
        get() = PlaybackQueueLogic.computeProgress(positionMs, durationMs)
}

/**
 * Pure Kotlin queue, seeking, repeat-mode, and playback error helpers kept free of
 * Android/Media3 runtime dependencies for JVM unit testing.
 */
object PlaybackQueueLogic {
    const val RESTART_THRESHOLD_MS: Long = 3_000L

    data class QueueSelection(
        val queue: List<AudioTrack>,
        val startIndex: Int
    )

    data class QueueWindow(
        val startIndex: Int,
        val endExclusive: Int
    ) {
        val hiddenBefore: Int get() = startIndex
    }

    fun startQueueAt(tracks: List<AudioTrack>, selectedTrackId: Long): QueueSelection? {
        if (tracks.isEmpty()) return null
        val index = tracks.indexOfFirst { it.id == selectedTrackId }
        if (index < 0) return null
        return QueueSelection(queue = tracks, startIndex = index)
    }

    /**
     * Computes an order-sensitive 64-bit signature for duplicate-tap throttling so
     * switching quickly between different queues of equal length is never dropped.
     */
    fun dispatchSignature(tracks: List<AudioTrack>, selectedTrackId: Long): Long {
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
        val prime = 1099511628211L
        hash = (hash xor selectedTrackId) * prime
        hash = (hash xor tracks.size.toLong()) * prime
        for (track in tracks) {
            hash = (hash xor track.id) * prime
        }
        return hash
    }

    fun computeVisibleQueueWindow(
        queueSize: Int,
        currentIndex: Int,
        maxVisible: Int = 12
    ): QueueWindow {
        if (queueSize <= 0 || maxVisible <= 0) return QueueWindow(0, 0)
        if (queueSize <= maxVisible) return QueueWindow(0, queueSize)

        val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
        val start = (safeCurrent - maxVisible / 3).coerceIn(0, queueSize - maxVisible)
        return QueueWindow(startIndex = start, endExclusive = start + maxVisible)
    }

    fun nextIndex(
        currentIndex: Int,
        queueSize: Int,
        repeatMode: RepeatModeOption
    ): Int? {
        if (queueSize <= 0) return null
        val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
        return when {
            safeCurrent < queueSize - 1 -> safeCurrent + 1
            repeatMode == RepeatModeOption.All -> 0
            else -> null
        }
    }

    fun previousIndex(
        currentIndex: Int,
        positionMs: Long,
        queueSize: Int,
        repeatMode: RepeatModeOption
    ): Int? {
        if (queueSize <= 0) return null
        val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
        return when {
            positionMs > RESTART_THRESHOLD_MS -> safeCurrent
            safeCurrent > 0 -> safeCurrent - 1
            repeatMode == RepeatModeOption.All -> queueSize - 1
            else -> 0
        }
    }

    fun clampSeekPosition(targetMs: Long, durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        return targetMs.coerceIn(0L, durationMs)
    }

    fun computeProgress(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        return (positionMs.coerceIn(0L, durationMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun nextRepeatMode(current: RepeatModeOption): RepeatModeOption = when (current) {
        RepeatModeOption.Off -> RepeatModeOption.All
        RepeatModeOption.All -> RepeatModeOption.One
        RepeatModeOption.One -> RepeatModeOption.Off
    }

    fun formatDurationOrPlaceholder(durationMs: Long): String =
        if (durationMs > 0L) AudioMetadataMapper.formatDuration(durationMs) else "--:--"

    fun formatPlaybackError(errorCodeName: String?): String = when {
        errorCodeName.isNullOrBlank() ->
            "Unable to play this audio file."
        errorCodeName.contains("FILE_NOT_FOUND", ignoreCase = true) ||
            errorCodeName.contains("IO_", ignoreCase = true) ->
            "This audio file could not be opened. It may have been moved or removed."
        errorCodeName.contains("DECOD", ignoreCase = true) ||
            errorCodeName.contains("FORMAT", ignoreCase = true) ->
            "This audio format could not be decoded on this device."
        else ->
            "Playback error ($errorCodeName). Try another track."
    }
}
