package com.codepotro.borno.feature.ime.gif

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * GIF search providers.
 *
 * Research note (2026-12): there is no viable keyless GIF search API.
 * Google shut the Tenor API down on 2026-06-30 (new keys stopped
 * 2026-01-13), and both remaining mainstream providers require a
 * (free) API key:
 *  - KLIPY: lifetime-free API, test key 100 calls/hour, production key
 *    (unlimited) after a short approval in the Partner Panel.
 *    https://docs.klipy.com / https://partner.klipy.com/api-keys
 *  - GIPHY: free "beta" key, 100 calls/hour; production keys are
 *    reviewed and priced by GIPHY. https://developers.giphy.com/docs/api/
 *
 * Keys are user-supplied (see [GifSettingsStore]); no key is hardcoded
 * or shipped with the app.
 */
enum class GifProviderType(
    val displayName: String,
    /** Required attribution shown in the panel, per provider terms. */
    val attribution: String,
    /** Search-field placeholder. KLIPY requires the literal "Search KLIPY". */
    val searchPlaceholder: String,
    val signupUrl: String,
    val signupSteps: String
) {
    KLIPY(
        displayName = "KLIPY",
        attribution = "Powered by KLIPY",
        searchPlaceholder = "Search KLIPY",
        signupUrl = "https://partner.klipy.com/api-keys",
        signupSteps = "1. Create a free account at partner.klipy.com\n" +
            "2. Open API Keys and add a platform (Android) to generate an app key\n" +
            "3. Paste the key here. Test keys allow 100 calls/hour; request " +
            "production access in the Partner Panel for unlimited calls."
    ),
    GIPHY(
        displayName = "GIPHY",
        attribution = "Powered By GIPHY",
        searchPlaceholder = "Search GIPHY",
        signupUrl = "https://developers.giphy.com/dashboard/",
        signupSteps = "1. Create a free account at developers.giphy.com\n" +
            "2. In the dashboard choose \"Create an App\" -> API and name it\n" +
            "3. Copy the API key and paste it here. New keys are free beta " +
            "keys limited to 100 calls/hour."
    );

    companion object {
        fun fromName(name: String?): GifProviderType =
            entries.firstOrNull { it.name == name } ?: KLIPY
    }
}

data class GifItem(
    val id: String,
    val title: String,
    /** Small animated preview (gif) or still (jpg) for the grid. */
    val previewUrl: String,
    /** Full GIF sent to the target app. */
    val fullUrl: String,
    val width: Int = 0,
    val height: Int = 0,
    /** Provider page for the GIF, if any. */
    val sourcePageUrl: String? = null,
    /** GIPHY analytics "onsent" URL to ping after sending, if provided. */
    val analyticsSentUrl: String? = null
)

data class GifPage(
    val items: List<GifItem>,
    /** Offset to request for the next page, or null when exhausted. */
    val nextOffset: Int?
)

sealed class GifException(message: String) : Exception(message) {
    class MissingKey(val provider: GifProviderType) :
        GifException("No ${provider.displayName} API key saved yet")

    class Http(val code: Int, val provider: GifProviderType) :
        GifException(
            when (code) {
                401, 403 -> "${provider.displayName} rejected the API key (HTTP $code). Check the key in GIF settings."
                429 -> "${provider.displayName} rate limit reached (HTTP 429). Wait a while and try again."
                else -> "${provider.displayName} request failed (HTTP $code)"
            }
        )

    class Network(cause: Throwable) :
        GifException("Network error: ${cause.message ?: "could not reach the GIF provider"}")

    class Parse(detail: String) :
        GifException("Could not read the GIF provider response: $detail")
}

/** Blocking GET of a text body. Injectable so parsing/URL logic is unit-testable. */
fun interface GifHttpTransport {
    @Throws(GifException::class)
    fun get(url: String, provider: GifProviderType): String
}

/**
 * Default transport following the existing codebase pattern
 * (HttpURLConnection, see LanguagePackRepository) — no new HTTP dependency.
 * HTTPS only, capped body size and timeouts.
 */
object HttpUrlConnectionGifTransport : GifHttpTransport {
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024

    override fun get(url: String, provider: GifProviderType): String {
        require(url.startsWith("https://")) { "GIF provider URL must be HTTPS" }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Kiebord-Android")
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            if (code !in 200..299) throw GifException.Http(code, provider)
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > MAX_BODY_BYTES) throw GifException.Parse("response too large")
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            return bytes.toString(Charsets.UTF_8)
        } catch (e: GifException) {
            throw e
        } catch (e: IOException) {
            throw GifException.Network(e)
        } finally {
            connection?.disconnect()
        }
    }
}

interface GifProvider {
    val type: GifProviderType

    /** @param offset item offset (0-based); providers map it to their paging scheme. */
    suspend fun search(query: String, limit: Int, offset: Int): GifPage

    suspend fun trending(limit: Int, offset: Int): GifPage
}

fun createGifProvider(
    type: GifProviderType,
    apiKey: String,
    transport: GifHttpTransport = HttpUrlConnectionGifTransport
): GifProvider = when (type) {
    GifProviderType.KLIPY -> KlipyGifProvider(apiKey, transport)
    GifProviderType.GIPHY -> GiphyGifProvider(apiKey, transport)
}

/** Shared plumbing: key check + IO dispatch. */
abstract class BaseGifProvider(
    protected val apiKey: String,
    protected val transport: GifHttpTransport
) : GifProvider {

    protected suspend fun fetch(url: String): String {
        if (apiKey.isBlank()) throw GifException.MissingKey(type)
        return withContext(Dispatchers.IO) { transport.get(url, type) }
    }

    protected fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    protected fun parseJson(body: String): JsonObject = try {
        GifJson.parseToJsonElement(body) as? JsonObject
            ?: throw GifException.Parse("top level is not an object")
    } catch (e: GifException) {
        throw e
    } catch (e: Exception) {
        throw GifException.Parse(e.message ?: "invalid JSON")
    }
}

internal val GifJson = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JsonElement?.asObject(): JsonObject? = this as? JsonObject
internal fun JsonElement?.asArray(): JsonArray? = this as? JsonArray
internal fun JsonObject?.str(key: String): String? =
    (this?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

internal fun JsonObject?.int(key: String): Int? {
    val prim = this?.get(key) as? JsonPrimitive ?: return null
    return prim.intOrNull ?: prim.contentOrNull?.toIntOrNull()
}
