package com.auralis.music.ui.navigation

enum class AuralisDestination(
    val route: String,
    val title: String,
    val navLabel: String
) {
    Home(route = "home", title = "Home", navLabel = "Home"),
    Library(route = "library", title = "Library", navLabel = "Library"),
    Player(route = "player", title = "Player", navLabel = "Player"),
    Equalizer(route = "equalizer", title = "Equalizer", navLabel = "EQ"),
    AudioLab(route = "audio_lab", title = "Audio Lab", navLabel = "Lab"),
    Settings(route = "settings", title = "Settings", navLabel = "Settings");

    companion object {
        val defaultDestination: AuralisDestination = Home

        fun fromRoute(route: String): AuralisDestination? =
            entries.firstOrNull { it.route == route }
    }
}

enum class LibraryCategory(val label: String) {
    Songs("Songs"),
    Albums("Albums"),
    Artists("Artists"),
    Playlists("Playlists")
}

object AuralisEqualizerSpec {
    val bandFrequencies: List<String> = listOf(
        "31", "63", "125", "250", "500", "1k",
        "2k", "4k", "6k", "8k", "12k", "16k"
    )

    val presets: List<String> = listOf(
        "Flat",
        "Acoustic",
        "Bass Boost",
        "Vocal",
        "Electronic",
        "Late Night",
        "Studio"
    )
}

/**
 * Pure Kotlin back-stack helper for the six top-level destinations.
 * Keeps Home as the base destination and prevents duplicate entries.
 */
object AuralisBackStack {
    fun initial(): List<AuralisDestination> = listOf(AuralisDestination.defaultDestination)

    fun navigateTo(
        stack: List<AuralisDestination>,
        destination: AuralisDestination
    ): List<AuralisDestination> {
        val normalized = stack.ifEmpty { initial() }
        if (normalized.last() == destination) return normalized

        if (destination == AuralisDestination.defaultDestination) {
            return initial()
        }

        val withoutTarget = normalized.filterNot { it == destination }
        val rooted = if (withoutTarget.firstOrNull() == AuralisDestination.defaultDestination) {
            withoutTarget
        } else {
            listOf(AuralisDestination.defaultDestination) + withoutTarget
        }
        return rooted + destination
    }

    fun popBack(stack: List<AuralisDestination>): List<AuralisDestination> {
        if (stack.size <= 1) return initial()
        return stack.dropLast(1)
    }

    fun canPop(stack: List<AuralisDestination>): Boolean = stack.size > 1

    fun current(stack: List<AuralisDestination>): AuralisDestination =
        stack.lastOrNull() ?: AuralisDestination.defaultDestination
}
