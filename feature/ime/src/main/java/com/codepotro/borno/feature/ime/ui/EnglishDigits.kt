package com.codepotro.borno.feature.ime.ui

import com.codepotro.borno.common.model.KeyDef

/**
 * Digits follow the অ script toggle on Borno Phonetic: in English mode
 * (toggle off) digit keys show and commit 1,2,3 instead of ১,২,৩. Applied
 * to the rendered rows in [KeyboardRootView], so the ?১২৩ key label, the
 * number row, the symbols-page digits and long-press digit alternatives
 * all switch together. Bangla mode keeps the layout's Bangla numerals.
 */
fun toEnglishDigits(text: String): String {
    if (text.none { it in '০'..'৯' }) return text
    return buildString(text.length) {
        for (ch in text) {
            append(if (ch in '০'..'৯') '0' + (ch - '০') else ch)
        }
    }
}

fun KeyDef.withEnglishDigits(): KeyDef {
    val fields = listOfNotNull(
        label, shiftedLabel, commitText, shiftedCommitText, flickUp, shiftedFlickUp
    ) + moreKeys + (shiftedMoreKeys ?: emptyList())
    if (fields.none { field -> field.any { it in '০'..'৯' } }) return this
    return copy(
        label = toEnglishDigits(label),
        shiftedLabel = shiftedLabel?.let(::toEnglishDigits),
        commitText = commitText?.let(::toEnglishDigits),
        shiftedCommitText = shiftedCommitText?.let(::toEnglishDigits),
        flickUp = flickUp?.let(::toEnglishDigits),
        shiftedFlickUp = shiftedFlickUp?.let(::toEnglishDigits),
        // Long-press alternatives collapse once converted (e.g. ["১", "1"]
        // becomes just ["1"]), so de-duplicate while keeping order.
        moreKeys = moreKeys.map(::toEnglishDigits).distinct(),
        shiftedMoreKeys = shiftedMoreKeys?.map(::toEnglishDigits)?.distinct()
    )
}
