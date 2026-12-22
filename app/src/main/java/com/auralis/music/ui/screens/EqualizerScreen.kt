package com.auralis.music.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerResponseEstimate
import com.auralis.music.audio.dsp.EqualizerResponseStatus
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.playback.AudioProcessingRuntimeSnapshot
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MINUS_SIGN = '\u2212'
private const val PREAMP_SLIDER_STEPS = 35 // -12 dB to +6 dB in 0.5 dB steps (36 intervals)

@Composable
fun EqualizerScreen(
    snapshot: AudioProcessingRuntimeSnapshot,
    isConnected: Boolean,
    onMutateState: ((AudioProcessingState) -> AudioProcessingState) -> Unit,
    onRefreshState: () -> Unit,
    onFlushPendingState: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    val currentState = snapshot.state
    val latestOnMutateState by rememberUpdatedState(onMutateState)
    val latestOnFlushPendingState by rememberUpdatedState(onFlushPendingState)

    // Request fresh authoritative state when this screen becomes active.
    LaunchedEffect(Unit) {
        onRefreshState()
    }

    val bypassedLabels = remember(
        snapshot.isProcessorActive,
        snapshot.sampleRateHz,
        snapshot.bypassedBandMask
    ) {
        if (snapshot.isProcessorActive && snapshot.sampleRateHz > 0) {
            snapshot.bypassedBandIndices.mapNotNull { index ->
                EqualizerSpec.BAND_SPECS.getOrNull(index)?.label
            }
        } else {
            emptyList()
        }
    }

    val runtimeLine = when {
        !isConnected -> "Connecting to playback service…"
        snapshot.isProcessorActive && snapshot.sampleRateHz > 0 -> {
            val base = "${EqualizerUiMath.formatSampleRateLabel(snapshot.sampleRateHz)} PCM active"
            if (bypassedLabels.isEmpty()) base else "$base · ${bypassedLabels.joinToString(", ")} Hz bypassed"
        }
        else -> "Standby · engages on supported PCM playback"
    }

    val isAtExactFlat = remember(currentState) { EqualizerUiMath.isAtExactFlat(currentState) }
    val canRestoreCustom = remember(currentState) { EqualizerUiMath.canRestoreCustom(currentState) }
    val eqResponseEstimate = remember(
        currentState.eqEnabled,
        currentState.preampDb,
        currentState.bandsDb,
        snapshot.isProcessorActive,
        snapshot.sampleRateHz,
        snapshot.bypassedBandMask
    ) {
        currentState.estimateEqResponse(
            sampleRateHz = snapshot.sampleRateHz,
            isProcessorActive = snapshot.isProcessorActive,
            bypassedBandMask = snapshot.bypassedBandMask
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            AuralisScreenHeader(
                title = "Equalizer",
                subtitle = "12-band graphic equalizer"
            )
        }

        // Primary status & independent processing stage toggles
        item {
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 20.dp,
                tier = AuralisGlassTier.Primary,
                accentBorder = currentState.eqEnabled,
                contentPadding = 18.dp
            ) {
                Text(
                    text = currentState.statusLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = AuralisColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = runtimeLine,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (snapshot.isProcessorActive) palette.accent else AuralisColors.TextSecondary
                )

                val headroomBanner = EqualizerUiMath.headroomBannerState(
                    eqEnabled = currentState.eqEnabled,
                    limiterEnabled = currentState.limiterEnabled,
                    estimate = eqResponseEstimate
                )
                if (headroomBanner.visible && headroomBanner.primaryText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = headroomBanner.primaryText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = if (headroomBanner.isWarning) palette.secondary else AuralisColors.TextSecondary
                    )
                    if (headroomBanner.secondaryText != null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = headroomBanner.secondaryText,
                            style = MaterialTheme.typography.labelSmall,
                            color = AuralisColors.TextSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(12.dp))

                ProcessingToggleRow(
                    title = "Equalizer",
                    subtitle = "12-band filter bank and preamp gain",
                    checked = currentState.eqEnabled,
                    accentColor = palette.accent,
                    onCheckedChange = { enabled ->
                        latestOnMutateState { current ->
                            AudioProcessingOperations.setEqEnabled(
                                state = current,
                                enabled = enabled,
                                nowEpochMs = System.currentTimeMillis()
                            )
                        }
                    }
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                Spacer(modifier = Modifier.height(12.dp))

                ProcessingToggleRow(
                    title = "Output limiter",
                    subtitle = "Independent soft-knee peak limiter · stays active when EQ is bypassed",
                    checked = currentState.limiterEnabled,
                    accentColor = palette.secondary,
                    onCheckedChange = { enabled ->
                        latestOnMutateState { current ->
                            AudioProcessingOperations.setLimiterEnabled(
                                state = current,
                                enabled = enabled,
                                nowEpochMs = System.currentTimeMillis()
                            )
                        }
                    }
                )
            }
        }

        // 12-band graphic equalizer
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "12-band equalizer",
                    subtitle = "31 Hz – 16 kHz · Curve: ${currentState.displayPresetLabel}"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 22.dp,
                    tier = AuralisGlassTier.Secondary,
                    contentPadding = 16.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        EqualizerSpec.BAND_SPECS.forEach { spec ->
                            val bandGain = currentState.bandsDb.getOrElse(spec.index) {
                                EqualizerSpec.DEFAULT_BAND_GAIN_DB
                            }
                            val isNyquistBypassed = snapshot.isProcessorActive &&
                                snapshot.sampleRateHz > 0 &&
                                snapshot.isBandBypassed(spec.index)
                            val bandColor = if (spec.index < 6) palette.accent else palette.secondary
                            EqualizerBandColumn(
                                frequencyHz = spec.centerFrequencyHz,
                                frequencyLabel = spec.label,
                                gainDb = bandGain,
                                accent = bandColor,
                                eqEnabled = currentState.eqEnabled,
                                isNyquistBypassed = isNyquistBypassed,
                                onGainChange = { nextGain ->
                                    val snapped = EqualizerUiMath.snapGainToStep(
                                        rawValue = nextGain,
                                        min = EqualizerSpec.MIN_BAND_GAIN_DB,
                                        max = EqualizerSpec.MAX_BAND_GAIN_DB,
                                        step = EqualizerSpec.GAIN_STEP_DB
                                    )
                                    latestOnMutateState { current ->
                                        val currentBandGain = current.bandsDb.getOrElse(spec.index) {
                                            EqualizerSpec.DEFAULT_BAND_GAIN_DB
                                        }
                                        if (snapped == currentBandGain) {
                                            current
                                        } else {
                                            AudioProcessingOperations.setBandGain(
                                                state = current,
                                                bandIndex = spec.index,
                                                gainDb = snapped,
                                                nowEpochMs = System.currentTimeMillis()
                                            )
                                        }
                                    }
                                },
                                onInteractionFinished = { latestOnFlushPendingState() }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "+12 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = when {
                                !currentState.eqEnabled -> "EQ bypassed · edits apply when enabled"
                                bypassedLabels.isNotEmpty() -> "* Bypassed at ${EqualizerUiMath.formatSampleRateLabel(snapshot.sampleRateHz)}"
                                else -> "0 dB baseline · 0.5 dB steps"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                        Text(
                            text = "${MINUS_SIGN}12 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // Preamp gain control
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Preamp",
                    subtitle = "Master gain ahead of the 12-band filter bank"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                    tier = AuralisGlassTier.Secondary,
                    contentPadding = 16.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (currentState.eqEnabled) "Active preamp gain" else "Saved preamp gain (bypassed)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AuralisColors.TextSecondary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "${EqualizerUiMath.formatDbGain(currentState.preampDb)} dB",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = if (currentState.eqEnabled) palette.accent else AuralisColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Slider(
                        value = currentState.preampDb.coerceIn(
                            EqualizerSpec.MIN_PREAMP_DB,
                            EqualizerSpec.MAX_PREAMP_DB
                        ),
                        onValueChange = { rawValue ->
                            val snapped = EqualizerUiMath.snapGainToStep(
                                rawValue = rawValue,
                                min = EqualizerSpec.MIN_PREAMP_DB,
                                max = EqualizerSpec.MAX_PREAMP_DB,
                                step = EqualizerSpec.GAIN_STEP_DB
                            )
                            latestOnMutateState { current ->
                                if (snapped == current.preampDb) {
                                    current
                                } else {
                                    AudioProcessingOperations.setPreampDb(
                                        state = current,
                                        preampDb = snapped,
                                        nowEpochMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        },
                        onValueChangeFinished = { latestOnFlushPendingState() },
                        valueRange = EqualizerSpec.MIN_PREAMP_DB..EqualizerSpec.MAX_PREAMP_DB,
                        steps = PREAMP_SLIDER_STEPS,
                        colors = SliderDefaults.colors(
                            thumbColor = if (currentState.eqEnabled) palette.accent else AuralisColors.TextSecondary,
                            activeTrackColor = if (currentState.eqEnabled) palette.accent else AuralisColors.TextMuted,
                            inactiveTrackColor = AuralisColors.GlassBorder,
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = "Preamp gain"
                                stateDescription = "${EqualizerUiMath.formatDbGain(currentState.preampDb)} decibels"
                            }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${MINUS_SIGN}12 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                        Text(
                            text = "0 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                        Text(
                            text = "+6 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                    }
                }
            }
        }

        // Preset selector + Restore Custom / Reset Flat actions
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Presets",
                    subtitle = if (currentState.isCustom) {
                        "Active: Custom curve"
                    } else {
                        "Active: ${currentState.displayPresetLabel}"
                    }
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                    tier = AuralisGlassTier.Subtle,
                    contentPadding = 12.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EqualizerPresets.ALL.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pair.forEach { preset ->
                                    val selected = currentState.activePresetName == preset.name
                                    val shape = RoundedCornerShape(12.dp)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .clip(shape)
                                            .background(
                                                if (selected) {
                                                    Brush.horizontalGradient(
                                                        colors = listOf(
                                                            palette.accentMuted,
                                                            palette.secondaryMuted
                                                        )
                                                    )
                                                } else {
                                                    Brush.horizontalGradient(
                                                        colors = listOf(
                                                            AuralisColors.Surface,
                                                            AuralisColors.Surface
                                                        )
                                                    )
                                                }
                                            )
                                            .border(
                                                width = 0.9.dp,
                                                color = if (selected) palette.borderHighlight else AuralisColors.GlassBorderSubtle,
                                                shape = shape
                                            )
                                            .semantics {
                                                contentDescription = "${preset.name} preset"
                                            }
                                            .selectable(
                                                selected = selected,
                                                onClick = {
                                                    latestOnMutateState { current ->
                                                        AudioProcessingOperations.applyPreset(
                                                            state = current,
                                                            presetName = preset.name,
                                                            nowEpochMs = System.currentTimeMillis()
                                                        )
                                                    }
                                                },
                                                role = Role.RadioButton
                                            )
                                            .padding(horizontal = 12.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Text(
                                            text = preset.name,
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            color = if (selected) AuralisColors.TextPrimary else AuralisColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        HorizontalDivider(thickness = 0.8.dp, color = AuralisColors.GlassBorderSubtle)
                        Spacer(modifier = Modifier.height(4.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            EqualizerActionButton(
                                label = "Restore Custom",
                                enabled = canRestoreCustom,
                                accentColor = palette.secondary,
                                onClick = {
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.restoreCustom(
                                            state = current,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            EqualizerActionButton(
                                label = "Reset Flat",
                                enabled = !isAtExactFlat,
                                accentColor = palette.accent,
                                onClick = {
                                    latestOnMutateState { current ->
                                        AudioProcessingOperations.resetToFlat(
                                            state = current,
                                            nowEpochMs = System.currentTimeMillis()
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProcessingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = AuralisColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AuralisColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AuralisColors.TextPrimary,
                checkedTrackColor = accentColor.copy(alpha = 0.52f),
                checkedBorderColor = accentColor,
                uncheckedThumbColor = AuralisColors.TextSecondary,
                uncheckedTrackColor = AuralisColors.Surface,
                uncheckedBorderColor = AuralisColors.GlassBorder
            )
        )
    }
}

@Composable
private fun EqualizerActionButton(
    label: String,
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(if (enabled) accentColor.copy(alpha = 0.14f) else AuralisColors.Surface)
            .border(
                width = 0.9.dp,
                color = if (enabled) accentColor.copy(alpha = 0.45f) else AuralisColors.GlassBorderSubtle,
                shape = shape
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = if (enabled) AuralisColors.TextPrimary else AuralisColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun EqualizerBandColumn(
    frequencyHz: Int,
    frequencyLabel: String,
    gainDb: Float,
    accent: Color,
    eqEnabled: Boolean,
    isNyquistBypassed: Boolean,
    onGainChange: (Float) -> Unit,
    onInteractionFinished: () -> Unit
) {
    val latestOnGainChange by rememberUpdatedState(onGainChange)
    val latestOnInteractionFinished by rememberUpdatedState(onInteractionFinished)
    val clampedGain = gainDb.coerceIn(
        EqualizerSpec.MIN_BAND_GAIN_DB,
        EqualizerSpec.MAX_BAND_GAIN_DB
    )
    val activeAlpha = when {
        isNyquistBypassed -> 0.52f
        !eqEnabled -> 0.65f
        else -> 1.0f
    }

    Column(
        modifier = Modifier
            .width(48.dp)
            .alpha(activeAlpha),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = EqualizerUiMath.formatDbGain(clampedGain),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFeatureSettings = "tnum",
                fontWeight = if (clampedGain != 0.0f) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = if (clampedGain != 0.0f && eqEnabled && !isNyquistBypassed) {
                accent
            } else {
                AuralisColors.TextSecondary
            },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .width(44.dp)
                .height(168.dp)
                .semantics {
                    contentDescription = "$frequencyHz Hz equalizer band"
                    stateDescription = if (isNyquistBypassed) {
                        "${EqualizerUiMath.formatDbGain(clampedGain)} decibels, bypassed at current sample rate"
                    } else {
                        "${EqualizerUiMath.formatDbGain(clampedGain)} decibels"
                    }
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = clampedGain,
                        range = EqualizerSpec.MIN_BAND_GAIN_DB..EqualizerSpec.MAX_BAND_GAIN_DB,
                        steps = 47
                    )
                    setProgress { targetValue ->
                        if (!targetValue.isFinite()) {
                            false
                        } else {
                            latestOnGainChange(
                                EqualizerUiMath.snapGainToStep(
                                    rawValue = targetValue,
                                    min = EqualizerSpec.MIN_BAND_GAIN_DB,
                                    max = EqualizerSpec.MAX_BAND_GAIN_DB,
                                    step = EqualizerSpec.GAIN_STEP_DB
                                )
                            )
                            true
                        }
                    }
                }
                .pointerInput(frequencyHz) {
                    detectTapGestures { offset ->
                        val topPx = 10.dp.toPx()
                        val bottomPx = size.height - 10.dp.toPx()
                        val usableHeight = (bottomPx - topPx).coerceAtLeast(1f)
                        val fractionFromTop = ((offset.y - topPx) / usableHeight).coerceIn(0f, 1f)
                        val targetDb = EqualizerSpec.MAX_BAND_GAIN_DB -
                            fractionFromTop * (EqualizerSpec.MAX_BAND_GAIN_DB - EqualizerSpec.MIN_BAND_GAIN_DB)
                        latestOnGainChange(targetDb)
                        latestOnInteractionFinished()
                    }
                }
                .pointerInput(frequencyHz) {
                    detectVerticalDragGestures(
                        onDragEnd = { latestOnInteractionFinished() },
                        onDragCancel = { latestOnInteractionFinished() }
                    ) { change, _ ->
                        change.consume()
                        val topPx = 10.dp.toPx()
                        val bottomPx = size.height - 10.dp.toPx()
                        val usableHeight = (bottomPx - topPx).coerceAtLeast(1f)
                        val fractionFromTop = ((change.position.y - topPx) / usableHeight).coerceIn(0f, 1f)
                        val targetDb = EqualizerSpec.MAX_BAND_GAIN_DB -
                            fractionFromTop * (EqualizerSpec.MAX_BAND_GAIN_DB - EqualizerSpec.MIN_BAND_GAIN_DB)
                        latestOnGainChange(targetDb)
                    }
                }
        ) {
            val centerX = size.width / 2f
            val topPx = 10.dp.toPx()
            val bottomPx = size.height - 10.dp.toPx()
            val midY = (topPx + bottomPx) / 2f
            val normalizedFromTop = (EqualizerSpec.MAX_BAND_GAIN_DB - clampedGain) /
                (EqualizerSpec.MAX_BAND_GAIN_DB - EqualizerSpec.MIN_BAND_GAIN_DB)
            val thumbY = topPx + normalizedFromTop * (bottomPx - topPx)

            // Neutral track background
            drawLine(
                color = AuralisColors.GlassBorder,
                start = Offset(centerX, topPx),
                end = Offset(centerX, bottomPx),
                strokeWidth = 3.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            // 0 dB reference line
            drawLine(
                color = AuralisColors.GlassBorderSubtle,
                start = Offset(8.dp.toPx(), midY),
                end = Offset(size.width - 8.dp.toPx(), midY),
                strokeWidth = 1.dp.toPx()
            )
            // Active gain fill from 0 dB baseline to current thumb position
            if (abs(clampedGain) > 0.01f && !isNyquistBypassed) {
                drawLine(
                    color = accent.copy(alpha = if (eqEnabled) 0.9f else 0.45f),
                    start = Offset(centerX, midY),
                    end = Offset(centerX, thumbY),
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
            // Subtle halo when band is actively boosted/cut
            if (eqEnabled && !isNyquistBypassed && abs(clampedGain) > 0.01f) {
                drawCircle(
                    color = accent.copy(alpha = 0.22f),
                    radius = 11.dp.toPx(),
                    center = Offset(centerX, thumbY)
                )
            }
            if (isNyquistBypassed) {
                // Non-color indicator: hollow ring thumb distinguishes Nyquist-bypassed bands.
                drawCircle(
                    color = AuralisColors.Background,
                    radius = 7.dp.toPx(),
                    center = Offset(centerX, thumbY)
                )
                drawCircle(
                    color = AuralisColors.TextSecondary,
                    radius = 6.dp.toPx(),
                    center = Offset(centerX, thumbY),
                    style = Stroke(width = 1.8.dp.toPx())
                )
            } else {
                drawCircle(
                    color = AuralisColors.Background,
                    radius = 7.5.dp.toPx(),
                    center = Offset(centerX, thumbY)
                )
                drawCircle(
                    color = if (eqEnabled) accent else AuralisColors.TextSecondary,
                    radius = 5.5.dp.toPx(),
                    center = Offset(centerX, thumbY)
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (isNyquistBypassed) "$frequencyLabel*" else frequencyLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = AuralisColors.TextSecondary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * Pure-Kotlin helper logic shared between [EqualizerScreen] and local JVM unit tests.
 */
internal object EqualizerUiMath {
    const val MINUS_SIGN_CHAR: Char = '\u2212'

    fun snapGainToStep(rawValue: Float, min: Float, max: Float, step: Float): Float {
        if (!rawValue.isFinite() || step <= 0f) return 0.0f
        val clamped = rawValue.coerceIn(min, max)
        val snapped = ((clamped / step).roundToInt() * step).coerceIn(min, max)
        return if (snapped == 0.0f) 0.0f else snapped
    }

    fun formatDbGain(gainDb: Float): String {
        val clean = if (gainDb.isFinite() && gainDb != 0.0f) gainDb else 0.0f
        val magnitude = String.format(Locale.US, "%.1f", abs(clean))
        return when {
            clean > 0.0f -> "+$magnitude"
            clean < 0.0f -> "$MINUS_SIGN_CHAR$magnitude"
            else -> "0.0"
        }
    }

    fun formatSampleRateLabel(sampleRateHz: Int): String = when {
        sampleRateHz <= 0 -> "—"
        sampleRateHz % 1000 == 0 -> "${sampleRateHz / 1000} kHz"
        else -> String.format(Locale.US, "%.1f kHz", sampleRateHz / 1000.0)
    }

    fun formatResponseFrequencyLabel(frequencyHz: Double): String {
        if (!frequencyHz.isFinite() || frequencyHz <= 0.0) return "—"
        return if (frequencyHz >= 1000.0) {
            String.format(Locale.US, "%.1f kHz", frequencyHz / 1000.0)
        } else {
            "${frequencyHz.roundToInt()} Hz"
        }
    }

    fun isAtExactFlat(state: AudioProcessingState): Boolean =
        state.activePresetName == EqualizerPresets.FLAT_NAME &&
            state.preampDb == EqualizerSpec.DEFAULT_PREAMP_DB &&
            state.bandsDb.all { it == EqualizerSpec.DEFAULT_BAND_GAIN_DB }

    fun canRestoreCustom(state: AudioProcessingState): Boolean =
        state.hasSavedCustom && !state.isCustom

    internal data class HeadroomBannerUiState(
        val visible: Boolean,
        val primaryText: String? = null,
        val secondaryText: String? = null,
        val isWarning: Boolean = false
    )

    internal fun headroomBannerState(
        eqEnabled: Boolean,
        limiterEnabled: Boolean,
        estimate: EqualizerResponseEstimate
    ): HeadroomBannerUiState {
        if (!eqEnabled) return HeadroomBannerUiState(visible = false)

        return when {
            estimate.status == EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE ->
                HeadroomBannerUiState(
                    visible = true,
                    primaryText = "Estimated EQ peak unavailable · awaiting active playback sample rate",
                    isWarning = false
                )
            estimate.status == EqualizerResponseStatus.NUMERICAL_FAILURE ->
                HeadroomBannerUiState(
                    visible = true,
                    primaryText = "Estimated EQ peak unavailable · numerical evaluation failed",
                    isWarning = true
                )
            estimate.status != EqualizerResponseStatus.VALID ||
                estimate.peakGainDb == null ||
                estimate.peakFrequencyHz == null ->
                HeadroomBannerUiState(
                    visible = true,
                    primaryText = "Estimated EQ peak unavailable · invalid filter configuration",
                    isWarning = true
                )
            estimate.hasHeadroomWarning -> {
                val protectionNote = if (limiterEnabled) {
                    "Output limiter enabled"
                } else {
                    "Output limiter is off"
                }
                val peakLabel = formatDbGain(estimate.peakGainDb.toFloat())
                val freqLabel = formatResponseFrequencyLabel(estimate.peakFrequencyHz)
                HeadroomBannerUiState(
                    visible = true,
                    primaryText = "Headroom warning · Estimated EQ peak $peakLabel dB at $freqLabel · $protectionNote",
                    secondaryText = "Static EQ + preamp response · not measured output or limiter gain reduction",
                    isWarning = !limiterEnabled
                )
            }
            else -> HeadroomBannerUiState(visible = false)
        }
    }
}
