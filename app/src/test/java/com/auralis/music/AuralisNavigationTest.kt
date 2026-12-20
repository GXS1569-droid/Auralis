package com.auralis.music

import com.auralis.music.ui.navigation.AuralisBackStack
import com.auralis.music.ui.navigation.AuralisDestination
import com.auralis.music.ui.navigation.AuralisEqualizerSpec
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
}
