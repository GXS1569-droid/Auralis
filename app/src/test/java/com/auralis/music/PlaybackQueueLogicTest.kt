package com.auralis.music

import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.RawAudioRow
import com.auralis.music.playback.PendingTransportCommand
import com.auralis.music.playback.PlaybackQueueLogic
import com.auralis.music.playback.PlaybackStatus
import com.auralis.music.playback.PlaybackTrackSummary
import com.auralis.music.playback.PlaybackUiState
import com.auralis.music.playback.PlayerSeekMath
import com.auralis.music.playback.RepeatModeOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueLogicTest {

    private val sampleTracks = listOf(
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(10L, "First", "Artist A", "Album 1", 1L, 120_000L, "audio/mpeg", null, 100L, 1L, 1, 2025)
        ),
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(20L, "Second", "Artist B", "Album 2", 2L, 180_000L, "audio/flac", null, 200L, 2L, 2, 2026)
        ),
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(30L, "Third", "Artist C", "Album 3", 3L, 240_000L, "audio/mpeg", null, 300L, 3L, 3, 2026)
        )
    )

    @Test
    fun startQueueAt_selectsMatchingTrackAndRejectsEmptyOrMissing() {
        assertNull(PlaybackQueueLogic.startQueueAt(emptyList(), 10L))
        assertNull(PlaybackQueueLogic.startQueueAt(sampleTracks, 999L))

        val selection = PlaybackQueueLogic.startQueueAt(sampleTracks, 20L)
        assertNotNull(selection)
        assertEquals(1, selection?.startIndex)
        assertEquals(3, selection?.queue?.size)
    }

    @Test
    fun nextIndex_respectsBoundsAndRepeatAll() {
        assertNull(PlaybackQueueLogic.nextIndex(0, 0, RepeatModeOption.Off))
        assertEquals(1, PlaybackQueueLogic.nextIndex(0, 3, RepeatModeOption.Off))
        assertNull(PlaybackQueueLogic.nextIndex(2, 3, RepeatModeOption.Off))
        assertEquals(0, PlaybackQueueLogic.nextIndex(2, 3, RepeatModeOption.All))
        assertNull(PlaybackQueueLogic.nextIndex(2, 3, RepeatModeOption.One))
    }

    @Test
    fun previousIndex_restartsAfterThresholdAndWrapsWhenRepeatAll() {
        assertNull(PlaybackQueueLogic.previousIndex(0, 0L, 0, RepeatModeOption.Off))
        assertEquals(1, PlaybackQueueLogic.previousIndex(1, 5_000L, 3, RepeatModeOption.Off))
        assertEquals(0, PlaybackQueueLogic.previousIndex(1, 2_000L, 3, RepeatModeOption.Off))
        assertEquals(0, PlaybackQueueLogic.previousIndex(0, 1_000L, 3, RepeatModeOption.Off))
        assertEquals(2, PlaybackQueueLogic.previousIndex(0, 1_000L, 3, RepeatModeOption.All))
    }

    @Test
    fun seekAndProgress_clampSafelyForInvalidAndExtremeValues() {
        assertEquals(0L, PlaybackQueueLogic.clampSeekPosition(500L, 0L))
        assertEquals(0L, PlaybackQueueLogic.clampSeekPosition(-100L, 60_000L))
        assertEquals(60_000L, PlaybackQueueLogic.clampSeekPosition(90_000L, 60_000L))
        assertEquals(30_000L, PlaybackQueueLogic.clampSeekPosition(30_000L, 60_000L))

        assertEquals(0f, PlaybackQueueLogic.computeProgress(10_000L, 0L), 0.0001f)
        assertEquals(0f, PlaybackQueueLogic.computeProgress(-5_000L, 100_000L), 0.0001f)
        assertEquals(0.5f, PlaybackQueueLogic.computeProgress(50_000L, 100_000L), 0.0001f)
        assertEquals(1f, PlaybackQueueLogic.computeProgress(150_000L, 100_000L), 0.0001f)
    }

    @Test
    fun nextRepeatMode_cyclesOffAllOneOff() {
        assertEquals(RepeatModeOption.All, PlaybackQueueLogic.nextRepeatMode(RepeatModeOption.Off))
        assertEquals(RepeatModeOption.One, PlaybackQueueLogic.nextRepeatMode(RepeatModeOption.All))
        assertEquals(RepeatModeOption.Off, PlaybackQueueLogic.nextRepeatMode(RepeatModeOption.One))
    }

    @Test
    fun playbackUiState_reportsEmptyAndActiveNavigationFlags() {
        val empty = PlaybackUiState()
        assertFalse(empty.hasQueue)
        assertNull(empty.currentTrack)
        assertFalse(empty.canSkipPrevious)
        assertFalse(empty.canSkipNext)

        val queue = sampleTracks.map(PlaybackTrackSummary::fromAudioTrack)
        val middle = PlaybackUiState(queue = queue, currentIndex = 1, durationMs = 180_000L, positionMs = 90_000L)
        assertTrue(middle.hasQueue)
        assertEquals("Second", middle.currentTrack?.title)
        assertTrue(middle.canSkipPrevious)
        assertTrue(middle.canSkipNext)
        assertEquals(0.5f, middle.progressFraction, 0.0001f)
    }

    @Test
    fun formatDurationAndErrors_produceSafeReadableMessages() {
        assertEquals("--:--", PlaybackQueueLogic.formatDurationOrPlaceholder(0L))
        assertEquals("2:00", PlaybackQueueLogic.formatDurationOrPlaceholder(120_000L))
        assertTrue(PlaybackQueueLogic.formatPlaybackError("ERROR_CODE_IO_FILE_NOT_FOUND").contains("moved or removed"))
        assertTrue(PlaybackQueueLogic.formatPlaybackError("ERROR_CODE_DECODING_FAILED").contains("decoded"))
        assertTrue(PlaybackQueueLogic.formatPlaybackError(null).isNotBlank())
    }

    @Test
    fun computeVisibleQueueWindow_anchorsActiveTrackAndReportsTruncation() {
        val empty = PlaybackQueueLogic.computeVisibleQueueWindow(queueSize = 0, currentIndex = 0)
        assertEquals(0, empty.startIndex)
        assertEquals(0, empty.endExclusive)

        val small = PlaybackQueueLogic.computeVisibleQueueWindow(queueSize = 5, currentIndex = 4, maxVisible = 12)
        assertEquals(0, small.startIndex)
        assertEquals(5, small.endExclusive)
        assertEquals(0, small.hiddenBefore)

        val middle = PlaybackQueueLogic.computeVisibleQueueWindow(queueSize = 30, currentIndex = 20, maxVisible = 12)
        assertEquals(16, middle.startIndex)
        assertEquals(28, middle.endExclusive)
        assertEquals(16, middle.hiddenBefore)

        val tail = PlaybackQueueLogic.computeVisibleQueueWindow(queueSize = 30, currentIndex = 29, maxVisible = 12)
        assertEquals(18, tail.startIndex)
        assertEquals(30, tail.endExclusive)

        val outOfRange = PlaybackQueueLogic.computeVisibleQueueWindow(queueSize = 30, currentIndex = -5, maxVisible = 12)
        assertEquals(0, outOfRange.startIndex)
        assertEquals(12, outOfRange.endExclusive)
    }

    @Test
    fun dispatchSignature_distinguishesEqualSizeQueuesAndTrackOrder() {
        val original = sampleTracks
        val reordered = listOf(sampleTracks[0], sampleTracks[2], sampleTracks[1])
        val replaced = listOf(
            sampleTracks[0],
            sampleTracks[1],
            AudioMetadataMapper.mapRawTrack(
                RawAudioRow(40L, "Fourth", "Artist D", "Album 4", 4L, 200_000L, "audio/mpeg", null, 400L, 4L, 4, 2026)
            )
        )

        val sigOriginal = PlaybackQueueLogic.dispatchSignature(original, 10L)
        assertEquals(sigOriginal, PlaybackQueueLogic.dispatchSignature(original, 10L))
        assertTrue(sigOriginal != PlaybackQueueLogic.dispatchSignature(original, 20L))
        assertTrue(sigOriginal != PlaybackQueueLogic.dispatchSignature(reordered, 10L))
        assertTrue(sigOriginal != PlaybackQueueLogic.dispatchSignature(replaced, 10L))
    }

    @Test
    fun canSkip_respectsShuffleAndMedia3AvailabilityOverrides() {
        val queue = sampleTracks.map(PlaybackTrackSummary::fromAudioTrack)

        // Boundary tracks with shuffle off and repeat off cannot skip.
        val firstOff = PlaybackUiState(queue = queue, currentIndex = 0, positionMs = 0L)
        assertFalse(firstOff.canSkipPrevious)
        assertTrue(firstOff.canSkipNext)

        val lastOff = PlaybackUiState(queue = queue, currentIndex = 2, positionMs = 0L)
        assertTrue(lastOff.canSkipPrevious)
        assertFalse(lastOff.canSkipNext)

        // Shuffle enabled with multiple tracks enables skip in both directions.
        val firstShuffled = firstOff.copy(shuffleEnabled = true)
        assertTrue(firstShuffled.canSkipPrevious)
        assertTrue(firstShuffled.canSkipNext)

        val lastShuffled = lastOff.copy(shuffleEnabled = true)
        assertTrue(lastShuffled.canSkipPrevious)
        assertTrue(lastShuffled.canSkipNext)

        // Single-track queue with shuffle enabled still cannot skip with repeat off.
        val singleShuffled = PlaybackUiState(
            queue = listOf(queue.first()),
            currentIndex = 0,
            positionMs = 0L,
            shuffleEnabled = true,
            repeatMode = RepeatModeOption.Off
        )
        assertFalse(singleShuffled.canSkipPrevious)
        assertFalse(singleShuffled.canSkipNext)

        // Media3 authoritative availability overrides index heuristic (except restart threshold).
        val media3Override = firstOff.copy(hasPreviousMediaItem = true, hasNextMediaItem = false)
        assertTrue(media3Override.canSkipPrevious)
        assertFalse(media3Override.canSkipNext)

        // Past restart threshold, Previous restarts current track even if Media3 reports no previous item.
        val pastThreshold = middleWithOverride(queue, positionMs = 5_000L, hasPrevious = false)
        assertTrue(pastThreshold.canSkipPrevious)
    }

    private fun middleWithOverride(
        queue: List<PlaybackTrackSummary>,
        positionMs: Long,
        hasPrevious: Boolean
    ): PlaybackUiState = PlaybackUiState(
        queue = queue,
        currentIndex = 0,
        positionMs = positionMs,
        hasPreviousMediaItem = hasPrevious
    )

    @Test
    fun bufferingAndToggleState_pauseWhenBufferingWithPlayWhenReady() {
        assertTrue(PlaybackQueueLogic.shouldPauseOnToggle(isPlaying = true, playWhenReady = false, isBuffering = false))
        assertTrue(PlaybackQueueLogic.shouldPauseOnToggle(isPlaying = false, playWhenReady = true, isBuffering = true))
        assertFalse(PlaybackQueueLogic.shouldPauseOnToggle(isPlaying = false, playWhenReady = false, isBuffering = true))
        assertFalse(PlaybackQueueLogic.shouldPauseOnToggle(isPlaying = false, playWhenReady = true, isBuffering = false))

        val bufferingActive = PlaybackUiState(
            queue = sampleTracks.map(PlaybackTrackSummary::fromAudioTrack),
            currentIndex = 0,
            status = PlaybackStatus.Buffering,
            playWhenReady = true,
            isPlaying = false
        )
        assertTrue(bufferingActive.isBufferingForPlayback)
        assertTrue(bufferingActive.showPauseIcon)

        val bufferingPaused = bufferingActive.copy(playWhenReady = false)
        assertFalse(bufferingPaused.isBufferingForPlayback)
        assertFalse(bufferingPaused.showPauseIcon)
    }

    @Test
    fun pendingTransportCommand_exposesReadableDiagnosticNames() {
        assertEquals("togglePlayPause", PendingTransportCommand.TogglePlayPause.diagnosticName)
        assertEquals("skipToPrevious", PendingTransportCommand.SkipPrevious.diagnosticName)
        assertEquals("skipToNext", PendingTransportCommand.SkipNext.diagnosticName)
        assertEquals("skipToQueueIndex(2)", PendingTransportCommand.SkipToQueueIndex(2).diagnosticName)
        assertEquals("seekTo(45000)", PendingTransportCommand.SeekTo(45_000L).diagnosticName)
        assertEquals("toggleShuffle", PendingTransportCommand.ToggleShuffle.diagnosticName)
        assertEquals("cycleRepeatMode", PendingTransportCommand.CycleRepeat.diagnosticName)
    }

    @Test
    fun playerSeekMath_guardsInvalidWidthsNonFiniteInputsAndNarrowThumbBounds() {
        assertNull(PlayerSeekMath.fractionFromX(50f, 0f))
        assertNull(PlayerSeekMath.fractionFromX(50f, -10f))
        assertNull(PlayerSeekMath.fractionFromX(Float.NaN, 100f))
        assertNull(PlayerSeekMath.fractionFromX(50f, Float.POSITIVE_INFINITY))
        assertEquals(0f, PlayerSeekMath.fractionFromX(-25f, 100f)!!, 0.0001f)
        assertEquals(0.5f, PlayerSeekMath.fractionFromX(50f, 100f)!!, 0.0001f)
        assertEquals(1f, PlayerSeekMath.fractionFromX(250f, 100f)!!, 0.0001f)

        assertEquals(0L, PlayerSeekMath.positionMsFromFraction(0.5f, 0L))
        assertEquals(0L, PlayerSeekMath.positionMsFromFraction(Float.NaN, 120_000L))
        assertEquals(60_000L, PlayerSeekMath.positionMsFromFraction(0.5f, 120_000L))
        assertEquals(120_000L, PlayerSeekMath.positionMsFromFraction(2.0f, 120_000L))

        // Narrow canvas (width < 2 * thumbRadius) must center without throwing IllegalArgumentException.
        assertEquals(4f, PlayerSeekMath.thumbCenterX(0f, widthPx = 8f, thumbRadiusPx = 6f), 0.0001f)
        assertEquals(4f, PlayerSeekMath.thumbCenterX(1f, widthPx = 8f, thumbRadiusPx = 6f), 0.0001f)
        assertEquals(0f, PlayerSeekMath.thumbCenterX(0.5f, widthPx = 0f, thumbRadiusPx = 6f), 0.0001f)
        assertEquals(6f, PlayerSeekMath.thumbCenterX(0f, widthPx = 100f, thumbRadiusPx = 6f), 0.0001f)
        assertEquals(94f, PlayerSeekMath.thumbCenterX(1f, widthPx = 100f, thumbRadiusPx = 6f), 0.0001f)
    }
}
