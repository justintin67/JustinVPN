package com.example.ui.screens

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.*
import com.example.vpn.*
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SubscriptionEditorDialog(
    item: ImportedSubscription?,
    busy: Boolean,
    error: ImportError?,
    onResetError: () -> Unit,
    onDismiss: () -> Unit,
    allowManual: Boolean = true,
    onSave: (String, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(item?.id) { mutableStateOf(item?.name.orEmpty()) }
    // URL and protocol credentials are deliberately kept out of Android saved state.
    var input by remember(item?.id) { mutableStateOf(item?.url.orEmpty()) }
    var manual by rememberSaveable(item?.id) { mutableStateOf(false) }
    var showInput by remember { mutableStateOf(false) }
    var decodingQr by remember { mutableStateOf(false) }
    var inputError by remember { mutableStateOf<Int?>(null) }

    fun readValue(value: String?) {
        onResetError()
        if (value.isNullOrBlank()) {
            inputError = R.string.jv_import_empty_input
        } else if (value.length > ImportedSubscriptionLoader.MAX_BODY_SIZE) {
            inputError = R.string.jv_import_too_large
        } else {
            inputError = null
            input = value
            manual = false
            showInput = false
        }
    }

    val camera = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents != null) readValue(contents)
        else if (result.originalIntent?.getBooleanExtra("MISSING_CAMERA_PERMISSION", false) == true) {
            inputError = R.string.jv_import_qr_error
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            decodingQr = true
            scope.launch {
                val value = try {
                    readSubscriptionQr(context, uri)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    decodingQr = false
                }
                if (value == null) inputError = R.string.jv_import_qr_error else readValue(value)
            }
        }
    }
    val qrPrompt = uiText(R.string.jv_import_qr_prompt)
    val canUseMethods = !busy && !decodingQr
    val manualAllowed = allowManual && (item == null || item.url == null &&
        item.profiles.singleOrNull()?.security == StreamSecurity.REALITY)

    GlassDialog(
        title = uiText(if (item == null) R.string.jv_import_title else R.string.jv_import_edit),
        onDismiss = { if (!busy) onDismiss() },
        secure = true, dismissEnabled = !busy
    ) {
        OutlinedTextField(
            name, { name = SubscriptionDisplayText.sanitize(it) }, enabled = !busy,
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(uiText(R.string.jv_import_name)) }
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = canUseMethods, onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                val clip = clipboard?.primaryClip
                readValue(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString())
            }) { Text(uiText(R.string.jv_import_clipboard)) }
            TextButton(enabled = canUseMethods && context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY), onClick = {
                onResetError()
                inputError = null
                runCatching {
                    camera.launch(ScanOptions().setCaptureActivity(SubscriptionQrActivity::class.java)
                        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        .setPrompt(qrPrompt).setBeepEnabled(false).setOrientationLocked(false))
                }.onFailure { inputError = R.string.jv_import_qr_error }
            }) { Text(uiText(R.string.jv_import_qr)) }
            TextButton(enabled = canUseMethods, onClick = {
                onResetError()
                inputError = null
                runCatching { photos.launch("image/*") }.onFailure { inputError = R.string.jv_import_qr_error }
            }) { Text(uiText(R.string.jv_import_qr_image)) }
        }
        if (manualAllowed) {
            GlassChoices(
                listOf("text" to uiText(R.string.jv_import_link),
                    "manual" to uiText(R.string.jv_import_manual)),
                if (manual) "manual" else "text"
            ) {
                if (canUseMethods) {
                    onResetError()
                    inputError = null
                    manual = it == "manual"
                }
            }
        }
        inputError?.let { Text(uiText(it), color = MaterialTheme.colorScheme.error) }
        error?.let { Text(uiText(importErrorString(it)), color = MaterialTheme.colorScheme.error) }
        if (busy || decodingQr) CircularProgressIndicator()
        if (manual && manualAllowed) {
            ManualVlessForm(initial = item?.profiles?.singleOrNull(), enabled = canUseMethods) {
                onResetError()
                inputError = null
                onSave(name, it)
            }
        } else {
            OutlinedTextField(
                input, {
                    if (it.length <= ImportedSubscriptionLoader.MAX_BODY_SIZE) {
                        input = it
                        inputError = null
                        onResetError()
                    }
                },
                enabled = canUseMethods, modifier = Modifier.fillMaxWidth(),
                label = { Text(uiText(if (item?.url != null) R.string.jv_import_url else R.string.jv_import_link_field)) },
                supportingText = {
                    Text(uiText(if (item?.url == null && item != null) R.string.jv_import_replace_hint else R.string.jv_import_format_hint))
                },
                keyboardOptions = KeyboardOptions(keyboardType = if (showInput) KeyboardType.Uri else KeyboardType.Password),
                visualTransformation = if (showInput) VisualTransformation.None else PasswordVisualTransformation(),
                maxLines = if (showInput) 4 else 2
            )
            if (input.isNotBlank()) {
                TextButton(onClick = { showInput = !showInput }) {
                    Text(uiText(if (showInput) R.string.jv_import_hide else R.string.jv_import_show))
                }
            }
            GlassButton(
                onClick = { onSave(name, input) },
                enabled = canUseMethods && (input.isNotBlank() || item != null),
                modifier = Modifier.fillMaxWidth()
            ) { Text(uiText(if (item == null) R.string.jv_import_add else R.string.jv_import_save)) }
        }
    }
}

