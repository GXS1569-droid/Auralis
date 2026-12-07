package com.auralis.music

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

private data class LocalTrack(val id: Long, val title: String, val artist: String, val album: String, val uri: Uri)

class MainActivity : ComponentActivity() {
    private val tracks = mutableStateListOf<LocalTrack>()
    private var currentTrack by mutableStateOf<LocalTrack?>(null)
    private var isPlaying by mutableStateOf(false)
    private var libraryMessage by mutableStateOf("Grant audio access to scan this device.")
    private var controller by mutableStateOf<MediaController?>(null)
    private var controllerFuture: ListenableFuture<MediaController>? = null

    private val audioPermission get() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) loadLocalTracks()
        else libraryMessage = "Audio permission was not granted. Enable it in Android settings to browse music."
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            currentTrack = controller?.currentMediaItemIndex?.let { tracks.getOrNull(it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connectPlaybackService()
        setContent {
            MaterialTheme {
                AuralisApp(
                    tracks, currentTrack, isPlaying, libraryMessage,
                    onScan = { requestAudioAccess() },
                    onPlay = { playTrack(it) },
                    onToggle = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    onNext = { controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() } },
                    onPrevious = { controller?.let { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() } }
                )
            }
        }
        if (hasAudioPermission()) loadLocalTracks()
    }

    private fun connectPlaybackService() {
        val token = SessionToken(this, ComponentName(this, MusicPlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            try {
                controller = controllerFuture?.get()
                controller?.addListener(playerListener)
                isPlaying = controller?.isPlaying == true
                currentTrack = controller?.currentMediaItemIndex?.let { tracks.getOrNull(it) }
            } catch (_: Exception) {
                libraryMessage = "Playback service could not connect. Restart the app and try again."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED

    private fun requestAudioAccess() {
        if (hasAudioPermission()) loadLocalTracks() else permissionLauncher.launch(audioPermission)
    }

    private fun loadLocalTracks() {
        val result = mutableListOf<LocalTrack>()
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM)
        contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0", null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                result += LocalTrack(id, cursor.getString(titleCol) ?: "Unknown title",
                    cursor.getString(artistCol)?.takeUnless { it == "<unknown>" } ?: "Unknown artist",
                    cursor.getString(albumCol) ?: "Unknown album",
                    Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()))
            }
        }
        tracks.clear()
        tracks.addAll(result)
        libraryMessage = if (result.isEmpty()) "No music found. Add audio files and scan again." else "${result.size} tracks found on this device."
        currentTrack = controller?.currentMediaItemIndex?.let { tracks.getOrNull(it) }
    }

    private fun playTrack(index: Int) {
        val player = controller ?: return
        if (index !in tracks.indices) return
        val items = tracks.map { track ->
            MediaItem.Builder().setUri(track.uri).setMediaMetadata(
                MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album).build()
            ).build()
        }
        player.setMediaItems(items, index, 0L)
        player.prepare()
        player.play()
        currentTrack = tracks[index]
    }

    override fun onDestroy() {
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}

private enum class AuralisTab(val label: String) { HOME("Home"), LIBRARY("Library"), AUDIO_LAB("Audio Lab"), CUSTOMIZE("Customize") }

