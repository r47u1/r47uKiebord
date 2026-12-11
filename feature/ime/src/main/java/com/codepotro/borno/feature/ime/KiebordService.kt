package com.codepotro.borno.feature.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import kotlin.math.roundToInt
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.provider.Settings
import android.view.View
import android.widget.Toast
import android.view.Window
import android.view.WindowManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.codepotro.borno.common.model.KeyDef
import com.codepotro.borno.common.model.KeyType
import com.codepotro.borno.common.model.KeyboardLayoutDef
import com.codepotro.borno.common.model.ShiftState
import com.codepotro.borno.data.dictionary.BornoSuggestionChoiceRepository
import com.codepotro.borno.data.dictionary.PersonalDictionaryRepository
import com.codepotro.borno.data.dictionary.UserDictionaryRepository
import com.codepotro.borno.data.langpack.LanguagePackRepository
import com.codepotro.borno.data.layout.LayoutRepository
import com.codepotro.borno.data.layout.PredefinedLayouts
import com.codepotro.borno.feature.ime.clipboard.ClipboardEntry
import com.codepotro.borno.feature.ime.clipboard.ClipboardEntrySource
import com.codepotro.borno.feature.ime.clipboard.ImageCommitHelper
import com.codepotro.borno.feature.ime.clipboard.SandboxedClipboardManager
import com.codepotro.borno.feature.ime.clipboard.ScreenshotItem
import com.codepotro.borno.feature.ime.gesture.CrossLanguageGestureDecoder
import com.codepotro.borno.feature.ime.gesture.KeyCentroid
import com.codepotro.borno.feature.ime.hardware.HardwareImeHost
import com.codepotro.borno.feature.ime.hardware.HardwareKeyEventProcessor
import com.codepotro.borno.feature.ime.hardware.HardwareKeyboardDetector
import com.codepotro.borno.feature.ime.ui.hardware.HardwareKeyboardBar
import com.codepotro.borno.feature.ime.lifecycle.KeyboardViewLifecycleOwner
import com.codepotro.borno.feature.ime.translit.BengaliBstiEngine
import com.codepotro.borno.feature.ime.translit.BornoTransliterationManager
import com.codepotro.borno.feature.ime.translit.GenericTransliterationManager
import com.codepotro.borno.feature.ime.translit.TransliterationManager
import com.codepotro.borno.feature.ime.ui.emoji.EmojiFontManager
import com.codepotro.borno.feature.ime.ui.emoji.EmojiSearchCatalog
import androidx.compose.ui.unit.dp
import com.codepotro.borno.data.prefs.KiebordPreferences
import com.codepotro.borno.data.prefs.KiebordPreferencesRepository
import com.codepotro.borno.feature.ime.translit.TransliterationManagerFactory
import com.codepotro.borno.feature.ime.action.ActionKeyResolver
import com.codepotro.borno.feature.ime.action.AutoSpaceUtils
import com.codepotro.borno.feature.ime.action.ActionKeyVisual
import com.codepotro.borno.feature.ime.action.CapsModeUtils
import com.codepotro.borno.feature.ime.action.ComposingWordUtils
import com.codepotro.borno.feature.ime.action.DeletionUndoAvailability
import com.codepotro.borno.feature.ime.action.DeletionUndoStack
import com.codepotro.borno.feature.ime.action.DirectDeleteHelper
import com.codepotro.borno.feature.ime.action.InputModeResolver
import com.codepotro.borno.feature.ime.action.SymbolModeAutoReturnState
import com.codepotro.borno.feature.ime.ui.KeyboardRootView
import com.codepotro.borno.feature.ime.ui.suggestion.SuggestionCandidate
import com.codepotro.borno.feature.ime.ui.suggestion.SuggestionOrdering
import com.codepotro.borno.feature.ime.ui.textedit.TextAction
import com.codepotro.borno.feature.ime.ui.toolbar.ToolbarAction
import com.codepotro.borno.feature.ime.voice.VoiceInputManager
import com.codepotro.borno.feature.ime.voice.VoiceSessionTracker
import com.codepotro.borno.feature.ime.voice.VoiceTextEdit
import com.codepotro.borno.theme.GradientType
import com.codepotro.borno.theme.KeyboardColorScheme
import com.codepotro.borno.theme.KiebordTheme
import com.codepotro.borno.theme.ThemeColorUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class KiebordService : InputMethodService() {

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var preferencesRepo: KiebordPreferencesRepository
    private var preferencesState by mutableStateOf(KiebordPreferences())
    private var currentEditorInfoState by mutableStateOf<EditorInfo?>(null)
    private lateinit var voiceInputManager: VoiceInputManager
    private val voiceSessionTracker = VoiceSessionTracker()
    private var isApplyingVoiceEdit: Boolean = false

    private val lifecycleOwner = KeyboardViewLifecycleOwner()
    private var transliterationManager: TransliterationManager =
        TransliterationManagerFactory.create("bn_borno", preferencesState.phoneticAutoCorrect) { currentInputConnection }
    private val composingBuffer = StringBuilder()
    private var composingCursorOffset: Int = 0
    private var composingStartOffset: Int = -1
    private var pendingComposingStart: Int = -1
    private var pendingComposingEnd: Int = -1
    private var pendingComposingSel: Int = -1
    private var lastKnownSelStart: Int = -1
    private var lastKnownSelEnd: Int = -1
    private var isSpacebarTrackpadActive: Boolean = false
    private var isDeleteLongPressActive: Boolean = false
    private var suppressRecomposeUntilMs: Long = 0L
    private var cursorMoveRecomposeJob: kotlinx.coroutines.Job? = null
    private var deleteRecomposeJob: kotlinx.coroutines.Job? = null
    private var lastDeleteTapTimeMs: Long = 0L
    private val gestureDecoder = CrossLanguageGestureDecoder()
    private var lastGestureCommittedWord: String = ""
    private var isGestureAlternativeActive: Boolean = false
    private var lastSpaceTapTime: Long = 0L
    private var lastAutoSpacePunctuationTime: Long = 0L
    private var rawNextWordPredictions: List<String> = emptyList()
    private var nextWordManualShiftActive: Boolean = false

    private fun isM17nLayout(): Boolean {
        return activeLayout.processor == "m17n" ||
                !activeLayout.rules.isNullOrBlank() ||
                NativeEngine.isM17nLayoutReady(activeLayout.id)
    }

    private fun isTransliterationLayout(): Boolean {
        if (PredefinedLayouts.isNumberLayout(activeLayout.id)) return false
        if (isM17nLayout()) return true
        return TransliterationManagerFactory.isTransliterationLayout(activeLayout.id)
    }

    private fun isPhoneticLayout(layout: KeyboardLayoutDef = activeLayout): Boolean {
        return layout.id == KiebordPreferences.LAYOUT_BN_BORNO ||
                layout.id == KiebordPreferences.LAYOUT_BN_AVRO
    }

    private fun shouldAutoCapitalize(): Boolean {
        if (!preferencesState.autoCapitalization) return false
        val layoutToCheck = if (activeLayout.isSymbolsLayout() || PredefinedLayouts.isNumberLayout(activeLayout.id)) {
            primaryAlphaLayout
        } else {
            activeLayout
        }
        if (layoutToCheck.noAutoCapitalization) return false
        if (isBanglaLayout(layoutToCheck)) return false
        if (isPhoneticLayout(layoutToCheck)) return false
        if (!layoutToCheck.hasShiftKey()) return false
        val info = currentEditorInfoState ?: currentInputEditorInfo
        if (!InputModeResolver.isGeneralTextInput(info)) return false
        if (InputModeResolver.isSearchOrWebAddressField(info)) return false
        return true
    }

    private fun canLearnFromCurrentEditor(): Boolean {
        val info = currentEditorInfoState ?: currentInputEditorInfo ?: return false
        if (!preferencesState.learnedWordsEnabled) return false
        if (activeLayout.noLearnedWords || primaryAlphaLayout.noLearnedWords) return false
        if (InputModeResolver.isIncognitoMode(info)) return false
        if (InputModeResolver.isPasswordField(info)) return false
        if (InputModeResolver.isDirectCommit(info)) return false
        return true
    }

    private fun isDedicatedNumberKey(key: KeyDef): Boolean {
        if (key.type != KeyType.CHARACTER) return false
        val label = key.label
        if (label.length == 1 && (label[0].isDigit())) {
            return true
        }
        return activeLayout.numberRow?.keys?.any { it.label == label } == true ||
                PredefinedLayouts.createNumberRow(activeLayout.language).keys.any { it.label == label }
    }

    private fun updateAutoCapitalizationState(
        ic: InputConnection? = currentInputConnection,
        info: EditorInfo? = currentEditorInfoState ?: currentInputEditorInfo
    ) {
        if (!shouldAutoCapitalize()) {
            shiftState = ShiftState.UNSHIFTED
            return
        }
        if (shiftState == ShiftState.CAPS_LOCK) return

        val inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT
        var reqModes = 0
        if ((inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) {
            reqModes = reqModes or android.text.TextUtils.CAP_MODE_CHARACTERS
        }
        if ((inputType and InputType.TYPE_TEXT_FLAG_CAP_WORDS) != 0) {
            reqModes = reqModes or android.text.TextUtils.CAP_MODE_WORDS
        }
        if ((inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0) {
            reqModes = reqModes or android.text.TextUtils.CAP_MODE_SENTENCES
        }

        // For general natural language fields (such as multiline AI chat prompts) where explicit
        // cap flags might not be declared in XML, default to sentence capitalization.
        if (reqModes == 0) {
            reqModes = android.text.TextUtils.CAP_MODE_SENTENCES
        }

        var capsMode = 0
        try {
            capsMode = ic?.getCursorCapsMode(reqModes) ?: 0
        } catch (_: Exception) {}

        if (capsMode == 0 && ic != null) {
            try {
                val textBefore = ic.getTextBeforeCursor(128, 0)?.toString() ?: ""
                capsMode = CapsModeUtils.getCapsMode(textBefore, reqModes)
            } catch (_: Exception) {}
        }

        shiftState = if (capsMode != 0) ShiftState.ONE_SHOT else ShiftState.UNSHIFTED
    }

    private fun isExtraCompositionChar(text: String): Boolean {
        if (text.isEmpty()) return false
        return activeLayout.isExtraCompositionChar(text) || primaryAlphaLayout.isExtraCompositionChar(text)
    }

    private fun ensureLayoutProcessorInitialized(layout: KeyboardLayoutDef) {
        if (layout.processor == "m17n" && !layout.rules.isNullOrBlank()) {
            NativeEngine.ensureM17nInitialized(this@KiebordService, layout.id, layout.rules!!)
        }
    }

    private fun ensureLanguagePackActive(layout: KeyboardLayoutDef) {
        val pack = languagePackRepo.getPackForLayout(layout.id)
        if (pack != null) {
            val dictFile = languagePackRepo.getDictionaryFile(pack.id)
            if (dictFile != null && dictFile.exists()) {
                NativeEngine.ensureInitializedFromPath(pack.language, dictFile.absolutePath)
            }
            val foldingJson = languagePackRepo.getCharFoldingJson(pack.id)
            if (!foldingJson.isNullOrBlank()) {
                NativeEngine.registerCharFolding(pack.language, foldingJson)
            }
        }
        val rows = layout.rows.map { row ->
            row.keys.mapNotNull { it.label }.filter { it.length == 1 }.joinToString("")
        }.filter { it.isNotEmpty() }
        if (rows.isNotEmpty()) {
            NativeEngine.registerLayoutProximityRows(layout.id, rows.toTypedArray())
        }
    }

    private fun getTransliterationManager(): TransliterationManager {
        if (isM17nLayout() && !NativeEngine.isM17nLayoutReady(activeLayout.id)) {
            ensureLayoutProcessorInitialized(activeLayout)
        }
        if (transliterationManager.layoutId != activeLayout.id) {
            transliterationManager = TransliterationManagerFactory.create(
                activeLayout.id,
                preferencesState.phoneticAutoCorrect
            ) { currentInputConnection }
        } else {
            (transliterationManager as? GenericTransliterationManager)?.isAutoCorrectEnabled = preferencesState.phoneticAutoCorrect
        }
        (transliterationManager as? GenericTransliterationManager)?.let { mgr ->
            mgr.suggestionChoiceProvider = { raw ->
                if (::bornoSuggestionChoiceRepo.isInitialized &&
                    preferencesState.bornoRememberSuggestionChoice &&
                    activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO
                ) {
                    bornoSuggestionChoiceRepo.getChoice(raw)
                } else null
            }
            mgr.rankedCandidateProvider = { raw ->
                // Promote the dictionary-ranked candidate into the
                // composing text itself when the literal conversion is
                // not a dictionary word (shundor -> সুন্দর while typing,
                // so space commits the right word). Short inputs stay
                // literal to avoid flicker mid-word.
                if (activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO &&
                    !isPhoneticEnglishMode() && raw.length >= 4 &&
                    NativeEngine.isAvailable()
                ) {
                    val literal = NativeEngine.transliterate(activeLayout.id, raw)
                    if (literal.isNotEmpty() && !containsLatinText(literal) &&
                        !NativeEngine.isDictionaryWord(literal, "bn")
                    ) {
                        NativeEngine.queryTransliterationAlternatives(activeLayout.id, raw)
                            .firstOrNull { it != literal && !containsLatinText(it) }
                            ?.takeIf { NativeEngine.isDictionaryWord(it, "bn") }
                    } else null
                } else null
            }
        }
        return transliterationManager
    }

    // Configurable state
    private var primaryAlphaLayout by mutableStateOf(PredefinedLayouts.EnglishQwerty)
    private var activeLayout by mutableStateOf(PredefinedLayouts.EnglishQwerty)
    private var shiftState by mutableStateOf(ShiftState.UNSHIFTED)
    // অ script toggle (Borno Phonetic): false = Bangla transliteration
    // output, true = typed letters stay English. Persisted via preferences.
    private var phoneticEnglishMode by mutableStateOf(false)

    private fun isPhoneticEnglishMode(): Boolean =
        phoneticEnglishMode && activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO
    private var lastShiftTapTime: Long = 0L
    private var isSymbolsMode by mutableStateOf(false)
    private var returnNumberLayout: KeyboardLayoutDef? = null
    private val symbolModeAutoReturn = SymbolModeAutoReturnState()
    private var colorScheme by mutableStateOf(KeyboardColorScheme.DefaultDark)
    private var navBarInsetBottomPx by mutableIntStateOf(0)
    private var activeSuggestions by mutableStateOf<List<SuggestionCandidate>>(emptyList())
    private lateinit var clipboardManager: SandboxedClipboardManager
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        clipboardManager.syncFromSystemClipboard(this, forceNotify = true)
    }
    private lateinit var userDictionaryRepo: UserDictionaryRepository
    private lateinit var bornoSuggestionChoiceRepo: BornoSuggestionChoiceRepository
    private lateinit var personalDictionaryRepo: PersonalDictionaryRepository
    private lateinit var languagePackRepo: LanguagePackRepository
    private lateinit var layoutRepo: LayoutRepository
    private var selectionAnchor: Int? = null
    private var selectionCursor: Int? = null
    private var inputSessionId by mutableIntStateOf(0)
    // Undo-deletion: Kiebord's own stack of deleted text (see DeletionUndoStack).
    // Replaces the old lastDeletedBatch string, which only covered swipe/fast
    // delete and re-pasted the text instead of restoring it in place.
    private val deletionUndoStack = DeletionUndoStack()
    private var deletionUndoAvailabilityState by mutableStateOf<DeletionUndoAvailability?>(null)
    private var deletionUndoRevision: Int = 0
    private val undoPillMinChars: Int = 3
    private var isBornoEasyKarMode by mutableStateOf(false)
    private var bornoEasyTypedCluster by mutableStateOf("")

    private lateinit var hardwareKeyboardDetector: HardwareKeyboardDetector
    private var isHardwareKeyboardConnected by mutableStateOf(false)
    private var hardwareForceExpandSoftKeyboard by mutableStateOf(false)
    private var sessionInitializedInOnStartInput: Boolean = false
    private var hardwareKeyProcessorInstance: HardwareKeyEventProcessor? = null

    private fun getOrCreateHardwareKeyProcessor(): HardwareKeyEventProcessor {
        return hardwareKeyProcessorInstance ?: HardwareKeyEventProcessor(createHardwareImeHost()).also {
            hardwareKeyProcessorInstance = it
        }
    }

    private fun isSystemShowSoftWithHardKeyboard(): Boolean {
        return try {
            Settings.Secure.getInt(contentResolver, "show_ime_with_hard_keyboard", 0) != 0
        } catch (_: Exception) {
            false
        }
    }

    private fun isCompactHardwareBarMode(): Boolean {
        return isHardwareKeyboardConnected &&
            !hardwareForceExpandSoftKeyboard &&
            !isSystemShowSoftWithHardKeyboard()
    }

    private fun createHardwareImeHost(): HardwareImeHost = object : HardwareImeHost {
        override val activeLayout: KeyboardLayoutDef
            get() = this@KiebordService.activeLayout
        override val isComposing: Boolean
            get() = getTransliterationManager().isComposing || composingBuffer.isNotEmpty()
        override val isTransliterationLayout: Boolean
            get() = this@KiebordService.isTransliterationLayout()
        override val isM17nLayout: Boolean
            get() = this@KiebordService.isM17nLayout()

        override fun isPasswordOrNullInput(): Boolean {
            val info = currentEditorInfoState ?: currentInputEditorInfo
            return info == null || info.inputType == InputType.TYPE_NULL || InputModeResolver.isPasswordField(info)
        }

        override fun isDirectCommitEditor(): Boolean {
            val info = currentEditorInfoState ?: currentInputEditorInfo
            return InputModeResolver.isDirectCommit(info) || isUrlOrCodeField()
        }

        override fun isPrecededByDigit(): Boolean {
            val prev = currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull()
            return prev != null && isDigitChar(prev)
        }

        override fun handleHardwareCharacter(text: String) {
            handleKeyTap(
                KeyDef(
                    label = text,
                    shiftedLabel = text,
                    commitText = text,
                    shiftedCommitText = text,
                    type = KeyType.CHARACTER
                )
            )
        }

        override fun handleHardwareSpace() {
            lastSpaceTapTime = 0L
            handleKeyTap(KeyDef(" ", type = KeyType.SPACE))
        }

        override fun handleHardwareBackspace(): Boolean {
            handleKeyTap(KeyDef(type = KeyType.DELETE))
            return true
        }

        override fun finishComposing() {
            this@KiebordService.finishComposing()
        }

        override fun switchLayoutNext() {
            switchLayoutRelative(forward = true)
        }
    }

    data class TrailingClusterInfo(
        val cluster: String,
        val endsWithConsonant: Boolean,
        val endsWithHasanta: Boolean
    )

    private fun isBengaliConsonantChar(c: Char): Boolean {
        return (c in '\u0995'..'\u09B9') || (c in '\u09DC'..'\u09DF') || c == '\u09CE'
    }

    private fun extractTrailingBengaliCluster(text: String): TrailingClusterInfo {
        if (text.isEmpty()) return TrailingClusterInfo("", endsWithConsonant = false, endsWithHasanta = false)

        val lastChar = text.last()
        if (isBengaliConsonantChar(lastChar)) {
            var i = text.length - 1
            while (i >= 2) {
                val prevHasantaIdx = if (i >= 2 && text[i - 1] == '\u09BC') i - 2 else i - 1
                if (prevHasantaIdx >= 1 && text[prevHasantaIdx] == '\u09CD') {
                    val prevConsonantIdx = if (prevHasantaIdx >= 2 && text[prevHasantaIdx - 1] == '\u09BC') prevHasantaIdx - 2 else prevHasantaIdx - 1
                    if (isBengaliConsonantChar(text[prevConsonantIdx])) {
                        i = prevConsonantIdx
                    } else {
                        break
                    }
                } else {
                    break
                }
            }
            val cluster = text.substring(i)
            return TrailingClusterInfo(cluster, endsWithConsonant = true, endsWithHasanta = false)
        }

        if (lastChar == '\u09CD') {
            return TrailingClusterInfo("", endsWithConsonant = false, endsWithHasanta = true)
        }

        return TrailingClusterInfo("", endsWithConsonant = false, endsWithHasanta = false)
    }

    private fun updateBornoEasyStateFromText(text: String) {
        if (!PredefinedLayouts.isBornoEasy(activeLayout.id)) return
        val info = extractTrailingBengaliCluster(text)
        if (info.endsWithConsonant) {
            isBornoEasyKarMode = true
            bornoEasyTypedCluster = info.cluster
        } else {
            isBornoEasyKarMode = false
            bornoEasyTypedCluster = ""
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferencesRepo = KiebordPreferencesRepository.getInstance(this)
        layoutRepo = LayoutRepository.getInstance(this)
        languagePackRepo = LanguagePackRepository.getInstance(this)
        clipboardManager = SandboxedClipboardManager.getInstance(this)
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.addPrimaryClipChangedListener(clipboardListener)
        } catch (_: Exception) {}
        clipboardManager.syncFromSystemClipboard(this)
        userDictionaryRepo = UserDictionaryRepository.getInstance(this)
        bornoSuggestionChoiceRepo = BornoSuggestionChoiceRepository.getInstance(this)
        personalDictionaryRepo = PersonalDictionaryRepository.getInstance(this)
        voiceInputManager = VoiceInputManager(this).apply {
            onPartialResult = { text ->
                val edit = voiceSessionTracker.onPartialResult(text, ::readTextBeforeCursorForVoice)
                applyVoiceEdit(edit)
            }
            onFinalResult = { text ->
                val edit = voiceSessionTracker.onFinalResult(text, ::readTextBeforeCursorForVoice)
                applyVoiceEdit(edit)
                updateSuggestions()
            }
            onSpeechDismissed = {
                voiceSessionTracker.reset()
                currentInputConnection?.finishComposingText()
            }
        }
        lifecycleOwner.onCreate()
        EmojiFontManager.initEmojiCompat(this)
        hardwareKeyboardDetector = HardwareKeyboardDetector(this) { connected ->
            isHardwareKeyboardConnected = connected
            if (!connected) {
                hardwareForceExpandSoftKeyboard = false
                hardwareKeyProcessorInstance?.reset()
            }
            try {
                updateInputViewShown()
                window?.window?.decorView?.requestLayout()
            } catch (_: Exception) {}
        }
        isHardwareKeyboardConnected = hardwareKeyboardDetector.isConnected
        hardwareKeyboardDetector.start()

        val cachedLayoutId = try {
            getSharedPreferences("kiebord_runtime", Context.MODE_PRIVATE)
                .getString("last_active_layout_id", null)
        } catch (_: Exception) { null }
        if (cachedLayoutId != null) {
            primaryAlphaLayout = layoutRepo.getLayout(cachedLayoutId)
            activeLayout = primaryAlphaLayout
        }

        ensureLayoutProcessorInitialized(primaryAlphaLayout)

        val initialLang = if (isBanglaLayout(activeLayout)) "bn" else "en"
        val secondaryLang = if (initialLang == "bn") "en" else "bn"
        serviceScope.launch(Dispatchers.IO) {
            NativeEngine.ensureInitialized(this@KiebordService, initialLang)
            ensureLayoutProcessorInitialized(primaryAlphaLayout)
            ensureLanguagePackActive(primaryAlphaLayout)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                updateSuggestions()
            }
            NativeEngine.ensureInitialized(this@KiebordService, secondaryLang)
        }

        serviceScope.launch {
            preferencesRepo.preferencesFlow.collect { prefs ->
                preferencesState = prefs
                phoneticEnglishMode = prefs.phoneticEnglishOutput
                if (!prefs.undoDeletionEnabled) {
                    clearDeletionUndoHistory()
                }
                clipboardManager.updateAutoDeletePolicy(
                    enabled = prefs.autoDeleteRecentClips,
                    durationHours = prefs.autoDeleteRecentClipsDurationHours
                )
                clipboardManager.updateImagePolicy(
                    saveCopiedImages = prefs.saveCopiedImages,
                    showRecentScreenshots = prefs.showRecentScreenshots
                )
                (transliterationManager as? GenericTransliterationManager)?.isAutoCorrectEnabled = prefs.phoneticAutoCorrect
                val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                colorScheme = com.codepotro.borno.theme.ThemeRepository.getInstance(this@KiebordService).getColorScheme(prefs.theme, this@KiebordService, isDark = isDark)
                syncNavigationBarAppearance()
                val availableMeta = layoutRepo.getAvailableLayouts().map { it.id }.toSet()
                val enabledIds = prefs.enabledLayoutIds.toList().filter { id ->
                    id in availableMeta || id == KiebordPreferences.LAYOUT_AR_ARABIC
                }.ifEmpty { listOf(KiebordPreferences.LAYOUT_EN_QWERTY) }

                val targetPrimaryId = if (enabledIds.contains(prefs.primaryLayoutId)) {
                    prefs.primaryLayoutId
                } else {
                    enabledIds.first()
                }

                val targetPrimary = layoutRepo.getLayout(targetPrimaryId)
                if (primaryAlphaLayout.id != targetPrimary.id || !enabledIds.contains(primaryAlphaLayout.id)) {
                    shiftState = ShiftState.UNSHIFTED
                    lastShiftTapTime = 0L
                    primaryAlphaLayout = targetPrimary
                    ensureLayoutProcessorInitialized(targetPrimary)
                    if (!isSymbolsMode) {
                        activeLayout = targetPrimary
                    }
                    updateAutoCapitalizationState()
                }
                try {
                    getSharedPreferences("kiebord_runtime", Context.MODE_PRIVATE)
                        .edit()
                        .putString("last_active_layout_id", primaryAlphaLayout.id)
                        .apply()
                } catch (_: Exception) {}
                updateSuggestions()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::hardwareKeyboardDetector.isInitialized) {
            hardwareKeyboardDetector.onConfigurationChanged(newConfig)
            isHardwareKeyboardConnected = hardwareKeyboardDetector.isConnected
        }
        if (KiebordPreferences.isAdaptiveTheme(preferencesState.theme)) {
            val isDark = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            colorScheme = com.codepotro.borno.theme.ThemeRepository.getInstance(this).getColorScheme(preferencesState.theme, this, isDark = isDark)
        }
        syncNavigationBarAppearance()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean {
        return super.onEvaluateInputViewShown() || isHardwareKeyboardConnected
    }

    private var floatingTouchableRegionInWindow by mutableStateOf<android.graphics.Region?>(null)

    private fun resolveNavigationBarColor(): Color {
        val fallback = colorScheme.containerBackground.copy(alpha = 1f)
        val gradient = colorScheme.themeSpec?.background?.gradient
        if (gradient != null && gradient.colors.isNotEmpty()) {
            val hex = if (gradient.type == GradientType.LINEAR && kotlin.math.sin(Math.toRadians(gradient.angle.toDouble())) < 0.0) {
                gradient.colors.first()
            } else {
                gradient.colors.last()
            }
            return ThemeColorUtils.parseHexColor(hex, fallback).copy(alpha = 1f)
        }
        return fallback
    }

    @Suppress("DEPRECATION")
    private fun syncNavigationBarAppearance(win: Window? = window?.window) {
        val targetWindow = win ?: return
        try {
            targetWindow.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            targetWindow.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)

            if (preferencesState.isFloatingMode && !isCompactHardwareBarMode()) {
                targetWindow.navigationBarColor = android.graphics.Color.TRANSPARENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    targetWindow.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    targetWindow.isNavigationBarContrastEnforced = false
                }
                val isSystemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                WindowInsetsControllerCompat(targetWindow, targetWindow.decorView).isAppearanceLightNavigationBars = !isSystemDark
            } else {
                val navBgColor = resolveNavigationBarColor()
                targetWindow.navigationBarColor = navBgColor.toArgb()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    targetWindow.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    targetWindow.isNavigationBarContrastEnforced = false
                }
                val isDarkNavBg = ThemeColorUtils.isColorDark(navBgColor)
                WindowInsetsControllerCompat(targetWindow, targetWindow.decorView).isAppearanceLightNavigationBars = !isDarkNavBg
            }
        } catch (_: Exception) {}
    }

    private fun updateWindowLayoutForFloating(isFloating: Boolean) {
        try {
            val win = window?.window ?: return
            val layoutParams = win.attributes
            val effectiveFloating = isFloating && !isCompactHardwareBarMode()
            if (effectiveFloating) {
                win.setLayout(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT
                )
                layoutParams.gravity = android.view.Gravity.FILL
            } else {
                win.setLayout(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
                layoutParams.gravity = android.view.Gravity.BOTTOM
            }
            win.attributes = layoutParams
        } catch (_: Exception) {}
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, false, isCandidatesOnly)
        lifecycleOwner.attachToView(win.decorView)
        updateWindowLayoutForFloating(preferencesState.isFloatingMode)
        syncNavigationBarAppearance(win)
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val decorView = window?.window?.decorView ?: return
        val decorHeight = decorView.height
        if (decorHeight <= 0) return

        if (isCompactHardwareBarMode()) {
            outInsets.contentTopInsets = 0
            outInsets.visibleTopInsets = 0
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_CONTENT
            return
        }

        if (preferencesState.isFloatingMode) {
            outInsets.contentTopInsets = decorHeight
            outInsets.visibleTopInsets = decorHeight
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            val region = floatingTouchableRegionInWindow
            if (region != null && !region.isEmpty) {
                outInsets.touchableRegion.set(region)
            } else {
                outInsets.touchableRegion.setEmpty()
            }
        } else {
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val headroomDp = if (isLandscape) 28f else 56f
            val headroomPx = (headroomDp * resources.displayMetrics.density).roundToInt()
            val keyboardTopInWindow = headroomPx.coerceIn(0, decorHeight)
            outInsets.contentTopInsets = keyboardTopInWindow
            outInsets.visibleTopInsets = keyboardTopInWindow
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_CONTENT
        }
    }

    override fun onCreateInputView(): View {
        window?.window?.decorView?.let { decorView ->
            lifecycleOwner.attachToView(decorView)
        }

        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycleOwner))
            lifecycleOwner.attachToView(this)
        }

        ViewCompat.setOnApplyWindowInsetsListener(composeView) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            navBarInsetBottomPx = nav.bottom.coerceAtLeast(0)
            insets
        }

        composeView.setContent {
            val compactHardwareMode = isCompactHardwareBarMode()
            androidx.compose.runtime.LaunchedEffect(preferencesState.isFloatingMode, compactHardwareMode) {
                updateWindowLayoutForFloating(preferencesState.isFloatingMode)
                syncNavigationBarAppearance()
                window?.window?.decorView?.requestLayout()
            }
            androidx.compose.runtime.LaunchedEffect(colorScheme) {
                syncNavigationBarAppearance()
            }

            val density = LocalDensity.current
            val navBarBottomDp = with(density) { navBarInsetBottomPx.toDp() }

            val defaultPinnedActions = listOf(ToolbarAction.EMOJI, ToolbarAction.TEXT_EDIT, ToolbarAction.NUMBER_PAD, ToolbarAction.CLIPBOARD, ToolbarAction.SETTINGS)
            val pinnedToolbarActions = preferencesState.pinnedTools.mapNotNull { name ->
                try { ToolbarAction.valueOf(name) } catch (_: Exception) { null }
            }.filter { it != ToolbarAction.SHARE_BORNO }.distinct()
            val pinnedSet = pinnedToolbarActions.toSet()
            val drawerToolbarActions = (preferencesState.drawerTools.mapNotNull { name ->
                try { ToolbarAction.valueOf(name) } catch (_: Exception) { null }
            }.filter { it != ToolbarAction.SHARE_BORNO && it !in pinnedSet } + ToolbarAction.values().filter { it != ToolbarAction.SHARE_BORNO && it !in pinnedSet }).distinct()

            val voiceInputState by voiceInputManager.state.collectAsState()

            val currentActionVisual = remember(currentEditorInfoState, shiftState) {
                ActionKeyResolver.resolve(currentEditorInfoState, shiftState)
            }
            val isEmailField = remember(currentEditorInfoState) {
                InputModeResolver.isEmailField(currentEditorInfoState)
            }
            val isIncognitoMode = remember(currentEditorInfoState) {
                InputModeResolver.isIncognitoMode(currentEditorInfoState)
            }
            val availableLayoutIds = remember(preferencesState.enabledLayoutIds) {
                layoutRepo.getAvailableLayouts().map { it.id }.toSet()
            }

            KiebordTheme(colorScheme = colorScheme) {
                if (compactHardwareMode) {
                    HardwareKeyboardBar(
                        activeLayout = activeLayout,
                        suggestions = activeSuggestions,
                        navBarBottomInset = navBarBottomDp,
                        onCandidateSelect = ::handleCandidateSelect,
                        onCycleLayout = { switchLayoutRelative(forward = true) },
                        onOpenLayoutSettings = ::openLanguagesSettings,
                        onExpandSoftKeyboard = {
                            hardwareForceExpandSoftKeyboard = true
                            window?.window?.decorView?.requestLayout()
                        }
                    )
                } else {
                KeyboardRootView(
                    layout = activeLayout,
                    primaryAlphaLayout = primaryAlphaLayout,
                    isEmailField = isEmailField,
                    isIncognitoMode = isIncognitoMode,
                    isNumberPadActive = activeLayout.id == PredefinedLayouts.NumberPadExtended.id,
                    onToggleNumberPad = {
                        finishComposing()
                        isSymbolsMode = false
                        symbolModeAutoReturn.reset()
                        if (activeLayout.id == PredefinedLayouts.NumberPadExtended.id) {
                            activeLayout = primaryAlphaLayout
                        } else {
                            activeLayout = PredefinedLayouts.NumberPadExtended
                        }
                    },
                    actionKeyVisual = currentActionVisual,
                    shiftState = shiftState,
                    isBornoEasyKarMode = isBornoEasyKarMode,
                    bornoEasyTypedCluster = bornoEasyTypedCluster,
                    inputSessionId = inputSessionId,
                    navBarBottomInset = navBarBottomDp,
                    vibrationEnabled = preferencesState.vibrateOnKeypress,
                    voiceInputState = voiceInputState,
                    onStartVoiceTyping = {
                        finishComposing()
                        lastGestureCommittedWord = ""
                        isGestureAlternativeActive = false
                        voiceSessionTracker.reset()
                        // Voice typing follows the অ toggle on Borno Phonetic:
                        // Bangla output -> bn-BD recognition, English output
                        // -> en-US. Other layouts keep their layout language.
                        val voiceLanguage = if (activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO) {
                            if (isPhoneticEnglishMode()) "en" else "bn"
                        } else {
                            activeLayout.language
                        }
                        voiceInputManager.start(voiceLanguage)
                    },
                    onDismissVoiceTyping = { voiceInputManager.stop() },
                    voiceTypingEnabled = preferencesState.voiceTypingEnabled,
                    onKeyPress = { keyDef ->
                        if (keyDef.type == KeyType.DELETE) {
                            deleteRecomposeJob?.cancel()
                            deleteRecomposeJob = null
                            cursorMoveRecomposeJob?.cancel()
                            cursorMoveRecomposeJob = null
                        }
                        performKeyFeedback(keyDef)
                    },
                    onKeyTap = ::handleKeyTap,
                    onKeyLongPress = ::handleKeyLongPress,
                    onTextAction = ::handleTextAction,
                    onSpacebarTrackpadStart = ::handleSpacebarTrackpadStart,
                    onSpacebarTrackpadMove = ::handleSpacebarTrackpadMove,
                    onSpacebarTrackpadEnd = ::handleSpacebarTrackpadEnd,
                    suggestions = activeSuggestions,
                    suggestionBarMode = preferencesState.suggestionBarMode,
                    onCandidateSelect = ::handleCandidateSelect,
                    hasPersonalMapping = { word ->
                        personalDictionaryRepo.findByWord(word, resolvePersonalDictLanguage()) != null
                    },
                    onSetMapping = ::openPersonalDictionaryForMapping,
                    onUnlearnWord = { word ->
                        userDictionaryRepo.unlearnWord(word)
                        val removedChoice = bornoSuggestionChoiceRepo.unlearnWord(word)
                        if (removedChoice) {
                            val translitMgr = getTransliterationManager()
                            (translitMgr as? GenericTransliterationManager)?.refreshComposing()
                        }
                        updateSuggestions()
                    },
                    clipboardManager = clipboardManager,
                    onPasteClip = { clipText ->
                        val ic = currentInputConnection
                        deletionUndoStack.sealTop()
                        deletionUndoAvailabilityState = null
                        finishComposing()
                        lastGestureCommittedWord = ""
                        isGestureAlternativeActive = false
                        ic?.commitText(clipText, 1)
                        updateSuggestions()
                    },
                    onOpenClipboardSettings = ::openClipboardSettings,
                    onOpenQuickPhrasesSettings = ::openQuickPhrasesSettings,
                    deletionUndoAvailability = deletionUndoAvailabilityState,
                    onUndoDeletion = { handleUndoDeletion() },
                    onRedoDeletion = { handleRedoDeletion() },
                    onPasteImageClip = ::pasteImageClip,
                    onShareImageClip = ::shareImageClip,
                    onPasteScreenshot = ::pasteScreenshot,
                    onPinScreenshot = ::pinScreenshot,
                    onShareScreenshot = ::shareScreenshot,
                    editorAcceptsImages = ImageCommitHelper.canEditorAcceptAnyImage(
                        currentEditorInfoState ?: currentInputEditorInfo
                    ),
                    onGestureCommit = ::handleGestureCommit,
                    onGestureLivePredict = ::predictLiveGestureCandidate,
                    gestureTypingEnabled = preferencesState.gestureTypingEnabled && activeLayout.isQwertyBased(),
                    showGestureTrail = preferencesState.showGestureTrail,
                    longPressDelayMs = preferencesState.longPressDelayMs.toLong(),
                    longPressPrimaryShortcutsEnabled = preferencesState.longPressPrimaryShortcutsEnabled,
                    longPressPrimaryShortcutsSecondary = preferencesState.longPressPrimaryShortcutsSecondary,
                    cursorTrackpadEnabled = preferencesState.cursorTrackpadEnabled,
                    heightScalePortrait = preferencesState.keyboardHeightScale,
                    heightScaleLandscape = preferencesState.keyboardHeightScaleLandscape,
                    chinPaddingPortraitDp = preferencesState.chinPaddingPortraitDp,
                    chinPaddingLandscapeDp = preferencesState.chinPaddingLandscapeDp,
                    horizontalMarginPortraitDp = preferencesState.horizontalMarginPortraitDp,
                    horizontalMarginLandscapeDp = preferencesState.horizontalMarginLandscapeDp,
                    onResizerValuesChange = { isLandscape, scale, chinDp, marginDp ->
                        serviceScope.launch {
                            preferencesRepo.updateKeyboardResizerValues(isLandscape, scale, chinDp, marginDp)
                        }
                    },
                    defaultShowNumberRow = preferencesState.showNumberRow,
                    extraRowOverrides = preferencesState.extraRowOverrides,
                    onNumberRowToggle = { enabled ->
                        serviceScope.launch { preferencesRepo.updateShowNumberRow(enabled) }
                    },
                    showKeyBorders = preferencesState.showKeyBorders,
                    showKeyShadows = preferencesState.showKeyShadows,
                    defaultShowSecondaryKeys = preferencesState.showSecondaryKeys,
                    onSecondaryKeysToggle = { enabled ->
                        serviceScope.launch { preferencesRepo.updateShowSecondaryKeys(enabled) }
                    },
                    defaultShowKeyPopups = preferencesState.showKeyPopups,
                    onKeyPopupsToggle = { enabled ->
                        serviceScope.launch { preferencesRepo.updateShowKeyPopups(enabled) }
                    },
                    showGlobeKey = preferencesState.showGlobeKey,
                    phoneticEnglishMode = phoneticEnglishMode,
                    showScriptToggleKey = preferencesState.showScriptToggleKey,
                    showEmojiKey = preferencesState.showEmojiKey,
                    defaultShowEmojiRow = preferencesState.showEmojiRow,
                    recentEmojis = preferencesState.recentEmojis,
                    onEmojiRowToggle = { enabled ->
                        serviceScope.launch { preferencesRepo.updateShowEmojiRow(enabled) }
                    },
                    onRecordRecentEmoji = { emoji ->
                        serviceScope.launch { preferencesRepo.recordRecentEmoji(emoji) }
                    },
                    defaultTraditionalMode = preferencesState.traditionalMode,
                    onTraditionalModeToggle = { enabled ->
                        serviceScope.launch { preferencesRepo.updateTraditionalMode(enabled) }
                    },
                    initialPinnedTools = pinnedToolbarActions,
                    initialDrawerTools = drawerToolbarActions,
                    onToolbarToolsChange = { newPinned, newDrawer ->
                        serviceScope.launch {
                            preferencesRepo.updateToolbarTools(
                                newPinned.map { it.name },
                                newDrawer.map { it.name }
                            )
                        }
                    },
                    onHeightScaleChange = { scale ->
                        serviceScope.launch {
                            preferencesRepo.updateKeyboardHeightScale(scale)
                        }
                    },
                    onDeleteSwipeMove = ::handleDeleteSwipeMove,
                    onDeleteSwipeEnd = ::handleDeleteSwipeEnd,
                    onDeleteSwipeCancel = ::handleDeleteSwipeCancel,
                    onDeleteLongPressEnd = ::handleDeleteLongPressEnd,
                    onDeleteSwipeRightUndo = { handleUndoDeletion() },
                    undoDeletionEnabled = preferencesState.undoDeletionEnabled &&
                        !InputModeResolver.isPasswordField(currentEditorInfoState) &&
                        !PredefinedLayouts.isNumberLayout(activeLayout.id),
                    fastDeleteEnabled = preferencesState.fastDeleteEnabled &&
                        !InputModeResolver.isPasswordField(currentEditorInfoState) &&
                        !PredefinedLayouts.isNumberLayout(activeLayout.id),
                    selectiveDeleteEnabled = preferencesState.selectiveDeleteEnabled &&
                        !InputModeResolver.isPasswordField(currentEditorInfoState) &&
                        !PredefinedLayouts.isNumberLayout(activeLayout.id),
                    spacebarSwipeMode = preferencesState.spacebarSwipeMode,
                    onFastDelete = ::handleFastDelete,
                    enabledLayoutIds = preferencesState.enabledLayoutIds.toList().filter { id ->
                        id in availableLayoutIds || id == KiebordPreferences.LAYOUT_AR_ARABIC
                    }.ifEmpty { listOf(KiebordPreferences.LAYOUT_EN_QWERTY) },
                    onSwitchToLayout = ::switchToLayout,
                    onOpenLanguagesSettings = ::openLanguagesSettings,
                    onOpenInputMethodPicker = ::openInputMethodPicker,
                    onOpenThemeSettings = ::openThemeSettings,
                    defaultOneHandedMode = when (preferencesState.oneHandedMode) {
                        KiebordPreferences.ONE_HANDED_LEFT -> "LEFT"
                        KiebordPreferences.ONE_HANDED_RIGHT -> "RIGHT"
                        else -> "OFF"
                    },
                    onOneHandedModeChange = { mode ->
                        if (!preferencesState.isFloatingMode) {
                            serviceScope.launch {
                                val prefMode = when (mode) {
                                    "LEFT" -> KiebordPreferences.ONE_HANDED_LEFT
                                    "RIGHT" -> KiebordPreferences.ONE_HANDED_RIGHT
                                    else -> KiebordPreferences.ONE_HANDED_OFF
                                }
                                preferencesRepo.updateOneHandedMode(prefMode)
                            }
                        }
                    },
                    isFloatingMode = preferencesState.isFloatingMode,
                    floatingWidthPortraitDp = preferencesState.floatingWidthPortraitDp,
                    floatingWidthLandscapeDp = preferencesState.floatingWidthLandscapeDp,
                    floatingHeightScalePortrait = preferencesState.floatingHeightScalePortrait,
                    floatingHeightScaleLandscape = preferencesState.floatingHeightScaleLandscape,
                    floatingOffsetRatioXPortrait = preferencesState.floatingOffsetRatioXPortrait,
                    floatingOffsetRatioYPortrait = preferencesState.floatingOffsetRatioYPortrait,
                    floatingOffsetRatioXLandscape = preferencesState.floatingOffsetRatioXLandscape,
                    floatingOffsetRatioYLandscape = preferencesState.floatingOffsetRatioYLandscape,
                    onFloatingModeChange = { enabled ->
                        serviceScope.launch {
                            if (enabled && preferencesState.oneHandedMode != KiebordPreferences.ONE_HANDED_OFF) {
                                preferencesRepo.updateOneHandedMode(KiebordPreferences.ONE_HANDED_OFF)
                            }
                            preferencesRepo.updateFloatingMode(enabled)
                        }
                    },
                    onFloatingSizeChange = { isLandscape, widthDp, heightScale ->
                        serviceScope.launch {
                            preferencesRepo.updateFloatingSize(isLandscape, widthDp, heightScale)
                        }
                    },
                    onFloatingPositionChange = { isLandscape, ratioX, ratioY ->
                        serviceScope.launch {
                            preferencesRepo.updateFloatingPosition(isLandscape, ratioX, ratioY)
                        }
                    },
                    onFloatingTouchableRegionChanged = { region ->
                        floatingTouchableRegionInWindow = region
                        window?.window?.decorView?.requestLayout()
                    },
                    onThemeToggle = ::openThemeSettings
                )
                }
            }
        }
        return composeView
    }

    override fun onWindowShown() {
        super.onWindowShown()
        lifecycleOwner.onStart()
        syncNavigationBarAppearance()
        window?.window?.decorView?.let { ViewCompat.requestApplyInsets(it) }
        val info = currentEditorInfoState ?: currentInputEditorInfo
        if (!InputModeResolver.isPasswordField(info)) {
            clipboardManager.syncFromSystemClipboard(this)
            serviceScope.launch {
                delay(150)
                clipboardManager.syncFromSystemClipboard(this@KiebordService)
            }
        } else {
            clipboardManager.purgeExpiredClips()
        }
    }

    private fun readTextBeforeCursorForVoice(length: Int): String? {
        if (length <= 0) return ""
        val ic = currentInputConnection ?: return null
        return try {
            ic.getTextBeforeCursor(length, 0)?.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun applyVoiceEdit(edit: VoiceTextEdit) {
        if (edit.isNoOp) return
        val ic = currentInputConnection ?: return
        isApplyingVoiceEdit = true
        try {
            ic.beginBatchEdit()
            try {
                ic.finishComposingText()
                if (edit.deleteBeforeCursor > 0) {
                    ic.deleteSurroundingText(edit.deleteBeforeCursor, 0)
                }
                if (edit.textToInsert.isNotEmpty()) {
                    ic.commitText(edit.textToInsert, 1)
                }
            } finally {
                ic.endBatchEdit()
            }
        } finally {
            isApplyingVoiceEdit = false
        }
    }

    private fun stopVoiceTypingSession() {
        if (::voiceInputManager.isInitialized && voiceInputManager.isListening) {
            voiceInputManager.stop()
        } else {
            voiceSessionTracker.reset()
        }
    }

    override fun onWindowHidden() {
        stopVoiceTypingSession()
        finishComposing()
        clearDeletionUndoHistory()
        super.onWindowHidden()
        navBarInsetBottomPx = 0
        lifecycleOwner.onStop()
    }

    override fun onFinishInput() {
        stopVoiceTypingSession()
        finishComposing()
        symbolModeAutoReturn.reset()
        sessionInitializedInOnStartInput = false
        hardwareForceExpandSoftKeyboard = false
        hardwareKeyProcessorInstance?.reset()
        super.onFinishInput()
    }

    private fun initializeInputSession(info: EditorInfo?, restarting: Boolean) {
        currentEditorInfoState = info
        // Never carry deleted text across editors/fields.
        clearDeletionUndoHistory()
        val isPass = InputModeResolver.isPasswordField(info)
        if (PredefinedLayouts.isBornoEasy(activeLayout.id) && !isPass) {
            val before = currentInputConnection?.getTextBeforeCursor(10, 0)?.toString() ?: ""
            updateBornoEasyStateFromText(before)
        }
        isSymbolsMode = false
        returnNumberLayout = null
        symbolModeAutoReturn.reset()
        if (!restarting) {
            shiftState = ShiftState.UNSHIFTED
            lastShiftTapTime = 0L
        }
        val availableMeta = layoutRepo.getAvailableLayouts().map { it.id }.toSet()
        val enabledIds = preferencesState.enabledLayoutIds.toList().filter { id ->
            id in availableMeta || id == KiebordPreferences.LAYOUT_AR_ARABIC
        }.ifEmpty { listOf(KiebordPreferences.LAYOUT_EN_QWERTY) }
        val cachedLayoutId = try {
            getSharedPreferences("kiebord_runtime", Context.MODE_PRIVATE)
                .getString("last_active_layout_id", null)
        } catch (_: Exception) { null }
        val resolvedLayoutId = when {
            cachedLayoutId != null && cachedLayoutId in enabledIds -> cachedLayoutId
            primaryAlphaLayout.id in enabledIds -> primaryAlphaLayout.id
            preferencesState.primaryLayoutId in enabledIds -> preferencesState.primaryLayoutId
            else -> enabledIds.first()
        }
        if (resolvedLayoutId != primaryAlphaLayout.id) {
            primaryAlphaLayout = layoutRepo.getLayout(resolvedLayoutId)
        }
        ensureLayoutProcessorInitialized(primaryAlphaLayout)
        val inputType = info?.inputType ?: 0
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val numberLayout = PredefinedLayouts.resolveNumberLayout(inputClass, variation)
        activeLayout = when {
            numberLayout != null -> numberLayout
            isPass && !isEnglishLayout(primaryAlphaLayout) -> {
                val enLayout = layoutRepo.getLayout(KiebordPreferences.LAYOUT_EN_QWERTY)
                ensureLayoutProcessorInitialized(enLayout)
                enLayout
            }
            else -> primaryAlphaLayout
        }
        if (!isPass) {
            updateAutoCapitalizationState(currentInputConnection, info)
        } else {
            shiftState = ShiftState.UNSHIFTED
        }
        getTransliterationManager().reset()
        clearComposingState()
        isSpacebarTrackpadActive = false
        isDeleteLongPressActive = false
        cursorMoveRecomposeJob?.cancel()
        cursorMoveRecomposeJob = null
        deleteRecomposeJob?.cancel()
        deleteRecomposeJob = null
        lastDeleteTapTimeMs = 0L
        suppressRecomposeUntilMs = 0L
        lastKnownSelStart = info?.initialSelStart ?: -1
        lastKnownSelEnd = info?.initialSelEnd ?: -1
        lastGestureCommittedWord = ""
        isGestureAlternativeActive = false
        lastSpaceTapTime = 0L
        lastAutoSpacePunctuationTime = 0L
        selectionAnchor = null
        selectionCursor = null
        hardwareKeyProcessorInstance?.reset()
        if (!isPass) {
            val recomposed = if (lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                recomposeWordAtCursor(currentInputConnection, lastKnownSelStart, lastKnownSelEnd)
            } else {
                recomposeWordAtCursor()
            }
            updateSuggestions(knownNotInWord = !recomposed && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd)
        } else {
            activeSuggestions = emptyList()
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        currentEditorInfoState = attribute
        sessionInitializedInOnStartInput = false
        if (::hardwareKeyboardDetector.isInitialized) {
            isHardwareKeyboardConnected = hardwareKeyboardDetector.refresh()
        }
        if (isHardwareKeyboardConnected) {
            initializeInputSession(attribute, restarting)
            sessionInitializedInOnStartInput = true
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!::voiceInputManager.isInitialized || !voiceInputManager.isListening) {
            voiceSessionTracker.reset()
        }
        if (KiebordPreferences.isAdaptiveTheme(preferencesState.theme)) {
            val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            colorScheme = com.codepotro.borno.theme.ThemeRepository.getInstance(this).getColorScheme(preferencesState.theme, this, isDark = isDark)
        }
        syncNavigationBarAppearance()
        val isPass = InputModeResolver.isPasswordField(info)
        if (!isPass) {
            clipboardManager.syncFromSystemClipboard(this)
        } else {
            clipboardManager.purgeExpiredClips()
        }
        window?.window?.decorView?.let { decorView ->
            lifecycleOwner.attachToView(decorView)
        }
        lifecycleOwner.onStart()
        inputSessionId++
        if (!sessionInitializedInOnStartInput) {
            initializeInputSession(info, restarting)
        }
        sessionInitializedInOnStartInput = false
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        lastKnownSelStart = newSelStart
        lastKnownSelEnd = newSelEnd
        if ((::voiceInputManager.isInitialized && voiceInputManager.isListening) || isApplyingVoiceEdit) {
            return
        }
        if (PredefinedLayouts.isBornoEasy(activeLayout.id) && composingBuffer.isEmpty()) {
            val before = currentInputConnection?.getTextBeforeCursor(10, 0)?.toString() ?: ""
            updateBornoEasyStateFromText(before)
        }
        val translitMgr = getTransliterationManager()
        val ic = currentInputConnection
        val info = currentEditorInfoState ?: currentInputEditorInfo
        val isPassOrPin = InputModeResolver.isPasswordField(info) ||
                InputModeResolver.isDirectCommit(info) ||
                PredefinedLayouts.isNumberLayout(activeLayout.id)

        if (isDeleteLongPressActive || isSwipeDeleting) {
            if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
                ic?.finishComposingText()
            }
            return
        }
        if (isSpacebarTrackpadActive || SystemClock.uptimeMillis() < suppressRecomposeUntilMs) {
            if (composingBuffer.isEmpty() && !translitMgr.isComposing && candidatesStart >= 0 && candidatesEnd > candidatesStart) {
                ic?.finishComposingText()
            }
            return
        }

        val isStaleSelectionCollapse = oldSelStart != oldSelEnd &&
                newSelStart == newSelEnd &&
                candidatesStart < 0 &&
                candidatesEnd < 0

        if (translitMgr.isComposing) {
            if (isStaleSelectionCollapse) {
                return
            }
            // For active phonetic/m17n transliteration, moving away from candidatesEnd commits it.
            val cursorMovedAway = candidatesStart < 0 ||
                    candidatesEnd < 0 ||
                    newSelStart != candidatesEnd ||
                    newSelEnd != candidatesEnd ||
                    newSelStart < candidatesStart ||
                    newSelEnd > candidatesEnd

            if (cursorMovedAway) {
                val wordToLearn = translitMgr.currentTransliteration.trim()
                if (canLearnFromCurrentEditor() && wordToLearn.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                    val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                    userDictionaryRepo.recordWord(wordToLearn, prevWord.takeIf { it.isNotBlank() }, prev2Word.takeIf { it.isNotBlank() })
                }

                translitMgr.reset()
                clearComposingState()
                lastGestureCommittedWord = ""
                isGestureAlternativeActive = false

                ic?.finishComposingText()
                if (!isPassOrPin) {
                    val collapsed = newSelStart == newSelEnd
                    val recomposed = if (collapsed) recomposeWordAtCursor(ic, newSelStart, newSelEnd) else false
                    if (shiftState != ShiftState.CAPS_LOCK) {
                        updateAutoCapitalizationState()
                    }
                    updateSuggestions(knownNotInWord = collapsed && !recomposed)
                } else {
                    activeSuggestions = emptyList()
                }
                return
            }
            return
        }

        if (composingBuffer.isNotEmpty()) {
            if (isStaleSelectionCollapse) {
                return
            }
            val cursorInsideComposing = newSelStart == newSelEnd &&
                    candidatesStart >= 0 &&
                    candidatesEnd > candidatesStart &&
                    newSelStart in candidatesStart..candidatesEnd

            if (cursorInsideComposing) {
                pendingComposingStart = -1
                pendingComposingEnd = -1
                pendingComposingSel = -1
                composingStartOffset = candidatesStart
                val spanLen = candidatesEnd - candidatesStart
                if (spanLen == composingBuffer.length) {
                    val newOffset = (newSelStart - candidatesStart).coerceIn(0, composingBuffer.length)
                    val offsetChanged = newOffset != composingCursorOffset
                    composingCursorOffset = newOffset
                    if (offsetChanged && !isPassOrPin && activeSuggestions.isEmpty()) {
                        updateSuggestions()
                    }
                    return
                }
                // Composing span length changed externally; re-sync with editor text.
                clearComposingState()
                if (!isPassOrPin) {
                    val recomposed = recomposeWordAtCursor(ic, newSelStart, newSelEnd)
                    updateSuggestions(knownNotInWord = !recomposed)
                }
                return
            }

            // Guard against in-flight onUpdateSelection(-1, -1) callbacks or editors that
            // don't echo candidatesStart back after setComposingRegion.
            if (newSelStart == newSelEnd && candidatesStart < 0 && candidatesEnd < 0) {
                if (pendingComposingStart >= 0 && newSelStart == pendingComposingSel) {
                    return
                }
                val composingEndOffset = composingStartOffset + composingBuffer.length
                if (composingStartOffset >= 0 && newSelStart in composingStartOffset..composingEndOffset) {
                    composingCursorOffset = (newSelStart - composingStartOffset).coerceIn(0, composingBuffer.length)
                    if (pendingComposingStart < 0) {
                        val ok = try {
                            ic?.setComposingRegion(composingStartOffset, composingEndOffset) ?: false
                        } catch (_: Exception) {
                            false
                        }
                        if (ok) {
                            pendingComposingStart = composingStartOffset
                            pendingComposingEnd = composingEndOffset
                            pendingComposingSel = newSelStart
                        }
                    }
                    if (!isPassOrPin && activeSuggestions.isEmpty()) {
                        updateSuggestions()
                    }
                    return
                }
            }

            // Cursor moved outside the active composing region, selection became non-empty,
            // or the host editor invalidated the composing span.
            val wordToLearn = BengaliBstiEngine.cleanPending(composingBuffer.toString()).trim()
            if (canLearnFromCurrentEditor() && wordToLearn.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                userDictionaryRepo.recordWord(wordToLearn, prevWord.takeIf { it.isNotBlank() }, prev2Word.takeIf { it.isNotBlank() })
            }

            clearComposingState()
            lastGestureCommittedWord = ""
            isGestureAlternativeActive = false

            val collapsed = newSelStart == newSelEnd
            var recomposed = false
            ic?.beginBatchEdit()
            try {
                if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
                    ic?.finishComposingText()
                }
                if (!isPassOrPin && collapsed) {
                    recomposed = recomposeWordAtCursor(ic, newSelStart, newSelEnd)
                }
            } finally {
                ic?.endBatchEdit()
            }
            if (!isPassOrPin) {
                if (shiftState != ShiftState.CAPS_LOCK) {
                    updateAutoCapitalizationState()
                }
                updateSuggestions(knownNotInWord = collapsed && !recomposed)
            } else {
                activeSuggestions = emptyList()
            }
            return
        }

        if (isGestureAlternativeActive && lastGestureCommittedWord.isNotEmpty()) {
            val textBefore = ic?.getTextBeforeCursor(lastGestureCommittedWord.length + 1, 0)?.toString() ?: ""
            if (textBefore.endsWith(lastGestureCommittedWord)) {
                return
            } else {
                isGestureAlternativeActive = false
                lastGestureCommittedWord = ""
            }
        }
        if (!isPassOrPin) {
            val collapsed = newSelStart == newSelEnd
            val recomposed = if (collapsed) recomposeWordAtCursor(ic, newSelStart, newSelEnd) else false
            if (shiftState != ShiftState.CAPS_LOCK) {
                updateAutoCapitalizationState()
            }
            updateSuggestions(knownNotInWord = collapsed && !recomposed)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        isSpacebarTrackpadActive = false
        isDeleteLongPressActive = false
        cursorMoveRecomposeJob?.cancel()
        cursorMoveRecomposeJob = null
        deleteRecomposeJob?.cancel()
        deleteRecomposeJob = null
        lastDeleteTapTimeMs = 0L
        suppressRecomposeUntilMs = 0L
        finishComposing()
        symbolModeAutoReturn.reset()
        lastKnownSelStart = -1
        lastKnownSelEnd = -1
        clearDeletionUndoHistory()
        super.onFinishInputView(finishingInput)
        if (::voiceInputManager.isInitialized) {
            voiceInputManager.stop()
        }
        voiceSessionTracker.reset()
        lastGestureCommittedWord = ""
        isGestureAlternativeActive = false
        lastSpaceTapTime = 0L
        lastAutoSpacePunctuationTime = 0L
        selectionAnchor = null
        selectionCursor = null
        activeSuggestions = emptyList()
        if (finishingInput) {
            lifecycleOwner.onStop()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::hardwareKeyboardDetector.isInitialized) {
            hardwareKeyboardDetector.stop()
        }
        hardwareKeyProcessorInstance?.reset()
        hardwareKeyProcessorInstance = null
        if (::voiceInputManager.isInitialized) {
            voiceInputManager.destroy()
        }
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.removePrimaryClipChangedListener(clipboardListener)
        } catch (_: Exception) {}
        serviceScope.cancel()
        lifecycleOwner.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        userDictionaryRepo.trimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        userDictionaryRepo.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    private fun switchLayoutRelative(forward: Boolean) {
        val available = layoutRepo.getAvailableLayouts().map { it.id }.toSet()
        val enabledList = preferencesState.enabledLayoutIds.toList().filter { id ->
            id in available || id == KiebordPreferences.LAYOUT_AR_ARABIC
        }.ifEmpty { listOf(KiebordPreferences.LAYOUT_EN_QWERTY) }
        if (enabledList.size <= 1) return
        val currentIndex = enabledList.indexOf(primaryAlphaLayout.id).let { if (it >= 0) it else 0 }
        val nextIndex = if (forward) {
            (currentIndex + 1) % enabledList.size
        } else {
            (currentIndex - 1 + enabledList.size) % enabledList.size
        }
        switchToLayout(enabledList[nextIndex])
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (isInputViewShown && preferencesState.volumeKeyGesturesEnabled) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    when (preferencesState.volumeKeyGestureAction) {
                        KiebordPreferences.VOLUME_ACTION_MOVE_CURSOR -> {
                            handleTextAction(TextAction.MOVE_LEFT, isSelecting = false)
                            return true
                        }
                        KiebordPreferences.VOLUME_ACTION_SWITCH_LAYOUT -> {
                            if (event?.repeatCount == 0) {
                                switchLayoutRelative(forward = false)
                            }
                            return true
                        }
                    }
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    when (preferencesState.volumeKeyGestureAction) {
                        KiebordPreferences.VOLUME_ACTION_MOVE_CURSOR -> {
                            handleTextAction(TextAction.MOVE_RIGHT, isSelecting = false)
                            return true
                        }
                        KiebordPreferences.VOLUME_ACTION_SWITCH_LAYOUT -> {
                            if (event?.repeatCount == 0) {
                                switchLayoutRelative(forward = true)
                            }
                            return true
                        }
                    }
                }
            }
        }
        if (event != null && event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD) {
            if (getOrCreateHardwareKeyProcessor().onKeyDown(keyCode, event)) {
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (isInputViewShown && preferencesState.volumeKeyGesturesEnabled) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                return true
            }
        }
        val hwProcessor = hardwareKeyProcessorInstance
        if (hwProcessor != null && event != null && event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD) {
            if (hwProcessor.onKeyUp(keyCode, event)) {
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun exitSymbolsModeToPrimaryLayout() {
        if (!isSymbolsMode) return
        isSymbolsMode = false
        symbolModeAutoReturn.onExitSymbolsMode()
        val targetNumberLayout = returnNumberLayout
        returnNumberLayout = null
        if (targetNumberLayout != null) {
            activeLayout = targetNumberLayout
            shiftState = ShiftState.UNSHIFTED
            activeSuggestions = emptyList()
            return
        }
        activeLayout = primaryAlphaLayout
        updateAutoCapitalizationState()
        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        if (InputModeResolver.isPasswordField(editorInfo)) {
            activeSuggestions = emptyList()
        } else {
            updateSuggestions()
        }
    }

    fun switchToLayout(layoutId: String) {
        finishComposing()
        returnNumberLayout = null
        isBornoEasyKarMode = false
        bornoEasyTypedCluster = ""
        shiftState = ShiftState.UNSHIFTED
        lastShiftTapTime = 0L
        primaryAlphaLayout = layoutRepo.getLayout(layoutId)
        ensureLayoutProcessorInitialized(primaryAlphaLayout)
        activeLayout = if (!isSymbolsMode) {
            primaryAlphaLayout
        } else {
            PredefinedLayouts.resolveSymbolsLayout(primaryAlphaLayout)
        }
        updateAutoCapitalizationState()
        try {
            getSharedPreferences("kiebord_runtime", Context.MODE_PRIVATE)
                .edit()
                .putString("last_active_layout_id", layoutId)
                .apply()
        } catch (_: Exception) {}
        serviceScope.launch {
            preferencesRepo.updatePrimaryLayoutId(layoutId)
        }
        serviceScope.launch(Dispatchers.IO) {
            ensureLanguagePackActive(primaryAlphaLayout)
        }
        updateSuggestions()
    }

    private fun getMainActivityClass(): Class<*> {
        return runCatching {
            Class.forName("${packageName}.MainActivity")
        }.getOrNull() ?: Class.forName("com.codepotro.borno.kiebord.MainActivity")
    }

    fun openLanguagesSettings() {
        try {
            val intent = Intent(this, getMainActivityClass()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("navigate_to", "layouts")
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    fun openThemeSettings() {
        try {
            val intent = Intent(this, getMainActivityClass()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("navigate_to", "themes")
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun pasteImageClip(entry: ClipboardEntry) {
        val file = clipboardManager.imageFile(entry)
        finishComposing()
        lastGestureCommittedWord = ""
        isGestureAlternativeActive = false
        if (file == null) {
            Toast.makeText(this, "That image is no longer available", Toast.LENGTH_SHORT).show()
            return
        }
        serviceScope.launch {
            ImageCommitHelper.commitImageFile(
                context = this@KiebordService,
                inputConnectionProvider = { currentInputConnection },
                editorInfoProvider = { currentInputEditorInfo ?: currentEditorInfoState },
                file = file,
                mimeType = entry.mimeType ?: "image/png",
                label = "Image",
                markSelfCopied = { uri -> clipboardManager.markSelfCopiedImageUri(uri) }
            )
            updateSuggestions()
        }
    }

    private fun shareImageClip(entry: ClipboardEntry) {
        val file = clipboardManager.imageFile(entry) ?: return
        ImageCommitHelper.shareImageFile(
            context = this,
            file = file,
            mimeType = entry.mimeType ?: "image/png",
            label = "Share image"
        )
    }

    private fun pasteScreenshot(screenshot: ScreenshotItem) {
        finishComposing()
        lastGestureCommittedWord = ""
        isGestureAlternativeActive = false
        serviceScope.launch {
            ImageCommitHelper.commitImageUri(
                context = this@KiebordService,
                inputConnectionProvider = { currentInputConnection },
                editorInfoProvider = { currentInputEditorInfo ?: currentEditorInfoState },
                uri = screenshot.uri,
                mimeType = screenshot.mimeType,
                label = "Screenshot",
                nameHint = "screenshot-${screenshot.mediaStoreId}-${screenshot.dateAddedSeconds}",
                markSelfCopied = { uri -> clipboardManager.markSelfCopiedImageUri(uri) }
            )
            updateSuggestions()
        }
    }

    private fun pinScreenshot(screenshot: ScreenshotItem) {
        serviceScope.launch {
            // Pinning is the one place screenshot bytes are copied into
            // private clipboard storage, so the pin survives gallery edits.
            val entry = clipboardManager.importImage(
                openStream = { contentResolver.openInputStream(screenshot.uri) },
                mimeType = screenshot.mimeType,
                source = ClipboardEntrySource.SCREENSHOT,
                isPinned = true
            )
            Toast.makeText(
                this@KiebordService,
                if (entry != null) "Screenshot pinned to clipboard" else "Couldn't pin that screenshot",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun shareScreenshot(screenshot: ScreenshotItem) {
        ImageCommitHelper.shareImageUri(
            context = this,
            uri = screenshot.uri,
            mimeType = screenshot.mimeType,
            label = "Share screenshot"
        )
    }

    fun openQuickPhrasesSettings() {
        try {
            val intent = Intent(this, getMainActivityClass()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("navigate_to", "quick_phrases")
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    fun openClipboardSettings() {
        try {
            val intent = Intent(this, getMainActivityClass()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("navigate_to", "clipboard")
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun resolvePersonalDictLanguage(): String = when {
        isBanglaLayout(activeLayout) -> com.codepotro.borno.data.dictionary.PersonalDictionaryEntry.LANG_BN
        isEnglishLayout(activeLayout) -> com.codepotro.borno.data.dictionary.PersonalDictionaryEntry.LANG_EN
        else -> com.codepotro.borno.data.dictionary.PersonalDictionaryEntry.LANG_ALL
    }

    fun openPersonalDictionaryForMapping(word: String) {
        val cleanWord = word.trim()
        if (cleanWord.isEmpty()) return
        try {
            val intent = Intent(this, getMainActivityClass()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("navigate_to", "personal_dictionary")
                putExtra("prefill_phrase", cleanWord)
                putExtra("prefill_language", resolvePersonalDictLanguage())
                putExtra("focus_shortcut", true)
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    fun openInputMethodPicker() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        } catch (_: Exception) {}
    }

    private fun clearComposingState() {
        composingBuffer.clear()
        composingCursorOffset = 0
        composingStartOffset = -1
        pendingComposingStart = -1
        pendingComposingEnd = -1
        pendingComposingSel = -1
    }

    private fun isComposingAllowedForCurrentEditor(): Boolean {
        if (isSymbolsMode || PredefinedLayouts.isNumberLayout(activeLayout.id)) return false
        val info = currentEditorInfoState ?: currentInputEditorInfo
        if (InputModeResolver.isPasswordField(info) || InputModeResolver.isDirectCommit(info)) return false
        return true
    }

    private fun isRecomposableWordChar(c: Char): Boolean {
        return when {
            activeLayout.id == "bn_probhat" || activeLayout.processor == "bn_fixed" -> isBengaliChar(c.toString())
            activeLayout.id == "bn_easy" -> isBengaliChar(c.toString()) || c == '\u200C' || c == '\u200D'
            isPhoneticEnglishMode() ->
                isLatinChar(c) || isBengaliChar(c.toString()) || c == '\u200C' || c == '\u200D'
            isTransliterationLayout() && isBanglaLayout(activeLayout) ->
                isBengaliChar(c.toString()) || c == '\u200C' || c == '\u200D'
            else -> isComposingLetter(c.toString(), activeLayout)
        }
    }

    private fun recomposeWordAtCursor(
        ic: InputConnection? = currentInputConnection,
        selStart: Int? = null,
        selEnd: Int? = null
    ): Boolean {
        if ((::voiceInputManager.isInitialized && voiceInputManager.isListening) || isApplyingVoiceEdit) return false
        if (isDeleteLongPressActive || isSwipeDeleting || isSpacebarTrackpadActive || SystemClock.uptimeMillis() < suppressRecomposeUntilMs) return false
        if (ic == null || !isComposingAllowedForCurrentEditor()) return false
        if (selStart != null && selEnd != null && selStart != selEnd) return false
        if (selStart == null || selEnd == null) {
            if (!ic.getSelectedText(0).isNullOrEmpty()) return false
        }
        if (isTransliterationLayout() && getTransliterationManager().isComposing) return false

        // Fetch text around cursor AND absolute cursor offset atomically so setComposingRegion
        // can never be misaligned with a stale selStart/lastKnownSelStart (which would underline
        // spaces/wrong characters and corrupt the sentence on edit/delete).
        var textBefore: String? = null
        var textAfter: String? = null
        var cursorPos = -1

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val surrounding = try { ic.getSurroundingText(64, 64, 0) } catch (_: Exception) { null }
            if (surrounding != null) {
                val sStart = surrounding.selectionStart
                val sEnd = surrounding.selectionEnd
                val sText = surrounding.text
                if (sStart != sEnd) return false
                if (sStart >= 0 && sStart <= sText.length && surrounding.offset >= 0) {
                    textBefore = sText.subSequence(0, sStart).toString()
                    textAfter = sText.subSequence(sStart, sText.length).toString()
                    cursorPos = surrounding.offset + sStart
                }
            }
        }

        if (textBefore == null || textAfter == null || cursorPos < 0) {
            val ext = try { ic.getExtractedText(ExtractedTextRequest(), 0) } catch (_: Exception) { null }
            val extText = ext?.text
            if (ext != null && extText != null) {
                if (ext.selectionStart != ext.selectionEnd) return false
                val relCursor = ext.selectionStart
                if (relCursor >= 0 && relCursor <= extText.length && ext.startOffset >= 0) {
                    textBefore = extText.subSequence((relCursor - 64).coerceAtLeast(0), relCursor).toString()
                    textAfter = extText.subSequence(relCursor, (relCursor + 64).coerceAtMost(extText.length)).toString()
                    cursorPos = ext.startOffset + relCursor
                }
            }
        }

        // Never guess a composing region when the editor cannot report an atomic cursor position.
        if (textBefore == null || textAfter == null || cursorPos < 0) return false

        val around = ComposingWordUtils.extractWordAroundCursor(textBefore, textAfter, ::isRecomposableWordChar)
            ?: return false
        if (around.charsBeforeCursor <= 0) return false
        if (cursorPos < around.charsBeforeCursor) return false

        val wordStart = cursorPos - around.charsBeforeCursor
        val wordEnd = cursorPos + around.charsAfterCursor
        lastKnownSelStart = cursorPos
        lastKnownSelEnd = cursorPos

        if (composingBuffer.toString() == around.word && composingStartOffset == wordStart) {
            composingCursorOffset = around.charsBeforeCursor
            return true
        }

        val ok = try {
            ic.setComposingRegion(wordStart, wordEnd)
        } catch (_: Exception) {
            false
        }
        if (ok) {
            composingBuffer.clear()
            composingBuffer.append(around.word)
            composingCursorOffset = around.charsBeforeCursor
            composingStartOffset = wordStart
            pendingComposingStart = wordStart
            pendingComposingEnd = wordEnd
            pendingComposingSel = cursorPos
            return true
        }
        return false
    }

    private fun syncComposingTextToEditor(ic: InputConnection, newText: String, newCursorOffset: Int) {
        if (newText.isEmpty()) {
            ic.setComposingText("", 1)
            ic.finishComposingText()
            clearComposingState()
            return
        }
        composingBuffer.clear()
        composingBuffer.append(newText)
        composingCursorOffset = newCursorOffset.coerceIn(0, newText.length)
        if (composingCursorOffset == newText.length || composingStartOffset < 0) {
            ic.setComposingText(newText, 1)
        } else {
            val targetCursor = composingStartOffset + composingCursorOffset
            ic.beginBatchEdit()
            ic.setComposingText(newText, 1)
            ic.setSelection(targetCursor, targetCursor)
            ic.endBatchEdit()
        }
    }

    private fun finishComposing() {
        val ic = currentInputConnection
        val translitMgr = getTransliterationManager()
        var wasComposing = false
        if (translitMgr.isComposing) {
            val word = translitMgr.currentTransliteration.trim()
            // Personal roman -> Bangla learning: if the committed word
            // came from a ranked/promoted candidate rather than the
            // literal conversion, remember this spelling for next time.
            val rawInput = translitMgr.currentRawInput.trim()
            if (canLearnFromCurrentEditor() &&
                preferencesState.bornoRememberSuggestionChoice &&
                activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO &&
                rawInput.length > BornoSuggestionChoiceRepository.MIN_RAW_LENGTH &&
                word.isNotEmpty() && word != rawInput &&
                ::bornoSuggestionChoiceRepo.isInitialized
            ) {
                val literal = if (NativeEngine.isAvailable()) {
                    NativeEngine.transliterate(activeLayout.id, rawInput)
                } else rawInput
                if (word != literal) {
                    bornoSuggestionChoiceRepo.recordChoice(rawInput, word)
                }
            }
            if (canLearnFromCurrentEditor() && word.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                userDictionaryRepo.recordWord(word, prevWord.takeIf { it.isNotBlank() }, prev2Word.takeIf { it.isNotBlank() })
            }
            translitMgr.reset()
            wasComposing = true
        }
        if (composingBuffer.isNotEmpty()) {
            val word = composingBuffer.toString().trim()
            val clean = BengaliBstiEngine.cleanPending(word)
            if (canLearnFromCurrentEditor() && clean.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                userDictionaryRepo.recordWord(clean, prevWord.takeIf { it.isNotBlank() }, prev2Word.takeIf { it.isNotBlank() })
            }
            if (composingBuffer.contains("\u200B")) {
                ic?.setComposingText(clean, 1)
            }
            clearComposingState()
            wasComposing = true
        }
        if (wasComposing) {
            ic?.finishComposingText()
        }
    }

    private val audioManager: android.media.AudioManager? by lazy(LazyThreadSafetyMode.NONE) {
        getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
    }

    private val vibratorService: Vibrator? by lazy(LazyThreadSafetyMode.NONE) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private val clickVibrationEffect: VibrationEffect? by lazy(LazyThreadSafetyMode.NONE) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else null
    }

    private var cachedOneShotStrength: Int = -1
    private var cachedOneShotEffect: VibrationEffect? = null

    private fun performKeyFeedback(key: KeyDef? = null) {
        if (preferencesState.soundOnKeypress) {
            try {
                val soundEffect = when (key?.type) {
                    KeyType.DELETE -> android.media.AudioManager.FX_KEYPRESS_DELETE
                    KeyType.SPACE -> android.media.AudioManager.FX_KEYPRESS_SPACEBAR
                    KeyType.ACTION -> android.media.AudioManager.FX_KEYPRESS_RETURN
                    else -> android.media.AudioManager.FX_KEYPRESS_STANDARD
                }
                val volume = (preferencesState.soundVolume / 100f).coerceIn(0.01f, 1.0f)
                audioManager?.playSoundEffect(soundEffect, volume)
            } catch (_: Exception) {}
        }
        if (!preferencesState.vibrateOnKeypress) return
        try {
            if (preferencesState.vibrationType == KiebordPreferences.VIBRATION_TYPE_HAPTIC) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    clickVibrationEffect?.let { vibratorService?.vibrate(it) }
                } else {
                    window?.window?.decorView?.performHapticFeedback(
                        HapticFeedbackConstants.KEYBOARD_TAP,
                        HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                    )
                }
            } else {
                // Vibration mode: duration and amplitude scaled by vibrationStrength
                val strength = preferencesState.vibrationStrength
                val durationMs = (10L + (strength * 30L / 100L)).coerceIn(5L, 60L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val effect = if (cachedOneShotStrength == strength && cachedOneShotEffect != null) {
                        cachedOneShotEffect!!
                    } else {
                        val amplitude = (strength * 255 / 100).coerceIn(1, 255)
                        VibrationEffect.createOneShot(durationMs, amplitude).also {
                            cachedOneShotStrength = strength
                            cachedOneShotEffect = it
                        }
                    }
                    vibratorService?.vibrate(effect)
                } else {
                    @Suppress("DEPRECATION")
                    vibratorService?.vibrate(durationMs)
                }
            }
        } catch (_: Exception) {
            try {
                window?.window?.decorView?.performHapticFeedback(
                    HapticFeedbackConstants.KEYBOARD_TAP,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
            } catch (_: Exception) {}
        }
    }

    private fun handleKeyTap(key: KeyDef) {
        isSpacebarTrackpadActive = false
        isDeleteLongPressActive = false
        cursorMoveRecomposeJob?.cancel()
        cursorMoveRecomposeJob = null
        deleteRecomposeJob?.cancel()
        deleteRecomposeJob = null
        suppressRecomposeUntilMs = 0L
        if (::voiceInputManager.isInitialized && voiceInputManager.isListening) {
            voiceInputManager.stop()
        }
        if (key.icon == "script_toggle") {
            // অ toggle: commit the current word in the old script, then flip
            // output script without changing layout (Desh-style).
            finishComposing()
            phoneticEnglishMode = !phoneticEnglishMode
            val english = phoneticEnglishMode
            serviceScope.launch { preferencesRepo.updatePhoneticEnglishOutput(english) }
            updateSuggestions()
            return
        }
        val ic = currentInputConnection ?: return

        if (key.type != KeyType.DELETE) {
            lastGestureCommittedWord = ""
            isGestureAlternativeActive = false
            lastDeleteTapTimeMs = 0L
            // Typing between deletions breaks the coalescing run; the entry
            // itself stays undoable until its context no longer matches.
            deletionUndoStack.sealTop()
        }
        if (key.type != KeyType.SPACE) {
            lastSpaceTapTime = 0L
            lastAutoSpacePunctuationTime = 0L
        }
        if (key.type != KeyType.SHIFT) {
            lastShiftTapTime = 0L
        }

        when (key.type) {
            KeyType.CHARACTER -> {
                deletionUndoAvailabilityState = null
                val effectiveShift = when {
                    !activeLayout.hasShiftKey() || isDedicatedNumberKey(key) -> ShiftState.UNSHIFTED
                    else -> shiftState
                }
                val initialShiftState = shiftState
                val text = key.textToCommit(effectiveShift)
                symbolModeAutoReturn.onCharacterTyped(isSymbolsMode && activeLayout.isSymbolsLayout(), text)

                val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
                val isPass = InputModeResolver.isPasswordField(editorInfo)
                val isDirect = isPass || PredefinedLayouts.isNumberLayout(activeLayout.id) ||
                        (InputModeResolver.isDirectCommit(editorInfo) && !isTransliterationLayout())

                if (isDirect) {
                    composingBuffer.clear()
                    try {
                        if (editorInfo?.inputType == InputType.TYPE_NULL) {
                            for (c in text) sendKeyChar(c)
                        } else {
                            ic.beginBatchEdit()
                            ic.commitText(text, 1)
                            ic.endBatchEdit()
                        }
                    } catch (_: Exception) {
                        try {
                            for (c in text) sendKeyChar(c)
                        } catch (_: Exception) {}
                    }
                    if (initialShiftState == ShiftState.ONE_SHOT && shiftState == ShiftState.ONE_SHOT) {
                        if (!shouldAutoCapitalize() || !isSentenceTerminator(text)) {
                            shiftState = ShiftState.UNSHIFTED
                        }
                    }
                    activeSuggestions = emptyList()
                    return
                }

                when {
                    isTransliterationLayout() && !isPhoneticEnglishMode() -> {
                        if (isTransliterableChar(text) || isBengaliOrModifier(text) || isExtraCompositionChar(text)) {
                            val translitMgr = getTransliterationManager()
                            ic.beginBatchEdit()
                            try {
                                if (!translitMgr.isComposing && composingBuffer.isNotEmpty()) {
                                    ic.finishComposingText()
                                    clearComposingState()
                                }
                                if (!translitMgr.isComposing && shouldRemoveSpaceBeforePunctuation(text)) {
                                    val textBefore = ic.getTextBeforeCursor(1, 0)
                                    if (textBefore != null && textBefore.endsWith(" ")) {
                                        ic.deleteSurroundingText(1, 0)
                                    }
                                }
                                translitMgr.handleCharacter(text)
                            } finally {
                                ic.endBatchEdit()
                            }
                        } else {
                            val translitMgr = getTransliterationManager()
                            val word = translitMgr.currentTransliteration.trim().trimEnd { isPunctuationChar(it) }
                            if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && !activeLayout.noLearnedWords && !primaryAlphaLayout.noLearnedWords &&
                                translitMgr.isComposing && word.length >= UserDictionaryRepository.MIN_LEARN_LENGTH
                            ) {
                                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                                userDictionaryRepo.recordWord(word, prevWord, prev2Word)
                            }
                            finishComposing()
                            commitCharacterWithPunctuationHandling(ic, text)
                        }
                    }
                    // English and other alphabetic / extension layouts
                    isPhoneticEnglishMode() || (!isBanglaLayout() && !PredefinedLayouts.isNumberLayout(activeLayout.id) && !activeLayout.isSymbolsLayout()) -> {
                        if (InputModeResolver.isDirectCommit(editorInfo)) {
                            finishComposing()
                            commitCharacterWithPunctuationHandling(ic, text)
                        } else if (isComposingLetter(text, activeLayout)) {
                            if (composingBuffer.isEmpty() || composingCursorOffset == composingBuffer.length) {
                                composingBuffer.append(text)
                                composingCursorOffset = composingBuffer.length
                                ic.setComposingText(composingBuffer.toString(), 1)
                            } else {
                                val (updated, newOffset) = ComposingWordUtils.insertAtCursor(
                                    composingBuffer.toString(),
                                    composingCursorOffset,
                                    text
                                )
                                syncComposingTextToEditor(ic, updated, newOffset)
                            }
                        } else {
                            val word = composingBuffer.toString().trim()
                            if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && word.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                                userDictionaryRepo.recordWord(word, prevWord, prev2Word)
                            }
                            finishComposing()
                            commitCharacterWithPunctuationHandling(ic, text)
                        }
                    }
                    // Bengali Probhat layout
                    activeLayout.id == "bn_probhat" -> {
                        if (isBengaliChar(text)) {
                            if (composingBuffer.isEmpty() || composingCursorOffset == composingBuffer.length) {
                                composingBuffer.append(text)
                                composingCursorOffset = composingBuffer.length
                                ic.setComposingText(composingBuffer.toString(), 1)
                            } else {
                                val (updated, newOffset) = ComposingWordUtils.insertAtCursor(
                                    composingBuffer.toString(),
                                    composingCursorOffset,
                                    text
                                )
                                syncComposingTextToEditor(ic, updated, newOffset)
                            }
                        } else {
                            val word = composingBuffer.toString().trim()
                            if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && word.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                                userDictionaryRepo.recordWord(word, prevWord, prev2Word)
                            }
                            finishComposing()
                            commitCharacterWithPunctuationHandling(ic, text)
                        }
                    }
                    // Bengali Borno Easy layout
                    activeLayout.id == "bn_easy" -> {
                        if (isBornoEasyKarMode && key.commitText == "") {
                            // Key 0 in Kar mode tapped -> inherent vowel confirmed, no kar added
                            isBornoEasyKarMode = false
                            bornoEasyTypedCluster = ""
                        } else if (isBengaliChar(text) || text == "\u200C" || text == "\u200D") {
                            if (composingBuffer.isEmpty() || composingCursorOffset == composingBuffer.length) {
                                composingBuffer.append(text)
                                composingCursorOffset = composingBuffer.length
                                ic.setComposingText(composingBuffer.toString(), 1)
                                updateBornoEasyStateFromText(composingBuffer.toString())
                            } else {
                                val (updated, newOffset) = ComposingWordUtils.insertAtCursor(
                                    composingBuffer.toString(),
                                    composingCursorOffset,
                                    text
                                )
                                syncComposingTextToEditor(ic, updated, newOffset)
                                updateBornoEasyStateFromText(updated.substring(0, newOffset))
                            }
                        } else {
                            val word = composingBuffer.toString().trim()
                            if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && word.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                                userDictionaryRepo.recordWord(word, prevWord, prev2Word)
                            }
                            finishComposing()
                            commitCharacterWithPunctuationHandling(ic, text)
                            isBornoEasyKarMode = false
                            bornoEasyTypedCluster = ""
                        }
                    }
                    // Bengali National (BSTI) layout
                    activeLayout.processor == "bn_fixed" -> {
                        if (isBengaliChar(text)) {
                            if (composingBuffer.isEmpty() || composingCursorOffset == composingBuffer.length) {
                                composingBuffer.append(text)
                                val isTraditional = preferencesState.traditionalMode
                                val transformed = if (text == "র্" && isTraditional) {
                                    BengaliBstiEngine.applyRephReordering(composingBuffer.toString())
                                } else {
                                    var res = composingBuffer.toString()
                                    var idx = 0
                                    val isMacro = text.length > 1
                                    while (idx < text.length) {
                                        val cp = text.codePointAt(idx)
                                        res = BengaliBstiEngine.applyBstiRules(res, cp, isTraditional, isMacro)
                                        idx += Character.charCount(cp)
                                    }
                                    res
                                }
                                composingBuffer.clear()
                                composingBuffer.append(transformed)
                                composingCursorOffset = composingBuffer.length
                                ic.setComposingText(composingBuffer.toString(), 1)
                            } else {
                                val (updated, newOffset) = ComposingWordUtils.insertAtCursor(
                                    composingBuffer.toString(),
                                    composingCursorOffset,
                                    text
                                )
                                syncComposingTextToEditor(ic, updated, newOffset)
                            }
                        } else {
                            val cleanWord = BengaliBstiEngine.cleanPending(composingBuffer.toString().trim())
                            if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && cleanWord.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                                val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                                userDictionaryRepo.recordWord(cleanWord, prevWord, prev2Word)
                            }
                            finishComposing()
                            commitCharacterWithPunctuationHandling(ic, text)
                        }
                    }
                    // Other layouts (Symbols, etc.)
                    else -> {
                        val word = composingBuffer.toString().trim()
                        if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && word.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                            val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                            userDictionaryRepo.recordWord(word, prevWord, prev2Word)
                        }
                        finishComposing()
                        commitCharacterWithPunctuationHandling(ic, text)
                    }
                }

                // If in one-shot shift mode, revert to unshifted after one character (unless a sentence terminator just set ONE_SHOT)
                if (initialShiftState == ShiftState.ONE_SHOT && shiftState == ShiftState.ONE_SHOT) {
                    if (!shouldAutoCapitalize() || !isSentenceTerminator(text)) {
                        shiftState = ShiftState.UNSHIFTED
                    }
                }

                updateSuggestions()
            }
            KeyType.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                val isDoubleTap = (now - lastShiftTapTime) <= 350L
                shiftState = when {
                    shiftState == ShiftState.CAPS_LOCK -> {
                        lastShiftTapTime = 0L
                        ShiftState.UNSHIFTED
                    }
                    shiftState == ShiftState.ONE_SHOT && isDoubleTap -> {
                        lastShiftTapTime = 0L
                        ShiftState.CAPS_LOCK
                    }
                    shiftState == ShiftState.ONE_SHOT -> {
                        lastShiftTapTime = now
                        ShiftState.UNSHIFTED
                    }
                    else -> {
                        lastShiftTapTime = now
                        ShiftState.ONE_SHOT
                    }
                }
                if (activeLayout.hasShiftKey() &&
                    !isTransliterationLayout() &&
                    composingBuffer.isEmpty() &&
                    !getTransliterationManager().isComposing &&
                    rawNextWordPredictions.isNotEmpty()
                ) {
                    nextWordManualShiftActive = true
                    refreshNextWordSuggestionCasing()
                }
            }
            KeyType.DELETE -> {
                if (shiftState == ShiftState.ONE_SHOT) {
                    shiftState = ShiftState.UNSHIFTED
                }
                val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
                val isPass = InputModeResolver.isPasswordField(editorInfo)
                val isDirect = isPass || InputModeResolver.isDirectCommit(editorInfo) || PredefinedLayouts.isNumberLayout(activeLayout.id)

                val selectedText = ic.getSelectedText(0)
                if (!selectedText.isNullOrEmpty()) {
                    val capture = prepareDeletionCapture(
                        ic, selectedText.toString(),
                        DeletionUndoStack.Kind.SELECTION, restoreSelection = true
                    )
                    symbolModeAutoReturn.onBulkDelete()
                    val translitMgr = getTransliterationManager()
                    if (translitMgr.isComposing) {
                        translitMgr.reset()
                    }
                    if (composingBuffer.isNotEmpty()) {
                        clearComposingState()
                    }
                    suppressRecomposeUntilMs = SystemClock.uptimeMillis() + 250L
                    ic.finishComposingText()
                    ic.commitText("", 1)
                    recordDeletionCapture(capture)
                    activeSuggestions = emptyList()
                    return
                }

                if (!isPass && isTransliterationLayout() && handleTransliterationDeleteWithCapture(ic)) {
                    if (!isDirect) updateSuggestions() else activeSuggestions = emptyList()
                    return
                }

                if (isDirect) {
                    composingBuffer.clear()
                    try {
                        DirectDeleteHelper.deleteBeforeCursor(
                            ic = ic,
                            editorInfo = editorInfo,
                            isPasswordField = isPass,
                            isNumberLayout = PredefinedLayouts.isNumberLayout(activeLayout.id),
                            isDirectCommit = true
                        )
                    } catch (_: Exception) {
                        try {
                            sendNavKeyEvent(ic, KeyEvent.KEYCODE_DEL, isSelecting = false)
                        } catch (_: Exception) {}
                    }
                    activeSuggestions = emptyList()
                    symbolModeAutoReturn.onDelete(isSymbolsMode && activeLayout.isSymbolsLayout())
                    return
                }

                if (lastGestureCommittedWord.isNotEmpty()) {
                    val capture = prepareDeletionCapture(
                        ic, lastGestureCommittedWord, DeletionUndoStack.Kind.BACKWARD
                    )
                    val deleted = ic.deleteSurroundingText(lastGestureCommittedWord.length, 0)
                    if (deleted) recordDeletionCapture(capture)
                    lastGestureCommittedWord = ""
                    isGestureAlternativeActive = false
                    updateSuggestions()
                    return
                }
                if (isTransliterationLayout() && handleTransliterationDeleteWithCapture(ic)) {
                    updateSuggestions()
                    return
                }
                // If composing in English, Bengali Probhat or National
                if (composingBuffer.isNotEmpty()) {
                    val deletion = ComposingWordUtils.deleteBeforeCursor(
                        composingBuffer.toString(),
                        composingCursorOffset
                    )
                    if (deletion != null) {
                        lastDeleteTapTimeMs = SystemClock.uptimeMillis()
                        val (updated, newOffset) = deletion
                        val deletedChunk = composingBuffer.substring(
                            newOffset,
                            composingCursorOffset.coerceIn(newOffset, composingBuffer.length)
                        )
                        syncComposingTextToEditor(ic, updated, newOffset)
                        // Zero-width markers are not editor-visible; skip those.
                        if (deletedChunk.contains('\u200B')) {
                            deletionUndoStack.sealTop()
                        } else {
                            recordComposingDeletion(ic, deletedChunk)
                        }
                        if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
                            updateBornoEasyStateFromText(
                                if (composingBuffer.isNotEmpty()) {
                                    composingBuffer.substring(0, composingCursorOffset.coerceIn(0, composingBuffer.length))
                                } else ""
                            )
                        }
                        updateSuggestions()
                        return
                    }
                    // Cursor is at offset 0 of the composing word: finish composing and delete before word.
                    finishComposing()
                }

                val nowMs = SystemClock.uptimeMillis()
                val isRapidDeleteTap = (nowMs - lastDeleteTapTimeMs) < 180L
                lastDeleteTapTimeMs = nowMs

                val textBefore = ic.getTextBeforeCursor(16, 0)
                val deleteLen = if (!textBefore.isNullOrEmpty()) EmojiSearchCatalog.getDeleteLengthBeforeCursor(textBefore) else 1
                val capture = if (!textBefore.isNullOrEmpty() && deleteLen <= textBefore.length) {
                    prepareDeletionCapture(
                        ic, textBefore.takeLast(deleteLen).toString(),
                        DeletionUndoStack.Kind.BACKWARD
                    )
                } else {
                    null
                }
                val deleted = ic.deleteSurroundingText(deleteLen, 0)
                // Only record when the editor confirmed the deletion; the
                // KEYCODE_DEL fallback below is unverified and not captured.
                if (deleted) recordDeletionCapture(capture)
                symbolModeAutoReturn.onDelete(isSymbolsMode && activeLayout.isSymbolsLayout())
                if (deleted && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    lastKnownSelStart = (lastKnownSelStart - deleteLen).coerceAtLeast(0)
                    lastKnownSelEnd = lastKnownSelStart
                }
                if (!deleted && (InputModeResolver.isDirectCommit(editorInfo) || editorInfo?.inputType == InputType.TYPE_NULL)) {
                    sendNavKeyEvent(ic, KeyEvent.KEYCODE_DEL, isSelecting = false)
                }
                if (isRapidDeleteTap) {
                    activeSuggestions = emptyList()
                    suppressRecomposeUntilMs = nowMs + 180L
                    deleteRecomposeJob?.cancel()
                    deleteRecomposeJob = serviceScope.launch {
                        kotlinx.coroutines.delay(180L)
                        if (isDeleteLongPressActive) return@launch
                        suppressRecomposeUntilMs = 0L
                        val currentIc = currentInputConnection ?: return@launch
                        if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
                            val before = currentIc.getTextBeforeCursor(10, 0)?.toString() ?: ""
                            updateBornoEasyStateFromText(before)
                        }
                        val recomposed = recomposeWordAtCursor(currentIc, lastKnownSelStart, lastKnownSelEnd)
                        if (shiftState != ShiftState.CAPS_LOCK) {
                            updateAutoCapitalizationState()
                        }
                        updateSuggestions(knownNotInWord = !recomposed)
                    }
                } else {
                    if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
                        val before = ic.getTextBeforeCursor(10, 0)?.toString() ?: ""
                        updateBornoEasyStateFromText(before)
                    }
                    val recomposed = recomposeWordAtCursor(ic)
                    if (shiftState != ShiftState.CAPS_LOCK) {
                        updateAutoCapitalizationState()
                    }
                    updateSuggestions(knownNotInWord = !recomposed)
                }
            }
            KeyType.ACTION -> {
                finishComposing()
                if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
                    isBornoEasyKarMode = false
                    bornoEasyTypedCluster = ""
                }
                val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
                val isPass = InputModeResolver.isPasswordField(editorInfo)
                val isDirect = isPass || InputModeResolver.isDirectCommit(editorInfo) || PredefinedLayouts.isNumberLayout(activeLayout.id)

                val visual = ActionKeyResolver.resolve(editorInfo, shiftState)
                if (visual.isAction) {
                    val actionIdToPerform = if (editorInfo?.actionId != 0 && editorInfo?.actionId != null) {
                        editorInfo.actionId
                    } else {
                        visual.actionId
                    }
                    val handled = ic.performEditorAction(actionIdToPerform)
                    if (!handled && actionIdToPerform == EditorInfo.IME_ACTION_UNSPECIFIED) {
                        sendKeyChar('\n')
                    }
                } else {
                    sendKeyChar('\n')
                    if (shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                        shiftState = ShiftState.ONE_SHOT
                    }
                }
                if (isDirect) {
                    activeSuggestions = emptyList()
                } else {
                    updateSuggestions()
                }
            }
            KeyType.SPACE -> {
                val shouldExitSymbolsOnSpace = symbolModeAutoReturn.shouldReturnToAlphaOnSpace(
                    isSymbolsMode && activeLayout.isSymbolsLayout()
                )
                val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
                val isPass = InputModeResolver.isPasswordField(editorInfo)
                val isDirect = isPass || PredefinedLayouts.isNumberLayout(activeLayout.id) ||
                        (InputModeResolver.isDirectCommit(editorInfo) && !(isTransliterationLayout() && getTransliterationManager().isComposing))

                if (isDirect) {
                    composingBuffer.clear()
                    try {
                        if (editorInfo?.inputType == InputType.TYPE_NULL) {
                            sendKeyChar(' ')
                        } else {
                            ic.beginBatchEdit()
                            ic.commitText(" ", 1)
                            ic.endBatchEdit()
                        }
                    } catch (_: Exception) {
                        try { sendKeyChar(' ') } catch (_: Exception) {}
                    }
                    lastSpaceTapTime = SystemClock.uptimeMillis()
                    activeSuggestions = emptyList()
                    if (shouldExitSymbolsOnSpace) {
                        exitSymbolsModeToPrimaryLayout()
                    }
                    return
                }

                if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
                    isBornoEasyKarMode = false
                    bornoEasyTypedCluster = ""
                }
                val translitMgr = getTransliterationManager()
                if (translitMgr.isComposing) {
                    val raw = translitMgr.currentRawInput
                    val shortcutMatch = if (raw.isNotBlank()) {
                        personalDictionaryRepo.getShortcutMatches(raw, "bn").firstOrNull()?.word
                    } else null
                    val committed = shortcutMatch ?: translitMgr.currentTransliteration
                    val cleanCommitted = committed.trim().trimEnd { isPunctuationChar(it) }
                    if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && !activeLayout.noLearnedWords && !primaryAlphaLayout.noLearnedWords &&
                        cleanCommitted.length >= UserDictionaryRepository.MIN_LEARN_LENGTH
                    ) {
                        val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                        userDictionaryRepo.recordWord(cleanCommitted, prevWord.takeIf { it.isNotBlank() }, prev2Word.takeIf { it.isNotBlank() })
                    }
                    ic.commitText(committed + " ", 1)
                    translitMgr.reset()
                    lastSpaceTapTime = SystemClock.uptimeMillis()
                } else if (composingBuffer.isNotEmpty()) {
                    if (composingCursorOffset < composingBuffer.length) {
                        // Mid-word space splits the word at the cursor without replacing the whole word.
                        ic.beginBatchEdit()
                        try {
                            finishComposing()
                            ic.commitText(" ", 1)
                        } finally {
                            ic.endBatchEdit()
                        }
                        lastSpaceTapTime = SystemClock.uptimeMillis()
                    } else {
                        val raw = composingBuffer.toString()
                        val config = resolveSuggestionConfig(activeLayout)
                        val shortcutMatch = personalDictionaryRepo.getShortcutMatches(raw, config.dictLang).firstOrNull()?.word
                        val committed = shortcutMatch ?: BengaliBstiEngine.cleanPending(raw)
                        val cleanCommitted = committed.trim()
                        if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && cleanCommitted.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                            val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                            userDictionaryRepo.recordWord(cleanCommitted, prevWord.takeIf { it.isNotBlank() }, prev2Word.takeIf { it.isNotBlank() })
                        }
                        ic.commitText(committed + " ", 1)
                        clearComposingState()
                        lastSpaceTapTime = SystemClock.uptimeMillis()
                    }
                } else {
                    val now = SystemClock.uptimeMillis()

                    // If user reflexively presses space right after auto-spaced punctuation, consume redundant space tap
                    if (lastAutoSpacePunctuationTime > 0L && (now - lastAutoSpacePunctuationTime) < 1500L) {
                        val textBefore = ic.getTextBeforeCursor(2, 0)
                        if (textBefore != null && textBefore.endsWith(" ")) {
                            lastAutoSpacePunctuationTime = 0L
                            lastSpaceTapTime = now
                            if (shouldExitSymbolsOnSpace) {
                                exitSymbolsModeToPrimaryLayout()
                            } else {
                                updateSuggestions()
                            }
                            return
                        }
                    }
                    lastAutoSpacePunctuationTime = 0L

                    val isDoubleSpace = preferencesState.doubleSpacePeriod &&
                            !activeLayout.noDoubleSpacePeriod &&
                            !primaryAlphaLayout.noDoubleSpacePeriod &&
                            !isUrlOrCodeField() &&
                            (now - lastSpaceTapTime <= 500L)

                    if (isDoubleSpace) {
                        val textBefore = ic.getTextBeforeCursor(2, 0)
                        if (textBefore != null && textBefore.endsWith(" ") && textBefore.length >= 2 &&
                            !textBefore[textBefore.length - 2].isWhitespace() &&
                            !isPunctuationChar(textBefore[textBefore.length - 2])
                        ) {
                            ic.deleteSurroundingText(1, 0)
                            val puncToInsert = if (isBanglaLayout(activeLayout)) "। " else ". "
                            ic.commitText(puncToInsert, 1)
                            if (shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                                shiftState = ShiftState.ONE_SHOT
                            }
                            lastSpaceTapTime = 0L
                            if (shouldExitSymbolsOnSpace) {
                                exitSymbolsModeToPrimaryLayout()
                            } else {
                                updateSuggestions()
                            }
                            return
                        }
                    }

                    // Auto-capitalization if previous character was sentence-ending punctuation
                    val textBefore = ic.getTextBeforeCursor(1, 0)
                    ic.commitText(" ", 1)
                    lastSpaceTapTime = now
                    if (shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED && textBefore != null) {
                        val lastChar = textBefore.lastOrNull()
                        if (lastChar != null && isSentenceTerminatorChar(lastChar)) {
                            shiftState = ShiftState.ONE_SHOT
                        }
                    }
                }
                if (shouldExitSymbolsOnSpace) {
                    exitSymbolsModeToPrimaryLayout()
                } else {
                    updateSuggestions()
                }
            }
            KeyType.SYMBOLS -> {
                finishComposing()
                when (key.label) {
                    "?123", "?১২৩", "*#", "* #" -> {
                        if (!isSymbolsMode) {
                            if (PredefinedLayouts.isNumberLayout(activeLayout.id)) {
                                returnNumberLayout = activeLayout
                            } else {
                                returnNumberLayout = null
                                primaryAlphaLayout = activeLayout
                            }
                            isSymbolsMode = true
                            symbolModeAutoReturn.onEnterSymbolsMode()
                        }
                        activeLayout = PredefinedLayouts.resolveSymbolsLayout(primaryAlphaLayout)
                    }
                    "=\\<", "=<" -> {
                        if (!isSymbolsMode) {
                            symbolModeAutoReturn.onEnterSymbolsMode()
                        }
                        isSymbolsMode = true
                        activeLayout = primaryAlphaLayout.effectiveMoreSymbolsLayout() ?: PredefinedLayouts.SymbolsMore
                    }
                    "ABC" -> {
                        isSymbolsMode = false
                        symbolModeAutoReturn.onExitSymbolsMode()
                        val targetNumberLayout = returnNumberLayout
                        returnNumberLayout = null
                        if (targetNumberLayout != null) {
                            activeLayout = targetNumberLayout
                            shiftState = ShiftState.UNSHIFTED
                        } else {
                            activeLayout = primaryAlphaLayout
                            updateAutoCapitalizationState()
                        }
                    }
                    else -> {
                        if (isSymbolsMode || PredefinedLayouts.isNumberLayout(activeLayout.id)) {
                            isSymbolsMode = false
                            returnNumberLayout = null
                            symbolModeAutoReturn.onExitSymbolsMode()
                            activeLayout = primaryAlphaLayout
                            updateAutoCapitalizationState()
                        } else {
                            returnNumberLayout = null
                            primaryAlphaLayout = activeLayout
                            isSymbolsMode = true
                            symbolModeAutoReturn.onEnterSymbolsMode()
                            activeLayout = PredefinedLayouts.resolveSymbolsLayout(primaryAlphaLayout)
                        }
                    }
                }
                if (isSymbolsMode || PredefinedLayouts.isNumberLayout(activeLayout.id)) {
                    activeSuggestions = emptyList()
                } else {
                    serviceScope.launch {
                        updateSuggestions()
                    }
                }
            }
            KeyType.SWITCH_LANGUAGE -> {
                val availableMeta = layoutRepo.getAvailableLayouts().map { it.id }.toSet()
                val enabledIds = preferencesState.enabledLayoutIds.toList().filter { id ->
                    id in availableMeta || id == KiebordPreferences.LAYOUT_AR_ARABIC
                }.ifEmpty { listOf(KiebordPreferences.LAYOUT_EN_QWERTY) }

                if (enabledIds.size > 1) {
                    val currentIndex = enabledIds.indexOf(primaryAlphaLayout.id)
                    val nextIndex = if (currentIndex >= 0) (currentIndex + 1) % enabledIds.size else 0
                    val nextId = enabledIds[nextIndex]
                    switchToLayout(nextId)
                }
            }
            KeyType.EMOJI -> {
                // Handled in KeyboardRootView
            }
            KeyType.MORE_KEYS -> {
                // Secondary popups
            }
        }
    }

    private fun handleKeyLongPress(key: KeyDef) {
        if (key.type == KeyType.SWITCH_LANGUAGE || key.type == KeyType.EMOJI || key.icon == "script_toggle") {
            return
        }
        if (key.type == KeyType.SPACE) {
            return
        }
        if (key.type == KeyType.DELETE) {
            handleLongPressDelete()
            return
        }
        val ic = currentInputConnection ?: return
        val currentShiftState = if (!activeLayout.hasShiftKey() || isDedicatedNumberKey(key)) ShiftState.UNSHIFTED else shiftState
        val currentMoreKeys = key.moreKeys(currentShiftState)
        val currentFlickUp = key.flickUp(currentShiftState)
        val charToInsert = when {
            currentMoreKeys.isNotEmpty() -> currentMoreKeys.first()
            !currentFlickUp.isNullOrEmpty() -> currentFlickUp
            key.type == KeyType.CHARACTER -> key.textToCommit(currentShiftState)
            else -> ""
        }
        if (charToInsert.isEmpty()) return

        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        val isPass = InputModeResolver.isPasswordField(editorInfo)
        val isDirect = isPass || PredefinedLayouts.isNumberLayout(activeLayout.id) ||
                (InputModeResolver.isDirectCommit(editorInfo) && !isTransliterationLayout())
        if (isDirect) {
            finishComposing()
            try {
                if (editorInfo?.inputType == InputType.TYPE_NULL) {
                    for (c in charToInsert) sendKeyChar(c)
                } else {
                    ic.beginBatchEdit()
                    ic.commitText(charToInsert, 1)
                    ic.endBatchEdit()
                }
            } catch (_: Exception) {
                try { for (c in charToInsert) sendKeyChar(c) } catch (_: Exception) {}
            }
            activeSuggestions = emptyList()
            return
        }

        if (isTransliterationLayout() && !isPhoneticEnglishMode() && (isTransliterableChar(charToInsert) || isBengaliOrModifier(charToInsert) || isExtraCompositionChar(charToInsert))) {
            val translitMgr = getTransliterationManager()
            ic.beginBatchEdit()
            try {
                if (!translitMgr.isComposing && composingBuffer.isNotEmpty()) {
                    ic.finishComposingText()
                    clearComposingState()
                }
                if (!translitMgr.isComposing && shouldRemoveSpaceBeforePunctuation(charToInsert)) {
                    val textBefore = ic.getTextBeforeCursor(1, 0)
                    if (textBefore != null && textBefore.endsWith(" ")) {
                        ic.deleteSurroundingText(1, 0)
                    }
                }
                translitMgr.handleCharacter(charToInsert)
            } finally {
                ic.endBatchEdit()
            }
        } else {
            finishComposing()
            commitCharacterWithPunctuationHandling(ic, charToInsert)
        }
        updateSuggestions()
    }

    // ---------------------------------------------------------------------
    // Undo deletion
    //
    // Capture model: every deletion path that removes committed text first
    // calls prepareDeletionCapture() (reads and verifies the text about to be
    // deleted plus its surrounding context), performs the deletion, and only
    // then recordDeletionCapture()s it. Composing-word deletions are captured
    // from the editor-visible text diff (see recordComposingDeletion): undo
    // finishes composing and inserts the chunk back at the cursor, which
    // restores the visible text even though the raw composing buffer is not
    // resurrected. Password / number / TYPE_NULL fields are never captured.
    //
    // Triggers: swipe right from backspace (mirror of swipe-left selective
    // delete), the transient Undo pill for batch-like deletions, and the
    // toolbar/drawer Undo action (which falls back to the editor's own undo
    // when Kiebord has nothing recorded).
    // ---------------------------------------------------------------------

    private fun isUndoDeletionAvailableForCurrentEditor(): Boolean {
        if (!preferencesState.undoDeletionEnabled) return false
        val info = currentEditorInfoState ?: currentInputEditorInfo
        if (InputModeResolver.isPasswordField(info)) return false
        if (info?.inputType == InputType.TYPE_NULL) return false
        if (PredefinedLayouts.isNumberLayout(activeLayout.id)) return false
        return true
    }

    private fun clearDeletionUndoHistory() {
        deletionUndoStack.clear()
        deletionUndoAvailabilityState = null
    }

    /**
     * Publishes the transient Undo/Redo pill state. The pill only appears for
     * batch-like deletions (selection, word/swipe/fast delete, a coalesced
     * run of at least [undoPillMinChars] chars) so it does not flash on
     * every single backspace tap; smaller deletions are still undoable via
     * swipe-right and the toolbar. Redo always shows, since it follows an
     * explicit undo.
     */
    private fun publishDeletionUndoAvailability(canRedo: Boolean) {
        val entry = if (canRedo) deletionUndoStack.peekRedo() else deletionUndoStack.peekUndo()
        val showPill = entry != null &&
            (canRedo || entry.kind == DeletionUndoStack.Kind.SELECTION || entry.text.length >= undoPillMinChars)
        deletionUndoAvailabilityState = if (showPill && entry != null) {
            DeletionUndoAvailability(
                text = entry.text,
                canRedo = canRedo,
                revision = ++deletionUndoRevision
            )
        } else {
            null
        }
    }

    /**
     * Reads and verifies the text about to be deleted. Returns null when the
     * deletion must not be captured (feature off, sensitive field, or the
     * editor does not report the expected text, in which case recording it
     * could restore text that was never deleted).
     */
    private fun prepareDeletionCapture(
        ic: InputConnection,
        deletedText: String,
        kind: DeletionUndoStack.Kind,
        restoreSelection: Boolean = false
    ): DeletionUndoStack.Entry? {
        if (!isUndoDeletionAvailableForCurrentEditor()) return null
        if (deletedText.isEmpty() || deletedText.length > DeletionUndoStack.DEFAULT_MAX_ENTRY_CHARS) return null
        val contextChars = DeletionUndoStack.CONTEXT_CHARS
        val beforeContext: String
        val afterContext: String
        val cursorAfterDeletion: Int
        when (kind) {
            DeletionUndoStack.Kind.BACKWARD -> {
                val beforeFull = ic.getTextBeforeCursor(contextChars + deletedText.length, 0)?.toString()
                    ?: return null
                if (!beforeFull.endsWith(deletedText)) return null
                beforeContext = beforeFull.dropLast(deletedText.length).takeLast(contextChars)
                afterContext = ic.getTextAfterCursor(contextChars, 0)?.toString() ?: ""
                cursorAfterDeletion = if (lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    (lastKnownSelStart - deletedText.length).coerceAtLeast(0)
                } else {
                    -1
                }
            }
            DeletionUndoStack.Kind.FORWARD -> {
                val afterFull = ic.getTextAfterCursor(contextChars + deletedText.length, 0)?.toString()
                    ?: return null
                if (!afterFull.startsWith(deletedText)) return null
                beforeContext = ic.getTextBeforeCursor(contextChars, 0)?.toString() ?: ""
                afterContext = afterFull.drop(deletedText.length).take(contextChars)
                cursorAfterDeletion = if (lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    lastKnownSelStart
                } else {
                    -1
                }
            }
            DeletionUndoStack.Kind.SELECTION -> {
                if (ic.getSelectedText(0)?.toString() != deletedText) return null
                beforeContext = ic.getTextBeforeCursor(contextChars, 0)?.toString() ?: ""
                afterContext = ic.getTextAfterCursor(contextChars, 0)?.toString() ?: ""
                cursorAfterDeletion = if (lastKnownSelStart >= 0) lastKnownSelStart else -1
            }
        }
        val nowMs = SystemClock.uptimeMillis()
        return DeletionUndoStack.Entry(
            text = deletedText,
            kind = kind,
            beforeContext = beforeContext,
            afterContext = afterContext,
            cursorAfterDeletion = cursorAfterDeletion,
            restoreSelection = restoreSelection,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
            isSealed = kind == DeletionUndoStack.Kind.SELECTION
        )
    }

    private fun recordDeletionCapture(
        entry: DeletionUndoStack.Entry?,
        forceCoalesce: Boolean = false
    ) {
        if (entry == null) return
        if (deletionUndoStack.record(entry, forceCoalesce)) {
            publishDeletionUndoAvailability(canRedo = false)
        }
    }

    /**
     * Records a deletion inside the composing word, after it happened.
     * Contexts are read from the editor in its post-deletion state;
     * [DeletionUndoStack.Entry.cursorAfterDeletion] stays -1 so coalescing
     * uses context chaining (selection callbacks may lag rapid taps).
     */
    private fun recordComposingDeletion(ic: InputConnection, deletedText: String) {
        if (!isUndoDeletionAvailableForCurrentEditor() || deletedText.isEmpty() ||
            deletedText.length > DeletionUndoStack.DEFAULT_MAX_ENTRY_CHARS
        ) {
            deletionUndoStack.sealTop()
            return
        }
        val nowMs = SystemClock.uptimeMillis()
        recordDeletionCapture(
            DeletionUndoStack.Entry(
                text = deletedText,
                kind = DeletionUndoStack.Kind.BACKWARD,
                beforeContext = ic.getTextBeforeCursor(DeletionUndoStack.CONTEXT_CHARS, 0)?.toString() ?: "",
                afterContext = ic.getTextAfterCursor(DeletionUndoStack.CONTEXT_CHARS, 0)?.toString() ?: "",
                createdAtMs = nowMs,
                updatedAtMs = nowMs
            )
        )
    }

    /**
     * Transliteration backspace with capture. Only captured when the visible
     * composing text shrank by a pure suffix deletion (the common case);
     * reshaping/autocorrect rewrites are sealed instead of guessed at.
     * Returns true when the transliteration manager handled the delete.
     */
    private fun handleTransliterationDeleteWithCapture(ic: InputConnection): Boolean {
        val translitMgr = getTransliterationManager()
        if (!translitMgr.isComposing) return false
        val oldText = translitMgr.currentTransliteration
        if (!translitMgr.handleDelete()) return false
        val newText = translitMgr.currentTransliteration
        if (oldText.length > newText.length && oldText.startsWith(newText)) {
            recordComposingDeletion(ic, oldText.drop(newText.length))
        } else {
            deletionUndoStack.sealTop()
        }
        return true
    }

    /**
     * Restores the most recently deleted chunk at the cursor, but only when
     * the surrounding context still matches what was recorded. On mismatch
     * the history is stale (typing, cursor move, app-side edit) and is
     * discarded instead of inserting text at a guessed position.
     */
    private fun handleUndoDeletion(): Boolean {
        if (!isUndoDeletionAvailableForCurrentEditor()) {
            clearDeletionUndoHistory()
            return false
        }
        val entry = deletionUndoStack.peekUndo() ?: return false
        val ic = currentInputConnection ?: return false
        // Commit any composing/recomposed word first so the context check and
        // the insert operate on committed text only.
        finishComposing()
        lastGestureCommittedWord = ""
        isGestureAlternativeActive = false
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            clearDeletionUndoHistory()
            return false
        }
        val textBefore = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
        val textAfter = ic.getTextAfterCursor(64, 0)?.toString() ?: ""
        if (!DeletionUndoStack.matchesContext(entry, textBefore, textAfter)) {
            clearDeletionUndoHistory()
            return false
        }
        suppressRecomposeUntilMs = SystemClock.uptimeMillis() + 250L
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            ic.commitText(entry.text, 1)
            if (entry.restoreSelection) {
                val start = when {
                    entry.cursorAfterDeletion >= 0 -> entry.cursorAfterDeletion
                    lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd -> lastKnownSelStart
                    else -> -1
                }
                if (start >= 0) {
                    ic.setSelection(start, start + entry.text.length)
                }
            }
        } finally {
            ic.endBatchEdit()
        }
        deletionUndoStack.popUndo()
        publishDeletionUndoAvailability(canRedo = true)
        updateSuggestions()
        return true
    }

    /** Re-deletes the chunk restored by [handleUndoDeletion], when still present. */
    private fun handleRedoDeletion(): Boolean {
        if (!isUndoDeletionAvailableForCurrentEditor()) {
            clearDeletionUndoHistory()
            return false
        }
        val entry = deletionUndoStack.peekRedo() ?: return false
        val ic = currentInputConnection ?: return false
        finishComposing()
        lastGestureCommittedWord = ""
        isGestureAlternativeActive = false
        val selectedText = ic.getSelectedText(0)?.toString()
        val textBefore = ic.getTextBeforeCursor(entry.text.length + DeletionUndoStack.CONTEXT_CHARS, 0)?.toString() ?: ""
        val textAfter = ic.getTextAfterCursor(DeletionUndoStack.CONTEXT_CHARS, 0)?.toString() ?: ""
        suppressRecomposeUntilMs = SystemClock.uptimeMillis() + 250L
        val deleted = when {
            selectedText == entry.text -> {
                ic.commitText("", 1)
                true
            }
            selectedText.isNullOrEmpty() &&
                textBefore.endsWith(entry.text) &&
                textAfter.startsWith(entry.afterContext) -> {
                ic.deleteSurroundingText(entry.text.length, 0)
            }
            else -> false
        }
        if (!deleted) {
            clearDeletionUndoHistory()
            return false
        }
        deletionUndoStack.popRedo()
        publishDeletionUndoAvailability(canRedo = false)
        updateSuggestions()
        return true
    }

    private var isSwipeDeleting = false
    private var swipeDeleteInitialCursor = -1
    private var swipeDeleteInitialText = ""

    private fun handleDeleteSwipeMove(deltaX: Float) {
        val ic = currentInputConnection ?: return
        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        if (InputModeResolver.isPasswordField(editorInfo) || PredefinedLayouts.isNumberLayout(activeLayout.id)) {
            return
        }
        if (!isSwipeDeleting) {
            isSwipeDeleting = true
            finishComposing()
            val req = ExtractedTextRequest().apply { token = 0; flags = 0 }
            val ext = ic.getExtractedText(req, 0)
            swipeDeleteInitialCursor = ext?.let { it.startOffset + it.selectionEnd } ?: -1
            swipeDeleteInitialText = ic.getTextBeforeCursor(1024, 0)?.toString() ?: ""
        }

        val absDistance = (-deltaX).coerceAtLeast(0f)
        val density = resources.displayMetrics.density
        val textLen = swipeDeleteInitialText.length

        val charsToSelect = if (preferencesState.selectiveDeleteMode == KiebordPreferences.DELETE_MODE_WORD) {
            val stepPx = 28f * density
            val wordsToSelect = (absDistance / stepPx).toInt().coerceAtLeast(0)
            var idx = textLen
            var wordsFound = 0
            while (idx > 0 && wordsFound < wordsToSelect) {
                while (idx > 0 && swipeDeleteInitialText[idx - 1].isWhitespace()) {
                    idx--
                }
                while (idx > 0 && !swipeDeleteInitialText[idx - 1].isWhitespace()) {
                    idx--
                }
                wordsFound++
            }
            textLen - idx
        } else {
            val stepPx = 11f * density
            (absDistance / stepPx).toInt().coerceIn(0, textLen)
        }

        if (swipeDeleteInitialCursor != -1) {
            val cur = swipeDeleteInitialCursor.coerceIn(0, textLen)
            val start = (cur - charsToSelect).coerceIn(0, textLen)
            ic.setSelection(start, cur)
        } else {
            val start = (textLen - charsToSelect).coerceIn(0, textLen)
            ic.setSelection(start, textLen)
        }
    }

    private fun handleDeleteSwipeEnd() {
        val ic = currentInputConnection ?: return
        if (isSwipeDeleting) {
            isSwipeDeleting = false
            val translitMgr = getTransliterationManager()
            if (translitMgr.isComposing) {
                translitMgr.reset()
            }
            if (composingBuffer.isNotEmpty()) {
                clearComposingState()
            }
            val selectedText = ic.getSelectedText(0)?.toString()
            if (!selectedText.isNullOrEmpty()) {
                val capture = prepareDeletionCapture(
                    ic, selectedText,
                    DeletionUndoStack.Kind.SELECTION, restoreSelection = true
                )
                symbolModeAutoReturn.onBulkDelete()
                suppressRecomposeUntilMs = SystemClock.uptimeMillis() + 250L
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    ic.commitText("", 1)
                } finally {
                    ic.endBatchEdit()
                }
                recordDeletionCapture(capture)
            }
            activeSuggestions = emptyList()
        }
    }

    private fun handleDeleteSwipeCancel() {
        val ic = currentInputConnection ?: return
        if (isSwipeDeleting) {
            isSwipeDeleting = false
            val textLen = swipeDeleteInitialText.length
            if (swipeDeleteInitialCursor != -1) {
                val cur = swipeDeleteInitialCursor.coerceIn(0, textLen)
                ic.setSelection(cur, cur)
            } else {
                ic.setSelection(textLen, textLen)
            }
        }
    }
    private fun handleFastDelete() {
        val ic = currentInputConnection ?: return
        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        if (InputModeResolver.isPasswordField(editorInfo) || PredefinedLayouts.isNumberLayout(activeLayout.id)) {
            return
        }
        finishComposing()

        val textBefore = ic.getTextBeforeCursor(6144, 0)?.toString() ?: ""
        val selectedText = ic.getSelectedText(0)?.toString()

        val textToDelete = if (!selectedText.isNullOrEmpty()) {
            selectedText
        } else {
            textBefore
        }

        if (textToDelete.isNotEmpty()) {
            // deleteSurroundingText removes text before the cursor/selection
            // start, so capture that chunk (identical to textToDelete when
            // nothing is selected).
            val chunkBeforeCursor = textBefore.takeLast(textToDelete.length)
            val capture = if (chunkBeforeCursor.length == textToDelete.length) {
                prepareDeletionCapture(ic, chunkBeforeCursor, DeletionUndoStack.Kind.BACKWARD)
            } else {
                null
            }
            symbolModeAutoReturn.onBulkDelete()
            val deleted = ic.deleteSurroundingText(textToDelete.length, 0)
            ic.finishComposingText()
            if (deleted) recordDeletionCapture(capture)
        }

        if (isTransliterationLayout()) {
            getTransliterationManager().reset()
        }
        clearComposingState()
        lastGestureCommittedWord = ""
        updateSuggestions()
    }

    private fun handleLongPressDelete() {
        val ic = currentInputConnection ?: return

        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        var shouldPerformDirectDelete = false
        ic.beginBatchEdit()
        try {
            if (!isDeleteLongPressActive) {
                isDeleteLongPressActive = true
                cursorMoveRecomposeJob?.cancel()
                cursorMoveRecomposeJob = null
                deleteRecomposeJob?.cancel()
                deleteRecomposeJob = null
                suppressRecomposeUntilMs = 0L
            }

            // Always ensure no composing buffer or editor underline remains while hold-deleting
            val translitMgr = getTransliterationManager()
            if (translitMgr.isComposing) {
                translitMgr.reset()
            }
            if (composingBuffer.isNotEmpty()) {
                if (composingBuffer.contains("\u200B")) {
                    ic.setComposingText(BengaliBstiEngine.cleanPending(composingBuffer.toString()), 1)
                }
                clearComposingState()
            }
            ic.finishComposingText()
            if (activeSuggestions.isNotEmpty()) {
                activeSuggestions = emptyList()
            }

            // 1. If text is highlighted / selected, delete the whole selection first
            val selectedText = ic.getSelectedText(0)
            if (!selectedText.isNullOrEmpty()) {
                val capture = prepareDeletionCapture(
                    ic, selectedText.toString(),
                    DeletionUndoStack.Kind.SELECTION, restoreSelection = true
                )
                ic.commitText("", 1)
                recordDeletionCapture(capture)
                return
            }

            // 2. Gesture-committed word
            if (lastGestureCommittedWord.isNotEmpty()) {
                val capture = prepareDeletionCapture(
                    ic, lastGestureCommittedWord, DeletionUndoStack.Kind.BACKWARD
                )
                val deleted = ic.deleteSurroundingText(lastGestureCommittedWord.length, 0)
                if (deleted) recordDeletionCapture(capture, forceCoalesce = true)
                lastGestureCommittedWord = ""
                isGestureAlternativeActive = false
                return
            }

            shouldPerformDirectDelete = true
        } finally {
            ic.endBatchEdit()
        }

        if (shouldPerformDirectDelete) {
            val isPass = InputModeResolver.isPasswordField(editorInfo)
            val isNumLayout = PredefinedLayouts.isNumberLayout(activeLayout.id)
            val textBefore = ic.getTextBeforeCursor(16, 0)
            val expectedDeleteLen = if (!textBefore.isNullOrEmpty()) {
                EmojiSearchCatalog.getDeleteLengthBeforeCursor(textBefore)
            } else {
                0
            }
            val capture = if (!textBefore.isNullOrEmpty() && expectedDeleteLen in 1..textBefore.length) {
                prepareDeletionCapture(
                    ic, textBefore.takeLast(expectedDeleteLen).toString(),
                    DeletionUndoStack.Kind.BACKWARD
                )
            } else {
                null
            }
            val deletedCount = DirectDeleteHelper.deleteBeforeCursor(
                ic = ic,
                editorInfo = editorInfo,
                isPasswordField = isPass,
                isNumberLayout = isNumLayout,
                isDirectCommit = isPass || isNumLayout || InputModeResolver.isDirectCommit(editorInfo)
            )
            symbolModeAutoReturn.onDelete(isSymbolsMode && activeLayout.isSymbolsLayout())
            // One hold = one undo unit, however long it lasts.
            recordDeletionCapture(capture?.truncatedToDeletedCount(deletedCount), forceCoalesce = true)
            if (deletedCount > 0 && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                lastKnownSelStart = (lastKnownSelStart - deletedCount).coerceAtLeast(0)
                lastKnownSelEnd = lastKnownSelStart
            }
        }
    }

    private fun handleDeleteLongPressEnd() {
        if (!isDeleteLongPressActive) return
        isDeleteLongPressActive = false
        deletionUndoStack.sealTop()
        suppressRecomposeUntilMs = SystemClock.uptimeMillis() + 250L
        deleteRecomposeJob?.cancel()
        deleteRecomposeJob = serviceScope.launch {
            kotlinx.coroutines.delay(250L)
            if (isDeleteLongPressActive) return@launch
            suppressRecomposeUntilMs = 0L
            val ic = currentInputConnection ?: return@launch
            ic.finishComposingText()
            if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
                val before = ic.getTextBeforeCursor(10, 0)?.toString() ?: ""
                updateBornoEasyStateFromText(before)
            }
            if (shiftState != ShiftState.CAPS_LOCK) {
                updateAutoCapitalizationState()
            }
            activeSuggestions = emptyList()
        }
    }

    private fun isTransliterableChar(text: String): Boolean {
        if (text.length != 1) return false
        val c = text[0]
        if (isM17nLayout()) {
            return (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') ||
                    c == '/' || c == '\\' || c == '.' || c == ':' || c == '$' ||
                    c == '&' || c == '*' || c == '~' || c == '^' || c == '+' ||
                    c == '-' || c == '_' || c == '\'' || c == '"' || c == '`' ||
                    c == ';' || c == '?' || c == '!'
        }
        return (c in 'a'..'z') || (c in 'A'..'Z')
    }

    private fun isComposingLetter(text: String, layout: KeyboardLayoutDef = activeLayout): Boolean {
        if (text.isEmpty()) return false
        val rules = languagePackRepo.getScriptRules(layout.language.ifEmpty { layout.id })
        if (rules != null) {
            return text.all { rules.allowedCharacters.contains(it) || rules.wordConnectors.contains(it) }
        }
        return text.all { it.isLetter() || it == '\'' || it == '’' }
    }

    private fun isUrlOrCodeField(): Boolean {
        return InputModeResolver.isUrlOrCodeField(currentInputEditorInfo)
    }

    private fun isDigitChar(c: Char): Boolean {
        return (c in '0'..'9') || (c in '\u09E6'..'\u09EF')
    }

    private fun isPunctuationChar(c: Char): Boolean {
        return c == '.' || c == ',' || c == '!' || c == '?' ||
               c == ':' || c == ';' || c == '।' || c == '॥' ||
               c == '-' || c == '/' || c == '(' || c == ')' ||
               c == '[' || c == ']' || c == '{' || c == '}' ||
               c == '"' || c == '\'' || c == '`' || c == '~' ||
               c == '@' || c == '#' || c == '$' || c == '%' ||
               c == '^' || c == '&' || c == '*' || c == '_' ||
               c == '+' || c == '=' || c == '<' || c == '>' ||
               c == '|' || c == '\\'
    }

    private fun shouldRemoveSpaceBeforePunctuation(puncText: String): Boolean {
        if (!preferencesState.removeSpaceBeforePunctuation) return false
        if (activeLayout.noRemoveSpaceBeforePunctuation || primaryAlphaLayout.noRemoveSpaceBeforePunctuation) return false
        if (isExtraCompositionChar(puncText)) return false
        if (isUrlOrCodeField()) return false
        return isRemoveSpaceBeforePunctuation(puncText)
    }

    private fun isRemoveSpaceBeforePunctuation(str: String): Boolean {
        if (str.length != 1) return false
        val c = str[0]
        return c == '.' || c == ',' || c == '!' || c == '?' ||
               c == ':' || c == ';' || c == '।' || c == '॥' ||
               c == ')' || c == ']' || c == '}' || c == '—' || c == '%'
    }

    private fun isAutoSpacePunctuation(str: String): Boolean {
        if (str.length != 1) return false
        val c = str[0]
        return c == '.' || c == ',' || c == '!' || c == '?' ||
               c == ':' || c == ';' || c == '।' || c == '॥'
    }

    private fun isSentenceTerminator(str: String): Boolean {
        return str == "." || str == "!" || str == "?" || str == "।" || str == "॥"
    }

    private fun isSentenceTerminatorChar(c: Char): Boolean {
        return c == '.' || c == '!' || c == '?' || c == '।' || c == '॥'
    }

    private fun shouldAutoSpaceAfterPunctuation(textBefore: String, puncText: String): Boolean {
        if (activeLayout.noAutoSpace || primaryAlphaLayout.noAutoSpace) return false
        val precedingChar = textBefore.lastOrNull() ?: return false
        // Do not auto-space if preceded by whitespace
        if (precedingChar.isWhitespace()) return false

        // Do not auto-space for decimal numbers, formatted thousands, or timestamps: e.g. 3.14, 1,000, 10:30, ৩.১৪
        if (isDigitChar(precedingChar) && (puncText == "." || puncText == "," || puncText == ":")) {
            return false
        }

        // Do not auto-space for repeated punctuation: e.g. .., ,, --
        if (puncText.isNotEmpty() && precedingChar == puncText[0]) {
            return false
        }

        // Do not auto-space between consecutive sentence terminators: e.g. ?!, !?, .!
        if (isSentenceTerminatorChar(precedingChar) && isSentenceTerminator(puncText)) {
            return false
        }

        // Do not auto-space for path/url-like prefixes: e.g. ./, ../
        if (precedingChar == '/' || precedingChar == '\\' || precedingChar == '~' || precedingChar == ':' || precedingChar == '@') {
            return false
        }

        val lower = textBefore.lowercase()
        if (puncText == ":" && (lower.endsWith("http") || lower.endsWith("https") || lower.endsWith("ftp"))) {
            return false
        }
        if (puncText == "." && (lower.endsWith("www") || lower.contains("://") || lower.contains("www."))) {
            return false
        }

        return true
    }

    private fun commitCharacterWithPunctuationHandling(ic: InputConnection, text: String) {
        val inUrlOrCode = isUrlOrCodeField()
        val isAutoPunc = isAutoSpacePunctuation(text)

        val canRemoveSpace = shouldRemoveSpaceBeforePunctuation(text)
        val canAutoSpace = preferencesState.autoSpaceAfterPunctuation && !inUrlOrCode && isAutoPunc

        val textBefore = ic.getTextBeforeCursor(20, 0)?.toString() ?: ""

        if (textBefore.endsWith(" ")) {
            val nonSpacePrefix = textBefore.trimEnd(' ')
            val precedingChar = nonSpacePrefix.lastOrNull()

            if (canRemoveSpace && precedingChar != null && !precedingChar.isWhitespace()) {
                // Remove the space before the punctuation
                ic.deleteSurroundingText(1, 0)

                if (canAutoSpace && shouldAutoSpaceAfterPunctuation(nonSpacePrefix, text)) {
                    ic.commitText(text + " ", 1)
                    val now = SystemClock.uptimeMillis()
                    lastSpaceTapTime = now
                    lastAutoSpacePunctuationTime = now
                    if (isSentenceTerminator(text) && shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                        shiftState = ShiftState.ONE_SHOT
                    }
                    return
                } else {
                    ic.commitText(text, 1)
                    lastAutoSpacePunctuationTime = 0L
                    return
                }
            } else if (canAutoSpace && precedingChar != null && shouldAutoSpaceAfterPunctuation(nonSpacePrefix, text)) {
                // Space before punctuation was not removed, but auto-space is enabled
                ic.commitText(text + " ", 1)
                val now = SystemClock.uptimeMillis()
                lastSpaceTapTime = now
                lastAutoSpacePunctuationTime = now
                if (isSentenceTerminator(text) && shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                    shiftState = ShiftState.ONE_SHOT
                }
                return
            }
        } else {
            // Not preceded by a space (e.g. typing a punctuation immediately after a word)
            if (canAutoSpace && textBefore.isNotEmpty()) {
                if (shouldAutoSpaceAfterPunctuation(textBefore, text)) {
                    ic.commitText(text + " ", 1)
                    val now = SystemClock.uptimeMillis()
                    lastSpaceTapTime = now
                    lastAutoSpacePunctuationTime = now
                    if (isSentenceTerminator(text) && shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                        shiftState = ShiftState.ONE_SHOT
                    }
                    return
                }
            }
        }

        lastAutoSpacePunctuationTime = 0L
        ic.commitText(text, 1)
    }

    private fun isBengaliChar(text: String): Boolean {
        if (text.isEmpty()) return false
        return text.all { c ->
            (c in '\u0980'..'\u09FF') || c == '\u200B' || c == '\u200C' || c == '\u200D'
        }
    }

    private fun isWordSeparator(c: Char): Boolean {
        return c.isWhitespace() || c == '.' || c == ',' || c == '!' || c == '?' ||
               c == ':' || c == ';' || c == '।' || c == '॥' || c == '/' || c == '\\' ||
               c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}' ||
               c == '<' || c == '>' || c == '"' || c == '\'' || c == '`' || c == '@' ||
               c == '#' || c == '$' || c == '%' || c == '^' || c == '&' || c == '*' ||
               c == '-' || c == '+' || c == '=' || c == '|' || c == '~'
    }

    private fun handleSpacebarTrackpadStart() {
        if (!isSpacebarTrackpadActive) {
            isSpacebarTrackpadActive = true
            cursorMoveRecomposeJob?.cancel()
            cursorMoveRecomposeJob = null
            suppressRecomposeUntilMs = 0L
            finishComposing()
        }
    }

    private fun handleSpacebarTrackpadMove(steps: Int): Boolean {
        if (steps == 0) return false
        val ic = currentInputConnection ?: return false
        handleSpacebarTrackpadStart()

        val absSteps = kotlin.math.abs(steps)
        if (lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
            selectionAnchor = null
            selectionCursor = null
            if (steps < 0) {
                if (lastKnownSelStart <= 0) return false
                val before = ic.getTextBeforeCursor(absSteps * 2, 0)?.toString() ?: ""
                if (before.isEmpty()) return false
                var idx = before.length
                var remaining = absSteps
                while (remaining > 0 && idx > 0) {
                    val cp = Character.codePointBefore(before, idx)
                    idx -= Character.charCount(cp)
                    remaining--
                }
                val charDelta = before.length - idx
                if (charDelta <= 0) return false
                val newPos = (lastKnownSelStart - charDelta).coerceAtLeast(0)
                lastKnownSelStart = newPos
                lastKnownSelEnd = newPos
                ic.setSelection(newPos, newPos)
                return true
            } else {
                val after = ic.getTextAfterCursor(absSteps * 2, 0)?.toString() ?: ""
                if (after.isEmpty()) return false
                var idx = 0
                var remaining = absSteps
                while (remaining > 0 && idx < after.length) {
                    val cp = Character.codePointAt(after, idx)
                    idx += Character.charCount(cp)
                    remaining--
                }
                if (idx <= 0) return false
                val newPos = lastKnownSelEnd + idx
                lastKnownSelStart = newPos
                lastKnownSelEnd = newPos
                ic.setSelection(newPos, newPos)
                return true
            }
        }

        val action = if (steps > 0) TextAction.MOVE_RIGHT else TextAction.MOVE_LEFT
        var movedAny = false
        repeat(absSteps) {
            if (handleTextAction(action, isSelecting = false)) movedAny = true
        }
        return movedAny
    }

    private fun handleSpacebarTrackpadEnd() {
        if (!isSpacebarTrackpadActive) return
        isSpacebarTrackpadActive = false
        suppressRecomposeUntilMs = 0L
        cursorMoveRecomposeJob?.cancel()
        cursorMoveRecomposeJob = null
        val ic = currentInputConnection ?: return
        val info = currentEditorInfoState ?: currentInputEditorInfo
        val isPassOrPin = InputModeResolver.isPasswordField(info) ||
                InputModeResolver.isDirectCommit(info) ||
                PredefinedLayouts.isNumberLayout(activeLayout.id)
        if (!isPassOrPin && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
            val recomposed = recomposeWordAtCursor(ic, lastKnownSelStart, lastKnownSelEnd)
            if (shiftState != ShiftState.CAPS_LOCK) {
                updateAutoCapitalizationState()
            }
            updateSuggestions(knownNotInWord = !recomposed)
        }
    }

    private fun handleTextAction(action: TextAction, isSelecting: Boolean): Boolean {
        val ic = currentInputConnection ?: return false
        val isCursorMoveOnly = !isSelecting && when (action) {
            TextAction.MOVE_LEFT,
            TextAction.MOVE_RIGHT,
            TextAction.MOVE_UP,
            TextAction.MOVE_DOWN,
            TextAction.WORD_LEFT,
            TextAction.WORD_RIGHT,
            TextAction.LINE_START,
            TextAction.LINE_END -> true
            else -> false
        }
        if (isCursorMoveOnly) {
            if (!isSpacebarTrackpadActive) {
                // Discrete cursor move (arrow / volume keys): suppress composing briefly.
                cursorMoveRecomposeJob?.cancel()
                cursorMoveRecomposeJob = null
                suppressRecomposeUntilMs = SystemClock.uptimeMillis() + 300L
                finishComposing()
            }
        } else {
            finishComposing()
        }

        val moved: Boolean = when (action) {
            TextAction.MOVE_LEFT -> {
                if (!isSelecting && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    selectionAnchor = null
                    selectionCursor = null
                    if (lastKnownSelStart <= 0) {
                        false
                    } else {
                        val before = ic.getTextBeforeCursor(2, 0)
                        val step = if (before != null && before.length >= 2 &&
                            Character.isSurrogatePair(before[before.length - 2], before[before.length - 1])
                        ) 2 else 1
                        val newPos = (lastKnownSelStart - step).coerceAtLeast(0)
                        lastKnownSelStart = newPos
                        lastKnownSelEnd = newPos
                        ic.setSelection(newPos, newPos)
                        true
                    }
                } else {
                    val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                    if (extracted != null && extracted.text != null) {
                        val textLen = extracted.text.length
                        val start = extracted.selectionStart.coerceIn(0, textLen)
                        val end = extracted.selectionEnd.coerceIn(0, textLen)
                        if (isSelecting) {
                            val anchor = selectionAnchor ?: start
                            val cur = selectionCursor ?: if (start == end) start else if (anchor == start) end else start
                            if (cur <= 0) {
                                false
                            } else {
                                val newCur = (cur - 1).coerceIn(0, textLen)
                                selectionAnchor = anchor
                                selectionCursor = newCur
                                ic.setSelection(minOf(anchor, newCur), maxOf(anchor, newCur))
                                true
                            }
                        } else {
                            selectionAnchor = null
                            selectionCursor = null
                            if (start <= 0 && end <= 0) {
                                false
                            } else {
                                val newPos = if (start != end) start else (start - 1).coerceIn(0, textLen)
                                lastKnownSelStart = newPos
                                lastKnownSelEnd = newPos
                                ic.setSelection(newPos, newPos)
                                true
                            }
                        }
                    } else {
                        val before = ic.getTextBeforeCursor(1, 0)
                        if (before.isNullOrEmpty()) {
                            false
                        } else {
                            sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_LEFT, isSelecting)
                            true
                        }
                    }
                }
            }
            TextAction.MOVE_RIGHT -> {
                if (!isSelecting && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    selectionAnchor = null
                    selectionCursor = null
                    val after = ic.getTextAfterCursor(2, 0)
                    if (after.isNullOrEmpty()) {
                        false
                    } else {
                        val step = if (after.length >= 2 && Character.isSurrogatePair(after[0], after[1])) 2 else 1
                        val newPos = lastKnownSelEnd + step
                        lastKnownSelStart = newPos
                        lastKnownSelEnd = newPos
                        ic.setSelection(newPos, newPos)
                        true
                    }
                } else {
                    val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                    if (extracted != null && extracted.text != null) {
                        val textLen = extracted.text.length
                        val start = extracted.selectionStart.coerceIn(0, textLen)
                        val end = extracted.selectionEnd.coerceIn(0, textLen)
                        if (isSelecting) {
                            val anchor = selectionAnchor ?: start
                            val cur = selectionCursor ?: if (start == end) end else if (anchor == end) start else end
                            if (cur >= textLen) {
                                false
                            } else {
                                val newCur = (cur + 1).coerceIn(0, textLen)
                                selectionAnchor = anchor
                                selectionCursor = newCur
                                ic.setSelection(minOf(anchor, newCur), maxOf(anchor, newCur))
                                true
                            }
                        } else {
                            selectionAnchor = null
                            selectionCursor = null
                            if (start >= textLen && end >= textLen) {
                                false
                            } else {
                                val newPos = if (start != end) end else (end + 1).coerceIn(0, textLen)
                                lastKnownSelStart = newPos
                                lastKnownSelEnd = newPos
                                ic.setSelection(newPos, newPos)
                                true
                            }
                        }
                    } else {
                        val after = ic.getTextAfterCursor(1, 0)
                        if (after.isNullOrEmpty()) {
                            false
                        } else {
                            sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_RIGHT, isSelecting)
                            true
                        }
                    }
                }
            }
            TextAction.MOVE_UP -> {
                selectionAnchor = null
                selectionCursor = null
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.text != null) {
                    val text = extracted.text.toString()
                    val start = extracted.selectionStart.coerceIn(0, text.length)
                    val firstLine = !text.substring(0, start).contains('\n')
                    if (firstLine && start <= 0) {
                        false
                    } else if (firstLine && !isSelecting) {
                        ic.setSelection(0, 0)
                        true
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_UP, isSelecting)
                        true
                    }
                } else {
                    val before = ic.getTextBeforeCursor(200, 0)?.toString() ?: ""
                    if (!before.contains('\n') && before.isEmpty()) {
                        false
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_UP, isSelecting)
                        true
                    }
                }
            }
            TextAction.MOVE_DOWN -> {
                selectionAnchor = null
                selectionCursor = null
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.text != null) {
                    val text = extracted.text.toString()
                    val end = extracted.selectionEnd.coerceIn(0, text.length)
                    val lastLine = !text.substring(end).contains('\n')
                    if (lastLine && end >= text.length) {
                        false
                    } else if (lastLine && !isSelecting) {
                        ic.setSelection(text.length, text.length)
                        true
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_DOWN, isSelecting)
                        true
                    }
                } else {
                    val after = ic.getTextAfterCursor(200, 0)?.toString() ?: ""
                    if (!after.contains('\n') && after.isEmpty()) {
                        false
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_DOWN, isSelecting)
                        true
                    }
                }
            }
            TextAction.WORD_LEFT -> {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.text != null) {
                    val text = extracted.text.toString()
                    val textLen = text.length
                    val start = extracted.selectionStart.coerceIn(0, textLen)
                    val end = extracted.selectionEnd.coerceIn(0, textLen)
                    val cur = if (isSelecting) (selectionCursor ?: start) else start
                    if (cur <= 0) {
                        false
                    } else {
                        var idx = cur - 1
                        while (idx > 0 && text[idx].isWhitespace()) {
                            idx--
                        }
                        while (idx > 0 && !text[idx - 1].isWhitespace() && !isWordSeparator(text[idx - 1])) {
                            idx--
                        }
                        val target = idx.coerceIn(0, textLen)
                        if (target == cur) {
                            false
                        } else {
                            if (isSelecting) {
                                val anchor = selectionAnchor ?: start
                                selectionAnchor = anchor
                                selectionCursor = target
                                ic.setSelection(minOf(anchor, target), maxOf(anchor, target))
                            } else {
                                selectionAnchor = null
                                selectionCursor = null
                                ic.setSelection(target, target)
                            }
                            true
                        }
                    }
                } else {
                    val before = ic.getTextBeforeCursor(1, 0)
                    if (before.isNullOrEmpty()) {
                        false
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_LEFT, isSelecting, isWord = true)
                        true
                    }
                }
            }
            TextAction.WORD_RIGHT -> {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.text != null) {
                    val text = extracted.text.toString()
                    val textLen = text.length
                    val start = extracted.selectionStart.coerceIn(0, textLen)
                    val end = extracted.selectionEnd.coerceIn(0, textLen)
                    val cur = if (isSelecting) (selectionCursor ?: end) else end
                    if (cur >= textLen) {
                        false
                    } else {
                        var idx = cur
                        while (idx < textLen && text[idx].isWhitespace()) {
                            idx++
                        }
                        while (idx < textLen && !text[idx].isWhitespace() && !isWordSeparator(text[idx])) {
                            idx++
                        }
                        val target = idx.coerceIn(0, textLen)
                        if (target == cur) {
                            false
                        } else {
                            if (isSelecting) {
                                val anchor = selectionAnchor ?: start
                                selectionAnchor = anchor
                                selectionCursor = target
                                ic.setSelection(minOf(anchor, target), maxOf(anchor, target))
                            } else {
                                selectionAnchor = null
                                selectionCursor = null
                                ic.setSelection(target, target)
                            }
                            true
                        }
                    }
                } else {
                    val after = ic.getTextAfterCursor(1, 0)
                    if (after.isNullOrEmpty()) {
                        false
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_RIGHT, isSelecting, isWord = true)
                        true
                    }
                }
            }
            TextAction.LINE_START -> {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.text != null) {
                    val text = extracted.text.toString()
                    val textLen = text.length
                    val start = extracted.selectionStart.coerceIn(0, textLen)
                    val end = extracted.selectionEnd.coerceIn(0, textLen)
                    val cur = if (isSelecting) (selectionCursor ?: start) else start
                    if (cur <= 0) {
                        false
                    } else {
                        val prevNewline = text.lastIndexOf('\n', (cur - 1).coerceAtLeast(0))
                        val target = if (prevNewline == -1) 0 else (prevNewline + 1).coerceIn(0, textLen)
                        if (target == cur) {
                            false
                        } else {
                            if (isSelecting) {
                                val anchor = selectionAnchor ?: start
                                selectionAnchor = anchor
                                selectionCursor = target
                                ic.setSelection(minOf(anchor, target), maxOf(anchor, target))
                            } else {
                                selectionAnchor = null
                                selectionCursor = null
                                ic.setSelection(target, target)
                            }
                            true
                        }
                    }
                } else {
                    val before = ic.getTextBeforeCursor(1, 0)
                    if (before.isNullOrEmpty()) {
                        false
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_MOVE_HOME, isSelecting)
                        true
                    }
                }
            }
            TextAction.LINE_END -> {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.text != null) {
                    val text = extracted.text.toString()
                    val textLen = text.length
                    val start = extracted.selectionStart.coerceIn(0, textLen)
                    val end = extracted.selectionEnd.coerceIn(0, textLen)
                    val cur = if (isSelecting) (selectionCursor ?: end) else end
                    if (cur >= textLen) {
                        false
                    } else {
                        val nextNewline = text.indexOf('\n', cur)
                        val target = if (nextNewline == -1) textLen else nextNewline.coerceIn(0, textLen)
                        if (target == cur) {
                            false
                        } else {
                            if (isSelecting) {
                                val anchor = selectionAnchor ?: start
                                selectionAnchor = anchor
                                selectionCursor = target
                                ic.setSelection(minOf(anchor, target), maxOf(anchor, target))
                            } else {
                                selectionAnchor = null
                                selectionCursor = null
                                ic.setSelection(target, target)
                            }
                            true
                        }
                    }
                } else {
                    val after = ic.getTextAfterCursor(1, 0)
                    if (after.isNullOrEmpty()) {
                        false
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_MOVE_END, isSelecting)
                        true
                    }
                }
            }
            TextAction.SELECT -> {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (isSelecting) {
                    // Only enable select mode without selecting any text to the left.
                    if (extracted != null && extracted.text != null) {
                        val textLen = extracted.text.length
                        val start = extracted.selectionStart.coerceIn(0, textLen)
                        val end = extracted.selectionEnd.coerceIn(0, textLen)
                        selectionAnchor = start
                        selectionCursor = end
                    } else {
                        selectionAnchor = null
                        selectionCursor = null
                    }
                } else {
                    selectionAnchor = null
                    selectionCursor = null
                    if (extracted != null && extracted.text != null) {
                        val end = extracted.selectionEnd.coerceIn(0, extracted.text.length)
                        ic.setSelection(end, end)
                    } else {
                        sendNavKeyEvent(ic, KeyEvent.KEYCODE_DPAD_RIGHT, false)
                    }
                }
                true
            }
            TextAction.SELECT_ALL -> {
                selectionAnchor = null
                selectionCursor = null
                ic.performContextMenuAction(android.R.id.selectAll)
                true
            }
            TextAction.CUT -> {
                selectionAnchor = null
                selectionCursor = null
                finishComposing()
                val selected = ic.getSelectedText(0)?.toString()
                if (!selected.isNullOrEmpty()) {
                    val capture = prepareDeletionCapture(
                        ic, selected,
                        DeletionUndoStack.Kind.SELECTION, restoreSelection = true
                    )
                    clipboardManager.addClip(selected)
                    try {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("text", selected))
                    } catch (_: Exception) {}
                    if (ic.performContextMenuAction(android.R.id.cut)) {
                        recordDeletionCapture(capture)
                    }
                } else {
                    // If not selected explicitly, select all text then cut
                    val before = ic.getTextBeforeCursor(100000, 0)?.toString() ?: ""
                    val after = ic.getTextAfterCursor(100000, 0)?.toString() ?: ""
                    val fullText = before + after
                    if (fullText.isNotEmpty()) {
                        clipboardManager.addClip(fullText)
                        try {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("text", fullText))
                        } catch (_: Exception) {}
                        ic.performContextMenuAction(android.R.id.selectAll)
                        if (ic.performContextMenuAction(android.R.id.cut) &&
                            isUndoDeletionAvailableForCurrentEditor() &&
                            fullText.length <= DeletionUndoStack.DEFAULT_MAX_ENTRY_CHARS
                        ) {
                            val nowMs = SystemClock.uptimeMillis()
                            recordDeletionCapture(
                                DeletionUndoStack.Entry(
                                    text = fullText,
                                    kind = DeletionUndoStack.Kind.SELECTION,
                                    beforeContext = "",
                                    afterContext = "",
                                    cursorAfterDeletion = 0,
                                    restoreSelection = true,
                                    createdAtMs = nowMs,
                                    updatedAtMs = nowMs,
                                    isSealed = true
                                )
                            )
                        }
                    }
                }
                serviceScope.launch {
                    delay(80)
                    clipboardManager.syncFromSystemClipboard(this@KiebordService, forceNotify = true)
                }
                true
            }
            TextAction.COPY -> {
                selectionAnchor = null
                selectionCursor = null
                finishComposing()
                val selected = ic.getSelectedText(0)?.toString()
                if (!selected.isNullOrEmpty()) {
                    clipboardManager.addClip(selected)
                    try {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("text", selected))
                    } catch (_: Exception) {}
                    ic.performContextMenuAction(android.R.id.copy)
                } else {
                    // If not selected explicitly, select all text then copy
                    val before = ic.getTextBeforeCursor(100000, 0)?.toString() ?: ""
                    val after = ic.getTextAfterCursor(100000, 0)?.toString() ?: ""
                    val fullText = before + after
                    if (fullText.isNotEmpty()) {
                        val originalCursor = before.length
                        clipboardManager.addClip(fullText)
                        try {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("text", fullText))
                        } catch (_: Exception) {}
                        ic.performContextMenuAction(android.R.id.selectAll)
                        ic.performContextMenuAction(android.R.id.copy)
                        // Unselect text after copying by restoring cursor position
                        ic.setSelection(originalCursor, originalCursor)
                        serviceScope.launch {
                            delay(40)
                            ic.setSelection(originalCursor, originalCursor)
                        }
                    }
                }
                serviceScope.launch {
                    delay(80)
                    clipboardManager.syncFromSystemClipboard(this@KiebordService, forceNotify = true)
                }
                true
            }
            TextAction.PASTE -> {
                selectionAnchor = null
                selectionCursor = null
                finishComposing()
                lastGestureCommittedWord = ""
                val systemClipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                    as? android.content.ClipboardManager
                val primaryClip = systemClipboard?.primaryClip
                val imageItem = primaryClip?.let { clip ->
                    val description = systemClipboard.primaryClipDescription
                    if (description?.hasMimeType("image/*") == true) {
                        (0 until clip.itemCount)
                            .firstNotNullOfOrNull { clip.getItemAt(it)?.uri }
                    } else {
                        null
                    }
                }
                if (imageItem != null) {
                    val mimeType = systemClipboard.primaryClipDescription
                        ?.filterMimeTypes("image/*")?.firstOrNull() ?: "image/png"
                    serviceScope.launch {
                        val result = ImageCommitHelper.commitImageUri(
                            context = this@KiebordService,
                            inputConnectionProvider = { currentInputConnection },
                            editorInfoProvider = {
                                currentInputEditorInfo ?: currentEditorInfoState
                            },
                            uri = imageItem,
                            mimeType = mimeType,
                            label = "Image",
                            nameHint = "clipboard-image",
                            markSelfCopied = { uri ->
                                clipboardManager.markSelfCopiedImageUri(uri)
                            }
                        )
                        if (result == ImageCommitHelper.CommitResult.FAILED) {
                            // Let the editor read the system clip itself.
                            currentInputConnection
                                ?.performContextMenuAction(android.R.id.paste)
                        }
                        updateSuggestions()
                    }
                    return true
                }
                val sysClip = primaryClip?.getItemAt(0)
                    ?.takeIf { it.uri == null }
                    ?.coerceToText(this)?.toString()
                val textToPaste = sysClip
                    ?: clipboardManager.clips.firstOrNull { !it.isImage }?.text
                if (!textToPaste.isNullOrEmpty()) {
                    ic.commitText(textToPaste, 1)
                    finishComposing()
                } else {
                    ic.performContextMenuAction(android.R.id.paste)
                    finishComposing()
                }
                updateSuggestions()
                true
            }
            TextAction.UNDO -> {
                selectionAnchor = null
                selectionCursor = null
                if (!handleUndoDeletion()) {
                    ic.performContextMenuAction(android.R.id.undo)
                }
                true
            }
            TextAction.REDO -> {
                selectionAnchor = null
                selectionCursor = null
                if (!handleRedoDeletion()) {
                    ic.performContextMenuAction(android.R.id.redo)
                }
                true
            }
            TextAction.DELETE_BACKWARD -> {
                selectionAnchor = null
                selectionCursor = null
                val selected = ic.getSelectedText(0)
                if (!selected.isNullOrEmpty()) {
                    val capture = prepareDeletionCapture(
                        ic, selected.toString(),
                        DeletionUndoStack.Kind.SELECTION, restoreSelection = true
                    )
                    ic.commitText("", 1)
                    recordDeletionCapture(capture)
                } else {
                    val textBefore = ic.getTextBeforeCursor(16, 0)
                    val deleteLen = if (!textBefore.isNullOrEmpty()) EmojiSearchCatalog.getDeleteLengthBeforeCursor(textBefore) else 1
                    val capture = if (!textBefore.isNullOrEmpty() && deleteLen <= textBefore.length) {
                        prepareDeletionCapture(
                            ic, textBefore.takeLast(deleteLen).toString(),
                            DeletionUndoStack.Kind.BACKWARD
                        )
                    } else {
                        null
                    }
                    if (ic.deleteSurroundingText(deleteLen, 0)) {
                        recordDeletionCapture(capture)
                    }
                }
                true
            }
            TextAction.DELETE_FORWARD -> {
                selectionAnchor = null
                selectionCursor = null
                val selected = ic.getSelectedText(0)
                if (!selected.isNullOrEmpty()) {
                    val capture = prepareDeletionCapture(
                        ic, selected.toString(),
                        DeletionUndoStack.Kind.SELECTION, restoreSelection = true
                    )
                    ic.commitText("", 1)
                    recordDeletionCapture(capture)
                } else {
                    val textAfter = ic.getTextAfterCursor(16, 0)
                    val capture = if (!textAfter.isNullOrEmpty()) {
                        prepareDeletionCapture(
                            ic, textAfter.take(1).toString(),
                            DeletionUndoStack.Kind.FORWARD
                        )
                    } else {
                        null
                    }
                    if (ic.deleteSurroundingText(0, 1)) {
                        recordDeletionCapture(capture)
                    }
                }
                true
            }
            TextAction.ENTER -> {
                selectionAnchor = null
                selectionCursor = null
                val visual = ActionKeyResolver.resolve(currentInputEditorInfo, shiftState)
                if (visual.isAction) {
                    val actionIdToPerform = if (currentInputEditorInfo?.actionId != 0 && currentInputEditorInfo?.actionId != null) {
                        currentInputEditorInfo!!.actionId
                    } else {
                        visual.actionId
                    }
                    val handled = ic.performEditorAction(actionIdToPerform)
                    if (!handled && actionIdToPerform == EditorInfo.IME_ACTION_UNSPECIFIED) {
                        sendKeyChar('\n')
                    }
                } else {
                    sendKeyChar('\n')
                    if (shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                        shiftState = ShiftState.ONE_SHOT
                    }
                }
                true
            }
            TextAction.NEW_LINE -> {
                selectionAnchor = null
                selectionCursor = null
                finishComposing()
                sendKeyChar('\n')
                if (shouldAutoCapitalize() && shiftState == ShiftState.UNSHIFTED) {
                    shiftState = ShiftState.ONE_SHOT
                }
                true
            }
        }
        if (isCursorMoveOnly) {
            if (moved && !isSpacebarTrackpadActive) {
                cursorMoveRecomposeJob = serviceScope.launch {
                    delay(300L)
                    suppressRecomposeUntilMs = 0L
                    val currentIc = currentInputConnection ?: return@launch
                    val info = currentEditorInfoState ?: currentInputEditorInfo
                    val isPassOrPin = InputModeResolver.isPasswordField(info) ||
                            InputModeResolver.isDirectCommit(info) ||
                            PredefinedLayouts.isNumberLayout(activeLayout.id)
                    if (!isPassOrPin && lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                        val recomposed = recomposeWordAtCursor(currentIc, lastKnownSelStart, lastKnownSelEnd)
                        if (shiftState != ShiftState.CAPS_LOCK) {
                            updateAutoCapitalizationState()
                        }
                        updateSuggestions(knownNotInWord = !recomposed)
                    }
                }
            }
        } else {
            updateSuggestions()
        }
        return moved
    }

    private fun isPrecedingWordDelimiter(c: Char): Boolean {
        return c.isWhitespace() || when (c) {
            ',', '.', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']', '{', '}' -> true
            else -> false
        }
    }

    private fun lastToken(s: String): String {
        var end = s.length
        while (end > 0 && isPrecedingWordDelimiter(s[end - 1])) {
            end--
        }
        if (end == 0) return ""
        var start = end
        while (start > 0 && !isPrecedingWordDelimiter(s[start - 1])) {
            start--
        }
        return s.substring(start, end)
    }

    private fun secondToLastToken(s: String): String {
        var end = s.length
        while (end > 0 && isPrecedingWordDelimiter(s[end - 1])) {
            end--
        }
        while (end > 0 && !isPrecedingWordDelimiter(s[end - 1])) {
            end--
        }
        while (end > 0 && isPrecedingWordDelimiter(s[end - 1])) {
            end--
        }
        if (end == 0) return ""
        var start = end
        while (start > 0 && !isPrecedingWordDelimiter(s[start - 1])) {
            start--
        }
        return s.substring(start, end)
    }

    /**
     * Up to [count] last tokens of [s], in reading order. Stops at a
     * sentence boundary (. ! ? । or newline) so two-word context never
     * reaches across sentences.
     */
    private fun lastTokens(s: String, count: Int): List<String> {
        val tokens = mutableListOf<String>()
        var end = s.length
        while (tokens.size < count) {
            var crossedSentenceBoundary = false
            while (end > 0 && (isPrecedingWordDelimiter(s[end - 1]) || s[end - 1] == '।')) {
                if (s[end - 1] in ".!?।\n") crossedSentenceBoundary = true
                end--
            }
            if (end == 0) break
            // A boundary in the gap before this token means it starts a new
            // sentence; earlier tokens are not its context.
            if (crossedSentenceBoundary && tokens.isNotEmpty()) break
            var start = end
            while (start > 0 && !isPrecedingWordDelimiter(s[start - 1]) && s[start - 1] != '।') {
                start--
            }
            tokens.add(0, s.substring(start, end))
            end = start
        }
        return tokens
    }

    /**
     * Normalizes decomposed Bengali nukta forms (য+়, ড+়, ঢ+়) to the
     * precomposed codepoints (য়, ড়, ঢ়) used by the dictionary, so words
     * typed on other keyboards still match prediction/learned lookups.
     */
    private fun normalizeBengaliText(text: String): String {
        if (!text.contains('\u09BC')) return text
        return text
            .replace("\u09AF\u09BC", "\u09DF")
            .replace("\u09A1\u09BC", "\u09DC")
            .replace("\u09A2\u09BC", "\u09DD")
    }

    private fun getPrecedingWord(excludeComposing: Boolean = false): String =
        getPrecedingWords(excludeComposing).second

    /**
     * The last two committed words before the cursor as
     * (word two back, previous word) for trigram prediction/boost and
     * learned-trigram recording. Either may be empty.
     */
    private fun getPrecedingWords(excludeComposing: Boolean = false): Pair<String, String> {
        val ic = currentInputConnection ?: return "" to ""
        val text = ic.getTextBeforeCursor(200, 0)?.toString() ?: return "" to ""
        if (text.isEmpty()) return "" to ""

        val translitMgr = getTransliterationManager()
        val isCurrentlyComposing = translitMgr.isComposing || composingBuffer.isNotEmpty()

        val textToProcess = if (excludeComposing && isCurrentlyComposing) {
            val composing = when {
                translitMgr.isComposing -> translitMgr.currentTransliteration
                composingBuffer.isNotEmpty() -> composingBuffer.toString()
                else -> ""
            }
            val raw = if (translitMgr.isComposing) translitMgr.currentRawInput else ""

            when {
                composing.isNotEmpty() && text.endsWith(composing) -> text.dropLast(composing.length)
                composing.isNotEmpty() && text.trimEnd().endsWith(composing) -> text.trimEnd().dropLast(composing.length)
                raw.isNotEmpty() && text.endsWith(raw) -> text.dropLast(raw.length)
                raw.isNotEmpty() && text.trimEnd().endsWith(raw) -> text.trimEnd().dropLast(raw.length)
                else -> {
                    // Composing text not found at the end: it is the last
                    // token, so context is the two tokens before it.
                    val tokens = lastTokens(text, 3).dropLast(1)
                    return when (tokens.size) {
                        0 -> "" to ""
                        1 -> "" to normalizeBengaliText(tokens[0])
                        else -> normalizeBengaliText(tokens[tokens.size - 2]) to
                            normalizeBengaliText(tokens.last())
                    }
                }
            }
        } else {
            text
        }

        val tokens = lastTokens(textToProcess, 2)
        return when (tokens.size) {
            0 -> "" to ""
            1 -> "" to normalizeBengaliText(tokens[0])
            else -> normalizeBengaliText(tokens[0]) to normalizeBengaliText(tokens[1])
        }
    }

    private fun handleCandidateSelect(candidate: SuggestionCandidate) {
        performKeyFeedback()
        deletionUndoStack.sealTop()
        deletionUndoAvailabilityState = null
        if (PredefinedLayouts.isBornoEasy(activeLayout.id)) {
            isBornoEasyKarMode = false
            bornoEasyTypedCluster = ""
        }
        val ic = currentInputConnection ?: return
        val candidateText = candidate.text.trim()
        val activeLang = activeLayout.language.ifEmpty {
            if (activeLayout.id.startsWith("bn")) "bn"
            else if (activeLayout.id.startsWith("en")) "en"
            else activeLayout.id.substringBefore('_')
        }
        val prefAutoSpaceEnabled = preferencesState.isAutoSpaceAfterSuggestionEnabled(activeLang)
        val remainingInComposing = if (composingBuffer.isNotEmpty()) {
            (composingBuffer.length - composingCursorOffset.coerceIn(0, composingBuffer.length)).coerceAtLeast(0)
        } else 0
        val rawAfterCursor = ic.getTextAfterCursor(remainingInComposing + 1, 0)
        val textAfterWord = if (composingBuffer.isNotEmpty()) {
            ComposingWordUtils.textAfterComposingWord(rawAfterCursor, composingBuffer.length, composingCursorOffset)
        } else {
            rawAfterCursor
        }
        val shouldInsertSpace = AutoSpaceUtils.shouldAutoSpaceAfterSuggestion(
            isPreferenceEnabled = prefAutoSpaceEnabled,
            layoutNoAutoSpace = activeLayout.noAutoSpace || primaryAlphaLayout.noAutoSpace,
            candidateText = candidateText,
            textAfterCursor = textAfterWord
        )
        val textToCommit = if (shouldInsertSpace) "$candidateText " else candidateText

        if (EmojiSearchCatalog.isEmoji(candidateText)) {
            val translitMgr = getTransliterationManager()
            if (translitMgr.isComposing) {
                translitMgr.commitCustom(textToCommit)
            } else {
                ic.commitText(textToCommit, 1)
                clearComposingState()
            }
            serviceScope.launch { preferencesRepo.recordRecentEmoji(candidateText) }
            if (shiftState == ShiftState.ONE_SHOT) {
                shiftState = ShiftState.UNSHIFTED
            }
            if (shouldInsertSpace) {
                lastSpaceTapTime = SystemClock.uptimeMillis()
            }
            updateSuggestions()
            return
        }

        if (isGestureAlternativeActive && lastGestureCommittedWord.isNotEmpty()) {
            val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
            if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && candidateText.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                repeat(3) {
                    userDictionaryRepo.recordWord(candidateText, prevWord, prev2Word, isGesture = true)
                }
            }
            ic.deleteSurroundingText(lastGestureCommittedWord.length, 0)
            lastGestureCommittedWord = ""
            isGestureAlternativeActive = false
            ic.commitText(textToCommit, 1)
            if (shouldInsertSpace) lastSpaceTapTime = SystemClock.uptimeMillis()
            updateSuggestions()
            return
        }

        if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && candidateText.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
            val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
            userDictionaryRepo.recordWord(candidateText, prevWord, prev2Word)
        }
        val translitMgr = getTransliterationManager()
        if (canLearnFromCurrentEditor() &&
            preferencesState.bornoRememberSuggestionChoice &&
            activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO &&
            translitMgr.isComposing
        ) {
            val raw = translitMgr.currentRawInput.trim()
            if (raw.length > BornoSuggestionChoiceRepository.MIN_RAW_LENGTH && candidateText.isNotEmpty() && candidateText != raw) {
                bornoSuggestionChoiceRepo.recordChoice(raw, candidateText)
            }
        }
        if (translitMgr.isComposing) {
            if (prefAutoSpaceEnabled) {
                translitMgr.commitCustom(textToCommit)
            } else {
                translitMgr.setCustomComposing(candidateText)
            }
        } else if (composingBuffer.isNotEmpty()) {
            if (prefAutoSpaceEnabled) {
                ic.commitText(textToCommit, 1)
                clearComposingState()
            } else {
                composingBuffer.clear()
                composingBuffer.append(candidateText)
                composingCursorOffset = composingBuffer.length
                ic.setComposingText(composingBuffer.toString(), 1)
            }
        } else {
            if (prefAutoSpaceEnabled) {
                ic.commitText(textToCommit, 1)
            } else {
                composingBuffer.clear()
                composingBuffer.append(candidateText)
                composingCursorOffset = composingBuffer.length
                ic.setComposingText(composingBuffer.toString(), 1)
            }
        }
        if (shiftState == ShiftState.ONE_SHOT) {
            shiftState = ShiftState.UNSHIFTED
        }
        if (shouldInsertSpace) {
            lastSpaceTapTime = SystemClock.uptimeMillis()
        }
        updateSuggestions()
    }

    private fun isBengaliChar(c: Char): Boolean = c in '\u0980'..'\u09FF'
    private fun isBengaliOrModifier(text: String): Boolean =
        text.isNotEmpty() && text.all { c -> isBengaliChar(c) || c == '\u200C' || c == '\u200D' }
    private fun isLatinChar(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z')

    private fun containsBengaliText(text: String): Boolean = text.any { isBengaliChar(it) }
    private fun containsLatinText(text: String): Boolean = text.any { isLatinChar(it) }

    private fun isBanglaLayout(layout: com.codepotro.borno.common.model.KeyboardLayoutDef = activeLayout): Boolean {
        return layout.language == "bn" || layout.id.startsWith("bn")
    }

    private fun isEnglishLayout(layout: com.codepotro.borno.common.model.KeyboardLayoutDef = activeLayout): Boolean {
        if (isBanglaLayout(layout)) return false
        return layout.language == "en" || layout.id.startsWith("en") || layout.gestureMode.equals("qwerty", ignoreCase = true)
    }

    private fun getGestureLanguage(layout: com.codepotro.borno.common.model.KeyboardLayoutDef = activeLayout): String {
        if (isPhoneticEnglishMode()) return "en"
        val gestureModel = layout.gestureMode?.trim()?.lowercase()?.takeIf {
            it.isNotEmpty() && it != "qwerty" && it != "spatial" && it != "direct"
        }
        return gestureModel ?: when {
            isBanglaLayout(layout) -> layout.id
            layout.language.isNotEmpty() -> layout.language
            else -> "en"
        }
    }

    private fun isQwertyBasedLayout(layoutId: String): Boolean {
        val layout = if (layoutId == activeLayout.id) activeLayout else layoutRepo.getCachedLayout(layoutId)
        return layout?.isQwertyBased()
            ?: (layoutId == "en_qwerty" || layoutId == "bn_borno" || layoutId == "bn_avro")
    }

    internal fun formatSuggestionCandidateCase(
        word: String,
        typedPrefix: String,
        currentShiftState: ShiftState = shiftState
    ): String = com.codepotro.borno.feature.ime.action.SuggestionCasingUtils.formatCandidate(word, typedPrefix, currentShiftState)

    private data class LanguageSuggestionConfig(
        val dictLang: String,
        val cleanPrefix: (String) -> String = { it },
        val isValidCandidate: (String) -> Boolean = { true }
    )

    private fun resolveSuggestionConfig(layout: com.codepotro.borno.common.model.KeyboardLayoutDef): LanguageSuggestionConfig {
        val lang = when {
            isPhoneticEnglishMode() && layout.id == KiebordPreferences.LAYOUT_BN_BORNO -> "en"
            isBanglaLayout(layout) -> "bn"
            layout.language.isNotEmpty() -> layout.language.lowercase()
            layout.id.startsWith("bn") -> "bn"
            layout.id.startsWith("en") -> "en"
            else -> "en"
        }
        val pack = languagePackRepo.getPackForLayout(layout.id)
        val dictFile = pack?.let { languagePackRepo.getDictionaryFile(it.id) }
        if (dictFile != null && dictFile.exists()) {
            NativeEngine.ensureInitializedFromPath(pack.language, dictFile.absolutePath)
        }
        return when (lang) {
            "bn" -> LanguageSuggestionConfig(
                dictLang = "bn",
                cleanPrefix = { BengaliBstiEngine.cleanPending(it) },
                isValidCandidate = { !containsLatinText(it) }
            )
            "en" -> LanguageSuggestionConfig(
                dictLang = "en",
                cleanPrefix = { it },
                isValidCandidate = { !containsBengaliText(it) }
            )
            else -> LanguageSuggestionConfig(
                dictLang = lang,
                cleanPrefix = { it },
                isValidCandidate = { true }
            )
        }
    }

    private fun filterCandidatesForLayout(candidates: List<SuggestionCandidate>): List<SuggestionCandidate> {
        if (candidates.isEmpty()) return emptyList()
        // Mixed typing: English completions and the Bangla form coexist.
        if (isPhoneticEnglishMode()) return candidates
        val isBangla = isBanglaLayout()
        val isEnglish = isEnglishLayout()
        return candidates.filter { cand ->
            val text = cand.text
            if (cand.isLearned) {
                true
            } else if (cand.rawInput != null && cand.text == cand.rawInput) {
                true
            } else {
                when {
                    isBangla -> !containsLatinText(text)
                    isEnglish -> !containsBengaliText(text)
                    else -> true
                }
            }
        }
    }

    private fun filterAndMarkCandidates(candidates: List<SuggestionCandidate>): List<SuggestionCandidate> {
        val filtered = filterCandidatesForLayout(candidates)
        if (filtered.isEmpty()) return emptyList()
        val marked = markLearnedCandidates(filtered)
        val hasExplicitPrimary = marked.any { it.isPrimary }
        return if (hasExplicitPrimary) {
            marked
        } else {
            marked.mapIndexed { idx, cand ->
                if (cand.isPrimary != (idx == 0)) cand.copy(isPrimary = (idx == 0)) else cand
            }
        }
    }

    private var gestureCommitJob: kotlinx.coroutines.Job? = null

    private fun handleGestureCommit(
        trail: List<androidx.compose.ui.geometry.Offset>,
        centroids: List<KeyCentroid>,
        keyWidthPx: Float
    ) {
        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        if (!preferencesState.gestureTypingEnabled || !activeLayout.isQwertyBased() ||
            InputModeResolver.isDirectCommit(editorInfo) || InputModeResolver.isPasswordField(editorInfo)) return
        if (trail.size < 2 || centroids.isEmpty()) return

        gestureCommitJob?.cancel()
        gestureCommitJob = serviceScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val lang = getGestureLanguage(activeLayout)
            val learnedWords = if (preferencesState.learnedWordsEnabled) {
                val all = userDictionaryRepo.getLearnedGestureWords(20)
                if (isBanglaLayout() && !isPhoneticEnglishMode()) {
                    all.filter { !containsLatinText(it) }
                } else {
                    all.filter { !containsBengaliText(it) }
                }
            } else emptyList()

            val rawCandidates = gestureDecoder.decodeGesture(trail, centroids, keyWidthPx, lang, learnedWords)
            val candidates = filterCandidatesForLayout(rawCandidates)

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (candidates.isNotEmpty()) {
                    val primary = candidates.first()
                    val primaryText = primary.text.trim()
                    val activeLang = activeLayout.language.ifEmpty {
                        if (activeLayout.id.startsWith("bn")) "bn"
                        else if (activeLayout.id.startsWith("en")) "en"
                        else activeLayout.id.substringBefore('_')
                    }
                    val ic = currentInputConnection
                    val shouldInsertSpace = AutoSpaceUtils.shouldAutoSpaceAfterSuggestion(
                        isPreferenceEnabled = preferencesState.isAutoSpaceAfterSuggestionEnabled(activeLang),
                        layoutNoAutoSpace = activeLayout.noAutoSpace || primaryAlphaLayout.noAutoSpace,
                        candidateText = primaryText,
                        textAfterCursor = ic?.getTextAfterCursor(1, 0)
                    )
                    val textToCommit = if (shouldInsertSpace) "$primaryText " else primaryText
                    if (canLearnFromCurrentEditor() && preferencesState.learnedWordsEnabled && primaryText.length >= UserDictionaryRepository.MIN_LEARN_LENGTH) {
                        val (prev2Word, prevWord) = getPrecedingWords()
                        userDictionaryRepo.recordWord(primaryText, prevWord, prev2Word, isGesture = false)
                    }
                    finishComposing()
                    lastGestureCommittedWord = textToCommit
                    isGestureAlternativeActive = true
                    ic?.commitText(textToCommit, 1)
                    if (shouldInsertSpace) {
                        lastSpaceTapTime = SystemClock.uptimeMillis()
                    }

                    activeSuggestions = filterAndMarkCandidates(candidates.take(12))
                }
            }
        }
    }

    private fun predictLiveGestureCandidate(
        trail: List<androidx.compose.ui.geometry.Offset>,
        centroids: List<KeyCentroid>,
        keyWidthPx: Float
    ): String? {
        if (!preferencesState.gestureTypingEnabled || !activeLayout.isQwertyBased()) return null
        if (trail.size < 4 || centroids.isEmpty()) return null
        val lang = getGestureLanguage(activeLayout)
        val rawCandidates = gestureDecoder.decodeGesture(trail, centroids, keyWidthPx, lang, emptyList())
        val candidates = filterCandidatesForLayout(rawCandidates)
        return candidates.firstOrNull()?.text?.trim()
    }

    private fun markLearnedCandidates(candidates: List<SuggestionCandidate>): List<SuggestionCandidate> {
        val checkLearnedWords = preferencesState.learnedWordsEnabled
        val checkBornoChoices = preferencesState.bornoRememberSuggestionChoice && activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO
        if (!checkLearnedWords && !checkBornoChoices) return candidates

        return candidates.map { cand ->
            if (cand.isLearned) cand else {
                val isLearnedInDict = checkLearnedWords && userDictionaryRepo.isLearned(cand.text)
                val isLearnedInChoice = checkBornoChoices && bornoSuggestionChoiceRepo.isChoiceWord(cand.text)
                cand.copy(isLearned = isLearnedInDict || isLearnedInChoice)
            }
        }
    }

    private fun hasDoubleOrGreaterSpacing(): Boolean {
        val ic = currentInputConnection ?: return false
        val textBefore = ic.getTextBeforeCursor(40, 0)?.toString() ?: return false
        val trailingWhitespace = textBefore.takeLastWhile { it.isWhitespace() }
        if (trailingWhitespace.length >= 2 || trailingWhitespace.contains('\n')) return true
        val nonWhitespace = textBefore.dropLast(trailingWhitespace.length)
        if (nonWhitespace.isNotEmpty() && isSentenceTerminatorChar(nonWhitespace.last())) {
            return true
        }
        return false
    }

    private fun refreshNextWordSuggestionCasing() {
        if (rawNextWordPredictions.isEmpty() || !activeLayout.hasShiftKey()) return
        val formattedMerged = rawNextWordPredictions.map {
            com.codepotro.borno.feature.ime.action.SuggestionCasingUtils.formatNextWordCandidate(
                word = it,
                shiftState = shiftState,
                forceLowercaseWhenUnshifted = nextWordManualShiftActive
            )
        }.distinct()
        activeSuggestions = filterAndMarkCandidates(formattedMerged.mapIndexed { idx, word ->
            SuggestionCandidate(text = word, isPrimary = idx == 0)
        })
    }

    private fun updateSuggestions(knownNotInWord: Boolean = false) {
        val editorInfo = currentEditorInfoState ?: currentInputEditorInfo
        if (!preferencesState.suggestionsEnabled || activeLayout.noSuggestions || primaryAlphaLayout.noSuggestions ||
            !NativeEngine.isAvailable() || isSymbolsMode || PredefinedLayouts.isNumberLayout(activeLayout.id) ||
            InputModeResolver.isPasswordField(editorInfo) ||
            InputModeResolver.isDirectCommit(editorInfo) ||
            InputModeResolver.shouldSuppressSuggestions(editorInfo)) {
            rawNextWordPredictions = emptyList()
            nextWordManualShiftActive = false
            activeSuggestions = emptyList()
            return
        }

        if (isGestureAlternativeActive && lastGestureCommittedWord.isNotEmpty()) {
            rawNextWordPredictions = emptyList()
            nextWordManualShiftActive = false
            return
        }

        if (isTransliterationLayout() && !isPhoneticEnglishMode()) {
            rawNextWordPredictions = emptyList()
            nextWordManualShiftActive = false
            val translitMgr = getTransliterationManager()
            if (translitMgr.isComposing) {
                val raw = translitMgr.currentRawInput
                val translit = translitMgr.currentTransliteration
                val primaryWord = if (translit.isNotEmpty() && !containsLatinText(translit)) {
                    translit
                } else ""

                val list = mutableListOf<SuggestionCandidate>()

                val personalShortcuts = if (raw.isNotBlank()) {
                    personalDictionaryRepo.getShortcutMatches(raw, "bn")
                } else emptyList()

                if (personalShortcuts.isNotEmpty()) {
                    for (entry in personalShortcuts) {
                        if (list.none { it.text == entry.word }) {
                            list.add(SuggestionCandidate(text = entry.word, isPrimary = list.isEmpty(), rawInput = raw, isLearned = true))
                        }
                    }
                    if (list.none { it.text == raw }) {
                        list.add(SuggestionCandidate(text = raw, isPrimary = false, rawInput = raw))
                    }
                } else {
                    if (preferencesState.bengaliShowRawInputCandidate && raw.isNotBlank()) {
                        list.add(SuggestionCandidate(text = raw, isPrimary = false, rawInput = raw))
                    }
                }

                val isBornoRememberedChoice = preferencesState.bornoRememberSuggestionChoice &&
                        activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO &&
                        bornoSuggestionChoiceRepo.hasChoice(raw)

                if (primaryWord.isNotEmpty() && list.none { it.text == primaryWord }) {
                    list.add(
                        SuggestionCandidate(
                            text = primaryWord,
                            isPrimary = list.none { it.isPrimary },
                            rawInput = raw,
                            isLearned = isBornoRememberedChoice
                        )
                    )
                }

                if (isBornoRememberedChoice && NativeEngine.isAvailable()) {
                    val defaultTranslit = NativeEngine.transliterate(activeLayout.id, raw)
                    if (defaultTranslit.isNotEmpty() && defaultTranslit != primaryWord && !containsLatinText(defaultTranslit) && list.none { it.text == defaultTranslit }) {
                        list.add(SuggestionCandidate(text = defaultTranslit, isPrimary = false, rawInput = raw))
                    }
                }

                val personalPrefixes = (if (raw.isNotBlank()) personalDictionaryRepo.getPrefixMatches(raw, "bn", 3) else emptyList()) +
                        (if (primaryWord.isNotEmpty()) personalDictionaryRepo.getPrefixMatches(primaryWord, "bn", 3) else emptyList())
                for (entry in personalPrefixes) {
                    if (list.size < 12 && list.none { it.text == entry.word }) {
                        list.add(SuggestionCandidate(text = entry.word, isPrimary = false, isLearned = true))
                    }
                }

                // 2b. If phonetic auto-correct modified the word, offer literal uncorrected transliteration as alternative candidate
                if (preferencesState.phoneticAutoCorrect && (activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO || activeLayout.id == KiebordPreferences.LAYOUT_BN_AVRO)) {
                    val literalTranslit = if (NativeEngine.isAvailable()) {
                        NativeEngine.transliterate(activeLayout.id, raw)
                    } else raw
                    if (literalTranslit.isNotEmpty() && literalTranslit != primaryWord && !containsLatinText(literalTranslit)) {
                        list.add(SuggestionCandidate(text = literalTranslit, isPrimary = false, rawInput = raw))
                    }
                }

                // Ranked by the engine (dictionary frequency + spelling
                // distance), then boosted by previous-word context: an
                // alternative that commonly follows the preceding words
                // moves to the front.
                val phoneticAlts = if (raw.isNotBlank() && activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO) {
                    val ranked = NativeEngine.queryTransliterationAlternatives(activeLayout.id, raw)
                        .filter { it.isNotEmpty() && it != primaryWord && !containsLatinText(it) }
                    val (ctxPrev2, ctxPrev) = getPrecedingWords(excludeComposing = true)
                    if (ctxPrev.isNotEmpty() && ranked.size > 1) {
                        val followers = NativeEngine.queryNextWords(ctxPrev, "bn", 10, ctxPrev2)
                        if (followers.isEmpty()) ranked
                        else ranked.sortedBy { alt ->
                            val idx = followers.indexOf(alt)
                            if (idx >= 0) idx else followers.size + ranked.indexOf(alt)
                        }
                    } else ranked
                } else emptyList()

                // Best dictionary alternative: if the exact conversion is
                // not a dictionary word but a ranked alternative is, that
                // alternative is promoted over the literal conversion
                // (shundor -> সুন্দর, jabo -> যাবো, dhonnobad -> ধন্যবাদ).
                val bestAlt = phoneticAlts.firstOrNull { alt ->
                    userDictionaryRepo.isLearned(alt) || NativeEngine.isDictionaryWord(alt, "bn")
                }
                if (bestAlt != null && list.none { it.text == bestAlt }) {
                    list.add(SuggestionCandidate(text = bestAlt, isPrimary = false, rawInput = raw))
                }

                // 3. User learned words matching primary transliteration prefix or phonetic alternatives
                // Prioritize personalized learned vocabulary immediately after primary transliteration (like in English)
                if (preferencesState.learnedWordsEnabled) {
                    val learnedCandidates = mutableListOf<String>()

                    // Match completions for primary transliteration prefix (e.g. "আম" -> "আমাদের", "আমার")
                    if (primaryWord.isNotEmpty()) {
                        learnedCandidates.addAll(
                            userDictionaryRepo.getCompletions(primaryWord, 5) { !containsLatinText(it) }
                        )
                    }

                    // Check exact learned matches and prefix completions for phonetic alternatives
                    for (alt in phoneticAlts) {
                        if (userDictionaryRepo.isLearned(alt)) {
                            learnedCandidates.add(alt)
                        }
                        learnedCandidates.addAll(
                            userDictionaryRepo.getCompletions(alt, 2) { !containsLatinText(it) }
                        )
                    }

                    for (w in learnedCandidates.distinct()) {
                        // Cap at 10 to reserve slots for dictionary completions.
                        if (w != primaryWord && list.size < 10 && list.none { it.text == w }) {
                            list.add(SuggestionCandidate(text = w, isPrimary = false))
                        }
                    }
                }

                // 4. Phonetic transliteration alternatives for raw Latin input
                val hasComplexKarLower = raw.contains("ou", ignoreCase = true) ||
                        raw.contains("oi", ignoreCase = true) ||
                        (raw.contains("ri") && !raw.contains("rri"))
                for ((idx, alt) in phoneticAlts.withIndex()) {
                    if (list.size < 10 && list.none { it.text == alt }) {
                        val isLearned = userDictionaryRepo.isLearned(alt)
                        val isDirectComplexKarAlt = hasComplexKarLower && idx == 0
                        val isDictWord = isLearned || isDirectComplexKarAlt || NativeEngine.isDictionaryWord(alt, "bn")
                        if (isDictWord) {
                            list.add(SuggestionCandidate(text = alt, isPrimary = false))
                        }
                    }
                }

                // 5. Dictionary completions from bn.dict matching primary
                // transliteration prefix, boosted by previous-word context.
                var dictMatches = emptyList<String>()
                if (primaryWord.isNotEmpty()) {
                    val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
                    dictMatches = if (preferencesState.bengaliSmartPhonetic && activeLayout.id == KiebordPreferences.LAYOUT_BN_BORNO) {
                        NativeEngine.querySuggestions(primaryWord, activeLayout.id, 12, prevWord, prev2Word)
                    } else {
                        NativeEngine.querySuggestions(primaryWord, "bn_exact", 12, prevWord, prev2Word)
                    }.filter { it != primaryWord && !containsLatinText(it) }

                    for (match in dictMatches) {
                        if (list.none { it.text == match }) {
                            list.add(SuggestionCandidate(text = match, isPrimary = false))
                        }
                    }
                }

                // Top dictionary completions belong in the first three slots.
                // If the exact transliteration is not a dictionary word and a
                // strong completion exists, the completion takes the primary
                // slot (personal shortcuts and remembered choices still win).
                val primaryIsDictWord = primaryWord.isNotEmpty() &&
                    NativeEngine.isDictionaryWord(primaryWord, "bn")
                val promoteAlt = if (!primaryIsDictWord) bestAlt else null
                val demotePrimary = personalShortcuts.isEmpty() &&
                    !isBornoRememberedChoice &&
                    primaryWord.isNotEmpty() &&
                    (dictMatches.isNotEmpty() || promoteAlt != null) &&
                    !primaryIsDictWord
                val ordered = SuggestionOrdering.orderComposingCandidates(
                    candidates = list,
                    primaryText = primaryWord,
                    dictTexts = listOfNotNull(promoteAlt) + dictMatches,
                    demotePrimary = demotePrimary,
                    secondText = if (preferencesState.bengaliShowRawInputCandidate) raw else null
                ).toMutableList()

                insertEmojiSuggestions(ordered, raw)
                activeSuggestions = filterAndMarkCandidates(ordered.take(12))
                return
            } else if (composingBuffer.isEmpty()) {
                val ic = currentInputConnection
                val textBefore = ic?.getTextBeforeCursor(2, 0)?.toString() ?: ""
                val textAfter = ic?.getTextAfterCursor(2, 0)?.toString() ?: ""
                // No predictions in an empty field: the strip stays empty
                // until something has been typed.
                val hasTextBefore = SuggestionOrdering.shouldShowNextWordPredictions(
                    ic?.getTextBeforeCursor(100, 0)?.toString() ?: ""
                )
                val notInWord = knownNotInWord || textBefore.isEmpty() ||
                    ComposingWordUtils.shouldPredictNextWord(textBefore, textAfter, ::isRecomposableWordChar)
                if (!preferencesState.nextWordPrediction ||
                    !hasTextBefore ||
                    hasDoubleOrGreaterSpacing() ||
                    !notInWord
                ) {
                    activeSuggestions = emptyList()
                    return
                }
                val (prev2, prev) = getPrecedingWords()
                val learnedNext = if (preferencesState.learnedWordsEnabled && prev.isNotEmpty()) {
                    userDictionaryRepo.getNextWords(prev2, prev, 5) { !containsLatinText(it) }
                } else emptyList()
                val predLang = if (isBanglaLayout(activeLayout)) "bn" else activeLayout.id
                // Trigram followers lead; engine backs off to bigram, then
                // top unigrams for unknown/empty prev.
                val predictions = NativeEngine.queryNextWords(prev, predLang, 10, prev2)
                    .filter { !containsLatinText(it) }
                val merged = (learnedNext + predictions).distinct().take(12)
                activeSuggestions = filterAndMarkCandidates(merged.mapIndexed { idx, word ->
                    SuggestionCandidate(text = word, isPrimary = idx == 0)
                })
                return
            }
            // When !translitMgr.isComposing && composingBuffer.isNotEmpty(), fall through
            // to whole-word dictionary suggestions for the re-composed word under the cursor.
        }

        val config = resolveSuggestionConfig(activeLayout)
        val prefix = config.cleanPrefix(composingBuffer.toString())
        if (prefix.isNotEmpty()) {
            rawNextWordPredictions = emptyList()
            nextWordManualShiftActive = false
            val queryPrefix = if (containsLatinText(prefix)) prefix.lowercase() else prefix
            val personalShortcuts = personalDictionaryRepo.getShortcutMatches(prefix, config.dictLang)
            val shortcutWords = personalShortcuts.map { it.word }.distinct()
            val personalPrefixes = personalDictionaryRepo.getPrefixMatches(prefix, config.dictLang, 4)
            val otherPersonalWords = personalPrefixes.map { it.word }.filter { it !in shortcutWords && it != prefix }.distinct()

            val personalWords = (personalShortcuts + personalPrefixes).distinctBy { it.id }.map { it.word }

            val learned = if (preferencesState.learnedWordsEnabled) {
                val direct = userDictionaryRepo.getCompletions(prefix, 4, config.isValidCandidate)
                val lower = if (containsLatinText(prefix) && prefix != prefix.lowercase()) {
                    userDictionaryRepo.getCompletions(prefix.lowercase(), 4, config.isValidCandidate)
                } else emptyList()
                (direct + lower).distinct()
            } else emptyList()
            val (prev2Word, prevWord) = getPrecedingWords(excludeComposing = true)
            val matches = NativeEngine.querySuggestions(
                queryPrefix, config.dictLang, 12, prevWord, prev2Word
            ).filter(config.isValidCandidate)

            val rawMergedWords = if (shortcutWords.isNotEmpty()) {
                (shortcutWords + listOf(prefix) + otherPersonalWords + learned + matches).distinct().take(12)
            } else {
                (personalWords + learned + matches).distinct().take(12)
            }

            val mergedWords = rawMergedWords.map { formatSuggestionCandidateCase(it, prefix) }.distinct()

            val candidateList = if (mergedWords.isNotEmpty()) {
                mergedWords.mapIndexed { i, w ->
                    val isPersonal = personalWords.any { it.equals(w, ignoreCase = true) }
                    SuggestionCandidate(
                        text = w,
                        isPrimary = i == 0,
                        rawInput = prefix,
                        isLearned = isPersonal
                    )
                }.toMutableList()
            } else {
                val formattedPrefix = formatSuggestionCandidateCase(prefix, prefix)
                if (config.isValidCandidate(formattedPrefix)) {
                    mutableListOf(SuggestionCandidate(text = formattedPrefix, isPrimary = true))
                } else mutableListOf()
            }

            val isEnglishLayout = config.dictLang == "en" || activeLayout.language == "en" || (!isBanglaLayout(activeLayout) && activeLayout.id.startsWith("en"))
            if (isEnglishLayout) {
                insertEmojiSuggestions(candidateList, prefix)
            }

            val finalCandidates = if (isPhoneticEnglishMode()) {
                val banglaForm = if (NativeEngine.isAvailable()) {
                    NativeEngine.transliterate(activeLayout.id, prefix)
                        .takeIf { it.isNotEmpty() && !containsLatinText(it) }
                } else null
                SuggestionOrdering.orderMixedScriptCandidates(candidateList, prefix, banglaForm)
            } else {
                candidateList
            }
            activeSuggestions = filterAndMarkCandidates(finalCandidates)
        } else {
            val ic = currentInputConnection
            val textBefore = ic?.getTextBeforeCursor(2, 0)?.toString() ?: ""
            val textAfter = ic?.getTextAfterCursor(2, 0)?.toString() ?: ""
            // No predictions in an empty field: the strip stays empty
            // until something has been typed.
            val hasTextBefore = SuggestionOrdering.shouldShowNextWordPredictions(
                ic?.getTextBeforeCursor(100, 0)?.toString() ?: ""
            )
            val notInWord = knownNotInWord || textBefore.isEmpty() ||
                ComposingWordUtils.shouldPredictNextWord(textBefore, textAfter, ::isRecomposableWordChar)
            if (!preferencesState.nextWordPrediction ||
                !hasTextBefore ||
                hasDoubleOrGreaterSpacing() ||
                !notInWord
            ) {
                rawNextWordPredictions = emptyList()
                nextWordManualShiftActive = false
                activeSuggestions = emptyList()
                return
            }
            val (prev2, prev) = getPrecedingWords()
            val learnedNext = if (preferencesState.learnedWordsEnabled && prev.isNotEmpty()) {
                userDictionaryRepo.getNextWords(prev2, prev, 5, config.isValidCandidate)
            } else emptyList()
            // Trigram followers lead; engine backs off to bigram, then
            // top unigrams for unknown/empty prev.
            val predictions = NativeEngine.queryNextWords(prev, config.dictLang, 10, prev2)
                .filter(config.isValidCandidate)
            val merged = (learnedNext + predictions).distinct().take(12)
            rawNextWordPredictions = merged
            nextWordManualShiftActive = false
            val formattedMerged = if (activeLayout.hasShiftKey()) {
                merged.map {
                    com.codepotro.borno.feature.ime.action.SuggestionCasingUtils.formatNextWordCandidate(
                        word = it,
                        shiftState = shiftState,
                        forceLowercaseWhenUnshifted = false
                    )
                }.distinct()
            } else {
                merged
            }
            activeSuggestions = filterAndMarkCandidates(formattedMerged.mapIndexed { idx, word ->
                SuggestionCandidate(text = word, isPrimary = idx == 0)
            })
        }
    }

    private fun insertEmojiSuggestions(
        candidateList: MutableList<SuggestionCandidate>,
        rawPrefix: String
    ) {
        val isScrollable = preferencesState.suggestionBarMode == KiebordPreferences.SUGGESTION_BAR_MODE_SCROLLABLE
        EmojiSearchCatalog.insertEmojiSuggestions(
            candidateList = candidateList,
            rawPrefix = rawPrefix,
            isScrollable = isScrollable,
            emojiSuggestionsEnabled = preferencesState.emojiSuggestions
        )
    }

    private fun sendNavKeyEvent(
        ic: InputConnection,
        keyCode: Int,
        isSelecting: Boolean,
        isWord: Boolean = false
    ) {
        var meta = 0
        if (isSelecting) {
            meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        }
        if (isWord) {
            meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        DirectDeleteHelper.sendVirtualKeyEvent(ic, keyCode, meta, SystemClock.uptimeMillis())
    }
}
