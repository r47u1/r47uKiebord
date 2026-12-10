package com.codepotro.borno.feature.ime.ui.gif

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.widget.ImageView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.codepotro.borno.feature.ime.gif.GifCommitHelper
import com.codepotro.borno.feature.ime.gif.GifException
import com.codepotro.borno.feature.ime.gif.GifImageLoader
import com.codepotro.borno.feature.ime.gif.GifItem
import com.codepotro.borno.feature.ime.gif.GifProviderType
import com.codepotro.borno.feature.ime.gif.GifSettingsStore
import com.codepotro.borno.feature.ime.gif.HttpUrlConnectionGifTransport
import com.codepotro.borno.theme.KeyboardColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private const val PAGE_SIZE = 24

private sealed interface GifPanelState {
    data object KeyNeeded : GifPanelState
    data object Loading : GifPanelState
    data class Error(val message: String) : GifPanelState
    data class Loaded(val items: List<GifItem>, val nextOffset: Int?) : GifPanelState
}

/**
 * GIF search card shown above the toolbar while the keys stay visible,
 * mirroring EmojiSearchCardView: the host (KeyboardRootView) intercepts
 * key taps into [query] while this panel is open, so typing searches.
 * Empty query shows trending. Tap a GIF to send it into the current app
 * (commitContent image/gif); long-press copies it instead.
 */
