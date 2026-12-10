package com.codepotro.borno.feature.ime.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.BreakIterator

/**
 * In-keyboard translation.
 *
 * Provider choice (researched 2026-12):
 *  - MyMemory (default): genuinely keyless. Anonymous use is capped at
 *    5,000 characters/day per IP; adding the user's own contact email in the
 *    `de` parameter raises it to 50,000/day. No account or key needed, but
 *    quality is translation-memory + MT, so it varies. Each request's `q`
 *    is limited to 500 UTF-8 bytes, so longer text is chunked.
 *  - LibreTranslate (optional): the public libretranslate.com instance now
 *    requires a paid API key and the free community mirrors are unreliable,
 *    so this is only offered with a user-supplied instance URL (self-hosted
 *    is free/unmetered) and optional API key.
 *  - DeepL / Google / Microsoft all require an account + key (and usually a
 *    billing account) even for their free tiers, so they are not bundled.
 *  - Argos offline was rejected for now: it does support Bengali
 *    (bn<->en models ~71 MB per direction, Arabic similar), but there is no
 *    maintained Android/Kotlin runtime; it would mean shipping CTranslate2
 *    + SentencePiece native code and ~140-230 MB of models for bn/en/ar.
 *
 * No API key or email is ever hardcoded: anything credential-like comes from
 * the user's own settings.
 */

data class TranslateLanguage(val code: String, val englishName: String, val nativeName: String)

object TranslateLanguages {
    // Bangla / English / Arabic first: the default audience for this fork.
    // Codes are the intersection understood by MyMemory and LibreTranslate.
    val all: List<TranslateLanguage> = listOf(
        TranslateLanguage("bn", "Bangla", "বাংলা"),
        TranslateLanguage("en", "English", "English"),
        TranslateLanguage("ar", "Arabic", "العربية"),
        TranslateLanguage("hi", "Hindi", "हिन्दी"),
        TranslateLanguage("ur", "Urdu", "اردو"),
        TranslateLanguage("es", "Spanish", "Español"),
        TranslateLanguage("fr", "French", "Français"),
        TranslateLanguage("de", "German", "Deutsch"),
        TranslateLanguage("it", "Italian", "Italiano"),
        TranslateLanguage("pt", "Portuguese", "Português"),
        TranslateLanguage("ru", "Russian", "Русский"),
        TranslateLanguage("tr", "Turkish", "Türkçe"),
        TranslateLanguage("fa", "Persian", "فارسی"),
        TranslateLanguage("zh", "Chinese", "中文"),
        TranslateLanguage("ja", "Japanese", "日本語"),
        TranslateLanguage("ko", "Korean", "한국어"),
        TranslateLanguage("id", "Indonesian", "Bahasa Indonesia"),
        TranslateLanguage("ms", "Malay", "Bahasa Melayu"),
        TranslateLanguage("th", "Thai", "ไทย"),
        TranslateLanguage("vi", "Vietnamese", "Tiếng Việt"),
        TranslateLanguage("nl", "Dutch", "Nederlands"),
        TranslateLanguage("pl", "Polish", "Polski"),
        TranslateLanguage("uk", "Ukrainian", "Українська"),
        TranslateLanguage("sv", "Swedish", "Svenska"),
        TranslateLanguage("da", "Danish", "Dansk"),
        TranslateLanguage("fi", "Finnish", "Suomi"),
        TranslateLanguage("nb", "Norwegian", "Norsk"),
        TranslateLanguage("cs", "Czech", "Čeština"),
        TranslateLanguage("el", "Greek", "Ελληνικά"),
        TranslateLanguage("he", "Hebrew", "עברית"),
        TranslateLanguage("ro", "Romanian", "Română"),
        TranslateLanguage("hu", "Hungarian", "Magyar"),
        TranslateLanguage("ta", "Tamil", "தமிழ்"),
        TranslateLanguage("te", "Telugu", "తెలుగు"),
        TranslateLanguage("ml", "Malayalam", "മലയാളം"),
        TranslateLanguage("mr", "Marathi", "मराठी"),
        TranslateLanguage("ne", "Nepali", "नेपाली"),
        TranslateLanguage("si", "Sinhala", "සිංහල"),
        TranslateLanguage("my", "Burmese", "မြန်မာ"),
        TranslateLanguage("km", "Khmer", "ខ្មែរ"),
        TranslateLanguage("ps", "Pashto", "پښتو"),
        TranslateLanguage("az", "Azerbaijani", "Azərbaycan"),
        TranslateLanguage("sw", "Swahili", "Kiswahili")
    )

