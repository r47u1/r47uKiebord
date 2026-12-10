package com.codepotro.borno.feature.ime.ui.calculator

import com.codepotro.borno.data.prefs.KiebordPreferences
import com.codepotro.borno.feature.ime.ui.toolbar.ToolbarAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorToolbarTest {

    @Test
    fun testToolbarActionCalculatorExists() {
        assertNotNull(ToolbarAction.CALCULATOR)
        assertEquals(ToolbarAction.CALCULATOR, ToolbarAction.valueOf("CALCULATOR"))
    }

    @Test
    fun testKiebordPreferencesContainsCalculatorInDrawerTools() {
        val prefs = KiebordPreferences()
        assertTrue(
            "drawerTools must contain CALCULATOR by default",
            prefs.drawerTools.contains("CALCULATOR")
        )
        // The pinned toolbar stays as it was; users can drag Calculator in.
        assertTrue(
            "pinnedTools must not contain CALCULATOR by default",
            !prefs.pinnedTools.contains("CALCULATOR")
        )
    }
}
