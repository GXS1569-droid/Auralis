package com.auralis.music

import com.auralis.music.audio.visualization.AudioVisualizationHub
import com.auralis.music.audio.visualization.AudioVisualizationPipeline
import com.auralis.music.audio.visualization.LoudnessMeter
import com.auralis.music.audio.visualization.LoudnessMeterSpec
import com.auralis.music.audio.visualization.SpectrumAnalyzer
import com.auralis.music.audio.visualization.SpectrumAnalyzerSpec
import com.auralis.music.audio.visualization.VisualizationConfig
import com.auralis.music.audio.visualization.VisualizationFrame
import com.auralis.music.audio.visualization.VisualizationRefreshRate
import com.auralis.music.audio.visualization.VisualizationRingBuffer
import com.auralis.music.audio.visualization.WaveformSampler
import com.auralis.music.audio.visualization.WaveformSpec
import com.auralis.music.ui.screens.CompressorUiMath
import com.auralis.music.ui.screens.VisualizationUiMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Stage 3 Audio Visualization System (Parts 1 & 2):
 * - [SpectrumAnalyzer] FFT accuracy, log-band aggregation, sensitivity, ballistics, and silence.
 * - [WaveformSampler] bounded circular storage, transient preservation, mono/stereo, resolution.
 * - [LoudnessMeter] true stereo RMS vs sample-peak separation, out-of-phase safety, clip & hold.
 * - [VisualizationRingBuffer] lock-free SPSC overflow safety, generation invalidation, non-finite guards.
 * - [AudioVisualizationPipeline] & [AudioVisualizationHub] lifecycle, format changes, and cleanup.
 * - [VisualizationUiMath] formatting, snapping, badges, and status strings.
 */
class AudioVisualizationTest {

    @Test
    fun spectrumAnalyzer_detectsPeakBandForPureSineAndSeparatesTwoTones() {
        val sampleRate = 48_000
        val analyzer = SpectrumAnalyzer(fftSize = 1024, bandCount = 32)
        analyzer.configure(sampleRateHz = sampleRate, bandCount = 32)

        val sine1k = FloatArray(2048) { n ->
            (0.5 * sin(2.0 * PI * 1000.0 * n / sampleRate)).toFloat()
        }
        analyzer.pushMonoSamples(sine1k, sine1k.size)
        val bands1k = analyzer.analyze(sensitivityDb = 0.0f, dtSec = 0.25)
        val freqs = analyzer.bandCenterFrequenciesHz()

        val peakIdx1k = bands1k.indices.maxByOrNull { bands1k[it] } ?: 0
        val peakFreq1k = freqs[peakIdx1k]
        assertTrue(
            "Expected 1 kHz peak near 1000 Hz, got $peakFreq1k Hz (band $peakIdx1k)",
            peakFreq1k in 750.0f..1350.0f
        )
        assertTrue("Expected strong peak magnitude, got ${bands1k[peakIdx1k]}", bands1k[peakIdx1k] > 0.7f)

        // Reset and verify a 4 kHz tone lands in a strictly higher band
        analyzer.reset()
        val sine4k = FloatArray(2048) { n ->
            (0.5 * sin(2.0 * PI * 4000.0 * n / sampleRate)).toFloat()
        }
        analyzer.pushMonoSamples(sine4k, sine4k.size)
        val bands4k = analyzer.analyze(sensitivityDb = 0.0f, dtSec = 0.25)
        val peakIdx4k = bands4k.indices.maxByOrNull { bands4k[it] } ?: 0
        assertTrue("Expected 4 kHz peak band > 1 kHz peak band", peakIdx4k > peakIdx1k)
        assertTrue(freqs[peakIdx4k] in 3000.0f..5200.0f)

        // Two-tone input (250 Hz + 6 kHz) shows two distinct elevated regions above mid valley
        analyzer.reset()
        val twoTone = FloatArray(2048) { n ->
            (0.4 * sin(2.0 * PI * 250.0 * n / sampleRate) +
                0.4 * sin(2.0 * PI * 6000.0 * n / sampleRate)).toFloat()
        }
        analyzer.pushMonoSamples(twoTone, twoTone.size)
        val twoBands = analyzer.analyze(sensitivityDb = 0.0f, dtSec = 0.25)
        val lowBandIdx = freqs.indices.minByOrNull { abs(freqs[it] - 250.0f) } ?: 0
        val midBandIdx = freqs.indices.minByOrNull { abs(freqs[it] - 1200.0f) } ?: 0
        val highBandIdx = freqs.indices.minByOrNull { abs(freqs[it] - 6000.0f) } ?: 0
        assertTrue(twoBands[lowBandIdx] > twoBands[midBandIdx] + 0.2f)
        assertTrue(twoBands[highBandIdx] > twoBands[midBandIdx] + 0.2f)
    }

