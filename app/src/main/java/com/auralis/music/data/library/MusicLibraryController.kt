package com.auralis.music.data.library

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lifecycle-aware state holder that caches the last MediaStore query so switching tabs
 * or recomposing does not trigger repeated database scans. Uses a generation counter
 * to prevent stale query responses from overwriting newer permission or refresh states.
 */
class MusicLibraryController(
    private val repository: AudioLibraryRepository,
    initialPermissionGranted: Boolean
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeQueryJob: Job? = null
    private var hasLoadedOnce: Boolean = false
    private var queryGeneration: Long = 0L

    private val _uiState = mutableStateOf<LibraryUiState>(
        if (initialPermissionGranted) {
            LibraryUiState.Loading
        } else {
            LibraryUiState.PermissionRequired
        }
    )
    val uiState: State<LibraryUiState> = _uiState

    fun syncPermissionState(isGranted: Boolean, forceRefresh: Boolean = false) {
        if (!isGranted) {
            invalidateInFlightQueries()
            hasLoadedOnce = false
            val current = _uiState.value
            if (current !is LibraryUiState.PermissionDenied) {
                _uiState.value = LibraryUiState.PermissionRequired
            }
            return
        }

        if (forceRefresh || !hasLoadedOnce) {
            loadTracks()
        }
    }

    fun onPermissionResult(granted: Boolean, canShowRationale: Boolean) {
        if (granted) {
            loadTracks()
        } else {
            invalidateInFlightQueries()
            hasLoadedOnce = false
            _uiState.value = LibraryUiState.PermissionDenied(
                permanentlyDenied = !canShowRationale
            )
        }
    }

    fun refresh(isPermissionGranted: Boolean = true) {
        if (!isPermissionGranted) {
            syncPermissionState(isGranted = false)
            return
        }
        loadTracks()
    }

    fun dispose() {
        invalidateInFlightQueries()
        scope.cancel()
    }

    private fun invalidateInFlightQueries() {
        queryGeneration++
        activeQueryJob?.cancel()
        activeQueryJob = null
    }

    private fun loadTracks() {
        if (activeQueryJob?.isActive == true) return
        val generation = ++queryGeneration
        _uiState.value = LibraryUiState.Loading

        activeQueryJob = scope.launch {
            val result = repository.loadAudioTracks()
            if (generation != queryGeneration) return@launch

            result.fold(
                onSuccess = { tracks ->
                    hasLoadedOnce = true
                    _uiState.value = LibraryUiState.Content(
                        tracks = tracks,
                        albums = AudioMetadataMapper.buildAlbumSummaries(tracks),
                        artists = AudioMetadataMapper.buildArtistSummaries(tracks)
                    )
                },
                onFailure = { error ->
                    hasLoadedOnce = false
                    _uiState.value = if (error is SecurityException) {
                        LibraryUiState.PermissionRequired
                    } else {
                        LibraryUiState.Error(
                            message = error.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: "Unable to read the local audio library right now."
                        )
                    }
                }
            )
            activeQueryJob = null
        }
    }
}
