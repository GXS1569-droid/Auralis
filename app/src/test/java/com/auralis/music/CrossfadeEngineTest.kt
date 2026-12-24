package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.CrossfadeSettingsSpec
import com.auralis.music.audio.dsp.DynamicCompressorSpec
import com.auralis.music.audio.dsp.RoomReverbSpec
import com.auralis.music.audio.dsp.SpatialStereoSpec
import com.auralis.music.playback.CrossfadeConfig
import com.auralis.music.playback.CrossfadeCurve
import com.auralis.music.playback.CrossfadeMath
import com.auralis.music.playback.CrossfadePhase
import com.auralis.music.playback.CrossfadeSpec
import com.auralis.music.playback.CrossfadeStateMachine
import com.auralis.music.playback.KeyValueStore
import com.auralis.music.playback.toCrossfadeConfig
import com.auralis.music.ui.screens.CrossfadeUiMath
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Stage 3 Task 6B.4 (Parts 1 & 2):
 * - [CrossfadeMath] equal-power and linear gain curves, bounds, and short-track clamping.
 * - [CrossfadeStateMachine] single-flight lifecycle, stale-callback rejection, cancellation,
 *   manual next / seek / queue-change cancellation, timeouts, and disable/cleanup.
 * - [CrossfadeSettingsSpec] normalization and [AudioProcessingOperations] stage independence.
 * - [AudioProcessingCodec] / [AudioProcessingStore] persistence and 5-way v1 backward compatibility.
 * - [AudioProcessingState.toCrossfadeConfig] and [CrossfadeUiMath] mapping/formatting helpers.
 */
class CrossfadeEngineTest {

    private class InMemoryKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        var putCount: Int = 0

        override fun getString(key: String): String? = map[key]

        override fun putString(key: String, value: String) {
            putCount++
            map[key] = value
        }

