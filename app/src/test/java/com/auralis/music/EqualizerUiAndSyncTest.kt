package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.CustomEqualizerSettings
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.playback.AudioProcessingRuntimeSnapshot
import com.auralis.music.playback.AudioProcessingSessionContract
import com.auralis.music.playback.AudioProcessingSyncStateMachine
import com.auralis.music.playback.SyncAction
import com.auralis.music.ui.screens.EqualizerUiMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests covering Task 5 Part 2:
 * - 12-band equalizer specifications, snapping, formatting, and state operations
 * - Preset, Custom, Restore Custom, Reset Flat, EQ bypass, and independent limiter semantics
 * - [AudioProcessingSyncStateMachine] race conditions, disconnect/reconnect, and reconciliation
 */
class EqualizerUiAndSyncTest {

    // --- 12-band spec, snapping, and UI math helpers ---

    @Test
    fun allTwelveBandsHaveExpectedIndicesFrequenciesLabelsAndQFactors() {
        val expectedFrequencies = listOf(
            31, 63, 125, 250, 500, 1000, 2000, 4000, 6000, 8000, 12000, 16000
        )
        val expectedLabels = listOf(
            "31", "63", "125", "250", "500", "1k", "2k", "4k", "6k", "8k", "12k", "16k"
        )
        val expectedQ = listOf(
            1.41, 1.41, 1.41, 1.41, 1.41, 1.41, 1.41, 1.80, 2.87, 2.87, 2.87, 2.87
        )

        assertEquals(12, EqualizerSpec.BAND_COUNT)
        assertEquals(12, EqualizerSpec.BAND_SPECS.size)
        assertEquals(expectedFrequencies, EqualizerSpec.BAND_FREQUENCIES_HZ)
        assertEquals(expectedLabels, EqualizerSpec.BAND_LABELS)

        for (index in 0 until EqualizerSpec.BAND_COUNT) {
            val spec = EqualizerSpec.BAND_SPECS[index]
            assertEquals(index, spec.index)
            assertEquals(expectedFrequencies[index], spec.centerFrequencyHz)
            assertEquals(expectedLabels[index], spec.label)
            assertEquals(expectedQ[index], spec.qFactor, 1e-6)
        }
    }

    @Test
    fun snapGainToStepHandlesMinMaxMidpointAndHalfDecibelSteps() {
        assertEquals(
            -12.0f,
            EqualizerUiMath.snapGainToStep(-15.3f, -12.0f, 12.0f, 0.5f),
            0f
        )
        assertEquals(
            -12.0f,
            EqualizerUiMath.snapGainToStep(-12.0f, -12.0f, 12.0f, 0.5f),
            0f
        )
        assertEquals(
            12.0f,
            EqualizerUiMath.snapGainToStep(12.0f, -12.0f, 12.0f, 0.5f),
            0f
        )
        assertEquals(
            12.0f,
            EqualizerUiMath.snapGainToStep(18.7f, -12.0f, 12.0f, 0.5f),
            0f
        )
        assertEquals(
            0.0f.toRawBits(),
            EqualizerUiMath.snapGainToStep(-0.0f, -12.0f, 12.0f, 0.5f).toRawBits()
        )
        assertEquals(
            0.0f.toRawBits(),
            EqualizerUiMath.snapGainToStep(-0.2f, -12.0f, 12.0f, 0.5f).toRawBits()
        )
        assertEquals(
            0.5f,
            EqualizerUiMath.snapGainToStep(0.3f, -12.0f, 12.0f, 0.5f),
            0f
        )
        assertEquals(
            -3.5f,
            EqualizerUiMath.snapGainToStep(-3.7f, -12.0f, 12.0f, 0.5f),
            0f
        )
        assertEquals(
            6.5f,
            EqualizerUiMath.snapGainToStep(6.26f, -12.0f, 12.0f, 0.5f),
            0f
        )
    }

    @Test
    fun snapGainToStepRejectsNonFiniteInputsAndNonPositiveStep() {
        assertEquals(0.0f, EqualizerUiMath.snapGainToStep(Float.NaN, -12f, 12f, 0.5f), 0f)
        assertEquals(
            0.0f,
            EqualizerUiMath.snapGainToStep(Float.POSITIVE_INFINITY, -12f, 12f, 0.5f),
            0f
        )
        assertEquals(
            0.0f,
            EqualizerUiMath.snapGainToStep(Float.NEGATIVE_INFINITY, -12f, 12f, 0.5f),
            0f
        )
        assertEquals(0.0f, EqualizerUiMath.snapGainToStep(4.0f, -12f, 12f, 0.0f), 0f)
        assertEquals(0.0f, EqualizerUiMath.snapGainToStep(4.0f, -12f, 12f, -0.5f), 0f)
    }

    @Test
    fun formatDbGainUsesTrueMinusSignAndSanitizesNonFiniteAndNegativeZero() {
        val minus = EqualizerUiMath.MINUS_SIGN_CHAR
        assertEquals("+3.5", EqualizerUiMath.formatDbGain(3.5f))
        assertEquals("${minus}4.0", EqualizerUiMath.formatDbGain(-4.0f))
        assertEquals("0.0", EqualizerUiMath.formatDbGain(0.0f))
        assertEquals("0.0", EqualizerUiMath.formatDbGain(-0.0f))
        assertEquals("0.0", EqualizerUiMath.formatDbGain(Float.NaN))
        assertEquals("0.0", EqualizerUiMath.formatDbGain(Float.POSITIVE_INFINITY))
    }

