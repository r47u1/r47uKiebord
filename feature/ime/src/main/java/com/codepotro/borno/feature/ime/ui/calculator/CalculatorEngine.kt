package com.codepotro.borno.feature.ime.ui.calculator

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs

/**
 * Offline calculator core: a small, safe recursive-descent expression parser.
 *
 * Pure Kotlin/JVM (no Android, no scripting/eval), so it is unit-testable and
 * works fully offline inside the IME.
 *
 * Grammar:
 * ```
 * expression := term (('+' | '-') term)*
 * term       := factor (('*' | '/' | '×' | '÷') factor | implicit-multiply factor)*
 * factor     := ('+' | '-') factor | postfix
 * postfix    := primary ('%')*
 * primary    := number | '(' expression ')'
 * number     := digits ['.' [digits]] [exponent] | '.' digits [exponent]
 * ```
 *
 * Notes:
 * - Internal/display digits are ASCII, matching the other English-labelled
 *   panels (Clipboard, Text editing) and keeping inserted text unambiguous.
 * - '%' is a plain postfix operator: `50%` is 0.5 and `200+10%` is 200.1
 *   (it is *not* "add 10 percent of 200").
 * - Implicit multiplication is accepted (`2(3+1)`, `(1+2)(3+4)`), although the
 *   keypad inserts an explicit '×' in those spots for clarity.
 * - The Unicode minus '−' and the '×'/'÷' glyphs shown on the keypad are
 *   accepted, as is scientific notation (which can appear when continuing a
 *   calculation from a very large/small result).
 */
object CalculatorEngine {

    sealed class Result {
        data class Success(val value: Double) : Result()
        data class Error(val message: String) : Result()
    }

    const val ERROR_EMPTY = "Enter an expression"
    const val ERROR_INVALID = "Invalid expression"
    const val ERROR_DIVIDE_BY_ZERO = "Can't divide by 0"
    const val ERROR_TOO_LARGE = "Result too large"

    /** Hard cap so a pasted/continued expression can never blow the stack. */
    private const val MAX_DEPTH = 50
    private const val MAX_LENGTH = 200

    fun evaluate(expression: String): Result {
        val input = expression.trim()
        if (input.isEmpty()) return Result.Error(ERROR_EMPTY)
        if (input.length > MAX_LENGTH) return Result.Error(ERROR_INVALID)
        return try {
            val parser = Parser(input)
            val value = parser.parseExpression(depth = 0)
            parser.skipWhitespace()
            if (!parser.isAtEnd()) {
                Result.Error(ERROR_INVALID)
            } else if (value.isNaN() || value.isInfinite()) {
                Result.Error(ERROR_TOO_LARGE)
            } else {
                Result.Success(value)
            }
        } catch (e: CalcException) {
            Result.Error(e.message ?: ERROR_INVALID)
        }
    }

    /**
     * Formats a result for display and for insertion into the text field:
     * integers without a trailing ".0", floating point noise rounded to 12
     * significant digits (0.1 + 0.2 -> "0.3"), and scientific notation only
     * for very large/small magnitudes.
     */
    fun format(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return ERROR_TOO_LARGE
        if (value == 0.0) return "0" // also normalizes -0.0
        val magnitude = abs(value)
        if (magnitude >= 1e15 || magnitude < 1e-9) {
            // %.8g keeps up to 9 significant digits; trim trailing zeros.
            var text = String.format(Locale.US, "%.8g", value)
            if (text.contains('e') || text.contains('E')) {
                val parts = text.split('e', 'E')
                val mantissa = parts[0].trimEnd('0').trimEnd('.')
                val exponent = parts[1].toIntOrNull() ?: 0
                text = mantissa + "E" + exponent
            } else {
                text = text.trimEnd('0').trimEnd('.')
            }
            return text
        }
        val rounded = BigDecimal.valueOf(value)
            .round(MathContext(12, RoundingMode.HALF_UP))
            .stripTrailingZeros()
        return rounded.toPlainString()
    }

    private class CalcException(message: String) : Exception(message)

