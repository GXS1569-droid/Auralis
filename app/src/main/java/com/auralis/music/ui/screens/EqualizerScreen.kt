package com.auralis.music.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.navigation.AuralisEqualizerSpec
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

@Composable
fun EqualizerScreen(
    selectedPreset: String,
    onSelectPreset: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = AuralisPalette.current
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        item {
            AuralisScreenHeader(
                title = "Equalizer",
                subtitle = "12-band precision layout preview"
            )
        }

        item {
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 20.dp,
                tier = AuralisGlassTier.Primary,
                contentPadding = 18.dp
            ) {
                Text(
                    text = "Balanced frequency shaping",
                    style = MaterialTheme.typography.titleMedium,
                    color = AuralisColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "This screen defines the 12-band equalizer and preset structure for AURALIS. Audio DSP processing is not yet connected, so band levels remain at 0 dB neutral.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AuralisColors.TextSecondary
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "12-band equalizer preview",
                    subtitle = "31 Hz – 16 kHz · neutral baseline (0 dB)"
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AuralisEqualizerSpec.bandFrequencies.forEachIndexed { index, freq ->
                            val bandColor = if (index < 6) palette.accent else palette.secondary
                            EqualizerBandColumn(
                                frequencyLabel = freq,
                                accent = bandColor
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "+12 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                        Text(
                            text = "0 dB · preview only",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextSecondary
                        )
                        Text(
                            text = "-12 dB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = AuralisColors.TextMuted
                        )
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AuralisSectionHeader(
                    title = "Preset selection",
                    subtitle = "Preview preset choice: $selectedPreset"
                )
                AuralisGlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                    tier = AuralisGlassTier.Subtle,
                    contentPadding = 12.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuralisEqualizerSpec.presets.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pair.forEach { preset ->
                                    val selected = preset == selectedPreset
                                    val shape = RoundedCornerShape(12.dp)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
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
                                            .selectable(
                                                selected = selected,
                                                onClick = { onSelectPreset(preset) },
                                                role = Role.RadioButton
                                            )
                                            .padding(horizontal = 12.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Text(
                                            text = preset,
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
                    }
                }
            }
        }
    }
}

@Composable
private fun EqualizerBandColumn(
    frequencyLabel: String,
    accent: Color
) {
    Column(
        modifier = Modifier.width(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(
            modifier = Modifier
                .width(18.dp)
                .height(148.dp)
        ) {
            val x = size.width / 2f
            val midY = size.height / 2f
            drawLine(
                color = AuralisColors.GlassBorder,
                start = Offset(x, 8.dp.toPx()),
                end = Offset(x, size.height - 8.dp.toPx()),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = AuralisColors.GlassBorderSubtle,
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 1.dp.toPx()
            )
            drawCircle(
                color = AuralisColors.Background,
                radius = 7.dp.toPx(),
                center = Offset(x, midY)
            )
            drawCircle(
                color = accent,
                radius = 5.5.dp.toPx(),
                center = Offset(x, midY)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = frequencyLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = AuralisColors.TextSecondary,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}
