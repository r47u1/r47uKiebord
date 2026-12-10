package com.codepotro.borno.feature.ime.ui.clipboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codepotro.borno.feature.ime.clipboard.ClipboardEntry
import com.codepotro.borno.feature.ime.clipboard.ScreenshotItem
import com.codepotro.borno.feature.ime.clipboard.ScreenshotPermissionState
import java.io.File
import com.codepotro.borno.theme.KiebordTheme
import com.codepotro.borno.theme.ThemeColorUtils

private enum class ClipboardFilter {
    ALL,
    PINNED
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipboardPanelView(
    clips: List<ClipboardEntry>,
    onClipClick: (ClipboardEntry) -> Unit,
    onTogglePin: (ClipboardEntry) -> Unit,
    onDeleteClip: (ClipboardEntry) -> Unit,
    onClearAll: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
    height: Dp,
    modifier: Modifier = Modifier,
    onSyncRequest: (() -> Unit)? = null,
    // Image clips / recent screenshots. All optional so existing callers and
    // previews keep working; the keyboard wires them in KeyboardRootView.
    imageFileForEntry: (ClipboardEntry) -> File? = { null },
    onShareClip: (ClipboardEntry) -> Unit = {},
    editorAcceptsImages: Boolean? = null,
    screenshotsEnabled: Boolean = false,
    screenshots: List<ScreenshotItem> = emptyList(),
    screenshotPermissionState: ScreenshotPermissionState = ScreenshotPermissionState.DENIED,
    onScreenshotClick: (ScreenshotItem) -> Unit = {},
    onPinScreenshot: (ScreenshotItem) -> Unit = {},
    onShareScreenshot: (ScreenshotItem) -> Unit = {}
) {
    LaunchedEffect(Unit) {
        onSyncRequest?.invoke()
    }

    val colorScheme = KiebordTheme.colorScheme
    var currentFilter by remember { mutableStateOf(ClipboardFilter.ALL) }
    var previewEntry by remember { mutableStateOf<ClipboardEntry?>(null) }
    var previewScreenshot by remember { mutableStateOf<ScreenshotItem?>(null) }

    val screenshotsSectionVisible = currentFilter == ClipboardFilter.ALL && screenshotsEnabled
    val hasScreenshotsContent = screenshotsSectionVisible &&
        (screenshots.isNotEmpty() || screenshotPermissionState != ScreenshotPermissionState.GRANTED)

    val pinnedClips = clips.filter { it.isPinned }
    val recentClips = clips.filter { !it.isPinned }

    val hasBackdrop = colorScheme.themeSpec?.background?.image != null || colorScheme.themeSpec?.background?.gradient != null
    val panelBg = if (hasBackdrop) Color.Transparent else colorScheme.containerBackground

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(panelBg)
    ) {
        val isCompact = maxWidth < 310.dp
        val isVeryCompact = maxWidth < 260.dp
        val outerHorizontalPadding = if (isCompact) 6.dp else 8.dp
        val headerBackSize = if (isCompact) 30.dp else 34.dp
        val headerEditSize = if (isCompact) 32.dp else 36.dp
        val headerTitleSize = if (isVeryCompact) 13.sp else if (isCompact) 14.sp else 16.sp
        val pillHorizontalPadding = if (isVeryCompact) 6.dp else if (isCompact) 7.dp else 10.dp
        val pillFontSize = if (isCompact) 11.sp else 12.sp
        val gridSpacing = if (isCompact) 6.dp else 8.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = outerHorizontalPadding)
                .padding(bottom = 4.dp)
        ) {
            // 1. Header: Back button | "Clipboard" | Pin/Recent toggle group btn | Edit btn
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Back button
                Box(
                    modifier = Modifier
                        .size(headerBackSize)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = colorScheme.keyForeground,
                        modifier = Modifier.size(if (isCompact) 18.dp else 20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(if (isCompact) 6.dp else 10.dp))

                Text(
                    text = "Clipboard",
                    color = colorScheme.keyForeground,
                    fontSize = headerTitleSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(if (isCompact) 4.dp else 8.dp))

                val activeSegmentFg = if (ThemeColorUtils.isColorDark(colorScheme.accentColor)) Color.White else colorScheme.actionKeyForeground

                // Pin / Recent toggle group button (fully rounded pill)
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(CircleShape)
                        .background(colorScheme.keyBackground)
                        .border(BorderStroke(1.dp, colorScheme.keyForeground.copy(alpha = 0.15f)), CircleShape)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // All segment
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (currentFilter == ClipboardFilter.ALL) colorScheme.accentColor else Color.Transparent
                            )
                            .clickable { currentFilter = ClipboardFilter.ALL }
                            .padding(horizontal = pillHorizontalPadding, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "All",
                            fontSize = pillFontSize,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            color = if (currentFilter == ClipboardFilter.ALL) activeSegmentFg else colorScheme.keyForeground.copy(alpha = 0.75f)
                        )
                    }

                    // Pinned segment
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (currentFilter == ClipboardFilter.PINNED) colorScheme.accentColor else Color.Transparent
                            )
                            .clickable { currentFilter = ClipboardFilter.PINNED }
                            .padding(horizontal = pillHorizontalPadding, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            if (!isVeryCompact) {
                                Icon(
                                    imageVector = Icons.Outlined.PushPin,
                                    contentDescription = null,
                                    tint = if (currentFilter == ClipboardFilter.PINNED) activeSegmentFg else colorScheme.keyForeground.copy(alpha = 0.75f),
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = "Pinned",
                                fontSize = pillFontSize,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                color = if (currentFilter == ClipboardFilter.PINNED) activeSegmentFg else colorScheme.keyForeground.copy(alpha = 0.75f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(if (isCompact) 4.dp else 8.dp))

                // Edit button (launches settings view)
                Box(
                    modifier = Modifier
                        .size(headerEditSize)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF))
                        .clickable(onClick = onOpenSettings),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Clipboard settings",
                        tint = colorScheme.keyForeground,
                        modifier = Modifier.size(if (isCompact) 16.dp else 18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // 2. Main Content: 2-column Staggered Grid (Recent above Pinned)
            if (clips.isEmpty() && !hasScreenshotsContent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Copied text and images will appear here",
                        color = colorScheme.keyForeground.copy(alpha = 0.5f),
                        fontSize = 14.sp
                    )
                }
            } else if (currentFilter == ClipboardFilter.PINNED && pinnedClips.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No pinned clips yet",
                        color = colorScheme.keyForeground.copy(alpha = 0.5f),
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                    verticalItemSpacing = gridSpacing,
                    contentPadding = PaddingValues(bottom = 8.dp, top = 2.dp)
                ) {
                    // Recent section FIRST (above)
                    if (currentFilter == ClipboardFilter.ALL && recentClips.isNotEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine) {
                            Text(
                                text = "Recent",
                                color = colorScheme.keyForeground.copy(alpha = 0.6f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 2.dp)
                            )
                        }
                        items(recentClips, key = { it.id }) { entry ->
                            ClipboardCard(
                                entry = entry,
                                onClick = { onClipClick(entry) },
                                onLongClick = { previewEntry = entry },
                                onTogglePin = { onTogglePin(entry) },
                                isCompact = isCompact,
                                imageFile = imageFileForEntry(entry),
                                editorAcceptsImages = editorAcceptsImages
                            )
                        }
                    }

                    // Recent screenshots (referenced from MediaStore, not copied)
                    if (hasScreenshotsContent) {
                        item(span = StaggeredGridItemSpan.FullLine) {
                            Text(
                                text = "Recent screenshots",
                                color = colorScheme.keyForeground.copy(alpha = 0.6f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
                            )
                        }
                        if (screenshotPermissionState == ScreenshotPermissionState.DENIED) {
                            item(span = StaggeredGridItemSpan.FullLine) {
                                EnableScreenshotsCard(
                                    onOpenSettings = onOpenSettings,
                                    isCompact = isCompact
                                )
                            }
                        } else {
                            if (screenshotPermissionState == ScreenshotPermissionState.PARTIAL) {
                                item(span = StaggeredGridItemSpan.FullLine) {
                                    Text(
                                        text = "Showing selected photos only — manage access in Clipboard settings",
                                        color = colorScheme.keyForeground.copy(alpha = 0.55f),
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)
                                    )
                                }
                            }
                            items(screenshots, key = { "screenshot-${it.mediaStoreId}" }) { screenshot ->
                                ScreenshotCard(
                                    screenshot = screenshot,
                                    onClick = { onScreenshotClick(screenshot) },
                                    onLongClick = { previewScreenshot = screenshot },
                                    onPin = { onPinScreenshot(screenshot) },
                                    isCompact = isCompact,
                                    editorAcceptsImages = editorAcceptsImages
                                )
                            }
                        }
                    }

                    // Pinned section SECOND (below)
                    if (pinnedClips.isNotEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine) {
                            Text(
                                text = "Pinned",
                                color = colorScheme.accentColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
                            )
                        }
                        items(pinnedClips, key = { it.id }) { entry ->
                            ClipboardCard(
                                entry = entry,
                                onClick = { onClipClick(entry) },
                                onLongClick = { previewEntry = entry },
                                onTogglePin = { onTogglePin(entry) },
                                isCompact = isCompact,
                                imageFile = imageFileForEntry(entry),
                                editorAcceptsImages = editorAcceptsImages
                            )
                        }
                    }
                }
            }
        }

        // 3. Long-Press Preview & Vertical Action Window (Overlay)
        if (previewEntry != null) {
            val entry = previewEntry!!
            ClipboardPreviewOverlay(
                isCompact = isCompact,
                maxHeight = maxHeight,
                onDismiss = { previewEntry = null },
                actions = buildList {
                    add(
                        PreviewAction(Icons.Outlined.ContentPaste, "Paste") {
                            onClipClick(entry)
                            previewEntry = null
                        }
                    )
                    if (entry.isImage) {
                        add(
                            PreviewAction(Icons.Outlined.Share, "Share") {
                                onShareClip(entry)
                                previewEntry = null
                            }
                        )
                    }
                    add(
                        PreviewAction(
                            icon = if (entry.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            label = if (entry.isPinned) "Unpin" else "Pin",
                            accentIcon = entry.isPinned
                        ) {
                            onTogglePin(entry)
                            previewEntry = entry.copy(isPinned = !entry.isPinned)
                        }
                    )
                    add(
                        PreviewAction(Icons.Outlined.Delete, "Delete") {
                            onDeleteClip(entry)
                            previewEntry = null
                        }
                    )
                }
            ) {
                if (entry.isImage) {
                    val thumbnail by rememberFileThumbnail(imageFileForEntry(entry), targetPx = 720)
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colorScheme.containerBackground),
                            contentAlignment = Alignment.Center
                        ) {
                            val bitmap = thumbnail
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = "Clipboard image preview",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = colorScheme.keyForeground.copy(alpha = 0.5f),
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = imageMetaLabel(
                                mimeType = entry.mimeType,
                                width = entry.width,
                                height = entry.height,
                                sizeBytes = entry.sizeBytes
                            ),
                            color = colorScheme.keyForeground.copy(alpha = 0.65f),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (editorAcceptsImages == false) {
                            Text(
                                text = "This app can't paste images — Paste copies it instead",
                                color = colorScheme.accentColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = entry.text,
                            color = colorScheme.keyForeground,
                            fontSize = 14.sp,
                            lineHeight = 19.sp
                        )

                        if (entry.isOtp) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "OTP Code",
                                color = colorScheme.accentColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        if (previewScreenshot != null) {
            val screenshot = previewScreenshot!!
            ClipboardPreviewOverlay(
                isCompact = isCompact,
                maxHeight = maxHeight,
                onDismiss = { previewScreenshot = null },
                actions = listOf(
                    PreviewAction(Icons.Outlined.ContentPaste, "Paste") {
                        onScreenshotClick(screenshot)
                        previewScreenshot = null
                    },
                    PreviewAction(Icons.Outlined.Share, "Share") {
                        onShareScreenshot(screenshot)
                        previewScreenshot = null
                    },
                    PreviewAction(Icons.Outlined.PushPin, "Pin") {
                        onPinScreenshot(screenshot)
                        previewScreenshot = null
                    }
                )
            ) {
                val thumbnail by rememberUriThumbnail(screenshot.uri, targetPx = 720)
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colorScheme.containerBackground),
                        contentAlignment = Alignment.Center
                    ) {
                        val bitmap = thumbnail
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = "Screenshot preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = null,
                                tint = colorScheme.keyForeground.copy(alpha = 0.5f),
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Screenshot · " + imageMetaLabel(
                            mimeType = screenshot.mimeType,
                            width = screenshot.width,
                            height = screenshot.height,
                            sizeBytes = screenshot.sizeBytes
                        ),
                        color = colorScheme.keyForeground.copy(alpha = 0.65f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (editorAcceptsImages == false) {
                        Text(
                            text = "This app can't paste images — Paste copies it instead",
                            color = colorScheme.accentColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

private data class PreviewAction(
    val icon: ImageVector,
    val label: String,
    val accentIcon: Boolean = false,
    val onClick: () -> Unit
)

@Composable
private fun ClipboardPreviewOverlay(
    isCompact: Boolean,
    maxHeight: Dp,
    onDismiss: () -> Unit,
    actions: List<PreviewAction>,
    content: @Composable () -> Unit
) {
    val colorScheme = KiebordTheme.colorScheme
    val overlayPadding = if (isCompact) 8.dp else 12.dp
    val previewHeight = minOf(200.dp, (maxHeight - overlayPadding * 2).coerceAtLeast(120.dp))
    val actionColWidth = if (isCompact) 92.dp else 116.dp
    val actionFontSize = if (isCompact) 12.sp else 13.sp
    val actionIconSize = if (isCompact) 15.dp else 17.dp
    val actionContentPadding = PaddingValues(horizontal = if (isCompact) 4.dp else 8.dp, vertical = 0.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.containerBackground.copy(alpha = 0.88f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                onDismiss()
            }
            .padding(overlayPadding),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(previewHeight)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}, // Prevent dismiss when tapping dialog itself
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Column: Full clip preview card
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(18.dp))
                    .background(colorScheme.keyBackground)
                    .border(BorderStroke(1.dp, Color(0x26FFFFFF)), RoundedCornerShape(18.dp))
                    .padding(if (isCompact) 10.dp else 12.dp)
            ) {
                content()
            }

            // Right Column: action buttons stacked vertically
            Column(
                modifier = Modifier
                    .width(actionColWidth)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                actions.forEachIndexed { index, action ->
                    val shape = when {
                        actions.size == 1 -> RoundedCornerShape(20.dp)
                        index == 0 -> RoundedCornerShape(
                            topStart = 20.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 6.dp
                        )
                        index == actions.lastIndex -> RoundedCornerShape(
                            topStart = 6.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp
                        )
                        else -> RoundedCornerShape(6.dp)
                    }
                    Button(
                        onClick = action.onClick,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.keyBackground,
                            contentColor = colorScheme.keyForeground
                        ),
                        border = BorderStroke(1.dp, Color(0x26FFFFFF)),
                        contentPadding = actionContentPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = action.icon,
                                contentDescription = null,
                                tint = if (action.accentIcon) {
                                    colorScheme.accentColor
                                } else {
                                    colorScheme.keyForeground
                                },
                                modifier = Modifier.size(actionIconSize)
                            )
                            Spacer(modifier = Modifier.width(if (isCompact) 4.dp else 6.dp))
                            Text(
                                text = action.label,
                                fontSize = actionFontSize,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                color = colorScheme.keyForeground
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun imageMetaLabel(mimeType: String?, width: Int, height: Int, sizeBytes: Long): String {
    val typeLabel = when (mimeType?.lowercase()) {
        "image/png" -> "PNG"
        "image/jpeg" -> "JPEG"
        "image/gif" -> "GIF"
        "image/webp" -> "WebP"
        "image/heic" -> "HEIC"
        "image/heif" -> "HEIF"
        "image/avif" -> "AVIF"
        else -> "Image"
    }
    val parts = mutableListOf(typeLabel)
    if (width > 0 && height > 0) parts.add("${width}×${height}")
    if (sizeBytes > 0L) {
        parts.add(
            if (sizeBytes >= 1024L * 1024L) {
                String.format("%.1f MB", sizeBytes / (1024.0 * 1024.0))
            } else {
                "${(sizeBytes / 1024L).coerceAtLeast(1L)} KB"
            }
        )
    }
    return parts.joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipboardCard(
    entry: ClipboardEntry,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onTogglePin: () -> Unit,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
    imageFile: File? = null,
    editorAcceptsImages: Boolean? = null
) {
    val colorScheme = KiebordTheme.colorScheme

    if (entry.isImage) {
        ClipboardImageCard(
            entry = entry,
            imageFile = imageFile,
            onClick = onClick,
            onLongClick = onLongClick,
            onTogglePin = onTogglePin,
            isCompact = isCompact,
            editorAcceptsImages = editorAcceptsImages,
            modifier = modifier
        )
        return
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 54.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colorScheme.keyBackground)
            .border(BorderStroke(1.dp, Color(0x18FFFFFF)), RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = if (isCompact) 8.dp else 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        // Vertically centered clip text with padding on the right for the pin icon
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 24.dp, top = if (entry.isOtp) 14.dp else 0.dp)
                .align(Alignment.CenterStart),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = entry.text,
                color = colorScheme.keyForeground,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (entry.isOtp) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .clip(CircleShape)
                    .background(colorScheme.accentColor.copy(alpha = 0.18f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "OTP",
                    color = colorScheme.accentColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(24.dp)
                .clickable { onTogglePin() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (entry.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = if (entry.isPinned) "Unpin" else "Pin",
                tint = if (entry.isPinned) colorScheme.accentColor else colorScheme.keyForeground.copy(alpha = 0.4f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipboardImageCard(
    entry: ClipboardEntry,
    imageFile: File?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onTogglePin: () -> Unit,
    isCompact: Boolean = false,
    editorAcceptsImages: Boolean? = null,
    modifier: Modifier = Modifier
) {
    val colorScheme = KiebordTheme.colorScheme
    val thumbnail by rememberFileThumbnail(imageFile, targetPx = 360)
    val cannotPaste = editorAcceptsImages == false

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colorScheme.keyBackground)
            .border(BorderStroke(1.dp, Color(0x18FFFFFF)), RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .alpha(if (cannotPaste) 0.55f else 1f)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompact) 92.dp else 110.dp)
                    .background(colorScheme.containerBackground),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = thumbnail
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "Clipboard image",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = colorScheme.keyForeground.copy(alpha = 0.5f),
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Text(
                text = if (cannotPaste) {
                    "Image · can't paste here"
                } else {
                    imageMetaLabel(
                        mimeType = entry.mimeType,
                        width = entry.width,
                        height = entry.height,
                        sizeBytes = entry.sizeBytes
                    )
                },
                color = colorScheme.keyForeground.copy(alpha = 0.75f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(colorScheme.containerBackground.copy(alpha = 0.65f))
                .clickable { onTogglePin() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (entry.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = if (entry.isPinned) "Unpin" else "Pin",
                tint = if (entry.isPinned) colorScheme.accentColor else colorScheme.keyForeground.copy(alpha = 0.8f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScreenshotCard(
    screenshot: ScreenshotItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPin: () -> Unit,
    isCompact: Boolean = false,
    editorAcceptsImages: Boolean? = null,
    modifier: Modifier = Modifier
) {
    val colorScheme = KiebordTheme.colorScheme
    val thumbnail by rememberUriThumbnail(screenshot.uri, targetPx = 360)
    val cannotPaste = editorAcceptsImages == false

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colorScheme.keyBackground)
            .border(BorderStroke(1.dp, Color(0x18FFFFFF)), RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .alpha(if (cannotPaste) 0.55f else 1f)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompact) 92.dp else 110.dp)
                    .background(colorScheme.containerBackground),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = thumbnail
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "Screenshot",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = colorScheme.keyForeground.copy(alpha = 0.5f),
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Text(
                text = if (cannotPaste) {
                    "Screenshot · can't paste here"
                } else {
                    "Screenshot · " + imageMetaLabel(
                        mimeType = screenshot.mimeType,
                        width = screenshot.width,
                        height = screenshot.height,
                        sizeBytes = screenshot.sizeBytes
                    )
                },
                color = colorScheme.keyForeground.copy(alpha = 0.75f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(colorScheme.containerBackground.copy(alpha = 0.65f))
                .clickable { onPin() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.PushPin,
                contentDescription = "Pin screenshot to clipboard",
                tint = colorScheme.keyForeground.copy(alpha = 0.8f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun EnableScreenshotsCard(
    onOpenSettings: () -> Unit,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colorScheme = KiebordTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colorScheme.keyBackground)
            .border(BorderStroke(1.dp, Color(0x18FFFFFF)), RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenSettings)
            .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Image,
            contentDescription = null,
            tint = colorScheme.accentColor,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Show recent screenshots",
                color = colorScheme.keyForeground,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Allow photo access in Clipboard settings",
                color = colorScheme.keyForeground.copy(alpha = 0.65f),
                fontSize = 11.5.sp
            )
        }
        Text(
            text = "Open settings",
            color = colorScheme.accentColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
