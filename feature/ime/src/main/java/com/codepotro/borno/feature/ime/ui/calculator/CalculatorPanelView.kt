package com.codepotro.borno.feature.ime.ui.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codepotro.borno.theme.KiebordTheme
import com.codepotro.borno.theme.ThemeColorUtils

private enum class CalcKeyStyle { DIGIT, OPERATOR, EQUALS, CLEAR }

private data class CalcKey(
    val label: String,
    val description: String,
    val style: CalcKeyStyle,
    // Null for the special keys (clear / equals) handled separately.
    val input: Char? = null
)

// Portrait: 5 rows x 4 columns. Short heights (landscape, floating) use the
// 4 x 5 grid below so keys stay tappable within the panel height.
private val CALC_ROWS: List<List<CalcKey>> = listOf(
    listOf(
        CalcKey("C", "Clear", CalcKeyStyle.CLEAR),
        CalcKey("(", "Open parenthesis", CalcKeyStyle.OPERATOR, '('),
        CalcKey(")", "Close parenthesis", CalcKeyStyle.OPERATOR, ')'),
        CalcKey("÷", "Divide", CalcKeyStyle.OPERATOR, '÷')
    ),
    listOf(
        CalcKey("7", "7", CalcKeyStyle.DIGIT, '7'),
        CalcKey("8", "8", CalcKeyStyle.DIGIT, '8'),
        CalcKey("9", "9", CalcKeyStyle.DIGIT, '9'),
        CalcKey("×", "Multiply", CalcKeyStyle.OPERATOR, '×')
    ),
    listOf(
        CalcKey("4", "4", CalcKeyStyle.DIGIT, '4'),
        CalcKey("5", "5", CalcKeyStyle.DIGIT, '5'),
        CalcKey("6", "6", CalcKeyStyle.DIGIT, '6'),
        CalcKey("−", "Minus", CalcKeyStyle.OPERATOR, '−')
    ),
    listOf(
        CalcKey("1", "1", CalcKeyStyle.DIGIT, '1'),
        CalcKey("2", "2", CalcKeyStyle.DIGIT, '2'),
        CalcKey("3", "3", CalcKeyStyle.DIGIT, '3'),
        CalcKey("+", "Plus", CalcKeyStyle.OPERATOR, '+')
    ),
    listOf(
        CalcKey("%", "Percent", CalcKeyStyle.OPERATOR, '%'),
        CalcKey("0", "0", CalcKeyStyle.DIGIT, '0'),
        CalcKey(".", "Decimal point", CalcKeyStyle.DIGIT, '.'),
        CalcKey("=", "Equals", CalcKeyStyle.EQUALS)
    )
)

private val CALC_ROWS_COMPACT: List<List<CalcKey>> = listOf(
    listOf(
        CalcKey("7", "7", CalcKeyStyle.DIGIT, '7'),
        CalcKey("8", "8", CalcKeyStyle.DIGIT, '8'),
        CalcKey("9", "9", CalcKeyStyle.DIGIT, '9'),
        CalcKey("÷", "Divide", CalcKeyStyle.OPERATOR, '÷'),
        CalcKey("=", "Equals", CalcKeyStyle.EQUALS)
    ),
    listOf(
        CalcKey("4", "4", CalcKeyStyle.DIGIT, '4'),
        CalcKey("5", "5", CalcKeyStyle.DIGIT, '5'),
        CalcKey("6", "6", CalcKeyStyle.DIGIT, '6'),
        CalcKey("×", "Multiply", CalcKeyStyle.OPERATOR, '×'),
        CalcKey("C", "Clear", CalcKeyStyle.CLEAR)
    ),
    listOf(
        CalcKey("1", "1", CalcKeyStyle.DIGIT, '1'),
        CalcKey("2", "2", CalcKeyStyle.DIGIT, '2'),
        CalcKey("3", "3", CalcKeyStyle.DIGIT, '3'),
        CalcKey("−", "Minus", CalcKeyStyle.OPERATOR, '−'),
        CalcKey("(", "Open parenthesis", CalcKeyStyle.OPERATOR, '(')
    ),
    listOf(
        CalcKey("%", "Percent", CalcKeyStyle.OPERATOR, '%'),
        CalcKey("0", "0", CalcKeyStyle.DIGIT, '0'),
        CalcKey(".", "Decimal point", CalcKeyStyle.DIGIT, '.'),
        CalcKey("+", "Plus", CalcKeyStyle.OPERATOR, '+'),
        CalcKey(")", "Close parenthesis", CalcKeyStyle.OPERATOR, ')')
    )
)