@Composable
private fun ManualVlessForm(initial: VlessRealityProfile?, enabled: Boolean, onSave: (String) -> Unit) {
    val initialTransport = ManualTransport.entries.find { it.wireName == initial?.transport } ?: ManualTransport.TCP
    var transport by rememberSaveable { mutableStateOf(initialTransport.name) }
    val selectedTransport = ManualTransport.valueOf(transport)
    var address by remember { mutableStateOf(initial?.address.orEmpty()) }
    var port by remember { mutableStateOf(initial?.port?.toString() ?: "443") }
    var uuid by remember { mutableStateOf(initial?.uuid.orEmpty()) }
    var key by remember { mutableStateOf(initial?.publicKey.orEmpty()) }
    var sni by remember { mutableStateOf(initial?.serverName.orEmpty()) }
    var shortId by remember { mutableStateOf(initial?.shortId.orEmpty()) }
    var fingerprint by remember { mutableStateOf(initial?.fingerprint ?: "chrome") }
    var flow by remember { mutableStateOf(initial?.flow.orEmpty()) }
    var path by remember { mutableStateOf(initial?.xhttpPath.orEmpty()) }
    var host by remember { mutableStateOf(initial?.xhttpHost.orEmpty()) }
    var mode by remember { mutableStateOf(initial?.xhttpMode ?: "auto") }
    var padding by remember { mutableStateOf(initial?.xPaddingBytes.orEmpty()) }
    var spiderX by remember { mutableStateOf(initial?.spiderX.orEmpty()) }
    var serviceName by remember { mutableStateOf(initial?.grpcServiceName.orEmpty()) }
    var authority by remember { mutableStateOf(initial?.grpcAuthority.orEmpty()) }
    var multi by remember { mutableStateOf(initial?.grpcMultiMode == true) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val valid = address.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535 &&
        uuid.isNotBlank() && key.isNotBlank() && sni.isNotBlank()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassChoices(ManualTransport.entries.map { it.name to it.title }, transport) { if (enabled) transport = it }
        ManualField(address, { address = it }, uiText(R.string.jv_import_address), enabled)
        ManualField(port, { port = it }, uiText(R.string.jv_import_port), enabled, keyboardType = KeyboardType.Number)
        ManualField(uuid, { uuid = it }, "UUID", enabled, secret = true)
        ManualField(key, { key = it }, uiText(R.string.jv_import_public_key), enabled)
        ManualField(sni, { sni = it }, "SNI", enabled)
        ManualField(shortId, { shortId = it }, "Short ID", enabled)
        when (selectedTransport) {
            ManualTransport.TCP -> Unit
            ManualTransport.XHTTP -> {
                ManualField(path, { path = it }, uiText(R.string.jv_import_path), enabled)
                ManualField(host, { host = it }, "Host", enabled)
                ManualField(mode, { mode = it }, uiText(R.string.jv_import_mode), enabled)
            }
            ManualTransport.GRPC -> {
                ManualField(serviceName, { serviceName = it }, "Service name", enabled)
                ManualField(authority, { authority = it }, "Authority", enabled)
                GlassToggle("gRPC multi", checked = multi, onToggle = { if (enabled) multi = !multi })
            }
        }
        TextButton(enabled = enabled, onClick = { advanced = !advanced }) {
            Text(uiText(R.string.jv_import_advanced))
        }
        if (advanced) {
            ManualField(fingerprint, { fingerprint = it }, "Fingerprint", enabled)
            ManualField(spiderX, { spiderX = it }, "SpiderX", enabled)
            if (selectedTransport != ManualTransport.GRPC) ManualField(flow, { flow = it }, "Flow", enabled)
            if (selectedTransport == ManualTransport.XHTTP) ManualField(padding, { padding = it }, "XHTTP padding", enabled)
        }
        GlassButton(enabled = enabled && valid, onClick = {
            onSave(ManualVlessInput(selectedTransport, uuid, address, port, key, sni, shortId, fingerprint,
                flow, path, host, mode, serviceName, authority, multi, spiderX, padding).shareLink())
        }, modifier = Modifier.fillMaxWidth()) { Text(uiText(R.string.jv_import_save)) }
    }
}

@Composable
private fun ManualField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text,
    secret: Boolean = false
) {
    OutlinedTextField(
        value, { if (it.length <= 2_048) onChange(it) }, label = { Text(label) },
        enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboardType),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None
    )
}

internal fun importErrorString(error: ImportError): Int = when (error) {
    ImportError.INVALID_URL -> R.string.jv_import_invalid_url
    ImportError.NO_SUPPORTED_PROFILES -> R.string.jv_import_no_supported
    ImportError.TOO_LARGE -> R.string.jv_import_too_large
    ImportError.DUPLICATE -> R.string.jv_import_duplicate
    ImportError.NETWORK -> R.string.jv_import_network_error
    ImportError.STORAGE -> R.string.jv_import_storage_error
    ImportError.REDIRECT -> R.string.jv_import_redirect_error
    ImportError.HTTP -> R.string.jv_import_http_error
    ImportError.OTHER_DOCUMENT -> R.string.jv_import_document_error
}