    @Test
    fun spectrumAnalyzer_logBandAggregationCoversRangeAndSensitivityScalesOutput() {
        val analyzer = SpectrumAnalyzer(fftSize = 1024, bandCount = 32)
        analyzer.configure(sampleRateHz = 48_000, bandCount = 32)
        val freqs = analyzer.bandCenterFrequenciesHz()

        assertEquals(32, freqs.size)
        assertTrue(freqs.first() >= SpectrumAnalyzerSpec.MIN_FREQUENCY_HZ.toFloat())
        assertTrue(freqs.last() <= SpectrumAnalyzerSpec.MAX_FREQUENCY_HZ.toFloat())
        for (i in 1 until freqs.size) {
            assertTrue("Bands must increase monotonically", freqs[i] > freqs[i - 1])
        }

        // Low bass 80 Hz tone should still register via interpolation even with ~46.9 Hz bin spacing
        val bass = FloatArray(2048) { n -> (0.25 * sin(2.0 * PI * 80.0 * n / 48_000.0)).toFloat() }
        analyzer.pushMonoSamples(bass, bass.size)
        val normal = analyzer.analyze(sensitivityDb = 0.0f, dtSec = 0.25)
        val bassIdx = freqs.indices.minByOrNull { abs(freqs[it] - 80.0f) } ?: 0
        assertTrue("Expected interpolated bass energy > 0.3", normal[bassIdx] > 0.3f)

        // Increasing sensitivity boosts normalized band output monotonically
        analyzer.reset()
        analyzer.pushMonoSamples(bass, bass.size)
        val boosted = analyzer.analyze(sensitivityDb = 12.0f, dtSec = 0.25)
        assertTrue(boosted[bassIdx] > normal[bassIdx])

        analyzer.reset()
        analyzer.pushMonoSamples(bass, bass.size)
        val reduced = analyzer.analyze(sensitivityDb = -12.0f, dtSec = 0.25)
        assertTrue(reduced[bassIdx] < normal[bassIdx])
    }

    @Test
    fun spectrumAnalyzer_silenceAndAttackReleaseBallisticsBehaveSmoothly() {
        val analyzer = SpectrumAnalyzer(fftSize = 1024, bandCount = 16)
        analyzer.configure(sampleRateHz = 48_000, bandCount = 16)

        // Pure silence yields exact zeros
        val zeros = FloatArray(2048)
        analyzer.pushMonoSamples(zeros, zeros.size)
        val silentBands = analyzer.analyze(0.0f, dtSec = 0.033)
        assertTrue(silentBands.all { it == 0.0f })
        assertFalse(analyzer.hasVisibleEnergy())

        // Attack step from 0 with a short dt rises much faster than release falls over equal dt
        val tone = FloatArray(2048) { n -> (0.6 * sin(2.0 * PI * 1000.0 * n / 48_000.0)).toFloat() }
        analyzer.pushMonoSamples(tone, tone.size)
        val attackStep = analyzer.analyze(0.0f, dtSec = 0.02)
        val peakIdx = attackStep.indices.maxByOrNull { attackStep[it] } ?: 0
        val afterOneAttack = attackStep[peakIdx]
        assertTrue(afterOneAttack > 0.4f)

        // Charge to steady state then measure one equal-dt release step
        repeat(6) { analyzer.analyze(0.0f, dtSec = 0.05) }
        val steadyPeak = analyzer.analyze(0.0f, dtSec = 0.05)[peakIdx]
        val releaseStep = analyzer.decayOnly(dtSec = 0.02)[peakIdx]
        val releaseDrop = steadyPeak - releaseStep
        assertTrue(releaseStep > 0.0f && releaseStep < steadyPeak)
        assertTrue("Expected attack rise ($afterOneAttack) > release drop ($releaseDrop)", afterOneAttack > releaseDrop)

        // Repeated idle decay snaps cleanly to zero
        repeat(60) { analyzer.decayOnly(dtSec = 0.05) }
        assertFalse(analyzer.hasVisibleEnergy())
    }

