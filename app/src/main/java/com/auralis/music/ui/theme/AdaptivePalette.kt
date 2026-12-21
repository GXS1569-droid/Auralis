package com.auralis.music.ui.theme

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure Kotlin representation of adaptive UI colors derived from album artwork.
 * Stored as packed ARGB ints so normalization, contrast checks, and caching
 * can be unit-tested on the JVM without Android runtime stubs.
 */
data class AdaptiveColorTokens(
    val accentArgb: Int,
    val secondaryArgb: Int,
    val ambientPrimaryArgb: Int,
    val ambientSecondaryArgb: Int,
    val surfaceTintArgb: Int,
    val borderHighlightArgb: Int,
    val onAccentArgb: Int,
    val isDefault: Boolean = false
) {
    companion object {
        const val BASE_BACKGROUND_ARGB: Int = 0xFF050711.toInt()
        const val BASE_SURFACE_ARGB: Int = 0xFF0B1020.toInt()
        const val DEFAULT_ACCENT_ARGB: Int = 0xFF30D5FF.toInt()
        const val DEFAULT_SECONDARY_ARGB: Int = 0xFF8E5CFF.toInt()
        const val DARK_INK_ARGB: Int = 0xFF02131A.toInt()
        const val LIGHT_INK_ARGB: Int = 0xFFF2F6FF.toInt()

        val Default: AdaptiveColorTokens = AdaptiveColorTokens(
            accentArgb = DEFAULT_ACCENT_ARGB,
            secondaryArgb = DEFAULT_SECONDARY_ARGB,
            ambientPrimaryArgb = 0x1E30D5FF,
            ambientSecondaryArgb = 0x1A8E5CFF,
            surfaceTintArgb = 0x0A30D5FF,
            borderHighlightArgb = 0x4230D5FF,
            onAccentArgb = DARK_INK_ARGB,
            isDefault = true
        )
    }
}

data class HslColor(
    val hue: Float,        // 0f..360f
    val saturation: Float, // 0f..1f
    val lightness: Float   // 0f..1f
)

/**
 * Pure Kotlin color conversion, clamping, and WCAG contrast helpers.
 */
object AdaptiveColorMath {
    const val MIN_ACCENT_SATURATION: Float = 0.34f
    const val MAX_ACCENT_SATURATION: Float = 0.78f
    const val MIN_ACCENT_LIGHTNESS: Float = 0.54f
    const val MAX_ACCENT_LIGHTNESS: Float = 0.74f
    const val MIN_DARK_CONTRAST_RATIO: Double = 4.5

    fun alpha(argb: Int): Int = (argb ushr 24) and 0xFF
    fun red(argb: Int): Int = (argb ushr 16) and 0xFF
    fun green(argb: Int): Int = (argb ushr 8) and 0xFF
    fun blue(argb: Int): Int = argb and 0xFF

