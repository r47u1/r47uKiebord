package com.codepotro.borno.feature.ime.gif

import kotlinx.serialization.json.JsonObject

/**
 * GIPHY API — https://developers.giphy.com/docs/api/
 *
 *   GET https://api.giphy.com/v1/gifs/search?api_key=&q=&limit=&offset=&rating=pg
 *   GET https://api.giphy.com/v1/gifs/trending?api_key=&limit=&offset=&rating=pg
 *
 * Response: { "data": [ {id, title, url, images: { fixed_height_small,
 *   downsized_medium, fixed_height, ... each {url,width,height} },
 *   analytics: { onsent: {url} } } ],
 *   "pagination": {total_count, count, offset}, "meta": {status, msg} }
 *
 * Terms: display "Powered By GIPHY" attribution, do not modify media URLs,
 * make calls from the client. Free beta keys: 100 calls/hour, limit <= 50.
 * Rating "pg" keeps results family-friendly by default.
 */
class GiphyGifProvider(
    apiKey: String,
    transport: GifHttpTransport = HttpUrlConnectionGifTransport
) : BaseGifProvider(apiKey, transport) {

    override val type: GifProviderType = GifProviderType.GIPHY

    override suspend fun search(query: String, limit: Int, offset: Int): GifPage =
        parsePage(fetch(searchUrl(query, limit, offset)), offset)

    override suspend fun trending(limit: Int, offset: Int): GifPage =
        parsePage(fetch(trendingUrl(limit, offset)), offset)

    internal fun searchUrl(query: String, limit: Int, offset: Int): String =
        "https://api.giphy.com/v1/gifs/search?api_key=${encode(apiKey)}" +
            "&q=${encode(query.trim().take(50))}&limit=${limit.coerceIn(1, 50)}" +
            "&offset=${offset.coerceIn(0, 4999)}&rating=pg&lang=en"

    internal fun trendingUrl(limit: Int, offset: Int): String =
        "https://api.giphy.com/v1/gifs/trending?api_key=${encode(apiKey)}" +
            "&limit=${limit.coerceIn(1, 50)}&offset=${offset.coerceIn(0, 499)}&rating=pg"

    internal fun parsePage(body: String, offset: Int): GifPage {
        val root = parseJson(body)
        val meta = root["meta"].asObject()
        val status = meta.int("status")
        if (status != null && status !in 200..299) throw GifException.Http(status, type)
        val array = root["data"].asArray()
            ?: throw GifException.Parse("missing data array")
        val items = array.mapNotNull { element -> parseItem(element.asObject()) }
        val pagination = root["pagination"].asObject()
        val count = pagination.int("count") ?: items.size
        val total = pagination.int("total_count") ?: 0
        val next = offset + count
        return GifPage(
            items = items,
            nextOffset = if (count > 0 && next < total) next else null
        )
    }

    private fun parseItem(item: JsonObject?): GifItem? {
        if (item == null) return null
        val images = item["images"].asObject() ?: return null
        fun rendition(name: String): JsonObject? = images[name].asObject()

        val preview = rendition("fixed_height_small") ?: rendition("fixed_width_small")
            ?: rendition("preview_gif")
        // downsized_medium is capped at 5 MB by GIPHY; fixed_height is a good fallback.
        val full = rendition("downsized_medium") ?: rendition("fixed_height")
            ?: rendition("downsized") ?: rendition("original")
        val previewUrl = preview.str("url") ?: return null
        val fullUrl = full.str("url") ?: return null
        return GifItem(
            id = item.str("id") ?: fullUrl,
            title = item.str("title") ?: "GIF",
            previewUrl = previewUrl,
            fullUrl = fullUrl,
            width = full.int("width") ?: 0,
            height = full.int("height") ?: 0,
            sourcePageUrl = item.str("url"),
            analyticsSentUrl = item["analytics"].asObject()
                ?.get("onsent").asObject().str("url")
        )
    }
}
