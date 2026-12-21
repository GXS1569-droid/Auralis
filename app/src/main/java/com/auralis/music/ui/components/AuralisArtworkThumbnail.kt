package com.auralis.music.ui.components

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.theme.AlbumArtworkThemeLoader
import com.auralis.music.ui.theme.AuralisColors
import com.auralis.music.ui.theme.AuralisPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Bounded LRU cache for small decoded artwork thumbnails (~96px) to avoid repeated
 * disk/ContentResolver decoding while keeping memory usage strictly bounded.
 */
private object ArtworkThumbnailCache {
    private const val MAX_ENTRIES = 12
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
            size > MAX_ENTRIES
    }

    fun get(uri: String): ImageBitmap? = synchronized(lock) { entries[uri] }

    fun put(uri: String, bitmap: ImageBitmap) {
        synchronized(lock) { entries[uri] = bitmap }
    }
}

/**
 * Displays a compact, rounded album artwork thumbnail decoded off the main thread
 * with a clean AURALIS placeholder when artwork is missing or unreadable.
 */
@Composable
fun AuralisArtworkThumbnail(
    artworkUri: String?,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    cornerRadius: Dp = 12.dp
) {
    val palette = AuralisPalette.current
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }

    val imageBitmap by produceState<ImageBitmap?>(
        initialValue = artworkUri?.takeIf { it.isNotBlank() }?.let(ArtworkThumbnailCache::get),
        key1 = artworkUri,
        key2 = appContext
    ) {
        if (artworkUri.isNullOrBlank()) {
            value = null
            return@produceState
        }
        ArtworkThumbnailCache.get(artworkUri)?.let { cached ->
            value = cached
            return@produceState
        }
        value = null

        val loaded = withContext(Dispatchers.IO) {
            val parsed = try {
                Uri.parse(artworkUri)
            } catch (_: Exception) {
                return@withContext null
            }
            val scheme = parsed.scheme?.lowercase()
            if (scheme != "content" && scheme != "file") return@withContext null

            ensureActive()
            val bitmap = AlbumArtworkThemeLoader.decodeSampledBitmap(
                context = appContext,
                uri = parsed,
                targetSizePx = 112
            ) ?: return@withContext null

            try {
                ensureActive()
                bitmap.asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }
        if (loaded != null) {
            ArtworkThumbnailCache.put(artworkUri, loaded)
        }
        value = loaded
    }

    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(palette.accentMuted)
            .border(0.9.dp, AuralisColors.GlassBorder, shape),
        contentAlignment = Alignment.Center
    ) {
        val activeImage = imageBitmap
        if (activeImage != null) {
            Image(
                bitmap = activeImage,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = AuralisIcons.MusicNote,
                contentDescription = contentDescription,
                tint = palette.accent,
                modifier = Modifier.size(size * 0.45f)
            )
        }
    }
}