    private class Parser(private val input: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= input.length

        fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? {
            skipWhitespace()
            return if (pos < input.length) input[pos] else null
        }

        private fun consume(): Char? {
            skipWhitespace()
            return if (pos < input.length) input[pos++] else null
        }

        fun parseExpression(depth: Int): Double {
            if (depth > MAX_DEPTH) throw CalcException(ERROR_INVALID)
            var value = parseTerm(depth)
            while (true) {
                when (peek()) {
                    '+' -> {
                        consume()
                        value += parseTerm(depth)
                    }
                    '-', '−' -> {
                        consume()
                        value -= parseTerm(depth)
                    }
                    else -> return value
                }
                if (value.isNaN() || value.isInfinite()) throw CalcException(ERROR_TOO_LARGE)
            }
        }

        private fun parseTerm(depth: Int): Double {
            var value = parseFactor(depth)
            while (true) {
                when (val next = peek()) {
                    '*', '×' -> {
                        consume()
                        value *= parseFactor(depth)
                    }
                    '/', '÷' -> {
                        consume()
                        val divisor = parseFactor(depth)
                        if (divisor == 0.0) throw CalcException(ERROR_DIVIDE_BY_ZERO)
                        value /= divisor
                    }
                    // Implicit multiplication: 2(3+1), (1+2)(3+4), (2)3.
                    '(' -> value *= parseFactor(depth)
                    else -> {
                        if (next != null && (next.isDigit() || next == '.')) {
                            value *= parseFactor(depth)
                        } else {
                            return value
                        }
                    }
                }
                if (value.isNaN() || value.isInfinite()) throw CalcException(ERROR_TOO_LARGE)
            }
        }

        private fun parseFactor(depth: Int): Double {
            if (depth > MAX_DEPTH) throw CalcException(ERROR_INVALID)
            return when (peek()) {
                '+' -> {
                    consume()
                    parseFactor(depth + 1)
                }
                '-', '−' -> {
                    consume()
                    -parseFactor(depth + 1)
                }
                else -> parsePostfix(depth)
            }
        }

        private fun parsePostfix(depth: Int): Double {
            var value = parsePrimary(depth)
            while (peek() == '%') {
                consume()
                value /= 100.0
            }
            return value
        }

        private fun parsePrimary(depth: Int): Double {
            return when (val next = peek()) {
                null -> throw CalcException(ERROR_INVALID)
                '(' -> {
                    consume()
                    val value = parseExpression(depth + 1)
                    if (consume() != ')') throw CalcException(ERROR_INVALID)
                    value
                }
                else -> {
                    if (next.isDigit() || next == '.') {
                        parseNumber()
                    } else {
                        throw CalcException(ERROR_INVALID)
                    }
                }
            }
        }

        private fun parseNumber(): Double {
            skipWhitespace()
            val start = pos
            var sawDigit = false
            var sawDot = false
            while (pos < input.length) {
                val c = input[pos]
                when {
                    c.isDigit() -> {
                        sawDigit = true
                        pos++
                    }
                    c == '.' && !sawDot -> {
                        sawDot = true
                        pos++
                    }
                    else -> break
                }
            }
            if (!sawDigit) throw CalcException(ERROR_INVALID)
            // A second '.' right after a number (1.2.3) is invalid, not an
            // implicit multiplication by .3.
            if (pos < input.length && input[pos] == '.') throw CalcException(ERROR_INVALID)
            // Optional exponent, only present when continuing from a
            // scientific-notation result (the keypad has no 'E' key).
            if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                var lookahead = pos + 1
                if (lookahead < input.length && (input[lookahead] == '+' || input[lookahead] == '-')) {
                    lookahead++
                }
                if (lookahead < input.length && input[lookahead].isDigit()) {
                    pos = lookahead
                    while (pos < input.length && input[pos].isDigit()) pos++
                } else {
                    throw CalcException(ERROR_INVALID)
                }
            }
            return input.substring(start, pos).toDoubleOrNull()
                ?: throw CalcException(ERROR_INVALID)
        }
    }
}

/**
 * Pure keypad-input rules: given the current expression and a tapped key,
 * returns the new expression. Keeping this separate from Compose makes the
 * editing behaviour unit-testable and keeps invalid sequences (double dots,
 * stray closing parens, leading operators) from ever being typed.
 *
 * Keys are single characters: digits, '.', '+', '−', '×', '÷', '(', ')', '%'.
 */
object CalculatorInput {

    const val MAX_LENGTH = 100

    private const val OPERATORS = "+−×÷"

    fun append(current: String, key: Char): String {
        if (current.length >= MAX_LENGTH) return current
        val last = current.lastOrNull()
        return when {
            key.isDigit() -> when {
                current == "0" -> key.toString()
                last == ')' || last == '%' -> current + "×" + key
                else -> current + key
            }
            key == '.' -> {
                if (currentNumberHasDot(current)) {
                    current
                } else when (last) {
                    null, '(', '+', '−', '×', '÷' -> current + "0."
                    ')', '%' -> current + "×0."
                    else -> current + "."
                }
            }
            key == '(' -> when (last) {
                null, '(', '+', '−', '×', '÷' -> current + "("
                else -> current + "×(" // digit, ')' or '%'
            }
            key == ')' -> {
                val opens = current.count { it == '(' }
                val closes = current.count { it == ')' }
                if (opens > closes && last != null && (last.isDigit() || last == ')' || last == '%')) {
                    current + ")"
                } else {
                    current
                }
            }
            key == '%' -> {
                if (last != null && (last.isDigit() || last == ')' || last == '%')) {
                    current + "%"
                } else {
                    current
                }
            }
            key in OPERATORS -> appendOperator(current, key)
            else -> current
        }
    }

    private fun appendOperator(current: String, key: Char): String {
        val last = current.lastOrNull()
        return when {
            current.isEmpty() -> if (key == '−') "−" else current
            last == '(' -> if (key == '−') current + "−" else current
            last != null && last in OPERATORS -> {
                // Allow a negative operand after × or ÷ (5×−3); otherwise the
                // new operator replaces the trailing one (5+ then × -> 5×).
                if (key == '−' && (last == '×' || last == '÷')) {
                    current + "−"
                } else if (current.length >= 2 && current[current.length - 2] in "×÷" && last == '−') {
                    // "5×−" then '+': drop the dangling minus, replace '×'.
                    current.dropLast(2) + key
                } else {
                    current.dropLast(1) + key
                }
            }
            else -> current + key
        }
    }

    private fun currentNumberHasDot(current: String): Boolean {
        var i = current.length - 1
        while (i >= 0) {
            val c = current[i]
            if (c == '.') return true
            if (!c.isDigit()) return false
            i--
        }
        return false
    }

    fun backspace(current: String): String = current.dropLast(1)
}
