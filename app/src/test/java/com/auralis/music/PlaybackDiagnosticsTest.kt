package com.auralis.music

import com.auralis.music.playback.PlaybackDiagnosticFormatter
import com.auralis.music.playback.PlaybackDiagnosticsRecorder
import com.auralis.music.playback.PlaybackErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDiagnosticsTest {

    @Test
    fun formatters_mapMedia3StateAndSuppressionCodes() {
        assertEquals("STATE_IDLE", PlaybackDiagnosticFormatter.playbackStateLabel(1))
        assertEquals("STATE_BUFFERING", PlaybackDiagnosticFormatter.playbackStateLabel(2))
        assertEquals("STATE_READY", PlaybackDiagnosticFormatter.playbackStateLabel(3))
        assertEquals("STATE_ENDED", PlaybackDiagnosticFormatter.playbackStateLabel(4))
        assertEquals("UNKNOWN(99)", PlaybackDiagnosticFormatter.playbackStateLabel(99))

        assertEquals("NONE", PlaybackDiagnosticFormatter.suppressionReasonLabel(0))
        assertEquals(
            "TRANSIENT_AUDIO_FOCUS_LOSS",
            PlaybackDiagnosticFormatter.suppressionReasonLabel(1)
        )
        assertEquals(
            "UNSUITABLE_AUDIO_ROUTE",
            PlaybackDiagnosticFormatter.suppressionReasonLabel(2)
        )
        assertEquals(
            "UNSUITABLE_AUDIO_OUTPUT",
            PlaybackDiagnosticFormatter.suppressionReasonLabel(3)
        )
        assertEquals("UNKNOWN(42)", PlaybackDiagnosticFormatter.suppressionReasonLabel(42))
    }

    @Test
    fun shouldClearError_onlyOnPlayingWithoutErrorOrExplicitReset() {
        assertFalse(
            PlaybackDiagnosticFormatter.shouldClearError(
                playerHasError = false,
                isPlaying = false,
                isExplicitReset = false
            )
        )
        assertFalse(
            PlaybackDiagnosticFormatter.shouldClearError(
                playerHasError = true,
                isPlaying = true,
                isExplicitReset = false
            )
        )
        assertTrue(
            PlaybackDiagnosticFormatter.shouldClearError(
                playerHasError = false,
                isPlaying = true,
                isExplicitReset = false
            )
        )
        assertTrue(
            PlaybackDiagnosticFormatter.shouldClearError(
                playerHasError = true,
                isPlaying = false,
                isExplicitReset = true
            )
        )
    }

    @Test
    fun recorder_preservesErrorAcrossNonPlayingTransitionsUntilPlayingOrExplicitClear() {
        val recorder = PlaybackDiagnosticsRecorder(maxEvents = 5)
        val error = PlaybackErrorDetail(
            errorCodeName = "ERROR_CODE_IO_FILE_NOT_FOUND",
            message = "File missing",
            cause = "FileNotFoundException: ENOENT"
        )

        recorder.record(
            timestampEpochMs = 100L,
            source = "Client",
            event = "applyPlayTracks",
            trackId = "42",
            mediaUri = "content://media/external/audio/media/42",
            mimeType = "audio/mpeg",
            controllerConnected = true
        )
        recorder.record(
            timestampEpochMs = 120L,
            source = "Client",
            event = "playerError",
            playbackState = "STATE_IDLE",
            playWhenReady = false,
            isPlaying = false,
            error = error
        )

        // Dispatching a new track or entering buffering must NOT discard the existing error.
        recorder.record(
            timestampEpochMs = 140L,
            source = "Client",
            event = "applyPlayTracks",
            trackId = "43",
            mediaUri = "content://media/external/audio/media/43",
            mimeType = "audio/flac"
        )
        recorder.record(
            timestampEpochMs = 160L,
            source = "Client",
            event = "playbackStateChanged",
            playbackState = "STATE_BUFFERING",
            playWhenReady = true,
            isPlaying = false
        )

        val retained = recorder.currentSnapshot
        assertEquals(error, retained.lastError)
        assertEquals("43", retained.selectedTrackId)
        assertEquals("content://media/external/audio/media/43", retained.mediaUri)
        assertEquals("audio/flac", retained.mimeType)
        assertEquals("STATE_BUFFERING", retained.playbackState)
        assertTrue(retained.playWhenReady)
        assertFalse(retained.isPlaying)
        assertNull(retained.lastSuccessfulTransition)

        // Confirmed playing without error clears the previous error and records transition.
        recorder.record(
            timestampEpochMs = 200L,
            source = "Client",
            event = "isPlayingChanged",
            playbackState = "STATE_READY",
            playWhenReady = true,
            isPlaying = true,
            clearError = true,
            successfulTransitionLabel = "STATE_READY (playing)"
        )

        val recovered = recorder.currentSnapshot
        assertNull(recovered.lastError)
        assertEquals("STATE_READY (playing)", recovered.lastSuccessfulTransition)

        // A subsequent error must clear only on explicit reset if playback stays stopped.
        recorder.record(
            timestampEpochMs = 220L,
            source = "Client",
            event = "playerError",
            playbackState = "STATE_IDLE",
            playWhenReady = false,
            isPlaying = false,
            error = error
        )
        assertEquals(error, recorder.currentSnapshot.lastError)
        recorder.clearError(timestampEpochMs = 240L, source = "Client", reason = "user_dismiss")
        assertNull(recorder.currentSnapshot.lastError)
    }

    @Test
    fun recorder_boundsRecentEventsAndFormatsStructuredLogLine() {
        val recorder = PlaybackDiagnosticsRecorder(maxEvents = 3)
        repeat(5) { idx ->
            recorder.record(
                timestampEpochMs = 1_000L + idx,
                source = "Client",
                event = "evt_$idx",
                trackId = "7",
                suppressionReason = "TRANSIENT_AUDIO_FOCUS_LOSS"
            )
        }

        val snapshot = recorder.currentSnapshot
        assertEquals(3, snapshot.recentEvents.size)
        assertEquals(listOf("evt_2", "evt_3", "evt_4"), snapshot.recentEvents.map { it.event })

        val line = snapshot.recentEvents.last().toLogLine()
        assertTrue(line.contains("source=Client"))
        assertTrue(line.contains("event=evt_4"))
        assertTrue(line.contains("trackId=7"))
        assertTrue(line.contains("suppression=TRANSIENT_AUDIO_FOCUS_LOSS"))

        val causeText = PlaybackDiagnosticFormatter.formatCause(IllegalStateException("boom"))
        assertNotNull(causeText)
        assertTrue(causeText!!.contains("IllegalStateException"))
        assertTrue(causeText.contains("boom"))
        assertNull(PlaybackDiagnosticFormatter.formatCause(null))
    }

    @Test
    fun recorder_distinguishesUiTapBoundaryFromClientOutcome() {
        val recorder = PlaybackDiagnosticsRecorder(maxEvents = 10)
        recorder.record(
            timestampEpochMs = 5_000L,
            source = "UI",
            event = "uiTap:togglePlayPause",
            trackId = "10",
            controllerConnected = false,
            note = "hasQueue=true,status=Idle,isPlaying=false,playWhenReady=false"
        )
        recorder.record(
            timestampEpochMs = 5_002L,
            source = "Client",
            event = "queueTransportCommand",
            trackId = "10",
            controllerConnected = false,
            note = "togglePlayPause"
        )

        val events = recorder.currentSnapshot.recentEvents
        assertEquals(2, events.size)
        assertEquals("UI", events[0].source)
        assertEquals("uiTap:togglePlayPause", events[0].event)
        assertEquals("Client", events[1].source)
        assertEquals("queueTransportCommand", events[1].event)
        assertTrue(events[0].toLogLine().contains("source=UI"))
        assertTrue(events[0].toLogLine().contains("event=uiTap:togglePlayPause"))
        assertTrue(events[1].toLogLine().contains("source=Client"))
        assertTrue(events[1].toLogLine().contains("event=queueTransportCommand"))
    }
}
