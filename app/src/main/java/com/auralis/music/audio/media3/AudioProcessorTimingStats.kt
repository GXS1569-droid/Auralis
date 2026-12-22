package com.auralis.music.audio.media3

import java.util.concurrent.atomic.AtomicLong

/**
 * Conservative timing thresholds for diagnosing `AuralisEqualizerAudioProcessor.queueInput()`
 * behavior without claiming to detect hardware audio underruns.
 *
 * Rationale:
 * - [LONG_PROCESSING_THRESHOLD_NS] (10 ms): Typical 4096-frame / 48 kHz PCM chunks represent
 *   ~85.3 ms of audio, and in-process DSP work typically completes well under 2 ms. Exceeding
 *   10 ms inside a single `queueInput()` call is a conservative indicator of unusually long
 *   processing time (e.g., CPU preemption, throttling, or contention).
 * - [LONG_INTERVAL_THRESHOLD_NS] (150 ms): Flags unusually large gaps between consecutive
 *   `queueInput()` calls while streaming. A long inter-call interval alone is NOT proof of an
 *   audio underrun; pauses, seeks, buffering, track transitions, or large upstream buffers can
 *   all produce intervals above 150 ms.
 */
object AudioProcessorTimingThresholds {
    const val LONG_PROCESSING_THRESHOLD_NS: Long = 10_000_000L
    const val LONG_INTERVAL_THRESHOLD_NS: Long = 150_000_000L

    fun isLongProcessingCall(durationNs: Long): Boolean =
        durationNs >= LONG_PROCESSING_THRESHOLD_NS

    fun isLongInterCallInterval(intervalNs: Long): Boolean =
        intervalNs >= LONG_INTERVAL_THRESHOLD_NS
}

/**
 * Immutable snapshot of real-time processor timing metrics and active PCM format.
 * Pure Kotlin (no Android or Media3 framework dependencies) for safe JVM testing.
 */
data class AudioProcessorTimingSnapshot(
    val totalProcessedBuffers: Long = 0L,
    val totalProcessedFrames: Long = 0L,
    val lifetimeMaxProcessingDurationNs: Long = 0L,
    val lifetimeLongProcessingCalls: Long = 0L,
    val intervalProcessedBuffers: Long = 0L,
    val intervalProcessedFrames: Long = 0L,
    val lastInterCallIntervalNs: Long = 0L,
    val maxInterCallIntervalNs: Long = 0L,
    val lastProcessingDurationNs: Long = 0L,
    val maxProcessingDurationNs: Long = 0L,
    val longProcessingCalls: Long = 0L,
    val longIntervalCalls: Long = 0L,
    val intervalResetCount: Long = 0L,
    val isConfigured: Boolean = false,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val encodingCode: Int = ENCODING_INVALID,
    val capturedAtMonoNs: Long = 0L
) {
    val encodingLabel: String
        get() = formatEncodingLabel(encodingCode)

    val formatSummary: String
        get() = if (isConfigured && sampleRateHz > 0 && channelCount > 0) {
            "${sampleRateHz}Hz/${channelCount}ch/$encodingLabel"
        } else {
            "UNCONFIGURED"
        }

    fun toCompactSummary(): String =
        "buf=${intervalProcessedBuffers}(tot=$totalProcessedBuffers) " +
            "frames=${intervalProcessedFrames}(tot=$totalProcessedFrames) " +
            "maxProc=${formatNsAsMs(maxProcessingDurationNs)}ms " +
            "longProc=${longProcessingCalls}(tot=$lifetimeLongProcessingCalls) " +
            "maxGap=${formatNsAsMs(maxInterCallIntervalNs)}ms " +
            "longGap=$longIntervalCalls fmt=$formatSummary"

    companion object {
        const val ENCODING_INVALID: Int = 0
        const val ENCODING_PCM_16BIT: Int = 2
        const val ENCODING_PCM_FLOAT: Int = 4

        fun formatEncodingLabel(encodingCode: Int): String = when (encodingCode) {
            ENCODING_PCM_16BIT -> "PCM_16BIT"
            ENCODING_PCM_FLOAT -> "PCM_FLOAT"
            ENCODING_INVALID -> "NONE"
            else -> "ENCODING($encodingCode)"
        }

        /** Locale-independent fixed 2-decimal millisecond formatter (e.g. `1_250_000 ns -> "1.25"`). */
        fun formatNsAsMs(durationNs: Long): String {
            val safeNs = durationNs.coerceAtLeast(0L)
            val hundredthsMs = safeNs / 10_000L
            val wholeMs = hundredthsMs / 100L
            val fracMs = hundredthsMs % 100L
            return "$wholeMs.${fracMs.toString().padStart(2, '0')}"
        }
    }
}

