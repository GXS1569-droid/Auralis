package com.auralis.music.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.auralis.music.BuildConfig
import com.auralis.music.data.library.AudioPermission
import com.auralis.music.data.library.AudioPermissionNames
import com.auralis.music.data.library.LibrarySortOption
import com.auralis.music.data.library.LibraryUiState
import com.auralis.music.data.library.MediaStoreAudioRepository
import com.auralis.music.data.library.MusicLibraryController
import com.auralis.music.data.playlist.PlaylistController
import com.auralis.music.data.playlist.PlaylistSharedPreferencesStore
import com.auralis.music.data.playlist.PlaylistStore
import com.auralis.music.playback.AuralisPlaybackClient
import com.auralis.music.playback.PlaybackBuildInfo
import com.auralis.music.ui.components.AuralisBackdrop
import com.auralis.music.ui.components.AuralisBottomBar
import com.auralis.music.ui.components.AuralisMiniPlayer
import com.auralis.music.ui.components.AuralisNavigationRail
import com.auralis.music.ui.navigation.AuralisBackStack
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.AuralisNavigationLayout
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.screens.AudioLabScreen
import com.auralis.music.ui.screens.EqualizerScreen
import com.auralis.music.ui.screens.HomeScreen
import com.auralis.music.ui.screens.LibraryScreen
import com.auralis.music.ui.screens.PlayerScreen
import com.auralis.music.ui.screens.SettingsScreen
import com.auralis.music.ui.theme.AuralisTheme
import com.auralis.music.ui.theme.rememberAdaptivePalette

private val BackStackSaver = listSaver<List<AuralisDestination>, String>(
    save = { stack -> stack.map(AuralisDestination::route) },
    restore = { routes ->
        routes.mapNotNull(AuralisDestination::fromRoute)
            .ifEmpty { AuralisBackStack.initial() }
    }
)