    @Test
    fun waveformSampler_isBoundedPreservesTransientsAndSupportsStereoAndResolutions() {
        val sampler = WaveformSampler(historyBuckets = 64, framesPerBucket = 16)

        // Feed far more audio than history capacity (200 buckets worth)
        val bigBlock = FloatArray(200 * 16) { i ->
            if (i % 100 == 0) 0.95f else 0.1f
        }
        sampler.pushMonoSamples(bigBlock, bigBlock.size)
        assertEquals(64, sampler.retainedBucketCount)

        val (mins32, maxs32) = sampler.snapshot(resolution = 32)
        assertEquals(32, mins32.size)
        assertEquals(32, maxs32.size)
        assertTrue("Transient peak should be preserved", maxs32.any { it >= 0.94f })

        // Resolution clamps cleanly into [MIN_RESOLUTION, MAX_RESOLUTION]
        assertEquals(WaveformSpec.MIN_RESOLUTION, sampler.snapshot(resolution = 4).first.size)
        assertEquals(WaveformSpec.MAX_RESOLUTION, sampler.snapshot(resolution = 5000).first.size)

        // Hard-panned & out-of-phase stereo transients remain visible on both min and max
        sampler.reset()
        val left = FloatArray(64) { if (it == 10) 0.85f else 0.0f }
        val right = FloatArray(64) { if (it == 10) -0.85f else 0.0f }
        sampler.pushStereoSamples(left, right, 64)
        val (sMin, sMax) = sampler.snapshot(resolution = 64)
        assertTrue(sMax.any { it >= 0.84f })
        assertTrue(sMin.any { it <= -0.84f })

        // Reset clears everything to zero
        sampler.reset()
        assertEquals(0, sampler.retainedBucketCount)
        val (zMin, zMax) = sampler.snapshot(32)
        assertTrue(zMin.all { it == 0.0f } && zMax.all { it == 0.0f })
    }

    @Test
    fun loudnessMeter_distinguishesRmsFromPeakHandlesOutOfPhaseStereoAndPeakHold() {
        val meter = LoudnessMeter()
        val amp = 0.5
        val frames = 4800
        val left = FloatArray(frames) { n -> (amp * sin(2.0 * PI * 1000.0 * n / 48_000.0)).toFloat() }
        // Exact out-of-phase right channel: mono sum is zero, true stereo energy is unchanged!
        val right = FloatArray(frames) { n -> -left[n] }

        // Settle RMS attack over several ticks
        var reading = meter.update(left, right, frames, channelCount = 2, dtSec = 0.1)
        repeat(8) {
            reading = meter.update(left, right, frames, channelCount = 2, dtSec = 0.1)
        }

        val expectedRms = (amp / sqrt(2.0)).toFloat()
        assertEquals(expectedRms, reading.rmsLinear, 0.02f)
        assertEquals(amp.toFloat(), reading.peakLinear, 0.01f)
        assertTrue("Peak (${reading.peakDb}) must exceed RMS (${reading.rmsDb})", reading.peakDb > reading.rmsDb + 2.0f)
        assertFalse(reading.isClipping)
        assertFalse(reading.isSilent)

        // Peak hold stays latched during silence for PEAK_HOLD_DURATION_SEC then decays
        val latchedHoldDb = reading.peakHoldDb
        val duringHold = meter.decayOnly(dtSec = 0.5)
        assertEquals(latchedHoldDb, duringHold.peakHoldDb, 0.05f)
        assertTrue("Peak should decay while hold remains latched", duringHold.peakDb < duringHold.peakHoldDb)

        repeat(4) { meter.decayOnly(dtSec = 0.5) }
        val afterHold = meter.decayOnly(dtSec = 0.5)
        assertTrue("Peak hold should decay after hold period expires", afterHold.peakHoldDb < latchedHoldDb - 1.0f)

        // Full-scale sample triggers clip flag; limiter ceiling (-0.5 dBFS ~0.944) does not
        val hot = FloatArray(64) { 0.944f }
        assertFalse(meter.update(hot, hot, 64, channelCount = 1, dtSec = 0.033).isClipping)
        val clipped = FloatArray(64) { 1.0f }
        assertTrue(meter.update(clipped, clipped, 64, channelCount = 1, dtSec = 0.033).isClipping)
    }

