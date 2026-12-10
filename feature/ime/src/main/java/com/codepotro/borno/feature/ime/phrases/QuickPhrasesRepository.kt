package com.codepotro.borno.feature.ime.phrases

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import com.codepotro.borno.feature.ime.clipboard.BornoClipboardBackupHelper
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * One user-saved quick phrase / text snippet.
 *
 * [title] is the short label shown in the panel (a shortcut-like name);
 * [text] is the full text committed into the editor on tap. Pinned phrases
 * always sort above unpinned ones; [sortOrder] orders phrases within each
 * group and is what the move up/down controls change.
 */
data class QuickPhrase(
    val id: String = java.util.UUID.randomUUID().toString(),
    val title: String = "",
    val text: String = "",
    val isPinned: Boolean = false,
    val sortOrder: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

data class QuickPhraseImportResult(
    val totalFound: Int,
    val importedCount: Int,
    val skippedDuplicates: Int
)

/**
 * Pure ordering / (de)serialization logic for quick phrases, kept separate
 * from storage so it is unit-testable without Android.
 *
 * The on-disk file and the exported backup share one JSON format:
 * `{ "format": "kiebord-quick-phrases", "version": 1, "phrases": [...] }`.
 * Parsing also accepts a bare JSON array of phrase objects.
 */
object QuickPhraseLogic {

    const val BACKUP_FORMAT = "kiebord-quick-phrases"
    const val BACKUP_VERSION = 1
    const val MAX_TITLE_LENGTH = 80

    /** Display order: pinned first, then [QuickPhrase.sortOrder]. */
    fun sorted(phrases: List<QuickPhrase>): List<QuickPhrase> =
        phrases.sortedWith(
            compareByDescending<QuickPhrase> { it.isPinned }
                .thenBy { it.sortOrder }
                .thenByDescending { it.updatedAt }
                .thenBy { it.title.lowercase() }
        )

    /** Reassigns sortOrder 0..n-1 following the current display order. */
    fun normalized(phrases: List<QuickPhrase>): List<QuickPhrase> =
        sorted(phrases).mapIndexed { index, phrase -> phrase.copy(sortOrder = index) }

    /**
     * Moves [id] one step ([delta] -1 = up, +1 = down) in display order.
     * A phrase never crosses the pinned/unpinned boundary this way; pin or
     * unpin it to change groups. Returns the new normalized list, or the
     * normalized input when the move is not possible.
     */
    fun moved(phrases: List<QuickPhrase>, id: String, delta: Int): List<QuickPhrase> {
        val ordered = sorted(phrases).toMutableList()
        val index = ordered.indexOfFirst { it.id == id }
        if (index < 0 || delta == 0) return normalized(ordered)
        val target = index + if (delta > 0) 1 else -1
        if (target !in ordered.indices) return normalized(ordered)
        if (ordered[target].isPinned != ordered[index].isPinned) return normalized(ordered)
        val item = ordered.removeAt(index)
        ordered.add(target, item)
        // Reassign order in the swapped sequence directly: normalized()
        // would re-sort by the old sortOrder and undo the swap.
        return ordered.mapIndexed { i, phrase -> phrase.copy(sortOrder = i) }
    }

    /** Cleaned title, falling back to the first line of [text]. */
    fun sanitizeTitle(title: String, text: String): String {
        val clean = title.trim().replace(Regex("\\s+"), " ")
        if (clean.isNotEmpty()) return clean.take(MAX_TITLE_LENGTH)
        val firstLine = text.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        return firstLine.take(MAX_TITLE_LENGTH).ifEmpty { "Phrase" }
    }

    /** Full phrase text: only outer blank lines/spaces are trimmed. */
    fun sanitizeText(text: String): String = text.trim()

    fun serialize(phrases: List<QuickPhrase>): String {
        val ordered = sorted(phrases)
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"format\": \"").append(BACKUP_FORMAT).append("\",\n")
        sb.append("  \"version\": ").append(BACKUP_VERSION).append(",\n")
        sb.append("  \"phrases\": [\n")
        ordered.forEachIndexed { index, phrase ->
            sb.append("    {\n")
            sb.append("      \"id\": \"").append(BornoClipboardBackupHelper.escapeJson(phrase.id)).append("\",\n")
            sb.append("      \"title\": \"").append(BornoClipboardBackupHelper.escapeJson(phrase.title)).append("\",\n")
            sb.append("      \"text\": \"").append(BornoClipboardBackupHelper.escapeJson(phrase.text)).append("\",\n")
            sb.append("      \"isPinned\": ").append(phrase.isPinned).append(",\n")
            sb.append("      \"sortOrder\": ").append(phrase.sortOrder).append(",\n")
            sb.append("      \"updatedAt\": ").append(phrase.updatedAt).append("\n")
            sb.append("    }")
            if (index < ordered.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]\n")
        sb.append("}\n")
        return sb.toString()
    }

    /** Parses [serialize] output (or a bare array). Invalid entries are skipped. */
    fun parse(json: String): List<QuickPhrase> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return emptyList()
        val root = try {
            BornoClipboardBackupHelper.MiniJson.parse(trimmed)
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val dataList: List<*> = when (root) {
            is List<*> -> root
            is Map<*, *> -> (root["phrases"] as? List<*>)
                ?: (root["data"] as? List<*>)
                ?: emptyList<Any?>()
            else -> emptyList<Any?>()
        }

        val phrases = mutableListOf<QuickPhrase>()
        val seenIds = mutableSetOf<String>()
        dataList.forEachIndexed { index, element ->
            val map = element as? Map<*, *> ?: return@forEachIndexed
            val text = sanitizeText(map["text"] as? String ?: return@forEachIndexed)
            if (text.isEmpty()) return@forEachIndexed
            var id = (map["id"] as? String)?.takeIf { it.isNotBlank() }
                ?: java.util.UUID.randomUUID().toString()
            if (id in seenIds) id = java.util.UUID.randomUUID().toString()
            seenIds.add(id)
            val isPinned = when (val pin = map["isPinned"] ?: map["pinned"]) {
                is Boolean -> pin
                is Number -> pin.toInt() != 0
                is String -> pin == "1" || pin.equals("true", ignoreCase = true)
                else -> false
            }
            phrases.add(
                QuickPhrase(
                    id = id,
                    title = sanitizeTitle(map["title"] as? String ?: "", text),
                    text = text,
                    isPinned = isPinned,
                    sortOrder = (map["sortOrder"] as? Number)?.toInt() ?: index,
                    updatedAt = (map["updatedAt"] as? Number)?.toLong()
                        ?: System.currentTimeMillis()
                )
            )
        }
        return sorted(phrases)
    }

    /**
     * Merges [imported] into [existing], skipping duplicates (same title,
     * case-insensitive, and same text). Imported phrases keep their relative
     * order and are appended after the existing ones in their pin group.
     */
    fun merge(
        existing: List<QuickPhrase>,
        imported: List<QuickPhrase>
    ): Pair<List<QuickPhrase>, QuickPhraseImportResult> {
        val keys = existing.map { duplicateKey(it) }.toMutableSet()
        val ids = existing.map { it.id }.toMutableSet()
        var nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val merged = existing.toMutableList()
        var importedCount = 0
        var skipped = 0
        for (phrase in sorted(imported)) {
            val key = duplicateKey(phrase)
            if (key in keys) {
                skipped++
                continue
            }
            keys.add(key)
            val id = if (phrase.id in ids) {
                java.util.UUID.randomUUID().toString()
            } else {
                phrase.id
            }
            ids.add(id)
            merged.add(phrase.copy(id = id, sortOrder = nextOrder++))
            importedCount++
        }
        return normalized(merged) to QuickPhraseImportResult(
            totalFound = imported.size,
            importedCount = importedCount,
            skippedDuplicates = skipped
        )
    }

    private fun duplicateKey(phrase: QuickPhrase): String =
        phrase.title.trim().lowercase() + "\u0000" + phrase.text.trim()
}

/**
 * Local persistence for quick phrases, mirroring
 * [com.codepotro.borno.feature.ime.clipboard.SandboxedClipboardManager]:
 * a JSON file in filesDir plus a Compose snapshot list, shared as a
 * singleton between the IME panel and the settings screens.
 *
 * The file is small (user-typed snippets), so writes are synchronous;
 * that keeps the panel, settings and a following export consistent
 * without a write queue. It is not excluded from Android Auto Backup,
 * unlike clipboard history, so phrases survive a device restore;
 * explicit export/import lives in Backup & Restore settings.
 */
class QuickPhrasesRepository internal constructor(private val filesDir: File) {

    constructor(context: Context) : this(context.applicationContext.filesDir)

    /** Phrases in display order (pinned first). */
    val phrases = mutableStateListOf<QuickPhrase>()

    private val storageFile: File get() = File(filesDir, STORAGE_FILE_NAME)

    init {
        loadFromDisk()
    }

    /** Re-reads the file, e.g. when the panel opens after a settings edit. */
    @Synchronized
    fun reloadFromDisk() {
        loadFromDisk()
    }

    @Synchronized
    fun add(title: String, text: String, isPinned: Boolean = false): QuickPhrase? {
        val cleanText = QuickPhraseLogic.sanitizeText(text)
        if (cleanText.isEmpty()) return null
        val phrase = QuickPhrase(
            title = QuickPhraseLogic.sanitizeTitle(title, cleanText),
            text = cleanText,
            isPinned = isPinned,
            sortOrder = (phrases.maxOfOrNull { it.sortOrder } ?: -1) + 1
        )
        replaceAll(phrases + phrase)
        return phrases.firstOrNull { it.id == phrase.id }
    }

    @Synchronized
    fun update(id: String, title: String, text: String): Boolean {
        val cleanText = QuickPhraseLogic.sanitizeText(text)
        if (cleanText.isEmpty()) return false
        if (phrases.none { it.id == id }) return false
        replaceAll(
            phrases.map { phrase ->
                if (phrase.id == id) {
                    phrase.copy(
                        title = QuickPhraseLogic.sanitizeTitle(title, cleanText),
                        text = cleanText,
                        updatedAt = System.currentTimeMillis()
                    )
                } else {
                    phrase
                }
            }
        )
        return true
    }

    @Synchronized
    fun delete(id: String) {
        if (phrases.none { it.id == id }) return
        replaceAll(phrases.filter { it.id != id })
    }

    @Synchronized
    fun togglePin(id: String) {
        if (phrases.none { it.id == id }) return
        replaceAll(
            phrases.map { phrase ->
                if (phrase.id == id) phrase.copy(isPinned = !phrase.isPinned) else phrase
            }
        )
    }

    /** Moves a phrase one step up ([delta] -1) or down (+1) in its group. */
    @Synchronized
    fun move(id: String, delta: Int) {
        replaceAll(QuickPhraseLogic.moved(phrases.toList(), id, delta), alreadyNormalized = true)
    }

    /** Writes the backup JSON to [outputStream]; returns the phrase count. */
    fun exportTo(outputStream: OutputStream): Int {
        val snapshot = phrases.toList()
        outputStream.write(
            QuickPhraseLogic.serialize(snapshot).toByteArray(StandardCharsets.UTF_8)
        )
        outputStream.flush()
        return snapshot.size
    }

    /** Imports a backup produced by [exportTo], merging with existing phrases. */
    @Synchronized
    fun importFrom(inputStream: InputStream): Result<QuickPhraseImportResult> = runCatching {
        val content = String(inputStream.readBytes(), StandardCharsets.UTF_8)
        val imported = QuickPhraseLogic.parse(content)
        if (imported.isEmpty()) {
            throw IllegalArgumentException("No valid quick phrases found in backup file.")
        }
        val (merged, result) = QuickPhraseLogic.merge(phrases.toList(), imported)
        replaceAll(merged, alreadyNormalized = true)
        result
    }

    private fun replaceAll(updated: List<QuickPhrase>, alreadyNormalized: Boolean = false) {
        val ordered = if (alreadyNormalized) {
            QuickPhraseLogic.sorted(updated)
        } else {
            QuickPhraseLogic.normalized(updated)
        }
        phrases.clear()
        phrases.addAll(ordered)
        saveToDisk()
    }

    private fun loadFromDisk() {
        try {
            if (!storageFile.exists()) return
            val loaded = QuickPhraseLogic.parse(storageFile.readText())
            phrases.clear()
            phrases.addAll(QuickPhraseLogic.normalized(loaded))
        } catch (_: Exception) {
            // A corrupt file must never crash the keyboard; start empty and
            // let the next save overwrite it.
        }
    }

    private fun saveToDisk() {
        try {
            val parent = storageFile.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tempFile = File(filesDir, TEMP_FILE_NAME)
            tempFile.writeText(QuickPhraseLogic.serialize(phrases.toList()))
            if (storageFile.exists()) storageFile.delete()
            tempFile.renameTo(storageFile)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val STORAGE_FILE_NAME = "kiebord_quick_phrases_v1.json"
        private const val TEMP_FILE_NAME = "kiebord_quick_phrases_v1.tmp"

        @Volatile
        private var instance: QuickPhrasesRepository? = null

        fun getInstance(context: Context): QuickPhrasesRepository {
            return instance ?: synchronized(this) {
                instance ?: QuickPhrasesRepository(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }
}
