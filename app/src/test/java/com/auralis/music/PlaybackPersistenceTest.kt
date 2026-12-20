package com.auralis.music

import com.auralis.music.playback.KeyValueStore
import com.auralis.music.playback.PersistedPlaybackState
import com.auralis.music.playback.PersistedQueueItem
import com.auralis.music.playback.PlaybackRestoreLogic
import com.auralis.music.playback.PlaybackStateCodec
import com.auralis.music.playback.PlaybackStateStore
import com.auralis.music.playback.RepeatModeOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPersistenceTest {

    private class FakeKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private fun sampleQueue(): List<PersistedQueueItem> = listOf(
        PersistedQueueItem(
            id = "1",
            uri = "content://media/external/audio/media/1",
            title = "Echoes: Part I | Live; \"Midnight\"",
            artist = "Aura\nLine",
            album = "Quiet Studies",
            artworkUri = "content://media/external/audio/albumart/10",
            mimeType = "audio/flac",
            durationMs = 200_000L
        ),
        PersistedQueueItem(
            id = "2",
            uri = "content://media/external/audio/media/2",
            title = "Horizon",
            artist = "Solis",
            album = "Unknown album",
            artworkUri = null,
            mimeType = null,
            durationMs = 150_000L
        )
    )

    @Test
    fun codec_roundTripsSpecialCharactersAndNullableFields() {
        val original = PersistedPlaybackState(
            lastTrackId = "1",
            lastTrackUri = "content://media/external/audio/media/1",
            queue = sampleQueue(),
            currentIndex = 0,
            positionMs = 45_250L,
            shuffleEnabled = true,
            repeatMode = RepeatModeOption.One,
            updatedAtEpochMs = 1_700_000_000L
        )

        val decoded = PlaybackStateCodec.decode(PlaybackStateCodec.encode(original))
        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun codec_rejectsCorruptedTruncatedOrUnknownSchemaPayloads() {
        assertNull(PlaybackStateCodec.decode(null))
        assertNull(PlaybackStateCodec.decode(""))
        assertNull(PlaybackStateCodec.decode("S1:9;"))
        assertNull(PlaybackStateCodec.decode("S1:1;S10:abc;"))
        assertNull(PlaybackStateCodec.decode("garbage"))
    }

    @Test
    fun store_persistsAndRestoresPreferencesAndClearRemovesSnapshot() {
        val store = PlaybackStateStore(FakeKeyValueStore())
        assertNull(store.load())

        store.savePreferences(shuffleEnabled = true, repeatMode = RepeatModeOption.All)
        val loaded = store.load()
        assertNotNull(loaded)
        assertTrue(loaded!!.shuffleEnabled)
        assertEquals(RepeatModeOption.All, loaded.repeatMode)
        assertTrue(loaded.queue.isEmpty())

        store.clear()
        assertNull(store.load())
    }

    @Test
    fun restore_filtersDeletedTracksAndRemapsCurrentIndexSafely() {
        val saved = PersistedPlaybackState(
            lastTrackId = "2",
            lastTrackUri = "content://media/external/audio/media/2",
            queue = sampleQueue(),
            currentIndex = 1,
            positionMs = 60_000L,
            shuffleEnabled = false,
            repeatMode = RepeatModeOption.All
        )

        val restore = PlaybackRestoreLogic.resolveRestore(
            persisted = saved,
            accessibleUris = setOf("content://media/external/audio/media/2")
        )

        assertTrue(restore.hasPlayableQueue)
        assertEquals(1, restore.queue.size)
        assertEquals(0, restore.currentIndex)
        assertEquals("2", restore.queue[0].id)
        assertEquals(60_000L, restore.positionMs)
        assertEquals(1, restore.droppedEntryCount)
        assertEquals(RepeatModeOption.All, restore.repeatMode)
        assertFalse(restore.autoPlay)
    }

    @Test
    fun restore_resetsPositionWhenLastTrackWasDeletedAndFallsBackSafely() {
        val saved = PersistedPlaybackState(
            lastTrackId = "2",
            lastTrackUri = "content://media/external/audio/media/2",
            queue = sampleQueue(),
            currentIndex = 1,
            positionMs = 120_000L,
            shuffleEnabled = true,
            repeatMode = RepeatModeOption.One
        )

        val restore = PlaybackRestoreLogic.resolveRestore(
            persisted = saved,
            accessibleUris = setOf("content://media/external/audio/media/1")
        )

        assertTrue(restore.hasPlayableQueue)
        assertEquals(0, restore.currentIndex)
        assertEquals("1", restore.queue[0].id)
        assertEquals(0L, restore.positionMs)
        assertTrue(restore.shuffleEnabled)
        assertEquals(RepeatModeOption.One, restore.repeatMode)
        assertFalse(restore.autoPlay)
    }

    @Test
    fun restore_clampsOutOfRangePositionAndRejectsInvalidQueueEntries() {
        val saved = PersistedPlaybackState(
            lastTrackId = "1",
            lastTrackUri = "content://media/external/audio/media/1",
            queue = listOf(
                PersistedQueueItem("", "content://media/external/audio/media/9", "Bad ID", "A", "B", null, null, 1000L),
                PersistedQueueItem("8", "invalid://bad", "Bad URI", "A", "B", null, null, 1000L),
                sampleQueue().first()
            ),
            currentIndex = 99,
            positionMs = 999_999L
        )

        val restore = PlaybackRestoreLogic.resolveRestore(saved, accessibleUris = null)
        assertTrue(restore.hasPlayableQueue)
        assertEquals(1, restore.queue.size)
        assertEquals(0, restore.currentIndex)
        assertEquals(200_000L, restore.positionMs)
        assertEquals(2, restore.droppedEntryCount)
        assertFalse(restore.autoPlay)
    }

    @Test
    fun restore_preservesPreferencesWhenAllTracksAreUnavailable() {
        val saved = PersistedPlaybackState(
            lastTrackId = "1",
            lastTrackUri = "content://media/external/audio/media/1",
            queue = sampleQueue(),
            currentIndex = 0,
            positionMs = 30_000L,
            shuffleEnabled = true,
            repeatMode = RepeatModeOption.All
        )

        val restore = PlaybackRestoreLogic.resolveRestore(saved, accessibleUris = emptySet())
        assertFalse(restore.hasPlayableQueue)
        assertEquals(-1, restore.currentIndex)
        assertEquals(0L, restore.positionMs)
        assertEquals(2, restore.droppedEntryCount)
        assertTrue(restore.shuffleEnabled)
        assertEquals(RepeatModeOption.All, restore.repeatMode)
        assertFalse(restore.autoPlay)
    }
}