@Composable
private fun AuralisApp(
    tracks: List<LocalTrack>, currentTrack: LocalTrack?, isPlaying: Boolean, libraryMessage: String,
    onScan: () -> Unit, onPlay: (Int) -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(AuralisTab.HOME) }
    val background = Brush.verticalGradient(listOf(Color(0xFF17233B), Color(0xFF101522), Color(0xFF241A35)))
    Surface(Modifier.fillMaxSize(), color = Color(0xFF101522)) {
        Column(Modifier.fillMaxSize().background(background).padding(18.dp)) {
            Text("AURALIS", color = Color.White, fontSize = 28.sp)
            Text("Your sound. Your space.", color = Color(0xFFB9C5DD), fontSize = 14.sp)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                AuralisTab.entries.forEach { tab ->
                    Button(onClick = { selectedTab = tab }, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 8.dp)) {
                        Text(tab.label, fontSize = 10.sp)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (selectedTab) {
                    AuralisTab.HOME -> HomeScreen(currentTrack, tracks.size)
                    AuralisTab.LIBRARY -> LibraryScreen(tracks, libraryMessage, onScan, onPlay)
                    AuralisTab.AUDIO_LAB -> AudioLabScreen()
                    AuralisTab.CUSTOMIZE -> CustomizeScreen()
                }
            }
            GlassPanel {
                Text(currentTrack?.title ?: "Nothing playing", color = Color.White)
                Text(currentTrack?.artist ?: "Choose a song from Library", color = Color(0xFFB9C5DD), fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPrevious) { Text("Previous") }
                    Button(onClick = onToggle) { Text(if (isPlaying) "Pause" else "Play") }
                    Button(onClick = onNext) { Text("Next") }
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(currentTrack: LocalTrack?, count: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassPanel {
            Text("Welcome to AURALIS", color = Color.White, fontSize = 22.sp)
            Text("An adaptive, glass-inspired listening experience.", color = Color(0xFFD0D9EA))
        }
        GlassPanel {
            Text("Your music", color = Color.White, fontSize = 18.sp)
            Text("$count local tracks available", color = Color(0xFFB9C5DD))
            Text(currentTrack?.let { "Selected: ${it.title}" } ?: "Open Library to start listening.", color = Color(0xFFB9C5DD))
        }
    }
}

@Composable
private fun LibraryScreen(tracks: List<LocalTrack>, message: String, onScan: () -> Unit, onPlay: (Int) -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Your library", color = Color.White, fontSize = 22.sp)
        Text(message, color = Color(0xFFB9C5DD), fontSize = 12.sp)
        Button(onClick = onScan) { Text("Scan device music") }
        if (tracks.isEmpty()) GlassPanel { Text("Your songs will appear here after scanning.", color = Color.White) }
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                GlassPanel {
                    Column(Modifier.fillMaxWidth().clickable { onPlay(index) }) {
                        Text(track.title, color = Color.White)
                        Text("${track.artist} • ${track.album}", color = Color(0xFFB9C5DD), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioLabScreen() {
    var eq by remember { mutableFloatStateOf(0f) }
    var tone by remember { mutableFloatStateOf(0f) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Audio Lab", color = Color.White, fontSize = 22.sp)
        Text("DSP is not connected to playback yet.", color = Color(0xFFD0D9EA), fontSize = 12.sp)
        GlassPanel {
            Text("12-band graphic EQ", color = Color.White)
            Slider(value = eq, onValueChange = { eq = it }, valueRange = -1f..1f)
            Text("12 frequency bands planned", color = Color(0xFFB9C5DD))
        }
        GlassPanel {
            Text("12-band parametric EQ", color = Color.White)
            Text("Peaking, low/high shelf, low-pass, band-pass and notch filters.", color = Color(0xFFB9C5DD))
            Text("Frequency, gain, Q and per-band bypass planned.", color = Color(0xFFB9C5DD))
        }
        GlassPanel {
            Text("Tone control", color = Color.White)
            Slider(value = tone, onValueChange = { tone = it }, valueRange = -1f..1f)
            Text("Effects, reverb and compressor planned.", color = Color(0xFFB9C5DD))
        }
    }
}

@Composable
private fun CustomizeScreen() {
    var glass by remember { mutableFloatStateOf(0.65f) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Customize", color = Color.White, fontSize = 22.sp)
        GlassPanel {
            Text("Glass transparency", color = Color.White)
            Slider(value = glass, onValueChange = { glass = it })
            Text("Full layout editing and saved preferences planned.", color = Color(0xFFB9C5DD))
        }
    }
}

@Composable
private fun GlassPanel(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp), content = { content() })
}
