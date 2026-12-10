package com.codepotro.borno.feature.ime.translate

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TranslationProviderTest {

    // ---- MyMemory URL building ----

    @Test
    fun myMemoryUrlEncodesTextAndLangpair() {
        val url = MyMemoryProvider.buildUrl("আমি ভালো আছি & you?", "bn", "en", "")
        assertTrue(url.startsWith("https://api.mymemory.translated.net/get?q="))
        assertTrue(url.contains("langpair=bn%7Cen"))
        assertFalse(url.contains("&de="))
        // '&' inside the text must be encoded, not split parameters.
        assertTrue(url.contains("%26"))
    }

    @Test
    fun myMemoryUrlIncludesEmailWhenSet() {
        val url = MyMemoryProvider.buildUrl("Hello", "en", "bn", " user@example.com ")
        assertTrue(url.contains("&de=user%40example.com"))
    }

    // ---- MyMemory response parsing (fixtures shaped like the real API) ----

    @Test
    fun myMemoryParsesSuccess() {
        val body = """
            {"responseData":{"translatedText":"Ciao Mondo","match":1},
             "quotaFinished":false,"responseStatus":200,
             "matches":[{"id":"740569862","segment":"Hello World","translation":"Ciao Mondo"}]}
        """.trimIndent()
        assertEquals("Ciao Mondo", MyMemoryProvider.parseResponse(200, body))
    }

    @Test
    fun myMemoryParsesStringResponseStatus() {
        val body = """{"responseData":{"translatedText":"হ্যালো"},"quotaFinished":false,"responseStatus":"200"}"""
        assertEquals("হ্যালো", MyMemoryProvider.parseResponse(200, body))
    }

    @Test
    fun myMemoryQuotaFinishedThrowsQuota() {
        val body = """
            {"responseData":{"translatedText":"YOU USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY"},
             "quotaFinished":true,"responseStatus":403}
        """.trimIndent()
        try {
            MyMemoryProvider.parseResponse(200, body)
            fail("expected QuotaExceeded")
        } catch (e: TranslationException.QuotaExceeded) {
            assertTrue(e.message!!.contains("5,000"))
        }
    }

    @Test
    fun myMemoryInvalidPairThrowsProviderError() {
        val body = """
            {"responseData":{"translatedText":"INVALID TARGET LANGUAGE"},
             "quotaFinished":false,"responseStatus":403,"responseDetails":"INVALID TARGET LANGUAGE"}
        """.trimIndent()
        try {
            MyMemoryProvider.parseResponse(200, body)
            fail("expected ProviderError")
        } catch (e: TranslationException.ProviderError) {
            assertTrue(e.message!!.contains("language pair"))
        }
    }

    @Test
    fun myMemoryGarbageBodyThrowsProviderError() {
        try {
            MyMemoryProvider.parseResponse(502, "<html>bad gateway</html>")
            fail("expected ProviderError")
        } catch (e: TranslationException.ProviderError) {
            assertTrue(e.message!!.contains("502"))
        }
    }

    @Test
    fun myMemoryTranslateChunksLongTextAndJoins() = runBlocking {
        val seen = mutableListOf<String>()
        val transport = HttpTransport { _, url, _ ->
            seen += url
            200 to """{"responseData":{"translatedText":"X"},"quotaFinished":false,"responseStatus":200}"""
        }
        val longText = ("আমি প্রতিদিন বাংলা শিখি। ".repeat(60)).trim()
        val result = MyMemoryProvider(transport = transport).translate(longText, "bn", "en")
        assertTrue("expected chunking, got ${seen.size} request(s)", seen.size > 1)
        assertTrue(result.text.startsWith("X"))
        assertEquals("Translated by MyMemory", result.attribution)
    }

    // ---- LibreTranslate ----

    @Test
    fun libreEndpointNormalization() {
        assertEquals(
            "https://translate.example.com/translate",
            LibreTranslateProvider.normalizeEndpoint("https://translate.example.com/")
        )
        assertEquals(
            "https://translate.example.com/translate",
            LibreTranslateProvider.normalizeEndpoint("https://translate.example.com/translate")
        )
        assertNull(LibreTranslateProvider.normalizeEndpoint(""))
        assertNull(LibreTranslateProvider.normalizeEndpoint("translate.example.com"))
    }

    @Test
    fun libreRequestBodyEscapesAndIncludesKeyOnlyWhenSet() {
        val withKey = LibreTranslateProvider.buildRequestBody("say \"hi\"\nnow", "bn", "ar", "k1")
        assertTrue(withKey.contains("\"q\":\"say \\\"hi\\\"\\nnow\""))
        assertTrue(withKey.contains("\"source\":\"bn\""))
        assertTrue(withKey.contains("\"api_key\":\"k1\""))
        val noKey = LibreTranslateProvider.buildRequestBody("hi", "en", "bn", "")
        assertFalse(noKey.contains("api_key"))
    }

    @Test
    fun libreParsesSuccessAndErrors() {
        assertEquals(
            "مرحبا",
            LibreTranslateProvider.parseResponse(200, """{"translatedText":"مرحبا"}""")
        )
        try {
            LibreTranslateProvider.parseResponse(
                400,
                """{"error":"Visit https://portal.libretranslate.com to get an API key"}"""
            )
            fail("expected ProviderError")
        } catch (e: TranslationException.ProviderError) {
            assertTrue(e.message!!.contains("API key"))
        }
    }

    @Test
    fun libreWithoutUrlIsNotConfigured() = runBlocking {
        try {
            LibreTranslateProvider(baseUrl = "").translate("hello", "en", "bn")
            fail("expected NotConfigured")
        } catch (e: TranslationException.NotConfigured) {
            assertTrue(e.message!!.contains("Settings"))
        }
    }

    // ---- Chunking / helpers ----

    @Test
    fun chunkingRespectsByteLimitAndRoundTrips() {
        val text = ("বাংলা একটি সুন্দর ভাষা। ".repeat(80)).trim()
        val chunks = chunkForTranslation(text, maxBytes = 450)
        assertTrue(chunks.size > 1)
        assertEquals(text, chunks.joinToString(""))
        for (chunk in chunks) {
            assertTrue(chunk.toByteArray(Charsets.UTF_8).size <= 450)
        }
    }

    @Test
    fun chunkingShortTextIsSingleChunk() {
        assertEquals(listOf("hello"), chunkForTranslation("hello"))
        assertEquals(emptyList<String>(), chunkForTranslation(""))
    }

    @Test
    fun dropLastGraphemeHandlesConjunctsAndEmoji() {
        assertTrue(dropLastGrapheme("আমি ক্ষ").startsWith("আমি"))
        assertTrue(dropLastGrapheme("আমি ক্ষ").length < "আমি ক্ষ".length)
        assertEquals("hi", dropLastGrapheme("hi👋"))
        assertEquals("", dropLastGrapheme("a"))
        assertEquals("", dropLastGrapheme(""))
    }

    @Test
    fun scriptDetection() {
        assertEquals("bn", detectScriptLanguage("আমি ভালো আছি"))
        assertEquals("ar", detectScriptLanguage("السلام عليكم"))
        assertEquals("en", detectScriptLanguage("Hello there"))
        assertNull(detectScriptLanguage("12345 !!!"))
    }

    @Test
    fun languageCatalogDefaultsAndSearch() {
        assertEquals("bn", TranslateLanguages.all.first().code)
        assertTrue(TranslateLanguages.all.any { it.code == "ar" })
        assertEquals("Arabic", TranslateLanguages.byCode("ar").englishName)
        assertEquals("English", TranslateLanguages.byCode("xx").englishName)
        assertTrue(TranslateLanguages.search("bang").any { it.code == "bn" })
        assertTrue(TranslateLanguages.search("বাংলা").any { it.code == "bn" })
        assertEquals(TranslateLanguages.all, TranslateLanguages.search(""))
    }

    @Test
    fun factoryPicksProvider() {
        assertTrue(createTranslationProvider(TranslationConfig()) is MyMemoryProvider)
        assertTrue(
            createTranslationProvider(
                TranslationConfig(providerId = TranslationConfig.PROVIDER_LIBRETRANSLATE)
            ) is LibreTranslateProvider
        )
    }
}
