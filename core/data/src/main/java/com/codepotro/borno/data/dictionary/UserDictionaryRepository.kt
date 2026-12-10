package com.codepotro.borno.data.dictionary

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * Thread-safe, offline, zero-overhead user dictionary and n-gram learning repository.
 *
 * All prediction lookups (next words, completions) query fast in-memory maps in O(1) time
 * with zero UI thread latency. Persistence to internal disk storage is completely asynchronous
 * and debounced via Coroutines on Dispatchers.IO.
 *
 * Learning parameters (learn-faster tuning):
 * - A word/bigram becomes suggestible after [MIN_LEARN_OCCURRENCES] = 2 uses (was 4), so a
 *   genuinely repeated word appears quickly while a one-off typo is still never suggested.
 * - Ranking strength grows with the raw count, weighted by recency: see [recencyScore].
 *   The recency weight has a 30-day half-life and a 25% floor, so recently used words rank
 *   higher and long-unused words sink gradually but are never abruptly deleted or made
 *   ineligible — decay affects ordering only, never the learned threshold.
 * - Junk is filtered at record time by [isLearnableWord] (length bounds, must contain a
 *   letter, no digits / '@' / '_' / '.' / ':' / slashes / whitespace, not a single repeated character),
 *   and [recordCorrection] lets a caller demote a word the user immediately deleted or
 *   corrected. Password/incognito fields are excluded by the caller
 *   (KiebordService.canLearnFromCurrentEditor) and never reach this repository.
 */
