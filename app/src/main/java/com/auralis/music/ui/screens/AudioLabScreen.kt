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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.DynamicCompressorSpec
import com.auralis.music.audio.dsp.SpatialStereoSpec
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

private const val SPATIAL_WIDTH_SLIDER_STEPS = 39 // 0.00 to 2.00 in 0.05 (5%) steps (40 intervals)
private const val COMPRESSOR_THRESHOLD_SLIDER_STEPS = 119 // -60.0 to 0.0 dBFS in 0.5 dB steps
private const val COMPRESSOR_RATIO_SLIDER_STEPS = 37 // 1.0 to 20.0 in 0.5 steps
private const val COMPRESSOR_KNEE_SLIDER_STEPS = 47 // 0.0 to 24.0 dB in 0.5 dB steps
private const val COMPRESSOR_MAKEUP_SLIDER_STEPS = 35 // 0.0 to 18.0 dB in 0.5 dB steps

private data class LabFeatureItem(
    val title: String,
    val description: String,
    val status: String
)

private val plannedEffects = listOf(
    LabFeatureItem("Room reverb", "Subtle acoustic environment profiles.", "Planned"),
    LabFeatureItem("Crossfade engine", "Smooth transition timing between queued tracks.", "Planned")
)

private val plannedVisualizations = listOf(
    LabFeatureItem("Spectrum analyzer", "Multi-band real-time frequency display driven by playback audio.", "Planned"),
    LabFeatureItem("Waveform view", "Track-level amplitude outline for scrubbing and inspection.", "Planned"),
    LabFeatureItem("Loudness meter", "Compact peak and RMS level readout.", "Planned")
)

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
            val rate = EqualizerUiMath.formatSampleRateLabel(snapshot.sampleRateHz)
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
            val rate = EqualizerUiMath.formatSampleRateLabel(snapshot.sampleRateHz)
            if (compressorEnabled) {
                "$rate PCM active · $formattedThreshold · $formattedRatio"
            } else {
                "$rate PCM ready · Dynamic Compressor bypassed"
            }
        }
        compressorEnabled -> "Standby · engages on supported PCM playback"
        else -> "Bypassed · awaits supported PCM playback"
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
                    text = "Signal order: Preamp & 12-band EQ → Spatial Stereo → Dynamic Compressor → Soft-knee sample-peak limiter. Room reverb, crossfade, and visualizations remain planned.",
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
                        text = "Peak-based broadband stereo-linked detector feeds directly into the soft-knee limiter. Attack and release scale logarithmically.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuralisColors.TextMuted
                    )
                }
            }
        }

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

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Visualization",
                    subtitle = "Planned real-time display modules"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                    contentPadding = 18.dp
                ) {
                    StaticGridPreview()
                    Spacer(modifier = Modifier.height(16.dp))
                    plannedVisualizations.forEachIndexed { index, item ->
                        LabFeatureRow(item)
                        if (index < plannedVisualizations.lastIndex) {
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
}

@Composable
private fun StaticGridPreview() {
    val palette = AuralisPalette.current
    Column {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
        ) {
            val midY = size.height / 2f
            val bars = 24
            val spacing = size.width / (bars + 1)
            drawLine(
                color = AuralisColors.GlassBorderSubtle,
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 1.dp.toPx()
            )
            for (i in 1..bars) {
                val x = spacing * i
                drawLine(
                    color = if (i <= bars / 2) palette.accent.copy(alpha = 0.45f) else palette.secondary.copy(alpha = 0.45f),
                    start = Offset(x, midY - 6.dp.toPx()),
                    end = Offset(x, midY + 6.dp.toPx()),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Idle visualizer layout — awaiting audio stream",
            style = MaterialTheme.typography.labelSmall,
            color = AuralisColors.TextMuted
        )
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