@Composable
fun GifPanelView(
    query: String,
    onQueryChange: (String) -> Unit,
    /** Incremented by the host when the ACTION/enter key is pressed: search now. */
    searchNonce: Int,
    onClose: () -> Unit,
    /** Commits a downloaded GIF file into the editor; false = unsupported there. */
    onCommitGif: (File) -> Boolean,
    colorScheme: KeyboardColorScheme,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { GifSettingsStore(context) }

    var providerType by remember { mutableStateOf(store.providerType) }
    var hasKey by remember { mutableStateOf(store.hasApiKey(providerType)) }
    var state by remember { mutableStateOf<GifPanelState>(GifPanelState.Loading) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var sendingId by remember { mutableStateOf<String?>(null) }
    var lastDownloaded by remember { mutableStateOf<File?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }

    fun refreshKeyState() {
        hasKey = store.hasApiKey(providerType)
    }

    // Debounced search / trending. Keystrokes cancel the previous load.
    LaunchedEffect(query, providerType, hasKey, searchNonce, reloadTick) {
        statusMessage = null
        if (!hasKey) {
            state = GifPanelState.KeyNeeded
            return@LaunchedEffect
        }
        val provider = store.activeProvider()
        if (provider == null) {
            state = GifPanelState.KeyNeeded
            return@LaunchedEffect
        }
        if (query.isNotBlank()) delay(500)
        state = GifPanelState.Loading
        try {
            val page = if (query.isBlank()) {
                provider.trending(PAGE_SIZE, 0)
            } else {
                provider.search(query, PAGE_SIZE, 0)
            }
            state = GifPanelState.Loaded(page.items, page.nextOffset)
        } catch (e: GifException.MissingKey) {
            state = GifPanelState.KeyNeeded
        } catch (e: GifException) {
            state = GifPanelState.Error(e.message ?: "GIF search failed")
        } catch (e: Exception) {
            state = GifPanelState.Error(e.message ?: "GIF search failed")
        }
    }

    fun loadMore() {
        val current = state as? GifPanelState.Loaded ?: return
        val nextOffset = current.nextOffset ?: return
        if (loadingMore) return
        val provider = store.activeProvider() ?: return
        loadingMore = true
        scope.launch {
            try {
                val page = if (query.isBlank()) {
                    provider.trending(PAGE_SIZE, nextOffset)
                } else {
                    provider.search(query, PAGE_SIZE, nextOffset)
                }
                val latest = state as? GifPanelState.Loaded
                if (latest != null) {
                    state = GifPanelState.Loaded(
                        items = (latest.items + page.items).distinctBy { it.id },
                        nextOffset = page.nextOffset
                    )
                }
            } catch (e: Exception) {
                statusMessage = e.message ?: "Could not load more GIFs"
            } finally {
                loadingMore = false
            }
        }
    }

    fun pingAnalytics(item: GifItem) {
        val url = item.analyticsSentUrl ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { HttpUrlConnectionGifTransport.get(url, providerType) }
        }
    }

    fun send(item: GifItem, copyOnly: Boolean) {
        if (sendingId != null) return
        sendingId = item.id
        statusMessage = null
        scope.launch {
            try {
                val file = GifCommitHelper.downloadToCache(context, item)
                if (file == null) {
                    statusMessage = "Could not download that GIF. Check your connection."
                    return@launch
                }
                lastDownloaded = file
                when {
                    copyOnly -> {
                        val copied = GifCommitHelper.copyToClipboard(context, file, item.title)
                        statusMessage = if (copied) "GIF copied — paste it anywhere" else "Copy failed"
                        if (copied) pingAnalytics(item)
                    }
                    onCommitGif(file) -> {
                        statusMessage = "GIF sent"
                        pingAnalytics(item)
                    }
                    else -> {
                        val copied = GifCommitHelper.copyToClipboard(context, file, item.title)
                        statusMessage = if (copied) {
                            "This app doesn't accept GIFs directly — copied, long-press to paste, or tap Share"
                        } else {
                            "This app doesn't accept GIFs directly — tap Share"
                        }
                        if (copied) pingAnalytics(item)
                    }
                }
            } finally {
                sendingId = null
            }
        }
    }

    val cardBg = if (colorScheme.moreKeysBackground != Color.Unspecified &&
        colorScheme.moreKeysBackground != colorScheme.containerBackground
    ) {
        colorScheme.moreKeysBackground
    } else if (colorScheme.actionKeyBackground != Color.Unspecified &&
        colorScheme.actionKeyBackground != colorScheme.containerBackground
    ) {
        colorScheme.actionKeyBackground
    } else {
        colorScheme.keyBackground.copy(alpha = 0.85f)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = cardBg,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        border = if (colorScheme.keyBorder.alpha > 0.05f) {
            BorderStroke(1.dp, colorScheme.keyBorder.copy(alpha = 0.35f))
        } else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
        ) {
            // Search row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back to keyboard",
                        tint = colorScheme.keyForeground,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .background(colorScheme.keyBackground)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = colorScheme.keyForeground.copy(alpha = 0.5f),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = query.ifEmpty { providerType.searchPlaceholder },
                            color = if (query.isEmpty()) {
                                colorScheme.keyForeground.copy(alpha = 0.45f)
                            } else {
                                colorScheme.keyForeground
                            },
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (query.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Clear search",
                                tint = colorScheme.keyForeground.copy(alpha = 0.6f),
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { onQueryChange("") }
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { openGifSettings(context) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "GIF settings",
                        tint = colorScheme.keyForeground,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Body
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(158.dp)
            ) {
                when (val current = state) {
                    is GifPanelState.KeyNeeded -> KeyNeededContent(
                        providerType = providerType,
                        colorScheme = colorScheme,
                        onPasteKey = {
                            val pasted = readClipboardText(context)
                            if (pasted.isNullOrBlank()) {
                                statusMessage = "Clipboard is empty — copy your API key first"
                            } else {
                                store.setApiKey(providerType, pasted)
                                refreshKeyState()
                                statusMessage = "${providerType.displayName} key saved"
                            }
                        },
                        onOpenSettings = { openGifSettings(context) }
                    )
                    is GifPanelState.Loading -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = colorScheme.accentColor,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    is GifPanelState.Error -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = current.message,
                            color = colorScheme.keyForeground.copy(alpha = 0.75f),
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Retry",
                            color = colorScheme.accentColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { reloadTick++ }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                    is GifPanelState.Loaded -> {
                        if (current.items.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (query.isBlank()) {
                                        "No trending GIFs right now"
                                    } else {
                                        "No GIFs found for \"$query\""
                                    },
                                    color = colorScheme.keyForeground.copy(alpha = 0.55f),
                                    fontSize = 13.sp
                                )
                            }
                        } else {
                            LazyHorizontalGrid(
                                rows = GridCells.Fixed(2),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(current.items, key = { it.id }) { item ->
                                    GifThumbnail(
                                        item = item,
                                        isSending = sendingId == item.id,
                                        colorScheme = colorScheme,
                                        onClick = { send(item, copyOnly = false) },
                                        onLongClick = { send(item, copyOnly = true) }
                                    )
                                }
                                if (current.nextOffset != null) {
                                    item(key = "load_more") {
                                        Box(
                                            modifier = Modifier
                                                .width(72.dp)
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(colorScheme.keyBackground.copy(alpha = 0.6f))
                                                .clickable { loadMore() },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (loadingMore) {
                                                CircularProgressIndicator(
                                                    color = colorScheme.accentColor,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            } else {
                                                Text(
                                                    text = "More",
                                                    color = colorScheme.keyForeground,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Footer: provider switch + attribution + status/share
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GifProviderType.entries.forEach { type ->
                    val selected = type == providerType
                    Text(
                        text = type.displayName,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) {
                            colorScheme.accentColor
                        } else {
                            colorScheme.keyForeground.copy(alpha = 0.55f)
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) colorScheme.keyBackground
                                else Color.Transparent
                            )
                            .clickable {
                                if (type != providerType) {
                                    providerType = type
                                    store.providerType = type
                                    hasKey = store.hasApiKey(type)
                                    state = GifPanelState.Loading
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = providerType.attribution,
                    fontSize = 11.sp,
                    color = colorScheme.keyForeground.copy(alpha = 0.55f),
                    maxLines = 1
                )
                Spacer(modifier = Modifier.weight(1f))
                val status = statusMessage
                if (status != null) {
                    Text(
                        text = status,
                        fontSize = 11.sp,
                        color = colorScheme.keyForeground.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val file = lastDownloaded
                    if (file != null) {
                        Text(
                            text = "Share",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.accentColor,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { GifCommitHelper.share(context, file) }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                } else {
                    Text(
                        text = "Tap to send · long-press to copy",
                        fontSize = 11.sp,
                        color = colorScheme.keyForeground.copy(alpha = 0.45f),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun KeyNeededContent(
    providerType: GifProviderType,
    colorScheme: KeyboardColorScheme,
    onPasteKey: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "A free ${providerType.displayName} API key is needed for GIF search",
            color = colorScheme.keyForeground,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Get one free at ${providerType.signupUrl.removePrefix("https://")} " +
                "then paste it here or add it in Settings → GIF Search. " +
                "The key stays on this device.",
            color = colorScheme.keyForeground.copy(alpha = 0.7f),
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(colorScheme.accentColor)
                    .clickable { onPasteKey() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentPaste,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Paste key",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = "Open GIF settings",
                color = colorScheme.accentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(colorScheme.keyBackground)
                    .clickable { onOpenSettings() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GifThumbnail(
    item: GifItem,
    isSending: Boolean,
    colorScheme: KeyboardColorScheme,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val bytes by produceState<ByteArray?>(initialValue = null, item.previewUrl) {
        value = GifImageLoader.loadPreviewBytes(item.previewUrl)
    }
    val drawable = remember(bytes) { bytes?.let { GifImageLoader.decodeDrawable(it) } }

    DisposableEffect(drawable) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (drawable as? AnimatedImageDrawable)?.start()
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                (drawable as? AnimatedImageDrawable)?.stop()
            }
        }
    }

    Box(
        modifier = Modifier
            .width(118.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(12.dp))
            .background(colorScheme.keyBackground.copy(alpha = 0.5f))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) {
        if (drawable != null) {
            AndroidView(
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        contentDescription = item.title
                    }
                },
                update = { view -> view.setImageDrawable(drawable) },
                modifier = Modifier.fillMaxSize()
            )
        }
        if (isSending) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
            }
        }
    }
}

private fun readClipboardText(context: Context): String? = try {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
} catch (_: Exception) {
    null
}

private fun openGifSettings(context: Context) {
    try {
        val activityClass = runCatching {
            Class.forName("${context.packageName}.MainActivity")
        }.getOrNull() ?: Class.forName("com.codepotro.borno.kiebord.MainActivity")
        val intent = Intent(context, activityClass).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("navigate_to", "gif")
        }
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}
