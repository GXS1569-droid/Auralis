package com.auralis.music.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object AuralisIcons {
    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.75f,
        block: PathBuilder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).path(
        fill = null,
        stroke = SolidColor(Color.White),
        strokeLineWidth = strokeWidth,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block
    ).build()

    val Home: ImageVector by lazy {
        strokeIcon("AuralisHome") {
            moveTo(3.5f, 10.5f)
            lineTo(12f, 3.5f)
            lineTo(20.5f, 10.5f)
            moveTo(5.5f, 9.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(10f)
            verticalLineTo(14.5f)
            horizontalLineTo(14f)
            verticalLineTo(19.5f)
            horizontalLineTo(18.5f)
            verticalLineTo(9.5f)
        }
    }

    val Library: ImageVector by lazy {
        strokeIcon("AuralisLibrary") {
            moveTo(4.5f, 5f)
            verticalLineTo(19f)
            moveTo(9f, 5f)
            verticalLineTo(19f)
            moveTo(13.5f, 5.5f)
            lineTo(19.5f, 18.5f)
            moveTo(4.5f, 19f)
            horizontalLineTo(19.5f)
        }
    }

    val Player: ImageVector by lazy {
        strokeIcon("AuralisPlayer") {
            moveTo(12f, 3.5f)
            arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
            close()
            moveTo(10f, 8.5f)
            lineTo(16f, 12f)
            lineTo(10f, 15.5f)
            close()
        }
    }

    val Equalizer: ImageVector by lazy {
        strokeIcon("AuralisEqualizer") {
            moveTo(5f, 4.5f)
            verticalLineTo(19.5f)
            moveTo(12f, 4.5f)
            verticalLineTo(19.5f)
            moveTo(19f, 4.5f)
            verticalLineTo(19.5f)
            moveTo(3f, 9f)
            horizontalLineTo(7f)
            moveTo(10f, 14.5f)
            horizontalLineTo(14f)
            moveTo(17f, 10f)
            horizontalLineTo(21f)
        }
    }

    val AudioLab: ImageVector by lazy {
        strokeIcon("AuralisAudioLab") {
            moveTo(3f, 12f)
            horizontalLineTo(6f)
            lineTo(8.5f, 6f)
            lineTo(12f, 18f)
            lineTo(15.5f, 8.5f)
            lineTo(18f, 12f)
            horizontalLineTo(21f)
        }
    }

    val Settings: ImageVector by lazy {
        strokeIcon("AuralisSettings") {
            moveTo(12f, 9f)
            arcTo(3f, 3f, 0f, true, true, 11.99f, 9f)
            close()
            moveTo(12f, 3f)
            verticalLineTo(5.2f)
            moveTo(12f, 18.8f)
            verticalLineTo(21f)
            moveTo(3f, 12f)
            horizontalLineTo(5.2f)
            moveTo(18.8f, 12f)
            horizontalLineTo(21f)
            moveTo(5.6f, 5.6f)
            lineTo(7.2f, 7.2f)
            moveTo(16.8f, 16.8f)
            lineTo(18.4f, 18.4f)
            moveTo(18.4f, 5.6f)
            lineTo(16.8f, 7.2f)
            moveTo(7.2f, 16.8f)
            lineTo(5.6f, 18.4f)
        }
    }

    val MusicNote: ImageVector by lazy {
        strokeIcon("AuralisMusicNote") {
            moveTo(10f, 17.5f)
            arcTo(2.5f, 2.5f, 0f, true, true, 9.99f, 17.5f)
            close()
            moveTo(12.5f, 17.5f)
            verticalLineTo(5f)
            lineTo(18.5f, 7f)
            lineTo(18.5f, 10f)
            lineTo(12.5f, 8f)
        }
    }

    val Play: ImageVector by lazy {
        ImageVector.Builder(
            name = "AuralisPlayFilled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).path(
            fill = SolidColor(Color.White),
            pathBuilder = {
                moveTo(8f, 5.5f)
                lineTo(19f, 12f)
                lineTo(8f, 18.5f)
                close()
            }
        ).build()
    }

    val Pause: ImageVector by lazy {
        ImageVector.Builder(
            name = "AuralisPauseFilled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).path(
            fill = SolidColor(Color.White),
            pathBuilder = {
                moveTo(7f, 5.5f)
                horizontalLineTo(10.5f)
                verticalLineTo(18.5f)
                horizontalLineTo(7f)
                close()
                moveTo(13.5f, 5.5f)
                horizontalLineTo(17f)
                verticalLineTo(18.5f)
                horizontalLineTo(13.5f)
                close()
            }
        ).build()
    }

    val SkipPrevious: ImageVector by lazy {
        strokeIcon("AuralisSkipPrevious") {
            moveTo(6.5f, 6f)
            verticalLineTo(18f)
            moveTo(17.5f, 6.5f)
            lineTo(9.5f, 12f)
            lineTo(17.5f, 17.5f)
            close()
        }
    }

    val SkipNext: ImageVector by lazy {
        strokeIcon("AuralisSkipNext") {
            moveTo(17.5f, 6f)
            verticalLineTo(18f)
            moveTo(6.5f, 6.5f)
            lineTo(14.5f, 12f)
            lineTo(6.5f, 17.5f)
            close()
        }
    }

    val Shuffle: ImageVector by lazy {
        strokeIcon("AuralisShuffle") {
            moveTo(4f, 7f)
            horizontalLineTo(8f)
            lineTo(16f, 17f)
            horizontalLineTo(20f)
            moveTo(17.5f, 14.5f)
            lineTo(20f, 17f)
            lineTo(17.5f, 19.5f)
            moveTo(4f, 17f)
            horizontalLineTo(8f)
            lineTo(10.5f, 13.9f)
            moveTo(13.5f, 10.1f)
            lineTo(16f, 7f)
            horizontalLineTo(20f)
            moveTo(17.5f, 4.5f)
            lineTo(20f, 7f)
            lineTo(17.5f, 9.5f)
        }
    }

    val Repeat: ImageVector by lazy {
        strokeIcon("AuralisRepeat") {
            moveTo(17f, 4.5f)
            lineTo(20f, 7.5f)
            lineTo(17f, 10.5f)
            moveTo(4f, 11f)
            verticalLineTo(9.5f)
            curveTo(4f, 8.4f, 4.9f, 7.5f, 6f, 7.5f)
            horizontalLineTo(20f)
            moveTo(7f, 19.5f)
            lineTo(4f, 16.5f)
            lineTo(7f, 13.5f)
            moveTo(20f, 13f)
            verticalLineTo(14.5f)
            curveTo(20f, 15.6f, 19.1f, 16.5f, 18f, 16.5f)
            horizontalLineTo(4f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("AuralisChevronRight") {
            moveTo(9.5f, 6f)
            lineTo(15.5f, 12f)
            lineTo(9.5f, 18f)
        }
    }

    val Album: ImageVector by lazy {
        strokeIcon("AuralisAlbum") {
            moveTo(12f, 3.5f)
            arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
            close()
            moveTo(12f, 9.5f)
            arcTo(2.5f, 2.5f, 0f, true, true, 11.99f, 9.5f)
            close()
        }
    }

    val Artist: ImageVector by lazy {
        strokeIcon("AuralisArtist") {
            moveTo(12f, 5f)
            arcTo(3.5f, 3.5f, 0f, true, true, 11.99f, 5f)
            close()
            moveTo(5.5f, 19.5f)
            curveTo(5.5f, 15.9f, 8.4f, 13.5f, 12f, 13.5f)
            curveTo(15.6f, 13.5f, 18.5f, 15.9f, 18.5f, 19.5f)
        }
    }

    val Playlist: ImageVector by lazy {
        strokeIcon("AuralisPlaylist") {
            moveTo(4f, 6.5f)
            horizontalLineTo(15f)
            moveTo(4f, 11.5f)
            horizontalLineTo(15f)
            moveTo(4f, 16.5f)
            horizontalLineTo(10.5f)
            moveTo(16f, 18.5f)
            arcTo(1.8f, 1.8f, 0f, true, true, 15.99f, 18.5f)
            close()
            moveTo(17.8f, 18.5f)
            verticalLineTo(10.5f)
            lineTo(20.5f, 11.5f)
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("AuralisSearch") {
            moveTo(10.5f, 4.5f)
            arcTo(6f, 6f, 0f, true, true, 10.49f, 4.5f)
            close()
            moveTo(15f, 15f)
            lineTo(20f, 20f)
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("AuralisClose") {
            moveTo(6.5f, 6.5f)
            lineTo(17.5f, 17.5f)
            moveTo(17.5f, 6.5f)
            lineTo(6.5f, 17.5f)
        }
    }

    val ArrowBack: ImageVector by lazy {
        strokeIcon("AuralisArrowBack") {
            moveTo(19f, 12f)
            horizontalLineTo(5.5f)
            moveTo(11f, 6.5f)
            lineTo(5.5f, 12f)
            lineTo(11f, 17.5f)
        }
    }

    val Plus: ImageVector by lazy {
        strokeIcon("AuralisPlus") {
            moveTo(12f, 5.5f)
            verticalLineTo(18.5f)
            moveTo(5.5f, 12f)
            horizontalLineTo(18.5f)
        }
    }

    val Edit: ImageVector by lazy {
        strokeIcon("AuralisEdit") {
            moveTo(4.5f, 19.5f)
            horizontalLineTo(8.2f)
            lineTo(18.8f, 8.9f)
            lineTo(15.1f, 5.2f)
            lineTo(4.5f, 15.8f)
            close()
            moveTo(13.2f, 7.1f)
            lineTo(16.9f, 10.8f)
        }
    }

    val Trash: ImageVector by lazy {
        strokeIcon("AuralisTrash") {
            moveTo(4.5f, 7f)
            horizontalLineTo(19.5f)
            moveTo(9f, 7f)
            verticalLineTo(4.8f)
            horizontalLineTo(15f)
            verticalLineTo(7f)
            moveTo(6.8f, 7f)
            lineTo(7.6f, 19.2f)
            horizontalLineTo(16.4f)
            lineTo(17.2f, 7f)
            moveTo(10.2f, 11f)
            verticalLineTo(16f)
            moveTo(13.8f, 11f)
            verticalLineTo(16f)
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("AuralisCheck") {
            moveTo(5f, 12.5f)
            lineTo(9.8f, 17.2f)
            lineTo(19f, 7.2f)
        }
    }
}
