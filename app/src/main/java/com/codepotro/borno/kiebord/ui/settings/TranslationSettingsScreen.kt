package com.codepotro.borno.kiebord.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codepotro.borno.data.prefs.KiebordPreferences

/**
 * Translation provider settings.
 *
 * Default is MyMemory, which needs no account or API key (5,000
 * characters/day anonymous; 50,000/day if the user adds their own contact
 * email). LibreTranslate is optional and needs the user's own instance URL
 * (self-hosted is free; libretranslate.com sells API keys) plus an optional
 * key. No credential is ever bundled with the app.
 */
@Composable
fun TranslationSettingsScreen(
    preferences: KiebordPreferences,
    onUpdateProvider: (String) -> Unit,
    onUpdateMyMemoryEmail: (String) -> Unit,
    onUpdateLibreUrl: (String) -> Unit,
    onUpdateLibreApiKey: (String) -> Unit,
    onUpdateAutoTranslate: (Boolean) -> Unit
) {
    val colors = LocalSettingsColors.current
    var email by remember { mutableStateOf(preferences.translateMyMemoryEmail) }
    var libreUrl by remember { mutableStateOf(preferences.translateLibreUrl) }
    var libreApiKey by remember { mutableStateOf(preferences.translateLibreApiKey) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Open Translate from the keyboard toolbar or tools drawer. It translates the " +
                "selected text, or the text before the cursor, and can insert or replace with " +
                "the result. The language pair (default Bangla → English) is picked in the " +
                "panel and remembered.",
            color = colors.textSecondary,
            fontSize = 13.sp
        )

        Spacer(modifier = Modifier.height(20.dp))
        SettingsCategoryHeader(title = "Translation Provider")

        SettingsGroup {
            SettingsRadioOption(
                title = "MyMemory (no key needed)",
                subtitle = "Free without an account: 5,000 characters/day. Add your email below " +
                    "to raise it to 50,000/day — no signup, the email is only sent with requests.",
                selected = preferences.translateProvider == KiebordPreferences.TRANSLATE_PROVIDER_MYMEMORY,
                position = GroupPosition.TOP,
                onSelect = { onUpdateProvider(KiebordPreferences.TRANSLATE_PROVIDER_MYMEMORY) }
            )
            SettingsRadioOption(
                title = "LibreTranslate (your instance)",
                subtitle = "Open-source engine. The public libretranslate.com instance now needs a " +
                    "paid API key, so use your own self-hosted instance (free, unmetered) or " +
                    "enter a key you bought.",
                selected = preferences.translateProvider == KiebordPreferences.TRANSLATE_PROVIDER_LIBRETRANSLATE,
                position = GroupPosition.BOTTOM,
                onSelect = { onUpdateProvider(KiebordPreferences.TRANSLATE_PROVIDER_LIBRETRANSLATE) }
            )
        }

        if (preferences.translateProvider == KiebordPreferences.TRANSLATE_PROVIDER_MYMEMORY) {
            Spacer(modifier = Modifier.height(16.dp))
            SettingsCategoryHeader(title = "MyMemory Email (Optional)")
            SettingsTextField(
                value = email,
                onValueChange = {
                    email = it
                    onUpdateMyMemoryEmail(it)
                },
                placeholder = "you@example.com",
                keyboardType = KeyboardType.Email
            )
            Text(
                text = "Raises the free limit from 5,000 to 50,000 characters/day. " +
                    "Leave empty to stay anonymous.",
                color = colors.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        } else {
            Spacer(modifier = Modifier.height(16.dp))
            SettingsCategoryHeader(title = "LibreTranslate Instance")
            SettingsTextField(
                value = libreUrl,
                onValueChange = {
                    libreUrl = it
                    onUpdateLibreUrl(it)
                },
                placeholder = "https://translate.example.com",
                keyboardType = KeyboardType.Uri
            )
            Spacer(modifier = Modifier.height(10.dp))
            SettingsTextField(
                value = libreApiKey,
                onValueChange = {
                    libreApiKey = it
                    onUpdateLibreApiKey(it)
                },
                placeholder = "API key (only if your instance requires one)",
                keyboardType = KeyboardType.Password,
                isPassword = true
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
        SettingsCategoryHeader(title = "Behaviour")

        SettingsGroup {
            SettingsToggleItem(
                title = "Auto-translate while typing",
                subtitle = "Translates automatically after a short pause. Off by default: it " +
                    "uses up MyMemory's free daily quota much faster.",
                icon = Icons.Outlined.Translate,
                checked = preferences.translateAuto,
                position = GroupPosition.ALONE,
                onCheckedChange = onUpdateAutoTranslate
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
        SettingsCategoryHeader(title = "Privacy")

        Text(
            text = "Translation happens on the provider's server: the text you translate is sent " +
                "to MyMemory, or to your LibreTranslate instance if you selected it. Nothing is " +
                "sent until you tap Translate (or type, with auto-translate on), and translation " +
                "is disabled in password and incognito fields. Your email/API key are stored " +
                "only on this device.",
            color = colors.textSecondary,
            fontSize = 13.sp
        )

        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
private fun SettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType,
    isPassword: Boolean = false
) {
    val colors = LocalSettingsColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = {
            Text(text = placeholder, color = colors.textSecondary.copy(alpha = 0.7f), fontSize = 14.sp)
        },
        shape = RoundedCornerShape(18.dp),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (isPassword) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.cardBorder,
            focusedContainerColor = colors.cardBackground,
            unfocusedContainerColor = colors.cardBackground,
            focusedTextColor = colors.textPrimary,
            unfocusedTextColor = colors.textPrimary,
            cursorColor = colors.accent
        )
    )
}
