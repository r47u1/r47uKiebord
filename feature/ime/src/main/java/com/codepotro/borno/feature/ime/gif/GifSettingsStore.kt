package com.codepotro.borno.feature.ime.gif

import android.content.Context

/**
 * User-supplied GIF provider settings.
 *
 * Deliberately self-contained in its own SharedPreferences file instead of
 * KiebordPreferencesRepository/DataStore, so the GIF feature can land (and
 * be reverted) without touching the shared preferences schema. Keys are
 * stored only on-device in app-private storage; they are never hardcoded,
 * logged, or included in backups created by the app itself.
 * TODO: migrate into KiebordPreferencesRepository if GIF becomes permanent.
 */
class GifSettingsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var providerType: GifProviderType
        get() = GifProviderType.fromName(prefs.getString(KEY_PROVIDER, null))
        set(value) {
            prefs.edit().putString(KEY_PROVIDER, value.name).apply()
        }

    fun apiKey(type: GifProviderType): String =
        prefs.getString(keyName(type), "")?.trim().orEmpty()

    fun setApiKey(type: GifProviderType, key: String) {
        prefs.edit().putString(keyName(type), key.trim()).apply()
    }

    fun hasApiKey(type: GifProviderType = providerType): Boolean =
        apiKey(type).isNotEmpty()

    /** Provider ready to use, or null when the selected provider has no key. */
    fun activeProvider(): GifProvider? {
        val type = providerType
        val key = apiKey(type)
        return if (key.isEmpty()) null else createGifProvider(type, key)
    }

    private fun keyName(type: GifProviderType): String = when (type) {
        GifProviderType.KLIPY -> KEY_KLIPY_API_KEY
        GifProviderType.GIPHY -> KEY_GIPHY_API_KEY
    }

    companion object {
        private const val PREFS_NAME = "kiebord_gif"
        private const val KEY_PROVIDER = "gif_provider"
        private const val KEY_KLIPY_API_KEY = "gif_klipy_api_key"
        private const val KEY_GIPHY_API_KEY = "gif_giphy_api_key"
    }
}
