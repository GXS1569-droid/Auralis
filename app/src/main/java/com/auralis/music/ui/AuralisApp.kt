package com.auralis.music.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import com.auralis.music.data.library.AudioPermission
import com.auralis.music.data.library.AudioPermissionNames
import com.auralis.music.data.library.MediaStoreAudioRepository
import com.auralis.music.data.library.MusicLibraryController
import com.auralis.music.playback.AuralisPlaybackClient
import com.auralis.music.ui.components.AuralisBackdrop
import com.auralis.music.ui.components.AuralisBottomBar
import com.auralis.music.ui.navigation.AuralisBackStack
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.AuralisEqualizerSpec
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.screens.AudioLabScreen
import com.auralis.music.ui.screens.EqualizerScreen
import com.auralis.music.ui.screens.HomeScreen
import com.auralis.music.ui.screens.LibraryScreen
import com.auralis.music.ui.screens.PlayerScreen
import com.auralis.music.ui.screens.SettingsScreen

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
    val playbackClient = remember(context.applicationContext) {
        AuralisPlaybackClient(context.applicationContext)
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
    var selectedEqPreset by rememberSaveable {
        mutableStateOf(AuralisEqualizerSpec.presets.first())
    }

    val currentDestination = AuralisBackStack.current(backStack)
    val selectedLibraryCategory = LibraryCategory.entries
        .firstOrNull { it.name == selectedLibraryCategoryName }
        ?: LibraryCategory.Songs
    val libraryState by libraryController.uiState
    val playbackState by playbackClient.uiState

    fun navigateTo(destination: AuralisDestination) {
        backStack = AuralisBackStack.navigateTo(backStack, destination)
    }

    BackHandler(enabled = AuralisBackStack.canPop(backStack)) {
        backStack = AuralisBackStack.popBack(backStack)
    }

    AuralisBackdrop {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            bottomBar = {
                AuralisBottomBar(
                    current = currentDestination,
                    onSelect = ::navigateTo
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(bottom = innerPadding.calculateBottomPadding()),
                contentAlignment = Alignment.TopCenter
            ) {
                Crossfade(
                    targetState = currentDestination,
                    animationSpec = tween(durationMillis = 180),
                    label = "auralis_destination_crossfade",
                    modifier = Modifier.widthIn(max = 760.dp)
                ) { destination ->
                    when (destination) {
                        AuralisDestination.Home -> HomeScreen(
                            onOpenLibraryCategory = { category ->
                                selectedLibraryCategoryName = category.name
                                navigateTo(AuralisDestination.Library)
                            },
                            onNavigate = ::navigateTo
                        )
                        AuralisDestination.Library -> LibraryScreen(
                            selectedCategory = selectedLibraryCategory,
                            onSelectCategory = { category ->
                                selectedLibraryCategoryName = category.name
                            },
                            libraryState = libraryState,
                            currentTrackId = playbackState.currentTrack?.id,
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
                            onOpenLibrary = { navigateTo(AuralisDestination.Library) }
                        )
                        AuralisDestination.Equalizer -> EqualizerScreen(
                            selectedPreset = selectedEqPreset,
                            onSelectPreset = { preset -> selectedEqPreset = preset }
                        )
                        AuralisDestination.AudioLab -> AudioLabScreen()
                        AuralisDestination.Settings -> SettingsScreen()
                    }
                }
            }
        }
    }
}
