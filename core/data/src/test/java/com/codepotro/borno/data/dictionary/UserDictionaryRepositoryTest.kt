package com.codepotro.borno.data.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserDictionaryRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testWordBelowThresholdIsNotLearned() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // A single use is not learned yet (transient candidate, e.g. a one-off typo)
        repo.recordWord("developer")
        assertFalse(repo.isLearned("developer"))
        assertTrue(repo.getCompletions("dev").isEmpty())
        assertTrue(repo.getAllLearnedWords().isEmpty())

        // The 2nd use promotes it to learned/suggestible
        repo.recordWord("developer")
        assertTrue(repo.isLearned("developer"))
        assertEquals(listOf("developer"), repo.getCompletions("dev"))
        assertEquals(listOf("developer"), repo.getAllLearnedWords())
    }

    @Test
    fun testShortWordsAreNeverLearned() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // 1-letter and 2-letter English words
        repeat(4) {
            repo.recordWord("a")
            repo.recordWord("hi")
            repo.recordWord("to")
        }

        assertFalse(repo.isLearned("a"))
        assertFalse(repo.isLearned("hi"))
        assertFalse(repo.isLearned("to"))
        assertTrue(repo.getCompletions("h").isEmpty())
        assertTrue(repo.getAllLearnedWords().isEmpty())

        // 2-character Bengali words (e.g. "না", "সে")
        repeat(4) {
            repo.recordWord("না")
            repo.recordWord("সে")
        }

        assertFalse(repo.isLearned("না"))
        assertFalse(repo.isLearned("সে"))
        assertTrue(repo.getCompletions("ন").isEmpty())
        assertTrue(repo.getAllLearnedWords().isEmpty())
    }

    @Test
    fun testLearnedBengaliBigrams() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // Record "নাম" following "আমার": suggestible from the 2nd use
        repo.recordWord("নাম", prevWord = "আমার")
        assertTrue(repo.getNextWords("আমার").isEmpty()) // Not learned after a single use

        repo.recordWord("নাম", prevWord = "আমার")
        val nextWords = repo.getNextWords("আমার")
        assertEquals(listOf("নাম"), nextWords)
    }

    @Test
    fun testLearnedBigramRankingByFrequency() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // "আমার দেশ" typed 4 times, "আমার নাম" typed 5 times (more frequent ranks first)
        repeat(4) {
            repo.recordWord("দেশ", prevWord = "আমার")
        }
        repeat(5) {
            repo.recordWord("নাম", prevWord = "আমার")
        }

        val nextWords = repo.getNextWords("আমার")
        assertEquals("নাম", nextWords.firstOrNull())
        assertTrue(nextWords.contains("দেশ"))
    }

    @Test
    fun testReduplicatedWordsBigram() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // "খুব খুব" (khub khub) typed 4 times
        repeat(4) {
            repo.recordWord("খুব", prevWord = "খুব")
        }

        val nextWords = repo.getNextWords("খুব")
        assertEquals(listOf("খুব"), nextWords)
    }

    @Test
    fun testCompletionsForLearnedWords() {
        val repo = UserDictionaryRepository(tempFolder.root)

        repeat(4) {
            repo.recordWord("বাংলাদেশ")
            repo.recordWord("বাঙালি")
        }

        val completions = repo.getCompletions("বা")
        assertTrue(completions.contains("বাংলাদেশ"))
        assertTrue(completions.contains("বাঙালি"))
    }

    @Test
    fun testIsLearnedAndUnlearnWord() {
        val repo = UserDictionaryRepository(tempFolder.root)

        repeat(4) {
            repo.recordWord("kiebord", prevWord = "antigravity")
            repo.recordWord("swift", isGesture = true)
        }

        assertTrue(repo.isLearned("kiebord"))
        assertTrue(repo.isLearned("swift"))
        assertFalse(repo.isLearned("nonexistent"))

        // Bigram check
        assertEquals(listOf("kiebord"), repo.getNextWords("antigravity"))

        // Unlearn "kiebord"
        repo.unlearnWord("kiebord")
        assertFalse(repo.isLearned("kiebord"))
        assertTrue(repo.getNextWords("antigravity").isEmpty())

        // Unlearn "swift"
        repo.unlearnWord("swift")
        assertFalse(repo.isLearned("swift"))
    }

    @Test
    fun testGetAllLearnedWords() {
        val repo = UserDictionaryRepository(tempFolder.root)

        repeat(4) {
            repo.recordWord("apple")
        }
        repeat(9) {
            repo.recordWord("banana")
        }
        repeat(4) {
            repo.recordWord("cherry", isGesture = true)
        }

        val learned = repo.getAllLearnedWords()
        assertTrue(learned.contains("apple"))
        assertTrue(learned.contains("banana"))
        assertTrue(learned.contains("cherry"))
        assertEquals("banana", learned.first())
    }

    @Test
    fun testBengaliNextWordPredictionFromCombinedCorpus() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // Contextual Bengali bigrams matching bn.combined corpus pairs (length >= 3, recorded >= 2 times)
        // "আমাদের" -> "আগ্রহের", "দেশে"
        repeat(5) {
            repo.recordWord("আগ্রহের", prevWord = "আমাদের")
        }
        repeat(4) {
            repo.recordWord("দেশে", prevWord = "আমাদের")
        }

        // "অনেক" -> "সময়", "বেশি"
        repeat(5) {
            repo.recordWord("সময়", prevWord = "অনেক")
        }
        repeat(4) {
            repo.recordWord("বেশি", prevWord = "অনেক")
        }

        val amaderNext = repo.getNextWords("আমাদের")
        assertEquals(listOf("আগ্রহের", "দেশে"), amaderNext)

        val onekNext = repo.getNextWords("অনেক")
        assertEquals(listOf("সময়", "বেশি"), onekNext)
    }

    @Test
    fun testLearnedGestureWordPrioritization() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // Simulate choosing a gesture alternative
        repeat(4) {
            repo.recordWord("আমির", prevWord = "আমরা", isGesture = true)
        }

        val gestureWords = repo.getLearnedGestureWords(10)
        assertEquals(listOf("আমির"), gestureWords)

        val allLearned = repo.getAllLearnedWords(10)
        assertTrue(allLearned.contains("আমির"))
    }

    @Test
    fun testLearnedWordsFlowUpdatesOnRecordUnlearnAndClear() {
        val repo = UserDictionaryRepository(tempFolder.root)
        assertTrue(repo.learnedWordsFlow.value.isEmpty())

        repo.recordWord("বাংলা")
        assertTrue(repo.learnedWordsFlow.value.isEmpty())

        repo.recordWord("বাংলা")
        assertEquals(listOf("বাংলা"), repo.learnedWordsFlow.value)

        repeat(4) {
            repo.recordWord("hello")
        }
        assertTrue(repo.learnedWordsFlow.value.containsAll(listOf("বাংলা", "hello")))

        repo.unlearnWord("বাংলা")
        assertEquals(listOf("hello"), repo.learnedWordsFlow.value)

        repo.clearAll()
        assertTrue(repo.learnedWordsFlow.value.isEmpty())
    }

    @Test
    fun testRankingStrengthGrowsWithCount() {
        val repo = UserDictionaryRepository(tempFolder.root)

        repeat(2) { repo.recordWord("apple") }
        repeat(5) { repo.recordWord("apply") }

        // Same recency: the more-used word ranks first, both are suggestible from 2 uses
        assertEquals(listOf("apply", "apple"), repo.getCompletions("app"))
    }

    @Test
    fun testRecentWordOvertakesStaleWordButStaleWordIsNotDeleted() {
        var now = 1_700_000_000_000L
        val repo = UserDictionaryRepository(tempFolder.root) { now }
        val dayMs = 86_400_000L

        // "apple" used 4 times long ago
        repeat(4) { repo.recordWord("apple") }
        assertEquals(listOf("apple"), repo.getCompletions("app"))

        // 90 days later "apply" is used 3 times: recency lets it overtake
        // (apple score ~= 4 * 0.34 = 1.37 < apply score 3.0)
        now += 90 * dayMs
        repeat(3) { repo.recordWord("apply") }
        assertEquals(listOf("apply", "apple"), repo.getCompletions("app"))

        // Decay reorders but never un-learns: apple is still learned/suggestible
        assertTrue(repo.isLearned("apple"))
        assertTrue(repo.getAllLearnedWords().contains("apple"))

        // Even after years unused it stays learned (score approaches the 25% floor)
        now += 5 * 365 * dayMs
        assertTrue(repo.isLearned("apple"))
        assertTrue(repo.getCompletions("app").contains("apple"))
    }

    @Test
    fun testBigramRecencyRanking() {
        var now = 1_700_000_000_000L
        val repo = UserDictionaryRepository(tempFolder.root) { now }
        val dayMs = 86_400_000L

        // "আমার দেশ" 4 times long ago, then "আমার নাম" twice recently
        repeat(4) { repo.recordWord("দেশ", prevWord = "আমার") }
        now += 90 * dayMs
        repeat(2) { repo.recordWord("নাম", prevWord = "আমার") }

        // Recent bigram (score 2.0) overtakes stale one (score ~= 1.37), stale still offered
        assertEquals(listOf("নাম", "দেশ"), repo.getNextWords("আমার"))
    }

    @Test
    fun testRecencyScoreDecayAndFloor() {
        val now = 1_700_000_000_000L
        val dayMs = 86_400_000L

        // Just used: full count
        assertEquals(4.0, UserDictionaryRepository.recencyScore(4, now, now), 0.001)
        // 30 days (one half-life): 4 * (0.25 + 0.75 * 0.5) = 2.5
        assertEquals(2.5, UserDictionaryRepository.recencyScore(4, now - 30 * dayMs, now), 0.001)
        // Very stale: approaches but never drops below the 25% floor (4 * 0.25 = 1.0)
        val ancient = UserDictionaryRepository.recencyScore(4, now - 3650 * dayMs, now)
        assertTrue(ancient >= 1.0)
        assertTrue(ancient < 1.01)
        // Monotonic: fresher always scores higher for the same count
        assertTrue(
            UserDictionaryRepository.recencyScore(4, now - dayMs, now) >
                UserDictionaryRepository.recencyScore(4, now - 60 * dayMs, now)
        )
    }

    @Test
    fun testJunkWordsAreNeverLearned() {
        val repo = UserDictionaryRepository(tempFolder.root)

        val junk = listOf(
            "aaaa",            // single repeated character
            "হহহহ",            // single repeated Bengali character
            "abc123",          // contains digits (code-like)
            "user@example",    // email-like
            "hello_world",     // username-like
            "example/com",     // path/URL-like
            "example.com",     // domain-like
            "!!!",             // no letter at all
            "two words"        // internal whitespace
        )
        repeat(5) {
            junk.forEach { repo.recordWord(it) }
        }

        junk.forEach { assertFalse("junk learned: $it", repo.isLearned(it)) }
        assertTrue(repo.getAllLearnedWords().isEmpty())

        // Junk as previous word does not create a bigram either
        repeat(3) { repo.recordWord("নাম", prevWord = "abc123") }
        assertTrue(repo.getNextWords("abc123").isEmpty())

        // Hyphenated/apostrophe words are still learnable
        repeat(2) {
            repo.recordWord("e-mail")
            repo.recordWord("don't")
        }
        assertTrue(repo.isLearned("e-mail"))
        assertTrue(repo.isLearned("don't"))
    }

    @Test
    fun testRecordCorrectionDemotesWordAndBigram() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // Learned after 2 uses; one immediate correction drops it back below threshold
        repeat(2) { repo.recordWord("developr", prevWord = "antigravity") }
        assertTrue(repo.isLearned("developr"))
        assertEquals(listOf("developr"), repo.getNextWords("antigravity"))

        repo.recordCorrection("developr", prevWord = "antigravity")
        assertFalse(repo.isLearned("developr"))
        assertTrue(repo.getCompletions("dev").isEmpty())
        assertTrue(repo.getNextWords("antigravity").isEmpty())

        // A well-established word only loses one count per correction
        repeat(5) { repo.recordWord("developer") }
        repo.recordCorrection("developer")
        assertTrue(repo.isLearned("developer"))
        assertEquals(listOf("developer"), repo.getCompletions("dev"))
    }

    @Test
    fun testLearnedTrigramsTwoWordContext() {
        val repo = UserDictionaryRepository(tempFolder.root)

        // Bigram context alone: ভালো -> করে is the learned habit.
        repeat(3) { repo.recordWord("করে", prevWord = "ভালো") }
        // Two-word context: আমি ভালো -> আছি.
        repo.recordWord("আছি", prevWord = "ভালো", prev2Word = "আমি")
        // Not suggestible after a single use, even with two-word context.
        assertEquals(listOf("করে"), repo.getNextWords("আমি", "ভালো"))

        repo.recordWord("আছি", prevWord = "ভালো", prev2Word = "আমি")
        // Trigram follower leads, bigram follower backs off behind it.
        assertEquals(listOf("আছি", "করে"), repo.getNextWords("আমি", "ভালো"))
        // Unknown prev2 falls back to plain bigram prediction.
        assertEquals(repo.getNextWords("ভালো"), repo.getNextWords("অজানা", "ভালো"))
        // Unlearning the follower removes it from trigram predictions too.
        repo.unlearnWord("আছি")
        assertEquals(listOf("করে"), repo.getNextWords("আমি", "ভালো"))
    }
}
