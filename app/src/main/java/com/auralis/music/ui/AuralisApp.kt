package com.auralis.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.components.AuralisBackdrop
import com.auralis.music.ui.components.AuralisBottomBar
import com.auralis.music.ui.navigation.AuralisBackStack
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.AuralisEqualizerSpec
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.screens.AudioLabScreen
import com.auralis.music.ui.screens.EqualizerScreen
import com.auralis.music.ui.screens.HomeScreen
import com.auralis.music.ui.screens.LibraryScreen
import com.auralis.music.ui.screens.PlayerScreen
import com.auralis.music.ui.screens.SettingsScreen

private val BackStackSaver = listSaver<List<AuralisDestination>, String>(
    save = { stack -> stack.map(AuralisDestination::route) },
    restore = { routes ->
        routes.mapNotNull(AuralisDestination::fromRoute)
            .ifEmpty { AuralisBackStack.initial() }
    }
)

@Composable
fun AuralisApp() {
    var backStack by rememberSaveable(stateSaver = BackStackSaver) {
        mutableStateOf(AuralisBackStack.initial())
    }
    var selectedLibraryCategoryName by rememberSaveable {
        mutableStateOf(LibraryCategory.Songs.name)
    }
    var selectedEqPreset by rememberSaveable {
        mutableStateOf(AuralisEqualizerSpec.presets.first())
    }

    val currentDestination = AuralisBackStack.current(backStack)
    val selectedLibraryCategory = LibraryCategory.entries
        .firstOrNull { it.name == selectedLibraryCategoryName }
        ?: LibraryCategory.Songs

    fun navigateTo(destination: AuralisDestination) {
        backStack = AuralisBackStack.navigateTo(backStack, destination)
    }

    BackHandler(enabled = AuralisBackStack.canPop(backStack)) {
        backStack = AuralisBackStack.popBack(backStack)
    }

    AuralisBackdrop {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            bottomBar = {
                AuralisBottomBar(
                    current = currentDestination,
                    onSelect = ::navigateTo
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(bottom = innerPadding.calculateBottomPadding()),
                contentAlignment = Alignment.TopCenter
            ) {
                Crossfade(
                    targetState = currentDestination,
                    animationSpec = tween(durationMillis = 180),
                    label = "auralis_destination_crossfade",
                    modifier = Modifier.widthIn(max = 760.dp)
                ) { destination ->
                    when (destination) {
                        AuralisDestination.Home -> HomeScreen(
                            onOpenLibraryCategory = { category ->
                                selectedLibraryCategoryName = category.name
                                navigateTo(AuralisDestination.Library)
                            },
                            onNavigate = ::navigateTo
                        )
                        AuralisDestination.Library -> LibraryScreen(
                            selectedCategory = selectedLibraryCategory,
                            onSelectCategory = { category ->
                                selectedLibraryCategoryName = category.name
                            }
                        )
                        AuralisDestination.Player -> PlayerScreen()
                        AuralisDestination.Equalizer -> EqualizerScreen(
                            selectedPreset = selectedEqPreset,
                            onSelectPreset = { preset -> selectedEqPreset = preset }
                        )
                        AuralisDestination.AudioLab -> AudioLabScreen()
                        AuralisDestination.Settings -> SettingsScreen()
                    }
                }
            }
        }
    }
}
