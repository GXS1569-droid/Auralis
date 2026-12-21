package com.auralis.music

import com.auralis.music.ui.navigation.AuralisBackStack
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.AuralisEqualizerSpec
import com.auralis.music.ui.navigation.AuralisNavigationLayout
import com.auralis.music.ui.navigation.AuralisWindowClass
import com.auralis.music.ui.navigation.LibraryCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuralisNavigationTest {

    @Test
    fun destinations_containsSixOrderedUniqueTabs() {
        val destinations = AuralisDestination.entries
        assertEquals(6, destinations.size)
        assertEquals(
            listOf(
                AuralisDestination.Home,
                AuralisDestination.Library,
                AuralisDestination.Player,
                AuralisDestination.Equalizer,
                AuralisDestination.AudioLab,
                AuralisDestination.Settings
            ),
            destinations
        )
        assertEquals(6, destinations.map { it.route }.toSet().size)
        destinations.forEach {
            assertTrue(it.title.isNotBlank())
            assertTrue(it.navLabel.isNotBlank())
        }
    }

    @Test
    fun backStack_startsAtHomeAndCannotPop() {
        val initial = AuralisBackStack.initial()
        assertEquals(listOf(AuralisDestination.Home), initial)
        assertEquals(AuralisDestination.Home, AuralisBackStack.current(initial))
        assertFalse(AuralisBackStack.canPop(initial))
    }

    @Test
    fun navigateTo_avoidsDuplicateConsecutiveAndRevisitedEntries() {
        var stack = AuralisBackStack.initial()
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Library)
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Library)
        assertEquals(listOf(AuralisDestination.Home, AuralisDestination.Library), stack)

        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Player)
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Equalizer)
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Library)
        assertEquals(
            listOf(
                AuralisDestination.Home,
                AuralisDestination.Player,
                AuralisDestination.Equalizer,
                AuralisDestination.Library
            ),
            stack
        )
        assertEquals(stack.size, stack.toSet().size)
    }

    @Test
    fun popBack_returnsThroughHistoryToHome() {
        var stack = AuralisBackStack.initial()
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.AudioLab)
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Settings)
        assertTrue(AuralisBackStack.canPop(stack))

        stack = AuralisBackStack.popBack(stack)
        assertEquals(AuralisDestination.AudioLab, AuralisBackStack.current(stack))

        stack = AuralisBackStack.popBack(stack)
        assertEquals(AuralisDestination.Home, AuralisBackStack.current(stack))
        assertFalse(AuralisBackStack.canPop(stack))
    }

    @Test
    fun navigateToHome_resetsStackToRootHome() {
        var stack = AuralisBackStack.initial()
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Library)
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Player)
        stack = AuralisBackStack.navigateTo(stack, AuralisDestination.Home)
        assertEquals(listOf(AuralisDestination.Home), stack)
        assertFalse(AuralisBackStack.canPop(stack))
    }

    @Test
    fun libraryCategoriesAndEqualizerSpec_matchExpectedCounts() {
        assertEquals(
            listOf("Songs", "Albums", "Artists", "Playlists"),
            LibraryCategory.entries.map { it.label }
        )
        assertEquals(12, AuralisEqualizerSpec.bandFrequencies.size)
        assertTrue(AuralisEqualizerSpec.presets.contains("Flat"))
    }

    @Test
    fun windowClassAndRail_classifyCompactMediumAndExpandedWidths() {
        assertEquals(AuralisWindowClass.Compact, AuralisNavigationLayout.windowClassForWidthDp(320))
        assertEquals(AuralisWindowClass.Compact, AuralisNavigationLayout.windowClassForWidthDp(412))
        assertEquals(AuralisWindowClass.Medium, AuralisNavigationLayout.windowClassForWidthDp(600))
        assertEquals(AuralisWindowClass.Medium, AuralisNavigationLayout.windowClassForWidthDp(839))
        assertEquals(AuralisWindowClass.Expanded, AuralisNavigationLayout.windowClassForWidthDp(840))

        assertFalse(AuralisNavigationLayout.useNavigationRail(412))
        assertFalse(AuralisNavigationLayout.useNavigationRail(720))
        assertTrue(AuralisNavigationLayout.useNavigationRail(840))
        assertTrue(AuralisNavigationLayout.isVeryCompact(320))
        assertFalse(AuralisNavigationLayout.isVeryCompact(390))
    }

    @Test
    fun shouldShowMiniPlayer_hidesOnPlayerAndWhenNoActiveTrack() {
        assertFalse(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Home, hasActiveTrack = false))
        assertFalse(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Player, hasActiveTrack = false))
        assertFalse(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Player, hasActiveTrack = true))

        assertTrue(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Home, hasActiveTrack = true))
        assertTrue(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Library, hasActiveTrack = true))
        assertTrue(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Equalizer, hasActiveTrack = true))
        assertTrue(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.AudioLab, hasActiveTrack = true))
        assertTrue(AuralisNavigationLayout.shouldShowMiniPlayer(AuralisDestination.Settings, hasActiveTrack = true))
    }

    @Test
    fun horizontalBarPadding_scalesAcrossScreenSizes() {
        assertEquals(2, AuralisNavigationLayout.horizontalBarPaddingDp(320))
        assertEquals(6, AuralisNavigationLayout.horizontalBarPaddingDp(412))
        assertEquals(16, AuralisNavigationLayout.horizontalBarPaddingDp(700))
        assertEquals(20, AuralisNavigationLayout.horizontalBarPaddingDp(900))
    }
}
