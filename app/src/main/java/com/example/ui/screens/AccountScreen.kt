package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.ActivityNotFoundException
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.vpn.AddressCatalogDevice
import com.example.vpn.DeviceTrialHistory
import com.example.vpn.AccountPlanKind
import com.example.vpn.AccountStatusDetails
import com.example.vpn.JustinAccount
import com.example.vpn.JustinAccountApi
import com.example.vpn.JustinAccountError
import com.example.vpn.SupportMail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.*

/** Presentation-only data. Null values mean unavailable, never an invented subscription. */
data class AccountPresentation(
    val displayName: String? = null,
    val planName: String? = null,
    val validUntil: String? = null,
    val daysLeft: Int? = null,
    val devicesLabel: String? = null,
    val trafficLabel: String? = null
)

@Composable
fun AccountScreen(
    modifier: Modifier = Modifier,
    account: AccountPresentation = AccountPresentation(),
    openSubscriptionAccess: Boolean = false,
    onSubscriptionAccessOpened: () -> Unit = {},
    footer: @Composable () -> Unit = {}
) {
    var sheet by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(openSubscriptionAccess) {
        if (openSubscriptionAccess) {
            sheet = "plan"
            onSubscriptionAccessOpened()
        }
    }
    val context = LocalContext.current
    var refreshing by remember { mutableStateOf(false) }
    val refreshScope = rememberCoroutineScope()
    val refreshedText = uiText(R.string.jv_account_refresh_done)
    val partialText = uiText(R.string.jv_account_refresh_partial)
    val failedText = uiText(R.string.jv_account_refresh_failed)
    val access by JustinAccount.access.collectAsStateWithLifecycle()
    val allowed = access.permits()
    val displayKnownFacts = allowed || access.verificationPending
    val hasSession = access.deviceId != null
    val planTitle = when (access.details.planKind) {
        AccountPlanKind.TRIAL -> uiText(R.string.jv_trial_plan)
        AccountPlanKind.TEST -> uiText(R.string.jv_test_plan)
        AccountPlanKind.PAID -> access.plan.ifBlank { uiText(R.string.jv_paid_plan) }
        null -> uiText(R.string.jv_plan_waiting)
    }
    val usedOnDevice by JustinAccount.deviceTrialUsed.collectAsStateWithLifecycle()
    val showTrial = DeviceTrialHistory.mayOffer(usedOnDevice, access.details, hasSession, allowed)
    LaunchedEffect(showTrial, sheet) {
        if (!showTrial && sheet == "trial") sheet = "plan"
    }
    val expiry = access.expiry.takeIf { it > 0 }?.let {
        DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.forLanguageTag(LocalUiLanguage.current)).format(Date(it * 1000))
    }
    val registered = access.details.devicesRegistered
    val deviceSummary = account.devicesLabel ?: if (displayKnownFacts && registered != null)
        uiText(R.string.jv_devices_registered, registered) else uiText(R.string.jv_devices_unavailable)
    val used = access.details.trafficUsedBytes
    val trafficLimit = access.details.trafficLimitBytes
    val trafficSummary = account.trafficLabel ?: if (used != null && trafficLimit != null) {
        if (trafficLimit == 0L) uiText(R.string.jv_traffic_usage_unlimited, accountBytes(used))
        else uiText(R.string.jv_traffic_usage_limit, accountBytes(used), accountBytes(trafficLimit))
    } else uiText(R.string.jv_traffic_not_connected)
    GlassPage(modifier) {
        GlassSubtitle(uiText(R.string.jv_account_intro))
        GlassCard(prominent = true) {
            Text(if (displayKnownFacts) account.displayName ?: "JustinVPN" else uiText(R.string.jv_guest),
                style = MaterialTheme.typography.headlineSmall)
            val statusLabel = when {
                allowed && access.details.planKind == AccountPlanKind.TRIAL -> R.string.jv_trial_active
                allowed && access.details.planKind == AccountPlanKind.TEST -> R.string.jv_test_active
                allowed -> R.string.jv_account_active
                access.verificationPending -> R.string.jv_account_status_unavailable
                else -> R.string.jv_account_import_only
            }
            GlassSubtitle(uiText(statusLabel))
            run {
                GlassButton(onClick = { sheet = "code" }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).auraTouch()) {
                    Text(uiText(if (access.deviceId == null) R.string.jv_enter_code else R.string.jv_account_new_code))
                }
            }
        }
        if (access.denied && !access.expired) {
            GlassSubtitle(words("Сервер подтвердил, что доступ отключён.", "The server confirmed that access is disabled."))
        }
        if (access.verificationPending) {
            GlassCard {
                GlassSubtitle(if (access.verificationOffline) words(
                    "Не удалось связаться с сервисом аккаунта. Проверьте сеть и обновите данные. Срок доступа не продлевается автоматически.",
                    "Could not reach the account service. Check the network and refresh your account. Access is not extended automatically."
                ) else uiText(R.string.jv_account_verification_unavailable))
            }
        }
        SectionLabel(uiText(R.string.jv_subscription))
        GlassCard {
            Text(uiText(R.string.jv_plan), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(if (displayKnownFacts) account.planName ?: planTitle
                else uiText(R.string.jv_account_without_subscription), style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AccountValue(uiText(R.string.jv_valid_until), if (displayKnownFacts) account.validUntil ?: expiry ?: "—" else "—", Modifier.weight(1f))
                AccountValue(uiText(R.string.jv_days_left), if (displayKnownFacts)
                    (account.daysLeft ?: access.details.daysLeft)?.toString() ?: "—" else "—", Modifier.weight(1f))
            }
            GlassButton(onClick = { sheet = "renew" }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).auraTouch()) {
                Text(uiText(if (access.details.planKind == AccountPlanKind.TRIAL) R.string.jv_choose_plan else R.string.jv_renew))
            }
            TextButton(onClick = { sheet = "plan" }, modifier = Modifier.auraTouch()) { Text(uiText(R.string.jv_plan)) }
        }
        GlassAction(uiText(R.string.jv_devices), deviceSummary, { sheet = "devices" })
        GlassAction(uiText(R.string.jv_traffic), trafficSummary, { sheet = "traffic" })
        if (hasSession) {
            GlassAction(uiText(if (refreshing) R.string.jv_account_refreshing else R.string.jv_refresh_account),
                showChevron = false, enabled = !refreshing, onClick = {
                    if (!refreshing) {
                        refreshing = true
                        refreshScope.launch {
                            try {
                                val success = JustinAccount.refresh()
                                val details = JustinAccount.access.value.details
                                val text = when {
                                    !success -> failedText
                                    details.planKind == null || details.trafficStale || details.trafficUpdatedAt == null -> partialText
                                    else -> refreshedText
                                }
                                Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                            } finally {
                                refreshing = false
                            }
                        }
                    }
                })
        }
        if (showTrial) GlassAction(uiText(R.string.jv_free_trial), onClick = { sheet = "trial" })
        GlassAction(uiText(R.string.jv_support), uiText(R.string.jv_support_hint), { sheet = "support" })
        footer()
    }
    when (sheet) {
        "code" -> AccessCodeDialog { sheet = "" }
        "support" -> SupportDialog { sheet = "" }
        "botUnavailable" -> GlassDialog(uiText(R.string.jv_subscription), { sheet = "" }) {
            GlassSubtitle(uiText(R.string.jv_account_bot_hint))
        }
        "devices", "traffic", "trial", "renew", "plan" -> {
            val (title, body) = when (sheet) {
                "devices" -> R.string.jv_devices to R.string.jv_devices_empty
                "traffic" -> R.string.jv_traffic to R.string.jv_traffic_hint
                "trial" -> R.string.jv_trial_title to R.string.jv_trial_hint
                "renew" -> R.string.jv_renew to R.string.jv_renew_hint
                else -> R.string.jv_plan to R.string.jv_plan_hint
            }
            GlassDialog(uiText(title), { sheet = "" }) {
                if (sheet == "devices") {
                    GlassSubtitle(deviceSummary)
                    if (allowed) access.details.devicesLimit?.let { limit ->
                        GlassSubtitle(if (limit == 0) uiText(R.string.jv_devices_limit_unlimited)
                            else uiText(R.string.jv_devices_limit, limit))
                    }
                    GlassSubtitle(uiText(R.string.jv_devices_registry_hint))
                } else if (sheet == "plan" && hasSession) {
                    Text(planTitle, style = MaterialTheme.typography.titleLarge)
                    AccountPlanConditions(access.details)
                    expiry?.let { GlassSubtitle(uiText(R.string.jv_account_valid_until, it)) }
                } else if (sheet == "traffic" && used != null) {
                    GlassSubtitle(trafficSummary)
                    access.details.trafficUpdatedAt?.let { timestamp ->
                        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT,
                            Locale.forLanguageTag(LocalUiLanguage.current)).format(Date(timestamp * 1000))
                        GlassSubtitle(uiText(R.string.jv_panel_usage_updated, date))
                    }
                    if (access.details.trafficStale) GlassSubtitle(uiText(R.string.jv_panel_usage_stale))
                } else {
                    GlassSubtitle(uiText(body))
                }
                if (sheet in setOf("trial", "renew", "plan")) {
                    if (!hasSession) {
                        TextButton(onClick = { sheet = "code" }) { Text(uiText(R.string.jv_enter_code)) }
                    }
                    if (BuildConfig.JUSTIN_BOT_URL.isNotBlank()) {
                        TextButton(onClick = { openJustinBot(context) { sheet = "botUnavailable" } }) {
                            Text(uiText(R.string.jv_account_open_bot))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountPlanConditions(details: AccountStatusDetails) {
    val duration = details.durationSeconds
    val included = details.includedTrafficBytes
    if (details.planKind == null || duration == null || included == null) {
        GlassSubtitle(uiText(R.string.jv_plan_waiting_hint))
        return
    }
    if (duration % 86400 == 0L) GlassSubtitle(uiText(R.string.jv_plan_duration_days, duration / 86400))
    else GlassSubtitle(uiText(R.string.jv_plan_duration_hours, (duration + 3599) / 3600))
    GlassSubtitle(if (included == 0L) uiText(R.string.jv_plan_unlimited_traffic)
        else uiText(R.string.jv_plan_included_traffic, accountBytes(included)))
    details.devicesLimit?.let { limit ->
        GlassSubtitle(if (limit == 0) uiText(R.string.jv_devices_limit_unlimited)
            else uiText(R.string.jv_devices_limit, limit))
    }
}

@Composable
private fun accountBytes(bytes: Long): String {
    val (divisor, label) = when {
        bytes >= 1_000_000_000L -> 1_000_000_000.0 to R.string.jv_account_gb
        bytes >= 1_000_000L -> 1_000_000.0 to R.string.jv_account_mb
        bytes >= 1_000L -> 1_000.0 to R.string.jv_account_kb
        else -> 1.0 to R.string.jv_account_bytes
    }
    val number = java.text.NumberFormat.getNumberInstance(Locale.forLanguageTag(LocalUiLanguage.current))
        .apply { maximumFractionDigits = 1 }.format(bytes / divisor)
    return uiText(label, number)
}

@Composable
private fun AccountValue(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GlassSubtitle(label)
        Text(value, style = MaterialTheme.typography.titleLarge)
    }
}

internal fun openJustinBot(context: Context, fallback: () -> Unit) {
    val target = Uri.parse(BuildConfig.JUSTIN_BOT_URL)
    if (target.scheme == "https" && target.host == "t.me") {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, target))
            return
        } catch (_: ActivityNotFoundException) {
            // The user can open Telegram directly.
        }
    }
    fallback()
}

@Composable
private fun AccessCodeDialog(onDismiss: () -> Unit) {
    // Keep the entry visible even in an unconfigured build. The code never enters saved state.
    var code by remember { mutableStateOf("") }
    var showCode by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val available = JustinAccountApi.available && AddressCatalogDevice.supported
    val submit: () -> Unit = {
        val normalized = code.trim().uppercase(Locale.ROOT)
        if (!working && available) {
            if (!Regex("JST-[0-9A-F]{20}").matches(normalized)) {
                error = R.string.jv_account_bad_code
            } else {
                working = true
                error = null
                scope.launch {
                    try {
                        JustinAccount.activate(normalized)
                        code = ""
                        onDismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = when ((e as? JustinAccountError)?.status) {
                            400 -> R.string.jv_account_bad_code
                            403 -> R.string.jv_account_access_required
                            409 -> R.string.jv_account_device_limit
                            429 -> R.string.jv_account_too_many_attempts
                            else -> R.string.jv_account_status_unavailable
                        }
                    } finally {
                        working = false
                    }
                }
            }
        }
    }
    GlassDialog(uiText(R.string.jv_access_code), { if (!working) onDismiss() }, secure = true) {
        GlassSubtitle(uiText(R.string.jv_code_hint))
        GlassSubtitle(words(
            "При входе сервис свяжет аккаунт с ключом установки. Для подписки передаётся идентификатор устройства (HWID). Код входа не передавайте поддержке.",
            "Sign-in links this installation’s key to your account. Subscription requests include a device ID (HWID). Never send sign-in codes to support."
        ))
        if (!available) GlassSubtitle(uiText(R.string.jv_account_update_required))
        OutlinedTextField(code, { if (it.length <= 128) { code = it; error = null } },
            modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !working && available,
            label = { Text(uiText(R.string.jv_code_label)) },
            visualTransformation = if (showCode) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            trailingIcon = {
                TextButton(onClick = { showCode = !showCode }, enabled = !working && available) {
                    Text(uiText(if (showCode) R.string.jv_code_hide else R.string.jv_code_show))
                }
            })
        GlassButton(onClick = submit, enabled = code.isNotBlank() && !working && available,
            modifier = Modifier.fillMaxWidth().auraTouch(code.isNotBlank() && available)) {
            Text(uiText(R.string.jv_code_review))
        }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(uiText(it), color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SupportDialog(onDismiss: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf("faq") }
    var expanded by rememberSaveable { mutableStateOf(-1) }
    var question by remember { mutableStateOf("") }
    var mailResult by remember { mutableStateOf<SupportMail.Result?>(null) }
    val context = LocalContext.current
    GlassDialog(uiText(R.string.jv_support), onDismiss) {
        GlassChoices(listOf("faq" to uiText(R.string.jv_faq), "ask" to uiText(R.string.jv_ask)), tab, { tab = it })
        if (tab == "faq") {
            listOf(R.string.jv_faq_connect to R.string.jv_faq_connect_answer,
                R.string.jv_faq_bypass to R.string.jv_faq_bypass_answer,
                R.string.jv_faq_slow to R.string.jv_faq_slow_answer,
                R.string.jv_faq_devices to R.string.jv_faq_devices_answer).forEachIndexed { index, (title, body) ->
                TextButton(onClick = { expanded = if (expanded == index) -1 else index }, modifier = Modifier.auraTouch()) { Text(uiText(title)) }
                if (expanded == index) GlassSubtitle(uiText(body))
            }
        } else {
            OutlinedTextField(question, {
                question = it.take(SupportMail.MAX_QUESTION_LENGTH)
                mailResult = null
            }, modifier = Modifier.fillMaxWidth(),
                minLines = 3, maxLines = 6, label = { Text(uiText(R.string.jv_message)) })
            GlassSubtitle(uiText(R.string.jv_support_email_hint, SupportMail.ADDRESS))
            GlassButton(onClick = {
                mailResult = SupportMail.open(question) { uri ->
                    context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(uri)))
                }
            }, enabled = question.isNotBlank(), modifier = Modifier.auraTouch(question.isNotBlank())) {
                Text(uiText(R.string.jv_support_open_mail))
            }
            when (mailResult) {
                SupportMail.Result.OPENED -> GlassSubtitle(uiText(R.string.jv_support_mail_opened))
                SupportMail.Result.UNAVAILABLE -> Text(
                    uiText(R.string.jv_support_mail_unavailable, SupportMail.ADDRESS),
                    color = MaterialTheme.colorScheme.error
                )
                SupportMail.Result.INVALID_QUESTION, null -> Unit
            }
        }
    }
}
