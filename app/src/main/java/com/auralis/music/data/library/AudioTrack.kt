package com.auralis.music.data.library

/**
 * Structured representation of a locally stored audio track discovered via MediaStore.
 * URIs are stored as strings so the model remains framework-independent and JVM-testable.
 */
data class AudioTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val contentUri: String,
    val artworkUri: String?,
    val mimeType: String?,
    val displayName: String?,
    val sizeBytes: Long,
    val dateAddedSeconds: Long,
    val trackNumber: Int?,
    val year: Int?
)

data class RawAudioRow(
    val id: Long,
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumId: Long,
    val durationMs: Long,
    val mimeType: String?,
    val displayName: String?,
    val sizeBytes: Long,
    val dateAddedSeconds: Long,
    val trackNumber: Int?,
    val year: Int?
)

data class AlbumSummary(
    val albumId: Long,
    val title: String,
    val artist: String,
    val artworkUri: String?,
    val trackCount: Int,
    val year: Int?
)

data class ArtistSummary(
    val name: String,
    val albumCount: Int,
    val trackCount: Int
)

sealed interface LibraryUiState {
    data object PermissionRequired : LibraryUiState
    data class PermissionDenied(val permanentlyDenied: Boolean) : LibraryUiState
    data object Loading : LibraryUiState
    data class Content(
        val tracks: List<AudioTrack>,
        val albums: List<AlbumSummary>,
        val artists: List<ArtistSummary>
    ) : LibraryUiState
    data class Error(val message: String) : LibraryUiState
}
