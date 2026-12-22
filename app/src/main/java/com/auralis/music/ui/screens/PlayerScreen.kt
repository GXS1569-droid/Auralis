package com.auralis.music.ui.screens

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.data.library.AudioMetadataMapper
import com.auralis.music.audio.media3.AudioProcessorTimingSnapshot
import com.auralis.music.audio.media3.AudioProcessorTimingThresholds
import com.auralis.music.playback.AudioLifecycleEventKind
import com.auralis.music.playback.CommandTraceStage
import com.auralis.music.playback.PlaybackBuildInfo
import com.auralis.music.playback.PlaybackDiagnosticFormatter
import com.auralis.music.playback.PlaybackDiagnosticsSnapshot
import com.auralis.music.playback.PlaybackQueueLogic
import com.auralis.music.playback.PlaybackStatus
import com.auralis.music.playback.PlaybackUiState
import com.auralis.music.playback.PlayerSeekMath
import com.auralis.music.playback.RepeatModeOption
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisIcons
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.theme.AlbumArtworkThemeLoader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

object PlayerTestTags {
    const val SeekBar = "player_seek_bar"
    const val ShuffleButton = "player_shuffle_button"
    const val PreviousButton = "player_previous_button"
    const val PlayPauseButton = "player_play_pause_button"
    const val NextButton = "player_next_button"
    const val RepeatButton = "player_repeat_button"
    const val ReconnectButton = "player_reconnect_button"
    const val StatusBanner = "player_status_banner"
    const val EmptyQueueCta = "player_empty_queue_cta"
    const val ControlFeedbackBanner = "player_control_feedback_banner"
    const val DiagnosticsToggle = "player_diagnostics_toggle"
    const val DiagnosticsPanel = "player_diagnostics_panel"
    const val BuildInfoSection = "player_build_info_section"
    const val CommandTraceSection = "player_command_trace_section"
    const val CommandTraceClearButton = "player_command_trace_clear_button"
}

