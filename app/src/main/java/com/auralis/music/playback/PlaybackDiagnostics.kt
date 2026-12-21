package com.auralis.music.playback

/**
 * Structured representation of a playback failure captured from Media3/ExoPlayer
 * or controller connection errors without losing diagnostic detail.
 */
data class PlaybackErrorDetail(
    val errorCodeName: String?,
    val message: String?,
    val cause: String?
) {
    fun toDisplayString(): String = buildString {
        append(errorCodeName?.takeIf { it.isNotBlank() } ?: "UNKNOWN_ERROR")
        if (!message.isNullOrBlank()) {
            append(": ")
            append(message)
        }
        if (!cause.isNullOrBlank()) {
            append(" (cause: ")
            append(cause)
            append(')')
        }
    }
}

/**
 * Single timestamped lifecycle event captured from the playback client or service.
 * Kept free of Android framework dependencies so formatting and state rules are JVM-testable.
 */
data class PlaybackDiagnosticEvent(
    val sequence: Long,
    val timestampEpochMs: Long,
    val source: String,
    val event: String,
    val trackId: String? = null,
    val mediaUri: String? = null,
    val mimeType: String? = null,
    val controllerConnected: Boolean? = null,
    val playbackState: String? = null,
    val playWhenReady: Boolean? = null,
    val isPlaying: Boolean? = null,
    val suppressionReason: String? = null,
    val error: PlaybackErrorDetail? = null,
    val note: String? = null
) {
    fun toLogLine(): String = buildString {
        append("seq=").append(sequence)
        append(" source=").append(source)
        append(" event=").append(event)
        trackId?.let { append(" trackId=").append(it) }
        mediaUri?.let { append(" uri=").append(it) }
        mimeType?.let { append(" mimeType=").append(it) }
        controllerConnected?.let { append(" connected=").append(it) }
        playbackState?.let { append(" state=").append(it) }
        playWhenReady?.let { append(" playWhenReady=").append(it) }
        isPlaying?.let { append(" isPlaying=").append(it) }
        suppressionReason?.let { append(" suppression=").append(it) }
        error?.let { append(" error=").append(it.toDisplayString()) }
        note?.takeIf { it.isNotBlank() }?.let { append(" note=").append(it) }
    }
}

/**
 * Immutable snapshot rendered by the Player screen's collapsible diagnostics section.
 */
data class PlaybackDiagnosticsSnapshot(
    val serviceConnected: Boolean = false,
    val selectedTrackId: String? = null,
    val mediaUri: String? = null,
    val mimeType: String? = null,
    val playbackState: String = PlaybackDiagnosticFormatter.STATE_IDLE_LABEL,
    val playWhenReady: Boolean = false,
    val isPlaying: Boolean = false,
    val suppressionReason: String = PlaybackDiagnosticFormatter.SUPPRESSION_NONE_LABEL,
    val lastError: PlaybackErrorDetail? = null,
    val lastSuccessfulTransition: String? = null,
    val recentEvents: List<PlaybackDiagnosticEvent> = emptyList()
)

/**
 * Pure-Kotlin formatting and error-retention helpers shared by client, service, and JVM tests.
 */
object PlaybackDiagnosticFormatter {
    const val LOG_TAG: String = "AuralisPlayback"

    const val STATE_IDLE_LABEL: String = "STATE_IDLE"
    const val STATE_BUFFERING_LABEL: String = "STATE_BUFFERING"
    const val STATE_READY_LABEL: String = "STATE_READY"
    const val STATE_ENDED_LABEL: String = "STATE_ENDED"

    const val SUPPRESSION_NONE_LABEL: String = "NONE"
    const val SUPPRESSION_AUDIO_FOCUS_LABEL: String = "TRANSIENT_AUDIO_FOCUS_LOSS"
    const val SUPPRESSION_UNSUITABLE_ROUTE_LABEL: String = "UNSUITABLE_AUDIO_ROUTE"
    const val SUPPRESSION_UNSUITABLE_OUTPUT_LABEL: String = "UNSUITABLE_AUDIO_OUTPUT"

