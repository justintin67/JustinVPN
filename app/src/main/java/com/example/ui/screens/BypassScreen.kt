package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.vpn.CustomDomainRules
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnUiState

@Composable
fun BypassScreen(state: VpnUiState, onToggleRuRouting: () -> Unit, onDirectDomainsChange: (Set<String>) -> Unit,
    modifier: Modifier = Modifier, beginner: Boolean = false, modeAction: @Composable () -> Unit = {},
    routingControls: @Composable () -> Unit = {}) {
    var domainInput by remember { mutableStateOf("") }
    val domainNotice = remember { SnackbarHostState() }
    var domainNoticeRevision by remember { mutableIntStateOf(0) }
    val reconnectNotice = uiText(R.string.jv_domain_reconnect_notice)
    LaunchedEffect(domainNoticeRevision) {
        if (domainNoticeRevision > 0) {
            domainNotice.showSnackbar(reconnectNotice, withDismissAction = true, duration = SnackbarDuration.Short)
        }
    }
    val normalizedDomain = CustomDomainRules.normalize(domainInput)
    val domainRows = remember(state.directDomains) { state.directDomains.sorted() }
    val canAdd = normalizedDomain != null && normalizedDomain !in state.directDomains
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                GlassCard {
                    if (beginner) {
                        HelpTitle("Smart RU Routing", uiText(R.string.jv_ru_beginner_enabled) + "\n\n" + uiText(R.string.jv_next_connection))
                    } else {
                        GlassToggle("Smart RU Routing", uiText(R.string.jv_ru_hint) + "\n\n" +
                            uiText(R.string.jv_ru_scope_hint) + "\n\n" + uiText(R.string.jv_next_connection), state.ruRoutingEnabled,
                            onToggleRuRouting, Modifier.testTag("ru_routing_toggle"), helpOnTitle = true)
                    }
                }
            }
            item {
                GlassCard {
                    HelpTitle(uiText(R.string.jv_domain_title), uiText(R.string.jv_domain_hint))
                    OutlinedTextField(domainInput, { domainInput = it },
                        modifier = Modifier.fillMaxWidth().testTag("direct_domain_input"), singleLine = true,
                        label = { Text(uiText(R.string.jv_domain_placeholder)) },
                        isError = domainInput.isNotBlank() && normalizedDomain == null)
                    if (domainInput.isNotBlank() && normalizedDomain == null) {
                        Text(uiText(R.string.jv_domain_invalid), color = MaterialTheme.colorScheme.error)
                    }
                    if (normalizedDomain != null) {
                        GlassSubtitle(if (canAdd) normalizedDomain else words("Уже в списке", "Already listed"))
                    }
                    GlassButton(onClick = {
                        CustomDomainRules.normalize(domainInput)?.let {
                            onDirectDomainsChange(state.directDomains + it)
                            domainInput = ""
                            domainNoticeRevision++
                        }
                    }, enabled = canAdd, modifier = Modifier.testTag("direct_domain_add").auraTouch(canAdd)) {
                        Text(uiText(R.string.jv_domain_add))
                    }
                    GlassSubtitle(uiText(R.string.jv_next_connection))
                }
            }
            items(domainRows, key = { "direct:$it" }) { host ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(host, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        onDirectDomainsChange(state.directDomains - host)
                        domainNoticeRevision++
                    }) { Text(uiText(R.string.jv_domain_remove)) }
                }
            }
            if (!beginner) {
                item { routingControls() }
                if (state.splitTunnelingEnabled) item { GlassSubtitle(uiText(R.string.jv_app_bypass_moved)) }
            } else item { modeAction() }
        }
        SnackbarHost(domainNotice, Modifier.align(Alignment.TopCenter).padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("direct_domain_notice"))
    }
}
