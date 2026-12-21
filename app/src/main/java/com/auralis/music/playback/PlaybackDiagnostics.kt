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
 * Ordered stages for tracing every Player control interaction from UI tap to Media3 confirmation.
 */
enum class CommandTraceStage(val label: String) {
    UI_TAP_RECEIVED("1:UI_TAP"),
    CLIENT_ENTERED("2:CLIENT_ENTERED"),
    COMMAND_CHECKED("3:CMD_CHECK"),
    COMMAND_ACCEPTED("4:ACCEPTED"),
    COMMAND_REJECTED("4:REJECTED"),
    COMMAND_DISPATCHED("5:DISPATCHED"),
    SERVICE_RECEIVED("6:SERVICE_RECEIVED"),
    STATE_CHANGED("7:STATE_CHANGED"),
    COMMAND_FAILED("7:FAILED")
}

/**
 * Build identification displayed inside Playback Diagnostics to verify the installed APK.
 */
data class PlaybackBuildInfo(
    val versionName: String = "unknown",
    val versionCode: Int = 0,
    val buildTimestamp: String = "unknown",
    val buildId: String = "unknown",
    val stage1Marker: String = "unknown"
)

/**
 * Single timestamped stage record inside the temporary on-device Playback Command Trace panel.
 */
data class PlaybackCommandTraceEvent(
    val sequence: Long,
    val timestampEpochMs: Long,
    val control: String,
    val stage: CommandTraceStage,
    val detail: String,
    val isError: Boolean = false,
    val serviceSequence: Long? = null
) {
    fun formatUtcTime(): String {
        val dayMs = ((timestampEpochMs % 86_400_000L) + 86_400_000L) % 86_400_000L
        val hours = dayMs / 3_600_000L
        val minutes = (dayMs % 3_600_000L) / 60_000L
        val seconds = (dayMs % 60_000L) / 1_000L
        val millis = dayMs % 1_000L
        return "${hours.toString().padStart(2, '0')}:" +
            "${minutes.toString().padStart(2, '0')}:" +
            "${seconds.toString().padStart(2, '0')}." +
            millis.toString().padStart(3, '0')
    }

    fun toLogLine(): String =
        "#${sequence} [${formatUtcTime()}] [$control] ${stage.label} — $detail"
}

/**
 * Immediate user-visible feedback emitted for taps, rejections, disconnects, errors, or confirmed state changes.
 */
data class PlaybackControlFeedback(
    val sequence: Long,
    val control: String,
    val message: String,
    val isWarningOrError: Boolean = false,
    val timestampEpochMs: Long = 0L
)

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
    val recentEvents: List<PlaybackDiagnosticEvent> = emptyList(),
    val buildInfo: PlaybackBuildInfo = PlaybackBuildInfo(),
    val queueSize: Int = 0,
    val availableCommandsSummary: String = "Unknown",
    val commandTraceEvents: List<PlaybackCommandTraceEvent> = emptyList(),
    val latestControlFeedback: PlaybackControlFeedback? = null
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
 * Pure-Kotlin length-prefixed serializer for transferring service-side command trace events
 * inside a MediaSession diagnostics Bundle without delimiter escaping bugs.
 */
object ServiceCommandTraceCodec {
    data class Entry(
        val serviceSequence: Long,
        val timestampEpochMs: Long,
        val control: String,
        val detail: String
    )

    fun encode(entries: List<Entry>): String = buildString {
        appendField(entries.size.toString())
        for (entry in entries) {
            appendField(entry.serviceSequence.toString())
            appendField(entry.timestampEpochMs.toString())
            appendField(entry.control)
            appendField(entry.detail)
        }
    }

