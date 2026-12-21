package com.auralis.music.audio.visualization

import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded, lock-free, zero-allocation Single-Producer Single-Consumer (SPSC) stereo ring buffer
 * transferring post-DSP PCM frames from the real-time audio thread to the off-audio-thread
 * visualization analyzer.
 *
 * **Thread-safety contract (strict SPSC):**
 * - Producer (audio thread): invokes [onFormatConfigured], [writeInterleavedFloat], [markDiscontinuity],
 *   and [markInactive]. Only the producer writes [writeIndex] and [left]/[right] slots inside the
 *   free region.
 * - Consumer (analysis thread): invokes [drainInto] and reads [currentGeneration] / format metadata.
 *   Only the consumer writes [readIndex].
 * - On overflow, excess incoming frames are cleanly dropped and counted in [droppedFrameCount]
 *   rather than blocking the audio callback or overwriting unread consumer slots.
 * - On seek/flush/format-change, the producer increments [generation] without mutating [readIndex];
 *   the consumer detects the mismatch, discards stale buffered frames, and resets analyzers cleanly.
 */
class VisualizationRingBuffer(
    requestedCapacityFrames: Int = DEFAULT_CAPACITY_FRAMES
) {
    val capacityFrames: Int = nextPowerOfTwo(
        requestedCapacityFrames.coerceIn(MIN_CAPACITY_FRAMES, MAX_CAPACITY_FRAMES)
    )
    private val mask: Int = capacityFrames - 1

    private val leftSamples = FloatArray(capacityFrames)
    private val rightSamples = FloatArray(capacityFrames)

    private val writeIndex = AtomicLong(0L)
    private val readIndex = AtomicLong(0L)
    private val discardWatermark = AtomicLong(0L)
    private val generation = AtomicLong(0L)
    private val droppedFrames = AtomicLong(0L)

    @Volatile
    var sampleRateHz: Int = 0
        private set

    @Volatile
    var channelCount: Int = 0
        private set

    @Volatile
    var isFormatActive: Boolean = false
        private set

    val currentGeneration: Long
        get() = generation.get()

    val droppedFrameCount: Long
        get() = droppedFrames.get()

    /**
     * Marks a new stream format on the producer thread and signals consumer reset via [generation].
     * Records [writeIndex] so stale pre-change samples are discarded without dropping fresh frames
     * written after this format change.
     */
    fun onFormatConfigured(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount !in 1..2) {
            markInactive()
            return
        }
        discardWatermark.set(writeIndex.get())
        this.sampleRateHz = sampleRateHz
        this.channelCount = channelCount
        this.isFormatActive = true
        generation.incrementAndGet()
    }

    /**
     * Signals seek/flush discontinuity without touching consumer-owned [readIndex].
     */
    fun markDiscontinuity() {
        discardWatermark.set(writeIndex.get())
        generation.incrementAndGet()
    }

    /**
     * Marks the stream inactive (stop/reset/unsupported format) and signals consumer cleanup.
     */
    fun markInactive() {
        this.isFormatActive = false
        this.sampleRateHz = 0
        this.channelCount = 0
        discardWatermark.set(writeIndex.get())
        generation.incrementAndGet()
    }

    /**
     * Writes up to [frameCount] interleaved mono or stereo PCM float frames into the ring buffer.
     * Wait-free, lock-free, and zero-allocation. Non-finite samples are sanitized to `0.0f`.
     * Returns the number of frames written; any overflow frames are dropped and counted.
     */
    fun writeInterleavedFloat(
        buffer: FloatArray,
        frameCount: Int,
        offset: Int,
        channels: Int
    ): Int {
        if (frameCount <= 0 || offset < 0 || channels !in 1..2) return 0
        val totalSamples = frameCount.toLong() * channels.toLong()
        if (offset.toLong() + totalSamples > buffer.size.toLong()) return 0

        val currentWrite = writeIndex.get()
        val currentRead = readIndex.get()
        val used = (currentWrite - currentRead).coerceAtLeast(0L)
        val free = (capacityFrames.toLong() - used).coerceAtLeast(0L).toInt()
        if (free <= 0) {
            droppedFrames.addAndGet(frameCount.toLong())
            return 0
        }

        val toWrite = if (frameCount < free) frameCount else free
        val dropped = frameCount - toWrite
        if (dropped > 0) {
            droppedFrames.addAndGet(dropped.toLong())
        }

        var readCursor = offset
        var w = currentWrite
        if (channels == 1) {
            for (i in 0 until toWrite) {
                val raw = buffer[readCursor++]
                val clean = if (raw.isFinite()) raw else 0.0f
                val slot = (w and mask.toLong()).toInt()
                leftSamples[slot] = clean
                rightSamples[slot] = clean
                w++
            }
        } else {
            for (i in 0 until toWrite) {
                val rawL = buffer[readCursor++]
                val rawR = buffer[readCursor++]
                val slot = (w and mask.toLong()).toInt()
                leftSamples[slot] = if (rawL.isFinite()) rawL else 0.0f
                rightSamples[slot] = if (rawR.isFinite()) rawR else 0.0f
                w++
            }
        }

        writeIndex.lazySet(w)
        return toWrite
    }

    /**
     * Consumer-side discard of all currently buffered stale frames (e.g., when disabled/reset).
     */
    fun discardPending() {
        readIndex.lazySet(writeIndex.get())
    }

    /**
     * Consumer-side discard of stale frames written before the most recent format-change,
     * seek/flush, or inactive boundary while preserving any fresh frames written afterward.
     */
    fun discardUpToWatermark() {
        val target = discardWatermark.get()
        val currentRead = readIndex.get()
        if (target > currentRead) {
            readIndex.lazySet(target)
        }
    }

    /**
     * Consumer-side drain of up to [maxFrames] into caller-provided pre-allocated arrays.
     * Returns the number of frames copied (`0` if empty).
     */
    fun drainInto(
        destLeft: FloatArray,
        destRight: FloatArray,
        maxFrames: Int = minOf(destLeft.size, destRight.size)
    ): Int {
        val safeMax = minOf(maxFrames, destLeft.size, destRight.size)
        if (safeMax <= 0) return 0

        val currentRead = readIndex.get()
        val currentWrite = writeIndex.get()
        val available = (currentWrite - currentRead).coerceAtLeast(0L)
        if (available <= 0L) return 0

        val toRead = if (available < safeMax.toLong()) available.toInt() else safeMax
        var r = currentRead
        for (i in 0 until toRead) {
            val slot = (r and mask.toLong()).toInt()
            destLeft[i] = leftSamples[slot]
            destRight[i] = rightSamples[slot]
            r++
        }

        readIndex.lazySet(r)
        return toRead
    }

    companion object {
        /** ~170 ms at 48 kHz (64 KB total for L+R FloatArrays). */
        const val DEFAULT_CAPACITY_FRAMES: Int = 8192
        const val MIN_CAPACITY_FRAMES: Int = 1024
        const val MAX_CAPACITY_FRAMES: Int = 32768

        internal fun nextPowerOfTwo(value: Int): Int {
            var n = 1
            while (n < value && n < (1 shl 30)) {
                n = n shl 1
            }
            return n
        }
    }
}