    fun byCode(code: String): TranslateLanguage =
        all.firstOrNull { it.code == code } ?: all.first { it.code == "en" }

    fun search(query: String): List<TranslateLanguage> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return all
        return all.filter {
            it.code.startsWith(q) || it.englishName.lowercase().contains(q) || it.nativeName.contains(query.trim())
        }
    }
}

/** Where the text being translated came from; drives Insert vs Replace. */
enum class TranslateCaptureKind { SELECTION, BEFORE_CURSOR, MANUAL, NONE, BLOCKED }

data class TranslateCapture(
    val text: String = "",
    val kind: TranslateCaptureKind = TranslateCaptureKind.NONE
)

data class TranslationResult(
    val text: String,
    val providerName: String,
    /** Attribution line the UI must show, if the provider asks for one. */
    val attribution: String? = null
)

sealed class TranslationException(message: String) : Exception(message) {
    class QuotaExceeded(message: String) : TranslationException(message)
    class ProviderError(message: String) : TranslationException(message)
    class Network(message: String) : TranslationException(message)
    class NotConfigured(message: String) : TranslationException(message)
}

data class TranslationConfig(
    val providerId: String = PROVIDER_MYMEMORY,
    val myMemoryEmail: String = "",
    val libreTranslateUrl: String = "",
    val libreTranslateApiKey: String = ""
) {
    companion object {
        const val PROVIDER_MYMEMORY = "mymemory"
        const val PROVIDER_LIBRETRANSLATE = "libretranslate"
    }
}

interface TranslationProvider {
    val displayName: String
    suspend fun translate(text: String, sourceCode: String, targetCode: String): TranslationResult
}

/** Minimal HTTP seam so providers are unit-testable without a network. */
fun interface HttpTransport {
    /** Returns (HTTP status, body). Implementations run on the caller's thread. */
    fun execute(method: String, url: String, jsonBody: String?): Pair<Int, String>
}

object UrlConnectionTransport : HttpTransport {
    override fun execute(method: String, url: String, jsonBody: String?): Pair<Int, String> {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            requestMethod = method
            setRequestProperty("User-Agent", "Kiebord-Android")
            setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (jsonBody != null) {
                connection.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return status to body
        } finally {
            connection.disconnect()
        }
    }
}

private val lenientJson = Json { ignoreUnknownKeys = true }

internal fun parseJsonObject(body: String): JsonObject? =
    try {
        lenientJson.parseToJsonElement(body).jsonObject
    } catch (_: Exception) {
        null
    }

/**
 * Splits [text] into chunks of at most [maxBytes] UTF-8 bytes, preferring to
 * break after sentence punctuation, then at whitespace. Joining the chunks
 * with "" reproduces the input exactly, so callers can translate chunk-wise
 * and concatenate (each chunk keeps its trailing separator).
 */
fun chunkForTranslation(text: String, maxBytes: Int = 450): List<String> {
    require(maxBytes >= 16) { "maxBytes too small" }
    if (text.isEmpty()) return emptyList()
    if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return listOf(text)

    val chunks = mutableListOf<String>()
    var rest = text
    while (rest.isNotEmpty()) {
        if (rest.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            chunks += rest
            break
        }
        // Largest prefix that fits, without splitting a surrogate pair.
        var end = 0
        var bytes = 0
        while (end < rest.length) {
            val cp = rest.codePointAt(end)
            val cpBytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + cpBytes > maxBytes) break
            bytes += cpBytes
            end += Character.charCount(cp)
        }
        if (end == 0) end = Character.charCount(rest.codePointAt(0))
        val window = rest.substring(0, end)
        val breakAt = bestBreakIndex(window)
        val cut = if (breakAt > 0) breakAt else end
        chunks += rest.substring(0, cut)
        rest = rest.substring(cut)
    }
    return chunks
}

