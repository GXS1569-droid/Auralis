package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.playback.AudioProcessingRuntimeSnapshot
import com.auralis.music.playback.AudioProcessingSyncStateMachine
import com.auralis.music.playback.SyncAction
import com.auralis.music.ui.screens.AudioEffectsUiMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests covering the retained [AudioEffectsUiMath] helper and
 * [AudioProcessingSyncStateMachine] race conditions, coalescing, disconnect/reconnect,
 * and reconciliation using non-EQ audio-effects mutations.
 */
class AudioProcessingSyncTest {

    @Test
    fun formatSampleRateLabelFormatsIntegerAndFractionalRates() {
        assertEquals("—", AudioEffectsUiMath.formatSampleRateLabel(0))
        assertEquals("—", AudioEffectsUiMath.formatSampleRateLabel(-48000))
        assertEquals("48 kHz", AudioEffectsUiMath.formatSampleRateLabel(48000))
        assertEquals("96 kHz", AudioEffectsUiMath.formatSampleRateLabel(96000))
        assertEquals("44.1 kHz", AudioEffectsUiMath.formatSampleRateLabel(44100))
    }

    @Test
    fun identicalSettingsDoNotProduceRedundantMutations() {
        val initial = AudioProcessingState.DEFAULT.copy(
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.25f,
            updatedAtEpochMs = 100L
        )
        val machine = AudioProcessingSyncStateMachine(snapshot(initial))

        val differentTimestampOnly = initial.copy(updatedAtEpochMs = 9999L)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(differentTimestampOnly, isConnected = true))
        assertFalse(machine.hasInFlightOrPendingMutation)