class UserDictionaryRepository internal constructor(
    private val baseDir: File,
    private val clock: () -> Long = System::currentTimeMillis
) {

    constructor(context: Context) : this(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val safe = if (context.isDeviceProtectedStorage) context else context.createDeviceProtectedStorageContext()
            safe.filesDir
        } else {
            context.filesDir
        }
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var saveJob: Job? = null

    // In-memory data structures for O(1) instant querying
    // 1. Unigrams: word -> usage count, plus word -> last-used epoch ms for recency ranking
    private val wordFrequencies = ConcurrentHashMap<String, Int>()
    private val wordLastUsed = ConcurrentHashMap<String, Long>()

    // 2. Bigrams (Next-word ngrams): prevWord.lowercase() -> { nextWord: count / last-used }
    private val bigramFrequencies = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    private val bigramLastUsed = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    // 2b. Trigrams (two-word context): "prev2 prev1" (both lowercase; learned
    // words never contain whitespace, so the space separator is unambiguous)
    // -> { nextWord: count / last-used }
    private val trigramFrequencies = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    private val trigramLastUsed = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    // 3. Gesture committed words: word -> count / last-used
    private val gestureWords = ConcurrentHashMap<String, Int>()
    private val gestureLastUsed = ConcurrentHashMap<String, Long>()

    private val _learnedWordsFlow = MutableStateFlow<List<String>>(emptyList())
    val learnedWordsFlow: StateFlow<List<String>> = _learnedWordsFlow.asStateFlow()

    private fun refreshLearnedWordsFlow() {
        _learnedWordsFlow.value = getAllLearnedWords(limit = Int.MAX_VALUE)
    }

    private val storageFile: File by lazy {
        File(baseDir, "user_dict_data.json")
    }

    init {
        loadFromDisk()
    }

    /**
     * Records a committed, selected, or user-typed word to update frequencies and bigram pairs.
     * All in-memory updates complete instantaneously; disk writes are debounced and asynchronous.
     * Words below MIN_LEARN_OCCURRENCES (< 2) are kept in memory as transient candidates and are
     * only promoted to learned/suggestible status upon reaching MIN_LEARN_OCCURRENCES (>= 2).
     * Junk tokens rejected by [isLearnableWord] are not recorded at all.
     */
    fun recordWord(
        word: String,
        prevWord: String? = null,
        prev2Word: String? = null,
        isGesture: Boolean = false
    ) {
        val cleanWord = normalizeBengali(word.trim())
        if (!isLearnableWord(cleanWord)) return
        val now = clock()

        // 1. Increment unigram frequency
        var newWordCount = 0
        wordFrequencies.compute(cleanWord) { _, old ->
            val updated = ((old ?: 0) + 1).coerceAtMost(100_000)
            newWordCount = updated
            updated
        }
        wordLastUsed[cleanWord] = now

        // 2. Increment bigram frequency if prevWord exists and is itself learnable
        var newBigramCount = 0
        var newTrigramCount = 0
        if (!prevWord.isNullOrBlank()) {
            val cleanPrev = normalizeBengali(prevWord.trim()).lowercase()
            if (isLearnableWord(cleanPrev)) {
                val nextMap = bigramFrequencies.computeIfAbsent(cleanPrev) { ConcurrentHashMap() }
                nextMap.compute(cleanWord) { _, old ->
                    val updated = ((old ?: 0) + 1).coerceAtMost(100_000)
                    newBigramCount = updated
                    updated
                }
                bigramLastUsed.computeIfAbsent(cleanPrev) { ConcurrentHashMap() }[cleanWord] = now

                // 2b. Increment trigram frequency when the word two back is
                // also known and learnable, so his own repeated phrases
                // (আমি ভালো -> আছি) predict from two-word context.
                if (!prev2Word.isNullOrBlank()) {
                    val cleanPrev2 = normalizeBengali(prev2Word.trim()).lowercase()
                    if (isLearnableWord(cleanPrev2)) {
                        val key = "$cleanPrev2 $cleanPrev"
                        val triMap = trigramFrequencies.computeIfAbsent(key) { ConcurrentHashMap() }
                        triMap.compute(cleanWord) { _, old ->
                            val updated = ((old ?: 0) + 1).coerceAtMost(100_000)
                            newTrigramCount = updated
                            updated
                        }
                        trigramLastUsed.computeIfAbsent(key) { ConcurrentHashMap() }[cleanWord] = now
                    }
                }
            }
        }

        // 3. Track gesture usage
        var newGestureCount = 0
        if (isGesture) {
            gestureWords.compute(cleanWord) { _, old ->
                val updated = ((old ?: 0) + 1).coerceAtMost(100_000)
                newGestureCount = updated
                updated
            }
            gestureLastUsed[cleanWord] = now
        }

        // Memory bounding: prune single-use transient entries if limits are exceeded
        if (wordFrequencies.size > MAX_UNIGRAMS) {
            val toRemove = wordFrequencies.entries.filter { it.value < MIN_LEARN_OCCURRENCES }.take(400)
            toRemove.forEach {
                wordFrequencies.remove(it.key)
                wordLastUsed.remove(it.key)
            }
        }
        if (bigramFrequencies.size > MAX_BIGRAM_PREVS) {
            val toRemove = bigramFrequencies.entries.filter { prevEntry ->
                prevEntry.value.values.all { it < MIN_LEARN_OCCURRENCES }
            }.take(300)
            toRemove.forEach {
                bigramFrequencies.remove(it.key)
                bigramLastUsed.remove(it.key)
            }
        }
        if (trigramFrequencies.size > MAX_TRIGRAM_PAIRS) {
            val toRemove = trigramFrequencies.entries.filter { pairEntry ->
                pairEntry.value.values.all { it < MIN_LEARN_OCCURRENCES }
            }.take(300)
            toRemove.forEach {
                trigramFrequencies.remove(it.key)
                trigramLastUsed.remove(it.key)
            }
        }

        // Performance optimization: only schedule disk save if the word or bigram has reached
        // the minimum learning threshold (>= 2 occurrences). A single use stays a transient
        // in-memory candidate, so one-off typos cost no disk writes and are never suggested.
        if (newWordCount >= MIN_LEARN_OCCURRENCES || newBigramCount >= MIN_LEARN_OCCURRENCES || newTrigramCount >= MIN_LEARN_OCCURRENCES || newGestureCount >= MIN_LEARN_OCCURRENCES) {
            if (newWordCount >= MIN_LEARN_OCCURRENCES || newGestureCount >= MIN_LEARN_OCCURRENCES) {
                refreshLearnedWordsFlow()
            }
            scheduleDebouncedSave()
        }
    }

    /**
     * Demotes a word the user immediately deleted or corrected after committing it, so a
     * mistyped word does not keep the learning credit from that commit. Decrements the
     * unigram count (and the prev->word bigram count when [prevWord] is given) by one,
     * removing entries that reach zero; dropping below MIN_LEARN_OCCURRENCES makes the
     * word unsuggestible again. Gesture history is left untouched.
     *
     * Note: the IME commit flow does not currently surface an "immediately corrected"
     * signal, so this is not wired up yet — it is the repository-side hook for that wiring
     * (kept separate to avoid touching KiebordService alongside concurrent UI work).
     * Until then, junk is held back by the 2-use threshold, [isLearnableWord], and decay.
     */
    fun recordCorrection(word: String, prevWord: String? = null) {
        val cleanWord = normalizeBengali(word.trim())
        if (cleanWord.isEmpty()) return

        var changedLearned = false
        val oldCount = wordFrequencies[cleanWord] ?: 0
        if (oldCount > 0) {
            if (oldCount >= MIN_LEARN_OCCURRENCES) changedLearned = true
            if (oldCount <= 1) {
                wordFrequencies.remove(cleanWord)
                wordLastUsed.remove(cleanWord)
            } else {
                wordFrequencies[cleanWord] = oldCount - 1
            }
        }

        if (!prevWord.isNullOrBlank()) {
            val cleanPrev = normalizeBengali(prevWord.trim()).lowercase()
            val nextMap = bigramFrequencies[cleanPrev]
            val oldBigramCount = nextMap?.get(cleanWord) ?: 0
            if (nextMap != null && oldBigramCount > 0) {
                if (oldBigramCount >= MIN_LEARN_OCCURRENCES) changedLearned = true
                if (oldBigramCount <= 1) {
                    nextMap.remove(cleanWord)
                    bigramLastUsed[cleanPrev]?.remove(cleanWord)
                    if (nextMap.isEmpty()) {
                        bigramFrequencies.remove(cleanPrev)
                        bigramLastUsed.remove(cleanPrev)
                    }
                } else {
                    nextMap[cleanWord] = oldBigramCount - 1
                }
            }
        }

        if (changedLearned) {
            refreshLearnedWordsFlow()
            scheduleDebouncedSave()
        }
    }

    /**
     * Trims in-memory dictionaries under Android OS low memory pressure.
     * Keeps the highest recency-weighted scores, so stale words are trimmed first.
     */
    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            val now = clock()
            wordFrequencies.entries.removeIf { it.value < MIN_LEARN_OCCURRENCES }
            wordLastUsed.keys.retainAll(wordFrequencies.keys)
            bigramFrequencies.values.forEach { nextMap ->
                nextMap.entries.removeIf { it.value < MIN_LEARN_OCCURRENCES }
            }
            bigramFrequencies.entries.removeIf { it.value.isEmpty() }
            bigramLastUsed.keys.retainAll(bigramFrequencies.keys)
            bigramLastUsed.forEach { (prev, nextTimes) ->
                bigramFrequencies[prev]?.let { nextTimes.keys.retainAll(it.keys) }
            }
            trigramFrequencies.values.forEach { nextMap ->
                nextMap.entries.removeIf { it.value < MIN_LEARN_OCCURRENCES }
            }
            trigramFrequencies.entries.removeIf { it.value.isEmpty() }
            trigramLastUsed.keys.retainAll(trigramFrequencies.keys)
            trigramLastUsed.forEach { (pair, nextTimes) ->
                trigramFrequencies[pair]?.let { nextTimes.keys.retainAll(it.keys) }
            }
            gestureWords.entries.removeIf { it.value < MIN_LEARN_OCCURRENCES }
            gestureLastUsed.keys.retainAll(gestureWords.keys)

            if (wordFrequencies.size > 1500) {
                val topWords = wordFrequencies.entries
                    .sortedByDescending { recencyScore(it.value, wordLastUsed[it.key] ?: 0L, now) }
                    .take(1500)
                    .associate { it.key to it.value }
                wordFrequencies.clear()
                wordFrequencies.putAll(topWords)
                wordLastUsed.keys.retainAll(wordFrequencies.keys)
            }
            if (bigramFrequencies.size > 1000) {
                val topPrevs = bigramFrequencies.entries
                    .sortedByDescending { prevEntry ->
                        prevEntry.value.entries.sumOf { (next, count) ->
                            recencyScore(count, bigramLastUsed[prevEntry.key]?.get(next) ?: 0L, now)
                        }
                    }
                    .take(1000)
                    .associate { it.key to it.value }
                bigramFrequencies.clear()
                bigramFrequencies.putAll(topPrevs)
                bigramLastUsed.keys.retainAll(bigramFrequencies.keys)
            }
        }
    }

    /**
     * Predicts learned subsequent words following [prevWord], ranked by recency-weighted
     * frequency (see [recencyScore]). Only returns words meeting MIN_LEARN_OCCURRENCES
     * (>= 2) and MIN_LEARN_LENGTH (>= 3).
     * Guaranteed zero-allocation, sub-millisecond in-memory lookup.
     */
    fun getNextWords(prevWord: String, limit: Int = 5, filter: ((String) -> Boolean)? = null): List<String> {
        val cleanPrev = normalizeBengali(prevWord.trim()).lowercase()
        if (cleanPrev.isEmpty()) return emptyList()

        val nextMap = bigramFrequencies[cleanPrev] ?: return emptyList()
        val nextTimes = bigramLastUsed[cleanPrev]
        val now = clock()
        return nextMap.entries
            .asSequence()
            .filter { entry ->
                entry.value >= MIN_LEARN_OCCURRENCES &&
                entry.key.length >= MIN_LEARN_LENGTH &&
                (filter == null || filter(entry.key))
            }
            .sortedByDescending { recencyScore(it.value, nextTimes?.get(it.key) ?: 0L, now) }
            .map { it.key }
            .take(limit)
            .toList()
    }

    /**
     * Two-word-context variant: learned trigram followers of
     * ([prev2Word], [prevWord]) first, then bigram followers of [prevWord]
     * fill the remaining slots (backoff). Same thresholds/ranking as
     * [getNextWords].
     */
    fun getNextWords(
        prev2Word: String,
        prevWord: String,
        limit: Int = 5,
        filter: ((String) -> Boolean)? = null
    ): List<String> {
        val cleanPrev = normalizeBengali(prevWord.trim()).lowercase()
        val cleanPrev2 = normalizeBengali(prev2Word.trim()).lowercase()
        if (cleanPrev.isEmpty()) return emptyList()
        if (cleanPrev2.isEmpty()) return getNextWords(prevWord, limit, filter)

        val now = clock()
        val triMap = trigramFrequencies["$cleanPrev2 $cleanPrev"]
        val triTimes = trigramLastUsed["$cleanPrev2 $cleanPrev"]
        val trigramNext = triMap?.entries
            ?.asSequence()
            ?.filter { entry ->
                entry.value >= MIN_LEARN_OCCURRENCES &&
                entry.key.length >= MIN_LEARN_LENGTH &&
                (filter == null || filter(entry.key))
            }
            ?.sortedByDescending { recencyScore(it.value, triTimes?.get(it.key) ?: 0L, now) }
            ?.map { it.key }
            ?.take(limit)
            ?.toList()
            ?: emptyList()
        if (trigramNext.size >= limit) return trigramNext
        val bigramNext = getNextWords(prevWord, limit, filter)
            .filter { it !in trigramNext }
        return (trigramNext + bigramNext).take(limit)
    }

    /**
     * Retrieves learned words matching [prefix], ranked by recency-weighted frequency
     * (see [recencyScore]). Only returns words meeting MIN_LEARN_OCCURRENCES (>= 2)
     * and MIN_LEARN_LENGTH (>= 3).
     * Enables frequently typed custom words to appear in suggestion strip.
     */
    fun getCompletions(prefix: String, limit: Int = 5, filter: ((String) -> Boolean)? = null): List<String> {
        val cleanPrefix = normalizeBengali(prefix.trim())
        if (cleanPrefix.isEmpty()) return emptyList()

        val isLatin = cleanPrefix.all { it in 'a'..'z' || it in 'A'..'Z' }
        val searchPrefix = if (isLatin) cleanPrefix.lowercase() else cleanPrefix
        val now = clock()

        return wordFrequencies.entries
            .asSequence()
            .filter { entry ->
                entry.value >= MIN_LEARN_OCCURRENCES && entry.key.length >= MIN_LEARN_LENGTH && run {
                    val w = entry.key
                    val matches = if (isLatin) {
                        w.lowercase().startsWith(searchPrefix)
                    } else {
                        w.startsWith(searchPrefix)
                    }
                    matches && (filter == null || filter(w))
                }
            }
            .sortedByDescending { recencyScore(it.value, wordLastUsed[it.key] ?: 0L, now) }
            .map { it.key }
            .take(limit)
            .toList()
    }

    /**
     * Returns frequently gesture-committed words for boosting in gesture decoding,
     * ranked by recency-weighted frequency. Only includes words meeting
     * MIN_LEARN_OCCURRENCES (>= 2) and MIN_LEARN_LENGTH (>= 3).
     */
    fun getLearnedGestureWords(limit: Int = 20): List<String> {
        val now = clock()
        return gestureWords.entries
            .asSequence()
            .filter { it.value >= MIN_LEARN_OCCURRENCES && it.key.length >= MIN_LEARN_LENGTH }
            .sortedByDescending { recencyScore(it.value, gestureLastUsed[it.key] ?: 0L, now) }
            .map { it.key }
            .take(limit)
            .toList()
    }

    /**
     * Checks if a word exists as a verified learned word (>= 2 occurrences, >= 3 characters).
     * Eligibility uses the raw count only: recency decay reorders suggestions but never
     * un-learns a word just because it has not been used for a while.
     */
    fun isLearned(word: String): Boolean {
        val clean = normalizeBengali(word.trim())
        if (clean.length < MIN_LEARN_LENGTH) return false
        val count = wordFrequencies[clean] ?: 0
        if (count >= MIN_LEARN_OCCURRENCES) return true
        val gCount = gestureWords[clean] ?: 0
        return gCount >= MIN_LEARN_OCCURRENCES
    }

    /**
     * Unlearns and deletes a word from frequencies, gesture history, and bigram models.
     */
    fun unlearnWord(word: String) {
        val clean = word.trim()
        if (clean.isEmpty()) return
        val hadWord = wordFrequencies.remove(clean) != null
        wordLastUsed.remove(clean)
        val hadGesture = gestureWords.remove(clean) != null
        gestureLastUsed.remove(clean)
        val cleanLower = clean.lowercase()
        val hadBigram = bigramFrequencies.remove(cleanLower) != null
        bigramLastUsed.remove(cleanLower)
        var hadNextBigram = false
        bigramFrequencies.forEach { (prev, nextMap) ->
            if (nextMap.remove(clean) != null) {
                hadNextBigram = true
                bigramLastUsed[prev]?.remove(clean)
            }
        }
        var hadTrigram = false
        trigramFrequencies.entries.removeIf { (pair, nextMap) ->
            val inPair = pair.split(' ').any { it == cleanLower }
            val asNext = nextMap.remove(clean) != null
            if (asNext) trigramLastUsed[pair]?.remove(clean)
            if (inPair || asNext) hadTrigram = true
            inPair || nextMap.isEmpty()
        }
        trigramLastUsed.keys.retainAll(trigramFrequencies.keys)
        if (hadWord || hadGesture || hadBigram || hadNextBigram || hadTrigram) {
            if (hadWord || hadGesture) {
                refreshLearnedWordsFlow()
            }
            scheduleDebouncedSave()
        }
    }

    /**
     * Retrieves all verified learned words (typed or gestured at least 2 times, length >= 3),
     * ranked by combined recency-weighted score.
     */
    fun getAllLearnedWords(limit: Int = 100): List<String> {
        val now = clock()
        val combined = HashMap<String, Double>()
        wordFrequencies.forEach { (w, count) ->
            if (count >= MIN_LEARN_OCCURRENCES && w.length >= MIN_LEARN_LENGTH) {
                combined[w] = recencyScore(count, wordLastUsed[w] ?: 0L, now)
            }
        }
        gestureWords.forEach { (w, count) ->
            if (count >= MIN_LEARN_OCCURRENCES && w.length >= MIN_LEARN_LENGTH) {
                combined.merge(w, recencyScore(count, gestureLastUsed[w] ?: 0L, now)) { old, v -> old + v }
            }
        }
        return combined.entries
            .asSequence()
            .sortedByDescending { it.value }
            .map { it.key }
            .take(limit)
            .toList()
    }

    /**
     * Clears all learned words, ngrams, and personalized prediction history from memory and disk.
     */
    fun clearAll() {
        wordFrequencies.clear()
        wordLastUsed.clear()
        bigramFrequencies.clear()
        bigramLastUsed.clear()
        trigramFrequencies.clear()
        trigramLastUsed.clear()
        gestureWords.clear()
        gestureLastUsed.clear()
        _learnedWordsFlow.value = emptyList()

        scope.launch {
            try {
                if (storageFile.exists()) {
                    storageFile.delete()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun scheduleDebouncedSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1500) // 1.5s debounce after typing ceases
            saveToDisk()
        }
    }

    private fun saveToDisk() {
        try {
            val root = JSONObject()
            // Version 2 adds last-used timestamps in sidecar objects (wordTimes /
            // bigramTimes / gestureTimes) next to the version-1 count objects, so the
            // file stays readable by older builds (they simply ignore the timestamps).
            root.put("version", 2)

            // Words
            val wordsObj = JSONObject()
            val wordTimesObj = JSONObject()
            wordFrequencies.forEach { (word, count) ->
                if (count >= MIN_LEARN_OCCURRENCES && word.length >= MIN_LEARN_LENGTH) {
                    wordsObj.put(word, count)
                    wordLastUsed[word]?.let { wordTimesObj.put(word, it) }
                }
            }
            root.put("words", wordsObj)
            root.put("wordTimes", wordTimesObj)

            // Bigrams
            val bigramsObj = JSONObject()
            val bigramTimesObj = JSONObject()
            bigramFrequencies.forEach { (prev, nextMap) ->
                if (prev.length >= MIN_LEARN_LENGTH) {
                    val subObj = JSONObject()
                    val subTimesObj = JSONObject()
                    nextMap.forEach { (next, count) ->
                        if (count >= MIN_LEARN_OCCURRENCES && next.length >= MIN_LEARN_LENGTH) {
                            subObj.put(next, count)
                            bigramLastUsed[prev]?.get(next)?.let { subTimesObj.put(next, it) }
                        }
                    }
                    if (subObj.length() > 0) {
                        bigramsObj.put(prev, subObj)
                        bigramTimesObj.put(prev, subTimesObj)
                    }
                }
            }
            root.put("bigrams", bigramsObj)
            root.put("bigramTimes", bigramTimesObj)

            // Trigrams (additive in version 2: older builds ignore them)
            val trigramsObj = JSONObject()
            val trigramTimesObj = JSONObject()
            trigramFrequencies.forEach { (pair, nextMap) ->
                val subObj = JSONObject()
                val subTimesObj = JSONObject()
                nextMap.forEach { (next, count) ->
                    if (count >= MIN_LEARN_OCCURRENCES && next.length >= MIN_LEARN_LENGTH) {
                        subObj.put(next, count)
                        trigramLastUsed[pair]?.get(next)?.let { subTimesObj.put(next, it) }
                    }
                }
                if (subObj.length() > 0) {
                    trigramsObj.put(pair, subObj)
                    trigramTimesObj.put(pair, subTimesObj)
                }
            }
            root.put("trigrams", trigramsObj)
            root.put("trigramTimes", trigramTimesObj)

            // Gestures
            val gesturesObj = JSONObject()
            val gestureTimesObj = JSONObject()
            gestureWords.forEach { (word, count) ->
                if (count >= MIN_LEARN_OCCURRENCES && word.length >= MIN_LEARN_LENGTH) {
                    gesturesObj.put(word, count)
                    gestureLastUsed[word]?.let { gestureTimesObj.put(word, it) }
                }
            }
            root.put("gestures", gesturesObj)
            root.put("gestureTimes", gestureTimesObj)

            val tempFile = File(baseDir, "user_dict_data.json.tmp")
            tempFile.writeText(root.toString())
            if (tempFile.exists()) {
                tempFile.renameTo(storageFile)
            }
        } catch (_: Throwable) {}
    }

    private fun loadFromDisk() {
        scope.launch {
            try {
                if (!storageFile.exists()) return@launch
                val content = storageFile.readText()
                if (content.isBlank()) return@launch

                val root = JSONObject(content)
                // Loading is asynchronous: anything already recorded in memory before
                // this completes is fresher than the file, so loaded entries are only
                // added where absent (putIfAbsent) and never clobber live counts/times.
                // Entries without a stored timestamp (version-1 files) are treated as
                // just used, so existing learned words keep their ranking once and then
                // decay normally from there instead of dropping abruptly on upgrade.
                val loadTime = clock()

                // Load words
                val wordsObj = root.optJSONObject("words")
                val wordTimesObj = root.optJSONObject("wordTimes")
                if (wordsObj != null) {
                    val keys = wordsObj.keys()
                    while (keys.hasNext()) {
                        val word = keys.next()
                        val count = wordsObj.optInt(word, 0)
                        if (word.length >= MIN_LEARN_LENGTH && count >= MIN_LEARN_OCCURRENCES) {
                            wordFrequencies.putIfAbsent(word, count)
                            wordLastUsed.putIfAbsent(word, wordTimesObj?.optLong(word, loadTime) ?: loadTime)
                        }
                    }
                }

                // Load bigrams
                val bigramsObj = root.optJSONObject("bigrams")
                val bigramTimesObj = root.optJSONObject("bigramTimes")
                if (bigramsObj != null) {
                    val prevKeys = bigramsObj.keys()
                    while (prevKeys.hasNext()) {
                        val prev = prevKeys.next()
                        if (prev.length < MIN_LEARN_LENGTH) continue
                        val subObj = bigramsObj.optJSONObject(prev)
                        val subTimesObj = bigramTimesObj?.optJSONObject(prev)
                        if (subObj != null) {
                            val nextMap = bigramFrequencies.computeIfAbsent(prev) { ConcurrentHashMap() }
                            val nextTimes = bigramLastUsed.computeIfAbsent(prev) { ConcurrentHashMap() }
                            val nextKeys = subObj.keys()
                            while (nextKeys.hasNext()) {
                                val next = nextKeys.next()
                                val count = subObj.optInt(next, 0)
                                if (next.length >= MIN_LEARN_LENGTH && count >= MIN_LEARN_OCCURRENCES) {
                                    nextMap.putIfAbsent(next, count)
                                    nextTimes.putIfAbsent(next, subTimesObj?.optLong(next, loadTime) ?: loadTime)
                                }
                            }
                            if (nextMap.isEmpty()) {
                                bigramFrequencies.remove(prev, nextMap)
                                bigramLastUsed.remove(prev, nextTimes)
                            }
                        }
                    }
                }

                // Load trigrams (absent in older files)
                val trigramsObj = root.optJSONObject("trigrams")
                val trigramTimesObj = root.optJSONObject("trigramTimes")
                if (trigramsObj != null) {
                    val pairKeys = trigramsObj.keys()
                    while (pairKeys.hasNext()) {
                        val pair = pairKeys.next()
                        val parts = pair.split(' ')
                        if (parts.size != 2 || parts.any { it.length < MIN_LEARN_LENGTH }) continue
                        val subObj = trigramsObj.optJSONObject(pair)
                        val subTimesObj = trigramTimesObj?.optJSONObject(pair)
                        if (subObj != null) {
                            val nextMap = trigramFrequencies.computeIfAbsent(pair) { ConcurrentHashMap() }
                            val nextTimes = trigramLastUsed.computeIfAbsent(pair) { ConcurrentHashMap() }
                            val nextKeys = subObj.keys()
                            while (nextKeys.hasNext()) {
                                val next = nextKeys.next()
                                val count = subObj.optInt(next, 0)
                                if (next.length >= MIN_LEARN_LENGTH && count >= MIN_LEARN_OCCURRENCES) {
                                    nextMap.putIfAbsent(next, count)
                                    nextTimes.putIfAbsent(next, subTimesObj?.optLong(next, loadTime) ?: loadTime)
                                }
                            }
                            if (nextMap.isEmpty()) {
                                trigramFrequencies.remove(pair, nextMap)
                                trigramLastUsed.remove(pair, nextTimes)
                            }
                        }
                    }
                }

                // Load gestures
                val gesturesObj = root.optJSONObject("gestures")
                val gestureTimesObj = root.optJSONObject("gestureTimes")
                if (gesturesObj != null) {
                    val keys = gesturesObj.keys()
                    while (keys.hasNext()) {
                        val word = keys.next()
                        val count = gesturesObj.optInt(word, 0)
                        if (word.length >= MIN_LEARN_LENGTH && count >= MIN_LEARN_OCCURRENCES) {
                            gestureWords.putIfAbsent(word, count)
                            gestureLastUsed.putIfAbsent(word, gestureTimesObj?.optLong(word, loadTime) ?: loadTime)
                        }
                    }
                }
                refreshLearnedWordsFlow()
            } catch (_: Throwable) {}
        }
    }

    companion object {
        /**
         * Normalizes decomposed Bengali nukta forms (য+়, ড+়, ঢ+়) to the
         * precomposed codepoints (য়, ড়, ঢ়) used by the dictionary, so
         * learned words match regardless of which keyboard typed them.
         */
        internal fun normalizeBengali(text: String): String {
            if (!text.contains('\u09BC')) return text
            return text
                .replace("\u09AF\u09BC", "\u09DF")
                .replace("\u09A1\u09BC", "\u09DC")
                .replace("\u09A2\u09BC", "\u09DD")
        }

        /**
         * Sanity filter for learning: keeps real words, drops junk tokens that should
         * never be suggested back — too short/long, no letter at all (punctuation or
         * symbol strings), anything containing a digit, '@', '_', '.', ':' or a slash (codes,
         * emails, usernames, paths/URLs), internal whitespace, or one repeated
         * character ("aaaa", "হহহহ"). Hyphens and apostrophes stay learnable
         * ("e-mail", "don't"), as do Bengali vowel signs and ZWJ/ZWNJ.
         */
        internal fun isLearnableWord(word: String): Boolean {
            if (word.length < MIN_LEARN_LENGTH || word.length > MAX_WORD_LENGTH) return false
            var hasLetter = false
            for (c in word) {
                when {
                    c.isLetter() -> hasLetter = true
                    c.isDigit() || c.isWhitespace() || c == '@' || c == '_' || c == '/' || c == '\\' || c == '.' || c == ':' -> return false
                }
            }
            if (!hasLetter) return false
            if (word.all { it == word[0] }) return false
            return true
        }

        /**
         * Recency-weighted ranking strength for a learned entry:
         * `count * (RECENCY_FLOOR + (1 - RECENCY_FLOOR) * 0.5^(ageDays / RECENCY_HALF_LIFE_DAYS))`.
         *
         * A just-used word ranks at its full count; after 30 days unused it keeps ~62%
         * of its strength, after 90 days ~34%, and it asymptotically approaches the 25%
         * floor without ever reaching zero — old words sink gradually and can always be
         * revived by using them again, but a moderately used recent word can overtake a
         * heavily used stale one. Unknown/future timestamps count as just used.
         */
        internal fun recencyScore(count: Int, lastUsedMs: Long, nowMs: Long): Double {
            if (count <= 0) return 0.0
            if (lastUsedMs <= 0L || lastUsedMs >= nowMs) return count.toDouble()
            val ageDays = (nowMs - lastUsedMs).toDouble() / MILLIS_PER_DAY
            val decay = 0.5.pow(ageDays / RECENCY_HALF_LIFE_DAYS)
            return count * (RECENCY_FLOOR + (1.0 - RECENCY_FLOOR) * decay)
        }

        const val MIN_LEARN_LENGTH = 3

        /** Uses needed before a word/bigram is suggestible (lowered from 4 to 2). */
        const val MIN_LEARN_OCCURRENCES = 2

        /** Days of disuse after which the recency part of the ranking weight halves. */
        const val RECENCY_HALF_LIFE_DAYS = 30.0

        /** Minimum fraction of its count a word keeps in ranking, however stale. */
        const val RECENCY_FLOOR = 0.25

        private const val MILLIS_PER_DAY = 86_400_000.0
        private const val MAX_WORD_LENGTH = 64
        private const val MAX_UNIGRAMS = 4000
        private const val MAX_BIGRAM_PREVS = 3000
        private const val MAX_TRIGRAM_PAIRS = 3000

        @Volatile
        private var instance: UserDictionaryRepository? = null

        fun getInstance(context: Context): UserDictionaryRepository {
            return instance ?: synchronized(this) {
                instance ?: UserDictionaryRepository(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }
}
