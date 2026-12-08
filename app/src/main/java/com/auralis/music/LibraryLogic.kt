package com.auralis.music

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal data class TimedLyricLine(val timestampMs: Long, val text: String)

internal data class AdaptiveThemeRgb(
    val primaryAccentRgb: Int,
    val secondaryAccentRgb: Int,
    val backgroundTintRgb: Int
)

internal object LibraryLogic {
    const val MAX_LYRICS_CHARACTERS = 262_144
    const val MAX_TIMED_LYRIC_LINES = 5_000
    const val MAX_PLAYLIST_MEDIA_ID_PAYLOAD_LENGTH = 320
    const val MAX_SAVED_PLAYLISTS = 100
    const val MIN_PLAYBACK_SPEED = 0.75f
    const val MAX_PLAYBACK_SPEED = 2f
    const val DEFAULT_PRIMARY_ACCENT_RGB = 0xFF8DEBFF.toInt()
    const val DEFAULT_SECONDARY_ACCENT_RGB = 0xFF8C65FF.toInt()
    const val DEFAULT_BACKGROUND_TINT_RGB = 0xFF17152A.toInt()
    val DEFAULT_ADAPTIVE_THEME = AdaptiveThemeRgb(
        primaryAccentRgb = DEFAULT_PRIMARY_ACCENT_RGB,
        secondaryAccentRgb = DEFAULT_SECONDARY_ACCENT_RGB,
        backgroundTintRgb = DEFAULT_BACKGROUND_TINT_RGB
    )

    fun normalizedTabOrder(requested: List<String>, available: List<String>): List<String> {
        val allowed = available.toSet()
        val ordered = requested.filter { it in allowed }.distinct()
        return ordered + available.filterNot { it in ordered }
    }

    fun normalizedHomeCardOrder(requested: List<String>): List<String> =
        normalizedTabOrder(requested, listOf("artwork", "recent"))

    fun canCreatePlaylist(
        rawName: String,
        storedNames: Set<String>,
        maximumItems: Int = MAX_SAVED_PLAYLISTS,
        maximumNameLength: Int = 32
    ): Boolean {
        val name = rawName.trim()
        return maximumItems > 0 && storedNames.size < maximumItems &&
            name.isNotBlank() && name.length <= maximumNameLength &&
            storedNames.none { it.equals(name, ignoreCase = true) }
    }

    fun canRenamePlaylist(
        oldName: String,
        rawNewName: String,
        storedNames: Set<String>,
        maximumNameLength: Int = 32
    ): Boolean {
        val newName = rawNewName.trim()
        return oldName in storedNames && newName.isNotBlank() &&
            newName.length <= maximumNameLength && newName != oldName &&
            storedNames.none { it != oldName && it.equals(newName, ignoreCase = true) }
    }

    fun shouldReleaseArtworkGrant(
        previousUri: String?,
        replacementUri: String,
        otherReferencedUris: Iterable<String>
    ): Boolean {
        if (previousUri.isNullOrBlank() || previousUri == replacementUri) return false
        return otherReferencedUris.none { it == previousUri }
    }

    fun boundedLyricsText(raw: String): String {
        if (raw.length <= MAX_LYRICS_CHARACTERS) return raw
        var end = MAX_LYRICS_CHARACTERS
        // Avoid cutting a UTF-16 surrogate pair in half at the truncation boundary.
        if (end > 0 && raw[end - 1].isHighSurrogate() && raw[end].isLowSurrogate()) end--
        return raw.substring(0, end)
    }

    fun boundedWidgetTrackTitle(raw: String?, maximumCharacters: Int = 160): String {
        val title = raw?.trim().orEmpty().ifBlank { "Unknown track" }
        if (maximumCharacters <= 0) return "Unknown track"
        if (title.length <= maximumCharacters) return title
        var end = maximumCharacters
        // Keep a supplementary Unicode character intact at the truncation boundary.
        if (title[end - 1].isHighSurrogate() && title[end].isLowSurrogate()) end--
        return title.substring(0, end).trimEnd().ifBlank { "Unknown track" }
    }

