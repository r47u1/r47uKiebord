package com.codepotro.borno.kiebord.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codepotro.borno.feature.ime.phrases.QuickPhrase
import com.codepotro.borno.feature.ime.phrases.QuickPhrasesRepository

/**
 * Manage quick phrases: add, edit, delete, pin and reorder. The same
 * repository backs the keyboard's Quick Phrases panel (tools drawer),
 * where a tap inserts the full text.
 */
@Composable
fun QuickPhrasesScreen(
    onBack: () -> Unit = {}
) {
    val colors = LocalSettingsColors.current
    val context = LocalContext.current
    val repository = remember { QuickPhrasesRepository.getInstance(context) }
    val phrases = repository.phrases

    LaunchedEffect(Unit) {
        repository.reloadFromDisk()
    }

    // Null = editor closed; a phrase with blank id = adding a new one.
    var editingPhrase by remember { mutableStateOf<QuickPhrase?>(null) }
    var phrasePendingDelete by remember { mutableStateOf<QuickPhrase?>(null) }

    if (editingPhrase != null) {
        QuickPhraseEditorDialog(
            initial = editingPhrase!!,
            onDismiss = { editingPhrase = null },
            onSave = { title, text ->
                val current = editingPhrase!!
                if (current.id.isBlank()) {
                    repository.add(title, text)
                } else {
                    repository.update(current.id, title, text)
                }
                editingPhrase = null
            }
        )
    }

    if (phrasePendingDelete != null) {
        val target = phrasePendingDelete!!
        AlertDialog(
            onDismissRequest = { phrasePendingDelete = null },
            containerColor = colors.dialogBackground,
            title = {
                Text(
                    text = "Delete Phrase?",
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
            },
            text = {
                Text(
                    text = "\"${target.title}\" will be removed from your quick phrases.",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        repository.delete(target.id)
                        phrasePendingDelete = null
                    }
                ) {
                    Text("Delete", color = Color(0xFFE5484D), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { phrasePendingDelete = null }) {
                    Text("Cancel", color = colors.textPrimary)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Save text you type often, then insert it in one tap from " +
                "the Quick Phrases tool in the keyboard's tools drawer. " +
                "Pinned phrases stay at the top.",
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colors.textSecondary
        )

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = { editingPhrase = QuickPhrase(id = "") },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = Color.White
            )
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = "Add Phrase", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        Spacer(modifier = Modifier.height(20.dp))

        if (phrases.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.cardBackground),
                border = BorderStroke(1.dp, colors.cardBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bolt,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "No quick phrases yet",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Ideas: a greeting you send every day, your home " +
                            "or office address, a phone number, or an email sign-off.",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            SettingsCategoryHeader(title = "Your Phrases")

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                phrases.forEachIndexed { index, phrase ->
                    val canMoveUp = index > 0 && phrases[index - 1].isPinned == phrase.isPinned
                    val canMoveDown = index < phrases.lastIndex &&
                        phrases[index + 1].isPinned == phrase.isPinned
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.cardBackground),
                        border = BorderStroke(1.dp, colors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 8.dp,
                                top = 12.dp,
                                bottom = 8.dp
                            )
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = phrase.title,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = phrase.text,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = colors.textSecondary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { repository.togglePin(phrase.id) }) {
                                    Icon(
                                        imageVector = if (phrase.isPinned) {
                                            Icons.Filled.PushPin
                                        } else {
                                            Icons.Outlined.PushPin
                                        },
                                        contentDescription = if (phrase.isPinned) {
                                            "Unpin ${phrase.title}"
                                        } else {
                                            "Pin ${phrase.title}"
                                        },
                                        tint = if (phrase.isPinned) {
                                            colors.accent
                                        } else {
                                            colors.textSecondary
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { repository.move(phrase.id, -1) },
                                    enabled = canMoveUp
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowUp,
                                        contentDescription = "Move ${phrase.title} up",
                                        tint = if (canMoveUp) {
                                            colors.textSecondary
                                        } else {
                                            colors.textSecondary.copy(alpha = 0.3f)
                                        },
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { repository.move(phrase.id, 1) },
                                    enabled = canMoveDown
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = "Move ${phrase.title} down",
                                        tint = if (canMoveDown) {
                                            colors.textSecondary
                                        } else {
                                            colors.textSecondary.copy(alpha = 0.3f)
                                        },
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                IconButton(onClick = { editingPhrase = phrase }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = "Edit ${phrase.title}",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(onClick = { phrasePendingDelete = phrase }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "Delete ${phrase.title}",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
private fun QuickPhraseEditorDialog(
    initial: QuickPhrase,
    onDismiss: () -> Unit,
    onSave: (title: String, text: String) -> Unit
) {
    val colors = LocalSettingsColors.current
    var title by remember(initial.id) { mutableStateOf(initial.title) }
    var text by remember(initial.id) { mutableStateOf(initial.text) }
    val isNew = initial.id.isBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.dialogBackground,
        title = {
            Text(
                text = if (isNew) "Add Phrase" else "Edit Phrase",
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Title") },
                    placeholder = {
                        Text(
                            "e.g. Greeting, Home address",
                            color = colors.textSecondary,
                            fontSize = 13.sp
                        )
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colors.inputBackground,
                        unfocusedContainerColor = colors.inputBackground,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedLabelColor = colors.accent,
                        unfocusedLabelColor = colors.textSecondary
                    )
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Phrase text") },
                    placeholder = {
                        Text(
                            "The full text inserted on tap",
                            color = colors.textSecondary,
                            fontSize = 13.sp
                        )
                    },
                    minLines = 3,
                    maxLines = 6,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colors.inputBackground,
                        unfocusedContainerColor = colors.inputBackground,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedLabelColor = colors.accent,
                        unfocusedLabelColor = colors.textSecondary
                    )
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title, text) },
                enabled = text.isNotBlank()
            ) {
                Text(
                    "Save",
                    color = if (text.isNotBlank()) {
                        colors.accent
                    } else {
                        colors.textSecondary.copy(alpha = 0.4f)
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textPrimary)
            }
        }
    )
}
