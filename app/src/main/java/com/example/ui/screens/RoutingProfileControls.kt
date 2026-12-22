package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.*
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutingProfileControls(viewModel: VpnViewModel) {
    val context = LocalContext.current
    val routing by viewModel.routingProfiles.collectAsStateWithLifecycle()
    val editor by viewModel.routingEditor.collectAsStateWithLifecycle()
    val imports by viewModel.importedSubscriptions.collectAsStateWithLifecycle()
    var editNameFor by remember { mutableStateOf<String?>(null) }
    var membershipFor by remember { mutableStateOf<String?>(null) }
    var removeId by remember { mutableStateOf<String?>(null) }
    val sharedName = uiText(R.string.jv_routing_shared)
    val untitled = uiText(R.string.jv_sub_untitled)

    GlassCard {
        GlassToggle(
            uiText(R.string.jv_routing_separate),
            uiText(R.string.jv_routing_separate_hint),
            routing.separate,
            { viewModel.updateRoutingProfiles(context) { it.copy(separate = !it.separate) } },
            helpOnTitle = true, showHelpInline = routing.separate
        )
        if (routing.separate) {
            Text(uiText(R.string.jv_routing_editor, routing.profiles.find { it.id == editor }?.name ?: sharedName))
            if (editor != null) {
                TextButton(onClick = { viewModel.editRoutingProfile(context, null) }) { Text(sharedName) }
            }
            routing.profiles.forEach { profile ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = editor == profile.id, onClick = { viewModel.editRoutingProfile(context, profile.id) })
                    Column(Modifier.weight(1f)) {
                        Text(profile.name)
                        GlassSubtitle(uiText(R.string.jv_routing_group_count, routing.assignments.values.count { it == profile.id }))
                    }
                    TextButton(onClick = { membershipFor = profile.id }) { Text(uiText(R.string.jv_routing_groups)) }
                }
            }
            FlowRow(Modifier.fillMaxWidth()) {
                TextButton(onClick = { editNameFor = "" }) { Text(uiText(R.string.jv_routing_new)) }
                editor?.let { id ->
                    TextButton(onClick = { editNameFor = id }) {
                        Text(uiText(R.string.jv_import_edit), maxLines = 1)
                    }
                    TextButton(onClick = { removeId = id }) { Text(uiText(R.string.jv_sub_remove)) }
                }
            }
        }
    }
    editNameFor?.let { id ->
        var name by remember(id) { mutableStateOf(routing.profiles.find { it.id == id }?.name.orEmpty()) }
        var domains by remember(id) { mutableStateOf(routing.profiles.find { it.id == id }?.rules?.directDomains.orEmpty()) }
        var domainInput by remember(id) { mutableStateOf("") }
        val normalized = CustomDomainRules.normalize(domainInput)
        GlassDialog(uiText(if (id.isEmpty()) R.string.jv_routing_new else R.string.jv_import_edit), { editNameFor = null }) {
            GlassSubtitle(uiText(R.string.jv_profile_domains_hint))
            OutlinedTextField(name, { name = SubscriptionDisplayText.sanitize(it, 48) }, singleLine = true,
                label = { Text(uiText(R.string.jv_import_name)) }, modifier = Modifier.fillMaxWidth())
            SectionLabel(uiText(R.string.jv_profile_domains_title))
            OutlinedTextField(domainInput, { domainInput = it }, singleLine = true,
                label = { Text(uiText(R.string.jv_domain_placeholder)) }, modifier = Modifier.fillMaxWidth(),
                isError = domainInput.isNotBlank() && normalized == null)
            TextButton(enabled = normalized != null && normalized !in domains, onClick = {
                CustomDomainRules.normalize(domainInput)?.let { domains = domains + it; domainInput = "" }
            }) { Text(uiText(R.string.jv_domain_add)) }
            domains.sorted().forEach { host ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(host, Modifier.weight(1f))
                    TextButton(onClick = { domains = domains - host }) { Text(uiText(R.string.jv_domain_remove)) }
                }
            }
            GlassButton(enabled = name.isNotBlank(), onClick = {
                if (id.isEmpty()) {
                    val created = viewModel.createRoutingProfile(context, name)
                    if (created != null) {
                        viewModel.updateRoutingProfiles(context) { it.updateRules(created) { rules -> rules.copy(directDomains = domains) } }
                        membershipFor = created
                    }
                } else viewModel.updateRoutingProfiles(context) {
                    it.rename(id, name).updateRules(id) { rules -> rules.copy(directDomains = domains) }
                }
                editNameFor = null
            }) { Text(uiText(R.string.jv_import_save)) }
        }
    }
    membershipFor?.let { id ->
        val sources = listOf(JUSTIN_SOURCE_ID to "JustinVPN") + imports.items.map { it.id to it.name.ifBlank { untitled } }
        var selected by remember(id) { mutableStateOf(routing.assignments.filterValues { it == id }.keys) }
        GlassDialog(uiText(R.string.jv_routing_groups), { membershipFor = null }) {
            GlassSubtitle(uiText(R.string.jv_routing_groups_hint))
            sources.forEach { (sourceId, name) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(sourceId in selected, onCheckedChange = { checked ->
                        selected = if (checked) selected + sourceId else selected - sourceId
                    })
                    Column(Modifier.weight(1f)) {
                        Text(name)
                        val current = routing.assignments[sourceId]
                        routing.profiles.find { it.id == current && it.id != id }?.let { GlassSubtitle(it.name) }
                    }
                }
            }
            GlassButton(onClick = {
                val ids = sources.mapTo(mutableSetOf()) { it.first }
                viewModel.updateRoutingProfiles(context) { it.assign(selected.intersect(ids), id) }
                membershipFor = null
            }) { Text(uiText(R.string.jv_import_save)) }
        }
    }
    removeId?.let { id ->
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text(uiText(R.string.jv_routing_remove_title)) },
            text = { Text(uiText(R.string.jv_routing_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.updateRoutingProfiles(context) { it.remove(id) }
                    removeId = null
                }) { Text(uiText(R.string.jv_sub_remove)) }
            },
            dismissButton = { TextButton(onClick = { removeId = null }) { Text(uiText(R.string.jv_close)) } }
        )
    }
}