private fun bestBreakIndex(window: String): Int {
    // Prefer the last sentence end (kept with the chunk), else last whitespace.
    var sentence = -1
    for (i in window.indices) {
        if (window[i] in ".!?।\n") sentence = i + 1
    }
    if (sentence > window.length / 3) return sentence
    val space = window.lastIndexOf(' ')
    if (space > window.length / 3) return space + 1
    return if (sentence > 0) sentence else if (space > 0) space + 1 else -1
}

/** Removes the last grapheme cluster (Bengali conjuncts, emoji, combining marks). */
fun dropLastGrapheme(text: String): String {
    if (text.isEmpty()) return text
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val last = iterator.last()
    val previous = iterator.previous()
    return if (previous == BreakIterator.DONE || previous >= last) "" else text.substring(0, previous)
}

/**
 * Cheap script heuristic used only to pre-flip the language pair when the
 * captured text is clearly in the current *target* language. Returns a
 * language code ("bn", "ar", "en") or null when unsure.
 */
fun detectScriptLanguage(text: String): String? {
    var bn = 0
    var ar = 0
    var latin = 0
    for (ch in text) {
        when (ch.code) {
            in 0x0980..0x09FF -> bn++
            in 0x0600..0x06FF, in 0x0750..0x077F, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> ar++
            in 'a'.code..'z'.code, in 'A'.code..'Z'.code -> latin++
        }
    }
    val best = maxOf(bn, ar, latin)
    if (best == 0) return null
    return when (best) {
        bn -> "bn"
        ar -> "ar"
        else -> "en"
    }
}