        val negativeZeroWidth = initial.copy(spatialStereoWidth = -0.0f)
        val normalizedZero = AudioProcessingOperations.normalize(negativeZeroWidth)
        val firstAction = machine.enqueueUserUpdate(normalizedZero, isConnected = true)
        assertTrue(firstAction is SyncAction.DISPATCH_UPDATE)
        assertEquals(
            SyncAction.NONE,
            machine.enqueueUserUpdate(negativeZeroWidth.copy(spatialStereoWidth = 0.0f), isConnected = true)
        )
    }

    @Test
    fun rapidConsecutiveEffectChangesCoalesceAndPreserveLatestOptimisticState() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val step1 = AudioProcessingOperations.setSpatialStereoEnabled(base, true, 1L)
        val step2 = AudioProcessingOperations.setSpatialStereoWidth(step1, 1.4f, 2L)
        val step3 = AudioProcessingOperations.setCompressorEnabled(step2, true, 3L)

        val a1 = machine.enqueueUserUpdate(step1, isConnected = true)
        assertEquals(SyncAction.DISPATCH_UPDATE(step1), a1)
        val seq1 = machine.onMutationDispatched(step1)

        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(step2, isConnected = true))
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(step3, isConnected = true))
        assertEquals(step3, machine.currentSnapshot.state)
        assertEquals(step3, machine.pendingUpdate)

        val afterSeq1 = machine.onMutationCompleted(seq1, true, snapshot(step1, true, 48000))
        assertEquals(SyncAction.DISPATCH_UPDATE(step3), afterSeq1)
        assertEquals(step3, machine.currentSnapshot.state)
        assertEquals(48000, machine.currentSnapshot.sampleRateHz)
        assertNull(machine.pendingUpdate)

        val seq2 = machine.onMutationDispatched(step3)
        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq2, true, snapshot(step3, true, 96000)))
        assertEquals(step3, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)
        assertFalse(machine.hasInFlightOrPendingMutation)
    }

    @Test
    fun olderGetStateResponseDoesNotOverwriteNewerUserMutation() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val refreshTicket = machine.beginRefresh()
        val edited = AudioProcessingOperations.setReverbEnabled(base, true, 2L)
        val action = machine.enqueueUserUpdate(edited, isConnected = true)
        assertEquals(SyncAction.DISPATCH_UPDATE(edited), action)
        machine.onMutationDispatched(edited)

        machine.onRefreshCompleted(refreshTicket, snapshot(base, active = true, sampleRateHz = 44100))

        assertEquals(edited, machine.currentSnapshot.state)
        assertTrue(machine.currentSnapshot.isProcessorActive)
        assertEquals(44100, machine.currentSnapshot.sampleRateHz)
    }

    @Test
    fun outOfOrderUpdateSuccessMergesTelemetryWithoutOverwritingNewerSetting() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val s1 = AudioProcessingOperations.setSpatialStereoWidth(base, 1.3f, 1L)
        val s2 = AudioProcessingOperations.setCompressorThresholdDb(s1, -24.0f, 2L)

        val seq1 = machine.onMutationDispatched(s1)
        val seq2 = machine.onMutationDispatched(s2)

        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq2, true, snapshot(s2, true, 48000)))
        assertEquals(s2, machine.currentSnapshot.state)

        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq1, true, snapshot(s1, true, 96000)))
        assertEquals(s2, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)

        val s3 = AudioProcessingOperations.setReverbRoomSize(s2, 0.8f, 3L)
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

        val s1 = AudioProcessingOperations.setSpatialStereoEnabled(base, true, 1L)
        val s2 = AudioProcessingOperations.setReverbEnabled(s1, true, 2L)

        val seq1 = machine.onMutationDispatched(s1)
        val seq2 = machine.onMutationDispatched(s2)

        assertEquals(SyncAction.NONE, machine.onMutationCompleted(seq2, false, null))
        assertEquals(s2, machine.currentSnapshot.state)

        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq1, true, snapshot(s1, true, 48000)))
        assertFalse(machine.hasInFlightOrPendingMutation)
    }

    @Test
    fun failedLatestMutationWhenIdleRequestsRefreshAndReconciles() {
        val authoritative = AudioProcessingOperations.setCrossfadeDurationSec(
            AudioProcessingState.DEFAULT, 6.0f, 1L
        )
        val machine = AudioProcessingSyncStateMachine(snapshot(authoritative, true, 48000))

        val failedEdit = AudioProcessingOperations.setCrossfadeEnabled(authoritative, true, 2L)
        assertEquals(SyncAction.DISPATCH_UPDATE(failedEdit), machine.enqueueUserUpdate(failedEdit, true))
        val seq = machine.onMutationDispatched(failedEdit)

        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq, false, null))

        val refreshTicket = machine.beginRefresh()
        machine.onRefreshCompleted(refreshTicket, snapshot(authoritative, true, 48000))
        assertEquals(authoritative, machine.currentSnapshot.state)
    }

    @Test
    fun successFlagWithNullSnapshotIsTreatedAsFailureAndRequestsRefresh() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val edit = AudioProcessingOperations.setCompressorRatio(base, 4.0f, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(edit), machine.enqueueUserUpdate(edit, true))
        val seq = machine.onMutationDispatched(edit)

        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq, succeeded = true, serviceSnapshot = null))
    }

    @Test
    fun unavailableUpdateCommandRevertsToLastConfirmedStateAndRequestsRefresh() {
        val confirmed = AudioProcessingOperations.setSpatialStereoWidth(
            AudioProcessingState.DEFAULT, 1.2f, 1L
        )
        val machine = AudioProcessingSyncStateMachine(snapshot(confirmed, true, 48000))

        val optimistic = AudioProcessingOperations.setSpatialStereoWidth(confirmed, 1.8f, 2L)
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
        val machine = AudioProcessingSyncStateMachine(snapshot(confirmed, true, 48000))

        val staleTicket = machine.beginRefresh()
        val edit = AudioProcessingOperations.setReverbWetLevel(confirmed, 0.5f, 2L)
        assertEquals(SyncAction.DISPATCH_UPDATE(edit), machine.enqueueUserUpdate(edit, isConnected = true))
        val seq = machine.onMutationDispatched(edit)
        machine.onMutationCompleted(seq, succeeded = false, serviceSnapshot = null)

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

        val edit1 = AudioProcessingOperations.setSpatialStereoEnabled(base, true, 1L)
        val edit2 = AudioProcessingOperations.setReverbEnabled(edit1, true, 2L)

        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(edit1, isConnected = false))
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(edit2, isConnected = false))
        assertEquals(edit2, machine.pendingUpdate)

        machine.onUnexpectedDisconnect()
        assertEquals(edit2, machine.pendingUpdate)
        assertEquals(edit2, machine.currentSnapshot.state)
        assertFalse(machine.currentSnapshot.isProcessorActive)
        assertEquals(0, machine.currentSnapshot.sampleRateHz)

        val flushed = machine.consumePendingUpdateForReconnect()
        assertEquals(edit2, flushed)
        assertNull(machine.pendingUpdate)
    }

    @Test
    fun explicitDisconnectClearsPendingUpdatesAndInvalidatesInFlightTickets() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val oldTicket = machine.beginRefresh()
        val pending = AudioProcessingOperations.setCrossfadeEnabled(base, true, 1L)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(pending, isConnected = false))
        assertNotNull(machine.pendingUpdate)

        machine.onExplicitDisconnect()
        assertNull(machine.pendingUpdate)
        assertFalse(machine.hasInFlightOrPendingMutation)

        val foreign = AudioProcessingOperations.setCompressorEnabled(base, true, 2L)
        machine.onRefreshCompleted(oldTicket, snapshot(foreign, true, 48000))
        assertEquals(pending, machine.currentSnapshot.state)
        assertFalse(machine.currentSnapshot.isProcessorActive)
    }

    @Test
    fun sessionExtrasDoNotOverwriteOptimisticStateWhilePendingButApplyWhenIdle() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base))

        val edit = AudioProcessingOperations.setReverbEnabled(base, true, 1L)
        assertEquals(SyncAction.DISPATCH_UPDATE(edit), machine.enqueueUserUpdate(edit, true))
        val seq = machine.onMutationDispatched(edit)

        val staleExtrasState = AudioProcessingOperations.setCompressorEnabled(base, true, 2L)
        machine.onSessionExtras(snapshot(staleExtrasState, true, 44100))
        assertEquals(edit, machine.currentSnapshot.state)
        assertEquals(44100, machine.currentSnapshot.sampleRateHz)

        machine.onSessionExtras(null)
        assertEquals(edit, machine.currentSnapshot.state)

        machine.onMutationCompleted(seq, true, snapshot(edit, true, 44100))
        val externalChange = AudioProcessingOperations.setSpatialStereoEnabled(edit, true, 3L)
        machine.onSessionExtras(snapshot(externalChange, true, 96000))
        assertEquals(externalChange, machine.currentSnapshot.state)
        assertEquals(96000, machine.currentSnapshot.sampleRateHz)
    }

    @Test
    fun multipleSameFrameMutationsPreserveAllEditsAndCoalesce() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT))

        val a1 = machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setSpatialStereoEnabled(current, true, 1L)
        }
        val firstState = (a1 as SyncAction.DISPATCH_UPDATE).state
        val seq1 = machine.onMutationDispatched(firstState)

        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setSpatialStereoWidth(current, 1.5f, 2L)
        })
        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setCompressorEnabled(current, true, 3L)
        })
        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setReverbEnabled(current, true, 4L)
        })
        assertEquals(SyncAction.NONE, machine.enqueueUserMutation(isConnected = true) { current ->
            AudioProcessingOperations.setCrossfadeEnabled(current, true, 5L)
        })

        val optimistic = machine.effectiveState
        assertTrue(optimistic.spatialStereoEnabled)
        assertEquals(1.5f, optimistic.spatialStereoWidth, 0.0f)
        assertTrue(optimistic.compressorEnabled)
        assertTrue(optimistic.reverbEnabled)
        assertTrue(optimistic.crossfadeEnabled)

        val flushed = machine.onMutationCompleted(seq1, true, snapshot(firstState, true, 48000))
        assertEquals(SyncAction.DISPATCH_UPDATE(optimistic), flushed)
    }

    @Test
    fun failedInFlightMutationWithPendingCoalescedUpdateDispatchesCoalesced() {
        val base = AudioProcessingState.DEFAULT
        val machine = AudioProcessingSyncStateMachine(snapshot(base, true, 48000))

        val s1 = AudioProcessingOperations.setSpatialStereoWidth(base, 1.2f, 1L)
        val s2 = AudioProcessingOperations.setSpatialStereoWidth(s1, 1.7f, 2L)

        assertEquals(SyncAction.DISPATCH_UPDATE(s1), machine.enqueueUserUpdate(s1, true))
        val seq1 = machine.onMutationDispatched(s1)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(s2, true))

        val afterFail = machine.onMutationCompleted(seq1, succeeded = false, serviceSnapshot = null)
        assertEquals(SyncAction.DISPATCH_UPDATE(s2), afterFail)
        assertEquals(s2, machine.currentSnapshot.state)

        val seq2 = machine.onMutationDispatched(s2)
        assertEquals(SyncAction.REQUEST_REFRESH, machine.onMutationCompleted(seq2, succeeded = false, serviceSnapshot = null))
    }

    @Test
    fun flushPendingUpdateDispatchesWhenIdleAndNoOpsWhileInFlightOrDisconnected() {
        val machine = AudioProcessingSyncStateMachine(snapshot(AudioProcessingState.DEFAULT))
        val offlineEdit = AudioProcessingOperations.setCompressorEnabled(AudioProcessingState.DEFAULT, true, 1L)

        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(offlineEdit, isConnected = false))
        assertEquals(SyncAction.NONE, machine.flushPendingUpdate(isConnected = false))
        assertEquals(offlineEdit, machine.pendingUpdate)

        val flushed = machine.flushPendingUpdate(isConnected = true)
        assertEquals(SyncAction.DISPATCH_UPDATE(offlineEdit), flushed)
        assertNull(machine.pendingUpdate)

        val seq1 = machine.onMutationDispatched(offlineEdit)
        val pendingSecond = AudioProcessingOperations.setReverbEnabled(offlineEdit, true, 2L)
        assertEquals(SyncAction.NONE, machine.enqueueUserUpdate(pendingSecond, isConnected = true))
        assertEquals(SyncAction.NONE, machine.flushPendingUpdate(isConnected = true))

        assertEquals(
            SyncAction.DISPATCH_UPDATE(pendingSecond),
            machine.onMutationCompleted(seq1, true, snapshot(offlineEdit, true, 48000))
        )
    }

    private fun snapshot(
        state: AudioProcessingState,
        active: Boolean = false,
        sampleRateHz: Int = 0
    ): AudioProcessingRuntimeSnapshot = AudioProcessingRuntimeSnapshot(
        state = state,
        isProcessorActive = active,
        sampleRateHz = sampleRateHz
    )
}
