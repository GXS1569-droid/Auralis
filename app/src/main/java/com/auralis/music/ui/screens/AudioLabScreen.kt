package com.auralis.music.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.CrossfadeSettingsSpec
import com.auralis.music.audio.dsp.DynamicCompressorSpec
import com.auralis.music.audio.dsp.RoomReverbSpec
import com.auralis.music.audio.dsp.SpatialStereoSpec
import com.auralis.music.audio.visualization.AudioVisualizationHub
import com.auralis.music.audio.visualization.LoudnessMeterSpec
import com.auralis.music.audio.visualization.SpectrumAnalyzerSpec
import com.auralis.music.audio.visualization.VisualizationConfig
import com.auralis.music.audio.visualization.VisualizationFrame
import com.auralis.music.audio.visualization.VisualizationRefreshRate
import com.auralis.music.audio.visualization.WaveformSpec
import com.auralis.music.playback.AudioProcessingRuntimeSnapshot
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val SPATIAL_WIDTH_SLIDER_STEPS = 39 // 0.00 to 2.00 in 0.05 (5%) steps (40 intervals)
private const val COMPRESSOR_THRESHOLD_SLIDER_STEPS = 119 // -60.0 to 0.0 dBFS in 0.5 dB steps
private const val COMPRESSOR_RATIO_SLIDER_STEPS = 37 // 1.0 to 20.0 in 0.5 steps
private const val COMPRESSOR_KNEE_SLIDER_STEPS = 47 // 0.0 to 24.0 dB in 0.5 dB steps
private const val COMPRESSOR_MAKEUP_SLIDER_STEPS = 35 // 0.0 to 18.0 dB in 0.5 dB steps
private const val REVERB_PARAM_SLIDER_STEPS = 99 // 0.00 to 1.00 in 0.01 (1%) steps (100 intervals)
private const val CROSSFADE_DURATION_SLIDER_STEPS = 21 // 1.0 to 12.0 s in 0.5 s steps (22 intervals)
private const val VIS_SENSITIVITY_SLIDER_STEPS = 35 // -18 to +18 dB in 1 dB steps (36 intervals)

private data class LabFeatureItem(
    val title: String,
    val description: String,
    val status: String
)

private val plannedEffects = emptyList<LabFeatureItem>()

