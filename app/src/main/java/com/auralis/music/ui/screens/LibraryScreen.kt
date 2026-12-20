package com.auralis.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auralis.music.ui.components.AuralisGlassPanel
import com.auralis.music.ui.components.AuralisIcons
import com.auralis.music.ui.components.AuralisScreenHeader
import com.auralis.music.ui.navigation.LibraryCategory
import com.auralis.music.ui.theme.AuralisColors

@Composable
fun LibraryScreen(
    selectedCategory: LibraryCategory,
    onSelectCategory: (LibraryCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            AuralisScreenHeader(
                title = "Library",
                subtitle = "Local and connected music collections"
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AuralisColors.Surface)
                    .border(1.dp, AuralisColors.GlassBorderSubtle, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LibraryCategory.entries.forEach { category ->
                    val selected = category == selectedCategory
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) AuralisColors.SurfaceElevated else Color.Transparent
                            )
                            .border(
                                width = if (selected) 1.dp else 0.dp,
                                color = if (selected) Color(0x4030D5FF) else Color.Transparent,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .selectable(
                                selected = selected,
                                onClick = { onSelectCategory(category) },
                                role = Role.Tab
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) AuralisColors.TextPrimary else AuralisColors.TextMuted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        item {
            val (emptyTitle, emptyMessage, icon) = libraryEmptyCopy(selectedCategory)
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                contentPadding = 28.dp
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(AuralisColors.CyanMuted)
                            .border(1.dp, Color(0x3030D5FF), RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = AuralisColors.Cyan,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = emptyTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = AuralisColors.TextPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = emptyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AuralisColors.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "0 items indexed",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = AuralisColors.TextMuted
                    )
                }
            }
        }

        item {
            AuralisGlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                borderColor = AuralisColors.GlassBorderSubtle,
                contentPadding = 16.dp
            ) {
                Text(
                    text = "Media scanning status",
                    style = MaterialTheme.typography.titleSmall,
                    color = AuralisColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Storage permissions and MediaStore indexing are not yet integrated in this initial UI milestone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AuralisColors.TextMuted
                )
            }
        }
    }
}

private fun libraryEmptyCopy(category: LibraryCategory): Triple<String, String, ImageVector> =
    when (category) {
        LibraryCategory.Songs -> Triple(
            "No songs in your library",
            "When local audio folders are indexed, every track will be listed here for playback.",
            AuralisIcons.MusicNote
        )
        LibraryCategory.Albums -> Triple(
            "No albums available",
            "Albums grouped by embedded metadata and cover art will appear once music is added.",
            AuralisIcons.Album
        )
        LibraryCategory.Artists -> Triple(
            "No artists found",
            "Browse tracks by performer and composer once your library has indexed music files.",
            AuralisIcons.Artist
        )
        LibraryCategory.Playlists -> Triple(
            "No playlists created",
            "Custom playlists and smart listening queues will be organized here.",
            AuralisIcons.Playlist
        )
    }
