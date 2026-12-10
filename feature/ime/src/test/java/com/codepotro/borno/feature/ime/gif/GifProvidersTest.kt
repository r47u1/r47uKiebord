package com.codepotro.borno.feature.ime.gif

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GifProvidersTest {

    private class FakeTransport(private val body: String) : GifHttpTransport {
        var lastUrl: String? = null
        override fun get(url: String, provider: GifProviderType): String {
            lastUrl = url
            return body
        }
    }

    // ---- KLIPY ----

    private val klipyFixture = """
        {
          "result": true,
          "data": {
            "data": [
              {
                "id": 8041071659142944,
                "slug": "hello-hi-662",
                "title": "Hello",
                "type": "gif",
                "file": {
                  "hd": {"gif": {"url": "https://static.klipy.com/hd.gif", "width": 498, "height": 498}},
                  "md": {"gif": {"url": "https://static.klipy.com/md.gif", "width": 320, "height": 320}},
                  "sm": {"gif": {"url": "https://static.klipy.com/sm.gif", "width": 220, "height": 220}},
                  "xs": {
                    "gif": {"url": "https://static.klipy.com/xs.gif", "width": 120, "height": 120},
                    "jpg": {"url": "https://static.klipy.com/xs.jpg", "width": 120, "height": 120}
                  }
                }
              },
              {
                "id": 123,
                "slug": "sponsored",
                "title": "Ad",
                "type": "ad",
                "file": {"md": {"gif": {"url": "https://example.com/ad.gif"}}}
              },
              {
                "id": 456,
                "slug": "no-file",
                "title": "Broken"
              }
            ],
            "current_page": 1,
            "per_page": 24,
            "has_next": true
          }
        }
    """.trimIndent()

    @Test
    fun klipyParsesItemsAndFiltersAdsAndBroken() {
        val provider = KlipyGifProvider("test-key", FakeTransport(klipyFixture))
        val page = provider.parsePage(klipyFixture, limit = 24, offset = 0)
        assertEquals(1, page.items.size)
        val item = page.items[0]
        assertEquals("8041071659142944", item.id)
        assertEquals("Hello", item.title)
        assertEquals("https://static.klipy.com/xs.gif", item.previewUrl)
        assertEquals("https://static.klipy.com/md.gif", item.fullUrl)
        assertEquals(320, item.width)
        assertEquals("https://klipy.com/gifs/hello-hi-662", item.sourcePageUrl)
        assertEquals(24, page.nextOffset)
    }

    @Test
    fun klipyLastPageHasNoNextOffset() {
        val body = klipyFixture.replace("\"has_next\": true", "\"has_next\": false")
        val provider = KlipyGifProvider("test-key", FakeTransport(body))
        assertNull(provider.parsePage(body, limit = 24, offset = 24).nextOffset)
    }

    @Test
    fun klipySearchUrlEncodesQueryAndMapsOffsetToPage() {
        val provider = KlipyGifProvider("my key", FakeTransport("{}"))
        val url = provider.searchUrl("happy cat & dog", limit = 24, offset = 48)
        assertTrue(url.startsWith("https://api.klipy.com/api/v1/my%20key/gifs/search?"))
        assertTrue(url.contains("q=happy%20cat%20%26%20dog"))
        assertTrue(url.contains("page=3"))
        assertTrue(url.contains("per_page=24"))
        assertTrue(url.contains("content_filter=medium"))
    }

    @Test
    fun klipyTrendingUrlAndLimitClamp() {
        val provider = KlipyGifProvider("k", FakeTransport("{}"))
        val url = provider.trendingUrl(limit = 500, offset = 0)
        assertTrue(url.contains("/gifs/trending?"))
        assertTrue(url.contains("per_page=50"))
        assertTrue(url.contains("page=1"))
    }

    // ---- GIPHY ----

    private val giphyFixture = """
        {
          "data": [
            {
              "id": "abc123",
              "title": "Happy Cat GIF",
              "url": "https://giphy.com/gifs/abc123",
              "images": {
                "fixed_height_small": {"url": "https://media.giphy.com/small.gif", "width": "178", "height": "100"},
                "downsized_medium": {"url": "https://media.giphy.com/medium.gif", "width": "480", "height": "270"},
                "original": {"url": "https://media.giphy.com/original.gif", "width": "800", "height": "450"}
              },
              "analytics": {"onsent": {"url": "https://giphy-analytics.giphy.com/onsent"}}
            },
            {
              "id": "broken",
              "title": "No images"
            }
          ],
          "pagination": {"total_count": 100, "count": 24, "offset": 0},
          "meta": {"status": 200, "msg": "OK"}
        }
    """.trimIndent()

    @Test
    fun giphyParsesItemsRenditionsAndAnalytics() {
        val provider = GiphyGifProvider("test-key", FakeTransport(giphyFixture))
        val page = provider.parsePage(giphyFixture, offset = 0)
        assertEquals(1, page.items.size)
        val item = page.items[0]
        assertEquals("abc123", item.id)
        assertEquals("https://media.giphy.com/small.gif", item.previewUrl)
        assertEquals("https://media.giphy.com/medium.gif", item.fullUrl)
        assertEquals(480, item.width)
        assertEquals(270, item.height)
        assertEquals("https://giphy-analytics.giphy.com/onsent", item.analyticsSentUrl)
        assertEquals(24, page.nextOffset)
    }

    @Test
    fun giphyLastPageHasNoNextOffset() {
        val body = giphyFixture
            .replace("\"total_count\": 100", "\"total_count\": 24")
        val provider = GiphyGifProvider("test-key", FakeTransport(body))
        assertNull(provider.parsePage(body, offset = 0).nextOffset)
    }

    @Test
    fun giphyErrorMetaThrowsHttp() {
        val body = """{"data": [], "meta": {"status": 429, "msg": "Too Many Requests"}}"""
        val provider = GiphyGifProvider("test-key", FakeTransport(body))
        try {
            provider.parsePage(body, offset = 0)
            fail("Expected GifException.Http")
        } catch (e: GifException.Http) {
            assertEquals(429, e.code)
        }
    }

    @Test
    fun giphySearchUrlEncodesAndRates() {
        val provider = GiphyGifProvider("k&y", FakeTransport("{}"))
        val url = provider.searchUrl("hello world", limit = 24, offset = 24)
        assertTrue(url.startsWith("https://api.giphy.com/v1/gifs/search?"))
        assertTrue(url.contains("api_key=k%26y"))
        assertTrue(url.contains("q=hello%20world"))
        assertTrue(url.contains("limit=24"))
        assertTrue(url.contains("offset=24"))
        assertTrue(url.contains("rating=pg"))
    }

    // ---- Shared ----

    @Test
    fun blankKeyThrowsMissingKeyWithoutNetwork() = runBlocking {
        val transport = FakeTransport("{}")
        val provider = KlipyGifProvider("  ", transport)
        try {
            provider.search("cat", 24, 0)
            fail("Expected GifException.MissingKey")
        } catch (e: GifException.MissingKey) {
            assertEquals(GifProviderType.KLIPY, e.provider)
        }
        assertNull(transport.lastUrl)
    }

    @Test
    fun malformedJsonThrowsParse() {
        val provider = GiphyGifProvider("k", FakeTransport("not json"))
        try {
            provider.parsePage("not json", offset = 0)
            fail("Expected GifException.Parse")
        } catch (e: GifException.Parse) {
            // expected
        }
    }

    @Test
    fun providerTypeFromNameDefaultsToKlipy() {
        assertEquals(GifProviderType.GIPHY, GifProviderType.fromName("GIPHY"))
        assertEquals(GifProviderType.KLIPY, GifProviderType.fromName(null))
        assertEquals(GifProviderType.KLIPY, GifProviderType.fromName("TENOR"))
    }
}