    // Numeric constants match Media3 Player.STATE_* and Player.PLAYBACK_SUPPRESSION_REASON_*.
    fun playbackStateLabel(stateCode: Int): String = when (stateCode) {
        1 -> STATE_IDLE_LABEL
        2 -> STATE_BUFFERING_LABEL
        3 -> STATE_READY_LABEL
        4 -> STATE_ENDED_LABEL
        else -> "UNKNOWN($stateCode)"
    }

    fun suppressionReasonLabel(reasonCode: Int): String = when (reasonCode) {
        0 -> SUPPRESSION_NONE_LABEL
        1 -> SUPPRESSION_AUDIO_FOCUS_LABEL
        2 -> SUPPRESSION_UNSUITABLE_ROUTE_LABEL
        3 -> SUPPRESSION_UNSUITABLE_OUTPUT_LABEL
        else -> "UNKNOWN($reasonCode)"
    }

    fun formatCause(cause: Throwable?): String? {
        if (cause == null) return null
        val name = cause.javaClass.simpleName.ifBlank { cause.javaClass.name }
        val message = cause.message?.takeIf { it.isNotBlank() }
        return if (message != null) "$name: $message" else name
    }

    /**
     * An existing playback error must remain visible until either a new playback operation
     * genuinely begins playing without an error or the user explicitly clears/resets it.
     */
    fun shouldClearError(
        playerHasError: Boolean,
        isPlaying: Boolean,
        isExplicitReset: Boolean = false
    ): Boolean = isExplicitReset || (!playerHasError && isPlaying)

    fun createLogEvent(
        sequence: Long = 0L,
        timestampEpochMs: Long = 0L,
        source: String,
        event: String,
        trackId: String? = null,
        mediaUri: String? = null,
        mimeType: String? = null,
        controllerConnected: Boolean? = null,
        playbackState: String? = null,
        playWhenReady: Boolean? = null,
        isPlaying: Boolean? = null,
        suppressionReason: String? = null,
        error: PlaybackErrorDetail? = null,
        note: String? = null
    ): PlaybackDiagnosticEvent = PlaybackDiagnosticEvent(
        sequence = sequence,
        timestampEpochMs = timestampEpochMs,
        source = source,
        event = event,
        trackId = trackId,
        mediaUri = mediaUri,
        mimeType = mimeType,
        controllerConnected = controllerConnected,
        playbackState = playbackState,
        playWhenReady = playWhenReady,
        isPlaying = isPlaying,
        suppressionReason = suppressionReason,
        error = error,
        note = note
    )
}

/**
 * Bounded, thread-safe in-memory recorder producing immutable [PlaybackDiagnosticsSnapshot]
 * updates strictly from real observed playback lifecycle events.
 */
