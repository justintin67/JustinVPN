package com.example.vpn

import android.content.Context
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal data class ImportedSubscriptionsState(
    val items: List<ImportedSubscription> = emptyList(),
    val ready: Boolean = false,
    val busy: Boolean = false,
    val error: ImportError? = null
)

internal class ImportedSubscriptions(private val scope: CoroutineScope) {
    private val loader = ImportedSubscriptionLoader()
    private val _state = MutableStateFlow(ImportedSubscriptionsState())
    val state = _state.asStateFlow()

    fun initialize(context: Context) {
        if (_state.value.ready || _state.value.busy) return
        runOperation {
            val items = withContext(Dispatchers.IO) { ImportedSubscriptionStore(context).load() }
            _state.value = ImportedSubscriptionsState(items = items, ready = true, busy = true)
        }
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    fun add(context: Context, input: String, name: String, done: () -> Unit) = mutate(context, done) { items ->
        if (items.size >= ImportedSubscriptionLoader.MAX_SUBSCRIPTIONS) fail(ImportError.TOO_LARGE)
        val trimmed = input.trim()
        val url = if (loader.isUrl(trimmed)) loader.subscriptionUrl(trimmed) else null
        checkDuplicate(items, url)
        val (update, suggestedName) = if (url == null) {
            loader.parse(trimmed) to ""
        } else {
            loader.downloadForImport(url, managedUrl(context))
        }
        val profiles = SubscriptionRefreshPolicy.reconcile(emptyList(), update)
        logResult(update, profiles.size)
        if (url == null) {
            val keys = profiles.map(SmartConnectProfileKey::of)
            if (items.any { it.url == null && it.profiles.map(SmartConnectProfileKey::of) == keys }) {
                fail(ImportError.DUPLICATE)
            }
        }
        items + ImportedSubscription(
            id = UUID.randomUUID().toString(),
            name = SubscriptionDisplayText.sanitize(name).ifBlank {
                suggestedName.ifBlank {
                    url?.let { java.net.URI(it).host }.orEmpty()
                        .ifBlank { profiles.singleOrNull()?.label?.let(SubscriptionDisplayText::profileName).orEmpty() }
                }
            },
            url = url,
            profiles = profiles,
            updatedAt = System.currentTimeMillis(),
            skipped = update.skippedCount()
        )
    }

    fun refresh(context: Context, id: String) = mutate(context) { items ->
        replace(items, id) { item ->
            item.url?.let { url -> item.updated(url, loader.download(url, managedUrl(context)), keepMissing = true) } ?: item
        }
    }

    fun edit(context: Context, id: String, name: String, source: String, done: () -> Unit) =
        mutate(context, done) { items ->
            replace(items, id) { item ->
                val renamed = item.copy(name = SubscriptionDisplayText.sanitize(name))
                if (item.url != null) {
                    val url = loader.subscriptionUrl(source)
                    checkDuplicate(items.filterNot { it.id == id }, url)
                    if (url == item.url) renamed
                    else renamed.updated(url, loader.download(url, managedUrl(context)), keepMissing = false)
                } else if (source.isNotBlank()) {
                    renamed.updated(null, loader.parse(source), keepMissing = false)
                } else {
                    renamed
                }
            }
        }

    fun setPinned(context: Context, id: String, pinned: Boolean) = mutate(context) { items ->
        replace(items, id) { it.copy(pinned = pinned) }
    }

    fun remove(context: Context, id: String, done: () -> Unit) =
        mutate(context, done) { items -> items.filterNot { it.id == id } }

    private fun ImportedSubscription.updated(
        url: String?,
        update: SubscriptionParseResult,
        keepMissing: Boolean
    ): ImportedSubscription {
        val updatedProfiles = SubscriptionRefreshPolicy.reconcile(if (keepMissing) profiles else emptyList(), update)
        if (updatedProfiles.size > ImportedSubscriptionLoader.MAX_PROFILES) fail(ImportError.TOO_LARGE)
        logResult(update, updatedProfiles.size)
        return copy(
            url = url,
            profiles = updatedProfiles,
            updatedAt = System.currentTimeMillis(),
            skipped = update.skippedCount()
        )
    }

    private fun managedUrl(context: Context): String? =
        if (BuildConfig.DEBUG) runCatching { ManagedSubscriptionStore(context).load() }.getOrNull() else null

    private fun logResult(update: SubscriptionParseResult, saved: Int) {
        val reasons = update.issues.take(10).joinToString { "${it.lineNumber}:${it.reason}" }
        android.util.Log.i("JustinImport", "accepted=${update.profiles.size} saved=$saved " +
            "unsupported=${update.unsupportedReasons} malformed=${update.issues.size} issues=$reasons")
    }

    private fun SubscriptionParseResult.skippedCount() = unsupportedCount + issues.size

    private fun replace(
        items: List<ImportedSubscription>,
        id: String,
        update: (ImportedSubscription) -> ImportedSubscription
    ) = items.map { if (it.id == id) update(it) else it }

    private fun checkDuplicate(items: List<ImportedSubscription>, url: String?) {
        if (url != null && items.any { it.url == url }) fail(ImportError.DUPLICATE)
    }

    private fun mutate(
        context: Context,
        done: () -> Unit = {},
        change: (List<ImportedSubscription>) -> List<ImportedSubscription>
    ) {
        val current = _state.value
        if (!current.ready || current.busy) return
        runOperation {
            val items = withContext(Dispatchers.IO) {
                val updated = change(current.items)
                try {
                    ImportedSubscriptionStore(context).save(updated)
                } catch (e: SubscriptionImportException) {
                    throw e
                } catch (_: Exception) {
                    fail(ImportError.STORAGE)
                }
                updated
            }
            _state.value = current.copy(items = items, busy = true, error = null)
            done()
        }
    }

    private fun runOperation(action: suspend () -> Unit) {
        _state.value = _state.value.copy(busy = true, error = null)
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubscriptionImportException) {
                android.util.Log.w("JustinImport", "error=${e.error} ${e.reason}")
                _state.value = _state.value.copy(error = e.error)
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    error = if (_state.value.ready) ImportError.NETWORK else ImportError.STORAGE
                )
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    private fun fail(error: ImportError): Nothing = throw SubscriptionImportException(error)
}
