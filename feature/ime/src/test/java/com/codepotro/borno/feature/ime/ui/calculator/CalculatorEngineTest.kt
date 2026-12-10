package com.codepotro.borno.feature.ime.ui.calculator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorEngineTest {

    private fun value(expression: String): Double {
        val result = CalculatorEngine.evaluate(expression)
        assertTrue("Expected success for '$expression' but was $result", result is CalculatorEngine.Result.Success)
        return (result as CalculatorEngine.Result.Success).value
    }

    private fun error(expression: String): String {
        val result = CalculatorEngine.evaluate(expression)
        assertTrue("Expected error for '$expression' but was $result", result is CalculatorEngine.Result.Error)
        return (result as CalculatorEngine.Result.Error).message
    }

    private fun assertValue(expected: Double, expression: String) {
        assertEquals("evaluate('$expression')", expected, value(expression), 1e-9)
    }

    // --- Basics and precedence ---

    @Test
    fun `addition subtraction multiplication division`() {
        assertValue(7.0, "3+4")
        assertValue(-1.0, "3-4")
        assertValue(12.0, "3*4")
        assertValue(2.5, "10/4")
    }

    @Test
    fun `keypad glyphs are accepted`() {
        assertValue(12.0, "3×4")
        assertValue(2.5, "10÷4")
        assertValue(-1.0, "3−4")
    }

    @Test
    fun `multiplication binds tighter than addition`() {
        assertValue(14.0, "2+3*4")
        assertValue(10.0, "2*3+4")
        assertValue(26.0, "2*3+4*5")
        assertValue(4.0, "10-2*3")
    }

    @Test
    fun `same precedence is left associative`() {
        assertValue(3.0, "10-4-3")
        assertValue(2.0, "20/5/2")
        assertValue(5.0, "100/10*0.5")
    }

    @Test
    fun `parentheses override precedence`() {
        assertValue(20.0, "(2+3)*4")
        assertValue(14.0, "2*(3+4)")
        assertValue(9.0, "((1+2))*3")
        assertValue(3.0, "18/(2+4)")
    }

    @Test
    fun `implicit multiplication`() {
        assertValue(8.0, "2(3+1)")
        assertValue(21.0, "(1+2)(3+4)")
        assertValue(6.0, "(2)3")
    }

    @Test
    fun `unary plus and minus`() {
        assertValue(-5.0, "-5")
        assertValue(5.0, "+5")
        assertValue(-15.0, "5*-3")
        assertValue(-15.0, "5×−3")
        assertValue(8.0, "5--3")
        assertValue(-8.0, "-(3+5)")
        assertValue(5.0, "--5")
    }

    // --- Decimals and percent ---

    @Test
    fun `decimals`() {
        assertValue(3.75, "1.5+2.25")
        assertValue(0.5, ".5")
        assertValue(5.0, "5.")
        assertValue(0.3, "0.1+0.2")
        assertValue(2.0, "1.25*1.6")
    }

    @Test
    fun `percent is a postfix divide by 100`() {
        assertValue(0.5, "50%")
        assertValue(20.0, "200*10%")
        assertValue(200.1, "200+10%")
        assertValue(0.25, "(10+15)%")
        assertValue(0.005, "50%%")
    }

    @Test
    fun `scientific notation from a previous result`() {
        assertValue(1.5e12, "1.5E12")
        assertValue(3e12, "1.5E12*2")
        assertValue(0.0015, "1.5E-3")
    }

    @Test
    fun `whitespace is ignored`() {
        assertValue(7.0, " 3 + 4 ")
    }

    // --- Errors ---

    @Test
    fun `empty expression is an error`() {
        assertEquals(CalculatorEngine.ERROR_EMPTY, error(""))
        assertEquals(CalculatorEngine.ERROR_EMPTY, error("   "))
    }

    @Test
    fun `divide by zero is a friendly error`() {
        assertEquals(CalculatorEngine.ERROR_DIVIDE_BY_ZERO, error("1/0"))
        assertEquals(CalculatorEngine.ERROR_DIVIDE_BY_ZERO, error("1÷0"))
        assertEquals(CalculatorEngine.ERROR_DIVIDE_BY_ZERO, error("5/(3-3)"))
        assertEquals(CalculatorEngine.ERROR_DIVIDE_BY_ZERO, error("0/0"))
    }

    @Test
    fun `malformed expressions are errors not crashes`() {
        for (bad in listOf("3+", "(", "(3+4", "3+4)", "3**4", "abc", "1.2.3", ".", "%", "()", "3+*4", "/5")) {
            assertEquals("evaluate('$bad')", CalculatorEngine.ERROR_INVALID, error(bad))
        }
    }

    @Test
    fun `deeply nested expression does not overflow the stack`() {
        val deep = "(".repeat(500) + "1" + ")".repeat(500)
        assertEquals(CalculatorEngine.ERROR_INVALID, error(deep))
        val manyMinuses = "-".repeat(500) + "1"
        assertEquals(CalculatorEngine.ERROR_INVALID, error(manyMinuses))
    }

    @Test
    fun `overflow is reported instead of infinity`() {
        assertEquals(CalculatorEngine.ERROR_TOO_LARGE, error("1E308*10"))
    }

    // --- Formatting ---

    @Test
    fun `format trims integers and float noise`() {
        assertEquals("7", CalculatorEngine.format(7.0))
        assertEquals("0", CalculatorEngine.format(0.0))
        assertEquals("0", CalculatorEngine.format(-0.0))
        assertEquals("-1", CalculatorEngine.format(-1.0))
        assertEquals("2.5", CalculatorEngine.format(2.5))
        assertEquals("0.3", CalculatorEngine.format(0.1 + 0.2))
        assertEquals("0.333333333333", CalculatorEngine.format(1.0 / 3.0))
        assertEquals("123456789", CalculatorEngine.format(123456789.0))
    }

    @Test
    fun `format uses scientific notation only for extreme magnitudes`() {
        assertEquals("1.5E15", CalculatorEngine.format(1.5e15))
        assertEquals("1E-10", CalculatorEngine.format(1e-10))
        assertEquals("999999999999", CalculatorEngine.format(999999999999.0))
    }

    @Test
    fun `formatted result can be evaluated again`() {
        for (v in listOf(7.0, 2.5, 1.0 / 3.0, 1.5e15, 1e-10, -42.25)) {
            assertEquals(v, value(CalculatorEngine.format(v)), absTolerance(v))
        }
    }

    private fun absTolerance(v: Double): Double = kotlin.math.abs(v) * 1e-9 + 1e-12
}

