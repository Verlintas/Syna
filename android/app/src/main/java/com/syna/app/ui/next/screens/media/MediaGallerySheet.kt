package com.syna.app.ui.next.screens.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassLinearProgress
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassTabs
import com.syna.app.ui.next.media.rememberAttachmentImage
import com.syna.app.ui.next.screens.chat.PhotoArtwork
import com.syna.app.ui.next.screens.chat.mimeLabel
import com.syna.app.ui.next.state.chat.MediaGalleryUiState
import com.syna.app.ui.next.state.chat.MediaItemUi
import com.syna.app.ui.next.state.chat.formatDuration
import com.syna.app.ui.next.state.chat.formatFileSize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * The gallery sheet reached from conversation details.
 *
 * Photos are presented as a wrapping grid so the sheet never nests a lazy grid
 * inside its own scroll. Files use the same list row as settings; an attachment
 * is an attachment regardless of which screen opens it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaGallerySheet(
    visible: Boolean,
    state: MediaGalleryUiState,
    onDismiss: () -> Unit,
    onSelect: (MediaItemUi) -> Unit,
) {
    if (!visible) return
    var tab by remember(state.title) { mutableIntStateOf(state.selectedTab.coerceIn(0, 1)) }
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    GlassSheet(
        visible = true,
        onDismissRequest = onDismiss,
        title = state.title,
        description = when {
            state.loading -> "Loading shared media"
            state.error != null -> "Some media could not be loaded"
            state.isEmpty -> "Nothing has been shared here yet"
            else -> "${state.photos.size} photos and videos · ${state.files.size} files"
        },
    ) {
        if (state.error != null) {
            GlassBadge(
                text = state.error,
                tone = GlassBadgeTone.WARNING,
                modifier = Modifier.padding(bottom = spacing.sm),
            )
        }
        GlassTabs(
            tabs = listOf("Photos", "Files"),
            selectedIndex = tab,
            onSelect = { tab = it },
        )
        when {
            state.loading -> {
                GlassLinearProgress(
                    progress = null,
                    modifier = Modifier.padding(top = spacing.lg),
                    contentDescription = "Loading shared media",
                )
            }

            state.isEmpty -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = spacing.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                        contentDescription = null,
                        tint = colors.inkTertiary,
                        modifier = Modifier.size(LocalSynaSizes.current.iconLg),
                    )
                    Text(
                        text = "No shared media yet",
                        style = type.title,
                        color = colors.ink,
                        modifier = Modifier.padding(top = spacing.sm),
                    )
                    Text(
                        text = "Photos and files stay encrypted until you open them.",
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }

            tab == 0 -> {
                if (state.photos.isEmpty()) {
                    Text(
                        text = "No photos or videos in this conversation.",
                        style = type.body,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(vertical = spacing.lg),
                    )
                } else {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = spacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        maxItemsInEachRow = 3,
                    ) {
                        state.photos.forEach { item ->
                            PhotoTile(item = item, onClick = { onSelect(item) })
                        }
                    }
                }
            }

            else -> {
                if (state.files.isEmpty()) {
                    Text(
                        text = "No files in this conversation.",
                        style = type.body,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(vertical = spacing.lg),
                    )
                } else {
                    Column(modifier = Modifier.padding(top = spacing.xs)) {
                        state.files.forEach { item ->
                            GlassListRow(
                                title = item.title,
                                subtitle = "${formatFileSize(item.bytes)} · " +
                                    "${mimeLabel(item.mime)} · ${item.senderName}",
                                onClick = { onSelect(item) },
                                leading = {
                                    Box(
                                        modifier = Modifier
                                            .size(LocalSynaSizes.current.listIconDisc)
                                            .clip(RoundedCornerShape(radii.sm))
                                            .background(colors.accentSoft),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(LocalSynaSizes.current.listIcon),
                                        )
                                    }
                                },
                                trailing = {
                                    GlassBadge(
                                        text = "File",
                                        tone = GlassBadgeTone.NEUTRAL,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoTile(
    item: MediaItemUi,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(modifier = Modifier.width(100.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(radii.sm))
                .clickable(role = Role.Button, onClick = onClick),
        ) {
            val bitmap = rememberAttachmentImage(
                item.blobId,
                item.serverId,
                maxPx = 640,
            )
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = item.title,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                )
            } else {
                PhotoArtwork(
                    seed = item.seed,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                )
            }
            if (item.isVideo) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(sizes.avatarSm)
                        .clip(RoundedCornerShape(sizes.avatarSm))
                        .background(colors.scrim.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Video",
                        tint = colors.ink,
                        modifier = Modifier.size(sizes.iconSm),
                    )
                }
            }
            item.durationMs?.let { duration ->
                Text(
                    text = formatDuration(duration),
                    style = type.micro,
                    color = colors.ink,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.scrim.copy(alpha = 0.55f))
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                )
            }
        }
        Text(
            text = item.title,
            style = type.micro,
            color = colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
