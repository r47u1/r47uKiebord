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
}
