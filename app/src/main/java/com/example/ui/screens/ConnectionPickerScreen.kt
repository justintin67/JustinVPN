package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectionPickerScreen(
    viewModel: VpnViewModel,
    profiles: List<VlessRealityProfile>,
    selectedProfile: VlessRealityProfile?,
    isConnectionActive: Boolean,
    onChoose: (ConnectionTarget) -> Unit,
    onConnect: (ConnectionTarget, Boolean) -> Unit,
    onSubscribe: () -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
    allowCatalog: Boolean = true,
    phoneWhitelist: Boolean = false,
) {
    val context = LocalContext.current
    val imports by viewModel.importedSubscriptions.collectAsStateWithLifecycle()
    val target by viewModel.selectedTarget.collectAsStateWithLifecycle()
    val active by viewModel.activeTarget.collectAsStateWithLifecycle()
    val scans by viewModel.latency.collectAsStateWithLifecycle()
    val refreshing by viewModel.justinRefreshing.collectAsStateWithLifecycle()
    val downloadFailure by viewModel.managedDownloadFailure.collectAsStateWithLifecycle()
    val access by JustinAccount.access.collectAsStateWithLifecycle()
    val managedAllowed = access.permits()
    var verifyingAccount by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var showCatalog by remember { mutableStateOf(false) }
    var catalogLoading by remember { mutableStateOf(false) }
    var catalogError by remember { mutableStateOf<Int?>(null) }
    val catalogProfiles = remember(profiles) { profiles.filter(AddressCatalog::supports).distinctBy(SmartConnectProfileKey::of) }
    val countries = remember(profiles) {
        profiles.filterNot(SmartConnectProfileOrder::manualOnly)
            .mapNotNull { it.shownCountry() }.distinct()
    }
    val whitelist = remember(profiles, phoneWhitelist) {
        if (phoneWhitelist) guidedWhitelistProfiles(JUSTIN_SOURCE_ID, profiles) else emptyList()
    }
    val whitelistKeys = remember(whitelist) { whitelist.mapTo(mutableSetOf(), SmartConnectProfileKey::of) }
    val manualProfiles = if (phoneWhitelist) profiles.filter { SmartConnectProfileKey.of(it) !in whitelistKeys } else profiles
    val hasConflicts = remember(profiles, imports.items) {
        profiles.any { it.policyConflict } || imports.items.any { sub -> sub.profiles.any { it.policyConflict } }
    }
    val legacyTarget = ConnectionTarget()
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var openSource by remember { mutableStateOf<String?>(null) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    val newSubscription = ""
    val editItem = imports.items.find { it.id == editId }
    val expanded = imports.items.find { it.id == openSource }
    val deleteItem = imports.items.find { it.id == deleteId }
    val managedTargets = remember(countries) { countries.map { ConnectionTarget(country = it) } }

    LaunchedEffect(managedTargets) {
        viewModel.updateLatencyNetwork(context)
        if (managedTargets.isNotEmpty()) viewModel.scanLatency(context, managedTargets)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.cancelLatencyScan() }
    }
    val language = Locale.forLanguageTag(LocalUiLanguage.current)
    val title = uiText(R.string.jv_connection_picker)
    val (pinnedSubscriptions, otherSubscriptions) = remember(imports.items) { imports.items.partition { it.pinned } }
    val subscriptionCard: @Composable (ImportedSubscription) -> Unit = { subscription ->
        val sourceTarget = ConnectionTarget(sourceId = subscription.id)
        val profileKeys = remember(subscription.profiles) {
            subscription.profiles.mapTo(mutableSetOf(), SmartConnectProfileKey::of)
        }
        val name = subscription.name.ifBlank { uiText(R.string.jv_sub_untitled) }
        GlassCard {
            GlassAction(title = name, subtitle = words("Выбрать подписку для главной кнопки", "Use this subscription on Home"),
                onClick = { onChoose(sourceTarget.homeSmart()) }, showChevron = target.sourceId != subscription.id)
            if (target.sourceId == subscription.id) GlassSubtitle(words("✓ Выбрана", "✓ Selected"))
            GlassSubtitle(uiText(R.string.jv_profiles_count, subscription.profiles.size))
            if (subscription.skipped > 0) GlassSubtitle(uiText(R.string.jv_sub_ignored, subscription.skipped))
            if (subscription.url != null) {
                GlassSubtitle(uiText(R.string.jv_sub_updated_at,
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, language).format(Date(subscription.updatedAt))))
            }
            LatencyText(scans[sourceTarget]?.forKeys(profileKeys))
            val canConnectAutomatically = viewModel.hasCandidates(sourceTarget)
            if (!canConnectAutomatically && subscription.profiles.isNotEmpty()) {
                GlassSubtitle(uiText(R.string.jv_sub_cdn_manual))
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !imports.busy, onClick = { openSource = subscription.id }) {
                    Text(uiText(R.string.jv_sub_servers))
                }
                TextButton(enabled = !imports.busy, onClick = {
                    viewModel.clearImportError()
                    editId = subscription.id
                }) { Text(uiText(R.string.jv_import_edit)) }
                TextButton(enabled = !imports.busy, onClick = {
                    viewModel.setImportedSubscriptionPinned(context, subscription.id, !subscription.pinned)
                }) { Text(uiText(if (subscription.pinned) R.string.jv_sub_unpin else R.string.jv_sub_pin)) }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (subscription.url != null) {
                    TextButton(enabled = !imports.busy, onClick = {
                        viewModel.refreshImportedSubscription(context, subscription.id)
                    }) { Text(uiText(R.string.jv_sub_refresh)) }
                }
                LatencyButton(scans[sourceTarget], viewModel::cancelLatencyScan) {
                    viewModel.scanLatency(context, listOf(sourceTarget), force = true)
                }
                TextButton(enabled = !imports.busy, onClick = { deleteId = subscription.id }) {
                    Text(uiText(R.string.jv_sub_remove))
                }
            }
        }
    }
    val countryCard: @Composable (String) -> Unit = { country ->
        val countryTarget = ConnectionTarget(country = country)
        val countryProfiles = remember(profiles, country) { profiles.filter(countryTarget::matchesCandidate) }
        val profileKeys = remember(countryProfiles) {
            countryProfiles.mapTo(mutableSetOf(), SmartConnectProfileKey::of)
        }
        val location = remember(countryProfiles, country, language) {
            SubscriptionDisplayText.badge(country, language)
        }
        LocationCard(
            name = location,
            latency = scans[countryTarget]?.forKeys(profileKeys),
            selected = (active ?: target) == countryTarget,
            onConnect = { onChoose(countryTarget) },
            onCancelLatency = viewModel::cancelLatencyScan,
            onLatency = { viewModel.scanLatency(context, listOf(countryTarget), force = true) }
        )
    }
    val (primaryCountries, secondaryCountries) = remember(countries, phoneWhitelist) {
        if (phoneWhitelist) phoneCountryGroups(countries) else countries to emptyList()
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showTitle) item { Text(title, style = MaterialTheme.typography.headlineSmall) }
        item {
            Button(
                onClick = {
                    viewModel.clearImportError()
                    editId = newSubscription
                },
                enabled = imports.ready && !imports.busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text(uiText(R.string.jv_import_title)) }
        }
        if (editId == null) {
            imports.error?.let { error ->
                item {
                    Text(uiText(importErrorString(error)), color = MaterialTheme.colorScheme.error)
                    if (!imports.ready) TextButton(onClick = { viewModel.loadConnectionSources(context) }) {
                        Text(uiText(R.string.jv_import_retry))
                    }
                }
            }
        }
        if (imports.busy && editId == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (pinnedSubscriptions.isNotEmpty()) {
            item { SectionLabel(uiText(R.string.jv_sub_pinned_title)) }
            items(pinnedSubscriptions, key = { it.id }) { subscriptionCard(it) }
        }
        if (managedAllowed || access.verificationPending) item { SectionLabel("JustinVPN") }
        if (!managedAllowed && access.verificationPending) {
            item {
                GlassCard {
                    GlassSubtitle(uiText(R.string.jv_account_verification_unavailable))
                    TextButton(enabled = !verifyingAccount, onClick = {
                        verifyingAccount = true
                        scope.launch {
                            try {
                                if (JustinAccount.refresh() && JustinAccount.access.value.permits()) {
                                    viewModel.refreshSubscription(force = true)
                                }
                            } finally {
                                verifyingAccount = false
                            }
                        }
                    }) {
                        Text(uiText(if (verifyingAccount) R.string.jv_account_refreshing else R.string.jv_refresh_account))
                    }
                }
            }
            items(profiles, key = { "unverified-${SmartConnectProfileKey.of(it)}" }) { profile ->
                GlassAction(
                    title = SubscriptionDisplayText.profileName(profile.label)
                        .ifBlank { profile.transport.uppercase() },
                    subtitle = uiText(R.string.jv_connection_requires_verification),
                    onClick = {}, enabled = false, showChevron = false,
                )
            }
        } else if (!managedAllowed) {
            item { TextButton(onClick = onSubscribe) { Text(uiText(R.string.jv_sub_get_access)) } }
        } else if (profiles.isEmpty()) {
            item {
                GlassCard {
                    val message = if (refreshing) R.string.jv_sub_loading else when (downloadFailure) {
                        SubscriptionHwidFailure.LIMIT -> R.string.jv_sub_device_limit
                        SubscriptionHwidFailure.BLOCKED -> R.string.jv_sub_device_blocked
                        SubscriptionHwidFailure.MISSING -> R.string.jv_sub_device_unrecognized
                        else -> R.string.jv_sub_download_failed
                    }
                    GlassSubtitle(uiText(message))
                    if (!refreshing) {
                        TextButton(onClick = onSubscribe) { Text(uiText(R.string.jv_account)) }
                        TextButton(onClick = { viewModel.refreshSubscription(force = true) }) {
                            Text(uiText(R.string.jv_import_retry))
                        }
                    }
                }
            }
        } else {
            item { GlassAction(title = "JustinVPN", subtitle = words("Выбрать подписку для главной кнопки", "Use this subscription on Home"),
                onClick = { onChoose(ConnectionTarget().homeSmart()) }, showChevron = target.sourceId != JUSTIN_SOURCE_ID) }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !refreshing, onClick = { viewModel.refreshSubscription(force = true) }) {
                        Text(uiText(R.string.jv_sub_refresh))
                    }
                    if (allowCatalog && BuildConfig.JUSTIN_CATALOG_SIGNER.isNotBlank() && catalogProfiles.isNotEmpty()) {
                        TextButton(onClick = {
                            catalogError = null
                            showCatalog = true
                        }) { Text(uiText(R.string.jv_catalog_update)) }
                    }
                    if (manualProfiles.any(legacyTarget::matchesManagedProfile)) {
                        LatencyButton(scans[legacyTarget], viewModel::cancelLatencyScan) {
                            viewModel.scanLatency(context, listOf(legacyTarget), force = true)
                        }
                    }
                }
                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            items(primaryCountries, key = { it }) { countryCard(it) }
            if (phoneWhitelist) {
                item {
                    SectionLabel(words("🏳 Белые списки", "🏳 Whitelists"))
                    if (whitelist.isEmpty()) GlassSubtitle(words("Нет в подписке", "Not in subscription"))
                }
                items(whitelist, key = { "whitelist-${SmartConnectProfileKey.of(it)}" }) { profile ->
                    val manualTarget = whitelistManualTarget(profile)
                    GlassAction(
                        title = SubscriptionDisplayText.profileName(profile.label).ifBlank { profile.transport.uppercase() },
                        subtitle = uiText(R.string.jv_sub_cdn_manual),
                        onClick = { onConnect(manualTarget, false) })
                }
            }
            items(secondaryCountries, key = { it }) { countryCard(it) }
            if (manualProfiles.isNotEmpty()) {
                item {
                    GlassCard {
                        Text(words("Список серверов", "Server list"), style = MaterialTheme.typography.titleMedium)
                    }
                }
                items(manualProfiles, key = { "test-${SmartConnectProfileKey.of(it)}" }) { profile ->
                    val key = SmartConnectProfileKey.of(profile)
                    val country = SubscriptionDisplayText.managedCountry(profile)
                    val scan = scans[ConnectionTarget(country = country)]
                    val delay = scan?.results?.get(key)
                    val noResponse = scan?.noResponse?.contains(key) == true
                    val selected = (active ?: target).sourceId == JUSTIN_SOURCE_ID &&
                        selectedProfile?.let { SmartConnectProfileKey.of(it) == key } == true &&
                        (active ?: target).country == country
                    GlassAction(
                        title = SubscriptionDisplayText.profileName(profile.label)
                            .ifBlank { "${profile.transport.uppercase()} · ${profile.address}:${profile.port}" },
                        subtitle = buildString {
                            append(profile.transport.uppercase())
                            if (SmartConnectProfileOrder.isCdnProfile(profile)) {
                                append(" · ${uiText(R.string.jv_sub_cdn_manual)}")
                            }
                            if (selected) append(" · ✓")
                            if (delay != null) append(" · ${uiText(R.string.jv_sub_latency_value, delay)}")
                            else if (noResponse) append(" · ${uiText(R.string.jv_sub_latency_no_response)}")
                        },
                        onClick = { onConnect(ConnectionTarget(country = country, profileKey = SubscriptionRefreshPolicy.choiceKey(profile)), false) }
                    )
                }
            }
        }

        if (hasConflicts) {
            item {
                GlassSubtitle(words("У части узлов расходятся метки страны или БС. Для них доступен только ручной выбор.",
                    "Some nodes have conflicting country or CDN labels. Manual selection only."))
            }
        }
        if (otherSubscriptions.isNotEmpty() || (imports.ready && imports.items.isEmpty())) {
            item { SectionLabel(uiText(R.string.jv_sub_imported_title)) }
            if (otherSubscriptions.isEmpty()) item { GlassSubtitle(uiText(R.string.jv_sub_imported_empty)) }
            items(otherSubscriptions, key = { it.id }) { subscriptionCard(it) }
        }
    }
    if (editId == newSubscription || editItem != null) {
        SubscriptionEditorDialog(
            item = editItem, busy = imports.busy, error = imports.error,
            onResetError = viewModel::clearImportError,
            onDismiss = { viewModel.clearImportError(); editId = null },
            onSave = { name, input ->
                val done = { editId = null }
                if (editItem == null) viewModel.importSubscription(context, input, name, done)
                else viewModel.editImportedSubscription(context, editItem.id, name, input, done)
            }
        )
    }
    if (expanded != null) {
        val groupScan = scans[ConnectionTarget(sourceId = expanded.id)]
        val rows = remember(expanded.profiles) {
            expanded.profiles.map { profile -> SmartConnectProfileKey.of(profile) to profile }
        }
        ProfileBrowserDialog(
            title = expanded.name.ifBlank { uiText(R.string.jv_sub_servers) },
            onDismiss = { openSource = null },
        ) {
                LazyColumn(
                    Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(rows, key = { it.first }) { (key, profile) ->
                        val nodeTarget = remember(expanded.id, key) {
                            ConnectionTarget(sourceId = expanded.id, profileKey = SubscriptionRefreshPolicy.choiceKey(profile))
                        }
                        val measurement = scans[nodeTarget]
                        val delay = if (measurement == null) groupScan?.results?.get(key) else measurement.results[key]
                        val noResponse = (measurement ?: groupScan)?.noResponse?.contains(key) == true
                        GlassCard {
                            Text(
                                SubscriptionDisplayText.profileName(profile.label).ifBlank { "${profile.address}:${profile.port}" },
                                style = MaterialTheme.typography.titleMedium
                            )
                            GlassSubtitle(if (profile.security == StreamSecurity.TLS)
                                "${profile.protocol} · ${profile.transport.uppercase()} · TLS"
                                else profile.transport.uppercase())
                            if (SmartConnectProfileOrder.isCdnProfile(profile)) {
                                GlassSubtitle(uiText(R.string.jv_sub_cdn_manual))
                            }
                            when {
                                measurement?.running == true -> LatencyText(measurement)
                                delay != null -> LatencyText(LatencyScanState(results = mapOf(key to delay)))
                                noResponse -> GlassSubtitle(uiText(R.string.jv_sub_latency_no_response))
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = {
                                    openSource = null
                                    onConnect(nodeTarget, false)
                                }) { Text(uiText(R.string.jv_connect)) }
                                LatencyButton(measurement, viewModel::cancelLatencyScan) {
                                    viewModel.scanLatency(context, listOf(nodeTarget), force = true)
                                }
                            }
                        }
                    }
                }
        }
    }
    LaunchedEffect(managedAllowed) {
        if (!managedAllowed) showCatalog = false
    }
    if (showCatalog && managedAllowed) {
        AlertDialog(
            onDismissRequest = { if (!catalogLoading) showCatalog = false },
            title = { Text(uiText(R.string.jv_catalog_update)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (catalogLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    catalogError?.let { Text(uiText(it), color = MaterialTheme.colorScheme.error) }
                    catalogProfiles.forEach { profile ->
                        TextButton(enabled = !catalogLoading, onClick = {
                            catalogLoading = true
                            catalogError = null
                            scope.launch {
                                try {
                                    val destination = viewModel.updateAddressCatalog(context, profile)
                                    showCatalog = false
                                    onConnect(destination, false)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    catalogError = when ((e as? JustinAccountError)?.status) {
                                        404 -> R.string.jv_catalog_not_published
                                        401, 403 -> R.string.jv_account_access_required.also { JustinAccount.checkNow() }
                                        else -> R.string.jv_catalog_rejected
                                    }
                                } finally {
                                    catalogLoading = false
                                }
                            }
                        }) {
                            Text(SubscriptionDisplayText.profileName(profile.label).ifBlank { "${profile.transport.uppercase()} · ${profile.port}" })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !catalogLoading, onClick = { showCatalog = false }) { Text(uiText(R.string.jv_close)) }
            }
        )
    }
    if (deleteItem != null) {
        AlertDialog(
            onDismissRequest = { if (!imports.busy) deleteId = null },
            title = { Text(uiText(R.string.jv_sub_remove_title)) },
            text = { Text(uiText(R.string.jv_sub_remove_body)) },
            confirmButton = {
                TextButton(enabled = !imports.busy, onClick = {
                    viewModel.removeImportedSubscription(context, deleteItem.id) { deleteId = null }
                }) { Text(uiText(R.string.jv_sub_remove)) }
            },
            dismissButton = { TextButton(enabled = !imports.busy, onClick = { deleteId = null }) { Text(uiText(R.string.jv_close)) } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationCard(
    name: String, latency: LatencyScanState?, selected: Boolean,
    onConnect: () -> Unit, onCancelLatency: () -> Unit, onLatency: () -> Unit
) {
    GlassCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (selected) Text("✓", color = MaterialTheme.colorScheme.primary)
            LatencyText(latency)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onConnect) { Text(words("Выбрать страну", "Select country")) }
            LatencyButton(latency, onCancelLatency, onLatency)
        }
    }
}

@Composable
private fun LatencyButton(state: LatencyScanState?, cancel: () -> Unit, start: () -> Unit) {
    val running = state?.running == true && state.total != null
    TextButton(onClick = if (running) cancel else start) {
        Text(uiText(if (running) R.string.jv_sub_latency_cancel else R.string.jv_sub_latency_action))
    }
}

@Composable
private fun LatencyText(state: LatencyScanState?) {
    if (state == null) return
    Column {
        val best = state.best
        if (best != null) Text(uiText(R.string.jv_sub_latency_value, best), color = MaterialTheme.colorScheme.primary)
        if (state.total != null) {
            val label = if (state.running) R.string.jv_sub_latency_progress else R.string.jv_sub_latency_completed
            GlassSubtitle(uiText(label, state.completed, state.total))
        } else if (state.running) {
            GlassSubtitle(uiText(R.string.jv_sub_measuring))
        } else if (best == null) {
            GlassSubtitle(uiText(R.string.jv_sub_latency_empty))
        }
    }
}

private fun LatencyScanState.forKeys(keys: Set<String>): LatencyScanState {
    return copy(results = results.filterKeys(keys::contains), noResponse = noResponse.intersect(keys))
}