    @Test
    fun formatSampleRateLabelFormatsIntegerAndFractionalRates() {
        assertEquals("—", EqualizerUiMath.formatSampleRateLabel(0))
        assertEquals("—", EqualizerUiMath.formatSampleRateLabel(-48000))
        assertEquals("48 kHz", EqualizerUiMath.formatSampleRateLabel(48000))
        assertEquals("96 kHz", EqualizerUiMath.formatSampleRateLabel(96000))
        assertEquals("44.1 kHz", EqualizerUiMath.formatSampleRateLabel(44100))
    }

    // --- Band, preamp, preset, custom, reset, bypass, and limiter behavior ---

    @Test
    fun editingAnySingleBandPreservesOtherElevenAndSwitchesToCustom() {
        val base = AudioProcessingOperations.applyPreset(
            state = AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            presetName = EqualizerPresets.VOCAL_NAME,
            nowEpochMs = 100L
        )

        for (targetIndex in 0 until EqualizerSpec.BAND_COUNT) {
            val targetGain = EqualizerUiMath.snapGainToStep(
                rawValue = if (base.bandsDb[targetIndex] >= 0f) -6.4f else 7.2f,
                min = EqualizerSpec.MIN_BAND_GAIN_DB,
                max = EqualizerSpec.MAX_BAND_GAIN_DB,
                step = EqualizerSpec.GAIN_STEP_DB
            )
            val updated = AudioProcessingOperations.setBandGain(
                state = base,
                bandIndex = targetIndex,
                gainDb = targetGain,
                nowEpochMs = 200L + targetIndex
            )

            assertTrue(updated.isCustom)
            assertNull(updated.activePresetName)
            assertEquals(EqualizerPresets.CUSTOM_LABEL, updated.displayPresetLabel)
            assertEquals(targetGain, updated.bandsDb[targetIndex], 0f)
            assertEquals(base.preampDb, updated.preampDb, 0f)
            assertEquals(base.eqEnabled, updated.eqEnabled)
            assertEquals(base.limiterEnabled, updated.limiterEnabled)
            for (other in 0 until EqualizerSpec.BAND_COUNT) {
                if (other != targetIndex) {
                    assertEquals(base.bandsDb[other], updated.bandsDb[other], 0f)
                }
            }
            assertEquals(
                CustomEqualizerSettings(preampDb = updated.preampDb, bandsDb = updated.bandsDb),
                updated.savedCustomSettings
            )
        }
    }

    @Test
    fun preampRangeAndHalfDecibelSnappingRespectBoundsAndSwitchToCustom() {
        val initial = AudioProcessingOperations.applyPreset(
            state = AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            presetName = EqualizerPresets.ACOUSTIC_NAME,
            nowEpochMs = 10L
        )

        val lowSnapped = EqualizerUiMath.snapGainToStep(
            rawValue = -20.0f,
            min = EqualizerSpec.MIN_PREAMP_DB,
            max = EqualizerSpec.MAX_PREAMP_DB,
            step = EqualizerSpec.GAIN_STEP_DB
        )
        assertEquals(-12.0f, lowSnapped, 0f)
        val atLow = AudioProcessingOperations.setPreampDb(initial, lowSnapped, nowEpochMs = 20L)
        assertEquals(-12.0f, atLow.preampDb, 0f)
        assertTrue(atLow.isCustom)
        assertEquals(initial.bandsDb, atLow.bandsDb)

        val highSnapped = EqualizerUiMath.snapGainToStep(
            rawValue = 9.4f,
            min = EqualizerSpec.MIN_PREAMP_DB,
            max = EqualizerSpec.MAX_PREAMP_DB,
            step = EqualizerSpec.GAIN_STEP_DB
        )
        assertEquals(6.0f, highSnapped, 0f)
        val atHigh = AudioProcessingOperations.setPreampDb(atLow, highSnapped, nowEpochMs = 30L)
        assertEquals(6.0f, atHigh.preampDb, 0f)

        val midSnapped = EqualizerUiMath.snapGainToStep(
            rawValue = -1.27f,
            min = EqualizerSpec.MIN_PREAMP_DB,
            max = EqualizerSpec.MAX_PREAMP_DB,
            step = EqualizerSpec.GAIN_STEP_DB
        )
        assertEquals(-1.5f, midSnapped, 0f)
        val atMid = AudioProcessingOperations.setPreampDb(atHigh, midSnapped, nowEpochMs = 40L)
        assertEquals(-1.5f, atMid.preampDb, 0f)
        assertEquals(-1.5f, atMid.savedCustomSettings?.preampDb ?: Float.NaN, 0f)
    }