@Composable
fun PlayerScreen(
    playbackState: PlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectQueueIndex: (Int) -> Unit,
    onDismissError: () -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    diagnostics: PlaybackDiagnosticsSnapshot = PlaybackDiagnosticsSnapshot(),
    onReconnect: () -> Unit = {},
    buildInfo: PlaybackBuildInfo = PlaybackBuildInfo(),
    onTraceUiTap: (control: String, detail: String) -> Unit = { _, _ -> },
    onClearCommandTrace: () -> Unit = {}
) {
    val palette = AuralisPalette.current
    val currentTrack = playbackState.currentTrack
    var isDraggingSeek by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }
    var lastLocalTap by remember { mutableStateOf<String?>(null) }
    var lastLocalTapFeedbackSeq by remember { mutableStateOf<Long?>(null) }

    fun recordLocalTap(control: String, detail: String) {
        lastLocalTap = "Tap received: $control ($detail)"
        lastLocalTapFeedbackSeq = diagnostics.latestControlFeedback?.sequence
        onTraceUiTap(control, detail)
    }

    LaunchedEffect(currentTrack?.id) {
        isDraggingSeek = false
    }

    val displayedFraction = if (isDraggingSeek) dragFraction else playbackState.progressFraction
    val displayedPositionMs = if (isDraggingSeek) {
        PlayerSeekMath.positionMsFromFraction(dragFraction, playbackState.durationMs)
    } else {
        playbackState.positionMs
    }

    val subtitle = when {
        currentTrack != null && playbackState.queue.size > 1 ->
            "Track ${playbackState.currentIndex + 1} of ${playbackState.queue.size}"
        currentTrack != null -> currentTrack.album
        else -> "No active media session"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AuralisScreenHeader(
            title = "Player",
            subtitle = subtitle
        )

        Spacer(modifier = Modifier.height(24.dp))

        val context = LocalContext.current
        val appContext = remember(context) { context.applicationContext }
        val artworkUri = currentTrack?.artworkUri
        val artworkBitmap by produceState<ImageBitmap?>(
            initialValue = null,
            key1 = artworkUri,
            key2 = appContext
        ) {
            if (artworkUri.isNullOrBlank()) {
                value = null
                return@produceState
            }
            value = null
            value = withContext(Dispatchers.IO) {
                val parsed = try {
                    Uri.parse(artworkUri)
                } catch (_: Exception) {
                    return@withContext null
                }
                val scheme = parsed.scheme?.lowercase()
                if (scheme != "content" && scheme != "file") return@withContext null
                ensureActive()
                val bitmap = AlbumArtworkThemeLoader.decodeSampledBitmap(
                    context = appContext,
                    uri = parsed,
                    targetSizePx = 512
                ) ?: return@withContext null
                try {
                    ensureActive()
                    bitmap.asImageBitmap()
                } catch (_: Exception) {
                    null
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .widthIn(max = 320.dp)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(28.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF0F1933),
                            Color(0xFF100E26),
                            Color(0xFF070B18)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = if (playbackState.isPlaying) {
                        Brush.verticalGradient(
                            colors = listOf(palette.borderHighlight, palette.secondary.copy(alpha = 0.28f))
                        )
                    } else {
                        Brush.verticalGradient(
                            colors = listOf(AuralisColors.GlassHighlight, AuralisColors.GlassBorder)
                        )
                    },
                    shape = RoundedCornerShape(28.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            val loadedArtwork = artworkBitmap
            if (loadedArtwork != null) {
                Image(
                    bitmap = loadedArtwork,
                    contentDescription = currentTrack?.album?.let { "Album artwork for $it" } ?: "Album artwork",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (playbackState.status == PlaybackStatus.Buffering) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x66050711)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = palette.accent,
                            trackColor = AuralisColors.GlassBorder,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
            } else {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(palette.accent.copy(alpha = 0.20f), Color.Transparent),
                            center = Offset(size.width * 0.3f, size.height * 0.25f),
                            radius = size.minDimension * 0.65f
                        ),
                        center = Offset(size.width * 0.3f, size.height * 0.25f),
                        radius = size.minDimension * 0.65f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(palette.secondary.copy(alpha = 0.18f), Color.Transparent),
                            center = Offset(size.width * 0.72f, size.height * 0.74f),
                            radius = size.minDimension * 0.65f
                        ),
                        center = Offset(size.width * 0.72f, size.height * 0.74f),
                        radius = size.minDimension * 0.65f
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(AuralisColors.SurfaceElevated.copy(alpha = 0.75f))
                            .border(0.9.dp, AuralisColors.GlassBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (playbackState.status == PlaybackStatus.Buffering) {
                            CircularProgressIndicator(
                                color = palette.accent,
                                trackColor = AuralisColors.GlassBorder,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(30.dp)
                            )
                        } else {
                            Icon(
                                imageVector = AuralisIcons.MusicNote,
                                contentDescription = "Album artwork placeholder",
                                tint = if (currentTrack != null) palette.accent else AuralisColors.TextMuted,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = if (currentTrack != null) currentTrack.album else "Artwork placeholder",
                        style = MaterialTheme.typography.bodySmall,
                        color = AuralisColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = currentTrack?.title ?: "Nothing playing",
            style = MaterialTheme.typography.headlineSmall,
            color = AuralisColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = currentTrack?.artist ?: "Select a track from your library",
            style = MaterialTheme.typography.bodyMedium,
            color = AuralisColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )

        if (playbackState.isBufferingForPlayback) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Buffering…",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
                textAlign = TextAlign.Center
            )
        }

        if (!playbackState.isConnected && playbackState.hasQueue) {
            Spacer(modifier = Modifier.height(14.dp))
            AuralisGlassPanel(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(PlayerTestTags.StatusBanner),
                cornerRadius = 14.dp,
                borderColor = palette.borderHighlight,
                backgroundColor = AuralisColors.SurfaceElevated.copy(alpha = 0.72f),
                contentPadding = 12.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (playbackState.isConnecting) {
                            "Reconnecting to playback service…"
                        } else {
                            "Playback service disconnected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AuralisColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    if (!playbackState.isConnecting) {
                        Text(
                            text = "Reconnect",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accent,
                            modifier = Modifier
                                .testTag(PlayerTestTags.ReconnectButton)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button, onClick = onReconnect)
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        if (playbackState.errorMessage != null) {
            Spacer(modifier = Modifier.height(16.dp))
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 14.dp,
                borderColor = Color(0x55FF7A7A),
                backgroundColor = Color(0x22FF5A5A),
                contentPadding = 12.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = playbackState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = AuralisColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Dismiss",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onDismissError)
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Column(modifier = Modifier.fillMaxWidth()) {
            val seekEnabled = currentTrack != null && playbackState.durationMs > 0L
            val latestDurationMs by rememberUpdatedState(playbackState.durationMs)
            val latestOnSeekTo by rememberUpdatedState(onSeekTo)
            val latestRecordLocalTap by rememberUpdatedState<(String, String) -> Unit> { control, detail ->
                recordLocalTap(control, detail)
            }
            val seekStateText = "${AudioMetadataMapper.formatDuration(displayedPositionMs)} of ${
                PlaybackQueueLogic.formatDurationOrPlaceholder(playbackState.durationMs)
            }"
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag(PlayerTestTags.SeekBar)
                    .semantics {
                        contentDescription = "Playback seek bar"
                        stateDescription = seekStateText
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = displayedFraction.coerceIn(0f, 1f),
                            range = 0f..1f
                        )
                        if (seekEnabled) {
                            setProgress { targetValue ->
                                val targetMs = PlayerSeekMath.positionMsFromFraction(
                                    fraction = targetValue,
                                    durationMs = latestDurationMs
                                )
                                latestRecordLocalTap("Seek bar", "a11y target=${targetMs}ms")
                                latestOnSeekTo(targetMs)
                                true
                            }
                        } else {
                            disabled()
                        }
                    }
                    .let { base ->
                        if (!seekEnabled) {
                            base
                        } else {
                            base.pointerInput(currentTrack?.id, seekEnabled) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val widthPx = size.width.toFloat()
                                    if (widthPx <= 0f || latestDurationMs <= 0L) return@awaitEachGesture

                                    val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                                        change.consume()
                                    }

                                    if (dragStart == null) {
                                        val releaseChange = currentEvent.changes.firstOrNull { it.id == down.id }
                                        if (releaseChange != null && !releaseChange.pressed && !releaseChange.isConsumed) {
                                            releaseChange.consume()
                                            val tapFraction = PlayerSeekMath.fractionFromX(
                                                x = releaseChange.position.x,
                                                widthPx = size.width.toFloat()
                                            ) ?: return@awaitEachGesture
                                            val tapTargetMs = PlayerSeekMath.positionMsFromFraction(
                                                fraction = tapFraction,
                                                durationMs = latestDurationMs
                                            )
                                            latestRecordLocalTap("Seek bar", "tap target=${tapTargetMs}ms")
                                            latestOnSeekTo(tapTargetMs)
                                        }
                                        return@awaitEachGesture
                                    }

                                    val initialFraction = PlayerSeekMath.fractionFromX(
                                        x = dragStart.position.x,
                                        widthPx = size.width.toFloat()
                                    ) ?: return@awaitEachGesture
                                    isDraggingSeek = true
                                    dragFraction = initialFraction
                                    var completed = false
                                    try {
                                        completed = horizontalDrag(dragStart.id) { change ->
                                            change.consume()
                                            PlayerSeekMath.fractionFromX(
                                                x = change.position.x,
                                                widthPx = size.width.toFloat()
                                            )?.let { dragFraction = it }
                                        }
                                    } finally {
                                        val targetMs = PlayerSeekMath.positionMsFromFraction(
                                            fraction = dragFraction,
                                            durationMs = latestDurationMs
                                        )
                                        isDraggingSeek = false
                                        if (completed && latestDurationMs > 0L) {
                                            latestRecordLocalTap("Seek bar", "drag target=${targetMs}ms")
                                            latestOnSeekTo(targetMs)
                                        }
                                    }
                                }
                            }
                        }
                    }
            ) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                val centerY = size.height / 2f
                val thumbRadiusPx = if (isDraggingSeek) 8.dp.toPx() else 6.dp.toPx()
                val safeFraction = if (displayedFraction.isFinite()) displayedFraction.coerceIn(0f, 1f) else 0f
                val activeX = (safeFraction * size.width).coerceIn(0f, size.width)
                drawLine(
                    color = AuralisColors.GlassBorder,
                    start = Offset(0f, centerY),
                    end = Offset(size.width, centerY),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                if (activeX > 0f) {
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(palette.accent, palette.secondary)
                        ),
                        start = Offset(0f, centerY),
                        end = Offset(activeX, centerY),
                        strokeWidth = 4.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                drawCircle(
                    color = if (seekEnabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                    radius = thumbRadiusPx,
                    center = Offset(
                        PlayerSeekMath.thumbCenterX(
                            fraction = safeFraction,
                            widthPx = size.width,
                            thumbRadiusPx = thumbRadiusPx
                        ),
                        centerY
                    )
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = AudioMetadataMapper.formatDuration(displayedPositionMs),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
                Text(
                    text = PlaybackQueueLogic.formatDurationOrPlaceholder(playbackState.durationMs),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            TransportIconButton(
                icon = AuralisIcons.Shuffle,
                description = if (playbackState.shuffleEnabled) "Shuffle on" else "Shuffle off",
                tint = if (playbackState.shuffleEnabled) palette.accent else AuralisColors.TextMuted,
                enabled = playbackState.hasQueue,
                testTag = PlayerTestTags.ShuffleButton,
                onClick = {
                    recordLocalTap("Shuffle", "target=${!playbackState.shuffleEnabled}")
                    onToggleShuffle()
                }
            )
            TransportIconButton(
                icon = AuralisIcons.SkipPrevious,
                description = "Previous track",
                tint = if (playbackState.canSkipPrevious) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                enabled = playbackState.canSkipPrevious,
                testTag = PlayerTestTags.PreviousButton,
                onClick = {
                    recordLocalTap("Previous", "index=${playbackState.currentIndex}")
                    onSkipPrevious()
                }
            )
            val playPauseStateDescription = when {
                !playbackState.hasQueue -> "Disabled: no track queued"
                playbackState.isBufferingForPlayback -> "Buffering"
                playbackState.isPlaying -> "Playing"
                else -> "Paused"
            }
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .testTag(PlayerTestTags.PlayPauseButton)
                    .semantics { stateDescription = playPauseStateDescription }
                    .clip(CircleShape)
                    .background(
                        if (playbackState.hasQueue) {
                            Brush.linearGradient(
                                colors = listOf(palette.accent, palette.secondary)
                            )
                        } else {
                            Brush.linearGradient(
                                colors = listOf(
                                    palette.accent.copy(alpha = 0.24f),
                                    palette.secondary.copy(alpha = 0.24f)
                                )
                            )
                        }
                    )
                    .border(0.9.dp, AuralisColors.GlassHighlight, CircleShape)
                    .clickable(
                        enabled = playbackState.hasQueue,
                        role = Role.Button,
                        onClick = {
                            recordLocalTap(
                                "Play/Pause",
                                "isPlaying=${playbackState.isPlaying},pwr=${playbackState.playWhenReady}"
                            )
                            onTogglePlayPause()
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (playbackState.showPauseIcon) AuralisIcons.Pause else AuralisIcons.Play,
                    contentDescription = if (playbackState.showPauseIcon) "Pause" else "Play",
                    tint = if (playbackState.hasQueue) palette.onAccent else AuralisColors.TextSecondary,
                    modifier = Modifier.size(28.dp)
                )
            }
            TransportIconButton(
                icon = AuralisIcons.SkipNext,
                description = "Next track",
                tint = if (playbackState.canSkipNext) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                enabled = playbackState.canSkipNext,
                testTag = PlayerTestTags.NextButton,
                onClick = {
                    recordLocalTap("Next", "index=${playbackState.currentIndex}")
                    onSkipNext()
                }
            )
            TransportIconButton(
                icon = AuralisIcons.Repeat,
                description = when (playbackState.repeatMode) {
                    RepeatModeOption.Off -> "Repeat off"
                    RepeatModeOption.All -> "Repeat all"
                    RepeatModeOption.One -> "Repeat one"
                },
                tint = when (playbackState.repeatMode) {
                    RepeatModeOption.Off -> AuralisColors.TextMuted
                    RepeatModeOption.All -> palette.accent
                    RepeatModeOption.One -> palette.secondary
                },
                enabled = playbackState.hasQueue,
                badgeText = if (playbackState.repeatMode == RepeatModeOption.One) "1" else null,
                testTag = PlayerTestTags.RepeatButton,
                onClick = {
                    recordLocalTap("Repeat", "current=${playbackState.repeatMode.name}")
                    onCycleRepeat()
                }
            )
        }

        val controlHintText = when {
            !playbackState.hasQueue -> "Load a track from Library to enable playback controls"
            currentTrack != null && playbackState.durationMs <= 0L -> "Track duration unavailable — seeking disabled"
            else -> null
        }
        if (controlHintText != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = controlHintText,
                style = MaterialTheme.typography.bodySmall,
                color = AuralisColors.TextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        val latestFeedback = diagnostics.latestControlFeedback
        val showLocalTap = lastLocalTap != null &&
            (latestFeedback == null || latestFeedback.sequence == lastLocalTapFeedbackSeq)
        val feedbackText = if (showLocalTap) {
            lastLocalTap
        } else {
            latestFeedback?.let { "${it.control}: ${it.message}" }
        }
        val feedbackIsWarning = !showLocalTap && latestFeedback?.isWarningOrError == true
        if (feedbackText != null) {
            Spacer(modifier = Modifier.height(10.dp))
            AuralisGlassPanel(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(PlayerTestTags.ControlFeedbackBanner),
                cornerRadius = 12.dp,
                tier = AuralisGlassTier.Subtle,
                borderColor = if (feedbackIsWarning) Color(0x55FF7A7A) else AuralisColors.GlassBorderSubtle,
                backgroundColor = if (feedbackIsWarning) {
                    Color(0x22FF5A5A)
                } else {
                    AuralisColors.SurfaceElevated.copy(alpha = 0.48f)
                },
                contentPadding = 10.dp
            ) {
                Text(
                    text = feedbackText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (feedbackIsWarning) Color(0xFFFF8A8A) else AuralisColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        if (!playbackState.hasQueue) {
            AuralisGlassPanel(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(PlayerTestTags.EmptyQueueCta),
                cornerRadius = 18.dp,
                tier = AuralisGlassTier.Secondary,
                onClick = onOpenLibrary,
                contentPadding = 16.dp
            ) {
                Text(
                    text = "Browse Library to start playback",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.accent,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Tap any indexed song in your Library to load the queue and start local Media3 playback.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AuralisColors.TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            AuralisSectionHeader(
                title = "Queue",
                subtitle = "${playbackState.queue.size} ${if (playbackState.queue.size == 1) "track" else "tracks"} queued"
            )
            Spacer(modifier = Modifier.height(10.dp))
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                tier = AuralisGlassTier.Subtle,
                contentPadding = 12.dp
            ) {
                val window = PlaybackQueueLogic.computeVisibleQueueWindow(
                    queueSize = playbackState.queue.size,
                    currentIndex = playbackState.currentIndex,
                    maxVisible = 12
                )
                val visibleQueue = playbackState.queue.subList(window.startIndex, window.endExclusive)
                val hiddenAfter = playbackState.queue.size - window.endExclusive

                if (window.hiddenBefore > 0) {
                    Text(
                        text = "+${window.hiddenBefore} earlier in queue",
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = AuralisColors.TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    )
                }
                visibleQueue.forEachIndexed { offset, track ->
                    val queueIndex = window.startIndex + offset
                    val isCurrent = queueIndex == playbackState.currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCurrent) palette.accentMuted else Color.Transparent)
                            .semantics {
                                if (isCurrent) {
                                    stateDescription = if (playbackState.isPlaying) {
                                        "Currently playing"
                                    } else {
                                        "Currently selected"
                                    }
                                }
                            }
                            .clickable(role = Role.Button) {
                                recordLocalTap("Queue item", "index=$queueIndex,trackId=${track.id}")
                                onSelectQueueIndex(queueIndex)
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${queueIndex + 1}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = if (isCurrent) palette.accent else AuralisColors.TextMuted,
                            modifier = Modifier.width(28.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (isCurrent) AuralisColors.TextPrimary else AuralisColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = AuralisColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (offset < visibleQueue.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            thickness = 1.dp,
                            color = AuralisColors.GlassBorderSubtle
                        )
                    }
                }
                if (hiddenAfter > 0) {
                    Text(
                        text = "+$hiddenAfter more in queue",
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = AuralisColors.TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
        PlaybackDiagnosticsSection(
            diagnostics = diagnostics,
            buildInfo = buildInfo,
            onClearCommandTrace = onClearCommandTrace
        )
    }
}

@Composable
private fun PlaybackDiagnosticsSection(
    diagnostics: PlaybackDiagnosticsSnapshot,
    buildInfo: PlaybackBuildInfo,
    onClearCommandTrace: () -> Unit
) {
    val palette = AuralisPalette.current
    val clipboardManager = LocalClipboardManager.current
    var expanded by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val effectiveBuildInfo = if (diagnostics.buildInfo.buildId != "unknown") {
        diagnostics.buildInfo
    } else {
        buildInfo
    }

    val lifecycleSummary = remember(diagnostics.commandTraceEvents) {
        PlaybackDiagnosticFormatter.summarizeLifecycleCorrelation(diagnostics.commandTraceEvents)
    }

    val diagnosticsText = remember(diagnostics, effectiveBuildInfo, lifecycleSummary) {
        buildString {
            appendLine("Playback Diagnostics")
            appendLine("Version: ${effectiveBuildInfo.versionName} (${effectiveBuildInfo.versionCode})")
            appendLine("Build ID: ${effectiveBuildInfo.buildId}")
            appendLine("Build Time (UTC): ${effectiveBuildInfo.buildTimestamp}")
            appendLine("Stage 1 Marker: ${effectiveBuildInfo.stage1Marker}")
            appendLine("Service: ${if (diagnostics.serviceConnected) "Connected" else "Disconnected"}")
            appendLine("Queue Size: ${diagnostics.queueSize}")
            appendLine("Commands: ${diagnostics.availableCommandsSummary}")
            appendLine("Track ID: ${diagnostics.selectedTrackId ?: "None"}")
            appendLine("Media URI: ${diagnostics.mediaUri ?: "None"}")
            appendLine("MIME Type: ${diagnostics.mimeType ?: "None"}")
            appendLine("Playback State: ${diagnostics.playbackState}")
            appendLine("playWhenReady: ${diagnostics.playWhenReady}")
            appendLine("isPlaying: ${diagnostics.isPlaying}")
            appendLine("Suppression: ${diagnostics.suppressionReason}")
            appendLine("Audio Session: ${diagnostics.audioSessionId}")
            appendLine("Lifecycle Summary: $lifecycleSummary")
            appendLine("Last Transition: ${diagnostics.lastSuccessfulTransition ?: "None"}")
            appendLine("Last Error: ${diagnostics.lastError?.toDisplayString() ?: "None"}")
            val timing = diagnostics.processorTiming
            val procThreshMs = AudioProcessorTimingSnapshot.formatNsAsMs(
                AudioProcessorTimingThresholds.LONG_PROCESSING_THRESHOLD_NS
            )
            val gapThreshMs = AudioProcessorTimingSnapshot.formatNsAsMs(
                AudioProcessorTimingThresholds.LONG_INTERVAL_THRESHOLD_NS
            )
            appendLine("Audio Pipeline Timing")
            appendLine("Format: ${timing.formatSummary}")
            appendLine("Processed Buffers: ${timing.intervalProcessedBuffers} (lifetime ${timing.totalProcessedBuffers})")
            appendLine("Processed Frames: ${timing.intervalProcessedFrames} (lifetime ${timing.totalProcessedFrames})")
            appendLine(
                "Max Proc Duration: ${AudioProcessorTimingSnapshot.formatNsAsMs(timing.maxProcessingDurationNs)} ms " +
                    "(lifetime ${AudioProcessorTimingSnapshot.formatNsAsMs(timing.lifetimeMaxProcessingDurationNs)} ms)"
            )
            appendLine(
                "Long Proc Calls (>=$procThreshMs ms): ${timing.longProcessingCalls} " +
                    "(lifetime ${timing.lifetimeLongProcessingCalls})"
            )
            appendLine(
                "Max Inter-Call Gap: ${AudioProcessorTimingSnapshot.formatNsAsMs(timing.maxInterCallIntervalNs)} ms " +
                    "(>=$gapThreshMs ms: ${timing.longIntervalCalls}; not proof of underrun)"
            )
            if (diagnostics.screenTimingSnapshots.isNotEmpty()) {
                appendLine("Screen-Transition Timing Snapshots (${diagnostics.screenTimingSnapshots.size})")
                diagnostics.screenTimingSnapshots.takeLast(12).reversed().forEach {
                    appendLine(it.toLogLine())
                }
            }
            diagnostics.latestControlFeedback?.let {
                appendLine("Latest Feedback: [${it.control}] ${it.message}")
            }
            if (diagnostics.commandTraceEvents.isNotEmpty()) {
                appendLine("Playback Command Trace (${diagnostics.commandTraceEvents.size})")
                diagnostics.commandTraceEvents.takeLast(32).reversed().forEach { appendLine(it.toLogLine()) }
            }
            if (diagnostics.recentEvents.isNotEmpty()) {
                appendLine("Recent Events")
                diagnostics.recentEvents.takeLast(8).reversed().forEach { appendLine(it.toLogLine()) }
            }
        }.trim()
    }

    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        tier = AuralisGlassTier.Subtle,
        contentPadding = 14.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(PlayerTestTags.DiagnosticsToggle)
                .clip(RoundedCornerShape(10.dp))
                .semantics {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Playback Diagnostics",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AuralisColors.TextPrimary
                )
                Text(
                    text = if (diagnostics.lastError != null) {
                        "Error recorded"
                    } else if (diagnostics.serviceConnected) {
                        "Connected • ${diagnostics.playbackState}"
                    } else {
                        "Disconnected"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (diagnostics.lastError != null) Color(0xFFFF8A8A) else AuralisColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expanded) "Hide" else "Show",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
                modifier = Modifier.padding(start = 12.dp)
            )
        }

        if (expanded) {
            Column(modifier = Modifier.testTag(PlayerTestTags.DiagnosticsPanel)) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(thickness = 1.dp, color = AuralisColors.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(10.dp))

                Column(modifier = Modifier.testTag(PlayerTestTags.BuildInfoSection)) {
                    Text(
                        text = "Build Identification",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AuralisColors.TextMuted
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    DiagnosticRow("Version", effectiveBuildInfo.versionName)
                    DiagnosticRow("Version Code", effectiveBuildInfo.versionCode.toString())
                    DiagnosticRow("Build ID", effectiveBuildInfo.buildId)
                    DiagnosticRow("Build Time", effectiveBuildInfo.buildTimestamp)
                    DiagnosticRow("Stage 1 Marker", effectiveBuildInfo.stage1Marker)
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(thickness = 1.dp, color = AuralisColors.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(8.dp))

                DiagnosticRow("Service", if (diagnostics.serviceConnected) "Connected" else "Disconnected")
                DiagnosticRow("Queue Size", diagnostics.queueSize.toString())
                DiagnosticRow("Commands", diagnostics.availableCommandsSummary)
                DiagnosticRow("Track ID", diagnostics.selectedTrackId ?: "None")
                DiagnosticRow("Media URI", diagnostics.mediaUri ?: "None")
                DiagnosticRow("MIME Type", diagnostics.mimeType ?: "None")
                DiagnosticRow("Playback State", diagnostics.playbackState)
                DiagnosticRow("playWhenReady", diagnostics.playWhenReady.toString())
                DiagnosticRow("isPlaying", diagnostics.isPlaying.toString())
                DiagnosticRow("Suppression", diagnostics.suppressionReason)
                DiagnosticRow("Audio Session", diagnostics.audioSessionId)
                DiagnosticRow("Lifecycle Summary", lifecycleSummary)
                DiagnosticRow(
                    "Last Transition",
                    diagnostics.lastSuccessfulTransition ?: "None"
                )
                diagnostics.latestControlFeedback?.let { feedback ->
                    DiagnosticRow(
                        "Last Feedback",
                        "[${feedback.control}] ${feedback.message}",
                        valueColor = if (feedback.isWarningOrError) {
                            Color(0xFFFF8A8A)
                        } else {
                            AuralisColors.TextSecondary
                        }
                    )
                }
                DiagnosticRow(
                    "Last Error",
                    diagnostics.lastError?.toDisplayString() ?: "None",
                    valueColor = if (diagnostics.lastError != null) {
                        Color(0xFFFF8A8A)
                    } else {
                        AuralisColors.TextSecondary
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(thickness = 1.dp, color = AuralisColors.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(8.dp))

                val timing = diagnostics.processorTiming
                val procThreshMs = AudioProcessorTimingSnapshot.formatNsAsMs(
                    AudioProcessorTimingThresholds.LONG_PROCESSING_THRESHOLD_NS
                )
                Text(
                    text = "Audio Pipeline Timing",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AuralisColors.TextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                DiagnosticRow("PCM Format", timing.formatSummary)
                DiagnosticRow(
                    "Buffers",
                    "${timing.intervalProcessedBuffers} (tot ${timing.totalProcessedBuffers})"
                )
                DiagnosticRow(
                    "Max Proc",
                    "${AudioProcessorTimingSnapshot.formatNsAsMs(timing.maxProcessingDurationNs)} ms " +
                        "(tot ${AudioProcessorTimingSnapshot.formatNsAsMs(timing.lifetimeMaxProcessingDurationNs)} ms)"
                )
                DiagnosticRow(
                    "Long Calls",
                    "${timing.longProcessingCalls} (tot ${timing.lifetimeLongProcessingCalls}, >=$procThreshMs ms)"
                )
                DiagnosticRow(
                    "Max Gap",
                    "${AudioProcessorTimingSnapshot.formatNsAsMs(timing.maxInterCallIntervalNs)} ms " +
                        "(advisory; long=${timing.longIntervalCalls})"
                )
                if (diagnostics.screenTimingSnapshots.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Screen-Transition Snapshots (${diagnostics.screenTimingSnapshots.size})",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AuralisColors.TextMuted
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    diagnostics.screenTimingSnapshots.takeLast(6).reversed().forEach { snap ->
                        Text(
                            text = snap.toLogLine(),
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(thickness = 1.dp, color = AuralisColors.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(8.dp))

                Column(modifier = Modifier.testTag(PlayerTestTags.CommandTraceSection)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Playback Command Trace (${diagnostics.commandTraceEvents.size})",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = AuralisColors.TextMuted,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Clear",
                                style = MaterialTheme.typography.labelMedium,
                                color = AuralisColors.TextSecondary,
                                modifier = Modifier
                                    .testTag(PlayerTestTags.CommandTraceClearButton)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) {
                                        copied = false
                                        onClearCommandTrace()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                            Text(
                                text = if (copied) "Copied" else "Copy",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) {
                                        clipboardManager.setText(AnnotatedString(diagnosticsText))
                                        copied = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    if (diagnostics.commandTraceEvents.isEmpty()) {
                        Text(
                            text = "No control interactions recorded yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AuralisColors.TextMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        )
                    } else {
                        diagnostics.commandTraceEvents.takeLast(32).reversed().forEach { event ->
                            val kind = PlaybackDiagnosticFormatter.classifyLifecycleControl(event.control)
                            val lineColor = when {
                                event.isError ||
                                    event.stage == CommandTraceStage.COMMAND_REJECTED ||
                                    event.stage == CommandTraceStage.COMMAND_FAILED -> Color(0xFFFF8A8A)
                                event.stage == CommandTraceStage.STATE_CHANGED -> palette.accent
                                kind == AudioLifecycleEventKind.SCREEN -> AuralisColors.TextPrimary
                                kind == AudioLifecycleEventKind.AUDIO_DEVICE ||
                                    kind == AudioLifecycleEventKind.AUDIO_SESSION ||
                                    kind == AudioLifecycleEventKind.AUDIO_PIPELINE -> palette.secondary
                                else -> AuralisColors.TextSecondary
                            }
                            Text(
                                text = event.toLogLine(),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = lineColor,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                            )
                        }
                    }
                }

                if (diagnostics.recentEvents.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(thickness = 1.dp, color = AuralisColors.GlassBorderSubtle)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Recent Events",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = AuralisColors.TextMuted
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    diagnostics.recentEvents.takeLast(8).reversed().forEach { event ->
                        Text(
                            text = event.toLogLine(),
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = if (event.error != null) Color(0xFFFF8A8A) else AuralisColors.TextSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
    valueColor: Color = AuralisColors.TextSecondary
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = AuralisColors.TextMuted,
            modifier = Modifier.width(108.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = valueColor,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun TransportIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    enabled: Boolean,
    badgeText: String? = null,
    testTag: String? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .let { base -> if (testTag != null) base.testTag(testTag) else base }
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        if (badgeText != null) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = tint,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 7.dp, bottom = 7.dp)
            )
        }
    }
}
