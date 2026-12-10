package com.codepotro.borno.feature.ime.phrases

import com.codepotro.borno.data.prefs.KiebordPreferences
import com.codepotro.borno.feature.ime.ui.toolbar.ToolbarAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class QuickPhrasesRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun addUpdateDeleteAndBlankTextRejected() {
        val repo = QuickPhrasesRepository(filesDir = tempFolder.root)
        assertNull(repo.add("Blank", "   "))
        assertEquals(0, repo.phrases.size)

        val greeting = repo.add("Greeting", "Assalamu alaikum, how are you?")!!
        val address = repo.add("", "House 1, Road 2\nDhaka")!!
        // Blank title falls back to the first line of the text.
        assertEquals("House 1, Road 2", address.title)
        assertEquals(listOf(greeting.id, address.id), repo.phrases.map { it.id })

        assertTrue(repo.update(greeting.id, "Salam", "Assalamu alaikum wa rahmatullah"))
        assertEquals("Salam", repo.phrases[0].title)
        assertEquals("Assalamu alaikum wa rahmatullah", repo.phrases[0].text)
        assertFalse(repo.update(greeting.id, "Salam", "  "))
        assertFalse(repo.update("missing-id", "x", "y"))

        repo.delete(greeting.id)
        assertEquals(listOf(address.id), repo.phrases.map { it.id })
    }

    @Test
    fun phrasesPersistAcrossInstances() {
        val repo = QuickPhrasesRepository(filesDir = tempFolder.root)
        repo.add("Multi", "line one\nline \"two\" \\ tab\tend", isPinned = true)
        repo.add("Second", "আসসালামু আলাইকুম")

        val reloaded = QuickPhrasesRepository(filesDir = tempFolder.root)
        assertEquals(2, reloaded.phrases.size)
        assertEquals("Multi", reloaded.phrases[0].title)
        assertTrue(reloaded.phrases[0].isPinned)
        assertEquals("line one\nline \"two\" \\ tab\tend", reloaded.phrases[0].text)
        assertEquals("আসসালামু আলাইকুম", reloaded.phrases[1].text)
    }

    @Test
    fun pinnedSortFirstAndMoveReordersWithinGroup() {
        val repo = QuickPhrasesRepository(filesDir = tempFolder.root)
        val a = repo.add("A", "a")!!
        val b = repo.add("B", "b")!!
        val c = repo.add("C", "c")!!

        repo.togglePin(c.id)
        assertEquals(listOf(c.id, a.id, b.id), repo.phrases.map { it.id })

        // Moving up across the pinned boundary is a no-op.
        repo.move(a.id, -1)
        assertEquals(listOf(c.id, a.id, b.id), repo.phrases.map { it.id })

        repo.move(b.id, -1)
        assertEquals(listOf(c.id, b.id, a.id), repo.phrases.map { it.id })

        repo.move(b.id, 1)
        assertEquals(listOf(c.id, a.id, b.id), repo.phrases.map { it.id })

        // Ends of the list do not wrap around.
        repo.move(c.id, -1)
        repo.move(b.id, 1)
        assertEquals(listOf(c.id, a.id, b.id), repo.phrases.map { it.id })

        repo.togglePin(c.id)
        assertEquals(listOf(c.id, a.id, b.id), repo.phrases.map { it.id })
        assertFalse(repo.phrases[0].isPinned)
    }

    @Test
    fun serializeParseRoundTripAndBareArray() {
        val phrases = listOf(
            QuickPhrase(id = "1", title = "One", text = "first", sortOrder = 1),
            QuickPhrase(id = "2", title = "Two", text = "second\nline", isPinned = true, sortOrder = 0)
        )
        val parsed = QuickPhraseLogic.parse(QuickPhraseLogic.serialize(phrases))
        assertEquals(listOf("2", "1"), parsed.map { it.id })
        assertEquals("second\nline", parsed[0].text)
        assertTrue(parsed[0].isPinned)

        val bare = QuickPhraseLogic.parse(
            """[{"title":"X","text":"hello"},{"title":"blank","text":" "}]"""
        )
        assertEquals(1, bare.size)
        assertEquals("hello", bare[0].text)

        assertTrue(QuickPhraseLogic.parse("").isEmpty())
        assertTrue(QuickPhraseLogic.parse("not json").isEmpty())
    }

    @Test
    fun exportImportMergesAndSkipsDuplicates() {
        val source = QuickPhrasesRepository(filesDir = tempFolder.newFolder("src"))
        source.add("Greeting", "Assalamu alaikum", isPinned = true)
        source.add("Sign-off", "Best regards")

        val bytes = ByteArrayOutputStream()
        assertEquals(2, source.exportTo(bytes))

        val target = QuickPhrasesRepository(filesDir = tempFolder.newFolder("dst"))
        target.add("greeting", "Assalamu alaikum") // duplicate, different case

        val result = target.importFrom(ByteArrayInputStream(bytes.toByteArray()))
        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrNull()!!.totalFound)
        assertEquals(1, result.getOrNull()!!.importedCount)
        assertEquals(1, result.getOrNull()!!.skippedDuplicates)
        assertEquals(2, target.phrases.size)
        assertTrue(target.phrases.any { it.title == "Sign-off" })

        val invalid = target.importFrom(ByteArrayInputStream("{}".toByteArray()))
        assertTrue(invalid.isFailure)
    }

    @Test
    fun sanitizeAndMoveLogic() {
        assertEquals("Hello world", QuickPhraseLogic.sanitizeTitle("  Hello   world ", "x"))
        assertEquals("First line", QuickPhraseLogic.sanitizeTitle("", "First line\nsecond"))
        assertEquals("trimmed", QuickPhraseLogic.sanitizeText("  trimmed\n"))

        val phrases = listOf(
            QuickPhrase(id = "a", title = "A", text = "a", sortOrder = 0),
            QuickPhrase(id = "b", title = "B", text = "b", sortOrder = 1)
        )
        assertEquals(
            listOf("b", "a"),
            QuickPhraseLogic.moved(phrases, "a", 1).map { it.id }
        )
        assertEquals(
            listOf("a", "b"),
            QuickPhraseLogic.moved(phrases, "missing", 1).map { it.id }
        )
    }

    @Test
    fun toolbarActionAndDrawerDefault() {
        assertNotNull(ToolbarAction.QUICK_PHRASES)
        assertEquals(ToolbarAction.QUICK_PHRASES, ToolbarAction.valueOf("QUICK_PHRASES"))
        val prefs = KiebordPreferences()
        assertTrue(
            "drawerTools must contain QUICK_PHRASES by default",
            prefs.drawerTools.contains("QUICK_PHRASES")
        )
        assertTrue(
            "pinnedTools must not contain QUICK_PHRASES by default",
            !prefs.pinnedTools.contains("QUICK_PHRASES")
        )
    }
}