class MyMemoryProvider(
    private val email: String = "",
    private val transport: HttpTransport = UrlConnectionTransport
) : TranslationProvider {

    override val displayName: String = "MyMemory"

    override suspend fun translate(text: String, sourceCode: String, targetCode: String): TranslationResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw TranslationException.ProviderError("Nothing to translate")
        val out = StringBuilder()
        for (chunk in chunkForTranslation(trimmed)) {
            // Keep the chunk's trailing separator out of the request, then re-add it.
            val core = chunk.trimEnd()
            if (core.isEmpty()) {
                out.append(chunk)
                continue
            }
            out.append(translateChunk(core, sourceCode, targetCode))
            out.append(chunk.substring(core.length))
        }
        return TranslationResult(
            text = out.toString().trim(),
            providerName = displayName,
            attribution = "Translated by MyMemory"
        )
    }

    private suspend fun translateChunk(text: String, sourceCode: String, targetCode: String): String {
        val url = buildUrl(text, sourceCode, targetCode, email)
        val (status, body) = try {
            withContext(Dispatchers.IO) { transport.execute("GET", url, null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw TranslationException.Network("No connection to MyMemory. Check your internet and try again.")
        }
        return parseResponse(status, body)
    }

    companion object {
        fun buildUrl(text: String, sourceCode: String, targetCode: String, email: String): String {
            val q = URLEncoder.encode(text, "UTF-8")
            val langpair = URLEncoder.encode("$sourceCode|$targetCode", "UTF-8")
            val base = "https://api.mymemory.translated.net/get?q=$q&langpair=$langpair"
            val de = email.trim()
            return if (de.isEmpty()) base else base + "&de=" + URLEncoder.encode(de, "UTF-8")
        }

        /**
         * MyMemory reports many failures as HTTP 200 with the error inside
         * `responseData.translatedText`, `quotaFinished` and a non-200
         * `responseStatus` (which may be a string), so all three are checked.
         */
        fun parseResponse(httpStatus: Int, body: String): String {
            val root = parseJsonObject(body)
                ?: throw TranslationException.ProviderError("Unexpected response from MyMemory (HTTP $httpStatus)")
            val quotaFinished = (root["quotaFinished"] as? JsonPrimitive)?.booleanOrNull == true
            val responseStatus = (root["responseStatus"] as? JsonPrimitive)?.let {
                it.intOrNull ?: it.contentOrNull?.toIntOrNull()
            }
            val translated = (root["responseData"] as? JsonObject)
                ?.get("translatedText")?.let { (it as? JsonPrimitive)?.contentOrNull }
            val details = (root["responseDetails"] as? JsonPrimitive)?.contentOrNull.orEmpty()

            if (quotaFinished || (translated != null && translated.contains("QUERY LENGTH LIMIT EXCEEDED", true)) ||
                (translated != null && translated.contains("YOU USED ALL AVAILABLE FREE TRANSLATIONS", true))
            ) {
                throw TranslationException.QuotaExceeded(
                    "MyMemory free daily limit reached (5,000 characters/day, or 50,000 with your email in " +
                        "Settings → Translation). Try again tomorrow or switch provider."
                )
            }
            if (httpStatus !in 200..299 || (responseStatus != null && responseStatus != 200)) {
                val hint = when {
                    details.contains("INVALID", true) || (translated?.contains("INVALID", true) == true) ->
                        "MyMemory does not support this language pair."
                    else -> "MyMemory error (HTTP $httpStatus${responseStatus?.let { ", status $it" } ?: ""})."
                }
                throw TranslationException.ProviderError(hint)
            }
            if (translated.isNullOrBlank()) {
                throw TranslationException.ProviderError("MyMemory returned an empty translation.")
            }
            if (translated.contains("INVALID TARGET LANGUAGE", true) ||
                translated.contains("INVALID SOURCE LANGUAGE", true) ||
                translated.contains("NO QUERY SPECIFIED", true)
            ) {
                throw TranslationException.ProviderError("MyMemory does not support this language pair.")
            }
            return translated
        }
    }
}

class LibreTranslateProvider(
    private val baseUrl: String,
    private val apiKey: String = "",
    private val transport: HttpTransport = UrlConnectionTransport
) : TranslationProvider {

    override val displayName: String = "LibreTranslate"

    override suspend fun translate(text: String, sourceCode: String, targetCode: String): TranslationResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw TranslationException.ProviderError("Nothing to translate")
        val endpoint = normalizeEndpoint(baseUrl)
            ?: throw TranslationException.NotConfigured(
                "Set your LibreTranslate instance URL in Settings → Translation " +
                    "(the public instance needs a paid key; self-hosting is free)."
            )
        val payload = buildRequestBody(trimmed, sourceCode, targetCode, apiKey)
        val (status, body) = try {
            withContext(Dispatchers.IO) { transport.execute("POST", endpoint, payload) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw TranslationException.Network("Could not reach your LibreTranslate instance. Check the URL and connection.")
        }
        return TranslationResult(
            text = parseResponse(status, body),
            providerName = displayName,
            attribution = "Translated by LibreTranslate"
        )
    }

    companion object {
        /** Accepts "https://host", "https://host/" or a full ".../translate" URL. */
        fun normalizeEndpoint(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return null
            return if (trimmed.endsWith("/translate")) trimmed else "$trimmed/translate"
        }

        fun buildRequestBody(text: String, sourceCode: String, targetCode: String, apiKey: String): String {
            val obj = linkedMapOf<String, String>(
                "q" to text,
                "source" to sourceCode,
                "target" to targetCode,
                "format" to "text"
            )
            if (apiKey.isNotBlank()) obj["api_key"] = apiKey.trim()
            return obj.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
                "\"$k\":${jsonString(v)}"
            }
        }

        fun parseResponse(httpStatus: Int, body: String): String {
            val root = parseJsonObject(body)
            val error = (root?.get("error") as? JsonPrimitive)?.contentOrNull
            if (httpStatus !in 200..299 || error != null) {
                val message = when {
                    error?.contains("api key", true) == true ->
                        "This LibreTranslate instance requires an API key. Add yours in Settings → Translation."
                    httpStatus == 429 -> "LibreTranslate rate limit reached. Wait a moment and try again."
                    !error.isNullOrBlank() -> "LibreTranslate: $error"
                    else -> "LibreTranslate error (HTTP $httpStatus)."
                }
                throw TranslationException.ProviderError(message)
            }
            val translated = (root?.get("translatedText") as? JsonPrimitive)?.contentOrNull
            if (translated.isNullOrBlank()) {
                throw TranslationException.ProviderError("LibreTranslate returned an empty translation.")
            }
            return translated
        }

        private fun jsonString(value: String): String = buildString {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }
    }
}

fun createTranslationProvider(config: TranslationConfig): TranslationProvider =
    when (config.providerId) {
        TranslationConfig.PROVIDER_LIBRETRANSLATE ->
            LibreTranslateProvider(config.libreTranslateUrl, config.libreTranslateApiKey)
        else -> MyMemoryProvider(config.myMemoryEmail)
    }
