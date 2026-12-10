package com.codepotro.borno.feature.ime.gif

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * KLIPY GIF API — https://docs.klipy.com/gifs-api/gifs-search-api.md
 *
 *   GET https://api.klipy.com/api/v1/{app_key}/gifs/search?q=&page=&per_page=&content_filter=
 *   GET https://api.klipy.com/api/v1/{app_key}/gifs/trending?page=&per_page=&content_filter=
 *
 * Response: { "result": true, "data": { "data": [ {id, slug, title,
 *   file: { hd|md|sm|xs: { gif|webp|jpg: {url,width,height} } } } ],
 *   "current_page": 1, "per_page": 24, "has_next": true } }
 *
 * Integration requirements (docs.klipy.com/integration-requirements):
 * load media directly from the returned URLs unmodified, from the client,
 * in a dedicated grid, preserving result order. Ads may be interleaved if
 * enabled for the key in the Partner Panel — disable ads for the app key
 * there; ad/non-gif entries are filtered out here as a safety net.
 */
class KlipyGifProvider(
    apiKey: String,
    transport: GifHttpTransport = HttpUrlConnectionGifTransport
) : BaseGifProvider(apiKey, transport) {

    override val type: GifProviderType = GifProviderType.KLIPY

    override suspend fun search(query: String, limit: Int, offset: Int): GifPage =
        parsePage(fetch(searchUrl(query, limit, offset)), limit, offset)

    override suspend fun trending(limit: Int, offset: Int): GifPage =
        parsePage(fetch(trendingUrl(limit, offset)), limit, offset)

    internal fun searchUrl(query: String, limit: Int, offset: Int): String {
        val perPage = limit.coerceIn(8, 50)
        val page = offset / perPage + 1
        return "https://api.klipy.com/api/v1/${encode(apiKey)}/gifs/search" +
            "?q=${encode(query.trim())}&page=$page&per_page=$perPage&content_filter=medium"
    }

    internal fun trendingUrl(limit: Int, offset: Int): String {
        val perPage = limit.coerceIn(8, 50)
        val page = offset / perPage + 1
        return "https://api.klipy.com/api/v1/${encode(apiKey)}/gifs/trending" +
            "?page=$page&per_page=$perPage&content_filter=medium"
    }

    internal fun parsePage(body: String, limit: Int, offset: Int): GifPage {
        val root = parseJson(body)
        val data = root["data"].asObject()
            ?: throw GifException.Parse("missing data object")
        val array = data["data"].asArray()
            ?: throw GifException.Parse("missing data array")
        val items = array.mapNotNull { element -> parseItem(element.asObject()) }
        val hasNext = (data["has_next"] as? JsonPrimitive)?.booleanOrNull ?: false
        val perPage = data.int("per_page") ?: limit.coerceIn(8, 50)
        return GifPage(
            items = items,
            nextOffset = if (hasNext && items.isNotEmpty()) offset + perPage else null
        )
    }

    private fun parseItem(item: JsonObject?): GifItem? {
        if (item == null) return null
        // Skip ads / non-GIF entries if the key has ads enabled.
        val itemType = item.str("type")
        if (itemType != null && !itemType.equals("gif", ignoreCase = true)) return null
        val file = item["file"].asObject() ?: return null

        fun rendition(size: String, format: String): JsonObject? =
            file[size].asObject()?.get(format).asObject()

        // Animated preview: xs gif (median ~64 KB); still jpg as fallback.
        val preview = rendition("xs", "gif") ?: rendition("sm", "gif")
            ?: rendition("xs", "jpg") ?: rendition("sm", "jpg")
        // Send size: md gif (median ~1.4 MB) is chat-friendly; hd can be ~4 MB.
        val full = rendition("md", "gif") ?: rendition("sm", "gif")
            ?: rendition("hd", "gif") ?: rendition("xs", "gif")
        val previewUrl = preview.str("url") ?: return null
        val fullUrl = full.str("url") ?: return null
        val slug = item.str("slug")
        return GifItem(
            id = item.str("id") ?: slug ?: fullUrl,
            title = item.str("title") ?: "GIF",
            previewUrl = previewUrl,
            fullUrl = fullUrl,
            width = full.int("width") ?: 0,
            height = full.int("height") ?: 0,
            sourcePageUrl = slug?.let { "https://klipy.com/gifs/$it" }
        )
    }
}
