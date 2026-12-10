package com.codepotro.borno.feature.ime.ui.translate

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codepotro.borno.feature.ime.translate.TranslateCapture
import com.codepotro.borno.feature.ime.translate.TranslateCaptureKind
import com.codepotro.borno.feature.ime.translate.TranslateLanguages
import com.codepotro.borno.feature.ime.translate.TranslationConfig
import com.codepotro.borno.feature.ime.translate.TranslationException
import com.codepotro.borno.feature.ime.translate.createTranslationProvider
import com.codepotro.borno.feature.ime.translate.detectScriptLanguage
import com.codepotro.borno.theme.KeyboardColorScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class TranslatePickerSide { SOURCE, TARGET }

/**
 * Translate card shown above the keyboard (same slot as the emoji-search
 * card), so the keys stay visible: typing goes into [input] — or into the
 * language-picker search while the picker is open — via key interception in
 * KeyboardRootView, mirroring the emoji-search pattern.
 *
 * Text normally comes from the editor (selection, else text before the
 * cursor, captured by the service when the panel opens). Manual typing is
 * a fallback; note it receives raw key text, so phonetic (Borno) layouts
 * produce Latin letters here — fixed Bangla layouts and English work as-is.
 */
@Composable
fun TranslatePanelView(
    input: String,
    onInputChange: (String) -> Unit,
    capture: TranslateCapture,
    onRefreshCapture: () -> Unit,
    pickerSide: TranslatePickerSide?,
    pickerQuery: String,
    onPickerSideChange: (TranslatePickerSide?) -> Unit,
    initialSourceCode: String,
    initialTargetCode: String,
    onPairChange: (sourceCode: String, targetCode: String) -> Unit,
    config: TranslationConfig,
    autoTranslate: Boolean,
    translateRequestTick: Int,
    onInsert: (text: String, replaceOriginal: Boolean, capture: TranslateCapture) -> Boolean,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
    colorScheme: KeyboardColorScheme,
    modifier: Modifier = Modifier
) {
    val isLandscape = LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var sourceCode by remember(initialSourceCode) { mutableStateOf(initialSourceCode) }
    var targetCode by remember(initialTargetCode) { mutableStateOf(initialTargetCode) }
    var result by remember { mutableStateOf("") }
    var attribution by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var translateJob by remember { mutableStateOf<Job?>(null) }
    var lastSignature by remember { mutableStateOf("") }

    val blocked = capture.kind == TranslateCaptureKind.BLOCKED

    fun setPair(source: String, target: String) {
        sourceCode = source
        targetCode = target
        onPairChange(source, target)
    }

    // If the captured text is clearly in the current target language, flip
    // the pair once so e.g. selected Bangla with bn->en saved still works
    // after the user last translated en->bn. Only for editor captures.
    LaunchedEffect(capture) {
        if (capture.kind == TranslateCaptureKind.SELECTION ||
            capture.kind == TranslateCaptureKind.BEFORE_CURSOR
        ) {
            val detected = detectScriptLanguage(capture.text)
            if (detected != null && detected == targetCode && detected != sourceCode) {
                setPair(targetCode, sourceCode)
            }
        }
    }

    fun runTranslate() {
        val text = input.trim()
        if (blocked || text.isEmpty() || sourceCode == targetCode) return
        val signature = "$sourceCode|$targetCode|$text|${config.providerId}"
        translateJob?.cancel()
        isLoading = true
        error = null
        copied = false
        translateJob = scope.launch {
            try {
                val translated = createTranslationProvider(config)
                    .translate(text, sourceCode, targetCode)
                result = translated.text
                attribution = translated.attribution
                lastSignature = signature
            } catch (e: CancellationException) {
                throw e
            } catch (e: TranslationException) {
                error = e.message
                result = ""
            } catch (_: Exception) {
                error = "Translation failed. Check your connection and try again."
                result = ""
            } finally {
                isLoading = false
            }
        }
    }

    // Enter key while the panel is open (routed by KeyboardRootView).
    LaunchedEffect(translateRequestTick) {
        if (translateRequestTick > 0) runTranslate()
    }

    // Optional auto-translate. Off by default: MyMemory's free quota is
    // 5,000 chars/day anonymous, which typing-debounce would burn quickly.
    LaunchedEffect(input, sourceCode, targetCode, autoTranslate) {
        if (!autoTranslate || blocked) return@LaunchedEffect
        val text = input.trim()
        if (text.length < 2 || sourceCode == targetCode) return@LaunchedEffect
        if ("$sourceCode|$targetCode|$text|${config.providerId}" == lastSignature) return@LaunchedEffect
        delay(900)
        runTranslate()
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
    val fg = colorScheme.keyForeground
    val muted = fg.copy(alpha = 0.55f)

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
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            // Header: source / swap / target / settings / close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LanguageChip(
                    label = TranslateLanguages.byCode(sourceCode).englishName,
                    selected = pickerSide == TranslatePickerSide.SOURCE,
                    colorScheme = colorScheme,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onPickerSideChange(
                            if (pickerSide == TranslatePickerSide.SOURCE) null else TranslatePickerSide.SOURCE
                        )
                    }
                )
                IconButton(
                    onClick = { setPair(targetCode, sourceCode) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Outlined.SwapHoriz, contentDescription = "Swap languages", tint = fg, modifier = Modifier.size(20.dp))
                }
                LanguageChip(
                    label = TranslateLanguages.byCode(targetCode).englishName,
                    selected = pickerSide == TranslatePickerSide.TARGET,
                    colorScheme = colorScheme,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onPickerSideChange(
                            if (pickerSide == TranslatePickerSide.TARGET) null else TranslatePickerSide.TARGET
                        )
                    }
                )
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Outlined.Settings, contentDescription = "Translation settings", tint = muted, modifier = Modifier.size(19.dp))
                }
                IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close translate", tint = fg, modifier = Modifier.size(20.dp))
                }
            }

            if (pickerSide != null) {
                // Searchable language list; search text is typed on the keyboard below.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(colorScheme.keyBackground)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, tint = muted, modifier = Modifier.size(17.dp))
                    Text(
                        text = pickerQuery.ifEmpty { "Type to search languages" },
                        color = if (pickerQuery.isEmpty()) muted else fg,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(4.dp))
                val currentCode = if (pickerSide == TranslatePickerSide.SOURCE) sourceCode else targetCode
                LazyColumn(modifier = Modifier.fillMaxWidth().height(if (isLandscape) 110.dp else 168.dp)) {
                    items(TranslateLanguages.search(pickerQuery), key = { it.code }) { language ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (language.code == currentCode) colorScheme.keyBackground
                                    else Color.Transparent
                                )
                                .clickable {
                                    if (pickerSide == TranslatePickerSide.SOURCE) {
                                        if (language.code == targetCode) setPair(language.code, sourceCode)
                                        else setPair(language.code, targetCode)
                                    } else {
                                        if (language.code == sourceCode) setPair(targetCode, language.code)
                                        else setPair(sourceCode, language.code)
                                    }
                                    onPickerSideChange(null)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(language.englishName, color = fg, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(language.nativeName, color = muted, fontSize = 13.sp)
                        }
                    }
                }
            } else if (blocked) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(72.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Translation is unavailable in password or incognito fields.",
                        color = muted,
                        fontSize = 13.sp
                    )
                }
            } else {
                // Input preview (editable by typing on the keyboard below)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when (capture.kind) {
                            TranslateCaptureKind.SELECTION -> "Selected text"
                            TranslateCaptureKind.BEFORE_CURSOR -> "Text before cursor"
                            else -> "Type below, or tap refresh to use typed text"
                        },
                        color = muted,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onRefreshCapture, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription = "Use selection or text before cursor",
                            tint = muted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    if (input.isNotEmpty()) {
                        IconButton(onClick = { onInputChange("") }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear input", tint = muted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isLandscape) 40.dp else 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colorScheme.keyBackground)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = input.ifEmpty { "Nothing captured yet — select text, type in the app, then refresh." },
                        color = if (input.isEmpty()) muted else fg,
                        fontSize = 14.sp
                    )
                }

                Spacer(Modifier.height(6.dp))

                // Result / loading / error
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isLandscape) 40.dp else 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colorScheme.keyBackground.copy(alpha = 0.55f))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    when {
                        isLoading -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = fg, strokeWidth = 2.dp)
                            Text("Translating…", color = muted, fontSize = 13.sp)
                        }
                        error != null -> Text(error!!, color = fg, fontSize = 13.sp)
                        result.isNotEmpty() -> Text(result, color = fg, fontSize = 14.sp)
                        else -> Text("Translation will appear here.", color = muted, fontSize = 13.sp)
                    }
                }

                Spacer(Modifier.height(6.dp))

                // Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ActionPill(
                        label = "Translate",
                        enabled = input.isNotBlank() && !isLoading && sourceCode != targetCode,
                        primary = true,
                        colorScheme = colorScheme,
                        onClick = { runTranslate() }
                    )
                    ActionPill(
                        label = "Insert",
                        enabled = result.isNotEmpty(),
                        primary = false,
                        colorScheme = colorScheme,
                        onClick = {
                            if (onInsert(result, false, capture)) onClose()
                            else error = "Could not insert here. Try Copy instead."
                        }
                    )
                    if (capture.kind == TranslateCaptureKind.SELECTION ||
                        capture.kind == TranslateCaptureKind.BEFORE_CURSOR
                    ) {
                        ActionPill(
                            label = "Replace",
                            enabled = result.isNotEmpty(),
                            primary = false,
                            colorScheme = colorScheme,
                            onClick = {
                                if (onInsert(result, true, capture)) onClose()
                                else error = "Original text changed — use Insert instead."
                            }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = {
                            if (result.isNotEmpty()) {
                                clipboard.setText(AnnotatedString(result))
                                copied = true
                            }
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Outlined.ContentCopy,
                            contentDescription = "Copy translation",
                            tint = if (result.isEmpty()) muted else fg,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = listOfNotNull(
                            attribution,
                            if (copied) "Copied" else null,
                            if (sourceCode == targetCode) "Pick two different languages" else null
                        ).joinToString(" · "),
                        color = muted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageChip(
    label: String,
    selected: Boolean,
    colorScheme: KeyboardColorScheme,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(
                if (selected) colorScheme.accentColor.copy(alpha = 0.25f)
                else colorScheme.keyBackground
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = colorScheme.keyForeground,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ActionPill(
    label: String,
    enabled: Boolean,
    primary: Boolean,
    colorScheme: KeyboardColorScheme,
    onClick: () -> Unit
) {
    val bg = when {
        !enabled -> colorScheme.keyBackground.copy(alpha = 0.4f)
        primary -> colorScheme.accentColor
        else -> colorScheme.keyBackground
    }
    val fg = when {
        !enabled -> colorScheme.keyForeground.copy(alpha = 0.4f)
        primary -> Color.White
        else -> colorScheme.keyForeground
    }
    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(bg)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
