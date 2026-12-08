package com.auralis.music

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.audiofx.PresetReverb
import android.util.Base64
import android.util.LruCache
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.palette.graphics.Palette
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

private const val STATE_PENDING_PLAYBACK = "pending_notification_playback"
private const val STATE_PENDING_PLAYBACK_INDEX = "pending_notification_playback_index"
private const val STATE_PENDING_PLAYBACK_PLAYLIST = "pending_notification_playback_playlist"
private const val STATE_PENDING_PLAYBACK_QUEUE_IDS = "pending_notification_playback_queue_ids"
private val EQ_DEFAULT_FREQUENCIES = listOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 6000f, 8000f, 12000f, 16000f)
private val LocalGlassAlpha = compositionLocalOf { 0.10f }
private val LocalGlassRadius = compositionLocalOf { 22.dp }
private val LocalGlassSpacing = compositionLocalOf { 7.dp }
private val LocalAdaptiveAccent = compositionLocalOf { Color(LibraryLogic.DEFAULT_PRIMARY_ACCENT_RGB) }
private val LocalAdaptiveSecondaryAccent = compositionLocalOf { Color(LibraryLogic.DEFAULT_SECONDARY_ACCENT_RGB) }
private val AuralisDarkColorScheme = darkColorScheme(
    primary = Color(0xFF8DEBFF),
    onPrimary = Color(0xFF07131B),
    primaryContainer = Color(0xFF23394D),
    onPrimaryContainer = Color(0xFFD5F7FF),
    secondary = Color(0xFF9C84FF),
    onSecondary = Color(0xFF120C29),
    secondaryContainer = Color(0xFF2E2A4A),
    onSecondaryContainer = Color(0xFFE7E1FF),
    tertiary = Color(0xFF72E7D1),
    onTertiary = Color(0xFF061B17),
    background = Color(0xFF0A0B12),
    onBackground = Color(0xFFF3F6FC),
    surface = Color(0xFF141826),
    onSurface = Color(0xFFF3F6FC),
    surfaceVariant = Color(0xFF1D2337),
    onSurfaceVariant = Color(0xFFB9C5DD),
    surfaceContainerLowest = Color(0xFF0A0B12),
    surfaceContainerLow = Color(0xFF111421),
    surfaceContainer = Color(0xFF151929),
    surfaceContainerHigh = Color(0xFF1B2033),
    surfaceContainerHighest = Color(0xFF232940),
    outline = Color(0xFF4B5675),
    outlineVariant = Color(0xFF2B3249),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF3E0A07)
)

private data class LocalTrack(val id: Long, val title: String, val artist: String, val album: String, val artworkUri: Uri?, val uri: Uri, val folder: String = "Unknown folder", val genre: String = "Unknown genre", val albumId: Long = 0L)
private data class Mp3ExportRequest(val track: LocalTrack, val title: String, val artist: String, val album: String)

