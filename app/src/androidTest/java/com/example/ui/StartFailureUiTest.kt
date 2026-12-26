package com.example.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.components.LocalUiLanguage
import com.example.ui.screens.ConnectionStartFailureDialog
import com.example.vpn.ConnectionTarget
import com.example.vpn.StartFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class StartFailureUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun backgroundFailureOffersNoImplicitConnection() {
        val failed = StartFailure(ConnectionTarget(), false, false, "VPN_PERMISSION", false)
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalUiLanguage provides "ru") {
                    ConnectionStartFailureDialog(failed, {}) { error("implicit retry") }
                }
            }
        }
        ui.onNodeWithText("Повторить").assertDoesNotExist()
        ui.onNodeWithText("Закрыть").performClick()
    }

    @Test fun dismissDoesNotConnectAndRetryKeepsOriginalRequest() {
        val request = StartFailure(ConnectionTarget(country = "FI"), smart = true, guided = false)
        val visible = mutableStateOf(true)
        var retried: StartFailure? = null
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalUiLanguage provides "ru") {
                    if (visible.value) {
                        ConnectionStartFailureDialog(request, { visible.value = false }) { retried = it }
                    }
                }
            }
        }
        ui.onNodeWithText("Закрыть").performClick()
        ui.onNodeWithText("VPN не запущен").assertDoesNotExist()
        ui.runOnIdle {
            assertNull(retried)
            visible.value = true
        }
        ui.onNodeWithText("Повторить").performClick()
        ui.onNodeWithText("VPN не запущен").assertDoesNotExist()
        ui.runOnIdle { assertEquals(request, retried) }
    }
}
