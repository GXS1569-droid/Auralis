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
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisGlassTier
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.components.AuralisSectionHeader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette

private data class SettingItem(
    val title: String,
    val description: String,
    val value: String
)

@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier
) {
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
                    SettingItem("Gapless playback", "Continuous transitions between album tracks", "Planned"),
                    SettingItem("Resume position", "Remember last track and playback timestamp", "Active")
                )
            )
        }

        item {
            SettingsGroup(
                title = "Audio",
                items = listOf(
                    SettingItem("Audio engine", "Media3 playback pipeline integration", "Active"),
                    SettingItem("Equalizer processing", "12-band DSP attachment", "Inactive")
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
                        color = if (item.value == "Active") palette.accent else AuralisColors.TextSecondary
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