/**
 * Lock-free, allocation-free timing tracker designed for Media3's single audio-processing thread.
 *
 * All hot-path operations (`recordBufferProcessed`, `clearIntervalAnchor`) touch only [AtomicLong]
 * instances with zero locks, allocations, logging, I/O, or callbacks.
 */
class AudioProcessorTimingTracker {
    private val lastEntryMonoNs = AtomicLong(UNSET_NANO_TIME)

    // Lifetime counters preserved across interval resets.
    private val totalProcessedBuffers = AtomicLong(0L)
    private val totalProcessedFrames = AtomicLong(0L)
    private val lifetimeMaxProcessingDurationNs = AtomicLong(0L)
    private val lifetimeLongProcessingCalls = AtomicLong(0L)

    // Interval counters resettable safely from the control/service thread.
    private val intervalProcessedBuffers = AtomicLong(0L)
    private val intervalProcessedFrames = AtomicLong(0L)
    private val lastInterCallIntervalNs = AtomicLong(0L)
    private val maxInterCallIntervalNs = AtomicLong(0L)
    private val lastProcessingDurationNs = AtomicLong(0L)
    private val maxProcessingDurationNs = AtomicLong(0L)
    private val longProcessingCalls = AtomicLong(0L)
    private val longIntervalCalls = AtomicLong(0L)
    private val intervalResetCount = AtomicLong(0L)

    /**
     * Records one processed `queueInput()` buffer invocation.
     * Safe for real-time audio threads: lock-free, allocation-free, no logging, no I/O.
     */
    fun recordBufferProcessed(
        entryNanoTime: Long,
        exitNanoTime: Long,
        frameCount: Int
    ) {
        if (frameCount <= 0) return

        val previousEntry = lastEntryMonoNs.getAndSet(entryNanoTime)
        if (previousEntry != UNSET_NANO_TIME) {
            val rawInterval = entryNanoTime - previousEntry
            if (rawInterval >= 0L) {
                lastInterCallIntervalNs.set(rawInterval)
                updateMax(maxInterCallIntervalNs, rawInterval)
                if (AudioProcessorTimingThresholds.isLongInterCallInterval(rawInterval)) {
                    longIntervalCalls.incrementAndGet()
                }
            }
        }

        val durationNs = (exitNanoTime - entryNanoTime).coerceAtLeast(0L)
        lastProcessingDurationNs.set(durationNs)
        updateMax(maxProcessingDurationNs, durationNs)
        updateMax(lifetimeMaxProcessingDurationNs, durationNs)

        if (AudioProcessorTimingThresholds.isLongProcessingCall(durationNs)) {
            longProcessingCalls.incrementAndGet()
            lifetimeLongProcessingCalls.incrementAndGet()
        }

        val frames = frameCount.toLong()
        intervalProcessedBuffers.incrementAndGet()
        totalProcessedBuffers.incrementAndGet()
        intervalProcessedFrames.addAndGet(frames)
        totalProcessedFrames.addAndGet(frames)
    }

    /**
     * Clears the inter-call interval anchor (e.g., on `flush()` or `reset()`) so the gap across
     * a pause, seek, or reconfigure is not recorded as an inter-call interval spike.
     */
    fun clearIntervalAnchor() {
        lastEntryMonoNs.set(UNSET_NANO_TIME)
    }

    /**
     * Control-thread reset for interval statistics only. Lifetime counters remain intact.
     */
    fun resetIntervalStats() {
        lastEntryMonoNs.set(UNSET_NANO_TIME)
        intervalProcessedBuffers.set(0L)
        intervalProcessedFrames.set(0L)
        lastInterCallIntervalNs.set(0L)
        maxInterCallIntervalNs.set(0L)
        lastProcessingDurationNs.set(0L)
        maxProcessingDurationNs.set(0L)
        longProcessingCalls.set(0L)
        longIntervalCalls.set(0L)
        intervalResetCount.incrementAndGet()
    }

