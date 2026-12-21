package com.auralis.music.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Decodes album artwork off the main thread at a small bounded resolution (max ~64px),
 * extracts normalized adaptive colors, and caches results per URI.
 */
object AlbumArtworkThemeLoader {
    private const val TARGET_SAMPLE_SIZE_PX = 64
    private val paletteCache = AdaptivePaletteCache(maxEntries = 24)

    fun cachedOrDefault(artworkUri: String?): AdaptiveColorTokens? {
        if (artworkUri.isNullOrBlank()) return AdaptiveColorTokens.Default
        return paletteCache.get(artworkUri)
    }

    suspend fun loadPalette(
        context: Context,
        artworkUri: String?
    ): AdaptiveColorTokens = withContext(Dispatchers.IO) {
        if (artworkUri.isNullOrBlank()) return@withContext AdaptiveColorTokens.Default

        paletteCache.get(artworkUri)?.let { return@withContext it }

        val parsedUri = try {
            Uri.parse(artworkUri)
        } catch (_: Exception) {
            return@withContext AdaptiveColorTokens.Default
        }

        val scheme = parsedUri.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") {
            return@withContext AdaptiveColorTokens.Default
        }

        ensureActive()
        val bitmap = decodeSampledBitmap(context.applicationContext, parsedUri, TARGET_SAMPLE_SIZE_PX)
            ?: return@withContext AdaptiveColorTokens.Default

        val tokens = try {
            ensureActive()
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) {
                AdaptiveColorTokens.Default
            } else {
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                AdaptivePaletteExtractor.extractFromPixels(pixels)
            }
        } catch (_: OutOfMemoryError) {
            AdaptiveColorTokens.Default
        } finally {
            bitmap.recycle()
        }

        ensureActive()
        paletteCache.put(artworkUri, tokens)
        tokens
    }

    internal fun decodeSampledBitmap(
        context: Context,
        uri: Uri,
        targetSizePx: Int = TARGET_SAMPLE_SIZE_PX
    ): Bitmap? {
        val resolver = context.contentResolver
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            } ?: return null

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = computeInSampleSize(
                width = bounds.outWidth,
                height = bounds.outHeight,
                targetSize = targetSizePx
            )
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, targetSize: Int): Int {
        var inSampleSize = 1
        val largestSide = maxOf(width, height)
        while ((largestSide / inSampleSize) > targetSize * 2) {
            inSampleSize *= 2
        }
        return inSampleSize.coerceAtLeast(1)
    }
}

/**
 * Observes [artworkUri] with cancellation safety so stale extraction results
 * can never overwrite the palette of a newer track.
 */
@Composable
fun rememberAdaptivePalette(artworkUri: String?): AdaptiveColorTokens {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }

    var activeTokens by remember(artworkUri) {
        mutableStateOf(
            AlbumArtworkThemeLoader.cachedOrDefault(artworkUri) ?: AdaptiveColorTokens.Default
        )
    }

    LaunchedEffect(artworkUri, appContext) {
        val cached = AlbumArtworkThemeLoader.cachedOrDefault(artworkUri)
        if (cached != null) {
            activeTokens = cached
            return@LaunchedEffect
        }
        val extracted = AlbumArtworkThemeLoader.loadPalette(appContext, artworkUri)
        activeTokens = extracted
    }

    return activeTokens
}
