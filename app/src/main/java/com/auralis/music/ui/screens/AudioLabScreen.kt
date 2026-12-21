package com.auralis.music.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

private data class LabFeatureItem(
    val title: String,
    val description: String,
    val status: String
)

private val plannedEffects = listOf(
    LabFeatureItem("Spatial stereo", "Optional soundstage width shaping for headphones.", "Planned"),
    LabFeatureItem("Dynamic compressor", "Gentle loudness balance across quiet and loud tracks.", "Planned"),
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
    modifier: Modifier = Modifier
) {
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
            val palette = AuralisPalette.current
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
                    text = "Audio Lab groups future effects and real-time visualization modules separately from the main player. None of these processing modules are active yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AuralisColors.TextSecondary
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Effects",
                    subtitle = "Planned audio-processing modules"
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