    /**
     * Produces a consistent immutable snapshot safe to call from control/UI threads.
     * For an unconfigured or invalid format, format metadata is normalized to unconfigured values.
     */
    fun snapshot(
        isConfigured: Boolean,
        sampleRateHz: Int,
        channelCount: Int,
        encodingCode: Int,
        capturedAtMonoNs: Long = 0L
    ): AudioProcessorTimingSnapshot {
        val validFormat = isConfigured && sampleRateHz > 0 && channelCount > 0
        return AudioProcessorTimingSnapshot(
            totalProcessedBuffers = totalProcessedBuffers.get(),
            totalProcessedFrames = totalProcessedFrames.get(),
            lifetimeMaxProcessingDurationNs = lifetimeMaxProcessingDurationNs.get(),
            lifetimeLongProcessingCalls = lifetimeLongProcessingCalls.get(),
            intervalProcessedBuffers = intervalProcessedBuffers.get(),
            intervalProcessedFrames = intervalProcessedFrames.get(),
            lastInterCallIntervalNs = lastInterCallIntervalNs.get(),
            maxInterCallIntervalNs = maxInterCallIntervalNs.get(),
            lastProcessingDurationNs = lastProcessingDurationNs.get(),
            maxProcessingDurationNs = maxProcessingDurationNs.get(),
            longProcessingCalls = longProcessingCalls.get(),
            longIntervalCalls = longIntervalCalls.get(),
            intervalResetCount = intervalResetCount.get(),
            isConfigured = validFormat,
            sampleRateHz = if (validFormat) sampleRateHz else 0,
            channelCount = if (validFormat) channelCount else 0,
            encodingCode = if (validFormat) encodingCode else AudioProcessorTimingSnapshot.ENCODING_INVALID,
            capturedAtMonoNs = capturedAtMonoNs
        )
    }

    private fun updateMax(target: AtomicLong, candidate: Long) {
        if (candidate <= 0L) return
        while (true) {
            val current = target.get()
            if (candidate <= current) return
            if (target.compareAndSet(current, candidate)) return
        }
    }

    companion object {
        private const val UNSET_NANO_TIME: Long = Long.MIN_VALUE
    }
}

/**
 * Screen-transition timing snapshot correlating a service-captured processor timing snapshot
 * with screen power state, audio session ID, playback state, suppression reason, and active DSP flags.
 */
data class AudioPipelineTimingEvent(
    val sequence: Long,
    val trigger: String,
    val timestampEpochMs: Long,
    val monotonicNs: Long,
    val audioSessionId: String,
    val playbackState: String,
    val playWhenReady: Boolean,
    val isPlaying: Boolean,
    val suppressionReason: String,
    val dspConfigSummary: String,
    val timing: AudioProcessorTimingSnapshot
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
        "#${sequence} [${formatUtcTime()}] [$trigger] monoNs=$monotonicNs " +
            "session=$audioSessionId state=$playbackState pwr=$playWhenReady playing=$isPlaying " +
            "sup=$suppressionReason dsp=[$dspConfigSummary] ${timing.toCompactSummary()}"
}

/**
 * Bounded, thread-safe in-memory buffer for screen-transition audio pipeline timing snapshots.
 */
class AudioPipelineTimingRingBuffer(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val lock = Any()
    private val boundedMax = maxEntries.coerceAtLeast(1)
    private var nextSeq: Long = 1L
    private val entries = ArrayDeque<AudioPipelineTimingEvent>()

    fun record(
        trigger: String,
        timestampEpochMs: Long,
        monotonicNs: Long,
        audioSessionId: String,
        playbackState: String,
        playWhenReady: Boolean,
        isPlaying: Boolean,
        suppressionReason: String,
        dspConfigSummary: String,
        timing: AudioProcessorTimingSnapshot
    ): AudioPipelineTimingEvent = synchronized(lock) {
        val event = AudioPipelineTimingEvent(
            sequence = nextSeq++,
            trigger = trigger,
            timestampEpochMs = timestampEpochMs,
            monotonicNs = monotonicNs,
            audioSessionId = audioSessionId,
            playbackState = playbackState,
            playWhenReady = playWhenReady,
            isPlaying = isPlaying,
            suppressionReason = suppressionReason,
            dspConfigSummary = dspConfigSummary,
            timing = timing
        )
        entries.addLast(event)
        while (entries.size > boundedMax) {
            entries.removeFirst()
        }
        event
    }

    fun snapshot(): List<AudioPipelineTimingEvent> = synchronized(lock) {
        entries.toList()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 12
    }
}

/**
 * Pure-Kotlin length-prefixed serializer for transferring processor timing snapshots and
 * screen-transition timing snapshots inside MediaSession diagnostics Bundles safely.
 */
object AudioPipelineTimingCodec {
    private const val MAX_EVENTS: Int = 24

    fun encodeSnapshot(snapshot: AudioProcessorTimingSnapshot): String = buildString {
        appendSnapshotFields(snapshot)
    }

    fun decodeSnapshot(encoded: String?): AudioProcessorTimingSnapshot? {
        if (encoded.isNullOrEmpty()) return null
        return try {
            val reader = FieldReader(encoded)
            val result = reader.readSnapshot()
            if (reader.hasRemaining()) null else result
        } catch (_: Exception) {
            null
        }
    }