    fun boundedTrackMetadata(raw: String?, fallback: String, maximumCharacters: Int): String {
        require(maximumCharacters > 0) { "Metadata character limit must be positive." }
        val value = raw?.trim().orEmpty().ifBlank { fallback.trim().ifBlank { "Unknown" } }
        if (value.length <= maximumCharacters) return value
        var end = maximumCharacters
        if (value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end--
        return value.substring(0, end).trimEnd().ifBlank { "Unknown" }
    }

    fun boundedSavedStreams(streams: Set<String>, maximum: Int = 200): Set<String> {
        if (maximum <= 0) return emptySet()
        // Keep the lexicographically earliest saved streams without sorting/materializing
        // a second collection proportional to an unexpectedly large preference set.
        val bounded = java.util.TreeSet<String>()
        for (stream in streams) {
            bounded.add(stream)
            if (bounded.size > maximum) bounded.pollLast()
        }
        return bounded.toSet()
    }


    fun readLimitedBytes(input: InputStream, maximumBytes: Int): ByteArray {
        require(maximumBytes >= 0) { "Maximum byte count cannot be negative." }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                // Defend against unusual streams that report no progress on bulk reads.
                val single = input.read()
                if (single < 0) break
                require(total < maximumBytes) { "Input exceeds the $maximumBytes-byte limit." }
                output.write(single)
                total++
            } else {
                require(count <= maximumBytes - total) { "Input exceeds the $maximumBytes-byte limit." }
                output.write(buffer, 0, count)
                total += count
            }
        }
        return output.toByteArray()
    }

    fun completePcmFrameCount(byteCount: Int, bytesPerFrame: Int): Int =
        if (byteCount <= 0 || bytesPerFrame <= 0) 0 else byteCount / bytesPerFrame

    fun remainingSleepTimerMillis(deadlineMs: Long, nowMs: Long, maximumMinutes: Int = 180): Long {
        if (deadlineMs <= 0L || nowMs < 0L || deadlineMs <= nowMs || maximumMinutes <= 0) return 0L
        val maximumMs = maximumMinutes.toLong() * 60_000L
        return (deadlineMs - nowMs).coerceAtMost(maximumMs)
    }

    fun finitePcmSample(value: Float): Float = if (value.isFinite()) value else 0f

    fun finiteClamped(value: Float, minimum: Float, maximum: Float, fallback: Float): Float =
        (if (value.isFinite()) value else fallback).coerceIn(minimum, maximum)

    fun boundedPlaybackSpeed(value: Float): Float =
        finiteClamped(value, MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED, 1f)

    fun playbackResumePositionMs(savedPositionMs: Long, playbackEnded: Boolean): Long =
        if (playbackEnded) 0L else savedPositionMs.coerceAtLeast(0L)

    fun albumCollectionId(albumId: Long, album: String?, artist: String?): String {
        if (albumId > 0L) return "album:id:$albumId"
        val normalizedAlbum = album?.takeIf(String::isNotBlank) ?: "Unknown album"
        val normalizedArtist = artist?.takeIf(String::isNotBlank) ?: "Unknown artist"
        val identity = "$normalizedArtist\u0000$normalizedAlbum".toByteArray(Charsets.UTF_8)
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(identity)
        return "album:key:$encoded"
    }

    fun matchesLibraryQuery(
        query: String,
        title: String?,
        artist: String?,
        album: String?,
        folder: String? = null,
        genre: String? = null
    ): Boolean {
        val normalized = query.trim()
        if (normalized.isEmpty() || normalized.length > 256) return false
        return listOfNotNull(title, artist, album, folder, genre)
            .any { it.contains(normalized, ignoreCase = true) }
    }

    fun isSafeBrowserIdentifier(value: String, maximumLength: Int = 8_192): Boolean =
        value.isNotBlank() && maximumLength > 0 && value.length <= maximumLength

    fun safeBrowserRequestCount(requested: Int, maximum: Int = 500): Int =
        requested.coerceIn(0, maximum.coerceAtLeast(0))

    fun isAllowedControllerMediaUri(
        scheme: String?,
        authority: String?,
        hasHost: Boolean,
        path: String?
    ): Boolean = when {
        scheme.equals("https", ignoreCase = true) -> hasHost
        scheme.equals("content", ignoreCase = true) ->
            // Only concrete MediaStore audio-item URIs are accepted, not collection URIs.
            authority.equals("media", ignoreCase = true) && mediaStoreAudioItemId(path) != null
        else -> false
    }

    fun mediaStoreAudioItemId(path: String?): String? {
        val segments = path.orEmpty().split('/').filter(String::isNotEmpty)
        if (segments.size != 4 || segments[1] != "audio" || segments[2] != "media") return null
        return segments[3].toLongOrNull()?.takeIf { it > 0L }?.toString()
    }

    fun safeBrowserPageSize(requested: Int, maximum: Int = 500): Int =
        requested.coerceIn(1, maximum.coerceAtLeast(1))

    fun browserPageBounds(totalItems: Int, page: Int, requestedPageSize: Int, maximumPageSize: Int = 500): Pair<Int, Int> {
        val total = totalItems.coerceAtLeast(0)
        val size = safeBrowserPageSize(requestedPageSize, maximumPageSize)
        val start = (page.toLong().coerceAtLeast(0L) * size.toLong()).coerceAtMost(total.toLong()).toInt()
        val end = (start.toLong() + size.toLong()).coerceAtMost(total.toLong()).toInt()
        return start to end
    }

    fun visualizerBucket(frameIndex: Int, frameCount: Int, bandCount: Int = ParametricEqAudioProcessor.VISUALIZER_BANDS): Int {
        if (frameCount <= 0 || bandCount <= 0) return 0
        if (frameIndex >= frameCount) return bandCount - 1
        return (frameIndex.coerceAtLeast(0).toLong() * bandCount / frameCount).toInt()
    }

    fun isAllowedHttpsStream(scheme: String?, host: String?, urlLength: Int, maximumUrlLength: Int = 2_048): Boolean =
        scheme.equals("https", ignoreCase = true) &&
            !host.isNullOrBlank() &&
            urlLength in 1..maximumUrlLength

    fun streamMediaId(url: String): Long {
        // 64-bit FNV-1a avoids the frequent collisions of String.hashCode() for saved streams.
        var hash = -3750763034362895579L
        for (byte in url.toByteArray(Charsets.UTF_8)) {
            hash = (hash xor (byte.toLong() and 0xFFL)) * 1099511628211L
        }
        return -((hash and Long.MAX_VALUE).coerceAtLeast(1L))
    }

    fun parseTimedLyrics(raw: String): List<TimedLyricLine> {
        val boundedRaw = boundedLyricsText(raw)
        val timestamp = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")
        return boundedRaw.lineSequence().take(MAX_TIMED_LYRIC_LINES).flatMap { line ->
            val matches = timestamp.findAll(line).toList()
            if (matches.isEmpty()) emptySequence()
            else {
                val text = line.replace(timestamp, "").trim()
                matches.asSequence().mapNotNull { match ->
                    val minutes = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                    val seconds = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                    // LRC timestamps require a valid seconds field; ignore malformed stamps.
                    if (seconds !in 0L..59L) return@mapNotNull null
                    val fraction = match.groupValues[3]
                    val millis = when (fraction.length) {
                        1 -> fraction.toLong() * 100L
                        2 -> fraction.toLong() * 10L
                        3 -> fraction.toLong()
                        else -> 0L
                    }
                    TimedLyricLine((minutes * 60L + seconds) * 1000L + millis, text)
                }
            }
        }.sortedBy { it.timestampMs }.toList()
    }

    fun updatedRecentIds(currentId: String, previousIds: List<String>, limit: Int = 30): List<String> {
        if (limit <= 0) return emptyList()
        val orderedIds = if (currentId.isBlank()) previousIds else listOf(currentId) + previousIds
        return orderedIds.asSequence()
            .filter(String::isNotBlank)
            .distinct()
            .take(limit)
            .toList()
    }

    fun boundedEncodedPayload(mediaId: String, prefix: String, maximumPayloadLength: Int): String? {
        if (prefix.isEmpty() || maximumPayloadLength < 0 || !mediaId.startsWith(prefix)) return null
        val payload = mediaId.removePrefix(prefix)
        return payload.takeIf { it.isNotEmpty() && it.length <= maximumPayloadLength }
    }

    fun boundedPreferenceStrings(values: Set<String>, maximumItems: Int = 10_000, maximumItemLength: Int = 512): Set<String> {
        if (maximumItems <= 0 || maximumItemLength <= 0) return emptySet()
        // Retain only the lexicographically earliest valid entries while iterating;
        // do not sort/materialize a second collection proportional to corrupt preferences.
        val bounded = java.util.TreeSet<String>()
        for (value in values) {
            if (value.isBlank() || value.length > maximumItemLength) continue
            bounded.add(value)
            if (bounded.size > maximumItems) bounded.pollLast()
        }
        return bounded.toSet()
    }

    fun isSafeFolderPath(path: String, maximumUtf8Bytes: Int = 6_138): Boolean =
        path.isNotBlank() && maximumUtf8Bytes > 0 && path.toByteArray(Charsets.UTF_8).size <= maximumUtf8Bytes

    fun sortedCaseInsensitiveLabels(values: Iterable<String>): List<String> =
        values.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER.thenBy { it })

    fun boundedFolderPaths(paths: Iterable<String>, maximumItems: Int = 10_000, maximumPathLength: Int = 8_192): List<String> {
        if (maximumItems <= 0 || maximumPathLength <= 0) return emptyList()
        val comparator = String.CASE_INSENSITIVE_ORDER.thenBy { it }
        val bounded = java.util.TreeSet(comparator)
        for (path in paths) {
            if (path.isBlank() || path.length > maximumPathLength) continue
            bounded.add(path)
            // Keep only the lexicographically earliest entries while iterating. This
            // bounds temporary collection memory even when MediaStore returns many folders.
            if (bounded.size > maximumItems) bounded.pollLast()
        }
        return bounded.toList()
    }

    fun canonicalPlaylistName(requestedName: String, storedNames: Set<String>, maximumItems: Int = 500): String? {
        if (requestedName.isBlank() || requestedName.length > 80) return null
        return boundedPlaylistNames(storedNames, maximumItems = maximumItems).firstOrNull { it.equals(requestedName, ignoreCase = true) }
    }

    fun boundedPlaylistNames(values: Set<String>, maximumItems: Int = 100, maximumNameLength: Int = 80): List<String> {
        if (maximumItems <= 0 || maximumNameLength <= 0) return emptyList()
        // The lowercase key gives case-insensitive uniqueness. Keep the smallest
        // spelling deterministically and cap the map during iteration.
        val bounded = java.util.TreeMap<String, String>()
        for (rawName in values) {
            val name = rawName.trim()
            if (name.isBlank() || name.length > maximumNameLength) continue
            val key = name.lowercase()
            val existing = bounded[key]
            if (existing == null || name < existing) bounded[key] = name
            if (bounded.size > maximumItems) bounded.pollLastEntry()
        }
        return bounded.values.toList()
    }

    fun parseBoundedIdList(encoded: String, maximumItems: Int = 500, maximumCharacters: Int = 32_768): List<String> {
        if (maximumItems <= 0 || maximumCharacters <= 0 || encoded.isEmpty()) return emptyList()
        val truncated = encoded.length > maximumCharacters
        val bounded = encoded.take(maximumCharacters)
        // Do not interpret a partial final identifier as a complete saved ID.
        val complete = if (truncated) bounded.substringBeforeLast(',', missingDelimiterValue = "") else bounded
        return complete.split(',')
            .asSequence()
            .filter(String::isNotBlank)
            .take(maximumItems)
            .toList()
    }

    fun boundedQueueSnapshot(
        queueIds: List<String>,
        currentIndex: Int,
        maximum: Int = 5_000
    ): Pair<List<String>, Int> = boundedQueueSnapshot(queueIds.size, currentIndex, maximum, queueIds::get)

    /**
     * Creates a bounded persisted queue without first materializing every player item ID.
     * Two indexed passes locate the active occurrence and collect the bounded window;
     * temporary memory remains proportional to [maximum].
     */
    fun boundedQueueSnapshot(
        queueSize: Int,
        currentIndex: Int,
        maximum: Int = 5_000,
        queueIdAt: (Int) -> String
    ): Pair<List<String>, Int> {
        if (maximum <= 0 || queueSize <= 0) return emptyList<String>() to 0
        var validCount = 0
        var activeValidPosition = -1
        var firstAtOrAfterCurrentPosition = -1
        var lastValidPosition = -1
        for (index in 0 until queueSize) {
            if (queueIdAt(index).isBlank()) continue
            if (index == currentIndex) activeValidPosition = validCount
            if (firstAtOrAfterCurrentPosition < 0 && index >= currentIndex) {
                firstAtOrAfterCurrentPosition = validCount
            }
            lastValidPosition = validCount
            validCount++
        }
        if (validCount == 0) return emptyList<String>() to 0
        if (activeValidPosition < 0) {
            activeValidPosition = firstAtOrAfterCurrentPosition.takeIf { it >= 0 } ?: lastValidPosition
        }
        val before = (maximum / 4).coerceAtMost(activeValidPosition)
        val start = activeValidPosition - before
        val end = (start + maximum).coerceAtMost(validCount)
        val windowStart = (end - maximum).coerceAtLeast(0)
        val saved = ArrayList<String>((end - windowStart).coerceAtMost(maximum))
        var validPosition = 0
        for (index in 0 until queueSize) {
            val id = queueIdAt(index)
            if (id.isBlank()) continue
            if (validPosition in windowStart until end) saved += id
            validPosition++
        }
        return saved to (activeValidPosition - windowStart)
    }

    fun restoredQueueIndex(queueIds: List<String>, currentId: String?, savedIndex: Int): Int {
        if (queueIds.isEmpty()) return -1
        if (savedIndex in queueIds.indices && queueIds[savedIndex] == currentId) return savedIndex
        val matchingIndex = queueIds.indexOfFirst { it == currentId }
        return if (matchingIndex >= 0) matchingIndex else savedIndex.coerceIn(0, queueIds.lastIndex)
    }

    fun availableQueueIds(requestedIds: List<String>, availableIds: Set<String>, maximum: Int = 5_000): List<String> =
        if (maximum <= 0) emptyList() else requestedIds.asSequence()
            .filter { it.isNotBlank() && it in availableIds }
            .take(maximum)
            .toList()

    fun orderedAvailableIds(requestedIds: List<String>, availableIds: Set<String>, limit: Int = Int.MAX_VALUE): List<String> {
        if (limit <= 0) return emptyList()
        return requestedIds.asSequence()
            .filter { it.isNotBlank() && it in availableIds }
            .distinct()
            .take(limit)
            .toList()
    }

    fun playlistQueue(libraryIds: List<String>, playlistIds: Set<String>): List<String> =
        libraryIds.filter { it in playlistIds }

    fun rankedMostPlayedIds(playCounts: Map<String, Int>): List<String> =
        playCounts.entries.asSequence()
            .filter { it.key.isNotBlank() && it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }
            .toList()

    fun selectedQueue(libraryIds: List<String>, selectedIds: List<String>): List<String> {
        val availableIds = libraryIds.toSet()
        return selectedIds.distinct().filter { it in availableIds }
    }

    fun removeUpcomingQueueItem(queueIds: List<String>, removeIndex: Int, currentIndex: Int): List<String> {
        if (removeIndex !in queueIds.indices || removeIndex <= currentIndex) return queueIds
        return queueIds.filterIndexed { index, _ -> index != removeIndex }
    }

    fun relativeLuminance(rgb: Int): Double {
        fun linearize(channel: Int): Double {
            val srgb = channel / 255.0
            return if (srgb <= 0.04045) srgb / 12.92 else Math.pow((srgb + 0.055) / 1.055, 2.4)
        }
        val r = linearize((rgb ushr 16) and 0xFF)
        val g = linearize((rgb ushr 8) and 0xFF)
        val b = linearize(rgb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(foregroundRgb: Int, backgroundRgb: Int): Double {
        val lumA = relativeLuminance(foregroundRgb)
        val lumB = relativeLuminance(backgroundRgb)
        val lighter = maxOf(lumA, lumB)
        val darker = minOf(lumA, lumB)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun rgbToHsl(rgb: Int): FloatArray {
        val r = ((rgb ushr 16) and 0xFF) / 255f
        val g = ((rgb ushr 8) and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val l = (max + min) / 2f
        val d = max - min
        if (d == 0f) return floatArrayOf(0f, 0f, l)
        val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
        val h = when (max) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f)) * 60f
            g -> ((b - r) / d + 2f) * 60f
            else -> ((r - g) / d + 4f) * 60f
        }
        return floatArrayOf((h % 360f + 360f) % 360f, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    fun hslToRgb(hue: Float, saturation: Float, lightness: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val l = lightness.coerceIn(0f, 1f)
        val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (rp, gp, bp) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rp + m) * 255f).toInt().coerceIn(0, 255)
        val g = ((gp + m) * 255f).toInt().coerceIn(0, 255)
        val b = ((bp + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun clampForegroundAccent(
        rawRgb: Int,
        hueOffset: Float = 0f,
        minLum: Double = 0.40,
        maxLum: Double = 0.78
    ): Int {
        val hsl = rgbToHsl(rawRgb)
        val monochrome = hsl[1] < 0.10f
        val hue = if (monochrome) (212f + hueOffset) % 360f else (hsl[0] + hueOffset + 360f) % 360f
        val sat = if (monochrome) 0.16f else hsl[1].coerceIn(0.45f, 0.86f)
        var lightness = hsl[2].coerceIn(0.58f, 0.74f)
        var candidate = hslToRgb(hue, sat, lightness)
        repeat(16) {
            val lum = relativeLuminance(candidate)
            if (lum < minLum && lightness < 0.90f) {
                lightness = (lightness + 0.03f).coerceAtMost(0.90f)
                candidate = hslToRgb(hue, sat, lightness)
            } else if (lum > maxLum && lightness > 0.40f) {
                lightness = (lightness - 0.03f).coerceAtLeast(0.40f)
                candidate = hslToRgb(hue, sat, lightness)
            } else {
                return candidate
            }
        }
        return candidate
    }

    private fun clampBackgroundTint(rawRgb: Int): Int {
        val hsl = rgbToHsl(rawRgb)
        val monochrome = hsl[1] < 0.10f
        val hue = if (monochrome) 225f else hsl[0]
        val sat = if (monochrome) 0.18f else hsl[1].coerceIn(0.22f, 0.50f)
        var lightness = hsl[2].coerceIn(0.09f, 0.16f)
        var candidate = hslToRgb(hue, sat, lightness)
        repeat(8) {
            if (relativeLuminance(candidate) > 0.032 && lightness > 0.06f) {
                lightness = (lightness - 0.015f).coerceAtLeast(0.06f)
                candidate = hslToRgb(hue, sat, lightness)
            } else {
                return candidate
            }
        }
        return candidate
    }

    fun normalizeAdaptiveTheme(
        vibrantRgb: Int?,
        lightVibrantRgb: Int?,
        dominantRgb: Int?,
        darkVibrantRgb: Int?,
        mutedRgb: Int?
    ): AdaptiveThemeRgb {
        val primarySource = vibrantRgb ?: lightVibrantRgb ?: dominantRgb ?: darkVibrantRgb ?: mutedRgb
            ?: return DEFAULT_ADAPTIVE_THEME
        val backgroundSource = darkVibrantRgb ?: dominantRgb ?: mutedRgb ?: primarySource
        val secondarySource = listOfNotNull(darkVibrantRgb, mutedRgb, lightVibrantRgb, dominantRgb, vibrantRgb)
            .firstOrNull { candidate ->
                val primaryHue = rgbToHsl(primarySource)[0]
                val candidateHue = rgbToHsl(candidate)[0]
                val delta = kotlin.math.abs(primaryHue - candidateHue)
                val circularDelta = minOf(delta, 360f - delta)
                circularDelta >= 22f
            }

        val primaryAccent = clampForegroundAccent(primarySource)
        val secondaryAccent = if (secondarySource != null) {
            clampForegroundAccent(secondarySource, minLum = 0.36, maxLum = 0.74)
        } else {
            clampForegroundAccent(primarySource, hueOffset = 38f, minLum = 0.36, maxLum = 0.74)
        }
        val backgroundTint = clampBackgroundTint(backgroundSource)
        return AdaptiveThemeRgb(
            primaryAccentRgb = primaryAccent,
            secondaryAccentRgb = secondaryAccent,
            backgroundTintRgb = backgroundTint
        )
    }
}
