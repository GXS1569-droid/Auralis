package com.auralis.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLogicTest {
    @Test
    fun homeCardOrderRemovesDuplicatesAndRestoresMissingSections() {
        assertEquals(listOf("recent", "artwork"), LibraryLogic.normalizedHomeCardOrder(listOf("recent", "recent", "unknown")))
        assertEquals(listOf("artwork", "recent"), LibraryLogic.normalizedHomeCardOrder(emptyList()))
        assertEquals(listOf("artwork", "recent"), LibraryLogic.normalizedHomeCardOrder(listOf("artwork", "recent")))
    }

    @Test
    fun navigationOrderRemovesDuplicatesAndRestoresMissingDestinations() {
        val available = listOf("HOME", "LIBRARY", "PLAYER", "EQUALIZER")
        assertEquals(
            listOf("PLAYER", "HOME", "LIBRARY", "EQUALIZER"),
            LibraryLogic.normalizedTabOrder(listOf("PLAYER", "PLAYER", "UNKNOWN", "HOME"), available)
        )
        assertEquals(available, LibraryLogic.normalizedTabOrder(emptyList(), available))
        assertEquals(emptyList<String>(), LibraryLogic.normalizedTabOrder(listOf("HOME"), emptyList()))
    }

    @Test
    fun artworkGrantIsReleasedOnlyWhenNoOtherTrackReferencesIt() {
        val oldUri = "content://provider/document/cover-1"
        assertFalse(LibraryLogic.shouldReleaseArtworkGrant(oldUri, oldUri, emptyList()))
        assertFalse(LibraryLogic.shouldReleaseArtworkGrant(oldUri, "content://provider/document/cover-2", listOf(oldUri)))
        assertTrue(LibraryLogic.shouldReleaseArtworkGrant(oldUri, "content://provider/document/cover-2", listOf("content://provider/document/cover-3")))
        assertFalse(LibraryLogic.shouldReleaseArtworkGrant(null, "content://provider/document/cover-2", emptyList()))
    }

    @Test
    fun albumCollectionsDistinguishSameNamedAlbumsByArtistAndPreferMediaStoreIds() {
        assertEquals("album:id:42", LibraryLogic.albumCollectionId(42L, "Shared Album", "Artist A"))
        assertEquals("album:id:42", LibraryLogic.albumCollectionId(42L, "Shared Album", "Artist B"))
        val artistA = LibraryLogic.albumCollectionId(0L, "Shared Album", "Artist A")
        val artistB = LibraryLogic.albumCollectionId(0L, "Shared Album", "Artist B")
        assertTrue(artistA.startsWith("album:key:"))
        assertTrue(artistB.startsWith("album:key:"))
        assertFalse(artistA == artistB)
        assertEquals(artistA, LibraryLogic.albumCollectionId(0L, "Shared Album", "Artist A"))
    }

    @Test
    fun savedStreamCollectionIsCappedAndDeterministic() {
        val streams = setOf("url-c", "url-a", "url-b")
        assertEquals(setOf("url-a", "url-b"), LibraryLogic.boundedSavedStreams(streams, 2))
        assertEquals(emptySet<String>(), LibraryLogic.boundedSavedStreams(streams, -1))
        assertEquals(emptySet<String>(), LibraryLogic.boundedSavedStreams(streams, 0))
        assertEquals(streams, LibraryLogic.boundedSavedStreams(streams, 10))
    }

    @Test
    fun boundedSavedStreamsKeepsOnlyTheEarliestEntriesWhileIterating() {
        val streams = (1..10_000).map { "stream-" + it.toString().padStart(5, '0') }.reversed().toSet()
        val expected = (1..200).map { "stream-" + it.toString().padStart(5, '0') }.toSet()
        assertEquals(expected, LibraryLogic.boundedSavedStreams(streams))
    }

    @Test
    fun boundedStreamReadMakesProgressWhenBulkReadReturnsZero() {
        val input = object : java.io.InputStream() {
            private val bytes = byteArrayOf(10, 20, 30)
            private var index = 0
            private var firstBulkRead = true
            override fun read(): Int =
                if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (firstBulkRead) {
                    firstBulkRead = false
                    return 0
                }
                if (index >= bytes.size) return -1
                val count = minOf(length, bytes.size - index)
                bytes.copyInto(buffer, offset, index, index + count)
                index += count
                return count
            }
        }
        assertEquals(listOf<Byte>(10, 20, 30), LibraryLogic.readLimitedBytes(input, 3).toList())
    }

    @Test
    fun boundedStreamReadRejectsDataBeyondLimit() {
        val input = java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        try {
            LibraryLogic.readLimitedBytes(input, 3)
            throw AssertionError("Expected input-size limit to be enforced.")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun pcmFrameCountIgnoresIncompleteTrailingFrameBytes() {
        assertEquals(2, LibraryLogic.completePcmFrameCount(19, 8))
        assertEquals(0, LibraryLogic.completePcmFrameCount(7, 8))
        assertEquals(0, LibraryLogic.completePcmFrameCount(20, 0))
        assertEquals(0, LibraryLogic.completePcmFrameCount(-1, 4))
    }

    @Test
    fun restoredSleepTimerDeadlineIsExpiredOrCappedSafely() {
        assertEquals(0L, LibraryLogic.remainingSleepTimerMillis(0L, 1_000L))
        assertEquals(0L, LibraryLogic.remainingSleepTimerMillis(-1L, 1_000L))
        assertEquals(0L, LibraryLogic.remainingSleepTimerMillis(999L, 1_000L))
        assertEquals(60_000L, LibraryLogic.remainingSleepTimerMillis(61_000L, 1_000L))
        assertEquals(10_800_000L, LibraryLogic.remainingSleepTimerMillis(Long.MAX_VALUE, 1_000L))
        assertEquals(0L, LibraryLogic.remainingSleepTimerMillis(10_000L, -1L))
        assertEquals(0L, LibraryLogic.remainingSleepTimerMillis(10_000L, 1_000L, maximumMinutes = 0))
    }

    @Test
    fun nonFiniteFloatPcmSamplesAreSilencedWithoutChangingFiniteSamples() {
        assertEquals(0f, LibraryLogic.finitePcmSample(Float.NaN), 0f)
        assertEquals(0f, LibraryLogic.finitePcmSample(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, LibraryLogic.finitePcmSample(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0.375f, LibraryLogic.finitePcmSample(0.375f), 0f)
    }


    @Test
    fun dspParametersReplaceNonFiniteValuesWithSafeDefaultsAndClampFiniteValues() {
        assertEquals(0f, LibraryLogic.finiteClamped(Float.NaN, -12f, 12f, 0f), 0f)
        assertEquals(1f, LibraryLogic.finiteClamped(Float.POSITIVE_INFINITY, 0.2f, 10f, 1f), 0f)
        assertEquals(1f, LibraryLogic.finiteClamped(Float.NEGATIVE_INFINITY, 0f, 1f, 1f), 0f)
        assertEquals(-12f, LibraryLogic.finiteClamped(-20f, -12f, 12f, 0f), 0f)
        assertEquals(8f, LibraryLogic.finiteClamped(8f, -12f, 12f, 0f), 0f)
    }

    @Test
    fun playbackSpeedIsFiniteAndClampedToSupportedPlayerRange() {
        assertEquals(1f, LibraryLogic.boundedPlaybackSpeed(Float.NaN), 0f)
        assertEquals(1f, LibraryLogic.boundedPlaybackSpeed(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, LibraryLogic.boundedPlaybackSpeed(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(LibraryLogic.MIN_PLAYBACK_SPEED, LibraryLogic.boundedPlaybackSpeed(0.5f), 0f)
        assertEquals(LibraryLogic.MIN_PLAYBACK_SPEED, LibraryLogic.boundedPlaybackSpeed(0.75f), 0f)
        assertEquals(1.25f, LibraryLogic.boundedPlaybackSpeed(1.25f), 0f)
        assertEquals(LibraryLogic.MAX_PLAYBACK_SPEED, LibraryLogic.boundedPlaybackSpeed(2f), 0f)
        assertEquals(LibraryLogic.MAX_PLAYBACK_SPEED, LibraryLogic.boundedPlaybackSpeed(3f), 0f)
    }

    @Test
    fun librarySearchMatchesAllFieldsAndNormalizesWhitespace() {
        assertEquals(true, LibraryLogic.matchesLibraryQuery("  blue moon  ", "Blue Moon", null, null))
        assertEquals(true, LibraryLogic.matchesLibraryQuery("radiohead", null, "Radiohead", null))
        assertEquals(true, LibraryLogic.matchesLibraryQuery("ok computer", null, null, "OK Computer"))
        assertEquals(true, LibraryLogic.matchesLibraryQuery("  jazz  ", null, null, null, genre = "Jazz"))
        assertEquals(true, LibraryLogic.matchesLibraryQuery("folder", null, null, null, folder = "Music/Folder"))
        assertEquals(false, LibraryLogic.matchesLibraryQuery("   ", null, null, null))
    }

    @Test
    fun librarySearchRejectsQueriesOverSupportedLength() {
        assertEquals(false, LibraryLogic.matchesLibraryQuery("x".repeat(257), "x".repeat(256), null, null))
        assertEquals(true, LibraryLogic.matchesLibraryQuery("x".repeat(256), "x".repeat(256), null, null))
    }

    @Test
    fun browserPageSizeIsBoundedForInvalidAndOversizedRequests() {
        assertEquals(1, LibraryLogic.safeBrowserPageSize(0))
        assertEquals(1, LibraryLogic.safeBrowserPageSize(-20))
        assertEquals(500, LibraryLogic.safeBrowserPageSize(Int.MAX_VALUE))
        assertEquals(40, LibraryLogic.safeBrowserPageSize(40))
        assertEquals(1, LibraryLogic.safeBrowserPageSize(8, 0))
    }

    @Test
    fun mediaStoreAudioItemIdExtractsOnlyPositiveNumericItemIds() {
        assertEquals("42", LibraryLogic.mediaStoreAudioItemId("/external/audio/media/42"))
        assertEquals("42", LibraryLogic.mediaStoreAudioItemId("/external_primary/audio/media/42"))
        assertEquals("9223372036854775807", LibraryLogic.mediaStoreAudioItemId("/external/audio/media/9223372036854775807"))
        assertNull(LibraryLogic.mediaStoreAudioItemId(null))
        assertNull(LibraryLogic.mediaStoreAudioItemId("/external/audio/media"))
        assertNull(LibraryLogic.mediaStoreAudioItemId("/external/audio/media/not-a-number"))
        assertNull(LibraryLogic.mediaStoreAudioItemId("/external/audio/media/0"))
        assertNull(LibraryLogic.mediaStoreAudioItemId("/external/audio/media/-42"))
        assertNull(LibraryLogic.mediaStoreAudioItemId("/external/audio/media/42/extra"))
        assertNull(LibraryLogic.mediaStoreAudioItemId("/external/audio/albumart/42"))
    }

    @Test
    fun controllerMediaUrisAllowOnlyHttpsAndMediaStoreAudio() {
        assertTrue(LibraryLogic.isAllowedControllerMediaUri("https", "music.example", true, "/track.mp3"))
        assertTrue(LibraryLogic.isAllowedControllerMediaUri("HTTPS", "music.example", true, "/track.mp3"))
        assertTrue(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/audio/media/42"))
        assertTrue(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external_primary/audio/media/42"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/audio/media"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/audio/media/not-a-number"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/audio/media/42/extra"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/audio/media/0"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("http", "music.example", true, "/track.mp3"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("https", null, false, "/track.mp3"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "com.example.provider", false, "/external/audio/media/42"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/images/media/42"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, "/external/audio/albumart/42"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("content", "media", false, null))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("file", null, false, "/track.mp3"))
        assertFalse(LibraryLogic.isAllowedControllerMediaUri("android.resource", "com.auralis.music", false, "/raw/track"))
    }

    @Test
    fun visualizerBucketsCoverTheFullRangeAndStayInBounds() {
        assertEquals(0, LibraryLogic.visualizerBucket(0, 240, 24))
        assertEquals(23, LibraryLogic.visualizerBucket(239, 240, 24))
        assertEquals(12, LibraryLogic.visualizerBucket(120, 240, 24))
    }

    @Test
    fun visualizerBucketHandlesInvalidInputsAndClampsFrameIndex() {
        assertEquals(0, LibraryLogic.visualizerBucket(0, 0, 24))
        assertEquals(0, LibraryLogic.visualizerBucket(-3, 10, 24))
        assertEquals(23, LibraryLogic.visualizerBucket(10, 10, 24))
    }

    @Test
    fun secureStreamValidationAcceptsHttpsCaseInsensitivelyAndBoundsUrlLength() {
        assertTrue(LibraryLogic.isAllowedHttpsStream("https", "example.com", 1))
        assertTrue(LibraryLogic.isAllowedHttpsStream("HTTPS", "example.com", 2_048))
        assertFalse(LibraryLogic.isAllowedHttpsStream("http", "example.com", 100))
        assertFalse(LibraryLogic.isAllowedHttpsStream(null, "example.com", 100))
        assertFalse(LibraryLogic.isAllowedHttpsStream("https", null, 100))
        assertFalse(LibraryLogic.isAllowedHttpsStream("https", "", 100))
        assertFalse(LibraryLogic.isAllowedHttpsStream("https", "example.com", 0))
        assertFalse(LibraryLogic.isAllowedHttpsStream("https", "example.com", 2_049))
        assertTrue(LibraryLogic.isAllowedHttpsStream("https", "example.com", 100, 100))
    }

    @Test
    fun savedStreamMediaIdsAreStableNegativeAndNonZero() {
        val url = "https://example.com/audio.mp3"
        val first = LibraryLogic.streamMediaId(url)
        assertEquals(first, LibraryLogic.streamMediaId(url))
        assertEquals(true, first < 0L)
        assertEquals(true, LibraryLogic.streamMediaId("https://example.com/FB") != LibraryLogic.streamMediaId("https://example.com/Ea"))
        assertEquals(true, LibraryLogic.streamMediaId("") < 0L)
    }

    @Test
    fun recentTrackMovesToFrontAndIsDeduplicated() {
        assertEquals(listOf("c", "a", "b"), LibraryLogic.updatedRecentIds("c", listOf("a", "b", "c")))
    }

    @Test
    fun recentHistoryIsLimited() {
        assertEquals(listOf("new", "a", "b"), LibraryLogic.updatedRecentIds("new", listOf("a", "b", "c"), 3))
    }

    @Test
    fun recentHistoryRemovesPreexistingDuplicatesAndBlankIds() {
        assertEquals(
            listOf("new", "a", "b"),
            LibraryLogic.updatedRecentIds("new", listOf("a", "a", "", "b", "b"))
        )
    }

    @Test
    fun recentHistoryWithBlankCurrentIdStillCleansExistingEntries() {
        assertEquals(listOf("a", "b"), LibraryLogic.updatedRecentIds("", listOf("a", "a", "", "b")))
    }

    @Test
    fun recentHistoryWithZeroLimitIsEmpty() {
        assertEquals(emptyList<String>(), LibraryLogic.updatedRecentIds("new", listOf("a"), 0))
    }

    @Test
    fun boundedRecentIdParsingHonorsExplicitQueueLimits() {
        assertEquals(listOf("a", "b"), LibraryLogic.parseBoundedIdList("a,b,c", maximumItems = 2, maximumCharacters = 100))
        assertEquals(emptyList<String>(), LibraryLogic.parseBoundedIdList("a,b,c", maximumItems = 5, maximumCharacters = 1))
        assertEquals(listOf("a"), LibraryLogic.parseBoundedIdList("a,b,c", maximumItems = 5, maximumCharacters = 3))
        assertEquals(listOf("a", "b"), LibraryLogic.parseBoundedIdList("a,b,c", maximumItems = 5, maximumCharacters = 4))
        assertEquals(emptyList<String>(), LibraryLogic.parseBoundedIdList("a,b", maximumItems = 5, maximumCharacters = 0))
    }

    @Test
    fun truncatedSavedIdListNeverReturnsPartialFinalIdentifier() {
        assertEquals(listOf("track-1"), LibraryLogic.parseBoundedIdList(
            "track-1,track-2,track-3", maximumItems = 10, maximumCharacters = 15
        ))
        assertEquals(emptyList<String>(), LibraryLogic.parseBoundedIdList(
            "track-12345", maximumItems = 10, maximumCharacters = 5
        ))
        assertEquals(listOf("track-1"), LibraryLogic.parseBoundedIdList(
            "track-1,", maximumItems = 10, maximumCharacters = 8
        ))
    }

    @Test
    fun browserIdentifiersAndRequestBatchesAreBounded() {
        assertTrue(LibraryLogic.isSafeBrowserIdentifier("songs"))
        assertFalse(LibraryLogic.isSafeBrowserIdentifier(""))
        assertFalse(LibraryLogic.isSafeBrowserIdentifier("x".repeat(8_193)))
        assertEquals(0, LibraryLogic.safeBrowserRequestCount(-1))
        assertEquals(500, LibraryLogic.safeBrowserRequestCount(900))
        assertEquals(12, LibraryLogic.safeBrowserRequestCount(12))
    }

    @Test
    fun encodedBrowserIdsRequireExpectedPrefixAndStayWithinBounds() {
        assertEquals("YWJj", LibraryLogic.boundedEncodedPayload("playlist:YWJj", "playlist:", 8))
        assertEquals(null, LibraryLogic.boundedEncodedPayload("folder:YWJj", "playlist:", 8))
        assertEquals(null, LibraryLogic.boundedEncodedPayload("playlist:", "playlist:", 8))
        assertEquals(null, LibraryLogic.boundedEncodedPayload("playlist:123456789", "playlist:", 8))
    }

    @Test
    fun preferenceStringSetsAreBoundedAndRejectInvalidEntries() {
        assertEquals(setOf("a", "b"), LibraryLogic.boundedPreferenceStrings(setOf("b", "a", "", "x".repeat(513))))
        assertEquals(setOf("a"), LibraryLogic.boundedPreferenceStrings(setOf("b", "a"), maximumItems = 1))
        assertEquals(emptySet<String>(), LibraryLogic.boundedPreferenceStrings(setOf("a"), maximumItems = 0))
    }

    @Test
    fun recentIdPreferenceParsingIsBoundedAndFiltersBlankEntries() {
        assertEquals(listOf("1", "2", "3"), LibraryLogic.parseBoundedIdList("1,,2,3,"))
        assertEquals(listOf("1", "2"), LibraryLogic.parseBoundedIdList("1,2,3", maximumItems = 2))
        assertEquals(emptyList<String>(), LibraryLogic.parseBoundedIdList("1,2,3", maximumCharacters = 1))
        assertEquals(emptyList<String>(), LibraryLogic.parseBoundedIdList("1,2", maximumItems = 0))
    }

    @Test
    fun persistedQueueSnapshotKeepsCurrentTrackInsideBoundedWindow() {
        val queue = (0 until 8_000).map { "track-$it" }
        val (saved, index) = LibraryLogic.boundedQueueSnapshot(queue, 6_500, maximum = 5_000)
        assertEquals(5_000, saved.size)
        assertEquals("track-6500", saved[index])
        assertEquals("track-3000", saved.first())
        assertEquals("track-7999", saved.last())
        val (small, smallIndex) = LibraryLogic.boundedQueueSnapshot(listOf("a", "", "b"), 1)
        assertEquals(listOf("a", "b"), small)
        assertEquals(1, smallIndex)
        assertEquals(emptyList<String>(), LibraryLogic.boundedQueueSnapshot(queue, 0, 0).first)
    }

    @Test
    fun indexedQueueSnapshotMatchesListSnapshotWithoutMaterializingQueueIds() {
        val queue = (0 until 8_000).map { if (it % 997 == 0) "" else "track-$it" }
        val expected = LibraryLogic.boundedQueueSnapshot(queue, 6_500, maximum = 5_000)
        var reads = 0
        val actual = LibraryLogic.boundedQueueSnapshot(
            queueSize = queue.size,
            currentIndex = 6_500,
            maximum = 5_000,
            queueIdAt = { index -> reads++; queue[index] }
        )
        assertEquals(expected, actual)
        assertEquals("track-6500", actual.first[actual.second])
        assertEquals(queue.size - 1, actual.first.last().let { queue.indexOf(it) })
        assertEquals(queue.size * 2, reads)
    }

    @Test
    fun playlistMediaIdPayloadBoundSupportsMaximumLengthUnicodeNames() {
        val maximumLengthName = "界".repeat(80)
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(maximumLengthName.toByteArray(Charsets.UTF_8))
        assertEquals(320, encoded.length)
        assertEquals(
            encoded,
            LibraryLogic.boundedEncodedPayload(
                "playlist:$encoded",
                "playlist:",
                LibraryLogic.MAX_PLAYLIST_MEDIA_ID_PAYLOAD_LENGTH
            )
        )
    }

    @Test
    fun playbackResumeUsesSavedOccurrenceWhenCurrentTrackIsRepeated() {
        val queue = listOf("a", "b", "a", "c")
        assertEquals(2, LibraryLogic.restoredQueueIndex(queue, "a", 2))
        assertEquals(0, LibraryLogic.restoredQueueIndex(queue, "a", 1))
        assertEquals(3, LibraryLogic.restoredQueueIndex(queue, "c", 99))
        assertEquals(-1, LibraryLogic.restoredQueueIndex(emptyList(), "a", 0))
    }

    @Test
    fun playbackResumeQueuePreservesRepeatedTracksAndOrderWhileFilteringStaleIds() {
        assertEquals(
            listOf("b", "a", "b"),
            LibraryLogic.availableQueueIds(listOf("b", "missing", "a", "b", ""), setOf("a", "b", "c"))
        )
    }

    @Test
    fun playbackResumeQueueIsBoundedAndHandlesNonPositiveMaximum() {
        val requested = listOf("a", "b", "a", "c")
        val available = setOf("a", "b", "c")
        assertEquals(listOf("a", "b"), LibraryLogic.availableQueueIds(requested, available, 2))
        assertEquals(emptyList<String>(), LibraryLogic.availableQueueIds(requested, available, 0))
    }

    @Test
    fun orderedAvailableIdsPreservesOrderAndRemovesUnknownAndDuplicates() {
        assertEquals(
            listOf("b", "a"),
            LibraryLogic.orderedAvailableIds(listOf("b", "missing", "a", "b", ""), setOf("a", "b", "c"))
        )
    }

    @Test
    fun orderedAvailableIdsHonorsLimitAndEmptyLimit() {
        val requested = listOf("c", "b", "a")
        val available = setOf("a", "b", "c")
        assertEquals(listOf("c", "b"), LibraryLogic.orderedAvailableIds(requested, available, 2))
        assertEquals(emptyList<String>(), LibraryLogic.orderedAvailableIds(requested, available, 0))
    }

    @Test
    fun mostPlayedRankingSortsByCountAndBreaksTiesById() {
        assertEquals(
            listOf("track-b", "track-a", "track-c"),
            LibraryLogic.rankedMostPlayedIds(
                mapOf("track-a" to 4, "track-b" to 7, "track-c" to 4, "unplayed" to 0, "" to 9)
            )
        )
    }

    @Test
    fun mostPlayedRankingIgnoresNegativeAndZeroCounts() {
        assertEquals(listOf("track-a"), LibraryLogic.rankedMostPlayedIds(mapOf("track-a" to 1, "track-b" to 0, "track-c" to -1)))
    }

    @Test
    fun caseInsensitiveLabelOrderingRetainsCaseDistinctEntriesDeterministically() {
        assertEquals(
            listOf("ALBUM", "Album", "album", "Another"),
            LibraryLogic.sortedCaseInsensitiveLabels(listOf("album", "Another", "Album", "ALBUM", "album"))
        )
    }

    @Test
    fun browserPageBoundsClampsNegativeAndOversizedInputsSafely() {
        assertEquals(0 to 10, LibraryLogic.browserPageBounds(10, -1, 10))
        assertEquals(10 to 10, LibraryLogic.browserPageBounds(10, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(6 to 10, LibraryLogic.browserPageBounds(10, 1, 6))
        assertEquals(10 to 10, LibraryLogic.browserPageBounds(10, 2, 5))
        assertEquals(0 to 0, LibraryLogic.browserPageBounds(-5, 0, 10))
    }

    @Test
    fun browserPageBoundsCapsRequestedPageSize() {
        assertEquals(500 to 1_000, LibraryLogic.browserPageBounds(2_000, 1, 50_000))
    }

    @Test
    fun playlistQueueFollowsLibraryOrder() {
        assertEquals(listOf("track-1", "track-3"),
            LibraryLogic.playlistQueue(listOf("track-1", "track-2", "track-3"), setOf("track-3", "track-1")))
    }

    @Test
    fun playlistQueueIgnoresIdsNotInLibrary() {
        assertEquals(listOf("track-2"),
            LibraryLogic.playlistQueue(listOf("track-1", "track-2"), setOf("track-2", "missing")))
    }

    @Test
    fun selectedGroupQueuePreservesGroupOrderAndDropsMissingIds() {
        assertEquals(listOf("track-3", "track-1"),
            LibraryLogic.selectedQueue(
                listOf("track-1", "track-2", "track-3"),
                listOf("track-3", "missing", "track-1", "track-3")
            ))
    }

    @Test
    fun emptySelectedGroupProducesEmptyQueue() {
        assertEquals(emptyList<String>(), LibraryLogic.selectedQueue(listOf("a", "b"), emptyList()))
    }

    @Test
    fun emptyPlaylistProducesEmptyQueue() {
        assertEquals(emptyList<String>(), LibraryLogic.playlistQueue(listOf("a", "b"), emptySet()))
    }
    @Test
    fun boundsLyricsTextBeforeParsing() {
        val oversized = "a".repeat(LibraryLogic.MAX_LYRICS_CHARACTERS) + "[00:01]Late line"
        assertEquals(LibraryLogic.MAX_LYRICS_CHARACTERS, LibraryLogic.boundedLyricsText(oversized).length)
        assertEquals("short lyrics", LibraryLogic.boundedLyricsText("short lyrics"))
        assertEquals(emptyList<TimedLyricLine>(), LibraryLogic.parseTimedLyrics(oversized))
    }

    @Test
    fun boundedLyricsTextDoesNotSplitUnicodeSurrogatePairs() {
        val prefix = "a".repeat(LibraryLogic.MAX_LYRICS_CHARACTERS - 1)
        val oversized = prefix + "\uD83D\uDE00" + "tail"
        val bounded = LibraryLogic.boundedLyricsText(oversized)
        assertEquals(prefix, bounded)
        assertFalse(bounded.last().isHighSurrogate())
        assertFalse(bounded.last().isLowSurrogate())
    }

    @Test
    fun timedLyricsParsingCapsRenderedLineCount() {
        val oversizedLines = buildString {
            repeat(LibraryLogic.MAX_TIMED_LYRIC_LINES + 100) { index ->
                append("[00:01]Line ")
                append(index)
                append('\n')
            }
        }
        val parsed = LibraryLogic.parseTimedLyrics(oversizedLines)
        assertEquals(LibraryLogic.MAX_TIMED_LYRIC_LINES, parsed.size)
        assertEquals("Line 0", parsed.first().text)
        assertEquals("Line ${LibraryLogic.MAX_TIMED_LYRIC_LINES - 1}", parsed.last().text)
    }

    @Test
    fun parsesTimestampedLyricsAndSortsByTime() {
        assertEquals(
            listOf(TimedLyricLine(12_340L, "First"), TimedLyricLine(25_670L, "Second")),
            LibraryLogic.parseTimedLyrics("[00:25.67]Second\n[00:12.34]First")
        )
    }

    @Test
    fun supportsMultipleTimestampsOnOneLyricLine() {
        assertEquals(
            listOf(TimedLyricLine(1_000L, "Repeat"), TimedLyricLine(2_000L, "Repeat")),
            LibraryLogic.parseTimedLyrics("[00:01.00][00:02.00]Repeat")
        )
    }

    @Test
    fun ignoresMalformedLyricTimestampsWithOutOfRangeSeconds() {
        assertEquals(
            listOf(TimedLyricLine(12_000L, "Valid")),
            LibraryLogic.parseTimedLyrics("[00:99]Invalid\n[00:12]Valid")
        )
    }

    @Test
    fun ignoresPlainTextAndMetadataLinesInTimedLyricsParser() {
        assertEquals(emptyList<TimedLyricLine>(), LibraryLogic.parseTimedLyrics("Plain lyrics\n[ar:Artist]"))
    }

    @Test
    fun widgetTrackTitlesAreTrimmedBoundedAndUnicodeSafe() {
        assertEquals("Unknown track", LibraryLogic.boundedWidgetTrackTitle(null))
        assertEquals("Unknown track", LibraryLogic.boundedWidgetTrackTitle("   "))
        assertEquals("Track", LibraryLogic.boundedWidgetTrackTitle("  Track  "))
        assertEquals("AB", LibraryLogic.boundedWidgetTrackTitle("AB😀C", maximumCharacters = 3))
        assertEquals("Unknown track", LibraryLogic.boundedWidgetTrackTitle("😀title", maximumCharacters = 1))
        assertEquals("A", LibraryLogic.boundedWidgetTrackTitle("A very long title", maximumCharacters = 1))
        assertEquals("Unknown track", LibraryLogic.boundedWidgetTrackTitle("Title", maximumCharacters = 0))
    }

    @Test
    fun trackMetadataOverridesAreTrimmedBoundedAndUnicodeSafe() {
        assertEquals("Fallback", LibraryLogic.boundedTrackMetadata("  ", "Fallback", 20))
        assertEquals("Title", LibraryLogic.boundedTrackMetadata(" Title ", "Fallback", 20))
        assertEquals("AB", LibraryLogic.boundedTrackMetadata("AB😀C", "Fallback", 3))
        assertEquals("Unknown", LibraryLogic.boundedTrackMetadata("😀Title", "", 1))
        assertEquals("Fall", LibraryLogic.boundedTrackMetadata(null, "Fallback", 4))
        assertThrows(IllegalArgumentException::class.java) {
            LibraryLogic.boundedTrackMetadata("Title", "Fallback", 0)
        }
    }

    @Test
    fun removingUpcomingQueueItemKeepsCurrentAndOtherItems() {
        assertEquals(listOf("a", "b", "d"),
            LibraryLogic.removeUpcomingQueueItem(listOf("a", "b", "c", "d"), 2, 1))
    }

    @Test
    fun cannotRemoveCurrentOrEarlierQueueItem() {
        val queue = listOf("a", "b", "c")
        assertEquals(queue, LibraryLogic.removeUpcomingQueueItem(queue, 1, 1))
        assertEquals(queue, LibraryLogic.removeUpcomingQueueItem(queue, 0, 1))
    }

    @Test
    fun outOfRangeQueueRemovalIsIgnored() {
        val queue = listOf("a", "b")
        assertEquals(queue, LibraryLogic.removeUpcomingQueueItem(queue, 5, 0))
    }

    @Test
    fun blankRecentTrackDoesNotChangeHistory() {
        assertEquals(listOf("a", "b"), LibraryLogic.updatedRecentIds(" ", listOf("a", "b")))
    }

    @Test
    fun zeroRecentLimitReturnsEmptyHistory() {
        assertEquals(emptyList<String>(), LibraryLogic.updatedRecentIds("new", listOf("a", "b"), 0))
    }

    @Test
    fun folderPathsMustFitTheEncodedMediaBrowserIdentifierLimit() {
        assertTrue(LibraryLogic.isSafeFolderPath("Music/Albums/"))
        assertTrue(LibraryLogic.isSafeFolderPath("x".repeat(6_138)))
        assertFalse(LibraryLogic.isSafeFolderPath("x".repeat(6_139)))
        assertFalse(LibraryLogic.isSafeFolderPath("音".repeat(2_047)))
        assertFalse(LibraryLogic.isSafeFolderPath(""))
        assertFalse(LibraryLogic.isSafeFolderPath("Music/", maximumUtf8Bytes = 0))
    }

    @Test
    fun folderPathsAreDistinctSortedAndBounded() {
        assertEquals(
            listOf("Music/A/", "Music/B/"),
            LibraryLogic.boundedFolderPaths(listOf("Music/B/", "Music/A/", "Music/A/", "", "x".repeat(8_193)))
        )
        assertEquals(emptyList<String>(), LibraryLogic.boundedFolderPaths(listOf("Music/"), maximumItems = 0))
        assertEquals(
            listOf("A/", "a/", "B/"),
            LibraryLogic.boundedFolderPaths(listOf("B/", "a/", "A/", "C/"), maximumItems = 3)
        )
    }

    @Test
    fun preferenceStringsRetainOnlyTheEarliestBoundedEntries() {
        val values = (0 until 10_000).map { "item-%05d".format(9_999 - it) }.toSet()
        assertEquals((0 until 200).map { "item-%05d".format(it) }.toSet(),
            LibraryLogic.boundedPreferenceStrings(values, maximumItems = 200))
        assertEquals(emptySet<String>(), LibraryLogic.boundedPreferenceStrings(values, maximumItems = 0))
    }

    @Test
    fun playlistNamesBoundIntermediateCollectionAndChooseStableCaseVariant() {
        val values = (0 until 1_000).map { "Playlist %04d".format(it) }.toMutableSet()
        values += setOf("alpha", "Alpha", " ALPHA ")
        val result = LibraryLogic.boundedPlaylistNames(values, maximumItems = 10)
        assertEquals(10, result.size)
        assertEquals("ALPHA", result.first())
        assertEquals((0 until 9).map { "Playlist %04d".format(it) }, result.drop(1))
    }

    @Test
    fun canonicalPlaylistLookupUsesNormalizedCaseInsensitiveNames() {
        val names = setOf("  Road Trip  ", "road trip", "Focus", " ")
        assertEquals("Focus", LibraryLogic.canonicalPlaylistName("focus", names))
        assertEquals("Road Trip", LibraryLogic.canonicalPlaylistName("ROAD TRIP", names))
        assertEquals(null, LibraryLogic.canonicalPlaylistName("Missing", names))
        assertEquals(null, LibraryLogic.canonicalPlaylistName(" ", names))
        assertEquals(null, LibraryLogic.canonicalPlaylistName("x".repeat(81), names))
    }

    @Test
    fun playlistCreationValidationRejectsBlankDuplicateOversizedAndFullLibrary() {
        assertTrue(LibraryLogic.canCreatePlaylist(" Road Trip ", setOf("Focus")))
        assertFalse(LibraryLogic.canCreatePlaylist("   ", emptySet()))
        assertFalse(LibraryLogic.canCreatePlaylist("road trip", setOf("Road Trip")))
        assertFalse(LibraryLogic.canCreatePlaylist("x".repeat(33), emptySet()))
        assertFalse(LibraryLogic.canCreatePlaylist("New", setOf("A", "B"), maximumItems = 2))
        assertFalse(LibraryLogic.canCreatePlaylist("New", emptySet(), maximumItems = 0))
    }

    @Test
    fun playlistRenameValidationRejectsNoOpsAndCaseInsensitiveDuplicates() {
        val names = setOf("Road Trip", "Focus")
        assertTrue(LibraryLogic.canRenamePlaylist("Road Trip", " ROAD TRIP ", names))
        assertTrue(LibraryLogic.canRenamePlaylist("Road Trip", "Evening Mix", names))
        assertFalse(LibraryLogic.canRenamePlaylist("Road Trip", "Road Trip", names))
        assertFalse(LibraryLogic.canRenamePlaylist("Road Trip", " focus ", names))
        assertFalse(LibraryLogic.canRenamePlaylist("Missing", "New Name", names))
        assertFalse(LibraryLogic.canRenamePlaylist("Road Trip", "x".repeat(33), names))
        assertFalse(LibraryLogic.canRenamePlaylist("Road Trip", "  ", names))
    }

    @Test
    fun playlistNamesAreTrimmedDeduplicatedAndBounded() {
        assertEquals(
            listOf("Alpha", "Beta"),
            LibraryLogic.boundedPlaylistNames(setOf(" Alpha ", "alpha", "Beta", "", "x".repeat(81)))
        )
        assertEquals(emptyList<String>(), LibraryLogic.boundedPlaylistNames(setOf("A"), maximumItems = 0))
    }

    @Test
    fun playbackResumePositionNeverRestoresAnEndedOrNegativePosition() {
        assertEquals(0L, LibraryLogic.playbackResumePositionMs(245_000L, playbackEnded = true))
        assertEquals(0L, LibraryLogic.playbackResumePositionMs(0L, playbackEnded = false))
        assertEquals(0L, LibraryLogic.playbackResumePositionMs(-1L, playbackEnded = false))
        assertEquals(245_000L, LibraryLogic.playbackResumePositionMs(245_000L, playbackEnded = false))
    }

    @Test
    fun recentTrackIsMovedToFrontOnlyOnce() {
        assertEquals(listOf("b", "a", "c"), LibraryLogic.updatedRecentIds("b", listOf("a", "b", "c", "b")))
    }

    @Test
    fun missingAdaptivePaletteResetsToDefaultAuralisTheme() {
        assertEquals(
            LibraryLogic.DEFAULT_ADAPTIVE_THEME,
            LibraryLogic.normalizeAdaptiveTheme(null, null, null, null, null)
        )
    }

    @Test
    fun adaptiveThemeClampsVeryBrightAndVeryDarkColorsForContrastReadability() {
        val darkSurfaceRgb = 0xFF151929.toInt()
        val buttonGlyphRgb = 0xFF080B14.toInt()
        val whiteTextRgb = 0xFFF3F6FC.toInt()

        val sampleInputs = listOf(
            // Pure white artwork
            LibraryLogic.normalizeAdaptiveTheme(0xFFFFFFFF.toInt(), null, 0xFFFAFAFA.toInt(), null, null),
            // Pure black artwork
            LibraryLogic.normalizeAdaptiveTheme(0xFF000000.toInt(), null, 0xFF050505.toInt(), 0xFF020202.toInt(), null),
            // Neon yellow / bright cover
            LibraryLogic.normalizeAdaptiveTheme(0xFFFFFF00.toInt(), 0xFFFFFF99.toInt(), 0xFFEEDD00.toInt(), 0xFF665500.toInt(), null),
            // Deep crimson + indigo cover
            LibraryLogic.normalizeAdaptiveTheme(0xFF7A0010.toInt(), null, 0xFF140822.toInt(), 0xFF1F1654.toInt(), 0xFF423A5C.toInt())
        )

        sampleInputs.forEach { theme ->
            assertTrue(
                "Primary accent must remain readable on dark glass surfaces",
                LibraryLogic.contrastRatio(theme.primaryAccentRgb, darkSurfaceRgb) >= 4.5
            )
            assertTrue(
                "Dark play glyph must remain readable on primary accent gradient",
                LibraryLogic.contrastRatio(buttonGlyphRgb, theme.primaryAccentRgb) >= 4.5
            )
            assertTrue(
                "Secondary accent must remain readable on dark glass surfaces",
                LibraryLogic.contrastRatio(theme.secondaryAccentRgb, darkSurfaceRgb) >= 4.5
            )
            assertTrue(
                "Light text must remain readable over atmospheric background tint",
                LibraryLogic.contrastRatio(whiteTextRgb, theme.backgroundTintRgb) >= 10.0
            )
            assertTrue(
                "Primary and secondary accents should remain visually distinct",
                theme.primaryAccentRgb != theme.secondaryAccentRgb
            )
        }
    }

}
