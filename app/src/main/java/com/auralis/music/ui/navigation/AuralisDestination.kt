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

enum class AuralisWindowClass {
    Compact,
    Medium,
    Expanded
}

/**
 * Pure Kotlin responsive layout and mini-player visibility rules shared across
 * phone, foldable, tablet, and landscape configurations.
 */
object AuralisNavigationLayout {
    const val MEDIUM_WIDTH_DP: Int = 600
    const val EXPANDED_WIDTH_DP: Int = 840
    const val VERY_COMPACT_WIDTH_DP: Int = 360

    fun windowClassForWidthDp(widthDp: Int): AuralisWindowClass = when {
        widthDp >= EXPANDED_WIDTH_DP -> AuralisWindowClass.Expanded
        widthDp >= MEDIUM_WIDTH_DP -> AuralisWindowClass.Medium
        else -> AuralisWindowClass.Compact
    }

    fun useNavigationRail(widthDp: Int): Boolean =
        windowClassForWidthDp(widthDp) == AuralisWindowClass.Expanded

    fun isVeryCompact(widthDp: Int): Boolean =
        widthDp in 1 until VERY_COMPACT_WIDTH_DP

    fun shouldShowMiniPlayer(
        currentDestination: AuralisDestination,
        hasActiveTrack: Boolean
    ): Boolean = hasActiveTrack && currentDestination != AuralisDestination.Player

    fun horizontalBarPaddingDp(widthDp: Int): Int = when (windowClassForWidthDp(widthDp)) {
        AuralisWindowClass.Compact -> if (isVeryCompact(widthDp)) 2 else 6
        AuralisWindowClass.Medium -> 16
        AuralisWindowClass.Expanded -> 20
    }
}
