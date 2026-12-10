package com.codepotro.borno.feature.ime.ui.suggestion

/**
 * Orders composing candidates so the best dictionary completions are always
 * visible in the first three slots instead of being crowded out by personal,
 * learned and transliteration-alternative candidates appended before them.
 */
object SuggestionOrdering {

    /**
     * Next-word predictions only appear once something has been typed.
     * Opening the keyboard on an empty field (or at the very start of
     * existing text) shows an empty strip instead of idle fallback
     * predictions; after a typed word, bigram predictions still show.
     */
    fun shouldShowNextWordPredictions(textBeforeCursor: String): Boolean =
        textBeforeCursor.isNotBlank()

    /**
     * @param candidates assembled candidates in append order
     * @param primaryText the exact transliteration being composed
     * @param dictTexts dictionary completions in ranked order
     * @param demotePrimary true when [primaryText] is not a dictionary word and
     *   a strong dictionary match exists: the top completion takes the primary
     *   slot and the exact transliteration moves to second place.
     * @param secondText candidate pinned to the second slot (the raw roman
     *   form in Bangla mode, Desh-style: দেখি | dekhi | ...), so both scripts
     *   are always one tap away without disturbing the primary slot.
     */
    fun orderComposingCandidates(
        candidates: List<SuggestionCandidate>,
        primaryText: String,
        dictTexts: List<String>,
        demotePrimary: Boolean,
        secondText: String? = null
    ): List<SuggestionCandidate> {
        val ordered = orderByDictionary(candidates, primaryText, dictTexts, demotePrimary)
        return pinSecond(ordered, secondText)
    }

    private fun pinSecond(
        candidates: List<SuggestionCandidate>,
        secondText: String?
    ): List<SuggestionCandidate> {
        if (secondText.isNullOrEmpty() || candidates.size < 2) return candidates
        val idx = candidates.indexOfFirst { it.text == secondText }
        if (idx <= 1) return candidates
        val result = candidates.toMutableList()
        val pinned = result.removeAt(idx)
        result.add(1, pinned)
        return result
    }

    /**
     * Mixed Bangla-English strip for the অ toggle's English mode: the typed
     * English word leads (primary), its Bangla transliteration sits second
     * (meeting | মিটিং | ...), then the remaining English completions.
     */
    fun orderMixedScriptCandidates(
        candidates: List<SuggestionCandidate>,
        typedText: String,
        otherScriptText: String?
    ): List<SuggestionCandidate> {
        if (typedText.isEmpty()) return candidates
        val primary = candidates.firstOrNull { it.text.equals(typedText, ignoreCase = true) }
            ?: SuggestionCandidate(text = typedText, isPrimary = true, rawInput = typedText)
        val other = otherScriptText?.takeIf { it.isNotBlank() && it != primary.text }
        val rest = candidates.filter { it.text != primary.text && it.text != other }
        val ordered = mutableListOf(primary)
        if (other != null) {
            ordered.add(
                candidates.firstOrNull { it.text == other }
                    ?: SuggestionCandidate(text = other, isPrimary = false, rawInput = typedText)
            )
        }
        ordered.addAll(rest)
        return ordered.mapIndexed { idx, cand ->
            if (cand.isPrimary != (idx == 0)) cand.copy(isPrimary = idx == 0) else cand
        }
    }

    private fun orderByDictionary(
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