class CalculatorInputTest {

    private fun type(keys: String, start: String = ""): String =
        keys.fold(start) { expr, key -> CalculatorInput.append(expr, key) }

    @Test
    fun `digits and operators append`() {
        assertEquals("12+3", type("12+3"))
        assertEquals("7×8", type("7×8"))
    }

    @Test
    fun `leading zero is replaced`() {
        assertEquals("5", type("05"))
        assertEquals("0", type("00"))
        assertEquals("10", type("10"))
        assertEquals("0.5", type("0.5"))
    }

    @Test
    fun `only one dot per number`() {
        assertEquals("1.23", type("1.2.3"))
        assertEquals("1.2+3.4", type("1.2+3.4"))
        assertEquals("0.5", type(".5"))
        assertEquals("3+0.5", type("3+.5"))
    }

    @Test
    fun `operators replace a trailing operator`() {
        assertEquals("5×", type("5+×"))
        assertEquals("5+", type("5×+"))
        assertEquals("5+", type("5×−+"))
    }

    @Test
    fun `negative operand after multiply or divide`() {
        assertEquals("5×−3", type("5×−3"))
        assertEquals("5÷−3", type("5÷−3"))
    }

    @Test
    fun `leading operator rules`() {
        assertEquals("", type("+"))
        assertEquals("", type("×"))
        assertEquals("−5", type("−5"))
        assertEquals("(−5)", type("(−5)"))
        assertEquals("(", type("(+"))
    }

    @Test
    fun `parentheses rules`() {
        assertEquals("(3+4)", type("(3+4)"))
        assertEquals("3", type("3)"))
        assertEquals("2×(3)", type("2(3)"))
        assertEquals("(2)×(3)", type("(2)(3)"))
        assertEquals("(3+", type("(3+)"))
    }

    @Test
    fun `percent rules`() {
        assertEquals("50%", type("50%"))
        assertEquals("", type("%"))
        assertEquals("5+", type("5+%"))
        assertEquals("50%×2", type("50%2"))
    }

    @Test
    fun `backspace drops one character`() {
        assertEquals("12+", CalculatorInput.backspace("12+3"))
        assertEquals("", CalculatorInput.backspace(""))
    }

    @Test
    fun `input length is capped`() {
        val long = type("1".repeat(CalculatorInput.MAX_LENGTH + 50))
        assertEquals(CalculatorInput.MAX_LENGTH, long.length)
    }
}