    fun decode(encoded: String?): List<Entry> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return try {
            var pos = 0
            fun readField(): String {
                val colon = encoded.indexOf(':', pos)
                require(colon > pos)
                val length = encoded.substring(pos, colon).toInt()
                require(length >= 0)
                val start = colon + 1
                val end = start + length
                require(end <= encoded.length && end < encoded.length && encoded[end] == ';')
                pos = end + 1
                return encoded.substring(start, end)
            }
            val count = readField().toInt()
            require(count in 0..MAX_ENTRIES)
            buildList(count) {
                repeat(count) {
                    val seq = readField().toLong()
                    val ts = readField().toLong()
                    val control = readField()
                    val detail = readField()
                    add(Entry(seq, ts, control, detail))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun StringBuilder.appendField(value: String) {
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private const val MAX_ENTRIES = 64
}

/**
 * Bounded, thread-safe in-memory recorder for service-side Stage 6 command receipts.
 */
class ServiceCommandTraceBuffer(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val lock = Any()
    private val boundedMax = maxEntries.coerceAtLeast(1)
    private var nextSeq: Long = 1L
    private val entries = ArrayDeque<ServiceCommandTraceCodec.Entry>()

    fun record(
        timestampEpochMs: Long,
        control: String,
        detail: String
    ): ServiceCommandTraceCodec.Entry = synchronized(lock) {
        val entry = ServiceCommandTraceCodec.Entry(
            serviceSequence = nextSeq++,
            timestampEpochMs = timestampEpochMs,
            control = control,
            detail = detail
        )
        entries.addLast(entry)
        while (entries.size > boundedMax) {
            entries.removeFirst()
        }
        entry
    }

    fun snapshot(): List<ServiceCommandTraceCodec.Entry> = synchronized(lock) {
        entries.toList()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 24
    }
}

/**
 * Bounded, thread-safe in-memory recorder producing immutable [PlaybackDiagnosticsSnapshot]
 * updates strictly from real observed playback lifecycle events.
 */
class PlaybackDiagnosticsRecorder(
    private val maxEvents: Int = DEFAULT_MAX_EVENTS,
    private val maxTraceEvents: Int = DEFAULT_MAX_TRACE_EVENTS
) {
    private val lock = Any()
    private val boundedMax = maxEvents.coerceAtLeast(1)
    private val boundedTraceMax = maxTraceEvents.coerceAtLeast(1)
    private var nextSequence: Long = 1L
    private var nextTraceSequence: Long = 1L
    private var nextFeedbackSequence: Long = 1L
    private val seenServiceSequences = HashSet<Long>()
    private var snapshot: PlaybackDiagnosticsSnapshot = PlaybackDiagnosticsSnapshot()

    val currentSnapshot: PlaybackDiagnosticsSnapshot
        get() = synchronized(lock) { snapshot }

    fun setBuildInfo(buildInfo: PlaybackBuildInfo): PlaybackDiagnosticsSnapshot = synchronized(lock) {
        snapshot = snapshot.copy(buildInfo = buildInfo)
        snapshot
    }

    fun recordTrace(
        timestampEpochMs: Long,
        control: String,
        stage: CommandTraceStage,
        detail: String,
        isError: Boolean = false,
        feedbackMessage: String? = null,
        feedbackIsWarningOrError: Boolean = isError
    ): PlaybackCommandTraceEvent = synchronized(lock) {
        val entry = PlaybackCommandTraceEvent(
            sequence = nextTraceSequence++,
            timestampEpochMs = timestampEpochMs,
            control = control,
            stage = stage,
            detail = detail,
            isError = isError
        )
        val updatedTraces = (snapshot.commandTraceEvents + entry).takeLast(boundedTraceMax)
        val updatedFeedback = if (feedbackMessage != null) {
            PlaybackControlFeedback(
                sequence = nextFeedbackSequence++,
                control = control,
                message = feedbackMessage,
                isWarningOrError = feedbackIsWarningOrError,
                timestampEpochMs = timestampEpochMs
            )
        } else {
            snapshot.latestControlFeedback
        }
        snapshot = snapshot.copy(
            commandTraceEvents = updatedTraces,
            latestControlFeedback = updatedFeedback
        )
        entry
    }

    fun mergeServiceTraceEntries(entries: List<ServiceCommandTraceCodec.Entry>): List<PlaybackCommandTraceEvent> =
        synchronized(lock) {
            if (entries.isEmpty()) return emptyList()
            val added = mutableListOf<PlaybackCommandTraceEvent>()
            var updatedTraces = snapshot.commandTraceEvents
            for (item in entries) {
                if (seenServiceSequences.add(item.serviceSequence)) {
                    val event = PlaybackCommandTraceEvent(
                        sequence = nextTraceSequence++,
                        timestampEpochMs = item.timestampEpochMs,
                        control = item.control,
                        stage = CommandTraceStage.SERVICE_RECEIVED,
                        detail = "svcSeq=${item.serviceSequence} ${item.detail}",
                        isError = false,
                        serviceSequence = item.serviceSequence
                    )
                    added.add(event)
                    updatedTraces = updatedTraces + event
                }
            }
            if (added.isNotEmpty()) {
                snapshot = snapshot.copy(commandTraceEvents = updatedTraces.takeLast(boundedTraceMax))
            }
            added
        }

    fun clearTrace(): PlaybackDiagnosticsSnapshot = synchronized(lock) {
        snapshot = snapshot.copy(
            commandTraceEvents = emptyList(),
            latestControlFeedback = null
        )
        snapshot
    }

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

        snapshot = snapshot.copy(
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
        lastError: PlaybackErrorDetail? = null,
        queueSize: Int? = null,
        availableCommandsSummary: String? = null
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
            lastError = lastError ?: snapshot.lastError,
            queueSize = queueSize ?: snapshot.queueSize,
            availableCommandsSummary = availableCommandsSummary ?: snapshot.availableCommandsSummary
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
        const val DEFAULT_MAX_TRACE_EVENTS: Int = 40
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
    const val KEY_SERVICE_TRACE: String = "playback_diagnostics_service_trace"
}