/**
 * Offline calculator panel, modelled on [com.codepotro.borno.feature.ime.ui.textedit.TextEditPanelView]:
 * it replaces the keyboard area at the same height, uses the theme's key /
 * action-key / accent colors, and reports inserted text through a callback.
 *
 * [onInsert] receives the text to commit into the focused field (just the
 * result, or "expression = result"); the caller commits it and closes the
 * panel.
 */
@Composable
fun CalculatorPanelView(
    onInsert: (String) -> Unit,
    onClose: () -> Unit,
    height: Dp,
    modifier: Modifier = Modifier,
    vibrationEnabled: Boolean = true
) {
    val colorScheme = KiebordTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val performHaptic: (HapticFeedbackType) -> Unit = { type ->
        if (vibrationEnabled) {
            try {
                haptic.performHapticFeedback(type)
            } catch (_: Exception) {
            }
        }
    }

    var expression by remember { mutableStateOf("") }
    // After '=', a digit starts a fresh calculation while an operator
    // continues from the result.
    var justEvaluated by remember { mutableStateOf(false) }

    val result = remember(expression) {
        if (expression.isEmpty()) null else CalculatorEngine.evaluate(expression)
    }
    val formattedResult = (result as? CalculatorEngine.Result.Success)
        ?.let { CalculatorEngine.format(it.value) }
    val errorMessage = (result as? CalculatorEngine.Result.Error)?.message
    // While the expression is clearly unfinished (trailing operator or '('),
    // show no preview instead of flashing an error.
    val isIncomplete = expression.isEmpty() ||
        expression.last() in "+−×÷("
    val previewText = when {
        formattedResult != null && expression != formattedResult -> "= $formattedResult"
        errorMessage != null && !isIncomplete -> errorMessage
        else -> ""
    }
    val canInsert = formattedResult != null
    val canInsertExpression = canInsert && expression != formattedResult

    val onKeyInput: (Char) -> Unit = { key ->
        performHaptic(HapticFeedbackType.TextHandleMove)
        val base = if (justEvaluated && (key.isDigit() || key == '.' || key == '(')) "" else expression
        expression = CalculatorInput.append(base, key)
        justEvaluated = false
    }
    val onEquals: () -> Unit = {
        if (formattedResult != null) {
            performHaptic(HapticFeedbackType.TextHandleMove)
            expression = formattedResult
            justEvaluated = true
        } else if (expression.isNotEmpty()) {
            performHaptic(HapticFeedbackType.LongPress)
        }
    }

    val digitBg = colorScheme.keyBackground
    val operatorBg = colorScheme.actionKeyBackground
    val accentBg = colorScheme.accentColor
    val digitFg = ThemeColorUtils.ensureContrast(colorScheme.keyForeground, digitBg, minContrast = 4.0f)
    val operatorFg = ThemeColorUtils.ensureContrast(colorScheme.actionKeyForeground, operatorBg, minContrast = 4.0f)
    val accentFg = ThemeColorUtils.ensureContrast(
        foreground = if (colorScheme.accentForeground != Color.Unspecified) {
            colorScheme.accentForeground
        } else {
            colorScheme.actionKeyForeground
        },
        background = accentBg,
        minContrast = 4.0f
    )
    val headerFg = ThemeColorUtils.ensureContrast(
        colorScheme.keyForeground,
        colorScheme.containerBackground,
        minContrast = 3.5f
    )
    val hasBackdrop = colorScheme.themeSpec?.background?.image != null ||
        colorScheme.themeSpec?.background?.gradient != null
    val panelBg = if (hasBackdrop) Color.Transparent else colorScheme.containerBackground

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(panelBg)
    ) {
        val isShortHeight = maxHeight < 250.dp
        val isCompact = maxWidth < 310.dp || isShortHeight
        val keyRows = if (isShortHeight) CALC_ROWS_COMPACT else CALC_ROWS
        val horizontalPadding = if (isCompact) 6.dp else 8.dp
        val itemGap = if (isCompact) 4.dp else 6.dp
        val keyShape = RoundedCornerShape(if (isCompact) 10.dp else 12.dp)
        val keyFontSize = if (isCompact) 19.sp else 22.sp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizontalPadding)
                .padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(itemGap)
        ) {
            // Header + display combined (back, expression/preview, backspace)
            // so the keypad rows keep a tappable height within the panel.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompact) 42.dp else 50.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isCompact) 32.dp else 34.dp)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF))
                        .clickable(onClick = onClose)
                        .semantics { contentDescription = "Back" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = null,
                        tint = headerFg,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    Text(
                        text = expression.ifEmpty { "0" },
                        color = if (expression.isEmpty()) headerFg.copy(alpha = 0.45f) else headerFg,
                        fontSize = when {
                            expression.length <= 12 -> if (isCompact) 22.sp else 26.sp
                            expression.length <= 18 -> 21.sp
                            expression.length <= 26 -> 18.sp
                            else -> 15.sp
                        },
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        // Idle state doubles as the panel title, like the
                        // "Text editing" / "Clipboard" panel headers.
                        text = previewText.ifEmpty { "Calculator" },
                        color = when {
                            previewText.isEmpty() -> headerFg.copy(alpha = 0.55f)
                            errorMessage != null && formattedResult == null -> headerFg.copy(alpha = 0.75f)
                            else -> ThemeColorUtils.ensureContrast(
                                accentBg,
                                colorScheme.containerBackground,
                                minContrast = 3.5f
                            )
                        },
                        fontSize = if (isCompact) 13.sp else 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(
                    modifier = Modifier
                        .size(if (isCompact) 32.dp else 34.dp)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF))
                        .clickable {
                            performHaptic(HapticFeedbackType.TextHandleMove)
                            expression = CalculatorInput.backspace(expression)
                            justEvaluated = false
                        }
                        .semantics { contentDescription = "Backspace" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Backspace,
                        contentDescription = null,
                        tint = headerFg,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Insert actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompact) 32.dp else 38.dp),
                horizontalArrangement = Arrangement.spacedBy(itemGap)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(keyShape)
                        .background(if (canInsert) accentBg else accentBg.copy(alpha = 0.35f))
                        .clickable(enabled = canInsert) {
                            formattedResult?.let { onInsert(it) }
                        }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Insert result",
                        color = if (canInsert) accentFg else accentFg.copy(alpha = 0.55f),
                        fontSize = if (isCompact) 13.sp else 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1.3f)
                        .fillMaxHeight()
                        .clip(keyShape)
                        .background(if (canInsertExpression) operatorBg else operatorBg.copy(alpha = 0.35f))
                        .clickable(enabled = canInsertExpression) {
                            formattedResult?.let { onInsert("$expression = $it") }
                        }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Insert with expression",
                        color = if (canInsertExpression) operatorFg else operatorFg.copy(alpha = 0.55f),
                        fontSize = if (isCompact) 13.sp else 14.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Keypad
            keyRows.forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(itemGap)
                ) {
                    row.forEach { key ->
                        val bg = when (key.style) {
                            CalcKeyStyle.DIGIT -> digitBg
                            CalcKeyStyle.OPERATOR, CalcKeyStyle.CLEAR -> operatorBg
                            CalcKeyStyle.EQUALS -> accentBg
                        }
                        val fg = when (key.style) {
                            CalcKeyStyle.DIGIT -> digitFg
                            CalcKeyStyle.OPERATOR, CalcKeyStyle.CLEAR -> operatorFg
                            CalcKeyStyle.EQUALS -> accentFg
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(keyShape)
                                .background(bg)
                                .clickable {
                                    when (key.style) {
                                        CalcKeyStyle.CLEAR -> {
                                            performHaptic(HapticFeedbackType.TextHandleMove)
                                            expression = ""
                                            justEvaluated = false
                                        }
                                        CalcKeyStyle.EQUALS -> onEquals()
                                        else -> key.input?.let(onKeyInput)
                                    }
                                }
                                .semantics { contentDescription = key.description },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = key.label,
                                color = fg,
                                fontSize = keyFontSize,
                                fontWeight = if (key.style == CalcKeyStyle.DIGIT) {
                                    FontWeight.Normal
                                } else {
                                    FontWeight.SemiBold
                                },
                                maxLines = 1,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}