class PlaybackDiagnosticsRecorder(
    private val maxEvents: Int = DEFAULT_MAX_EVENTS
) {
    private val lock = Any()
    private val boundedMax = maxEvents.coerceAtLeast(1)
    private var nextSequence: Long = 1L
    private var snapshot: PlaybackDiagnosticsSnapshot = PlaybackDiagnosticsSnapshot()

    val currentSnapshot: PlaybackDiagnosticsSnapshot
        get() = synchronized(lock) { snapshot }

    fun record(
        timestampEpochMs: Long,
        source: String,
        event: String,
        trackId: String? = null,
        mediaUri: String? = null,
        mimeType: String? = null,
        controllerConnected: Boolean? = null,
        playbackState: String? = null,
        playWhenReady: Boolean? = null,
        isPlaying: Boolean? = null,
        suppressionReason: String? = null,
        error: PlaybackErrorDetail? = null,
        clearError: Boolean = false,
        successfulTransitionLabel: String? = null,
        note: String? = null
    ): PlaybackDiagnosticEvent = synchronized(lock) {
        val resolvedTrackId = trackId ?: snapshot.selectedTrackId
        val resolvedMediaUri = mediaUri ?: snapshot.mediaUri
        val resolvedMimeType = mimeType ?: snapshot.mimeType
        val resolvedConnected = controllerConnected ?: snapshot.serviceConnected
        val resolvedState = playbackState ?: snapshot.playbackState
        val resolvedPlayWhenReady = playWhenReady ?: snapshot.playWhenReady
        val resolvedIsPlaying = isPlaying ?: snapshot.isPlaying
        val resolvedSuppression = suppressionReason ?: snapshot.suppressionReason

        val entry = PlaybackDiagnosticEvent(
            sequence = nextSequence++,
            timestampEpochMs = timestampEpochMs,
            source = source,
            event = event,
            trackId = resolvedTrackId,
            mediaUri = resolvedMediaUri,
            mimeType = resolvedMimeType,
            controllerConnected = resolvedConnected,
            playbackState = resolvedState,
            playWhenReady = resolvedPlayWhenReady,
            isPlaying = resolvedIsPlaying,
            suppressionReason = resolvedSuppression,
            error = error,
            note = note
        )

        val updatedError = when {
            error != null -> error
            clearError -> null
            else -> snapshot.lastError
        }

        val updatedTransition = successfulTransitionLabel?.takeIf { it.isNotBlank() }
            ?: snapshot.lastSuccessfulTransition

        val updatedEvents = (snapshot.recentEvents + entry).takeLast(boundedMax)

        snapshot = PlaybackDiagnosticsSnapshot(
            serviceConnected = resolvedConnected,
            selectedTrackId = resolvedTrackId,
            mediaUri = resolvedMediaUri,
            mimeType = resolvedMimeType,
            playbackState = resolvedState,
            playWhenReady = resolvedPlayWhenReady,
            isPlaying = resolvedIsPlaying,
            suppressionReason = resolvedSuppression,
            lastError = updatedError,
            lastSuccessfulTransition = updatedTransition,
            recentEvents = updatedEvents
        )

        entry
    }

    /**
     * Updates live state fields without appending a duplicate event entry, keeping the
     * recorder as the single source of truth for [PlaybackDiagnosticsSnapshot].
     */
    fun syncState(
        serviceConnected: Boolean? = null,
        selectedTrackId: String? = null,
        mediaUri: String? = null,
        mimeType: String? = null,
        playbackState: String? = null,
        playWhenReady: Boolean? = null,
        isPlaying: Boolean? = null,
        suppressionReason: String? = null,
        lastError: PlaybackErrorDetail? = null
    ): PlaybackDiagnosticsSnapshot = synchronized(lock) {
        val updated = snapshot.copy(
            serviceConnected = serviceConnected ?: snapshot.serviceConnected,
            selectedTrackId = selectedTrackId ?: snapshot.selectedTrackId,
            mediaUri = mediaUri ?: snapshot.mediaUri,
            mimeType = mimeType ?: snapshot.mimeType,
            playbackState = playbackState ?: snapshot.playbackState,
            playWhenReady = playWhenReady ?: snapshot.playWhenReady,
            isPlaying = isPlaying ?: snapshot.isPlaying,
            suppressionReason = suppressionReason ?: snapshot.suppressionReason,
            lastError = lastError ?: snapshot.lastError
        )
        snapshot = updated
        updated
    }

    /**
     * Explicit reset of the last recorded error (e.g., user dismissing the error banner).
     */
    fun clearError(
        timestampEpochMs: Long,
        source: String,
        reason: String = "explicit_reset"
    ): PlaybackDiagnosticEvent = record(
        timestampEpochMs = timestampEpochMs,
        source = source,
        event = "errorCleared",
        clearError = true,
        note = reason
    )

    companion object {
        const val DEFAULT_MAX_EVENTS: Int = 20
    }
}


/** MediaSession command contract for reading the authoritative service-side player snapshot. */
object PlaybackDiagnosticsSessionContract {
    const val ACTION_GET_STATE: String = "com.auralis.music.action.GET_PLAYBACK_DIAGNOSTICS"
    const val KEY_QUEUE_SIZE: String = "playback_diagnostics_queue_size"
    const val KEY_TRACK_ID: String = "playback_diagnostics_track_id"
    const val KEY_MEDIA_URI: String = "playback_diagnostics_media_uri"
    const val KEY_MIME_TYPE: String = "playback_diagnostics_mime_type"
    const val KEY_PLAYBACK_STATE: String = "playback_diagnostics_state"
    const val KEY_PLAY_WHEN_READY: String = "playback_diagnostics_play_when_ready"
    const val KEY_IS_PLAYING: String = "playback_diagnostics_is_playing"
    const val KEY_SUPPRESSION: String = "playback_diagnostics_suppression"
    const val KEY_ERROR: String = "playback_diagnostics_error"
}
