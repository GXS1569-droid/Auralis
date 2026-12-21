package com.auralis.music.audio.visualization

/**
 * Pure-Kotlin bounded rolling waveform envelope generator.
 *
 * Maintains a fixed circular history of `(min, max)` envelope buckets rather than storing raw
 * track audio. For stereo input, each bucket tracks the extremes across **both** channels
 * (`minOf(l, r)` / `maxOf(l, r)`) so hard-panned or out-of-phase transients are never lost.
 */
class WaveformSampler(
    historyBuckets: Int = WaveformSpec.DEFAULT_HISTORY_BUCKETS,
    framesPerBucket: Int = WaveformSpec.DEFAULT_FRAMES_PER_BUCKET
) {
    val historyBuckets: Int = historyBuckets.coerceIn(WaveformSpec.MIN_RESOLUTION, 2048)
    val framesPerBucket: Int = framesPerBucket.coerceIn(16, 4096)

    private val minBuckets = FloatArray(this.historyBuckets)
    private val maxBuckets = FloatArray(this.historyBuckets)

    private var writePos: Int = 0
    private var filledBuckets: Int = 0

    // Partial in-progress bucket accumulator
    private var currentMin: Float = 0.0f
    private var currentMax: Float = 0.0f
    private var framesInCurrentBucket: Int = 0

    val retainedBucketCount: Int
        get() = filledBuckets

    /**
     * Ingests stereo (or duplicated mono) frames into the fixed circular bucket history.
     * Non-finite values are safely sanitized to `0.0f`.
     */
    fun pushStereoSamples(left: FloatArray, right: FloatArray, frameCount: Int) {
        val count = minOf(frameCount, left.size, right.size)
        if (count <= 0) return

        for (i in 0 until count) {
            val l = sanitizeClamped(left[i])
            val r = sanitizeClamped(right[i])
            val lo = if (l < r) l else r
            val hi = if (l > r) l else r

            if (framesInCurrentBucket == 0) {
                currentMin = lo
                currentMax = hi
            } else {
                if (lo < currentMin) currentMin = lo
                if (hi > currentMax) currentMax = hi
            }
            framesInCurrentBucket++

            if (framesInCurrentBucket >= framesPerBucket) {
                commitBucket(currentMin, currentMax)
                framesInCurrentBucket = 0
                currentMin = 0.0f
                currentMax = 0.0f
            }
        }
    }

    /**
     * Ingests mono frames directly into the fixed circular bucket history.
     */
    fun pushMonoSamples(mono: FloatArray, frameCount: Int) {
        val count = minOf(frameCount, mono.size)
        if (count <= 0) return

        for (i in 0 until count) {
            val s = sanitizeClamped(mono[i])
            if (framesInCurrentBucket == 0) {
                currentMin = s
                currentMax = s
            } else {
                if (s < currentMin) currentMin = s
                if (s > currentMax) currentMax = s
            }
            framesInCurrentBucket++

            if (framesInCurrentBucket >= framesPerBucket) {
                commitBucket(currentMin, currentMax)
                framesInCurrentBucket = 0
                currentMin = 0.0f
                currentMax = 0.0f
            }
        }
    }

    /**
     * Produces an immutable `(minValues, maxValues)` snapshot resampled to [resolution] points
     * (clamped to `[WaveformSpec.MIN_RESOLUTION, WaveformSpec.MAX_RESOLUTION]`).
     * Chronological order runs left (`index 0`, oldest) to right (`lastIndex`, newest).
     */
    fun snapshot(resolution: Int = WaveformSpec.DEFAULT_RESOLUTION): Pair<List<Float>, List<Float>> {
        val targetPoints = WaveformSpec.normalizeResolution(resolution)
        val mins = ArrayList<Float>(targetPoints)
        val maxs = ArrayList<Float>(targetPoints)

        // Include partial bucket only as the newest right-hand point when filled buckets are empty
        // or when streaming is actively accumulating.
        val totalAvailable = filledBuckets + if (framesInCurrentBucket > 0) 1 else 0
        if (totalAvailable == 0) {
            repeat(targetPoints) {
                mins.add(0.0f)
                maxs.add(0.0f)
            }
            return mins to maxs
        }

        // Right-align available history so fresh audio scrolls in from the right edge smoothly.
        val windowSize = historyBuckets
        val padCount = (windowSize - totalAvailable).coerceAtLeast(0)

        for (p in 0 until targetPoints) {
            val winStart = (p.toLong() * windowSize.toLong() / targetPoints.toLong()).toInt()
            val winEndExclusive = (((p + 1).toLong() * windowSize.toLong() / targetPoints.toLong()).toInt())
                .coerceAtLeast(winStart + 1)
                .coerceAtMost(windowSize)

            var bucketMin = 0.0f
            var bucketMax = 0.0f
            var hasData = false

            for (w in winStart until winEndExclusive) {
                val dataIndex = w - padCount
                if (dataIndex < 0) continue

                val lo: Float
                val hi: Float
                if (dataIndex < filledBuckets) {
                    val ringIdx = oldestIndexOffset(dataIndex)
                    lo = minBuckets[ringIdx]
                    hi = maxBuckets[ringIdx]
                } else {
                    lo = currentMin
                    hi = currentMax
                }

                if (!hasData) {
                    bucketMin = lo
                    bucketMax = hi
                    hasData = true
                } else {
                    if (lo < bucketMin) bucketMin = lo
                    if (hi > bucketMax) bucketMax = hi
                }
            }

            mins.add(bucketMin)
            maxs.add(bucketMax)
        }

        return mins to maxs
    }

    /**
     * Clears all stored envelope buckets and any in-progress bucket accumulator.
     */
    fun reset() {
        minBuckets.fill(0.0f)
        maxBuckets.fill(0.0f)
        writePos = 0
        filledBuckets = 0
        currentMin = 0.0f
        currentMax = 0.0f
        framesInCurrentBucket = 0
    }

    private fun commitBucket(lo: Float, hi: Float) {
        minBuckets[writePos] = lo
        maxBuckets[writePos] = hi
        writePos = (writePos + 1) % historyBuckets
        if (filledBuckets < historyBuckets) {
            filledBuckets++
        }
    }

    private fun oldestIndexOffset(offsetFromOldest: Int): Int {
        val oldest = if (filledBuckets < historyBuckets) 0 else writePos
        return (oldest + offsetFromOldest) % historyBuckets
    }

    private fun sanitizeClamped(raw: Float): Float {
        if (!raw.isFinite()) return 0.0f
        return raw.coerceIn(-1.0f, 1.0f)
    }
}
