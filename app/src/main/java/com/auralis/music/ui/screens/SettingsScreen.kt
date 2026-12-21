package com.auralis.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.auralis.music.playback.AudioProcessingRuntimeSnapshot
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

private data class SettingItem(
    val title: String,
    val description: String,
    val value: String,
    val highlight: Boolean = false
)

@Composable
fun SettingsScreen(
    snapshot: AudioProcessingRuntimeSnapshot? = null,
    isConnected: Boolean = false,
    modifier: Modifier = Modifier
) {
    val audioEngineItem = if (isConnected) {
        SettingItem(
            title = "Audio engine",
            description = "Media3 playback service connected",
            value = "Connected",
            highlight = true
        )
    } else {
        SettingItem(
            title = "Audio engine",
            description = "Playback service not connected",
            value = "Disconnected",
            highlight = false
        )
    }

    val equalizerItem = resolveEqualizerProcessingItem(
        snapshot = snapshot,
        isConnected = isConnected
    )

    val gaplessItem = resolveGaplessPlaybackItem(
        snapshot = snapshot,
        isConnected = isConnected
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        item {
            AuralisScreenHeader(
                title = "Settings",
                subtitle = "Preferences and application details"
            )
        }

        item {
            SettingsGroup(
                title = "Appearance",
                items = listOf(
                    SettingItem("Theme", "Interface color scheme", "Midnight Dark"),
                    SettingItem("Accent palette", "Primary highlight colors", "Adaptive (Cyan & Violet)")
                )
            )
        }

        item {
            SettingsGroup(
                title = "Playback",
                items = listOf(
                    gaplessItem,
                    SettingItem("Resume position", "Remember last track and playback timestamp", "Active", highlight = true)
                )
            )
        }

        item {
            SettingsGroup(
                title = "Audio",
                items = listOf(
                    audioEngineItem,
                    equalizerItem
                )
            )
        }

        item {
            SettingsGroup(
                title = "About AURALIS",
                items = listOf(
                    SettingItem("Application", "Free and open-source native Android player", "AURALIS"),
                    SettingItem("Version", "Current foundation release", "0.1.0"),
                    SettingItem("Package ID", "Android application identifier", "com.auralis.music")
                )
            )
        }
    }
}

private fun resolveGaplessPlaybackItem(
    snapshot: AudioProcessingRuntimeSnapshot?,
    isConnected: Boolean
): SettingItem {
    if (!isConnected) {
        return SettingItem(
            title = "Gapless playback",
            description = "Playback service disconnected · native Media3 transitions resume on connect",
            value = "Disconnected",
            highlight = false
        )
    }
    if (snapshot?.state?.crossfadeEnabled == true) {
        return SettingItem(
            title = "Gapless playback",
            description = "Native Media3 fallback when crossfade is ineligible (short tracks or Repeat One)",
            value = "Fallback",
            highlight = true
        )
    }
    return SettingItem(
        title = "Gapless playback",
        description = "Native Media3 continuous transitions on compatible tracks (format changes/offload may vary)",
        value = "Active",
        highlight = true
    )
}

private fun resolveEqualizerProcessingItem(
    snapshot: AudioProcessingRuntimeSnapshot?,
    isConnected: Boolean
): SettingItem {
    if (snapshot == null) {
        return SettingItem(
            title = "Equalizer processing",
            description = "12-band DSP status unavailable",
            value = "Unavailable",
            highlight = false
        )
    }
    if (!isConnected) {
        return SettingItem(
            title = "Equalizer processing",
            description = "Playback service disconnected · saved settings preserved",
            value = "Disconnected",
            highlight = false
        )
    }

    val state = snapshot.state
    if (snapshot.isProcessorActive && snapshot.sampleRateHz > 0) {
        val sampleRateLabel = EqualizerUiMath.formatSampleRateLabel(snapshot.sampleRateHz)
        val bypassedCount = snapshot.bypassedBandIndices.size
        val bypassSuffix = when (bypassedCount) {
            0 -> ""
            1 -> " · 1 band bypassed"
            else -> " · $bypassedCount bands bypassed"
        }
        return when {
            state.eqEnabled && state.limiterEnabled -> SettingItem(
                title = "Equalizer processing",
                description = "$sampleRateLabel PCM · ${state.displayPresetLabel} · Limiter on$bypassSuffix",
                value = "Active",
                highlight = true
            )
            state.eqEnabled -> SettingItem(
                title = "Equalizer processing",
                description = "$sampleRateLabel PCM · ${state.displayPresetLabel} · Limiter off$bypassSuffix",
                value = "Active",
                highlight = true
            )
            state.limiterEnabled -> SettingItem(
                title = "Equalizer processing",
                description = "$sampleRateLabel PCM · EQ bypassed · Limiter on",
                value = "Bypassed",
                highlight = false
            )
            else -> SettingItem(
                title = "Equalizer processing",
                description = "$sampleRateLabel PCM · EQ and limiter off",
                value = "Bypassed",
                highlight = false
            )
        }
    }

    val standbyDetail = when {
        state.eqEnabled && state.limiterEnabled -> "Connected · EQ and limiter ready · awaits supported PCM"
        state.eqEnabled -> "Connected · EQ ready · awaits supported PCM"
        state.limiterEnabled -> "Connected · Limiter ready · awaits supported PCM"
        else -> "Connected · awaits supported PCM playback"
    }
    return SettingItem(
        title = "Equalizer processing",
        description = standbyDetail,
        value = "Standby",
        highlight = false
    )
}

@Composable
private fun SettingsGroup(
    title: String,
    items: List<SettingItem>
) {
    val palette = AuralisPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AuralisSectionHeader(title = title)
        AuralisGlassPanel(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            tier = AuralisGlassTier.Secondary,
            contentPadding = 18.dp
        ) {
            items.forEachIndexed { index, item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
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
                            color = AuralisColors.TextMuted
                        )
                    }
                    Text(
                        text = item.value,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = if (item.highlight) palette.accent else AuralisColors.TextSecondary
                    )
                }
                if (index < items.lastIndex) {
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
