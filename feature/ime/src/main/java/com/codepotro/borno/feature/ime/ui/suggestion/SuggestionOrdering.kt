package com.codepotro.borno.feature.ime.ui.suggestion

/**
 * Orders composing candidates so the best dictionary completions are always
 * visible in the first three slots instead of being crowded out by personal,
 * learned and transliteration-alternative candidates appended before them.
 */
object SuggestionOrdering {

    /**
     * @param candidates assembled candidates in append order
     * @param primaryText the exact transliteration being composed
     * @param dictTexts dictionary completions in ranked order
     * @param demotePrimary true when [primaryText] is not a dictionary word and
     *   a strong dictionary match exists: the top completion takes the primary
     *   slot and the exact transliteration moves to second place.
     */
    fun orderComposingCandidates(
        candidates: List<SuggestionCandidate>,
        primaryText: String,
        dictTexts: List<String>,
        demotePrimary: Boolean
    ): List<SuggestionCandidate> {
        if (candidates.isEmpty() || dictTexts.isEmpty()) return candidates

        val dictCandidates = dictTexts.mapNotNull { text ->
            candidates.firstOrNull { it.text == text }
        }
        if (dictCandidates.isEmpty()) return candidates
        val rest = candidates.filter { cand -> dictCandidates.none { it.text == cand.text } }

        val primary = rest.firstOrNull { it.text == primaryText }
        return if (demotePrimary && primary != null) {
            val ordered = mutableListOf<SuggestionCandidate>()
            ordered.add(dictCandidates[0])
            ordered.add(primary)
            if (dictCandidates.size > 1) ordered.add(dictCandidates[1])
            ordered.addAll(rest.filter { it.text != primaryText })
            ordered.addAll(dictCandidates.drop(2))
            ordered.mapIndexed { idx, cand ->
                if (cand.isPrimary != (idx == 0)) cand.copy(isPrimary = idx == 0) else cand
            }
        } else {
            // Keep the head (shortcut / exact transliteration) first, then
            // interleave the top two dictionary completions into slots 2-3.
            val ordered = rest.toMutableList()
            val insertAt = if (ordered.isEmpty()) 0 else 1
            dictCandidates.take(2).forEachIndexed { i, cand ->
                ordered.add(minOf(insertAt + i, ordered.size), cand)
            }
            ordered.addAll(dictCandidates.drop(2))
            ordered
        }
    }
}
