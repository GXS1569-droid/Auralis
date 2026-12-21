package com.auralis.music

import com.auralis.music.ui.theme.AdaptiveColorMath
import com.auralis.music.ui.theme.AdaptiveColorTokens
import com.auralis.music.ui.theme.AdaptivePaletteCache
import com.auralis.music.ui.theme.AdaptivePaletteExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptivePaletteTest {

    @Test
    fun extract_returnsDefaultForEmptyTransparentAndGrayscaleArtwork() {
        assertEquals(
            AdaptiveColorTokens.Default,
            AdaptivePaletteExtractor.extractFromPixels(IntArray(0))
        )

        val transparentPixels = IntArray(64) { 0x00FF0000 }
        assertEquals(
            AdaptiveColorTokens.Default,
            AdaptivePaletteExtractor.extractFromPixels(transparentPixels)
        )

        val grayscalePixels = IntArray(100) { index ->
            val shade = (index * 2).coerceIn(0, 255)
            AdaptiveColorMath.argb(255, shade, shade, shade)
        }
        assertEquals(
            AdaptiveColorTokens.Default,
            AdaptivePaletteExtractor.extractFromPixels(grayscalePixels)
        )
    }

    @Test
    fun extract_normalizesOversaturatedAndDarkDominantColors() {
        val neonRed = AdaptiveColorMath.argb(255, 255, 0, 0)
        val neonTokens = AdaptivePaletteExtractor.extractFromPixels(IntArray(80) { neonRed })
        assertFalse(neonTokens.isDefault)
        val neonHsl = AdaptiveColorMath.argbToHsl(neonTokens.accentArgb)
        assertTrue(neonHsl.saturation <= AdaptiveColorMath.MAX_ACCENT_SATURATION + 0.01f)
        assertTrue(neonHsl.lightness in (AdaptiveColorMath.MIN_ACCENT_LIGHTNESS - 0.01f)..0.88f)
        assertTrue(
            AdaptiveColorMath.contrastRatio(
                neonTokens.accentArgb,
                AdaptiveColorTokens.BASE_BACKGROUND_ARGB
            ) >= AdaptiveColorMath.MIN_DARK_CONTRAST_RATIO
        )

        val deepNavy = AdaptiveColorMath.argb(255, 10, 24, 60)
        val darkTokens = AdaptivePaletteExtractor.extractFromPixels(IntArray(80) { deepNavy })
        assertFalse(darkTokens.isDefault)
        assertTrue(
            AdaptiveColorMath.contrastRatio(
                darkTokens.accentArgb,
                AdaptiveColorTokens.BASE_BACKGROUND_ARGB
            ) >= AdaptiveColorMath.MIN_DARK_CONTRAST_RATIO
        )
    }

    @Test
    fun extract_picksDistinctSecondaryForTwoToneArtworkAndAnalogousForSingleHue() {
        val teal = AdaptiveColorMath.argb(255, 24, 180, 190)
        val amber = AdaptiveColorMath.argb(255, 224, 148, 36)
        val twoTone = IntArray(100) { index -> if (index < 65) teal else amber }
        val twoToneTokens = AdaptivePaletteExtractor.extractFromPixels(twoTone)

        val accentHue = AdaptiveColorMath.argbToHsl(twoToneTokens.accentArgb).hue
        val secondaryHue = AdaptiveColorMath.argbToHsl(twoToneTokens.secondaryArgb).hue
        assertTrue(AdaptiveColorMath.circularHueDistance(accentHue, secondaryHue) >= 34f)

        val singleHue = IntArray(80) { teal }
        val singleTokens = AdaptivePaletteExtractor.extractFromPixels(singleHue)
        val singleAccentHue = AdaptiveColorMath.argbToHsl(singleTokens.accentArgb).hue
        val singleSecondaryHue = AdaptiveColorMath.argbToHsl(singleTokens.secondaryArgb).hue
        assertTrue(AdaptiveColorMath.circularHueDistance(singleAccentHue, singleSecondaryHue) >= 30f)
    }

    @Test
    fun pickReadableOnAccent_selectsHigherContrastInk() {
        val brightAccent = AdaptiveColorMath.argb(255, 140, 235, 255)
        assertEquals(
            AdaptiveColorTokens.DARK_INK_ARGB,
            AdaptiveColorMath.pickReadableOnAccent(brightAccent)
        )

        val darkAccent = AdaptiveColorMath.argb(255, 42, 48, 92)
        assertEquals(
            AdaptiveColorTokens.LIGHT_INK_ARGB,
            AdaptiveColorMath.pickReadableOnAccent(darkAccent)
        )
    }

    @Test
    fun colorMath_hslRoundTripAndCircularHueDistanceWorkAcrossWraparound() {
        val sample = AdaptiveColorMath.argb(255, 62, 168, 214)
        val roundTrip = AdaptiveColorMath.hslToArgb(AdaptiveColorMath.argbToHsl(sample))
        assertTrue(kotlin.math.abs(AdaptiveColorMath.red(sample) - AdaptiveColorMath.red(roundTrip)) <= 2)
        assertTrue(kotlin.math.abs(AdaptiveColorMath.green(sample) - AdaptiveColorMath.green(roundTrip)) <= 2)
        assertTrue(kotlin.math.abs(AdaptiveColorMath.blue(sample) - AdaptiveColorMath.blue(roundTrip)) <= 2)

        assertEquals(20f, AdaptiveColorMath.circularHueDistance(350f, 10f), 0.01f)
        assertEquals(20f, AdaptiveColorMath.circularHueDistance(10f, 350f), 0.01f)
        assertEquals(180f, AdaptiveColorMath.circularHueDistance(0f, 180f), 0.01f)
    }

    @Test
    fun paletteCache_evictsLeastRecentlyUsedAndClearsSafely() {
        val cache = AdaptivePaletteCache(maxEntries = 2)
        val t1 = AdaptiveColorTokens.Default.copy(accentArgb = 0xFF112233.toInt(), isDefault = false)
        val t2 = AdaptiveColorTokens.Default.copy(accentArgb = 0xFF445566.toInt(), isDefault = false)
        val t3 = AdaptiveColorTokens.Default.copy(accentArgb = 0xFF778899.toInt(), isDefault = false)

        cache.put("content://albumart/1", t1)
        cache.put("content://albumart/2", t2)
        // Touch entry 1 so entry 2 becomes least recently used.
        assertEquals(t1, cache.get("content://albumart/1"))

        cache.put("content://albumart/3", t3)
        assertEquals(2, cache.size())
        assertEquals(t1, cache.get("content://albumart/1"))
        assertNull(cache.get("content://albumart/2"))
        assertEquals(t3, cache.get("content://albumart/3"))

        cache.put("   ", t1)
        assertEquals(2, cache.size())

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.get("content://albumart/1"))
    }
}
