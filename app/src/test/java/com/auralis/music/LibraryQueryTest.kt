package com.auralis.music

import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.data.library.LibraryQuery
import com.auralis.music.data.library.LibrarySortOption
import com.auralis.music.data.library.RawAudioRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryQueryTest {

    private val sampleTracks = listOf(
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(1L, "Midnight Echo", "Solis", "Nocturne", 10L, 180_000L, "audio/flac", null, 100L, 1000L, 2, 2025)
        ),
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(2L, "Aperture", "aura", "Glass Rooms", 20L, 240_000L, "audio/mpeg", null, 200L, 3000L, 1, 2026)
        ),
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(3L, "Dawnlight", "Solis", "Nocturne", 10L, 120_000L, "audio/flac", null, 300L, 2000L, 1, 2025)
        ),
        AudioMetadataMapper.mapRawTrack(
            RawAudioRow(4L, "Static Bloom", "Solis", "Afterglow", 30L, 210_000L, "audio/mpeg", null, 400L, 4000L, null, 2026)
        )
    )

    @Test
    fun filterTracks_matchesTitleArtistAndAlbumCaseInsensitively() {
        assertEquals(4, LibraryQuery.filterTracks(sampleTracks, "   ").size)
        assertEquals(listOf(2L), LibraryQuery.filterTracks(sampleTracks, "APERTURE").map { it.id })
        assertEquals(listOf(1L, 3L, 4L), LibraryQuery.filterTracks(sampleTracks, "solis").map { it.id })
        assertEquals(listOf(1L, 3L), LibraryQuery.filterTracks(sampleTracks, "noct").map { it.id })
        assertTrue(LibraryQuery.filterTracks(sampleTracks, "nonexistent").isEmpty())
    }

    @Test
    fun filterAlbumsAndArtists_matchesNamesAndHandlesEmptyResults() {
        val albums = AudioMetadataMapper.buildAlbumSummaries(sampleTracks)
        assertEquals(listOf("Glass Rooms"), LibraryQuery.filterAlbums(albums, "aura").map { it.title })
        assertEquals(listOf("Nocturne"), LibraryQuery.filterAlbums(albums, "nocturne").map { it.title })
        assertTrue(LibraryQuery.filterAlbums(albums, "zzz").isEmpty())

        val artists = AudioMetadataMapper.buildArtistSummaries(sampleTracks)
        assertEquals(listOf("Solis"), LibraryQuery.filterArtists(artists, "SOL").map { it.name })
        assertTrue(LibraryQuery.filterArtists(artists, "missing").isEmpty())
    }

    @Test
    fun sortTracks_supportsTitleArtistAlbumDurationAndDateAdded() {
        assertEquals(
            listOf("Aperture", "Dawnlight", "Midnight Echo", "Static Bloom"),
            LibraryQuery.sortTracks(sampleTracks, LibrarySortOption.Title).map { it.title }
        )
        assertEquals(
            listOf(2L, 4L, 3L, 1L),
            LibraryQuery.sortTracks(sampleTracks, LibrarySortOption.Artist).map { it.id }
        )
        assertEquals(
            listOf(4L, 2L, 3L, 1L),
            LibraryQuery.sortTracks(sampleTracks, LibrarySortOption.Album).map { it.id }
        )
        assertEquals(
            listOf(2L, 4L, 1L, 3L),
            LibraryQuery.sortTracks(sampleTracks, LibrarySortOption.Duration).map { it.id }
        )
        assertEquals(
            listOf(4L, 2L, 3L, 1L),
            LibraryQuery.sortTracks(sampleTracks, LibrarySortOption.DateAdded).map { it.id }
        )
    }

    @Test
    fun tracksForAlbum_ordersByTrackNumberThenTitle() {
        val nocturne = LibraryQuery.tracksForAlbum(sampleTracks, albumId = 10L, albumTitle = "Nocturne", artistName = "Solis")
        assertEquals(listOf(3L, 1L), nocturne.map { it.id })
        assertTrue(LibraryQuery.tracksForAlbum(sampleTracks, albumId = 99L, albumTitle = "Missing").isEmpty())
    }

    @Test
    fun tracksForArtist_ordersByAlbumTrackNumberThenTitle() {
        val solis = LibraryQuery.tracksForArtist(sampleTracks, artistName = "Solis")
        assertEquals(listOf(4L, 3L, 1L), solis.map { it.id })
        assertTrue(LibraryQuery.tracksForArtist(sampleTracks, artistName = "Nobody").isEmpty())
    }

    @Test
    fun searchAndSortCombined_returnsDeterministicFilteredOrdering() {
        val filtered = LibraryQuery.filterTracks(sampleTracks, "solis")
        val byDuration = LibraryQuery.sortTracks(filtered, LibrarySortOption.Duration)
        assertEquals(listOf(4L, 1L, 3L), byDuration.map { it.id })
        assertEquals(LibrarySortOption.Title, LibrarySortOption.fromName("unknown"))
        assertEquals(LibrarySortOption.DateAdded, LibrarySortOption.fromName("DateAdded"))
    }
}