        override fun remove(key: String) {
            map.remove(key)
        }
    }

    @Test
    fun equalPowerGainCurvePreservesConstantPowerAcrossTransition() {
        val halfRootTwo = (sqrt(2.0) * 0.5).toFloat()
        val steps = 40
        for (i in 0..steps) {
            val t = i.toDouble() / steps.toDouble()
            val gOut = CrossfadeMath.outgoingGain(t, CrossfadeCurve.EqualPower)
            val gIn = CrossfadeMath.incomingGain(t, CrossfadeCurve.EqualPower)
            val powerSum = gOut * gOut + gIn * gIn
            assertEquals("Equal-power invariant violated at t=$t", 1.0f, powerSum, 1e-5f)
            assertTrue(gOut in 0.0f..1.0f)
            assertTrue(gIn in 0.0f..1.0f)
        }
        assertEquals(halfRootTwo, CrossfadeMath.outgoingGain(0.5, CrossfadeCurve.EqualPower), 1e-5f)
        assertEquals(halfRootTwo, CrossfadeMath.incomingGain(0.5, CrossfadeCurve.EqualPower), 1e-5f)
    }

    @Test
    fun linearGainCurvePreservesConstantAmplitudeSum() {
        val steps = 20
        for (i in 0..steps) {
            val t = i.toDouble() / steps.toDouble()
            val gOut = CrossfadeMath.outgoingGain(t, CrossfadeCurve.Linear)
            val gIn = CrossfadeMath.incomingGain(t, CrossfadeCurve.Linear)
            assertEquals("Linear sum invariant violated at t=$t", 1.0f, gOut + gIn, 1e-5f)
        }
        assertEquals(0.5f, CrossfadeMath.outgoingGain(0.5, CrossfadeCurve.Linear), 1e-6f)
        assertEquals(0.5f, CrossfadeMath.incomingGain(0.5, CrossfadeCurve.Linear), 1e-6f)
    }

    @Test
    fun gainEndpointsAndOutOfRangeOrNonFiniteProgressClampSafely() {
        for (curve in CrossfadeCurve.values()) {
            assertEquals(1.0f, CrossfadeMath.outgoingGain(0.0, curve), 1e-6f)
            assertEquals(0.0f, CrossfadeMath.incomingGain(0.0, curve), 1e-6f)
            assertEquals(0.0f, CrossfadeMath.outgoingGain(1.0, curve), 1e-6f)
            assertEquals(1.0f, CrossfadeMath.incomingGain(1.0, curve), 1e-6f)

            // Below 0 clamps to start
            assertEquals(1.0f, CrossfadeMath.outgoingGain(-0.5, curve), 1e-6f)
            assertEquals(0.0f, CrossfadeMath.incomingGain(-0.5, curve), 1e-6f)

            // Above 1 clamps to end
            assertEquals(0.0f, CrossfadeMath.outgoingGain(1.75, curve), 1e-6f)
            assertEquals(1.0f, CrossfadeMath.incomingGain(1.75, curve), 1e-6f)

            // Non-finite progress safely completes toward incoming track
            assertEquals(0.0f, CrossfadeMath.outgoingGain(Double.NaN, curve), 1e-6f)
            assertEquals(1.0f, CrossfadeMath.incomingGain(Double.NaN, curve), 1e-6f)
            assertEquals(0.0f, CrossfadeMath.outgoingGain(Double.POSITIVE_INFINITY, curve), 1e-6f)
            assertEquals(1.0f, CrossfadeMath.incomingGain(Double.NEGATIVE_INFINITY, curve), 1e-6f)
        }

        assertEquals(0.0, CrossfadeMath.progressAt(-100L, 4_000L), 1e-9)
        assertEquals(0.5, CrossfadeMath.progressAt(2_000L, 4_000L), 1e-9)
        assertEquals(1.0, CrossfadeMath.progressAt(6_000L, 4_000L), 1e-9)
        assertEquals(1.0, CrossfadeMath.progressAt(1_000L, 0L), 1e-9)
    }

    @Test
    fun durationBoundsAndDifferentConfiguredDurationsComputeCorrectly() {
        assertEquals(CrossfadeSpec.MIN_DURATION_MS, CrossfadeSpec.normalizeDurationMs(0L))
        assertEquals(CrossfadeSpec.MIN_DURATION_MS, CrossfadeSpec.normalizeDurationMs(200L))
        assertEquals(4_000L, CrossfadeSpec.normalizeDurationMs(4_000L))
        assertEquals(CrossfadeSpec.MAX_DURATION_MS, CrossfadeSpec.normalizeDurationMs(60_000L))

        assertEquals(
            1_000L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 1_000L,
                outgoingDurationMs = 180_000L,
                incomingDurationMs = 200_000L
            )
        )
        assertEquals(
            4_000L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 4_000L,
                outgoingDurationMs = 180_000L,
                incomingDurationMs = 200_000L
            )
        )
        assertEquals(
            12_000L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 12_000L,
                outgoingDurationMs = 180_000L,
                incomingDurationMs = 200_000L
            )
        )
        // Out-of-range configured durations clamp to [1s, 12s]
        assertEquals(
            12_000L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 30_000L,
                outgoingDurationMs = 180_000L,
                incomingDurationMs = 200_000L
            )
        )
    }

    @Test
    fun shortTracksAreSkippedOrClampedToOverlapFraction() {
        // Outgoing shorter than 3s minimum is skipped
        assertEquals(
            0L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 4_000L,
                outgoingDurationMs = 2_999L,
                incomingDurationMs = 120_000L
            )
        )
        // Incoming shorter than 3s minimum is skipped
        assertEquals(
            0L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 4_000L,
                outgoingDurationMs = 120_000L,
                incomingDurationMs = 2_500L
            )
        )
        // Outgoing 6s track caps 8s crossfade at 45% = 2700ms
        assertEquals(
            2_700L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 8_000L,
                outgoingDurationMs = 6_000L,
                incomingDurationMs = 180_000L
            )
        )
        // Incoming 4s track caps 8s crossfade at 45% = 1800ms
        assertEquals(
            1_800L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 8_000L,
                outgoingDurationMs = 180_000L,
                incomingDurationMs = 4_000L
            )
        )
        // Unknown incoming duration (0L) guards against outgoing track alone
        assertEquals(
            1_350L,
            CrossfadeMath.computeEffectiveDurationMs(
                configuredDurationMs = 5_000L,
                outgoingDurationMs = 3_000L,
                incomingDurationMs = 0L
            )
        )
    }

    @Test
    fun repeatOneShuffleAndQueueEndTriggerRulesAreHonored() {
        val enabledConfig = CrossfadeConfig(enabled = true, durationMs = 4_000L, curve = CrossfadeCurve.EqualPower)

        // Repeat One skips crossfade even when remaining time is within overlap window
        assertEquals(
            0L,
            CrossfadeMath.shouldTriggerCrossfade(
                config = enabledConfig,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = true,
                outgoingPositionMs = 177_000L,
                outgoingDurationMs = 180_000L
            )
        )
        // End of queue (hasNextTrack = false) skips crossfade
        assertEquals(
            0L,
            CrossfadeMath.shouldTriggerCrossfade(
                config = enabledConfig,
                isPlaying = true,
                hasNextTrack = false,
                repeatOneEnabled = false,
                outgoingPositionMs = 177_000L,
                outgoingDurationMs = 180_000L
            )
        )
        // Paused playback skips crossfade
        assertEquals(
            0L,
            CrossfadeMath.shouldTriggerCrossfade(
                config = enabledConfig,
                isPlaying = false,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 177_000L,
                outgoingDurationMs = 180_000L
            )
        )
        // Before window does not trigger yet
        assertEquals(
            0L,
            CrossfadeMath.shouldTriggerCrossfade(
                config = enabledConfig,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 170_000L,
                outgoingDurationMs = 180_000L
            )
        )
        // Inside window with next track (sequential or shuffled) triggers full 4s crossfade
        assertEquals(
            4_000L,
            CrossfadeMath.shouldTriggerCrossfade(
                config = enabledConfig,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 176_500L,
                outgoingDurationMs = 180_000L
            )
        )
        // Less than MIN_TRIGGER_REMAINING_MS skips late handoff
        assertEquals(
            0L,
            CrossfadeMath.shouldTriggerCrossfade(
                config = enabledConfig,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 179_850L,
                outgoingDurationMs = 180_000L
            )
        )
    }

    @Test
    fun stateMachineCompletesSingleFlightEqualPowerRampToIdle() {
        val sm = CrossfadeStateMachine(CrossfadeConfig(enabled = true, durationMs = 4_000L))
        assertEquals(CrossfadePhase.IDLE, sm.phase)
        assertFalse(sm.isTransitionActive)

        val id = sm.beginPrepare(
            outgoingMediaId = "track-a",
            incomingWindowIndex = 1,
            incomingMediaId = "track-b",
            effectiveDurationMs = 4_000L,
            nowMs = 1_000L
        )
        assertTrue(id > 0L)
        assertEquals(CrossfadePhase.PREPARING_OUTGOING, sm.phase)
        assertTrue(sm.isTransitionActive)

        val rampMs = sm.onOutgoingReady(id, remainingMs = 3_500L, nowMs = 1_200L)
        assertEquals(3_500L, rampMs)
        assertEquals(CrossfadePhase.WAITING_INCOMING, sm.phase)

        assertTrue(sm.onIncomingPlaying(id, nowMs = 1_300L))
        assertEquals(CrossfadePhase.CROSSFADING, sm.phase)

        val start = sm.stepRamp(id, nowMs = 1_300L)
        assertNotNull(start)
        assertEquals(0.0, start!!.progress, 1e-6)
        assertEquals(1.0f, start.outgoingGain, 1e-5f)
        assertEquals(0.0f, start.incomingGain, 1e-5f)
        assertFalse(start.isComplete)

        val mid = sm.stepRamp(id, nowMs = 3_050L)
        assertNotNull(mid)
        assertEquals(0.5, mid!!.progress, 1e-6)
        assertEquals(1.0f, mid.outgoingGain * mid.outgoingGain + mid.incomingGain * mid.incomingGain, 1e-5f)
        assertFalse(mid.isComplete)

        val end = sm.stepRamp(id, nowMs = 4_800L)
        assertNotNull(end)
        assertEquals(1.0, end!!.progress, 1e-6)
        assertEquals(0.0f, end.outgoingGain, 1e-5f)
        assertEquals(1.0f, end.incomingGain, 1e-5f)
        assertTrue(end.isComplete)

        assertEquals(CrossfadePhase.IDLE, sm.phase)
        assertFalse(sm.isTransitionActive)
        assertEquals(0L, sm.activeTransitionId)
        assertNull(sm.outgoingMediaId)
        assertNull(sm.incomingMediaId)
        assertEquals(-1, sm.incomingWindowIndex)
    }

    @Test
    fun stateMachineRejectsDuplicateTriggersAndStaleTransitionIds() {
        val sm = CrossfadeStateMachine(CrossfadeConfig(enabled = true, durationMs = 4_000L))
        val id1 = sm.beginPrepare("track-a", 1, "track-b", 4_000L, nowMs = 0L)
        assertTrue(id1 > 0L)

        // Second concurrent trigger rejected while first is active
        assertEquals(0L, sm.beginPrepare("track-b", 2, "track-c", 4_000L, nowMs = 100L))

        // Cancel invalidates id1
        assertTrue(sm.cancel())
        assertEquals(0L, sm.onOutgoingReady(id1, remainingMs = 3_000L, nowMs = 200L))
        assertFalse(sm.onIncomingPlaying(id1, nowMs = 250L))
        assertNull(sm.stepRamp(id1, nowMs = 300L))

        // Next transition gets a strictly higher monotonic ID; id1 callbacks still rejected
        val id2 = sm.beginPrepare("track-c", 3, "track-d", 4_000L, nowMs = 500L)
        assertTrue(id2 > id1)
        assertEquals(0L, sm.onOutgoingReady(id1, remainingMs = 3_000L, nowMs = 600L))
        assertEquals(3_000L, sm.onOutgoingReady(id2, remainingMs = 3_000L, nowMs = 600L))
        assertFalse(sm.onIncomingPlaying(id1, nowMs = 700L))
        assertTrue(sm.onIncomingPlaying(id2, nowMs = 700L))
        assertNull(sm.stepRamp(id1, nowMs = 800L))
        assertNotNull(sm.stepRamp(id2, nowMs = 800L))
    }

    @Test
    fun cancelOnSeekManualNextOrQueueChangeIsIdempotentAndAllowsNextTransition() {
        val sm = CrossfadeStateMachine(CrossfadeConfig(enabled = true, durationMs = 4_000L))
        val id1 = sm.beginPrepare("track-1", 1, "track-2", 4_000L, nowMs = 100L)
        assertEquals(4_000L, sm.onOutgoingReady(id1, 4_500L, nowMs = 200L))

        // Simulating seek / manual next / timeline replacement cancellation
        assertTrue(sm.cancel())
        assertFalse(sm.cancel()) // idempotent
        assertEquals(CrossfadePhase.IDLE, sm.phase)
        assertFalse(sm.isTransitionActive)

        // Fresh transition after queue mutation succeeds cleanly
        val id2 = sm.beginPrepare("new-track-1", 1, "new-track-2", 3_000L, nowMs = 1_000L)
        assertTrue(id2 > id1)
        assertEquals(CrossfadePhase.PREPARING_OUTGOING, sm.phase)
    }

    @Test
    fun timeoutsAndInsufficientRemainingTimeAbortSafely() {
        val sm = CrossfadeStateMachine(CrossfadeConfig(enabled = true, durationMs = 4_000L))

        // Timeout during PREPARING_OUTGOING
        val id1 = sm.beginPrepare("a", 1, "b", 4_000L, nowMs = 1_000L)
        assertFalse(sm.isPhaseTimedOut(1_000L + CrossfadeSpec.HANDOFF_PREPARE_TIMEOUT_MS - 1L))
        assertTrue(sm.isPhaseTimedOut(1_000L + CrossfadeSpec.HANDOFF_PREPARE_TIMEOUT_MS))
        assertTrue(sm.cancel())

        // Timeout during WAITING_INCOMING
        val id2 = sm.beginPrepare("a", 1, "b", 4_000L, nowMs = 5_000L)
        assertEquals(4_000L, sm.onOutgoingReady(id2, 4_000L, nowMs = 5_200L))
        assertFalse(sm.isPhaseTimedOut(5_200L + CrossfadeSpec.INCOMING_START_TIMEOUT_MS - 1L))
        assertTrue(sm.isPhaseTimedOut(5_200L + CrossfadeSpec.INCOMING_START_TIMEOUT_MS))
        assertTrue(sm.cancel())

        // Outgoing ready with less than MIN_EFFECTIVE_DURATION_MS aborts cleanly back to IDLE
        val id3 = sm.beginPrepare("a", 1, "b", 4_000L, nowMs = 9_000L)
        assertEquals(0L, sm.onOutgoingReady(id3, CrossfadeSpec.MIN_EFFECTIVE_DURATION_MS - 1L, nowMs = 9_100L))
        assertEquals(CrossfadePhase.IDLE, sm.phase)
        assertFalse(sm.isTransitionActive)
    }

    @Test
    fun disablingConfigBlocksNewTransitionsAndSupportsLifecycleCleanup() {
        val sm = CrossfadeStateMachine(CrossfadeConfig(enabled = false, durationMs = 4_000L))
        assertEquals(0L, sm.beginPrepare("a", 1, "b", 4_000L, nowMs = 0L))

        // Enable, start transition, then disable and cancel as service lifecycle does
        sm.updateConfig(CrossfadeConfig(enabled = true, durationMs = 20_000L))
        assertEquals(CrossfadeSpec.MAX_DURATION_MS, sm.config.durationMs)
        val id = sm.beginPrepare("a", 1, "b", 4_000L, nowMs = 100L)
        assertTrue(id > 0L)

        sm.updateConfig(CrossfadeConfig(enabled = false, durationMs = 4_000L))
        assertTrue(sm.cancel())
        assertEquals(CrossfadePhase.IDLE, sm.phase)
        assertEquals(0L, sm.beginPrepare("b", 2, "c", 4_000L, nowMs = 200L))
    }

    @Test
    fun crossfadeSettingsOperationsNormalizeAndStayIndependentOfDspStages() {
        val base = AudioProcessingState(
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.45f,
            compressorEnabled = true,
            compressorThresholdDb = -24.0f,
            reverbEnabled = true,
            reverbWetLevel = 0.38f,
            updatedAtEpochMs = 1_000L
        )

        val enabled = AudioProcessingOperations.setCrossfadeEnabled(base, enabled = true, nowEpochMs = 2_000L)
        assertTrue(enabled.crossfadeEnabled)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_DURATION_SEC, enabled.crossfadeDurationSec, 1e-6f)
        assertFalse(base.hasSameSettingsAs(enabled))
        assertEquals(1.45f, enabled.spatialStereoWidth, 1e-6f)
        assertEquals(-24.0f, enabled.compressorThresholdDb, 1e-6f)
        assertEquals(0.38f, enabled.reverbWetLevel, 1e-6f)

        val customDur = AudioProcessingOperations.setCrossfadeDurationSec(enabled, durationSec = 7.5f, nowEpochMs = 3_000L)
        assertEquals(7.5f, customDur.crossfadeDurationSec, 1e-6f)
        assertFalse(CrossfadeSettingsSpec.isAtDefaultParameters(customDur))

        // Clamp out-of-range and sanitize NaN/Infinity
        assertEquals(
            CrossfadeSettingsSpec.MIN_DURATION_SEC,
            AudioProcessingOperations.setCrossfadeDurationSec(customDur, -5.0f).crossfadeDurationSec,
            1e-6f
        )
        assertEquals(
            CrossfadeSettingsSpec.MAX_DURATION_SEC,
            AudioProcessingOperations.setCrossfadeDurationSec(customDur, 99.0f).crossfadeDurationSec,
            1e-6f
        )
        assertEquals(
            CrossfadeSettingsSpec.DEFAULT_DURATION_SEC,
            CrossfadeSettingsSpec.normalizeDurationSec(Float.NaN),
            1e-6f
        )
        assertEquals(
            CrossfadeSettingsSpec.DEFAULT_DURATION_SEC,
            CrossfadeSettingsSpec.normalizeDurationSec(Float.POSITIVE_INFINITY),
            1e-6f
        )

        // Reset defaults restores 4.0 s while keeping crossfadeEnabled == true
        val reset = AudioProcessingOperations.resetCrossfadeDefaults(customDur, nowEpochMs = 4_000L)
        assertTrue(reset.crossfadeEnabled)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_DURATION_SEC, reset.crossfadeDurationSec, 1e-6f)
        assertTrue(CrossfadeSettingsSpec.isAtDefaultParameters(reset))

        // Config mapping produces expected milliseconds and EqualPower curve
        val config = customDur.toCrossfadeConfig()
        assertTrue(config.enabled)
        assertEquals(7_500L, config.durationMs)
        assertEquals(CrossfadeCurve.EqualPower, config.curve)
    }

    @Test
    fun codecRoundTripsFullV2StateAndMigratesAllFiveHistoricalV1Payloads() {
        val full = AudioProcessingState(
            updatedAtEpochMs = 42_000L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.35f,
            compressorEnabled = true,
            compressorThresholdDb = -22.5f,
            compressorRatio = 3.5f,
            compressorAttackMs = 8.0f,
            compressorReleaseMs = 180.0f,
            compressorKneeDb = 10.0f,
            compressorMakeupGainDb = 2.5f,
            reverbEnabled = true,
            reverbRoomSize = 0.62f,
            reverbDamping = 0.35f,
            reverbWetLevel = 0.30f,
            reverbDryLevel = 0.92f,
            reverbStereoWidth = 0.70f,
            crossfadeEnabled = true,
            crossfadeDurationSec = 6.5f
        )

        val encodedFull = AudioProcessingCodec.encode(full)
        val decodedFull = AudioProcessingCodec.decode(encodedFull)
        assertNotNull(decodedFull)
        assertTrue(full.hasSameSettingsAs(decodedFull!!))
        assertEquals(42_000L, decodedFull.updatedAtEpochMs)

        // Build exact historical v1 payload prefixes
        val legacyBase = buildString {
            appendField("1")
            appendField("true")
            appendField("true")
            appendField("Bass Boost")
            appendField("-5.0")
            appendField("12")
            repeat(12) { appendField("1.0") }
            append("N;")
            appendField("42000")
        }
        val spatialTail = buildString {
            appendField("true")
            appendField("1.35")
        }
        val compTail = buildString {
            appendField("true")
            appendField("-22.5")
            appendField("3.5")
            appendField("8.0")
            appendField("180.0")
            appendField("10.0")
            appendField("2.5")
        }
        val reverbTail = buildString {
            appendField("true")
            appendField("0.62")
            appendField("0.35")
            appendField("0.30")
            appendField("0.92")
            appendField("0.70")
        }
        val crossfadeTail = buildString {
            appendField("true")
            appendField("6.5")
        }

        // 1. Original legacy v1 payload
        val legacyDecoded = AudioProcessingCodec.decode(legacyBase)
        assertNotNull(legacyDecoded)
        assertEquals(42_000L, legacyDecoded!!.updatedAtEpochMs)
        assertEquals(SpatialStereoSpec.DEFAULT_ENABLED, legacyDecoded.spatialStereoEnabled)
        assertEquals(DynamicCompressorSpec.DEFAULT_ENABLED, legacyDecoded.compressorEnabled)
        assertEquals(RoomReverbSpec.DEFAULT_ENABLED, legacyDecoded.reverbEnabled)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_ENABLED, legacyDecoded.crossfadeEnabled)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_DURATION_SEC, legacyDecoded.crossfadeDurationSec, 1e-6f)

        // 2. Spatial Stereo-era v1 payload
        val spatialDecoded = AudioProcessingCodec.decode(legacyBase + spatialTail)
        assertNotNull(spatialDecoded)
        assertTrue(spatialDecoded!!.spatialStereoEnabled)
        assertEquals(1.35f, spatialDecoded.spatialStereoWidth, 1e-6f)
        assertEquals(DynamicCompressorSpec.DEFAULT_ENABLED, spatialDecoded.compressorEnabled)
        assertEquals(RoomReverbSpec.DEFAULT_ENABLED, spatialDecoded.reverbEnabled)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_ENABLED, spatialDecoded.crossfadeEnabled)

        // 3. Dynamic Compressor-era v1 payload
        val compDecoded = AudioProcessingCodec.decode(legacyBase + spatialTail + compTail)
        assertNotNull(compDecoded)
        assertTrue(compDecoded!!.compressorEnabled)
        assertEquals(-22.5f, compDecoded.compressorThresholdDb, 1e-6f)
        assertEquals(RoomReverbSpec.DEFAULT_ENABLED, compDecoded.reverbEnabled)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_ENABLED, compDecoded.crossfadeEnabled)

        // 4. Room Reverb-era v1 payload
        val reverbDecoded = AudioProcessingCodec.decode(legacyBase + spatialTail + compTail + reverbTail)
        assertNotNull(reverbDecoded)
        assertTrue(reverbDecoded!!.reverbEnabled)
        assertEquals(0.62f, reverbDecoded.reverbRoomSize, 1e-6f)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_ENABLED, reverbDecoded.crossfadeEnabled)

        // 5. Full v1 payload migrates all retained settings cleanly
        val fullV1Decoded = AudioProcessingCodec.decode(legacyBase + spatialTail + compTail + reverbTail + crossfadeTail)
        assertNotNull(fullV1Decoded)
        assertTrue(full.hasSameSettingsAs(fullV1Decoded!!))
        assertEquals(42_000L, fullV1Decoded.updatedAtEpochMs)
    }

    @Test
    fun codecRejectsIncompleteOrMalformedCrossfadeFieldsAndStoreSkipsRedundantWrites() {
        val state = AudioProcessingState(crossfadeEnabled = true, crossfadeDurationSec = 5.5f)
        val encoded = AudioProcessingCodec.encode(state)
        val tokens = tokenizeFields(encoded)

        // Partial 1-field crossfade tail must be rejected
        val partialTail = tokens.dropLast(1).joinToString("")
        assertNull(AudioProcessingCodec.decode(partialTail))

        // Invalid boolean in crossfadeEnabled
        val badBool = tokens.toMutableList().apply {
            this[size - 2] = "S3:yes;"
        }.joinToString("")
        assertNull(AudioProcessingCodec.decode(badBool))

        // Non-finite float in crossfadeDurationSec
        val nanDur = tokens.toMutableList().apply {
            this[size - 1] = "S3:NaN;"
        }.joinToString("")
        assertNull(AudioProcessingCodec.decode(nanDur))

        // Trailing garbage field
        assertNull(AudioProcessingCodec.decode(encoded + "S5:extra;"))

        // AudioProcessingStore skips redundant identical saves
        val kv = InMemoryKeyValueStore()
        val store = AudioProcessingStore(kv)
        assertTrue(store.save(state))
        assertEquals(1, kv.putCount)
        assertFalse(store.save(state))
        assertEquals(1, kv.putCount)
        assertTrue(store.save(AudioProcessingOperations.setCrossfadeDurationSec(state, 8.0f)))
        assertEquals(2, kv.putCount)
        assertEquals(8.0f, store.load().crossfadeDurationSec, 1e-6f)
    }

    @Test
    fun crossfadeUiMathSnapsFormatsAndLabelsAccessibilityStrings() {
        assertEquals(1.0f, CrossfadeUiMath.snapDurationSec(0.1f), 1e-6f)
        assertEquals(4.0f, CrossfadeUiMath.snapDurationSec(3.8f), 1e-6f)
        assertEquals(4.5f, CrossfadeUiMath.snapDurationSec(4.3f), 1e-6f)
        assertEquals(12.0f, CrossfadeUiMath.snapDurationSec(25.0f), 1e-6f)
        assertEquals(CrossfadeSettingsSpec.DEFAULT_DURATION_SEC, CrossfadeUiMath.snapDurationSec(Float.NaN), 1e-6f)

        assertEquals("1.0 s", CrossfadeUiMath.formatDurationSec(0.2f))
        assertEquals("4.0 s", CrossfadeUiMath.formatDurationSec(4.0f))
        assertEquals("7.5 s", CrossfadeUiMath.formatDurationSec(7.5f))
        assertEquals("12.0 s", CrossfadeUiMath.formatDurationSec(12.0f))

        assertEquals("4.0 seconds", CrossfadeUiMath.accessibilityDuration(4.0f))
        assertEquals("6.5 seconds", CrossfadeUiMath.accessibilityDuration(6.5f))
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private fun tokenizeFields(encoded: String): List<String> {
        val result = mutableListOf<String>()
        var pos = 0
        while (pos < encoded.length) {
            val start = pos
            when (encoded[pos]) {
                'N' -> {
                    assertEquals(';', encoded[pos + 1])
                    pos += 2
                }
                'S' -> {
                    val colon = encoded.indexOf(':', pos + 1)
                    val len = encoded.substring(pos + 1, colon).toInt()
                    pos = colon + 1 + len
                    assertEquals(';', encoded[pos])
                    pos += 1
                }
                else -> throw AssertionError("Unexpected marker '${encoded[pos]}' at $pos")
            }
            result.add(encoded.substring(start, pos))
        }
        return result
    }
}
