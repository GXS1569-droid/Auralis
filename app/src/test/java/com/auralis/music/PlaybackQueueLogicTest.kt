package com.auralis.music

import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.RawAudioRow
import com.auralis.music.playback.PlaybackQueueLogic
import com.auralis.music.playback.PlaybackTrackSummary
import com.auralis.music.playback.PlaybackUiState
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
}
