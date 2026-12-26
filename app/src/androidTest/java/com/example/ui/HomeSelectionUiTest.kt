package com.example.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.model.ConnectionStatus
import com.example.ui.components.LocalUiLanguage
import com.example.ui.screens.GuidedPicker
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.actualServer
import com.example.ui.viewmodel.VpnUiState
import com.example.vpn.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HomeSelectionUiTest {
    @get:Rule val ui = createComposeRule()
    private val source = "00000000-0000-4000-8000-000000000022"
    private val madrid = VlessRealityProfile("test","fi.example.invalid",443,"chrome",
        publicKey="demo",shortId="",serverName="example.org",spiderX="",label="🇪🇸 Madrid — TCP")

    @Test fun beginnerPickerOffersSpainForAnImportedPrettyProfile() {
        var choice: ConnectionTarget? = null
        ui.setContent { MaterialTheme { CompositionLocalProvider(LocalUiLanguage provides "ru") {
            GuidedPicker(source,listOf(madrid),GuidedRoute.AUTO,{}, { _, selected -> choice = selected },{}, {})
        } } }
        ui.onNodeWithText("🇪🇸 Испания").assertExists()
        ui.onNodeWithTag("route_ES").performClick()
        ui.runOnIdle { assertEquals(ConnectionTarget(source,"ES"),choice) }
    }
    @Test fun connectedHomeShowsCountryOfVerifiedProfile() {
        var clicks = 0
        ui.setContent { MaterialTheme { CompositionLocalProvider(LocalUiLanguage provides "ru") {
            HomeScreen(VpnUiState(status=ConnectionStatus.CONNECTED),{clicks++},{},{""},{""},
                beginner=true, profileLabel=actualServer(madrid,true),showProfileEndpoint=false)
        } } }
        ui.onNodeWithText("🇪🇸 Испания").assertExists()
        ui.onNodeWithText("Сервер подписки").assertDoesNotExist()
        ui.onNodeWithTag("vpn_power_button").performClick()
        ui.runOnIdle { assertEquals(1,clicks) }
    }
}
