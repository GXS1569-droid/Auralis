package com.auralis.music

import com.auralis.music.playback.CommandTraceStage
import com.auralis.music.playback.PlaybackBuildInfo
import com.auralis.music.playback.PlaybackDiagnosticFormatter
import com.auralis.music.playback.PlaybackDiagnosticsRecorder
import com.auralis.music.playback.PlaybackErrorDetail
import com.auralis.music.playback.ServiceCommandTraceBuffer
import com.auralis.music.playback.ServiceCommandTraceCodec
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

    @Test
    fun recorder_recordsFullSevenStageCommandTraceWithMonotonicSeqAndUtcTime() {
        val recorder = PlaybackDiagnosticsRecorder(maxEvents = 10, maxTraceEvents = 20)
        // 2026-01-01T01:02:03.045Z offset inside day: 3723045ms
        val baseMs = 3_723_045L

        recorder.recordTrace(baseMs, "Play/Pause", CommandTraceStage.UI_TAP_RECEIVED, "onClick fired")
        recorder.recordTrace(baseMs + 1, "Play/Pause", CommandTraceStage.CLIENT_ENTERED, "togglePlayPause")
        recorder.recordTrace(baseMs + 2, "Play/Pause", CommandTraceStage.COMMAND_CHECKED, "PLAY_PAUSE=true")
        recorder.recordTrace(baseMs + 3, "Play/Pause", CommandTraceStage.COMMAND_ACCEPTED, "allowed")
        recorder.recordTrace(baseMs + 4, "Play/Pause", CommandTraceStage.COMMAND_DISPATCHED, "controller.play()")
        recorder.mergeServiceTraceEntries(
            listOf(
                ServiceCommandTraceCodec.Entry(
                    serviceSequence = 7L,
                    timestampEpochMs = baseMs + 5,
                    control = "Play/Pause",
                    detail = "play()"
                )
            )
        )
        recorder.recordTrace(
            baseMs + 6,
            "Play/Pause",
            CommandTraceStage.STATE_CHANGED,
            "isPlaying=true",
            feedbackMessage = "Playing confirmed"
        )

        val traces = recorder.currentSnapshot.commandTraceEvents
        assertEquals(7, traces.size)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L), traces.map { it.sequence })
        assertEquals(
            listOf(
                CommandTraceStage.UI_TAP_RECEIVED,
                CommandTraceStage.CLIENT_ENTERED,
                CommandTraceStage.COMMAND_CHECKED,
                CommandTraceStage.COMMAND_ACCEPTED,
                CommandTraceStage.COMMAND_DISPATCHED,
                CommandTraceStage.SERVICE_RECEIVED,
                CommandTraceStage.STATE_CHANGED
            ),
            traces.map { it.stage }
        )
        assertEquals("01:02:03.045", traces.first().formatUtcTime())
        assertTrue(traces.first().toLogLine().contains("#1 [01:02:03.045] [Play/Pause] 1:UI_TAP"))
        assertTrue(traces[5].toLogLine().contains("6:SERVICE_RECEIVED"))
        assertTrue(traces[5].toLogLine().contains("svcSeq=7"))

        val feedback = recorder.currentSnapshot.latestControlFeedback
        assertNotNull(feedback)
        assertEquals("Play/Pause", feedback!!.control)
        assertEquals("Playing confirmed", feedback.message)
        assertFalse(feedback.isWarningOrError)
    }

    @Test
    fun recorder_boundsTraceEventsAndFlagsRejectedOrFailedFeedback() {
        val recorder = PlaybackDiagnosticsRecorder(maxTraceEvents = 3)
        recorder.recordTrace(10L, "Shuffle", CommandTraceStage.UI_TAP_RECEIVED, "tap")
        recorder.recordTrace(
            11L,
            "Shuffle",
            CommandTraceStage.COMMAND_REJECTED,
            "COMMAND_SET_SHUFFLE_MODE unavailable",
            isError = true,
            feedbackMessage = "Unavailable: COMMAND_SET_SHUFFLE_MODE"
        )
        recorder.recordTrace(12L, "Seek bar", CommandTraceStage.CLIENT_ENTERED, "seekTo(1500)")
        recorder.recordTrace(
            13L,
            "Seek bar",
            CommandTraceStage.COMMAND_FAILED,
            "SecurityException",
            isError = true,
            feedbackMessage = "Command failed: SecurityException"
        )

        val snapshot = recorder.currentSnapshot
        assertEquals(3, snapshot.commandTraceEvents.size)
        assertEquals(
            listOf(
                CommandTraceStage.COMMAND_REJECTED,
                CommandTraceStage.CLIENT_ENTERED,
                CommandTraceStage.COMMAND_FAILED
            ),
            snapshot.commandTraceEvents.map { it.stage }
        )
        assertTrue(snapshot.commandTraceEvents.first().isError)
        assertTrue(snapshot.commandTraceEvents.last().isError)
        assertEquals("Seek bar", snapshot.latestControlFeedback?.control)
        assertTrue(snapshot.latestControlFeedback?.isWarningOrError == true)
    }

    @Test
    fun recorder_preservesBuildInfoQueueCommandsAndTraceAcrossRecordAndSyncState() {
        val recorder = PlaybackDiagnosticsRecorder()
        val buildInfo = PlaybackBuildInfo(
            versionName = "1.2.3",
            versionCode = 42,
            buildTimestamp = "2026-12-21T10:00:00Z",
            buildId = "stage3-cmd-trace-v1",
            stage1Marker = "stage1-player-controls-v1"
        )
        recorder.setBuildInfo(buildInfo)
        recorder.syncState(
            queueSize = 263,
            availableCommandsSummary = "PLAY_PAUSE=true, NEXT=false"
        )
        recorder.recordTrace(
            50L,
            "Next",
            CommandTraceStage.UI_TAP_RECEIVED,
            "index=0",
            feedbackMessage = "Tap received"
        )

        recorder.record(
            timestampEpochMs = 60L,
            source = "Client",
            event = "playbackStateChanged",
            playbackState = "STATE_READY",
            isPlaying = true
        )
        recorder.syncState(isPlaying = false)

        val snapshot = recorder.currentSnapshot
        assertEquals(buildInfo, snapshot.buildInfo)
        assertEquals(263, snapshot.queueSize)
        assertEquals("PLAY_PAUSE=true, NEXT=false", snapshot.availableCommandsSummary)
        assertEquals(1, snapshot.commandTraceEvents.size)
        assertEquals("Tap received", snapshot.latestControlFeedback?.message)
        assertEquals("STATE_READY", snapshot.playbackState)
        assertFalse(snapshot.isPlaying)
        assertEquals(1, snapshot.recentEvents.size)

        recorder.clearTrace()
        val cleared = recorder.currentSnapshot
        assertTrue(cleared.commandTraceEvents.isEmpty())
        assertNull(cleared.latestControlFeedback)
        assertEquals(buildInfo, cleared.buildInfo)
        assertEquals(263, cleared.queueSize)
        assertEquals(1, cleared.recentEvents.size)
    }

    @Test
    fun serviceCommandTraceCodec_roundTripsDelimitersAndHandlesInvalidInputs() {
        val original = listOf(
            ServiceCommandTraceCodec.Entry(1L, 1000L, "Play/Pause", "a:b;c=1,2"),
            ServiceCommandTraceCodec.Entry(2L, 1005L, "Seek bar", "pos=42000ms")
        )
        val encoded = ServiceCommandTraceCodec.encode(original)
        val decoded = ServiceCommandTraceCodec.decode(encoded)
        assertEquals(original, decoded)

        assertTrue(ServiceCommandTraceCodec.decode(null).isEmpty())
        assertTrue(ServiceCommandTraceCodec.decode("").isEmpty())
        assertTrue(ServiceCommandTraceCodec.decode("corrupted:payload").isEmpty())
        assertTrue(ServiceCommandTraceCodec.decode("999:1:a;").isEmpty())
    }

    @Test
    fun serviceCommandTraceBuffer_boundsEntriesAndRecorderDeduplicatesByServiceSequence() {
        val buffer = ServiceCommandTraceBuffer(maxEntries = 2)
        buffer.record(100L, "Previous", "seekToPreviousMediaItem()")
        buffer.record(101L, "Next", "seekToNextMediaItem()")
        buffer.record(102L, "Repeat", "setRepeatMode(2)")

        val buffered = buffer.snapshot()
        assertEquals(2, buffered.size)
        assertEquals(listOf(2L, 3L), buffered.map { it.serviceSequence })

        val recorder = PlaybackDiagnosticsRecorder()
        val firstAdded = recorder.mergeServiceTraceEntries(buffered)
        assertEquals(2, firstAdded.size)

        val duplicateAdded = recorder.mergeServiceTraceEntries(buffered)
        assertTrue(duplicateAdded.isEmpty())
        assertEquals(2, recorder.currentSnapshot.commandTraceEvents.size)
    }
}
