package com.auralis.music

import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.AudioPermissionNames
import com.auralis.music.data.library.RawAudioRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLibraryMetadataTest {

    @Test
    fun resolveAudioPermission_selectsCorrectPermissionByApiLevel() {
        assertEquals(
            AudioPermissionNames.READ_EXTERNAL_STORAGE,
            AudioMetadataMapper.resolveAudioPermission(26)
        )
        assertEquals(
            AudioPermissionNames.READ_EXTERNAL_STORAGE,
            AudioMetadataMapper.resolveAudioPermission(32)
        )
        assertEquals(
            AudioPermissionNames.READ_MEDIA_AUDIO,
            AudioMetadataMapper.resolveAudioPermission(33)
        )
        assertEquals(
            AudioPermissionNames.READ_MEDIA_AUDIO,
            AudioMetadataMapper.resolveAudioPermission(36)
        )
        assertEquals(
            AudioPermissionNames.READ_MEDIA_AUDIO,
            AudioMetadataMapper.resolveAudioPermission(37)
        )
    }

    @Test
    fun requiresNotificationPermission_checksApi33Threshold() {
        assertFalse(AudioMetadataMapper.requiresNotificationPermission(26))
        assertFalse(AudioMetadataMapper.requiresNotificationPermission(32))
        assertTrue(AudioMetadataMapper.requiresNotificationPermission(33))
        assertTrue(AudioMetadataMapper.requiresNotificationPermission(36))
        assertTrue(AudioMetadataMapper.requiresNotificationPermission(37))
    }

    @Test
    fun mapRawTrack_preservesValidMetadataAndBuildsUris() {
        val raw = RawAudioRow(
            id = 42L,
            title = "  Night Drive  ",
            artist = "Auralis Ensemble",
            album = "Midnight Sessions",
            albumId = 99L,
            durationMs = 215_000L,
            mimeType = "audio/flac",
            displayName = "01_night_drive.flac",
            sizeBytes = 12_345_678L,
            dateAddedSeconds = 1_700_000_000L,
            trackNumber = 1004,
            year = 2026
        )

        val track = AudioMetadataMapper.mapRawTrack(raw)

        assertEquals(42L, track.id)
        assertEquals("Night Drive", track.title)
        assertEquals("Auralis Ensemble", track.artist)
        assertEquals("Midnight Sessions", track.album)
        assertEquals(99L, track.albumId)
        assertEquals(215_000L, track.durationMs)
        assertEquals("content://media/external/audio/media/42", track.contentUri)
        assertEquals("content://media/external/audio/albumart/99", track.artworkUri)
        assertEquals("audio/flac", track.mimeType)
        assertEquals("01_night_drive.flac", track.displayName)
        assertEquals(12_345_678L, track.sizeBytes)
        assertEquals(1_700_000_000L, track.dateAddedSeconds)
        assertEquals(4, track.trackNumber)
        assertEquals(2026, track.year)
    }

    @Test
    fun mapRawTrack_handlesUnavailableMetadataAndInvalidNumericValues() {
        val raw = RawAudioRow(
            id = 7L,
            title = "   ",
            artist = "<unknown>",
            album = null,
            albumId = 0L,
            durationMs = -500L,
            mimeType = " ",
            displayName = "ambient_sketch.mp3",
            sizeBytes = -10L,
            dateAddedSeconds = -1L,
            trackNumber = 0,
            year = 0
        )

        val track = AudioMetadataMapper.mapRawTrack(raw)

        assertEquals("ambient_sketch", track.title)
        assertEquals(AudioMetadataMapper.UNKNOWN_ARTIST, track.artist)
        assertEquals(AudioMetadataMapper.UNKNOWN_ALBUM, track.album)
        assertEquals(0L, track.albumId)
        assertEquals(0L, track.durationMs)
        assertNull(track.artworkUri)
        assertNull(track.mimeType)
        assertEquals(0L, track.sizeBytes)
        assertEquals(0L, track.dateAddedSeconds)
        assertNull(track.trackNumber)
        assertNull(track.year)
    }

    @Test
    fun normalizeTitle_fallsBackToUnknownTitleWhenBothMissing() {
        assertEquals(
            AudioMetadataMapper.UNKNOWN_TITLE,
            AudioMetadataMapper.normalizeTitle(null, null)
        )
        assertEquals(
            AudioMetadataMapper.UNKNOWN_TITLE,
            AudioMetadataMapper.normalizeTitle("<unknown>", "   ")
        )
    }

    @Test
    fun normalizeTrackNumber_decodesDiscAndTrackValuesSafely() {
        assertNull(AudioMetadataMapper.normalizeTrackNumber(null))
        assertNull(AudioMetadataMapper.normalizeTrackNumber(-3))
        assertNull(AudioMetadataMapper.normalizeTrackNumber(0))
        assertNull(AudioMetadataMapper.normalizeTrackNumber(1000))
        assertEquals(5, AudioMetadataMapper.normalizeTrackNumber(5))
        assertEquals(12, AudioMetadataMapper.normalizeTrackNumber(2012))
    }

    @Test
    fun formatDuration_handlesZeroNegativeMinutesAndHours() {
        assertEquals("0:00", AudioMetadataMapper.formatDuration(0L))
        assertEquals("0:00", AudioMetadataMapper.formatDuration(-4200L))
        assertEquals("0:09", AudioMetadataMapper.formatDuration(9_500L))
        assertEquals("3:35", AudioMetadataMapper.formatDuration(215_000L))
        assertEquals("1:02:05", AudioMetadataMapper.formatDuration(3_725_000L))
    }

    @Test
    fun buildAlbumAndArtistSummaries_groupAndSortAlphabetically() {
        val tracks = listOf(
            AudioMetadataMapper.mapRawTrack(
                RawAudioRow(1, "Intro", "Solis", "Dawn", 10, 60_000, "audio/mpeg", null, 100, 1, 1, 2024)
            ),
            AudioMetadataMapper.mapRawTrack(
                RawAudioRow(2, "Pulse", "Solis", "Dawn", 10, 120_000, "audio/mpeg", null, 200, 2, 2, 2025)
            ),
            AudioMetadataMapper.mapRawTrack(
                RawAudioRow(3, "Echo", "aura", "Afterglow", 20, 180_000, "audio/flac", null, 300, 3, 1, 2026)
            )
        )

        val albums = AudioMetadataMapper.buildAlbumSummaries(tracks)
        assertEquals(listOf("Afterglow", "Dawn"), albums.map { it.title })
        assertEquals(1, albums[0].trackCount)
        assertEquals(2, albums[1].trackCount)
        assertEquals(2025, albums[1].year)

        val artists = AudioMetadataMapper.buildArtistSummaries(tracks)
        assertEquals(listOf("aura", "Solis"), artists.map { it.name })
        assertEquals(1, artists[0].albumCount)
        assertEquals(1, artists[0].trackCount)
        assertEquals(1, artists[1].albumCount)
        assertEquals(2, artists[1].trackCount)
    }
}
