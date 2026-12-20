package com.auralis.music.data.library

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface AudioLibraryRepository {
    suspend fun loadAudioTracks(): Result<List<AudioTrack>>
}

class MediaStoreAudioRepository(
    context: Context
) : AudioLibraryRepository {
    private val contentResolver: ContentResolver = context.applicationContext.contentResolver

    override suspend fun loadAudioTracks(): Result<List<AudioTrack>> = withContext(Dispatchers.IO) {
        try {
            val tracks = mutableListOf<AudioTrack>()
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.TRACK,
                MediaStore.Audio.Media.YEAR
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

            val cursor = contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )

            if (cursor == null) {
                return@withContext Result.failure(
                    IllegalStateException("MediaStore query returned no cursor.")
                )
            }

            cursor.use { activeCursor ->
                val indices = AudioColumnIndices.from(activeCursor)
                while (activeCursor.moveToNext()) {
                    val id = activeCursor.getLongOrDefault(indices.id, -1L)
                    if (id <= 0L) continue

                    val row = RawAudioRow(
                        id = id,
                        title = activeCursor.getStringOrNull(indices.title),
                        artist = activeCursor.getStringOrNull(indices.artist),
                        album = activeCursor.getStringOrNull(indices.album),
                        albumId = activeCursor.getLongOrDefault(indices.albumId, 0L),
                        durationMs = activeCursor.getLongOrDefault(indices.duration, 0L),
                        mimeType = activeCursor.getStringOrNull(indices.mimeType),
                        displayName = activeCursor.getStringOrNull(indices.displayName),
                        sizeBytes = activeCursor.getLongOrDefault(indices.size, 0L),
                        dateAddedSeconds = activeCursor.getLongOrDefault(indices.dateAdded, 0L),
                        trackNumber = activeCursor.getIntOrNull(indices.track),
                        year = activeCursor.getIntOrNull(indices.year)
                    )
                    tracks.add(AudioMetadataMapper.mapRawTrack(row))
                }
            }

            Result.success(tracks)
        } catch (securityException: SecurityException) {
            Result.failure(securityException)
        } catch (exception: Exception) {
            Result.failure(exception)
        }
    }

    private data class AudioColumnIndices(
        val id: Int,
        val title: Int,
        val artist: Int,
        val album: Int,
        val albumId: Int,
        val duration: Int,
        val mimeType: Int,
        val displayName: Int,
        val size: Int,
        val dateAdded: Int,
        val track: Int,
        val year: Int
    ) {
        companion object {
            fun from(cursor: Cursor): AudioColumnIndices = AudioColumnIndices(
                id = cursor.getColumnIndex(MediaStore.Audio.Media._ID),
                title = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE),
                artist = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST),
                album = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM),
                albumId = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID),
                duration = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION),
                mimeType = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE),
                displayName = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME),
                size = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE),
                dateAdded = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED),
                track = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK),
                year = cursor.getColumnIndex(MediaStore.Audio.Media.YEAR)
            )
        }
    }

    private fun Cursor.getStringOrNull(index: Int): String? =
        if (index >= 0 && !isNull(index)) getString(index) else null

    private fun Cursor.getLongOrDefault(index: Int, defaultValue: Long): Long =
        if (index >= 0 && !isNull(index)) getLong(index) else defaultValue

    private fun Cursor.getIntOrNull(index: Int): Int? =
        if (index >= 0 && !isNull(index)) getInt(index) else null
}