    @Test
    fun ringBuffer_handlesOverflowDiscontinuityMonoStereoAndNonFiniteSamples() {
        val ring = VisualizationRingBuffer(requestedCapacityFrames = 1024)
        assertEquals(1024, ring.capacityFrames)

        // Write more frames than capacity without blocking or throwing
        val bigStereo = FloatArray(1500 * 2) { idx -> if (idx % 2 == 0) 0.4f else -0.4f }
        val written = ring.writeInterleavedFloat(bigStereo, frameCount = 1500, offset = 0, channels = 2)
        assertEquals(1024, written)
        assertEquals(476L, ring.droppedFrameCount)

        val dstL = FloatArray(1024)
        val dstR = FloatArray(1024)
        val read = ring.drainInto(dstL, dstR)
        assertEquals(1024, read)
        assertEquals(0.4f, dstL[0], 1e-6f)
        assertEquals(-0.4f, dstR[0], 1e-6f)

        // Non-finite mono input sanitized to 0.0f and duplicated to L & R
        val dirtyMono = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.25f)
        assertEquals(4, ring.writeInterleavedFloat(dirtyMono, frameCount = 4, offset = 0, channels = 1))
        val monoRead = ring.drainInto(dstL, dstR, maxFrames = 4)
        assertEquals(4, monoRead)
        assertEquals(0.0f, dstL[0], 0.0f)
        assertEquals(0.0f, dstL[1], 0.0f)
        assertEquals(0.0f, dstL[2], 0.0f)
        assertEquals(0.25f, dstL[3], 1e-6f)
        assertEquals(0.25f, dstR[3], 1e-6f)