@Composable
fun AudioLabScreen(
    snapshot: AudioProcessingRuntimeSnapshot = AudioProcessingRuntimeSnapshot.DEFAULT,
    isConnected: Boolean = false,
    onMutateState: ((AudioProcessingState) -> AudioProcessingState) -> Unit = {},
    onRefreshState: () -> Unit = {},
    onFlushPendingState: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    val currentState = snapshot.state
    val latestOnMutateState by rememberUpdatedState(onMutateState)
    val latestOnFlushPendingState by rememberUpdatedState(onFlushPendingState)

    LaunchedEffect(Unit) {
        onRefreshState()
    }

    val spatialEnabled = currentState.spatialStereoEnabled
    val spatialWidth = currentState.spatialStereoWidth.coerceIn(
        SpatialStereoSpec.MIN_WIDTH,
        SpatialStereoSpec.MAX_WIDTH
    )
    val isNeutral = SpatialStereoUiMath.isNeutralWidth(spatialWidth)
    val formattedWidth = SpatialStereoUiMath.formatWidthPercent(spatialWidth)

    val spatialStatusLine = when {
        !isConnected -> "Connecting to playback service…"
        snapshot.isProcessorActive && snapshot.sampleRateHz > 0 -> {
            val rate = AudioEffectsUiMath.formatSampleRateLabel(snapshot.sampleRateHz)
            if (spatialEnabled) {
                "$rate PCM active · Mid/Side width $formattedWidth (mono sources pass through)"
            } else {
                "$rate PCM ready · Spatial Stereo bypassed"
            }
        }
        spatialEnabled -> "Standby · engages on supported stereo PCM playback"
        else -> "Bypassed · awaits supported stereo PCM playback"
    }

    val compressorEnabled = currentState.compressorEnabled
    val compressorThresholdDb = DynamicCompressorSpec.normalizeThresholdDb(currentState.compressorThresholdDb)
    val compressorRatio = DynamicCompressorSpec.normalizeRatio(currentState.compressorRatio)
    val compressorAttackMs = DynamicCompressorSpec.normalizeAttackMs(currentState.compressorAttackMs)
    val compressorReleaseMs = DynamicCompressorSpec.normalizeReleaseMs(currentState.compressorReleaseMs)
    val compressorKneeDb = DynamicCompressorSpec.normalizeKneeDb(currentState.compressorKneeDb)
    val compressorMakeupGainDb = DynamicCompressorSpec.normalizeMakeupGainDb(currentState.compressorMakeupGainDb)
    val compressorAtDefaults = DynamicCompressorSpec.isAtDefaultParameters(currentState)

    val formattedThreshold = CompressorUiMath.formatDb(compressorThresholdDb)
    val formattedRatio = CompressorUiMath.formatRatio(compressorRatio)
    val formattedAttack = CompressorUiMath.formatMs(compressorAttackMs)
    val formattedRelease = CompressorUiMath.formatMs(compressorReleaseMs)
    val formattedKnee = CompressorUiMath.formatKneeDb(compressorKneeDb)
    val formattedMakeup = CompressorUiMath.formatMakeupDb(compressorMakeupGainDb)

    val compressorStatusLine = when {
        !isConnected -> "Connecting to playback service…"
        snapshot.isProcessorActive && snapshot.sampleRateHz > 0 -> {
            val rate = AudioEffectsUiMath.formatSampleRateLabel(snapshot.sampleRateHz)
            if (compressorEnabled) {
                "$rate PCM active · $formattedThreshold · $formattedRatio"
            } else {
                "$rate PCM ready · Dynamic Compressor bypassed"
            }
        }
        compressorEnabled -> "Standby · engages on supported PCM playback"
        else -> "Bypassed · awaits supported PCM playback"
    }

    val reverbEnabled = currentState.reverbEnabled
    val reverbRoomSize = RoomReverbSpec.normalizeRoomSize(currentState.reverbRoomSize)
    val reverbDamping = RoomReverbSpec.normalizeDamping(currentState.reverbDamping)
    val reverbWetLevel = RoomReverbSpec.normalizeWetLevel(currentState.reverbWetLevel)
    val reverbDryLevel = RoomReverbSpec.normalizeDryLevel(currentState.reverbDryLevel)
    val reverbStereoWidth = RoomReverbSpec.normalizeStereoWidth(currentState.reverbStereoWidth)
    val reverbAtDefaults = RoomReverbSpec.isAtDefaultParameters(currentState)

    val formattedRoomSize = RoomReverbUiMath.formatPercent(reverbRoomSize)
    val formattedDamping = RoomReverbUiMath.formatPercent(reverbDamping)
    val formattedWetLevel = RoomReverbUiMath.formatPercent(reverbWetLevel)
    val formattedDryLevel = RoomReverbUiMath.formatPercent(reverbDryLevel)
    val formattedReverbWidth = RoomReverbUiMath.formatPercent(reverbStereoWidth)

    val reverbStatusLine = when {
        !isConnected -> "Connecting to playback service…"
        snapshot.isProcessorActive && snapshot.sampleRateHz > 0 -> {
            val rate = AudioEffectsUiMath.formatSampleRateLabel(snapshot.sampleRateHz)
            if (reverbEnabled) {
                "$rate PCM active · Room $formattedRoomSize · Wet $formattedWetLevel"
            } else {
                "$rate PCM ready · Room Reverb bypassed"
            }
        }
        reverbEnabled -> "Standby · engages on supported PCM playback"
        else -> "Bypassed · awaits supported PCM playback"
    }

    val crossfadeEnabled = currentState.crossfadeEnabled
    val crossfadeDurationSec = CrossfadeSettingsSpec.normalizeDurationSec(currentState.crossfadeDurationSec)
    val crossfadeAtDefaults = CrossfadeSettingsSpec.isAtDefaultParameters(currentState)
    val formattedCrossfadeDuration = CrossfadeUiMath.formatDurationSec(crossfadeDurationSec)

    val crossfadeStatusLine = when {
        !isConnected -> "Connecting to playback service…"
        crossfadeEnabled -> "Enabled · $formattedCrossfadeDuration equal-power overlap on automatic transitions"
        else -> "Disabled · standard playback transitions"
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        item {
            AuralisScreenHeader(
                title = "Audio Lab",
                subtitle = "Audio processing and visualization workspace"
            )
        }

        item {
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                tier = AuralisGlassTier.Primary,
                borderColor = palette.secondary.copy(alpha = 0.28f),
                contentPadding = 18.dp
            ) {
                Text(
                    text = "Signal path overview",
                    style = MaterialTheme.typography.titleMedium,
                    color = AuralisColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Signal order: Spatial Stereo → Dynamic Compressor → Room Reverb → Post-DSP visualization tap. Dual-player overlapping crossfade blends tracks across queue transitions.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AuralisColors.TextSecondary
                )
            }
        }

        // Active Spatial Stereo control panel
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Spatial stereo",
                    subtitle = "Mono-compatible Mid/Side width shaping · zero added delay"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 22.dp,
                    tier = AuralisGlassTier.Primary,
                    accentBorder = spatialEnabled,
                    contentPadding = 18.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = spatialEnabled,
                                role = Role.Switch,
                                onValueChange = { enabled ->
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.setSpatialStereoEnabled(
                                            state = current,
                                            enabled = enabled,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spatial stereo",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = AuralisColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = spatialStatusLine,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = if (spatialEnabled && snapshot.isProcessorActive) {
                                    palette.accent
                                } else {
                                    AuralisColors.TextSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = spatialEnabled,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = AuralisColors.TextPrimary,
                                checkedTrackColor = palette.accent.copy(alpha = 0.52f),
                                checkedBorderColor = palette.accent,
                                uncheckedThumbColor = AuralisColors.TextSecondary,
                                uncheckedTrackColor = AuralisColors.Surface,
                                uncheckedBorderColor = AuralisColors.GlassBorder
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (spatialEnabled) "Stereo width" else "Saved stereo width (bypassed)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AuralisColors.TextSecondary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = formattedWidth,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = if (spatialEnabled) palette.accent else AuralisColors.TextPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Slider(
                        value = spatialWidth,
                        onValueChange = { rawValue ->
                            val snapped = SpatialStereoUiMath.snapWidthToStep(rawValue)
                            latestOnMutateState { current ->
                                if (snapped == current.spatialStereoWidth) {
                                    current
                                } else {
                                    AudioProcessingOperations.setSpatialStereoWidth(
                                        state = current,
                                        width = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() },
                        valueRange = SpatialStereoSpec.MIN_WIDTH..SpatialStereoSpec.MAX_WIDTH,
                        steps = SPATIAL_WIDTH_SLIDER_STEPS,
                        colors = SliderDefaults.colors(
                            thumbColor = if (spatialEnabled) palette.accent else AuralisColors.TextSecondary,
                            activeTrackColor = if (spatialEnabled) palette.accent else AuralisColors.TextMuted,
                            inactiveTrackColor = AuralisColors.GlassBorder,
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = "Spatial stereo width"
                                stateDescription = if (spatialEnabled) {
                                    SpatialStereoUiMath.accessibilityLabel(spatialWidth)
                                } else {
                                    "${SpatialStereoUiMath.accessibilityLabel(spatialWidth)}, bypassed"
                                }
                            }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "0% Mono",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                        Text(
                            text = "100% Neutral",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                        Text(
                            text = "200% Wide",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val resetShape = RoundedCornerShape(12.dp)
                    val resetEnabled = !isNeutral
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(resetShape)
                            .background(if (resetEnabled) palette.secondary.copy(alpha = 0.14f) else AuralisColors.Surface)
                            .border(
                                width = 0.9.dp,
                                color = if (resetEnabled) palette.secondary.copy(alpha = 0.45f) else AuralisColors.GlassBorderSubtle,
                                shape = resetShape
                            )
                            .clickable(
                                enabled = resetEnabled,
                                role = Role.Button,
                                onClick = {
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.resetSpatialStereoWidth(
                                            state = current,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .semantics {
                                contentDescription = "Reset spatial stereo width to neutral 100 percent"
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Reset neutral (100%)",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (resetEnabled) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (resetEnabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Constant-peak Mid/Side scaling avoids phase delay and clipping. Mono tracks pass through unchanged.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuralisColors.TextMuted
                    )
                }
            }
        }

        // Active Dynamic Compressor control panel
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Dynamic compressor",
                    subtitle = "Stereo-linked feed-forward compression · soft knee"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 22.dp,
                    tier = AuralisGlassTier.Primary,
                    accentBorder = compressorEnabled,
                    contentPadding = 18.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = compressorEnabled,
                                role = Role.Switch,
                                onValueChange = { enabled ->
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.setCompressorEnabled(
                                            state = current,
                                            enabled = enabled,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Dynamic compressor",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = AuralisColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = compressorStatusLine,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = if (compressorEnabled && snapshot.isProcessorActive) {
                                    palette.accent
                                } else {
                                    AuralisColors.TextSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = compressorEnabled,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = AuralisColors.TextPrimary,
                                checkedTrackColor = palette.accent.copy(alpha = 0.52f),
                                checkedBorderColor = palette.accent,
                                uncheckedThumbColor = AuralisColors.TextSecondary,
                                uncheckedTrackColor = AuralisColors.Surface,
                                uncheckedBorderColor = AuralisColors.GlassBorder
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                    Spacer(modifier = Modifier.height(14.dp))

                    CompressorSliderRow(
                        label = "Threshold",
                        valueText = formattedThreshold,
                        value = compressorThresholdDb,
                        valueRange = DynamicCompressorSpec.MIN_THRESHOLD_DBFS..DynamicCompressorSpec.MAX_THRESHOLD_DBFS,
                        steps = COMPRESSOR_THRESHOLD_SLIDER_STEPS,
                        minLabel = "${CompressorUiMath.MINUS}60 dBFS",
                        maxLabel = "0 dBFS",
                        enabled = compressorEnabled,
                        contentDescription = "Compressor threshold",
                        stateDescription = if (compressorEnabled) formattedThreshold else "$formattedThreshold, bypassed",
                        onValueChange = { rawValue ->
                            val snapped = CompressorUiMath.snapToStep(
                                rawValue = rawValue,
                                minValue = DynamicCompressorSpec.MIN_THRESHOLD_DBFS,
                                maxValue = DynamicCompressorSpec.MAX_THRESHOLD_DBFS,
                                step = DynamicCompressorSpec.THRESHOLD_STEP_DB,
                                fallback = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS
                            )
                            latestOnMutateState { current ->
                                if (snapped == current.compressorThresholdDb) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCompressorThresholdDb(
                                        state = current,
                                        thresholdDb = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Ratio",
                        valueText = formattedRatio,
                        value = compressorRatio,
                        valueRange = DynamicCompressorSpec.MIN_RATIO..DynamicCompressorSpec.MAX_RATIO,
                        steps = COMPRESSOR_RATIO_SLIDER_STEPS,
                        minLabel = "1.0:1",
                        maxLabel = "20.0:1",
                        enabled = compressorEnabled,
                        contentDescription = "Compressor ratio",
                        stateDescription = if (compressorEnabled) formattedRatio else "$formattedRatio, bypassed",
                        onValueChange = { rawValue ->
                            val snapped = CompressorUiMath.snapToStep(
                                rawValue = rawValue,
                                minValue = DynamicCompressorSpec.MIN_RATIO,
                                maxValue = DynamicCompressorSpec.MAX_RATIO,
                                step = DynamicCompressorSpec.RATIO_STEP,
                                fallback = DynamicCompressorSpec.DEFAULT_RATIO
                            )
                            latestOnMutateState { current ->
                                if (snapped == current.compressorRatio) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCompressorRatio(
                                        state = current,
                                        ratio = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Attack",
                        valueText = formattedAttack,
                        value = CompressorUiMath.attackMsToFraction(compressorAttackMs),
                        valueRange = 0f..1f,
                        steps = 0,
                        minLabel = "0.1 ms",
                        maxLabel = "100 ms",
                        enabled = compressorEnabled,
                        contentDescription = "Compressor attack time",
                        stateDescription = if (compressorEnabled) formattedAttack else "$formattedAttack, bypassed",
                        onValueChange = { fraction ->
                            val nextMs = CompressorUiMath.fractionToAttackMs(fraction)
                            latestOnMutateState { current ->
                                if (nextMs == current.compressorAttackMs) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCompressorAttackMs(
                                        state = current,
                                        attackMs = nextMs,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Release",
                        valueText = formattedRelease,
                        value = CompressorUiMath.releaseMsToFraction(compressorReleaseMs),
                        valueRange = 0f..1f,
                        steps = 0,
                        minLabel = "10 ms",
                        maxLabel = "1000 ms",
                        enabled = compressorEnabled,
                        contentDescription = "Compressor release time",
                        stateDescription = if (compressorEnabled) formattedRelease else "$formattedRelease, bypassed",
                        onValueChange = { fraction ->
                            val nextMs = CompressorUiMath.fractionToReleaseMs(fraction)
                            latestOnMutateState { current ->
                                if (nextMs == current.compressorReleaseMs) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCompressorReleaseMs(
                                        state = current,
                                        releaseMs = nextMs,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Knee",
                        valueText = formattedKnee,
                        value = compressorKneeDb,
                        valueRange = DynamicCompressorSpec.MIN_KNEE_DB..DynamicCompressorSpec.MAX_KNEE_DB,
                        steps = COMPRESSOR_KNEE_SLIDER_STEPS,
                        minLabel = "0 dB Hard",
                        maxLabel = "24 dB Soft",
                        enabled = compressorEnabled,
                        contentDescription = "Compressor knee width",
                        stateDescription = if (compressorEnabled) formattedKnee else "$formattedKnee, bypassed",
                        onValueChange = { rawValue ->
                            val snapped = CompressorUiMath.snapToStep(
                                rawValue = rawValue,
                                minValue = DynamicCompressorSpec.MIN_KNEE_DB,
                                maxValue = DynamicCompressorSpec.MAX_KNEE_DB,
                                step = DynamicCompressorSpec.KNEE_STEP_DB,
                                fallback = DynamicCompressorSpec.DEFAULT_KNEE_DB
                            )
                            latestOnMutateState { current ->
                                if (snapped == current.compressorKneeDb) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCompressorKneeDb(
                                        state = current,
                                        kneeDb = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Makeup gain",
                        valueText = formattedMakeup,
                        value = compressorMakeupGainDb,
                        valueRange = DynamicCompressorSpec.MIN_MAKEUP_GAIN_DB..DynamicCompressorSpec.MAX_MAKEUP_GAIN_DB,
                        steps = COMPRESSOR_MAKEUP_SLIDER_STEPS,
                        minLabel = "0 dB",
                        maxLabel = "+18 dB",
                        enabled = compressorEnabled,
                        contentDescription = "Compressor makeup gain",
                        stateDescription = if (compressorEnabled) formattedMakeup else "$formattedMakeup, bypassed",
                        onValueChange = { rawValue ->
                            val snapped = CompressorUiMath.snapToStep(
                                rawValue = rawValue,
                                minValue = DynamicCompressorSpec.MIN_MAKEUP_GAIN_DB,
                                maxValue = DynamicCompressorSpec.MAX_MAKEUP_GAIN_DB,
                                step = DynamicCompressorSpec.MAKEUP_GAIN_STEP_DB,
                                fallback = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB
                            )
                            latestOnMutateState { current ->
                                if (snapped == current.compressorMakeupGainDb) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCompressorMakeupGainDb(
                                        state = current,
                                        makeupGainDb = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    val resetShape = RoundedCornerShape(12.dp)
                    val resetEnabled = !compressorAtDefaults
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(resetShape)
                            .background(if (resetEnabled) palette.secondary.copy(alpha = 0.14f) else AuralisColors.Surface)
                            .border(
                                width = 0.9.dp,
                                color = if (resetEnabled) palette.secondary.copy(alpha = 0.45f) else AuralisColors.GlassBorderSubtle,
                                shape = resetShape
                            )
                            .clickable(
                                enabled = resetEnabled,
                                role = Role.Button,
                                onClick = {
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.resetCompressorDefaults(
                                            state = current,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .semantics {
                                contentDescription = "Reset dynamic compressor parameters to defaults"
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Reset defaults",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (resetEnabled) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (resetEnabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Peak-based broadband stereo-linked detector feeds into Room Reverb. Attack and release scale logarithmically.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuralisColors.TextMuted
                    )
                }
            }
        }

        // Active Room Reverb control panel
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Room reverb",
                    subtitle = "Algorithmic stereo ambience · damped comb & all-pass network"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 22.dp,
                    tier = AuralisGlassTier.Primary,
                    accentBorder = reverbEnabled,
                    contentPadding = 18.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = reverbEnabled,
                                role = Role.Switch,
                                onValueChange = { enabled ->
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.setReverbEnabled(
                                            state = current,
                                            enabled = enabled,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Room reverb",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = AuralisColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = reverbStatusLine,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = if (reverbEnabled && snapshot.isProcessorActive) {
                                    palette.accent
                                } else {
                                    AuralisColors.TextSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = reverbEnabled,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = AuralisColors.TextPrimary,
                                checkedTrackColor = palette.accent.copy(alpha = 0.52f),
                                checkedBorderColor = palette.accent,
                                uncheckedThumbColor = AuralisColors.TextSecondary,
                                uncheckedTrackColor = AuralisColors.Surface,
                                uncheckedBorderColor = AuralisColors.GlassBorder
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                    Spacer(modifier = Modifier.height(14.dp))

                    CompressorSliderRow(
                        label = "Room size",
                        valueText = formattedRoomSize,
                        value = reverbRoomSize,
                        valueRange = RoomReverbSpec.MIN_ROOM_SIZE..RoomReverbSpec.MAX_ROOM_SIZE,
                        steps = REVERB_PARAM_SLIDER_STEPS,
                        minLabel = "0% Small",
                        maxLabel = "100% Large",
                        enabled = reverbEnabled,
                        contentDescription = "Room reverb size",
                        stateDescription = if (reverbEnabled) {
                            RoomReverbUiMath.accessibilityPercent(reverbRoomSize)
                        } else {
                            "${RoomReverbUiMath.accessibilityPercent(reverbRoomSize)}, bypassed"
                        },
                        onValueChange = { rawValue ->
                            val snapped = RoomReverbUiMath.snapToStep(rawValue, RoomReverbSpec.DEFAULT_ROOM_SIZE)
                            latestOnMutateState { current ->
                                if (snapped == current.reverbRoomSize) {
                                    current
                                } else {
                                    AudioProcessingOperations.setReverbRoomSize(
                                        state = current,
                                        roomSize = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Damping",
                        valueText = formattedDamping,
                        value = reverbDamping,
                        valueRange = RoomReverbSpec.MIN_DAMPING..RoomReverbSpec.MAX_DAMPING,
                        steps = REVERB_PARAM_SLIDER_STEPS,
                        minLabel = "0% Bright",
                        maxLabel = "100% Warm",
                        enabled = reverbEnabled,
                        contentDescription = "Room reverb high-frequency damping",
                        stateDescription = if (reverbEnabled) {
                            RoomReverbUiMath.accessibilityPercent(reverbDamping)
                        } else {
                            "${RoomReverbUiMath.accessibilityPercent(reverbDamping)}, bypassed"
                        },
                        onValueChange = { rawValue ->
                            val snapped = RoomReverbUiMath.snapToStep(rawValue, RoomReverbSpec.DEFAULT_DAMPING)
                            latestOnMutateState { current ->
                                if (snapped == current.reverbDamping) {
                                    current
                                } else {
                                    AudioProcessingOperations.setReverbDamping(
                                        state = current,
                                        damping = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Wet level",
                        valueText = formattedWetLevel,
                        value = reverbWetLevel,
                        valueRange = RoomReverbSpec.MIN_WET_LEVEL..RoomReverbSpec.MAX_WET_LEVEL,
                        steps = REVERB_PARAM_SLIDER_STEPS,
                        minLabel = "0%",
                        maxLabel = "100%",
                        enabled = reverbEnabled,
                        contentDescription = "Room reverb wet level",
                        stateDescription = if (reverbEnabled) {
                            RoomReverbUiMath.accessibilityPercent(reverbWetLevel)
                        } else {
                            "${RoomReverbUiMath.accessibilityPercent(reverbWetLevel)}, bypassed"
                        },
                        onValueChange = { rawValue ->
                            val snapped = RoomReverbUiMath.snapToStep(rawValue, RoomReverbSpec.DEFAULT_WET_LEVEL)
                            latestOnMutateState { current ->
                                if (snapped == current.reverbWetLevel) {
                                    current
                                } else {
                                    AudioProcessingOperations.setReverbWetLevel(
                                        state = current,
                                        wetLevel = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Dry level",
                        valueText = formattedDryLevel,
                        value = reverbDryLevel,
                        valueRange = RoomReverbSpec.MIN_DRY_LEVEL..RoomReverbSpec.MAX_DRY_LEVEL,
                        steps = REVERB_PARAM_SLIDER_STEPS,
                        minLabel = "0%",
                        maxLabel = "100%",
                        enabled = reverbEnabled,
                        contentDescription = "Room reverb dry level",
                        stateDescription = if (reverbEnabled) {
                            RoomReverbUiMath.accessibilityPercent(reverbDryLevel)
                        } else {
                            "${RoomReverbUiMath.accessibilityPercent(reverbDryLevel)}, bypassed"
                        },
                        onValueChange = { rawValue ->
                            val snapped = RoomReverbUiMath.snapToStep(rawValue, RoomReverbSpec.DEFAULT_DRY_LEVEL)
                            latestOnMutateState { current ->
                                if (snapped == current.reverbDryLevel) {
                                    current
                                } else {
                                    AudioProcessingOperations.setReverbDryLevel(
                                        state = current,
                                        dryLevel = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    CompressorSliderRow(
                        label = "Stereo width",
                        valueText = formattedReverbWidth,
                        value = reverbStereoWidth,
                        valueRange = RoomReverbSpec.MIN_STEREO_WIDTH..RoomReverbSpec.MAX_STEREO_WIDTH,
                        steps = REVERB_PARAM_SLIDER_STEPS,
                        minLabel = "0% Mono",
                        maxLabel = "100% Stereo",
                        enabled = reverbEnabled,
                        contentDescription = "Room reverb stereo width",
                        stateDescription = if (reverbEnabled) {
                            RoomReverbUiMath.accessibilityWidth(reverbStereoWidth)
                        } else {
                            "${RoomReverbUiMath.accessibilityWidth(reverbStereoWidth)}, bypassed"
                        },
                        onValueChange = { rawValue ->
                            val snapped = RoomReverbUiMath.snapToStep(rawValue, RoomReverbSpec.DEFAULT_STEREO_WIDTH)
                            latestOnMutateState { current ->
                                if (snapped == current.reverbStereoWidth) {
                                    current
                                } else {
                                    AudioProcessingOperations.setReverbStereoWidth(
                                        state = current,
                                        stereoWidth = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    val reverbResetShape = RoundedCornerShape(12.dp)
                    val reverbResetEnabled = !reverbAtDefaults
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(reverbResetShape)
                            .background(if (reverbResetEnabled) palette.secondary.copy(alpha = 0.14f) else AuralisColors.Surface)
                            .border(
                                width = 0.9.dp,
                                color = if (reverbResetEnabled) palette.secondary.copy(alpha = 0.45f) else AuralisColors.GlassBorderSubtle,
                                shape = reverbResetShape
                            )
                            .clickable(
                                enabled = reverbResetEnabled,
                                role = Role.Button,
                                onClick = {
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.resetReverbDefaults(
                                            state = current,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .semantics {
                                contentDescription = "Reset room reverb parameters to defaults"
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Reset defaults",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (reverbResetEnabled) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (reverbResetEnabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Runs post-compressor so decay tails stay natural. Stereo width controls wet tail decorrelation only.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuralisColors.TextMuted
                    )
                }
            }
        }

        // Active Crossfade Engine control panel
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Crossfade engine",
                    subtitle = "Dual-player overlapping transitions · equal-power curve"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 22.dp,
                    tier = AuralisGlassTier.Primary,
                    accentBorder = crossfadeEnabled,
                    contentPadding = 18.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = crossfadeEnabled,
                                role = Role.Switch,
                                onValueChange = { enabled ->
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.setCrossfadeEnabled(
                                            state = current,
                                            enabled = enabled,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Crossfade engine",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = AuralisColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = crossfadeStatusLine,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = if (crossfadeEnabled && isConnected) {
                                    palette.accent
                                } else {
                                    AuralisColors.TextSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = crossfadeEnabled,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = AuralisColors.TextPrimary,
                                checkedTrackColor = palette.accent.copy(alpha = 0.52f),
                                checkedBorderColor = palette.accent,
                                uncheckedThumbColor = AuralisColors.TextSecondary,
                                uncheckedTrackColor = AuralisColors.Surface,
                                uncheckedBorderColor = AuralisColors.GlassBorder
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                    Spacer(modifier = Modifier.height(14.dp))

                    CompressorSliderRow(
                        label = if (crossfadeEnabled) "Overlap duration" else "Saved overlap duration (disabled)",
                        valueText = formattedCrossfadeDuration,
                        value = crossfadeDurationSec,
                        valueRange = CrossfadeSettingsSpec.MIN_DURATION_SEC..CrossfadeSettingsSpec.MAX_DURATION_SEC,
                        steps = CROSSFADE_DURATION_SLIDER_STEPS,
                        minLabel = "1.0 s",
                        maxLabel = "12.0 s",
                        enabled = crossfadeEnabled,
                        contentDescription = "Crossfade overlap duration",
                        stateDescription = if (crossfadeEnabled) {
                            CrossfadeUiMath.accessibilityDuration(crossfadeDurationSec)
                        } else {
                            "${CrossfadeUiMath.accessibilityDuration(crossfadeDurationSec)}, disabled"
                        },
                        onValueChange = { rawValue ->
                            val snapped = CrossfadeUiMath.snapDurationSec(rawValue)
                            latestOnMutateState { current ->
                                if (snapped == current.crossfadeDurationSec) {
                                    current
                                } else {
                                    AudioProcessingOperations.setCrossfadeDurationSec(
                                        state = current,
                                        durationSec = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    val crossfadeResetShape = RoundedCornerShape(12.dp)
                    val crossfadeResetEnabled = !crossfadeAtDefaults
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(crossfadeResetShape)
                            .background(if (crossfadeResetEnabled) palette.secondary.copy(alpha = 0.14f) else AuralisColors.Surface)
                            .border(
                                width = 0.9.dp,
                                color = if (crossfadeResetEnabled) palette.secondary.copy(alpha = 0.45f) else AuralisColors.GlassBorderSubtle,
                                shape = crossfadeResetShape
                            )
                            .clickable(
                                enabled = crossfadeResetEnabled,
                                role = Role.Button,
                                onClick = {
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.resetCrossfadeDefaults(
                                            state = current,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                }
                            )
                            .semantics {
                                contentDescription = "Reset crossfade duration to default 4.0 seconds"
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Reset defaults",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (crossfadeResetEnabled) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (crossfadeResetEnabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Overlaps outgoing and incoming tracks with equal-power gain curves. When disabled, on short tracks, or with Repeat One, native Media3 gapless playback handles transitions without overlap.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuralisColors.TextMuted
                    )
                }
            }
        }

        if (plannedEffects.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AuralisSectionHeader(
                        title = "Planned effects",
                        subtitle = "Future audio-processing modules"
                    )
                    AuralisGlassPanel(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 20.dp,
                        contentPadding = 18.dp
                    ) {
                        plannedEffects.forEachIndexed { index, item ->
                            LabFeatureRow(item)
                            if (index < plannedEffects.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = 12.dp),
                                    thickness = 1.dp,
                                    color = AuralisColors.GlassBorderSubtle
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            AudioLabVisualizationSection(isConnected = isConnected)
        }
    }
}

/**
 * Isolated visualization host keeping fast 15/30/60 Hz snapshot updates scoped away from
 * the rest of [AudioLabScreen] and `AuralisApp`.
 */
@Composable
private fun AudioLabVisualizationSection(isConnected: Boolean) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var lifecycleStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    var config by remember { mutableStateOf(AudioVisualizationHub.currentConfig()) }
    var frame by remember { mutableStateOf(VisualizationFrame.EMPTY) }
    var peakCaps by remember { mutableStateOf(FloatArray(0)) }

    DisposableEffect(lifecycleOwner, isConnected) {
        var holdingConsumer = false
        fun syncConsumer(started: Boolean) {
            lifecycleStarted = started
            val shouldHold = isConnected && started
            if (shouldHold && !holdingConsumer) {
                AudioVisualizationHub.acquireConsumer()
                holdingConsumer = true
            } else if (!shouldHold && holdingConsumer) {
                AudioVisualizationHub.releaseConsumer()
                holdingConsumer = false
                frame = VisualizationFrame.EMPTY
                peakCaps = FloatArray(0)
            }
        }

        val observer = LifecycleEventObserver { _, _ ->
            syncConsumer(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        syncConsumer(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (holdingConsumer) {
                AudioVisualizationHub.releaseConsumer()
            }
        }
    }

    LaunchedEffect(isConnected, lifecycleStarted, config.enabled, config.refreshRate) {
        if (!isConnected || !lifecycleStarted) {
            frame = VisualizationFrame.EMPTY
            peakCaps = FloatArray(0)
            return@LaunchedEffect
        }
        if (!config.enabled) {
            frame = AudioVisualizationHub.latestFrame()
            peakCaps = FloatArray(0)
            return@LaunchedEffect
        }

        val intervalMs = config.refreshRate.intervalMs
        val capFallPerTick = (config.refreshRate.intervalMs / 1000.0f) * 0.65f
        while (isActive) {
            val next = AudioVisualizationHub.latestFrame()
            frame = next
            val bands = next.spectrumBands
            val nextCaps = if (peakCaps.size == bands.size) peakCaps.copyOf() else FloatArray(bands.size)
            for (i in bands.indices) {
                val mag = bands[i]
                val decayed = (nextCaps[i] - capFallPerTick).coerceAtLeast(0.0f)
                nextCaps[i] = if (mag >= decayed) mag else decayed
            }
            peakCaps = nextCaps
            delay(intervalMs)
        }
    }

    val statusText = VisualizationUiMath.statusLine(
        isConnected = isConnected,
        configEnabled = config.enabled,
        frame = frame
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AuralisSectionHeader(
            title = "Visualization",
            subtitle = "Real-time post-DSP audio analysis"
        )

        VisualizationControlsCard(
            config = config,
            statusLine = statusText,
            isConnected = isConnected,
            isLiveActive = isConnected && config.enabled && frame.isAttached && frame.hasSignal,
            onUpdateConfig = { updated ->
                val normalized = updated.normalized()
                config = normalized
                AudioVisualizationHub.updateConfig(normalized)
            }
        )

        SpectrumAnalyzerCard(
            frame = frame,
            peakCaps = peakCaps,
            enabled = config.enabled,
            sensitivityDb = config.sensitivityDb
        )

        WaveformViewCard(
            frame = frame,
            enabled = config.enabled
        )

        LoudnessMeterCard(
            frame = frame,
            enabled = config.enabled
        )
    }
}

@Composable
private fun VisualizationControlsCard(
    config: VisualizationConfig,
    statusLine: String,
    isConnected: Boolean,
    isLiveActive: Boolean,
    onUpdateConfig: (VisualizationConfig) -> Unit
) {
    val palette = AuralisPalette.current
    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        tier = AuralisGlassTier.Primary,
        accentBorder = isLiveActive,
        contentPadding = 18.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .toggleable(
                    value = config.enabled,
                    role = Role.Switch,
                    onValueChange = { enabled ->
                        onUpdateConfig(config.copy(enabled = enabled))
                    }
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live analysis",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AuralisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (isLiveActive && isConnected) palette.accent else AuralisColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Switch(
                checked = config.enabled,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = AuralisColors.TextPrimary,
                    checkedTrackColor = palette.accent.copy(alpha = 0.52f),
                    checkedBorderColor = palette.accent,
                    uncheckedThumbColor = AuralisColors.TextSecondary,
                    uncheckedTrackColor = AuralisColors.Surface,
                    uncheckedBorderColor = AuralisColors.GlassBorder
                )
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
        Spacer(modifier = Modifier.height(14.dp))

        val formattedSensitivity = VisualizationUiMath.formatSensitivityDb(config.sensitivityDb)
        CompressorSliderRow(
            label = if (config.enabled) "Spectrum sensitivity" else "Saved spectrum sensitivity",
            valueText = formattedSensitivity,
            value = config.sensitivityDb,
            valueRange = SpectrumAnalyzerSpec.MIN_SENSITIVITY_DB..SpectrumAnalyzerSpec.MAX_SENSITIVITY_DB,
            steps = VIS_SENSITIVITY_SLIDER_STEPS,
            minLabel = "${CompressorUiMath.MINUS}18 dB",
            maxLabel = "+18 dB",
            enabled = config.enabled,
            contentDescription = "Spectrum analyzer sensitivity",
            stateDescription = if (config.enabled) formattedSensitivity else "$formattedSensitivity, disabled",
            onValueChange = { raw ->
                val snapped = VisualizationUiMath.snapSensitivityDb(raw)
                if (snapped != config.sensitivityDb) {
                    onUpdateConfig(config.copy(sensitivityDb = snapped))
                }
            },
            onValueChangeFinished = {}
        )

        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Refresh rate",
            style = MaterialTheme.typography.bodyMedium,
            color = AuralisColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (rate in VisualizationRefreshRate.values()) {
                val selected = config.refreshRate == rate
                val chipShape = RoundedCornerShape(10.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(chipShape)
                        .background(
                            if (selected && config.enabled) palette.accent.copy(alpha = 0.22f)
                            else if (selected) palette.secondary.copy(alpha = 0.14f)
                            else AuralisColors.Surface
                        )
                        .border(
                            width = 0.9.dp,
                            color = if (selected && config.enabled) palette.accent
                            else if (selected) palette.secondary.copy(alpha = 0.45f)
                            else AuralisColors.GlassBorderSubtle,
                            shape = chipShape
                        )
                        .clickable(
                            role = Role.RadioButton,
                            onClick = { onUpdateConfig(config.copy(refreshRate = rate)) }
                        )
                        .semantics {
                            contentDescription = "Visualization refresh rate ${rate.label}"
                            stateDescription = if (selected) "Selected" else "Not selected"
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = rate.label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            fontFeatureSettings = "tnum"
                        ),
                        color = if (selected) AuralisColors.TextPrimary else AuralisColors.TextSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        val resetShape = RoundedCornerShape(12.dp)
        val resetEnabled = !config.isAtDefaults()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(resetShape)
                .background(if (resetEnabled) palette.secondary.copy(alpha = 0.14f) else AuralisColors.Surface)
                .border(
                    width = 0.9.dp,
                    color = if (resetEnabled) palette.secondary.copy(alpha = 0.45f) else AuralisColors.GlassBorderSubtle,
                    shape = resetShape
                )
                .clickable(
                    enabled = resetEnabled,
                    role = Role.Button,
                    onClick = { onUpdateConfig(VisualizationConfig.DEFAULT) }
                )
                .semantics {
                    contentDescription = "Reset visualization settings to defaults"
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Reset defaults",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = if (resetEnabled) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (resetEnabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SpectrumAnalyzerCard(
    frame: VisualizationFrame,
    peakCaps: FloatArray,
    enabled: Boolean,
    sensitivityDb: Float
) {
    val palette = AuralisPalette.current
    val bands = frame.spectrumBands
    val accent = palette.accent
    val secondary = palette.secondary

    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        tier = AuralisGlassTier.Primary,
        accentBorder = enabled && frame.hasSignal,
        contentPadding = 18.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Spectrum analyzer",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AuralisColors.TextPrimary
                )
                Text(
                    text = "1024-pt Hann FFT · ${bands.size} log bands",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
            }
            Text(
                text = VisualizationUiMath.formatSensitivityDb(sensitivityDb),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = if (enabled) palette.accent else AuralisColors.TextMuted
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(136.dp)
                .semantics {
                    contentDescription = if (enabled && frame.hasSignal) {
                        "Live spectrum analyzer displaying ${bands.size} logarithmic frequency bands"
                    } else {
                        "Spectrum analyzer idle"
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val gridSteps = 4
            for (g in 0..gridSteps) {
                val y = h * (g.toFloat() / gridSteps.toFloat())
                drawLine(
                    color = AuralisColors.GlassBorderSubtle.copy(alpha = if (g == gridSteps) 0.85f else 0.45f),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 0.8.dp.toPx()
                )
            }

            // Subtle frequency-region vertical guides (Sub / Low / Mid / Presence / Air)
            val regionFractions = floatArrayOf(0.20f, 0.40f, 0.62f, 0.82f)
            for (frac in regionFractions) {
                val x = w * frac
                drawLine(
                    color = AuralisColors.GlassBorderSubtle.copy(alpha = 0.35f),
                    start = Offset(x, 0f),
                    end = Offset(x, h),
                    strokeWidth = 0.8.dp.toPx()
                )
            }

            if (bands.isEmpty()) return@Canvas
            val count = bands.size
            val gap = 3.dp.toPx()
            val totalGap = gap * (count - 1).coerceAtLeast(0)
            val barWidth = ((w - totalGap) / count.toFloat()).coerceAtLeast(2.dp.toPx())
            val radius = CornerRadius(barWidth * 0.45f, barWidth * 0.45f)

            for (i in 0 until count) {
                val frac = if (count > 1) i.toFloat() / (count - 1).toFloat() else 0f
                val mag = if (enabled) bands[i].coerceIn(0f, 1f) else 0f
                val x = i * (barWidth + gap)

                // Resting floor bar
                val floorHeight = 2.dp.toPx()
                drawRoundRect(
                    color = AuralisColors.GlassBorder.copy(alpha = 0.35f),
                    topLeft = Offset(x, h - floorHeight),
                    size = Size(barWidth, floorHeight),
                    cornerRadius = radius
                )

                if (mag > 0.002f) {
                    val barHeight = (mag * (h - 6.dp.toPx())).coerceAtLeast(floorHeight)
                    val topY = h - barHeight
                    val barColor = VisualizationUiMath.lerpColor(
                        start = accent,
                        end = secondary,
                        fraction = frac
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(barColor.copy(alpha = 0.96f), barColor.copy(alpha = 0.38f)),
                            startY = topY,
                            endY = h
                        ),
                        topLeft = Offset(x, topY),
                        size = Size(barWidth, barHeight),
                        cornerRadius = radius
                    )
                }

                // Subtle peak-cap tick
                val cap = if (enabled && i < peakCaps.size) peakCaps[i].coerceIn(0f, 1f) else 0f
                if (cap > 0.01f) {
                    val capY = (h - cap * (h - 6.dp.toPx()) - 2.dp.toPx()).coerceIn(1.dp.toPx(), h - 2.dp.toPx())
                    drawLine(
                        color = AuralisColors.TextPrimary.copy(alpha = 0.72f),
                        start = Offset(x, capY),
                        end = Offset(x + barWidth, capY),
                        strokeWidth = 1.6.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("31", "125", "500", "2k", "8k", "16k").forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("Sub", "Low", "Mid", "Presence", "Air").forEach { region ->
                Text(
                    text = region,
                    style = MaterialTheme.typography.labelSmall,
                    color = AuralisColors.TextSecondary.copy(alpha = 0.72f)
                )
            }
        }
    }
}

@Composable
private fun WaveformViewCard(
    frame: VisualizationFrame,
    enabled: Boolean
) {
    val palette = AuralisPalette.current
    val mins = frame.waveformMin
    val maxs = frame.waveformMax
    val channelBadge = VisualizationUiMath.channelBadge(frame.channelCount, frame.isAttached)
    val windowLabel = VisualizationUiMath.waveformWindowLabel(frame.sampleRateHz)

    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        tier = AuralisGlassTier.Primary,
        accentBorder = enabled && frame.hasSignal,
        contentPadding = 18.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Waveform view",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AuralisColors.TextPrimary
                )
                Text(
                    text = "Rolling min/max envelope · $windowLabel",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
            }
            Text(
                text = channelBadge,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = if (frame.isAttached && enabled) palette.secondary else AuralisColors.TextMuted
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(AuralisColors.Surface.copy(alpha = 0.45f))
                .border(0.7.dp, AuralisColors.GlassBorderSubtle, RoundedCornerShape(12.dp))
                .semantics {
                    contentDescription = if (enabled && frame.hasSignal) {
                        "Live waveform view, $channelBadge, rolling window $windowLabel"
                    } else {
                        "Waveform view idle"
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val midY = h * 0.5f
            val ampScale = h * 0.44f

            // Reference rails at +0.5, 0.0, -0.5
            drawLine(
                color = AuralisColors.GlassBorderSubtle.copy(alpha = 0.45f),
                start = Offset(0f, midY - ampScale * 0.5f),
                end = Offset(w, midY - ampScale * 0.5f),
                strokeWidth = 0.7.dp.toPx()
            )
            drawLine(
                color = AuralisColors.GlassBorderSubtle.copy(alpha = 0.45f),
                start = Offset(0f, midY + ampScale * 0.5f),
                end = Offset(w, midY + ampScale * 0.5f),
                strokeWidth = 0.7.dp.toPx()
            )
            drawLine(
                color = AuralisColors.GlassBorder.copy(alpha = 0.65f),
                start = Offset(0f, midY),
                end = Offset(w, midY),
                strokeWidth = 0.9.dp.toPx()
            )

            val count = minOf(mins.size, maxs.size)
            if (count < 2 || !enabled) return@Canvas

            val stepX = w / (count - 1).toFloat()
            val envelopePath = Path()
            val topPath = Path()
            val bottomPath = Path()
            val centerPath = Path()

            for (i in 0 until count) {
                val x = i * stepX
                val hi = maxs[i].coerceIn(-1f, 1f)
                val lo = mins[i].coerceIn(-1f, 1f)
                val yTop = midY - hi * ampScale
                val yCenter = midY - ((hi + lo) * 0.5f) * ampScale
                if (i == 0) {
                    envelopePath.moveTo(x, yTop)
                    topPath.moveTo(x, yTop)
                    centerPath.moveTo(x, yCenter)
                } else {
                    envelopePath.lineTo(x, yTop)
                    topPath.lineTo(x, yTop)
                    centerPath.lineTo(x, yCenter)
                }
            }
            for (i in count - 1 downTo 0) {
                val x = i * stepX
                val lo = mins[i].coerceIn(-1f, 1f)
                val yBot = midY - lo * ampScale
                envelopePath.lineTo(x, yBot)
                if (i == count - 1) {
                    bottomPath.moveTo(x, yBot)
                } else {
                    bottomPath.lineTo(x, yBot)
                }
            }
            envelopePath.close()

            drawPath(
                path = envelopePath,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        palette.secondary.copy(alpha = 0.14f),
                        palette.accent.copy(alpha = 0.30f)
                    )
                )
            )
            drawPath(
                path = topPath,
                color = palette.accent.copy(alpha = 0.85f),
                style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round)
            )
            drawPath(
                path = bottomPath,
                color = palette.secondary.copy(alpha = 0.72f),
                style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round)
            )
            drawPath(
                path = centerPath,
                color = AuralisColors.TextPrimary.copy(alpha = 0.42f),
                style = Stroke(width = 1.0.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Older",
                style = MaterialTheme.typography.labelSmall,
                color = AuralisColors.TextMuted
            )
            Text(
                text = "Bounded ${WaveformSpec.DEFAULT_HISTORY_BUCKETS}-bucket ring buffer",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = AuralisColors.TextMuted
            )
            Text(
                text = "Live",
                style = MaterialTheme.typography.labelSmall,
                color = AuralisColors.TextMuted
            )
        }
    }
}

@Composable
private fun LoudnessMeterCard(
    frame: VisualizationFrame,
    enabled: Boolean
) {
    val palette = AuralisPalette.current
    val loudness = frame.loudness
    val rmsNorm = if (enabled) loudness.rmsNormalized.coerceIn(0f, 1f) else 0f
    val peakNorm = if (enabled) loudness.peakNormalized.coerceIn(0f, 1f) else 0f
    val holdNorm = if (enabled) loudness.peakHoldNormalized.coerceIn(0f, 1f) else 0f

    val rmsText = if (enabled) VisualizationUiMath.formatDbfs(loudness.rmsDb) else "—"
    val peakText = if (enabled) VisualizationUiMath.formatDbfs(loudness.peakDb) else "—"
    val holdText = if (enabled) VisualizationUiMath.formatDbfs(loudness.peakHoldDb) else "—"

    val warningColor = Color(0xFFFFB74D)
    val clipColor = Color(0xFFFF6B6B)

    AuralisGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        tier = AuralisGlassTier.Primary,
        accentBorder = enabled && frame.hasSignal,
        contentPadding = 18.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Loudness meter",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = AuralisColors.TextPrimary
                )
                Text(
                    text = "Sample-based RMS & sample-peak",
                    style = MaterialTheme.typography.labelSmall,
                    color = AuralisColors.TextMuted
                )
            }
            if (enabled && loudness.isClipping) {
                Text(
                    text = "CLIP",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = clipColor
                )
            } else {
                Text(
                    text = "Hold $holdText",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Separate RMS meter track
        MeterTrackRow(
            label = "RMS",
            valueText = rmsText,
            normalizedLevel = rmsNorm,
            holdLevel = null,
            activeStartColor = palette.secondary,
            activeEndColor = palette.accent,
            warningColor = warningColor,
            clipColor = clipColor,
            segmented = false,
            accessibilityText = "RMS signal level $rmsText"
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Separate Sample-Peak meter track with peak-hold indicator
        MeterTrackRow(
            label = "Peak",
            valueText = peakText,
            normalizedLevel = peakNorm,
            holdLevel = holdNorm,
            activeStartColor = palette.accent,
            activeEndColor = warningColor,
            warningColor = warningColor,
            clipColor = clipColor,
            segmented = true,
            accessibilityText = "Sample-peak level $peakText, peak hold $holdText"
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("${CompressorUiMath.MINUS}60", "${CompressorUiMath.MINUS}40", "${CompressorUiMath.MINUS}24", "${CompressorUiMath.MINUS}12", "${CompressorUiMath.MINUS}6", "${CompressorUiMath.MINUS}3", "0").forEach { tick ->
                Text(
                    text = tick,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = AuralisColors.TextMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Unweighted dBFS RMS & sample-peak measurement. Not calibrated ITU-R BS.1770 LUFS or inter-sample true-peak.",
            style = MaterialTheme.typography.labelSmall,
            color = AuralisColors.TextMuted
        )
    }
}

@Composable
private fun MeterTrackRow(
    label: String,
    valueText: String,
    normalizedLevel: Float,
    holdLevel: Float?,
    activeStartColor: Color,
    activeEndColor: Color,
    warningColor: Color,
    clipColor: Color,
    segmented: Boolean,
    accessibilityText: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityText
            }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = AuralisColors.TextSecondary
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = AuralisColors.TextPrimary
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (segmented) 16.dp else 12.dp)
        ) {
            val w = size.width
            val h = size.height
            val trackRadius = CornerRadius(h * 0.45f, h * 0.45f)

            drawRoundRect(
                color = AuralisColors.Surface.copy(alpha = 0.7f),
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = trackRadius
            )

            if (segmented) {
                val segments = 30
                val gap = 2.dp.toPx()
                val segWidth = ((w - gap * (segments - 1)) / segments.toFloat()).coerceAtLeast(1.dp.toPx())
                val segRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                for (s in 0 until segments) {
                    val segFrac = (s + 1).toFloat() / segments.toFloat()
                    if (segFrac > normalizedLevel + 0.005f) break
                    val segColor = when {
                        segFrac >= 0.96f -> clipColor
                        segFrac >= 0.88f -> warningColor
                        else -> VisualizationUiMath.lerpColor(activeStartColor, activeEndColor, segFrac)
                    }
                    val x = s * (segWidth + gap)
                    drawRoundRect(
                        color = segColor,
                        topLeft = Offset(x, 0f),
                        size = Size(segWidth, h),
                        cornerRadius = segRadius
                    )
                }
            } else if (normalizedLevel > 0.002f) {
                val fillW = (w * normalizedLevel).coerceAtLeast(4.dp.toPx())
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(activeStartColor.copy(alpha = 0.72f), activeEndColor),
                        startX = 0f,
                        endX = w
                    ),
                    topLeft = Offset.Zero,
                    size = Size(fillW, h),
                    cornerRadius = trackRadius
                )
            }

            // Threshold marker at -3 dBFS (57 / 60 = 0.95)
            val markerX = w * 0.95f
            drawLine(
                color = AuralisColors.GlassBorder.copy(alpha = 0.7f),
                start = Offset(markerX, 0f),
                end = Offset(markerX, h),
                strokeWidth = 1.dp.toPx()
            )

            // Peak-hold tick marker
            if (holdLevel != null && holdLevel > 0.005f) {
                val holdX = (w * holdLevel).coerceIn(2.dp.toPx(), w - 2.dp.toPx())
                drawLine(
                    color = if (holdLevel >= 0.99f) clipColor else AuralisColors.TextPrimary,
                    start = Offset(holdX, 0f),
                    end = Offset(holdX, h),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

@Composable
private fun LabFeatureRow(item: LabFeatureItem) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = AuralisColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                color = AuralisColors.TextSecondary
            )
        }
        Text(
            text = item.status,
            style = MaterialTheme.typography.labelSmall,
            color = AuralisColors.TextMuted
        )
    }
}

/**
 * Pure-Kotlin helper logic shared between [AudioLabScreen] and local JVM unit tests.
 */
internal object SpatialStereoUiMath {
    private const val NEUTRAL_EPSILON = 0.001f

    fun snapWidthToStep(rawValue: Float): Float {
        if (!rawValue.isFinite()) return SpatialStereoSpec.DEFAULT_WIDTH
        val clamped = rawValue.coerceIn(SpatialStereoSpec.MIN_WIDTH, SpatialStereoSpec.MAX_WIDTH)
        val snapped = ((clamped / SpatialStereoSpec.WIDTH_STEP).roundToInt() * SpatialStereoSpec.WIDTH_STEP)
            .coerceIn(SpatialStereoSpec.MIN_WIDTH, SpatialStereoSpec.MAX_WIDTH)
        return if (snapped == 0.0f) 0.0f else snapped
    }

    fun isNeutralWidth(width: Float): Boolean =
        width.isFinite() && abs(width - SpatialStereoSpec.DEFAULT_WIDTH) < NEUTRAL_EPSILON

    fun formatWidthPercent(width: Float): String {
        val clean = SpatialStereoSpec.normalizeWidth(width)
        val percent = (clean * 100.0f).roundToInt()
        return when {
            percent == 0 -> "0% (Mono)"
            percent == 100 -> "100% (Neutral)"
            else -> "$percent%"
        }
    }

    fun accessibilityLabel(width: Float): String {
        val clean = SpatialStereoSpec.normalizeWidth(width)
        val percent = (clean * 100.0f).roundToInt()
        return when {
            percent == 0 -> "0 percent, mono fold-down"
            percent == 100 -> "100 percent, neutral stereo"
            percent < 100 -> "$percent percent, narrowed stereo"
            else -> "$percent percent, widened stereo"
        }
    }
}

@Composable
private fun CompressorSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    minLabel: String,
    maxLabel: String,
    enabled: Boolean,
    contentDescription: String,
    stateDescription: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val palette = AuralisPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = AuralisColors.TextSecondary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = if (enabled) palette.accent else AuralisColors.TextPrimary,
                maxLines = 1,
                softWrap = false
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = if (enabled) palette.accent else AuralisColors.TextSecondary,
                activeTrackColor = if (enabled) palette.accent else AuralisColors.TextMuted,
                inactiveTrackColor = AuralisColors.GlassBorder,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    this.contentDescription = contentDescription
                    this.stateDescription = stateDescription
                }
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = minLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = AuralisColors.TextMuted
            )
            Text(
                text = maxLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = AuralisColors.TextMuted
            )
        }
    }
}

/**
 * Pure-Kotlin helper logic for Dynamic Compressor controls, shared between [AudioLabScreen]
 * and local JVM unit tests.
 */
internal object CompressorUiMath {
    const val MINUS: Char = '\u2212'

    fun snapToStep(
        rawValue: Float,
        minValue: Float,
        maxValue: Float,
        step: Float,
        fallback: Float
    ): Float {
        if (!rawValue.isFinite() || !step.isFinite() || step <= 0.0f) return fallback
        val clamped = rawValue.coerceIn(minValue, maxValue)
        val snapped = ((clamped / step).roundToInt() * step).coerceIn(minValue, maxValue)
        return if (snapped == 0.0f) 0.0f else snapped
    }

    fun attackMsToFraction(attackMs: Float): Float =
        valueToLogFraction(
            value = DynamicCompressorSpec.normalizeAttackMs(attackMs),
            min = DynamicCompressorSpec.MIN_ATTACK_MS,
            max = DynamicCompressorSpec.MAX_ATTACK_MS
        )

    fun fractionToAttackMs(fraction: Float): Float {
        val raw = logFractionToValue(
            fraction = fraction,
            min = DynamicCompressorSpec.MIN_ATTACK_MS,
            max = DynamicCompressorSpec.MAX_ATTACK_MS,
            fallback = DynamicCompressorSpec.DEFAULT_ATTACK_MS
        )
        return roundTimeMs(raw, DynamicCompressorSpec.MIN_ATTACK_MS, DynamicCompressorSpec.MAX_ATTACK_MS)
    }

    fun releaseMsToFraction(releaseMs: Float): Float =
        valueToLogFraction(
            value = DynamicCompressorSpec.normalizeReleaseMs(releaseMs),
            min = DynamicCompressorSpec.MIN_RELEASE_MS,
            max = DynamicCompressorSpec.MAX_RELEASE_MS
        )

    fun fractionToReleaseMs(fraction: Float): Float {
        val raw = logFractionToValue(
            fraction = fraction,
            min = DynamicCompressorSpec.MIN_RELEASE_MS,
            max = DynamicCompressorSpec.MAX_RELEASE_MS,
            fallback = DynamicCompressorSpec.DEFAULT_RELEASE_MS
        )
        return roundTimeMs(raw, DynamicCompressorSpec.MIN_RELEASE_MS, DynamicCompressorSpec.MAX_RELEASE_MS)
    }

    fun formatDb(db: Float): String {
        val clean = DynamicCompressorSpec.normalizeThresholdDb(db)
        return if (clean < 0.0f) {
            String.format(Locale.US, "%c%.1f dBFS", MINUS, abs(clean))
        } else {
            "0.0 dBFS"
        }
    }

    fun formatRatio(ratio: Float): String {
        val clean = DynamicCompressorSpec.normalizeRatio(ratio)
        return String.format(Locale.US, "%.1f:1", clean)
    }

    fun formatMs(ms: Float): String {
        val safe = if (ms.isFinite() && ms >= 0.0f) ms else 0.0f
        return if (safe < 10.0f) {
            String.format(Locale.US, "%.1f ms", safe)
        } else {
            String.format(Locale.US, "%.0f ms", safe)
        }
    }

    fun formatKneeDb(kneeDb: Float): String {
        val clean = DynamicCompressorSpec.normalizeKneeDb(kneeDb)
        return if (clean == 0.0f) {
            "0.0 dB (Hard)"
        } else {
            String.format(Locale.US, "%.1f dB", clean)
        }
    }

    fun formatMakeupDb(makeupDb: Float): String {
        val clean = DynamicCompressorSpec.normalizeMakeupGainDb(makeupDb)
        return if (clean == 0.0f) {
            "0.0 dB"
        } else {
            String.format(Locale.US, "+%.1f dB", clean)
        }
    }

    private fun valueToLogFraction(value: Float, min: Float, max: Float): Float {
        val clamped = value.coerceIn(min, max).toDouble()
        val logMin = ln(min.toDouble())
        val logMax = ln(max.toDouble())
        val fraction = (ln(clamped) - logMin) / (logMax - logMin)
        return if (fraction.isFinite()) fraction.toFloat().coerceIn(0f, 1f) else 0f
    }

    private fun logFractionToValue(fraction: Float, min: Float, max: Float, fallback: Float): Float {
        if (!fraction.isFinite()) return fallback
        val clamped = fraction.coerceIn(0f, 1f).toDouble()
        val logMin = ln(min.toDouble())
        val logMax = ln(max.toDouble())
        val value = exp(logMin + clamped * (logMax - logMin))
        return if (value.isFinite()) value.toFloat().coerceIn(min, max) else fallback
    }

    private fun roundTimeMs(rawMs: Float, min: Float, max: Float): Float {
        val step = if (rawMs < 10.0f) 0.1f else 1.0f
        val rounded = ((rawMs / step).roundToInt() * step).coerceIn(min, max)
        return if (rounded == 0.0f) 0.0f else rounded
    }
}

/**
 * Pure-Kotlin helper logic for Room Reverb controls, shared between [AudioLabScreen]
 * and local JVM unit tests.
 */
internal object RoomReverbUiMath {
    fun snapToStep(rawValue: Float, fallback: Float): Float {
        if (!rawValue.isFinite()) return fallback
        val clamped = rawValue.coerceIn(0.0f, 1.0f)
        val snapped = ((clamped / RoomReverbSpec.PARAM_STEP).roundToInt() * RoomReverbSpec.PARAM_STEP)
            .coerceIn(0.0f, 1.0f)
        return if (snapped == 0.0f) 0.0f else snapped
    }

    fun formatPercent(value: Float): String {
        val clean = if (value.isFinite()) value.coerceIn(0.0f, 1.0f) else 0.0f
        return "${(clean * 100.0f).roundToInt()}%"
    }

    fun accessibilityPercent(value: Float): String {
        val clean = if (value.isFinite()) value.coerceIn(0.0f, 1.0f) else 0.0f
        return "${(clean * 100.0f).roundToInt()} percent"
    }

    fun accessibilityWidth(width: Float): String {
        val clean = RoomReverbSpec.normalizeStereoWidth(width)
        val percent = (clean * 100.0f).roundToInt()
        return when (percent) {
            0 -> "0 percent, mono reverb tail"
            100 -> "100 percent, full stereo reverb tail"
            else -> "$percent percent stereo reverb width"
        }
    }
}

/**
 * Pure-Kotlin helper logic for Crossfade Engine controls, shared between [AudioLabScreen]
 * and local JVM unit tests.
 */
internal object CrossfadeUiMath {
    fun snapDurationSec(rawValue: Float): Float {
        if (!rawValue.isFinite()) return CrossfadeSettingsSpec.DEFAULT_DURATION_SEC
        val clamped = rawValue.coerceIn(
            CrossfadeSettingsSpec.MIN_DURATION_SEC,
            CrossfadeSettingsSpec.MAX_DURATION_SEC
        )
        val step = CrossfadeSettingsSpec.DURATION_STEP_SEC
        val snapped = ((clamped / step).roundToInt() * step)
            .coerceIn(CrossfadeSettingsSpec.MIN_DURATION_SEC, CrossfadeSettingsSpec.MAX_DURATION_SEC)
        return if (snapped == 0.0f) 0.0f else snapped
    }

    fun formatDurationSec(durationSec: Float): String {
        val clean = CrossfadeSettingsSpec.normalizeDurationSec(durationSec)
        return String.format(Locale.US, "%.1f s", clean)
    }

    fun accessibilityDuration(durationSec: Float): String {
        val clean = CrossfadeSettingsSpec.normalizeDurationSec(durationSec)
        return String.format(Locale.US, "%.1f seconds", clean)
    }
}

/**
 * Pure-Kotlin helper logic for audio visualization controls and display formatting,
 * shared between [AudioLabScreen] and local JVM unit tests.
 */
internal object VisualizationUiMath {
    fun snapSensitivityDb(rawDb: Float): Float =
        SpectrumAnalyzerSpec.normalizeSensitivityDb(rawDb)

    fun formatSensitivityDb(db: Float): String {
        val clean = SpectrumAnalyzerSpec.normalizeSensitivityDb(db)
        return when {
            clean > 0.0f -> String.format(Locale.US, "+%.0f dB", clean)
            clean < 0.0f -> String.format(Locale.US, "%c%.0f dB", CompressorUiMath.MINUS, abs(clean))
            else -> "0 dB"
        }
    }

    fun formatDbfs(db: Float): String {
        if (!db.isFinite() || db <= LoudnessMeterSpec.FLOOR_DBFS.toFloat() + 0.5f) {
            return "${CompressorUiMath.MINUS}∞ dBFS"
        }
        return when {
            db < 0.0f -> String.format(Locale.US, "%c%.1f dBFS", CompressorUiMath.MINUS, abs(db))
            db > 0.0f -> String.format(Locale.US, "+%.1f dBFS", db)
            else -> "0.0 dBFS"
        }
    }

    fun channelBadge(channelCount: Int, isAttached: Boolean): String = when {
        !isAttached -> "Idle"
        channelCount == 1 -> "Mono"
        channelCount == 2 -> "Stereo"
        else -> "Idle"
    }

    fun waveformWindowLabel(sampleRateHz: Int): String {
        if (sampleRateHz <= 0) return "~2.7 s window"
        val totalFrames = WaveformSpec.DEFAULT_HISTORY_BUCKETS.toDouble() *
            WaveformSpec.DEFAULT_FRAMES_PER_BUCKET.toDouble()
        val seconds = totalFrames / sampleRateHz.toDouble()
        return String.format(Locale.US, "~%.1f s window", seconds)
    }

    fun statusLine(
        isConnected: Boolean,
        configEnabled: Boolean,
        frame: VisualizationFrame
    ): String = when {
        !isConnected -> "Connecting to playback service…"
        !configEnabled -> "Disabled · analysis paused"
        frame.isAttached && frame.hasSignal && frame.sampleRateHz > 0 -> {
            val rate = AudioEffectsUiMath.formatSampleRateLabel(frame.sampleRateHz)
            val layout = channelBadge(frame.channelCount, isAttached = true)
            "Active · $rate $layout post-DSP tap"
        }
        frame.isAttached && frame.sampleRateHz > 0 -> {
            val rate = AudioEffectsUiMath.formatSampleRateLabel(frame.sampleRateHz)
            "Standby · $rate ready for audio"
        }
        else -> "Standby · awaits supported PCM playback"
    }

    fun lerpColor(start: Color, end: Color, fraction: Float): Color {
        val t = fraction.coerceIn(0f, 1f)
        return Color(
            red = start.red + (end.red - start.red) * t,
            green = start.green + (end.green - start.green) * t,
            blue = start.blue + (end.blue - start.blue) * t,
            alpha = start.alpha + (end.alpha - start.alpha) * t
        )
    }
}

/**
 * Pure Kotlin formatting helpers shared by Audio Lab status labels.
 */
object AudioEffectsUiMath {
    fun formatSampleRateLabel(sampleRateHz: Int): String {
        if (sampleRateHz <= 0) return "—"
        if (sampleRateHz < 1000) return "$sampleRateHz Hz"
        val khz = sampleRateHz / 1000.0
        return if (sampleRateHz % 1000 == 0) {
            String.format(Locale.US, "%.0f kHz", khz)
        } else {
            String.format(Locale.US, "%.1f kHz", khz)
        }
    }
}
