package com.codepotro.borno.feature.ime.ui.suggestion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionOrderingTest {

    private fun cand(text: String, primary: Boolean = false) =
        SuggestionCandidate(text = text, isPrimary = primary)

    @Test
    fun dictCompletionsInterleavedIntoFirstThree() {
        val candidates = listOf(
            cand("আম", primary = true),
            cand("learned1"),
            cand("learned2"),
            cand("alt1"),
            cand("আমি"),
            cand("আমার"),
            cand("আমরা")
        )
        val ordered = SuggestionOrdering.orderComposingCandidates(
            candidates = candidates,
            primaryText = "আম",
            dictTexts = listOf("আমি", "আমার", "আমরা"),
            demotePrimary = false
        )
        assertEquals(listOf("আম", "আমি", "আমার"), ordered.take(3).map { it.text })
        assertTrue(ordered[0].isPrimary)
        assertEquals(candidates.size, ordered.size)
    }

    @Test
    fun nonDictPrimaryDemotedBelowTopCompletion() {
        val candidates = listOf(
            cand("করম", primary = true),
            cand("learned1"),
            cand("কর্ম"),
            cand("করমের")
        )
        val ordered = SuggestionOrdering.orderComposingCandidates(
            candidates = candidates,
            primaryText = "করম",
            dictTexts = listOf("কর্ম", "করমের"),
            demotePrimary = true
        )
        assertEquals(listOf("কর্ম", "করম", "করমের"), ordered.take(3).map { it.text })
        assertTrue(ordered[0].isPrimary)
        assertTrue(ordered.drop(1).none { it.isPrimary })
    }

    @Test
    fun rawRomanFormPinnedSecondInBanglaMode() {
        // Desh-style strip: দেখি | dekhi | dictionary completions...
        val candidates = listOf(
            cand("দেখি", primary = true),
            cand("dekhi"),
            cand("learned1"),
            cand("দেখিনি"),
            cand("দেখে")
        )
        val ordered = SuggestionOrdering.orderComposingCandidates(
            candidates = candidates,
            primaryText = "দেখি",
            dictTexts = listOf("দেখিনি", "দেখে"),
            demotePrimary = false,
            secondText = "dekhi"
        )
        assertEquals(listOf("দেখি", "dekhi", "দেখিনি"), ordered.take(3).map { it.text })
        assertTrue(ordered[0].isPrimary)
        assertEquals(candidates.size, ordered.size)
    }

    @Test
    fun mixedScriptEnglishModeTypedWordFirstBanglaSecond() {
        val candidates = listOf(
            cand("meetings"),
            cand("meeting"),
            cand("meet")
        )
        val ordered = SuggestionOrdering.orderMixedScriptCandidates(
            candidates = candidates,
            typedText = "meeting",
            otherScriptText = "মিটিং"
        )
        assertEquals(listOf("meeting", "মিটিং", "meetings", "meet"), ordered.map { it.text })
        assertTrue(ordered[0].isPrimary)
        assertTrue(ordered.drop(1).none { it.isPrimary })
    }

    @Test
    fun mixedScriptAddsTypedWordWhenMissingFromCandidates() {
        val ordered = SuggestionOrdering.orderMixedScriptCandidates(
            candidates = listOf(cand("office"), cand("officer")),
            typedText = "ofis",
            otherScriptText = "অফিস"
        )
        assertEquals(listOf("ofis", "অফিস", "office", "officer"), ordered.map { it.text })
    }

    @Test
    fun noNextWordPredictionsInEmptyField() {
        // Opening the keyboard on an empty field: strip stays empty.
        assertTrue(!SuggestionOrdering.shouldShowNextWordPredictions(""))
        assertTrue(!SuggestionOrdering.shouldShowNextWordPredictions("   "))
        // After typed text, next-word predictions still show.
        assertTrue(SuggestionOrdering.shouldShowNextWordPredictions("আমি "))
        assertTrue(SuggestionOrdering.shouldShowNextWordPredictions("hello "))
    }

    @Test
    fun noDictMatchesLeavesOrderUntouched() {
        val candidates = listOf(cand("আম", primary = true), cand("learned1"))
        val ordered = SuggestionOrdering.orderComposingCandidates(
            candidates = candidates,
            primaryText = "আম",
            dictTexts = emptyList(),
            demotePrimary = true
        )
        assertEquals(candidates, ordered)
    }

    @Test
    fun rankedAlternativePromotedOverNonDictLiteral() {
        // shundor: literal শুন্দর is not a dictionary word, ranked
        // alternative সুন্দর is, so it leads the strip; raw stays second.
        val candidates = listOf(
            cand("shundor"),
            cand("শুন্দর", primary = true),
            cand("সুন্দর"),
            cand("শুন্দরী")
        )
        val ordered = SuggestionOrdering.orderComposingCandidates(
            candidates = candidates,
            primaryText = "শুন্দর",
            dictTexts = listOf("সুন্দর", "শুন্দরী"),
            demotePrimary = true,
            secondText = "shundor"
        )
        assertEquals(listOf("সুন্দর", "shundor", "শুন্দর"), ordered.take(3).map { it.text })
        assertTrue(ordered[0].isPrimary)
    }
}