    fun encodeEvents(events: List<AudioPipelineTimingEvent>): String = buildString {
        val bounded = events.takeLast(MAX_EVENTS)
        appendField(bounded.size.toString())
        for (event in bounded) {
            appendField(event.sequence.toString())
            appendField(event.trigger)
            appendField(event.timestampEpochMs.toString())
            appendField(event.monotonicNs.toString())
            appendField(event.audioSessionId)
            appendField(event.playbackState)
            appendField(if (event.playWhenReady) "1" else "0")
            appendField(if (event.isPlaying) "1" else "0")
            appendField(event.suppressionReason)
            appendField(event.dspConfigSummary)
            appendSnapshotFields(event.timing)
        }
    }

    fun decodeEvents(encoded: String?): List<AudioPipelineTimingEvent> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return try {
            val reader = FieldReader(encoded)
            val count = reader.readField().toInt()
            require(count in 0..MAX_EVENTS)
            buildList(count) {
                repeat(count) {
                    val seq = reader.readField().toLong()
                    val trigger = reader.readField()
                    val ts = reader.readField().toLong()
                    val monoNs = reader.readField().toLong()
                    val sessionId = reader.readField()
                    val playbackState = reader.readField()
                    val playWhenReady = reader.readBool()
                    val isPlaying = reader.readBool()
                    val suppression = reader.readField()
                    val dspConfig = reader.readField()
                    val timing = reader.readSnapshot()
                    add(
                        AudioPipelineTimingEvent(
                            sequence = seq,
                            trigger = trigger,
                            timestampEpochMs = ts,
                            monotonicNs = monoNs,
                            audioSessionId = sessionId,
                            playbackState = playbackState,
                            playWhenReady = playWhenReady,
                            isPlaying = isPlaying,
                            suppressionReason = suppression,
                            dspConfigSummary = dspConfig,
                            timing = timing
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun StringBuilder.appendSnapshotFields(snapshot: AudioProcessorTimingSnapshot) {
        appendField(snapshot.totalProcessedBuffers.toString())
        appendField(snapshot.totalProcessedFrames.toString())
        appendField(snapshot.lifetimeMaxProcessingDurationNs.toString())
        appendField(snapshot.lifetimeLongProcessingCalls.toString())
        appendField(snapshot.intervalProcessedBuffers.toString())
        appendField(snapshot.intervalProcessedFrames.toString())
        appendField(snapshot.lastInterCallIntervalNs.toString())
        appendField(snapshot.maxInterCallIntervalNs.toString())
        appendField(snapshot.lastProcessingDurationNs.toString())
        appendField(snapshot.maxProcessingDurationNs.toString())
        appendField(snapshot.longProcessingCalls.toString())
        appendField(snapshot.longIntervalCalls.toString())
        appendField(snapshot.intervalResetCount.toString())
        appendField(if (snapshot.isConfigured) "1" else "0")
        appendField(snapshot.sampleRateHz.toString())
        appendField(snapshot.channelCount.toString())
        appendField(snapshot.encodingCode.toString())
        appendField(snapshot.capturedAtMonoNs.toString())
    }

    private fun StringBuilder.appendField(value: String) {
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private class FieldReader(private val encoded: String) {
        private var pos: Int = 0

        fun hasRemaining(): Boolean = pos < encoded.length

        fun readField(): String {
            val colon = encoded.indexOf(':', pos)
            require(colon > pos)
            val length = encoded.substring(pos, colon).toInt()
            require(length >= 0)
            val start = colon + 1
            val end = start + length
            require(end < encoded.length && encoded[end] == ';')
            pos = end + 1
            return encoded.substring(start, end)
        }

        fun readBool(): Boolean = when (readField()) {
            "1" -> true
            "0" -> false
            else -> throw IllegalArgumentException("Invalid boolean token")
        }

        fun readSnapshot(): AudioProcessorTimingSnapshot = AudioProcessorTimingSnapshot(
            totalProcessedBuffers = readField().toLong(),
            totalProcessedFrames = readField().toLong(),
            lifetimeMaxProcessingDurationNs = readField().toLong(),
            lifetimeLongProcessingCalls = readField().toLong(),
            intervalProcessedBuffers = readField().toLong(),
            intervalProcessedFrames = readField().toLong(),
            lastInterCallIntervalNs = readField().toLong(),
            maxInterCallIntervalNs = readField().toLong(),
            lastProcessingDurationNs = readField().toLong(),
            maxProcessingDurationNs = readField().toLong(),
            longProcessingCalls = readField().toLong(),
            longIntervalCalls = readField().toLong(),
            intervalResetCount = readField().toLong(),
            isConfigured = readBool(),
            sampleRateHz = readField().toInt(),
            channelCount = readField().toInt(),
            encodingCode = readField().toInt(),
            capturedAtMonoNs = readField().toLong()
        )
    }
}