class MainActivity : ComponentActivity() {
    private val tracks = mutableStateListOf<LocalTrack>()
    private val onlineTracks = mutableStateListOf<LocalTrack>()
    private var currentTrack by mutableStateOf<LocalTrack?>(null)
    private var currentLyrics by mutableStateOf("")
    private var playbackQueue by mutableStateOf<List<LocalTrack>>(emptyList())
    private var currentQueueIndex by mutableIntStateOf(-1)
    private var isPlaying by mutableStateOf(false)
    private var positionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var shuffleEnabled by mutableStateOf(false)
    private var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    private var playbackSpeed by mutableFloatStateOf(1f)
    private var sleepTimerMinutes by mutableIntStateOf(0)
    private var visualizerLevels by mutableStateOf(List(ParametricEqAudioProcessor.VISUALIZER_BANDS) { 0f })
    private var lastPositionSavedMs = 0L
    private var libraryMessage by mutableStateOf("Grant audio access to scan this device.")
    private var controller by mutableStateOf<MediaController?>(null)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    // Persist request parameters rather than an Activity-capturing lambda across recreation.
    private var pendingPlaybackIndex: Int? = null
    private var pendingPlaybackPlaylist: String? = null
    private var pendingPlaybackQueueIds: LongArray? = null
    private var pendingArtworkTrackId by mutableStateOf<Long?>(null)
    private var pendingMp3Export: Mp3ExportRequest? = null
    private val taggedAudioExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/*")) { destination ->
        val request = pendingMp3Export
        pendingMp3Export = null
        if (destination != null && request != null) {
            try {
                val mimeType = contentResolver.getType(request.track.uri)?.lowercase().orEmpty()
                val sourceName = request.track.uri.lastPathSegment.orEmpty().substringBefore('?').lowercase()
                val isFlac = mimeType in setOf("audio/flac", "audio/x-flac") || sourceName.endsWith(".flac")
                val isMp3 = mimeType == "audio/mpeg" || sourceName.endsWith(".mp3")
                require(isFlac || isMp3) { "Embedded tag export supports MP3 and native FLAC files." }
                val artworkBytes = request.track.artworkUri?.let(::readArtworkBytes)
                val artworkMimeType = request.track.artworkUri?.let(contentResolver::getType)
                val source = contentResolver.openInputStream(request.track.uri)
                    ?: throw IllegalStateException("The source audio file could not be opened.")
                source.use { input ->
                    val output = contentResolver.openOutputStream(destination, "w")
                        ?: throw IllegalStateException("The destination file could not be created.")
                    output.use { stream ->
                        if (isFlac) {
                            FlacVorbisCommentWriter.writeTaggedCopy(
                                input, stream, request.title, request.artist, request.album,
                                artworkBytes, artworkMimeType
                            )
                        } else {
                            Mp3Id3TagWriter.writeTaggedCopy(
                                input, stream, request.title, request.artist, request.album,
                                artworkBytes, artworkMimeType
                            )
                        }
                    }
                }
                libraryMessage = "Tagged ${if (isFlac) "FLAC" else "MP3"} copy exported. Your original file was not changed."
            } catch (error: Exception) {
                libraryMessage = "Audio tag export failed: ${error.message ?: "file access was denied"}"
            }
        }
    }
    private val sleepTimerFinishedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            sleepTimerMinutes = 0
        }
    }
    private val visualizerUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val levels = intent?.getFloatArrayExtra(MusicPlaybackService.EXTRA_VISUALIZER_LEVELS) ?: return
            visualizerLevels = levels.map { it.coerceIn(0f, 1f) }
        }
    }
    private val preferences by lazy { getSharedPreferences("auralis_preferences", MODE_PRIVATE) }
    // Activity fields are initialized before Android attaches the base Context.
    // Keep preference-backed state at safe defaults and load it from onCreate().
    private var eqGains by mutableStateOf(List(12) { 0f })
    private var eqFrequencies by mutableStateOf(EQ_DEFAULT_FREQUENCIES)
    private var eqQs by mutableStateOf(List(12) { 1f })
    private var eqTypes by mutableStateOf(List(12) { ParametricEqAudioProcessor.TYPE_PEAKING })
    private var eqEnabled by mutableStateOf(List(12) { true })
    private var compressorStrength by mutableFloatStateOf(0f)
    private var bassStrength by mutableFloatStateOf(0f)
    private var virtualizerStrength by mutableFloatStateOf(0f)
    private var reverbPreset by mutableIntStateOf(PresetReverb.PRESET_NONE.toInt())
    private var glassAlpha by mutableFloatStateOf(0.10f)
    private var glassRadius by mutableFloatStateOf(22f)
    private var panelSpacing by mutableFloatStateOf(7f)
    private var showArtworkCard by mutableStateOf(true)
    private var showRecentCard by mutableStateOf(true)
    private var homeCardOrder by mutableStateOf(listOf("artwork", "recent"))
    private var tabOrder by mutableStateOf(AuralisTab.entries.map { it.name })
    private var playlistNames by mutableStateOf(emptyList<String>())
    private var favoriteTrackIds by mutableStateOf(emptySet<String>())
    private var playlistRevision by mutableIntStateOf(0)
    private val playlistContents: Map<String, Set<String>> get() { playlistRevision; return playlistNames.associateWith { preferences.getStringSet("playlist_$it", emptySet()) ?: emptySet() } }
    private var recentTrackIds by mutableStateOf(emptyList<String>())
    private var mostPlayedTrackIds by mutableStateOf(emptyList<String>())
    private val recentTracks: List<LocalTrack> get() = recentTrackIds.mapNotNull { id -> tracks.firstOrNull { it.id.toString() == id } }

    private val audioPermission get() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) loadLocalTracks()
        else libraryMessage = "Audio permission was not granted. Enable it in Android settings to browse music."
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Notification permission affects drawer visibility, not whether the user may play audio.
        // Continue the requested action even when permission is denied.
        val index = pendingPlaybackIndex
        val playlist = pendingPlaybackPlaylist
        val queueIds = pendingPlaybackQueueIds
        pendingPlaybackIndex = null
        pendingPlaybackPlaylist = null
        pendingPlaybackQueueIds = null
        if (index != null) playTrack(index, playlist, queueIds?.toList())
    }

    private val artworkPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val trackId = pendingArtworkTrackId
        pendingArtworkTrackId = null
        if (uri != null && trackId != null) {
            val permissionPersisted = try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            } catch (_: SecurityException) {
                false
            } catch (_: Exception) {
                false
            }
            if (!permissionPersisted) {
                Toast.makeText(this, "AURALIS couldn't keep access to that image. Choose an image from a provider that supports persistent access.", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }

            val preferenceKey = "track_artwork_$trackId"
            val previousArtworkUriString = preferences.getString(preferenceKey, null)
            val otherArtworkUris = preferences.all.asSequence()
                .filter { (key, _) -> key.startsWith("track_artwork_") && key != preferenceKey }
                .mapNotNull { (_, value) -> value as? String }
                .toList()
            preferences.edit().putString(preferenceKey, uri.toString()).apply()
            if (LibraryLogic.shouldReleaseArtworkGrant(
                    previousArtworkUriString, uri.toString(), otherArtworkUris
                )
            ) {
                val previousArtworkUri = Uri.parse(previousArtworkUriString)

                try {
                    contentResolver.releasePersistableUriPermission(
                        previousArtworkUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: SecurityException) {
                    // The previous provider grant may already have been revoked.
                } catch (_: Exception) {
                    // Releasing an obsolete grant must not undo the newly saved artwork.
                }
            }
            val index = tracks.indexOfFirst { it.id == trackId }
            if (index >= 0) {
                val updated = tracks[index].copy(artworkUri = uri)
                tracks[index] = updated
                playbackQueue = playbackQueue.map { queued -> if (queued.id == trackId) updated else queued }
                if (currentTrack?.id == trackId) {
                    currentTrack = updated
                    controller?.let { player ->
                        val currentItem = player.currentMediaItem
                        if (currentItem?.mediaId == trackId.toString()) {
                            val metadata = currentItem.mediaMetadata.buildUpon().setArtworkUri(uri).build()
                            player.replaceMediaItem(
                                player.currentMediaItemIndex,
                                currentItem.buildUpon().setMediaMetadata(metadata).build()
                            )
                        }
                    }
                }
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { shuffleEnabled = shuffleModeEnabled }
        override fun onRepeatModeChanged(repeatModeValue: Int) { repeatMode = repeatModeValue }
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // Keep the visible queue synchronized when a media-browser controller changes it.
            refreshPlaybackQueue()
        }
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            // The active occurrence can change without changing the media ID when a queue repeats tracks.
            currentQueueIndex = controller?.currentMediaItemIndex ?: -1
        }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            playbackSpeed = LibraryLogic.boundedPlaybackSpeed(playbackParameters.speed)
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val track = mediaItem?.mediaId?.toLongOrNull()?.let { id -> tracks.firstOrNull { it.id == id } }
            currentTrack = track
            currentQueueIndex = controller?.currentMediaItemIndex ?: -1
            currentLyrics = LibraryLogic.boundedLyricsText(mediaItem?.mediaId?.let { preferences.getString("lyrics_$it", "") }.orEmpty())
            refreshPlaybackQueue()
            refreshMostPlayedTrackIds()
            track?.let {
                preferences.edit().putString("widget_track_title", it.title).apply()
                recordRecentTrack(it)
                updateAuralisWidgets()
            }
        }
    }

    private fun loadPreferences() {
        eqGains = List(12) { index -> preferences.getFloat("eq_$index", 0f) }
        eqFrequencies = List(12) { index -> preferences.getFloat("eq_frequency_$index", EQ_DEFAULT_FREQUENCIES[index]) }
        eqQs = List(12) { index -> preferences.getFloat("eq_q_$index", 1f) }
        eqTypes = List(12) { index -> preferences.getString("eq_type_$index", ParametricEqAudioProcessor.TYPE_PEAKING) ?: ParametricEqAudioProcessor.TYPE_PEAKING }
        eqEnabled = List(12) { index -> preferences.getBoolean("eq_enabled_$index", true) }
        compressorStrength = preferences.getFloat("compressor_strength", 0f)
        bassStrength = preferences.getFloat("bass_strength", 0f)
        virtualizerStrength = preferences.getFloat("virtualizer_strength", 0f)
        reverbPreset = preferences.getInt("reverb_preset", PresetReverb.PRESET_NONE.toInt())
        playbackSpeed = LibraryLogic.boundedPlaybackSpeed(preferences.getFloat("playback_speed", 1f))
        glassAlpha = preferences.getFloat("glass_alpha", 0.10f)
        glassRadius = preferences.getFloat("glass_radius", 22f)
        panelSpacing = preferences.getFloat("panel_spacing", 7f)
        showArtworkCard = preferences.getBoolean("show_artwork_card", true)
        showRecentCard = preferences.getBoolean("show_recent_card", true)
        homeCardOrder = LibraryLogic.normalizedHomeCardOrder(
            preferences.getString("home_card_order", "artwork,recent").orEmpty().split(",")
        )
        tabOrder = LibraryLogic.normalizedTabOrder(
            preferences.getString("tab_order", "HOME,LIBRARY,PLAYER,EQUALIZER,AUDIO_LAB,CUSTOMIZE")
                .orEmpty().split(","),
            AuralisTab.entries.map { it.name }
        )
        playlistNames = LibraryLogic.boundedPlaylistNames(
            preferences.getStringSet("playlist_names", emptySet()) ?: emptySet()
        )
        if (playlistNames.toSet() != (preferences.getStringSet("playlist_names", emptySet()) ?: emptySet<String>())) {
            preferences.edit().putStringSet("playlist_names", playlistNames.toSet()).apply()
        }
        // Normalize each saved playlist membership set at load time, not only when it is edited.
        // Process one set at a time so legacy oversized preferences are never copied wholesale.
        playlistNames.forEach { name ->
            val key = "playlist_$name"
            val storedIds = preferences.getStringSet(key, emptySet()) ?: emptySet()
            val boundedIds = LibraryLogic.boundedPreferenceStrings(storedIds)
            if (boundedIds != storedIds) {
                preferences.edit().putStringSet(key, boundedIds).apply()
            }
        }
        favoriteTrackIds = LibraryLogic.boundedPreferenceStrings(
            preferences.getStringSet("favorite_track_ids", emptySet()) ?: emptySet()
        )
        if (favoriteTrackIds != (preferences.getStringSet("favorite_track_ids", emptySet()) ?: emptySet<String>())) {
            preferences.edit().putStringSet("favorite_track_ids", favoriteTrackIds).apply()
        }
        val timerRemaining = LibraryLogic.remainingSleepTimerMillis(
            preferences.getLong("sleep_timer_deadline_ms", 0L), System.currentTimeMillis()
        )
        sleepTimerMinutes = if (timerRemaining > 0L) ((timerRemaining + 59_999L) / 60_000L).toInt() else 0
        recentTrackIds = LibraryLogic.parseBoundedIdList(
            preferences.getString("recent_track_ids", "").orEmpty()
        )
        if (recentTrackIds.joinToString(",") != preferences.getString("recent_track_ids", "").orEmpty()) {
            preferences.edit().putString("recent_track_ids", recentTrackIds.joinToString(",")).apply()
        }
        refreshMostPlayedTrackIds()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingPlaybackIndex = savedInstanceState?.takeIf { it.getBoolean(STATE_PENDING_PLAYBACK) }
            ?.getInt(STATE_PENDING_PLAYBACK_INDEX)
        pendingPlaybackPlaylist = savedInstanceState?.getString(STATE_PENDING_PLAYBACK_PLAYLIST)
        pendingPlaybackQueueIds = savedInstanceState?.getLongArray(STATE_PENDING_PLAYBACK_QUEUE_IDS)
        val sleepFinishedFilter = IntentFilter(MusicPlaybackService.ACTION_SLEEP_TIMER_FINISHED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sleepTimerFinishedReceiver, sleepFinishedFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(sleepTimerFinishedReceiver, sleepFinishedFilter)
        }
        val visualizerFilter = IntentFilter(MusicPlaybackService.ACTION_VISUALIZER_UPDATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(visualizerUpdateReceiver, visualizerFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(visualizerUpdateReceiver, visualizerFilter)
        }
        loadPreferences()
        loadSavedStreams()
        connectPlaybackService()
        setContent {
            MaterialTheme(colorScheme = AuralisDarkColorScheme) {
                AuralisApp(
                    tracks, currentTrack, isPlaying, libraryMessage,
                    onScan = { requestAudioAccess() },
                    onPlay = { index, playlist, queue -> playTrack(index, playlist, queue) },
                    playlistNames = playlistNames,
                    playlistContents = playlistContents,
                    favoriteTrackIds = favoriteTrackIds,
                    onToggleFavorite = { id -> toggleFavorite(id) },
                    onEditTrack = { index, title, artist, album -> saveTrackMetadata(index, title, artist, album) },
                    onPickArtwork = { id -> pickTrackArtwork(id) },
                    onCreatePlaylist = { name -> createPlaylist(name) },
                    onRenamePlaylist = { oldName, newName -> renamePlaylist(oldName, newName) },
                    onDeletePlaylist = { name -> deletePlaylist(name) },
                    onAddToPlaylist = { index, name -> addToPlaylist(index, name) },
                    onRemoveFromPlaylist = { index, name -> removeFromPlaylist(index, name) },
                    onAddStream = { title, url -> addStream(title, url) },
                    recentTracks = recentTracks,
                    recentTrackIds = recentTrackIds,
                    mostPlayedTrackIds = mostPlayedTrackIds,
                    onToggle = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    positionMs = positionMs,
                    durationMs = durationMs,
                    queueTracks = playbackQueue,
                    currentQueueIndex = currentQueueIndex,
                    lyricsText = currentLyrics,
                    onSaveLyrics = { value ->
                        currentTrack?.let { track ->
                            val boundedLyrics = LibraryLogic.boundedLyricsText(value)
                            preferences.edit().putString("lyrics_${track.id}", boundedLyrics).apply()
                            currentLyrics = boundedLyrics
                        }
                    },
                    playbackSpeed = playbackSpeed,
                    sleepTimerMinutes = sleepTimerMinutes,
                    onSleepTimerChange = { minutes -> setSleepTimer(minutes) },
                    onPlaybackSpeedChange = { speed ->
                        val safeSpeed = LibraryLogic.boundedPlaybackSpeed(speed)
                        playbackSpeed = safeSpeed
                        preferences.edit().putFloat("playback_speed", safeSpeed).apply()
                        controller?.playbackParameters = PlaybackParameters(safeSpeed)
                    },
                    onProgressTick = {
                        val player = controller
                        positionMs = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                        durationMs = player?.duration?.takeIf { it > 0L } ?: 0L
                        refreshMostPlayedTrackIds()
                        if (!isPlaying || positionMs - lastPositionSavedMs >= 10_000L) {
                            preferences.edit().putLong("last_position_ms", positionMs).apply()
                            lastPositionSavedMs = positionMs
                        }
                    },
                    onSeek = { value -> controller?.seekTo(value) },
                    onNext = { controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() } },
                    onPrevious = { controller?.let { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() } },
                    onPlayQueueTrack = { index -> controller?.let { player ->
                        if (index in 0 until player.mediaItemCount) {
                            player.seekTo(index, 0L)
                            player.play()
                        }
                    } },
                    onRemoveQueueTrack = { index -> controller?.let { player ->
                        val currentIndex = player.currentMediaItemIndex
                        val queueIds = playbackQueue.map { it.id.toString() }
                        val remainingIds = LibraryLogic.removeUpcomingQueueItem(queueIds, index, currentIndex)
                        if (remainingIds.size != queueIds.size && index in 0 until player.mediaItemCount) {
                            player.removeMediaItem(index)
                            val knownTracks = tracks + onlineTracks
                            playbackQueue = remainingIds.mapNotNull { id -> knownTracks.firstOrNull { it.id.toString() == id } }
                        }
                    } },
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onShuffle = { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } },
                    onRepeat = { controller?.let { it.repeatMode = when (it.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF } } },
                    glassAlpha = glassAlpha,
                    glassRadius = glassRadius,
                    panelSpacing = panelSpacing,
                    onPanelSpacingChange = { spacing ->
                        panelSpacing = spacing
                        preferences.edit().putFloat("panel_spacing", spacing).apply()
                    },
                    showArtworkCard = showArtworkCard,
                    showRecentCard = showRecentCard,
                    homeCardOrder = homeCardOrder,
                    tabOrder = tabOrder,
                    onTabOrderChange = { order ->
                        tabOrder = order
                        preferences.edit().putString("tab_order", order.joinToString(",")).apply()
                    },
                    onHomeCardOrderChange = { order ->
                        homeCardOrder = order
                        preferences.edit().putString("home_card_order", order.joinToString(",")).apply()
                    },
                    onCardVisibilityChange = { artwork, recent ->
                        showArtworkCard = artwork
                        showRecentCard = recent
                        preferences.edit().putBoolean("show_artwork_card", artwork).putBoolean("show_recent_card", recent).apply()
                    },
                    onGlassChange = { alpha, radius ->
                        glassAlpha = alpha
                        glassRadius = radius
                        preferences.edit().putFloat("glass_alpha", alpha).putFloat("glass_radius", radius).apply()
                    },
                    bassStrength = bassStrength,
                    virtualizerStrength = virtualizerStrength,
                    reverbPreset = reverbPreset,
                    onEffectsChange = { bass, virtualizer, reverb ->
                        bassStrength = bass
                        virtualizerStrength = virtualizer
                        reverbPreset = reverb
                        preferences.edit().putFloat("bass_strength", bass).putFloat("virtualizer_strength", virtualizer).putInt("reverb_preset", reverb).apply()
                        sendAudioEffectsToService()
                    },
                    eqGains = eqGains,
                    eqFrequencies = eqFrequencies,
                    eqQs = eqQs,
                    eqTypes = eqTypes,
                    eqEnabled = eqEnabled,
                    compressorStrength = compressorStrength,
                    onCompressorChange = { value ->
                        compressorStrength = value
                        preferences.edit().putFloat("compressor_strength", value).apply()
                        sendEqToService()
                    },
                    onEqConfigChange = { gains, frequencies, qs, types, enabled ->
                        eqGains = gains
                        eqFrequencies = frequencies
                        eqQs = qs
                        eqTypes = types
                        eqEnabled = enabled
                        val editor = preferences.edit()
                        gains.forEachIndexed { index, value -> editor.putFloat("eq_$index", value) }
                        frequencies.forEachIndexed { index, value -> editor.putFloat("eq_frequency_$index", value) }
                        qs.forEachIndexed { index, value -> editor.putFloat("eq_q_$index", value) }
                        types.forEachIndexed { index, value -> editor.putString("eq_type_$index", value) }
                        enabled.forEachIndexed { index, value -> editor.putBoolean("eq_enabled_$index", value) }
                        editor.apply()
                        sendEqToService()
                    },
                    visualizerLevels = visualizerLevels,
                    onExportMp3 = { track, title, artist, album -> exportMp3Copy(track, title, artist, album) }
                )
            }
        }
        if (hasAudioPermission()) loadLocalTracks()
    }

    private fun readArtworkBytes(uri: Uri): ByteArray {
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("The selected artwork could not be opened.")
        return input.use { stream -> LibraryLogic.readLimitedBytes(stream, 16 * 1024 * 1024) }
    }

    private fun exportMp3Copy(track: LocalTrack, title: String, artist: String, album: String) {
        val mimeType = contentResolver.getType(track.uri)?.lowercase().orEmpty()
        val sourceName = track.uri.lastPathSegment.orEmpty().substringBefore('?').lowercase()
        val isFlac = mimeType in setOf("audio/flac", "audio/x-flac") || sourceName.endsWith(".flac")
        val isMp3 = mimeType == "audio/mpeg" || sourceName.endsWith(".mp3")
        if (!isFlac && !isMp3) {
            libraryMessage = "Embedded tag export supports MP3 and native FLAC files."
            return
        }
        pendingMp3Export = Mp3ExportRequest(track, title.trim(), artist.trim(), album.trim())
        val safeName = title.trim().ifBlank { track.title }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "AURALIS track" }
        taggedAudioExportLauncher.launch("$safeName.${if (isFlac) "flac" else "mp3"}")
    }

    private fun connectPlaybackService() {
        val token = SessionToken(this, ComponentName(this, MusicPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            // Activity recreation can race the asynchronous MediaController connection.
            // onDestroy() releases the future; don't attach a controller to a dead Activity.
            if (isFinishing || isDestroyed) return@addListener
            try {
                val connectedController = future.get()
                controller = connectedController
                connectedController.addListener(playerListener)
                isPlaying = connectedController.isPlaying
                shuffleEnabled = connectedController.shuffleModeEnabled
                repeatMode = connectedController.repeatMode
                connectedController.playbackParameters = PlaybackParameters(playbackSpeed)
                currentTrack = connectedController.currentMediaItem?.mediaId?.toLongOrNull()?.let { id ->
                    tracks.firstOrNull { it.id == id }
                }
                currentLyrics = LibraryLogic.boundedLyricsText(connectedController.currentMediaItem?.mediaId?.let { preferences.getString("lyrics_$it", "") }.orEmpty())
                refreshPlaybackQueue()
                sendEqToService()
                sendAudioEffectsToService()
            } catch (_: Exception) {
                if (!isDestroyed) {
                    libraryMessage = "Playback service could not connect. Restart the app and try again."
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun sendAudioEffectsToService() {
        sendBroadcast(Intent(MusicPlaybackService.ACTION_EQ_CHANGED).setPackage(packageName)
            .putExtra(MusicPlaybackService.EXTRA_BASS_STRENGTH, bassStrength)
            .putExtra(MusicPlaybackService.EXTRA_VIRTUALIZER_STRENGTH, virtualizerStrength)
            .putExtra(MusicPlaybackService.EXTRA_REVERB_PRESET, reverbPreset))
    }

    private fun sendEqToService() {
        sendBroadcast(Intent(MusicPlaybackService.ACTION_EQ_CHANGED).setPackage(packageName)
            .putExtra(MusicPlaybackService.EXTRA_EQ_GAINS, eqGains.toFloatArray())
            .putExtra(MusicPlaybackService.EXTRA_EQ_FREQUENCIES, eqFrequencies.toFloatArray())
            .putExtra(MusicPlaybackService.EXTRA_EQ_QS, eqQs.toFloatArray())
            .putExtra(MusicPlaybackService.EXTRA_EQ_TYPES, eqTypes.toTypedArray())
            .putExtra(MusicPlaybackService.EXTRA_EQ_ENABLED, eqEnabled.toBooleanArray())
            .putExtra(MusicPlaybackService.EXTRA_COMPRESSOR_STRENGTH, compressorStrength))
    }

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED

    private fun requestAudioAccess() {
        if (hasAudioPermission()) loadLocalTracks() else permissionLauncher.launch(audioPermission)
    }

    private fun loadLocalTracks() {
        libraryMessage = "Scanning music on this device…"
        lifecycleScope.launch {
            val (result, scanError) = withContext(Dispatchers.IO) {
                try {
                    val tracksFound = mutableListOf<LocalTrack>()
                    val genresByAudioId = mutableMapOf<Long, String>()
                    contentResolver.query(
                        MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME),
                        null, null, MediaStore.Audio.Genres.NAME
                    )?.use { genreCursor ->
                        val genreIdColumn = genreCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
                        val genreNameColumn = genreCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
                        while (genreCursor.moveToNext()) {
                            val genreId = genreCursor.getLong(genreIdColumn)
                            val genreName = genreCursor.getString(genreNameColumn)?.takeIf(String::isNotBlank) ?: "Unknown genre"
                            val membersUri = MediaStore.Audio.Genres.Members.getContentUri("external", genreId)
                            contentResolver.query(
                                membersUri,
                                arrayOf(MediaStore.Audio.Genres.Members.AUDIO_ID),
                                null, null, null
                            )?.use { memberCursor ->
                                val audioIdColumn = memberCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres.Members.AUDIO_ID)
                                while (memberCursor.moveToNext()) genresByAudioId[memberCursor.getLong(audioIdColumn)] = genreName
                            }
                        }
                    }
                    val projection = mutableListOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST,
                        MediaStore.Audio.Media.ALBUM,
                        MediaStore.Audio.Media.ALBUM_ID
                    ).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(MediaStore.Audio.Media.RELATIVE_PATH)
                        add(MediaStore.Audio.Media.DATA)
                    }.toTypedArray()
                    val cursor = contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                        null,
                        "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
                    ) ?: return@withContext Pair(emptyList<LocalTrack>(), "Android could not read the music library. Try scanning again.")

                    cursor.use {
                        val idCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        val titleCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                        val artistCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                        val albumCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                        val albumIdCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                        val relativePathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) it.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                        val dataPathCol = it.getColumnIndex(MediaStore.Audio.Media.DATA)
                        while (it.moveToNext()) {
                            val id = it.getLong(idCol)
                            val folderPath = when {
                                relativePathCol >= 0 -> it.getString(relativePathCol)
                                dataPathCol >= 0 -> it.getString(dataPathCol)?.substringBeforeLast('/', "")
                                else -> null
                            }?.trimEnd('/')?.takeIf(String::isNotBlank) ?: "Unknown folder"
                            val defaultTitle = it.getString(titleCol)?.takeIf(String::isNotBlank) ?: "Unknown title"
                            val defaultArtist = it.getString(artistCol)?.takeUnless { artist -> artist.isNullOrBlank() || artist == "<unknown>" } ?: "Unknown artist"
                            val defaultAlbum = it.getString(albumCol)?.takeIf(String::isNotBlank) ?: "Unknown album"
                            tracksFound += LocalTrack(
                                id,
                                LibraryLogic.boundedTrackMetadata(preferences.getString("track_title_$id", defaultTitle), defaultTitle, 160),
                                LibraryLogic.boundedTrackMetadata(preferences.getString("track_artist_$id", defaultArtist), defaultArtist, 120),
                                LibraryLogic.boundedTrackMetadata(preferences.getString("track_album_$id", defaultAlbum), defaultAlbum, 120),
                                preferences.getString("track_artwork_$id", null)?.let(Uri::parse)
                                    ?: it.getLong(albumIdCol).takeIf { albumId -> albumId > 0 }?.let {
                                        Uri.parse("content://media/external/audio/albumart/$it")
                                    },
                                Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()),
                                folderPath,
                                genresByAudioId[id] ?: "Unknown genre",
                                it.getLong(albumIdCol)
                            )
                        }
                    }
                    Pair(tracksFound, null)
                } catch (_: SecurityException) {
                    Pair(emptyList<LocalTrack>(), "Audio access was removed. Allow music access in Android settings, then scan again.")
                } catch (_: Exception) {
                    Pair(emptyList<LocalTrack>(), "The music library could not be scanned. Please try again.")
                }
            }

            if (scanError != null) {
                libraryMessage = scanError
                return@launch
            }
            tracks.clear()
            tracks.addAll(result)
            tracks.addAll(onlineTracks)
            refreshMostPlayedTrackIds()
            refreshPlaybackQueue()
            libraryMessage = if (result.isEmpty()) {
                "No music found. Add audio files and scan again."
            } else {
                "${result.size} tracks found on this device."
            }
            currentTrack = controller?.currentMediaItem?.mediaId?.toLongOrNull()?.let { id ->
                tracks.firstOrNull { it.id == id }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val pendingIndex = pendingPlaybackIndex
        if (pendingIndex != null) {
            outState.putBoolean(STATE_PENDING_PLAYBACK, true)
            outState.putInt(STATE_PENDING_PLAYBACK_INDEX, pendingIndex)
            outState.putString(STATE_PENDING_PLAYBACK_PLAYLIST, pendingPlaybackPlaylist)
            pendingPlaybackQueueIds?.let { outState.putLongArray(STATE_PENDING_PLAYBACK_QUEUE_IDS, it) }
        }
    }

    private fun streamId(url: String): Long = LibraryLogic.streamMediaId(url)

    private fun loadSavedStreams() {
        val storedPreferences = preferences.getStringSet("online_streams", emptySet())?.toSet() ?: emptySet()
        val stored = LibraryLogic.boundedSavedStreams(storedPreferences)
        // Normalize older or externally modified preference sets so every app surface shares the same cap.
        if (stored != storedPreferences) {
            preferences.edit().putStringSet("online_streams", stored).apply()
        }
        stored.forEach { encoded ->
            if (encoded.length > 4096) return@forEach
            try {
                val decoded = String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8)
                val parts = decoded.split("\n", limit = 2)
                if (parts.size == 2) {
                    val title = parts[0].trim().take(80)
                    val url = parts[1].trim()
                    if (title.isNotBlank() && url.length <= 2048) {
                        val uri = Uri.parse(url)
                        if (LibraryLogic.isAllowedHttpsStream(uri.scheme, uri.host, url.length)) {
                            onlineTracks.add(LocalTrack(streamId(url), title, "Online stream", "Stream", null, uri))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        tracks.addAll(onlineTracks)
    }

    private fun addStream(rawTitle: String, rawUrl: String): Boolean {
        val title = rawTitle.trim().take(80)
        val url = rawUrl.trim()
        val uri = try { Uri.parse(url) } catch (_: Exception) { return false }
        if (title.isBlank() || !LibraryLogic.isAllowedHttpsStream(uri.scheme, uri.host, url.length)) return false
        if (onlineTracks.any { it.uri.toString() == url } || onlineTracks.size >= 200) return false
        val track = LocalTrack(streamId(url), title, "Online stream", "Stream", null, uri)
        onlineTracks.add(track)
        val encoded = Base64.encodeToString("$title\n$url".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val saved = LibraryLogic.boundedSavedStreams(
            preferences.getStringSet("online_streams", emptySet()) ?: emptySet()
        ).toMutableSet()
        saved.add(encoded)
        preferences.edit().putStringSet("online_streams", LibraryLogic.boundedSavedStreams(saved)).apply()
        if (hasAudioPermission()) loadLocalTracks() else tracks.add(track)
        return true
    }

    private fun createPlaylist(rawName: String) {
        val name = rawName.trim().take(32)
        if (!LibraryLogic.canCreatePlaylist(name, playlistNames.toSet())) return
        playlistNames = (playlistNames + name).sorted()
        preferences.edit().putStringSet("playlist_names", playlistNames.toSet()).apply()
        playlistRevision++
    }

    private fun addToPlaylist(index: Int, name: String) {
        val track = tracks.getOrNull(index) ?: return
        if (name.isBlank() || name !in playlistNames) return
        val key = "playlist_$name"
        val ids = LibraryLogic.boundedPreferenceStrings(
            preferences.getStringSet(key, emptySet()) ?: emptySet()
        ).toMutableSet()
        ids.add(track.id.toString())
        preferences.edit().putStringSet(key, LibraryLogic.boundedPreferenceStrings(ids)).apply()
        playlistRevision++
    }

    private fun renamePlaylist(oldName: String, rawNewName: String) {
        val newName = rawNewName.trim()
        if (!LibraryLogic.canRenamePlaylist(oldName, newName, playlistNames.toSet())) return
        val ids = LibraryLogic.boundedPreferenceStrings(
            preferences.getStringSet("playlist_$oldName", emptySet()) ?: emptySet()
        )
        preferences.edit()
            .remove("playlist_$oldName")
            .putStringSet("playlist_$newName", ids)
            .putStringSet("playlist_names", (playlistNames - oldName + newName).toSet())
            .apply()
        playlistNames = (playlistNames - oldName + newName).sorted()
        playlistRevision++
    }

    private fun deletePlaylist(name: String) {
        if (name !in playlistNames) return
        preferences.edit()
            .remove("playlist_$name")
            .putStringSet("playlist_names", (playlistNames - name).toSet())
            .apply()
        playlistNames = playlistNames - name
        playlistRevision++
    }

    private fun updateAuralisWidgets() {
        val manager = AppWidgetManager.getInstance(this)
        val component = ComponentName(this, AuralisWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isNotEmpty()) {
            sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .setComponent(component)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
    }

    private fun setSleepTimer(minutes: Int) {
        sleepTimerMinutes = minutes.coerceIn(0, 180)
        sendBroadcast(
            Intent(MusicPlaybackService.ACTION_SLEEP_TIMER)
                .setPackage(packageName)
                .putExtra(MusicPlaybackService.EXTRA_SLEEP_TIMER_MINUTES, sleepTimerMinutes)
        )
    }

    private fun refreshPlaybackQueue() {
        val player = controller ?: return
        val knownTracks = tracks + onlineTracks
        playbackQueue = (0 until player.mediaItemCount).mapNotNull { index ->
            player.getMediaItemAt(index).mediaId.toLongOrNull()?.let { id ->
                knownTracks.firstOrNull { it.id == id }
            }
        }
        currentQueueIndex = LibraryLogic.restoredQueueIndex(
            playbackQueue.map { it.id.toString() },
            player.currentMediaItem?.mediaId,
            player.currentMediaItemIndex
        )
    }

    private fun pickTrackArtwork(trackId: Long) {
        pendingArtworkTrackId = trackId
        artworkPicker.launch(arrayOf("image/*"))
    }

    private fun saveTrackMetadata(index: Int, rawTitle: String, rawArtist: String, rawAlbum: String) {
        val track = tracks.getOrNull(index) ?: return
        val updated = track.copy(
            title = LibraryLogic.boundedTrackMetadata(rawTitle, track.title, 160),
            artist = LibraryLogic.boundedTrackMetadata(rawArtist, track.artist, 120),
            album = LibraryLogic.boundedTrackMetadata(rawAlbum, track.album, 120)
        )
        tracks[index] = updated
        playbackQueue = playbackQueue.map { queued -> if (queued.id == track.id) updated else queued }
        preferences.edit()
            .putString("track_title_${track.id}", updated.title)
            .putString("track_artist_${track.id}", updated.artist)
            .putString("track_album_${track.id}", updated.album)
            .apply()
        if (currentTrack?.id == track.id) {
            currentTrack = updated
            controller?.let { player ->
                val currentItem = player.currentMediaItem
                if (currentItem?.mediaId == track.id.toString()) {
                    val metadata = currentItem.mediaMetadata.buildUpon()
                        .setTitle(updated.title)
                        .setArtist(updated.artist)
                        .setAlbumTitle(updated.album)
                        .build()
                    player.replaceMediaItem(
                        player.currentMediaItemIndex,
                        currentItem.buildUpon().setMediaMetadata(metadata).build()
                    )
                }
            }
            preferences.edit().putString("widget_track_title", updated.title).apply()
            updateAuralisWidgets()
        }
    }

    private fun removeFromPlaylist(index: Int, name: String) {
        val track = tracks.getOrNull(index) ?: return
        if (name.isBlank() || name !in playlistNames) return
        val key = "playlist_$name"
        val ids = LibraryLogic.boundedPreferenceStrings(
            preferences.getStringSet(key, emptySet()) ?: emptySet()
        ).toMutableSet()
        ids.remove(track.id.toString())
        preferences.edit().putStringSet(key, LibraryLogic.boundedPreferenceStrings(ids)).apply()
        playlistRevision++
    }

    private fun toggleFavorite(id: Long) {
        val key = id.toString()
        favoriteTrackIds = LibraryLogic.boundedPreferenceStrings(
            if (key in favoriteTrackIds) favoriteTrackIds - key else favoriteTrackIds + key
        )
        preferences.edit().putStringSet("favorite_track_ids", favoriteTrackIds).apply()
    }

    private fun refreshMostPlayedTrackIds() {
        val ranked = LibraryLogic.rankedMostPlayedIds(
            tracks.associate { track ->
                track.id.toString() to preferences.getInt("track_play_count_${track.id}", 0)
            }
        )
        if (ranked != mostPlayedTrackIds) mostPlayedTrackIds = ranked
    }

    private fun recordRecentTrack(track: LocalTrack) {
        val id = track.id.toString()
        recentTrackIds = LibraryLogic.updatedRecentIds(id, recentTrackIds)
        preferences.edit().putString("recent_track_ids", recentTrackIds.joinToString(",")).apply()
    }

    private fun playTrack(index: Int, playlist: String? = null, selectedQueueIds: List<Long>? = null) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !preferences.getBoolean("notification_permission_prompted", false)
        ) {
            // Ask only in response to an explicit play action, never at app launch.
            // A denial must not block playback; resume the requested action either way.
            preferences.edit().putBoolean("notification_permission_prompted", true).apply()
            pendingPlaybackIndex = index
            pendingPlaybackPlaylist = playlist
            pendingPlaybackQueueIds = selectedQueueIds?.toLongArray()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val player = controller ?: return
        val selectedTrack = tracks.getOrNull(index) ?: return
        val queueTracks = selectedQueueIds?.let { ids ->
            LibraryLogic.selectedQueue(tracks.map { it.id.toString() }, ids.map { it.toString() })
                .mapNotNull { id -> tracks.firstOrNull { it.id.toString() == id } }
        } ?: run {
                val queueIds = if (playlist.isNullOrBlank()) tracks.map { it.id.toString() }
                    else LibraryLogic.playlistQueue(tracks.map { it.id.toString() }, playlistContents[playlist] ?: emptySet())
                val queueIdSet = queueIds.toSet()
                tracks.filter { it.id.toString() in queueIdSet }
            }
        val queueIndex = queueTracks.indexOfFirst { it.id == selectedTrack.id }
        if (queueIndex < 0) return
        playbackQueue = queueTracks
        currentQueueIndex = queueIndex
        preferences.edit()
            .putString("last_queue_ids", queueTracks.joinToString(",") { it.id.toString() })
            .putInt("last_queue_index", queueIndex)
            .apply()
        val items = queueTracks.map { track ->
            MediaItem.Builder().setMediaId(track.id.toString()).setUri(track.uri).setMediaMetadata(
                MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album).setArtworkUri(track.artworkUri).build()
            ).build()
        }
        recordRecentTrack(selectedTrack)
        player.setMediaItems(items, queueIndex, 0L)
        player.prepare()
        player.play()
        currentTrack = tracks[index]
        preferences.edit().putString("widget_track_title", selectedTrack.title).apply()
        updateAuralisWidgets()
    }

    override fun onDestroy() {
        try { unregisterReceiver(sleepTimerFinishedReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(visualizerUpdateReceiver) } catch (_: Exception) {}
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}


@Composable
private fun PlayerScreen(
    track: LocalTrack?, isPlaying: Boolean, positionMs: Long, durationMs: Long,
    onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit, onSeek: (Long) -> Unit, onPlayQueueTrack: (Int) -> Unit, onRemoveQueueTrack: (Int) -> Unit,
    queueTracks: List<LocalTrack>, currentQueueIndex: Int, playbackSpeed: Float, onPlaybackSpeedChange: (Float) -> Unit,
    sleepTimerMinutes: Int, onSleepTimerChange: (Int) -> Unit,
    lyricsText: String, onSaveLyrics: (String) -> Unit,
    shuffleEnabled: Boolean, repeatMode: Int, onShuffle: () -> Unit, onRepeat: () -> Unit
) {
    val safeCurrentQueueIndex = currentQueueIndex.takeIf { it in queueTracks.indices && queueTracks[it].id == track?.id } ?: queueTracks.indexOfFirst { it.id == track?.id }
    val upcomingTracks = if (safeCurrentQueueIndex >= 0) queueTracks.drop(safeCurrentQueueIndex + 1) else queueTracks
    var showFullQueue by remember { mutableStateOf(false) }
    // Expanded lyrics belong to the current track; reset the disclosure state on track changes.
    var showAllLyrics by remember(track?.id) { mutableStateOf(false) }
    val visibleQueueTracks = if (showFullQueue) upcomingTracks else upcomingTracks.take(8)
    val timedLyrics = remember(lyricsText) { LibraryLogic.parseTimedLyrics(lyricsText) }
    val activeLyricIndex = timedLyrics.indexOfLast { it.timestampMs <= positionMs }
    val adaptiveAccent = LocalAdaptiveAccent.current
    val adaptiveSecondary = LocalAdaptiveSecondaryAccent.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compactWidth = maxWidth < 360.dp
        val artworkHeight = (maxHeight * if (compactWidth) 0.23f else 0.28f).coerceIn(if (compactWidth) 120.dp else 150.dp, if (compactWidth) 190.dp else 250.dp)
        val sectionGap = if (compactWidth) 10.dp else 18.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (compactWidth) 2.dp else 0.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Text("NOW PLAYING", color = adaptiveAccent, fontSize = 11.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(sectionGap))
        AlbumArtwork(track?.artworkUri, Modifier.fillMaxWidth().height(artworkHeight))
        Spacer(Modifier.height(sectionGap))
        Text(track?.title ?: "Nothing playing", color = Color.White, fontSize = if (compactWidth) 18.sp else 21.sp, maxLines = 2)
        Text(track?.artist ?: "Choose a track from your Library", color = Color(0xFF9DA9C2), fontSize = 13.sp)
        Slider(modifier = Modifier.semantics { contentDescription = "Playback position" }, value = positionMs.coerceIn(0L, durationMs.coerceAtLeast(1L)).toFloat(), onValueChange = { onSeek(it.toLong()) }, valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(), enabled = durationMs > 0L)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(positionMs), color = Color(0xFF8995AE), fontSize = 10.sp)
            Text(formatTime(durationMs), color = Color(0xFF8995AE), fontSize = 10.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onShuffle) {
                Text(if (shuffleEnabled) "SHUFFLE ON" else "SHUFFLE", color = if (shuffleEnabled) adaptiveAccent else Color(0xFF9BA6BE))
            }
            TextButton(onClick = onPrevious) { Text(if (compactWidth) "PREV" else "PREVIOUS", color = Color.White, fontSize = if (compactWidth) 10.sp else 14.sp) }
            Box(
                Modifier
                    .size(if (compactWidth) 48.dp else 58.dp)
                    .background(Brush.linearGradient(listOf(adaptiveAccent, adaptiveSecondary)), RoundedCornerShape(20.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(20.dp))
                    .clickable(role = Role.Button, onClickLabel = if (isPlaying) "Pause playback" else "Resume playback", onClick = onToggle),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                Text(if (isPlaying) "Ⅱ" else "▶", color = Color(0xFF080B14), fontSize = 24.sp)
            }
            TextButton(onClick = onNext) { Text("NEXT", color = Color.White, fontSize = if (compactWidth) 10.sp else 14.sp) }
            TextButton(onClick = onRepeat) {
                Text(
                    when (repeatMode) {
                        Player.REPEAT_MODE_ALL -> "REPEAT ALL"
                        Player.REPEAT_MODE_ONE -> "REPEAT ONE"
                        else -> "REPEAT OFF"
                    },
                    color = if (repeatMode == Player.REPEAT_MODE_OFF) Color(0xFF9BA6BE) else adaptiveAccent
                )
            }
        }
        Spacer(Modifier.height(sectionGap))
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("PLAYBACK SPEED", color = adaptiveAccent, fontSize = 11.sp, letterSpacing = 1.5.sp)
            Spacer(Modifier.weight(1f))
            Text(String.format(java.util.Locale.US, "%.2fx", playbackSpeed), color = Color.White, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { speed ->
                FilterChip(selected = playbackSpeed == speed, onClick = { onPlaybackSpeedChange(speed) },
                    label = { Text(String.format(java.util.Locale.US, "%.2fx", speed)) })
            }
        }
        var showLyricsEditor by remember { mutableStateOf(false) }
        var lyricsDraft by remember(lyricsText) { mutableStateOf(lyricsText) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("LYRICS", color = adaptiveAccent, fontSize = 11.sp, letterSpacing = 1.5.sp)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { lyricsDraft = lyricsText; showLyricsEditor = true }) {
                Text(if (lyricsText.isBlank()) "ADD LYRICS" else "EDIT LYRICS", color = adaptiveAccent)
            }
        }
        if (lyricsText.isBlank()) {
            Text("Add synced or plain-text lyrics for this track. Lyrics are saved on this device.",
                color = Color(0xFF9DA9C2), fontSize = 11.sp)
        } else if (timedLyrics.isNotEmpty()) {
            GlassPanel {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    timedLyrics.take(if (showAllLyrics) timedLyrics.size else 12).forEachIndexed { index, line ->
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Seek to ${formatTime(line.timestampMs)}", onClick = { onSeek(line.timestampMs) }).padding(vertical = 3.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Text(
                                formatTime(line.timestampMs),
                                color = if (index == activeLyricIndex) adaptiveAccent else Color(0xFF77839D),
                                fontSize = 9.sp,
                                modifier = Modifier.width(42.dp)
                            )
                            Text(
                                line.text,
                                color = if (index == activeLyricIndex) Color.White else Color(0xFF9DA9C2),
                                fontSize = if (index == activeLyricIndex) 15.sp else 13.sp,
                                fontWeight = if (index == activeLyricIndex) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            if (timedLyrics.size > 12) TextButton(onClick = { showAllLyrics = !showAllLyrics }) {
                Text(if (showAllLyrics) "SHOW LESS LYRICS" else "SHOW ALL ${timedLyrics.size} LINES", color = adaptiveAccent)
            }
        } else {
            GlassPanel {
                Text(lyricsText, color = Color(0xFFE4EAF5), fontSize = 13.sp, maxLines = if (showAllLyrics) Int.MAX_VALUE else 8, overflow = TextOverflow.Ellipsis)
            }
            if (lyricsText.lineSequence().count() > 8) TextButton(onClick = { showAllLyrics = !showAllLyrics }) {
                Text(if (showAllLyrics) "SHOW LESS LYRICS" else "SHOW FULL LYRICS", color = adaptiveAccent)
            }
        }
        if (showLyricsEditor) {
            AlertDialog(
                onDismissRequest = { showLyricsEditor = false },
                title = { Text("Track lyrics") },
                text = {
                    OutlinedTextField(
                        value = lyricsDraft,
                        onValueChange = { if (it.length <= LibraryLogic.MAX_LYRICS_CHARACTERS) lyricsDraft = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                        placeholder = { Text("Paste or type lyrics you have permission to store…") },
                        minLines = 6
                    )
                },
                confirmButton = {
                    TextButton(onClick = { onSaveLyrics(lyricsDraft); showLyricsEditor = false }) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { showLyricsEditor = false }) { Text("Cancel") }
                }
            )
        }
        Spacer(Modifier.height(sectionGap))
        Text("SLEEP TIMER", color = adaptiveAccent, fontSize = 11.sp, letterSpacing = 1.5.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 15, 30, 45, 60).forEach { minutes ->
                FilterChip(
                    selected = sleepTimerMinutes == minutes,
                    onClick = { onSleepTimerChange(minutes) },
                    label = { Text(if (minutes == 0) "Off" else "${minutes}m") }
                )
            }
        }
        if (sleepTimerMinutes > 0) {
            Text("Playback will pause in about ${sleepTimerMinutes} minutes.", color = Color(0xFF9DA9C2), fontSize = 10.sp)
        }
        var customSleepTimer by remember(sleepTimerMinutes) {
            mutableFloatStateOf(sleepTimerMinutes.coerceIn(5, 180).toFloat())
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("CUSTOM DURATION", color = Color(0xFF9DA9C2), fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            Text("${customSleepTimer.toInt()} min", color = Color.White, fontSize = 11.sp)
            TextButton(onClick = { onSleepTimerChange(customSleepTimer.toInt()) }) {
                Text("SET", color = adaptiveAccent)
            }
        }
        Slider(
            modifier = Modifier.semantics { contentDescription = "Custom sleep timer duration in minutes" },
            value = customSleepTimer,
            onValueChange = { customSleepTimer = it },
            valueRange = 5f..180f,
            steps = 34
        )
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("UP NEXT", color = adaptiveAccent, fontSize = 11.sp, letterSpacing = 2.sp)
            Spacer(Modifier.weight(1f))
            Text("${upcomingTracks.size} TRACKS", color = Color(0xFF8995AE), fontSize = 9.sp)
        }
        if (upcomingTracks.isEmpty()) {
            Text(if (queueTracks.isEmpty()) "Play a song from your Library to build the queue." else "The queue has no more upcoming tracks.", color = Color(0xFF9DA9C2), fontSize = 12.sp)
        } else {
            visibleQueueTracks.forEachIndexed { index, queuedTrack ->
                GlassPanel {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Play ${queuedTrack.title}", onClick = { onPlayQueueTrack(currentQueueIndex + index + 1) }), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        AlbumArtwork(queuedTrack.artworkUri, Modifier.size(42.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(queuedTrack.title, color = Color.White, maxLines = 1, fontSize = 13.sp)
                            Text(queuedTrack.artist, color = Color(0xFF9DA9C2), maxLines = 1, fontSize = 10.sp)
                        }
                        Text("#${index + 1}", color = Color(0xFF8995AE), fontSize = 9.sp)
                        TextButton(
                            modifier = Modifier.semantics {
                                contentDescription = "Remove ${queuedTrack.title} from the upcoming queue"
                            },
                            onClick = { onRemoveQueueTrack(currentQueueIndex + index + 1) }
                        ) {
                            Text("REMOVE", color = Color(0xFFFFB4AB), fontSize = 9.sp)
                        }
                    }
                }
            }
            if (upcomingTracks.size > 8) {
                TextButton(onClick = { showFullQueue = !showFullQueue }) {
                    Text(if (showFullQueue) "SHOW LESS" else "SHOW ALL ${upcomingTracks.size} TRACKS", color = adaptiveAccent)
                }
            }
        }
        }
    }
}

@Composable
private fun EqualizerScreen(
    gains: List<Float>, frequencies: List<Float>, qs: List<Float>, types: List<String>, enabled: List<Boolean>,
    onConfigChange: (List<Float>, List<Float>, List<Float>, List<String>, List<Boolean>) -> Unit
) {
    val labels = listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "6k", "8k", "12k", "16k")
    val adaptiveAccent = LocalAdaptiveAccent.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("12-BAND EQUALIZER", color = adaptiveAccent, fontSize = 11.sp, letterSpacing = 2.sp)
        Text("Adjust each frequency from -12 dB to +12 dB", color = Color(0xFF9DA9C2), fontSize = 11.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { onConfigChange(List(12) { 0f }, frequencies, qs, types, List(12) { true }) }) {
                Text("RESET FLAT", color = adaptiveAccent)
            }
        }
        val presets = listOf(
            "Flat" to List(12) { 0f },
            "Bass" to listOf(5f, 4f, 3f, 1.5f, 0f, -1f, -1f, 0f, 1f, 1.5f, 2f, 2f),
            "Vocal" to listOf(-2f, -1f, 0f, 1f, 2f, 3f, 3f, 2f, 1f, 0f, -1f, -1f),
            "Bright" to listOf(-1f, -1f, -1f, 0f, 1f, 1f, 2f, 3f, 3f, 2f, 2f, 1f),
            "Warm" to listOf(3f, 2f, 1f, 1f, 0f, -1f, -1f, 0f, 1f, 1f, 0f, -1f)
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            presets.forEach { (name, values) ->
                FilterChip(
                    selected = gains == values,
                    onClick = { onConfigChange(values, frequencies, qs, types, List(12) { true }) },
                    label = { Text(name) }
                )
            }
        }
        GlassPanel {
            gains.forEachIndexed { index, gain ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(labels[index], color = Color(0xFFB8C2D8), fontSize = 11.sp, modifier = Modifier.width(34.dp))
                    Checkbox(
                        checked = enabled.getOrElse(index) { true },
                        onCheckedChange = { checked ->
                            val updated = enabled.toMutableList().also { it[index] = checked }
                            onConfigChange(gains, frequencies, qs, types, updated)
                        },
                        modifier = Modifier.size(32.dp)
                    )
                    Slider(
                        modifier = Modifier.weight(1f).semantics { contentDescription = "${labels[index]} Hz equalizer gain in decibels" },
                        value = gain.coerceIn(-12f, 12f),
                        onValueChange = { value ->
                            val updated = gains.toMutableList().also { it[index] = value }
                            onConfigChange(updated, frequencies, qs, types, enabled)
                        },
                        valueRange = -12f..12f,
                        enabled = enabled.getOrElse(index) { true }
                    )
                    Text(String.format(java.util.Locale.US, "%+.1f", gain), color = if (enabled.getOrElse(index) { true }) Color.White else Color(0xFF69748A), fontSize = 10.sp, modifier = Modifier.width(42.dp))
                }
            }
        }
    }
}

private enum class AuralisTab(val label: String) { HOME("Home"), LIBRARY("Library"), PLAYER("Player"), EQUALIZER("Equalizer"), AUDIO_LAB("Audio Lab"), CUSTOMIZE("Settings") }

@Composable
private fun AuralisApp(
    tracks: List<LocalTrack>, currentTrack: LocalTrack?, isPlaying: Boolean, libraryMessage: String,
    onScan: () -> Unit, onPlay: (Int, String?, List<Long>?) -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit,
    positionMs: Long, durationMs: Long, onProgressTick: () -> Unit, onSeek: (Long) -> Unit, onPlayQueueTrack: (Int) -> Unit, onRemoveQueueTrack: (Int) -> Unit,
    queueTracks: List<LocalTrack>, currentQueueIndex: Int, playbackSpeed: Float, onPlaybackSpeedChange: (Float) -> Unit,
    sleepTimerMinutes: Int, onSleepTimerChange: (Int) -> Unit,
    lyricsText: String, onSaveLyrics: (String) -> Unit,
    playlistNames: List<String>, playlistContents: Map<String, Set<String>>, favoriteTrackIds: Set<String>, mostPlayedTrackIds: List<String>, onToggleFavorite: (Long) -> Unit,
    onEditTrack: (Int, String, String, String) -> Unit,
    onPickArtwork: (Long) -> Unit,
    onCreatePlaylist: (String) -> Unit, onRenamePlaylist: (String, String) -> Unit, onDeletePlaylist: (String) -> Unit, onAddToPlaylist: (Int, String) -> Unit, onRemoveFromPlaylist: (Int, String) -> Unit, onAddStream: (String, String) -> Boolean,
    recentTracks: List<LocalTrack>, recentTrackIds: List<String>,
    shuffleEnabled: Boolean, repeatMode: Int, onShuffle: () -> Unit, onRepeat: () -> Unit,
    glassAlpha: Float, glassRadius: Float, onGlassChange: (Float, Float) -> Unit,
    panelSpacing: Float, onPanelSpacingChange: (Float) -> Unit,
    showArtworkCard: Boolean, showRecentCard: Boolean, onCardVisibilityChange: (Boolean, Boolean) -> Unit,
    homeCardOrder: List<String>, onHomeCardOrderChange: (List<String>) -> Unit,
    tabOrder: List<String>, onTabOrderChange: (List<String>) -> Unit,
    bassStrength: Float, virtualizerStrength: Float, reverbPreset: Int,
    onEffectsChange: (Float, Float, Int) -> Unit,
    eqGains: List<Float>, eqFrequencies: List<Float>, eqQs: List<Float>, eqTypes: List<String>, eqEnabled: List<Boolean>,
    compressorStrength: Float, onCompressorChange: (Float) -> Unit,
    onEqConfigChange: (List<Float>, List<Float>, List<Float>, List<String>, List<Boolean>) -> Unit,
    visualizerLevels: List<Float> = emptyList(),
    onExportMp3: (LocalTrack, String, String, String) -> Unit = { _, _, _, _ -> }
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var selectedTab by remember { mutableStateOf(AuralisTab.HOME) }
    val adaptivePaletteCache = remember { LruCache<String, AdaptiveThemeRgb>(48) }
    var adaptiveTheme by remember { mutableStateOf(LibraryLogic.DEFAULT_ADAPTIVE_THEME) }
    val currentArtworkUri = currentTrack?.artworkUri
    LaunchedEffect(currentArtworkUri) {
        if (currentArtworkUri == null) {
            adaptiveTheme = LibraryLogic.DEFAULT_ADAPTIVE_THEME
        } else {
            val cacheKey = currentArtworkUri.toString()
            val cached = adaptivePaletteCache.get(cacheKey)
            if (cached != null) {
                adaptiveTheme = cached
            } else {
                val extracted = extractAdaptiveThemeFromUri(context, currentArtworkUri)
                if (extracted != null) {
                    adaptivePaletteCache.put(cacheKey, extracted)
                    adaptiveTheme = extracted
                } else {
                    adaptiveTheme = LibraryLogic.DEFAULT_ADAPTIVE_THEME
                }
            }
        }
    }
    val animatedPrimaryAccent by animateColorAsState(
        targetValue = Color(adaptiveTheme.primaryAccentRgb),
        animationSpec = tween(durationMillis = 550),
        label = "adaptivePrimaryAccent"
    )
    val animatedSecondaryAccent by animateColorAsState(
        targetValue = Color(adaptiveTheme.secondaryAccentRgb),
        animationSpec = tween(durationMillis = 550),
        label = "adaptiveSecondaryAccent"
    )
    val animatedBackgroundTint by animateColorAsState(
        targetValue = Color(adaptiveTheme.backgroundTintRgb),
        animationSpec = tween(durationMillis = 650),
        label = "adaptiveBackgroundTint"
    )
    val dynamicColorScheme = remember(animatedPrimaryAccent, animatedSecondaryAccent) {
        AuralisDarkColorScheme.copy(
            primary = animatedPrimaryAccent,
            onPrimary = Color(0xFF07131B),
            primaryContainer = lerp(Color(0xFF161D2E), animatedPrimaryAccent, 0.26f),
            onPrimaryContainer = Color(0xFFF3F6FC),
            secondary = animatedSecondaryAccent,
            onSecondary = Color(0xFF0B0D18),
            secondaryContainer = lerp(Color(0xFF1A1D30), animatedSecondaryAccent, 0.28f),
            onSecondaryContainer = Color(0xFFF3F6FC),
            tertiary = animatedPrimaryAccent
        )
    }
    LaunchedEffect(isPlaying, currentTrack) {
        if (isPlaying) {
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                onProgressTick()
                delay(500)
            }
        } else onProgressTick()
    }
    val background = Brush.verticalGradient(
        listOf(
            animatedBackgroundTint,
            Color(0xFF0A0B12),
            lerp(Color(0xFF0E121E), animatedBackgroundTint, 0.45f)
        )
    )
    MaterialTheme(colorScheme = dynamicColorScheme) {
        CompositionLocalProvider(
            LocalGlassAlpha provides glassAlpha.coerceIn(0.04f, 0.24f),
            LocalGlassRadius provides glassRadius.coerceIn(10f, 32f).dp,
            LocalGlassSpacing provides panelSpacing.dp,
            LocalAdaptiveAccent provides animatedPrimaryAccent,
            LocalAdaptiveSecondaryAccent provides animatedSecondaryAccent
        ) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF0A0B12)) {
                BoxWithConstraints(Modifier.fillMaxSize().background(background)) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(
                                        animatedPrimaryAccent.copy(alpha = 0.12f),
                                        animatedSecondaryAccent.copy(alpha = 0.05f),
                                        Color.Transparent
                                    ),
                                    radius = 950f
                                )
                            )
                    )
                    val compactWidth = maxWidth < 360.dp
                    val horizontalInset = if (compactWidth) 12.dp else 18.dp
                    val verticalInset = if (compactWidth) 10.dp else 14.dp
                    Column(Modifier.fillMaxSize().padding(horizontal = horizontalInset, vertical = verticalInset)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(if (compactWidth) 36.dp else 42.dp)
                                .background(
                                    Brush.linearGradient(listOf(animatedPrimaryAccent, animatedSecondaryAccent)),
                                    RoundedCornerShape(15.dp)
                                )
                                .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(15.dp)),
                            contentAlignment = androidx.compose.ui.Alignment.Center
                        ) {
                            Text("A", color = Color(0xFF080B14), fontSize = 25.sp)
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text("AURALIS", color = Color.White, fontSize = if (compactWidth) 18.sp else 21.sp, letterSpacing = 3.sp)
                            Text("YOUR SOUND. YOUR SPACE.", color = Color(0xFF9AA5C0), fontSize = 9.sp, letterSpacing = 1.5.sp)
                        }
                        Box(
                            Modifier
                                .background(Color(0xFF141827).copy(alpha = 0.85f), RoundedCornerShape(50.dp))
                                .border(
                                    1.dp,
                                    if (isPlaying) animatedPrimaryAccent.copy(alpha = 0.36f) else Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(50.dp)
                                )
                                .padding(horizontal = 11.dp, vertical = 7.dp)
                        ) {
                            Text(if (isPlaying) "●  PLAYING" else "●  READY", color = if (isPlaying) animatedPrimaryAccent else Color(0xFF9AA5C0), fontSize = 9.sp)
                        }
                    }
                    Spacer(Modifier.height(if (compactWidth) 12.dp else 20.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .background(Color(0xFF121624).copy(alpha = 0.84f), RoundedCornerShape(18.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
                            .padding(if (compactWidth) 3.dp else 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        tabOrder.mapNotNull { key -> AuralisTab.entries.firstOrNull { it.name == key } }.forEach { tab ->
                            val selected = selectedTab == tab
                            val activeTabStart = lerp(Color(0xFF212640), animatedSecondaryAccent, 0.32f)
                            val activeTabEnd = lerp(Color(0xFF1B2337), animatedPrimaryAccent, 0.24f)
                            Column(
                                Modifier
                                    .width(if (compactWidth) 60.dp else 66.dp)
                                    .background(
                                        if (selected) Brush.linearGradient(listOf(activeTabStart, activeTabEnd))
                                        else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)),
                                        RoundedCornerShape(14.dp)
                                    )
                                    .then(
                                        if (selected) Modifier.border(1.dp, animatedPrimaryAccent.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
                                        else Modifier
                                    )
                                    .clickable(role = Role.Button, onClickLabel = "Open ${tab.label}", onClick = { selectedTab = tab })
                                    .padding(vertical = if (compactWidth) 7.dp else 10.dp),
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                            ) {
                                Text(
                                    when (tab) {
                                        AuralisTab.HOME -> "⌂"
                                        AuralisTab.LIBRARY -> "♫"
                                        AuralisTab.PLAYER -> "▶"
                                        AuralisTab.EQUALIZER -> "≋"
                                        AuralisTab.AUDIO_LAB -> "〰"
                                        AuralisTab.CUSTOMIZE -> "⚙"
                                    },
                                    color = if (selected) animatedPrimaryAccent else Color(0xFF8993AA), fontSize = 17.sp
                                )
                                Text(tab.label, color = if (selected) Color.White else Color(0xFF8993AA), fontSize = if (compactWidth) 8.sp else 9.sp, maxLines = 1)
                            }
                        }
                    }
                    Spacer(Modifier.height(if (compactWidth) 10.dp else 16.dp))
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (selectedTab) {
                            AuralisTab.HOME -> HomeScreen(currentTrack, tracks.size, recentTracks, showArtworkCard, showRecentCard, homeCardOrder)
                            AuralisTab.LIBRARY -> LibraryScreen(tracks, libraryMessage, onScan, onPlay, playlistNames, playlistContents, favoriteTrackIds, recentTrackIds, mostPlayedTrackIds, onToggleFavorite, onEditTrack, onPickArtwork, onCreatePlaylist, onRenamePlaylist, onDeletePlaylist, onAddToPlaylist, onRemoveFromPlaylist, onAddStream, onExportMp3)
                            AuralisTab.PLAYER -> PlayerScreen(currentTrack, isPlaying, positionMs, durationMs, onToggle, onNext, onPrevious, onSeek, onPlayQueueTrack, onRemoveQueueTrack, queueTracks, currentQueueIndex, playbackSpeed, onPlaybackSpeedChange, sleepTimerMinutes, onSleepTimerChange, lyricsText, onSaveLyrics, shuffleEnabled, repeatMode, onShuffle, onRepeat)
                            AuralisTab.EQUALIZER -> EqualizerScreen(eqGains, eqFrequencies, eqQs, eqTypes, eqEnabled, onEqConfigChange)
                            AuralisTab.AUDIO_LAB -> AudioLabScreen(eqGains, eqFrequencies, eqQs, eqTypes, eqEnabled, compressorStrength, onCompressorChange, onEqConfigChange, bassStrength, virtualizerStrength, reverbPreset, onEffectsChange, visualizerLevels)
                            AuralisTab.CUSTOMIZE -> CustomizeScreen(glassAlpha, glassRadius, panelSpacing, showArtworkCard, showRecentCard, homeCardOrder, tabOrder, onGlassChange, onPanelSpacingChange, onCardVisibilityChange, onHomeCardOrderChange, onTabOrderChange)
                        }
                    }
                    Spacer(Modifier.height(if (compactWidth) 8.dp else 12.dp))
                    GlassPanel(highlighted = currentTrack != null) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 11.dp)) {
                            AlbumArtwork(currentTrack?.artworkUri, Modifier.size(if (compactWidth) 42.dp else 50.dp))
                            Column(Modifier.weight(1f)) {
                                Text(currentTrack?.title ?: "Nothing playing", color = Color.White, fontSize = if (compactWidth) 12.sp else 13.sp, maxLines = 1)
                                Text(currentTrack?.artist ?: "Choose a song from Library", color = Color(0xFF9DA9C2), fontSize = 10.sp, maxLines = 1)
                            }
                            Text(if (isPlaying) "LIVE" else "AUDIO", color = if (isPlaying) animatedPrimaryAccent else animatedPrimaryAccent.copy(alpha = 0.72f), fontSize = 9.sp, letterSpacing = 1.sp)
                        }
                        val safeDuration = durationMs.coerceAtLeast(1L)
                        Slider(
                            modifier = Modifier.semantics { contentDescription = "Mini player playback position" },
                            value = positionMs.coerceIn(0L, safeDuration).toFloat(),
                            onValueChange = { onSeek(it.toLong()) },
                            valueRange = 0f..safeDuration.toFloat(),
                            enabled = durationMs > 0L
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(formatTime(positionMs), color = Color(0xFF8995AE), fontSize = 9.sp)
                            Text(formatTime(durationMs), color = Color(0xFF8995AE), fontSize = 9.sp)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            TextButton(onClick = onShuffle) { Text(if (shuffleEnabled) "SHUFFLE ON" else "SHUFFLE", color = if (shuffleEnabled) animatedPrimaryAccent else Color(0xFF9BA6BE), fontSize = 9.sp) }
                            TextButton(onClick = onPrevious) { Text("Ⅱ◀", color = Color.White, fontSize = 17.sp) }
                            Box(
                                Modifier
                                    .size(if (compactWidth) 42.dp else 48.dp)
                                    .background(Brush.linearGradient(listOf(animatedPrimaryAccent, animatedSecondaryAccent)), RoundedCornerShape(17.dp))
                                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(17.dp))
                                    .clickable(role = Role.Button, onClickLabel = if (isPlaying) "Pause playback" else "Resume playback", onClick = onToggle),
                                contentAlignment = androidx.compose.ui.Alignment.Center
                            ) { Text(if (isPlaying) "Ⅱ" else "▶", color = Color(0xFF090C16), fontSize = 19.sp) }
                            TextButton(onClick = onNext) { Text("▶Ⅱ", color = Color.White, fontSize = 17.sp) }
                            TextButton(onClick = onRepeat) { Text(when (repeatMode) { Player.REPEAT_MODE_ALL -> "REPEAT ALL"; Player.REPEAT_MODE_ONE -> "REPEAT ONE"; else -> "REPEAT OFF" }, color = if (repeatMode == Player.REPEAT_MODE_OFF) Color(0xFF9BA6BE) else animatedPrimaryAccent, fontSize = 9.sp) }
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(
    currentTrack: LocalTrack?, count: Int, recentTracks: List<LocalTrack>,
    showArtworkCard: Boolean, showRecentCard: Boolean, homeCardOrder: List<String>
) {
    val adaptiveAccent = LocalAdaptiveAccent.current
    val adaptiveSecondary = LocalAdaptiveSecondaryAccent.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(13.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("GOOD EVENING", color = Color(0xFF8D9AB7), fontSize = 10.sp, letterSpacing = 2.sp)
            Text("Find your rhythm.", color = Color.White, fontSize = 27.sp)
            Text("Your personal listening space is ready.", color = Color(0xFF9DA9C2), fontSize = 12.sp)
        }
        GlassPanel {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("YOUR LIBRARY", color = adaptiveAccent, fontSize = 9.sp, letterSpacing = 1.8.sp)
                    Text("$count", color = Color.White, fontSize = 34.sp)
                    Text(if (count == 1) "track ready to play" else "tracks ready to play", color = Color(0xFF9DA9C2), fontSize = 11.sp)
                }
                Box(
                    Modifier
                        .size(88.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    lerp(Color(0xFF1B2438), adaptiveAccent, 0.25f),
                                    lerp(Color(0xFF231D3A), adaptiveSecondary, 0.28f)
                                )
                            ),
                            RoundedCornerShape(26.dp)
                        )
                        .border(1.dp, adaptiveAccent.copy(alpha = 0.28f), RoundedCornerShape(26.dp)),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) { Text("♫", color = adaptiveAccent, fontSize = 46.sp) }
            }
        }
        if (currentTrack != null) {
            GlassPanel(highlighted = true) {
                Text("NOW IN ROTATION", color = adaptiveAccent, fontSize = 9.sp, letterSpacing = 1.7.sp)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    AlbumArtwork(currentTrack.artworkUri, Modifier.size(92.dp))
                    Column(Modifier.weight(1f)) {
                        Text(currentTrack.title, color = Color.White, fontSize = 16.sp, maxLines = 2)
                        Text(currentTrack.artist, color = Color(0xFF9DA9C2), fontSize = 11.sp)
                        Text(currentTrack.album, color = Color(0xFF77839D), fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
        }
        homeCardOrder.forEach { card ->
            when (card) {
                "artwork" -> if (showArtworkCard && currentTrack != null) GlassPanel(highlighted = true) {
                    Text("ALBUM ARTWORK", color = adaptiveAccent, fontSize = 9.sp, letterSpacing = 1.7.sp)
                    AlbumArtwork(currentTrack.artworkUri, Modifier.fillMaxWidth().height(170.dp))
                    Text(currentTrack.title, color = Color.White, fontSize = 17.sp)
                    Text(currentTrack.artist, color = Color(0xFF9DA9C2), fontSize = 11.sp)
                }
                "recent" -> if (showRecentCard) GlassPanel {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("RECENTLY PLAYED", color = Color.White, fontSize = 12.sp, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                        Text("HISTORY", color = adaptiveAccent, fontSize = 9.sp)
                    }
                    if (recentTracks.isEmpty()) {
                        Text("Your listening history will appear here.", color = Color(0xFF9DA9C2), fontSize = 11.sp)
                    } else recentTracks.take(5).forEachIndexed { index, track ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("%02d".format(index + 1), color = adaptiveAccent, fontSize = 11.sp)
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = Color.White, fontSize = 12.sp, maxLines = 1)
                                Text(track.artist, color = Color(0xFF9DA9C2), fontSize = 10.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryScreen(
    tracks: List<LocalTrack>, message: String, onScan: () -> Unit, onPlay: (Int, String?, List<Long>?) -> Unit,
    playlistNames: List<String>, playlistContents: Map<String, Set<String>>, favoriteTrackIds: Set<String>, recentTrackIds: List<String>, mostPlayedTrackIds: List<String>, onToggleFavorite: (Long) -> Unit,
    onEditTrack: (Int, String, String, String) -> Unit,
    onPickArtwork: (Long) -> Unit,
    onCreatePlaylist: (String) -> Unit, onRenamePlaylist: (String, String) -> Unit, onDeletePlaylist: (String) -> Unit,
    onAddToPlaylist: (Int, String) -> Unit, onRemoveFromPlaylist: (Int, String) -> Unit,
    onAddStream: (String, String) -> Boolean,
    onExportMp3: (LocalTrack, String, String, String) -> Unit
) {
    val adaptiveAccent = LocalAdaptiveAccent.current
    var query by remember { mutableStateOf("") }
    var browseMode by remember { mutableStateOf("Songs") }
    var newPlaylist by remember { mutableStateOf("") }
    var selectedPlaylist by remember { mutableStateOf("") }
    var renamePlaylistTarget by remember { mutableStateOf<String?>(null) }
    var renamePlaylistValue by remember { mutableStateOf("") }
    var deletePlaylistTarget by remember { mutableStateOf<String?>(null) }
    var streamTitle by remember { mutableStateOf("") }
    var streamUrl by remember { mutableStateOf("") }
    var streamError by remember { mutableStateOf("") }
    var showStreamTools by remember { mutableStateOf(false) }
    var editingTrackIndex by remember { mutableIntStateOf(-1) }
    var addingTrackIndex by remember { mutableIntStateOf(-1) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editAlbum by remember { mutableStateOf("") }
    val activePlaylist = selectedPlaylist.takeIf { it.isNotBlank() && it != "__favorites__" && it != "__recent__" && it != "__most_played__" }
    val normalizedQuery = query.trim()
    val matchingTracks = tracks.mapIndexed { index, track -> index to track }.filter { (_, track) ->
        (normalizedQuery.isEmpty() || LibraryLogic.matchesLibraryQuery(
            normalizedQuery, track.title, track.artist, track.album, track.folder, track.genre
        )) &&
            when (selectedPlaylist) {
                "__favorites__" -> track.id.toString() in favoriteTrackIds
                "__recent__" -> track.id.toString() in recentTrackIds
                "__most_played__" -> track.id.toString() in mostPlayedTrackIds
                "" -> true
                else -> playlistContents[selectedPlaylist]?.contains(track.id.toString()) == true
            }
    }
    val visibleTracks = when (selectedPlaylist) {
        "__recent__" -> recentTrackIds.mapNotNull { id -> matchingTracks.firstOrNull { it.second.id.toString() == id } }
        "__most_played__" -> mostPlayedTrackIds.mapNotNull { id -> matchingTracks.firstOrNull { it.second.id.toString() == id } }
        else -> matchingTracks
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Your library", color = Color.White, fontSize = 22.sp)
        OutlinedTextField(value = query, onValueChange = { query = it.take(256) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search songs, artists, albums, folders, genres") }, supportingText = { Text("${query.length}/256") })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("Songs", "Albums", "Artists", "Folders", "Genres").forEach { mode ->
                FilterChip(selected = browseMode == mode, onClick = { browseMode = mode },
                    label = { Text(mode) })
            }
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            OutlinedTextField(
                value = newPlaylist,
                onValueChange = { newPlaylist = it.take(32) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("New playlist") },
                supportingText = {
                    Text(
                        when {
                            playlistNames.size >= LibraryLogic.MAX_SAVED_PLAYLISTS -> "Playlist limit reached"
                            newPlaylist.length > 32 -> "Playlist names can be up to 32 characters"
                            newPlaylist.isNotBlank() && playlistNames.any { it.equals(newPlaylist.trim(), true) } -> "A playlist with this name already exists"
                            else -> "${newPlaylist.length}/32 • ${playlistNames.size}/${LibraryLogic.MAX_SAVED_PLAYLISTS} playlists"
                        }
                    )
                }
            )
            TextButton(
                onClick = { onCreatePlaylist(newPlaylist); newPlaylist = "" },
                enabled = LibraryLogic.canCreatePlaylist(newPlaylist, playlistNames.toSet())
            ) { Text("Create") }
        }
        if (tracks.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = selectedPlaylist.isBlank(), onClick = { selectedPlaylist = "" }, label = { Text("All songs") })
                FilterChip(selected = selectedPlaylist == "__favorites__", onClick = { selectedPlaylist = "__favorites__" }, label = { Text("★ Favorites (${favoriteTrackIds.size})") })
                FilterChip(selected = selectedPlaylist == "__recent__", onClick = { selectedPlaylist = "__recent__" }, label = { Text("Recently played (${recentTrackIds.size})") })
                FilterChip(selected = selectedPlaylist == "__most_played__", onClick = { selectedPlaylist = "__most_played__" }, label = { Text("Most played (${mostPlayedTrackIds.size})") })
                playlistNames.forEach { name ->
                    val size = playlistContents[name]?.size ?: 0
                    FilterChip(selected = selectedPlaylist == name, onClick = { selectedPlaylist = name },
                        label = { Text("$name ($size)") })
                }
            }
            if (activePlaylist != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        renamePlaylistTarget = activePlaylist
                        renamePlaylistValue = activePlaylist
                    }) { Text("RENAME PLAYLIST") }
                    TextButton(onClick = { deletePlaylistTarget = activePlaylist }) {
                        Text("DELETE PLAYLIST", color = Color(0xFFFFB4AB))
                    }
                }
            }
        }
        Text(message, color = Color(0xFFB9C5DD), fontSize = 12.sp)
        Button(onClick = onScan) { Text("Scan device music") }
        GlassPanel {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("STREAM SOURCES", color = Color.White)
                    Text("Add an authorized HTTPS audio stream", color = Color(0xFF9DA9C2), fontSize = 11.sp)
                }
                TextButton(onClick = { showStreamTools = !showStreamTools }) {
                    Text(if (showStreamTools) "HIDE" else "ADD", color = adaptiveAccent)
                }
            }
            if (showStreamTools) {
                OutlinedTextField(value = streamTitle, onValueChange = { streamTitle = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Stream title") })
                OutlinedTextField(value = streamUrl, onValueChange = { streamUrl = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("HTTPS stream URL") })
                Button(onClick = {
                    if (onAddStream(streamTitle, streamUrl)) {
                        streamTitle = ""
                        streamUrl = ""
                        streamError = ""
                        showStreamTools = false
                    } else streamError = "Enter a title and a valid HTTPS audio URL you are allowed to use."
                }, enabled = streamTitle.isNotBlank() && streamUrl.isNotBlank()) { Text("Add stream") }
                if (streamError.isNotBlank()) Text(streamError, color = Color(0xFFFFB4AB), fontSize = 11.sp)
            }
        }
        if (tracks.isEmpty()) GlassPanel { Text("Your songs will appear here after scanning.", color = Color.White) }
        else if (visibleTracks.isEmpty()) Text(
            if (selectedPlaylist == "__favorites__") "No favorite tracks yet. Tap ☆ beside a song to save it." else if (selectedPlaylist == "__recent__") "Tracks will appear here after you play them." else if (selectedPlaylist == "__most_played__") "Tracks will appear here after you start playing them." else if (selectedPlaylist.isNotBlank()) "This playlist is empty. Add tracks with + Playlist." else "No matching tracks.",
            color = Color(0xFFB9C5DD)
        )
        else if (browseMode == "Songs") LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            itemsIndexed(visibleTracks, key = { _, pair -> pair.second.id }) { _, pair ->
                val (originalIndex, track) = pair
                val isFavorite = track.id.toString() in favoriteTrackIds
                GlassPanel {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Play ${track.title}", onClick = { onPlay(originalIndex, activePlaylist, if (selectedPlaylist == "__favorites__" || selectedPlaylist == "__recent__" || selectedPlaylist == "__most_played__") visibleTracks.map { it.second.id } else null) })) {
                            Text(track.title, color = Color.White)
                            Text("${track.artist} • ${track.album}", color = Color(0xFFB9C5DD), fontSize = 12.sp)
                        }
                        TextButton(onClick = {
                            editingTrackIndex = originalIndex
                            editTitle = track.title
                            editArtist = track.artist
                            editAlbum = track.album
                        }, modifier = Modifier.semantics { contentDescription = "Edit metadata for ${track.title}" }) { Text("EDIT") }
                        TextButton(onClick = { onPickArtwork(track.id) }, modifier = Modifier.semantics { contentDescription = "Choose artwork for ${track.title}" }) { Text("ART") }
                        TextButton(onClick = { onToggleFavorite(track.id) }, modifier = Modifier.semantics { contentDescription = if (isFavorite) "Remove ${track.title} from favorites" else "Add ${track.title} to favorites" }) {
                            Text(if (isFavorite) "★" else "☆", color = if (isFavorite) adaptiveAccent else Color(0xFF9BA6BE))
                        }
                        if (playlistNames.isNotEmpty()) TextButton(onClick = { addingTrackIndex = originalIndex }, modifier = Modifier.semantics { contentDescription = "Add ${track.title} to a playlist" }) { Text("LIST") }
                        if (activePlaylist != null) TextButton(onClick = { onRemoveFromPlaylist(originalIndex, activePlaylist) }, modifier = Modifier.semantics { contentDescription = "Remove ${track.title} from $activePlaylist" }) { Text("REMOVE") }
                    }
                }
            }
        }
        else {
            val grouped = visibleTracks.groupBy { (_, track) ->
                when (browseMode) {
                    "Albums" -> LibraryLogic.albumCollectionId(track.albumId, track.album, track.artist)
                    "Artists" -> track.artist
                    "Genres" -> track.genre
                    else -> track.folder
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                grouped.entries.sortedWith(
                    compareBy<Map.Entry<String, List<Pair<Int, LocalTrack>>>, String>(String.CASE_INSENSITIVE_ORDER) { entry ->
                        if (browseMode == "Albums") entry.value.first().second.album else entry.key
                    }.thenBy { it.key }
                ).forEach { (groupId, entries) ->
                    item(key = "$browseMode-$groupId") {
                        val firstTrack = entries.first()
                        val name = if (browseMode == "Albums") firstTrack.second.album else groupId
                        GlassPanel {
                            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Play ${name.ifBlank { "Unknown $browseMode" }}", onClick = { onPlay(firstTrack.first, activePlaylist, entries.map { it.second.id }) }),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(name.ifBlank { "Unknown $browseMode" }, color = Color.White)
                                    Text(if (browseMode == "Folders") "${entries.size} tracks in this folder" else if (browseMode == "Genres") "${entries.size} tracks in this genre" else "${entries.size} tracks • ${firstTrack.second.artist}",
                                        color = Color(0xFFB9C5DD), fontSize = 11.sp, maxLines = 1)
                                }
                                Text("PLAY  ▶", color = adaptiveAccent, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
        if (addingTrackIndex >= 0) {
            AlertDialog(
                onDismissRequest = { addingTrackIndex = -1 },
                title = { Text("Add to playlist") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        playlistNames.forEach { name ->
                            TextButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    onAddToPlaylist(addingTrackIndex, name)
                                    addingTrackIndex = -1
                                }
                            ) { Text(name, color = MaterialTheme.colorScheme.onSurface) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { addingTrackIndex = -1 }) { Text("Close") } }
            )
        }
        if (renamePlaylistTarget != null) {
            AlertDialog(
                onDismissRequest = { renamePlaylistTarget = null },
                title = { Text("Rename playlist") },
                text = {
                    OutlinedTextField(
                        value = renamePlaylistValue,
                        onValueChange = { renamePlaylistValue = it.take(32) },
                        singleLine = true,
                        label = { Text("Playlist name") }
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = renamePlaylistTarget?.let { target ->
                            LibraryLogic.canRenamePlaylist(target, renamePlaylistValue, playlistNames.toSet())
                        } == true,
                        onClick = {
                            renamePlaylistTarget?.let { onRenamePlaylist(it, renamePlaylistValue) }
                            selectedPlaylist = renamePlaylistValue.trim()
                            renamePlaylistTarget = null
                        }
                    ) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { renamePlaylistTarget = null }) { Text("Cancel") } }
            )
        }
        if (deletePlaylistTarget != null) {
            AlertDialog(
                onDismissRequest = { deletePlaylistTarget = null },
                title = { Text("Delete playlist?") },
                text = { Text("This removes the playlist and its saved list of tracks. Your music files remain untouched.") },
                confirmButton = {
                    TextButton(onClick = {
                        deletePlaylistTarget?.let(onDeletePlaylist)
                        selectedPlaylist = ""
                        deletePlaylistTarget = null
                    }) { Text("Delete", color = Color(0xFFFFB4AB)) }
                },
                dismissButton = { TextButton(onClick = { deletePlaylistTarget = null }) { Text("Cancel") } }
            )
        }
        if (editingTrackIndex >= 0) {
            AlertDialog(
                onDismissRequest = { editingTrackIndex = -1 },
                title = { Text("Edit track details") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Save changes for AURALIS, or export a new MP3/FLAC copy with embedded metadata. The source file is never overwritten.",
                            color = Color(0xFF9DA9C2), fontSize = 11.sp)
                        OutlinedTextField(value = editTitle, onValueChange = { editTitle = it.take(160) }, label = { Text("Title") }, supportingText = { Text("${editTitle.length}/160") }, singleLine = true)
                        OutlinedTextField(value = editArtist, onValueChange = { editArtist = it.take(120) }, label = { Text("Artist") }, supportingText = { Text("${editArtist.length}/120") }, singleLine = true)
                        OutlinedTextField(value = editAlbum, onValueChange = { editAlbum = it.take(120) }, label = { Text("Album") }, supportingText = { Text("${editAlbum.length}/120") }, singleLine = true)
                        TextButton(
                            onClick = {
                                tracks.getOrNull(editingTrackIndex)?.let { track ->
                                    onExportMp3(track, editTitle, editArtist, editAlbum)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("EXPORT TAGGED AUDIO COPY") }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        onEditTrack(editingTrackIndex, editTitle, editArtist, editAlbum)
                        editingTrackIndex = -1
                    }) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { editingTrackIndex = -1 }) { Text("Cancel") } }
            )
        }
    }
}

@Composable
private fun AudioLabScreen(
    eqGains: List<Float>, eqFrequencies: List<Float>, eqQs: List<Float>, eqTypes: List<String>, eqEnabled: List<Boolean>,
    compressorStrength: Float, onCompressorChange: (Float) -> Unit,
    onEqConfigChange: (List<Float>, List<Float>, List<Float>, List<String>, List<Boolean>) -> Unit,
    bassStrength: Float, virtualizerStrength: Float, reverbPreset: Int,
    onEffectsChange: (Float, Float, Int) -> Unit, visualizerLevels: List<Float>
) {
    val filterTypes = listOf(
        ParametricEqAudioProcessor.TYPE_PEAKING,
        ParametricEqAudioProcessor.TYPE_LOW_SHELF,
        ParametricEqAudioProcessor.TYPE_HIGH_SHELF,
        ParametricEqAudioProcessor.TYPE_LOW_PASS,
        ParametricEqAudioProcessor.TYPE_BAND_PASS,
        ParametricEqAudioProcessor.TYPE_NOTCH
    )
    val reverbs = listOf(
        "Off" to PresetReverb.PRESET_NONE.toInt(),
        "Room" to PresetReverb.PRESET_SMALLROOM.toInt(),
        "Large room" to PresetReverb.PRESET_LARGEROOM.toInt(),
        "Hall" to PresetReverb.PRESET_MEDIUMHALL.toInt(),
        "Large hall" to PresetReverb.PRESET_LARGEHALL.toInt(),
        "Plate" to PresetReverb.PRESET_PLATE.toInt()
    )
    val adaptiveAccent = LocalAdaptiveAccent.current
    val adaptiveSecondary = LocalAdaptiveSecondaryAccent.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Audio Lab", color = Color.White, fontSize = 22.sp)
        Text("12-band PCM parametric EQ • frequency, gain, Q, filter type and bypass per band", color = Color(0xFFD0D9EA), fontSize = 12.sp)
        GlassPanel(highlighted = true) {
            Text("LIVE PCM VISUALIZER", color = adaptiveAccent, fontSize = 9.sp, letterSpacing = 1.6.sp)
            Row(Modifier.fillMaxWidth().height(76.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                visualizerLevels.forEachIndexed { index, level ->
                    Box(
                        Modifier.weight(1f).height((6f + level * 68f).dp)
                            .background(
                                Brush.verticalGradient(listOf(adaptiveSecondary, adaptiveAccent)),
                                RoundedCornerShape(3.dp)
                            )
                    )
                }
            }
            Text("Real-time levels from the PCM playback stream", color = Color(0xFF9DA9C2), fontSize = 10.sp)
        }
        GlassPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Flat", "Bass", "Vocal", "Treble").forEach { preset ->
                    TextButton(onClick = {
                        val gains = when (preset) {
                            "Bass" -> listOf(5f, 4f, 3f, 1f, 0f, 0f, 0f, 0f, 1f, 2f, 2f, 2f)
                            "Vocal" -> listOf(-2f, -1f, 0f, 2f, 3f, 3f, 2f, 1f, 0f, 0f, -1f, -1f)
                            "Treble" -> listOf(2f, 1f, 0f, 0f, -1f, 0f, 1f, 2f, 3f, 4f, 4f, 4f)
                            else -> List(12) { 0f }
                        }
                        onEqConfigChange(gains, EQ_DEFAULT_FREQUENCIES, List(12) { 1f }, List(12) { ParametricEqAudioProcessor.TYPE_PEAKING }, List(12) { true })
                    }) { Text(preset, fontSize = 11.sp) }
                }
            }
            eqGains.indices.forEach { index ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("${eqFrequencies[index].roundToInt()} Hz", color = Color(0xFFB9C5DD), fontSize = 10.sp, modifier = Modifier.width(58.dp))
                        TextButton(onClick = {
                            val next = (filterTypes.indexOf(eqTypes[index]).coerceAtLeast(0) + 1) % filterTypes.size
                            onEqConfigChange(eqGains, eqFrequencies, eqQs, eqTypes.toMutableList().also { it[index] = filterTypes[next] }, eqEnabled)
                        }) { Text(eqTypes[index].replace("_", " "), fontSize = 9.sp) }
                        Spacer(Modifier.weight(1f))
                        Checkbox(checked = eqEnabled[index], onCheckedChange = { checked ->
                            onEqConfigChange(eqGains, eqFrequencies, eqQs, eqTypes, eqEnabled.toMutableList().also { it[index] = checked })
                        })
                        Text("On", color = Color.White, fontSize = 10.sp)
                    }
                    val frequencyProgress = (ln(eqFrequencies[index] / 20f) / ln(1000f)).coerceIn(0f, 1f)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Freq", color = Color(0xFFB9C5DD), fontSize = 10.sp, modifier = Modifier.width(40.dp))
                        Slider(modifier = Modifier.weight(1f).semantics { contentDescription = "Equalizer band ${index + 1} center frequency in hertz" }, value = frequencyProgress,
                            onValueChange = { progress ->
                                val updated = eqFrequencies.toMutableList().also { it[index] = (20f * 1000f.pow(progress)).coerceIn(20f, 20000f) }
                                onEqConfigChange(eqGains, updated, eqQs, eqTypes, eqEnabled)
                            }, valueRange = 0f..1f)
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Gain", color = Color(0xFFB9C5DD), fontSize = 10.sp, modifier = Modifier.width(40.dp))
                        Slider(modifier = Modifier.weight(1f).semantics { contentDescription = "Equalizer band ${index + 1} gain in decibels" }, value = eqGains[index],
                            onValueChange = { value -> onEqConfigChange(eqGains.toMutableList().also { it[index] = value }, eqFrequencies, eqQs, eqTypes, eqEnabled) },
                            valueRange = -12f..12f)
                        Text("${eqGains[index].toInt()} dB", color = Color.White, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Q", color = Color(0xFFB9C5DD), fontSize = 10.sp, modifier = Modifier.width(40.dp))
                        Slider(modifier = Modifier.weight(1f).semantics { contentDescription = "Equalizer band ${index + 1} Q factor" }, value = eqQs[index],
                            onValueChange = { value -> onEqConfigChange(eqGains, eqFrequencies, eqQs.toMutableList().also { it[index] = value }, eqTypes, eqEnabled) },
                            valueRange = 0.2f..10f)
                        Text(String.format("%.1f", eqQs[index]), color = Color.White, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                    }
                }
                Divider(color = Color.White.copy(alpha = 0.12f))
            }
            Text("Changes are processed in the PCM playback pipeline. Output quality still needs device testing.",
                color = Color(0xFFB9C5DD), fontSize = 11.sp)
        }
        GlassPanel {
            Text("Compressor", color = Color.White)
            Slider(modifier = Modifier.semantics { contentDescription = "Compressor strength" }, value = compressorStrength, onValueChange = onCompressorChange, valueRange = 0f..1f)
            Text("Amount: ${(compressorStrength * 100).toInt()}% • fixed -18 dB threshold", color = Color(0xFFB9C5DD), fontSize = 11.sp)
        }
        GlassPanel {
            Text("Bass boost", color = Color.White)
            Slider(modifier = Modifier.semantics { contentDescription = "Bass boost strength" }, value = bassStrength, onValueChange = { onEffectsChange(it, virtualizerStrength, reverbPreset) }, valueRange = 0f..1f)
            Text("${(bassStrength * 100).toInt()}%", color = Color(0xFFB9C5DD), fontSize = 11.sp)
        }
        GlassPanel {
            Text("Stereo widening", color = Color.White)
            Slider(modifier = Modifier.semantics { contentDescription = "Stereo widening strength" }, value = virtualizerStrength, onValueChange = { onEffectsChange(bassStrength, it, reverbPreset) }, valueRange = 0f..1f)
            Text("${(virtualizerStrength * 100).toInt()}%", color = Color(0xFFB9C5DD), fontSize = 11.sp)
        }
        GlassPanel {
            Text("Preset reverb", color = Color.White)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                reverbs.forEach { (label, value) ->
                    FilterChip(selected = reverbPreset == value,
                        onClick = { onEffectsChange(bassStrength, virtualizerStrength, value) },
                        label = { Text(label) })
                }
            }
            Text("Bass boost, stereo widening and reverb use Android's device audio-effect engine.", color = Color(0xFFB9C5DD), fontSize = 11.sp)
        }
    }
}

@Composable
private fun CustomizeScreen(glassAlpha: Float, glassRadius: Float, panelSpacing: Float, showArtworkCard: Boolean, showRecentCard: Boolean, homeCardOrder: List<String>, tabOrder: List<String>, onChange: (Float, Float) -> Unit, onSpacingChange: (Float) -> Unit, onCardVisibilityChange: (Boolean, Boolean) -> Unit, onHomeCardOrderChange: (List<String>) -> Unit, onTabOrderChange: (List<String>) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Settings", color = Color.White, fontSize = 22.sp)
        GlassPanel {
            Text("Glass transparency", color = Color.White)
            Text("Glass opacity", color = Color(0xFFB9C5DD), fontSize = 12.sp)
            Slider(modifier = Modifier.semantics { contentDescription = "Glass panel opacity" }, value = glassAlpha, onValueChange = { onChange(it, glassRadius) }, valueRange = 0.04f..0.24f)
            Text("Panel corner radius", color = Color(0xFFB9C5DD), fontSize = 12.sp)
            Slider(modifier = Modifier.semantics { contentDescription = "Panel corner radius" }, value = glassRadius, onValueChange = { onChange(glassAlpha, it) }, valueRange = 10f..32f)
            Text("Panel spacing", color = Color(0xFFB9C5DD), fontSize = 12.sp)
            Slider(modifier = Modifier.semantics { contentDescription = "Panel spacing" }, value = panelSpacing, onValueChange = onSpacingChange, valueRange = 2f..16f)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = showArtworkCard, onCheckedChange = { onCardVisibilityChange(it, showRecentCard) })
                Text("Show album artwork card", color = Color.White)
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = showRecentCard, onCheckedChange = { onCardVisibilityChange(showArtworkCard, it) })
                Text("Show recently played card", color = Color.White)
            }
            Text("Home section order", color = Color.White)
            homeCardOrder.forEachIndexed { index, card ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(if (card == "artwork") "Album artwork" else "Recently played", color = Color(0xFFB9C5DD), modifier = Modifier.weight(1f))
                    TextButton(enabled = index > 0, onClick = {
                        val reordered = homeCardOrder.toMutableList()
                        val item = reordered.removeAt(index)
                        reordered.add(index - 1, item)
                        onHomeCardOrderChange(reordered)
                    }, modifier = Modifier.semantics { contentDescription = "Move ${if (card == "artwork") "album artwork" else "recently played"} section up" }) { Text("↑") }
                    TextButton(enabled = index < homeCardOrder.lastIndex, onClick = {
                        val reordered = homeCardOrder.toMutableList()
                        val item = reordered.removeAt(index)
                        reordered.add(index + 1, item)
                        onHomeCardOrderChange(reordered)
                    }, modifier = Modifier.semantics { contentDescription = "Move ${if (card == "artwork") "album artwork" else "recently played"} section down" }) { Text("↓") }
                }
            }
            Text("Navigation order", color = Color.White)
            tabOrder.forEachIndexed { index, tab ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(AuralisTab.entries.firstOrNull { it.name == tab }?.label ?: tab, color = Color(0xFFB9C5DD), modifier = Modifier.weight(1f))
                    TextButton(enabled = index > 0, onClick = {
                        val reordered = tabOrder.toMutableList()
                        val item = reordered.removeAt(index)
                        reordered.add(index - 1, item)
                        onTabOrderChange(reordered)
                    }, modifier = Modifier.semantics { contentDescription = "Move ${AuralisTab.entries.firstOrNull { it.name == tab }?.label ?: tab} navigation tab up" }) { Text("↑") }
                    TextButton(enabled = index < tabOrder.lastIndex, onClick = {
                        val reordered = tabOrder.toMutableList()
                        val item = reordered.removeAt(index)
                        reordered.add(index + 1, item)
                        onTabOrderChange(reordered)
                    }, modifier = Modifier.semantics { contentDescription = "Move ${AuralisTab.entries.firstOrNull { it.name == tab }?.label ?: tab} navigation tab down" }) { Text("↓") }
                }
            }
            Text("Appearance, section visibility, section order and navigation order are saved on this device.", color = Color(0xFFB9C5DD))
        }
    }
}

private fun formatTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds.coerceAtLeast(0L) / 1000L).toInt()
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private fun decodeSampledBitmap(context: Context, uri: Uri, maxDimensionPx: Int): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        var sampleSize = 1
        while ((width / sampleSize) > maxDimensionPx * 2 || (height / sampleSize) > maxDimensionPx * 2) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        }
    } catch (_: Exception) {
        null
    }
}

private suspend fun extractAdaptiveThemeFromUri(context: Context, uri: Uri): AdaptiveThemeRgb? =
    withContext(Dispatchers.IO) {
        val bitmap = decodeSampledBitmap(context, uri, maxDimensionPx = 160) ?: return@withContext null
        try {
            val palette = withContext(Dispatchers.Default) {
                Palette.from(bitmap).maximumColorCount(16).generate()
            }
            LibraryLogic.normalizeAdaptiveTheme(
                vibrantRgb = palette.vibrantSwatch?.rgb,
                lightVibrantRgb = palette.lightVibrantSwatch?.rgb,
                dominantRgb = palette.dominantSwatch?.rgb,
                darkVibrantRgb = palette.darkVibrantSwatch?.rgb,
                mutedRgb = palette.mutedSwatch?.rgb
            )
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

@Composable
private fun AlbumArtwork(uri: Uri?, modifier: Modifier = Modifier, onPalette: ((Int) -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val adaptiveAccent = LocalAdaptiveAccent.current
    val artworkShape = RoundedCornerShape(14.dp)
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = uri) {
        value = if (uri == null) null else withContext(Dispatchers.IO) {
            decodeSampledBitmap(context, uri, maxDimensionPx = 512)
        }
    }
    if (onPalette != null) {
        LaunchedEffect(uri, bitmap) {
            val source = bitmap
            if (uri == null || source == null) {
                onPalette(LibraryLogic.DEFAULT_PRIMARY_ACCENT_RGB)
            } else {
                val sampledColor = withContext(Dispatchers.Default) {
                    val palette = Palette.from(source).maximumColorCount(16).generate()
                    LibraryLogic.normalizeAdaptiveTheme(
                        vibrantRgb = palette.vibrantSwatch?.rgb,
                        lightVibrantRgb = palette.lightVibrantSwatch?.rgb,
                        dominantRgb = palette.dominantSwatch?.rgb,
                        darkVibrantRgb = palette.darkVibrantSwatch?.rgb,
                        mutedRgb = palette.mutedSwatch?.rgb
                    ).primaryAccentRgb
                }
                onPalette(sampledColor)
            }
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = "Album artwork",
            modifier = modifier
                .clip(artworkShape)
                .border(1.dp, Color.White.copy(alpha = 0.14f), artworkShape),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF1D253B),
                            Color(0xFF151929)
                        )
                    ),
                    artworkShape
                )
                .border(1.dp, Color.White.copy(alpha = 0.14f), artworkShape),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            Text("♪", color = adaptiveAccent.copy(alpha = 0.78f), fontSize = 34.sp)
        }
    }
}

@Composable
private fun GlassPanel(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val glassAlpha = LocalGlassAlpha.current
    val shape = RoundedCornerShape(LocalGlassRadius.current)
    val accent = LocalAdaptiveAccent.current
    val secondaryAccent = LocalAdaptiveSecondaryAccent.current
    val baseSurface = if (highlighted) {
        lerp(Color(0xFF101320), secondaryAccent, 0.10f).copy(alpha = 0.62f)
    } else {
        Color(0xFF0E121E).copy(alpha = 0.56f)
    }
    val topSheenAlpha = (glassAlpha * if (highlighted) 1.35f else 1.15f).coerceIn(0.04f, 0.30f)
    val bottomSheenAlpha = (glassAlpha * 0.38f).coerceIn(0.015f, 0.12f)
    val surfaceSheen = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = topSheenAlpha),
            accent.copy(alpha = (glassAlpha * if (highlighted) 0.32f else 0.12f).coerceIn(0.01f, 0.09f)),
            Color.White.copy(alpha = bottomSheenAlpha)
        )
    )
    val borderBrush = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = (0.16f + glassAlpha * 0.45f).coerceIn(0.16f, 0.28f)),
            accent.copy(alpha = if (highlighted) 0.38f else 0.18f),
            Color.White.copy(alpha = 0.06f)
        )
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(baseSurface, shape)
            .background(surfaceSheen, shape)
            .border(1.dp, borderBrush, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(LocalGlassSpacing.current),
        content = content
    )
}
