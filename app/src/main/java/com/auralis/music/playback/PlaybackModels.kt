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
    val isConnecting: Boolean = false,
    val queue: List<PlaybackTrackSummary> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val status: PlaybackStatus = PlaybackStatus.Idle,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeOption = RepeatModeOption.Off,
    val hasPreviousMediaItem: Boolean? = null,
    val hasNextMediaItem: Boolean? = null,
    val errorMessage: String? = null
) {
    val currentTrack: PlaybackTrackSummary?
        get() = queue.getOrNull(currentIndex)

    val hasQueue: Boolean
        get() = queue.isNotEmpty()

    val isBufferingForPlayback: Boolean
        get() = status == PlaybackStatus.Buffering && playWhenReady

    val showPauseIcon: Boolean
        get() = isPlaying || isBufferingForPlayback

    val canSkipPrevious: Boolean
        get() = PlaybackQueueLogic.canSkipPrevious(
            queueSize = queue.size,
            currentIndex = currentIndex,
            positionMs = positionMs,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            playerHasPrevious = hasPreviousMediaItem
        )

    val canSkipNext: Boolean
        get() = PlaybackQueueLogic.canSkipNext(
            queueSize = queue.size,
            currentIndex = currentIndex,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            playerHasNext = hasNextMediaItem
        )

    val progressFraction: Float
        get() = PlaybackQueueLogic.computeProgress(positionMs, durationMs)
}

/**
 * Latest user transport command captured while the MediaController is disconnected so taps
 * trigger reconnect and replay reliably instead of being silently dropped.
 */
sealed class PendingTransportCommand {
    data object TogglePlayPause : PendingTransportCommand()
    data object SkipPrevious : PendingTransportCommand()
    data object SkipNext : PendingTransportCommand()
    data class SkipToQueueIndex(val index: Int) : PendingTransportCommand()
    data class SeekTo(val targetMs: Long) : PendingTransportCommand()
    data object ToggleShuffle : PendingTransportCommand()
    data object CycleRepeat : PendingTransportCommand()

    val diagnosticName: String
        get() = when (this) {
            TogglePlayPause -> "togglePlayPause"
            SkipPrevious -> "skipToPrevious"
            SkipNext -> "skipToNext"
            is SkipToQueueIndex -> "skipToQueueIndex($index)"
            is SeekTo -> "seekTo($targetMs)"
            ToggleShuffle -> "toggleShuffle"
            CycleRepeat -> "cycleRepeatMode"
        }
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

    fun canSkipPrevious(
        queueSize: Int,
        currentIndex: Int,
        positionMs: Long,
        repeatMode: RepeatModeOption,
        shuffleEnabled: Boolean,
        playerHasPrevious: Boolean? = null
    ): Boolean {
        if (queueSize <= 0) return false
        if (positionMs > RESTART_THRESHOLD_MS) return true
        if (playerHasPrevious != null) return playerHasPrevious
        return currentIndex > 0 ||
            repeatMode == RepeatModeOption.All ||
            (shuffleEnabled && queueSize > 1)
    }

    fun canSkipNext(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: RepeatModeOption,
        shuffleEnabled: Boolean,
        playerHasNext: Boolean? = null
    ): Boolean {
        if (queueSize <= 0) return false
        if (playerHasNext != null) return playerHasNext
        return currentIndex < queueSize - 1 ||
            repeatMode == RepeatModeOption.All ||
            (shuffleEnabled && queueSize > 1)
    }

    /**
     * When the player is actively playing OR buffering with playWhenReady=true, toggling
     * Play/Pause should pause rather than issuing a redundant play().
     */
    fun shouldPauseOnToggle(
        isPlaying: Boolean,
        playWhenReady: Boolean,
        isBuffering: Boolean
    ): Boolean = isPlaying || (isBuffering && playWhenReady)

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

/**
 * Pure Kotlin math helpers for Player seek bar gesture hit testing and thumb rendering,
 * guarding against zero/narrow canvas widths and non-finite coordinates.
 */
object PlayerSeekMath {
    fun fractionFromX(x: Float, widthPx: Float): Float? {
        if (!x.isFinite() || !widthPx.isFinite() || widthPx <= 0f) return null
        return (x / widthPx).coerceIn(0f, 1f)
    }

    fun positionMsFromFraction(fraction: Float, durationMs: Long): Long {
        if (!fraction.isFinite() || durationMs <= 0L) return 0L
        val clamped = fraction.coerceIn(0f, 1f)
        return (clamped.toDouble() * durationMs.toDouble()).toLong().coerceIn(0L, durationMs)
    }

    fun thumbCenterX(fraction: Float, widthPx: Float, thumbRadiusPx: Float): Float {
        if (!widthPx.isFinite() || widthPx <= 0f) return 0f
        val safeFraction = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val safeRadius = if (thumbRadiusPx.isFinite() && thumbRadiusPx > 0f) thumbRadiusPx else 0f
        val minX = minOf(safeRadius, widthPx / 2f)
        val maxX = maxOf(minX, widthPx - safeRadius)
        return (safeFraction * widthPx).coerceIn(minX, maxX)
    }
}
