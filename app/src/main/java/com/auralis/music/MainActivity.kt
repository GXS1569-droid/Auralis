package com.auralis.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AuralisApp()
            }
        }
    }
}

private enum class AuralisTab(val label: String) {
    HOME("Home"), LIBRARY("Library"), AUDIO_LAB("Audio Lab"), CUSTOMIZE("Customize")
}

@Composable
private fun AuralisApp() {
    var selectedTab by remember { mutableStateOf(AuralisTab.HOME) }
    val background = Brush.verticalGradient(
        listOf(Color(0xFF17233B), Color(0xFF101522), Color(0xFF241A35))
    )

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF101522)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(background)
                .padding(20.dp)
        ) {
            Text("AURALIS", color = Color.White, fontSize = 28.sp)
            Text(
                "Your sound. Your space.",
                color = Color(0xFFB9C5DD),
                fontSize = 14.sp
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AuralisTab.entries.forEach { tab ->
                    Button(onClick = { selectedTab = tab }) {
                        Text(tab.label)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            when (selectedTab) {
                AuralisTab.HOME -> HomeScreen()
                AuralisTab.LIBRARY -> PlaceholderScreen(
                    "Your library",
                    "Local music browsing and playback will be added in a later milestone."
                )
                AuralisTab.AUDIO_LAB -> AudioLabScreen()
                AuralisTab.CUSTOMIZE -> CustomizeScreen()
            }
            Spacer(Modifier.weight(1f))
            GlassPanel {
                Text("Nothing playing yet", color = Color.White)
                Text(
                    "Playback controls will connect to the audio engine in a future milestone.",
                    color = Color(0xFFB9C5DD),
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun HomeScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassPanel {
            Text("Welcome to AURALIS", color = Color.White, fontSize = 22.sp)
            Text(
                "An adaptive, glass-inspired listening experience.",
                color = Color(0xFFD0D9EA)
            )
        }
        GlassPanel {
            Text("Recently played", color = Color.White, fontSize = 18.sp)
            Text("Your listening history will appear here.", color = Color(0xFFB9C5DD))
        }
        GlassPanel {
            Text("Your playlists", color = Color.White, fontSize = 18.sp)
            Text("Create and organize playlists in a future update.", color = Color(0xFFB9C5DD))
        }
    }
}

@Composable
private fun AudioLabScreen() {
    var graphicEq by remember { mutableFloatStateOf(0f) }
    var tone by remember { mutableFloatStateOf(0f) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Audio Lab", color = Color.White, fontSize = 22.sp)
        Text(
            "Studio-style controls — interface prototype only; no audio processing is connected yet.",
            color = Color(0xFFD0D9EA),
            fontSize = 12.sp
        )
        GlassPanel {
            Text("12-band graphic EQ", color = Color.White)
            Text("Master adjustment preview", color = Color(0xFFB9C5DD))
            Slider(value = graphicEq, onValueChange = { graphicEq = it }, valueRange = -1f..1f)
            Text("12 frequency bands are planned for the full equalizer.", color = Color(0xFFB9C5DD))
        }
        GlassPanel {
            Text("12-band parametric EQ", color = Color.White)
            Text("Planned filter shapes: peaking, low-shelf, high-shelf, low-pass, band-pass, notch.", color = Color(0xFFB9C5DD))
            Text("Each band will support frequency, gain, Q, and bypass.", color = Color(0xFFB9C5DD))
        }
        GlassPanel {
            Text("Tone control", color = Color.White)
            Slider(value = tone, onValueChange = { tone = it }, valueRange = -1f..1f)
            Text("Effects, reverb, and compressor panels are planned.", color = Color(0xFFB9C5DD))
        }
    }
}

@Composable
private fun CustomizeScreen() {
    var glass by remember { mutableFloatStateOf(0.65f) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Customize", color = Color.White, fontSize = 22.sp)
        GlassPanel {
            Text("Glass transparency", color = Color.White)
            Slider(value = glass, onValueChange = { glass = it })
            Text("Live layout editing, rearranging, themes, and saved preferences are planned.", color = Color(0xFFB9C5DD))
        }
    }
}

@Composable
private fun PlaceholderScreen(title: String, description: String) {
    GlassPanel {
        Text(title, color = Color.White, fontSize = 22.sp)
        Text(description, color = Color(0xFFD0D9EA))
    }
}

@Composable
private fun GlassPanel(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(24.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = { content() }
    )
}