    fun withAlpha(rgb: Int, alpha: Int): Int =
        ((alpha.coerceIn(0, 255)) shl 24) or (rgb and 0x00FFFFFF)

    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a.coerceIn(0, 255)) shl 24) or
            ((r.coerceIn(0, 255)) shl 16) or
            ((g.coerceIn(0, 255)) shl 8) or
            (b.coerceIn(0, 255))

    fun argbToHsl(argb: Int): HslColor {
        val r = red(argb) / 255f
        val g = green(argb) / 255f
        val b = blue(argb) / 255f

        val maxChannel = max(r, max(g, b))
        val minChannel = min(r, min(g, b))
        val delta = maxChannel - minChannel
        val lightness = (maxChannel + minChannel) / 2f

        if (delta < 1e-5f) {
            return HslColor(hue = 0f, saturation = 0f, lightness = lightness)
        }

        val saturation = if (lightness > 0.5f) {
            delta / (2f - maxChannel - minChannel)
        } else {
            delta / (maxChannel + minChannel)
        }.coerceIn(0f, 1f)

        val hueRaw = when (maxChannel) {
            r -> ((g - b) / delta) + (if (g < b) 6f else 0f)
            g -> ((b - r) / delta) + 2f
            else -> ((r - g) / delta) + 4f
        }
        val hue = ((hueRaw * 60f) % 360f + 360f) % 360f
        return HslColor(hue = hue, saturation = saturation, lightness = lightness)
    }

    fun hslToArgb(hsl: HslColor, alpha: Int = 255): Int {
        val h = ((hsl.hue % 360f) + 360f) % 360f
        val s = hsl.saturation.coerceIn(0f, 1f)
        val l = hsl.lightness.coerceIn(0f, 1f)

        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f

        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }

        return argb(
            a = alpha,
            r = ((r1 + m) * 255f).roundToInt(),
            g = ((g1 + m) * 255f).roundToInt(),
            b = ((b1 + m) * 255f).roundToInt()
        )
    }

    fun relativeLuminance(argb: Int): Double {
        fun channel(value: Int): Double {
            val s = value / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(red(argb)) +
            0.7152 * channel(green(argb)) +
            0.0722 * channel(blue(argb))
    }

    fun contrastRatio(firstArgb: Int, secondArgb: Int): Double {
        val l1 = relativeLuminance(firstArgb)
        val l2 = relativeLuminance(secondArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun clampAccentHsl(
        hsl: HslColor,
        minSaturation: Float = MIN_ACCENT_SATURATION,
        maxSaturation: Float = MAX_ACCENT_SATURATION,
        minLightness: Float = MIN_ACCENT_LIGHTNESS,
        maxLightness: Float = MAX_ACCENT_LIGHTNESS
    ): HslColor = HslColor(
        hue = ((hsl.hue % 360f) + 360f) % 360f,
        saturation = hsl.saturation.coerceIn(minSaturation, maxSaturation),
        lightness = hsl.lightness.coerceIn(minLightness, maxLightness)
    )

    fun ensureReadableOnDark(
        colorArgb: Int,
        backgroundArgb: Int = AdaptiveColorTokens.BASE_BACKGROUND_ARGB,
        minContrast: Double = MIN_DARK_CONTRAST_RATIO
    ): Int {
        var hsl = clampAccentHsl(argbToHsl(colorArgb))
        var candidate = hslToArgb(hsl)
        var attempts = 0
        while (contrastRatio(candidate, backgroundArgb) < minContrast &&
            hsl.lightness < 0.88f &&
            attempts < 16
        ) {
            hsl = hsl.copy(lightness = (hsl.lightness + 0.025f).coerceAtMost(0.88f))
            candidate = hslToArgb(hsl)
            attempts++
        }
        return candidate
    }

    fun pickReadableOnAccent(accentArgb: Int): Int {
        val darkContrast = contrastRatio(AdaptiveColorTokens.DARK_INK_ARGB, accentArgb)
        val lightContrast = contrastRatio(AdaptiveColorTokens.LIGHT_INK_ARGB, accentArgb)
        return if (darkContrast >= lightContrast) {
            AdaptiveColorTokens.DARK_INK_ARGB
        } else {
            AdaptiveColorTokens.LIGHT_INK_ARGB
        }
    }

    fun circularHueDistance(firstHue: Float, secondHue: Float): Float {
        val diff = abs(((firstHue - secondHue) % 360f + 540f) % 360f - 180f)
        return diff
    }

    fun shiftHue(argb: Int, degrees: Float): Int {
        val hsl = argbToHsl(argb)
        return hslToArgb(hsl.copy(hue = ((hsl.hue + degrees) % 360f + 360f) % 360f))
    }
}

/**
 * Quantizes downsampled ARGB pixels into hue bins to select coordinated,
 * restrained accent and secondary colors suitable for a dark glass music player.
 */
object AdaptivePaletteExtractor {
    private const val HUE_BIN_COUNT = 24
    private const val BIN_SIZE_DEGREES = 360f / HUE_BIN_COUNT
    private const val MIN_CHROMA_SATURATION = 0.16f
    private const val MIN_LIGHTNESS = 0.06f
    private const val MAX_LIGHTNESS = 0.94f
    private const val MIN_SECONDARY_HUE_SEPARATION = 34f
    private const val ANALOGOUS_SECONDARY_SHIFT = 48f
    private const val MIN_TOTAL_WEIGHT = 4.0f

    private class HueBucket {
        var weight: Float = 0f
        var redSum: Float = 0f
        var greenSum: Float = 0f
        var blueSum: Float = 0f

        fun add(argb: Int, sampleWeight: Float) {
            weight += sampleWeight
            redSum += AdaptiveColorMath.red(argb) * sampleWeight
            greenSum += AdaptiveColorMath.green(argb) * sampleWeight
            blueSum += AdaptiveColorMath.blue(argb) * sampleWeight
        }

        fun averageArgb(): Int = AdaptiveColorMath.argb(
            a = 255,
            r = (redSum / weight).roundToInt(),
            g = (greenSum / weight).roundToInt(),
            b = (blueSum / weight).roundToInt()
        )
    }

    fun extractFromPixels(pixels: IntArray): AdaptiveColorTokens {
        if (pixels.isEmpty()) return AdaptiveColorTokens.Default

        val buckets = Array(HUE_BIN_COUNT) { HueBucket() }
        var totalWeight = 0f

        for (pixel in pixels) {
            if (AdaptiveColorMath.alpha(pixel) < 128) continue
            val hsl = AdaptiveColorMath.argbToHsl(pixel)
            if (hsl.saturation < MIN_CHROMA_SATURATION) continue
            if (hsl.lightness < MIN_LIGHTNESS || hsl.lightness > MAX_LIGHTNESS) continue

            // Prefer well-saturated mid-tones while avoiding neon spikes or near-blacks.
            val midToneFactor = 1f - abs(hsl.lightness - 0.52f).coerceAtMost(0.45f)
            val weight = (0.25f + hsl.saturation * 1.4f) * midToneFactor
            val binIndex = (hsl.hue / BIN_SIZE_DEGREES).toInt().coerceIn(0, HUE_BIN_COUNT - 1)
            buckets[binIndex].add(pixel, weight)
            totalWeight += weight
        }

        if (totalWeight < MIN_TOTAL_WEIGHT) {
            return AdaptiveColorTokens.Default
        }

        val rankedBuckets = buckets
            .filter { it.weight > 0f }
            .sortedByDescending { it.weight }
        if (rankedBuckets.isEmpty()) return AdaptiveColorTokens.Default

        val dominantRaw = rankedBuckets.first().averageArgb()
        val accentArgb = AdaptiveColorMath.ensureReadableOnDark(dominantRaw)
        val accentHue = AdaptiveColorMath.argbToHsl(accentArgb).hue

        val distinctSecondaryRaw = rankedBuckets
            .drop(1)
            .firstOrNull { bucket ->
                val candidateHue = AdaptiveColorMath.argbToHsl(bucket.averageArgb()).hue
                AdaptiveColorMath.circularHueDistance(accentHue, candidateHue) >= MIN_SECONDARY_HUE_SEPARATION &&
                    bucket.weight >= rankedBuckets.first().weight * 0.14f
            }
            ?.averageArgb()

        val secondaryBase = distinctSecondaryRaw
            ?: AdaptiveColorMath.shiftHue(accentArgb, ANALOGOUS_SECONDARY_SHIFT)
        val secondaryClamped = AdaptiveColorMath.hslToArgb(
            AdaptiveColorMath.clampAccentHsl(
                hsl = AdaptiveColorMath.argbToHsl(secondaryBase),
                minSaturation = 0.30f,
                maxSaturation = 0.68f,
                minLightness = 0.50f,
                maxLightness = 0.70f
            )
        )
        val secondaryArgb = AdaptiveColorMath.ensureReadableOnDark(
            colorArgb = secondaryClamped,
            minContrast = 4.0
        )

        return AdaptiveColorTokens(
            accentArgb = accentArgb,
            secondaryArgb = secondaryArgb,
            ambientPrimaryArgb = AdaptiveColorMath.withAlpha(accentArgb, 0x22),
            ambientSecondaryArgb = AdaptiveColorMath.withAlpha(secondaryArgb, 0x1B),
            surfaceTintArgb = AdaptiveColorMath.withAlpha(accentArgb, 0x0D),
            borderHighlightArgb = AdaptiveColorMath.withAlpha(accentArgb, 0x45),
            onAccentArgb = AdaptiveColorMath.pickReadableOnAccent(accentArgb),
            isDefault = false
        )
    }
}

/**
 * Thread-safe bounded LRU cache keyed by artwork URI to prevent repeated decoding.
 */
class AdaptivePaletteCache(private val maxEntries: Int = 24) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, AdaptiveColorTokens>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AdaptiveColorTokens>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }

    fun get(artworkUri: String): AdaptiveColorTokens? = synchronized(lock) {
        entries[artworkUri]
    }

    fun put(artworkUri: String, tokens: AdaptiveColorTokens) {
        if (artworkUri.isBlank()) return
        synchronized(lock) {
            entries[artworkUri] = tokens
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }
}
