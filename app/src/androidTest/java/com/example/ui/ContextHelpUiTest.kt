package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.ui.components.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Device tests: no account API, native core, subscription or real VPN is started. */
class ContextHelpUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun titleOpensHelpWithoutTogglingOrMovingThePage() {
        var enabled = false
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalStaticGlass provides true, LocalUiLanguage provides "ru") {
                    Column {
                        GlassToggle("Option", "Detailed explanation", false, { enabled = !enabled }, helpOnTitle = true)
                        Box(Modifier.height(20.dp).testTag("unchanged_anchor"))
                    }
                }
            }
        }
        val before = ui.onNodeWithTag("unchanged_anchor").fetchSemanticsNode().boundsInRoot
        ui.onNodeWithText("Option").performClick()
        ui.onNodeWithText("Detailed explanation").assertIsDisplayed()
        ui.runOnIdle { assertFalse(enabled) }
        ui.onNodeWithText("Закрыть").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Detailed explanation").assertDoesNotExist()
        assertEquals(before, ui.onNodeWithTag("unchanged_anchor").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun repeatedHelpOpeningDoesNotRetainInvisibleDialogs() {
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalStaticGlass provides true, LocalUiLanguage provides "ru") {
                    HelpTitle("Option", "Explanation")
                }
            }
        }
        repeat(12) {
            ui.onNodeWithText("Option").performClick()
            ui.onNodeWithText("Explanation").assertIsDisplayed()
            ui.onNodeWithText("Закрыть").performClick()
            ui.waitForIdle()
            ui.onNodeWithText("Explanation").assertDoesNotExist()
            ui.onAllNodesWithText("Option").assertCountEquals(1)
        }
    }

    @Test fun busyImportStyleDialogCannotBeDismissedByTheCloseButton() {
        var dismissed = false
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalStaticGlass provides true, LocalUiLanguage provides "ru") {
                    GlassDialog("Saving", { dismissed = true }, dismissEnabled = false) { GlassSubtitle("In progress") }
                }
            }
        }
        ui.onNodeWithText("Закрыть").assertIsNotEnabled()
        ui.runOnIdle { assertFalse(dismissed) }
        ui.onNodeWithText("In progress").assertIsDisplayed()
    }
}