@Composable
fun AuralisApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val libraryController = remember(context.applicationContext) {
        MusicLibraryController(
            repository = MediaStoreAudioRepository(context.applicationContext),
            initialPermissionGranted = AudioPermission.isGranted(context.applicationContext)
        )
    }
    val playlistController = remember(context.applicationContext) {
        PlaylistController(
            store = PlaylistStore(PlaylistSharedPreferencesStore(context.applicationContext))
        )
    }
    val playbackClient = remember(context.applicationContext) {
        AuralisPlaybackClient(context.applicationContext)
    }
    val buildInfo = remember {
        PlaybackBuildInfo(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            buildTimestamp = BuildConfig.BUILD_TIMESTAMP_UTC,
            buildId = BuildConfig.DIAGNOSTIC_BUILD_ID,
            stage1Marker = BuildConfig.STAGE1_MARKER
        )
    }
    LaunchedEffect(playbackClient, buildInfo) {
        playbackClient.setBuildInfo(buildInfo)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        libraryController.onPermissionResult(
            granted = granted,
            canShowRationale = AudioPermission.shouldShowRationale(context)
        )
    }
    var notificationPromptAttempted by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Non-blocking: playback continues regardless of notification permission choice.
    }

    DisposableEffect(lifecycleOwner, libraryController, playbackClient) {
        playbackClient.connect()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> playbackClient.onForeground()
                Lifecycle.Event.ON_RESUME -> libraryController.syncPermissionState(
                    isGranted = AudioPermission.isGranted(context.applicationContext)
                )
                Lifecycle.Event.ON_STOP -> playbackClient.onBackground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            libraryController.dispose()
            playbackClient.disconnect()
        }
    }

    LaunchedEffect(libraryController) {
        libraryController.syncPermissionState(
            isGranted = AudioPermission.isGranted(context.applicationContext)
        )
    }

    var backStack by rememberSaveable(stateSaver = BackStackSaver) {
        mutableStateOf(AuralisBackStack.initial())
    }
    var selectedLibraryCategoryName by rememberSaveable {
        mutableStateOf(LibraryCategory.Songs.name)
    }
    var librarySearchQuery by rememberSaveable { mutableStateOf("") }
    var playlistSearchQuery by rememberSaveable { mutableStateOf("") }
    var librarySortName by rememberSaveable { mutableStateOf(LibrarySortOption.Title.name) }
    var selectedAlbumKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedArtistName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }

    val currentDestination = AuralisBackStack.current(backStack)
    val selectedLibraryCategory = LibraryCategory.entries
        .firstOrNull { it.name == selectedLibraryCategoryName }
        ?: LibraryCategory.Songs
    val selectedSortOption = LibrarySortOption.fromName(librarySortName)
    val libraryState by libraryController.uiState
    val playlists by playlistController.playlists
    val playbackState by playbackClient.uiState
    val playbackDiagnostics by playbackClient.diagnosticsState
    val audioProcessingSnapshot by playbackClient.audioProcessingState
    val adaptiveTokens = rememberAdaptivePalette(playbackState.currentTrack?.artworkUri)

    val selectedAlbum = (libraryState as? LibraryUiState.Content)
        ?.albums
        ?.firstOrNull { "${it.albumId}_${it.title}_${it.artist}" == selectedAlbumKey }
    val selectedPlaylist = playlists.firstOrNull { it.id == selectedPlaylistId }
    val inLibraryDrillDown = currentDestination == AuralisDestination.Library &&
        when (selectedLibraryCategory) {
            LibraryCategory.Albums -> selectedAlbum != null
            LibraryCategory.Artists -> selectedArtistName != null
            LibraryCategory.Playlists -> selectedPlaylist != null
            LibraryCategory.Songs -> false
        }

    fun navigateTo(destination: AuralisDestination) {
        backStack = AuralisBackStack.navigateTo(backStack, destination)
    }

    BackHandler(enabled = inLibraryDrillDown || AuralisBackStack.canPop(backStack)) {
        if (inLibraryDrillDown) {
            when (selectedLibraryCategory) {
                LibraryCategory.Albums -> selectedAlbumKey = null
                LibraryCategory.Artists -> selectedArtistName = null
                LibraryCategory.Playlists -> selectedPlaylistId = null
                LibraryCategory.Songs -> Unit
            }
        } else {
            backStack = AuralisBackStack.popBack(backStack)
        }
    }

    val showMiniPlayer = AuralisNavigationLayout.shouldShowMiniPlayer(
        currentDestination = currentDestination,
        hasActiveTrack = playbackState.currentTrack != null
    )

    AuralisTheme(adaptiveTokens = adaptiveTokens) {
        AuralisBackdrop {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val widthDp = maxWidth.value.toInt()
                val useRail = AuralisNavigationLayout.useNavigationRail(widthDp)
                val miniPlayerHorizontalPadding = if (AuralisNavigationLayout.isVeryCompact(widthDp)) 8.dp else 14.dp

                val screenContent: @Composable (Modifier) -> Unit = { contentModifier ->
                    Box(
                        modifier = contentModifier,
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Crossfade(
                            targetState = currentDestination,
                            animationSpec = tween(durationMillis = 180),
                            label = "auralis_destination_crossfade",
                            modifier = Modifier.widthIn(max = if (useRail) 920.dp else 760.dp)
                        ) { destination ->
                            when (destination) {
                                AuralisDestination.Home -> HomeScreen(
                                    onOpenLibraryCategory = { category ->
                                        selectedAlbumKey = null
                                        selectedArtistName = null
                                        selectedPlaylistId = null
                                        selectedLibraryCategoryName = category.name
                                        navigateTo(AuralisDestination.Library)
                                    },
                                    onNavigate = ::navigateTo
                                )
                                AuralisDestination.Library -> LibraryScreen(
                                    selectedCategory = selectedLibraryCategory,
                                    onSelectCategory = { category ->
                                        selectedAlbumKey = null
                                        selectedArtistName = null
                                        selectedPlaylistId = null
                                        selectedLibraryCategoryName = category.name
                                    },
                                    libraryState = libraryState,
                                    playlists = playlists,
                                    selectedPlaylist = selectedPlaylist,
                                    onSelectPlaylist = { playlist ->
                                        selectedPlaylistId = playlist?.id
                                    },
                                    onCreatePlaylist = playlistController::createPlaylist,
                                    onRenamePlaylist = playlistController::renamePlaylist,
                                    onDeletePlaylist = { playlistId ->
                                        playlistController.deletePlaylist(playlistId)
                                        if (selectedPlaylistId == playlistId) {
                                            selectedPlaylistId = null
                                        }
                                    },
                                    onAddTrackToPlaylist = playlistController::addTrackToPlaylist,
                                    onRemoveTrackFromPlaylist = playlistController::removeTrackFromPlaylist,
                                    searchQuery = librarySearchQuery,
                                    onSearchQueryChange = { librarySearchQuery = it },
                                    playlistSearchQuery = playlistSearchQuery,
                                    onPlaylistSearchQueryChange = { playlistSearchQuery = it },
                                    sortOption = selectedSortOption,
                                    onSelectSortOption = { librarySortName = it.name },
                                    selectedAlbum = selectedAlbum,
                                    onSelectAlbum = { album ->
                                        selectedAlbumKey = album?.let { "${it.albumId}_${it.title}_${it.artist}" }
                                    },
                                    selectedArtistName = selectedArtistName,
                                    onSelectArtist = { artist -> selectedArtistName = artist },
                                    currentTrackId = playbackState.currentTrack?.id,
                                    isPlaying = playbackState.isPlaying,
                                    onTrackClick = { queueTracks, track ->
                                        if (!notificationPromptAttempted &&
                                            AudioPermission.shouldRequestNotificationPermission(context.applicationContext)
                                        ) {
                                            notificationPromptAttempted = true
                                            notificationPermissionLauncher.launch(AudioPermissionNames.POST_NOTIFICATIONS)
                                        }
                                        playbackClient.playTracks(queueTracks, track.id)
                                        navigateTo(AuralisDestination.Player)
                                    },
                                    onRequestPermission = {
                                        permissionLauncher.launch(AudioPermission.requiredPermission())
                                    },
                                    onOpenAppSettings = {
                                        AudioPermission.openAppSettings(context)
                                    },
                                    onRefresh = {
                                        libraryController.refresh(
                                            isPermissionGranted = AudioPermission.isGranted(context.applicationContext)
                                        )
                                    }
                                )
                                AuralisDestination.Player -> PlayerScreen(
                                    playbackState = playbackState,
                                    onTogglePlayPause = playbackClient::togglePlayPause,
                                    onSkipPrevious = playbackClient::skipToPrevious,
                                    onSkipNext = playbackClient::skipToNext,
                                    onSeekTo = playbackClient::seekTo,
                                    onToggleShuffle = playbackClient::toggleShuffle,
                                    onCycleRepeat = playbackClient::cycleRepeatMode,
                                    onSelectQueueIndex = playbackClient::skipToQueueIndex,
                                    onDismissError = playbackClient::clearError,
                                    onOpenLibrary = { navigateTo(AuralisDestination.Library) },
                                    diagnostics = playbackDiagnostics,
                                    onReconnect = playbackClient::reconnect,
                                    buildInfo = buildInfo,
                                    onTraceUiTap = playbackClient::recordUiTapReceived,
                                    onClearCommandTrace = playbackClient::clearCommandTrace
                                )
                                AuralisDestination.Equalizer -> EqualizerScreen(
                                    snapshot = audioProcessingSnapshot,
                                    isConnected = playbackState.isConnected,
                                    onMutateState = playbackClient::mutateAudioProcessingState,
                                    onRefreshState = playbackClient::refreshAudioProcessingState,
                                    onFlushPendingState = playbackClient::flushPendingAudioProcessingState
                                )
                                AuralisDestination.AudioLab -> AudioLabScreen(
                                    snapshot = audioProcessingSnapshot,
                                    isConnected = playbackState.isConnected,
                                    onMutateState = playbackClient::mutateAudioProcessingState,
                                    onRefreshState = playbackClient::refreshAudioProcessingState,
                                    onFlushPendingState = playbackClient::flushPendingAudioProcessingState
                                )
                                AuralisDestination.Settings -> SettingsScreen(
                                    snapshot = audioProcessingSnapshot,
                                    isConnected = playbackState.isConnected
                                )
                            }
                        }
                    }
                }

                val miniPlayerHost: @Composable (Modifier) -> Unit = { hostModifier ->
                    AnimatedVisibility(
                        visible = showMiniPlayer,
                        enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
                        exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 2 },
                        modifier = hostModifier
                    ) {
                        AuralisMiniPlayer(
                            playbackState = playbackState,
                            onOpenPlayer = { navigateTo(AuralisDestination.Player) },
                            onTogglePlayPause = playbackClient::togglePlayPause,
                            onSkipNext = playbackClient::skipToNext,
                            modifier = Modifier.padding(
                                horizontal = miniPlayerHorizontalPadding,
                                vertical = 8.dp
                            )
                        )
                    }
                }

                if (useRail) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        AuralisNavigationRail(
                            current = currentDestination,
                            onSelect = ::navigateTo
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                        ) {
                            screenContent(
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                            miniPlayerHost(Modifier.fillMaxWidth())
                        }
                    }
                } else {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        containerColor = Color.Transparent,
                        bottomBar = {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                miniPlayerHost(Modifier.fillMaxWidth())
                                AuralisBottomBar(
                                    current = currentDestination,
                                    onSelect = ::navigateTo,
                                    availableWidthDp = widthDp
                                )
                            }
                        }
                    ) { innerPadding ->
                        screenContent(
                            Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .padding(bottom = innerPadding.calculateBottomPadding())
                        )
                    }
                }
            }
        }
    }
}
