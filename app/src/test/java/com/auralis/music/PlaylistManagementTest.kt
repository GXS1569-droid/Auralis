package com.auralis.music

import com.auralis.music.data.library.AudioTrack
import com.auralis.music.data.playlist.PlaylistCodec
import com.auralis.music.data.playlist.PlaylistController
import com.auralis.music.data.playlist.PlaylistOperations
import com.auralis.music.data.playlist.PlaylistStore
import com.auralis.music.data.playlist.UserPlaylist
import com.auralis.music.playback.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistManagementTest {
    private class FakeKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private fun track(id: Long, title: String) = AudioTrack(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album $id",
        albumId = id,
        durationMs = 180_000L + id * 1_000L,
        contentUri = "content://media/external/audio/media/$id",
        artworkUri = null,
        mimeType = "audio/mpeg",
        displayName = "$title.mp3",
        sizeBytes = 4_000_000L,
        dateAddedSeconds = 1_700_000_000L + id,
        trackNumber = id.toInt(),
        year = 2026
    )

    @Test
    fun createAndRename_normalizesNamesAndRejectsBlankOrDuplicate() {
        val created = PlaylistOperations.create(
            playlists = emptyList(),
            rawName = "  Late   Night  Drive ",
            id = "pl-1",
            nowEpochMs = 100L
        ).getOrThrow()

        assertEquals(1, created.size)
        assertEquals("Late Night Drive", created.first().name)

        assertTrue(PlaylistOperations.create(created, "   ", "pl-2", 110L).isFailure)
        assertTrue(PlaylistOperations.create(created, "late night drive", "pl-2", 110L).isFailure)

        val second = PlaylistOperations.create(created, "Focus", "pl-2", 120L).getOrThrow()
        assertTrue(PlaylistOperations.rename(second, "pl-2", "LATE NIGHT DRIVE", 130L).isFailure)
        assertTrue(PlaylistOperations.rename(second, "pl-2", "  ", 130L).isFailure)
        assertTrue(PlaylistOperations.rename(second, "missing", "Other", 130L).isFailure)

        val renamed = PlaylistOperations.rename(second, "pl-1", "  Night   Cruising ", 140L).getOrThrow()
        assertEquals("Night Cruising", renamed.first { it.id == "pl-1" }.name)
        assertEquals("Focus", renamed.first { it.id == "pl-2" }.name)
        assertEquals(140L, renamed.first { it.id == "pl-1" }.updatedAtEpochMs)
    }

    @Test
    fun delete_removesOnlyTargetPlaylistAndPreservesOthers() {
        val initial = listOf(
            UserPlaylist("pl-1", "Alpha", listOf(1L, 2L), 10L, 10L),
            UserPlaylist("pl-2", "Beta", listOf(2L, 3L), 20L, 20L),
            UserPlaylist("pl-3", "Gamma", listOf(4L), 30L, 30L)
        )

        val remaining = PlaylistOperations.delete(initial, "pl-2")
        assertEquals(listOf("pl-1", "pl-3"), remaining.map { it.id })
        assertEquals(listOf(1L, 2L), remaining.first { it.id == "pl-1" }.trackIds)
        assertEquals(listOf(4L), remaining.first { it.id == "pl-3" }.trackIds)

        val filtered = PlaylistOperations.filterPlaylists(remaining, "gam")
        assertEquals(listOf("Gamma"), filtered.map { it.name })
    }

    @Test
    fun addAndRemoveTrack_isIdempotentAndDoesNotAffectOtherPlaylists() {
        val initial = listOf(
            UserPlaylist("pl-1", "Alpha", listOf(10L, 20L), 10L, 10L),
            UserPlaylist("pl-2", "Beta", listOf(20L, 30L), 20L, 20L)
        )

        val afterAdd = PlaylistOperations.addTrack(initial, "pl-1", 30L, 50L)
        assertEquals(listOf(10L, 20L, 30L), afterAdd.first { it.id == "pl-1" }.trackIds)
        assertEquals(listOf(20L, 30L), afterAdd.first { it.id == "pl-2" }.trackIds)

        val afterDuplicate = PlaylistOperations.addTrack(afterAdd, "pl-1", 20L, 60L)
        assertEquals(afterAdd, afterDuplicate)

        val afterRemove = PlaylistOperations.removeTrack(afterAdd, "pl-1", 20L, 70L)
        assertEquals(listOf(10L, 30L), afterRemove.first { it.id == "pl-1" }.trackIds)
        assertEquals(listOf(20L, 30L), afterRemove.first { it.id == "pl-2" }.trackIds)
        assertEquals(20L, afterRemove.first { it.id == "pl-2" }.updatedAtEpochMs)
    }

    @Test
    fun resolve_preservesPlaylistOrderAndCountsUnavailableTracks() {
        val library = listOf(track(1L, "First"), track(2L, "Second"), track(3L, "Third"))
        val playlist = UserPlaylist(
            id = "pl-1",
            name = "Ordered",
            trackIds = listOf(3L, 99L, 1L, 42L, 2L),
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 2L
        )

        val resolved = PlaylistOperations.resolve(playlist, library)
        assertEquals(listOf(3L, 1L, 2L), resolved.availableTracks.map { it.id })
        assertEquals(2, resolved.missingTrackCount)
    }

    @Test
    fun resolve_handlesEmptyAndAllUnavailablePlaylistsGracefully() {
        val empty = UserPlaylist("pl-e", "Empty", emptyList(), 1L, 1L)
        val emptyResolved = PlaylistOperations.resolve(empty, listOf(track(1L, "One")))
        assertTrue(emptyResolved.availableTracks.isEmpty())
        assertEquals(0, emptyResolved.missingTrackCount)

        val stale = UserPlaylist("pl-s", "Missing", listOf(50L, 51L), 1L, 1L)
        val staleResolved = PlaylistOperations.resolve(stale, listOf(track(1L, "One")))
        assertTrue(staleResolved.availableTracks.isEmpty())
        assertEquals(2, staleResolved.missingTrackCount)
    }

    @Test
    fun codec_roundTripsSpecialCharactersUnicodeAndEmptyLists() {
        assertEquals(emptyList<UserPlaylist>(), PlaylistCodec.decode(PlaylistCodec.encode(emptyList())))

        val playlists = listOf(
            UserPlaylist(
                id = "id:with;delims|S3:x;",
                name = "Synthwave 🌙 | \"Tape #1\"\nVol;2",
                trackIds = listOf(101L, 202L, 999999999999L),
                createdAtEpochMs = 1_700_000_000_000L,
                updatedAtEpochMs = 1_700_000_010_000L
            ),
            UserPlaylist(
                id = "pl-empty",
                name = "Quiet",
                trackIds = emptyList(),
                createdAtEpochMs = 1_700_000_020_000L,
                updatedAtEpochMs = 1_700_000_020_000L
            )
        )

        val encoded = PlaylistCodec.encode(playlists)
        assertEquals(playlists, PlaylistCodec.decode(encoded))
    }

    @Test
    fun codec_rejectsCorruptedTruncatedAndUnknownSchemaPayloads() {
        assertEquals(emptyList<UserPlaylist>(), PlaylistCodec.decode(null))
        assertEquals(emptyList<UserPlaylist>(), PlaylistCodec.decode(""))
        assertEquals(emptyList<UserPlaylist>(), PlaylistCodec.decode("S1:2;S1:0;"))
        assertEquals(emptyList<UserPlaylist>(), PlaylistCodec.decode("S1:1;S1:1;S4:id-1;"))
        assertEquals(emptyList<UserPlaylist>(), PlaylistCodec.decode("not-a-valid-payload"))
    }

    @Test
    fun controller_persistsChangesAcrossReloadsUsingKeyValueStore() {
        val backing = FakeKeyValueStore()
        var nextId = 1
        var now = 1_000L

        val firstSession = PlaylistController(
            store = PlaylistStore(backing),
            idProvider = { "pl-${nextId++}" },
            clockMs = { now++ }
        )

        assertNull(firstSession.createPlaylist("Morning Run"))
        assertNull(firstSession.createPlaylist("Studio Mix"))
        assertTrue(firstSession.createPlaylist("morning run") != null)
        assertTrue(firstSession.addTrackToPlaylist("pl-1", 11L))
        assertFalse(firstSession.addTrackToPlaylist("pl-1", 11L))
        assertTrue(firstSession.addTrackToPlaylist("pl-1", 22L))
        assertNull(firstSession.renamePlaylist("pl-2", "Deep Focus"))
        firstSession.removeTrackFromPlaylist("pl-1", 11L)

        val reloaded = PlaylistController(store = PlaylistStore(backing))
        assertEquals(listOf("Morning Run", "Deep Focus"), reloaded.playlists.value.map { it.name })
        assertEquals(listOf(22L), reloaded.playlists.value.first { it.id == "pl-1" }.trackIds)

        reloaded.deletePlaylist("pl-2")
        val afterDelete = PlaylistController(store = PlaylistStore(backing))
        assertEquals(listOf("pl-1"), afterDelete.playlists.value.map { it.id })

        var seededId = 100
        val seededSession = PlaylistController(
            store = PlaylistStore(backing),
            idProvider = { "pl-${seededId++}" }
        )
        assertNull(seededSession.createPlaylist("Quick Mix", initialTrackId = 77L))
        val afterSeed = PlaylistController(store = PlaylistStore(backing))
        assertEquals(listOf(77L), afterSeed.playlists.value.first { it.name == "Quick Mix" }.trackIds)
    }
}
