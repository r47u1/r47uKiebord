package com.codepotro.borno.feature.ime.ui

import com.codepotro.borno.common.model.KeyDef
import com.codepotro.borno.common.model.KeyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class EnglishDigitsTest {

    @Test
    fun symbolsKeyLabelBecomesEnglish() {
        val key = KeyDef("?১২৩", type = KeyType.SYMBOLS, widthWeight = 1.5f)
        assertEquals("?123", key.withEnglishDigits().label)
    }

    @Test
    fun numberRowDigitLabelAndCommitBecomeEnglish() {
        val key = KeyDef("১", shiftedLabel = "!", moreKeys = listOf("1", "১"))
        val converted = key.withEnglishDigits()
        assertEquals("1", converted.label)
        assertEquals("!", converted.shiftedLabel)
        // Long-press alternatives de-duplicate after conversion.
        assertEquals(listOf("1"), converted.moreKeys)
    }

    @Test
    fun topRowLongPressDigitBecomesEnglish() {
        val key = KeyDef("q", "Q", flickUp = "1", moreKeys = listOf("১", "1"))
        val converted = key.withEnglishDigits()
        assertEquals("q", converted.label)
        assertEquals("1", converted.flickUp)
        assertEquals(listOf("1"), converted.moreKeys)
    }

    @Test
    fun allBanglaDigitsConvert() {
        assertEquals("0123456789", toEnglishDigits("০১২৩৪৫৬৭৮৯"))
        assertEquals("?123", toEnglishDigits("?১২৩"))
    }

    @Test
    fun keysWithoutBanglaDigitsUnchanged() {
        val key = KeyDef("a", "A", flickUp = "@", moreKeys = listOf("@"))
        assertSame(key, key.withEnglishDigits())
        assertEquals("abc", toEnglishDigits("abc"))
    }
}