    @Test
    fun allSevenPresetsApplyExactCurvesAndPreserveToggleStates() {
        val expectedNames = listOf(
            EqualizerPresets.FLAT_NAME,
            EqualizerPresets.ACOUSTIC_NAME,
            EqualizerPresets.BASS_BOOST_NAME,
            EqualizerPresets.VOCAL_NAME,
            EqualizerPresets.ELECTRONIC_NAME,
            EqualizerPresets.LATE_NIGHT_NAME,
            EqualizerPresets.STUDIO_NAME
        )
        assertEquals(7, EqualizerPresets.ALL.size)
        assertEquals(expectedNames, EqualizerPresets.ALL_NAMES)

        val starting = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false)
        for (preset in EqualizerPresets.ALL) {
            val applied = AudioProcessingOperations.applyPreset(starting, preset.name, nowEpochMs = 50L)
            assertFalse(applied.isCustom)
            assertEquals(preset.name, applied.activePresetName)
            assertEquals(preset.preampDb, applied.preampDb, 0f)
            assertEquals(preset.bandsDb, applied.bandsDb)
            assertTrue(applied.eqEnabled)
            assertFalse(applied.limiterEnabled)
        }
    }

    @Test
    fun presetToCustomToPresetAndRestoreCustomAvailabilityAndRecovery() {
        val flat = AudioProcessingState.DEFAULT
        assertFalse(flat.hasSavedCustom)
        assertFalse(EqualizerUiMath.canRestoreCustom(flat))

        val presetStart = AudioProcessingOperations.applyPreset(
            flat, EqualizerPresets.BASS_BOOST_NAME, nowEpochMs = 1L
        )
        assertFalse(EqualizerUiMath.canRestoreCustom(presetStart))

        val custom1 = AudioProcessingOperations.setBandGain(presetStart, 0, 8.5f, nowEpochMs = 2L)
        val custom2 = AudioProcessingOperations.setPreampDb(custom1, -4.5f, nowEpochMs = 3L)
        assertTrue(custom2.isCustom)
        assertTrue(custom2.hasSavedCustom)
        assertFalse(EqualizerUiMath.canRestoreCustom(custom2))

        val switched = AudioProcessingOperations.applyPreset(
            custom2, EqualizerPresets.ELECTRONIC_NAME, nowEpochMs = 4L
        )
        assertEquals(EqualizerPresets.ELECTRONIC_NAME, switched.activePresetName)
        assertTrue(EqualizerUiMath.canRestoreCustom(switched))

        val restored = AudioProcessingOperations.restoreCustom(switched, nowEpochMs = 5L)
        assertTrue(restored.isCustom)
        assertFalse(EqualizerUiMath.canRestoreCustom(restored))
        assertEquals(custom2.preampDb, restored.preampDb, 0f)
        assertEquals(custom2.bandsDb, restored.bandsDb)
    }

    @Test
    fun resetFlatZerosCurvePreservesSavedCustomAndIndependentToggles() {
        val custom = AudioProcessingOperations.setBandGain(
            state = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            bandIndex = 5,
            gainDb = 4.5f,
            nowEpochMs = 10L
        )
        assertFalse(EqualizerUiMath.isAtExactFlat(custom))

        val reset = AudioProcessingOperations.resetToFlat(custom, nowEpochMs = 20L)
        assertTrue(EqualizerUiMath.isAtExactFlat(reset))
        assertEquals(EqualizerPresets.FLAT_NAME, reset.activePresetName)
        assertEquals(0.0f, reset.preampDb, 0f)
        assertEquals(EqualizerSpec.FLAT_BANDS_DB, reset.bandsDb)
        assertTrue(reset.eqEnabled)
        assertFalse(reset.limiterEnabled)
        assertTrue(EqualizerUiMath.canRestoreCustom(reset))

        val recovered = AudioProcessingOperations.restoreCustom(reset, nowEpochMs = 30L)
        assertEquals(4.5f, recovered.bandsDb[5], 0f)
        assertTrue(recovered.isCustom)
    }

    @Test
    fun eqBypassPreservesCurvePreampPresetCustomAndLimiterState() {
        val custom = AudioProcessingOperations.setPreampDb(
            state = AudioProcessingOperations.setBandGain(
                state = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = true),
                bandIndex = 2,
                gainDb = 6.0f,
                nowEpochMs = 1L
            ),
            preampDb = -3.0f,
            nowEpochMs = 2L
        )

        val bypassed = AudioProcessingOperations.setEqEnabled(custom, false, nowEpochMs = 3L)
        assertFalse(bypassed.eqEnabled)
        assertTrue(bypassed.limiterEnabled)
        assertEquals(custom.bandsDb, bypassed.bandsDb)
        assertEquals(custom.preampDb, bypassed.preampDb, 0f)
        assertEquals(custom.activePresetName, bypassed.activePresetName)
        assertEquals(custom.savedCustomSettings, bypassed.savedCustomSettings)

        val reEnabled = AudioProcessingOperations.setEqEnabled(bypassed, true, nowEpochMs = 4L)
        assertTrue(reEnabled.eqEnabled)
        assertTrue(reEnabled.limiterEnabled)
        assertTrue(reEnabled.hasSameSettingsAs(custom))
    }

    @Test
    fun limiterToggleRemainsIndependentOfEqBypass() {
        val eqOffLimiterOn = AudioProcessingState.DEFAULT.copy(
            eqEnabled = false,
            limiterEnabled = true,
            activePresetName = EqualizerPresets.STUDIO_NAME,
            preampDb = EqualizerPresets.STUDIO.preampDb,
            bandsDb = EqualizerPresets.STUDIO.bandsDb
        )
        val eqOffLimiterOff = AudioProcessingOperations.setLimiterEnabled(eqOffLimiterOn, false, 10L)
        assertFalse(eqOffLimiterOff.eqEnabled)
        assertFalse(eqOffLimiterOff.limiterEnabled)
        assertEquals(EqualizerPresets.STUDIO.bandsDb, eqOffLimiterOff.bandsDb)
        assertEquals(EqualizerPresets.STUDIO.preampDb, eqOffLimiterOff.preampDb, 0f)

        val eqOnLimiterOff = AudioProcessingOperations.setEqEnabled(eqOffLimiterOff, true, 20L)
        assertTrue(eqOnLimiterOff.eqEnabled)
        assertFalse(eqOnLimiterOff.limiterEnabled)

        val eqOnLimiterOn = AudioProcessingOperations.setLimiterEnabled(eqOnLimiterOff, true, 30L)
        assertTrue(eqOnLimiterOn.eqEnabled)
        assertTrue(eqOnLimiterOn.limiterEnabled)
    }

    // --- AudioProcessingSyncStateMachine synchronization & race tests ---

    @Test
    fun identicalSettingsDoNotProduceRedundantMutations() {
        val initial = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = EqualizerPresets.STUDIO_NAME,
            preampDb = EqualizerPresets.STUDIO.preampDb,
            bandsDb = EqualizerPresets.STUDIO.bandsDb,
            updatedAtEpochMs = 100L
        )
        val machine = AudioProcessingSyncStateMachine(snapshot(initial))

        val differentTimestampOnly = initial.copy(updatedAtEpochMs = 9999L)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(differentTimestampOnly, isConnected = true))
        assertFalse(machine.hasInFlightOrPendingMutation)

        val negativeZeroPreamp = initial.copy(
            activePresetName = null,
            preampDb = -0.0f
        )
        val normalizedZero = AudioProcessingOperations.normalize(negativeZeroPreamp)
        val firstAction = machine.enqueueUserUpdate(normalizedZero, isConnected = true)
        assertTrue(firstAction is SyncAction.DISPATCH_UPDATE)
        assertEquals(
            SyncAction.NONE,
            machine.enqueueUserUpdate(negativeZeroPreamp.copy(preampDb = 0.0f), isConnected = true)
        )
    }

    @Test
    fun rapidConsecutiveBandChangesCoalesceAndPreserveLatestOptimisticState() {
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true)
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val step1 = AudioProcessingOperations.setBandGain(base, 0, 2.0f, 1L)
        val step2 = AudioProcessingOperations.setBandGain(step1, 1, 3.5f, 2L)
        val step3 = AudioProcessingOperations.setBandGain(step2, 2, -4.0f, 3L)

        val a1 = machine.enqueueUserUpdate(step1, isConnected = true)
        assertEquals(SyncAction.DISPATCH_UPDATE(step1), a1)
        val seq1 = machine.onMutationDispatched(step1)

        // While seq1 is in flight, step2 and step3 coalesce without emitting intermediate IPCs.
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(step2, isConnected = true))
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(step3, isConnected = true))
        assertEquals(step3, machine.currentSnapshot.state)
        assertEquals(step3, machine.pendingUpdate)

        // seq1 completes -> merges telemetry and immediately dispatches coalesced step3.
        val afterSeq1 = machine.onMutationCompleted(seq1, true, snapshot(step1, true, 48000, 0))
        assertEquals(SyncAction.DISPATCH_UPDATE(step3), afterSeq1)
        assertEquals(step3, machine.currentSnapshot.state)
        assertEquals(48000, machine.currentSnapshot.sampleRateHz)
        assertNull(machine.pendingUpdate)

        val seq2 = machine.onMutationDispatched(step3)
        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq2, true, snapshot(step3, true, 96000, 0)))
        assertEquals(step3, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)
        assertFalse(machine.hasInFlightOrPendingMutation)
    }

    @Test
    fun olderGetStateResponseDoesNotOverwriteNewerUserMutation() {
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true)
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val refreshTicket = machine.beginRefresh()
        val edited = AudioProcessingOperations.setBandGain(base, 3, 5.0f, 2L)
        val action = machine.enqueueUserUpdate(edited, isConnected = true)
        assertEquals(SyncAction.DISPATCH_UPDATE(edited), action)
        machine.onMutationDispatched(edited)

        // Older GET_STATE arrives with base settings + fresh telemetry
        machine.onRefreshCompleted(refreshTicket, snapshot(base, active = true, sampleRateHz = 44100, mask = 1 shl 11))

        assertEquals(edited, machine.currentSnapshot.state)
        assertTrue(machine.currentSnapshot.isProcessorActive)
        assertEquals(44100, machine.currentSnapshot.sampleRateHz)
        assertTrue(machine.currentSnapshot.isBandBypassed(11))
    }

    @Test
    fun outOfOrderUpdateSuccessMergesTelemetryWithoutOverwritingNewerSetting() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val s1 = AudioProcessingOperations.applyPreset(base, EqualizerPresets.ACOUSTIC_NAME, 1L)
        val s2 = AudioProcessingOperations.applyPreset(s1, EqualizerPresets.ELECTRONIC_NAME, 2L)

        // Simulate two in-flight dispatches completing out of order.
        val seq1 = machine.onMutationDispatched(s1)
        val seq2 = machine.onMutationDispatched(s2)

        // Newer seq2 completes first
        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq2, true, snapshot(s2, true, 48000, 0)))
        assertEquals(s2, machine.currentSnapshot.state)

        // Older seq1 arrives late with stale state and newer sample rate telemetry
        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq1, true, snapshot(s1, true, 96000, 0)))
        assertEquals(s2, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)

        // Subsequent failure with unavailable refresh must fall back to s2, not stale s1
        val s3 = AudioProcessingOperations.applyPreset(s2, EqualizerPresets.VOCAL_NAME, 3L)
        assertEquals(SyncAction.DISPATCH_UPDATE(s3), machine.enqueueUserUpdate(s3, true))
        val seq3 = machine.onMutationDispatched(s3)
        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq3, false, null))
        val fallbackTicket = machine.beginRefresh()
        machine.revertOptimisticStateIfIdle(fallbackTicket)
        assertEquals(s2, machine.currentSnapshot.state)
    }

    @Test
    fun failedLatestMutationWhileOlderIsInFlightReconcilesOnceIdle() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val s1 = AudioProcessingOperations.setBandGain(base, 0, 4.0f, 1L)
        val s2 = AudioProcessingOperations.setBandGain(s1, 1, -6.0f, 2L)

        val seq1 = machine.onMutationDispatched(s1)
        val seq2 = machine.onMutationDispatched(s2)

        // Latest mutation fails while seq1 is still active -> wait until idle before refresh
        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq2, false, null))
        assertEquals(s2, machine.currentSnapshot.state)

        // Older mutation finishes -> now idle, so reconciliation refresh MUST be requested
        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq1, true, snapshot(s1, true, 48000, 0)))
        assertFalse(machine.hasInFlightOrPendingMutation)
    }

    @Test
    fun failedLatestMutationWhenIdleRequestsRefreshAndReconciles() {
        val authoritative = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT, EqualizerPresets.LATE_NIGHT_NAME, 1L
        )
        val machine = AudioProcessingSyncStateMachine(snapshot(authoritative, true, 48000, 0))

        val failedEdit = AudioProcessingOperations.setBandGain(authoritative, 4, 9.0f, 2L)
        assertEquals(SyncAction.DISPATCH_UPDATE(failedEdit), machine.enqueueUserUpdate(failedEdit, true))
        val seq = machine.onMutationDispatched(failedEdit)

        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq, false, null))

        val refreshTicket = machine.beginRefresh()
        machine.onRefreshCompleted(refreshTicket, snapshot(authoritative, true, 48000, 0))
        assertEquals(authoritative, machine.currentSnapshot.state)
    }

    @Test
    fun successFlagWithNullSnapshotIsTreatedAsFailureAndRequestsRefresh() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val edit = AudioProcessingOperations.setBandGain(base, 6, 3.0f, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(edit), machine.enqueueUserUpdate(edit, true))
        val seq = machine.onMutationDispatched(edit)

        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq, succeeded = true, serviceSnapshot = null))
    }

    @Test
    fun unavailableUpdateCommandRevertsToLastConfirmedStateAndRequestsRefresh() {
        val confirmed = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT, EqualizerPresets.STUDIO_NAME, 1L
        )
        val machine = AudioProcessingSyncStateMachine(snapshot(confirmed, true, 48000, 0))

        val optimistic = AudioProcessingOperations.setBandGain(confirmed, 7, 5.5f, 2L)
        assertEquals(SyncAction.DISPATCH_UPDATE(optimistic), machine.enqueueUserUpdate(optimistic, isConnected = true))
        assertEquals(optimistic, machine.currentSnapshot.state)

        val action = machine.onMutationUnavailable()
        assertEquals(SyncAction.REQUEST_REFRESH, action)
        assertEquals(confirmed, machine.currentSnapshot.state)
        assertNull(machine.pendingUpdate)
    }

    @Test
    fun revertOptimisticStateIfIdleIgnoresStaleTicketAndRevertsCurrentIdleState() {
        val confirmed = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(confirmed, true, 48000, 0))

        val staleTicket = machine.beginRefresh()
        val edit = AudioProcessingOperations.setBandGain(confirmed, 2, 4.0f, 2L)
        assertEquals(SyncAction.DISPATCH_UPDATE(edit), machine.enqueueUserUpdate(edit, isConnected = true))
        val seq = machine.onMutationDispatched(edit)
        machine.onMutationCompleted(seq, succeeded = false, serviceSnapshot = null)

        // Ticket captured before mutation must NOT revert
        machine.revertOptimisticStateIfIdle(staleTicket)
        assertEquals(edit, machine.currentSnapshot.state)

        val currentTicket = machine.beginRefresh()
        machine.revertOptimisticStateIfIdle(currentTicket)
        assertEquals(confirmed, machine.currentSnapshot.state)
    }

    @Test
    fun offlineUpdatesCoalesceSurviveUnexpectedDisconnectAndFlushOnReconnect() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val edit1 = AudioProcessingOperations.setBandGain(base, 0, 2.0f, 1L)
        val edit2 = AudioProcessingOperations.setBandGain(edit1, 1, 4.0f, 2L)

        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(edit1, isConnected = false))
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(edit2, isConnected = false))
        assertEquals(edit2, machine.pendingUpdate)

        machine.onUnexpectedDisconnect()
        assertEquals(edit2, machine.pendingUpdate)
        assertEquals(edit2, machine.currentSnapshot.state)
        assertFalse(machine.currentSnapshot.isProcessorActive)
        assertEquals(0, machine.currentSnapshot.sampleRateHz)
        assertEquals(
            AudioProcessingSessionContract.ALL_BANDS_MASK,
            machine.currentSnapshot.bypassedBandMask
        )

        val flushed = machine.consumePendingUpdateForReconnect()
        assertEquals(edit2, flushed)
        assertNull(machine.pendingUpdate)
    }

    @Test
    fun explicitDisconnectClearsPendingUpdatesAndInvalidatesInFlightTickets() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val oldTicket = machine.beginRefresh()
        val pending = AudioProcessingOperations.setBandGain(base, 9, 6.0f, 1L)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(pending, isConnected = false))
        assertNotNull(machine.pendingUpdate)

        machine.onExplicitDisconnect()
        assertNull(machine.pendingUpdate)
        assertFalse(machine.hasInFlightOrPendingMutation)

        // Pre-disconnect refresh must be ignored because refreshSeq advanced on explicit disconnect.
        val foreign = AudioProcessingOperations.applyPreset(base, EqualizerPresets.VOCAL_NAME, 2L)
        machine.onRefreshCompleted(oldTicket, snapshot(foreign, true, 48000, 0))
        assertEquals(pending, machine.currentSnapshot.state)
        assertFalse(machine.currentSnapshot.isProcessorActive)
    }

    @Test
    fun foregroundRefreshWhileMutationPendingMergesTelemetryOnlyAndUpdatesConfirmedBaseline() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val pendingEdit = AudioProcessingOperations.setBandGain(base, 4, 5.0f, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(pendingEdit), machine.enqueueUserUpdate(pendingEdit, true))
        val seq = machine.onMutationDispatched(pendingEdit)

        val serverOther = AudioProcessingOperations.applyPreset(base, EqualizerPresets.VOCAL_NAME, 2L)
        val foregroundTicket = machine.beginRefresh()
        machine.onRefreshCompleted(foregroundTicket, snapshot(serverOther, true, 48000, 0))

        // Optimistic user edit stays visible while mutation is pending
        assertEquals(pendingEdit, machine.currentSnapshot.state)
        assertEquals(48000, machine.currentSnapshot.sampleRateHz)

        // If the mutation fails and refresh is unavailable, revert uses latest confirmed server state
        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq, false, null))
        val fallbackTicket = machine.beginRefresh()
        machine.revertOptimisticStateIfIdle(fallbackTicket)
        assertEquals(serverOther, machine.currentSnapshot.state)
    }

    @Test
    fun sessionExtrasDoNotOverwriteOptimisticStateWhilePendingButApplyWhenIdle() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val edit = AudioProcessingOperations.setBandGain(base, 1, 7.0f, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(edit), machine.enqueueUserUpdate(edit, true))
        val seq = machine.onMutationDispatched(edit)

        val staleExtrasState = AudioProcessingOperations.applyPreset(base, EqualizerPresets.ACOUSTIC_NAME, 2L)
        machine.onSessionExtras(snapshot(staleExtrasState, true, 44100, 1 shl 11))
        assertEquals(edit, machine.currentSnapshot.state)
        assertEquals(44100, machine.currentSnapshot.sampleRateHz)
        assertTrue(machine.currentSnapshot.isBandBypassed(11))

        // Null extras are ignored
        machine.onSessionExtras(null)
        assertEquals(edit, machine.currentSnapshot.state)

        // Complete mutation, then idle extras apply full authoritative snapshot
        machine.onMutationCompleted(seq, true, snapshot(edit, true, 44100, 1 shl 11))
        val externalChange = AudioProcessingOperations.applyPreset(edit, EqualizerPresets.STUDIO_NAME, 3L)
        machine.onSessionExtras(snapshot(externalChange, true, 96000, 0))
        assertEquals(externalChange, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)
        assertFalse(machine.currentSnapshot.isBandBypassed(11))
    }

    // --- Task 5.3 regression tests: same-frame mutation safety & single-flight coalescing ---

    @Test
    fun multipleDifferentBandChangesBeforeRecompositionPreserveAllEdits() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT.copy(eqEnabled = true)))

        val a1 = machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setBandGain(current, 0, 4.5f, 1L)
        }
        assertTrue(a1 is SyncAction.DISPATCH_UPDATE)
        val firstState = (a1 as SyncAction.DISPATCH_UPDATE).state
        val seq1 = machine.onMutationDispatched(firstState)

        // Bands 3 and 10 changed in the same frame before recomposition / seq1 ack
        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setBandGain(current, 3, -2.5f, 2L)
        })
        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setBandGain(current, 10, 6.0f, 3L)
        })

        val optimistic = machine.currentSnapshot.state
        assertEquals(4.5f, optimistic.bandsDb[0], 0f)
        assertEquals(-2.5f, optimistic.bandsDb[3], 0f)
        assertEquals(6.0f, optimistic.bandsDb[10], 0f)
        assertTrue(optimistic.isCustom)

        val flushed = machine.onMutationCompleted(seq1, true, snapshot(firstState, true, 48000, 0))
        assertTrue(flushed is SyncAction.DISPATCH_UPDATE)
        val finalState = (flushed as SyncAction.DISPATCH_UPDATE).state
        assertEquals(4.5f, finalState.bandsDb[0], 0f)
        assertEquals(-2.5f, finalState.bandsDb[3], 0f)
        assertEquals(6.0f, finalState.bandsDb[10], 0f)
    }

    @Test
    fun bandChangeFollowedImmediatelyByPreampChangePreservesBoth() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT.copy(eqEnabled = true)))

        val first = machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setBandGain(current, 2, 5.0f, 1L)
        }
        val firstState = (first as SyncAction.DISPATCH_UPDATE).state
        val seq1 = machine.onMutationDispatched(firstState)

        val second = machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setPreampDb(current, -3.5f, 2L)
        }
        assertEquals(SyncAction.NONE, second)

        val state = machine.effectiveState
        assertEquals(5.0f, state.bandsDb[2], 0f)
        assertEquals(-3.5f, state.preampDb, 0f)
        assertTrue(state.isCustom)

        val afterAck = machine.onMutationCompleted(seq1, true, snapshot(firstState, true, 48000, 0))
        assertEquals(SyncAction.DISPATCH_UPDATE(state), afterAck)
    }

    @Test
    fun rapidChangesToSameBandCoalesceToFinalValueOnly() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT.copy(eqEnabled = true)))

        val dispatched = mutableListOf<AudioProcessingState>()
        fun send(action: SyncAction): Long? = if (action is SyncAction.DISPATCH_UPDATE) {
            dispatched += action.state
            machine.onMutationDispatched(action.state)
        } else {
            null
        }

        val firstSeq = requireNotNull(send(machine.enqueueUserMutation(true) {
            AudioProcessingOperations.setBandGain(it, 4, 0.5f, 1L)
        }))
        // Rapid drag across 9 more steps while first IPC is in flight
        val dragValues = listOf(1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f, 4.0f, 4.5f, 5.5f)
        for ((idx, value) in dragValues.withIndex()) {
            assertNull(send(machine.enqueueUserMutation(true) {
                AudioProcessingOperations.setBandGain(it, 4, value, 2L + idx)
            }))
        }

        assertEquals(1, dispatched.size)
        assertEquals(5.5f, machine.currentSnapshot.state.bandsDb[4], 0f)

        val nextSeq = requireNotNull(send(machine.onMutationCompleted(firstSeq, true, snapshot(dispatched[0], true, 48000, 0))))
        assertEquals(2, dispatched.size)
        assertEquals(5.5f, dispatched.last().bandsDb[4], 0f)
        assertEquals(SyncAction.NONE, machine.onMutationCompleted(nextSeq, true, snapshot(dispatched.last(), true, 48000, 0)))
    }

    @Test
    fun presetSelectionFollowedImmediatelyByBandEditAppliesEditOnTopOfPreset() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT.copy(eqEnabled = true)))

        val presetAction = machine.enqueueUserMutation(true) {
            AudioProcessingOperations.applyPreset(it, EqualizerPresets.BASS_BOOST_NAME, 1L)
        }
        val presetState = (presetAction as SyncAction.DISPATCH_UPDATE).state
        val seq1 = machine.onMutationDispatched(presetState)

        // Immediate band edit before preset ack/recomposition must modify Bass Boost, not Flat
        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(true) {
            AudioProcessingOperations.setBandGain(it, 6, 3.5f, 2L)
        })

        val effective = machine.effectiveState
        assertTrue(effective.isCustom)
        assertEquals(EqualizerPresets.BASS_BOOST.preampDb, effective.preampDb, 0f)
        assertEquals(EqualizerPresets.BASS_BOOST.bandsDb[0], effective.bandsDb[0], 0f)
        assertEquals(EqualizerPresets.BASS_BOOST.bandsDb[1], effective.bandsDb[1], 0f)
        assertEquals(3.5f, effective.bandsDb[6], 0f)

        val afterPresetAck = machine.onMutationCompleted(seq1, true, snapshot(presetState, true, 48000, 0))
        assertEquals(SyncAction.DISPATCH_UPDATE(effective), afterPresetAck)
    }

    @Test
    fun eqAndLimiterTogglesMixedWithSliderChangesPreserveExactOrderAndSettings() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT))

        val a1 = machine.enqueueUserMutation(true) {
            AudioProcessingOperations.setEqEnabled(it, true, 1L)
        }
        val firstState = (a1 as SyncAction.DISPATCH_UPDATE).state
        val seq1 = machine.onMutationDispatched(firstState)

        machine.enqueueUserMutation(true) { AudioProcessingOperations.setBandGain(it, 1, 4.0f, 2L) }
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setLimiterEnabled(it, false, 3L) }
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setPreampDb(it, -2.5f, 4L) }
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setEqEnabled(it, false, 5L) }
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setLimiterEnabled(it, true, 6L) }

        val effective = machine.effectiveState
        assertFalse(effective.eqEnabled)
        assertTrue(effective.limiterEnabled)
        assertEquals(4.0f, effective.bandsDb[1], 0f)
        assertEquals(-2.5f, effective.preampDb, 0f)
        assertTrue(effective.isCustom)

        val afterAck = machine.onMutationCompleted(seq1, true, snapshot(firstState, true, 48000, 0))
        assertEquals(SyncAction.DISPATCH_UPDATE(effective), afterAck)
    }

    @Test
    fun multiplePendingMutationsEmitOnlySingleInFlightPlusFinalCoalescedDispatch() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT.copy(eqEnabled = true)))
        var ipcCount = 0

        val a1 = machine.enqueueUserMutation(true) { AudioProcessingOperations.setBandGain(it, 0, 1.0f, 1L) }
        assertTrue(a1 is SyncAction.DISPATCH_UPDATE)
        ipcCount++
        val firstState = (a1 as SyncAction.DISPATCH_UPDATE).state
        val seq1 = machine.onMutationDispatched(firstState)

        // Mix 5 intermediate mutations across bands, preamp, and toggles
        val transforms: List<(AudioProcessingState) -> AudioProcessingState> = listOf(
            { AudioProcessingOperations.setBandGain(it, 0, 2.5f, 2L) },
            { AudioProcessingOperations.setBandGain(it, 5, -1.5f, 3L) },
            { AudioProcessingOperations.setBandGain(it, 11, 4.0f, 4L) },
            { AudioProcessingOperations.setPreampDb(it, -2.0f, 5L) },
            { AudioProcessingOperations.setBandGain(it, 0, 3.0f, 6L) }
        )
        for (transform in transforms) {
            assertEquals(SyncAction.NONE, machine.enqueueUserMutation(true, transform))
        }
        assertEquals(1, ipcCount)

        val followUp = machine.onMutationCompleted(seq1, true, snapshot(firstState, true, 48000, 0))
        assertTrue(followUp is SyncAction.DISPATCH_UPDATE)
        ipcCount++
        val finalState = (followUp as SyncAction.DISPATCH_UPDATE).state

        assertEquals(2, ipcCount)
        assertEquals(3.0f, finalState.bandsDb[0], 0f)
        assertEquals(-1.5f, finalState.bandsDb[5], 0f)
        assertEquals(4.0f, finalState.bandsDb[11], 0f)
        assertEquals(-2.0f, finalState.preampDb, 0f)
    }

    @Test
    fun flushPendingUpdateDispatchesWhenIdleAndNoOpsWhileInFlightOrDisconnected() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT))
        val offlineEdit = AudioProcessingOperations.setBandGain(AudioProcessingState.DEFAULT, 2, 3.0f, 1L)

        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(offlineEdit, isConnected = false))
        assertEquals(SyncAction.NONE, machine.flushPendingUpdate(isConnected = false))
        assertEquals(offlineEdit, machine.pendingUpdate)

        val flushed = machine.flushPendingUpdate(isConnected = true)
        assertEquals(SyncAction.DISPATCH_UPDATE(offlineEdit), flushed)
        assertNull(machine.pendingUpdate)

        val seq1 = machine.onMutationDispatched(offlineEdit)
        val pendingSecond = AudioProcessingOperations.setBandGain(offlineEdit, 3, -4.0f, 2L)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(pendingSecond, isConnected = true))
        // Must not dispatch a second concurrent IPC while seq1 is in flight
        assertEquals(SyncAction.NONE, machine.flushPendingUpdate(isConnected = true))

        // Completing seq1 automatically dispatches pendingSecond once idle
        assertEquals(
            SyncAction.DISPATCH_UPDATE(pendingSecond),
            machine.onMutationCompleted(seq1, true, snapshot(offlineEdit, true, 48000, 0))
        )
    }

    @Test
    fun failedInFlightMutationWithPendingCoalescedUpdateDispatchesCoalescedInsteadOfDroppingIt() {
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true)
        val machine = AudioProcessingSyncStateMachine(snapshot(base, true, 48000, 0))

        val s1 = AudioProcessingOperations.setBandGain(base, 0, 2.0f, 1L)
        val s2 = AudioProcessingOperations.setBandGain(s1, 1, 5.0f, 2L)

        assertEquals(SyncAction.DISPATCH_UPDATE(s1), machine.enqueueUserUpdate(s1, true))
        val seq1 = machine.onMutationDispatched(s1)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(s2, true))

        // Even though seq1 failed, the newer coalesced s2 must be dispatched rather than discarded
        val afterFail = machine.onMutationCompleted(seq1, succeeded = false, serviceSnapshot = null)
        assertEquals(SyncAction.DISPATCH_UPDATE(s2), afterFail)
        assertEquals(s2, machine.currentSnapshot.state)

        // If the coalesced s2 then also fails with nothing else pending, request refresh to reconcile
        val seq2 = machine.onMutationDispatched(s2)
        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq2, succeeded = false, serviceSnapshot = null))
    }

    @Test
    fun unexpectedDisconnectWhileCoalescedUpdatePendingPreservesItForReconnect() {
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true)
        val machine = AudioProcessingSyncStateMachine(snapshot(base, true, 48000, 0))

        val s1 = AudioProcessingOperations.setBandGain(base, 0, 2.0f, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(s1), machine.enqueueUserUpdate(s1, true))
        machine.onMutationDispatched(s1)

        // Additional edits arrive while s1 is in flight, creating a coalesced update
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setBandGain(it, 2, 6.0f, 2L) }
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setPreampDb(it, -3.0f, 3L) }
        val expected = machine.pendingUpdate
        assertNotNull(expected)

        // Unexpected disconnect before s1 finishes: coalesced state must survive
        machine.onUnexpectedDisconnect()
        assertEquals(expected, machine.pendingUpdate)
        assertEquals(expected, machine.currentSnapshot.state)
        assertFalse(machine.currentSnapshot.isProcessorActive)

        // User makes one more offline edit before reconnect finishes -> builds on expected
        machine.enqueueUserMutation(false) { AudioProcessingOperations.setBandGain(it, 8, -2.0f, 4L) }
        val expectedAfterOffline = machine.effectiveState
        assertEquals(6.0f, expectedAfterOffline.bandsDb[2], 0f)
        assertEquals(-3.0f, expectedAfterOffline.preampDb, 0f)
        assertEquals(-2.0f, expectedAfterOffline.bandsDb[8], 0f)

        // Stale session extras arriving right before reconnect dispatch must NOT overwrite pending update
        machine.onSessionExtras(snapshot(base, true, 48000, 0))
        assertEquals(expectedAfterOffline, machine.currentSnapshot.state)

        assertEquals(expectedAfterOffline, machine.consumePendingUpdateForReconnect())
        assertNull(machine.pendingUpdate)
    }

    @Test
    fun staleAckWhileCoalescedUpdateIsPendingDoesNotOverwriteLatestOptimisticSettings() {
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true)
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val first = AudioProcessingOperations.setBandGain(base, 0, 1.5f, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(first), machine.enqueueUserUpdate(first, true))
        val seq1 = machine.onMutationDispatched(first)

        // Newer coalesced edits + a stale refresh + stale extras all happen before seq1 completes
        val refreshTicket = machine.beginRefresh()
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setBandGain(it, 0, 7.0f, 2L) }
        machine.enqueueUserMutation(true) { AudioProcessingOperations.setBandGain(it, 4, -5.0f, 3L) }
        val latest = machine.effectiveState

        machine.onRefreshCompleted(refreshTicket, snapshot(base, true, 44100, 1 shl 11))
        machine.onSessionExtras(snapshot(first, true, 48000, 0))
        assertEquals(latest, machine.currentSnapshot.state)
        assertEquals(48000, machine.currentSnapshot.sampleRateHz)

        val afterSeq1 = machine.onMutationCompleted(seq1, true, snapshot(first, true, 96000, 0))
        assertEquals(SyncAction.DISPATCH_UPDATE(latest), afterSeq1)
        assertEquals(latest, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)
    }

    private fun snapshot(
        state: AudioProcessingState,
        active: Boolean = false,
        sampleRateHz: Int = 0,
        mask: Int = AudioProcessingSessionContract.ALL_BANDS_MASK
    ): AudioProcessingRuntimeSnapshot = AudioProcessingRuntimeSnapshot(
        state = state,
        isProcessorActive = active,
        sampleRateHz = sampleRateHz,
        bypassedBandMask = mask
    )
}
