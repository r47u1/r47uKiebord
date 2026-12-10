package com.codepotro.borno.kiebord.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codepotro.borno.feature.ime.gif.GifProviderType
import com.codepotro.borno.feature.ime.gif.GifSettingsStore

/**
 * GIF search settings: provider choice + user-supplied API key.
 *
 * There is no keyless GIF API (Tenor shut down 2026-06-30); KLIPY and
 * GIPHY both offer free keys. The key is stored only on this device
 * (GifSettingsStore) and is never shipped with the app.
 */
@Composable
fun GifSettingsScreen() {
    val colors = LocalSettingsColors.current
    val context = LocalContext.current
    val store = remember { GifSettingsStore(context) }

    var providerType by remember { mutableStateOf(store.providerType) }
    var keyText by remember(providerType) { mutableStateOf(store.apiKey(providerType)) }
    var savedKeyPresent by remember(providerType) {
        mutableStateOf(store.hasApiKey(providerType))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Text(
            text = "Search and send GIFs from the keyboard toolbar (GIF tool). " +
                "GIF search needs a free API key from a provider — add yours " +
                "below. It is stored only on this device.",
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colors.textSecondary
        )

        Spacer(modifier = Modifier.height(20.dp))
        SettingsCategoryHeader(title = "GIF Provider")

        SettingsGroup {
            SettingsRadioOption(
                title = "KLIPY (recommended)",
                subtitle = "Lifetime-free API. Test key: 100 calls/hour; " +
                    "production key with unlimited calls after approval.",
                selected = providerType == GifProviderType.KLIPY,
                position = GroupPosition.TOP,
                onSelect = {
                    providerType = GifProviderType.KLIPY
                    store.providerType = GifProviderType.KLIPY
                }
            )
            SettingsRadioOption(
                title = "GIPHY",
                subtitle = "Free beta key: 100 calls/hour. Production keys " +
                    "are reviewed and priced by GIPHY.",
                selected = providerType == GifProviderType.GIPHY,
                position = GroupPosition.BOTTOM,
                onSelect = {
                    providerType = GifProviderType.GIPHY
                    store.providerType = GifProviderType.GIPHY
                }
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
        SettingsCategoryHeader(title = "${providerType.displayName} API Key")

        OutlinedTextField(
            value = keyText,
            onValueChange = { keyText = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("${providerType.displayName} API key") },
            placeholder = { Text("Paste your API key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                focusedContainerColor = colors.inputBackground,
                unfocusedContainerColor = colors.inputBackground,
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.inputBorder,
                focusedLabelColor = colors.accent,
                unfocusedLabelColor = colors.textSecondary
            )
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (savedKeyPresent) {
                "A ${providerType.displayName} key is saved on this device."
            } else {
                "No ${providerType.displayName} key saved yet — GIF search will " +
                    "show setup instructions until one is added."
            },
            fontSize = 12.sp,
            color = colors.textSecondary
        )

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = {
                    store.setApiKey(providerType, keyText)
                    savedKeyPresent = store.hasApiKey(providerType)
                    Toast.makeText(
                        context,
                        if (savedKeyPresent) "GIF API key saved" else "GIF API key cleared",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent
                )
            ) {
                Text("Save key")
            }
            OutlinedButton(
                onClick = {
                    keyText = ""
                    store.setApiKey(providerType, "")
                    savedKeyPresent = false
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("Clear key", color = colors.textPrimary)
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
        SettingsCategoryHeader(title = "Get a Free ${providerType.displayName} Key")

        Text(
            text = providerType.signupSteps,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = colors.textSecondary
        )

        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = {
                try {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(providerType.signupUrl))
                    )
                } catch (_: Exception) {
                    Toast.makeText(context, "Could not open browser", Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(
                "Open ${providerType.signupUrl.removePrefix("https://")}",
                color = colors.accent
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Note: disable ads for your app key in the provider panel " +
                "if offered, so only GIFs appear in the keyboard grid.",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = colors.textSecondary
        )

        Spacer(modifier = Modifier.height(32.dp))
    }
}