        // Discontinuity increments generation without corrupting consumer readIndex
        val genBefore = ring.currentGeneration
        ring.markDiscontinuity()
        assertEquals(genBefore + 1L, ring.currentGeneration)
    }

    @Test
    fun pipeline_handlesFormatChangesBufferSizesFlushResetAndReleaseCleanly() {
        val pipeline = AudioVisualizationPipeline(ringCapacityFrames = 4096, fftSize = 1024)
        pipeline.onFormatConfigured(sampleRateHz = 48_000, channelCount = 2)

        // Feed stereo tone across uneven chunk sizes
        val tone = FloatArray(2048 * 2) { idx ->
            val frame = idx / 2
            (0.5 * sin(2.0 * PI * 1000.0 * frame / 48_000.0)).toFloat()
        }
        pipeline.onSamplesProcessed(tone, frameCount = 137, offset = 0, channelCount = 2)
        pipeline.onSamplesProcessed(tone, frameCount = 1911, offset = 137 * 2, channelCount = 2)

        val frame48k = pipeline.processPendingAndPublish(nowMs = 100L, isPlaying = true)
        assertTrue(frame48k.isAttached)
        assertTrue(frame48k.hasSignal)
        assertEquals(48_000, frame48k.sampleRateHz)
        assertEquals(2, frame48k.channelCount)
        assertEquals(SpectrumAnalyzerSpec.DEFAULT_BAND_COUNT, frame48k.spectrumBands.size)
        assertEquals(WaveformSpec.DEFAULT_RESOLUTION, frame48k.waveformMin.size)
        assertTrue(frame48k.spectrumBands.any { it > 0.2f })
        assertFalse(frame48k.loudness.isSilent)

        // Seek/flush discards buffered stale audio and clears analyzers
        pipeline.onSamplesProcessed(tone, frameCount = 256, offset = 0, channelCount = 2)
        pipeline.onFlush()
        val afterFlush = pipeline.processPendingAndPublish(nowMs = 133L, isPlaying = true)
        assertTrue(afterFlush.spectrumBands.all { it == 0.0f })
        assertTrue(afterFlush.loudness.isSilent)

        // Switch sample rate & channel layout (32 kHz mono)
        pipeline.onFormatConfigured(sampleRateHz = 32_000, channelCount = 1)
        val monoTone = FloatArray(1024) { n ->
            (0.4 * sin(2.0 * PI * 440.0 * n / 32_000.0)).toFloat()
        }
        pipeline.onSamplesProcessed(monoTone, frameCount = 1024, offset = 0, channelCount = 1)
        val frame32k = pipeline.processPendingAndPublish(nowMs = 200L, isPlaying = true)
        assertEquals(32_000, frame32k.sampleRateHz)
        assertEquals(1, frame32k.channelCount)
        assertTrue(frame32k.hasSignal)

        // Non-finite samples never emit NaN in spectrum, waveform, or loudness
        val bad = FloatArray(512) { Float.NaN }
        pipeline.onSamplesProcessed(bad, frameCount = 512, offset = 0, channelCount = 1)
        val safeFrame = pipeline.processPendingAndPublish(nowMs = 250L, isPlaying = true)
        assertTrue(safeFrame.spectrumBands.all { it.isFinite() })
        assertTrue(safeFrame.waveformMin.all { it.isFinite() })
        assertTrue(safeFrame.waveformMax.all { it.isFinite() })
        assertTrue(safeFrame.loudness.rmsDb.isFinite() && safeFrame.loudness.peakDb.isFinite())

        // Disable stops ingestion & publishes silent frame
        pipeline.updateConfig(VisualizationConfig(enabled = false))
        val disabledFrame = pipeline.processPendingAndPublish(nowMs = 300L, isPlaying = true)
        assertFalse(disabledFrame.hasSignal)
        assertTrue(disabledFrame.loudness.isSilent)

        // Release clears state permanently
        pipeline.release()
        assertTrue(pipeline.isReleased)
        assertEquals(VisualizationFrame.EMPTY, pipeline.latestFrame)
    }

    @Test
    fun visualizationHub_tracksConsumerRefcountAttachDetachAndConfigPropagation() {
        AudioVisualizationHub.resetForTesting()
        var lastCount = -1
        val pipeline = AudioVisualizationPipeline()

        AudioVisualizationHub.attach(pipeline) { count -> lastCount = count }
        assertTrue(AudioVisualizationHub.isAttached)
        assertEquals(0, lastCount)

        assertEquals(1, AudioVisualizationHub.acquireConsumer())
        assertEquals(1, lastCount)
        assertEquals(2, AudioVisualizationHub.acquireConsumer())
        assertEquals(2, lastCount)

        assertEquals(1, AudioVisualizationHub.releaseConsumer())
        assertEquals(0, AudioVisualizationHub.releaseConsumer())
        // Releasing past zero never goes negative
        assertEquals(0, AudioVisualizationHub.releaseConsumer())
        assertEquals(0, AudioVisualizationHub.activeConsumerCount)

        // Config propagation normalizes out-of-range sensitivity
        AudioVisualizationHub.updateConfig(
            VisualizationConfig(
                enabled = true,
                sensitivityDb = 42.0f,
                refreshRate = VisualizationRefreshRate.Smooth
            )
        )
        assertEquals(SpectrumAnalyzerSpec.MAX_SENSITIVITY_DB, pipeline.currentConfig.sensitivityDb, 0.0f)
        assertEquals(VisualizationRefreshRate.Smooth, pipeline.currentConfig.refreshRate)

        AudioVisualizationHub.detach(pipeline)
        assertFalse(AudioVisualizationHub.isAttached)
        assertEquals(VisualizationFrame.EMPTY, AudioVisualizationHub.latestFrame())
        pipeline.release()
        AudioVisualizationHub.resetForTesting()
    }

    @Test
    fun visualizationUiMath_formatsAndLabelsAllStatesAccurately() {
        assertEquals("+6 dB", VisualizationUiMath.formatSensitivityDb(6.2f))
        assertEquals("${CompressorUiMath.MINUS}12 dB", VisualizationUiMath.formatSensitivityDb(-12.4f))
        assertEquals("0 dB", VisualizationUiMath.formatSensitivityDb(Float.NaN))
        assertEquals(SpectrumAnalyzerSpec.MAX_SENSITIVITY_DB, VisualizationUiMath.snapSensitivityDb(99.0f), 0.0f)
        assertEquals(SpectrumAnalyzerSpec.MIN_SENSITIVITY_DB, VisualizationUiMath.snapSensitivityDb(-99.0f), 0.0f)

        assertEquals("${CompressorUiMath.MINUS}∞ dBFS", VisualizationUiMath.formatDbfs(LoudnessMeterSpec.FLOOR_DBFS.toFloat()))
        assertEquals("${CompressorUiMath.MINUS}∞ dBFS", VisualizationUiMath.formatDbfs(Float.NaN))
        assertEquals("${CompressorUiMath.MINUS}12.5 dBFS", VisualizationUiMath.formatDbfs(-12.5f))
        assertEquals("0.0 dBFS", VisualizationUiMath.formatDbfs(0.0f))

        assertEquals("Idle", VisualizationUiMath.channelBadge(2, isAttached = false))
        assertEquals("Mono", VisualizationUiMath.channelBadge(1, isAttached = true))
        assertEquals("Stereo", VisualizationUiMath.channelBadge(2, isAttached = true))
        assertEquals("~2.7 s window", VisualizationUiMath.waveformWindowLabel(48_000))
        assertEquals("~2.7 s window", VisualizationUiMath.waveformWindowLabel(0))

        assertEquals(
            "Connecting to playback service…",
            VisualizationUiMath.statusLine(isConnected = false, configEnabled = true, frame = VisualizationFrame.EMPTY)
        )
        assertEquals(
            "Disabled · analysis paused",
            VisualizationUiMath.statusLine(isConnected = true, configEnabled = false, frame = VisualizationFrame.EMPTY)
        )
        val activeFrame = VisualizationFrame(
            isAttached = true,
            hasSignal = true,
            sampleRateHz = 48_000,
            channelCount = 2
        )
        assertEquals(
            "Active · 48 kHz Stereo post-DSP tap",
            VisualizationUiMath.statusLine(isConnected = true, configEnabled = true, frame = activeFrame)
        )
    }

    @Test
    fun pipeline_captureActiveGatesRingBufferWritesWithoutDroppingOrStalingFrames() {
        val pipeline = AudioVisualizationPipeline()
        pipeline.onFormatConfigured(sampleRateHz = 48_000, channelCount = 2)

        val frames = 128
        val inactiveChunk = FloatArray(frames * 2) { 0.4f }
        pipeline.setCaptureActive(false)
        pipeline.onSamplesProcessed(inactiveChunk, frameCount = frames, offset = 0, channelCount = 2)

        val drainL = FloatArray(256)
        val drainR = FloatArray(256)
        assertEquals(0L, pipeline.ringBuffer.droppedFrameCount)
        assertEquals(0, pipeline.ringBuffer.drainInto(drainL, drainR))

        val activeChunk = FloatArray(frames * 2) { idx -> if (idx % 2 == 0) 0.5f else -0.5f }
        pipeline.setCaptureActive(true)
        pipeline.onSamplesProcessed(activeChunk, frameCount = frames, offset = 0, channelCount = 2)

        assertEquals(0L, pipeline.ringBuffer.droppedFrameCount)
        assertEquals(frames, pipeline.ringBuffer.drainInto(drainL, drainR))
        assertEquals(0.5f, drainL[0], 0.0f)
        assertEquals(-0.5f, drainR[0], 0.0f)
        pipeline.release()
    }
}
